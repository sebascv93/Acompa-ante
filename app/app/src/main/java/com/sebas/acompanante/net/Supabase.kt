package com.sebas.acompanante.net

import com.sebas.acompanante.BuildConfig
import com.sebas.acompanante.data.Settings
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

/**
 * v2: cliente mínimo de Supabase (proyecto compartido «Hablamos», esquema «acompanante»).
 * - Cuentas: Supabase Auth (usuario + contraseña). El usuario se convierte en el correo interno <usuario>@acompanante.invalid.
 *   El registro exige el código de familia (lo comprueba un trigger en la base).
 * - Datos: funciones RPC del esquema acompanante (grupos, sitios, tareas, proximidad). RLS activado en todas las tablas.
 * HTTPS siempre. Los tokens de sesión se guardan cifrados (EncryptedSharedPreferences).
 */
object Supabase {
    private val base = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    const val DOMINIO = "acompanante.invalid"
    private val json = Json { ignoreUnknownKeys = true }

    class SbError(val code: Int, msg: String) : Exception(msg)

    fun correo(usuario: String) = usuario.trim().lowercase() + "@" + DOMINIO

    private fun req(method: String, ruta: String, body: JsonElement?, bearer: String?, perfil: String? = null): JsonElement {
        val c = URL(base + ruta).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("apikey", key)
            c.setRequestProperty("Authorization", "Bearer " + (bearer ?: key))
            c.setRequestProperty("Accept", "application/json")
            perfil?.let { c.setRequestProperty(if (method == "GET") "Accept-Profile" else "Content-Profile", it) }
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val el = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: JsonNull
            if (code !in 200..299) throw SbError(code, mensaje(el, code))
            return el
        } catch (e: java.io.IOException) {
            throw SbError(-1, "Sin conexión con el servidor")
        } finally { c.disconnect() }
    }

    private fun mensaje(el: JsonElement, code: Int): String {
        val o = el as? JsonObject
        val m = listOf("msg", "message", "error_description", "error").firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.contentOrNull } ?: "Error $code"
        return when {
            m.contains("codigo de familia", true) -> "El código de familia no es válido."
            m.contains("already registered", true) || m.contains("already been registered", true) -> "Ese usuario ya existe."
            m.contains("Invalid login", true) -> "Usuario o contraseña incorrectos."
            m.contains("Password should", true) -> "La contraseña debe tener al menos 6 caracteres."
            m.contains("clave no válida", true) -> "La clave del grupo no es válida."
            m.contains("demasiados intentos", true) -> "Demasiados intentos. Espera unos minutos."
            m.contains("solo el administrador", true) -> "Solo el administrador del grupo puede hacer eso."
            m.contains("no existe ese usuario", true) -> "No existe ningún usuario con ese nombre."
            else -> m
        }
    }

    data class SesionSb(val access: String, val refresh: String, val userId: String, val expira: Long)

    private fun sesionDe(el: JsonElement): SesionSb {
        val o = el as? JsonObject ?: throw SbError(-2, "Respuesta no válida del servidor")
        val u = o["user"] as? JsonObject
        val acc = (o["access_token"] as? JsonPrimitive)?.contentOrNull
            ?: throw SbError(-2, "La cuenta se ha creado pero falta confirmarla. Pide al administrador de la familia que la active.")
        return SesionSb(acc, o["refresh_token"]?.jsonPrimitive?.contentOrNull ?: "",
            u?.get("id")?.jsonPrimitive?.contentOrNull ?: "", System.currentTimeMillis() + ((o["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000)
    }

    fun registro(usuario: String, password: String, codigoFamilia: String, nombre: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/signup", buildJsonObject {
            put("email", correo(usuario)); put("password", password)
            putJsonObject("data") { put("app", "acompanante"); put("usuario", usuario.trim().lowercase()); put("nombre", nombre); put("codigo_familia", codigoFamilia) }
        }, null))

    fun login(usuario: String, password: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=password", buildJsonObject { put("email", correo(usuario)); put("password", password) }, null))

    fun refrescar(refresh: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=refresh_token", buildJsonObject { put("refresh_token", refresh) }, null))

    fun salir(access: String) { runCatching { req("POST", "/auth/v1/logout", buildJsonObject { }, access) } }

    /** Llama a una función del esquema acompanante con la sesión del usuario. */
    fun rpc(s: Settings, funcion: String, args: JsonObject = buildJsonObject { }): JsonElement {
        val tok = tokenValido(s)
        return req("POST", "/rest/v1/rpc/$funcion", args, tok, "acompanante")
    }

    fun tokenValido(s: Settings): String {
        if (s.sbAccess.isBlank()) throw SbError(401, "Inicia sesión")
        if (System.currentTimeMillis() > s.sbExpira - 60_000 && s.sbRefresh.isNotBlank()) {
            val n = refrescar(s.sbRefresh)
            s.sbAccess = n.access; s.sbRefresh = n.refresh.ifBlank { s.sbRefresh }; s.sbExpira = n.expira
        }
        return s.sbAccess
    }

    /** Perfil propio (usuario y nombre). */
    fun miPerfil(s: Settings): Pair<String, String>? {
        val tok = tokenValido(s)
        val el = req("GET", "/rest/v1/perfiles?select=usuario,nombre&id=eq.${s.cuentaId}", null, tok, "acompanante")
        val o = (el as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        return (o["usuario"]?.jsonPrimitive?.contentOrNull ?: "") to (o["nombre"]?.jsonPrimitive?.contentOrNull ?: "")
    }

    // ---- tareas en la nube (por cuenta) ----
    fun tareasListar(s: Settings): JsonArray =
        req("GET", "/rest/v1/tareas?select=*&order=creado.desc", null, tokenValido(s), "acompanante") as? JsonArray ?: JsonArray(emptyList())
}

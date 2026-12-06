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

    /** [pg]: código de PostgREST/PostgreSQL si lo hay (p. ej. PGRST202 = la función no existe en el servidor). */
    class SbError(val code: Int, msg: String, val pg: String = "") : Exception(msg)

    const val CUENTA_DESACTIVADA = "Tu cuenta está desactivada. Habla con el administrador."
    /** La app lo fija al arrancar (Sesion.cuentaDesactivada): cierra la sesión local y avisa en la pantalla de acceso. */
    @Volatile var alDesactivar: (() -> Unit)? = null
    fun esDesactivada(e: Throwable) = e is SbError && e.message == CUENTA_DESACTIVADA

    fun correo(usuario: String) = usuario.trim().lowercase() + "@" + DOMINIO

    private fun req(method: String, ruta: String, body: JsonElement?, bearer: String?, perfil: String? = null, prefer: String? = null): JsonElement {
        val c = URL(base + ruta).openConnection() as HttpURLConnection
        try {
            // En Android, HttpURLConnection (OkHttp) admite PATCH; en la JVM de los tests no hace falta.
            c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("apikey", key)
            c.setRequestProperty("Authorization", "Bearer " + (bearer ?: key))
            c.setRequestProperty("Accept", "application/json")
            perfil?.let { c.setRequestProperty(if (method == "GET") "Accept-Profile" else "Content-Profile", it) }
            prefer?.let { c.setRequestProperty("Prefer", it) }
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val el = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: JsonNull
            if (code !in 200..299) {
                val msg = mensaje(el, code)
                // Cuenta desactivada por el administrador general: cualquier llamada lo avisa y la app cierra la sesión (un único sitio para todo).
                if (msg == CUENTA_DESACTIVADA) alDesactivar?.invoke()
                throw SbError(code, msg, ((el as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull ?: "")
            }
            return el
        } catch (e: java.io.IOException) {
            throw SbError(-1, "Sin conexión con el servidor")
        } finally { c.disconnect() }
    }

    internal fun mensaje(el: JsonElement, code: Int): String {
        val o = el as? JsonObject
        val m = listOf("msg", "message", "error_description", "error").firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.contentOrNull } ?: "Error $code"
        return when {
            m.contains("codigo de familia", true) || m.contains("código de familia", true) || m.contains("invitación no válida", true) ->
                "El código de familia o la invitación no es válido, ha caducado o ya no le quedan usos."
            m.contains("Database error saving new user", true) ->
                "No se ha podido crear la cuenta. Revisa el código de familia o la invitación: puede haber caducado o no quedarle usos."
            m.contains("cuenta desactivada", true) -> CUENTA_DESACTIVADA
            m.contains("already registered", true) || m.contains("already been registered", true) -> "Ese usuario ya existe."
            m.contains("Invalid login", true) -> "Usuario o contraseña incorrectos."
            m.contains("different from the old", true) -> "La contraseña nueva tiene que ser distinta de la actual."
            m.contains("Password should", true) -> "La contraseña debe tener al menos 6 caracteres."
            m.contains("clave no válida", true) -> "La clave del grupo no es válida."
            m.contains("demasiados intentos", true) -> "Demasiados intentos. Espera unos minutos."
            // v3.3 (administrador general)
            m.contains("solo el administrador general", true) -> "Solo el administrador general puede hacer eso."
            m.contains("función no válida", true) || m.contains("funcion no valida", true) -> "Esa función no existe en el servidor."
            m.contains("último administrador", true) || m.contains("ultimo administrador", true) -> "No se puede desactivar al último administrador general."
            m.contains("desactivarte", true) -> "No puedes desactivar tu propia cuenta."
            m.contains("usuario no válido", true) -> "Ese usuario ya no existe o no tiene cuenta de Acompañante."
            m.contains("solo el administrador", true) -> "Solo el administrador del grupo puede hacer eso."
            m.contains("no existe ese usuario", true) -> "No existe ningún usuario con ese nombre."
            // cambiar_sitio_tarea (v3.1)
            m.contains("no autorizado", true) -> "Solo quien creó la tarea puede cambiarle el sitio."
            m.contains("sitio no válido", true) -> "Ese sitio no es tuyo o ya no existe. Elige otro."
            m.contains("no puedes reabrir una tarea cancelada", true) -> "Esa tarea está cancelada y no se puede reabrir."
            m.contains("la tarea está cancelada", true) -> "Esa tarea está cancelada y no se puede cambiar."
            m.contains("clave caducada", true) -> "Esa clave ha caducado. Pide una nueva al administrador del grupo."
            m.contains("clave sin usos", true) -> "Esa clave ya se ha usado todas las veces. Pide una nueva."
            m.contains("único administrador", true) -> "Eres el único administrador: pasa el papel de admin a otro miembro antes de salir."
            m.contains("no queda nadie más", true) -> "No queda nadie más en el grupo: bórralo en lugar de salir."
            m.contains("invitación ya resuelta", true) -> "Esa invitación ya estaba resuelta."
            m.contains("no puedes crear una tarea a nombre de otro", true) -> "No puedes crear una tarea a nombre de otra persona."
            m.contains("demasiados mensajes", true) -> "Has escrito muchos mensajes seguidos. Espera unos minutos y vuelve a probar."
            m.contains("texto no válido", true) -> "El texto está vacío o es demasiado largo (máximo 2000 caracteres)."
            m.contains("propuesta no encontrada", true) -> "Esa propuesta ya no existe."
            m.contains("propuesta ya resuelta", true) -> "Esa propuesta ya estaba resuelta."
            m.contains("demasiadas tareas para esa persona", true) -> "Ya le has mandado muchas tareas hoy a esa persona."
            m.contains("demasiadas tareas pendientes", true) -> "Tienes demasiadas tareas pendientes (máximo 500)."
            m.contains("demasiadas tareas", true) -> "Has creado muchas tareas seguidas. Espera un poco."
            m.contains("hay que aceptar los terminos", true) -> "Tienes que aceptar los términos para crear la cuenta."
            m.contains("JWT expired", true) -> "Tu sesión ha caducado. Vuelve a entrar."
            else -> m
        }
    }

    data class SesionSb(val access: String, val refresh: String, val userId: String, val expira: Long, val debeCambiarPassword: Boolean = false)

    private fun sesionDe(el: JsonElement): SesionSb {
        val o = el as? JsonObject ?: throw SbError(-2, "Respuesta no válida del servidor")
        val u = o["user"] as? JsonObject
        val acc = (o["access_token"] as? JsonPrimitive)?.contentOrNull
            ?: throw SbError(-2, "La cuenta se ha creado pero falta confirmarla. Pide al administrador de la familia que la active. Si usaste una invitación, entrarás en su grupo al confirmarla.")
        return SesionSb(acc, o["refresh_token"]?.jsonPrimitive?.contentOrNull ?: "",
            u?.get("id")?.jsonPrimitive?.contentOrNull ?: "", System.currentTimeMillis() + ((o["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000,
            com.sebas.acompanante.logic.AdminLogica.debeCambiarPassword(u))
    }

    /**
     * Alta. v3.4: además de lo de siempre, manda el consentimiento de términos. Sin acepta_terminos la v3.4 del servidor
     * responde «hay que aceptar los terminos» y no crea la cuenta; por eso el registro de la app exige marcar la casilla.
     */
    fun registro(usuario: String, password: String, codigoFamilia: String, nombre: String,
                 terminosVersion: String, fechaIso: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/signup", buildJsonObject {
            put("email", correo(usuario)); put("password", password)
            putJsonObject("data") {
                put("app", "acompanante"); put("usuario", usuario.trim().lowercase()); put("nombre", nombre); put("codigo_familia", codigoFamilia)
                put("acepta_terminos", "1"); put("terminos_version", terminosVersion)
                putJsonObject("consentimiento_terminos") { put("version", terminosVersion); put("fecha", fechaIso) }
            }
        }, null))

    fun login(usuario: String, password: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=password", buildJsonObject { put("email", correo(usuario)); put("password", password) }, null))

    fun refrescar(refresh: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=refresh_token", buildJsonObject { put("refresh_token", refresh) }, null))

    /** Cambio de contraseña propio (Auth PUT /auth/v1/user); borra la marca debe_cambiar_password de la metadata. */
    fun cambiarPassword(s: Settings, nueva: String) {
        req("PUT", "/auth/v1/user", buildJsonObject { put("password", nueva); putJsonObject("data") { put("debe_cambiar_password", false) } }, tokenValido(s))
    }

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

    // ---- acceso genérico (columnas siempre explícitas en los SELECT) ----
    fun get(s: Settings, ruta: String): JsonElement = req("GET", ruta, null, tokenValido(s), "acompanante")
    fun actualizar(s: Settings, ruta: String, cambios: JsonObject) { req("PATCH", ruta, cambios, tokenValido(s), "acompanante", "return=minimal") }
    fun borrar(s: Settings, ruta: String) { req("DELETE", ruta, null, tokenValido(s), "acompanante", "return=minimal") }

    /** La función RPC no está instalada en el servidor (migración aún sin aplicar). */
    fun faltaFuncion(e: Throwable) = e is SbError && (e.pg == "PGRST202" || e.pg == "42883" || (e.code == 404 && e.pg.isBlank()))
    /** La tabla no existe o no está expuesta todavía. */
    fun faltaTabla(e: Throwable) = e is SbError && (e.pg == "PGRST205" || e.pg == "42P01" || e.pg == "PGRST106")

    // ---- tareas en la nube (por cuenta) ----
    // v3: authenticated no tiene SELECT sobre tareas.sitio_id; se lee por la vista tareas_visibles
    // (sitio_id va a null en relaciones de grupo). Sin v3 aún, la tabla de v2 con columnas explícitas.
    const val COLUMNAS_TAREA = "id,duenyo,texto,estado,sitio_id,asignado_a,grupo_id,origen,creado"
    fun tareasListar(s: Settings): JsonArray {
        try { return get(s, "/rest/v1/tareas_visibles?select=$COLUMNAS_TAREA&order=creado.desc&limit=500") as? JsonArray ?: JsonArray(emptyList()) }
        catch (e: SbError) { if (!faltaTabla(e)) throw e }
        return get(s, "/rest/v1/tareas?select=$COLUMNAS_TAREA&order=creado.desc&limit=500") as? JsonArray ?: JsonArray(emptyList())
    }
}

package com.sebas.acompanante.net

import com.sebas.acompanante.logic.Sig
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

class ApiError(val code: Int, val codigo: String, msg: String) : Exception(msg)

/**
 * Rutas v2 del relé (cuentas familiares, datos por cuenta y chat con el bot). FUERA del sobre acompanante.v1.
 * Seguridad igual que el canal v1: todo pasa por un móvil EMPAREJADO (Bearer del dispositivo + firma HMAC anti-repetición
 * sobre la ruta pública). Además, las rutas de cada persona llevan su sesión (X-Acompanante-Sesion) obtenida con
 * usuario + contraseña. Nunca se mandan coordenadas por estas rutas (el relé las rechaza).
 */
class CuentasApi(private val base: String, private val deviceId: String, private val deviceToken: String) {
    private val prefijo = URL(base).path.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }

    fun call(method: String, ruta: String, body: JsonObject?, sesion: String? = null): JsonObject {
        val raw = body?.toString()?.toByteArray() ?: ByteArray(0)
        val ts = (System.currentTimeMillis() / 1000).toString(); val nonce = Sig.nonce()
        val c = URL(base + ruta).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 8000; c.readTimeout = 20000
            c.setRequestProperty("Authorization", "Bearer $deviceToken")
            c.setRequestProperty("X-Acompanante-Device-Id", deviceId)
            c.setRequestProperty("X-Acompanante-Protocolo", "acompanante.v1")
            c.setRequestProperty("X-Acompanante-Timestamp", ts); c.setRequestProperty("X-Acompanante-Nonce", nonce)
            c.setRequestProperty("X-Acompanante-Signature", Sig.firmar(deviceToken, method, prefijo + ruta, ts, nonce, if (method == "GET") ByteArray(0) else raw))
            c.setRequestProperty("Accept", "application/json"); c.setRequestProperty("Cache-Control", "no-store")
            sesion?.let { c.setRequestProperty("X-Acompanante-Sesion", it) }
            if (method == "POST") {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(raw) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: buildJsonObject { }
            if (code !in 200..299) {
                val cod = o["codigo"]?.jsonPrimitive?.contentOrNull ?: "http_$code"
                val msg = o["mensaje"]?.jsonPrimitive?.contentOrNull ?: "Error HTTP $code"
                throw ApiError(code, cod, when (code) { 429 -> "Demasiados intentos. Espera un poco."; else -> msg })
            }
            return o
        } catch (e: java.io.IOException) {
            throw ApiError(-1, "sin_conexion", "Sin conexión con el servidor")
        } finally { c.disconnect() }
    }

    data class Sesion(val idCuenta: String, val usuario: String, val nombre: String, val token: String, val mantener: Boolean)

    private fun sesionDe(o: JsonObject) = Sesion(
        o["id_cuenta"]!!.jsonPrimitive.content, o["usuario"]!!.jsonPrimitive.content,
        o["nombre"]?.jsonPrimitive?.contentOrNull ?: o["usuario"]!!.jsonPrimitive.content,
        o["token_sesion"]!!.jsonPrimitive.content, o["mantener_sesion"]?.jsonPrimitive?.booleanOrNull ?: false)

    fun registro(usuario: String, password: String, codigoFamilia: String, nombre: String, mantener: Boolean) = sesionDe(call("POST", "/v2/cuentas/registro",
        buildJsonObject { put("usuario", usuario); put("password", password); put("codigo_familia", codigoFamilia); put("nombre", nombre); put("mantener_sesion", mantener) }))

    fun login(usuario: String, password: String, mantener: Boolean) = sesionDe(call("POST", "/v2/cuentas/login",
        buildJsonObject { put("usuario", usuario); put("password", password); put("mantener_sesion", mantener) }))

    fun salir(sesion: String) { runCatching { call("POST", "/v2/cuentas/salir", buildJsonObject { }, sesion) } }
    fun yo(sesion: String) = call("GET", "/v2/cuentas/yo", null, sesion)

    fun chatEnviar(sesion: String, texto: String, idCliente: String, sitios: List<Pair<String, String>>) = call("POST", "/v2/chat", buildJsonObject {
        put("texto", texto); put("id_cliente", idCliente)
        if (sitios.isNotEmpty()) putJsonArray("sitios") { sitios.forEach { (id, n) -> addJsonObject { put("id", id); put("nombre", n) } } }
    }, sesion)

    fun chatDecision(sesion: String, idPropuesta: String, aceptada: Boolean, texto: String, sitioId: String, sitioNombre: String) =
        call("POST", "/v2/chat", buildJsonObject {
            put("tipo", "decision")
            putJsonObject("decision") { put("id_propuesta", idPropuesta); put("aceptada", aceptada); put("texto", texto); put("sitio_id", sitioId); put("sitio_nombre", sitioNombre) }
        }, sesion)

    fun chatLeer(sesion: String, desde: Long): JsonObject = call("GET", "/v2/chat?desde=$desde", null, sesion)

    fun datosLeer(sesion: String) = call("GET", "/v2/datos", null, sesion)
    fun datosGuardar(sesion: String, version: Int, datos: JsonObject) = call("POST", "/v2/datos", buildJsonObject { put("version", version); put("datos", datos) }, sesion)
}

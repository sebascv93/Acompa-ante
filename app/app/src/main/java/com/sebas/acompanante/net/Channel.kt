package com.sebas.acompanante.net

import com.sebas.acompanante.logic.Proto
import com.sebas.acompanante.logic.Sig
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

class ChannelException(msg: String, val code: Int = -1, val retryAfterS: Int = 0) : Exception(msg)

/**
 * Cliente del relé (PROTOCOLO 1.1.0). Siempre HTTPS (base fija en BuildConfig, incluye /acompanante).
 * Cada petición: Bearer token de dispositivo + firma HMAC-SHA256 sobre la RUTA PÚBLICA (prefijo incluido), timestamp y nonce.
 * Eventos: POST /v1/eventos -> 202. Acciones: GET /v1/acciones?desde=&timeout= y POST /v1/acciones/ack.
 */
class Channel(private val base: String, private val deviceId: String, private val token: String,
              private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
              private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
              private val sleep: (Long) -> Unit = { Thread.sleep(it) }) {

    private val prefijo = URL(base).path.trimEnd('/')

    fun call(method: String, ruta: String, body: ByteArray?, timeoutMs: Int, idem: String? = null): Pair<Int, String> {
        val ts = clock().toString(); val nonce = Sig.nonce()
        val c = open(URL(base + ruta))
        try {
            c.requestMethod = method; c.connectTimeout = 8000; c.readTimeout = timeoutMs
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("X-Acompanante-Device-Id", deviceId)
            c.setRequestProperty("X-Acompanante-Protocolo", Proto.PROTOCOLO)
            idem?.let { c.setRequestProperty("X-Acompanante-Idempotency-Key", it) }
            c.setRequestProperty("X-Acompanante-Timestamp", ts); c.setRequestProperty("X-Acompanante-Nonce", nonce)
            c.setRequestProperty("X-Acompanante-Signature", Sig.firmar(token, method, prefijo + ruta, ts, nonce, body ?: ByteArray(0)))
            c.setRequestProperty("Cache-Control", "no-store"); c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 429) throw ChannelException("HTTP 429", 429, c.getHeaderField("Retry-After")?.toIntOrNull() ?: 0)
            return code to text
        } finally { c.disconnect() }
    }

    /** §5.1: 2 reintentos (1 s, 3 s) ante red/5xx/429 (respeta Retry-After corto); mismos id_mensaje e idempotencia. true si 202. */
    fun sendEvent(sobre: JsonObject): Boolean {
        Proto.claveProhibida(sobre)?.let { throw IllegalStateException("el evento lleva un campo prohibido: $it") }
        val body = sobre.toString().toByteArray()
        val idem = sobre["id_idempotencia"]!!.jsonPrimitive.content
        var last: Exception? = null
        for (wait in listOf(0L, 1000L, 3000L)) {
            if (wait > 0) sleep(wait)
            try {
                val (code, _) = call("POST", "/v1/eventos", body, 10000, idem)
                if (code == 202 || code == 200) return true
                if (code >= 500) { last = ChannelException("HTTP $code", code); continue }
                throw ChannelException("HTTP $code", code)   // 4xx: no se reintenta
            } catch (e: ChannelException) {
                if (e.code == 429) { last = e; if (e.retryAfterS in 1..3) sleep(e.retryAfterS * 1000L); continue }
                throw e
            } catch (e: java.io.IOException) { last = e }
        }
        throw ChannelException("sin conexión: ${last?.message}")
    }

    /** Pide acciones; el relé mantiene la petición hasta [esperaS] (máx. 25) si no hay nada. */
    fun poll(desde: String, esperaS: Int): Proto.Respuesta {
        val (code, text) = call("GET", "/v1/acciones?desde=$desde&timeout=${esperaS.coerceIn(0, 25)}", null, (esperaS + 10) * 1000)
        if (code != 200) throw ChannelException("HTTP $code", code)
        return Proto.parseRespuesta(text)
    }

    /** Confirma lo ya persistido/ejecutado: el relé lo borra de la cola. */
    fun ack(cursor: String, ids: List<String>) {
        val (code, _) = call("POST", "/v1/acciones/ack", Proto.ack(cursor, ids).toString().toByteArray(), 10000)
        if (code != 200) throw ChannelException("HTTP $code", code)
    }

    companion object {
        /** Canjea el código de 6 dígitos (un uso, 10 min) -> (id_dispositivo, token). */
        fun emparejar(base: String, codigo: String, alias: String, open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Pair<String, String> {
            val c = open(URL("$base/v1/emparejar"))
            try {
                c.requestMethod = "POST"; c.connectTimeout = 8000; c.readTimeout = 10000; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(buildJsonObject { put("codigo", codigo); put("alias_dispositivo", alias) }.toString().toByteArray()) }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code != 200) throw ChannelException(if (code == 403 || code == 401) "Código no válido o caducado" else if (code == 429) "Demasiados intentos, espera unos minutos" else "HTTP $code", code)
                val o = Json.parseToJsonElement(text).jsonObject
                return o["id_dispositivo"]!!.jsonPrimitive.content to o["token_dispositivo"]!!.jsonPrimitive.content
            } finally { c.disconnect() }
        }
    }
}

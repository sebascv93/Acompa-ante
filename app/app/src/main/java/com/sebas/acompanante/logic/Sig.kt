package com.sebas.acompanante.logic

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Firma HMAC-SHA256 (PROTOCOLO §3). Clave = bytes UTF-8 del token. Cadena canónica con \n:
 * acompanante.v1 / METHOD / ruta_pública[?query] / timestamp / nonce / sha256_hex(cuerpo).
 * La ruta pública incluye el prefijo de Caddy (/acompanante/v1/...).
 */
object Sig {
    fun sha256Hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    fun cadena(metodo: String, rutaPublica: String, ts: String, nonce: String, cuerpo: ByteArray) =
        "acompanante.v1\n$metodo\n$rutaPublica\n$ts\n$nonce\n${sha256Hex(cuerpo)}"
    fun firmar(token: String, metodo: String, rutaPublica: String, ts: String, nonce: String, cuerpo: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        return mac.doFinal(cadena(metodo, rutaPublica, ts, nonce, cuerpo).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
    fun nonce(): String = java.util.UUID.randomUUID().toString().replace("-", "")
}

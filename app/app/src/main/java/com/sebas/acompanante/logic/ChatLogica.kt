package com.sebas.acompanante.logic

import kotlinx.serialization.json.*

/** Propuesta de tarea del asistente (PROTOCOLO-CHAT-v2 §4). */
data class Propuesta(val id: String, val texto: String, val sitioId: String?, val sitioNombre: String?, val confirmada: Boolean, val estado: String)

/** Fila de acompanante.chat_mensajes tal como la ve la app (columnas explícitas). */
data class MensajeChat(
    val id: String, val origen: String, val texto: String, val propuestas: List<Propuesta>,
    val estado: String, val enRespuestaA: String?, val fueraDeTema: Boolean, val creado: String,
)

/** Respuesta de enviar_mensaje(): {id, estado, duplicado, respuesta}. */
data class Envio(val id: String, val estado: String, val duplicado: Boolean, val respuesta: String?)

object ChatLogica {
    /** Columnas que pide la app (nunca select=*). */
    const val COLUMNAS = "id,origen,tipo,texto,propuestas,estado,en_respuesta_a,fuera_de_tema,creado,actualizado"
    const val MAX_TEXTO = 2000
    const val SONDEO_MS = 2500L
    const val ESPERA_MAX_MS = 90_000L
    const val NO_DISPONIBLE = "El asistente no está disponible todavía. Mientras tanto, apunta tus tareas con «Añadir a mano»."
    const val TARDA = "El asistente tarda en contestar. Puedes apuntar la tarea a mano; si responde más tarde, verás aquí su respuesta."
    const val RECHAZO = "Solo puedo ayudarte con tus tareas, sitios, grupos y recordatorios de Acompañante."

    private fun JsonObject.txt(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    fun propuestaDe(o: JsonObject): Propuesta? {
        val id = o.txt("id") ?: return null
        val t = o.txt("texto")?.trim().orEmpty(); if (t.isEmpty()) return null
        return Propuesta(id, t, o.txt("sitio_id"), o.txt("sitio_nombre"), (o["confirmada"] as? JsonPrimitive)?.booleanOrNull ?: false, o.txt("estado") ?: "pendiente")
    }

    fun mensajeDe(o: JsonObject): MensajeChat = MensajeChat(
        o.txt("id").orEmpty(), o.txt("origen") ?: "bot", o.txt("texto").orEmpty(),
        (o["propuestas"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::propuestaDe) } ?: emptyList(),
        o.txt("estado") ?: "atendido", o.txt("en_respuesta_a"), (o["fuera_de_tema"] as? JsonPrimitive)?.booleanOrNull ?: false, o.txt("creado").orEmpty(),
    )

    fun mensajesDe(el: JsonElement): List<MensajeChat> = (el as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::mensajeDe) } ?: emptyList()

    fun envioDe(el: JsonElement): Envio {
        val o = el as? JsonObject ?: throw IllegalStateException("Respuesta no válida del servidor")
        return Envio(o.txt("id") ?: throw IllegalStateException("Respuesta sin id"), o.txt("estado") ?: "nuevo",
            (o["duplicado"] as? JsonPrimitive)?.booleanOrNull ?: false, o.txt("respuesta"))
    }

    /** id_cliente válido para el servidor: ^[A-Za-z0-9_-]{1,64}$ */
    fun idCliente(uuid: String = java.util.UUID.randomUUID().toString()) = "app-" + uuid.filter { it.isLetterOrDigit() || it == '-' }.take(60)

    /** El texto que se envía: recortado; null si está vacío. Se corta a 2000 caracteres. */
    fun normalizar(t: String): String? = t.trim().takeIf { it.isNotEmpty() }?.take(MAX_TEXTO)

    /** La respuesta del bot a un mensaje concreto (la más reciente si hubiera varias). */
    fun respuestaA(idMensaje: String, filas: List<MensajeChat>): MensajeChat? =
        filas.filter { it.origen == "bot" && it.enRespuestaA == idMensaje }.maxByOrNull { it.creado }

    /** ¿Sigue esperando respuesta? (nuevo/procesando y sin fila del bot). */
    fun esperando(estado: String) = estado == "nuevo" || estado == "procesando"

    fun esUuid(id: String) = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").matches(id)

    /** Mensaje amable para errores del servidor. [codigo] -1 = sin red; [pg] código PostgREST. */
    fun mensajeError(codigo: Int, mensaje: String?, pg: String = ""): String = when {
        codigo == -1 -> "Sin conexión. Tu mensaje no se ha enviado; vuelve a probar cuando tengas red."
        pg == "PGRST202" || pg == "42883" || pg == "PGRST205" || pg == "42P01" -> NO_DISPONIBLE
        codigo == 401 || codigo == 403 && mensaje?.contains("JWT", true) == true -> "Tu sesión ha caducado. Vuelve a entrar."
        mensaje?.contains("muchos mensajes", true) == true || mensaje?.contains("demasiados mensajes", true) == true || codigo == 429 ->
            "Has escrito muchos mensajes seguidos. Espera unos minutos y vuelve a probar."
        !mensaje.isNullOrBlank() -> mensaje
        else -> "No se ha podido hablar con el asistente (error $codigo)."
    }
}

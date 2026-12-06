package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Protocolo acompanante.v1 (aportes/acompanante). Cambios de seguridad (revisión de Lumi):
 * ningún evento lleva coordenadas ni distancias; no existen eventos de tareas.
 */
object Proto {
    const val PROTOCOLO = "acompanante.v1"
    const val VERSION = "1.1.1"
    /** Lista blanca de lo que la app puede mandar. NO incluye nueva_tarea_por_voz ni nada de tareas. */
    val EVENTOS_OK = setOf("movimiento_iniciado", "movimiento_detenido", "coche_inicio", "coche_fin",
        "geofence_entrada", "geofence_salida", "voice_answer", "accion_resultado", "sincronizacion", "latido", "propuesta_aceptada")
    /** Lista blanca de lo que la app ejecuta. Cualquier otra cosa se ignora. */
    val ACCIONES_OK = setOf("avisar", "preguntar_por_voz", "preparar_whatsapp", "programar_recordatorio",
        "sync_snapshot", "sugerencia", "nada")
    val HOW_OK = setOf("alias", "button", "timeout", "unrecognized", "cancel")
    val DIAS = setOf("LU", "MA", "MI", "JU", "VI", "SA", "DO")
    val PROHIBIDAS = setOf("lat", "lon", "lng", "latitud", "longitud", "ubicacion", "coordenadas",
        "distancia_metros", "precision_metros", "accuracy", "gps")

    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val zona = ZoneId.of("Europe/Madrid")

    fun ahora(now: ZonedDateTime = ZonedDateTime.now(zona)): String =
        now.withZoneSameInstant(zona).truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    fun cuerpo(tipo: String, build: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        require(tipo in EVENTOS_OK) { "tipo de evento no permitido: $tipo" }
        return buildJsonObject { put("tipo_evento", tipo); build() }
    }

    fun sobre(idDispositivo: String, versionCache: Int, cuerpo: JsonObject, idMensaje: String = UUID.randomUUID().toString(),
              idem: String = "idem_${cuerpo["tipo_evento"]?.jsonPrimitive?.content}_$idMensaje"): JsonObject = buildJsonObject {
        put("protocolo", PROTOCOLO); put("version", VERSION); put("tipo", "evento")
        put("id_mensaje", idMensaje); put("id_correlacion", JsonNull); put("id_idempotencia", idem)
        put("marca_tiempo", ahora()); put("zona_horaria", "Europe/Madrid")
        put("id_dispositivo", idDispositivo); put("id_usuario", "sebas"); put("version_app", "0.1.0")
        put("version_snapshot", versionCache); put("cuerpo", cuerpo)
    }

    /** Comprueba que un sobre no lleve ninguna clave prohibida (defensa en profundidad antes de enviar). */
    fun claveProhibida(e: JsonElement): String? = when (e) {
        is JsonObject -> e.entries.firstNotNullOfOrNull { (k, v) -> if (k.lowercase() in PROHIBIDAS) k else claveProhibida(v) }
        is JsonArray -> e.firstNotNullOfOrNull { claveProhibida(it) }
        else -> null
    }

    // ---- Acciones (bot -> app) ----
    class Accion(val tipo: String, val id: String, val o: JsonObject) {
        fun s(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun b(k: String, def: Boolean): Boolean = (o[k] as? JsonPrimitive)?.booleanOrNull ?: def
        fun i(k: String): Int? = (o[k] as? JsonPrimitive)?.intOrNull
        fun d(k: String): Double? = (o[k] as? JsonPrimitive)?.doubleOrNull
        fun arr(k: String): JsonArray? = o[k] as? JsonArray
        fun obj(k: String): JsonObject? = o[k] as? JsonObject
    }

    class Respuesta(val cursor: String, val acciones: List<Accion>, val mas: Boolean = false)

    /** Respuesta de GET /v1/acciones: {items:[sobre tipo acciones], cursor, mas}. Descarta tipos fuera de la lista blanca. */
    fun parseRespuesta(text: String): Respuesta {
        val root = json.parseToJsonElement(text).jsonObject
        val cursor = root["cursor"]?.jsonPrimitive?.contentOrNull ?: "0"
        val out = ArrayList<Accion>()
        for (sobre in root["items"]?.jsonArray.orEmpty()) {
            val lista = (sobre as? JsonObject)?.get("cuerpo")?.let { it as? JsonObject }?.get("acciones") as? JsonArray ?: continue
            for (a in lista) {
                val o = a as? JsonObject ?: continue
                val t = o["tipo_accion"]?.jsonPrimitive?.contentOrNull ?: continue
                if (t !in ACCIONES_OK) continue
                out += Accion(t, o["id_accion"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString(), o)
            }
        }
        return Respuesta(cursor, out, root["mas"]?.jsonPrimitive?.booleanOrNull ?: false)
    }

    /** Cuerpo de POST /v1/acciones/ack. */
    fun ack(cursor: String, ids: List<String>): JsonObject = buildJsonObject { put("cursor", cursor); putJsonArray("ids_acciones") { ids.forEach { add(it) } } }

    /** voice_answer §7.1: {tipo_evento, type, id_pregunta, chosen_id, how}. Sin transcrito. */
    fun voiceAnswer(idPregunta: String, chosen: String?, how: String): JsonObject = cuerpo("voice_answer") {
        require(how in HOW_OK); put("type", "voice_answer"); put("id_pregunta", idPregunta); put("chosen_id", chosen); put("how", how)
    }

    /** Mapea el resultado interno de la voz al enum cerrado del protocolo. */
    fun howDe(como: String): String = when (como.uppercase()) {
        "BOTON", "BUTTON" -> "button"; "FAILED" -> "unrecognized"; "TIMEOUT" -> "timeout"; "CANCEL", "NONE" -> "cancel"; else -> "alias"
    }

    /** propuesta_aceptada §7.2: solo ids y día (LU-DO). */
    fun propuestaAceptada(sitioId: String, dia: String, propuestaId: String? = null): JsonObject = cuerpo("propuesta_aceptada") {
        require(dia in DIAS); put("sitio_id", sitioId); put("dia_semana", dia); propuestaId?.let { put("propuesta_id", it) }
    }
}

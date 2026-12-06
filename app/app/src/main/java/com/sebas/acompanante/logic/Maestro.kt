package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Modelos y parseo (puro, testeable en JVM) del panel maestro de supervisión y del consentimiento.
 * El servidor (v3.4 del bot) devuelve jsonb; aquí se lee de forma tolerante porque el SQL aún no está aplicado.
 * El maestro ve el NOMBRE del sitio, nunca su coordenada (decisión del contrato).
 */

/** Consentimiento de términos del usuario (mi_consentimiento()). */
data class Consentimiento(val version: String, val fecha: String?, val vigente: Boolean)

/** Qué ve el administrador y cuándo miró mi ficha por última vez (mi_supervision()). */
data class Supervisado(val categorias: List<String>, val ultimaConsulta: String?)

/** Un punto del rastro de ubicación (maestro_usuario). */
data class PuntoUbic(val lat: Double, val lon: Double, val precision: Double?, val fecha: String?)

/** Alarma espejo (sync_alarmas / maestro_usuario). */
data class AlarmaEspejo(val hora: Int, val minuto: Int, val etiqueta: String, val dias: Set<Int>, val activa: Boolean)

/** Alerta registrada (registrar_alerta / maestro_usuario): 24 h en el resumen y 7 días en la ficha. */
data class AlertaReg(val tipo: String, val fecha: String?, val datos: JsonObject?)

/** Sitio visto por el maestro: solo nombre, tipo y radio; NUNCA la coordenada. */
data class SitioMaestro(val nombre: String, val tipo: String, val radioM: Int)

/** Fila del resumen de usuarios (maestro_resumen()). */
data class ResumenUsuario(
    val id: String, val usuario: String, val nombre: String, val activo: Boolean,
    val enLinea: Boolean, val ultimaConexion: String?,
    val ultima: PuntoUbic?, val tareasPendientes: Int, val alarmasActivas: Int, val alertas24h: Int,
)

/** Detalle de un usuario (maestro_usuario(p_usuario)). */
data class FichaUsuario(
    val id: String, val usuario: String, val nombre: String,
    val tareas: List<TareaRemota>, val sitios: List<SitioMaestro>, val grupos: List<Grupo>,
    val alarmas: List<AlarmaEspejo>, val alertas: List<AlertaReg>, val ubicaciones: List<PuntoUbic>,
) { val ultimaUbicacion get() = ubicaciones.maxByOrNull { it.fecha ?: "" } }

object MaestroLogica {
    val ZONA: ZoneId = ZoneId.of("Europe/Madrid")
    private fun JsonElement?.o() = this as? JsonObject
    private fun JsonObject.txt(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
    private fun JsonObject.ent(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull
    private fun JsonObject.arr(k: String) = this[k] as? JsonArray
    private fun JsonObject.obj(k: String) = this[k] as? JsonObject

    /** Admite la fila directa o una envuelta en {usuarios:[...]} / {resumen:[...]}. */
    private fun filas(el: JsonElement): JsonArray = when (el) {
        is JsonArray -> el
        is JsonObject -> el.arr("usuarios") ?: el.arr("resumen") ?: el.arr("items") ?: JsonArray(emptyList())
        else -> JsonArray(emptyList())
    }

    private fun punto(o: JsonObject?): PuntoUbic? {
        if (o == null) return null
        val lat = o.num("lat") ?: return null
        val lon = o.num("lon") ?: return null
        return PuntoUbic(lat, lon, o.num("precision"), o.txt("fecha") ?: o.txt("creado"))
    }

    fun consentimiento(el: JsonElement): Consentimiento? {
        val o = el.o() ?: return null
        if (o["version"] == null && o["vigente"] == null) return null
        return Consentimiento(o.txt("version") ?: "", o.txt("fecha"), o.bool("vigente") ?: false)
    }

    fun supervision(el: JsonElement): Supervisado {
        val o = el.o() ?: return Supervisado(emptyList(), null)
        val cats = o.arr("categorias")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        return Supervisado(cats, o.txt("ultima_consulta") ?: o.txt("ultima_vista"))
    }

    fun resumen(el: JsonElement): List<ResumenUsuario> = filas(el).mapNotNull { f ->
        val o = f as? JsonObject ?: return@mapNotNull null
        ResumenUsuario(
            o.txt("id") ?: o.txt("usuario_id") ?: return@mapNotNull null,
            o.txt("usuario").orEmpty(), o.txt("nombre").orEmpty(), o.bool("activo") ?: true,
            o.bool("en_linea") ?: false, o.txt("ultima_conexion") ?: o.txt("ultimo_acceso"),
            punto(o.obj("ubicacion") ?: o.obj("ultima_ubicacion")),
            o.ent("tareas_pendientes") ?: 0, o.ent("alarmas_activas") ?: 0, o.ent("alertas_24h") ?: o.ent("alertas") ?: 0,
        )
    }

    fun sitios(arr: JsonArray?): List<SitioMaestro> = arr?.mapNotNull { s ->
        val o = s as? JsonObject ?: return@mapNotNull null
        SitioMaestro(o.txt("nombre").orEmpty(), o.txt("tipo") ?: "otro", o.ent("radio_m") ?: o.ent("radioM") ?: 150)
    } ?: emptyList()

    fun alarmas(arr: JsonArray?): List<AlarmaEspejo> = arr?.mapNotNull { a ->
        val o = a as? JsonObject ?: return@mapNotNull null
        val h = o.ent("hora") ?: return@mapNotNull null
        AlarmaEspejo(h, o.ent("minuto") ?: 0, o.txt("etiqueta").orEmpty(),
            (o.arr("dias")?.mapNotNull { (it as? JsonPrimitive)?.intOrNull } ?: emptyList()).toSet(), o.bool("activa") ?: true)
    } ?: emptyList()

    fun alertas(arr: JsonArray?): List<AlertaReg> = arr?.mapNotNull { a ->
        val o = a as? JsonObject ?: return@mapNotNull null
        AlertaReg(o.txt("tipo") ?: return@mapNotNull null, o.txt("fecha") ?: o.txt("creado"), o.obj("datos"))
    }?.sortedByDescending { it.fecha ?: "" } ?: emptyList()

    fun ubicaciones(arr: JsonArray?): List<PuntoUbic> = arr?.mapNotNull { punto(it as? JsonObject) } ?: emptyList()

    fun ficha(el: JsonElement): FichaUsuario? {
        val o = el.o() ?: return null
        val id = o.txt("id") ?: o.txt("usuario_id") ?: ""
        return FichaUsuario(
            id, o.txt("usuario").orEmpty(), o.txt("nombre").orEmpty(),
            GruposLogica.tareasDe(o.arr("tareas") ?: JsonArray(emptyList()), id),
            sitios(o.arr("sitios")), GruposLogica.gruposDe(o.arr("grupos") ?: JsonArray(emptyList())),
            alarmas(o.arr("alarmas")), alertas(o.arr("alertas")), ubicaciones(o.arr("ubicaciones")),
        )
    }

    /** Texto amable para el tipo de alerta. */
    fun textoTipo(tipo: String): String = when (tipo.lowercase()) {
        "sos", "panico" -> "SOS"
        "caida" -> "Posible caída"
        "geovalla" -> "Entró o salió de un sitio"
        "bateria" -> "Batería baja"
        else -> if (tipo.startsWith("alerta.")) tipo.removePrefix("alerta.").replaceFirstChar { it.uppercase() } else tipo.replaceFirstChar { it.uppercase() }
    }

    /** Fecha/hora local amable; cadena vacía si no se puede. */
    fun horaLocal(iso: String?): String = iso?.let {
        runCatching { Instant.parse(it).atZone(ZONA).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")) }
            .getOrElse { _ -> runCatching { java.time.OffsetDateTime.parse(it).atZoneSameInstant(ZONA).format(DateTimeFormatter.ofPattern("d MMM, HH:mm")) }.getOrDefault("") }
    } ?: ""

    /** jsonb de alarmas para sync_alarmas (máx 100): hora, minuto, etiqueta, dias, activa. */
    fun alarmasAJson(alarmas: List<AlarmaEspejo>): JsonArray = JsonArray(alarmas.take(100).map { a ->
        buildJsonObject {
            put("hora", a.hora); put("minuto", a.minuto); put("etiqueta", a.etiqueta)
            put("dias", JsonArray(a.dias.sorted().map { JsonPrimitive(it) })); put("activa", a.activa)
        }
    })
}

package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

data class Miembro(val id: String, val usuario: String, val nombre: String, val rol: String) { val admin get() = rol == "admin" }
data class Grupo(
    val id: String, val nombre: String, val tipo: String, val radioCercaM: Int, val miRol: String, val comparto: Boolean,
    val invisibleHasta: Instant?, val soloConTareas: Boolean?, val miembros: List<Miembro>,
    val claveCaduca: Instant? = null, val claveUsos: Int? = null,
) { val soyAdmin get() = miRol == "admin" }

/** Invitación pendiente (anadir_miembro ya no mete a nadie: crea una invitación que la persona acepta o rechaza). */
data class Invitacion(val id: String, val grupoNombre: String, val grupoTipo: String, val deNombre: String, val creado: String)

/** Fila de mis_tareas() (grupos v3) o de la tabla tareas (v2). */
data class TareaRemota(
    val id: String, val texto: String, val estado: String, val origen: String, val relacion: String,
    val duenyoNombre: String?, val sitioId: String?, val asignadoNombre: String?, val grupoNombre: String?, val compartida: Boolean, val completadaPorNombre: String?,
)

data class AvisoCerca(val id: String, val texto: String, val creado: String)

enum class Invisible(val texto: String) { UNA_HORA("1 hora"), HASTA_MANANA("Hasta mañana"), UNA_SEMANA("1 semana") }

object GruposLogica {
    val ZONA: ZoneId = ZoneId.of("Europe/Madrid")
    private fun JsonObject.txt(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

    fun instante(t: String?): Instant? = t?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    fun gruposDe(el: JsonElement): List<Grupo> = (el as? JsonArray)?.mapNotNull { g ->
        val o = g as? JsonObject ?: return@mapNotNull null
        Grupo(o.txt("id") ?: return@mapNotNull null, o.txt("nombre").orEmpty(), o.txt("tipo") ?: "familia",
            o.txt("radio_cerca_m")?.toIntOrNull() ?: 300, o.txt("mi_rol") ?: "miembro", o.bool("comparto_ubicacion") ?: false,
            instante(o.txt("invisible_hasta")), o.bool("solo_con_tareas"),
            (o["miembros"] as? JsonArray)?.mapNotNull { m -> (m as? JsonObject)?.let { Miembro(it.txt("id").orEmpty(), it.txt("usuario").orEmpty(), it.txt("nombre").orEmpty(), it.txt("rol") ?: "miembro") } } ?: emptyList(),
            instante(o.txt("clave_caduca")), o.txt("clave_usos_restantes")?.toIntOrNull())
    } ?: emptyList()

    fun tareasDe(el: JsonElement, yo: String): List<TareaRemota> = (el as? JsonArray)?.mapNotNull { t ->
        val o = t as? JsonObject ?: return@mapNotNull null
        val rel = o.txt("relacion") ?: when { o.txt("duenyo") == yo || o.txt("duenyo") == null -> "mia"; o.txt("asignado_a") == yo -> "para_mi"; else -> "grupo" }
        TareaRemota(o.txt("id") ?: return@mapNotNull null, o.txt("texto").orEmpty(), o.txt("estado") ?: "pendiente", o.txt("origen") ?: "app", rel,
            o.txt("duenyo_nombre"), o.txt("sitio_id"), o.txt("asignado_nombre"), o.txt("grupo_nombre"), o.bool("compartida") ?: false, o.txt("completada_por_nombre"))
    } ?: emptyList()

    fun invitacionesDe(el: JsonElement): List<Invitacion> = (el as? JsonArray)?.mapNotNull { a ->
        val o = a as? JsonObject ?: return@mapNotNull null
        Invitacion(o.txt("id") ?: return@mapNotNull null, o.txt("grupo_nombre").orEmpty(), o.txt("grupo_tipo") ?: "familia", o.txt("de_nombre").orEmpty(), o.txt("creado").orEmpty())
    } ?: emptyList()

    fun avisosDe(el: JsonElement): List<AvisoCerca> = (el as? JsonArray)?.mapNotNull { a ->
        val o = a as? JsonObject ?: return@mapNotNull null
        AvisoCerca(o.txt("id") ?: return@mapNotNull null, o.txt("texto").orEmpty(), o.txt("creado").orEmpty())
    } ?: emptyList()

    /** Texto pequeño bajo la tarea: para quién es, de quién viene, si es compartida y quién la completó. */
    fun detalle(t: TareaRemota): String {
        val base = when {
            t.relacion == "mia" && t.compartida -> "Compartida con ${t.grupoNombre ?: "el grupo"}"
            t.relacion == "mia" && t.asignadoNombre != null -> "Para ${t.asignadoNombre}"
            t.relacion == "para_mi" -> "De ${t.duenyoNombre ?: "otro miembro"}"
            t.relacion == "grupo" -> "De ${t.duenyoNombre ?: "otro miembro"} · ${t.grupoNombre ?: "grupo"}"
            else -> ""
        }
        val hecha = if (t.estado == "hecha" && t.completadaPorNombre != null) "hecha por ${t.completadaPorNombre}" else ""
        return listOf(base, hecha).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /** Clave tal como la escribe la gente: sin espacios, en mayúsculas; los guiones se respetan. */
    fun normalizarClave(c: String) = c.trim().uppercase().replace(Regex("\\s+"), "")
    fun claveValida(c: String) = normalizarClave(c).let { it.length in 6..40 && it.all { ch -> ch.isLetterOrDigit() || ch == '-' } }
    fun nombreValido(n: String) = n.trim().length in 1..60

    fun invisibleHasta(o: Invisible, ahora: ZonedDateTime = ZonedDateTime.now(ZONA)): Instant = when (o) {
        Invisible.UNA_HORA -> ahora.plusHours(1)
        Invisible.HASTA_MANANA -> ahora.plusDays(1).withHour(8).withMinute(0).withSecond(0).withNano(0)
        Invisible.UNA_SEMANA -> ahora.plusDays(7)
    }.toInstant()

    fun textoHasta(i: Instant, ahora: ZonedDateTime = ZonedDateTime.now(ZONA)): String {
        val z = i.atZone(ZONA)
        val hora = "%02d:%02d".format(z.hour, z.minute)
        return when (z.toLocalDate()) {
            ahora.toLocalDate() -> "hoy a las $hora"
            ahora.toLocalDate().plusDays(1) -> "mañana a las $hora"
            else -> "el %d/%d a las %s".format(z.dayOfMonth, z.monthValue, hora)
        }
    }

    /** ¿Mando mi posición aproximada en esta vuelta (cada ~15 min)? */
    fun debeMandarPosicion(grupos: List<Grupo>, pausado: Boolean, silencio: Boolean, ahora: Instant = Instant.now()): Boolean =
        !pausado && !silencio && grupos.any { it.comparto && (it.invisibleHasta == null || !it.invisibleHasta.isAfter(ahora)) }

    /** Un admin no puede salir dejando el grupo sin admin si quedan otros miembros. */
    fun puedeSalir(g: Grupo, yo: String): Boolean = !g.soyAdmin || g.miembros.size <= 1 || g.miembros.any { it.admin && it.id != yo }
}

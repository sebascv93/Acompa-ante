package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import java.time.*
import kotlin.math.*

/** Lógica pura (testeable en JVM) de las funciones locales: todo se calcula y se guarda en el móvil, cifrado. */

data class Visita(val sitioId: String, val ts: Long)   // epoch ms

object Franja {
    fun de(h: Int) = when { h < 14 -> "manana"; h < 21 -> "tarde"; else -> "noche" }
}

/** 1) Antes de salir: ruta habitual aprendida por día de la semana + franja. Sin IA: solo cuenta visitas. */
object Ruta {
    fun habitual(visitas: List<Visita>, ahora: ZonedDateTime, zona: ZoneId = ahora.zone, minVeces: Int = 2, semanas: Int = 4, margenMin: Int = 120): List<String> {
        val desde = ahora.minusWeeks(semanas.toLong()).toInstant().toEpochMilli()
        val dia = ahora.dayOfWeek; val minAhora = ahora.hour * 60 + ahora.minute
        return visitas.filter { it.ts >= desde && it.ts < ahora.toInstant().toEpochMilli() }
            .filter { val z = Instant.ofEpochMilli(it.ts).atZone(zona); z.dayOfWeek == dia && Math.abs(z.hour * 60 + z.minute - minAhora) <= margenMin }
            .groupBy { it.sitioId }.mapValues { e -> e.value.map { Instant.ofEpochMilli(it.ts).atZone(zona).toLocalDate() }.distinct().size }
            .filter { it.value >= minVeces }.entries.sortedByDescending { it.value }.map { it.key }
    }
    /** Frase de voz con las tareas de los sitios de la ruta (vacía si no hay tareas: no se molesta). */
    fun aviso(sitios: List<PlaceInfo>): String {
        val con = sitios.filter { it.pendientes > 0 }
        if (con.isEmpty()) return ""
        return "Antes de salir: " + con.joinToString(". ") { "en ${it.nombre}, " + if (it.pendientes == 1) it.tareas[0].lowercase() else "${it.pendientes} tareas" }
    }
}

/** 2) Modo boda/trabajo: lo silenciado se guarda y se resume al quitarlo. */
object Silencio {
    data class Item(val titulo: String, val texto: String)
    fun resumen(items: List<Item>): String = when {
        items.isEmpty() -> "No te perdiste ningún aviso."
        items.size == 1 -> "Mientras tanto hubo un aviso: ${items[0].titulo}."
        else -> "Mientras tanto hubo ${items.size} avisos: " + items.take(5).joinToString("; ") { it.titulo } + if (items.size > 5) " y ${items.size - 5} más." else "."
    }
    fun aJson(l: List<Item>): String = JsonArray(l.map { buildJsonObject { put("t", it.titulo); put("x", it.texto) } }).toString()
    fun deJson(s: String): List<Item> = runCatching { Json.parseToJsonElement(s).jsonArray.map { Item(it.jsonObject["t"]!!.jsonPrimitive.content, it.jsonObject["x"]!!.jsonPrimitive.content) } }.getOrDefault(emptyList())
}

enum class TipoSitio { SUPER, CASA, OTRO;
    companion object { fun de(s: String?) = when (s?.lowercase()) { "super", "supermercado" -> SUPER; "casa" -> CASA; else -> OTRO } } }

/** 3) Compra pendiente: pasó a <1 km del súper con tareas de compra sin parar -> recordarlo al llegar a casa. */
object Compra {
    /** Registra el paso: dentro del radio del súper, con tareas, y en movimiento (no es una parada). */
    fun registrarPaso(pasados: Set<String>, sitio: PlaceInfo, tipo: TipoSitio, parado: Boolean): Set<String> =
        if (tipo == TipoSitio.SUPER && sitio.pendientes > 0 && !parado) pasados + sitio.id else pasados
    /** Si paró en el súper, ya no hace falta recordarlo. */
    fun alParar(pasados: Set<String>, sitioId: String) = pasados - sitioId
    fun alLlegarACasa(pasados: Set<String>, sitios: List<PlaceInfo>): String? {
        val l = sitios.filter { it.id in pasados && it.pendientes > 0 }
        if (l.isEmpty()) return null
        val items = l.flatMap { it.tareas }
        return "Pasaste cerca de ${l.joinToString(" y ") { it.nombre }} sin parar. Te queda: ${items.joinToString(", ")}."
    }
}

/** 4) Aviso de llegada a la pareja (WhatsApp redactado; Sebas pulsa Enviar; nunca en coche). */
object Pareja {
    fun mensaje(sitio: String, nombre: String? = null) = "${nombre?.takeIf { it.isNotBlank() }?.let { "Hola $it, " } ?: "Hola, "}acabo de llegar a $sitio."
    fun puede(telefono: String, enCoche: Boolean, marcado: Boolean) = marcado && !enCoche && Policy.telefonoValido(telefono)
}

/** 5) Dónde aparqué: solo local. Distancia, rumbo y enlace de Maps a pie. */
object Aparcamiento {
    fun rumbo(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val f1 = Math.toRadians(lat1); val f2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(f2); val x = cos(f1) * sin(f2) - sin(f1) * cos(f2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }
    private val pts = listOf("norte", "noreste", "este", "sureste", "sur", "suroeste", "oeste", "noroeste")
    fun cardinal(grados: Double) = pts[((grados + 22.5) / 45).toInt() % 8]
    fun frase(lat: Double, lon: Double, pLat: Double, pLon: Double): String {
        val d = PlaceSelector.distanceM(lat, lon, pLat, pLon).roundToInt()
        return if (d < 25) "Estás junto al coche." else "Tu coche está al ${cardinal(rumbo(lat, lon, pLat, pLon))}, a ${if (d >= 1000) "%.1f km".format(java.util.Locale.US, d / 1000.0) else "$d m"}."
    }
    /** Intent de Maps a pie (google.navigation, mode=w). */
    fun mapsUri(lat: Double, lon: Double) = "google.navigation:q=${"%.6f".format(java.util.Locale.US, lat)},${"%.6f".format(java.util.Locale.US, lon)}&mode=w"
}

/** 6) Listas fijas por sitio con checklist. Llegan en sync_snapshot; los checks son locales y sobreviven a un nuevo snapshot. */
data class ItemLista(val id: String, val texto: String, val hecho: Boolean)
data class Lista(val id: String, val sitioId: String, val titulo: String, val items: List<ItemLista>) {
    val pendientes get() = items.count { !it.hecho }
}
object Listas {
    /** listas_fijas de cada sitio del snapshot: {id lis_…, nombre, clase, elementos[{id,texto,hecho}]}. */
    fun parseSitios(sitios: JsonArray?): List<Lista> = sitios.orEmpty().flatMap { s ->
        val so = s as? JsonObject ?: return@flatMap emptyList<Lista>()
        val sid = so["id"]?.jsonPrimitive?.contentOrNull ?: return@flatMap emptyList<Lista>()
        (so["listas_fijas"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            Lista(id, sid, o["nombre"]?.jsonPrimitive?.contentOrNull ?: "Lista",
                (o["elementos"] as? JsonArray).orEmpty().mapNotNull { i -> (i as? JsonObject)?.let { io ->
                    ItemLista(io["id"]?.jsonPrimitive?.contentOrNull ?: return@let null, io["texto"]?.jsonPrimitive?.contentOrNull ?: "", io["hecho"]?.jsonPrimitive?.booleanOrNull ?: false) } })
        }
    }
    fun parse(arr: JsonArray?): List<Lista> = arr.orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        Lista(id, o["id_sitio"]?.jsonPrimitive?.contentOrNull ?: "", o["titulo"]?.jsonPrimitive?.contentOrNull ?: "Lista",
            (o["items"] as? JsonArray).orEmpty().mapNotNull { i -> (i as? JsonObject)?.let { io ->
                ItemLista(io["id"]?.jsonPrimitive?.contentOrNull ?: return@let null, io["texto"]?.jsonPrimitive?.contentOrNull ?: "", io["hecho"]?.jsonPrimitive?.booleanOrNull ?: false) } })
    }
    /** Conserva lo marcado en el móvil cuando llega un snapshot nuevo (por id de ítem). */
    fun fusionar(nuevas: List<Lista>, viejas: List<Lista>): List<Lista> {
        val hechos = viejas.flatMap { l -> l.items.filter { it.hecho }.map { l.id + "/" + it.id } }.toSet()
        return nuevas.map { l -> l.copy(items = l.items.map { it.copy(hecho = it.hecho || (l.id + "/" + it.id) in hechos) }) }
    }
    fun aviso(l: List<Lista>): String? {
        val p = l.filter { it.pendientes > 0 }
        return if (p.isEmpty()) null else p.joinToString(" · ") { "${it.titulo}: ${it.pendientes} pendiente${if (it.pendientes == 1) "" else "s"}" }
    }
    fun aJson(l: List<ItemLista>): String = JsonArray(l.map { buildJsonObject { put("id", it.id); put("texto", it.texto); put("hecho", it.hecho) } }).toString()
    fun itemsDeJson(s: String): List<ItemLista> = runCatching { Json.parseToJsonElement(s).jsonArray.map { val o = it.jsonObject
        ItemLista(o["id"]!!.jsonPrimitive.content, o["texto"]!!.jsonPrimitive.content, o["hecho"]!!.jsonPrimitive.boolean) } }.getOrDefault(emptyList())
}

/** 7) Rutinas por reglas: mismo sitio, mismo día de la semana, 3 semanas seguidas -> proponer tarea fija. */
object Rutinas {
    data class Propuesta(val sitioId: String, val dia: DayOfWeek) { val clave get() = "$sitioId/${dia.name}" }
    val DIAS_ES = mapOf(DayOfWeek.MONDAY to "lunes", DayOfWeek.TUESDAY to "martes", DayOfWeek.WEDNESDAY to "miércoles", DayOfWeek.THURSDAY to "jueves",
        DayOfWeek.FRIDAY to "viernes", DayOfWeek.SATURDAY to "sábado", DayOfWeek.SUNDAY to "domingo")
    val DIAS_PROTO = mapOf(DayOfWeek.MONDAY to "LU", DayOfWeek.TUESDAY to "MA", DayOfWeek.WEDNESDAY to "MI", DayOfWeek.THURSDAY to "JU",
        DayOfWeek.FRIDAY to "VI", DayOfWeek.SATURDAY to "SA", DayOfWeek.SUNDAY to "DO")

    /** 3 visitas (días distintos) al mismo sitio en el mismo día de la semana dentro de las últimas 4 semanas; no hace falta que sean seguidas. */
    fun detectar(visitas: List<Visita>, zona: ZoneId, descartadas: Set<String> = emptySet(), minVeces: Int = 3,
                 semanas: Int = 4, ahoraMs: Long = System.currentTimeMillis()): List<Propuesta> {
        val desde = ahoraMs - semanas * 7L * 86400_000L
        return visitas.filter { it.ts in desde..ahoraMs }.groupBy { it.sitioId }.flatMap { (sitio, vs) ->
            vs.map { Instant.ofEpochMilli(it.ts).atZone(zona).toLocalDate() }.distinct().groupBy { it.dayOfWeek }
                .filter { it.value.size >= minVeces }.map { Propuesta(sitio, it.key) }
        }.filter { it.clave !in descartadas }
    }
    fun texto(p: Propuesta, nombreSitio: String) = "Sueles ir a $nombreSitio los ${DIAS_ES[p.dia]}. ¿Quieres una tarea fija?"
    /** Evento al bot: SOLO ids y día, nunca texto libre. */
    fun evento(p: Propuesta): JsonObject = Proto.propuestaAceptada(p.sitioId, DIAS_PROTO[p.dia]!!)
}

/** 8) Resumen nocturno. */
object Resumen {
    fun nocturno(tareas: List<String>, listas: List<Lista>, silenciados: List<Silencio.Item> = emptyList()): String {
        val partes = ArrayList<String>()
        partes += if (tareas.isEmpty()) "No tienes tareas pendientes." else "Para mañana te quedan ${tareas.size} tarea${if (tareas.size == 1) "" else "s"}: " + tareas.take(4).joinToString(", ") + if (tareas.size > 4) " y más." else "."
        if (silenciados.isNotEmpty()) partes += "Silenciaste ${silenciados.size} aviso${if (silenciados.size == 1) "" else "s"}: " + silenciados.take(3).joinToString(", ") { it.titulo } + "."
        Listas.aviso(listas)?.let { partes += "Listas pendientes: $it." }
        return "Resumen de hoy. " + partes.joinToString(" ")
    }
    /** Milisegundos hasta la próxima hora hh:mm (WorkManager). */
    fun retrasoHasta(ahora: ZonedDateTime, minutoDelDia: Int): Long {
        var t = ahora.toLocalDate().atStartOfDay(ahora.zone).plusMinutes(minutoDelDia.toLong())
        if (!t.isAfter(ahora)) t = t.plusDays(1)
        return Duration.between(ahora, t).toMillis()
    }
}

/** 9) Pausa de privacidad: no se detectan sitios. */
object Pausa {
    sealed class Opcion { object UnaHora : Opcion(); object CuatroHoras : Opcion(); object HastaManana : Opcion(); data class Minutos(val m: Int) : Opcion() }
    fun hasta(o: Opcion, ahora: ZonedDateTime, horaManana: Int = 7): Long = when (o) {
        Opcion.UnaHora -> ahora.plusHours(1)
        Opcion.CuatroHoras -> ahora.plusHours(4)
        Opcion.HastaManana -> ahora.toLocalDate().plusDays(1).atTime(horaManana, 0).atZone(ahora.zone)
        is Opcion.Minutos -> ahora.plusMinutes(o.m.coerceIn(1, 7 * 24 * 60).toLong())
    }.toInstant().toEpochMilli()
    fun activa(hasta: Long, ahoraMs: Long) = hasta > ahoraMs
    fun restante(hasta: Long, ahoraMs: Long): String {
        val m = ((hasta - ahoraMs) / 60000).coerceAtLeast(0)
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }
}


/** B7: el widget oculta el texto de la tarea si el móvil está bloqueado, salvo que Sebas lo active en Ajustes (por defecto oculto). */
object WidgetTexto {
    fun visible(texto: String?, hayPendientes: Boolean, bloqueado: Boolean, mostrarEnBloqueo: Boolean): String {
        if (bloqueado && !mostrarEnBloqueo) return if (hayPendientes) "Hay tareas pendientes" else "Sin tareas pendientes"
        return texto?.takeIf { it.isNotBlank() } ?: if (hayPendientes) "Hay tareas pendientes" else "Sin tareas pendientes"
    }
}

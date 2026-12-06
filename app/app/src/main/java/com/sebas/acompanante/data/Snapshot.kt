package com.sebas.acompanante.data

import android.content.Context
import com.sebas.acompanante.logic.Listas
import com.sebas.acompanante.logic.Proto
import kotlinx.serialization.json.*

/** sync_snapshot / actualizar_cache del bot = fuente de verdad. Reemplaza sitios, tareas y listas de golpe. */
object Snapshot {
    class Parsed(val version: Int, val places: List<PlaceEntity>, val tasks: List<TaskEntity>, val lists: List<com.sebas.acompanante.logic.Lista>)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    fun parse(a: Proto.Accion): Parsed {
        val personas = a.arr("personas").orEmpty().mapNotNull { it as? JsonObject }.associateBy { it.s("id") ?: "" }
        val places = a.arr("sitios").orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.s("id") ?: return@mapNotNull null
            val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val lon = (o["lon"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val per = personas[o.s("id_persona") ?: ""]
            PlaceEntity(id, o.s("nombre") ?: id, (o["alias"] as? JsonArray).orEmpty().joinToString("|") { it.jsonPrimitive.content },
                per?.s("nombre") ?: "", o.s("id_persona") ?: "", per?.s("telefono_whatsapp") ?: "", lat, lon,
                (o["radio_metros"] as? JsonPrimitive)?.intOrNull ?: 1000, (o["activo"] as? JsonPrimitive)?.booleanOrNull ?: true,
                o.s("tipo") ?: "otro")
        }
        val tasks = a.arr("tareas").orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.s("id") ?: return@mapNotNull null
            val d = o["disparador"] as? JsonObject
            TaskEntity(id, o.s("texto") ?: "", o.s("estado") ?: "pendiente",
                if (d?.s("tipo") == "sitio") d.s("id_sitio") ?: "" else "", o.s("id_persona_relacionada") ?: "", d?.s("tipo") ?: "")
        }
        return Parsed(a.i("version") ?: 0, places, tasks, Listas.parseSitios(a.arr("sitios")))
    }

    suspend fun aplicar(c: Context, a: Proto.Accion) {
        val p = parse(a); val db = AppDb.get(c)
        val viejas = db.lists().all().map { com.sebas.acompanante.logic.Lista(it.id, it.sitioId, it.titulo, Listas.itemsDeJson(it.itemsJson)) }
        val listas = Listas.fusionar(p.lists, viejas)
        db.replaceAll(p.places, p.tasks, listas.map { ListEntity(it.id, it.sitioId, it.titulo, Listas.aJson(it.items)) })
        Settings(c).versionCache = p.version
        com.sebas.acompanante.sensors.GeofenceManager.sync(c)
    }
}

package com.sebas.acompanante.logic

import kotlin.math.*

data class PlaceInfo(val id: String, val nombre: String, val alias: List<String> = emptyList(), val persona: String = "",
                     val lat: Double, val lon: Double, val radioM: Int = 1000, val tareas: List<String> = emptyList(),
                     val tipo: TipoSitio = TipoSitio.OTRO, val avisaPareja: Boolean = false, val telefono: String = "") {
    val pendientes get() = tareas.size
}

sealed class Decision {
    object Nada : Decision()
    data class Avisar(val place: PlaceInfo) : Decision()
    /** Varios sitios cercanos con tareas: preguntar a cuál va. Ya ordenados por prioridad. */
    data class Preguntar(val opciones: List<PlaceInfo>) : Decision()
}

object PlaceSelector {
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }

    /** Sitios cuyo radio contiene la posición. La posición solo existe en el móvil. */
    fun dentro(lat: Double, lon: Double, places: List<PlaceInfo>): List<PlaceInfo> =
        places.filter { distanceM(lat, lon, it.lat, it.lon) <= it.radioM }

    /** Prioridad: primero los sitios con más tareas y luego el más cercano. La primera es la de FailPolicy.FIRST_OPTION. */
    fun ordenar(lat: Double, lon: Double, l: List<PlaceInfo>): List<PlaceInfo> =
        l.sortedWith(compareByDescending<PlaceInfo> { it.pendientes }.thenBy { distanceM(lat, lon, it.lat, it.lon) })

    /**
     * Reglas de producto (Moda + Lumi): sin tareas no se avisa; "¿a cuál vas?" solo si ≥2 sitios cercanos tienen tareas.
     */
    fun decidir(lat: Double, lon: Double, dentro: List<PlaceInfo>): Decision {
        val conTareas = ordenar(lat, lon, dentro.filter { it.pendientes > 0 })
        return when (conTareas.size) {
            0 -> Decision.Nada
            1 -> Decision.Avisar(conTareas[0])
            else -> Decision.Preguntar(conTareas)
        }
    }
}

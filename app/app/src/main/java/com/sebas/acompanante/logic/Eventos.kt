package com.sebas.acompanante.logic

import kotlinx.serialization.json.*

/** Constructores puros de los cuerpos de evento (PROTOCOLO 1.1.0 §7). Sin coordenadas; solo ids. */
object Eventos {
    private fun act(enCoche: Boolean, def: String = "WALKING") = if (enCoche) "IN_VEHICLE" else def
    fun movimientoIniciado(enCoche: Boolean, ids: List<String>) = Proto.cuerpo("movimiento_iniciado") {
        put("actividad", act(enCoche)); put("duracion_movimiento_s", 60); put("en_coche", enCoche)
        if (ids.isNotEmpty()) putJsonArray("ids_sitios") { ids.forEach { add(it) } }
    }
    fun geofenceEntrada(ids: List<String>, enCoche: Boolean) = Proto.cuerpo("geofence_entrada") {
        putJsonArray("ids_sitios") { ids.distinct().forEach { add(it) } }; put("en_coche", enCoche); put("actividad", act(enCoche))
    }
    fun cocheInicio() = Proto.cuerpo("coche_inicio") { put("actividad", "IN_VEHICLE"); put("fuente", "fusion") }
    fun cocheFin(ids: List<String> = emptyList()) = Proto.cuerpo("coche_fin") {
        put("actividad", "WALKING"); put("fuente", "fusion")
        if (ids.isNotEmpty()) putJsonArray("ids_sitios") { ids.distinct().forEach { add(it) } }
    }
    fun latido(bateria: Int, enCoche: Boolean, versionSnapshot: Int, permisosOk: Boolean) = Proto.cuerpo("latido") {
        put("bateria_pct", bateria.coerceIn(0, 100)); put("en_coche", enCoche); put("actividad", act(enCoche, "UNKNOWN"))
        put("version_snapshot", versionSnapshot); put("permisos_ok", permisosOk)
    }
    fun sincronizacion(motivo: String, versionSnapshot: Int, faltantes: List<String>) = Proto.cuerpo("sincronizacion") {
        put("motivo", motivo); put("version_snapshot", versionSnapshot); put("permisos_ok", faltantes.isEmpty())
        putJsonArray("permisos_faltantes") { faltantes.forEach { add(it) } }
    }
    fun accionResultado(idAccion: String, tipo: String, res: String, detalle: String?) = Proto.cuerpo("accion_resultado") {
        put("id_accion", idAccion); put("tipo_accion_original", tipo); put("resultado", res)
        detalle?.let { put("detalle", it) }; put("marca_tiempo_ejecucion", Proto.ahora())
    }
}

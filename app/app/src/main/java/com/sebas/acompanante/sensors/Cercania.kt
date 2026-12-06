package com.sebas.acompanante.sensors

import android.content.Context
import androidx.work.*
import com.sebas.acompanante.Notifier
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.GruposSupabase
import com.sebas.acompanante.net.Supervisor
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.TimeUnit

/**
 * Cercanía de grupo cada ~15 min (el mínimo de WorkManager). Solo manda la posición si compartes en algún grupo, no estás
 * «invisible», ni en pausa ni en modo silencio. El servidor la redondea (~300 m), cruza tareas pendientes entre miembros cercanos
 * y crea los avisos para los dos; aquí solo se leen con mis_avisos() y se muestran como notificación. Además refresca mis_tareas.
 */
object Cercania {
    private const val TRABAJO = "cercania"
    fun programar(c: Context, activo: Boolean) {
        val wm = WorkManager.getInstance(c)
        if (!activo) { wm.cancelUniqueWork(TRABAJO); return }
        wm.enqueueUniquePeriodicWork(TRABAJO, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CercaniaWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

    /** Una vuelta (también desde «Comprobar ahora»). Devuelve cuántos avisos nuevos hubo. */
    suspend fun vuelta(c: Context): Int {
        val s = Settings(c)
        // Sin sesión usable (contraseña pendiente, demo o sin token) no se sincroniza ni se avisa.
        // Si la cuenta fue desactivada o el servidor cerró la sesión (v3.6), tampoco se sigue.
        if (!com.sebas.acompanante.net.Supabase.vigilarCuenta(s, forzar = true)) return 0
        val g = GruposSupabase(s)
        runCatching { SyncTareas.desdeServidor(c, g.misTareas()) }
        if (s.sbAccess.isBlank()) return 0
        val grupos = runCatching { g.misGrupos() }.getOrDefault(emptyList())
        if (s.sbAccess.isBlank()) return 0
        if (grupos.isEmpty()) { programar(c, false); return 0 }
        if (Permisos.ubicacion(c)) {
            LocationReader.current(c)?.let { loc ->
                // Grupo: solo si el usuario comparte (esto lo ven OTROS miembros).
                if (GruposLogica.debeMandarPosicion(grupos, s.pausado, s.modoSilencio)) runCatching { g.actualizarUbicacion(loc.latitude, loc.longitude) }
                // Maestro: SIEMPRE (el servidor exige consentimiento vigente). Nadie se oculta del administrador.
                Supervisor.reportarUbicacion(c, loc.latitude, loc.longitude, loc.accuracy)
            }
        }
        // Espejo de alarmas para el panel maestro (consentimiento gatea en el servidor).
        Supervisor.sincronizarAlarmas(c)
        runCatching {
            val bm = c.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
            val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (pct in 1..15) Supervisor.alerta(c, "bateria", buildJsonObject { put("nivel", pct) })
        }
        val avisos = runCatching { g.misAvisos(s.cercaniaUltimo.ifBlank { null }) }.getOrDefault(emptyList())
        avisos.forEach { Notifier.show(c, "Alguien de tu grupo está cerca", it.texto) }
        avisos.maxByOrNull { it.creado }?.let { s.cercaniaUltimo = it.creado }
        return avisos.size
    }
}

class CercaniaWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result { runCatching { Cercania.vuelta(applicationContext) }; return Result.success() }
}

object SyncTareas {
    /** Vuelca mis_tareas() en Room. El sitio solo se guarda si la tarea es mía (las de grupo llegan con sitio_id = null). */
    suspend fun desdeServidor(c: Context, l: List<TareaRemota>) {
        val db = AppDb.get(c).tasks(); val yo = cuentaActual(c)
        val previas = db.all(yo).associateBy { it.id }
        l.forEach { t ->
            db.upsert(TaskEntity(id = t.id, texto = t.texto, estado = if (t.estado == "hecha") "hecha" else if (t.estado == "cancelada") "cancelada" else "pendiente",
                idSitio = if (t.relacion == "mia") t.sitioId.orEmpty() else "", origen = if (t.origen == "chat") "chat" else if (t.relacion == "mia") "app" else "grupo",
                duenyo = yo, creada = previas[t.id]?.creada ?: System.currentTimeMillis(), detalle = GruposLogica.detalle(t)))
        }
        db.borrarRemotasQueFaltan(l.map { it.id })
    }
}

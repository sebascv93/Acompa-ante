package com.sebas.acompanante

import android.content.Context
import android.content.Intent
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Silencio

/** Punto único de salida de avisos: respeta el modo boda/trabajo (silencia y guarda para el resumen). */
object Avisos {
    suspend fun emitir(c: Context, titulo: String, cuerpo: String, voz: String?, tap: Intent? = null,
                       botones: List<Notifier.Boton> = emptyList(), privado: Boolean = false, urgente: Boolean = false) {
        val s = Settings(c)
        if (s.modoSilencio && !urgente) {
            s.silenciados = Silencio.aJson(Silencio.deJson(s.silenciados) + Silencio.Item(titulo, cuerpo)); return
        }
        Notifier.show(c, titulo, cuerpo.ifBlank { "Toca para ver" }, tap, botones, privado)
        if (!voz.isNullOrBlank()) Engine.decir(c, voz, urgente)
    }

    /** [minutos] = hora de fin opcional (null/0 = hasta que lo quites). */
    fun activarSilencio(c: Context, minutos: Int? = null) {
        val s = Settings(c); s.modoSilencio = true
        val wm = androidx.work.WorkManager.getInstance(c)
        if (minutos != null && minutos > 0) {
            s.silencioHasta = System.currentTimeMillis() + minutos * 60_000L
            wm.enqueueUniqueWork("silencio_fin", androidx.work.ExistingWorkPolicy.REPLACE, androidx.work.OneTimeWorkRequestBuilder<com.sebas.acompanante.sensors.SilencioFinWorker>()
                .setInitialDelay(minutos.toLong(), java.util.concurrent.TimeUnit.MINUTES).build())
        } else { s.silencioHasta = 0; wm.cancelUniqueWork("silencio_fin") }
        Tile.refrescar(c)
    }

    /** Al quitarlo: resume por voz (y por notificación) lo que se silenció y ejecuta lo aplazado. */
    suspend fun desactivarSilencio(c: Context) {
        val s = Settings(c); s.modoSilencio = false; s.silencioHasta = 0
        androidx.work.WorkManager.getInstance(c).cancelUniqueWork("silencio_fin")
        val items = Silencio.deJson(s.silenciados); s.silenciados = "[]"
        val t = Silencio.resumen(items)
        Notifier.show(c, "Modo silencio terminado", t)
        Engine.decir(c, t)
        if (!s.inVehicle) Engine.alBajar(c)
        Tile.refrescar(c)
    }
}

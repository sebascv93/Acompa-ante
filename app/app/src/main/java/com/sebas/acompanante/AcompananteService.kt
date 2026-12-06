package com.sebas.acompanante

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.sensors.Permisos

/**
 * ÚNICO servicio en primer plano (tipo location|microphone, según permisos concedidos). Solo se arranca con la app visible
 * (Android 14+ no deja iniciar un FGS de micrófono desde segundo plano). Mantiene vivo el proceso para preguntar por voz.
 */
class AcompananteService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "STOP") { Settings(this).serviceOn = false; activo = false; stopSelf(); return START_NOT_STICKY }
        Notifier.ensureChannels(this)
        val n = NotificationCompat.Builder(this, Notifier.CH_SERVICIO).setSmallIcon(R.drawable.ic_mono).setContentTitle("Acompañante activo")
            .setContentText("Atento a tus sitios. Sin seguirte con GPS continuo.").setOngoing(true)
            .addAction(0, "Parar", android.app.PendingIntent.getService(this, 1, Intent(this, AcompananteService::class.java).setAction("STOP"), android.app.PendingIntent.FLAG_IMMUTABLE)).build()
        var tipo = 0
        if (Build.VERSION.SDK_INT >= 29) {
            if (Permisos.ubicacion(this)) tipo = tipo or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (Permisos.microfono(this)) tipo = tipo or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            if (Build.VERSION.SDK_INT >= 29 && tipo != 0) ServiceCompat.startForeground(this, 77, n, tipo) else startForeground(77, n)
            activo = true
        } catch (e: Exception) { activo = false; stopSelf() }
        return START_STICKY
    }
    override fun onDestroy() { activo = false; super.onDestroy() }
    companion object {
        @Volatile var activo = false
        fun start(c: Context) { Settings(c).serviceOn = true; androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, AcompananteService::class.java)) }
        fun stop(c: Context) { c.startService(Intent(c, AcompananteService::class.java).setAction("STOP")) }
    }
}

package com.acompanante.voz

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Mantiene vivo el proceso (pantalla apagada) para TTS y reconocimiento.
 * SI LA APP YA TIENE un servicio en primer plano de ubicación/geofences, NO uses este:
 * añade `microphone` a su foregroundServiceType (ver NOTAS_INTEGRACION.md).
 *
 * IMPORTANTE (Android 14+): el tipo `microphone` solo se puede iniciar con la app VISIBLE
 * (o en otras excepciones). Arrancar desde segundo plano lanza excepción: aquí se degrada a
 * solo `location` (solo hablar, sin escuchar).
 */
class VoiceForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopForegroundCompat(); stopSelf(); return START_NOT_STICKY }
        val wantMic = intent?.getBooleanExtra(EXTRA_MIC, false) == true
        val notif = buildNotification()
        micActive = false
        if (!tryStart(notif, withMic = wantMic)) { tryStart(notif, withMic = false) || run { stopSelf(); false } }
        return START_NOT_STICKY
    }

    private fun tryStart(n: Notification, withMic: Boolean): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                var type = 0
                if (hasLocation()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                if (withMic && Build.VERSION.SDK_INT >= 30 && hasMic()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                // Sin permiso de ubicación, location fallaría en 14+: usar mediaPlayback como mínimo para TTS.
                if (type == 0) type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
                androidx.core.app.ServiceCompat.startForeground(this, NOTIF_ID, n, type)
                micActive = withMic && (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
            } else startForeground(NOTIF_ID, n)
            true
        } catch (e: RuntimeException) { // SecurityException / ForegroundServiceStartNotAllowedException
            false
        }
    }

    private fun hasLocation() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Modo coche", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now) // TODO: icono de Moda
            .setContentTitle("Acompañante activo")
            .setContentText("Avisos por voz mientras conduces")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .build()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    companion object {
        const val ACTION_STOP = "com.acompanante.voz.STOP"
        const val EXTRA_MIC = "mic"
        private const val CHANNEL = "voz_modo_coche"
        private const val NOTIF_ID = 4201
        /** true si el servicio se levantó con tipo micrófono (la escucha con pantalla apagada es viable). */
        @Volatile var micActive: Boolean = false
            private set

        /** Llamar con la app VISIBLE (p. ej. al activar "modo coche" o al abrirla) para poder usar el micrófono después. */
        fun start(context: Context, withMic: Boolean) {
            ContextCompat.startForegroundService(
                context, Intent(context, VoiceForegroundService::class.java).putExtra(EXTRA_MIC, withMic)
            )
        }
        fun stop(context: Context) {
            context.startService(Intent(context, VoiceForegroundService::class.java).setAction(ACTION_STOP))
        }
    }
}

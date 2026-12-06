package com.sebas.acompanante.alarma

import android.app.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.*
import android.os.*
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import com.sebas.acompanante.Notifier
import com.sebas.acompanante.data.Settings

/**
 * v2 Super Despertador.
 * 1) Al sonar: alarma normal DENTRO de la app (sonido de alarma del sistema, volumen alto, pantalla completa «Apagar»).
 * 2) Si el Super modo está activo y nadie la apaga en [Alarma.esperaMin] minutos (y, si se pide, el móvil no se ha movido),
 *    escala: pide/usa el Bluetooth elegido y reproduce la mezcla de alarmas a tope por ese altavoz.
 * Limitación conocida: Android no deja a una app encender el Bluetooth sin confirmación del usuario (desde Android 13);
 * si está apagado se muestra un aviso para encenderlo, y mientras tanto la mezcla suena por el altavoz del móvil.
 */
class AlarmaService : Service(), SensorEventListener {
    companion object {
        const val ACCION_SONAR = "com.sebas.acompanante.SONAR"
        const val ACCION_APAGAR = "com.sebas.acompanante.APAGAR_ALARMA"
        const val ACCION_ESCALAR = "com.sebas.acompanante.ESCALAR"
        const val CANAL = "alarma_v2"
        @Volatile var sonando: String? = null
        @Volatile var escalada = false

        fun apagar(c: Context) { c.startService(Intent(c, AlarmaService::class.java).setAction(ACCION_APAGAR)) }
    }

    private var normal: android.media.Ringtone? = null
    private var mezcla: MezclaAlarmas? = null
    private var wake: PowerManager.WakeLock? = null
    private val h = Handler(Looper.getMainLooper())
    private var alarma: Alarma? = null
    private var movimientoDetectado = false
    private var base: FloatArray? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACCION_APAGAR -> { terminar(); return START_NOT_STICKY }
            ACCION_ESCALAR -> { escalar(); return START_STICKY }
            else -> {
                val id = i?.getStringExtra("id") ?: ""
                val a = Alarmas.lista(this).firstOrNull { it.id == id } ?: Alarma(id.ifBlank { "prueba" }, 0, 0, "Alarma de prueba")
                sonar(a)
            }
        }
        return START_STICKY
    }

    private fun canal() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null) nm.createNotificationChannel(
            NotificationChannel(CANAL, "Despertador", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(true); setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
    }

    private fun notificacion(a: Alarma, texto: String): Notification {
        canal()
        val full = PendingIntent.getActivity(this, 7, Intent(this, AlarmaPantalla::class.java).putExtra("id", a.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 8, Intent(this, AlarmaService::class.java).setAction(ACCION_APAGAR), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CANAL).setSmallIcon(com.sebas.acompanante.R.drawable.ic_despertador_filled)
            .setContentTitle("⏰ %02d:%02d %s".format(a.hora, a.minuto, a.etiqueta)).setContentText(texto)
            .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX).setOngoing(true)
            .setFullScreenIntent(full, true).setContentIntent(full)
            .addAction(0, "Apagar", off).build()
    }

    private fun primerPlano(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(4201, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(4201, n)
    }

    private fun sonar(a: Alarma) {
        alarma = a; sonando = a.id; escalada = false; movimientoDetectado = false; base = null
        primerPlano(notificacion(a, "¡Buenos días! Toca para apagar la alarma."))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "acompanante:alarma").also { it.acquire(60 * 60_000L) }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        normal = RingtoneManager.getRingtone(this, uri)?.also {
            it.audioAttributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
            if (Build.VERSION.SDK_INT >= 28) it.isLooping = true
            it.play()
        }
        vibrar()
        runCatching { startActivity(Intent(this, AlarmaPantalla::class.java).putExtra("id", a.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (a.superModo) {
            if (a.detectarMovimiento) getSystemService(SensorManager::class.java).let { sm ->
                sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
            h.postDelayed({ comprobarEscalado() }, a.esperaMin.coerceIn(1, 60) * 60_000L)
        }
        // Repetir: programar el siguiente disparo (o desactivar si era de una vez)
        if (a.id != "prueba") {
            if (a.dias.isEmpty()) Alarmas.guardar(this, Alarmas.lista(this).map { if (it.id == a.id) it.copy(activa = false) else it })
            else Alarmas.programar(this, a)
        }
    }

    private fun vibrar() {
        val v = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as Vibrator
        runCatching { v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()) }
    }

    private fun comprobarEscalado() {
        val a = alarma ?: return
        if (a.detectarMovimiento && movimientoDetectado) {
            // Se movió: le damos otra espera antes de escalar
            movimientoDetectado = false
            h.postDelayed({ comprobarEscalado() }, a.esperaMin.coerceIn(1, 60) * 60_000L)
            return
        }
        escalar()
    }

    private fun escalar() {
        val a = alarma ?: return
        if (escalada) return
        escalada = true
        val s = Settings(this)
        val bt = getSystemService(BluetoothManager::class.java)?.adapter
        var texto = "Súper despertador: alarma a tope"
        if (bt != null && !bt.isEnabled) {
            texto = "Súper despertador: el Bluetooth está apagado; suena por el altavoz del móvil"
            Notifier.show(this, "Súper despertador", "Enciende el Bluetooth para que suene por ${s.btNombre.ifBlank { "tu altavoz" }}.")
        }
        mezcla = MezclaAlarmas(this).also { it.empezar(s.btDireccion) }
        primerPlano(notificacion(a, texto))
        runCatching { startActivity(Intent(this, AlarmaPantalla::class.java).putExtra("id", a.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun terminar() {
        h.removeCallbacksAndMessages(null)
        runCatching { normal?.stop() }; normal = null
        mezcla?.parar(); mezcla = null
        runCatching { getSystemService(SensorManager::class.java).unregisterListener(this) }
        runCatching { if (wake?.isHeld == true) wake?.release() }
        val v = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as Vibrator
        runCatching { v.cancel() }
        sonando = null; escalada = false; alarma = null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { terminar(); super.onDestroy() }

    // Acelerómetro: si la magnitud cambia claramente respecto a la inicial, hubo movimiento.
    override fun onSensorChanged(e: SensorEvent) {
        val m = kotlin.math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        val b = base
        if (b == null) { base = floatArrayOf(m); return }
        if (kotlin.math.abs(m - b[0]) > 1.8f) movimientoDetectado = true
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

class AlarmaReceiver : BroadcastReceiver() {
    companion object { const val ACCION_SONAR = "com.sebas.acompanante.ALARMA" }
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) { Alarmas.reprogramarTodas(c); return }
        val s = Intent(c, AlarmaService::class.java).setAction(AlarmaService.ACCION_SONAR).putExtra("id", i.getStringExtra("id"))
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s) else c.startService(s)
    }
}

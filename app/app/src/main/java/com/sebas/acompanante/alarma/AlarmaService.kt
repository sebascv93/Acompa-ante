package com.sebas.acompanante.alarma

import android.app.*
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.*
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.*
import androidx.core.app.NotificationCompat
import com.sebas.acompanante.Notifier
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Despertar

/**
 * PR4 Súper despertador.
 * 1) Al sonar: alarma normal de la app (tono de alarma, vibración) y notificación con PANTALLA COMPLETA (full-screen intent).
 *    No se abre ninguna actividad desde segundo plano (Android 10+ lo bloquea; en Android 14+ el full-screen intent necesita
 *    el permiso especial USE_FULL_SCREEN_INTENT, que comprobamos con [puedePantallaCompleta]).
 * 2) Regla «no se ha despertado» ([Despertar.decidir]): escala si a los 3 min nadie la ha apagado, o si se apagó pero a los 5 min
 *    no ha habido movimiento, ni desbloqueo (ACTION_USER_PRESENT), ni «Estoy despierto».
 * 3) Al escalar: mezcla de alarmas por el altavoz Bluetooth elegido de antemano si está conectado; si no, por el del móvil.
 *    Volumen máximo SOLO si se aceptó el aviso en el Despertador; si no, ~80 %. Con auriculares, tope del 50 %.
 * Android no deja encender el Bluetooth sin confirmación del usuario: si está apagado, suena por el móvil y se avisa.
 */
class AlarmaService : Service(), SensorEventListener {
    enum class Fase { SONANDO, CONFIRMAR, ESCALADA }

    companion object {
        const val ACCION_SONAR = "com.sebas.acompanante.SONAR"
        const val ACCION_APAGAR = "com.sebas.acompanante.APAGAR_ALARMA"
        const val ACCION_DESPIERTO = "com.sebas.acompanante.DESPIERTO"
        const val ACCION_ESCALAR = "com.sebas.acompanante.ESCALAR"
        const val CANAL = "alarma_v2"
        private const val NOTIF = 4201
        @Volatile var sonando: String? = null
        @Volatile var fase: Fase = Fase.SONANDO
        @Volatile var salidaTexto: String = ""
        val escalada get() = fase == Fase.ESCALADA

        fun apagar(c: Context) { c.startService(Intent(c, AlarmaService::class.java).setAction(ACCION_APAGAR)) }
        fun despierto(c: Context) { c.startService(Intent(c, AlarmaService::class.java).setAction(ACCION_DESPIERTO)) }
        fun probar(c: Context) {
            val i = Intent(c, AlarmaService::class.java).setAction(ACCION_SONAR).putExtra("id", "prueba")
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        /** Android 14+: el usuario puede quitar el permiso de pantalla completa (Ajustes > Apps > Acceso especial). */
        fun puedePantallaCompleta(c: Context): Boolean =
            Build.VERSION.SDK_INT < 34 || c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        fun abrirAjustePantallaCompleta(c: Context) {
            val i = if (Build.VERSION.SDK_INT >= 34) Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + c.packageName))
                else Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, c.packageName)
            runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private var normal: android.media.Ringtone? = null
    private var mezcla: MezclaAlarmas? = null
    private var wake: PowerManager.WakeLock? = null
    private val h = Handler(Looper.getMainLooper())
    private var alarma: Alarma? = null
    private var estado = Despertar.Estado(0)
    private var base: Float? = null
    private var desbloqueo: BroadcastReceiver? = null

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACCION_APAGAR -> { apagarPulsado(); return if (sonando == null) START_NOT_STICKY else START_STICKY }
            ACCION_DESPIERTO -> { estado = estado.copy(confirmado = true); terminar(); return START_NOT_STICKY }
            ACCION_ESCALAR -> { escalar(); return START_STICKY }
            else -> {
                val id = i?.getStringExtra("id") ?: ""
                val a = Alarmas.lista(this).firstOrNull { it.id == id } ?: Alarma(id.ifBlank { "prueba" }, 0, 0, "Alarma de prueba", esperaMin = 1)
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
        val full = PendingIntent.getActivity(this, 7, Intent(this, AlarmaPantalla::class.java).putExtra("id", a.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 8, Intent(this, AlarmaService::class.java).setAction(ACCION_APAGAR), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val ok = PendingIntent.getService(this, 9, Intent(this, AlarmaService::class.java).setAction(ACCION_DESPIERTO), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CANAL).setSmallIcon(com.sebas.acompanante.R.drawable.ic_despertador_filled)
            .setContentTitle("⏰ %02d:%02d %s".format(a.hora, a.minuto, a.etiqueta)).setContentText(texto)
            .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX).setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setFullScreenIntent(full, true).setContentIntent(full)
        if (fase == Fase.CONFIRMAR) b.addAction(0, "Estoy despierto", ok) else b.addAction(0, "Apagar", off)
        return b.build()
    }

    private fun primerPlano(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(NOTIF, n)
    }

    private fun sonar(a: Alarma) {
        if (sonando != null) terminarSonido()
        alarma = a; sonando = a.id; fase = Fase.SONANDO; salidaTexto = ""; base = null
        estado = Despertar.Estado(inicioMs = SystemClock.elapsedRealtime())
        primerPlano(notificacion(a, "¡Buenos días! Toca para apagar la alarma."))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "acompanante:alarma").also { it.acquire(60 * 60_000L) }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        normal = RingtoneManager.getRingtone(this, uri)?.also {
            it.audioAttributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
            if (Build.VERSION.SDK_INT >= 28) it.isLooping = true
            it.play()
        }
        vibrar()
        if (a.superModo) {
            if (a.detectarMovimiento) getSystemService(SensorManager::class.java).let { sm ->
                sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
            desbloqueo = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) { if (fase == Fase.CONFIRMAR) { estado = estado.copy(desbloqueo = true); comprobar() } }
            }.also { androidx.core.content.ContextCompat.registerReceiver(this, it, IntentFilter(Intent.ACTION_USER_PRESENT), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) }
            programarComprobacion()
        } else h.postDelayed({ terminar() }, 30 * 60_000L)   // alarma normal: se calla sola a los 30 min
        if (a.id != "prueba") {
            if (a.dias.isEmpty()) Alarmas.guardar(this, Alarmas.lista(this).map { if (it.id == a.id) it.copy(activa = false) else it })
            else Alarmas.programar(this, a)
        }
    }

    private fun esperaMin() = alarma?.esperaMin?.coerceIn(1, 60) ?: Despertar.ESPERA_MIN
    private fun confirmarMin() = maxOf(Despertar.CONFIRMAR_MIN, esperaMin() + 2)

    private fun programarComprobacion() {
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ comprobar() }, Despertar.proximaComprobacion(estado, SystemClock.elapsedRealtime(), esperaMin(), confirmarMin()))
    }

    private fun comprobar() {
        if (sonando == null || fase == Fase.ESCALADA) return
        when (Despertar.decidir(estado, SystemClock.elapsedRealtime(), esperaMin(), confirmarMin())) {
            Despertar.Decision.ESCALAR -> escalar()
            Despertar.Decision.DESPIERTO -> terminar()
            Despertar.Decision.SEGUIR -> programarComprobacion()
        }
    }

    /** «Apagar»: sin súper modo (o ya escalada) se acaba. Con súper modo se calla y espera señales de vida hasta el minuto 5. */
    private fun apagarPulsado() {
        val a = alarma ?: return terminar()
        if (!a.superModo || fase == Fase.ESCALADA) return terminar()
        if (fase == Fase.CONFIRMAR) return
        runCatching { normal?.stop() }; normal = null; vibrador().cancel()
        fase = Fase.CONFIRMAR; base = null
        estado = estado.copy(apagadaMs = SystemClock.elapsedRealtime(), movimiento = false, desbloqueo = false)
        primerPlano(notificacion(a, "Muévete, desbloquea el móvil o toca «Estoy despierto» o volverá a sonar más fuerte."))
        programarComprobacion()
    }

    private fun vibrador(): Vibrator = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as Vibrator

    private fun vibrar() {
        runCatching { vibrador().vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()) }
    }

    private fun escalar() {
        val a = alarma ?: return
        if (fase == Fase.ESCALADA) return
        fase = Fase.ESCALADA; estado = estado.copy(escalada = true)
        h.removeCallbacksAndMessages(null)
        runCatching { normal?.stop() }; normal = null
        vibrar()
        val s = Settings(this)
        val am = getSystemService(AudioManager::class.java)
        val salida = Despertar.salida(s.btDireccion, s.btNombre, Salidas.bluetoothConectadas(am))
        val nivel = Despertar.volumen(am.getStreamMaxVolume(AudioManager.STREAM_ALARM), s.avisoVolumenAceptado, Salidas.hayAuriculares(am))
        var texto = Despertar.textoSalida(salida)
        val bt = runCatching { getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
        if (s.btDireccion.isNotBlank() && salida == Despertar.Salida.Altavoz) {
            texto += if (bt != null && !bt.isEnabled) " (el Bluetooth está apagado)" else " (${s.btNombre.ifBlank { "tu altavoz" }} no está conectado)"
            Notifier.show(this, "Súper despertador", "No he podido usar ${s.btNombre.ifBlank { "tu altavoz" }}: suena por el móvil.")
        }
        salidaTexto = texto
        mezcla = MezclaAlarmas(this).also { it.empezar((salida as? Despertar.Salida.Bluetooth)?.direccion, nivel) }
        primerPlano(notificacion(a, "Súper despertador: $texto"))
        h.postDelayed({ terminar() }, 30 * 60_000L)          // tope de seguridad
    }

    private fun terminarSonido() {
        h.removeCallbacksAndMessages(null)
        runCatching { normal?.stop() }; normal = null
        mezcla?.parar(); mezcla = null
        runCatching { getSystemService(SensorManager::class.java).unregisterListener(this) }
        desbloqueo?.let { runCatching { unregisterReceiver(it) } }; desbloqueo = null
        runCatching { vibrador().cancel() }
    }

    private fun terminar() {
        terminarSonido()
        runCatching { if (wake?.isHeld == true) wake?.release() }
        sonando = null; fase = Fase.SONANDO; alarma = null; salidaTexto = ""
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { if (sonando != null) terminar(); super.onDestroy() }

    // Acelerómetro: solo cuenta el movimiento DESPUÉS de apagar (con el móvil sonando en la mesilla no vale).
    override fun onSensorChanged(e: SensorEvent) {
        if (fase != Fase.CONFIRMAR) return
        val m = kotlin.math.sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        val b = base ?: run { base = m; return }
        if (kotlin.math.abs(m - b) > 1.8f && !estado.movimiento) { estado = estado.copy(movimiento = true); h.post { comprobar() } }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

class AlarmaReceiver : BroadcastReceiver() {
    companion object { const val ACCION_SONAR = "com.sebas.acompanante.ALARMA" }
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) { Alarmas.reprogramarTodas(c); return }
        com.sebas.acompanante.net.Supervisor.alerta(c.applicationContext, "alerta.despertador")
        val s = Intent(c, AlarmaService::class.java).setAction(AlarmaService.ACCION_SONAR).putExtra("id", i.getStringExtra("id"))
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s) else c.startService(s)
    }
}

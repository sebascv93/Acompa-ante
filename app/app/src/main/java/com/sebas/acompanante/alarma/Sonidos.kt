package com.sebas.acompanante.alarma

import android.content.Context
import android.media.*
import android.os.Build
import kotlin.math.PI
import kotlin.math.sin

/**
 * Genera «alarmas de todo tipo» mezcladas (sirena, pitidos, campana) en tiempo real con AudioTrack, por el flujo de ALARMA
 * y al volumen máximo. Si se indica un dispositivo Bluetooth de salida, se intenta enrutar ahí (API 23+).
 */
class MezclaAlarmas(private val ctx: Context) {
    @Volatile private var corriendo = false
    private var hilo: Thread? = null
    private var track: AudioTrack? = null
    private var volumenPrevio = -1

    fun empezar(btDireccion: String?, nivel: Int? = null) {
        if (corriendo) return
        corriendo = true
        val am = ctx.getSystemService(AudioManager::class.java)
        volumenPrevio = am.getStreamVolume(AudioManager.STREAM_ALARM)
        // Nivel decidido por Despertar.volumen (máximo solo con el aviso aceptado). Se restaura al parar.
        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, nivel ?: am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        val sr = 22050
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val t = AudioTrack(attrs, AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            maxOf(minBuf, sr / 2), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
        if (!btDireccion.isNullOrBlank()) {
            val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO) &&
                    (Build.VERSION.SDK_INT < 28 || it.address.equals(btDireccion, true))
            }
            if (dev != null) runCatching { t.preferredDevice = dev }
        }
        track = t
        hilo = Thread {
            val buf = ShortArray(sr / 10)
            var n = 0L
            runCatching { t.play() }
            while (corriendo) {
                for (i in buf.indices) {
                    val seg = n / sr.toDouble()
                    val fase = seg % 6.0          // ciclo de 6 s con tres tipos de alarma
                    val v = when {
                        fase < 2.0 -> {           // sirena que sube y baja
                            val f = 600 + 600 * (0.5 + 0.5 * sin(2 * PI * 1.5 * seg))
                            sin(2 * PI * f * seg)
                        }
                        fase < 4.0 -> {           // pitidos rápidos
                            if ((seg * 6).toInt() % 2 == 0) (if (sin(2 * PI * 1800 * seg) > 0) 0.9 else -0.9) else 0.0
                        }
                        else -> {                 // campana estridente (dos tonos)
                            val env = 1.0 - ((seg * 2) % 1.0)
                            env * (sin(2 * PI * 1200 * seg) + 0.6 * sin(2 * PI * 2400 * seg)) / 1.6
                        }
                    }
                    buf[i] = (v * 0.95 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                    n++
                }
                if (t.write(buf, 0, buf.size) < 0) break
            }
        }.also { it.start() }
    }

    fun parar() {
        corriendo = false
        hilo?.join(500)
        runCatching { track?.stop(); track?.release() }
        track = null
        if (volumenPrevio >= 0) runCatching { ctx.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, volumenPrevio, 0) }
    }
}

/** Salidas de audio conectadas ahora mismo (para elegir el altavoz BT o el del móvil). */
object Salidas {
    private val BT = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
    private val AURICULARES = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET)
    fun bluetoothConectadas(am: AudioManager): List<String> = runCatching {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in BT }.map { if (Build.VERSION.SDK_INT >= 28) it.address else "" }
    }.getOrDefault(emptyList())
    fun hayAuriculares(am: AudioManager): Boolean = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in AURICULARES } }.getOrDefault(false)
}

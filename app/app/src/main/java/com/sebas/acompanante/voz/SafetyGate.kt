package com.sebas.acompanante.voz

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build

/** Lo fija la app (Settings.inVehicle). Por defecto false. */
@Volatile var drivingProvider: () -> Boolean = { false }

sealed interface Gate {
    object Open : Gate
    data class Blocked(val reason: Reason) : Gate
    enum class Reason { DISABLED, IN_CALL, DND, OTHER_APP_RECORDING, NO_MIC_PERMISSION, DRIVING }
}

/** Decide si es seguro/adecuado hablar o escuchar ahora. No muestra nada en pantalla. */
class SafetyGate(context: Context, private val config: () -> VoiceConfig) {
    private val ctx = context.applicationContext
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun canSpeak(): Gate {
        val c = config()
        if (!c.enabled) return Gate.Blocked(Gate.Reason.DISABLED)
        if (inCall()) return Gate.Blocked(Gate.Reason.IN_CALL)
        if (c.respectDnd && dndActive()) return Gate.Blocked(Gate.Reason.DND)
        return Gate.Open
    }

    fun canListen(): Gate {
        val g = canSpeak()
        if (g != Gate.Open) return g
        // Revisión de seguridad (Lumi): al volante no se abre el micrófono hasta que baje. Solo TTS.
        if (drivingProvider()) return Gate.Blocked(Gate.Reason.DRIVING)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return Gate.Blocked(Gate.Reason.NO_MIC_PERMISSION)
        // Si otra app graba (p. ej. una llamada VoIP), no competimos por el micro.
        if (Build.VERSION.SDK_INT >= 24 && audio.activeRecordingConfigurations.isNotEmpty())
            return Gate.Blocked(Gate.Reason.OTHER_APP_RECORDING)
        return Gate.Open
    }

    /** Llamada GSM, VoIP o timbre sonando. No requiere READ_PHONE_STATE. */
    fun inCall(): Boolean = when (audio.mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE,
        AudioManager.MODE_CALL_SCREENING -> true
        else -> false
    }

    /** No molestar activo (cualquier filtro distinto de "permitir todo"). Lectura sin permisos especiales. */
    fun dndActive(): Boolean =
        nm.currentInterruptionFilter.let {
            it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
}

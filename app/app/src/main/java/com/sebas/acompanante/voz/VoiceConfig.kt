package com.sebas.acompanante.voz

import android.content.Context

enum class FailPolicy {
    /** Tras agotar reintentos: no decir nada y no elegir (el llamador decide). */
    SILENT,
    /** Elegir la primera opción (el llamador ordena por prioridad/tareas pendientes). */
    FIRST_OPTION,
    /** Avisar de todas las opciones. */
    ALL,
}

/** Configuración ajustable (pantalla de ajustes de Byte/Moda). */
data class VoiceConfig(
    val enabled: Boolean = true,
    val maxAttempts: Int = 2,               // intentos de escucha por pregunta
    val listenTimeoutMs: Long = 8_000,      // máximo esperando a que hable
    val maxOptionsSpoken: Int = 3,          // más de 3 opciones: se lee solo las 3 primeras + "u otro"
    val confirmLowConfidence: Boolean = true,
    val preferOffline: Boolean = true,
    val allowOnlineFallback: Boolean = false, // privacidad: reconocimiento en el dispositivo // false = privacidad máxima (puede no funcionar sin paquete offline)
    val respectDnd: Boolean = true,
    val speakOnlyWhenDriving: Boolean = false,
    val failPolicy: FailPolicy = FailPolicy.FIRST_OPTION,
    val speechRate: Float = 1.0f,
    val settleAfterTtsMs: Long = 350,       // pausa tras hablar para que el micro no oiga al altavoz
)

class VoiceConfigStore(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("voz_config", Context.MODE_PRIVATE)
    fun load(): VoiceConfig {
        val d = VoiceConfig()
        return VoiceConfig(
            enabled = p.getBoolean("enabled", d.enabled),
            maxAttempts = p.getInt("maxAttempts", d.maxAttempts),
            listenTimeoutMs = p.getLong("listenTimeoutMs", d.listenTimeoutMs),
            maxOptionsSpoken = p.getInt("maxOptionsSpoken", d.maxOptionsSpoken),
            confirmLowConfidence = p.getBoolean("confirm", d.confirmLowConfidence),
            preferOffline = p.getBoolean("preferOffline", d.preferOffline),
            allowOnlineFallback = p.getBoolean("onlineFallback", d.allowOnlineFallback),
            respectDnd = p.getBoolean("respectDnd", d.respectDnd),
            speakOnlyWhenDriving = p.getBoolean("onlyDriving", d.speakOnlyWhenDriving),
            failPolicy = runCatching { FailPolicy.valueOf(p.getString("failPolicy", null) ?: "") }.getOrDefault(d.failPolicy),
            speechRate = p.getFloat("rate", d.speechRate),
            settleAfterTtsMs = d.settleAfterTtsMs,
        )
    }
    fun save(c: VoiceConfig) = p.edit()
        .putBoolean("enabled", c.enabled).putInt("maxAttempts", c.maxAttempts)
        .putLong("listenTimeoutMs", c.listenTimeoutMs).putInt("maxOptionsSpoken", c.maxOptionsSpoken)
        .putBoolean("confirm", c.confirmLowConfidence).putBoolean("preferOffline", c.preferOffline)
        .putBoolean("onlineFallback", c.allowOnlineFallback).putBoolean("respectDnd", c.respectDnd)
        .putBoolean("onlyDriving", c.speakOnlyWhenDriving).putString("failPolicy", c.failPolicy.name)
        .putFloat("rate", c.speechRate).apply()
}

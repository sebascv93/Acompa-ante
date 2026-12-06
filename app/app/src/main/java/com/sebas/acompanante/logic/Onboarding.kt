package com.sebas.acompanante.logic

import android.content.Context
import android.content.SharedPreferences

/**
 * Asistente de primer arranque (permisos y ahorro de energía/datos). Lógica pura y testeable en la JVM:
 * qué pasos hay, en qué orden y el estado de cada uno según la versión de Android y lo que ya está concedido.
 */
enum class PasoOnb(val titulo: String) {
    NOTIFICACIONES("Notificaciones"),
    ALARMAS_EXACTAS("Alarmas a su hora"),
    UBICACION("Ubicación"),
    UBICACION_FONDO("Ubicación en segundo plano"),
    BATERIA("Ahorro de batería"),
    DATOS_FONDO("Datos en segundo plano"),
    PANTALLA_COMPLETA("Alarma a pantalla completa"),
    FABRICANTE("Inicio automático"),
}

enum class EstadoPaso { CONCEDIDO, PENDIENTE, NO_NECESARIO, INFO }

enum class Fabricante(val nombre: String) { XIAOMI("Xiaomi"), SAMSUNG("Samsung"), HUAWEI("Huawei"), OTRO("tu móvil") }

/** Foto del sistema en un momento dado (en el móvil se lee de Android; en los tests se inventa). */
data class EntornoOnb(
    val sdk: Int,
    val notificaciones: Boolean,
    val alarmasExactas: Boolean,
    val ubicacion: Boolean,
    val ubicacionFondo: Boolean,
    val sinOptimizacionBateria: Boolean,
    /** ConnectivityManager.restrictBackgroundStatus: 1 desactivado, 2 en lista blanca, 3 activado (restringe). */
    val restriccionDatos: Int,
    val pantallaCompleta: Boolean,
    val fabricante: String,
)

object OnboardingLogica {
    const val RESTRICT_BACKGROUND_ENABLED = 3   // ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

    /** Orden fijo. Sin consentimiento de ubicación en los términos no se piden los pasos de ubicación. */
    fun pasos(consintioUbicacion: Boolean): List<PasoOnb> =
        PasoOnb.entries.filter { consintioUbicacion || (it != PasoOnb.UBICACION && it != PasoOnb.UBICACION_FONDO) }

    fun estado(p: PasoOnb, e: EntornoOnb): EstadoPaso = when (p) {
        PasoOnb.NOTIFICACIONES -> if (e.notificaciones) EstadoPaso.CONCEDIDO else EstadoPaso.PENDIENTE   // <33 se activa en los ajustes de la app
        PasoOnb.ALARMAS_EXACTAS -> when { e.sdk < 31 -> EstadoPaso.NO_NECESARIO; e.alarmasExactas -> EstadoPaso.CONCEDIDO; else -> EstadoPaso.PENDIENTE }
        PasoOnb.UBICACION -> if (e.ubicacion) EstadoPaso.CONCEDIDO else EstadoPaso.PENDIENTE
        PasoOnb.UBICACION_FONDO -> when { e.sdk < 29 -> EstadoPaso.NO_NECESARIO; e.ubicacionFondo -> EstadoPaso.CONCEDIDO; else -> EstadoPaso.PENDIENTE }
        PasoOnb.BATERIA -> if (e.sinOptimizacionBateria) EstadoPaso.CONCEDIDO else EstadoPaso.PENDIENTE
        PasoOnb.DATOS_FONDO -> if (e.restriccionDatos == RESTRICT_BACKGROUND_ENABLED) EstadoPaso.PENDIENTE else EstadoPaso.CONCEDIDO
        PasoOnb.PANTALLA_COMPLETA -> when { e.sdk < 34 -> EstadoPaso.NO_NECESARIO; e.pantallaCompleta -> EstadoPaso.CONCEDIDO; else -> EstadoPaso.PENDIENTE }
        PasoOnb.FABRICANTE -> EstadoPaso.INFO
    }

    /** La ubicación en segundo plano solo se puede pedir con la de primer plano ya concedida. */
    fun puedePedir(p: PasoOnb, e: EntornoOnb): Boolean = p != PasoOnb.UBICACION_FONDO || e.ubicacion

    fun pendientes(e: EntornoOnb, consintioUbicacion: Boolean) = pasos(consintioUbicacion).count { estado(it, e) == EstadoPaso.PENDIENTE }

    fun fabricante(m: String?): Fabricante = when (m.orEmpty().trim().lowercase()) {
        "xiaomi", "redmi", "poco" -> Fabricante.XIAOMI
        "samsung" -> Fabricante.SAMSUNG
        "huawei", "honor" -> Fabricante.HUAWEI
        else -> Fabricante.OTRO
    }

    fun instrucciones(f: Fabricante): List<String> = when (f) {
        Fabricante.XIAOMI -> listOf(
            "Abre Seguridad > Permisos > Inicio automático y activa Acompañante.",
            "En Ajustes > Aplicaciones > Acompañante > Ahorro de batería, elige «Sin restricciones».",
            "En «Recientes», mantén pulsada la tarjeta de Acompañante y pulsa el candado para que no se cierre.")
        Fabricante.SAMSUNG -> listOf(
            "Ajustes > Batería > Límites de uso en segundo plano.",
            "Saca Acompañante de «Aplicaciones en suspensión» y «Aplicaciones en suspensión profunda».",
            "Añádela en «Aplicaciones que nunca se suspenden».",
            "En Ajustes > Aplicaciones > Acompañante > Batería, elige «Sin restricciones».")
        Fabricante.HUAWEI -> listOf(
            "Ajustes > Batería > Inicio de aplicaciones: busca Acompañante.",
            "Desactiva «Gestionar automáticamente» y deja activados Inicio automático, Inicio secundario y Ejecutar en segundo plano.")
        Fabricante.OTRO -> listOf(
            "Si tu móvil tiene un gestor de «inicio automático» o «apps protegidas», añade Acompañante.",
            "En Ajustes > Aplicaciones > Acompañante > Batería, elige «Sin restricciones» si aparece.")
    }

    /** Solo se lanza tras un alta nueva (o si se reabre a mano desde Ajustes); una instalación que actualiza no lo ve. */
    fun debeMostrar(pendienteAlta: Boolean, reabiertoAMano: Boolean) = pendienteAlta || reabiertoAMano
}

/**
 * Estado local del asistente (no es sensible: SharedPreferences normales).
 * - «onboarding_completado»: ausente en las instalaciones anteriores a esta versión.
 * - «onboarding_pendiente_alta»: disparador explícito que marca el flujo de registro tras un alta nueva.
 */
class EstadoOnboarding(private val prefs: SharedPreferences) {
    var completado: Boolean
        get() = prefs.getBoolean(CLAVE, false)
        set(v) { prefs.edit().putBoolean(CLAVE, v).apply() }
    val pendienteAlta: Boolean get() = prefs.getBoolean(CLAVE_ALTA, false)

    /** Llamar justo después de un alta nueva exitosa: el asistente saldrá en el primer arranque de esa sesión. */
    fun marcarAltaNueva() { prefs.edit().putBoolean(CLAVE_ALTA, true).putBoolean(CLAVE, false).apply() }

    /** Al terminar o pulsar «Más tarde»: queda completado y no se repite. */
    fun terminar() { prefs.edit().putBoolean(CLAVE, true).putBoolean(CLAVE_ALTA, false).apply() }

    /**
     * Primer arranque de la app tras abrir sesión: ¿hay que lanzar el asistente?
     * Sí solo si viene de un alta nueva. Si el flag nunca existió y no hay alta (instalación previa que actualiza,
     * o entrada con una cuenta ya existente), se marca como completado en silencio y no se muestra.
     */
    fun debeLanzarAlArrancar(): Boolean {
        if (pendienteAlta) return true
        if (!prefs.contains(CLAVE)) prefs.edit().putBoolean(CLAVE, true).apply()
        return false
    }

    companion object {
        const val CLAVE = "onboarding_completado"
        const val CLAVE_ALTA = "onboarding_pendiente_alta"
        fun de(c: Context) = EstadoOnboarding(c.getSharedPreferences("onboarding", Context.MODE_PRIVATE))
    }
}

package com.sebas.acompanante.logic

import kotlin.math.roundToInt

/**
 * Regla «no se ha despertado» del súper despertador (PR4). Lógica pura, sin Android, para poder probarla.
 *
 * Escala (altavoz BT elegido o, si no está, el del móvil) cuando:
 *  a) la alarma lleva [ESPERA_MIN] min sonando sin que nadie la apague, o
 *  b) se apagó pero a los [CONFIRMAR_MIN] min de empezar a sonar no ha habido NI movimiento, NI desbloqueo, NI «Estoy despierto».
 *     Si se apaga muy tarde (pasado el minuto 4), damos al menos [MARGEN_TRAS_APAGAR_S] s para dar señales de vida.
 */
object Despertar {
    const val ESPERA_MIN = 3
    const val CONFIRMAR_MIN = 5
    const val MARGEN_TRAS_APAGAR_S = 60L
    /** Volumen sin aviso aceptado y tope con auriculares (fracción del máximo del flujo de alarma). */
    const val SIN_AVISO = 0.8
    const val TOPE_AURICULARES = 0.5

    enum class Decision { SEGUIR, ESCALAR, DESPIERTO }

    data class Estado(
        val inicioMs: Long,
        val apagadaMs: Long? = null,
        val movimiento: Boolean = false,
        val desbloqueo: Boolean = false,
        val confirmado: Boolean = false,
        val escalada: Boolean = false,
    )

    fun decidir(e: Estado, ahoraMs: Long, esperaMin: Int = ESPERA_MIN, confirmarMin: Int = CONFIRMAR_MIN): Decision {
        if (e.confirmado) return Decision.DESPIERTO
        if (e.escalada) return Decision.SEGUIR
        val apagada = e.apagadaMs
        if (apagada == null) return if (ahoraMs - e.inicioMs >= esperaMin.coerceIn(1, 60) * 60_000L) Decision.ESCALAR else Decision.SEGUIR
        if (e.movimiento || e.desbloqueo) return Decision.DESPIERTO
        val limite = maxOf(e.inicioMs + confirmarMin.coerceAtLeast(esperaMin) * 60_000L, apagada + MARGEN_TRAS_APAGAR_S * 1000)
        return if (ahoraMs >= limite) Decision.ESCALAR else Decision.SEGUIR
    }

    /** Ms hasta la próxima comprobación útil (para no despertar la CPU de más). */
    fun proximaComprobacion(e: Estado, ahoraMs: Long, esperaMin: Int = ESPERA_MIN, confirmarMin: Int = CONFIRMAR_MIN): Long {
        val objetivo = if (e.apagadaMs == null) e.inicioMs + esperaMin.coerceIn(1, 60) * 60_000L
            else maxOf(e.inicioMs + confirmarMin.coerceAtLeast(esperaMin) * 60_000L, e.apagadaMs + MARGEN_TRAS_APAGAR_S * 1000)
        return (objetivo - ahoraMs).coerceIn(1_000L, 15_000L)
    }

    /** Nivel del flujo de alarma al escalar: el máximo SOLO si se aceptó el aviso; con auriculares, tope bajo siempre. */
    fun volumen(max: Int, avisoAceptado: Boolean, auriculares: Boolean): Int {
        if (max <= 0) return 0
        val f = when { auriculares -> TOPE_AURICULARES; avisoAceptado -> 1.0; else -> SIN_AVISO }
        return (max * f).roundToInt().coerceIn(1, max)
    }

    sealed interface Salida { data class Bluetooth(val direccion: String, val nombre: String) : Salida; data object Altavoz : Salida }

    /** El altavoz BT elegido de antemano si está conectado como salida de audio; si no, el altavoz del móvil. */
    fun salida(elegida: String?, nombre: String, conectadas: Collection<String>): Salida =
        if (!elegida.isNullOrBlank() && conectadas.any { it.equals(elegida, true) }) Salida.Bluetooth(elegida, nombre) else Salida.Altavoz

    fun textoSalida(s: Salida) = when (s) { is Salida.Bluetooth -> "Suena por ${s.nombre.ifBlank { "tu altavoz Bluetooth" }}"; Salida.Altavoz -> "Suena por el altavoz del móvil" }
}

package com.sebas.acompanante.logic

import kotlin.math.roundToInt

data class GeoPunto(val lat: Double, val lon: Double)

/** Radio de la zona de un sitio: 100 m – 5 km (por defecto 1 km), en pasos de 50 m. */
object Zona {
    const val MIN = 100
    const val MAX = 5000
    const val DEFECTO = 1000
    fun ajustar(m: Float): Int = ((m / 50f).roundToInt() * 50).coerceIn(MIN, MAX)
    fun texto(m: Int): String = if (m < 1000) "$m m" else "%.1f km".format(java.util.Locale("es", "ES"), m / 1000.0)
    val MADRID = GeoPunto(40.4168, -3.7038)
    fun valido(p: GeoPunto?) = p != null && p.lat in -90.0..90.0 && p.lon in -180.0..180.0 && !(p.lat == 0.0 && p.lon == 0.0)
    fun tipoTexto(t: String): String? = when (t) { "casa" -> "Casa"; "super" -> "Súper"; "otro", "" -> null; else -> t }
    fun nombreValido(n: String) = n.trim().length in 1..120
}

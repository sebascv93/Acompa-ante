package com.sebas.acompanante.logic

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Color de botones «libre» (tono elegido por el usuario) con contraste accesible (WCAG 2.2, texto normal ≥ 4,5:1).
 * Lógica pura (ARGB en Int) para poder probarla sin Android.
 */
object Colores {
    const val TEXTO_OSCURO = 0xFF07101F.toInt()
    const val TEXTO_CLARO = 0xFFFFFFFF.toInt()
    const val MIN_CONTRASTE = 4.5

    /** HSL → ARGB. h en grados [0,360), s y l en [0,1]. */
    fun hsl(h: Float, s: Float, l: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((hh / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r, g, b) = when {
            hh < 60 -> Triple(c, x, 0f); hh < 120 -> Triple(x, c, 0f); hh < 180 -> Triple(0f, c, x)
            hh < 240 -> Triple(0f, x, c); hh < 300 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        fun ch(v: Float) = ((v + m).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    fun luminancia(argb: Int): Double {
        fun lin(c: Int): Double { val v = c / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin((argb shr 16) and 0xFF) + 0.7152 * lin((argb shr 8) and 0xFF) + 0.0722 * lin(argb and 0xFF)
    }

    fun contraste(a: Int, b: Int): Double {
        val la = luminancia(a); val lb = luminancia(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /**
     * Devuelve (color del botón, color del texto encima) para un tono dado.
     * Claro: se prueba texto oscuro sobre un tono medio; si no llega, se oscurece el tono hasta que el blanco llegue a 4,5:1.
     * Oscuro: tono claro con texto oscuro; se aclara hasta llegar a 4,5:1.
     */
    fun acentoLibre(tono: Float, oscuro: Boolean): Pair<Int, Int> {
        if (oscuro) {
            var l = 0.62f
            while (l < 0.92f) { val c = hsl(tono, 0.85f, l); if (contraste(c, TEXTO_OSCURO) >= MIN_CONTRASTE) return c to TEXTO_OSCURO; l += 0.02f }
            return hsl(tono, 0.85f, 0.92f) to TEXTO_OSCURO
        }
        val medio = hsl(tono, 0.80f, 0.50f)
        if (contraste(medio, TEXTO_OSCURO) >= MIN_CONTRASTE + 1.5) return medio to TEXTO_OSCURO   // amarillos, verdes, cianes
        var l = 0.48f
        while (l > 0.15f) { val c = hsl(tono, 0.80f, l); if (contraste(c, TEXTO_CLARO) >= MIN_CONTRASTE) return c to TEXTO_CLARO; l -= 0.02f }
        return hsl(tono, 0.80f, 0.15f) to TEXTO_CLARO
    }
}

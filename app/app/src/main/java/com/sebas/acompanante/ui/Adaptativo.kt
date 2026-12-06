package com.sebas.acompanante.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.fragment.app.FragmentActivity

/**
 * Ancho de ventana (WindowSizeClass) para pantallas plegables: Compact = pantalla exterior del Fold o móvil normal;
 * Medium/Expanded = pantalla interior desplegada, tablet o ventana grande. Lo fija MainActivity con calculateWindowSizeClass.
 */
val LocalAncho = staticCompositionLocalOf { WindowWidthSizeClass.Compact }

fun esAncho(w: WindowWidthSizeClass) = w != WindowWidthSizeClass.Compact

fun Context.actividad(): FragmentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is FragmentActivity) return c; c = c.baseContext }
    return null
}

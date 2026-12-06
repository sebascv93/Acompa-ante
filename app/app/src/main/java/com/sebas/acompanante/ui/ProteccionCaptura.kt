package com.sebas.acompanante.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Cuántas pantallas piden a la vez que una ventana no se pueda capturar.
 * El flag sigue puesto hasta que la última suelta: así el panel y su ficha,
 * o la pantalla y el diálogo del secreto, no se pisan al entrar y salir.
 */
internal class CuentaProteccion {
    private val cuentas = HashMap<Any, Int>()

    /** @return true si esta petición es la que pasa de nada a protegida. */
    fun adquirir(clave: Any): Boolean {
        val n = (cuentas[clave] ?: 0) + 1
        cuentas[clave] = n
        return n == 1
    }

    /**
     * @return true si esta suelta es la que apaga la protección.
     * Soltar de más (sin haber pedido) no hace nada: no debe quitar un flag ajeno.
     */
    fun liberar(clave: Any): Boolean {
        val actual = cuentas[clave] ?: return false
        val n = actual - 1
        return if (n <= 0) {
            cuentas.remove(clave)
            true
        } else {
            cuentas[clave] = n
            false
        }
    }

    fun cuenta(clave: Any) = cuentas[clave] ?: 0
    fun activa(clave: Any) = cuenta(clave) > 0
}

/**
 * Aplica [CuentaProteccion] sobre una ventana: enciende la protección solo al
 * primer pedido y la apaga solo cuando no queda ninguno.
 */
internal class ProteccionVentanas(
    private val cuentas: CuentaProteccion = CuentaProteccion(),
    private val poner: (Any) -> Unit,
    private val quitar: (Any) -> Unit,
) {
    fun adquirir(ventana: Any) { if (cuentas.adquirir(ventana)) poner(ventana) }
    fun liberar(ventana: Any) { if (cuentas.liberar(ventana)) quitar(ventana) }
    fun cuenta(ventana: Any) = cuentas.cuenta(ventana)
}

/**
 * FLAG_SECURE en la ventana de esta composición: ni captura de pantalla ni miniatura
 * en «recientes». MainActivity es la misma para toda la app, así que al salir de la
 * composición se quita el flag y el resto (Inicio, Ajustes, tareas…) sí se puede capturar.
 *
 * Si el composable está dentro de un diálogo u hoja, protege esa ventana, no la de
 * la Activity: un diálogo de Compose es otra ventana y no hereda el flag por sí solo
 * si se crea en el mismo frame en que se acaba de pedir.
 */
object ProteccionCaptura {
    private val motor = ProteccionVentanas(
        poner = { (it as Window).addFlags(WindowManager.LayoutParams.FLAG_SECURE) },
        quitar = { (it as Window).clearFlags(WindowManager.LayoutParams.FLAG_SECURE) },
    )

    fun adquirir(ventana: Window) = motor.adquirir(ventana)
    fun liberar(ventana: Window) = motor.liberar(ventana)
    fun cuenta(ventana: Window) = motor.cuenta(ventana)

    fun activa(ventana: Window) =
        ventana.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}

internal fun ventanaDe(vista: View): Window? {
    if (vista is DialogWindowProvider) return vista.window
    var padre = vista.parent
    while (padre != null) {
        if (padre is DialogWindowProvider) return padre.window
        padre = padre.parent
    }
    return vista.context.buscarActividad()?.window
}

private fun Context.buscarActividad(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
fun ProteccionCaptura() {
    val ventana = ventanaDe(LocalView.current)
    // Durante la composición, antes de los diálogos hijos: así heredan FLAG_SECURE
    // si se crean en este mismo frame (SecureFlagPolicy.Inherit lee el flag del padre al nacer).
    val pedida = remember(ventana) { ventana?.also { ProteccionCaptura.adquirir(it) } }
    DisposableEffect(pedida) {
        onDispose { pedida?.let { ProteccionCaptura.liberar(it) } }
    }
}

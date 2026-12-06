package com.sebas.acompanante.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.sebas.acompanante.alarma.Alarma
import com.sebas.acompanante.alarma.AlarmaContenido
import com.sebas.acompanante.alarma.AlarmaService
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas del súper despertador (PR4). Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestPr4 {
    @get:Rule val regla = createAndroidComposeRule<ComponentActivity>()
    private fun guardar(nombre: String) {
        val dir = File(System.getProperty("capturas.dir") ?: "build/capturas").apply { mkdirs() }
        regla.waitForIdle()
        val v = regla.activity.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        regla.runOnUiThread { v.draw(android.graphics.Canvas(bmp)) }
        File(dir, "$nombre.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun pantalla(ancho: WindowWidthSizeClass, oscuro: Boolean, contenido: @Composable () -> Unit) {
        Aspecto.modo.value = if (oscuro) ModoTema.OSCURO else ModoTema.CLARO; Aspecto.acento.value = Acento.AZUL
        regla.setContent { CompositionLocalProvider(LocalAncho provides ancho) { AppTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { contenido() } } } }
        regla.waitForIdle()
    }
    private val alarmas = listOf(
        Alarma("a1", 6, 45, "Trabajo", setOf(1, 2, 3, 4, 5)),
        Alarma("a2", 9, 30, "Pádel", setOf(6), superModo = false),
        Alarma("a3", 7, 0, "", emptySet(), activa = false, esperaMin = 5),
    )
    private val est = EstadoDespertador(pantallaCompleta = false, btNombre = "JBL Flip 6", volumenMax = false)

    @Test @Config(qualifiers = "w384dp-h1100dp-port")
    fun plegado() { pantalla(WindowWidthSizeClass.Compact, false) { DespertadorContenido(alarmas, est, "", {}, AccionesDespertador()) }; guardar("30-despertador-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun desplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { DespertadorContenido(alarmas, est.copy(pantallaCompleta = true, volumenMax = true), "Alarma guardada: sonará mañana a las 06:45", {}, AccionesDespertador()) }; guardar("31-despertador-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun editorPlegado() { regla.mainClock.autoAdvance = false; pantalla(WindowWidthSizeClass.Compact, false) { EditorAlarma(alarmas[0], true, {}, {}, {}, enDialogo = false) {} }; regla.mainClock.advanceTimeBy(500); guardar("32-alarma-editor-plegado-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun sonandoPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { AlarmaContenido("06:45", "Trabajo", AlarmaService.Fase.SONANDO, true, 3, "", {}, {}) }; guardar("33-alarma-sonando-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun confirmarDesplegado() { pantalla(WindowWidthSizeClass.Expanded, true) { AlarmaContenido("06:47", "Trabajo", AlarmaService.Fase.CONFIRMAR, true, 3, "", {}, {}) }; guardar("34-alarma-confirmar-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun escaladaPlegadoOscuro() { pantalla(WindowWidthSizeClass.Compact, true) { AlarmaContenido("06:48", "Trabajo", AlarmaService.Fase.ESCALADA, true, 3, "Suena por JBL Flip 6", {}, {}) }; guardar("35-alarma-escalada-plegado-oscuro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun bluetoothDesplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { DialogoBluetooth(listOf("AA:BB:CC:00:11:22" to "JBL Flip 6", "AA:BB:CC:00:11:33" to "Galaxy Buds3 Pro"), "AA:BB:CC:00:11:22", {}, enDialogo = false) { _, _ -> } }; guardar("36-bluetooth-desplegado-claro") }
}

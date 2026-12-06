package com.sebas.acompanante.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RuntimeEnvironment
import java.io.File

/** Capturas de las pantallas del PR1 en pantalla exterior (Compact) y desplegada (Expanded) del plegable. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTest {
    @get:Rule val regla = createAndroidComposeRule<ComponentActivity>()

    private fun guardar(nombre: String) {
        val dir = File(System.getProperty("capturas.dir") ?: "build/capturas").apply { mkdirs() }
        regla.waitForIdle()
        val v = regla.activity.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        regla.runOnUiThread { v.draw(android.graphics.Canvas(bmp)) }
        File(dir, "$nombre.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pantalla(ancho: WindowWidthSizeClass, oscuro: Boolean, acento: Acento = Acento.AZUL, contenido: @androidx.compose.runtime.Composable () -> Unit) {
        Aspecto.modo.value = if (oscuro) ModoTema.OSCURO else ModoTema.CLARO
        Aspecto.acento.value = acento
        regla.setContent { CompositionLocalProvider(LocalAncho provides ancho) { AppTheme { contenido() } } }
        regla.waitForIdle()
    }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun accesoPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { PantallaAcceso() }; guardar("01-acceso-plegado-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun accesoPlegadoOscuro() { pantalla(WindowWidthSizeClass.Compact, true, Acento.CORAL) { PantallaAcceso() }; guardar("02-acceso-plegado-oscuro-coral") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun accesoDesplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { PantallaAcceso() }; guardar("03-acceso-desplegado-claro") }

    @Test @Config(qualifiers = "w384dp-h1100dp-port")
    fun aspectoPlegado() {
        pantalla(WindowWidthSizeClass.Compact, false, Acento.ESMERALDA) { Surface { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { TarjetaAspecto() } } } } }
        guardar("04-aspecto-plegado-claro")
    }

    @Test @Config(qualifiers = "w900dp-h1000dp-land")
    fun aspectoDesplegadoLibre() {
        Aspecto.tono.floatValue = 280f
        pantalla(WindowWidthSizeClass.Expanded, true, Acento.LIBRE) { Surface { Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 840.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { TarjetaAspecto() } } } } } }
        guardar("05-aspecto-desplegado-oscuro-libre")
    }
}

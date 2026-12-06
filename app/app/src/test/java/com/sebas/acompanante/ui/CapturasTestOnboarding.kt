package com.sebas.acompanante.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.sebas.acompanante.logic.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas del asistente de permisos (plegado y desplegado). Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestOnboarding {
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
    private val ent = EntornoOnb(35, notificaciones = true, alarmasExactas = false, ubicacion = true, ubicacionFondo = false,
        sinOptimizacionBateria = false, restriccionDatos = 1, pantallaCompleta = true, fabricante = "samsung")
    private val pasos = OnboardingLogica.pasos(true)
    @Composable private fun paso(i: Int) = AsistenteContenido(pasos, i, ent, Fabricante.SAMSUNG, {}, {}, {}, {}, {})

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun plegado() { pantalla(WindowWidthSizeClass.Compact, false) { paso(1) }; guardar("80-onboarding-alarmas-plegado-claro") }
    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun fabricante() { pantalla(WindowWidthSizeClass.Compact, true) { paso(pasos.lastIndex) }; guardar("81-onboarding-samsung-plegado-oscuro") }
    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun desplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { paso(3) }; guardar("82-onboarding-fondo-desplegado-claro") }
}

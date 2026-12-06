package com.sebas.acompanante.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import com.sebas.acompanante.data.AppDb
import com.sebas.acompanante.data.Secure
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas de Inicio y Ajustes con la app entera (PR4 / APK completa). En pruebas: prefs sin Keystore y Room en memoria sin SQLCipher. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestRonda1 {
    @get:Rule val regla = createAndroidComposeRule<ComponentActivity>()

    @Before fun preparar() {
        val c = regla.activity.applicationContext
        Secure::class.java.getDeclaredField("p").apply { isAccessible = true }.set(Secure, c.getSharedPreferences("prueba", Context.MODE_PRIVATE))
        AppDb::class.java.getDeclaredField("inst").apply { isAccessible = true }
            .set(null, Room.inMemoryDatabaseBuilder(c, AppDb::class.java).allowMainThreadQueries().build())
    }
    private fun guardar(nombre: String) {
        val dir = File(System.getProperty("capturas.dir") ?: "build/capturas").apply { mkdirs() }
        regla.waitForIdle()
        val v = regla.activity.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        regla.runOnUiThread { v.draw(android.graphics.Canvas(bmp)) }
        File(dir, "$nombre.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun pantalla(ancho: WindowWidthSizeClass, oscuro: Boolean, contenido: @Composable () -> Unit) {
        com.sebas.acompanante.logic.EstadoOnboarding.de(regla.activity).completado = true   // la app entera, sin el asistente de primer arranque
        Aspecto.modo.value = if (oscuro) ModoTema.OSCURO else ModoTema.CLARO; Aspecto.acento.value = Acento.AZUL
        regla.setContent { CompositionLocalProvider(LocalAncho provides ancho) { AppTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { contenido() } } } }
        regla.waitForIdle()
    }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun inicioPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { AcompananteApp() }; guardar("40-inicio-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun inicioDesplegado() { pantalla(WindowWidthSizeClass.Expanded, true) { AcompananteApp() }; guardar("41-inicio-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun ajustesPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { Ajustes() }; guardar("42-ajustes-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun ajustesDesplegado() { pantalla(WindowWidthSizeClass.Expanded, true) { Box(Modifier.widthIn(max = 840.dp)) { Ajustes() } }; guardar("43-ajustes-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h1000dp-port")
    fun registroPlegado() {
        // Sin escribir en el campo: el cursor parpadeando impide que Robolectric quede en reposo.
        regla.mainClock.autoAdvance = false
        pantalla(WindowWidthSizeClass.Compact, false) { PantallaAcceso() }
        regla.onNodeWithText("Crear cuenta").performClick()
        regla.mainClock.advanceTimeBy(500)
        guardar("44-registro-invitacion-plegado-claro")
    }
}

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
import com.sebas.acompanante.logic.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/** Capturas del panel Admin y del cambio de contraseña forzado (PR5). Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestPr5 {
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

    private val ahora = Instant.parse("2026-12-06T09:00:00Z")
    private val usuarios = listOf(
        UsuarioAdmin("yo", "sebascv93", "Sebas Carrasco", true, ahora, ahora.minusSeconds(600), listOf("Familia Carrasco")),
        UsuarioAdmin("u2", "ana.g", "Ana García", true, ahora, ahora.minusSeconds(3 * 86400), listOf("Familia Carrasco", "Pádel")),
        UsuarioAdmin("u3", "luis", "Luis", false, ahora, null, emptyList()),
        UsuarioAdmin("u4", "marta", "Marta", true, ahora, ahora.minusSeconds(86400), listOf("Familia Carrasco")),
    )
    @Composable private fun contenido(s: SeccionAdmin, secreto: SecretoAdmin? = null, ambito: UsuarioAdmin? = null, f: Map<String, Boolean> = emptyMap(), reset: Boolean = true, msg: String = "") {
        AdminContenido(s, {}, usuarios, false, msg, secreto, ambito, f, reset, "yo", AccionesAdmin(), ahora)
    }
    private val codigo = SecretoAdmin("Código de familia nuevo", "K7QF-29XM", "El código anterior ya no funciona. Este se enseña solo ahora: cópialo o compártelo antes de salir.", "x")

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun codigoPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { contenido(SeccionAdmin.CODIGO) }; guardar("50-admin-codigo-plegado-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun codigoGeneradoPlegadoOscuro() { pantalla(WindowWidthSizeClass.Compact, true) { contenido(SeccionAdmin.CODIGO, codigo) }; guardar("51-admin-codigo-generado-plegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun usuariosPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { contenido(SeccionAdmin.USUARIOS, msg = "Restablecer la contraseña no está disponible todavía.", reset = false) }; guardar("52-admin-usuarios-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun usuariosDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { contenido(SeccionAdmin.USUARIOS) }; guardar("53-admin-usuarios-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h1000dp-port")
    fun funcionesGlobalesPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { contenido(SeccionAdmin.FUNCIONES, f = mapOf("mapa" to false, "campo.telefono" to false)) }; guardar("54-admin-funciones-globales-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h900dp-land")
    fun funcionesUsuarioDesplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { contenido(SeccionAdmin.FUNCIONES, ambito = usuarios[1], f = mapOf("asistente" to false, "campo.foto" to false)) }; guardar("55-admin-funciones-usuario-desplegado-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun cambioPasswordPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { PantallaCambioPassword() }; guardar("56-cambio-password-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun cambioPasswordDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { PantallaCambioPassword() }; guardar("57-cambio-password-desplegado-oscuro") }
}

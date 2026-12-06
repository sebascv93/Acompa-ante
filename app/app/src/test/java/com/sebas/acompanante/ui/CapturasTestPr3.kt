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
import com.sebas.acompanante.net.ClaveInvitacion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/** Capturas de Grupos (PR3). Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestPr3 {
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
    private val miembros = listOf(Miembro("yo", "sebas", "Sebas", "admin"), Miembro("a", "ana", "Ana", "miembro"), Miembro("l", "luis", "Luis", "miembro"))
    private val grupos = listOf(
        Grupo("g1", "Familia Carrasco", "familia", 300, "admin", true, null, true, miembros, Instant.now().plusSeconds(40 * 3600), 8),
        Grupo("g2", "Amigos del pádel", "amigos", 300, "miembro", false, Instant.now().plusSeconds(3600), true, miembros.take(2)),
    )
    private val inv = listOf(Invitacion("i1", "Cumpleaños de Lucía", "amigos", "Marta", ""))

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun listaPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { GruposContenido(grupos, inv, null, {}, null, "", false, false, AccionesGrupo(), "yo") }; guardar("20-grupos-plegado-claro") }

    @Test @Config(qualifiers = "w384dp-h1000dp-port")
    fun detallePlegadoOscuro() { pantalla(WindowWidthSizeClass.Compact, true) { GruposContenido(grupos, emptyList(), "g1", {}, ClaveInvitacion("K7QF-29XM", Instant.now().plusSeconds(48 * 3600), 10), "", false, false, AccionesGrupo(), "yo") }; guardar("21-grupo-detalle-plegado-oscuro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun desplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { GruposContenido(grupos, inv, "g1", {}, null, "", false, false, AccionesGrupo(), "yo") }; guardar("22-grupos-desplegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun desplegadoOscuroMiembro() { pantalla(WindowWidthSizeClass.Expanded, true) { GruposContenido(grupos, emptyList(), "g2", {}, null, "", false, false, AccionesGrupo(), "yo") }; guardar("23-grupos-desplegado-oscuro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun tareasConGrupo() { pantalla(WindowWidthSizeClass.Expanded, false) {
        TareasContenido(listOf(FilaTarea("1", "Comprar pan", false, "Súper Mercadona", "Para Ana", "s"), FilaTarea("2", "Sacar al perro", true, "Sin sitio", "De Luis · Familia Carrasco · hecha por Ana"),
            FilaTarea("3", "Traer las llaves del trastero", false, "Sin sitio", "De Luis")), EstadoAsistente(true), "", {}, {}, {}, {}, {}, {}) }
        guardar("24-tareas-grupo-desplegado-claro") }
}

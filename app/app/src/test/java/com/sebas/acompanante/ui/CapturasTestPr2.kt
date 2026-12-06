package com.sebas.acompanante.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.sebas.acompanante.data.PlaceEntity
import com.sebas.acompanante.logic.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas de Sitios y Tareas (PR2), plegado (Compact) y desplegado (Expanded), claro y oscuro. Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestPr2 {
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
        Aspecto.modo.value = if (oscuro) ModoTema.OSCURO else ModoTema.CLARO
        Aspecto.acento.value = Acento.AZUL
        regla.setContent { CompositionLocalProvider(LocalAncho provides ancho) { AppTheme { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { contenido() } } } }
        regla.waitForIdle()
    }

    private val sitios = listOf(
        PlaceEntity("s1", "Casa", lat = 40.42, lon = -3.70, radioM = 300, tipo = "casa", origen = "local"),
        PlaceEntity("s2", "Súper Mercadona", lat = 40.43, lon = -3.71, radioM = 1000, tipo = "super", origen = "local"),
        PlaceEntity("s3", "Colegio de Lucía", lat = 40.44, lon = -3.69, radioM = 500, origen = "local"),
    )
    private val filas = listOf(
        FilaTarea("t1", "Comprar pan", false, "Súper Mercadona", sitioId = "s2"),
        FilaTarea("t2", "Recoger la chaqueta de Lucía", false, "Colegio de Lucía", sitioId = "s3"),
        FilaTarea("t3", "Regar las plantas", false, "Casa", sitioId = "s1"),
        FilaTarea("t4", "Llamar al fontanero", true, "Sin sitio"),
    )
    private val conPropuestas = EstadoAsistente(true, pregunta = "Mañana tengo que llevar el coche al taller y pagar la luz",
        respuesta = "Te propongo estas tareas. Añade las que quieras:",
        propuestas = listOf(
            PropuestaUi("m", Propuesta("p1", "Llevar el coche al taller", null, null, false, "pendiente"), Fase.PENDIENTE),
            PropuestaUi("m", Propuesta("p2", "Pagar la luz", null, null, false, "pendiente"), Fase.ANADIDA, tareaId = "x"),
        ))
    private val mapaFalso: MapaComposable = { m, p, _, r, _ ->
        Box(m.background(androidx.compose.ui.graphics.Color(0xFFDDE7D3)), contentAlignment = Alignment.Center) {
            Text(if (p != null) "Mapa OpenStreetMap · círculo de ${Zona.texto(r)}" else "Mapa OpenStreetMap (toca para marcar)")
        }
    }

    @Composable private fun tareas(e: EstadoAsistente, texto: String = "") =
        TareasContenido(filas, e, texto, {}, {}, {}, {}, {}, {})

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun sitiosPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { SitiosContenido(sitios, mapOf("s2" to 1, "s3" to 1, "s1" to 1), "", false, {}, {}) }; guardar("10-sitios-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun sitiosDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { SitiosContenido(sitios, mapOf("s2" to 1), "«Casa» guardado (zona de 300 m).", false, {}, {}) }; guardar("11-sitios-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun mapaPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { EditorSitio(Zona.MADRID, Zona.MADRID, {}, mapaFalso, enDialogo = false) { _, _, _, _ -> } }; guardar("12-mapa-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun mapaDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { EditorSitio(null, Zona.MADRID, {}, mapaFalso, enDialogo = false) { _, _, _, _ -> } }; guardar("13-mapa-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun tareasPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { tareas(EstadoAsistente(true, pregunta = "Apunta: comprar pan", respuesta = "Apuntado: comprar pan en el Súper Mercadona.",
        propuestas = listOf(PropuestaUi("m", Propuesta("p1", "Comprar pan", "s2", "Súper Mercadona", true, "aceptada"), Fase.ANADIDA, "t1")))) }; guardar("14-tareas-plegado-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun tareasPlegadoOscuroNoDisponible() { pantalla(WindowWidthSizeClass.Compact, true) { tareas(EstadoAsistente(false, aviso = ChatLogica.NO_DISPONIBLE)) }; guardar("15-tareas-plegado-oscuro-no-disponible") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun tareasDesplegado() { pantalla(WindowWidthSizeClass.Expanded, false) { tareas(conPropuestas) }; guardar("16-tareas-desplegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun tareasDesplegadoOscuroFueraDeTema() { pantalla(WindowWidthSizeClass.Expanded, true) { tareas(EstadoAsistente(true, pregunta = "Cuéntame un chiste", respuesta = ChatLogica.RECHAZO, fueraDeTema = true), "Mañana tengo que") }; guardar("17-tareas-desplegado-oscuro-fuera-de-tema") }
}

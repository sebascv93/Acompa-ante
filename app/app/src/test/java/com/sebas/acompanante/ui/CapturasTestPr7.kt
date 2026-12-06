package com.sebas.acompanante.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.logic.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Capturas de PR7: panel maestro (resumen y ficha), estado «no disponible todavía» y casilla de términos del registro. Solo con -Pcapturas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class CapturasTestPr7 {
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

    private val mapaFalso: MapaRastro = { m, puntos ->
        Box(m.background(Color(0xFFDDE7D3)), contentAlignment = Alignment.Center) {
            Text("Mapa OpenStreetMap · ${puntos.size} punto(s) del recorrido")
        }
    }

    private val ultima = PuntoUbic(40.42, -3.70, 12.0, "2026-12-06T09:10:00Z")
    private val usuarios = listOf(
        ResumenUsuario("u1", "ana", "Ana", true, true, "2026-12-06T09:00:00Z", ultima, 3, 2, 1),
        ResumenUsuario("u2", "luis", "Luis", true, false, "2026-12-05T20:00:00Z", null, 0, 1, 0),
    )
    private val ficha = FichaUsuario(
        "u1", "ana", "Ana",
        tareas = listOf(
            TareaRemota("t1", "Comprar pan", "pendiente", "app", "mia", null, null, "Ana", null, false, null),
            TareaRemota("t2", "Recoger a Lucía", "pendiente", "app", "mia", null, null, "Ana", "Familia", true, null),
        ),
        sitios = listOf(SitioMaestro("Casa", "casa", 300), SitioMaestro("Colegio de Lucía", "otro", 500)),
        grupos = listOf(Grupo("g1", "Familia", "familia", 300, "admin", true, false, listOf(Miembro("u1", "ana", "Ana", "admin")))),
        alarmas = listOf(AlarmaEspejo(7, 0, "Trabajo", setOf(1, 2, 3, 4, 5), true)),
        alertas = listOf(AlertaReg("geovalla", "2026-12-06T08:00:00Z", null), AlertaReg("bateria", "2026-12-06T07:00:00Z", null)),
        ubicaciones = listOf(ultima, PuntoUbic(40.43, -3.71, 20.0, "2026-12-06T08:00:00Z")),
    )

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun resumenPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { PanelMaestroResumen(usuarios, true, false, {}, {}, mapaFalso) }; guardar("70-maestro-resumen-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun resumenDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { PanelMaestroResumen(usuarios, true, false, {}, {}, mapaFalso) }; guardar("71-maestro-resumen-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun fichaPlegado() { pantalla(WindowWidthSizeClass.Compact, false) { FichaMaestro(ficha, true, false, usuarios[0], {}, mapaFalso) }; guardar("72-maestro-ficha-plegado-claro") }

    @Test @Config(qualifiers = "w900dp-h800dp-land")
    fun fichaDesplegadoOscuro() { pantalla(WindowWidthSizeClass.Expanded, true) { FichaMaestro(ficha, true, false, usuarios[0], {}, mapaFalso) }; guardar("73-maestro-ficha-desplegado-oscuro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun noDisponible() { pantalla(WindowWidthSizeClass.Compact, false) { PanelMaestroResumen(emptyList(), false, false, {}, {}, mapaFalso) }; guardar("74-maestro-no-disponible-claro") }

    @Test @Config(qualifiers = "w384dp-h860dp-port")
    fun terminosRegistro() { pantalla(WindowWidthSizeClass.Compact, false) { ConsentimientoDemo() }; guardar("75-terminos-registro-plegado-claro") }

    @Composable private fun ConsentimientoDemo() {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Crear cuenta", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.Top) {
                Checkbox(checked = true, onCheckedChange = {})
                Text(Terminos.RESUMEN, Modifier.padding(top = 12.dp))
            }
            Card(Modifier.fillMaxWidth().weight(1f), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Text(Terminos.TEXTO, Modifier.verticalScroll(rememberScrollState()).padding(14.dp), style = MaterialTheme.typography.bodySmall)
            }
            Button({}, Modifier.fillMaxWidth(), enabled = true) { Text("Crear cuenta") }
        }
    }
}

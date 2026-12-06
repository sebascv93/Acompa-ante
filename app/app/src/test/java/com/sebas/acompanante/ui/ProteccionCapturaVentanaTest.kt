package com.sebas.acompanante.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Instant

/**
 * FLAG_SECURE de verdad sobre una ventana (Robolectric, sin gráficos nativos).
 * Las capturas siguen dibujando la vista a mano y no dependen de este flag.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(sdk = [28], application = android.app.Application::class)
class ProteccionCapturaVentanaTest {
    @get:Rule val regla = createAndroidComposeRule<ComponentActivity>()

    @Test fun pedirYSoltarElFlagEnLaVentana() {
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        assertFalse(ProteccionCaptura.activa(a.window))
        ProteccionCaptura.adquirir(a.window)
        ProteccionCaptura.adquirir(a.window)
        assertTrue(ProteccionCaptura.activa(a.window))
        assertEquals(2, ProteccionCaptura.cuenta(a.window))
        ProteccionCaptura.liberar(a.window)
        assertTrue(ProteccionCaptura.activa(a.window))
        ProteccionCaptura.liberar(a.window)
        assertFalse(ProteccionCaptura.activa(a.window))
        ProteccionCaptura.liberar(a.window)
        assertFalse(ProteccionCaptura.activa(a.window))
    }

    @Test fun alEntrarEnLaPantallaSePoneYAlSalirSeQuita() {
        var dentro by mutableStateOf(true)
        regla.setContent { if (dentro) ProteccionCaptura() else Text("Inicio") }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        regla.runOnIdle { dentro = false }
        regla.waitForIdle()
        assertFalse(ProteccionCaptura.activa(regla.activity.window))
        assertEquals(0, ProteccionCaptura.cuenta(regla.activity.window))
    }

    @Test fun dosCapasNoQuitanHastaLaUltima() {
        var capas by mutableIntStateOf(2)
        regla.setContent {
            if (capas >= 1) ProteccionCaptura()
            if (capas >= 2) ProteccionCaptura()
            if (capas == 0) Text("fuera")
        }
        regla.waitForIdle()
        assertEquals(2, ProteccionCaptura.cuenta(regla.activity.window))
        regla.runOnIdle { capas = 1 }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        assertEquals(1, ProteccionCaptura.cuenta(regla.activity.window))
        regla.runOnIdle { capas = 0 }
        regla.waitForIdle()
        assertFalse(ProteccionCaptura.activa(regla.activity.window))
    }

    @Test fun adminConContrasenaTemporalProtegeLaActivityYElDialogo() {
        val secreto = SecretoAdmin("Contraseña temporal de @ana", "Tmp-9x", "Se enseña solo ahora.", "texto")
        var dentro by mutableStateOf(true)
        regla.setContent { if (dentro) MaterialTheme { admin(SeccionAdmin.USUARIOS, secreto) } else Text("Inicio") }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        val dialogo = ShadowDialog.getLatestDialog()
        assertNotNull(dialogo)
        assertTrue(dialogo.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // El secreto va dentro del diálogo: esa ventana también entra en la cuenta, no solo la Activity.
        assertTrue(ProteccionCaptura.cuenta(dialogo.window!!) >= 1)
        regla.runOnIdle { dentro = false }
        regla.waitForIdle()
        assertFalse(ProteccionCaptura.activa(regla.activity.window))
    }

    @Test fun cambioDeContrasenaPanelYFichaTambienYAlSalirNo() {
        var pantalla by mutableStateOf("cambio")
        regla.setContent {
            MaterialTheme {
                when (pantalla) {
                    "cambio" -> PantallaCambioPassword()
                    "resumen" -> PanelMaestroResumen(emptyList(), true, false, {}, {}, { _, _ -> })
                    "ficha" -> FichaMaestro(null, false, false, null, {}, { _, _ -> })
                    else -> Text("Ajustes")
                }
            }
        }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        regla.runOnIdle { pantalla = "resumen" }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        regla.runOnIdle { pantalla = "ficha" }
        regla.waitForIdle()
        assertTrue(ProteccionCaptura.activa(regla.activity.window))
        regla.runOnIdle { pantalla = "ajustes" }
        regla.waitForIdle()
        assertFalse(ProteccionCaptura.activa(regla.activity.window))
        assertEquals(0, ProteccionCaptura.cuenta(regla.activity.window))
    }

    @Composable private fun admin(seccion: SeccionAdmin, secreto: SecretoAdmin?) = AdminContenido(
        seccion, {}, emptyList(), false, "", secreto, null, emptyMap(), true, "yo", AccionesAdmin(), Instant.parse("2026-12-06T09:00:00Z"),
    )
}

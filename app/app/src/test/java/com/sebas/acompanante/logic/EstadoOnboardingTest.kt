package com.sebas.acompanante.logic

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** El asistente solo sale tras un alta nueva; las instalaciones que actualizan no lo ven; el flag persiste. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EstadoOnboardingTest {
    private val c: Context = RuntimeEnvironment.getApplication()
    private fun prefs() = c.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
    private fun limpiar() { prefs().edit().clear().commit() }

    @Test fun porDefectoNoEstaCompletado() { limpiar(); assertFalse(EstadoOnboarding.de(c).completado) }

    // (a) tras un alta nueva sí sale
    @Test fun trasAltaNuevaSaleElAsistente() {
        limpiar()
        EstadoOnboarding.de(c).marcarAltaNueva()
        assertTrue(EstadoOnboarding.de(c).debeLanzarAlArrancar())   // nueva instancia = otro arranque
        assertTrue(EstadoOnboarding.de(c).pendienteAlta)
        assertTrue(OnboardingLogica.debeMostrar(EstadoOnboarding.de(c).pendienteAlta, reabiertoAMano = false))
    }

    // (b) instalación existente que actualiza: no lo ve y queda marcado como completado
    @Test fun instalacionExistenteNoLoVeYQuedaCompletada() {
        limpiar()                                   // sin flag ni alta: así queda una instalación previa
        assertFalse(prefs().contains(EstadoOnboarding.CLAVE))
        assertFalse(EstadoOnboarding.de(c).debeLanzarAlArrancar())
        assertTrue(prefs().contains(EstadoOnboarding.CLAVE))
        assertTrue(EstadoOnboarding.de(c).completado)
        assertFalse(EstadoOnboarding.de(c).debeLanzarAlArrancar())   // y sigue sin salir en arranques posteriores
    }

    @Test fun entrarConCuentaExistenteSinAltaNoLoMuestra() {
        limpiar()
        assertFalse(EstadoOnboarding.de(c).debeLanzarAlArrancar())   // login, no registro: no se marca la alta
        assertFalse(EstadoOnboarding.de(c).pendienteAlta)
    }

    @Test fun terminarOMasTardeLoDejaCompletadoYNoSeRepite() {
        limpiar()
        EstadoOnboarding.de(c).marcarAltaNueva()
        assertTrue(EstadoOnboarding.de(c).debeLanzarAlArrancar())
        EstadoOnboarding.de(c).terminar()
        val e = EstadoOnboarding.de(c)
        assertTrue(e.completado); assertFalse(e.pendienteAlta)
        assertFalse(e.debeLanzarAlArrancar())                      // no se repite en el siguiente arranque
        assertEquals("onboarding_completado", EstadoOnboarding.CLAVE)
        assertTrue(prefs().getBoolean("onboarding_completado", false))
    }

    @Test fun siSeCierraLaAppAMitadDelAsistenteVuelveASalir() {
        limpiar()
        EstadoOnboarding.de(c).marcarAltaNueva()
        assertTrue(EstadoOnboarding.de(c).debeLanzarAlArrancar())
        assertTrue(EstadoOnboarding.de(c).debeLanzarAlArrancar())   // sin pulsar Terminar sigue pendiente
    }

    // (c) reabrir desde Ajustes sigue funcionando aunque esté completado
    @Test fun reabrirDesdeAjustesSigueFuncionando() {
        limpiar()
        val e = EstadoOnboarding.de(c); e.marcarAltaNueva(); e.terminar()
        assertFalse(EstadoOnboarding.de(c).debeLanzarAlArrancar())
        assertTrue(OnboardingLogica.debeMostrar(EstadoOnboarding.de(c).pendienteAlta, reabiertoAMano = true))
        EstadoOnboarding.de(c).terminar()                           // al cerrar de nuevo sigue completado
        assertTrue(EstadoOnboarding.de(c).completado); assertFalse(EstadoOnboarding.de(c).debeLanzarAlArrancar())
    }

    @Test fun unNuevoAltaVuelveAMostrarloAunqueHubieraCompletado() {
        limpiar()
        val e = EstadoOnboarding.de(c); e.marcarAltaNueva(); e.terminar()
        EstadoOnboarding.de(c).marcarAltaNueva()                    // otra cuenta nueva en el mismo móvil
        assertTrue(EstadoOnboarding.de(c).debeLanzarAlArrancar())
    }
}

package com.sebas.acompanante.logic

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** El flag «onboarding_completado» persiste entre instancias (como entre arranques de la app). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EstadoOnboardingTest {
    private val c: Context = ApplicationProvider.getApplicationContext()

    @Test fun porDefectoNoEstaCompletado() { assertFalse(EstadoOnboarding.de(c).completado) }

    @Test fun completadoPersiste() {
        EstadoOnboarding.de(c).completado = true
        assertTrue(EstadoOnboarding.de(c).completado)   // nueva instancia, mismas preferencias
        assertTrue(c.getSharedPreferences("onboarding", Context.MODE_PRIVATE).getBoolean(EstadoOnboarding.CLAVE, false))
        assertEquals("onboarding_completado", EstadoOnboarding.CLAVE)
    }

    @Test fun reabrirYTerminarLoDejaCompletado() {
        val e = EstadoOnboarding.de(c); e.completado = true
        assertTrue(OnboardingLogica.debeMostrar(e.completado, reabiertoAMano = true))
        e.completado = true
        assertFalse(OnboardingLogica.debeMostrar(EstadoOnboarding.de(c).completado, reabiertoAMano = false))
    }
}

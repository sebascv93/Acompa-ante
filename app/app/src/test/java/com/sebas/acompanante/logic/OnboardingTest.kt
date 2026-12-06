package com.sebas.acompanante.logic

import org.junit.Assert.*
import org.junit.Test

class OnboardingTest {
    private fun e(sdk: Int = 35, notif: Boolean = false, exactas: Boolean = false, ubic: Boolean = false, fondo: Boolean = false,
                  bateria: Boolean = false, datos: Int = 1, pantalla: Boolean = false, fab: String = "samsung") =
        EntornoOnb(sdk, notif, exactas, ubic, fondo, bateria, datos, pantalla, fab)

    @Test fun ordenDeLosPasosConConsentimiento() {
        assertEquals(listOf(PasoOnb.NOTIFICACIONES, PasoOnb.ALARMAS_EXACTAS, PasoOnb.UBICACION, PasoOnb.UBICACION_FONDO,
            PasoOnb.BATERIA, PasoOnb.DATOS_FONDO, PasoOnb.PANTALLA_COMPLETA, PasoOnb.FABRICANTE), OnboardingLogica.pasos(true))
    }
    @Test fun segundoPlanoVaDespuesDePrimerPlano() {
        val l = OnboardingLogica.pasos(true); assertTrue(l.indexOf(PasoOnb.UBICACION) < l.indexOf(PasoOnb.UBICACION_FONDO))
    }
    @Test fun sinConsentimientoSeOmiteLaUbicacion() {
        val l = OnboardingLogica.pasos(false)
        assertFalse(PasoOnb.UBICACION in l); assertFalse(PasoOnb.UBICACION_FONDO in l); assertEquals(6, l.size)
        assertEquals(PasoOnb.NOTIFICACIONES, l.first()); assertEquals(PasoOnb.FABRICANTE, l.last())
    }
    @Test fun todoPendienteEnAndroidModerno() {
        val x = e()
        listOf(PasoOnb.NOTIFICACIONES, PasoOnb.ALARMAS_EXACTAS, PasoOnb.UBICACION, PasoOnb.UBICACION_FONDO, PasoOnb.BATERIA, PasoOnb.PANTALLA_COMPLETA)
            .forEach { assertEquals(it.name, EstadoPaso.PENDIENTE, OnboardingLogica.estado(it, x)) }
        assertEquals(EstadoPaso.CONCEDIDO, OnboardingLogica.estado(PasoOnb.DATOS_FONDO, x))   // ahorro de datos desactivado
        assertEquals(EstadoPaso.INFO, OnboardingLogica.estado(PasoOnb.FABRICANTE, x))
        assertEquals(7, OnboardingLogica.pendientes(x.copy(restriccionDatos = 3), true))
    }
    @Test fun todoConcedido() {
        val x = e(notif = true, exactas = true, ubic = true, fondo = true, bateria = true, datos = 2, pantalla = true)
        assertEquals(0, OnboardingLogica.pendientes(x, true))
    }
    @Test fun noNecesarioSegunVersion() {
        // Android 8 (26): sin alarmas exactas, sin ubicación en 2º plano aparte, sin permiso de pantalla completa.
        val viejo = e(sdk = 26)
        assertEquals(EstadoPaso.NO_NECESARIO, OnboardingLogica.estado(PasoOnb.ALARMAS_EXACTAS, viejo))
        assertEquals(EstadoPaso.NO_NECESARIO, OnboardingLogica.estado(PasoOnb.UBICACION_FONDO, viejo))
        assertEquals(EstadoPaso.NO_NECESARIO, OnboardingLogica.estado(PasoOnb.PANTALLA_COMPLETA, viejo))
        // Android 12 (31): alarmas exactas sí cuentan; pantalla completa (34) todavía no.
        assertEquals(EstadoPaso.PENDIENTE, OnboardingLogica.estado(PasoOnb.ALARMAS_EXACTAS, e(sdk = 31)))
        assertEquals(EstadoPaso.NO_NECESARIO, OnboardingLogica.estado(PasoOnb.PANTALLA_COMPLETA, e(sdk = 33)))
        assertEquals(EstadoPaso.PENDIENTE, OnboardingLogica.estado(PasoOnb.PANTALLA_COMPLETA, e(sdk = 34)))
        assertEquals(EstadoPaso.NO_NECESARIO, OnboardingLogica.estado(PasoOnb.UBICACION_FONDO, e(sdk = 28)))
        assertEquals(EstadoPaso.PENDIENTE, OnboardingLogica.estado(PasoOnb.UBICACION_FONDO, e(sdk = 29)))
    }
    @Test fun datosEnSegundoPlanoSoloPendienteSiRestringe() {
        assertEquals(EstadoPaso.PENDIENTE, OnboardingLogica.estado(PasoOnb.DATOS_FONDO, e(datos = 3)))
        assertEquals(EstadoPaso.CONCEDIDO, OnboardingLogica.estado(PasoOnb.DATOS_FONDO, e(datos = 2)))
        assertEquals(EstadoPaso.CONCEDIDO, OnboardingLogica.estado(PasoOnb.DATOS_FONDO, e(datos = 1)))
    }
    @Test fun fondoSoloSePideConPrimerPlano() {
        assertFalse(OnboardingLogica.puedePedir(PasoOnb.UBICACION_FONDO, e(ubic = false)))
        assertTrue(OnboardingLogica.puedePedir(PasoOnb.UBICACION_FONDO, e(ubic = true)))
        assertTrue(OnboardingLogica.puedePedir(PasoOnb.BATERIA, e()))
    }
    @Test fun fabricantes() {
        assertEquals(Fabricante.XIAOMI, OnboardingLogica.fabricante("Xiaomi")); assertEquals(Fabricante.XIAOMI, OnboardingLogica.fabricante("POCO"))
        assertEquals(Fabricante.SAMSUNG, OnboardingLogica.fabricante("samsung")); assertEquals(Fabricante.HUAWEI, OnboardingLogica.fabricante("HUAWEI"))
        assertEquals(Fabricante.OTRO, OnboardingLogica.fabricante("Google")); assertEquals(Fabricante.OTRO, OnboardingLogica.fabricante(null))
        Fabricante.entries.forEach { assertTrue(OnboardingLogica.instrucciones(it).isNotEmpty()) }
    }
    @Test fun seMuestraSoloTrasAltaNuevaOReabierto() {
        assertTrue(OnboardingLogica.debeMostrar(pendienteAlta = true, reabiertoAMano = false))
        assertFalse(OnboardingLogica.debeMostrar(pendienteAlta = false, reabiertoAMano = false))
        assertTrue(OnboardingLogica.debeMostrar(pendienteAlta = false, reabiertoAMano = true))
    }
}

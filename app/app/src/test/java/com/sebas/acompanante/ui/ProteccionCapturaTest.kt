package com.sebas.acompanante.ui

import org.junit.Assert.*
import org.junit.Test

/** La cuenta de FLAG_SECURE no depende de Android: se prueba el encendido y el apagado. */
class ProteccionCapturaTest {
    @Test fun laPrimeraPeticionEnciendeYLaUltimaApaga() {
        val encendidas = mutableSetOf<String>()
        val p = proteccion(encendidas)
        p.adquirir("admin")
        assertEquals(setOf("admin"), encendidas)
        p.adquirir("admin")
        assertEquals(2, p.cuenta("admin"))
        p.liberar("admin")
        assertEquals(setOf("admin"), encendidas)
        p.liberar("admin")
        assertTrue(encendidas.isEmpty())
        assertEquals(0, p.cuenta("admin"))
    }

    @Test fun soltarDeMasNoQuitaUnaProteccionQueSiguePedida() {
        val encendidas = mutableSetOf<String>()
        val p = proteccion(encendidas)
        p.adquirir("maestro")
        p.liberar("maestro")
        p.liberar("maestro")
        assertTrue(encendidas.isEmpty())
        p.adquirir("maestro")
        assertEquals(setOf("maestro"), encendidas)
    }

    @Test fun ventanasDistintasNoSePisan() {
        val encendidas = mutableSetOf<String>()
        val p = proteccion(encendidas)
        p.adquirir("activity")
        p.adquirir("dialogo")
        p.liberar("activity")
        assertEquals(setOf("dialogo"), encendidas)
        p.liberar("dialogo")
        assertTrue(encendidas.isEmpty())
    }

    @Test fun alVolverAPedirTrasSoltarSeEnciendeOtraVez() {
        val encendidas = mutableSetOf<String>()
        val p = proteccion(encendidas)
        p.adquirir("cambio")
        p.liberar("cambio")
        assertTrue(encendidas.isEmpty())
        p.adquirir("cambio")
        assertEquals(setOf("cambio"), encendidas)
        assertEquals(1, p.cuenta("cambio"))
    }

    private fun proteccion(encendidas: MutableSet<String>) = ProteccionVentanas(
        poner = { encendidas += it as String },
        quitar = { encendidas -= it as String },
    )
}

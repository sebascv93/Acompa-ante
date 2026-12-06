package com.sebas.acompanante.logic

import com.sebas.acompanante.logic.Despertar.Decision.*
import org.junit.Assert.*
import org.junit.Test

class DespertarTest {
    private val min = 60_000L
    private val e = Despertar.Estado(inicioMs = 0)

    @Test fun sinApagarEscalaALos3Min() {
        assertEquals(SEGUIR, Despertar.decidir(e, 2 * min + 59_000))
        assertEquals(ESCALAR, Despertar.decidir(e, 3 * min))
    }
    @Test fun apagadaSinSenalesEscalaALos5Min() {
        val a = e.copy(apagadaMs = 1 * min)
        assertEquals(SEGUIR, Despertar.decidir(a, 4 * min))
        assertEquals(ESCALAR, Despertar.decidir(a, 5 * min))
    }
    @Test fun cualquierSenalBasta() {
        val a = e.copy(apagadaMs = min)
        assertEquals(DESPIERTO, Despertar.decidir(a.copy(movimiento = true), 6 * min))
        assertEquals(DESPIERTO, Despertar.decidir(a.copy(desbloqueo = true), 6 * min))
        assertEquals(DESPIERTO, Despertar.decidir(a.copy(confirmado = true), 6 * min))
    }
    @Test fun movimientoSinApagarNoBasta() {
        assertEquals(ESCALAR, Despertar.decidir(e.copy(movimiento = true), 3 * min))
    }
    @Test fun apagadaTardeTieneMargen() {
        val a = e.copy(apagadaMs = 4 * min + 50_000)
        assertEquals(SEGUIR, Despertar.decidir(a, 5 * min + 10_000))
        assertEquals(ESCALAR, Despertar.decidir(a, 5 * min + 50_000))
    }
    @Test fun yaEscaladaNoRepite() { assertEquals(SEGUIR, Despertar.decidir(e.copy(escalada = true), 10 * min)) }
    @Test fun comprobacionAcotada() {
        assertEquals(15_000L, Despertar.proximaComprobacion(e, 0))
        assertEquals(1_000L, Despertar.proximaComprobacion(e, 10 * min))
    }
    @Test fun volumenMaximoSoloConAviso() {
        assertEquals(15, Despertar.volumen(15, avisoAceptado = true, auriculares = false))
        assertEquals(12, Despertar.volumen(15, avisoAceptado = false, auriculares = false))
        assertEquals(8, Despertar.volumen(15, avisoAceptado = true, auriculares = true))
        assertEquals(0, Despertar.volumen(0, true, false))
    }
    @Test fun salidaConRespaldo() {
        assertEquals(Despertar.Salida.Bluetooth("AA:BB", "JBL"), Despertar.salida("AA:BB", "JBL", listOf("aa:bb")))
        assertEquals(Despertar.Salida.Altavoz, Despertar.salida("AA:BB", "JBL", emptyList()))
        assertEquals(Despertar.Salida.Altavoz, Despertar.salida("", "", listOf("AA:BB")))
    }
}

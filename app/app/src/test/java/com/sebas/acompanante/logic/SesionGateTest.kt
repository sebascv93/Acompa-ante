package com.sebas.acompanante.logic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** La sesión renovada, el bloqueo real del segundo plano y la cuenta desactivada, sin red. */
class SesionGateTest {
    private fun local(marca: Boolean, expira: Long = 10_000, refresh: String = "ref", access: String = "acc") =
        SesionGate.Local(access, refresh, expira, marca)

    @Test fun renovarCopiaLaMarcaYNoEntregaElToken() {
        val ahora = 20_000L
        val vieja = local(marca = false, expira = 1_000)
        assertEquals(SesionGate.Siguiente.Renovar, SesionGate.siguiente(vieja, ahora, SesionGate.Uso.NORMAL))
        val t = SesionGate.trasRenovar(vieja, "acc2", "ref2", 90_000, debeCambiarPassword = true, SesionGate.Uso.NORMAL)
        assertTrue(t is SesionGate.TrasRenovar.Bloqueado)
        val e = (t as SesionGate.TrasRenovar.Bloqueado).estado
        assertEquals("acc2", e.access)
        assertEquals("ref2", e.refresh)
        assertTrue(e.debeCambiarPassword)
        assertTrue(e.renovada)
    }

    @Test fun renovarSinMarcaSigueYUnaMarcaExplicitaFalseLaQuita() {
        val vieja = local(marca = true, expira = 1_000)
        val t = SesionGate.trasRenovar(vieja, "acc2", "", 90_000, debeCambiarPassword = false, SesionGate.Uso.CAMBIO_PASSWORD)
        assertTrue(t is SesionGate.TrasRenovar.Permitido)
        val e = (t as SesionGate.TrasRenovar.Permitido).estado
        assertEquals("ref", e.refresh) // el refresh en blanco no borra el anterior
        assertFalse(e.debeCambiarPassword)
    }

    @Test fun conLaMarcaPuestaNoRenuevaNiDevuelveToken() {
        val ahora = 20_000L
        val s = local(marca = true, expira = 1_000)
        assertEquals(SesionGate.Siguiente.Bloqueado, SesionGate.siguiente(s, ahora, SesionGate.Uso.NORMAL))
        assertEquals(SesionGate.Siguiente.Renovar, SesionGate.siguiente(s, ahora, SesionGate.Uso.CAMBIO_PASSWORD))
        val cambio = SesionGate.trasRenovar(s, "acc2", "ref2", 90_000, true, SesionGate.Uso.CAMBIO_PASSWORD)
        assertTrue(cambio is SesionGate.TrasRenovar.Permitido)
        assertEquals("acc2", (cambio as SesionGate.TrasRenovar.Permitido).estado.access)
    }

    @Test fun sinAccessNoHaySesionYConTokenVigenteSeUsa() {
        assertEquals(SesionGate.Siguiente.SinSesion, SesionGate.siguiente(local(false, access = ""), 0, SesionGate.Uso.NORMAL))
        val s = local(false, expira = 120_000)
        assertEquals(SesionGate.Siguiente.Usar("acc"), SesionGate.siguiente(s, 1_000, SesionGate.Uso.NORMAL))
        // A un minuto de caducar, toca renovar.
        assertEquals(SesionGate.Siguiente.Renovar, SesionGate.siguiente(s, 120_000 - 59_000, SesionGate.Uso.NORMAL))
        // Sin refresh no se puede renovar: se sigue con el access que hay.
        assertEquals(SesionGate.Siguiente.Usar("acc"), SesionGate.siguiente(s.copy(refresh = "", expira = 1_000), 50_000, SesionGate.Uso.NORMAL))
    }

    @Test fun elSegundoPlanoNoUsaLaSesionSiHayQueCambiarLaContrasena() {
        assertFalse(SesionGate.sesionUtilizable("acc", debeCambiarPassword = true))
        assertFalse(SesionGate.sesionUtilizable("", debeCambiarPassword = false))
        assertFalse(SesionGate.sesionUtilizable("acc", debeCambiarPassword = false, demo = true))
        assertTrue(SesionGate.sesionUtilizable("acc", debeCambiarPassword = false))
    }

    @Test fun unSelectVacioNoEsCuentaDesactivada() {
        assertFalse(SesionGate.selectVacioEsDesactivacion(0))
        assertFalse(SesionGate.selectVacioEsDesactivacion(4))
        assertEquals(SesionGate.AccionSelect.CONFIRMAR_CON_YO_ACTIVO, SesionGate.accionTrasSelect(0))
        assertEquals(SesionGate.AccionSelect.SEGUIR, SesionGate.accionTrasSelect(1))
        assertEquals(SesionGate.Vigilia.DESACTIVADA, SesionGate.interpretarYoActivo(false))
        assertEquals(SesionGate.Vigilia.ACTIVA, SesionGate.interpretarYoActivo(true))
        assertEquals(SesionGate.Vigilia.DESCONOCIDA, SesionGate.interpretarYoActivo(null))
        assertEquals(false, SesionGate.booleanoYoActivo(Json.parseToJsonElement("false")))
        assertEquals(true, SesionGate.booleanoYoActivo(JsonPrimitive(true)))
        assertEquals(true, SesionGate.booleanoYoActivo(JsonPrimitive("true")))
        assertEquals(false, SesionGate.booleanoYoActivo(JsonPrimitive("false")))
        assertNull(SesionGate.booleanoYoActivo(Json.parseToJsonElement("{}")))
        assertNull(SesionGate.booleanoYoActivo(JsonPrimitive("no")))
    }

    @Test fun laVigiliaNoMartilleaYElFondoPuedeForzarla() {
        assertTrue(SesionGate.tocaVigilar(0, 5_000, forzar = false))
        assertFalse(SesionGate.tocaVigilar(1_000, 31_000, forzar = false))
        assertTrue(SesionGate.tocaVigilar(1_000, 62_000, forzar = false))
        assertFalse(SesionGate.tocaVigilar(1_000, 6_000, forzar = true))
        assertTrue(SesionGate.tocaVigilar(1_000, 20_000, forzar = true))
    }
}

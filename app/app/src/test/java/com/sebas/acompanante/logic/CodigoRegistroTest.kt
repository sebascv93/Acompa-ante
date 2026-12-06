package com.sebas.acompanante.logic

import com.sebas.acompanante.net.Supabase
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

/** v3.2: el campo «Código de familia o invitación» del alta. */
class CodigoRegistroTest {
    @Test fun normaliza() {
        assertEquals("DRQ2-ZF5E", Credenciales.normalizarCodigo("  drq2-zf5e "))
        assertEquals("DRQ2-ZF5E", Credenciales.normalizarCodigo("drq2 - zf5e"))
        assertEquals("FAMILIA2026", Credenciales.normalizarCodigo("Familia2026"))
    }
    @Test fun minimoCuatro() {
        assertNotNull(Credenciales.errorCodigoFamilia("ab "))
        assertNotNull(Credenciales.errorCodigoFamilia(" a b "))
        assertNull(Credenciales.errorCodigoFamilia("abcd"))
        assertNull(Credenciales.errorCodigoFamilia("DRQ2-ZF5E"))
        assertTrue(Credenciales.errorCodigoFamilia("")!!.contains("invitación"))
    }
    @Test fun reconoceInvitacion() {
        assertTrue(Credenciales.pareceInvitacion("drq2-zf5e"))
        assertFalse(Credenciales.pareceInvitacion("Familia2026"))
        assertFalse(Credenciales.pareceInvitacion("DRQ2ZF5E"))
    }
    @Test fun erroresDelAlta() {
        fun m(t: String) = Supabase.mensaje(buildJsonObject { put("msg", JsonPrimitive(t)) }, 500)
        assertTrue(m("Database error saving new user").contains("invitación"))
        assertTrue(m("codigo de familia no valido").contains("invitación"))
    }

    @Test fun trasElAltaSeRecarganGrupos() {
        val S = com.sebas.acompanante.data.Sesion
        S.irAGrupos.value = false
        val v = S.gruposVersion.intValue
        S.despuesDeRegistro("Familia2026")
        assertEquals(v + 1, S.gruposVersion.intValue); assertFalse(S.irAGrupos.value)
        S.despuesDeRegistro("drq2-zf5e")
        assertEquals(v + 2, S.gruposVersion.intValue); assertTrue(S.irAGrupos.value)
        S.irAGrupos.value = false
    }
}

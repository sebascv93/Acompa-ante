package com.sebas.acompanante.net

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ErroresSupabaseTest {
    private fun m(texto: String, code: Int = 400) = Supabase.mensaje(buildJsonObject { put("message", texto) }, code)

    @Test fun cuentaDesactivadaTieneUnTextoUnico() {
        assertEquals("Tu cuenta está desactivada. Habla con el administrador.", m("cuenta desactivada"))
        assertEquals(Supabase.CUENTA_DESACTIVADA, m("Error: Cuenta desactivada (P0001)"))
        assertTrue(Supabase.esDesactivada(Supabase.SbError(400, m("cuenta desactivada"))))
        assertFalse(Supabase.esDesactivada(Supabase.SbError(400, "otra cosa")))
        assertTrue(Supabase.esDebeCambiar(Supabase.SbError(403, Supabase.DEBE_CAMBIAR_PASSWORD)))
        assertFalse(Supabase.esDesactivada(Supabase.SbError(403, Supabase.DEBE_CAMBIAR_PASSWORD)))
        assertFalse(Supabase.esDebeCambiar(Supabase.SbError(400, m("cuenta desactivada"))))
    }
    @Test fun sesionCerradaDelServidorCierraLaSesionConOtroAviso() {
        // v3.6 exigir_sesion_propia: raise exception 'sesión cerrada' (P0001). No es «cuenta desactivada».
        assertEquals(Supabase.SESION_CERRADA, m("sesión cerrada"))
        assertEquals(Supabase.SESION_CERRADA, m("Error: sesión cerrada (P0001)"))
        assertEquals(Supabase.SESION_CERRADA, m("sesion cerrada"))
        val e = Supabase.SbError(400, m("sesión cerrada"), "P0001")
        assertTrue(Supabase.esSesionCerrada(e))
        assertTrue(Supabase.esFinDeSesion(e))
        assertTrue(Supabase.cierraLaSesion(e.message!!))
        assertFalse(Supabase.esDesactivada(e))
        assertFalse(Supabase.esSesionCerrada(Supabase.SbError(400, m("cuenta desactivada"), "P0001")))
        assertTrue(Supabase.cierraLaSesion(Supabase.CUENTA_DESACTIVADA))
        assertEquals("Tu sesión ha caducado. Vuelve a entrar.", m("JWT expired"))
        assertFalse(Supabase.cierraLaSesion(m("JWT expired")))
    }
    @Test fun erroresDeAdministracionConLosTextosReales() {
        assertEquals("Solo el administrador general puede hacer eso.", m("solo el administrador general"))
        assertEquals("Solo el administrador del grupo puede hacer eso.", m("solo el administrador"))   // no se pisan
        assertEquals("Esa función no existe en el servidor.", m("función no válida"))
        assertEquals("No se puede desactivar al último administrador general.", m("no puedes desactivar al último administrador"))
        assertEquals("No puedes desactivar tu propia cuenta.", m("no puedes desactivarte"))
        assertEquals("Ese usuario ya no existe o no tiene cuenta de Acompañante.", m("usuario no válido"))
        assertEquals("Demasiados intentos. Espera unos minutos.", m("demasiados intentos"))
    }
    @Test fun cambioDeContrasenaIgualALaActual() {
        assertEquals("La contraseña nueva tiene que ser distinta de la actual.", m("New password should be different from the old password."))
        assertEquals("La contraseña debe tener al menos 6 caracteres.", m("Password should be at least 6 characters."))
    }
}

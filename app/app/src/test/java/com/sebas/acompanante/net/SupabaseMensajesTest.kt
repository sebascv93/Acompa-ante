package com.sebas.acompanante.net

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

class SupabaseMensajesTest {
    private fun m(t: String) = Supabase.mensaje(buildJsonObject { put("message", JsonPrimitive(t)) }, 400)

    @Test fun erroresDeCambiarSitio() {
        assertEquals("Solo quien creó la tarea puede cambiarle el sitio.", m("no autorizado"))
        assertEquals("Ese sitio no es tuyo o ya no existe. Elige otro.", m("sitio no válido"))
        assertEquals("Esa tarea está cancelada y no se puede cambiar.", m("la tarea está cancelada"))
    }

    @Test fun funcionAusenteEsNoDisponible() {
        assertTrue(Supabase.faltaFuncion(Supabase.SbError(404, "x", "PGRST202")))
        assertTrue(Supabase.faltaFuncion(Supabase.SbError(404, "x")))
        assertFalse(Supabase.faltaFuncion(Supabase.SbError(400, "sitio no válido", "P0001")))
        assertTrue(SIN_CAMBIAR_SITIO.contains("no está disponible todavía"))
    }
}

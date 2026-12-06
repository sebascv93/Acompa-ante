package com.sebas.acompanante.net

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TareasSupabaseTest {
    private val llamadas = mutableListOf<Pair<String, JsonObject>>()
    private fun backend(sinOrigen: Boolean) = TareasSupabase({ error("sin ajustes en la prueba") }, { f, a ->
        llamadas += f to a
        if (sinOrigen && "p_origen" in a) throw Supabase.SbError(404, "Could not find the function", "PGRST202")
        JsonPrimitive("11111111-1111-4111-8111-111111111111")
    }, { _, _ -> fail("sin PATCH") })

    @Test fun chatMandaOrigenYConV31NoReintenta() {
        backend(false).crear("Comprar pan", null, "chat")
        assertEquals(1, llamadas.size); assertEquals("chat", llamadas[0].second["p_origen"]?.jsonPrimitive?.content)
    }
    @Test fun sinV31ReintentaSinOrigen() {
        val id = backend(true).crear("Comprar pan", null, "chat")
        assertEquals("11111111-1111-4111-8111-111111111111", id)
        assertEquals(2, llamadas.size); assertFalse("p_origen" in llamadas[1].second)
    }
    @Test fun aManoNoMandaOrigen() {
        backend(true).crear("Llamar al médico", null, "app")
        assertEquals(1, llamadas.size); assertFalse("p_origen" in llamadas[0].second)
    }
    @Test fun completarSoloPorRpc() {
        backend(false).completar("t1")
        assertEquals("completar_tarea", llamadas.single().first)
        assertEquals("t1", llamadas.single().second["p_tarea"]?.jsonPrimitive?.content)
    }
    @Test fun completarSinFuncionNoHacePatch() {
        val b = TareasSupabase({ error("no debe tocar la tabla") }, { _, _ -> throw Supabase.SbError(404, "x", "PGRST202") }, { _, _ -> fail("sin PATCH") })
        assertThrows(Supabase.SbError::class.java) { b.completar("t1") }
    }
    @Test fun cambiarSitioSinV31EsNoDisponible() {
        val b = TareasSupabase({ error("no") }, { _, _ -> throw Supabase.SbError(404, "x", "PGRST202") }, { _, _ -> fail("sin PATCH") })
        val e = assertThrows(Supabase.SbError::class.java) { b.asignarSitio("t1", null) }
        assertEquals(SIN_CAMBIAR_SITIO, e.message)
    }

    @Test fun reabrirPorRpc() {
        val parches = mutableListOf<String>()
        val b = TareasSupabase({ error("no") }, { f, a -> llamadas += f to a; JsonNull }, { r, _ -> parches += r })
        b.reabrir("t1")
        assertEquals("reabrir_tarea", llamadas.single().first)
        assertEquals("t1", llamadas.single().second["p_tarea"]?.jsonPrimitive?.content)
        assertTrue(parches.isEmpty())
    }
    @Test fun reabrirSinV31UsaPatchSinError() {
        val parches = mutableListOf<Pair<String, JsonObject>>()
        val b = TareasSupabase({ error("no") }, { _, _ -> throw Supabase.SbError(404, "x", "PGRST202") }, { r, c -> parches += r to c })
        b.reabrir("t1")
        assertEquals("/rest/v1/tareas?id=eq.t1", parches.single().first)
        assertEquals("pendiente", parches.single().second["estado"]?.jsonPrimitive?.content)
    }
    @Test fun reabrirOtrosErroresSeMuestran() {
        val b = TareasSupabase({ error("no") }, { _, _ -> throw Supabase.SbError(400, "no puedes reabrir una tarea cancelada", "P0001") }, { _, _ -> fail("no debe hacer PATCH") })
        assertThrows(Supabase.SbError::class.java) { b.reabrir("t1") }
    }
}

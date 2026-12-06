package com.sebas.acompanante.net

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AdminSupabaseTest {
    private val llamadas = mutableListOf<Pair<String, JsonObject>>()
    private fun ok(r: JsonElement = JsonNull) = AdminSupabase { f, a -> llamadas += f to a; r }
    private fun falta(pg: String = "PGRST202", code: Int = 404) = AdminSupabase { _, _ -> throw Supabase.SbError(code, "Could not find the function", pg) }
    private fun <T> sync(block: suspend () -> T): T = runBlocking { block() }

    @Test fun esSuperadminLlamaALaRpc() = sync {
        assertTrue(ok(JsonPrimitive(true)).esSuperadmin()); assertEquals("es_superadmin", llamadas.single().first)
        assertFalse(ok(JsonPrimitive(false)).esSuperadmin())
    }
    @Test fun esSuperadminSinFuncionEsFalso() = sync { assertFalse(falta().esSuperadmin()); assertFalse(falta("", 404).esSuperadmin()) }
    @Test fun esSuperadminOtrosErroresSePropagan() {
        assertThrows(Supabase.SbError::class.java) { sync { AdminSupabase { _, _ -> throw Supabase.SbError(-1, "Sin conexión con el servidor") }.esSuperadmin() } }
    }
    @Test fun rotarDevuelveElCodigo() = sync {
        assertEquals("K7QF-29XM", ok(JsonPrimitive("K7QF-29XM")).rotarCodigoFamilia()); assertEquals("admin_rotar_codigo_familia", llamadas.single().first)
    }
    @Test fun rotarSinFuncionDiceNoDisponibleTodavia() {
        val e = assertThrows(Supabase.SbError::class.java) { sync { falta().rotarCodigoFamilia() } }
        assertEquals(ADMIN_NO_DISPONIBLE, e.message); assertTrue(e.message!!.contains("no está disponible todavía")); assertTrue(e.esNoDisponible())
    }
    @Test fun rotarConRespuestaVaciaFalla() { assertThrows(Supabase.SbError::class.java) { sync { ok(JsonPrimitive("")).rotarCodigoFamilia() } } }
    @Test fun usuariosLeeLaTabla() = sync {
        val r = ok(Json.parseToJsonElement("""[{"id":"u1","usuario":"ana","nombre":"Ana","activo":true,"grupos":[]}]""")).usuarios()
        assertEquals("ana", r.single().usuario); assertEquals("admin_usuarios", llamadas.single().first)
    }
    @Test fun usuariosSinFuncion404() { assertThrows(Supabase.SbError::class.java) { sync { falta("", 404).usuarios() } }.also { assertEquals(ADMIN_NO_DISPONIBLE, it.message) } }
    @Test fun setActivoManda_p_usuario_y_p_activo() = sync {
        ok().setActivo("u1", false)
        val (f, a) = llamadas.single(); assertEquals("admin_set_activo", f)
        assertEquals("u1", a["p_usuario"]?.jsonPrimitive?.content); assertEquals(false, a["p_activo"]?.jsonPrimitive?.boolean)
    }
    @Test fun resetPasswordDevuelveLaTemporal() = sync { assertEquals("Tmp-123", ok(JsonPrimitive("Tmp-123")).resetPassword("u1")); assertEquals("admin_reset_password", llamadas.single().first) }
    @Test fun resetPasswordSinFuncionEsNoDisponible() {
        val e = assertThrows(Supabase.SbError::class.java) { sync { falta().resetPassword("u1") } }
        assertEquals(RESET_NO_DISPONIBLE, e.message); assertTrue(e.esNoDisponible())
    }
    @Test fun funcionesGlobalesMandanUsuarioNulo() = sync {
        val r = ok(Json.parseToJsonElement("""{"mapa":false}""")).funciones(null)
        assertEquals(mapOf("mapa" to false), r)
        assertEquals(JsonNull, llamadas.single().second["p_usuario"])
    }
    @Test fun setFuncionPorUsuarioYGlobal() = sync {
        ok().setFuncion("mapa", "u1", false); ok().setFuncion("asistente", null, true)
        assertEquals("admin_set_funcion", llamadas[0].first)
        assertEquals("mapa", llamadas[0].second["p_clave"]?.jsonPrimitive?.content); assertEquals("u1", llamadas[0].second["p_usuario"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, llamadas[1].second["p_usuario"]); assertEquals(true, llamadas[1].second["p_activa"]?.jsonPrimitive?.boolean)
    }
    @Test fun setFuncionSinFuncion() { assertThrows(Supabase.SbError::class.java) { sync { falta().setFuncion("mapa", null, false) } }.also { assertEquals(ADMIN_NO_DISPONIBLE, it.message) } }
    @Test fun erroresDelServidorSeMantienen() {
        val e = assertThrows(Supabase.SbError::class.java) { sync { AdminSupabase { _, _ -> throw Supabase.SbError(400, "Solo el administrador general puede hacer eso.", "P0001") }.usuarios() } }
        assertFalse(e.esNoDisponible())
    }
}

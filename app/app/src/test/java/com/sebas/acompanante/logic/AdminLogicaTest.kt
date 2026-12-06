package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class AdminLogicaTest {
    private fun j(s: String) = Json.parseToJsonElement(s)

    private val lista = listOf(
        UsuarioAdmin("1", "sebascv93", "Sebas Carrasco", true, null, null, listOf("Familia Carrasco")),
        UsuarioAdmin("2", "ana.g", "Ana García", true, null, null, listOf("Familia Carrasco", "Pádel")),
        UsuarioAdmin("3", "luis", "Luis", false, null, null, emptyList()),
    )

    @Test fun usuariosDesdeJsonDelServidor() {
        val r = AdminLogica.usuarios(j("""[{"id":"a","usuario":"ana","nombre":"Ana","activo":false,"creado":"2026-12-01T10:00:00.123456+00:00","ultimo_acceso":null,"grupos":["Familia","Pádel"]},{"sin":"id"}]"""))
        assertEquals(1, r.size)
        assertEquals("ana", r[0].usuario); assertFalse(r[0].activo); assertNull(r[0].ultimoAcceso)
        assertEquals(Instant.parse("2026-12-01T10:00:00.123456Z"), r[0].creado)
        assertEquals(listOf("Familia", "Pádel"), r[0].grupos)
    }
    @Test fun usuariosConRespuestaRaraDanListaVacia() {
        assertTrue(AdminLogica.usuarios(JsonNull).isEmpty()); assertTrue(AdminLogica.usuarios(j("{}")).isEmpty())
    }
    @Test fun busquedaSinTildesNiMayusculas() {
        assertEquals(listOf("2"), AdminLogica.filtrar(lista, "GARCIA").map { it.id })
        assertEquals(listOf("2"), AdminLogica.filtrar(lista, "padel").map { it.id })
        assertEquals(listOf("1", "2"), AdminLogica.filtrar(lista, "carrasco").map { it.id })
        assertEquals(listOf("2"), AdminLogica.filtrar(lista, "ana carrasco").map { it.id })   // todas las palabras
        assertEquals(3, AdminLogica.filtrar(lista, "   ").size)
        assertTrue(AdminLogica.filtrar(lista, "zzz").isEmpty())
    }
    @Test fun funcionesObjetoYLista() {
        assertEquals(mapOf("mapa" to false, "tareas" to true), AdminLogica.funciones(j("""{"mapa":false,"tareas":"true","raro":5}""")))
        assertEquals(mapOf("campo.foto" to false), AdminLogica.funciones(j("""[{"clave":"campo.foto","activa":false},{"clave":"x"}]""")))
        assertTrue(AdminLogica.funciones(JsonNull).isEmpty())
    }
    @Test fun catalogoIncluyeConocidasYCamposExtra() {
        val c = AdminLogica.catalogo(mapOf("campo.cumple" to false, "nueva_cosa" to true, "mapa" to false))
        assertTrue(c.map { it.clave }.containsAll(listOf("tareas", "sitios", "mapa", "grupos", "despertador", "asistente", "ubicacion_compartida", "avisos_cercania", "campo.telefono", "campo.foto")))
        assertEquals(1, c.count { it.clave == "mapa" })
        assertTrue(c.first { it.clave == "campo.cumple" }.esCampo); assertFalse(c.first { it.clave == "nueva_cosa" }.esCampo)
    }
    @Test fun esSuperadminSoloConTrue() {
        assertTrue(AdminLogica.esSuperadmin(JsonPrimitive(true))); assertTrue(AdminLogica.esSuperadmin(j("\"true\"")))
        assertFalse(AdminLogica.esSuperadmin(JsonPrimitive(false))); assertFalse(AdminLogica.esSuperadmin(JsonNull)); assertFalse(AdminLogica.esSuperadmin(j("[]")))
    }
    @Test fun secretoVacioNoVale() {
        assertEquals("K7QF-29XM", AdminLogica.textoSecreto(JsonPrimitive(" K7QF-29XM ")))
        assertNull(AdminLogica.textoSecreto(JsonPrimitive(""))); assertNull(AdminLogica.textoSecreto(JsonNull))
    }
    @Test fun debeCambiarPasswordDeLaMetadata() {
        assertTrue(AdminLogica.debeCambiarPassword(j("""{"id":"x","user_metadata":{"debe_cambiar_password":true}}""").jsonObject))
        assertTrue(AdminLogica.debeCambiarPassword(j("""{"user_metadata":{"debe_cambiar_password":"true"}}""").jsonObject))
        assertFalse(AdminLogica.debeCambiarPassword(j("""{"user_metadata":{"debe_cambiar_password":false}}""").jsonObject))
        assertFalse(AdminLogica.debeCambiarPassword(j("""{"user_metadata":{}}""").jsonObject))
        assertFalse(AdminLogica.debeCambiarPassword(null))
        assertEquals(true, AdminLogica.marcaDebeCambiarPassword(j("""{"user_metadata":{"debe_cambiar_password":"true"}}""").jsonObject))
        assertEquals(false, AdminLogica.marcaDebeCambiarPassword(j("""{"user_metadata":{"debe_cambiar_password":false}}""").jsonObject))
        assertNull(AdminLogica.marcaDebeCambiarPassword(j("""{"user_metadata":{}}""").jsonObject))
        assertNull(AdminLogica.marcaDebeCambiarPassword(null))
    }
    @Test fun resumenDeAcceso() {
        val ahora = Instant.parse("2026-12-06T10:00:00Z")
        fun r(d: Long?) = AdminLogica.resumenAcceso(lista[0].copy(ultimoAcceso = d?.let { ahora.minusSeconds(it * 86400) }), ahora)
        assertEquals("Nunca ha entrado", r(null)); assertEquals("Entró hoy", r(0)); assertEquals("Entró ayer", r(1)); assertEquals("Entró hace 5 días", r(5))
        assertTrue(r(90).startsWith("Entró el 2026-"))
    }
    @Test fun textosParaCompartirNoSeTruncan() {
        assertTrue(AdminLogica.textoCompartirCodigo("AB12-CD34").contains("AB12-CD34"))
        assertTrue(AdminLogica.textoCompartirPassword("ana", "Tmp-9x").let { it.contains("Tmp-9x") && it.contains("ana") })
    }
    @Test fun elCodigoSeReutilizaYLaRotacionPuedeTardarUnaHora() {
        val textos = listOf(
            AdminLogica.textoCompartirCodigo("AB12-CD34"), AdminLogica.CODIGO_SE_REUTILIZA, AdminLogica.AVISO_CODIGO_NUEVO,
            AdminLogica.ROTACION_PUEDE_TARDAR, AdminLogica.ROTACION_TARDA, AdminLogica.AVISO_PASSWORD, AdminLogica.CONFIRMAR_RESET,
        )
        textos.forEach {
            assertFalse(it.lowercase(), it.lowercase().contains("una sola vez"))
            assertFalse(it.lowercase(), it.lowercase().contains("unos minutos"))
            assertFalse(it.lowercase(), it.lowercase().contains("antes de salir"))
        }
        assertTrue(AdminLogica.CODIGO_SE_REUTILIZA.contains("varias cuentas"))
        assertTrue(AdminLogica.ROTACION_TARDA.contains("una hora"))
        assertTrue(AdminLogica.textoCompartirCodigo("ZZ").contains(AdminLogica.CODIGO_SE_REUTILIZA))
    }
}

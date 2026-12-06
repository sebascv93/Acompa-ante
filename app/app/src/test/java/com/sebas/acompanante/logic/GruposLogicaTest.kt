package com.sebas.acompanante.logic

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZonedDateTime

class GruposLogicaTest {
    private val json = """[{"id":"g1","nombre":"Familia","tipo":"familia","radio_cerca_m":300,"mi_rol":"admin","comparto_ubicacion":true,
        "invisible_hasta":null,"solo_con_tareas":true,"clave_caduca":"2026-12-08T10:00:00+01:00","clave_usos_restantes":7,
        "miembros":[{"id":"yo","usuario":"sebas","nombre":"Sebas","rol":"admin"},{"id":"a","usuario":"ana","nombre":"Ana","rol":"miembro"}]}]"""

    @Test fun parseaMisGrupos() {
        val g = GruposLogica.gruposDe(Json.parseToJsonElement(json)).single()
        assertTrue(g.soyAdmin); assertTrue(g.comparto); assertEquals(2, g.miembros.size); assertEquals(7, g.claveUsos)
        assertEquals(Instant.parse("2026-12-08T09:00:00Z"), g.claveCaduca)
        assertFalse(GruposLogica.puedeSalir(g, "yo"))           // único admin con más gente
        assertTrue(GruposLogica.puedeSalir(g.copy(miembros = g.miembros.take(1)), "yo"))
    }

    @Test fun tareasDeGrupoSinSitioAjeno() {
        val t = GruposLogica.tareasDe(Json.parseToJsonElement("""[
          {"id":"1","texto":"Comprar pan","estado":"pendiente","origen":"app","relacion":"mia","sitio_id":"s1","asignado_nombre":"Ana","compartida":false},
          {"id":"2","texto":"Sacar al perro","estado":"hecha","origen":"app","relacion":"grupo","duenyo_nombre":"Luis","sitio_id":null,"grupo_nombre":"Familia","compartida":true,"completada_por_nombre":"Ana"},
          {"id":"3","texto":"Traer las llaves","estado":"pendiente","origen":"chat","relacion":"para_mi","duenyo_nombre":"Luis"}]"""), "yo")
        assertEquals("Para Ana", GruposLogica.detalle(t[0]))
        assertNull(t[1].sitioId)
        assertEquals("De Luis · Familia · hecha por Ana", GruposLogica.detalle(t[1]))
        assertEquals("De Luis", GruposLogica.detalle(t[2]))
    }

    @Test fun invitaciones() {
        val i = GruposLogica.invitacionesDe(Json.parseToJsonElement("""[{"id":"i1","grupo_id":"g","grupo_nombre":"Amigos","grupo_tipo":"amigos","de":"x","de_nombre":"Luis","creado":"2026-12-06T10:00:00+01:00"}]""")).single()
        assertEquals("Luis", i.deNombre); assertEquals("Amigos", i.grupoNombre)
    }

    @Test fun clavesYTextoHasta() {
        assertEquals("ABCD-EF12", GruposLogica.normalizarClave(" abcd-ef 12 "))
        assertTrue(GruposLogica.claveValida("abcd-ef12")); assertFalse(GruposLogica.claveValida("ab")); assertFalse(GruposLogica.claveValida("abc;drop"))
        // textoHasta se sigue usando para la caducidad de las claves de invitación.
        val ahora = ZonedDateTime.of(2026, 12, 6, 23, 30, 0, 0, GruposLogica.ZONA)
        val manana8 = ahora.toLocalDate().plusDays(1).atTime(8, 0).atZone(GruposLogica.ZONA).toInstant()
        assertEquals("mañana a las 08:00", GruposLogica.textoHasta(manana8, ahora))
    }

    @Test fun cuandoMandarPosicion() {
        val g = GruposLogica.gruposDe(Json.parseToJsonElement(json)).single()
        assertTrue(GruposLogica.debeMandarPosicion(listOf(g), false, false))
        assertFalse(GruposLogica.debeMandarPosicion(listOf(g), true, false))   // pausa de privacidad
        assertFalse(GruposLogica.debeMandarPosicion(listOf(g), false, true))   // modo silencio
        assertFalse(GruposLogica.debeMandarPosicion(listOf(g.copy(comparto = false)), false, false))   // por defecto no se comparte
    }
}

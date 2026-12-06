package com.sebas.acompanante.logic

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ChatLogicaTest {
    private val filas = """[
      {"id":"00000001-1111-4111-8111-000000000001","tipo":"mensaje","texto":"Apunta: comprar pan","estado":"atendido","origen":"app","propuestas":[],"en_respuesta_a":null,"fuera_de_tema":false,"creado":"2026-12-06T10:16:00+01:00"},
      {"id":"00000005-1111-4111-8111-000000000005","tipo":"respuesta","texto":"Apuntado: comprar pan.","estado":"atendido","origen":"bot",
       "propuestas":[{"id":"p1","texto":"Comprar pan","estado":"pendiente","sitio_id":"5a5a5a5a-0000-4000-8000-00000000005a","sitio_nombre":"Súper","confirmada":true},
                     {"id":"p2","texto":"  ","estado":"pendiente"},
                     {"id":"p3","texto":"Comprar café","estado":"aceptada","sitio_id":null,"confirmada":false}],
       "en_respuesta_a":"00000001-1111-4111-8111-000000000001","fuera_de_tema":false,"creado":"2026-12-06T10:16:06+01:00"}]"""

    @Test fun parseaFilasDelContrato() {
        val m = ChatLogica.mensajesDe(Json.parseToJsonElement(filas))
        assertEquals(2, m.size)
        val r = ChatLogica.respuestaA("00000001-1111-4111-8111-000000000001", m)!!
        assertEquals("bot", r.origen)
        assertEquals(listOf("p1", "p3"), r.propuestas.map { it.id })   // la propuesta vacía se ignora
        assertTrue(r.propuestas[0].confirmada); assertEquals("Súper", r.propuestas[0].sitioNombre)
        assertNull(r.propuestas[1].sitioId); assertEquals("aceptada", r.propuestas[1].estado)
    }

    @Test fun envio() {
        val e = ChatLogica.envioDe(Json.parseToJsonElement("""{"id":"x","estado":"rechazado","duplicado":false,"respuesta":"Solo tareas"}"""))
        assertEquals("rechazado", e.estado); assertEquals("Solo tareas", e.respuesta); assertFalse(e.duplicado)
        val d = ChatLogica.envioDe(Json.parseToJsonElement("""{"id":"x","estado":"procesando","duplicado":true,"respuesta":null}"""))
        assertTrue(d.duplicado); assertNull(d.respuesta); assertTrue(ChatLogica.esperando(d.estado))
    }

    @Test fun idClienteCumpleElPatron() {
        val id = ChatLogica.idCliente()
        assertTrue(Regex("^[A-Za-z0-9_-]{1,64}$").matches(id))
    }

    @Test fun normalizar() {
        assertNull(ChatLogica.normalizar("   "))
        assertEquals(2000, ChatLogica.normalizar("a".repeat(2500))!!.length)
    }

    @Test fun errores() {
        assertTrue(ChatLogica.mensajeError(-1, "x").startsWith("Sin conexión"))
        assertEquals(ChatLogica.NO_DISPONIBLE, ChatLogica.mensajeError(404, "Could not find the function", "PGRST202"))
        assertTrue(ChatLogica.mensajeError(400, "demasiados mensajes", "P0001").contains("muchos mensajes"))
        assertTrue(ChatLogica.mensajeError(401, "JWT expired").contains("sesión"))
    }

    @Test fun columnasExplicitas() { assertFalse(ChatLogica.COLUMNAS.contains("*")); assertFalse(ChatLogica.COLUMNAS.contains("intentos")) }

    @Test fun zona() {
        assertEquals(100, Zona.ajustar(10f)); assertEquals(5000, Zona.ajustar(9000f)); assertEquals(1050, Zona.ajustar(1040f))
        assertEquals("350 m", Zona.texto(350)); assertEquals("1,0 km", Zona.texto(1000)); assertEquals("2,5 km", Zona.texto(2500))
        assertFalse(Zona.valido(null)); assertFalse(Zona.valido(GeoPunto(0.0, 0.0))); assertTrue(Zona.valido(Zona.MADRID))
    }
}

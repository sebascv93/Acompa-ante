package com.sebas.acompanante.net

import com.sebas.acompanante.logic.*
import com.sebas.acompanante.ui.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AsistenteTest {
    private class Registro : AlmacenTareas {
        val tareas = mutableMapOf<String, String>()
        override suspend fun anadida(id: String, texto: String, sitioId: String?, origen: String) { tareas[id] = texto }
        override suspend fun quitada(id: String) { tareas.remove(id) }
    }

    /** Envuelve un backend y apunta el orden de llamadas. */
    private class Espia(val b: AsistenteBackend, val log: MutableList<String>) : AsistenteBackend by b {
        override fun resolverPropuesta(idMensaje: String, idPropuesta: String, aceptada: Boolean) { log += "resolver:$idPropuesta:$aceptada"; b.resolverPropuesta(idMensaje, idPropuesta, aceptada) }
    }
    private class TareasEspia(val log: MutableList<String>, var fallar: Boolean = false) : TareasBackend {
        var n = 0
        override fun crear(texto: String, sitioId: String?, origen: String, asignado: String?, grupo: String?, compartida: Boolean): String {
            if (fallar) throw Supabase.SbError(-1, "Sin conexión con el servidor")
            log += "crear:$texto:$origen"; n++; return "t$n"
        }
        override fun completar(id: String) {}
        override fun reabrir(id: String) {}
        override fun asignarSitio(id: String, sitioId: String?) {}
        override fun borrar(id: String) { log += "borrar:$id" }
    }

    @Test fun fueraDeTemaNoDespiertaAlBot() = runTest {
        val f = AsistenteFalso()
        val ctl = AsistenteControlador(f, TareasEspia(mutableListOf()), Registro(), backgroundScope, UnconfinedTestDispatcher(testScheduler))
        assertTrue(ctl.enviar("cuéntame un chiste de fútbol"))
        assertTrue(ctl.estado.fueraDeTema); assertEquals(ChatLogica.RECHAZO, ctl.estado.respuesta); assertTrue(ctl.estado.propuestas.isEmpty())
        assertFalse(f.fueraDeTema("recuérdame comprar el pan para la receta"))   // lleva palabras del ámbito
    }

    @Test fun confirmadaSeAnadeSolaYSePuedeDeshacer() = runTest {
        val log = mutableListOf<String>(); val reg = Registro()
        val ctl = AsistenteControlador(Espia(AsistenteFalso(), log), TareasEspia(log), reg, this, UnconfinedTestDispatcher(testScheduler), sondeoMs = 10)
        ctl.enviar("Apunta: comprar pan"); advanceUntilIdle()
        val p = ctl.estado.propuestas.single()
        assertEquals(Fase.ANADIDA, p.fase); assertEquals("Comprar pan", reg.tareas.values.single())
        assertEquals(listOf("resolver:p1:true", "crear:Comprar pan:chat"), log)   // primero resolver, después crear
        ctl.deshacer(p)
        assertEquals(Fase.DESCARTADA, ctl.estado.propuestas.single().fase); assertTrue(reg.tareas.isEmpty())
        assertEquals("resolver:p1:false", log.last())
    }

    @Test fun propuestasAConfirmarYErrorConReintento() = runTest {
        val log = mutableListOf<String>(); val t = TareasEspia(log, fallar = true); val reg = Registro()
        val ctl = AsistenteControlador(Espia(AsistenteFalso(), log), t, reg, this, UnconfinedTestDispatcher(testScheduler), sondeoMs = 10)
        ctl.enviar("Tengo que llevar el coche al taller y pagar la luz"); advanceUntilIdle()
        assertEquals(2, ctl.estado.propuestas.size)
        assertTrue(ctl.estado.propuestas.all { it.fase == Fase.PENDIENTE })
        val p1 = ctl.estado.propuestas[0]
        ctl.aceptar(p1)
        assertEquals(Fase.ERROR, ctl.estado.propuestas[0].fase); assertTrue(reg.tareas.isEmpty())
        t.fallar = false
        ctl.aceptar(p1); ctl.aceptar(p1)   // reintento y doble toque: una sola tarea
        assertEquals(Fase.ANADIDA, ctl.estado.propuestas[0].fase); assertEquals(1, reg.tareas.size)
        ctl.descartar(ctl.estado.propuestas[1])
        assertEquals(Fase.DESCARTADA, ctl.estado.propuestas[1].fase)
    }

    @Test fun duplicadoYFreno() {
        val f = AsistenteFalso()
        val a = f.enviar("apunta: pan", "app-1"); val b = f.enviar("apunta: pan", "app-1")
        assertEquals(a.id, b.id); assertTrue(b.duplicado)
        repeat(AsistenteFalso.LIMITE_10_MIN - 1) { f.enviar("tarea $it", "app-x$it") }   // 10 en total: aún vale
        try { f.enviar("una más", "app-y"); fail() } catch (e: Supabase.SbError) { assertTrue(e.message!!.contains("demasiados")) }
    }

    @Test fun sinServidorDiceNoDisponible() = runTest {
        val ctl = AsistenteControlador(AsistenteNoDisponible, TareasEspia(mutableListOf()), Registro(), backgroundScope, UnconfinedTestDispatcher(testScheduler))
        assertFalse(ctl.estado.disponible); assertEquals(ChatLogica.NO_DISPONIBLE, ctl.estado.aviso)
        assertFalse(ctl.enviar("apunta: pan"))
    }

    @Test fun sinRedYTardanza() = runTest {
        val sinRed = object : AsistenteBackend by AsistenteFalso() { override fun enviar(texto: String, idCliente: String): Envio = throw Supabase.SbError(-1, "Sin conexión con el servidor") }
        val c1 = AsistenteControlador(sinRed, TareasEspia(mutableListOf()), Registro(), backgroundScope, UnconfinedTestDispatcher(testScheduler))
        assertFalse(c1.enviar("apunta: pan")); assertTrue(c1.estado.aviso!!.startsWith("Sin conexión")); assertFalse(c1.estado.esperando)
        val mudo = object : AsistenteBackend by AsistenteFalso() { override fun respuestasA(idMensaje: String) = emptyList<MensajeChat>() }
        val c2 = AsistenteControlador(mudo, TareasEspia(mutableListOf()), Registro(), this, UnconfinedTestDispatcher(testScheduler), sondeoMs = 10, esperaMaxMs = 0)
        c2.enviar("apunta: pan"); advanceUntilIdle()
        assertEquals(ChatLogica.TARDA, c2.estado.aviso); assertFalse(c2.estado.esperando)
    }
}

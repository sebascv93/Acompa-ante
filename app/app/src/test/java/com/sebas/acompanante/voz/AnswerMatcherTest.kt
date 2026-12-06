package com.sebas.acompanante.voz

import org.junit.Assert.*
import org.junit.Test

class AnswerMatcherTest {
    private val m = AnswerMatcher()
    private val dos = listOf(
        VoiceOption("1", "Casa de papá", aliases = listOf("mi padre")),
        VoiceOption("2", "Cliente Pérez García"),
    )
    private val tres = listOf(
        VoiceOption("1", "Casa de papá"),
        VoiceOption("2", "Casa de mamá"),
        VoiceOption("3", "Oficina de Ximena"),
    )
    private val parecidos = listOf(VoiceOption("1", "Pepe"), VoiceOption("2", "Pepa"))

    private fun idx(a: Answer): Int = (a as Answer.Choice).index

    @Test fun nombreExacto() = assertEquals(0, idx(m.matchChoice("casa de papá", dos)))
    @Test fun conArticuloYVerbo() = assertEquals(0, idx(m.matchChoice("Voy a casa de papá", dos)))
    @Test fun soloNombre() = assertEquals(0, idx(m.matchChoice("papá", tres)))
    @Test fun sinAcentoYMayusculas() = assertEquals(1, idx(m.matchChoice("MAMA", tres)))
    @Test fun apellidoParcial() = assertEquals(1, idx(m.matchChoice("al cliente Perez", dos)))
    @Test fun soloApellido() = assertEquals(1, idx(m.matchChoice("Pérez", dos)))
    @Test fun alias() = assertEquals(0, idx(m.matchChoice("a mi padre", dos)))
    @Test fun errorAsrFonetico() = assertEquals(2, idx(m.matchChoice("oficina de Jimena", tres)))
    @Test fun errorAsrBV() = assertEquals(0, idx(m.matchChoice("Bicente", listOf(VoiceOption("1","Vicente"), VoiceOption("2","Carlos")))))
    @Test fun pepeVsPepa() {
        assertEquals(0, idx(m.matchChoice("Pepe", parecidos)))
        assertEquals(1, idx(m.matchChoice("Pepa", parecidos)))
    }
    @Test fun palabraComunSolaEsAmbigua() {
        val a = m.matchChoice("a casa", tres)
        assertTrue(a is Answer.Ambiguous)
        assertEquals(listOf(0, 1, 2).take(2), (a as Answer.Ambiguous).indices.take(2))
    }
    @Test fun ordinales() {
        assertEquals(0, idx(m.matchChoice("el primero", dos)))
        assertEquals(1, idx(m.matchChoice("la segunda", dos)))
        assertEquals(2, idx(m.matchChoice("el tercero", tres)))
        assertEquals(2, idx(m.matchChoice("el último", tres)))
        assertEquals(1, idx(m.matchChoice("dos", dos)))
        assertEquals(0, idx(m.matchChoice("la uno", dos)))
    }
    @Test fun ordinalFueraDeRango() = assertEquals(Answer.Unknown, m.matchChoice("el tercero", dos))
    @Test fun ninguno() {
        assertEquals(Answer.None, m.matchChoice("ninguno", dos))
        assertEquals(Answer.None, m.matchChoice("ninguno de los dos", dos))
        assertEquals(Answer.None, m.matchChoice("otro sitio", dos))
        assertEquals(Answer.None, m.matchChoice("ni uno ni otro", dos))
        assertEquals(Answer.None, m.matchChoice("otro", dos))
    }
    @Test fun elOtroEsDesconocido() = assertEquals(Answer.Unknown, m.matchChoice("el otro", dos))
    @Test fun ambos() = assertEquals(Answer.All, m.matchChoice("los dos", dos))
    @Test fun repetirYCancelar() {
        assertEquals(Answer.Repeat, m.matchChoice("repite por favor", dos))
        assertEquals(Answer.Repeat, m.matchChoice("¿cómo?", dos))
        assertEquals(Answer.Cancel, m.matchChoice("cancela", dos))
        assertEquals(Answer.Cancel, m.matchChoice("déjalo", dos))
    }
    @Test fun ruidoEsDesconocido() {
        assertEquals(Answer.Unknown, m.matchChoice("", dos))
        assertEquals(Answer.Unknown, m.matchChoice("qué tiempo hace mañana", dos))
    }
    @Test fun usaVariasHipotesis() {
        val a = m.matchChoice(listOf("casa de pava", "casa de papá"), dos)
        assertEquals(0, idx(a))
    }
    @Test fun confirmar() {
        assertEquals(Confirm.YES, m.matchConfirm("sí"))
        assertEquals(Confirm.YES, m.matchConfirm("Claro que sí"))
        assertEquals(Confirm.YES, m.matchConfirm("eso es"))
        assertEquals(Confirm.NO, m.matchConfirm("no"))
        assertEquals(Confirm.NO, m.matchConfirm("negativo"))
        assertEquals(Confirm.UNKNOWN, m.matchConfirm("sí no sé"))
        assertEquals(Confirm.UNKNOWN, m.matchConfirm("hmm"))
    }
    @Test fun normalizar() {
        assertEquals("cancion de ninos", Texto.normalizar("  Canción, de NIÑOS! "))
    }
    @Test fun distancias() {
        assertEquals(3, Texto.levenshtein("kitten", "sitting"))
        assertEquals(1.0, Texto.jaroWinkler("abc", "abc"), 1e-9)
        assertTrue(Texto.jaroWinkler("martha", "marhta") > 0.96)
        assertEquals(0.0, Texto.jaroWinkler("abc", "xyz"), 1e-9)
    }
    @Test fun textoHablado() {
        assertEquals("a 1 kilómetros de casa", TextoHablado.preparar("a 1 km de casa"))
        assertEquals("cuesta 5 euros", TextoHablado.preparar("cuesta 5€"))
    }
}

package com.sebas.acompanante.logic

import org.junit.Assert.*
import org.junit.Test

class TerminosTest {
    @Test fun versionYTextoCubrenLasCategorias() {
        assertTrue(Terminos.VERSION.isNotBlank())
        val t = Terminos.TEXTO.lowercase()
        listOf("ubicación", "tareas", "alarmas", "alertas", "sitios", "grupos").forEach {
            assertTrue("falta «$it» en los términos", t.contains(it))
        }
        assertTrue("debe negar el modo invisible", t.contains("no existe un «modo ausente»") || t.contains("no hay modo invisible"))
        assertTrue(Terminos.RESUMEN.contains("acepto"))
    }
}

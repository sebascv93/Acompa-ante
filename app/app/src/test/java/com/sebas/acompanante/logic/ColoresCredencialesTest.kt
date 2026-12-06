package com.sebas.acompanante.logic

import org.junit.Assert.*
import org.junit.Test

class ColoresCredencialesTest {
    @Test fun acentoLibreSiempreAccesible() {
        for (oscuro in listOf(false, true)) for (h in 0 until 360 step 5) {
            val (c, on) = Colores.acentoLibre(h.toFloat(), oscuro)
            assertTrue("tono $h oscuro=$oscuro: ${Colores.contraste(c, on)}", Colores.contraste(c, on) >= Colores.MIN_CONTRASTE)
        }
    }
    @Test fun hslBasicos() {
        assertEquals(0xFFFF0000.toInt(), Colores.hsl(0f, 1f, 0.5f))
        assertEquals(0xFF00FF00.toInt(), Colores.hsl(120f, 1f, 0.5f))
        assertEquals(0xFF0000FF.toInt(), Colores.hsl(240f, 1f, 0.5f))
        assertEquals(21.0, Colores.contraste(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
    }
    @Test fun usuarios() {
        assertNull(Credenciales.errorUsuario("Sebas.cv"))
        assertNotNull(Credenciales.errorUsuario("ab"))
        assertNotNull(Credenciales.errorUsuario("josé"))
        assertNotNull(Credenciales.errorUsuario("_hola"))
        assertNotNull(Credenciales.errorUsuario(""))
    }
    @Test fun passwords() {
        assertNull(Credenciales.errorPasswordNueva("12345678", "12345678"))
        assertNotNull(Credenciales.errorPasswordNueva("1234567", "1234567"))
        assertNotNull(Credenciales.errorPasswordNueva("12345678", "12345679"))
        assertNotNull(Credenciales.errorCodigoFamilia("ab"))
        assertNull(Credenciales.errorNombre("Sebas"))
    }
}

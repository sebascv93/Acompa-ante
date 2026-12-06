package com.sebas.acompanante.logic

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MaestroTest {
    private fun j(s: String) = Json.parseToJsonElement(s)

    @Test fun parseaResumen() {
        val r = MaestroLogica.resumen(j("""
          {"usuarios":[
            {"id":"u1","usuario":"ana","nombre":"Ana","activo":true,"en_linea":true,"ultima_conexion":"2026-12-06T09:00:00Z",
             "ubicacion":{"lat":40.42,"lon":-3.70,"precision":12.0,"fecha":"2026-12-06T09:10:00Z"},
             "tareas_pendientes":3,"alarmas_activas":2,"alertas_24h":1},
            {"id":"u2","usuario":"luis","nombre":"Luis","activo":false}
          ]}"""))
        assertEquals(2, r.size)
        assertEquals("Ana", r[0].nombre); assertTrue(r[0].enLinea); assertEquals(3, r[0].tareasPendientes)
        assertEquals(40.42, r[0].ultima!!.lat, 1e-6)
        assertFalse(r[1].activo); assertNull(r[1].ultima); assertEquals(0, r[1].alarmasActivas)
    }

    @Test fun parseaResumenComoArray() {
        val r = MaestroLogica.resumen(j("""[{"usuario_id":"u9","nombre":"Pepe"}]"""))
        assertEquals("u9", r.single().id); assertTrue(r.single().activo)
    }

    @Test fun parseaFicha() {
        val f = MaestroLogica.ficha(j("""
          {"id":"u1","usuario":"ana","nombre":"Ana",
           "tareas":[{"id":"t1","texto":"Comprar pan","estado":"pendiente","origen":"app","relacion":"mia","asignado_nombre":"Ana","compartida":false}],
           "sitios":[{"nombre":"Casa","tipo":"casa","radio_m":300},{"nombre":"Colegio","tipo":"otro","radio_m":150}],
           "grupos":[{"id":"g1","nombre":"Familia","tipo":"familia","mi_rol":"admin","comparto_ubicacion":true,"miembros":[{"id":"u1","usuario":"ana","nombre":"Ana","rol":"admin"}]}],
           "alarmas":[{"hora":7,"minuto":0,"etiqueta":"Trabajo","dias":[1,2,3,4,5],"activa":true}],
           "alertas":[{"tipo":"geovalla","fecha":"2026-12-06T08:00:00Z"},{"tipo":"bateria","fecha":"2026-12-06T07:00:00Z"}],
           "ubicaciones":[{"lat":40.42,"lon":-3.70,"fecha":"2026-12-06T09:00:00Z"},{"lat":40.43,"lon":-3.71,"fecha":"2026-12-06T08:00:00Z"}]}""")!!)
        assertEquals("Ana", f.nombre)
        assertEquals(1, f.tareas.size); assertEquals("Comprar pan", f.tareas[0].texto)
        assertEquals(listOf("Casa","Colegio"), f.sitios.map { it.nombre }); assertEquals(300, f.sitios[0].radioM)
        assertEquals("Familia", f.grupos.single().nombre); assertTrue(f.grupos.single().soyAdmin)
        assertEquals(setOf(1,2,3,4,5), f.alarmas.single().dias)
        assertEquals("geovalla", f.alertas.first().tipo)
        assertEquals(2, f.ubicaciones.size)
        assertEquals("2026-12-06T09:00:00Z", f.ultimaUbicacion!!.fecha)
    }

    @Test fun consentimientoYSupervision() {
        val con = MaestroLogica.consentimiento(j("""{"version":"1","fecha":"2026-12-06T10:00:00Z","vigente":true}"""))!!
        assertEquals("1", con.version); assertTrue(con.vigente)
        assertNull(MaestroLogica.consentimiento(j("""{}""")))
        val sup = MaestroLogica.supervision(j("""{"categorias":["ubicación","tareas"],"ultima_consulta":"2026-12-06T11:00:00Z"}"""))
        assertEquals(listOf("ubicación","tareas"), sup.categorias); assertNotNull(sup.ultimaConsulta)
        assertTrue(MaestroLogica.supervision(j("""null""")).categorias.isEmpty())
    }

    @Test fun alarmasAJsonMax100YCampos() {
        val muchas = (1..150).map { AlarmaEspejo(6, it % 60, "a$it", setOf(1), true) }
        val arr = MaestroLogica.alarmasAJson(muchas)
        assertEquals(100, arr.size)
        val uno = MaestroLogica.alarmas(arr)
        assertEquals(6, uno.first().hora); assertEquals(setOf(1), uno.first().dias)
    }

    @Test fun textoTipoAmable() {
        assertEquals("Batería baja", MaestroLogica.textoTipo("bateria"))
        assertEquals("SOS", MaestroLogica.textoTipo("panico"))
        assertEquals("Despertador", MaestroLogica.textoTipo("alerta.despertador"))
    }
}

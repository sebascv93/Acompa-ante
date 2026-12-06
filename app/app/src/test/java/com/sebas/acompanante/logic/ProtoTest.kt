package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.ZonedDateTime

/** Alineación con acompanante.v1 / 1.1.0 (aportes/acompanante). Los cuerpos generados se vuelcan a build/eventos_app para validarlos con jsonschema (relay/validar_app.py). */
class ProtoTest {
    private val aportes = listOf("../../aportes/acompanante", "../../../aportes/acompanante", "/workspace/acompanante/aportes/acompanante").map(::File).firstOrNull { it.isDirectory }
    private val sobreKeys = setOf("protocolo", "version", "tipo", "id_mensaje", "id_correlacion", "id_idempotencia", "marca_tiempo", "zona_horaria", "id_dispositivo", "id_usuario", "version_app", "version_snapshot", "cuerpo")

    private fun ejemplo(n: String): JsonObject? = aportes?.resolve("ejemplos/$n")?.takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }

    @Test fun firmaCoincideConElVectorDelProtocolo() {
        val body = """{"a":1}""".toByteArray()
        // Vector calculado con la cadena canónica de PROTOCOLO §3 (python hmac/hashlib)
        assertEquals("113e469d8735e3cb43cff57594f017fb9c72a746405fa2b016572c6c2d630ccc",
            Sig.firmar("tok_test_0123456789", "POST", "/acompanante/v1/eventos", "1780000000", "00112233445566778899aabbccddeeff", body))
        assertEquals("acompanante.v1\nPOST\n/acompanante/v1/eventos\n1780000000\nn\n" + Sig.sha256Hex(body), Sig.cadena("POST", "/acompanante/v1/eventos", "1780000000", "n", body))
    }

    @Test fun getSinCuerpoFirmaSha256Vacio() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sig.sha256Hex(ByteArray(0)))
    }

    @Test fun sobreTieneExactamenteLosCamposDelEsquema() {
        val s = Proto.sobre("dev_x1", 4, Eventos.cocheInicio())
        assertTrue(sobreKeys.containsAll(s.keys))
        assertEquals("1.1.1", s["version"]!!.jsonPrimitive.content); assertEquals("acompanante.v1", s["protocolo"]!!.jsonPrimitive.content)
        assertEquals("evento", s["tipo"]!!.jsonPrimitive.content); assertEquals(4, s["version_snapshot"]!!.jsonPrimitive.int)
        assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}$").matches(s["marca_tiempo"]!!.jsonPrimitive.content))
        assertTrue(s["id_idempotencia"]!!.jsonPrimitive.content.length >= 8)
        assertNull(Proto.claveProhibida(s))
    }

    @Test fun listasBlancasIgualQueElEsquema() {
        val d = aportes?.resolve("schemas/defs.schema.json") ?: return
        val defs = Json.parseToJsonElement(d.readText()).jsonObject["\$defs"]!!.jsonObject
        fun enum(k: String) = defs[k]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(enum("tipo_evento"), Proto.EVENTOS_OK)
        assertEquals(enum("tipo_accion"), Proto.ACCIONES_OK)
        assertEquals(enum("how_voice"), Proto.HOW_OK)
        assertEquals(enum("dia_semana"), Proto.DIAS)
    }

    @Test fun noExisteNingunEventoDeTareasNiUbicacion() {
        assertFalse("nueva_tarea_por_voz" in Proto.EVENTOS_OK); assertFalse("location" in Proto.EVENTOS_OK)
        assertThrows(IllegalArgumentException::class.java) { Proto.cuerpo("nueva_tarea_por_voz") }
    }

    @Test fun voiceAnswerLlevaIdPreguntaSinTranscrito() {
        val v = Proto.voiceAnswer("preg-1", "sit_casa", "alias")
        assertEquals(setOf("tipo_evento", "type", "id_pregunta", "chosen_id", "how"), v.keys)
        assertEquals("voice_answer", v["type"]!!.jsonPrimitive.content)
        val n = Proto.voiceAnswer("preg-1", null, "unrecognized"); assertTrue(n["chosen_id"] is JsonNull)
        assertThrows(IllegalArgumentException::class.java) { Proto.voiceAnswer("p", "x", "NAME") }
        assertEquals("button", Proto.howDe("BOTON")); assertEquals("unrecognized", Proto.howDe("FAILED")); assertEquals("alias", Proto.howDe("ORDINAL"))
    }

    @Test fun propuestaAceptadaSoloIdsYDia() {
        val p = Proto.propuestaAceptada("sit_super", "MA", "lis_compra")
        assertEquals(setOf("tipo_evento", "sitio_id", "dia_semana", "propuesta_id"), p.keys)
        assertEquals(setOf("tipo_evento", "sitio_id", "dia_semana"), Proto.propuestaAceptada("sit_x", "DO").keys)
        assertThrows(IllegalArgumentException::class.java) { Proto.propuestaAceptada("sit_x", "lunes") }
        assertEquals("MA", Rutinas.DIAS_PROTO[java.time.DayOfWeek.TUESDAY])
    }

    @Test fun ackTieneCursorEIds() {
        val a = Proto.ack("cur_000118", listOf("a-1")); assertEquals("cur_000118", a["cursor"]!!.jsonPrimitive.content)
        assertEquals(1, a["ids_acciones"]!!.jsonArray.size)
    }

    @Test fun parseaElEjemploDeGetAcciones() {
        val ej = aportes?.resolve("ejemplos/http_get_acciones.json") ?: return
        val r = Proto.parseRespuesta(ej.readText())
        assertEquals("cur_000118", r.cursor); assertEquals(1, r.acciones.size)
        val a = r.acciones[0]; assertEquals("preguntar_por_voz", a.tipo); assertEquals("aaaaaaaa-1111-4222-8333-000000000001", a.id)
        assertEquals(3, a.arr("opciones")!!.size); assertEquals("aaaaaaaa-1111-4222-8333-000000000001", a.s("id_pregunta"))
    }

    @Test fun ignoraTiposFueraDeLaListaBlanca() {
        val txt = """{"items":[{"cuerpo":{"acciones":[{"tipo_accion":"nueva_tarea","id_accion":"x"},{"tipo_accion":"nada","id_accion":"y"}]}}],"cursor":"cur_1","mas":false}"""
        assertEquals(listOf("nada"), Proto.parseRespuesta(txt).acciones.map { it.tipo })
    }

    @Test fun snapshotDelEjemploTraeTipoYListasFijas() {
        val ej = ejemplo("acciones_sync_snapshot.json") ?: return
        val a = ej["cuerpo"]!!.jsonObject["acciones"]!!.jsonArray[0].jsonObject
        val acc = Proto.Accion("sync_snapshot", a["id_accion"]!!.jsonPrimitive.content, a)
        val p = com.sebas.acompanante.data.Snapshot.parse(acc)
        assertEquals(a["version"]!!.jsonPrimitive.int, p.version)
        assertTrue(p.places.isNotEmpty()); assertEquals("familia", p.places[0].tipo)
        assertEquals(TipoSitio.OTRO, TipoSitio.de("familia")); assertEquals(TipoSitio.SUPER, TipoSitio.de("super")); assertEquals(TipoSitio.CASA, TipoSitio.de("casa"))
    }

    @Test fun listasFijasPorSitio() {
        val j = Json.parseToJsonElement("""[{"id":"sit_super","listas_fijas":[{"id":"lis_c","nombre":"Compra","clase":"compra","elementos":[{"id":"e1","texto":"Leche","hecho":false},{"id":"e2","texto":"Pan","hecho":true}]}]}]""").jsonArray
        val l = Listas.parseSitios(j); assertEquals(1, l.size); assertEquals("sit_super", l[0].sitioId); assertEquals(1, l[0].pendientes)
        val nuevas = Listas.parseSitios(j); val viejas = listOf(l[0].copy(items = l[0].items.map { it.copy(hecho = true) }))
        assertEquals(0, Listas.fusionar(nuevas, viejas)[0].pendientes)   // el check local sobrevive a un snapshot nuevo
    }

    @Test fun volcarEventosDeLaAppParaValidarConJsonschema() {
        val dir = File("build/eventos_app").also { it.mkdirs() }
        val cuerpos = mapOf(
            "movimiento_iniciado" to Eventos.movimientoIniciado(false, listOf("sit_a")), "movimiento_iniciado_coche" to Eventos.movimientoIniciado(true, emptyList()),
            "geofence_entrada" to Eventos.geofenceEntrada(listOf("sit_a", "sit_b"), false), "coche_inicio" to Eventos.cocheInicio(),
            "coche_fin" to Eventos.cocheFin(listOf("sit_a")), "coche_fin_vacio" to Eventos.cocheFin(), "latido" to Eventos.latido(87, true, 4, true),
            "sincronizacion" to Eventos.sincronizacion("arranque", 4, listOf("notificaciones")), "accion_resultado" to Eventos.accionResultado("aaaaaaaa-1111-4222-8333-000000000001", "preparar_whatsapp", "whatsapp_aplazado_en_coche", "aplazado"),
            "voice_answer" to Proto.voiceAnswer("p1", "sit_a", "alias"), "voice_answer_null" to Proto.voiceAnswer("p1", null, "timeout"),
            "propuesta_aceptada" to Proto.propuestaAceptada("sit_a", "MA", "lis_x"))
        for ((n, c) in cuerpos) File(dir, "$n.json").writeText(Proto.sobre("dev_pixel_1", 4, c).toString())
        assertEquals(cuerpos.size, dir.listFiles()!!.count { it.name.endsWith(".json") && it.name in cuerpos.keys.map { k -> "$k.json" } })
        cuerpos.values.forEach { assertNull(Proto.claveProhibida(it)) }
    }
}

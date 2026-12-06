package com.sebas.acompanante.logic

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class FeaturesTest {
    private val z = ZoneId.of("Europe/Madrid")
    private fun ms(y: Int, m: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, m, d, h, mi, 0, 0, z).toInstant().toEpochMilli()
    private fun place(id: String, t: List<String> = emptyList(), tipo: TipoSitio = TipoSitio.OTRO) = PlaceInfo(id, id.replaceFirstChar { it.uppercase() }, lat = 40.0, lon = -3.0, tareas = t, tipo = tipo)

    // ---- 1. ruta habitual: ≥2 veces mismo día de la semana, franja ±2 h, últimas 4 semanas
    @Test fun rutaHabitual() {
        val ahora = ZonedDateTime.of(2026, 12, 3, 8, 30, 0, 0, z)   // jueves
        val v = listOf(Visita("sit_a", ms(2026, 11, 26, 9)), Visita("sit_a", ms(2026, 11, 19, 10, 15)),   // jueves ±2h
            Visita("sit_b", ms(2026, 11, 26, 9)),                                                         // solo una
            Visita("sit_c", ms(2026, 11, 26, 14)), Visita("sit_c", ms(2026, 11, 19, 14)),                 // fuera de ±2 h
            Visita("sit_d", ms(2026, 11, 25, 9)), Visita("sit_d", ms(2026, 11, 18, 9)),                   // miércoles
            Visita("sit_e", ms(2026, 11, 5, 9)), Visita("sit_e", ms(2026, 10, 29, 9)))                    // hace >4 semanas
        assertEquals(listOf("sit_a"), Ruta.habitual(v, ahora))
    }
    @Test fun avisoRutaSoloConTareas() {
        assertEquals("", Ruta.aviso(listOf(place("a"))))
        assertTrue(Ruta.aviso(listOf(place("papa", listOf("Llevar gafas")))).contains("llevar gafas"))
    }

    // ---- 2. modo boda / trabajo
    @Test fun silencioGuardaYResume() {
        assertEquals("No te perdiste ningún aviso.", Silencio.resumen(emptyList()))
        val l = listOf(Silencio.Item("Casa de papá", "x"), Silencio.Item("Súper", "y"))
        assertTrue(Silencio.resumen(l).contains("2 avisos"))
        assertEquals(l, Silencio.deJson(Silencio.aJson(l)))
    }

    // ---- 3. compra pendiente
    @Test fun compraPendiente() {
        val sup = place("super", listOf("leche", "pan"), TipoSitio.SUPER)
        var p = Compra.registrarPaso(emptySet(), sup, TipoSitio.SUPER, parado = false)      // ENTER sin DWELL
        assertEquals(setOf("super"), p)
        assertTrue(Compra.alLlegarACasa(p, listOf(sup))!!.contains("leche, pan"))
        assertEquals(emptySet<String>(), Compra.alParar(p, "super"))                          // DWELL: paró
        assertEquals(emptySet<String>(), Compra.registrarPaso(emptySet(), place("super", emptyList(), TipoSitio.SUPER), TipoSitio.SUPER, false))  // sin tareas
        assertEquals(emptySet<String>(), Compra.registrarPaso(emptySet(), place("otro", listOf("x")), TipoSitio.OTRO, false))
        assertNull(Compra.alLlegarACasa(emptySet(), listOf(sup)))
        assertEquals(TipoSitio.SUPER, TipoSitio.de("super")); assertEquals(TipoSitio.CASA, TipoSitio.de("casa"))
    }

    // ---- 4. pareja
    @Test fun parejaNuncaEnCocheYConTelefonoValido() {
        assertTrue(Pareja.puede("+34600000000", false, true))
        assertFalse(Pareja.puede("+34600000000", true, true)); assertFalse(Pareja.puede("600000000", false, true)); assertFalse(Pareja.puede("+34600000000", false, false))
        assertEquals("Hola Ana, acabo de llegar a Casa.", Pareja.mensaje("Casa", "Ana"))
    }

    // ---- 5. dónde aparqué
    @Test fun aparcamiento() {
        assertEquals("Estás junto al coche.", Aparcamiento.frase(40.0, -3.0, 40.0001, -3.0))
        val f = Aparcamiento.frase(40.0, -3.0, 40.01, -3.0); assertTrue(f, f.contains("norte") && f.contains("km"))
        assertEquals("google.navigation:q=40.010000,-3.000000&mode=w", Aparcamiento.mapsUri(40.01, -3.0))
        assertEquals("este", Aparcamiento.cardinal(90.0))
    }

    // ---- 6. listas fijas
    @Test fun listaAvisoPendientes() {
        val l = Lista("lis_1", "sit_a", "Material", listOf(ItemLista("1", "Flash", false), ItemLista("2", "Pilas", true)))
        assertEquals("Material: 1 pendiente", Listas.aviso(listOf(l)))
        assertNull(Listas.aviso(listOf(l.copy(items = l.items.map { it.copy(hecho = true) }))))
        assertEquals(l.items, Listas.itemsDeJson(Listas.aJson(l.items)))
    }

    // ---- 7. rutinas: 3 visitas el mismo día de la semana en 4 semanas (no seguidas)
    @Test fun rutinas() {
        val ahora = ms(2026, 12, 3, 12)
        val v = listOf(Visita("sit_p", ms(2026, 11, 10, 18)), Visita("sit_p", ms(2026, 11, 17, 18)), Visita("sit_p", ms(2026, 12, 1, 18)))   // martes, sin el del 24
        assertEquals(listOf("sit_p/TUESDAY"), Rutinas.detectar(v, z, ahoraMs = ahora).map { it.clave })
        assertTrue(Rutinas.detectar(v.take(2), z, ahoraMs = ahora).isEmpty())
        assertTrue(Rutinas.detectar(v, z, setOf("sit_p/TUESDAY"), ahoraMs = ahora).isEmpty())
        val viejas = listOf(Visita("sit_p", ms(2026, 10, 6, 18)), Visita("sit_p", ms(2026, 10, 13, 18)), Visita("sit_p", ms(2026, 10, 20, 18)))
        assertTrue(Rutinas.detectar(viejas, z, ahoraMs = ahora).isEmpty())                       // fuera de las 4 semanas
        val dos = listOf(Visita("sit_p", ms(2026, 12, 1, 9)), Visita("sit_p", ms(2026, 12, 1, 18)), Visita("sit_p", ms(2026, 11, 24, 9)))
        assertTrue(Rutinas.detectar(dos, z, ahoraMs = ahora).isEmpty())                          // dos visitas el mismo día cuentan una
        val ev = Rutinas.evento(Rutinas.Propuesta("sit_p", DayOfWeek.TUESDAY)); assertEquals(setOf("tipo_evento", "sitio_id", "dia_semana"), ev.keys)
    }

    // ---- 8. resumen nocturno
    @Test fun resumenNocturno() {
        val t = Resumen.nocturno(listOf("Comprar leche"), listOf(Lista("l", "s", "Compra", listOf(ItemLista("1", "x", false)))), listOf(Silencio.Item("Casa de papá", "")))
        assertTrue(t, t.contains("Para mañana") && t.contains("Silenciaste 1 aviso") && t.contains("Listas pendientes: Compra: 1 pendiente"))
        assertTrue(Resumen.nocturno(emptyList(), emptyList()).contains("No tienes tareas pendientes"))
        val ahora = ZonedDateTime.of(2026, 12, 3, 20, 0, 0, 0, z)
        assertEquals(90 * 60_000L, Resumen.retrasoHasta(ahora, 21 * 60 + 30))
        assertEquals(24 * 3600_000L, Resumen.retrasoHasta(ahora.withHour(21).withMinute(30), 21 * 60 + 30))   // si ya pasó, mañana
    }
    @Test fun resumenExentoDeHorasSilenciosasPorDefectoA2130() {
        assertFalse(Policy.enHorasSilenciosas(21 * 60 + 30, 22 * 60, 8 * 60))
        assertTrue(Policy.enHorasSilenciosas(23 * 60, 22 * 60, 8 * 60))
    }

    // ---- 9. pausa de privacidad
    @Test fun pausa() {
        val ahora = ZonedDateTime.of(2026, 12, 3, 20, 0, 0, 0, z)
        assertEquals(ahora.plusHours(1).toInstant().toEpochMilli(), Pausa.hasta(Pausa.Opcion.UnaHora, ahora))
        assertEquals(ahora.plusHours(4).toInstant().toEpochMilli(), Pausa.hasta(Pausa.Opcion.CuatroHoras, ahora))
        assertEquals(ms(2026, 12, 4, 7), Pausa.hasta(Pausa.Opcion.HastaManana, ahora))
        assertEquals(ahora.plusMinutes(90).toInstant().toEpochMilli(), Pausa.hasta(Pausa.Opcion.Minutos(90), ahora))
        assertTrue(Pausa.activa(10, 5)); assertFalse(Pausa.activa(5, 10))
    }

    // ---- reglas de producto base
    @Test fun sinTareasNoSeAvisa() {
        assertTrue(PlaceSelector.decidir(40.0, -3.0, emptyList()) is Decision.Nada)
        assertTrue(PlaceSelector.decidir(40.0, -3.0, listOf(place("a", listOf("x")))) is Decision.Avisar)
        assertTrue(PlaceSelector.decidir(40.0, -3.0, listOf(place("a", listOf("x")), place("b", listOf("y")))) is Decision.Preguntar)
    }
    @Test fun whatsappPolicy() {
        assertFalse(Policy.whatsappAhora(true)); assertTrue(Policy.whatsappAhora(false))
        assertTrue(Policy.telefonoValido("+34600000000")); assertFalse(Policy.telefonoValido(null)); assertFalse(Policy.telefonoValido("600000000"))
    }

    // ---- B7 widget
    @Test fun widgetOcultaTareaEnBloqueo() {
        assertEquals("Llevar gafas", WidgetTexto.visible("Llevar gafas", true, bloqueado = false, mostrarEnBloqueo = false))
        assertEquals("Hay tareas pendientes", WidgetTexto.visible("Llevar gafas", true, bloqueado = true, mostrarEnBloqueo = false))
        assertEquals("Llevar gafas", WidgetTexto.visible("Llevar gafas", true, bloqueado = true, mostrarEnBloqueo = true))
        assertEquals("Sin tareas pendientes", WidgetTexto.visible(null, false, bloqueado = true, mostrarEnBloqueo = false))
    }
}

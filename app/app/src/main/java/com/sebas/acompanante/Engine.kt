package com.sebas.acompanante

import android.content.Context
import android.content.Intent
import android.util.Log
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.Channel
import com.sebas.acompanante.net.ChannelException
import com.sebas.acompanante.voz.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.LocalTime

/** Orquesta: ubicación (solo local) -> decisión -> canal (ids, sin GPS) / voz / notificación. */
object Engine {
    private const val TAG = "Engine"
    const val COOLDOWN_MS = 30 * 60 * 1000L
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun channel(c: Context): Channel? {
        val s = Settings(c); return if (s.paired) Channel(s.channelUrl, s.deviceId, s.deviceToken) else null
    }

    // ---------- Canal ----------
    /** Manda un evento (sin coordenadas) y escucha acciones ~60 s. Devuelve null si no hay canal, false si falló, true si respondió. */
    suspend fun exchange(c: Context, cuerpo: JsonObject, esperaS: Int = 60): Boolean? = withContext(Dispatchers.IO) {
        val s = Settings(c); val ch = channel(c) ?: return@withContext null
        try {
            ch.sendEvent(Proto.sobre(s.deviceId, s.versionCache, cuerpo))
            s.lastChannelOk = true
            esperaAcciones(c, ch, esperaS) > 0
        } catch (e: ChannelException) {
            Log.w(TAG, "evento no enviado: ${e.message}"); s.lastChannelOk = false; false
        } catch (e: Exception) { Log.w(TAG, "evento: ${e.javaClass.simpleName}"); s.lastChannelOk = false; false }
    }

    private suspend fun esperaAcciones(c: Context, ch: Channel, esperaS: Int): Int {
        val s = Settings(c); val fin = System.currentTimeMillis() + esperaS * 1000L; var total = 0
        while (System.currentTimeMillis() < fin) {
            val resto = ((fin - System.currentTimeMillis()) / 1000).toInt().coerceIn(1, 25)
            val r = ch.poll(s.cursor, resto)
            if (r.acciones.isNotEmpty()) {
                r.acciones.forEach { ActionExecutor.run(c, it) }; total += r.acciones.size
                runCatching { ch.ack(r.cursor, r.acciones.map { it.id }) }   // el relé borra lo confirmado
                s.cursor = r.cursor; break
            } else if (r.cursor != s.cursor) { runCatching { ch.ack(r.cursor, emptyList()) }; s.cursor = r.cursor }
        }
        return total
    }

    /** Latido cada 15 min (sin ubicación) + recogida de acciones diferidas. */
    suspend fun latido(c: Context) {
        val s = Settings(c)
        val faltan = com.sebas.acompanante.sensors.Permisos.faltantes(c)
        val bat = (c.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager).getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        exchange(c, Eventos.latido(bat, s.inVehicle, s.versionCache, faltan.isEmpty()))
    }

    suspend fun sincronizar(c: Context, motivo: String = "manual") {
        val s = Settings(c)
        val f = com.sebas.acompanante.sensors.Permisos.faltantes(c)
        exchange(c, Eventos.sincronizacion(motivo, s.versionCache, f))
        s.lastSync = System.currentTimeMillis()
    }

    fun resultado(c: Context, idAccion: String, tipo: String, res: String, detalle: String? = null) {
        scope.launch {
            exchange(c, Eventos.accionResultado(idAccion, tipo, res, detalle), esperaS = 0)
        }
    }

    // ---------- Datos locales ----------
    suspend fun placeInfos(c: Context): List<PlaceInfo> {
        val db = AppDb.get(c)
        val tareas = db.tasks().all(cuentaActual(c)).filter { it.pendiente }
        return db.places().all(cuentaActual(c)).map { p ->
            val mias = tareas.filter { (it.idSitio.isNotEmpty() && it.idSitio == p.id) || (p.idPersona.isNotEmpty() && it.idPersona == p.idPersona) }
            PlaceInfo(p.id, p.nombre, p.alias.split('|').filter { it.isNotBlank() }, p.persona, p.lat, p.lon, p.radioM, mias.map { it.texto })
        }
    }

    // ---------- Posición (solo en el móvil; NUNCA sale) ----------
    private val zona get() = java.time.ZoneId.of("Europe/Madrid")

    suspend fun infos(c: Context): List<PlaceInfo> {
        val ent = AppDb.get(c).places().all(cuentaActual(c)).associateBy { it.id }
        return placeInfos(c).map { p -> val e = ent[p.id]; p.copy(tipo = TipoSitio.de(e?.tipo), avisaPareja = p.id in Settings(c).parejaSitios, telefono = e?.telefono ?: "") }
    }

    suspend fun registrarVisita(c: Context, id: String, now: Long) {
        val v = AppDb.get(c).visits()
        if (v.reciente(id, now - 12 * 3600_000L) == null) v.insert(VisitEntity(sitioId = id, ts = now))
        v.purgar(now - 120L * 86400_000L)
    }

    /** DWELL de la geocerca (permanencia ≥ dwell del sitio): paró de verdad. Quita "pasó sin parar" y cuenta como visita. */
    suspend fun onDwell(c: Context, ids: List<String>) {
        val s = Settings(c); if (s.pausado) return
        s.superPasados = s.superPasados - ids.toSet()
        val now = System.currentTimeMillis(); ids.forEach { registrarVisita(c, it, now) }
    }

    suspend fun onFix(c: Context, lat: Double, lon: Double, reason: String) {
        val s = Settings(c); val now = System.currentTimeMillis()
        if (s.pausado) return                                         // pausa de privacidad: no se detectan sitios
        val todos = infos(c)
        val dentro = PlaceSelector.dentro(lat, lon, todos)
        val conTareas = dentro.filter { it.pendientes > 0 }
        val llegada = reason == "geofence" || reason == "vehicle_exit"
        if (reason == "vehicle_exit") s.setParking(lat, lon, now)     // dónde aparqué: solo local y cifrado
        if (llegada) dentro.forEach { registrarVisita(c, it.id, now) }
        // Compra pendiente: pasar cerca del súper sin parar; al parar en él se borra.
        var pas = s.superPasados
        for (p in dentro) pas = Compra.registrarPaso(pas, p, p.tipo, parado = reason == "vehicle_exit")   // ENTER sin DWELL = pasó sin parar
        if (reason == "vehicle_exit") dentro.forEach { pas = Compra.alParar(pas, it.id) }
        s.superPasados = pas
        if (reason == "moving_1min") {
            scope.launch { exchange(c, Eventos.movimientoIniciado(s.inVehicle, dentro.map { it.id })) }
        }
        if (s.inVehicle && reason != "vehicle_exit") return        // se aplaza hasta que baje
        if (llegada) llegadaLocal(c, s, dentro, todos)
        val libres = conTareas.filter { now - s.lastAlert(it.id) > COOLDOWN_MS }
        if (libres.isEmpty()) return                                // sin tareas (o ya avisado): no se avisa ni se manda nada
        val decision = PlaceSelector.decidir(lat, lon, libres)
        libres.forEach { s.markAlert(it.id, now) }
        val bot = scope.async {
            exchange(c, Eventos.geofenceEntrada(libres.map { it.id }, s.inVehicle))
        }.await()
        if (bot == true) return                                     // el bot respondió; si no, fallback local (§5.3)
        when (decision) {
            Decision.Nada -> {}
            is Decision.Avisar -> avisarLlegada(c, decision.place)
            is Decision.Preguntar -> preguntar(c, UUID_LOCAL(), decision.opciones.map { VoiceOption(it.id, it.nombre, it.alias + listOfNotNull(it.persona.takeIf { p -> p.isNotBlank() })) }, local = true)
        }
    }

    /** Funciones locales al llegar a un sitio (no coche): compra pendiente en casa, aviso a la pareja, listas fijas. */
    private suspend fun llegadaLocal(c: Context, s: Settings, dentro: List<PlaceInfo>, todos: List<PlaceInfo>) {
        if (dentro.any { it.tipo == TipoSitio.CASA }) {
            Compra.alLlegarACasa(s.superPasados, todos)?.let { t ->
                Avisos.emitir(c, "Te queda compra pendiente", Policy.recortar(t, 120), t)
                s.superPasados = emptySet()
            }
        }
        val pareja = s.parejaTelefono
        for (p in dentro.filter { it.avisaPareja }) {
            if (Pareja.puede(pareja, s.inVehicle, true) && System.currentTimeMillis() - s.lastAlert("pareja_" + p.id) > COOLDOWN_MS) {
                s.markAlert("pareja_" + p.id, System.currentTimeMillis())
                ActionExecutor.whatsapp(c, "par_" + java.util.UUID.randomUUID(), "preparar_whatsapp", pareja, Pareja.mensaje(p.nombre, s.parejaNombre), s.parejaNombre.ifBlank { "tu pareja" })
            }
        }
        val listas = AppDb.get(c).lists().all().filter { l -> dentro.any { it.id == l.sitioId } }
            .map { Lista(it.id, it.sitioId, it.titulo, Listas.itemsDeJson(it.itemsJson)) }
        Listas.aviso(listas)?.let { Avisos.emitir(c, "Listas de aquí", Policy.recortar(it, 120), null) }
    }

    /** Antes de salir: al coger el coche, tareas de los sitios de la ruta habitual (día de la semana + franja). */
    suspend fun alSubirAlCoche(c: Context) {
        val s = Settings(c); if (!s.rutaAvisoOn || s.pausado) return
        val ahora = java.time.ZonedDateTime.now(zona)
        val vis = AppDb.get(c).visits().desde(System.currentTimeMillis() - 60L * 86400_000L).map { Visita(it.sitioId, it.ts) }
        val ids = Ruta.habitual(vis, ahora)
        val frase = Ruta.aviso(infos(c).filter { it.id in ids })
        if (frase.isNotBlank()) Avisos.emitir(c, "Antes de salir", Policy.recortar(frase, 120), Policy.recortar(frase, 200))
    }

    /** Rutinas aprendidas: mismo sitio, mismo día, 3 semanas seguidas. */
    suspend fun propuestas(c: Context): List<Pair<Rutinas.Propuesta, String>> {
        val s = Settings(c)
        val vis = AppDb.get(c).visits().desde(System.currentTimeMillis() - 90L * 86400_000L).map { Visita(it.sitioId, it.ts) }
        val nombres = placeInfos(c).associate { it.id to it.nombre }
        return Rutinas.detectar(vis, zona, s.descartadas).mapNotNull { p -> nombres[p.sitioId]?.let { p to it } }
    }

    /** Aceptar manda SOLO {sitio_id, dia} al bot (evento propuesta_aceptada); descartar se queda en el móvil. */
    suspend fun resolverPropuesta(c: Context, p: Rutinas.Propuesta, aceptada: Boolean) {
        val s = Settings(c); s.descartadas = s.descartadas + p.clave
        if (aceptada) exchange(c, Proto.propuestaAceptada(p.sitioId, Rutinas.DIAS_PROTO[p.dia]!!), esperaS = 30)
    }

    private fun UUID_LOCAL() = "loc_" + java.util.UUID.randomUUID().toString()

    // ---------- Aviso / voz ----------
    private fun enHorasSilenciosas(c: Context): Boolean {
        val s = Settings(c); val t = LocalTime.now()
        return s.quietOn && Policy.enHorasSilenciosas(t.hour * 60 + t.minute, s.quietStart, s.quietEnd)
    }

    /** TTS con las reglas: horas silenciosas -> no habla; "solo conduciendo" lo aplica la config. */
    suspend fun decir(c: Context, texto: String, urgente: Boolean = false, ignorarHorasSilenciosas: Boolean = false): Boolean {
        if (!ignorarHorasSilenciosas && enHorasSilenciosas(c)) return false
        val vm = VoiceManager.get(c)
        val s = Settings(c)
        if (vm.config.value.speakOnlyWhenDriving && !s.inVehicle) return false
        return vm.announce(texto, urgente)
    }

    suspend fun avisarLlegada(c: Context, p: PlaceInfo) {
        val (t, cuerpo, voz) = Policy.avisoLlegada(p.nombre, p.tareas)
        Avisos.emitir(c, t, cuerpo, voz)
    }

    /**
     * Pregunta de destino. En coche: se aplaza hasta que baje, salvo con el interruptor manos libres.
     * Si el micrófono no se puede usar -> notificación con botones.
     */
    suspend fun preguntar(c: Context, idPregunta: String, opciones: List<VoiceOption>, local: Boolean, textoVoz: String? = null) {
        val s = Settings(c)
        if (opciones.size < 2) return
        if (s.inVehicle && !s.handsFree) { return }                  // aplazada: al bajar se vuelve a evaluar (local) o llega por cola (bot)
        val vm = VoiceManager.get(c)
        val micOk = com.sebas.acompanante.sensors.Permisos.microfono(c) && !enHorasSilenciosas(c) && AcompananteService.activo
        if (micOk) {
            val r = vm.askDestination(opciones)
            when (r) {
                is DisambiguationResult.Selected -> onChoice(c, idPregunta, r.option.id, r.option.name, local, r.how.name)
                is DisambiguationResult.None, DisambiguationResult.Cancelled -> onChoice(c, idPregunta, "ninguno", "a ninguno", local, "NONE")
                is DisambiguationResult.All -> onChoice(c, idPregunta, "todos", "todos", local, "ALL")
                is DisambiguationResult.Failed -> { if (!local) respuestaVoz(c, idPregunta, null, "unrecognized"); botones(c, idPregunta, opciones, local, noEntendido = true) }
                is DisambiguationResult.Unavailable -> botones(c, idPregunta, opciones, local)
            }
        } else botones(c, idPregunta, opciones, local, textoVoz = textoVoz)
    }

    private suspend fun botones(c: Context, idPregunta: String, o: List<VoiceOption>, local: Boolean, noEntendido: Boolean = false, textoVoz: String? = null) {
        val nombres = o.take(3).joinToString(" o ") { it.name.lowercase() }
        val titulo = if (noEntendido) "No te he oído bien" else "¿A cuál vas?"
        val cuerpo = if (noEntendido) "¿$nombres? También puedes pulsar una opción." else "Hay ${o.size} sitios a menos de 1 km con tareas: $nombres."
        if (Settings(c).modoSilencio) { Avisos.emitir(c, titulo, cuerpo, null); return }
        Notifier.show(c, titulo, cuerpo, null, o.take(3).map { op ->
            Notifier.Boton(Policy.recortar(op.name, 24), Intent(c, ChoiceReceiver::class.java).putExtra("idPregunta", idPregunta)
                .putExtra("opcion", op.id).putExtra("nombre", op.name).putExtra("local", local).setPackage(c.packageName))
        })
        if (!noEntendido) decir(c, textoVoz ?: "Hay ${o.size} sitios cerca con tareas. ¿A cuál vas: $nombres?")
    }

    /** voice_answer §7.1 (solo para preguntas del bot): ids y how, nunca transcrito. */
    private fun respuestaVoz(c: Context, idPregunta: String, chosen: String?, how: String) {
        scope.launch { exchange(c, Proto.voiceAnswer(idPregunta, chosen, how), esperaS = 30) }
    }

    /** Resultado de la pregunta (voz o botón). */
    suspend fun onChoice(c: Context, idPregunta: String, opcion: String, nombre: String, local: Boolean, como: String) {
        if (!local) respuestaVoz(c, idPregunta, opcion, Proto.howDe(como))
        if (local && opcion != "ninguno" && opcion != "todos") {
            placeInfos(c).firstOrNull { it.id == opcion }?.let { avisarLlegada(c, it) }
        } else if (local && opcion == "todos") placeInfos(c).filter { it.pendientes > 0 }.forEach { avisarLlegada(c, it) }
    }

    /** Al bajar del coche: ejecuta lo aplazado (WhatsApp y preguntas del bot). */
    suspend fun alBajar(c: Context) {
        val s = Settings(c)
        val l = runCatching { Proto.json.parseToJsonElement(s.pendingWhatsApp).jsonArray }.getOrDefault(JsonArray(emptyList()))
        s.pendingWhatsApp = "[]"
        for (e in l) (e as? JsonObject)?.let { o ->
            val t = o["tipo_accion"]?.jsonPrimitive?.content ?: return@let
            ActionExecutor.run(c, Proto.Accion(t, o["id_accion"]?.jsonPrimitive?.content ?: "", o), aplazada = true)
        }
    }
}

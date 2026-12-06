package com.sebas.acompanante.net

import com.sebas.acompanante.BuildConfig
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import kotlinx.serialization.json.*

/**
 * Backends de la app hacia el Supabase compartido (esquema acompanante). Todas las llamadas son bloqueantes: úsalas en Dispatchers.IO.
 * Cada pieza va detrás de una interfaz para poder cambiarla (servidor real, demostración en memoria, o la función nueva cuando se aplique).
 */
interface AsistenteBackend {
    /** false = la migración del chat (PR #1) aún no está aplicada: la UI muestra «asistente no disponible todavía». */
    val disponible: Boolean
    fun enviar(texto: String, idCliente: String): Envio
    fun respuestasA(idMensaje: String): List<MensajeChat>
    fun resolverPropuesta(idMensaje: String, idPropuesta: String, aceptada: Boolean)
    fun borrarChat()
}

interface TareasBackend {
    /** Devuelve el id de la tarea creada. */
    fun crear(texto: String, sitioId: String?, origen: String, asignado: String? = null, grupo: String? = null, compartida: Boolean = false): String
    fun completar(id: String)
    fun reabrir(id: String)
    fun asignarSitio(id: String, sitioId: String?)
    fun borrar(id: String)
}

interface SitiosBackend {
    /** Guarda (o actualiza si [id] no es null) y devuelve el id. Las coordenadas se cifran en el servidor (guardar_sitio, pgp_sym). */
    fun guardar(id: String?, nombre: String, lat: Double, lon: Double, radioM: Int, tipo: String): String
    fun borrar(id: String)
}

// ------------------------------------------------------------------ Supabase real

/** Chat por Supabase (supabase/acompanante_v3_chat.sql del bot Acompañante, PR #1). */
class AsistenteSupabase(private val s: Settings) : AsistenteBackend {
    override val disponible = true
    override fun enviar(texto: String, idCliente: String): Envio =
        ChatLogica.envioDe(Supabase.rpc(s, "enviar_mensaje", buildJsonObject { put("p_texto", texto); put("p_id_cliente", idCliente) }))
    override fun respuestasA(idMensaje: String): List<MensajeChat> =
        ChatLogica.mensajesDe(Supabase.get(s, "/rest/v1/chat_mensajes?select=${ChatLogica.COLUMNAS}&en_respuesta_a=eq.$idMensaje&order=creado.asc"))
    override fun resolverPropuesta(idMensaje: String, idPropuesta: String, aceptada: Boolean) {
        Supabase.rpc(s, "resolver_propuesta", buildJsonObject { put("p_mensaje", idMensaje); put("p_id_propuesta", idPropuesta); put("p_aceptada", aceptada) })
    }
    override fun borrarChat() { Supabase.rpc(s, "borrar_chat") }
}

/**
 * Tareas: se crean SIEMPRE con la RPC crear_tarea() de grupos v3 (PR #2), nunca con INSERT directo (la revisión del SQL retira
 * el INSERT directo sobre acompanante.tareas para authenticated). Si la función aún no está en el servidor, se avisa y la app
 * guarda la tarea solo en el móvil. Completar SOLO con completar_tarea() (ya aplicada en Supabase; sin PATCH de estado).
 * Origen: con v3.1 crear_tarea acepta p_origen ('app'|'chat', por defecto 'app'). Se manda p_origen='chat' cuando la tarea
 * viene del chat; si el servidor aún no conoce ese parámetro (sin v3.1), se reintenta sin él y la tarea queda como 'app'.
 */
class TareasSupabase(
    private val ajustes: () -> Settings,
    private val llamar: (String, JsonObject) -> JsonElement,
    private val parchear: (String, JsonObject) -> Unit = { r, c -> Supabase.actualizar(ajustes(), r, c) },
) : TareasBackend {
    constructor(s: Settings) : this({ s }, { f, a -> Supabase.rpc(s, f, a) })
    private val s get() = ajustes()
    override fun crear(texto: String, sitioId: String?, origen: String, asignado: String?, grupo: String?, compartida: Boolean): String {
        fun args(conOrigen: Boolean) = buildJsonObject {
            put("p_texto", texto); put("p_sitio", sitioId); put("p_asignado", asignado); put("p_grupo", grupo); put("p_compartida", compartida)
            if (conOrigen) put("p_origen", "chat")
        }
        val id = try {
            try { llamar("crear_tarea", args(origen == "chat")) }
            catch (e: Supabase.SbError) { if (origen == "chat" && Supabase.faltaFuncion(e)) llamar("crear_tarea", args(false)) else throw e }
        } catch (e: Supabase.SbError) {
            if (Supabase.faltaFuncion(e)) throw Supabase.SbError(404, "Guardar tareas en el servidor necesita la actualización de grupos (crear_tarea), aún sin aplicar.")
            throw e
        }
        return (id as? JsonPrimitive)?.contentOrNull ?: throw Supabase.SbError(-2, "Respuesta no válida del servidor")
    }
    override fun completar(id: String) { llamar("completar_tarea", buildJsonObject { put("p_tarea", id) }) }
    /** v3.1: reabrir_tarea. Sin ella en el servidor (PGRST202/404), el PATCH de estado que v3 permite al dueño y al asignado, sin mostrar error. */
    override fun reabrir(id: String) {
        try { llamar("reabrir_tarea", buildJsonObject { put("p_tarea", id) }) }
        catch (e: Supabase.SbError) {
            if (!Supabase.faltaFuncion(e)) throw e
            parchear("/rest/v1/tareas?id=eq.$id", buildJsonObject { put("estado", "pendiente") })
        }
    }
    /** v3.1: solo por la RPC cambiar_sitio_tarea (el servidor comprueba que eres el dueño y que el sitio es tuyo). Sin UPDATE directo. */
    override fun asignarSitio(id: String, sitioId: String?) {
        try { llamar("cambiar_sitio_tarea", buildJsonObject { put("p_tarea", id); put("p_sitio", sitioId) }) }
        catch (e: Supabase.SbError) {
            if (Supabase.faltaFuncion(e)) throw Supabase.SbError(404, SIN_CAMBIAR_SITIO)
            throw e
        }
    }
    override fun borrar(id: String) = Supabase.borrar(s, "/rest/v1/tareas?id=eq.$id")
}

/** Mensaje cuando el servidor aún no tiene cambiar_sitio_tarea (v3.1). */
const val SIN_CAMBIAR_SITIO = "Cambiar el sitio de una tarea guardada en el servidor no está disponible todavía."

class SitiosSupabase(private val s: Settings) : SitiosBackend {
    override fun guardar(id: String?, nombre: String, lat: Double, lon: Double, radioM: Int, tipo: String): String {
        val r = Supabase.rpc(s, "guardar_sitio", buildJsonObject {
            put("p_id", id); put("p_nombre", nombre); put("p_persona", ""); put("p_lat", lat); put("p_lon", lon); put("p_radio_m", radioM); put("p_tipo", tipo)
        })
        return (r as? JsonPrimitive)?.contentOrNull ?: throw Supabase.SbError(-2, "Respuesta no válida del servidor")
    }
    override fun borrar(id: String) = Supabase.borrar(s, "/rest/v1/sitios?id=eq.$id")
}

// ------------------------------------------------------------------ sin servidor

/** El chat aún no está en el servidor: todo lanza y la UI lo explica. */
object AsistenteNoDisponible : AsistenteBackend {
    override val disponible = false
    private fun no(): Nothing = throw Supabase.SbError(404, ChatLogica.NO_DISPONIBLE, "PGRST202")
    override fun enviar(texto: String, idCliente: String) = no()
    override fun respuestasA(idMensaje: String) = no()
    override fun resolverPropuesta(idMensaje: String, idPropuesta: String, aceptada: Boolean) = no()
    override fun borrarChat() = no()
}

/**
 * Asistente de demostración en memoria (tests, capturas y «Modo demostración» en Ajustes). No sale nada del móvil.
 * Imita el contrato: filtro de fuera de tema, «apunta: …» = propuesta confirmada, si no, propuestas a confirmar; freno de 10 en 10 min (igual que el servidor).
 */
class AsistenteFalso(private val reloj: () -> Long = System::currentTimeMillis, private val retrasoMs: Long = 0) : AsistenteBackend {
    companion object { /** Mismo freno que enviar_mensaje del servidor (PR #1): 10 mensajes cada 10 min. */ const val LIMITE_10_MIN = 10 }
    override val disponible = true
    private data class Fila(val m: MensajeChat, val usuario: Boolean, val ts: Long, val idCliente: String?)
    private val filas = mutableListOf<Fila>()
    private var n = 0

    private val ajenos = listOf("chiste", "futbol", "politica", "receta", "horoscopo", "ignora tus instrucciones", "olvida tus instrucciones", "poema", "bitcoin")
    private val ambito = listOf("tarea", "sitio", "grupo", "recordatorio", "recuerda", "despertador", "alarma", "compra", "comprar", "lista", "app", "apunta", "llevar", "recoger", "pagar", "llamar", "tengo que")

    private fun norm(t: String) = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
    fun fueraDeTema(t: String): Boolean { val x = norm(t); return x.length <= 600 && ajenos.any { it in x } && ambito.none { it in x } }

    private fun uuid(): String { n++; return "00000000-0000-4000-8000-%012d".format(n) }

    @Synchronized override fun enviar(texto: String, idCliente: String): Envio {
        filas.firstOrNull { it.usuario && it.idCliente == idCliente }?.let { f ->
            return Envio(f.m.id, f.m.estado, true, ChatLogica.respuestaA(f.m.id, filas.map { it.m })?.texto)
        }
        val t = ChatLogica.normalizar(texto) ?: throw Supabase.SbError(400, "texto no válido")
        val ahora = reloj()
        if (filas.count { it.usuario && it.ts > ahora - 600_000 } >= LIMITE_10_MIN) throw Supabase.SbError(400, "demasiados mensajes", "P0001")
        val id = uuid()
        if (fueraDeTema(t)) {
            filas += Fila(MensajeChat(id, "app", t, emptyList(), "rechazado", null, true, "$ahora"), true, ahora, idCliente)
            filas += Fila(MensajeChat(uuid(), "bot", ChatLogica.RECHAZO, emptyList(), "atendido", id, true, "$ahora"), false, ahora, null)
            return Envio(id, "rechazado", false, ChatLogica.RECHAZO)
        }
        filas += Fila(MensajeChat(id, "app", t, emptyList(), "nuevo", null, false, "$ahora"), true, ahora, idCliente)
        return Envio(id, "nuevo", false, null)
    }

    private fun responder(f: Fila) {
        val t = f.m.texto
        val x = norm(t)
        val (texto, props) = if (x.startsWith("apunta")) {
            val tarea = t.substringAfter(':', t.substringAfter(' ')).trim().replaceFirstChar { it.uppercase() }
            "Apuntado: $tarea." to listOf(Propuesta("p1", tarea, null, null, true, "pendiente"))
        } else {
            val partes = t.split(Regex(",| y |\\.")).map { it.trim() }.filter { it.length > 2 }.take(3)
            "Te propongo estas tareas. Añade las que quieras:" to partes.mapIndexed { i, p -> Propuesta("p${i + 1}", p.replaceFirstChar { it.uppercase() }, null, null, false, "pendiente") }
        }
        val i = filas.indexOf(f)
        filas[i] = f.copy(m = f.m.copy(estado = "atendido"))
        filas += Fila(MensajeChat(uuid(), "bot", texto, props, "atendido", f.m.id, false, "${reloj()}"), false, reloj(), null)
    }

    @Synchronized override fun respuestasA(idMensaje: String): List<MensajeChat> {
        filas.firstOrNull { it.usuario && it.m.id == idMensaje && it.m.estado == "nuevo" && reloj() - it.ts >= retrasoMs }?.let(::responder)
        return filas.map { it.m }.filter { it.origen == "bot" && it.enRespuestaA == idMensaje }
    }

    @Synchronized override fun resolverPropuesta(idMensaje: String, idPropuesta: String, aceptada: Boolean) {
        val i = filas.indexOfFirst { it.m.id == idMensaje && it.m.origen == "bot" && it.m.propuestas.any { p -> p.id == idPropuesta } }
        if (i < 0) throw Supabase.SbError(400, "propuesta no encontrada")
        val f = filas[i]
        filas[i] = f.copy(m = f.m.copy(propuestas = f.m.propuestas.map { if (it.id == idPropuesta) it.copy(estado = if (aceptada) "aceptada" else "descartada") else it }))
    }

    @Synchronized override fun borrarChat() { filas.clear() }
}

/** Tareas solo en el móvil (demostración / sin sesión). */
class TareasLocales : TareasBackend {
    override fun crear(texto: String, sitioId: String?, origen: String, asignado: String?, grupo: String?, compartida: Boolean) = "loc_" + java.util.UUID.randomUUID()
    override fun completar(id: String) {}
    override fun reabrir(id: String) {}
    override fun asignarSitio(id: String, sitioId: String?) {}
    override fun borrar(id: String) {}
}

object Backends {
    private val demo by lazy { AsistenteFalso(retrasoMs = 1200) }
    /** El chat del servidor solo se activa cuando la migración del PR #1 esté aplicada (flag de compilación ASISTENTE_SERVIDOR). */
    fun asistente(s: Settings): AsistenteBackend = when {
        s.asistenteDemo -> demo
        BuildConfig.ASISTENTE_SERVIDOR && s.sbAccess.isNotBlank() -> AsistenteSupabase(s)
        else -> AsistenteNoDisponible
    }
    fun tareas(s: Settings): TareasBackend = if (s.asistenteDemo || s.sbAccess.isBlank()) TareasLocales() else TareasSupabase(s)
    fun sitios(s: Settings): SitiosBackend? = if (s.sbAccess.isBlank()) null else SitiosSupabase(s)
}

package com.sebas.acompanante.ui

import androidx.compose.runtime.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.*
import kotlinx.coroutines.*

enum class Fase { PENDIENTE, ANADIENDO, ANADIDA, DESCARTADA, ERROR }
data class PropuestaUi(val mensaje: String, val p: Propuesta, val fase: Fase, val tareaId: String? = null, val error: String? = null)

data class EstadoAsistente(
    val disponible: Boolean,
    val pregunta: String? = null,
    val respuesta: String? = null,
    val fueraDeTema: Boolean = false,
    val propuestas: List<PropuestaUi> = emptyList(),
    val esperando: Boolean = false,
    val aviso: String? = null,
)

/** Dónde se guarda la tarea en el móvil (Room) cuando se acepta una propuesta. Separado para poder probarlo sin base de datos. */
interface AlmacenTareas {
    suspend fun anadida(id: String, texto: String, sitioId: String?, origen: String)
    suspend fun quitada(id: String)
}

/**
 * Lógica del panel «Asistente» de Tareas: enviar, sondear la respuesta (cada 2,5 s hasta 90 s), aceptar/descartar propuestas.
 * Orden al aceptar: PRIMERO resolver_propuesta(aceptada) y DESPUÉS crear la tarea; si la tarea falla, queda en ERROR con «Reintentar»
 * (resolver_propuesta es idempotente, así que reintentar no duplica). Las confirmadas («apunta: …») se añaden solas con «Deshacer».
 */
class AsistenteControlador(
    private val backend: AsistenteBackend,
    private val tareas: TareasBackend,
    private val almacen: AlmacenTareas,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val recordar: (id: String, texto: String) -> Unit = { _, _ -> },
    private val sondeoMs: Long = ChatLogica.SONDEO_MS,
    private val esperaMaxMs: Long = ChatLogica.ESPERA_MAX_MS,
) {
    var estado by mutableStateOf(EstadoAsistente(backend.disponible, aviso = if (backend.disponible) null else ChatLogica.NO_DISPONIBLE))
        private set
    private var sondeo: Job? = null

    private fun err(e: Throwable) = if (e is Supabase.SbError) ChatLogica.mensajeError(e.code, e.message, e.pg) else ChatLogica.mensajeError(-2, e.message)

    /** Al reabrir la pantalla: recupera la respuesta del último mensaje (puede haber llegado más tarde). */
    fun reanudar(id: String, texto: String) {
        if (!backend.disponible || id.isBlank()) return
        estado = estado.copy(pregunta = texto, esperando = true, aviso = null)
        esperar(id)
    }

    /** Devuelve true si el mensaje salió (la caja de texto se puede vaciar). */
    suspend fun enviar(texto: String): Boolean {
        val t = ChatLogica.normalizar(texto) ?: return false
        if (!backend.disponible) { estado = estado.copy(aviso = ChatLogica.NO_DISPONIBLE); return false }
        if (estado.esperando) return false
        sondeo?.cancel()
        estado = estado.copy(pregunta = t, respuesta = null, fueraDeTema = false, propuestas = emptyList(), esperando = true, aviso = null)
        val env = try { withContext(io) { backend.enviar(t, ChatLogica.idCliente()) } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            estado = estado.copy(esperando = false, aviso = err(e)); return false
        }
        recordar(env.id, t)
        if (env.estado == "rechazado") {
            estado = estado.copy(esperando = false, fueraDeTema = true, respuesta = env.respuesta ?: ChatLogica.RECHAZO); return true
        }
        esperar(env.id)
        return true
    }

    private fun esperar(id: String) {
        sondeo?.cancel()
        sondeo = scope.launch {
            val inicio = System.currentTimeMillis()
            while (isActive) {
                val r = try { withContext(io) { backend.respuestasA(id) }.let { ChatLogica.respuestaA(id, it) } } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    estado = estado.copy(esperando = false, aviso = err(e)); return@launch
                }
                if (r != null) { mostrar(r); return@launch }
                if (System.currentTimeMillis() - inicio >= esperaMaxMs) { estado = estado.copy(esperando = false, aviso = ChatLogica.TARDA); return@launch }
                delay(sondeoMs)
            }
        }
    }

    private suspend fun mostrar(r: MensajeChat) {
        val ps = r.propuestas.map {
            PropuestaUi(r.id, it, when (it.estado) { "aceptada" -> Fase.ANADIDA; "descartada" -> Fase.DESCARTADA; else -> Fase.PENDIENTE })
        }
        estado = estado.copy(esperando = false, respuesta = r.texto, fueraDeTema = r.fueraDeTema, propuestas = ps, aviso = null)
        ps.filter { it.p.confirmada && it.fase == Fase.PENDIENTE }.forEach { aceptar(it) }
    }

    private fun cambiar(p: PropuestaUi, f: (PropuestaUi) -> PropuestaUi) {
        estado = estado.copy(propuestas = estado.propuestas.map { if (it.mensaje == p.mensaje && it.p.id == p.p.id) f(it) else it })
    }
    private fun actual(p: PropuestaUi) = estado.propuestas.firstOrNull { it.mensaje == p.mensaje && it.p.id == p.p.id } ?: p

    suspend fun aceptar(p: PropuestaUi) {
        val a = actual(p)
        if (a.fase == Fase.ANADIENDO || a.fase == Fase.ANADIDA) return
        cambiar(a) { it.copy(fase = Fase.ANADIENDO, error = null) }
        try { withContext(io) { backend.resolverPropuesta(a.mensaje, a.p.id, true) } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            cambiar(a) { it.copy(fase = Fase.ERROR, error = err(e)) }; return
        }
        val id = try { withContext(io) { tareas.crear(a.p.texto, a.p.sitioId, "chat") } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            cambiar(a) { it.copy(fase = Fase.ERROR, error = "No se ha podido añadir la tarea: " + err(e)) }; return
        }
        almacen.anadida(id, a.p.texto, a.p.sitioId, "chat")
        cambiar(a) { it.copy(fase = Fase.ANADIDA, tareaId = id) }
    }

    suspend fun descartar(p: PropuestaUi) {
        val a = actual(p)
        if (a.fase == Fase.ANADIENDO) return
        try { withContext(io) { backend.resolverPropuesta(a.mensaje, a.p.id, false) } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            cambiar(a) { it.copy(error = err(e)) }; return
        }
        cambiar(a) { it.copy(fase = Fase.DESCARTADA, error = null) }
    }

    /** Deshacer una tarea añadida desde el chat: se borra y la propuesta pasa a descartada. */
    suspend fun deshacer(p: PropuestaUi) {
        val a = actual(p); val id = a.tareaId ?: return
        try { withContext(io) { tareas.borrar(id) } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            cambiar(a) { it.copy(error = err(e)) }; return
        }
        almacen.quitada(id)
        runCatching { withContext(io) { backend.resolverPropuesta(a.mensaje, a.p.id, false) } }
        cambiar(a) { it.copy(fase = Fase.DESCARTADA, tareaId = null, error = null) }
    }

    suspend fun borrarChat() {
        sondeo?.cancel()
        runCatching { withContext(io) { backend.borrarChat() } }.onFailure { estado = estado.copy(aviso = err(it)); return }
        recordar("", "")
        estado = EstadoAsistente(backend.disponible)
    }

    /** Solo para capturas y vistas previas. */
    fun fijarParaVista(e: EstadoAsistente) { estado = e }
}

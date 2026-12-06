package com.sebas.acompanante.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.sebas.acompanante.logic.AdminLogica
import com.sebas.acompanante.logic.UsuarioAdmin
import com.sebas.acompanante.net.AdminBackend
import com.sebas.acompanante.net.esNoDisponible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Estado del panel Admin. Vive en [AdminViewModel]: salir de la pestaña no lo borra. */
data class EstadoAdmin(
    val seccion: SeccionAdmin = SeccionAdmin.CODIGO,
    val usuarios: List<UsuarioAdmin> = emptyList(),
    val cargandoUsuarios: Boolean = false,
    val mensaje: String = "",
    val errorInterruptores: String = "",
    val secreto: SecretoAdmin? = null,
    /** Falso si el servidor no tiene la RPC (PGRST202): se apagan generar, activar, funciones y reset. */
    val rpcDisponible: Boolean = true,
    val ambito: UsuarioAdmin? = null,
    val funciones: Map<String, Boolean> = emptyMap(),
    /** Solo tras una carga correcta de este ámbito. Si no, un toque no escribe (podría ser el usuario anterior). */
    val funcionesListas: Boolean = false,
    val cargandoFunciones: Boolean = false,
    val rotando: Boolean = false,
    val reseteando: Boolean = false,
    val ocupadosActivo: Set<String> = emptySet(),
    val ocupadasFuncion: Set<String> = emptySet(),
)

/**
 * Panel del administrador general.
 *
 * El [viewModelScope] es el de la actividad: al salir de la pestaña Admin el composable se va, pero este
 * objeto no, y la llamada que ya salió sigue. El código o la contraseña quedan en [estado] al volver.
 * Cada carga tiene una época; una respuesta anterior se descarta. Un fallo de [setFuncion] revierte solo
 * esa clave, no una foto vieja del mapa entero.
 */
class AdminViewModel(
    private val backend: AdminBackend,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    var estado by mutableStateOf(EstadoAdmin())
        private set

    private var epocaUsuarios = 0
    private var epocaFunciones = 0
    private var epocaRotar = 0
    private var epocaReset = 0
    private val epocaActivo = mutableMapOf<String, Int>()
    private val epocaFuncion = mutableMapOf<String, Int>()

    /** Al abrir la pestaña otra vez: recarga listas, sin borrar un secreto que ya esté (o que vaya a llegar). */
    fun alEntrar() {
        recargar()
        cargarFunciones(estado.ambito)
    }

    fun elegirSeccion(s: SeccionAdmin) {
        estado = estado.copy(seccion = s, mensaje = "")
    }

    fun olvidarSecreto() {
        estado = estado.copy(secreto = null)
    }

    fun recargarTodo() {
        recargar()
        cargarFunciones(estado.ambito)
    }

    fun verFunciones(u: UsuarioAdmin?) {
        estado = estado.copy(seccion = SeccionAdmin.FUNCIONES, mensaje = "")
        cargarFunciones(u)
    }

    fun recargar() {
        val epoca = ++epocaUsuarios
        estado = estado.copy(cargandoUsuarios = true)
        viewModelScope.launch {
            try {
                val lista = withContext(io) { backend.usuarios() }
                if (epoca != epocaUsuarios) return@launch
                estado = estado.copy(usuarios = lista, cargandoUsuarios = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoca != epocaUsuarios) return@launch
                estado = estado.conFallo(e).copy(cargandoUsuarios = false, mensaje = e.message ?: "Error")
            }
        }
    }

    fun cargarFunciones(u: UsuarioAdmin?) {
        val epoca = ++epocaFunciones
        // Se vacía ya: no se siguen pintando los valores del ámbito anterior mientras llega (o falla) esta carga.
        estado = estado.copy(
            ambito = u,
            funciones = emptyMap(),
            funcionesListas = false,
            cargandoFunciones = true,
            ocupadasFuncion = emptySet(),
            errorInterruptores = "",
        )
        viewModelScope.launch {
            try {
                val mapa = withContext(io) { backend.funciones(u?.id) }
                if (epoca != epocaFunciones) return@launch
                estado = estado.copy(funciones = mapa, funcionesListas = true, cargandoFunciones = false, errorInterruptores = "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoca != epocaFunciones) return@launch
                estado = estado.conFallo(e).copy(
                    funciones = emptyMap(),
                    funcionesListas = false,
                    cargandoFunciones = false,
                    errorInterruptores = e.message ?: "Error",
                )
            }
        }
    }

    fun rotarCodigo() {
        if (!estado.rpcDisponible || estado.rotando) return
        val epoca = ++epocaRotar
        estado = estado.copy(rotando = true, mensaje = "", secreto = null)
        viewModelScope.launch {
            try {
                val codigo = withContext(io) { backend.rotarCodigoFamilia() }
                if (epoca != epocaRotar) return@launch
                estado = estado.copy(
                    rotando = false,
                    seccion = SeccionAdmin.CODIGO,
                    mensaje = "",
                    errorInterruptores = "",
                    secreto = SecretoAdmin(
                        "Código de familia nuevo", codigo, AdminLogica.AVISO_CODIGO_NUEVO,
                        AdminLogica.textoCompartirCodigo(codigo), esCodigo = true,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoca != epocaRotar) return@launch
                estado = estado.conFallo(e).copy(rotando = false, mensaje = textoRotacion(e))
            }
        }
    }

    fun resetPassword(u: UsuarioAdmin) {
        if (!estado.rpcDisponible || estado.reseteando) return
        val epoca = ++epocaReset
        estado = estado.copy(reseteando = true, mensaje = "", secreto = null)
        viewModelScope.launch {
            try {
                val temporal = withContext(io) { backend.resetPassword(u.id) }
                if (epoca != epocaReset) return@launch
                estado = estado.copy(
                    reseteando = false,
                    mensaje = "",
                    errorInterruptores = "",
                    secreto = SecretoAdmin(
                        "Contraseña temporal de @${u.usuario}", temporal, AdminLogica.AVISO_PASSWORD,
                        AdminLogica.textoCompartirPassword(u.usuario, temporal), esCodigo = false,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoca != epocaReset) return@launch
                estado = estado.conFallo(e).copy(reseteando = false, mensaje = e.message ?: "Error")
            }
        }
    }

    fun setActivo(u: UsuarioAdmin, on: Boolean) {
        if (!estado.rpcDisponible || u.id in estado.ocupadosActivo) return
        val epoca = (epocaActivo[u.id] ?: 0) + 1
        epocaActivo[u.id] = epoca
        estado = estado.copy(ocupadosActivo = estado.ocupadosActivo + u.id, mensaje = "")
        viewModelScope.launch {
            try {
                withContext(io) { backend.setActivo(u.id, on) }
                if (epocaActivo[u.id] != epoca) return@launch
                val nombre = u.nombre.ifBlank { u.usuario }
                estado = estado.copy(
                    ocupadosActivo = estado.ocupadosActivo - u.id,
                    mensaje = if (on) "$nombre puede volver a entrar." else "$nombre ya no puede entrar.",
                    errorInterruptores = "",
                )
                recargar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epocaActivo[u.id] != epoca) return@launch
                estado = estado.conFallo(e).copy(
                    ocupadosActivo = estado.ocupadosActivo - u.id,
                    mensaje = e.message ?: "Error",
                )
            }
        }
    }

    fun setFuncion(clave: String, on: Boolean) {
        val ahora = estado
        if (!ahora.rpcDisponible || !ahora.funcionesListas || ahora.cargandoFunciones) return
        if (clave in ahora.ocupadasFuncion) return
        val epocaAmbito = epocaFunciones
        val epoca = (epocaFuncion[clave] ?: 0) + 1
        epocaFuncion[clave] = epoca
        val previo = ahora.funciones[clave] ?: true
        val ambitoId = ahora.ambito?.id
        estado = ahora.copy(
            funciones = ahora.funciones + (clave to on),
            ocupadasFuncion = ahora.ocupadasFuncion + clave,
        )
        viewModelScope.launch {
            try {
                withContext(io) { backend.setFuncion(clave, ambitoId, on) }
                if (epocaAmbito != epocaFunciones || epocaFuncion[clave] != epoca) return@launch
                estado = estado.copy(ocupadasFuncion = estado.ocupadasFuncion - clave, errorInterruptores = "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epocaAmbito != epocaFunciones || epocaFuncion[clave] != epoca) return@launch
                // Solo esta clave: una foto del mapa entero pisaría el otro interruptor que ya cambió.
                estado = estado.conFallo(e).copy(
                    funciones = estado.funciones + (clave to previo),
                    ocupadasFuncion = estado.ocupadasFuncion - clave,
                    errorInterruptores = e.message ?: "Error",
                )
            }
        }
    }

    /** «Espera unos minutos» es falso para rotar el código: puede tardar una hora. El resto de errores se dejan. */
    private fun textoRotacion(e: Throwable): String {
        val m = e.message ?: "Error"
        return if (m.contains("unos minutos", true) || m.contains("demasiados intentos", true)) AdminLogica.ROTACION_TARDA else m
    }

    private fun EstadoAdmin.conFallo(e: Throwable) = if (e.esNoDisponible()) copy(rpcDisponible = false) else this

    companion object {
        fun fabrica(backend: AdminBackend): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = AdminViewModel(backend) as T
        }
    }
}

package com.sebas.acompanante.ui

import com.sebas.acompanante.logic.AdminLogica
import com.sebas.acompanante.logic.UsuarioAdmin
import com.sebas.acompanante.net.ADMIN_NO_DISPONIBLE
import com.sebas.acompanante.net.AdminBackend
import com.sebas.acompanante.net.RESET_NO_DISPONIBLE
import com.sebas.acompanante.net.Supabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** El panel Admin ya no vive en el composable: estas pruebas cubren las carreras sin Android. */
@OptIn(ExperimentalCoroutinesApi::class)
class AdminViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val ana = UsuarioAdmin("u2", "ana", "Ana", true, null, null, emptyList())
    private val luis = UsuarioAdmin("u3", "luis", "Luis", true, null, null, emptyList())

    @Before fun hiloPrincipal() { Dispatchers.setMain(dispatcher) }
    @After fun restaurar() { Dispatchers.resetMain() }

    private class Falso : AdminBackend {
        var usuariosResult: suspend () -> List<UsuarioAdmin> = { emptyList() }
        var funcionesResult: suspend (String?) -> Map<String, Boolean> = { emptyMap() }
        var codigoResult: suspend () -> String = { "K7QF-29XM" }
        var passwordResult: suspend (String) -> String = { "Tmp-123" }
        var activoResult: suspend (String, Boolean) -> Unit = { _, _ -> }
        var funcionResult: suspend (String, String?, Boolean) -> Unit = { _, _, _ -> }
        var rotarVeces = 0
        var activoVeces = 0
        var funcionVeces = 0
        var resetVeces = 0
        var ultimoAmbito: String? = "sin-llamar"
        override suspend fun esSuperadmin() = true
        override suspend fun rotarCodigoFamilia(): String { rotarVeces++; return codigoResult() }
        override suspend fun usuarios() = usuariosResult()
        override suspend fun setActivo(usuario: String, activo: Boolean) { activoVeces++; activoResult(usuario, activo) }
        override suspend fun resetPassword(usuario: String): String { resetVeces++; return passwordResult(usuario) }
        override suspend fun funciones(usuario: String?): Map<String, Boolean> { ultimoAmbito = usuario; return funcionesResult(usuario) }
        override suspend fun setFuncion(clave: String, usuario: String?, activa: Boolean) { funcionVeces++; funcionResult(clave, usuario, activa) }
    }

    private fun vm(b: Falso) = AdminViewModel(b, dispatcher)

    @Test fun elCodigoLlegadoTrasSalirSigueAlVolver() {
        val b = Falso()
        val puerta = CompletableDeferred<String>()
        b.codigoResult = { puerta.await() }
        val vm = vm(b)
        vm.rotarCodigo()
        vm.rotarCodigo()
        assertEquals(1, b.rotarVeces)
        assertNull(vm.estado.secreto)
        vm.alEntrar()
        puerta.complete("K7QF-29XM")
        assertEquals("K7QF-29XM", vm.estado.secreto?.valor)
        assertTrue(vm.estado.secreto!!.esCodigo)
        assertEquals(SeccionAdmin.CODIGO, vm.estado.seccion)
        assertFalse(vm.estado.rotando)
        vm.alEntrar()
        assertEquals("K7QF-29XM", vm.estado.secreto?.valor)
        vm.olvidarSecreto()
        assertNull(vm.estado.secreto)
    }

    @Test fun laContrasenaLlegadaTrasSalirSigueAlVolver() {
        val b = Falso()
        val puerta = CompletableDeferred<String>()
        b.passwordResult = { puerta.await() }
        val vm = vm(b)
        vm.resetPassword(ana)
        vm.resetPassword(luis)
        assertEquals(1, b.resetVeces)
        vm.alEntrar()
        puerta.complete("Tmp-9x")
        assertEquals("Tmp-9x", vm.estado.secreto?.valor)
        assertFalse(vm.estado.secreto!!.esCodigo)
        assertFalse(vm.estado.reseteando)
        vm.alEntrar()
        assertEquals("Tmp-9x", vm.estado.secreto?.valor)
    }

    @Test fun falloAlCargarFuncionesNoDejaElAmbitoAnteriorNiPermiteEscribir() {
        val b = Falso()
        b.funcionesResult = { id -> if (id == null) mapOf("mapa" to false) else throw Supabase.SbError(-1, "Sin conexión") }
        val vm = vm(b)
        vm.cargarFunciones(null)
        assertEquals(false, vm.estado.funciones["mapa"])
        assertTrue(vm.estado.funcionesListas)
        vm.cargarFunciones(ana)
        assertEquals(ana.id, vm.estado.ambito?.id)
        assertTrue(vm.estado.funciones.isEmpty())
        assertFalse(vm.estado.funcionesListas)
        assertEquals("Sin conexión", vm.estado.errorInterruptores)
        vm.setFuncion("mapa", true)
        assertEquals(0, b.funcionVeces)
    }

    @Test fun descartaLaCargaDeFuncionesQueLlegaTarde() {
        val b = Falso()
        val puertas = ArrayDeque<CompletableDeferred<Map<String, Boolean>>>()
        b.funcionesResult = {
            val d = CompletableDeferred<Map<String, Boolean>>()
            puertas.addLast(d)
            d.await()
        }
        val vm = vm(b)
        vm.cargarFunciones(null)
        vm.cargarFunciones(ana)
        puertas[1].complete(mapOf("tareas" to false))
        puertas[0].complete(mapOf("mapa" to false))
        assertEquals(mapOf("tareas" to false), vm.estado.funciones)
        assertEquals(ana.id, vm.estado.ambito?.id)
        assertTrue(vm.estado.funcionesListas)
    }

    @Test fun unFalloTardioNoBorraLaCargaNueva() {
        val b = Falso()
        val puertas = ArrayDeque<CompletableDeferred<Map<String, Boolean>>>()
        b.funcionesResult = {
            val d = CompletableDeferred<Map<String, Boolean>>()
            puertas.addLast(d)
            d.await()
        }
        val vm = vm(b)
        vm.cargarFunciones(null)
        vm.cargarFunciones(ana)
        puertas[1].complete(mapOf("tareas" to false))
        puertas[0].completeExceptionally(Supabase.SbError(-1, "tarde"))
        assertEquals(mapOf("tareas" to false), vm.estado.funciones)
        assertEquals("", vm.estado.errorInterruptores)
        assertTrue(vm.estado.funcionesListas)
    }

    @Test fun descartaLaListaDeUsuariosQueLlegaTarde() {
        val b = Falso()
        val puertas = ArrayDeque<CompletableDeferred<List<UsuarioAdmin>>>()
        b.usuariosResult = {
            val d = CompletableDeferred<List<UsuarioAdmin>>()
            puertas.addLast(d)
            d.await()
        }
        val vm = vm(b)
        vm.recargar()
        vm.recargar()
        puertas[1].complete(listOf(ana))
        puertas[0].complete(listOf(luis))
        assertEquals(listOf(ana), vm.estado.usuarios)
        assertFalse(vm.estado.cargandoUsuarios)
    }

    @Test fun unFalloNoRevierteElOtroInterruptor() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true, "tareas" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        val puertas = mutableMapOf<String, CompletableDeferred<Unit>>()
        b.funcionResult = { clave, _, _ ->
            val d = CompletableDeferred<Unit>()
            puertas[clave] = d
            d.await()
        }
        vm.setFuncion("mapa", false)
        vm.setFuncion("tareas", false)
        assertEquals(2, b.funcionVeces)
        puertas.getValue("mapa").completeExceptionally(Supabase.SbError(-1, "fallo mapa"))
        assertEquals(true, vm.estado.funciones["mapa"])
        assertEquals(false, vm.estado.funciones["tareas"])
        assertEquals("fallo mapa", vm.estado.errorInterruptores)
        puertas.getValue("tareas").complete(Unit)
        assertEquals("", vm.estado.errorInterruptores)
        assertEquals(false, vm.estado.funciones["tareas"])
        assertEquals(true, vm.estado.funciones["mapa"])
    }

    @Test fun dobleToqueEnElMismoInterruptorSoloLlamaUnaVez() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        val puerta = CompletableDeferred<Unit>()
        b.funcionResult = { _, _, _ -> puerta.await() }
        vm.setFuncion("mapa", false)
        vm.setFuncion("mapa", true)
        assertEquals(1, b.funcionVeces)
        assertEquals(false, vm.estado.funciones["mapa"])
        puerta.complete(Unit)
        assertEquals(false, vm.estado.funciones["mapa"])
        assertTrue(vm.estado.ocupadasFuncion.isEmpty())
    }

    @Test fun unCambioDeAmbitoTiraLaRespuestaViejaDelInterruptor() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        val puerta = CompletableDeferred<Unit>()
        var ambitoEscrito: String? = "no"
        b.funcionResult = { _, usuario, _ -> ambitoEscrito = usuario; puerta.await() }
        vm.setFuncion("mapa", false)
        assertNull(ambitoEscrito)
        b.funcionesResult = { mapOf("mapa" to true) }
        vm.cargarFunciones(ana)
        puerta.completeExceptionally(Supabase.SbError(-1, "viejo"))
        assertEquals(ana.id, vm.estado.ambito?.id)
        assertEquals(true, vm.estado.funciones["mapa"])
        assertEquals("", vm.estado.errorInterruptores)
        assertTrue(vm.estado.ocupadasFuncion.isEmpty())
        assertEquals(1, b.funcionVeces)
    }

    @Test fun elErrorDelInterruptorSeLimpiaTrasOtroInterruptorCorrecto() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true, "tareas" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        var fallar = true
        b.funcionResult = { clave, _, _ -> if (fallar && clave == "mapa") throw Supabase.SbError(-1, "Sin conexión") }
        vm.setFuncion("mapa", false)
        assertEquals("Sin conexión", vm.estado.errorInterruptores)
        assertEquals(true, vm.estado.funciones["mapa"])
        fallar = false
        vm.setFuncion("tareas", false)
        assertEquals("", vm.estado.errorInterruptores)
        assertEquals(false, vm.estado.funciones["tareas"])
    }

    @Test fun elErrorDelInterruptorSeLimpiaTrasActivarAAlguien() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        b.funcionResult = { _, _, _ -> throw Supabase.SbError(-1, "Sin conexión") }
        vm.setFuncion("mapa", false)
        assertEquals("Sin conexión", vm.estado.errorInterruptores)
        b.activoResult = { _, _ -> }
        vm.setActivo(ana, false)
        assertEquals("", vm.estado.errorInterruptores)
        assertTrue(vm.estado.mensaje.contains("Ana"))
    }

    @Test fun dobleToqueAlActivarSoloLlamaUnaVez() {
        val b = Falso()
        val puerta = CompletableDeferred<Unit>()
        b.activoResult = { _, _ -> puerta.await() }
        val vm = vm(b)
        vm.setActivo(ana, false)
        vm.setActivo(ana, true)
        assertEquals(1, b.activoVeces)
        puerta.complete(Unit)
        assertTrue(vm.estado.ocupadosActivo.isEmpty())
        assertTrue(vm.estado.mensaje.contains("Ana"))
    }

    @Test fun siFaltaLaRpcDeResetTambienSeBloqueanGenerarActivarYFunciones() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        assertTrue(vm.estado.funcionesListas)
        b.passwordResult = { throw Supabase.SbError(404, RESET_NO_DISPONIBLE, "PGRST202") }
        vm.resetPassword(ana)
        assertFalse(vm.estado.rpcDisponible)
        assertEquals(RESET_NO_DISPONIBLE, vm.estado.mensaje)
        assertFalse(vm.estado.reseteando)
        vm.rotarCodigo()
        vm.setActivo(ana, false)
        vm.setFuncion("mapa", false)
        vm.resetPassword(ana)
        assertEquals(0, b.rotarVeces)
        assertEquals(0, b.activoVeces)
        assertEquals(0, b.funcionVeces)
        assertEquals(1, b.resetVeces)
    }

    @Test fun siFaltaLaRpcAlGenerarTambienSeBloqueaElResto() {
        val b = Falso()
        b.funcionesResult = { mapOf("mapa" to true) }
        val vm = vm(b)
        vm.cargarFunciones(null)
        b.codigoResult = { throw Supabase.SbError(404, ADMIN_NO_DISPONIBLE, "PGRST202") }
        vm.rotarCodigo()
        assertFalse(vm.estado.rpcDisponible)
        assertEquals(ADMIN_NO_DISPONIBLE, vm.estado.mensaje)
        vm.setActivo(ana, true)
        vm.setFuncion("mapa", false)
        assertEquals(0, b.activoVeces)
        assertEquals(0, b.funcionVeces)
    }

    @Test fun rotarDemasiadoSeguidoNoDiceQueEspereUnosMinutos() {
        val b = Falso()
        b.codigoResult = { throw Supabase.SbError(400, "Demasiados intentos. Espera unos minutos.", "P0001") }
        val vm = vm(b)
        vm.rotarCodigo()
        assertEquals(AdminLogica.ROTACION_TARDA, vm.estado.mensaje)
        assertFalse(vm.estado.mensaje.lowercase().contains("unos minutos"))
        assertTrue(vm.estado.mensaje.contains("una hora"))
        assertTrue(vm.estado.rpcDisponible)
        assertNull(vm.estado.secreto)
    }
}

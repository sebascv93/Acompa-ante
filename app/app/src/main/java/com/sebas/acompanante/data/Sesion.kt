package com.sebas.acompanante.data

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.sebas.acompanante.net.Supabase

/**
 * Sesión de la cuenta familiar (Supabase Auth del proyecto compartido, esquema acompanante).
 * - Los tokens viven en EncryptedSharedPreferences (Keystore), nunca en claro ni en logs.
 * - «Mantener sesión» desmarcado: al arrancar la app de nuevo se borra la sesión y se pide entrar otra vez.
 * - Huella activada: la sesión se guarda, pero la app arranca BLOQUEADA y solo la abre la huella (BiometricPrompt, clase fuerte)
 *   o la contraseña. Los servicios en segundo plano siguen funcionando con la sesión guardada.
 */
object Sesion {
    enum class Estado { SIN_SESION, BLOQUEADA, ABIERTA }
    val estado = mutableStateOf(Estado.SIN_SESION)
    /** Sube tras un alta: Grupos se recarga (v3.2: con una invitación de grupo, el alta ya te mete en ese grupo). */
    val gruposVersion = androidx.compose.runtime.mutableIntStateOf(0)
    /** Tras un alta con invitación de grupo, la app se abre en la pestaña Grupos con un aviso de bienvenida. */
    val irAGrupos = mutableStateOf(false)

    fun despuesDeRegistro(codigo: String) {
        gruposVersion.intValue++
        if (com.sebas.acompanante.logic.Credenciales.pareceInvitacion(codigo)) irAGrupos.value = true
    }

    private fun hayTokens(s: Settings) = s.sbRefresh.isNotBlank() && s.cuentaId.isNotBlank()

    /** Se llama una vez por proceso (App.onCreate). */
    fun alArrancar(c: Context) {
        val s = Settings(c)
        estado.value = when {
            !hayTokens(s) -> Estado.SIN_SESION
            s.huellaActivada && Huella.disponible(c) -> Estado.BLOQUEADA
            !s.mantenerSesion -> { borrarTokens(s); Estado.SIN_SESION }
            else -> Estado.ABIERTA
        }
    }

    fun abrir(c: Context, sb: Supabase.SesionSb, usuario: String, nombre: String, mantener: Boolean) {
        val s = Settings(c)
        if (s.cuentaId.isNotBlank() && s.cuentaId != sb.userId) s.huellaActivada = false   // otra persona en este móvil
        s.sbAccess = sb.access; s.sbRefresh = sb.refresh; s.sbExpira = sb.expira
        s.cuentaId = sb.userId; s.cuentaUsuario = usuario; s.cuentaNombre = nombre.ifBlank { usuario }
        s.mantenerSesion = mantener
        estado.value = Estado.ABIERTA
    }

    fun desbloquear() { estado.value = Estado.ABIERTA }

    /** Cierra la sesión en el servidor (si hay red) y la borra del móvil. Llamar fuera del hilo principal. */
    fun cerrar(c: Context) {
        val s = Settings(c)
        if (s.sbAccess.isNotBlank()) Supabase.salir(s.sbAccess)
        borrarTokens(s); s.huellaActivada = false
        Huella.borrarClave()
        estado.value = Estado.SIN_SESION
    }

    private fun borrarTokens(s: Settings) { s.sbAccess = ""; s.sbRefresh = ""; s.sbExpira = 0 }
}

package com.sebas.acompanante.logic

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Decisiones de sesión sin Android ni red, para poder probarlas.
 *
 * - Al renovar, la marca debe_cambiar_password de la respuesta manda: si está puesta,
 *   el token nuevo se guarda pero no se entrega para trabajar.
 * - Con la marca ya puesta, el uso normal ni siquiera renueva: renovar sería seguir usando la sesión.
 * - Un SELECT con 0 filas no es una cuenta desactivada (la RLS también esconde lo que no es tuyo).
 *   Hay que confirmarlo con la RPC yo_activo(), que ya existe en el servidor (v3.3).
 */
object SesionGate {
    enum class Uso { NORMAL, CAMBIO_PASSWORD }
    enum class Vigilia { ACTIVA, DESACTIVADA, DESCONOCIDA }
    enum class AccionSelect { SEGUIR, CONFIRMAR_CON_YO_ACTIVO }

    data class Local(val access: String, val refresh: String, val expira: Long, val debeCambiarPassword: Boolean)

    /** Estado que hay que persistir. [renovada] distingue «acabamos de hablar con Auth». */
    data class Estado(val access: String, val refresh: String, val expira: Long, val debeCambiarPassword: Boolean, val renovada: Boolean)

    sealed class Siguiente {
        data class Usar(val access: String) : Siguiente()
        /** El access está a punto de caducar y hay refresh: hay que pedir una sesión nueva. */
        data object Renovar : Siguiente()
        /** Hay que cambiar la contraseña. No se usa la sesión (ni para renovarla). */
        data object Bloqueado : Siguiente()
        data object SinSesion : Siguiente()
    }

    sealed class TrasRenovar {
        /** Se puede usar [estado].access para esta llamada. */
        data class Permitido(val estado: Estado) : TrasRenovar()
        /** La sesión nueva trae la marca. Hay que guardar [estado] y no usar el access. */
        data class Bloqueado(val estado: Estado) : TrasRenovar()
    }

    const val MARGEN_MS = 60_000L
    /** Comprobación oportunista (cualquier uso de la sesión). */
    const val VIGILIA_MS = 60_000L
    /** Aunque se fuerce, no repetir la red si acabamos de comprobar. */
    const val REFRACCION_MS = 15_000L

    fun siguiente(local: Local, ahora: Long, uso: Uso, margenMs: Long = MARGEN_MS): Siguiente {
        if (local.access.isBlank()) return Siguiente.SinSesion
        if (local.debeCambiarPassword && uso != Uso.CAMBIO_PASSWORD) return Siguiente.Bloqueado
        if (ahora > local.expira - margenMs && local.refresh.isNotBlank()) return Siguiente.Renovar
        return Siguiente.Usar(local.access)
    }

    /**
     * Incorpora la sesión que devolvió Auth al renovar. [debeCambiarPassword] es el de ESA respuesta,
     * no el que hubiera guardado el móvil: si el administrador restableció la contraseña, aquí viene true.
     */
    fun trasRenovar(local: Local, access: String, refresh: String, expira: Long, debeCambiarPassword: Boolean, uso: Uso): TrasRenovar {
        val estado = Estado(
            access = access,
            refresh = refresh.ifBlank { local.refresh },
            expira = expira,
            debeCambiarPassword = debeCambiarPassword,
            renovada = true,
        )
        return if (estado.debeCambiarPassword && uso != Uso.CAMBIO_PASSWORD) TrasRenovar.Bloqueado(estado)
        else TrasRenovar.Permitido(estado)
    }

    /** Segundo plano, sincronización y avisos: sin access, en demo o con la contraseña pendiente, no hay sesión usable. */
    fun sesionUtilizable(access: String, debeCambiarPassword: Boolean, demo: Boolean = false) =
        access.isNotBlank() && !debeCambiarPassword && !demo

    fun tocaVigilar(ultimaMs: Long, ahora: Long, forzar: Boolean, intervaloMs: Long = VIGILIA_MS, refraccionMs: Long = REFRACCION_MS): Boolean {
        if (ultimaMs != 0L && ahora - ultimaMs < refraccionMs) return false
        if (forzar || ultimaMs == 0L) return true
        return ahora - ultimaMs >= intervaloMs
    }

    /** 0 filas obliga a preguntar yo_activo(); no cierra la sesión por sí solo. */
    fun accionTrasSelect(filas: Int) = if (filas == 0) AccionSelect.CONFIRMAR_CON_YO_ACTIVO else AccionSelect.SEGUIR

    /**
     * Un SELECT vacío no es la prueba: la misma RLS devuelve 0 filas si no hay datos.
     * [filas] no cambia el resultado. La prueba es [interpretarYoActivo] con yo_activo().
     */
    fun selectVacioEsDesactivacion(filas: Int) = filas.let { false }

    fun interpretarYoActivo(valor: Boolean?): Vigilia = when (valor) {
        true -> Vigilia.ACTIVA
        false -> Vigilia.DESACTIVADA
        null -> Vigilia.DESCONOCIDA
    }

    /** Cuerpo de yo_activo(): un boolean JSON, o el texto «true»/«false». Otra cosa es que no se sabe. */
    fun booleanoYoActivo(el: JsonElement): Boolean? {
        val p = el as? JsonPrimitive ?: return null
        return p.booleanOrNull ?: when (p.contentOrNull?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }
}

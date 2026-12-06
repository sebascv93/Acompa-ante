package com.sebas.acompanante.net

import com.sebas.acompanante.BuildConfig
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.AdminLogica
import com.sebas.acompanante.logic.SesionGate
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

/**
 * v2: cliente mínimo de Supabase (proyecto compartido «Hablamos», esquema «acompanante»).
 * - Cuentas: Supabase Auth (usuario + contraseña). El usuario se convierte en el correo interno <usuario>@acompanante.invalid.
 *   El registro exige el código de familia (lo comprueba un trigger en la base).
 * - Datos: funciones RPC del esquema acompanante (grupos, sitios, tareas, proximidad). RLS activado en todas las tablas.
 * HTTPS siempre. Los tokens de sesión se guardan cifrados (EncryptedSharedPreferences).
 */
object Supabase {
    private val base = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    const val DOMINIO = "acompanante.invalid"
    private val json = Json { ignoreUnknownKeys = true }

    /** [pg]: código de PostgREST/PostgreSQL si lo hay (p. ej. PGRST202 = la función no existe en el servidor). */
    class SbError(val code: Int, msg: String, val pg: String = "") : Exception(msg)

    const val CUENTA_DESACTIVADA = "Tu cuenta está desactivada. Habla con el administrador."
    /** v3.6: exigir_sesion_propia lanza «sesión cerrada» (P0001) si el session_id del JWT ya no está en auth.sessions. */
    const val SESION_CERRADA = "Tu sesión se ha cerrado. Vuelve a entrar."
    const val DEBE_CAMBIAR_PASSWORD = "Tienes que cambiar la contraseña antes de seguir."
    /** La app lo fija al arrancar. Recibe el aviso (cuenta desactivada o sesión cerrada) y cierra la sesión local. */
    @Volatile var alDesactivar: ((String) -> Unit)? = null
    /** La app lo fija al arrancar: la marca pasó a true (o a false) y la interfaz tiene que enterarse. */
    @Volatile var alDebeCambiarPassword: ((Boolean) -> Unit)? = null
    fun esDesactivada(e: Throwable) = e is SbError && e.message == CUENTA_DESACTIVADA
    fun esSesionCerrada(e: Throwable) = e is SbError && e.message == SESION_CERRADA
    /** Cualquiera de los dos: hay que dejar de usar la sesión (también en segundo plano). */
    fun esFinDeSesion(e: Throwable) = esDesactivada(e) || esSesionCerrada(e)
    fun esDebeCambiar(e: Throwable) = e is SbError && e.message == DEBE_CAMBIAR_PASSWORD
    internal fun cierraLaSesion(msg: String) = msg == CUENTA_DESACTIVADA || msg == SESION_CERRADA
    private val puerta = Any()
    @Volatile private var ultimaVigiliaMs = 0L

    fun correo(usuario: String) = usuario.trim().lowercase() + "@" + DOMINIO

    private fun req(method: String, ruta: String, body: JsonElement?, bearer: String?, perfil: String? = null, prefer: String? = null): JsonElement {
        val c = URL(base + ruta).openConnection() as HttpURLConnection
        try {
            // En Android, HttpURLConnection (OkHttp) admite PATCH; en la JVM de los tests no hace falta.
            c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 20000
            c.setRequestProperty("apikey", key)
            c.setRequestProperty("Authorization", "Bearer " + (bearer ?: key))
            c.setRequestProperty("Accept", "application/json")
            perfil?.let { c.setRequestProperty(if (method == "GET") "Accept-Profile" else "Content-Profile", it) }
            prefer?.let { c.setRequestProperty("Prefer", it) }
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val el = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: JsonNull
            if (code !in 200..299) {
                val msg = mensaje(el, code)
                // Cuenta desactivada o sesión revocada (v3.6, «sesión cerrada»): cualquier llamada cierra la sesión local. Un único sitio, también en segundo plano.
                if (cierraLaSesion(msg)) alDesactivar?.invoke(msg)
                throw SbError(code, msg, ((el as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull ?: "")
            }
            return el
        } catch (e: java.io.IOException) {
            throw SbError(-1, "Sin conexión con el servidor")
        } finally { c.disconnect() }
    }

    internal fun mensaje(el: JsonElement, code: Int): String {
        val o = el as? JsonObject
        val m = listOf("msg", "message", "error_description", "error").firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.contentOrNull } ?: "Error $code"
        return when {
            m.contains("codigo de familia", true) || m.contains("código de familia", true) || m.contains("invitación no válida", true) ->
                "El código de familia o la invitación no es válido, ha caducado o ya no le quedan usos."
            m.contains("Database error saving new user", true) ->
                "No se ha podido crear la cuenta. Revisa el código de familia o la invitación: puede haber caducado o no quedarle usos."
            m.contains("cuenta desactivada", true) -> CUENTA_DESACTIVADA
            m.contains("sesión cerrada", true) || m.contains("sesion cerrada", true) -> SESION_CERRADA
            m.contains("already registered", true) || m.contains("already been registered", true) -> "Ese usuario ya existe."
            m.contains("Invalid login", true) -> "Usuario o contraseña incorrectos."
            m.contains("different from the old", true) -> "La contraseña nueva tiene que ser distinta de la actual."
            m.contains("Password should", true) -> "La contraseña debe tener al menos 6 caracteres."
            m.contains("clave no válida", true) -> "La clave del grupo no es válida."
            m.contains("demasiados intentos", true) -> "Demasiados intentos. Espera unos minutos."
            // v3.3 (administrador general)
            m.contains("solo el administrador general", true) -> "Solo el administrador general puede hacer eso."
            m.contains("función no válida", true) || m.contains("funcion no valida", true) -> "Esa función no existe en el servidor."
            m.contains("último administrador", true) || m.contains("ultimo administrador", true) -> "No se puede desactivar al último administrador general."
            m.contains("desactivarte", true) -> "No puedes desactivar tu propia cuenta."
            m.contains("usuario no válido", true) -> "Ese usuario ya no existe o no tiene cuenta de Acompañante."
            m.contains("solo el administrador", true) -> "Solo el administrador del grupo puede hacer eso."
            m.contains("no existe ese usuario", true) -> "No existe ningún usuario con ese nombre."
            // cambiar_sitio_tarea (v3.1)
            m.contains("no autorizado", true) -> "Solo quien creó la tarea puede cambiarle el sitio."
            m.contains("sitio no válido", true) -> "Ese sitio no es tuyo o ya no existe. Elige otro."
            m.contains("no puedes reabrir una tarea cancelada", true) -> "Esa tarea está cancelada y no se puede reabrir."
            m.contains("la tarea está cancelada", true) -> "Esa tarea está cancelada y no se puede cambiar."
            m.contains("clave caducada", true) -> "Esa clave ha caducado. Pide una nueva al administrador del grupo."
            m.contains("clave sin usos", true) -> "Esa clave ya se ha usado todas las veces. Pide una nueva."
            m.contains("único administrador", true) -> "Eres el único administrador: pasa el papel de admin a otro miembro antes de salir."
            m.contains("no queda nadie más", true) -> "No queda nadie más en el grupo: bórralo en lugar de salir."
            m.contains("invitación ya resuelta", true) -> "Esa invitación ya estaba resuelta."
            m.contains("no puedes crear una tarea a nombre de otro", true) -> "No puedes crear una tarea a nombre de otra persona."
            m.contains("demasiados mensajes", true) -> "Has escrito muchos mensajes seguidos. Espera unos minutos y vuelve a probar."
            m.contains("texto no válido", true) -> "El texto está vacío o es demasiado largo (máximo 2000 caracteres)."
            m.contains("propuesta no encontrada", true) -> "Esa propuesta ya no existe."
            m.contains("propuesta ya resuelta", true) -> "Esa propuesta ya estaba resuelta."
            m.contains("demasiadas tareas para esa persona", true) -> "Ya le has mandado muchas tareas hoy a esa persona."
            m.contains("demasiadas tareas pendientes", true) -> "Tienes demasiadas tareas pendientes (máximo 500)."
            m.contains("demasiadas tareas", true) -> "Has creado muchas tareas seguidas. Espera un poco."
            m.contains("hay que aceptar los terminos", true) -> "Tienes que aceptar los términos para crear la cuenta."
            m.contains("JWT expired", true) -> "Tu sesión ha caducado. Vuelve a entrar."
            else -> m
        }
    }

    data class SesionSb(val access: String, val refresh: String, val userId: String, val expira: Long, val debeCambiarPassword: Boolean = false)

    private fun sesionDe(el: JsonElement): SesionSb {
        val o = el as? JsonObject ?: throw SbError(-2, "Respuesta no válida del servidor")
        val u = o["user"] as? JsonObject
        val acc = (o["access_token"] as? JsonPrimitive)?.contentOrNull
            ?: throw SbError(-2, "La cuenta se ha creado pero falta confirmarla. Pide al administrador de la familia que la active. Si usaste una invitación, entrarás en su grupo al confirmarla.")
        return SesionSb(acc, o["refresh_token"]?.jsonPrimitive?.contentOrNull ?: "",
            u?.get("id")?.jsonPrimitive?.contentOrNull ?: "", System.currentTimeMillis() + ((o["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000,
            com.sebas.acompanante.logic.AdminLogica.debeCambiarPassword(u))
    }

    /**
     * Alta. v3.4: además de lo de siempre, manda el consentimiento de términos. Sin acepta_terminos la v3.4 del servidor
     * responde «hay que aceptar los terminos» y no crea la cuenta; por eso el registro de la app exige marcar la casilla.
     */
    fun registro(usuario: String, password: String, codigoFamilia: String, nombre: String,
                 terminosVersion: String, fechaIso: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/signup", buildJsonObject {
            put("email", correo(usuario)); put("password", password)
            putJsonObject("data") {
                put("app", "acompanante"); put("usuario", usuario.trim().lowercase()); put("nombre", nombre); put("codigo_familia", codigoFamilia)
                put("acepta_terminos", "1"); put("terminos_version", terminosVersion)
                putJsonObject("consentimiento_terminos") { put("version", terminosVersion); put("fecha", fechaIso) }
            }
        }, null))

    fun login(usuario: String, password: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=password", buildJsonObject { put("email", correo(usuario)); put("password", password) }, null))

    fun refrescar(refresh: String): SesionSb =
        sesionDe(req("POST", "/auth/v1/token?grant_type=refresh_token", buildJsonObject { put("refresh_token", refresh) }, null))

    /** Cambio de contraseña propio (Auth PUT /auth/v1/user); borra la marca debe_cambiar_password de la metadata. Único uso de la sesión mientras la marca está puesta. */
    fun cambiarPassword(s: Settings, nueva: String) {
        val tok = tokenValido(s, SesionGate.Uso.CAMBIO_PASSWORD, vigilar = false)
        req("PUT", "/auth/v1/user", buildJsonObject { put("password", nueva); putJsonObject("data") { put("debe_cambiar_password", false) } }, tok)
    }

    fun salir(access: String) { runCatching { req("POST", "/auth/v1/logout", buildJsonObject { }, access) } }

    /** Llama a una función del esquema acompanante con la sesión del usuario. */
    fun rpc(s: Settings, funcion: String, args: JsonObject = buildJsonObject { }): JsonElement {
        val tok = tokenValido(s)
        return req("POST", "/rest/v1/rpc/$funcion", args, tok, "acompanante")
    }

    /**
     * Access token vigente. Si toca renovar, copia debe_cambiar_password de la respuesta:
     * con la marca puesta no devuelve el token (salvo [SesionGate.Uso.CAMBIO_PASSWORD]).
     * Con la marca ya guardada ni renueva: renovar sería seguir usando la sesión.
     */
    fun tokenValido(s: Settings, uso: SesionGate.Uso = SesionGate.Uso.NORMAL, vigilar: Boolean = true): String {
        val access = synchronized(puerta) {
            val ahora = System.currentTimeMillis()
            val local = SesionGate.Local(s.sbAccess, s.sbRefresh, s.sbExpira, s.debeCambiarPassword)
            when (val sig = SesionGate.siguiente(local, ahora, uso)) {
                SesionGate.Siguiente.SinSesion -> throw SbError(401, "Inicia sesión")
                SesionGate.Siguiente.Bloqueado -> throw SbError(403, DEBE_CAMBIAR_PASSWORD)
                is SesionGate.Siguiente.Usar -> sig.access
                SesionGate.Siguiente.Renovar -> {
                    val n = refrescar(local.refresh)
                    when (val t = SesionGate.trasRenovar(local, n.access, n.refresh, n.expira, n.debeCambiarPassword, uso)) {
                        is SesionGate.TrasRenovar.Bloqueado -> { aplicar(s, t.estado); throw SbError(403, DEBE_CAMBIAR_PASSWORD) }
                        is SesionGate.TrasRenovar.Permitido -> { aplicar(s, t.estado); t.estado.access }
                    }
                }
            }
        }
        if (vigilar && uso == SesionGate.Uso.NORMAL) vigilarCon(s, access, forzar = false)
        return access
    }

    /** Sincronización, cercanía, avisos y el latido: false si no hay que tocar la red de la cuenta. */
    fun sesionUtilizable(s: Settings) = SesionGate.sesionUtilizable(s.sbAccess, s.debeCambiarPassword, s.asistenteDemo)

    /**
     * Comprueba la marca de contraseña (GET /auth/v1/user) y yo_activo().
     * false: no hay sesión usable, o la cuenta quedó desactivada (y ya se cerró).
     * Si yo_activo aún no está en el servidor, no cierra la sesión.
     */
    fun vigilarCuenta(s: Settings, forzar: Boolean = false): Boolean {
        if (!sesionUtilizable(s)) return false
        val tok = try { tokenValido(s, vigilar = false) }
            catch (e: SbError) { return !(esDebeCambiar(e) || esFinDeSesion(e) || e.code == 401) }
        return try { vigilarCon(s, tok, forzar); true }
            catch (e: SbError) { !(esFinDeSesion(e) || esDebeCambiar(e)) }
    }

    /** Perfil propio (usuario y nombre). Si la RLS devuelve 0 filas, se confirma con yo_activo antes de darlo por vacío. */
    fun miPerfil(s: Settings): Pair<String, String>? {
        val el = get(s, "/rest/v1/perfiles?select=usuario,nombre&id=eq.${s.cuentaId}")
        val o = (el as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        return (o["usuario"]?.jsonPrimitive?.contentOrNull ?: "") to (o["nombre"]?.jsonPrimitive?.contentOrNull ?: "")
    }

    // ---- acceso genérico (columnas siempre explícitas en los SELECT) ----
    fun get(s: Settings, ruta: String): JsonElement {
        val tok = tokenValido(s)
        val el = req("GET", ruta, null, tok, "acompanante")
        if (el is JsonArray && SesionGate.accionTrasSelect(el.size) == SesionGate.AccionSelect.CONFIRMAR_CON_YO_ACTIVO) {
            try { vigilarCon(s, tok, forzar = true) }
            catch (e: SbError) { if (esFinDeSesion(e) || esDebeCambiar(e)) throw e }
        }
        return el
    }

    private fun aplicar(s: Settings, e: SesionGate.Estado) {
        s.sbAccess = e.access; s.sbRefresh = e.refresh; s.sbExpira = e.expira
        if (s.debeCambiarPassword != e.debeCambiarPassword) {
            s.debeCambiarPassword = e.debeCambiarPassword
            alDebeCambiarPassword?.invoke(e.debeCambiarPassword)
        }
    }

    /** Marca leída de GET /auth/v1/user. null si no viene la clave o no hubo red. */
    private fun leerMarca(token: String): Boolean? = try {
        val el = req("GET", "/auth/v1/user", null, token)
        AdminLogica.marcaDebeCambiarPassword(el as? JsonObject)
    } catch (e: SbError) {
        if (e.code == -1) null else throw e
    }

    /** RPC yo_activo() (v3.3, ya concedida a authenticated). No crea nada en el servidor. */
    private fun consultarYoActivo(token: String): SesionGate.Vigilia = try {
        val el = req("POST", "/rest/v1/rpc/yo_activo", buildJsonObject { }, token, "acompanante")
        SesionGate.interpretarYoActivo(SesionGate.booleanoYoActivo(el))
    } catch (e: SbError) {
        when {
            faltaFuncion(e) -> SesionGate.Vigilia.DESCONOCIDA
            esDesactivada(e) -> SesionGate.Vigilia.DESACTIVADA
            else -> throw e
        }
    }

    private fun vigilarCon(s: Settings, token: String, forzar: Boolean) {
        val ahora = System.currentTimeMillis()
        if (!SesionGate.tocaVigilar(ultimaVigiliaMs, ahora, forzar)) return
        try {
            if (leerMarca(token) == true) {
                if (!s.debeCambiarPassword) { s.debeCambiarPassword = true; alDebeCambiarPassword?.invoke(true) }
                throw SbError(403, DEBE_CAMBIAR_PASSWORD)
            }
            when (consultarYoActivo(token)) {
                SesionGate.Vigilia.ACTIVA, SesionGate.Vigilia.DESCONOCIDA -> ultimaVigiliaMs = ahora
                SesionGate.Vigilia.DESACTIVADA -> { ultimaVigiliaMs = 0L; alDesactivar?.invoke(CUENTA_DESACTIVADA); throw SbError(403, CUENTA_DESACTIVADA) }
            }
        } catch (e: SbError) {
            if (esFinDeSesion(e) || esDebeCambiar(e)) throw e
            if (e.code == -1 || !forzar) return
            throw e
        }
    }

    fun actualizar(s: Settings, ruta: String, cambios: JsonObject) { req("PATCH", ruta, cambios, tokenValido(s), "acompanante", "return=minimal") }
    fun borrar(s: Settings, ruta: String) { req("DELETE", ruta, null, tokenValido(s), "acompanante", "return=minimal") }

    /** La función RPC no está instalada en el servidor (migración aún sin aplicar). */
    fun faltaFuncion(e: Throwable) = e is SbError && (e.pg == "PGRST202" || e.pg == "42883" || (e.code == 404 && e.pg.isBlank()))
    /** La tabla no existe o no está expuesta todavía. */
    fun faltaTabla(e: Throwable) = e is SbError && (e.pg == "PGRST205" || e.pg == "42P01" || e.pg == "PGRST106")

    // ---- tareas en la nube (por cuenta) ----
    // v3: authenticated no tiene SELECT sobre tareas.sitio_id; se lee por la vista tareas_visibles
    // (sitio_id va a null en relaciones de grupo). Sin v3 aún, la tabla de v2 con columnas explícitas.
    const val COLUMNAS_TAREA = "id,duenyo,texto,estado,sitio_id,asignado_a,grupo_id,origen,creado"
    fun tareasListar(s: Settings): JsonArray {
        try { return get(s, "/rest/v1/tareas_visibles?select=$COLUMNAS_TAREA&order=creado.desc&limit=500") as? JsonArray ?: JsonArray(emptyList()) }
        catch (e: SbError) { if (!faltaTabla(e)) throw e }
        return get(s, "/rest/v1/tareas?select=$COLUMNAS_TAREA&order=creado.desc&limit=500") as? JsonArray ?: JsonArray(emptyList())
    }
}

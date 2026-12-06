package com.sebas.acompanante.net

import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.AdminLogica
import com.sebas.acompanante.logic.UsuarioAdmin
import kotlinx.serialization.json.*

const val ADMIN_NO_DISPONIBLE = "La administración general no está disponible todavía en el servidor."
const val RESET_NO_DISPONIBLE = "Restablecer la contraseña no está disponible todavía."

/** Panel del administrador general (contrato v3.3; SQL en el PR del bot). Todo va por RPC del esquema acompanante. */
interface AdminBackend {
    /** es_superadmin(): falso si la función aún no existe en el servidor. */
    suspend fun esSuperadmin(): Boolean
    /** Devuelve el código nuevo en claro; el servidor solo guarda su hash. Se reutiliza hasta rotarlo. */
    suspend fun rotarCodigoFamilia(): String
    suspend fun usuarios(): List<UsuarioAdmin>
    suspend fun setActivo(usuario: String, activo: Boolean)
    /** Devuelve la contraseña temporal en claro en esta respuesta; el servidor no la vuelve a enseñar. PROVISIONAL: puede no existir. */
    suspend fun resetPassword(usuario: String): String
    /** usuario = null → valores globales. */
    suspend fun funciones(usuario: String?): Map<String, Boolean>
    suspend fun setFuncion(clave: String, usuario: String?, activa: Boolean)
}

/** [rpc] se inyecta para poder probar sin red. Cada llamada traduce PGRST202/404 a «no disponible todavía». */
class AdminSupabase(private val rpc: (String, JsonObject) -> JsonElement) : AdminBackend {
    constructor(s: Settings) : this({ f, a -> Supabase.rpc(s, f, a) })

    private fun <T> llamar(que: String, f: String, a: JsonObject = buildJsonObject { }, leer: (JsonElement) -> T): T = try { leer(rpc(f, a)) }
        catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e)) throw Supabase.SbError(404, que, "PGRST202") else throw e }

    override suspend fun esSuperadmin() = try { AdminLogica.esSuperadmin(rpc("es_superadmin", buildJsonObject { })) }
        catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e)) false else throw e }

    override suspend fun rotarCodigoFamilia() = llamar(ADMIN_NO_DISPONIBLE, "admin_rotar_codigo_familia") {
        AdminLogica.textoSecreto(it) ?: throw Supabase.SbError(-2, "Respuesta no válida del servidor") }
    override suspend fun usuarios() = llamar(ADMIN_NO_DISPONIBLE, "admin_usuarios") { AdminLogica.usuarios(it) }
    override suspend fun setActivo(usuario: String, activo: Boolean) = llamar(ADMIN_NO_DISPONIBLE, "admin_set_activo",
        buildJsonObject { put("p_usuario", usuario); put("p_activo", activo) }) { }
    override suspend fun resetPassword(usuario: String) = llamar(RESET_NO_DISPONIBLE, "admin_reset_password", buildJsonObject { put("p_usuario", usuario) }) {
        AdminLogica.textoSecreto(it) ?: throw Supabase.SbError(-2, "Respuesta no válida del servidor") }
    override suspend fun funciones(usuario: String?) = llamar(ADMIN_NO_DISPONIBLE, "admin_funciones", buildJsonObject { put("p_usuario", usuario) }) { AdminLogica.funciones(it) }
    override suspend fun setFuncion(clave: String, usuario: String?, activa: Boolean) = llamar(ADMIN_NO_DISPONIBLE, "admin_set_funcion",
        buildJsonObject { put("p_clave", clave); put("p_usuario", usuario); put("p_activa", activa) }) { }
}

/** ¿Es el error de «aún no está en el servidor»? (para desactivar botones). */
fun Throwable.esNoDisponible() = this is Supabase.SbError && pg == "PGRST202"

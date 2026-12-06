package com.sebas.acompanante.net

import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import kotlinx.serialization.json.*
import java.time.Instant

/** Error de función aún no instalada en el servidor (grupos v3 del PR #2 sin aplicar). */
class NoEnServidor(que: String) : Exception("$que necesita la actualización de grupos del servidor, que aún no está aplicada.")

data class ClaveInvitacion(val clave: String, val caduca: Instant?, val usos: Int?)

interface GruposBackend {
    fun misGrupos(): List<Grupo>
    fun crear(nombre: String, tipo: String): Pair<String, String>
    fun unirse(clave: String): String
    fun anadirMiembro(grupo: String, usuario: String)
    fun quitarMiembro(grupo: String, usuarioId: String)
    fun salir(grupo: String)
    fun transferirAdmin(grupo: String, usuarioId: String)
    fun borrar(grupo: String)
    fun compartir(grupo: String, activo: Boolean)
    fun fijarSoloConTareas(grupo: String, soloConTareas: Boolean)
    fun misTareas(): List<TareaRemota>
    fun actualizarUbicacion(lat: Double, lon: Double)
    fun misAvisos(desde: String?): List<AvisoCerca>
}

/** Claves con caducidad y usos (rotar_clave) e invitaciones que la persona acepta o rechaza (PR #2, revisión f77c429). */
interface InvitacionesBackend {
    /** Caducidad entre 24 y 72 h; usos entre 1 y 100. */
    fun nuevaClave(grupo: String, horas: Int = 48, usos: Int = 10): ClaveInvitacion
    fun misInvitaciones(): List<Invitacion>
    fun aceptar(id: String)
    fun rechazar(id: String)
}

class GruposSupabase(private val s: Settings) : GruposBackend {
    private fun rpc(f: String, a: JsonObject = buildJsonObject { }) = Supabase.rpc(s, f, a)
    private inline fun <T> v3(que: String, b: () -> T): T = try { b() } catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e)) throw NoEnServidor(que) else throw e }

    override fun misGrupos() = GruposLogica.gruposDe(rpc("mis_grupos"))
    override fun crear(nombre: String, tipo: String): Pair<String, String> {
        val o = rpc("crear_grupo", buildJsonObject { put("p_nombre", nombre.trim()); put("p_tipo", tipo) }).jsonObject
        return o["id"]!!.jsonPrimitive.content to o["clave"]!!.jsonPrimitive.content
    }
    override fun unirse(clave: String) = rpc("unirse_grupo", buildJsonObject { put("p_clave", GruposLogica.normalizarClave(clave)) }).jsonObject["nombre"]?.jsonPrimitive?.contentOrNull ?: ""
    /** Con grupos v3 esto crea una invitación (la persona la acepta en su móvil). */
    override fun anadirMiembro(grupo: String, usuario: String) { rpc("anadir_miembro", buildJsonObject { put("p_grupo", grupo); put("p_usuario", usuario.trim().lowercase()) }) }
    override fun quitarMiembro(grupo: String, usuarioId: String) { rpc("quitar_miembro", buildJsonObject { put("p_grupo", grupo); put("p_usuario_id", usuarioId) }) }
    override fun salir(grupo: String) {
        try { rpc("salir_grupo", buildJsonObject { put("p_grupo", grupo) }) }
        catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e)) quitarMiembro(grupo, s.cuentaId) else throw e }
    }
    override fun transferirAdmin(grupo: String, usuarioId: String) { v3("Pasar el papel de admin") { rpc("transferir_admin", buildJsonObject { put("p_grupo", grupo); put("p_usuario", usuarioId) }) } }
    override fun borrar(grupo: String) { v3("Borrar un grupo") { rpc("borrar_grupo", buildJsonObject { put("p_grupo", grupo) }) } }
    override fun compartir(grupo: String, activo: Boolean) {
        rpc("compartir_ubicacion", buildJsonObject { put("p_grupo", grupo); put("p_activo", activo) })
        if (!activo) runCatching { if (misGrupos().none { it.comparto }) rpc("dejar_de_compartir") }
    }
    /** v3.4: ya no hay «invisible». Solo cambia solo_con_tareas (qué ven otros miembros); p_hasta va siempre null. */
    override fun fijarSoloConTareas(grupo: String, soloConTareas: Boolean) {
        try { rpc("fijar_visibilidad", buildJsonObject { put("p_grupo", grupo); put("p_hasta", JsonNull); put("p_solo_con_tareas", soloConTareas) }) }
        catch (e: Supabase.SbError) { if (!Supabase.faltaFuncion(e)) throw e }
    }
    override fun misTareas(): List<TareaRemota> = try { GruposLogica.tareasDe(rpc("mis_tareas"), s.cuentaId) } catch (e: Supabase.SbError) {
        if (!Supabase.faltaFuncion(e)) throw e
        GruposLogica.tareasDe(Supabase.tareasListar(s), s.cuentaId)
    }
    override fun actualizarUbicacion(lat: Double, lon: Double) { rpc("actualizar_ubicacion", buildJsonObject { put("p_lat", lat); put("p_lon", lon) }) }
    override fun misAvisos(desde: String?) = GruposLogica.avisosDe(rpc("mis_avisos", buildJsonObject { put("p_desde", desde) }))
}

/** rotar_clave por defecto; si aún no está en el servidor, regenerar_clave de v2 (clave fija, sin caducidad). */
class InvitacionesSupabase(private val s: Settings) : InvitacionesBackend {
    override fun nuevaClave(grupo: String, horas: Int, usos: Int): ClaveInvitacion {
        val h = horas.coerceIn(24, 72); val u = usos.coerceIn(1, 100)
        return try {
            val clave = Supabase.rpc(s, "rotar_clave", buildJsonObject { put("p_grupo", grupo); put("p_horas", h); put("p_usos", u) }).jsonPrimitive.content
            ClaveInvitacion(clave, Instant.now().plusSeconds(h * 3600L), u)
        } catch (e: Supabase.SbError) {
            if (!Supabase.faltaFuncion(e)) throw e
            ClaveInvitacion(Supabase.rpc(s, "regenerar_clave", buildJsonObject { put("p_grupo", grupo) }).jsonPrimitive.content, null, null)
        }
    }
    override fun misInvitaciones(): List<Invitacion> = try { GruposLogica.invitacionesDe(Supabase.rpc(s, "mis_invitaciones")) }
        catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e)) emptyList() else throw e }
    override fun aceptar(id: String) { Supabase.rpc(s, "aceptar_invitacion", buildJsonObject { put("p_invitacion", id) }) }
    override fun rechazar(id: String) { Supabase.rpc(s, "rechazar_invitacion", buildJsonObject { put("p_invitacion", id) }) }
}

/** Grupos de demostración / capturas (en memoria). */
class GruposFalsos(private val yo: String = "yo") : GruposBackend, InvitacionesBackend {
    val grupos = mutableListOf<Grupo>()
    private var n = 0
    override fun misGrupos() = grupos.toList()
    override fun crear(nombre: String, tipo: String): Pair<String, String> {
        n++; val id = "g$n"
        grupos += Grupo(id, nombre, tipo, 300, "admin", false, true, listOf(Miembro(yo, "yo", "Yo", "admin")))
        return id to "ABCD-EF$n"
    }
    override fun unirse(clave: String): String = throw Supabase.SbError(400, "La clave del grupo no es válida.")
    override fun anadirMiembro(grupo: String, usuario: String) = upd(grupo) { it.copy(miembros = it.miembros + Miembro("u${it.miembros.size}", usuario, usuario.replaceFirstChar { c -> c.uppercase() }, "miembro")) }
    override fun quitarMiembro(grupo: String, usuarioId: String) = upd(grupo) { it.copy(miembros = it.miembros.filter { m -> m.id != usuarioId }) }
    override fun salir(grupo: String) { grupos.removeAll { it.id == grupo } }
    override fun transferirAdmin(grupo: String, usuarioId: String) = upd(grupo) { g -> g.copy(miRol = "miembro", miembros = g.miembros.map { m -> m.copy(rol = if (m.id == usuarioId) "admin" else if (m.id == yo) "miembro" else m.rol) }) }
    override fun borrar(grupo: String) { grupos.removeAll { it.id == grupo } }
    override fun compartir(grupo: String, activo: Boolean) = upd(grupo) { it.copy(comparto = activo) }
    override fun fijarSoloConTareas(grupo: String, soloConTareas: Boolean) = upd(grupo) { it.copy(soloConTareas = soloConTareas) }
    override fun misTareas() = emptyList<TareaRemota>()
    override fun actualizarUbicacion(lat: Double, lon: Double) {}
    override fun misAvisos(desde: String?) = emptyList<AvisoCerca>()
    val invitaciones = mutableListOf<Invitacion>()
    override fun nuevaClave(grupo: String, horas: Int, usos: Int) = ClaveInvitacion("WXYZ-12", Instant.now().plusSeconds(horas * 3600L), usos)
    override fun misInvitaciones() = invitaciones.toList()
    override fun aceptar(id: String) { invitaciones.removeAll { it.id == id } }
    override fun rechazar(id: String) { invitaciones.removeAll { it.id == id } }
    private fun upd(id: String, f: (Grupo) -> Grupo) { val i = grupos.indexOfFirst { it.id == id }; if (i >= 0) grupos[i] = f(grupos[i]) }
}

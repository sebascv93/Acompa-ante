package com.sebas.acompanante.net

import android.content.Context
import com.sebas.acompanante.alarma.Alarmas
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/**
 * Cliente de supervisión honesta (v3.4 del bot). Dos partes:
 *  - Lectura del maestro (es_superadmin, maestro_resumen, maestro_usuario) y del propio usuario (mi_supervision, mi_consentimiento).
 *  - Subida del PROPIO usuario para que el panel tenga datos: reportar_ubicacion, sync_alarmas, registrar_alerta.
 * TODO va detrás del fallback PGRST202/404: si la migración aún no está aplicada, las lecturas devuelven null/vacío
 * (la UI muestra «no disponible todavía») y las subidas no hacen nada. Nunca lanza hacia la UI ni rompe el flujo.
 * El consentimiento es obligatorio para subir: el servidor rechaza con «hay que aceptar los terminos» si no está vigente.
 */
class SupervisionApi(private val s: Settings) {
    private fun rpc(f: String, a: JsonObject = buildJsonObject { }) = Supabase.rpc(s, f, a)
    private inline fun <T> siExiste(porDefecto: T, b: () -> T): T =
        try { b() } catch (e: Supabase.SbError) { if (Supabase.faltaFuncion(e) || Supabase.faltaTabla(e)) porDefecto else throw e }

    fun esSuperadmin(): Boolean = siExiste(false) { (rpc("es_superadmin") as? JsonPrimitive)?.booleanOrNull ?: false }

    fun resumen(): List<ResumenUsuario>? = siExiste(null) { MaestroLogica.resumen(rpc("maestro_resumen")) }
    fun usuario(id: String): FichaUsuario? = siExiste(null) { MaestroLogica.ficha(rpc("maestro_usuario", buildJsonObject { put("p_usuario", id) })) }

    fun miConsentimiento(): Consentimiento? = siExiste(null) { MaestroLogica.consentimiento(rpc("mi_consentimiento")) }
    fun miSupervision(): Supervisado? = siExiste(null) { MaestroLogica.supervision(rpc("mi_supervision")) }

    /** Usuarios ya existentes (alta previa a los términos): aceptar la versión vigente. */
    fun aceptarTerminos(version: String = Terminos.VERSION) { siExiste(Unit) { rpc("aceptar_terminos", buildJsonObject { put("p_version", version) }); Unit } }

    // ---- subidas del propio usuario (requieren consentimiento vigente en el servidor) ----
    fun reportarUbicacion(lat: Double, lon: Double, precision: Float) {
        siExiste(Unit) { rpc("reportar_ubicacion", buildJsonObject { put("p_lat", lat); put("p_lon", lon); put("p_precision", precision) }); Unit }
    }
    fun syncAlarmas(alarmas: List<AlarmaEspejo>) {
        siExiste(Unit) { rpc("sync_alarmas", buildJsonObject { put("p", MaestroLogica.alarmasAJson(alarmas)) }); Unit }
    }
    fun registrarAlerta(tipo: String, datos: JsonObject = buildJsonObject { }) {
        siExiste(Unit) { rpc("registrar_alerta", buildJsonObject { put("p_tipo", tipo); put("p_datos", datos) }); Unit }
    }
}

/**
 * Enganches de subida en segundo plano. Nunca lanzan: tragan cualquier error (incluido PGRST202/404 y «hay que aceptar
 * los terminos» si el usuario aún no ha aceptado). Sin sesión usable (sin token, demostración o contraseña pendiente), no hacen nada.
 */
object Supervisor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun api(c: Context): SupervisionApi? {
        val s = Settings(c)
        if (!Supabase.sesionUtilizable(s)) return null
        return SupervisionApi(s)
    }

    private fun espejoAlarmas(c: Context): List<AlarmaEspejo> = Alarmas.lista(c).map {
        AlarmaEspejo(it.hora, it.minuto, it.etiqueta, it.dias, it.activa)
    }

    fun reportarUbicacion(c: Context, lat: Double, lon: Double, precision: Float) {
        scope.launch { runCatching { api(c)?.reportarUbicacion(lat, lon, precision) } }
    }
    fun sincronizarAlarmas(c: Context) {
        scope.launch { runCatching { api(c)?.syncAlarmas(espejoAlarmas(c)) } }
    }
    fun alerta(c: Context, tipo: String, datos: JsonObject = buildJsonObject { }) {
        scope.launch { runCatching { api(c)?.registrarAlerta(tipo, datos) } }
    }
}

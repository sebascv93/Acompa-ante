package com.sebas.acompanante.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.sebas.acompanante.BuildConfig
import java.security.SecureRandom

/**
 * Almacén cifrado en reposo (clave maestra en el Android Keystore):
 * token del dispositivo, clave de firma, cursor, cola de WhatsApp pendiente y la clave de la base de datos.
 */
object Secure {
    @Volatile private var p: SharedPreferences? = null
    fun prefs(c: Context): SharedPreferences = p ?: synchronized(this) {
        p ?: EncryptedSharedPreferences.create(
            c.applicationContext, "secure_v1",
            MasterKey.Builder(c.applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        ).also { p = it }
    }

    /** Passphrase aleatoria de 32 bytes para SQLCipher; se crea una vez y vive cifrada con el Keystore. */
    fun dbKey(c: Context): ByteArray {
        val sp = prefs(c)
        sp.getString("dbkey", null)?.let { return android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }
        val k = ByteArray(32).also { SecureRandom().nextBytes(it) }
        sp.edit().putString("dbkey", android.util.Base64.encodeToString(k, android.util.Base64.NO_WRAP)).apply()
        return k
    }
}

/** Ajustes. La URL del canal NO es editable: va fija en BuildConfig. */
class Settings(c: Context) {
    private val ctx = c.applicationContext
    private val s get() = Secure.prefs(ctx)
    private val plain = ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE) // solo cosas no sensibles

    val channelUrl: String get() = BuildConfig.CHANNEL_URL.trimEnd('/')
    var deviceId: String get() = s.getString("dev", "") ?: ""; set(v) = s.edit().putString("dev", v).apply()
    var deviceToken: String get() = s.getString("token", "") ?: ""; set(v) = s.edit().putString("token", v).apply()
    var signKey: String get() = s.getString("clave", "") ?: ""; set(v) = s.edit().putString("clave", v).apply()
    var cursor: String get() = s.getString("cursor", "0") ?: "0"; set(v) = s.edit().putString("cursor", v).apply()
    var versionCache: Int get() = s.getInt("vcache", 0); set(v) = s.edit().putInt("vcache", v).apply()
    val paired get() = deviceId.isNotBlank() && deviceToken.isNotBlank()
    fun unpair() = s.edit().remove("dev").remove("token").remove("clave").remove("cursor").apply()

    // Estado de conducción (no sensible).
    var inVehicle: Boolean get() = plain.getBoolean("inVehicle", false); set(v) = plain.edit().putBoolean("inVehicle", v).apply()
    var movingSince: Long get() = plain.getLong("movingSince", 0); set(v) = plain.edit().putLong("movingSince", v).apply()
    fun lastAlert(id: String) = plain.getLong("alert_$id", 0)
    fun markAlert(id: String, t: Long) = plain.edit().putLong("alert_$id", t).apply()

    // Horas silenciosas: solo notificación, sin voz.
    var quietOn: Boolean get() = plain.getBoolean("quietOn", true); set(v) = plain.edit().putBoolean("quietOn", v).apply()
    var quietStart: Int get() = plain.getInt("quietStart", 22 * 60); set(v) = plain.edit().putInt("quietStart", v).apply()
    var quietEnd: Int get() = plain.getInt("quietEnd", 8 * 60); set(v) = plain.edit().putInt("quietEnd", v).apply()
    /** Interruptor de Ajustes: preguntar destino por voz conduciendo (manos libres). ENCENDIDO por defecto (decisión de Sebas). WhatsApp NUNCA en coche. */
    var handsFree: Boolean get() = plain.getBoolean("handsFree", true); set(v) = plain.edit().putBoolean("handsFree", v).apply()
    /** B7: mostrar el texto de la tarea en el widget con la pantalla bloqueada. Oculto por defecto. */
    var widgetTareaEnBloqueo: Boolean get() = plain.getBoolean("widgetTareaEnBloqueo", false); set(v) = plain.edit().putBoolean("widgetTareaEnBloqueo", v).apply()
    var serviceOn: Boolean get() = plain.getBoolean("serviceOn", false); set(v) = plain.edit().putBoolean("serviceOn", v).apply()
    var lastSync: Long get() = plain.getLong("lastSync", 0); set(v) = plain.edit().putLong("lastSync", v).apply()
    var lastChannelOk: Boolean get() = plain.getBoolean("chOk", true); set(v) = plain.edit().putBoolean("chOk", v).apply()

    // Acciones ejecutadas (idempotencia local, §4) y WhatsApp aplazado por ir en coche (contiene texto: cifrado).
    fun done(id: String): Boolean = (s.getString("done", "") ?: "").split(',').contains(id)
    fun markDone(id: String) {
        val l = ((s.getString("done", "") ?: "").split(',').filter { it.isNotBlank() } + id).takeLast(200)
        s.edit().putString("done", l.joinToString(",")).apply()
    }
    var pendingWhatsApp: String get() = s.getString("pendWa", "[]") ?: "[]"; set(v) = s.edit().putString("pendWa", v).apply()
    var suggestions: String get() = s.getString("sug", "[]") ?: "[]"; set(v) = s.edit().putString("sug", v).apply()

    // ---- Funciones locales (cifradas) ----
    var modoSilencio: Boolean get() = s.getBoolean("silencio", false); set(v) = s.edit().putBoolean("silencio", v).apply()
    var silenciados: String get() = s.getString("silenciados", "[]") ?: "[]"; set(v) = s.edit().putString("silenciados", v).apply()
    var pausadoHasta: Long get() = s.getLong("pausa", 0); set(v) = s.edit().putLong("pausa", v).apply()
    var parejaTelefono: String get() = s.getString("parejaTel", "") ?: ""; set(v) = s.edit().putString("parejaTel", v).apply()
    var parejaNombre: String get() = s.getString("parejaNom", "") ?: ""; set(v) = s.edit().putString("parejaNom", v).apply()
    var resumenOn: Boolean get() = plain.getBoolean("resumenOn", false); set(v) = plain.edit().putBoolean("resumenOn", v).apply()
    var resumenMin: Int get() = plain.getInt("resumenMin", 21 * 60 + 30); set(v) = plain.edit().putInt("resumenMin", v).apply()
    var superPasados: Set<String> get() = (s.getString("superPas", "") ?: "").split(',').filter { it.isNotBlank() }.toSet(); set(v) = s.edit().putString("superPas", v.joinToString(",")).apply()
    var rutaAvisoOn: Boolean get() = plain.getBoolean("rutaOn", true); set(v) = plain.edit().putBoolean("rutaOn", v).apply()
    var descartadas: Set<String> get() = (s.getString("descart", "") ?: "").split(',').filter { it.isNotBlank() }.toSet(); set(v) = s.edit().putString("descart", v.joinToString(",")).apply()
    /** Dónde aparqué: SOLO aquí, cifrado. Nunca pasa por el canal. */
    fun parking(): Triple<Double, Double, Long>? = s.getString("parking", null)?.split(',')?.let { if (it.size == 3) Triple(it[0].toDouble(), it[1].toDouble(), it[2].toLong()) else null }
    fun setParking(lat: Double, lon: Double, ts: Long) {
        s.edit().putString("parking", "$lat,$lon,$ts").apply()
        guardarHistorial(listOf(Triple(lat, lon, ts)) + parkingHistorial().filter { ts - it.third > 5 * 60_000L })   // v2: historial
    }
    fun clearParking() = s.edit().remove("parking").apply()
    /** Sitios donde se avisa a la pareja (marca local, nunca viaja por el canal). */
    var parejaSitios: Set<String> get() = (s.getString("parejaSit", "") ?: "").split(',').filter { it.isNotBlank() }.toSet(); set(v) = s.edit().putString("parejaSit", v.joinToString(",")).apply()
    /** Permanencia (DWELL) por sitio en minutos; 2 por defecto; 0 = desactivada. */
    fun dwellMin(id: String) = plain.getInt("dwell_$id", 2)
    fun setDwellMin(id: String, m: Int) = plain.edit().putInt("dwell_$id", m.coerceIn(0, 30)).apply()
    /** Fin opcional del modo boda/trabajo (epoch ms; 0 = sin fin). */
    var silencioHasta: Long get() = plain.getLong("silencioHasta", 0); set(v) = plain.edit().putLong("silencioHasta", v).apply()
    val pausado get() = pausadoHasta > System.currentTimeMillis()

/** v2: cuenta familiar con sesión en este móvil. Token de sesión cifrado (EncryptedSharedPreferences). */
var cuentaId: String
    get() = s.getString("ctaId", "") ?: ""
    set(v) = s.edit().putString("ctaId", v).apply()
var cuentaUsuario: String
    get() = s.getString("ctaUsu", "") ?: ""
    set(v) = s.edit().putString("ctaUsu", v).apply()
var cuentaNombre: String
    get() = s.getString("ctaNom", "") ?: ""
    set(v) = s.edit().putString("ctaNom", v).apply()
var sesionToken: String
    get() = s.getString("ctaSes", "") ?: ""
    set(v) = s.edit().putString("ctaSes", v).apply()
/** «Mantener sesión»: si es falso, al cerrar la app se pide entrar otra vez (salvo con huella, que desbloquea la sesión guardada). */
var mantenerSesion: Boolean
    get() = s.getBoolean("ctaMant", false)
    set(v) = s.edit().putBoolean("ctaMant", v).apply()
var huellaActivada: Boolean
    get() = s.getBoolean("ctaHuella", false)
    set(v) = s.edit().putBoolean("ctaHuella", v).apply()

    // ---- v2 ----
    /** Historial de aparcamientos (solo local, cifrado; nunca sale por el canal). Formato "lat,lon,ts;..."; máx. 30, el más reciente primero. */
    fun parkingHistorial(): List<Triple<Double, Double, Long>> = (s.getString("parkingHist", "") ?: "").split(';').mapNotNull { e ->
        val p = e.split(','); if (p.size == 3) runCatching { Triple(p[0].toDouble(), p[1].toDouble(), p[2].toLong()) }.getOrNull() else null }
    private fun guardarHistorial(l: List<Triple<Double, Double, Long>>) =
        s.edit().putString("parkingHist", l.take(30).joinToString(";") { "${it.first},${it.second},${it.third}" }).apply()
    fun borrarParkingHistorial(ts: Long) = guardarHistorial(parkingHistorial().filter { it.third != ts })
    fun borrarParkingHistorialTodo() = s.edit().remove("parkingHist").apply()
    /** Altura (dp) de la tarjeta «Pendiente» en Inicio; 0 = la que haga falta para el contenido. */
    var pendienteAltoDp: Int get() = plain.getInt("pendAlto", 0); set(v) = plain.edit().putInt("pendAlto", v).apply()
    var pendienteAbierta: Boolean get() = plain.getBoolean("pendAbierta", true); set(v) = plain.edit().putBoolean("pendAbierta", v).apply()

    /** v2: alarmas del Super Despertador (JSON) y dispositivo Bluetooth elegido. */
    var alarmasJson: String get() = s.getString("alarmas", "[]") ?: "[]"; set(v) = s.edit().putString("alarmas", v).apply()
    var btNombre: String get() = s.getString("btNom", "") ?: ""; set(v) = s.edit().putString("btNom", v).apply()
    var btDireccion: String get() = s.getString("btDir", "") ?: ""; set(v) = s.edit().putString("btDir", v).apply()
    /** PR4: volumen máximo del súper despertador solo tras aceptar el aviso (riesgo para el oído y para quien duerma al lado). */
    var avisoVolumenAceptado: Boolean get() = s.getBoolean("volMaxOk", false); set(v) = s.edit().putBoolean("volMaxOk", v).apply()

    /** v2: sesión de Supabase Auth (cifrada). */
    var sbAccess: String get() = s.getString("sbAcc", "") ?: ""; set(v) = s.edit().putString("sbAcc", v).apply()
    var sbRefresh: String get() = s.getString("sbRef", "") ?: ""; set(v) = s.edit().putString("sbRef", v).apply()
    /** PR5: el administrador general restableció la contraseña; hay que cambiarla antes de usar la app. */
    var debeCambiarPassword: Boolean get() = s.getBoolean("debePass", false); set(v) = s.edit().putBoolean("debePass", v).apply()
    /** PR5: último valor conocido de es_superadmin() para esta cuenta (evita que la pestaña Admin parpadee o desaparezca sin red). */
    var esSuperadminCache: Boolean get() = s.getBoolean("esSuper", false); set(v) = s.edit().putBoolean("esSuper", v).apply()
    var sbExpira: Long get() = s.getLong("sbExp", 0); set(v) = s.edit().putLong("sbExp", v).apply()

    /** v3: asistente de Tareas. Demo = respuestas simuladas en el móvil, sin servidor. */
    var asistenteDemo: Boolean get() = plain.getBoolean("asisDemo", false); set(v) = plain.edit().putBoolean("asisDemo", v).apply()
    var chatUltimo: String get() = s.getString("chatUlt", "") ?: ""; set(v) = s.edit().putString("chatUlt", v).apply()
    var chatUltimoTexto: String get() = s.getString("chatUltTxt", "") ?: ""; set(v) = s.edit().putString("chatUltTxt", v).apply()
    /** v3: la guía de batería de Samsung ya se mostró y el usuario dijo «Hecho». */
    /** v3: marca de tiempo (ISO) del último aviso de cercanía ya mostrado. */
    var cercaniaUltimo: String get() = s.getString("cercUlt", "") ?: ""; set(v) = s.edit().putString("cercUlt", v).apply()
    var guiaBateriaHecha: Boolean get() = plain.getBoolean("guiaBat", false); set(v) = plain.edit().putBoolean("guiaBat", v).apply()
    /** v3.4: consentimiento de términos aceptado en este móvil (versión aceptada + fecha ISO). */
    var consentVersion: String get() = s.getString("terminosV", "") ?: ""; set(v) = s.edit().putString("terminosV", v).apply()
    var consentFecha: String get() = s.getString("terminosF", "") ?: ""; set(v) = s.edit().putString("terminosF", v).apply()
}

/** Cuenta con sesión abierta en este móvil (para separar tareas y sitios de cada miembro de la familia). */
fun cuentaActual(c: Context): String = Settings(c).cuentaId

package com.sebas.acompanante.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.*
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
import com.sebas.acompanante.*
import com.sebas.acompanante.data.AppDb
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.data.cuentaActual
import com.sebas.acompanante.logic.Eventos
import com.sebas.acompanante.logic.Proto
import com.sebas.acompanante.logic.Resumen
import kotlinx.coroutines.*
import kotlinx.serialization.json.put
import kotlinx.coroutines.tasks.await
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

object Permisos {
    fun ubicacion(c: Context) = c.has(Manifest.permission.ACCESS_FINE_LOCATION)
    fun segundoPlano(c: Context) = Build.VERSION.SDK_INT < 29 || c.has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    fun actividad(c: Context) = Build.VERSION.SDK_INT < 29 || c.has(Manifest.permission.ACTIVITY_RECOGNITION)
    fun notificaciones(c: Context) = Notifier.canPost(c)
    fun microfono(c: Context) = c.has(Manifest.permission.RECORD_AUDIO)
    fun faltantes(c: Context): List<String> = buildList {
        if (!ubicacion(c)) add("ubicacion"); if (!segundoPlano(c)) add("ubicacion_segundo_plano")
        if (!actividad(c)) add("actividad"); if (!notificaciones(c)) add("notificaciones")
    }
    /** Si el fabricante mata la app NO se compensa con GPS continuo: se avisa para quitar la optimización de batería. */
    fun sinOptimizacionBateria(c: Context) = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(c.packageName)
}

/** Ejecuta trabajo en un receiver; lo largo (esperar al bot) va aparte en Engine.scope. */
fun BroadcastReceiver.async(block: suspend () -> Unit) {
    val pr = goAsync()
    Engine.scope.launchAndFinish(pr) { withTimeout(25_000) { block() } }
}

object LocationReader {
    @SuppressLint("MissingPermission")
    suspend fun current(c: Context): Location? {
        if (!Permisos.ubicacion(c) && !c.has(Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val cl = LocationServices.getFusedLocationProviderClient(c)
        return runCatching { cl.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, CancellationTokenSource().token).await() }.getOrNull()
            ?: runCatching { cl.lastLocation.await() }.getOrNull()
    }
}

/** Transiciones de actividad (el sistema fusiona acelerómetro y más sensores: casi sin batería). */
object ActivityTransitions {
    private fun pi(c: Context) = PendingIntent.getBroadcast(c, 1, Intent(c, ActivityReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val moving = listOf(DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE)
    @SuppressLint("MissingPermission")
    fun register(c: Context) {
        if (!Permisos.actividad(c)) return
        val l = ArrayList<ActivityTransition>()
        for (a in moving + DetectedActivity.STILL) l += ActivityTransition.Builder().setActivityType(a).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        l += ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build()
        ActivityRecognition.getClient(c).requestActivityTransitionUpdates(ActivityTransitionRequest(l), pi(c)).addOnFailureListener { Log.w("Sensors", "transiciones: ${it.message}") }
    }
}

class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (!ActivityTransitionResult.hasResult(i)) return
        val res = ActivityTransitionResult.extractResult(i) ?: return
        val app = c.applicationContext
        async { for (ev in res.transitionEvents) MovementLogic.onTransition(app, ev.activityType, ev.transitionType) }
    }
}

object MovementLogic {
    const val WORK_MOVE = "move_check"
    suspend fun onTransition(c: Context, type: Int, transition: Int) {
        val enter = transition == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        val wm = WorkManager.getInstance(c); val s = Settings(c)
        if (s.pausado) return                                         // pausa de privacidad: ni se lee la ubicación
        when {
            type == DetectedActivity.IN_VEHICLE && enter -> {
                s.inVehicle = true
                Engine.scope.launch { Engine.exchange(c, Eventos.cocheInicio()) }
                Engine.alSubirAlCoche(c)
                schedule(wm)
            }
            type == DetectedActivity.IN_VEHICLE && !enter -> {
                s.inVehicle = false
                Engine.scope.launch { Engine.exchange(c, Eventos.cocheFin()) }
                LocationReader.current(c)?.let { Engine.onFix(c, it.latitude, it.longitude, "vehicle_exit") }
                Engine.alBajar(c)
            }
            enter && type in ActivityTransitions.moving -> schedule(wm)
            enter && type == DetectedActivity.STILL -> wm.cancelUniqueWork(WORK_MOVE)
        }
    }
    private fun schedule(wm: WorkManager) = wm.enqueueUniqueWork(WORK_MOVE, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<MoveCheckWorker>().setInitialDelay(60, TimeUnit.SECONDS).build())
}

/** ~1 min después de empezar a moverse: lee la posición una vez (y se queda en el móvil). */
class MoveCheckWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        if (Settings(applicationContext).pausado) return Result.success()
        LocationReader.current(applicationContext)?.let { Engine.onFix(applicationContext, it.latitude, it.longitude, "moving_1min") }
        return Result.success()
    }
}

/** Latido cada 15 min: sin ubicación; recoge acciones diferidas. Antes mira si la cuenta sigue usable. */
class LatidoWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        runCatching { com.sebas.acompanante.net.Supabase.vigilarCuenta(Settings(applicationContext), forzar = true) }
        Engine.latido(applicationContext)
        return Result.success()
    }
}

/** Resumen nocturno por voz a la hora elegida; se reprograma solo cada día. */
class ResumenWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext; val s = Settings(c)
        if (s.resumenOn) {
            val db = AppDb.get(c)
            val listas = db.lists().all().map { com.sebas.acompanante.logic.Lista(it.id, it.sitioId, it.titulo, com.sebas.acompanante.logic.Listas.itemsDeJson(it.itemsJson)) }
            val sil = com.sebas.acompanante.logic.Silencio.deJson(s.silenciados)
            val t = Resumen.nocturno(db.tasks().all(cuentaActual(c)).filter { it.pendiente }.map { it.texto }, listas, sil)
            // Elegido por Sebas: queda exento de las horas silenciosas (y no se silencia por el modo boda: se resumirá al quitarlo).
            if (s.modoSilencio) Avisos.emitir(c, "Resumen de hoy", Policy_recortar(t), null)
            else { Notifier.show(c, "Resumen de hoy", Policy_recortar(t)); Engine.decir(c, t, ignorarHorasSilenciosas = true) }
        }
        Scheduler.programarResumen(c)
        return Result.success()
    }
    private fun Policy_recortar(t: String) = com.sebas.acompanante.logic.Policy.recortar(t, 120)
}

object Scheduler {
    fun startAll(c: Context) {
        ActivityTransitions.register(c)
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("latido", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<LatidoWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        programarResumen(c)
        Engine.scope.launch { GeofenceManager.sync(c) }
    }
    fun programarResumen(c: Context) {
        val s = Settings(c); val wm = WorkManager.getInstance(c)
        if (!s.resumenOn) { wm.cancelUniqueWork("resumen"); return }
        val delay = Resumen.retrasoHasta(ZonedDateTime.now(ZoneId.of("Europe/Madrid")), s.resumenMin)
        wm.enqueueUniqueWork("resumen", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ResumenWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
    }
}

object GeofenceManager {
    private fun pi(c: Context) = PendingIntent.getBroadcast(c, 2, Intent(c, GeofenceReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    @SuppressLint("MissingPermission")
    suspend fun sync(c: Context) {
        if (!Permisos.ubicacion(c)) return
        val cl = LocationServices.getGeofencingClient(c)
        runCatching { cl.removeGeofences(pi(c)).await() }
        val places = AppDb.get(c).places().all(cuentaActual(c)).take(100)
        if (places.isEmpty()) return
        val gfs = places.map { Geofence.Builder().setRequestId(it.id).setCircularRegion(it.lat, it.lon, it.radioM.toFloat())
            .setExpirationDuration(Geofence.NEVER_EXPIRE).setTransitionTypes(if (Settings(c).dwellMin(it.id) > 0) Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_DWELL else Geofence.GEOFENCE_TRANSITION_ENTER)
            .setLoiteringDelay(Settings(c).dwellMin(it.id).coerceAtLeast(1) * 60_000).setNotificationResponsiveness(60_000).build() }
        runCatching { cl.addGeofences(GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(gfs).build(), pi(c)).await() }
            .onFailure { Log.w("Sensors", "geofences: ${it.message}") }
    }
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ev = GeofencingEvent.fromIntent(i) ?: return
        if (ev.hasError()) return
        if (ev.geofenceTransition == Geofence.GEOFENCE_TRANSITION_ENTER) com.sebas.acompanante.net.Supervisor.alerta(c.applicationContext, "geovalla")
        if (ev.geofenceTransition == Geofence.GEOFENCE_TRANSITION_DWELL) {
            val ids = ev.triggeringGeofences.orEmpty().map { it.requestId }; val app = c.applicationContext
            async { Engine.onDwell(app, ids) }; return
        }
        if (ev.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return
        val loc = ev.triggeringLocation; val app = c.applicationContext
        async { if (Settings(app).pausado) return@async; (loc ?: LocationReader.current(app))?.let { Engine.onFix(app, it.latitude, it.longitude, "geofence") } }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { if (i.action == Intent.ACTION_BOOT_COMPLETED) Scheduler.startAll(c.applicationContext) }
}

/** Fin programado del modo boda/trabajo: lo quita y resume por voz. */
class SilencioFinWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result { if (Settings(applicationContext).modoSilencio) Avisos.desactivarSilencio(applicationContext); return Result.success() }
}

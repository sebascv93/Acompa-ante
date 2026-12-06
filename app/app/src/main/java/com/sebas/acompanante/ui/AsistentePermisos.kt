package com.sebas.acompanante.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sebas.acompanante.alarma.Alarmas
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.SupervisionApi
import com.sebas.acompanante.sensors.Permisos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lectura del sistema y apertura de los ajustes de Android para cada paso del asistente. */
object SistemaOnb {
    fun entorno(c: Context) = EntornoOnb(
        sdk = Build.VERSION.SDK_INT,
        notificaciones = Permisos.notificaciones(c),
        alarmasExactas = runCatching { Alarmas.puedeExactas(c) }.getOrDefault(true),
        ubicacion = Permisos.ubicacion(c),
        ubicacionFondo = Permisos.segundoPlano(c),
        sinOptimizacionBateria = Bateria.sinOptimizacion(c),
        restriccionDatos = runCatching { c.getSystemService(ConnectivityManager::class.java).restrictBackgroundStatus }.getOrDefault(1),
        pantallaCompleta = Build.VERSION.SDK_INT < 34 || runCatching { c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent() }.getOrDefault(true),
        fabricante = Build.MANUFACTURER ?: "",
    )

    private fun pkg(c: Context) = Uri.parse("package:" + c.packageName)
    fun abrir(c: Context, vararg intents: Intent): Boolean = intents.any { i ->
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }
    fun infoApp(c: Context) = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c))

    fun ajustesNotificaciones(c: Context) = abrir(c,
        Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, c.packageName), infoApp(c))
    fun alarmasExactas(c: Context) = if (Build.VERSION.SDK_INT >= 31) abrir(c, Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg(c)), infoApp(c)) else false
    fun datosFondo(c: Context) = abrir(c, Intent(AndroidSettings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, pkg(c)), infoApp(c))
    fun pantallaCompleta(c: Context) = if (Build.VERSION.SDK_INT >= 34) abrir(c, Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg(c)), infoApp(c)) else abrir(c, infoApp(c))
    fun autoinicio(c: Context, f: Fabricante) = when (f) {
        Fabricante.XIAOMI -> abrir(c,
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")), infoApp(c))
        Fabricante.HUAWEI -> abrir(c,
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")), infoApp(c))
        Fabricante.SAMSUNG -> { Bateria.abrirBateriaSamsung(c) }
        Fabricante.OTRO -> abrir(c, infoApp(c))
    }
}

/** Asistente de primer arranque. [onTerminar] marca «onboarding_completado» (lo hace quien lo llama). */
@Composable
fun AsistentePermisos(onTerminar: () -> Unit) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    // Consentimiento de ubicación = términos aceptados (en este móvil o, si entró con una cuenta ya existente, según el servidor).
    var consintio by remember { mutableStateOf(runCatching { Settings(c).consentVersion.isNotBlank() }.getOrDefault(false)) }
    LaunchedEffect(Unit) {
        if (!consintio) {
            val con = withContext(Dispatchers.IO) { runCatching { SupervisionApi(Settings(c)).miConsentimiento() }.getOrNull() }
            if (con?.vigente == true) { consintio = true; runCatching { Settings(c).consentVersion = con.version } }
        }
    }
    val entorno = remember(tick) { SistemaOnb.entorno(c) }
    val pasos = OnboardingLogica.pasos(consintio)
    var indice by rememberSaveable { mutableIntStateOf(0) }
    val i = indice.coerceIn(0, pasos.lastIndex)
    var pedidoNotif by rememberSaveable { mutableStateOf(false) }
    var pedidoUbic by rememberSaveable { mutableStateOf(false) }
    var pedidoFondo by rememberSaveable { mutableStateOf(false) }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val ubic = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val fondo = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val fab = OnboardingLogica.fabricante(entorno.fabricante)

    fun accion(p: PasoOnb) {
        when (p) {
            PasoOnb.NOTIFICACIONES -> if (Build.VERSION.SDK_INT >= 33 && !pedidoNotif) { pedidoNotif = true; notif.launch(Manifest.permission.POST_NOTIFICATIONS) } else SistemaOnb.ajustesNotificaciones(c)
            PasoOnb.ALARMAS_EXACTAS -> SistemaOnb.alarmasExactas(c)
            PasoOnb.UBICACION -> if (!pedidoUbic) { pedidoUbic = true; ubic.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) } else SistemaOnb.abrir(c, SistemaOnb.infoApp(c))
            PasoOnb.UBICACION_FONDO -> if (Build.VERSION.SDK_INT >= 29 && !pedidoFondo) { pedidoFondo = true; fondo.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) } else SistemaOnb.abrir(c, SistemaOnb.infoApp(c))
            PasoOnb.BATERIA -> Bateria.pedirSinOptimizacion(c)
            PasoOnb.DATOS_FONDO -> SistemaOnb.datosFondo(c)
            PasoOnb.PANTALLA_COMPLETA -> SistemaOnb.pantallaCompleta(c)
            PasoOnb.FABRICANTE -> SistemaOnb.autoinicio(c, fab)
        }
        tick++
    }
    AsistenteContenido(pasos, i, entorno, fab, onIr = { indice = it }, onAccion = ::accion,
        onAtras = { indice = (i - 1).coerceAtLeast(0) },
        onSiguiente = { if (i >= pasos.lastIndex) onTerminar() else indice = i + 1 },
        onTerminar = onTerminar)
}

private fun icono(p: PasoOnb): ImageVector = when (p) {
    PasoOnb.NOTIFICACIONES -> Icons.Outlined.Notifications
    PasoOnb.ALARMAS_EXACTAS -> Icons.Outlined.Alarm
    PasoOnb.UBICACION -> Icons.Outlined.LocationOn
    PasoOnb.UBICACION_FONDO -> Icons.Outlined.MyLocation
    PasoOnb.BATERIA -> Icons.Outlined.BatteryChargingFull
    PasoOnb.DATOS_FONDO -> Icons.Outlined.DataUsage
    PasoOnb.PANTALLA_COMPLETA -> Icons.Outlined.Fullscreen
    PasoOnb.FABRICANTE -> Icons.Outlined.PhoneAndroid
}

internal fun porQue(p: PasoOnb, f: Fabricante): String = when (p) {
    PasoOnb.NOTIFICACIONES -> "Para avisarte de tus tareas al llegar a un sitio, de las alarmas y de los mensajes de tu familia."
    PasoOnb.ALARMAS_EXACTAS -> "Para que el súper despertador y los recordatorios suenen a la hora exacta, aunque el móvil esté en reposo."
    PasoOnb.UBICACION -> "Para saber cuándo llegas a tus sitios (casa, súper, colegio) y recordarte lo que tienes que hacer allí. Lo aceptaste en los términos."
    PasoOnb.UBICACION_FONDO -> "Para que los avisos de llegada funcionen también con la app cerrada. En la pantalla que se abre, elige «Permitir todo el tiempo»."
    PasoOnb.BATERIA -> "Android puede dormir la app para ahorrar batería y entonces no llegan los avisos ni las alarmas. No usamos GPS continuo: el gasto es mínimo."
    PasoOnb.DATOS_FONDO -> "Si el ahorro de datos bloquea a Acompañante en segundo plano, no se sincronizan tus tareas ni los avisos. Permite el uso de datos sin restricciones."
    PasoOnb.PANTALLA_COMPLETA -> "Para que la alarma se vea a pantalla completa aunque el móvil esté bloqueado. Acompañante no necesita «mostrar sobre otras apps»."
    PasoOnb.FABRICANTE -> "Algunos móviles cierran las apps por su cuenta. Pasos para ${f.nombre}:"
}

private fun textoBoton(p: PasoOnb, f: Fabricante): String = when (p) {
    PasoOnb.NOTIFICACIONES -> "Permitir notificaciones"
    PasoOnb.ALARMAS_EXACTAS -> "Abrir ajuste de alarmas"
    PasoOnb.UBICACION -> "Permitir ubicación"
    PasoOnb.UBICACION_FONDO -> "Permitir siempre"
    PasoOnb.BATERIA -> "Quitar optimización"
    PasoOnb.DATOS_FONDO -> "Abrir ajuste de datos"
    PasoOnb.PANTALLA_COMPLETA -> "Abrir ajuste"
    PasoOnb.FABRICANTE -> when (f) { Fabricante.XIAOMI, Fabricante.HUAWEI -> "Abrir inicio automático"; Fabricante.SAMSUNG -> "Abrir batería"; Fabricante.OTRO -> "Ajustes de la app" }
}

@Composable
private fun Estado(e: EstadoPaso) {
    val (t, col) = when (e) {
        EstadoPaso.CONCEDIDO -> "Concedido" to Pal.ok
        EstadoPaso.PENDIENTE -> "Pendiente" to Pal.aviso
        EstadoPaso.NO_NECESARIO -> "No hace falta en tu móvil" to Pal.suave
        EstadoPaso.INFO -> "Consejo" to Pal.suave
    }
    Text(t, color = col, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
}

/** Sin estado (sirve para las capturas): plegado, una pantalla por paso; desplegado, la lista de pasos a la izquierda. */
@Composable
fun AsistenteContenido(
    pasos: List<PasoOnb>, indice: Int, entorno: EntornoOnb, fab: Fabricante,
    onIr: (Int) -> Unit, onAccion: (PasoOnb) -> Unit, onAtras: () -> Unit, onSiguiente: () -> Unit, onTerminar: () -> Unit,
) {
    val ancho = esAncho(LocalAncho.current)
    val p = pasos[indice]
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Preparemos tu móvil", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("Paso ${indice + 1} de ${pasos.size} · ${OnboardingLogica.pendientes(entorno, PasoOnb.UBICACION in pasos)} pendientes", color = Pal.suave)
                }
                TextButton(onTerminar) { Text("Más tarde") }
            }
            LinearProgressIndicator(progress = { (indice + 1f) / pasos.size }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (ancho) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                LazyColumn(Modifier.width(300.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(pasos) { n, q ->
                        Card(Modifier.fillMaxWidth().clickable { onIr(n) }, colors = CardDefaults.cardColors(
                            containerColor = if (n == indice) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(icono(q), null); Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) { Text(q.titulo, fontWeight = FontWeight.Medium); Estado(OnboardingLogica.estado(q, entorno)) }
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) { DetallePaso(p, entorno, fab, onAccion) }
            } else Box(Modifier.weight(1f)) { DetallePaso(p, entorno, fab, onAccion) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (indice > 0) OutlinedButton(onAtras) { Text("Atrás") }
                Spacer(Modifier.weight(1f))
                val ultimo = indice >= pasos.lastIndex
                val pendiente = OnboardingLogica.estado(p, entorno) == EstadoPaso.PENDIENTE
                if (pendiente && !ultimo) TextButton(onSiguiente) { Text("Saltar") }
                Button(onSiguiente) { Text(if (ultimo) "Terminar" else "Siguiente") }
            }
        }
    }
}

@Composable
private fun DetallePaso(p: PasoOnb, e: EntornoOnb, fab: Fabricante, onAccion: (PasoOnb) -> Unit) {
    val est = OnboardingLogica.estado(p, e)
    Card(Modifier.fillMaxSize(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icono(p), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(p.titulo, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Estado(est)
            Text(porQue(p, fab))
            if (p == PasoOnb.FABRICANTE) OnboardingLogica.instrucciones(fab).forEachIndexed { n, t -> Text("${n + 1}. $t") }
            if (p == PasoOnb.UBICACION_FONDO && !OnboardingLogica.puedePedir(p, e))
                Text("Primero permite la ubicación en el paso anterior.", color = Pal.aviso)
            if (est == EstadoPaso.PENDIENTE || est == EstadoPaso.INFO)
                Button({ onAccion(p) }, enabled = OnboardingLogica.puedePedir(p, e)) { Text(textoBoton(p, fab)) }
        }
    }
}

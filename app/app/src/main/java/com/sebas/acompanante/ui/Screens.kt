package com.sebas.acompanante.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.background
import androidx.compose.ui.res.painterResource
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Group
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.*
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.Channel
import com.sebas.acompanante.net.AdminSupabase
import com.sebas.acompanante.sensors.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.ZonedDateTime

private val ZONA = ZoneId.of("Europe/Madrid")

private data class Pestana(val nombre: String, val icono: Int, val iconoSel: Int)

/** Navegación adaptable: barra inferior en la pantalla exterior del plegable (Compact); raíl lateral desplegado (Medium/Expanded). */
@Composable
fun AcompananteApp() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var despertador by rememberSaveable { mutableStateOf(false) }
    // Alta con invitación de grupo: abrir directamente en Grupos (allí sale la bienvenida).
    LaunchedEffect(com.sebas.acompanante.data.Sesion.irAGrupos.value) { if (com.sebas.acompanante.data.Sesion.irAGrupos.value) { tab = 3; despertador = false } }
    val tabsBase = listOf(Pestana("Inicio", com.sebas.acompanante.R.drawable.ic_inicio_outline, com.sebas.acompanante.R.drawable.ic_inicio_filled), Pestana("Sitios", com.sebas.acompanante.R.drawable.ic_sitios_outline, com.sebas.acompanante.R.drawable.ic_sitios_filled),
        Pestana("Tareas", com.sebas.acompanante.R.drawable.ic_tareas_outline, com.sebas.acompanante.R.drawable.ic_tareas_filled), Pestana("Grupos", 0, 0), Pestana("Ajustes", com.sebas.acompanante.R.drawable.ic_ajustes_outline, com.sebas.acompanante.R.drawable.ic_ajustes_filled))
    val ancho = esAncho(LocalAncho.current)
    // PR5 + PR7: la pestaña Admin y el panel maestro solo existen si el servidor dice que esta cuenta es el administrador general (es_superadmin()).
    val ctx = LocalContext.current
    var esAdmin by remember { mutableStateOf(runCatching { Settings(ctx).esSuperadminCache }.getOrDefault(false)) }
    var panel by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { AdminSupabase(Settings(ctx)).esSuperadmin() } }.onSuccess { esAdmin = it; Settings(ctx).esSuperadminCache = it }
    }
    LaunchedEffect(esAdmin) { if (!esAdmin && tab == 5) tab = 0 }
    val tabs = if (esAdmin) tabsBase + Pestana("Admin", 0, 0) else tabsBase
    // Asistente de permisos: solo tras un alta nueva (o reabierto a mano desde Ajustes). Las instalaciones que actualizan no lo ven.
    val onb = remember { com.sebas.acompanante.logic.EstadoOnboarding.de(ctx) }
    var asistente by rememberSaveable { mutableStateOf(onb.debeLanzarAlArrancar()) }
    if (asistente) { AsistentePermisos(onTerminar = { onb.terminar(); asistente = false }); return }
    if (panel && esAdmin) { PanelMaestro(onCerrar = { panel = false }); return }
    @Composable fun icono(i: Int) = if (tabs[i].nombre == "Admin") Icon(if (tab == i) androidx.compose.material.icons.Icons.Filled.AdminPanelSettings else androidx.compose.material.icons.Icons.Outlined.AdminPanelSettings, null)
        else if (tabs[i].icono == 0) Icon(if (tab == i) androidx.compose.material.icons.Icons.Filled.Group else androidx.compose.material.icons.Icons.Outlined.Group, null)
        else Icon(painterResource(if (tab == i) tabs[i].iconoSel else tabs[i].icono), null)
    val contenido: @Composable (Modifier) -> Unit = { m ->
        Box(m.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.fillMaxHeight().then(if (ancho) Modifier.widthIn(max = 840.dp) else Modifier).fillMaxWidth()) {
                when (tab) { 0 -> if (despertador) Despertador { despertador = false } else Inicio { despertador = true }; 1 -> Sitios(); 2 -> Tareas(); 3 -> Grupos(); 5 -> if (esAdmin) Admin() else Ajustes(onPanelMaestro = if (esAdmin) ({ panel = true }) else null, onRevisarPermisos = { asistente = true }); else -> Ajustes(onPanelMaestro = if (esAdmin) ({ panel = true }) else null, onRevisarPermisos = { asistente = true }) } }
        }
    }
    if (ancho) Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        NavigationRail(Modifier.safeDrawingPadding()) {
            Spacer(Modifier.height(12.dp))
            tabs.forEachIndexed { i, t -> NavigationRailItem(tab == i, { tab = i; despertador = false }, { icono(i) }, label = { Text(t.nombre) }) }
        }
        Scaffold { pad -> contenido(Modifier.padding(pad)) }
    } else Scaffold(bottomBar = { NavigationBar { tabs.forEachIndexed { i, t -> NavigationBarItem(tab == i, { tab = i; despertador = false }, { icono(i) }, label = { Text(t.nombre) }) } } }) { pad ->
        contenido(Modifier.padding(pad))
    }
}

@Composable private fun Titulo(t: String) = Text(t, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
@Composable private fun Seccion(t: String) = Text(t.uppercase(), style = MaterialTheme.typography.labelMedium, color = Pal.suave, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
@Composable private fun Tarjeta(content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) { Column(Modifier.padding(16.dp), content = content) }
@Composable private fun Interruptor(t: String, v: Boolean, f: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(t, Modifier.weight(1f)); Switch(v, f) }

@Composable
fun Inicio(onDespertador: () -> Unit = {}) {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val tareas by remember { AppDb.get(c).tasks().observe(cuentaActual(c)) }.collectAsState(emptyList())
    val props by produceState(emptyList<Pair<Rutinas.Propuesta, String>>(), tick) { value = Engine.propuestas(c) }
    var guia by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item { Titulo("Hola, " + s.cuentaNombre.ifBlank { s.cuentaUsuario }.ifBlank { "de nuevo" }) }
        item { Tarjeta {
            Text(if (s.pausado) "En pausa: ${Pausa.restante(s.pausadoHasta, System.currentTimeMillis())}" else if (s.modoSilencio) "Modo silencio activado" else "Atento a tus sitios", fontWeight = FontWeight.Medium)
            Text(if (s.paired) "Conectado con tu bot" else "Sin emparejar: ve a Ajustes", color = Pal.suave)
            Spacer(Modifier.height(8.dp))
            Interruptor("Modo boda / trabajo", s.modoSilencio) { on -> scope.launch { if (on) Avisos.activarSilencio(c) else Avisos.desactivarSilencio(c); tick++ } }
            if (!s.modoSilencio) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Con fin:", Modifier.align(Alignment.CenterVertically))
                listOf("1 h" to 60, "2 h" to 120, "4 h" to 240).forEach { (t, m) -> OutlinedButton({ Avisos.activarSilencio(c, m); tick++ }) { Text(t) } }
            } else if (s.silencioHasta > 0) Text("Termina a las " + java.time.Instant.ofEpochMilli(s.silencioHasta).atZone(ZONA).toLocalTime().withSecond(0).withNano(0), color = Pal.suave)
        } }
        item { Seccion("Súper despertador") }
        item { Tarjeta {
            val prox = com.sebas.acompanante.alarma.Alarmas.lista(c).filter { it.activa }.minByOrNull { com.sebas.acompanante.alarma.Alarmas.proximo(it) }
            Text(prox?.let { "Próxima alarma: " + textoProxima(it) } ?: "Sin alarmas activas", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            Button(onDespertador) { Text("Abrir el despertador") }
        } }
        item { Seccion("Pausa de privacidad") }
        item { Tarjeta {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("1 h" to Pausa.Opcion.UnaHora, "4 h" to Pausa.Opcion.CuatroHoras, "Hasta mañana" to Pausa.Opcion.HastaManana).forEach { (t, o) ->
                    OutlinedButton({ s.pausadoHasta = Pausa.hasta(o, ZonedDateTime.now(ZONA)); Tile.refrescar(c); tick++ }) { Text(t) } }
            }
            if (s.pausado) TextButton({ s.pausadoHasta = 0; tick++ }) { Text("Quitar pausa") }
        } }
        item { Seccion("Pendiente") }
        val pend = tareas.filter { it.pendiente }
        item { Tarjeta { if (pend.isEmpty()) Text("Nada pendiente") else pend.take(5).forEach { Text("• " + it.texto) } } }
        item { Text("Apunta tareas nuevas en la pestaña Tareas, con el asistente o a mano.", color = Pal.suave, modifier = Modifier.padding(top = 4.dp)) }
        s.parking()?.let { (la, lo, ts) ->
            item { Seccion("Dónde aparqué") }
            item { Tarjeta {
                Text("Guardado a las " + java.time.Instant.ofEpochMilli(ts).atZone(ZONA).toLocalTime().withSecond(0).withNano(0))
                if (guia.isNotBlank()) Text(guia, color = Pal.suave)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ scope.launch { LocationReader.current(c)?.let { guia = Aparcamiento.frase(it.latitude, it.longitude, la, lo) } ?: run { guia = "No puedo leer tu ubicación." } } }) { Text("¿Hacia dónde?") }
                    OutlinedButton({ c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Aparcamiento.mapsUri(la, lo))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Maps a pie") }
                    TextButton({ s.clearParking(); tick++ }) { Text("Borrar") }
                }
            } }
        }
        if (props.isNotEmpty()) {
            item { Seccion("Rutinas aprendidas") }
            items(props) { (p, nombre) -> Tarjeta {
                Text(Rutinas.texto(p, nombre))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ scope.launch { Engine.resolverPropuesta(c, p, true); tick++ } }) { Text("Sí") }
                    TextButton({ scope.launch { Engine.resolverPropuesta(c, p, false); tick++ } }) { Text("No") }
                }
            } }
        }
        val sug = Sugerencias.list(c)
        if (sug.isNotEmpty()) { item { Seccion("Sugerencias") }; items(sug) { Tarjeta { Text(it) } } }
    }
}

/** Aviso honesto de supervisión (mi_supervision) y, para el administrador, acceso al panel maestro. */
@Composable
private fun TarjetaSupervision(onPanelMaestro: (() -> Unit)?) {
    val c = LocalContext.current
    var sup by remember { mutableStateOf<Supervisado?>(null) }
    var cargado by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        sup = withContext(Dispatchers.IO) { runCatching { com.sebas.acompanante.net.SupervisionApi(Settings(c)).miSupervision() }.getOrNull() }
        cargado = true
    }
    Text("Te supervisa el administrador", fontWeight = FontWeight.Bold)
    val cats = sup?.categorias?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "ubicación, tareas, alarmas y alertas"
    Text("El administrador de la familia puede ver tu $cats en todo momento. No hay modo invisible: tus ajustes de grupo solo afectan a lo que ven otros miembros, no el administrador.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
    sup?.ultimaConsulta?.let { Text("Miró tu ficha por última vez: ${MaestroLogica.horaLocal(it)}", color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
    if (cargado && sup == null) Text("(El detalle de supervisión se mostrará cuando el servidor lo tenga disponible.)", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
    if (onPanelMaestro != null) { Spacer(Modifier.height(8.dp)); Button(onPanelMaestro) { Text("Abrir panel maestro") } }
}

@Composable
fun Ajustes(onPanelMaestro: (() -> Unit)? = null, onRevisarPermisos: (() -> Unit)? = null) {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }; tick.let { }
    var codigo by remember { mutableStateOf("") }; var msg by remember { mutableStateOf("") }
    var tel by remember { mutableStateOf(s.parejaTelefono) }; var nom by remember { mutableStateOf(s.parejaNombre) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item { Titulo("Ajustes") }
        item { Seccion("Cuenta") }
        item { Tarjeta { TarjetaCuenta() } }
        item { Seccion("Supervisión") }
        item { Tarjeta { TarjetaSupervision(onPanelMaestro) } }
        item { Seccion("Aspecto") }
        item { Tarjeta { TarjetaAspecto() } }
        item { Seccion("Asistente") }
        item { Tarjeta {
            var d by remember { mutableStateOf(s.asistenteDemo) }
            Interruptor("Modo demostración (respuestas en el móvil, sin servidor)", d) { d = it; s.asistenteDemo = it }
            Text("Útil mientras el chat del bot no esté aplicado en Supabase. Las respuestas no salen del móvil.", color = Pal.suave)
        } }
        item { Seccion("Batería") }
        item { GuiaBateria("Para sitios, cercanía y alarmas, la app no debe dormir. En Samsung sácala de «Aplicaciones en suspensión» y «en suspensión profunda».", forzarVisible = true) }
        item { Seccion("Permisos") }
        item { Tarjeta {
            fun fila(t: String, ok: Boolean) = t to ok
            listOf(fila("Ubicación precisa", Permisos.ubicacion(c)), fila("Ubicación siempre", Permisos.segundoPlano(c)), fila("Reconocimiento de actividad", Permisos.actividad(c)),
                fila("Notificaciones", Permisos.notificaciones(c)), fila("Micrófono (solo al preguntar)", Permisos.microfono(c))).forEach { (t, ok) ->
                Row { Text(t, Modifier.weight(1f)); Text(if (ok) "Activo" else "Falta", color = if (ok) Pal.ok else Pal.aviso) } }
            Spacer(Modifier.height(8.dp))
            Button({ val l = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 29) l += Manifest.permission.ACTIVITY_RECOGNITION
                if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
                permLauncher.launch(l.toTypedArray()) }) { Text("Conceder permisos") }
            if (Build.VERSION.SDK_INT >= 29 && Permisos.ubicacion(c) && !Permisos.segundoPlano(c))
                OutlinedButton({ bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) { Text("Permitir siempre") }
            if (!Permisos.microfono(c)) OutlinedButton({ permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) }) { Text("Permitir micrófono") }
            if (!Permisos.sinOptimizacionBateria(c)) Text("Si tu móvil cierra la app, quita la optimización de batería. No usamos GPS continuo. Más abajo, en «Batería», tienes los pasos (Samsung).", color = Pal.aviso)
            if (onRevisarPermisos != null) { Spacer(Modifier.height(8.dp)); Button(onRevisarPermisos) { Text("Revisar permisos y configuración") } }
        } }
        item { Seccion("Canal con el bot") }
        item { Tarjeta {
            Text(if (s.paired) "Emparejado" else "Sin emparejar", fontWeight = FontWeight.Medium)
            if (!s.paired) {
                OutlinedTextField(codigo, { codigo = it.filter(Char::isDigit).take(6) }, label = { Text("Código de 6 dígitos") }, singleLine = true)
                Button({ scope.launch { msg = withContext(Dispatchers.IO) { runCatching { val (id, tok) = Channel.emparejar(s.channelUrl, codigo, Build.MODEL)
                    s.deviceId = id; s.deviceToken = tok; "Emparejado" }.getOrElse { it.message ?: "Error" } }; tick++ } }, enabled = codigo.length == 6) { Text("Emparejar") }
            } else TextButton({ s.unpair(); tick++ }) { Text("Desemparejar") }
            if (msg.isNotBlank()) Text(msg, color = Pal.suave)
        } }
        item { Seccion("Voz") }
        item { Tarjeta {
            var hf by remember { mutableStateOf(s.handsFree) }
            Interruptor("Preguntar destino por voz mientras conduzco (manos libres)", hf) { hf = it; s.handsFree = it }
            Text("WhatsApp nunca se abre conduciendo.", color = Pal.suave)
            var q by remember { mutableStateOf(s.quietOn) }
            Interruptor("Horas silenciosas (22:00–08:00)", q) { q = it; s.quietOn = it }
            var ra by remember { mutableStateOf(s.rutaAvisoOn) }
            Interruptor("Avisar antes de salir (ruta habitual)", ra) { ra = it; s.rutaAvisoOn = it }
        } }
        item { Seccion("Resumen nocturno") }
        item { Tarjeta {
            var on by remember { mutableStateOf(s.resumenOn) }; var m by remember { mutableIntStateOf(s.resumenMin) }
            Interruptor("Resumen por voz cada noche", on) { on = it; s.resumenOn = it; Scheduler.programarResumen(c) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ m = (m + 1440 - 30) % 1440; s.resumenMin = m; Scheduler.programarResumen(c) }) { Text("−30") }
                Text("  %02d:%02d  ".format(m / 60, m % 60), fontWeight = FontWeight.Bold)
                OutlinedButton({ m = (m + 30) % 1440; s.resumenMin = m; Scheduler.programarResumen(c) }) { Text("+30") }
            }
        } }
        item { Seccion("Pausa personalizada") }
        item { Tarjeta { var mins by remember { mutableStateOf("90") }
            OutlinedTextField(mins, { mins = it.filter(Char::isDigit).take(4) }, label = { Text("Minutos") }, singleLine = true)
            Button({ mins.toIntOrNull()?.takeIf { it > 0 }?.let { s.pausadoHasta = Pausa.hasta(Pausa.Opcion.Minutos(it), ZonedDateTime.now(ZONA)); Tile.refrescar(c) } }) { Text("Pausar") } } }
        item { Seccion("Aviso a tu pareja") }
        item { Tarjeta {
            OutlinedTextField(nom, { nom = it; s.parejaNombre = it }, label = { Text("Nombre") }, singleLine = true)
            OutlinedTextField(tel, { tel = it; s.parejaTelefono = it.trim() }, label = { Text("Teléfono (+34…)") }, singleLine = true)
            if (tel.isNotBlank() && !Policy.telefonoValido(tel)) Text("Formato: +34600000000", color = MaterialTheme.colorScheme.error)
            Text("Se prepara el WhatsApp al llegar a los sitios marcados por el bot; tú pulsas Enviar. Nunca en coche.", color = Pal.suave)
        } }
        item { Seccion("Widget") }
        item { Tarjeta {
            var w by remember { mutableStateOf(s.widgetTareaEnBloqueo) }
            Interruptor("Mostrar el texto de la tarea en la pantalla de bloqueo", w) { w = it; s.widgetTareaEnBloqueo = it; Tile.refrescar(c) }
            Text("Por defecto el widget lo oculta si el móvil está bloqueado.", color = Pal.suave)
        } }
        item { Seccion("Servicio") }
        item { Tarjeta {
            var on by remember { mutableStateOf(s.serviceOn) }
            Interruptor("Servicio activo (necesario para preguntar por voz)", on) { on = it; if (it) AcompananteService.start(c) else AcompananteService.stop(c) }
            TextButton({ scope.launch(Dispatchers.IO) { AppDb.get(c).visits().borrarTodo(); s.clearParking(); s.superPasados = emptySet(); s.descartadas = emptySet() } }) { Text("Borrar historial local") }
        } }
    }
}

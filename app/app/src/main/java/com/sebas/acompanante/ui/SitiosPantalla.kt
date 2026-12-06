@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sebas.acompanante.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.Backends
import com.sebas.acompanante.sensors.GeofenceManager
import com.sebas.acompanante.sensors.LocationReader
import com.sebas.acompanante.sensors.Permisos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pantalla Sitios: lista arriba; en el tercio inferior, «Añadir ubicación actual» y «Seleccionar en el mapa», uno al lado del otro. */
@Composable
fun Sitios() {
    val c = LocalContext.current; val st = remember { Settings(c) }; val scope = rememberCoroutineScope()
    val sitios by remember { AppDb.get(c).places().observe(cuentaActual(c)) }.collectAsState(emptyList())
    val tareas by remember { AppDb.get(c).tasks().observe(cuentaActual(c)) }.collectAsState(emptyList())
    var editor by remember { mutableStateOf<GeoPunto?>(null) }
    var editorAbierto by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var buscando by remember { mutableStateOf(false) }

    fun ubicacionActual() {
        buscando = true; msg = ""
        scope.launch {
            val l = runCatching { LocationReader.current(c) }.getOrNull()
            buscando = false
            if (l == null) msg = "No puedo leer tu ubicación ahora. Prueba con «Seleccionar en el mapa»."
            else { editor = GeoPunto(l.latitude, l.longitude); editorAbierto = true }
        }
    }
    val permiso = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) ubicacionActual() else msg = "Sin permiso de ubicación no puedo usar tu posición actual."
    }

    SitiosContenido(
        sitios = sitios,
        tareasPorSitio = tareas.filter { it.pendiente }.groupingBy { it.idSitio }.eachCount(),
        mensaje = msg, buscando = buscando,
        onActual = { if (Permisos.ubicacion(c)) ubicacionActual() else permiso.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
        onMapa = { editor = null; editorAbierto = true },
        guia = { if (sitios.isNotEmpty()) GuiaBateria("Para que la app note cuándo llegas a tus sitios aunque no la abras, Android no debe dormirla.") },
        fila = { p -> FilaSitio(p, tareas.count { it.idSitio == p.id && it.pendiente }, st) {
            scope.launch(Dispatchers.IO) {
                AppDb.get(c).places().borrarLocal(p.id)
                if (ChatLogica.esUuid(p.id)) runCatching { Backends.sitios(st)?.borrar(p.id) }
                GeofenceManager.sync(c)
            }
        } },
    )
    if (editorAbierto) EditorSitio(inicial = editor, centro = editor ?: sitios.firstOrNull()?.let { GeoPunto(it.lat, it.lon) } ?: Zona.MADRID,
        onCerrar = { editorAbierto = false }) { nombre, tipo, punto, radio ->
        editorAbierto = false
        scope.launch {
            msg = withContext(Dispatchers.IO) {
                val remoto = runCatching { Backends.sitios(st)?.guardar(null, nombre, punto.lat, punto.lon, radio, tipo) }
                val id = remoto.getOrNull() ?: ("loc_" + java.util.UUID.randomUUID())
                AppDb.get(c).places().upsert(PlaceEntity(id = id, nombre = nombre, lat = punto.lat, lon = punto.lon, radioM = radio, tipo = tipo, origen = "local", duenyo = st.cuentaId))
                runCatching { GeofenceManager.sync(c) }
                if (remoto.getOrNull() != null) "«$nombre» guardado (zona de ${Zona.texto(radio)})."
                else "«$nombre» guardado solo en este móvil" + (remoto.exceptionOrNull()?.message?.let { ": $it" } ?: ".")
            }
        }
    }
}

@Composable
private fun FilaSitio(p: PlaceEntity, nTareas: Int, st: Settings, onBorrar: () -> Unit) {
    var confirmar by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.nombre, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (p.origen == "local") TextButton({ confirmar = true }) { Text("Borrar") }
            }
            Text(listOfNotNull(p.persona.takeIf { it.isNotBlank() }, Zona.tipoTexto(p.tipo), if (nTareas > 0) "$nTareas tareas" else "sin tareas", "zona ${Zona.texto(p.radioM)}").joinToString(" · "), color = Pal.suave)
            var par by remember(p.id) { mutableStateOf(p.id in st.parejaSitios) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Avisar a mi pareja al llegar", Modifier.weight(1f)); Switch(par, { par = it; st.parejaSitios = if (it) st.parejaSitios + p.id else st.parejaSitios - p.id }) }
            var dw by remember(p.id) { mutableIntStateOf(st.dwellMin(p.id)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Permanencia: " + if (dw == 0) "desactivada" else "$dw min", Modifier.weight(1f))
                OutlinedButton({ dw = (dw - 1).coerceAtLeast(0); st.setDwellMin(p.id, dw) }) { Text("−") }
                OutlinedButton({ dw = (dw + 1).coerceAtMost(30); st.setDwellMin(p.id, dw) }) { Text("+") }
            }
        }
    }
    if (confirmar) AlertDialog({ confirmar = false }, confirmButton = { TextButton({ confirmar = false; onBorrar() }) { Text("Borrar") } },
        dismissButton = { TextButton({ confirmar = false }) { Text("Cancelar") } }, title = { Text("¿Borrar «${p.nombre}»?") },
        text = { Text("Las tareas de este sitio se quedan, pero sin sitio.") })
}

/** Parte sin estado (se usa también en las capturas). */
@Composable
fun SitiosContenido(
    sitios: List<PlaceEntity>, tareasPorSitio: Map<String, Int>, mensaje: String, buscando: Boolean,
    onActual: () -> Unit, onMapa: () -> Unit, guia: @Composable () -> Unit = {},
    fila: @Composable (PlaceEntity) -> Unit = { p ->
        Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp)) { Text(p.nombre, fontWeight = FontWeight.Medium)
                Text(listOfNotNull(Zona.tipoTexto(p.tipo), (tareasPorSitio[p.id] ?: 0).let { if (it > 0) "$it tareas" else "sin tareas" }, "zona ${Zona.texto(p.radioM)}").joinToString(" · "), color = Pal.suave) } }
    },
) {
    val ancho = esAncho(LocalAncho.current)
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Sitios", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
        LazyColumn(Modifier.weight(2f).fillMaxWidth()) {
            if (sitios.isEmpty()) item { Text("Aún no tienes sitios. Añade tu ubicación actual o elige un punto en el mapa: la app empezará a actuar al entrar en su zona.", color = Pal.suave) }
            items(sitios, key = { it.id }) { fila(it) }
            item { guia() }
        }
        // Tercio inferior: los dos botones, lado a lado.
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (mensaje.isNotBlank()) Text(mensaje, color = Pal.suave, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
            Row(Modifier.fillMaxWidth().then(if (ancho) Modifier.widthIn(max = 640.dp) else Modifier), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onActual, Modifier.weight(1f).heightIn(min = 64.dp), enabled = !buscando, contentPadding = PaddingValues(12.dp)) {
                    if (buscando) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.MyLocation, null)
                    Spacer(Modifier.width(8.dp)); Text("Añadir ubicación actual", textAlign = TextAlign.Center)
                }
                FilledTonalButton(onMapa, Modifier.weight(1f).heightIn(min = 64.dp), contentPadding = PaddingValues(12.dp)) {
                    Icon(Icons.Outlined.Map, null); Spacer(Modifier.width(8.dp)); Text("Seleccionar en el mapa", textAlign = TextAlign.Center)
                }
            }
        }
    }
}

typealias MapaComposable = @Composable (modifier: Modifier, punto: GeoPunto?, centro: GeoPunto, radio: Int, onPunto: (GeoPunto) -> Unit) -> Unit

/** Editor a pantalla completa: mapa ampliable (OpenStreetMap), punto, radio de 100 m a 5 km dibujado como círculo, nombre y tipo. */
@Composable
fun EditorSitio(
    inicial: GeoPunto?, centro: GeoPunto, onCerrar: () -> Unit,
    mapa: MapaComposable = { m, p, cen, r, f -> MapaOsm(m, p, cen, r, f) },
    enDialogo: Boolean = true,
    onGuardar: (nombre: String, tipo: String, punto: GeoPunto, radio: Int) -> Unit,
) {
    val cuerpo: @Composable () -> Unit = {
        var punto by remember { mutableStateOf(inicial) }
        var radio by remember { mutableIntStateOf(Zona.DEFECTO) }
        var nombre by remember { mutableStateOf(if (inicial != null) "" else "") }
        var tipo by remember { mutableStateOf("otro") }
        val ancho = esAncho(LocalAncho.current)
        val formulario: @Composable (Modifier) -> Unit = { m ->
            Column(m.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(nombre, { nombre = it.take(120) }, label = { Text("Nombre del sitio") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("casa" to "Casa", "super" to "Súper", "otro" to "Otro").forEach { (k, t) -> FilterChip(tipo == k, { tipo = k }, { Text(t) }) }
                }
                Text("Zona: " + Zona.texto(radio), fontWeight = FontWeight.Medium)
                Slider(radio.toFloat(), { radio = Zona.ajustar(it) }, valueRange = Zona.MIN.toFloat()..Zona.MAX.toFloat())
                Row { Text("100 m", color = Pal.suave, style = MaterialTheme.typography.labelSmall); Spacer(Modifier.weight(1f)); Text("5 km", color = Pal.suave, style = MaterialTheme.typography.labelSmall) }
                Text(if (punto == null) "Toca el mapa para marcar el punto. Pellizca para ampliar." else "La app empieza a actuar al entrar en el círculo.", color = Pal.suave)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onCerrar, Modifier.weight(1f)) { Text("Cancelar") }
                    Button({ punto?.let { onGuardar(nombre.trim(), tipo, it, radio) } }, Modifier.weight(1f), enabled = Zona.valido(punto) && Zona.nombreValido(nombre)) { Text("Guardar") }
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onCerrar) { Icon(Icons.Outlined.Close, "Cerrar") }
                    Text(if (inicial != null) "Sitio en tu ubicación actual" else "Elegir en el mapa", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                if (ancho) Row(Modifier.fillMaxSize()) {
                    mapa(Modifier.weight(1.6f).fillMaxHeight(), punto, punto ?: centro, radio) { punto = it }
                    formulario(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
                } else Column(Modifier.fillMaxSize()) {
                    mapa(Modifier.weight(1f).fillMaxWidth(), punto, punto ?: centro, radio) { punto = it }
                    formulario(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
                }
            }
        }
    }
    if (enDialogo) Dialog(onCerrar, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { cuerpo() } else cuerpo()
}

/** Mapa de OpenStreetMap (osmdroid): pellizcar para ampliar, tocar para poner el punto; el círculo es la zona del sitio. */
@Composable
fun MapaOsm(modifier: Modifier, punto: GeoPunto?, centro: GeoPunto, radio: Int, onPunto: (GeoPunto) -> Unit) {
    val c = LocalContext.current
    val primario = MaterialTheme.colorScheme.primary
    val alPunto by rememberUpdatedState(onPunto)
    val mapa = remember {
        org.osmdroid.config.Configuration.getInstance().apply {
            userAgentValue = c.packageName   // política de uso de las teselas de OSM: identificar la app
            load(c, c.getSharedPreferences("osmdroid", android.content.Context.MODE_PRIVATE))
        }
        org.osmdroid.views.MapView(c).apply {
            setTileSource(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.ALWAYS)
            controller.setZoom(if (punto != null) 15.5 else 13.0)
            controller.setCenter(org.osmdroid.util.GeoPoint(centro.lat, centro.lon))
            overlays.add(org.osmdroid.views.overlay.MapEventsOverlay(object : org.osmdroid.events.MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: org.osmdroid.util.GeoPoint) = true.also { alPunto(GeoPunto(p.latitude, p.longitude)) }
                override fun longPressHelper(p: org.osmdroid.util.GeoPoint) = true.also { alPunto(GeoPunto(p.latitude, p.longitude)) }
            }))
        }
    }
    val circulo = remember { org.osmdroid.views.overlay.Polygon(mapa) }
    val marca = remember { org.osmdroid.views.overlay.Marker(mapa).apply { setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_BOTTOM); title = "Sitio" } }
    DisposableEffect(Unit) { mapa.onResume(); onDispose { mapa.onPause(); mapa.onDetach() } }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        AndroidView({ mapa }, Modifier.fillMaxSize()) { m ->
            m.overlays.remove(circulo); m.overlays.remove(marca)
            if (punto != null) {
                val g = org.osmdroid.util.GeoPoint(punto.lat, punto.lon)
                circulo.points = org.osmdroid.views.overlay.Polygon.pointsAsCircle(g, radio.toDouble())
                circulo.fillPaint.color = primario.copy(alpha = 0.18f).toArgb()
                circulo.outlinePaint.color = primario.toArgb(); circulo.outlinePaint.strokeWidth = 4f
                marca.position = g
                m.overlays.add(circulo); m.overlays.add(marca)
            }
            m.invalidate()
        }
        Text("© OpenStreetMap", style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)).padding(4.dp))
    }
}

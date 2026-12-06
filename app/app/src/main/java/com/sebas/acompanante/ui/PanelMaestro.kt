@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.sebas.acompanante.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sebas.acompanante.alarma.Alarmas
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.SupervisionApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Mapa de solo lectura con el último punto y el rastro de 24 h; se inyecta (fake en capturas, osmdroid en el móvil). */
typealias MapaRastro = @Composable (Modifier, List<PuntoUbic>) -> Unit

val mapaRastroOsm: MapaRastro = { modifier, puntos -> MapaRastroOsm(modifier, puntos) }

/**
 * Panel maestro de supervisión (t49u), pantalla aparte, solo accesible si es_superadmin() es true.
 * Resumen de usuarios de Acompañante y ficha por usuario con tareas, sitios (por nombre), grupos, alarmas, alertas y ubicación.
 * Todo tras el fallback PGRST202/404: si la v3.4 aún no está aplicada, muestra «no disponible todavía».
 */
@Composable
fun PanelMaestro(onCerrar: () -> Unit, mapa: MapaRastro = mapaRastroOsm) {
    ProteccionCaptura()
    val c = LocalContext.current
    val api = remember { SupervisionApi(Settings(c)) }
    var resumen by remember { mutableStateOf<List<ResumenUsuario>?>(null) }
    var disponible by remember { mutableStateOf(true) }
    var cargando by remember { mutableStateOf(true) }
    var sel by remember { mutableStateOf<String?>(null) }
    var ficha by remember { mutableStateOf<FichaUsuario?>(null) }
    var fichaDisponible by remember { mutableStateOf(true) }
    var fichaCargando by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val r = withContext(Dispatchers.IO) { runCatching { api.resumen() }.getOrNull() }
        resumen = r; disponible = r != null; cargando = false
    }
    LaunchedEffect(sel) {
        val id = sel ?: return@LaunchedEffect
        fichaCargando = true; ficha = null
        val f = withContext(Dispatchers.IO) { runCatching { api.usuario(id) }.getOrNull() }
        ficha = f; fichaDisponible = f != null; fichaCargando = false
    }

    if (sel == null) PanelMaestroResumen(resumen.orEmpty(), disponible, cargando, { sel = it }, onCerrar, mapa)
    else FichaMaestro(ficha, fichaDisponible, fichaCargando, resumen?.firstOrNull { it.id == sel }, { sel = null }, mapa)
}

@Composable
private fun NoDisponible(texto: String = "El panel maestro no está disponible todavía. Se activará cuando el servidor tenga la supervisión (v3.4).") =
    Text(texto, color = Pal.aviso, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))

@Composable
private fun Cabecera(titulo: String, subtitulo: String?, atras: (() -> Unit)?) = Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    if (atras != null) IconButton(atras) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Volver") }
    Column { Text(titulo, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); if (subtitulo != null) Text(subtitulo, color = Pal.suave) }
}

@Composable
fun PanelMaestroResumen(usuarios: List<ResumenUsuario>, disponible: Boolean, cargando: Boolean, onUsuario: (String) -> Unit, onCerrar: () -> Unit, mapa: MapaRastro) {
    ProteccionCaptura()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Cabecera("Panel maestro", "Supervisión de la familia · ${usuarios.size} usuarios", onCerrar) }
            item { Text("Como administrador ves la actividad de cada usuario de Acompañante. Los usuarios lo saben: lo aceptaron en los términos.", color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
            if (cargando) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (!disponible) item { NoDisponible() }
            else if (usuarios.isEmpty()) item { Text("Aún no hay datos de usuarios.", color = Pal.suave) }
            items(usuarios, key = { it.id }) { u -> TarjetaResumen(u, onUsuario, mapa) }
        }
    }
}

@Composable
private fun TarjetaResumen(u: ResumenUsuario, onUsuario: (String) -> Unit, mapa: MapaRastro) {
    Card(onClick = { onUsuario(u.id) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(u.nombre.ifBlank { u.usuario }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    val estado = when {
                        !u.activo -> "Cuenta desactivada"
                        u.enLinea -> "En línea ahora"
                        u.ultimaConexion != null -> "Última conexión: ${MaestroLogica.horaLocal(u.ultimaConexion)}"
                        else -> "Sin conexión reciente"
                    }
                    Text(estado, color = if (u.enLinea) Pal.ok else Pal.suave, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.Outlined.ChevronRight, null)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("${u.tareasPendientes} tareas")
                Chip("${u.alarmasActivas} alarmas")
                Chip("${u.alertas24h} alertas 24 h")
            }
            if (u.ultima != null) {
                mapa(Modifier.fillMaxWidth().height(120.dp), listOf(u.ultima))
                Text("Última ubicación: ${MaestroLogica.horaLocal(u.ultima.fecha)}", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            } else Text("Sin ubicación reciente.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Chip(t: String) = AssistChip(onClick = {}, enabled = false, label = { Text(t, style = MaterialTheme.typography.labelMedium) })

private enum class Pestaña(val titulo: String) { TAREAS("Tareas"), SITIOS("Sitios"), GRUPOS("Grupos"), ALARMAS("Alarmas"), ALERTAS("Alertas"), UBICACION("Ubicación") }

@Composable
fun FichaMaestro(ficha: FichaUsuario?, disponible: Boolean, cargando: Boolean, resumen: ResumenUsuario?, onAtras: () -> Unit, mapa: MapaRastro) {
    ProteccionCaptura()
    val nombre = ficha?.nombre?.ifBlank { ficha.usuario } ?: resumen?.nombre?.ifBlank { resumen.usuario } ?: "Usuario"
    var tab by remember { mutableStateOf(Pestaña.TAREAS) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Cabecera(nombre, if (ficha != null) "@${ficha.usuario}" else null, onAtras) }
            when {
                cargando -> LinearProgressIndicator(Modifier.fillMaxWidth())
                !disponible || ficha == null -> NoDisponible("La ficha de este usuario no está disponible todavía (el servidor aún no tiene la supervisión v3.4).")
                else -> {
                    ScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 12.dp) {
                        Pestaña.entries.forEach { p -> Tab(tab == p, { tab = p }, text = { Text(p.titulo) }) }
                    }
                    Box(Modifier.weight(1f)) { when (tab) {
                        Pestaña.TAREAS -> ListaSimple(ficha.tareas.map { it.texto to GruposLogica.detalle(it).ifBlank { if (it.estado == "hecha") "Hecha" else "Pendiente" } }, "Sin tareas.")
                        Pestaña.SITIOS -> ListaSimple(ficha.sitios.map { it.nombre to "${tipoSitio(it.tipo)} · zona de ${it.radioM} m" }, "Sin sitios guardados.")
                        Pestaña.GRUPOS -> ListaSimple(ficha.grupos.map { it.nombre to ((if (it.tipo == "amigos") "Amigos" else "Familia") + " · ${it.miembros.size} miembros" + if (it.soyAdmin) " · admin" else "") }, "Sin grupos.")
                        Pestaña.ALARMAS -> ListaSimple(ficha.alarmas.map { "%02d:%02d".format(it.hora, it.minuto) + (if (it.etiqueta.isNotBlank()) " · ${it.etiqueta}" else "") to (Alarmas.textoDias(it.dias) + if (!it.activa) " · desactivada" else "") }, "Sin alarmas.")
                        Pestaña.ALERTAS -> ListaSimple(ficha.alertas.map { MaestroLogica.textoTipo(it.tipo) to MaestroLogica.horaLocal(it.fecha) }, "Sin alertas en los últimos 7 días.")
                        Pestaña.UBICACION -> UbicacionTab(ficha.ubicaciones, mapa)
                    } }
                }
            }
        }
    }
}

@Composable
private fun UbicacionTab(puntos: List<PuntoUbic>, mapa: MapaRastro) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (puntos.isEmpty()) { Text("Sin ubicación en las últimas 24 h.", color = Pal.suave); return }
        mapa(Modifier.fillMaxWidth().weight(1f), puntos)
        val ultimo = puntos.maxByOrNull { it.fecha ?: "" }
        Text("Último punto: ${MaestroLogica.horaLocal(ultimo?.fecha)} · ${puntos.size} puntos del recorrido de 24 h", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ListaSimple(filas: List<Pair<String, String>>, vacio: String) {
    if (filas.isEmpty()) { Text(vacio, color = Pal.suave, modifier = Modifier.padding(16.dp)); return }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(filas) { (t, sub) -> Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(12.dp)) { Text(t, fontWeight = FontWeight.Medium); if (sub.isNotBlank()) Text(sub, color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
        } }
    }
}

private fun tipoSitio(t: String) = when (t.lowercase()) { "casa" -> "Casa"; "super", "supermercado" -> "Supermercado"; else -> "Sitio" }

/** Mapa osmdroid de solo lectura: marcador en el último punto y polilínea con el rastro. */
@Composable
fun MapaRastroOsm(modifier: Modifier, puntos: List<PuntoUbic>) {
    val c = LocalContext.current
    val color = MaterialTheme.colorScheme.primary
    val mapa = remember {
        org.osmdroid.config.Configuration.getInstance().apply {
            userAgentValue = c.packageName
            load(c, c.getSharedPreferences("osmdroid", android.content.Context.MODE_PRIVATE))
        }
        org.osmdroid.views.MapView(c).apply {
            setTileSource(org.osmdroid.tileprovider.tilesource.TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
        }
    }
    val linea = remember { org.osmdroid.views.overlay.Polyline(mapa) }
    val marca = remember { org.osmdroid.views.overlay.Marker(mapa).apply { setAnchor(org.osmdroid.views.overlay.Marker.ANCHOR_CENTER, org.osmdroid.views.overlay.Marker.ANCHOR_BOTTOM) } }
    DisposableEffect(Unit) { mapa.onResume(); onDispose { mapa.onPause(); mapa.onDetach() } }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        AndroidView({ mapa }, Modifier.fillMaxSize()) { m ->
            m.overlays.remove(linea); m.overlays.remove(marca)
            val ordenados = puntos.sortedBy { it.fecha ?: "" }
            val geos = ordenados.map { org.osmdroid.util.GeoPoint(it.lat, it.lon) }
            if (geos.isNotEmpty()) {
                val ultimo = geos.last()
                m.controller.setZoom(16.0); m.controller.setCenter(ultimo)
                if (geos.size > 1) { linea.setPoints(geos); linea.outlinePaint.color = color.toArgb(); linea.outlinePaint.strokeWidth = 6f; m.overlays.add(linea) }
                marca.position = ultimo; marca.title = "Última ubicación"; m.overlays.add(marca)
            }
            m.invalidate()
        }
        Text("© OpenStreetMap", style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)).padding(4.dp))
    }
}

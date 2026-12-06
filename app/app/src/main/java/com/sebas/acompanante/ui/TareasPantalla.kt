@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sebas.acompanante.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.Backends
import com.sebas.acompanante.net.TareasBackend
import com.sebas.acompanante.net.GruposSupabase
import com.sebas.acompanante.sensors.SyncTareas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Una fila de la tabla de Tareas (independiente de Room para poder pintarla en capturas). */
data class FilaTarea(val id: String, val texto: String, val hecha: Boolean, val asignadaA: String, val detalle: String = "", val sitioId: String = "")

class AlmacenRoom(private val c: android.content.Context) : AlmacenTareas {
    override suspend fun anadida(id: String, texto: String, sitioId: String?, origen: String) = withContext(Dispatchers.IO) {
        AppDb.get(c).tasks().upsert(TaskEntity(id = id, texto = texto, idSitio = sitioId.orEmpty(), origen = origen, duenyo = cuentaActual(c), creada = System.currentTimeMillis()))
    }
    override suspend fun quitada(id: String) = withContext(Dispatchers.IO) { AppDb.get(c).tasks().borrar(id) }
}

@Composable
fun Tareas() {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    val tareas by remember { AppDb.get(c).tasks().observe(cuentaActual(c)) }.collectAsState(emptyList())
    val sitios by remember { AppDb.get(c).places().observe(cuentaActual(c)) }.collectAsState(emptyList())
    val backend = remember(s.asistenteDemo) { Backends.asistente(s) }
    val tareasRemotas = remember(s.asistenteDemo) { Backends.tareas(s) }
    val ctl = remember(backend) { AsistenteControlador(backend, tareasRemotas, AlmacenRoom(c), scope, recordar = { id, t -> s.chatUltimo = id; s.chatUltimoTexto = t }) }
    LaunchedEffect(ctl) { if (s.chatUltimo.isNotBlank()) ctl.reanudar(s.chatUltimo, s.chatUltimoTexto) }
    var texto by rememberSaveable { mutableStateOf("") }
    var aMano by remember { mutableStateOf(false) }
    var aviso by remember { mutableStateOf("") }
    val nombreSitio = sitios.associate { it.id to it.nombre }
    val filas = tareas.filter { it.estado != "cancelada" }.map { FilaTarea(it.id, it.texto, !it.pendiente, nombreSitio[it.idSitio] ?: if (it.idSitio.isBlank()) "Sin sitio" else "Sitio borrado", it.detalle, it.idSitio) }
    // v3: tareas del servidor (mías, para mí y compartidas del grupo) y grupos para asignar.
    var grupos by remember { mutableStateOf(emptyList<Grupo>()) }
    LaunchedEffect(Unit) {
        if (!s.asistenteDemo && s.sbAccess.isNotBlank()) withContext(Dispatchers.IO) {
            val g = GruposSupabase(s)
            runCatching { SyncTareas.desdeServidor(c, g.misTareas()) }
            runCatching { grupos = g.misGrupos() }
        }
    }
    var grupoSel by remember { mutableStateOf<String?>(null) }; var asignadoSel by remember { mutableStateOf<String?>(null) }

    fun remoto(id: String, f: TareasBackend.() -> Unit) { if (ChatLogica.esUuid(id)) scope.launch(Dispatchers.IO) { runCatching { tareasRemotas.f() }.onFailure { aviso = "Cambio guardado solo en este móvil: ${it.message}" } } }

    TareasContenido(
        filas = filas, estado = ctl.estado, texto = texto, onTexto = { texto = it.take(ChatLogica.MAX_TEXTO) },
        onEnviar = { scope.launch { if (ctl.enviar(texto)) texto = "" } },
        onAceptar = { scope.launch { ctl.aceptar(it) } }, onDescartar = { scope.launch { ctl.descartar(it) } }, onDeshacer = { scope.launch { ctl.deshacer(it) } },
        onAnadirAMano = { aMano = true }, aviso = aviso,
        sitios = sitios.map { it.id to it.nombre },
        onHecha = { f, v -> scope.launch(Dispatchers.IO) { AppDb.get(c).tasks().estado(f.id, if (v) "hecha" else "pendiente") }; remoto(f.id) { if (v) completar(f.id) else reabrir(f.id) } },
        onSitio = { f, sid -> scope.launch(Dispatchers.IO) { AppDb.get(c).tasks().asignar(f.id, sid.orEmpty()) }; remoto(f.id) { asignarSitio(f.id, sid) } },
        onBorrar = { f -> scope.launch(Dispatchers.IO) { AppDb.get(c).tasks().borrar(f.id) }; remoto(f.id) { borrar(f.id) } },
    )
    if (aMano) DialogoTareaAMano(sitios.map { it.id to it.nombre }, { aMano = false }, extra = {
        if (grupos.isNotEmpty()) SelectorPersona(grupos, s.cuentaId, grupoSel, asignadoSel) { gId, aId -> grupoSel = gId; asignadoSel = aId }
    }) { t, sid ->
        aMano = false
        val gId = grupoSel; val aId = asignadoSel; grupoSel = null; asignadoSel = null
        scope.launch {
            // Para una persona: grupo + asignado. Para todo el grupo: compartida (sin asignado). El sitio solo lo ve quien lo creó.
            val r = withContext(Dispatchers.IO) { runCatching { tareasRemotas.crear(t, sid, "app", aId, gId, gId != null && aId == null) } }
            val id = r.getOrNull() ?: ("loc_" + java.util.UUID.randomUUID())
            AlmacenRoom(c).anadida(id, t, sid, if (r.isSuccess) "app" else "local")
            aviso = if (r.isSuccess) "" else "Tarea guardada solo en este móvil: ${r.exceptionOrNull()?.message}"
        }
    }
}

/** Pantalla según el dibujo: arriba la tabla «Tareas | Asignada a…»; abajo, la caja de texto con Enviar y el panel «Asistente». */
@Composable
fun TareasContenido(
    filas: List<FilaTarea>, estado: EstadoAsistente, texto: String, onTexto: (String) -> Unit, onEnviar: () -> Unit,
    onAceptar: (PropuestaUi) -> Unit, onDescartar: (PropuestaUi) -> Unit, onDeshacer: (PropuestaUi) -> Unit,
    onAnadirAMano: () -> Unit, aviso: String = "",
    sitios: List<Pair<String, String>> = emptyList(),
    onHecha: (FilaTarea, Boolean) -> Unit = { _, _ -> }, onSitio: (FilaTarea, String?) -> Unit = { _, _ -> }, onBorrar: (FilaTarea) -> Unit = {},
    columnaAsignacion: String = "Asignada a…",
) {
    val ancho = esAncho(LocalAncho.current)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tareas", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onAnadirAMano) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("Añadir a mano") }
        }
        if (aviso.isNotBlank()) Text(aviso, color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        // Mitad superior: tabla de dos columnas separadas por una línea vertical.
        Card(Modifier.weight(1f).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("Tareas", Modifier.weight(0.6f), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                VerticalDivider(Modifier.padding(horizontal = 8.dp))
                Text(columnaAsignacion, Modifier.weight(0.4f), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
            if (filas.isEmpty()) Text("Aún no hay tareas. Escribe abajo lo que tienes que hacer y el asistente te ayuda a apuntarlo.", color = Pal.suave, modifier = Modifier.padding(12.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(filas, key = { it.id }) { f -> FilaTareaUi(f, sitios, onHecha, onSitio, onBorrar); HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)) }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
        // Mitad inferior: plegado = apilado; desplegado = lado a lado como en el dibujo.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (ancho) Row(Modifier.fillMaxSize()) {
                CajaTarea(texto, onTexto, onEnviar, estado, Modifier.weight(1f).fillMaxHeight())
                VerticalDivider(Modifier.padding(horizontal = 12.dp), thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
                PanelAsistente(estado, onAceptar, onDescartar, onDeshacer, Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CajaTarea(texto, onTexto, onEnviar, estado, Modifier.fillMaxWidth())
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                PanelAsistente(estado, onAceptar, onDescartar, onDeshacer, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun FilaTareaUi(f: FilaTarea, sitios: List<Pair<String, String>>, onHecha: (FilaTarea, Boolean) -> Unit, onSitio: (FilaTarea, String?) -> Unit, onBorrar: (FilaTarea) -> Unit) {
    var menu by remember { mutableStateOf(false) }; var menuSitio by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(0.6f), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(f.hecha, { onHecha(f, it) })
            Box {
                Column(Modifier.clickable { menu = true }.padding(vertical = 8.dp)) {
                    Text(f.texto, textDecoration = if (f.hecha) TextDecoration.LineThrough else null, color = if (f.hecha) Pal.suave else MaterialTheme.colorScheme.onSurface)
                    if (f.detalle.isNotBlank()) Text(f.detalle, style = MaterialTheme.typography.labelSmall, color = Pal.suave)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(if (f.hecha) "Volver a pendiente" else "Marcar hecha") }, { menu = false; onHecha(f, !f.hecha) })
                    DropdownMenuItem({ Text("Borrar") }, { menu = false; onBorrar(f) })
                }
            }
        }
        VerticalDivider(Modifier.padding(horizontal = 8.dp))
        Box(Modifier.weight(0.4f)) {
            Text(f.asignadaA, Modifier.clickable(enabled = sitios.isNotEmpty()) { menuSitio = true }.padding(vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (f.sitioId.isBlank()) Pal.suave else MaterialTheme.colorScheme.onSurface)
            DropdownMenu(menuSitio, { menuSitio = false }) {
                DropdownMenuItem({ Text("Sin sitio") }, { menuSitio = false; onSitio(f, null) })
                sitios.forEach { (id, n) -> DropdownMenuItem({ Text(n) }, { menuSitio = false; onSitio(f, id) }) }
            }
        }
    }
}

const val PISTA_TAREA = "Escribe aquí tu tarea o explica qué quieres/tienes que hacer para que el asistente te ayude"

@Composable
fun CajaTarea(texto: String, onTexto: (String) -> Unit, onEnviar: () -> Unit, estado: EstadoAsistente, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(texto, onTexto, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp), placeholder = { Text(PISTA_TAREA) }, minLines = 4,
            supportingText = { if (texto.length > ChatLogica.MAX_TEXTO - 200) Text("${texto.length}/${ChatLogica.MAX_TEXTO}") })
        Button(onEnviar, Modifier.align(Alignment.End), enabled = estado.disponible && !estado.esperando && texto.isNotBlank()) { Text("Enviar") }
    }
}

@Composable
fun PanelAsistente(estado: EstadoAsistente, onAceptar: (PropuestaUi) -> Unit, onDescartar: (PropuestaUi) -> Unit, onDeshacer: (PropuestaUi) -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Asistente", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        estado.pregunta?.let { Text("Tú: $it", style = MaterialTheme.typography.bodySmall, color = Pal.suave, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        when {
            estado.esperando -> Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text("Pensando…", style = MaterialTheme.typography.headlineSmall) }
            estado.respuesta != null -> Text(estado.respuesta, style = MaterialTheme.typography.headlineSmall, color = if (estado.fueraDeTema) Pal.suave else MaterialTheme.colorScheme.onSurface)
            estado.disponible && estado.aviso == null -> Text("Respuesta", style = MaterialTheme.typography.headlineSmall, color = Pal.suave)
        }
        if (estado.fueraDeTema) Text("Solo atiendo lo que tiene que ver con la app: tareas, sitios, grupos y recordatorios.", style = MaterialTheme.typography.bodySmall, color = Pal.suave)
        estado.aviso?.let { Text(it, color = if (estado.disponible) Pal.aviso else Pal.suave, style = MaterialTheme.typography.bodyLarge) }
        estado.propuestas.forEach { p ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                    Text(p.p.texto, fontWeight = FontWeight.Medium, textDecoration = if (p.fase == Fase.DESCARTADA) TextDecoration.LineThrough else null)
                    p.p.sitioNombre?.let { Text("En: $it", style = MaterialTheme.typography.labelSmall, color = Pal.suave) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (p.fase) {
                            Fase.PENDIENTE, Fase.ERROR -> {
                                AssistChip({ onAceptar(p) }, { Text(if (p.fase == Fase.ERROR) "Reintentar" else "Añadir") }, leadingIcon = { Icon(Icons.Outlined.Add, null) })
                                AssistChip({ onDescartar(p) }, { Text("Descartar") })
                            }
                            Fase.ANADIENDO -> AssistChip({}, { Text("Añadiendo…") }, enabled = false)
                            Fase.ANADIDA -> {
                                AssistChip({}, { Text("Añadida") }, leadingIcon = { Icon(Icons.Outlined.Check, null) })
                                if (p.tareaId != null) AssistChip({ onDeshacer(p) }, { Text("Deshacer") })
                            }
                            Fase.DESCARTADA -> Text("Descartada", style = MaterialTheme.typography.labelMedium, color = Pal.suave)
                        }
                    }
                    p.error?.let { Text(it, color = Pal.aviso, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
fun DialogoTareaAMano(sitios: List<Pair<String, String>>, onCerrar: () -> Unit, extra: @Composable ColumnScope.() -> Unit = {}, onGuardar: (String, String?) -> Unit) {
    var t by remember { mutableStateOf("") }; var sid by remember { mutableStateOf<String?>(null) }
    AlertDialog(onCerrar, confirmButton = { TextButton({ onGuardar(t.trim(), sid) }, enabled = t.trim().length in 1..500) { Text("Añadir") } },
        dismissButton = { TextButton(onCerrar) { Text("Cancelar") } }, title = { Text("Nueva tarea") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(t, { t = it.take(500) }, label = { Text("¿Qué hay que hacer?") }, modifier = Modifier.fillMaxWidth())
            Text("Asignada a (sitio donde se activa)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(sid == null, { sid = null }, { Text("Sin sitio") })
                sitios.forEach { (id, n) -> FilterChip(sid == id, { sid = id }, { Text(n) }) }
            }
            extra()
        } })
}

/** Para quién es la tarea: solo para mí, para una persona de un grupo, o compartida con todo el grupo (se completa una vez). */
@Composable
fun SelectorPersona(grupos: List<Grupo>, yo: String, grupo: String?, asignado: String?, onCambio: (String?, String?) -> Unit) {
    Text("Para quién", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(grupo == null, { onCambio(null, null) }, { Text("Solo para mí") })
        grupos.forEach { g ->
            FilterChip(grupo == g.id && asignado == null, { onCambio(g.id, null) }, { Text("Todo «${g.nombre}»") })
            g.miembros.filter { it.id != yo }.forEach { m -> FilterChip(grupo == g.id && asignado == m.id, { onCambio(g.id, m.id) }, { Text(m.nombre.ifBlank { m.usuario }) }) }
        }
    }
    if (grupo != null) Text(if (asignado == null) "La verá todo el grupo y la puede completar cualquiera (una sola vez)." else "Solo la veréis tú y esa persona.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
}

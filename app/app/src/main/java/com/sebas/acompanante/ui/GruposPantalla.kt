@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sebas.acompanante.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.data.Sesion
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.*
import com.sebas.acompanante.sensors.Cercania
import com.sebas.acompanante.sensors.Permisos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Acciones de la pantalla Grupos (la versión real llama a Supabase; las capturas pasan lambdas vacías). */
data class AccionesGrupo(
    val crear: (String, String) -> Unit = { _, _ -> }, val unirse: (String) -> Unit = {},
    val nuevaClave: (Grupo) -> Unit = {}, val invitar: (Grupo, String) -> Unit = { _, _ -> },
    val quitar: (Grupo, Miembro) -> Unit = { _, _ -> }, val hacerAdmin: (Grupo, Miembro) -> Unit = { _, _ -> },
    val salir: (Grupo) -> Unit = {}, val borrar: (Grupo) -> Unit = {},
    val compartir: (Grupo, Boolean) -> Unit = { _, _ -> }, val invisible: (Grupo, Invisible?) -> Unit = { _, _ -> },
    val soloConTareas: (Grupo, Boolean) -> Unit = { _, _ -> },
    val aceptarInv: (Invitacion) -> Unit = {}, val rechazarInv: (Invitacion) -> Unit = {},
    val comprobar: () -> Unit = {},
)

@Composable
fun Grupos() {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    val demo = s.asistenteDemo || s.sbAccess.isBlank()
    val falsos = remember { GruposFalsos(s.cuentaId.ifBlank { "yo" }) }
    val g: GruposBackend = remember(demo) { if (demo) falsos else GruposSupabase(s) }
    val inv: InvitacionesBackend = remember(demo) { if (demo) falsos else InvitacionesSupabase(s) }
    var grupos by remember { mutableStateOf(emptyList<Grupo>()) }
    var invitaciones by remember { mutableStateOf(emptyList<Invitacion>()) }
    var sel by remember { mutableStateOf<String?>(null) }
    var clave by remember { mutableStateOf<Pair<String, ClaveInvitacion>?>(null) }
    var msg by remember { mutableStateOf("") }
    var cargando by remember { mutableStateOf(true) }
    val bg = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    suspend fun recargar() {
        withContext(Dispatchers.IO) {
            runCatching { grupos = g.misGrupos() }.onFailure { msg = it.message ?: "Error" }
            runCatching { invitaciones = inv.misInvitaciones() }
        }
        cargando = false
        Cercania.programar(c, !demo && grupos.isNotEmpty())
    }
    fun hacer(ok: String = "", f: suspend () -> Unit) = scope.launch {
        msg = runCatching { withContext(Dispatchers.IO) { f() }; ok }.getOrElse { it.message ?: "Error" }
        recargar()
    }
    val version = Sesion.gruposVersion.intValue
    LaunchedEffect(demo, version) {
        recargar()
        if (Sesion.irAGrupos.value) { Sesion.irAGrupos.value = false
            grupos.firstOrNull()?.let { msg = "Ya estás en «${it.nombre}»: entraste con su invitación." } }
    }

    GruposContenido(grupos, invitaciones, sel, { sel = it }, clave?.takeIf { it.first == sel }?.second, msg, cargando, demo, yo = s.cuentaId, a =
        AccionesGrupo(
            crear = { n, t -> hacer { val (id, k) = g.crear(n, t); sel = id; clave = id to ClaveInvitacion(k, null, null) } },
            unirse = { k -> hacer("Te has unido al grupo.") { g.unirse(k) } },
            nuevaClave = { gr -> hacer { clave = gr.id to inv.nuevaClave(gr.id) } },
            invitar = { gr, u -> hacer("Invitación enviada a $u: tiene que aceptarla en su móvil.") { g.anadirMiembro(gr.id, u) } },
            quitar = { gr, m -> hacer("${m.nombre} ya no está en el grupo.") { g.quitarMiembro(gr.id, m.id) } },
            hacerAdmin = { gr, m -> hacer("${m.nombre} es ahora administrador.") { g.transferirAdmin(gr.id, m.id) } },
            salir = { gr -> hacer("Has salido de «${gr.nombre}».") { g.salir(gr.id); sel = null } },
            borrar = { gr -> hacer("Grupo borrado.") { g.borrar(gr.id); sel = null } },
            compartir = { gr, on ->
                if (on && Build.VERSION.SDK_INT >= 29 && Permisos.ubicacion(c) && !Permisos.segundoPlano(c)) bg.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                hacer(if (on) "Compartes tu zona aproximada con «${gr.nombre}»." else "Ya no compartes tu ubicación con «${gr.nombre}».") { g.compartir(gr.id, on) } },
            invisible = { gr, o -> hacer(if (o == null) "Vuelves a ser visible." else "Invisible ${GruposLogica.textoHasta(GruposLogica.invisibleHasta(o))}.") {
                g.fijarVisibilidad(gr.id, o?.let { GruposLogica.invisibleHasta(it) }, null) } },
            soloConTareas = { gr, on -> hacer { g.fijarVisibilidad(gr.id, gr.invisibleHasta, on) } },
            aceptarInv = { i -> hacer("Ya estás en «${i.grupoNombre}».") { inv.aceptar(i.id) } },
            rechazarInv = { i -> hacer("Invitación rechazada.") { inv.rechazar(i.id) } },
            comprobar = { scope.launch { val n = Cercania.vuelta(c); msg = if (n == 0) "Nadie con tareas contigo está cerca ahora." else "$n avisos nuevos." } },
        ))
}

@Composable
fun GruposContenido(
    grupos: List<Grupo>, invitaciones: List<Invitacion>, sel: String?, onSel: (String?) -> Unit, clave: ClaveInvitacion?,
    mensaje: String, cargando: Boolean, demo: Boolean, a: AccionesGrupo, yo: String = "",
) {
    val ancho = esAncho(LocalAncho.current)
    val g = grupos.firstOrNull { it.id == sel }
    if (ancho) Row(Modifier.fillMaxSize()) {
        ListaGrupos(grupos, invitaciones, sel, onSel, mensaje, cargando, demo, a, Modifier.width(360.dp).fillMaxHeight())
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (g != null) DetalleGrupo(g, clave, a, yo, null)
            else Text("Elige un grupo para ver sus miembros y tu privacidad.", color = Pal.suave, modifier = Modifier.align(Alignment.Center).padding(24.dp))
        }
    } else if (g != null) DetalleGrupo(g, clave, a, yo) { onSel(null) }
    else ListaGrupos(grupos, invitaciones, sel, onSel, mensaje, cargando, demo, a, Modifier.fillMaxSize())
}

@Composable
private fun ListaGrupos(grupos: List<Grupo>, invitaciones: List<Invitacion>, sel: String?, onSel: (String?) -> Unit, mensaje: String, cargando: Boolean, demo: Boolean, a: AccionesGrupo, m: Modifier) {
    var crear by remember { mutableStateOf(false) }; var unirse by remember { mutableStateOf(false) }
    LazyColumn(m.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Grupos", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Text("Familia o amigos: tareas para una persona o para todo el grupo, y avisos cuando alguien con quien tienes algo pendiente está cerca.", color = Pal.suave) }
        if (demo) item { Text("Modo demostración: los grupos no salen del móvil.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ crear = true }, Modifier.weight(1f)) { Text("Crear grupo") }
            OutlinedButton({ unirse = true }, Modifier.weight(1f)) { Text("Unirme con código") }
        } }
        if (mensaje.isNotBlank()) item { Text(mensaje, color = Pal.suave) }
        if (invitaciones.isNotEmpty()) {
            item { Text("INVITACIONES", style = MaterialTheme.typography.labelMedium, color = Pal.suave) }
            items(invitaciones, key = { it.id }) { i -> Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text("${i.deNombre} te invita a «${i.grupoNombre}»", fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ a.aceptarInv(i) }) { Text("Aceptar") }; TextButton({ a.rechazarInv(i) }) { Text("Rechazar") } }
                } } }
        }
        if (cargando) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (grupos.isEmpty()) item { Text("Aún no estás en ningún grupo.", color = Pal.suave) }
        items(grupos, key = { it.id }) { g ->
            val elegido = g.id == sel
            Card(Modifier.fillMaxWidth().clickable { onSel(g.id) }, colors = CardDefaults.cardColors(containerColor = if (elegido) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Group, null); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.nombre, fontWeight = FontWeight.Bold)
                        Text(listOfNotNull(if (g.tipo == "amigos") "Amigos" else "Familia", "${g.miembros.size} miembros", if (g.soyAdmin) "admin" else null,
                            if (g.invisibleHasta != null) "invisible" else if (g.comparto) "compartes zona" else "no compartes").joinToString(" · "), color = Pal.suave, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item { GuiaBateria("Los avisos de cercanía se comprueban cada 15 minutos aunque no abras la app; Samsung no debe dormirla.") }
        item { TextButton(a.comprobar) { Text("Comprobar cercanía ahora") } }
    }
    if (crear) DialogoCrearGrupo({ crear = false }) { n, t -> crear = false; a.crear(n, t) }
    if (unirse) DialogoTexto("Unirme a un grupo", "Clave de invitación", "Te la da el administrador del grupo. Caduca y tiene un número de usos.", { unirse = false },
        valido = GruposLogica::claveValida) { unirse = false; a.unirse(GruposLogica.normalizarClave(it)) }
}

@Composable
private fun DetalleGrupo(g: Grupo, clave: ClaveInvitacion?, a: AccionesGrupo, yo: String, atras: (() -> Unit)?) {
    var invitar by remember { mutableStateOf(false) }; var confirmar by remember { mutableStateOf<String?>(null) }
    val portapapeles = LocalClipboardManager.current
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) {
            if (atras != null) IconButton(atras) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Volver") }
            Column { Text(g.nombre, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text((if (g.tipo == "amigos") "Amigos" else "Familia") + if (g.soyAdmin) " · eres administrador" else "", color = Pal.suave) }
        } }
        if (g.soyAdmin) item { Tarjeta2("Invitar") {
            if (clave != null) {
                Text(clave.clave, fontFamily = FontFamily.Monospace, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(if (clave.caduca != null) "Caduca ${GruposLogica.textoHasta(clave.caduca)} · ${clave.usos} usos" else "Clave fija (el servidor aún no tiene claves con caducidad).", color = Pal.suave)
                Text("Pásala en persona o por un canal privado. Solo se muestra ahora.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
                Text(TEXTO_CLAVE_REGISTRO, style = MaterialTheme.typography.bodySmall)
                TextButton({ portapapeles.setText(AnnotatedString(clave.clave)) }) { Text("Copiar") }
            } else if (g.claveCaduca != null) Text("Hay una clave activa hasta ${GruposLogica.textoHasta(g.claveCaduca)}" + (g.claveUsos?.let { " ($it usos restantes)" } ?: "") + ". " + TEXTO_CLAVE_REGISTRO, color = Pal.suave)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ a.nuevaClave(g) }) { Text("Nueva clave (48 h)") }
                OutlinedButton({ invitar = true }) { Text("Invitar por usuario") }
            }
        } }
        item { Tarjeta2("Miembros") {
            g.miembros.forEach { m -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(m.nombre.ifBlank { m.usuario }, fontWeight = FontWeight.Medium); Text("@${m.usuario}" + if (m.admin) " · admin" else "", color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
                if (g.soyAdmin && m.id != yo && !m.admin) { TextButton({ a.hacerAdmin(g, m) }) { Text("Hacer admin") }; TextButton({ a.quitar(g, m) }) { Text("Quitar") } }
            } }
        } }
        item { Tarjeta2("Mi privacidad en este grupo") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Compartir mi zona aproximada"); Text("Desactivado por defecto. Se redondea a unos 300 m, caduca sola y nadie ve un mapa: solo sirve para avisar de tareas pendientes entre los dos.", color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
                Switch(g.comparto, { a.compartir(g, it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Solo si tengo tareas con alguien del grupo", Modifier.weight(1f)); Switch(g.soloConTareas ?: true, { a.soloConTareas(g, it) }, enabled = g.comparto)
            }
            Text(if (g.invisibleHasta != null) "Invisible ${GruposLogica.textoHasta(g.invisibleHasta)}" else "Invisible hasta…", fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Invisible.entries.forEach { o -> FilterChip(false, { a.invisible(g, o) }, { Text(o.texto) }) }
                if (g.invisibleHasta != null) FilterChip(true, { a.invisible(g, null) }, { Text("Volver a ser visible") })
            }
        } }
        item { Tarjeta2("Salir") {
            val puede = GruposLogica.puedeSalir(g, yo)
            if (!puede) Text("Eres el único administrador: pasa el papel de admin a otra persona antes de salir.", color = Pal.suave)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ confirmar = "salir" }, enabled = puede) { Text("Salir del grupo") }
                if (g.soyAdmin) TextButton({ confirmar = "borrar" }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Borrar grupo") }
            }
        } }
    }
    if (invitar) DialogoTexto("Invitar por usuario", "Usuario", "Le llegará una invitación que tiene que aceptar.", { invitar = false }, valido = { Credenciales.errorUsuario(it) == null }) { invitar = false; a.invitar(g, it) }
    confirmar?.let { q -> AlertDialog({ confirmar = null }, confirmButton = { TextButton({ confirmar = null; if (q == "salir") a.salir(g) else a.borrar(g) }) { Text(if (q == "salir") "Salir" else "Borrar") } },
        dismissButton = { TextButton({ confirmar = null }) { Text("Cancelar") } },
        title = { Text(if (q == "salir") "¿Salir de «${g.nombre}»?" else "¿Borrar «${g.nombre}» para todos?") },
        text = { Text(if (q == "salir") "Tus tareas con el grupo dejan de verse para los demás." else "Se borran el grupo, sus miembros y sus tareas compartidas.") }) }
}

@Composable
private fun Tarjeta2(titulo: String, content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(titulo.uppercase(), style = MaterialTheme.typography.labelMedium, color = Pal.suave); content() }
    }

@Composable
private fun DialogoCrearGrupo(onCerrar: () -> Unit, onCrear: (String, String) -> Unit) {
    var n by remember { mutableStateOf("") }; var t by remember { mutableStateOf("familia") }
    AlertDialog(onCerrar, confirmButton = { TextButton({ onCrear(n.trim(), t) }, enabled = GruposLogica.nombreValido(n)) { Text("Crear") } },
        dismissButton = { TextButton(onCerrar) { Text("Cancelar") } }, title = { Text("Nuevo grupo") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(n, { n = it.take(60) }, label = { Text("Nombre") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FilterChip(t == "familia", { t = "familia" }, { Text("Familia") }); FilterChip(t == "amigos", { t = "amigos" }, { Text("Amigos") }) }
        } })
}

@Composable
private fun DialogoTexto(titulo: String, etiqueta: String, ayuda: String, onCerrar: () -> Unit, valido: (String) -> Boolean, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    AlertDialog(onCerrar, confirmButton = { TextButton({ onOk(v.trim()) }, enabled = valido(v.trim())) { Text("Aceptar") } },
        dismissButton = { TextButton(onCerrar) { Text("Cancelar") } }, title = { Text(titulo) },
        text = { Column { OutlinedTextField(v, { v = it.take(64) }, label = { Text(etiqueta) }, singleLine = true); Text(ayuda, color = Pal.suave, style = MaterialTheme.typography.bodySmall) } })
}

/** v3.2: la invitación de un grupo también vale como «código de familia» al crear la cuenta. */
const val TEXTO_CLAVE_REGISTRO = "Sirve para unirse desde Grupos y también para crear una cuenta nueva: quien la escriba al registrarse entra directamente en este grupo."

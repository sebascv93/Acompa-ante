@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.sebas.acompanante.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

enum class SeccionAdmin(val texto: String) { CODIGO("Código"), USUARIOS("Usuarios"), FUNCIONES("Funciones") }

/** Un valor secreto que se enseña UNA vez (código de familia o contraseña temporal). Nunca se guarda ni se restaura al girar la pantalla. */
data class SecretoAdmin(val titulo: String, val valor: String, val aviso: String, val textoCompartir: String)

/** Acciones del panel (la versión real llama a Supabase; las capturas pasan lambdas vacías). */
data class AccionesAdmin(
    val rotarCodigo: () -> Unit = {}, val olvidarSecreto: () -> Unit = {},
    val setActivo: (UsuarioAdmin, Boolean) -> Unit = { _, _ -> },
    val resetPassword: (UsuarioAdmin) -> Unit = {},
    val verFunciones: (UsuarioAdmin?) -> Unit = {},
    val setFuncion: (String, Boolean) -> Unit = { _, _ -> },
    val recargar: () -> Unit = {},
)

/** Copia al portapapeles marcando el contenido como sensible (Android 13+ lo oculta en la vista previa). */
fun copiarSecreto(c: Context, etiqueta: String, texto: String) {
    val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(etiqueta, texto)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    cm.setPrimaryClip(clip)
}

fun compartirTexto(c: Context, texto: String) {
    val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, texto) }
    c.startActivity(Intent.createChooser(i, "Compartir").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun Admin() {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    val b: AdminBackend = remember { AdminSupabase(s) }
    var seccion by rememberSaveable { mutableStateOf(SeccionAdmin.CODIGO) }
    var usuarios by remember { mutableStateOf(emptyList<UsuarioAdmin>()) }
    var cargando by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf("") }
    var secreto by remember { mutableStateOf<SecretoAdmin?>(null) }
    var resetDisponible by remember { mutableStateOf(true) }
    var ambito by remember { mutableStateOf<UsuarioAdmin?>(null) }
    var funciones by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    DisposableEffect(Unit) { onDispose { secreto = null } }   // el secreto no sobrevive a salir de la pestaña

    fun cargarFunciones(u: UsuarioAdmin?) { scope.launch {
        ambito = u
        runCatching { withContext(Dispatchers.IO) { b.funciones(u?.id) } }.onSuccess { funciones = it }.onFailure { msg = it.message ?: "Error" }
    } }
    fun recargar() { scope.launch {
        cargando = true
        runCatching { withContext(Dispatchers.IO) { b.usuarios() } }.onSuccess { usuarios = it }.onFailure { msg = it.message ?: "Error" }
        cargando = false
    } }
    LaunchedEffect(Unit) { recargar(); cargarFunciones(null) }

    AdminContenido(seccion, { seccion = it; msg = ""; secreto = null }, usuarios, cargando, msg, secreto, ambito, funciones, resetDisponible, s.cuentaId, AccionesAdmin(
        rotarCodigo = { scope.launch {
            msg = ""
            runCatching { withContext(Dispatchers.IO) { b.rotarCodigoFamilia() } }
                .onSuccess { secreto = SecretoAdmin("Código de familia nuevo", it, "El código anterior ya no funciona. Este se enseña solo ahora: cópialo o compártelo antes de salir.", AdminLogica.textoCompartirCodigo(it)) }
                .onFailure { msg = it.message ?: "Error" }
        } },
        olvidarSecreto = { secreto = null },
        setActivo = { u, on -> scope.launch {
            runCatching { withContext(Dispatchers.IO) { b.setActivo(u.id, on) } }
                .onSuccess { msg = if (on) "${u.nombre.ifBlank { u.usuario }} puede volver a entrar." else "${u.nombre.ifBlank { u.usuario }} ya no puede entrar." }
                .onFailure { msg = it.message ?: "Error" }
            recargar()
        } },
        resetPassword = { u -> scope.launch {
            runCatching { withContext(Dispatchers.IO) { b.resetPassword(u.id) } }
                .onSuccess { secreto = SecretoAdmin("Contraseña temporal de @${u.usuario}", it, "Se enseña solo ahora. Díctasela en persona: tendrá que cambiarla al entrar.", AdminLogica.textoCompartirPassword(u.usuario, it)) }
                .onFailure { if (it.esNoDisponible()) resetDisponible = false; msg = it.message ?: "Error" }
        } },
        verFunciones = { u -> seccion = SeccionAdmin.FUNCIONES; secreto = null; cargarFunciones(u) },
        setFuncion = { clave, on -> scope.launch {
            val antes = funciones
            funciones = funciones + (clave to on)
            runCatching { withContext(Dispatchers.IO) { b.setFuncion(clave, ambito?.id, on) } }
                .onFailure { funciones = antes; msg = it.message ?: "Error" }
        } },
        recargar = { recargar(); cargarFunciones(ambito) },
    ))
}

@Composable
fun AdminContenido(
    seccion: SeccionAdmin, onSeccion: (SeccionAdmin) -> Unit, usuarios: List<UsuarioAdmin>, cargando: Boolean, mensaje: String,
    secreto: SecretoAdmin?, ambito: UsuarioAdmin?, funciones: Map<String, Boolean>, resetDisponible: Boolean, yo: String, a: AccionesAdmin,
    ahora: Instant = Instant.now(),
) {
    ProteccionCaptura()
    var consulta by rememberSaveable { mutableStateOf("") }
    var confirmarRotar by remember { mutableStateOf(false) }
    var confirmarActivo by remember { mutableStateOf<Pair<UsuarioAdmin, Boolean>?>(null) }
    var confirmarReset by remember { mutableStateOf<UsuarioAdmin?>(null) }
    val filtrados = remember(usuarios, consulta) { AdminLogica.filtrar(usuarios, consulta) }

    LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Admin", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Administrador general: código de familia, usuarios y funciones. Solo tú ves esta pestaña.", color = Pal.suave)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SeccionAdmin.entries.forEachIndexed { i, s -> SegmentedButton(seccion == s, { onSeccion(s) }, SegmentedButtonDefaults.itemShape(i, SeccionAdmin.entries.size)) { Text(s.texto) } }
            }
            if (mensaje.isNotBlank()) Text(mensaje, color = if (mensaje.contains("disponible todavía")) Pal.aviso else MaterialTheme.colorScheme.error)
        } }
        when (seccion) {
            SeccionAdmin.CODIGO -> item(span = { GridItemSpan(maxLineSpan) }) { SeccionCodigo(secreto, a, { confirmarRotar = true }) }
            SeccionAdmin.USUARIOS -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedTextField(consulta, { consulta = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Buscar por nombre, usuario o grupo") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) })
                }
                if (cargando) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (filtrados.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (usuarios.isEmpty()) "No hay usuarios todavía (o el servidor aún no lo permite)." else "Nadie coincide con «$consulta».", color = Pal.suave) }
                items(filtrados, key = { it.id }) { u -> TarjetaUsuario(u, yo, ahora, resetDisponible, a, { confirmarActivo = u to it }, { confirmarReset = u }) }
            }
            SeccionAdmin.FUNCIONES -> seccionFunciones(usuarios, ambito, funciones, a)
        }
    }

    if (confirmarRotar) AlertDialog({ confirmarRotar = false }, title = { Text("¿Generar un código nuevo?") },
        text = { Text("El código de familia actual dejará de funcionar. Quien aún no se haya registrado necesitará el nuevo.") },
        confirmButton = { TextButton({ confirmarRotar = false; a.rotarCodigo() }) { Text("Generar") } },
        dismissButton = { TextButton({ confirmarRotar = false }) { Text("Cancelar") } })
    confirmarActivo?.let { (u, on) -> AlertDialog({ confirmarActivo = null }, title = { Text(if (on) "¿Activar a ${u.nombre.ifBlank { u.usuario }}?" else "¿Desactivar a ${u.nombre.ifBlank { u.usuario }}?") },
        text = { Text(if (on) "Podrá volver a entrar en Acompañante." else "No podrá entrar en Acompañante ni usar sus funciones hasta que la actives otra vez. No se borra nada.") },
        confirmButton = { TextButton({ confirmarActivo = null; a.setActivo(u, on) }) { Text(if (on) "Activar" else "Desactivar") } },
        dismissButton = { TextButton({ confirmarActivo = null }) { Text("Cancelar") } }) }
    confirmarReset?.let { u -> AlertDialog({ confirmarReset = null }, title = { Text("¿Restablecer la contraseña de ${u.nombre.ifBlank { u.usuario }}?") },
        text = { Text("Se crea una contraseña temporal que verás una sola vez. La actual deja de valer y tendrá que cambiarla al entrar.") },
        confirmButton = { TextButton({ confirmarReset = null; a.resetPassword(u) }) { Text("Restablecer") } },
        dismissButton = { TextButton({ confirmarReset = null }) { Text("Cancelar") } }) }
    // La contraseña temporal sale en un diálogo; el código de familia, en su tarjeta.
    // El diálogo es otra ventana: SecureOn, no basta el flag de la Activity.
    if (secreto != null && seccion != SeccionAdmin.CODIGO) AlertDialog(
        { a.olvidarSecreto() },
        title = { Text(secreto.titulo) },
        text = { ContenidoSecreto(secreto, a) },
        confirmButton = { TextButton(a.olvidarSecreto) { Text("Ya la he anotado") } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}

@Composable
private fun ContenidoSecreto(secreto: SecretoAdmin, a: AccionesAdmin) {
    ProteccionCaptura()
    val c = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(secreto.valor, Modifier.fillMaxWidth(), fontFamily = FontFamily.Monospace, fontSize = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.primary)
        Text(secreto.aviso, color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ copiarSecreto(c, secreto.titulo, secreto.valor) }) { Text("Copiar") }
            OutlinedButton({ compartirTexto(c, secreto.textoCompartir) }) { Text("Compartir") }
        }
    }
}


@Composable
private fun SeccionCodigo(secreto: SecretoAdmin?, a: AccionesAdmin, pedirGenerar: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TarjetaAdmin("Código de familia") {
            Text("Es el código que pide la app al crear una cuenta. Solo se guarda cifrado: no se puede volver a ver, así que si lo pierdes genera uno nuevo.", color = Pal.suave)
            if (secreto != null) {
                ContenidoSecreto(secreto, a)
                TextButton(a.olvidarSecreto) { Text("Ya lo he guardado") }
            } else Button(pedirGenerar, Modifier.fillMaxWidth()) { Text("Generar código nuevo") }
            Text("Al generar uno nuevo, el anterior deja de funcionar.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TarjetaUsuario(u: UsuarioAdmin, yo: String, ahora: Instant, resetDisponible: Boolean, a: AccionesAdmin, activar: (Boolean) -> Unit, reset: () -> Unit) {
    val soyYo = u.id == yo
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(u.nombre.ifBlank { u.usuario } + if (soyYo) " (tú)" else "", fontWeight = FontWeight.Bold)
                    Text("@${u.usuario}", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
                }
                Text(if (u.activo) "Activa" else "Desactivada", color = if (u.activo) Pal.ok else MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            }
            Text(AdminLogica.resumenAcceso(u, ahora) + if (u.grupos.isNotEmpty()) " · " + u.grupos.joinToString(", ") else " · sin grupos", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (u.activo) OutlinedButton({ activar(false) }, enabled = !soyYo) { Text("Desactivar") } else Button({ activar(true) }) { Text("Activar") }
                OutlinedButton(reset, enabled = resetDisponible) { Text("Restablecer contraseña") }
                TextButton({ a.verFunciones(u) }) { Text("Funciones") }
            }
            if (soyYo) Text("No puedes desactivar tu propia cuenta.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            if (!resetDisponible) Text("Restablecer la contraseña no está disponible todavía.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun androidx.compose.foundation.lazy.grid.LazyGridScope.seccionFunciones(usuarios: List<UsuarioAdmin>, ambito: UsuarioAdmin?, funciones: Map<String, Boolean>, a: AccionesAdmin) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        var abierto by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Interruptores para:", color = Pal.suave, style = MaterialTheme.typography.labelMedium)
            Box {
                OutlinedButton({ abierto = true }, Modifier.fillMaxWidth()) { Text(if (ambito == null) "Todos los usuarios (global)" else "${ambito.nombre.ifBlank { ambito.usuario }} (@${ambito.usuario})", Modifier.weight(1f)); Text("▾") }
                DropdownMenu(abierto, { abierto = false }) {
                    DropdownMenuItem({ Text("Todos los usuarios (global)") }, { abierto = false; a.verFunciones(null) })
                    usuarios.forEach { u -> DropdownMenuItem({ Text("${u.nombre.ifBlank { u.usuario }} (@${u.usuario})") }, { abierto = false; a.verFunciones(u) }) }
                }
            }
            Text(if (ambito == null) "Lo que apagues aquí se apaga para todos, salvo para quien tenga su propio valor." else "El valor de esta persona manda sobre el global.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        }
    }
    val cat = AdminLogica.catalogo(funciones)
    item(span = { GridItemSpan(maxLineSpan) }) { Text("FUNCIONES", style = MaterialTheme.typography.labelMedium, color = Pal.suave) }
    items(cat.filter { !it.esCampo }, key = { it.clave }) { f -> FilaFuncion(f, funciones[f.clave] ?: true, a) }
    item(span = { GridItemSpan(maxLineSpan) }) { Text("CAMPOS", style = MaterialTheme.typography.labelMedium, color = Pal.suave) }
    items(cat.filter { it.esCampo }, key = { it.clave }) { f -> FilaFuncion(f, funciones[f.clave] ?: true, a) }
}

@Composable
private fun FilaFuncion(f: FuncionAdmin, activa: Boolean, a: AccionesAdmin) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(f.nombre, fontWeight = FontWeight.Medium); Text(f.descripcion, color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
            Switch(activa, { a.setFuncion(f.clave, it) })
        }
    }
}

@Composable
private fun TarjetaAdmin(titulo: String, content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(titulo.uppercase(), style = MaterialTheme.typography.labelMedium, color = Pal.suave); content() }
    }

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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.net.*
import java.time.Instant

enum class SeccionAdmin(val texto: String) { CODIGO("Código"), USUARIOS("Usuarios"), FUNCIONES("Funciones") }

/**
 * Código de familia o contraseña temporal. No va al estado guardado de la pantalla (ahí quedaría en disco):
 * vive en el ViewModel, en memoria, hasta que quien administra pulsa que ya lo anotó. Por eso sobrevive a
 * salir de la pestaña y a girar el móvil, y se pierde si el proceso muere.
 */
data class SecretoAdmin(val titulo: String, val valor: String, val aviso: String, val textoCompartir: String, val esCodigo: Boolean = true)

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
    val c = LocalContext.current
    val s = remember { Settings(c) }
    val backend = remember { AdminSupabase(s) }
    // ViewModel de la actividad: al cambiar de pestaña este composable desaparece, el ViewModel no.
    val vm: AdminViewModel = viewModel(factory = AdminViewModel.fabrica(backend))
    val e = vm.estado
    LaunchedEffect(Unit) { vm.alEntrar() }
    AdminContenido(
        e.seccion, vm::elegirSeccion, e.usuarios, e.cargandoUsuarios, e.mensaje, e.secreto, e.ambito, e.funciones,
        e.rpcDisponible, s.cuentaId,
        AccionesAdmin(
            rotarCodigo = vm::rotarCodigo, olvidarSecreto = vm::olvidarSecreto, setActivo = vm::setActivo,
            resetPassword = vm::resetPassword, verFunciones = vm::verFunciones, setFuncion = vm::setFuncion,
            recargar = vm::recargarTodo,
        ),
        funcionesListas = e.funcionesListas, rotando = e.rotando, reseteando = e.reseteando,
        ocupadosActivo = e.ocupadosActivo, ocupadasFuncion = e.ocupadasFuncion, errorInterruptores = e.errorInterruptores,
        cargandoFunciones = e.cargandoFunciones,
    )
}

@Composable
fun AdminContenido(
    seccion: SeccionAdmin, onSeccion: (SeccionAdmin) -> Unit, usuarios: List<UsuarioAdmin>, cargando: Boolean, mensaje: String,
    secreto: SecretoAdmin?, ambito: UsuarioAdmin?, funciones: Map<String, Boolean>, rpcDisponible: Boolean, yo: String, a: AccionesAdmin,
    ahora: Instant = Instant.now(),
    funcionesListas: Boolean = true,
    rotando: Boolean = false,
    reseteando: Boolean = false,
    ocupadosActivo: Set<String> = emptySet(),
    ocupadasFuncion: Set<String> = emptySet(),
    errorInterruptores: String = "",
    cargandoFunciones: Boolean = false,
) {
    ProteccionCaptura()
    var consulta by rememberSaveable { mutableStateOf("") }
    var confirmarRotar by remember { mutableStateOf(false) }
    var confirmarActivo by remember { mutableStateOf<Pair<UsuarioAdmin, Boolean>?>(null) }
    var confirmarReset by remember { mutableStateOf<UsuarioAdmin?>(null) }
    val filtrados = remember(usuarios, consulta) { AdminLogica.filtrar(usuarios, consulta) }
    val codigoVisible = secreto?.takeIf { it.esCodigo }

    LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Admin", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Administrador general: código de familia, usuarios y funciones. Solo tú ves esta pestaña.", color = Pal.suave)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SeccionAdmin.entries.forEachIndexed { i, s -> SegmentedButton(seccion == s, { onSeccion(s) }, SegmentedButtonDefaults.itemShape(i, SeccionAdmin.entries.size)) { Text(s.texto) } }
            }
            if (mensaje.isNotBlank()) Text(mensaje, color = colorDe(mensaje))
            if (errorInterruptores.isNotBlank() && errorInterruptores != mensaje) Text(errorInterruptores, color = colorDe(errorInterruptores))
            if (reseteando && secreto == null) Text("Restableciendo la contraseña… Si sales de Admin, la verás al volver.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            if (rotando && seccion != SeccionAdmin.CODIGO) Text("Generando el código… Si sales de Admin, lo verás al volver. ${AdminLogica.ROTACION_PUEDE_TARDAR}", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        } }
        when (seccion) {
            SeccionAdmin.CODIGO -> item(span = { GridItemSpan(maxLineSpan) }) { SeccionCodigo(codigoVisible, a, { confirmarRotar = true }, rpcDisponible, rotando) }
            SeccionAdmin.USUARIOS -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedTextField(consulta, { consulta = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Buscar por nombre, usuario o grupo") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) })
                }
                if (cargando) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if (filtrados.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (usuarios.isEmpty()) "No hay usuarios todavía (o el servidor aún no lo permite)." else "Nadie coincide con «$consulta».", color = Pal.suave) }
                items(filtrados, key = { it.id }) { u ->
                    TarjetaUsuario(u, yo, ahora, rpcDisponible, u.id in ocupadosActivo, reseteando, a, { confirmarActivo = u to it }, { confirmarReset = u })
                }
            }
            SeccionAdmin.FUNCIONES -> seccionFunciones(usuarios, ambito, funciones, a, rpcDisponible, funcionesListas, cargandoFunciones, ocupadasFuncion)
        }
    }

    if (confirmarRotar) AlertDialog({ confirmarRotar = false }, title = { Text("¿Generar un código nuevo?") },
        text = { Text("El código de familia actual dejará de funcionar. Quien aún no se haya registrado necesitará el nuevo. ${AdminLogica.ROTACION_PUEDE_TARDAR}") },
        confirmButton = { TextButton({ confirmarRotar = false; a.rotarCodigo() }, enabled = rpcDisponible && !rotando) { Text("Generar") } },
        dismissButton = { TextButton({ confirmarRotar = false }) { Text("Cancelar") } })
    confirmarActivo?.let { (u, on) -> AlertDialog({ confirmarActivo = null }, title = { Text(if (on) "¿Activar a ${u.nombre.ifBlank { u.usuario }}?" else "¿Desactivar a ${u.nombre.ifBlank { u.usuario }}?") },
        text = { Text(if (on) "Podrá volver a entrar en Acompañante." else "No podrá entrar en Acompañante ni usar sus funciones hasta que la actives otra vez. No se borra nada.") },
        confirmButton = { TextButton({ confirmarActivo = null; a.setActivo(u, on) }, enabled = rpcDisponible && u.id !in ocupadosActivo) { Text(if (on) "Activar" else "Desactivar") } },
        dismissButton = { TextButton({ confirmarActivo = null }) { Text("Cancelar") } }) }
    confirmarReset?.let { u -> AlertDialog({ confirmarReset = null }, title = { Text("¿Restablecer la contraseña de ${u.nombre.ifBlank { u.usuario }}?") },
        text = { Text(AdminLogica.CONFIRMAR_RESET) },
        confirmButton = { TextButton({ confirmarReset = null; a.resetPassword(u) }, enabled = rpcDisponible && !reseteando) { Text("Restablecer") } },
        dismissButton = { TextButton({ confirmarReset = null }) { Text("Cancelar") } }) }
    // La contraseña temporal sale en un diálogo. El código, en su tarjeta; si esa pestaña no está a la vista, también en diálogo.
    // El diálogo es otra ventana: SecureOn, no basta el FLAG_SECURE de la Activity.
    if (secreto != null && (!secreto.esCodigo || seccion != SeccionAdmin.CODIGO)) AlertDialog(
        { a.olvidarSecreto() },
        title = { Text(secreto.titulo) },
        text = { ContenidoSecreto(secreto, a) },
        confirmButton = { TextButton(a.olvidarSecreto) { Text("Ya la he anotado") } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}

@Composable
private fun colorDe(m: String) = if (m.contains("disponible todavía")) Pal.aviso else MaterialTheme.colorScheme.error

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
private fun SeccionCodigo(secreto: SecretoAdmin?, a: AccionesAdmin, pedirGenerar: () -> Unit, rpcDisponible: Boolean, rotando: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TarjetaAdmin("Código de familia") {
            Text("Es el código que pide la app al crear una cuenta. ${AdminLogica.CODIGO_SE_REUTILIZA} Solo se guarda cifrado: no se puede volver a ver, así que si lo pierdes genera uno nuevo.", color = Pal.suave)
            if (secreto != null) {
                ContenidoSecreto(secreto, a)
                TextButton(a.olvidarSecreto) { Text("Ya lo he guardado") }
            } else if (rotando) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("Generando el código… Si sales de Admin, lo verás al volver.", color = Pal.suave)
                }
            } else Button(pedirGenerar, Modifier.fillMaxWidth(), enabled = rpcDisponible) { Text("Generar código nuevo") }
            Text("${AdminLogica.ROTACION_PUEDE_TARDAR} Al generar uno nuevo, el anterior deja de funcionar.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
            if (!rpcDisponible) Text("Generar el código no está disponible todavía.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TarjetaUsuario(
    u: UsuarioAdmin, yo: String, ahora: Instant, rpcDisponible: Boolean, ocupado: Boolean, reseteando: Boolean,
    a: AccionesAdmin, activar: (Boolean) -> Unit, reset: () -> Unit,
) {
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
                if (u.activo) OutlinedButton({ activar(false) }, enabled = rpcDisponible && !soyYo && !ocupado) { Text("Desactivar") }
                else Button({ activar(true) }, enabled = rpcDisponible && !ocupado) { Text("Activar") }
                OutlinedButton(reset, enabled = rpcDisponible && !reseteando) { Text("Restablecer contraseña") }
                TextButton({ a.verFunciones(u) }, enabled = rpcDisponible) { Text("Funciones") }
            }
            if (soyYo) Text("No puedes desactivar tu propia cuenta.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            if (!rpcDisponible) Text("Activar, desactivar, restablecer y las funciones no están disponibles todavía.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun androidx.compose.foundation.lazy.grid.LazyGridScope.seccionFunciones(
    usuarios: List<UsuarioAdmin>, ambito: UsuarioAdmin?, funciones: Map<String, Boolean>, a: AccionesAdmin,
    rpcDisponible: Boolean, funcionesListas: Boolean, cargandoFunciones: Boolean, ocupadasFuncion: Set<String>,
) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        var abierto by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Interruptores para:", color = Pal.suave, style = MaterialTheme.typography.labelMedium)
            Box {
                OutlinedButton({ abierto = true }, Modifier.fillMaxWidth(), enabled = rpcDisponible) {
                    Text(if (ambito == null) "Todos los usuarios (global)" else "${ambito.nombre.ifBlank { ambito.usuario }} (@${ambito.usuario})", Modifier.weight(1f)); Text("▾")
                }
                DropdownMenu(abierto, { abierto = false }) {
                    DropdownMenuItem({ Text("Todos los usuarios (global)") }, { abierto = false; a.verFunciones(null) })
                    usuarios.forEach { u -> DropdownMenuItem({ Text("${u.nombre.ifBlank { u.usuario }} (@${u.usuario})") }, { abierto = false; a.verFunciones(u) }) }
                }
            }
            Text(if (ambito == null) "Lo que apagues aquí se apaga para todos, salvo para quien tenga su propio valor." else "El valor de esta persona manda sobre el global.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            if (!rpcDisponible) Text("Cambiar funciones no está disponible todavía.", color = Pal.aviso, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (cargandoFunciones) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    else if (!funcionesListas) item(span = { GridItemSpan(maxLineSpan) }) {
        Text("No se muestran interruptores hasta que carguen los de esta persona: un toque no debe escribir sobre otro usuario.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
    } else {
        val cat = AdminLogica.catalogo(funciones)
        item(span = { GridItemSpan(maxLineSpan) }) { Text("FUNCIONES", style = MaterialTheme.typography.labelMedium, color = Pal.suave) }
        items(cat.filter { !it.esCampo }, key = { it.clave }) { f -> FilaFuncion(f, funciones[f.clave] ?: true, a, rpcDisponible && f.clave !in ocupadasFuncion) }
        item(span = { GridItemSpan(maxLineSpan) }) { Text("CAMPOS", style = MaterialTheme.typography.labelMedium, color = Pal.suave) }
        items(cat.filter { it.esCampo }, key = { it.clave }) { f -> FilaFuncion(f, funciones[f.clave] ?: true, a, rpcDisponible && f.clave !in ocupadasFuncion) }
    }
}

@Composable
private fun FilaFuncion(f: FuncionAdmin, activa: Boolean, a: AccionesAdmin, habilitado: Boolean) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(f.nombre, fontWeight = FontWeight.Medium); Text(f.descripcion, color = Pal.suave, style = MaterialTheme.typography.bodySmall) }
            Switch(activa, { if (habilitado) a.setFuncion(f.clave, it) }, enabled = habilitado)
        }
    }
}

@Composable
private fun TarjetaAdmin(titulo: String, content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(titulo.uppercase(), style = MaterialTheme.typography.labelMedium, color = Pal.suave); content() }
    }

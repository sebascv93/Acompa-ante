package com.sebas.acompanante.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.R
import com.sebas.acompanante.data.Huella
import com.sebas.acompanante.data.Sesion
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Credenciales
import com.sebas.acompanante.logic.Terminos
import com.sebas.acompanante.net.Supabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Puerta de entrada: sin sesión → Entrar/Crear cuenta; con huella activada → Bloqueo; si no, la app. */
@Composable
fun PuertaSesion(app: @Composable () -> Unit) {
    when (Sesion.estado.value) {
        Sesion.Estado.ABIERTA -> if (Sesion.debeCambiarPassword.value) PantallaCambioPassword() else app()
        Sesion.Estado.BLOQUEADA -> PantallaBloqueo()
        Sesion.Estado.SIN_SESION -> PantallaAcceso()
    }
}

/** Plegable: en la pantalla exterior (Compact) va todo en una columna; desplegado, la marca a la izquierda y el formulario a la derecha. */
@Composable
internal fun MarcoAcceso(contenido: @Composable ColumnScope.() -> Unit) {
    val ancho = esAncho(LocalAncho.current)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (ancho) Row(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.primaryContainer).padding(32.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { Marca(grande = true) }
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(32.dp), content = contenido)
            }
        } else Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp, vertical = 24.dp)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { Marca(grande = false) }
                Spacer(Modifier.height(20.dp)); contenido()
            }
        }
    }
}

@Composable
private fun Marca(grande: Boolean) {
    Image(painterResource(R.drawable.ic_fg), contentDescription = null, Modifier.size(if (grande) 160.dp else 88.dp))
    Text("Acompañante", style = if (grande) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineMedium,
        color = if (grande) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onBackground)
    Text("La app de la familia: tareas, sitios y avisos.", textAlign = TextAlign.Center,
        color = if (grande) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun CampoPassword(v: String, f: (String) -> Unit, etiqueta: String, ime: ImeAction = ImeAction.Next, error: Boolean = false) {
    var ver by remember { mutableStateOf(false) }
    OutlinedTextField(v, f, label = { Text(etiqueta) }, singleLine = true, isError = error, modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (ver) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ime, autoCorrectEnabled = false),
        trailingIcon = { IconButton({ ver = !ver }) { Icon(if (ver) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (ver) "Ocultar contraseña" else "Mostrar contraseña") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaAcceso() {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    val guardado = remember { runCatching { Settings(c).cuentaUsuario }.getOrDefault("") }
    var registro by rememberSaveable { mutableStateOf(false) }
    var usuario by rememberSaveable { mutableStateOf(guardado) }
    var nombre by rememberSaveable { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }; var pass2 by remember { mutableStateOf("") }
    var codigo by remember { mutableStateOf("") }
    var mantener by rememberSaveable { mutableStateOf(true) }
    var ocupado by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var ofrecerHuella by remember { mutableStateOf(false) }
    var acepta by rememberSaveable { mutableStateOf(false) }
    var verTerminos by remember { mutableStateOf(false) }

    fun validar(): String? = Credenciales.errorUsuario(usuario) ?: if (registro)
        (Credenciales.errorNombre(nombre) ?: Credenciales.errorPasswordNueva(pass, pass2) ?: Credenciales.errorCodigoFamilia(codigo)
            ?: if (!acepta) "Tienes que aceptar los términos para crear la cuenta." else null)
        else if (pass.isEmpty()) "Escribe tu contraseña." else null

    fun enviar() {
        error = validar(); if (error != null || ocupado) return
        ocupado = true
        val u = Credenciales.normalizarUsuario(usuario)
        val fechaConsent = java.time.Instant.now().toString()
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching {
                if (registro) Supabase.registro(u, pass, Credenciales.normalizarCodigo(codigo), nombre.trim(), Terminos.VERSION, fechaConsent) to nombre.trim()
                else Supabase.login(u, pass).let { sb ->
                    // Nombre del perfil (si falla la red, se usa el usuario)
                    val tmp = Settings(c); tmp.sbAccess = sb.access; tmp.sbRefresh = sb.refresh; tmp.sbExpira = sb.expira; tmp.cuentaId = sb.userId
                    sb to (runCatching { Supabase.miPerfil(tmp)?.second }.onFailure { if (Supabase.esDesactivada(it)) throw it }.getOrNull() ?: u)
                }
            } }
            ocupado = false
            r.onSuccess { (sb, nom) ->
                if (registro) { Sesion.despuesDeRegistro(codigo); val st = Settings(c); st.consentVersion = Terminos.VERSION; st.consentFecha = fechaConsent; com.sebas.acompanante.logic.EstadoOnboarding.de(c).marcarAltaNueva() }
                pass = ""; pass2 = ""; codigo = ""
                if (Huella.disponible(c) && !Settings(c).huellaActivada) { Sesion.abrir(c, sb, u, nom, mantener); ofrecerHuella = true }
                else Sesion.abrir(c, sb, u, nom, mantener)
            }.onFailure { error = it.message ?: "No se ha podido entrar." }
        }
    }

    MarcoAcceso {
        Sesion.aviso.value?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp).semantics { contentDescription = "Aviso: $it" }) }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(!registro, { registro = false; error = null }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Entrar") }
            SegmentedButton(registro, { registro = true; error = null }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Crear cuenta") }
        }
        Spacer(Modifier.height(16.dp))
        if (registro) {
            OutlinedTextField(nombre, { nombre = it.take(60) }, label = { Text("Tu nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
            Spacer(Modifier.height(8.dp))
        }
        OutlinedTextField(usuario, { usuario = it.take(32) }, label = { Text("Usuario") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = if (registro) { { Text("Minúsculas, números, punto o guion. Es tu nombre para entrar.") } } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next, autoCorrectEnabled = false))
        Spacer(Modifier.height(8.dp))
        CampoPassword(pass, { pass = it }, "Contraseña", if (registro) ImeAction.Next else ImeAction.Done)
        if (registro) {
            Spacer(Modifier.height(8.dp))
            CampoPassword(pass2, { pass2 = it }, "Repite la contraseña")
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(codigo, { codigo = it.take(40).uppercase() }, label = { Text("Código de familia o invitación") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("El código de familia o la invitación de un grupo (p. ej. ABCD-1234).") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done, autoCorrectEnabled = false))
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(acepta, { acepta = it })
                Column(Modifier.weight(1f)) {
                    Text(Terminos.RESUMEN, style = MaterialTheme.typography.bodySmall)
                    TextButton({ verTerminos = true }, contentPadding = PaddingValues(0.dp)) { Text("Ver términos") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Checkbox(mantener, { mantener = it }); Text("Mantener sesión iniciada", Modifier.weight(1f))
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 4.dp).semantics { contentDescription = "Error: $it" }) }
        Button(::enviar, Modifier.fillMaxWidth().height(52.dp), enabled = !ocupado && (!registro || acepta)) {
            if (ocupado) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            else Text(if (registro) "Crear cuenta" else "Entrar", fontWeight = FontWeight.Bold)
        }
        if (!registro) Text("¿Has olvidado la contraseña? Pide al administrador de la familia que te la restablezca.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
    }

    if (ofrecerHuella) DialogoHuella { ofrecerHuella = false }
    if (verTerminos) DialogoTerminos { verTerminos = false }
}

/** Términos completos en un diálogo con scroll (se abre desde el registro). */
@Composable
private fun DialogoTerminos(cerrar: () -> Unit) {
    AlertDialog(onDismissRequest = cerrar, confirmButton = { TextButton(cerrar) { Text("Cerrar") } },
        title = { Text("Términos y condiciones") },
        text = { Text(Terminos.TEXTO, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) })
}

/** Tras entrar: ofrecer activar la huella (hay que confirmarla con el sensor). */
@Composable
fun DialogoHuella(cerrar: () -> Unit) {
    val c = LocalContext.current
    var msg by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = cerrar, icon = { Icon(Icons.Filled.Fingerprint, null) },
        title = { Text("¿Entrar con huella?") },
        text = { Text(msg ?: "La próxima vez podrás abrir Acompañante con tu huella, sin escribir la contraseña.") },
        confirmButton = { TextButton({
            val a = c.actividad() ?: return@TextButton cerrar()
            Huella.pedir(a, "Activar huella", "Confirma tu huella para Acompañante") { r ->
                when (r) { is Huella.Resultado.Ok -> { Settings(c).huellaActivada = true; cerrar() }
                    is Huella.Resultado.Error -> msg = r.msg
                    else -> {} }
            }
        }) { Text("Activar") } },
        dismissButton = { TextButton(cerrar) { Text("Ahora no") } })
}

@Composable
fun PantallaBloqueo() {
    val c = LocalContext.current; val st = remember { Settings(c) }; val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    fun pedir() {
        val a = c.actividad() ?: return
        Huella.pedir(a, "Hola, ${st.cuentaNombre.ifBlank { st.cuentaUsuario }}", "Usa tu huella para abrir Acompañante") { r ->
            when (r) {
                is Huella.Resultado.Ok -> Sesion.desbloquear()
                is Huella.Resultado.UsarContrasena -> scope.launch { withContext(Dispatchers.IO) { Sesion.cerrar(c) } }
                is Huella.Resultado.Error -> msg = r.msg
                is Huella.Resultado.Cancelado -> msg = null
            }
        }
    }
    LaunchedEffect(Unit) { pedir() }
    MarcoAcceso {
        Text("Hola, ${st.cuentaNombre.ifBlank { st.cuentaUsuario }}", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(::pedir, Modifier.fillMaxWidth().height(56.dp)) { Icon(Icons.Filled.Fingerprint, null); Spacer(Modifier.width(8.dp)); Text("Entrar con huella", fontWeight = FontWeight.Bold) }
        msg?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        TextButton({ scope.launch { withContext(Dispatchers.IO) { Sesion.cerrar(c) } } }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Entrar con contraseña") }
    }
}

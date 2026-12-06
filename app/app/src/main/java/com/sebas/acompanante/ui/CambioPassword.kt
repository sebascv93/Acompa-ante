package com.sebas.acompanante.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.data.Sesion
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Credenciales
import com.sebas.acompanante.net.Supabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * El administrador general restableció la contraseña (debe_cambiar_password=true en la metadata): hay que elegir una nueva antes de seguir.
 * Mientras tanto la sesión no se usa (ni en segundo plano). Solo este cambio de contraseña, por Auth PUT /auth/v1/user, y «Salir».
 */
@Composable
fun PantallaCambioPassword() {
    ProteccionCaptura()
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var nueva by remember { mutableStateOf("") }; var repite by remember { mutableStateOf("") }
    var ocupado by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun enviar() {
        error = Credenciales.errorPasswordNueva(nueva, repite); if (error != null || ocupado) return
        ocupado = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Supabase.cambiarPassword(Settings(c), nueva) } }
            ocupado = false
            r.onSuccess { nueva = ""; repite = ""; Sesion.contrasenaCambiada(c) }.onFailure { error = it.message ?: "No se ha podido cambiar la contraseña." }
        }
    }
    MarcoAcceso {
        Text("Elige una contraseña nueva", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("El administrador restableció tu contraseña. Escribe una nueva que solo conozcas tú para seguir usando Acompañante.", color = Pal.suave, modifier = Modifier.padding(vertical = 8.dp))
        CampoPassword(nueva, { nueva = it }, "Contraseña nueva")
        Spacer(Modifier.height(8.dp))
        CampoPassword(repite, { repite = it }, "Repite la contraseña", ImeAction.Done)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 4.dp).semantics { contentDescription = "Error: $it" }) }
        Spacer(Modifier.height(8.dp))
        Button(::enviar, Modifier.fillMaxWidth().height(52.dp), enabled = !ocupado) {
            if (ocupado) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            else Text("Guardar contraseña", fontWeight = FontWeight.Bold)
        }
        TextButton({ scope.launch { withContext(Dispatchers.IO) { Sesion.cerrar(c) } } }, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Salir") }
    }
}

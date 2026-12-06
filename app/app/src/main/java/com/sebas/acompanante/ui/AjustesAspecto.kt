package com.sebas.acompanante.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sebas.acompanante.data.Huella
import com.sebas.acompanante.data.Sesion
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Colores
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Tarjeta «Aspecto» de Ajustes: tema claro/oscuro/sistema, color de los botones (8 + libre) y tipografía Nunito. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TarjetaAspecto() {
    val c = LocalContext.current
    val modo = Aspecto.modo.value; val acento = Aspecto.acento.value
    val oscuro = esOscuro()
    Column(Modifier.fillMaxWidth()) {
        Text("Tema", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        val modos = listOf(ModoTema.CLARO, ModoTema.OSCURO, ModoTema.SISTEMA)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            modos.forEachIndexed { i, m ->
                SegmentedButton(modo == m, { Aspecto.guardar(c, m = m) }, SegmentedButtonDefaults.itemShape(i, modos.size)) {
                    Text(when (m) { ModoTema.CLARO -> "Claro"; ModoTema.OSCURO -> "Oscuro"; ModoTema.SISTEMA -> "Sistema" }, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Color de los botones", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Acento.entries.forEach { a ->
                val (col, on) = colorAcento(a, oscuro)
                val sel = a == acento
                val fondo = if (a == Acento.LIBRE) Modifier.background(Brush.sweepGradient(
                    listOf(Color(0xFFE53935), Color(0xFFFDD835), Color(0xFF43A047), Color(0xFF1E88E5), Color(0xFF8E24AA), Color(0xFFE53935))), CircleShape)
                    else Modifier.background(col, CircleShape)
                Box(Modifier.size(44.dp).clip(CircleShape).then(fondo)
                    .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable(role = Role.RadioButton) { Aspecto.guardar(c, a = a) }
                    .semantics { contentDescription = a.nombre; selected = sel },
                    contentAlignment = Alignment.Center) {
                    if (sel) Icon(Icons.Filled.Check, null, tint = if (a == Acento.LIBRE) Color.White else on)
                    else if (a == Acento.LIBRE) Icon(Icons.Filled.Palette, null, tint = Color.White)
                }
            }
        }
        Text(acento.nombre, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        if (acento == Acento.LIBRE) {
            var t by remember { mutableFloatStateOf(Aspecto.tono.floatValue) }
            Slider(t, { t = it; Aspecto.tono.floatValue = it }, valueRange = 0f..359f,
                onValueChangeFinished = { Aspecto.guardar(c, t = t) }, modifier = Modifier.semantics { contentDescription = "Tono del color" })
            val (col, on) = Colores.acentoLibre(t, oscuro)
            Text("Contraste del texto en el botón: %.1f:1 (mínimo 4,5:1)".format(Colores.contraste(col, on)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))
        Text("Vista previa", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({}) { Text("Guardar") }
            OutlinedButton({}) { Text("Cancelar") }
            var sw by remember { mutableStateOf(true) }
            Switch(sw, { sw = it })
            FilterChip(true, {}, { Text("Casa") })
        }
        Spacer(Modifier.height(16.dp))
        Text("Tipografía", style = MaterialTheme.typography.titleSmall)
        Text("Nunito: redondeada, amable y muy legible.", style = MaterialTheme.typography.bodyLarge)
        Text("Recoger el pan al pasar por el súper", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
    }
}

/** Tarjeta «Cuenta»: quién ha entrado, mantener sesión, huella y cerrar sesión. */
@Composable
fun TarjetaCuenta() {
    val c = LocalContext.current; val s = remember { Settings(c) }; val scope = rememberCoroutineScope()
    var mantener by remember { mutableStateOf(s.mantenerSesion) }
    var huella by remember { mutableStateOf(s.huellaActivada) }
    var msg by remember { mutableStateOf<String?>(null) }
    var confirmarSalir by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(s.cuentaNombre.ifBlank { s.cuentaUsuario }, style = MaterialTheme.typography.titleMedium)
        Text("Usuario: ${s.cuentaUsuario}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Mantener sesión iniciada", Modifier.weight(1f)); Switch(mantener, { mantener = it; s.mantenerSesion = it })
        }
        val disponible = Huella.disponible(c)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Entrar con huella", Modifier.weight(1f))
            Switch(huella && disponible, { on ->
                if (!on) { huella = false; s.huellaActivada = false; Huella.borrarClave(); return@Switch }
                val a = c.actividad() ?: return@Switch
                Huella.pedir(a, "Activar huella", "Confirma tu huella para Acompañante") { r ->
                    when (r) { is Huella.Resultado.Ok -> { huella = true; s.huellaActivada = true; msg = null }
                        is Huella.Resultado.Error -> msg = r.msg
                        else -> {} }
                }
            }, enabled = disponible)
        }
        if (!disponible) Text(if (Huella.sinHuellas(c)) "Registra una huella en los ajustes del móvil para usarla aquí." else "Este móvil no tiene un lector de huella compatible.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Text("Con la huella activada, la app se abre bloqueada y la desbloqueas con el dedo.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton({ confirmarSalir = true }, border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)) {
            Text("Cerrar sesión", color = MaterialTheme.colorScheme.error) }
    }
    if (confirmarSalir) AlertDialog(onDismissRequest = { confirmarSalir = false }, title = { Text("¿Cerrar sesión?") },
        text = { Text("Tendrás que volver a entrar con tu usuario y contraseña. Tus tareas y sitios no se borran.") },
        confirmButton = { TextButton({ confirmarSalir = false; scope.launch(Dispatchers.IO) { Sesion.cerrar(c) } }) { Text("Cerrar sesión") } },
        dismissButton = { TextButton({ confirmarSalir = false }) { Text("Cancelar") } })
}

package com.sebas.acompanante.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sebas.acompanante.alarma.Alarma
import com.sebas.acompanante.alarma.AlarmaService
import com.sebas.acompanante.alarma.Alarmas
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.logic.Despertar
import java.util.UUID

/** Estado de los permisos y ajustes que hacen fiable el despertador (todo lectura; se refresca al volver a la app). */
data class EstadoDespertador(
    val pantallaCompleta: Boolean = true,
    val exactas: Boolean = true,
    val notificaciones: Boolean = true,
    val btNombre: String = "",
    val btPermiso: Boolean = true,
    val volumenMax: Boolean = false,
    val hayReloj: Boolean = true,
)

data class AccionesDespertador(
    val guardar: (Alarma) -> Unit = {}, val borrar: (Alarma) -> Unit = {}, val activar: (Alarma, Boolean) -> Unit = { _, _ -> },
    val probar: () -> Unit = {}, val alReloj: (Alarma) -> Unit = {}, val pantallaCompleta: () -> Unit = {}, val notificaciones: () -> Unit = {},
    val elegirBt: () -> Unit = {}, val volumenMax: (Boolean) -> Unit = {},
)

@Composable
fun Despertador(onAtras: () -> Unit) {
    val c = LocalContext.current; val s = remember { Settings(c) }
    BackHandler(onBack = onAtras)
    var alarmas by remember { mutableStateOf(Alarmas.lista(c)) }
    fun estado() = EstadoDespertador(AlarmaService.puedePantallaCompleta(c), Alarmas.puedeExactas(c),
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        s.btNombre, Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(c, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
        s.avisoVolumenAceptado, Alarmas.hayReloj(c))
    var est by remember { mutableStateOf(estado()) }
    LifecycleResumeEffect(Unit) { est = estado(); alarmas = Alarmas.lista(c); onPauseOrDispose { } }
    var aviso by remember { mutableStateOf("") }
    var elegirBt by remember { mutableStateOf(false) }
    var avisoVolumen by remember { mutableStateOf(false) }
    val permBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> est = estado(); if (ok) elegirBt = true else aviso = "Sin el permiso de dispositivos cercanos no puedo ver tus altavoces Bluetooth." }
    val permNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { est = estado() }

    DespertadorContenido(alarmas, est, aviso, onAtras, AccionesDespertador(
        guardar = { a -> Alarmas.upsert(c, a); alarmas = Alarmas.lista(c); aviso = "Alarma guardada: sonará " + textoProxima(a) },
        borrar = { a -> Alarmas.borrar(c, a.id); alarmas = Alarmas.lista(c) },
        activar = { a, on -> Alarmas.upsert(c, a.copy(activa = on)); alarmas = Alarmas.lista(c) },
        probar = { AlarmaService.probar(c); aviso = "Alarma de prueba: si no la apagas en 1 minuto, salta el súper despertador." },
        alReloj = { a -> aviso = if (Alarmas.ponerEnRelojDelTelefono(c, a)) "Abierto el reloj del teléfono con esta alarma." else "No hay ninguna app de reloj que acepte alarmas." },
        pantallaCompleta = { AlarmaService.abrirAjustePantallaCompleta(c) },
        notificaciones = { if (Build.VERSION.SDK_INT >= 33) permNotif.launch(Manifest.permission.POST_NOTIFICATIONS) },
        elegirBt = { if (Build.VERSION.SDK_INT >= 31 && !est.btPermiso) permBt.launch(Manifest.permission.BLUETOOTH_CONNECT) else elegirBt = true },
        volumenMax = { on -> if (on) avisoVolumen = true else { s.avisoVolumenAceptado = false; est = estado() } },
    ), bateria = { GuiaBateria("Para que el despertador suene a su hora aunque el móvil lleve horas en reposo, Samsung no debe dormir la app.") })

    if (elegirBt) DialogoBluetooth(dispositivosBt(c), s.btDireccion, { elegirBt = false }) { dir, nombre ->
        s.btDireccion = dir; s.btNombre = nombre; elegirBt = false; est = estado()
    }
    if (avisoVolumen) AlertDialog({ avisoVolumen = false },
        title = { Text("¿Volumen máximo?") },
        text = { Text("Al escalar, la alarma sonará al máximo del volumen de alarma. Puede ser molesto o dañino si tienes el altavoz muy cerca y despertará a quien duerma contigo. Con auriculares conectados siempre se limita a la mitad. Sin aceptar, suena al 80 %.") },
        confirmButton = { Button({ s.avisoVolumenAceptado = true; avisoVolumen = false; est = estado() }) { Text("Acepto, a tope") } },
        dismissButton = { TextButton({ avisoVolumen = false }) { Text("Mejor no") } })
}

@SuppressLint("MissingPermission")
private fun dispositivosBt(c: android.content.Context): List<Pair<String, String>> = runCatching {
    c.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
        .map { it.address to (it.name ?: it.address) }.sortedBy { it.second.lowercase() }
}.getOrDefault(emptyList())

fun textoProxima(a: Alarma): String {
    val t = java.time.Instant.ofEpochMilli(Alarmas.proximo(a)).atZone(java.time.ZoneId.of("Europe/Madrid"))
    val hoy = java.time.LocalDate.now(java.time.ZoneId.of("Europe/Madrid"))
    val dia = when (t.toLocalDate()) { hoy -> "hoy"; hoy.plusDays(1) -> "mañana"; else -> "el " + t.dayOfMonth + "/" + t.monthValue }
    return "%s a las %02d:%02d".format(dia, t.hour, t.minute)
}

/** Sin estado (capturas). Plegado: una columna. Desplegado: alarmas a la izquierda, fiabilidad y salida a la derecha. */
@Composable
fun DespertadorContenido(alarmas: List<Alarma>, est: EstadoDespertador, aviso: String, onAtras: () -> Unit, a: AccionesDespertador,
                         bateria: @Composable () -> Unit = {}, editarInicial: Alarma? = null) {
    val ancho = esAncho(LocalAncho.current)
    var editar by remember { mutableStateOf(editarInicial) }
    val lista: @Composable ColumnScope.() -> Unit = {
        if (alarmas.isEmpty()) Text("Aún no tienes alarmas. Crea una para mañana.", color = Pal.suave)
        alarmas.forEach { al -> FilaAlarma(al, { editar = al }, { a.activar(al, it) }) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ editar = Alarma(UUID.randomUUID().toString(), 7, 30, dias = setOf(1, 2, 3, 4, 5)) }) { Text("Nueva alarma") }
            OutlinedButton(a.probar) { Text("Probar ahora") }
        }
        if (aviso.isNotBlank()) Text(aviso, color = MaterialTheme.colorScheme.primary)
    }
    val ajustes: @Composable ColumnScope.() -> Unit = {
        TarjetaD("Que suene seguro") {
            Estado("Pantalla completa al sonar", est.pantallaCompleta, "Android 14+ deja quitar este permiso. Sin él, la alarma solo sale como aviso.", "Permitir", a.pantallaCompleta)
            Estado("Notificaciones", est.notificaciones, "Sin notificaciones no se ve la alarma ni el botón «Apagar».", "Permitir", a.notificaciones)
            Estado("Hora exacta", est.exactas, "Sin alarmas exactas puede sonar unos minutos tarde.", null) {}
        }
        TarjetaD("Súper despertador") {
            Text("Si a los 3 minutos sigue sonando, o la apagas pero a los 5 minutos no te has movido, ni has desbloqueado el móvil, ni has tocado «Estoy despierto», vuelve a sonar con una mezcla de alarmas más fuerte.", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Altavoz Bluetooth", fontWeight = FontWeight.Medium)
                    Text(if (est.btNombre.isBlank()) "Ninguno: sonará por el altavoz del móvil" else "${est.btNombre} · si no está conectado, suena por el móvil", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(a.elegirBt) { Text(if (est.btNombre.isBlank()) "Elegir" else "Cambiar") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Volumen máximo al escalar", fontWeight = FontWeight.Medium)
                    Text(if (est.volumenMax) "Aceptado. Con auriculares, a la mitad." else "Ahora: 80 %. Pide confirmación antes de ponerlo a tope.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
                }
                Switch(est.volumenMax, a.volumenMax)
            }
        }
        bateria()
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onAtras) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Volver") }
            Text("Súper despertador", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        if (ancho) Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = lista)
            VerticalDivider()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), content = ajustes)
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lista(); Spacer(Modifier.height(8.dp)); ajustes(); Spacer(Modifier.height(16.dp))
        }
    }
    editar?.let { e -> EditorAlarma(e, est.hayReloj, { editar = null }, { editar = null; a.borrar(e) }, { editar = null; a.alReloj(it) }) { editar = null; a.guardar(it) } }
}

/** Un AlertDialog o, para capturas (los diálogos van en otra ventana), la misma tarjeta dentro de la pantalla. */
@Composable
fun DialogoOEnLinea(enDialogo: Boolean, onCerrar: () -> Unit, title: @Composable () -> Unit = {}, confirmButton: @Composable () -> Unit,
                    dismissButton: @Composable () -> Unit = {}, text: @Composable () -> Unit) {
    if (enDialogo) { AlertDialog(onCerrar, confirmButton, dismissButton = dismissButton, title = title, text = text); return }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 560.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                Box(Modifier.weight(1f, fill = false)) { text() }
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) { dismissButton(); confirmButton() }
            }
        }
    }
}

@Composable
private fun TarjetaD(titulo: String, content: @Composable ColumnScope.() -> Unit) =
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Text(titulo.uppercase(), style = MaterialTheme.typography.labelMedium, color = Pal.suave); content() }
    }

@Composable
private fun Estado(t: String, ok: Boolean, problema: String, boton: String?, accion: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text((if (ok) "✓ " else "⚠ ") + t, fontWeight = FontWeight.Medium, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            if (!ok) Text(problema, color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        }
        if (!ok && boton != null) OutlinedButton(accion) { Text(boton) }
    }
}

@Composable
private fun FilaAlarma(a: Alarma, onEditar: () -> Unit, onActivar: (Boolean) -> Unit) {
    Card(onEditar, Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("%02d:%02d".format(a.hora, a.minuto), fontSize = 36.sp, fontWeight = FontWeight.Bold, color = if (a.activa) MaterialTheme.colorScheme.onSurface else Pal.suave)
                Text(listOf(a.etiqueta, Alarmas.textoDias(a.dias), if (a.superModo) "súper ${a.esperaMin} min" else "normal").filter { it.isNotBlank() }.joinToString(" · "), color = Pal.suave)
            }
            Switch(a.activa, onActivar)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditorAlarma(inicial: Alarma, hayReloj: Boolean, onCerrar: () -> Unit, onBorrar: () -> Unit, onReloj: (Alarma) -> Unit, enDialogo: Boolean = true, onGuardar: (Alarma) -> Unit) {
    val hora = rememberTimePickerState(inicial.hora, inicial.minuto, is24Hour = true)
    var etiqueta by remember { mutableStateOf(inicial.etiqueta) }
    var dias by remember { mutableStateOf(inicial.dias) }
    var superModo by remember { mutableStateOf(inicial.superModo) }
    var espera by remember { mutableIntStateOf(inicial.esperaMin) }
    var mov by remember { mutableStateOf(inicial.detectarMovimiento) }
    fun actual() = inicial.copy(hora = hora.hour, minuto = hora.minute, etiqueta = etiqueta.trim().take(40), dias = dias, superModo = superModo, esperaMin = espera, detectarMovimiento = mov, activa = true)
    DialogoOEnLinea(enDialogo, onCerrar, title = { Text(if (inicial.etiqueta.isBlank()) "Alarma" else inicial.etiqueta) }, confirmButton = { Button({ onGuardar(actual()) }) { Text("Guardar") } },
        dismissButton = { Row { TextButton(onBorrar) { Text("Borrar") }; TextButton(onCerrar) { Text("Cancelar") } } },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TimeInput(hora)
            OutlinedTextField(etiqueta, { etiqueta = it }, label = { Text("Nombre (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("L", "M", "X", "J", "V", "S", "D").forEachIndexed { i, d -> FilterChip((i + 1) in dias, { dias = if ((i + 1) in dias) dias - (i + 1) else dias + (i + 1) }, { Text(d) }) }
            }
            Text(Alarmas.textoDias(dias), color = Pal.suave, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Súper despertador", Modifier.weight(1f)); Switch(superModo, { superModo = it }) }
            if (superModo) {
                Text("Escalar si sigue sonando a los…", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(1, 3, 5, 10).forEach { m -> FilterChip(espera == m, { espera = m }, { Text("$m min") }) } }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Contar el movimiento como señal de que estás despierto", Modifier.weight(1f)); Switch(mov, { mov = it }) }
            }
            if (hayReloj) TextButton({ onReloj(actual()) }) { Text("Poner también en el reloj del teléfono") }
            if (hayReloj) Text("El reloj del teléfono no tiene súper despertador: es solo una copia de respaldo.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        } })
}

/** Elegir de antemano el altavoz entre los dispositivos Bluetooth vinculados. */
@Composable
fun DialogoBluetooth(dispositivos: List<Pair<String, String>>, actual: String, onCerrar: () -> Unit, enDialogo: Boolean = true, onElegir: (String, String) -> Unit) {
    DialogoOEnLinea(enDialogo, onCerrar, title = { Text("Altavoz del súper despertador") }, confirmButton = { TextButton(onCerrar) { Text("Cerrar") } },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            if (dispositivos.isEmpty()) Text("No hay dispositivos vinculados. Vincula el altavoz en Ajustes > Conexiones > Bluetooth y vuelve aquí.")
            dispositivos.forEach { (dir, nombre) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { RadioButton(dir.equals(actual, true), { onElegir(dir, nombre) }); Text(nombre) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { RadioButton(actual.isBlank(), { onElegir("", "") }); Text("Ninguno (altavoz del móvil)") }
            Text("Android no deja a las apps encender el Bluetooth solas: déjalo encendido por la noche. Si no está conectado, suena por el móvil.", color = Pal.suave, style = MaterialTheme.typography.bodySmall)
        } })
}

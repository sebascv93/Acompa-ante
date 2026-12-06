@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sebas.acompanante.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Guía de batería. Samsung (One UI) mete las apps en «Aplicaciones en suspensión» / «en suspensión profunda» y entonces no llegan
 * las zonas de los sitios (geocercas), los avisos de cercanía ni las alarmas. Android no deja a una app sacarse sola de esas listas:
 * solo podemos pedir quitar la optimización estándar y abrir las pantallas correctas con los pasos.
 */
object Bateria {
    fun esSamsung() = Build.MANUFACTURER.equals("samsung", true)
    fun sinOptimizacion(c: Context) = runCatching { c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName) }.getOrDefault(true)

    fun pedirSinOptimizacion(c: Context) = abrir(c,
        Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)),
        Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    /** Ajustes de la app (Batería > Sin restricciones). */
    fun abrirInfoApp(c: Context) = abrir(c, Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName)))

    /** Pantalla de batería de Samsung (Device Care); si no existe en este modelo, la general de batería. */
    fun abrirBateriaSamsung(c: Context) = abrir(c,
        Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
        Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")),
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY))

    private fun abrir(c: Context, vararg intents: Intent): Boolean = intents.any { i ->
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    val PASOS_SAMSUNG = listOf(
        "Ajustes > Batería > Límites de uso en segundo plano.",
        "Desactiva «Poner en suspensión apps no usadas» o, como mínimo, saca Acompañante de «Aplicaciones en suspensión» y «Aplicaciones en suspensión profunda».",
        "En «Aplicaciones que nunca se suspenden», pulsa + y añade Acompañante.",
        "En Ajustes > Aplicaciones > Acompañante > Batería, elige «Sin restricciones».",
    )
}

/** Tarjeta reutilizable: [motivo] explica para qué hace falta en esta pantalla (sitios, cercanía, despertador). */
@Composable
fun GuiaBateria(motivo: String, forzarVisible: Boolean = false, samsung: Boolean = Bateria.esSamsung()) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val ok = remember(tick) { Bateria.sinOptimizacion(c) }
    var abierta by remember { mutableStateOf(forzarVisible) }
    if (ok && !samsung && !forzarVisible) return
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (samsung) "Que Samsung no duerma la app" else "Batería", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(motivo, color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (!ok) Text("Ahora mismo Android puede pausar la app para ahorrar batería.", color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (samsung) {
                TextButton({ abierta = !abierta }) { Text(if (abierta) "Ocultar pasos" else "Ver los pasos en Samsung") }
                if (abierta) Bateria.PASOS_SAMSUNG.forEachIndexed { i, p -> Text("${i + 1}. $p", color = MaterialTheme.colorScheme.onSecondaryContainer) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!ok) Button({ Bateria.pedirSinOptimizacion(c); tick++ }) { Text("Quitar optimización") }
                if (samsung) OutlinedButton({ Bateria.abrirBateriaSamsung(c) }) { Text("Abrir batería") }
                OutlinedButton({ Bateria.abrirInfoApp(c) }) { Text("Ajustes de la app") }
            }
        }
    }
}

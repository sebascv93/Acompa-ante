package com.sebas.acompanante.alarma

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.ui.AppTheme
import kotlinx.coroutines.delay
import java.time.LocalTime

/** Pantalla completa de la alarma (también con el móvil bloqueado). Botón grande «Apagar». */
class AlarmaPantalla : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getStringExtra("id") ?: ""
        val a = Alarmas.lista(this).firstOrNull { it.id == id }
        setContent { AppTheme { Pantalla(a) { AlarmaService.apagar(this); finish() } } }
    }

    @Composable
    private fun Pantalla(a: Alarma?, apagar: () -> Unit) {
        var ahora by remember { mutableStateOf(LocalTime.now()) }
        var escalada by remember { mutableStateOf(AlarmaService.escalada) }
        LaunchedEffect(Unit) { while (true) { ahora = LocalTime.now(); escalada = AlarmaService.escalada; if (AlarmaService.sonando == null) finish(); delay(1000) } }
        val bt = Settings(this).btNombre
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("%02d:%02d".format(ahora.hour, ahora.minute), fontSize = 72.sp, fontWeight = FontWeight.ExtraBold)
                Text(a?.etiqueta?.ifBlank { "Alarma" } ?: "Alarma", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(16.dp))
                if (escalada) Text("Súper despertador activado: suena a tope" + if (bt.isNotBlank()) " (salida: $bt)" else "", color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                else if (a?.superModo == true) Text("Si no la apagas en ${a.esperaMin} min, saltará el súper despertador.", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(40.dp))
                Button(apagar, Modifier.fillMaxWidth().height(72.dp)) { Text("Apagar", fontSize = 24.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

package com.sebas.acompanante.alarma

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sebas.acompanante.ui.AppTheme
import com.sebas.acompanante.ui.LocalAncho
import com.sebas.acompanante.ui.esAncho
import kotlinx.coroutines.delay
import java.time.LocalTime

/** Pantalla completa de la alarma: la abre el full-screen intent de la notificación (también con el móvil bloqueado). */
class AlarmaPantalla : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getStringExtra("id") ?: ""
        val a = Alarmas.lista(this).firstOrNull { it.id == id }
        setContent {
            val v = calculateWindowSizeClass(this)
            var ahora by remember { mutableStateOf(LocalTime.now()) }
            var fase by remember { mutableStateOf(AlarmaService.fase) }
            LaunchedEffect(Unit) { while (true) { ahora = LocalTime.now(); fase = AlarmaService.fase; if (AlarmaService.sonando == null) finish(); delay(1000) } }
            CompositionLocalProvider(LocalAncho provides v.widthSizeClass) { AppTheme {
                AlarmaContenido("%02d:%02d".format(ahora.hour, ahora.minute), a?.etiqueta.orEmpty(), fase, a?.superModo ?: (id == "prueba"),
                    a?.esperaMin ?: 1, AlarmaService.salidaTexto, onApagar = { AlarmaService.apagar(this) }, onDespierto = { AlarmaService.despierto(this); finish() })
            } }
        }
    }
}

/** Sin estado, para capturas. Plegado: todo en columna. Desplegado: hora a la izquierda, botones a la derecha. */
@Composable
fun AlarmaContenido(hora: String, etiqueta: String, fase: AlarmaService.Fase, superModo: Boolean, esperaMin: Int, salida: String,
                    onApagar: () -> Unit, onDespierto: () -> Unit) {
    val ancho = esAncho(LocalAncho.current)
    val reloj: @Composable ColumnScope.() -> Unit = {
        Text(hora, fontSize = if (ancho) 120.sp else 84.sp, fontWeight = FontWeight.ExtraBold)
        Text(etiqueta.ifBlank { "Alarma" }, style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        val (t, c) = when (fase) {
            AlarmaService.Fase.ESCALADA -> "Súper despertador activado. $salida".trim() to MaterialTheme.colorScheme.error
            AlarmaService.Fase.CONFIRMAR -> "Alarma apagada. Muévete, desbloquea el móvil o toca «Estoy despierto»: si no, a los 5 minutos vuelve a sonar más fuerte." to MaterialTheme.colorScheme.primary
            AlarmaService.Fase.SONANDO -> (if (superModo) "Si no la apagas en $esperaMin min, salta el súper despertador." else "") to MaterialTheme.colorScheme.onSurfaceVariant
        }
        if (t.isNotBlank()) Text(t, color = c, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
    }
    val botones: @Composable ColumnScope.() -> Unit = {
        if (fase == AlarmaService.Fase.CONFIRMAR) Button(onDespierto, Modifier.fillMaxWidth().height(88.dp)) { Text("Estoy despierto", fontSize = 26.sp, fontWeight = FontWeight.Bold) }
        else Button(onApagar, Modifier.fillMaxWidth().height(88.dp),
            colors = if (fase == AlarmaService.Fase.ESCALADA) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors()) {
            Text("Apagar", fontSize = 28.sp, fontWeight = FontWeight.Bold) }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (ancho) Row(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, content = reloj)
            Spacer(Modifier.width(32.dp))
            Column(Modifier.weight(1f), content = botones)
        } else Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            reloj(); Spacer(Modifier.height(48.dp)); botones()
        }
    }
}

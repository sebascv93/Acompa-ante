package com.sebas.acompanante.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.layout.*
import androidx.glance.text.*
import com.sebas.acompanante.*
import com.sebas.acompanante.data.AppDb
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.data.cuentaActual
import com.sebas.acompanante.logic.Pausa
import com.sebas.acompanante.logic.WidgetTexto
import android.app.KeyguardManager
import java.time.ZonedDateTime
import kotlinx.coroutines.launch

/** Widget (Glance): próxima tarea, pausa de privacidad y modo boda/trabajo. */
class AcompWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val s = Settings(context)
        val pend = AppDb.get(context).tasks().all(cuentaActual(context)).firstOrNull { it.pendiente }
        val bloqueado = (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        val tarea = WidgetTexto.visible(pend?.texto, pend != null, bloqueado, s.widgetTareaEnBloqueo)
        val silencio = s.modoSilencio; val pausa = s.pausado
        provideContent {
            Column(GlanceModifier.fillMaxSize().padding(12.dp).background(androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color(0xFFF4F6FB))), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text("Acompañante", style = TextStyle(fontSize = 11.sp, color = androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color(0xFF3F4B63))))
                Text(tarea, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color(0xFF0C1220))), maxLines = 2)
                Spacer(GlanceModifier.height(8.dp))
                Row {
                    Text(if (silencio) "Silencio: SÍ" else "Silencio: no", style = TextStyle(fontSize = 13.sp, color = androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color(0xFF155EEF))),
                        modifier = GlanceModifier.clickable(actionRunCallback<ToggleSilencio>()).padding(end = 16.dp))
                    Text(if (pausa) "Pausa: SÍ" else "Pausar 1 h", style = TextStyle(fontSize = 13.sp, color = androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color(0xFF155EEF))),
                        modifier = GlanceModifier.clickable(actionRunCallback<TogglePausa>()))
                }
            }
        }
    }
}

class ToggleSilencio : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (Settings(context).modoSilencio) Avisos.desactivarSilencio(context) else Avisos.activarSilencio(context)
        AcompWidget().updateAll(context)
    }
}
class TogglePausa : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val s = Settings(context)
        s.pausadoHasta = if (s.pausado) 0 else Pausa.hasta(Pausa.Opcion.UnaHora, ZonedDateTime.now(java.time.ZoneId.of("Europe/Madrid")))
        AcompWidget().updateAll(context)
    }
}
class AcompWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = AcompWidget() }


/** Al bloquear o desbloquear, refresca el widget para ocultar o mostrar el texto de la tarea. */
class WidgetVisibilidadReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: android.content.Context, i: android.content.Intent) {
        com.sebas.acompanante.Engine.scope.launch { AcompWidget().updateAll(c) }
    }
}

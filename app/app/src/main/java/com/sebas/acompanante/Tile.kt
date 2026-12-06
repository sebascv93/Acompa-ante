package com.sebas.acompanante

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile as QsTile
import android.service.quicksettings.TileService
import com.sebas.acompanante.data.Settings
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.launch

/** Ajustes rápidos: interruptor del modo boda/trabajo. */
class SilencioTile : TileService() {
    override fun onStartListening() { pintar() }
    override fun onClick() {
        val c = applicationContext
        Engine.scope.launch {
            if (Settings(c).modoSilencio) Avisos.desactivarSilencio(c) else Avisos.activarSilencio(c)
            pintar()
        }
    }
    private fun pintar() {
        val t = qsTile ?: return
        val on = Settings(applicationContext).modoSilencio
        t.state = if (on) QsTile.STATE_ACTIVE else QsTile.STATE_INACTIVE
        t.label = "Modo silencio"; t.subtitle = if (on) "Activado" else "Desactivado"
        t.updateTile()
    }
}

object Tile {
    fun refrescar(c: Context) {
        runCatching { TileService.requestListeningState(c, ComponentName(c, SilencioTile::class.java)) }
        Engine.scope.launch { runCatching { com.sebas.acompanante.widget.AcompWidget().updateAll(c) } }
    }
}

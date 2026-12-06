package com.sebas.acompanante

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Botón de la notificación "¿A cuál vas?" (cuando no se puede usar el micrófono). */
class ChoiceReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val pr = goAsync()
        val app = c.applicationContext
        Engine.scope.launchAndFinish(pr) {
            Engine.onChoice(app, i.getStringExtra("idPregunta") ?: "", i.getStringExtra("opcion") ?: "ninguno",
                i.getStringExtra("nombre") ?: "", i.getBooleanExtra("local", false), "BOTON")
        }
    }
}

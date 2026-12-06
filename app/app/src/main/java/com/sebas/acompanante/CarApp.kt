package com.sebas.acompanante

import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.*
import androidx.car.app.validation.HostValidator
import android.content.Intent
import com.sebas.acompanante.data.Settings
import com.sebas.acompanante.BuildConfig

/**
 * Android Auto (car-app-library): solo plantillas mínimas. En el coche el aviso va por VOZ (TTS/micrófono del móvil),
 * esta pantalla solo muestra el estado. Para publicar en Play hay que declarar la categoría y pasar la revisión de Google.
 */
class CarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(this).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()
    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = EstadoScreen(carContext)
    }
}

class EstadoScreen(c: androidx.car.app.CarContext) : Screen(c) {
    override fun onGetTemplate(): Template {
        val s = Settings(carContext)
        val txt = when { s.pausado -> "En pausa de privacidad."; s.modoSilencio -> "Modo silencio activado."
            else -> "Acompañante te avisa por voz de tus tareas. Manos libres." }
        return MessageTemplate.Builder(txt).setTitle("Acompañante").setHeaderAction(Action.APP_ICON).build()
    }
}

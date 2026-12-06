package com.sebas.acompanante

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.fragment.app.FragmentActivity
import com.sebas.acompanante.data.Sesion
import com.sebas.acompanante.sensors.Scheduler
import com.sebas.acompanante.ui.AcompananteApp
import com.sebas.acompanante.ui.AppTheme
import com.sebas.acompanante.ui.LocalAncho
import com.sebas.acompanante.ui.PuertaSesion
import kotlinx.coroutines.launch

/** FragmentActivity (no ComponentActivity) porque BiometricPrompt la necesita. Se adapta al plegar/desplegar sin recrearse. */
class MainActivity : FragmentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(b)
        setContent {
            val ventana = calculateWindowSizeClass(this)
            CompositionLocalProvider(LocalAncho provides ventana.widthSizeClass) {
                AppTheme { PuertaSesion { AcompananteApp() } }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        if (Sesion.estado.value != Sesion.Estado.ABIERTA) return   // sin sesión o bloqueada: nada arranca hasta entrar
        Scheduler.startAll(this)
        val st = com.sebas.acompanante.data.Settings(this)
        if (st.serviceOn && com.sebas.acompanante.sensors.Permisos.ubicacion(this)) runCatching { AcompananteService.start(this) }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("seed", false) == true) kotlinx.coroutines.GlobalScope.launch { DebugSeed.run(this@MainActivity) }
    }
}

package com.sebas.acompanante

import android.os.Bundle
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.sebas.acompanante.sensors.Scheduler
import com.sebas.acompanante.ui.AcompananteApp
import com.sebas.acompanante.ui.AppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContent { AppTheme { AcompananteApp() } }
    }
    override fun onResume() {
        super.onResume(); Scheduler.startAll(this)
        val st = com.sebas.acompanante.data.Settings(this)
        if (st.serviceOn && com.sebas.acompanante.sensors.Permisos.ubicacion(this)) runCatching { AcompananteService.start(this) }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("seed", false) == true) kotlinx.coroutines.GlobalScope.launch { DebugSeed.run(this@MainActivity) }
    }
}

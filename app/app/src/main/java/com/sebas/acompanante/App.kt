package com.sebas.acompanante

import android.content.Context

import android.content.Intent
import android.content.IntentFilter
import android.os.Build

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.*

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        com.sebas.acompanante.ui.Aspecto.cargar(this)
        com.sebas.acompanante.data.Sesion.alArrancar(this)
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(com.sebas.acompanante.widget.WidgetVisibilidadReceiver(), f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(com.sebas.acompanante.widget.WidgetVisibilidadReceiver(), f)
        com.sebas.acompanante.voz.drivingProvider = { val st = com.sebas.acompanante.data.Settings(this); st.inVehicle && !st.handsFree }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            var n = 0
            override fun onActivityStarted(a: Activity) { n++; foreground = true }
            override fun onActivityStopped(a: Activity) { n--; foreground = n > 0 }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
    companion object { @Volatile var foreground = false }
}

fun CoroutineScope.launchAndFinish(pr: android.content.BroadcastReceiver.PendingResult, block: suspend () -> Unit) {
    launch { try { block() } catch (e: Exception) { android.util.Log.w("Acomp", "tarea: ${e.message}") } finally { pr.finish() } }
}

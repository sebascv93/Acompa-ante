package com.sebas.acompanante

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

object Notifier {
    const val CH = "avisos"
    const val CH_SERVICIO = "servicio"
    private var n = 1000
    class Boton(val etiqueta: String, val intent: Intent)

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Avisos de Acompañante", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_SERVICIO, "Acompañante activo", NotificationManager.IMPORTANCE_LOW))
    }
    fun canPost(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(c: Context, title: String, text: String, tap: Intent? = null, botones: List<Boton> = emptyList(), privado: Boolean = false): Boolean {
        ensureChannels(c)
        if (!canPost(c)) return false
        val id = n++
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = tap ?: Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = if (open.component?.className?.endsWith("Receiver") == true) PendingIntent.getBroadcast(c, id, open, flags) else PendingIntent.getActivity(c, id, open, flags)
        val b = NotificationCompat.Builder(c, CH).setSmallIcon(R.drawable.ic_mono).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true).setContentIntent(pi).setColor(c.getColor(R.color.color_acento))
            .setVisibility(if (privado) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC)
        botones.take(3).forEachIndexed { i, bt ->
            b.addAction(0, bt.etiqueta, PendingIntent.getBroadcast(c, id * 10 + i, bt.intent, flags))
        }
        c.getSystemService(NotificationManager::class.java).notify(id, b.build())
        return true
    }
}

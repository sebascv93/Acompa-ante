package com.sebas.acompanante.alarma

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.AlarmClock
import com.sebas.acompanante.data.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.ZoneId

/** v2: una alarma del Super Despertador. dias: 1=lunes … 7=domingo; vacío = una sola vez. */
@Serializable
data class Alarma(
    val id: String,
    val hora: Int,
    val minuto: Int,
    val etiqueta: String = "",
    val dias: Set<Int> = emptySet(),
    val activa: Boolean = true,
    val superModo: Boolean = true,
    val esperaMin: Int = 3,             // minutos sin reaccionar antes de escalar
    val detectarMovimiento: Boolean = true,
)

object Alarmas {
    private val json = Json { ignoreUnknownKeys = true }
    private val zona = ZoneId.of("Europe/Madrid")
    fun lista(c: Context): List<Alarma> = runCatching { json.decodeFromString<List<Alarma>>(Settings(c).alarmasJson) }.getOrDefault(emptyList())
        .sortedWith(compareBy({ it.hora }, { it.minuto }))
    fun guardar(c: Context, l: List<Alarma>) {
        Settings(c).alarmasJson = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Alarma.serializer()), l)
        // Espejo de alarmas hacia el panel maestro (best-effort, tras el consentimiento; no hace nada si falta la RPC).
        com.sebas.acompanante.net.Supervisor.sincronizarAlarmas(c)
    }
    fun upsert(c: Context, a: Alarma) { guardar(c, lista(c).filter { it.id != a.id } + a); programar(c, a) }
    fun cancelar(c: Context, a: Alarma) { c.getSystemService(AlarmManager::class.java).cancel(pi(c, a)) }
    fun borrar(c: Context, id: String) { lista(c).firstOrNull { it.id == id }?.let { cancelar(c, it) }; guardar(c, lista(c).filter { it.id != id }) }

    /** Próximo disparo (epoch ms) a partir de [desde]. */
    fun proximo(a: Alarma, desde: ZonedDateTime = ZonedDateTime.now(zona)): Long {
        var t = desde.withHour(a.hora).withMinute(a.minuto).withSecond(0).withNano(0)
        if (!t.isAfter(desde)) t = t.plusDays(1)
        if (a.dias.isNotEmpty()) {
            var n = 0
            while (t.dayOfWeek.value !in a.dias && n < 8) { t = t.plusDays(1); n++ }
        }
        return t.toInstant().toEpochMilli()
    }

    fun textoDias(dias: Set<Int>): String = when {
        dias.isEmpty() -> "Una vez"
        dias == setOf(1, 2, 3, 4, 5) -> "Entre semana · lun–vie"
        dias == setOf(6, 7) -> "Fin de semana · sáb y dom"
        dias.size == 7 -> "Todos los días"
        else -> listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom").filterIndexed { i, _ -> (i + 1) in dias }.joinToString(", ")
    }

    private fun pi(c: Context, a: Alarma) = PendingIntent.getBroadcast(c, a.id.hashCode(),
        Intent(c, AlarmaReceiver::class.java).setAction(AlarmaReceiver.ACCION_SONAR).putExtra("id", a.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun puedeExactas(c: Context): Boolean {
        val am = c.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /** setAlarmClock: la alarma más fiable de Android (sale en la barra de estado y despierta el móvil). */
    fun programar(c: Context, a: Alarma) {
        val am = c.getSystemService(AlarmManager::class.java)
        if (!a.activa) { am.cancel(pi(c, a)); return }
        val t = proximo(a)
        val mostrar = PendingIntent.getActivity(c, 0, Intent(c, com.sebas.acompanante.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (puedeExactas(c)) am.setAlarmClock(AlarmManager.AlarmClockInfo(t, mostrar), pi(c, a))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi(c, a))
    }

    fun reprogramarTodas(c: Context) = lista(c).forEach { programar(c, it) }

    /** Pasa la alarma al reloj del propio teléfono (AlarmClock.ACTION_SET_ALARM). Devuelve false si ninguna app de reloj la acepta. */
    fun ponerEnRelojDelTelefono(c: Context, a: Alarma): Boolean {
        val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, a.hora).putExtra(AlarmClock.EXTRA_MINUTES, a.minuto)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.etiqueta.ifBlank { "Acompañante" }).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (a.dias.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(a.dias.map { if (it == 7) java.util.Calendar.SUNDAY else it + 1 }))
        return runCatching { c.startActivity(i); true }.getOrDefault(false)
    }

    fun hayReloj(c: Context): Boolean = Intent(AlarmClock.ACTION_SET_ALARM).resolveActivity(c.packageManager) != null
}

package com.sebas.acompanante

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.*
import com.sebas.acompanante.data.*
import com.sebas.acompanante.logic.*
import com.sebas.acompanante.voz.VoiceOption
import kotlinx.serialization.json.*
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** Ejecuta las acciones del bot (solo las de la lista blanca). WhatsApp: abre el chat con el texto escrito; NUNCA envía solo ni en coche. */
object ActionExecutor {
    suspend fun run(c: Context, a: Proto.Accion, aplazada: Boolean = false) {
        val s = Settings(c)
        if (a.tipo == "nada") return
        if (!aplazada && s.done(a.id)) return
        if (!aplazada) s.markDone(a.id)
        when (a.tipo) {
            "avisar" -> {
                val texto = a.s("texto").orEmpty(); if (texto.isBlank()) return
                val voz = if (a.b("voz", true)) (a.s("texto_voz") ?: texto) else null
                Avisos.emitir(c, Policy.recortar(a.s("titulo") ?: "Recordatorio", 40), Policy.recortar(texto, 120), voz, urgente = a.s("prioridad") == "urgente")
                Engine.resultado(c, a.id, a.tipo, "ok")
            }
            "sugerencia" -> {
                val texto = a.s("texto").orEmpty(); if (texto.isBlank()) return
                Sugerencias.add(c, texto)
                Avisos.emitir(c, "Sugerencia", Policy.recortar(texto, 120), if (a.b("voz", true)) (a.s("texto_voz") ?: texto) else null)
                Engine.resultado(c, a.id, a.tipo, "ok")
            }
            "preguntar_por_voz" -> {
                if (s.inVehicle && !s.handsFree) { aplazar(s, a.o); return }   // se pregunta al bajar
                val ops = a.arr("opciones").orEmpty().mapNotNull { it as? JsonObject }.filter { it["id"]?.jsonPrimitive?.content != "ninguno" }.map {
                    VoiceOption(it["id"]!!.jsonPrimitive.content, it["nombre"]?.jsonPrimitive?.contentOrNull ?: it["id"]!!.jsonPrimitive.content,
                        (it["etiquetas"] as? JsonArray).orEmpty().map { e -> e.jsonPrimitive.content })
                }
                Engine.preguntar(c, a.s("id_pregunta") ?: a.id, ops, local = false, textoVoz = a.s("texto_voz"))
            }
            "preparar_whatsapp" -> whatsapp(c, a.id, a.tipo, a.s("telefono"), a.s("texto").orEmpty(), a.s("nombre_contacto"), aplazada, a)
            "programar_recordatorio" -> {
                val t = runCatching { ZonedDateTime.parse(a.s("cuando")) }.getOrNull() ?: return
                val delay = (t.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0)
                WorkManager.getInstance(c).enqueueUniqueWork("rec_" + (a.s("id_tarea") ?: a.id), ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf("t" to (a.s("titulo") ?: "Recordatorio"), "x" to a.s("texto").orEmpty(),
                            "v" to (if (a.b("voz", true)) (a.s("texto_voz") ?: a.s("texto").orEmpty()) else ""))).build())
                Engine.resultado(c, a.id, a.tipo, "ok")
            }
            "sync_snapshot" -> { Snapshot.aplicar(c, a); s.lastSync = System.currentTimeMillis() }
                        else -> Log.w("Actions", "acción ignorada ${a.tipo}")
        }
    }

    private fun aplazar(s: Settings, o: JsonObject) {
        val l = runCatching { Proto.json.parseToJsonElement(s.pendingWhatsApp).jsonArray.toList() }.getOrDefault(emptyList())
        s.pendingWhatsApp = JsonArray((l + o).takeLast(10)).toString()
    }

    /** WhatsApp: teléfono E.164 obligatorio; nunca en coche (se aplaza hasta que baje); la notificación NO lleva el texto. */
    suspend fun whatsapp(c: Context, id: String, tipo: String, tel: String?, texto: String, nombre: String?, aplazada: Boolean = false, a: Proto.Accion? = null) {
        val s = Settings(c)
        if (!Policy.telefonoValido(tel) || texto.isBlank()) { Engine.resultado(c, id, tipo, "error", "telefono_obligatorio"); return }
        if (!Policy.whatsappAhora(s.inVehicle) || (s.modoSilencio && !aplazada)) {
            aplazar(s, a?.o ?: buildJsonObject { put("tipo_accion", tipo); put("id_accion", id); put("telefono", tel!!); put("texto", texto); nombre?.let { put("nombre_contacto", it) } }.let { it })
            Engine.resultado(c, id, tipo, "whatsapp_aplazado_en_coche", "aplazado"); return
        }
        val pm = c.packageManager
        val pkg = WhatsApp.PAQUETES.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
        if (pkg == null) { Notifier.show(c, "WhatsApp no está instalado", "No puedo abrir el mensaje listo."); Engine.resultado(c, id, tipo, "error", "whatsapp_no_instalado"); return }
        val i = WhatsApp.intent(tel!!, texto).setPackage(pkg)
        val (t, x) = Policy.textoNotificacionWhatsApp(nombre)
        Notifier.show(c, t, x, i, privado = true)
        if (App.foreground) runCatching { c.startActivity(i) }
        Engine.resultado(c, id, tipo, "whatsapp_abierto_pendiente_envio")
    }
}

class ReminderWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        Avisos.emitir(applicationContext, inputData.getString("t") ?: "Recordatorio", inputData.getString("x") ?: "", inputData.getString("v"))
        return Result.success()
    }
}

object Sugerencias {
    fun list(c: Context): List<String> = runCatching { Proto.json.parseToJsonElement(Settings(c).suggestions).jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
    fun add(c: Context, t: String) {
        val l = (listOf(t) + list(c).filter { it != t }).take(10)
        Settings(c).suggestions = JsonArray(l.map { JsonPrimitive(it) }).toString()
    }
}

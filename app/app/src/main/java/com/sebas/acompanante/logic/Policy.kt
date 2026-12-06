package com.sebas.acompanante.logic

import android.content.Intent
import android.net.Uri
import java.net.URLEncoder

/** Horas silenciosas (por defecto 22:00–08:00): solo notificación, sin voz. Minutos desde medianoche. */
object Policy {
    fun enHorasSilenciosas(minutoDelDia: Int, inicio: Int, fin: Int): Boolean =
        if (inicio == fin) false else if (inicio < fin) minutoDelDia in inicio until fin else minutoDelDia >= inicio || minutoDelDia < fin

    fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

    /** WhatsApp: aplazado mientras va en coche; teléfono obligatorio (E.164). */
    fun whatsappAhora(enCoche: Boolean) = !enCoche
    private val E164 = Regex("^\\+[1-9]\\d{7,14}$")
    fun telefonoValido(t: String?) = t != null && E164.matches(t)

    /** Notificación de WhatsApp: NO incluye el texto del mensaje (privacidad en pantalla de bloqueo). */
    fun textoNotificacionWhatsApp(nombreContacto: String?): Pair<String, String> =
        "Mensaje listo" to "Toca para abrir WhatsApp${nombreContacto?.takeIf { it.isNotBlank() }?.let { " con $it" } ?: ""}. Tú pulsas Enviar."

    fun recortar(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1).trimEnd() + "…"

    /** Tono de Moda: título "Estás cerca de X"; cuerpo ≤120; voz corta. */
    fun avisoLlegada(nombre: String, tareas: List<String>): Triple<String, String, String> {
        val titulo = "Estás cerca de $nombre"
        return when (tareas.size) {
            0 -> Triple(titulo, "", "$titulo.")
            1 -> Triple(titulo, recortar("Recuerda: ${tareas[0]}.", 120), "$titulo. Recuerda ${tareas[0].replaceFirstChar { it.lowercase() }}.")
            else -> Triple(titulo, recortar("Tienes ${tareas.size} tareas: ${tareas.joinToString("; ")}.", 120), "$titulo. Tienes ${tareas.size} tareas pendientes.")
        }
    }
}

/** Intent de WhatsApp: abre el chat con el texto escrito; NUNCA envía solo. */
object WhatsApp {
    const val PACKAGE = "com.whatsapp"
    fun digits(phone: String?) = phone.orEmpty().filter { it.isDigit() }
    fun url(phone: String, text: String): String {
        val enc = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        return "https://wa.me/${digits(phone)}?text=$enc"
    }
    fun intent(phone: String, text: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(url(phone, text))).setPackage(PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    /** WhatsApp Business usa otro paquete; si no hay ninguno, se informa a Sebas (no se cae). */
    val PAQUETES = listOf("com.whatsapp", "com.whatsapp.w4b")
}

package com.sebas.acompanante.voz

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

sealed interface TtsStatus {
    object Ready : TtsStatus
    /** Falta el paquete de voz español: lanzar [TtsSpeaker.installDataIntent]. */
    object MissingLanguageData : TtsStatus
    object EngineUnavailable : TtsStatus
}

enum class SpeakResult { DONE, INTERRUPTED, ERROR, UNAVAILABLE, NO_FOCUS }

/**
 * Envoltorio de TextToSpeech: cola, foco de audio (duck), uso NAVIGATION_GUIDANCE.
 * Seguro desde un servicio en primer plano con pantalla apagada.
 */
class TtsSpeaker(context: Context) {
    private val ctx = context.applicationContext
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    @Volatile private var status: TtsStatus? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<SpeakResult>>()
    private val counter = AtomicInteger()
    private val inFlight = AtomicInteger()
    private var focusRequest: AudioFocusRequest? = null
    @Volatile private var hasFocus = false

    val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Llamada, otra app de voz... Callamos y liberamos todo.
                hasFocus = false
                stop()
            }
            // LOSS_TRANSIENT_CAN_DUCK: seguimos (somos prioritarios y breves).
        }
    }

    /** Inicializa el motor (idempotente). Llamar desde cualquier hilo. */
    suspend fun init(config: VoiceConfig = VoiceConfig()): TtsStatus {
        status?.let { return it }
        val st = suspendCancellableCoroutine<TtsStatus> { cont ->
            var engine: TextToSpeech? = null
            engine = TextToSpeech(ctx) { s ->
                val e = engine
                if (s != TextToSpeech.SUCCESS || e == null) {
                    if (cont.isActive) cont.resume(TtsStatus.EngineUnavailable); return@TextToSpeech
                }
                val locale = listOf(Locale("es", "ES"), Locale("es", "US"), Locale("es", "MX"), Locale("es"))
                    .firstOrNull {
                        val r = e.isLanguageAvailable(it)
                        r == TextToSpeech.LANG_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                            r == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
                    }
                if (locale == null) {
                    if (cont.isActive) cont.resume(TtsStatus.MissingLanguageData); return@TextToSpeech
                }
                e.language = locale
                e.setAudioAttributes(attrs)
                e.setSpeechRate(config.speechRate)
                // Preferir voz instalada (offline) si la hay.
                runCatching {
                    e.voices?.filter { it.locale.language == "es" && !it.isNetworkConnectionRequired && it.locale == locale }
                        ?.minByOrNull { it.quality * -1 }?.let { e.voice = it }
                }
                e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = finish(id, SpeakResult.DONE)
                    @Deprecated("API<21") override fun onError(id: String?) = finish(id, SpeakResult.ERROR)
                    override fun onError(id: String?, errorCode: Int) = finish(id, SpeakResult.ERROR)
                    override fun onStop(id: String?, interrupted: Boolean) = finish(id, SpeakResult.INTERRUPTED)
                })
                tts = e
                if (cont.isActive) cont.resume(TtsStatus.Ready)
            }
        }
        status = st
        if (st != TtsStatus.Ready) { tts?.shutdown(); tts = null }
        return st
    }

    /** Intent para instalar datos de voz si [TtsStatus.MissingLanguageData]. Lanzar con FLAG_ACTIVITY_NEW_TASK (necesita UI: solo con usuario delante, no conduciendo). */
    fun installDataIntent(): Intent =
        Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun setRate(rate: Float) { tts?.setSpeechRate(rate) }

    /**
     * Habla [text] y espera a que termine. [flush]=true corta lo que se esté diciendo (urgente);
     * si no, se encola detrás. Cancelar la corrutina detiene el habla.
     */
    suspend fun speak(text: String, flush: Boolean = false): SpeakResult {
        val engine = tts ?: return SpeakResult.UNAVAILABLE
        val clean = TextoHablado.preparar(text)
        if (clean.isEmpty()) return SpeakResult.DONE
        if (inFlight.getAndIncrement() == 0 || !hasFocus) {
            if (!requestFocus()) { inFlight.decrementAndGet(); return SpeakResult.NO_FOCUS }
        }
        val id = "voz-${counter.incrementAndGet()}"
        val d = CompletableDeferred<SpeakResult>()
        pending[id] = d
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        // Android trunca a getMaxSpeechInputLength() (4000); nuestros avisos son cortos.
        val r = engine.speak(clean.take(TextToSpeech.getMaxSpeechInputLength()), mode, Bundle(), id)
        if (r != TextToSpeech.SUCCESS) finish(id, SpeakResult.ERROR)
        return try {
            d.await()
        } finally {
            if (!d.isCompleted) { pending.remove(id); engine.stop() }
            if (inFlight.decrementAndGet() <= 0) { inFlight.set(0); abandonFocus() }
        }
    }

    fun stop() {
        tts?.stop()
        pending.keys.toList().forEach { finish(it, SpeakResult.INTERRUPTED) }
    }

    fun shutdown() {
        stop(); abandonFocus()
        tts?.shutdown(); tts = null; status = null
    }

    private fun finish(id: String?, r: SpeakResult) {
        if (id != null) pending.remove(id)?.complete(r)
    }

    private fun requestFocus(): Boolean {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .build()
        val ok = audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (ok) { focusRequest = req; hasFocus = true }
        return ok
    }

    private fun abandonFocus() {
        focusRequest?.let { audio.abandonAudioFocusRequest(it) }
        focusRequest = null; hasFocus = false
    }
}

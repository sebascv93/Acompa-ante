package com.sebas.acompanante.voz

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Fachada del módulo de voz. Una instancia por proceso (ver [get]).
 * Todo el habla/escucha pasa por un Mutex: un aviso nunca pisa a una pregunta en curso.
 */
class VoiceManager private constructor(context: Context) {
    private val ctx = context.applicationContext
    private val store = VoiceConfigStore(ctx)
    private val _config = MutableStateFlow(store.load())
    val config: StateFlow<VoiceConfig> = _config

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val tts = TtsSpeaker(ctx)
    private val gate = SafetyGate(ctx) { _config.value }
    private val matcher = AnswerMatcher()
    private val dialog = DisambiguationDialog(tts, SpeechListener(ctx), gate, matcher) { _config.value }

    private val _status = MutableStateFlow<TtsStatus?>(null)
    val ttsStatus: StateFlow<TtsStatus?> = _status

    fun updateConfig(c: VoiceConfig) { _config.value = c; store.save(c); tts.setRate(c.speechRate) }

    /** Llamar al arrancar (idempotente). Si devuelve MissingLanguageData, avisar al usuario en la app (con el móvil parado). */
    suspend fun init(): TtsStatus = tts.init(_config.value).also { _status.value = it }

    fun installTtsDataIntent() = tts.installDataIntent()

    /** Lee un aviso. Devuelve false si no se pudo/debió hablar (llamada, DND, desactivado, sin TTS). */
    suspend fun announce(text: String, urgent: Boolean = false): Boolean {
        if (gate.canSpeak() != Gate.Open) return false
        if (init() != TtsStatus.Ready) return false
        return lock.withLock {
            if (gate.canSpeak() != Gate.Open) false
            else tts.speak(text, flush = urgent) == SpeakResult.DONE
        }
    }

    /** Versión "dispara y olvida" para receptores/servicios. */
    fun announceAsync(text: String, urgent: Boolean = false) { scope.launch { announce(text, urgent) } }

    /** Pregunta a cuál de varios sitios va. Aplica [VoiceConfig.failPolicy] si no hay respuesta. */
    suspend fun askDestination(options: List<VoiceOption>): DisambiguationResult {
        var result: DisambiguationResult = DisambiguationResult.Unavailable("INIT")
        disambiguate(options).collect { if (it is DialogEvent.Finished) result = it.result }
        return result
    }

    /** Igual pero observable paso a paso (logs, eventos al bot). */
    fun disambiguate(options: List<VoiceOption>): Flow<DialogEvent> = kotlinx.coroutines.flow.flow {
        if (gate.canListen() != Gate.Open || init() != TtsStatus.Ready) {
            val why = (gate.canListen() as? Gate.Blocked)?.reason?.name ?: "TTS"
            emit(DialogEvent.Finished(DisambiguationResult.Unavailable(why))); return@flow
        }
        lock.withLock {
            dialog.run(options).collect { ev ->
                if (ev is DialogEvent.Finished && ev.result is DisambiguationResult.Failed) {
                    val cfg = _config.value
                    val r: DisambiguationResult = when (cfg.failPolicy) {
                        FailPolicy.SILENT -> ev.result
                        FailPolicy.FIRST_OPTION -> DisambiguationResult.Selected(options.first(), DisambiguationResult.How.DEFAULT, ev.result.attempts)
                        FailPolicy.ALL -> DisambiguationResult.All(options)
                    }
                    emit(DialogEvent.Finished(r))
                } else emit(ev)
            }
        }
    }

    fun stop() = tts.stop()

    fun shutdown() { tts.shutdown(); scope.cancel() }

    companion object {
        @Volatile private var instance: VoiceManager? = null
        fun get(context: Context): VoiceManager =
            instance ?: synchronized(this) { instance ?: VoiceManager(context).also { instance = it } }
    }
}

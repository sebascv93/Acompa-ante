package com.sebas.acompanante.voz

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Eventos observables del diálogo (para logs/telemetría; la UI NO es necesaria). */
sealed interface DialogEvent {
    data class Asking(val prompt: String, val attempt: Int) : DialogEvent
    data class Listening(val attempt: Int) : DialogEvent
    data class Heard(val hypotheses: List<String>) : DialogEvent
    data class Confirming(val option: VoiceOption) : DialogEvent
    data class Finished(val result: DisambiguationResult) : DialogEvent
}

sealed interface DisambiguationResult {
    enum class How { NAME, ORDINAL, CONFIRMED, DEFAULT }
    data class Selected(val option: VoiceOption, val how: How, val attempts: Int) : DisambiguationResult
    data class All(val options: List<VoiceOption>) : DisambiguationResult
    object None : DisambiguationResult          // "ninguno": no avisar de nada
    object Cancelled : DisambiguationResult     // "cancela"
    data class Failed(val attempts: Int) : DisambiguationResult   // sin respuesta útil tras reintentos
    data class Unavailable(val reason: String) : DisambiguationResult // llamada, DND, sin micro, sin TTS...
}

/**
 * Flujo: pregunta → escucha → interpreta → (confirma si dudoso) → resultado.
 * Reintentos con prompts cada vez más cortos. Sin interacción de pantalla.
 */
class DisambiguationDialog(
    private val tts: TtsSpeaker,
    private val listener: SpeechListener,
    private val gate: SafetyGate,
    private val matcher: AnswerMatcher,
    private val config: () -> VoiceConfig,
) {
    fun run(options: List<VoiceOption>): Flow<DialogEvent> = flow {
        val cfg = config()
        if (options.isEmpty()) { emit(DialogEvent.Finished(DisambiguationResult.None)); return@flow }
        if (options.size == 1) {
            emit(DialogEvent.Finished(DisambiguationResult.Selected(options[0], DisambiguationResult.How.DEFAULT, 0)))
            return@flow
        }
        (gate.canListen() as? Gate.Blocked)?.let {
            emit(DialogEvent.Finished(DisambiguationResult.Unavailable(it.reason.name))); return@flow
        }

        var current = options.take(cfg.maxOptionsSpoken.coerceAtLeast(2))
        val hayMas = options.size > current.size
        var attempt = 0
        var repeats = 0
        while (attempt < cfg.maxAttempts.coerceAtLeast(1)) {
            attempt++
            (gate.canListen() as? Gate.Blocked)?.let {   // puede haber entrado una llamada
                emit(DialogEvent.Finished(DisambiguationResult.Unavailable(it.reason.name))); return@flow
            }
            val prompt = prompt(current, attempt, hayMas)
            emit(DialogEvent.Asking(prompt, attempt))
            val spoke = tts.speak(prompt, flush = true)
            if (spoke != SpeakResult.DONE) {
                emit(DialogEvent.Finished(DisambiguationResult.Unavailable("TTS_$spoke"))); return@flow
            }
            delay(cfg.settleAfterTtsMs)

            emit(DialogEvent.Listening(attempt))
            val biasing = current.flatMap { listOf(it.name) + it.aliases } + listOf("primero", "segundo", "tercero", "ninguno")
            when (val r = listener.listen(cfg, biasing)) {
                is ListenResult.NoRecognizer -> {
                    emit(DialogEvent.Finished(DisambiguationResult.Unavailable("NO_RECOGNIZER"))); return@flow
                }
                is ListenResult.Error -> {
                    // Errores de permisos/red no se arreglan reintentando.
                    if (r.code == 9 /*INSUFFICIENT_PERMISSIONS*/) {
                        emit(DialogEvent.Finished(DisambiguationResult.Unavailable("NO_MIC_PERMISSION"))); return@flow
                    }
                    continue
                }
                is ListenResult.NoSpeech -> continue
                is ListenResult.Heard -> {
                    emit(DialogEvent.Heard(r.hypotheses))
                    when (val a = matcher.matchChoice(r.hypotheses, current)) {
                        is Answer.Choice -> {
                            val opt = current[a.index]
                            if (a.via == Answer.Via.NAME && a.score < matcher.umbralSinConfirmar && cfg.confirmLowConfidence) {
                                emit(DialogEvent.Confirming(opt))
                                when (confirm(opt, cfg)) {
                                    Confirm.YES -> {
                                        emit(DialogEvent.Finished(DisambiguationResult.Selected(opt, DisambiguationResult.How.CONFIRMED, attempt)))
                                        return@flow
                                    }
                                    else -> continue
                                }
                            }
                            val how = if (a.via == Answer.Via.ORDINAL) DisambiguationResult.How.ORDINAL else DisambiguationResult.How.NAME
                            emit(DialogEvent.Finished(DisambiguationResult.Selected(opt, how, attempt)))
                            return@flow
                        }
                        is Answer.Ambiguous -> current = a.indices.map { current[it] }.let { if (it.size >= 2) it else current }
                        Answer.None -> { emit(DialogEvent.Finished(DisambiguationResult.None)); return@flow }
                        Answer.All -> { emit(DialogEvent.Finished(DisambiguationResult.All(current))); return@flow }
                        Answer.Cancel -> { emit(DialogEvent.Finished(DisambiguationResult.Cancelled)); return@flow }
                        Answer.Repeat -> if (repeats++ < 2) attempt-- // no gasta intento (máx. 2 repeticiones)
                        Answer.Unknown -> {}
                    }
                }
            }
        }
        emit(DialogEvent.Finished(DisambiguationResult.Failed(attempt)))
    }

    private suspend fun confirm(opt: VoiceOption, cfg: VoiceConfig): Confirm {
        if (tts.speak("¿${opt.spoken}?", flush = true) != SpeakResult.DONE) return Confirm.UNKNOWN
        delay(cfg.settleAfterTtsMs)
        val r = listener.listen(cfg, listOf("sí", "no"))
        return if (r is ListenResult.Heard) matcher.matchConfirm(r.hypotheses) else Confirm.UNKNOWN
    }

    /** Mensajes cortos. Intento 1: "¿Vas a A o a B?"; siguientes: más breves, con ordinales. */
    internal fun prompt(opts: List<VoiceOption>, attempt: Int, hayMas: Boolean): String {
        val n = opts.map { it.spoken }
        return if (attempt == 1) {
            val lista = when (n.size) {
                2 -> "${n[0]} o a ${n[1]}"
                else -> n.dropLast(1).joinToString(", ") + " o a " + n.last()
            }
            "¿Vas a $lista?" + if (hayMas) " ¿U otro?" else ""
        } else {
            val ord = listOf("el primero", "el segundo", "el tercero")
            "No te entendí. Di " + ord.take(n.size).let {
                if (it.size == 2) "${it[0]} o ${it[1]}" else it.dropLast(1).joinToString(", ") + " o " + it.last()
            } + "."
        }
    }
}

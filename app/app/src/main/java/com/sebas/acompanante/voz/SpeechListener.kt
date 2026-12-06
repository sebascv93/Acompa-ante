package com.sebas.acompanante.voz

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ListenResult {
    data class Heard(val hypotheses: List<String>, val confidences: FloatArray?) : ListenResult
    object NoSpeech : ListenResult         // silencio / timeout / sin coincidencia
    object NoRecognizer : ListenResult     // ni offline ni online disponible
    data class Error(val code: Int) : ListenResult
}

/**
 * Un reconocimiento de voz por llamada a [listen]. SpeechRecognizer exige hilo principal:
 * se gestiona internamente con Dispatchers.Main. Prefiere on-device (API 31+).
 */
class SpeechListener(context: Context) {
    private val ctx = context.applicationContext

    suspend fun listen(
        config: VoiceConfig,
        biasing: List<String> = emptyList(),
    ): ListenResult = withContext(Dispatchers.Main.immediate) {
        val offline = config.preferOffline
        val first = runOnce(config, biasing, onDevice = offline)
        // Si el modelo offline de es-ES no está, caer a online (si el usuario lo permite).
        val langProblem = first is ListenResult.Error &&
            (first.code == ERROR_LANGUAGE_NOT_SUPPORTED || first.code == ERROR_LANGUAGE_UNAVAILABLE ||
                first.code == SpeechRecognizer.ERROR_CLIENT)
        if ((first is ListenResult.NoRecognizer || langProblem) && offline && config.allowOnlineFallback)
            runOnce(config, biasing, onDevice = false)
        else first
    }

    private suspend fun runOnce(config: VoiceConfig, biasing: List<String>, onDevice: Boolean): ListenResult {
        val recognizer: SpeechRecognizer = create(onDevice) ?: return ListenResult.NoRecognizer
        val result = CompletableDeferred<ListenResult>()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                result.complete(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ListenResult.NoSpeech
                        else -> ListenResult.Error(error)
                    }
                )
            }
            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.filter { it.isNotBlank() }.orEmpty()
                result.complete(
                    if (list.isEmpty()) ListenResult.NoSpeech
                    else ListenResult.Heard(list, results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
                )
            }
        })
        try {
            recognizer.startListening(buildIntent(config, biasing, onDevice))
            return withTimeoutOrNull(config.listenTimeoutMs + 2_000) { result.await() } ?: ListenResult.NoSpeech
        } finally {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    private fun create(onDevice: Boolean): SpeechRecognizer? {
        // M2: con allowOnlineFallback=false no se cae al reconocedor por defecto (puede ser online).
        if (onDevice) {
            if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
                return SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
            return null
        }
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) return SpeechRecognizer.createSpeechRecognizer(ctx)
        return null
    }

    private fun buildIntent(config: VoiceConfig, biasing: List<String>, onDevice: Boolean) =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-ES")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
            // Respuestas cortas: cerrar pronto tras el silencio (son sugerencias; el servicio puede ignorarlas).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 500L)
            if (Build.VERSION.SDK_INT >= 33 && biasing.isNotEmpty())
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(biasing))
        }

    private companion object {
        // Constantes API 31+; valores literales para compilar con minSdk menor.
        const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        const val ERROR_LANGUAGE_UNAVAILABLE = 13
    }
}

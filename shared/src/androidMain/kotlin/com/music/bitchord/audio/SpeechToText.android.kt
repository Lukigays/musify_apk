package com.music.bitchord.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

object AndroidVoiceInput {

    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    internal fun context(): Context? = appContext
}

actual fun speechToText(): SpeechToText = AndroidSpeechToText

private object AndroidSpeechToText : SpeechToText {

    @Volatile
    private var active: SpeechRecognizer? = null

    override val isAvailable: Boolean
        get() {
            val context = AndroidVoiceInput.context() ?: return false
            return SpeechRecognizer.isRecognitionAvailable(context)
        }

    override fun cancel() {
        val recognizer = active ?: return
        active = null
        val main = Handler(Looper.getMainLooper())
        main.post {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    override suspend fun listen(
        timeoutMs: Int,
        onPartial: (String) -> Unit,
        onRms: (Float) -> Unit,
    ): String? {
        val context = AndroidVoiceInput.context() ?: return null
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return null
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(timeoutMs.toLong()) { recognize(context, onPartial, onRms) }
        }
    }

    private suspend fun recognize(
        context: Context,
        onPartial: (String) -> Unit,
        onRms: (Float) -> Unit,
    ): String? = suspendCancellableCoroutine { continuation ->
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        active = recognizer
        val main = Handler(Looper.getMainLooper())
        var finished = false

        fun release() {
            if (active === recognizer) active = null
            main.post {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }

        fun finish(text: String?) {
            if (finished) return
            finished = true
            if (continuation.isActive) continuation.resume(text)
            release()
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                finish(spoken)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val spoken = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                if (!spoken.isNullOrBlank()) onPartial(spoken)
            }

            override fun onError(error: Int) = finish(null)
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                onRms(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        recognizer.startListening(intent)

        continuation.invokeOnCancellation { release() }
    }
}

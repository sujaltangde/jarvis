package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Android SpeechRecognizer with EXTRA_PREFER_OFFLINE (English, India).
 * Main thread only. Each [start] gets its own session id so late callbacks from a
 * cancelled session are ignored.
 */
class SpeechInput(context: Context) {

    interface Listener {
        fun onReady() {}
        fun onPartial(text: String) {}
        fun onLevel(level: Float) {}
        fun onFinal(text: String)
        fun onError(code: Int, message: String)
    }

    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var session = 0
    var isActive = false
        private set

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(app)

    fun start(listener: Listener, language: String = LANG_INDIA, retried: Boolean = false) {
        cancel()
        if (!isAvailable()) {
            listener.onError(ERR_NO_SERVICE, "No speech recognizer is installed. Install or enable Google's speech services.")
            return
        }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(app).also { recognizer = it }
        val mySession = ++session
        isActive = true
        r.setRecognitionListener(object : RecognitionListener {
            private fun current() = mySession == session && isActive

            override fun onReadyForSpeech(params: Bundle?) {
                if (current()) listener.onReady()
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                if (current()) listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }

            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (!current()) return
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) listener.onPartial(t)
            }

            override fun onResults(results: Bundle?) {
                if (!current()) return
                isActive = false
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) {
                    listener.onError(SpeechRecognizer.ERROR_NO_MATCH, describe(SpeechRecognizer.ERROR_NO_MATCH))
                } else {
                    listener.onFinal(t)
                }
            }

            override fun onError(error: Int) {
                if (!current()) return
                isActive = false
                Log.w(TAG, "recognizer error $error ($language)")
                when {
                    // Offline pack for en-IN missing: try US English once.
                    !retried && language != LANG_US &&
                        (error == ERR_LANGUAGE_NOT_SUPPORTED || error == ERR_LANGUAGE_UNAVAILABLE) ->
                        start(listener, LANG_US, retried = true)
                    // Busy / client errors usually clear with a fresh recognizer instance.
                    !retried && (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) -> {
                        destroy()
                        start(listener, language, retried = true)
                    }
                    else -> listener.onError(error, describe(error))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "startListening failed", e)
            isActive = false
            listener.onError(SpeechRecognizer.ERROR_CLIENT, "Couldn't start the speech recognizer.")
        }
    }

    fun cancel() {
        if (!isActive) return
        session++
        isActive = false
        runCatching { recognizer?.cancel() }
    }

    fun destroy() {
        session++
        isActive = false
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    companion object {
        private const val TAG = "SpeechInput"
        const val LANG_INDIA = "en-IN"
        const val LANG_US = "en-US"
        const val ERR_NO_SERVICE = -1
        private const val ERR_LANGUAGE_NOT_SUPPORTED = 12 // SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED (API 31)
        private const val ERR_LANGUAGE_UNAVAILABLE = 13 // SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE (API 31)

        /** True for "the user just didn't say anything" errors that should not be spoken. */
        fun isSilence(code: Int) = code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

        fun describe(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't catch that."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                "Offline speech isn't ready. Download the English offline speech pack in your phone's voice input settings."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "I need microphone permission."
            SpeechRecognizer.ERROR_AUDIO -> "The microphone is busy."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognition is busy. Try again."
            ERR_LANGUAGE_NOT_SUPPORTED, ERR_LANGUAGE_UNAVAILABLE ->
                "English offline speech isn't installed. Download it in your phone's voice input settings."
            else -> "Speech recognition failed (code $code)."
        }
    }
}

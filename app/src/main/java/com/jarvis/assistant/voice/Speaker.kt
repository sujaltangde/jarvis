package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.jarvis.assistant.Settings
import java.util.Locale

/**
 * Android TextToSpeech wrapper with an utterance queue.
 * Main-thread API. [whenDrained] callbacks fire once everything queued has been spoken;
 * [stop] drops the queue and its callbacks (used for barge-in).
 */
class Speaker(context: Context, private val settings: Settings) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private val beforeInit = ArrayList<String>()
    private var outstanding = 0
    private var generation = 0
    private var counter = 0
    private val drainCallbacks = ArrayList<() -> Unit>()
    private var hasFocus = false

    /** Notified with true when speech starts and false when the queue is drained or stopped. */
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

    val isSpeaking: Boolean get() = outstanding > 0

    fun init() {
        if (tts != null) return
        tts = TextToSpeech(app) { status -> main.post { onInit(status) } }
    }

    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TTS init failed: $status")
            failed = true
            ready = false
            val n = beforeInit.size
            beforeInit.clear()
            repeat(n) { finishOne(generation) }
            return
        }
        ready = true
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finished(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
        })
        applyVoice()
        val pending = beforeInit.toList()
        beforeInit.clear()
        pending.forEach { speakNow(it) }
    }

    /** Applies the voice and rate from settings (call after changing them). */
    fun applyVoice() {
        val engine = tts ?: return
        if (!ready) return
        engine.setSpeechRate(settings.speechRate)
        val wanted = settings.ttsVoice
        val voice = if (wanted.isNotEmpty()) runCatching { engine.voices?.firstOrNull { it.name == wanted } }.getOrNull() else null
        if (voice != null) {
            engine.voice = voice
        } else {
            val india = Locale.forLanguageTag("en-IN")
            val r = engine.setLanguage(india)
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) engine.setLanguage(Locale.US)
        }
    }

    /** English voices that work offline, best first. Empty until TTS is initialised. */
    fun offlineVoices(): List<Voice> {
        val engine = tts ?: return emptyList()
        if (!ready) return emptyList()
        val all = runCatching { engine.voices?.toList() }.getOrNull() ?: return emptyList()
        return all.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
            .sortedWith(compareBy({ it.locale.country != "IN" }, { -it.quality }, { it.name }))
    }

    /** Speaks [text] after anything already queued. */
    fun enqueue(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        init()
        outstanding++
        if (outstanding == 1) onSpeakingChanged?.invoke(true)
        when {
            failed -> finishOne(generation)
            !ready -> beforeInit += t
            else -> speakNow(t)
        }
    }

    /** Replaces anything queued with [text]; [onDone] runs when it has been spoken. */
    fun speak(text: String, onDone: () -> Unit) {
        stop()
        enqueue(text)
        whenDrained(onDone)
    }

    fun whenDrained(cb: () -> Unit) {
        if (outstanding == 0) main.post(cb) else drainCallbacks += cb
    }

    /** Stops speaking immediately and forgets queued text and callbacks. */
    fun stop() {
        generation++
        beforeInit.clear()
        drainCallbacks.clear()
        val wasSpeaking = outstanding > 0
        outstanding = 0
        tts?.stop()
        abandonFocus()
        if (wasSpeaking) onSpeakingChanged?.invoke(false)
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun speakNow(text: String) {
        val engine = tts ?: return
        requestFocus()
        val id = "j$generation-${counter++}"
        val params = Bundle()
        val r = engine.speak(text, TextToSpeech.QUEUE_ADD, params, id)
        if (r != TextToSpeech.SUCCESS) finishOne(generation)
    }

    private fun finished(utteranceId: String?) {
        val gen = utteranceId?.removePrefix("j")?.substringBefore('-')?.toIntOrNull() ?: return
        main.post { finishOne(gen) }
    }

    private fun finishOne(gen: Int) {
        if (gen != generation || outstanding == 0) return
        outstanding--
        if (outstanding == 0) {
            abandonFocus()
            onSpeakingChanged?.invoke(false)
            val cbs = drainCallbacks.toList()
            drainCallbacks.clear()
            cbs.forEach { it() }
        }
    }

    private fun requestFocus() {
        if (hasFocus) return
        hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        if (!hasFocus) return
        audio.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
    }

    private companion object {
        const val TAG = "Speaker"
    }
}

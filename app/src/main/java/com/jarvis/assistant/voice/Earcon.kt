package com.jarvis.assistant.voice

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Short beeps so the user knows when Jarvis starts listening. */
object Earcon {
    private val main = Handler(Looper.getMainLooper())

    fun listening() = play(ToneGenerator.TONE_PROP_BEEP, 120)

    fun cancelled() = play(ToneGenerator.TONE_PROP_NACK, 160)

    private fun play(tone: Int, ms: Int) {
        val gen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 55) }.getOrNull() ?: return
        runCatching { gen.startTone(tone, ms) }
        main.postDelayed({ runCatching { gen.release() } }, ms + 150L)
    }
}

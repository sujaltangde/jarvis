package com.jarvis.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Thin wrapper over SharedPreferences. All reads are cheap; safe from any thread. */
class Settings(context: Context) {
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var modelFile: String
        get() = prefs.getString(KEY_MODEL_FILE, DEFAULT_MODEL_FILE) ?: DEFAULT_MODEL_FILE
        set(v) = prefs.edit { putString(KEY_MODEL_FILE, v) }

    var threads: Int
        get() = prefs.getInt(KEY_THREADS, 4).coerceIn(1, 8)
        set(v) = prefs.edit { putInt(KEY_THREADS, v.coerceIn(1, 8)) }

    var wakePhrase: String
        get() {
            val v = prefs.getString(KEY_WAKE_PHRASE, DEFAULT_WAKE_PHRASE) ?: DEFAULT_WAKE_PHRASE
            return if (v.trim().equals(OLD_WAKE_PHRASE, ignoreCase = true)) DEFAULT_WAKE_PHRASE else v
        }
        set(v) = prefs.edit { putString(KEY_WAKE_PHRASE, v) }

    /** 0 = low, 1 = medium, 2 = high sensitivity. */
    var wakeSensitivity: Int
        get() = prefs.getInt(KEY_WAKE_SENSITIVITY, 1).coerceIn(0, 2)
        set(v) = prefs.edit { putInt(KEY_WAKE_SENSITIVITY, v.coerceIn(0, 2)) }

    var wakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAKE_ENABLED, true)
        set(v) = prefs.edit { putBoolean(KEY_WAKE_ENABLED, v) }

    var orbEnabled: Boolean
        get() = prefs.getBoolean(KEY_ORB_ENABLED, true)
        set(v) = prefs.edit { putBoolean(KEY_ORB_ENABLED, v) }

    var debugPanel: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_PANEL, false)
        set(v) = prefs.edit { putBoolean(KEY_DEBUG_PANEL, v) }

    /** TextToSpeech Voice name, or "" for the engine default. */
    var ttsVoice: String
        get() = prefs.getString(KEY_TTS_VOICE, "") ?: ""
        set(v) = prefs.edit { putString(KEY_TTS_VOICE, v) }

    var speechRate: Float
        get() = prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f)
        set(v) = prefs.edit { putFloat(KEY_SPEECH_RATE, v) }

    /** Let thinking models reason before answering chat questions (slower, reasoning is not spoken). */
    var allowThinking: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_THINKING, false)
        set(v) = prefs.edit { putBoolean(KEY_ALLOW_THINKING, v) }

    var setupDone: Boolean
        get() = prefs.getBoolean(KEY_SETUP_DONE, false)
        set(v) = prefs.edit { putBoolean(KEY_SETUP_DONE, v) }

    var downloadId: Long
        get() = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        set(v) = prefs.edit { putLong(KEY_DOWNLOAD_ID, v) }

    var downloadPreset: String
        get() = prefs.getString(KEY_DOWNLOAD_PRESET, "") ?: ""
        set(v) = prefs.edit { putString(KEY_DOWNLOAD_PRESET, v) }

    var orbX: Int
        get() = prefs.getInt(KEY_ORB_X, -1)
        set(v) = prefs.edit { putInt(KEY_ORB_X, v) }

    var orbY: Int
        get() = prefs.getInt(KEY_ORB_Y, -1)
        set(v) = prefs.edit { putInt(KEY_ORB_Y, v) }

    companion object {
        const val DEFAULT_MODEL_FILE = "Qwen3-0.6B-Q4_K_M.gguf"
        const val DEFAULT_WAKE_PHRASE = "hey grifi"

        /** The app used to be called Jarvis; that wake phrase is migrated to the new default. */
        const val OLD_WAKE_PHRASE = "hey jarvis"

        const val KEY_MODEL_FILE = "model_file"
        const val KEY_THREADS = "threads"
        const val KEY_WAKE_PHRASE = "wake_phrase"
        const val KEY_WAKE_SENSITIVITY = "wake_sensitivity"
        const val KEY_WAKE_ENABLED = "wake_enabled"
        const val KEY_ORB_ENABLED = "orb_enabled"
        const val KEY_DEBUG_PANEL = "debug_panel"
        const val KEY_TTS_VOICE = "tts_voice"
        const val KEY_SPEECH_RATE = "speech_rate"
        const val KEY_SETUP_DONE = "setup_done"
        const val KEY_ALLOW_THINKING = "allow_thinking"
        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_DOWNLOAD_PRESET = "download_preset"
        const val KEY_ORB_X = "orb_x"
        const val KEY_ORB_Y = "orb_y"
    }
}

package com.jarvis.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.jarvis.assistant.Settings
import com.jarvis.assistant.util.CrashReporter
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.math.max

/**
 * Always-on keyword spotting with sherpa-onnx (zipformer KWS, ~5 MB, 1 CPU thread).
 * Listens for the wake phrase and, for barge-in, the word "stop".
 * [onKeyword] is called on the audio thread with the keyword label ("hey_grifi", "stop").
 */
class WakeWordEngine(
    private val context: Context,
    private val settings: Settings,
    private val onKeyword: (String) -> Unit,
) {
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var tokenizer: KwsTokenizer? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    /** Incremented per start(); an old audio thread that outlives stop() can't clobber a new one. */
    @Volatile private var generation = 0

    @Volatile var lastError: String? = null
        private set

    /** Label reported for the current wake phrase. */
    @Volatile var wakeLabel: String = KwsTokenizer.label(Settings.DEFAULT_WAKE_PHRASE)
        private set

    val isRunning: Boolean get() = running

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            lastError = "Microphone permission not granted"
            return false
        }
        CrashReporter.enter(context, CrashReporter.STAGE_KWS_INIT)
        val kws = ensureSpotter()
        val s = if (kws != null) stream ?: createStream(kws)?.also { stream = it } else null
        if (kws == null || s == null) {
            CrashReporter.leave(context, CrashReporter.STAGE_KWS_INIT)
            return false
        }
        kws.reset(s)
        CrashReporter.leave(context, CrashReporter.STAGE_KWS_INIT)
        running = true
        val myGen = ++generation
        thread = Thread({ loop(kws, s, myGen) }, "jarvis-kws").also { it.start() }
        return true
    }

    /** Stops listening and releases the microphone (blocks briefly until it is released). */
    @Synchronized
    fun stop() {
        running = false
        val t = thread ?: return
        thread = null
        if (t !== Thread.currentThread()) runCatching { t.join(1000) }
    }

    /** Call after the wake phrase or sensitivity changed. */
    @Synchronized
    fun reloadKeywords() {
        val wasRunning = running
        stop()
        stream?.release()
        stream = null
        if (wasRunning) start()
    }

    @Synchronized
    fun release() {
        stop()
        stream?.release()
        stream = null
        spotter?.release()
        spotter = null
    }

    private fun ensureSpotter(): KeywordSpotter? {
        spotter?.let { return it }
        return try {
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "kws/encoder.onnx",
                        decoder = "kws/decoder.onnx",
                        joiner = "kws/joiner.onnx",
                    ),
                    tokens = "kws/tokens.txt",
                    numThreads = 1,
                    provider = "cpu",
                    modelType = "zipformer2",
                ),
                maxActivePaths = 4,
                keywordsFile = "kws/keywords.txt", // contains "stop" (barge-in)
                keywordsScore = 1.5f,
                keywordsThreshold = 0.25f,
                numTrailingBlanks = 2,
            )
            KeywordSpotter(assetManager = context.assets, config = config).also { spotter = it }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create keyword spotter", t)
            lastError = "Wake word model failed to load: ${t.message}"
            null
        }
    }

    private fun tokenizer(): KwsTokenizer? {
        tokenizer?.let { return it }
        return runCatching { context.assets.open("kws/vocab.tsv").use { KwsTokenizer.load(it) } }
            .onFailure { Log.e(TAG, "vocab load failed", it) }
            .getOrNull()
            ?.also { tokenizer = it }
    }

    /** Stream with the user's wake phrase; falls back to the default ("hey grifi") if it can't be encoded. */
    private fun createStream(kws: KeywordSpotter): OnlineStream? {
        val (boost, threshold) = when (settings.wakeSensitivity) {
            0 -> 1.0f to 0.35f
            2 -> 2.0f to 0.15f
            else -> 1.5f to 0.25f
        }
        val tok = tokenizer()
        val phrase = settings.wakePhrase
        val custom = tok?.keywordLine(phrase, boost, threshold)
        if (custom != null) {
            try {
                val s = kws.createStream(custom)
                wakeLabel = KwsTokenizer.label(phrase)
                Log.i(TAG, "Wake keywords: $custom")
                return s
            } catch (e: Exception) {
                Log.w(TAG, "Custom wake phrase rejected: $custom", e)
                lastError = "Wake phrase \"$phrase\" isn't supported; using \"${Settings.DEFAULT_WAKE_PHRASE}\"."
            }
        }
        val fallback = tok?.keywordLine(Settings.DEFAULT_WAKE_PHRASE, boost, threshold) ?: DEFAULT_LINE
        return try {
            wakeLabel = KwsTokenizer.label(Settings.DEFAULT_WAKE_PHRASE)
            kws.createStream(fallback)
        } catch (e: Exception) {
            Log.e(TAG, "Default wake phrase rejected", e)
            lastError = "Wake word failed to start."
            null
        }
    }

    @SuppressLint("MissingPermission") // checked in start()
    private fun loop(kws: KeywordSpotter, s: OnlineStream, myGen: Int) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, CHUNK * 2) * 2,
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord failed", e)
            lastError = "Microphone unavailable"
            if (generation == myGen) running = false
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            lastError = "Microphone unavailable (in use by another app?)"
            if (generation == myGen) running = false
            return
        }
        // Echo cancellation helps "stop" be heard over Grifi's own voice.
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else {
            null
        }
        val pcm = ShortArray(CHUNK)
        val samples = FloatArray(CHUNK)
        try {
            rec.startRecording()
            CrashReporter.wakeLoop(context, true)
            lastError = null
            while (running && generation == myGen) {
                val n = rec.read(pcm, 0, CHUNK)
                if (n < 0) {
                    Log.w(TAG, "AudioRecord.read error $n")
                    break
                }
                if (n == 0) continue
                val chunk = if (n == CHUNK) samples else FloatArray(n)
                for (i in 0 until n) chunk[i] = pcm[i] / 32768f
                s.acceptWaveform(chunk, SAMPLE_RATE)
                while (kws.isReady(s)) kws.decode(s)
                val keyword = kws.getResult(s).keyword
                if (keyword.isNotBlank()) {
                    kws.reset(s)
                    Log.i(TAG, "Keyword: $keyword")
                    onKeyword(keyword)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "KWS loop failed", t)
            lastError = "Wake word stopped: ${t.message}"
        } finally {
            CrashReporter.wakeLoop(context, false)
            runCatching { rec.stop() }
            rec.release()
            aec?.release()
            if (generation == myGen) running = false
        }
    }

    companion object {
        private const val TAG = "WakeWord"
        const val SAMPLE_RATE = 16000
        private const val CHUNK = SAMPLE_RATE / 10 // 100 ms
        const val STOP_LABEL = "stop"
        /** "hey grifi" (verified by KwsTokenizerTest); used only if vocab.tsv can't be read. */
        private const val DEFAULT_LINE = "▁HE Y ▁G RI F I :1.50 #0.25 @hey_grifi"
    }
}

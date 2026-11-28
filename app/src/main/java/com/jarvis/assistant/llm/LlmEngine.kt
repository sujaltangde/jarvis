package com.jarvis.assistant.llm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.jarvis.assistant.Settings
import com.jarvis.assistant.util.CrashReporter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Owns the llama.cpp model and its contexts.
 *
 *  - All native work runs on ONE background thread ([submit]); methods marked
 *    "llm thread" must only be called from inside a submitted task.
 *  - The model is loaded lazily (first use / wake word) and unloaded after
 *    [IDLE_UNLOAD_MS] without activity, so it only costs RAM while in use.
 *  - Two sessions: ROUTER (1024 ctx) for tool routing and CHAT (2048 ctx) for
 *    conversation. Each keeps its own KV cache so its system prompt is reused.
 */
class LlmEngine(context: Context, private val settings: Settings, private val models: ModelManager) {

    private val appContext = context.applicationContext

    enum class Status { UNLOADED, LOADING, READY, ERROR }

    enum class Kind(val nCtx: Int) { ROUTER(1024), CHAT(2048) }

    data class Params(
        val maxTokens: Int,
        val temperature: Float = 0f,
        val topK: Int = 40,
        val topP: Float = 0.95f,
        val repeatPenalty: Float = 1.0f,
        val seed: Int = -1,
    )

    data class Result(
        val kind: Kind,
        val text: String,
        val status: Int,
        val promptTokens: Int,
        val promptEvaluated: Int,
        val promptMs: Double,
        val genTokens: Int,
        val genMs: Double,
    ) {
        val ok get() = status >= 0
        val genTps get() = if (genMs > 0) genTokens * 1000.0 / genMs else 0.0
        val promptTps get() = if (promptMs > 0) promptEvaluated * 1000.0 / promptMs else 0.0
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jarvis-llm").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    @Volatile var status: Status = Status.UNLOADED
        private set
    @Volatile var error: String? = null
        private set
    @Volatile var modelName: String? = null
        private set
    @Volatile var loadMillis: Long = 0
        private set
    @Volatile var lastResult: Result? = null
        private set
    @Volatile var systemInfo: String = ""
        private set

    /** Prompt style of the loaded model (Qwen3 / thinking ChatML / plain ChatML). */
    @Volatile var style: ChatFormat.Style = ChatFormat.QWEN3
        private set
    @Volatile var architecture: String = ""
        private set
    /** Hybrid/recurrent models (Qwen3.5, LFM2) reuse a state snapshot instead of the KV cache. */
    @Volatile var isHybrid: Boolean = false
        private set

    // llm-thread state
    private var model = 0L
    private val sessions = HashMap<Kind, Long>()
    @Volatile private var activeSession = 0L

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val idleUnload = Runnable { executor.execute { unloadInternal("idle timeout") } }

    val isReady get() = status == Status.READY

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyListeners() = main.post { listeners.forEach { it() } }

    /** Runs [task] on the LLM thread. Any activity postpones the idle unload. */
    fun submit(task: () -> Unit) {
        main.removeCallbacks(idleUnload)
        executor.execute {
            try {
                task()
            } catch (t: Throwable) {
                Log.e(TAG, "LLM task failed", t)
            } finally {
                scheduleIdleUnload()
            }
        }
    }

    /** Starts loading in the background ("warming up"). */
    fun warmUp() = submit { ensureLoaded() }

    fun scheduleIdleUnload() {
        main.removeCallbacks(idleUnload)
        main.postDelayed(idleUnload, IDLE_UNLOAD_MS)
    }

    fun unload() = executor.execute { unloadInternal("requested") }

    /** Interrupts a running generation (any thread). */
    fun cancel() {
        val s = activeSession
        if (s != 0L) LlamaBridge.nativeAbort(s)
    }

    fun applyThreads() = executor.execute {
        val n = settings.threads
        sessions.values.forEach { LlamaBridge.nativeSetThreads(it, n) }
    }

    /** llm thread. Loads the selected model if needed. */
    fun ensureLoaded(): Boolean {
        val file = models.activeModel()
        if (file == null) {
            setStatus(Status.ERROR, "No language model yet. Open Settings to download Qwen3 or import a .gguf file.")
            return false
        }
        if (model != 0L && modelName == file.name) {
            if (status != Status.READY) setStatus(Status.READY)
            return true
        }
        if (model != 0L) unloadInternal("switching model")

        setStatus(Status.LOADING)
        try {
            LlamaBridge.ensureInitialised()
            if (systemInfo.isEmpty()) systemInfo = LlamaBridge.nativeSystemInfo()
        } catch (e: Throwable) {
            setStatus(Status.ERROR, "Native library failed to load: ${e.message}")
            return false
        }
        val t0 = SystemClock.elapsedRealtime()
        CrashReporter.enter(appContext, CrashReporter.STAGE_MODEL_LOAD)
        val m = LlamaBridge.nativeLoadModel(file.absolutePath.toByteArray(Charsets.UTF_8))
        if (m == 0L) {
            CrashReporter.leave(appContext, CrashReporter.STAGE_MODEL_LOAD)
            setStatus(Status.ERROR, "Could not load ${file.name}. The file may be damaged; try downloading it again.")
            return false
        }
        model = m
        modelName = file.name
        readModelInfo(m)
        val routerOk = session(Kind.ROUTER) != 0L
        CrashReporter.leave(appContext, CrashReporter.STAGE_MODEL_LOAD)
        if (!routerOk) {
            unloadInternal("context failed")
            setStatus(Status.ERROR, "Not enough memory to start the model.")
            return false
        }
        loadMillis = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "Loaded ${file.name} in $loadMillis ms (arch=$architecture hybrid=$isHybrid style=${style.family})")
        setStatus(Status.READY)
        return true
    }

    /** llm thread. Runs one generation; [onPiece] receives decoded text and may return false to stop. */
    fun generate(
        kind: Kind,
        prompt: String,
        grammar: String?,
        params: Params,
        prefixBytes: Int = 0,
        onPiece: ((String) -> Boolean)? = null,
    ): Result {
        val s = if (model != 0L) session(kind) else 0L
        if (s == 0L) return Result(kind, "", LlamaBridge.ST_ERR_SESSION, 0, 0, 0.0, 0, 0.0)
        val acc = Utf8Accumulator()
        val cb = TokenCallback { bytes ->
            val piece = acc.push(bytes)
            if (piece.isEmpty() || onPiece == null) true else onPiece(piece)
        }
        activeSession = s
        CrashReporter.enter(appContext, STAGE_GENERATE)
        val st = try {
            LlamaBridge.nativeGenerate(
                s,
                prompt.toByteArray(Charsets.UTF_8),
                grammar?.toByteArray(Charsets.UTF_8),
                prefixBytes,
                params.maxTokens,
                params.temperature,
                params.topK,
                params.topP,
                params.repeatPenalty,
                params.seed,
                cb,
            )
        } finally {
            activeSession = 0L
            CrashReporter.leave(appContext, STAGE_GENERATE)
        }
        acc.finish()
        val r = Result(kind, acc.text(), st[0].toInt(), st[1].toInt(), st[2].toInt(), st[3], st[4].toInt(), st[5])
        Log.i(TAG, "gen ${kind.name}: status=${r.status} prompt=${r.promptTokens}(+${r.promptEvaluated}) " +
            "in ${"%.0f".format(r.promptMs)}ms, gen=${r.genTokens} @ ${"%.1f".format(r.genTps)} t/s")
        lastResult = r
        notifyListeners()
        return r
    }

    private fun readModelInfo(m: Long) {
        val info = runCatching { String(LlamaBridge.nativeModelInfo(m), Charsets.UTF_8) }.getOrDefault("")
        val parts = info.split('\n', limit = 3)
        architecture = parts.getOrElse(0) { "" }.trim()
        isHybrid = parts.getOrElse(1) { "" }.isNotBlank()
        style = ChatFormat.styleFor(architecture, parts.getOrElse(2) { "" })
    }

    /** llm thread. Drops the KV cache of a session (e.g. when chat history is reset). */
    fun resetCache(kind: Kind) {
        sessions[kind]?.let { LlamaBridge.nativeResetCache(it) }
    }

    /** Frees memory if nothing is running (e.g. on system memory pressure). */
    fun onLowMemory() = executor.execute { unloadInternal("low memory") }

    private fun session(kind: Kind): Long {
        sessions[kind]?.let { return it }
        val s = LlamaBridge.nativeNewSession(model, kind.nCtx, BATCH, settings.threads)
        if (s != 0L) sessions[kind] = s
        return s
    }

    private fun unloadInternal(reason: String) {
        if (model == 0L && sessions.isEmpty()) return
        sessions.values.forEach { LlamaBridge.nativeFreeSession(it) }
        sessions.clear()
        if (model != 0L) LlamaBridge.nativeFreeModel(model)
        model = 0L
        modelName = null
        Log.i(TAG, "Model unloaded ($reason)")
        setStatus(Status.UNLOADED)
    }

    private fun setStatus(s: Status, err: String? = null) {
        status = s
        error = err
        notifyListeners()
    }

    companion object {
        private const val TAG = "LlmEngine"
        const val IDLE_UNLOAD_MS = 5 * 60 * 1000L
        private const val BATCH = 256
        private const val STAGE_GENERATE = "llm_generate"
    }
}

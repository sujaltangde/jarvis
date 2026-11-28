package com.jarvis.assistant.llm

/** Called from native code for every generated token. Return false to stop generating. */
fun interface TokenCallback {
    fun onToken(bytes: ByteArray): Boolean
}

/**
 * JNI surface of libjarvis_llm.so (see app/src/main/cpp/jarvis_llm.cpp).
 * Strings are passed as UTF-8 byte arrays on purpose.
 */
object LlamaBridge {
    const val ST_EOG = 0
    const val ST_MAX_TOKENS = 1
    const val ST_STOPPED = 2
    const val ST_ERR_TOKENIZE = -1
    const val ST_ERR_TOO_LONG = -2
    const val ST_ERR_DECODE = -3
    const val ST_ERR_GRAMMAR = -4
    const val ST_ERR_SESSION = -10

    @Volatile
    private var initialised = false

    /** Loads the native library once. Throws UnsatisfiedLinkError if the .so is missing. */
    @Synchronized
    fun ensureInitialised() {
        if (initialised) return
        System.loadLibrary("jarvis_llm")
        nativeBackendInit()
        initialised = true
    }

    external fun nativeBackendInit()
    external fun nativeSystemInfo(): String
    external fun nativeLoadModel(path: ByteArray): Long
    external fun nativeFreeModel(model: Long)
    external fun nativeNewSession(model: Long, nCtx: Int, nBatch: Int, nThreads: Int): Long
    external fun nativeFreeSession(session: Long)
    external fun nativeSetThreads(session: Long, nThreads: Int)
    external fun nativeAbort(session: Long)
    external fun nativeResetCache(session: Long)
    external fun nativeCountTokens(model: Long, text: ByteArray): Int

    /** UTF-8 "architecture\nflags\nchat_template" (flags: "hybrid", "recurrent" or ""). */
    external fun nativeModelInfo(model: Long): ByteArray

    /**
     * Returns [status, nPrompt, nPromptEvaluated, promptMs, nGenerated, genMs].
     * [prefixLen] = UTF-8 byte length of the stable prompt start (system prompt), used to snapshot
     * the state of hybrid/recurrent models; 0 = none.
     */
    external fun nativeGenerate(
        session: Long,
        prompt: ByteArray,
        grammar: ByteArray?,
        prefixLen: Int,
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        repeatPenalty: Float,
        seed: Int,
        callback: TokenCallback,
    ): DoubleArray
}

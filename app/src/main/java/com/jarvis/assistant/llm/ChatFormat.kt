package com.jarvis.assistant.llm

/**
 * ChatML prompt builder (used by Qwen3, Qwen3.5 and LFM2.5).
 * The [Style] says how to switch off "thinking" for each model family.
 */
object ChatFormat {
    data class Turn(val user: String, val assistant: String)

    /**
     * @param noThinkTag append Qwen3's "/no_think" soft switch to the user message.
     * @param thinkTags the model uses <think>…</think>; pre-filling an empty block skips reasoning.
     */
    data class Style(val family: String, val noThinkTag: Boolean, val thinkTags: Boolean)

    val QWEN3 = Style("qwen3", noThinkTag = true, thinkTags = true)
    val THINKING = Style("chatml-think", noThinkTag = false, thinkTags = true)
    val PLAIN = Style("chatml", noThinkTag = false, thinkTags = false)

    /** Assistant prefix that tells a thinking model to answer directly. */
    const val NO_THINK_PREFIX = "<think>\n\n</think>\n\n"

    /** Assistant prefix for thinking mode: the model continues with its reasoning. */
    const val THINK_PREFIX = "<think>\n"

    /** Picks the style from the GGUF's general.architecture and chat template. */
    fun styleFor(architecture: String, template: String): Style = when {
        architecture == "qwen3" || architecture == "qwen3moe" -> QWEN3
        template.contains("<think>") || template.contains("enable_thinking") -> THINKING
        else -> PLAIN
    }

    /**
     * @param think let a thinking model reason first (its reasoning is never spoken).
     */
    fun build(
        system: String,
        history: List<Turn>,
        user: String,
        style: Style = QWEN3,
        think: Boolean = false,
    ): String {
        val sb = StringBuilder(system.length + user.length + 256)
        sb.append(stablePrefix(system))
        for ((i, t) in history.withIndex()) {
            if (i > 0) sb.append("<|im_start|>user\n")
            sb.append(sanitize(t.user)).append("<|im_end|>\n")
            sb.append("<|im_start|>assistant\n").append(sanitize(t.assistant)).append("<|im_end|>\n")
        }
        if (history.isNotEmpty()) sb.append("<|im_start|>user\n")
        sb.append(sanitize(user))
        if (style.noThinkTag && !think) sb.append(" /no_think")
        sb.append("<|im_end|>\n")
        sb.append("<|im_start|>assistant\n")
        // Thinking mode opens the reasoning block (as Qwen3.5's template does); otherwise skip it.
        if (style.thinkTags) sb.append(if (think) THINK_PREFIX else NO_THINK_PREFIX)
        return sb.toString()
    }

    /**
     * The part of every prompt that never changes for a given system prompt. Hybrid models
     * snapshot their state here, so it is only evaluated once.
     */
    fun stablePrefix(system: String): String =
        "<|im_start|>system\n" + system.trim() + "<|im_end|>\n<|im_start|>user\n"

    /** UTF-8 byte length of [stablePrefix] (what the native side expects). */
    fun stablePrefixBytes(system: String): Int = stablePrefix(system).toByteArray(Charsets.UTF_8).size

    /** Prevents user text from injecting special tokens such as <|im_end|>. */
    fun sanitize(text: String): String =
        text.replace("<|", "< |").replace("|>", "| >").replace("<think>", "").replace("</think>", "").trim()
}

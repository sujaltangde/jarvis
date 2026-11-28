package com.jarvis.assistant.llm

/** Qwen3 ChatML prompt builder with thinking mode switched off. */
object ChatFormat {
    data class Turn(val user: String, val assistant: String)

    /** Assistant prefix used by Qwen3's template when enable_thinking=false. */
    const val NO_THINK_PREFIX = "<think>\n\n</think>\n\n"

    fun build(system: String, history: List<Turn>, user: String): String {
        val sb = StringBuilder(system.length + user.length + 256)
        sb.append("<|im_start|>system\n").append(system.trim()).append("<|im_end|>\n")
        for (t in history) {
            sb.append("<|im_start|>user\n").append(sanitize(t.user)).append("<|im_end|>\n")
            sb.append("<|im_start|>assistant\n").append(sanitize(t.assistant)).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(sanitize(user)).append(" /no_think<|im_end|>\n")
        sb.append("<|im_start|>assistant\n").append(NO_THINK_PREFIX)
        return sb.toString()
    }

    /** Prevents user text from injecting special tokens such as <|im_end|>. */
    fun sanitize(text: String): String =
        text.replace("<|", "< |").replace("|>", "| >").replace("<think>", "").replace("</think>", "").trim()
}

package com.jarvis.assistant.assistant

import com.jarvis.assistant.llm.ChatFormat
import com.jarvis.assistant.llm.LlamaBridge
import com.jarvis.assistant.llm.LlmEngine

/** Free conversation with a short rolling history (last 3 turns). */
class ChatResponder(private val llm: LlmEngine) {
    private val history = ArrayDeque<ChatFormat.Turn>()

    /**
     * llm thread. Streams text pieces to [onPiece]; return false from it to stop early.
     * [allowThinking]: let thinking models (LFM2.5-Thinking, Qwen3.x) reason first; slower.
     */
    fun reply(userText: String, allowThinking: Boolean = false, onPiece: (String) -> Boolean): LlmEngine.Result {
        val style = llm.style
        val think = allowThinking && style.thinkTags
        val params = if (think) THINK_PARAMS else PARAMS
        val prefix = ChatFormat.stablePrefixBytes(SYSTEM_PROMPT)
        val past = synchronized(history) { history.toList() }
        var r = llm.generate(
            LlmEngine.Kind.CHAT,
            ChatFormat.build(SYSTEM_PROMPT, past, userText, style, think),
            grammar = null,
            params = params,
            prefixBytes = prefix,
            onPiece = onPiece,
        )
        if (r.status == LlamaBridge.ST_ERR_TOO_LONG) {
            clear()
            r = llm.generate(
                LlmEngine.Kind.CHAT,
                ChatFormat.build(SYSTEM_PROMPT, emptyList(), userText, style, think),
                grammar = null,
                params = params,
                prefixBytes = prefix,
                onPiece = onPiece,
            )
        }
        return r
    }

    fun remember(user: String, assistant: String) = synchronized(history) {
        if (assistant.isBlank()) return@synchronized
        history.addLast(ChatFormat.Turn(user.take(400), assistant.take(400)))
        while (history.size > MAX_TURNS) history.removeFirst()
    }

    fun clear() = synchronized(history) { history.clear() }

    companion object {
        const val MAX_TURNS = 3

        val SYSTEM_PROMPT = """
            You are Jarvis, a friendly voice assistant running fully offline on the user's Android phone.
            Answer in one or two short sentences that sound natural when spoken aloud.
            Do not use lists, markdown, emojis or code. If you are not sure, say so briefly.
            You cannot browse the internet or see the screen.
        """.trimIndent()

        // Qwen3 non-thinking recommendations; 80 tokens max for spoken replies.
        val PARAMS = LlmEngine.Params(
            maxTokens = 80,
            temperature = 0.7f,
            topK = 20,
            topP = 0.8f,
            repeatPenalty = 1.1f,
        )

        /** Reasoning comes first (never spoken), so allow more tokens; the spoken reply is still 1-2 sentences. */
        val THINK_PARAMS = LlmEngine.Params(
            maxTokens = 480,
            temperature = 0.6f,
            topK = 20,
            topP = 0.95f,
            repeatPenalty = 1.05f,
        )
    }
}

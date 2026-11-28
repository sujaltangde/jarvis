package com.jarvis.assistant.router

import android.util.Log
import com.jarvis.assistant.llm.ChatFormat
import com.jarvis.assistant.llm.LlamaBridge
import com.jarvis.assistant.llm.LlmEngine

/**
 * Routes one user utterance to a tool call using the LLM + GBNF grammar.
 *  1. Grammar-constrained, greedy decoding (output is always valid JSON).
 *  2. Early stop as soon as the output starts with {"tool":"chat".
 *  3. Invalid result -> retry once with light sampling -> otherwise "say that again".
 *  4. Deterministic post-checks: intent guard + time/duration slot filling.
 */
class Router(private val llm: LlmEngine) {

    sealed class Outcome {
        data class Routed(val call: ToolCall, val raw: String) : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    /** llm thread. */
    fun route(utterance: String): Outcome {
        val text = normalizeUtterance(utterance)
        if (text.isEmpty()) return Outcome.Failed("empty")
        val prompt = ChatFormat.build(RouterPrompt.SYSTEM, emptyList(), text, llm.style)
        val prefix = ChatFormat.stablePrefixBytes(RouterPrompt.SYSTEM)

        var lastReason = ""
        for (attempt in 0..1) {
            val params = if (attempt == 0) GREEDY else RETRY
            var sawChat = false
            val sb = StringBuilder()
            val r = llm.generate(LlmEngine.Kind.ROUTER, prompt, RouterPrompt.GRAMMAR, params, prefix) { piece ->
                sb.append(piece)
                if (sb.startsWith(RouterPrompt.CHAT_PREFIX)) {
                    sawChat = true
                    false // no need to generate the rest
                } else {
                    true
                }
            }
            if (sawChat) return Outcome.Routed(ToolCall.Chat(text), r.text)
            if (r.status == LlamaBridge.ST_ERR_TOO_LONG) return Outcome.Failed("too long")
            if (!r.ok && r.status != LlamaBridge.ST_STOPPED) {
                lastReason = "generation error ${r.status}"
                continue
            }
            if (r.status == LlamaBridge.ST_STOPPED) return Outcome.Failed("cancelled")
            when (val parsed = ToolParser.parse(r.text)) {
                is ToolParser.Result.Ok -> return Outcome.Routed(postProcess(parsed.call, text), r.text)
                is ToolParser.Result.Invalid -> {
                    lastReason = parsed.reason
                    Log.w(TAG, "attempt $attempt invalid (${parsed.reason}): ${r.text}")
                }
            }
        }
        return Outcome.Failed(lastReason)
    }

    companion object {
        private const val TAG = "Router"

        private val GREEDY = LlmEngine.Params(maxTokens = 120, temperature = 0f)
        private val RETRY = LlmEngine.Params(maxTokens = 120, temperature = 0.3f, topK = 10, topP = 0.9f)

        /** Cleans speech-recognizer artefacts so the model and parsers see plain text. */
        fun normalizeUtterance(raw: String): String {
            var s = raw.trim().take(300)
            s = s.replace(Regex("(?i)\\b([ap])\\.\\s?m\\.?"), "$1m")
            // Drop a spoken wake phrase ("hey Grifi, ..."); speech recognizers spell the name many ways.
            s = s.replace(Regex("(?i)^(ok|okay|hey|hi)?\\s*(grifi|griffy|griffi|grify|griffey|jarvis)[,!.]?\\s*"), "")
            s = s.replace(Regex("\\s+"), " ").trim()
            return s
        }

        /**
         * Applies deterministic checks to what the model chose. Pure function (unit tested).
         */
        fun postProcess(call: ToolCall, userText: String): ToolCall {
            if (!IntentGuard.allows(call, userText)) return ToolCall.Chat(userText)
            return when (call) {
                is ToolCall.SetTimer -> {
                    val fromUser = DurationParser.parseSeconds(userText)
                    if (fromUser != null && fromUser in 1..ToolParser.MAX_TIMER_SECONDS) ToolCall.SetTimer(fromUser) else call
                }
                is ToolCall.SetAlarm -> {
                    val fromUser = TimeParser.parse(userText)
                    if (fromUser != null) call.copy(hour = fromUser.hour, minute = fromUser.minute) else call
                }
                is ToolCall.Toggle -> {
                    // Prefer explicit on/off words from the user over the model's guess.
                    val t = " " + FuzzyMatcher.normalize(userText) + " "
                    val state = when {
                        Regex(" (on|enable|start) ").containsMatchIn(t) -> ToolCall.State.ON
                        Regex(" (off|disable|stop) ").containsMatchIn(t) -> ToolCall.State.OFF
                        else -> call.state
                    }
                    call.copy(state = state)
                }
                is ToolCall.Chat -> ToolCall.Chat(userText)
                else -> call
            }
        }
    }
}

package com.jarvis.assistant.assistant

import android.os.Handler
import android.os.Looper
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.llm.LlamaBridge
import com.jarvis.assistant.text.SentenceStreamer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central controller: takes user input, runs the model, and reports state.
 * Main-thread API; heavy work is pushed to the LLM thread.
 */
class Assistant(private val app: JarvisApp) {

    enum class State { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING }

    interface Listener {
        fun onStateChanged(state: State, status: String) {}
    }

    val log = ChatLog()

    var state: State = State.IDLE
        private set
    var status: String = ""
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val llm get() = app.llm
    private val chat = ChatResponder(app.llm)

    /** Incremented for every new turn; stale callbacks compare against it. */
    @Volatile private var turn = 0

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    fun submitText(raw: String) {
        val text = raw.trim().take(MAX_INPUT_CHARS)
        if (text.isEmpty()) return
        val myTurn = ++turn
        llm.cancel()
        log.add(ChatLog.Role.USER, text)
        setState(State.THINKING, if (llm.isReady) "Thinking…" else "Warming up…")
        llm.submit {
            if (turn != myTurn) return@submit
            if (!llm.ensureLoaded()) {
                post(myTurn) { respond(llm.error ?: "I couldn't start the language model.") }
                return@submit
            }
            post(myTurn) { setState(State.THINKING, "Thinking…") }
            runChat(myTurn, text)
        }
    }

    /** llm thread. */
    private fun runChat(myTurn: Int, text: String) {
        val streamer = SentenceStreamer(maxSentences = 2)
        var message: ChatLog.Message? = null
        main.post { if (turn == myTurn) message = log.add(ChatLog.Role.JARVIS, "…") }
        val r = chat.reply(text) { piece ->
            streamer.push(piece)
            val shown = streamer.displayText()
            post(myTurn) { message?.let { log.update(it, shown) } }
            turn == myTurn && !streamer.isDone
        }
        streamer.finish()
        val spoken = streamer.spokenText()
        if (r.ok && spoken.isNotBlank()) chat.remember(text, spoken)
        post(myTurn) {
            val final = when {
                spoken.isNotBlank() -> spoken
                r.status == LlamaBridge.ST_STOPPED -> "Stopped."
                else -> "Sorry, say that again?"
            }
            val m = message
            if (m != null) log.update(m, final) else log.add(ChatLog.Role.JARVIS, final)
            finishTurn()
        }
    }

    private fun respond(text: String) {
        log.add(ChatLog.Role.JARVIS, text)
        finishTurn()
    }

    private fun finishTurn() {
        setState(State.IDLE, "")
        llm.scheduleIdleUnload()
    }

    private fun post(myTurn: Int, block: () -> Unit) {
        main.post { if (turn == myTurn) block() }
    }

    private fun setState(s: State, statusText: String) {
        state = s
        status = statusText
        listeners.forEach { it.onStateChanged(s, statusText) }
    }

    companion object {
        const val MAX_INPUT_CHARS = 300
    }
}

package com.jarvis.assistant.assistant

import android.os.Handler
import android.os.Looper
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.llm.LlamaBridge
import com.jarvis.assistant.router.Router
import com.jarvis.assistant.router.ToolCall
import com.jarvis.assistant.router.YesNo
import com.jarvis.assistant.text.SentenceStreamer
import com.jarvis.assistant.tools.ToolExecutor
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central controller: user input -> router -> tool or chat -> reply.
 * Main-thread API; model work runs on the LLM thread.
 */
class Assistant(private val app: JarvisApp) {

    enum class State { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING }

    class PendingConfirmation(
        val turn: Int,
        val question: String,
        val summary: String,
        val action: () -> String,
    )

    interface Listener {
        fun onStateChanged(state: State, status: String) {}
        fun onConfirmationChanged(pending: PendingConfirmation?) {}
    }

    val log = ChatLog()
    val tools = ToolExecutor(app)

    var state: State = State.IDLE
        private set
    var status: String = ""
        private set
    var pending: PendingConfirmation? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val llm get() = app.llm
    private val router = Router(app.llm)
    private val chat = ChatResponder(app.llm)

    /** Incremented for every new turn; stale callbacks compare against it. */
    @Volatile private var turn = 0

    private val confirmTimeout = Runnable {
        val p = pending ?: return@Runnable
        if (p.turn == turn) {
            clearPending()
            log.add(ChatLog.Role.INFO, "Cancelled — no answer.")
            finishTurn()
        }
    }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    // ------------------------------------------------------------------ input

    fun submitText(raw: String) {
        val text = raw.trim().take(MAX_INPUT_CHARS)
        if (text.isEmpty()) return
        if (pending != null) {
            log.add(ChatLog.Role.USER, text)
            answerConfirmation(text)
            return
        }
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
            when (val outcome = router.route(text)) {
                is Router.Outcome.Failed -> post(myTurn) {
                    debugInfo("router failed: ${outcome.reason}")
                    respond(if (outcome.reason == "cancelled") "Stopped." else "Sorry, say that again?")
                }
                is Router.Outcome.Routed -> {
                    post(myTurn) { debugInfo("→ ${outcome.raw.ifBlank { outcome.call.toolName }}") }
                    val call = outcome.call
                    if (call is ToolCall.Chat) {
                        runChat(myTurn, text)
                    } else {
                        val plan = tools.plan(call)
                        post(myTurn) { handlePlan(myTurn, plan) }
                    }
                }
            }
        }
    }

    /** Tap on Confirm / Cancel. */
    fun confirm(yes: Boolean) {
        val p = pending ?: return
        if (p.turn != turn) return
        clearPending()
        if (yes) respond(runAction(p.action)) else respond("Okay, cancelled.")
    }

    /** Stops whatever Jarvis is doing. */
    fun cancelAll() {
        turn++
        llm.cancel()
        clearPending()
        finishTurn()
    }

    // ------------------------------------------------------------------ internals

    private fun handlePlan(myTurn: Int, plan: ToolExecutor.Plan) {
        when (plan) {
            is ToolExecutor.Plan.Run -> respond(runAction(plan.action))
            is ToolExecutor.Plan.Say -> respond(plan.speech.ifBlank { "Done." })
            is ToolExecutor.Plan.Confirm -> askConfirmation(myTurn, plan)
        }
    }

    private fun askConfirmation(myTurn: Int, plan: ToolExecutor.Plan.Confirm) {
        val p = PendingConfirmation(myTurn, plan.question, plan.summary, plan.action)
        pending = p
        listeners.forEach { it.onConfirmationChanged(p) }
        log.add(ChatLog.Role.JARVIS, plan.question)
        setState(State.CONFIRMING, plan.summary)
        main.removeCallbacks(confirmTimeout)
        main.postDelayed(confirmTimeout, CONFIRM_TIMEOUT_MS)
    }

    private fun answerConfirmation(answer: String) {
        when (YesNo.classify(answer)) {
            YesNo.Answer.YES -> confirm(true)
            YesNo.Answer.NO -> confirm(false)
            YesNo.Answer.UNKNOWN -> log.add(ChatLog.Role.JARVIS, "Please say yes or no, or tap Confirm.")
        }
    }

    private fun clearPending() {
        if (pending == null) return
        pending = null
        main.removeCallbacks(confirmTimeout)
        listeners.forEach { it.onConfirmationChanged(null) }
    }

    private fun runAction(action: () -> String): String = try {
        action()
    } catch (e: Exception) {
        "Sorry, that didn't work: ${e.message}"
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
        setState(if (pending != null) State.CONFIRMING else State.IDLE, pending?.summary ?: "")
        llm.scheduleIdleUnload()
    }

    private fun debugInfo(text: String) {
        if (app.settings.debugPanel) log.add(ChatLog.Role.INFO, text)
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
        const val CONFIRM_TIMEOUT_MS = 30_000L
    }
}

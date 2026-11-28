package com.jarvis.assistant.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.llm.LlamaBridge
import com.jarvis.assistant.router.Router
import com.jarvis.assistant.router.ToolCall
import com.jarvis.assistant.router.YesNo
import com.jarvis.assistant.text.ReplyFormatter
import com.jarvis.assistant.text.SentenceStreamer
import com.jarvis.assistant.tools.ToolExecutor
import com.jarvis.assistant.voice.Earcon
import com.jarvis.assistant.voice.Speaker
import com.jarvis.assistant.voice.SpeechInput
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central controller: voice/text input -> router -> tool or chat -> spoken reply.
 * Main-thread API; model work runs on the LLM thread.
 *
 * Turn safety: every new request increments [turn]; callbacks from older turns are dropped,
 * which is what makes barge-in ("stop") and quick re-asks safe.
 */
class Assistant(private val app: JarvisApp) {

    enum class State { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING }

    enum class ListenMode { COMMAND, CONFIRM }

    class PendingConfirmation(
        val turn: Int,
        val question: String,
        val summary: String,
        val action: () -> String,
        val voice: Boolean,
    ) {
        var reprompts = 0
    }

    interface Listener {
        fun onStateChanged(state: State, status: String) {}
        fun onConfirmationChanged(pending: PendingConfirmation?) {}
        fun onListeningLevel(level: Float) {}
        fun onMicPermissionNeeded() {}
    }

    /** Implemented by the foreground service, which owns the always-on wake-word microphone. */
    interface MicHost {
        fun pauseWakeWord(reason: String)
        fun resumeWakeWord(reason: String)
    }

    val log = ChatLog()
    val tools = ToolExecutor(app)
    val speaker = Speaker(app, app.settings).also { it.init() }

    var state: State = State.IDLE
        private set
    var status: String = ""
        private set
    var pending: PendingConfirmation? = null
        private set

    var micHost: MicHost? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val llm get() = app.llm
    private val router = Router(app.llm)
    private val chat = ChatResponder(app.llm)
    private val stt = SpeechInput(app)

    /** Incremented for every new turn; stale callbacks compare against it. */
    @Volatile private var turn = 0
    private var turnFromVoice = false

    private val confirmTimeout = Runnable {
        val p = pending ?: return@Runnable
        if (p.turn == turn) {
            stt.cancel()
            clearPending()
            log.add(ChatLog.Role.INFO, "Cancelled — no answer.")
            finishTurn()
        }
    }

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ voice input

    /** Mic button / orb tap / wake word. Tapping again while listening cancels. */
    fun startListening(requested: ListenMode = ListenMode.COMMAND) {
        if (!hasMicPermission()) {
            log.add(ChatLog.Role.INFO, "Jarvis needs microphone permission to listen.")
            listeners.forEach { it.onMicPermissionNeeded() }
            return
        }
        if (state == State.LISTENING && requested == ListenMode.COMMAND) {
            stopListening()
            return
        }
        val mode = if (pending != null) ListenMode.CONFIRM else requested
        speaker.stop()
        val myTurn: Int
        if (mode == ListenMode.COMMAND) {
            myTurn = ++turn
            llm.cancel()
            if (!llm.isReady) llm.warmUp() // lazy load while the user is still talking
        } else {
            myTurn = turn
        }
        setState(
            State.LISTENING,
            when {
                mode == ListenMode.CONFIRM -> "Listening for yes or no…"
                llm.isReady -> "Listening…"
                else -> "Listening… (warming up)"
            },
        )
        micHost?.pauseWakeWord(MIC_STT)
        Earcon.listening()
        // Give the wake-word recorder a moment to release the microphone.
        main.postDelayed({
            if (turn == myTurn && state == State.LISTENING) stt.start(sttListener(myTurn, mode))
        }, MIC_HANDOVER_MS)
    }

    /** Wake phrase detected (service). Interrupts speech/thinking and listens for a new command. */
    fun onWakeWord() {
        if (state == State.LISTENING) return
        startListening()
    }

    fun stopListening() {
        stt.cancel()
        micHost?.resumeWakeWord(MIC_STT)
        Earcon.cancelled()
        finishTurn()
    }

    private fun sttListener(myTurn: Int, mode: ListenMode) = object : SpeechInput.Listener {
        override fun onPartial(text: String) {
            if (turn == myTurn) setState(State.LISTENING, "“$text”")
        }

        override fun onLevel(level: Float) {
            listeners.forEach { it.onListeningLevel(level) }
        }

        override fun onFinal(text: String) {
            micHost?.resumeWakeWord(MIC_STT)
            if (turn != myTurn) return
            if (mode == ListenMode.CONFIRM) {
                log.add(ChatLog.Role.USER, text)
                answerConfirmation(text, spoken = true)
            } else {
                submitText(text, fromVoice = true)
            }
        }

        override fun onError(code: Int, message: String) {
            micHost?.resumeWakeWord(MIC_STT)
            if (turn != myTurn) return
            when {
                mode == ListenMode.CONFIRM -> answerConfirmation(null, spoken = true)
                SpeechInput.isSilence(code) -> {
                    log.add(ChatLog.Role.INFO, "Didn't hear anything.")
                    finishTurn()
                }
                else -> respond(message)
            }
        }
    }

    // ------------------------------------------------------------------ text input

    fun submitText(raw: String, fromVoice: Boolean = false) {
        val text = raw.trim().take(MAX_INPUT_CHARS)
        if (text.isEmpty()) return
        if (pending != null) {
            log.add(ChatLog.Role.USER, text)
            answerConfirmation(text, spoken = fromVoice)
            return
        }
        val myTurn = ++turn
        turnFromVoice = fromVoice
        llm.cancel()
        speaker.stop()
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

    // ------------------------------------------------------------------ confirmation

    /** Tap on Confirm / Cancel (screen, notification or orb). */
    fun confirm(yes: Boolean) {
        val p = pending ?: return
        if (p.turn != turn) return
        stt.cancel()
        clearPending()
        if (yes) respond(runAction(p.action)) else respond("Okay, cancelled.")
    }

    private fun askConfirmation(myTurn: Int, plan: ToolExecutor.Plan.Confirm) {
        val p = PendingConfirmation(myTurn, plan.question, plan.summary, plan.action, voice = turnFromVoice)
        pending = p
        listeners.forEach { it.onConfirmationChanged(p) }
        log.add(ChatLog.Role.JARVIS, plan.question)
        setState(State.CONFIRMING, plan.summary)
        main.removeCallbacks(confirmTimeout)
        main.postDelayed(confirmTimeout, CONFIRM_TIMEOUT_MS)
        speakThen(myTurn, plan.question + if (p.voice) " Say yes or no." else "") {
            if (pending === p) {
                setState(State.CONFIRMING, plan.summary)
                if (p.voice) startListening(ListenMode.CONFIRM)
            }
        }
    }

    private fun answerConfirmation(answer: String?, spoken: Boolean) {
        val p = pending ?: return
        when (YesNo.classify(answer)) {
            YesNo.Answer.YES -> confirm(true)
            YesNo.Answer.NO -> confirm(false)
            YesNo.Answer.UNKNOWN -> {
                if (spoken && p.reprompts < 1) {
                    p.reprompts++
                    speakThen(p.turn, "Sorry, please say yes or no.") {
                        if (pending === p) startListening(ListenMode.CONFIRM)
                    }
                } else {
                    val msg = "Tap Confirm to go ahead, or Cancel."
                    log.add(ChatLog.Role.JARVIS, msg)
                    setState(State.CONFIRMING, p.summary)
                }
            }
        }
    }

    private fun clearPending() {
        if (pending == null) return
        pending = null
        main.removeCallbacks(confirmTimeout)
        listeners.forEach { it.onConfirmationChanged(null) }
    }

    // ------------------------------------------------------------------ barge-in / cancel

    /** "Stop": cut speech (and any generation) immediately. */
    fun stopSpeaking() {
        if (state != State.SPEAKING && state != State.THINKING) return
        turn++
        llm.cancel()
        speaker.stop()
        clearPending()
        log.add(ChatLog.Role.INFO, "Stopped.")
        finishTurn()
    }

    /** Stops whatever Jarvis is doing. */
    fun cancelAll() {
        turn++
        llm.cancel()
        stt.cancel()
        speaker.stop()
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

    private fun runAction(action: () -> String): String = try {
        action()
    } catch (e: Exception) {
        "Sorry, that didn't work."
    }

    /** llm thread. Streams the reply: sentence one is spoken while sentence two is generated. */
    private fun runChat(myTurn: Int, text: String) {
        val thinking = app.settings.allowThinking && llm.style.thinkTags
        val streamer = SentenceStreamer(maxSentences = 2, startsInThink = thinking)
        var message: ChatLog.Message? = null
        main.post { if (turn == myTurn) message = log.add(ChatLog.Role.JARVIS, "…") }
        val r = chat.reply(text, app.settings.allowThinking) { piece ->
            val sentences = streamer.push(piece)
            val shown = streamer.displayText()
            post(myTurn) {
                message?.let { log.update(it, shown) }
                for (s in sentences) {
                    if (state != State.SPEAKING) setState(State.SPEAKING, "")
                    speaker.enqueue(s)
                }
            }
            turn == myTurn && !streamer.isDone
        }
        val tail = streamer.finish()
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
            tail.forEach { speaker.enqueue(it) }
            if (spoken.isBlank()) speaker.enqueue(final)
            setState(State.SPEAKING, "")
            micHost?.resumeWakeWord(MIC_STT) // keep "stop" barge-in available
            speaker.whenDrained { if (turn == myTurn) finishTurn() }
        }
    }

    /** Logs and speaks [text], then ends the turn. */
    private fun respond(text: String) {
        val clean = ReplyFormatter.clean(text)
        log.add(ChatLog.Role.JARVIS, clean)
        val myTurn = turn
        speakThen(myTurn, clean) { if (turn == myTurn) finishTurn() }
    }

    private fun speakThen(myTurn: Int, text: String, then: () -> Unit) {
        setState(State.SPEAKING, "")
        micHost?.resumeWakeWord(MIC_STT)
        speaker.speak(text) { if (turn == myTurn) then() }
    }

    private fun finishTurn() {
        setState(if (pending != null) State.CONFIRMING else State.IDLE, pending?.summary ?: "")
        micHost?.resumeWakeWord(MIC_STT)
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
        const val MIC_STT = "stt"
        private const val MIC_HANDOVER_MS = 250L
    }
}

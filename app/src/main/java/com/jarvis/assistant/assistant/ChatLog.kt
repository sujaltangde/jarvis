package com.jarvis.assistant.assistant

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** In-memory conversation shown on the main screen. Main thread only. */
class ChatLog {
    enum class Role { USER, JARVIS, INFO }

    class Message(val id: Long, val role: Role, text: String) {
        var text: String = text
            internal set
    }

    private val ids = AtomicLong(1)
    private val messages = ArrayList<Message>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun all(): List<Message> = messages

    fun add(role: Role, text: String): Message {
        val m = Message(ids.getAndIncrement(), role, text)
        messages += m
        while (messages.size > MAX) messages.removeAt(0)
        notifyChanged()
        return m
    }

    fun update(m: Message, text: String) {
        if (m.text == text) return
        m.text = text
        notifyChanged()
    }

    fun clear() {
        messages.clear()
        notifyChanged()
    }

    private fun notifyChanged() = listeners.forEach { it() }

    private companion object {
        const val MAX = 200
    }
}

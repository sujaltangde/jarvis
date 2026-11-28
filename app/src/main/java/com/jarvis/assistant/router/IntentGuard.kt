package com.jarvis.assistant.router

/**
 * "Never guess an action": a cheap deterministic check that the user's words
 * actually mention the action the small model picked. If not, we fall back to chat.
 */
object IntentGuard {
    private fun words(vararg w: String) = w.toSet()

    private val triggers: Map<String, Set<String>> = mapOf(
        "open_app" to words("open", "launch", "start", "run", "show", "go"),
        "set_alarm" to words("alarm", "wake", "alarms"),
        "set_timer" to words("timer", "countdown", "count", "timers"),
        "call_contact" to words("call", "dial", "ring", "phone"),
        "draft_sms" to words("text", "message", "sms", "msg", "send", "tell", "write", "whatsapp"),
        "toggle" to words(
            "torch", "flash", "flashlight", "light", "wifi", "wi", "fi", "bluetooth", "dnd",
            "disturb", "silent", "turn", "switch", "enable", "disable",
        ),
        "media" to words(
            "play", "pause", "resume", "stop", "next", "skip", "previous", "prev", "back",
            "song", "music", "track", "playing", "video",
        ),
        "read_notifications" to words("notification", "notifications", "notifs", "alerts", "unread", "missed", "miss"),
        "battery_status" to words("battery", "charge", "charging", "charged", "power"),
        "get_time_date" to words("time", "date", "day", "today", "clock", "month", "year"),
    )

    fun allows(call: ToolCall, userText: String): Boolean {
        if (call is ToolCall.Chat) return true
        val need = triggers[call.toolName] ?: return true
        val tokens = FuzzyMatcher.normalize(userText).split(' ').toSet()
        if (tokens.any { it in need }) return true
        // Opening an app is also allowed when the app name itself is all the user said ("youtube").
        if (call is ToolCall.OpenApp && FuzzyMatcher.normalize(call.name) == FuzzyMatcher.normalize(userText)) return true
        return false
    }
}

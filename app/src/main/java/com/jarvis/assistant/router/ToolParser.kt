package com.jarvis.assistant.router

/**
 * Turns the model's JSON ({"tool":"...","args":{...}}) into a validated [ToolCall].
 * The GBNF grammar already guarantees the shape; this layer validates values and
 * stays tolerant of small variations so it also works without the grammar.
 */
object ToolParser {

    sealed class Result {
        data class Ok(val call: ToolCall) : Result()
        data class Invalid(val reason: String) : Result()
    }

    val TOOL_NAMES = listOf(
        "open_app", "set_alarm", "set_timer", "call_contact", "draft_sms", "toggle",
        "media", "read_notifications", "battery_status", "get_time_date", "chat",
    )

    fun parse(raw: String): Result {
        val json = MiniJson.extractObject(raw) ?: return Result.Invalid("no JSON object")
        val root = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.ParseException) {
            return Result.Invalid("bad JSON: ${e.message}")
        }
        if (root !is Map<*, *>) return Result.Invalid("not an object")
        val tool = (root["tool"] as? String)?.trim()?.lowercase()
            ?: return Result.Invalid("missing tool")
        val args = when (val a = root["args"]) {
            null -> emptyMap<String, Any?>()
            is Map<*, *> -> a.entries.associate { (k, v) -> k.toString() to v }
            else -> return Result.Invalid("args is not an object")
        }
        return try {
            Result.Ok(build(tool, args))
        } catch (e: IllegalArgumentException) {
            Result.Invalid(e.message ?: "invalid args")
        }
    }

    private fun build(tool: String, args: Map<String, Any?>): ToolCall = when (tool) {
        "open_app" -> ToolCall.OpenApp(cleanName(str(args, "name", required = true)).also {
            require(it.isNotEmpty()) { "empty app name" }
        })
        "set_alarm" -> {
            val time = str(args, "time", required = true)
            val parsed = TimeParser.parse(time) ?: throw IllegalArgumentException("bad time '$time'")
            val label = str(args, "label").ifBlank { "Alarm" }.take(40)
            ToolCall.SetAlarm(parsed.hour, parsed.minute, label)
        }
        "set_timer" -> {
            val secs = when (val v = args["seconds"]) {
                is Long -> v.toInt()
                is Double -> v.toInt()
                is String -> v.trim().toIntOrNull() ?: DurationParser.parseSeconds(v)
                else -> null
            } ?: throw IllegalArgumentException("missing seconds")
            require(secs in 1..MAX_TIMER_SECONDS) { "timer out of range: $secs" }
            ToolCall.SetTimer(secs)
        }
        "call_contact" -> ToolCall.CallContact(cleanName(str(args, "name", required = true)).also {
            require(it.isNotEmpty()) { "empty contact name" }
        })
        "draft_sms" -> {
            val name = cleanName(str(args, "name", required = true))
            require(name.isNotEmpty()) { "empty contact name" }
            val text = str(args, "text", required = true).trim()
            require(text.isNotEmpty()) { "empty message" }
            ToolCall.DraftSms(name, text.take(300))
        }
        "toggle" -> {
            val setting = parseSetting(str(args, "setting", required = true))
                ?: throw IllegalArgumentException("unknown setting")
            val state = parseState(str(args, "state"))
            ToolCall.Toggle(setting, state)
        }
        "media" -> ToolCall.Media(
            parseMedia(str(args, "action", required = true)) ?: throw IllegalArgumentException("unknown media action"),
        )
        "read_notifications" -> ToolCall.ReadNotifications
        "battery_status" -> ToolCall.BatteryStatus
        "get_time_date" -> ToolCall.GetTimeDate
        "chat" -> ToolCall.Chat(str(args, "text"))
        else -> throw IllegalArgumentException("unknown tool '$tool'")
    }

    private fun str(args: Map<String, Any?>, key: String, required: Boolean = false): String {
        val v = args[key]
        if (v == null) {
            require(!required) { "missing $key" }
            return ""
        }
        return when (v) {
            is String -> v
            is Long, is Double, is Boolean -> v.toString()
            else -> throw IllegalArgumentException("$key is not a string")
        }
    }

    /** "my mom" -> "mom", "the YouTube app" -> "YouTube". */
    fun cleanName(raw: String): String {
        var s = raw.trim().trim('.', ',', '!', '?', '"', '\'')
        val lower = s.lowercase()
        for (p in listOf("my ", "the ", "to ")) {
            if (lower.startsWith(p) && s.length > p.length) {
                s = s.substring(p.length)
                break
            }
        }
        s = s.replace(Regex("(?i)\\s+(app|application)$"), "")
        return s.trim().take(60)
    }

    fun parseSetting(raw: String): ToolCall.Setting? = when (raw.trim().lowercase().replace("-", "").replace(" ", "")) {
        "flashlight", "torch", "flash", "light" -> ToolCall.Setting.FLASHLIGHT
        "wifi", "wlan", "wireless" -> ToolCall.Setting.WIFI
        "bluetooth", "bt" -> ToolCall.Setting.BLUETOOTH
        "dnd", "donotdisturb", "silent", "silentmode", "focus" -> ToolCall.Setting.DND
        else -> null
    }

    fun parseState(raw: String): ToolCall.State = when (raw.trim().lowercase()) {
        "on", "enable", "enabled", "true", "start" -> ToolCall.State.ON
        "off", "disable", "disabled", "false", "stop" -> ToolCall.State.OFF
        else -> ToolCall.State.TOGGLE
    }

    fun parseMedia(raw: String): ToolCall.MediaAction? = when (raw.trim().lowercase()) {
        "play", "resume", "start", "continue" -> ToolCall.MediaAction.PLAY
        "pause", "stop", "halt" -> ToolCall.MediaAction.PAUSE
        "next", "skip", "forward" -> ToolCall.MediaAction.NEXT
        "prev", "previous", "back", "last" -> ToolCall.MediaAction.PREV
        else -> null
    }

    const val MAX_TIMER_SECONDS = 24 * 3600
}

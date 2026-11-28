package com.jarvis.assistant.router

/** A validated tool call produced by the router. */
sealed class ToolCall {
    data class OpenApp(val name: String) : ToolCall()
    data class SetAlarm(val hour: Int, val minute: Int, val label: String) : ToolCall()
    data class SetTimer(val seconds: Int) : ToolCall()
    data class CallContact(val name: String) : ToolCall()
    data class DraftSms(val name: String, val text: String) : ToolCall()
    data class Toggle(val setting: Setting, val state: State) : ToolCall()
    data class Media(val action: MediaAction) : ToolCall()
    data object ReadNotifications : ToolCall()
    data object BatteryStatus : ToolCall()
    data object GetTimeDate : ToolCall()
    data class Chat(val text: String) : ToolCall()

    enum class Setting { FLASHLIGHT, WIFI, BLUETOOTH, DND }
    enum class State { ON, OFF, TOGGLE }
    enum class MediaAction { PLAY, PAUSE, NEXT, PREV }

    /** Actions that must be confirmed by a spoken "yes" or a tap. */
    val needsConfirmation: Boolean get() = this is CallContact || this is DraftSms

    val toolName: String
        get() = when (this) {
            is OpenApp -> "open_app"
            is SetAlarm -> "set_alarm"
            is SetTimer -> "set_timer"
            is CallContact -> "call_contact"
            is DraftSms -> "draft_sms"
            is Toggle -> "toggle"
            is Media -> "media"
            ReadNotifications -> "read_notifications"
            BatteryStatus -> "battery_status"
            GetTimeDate -> "get_time_date"
            is Chat -> "chat"
        }
}

package com.jarvis.assistant.router

/**
 * System prompt (<400 tokens, one example per tool) and the GBNF grammar that
 * forces the model to emit exactly one valid tool call:
 *   {"tool":"...","args":{...}}
 */
object RouterPrompt {

    /** (user text, expected JSON) — one per tool. Also used by unit tests. */
    val EXAMPLES: List<Pair<String, String>> = listOf(
        "open youtube" to """{"tool":"open_app","args":{"name":"youtube"}}""",
        "wake me up at 6:30 am" to """{"tool":"set_alarm","args":{"time":"6:30 am","label":"Wake up"}}""",
        "set a timer for 10 minutes" to """{"tool":"set_timer","args":{"seconds":600}}""",
        "call mom" to """{"tool":"call_contact","args":{"name":"mom"}}""",
        "message rahul I am running late" to """{"tool":"draft_sms","args":{"name":"rahul","text":"I am running late"}}""",
        "turn on the torch" to """{"tool":"toggle","args":{"setting":"flashlight","state":"on"}}""",
        "skip this song" to """{"tool":"media","args":{"action":"next"}}""",
        "read my notifications" to """{"tool":"read_notifications","args":{}}""",
        "how much battery is left" to """{"tool":"battery_status","args":{}}""",
        "what time is it" to """{"tool":"get_time_date","args":{}}""",
        "who wrote hamlet" to """{"tool":"chat","args":{"text":"who wrote hamlet"}}""",
    )

    val SYSTEM: String = buildString {
        append("You are Jarvis, a voice assistant on an Android phone. ")
        append("Turn the user's request into exactly one JSON tool call.\n")
        append("Tools: open_app(name), set_alarm(time,label), set_timer(seconds), call_contact(name), ")
        append("draft_sms(name,text), toggle(setting=flashlight|wifi|bluetooth|dnd, state=on|off|toggle), ")
        append("media(action=play|pause|next|prev), read_notifications(), battery_status(), get_time_date(), chat(text).\n")
        append("Use chat for questions, small talk, or anything unclear. Never guess an action.\n")
        append("Examples:\n")
        for ((user, json) in EXAMPLES) append("User: ").append(user).append("\n").append(json).append("\n")
    }.trimEnd()

    /** GBNF. Compact JSON, fixed key order, strings capped at 80 characters. */
    val GRAMMAR: String = """
root ::= "{\"tool\":" call "}"
call ::= open-app | set-alarm | set-timer | call-contact | draft-sms | toggle | media | read-notifs | battery | time-date | chat
open-app ::= "\"open_app\",\"args\":{\"name\":" str "}"
set-alarm ::= "\"set_alarm\",\"args\":{\"time\":" str ",\"label\":" str "}"
set-timer ::= "\"set_timer\",\"args\":{\"seconds\":" num "}"
call-contact ::= "\"call_contact\",\"args\":{\"name\":" str "}"
draft-sms ::= "\"draft_sms\",\"args\":{\"name\":" str ",\"text\":" str "}"
toggle ::= "\"toggle\",\"args\":{\"setting\":" setting ",\"state\":" state "}"
setting ::= "\"flashlight\"" | "\"wifi\"" | "\"bluetooth\"" | "\"dnd\""
state ::= "\"on\"" | "\"off\"" | "\"toggle\""
media ::= "\"media\",\"args\":{\"action\":" media-action "}"
media-action ::= "\"play\"" | "\"pause\"" | "\"next\"" | "\"prev\""
read-notifs ::= "\"read_notifications\",\"args\":{}"
battery ::= "\"battery_status\",\"args\":{}"
time-date ::= "\"get_time_date\",\"args\":{}"
chat ::= "\"chat\",\"args\":{\"text\":" str "}"
str ::= "\"" char{0,80} "\""
char ::= [^"\\\x00-\x1F] | "\\" ["\\nt]
num ::= [0-9]{1,6}
""".trim()

    /** The router stops generating as soon as it knows the answer is "chat". */
    const val CHAT_PREFIX = "{\"tool\":\"chat\""
}

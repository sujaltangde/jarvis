package com.jarvis.assistant.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolParserTest {

    private fun ok(json: String): ToolCall {
        val r = ToolParser.parse(json)
        assertTrue("expected Ok for $json but got $r", r is ToolParser.Result.Ok)
        return (r as ToolParser.Result.Ok).call
    }

    private fun invalid(json: String) {
        val r = ToolParser.parse(json)
        assertTrue("expected Invalid for $json but got $r", r is ToolParser.Result.Invalid)
    }

    @Test
    fun parsesEveryTool() {
        assertEquals(ToolCall.OpenApp("youtube"), ok("""{"tool":"open_app","args":{"name":"youtube"}}"""))
        assertEquals(
            ToolCall.SetAlarm(6, 30, "Wake up"),
            ok("""{"tool":"set_alarm","args":{"time":"6:30 am","label":"Wake up"}}"""),
        )
        assertEquals(ToolCall.SetTimer(600), ok("""{"tool":"set_timer","args":{"seconds":600}}"""))
        assertEquals(ToolCall.CallContact("mom"), ok("""{"tool":"call_contact","args":{"name":"mom"}}"""))
        assertEquals(
            ToolCall.DraftSms("rahul", "I am running late"),
            ok("""{"tool":"draft_sms","args":{"name":"rahul","text":"I am running late"}}"""),
        )
        assertEquals(
            ToolCall.Toggle(ToolCall.Setting.FLASHLIGHT, ToolCall.State.ON),
            ok("""{"tool":"toggle","args":{"setting":"flashlight","state":"on"}}"""),
        )
        assertEquals(ToolCall.Media(ToolCall.MediaAction.NEXT), ok("""{"tool":"media","args":{"action":"next"}}"""))
        assertEquals(ToolCall.ReadNotifications, ok("""{"tool":"read_notifications","args":{}}"""))
        assertEquals(ToolCall.BatteryStatus, ok("""{"tool":"battery_status","args":{}}"""))
        assertEquals(ToolCall.GetTimeDate, ok("""{"tool":"get_time_date","args":{}}"""))
        assertEquals(ToolCall.Chat("hello"), ok("""{"tool":"chat","args":{"text":"hello"}}"""))
    }

    @Test
    fun everyPromptExampleParses() {
        for ((_, json) in RouterPrompt.EXAMPLES) ok(json)
    }

    @Test
    fun toleratesWhitespaceNoiseAndMissingArgs() {
        assertEquals(ToolCall.BatteryStatus, ok("""  {"tool" : "battery_status"}  """))
        assertEquals(ToolCall.GetTimeDate, ok("""Sure! {"tool":"get_time_date","args":{}} done"""))
        assertEquals(ToolCall.OpenApp("YouTube"), ok("""{"tool":"OPEN_APP","args":{"name":" the YouTube app "}}"""))
    }

    @Test
    fun rejectsBadOutput() {
        invalid("""not json""")
        invalid("""{"tool":"open_app","args":{"name":""}}""")
        invalid("""{"tool":"open_app","args":{}}""")
        invalid("""{"tool":"launch_rocket","args":{}}""")
        invalid("""{"tool":"set_timer","args":{"seconds":0}}""")
        invalid("""{"tool":"set_timer","args":{"seconds":999999}}""")
        invalid("""{"tool":"set_alarm","args":{"time":"tomorrow","label":"x"}}""")
        invalid("""{"tool":"set_alarm","args":{"time":"25:00","label":"x"}}""")
        invalid("""{"tool":"draft_sms","args":{"name":"rahul","text":""}}""")
        invalid("""{"tool":"toggle","args":{"setting":"oven","state":"on"}}""")
        invalid("""{"tool":"media","args":{"action":"explode"}}""")
        invalid("""{"tool":"open_app","args":"youtube"}""")
        invalid("""{"args":{}}""")
        invalid("""{"tool":"open_app","args":{"name":"youtube"}""") // truncated
    }

    @Test
    fun mapsSynonyms() {
        assertEquals(
            ToolCall.Toggle(ToolCall.Setting.FLASHLIGHT, ToolCall.State.OFF),
            ok("""{"tool":"toggle","args":{"setting":"torch","state":"disable"}}"""),
        )
        assertEquals(
            ToolCall.Toggle(ToolCall.Setting.WIFI, ToolCall.State.TOGGLE),
            ok("""{"tool":"toggle","args":{"setting":"Wi-Fi"}}"""),
        )
        assertEquals(
            ToolCall.Toggle(ToolCall.Setting.DND, ToolCall.State.ON),
            ok("""{"tool":"toggle","args":{"setting":"do not disturb","state":"on"}}"""),
        )
        assertEquals(ToolCall.Media(ToolCall.MediaAction.PREV), ok("""{"tool":"media","args":{"action":"previous"}}"""))
        assertEquals(ToolCall.Media(ToolCall.MediaAction.PAUSE), ok("""{"tool":"media","args":{"action":"stop"}}"""))
    }

    @Test
    fun timerAcceptsStringsAndDurations() {
        assertEquals(ToolCall.SetTimer(90), ok("""{"tool":"set_timer","args":{"seconds":"90"}}"""))
        assertEquals(ToolCall.SetTimer(300), ok("""{"tool":"set_timer","args":{"seconds":"5 minutes"}}"""))
        assertEquals(ToolCall.SetTimer(120), ok("""{"tool":"set_timer","args":{"seconds":120.0}}"""))
    }

    @Test
    fun alarmLabelDefaultsAndPmTimes() {
        assertEquals(ToolCall.SetAlarm(19, 15, "Alarm"), ok("""{"tool":"set_alarm","args":{"time":"7:15 pm","label":""}}"""))
        assertEquals(ToolCall.SetAlarm(18, 45, "Gym"), ok("""{"tool":"set_alarm","args":{"time":"18:45","label":"Gym"}}"""))
    }

    @Test
    fun confirmationIsRequiredForCallsAndMessagesOnly() {
        assertTrue(ToolCall.CallContact("a").needsConfirmation)
        assertTrue(ToolCall.DraftSms("a", "b").needsConfirmation)
        assertTrue(!ToolCall.OpenApp("a").needsConfirmation)
        assertTrue(!ToolCall.SetTimer(5).needsConfirmation)
    }
}

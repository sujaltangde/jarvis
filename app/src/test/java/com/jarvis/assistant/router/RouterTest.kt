package com.jarvis.assistant.router

import com.jarvis.assistant.tools.NotificationSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterTest {

    @Test
    fun systemPromptIsShortAndHasOneExamplePerTool() {
        // ~4 chars per token for this mix of English and JSON; keep well under 400 tokens.
        assertTrue("prompt too long: ${RouterPrompt.SYSTEM.length} chars", RouterPrompt.SYSTEM.length < 1600)
        val toolsInExamples = RouterPrompt.EXAMPLES.map { (_, json) ->
            (ToolParser.parse(json) as ToolParser.Result.Ok).call.toolName
        }
        assertEquals(ToolParser.TOOL_NAMES.toSet(), toolsInExamples.toSet())
        assertEquals(ToolParser.TOOL_NAMES.size, toolsInExamples.size)
    }

    @Test
    fun grammarCoversEveryTool() {
        for (name in ToolParser.TOOL_NAMES) {
            assertTrue("grammar misses $name", RouterPrompt.GRAMMAR.contains("\\\"$name\\\""))
        }
        assertTrue(RouterPrompt.GRAMMAR.startsWith("root ::="))
    }

    @Test
    fun grammarRulesAreAllDefined() {
        val defined = Regex("(?m)^([a-z-]+) ::=").findAll(RouterPrompt.GRAMMAR).map { it.groupValues[1] }.toSet()
        // Strip char classes (first: they may contain quotes), string literals and repetitions;
        // every remaining identifier must then be a defined rule.
        val stripped = RouterPrompt.GRAMMAR
            .replace(Regex("\\[(\\\\.|[^\\]\\\\])*]"), " ")
            .replace(Regex("\"(\\\\.|[^\"\\\\])*\""), " ")
            .replace(Regex("\\{\\d+,\\d+}"), " ")
        val used = Regex("[a-z][a-z-]*").findAll(stripped).map { it.value }.toSet()
        assertEquals(emptySet<String>(), used - defined)
    }

    @Test
    fun chatPrefixMatchesGrammar() {
        assertTrue(RouterPrompt.CHAT_PREFIX == """{"tool":"chat"""")
    }

    @Test
    fun normalizesSpeechArtefacts() {
        assertEquals("set an alarm for 7 pm", Router.normalizeUtterance("Hey Jarvis, set an alarm for 7 p.m."))
        assertEquals("wake me at 6:30 am", Router.normalizeUtterance("  wake me at 6:30 a.m.  "))
        assertEquals("open camera", Router.normalizeUtterance("jarvis open camera"))
        assertEquals("open camera", Router.normalizeUtterance("Hey Grifi, open camera"))
        assertEquals("what time is it", Router.normalizeUtterance("griffy what time is it"))
        // A name inside the sentence is kept.
        assertEquals("call grifi", Router.normalizeUtterance("call grifi"))
    }

    @Test
    fun postProcessFallsBackToChatWithoutEvidence() {
        // The model claimed a call, but the user never asked for one.
        assertEquals(ToolCall.Chat("tell me about my mom"), Router.postProcess(ToolCall.CallContact("mom"), "tell me about my mom"))
        assertEquals(ToolCall.CallContact("mom"), Router.postProcess(ToolCall.CallContact("mom"), "call mom"))
        assertEquals(ToolCall.OpenApp("youtube"), Router.postProcess(ToolCall.OpenApp("youtube"), "youtube"))
        assertEquals(ToolCall.Chat("what is love"), Router.postProcess(ToolCall.Media(ToolCall.MediaAction.PLAY), "what is love"))
    }

    @Test
    fun postProcessFixesNumbersFromTheUtterance() {
        // Small models are bad at arithmetic; trust the words the user said.
        assertEquals(
            ToolCall.SetTimer(5400),
            Router.postProcess(ToolCall.SetTimer(130), "set a timer for 1 hour and 30 minutes"),
        )
        val alarm = Router.postProcess(ToolCall.SetAlarm(7, 0, "Alarm"), "set an alarm for 7:15 pm")
        assertEquals(ToolCall.SetAlarm(19, 15, "Alarm"), alarm)
        assertEquals(
            ToolCall.Toggle(ToolCall.Setting.FLASHLIGHT, ToolCall.State.OFF),
            Router.postProcess(ToolCall.Toggle(ToolCall.Setting.FLASHLIGHT, ToolCall.State.ON), "turn the torch off"),
        )
    }

    @Test
    fun notificationSummaryIsBrief() {
        assertEquals("You have no new notifications.", NotificationSummary.summarize(emptyList()))
        val one = listOf(NotificationSummary.Item("WhatsApp", "Mom", "Call me when free", 10))
        assertEquals("One notification from WhatsApp: Mom says Call me when free.", NotificationSummary.summarize(one))
        val many = listOf(
            NotificationSummary.Item("WhatsApp", "Mom", "Call me", 30),
            NotificationSummary.Item("WhatsApp", "Rahul", "Hi", 20),
            NotificationSummary.Item("Gmail", "Bank", "Statement ready", 10),
        )
        assertEquals(
            "You have 3 notifications: 2 from WhatsApp and 1 from Gmail. The latest is from WhatsApp: Mom says Call me.",
            NotificationSummary.summarize(many),
        )
    }
}

package com.jarvis.assistant.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceStreamerTest {

    @Test
    fun emitsSentencesAsSoonAsTheyAreComplete() {
        val s = SentenceStreamer(maxSentences = 2)
        assertEquals(emptyList<String>(), s.push("Paris is the "))
        assertEquals(listOf("Paris is the capital of France."), s.push("capital of France. It is"))
        assertFalse(s.isDone)
        assertEquals(listOf("It is known for the Eiffel Tower."), s.push(" known for the Eiffel Tower. Also"))
        assertTrue(s.isDone)
        assertEquals("Paris is the capital of France. It is known for the Eiffel Tower.", s.spokenText())
    }

    @Test
    fun finishFlushesTrailingText() {
        val s = SentenceStreamer(maxSentences = 2)
        s.push("Sure thing")
        assertEquals(listOf("Sure thing"), s.finish())
    }

    @Test
    fun decimalsAndAbbreviationsDoNotSplit() {
        val s = SentenceStreamer(maxSentences = 2)
        assertEquals(emptyList<String>(), s.push("Pi is about 3.14 and Dr. Who "))
        assertEquals(listOf("Pi is about 3.14 and Dr. Who is fiction."), s.push("is fiction. "))
    }

    @Test
    fun reasoningInsideThinkTagsIsNeverSpoken() {
        val s = SentenceStreamer(maxSentences = 2)
        assertEquals(emptyList<String>(), s.push("<think>The user wants a joke. "))
        assertTrue(s.isThinking)
        assertEquals(emptyList<String>(), s.push("Pick a short one.</thi"))
        assertEquals(listOf("Why did the phone nap?"), s.push("nk>\n\nWhy did the phone nap? It"))
        assertEquals(listOf("It was tired."), s.push(" was tired. Done."))
        assertEquals("Why did the phone nap? It was tired.", s.spokenText())
    }

    @Test
    fun thinkingModeStartsInsideTheReasoningBlock() {
        // Qwen3.5's template opens <think> in the prompt, so the output only contains "…</think>".
        val s = SentenceStreamer(maxSentences = 2, startsInThink = true)
        assertEquals(emptyList<String>(), s.push("Let me think. Two plus two is four. "))
        assertEquals(emptyList<String>(), s.push("</think>\n\nIt is "))
        assertEquals(listOf("It is four."), s.push("four. "))
        assertEquals("", SentenceStreamer.visibleText("<think>still going", final = true))
    }

    @Test
    fun partialTagsAreHeldBackWhileStreaming() {
        assertEquals("Hello ", SentenceStreamer.visibleText("Hello <thi", final = false))
        assertEquals("Hello <b", SentenceStreamer.visibleText("Hello <b", final = false))
        assertEquals("A  B", SentenceStreamer.visibleText("A <think>x</think> B", final = true))
    }

    @Test
    fun markdownAndEmojiAreRemoved() {
        assertEquals("Hello there!", ReplyFormatter.clean("**Hello** there! 😀"))
        assertEquals("First Second", ReplyFormatter.clean("- First\n- Second"))
    }

    @Test
    fun forSpeechKeepsTwoSentences() {
        assertEquals("One. Two!", ReplyFormatter.forSpeech("One. Two! Three? Four."))
    }
}

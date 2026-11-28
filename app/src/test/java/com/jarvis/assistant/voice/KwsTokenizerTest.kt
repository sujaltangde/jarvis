package com.jarvis.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KwsTokenizerTest {
    // Gradle runs unit tests with the module directory as working directory.
    private val assets = File("src/main/assets/kws")
    private val tok = File(assets, "vocab.tsv").inputStream().use { KwsTokenizer.load(it) }
    private val tokens = File(assets, "tokens.txt").readLines().map { it.substringBefore(' ') }.toSet()

    @Test
    fun matchesTheModelsOfficialKeywordTokenization() {
        // From sherpa-onnx-kws-zipformer-gigaspeech-3.3M keywords_raw.txt / keywords.txt
        val official = mapOf(
            "HELLO WORLD" to "▁HE LL O ▁WORLD",
            "HI GOOGLE" to "▁HI ▁GO O G LE",
            "HEY SIRI" to "▁HE Y ▁S I RI",
            "ALEXA" to "▁A LE X A",
            "LOVE AND PEACE" to "▁LOVE ▁AND ▁P E A CE",
            "PLAY MUSIC" to "▁PLAY ▁MU S IC",
            "GO HOME" to "▁GO ▁HOME",
            "HAPPY NEW YEAR" to "▁HA PP Y ▁NEW ▁YEAR",
            "MERRY CHRISTMAS" to "▁ME R RY ▁ CH R IST MA S",
            "LIGHT UP" to "▁ L IGHT ▁UP",
            "LOVELY CHILD" to "▁LOVE LY ▁CHI L D",
            "FOREVER" to "▁FOR E VER",
        )
        for ((phrase, expected) in official) {
            assertEquals(phrase, expected, tok.encode(phrase)?.joinToString(" "))
        }
    }

    @Test
    fun heyJarvis() {
        assertEquals(listOf("▁HE", "Y", "▁JA", "R", "VI", "S"), tok.encode("Hey, Jarvis!"))
        assertEquals(
            "▁HE Y ▁JA R VI S :1.50 #0.25 @hey_jarvis",
            tok.keywordLine("Hey, Jarvis!", 1.5f, 0.25f),
        )
    }

    @Test
    fun heyGrifiIsTheDefaultWakePhrase() {
        assertEquals("hey grifi", com.jarvis.assistant.Settings.DEFAULT_WAKE_PHRASE)
        assertEquals(listOf("▁HE", "Y", "▁G", "RI", "F", "I"), tok.encode("Hey Grifi"))
        // Must equal WakeWordEngine's built-in fallback line.
        assertEquals("▁HE Y ▁G RI F I :1.50 #0.25 @hey_grifi", tok.keywordLine("hey grifi", 1.5f, 0.25f))
        assertTrue(tok.encode("hey grifi")!!.all { it in tokens })
    }

    @Test
    fun bundledStopKeywordMatchesTokenizer() {
        val line = File(assets, "keywords.txt").readLines().first { it.contains("@stop") }
        val pieces = line.split(' ').filter { !it.startsWith(":") && !it.startsWith("#") && !it.startsWith("@") }
        assertEquals(tok.encode("stop"), pieces)
    }

    @Test
    fun everyPieceExistsInTheModelVocabulary() {
        for (p in listOf("hey jarvis", "ok jarvis", "hello computer", "wake up buddy", "jarvis")) {
            val pieces = tok.encode(p)
            assertTrue(p, pieces != null && pieces.all { it in tokens })
        }
    }

    @Test
    fun rejectsEmptyPhrases() {
        assertNull(tok.encode(""))
        assertNull(tok.encode("123 !!"))
        assertEquals("ok_jarvis", KwsTokenizer.label("OK, Jarvis"))
    }
}

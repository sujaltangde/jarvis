package com.jarvis.assistant.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParsersTest {
    private val nine = 9 * 60 // "now" = 09:00 for ambiguous times

    private fun t(text: String, now: Int = nine) = TimeParser.parse(text, now)

    @Test
    fun timeParser() {
        assertEquals(TimeParser.Time(6, 30), t("6:30 am"))
        assertEquals(TimeParser.Time(18, 30), t("6:30 pm"))
        assertEquals(TimeParser.Time(18, 30), t("6.30pm"))
        assertEquals(TimeParser.Time(18, 45), t("18:45"))
        assertEquals(TimeParser.Time(19, 0), t("7 pm"))
        assertEquals(TimeParser.Time(0, 15), t("12:15 am"))
        assertEquals(TimeParser.Time(12, 0), t("12 pm"))
        assertEquals(TimeParser.Time(12, 0), t("noon"))
        assertEquals(TimeParser.Time(0, 0), t("midnight"))
        assertEquals(TimeParser.Time(7, 30), t("0730"))
        assertEquals(TimeParser.Time(6, 30), t("half past 6 in the morning"))
        assertEquals(TimeParser.Time(7, 45), t("quarter to 8 morning"))
        assertEquals(TimeParser.Time(21, 0), t("wake me at 9 tonight"))
        assertEquals(TimeParser.Time(7, 0), t("set an alarm for 7 tomorrow morning"))
        assertEquals(TimeParser.Time(6, 0), t("6 o'clock in the morning"))
        assertNull(t("tomorrow"))
        assertNull(t("25:00"))
        assertNull(t("13 pm"))
    }

    @Test
    fun ambiguousTimesPickTheNextOccurrence() {
        assertEquals(TimeParser.Time(19, 0), t("7:00", now = 10 * 60)) // 10am -> 7pm is next
        assertEquals(TimeParser.Time(7, 0), t("7:00", now = 22 * 60)) // 10pm -> 7am is next
    }

    @Test
    fun timeFormat() {
        assertEquals("6:30 AM", TimeParser.format(TimeParser.Time(6, 30)))
        assertEquals("6 PM", TimeParser.format(TimeParser.Time(18, 0)))
        assertEquals("12:05 AM", TimeParser.format(TimeParser.Time(0, 5)))
        assertEquals("12 PM", TimeParser.format(TimeParser.Time(12, 0)))
    }

    @Test
    fun durationParser() {
        assertEquals(300, DurationParser.parseSeconds("set a timer for 5 minutes"))
        assertEquals(5400, DurationParser.parseSeconds("1 hour and 30 minutes"))
        assertEquals(90, DurationParser.parseSeconds("90 seconds"))
        assertEquals(3600, DurationParser.parseSeconds("timer for an hour"))
        assertEquals(1800, DurationParser.parseSeconds("half an hour"))
        assertEquals(900, DurationParser.parseSeconds("a quarter of an hour"))
        assertEquals(150, DurationParser.parseSeconds("two and a half minutes"))
        assertEquals(5400, DurationParser.parseSeconds("1.5 hours"))
        assertEquals(600, DurationParser.parseSeconds("10-minute timer"))
        assertEquals(600, DurationParser.parseSeconds("10min"))
        assertEquals(30, DurationParser.parseSeconds("half a minute"))
        assertEquals(180, DurationParser.parseSeconds("a few minutes"))
        assertNull(DurationParser.parseSeconds("set a timer"))
        assertNull(DurationParser.parseSeconds("wake me at 7 am"))
    }

    @Test
    fun durationDescribe() {
        assertEquals("5 minutes", DurationParser.describe(300))
        assertEquals("1 minute 30 seconds", DurationParser.describe(90))
        assertEquals("1 hour 30 minutes", DurationParser.describe(5400))
    }

    @Test
    fun fuzzyMatcherFindsApps() {
        val apps = listOf(
            "YouTube", "YouTube Music", "WhatsApp", "WhatsApp Business", "Instagram", "Calculator",
            "Camera", "Settings", "Gmail", "Google", "Phone", "Messages", "Clock", "Spotify",
        )
        fun best(q: String) = FuzzyMatcher.best(q, apps) { it }?.first
        assertEquals("YouTube", best("youtube"))
        assertEquals("YouTube", best("you tube"))
        assertEquals("YouTube", best("youtub"))
        assertEquals("YouTube Music", best("youtube music"))
        assertEquals("WhatsApp", best("whatsapp"))
        assertEquals("WhatsApp", best("whats app"))
        assertEquals("Instagram", best("insta"))
        assertEquals("Calculator", best("calculator"))
        assertEquals("Camera", best("camera"))
        assertEquals("Settings", best("setting"))
        assertEquals("Spotify", best("spotify"))
        assertNull(best("netflix"))
        assertNull(best("xq"))
    }

    @Test
    fun fuzzyMatcherFindsContacts() {
        val people = listOf("Mom", "Rahul Sharma", "Rahul Verma", "Priya", "Dad Office", "Dr Mehta")
        fun best(q: String) = FuzzyMatcher.best(q, people, threshold = 0.66) { it }?.first
        assertEquals("Mom", best("mom"))
        assertEquals("Priya", best("priya"))
        assertEquals("Rahul Sharma", best("rahul sharma"))
        assertEquals("Dr Mehta", best("mehta"))
        assertNull(best("vikram"))
    }

    @Test
    fun yesNo() {
        for (y in listOf("yes", "Yeah", "yes please", "ok call him", "haan", "sure", "go ahead")) {
            assertEquals(y, YesNo.Answer.YES, YesNo.classify(y))
        }
        for (n in listOf("no", "nope", "cancel", "don't", "yes no wait", "never mind", "not now")) {
            assertEquals(n, YesNo.Answer.NO, YesNo.classify(n))
        }
        for (u in listOf("", "hmm", "what is the weather like in Delhi today really")) {
            assertEquals(u, YesNo.Answer.UNKNOWN, YesNo.classify(u))
        }
    }
}

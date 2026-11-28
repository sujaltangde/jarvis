package com.jarvis.assistant.router

/**
 * Parses clock times from model output or raw speech:
 * "6:30 am", "6.30pm", "18:45", "7 pm", "7 o'clock", "at 7", "noon", "midnight",
 * "half past 6", "quarter to 8".
 * Times without am/pm are resolved to the next occurrence after [nowMinutes]
 * (minutes since midnight), unless words like "morning"/"evening" decide it.
 */
object TimeParser {
    data class Time(val hour: Int, val minute: Int)

    private val hhmm = Regex("\\b(\\d{1,2})\\s*[:.]\\s*(\\d{2})\\s*(am|pm|a\\.m\\.?|p\\.m\\.?)?(?![\\w])", RegexOption.IGNORE_CASE)
    private val hAmPm = Regex("\\b(\\d{1,2})\\s*(am|pm|a\\.m\\.?|p\\.m\\.?)(?![\\w])", RegexOption.IGNORE_CASE)
    private val compact = Regex("\\b([01]\\d|2[0-3])([0-5]\\d)\\b")
    private val atHour = Regex("\\b(?:at|for|by)\\s+(\\d{1,2})(?:\\s*o'?\\s*clock)?\\b", RegexOption.IGNORE_CASE)
    private val oclock = Regex("\\b(\\d{1,2})\\s*o'?\\s*clock\\b", RegexOption.IGNORE_CASE)
    private val bareHour = Regex("^\\s*(\\d{1,2})\\s*$")
    private val halfPast = Regex("\\bhalf\\s+past\\s+(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
    private val quarterPast = Regex("\\bquarter\\s+past\\s+(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
    private val quarterTo = Regex("\\bquarter\\s+to\\s+(\\d{1,2})\\b", RegexOption.IGNORE_CASE)

    fun parse(text: String, nowMinutes: Int = currentMinutes()): Time? {
        val t = text.lowercase()
        when {
            Regex("\\bnoon\\b|\\bmidday\\b").containsMatchIn(t) -> return Time(12, 0)
            Regex("\\bmidnight\\b").containsMatchIn(t) -> return Time(0, 0)
        }
        hhmm.find(t)?.let { m ->
            return resolve(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3], t, nowMinutes)
        }
        hAmPm.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 0, m.groupValues[2], t, nowMinutes) }
        halfPast.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 30, "", t, nowMinutes) }
        quarterPast.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 15, "", t, nowMinutes) }
        quarterTo.find(t)?.let { m ->
            val h = m.groupValues[1].toInt()
            return resolve(if (h == 1) 12 else if (h == 0) 23 else h - 1, 45, "", t, nowMinutes)
        }
        compact.find(t)?.let { m -> return Time(m.groupValues[1].toInt(), m.groupValues[2].toInt()) }
        oclock.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 0, "", t, nowMinutes) }
        atHour.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 0, "", t, nowMinutes) }
        bareHour.find(t)?.let { m -> return resolve(m.groupValues[1].toInt(), 0, "", t, nowMinutes) }
        return null
    }

    private fun resolve(h: Int, m: Int, meridiem: String, context: String, nowMinutes: Int): Time? {
        if (m !in 0..59) return null
        val mer = meridiem.replace(".", "").lowercase()
        if (mer == "am" || mer == "pm") {
            if (h !in 1..12) return null
            val hour = when {
                mer == "am" && h == 12 -> 0
                mer == "pm" && h != 12 -> h + 12
                else -> h
            }
            return Time(hour, m)
        }
        if (h !in 0..23) return null
        if (h == 0 || h > 12) return Time(h, m)
        // 1..12 with no am/pm: use context words, else the next occurrence.
        val pmWords = Regex("\\b(evening|night|tonight|afternoon|pm)\\b")
        val amWords = Regex("\\b(morning|am|dawn)\\b")
        return when {
            pmWords.containsMatchIn(context) -> Time(if (h == 12) 12 else h + 12, m)
            amWords.containsMatchIn(context) -> Time(if (h == 12) 0 else h, m)
            else -> {
                val am = (if (h == 12) 0 else h) * 60 + m
                val pm = (if (h == 12) 12 else h + 12) * 60 + m
                val next = listOf(am, pm).minByOrNull { (it - nowMinutes + 1440) % 1440 }!!
                Time(next / 60, next % 60)
            }
        }
    }

    fun format(t: Time): String {
        val h12 = when {
            t.hour == 0 -> 12
            t.hour > 12 -> t.hour - 12
            else -> t.hour
        }
        val ampm = if (t.hour < 12) "AM" else "PM"
        return if (t.minute == 0) "$h12 $ampm" else "$h12:${t.minute.toString().padStart(2, '0')} $ampm"
    }

    private fun currentMinutes(): Int {
        val c = java.util.Calendar.getInstance()
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
    }
}

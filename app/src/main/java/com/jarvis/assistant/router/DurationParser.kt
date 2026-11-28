package com.jarvis.assistant.router

/**
 * Parses spoken durations into seconds: "5 minutes", "1 hour and 30 minutes",
 * "90 seconds", "an hour", "half an hour", "two and a half minutes", "1.5 hours", "10 min".
 * Used to fill set_timer reliably instead of trusting a 0.6B model's arithmetic.
 */
object DurationParser {
    private val words = mapOf(
        "a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0,
        "five" to 5.0, "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0, "ten" to 10.0,
        "eleven" to 11.0, "twelve" to 12.0, "fifteen" to 15.0, "twenty" to 20.0, "thirty" to 30.0,
        "forty-five" to 45.0, "forty" to 40.0, "fifty" to 50.0, "sixty" to 60.0, "ninety" to 90.0,
        "couple" to 2.0, "few" to 3.0,
    )

    private const val UNIT = "(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)"
    private val wordAlt = words.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    // Digits may touch the unit ("10min"); number words need a space ("ten minutes").
    private val part = Regex(
        "\\b(?:(\\d+(?:\\.\\d+)?)\\s*|($wordAlt)\\s+)(and\\s+a\\s+half\\s+)?(?:of\\s+)?$UNIT\\b",
        RegexOption.IGNORE_CASE,
    )
    private val halfAn = Regex("\\bhalf\\s+(?:an?\\s+)?(hour|minute)\\b", RegexOption.IGNORE_CASE)
    private val quarterHour = Regex("\\b(?:a\\s+)?quarter\\s+(?:of\\s+)?an?\\s+hour\\b", RegexOption.IGNORE_CASE)

    fun parseSeconds(text: String): Int? {
        var t = text.lowercase().replace(Regex("(\\d)-(min|minute|sec|second|hour)"), "$1 $2")
        var total = 0.0
        var found = false
        for (m in halfAn.findAll(t)) {
            found = true
            total += if (m.groupValues[1] == "hour") 1800.0 else 30.0
        }
        t = halfAn.replace(t, " ")
        for (m in quarterHour.findAll(t)) {
            found = true
            total += 900.0
        }
        t = quarterHour.replace(t, " ")
        for (m in part.findAll(t)) {
            val n = m.groupValues[1].toDoubleOrNull() ?: words[m.groupValues[2]] ?: continue
            val half = if (m.groupValues[3].isNotEmpty()) 0.5 else 0.0
            val mult = when (m.groupValues[4][0]) {
                'h' -> 3600.0
                'm' -> 60.0
                else -> 1.0
            }
            total += (n + half) * mult
            found = true
        }
        if (!found) return null
        val secs = Math.round(total).toInt()
        return if (secs > 0) secs else null
    }

    /** 300 -> "5 minutes", 90 -> "1 minute 30 seconds". */
    fun describe(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        val parts = ArrayList<String>()
        if (h > 0) parts += if (h == 1) "1 hour" else "$h hours"
        if (m > 0) parts += if (m == 1) "1 minute" else "$m minutes"
        if (s > 0) parts += if (s == 1) "1 second" else "$s seconds"
        return if (parts.isEmpty()) "0 seconds" else parts.joinToString(" ")
    }
}

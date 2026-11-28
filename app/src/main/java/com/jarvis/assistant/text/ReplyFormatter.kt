package com.jarvis.assistant.text

/** Cleans model output so it sounds right when spoken by TTS. */
object ReplyFormatter {
    private val thinkBlock = Regex("(?s)<think>.*?</think>")
    private val markdown = Regex("[*_`#>]+")
    private val bullet = Regex("(?m)^\\s*(?:[-•]|\\d+[.)])\\s+")
    private val spaces = Regex("\\s+")
    private val sentenceSplit = Regex("(?<=[.!?])\\s+")

    fun clean(raw: String): String {
        var s = thinkBlock.replace(raw, " ")
        s = s.replace("<think>", " ").replace("</think>", " ")
        s = s.replace(Regex("<\\|[^|]*\\|>"), " ")
        s = bullet.replace(s, "")
        s = markdown.replace(s, "")
        s = removeEmoji(s)
        return spaces.replace(s, " ").trim()
    }

    /** Clean text and keep at most [maxSentences] sentences / [maxChars] characters. */
    fun forSpeech(raw: String, maxSentences: Int = 2, maxChars: Int = 320): String {
        val c = clean(raw)
        if (c.isEmpty()) return c
        val parts = sentenceSplit.split(c).filter { it.isNotBlank() }
        var out = parts.take(maxSentences).joinToString(" ")
        if (out.length > maxChars) {
            val cut = out.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 2 } ?: maxChars
            out = out.substring(0, cut).trimEnd(',', ';', ':', ' ') + "."
        }
        return out
    }

    private fun removeEmoji(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val emoji = cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0xFE00..0xFE0F ||
                cp == 0x200D || cp in 0x1F1E6..0x1F1FF
            if (!emoji) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }
}

/**
 * Splits streamed model text into sentences as soon as they are complete, so
 * the first sentence can be spoken while the rest is still being generated.
 */
class SentenceStreamer(private val maxSentences: Int = 2) {
    private val buf = StringBuilder()
    private var consumed = 0
    private val emitted = ArrayList<String>()

    val isDone: Boolean get() = emitted.size >= maxSentences

    /** Adds a piece of text; returns newly completed sentences. */
    fun push(piece: String): List<String> {
        buf.append(piece)
        return drain(final = false)
    }

    /** Call when generation ended; returns the remaining partial sentence, if any. */
    fun finish(): List<String> = drain(final = true)

    fun spokenText(): String = emitted.joinToString(" ")

    /** Everything generated so far, cleaned (for live display). */
    fun displayText(): String = ReplyFormatter.clean(buf.toString())

    private fun drain(final: Boolean): List<String> {
        val out = ArrayList<String>()
        while (emitted.size < maxSentences) {
            val rest = buf.substring(consumed)
            val end = boundary(rest)
            if (end < 0) {
                if (final) {
                    val s = ReplyFormatter.clean(rest)
                    if (s.isNotEmpty()) {
                        out += s
                        emitted += s
                    }
                    consumed = buf.length
                }
                break
            }
            val s = ReplyFormatter.clean(rest.substring(0, end))
            consumed += end
            if (s.isNotEmpty()) {
                out += s
                emitted += s
            }
        }
        return out
    }

    /** Index just after the first sentence end (". " "! " "? " or newline), or -1. */
    private fun boundary(s: String): Int {
        for (i in s.indices) {
            val c = s[i]
            if (c == '\n' && s.substring(0, i).isNotBlank()) return i + 1
            if ((c == '.' || c == '!' || c == '?') && i + 1 < s.length && s[i + 1].isWhitespace()) {
                val word = s.substring(0, i).trimEnd().substringAfterLast(' ')
                if (word.lowercase() in ABBREVIATIONS) continue
                if (s.substring(0, i).isBlank()) continue
                return i + 1
            }
        }
        return -1
    }

    private companion object {
        val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "vs", "e.g", "i.e", "etc", "no")
    }
}

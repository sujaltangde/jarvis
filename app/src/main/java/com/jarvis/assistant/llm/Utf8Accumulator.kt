package com.jarvis.assistant.llm

/**
 * Collects raw UTF-8 bytes from token pieces. A multi-byte character can be split
 * across two tokens, so we only decode complete sequences and keep the rest pending.
 */
class Utf8Accumulator {
    private var pending = ByteArray(0)
    private val text = StringBuilder()

    /** Adds bytes and returns the newly completed text (may be empty). */
    fun push(bytes: ByteArray): String {
        val data = if (pending.isEmpty()) bytes else pending + bytes
        val cut = completeLength(data)
        pending = if (cut < data.size) data.copyOfRange(cut, data.size) else ByteArray(0)
        if (cut == 0) return ""
        val s = String(data, 0, cut, Charsets.UTF_8)
        text.append(s)
        return s
    }

    /** Flushes any incomplete trailing bytes (decoded with replacement chars). */
    fun finish(): String {
        if (pending.isEmpty()) return ""
        val s = String(pending, Charsets.UTF_8)
        pending = ByteArray(0)
        text.append(s)
        return s
    }

    fun text(): String = text.toString()

    companion object {
        /** Length of the longest prefix of [d] that does not end in an incomplete UTF-8 sequence. */
        fun completeLength(d: ByteArray): Int {
            var i = d.size - 1
            var back = 0
            while (i >= 0 && back < 4) {
                val b = d[i].toInt() and 0xFF
                if (b and 0xC0 == 0x80) { // continuation byte
                    i--
                    back++
                    continue
                }
                val need = when {
                    b < 0x80 -> 1
                    b shr 5 == 0x6 -> 2
                    b shr 4 == 0xE -> 3
                    b shr 3 == 0x1E -> 4
                    else -> 1 // invalid lead byte: let the decoder replace it
                }
                return if (d.size - i >= need) d.size else i
            }
            return d.size
        }
    }
}

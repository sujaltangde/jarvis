package com.jarvis.assistant.llm

import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8AccumulatorTest {

    @Test
    fun asciiPassesThrough() {
        val acc = Utf8Accumulator()
        assertEquals("Hello", acc.push("Hello".toByteArray()))
        assertEquals(" world", acc.push(" world".toByteArray()))
        assertEquals("Hello world", acc.text())
    }

    @Test
    fun multiByteCharacterSplitAcrossTokens() {
        val bytes = "नमस्ते 👋".toByteArray(Charsets.UTF_8)
        val acc = Utf8Accumulator()
        val out = StringBuilder()
        // Feed one byte at a time, as a worst case of token boundaries.
        for (b in bytes) out.append(acc.push(byteArrayOf(b)))
        out.append(acc.finish())
        assertEquals("नमस्ते 👋", out.toString())
        assertEquals("नमस्ते 👋", acc.text())
    }

    @Test
    fun incompleteTailIsHeldBack() {
        val euro = "€".toByteArray(Charsets.UTF_8) // 3 bytes
        val acc = Utf8Accumulator()
        assertEquals("a", acc.push(byteArrayOf('a'.code.toByte(), euro[0], euro[1])))
        assertEquals("€", acc.push(byteArrayOf(euro[2])))
    }

    @Test
    fun completeLengthHandlesEmptyInput() {
        assertEquals(0, Utf8Accumulator.completeLength(ByteArray(0)))
    }
}

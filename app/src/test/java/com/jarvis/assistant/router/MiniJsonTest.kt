package com.jarvis.assistant.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MiniJsonTest {

    @Test
    fun parsesNestedObjects() {
        val v = MiniJson.parse("""{"tool":"set_timer","args":{"seconds":300,"x":[1,2.5,true,null]}}""")
        assertTrue(v is Map<*, *>)
        val m = v as Map<*, *>
        assertEquals("set_timer", m["tool"])
        val args = m["args"] as Map<*, *>
        assertEquals(300L, args["seconds"])
        assertEquals(listOf(1L, 2.5, true, null), args["x"])
    }

    @Test
    fun handlesEscapesAndUnicode() {
        val v = MiniJson.parse("""{"t":"say \"hi\"\né"}""") as Map<*, *>
        assertEquals("say \"hi\"\né", v["t"])
    }

    @Test
    fun rejectsInvalidJson() {
        for (bad in listOf("{", "{\"a\":}", "{\"a\":1,}", "{'a':1}", "[1,2", "{\"a\":1} x", "")) {
            try {
                MiniJson.parse(bad)
                fail("expected failure for: $bad")
            } catch (e: MiniJson.ParseException) {
                // expected
            }
        }
    }

    @Test
    fun extractsFirstBalancedObject() {
        assertEquals("""{"a":"}"}""", MiniJson.extractObject("""noise {"a":"}"} trailing"""))
        assertEquals("""{"a":{"b":1}}""", MiniJson.extractObject("""```json {"a":{"b":1}} ```"""))
        assertNull(MiniJson.extractObject("no json here"))
        assertNull(MiniJson.extractObject("""{"unterminated": 1"""))
    }
}

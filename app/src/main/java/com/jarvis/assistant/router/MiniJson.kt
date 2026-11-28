package com.jarvis.assistant.router

/**
 * Tiny strict JSON parser (objects, arrays, strings, numbers, true/false/null).
 * Pure Kotlin so it works in plain JVM unit tests (android.jar's org.json is stubbed).
 * Objects become LinkedHashMap<String, Any?>, arrays List<Any?>, numbers Long or Double.
 */
object MiniJson {
    class ParseException(msg: String, val pos: Int) : Exception("$msg at $pos")

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.value(0)
        p.skipWs()
        if (!p.atEnd()) throw ParseException("Trailing characters", p.i)
        return v
    }

    /** Returns the first balanced {...} block in [text], or null. Handles strings/escapes. */
    fun extractObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private class Parser(val s: String) {
        var i = 0

        fun atEnd() = i >= s.length

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > 32) throw ParseException("Too deep", i)
            skipWs()
            if (atEnd()) throw ParseException("Unexpected end", i)
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw ParseException("Unexpected '$c'", i)
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw ParseException("Expected $word", i)
            i += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++ // {
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return m
            }
            while (true) {
                skipWs()
                if (atEnd() || s[i] != '"') throw ParseException("Expected key", i)
                val k = str()
                skipWs()
                if (atEnd() || s[i] != ':') throw ParseException("Expected ':'", i)
                i++
                m[k] = value(depth + 1)
                skipWs()
                if (atEnd()) throw ParseException("Unterminated object", i)
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return m
                    }
                    else -> throw ParseException("Expected ',' or '}'", i)
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++ // [
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return l
            }
            while (true) {
                l += value(depth + 1)
                skipWs()
                if (atEnd()) throw ParseException("Unterminated array", i)
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return l
                    }
                    else -> throw ParseException("Expected ',' or ']'", i)
                }
            }
        }

        private fun str(): String {
            val sb = StringBuilder()
            i++ // opening quote
            while (true) {
                if (atEnd()) throw ParseException("Unterminated string", i)
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (atEnd()) throw ParseException("Bad escape", i)
                        when (val e = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException("Bad unicode escape", i)
                                val hex = s.substring(i, i + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: throw ParseException("Bad hex", i))
                                i += 4
                            }
                            else -> throw ParseException("Unknown escape '\\$e'", i)
                        }
                    }
                    c < ' ' -> throw ParseException("Control character in string", i)
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && s[i].isDigit()) i++
            var isDouble = false
            if (i < s.length && s[i] == '.') {
                isDouble = true
                i++
                while (i < s.length && s[i].isDigit()) i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                isDouble = true
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i].isDigit()) i++
            }
            val t = s.substring(start, i)
            if (t == "-" || t.isEmpty()) throw ParseException("Bad number", start)
            return if (isDouble) {
                t.toDoubleOrNull() ?: throw ParseException("Bad number", start)
            } else {
                t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw ParseException("Bad number", start)
            }
        }
    }
}

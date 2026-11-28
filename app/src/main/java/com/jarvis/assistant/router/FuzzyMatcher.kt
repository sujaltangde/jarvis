package com.jarvis.assistant.router

import kotlin.math.max

/** Fuzzy matching for app labels and contact names ("insta" -> Instagram, "youtub" -> YouTube). */
object FuzzyMatcher {

    fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Similarity in 0..1. */
    fun score(query: String, candidate: String): Double {
        val q = normalize(query)
        val c = normalize(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        val qn = q.replace(" ", "")
        val cn = c.replace(" ", "")
        if (qn == cn) return 0.97
        var best = 0.0
        val cWords = c.split(' ')
        val qWords = q.split(' ')
        // Whole-word containment: "whatsapp" in "whatsapp business", "mom" in "mom mobile".
        if (qWords.all { it in cWords }) best = max(best, 0.9 - 0.02 * (cWords.size - qWords.size))
        // Prefix: "insta" -> "instagram".
        if (cn.startsWith(qn) && qn.length >= 3) best = max(best, 0.75 + 0.2 * qn.length / cn.length)
        if (cWords.any { it.startsWith(qn) } && qn.length >= 3) best = max(best, 0.72 + 0.15 * qn.length / cn.length)
        if (cn.contains(qn) && qn.length >= 4) best = max(best, 0.7)
        // Typo tolerance on the whole string and on the best single word.
        best = max(best, similarity(qn, cn))
        for (w in cWords) best = max(best, similarity(qn, w) * 0.95)
        // Token overlap for multi-word queries.
        if (qWords.size > 1) {
            val overlap = qWords.count { qw -> cWords.any { similarity(qw, it) > 0.8 } }.toDouble() / qWords.size
            best = max(best, overlap * 0.85)
        }
        return best.coerceIn(0.0, 1.0)
    }

    /** Best matching item above [threshold], preferring higher scores then shorter labels. */
    fun <T> best(query: String, items: Collection<T>, threshold: Double = 0.62, label: (T) -> String): Pair<T, Double>? {
        var bestItem: T? = null
        var bestScore = -1.0
        var bestLen = Int.MAX_VALUE
        for (item in items) {
            val l = label(item)
            val s = score(query, l)
            if (s > bestScore + 1e-9 || (s > bestScore - 1e-9 && l.length < bestLen)) {
                bestItem = item
                bestScore = s
                bestLen = l.length
            }
        }
        return if (bestItem != null && bestScore >= threshold) bestItem to bestScore else null
    }

    /** 1 - normalized Levenshtein distance. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        val d = levenshtein(a, b)
        return 1.0 - d.toDouble() / max(a.length, b.length)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }
}

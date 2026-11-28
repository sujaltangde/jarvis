package com.jarvis.assistant.voice

import java.io.InputStream
import java.util.Locale
import kotlin.math.min

/**
 * Tokenizes a wake phrase into the keyword-spotting model's SentencePiece (unigram) pieces,
 * so the wake phrase can be changed on the phone without Python tools.
 * Viterbi segmentation that maximizes the sum of piece log-probabilities, which is what
 * SentencePiece does for unigram models; verified against the model's official keywords.txt.
 */
class KwsTokenizer(private val scores: Map<String, Float>) {

    private val maxLen = scores.keys.maxOfOrNull { it.length } ?: 1

    /** Uppercase, keep only letters/apostrophes, single spaces. */
    fun normalize(phrase: String): String =
        phrase.uppercase(Locale.ROOT)
            .replace(Regex("[^A-Z' ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Pieces for [phrase], e.g. "hey jarvis" -> [▁HE, Y, ▁JA, R, VI, S]; null if impossible. */
    fun encode(phrase: String): List<String>? {
        val words = normalize(phrase)
        if (words.isEmpty()) return null
        val s = WORD_START + words.replace(" ", WORD_START)
        val n = s.length
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        val piece = arrayOfNulls<String>(n + 1)
        best[0] = 0.0
        for (i in 0 until n) {
            if (best[i] == Double.NEGATIVE_INFINITY) continue
            for (len in 1..min(maxLen, n - i)) {
                val p = s.substring(i, i + len)
                val sc = scores[p] ?: continue
                val c = best[i] + sc
                if (c > best[i + len]) {
                    best[i + len] = c
                    from[i + len] = i
                    piece[i + len] = p
                }
            }
        }
        if (best[n] == Double.NEGATIVE_INFINITY) return null
        val out = ArrayList<String>()
        var j = n
        while (j > 0) {
            out += piece[j] ?: return null
            j = from[j]
        }
        out.reverse()
        return out
    }

    /**
     * One keyword line for sherpa-onnx, e.g. "▁HE Y ▁JA R VI S :1.5 #0.25 @hey_jarvis".
     * The @label is what the spotter reports when it fires.
     */
    fun keywordLine(phrase: String, boost: Float, threshold: Float): String? {
        val pieces = encode(phrase) ?: return null
        return pieces.joinToString(" ") + " :" + fmt(boost) + " #" + fmt(threshold) + " @" + label(phrase)
    }

    companion object {
        const val WORD_START = "▁"

        fun label(phrase: String): String =
            phrase.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z']+"), "_").trim('_')

        private fun fmt(f: Float) = String.format(Locale.ROOT, "%.2f", f)

        /** Parses "piece<TAB>score" lines (assets/kws/vocab.tsv). */
        fun load(input: InputStream): KwsTokenizer = input.bufferedReader(Charsets.UTF_8).useLines { lines ->
            val m = HashMap<String, Float>(1024)
            for (raw in lines) {
                val line = raw.trimEnd('\r', '\n')
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                line.substring(tab + 1).toFloatOrNull()?.let { m[line.substring(0, tab)] = it }
            }
            KwsTokenizer(m)
        }
    }
}

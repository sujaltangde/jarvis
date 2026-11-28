package com.jarvis.assistant.router

/** Classifies a spoken/typed confirmation. Anything ambiguous is NOT a yes. */
object YesNo {
    enum class Answer { YES, NO, UNKNOWN }

    private val yes = setOf(
        "yes", "yeah", "yep", "yup", "ya", "yea", "sure", "ok", "okay", "confirm", "confirmed",
        "correct", "right", "affirmative", "please", "haan", "han", "ha", "haa", "ji", "theek",
        "go", "proceed", "call", "send", "open", "do",
    )
    private val no = setOf(
        "no", "nope", "nah", "cancel", "stop", "dont", "don't", "not", "never", "nahi", "nahin",
        "wait", "abort", "wrong",
    )

    fun classify(text: String?): Answer {
        if (text.isNullOrBlank()) return Answer.UNKNOWN
        val tokens = text.lowercase().replace(Regex("[^a-z' ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return Answer.UNKNOWN
        val hasNo = tokens.any { it in no } || text.lowercase().contains("never mind")
        val hasYes = tokens.any { it in yes }
        return when {
            hasNo -> Answer.NO // "no", "yes... no wait" -> safest is no
            hasYes && tokens.size <= 6 -> Answer.YES
            else -> Answer.UNKNOWN
        }
    }
}

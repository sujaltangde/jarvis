package com.jarvis.assistant.tools

/** Builds a short spoken summary (1–2 sentences) of active notifications. Pure + unit tested. */
object NotificationSummary {

    data class Item(val app: String, val title: String, val text: String, val time: Long)

    fun summarize(items: List<Item>): String {
        if (items.isEmpty()) return "You have no new notifications."
        val sorted = items.sortedByDescending { it.time }
        val latest = sorted.first()
        val byApp = sorted.groupBy { it.app }.entries.sortedByDescending { it.value.size }
        val latestPart = describe(latest)
        if (items.size == 1) return "One notification from ${latest.app}: $latestPart."
        val counts = byApp.take(3).map { (app, list) -> "${list.size} from $app" }.toMutableList()
        val others = byApp.drop(3).sumOf { it.value.size }
        if (others > 0) counts += "$others from other apps"
        return "You have ${items.size} notifications: ${joinNatural(counts)}. The latest is from ${latest.app}: $latestPart."
    }

    private fun describe(i: Item): String {
        val title = i.title.trim().take(40)
        val text = shorten(i.text.trim())
        return when {
            title.isNotEmpty() && text.isNotEmpty() -> "$title says $text"
            title.isNotEmpty() -> title
            text.isNotEmpty() -> text
            else -> "no details"
        }
    }

    private fun shorten(s: String): String {
        val oneLine = s.replace(Regex("\\s+"), " ")
        if (oneLine.length <= 70) return oneLine.trimEnd('.', '!', '?')
        val cut = oneLine.lastIndexOf(' ', 70).takeIf { it > 30 } ?: 70
        return oneLine.substring(0, cut).trimEnd(',', '.', ' ') + "…"
    }

    fun joinNatural(parts: List<String>): String = when (parts.size) {
        0 -> ""
        1 -> parts[0]
        else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }
}

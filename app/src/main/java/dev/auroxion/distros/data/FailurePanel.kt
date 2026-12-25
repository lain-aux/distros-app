package dev.auroxion.distros.data

/**
 * The error panel is a snapshot of one launch, and a short one.
 *
 * The full evidence belongs in the journal, which the Logs sheet reads; the panel
 * shows the first paragraph and at most two more, six lines in all. The rule is
 * applied when the text is stored *and* when it is shown, because a summary
 * written by an older build is still on disk and would otherwise come back at full
 * length after an update.
 */
object FailurePanel {

    private const val MAX_LINES = 6
    private const val MAX_PARAGRAPHS = 3

    fun short(reason: String?): String {
        val text = reason.orEmpty()
        if (text.isBlank()) return ""
        val paragraphs = text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
        val kept = StringBuilder()
        var lines = 0
        for ((index, paragraph) in paragraphs.withIndex()) {
            if (lines >= MAX_LINES || index >= MAX_PARAGRAPHS) break
            val take = paragraph.lines().map { it.trim() }.filter { it.isNotEmpty() }
                .take((MAX_LINES - lines).coerceAtLeast(1))
            if (kept.isNotEmpty()) kept.append("\n\n")
            kept.append(take.joinToString("\n"))
            lines += take.size
        }
        return kept.toString().trim()
    }
}

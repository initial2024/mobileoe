package app.mobilemoe.chat.engine

import java.util.Locale
import kotlin.collections.ArrayDeque

/** Inspect generated prose after the stream parser has removed prompt echoes and control tokens. */
internal class RepetitionGuard {
    private data class TimedRow(val task: String, val end: Int)

    private val line = StringBuilder()
    private val prose = StringBuilder()
    private val rows = ArrayDeque<TimedRow>()
    private var offset = 0
    private var fence = ""
    private var lineOverflow = false

    /** The UTF-16 offset to keep, relative to the start of this reply, if a loop is found. */
    fun accept(text: String): Int? {
        for (c in text) {
            offset++
            if (fence.isEmpty()) {
                prose.append(c)
                if (prose.length > 512) prose.delete(0, 128)
            }
            if (c == '\n') {
                inspectLine()?.let { return it }
                line.clear()
                lineOverflow = false
            } else if (line.length < 512) {
                line.append(c)
            } else {
                lineOverflow = true
            }
            // Inspect on a fixed stride independent of how stdout happens to be chunked.
            if (fence.isEmpty() && offset % 8 == 0) {
                repeatedProse()?.let { return it }
            }
        }
        return null
    }

    fun finish(): Int? = inspectLine() ?: repeatedProse()

    private fun inspectLine(): Int? {
        if (lineOverflow) {
            rows.clear()
            return null
        }
        val content = line.toString().trim()
        val marker = content.takeWhile { it == content.firstOrNull() }
        if (marker.length >= 3 && (marker[0] == '`' || marker[0] == '~')) {
            if (fence.isEmpty()) {
                fence = marker
            } else if (marker.first() == fence.first() && marker.length >= fence.length &&
                content.drop(marker.length).isBlank()
            ) {
                fence = ""
            }
            prose.clear()
            rows.clear()
            return null
        }
        if (fence.isNotEmpty() || content.isBlank()) return null
        val plain = content.replace("**", "").replace("__", "")
        val task = timedLine.matchEntire(plain)?.groupValues?.get(1)
            ?.filter { it.isLetterOrDigit() }?.lowercase(Locale.ROOT)
        if (task == null || task.length !in 1..18) {
            rows.clear()
            return null
        }
        rows.addLast(TimedRow(task, offset))
        if (rows.size > 8) rows.removeFirst()
        if (rows.size < 8) return null
        val counts = rows.groupingBy { it.task }.eachCount()
        if (counts.size > 3 || counts.values.any { it < 2 }) return null

        // Keep the beginning of the timetable and a first occurrence of each action.
        val labels = HashSet<String>()
        var lastNewAction = 0
        rows.forEachIndexed { index, row -> if (labels.add(row.task)) lastNewAction = index }
        return rows[maxOf(3, lastNewAction)].end
    }

    private fun repeatedProse(): Int? {
        val end = prose.length
        if (end < 64) return null
        for (period in 3..minOf(96, end / 3)) {
            val copies = maxOf(3, (64 + period - 1) / period)
            var start = end - copies * period
            if (start < 0 || !sameCycle(start, end, period)) continue
            if (!(end - period until end).any { prose[it].isLetter() }) continue

            while (start > 0 && prose[start - 1] == prose[start - 1 + period]) start--
            var retain = start + period
            if (retain < end && prose[retain].isLowSurrogate()) retain--
            return offset - end + retain
        }
        return null
    }

    private fun sameCycle(start: Int, end: Int, period: Int): Boolean {
        for (i in end - 1 downTo start + period) {
            if (prose[i] != prose[i - period]) return false
        }
        return true
    }

    companion object {
        private const val CLOCK = "(?:[01]?\\d|2[0-4])[:：][0-5]\\d"
        private val timedLine = Regex(
            """^(?:(?:[-*•|]|\d{1,3}[.)、])\s*)?$CLOCK\s*[-–—~～至到]\s*$CLOCK\s*[:：|]?\s*([^|]+?)\s*\|?$"""
        )
    }
}

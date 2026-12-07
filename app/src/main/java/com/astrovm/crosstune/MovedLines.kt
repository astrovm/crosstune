package com.astrovm.crosstune

/**
 * Where the lines of words shown went when they changed to [now] from [was], as when another copy's timing leaves out
 * the blank ones (Issue #1578): each line now is the first line after the one before it written the same, or new.
 */
internal class MovedLines(private val was: List<String>, now: List<String>) {
    /** For each line now, the line it was, or null for a line that wasn't there. */
    val from: List<Int?> = run {
        var next = 0
        now.map { line ->
            val at = (next until was.size).firstOrNull { was[it] == line }
            if (at != null) next = at + 1
            at
        }
    }

    /** Where line [index] of the words before is now; null when it's gone. */
    fun of(index: Int): Int? = from.indexOf(index).takeIf { it >= 0 }

    /** [done], worked out line by line for the words before, for the lines now; null unless each line now was there and had it. */
    fun <T> carried(done: List<T>): List<T>? = if (done.size != was.size) null else from.map { at -> done[at ?: return null] }
}

/**
 * Where line [index] of the words, written [text] when it was opened, is in [lines] now: the nearest line before it
 * written the same, as lines before it went, or else after it. Written otherwise now, e.g. in its own script, it's where it was.
 */
internal fun lineNowAt(index: Int, text: String?, lines: List<String>): Int {
    if (text == null || lines.getOrNull(index) == text) return index
    return lines.take(index + 1).lastIndexOf(text).takeIf { it >= 0 } ?: lines.indexOf(text).takeIf { it >= 0 } ?: index
}

package com.astrovm.crosstune

/**
 * Each of [lines] as which line it is: its text, and how many lines written the same come before it. Blank lines
 * going, as when another copy's timing leaves them out (Issue #1578), don't change which line any other one is.
 */
internal fun lineKeys(lines: List<String>): List<Pair<String, Int>> {
    val seen = HashMap<String, Int>()
    return lines.map { line -> line to seen.getOrDefault(line, 0).also { seen[line] = it + 1 } }
}

/**
 * Where line [index] of the words, opened as [key], is in [lines] now: the line that's still that one, or else where
 * it was, as when it's written otherwise now, in its own script.
 */
internal fun lineNowAt(index: Int, key: Pair<String, Int>?, lines: List<String>): Int =
    key?.let { lineKeys(lines).indexOf(it).takeIf { at -> at >= 0 } } ?: index

/** Where the lines of words shown went when they changed to [now] from [was]: each line now is the one that was that line, or new. */
internal class MovedLines(private val was: List<String>, now: List<String>) {
    /** For each line now, the line it was, or null for a line that wasn't there. */
    val from: List<Int?> = lineKeys(was).let { before -> lineKeys(now).map { key -> before.indexOf(key).takeIf { it >= 0 } } }

    /** Where line [index] of the words before is now; null when it's gone. */
    fun of(index: Int): Int? = from.indexOf(index).takeIf { it >= 0 }

    /** [done], worked out line by line for the words before, for the lines now; null unless each line now was there and had it. */
    fun <T> carried(done: List<T>): List<T>? = if (done.size != was.size) null else from.map { at -> done[at ?: return null] }
}

package com.astrovm.crosstune

import kotlin.math.abs

/**
 * Words timed from another copy of the same song. One place may have the words as written, timed
 * badly or not at all, and another the same song well timed, even in other letters, e.g. romaji.
 * Both are read as sounds and lined up letter by letter; each line takes its time from where the
 * other copy's lines start, and a line inside one of them, two lines sung as one there, from how
 * far into it it starts.
 */
internal object BorrowedTimings {
    /** A line of the other copy counts once this much of it lines up with the words. */
    private const val GOOD_LINE = 0.6

    /** And the other copy counts once this many of its lines do. */
    private const val GOOD_LINES = 0.6

    /** Lining up longer words than this would take too long and too much memory. */
    private const val MAX_CELLS = 12_000_000L

    /** Two sheets with more lines than this, one's times the other's, aren't compared, for the same reasons. */
    private const val MAX_SAME_CELLS = 4_000_000L

    /** How far apart, on the middle line, borrowed times and rough ones can be and still agree. */
    const val AGREE_MS = 8_000L

    private val marks = phoneRegex("\\p{Mn}+")
    private val notSound = phoneRegex("[^a-z0-9]")

    /** [text] as the letters it's said with, without accents, spaces or punctuation. */
    fun sound(text: String): String =
        SongNames.unaccented(text, marks).replace(notSound, "")

    /** The lines of [a] and [b] with the same words, in order, paired: as many as can be. None of sheets longer than any song's. */
    fun sameLines(a: List<LyricLine>, b: List<LyricLine>): List<Pair<LyricLine, LyricLine>> {
        if (a.size.toLong() * b.size > MAX_SAME_CELLS) return emptyList()
        val ours = a.map { sound(it.text) }
        val theirs = b.map { sound(it.text) }
        // Words in other letters sound like nothing here, and nothing is the same as nothing.
        fun same(i: Int, j: Int) = ours[i].isNotEmpty() && ours[i] == theirs[j]
        val most = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            most[i][j] = if (same(i, j)) most[i + 1][j + 1] + 1 else maxOf(most[i + 1][j], most[i][j + 1])
        }
        val pairs = mutableListOf<Pair<LyricLine, LyricLine>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                same(i, j) -> pairs += a[i++] to b[j++]
                most[i + 1][j] >= most[i][j + 1] -> i++
                else -> j++
            }
        }
        return pairs
    }

    private const val MIN_PROOF_WORDS = 12
    private const val PROOF_PERCENT = 90

    /** Lend times to whole lines that agree, never taking words from the other sheet. */
    fun matchingLines(lines: List<String>, timed: List<LyricLine>): List<LyricLine>? {
        val original = lines.map(SongNames::writtenWords)
        val alternate = timed.map { SongNames.writtenWords(it.text) }
        val ours = original.flatten()
        val theirs = alternate.flatten()
        if (minOf(ours.size, theirs.size) < MIN_PROOF_WORDS) return null
        // A changed word costs as much as two gaps, so the alignment favors the most words in common.
        val matches = lineUp(theirs.size, ours.size, mismatch = -2) { a, b -> theirs[a] == ours[b] } ?: return null
        if (matches.count { it >= 0 } * 100 < maxOf(ours.size, theirs.size) * PROOF_PERCENT) return null
        val cueAt = alternate.indices.flatMap { cue -> List(alternate[cue].size) { cue } }
        val starts = original.runningFold(0) { at, words -> at + words.size }
        return lines.mapIndexed { line, text -> matchingLine(text, starts[line], starts[line + 1], matches, cueAt, timed) }
            .takeIf { sheet -> sheet.count { it.heard } >= 2 }
    }

    /** Without word timings, only the beginning of a cue can time a line. The rest may span several cues. */
    private fun matchingLine(text: String, from: Int, to: Int, matches: IntArray, cueAt: List<Int>, timed: List<LyricLine>): LyricLine {
        val unknown = LyricLine(LyricLine.UNMATCHED_CUE, text)
        if (from == to) return unknown
        val first = matches[from]
        if (first < 0 || (from until to).any { matches[it] != first + it - from }) return unknown
        val cue = cueAt[first]
        if (cueAt.getOrNull(first - 1) == cue) return unknown
        val start = timed[cue].timeMs
        val last = cueAt[matches[to - 1]]
        val end = timed.getOrNull(last + 1)?.timeMs?.minus(1)?.takeIf { it >= start }
        return LyricLine(start, text, endMs = end)
    }

    /**
     * [lines], said as [sounds], timed as [other], said as [otherSounds], times them; null when the
     * two don't hold the same words.
     */
    fun retime(lines: List<String>, sounds: List<String>, other: List<LyricLine>, otherSounds: List<String>): List<LyricLine>? {
        val a = sounds.joinToString("")
        val b = otherSounds.joinToString("")
        if (a.isEmpty() || b.isEmpty()) return null
        val starts = sounds.runningFold(0) { at, sound -> at + sound.length }
        val otherStarts = otherSounds.runningFold(0) { at, sound -> at + sound.length }
        val matchedAt = lineUp(a, b) ?: return null
        // Matches advance through the words. Keep only the ones that also advance in time.
        val anchors = mutableListOf<Pair<Int, Long>>()
        var good = 0
        other.indices.forEach { line ->
            val from = otherStarts[line]
            val to = otherStarts[line + 1]
            if (to == from) return@forEach
            val matched = (from until to).count { matchedAt[it] >= 0 }
            if (matched < (to - from) * GOOD_LINE) return@forEach
            good++
            val first = (from until to).first { matchedAt[it] >= 0 }
            val time = other[line].timeMs
            if (anchors.isEmpty() || time > anchors.last().second) anchors += matchedAt[first] to time
        }
        if (good < other.count { it.text.isNotBlank() } * GOOD_LINES || anchors.size < 2) return null
        val exact = anchors.toMap()
        return lines.mapIndexed { index, text ->
            val at = starts[index]
            LyricLine(exact[at] ?: timeAt(at, anchors), text)
        }
    }

    /** Whether [borrowed] times are within [withinMs] of [rough] ones on the middle line, as for the same take of the song. */
    fun agrees(rough: List<LyricLine>, borrowed: List<LyricLine>, withinMs: Long = AGREE_MS): Boolean {
        if (rough.size != borrowed.size || rough.isEmpty()) return false
        val apart = rough.indices.map { abs(rough[it].timeMs - borrowed[it].timeMs) }.sorted()
        return apart[apart.size / 2] <= withinMs
    }

    /** The time at a letter [at] with no cue of its own, between the [anchors] around it or as far on from the nearest. */
    private fun timeAt(at: Int, anchors: List<Pair<Int, Long>>): Long {
        val (firstAt, firstTime) = anchors.first()
        val (lastAt, lastTime) = anchors.last()
        val perLetter = (lastTime - firstTime).toDouble() / (lastAt - firstAt)
        val after = anchors.indexOfFirst { it.first > at }
        return when {
            after == 0 -> (firstTime - (firstAt - at) * perLetter).toLong().coerceAtLeast(0L)
            after < 0 -> (lastTime + (at - lastAt) * perLetter).toLong()
            else -> {
                val (fromAt, fromTime) = anchors[after - 1]
                val (toAt, toTime) = anchors[after]
                fromTime + (toTime - fromTime) * (at - fromAt) / (toAt - fromAt)
            }
        }
    }

    /**
     * For each letter of [b], the letter of [a] it lines up with when both are lined up as closely as
     * they go, or -1 where it doesn't; null for words too long to line up.
     */
    fun lineUp(a: String, b: String): IntArray? =
        lineUp(a.length, b.length, mismatch = -1) { i, j -> a[i] == b[j] }

    /** Whether item [i] of one side is item [j] of the other; with plain ints, so a long alignment boxes none. */
    private fun interface Same {
        fun at(i: Int, j: Int): Boolean
    }

    // Not inline: an inline copy is never called itself, so mutation testing can't tell whether a test runs it.
    private fun lineUp(n: Int, m: Int, mismatch: Int, same: Same): IntArray? {
        if (n.toLong() * m > MAX_CELLS) return null
        // How each cell was reached: 0 both letters, 1 a letter of [a] alone, 2 one of [b] alone.
        val from = ByteArray((n + 1) * (m + 1))
        var previous = IntArray(m + 1) { -it }
        var current = IntArray(m + 1)
        // The first row and column are never followed back: the walk stops once either word is used up.
        for (i in 1..n) {
            current[0] = -i
            for (j in 1..m) {
                val both = previous[j - 1] + if (same.at(i - 1, j - 1)) 1 else mismatch
                val skipA = previous[j] - 1
                val skipB = current[j - 1] - 1
                if (both >= skipA && both >= skipB) {
                    current[j] = both
                } else if (skipA >= skipB) {
                    current[j] = skipA
                    from[i * (m + 1) + j] = 1
                } else {
                    current[j] = skipB
                    from[i * (m + 1) + j] = 2
                }
            }
            previous = current.also { current = previous }
        }
        return trace(from, n, m, same)
    }

    private fun trace(from: ByteArray, n: Int, m: Int, same: Same): IntArray {
        val matchedAt = IntArray(m) { -1 }
        var i = n
        var j = m
        while (i > 0 && j > 0) {
            when (from[i * (m + 1) + j].toInt()) {
                0 -> {
                    if (same.at(i - 1, j - 1)) matchedAt[j - 1] = i - 1
                    i--
                    j--
                }
                1 -> i--
                else -> j--
            }
        }
        return matchedAt
    }
}

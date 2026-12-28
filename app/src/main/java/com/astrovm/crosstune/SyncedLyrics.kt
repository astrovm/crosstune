package com.astrovm.crosstune

import java.text.Normalizer

/**
 * One line of a song's words, and when in the song it's sung; with when each of its [words] is,
 * when the words are timed that closely, and when it ends, when that's known. The words, put
 * together, are the line.
 */
internal data class LyricLine(val timeMs: Long, val text: String, val words: List<TimedWord> = emptyList(), val endMs: Long? = null) {
    /** Whether it's known when it's sung. A line not matched to a timing sheet or heard yet stays untimed. */
    val heard: Boolean get() = timeMs < UNMATCHED_CUE

    companion object {
        /** When a line not heard yet is sung: never, so it's never lit, though it's shown in its place. */
        const val NOT_HEARD = Long.MAX_VALUE

        /** A line the timing sheet couldn't place, unlike a line the app hasn't heard yet. */
        const val UNMATCHED_CUE = Long.MAX_VALUE - 1
    }
}

/** A word of a line, or a syllable, as it's timed, and when in the song it's sung. */
internal data class TimedWord(val timeMs: Long, val text: String)

/** Timed words, as LRCLIB and most players write them: "[01:02.34] A line". */
internal object SyncedLyrics {
    /** A blank this long or longer is a pause worth showing. */
    private const val PAUSE_MS = 5_000L

    /** Longer than any song, and short enough that times can be added. */
    private const val MAX_MS = 1_000_000_000_000L

    /**
     * More letters than are sung in any song, a line's as often as it's sung: a short sheet can have a long line sung
     * thousands of times, which would fill the memory.
     */
    private const val MAX_SUNG = 1_000_000L

    /** More lines than any song has. */
    private const val MAX_LINES = 10_000

    /** Faster than the fastest rap, by syllables or words. */
    private const val SOUNDS_PER_SECOND = 12

    /** Too short to tell: "Oh, yeah" can go by in a moment. */
    private const val MIN_SOUNDS = 3
    private const val RUSHED_LINES = 2
    private val syllable = phoneRegex("[\\u3040-\\u30FF\\u4E00-\\u9FFF\\uAC00-\\uD7AF]")
    private val latinWord = phoneRegex("[A-Za-z\\u00C0-\\u024F']+")

    /**
     * A line's time: "[01:02.34]". NetEase ends the stamp of a line it has no time for with "-1", as in
     * "[00:00.00-1]", which is no part of the time. Some copies leave out the dot, "[01:0234]".
     */
    private val stamp = phoneRegex("""\[(\d{1,3}):(\d{1,2})(?:[.:]?(\d{1,3}))?(?:-\d+)?]""")

    /** A word's time in a line, as enhanced LRC writes it: "<01:02.34>". */
    private val wordStamp = phoneRegex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")

    /** A line as NetEase times it word by word: "[start,length]" and then "(start,length,0)" before each word. */
    private val netEaseLine = phoneRegex("""^\[(\d+),(\d+)](.*)""")
    private val netEaseWord = phoneRegex("""\((\d+),\d+,\d+\)""")

    /** "[offset:+500]": how many milliseconds sooner every line comes, or later when it's less than none. */
    private val offsetTag = phoneRegex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)

    /** Whether [line] says when it's sung. */
    fun isTimed(line: String): Boolean = stamp.matchesAt(line, 0)

    /** A web address, as a lyrics site's ad for itself: "{more ILLIT lyrics at lyricsify.com/u/KPopLRCFiles}". */
    private val webAddress = phoneRegex("""(?i)https?://|www\.|\b[a-z0-9-]{1,63}\.[a-z]{2,6}/""")

    /** Whether [line] is a site's ad, which no one sings. */
    fun isSitesAd(line: String): Boolean = webAddress.containsMatchIn(line)

    /** Whether [line] says anything to sing. */
    fun isSungLine(line: String): Boolean =
        !isSitesAd(line) && withoutPerformanceNotes(line).let { it.isNotBlank() && !isMusicMark(it) }

    /**
     * When the last of [lines] that's sung is, or the last word where they're timed too, which can be of a line that another starts
     * over. A note on how it's sung that ends a sheet, "(x2)", is no line of it, nor is a site's ad. Null when nothing is.
     */
    fun lastSungMs(lines: List<LyricLine>): Long? =
        lines.mapNotNull { if (it.heard && isSungLine(it.text)) withoutPerformanceNotes(it) else null }
            .map { line -> maxOf(line.timeMs, line.words.lastOrNull { isSungLine(it.text) }?.timeMs ?: 0) }.maxOrNull()

    /** Whether [words] are a song's: more than ads and notes, and no more than one could have. */
    fun couldBeSung(words: String): Boolean =
        words.length <= MAX_SUNG && words.lineSequence().drop(MAX_LINES).none() && words.lineSequence().any(::isSungLine)

    /** The time in ms [text] says, in any script's digits, or null for one longer than any song has. */
    fun millis(text: String): Long? = plain(text).toLongOrNull()?.takeIf { it in -MAX_MS..MAX_MS }

    /** Whether a line is a contributor's mark where nothing is sung: notes alone, or around "Music" in any lettering, "♪♪𝓜𝓾𝓼𝓲𝓬♪♪". */
    fun isMusicMark(text: String): Boolean {
        val bare = text.filterNot { it in '♩'..'♬' }
        return bare != text && (bare.isBlank() || Normalizer.normalize(bare, Normalizer.Form.NFKC).trim().equals("music", ignoreCase = true))
    }

    /**
     * The timed lines in [lrc], in the order they're sung, moved as its offset tag says. A line sung
     * more than once carries a stamp for each time; tags such as "[ar: Artist]" and lines with no
     * stamp aren't words, and are left out. One that only marks music is blank. A sheet with more
     * words or lines than any song is no song's, and has no lines.
     */
    fun parse(lrc: String): List<LyricLine> {
        val offset = lrc.lineSequence().firstNotNullOfOrNull { offsetTag.matchAt(it, 0) }?.let { millis(it.groupValues[1]) } ?: 0L
        var sung = 0L
        var lines = 0
        return lrc.lineSequence().asIterable().flatMap { raw ->
            // Those it opens with, one after another, and no more than it takes to tell there are too many.
            var end = 0
            val opens = stamp.matchesIn(raw).takeWhile { it.range.first == end.also { _ -> end = it.range.last + 1 } }
            val stamps = opens.take(MAX_LINES + 1).toList()
            val last = stamps.lastOrNull() ?: return@flatMap emptySequence()
            val rest = raw.substring(last.range.last + 1).let { if (isMusicMark(wordStamp.replace(it, ""))) "" else it }
            // Enhanced LRC times each word too; a line sung more than once can't say which time they're for.
            val words = if (stamps.size == 1) timedWords(rest, wordStamp) { it.toMillis() - offset }.takeIf { timedRight(it, last.toMillis() - offset) }.orEmpty()
                else emptyList()
            val text = wordStamp.replace(rest, "").trim()
            sung += stamps.size.toLong() * text.length
            lines += stamps.size
            if (sung > MAX_SUNG || lines > MAX_LINES) return emptyList()
            stamps.asSequence().map { LyricLine((it.toMillis() - offset).coerceAtLeast(0), text, words) }
        }.sortedBy { it.timeMs }
    }

    /**
     * The lines NetEase times word by word, "[12340,2000](12340,500,0)Hello (12840,600,0)world", in
     * the order they're sung. The credits it opens with are written another way, and left out, as is
     * a line with a time no song has.
     */
    fun parseWordByWord(yrc: String): List<LyricLine> =
        yrc.lineSequence().mapNotNull { raw ->
            val match = netEaseLine.matchEntire(raw.trim()) ?: return@mapNotNull null
            val (startText, lengthText, rest) = match.destructured
            val start = millis(startText) ?: return@mapNotNull null
            val length = millis(lengthText) ?: return@mapNotNull null
            val words = timedWords(rest, netEaseWord) { millis(it.groupValues[1]) ?: return@mapNotNull null }
            LyricLine(start, words.joinToString("") { it.text }.trim(), words, (start + length).takeIf { length > 0 })
            // The line before a mark says when it ends itself, so there's no need of a pause.
        }.filter { it.text.isNotEmpty() && !isMusicMark(it.text) }.sortedBy { it.timeMs }.toList()

    /**
     * The words in [text], each after the stamp that times it, found by [stamps] and read by [timeOf]; none
     * unless every word has one. Spaces stay with the word before them, so the words together are the line.
     */
    private inline fun timedWords(text: String, stamps: Regex, timeOf: (MatchResult) -> Long): List<TimedWord> {
        val found = stamps.matchesIn(text).toList()
        if (found.isEmpty() || text.substring(0, found.first().range.first).isNotBlank()) return emptyList()
        val words = mutableListOf<TimedWord>()
        found.forEachIndexed { index, match ->
            val time = timeOf(match).coerceAtLeast(0)
            val next = found.getOrNull(index + 1)
            val piece = text.substring(match.range.last + 1, if (next == null) text.length else next.range.first)
            // Only a space, it goes with the word before; a last stamp with nothing after only says when the line ends.
            if (piece.isNotBlank()) words += TimedWord(time, piece)
            else if (words.isNotEmpty()) words[words.lastIndex] = words.last().let { it.copy(text = it.text + piece) }
        }
        if (words.isEmpty()) return emptyList()
        words[0] = words[0].let { it.copy(text = it.text.trimStart()) }
        words[words.lastIndex] = words.last().let { it.copy(text = it.text.trimEnd()) }
        return words
    }

    /** Whether [words] are in order, and none before [lineMs], when their line starts. Others are timed wrong, which says nothing of the line. */
    private fun timedRight(words: List<TimedWord>, lineMs: Long): Boolean =
        words.all { it.timeMs >= lineMs } && words.zipWithNext().all { (word, next) -> word.timeMs <= next.timeMs }

    /** How many of a line's [words] have been sung by [positionMs]. */
    fun wordsSungBy(words: List<TimedWord>, positionMs: Long): Int = words.count { it.timeMs <= positionMs }

    /**
     * [lines] without the blank ones that only end a line, which most timed words have after each:
     * a blank stays only where nothing is sung for a while, e.g. a solo, and only once.
     */
    fun withPauses(lines: List<LyricLine>): List<LyricLine> =
        lines.filterIndexed { index, line ->
            if (line.text.isNotBlank()) return@filterIndexed true
            val next = lines.getOrNull(index + 1) ?: return@filterIndexed false
            next.text.isNotBlank() && next.timeMs - line.timeMs >= PAUSE_MS
        }

    /**
     * Whether [lines] are timed badly: lines that go by faster than anyone sings them, more than once.
     * One such line can be a slip; more mean they were timed by guesswork, or for another take. A line
     * not matched to a time says nothing of how fast the one before it goes by.
     */
    fun rushed(lines: List<LyricLine>): Boolean =
        lines.zipWithNext().count { (line, next) ->
            val sounds = soundsIn(line.text)
            line.heard && next.heard && sounds >= MIN_SOUNDS && (next.timeMs - line.timeMs) * SOUNDS_PER_SECOND < sounds * 1000L
        } >= RUSHED_LINES

    /**
     * About how many sounds a line has, to sing it: a word for each in Latin letters, and a syllable
     * for each Japanese kana, Chinese character or Korean block.
     */
    private fun soundsIn(text: String): Int = syllable.matchesIn(text).count() + latinWord.matchesIn(text).count()

    /**
     * The line being sung at [positionMs], or -1 before the first. Of words timed [byEar], a line with
     * an end, as one heard with the next not heard, or the last, is only lit till it ends: what's sung
     * after it isn't known. A line timed by a service stays lit till the next, and the last through the outro.
     */
    fun indexAt(lines: List<LyricLine>, positionMs: Long, byEar: Boolean): Int {
        val at = lines.indexOfLast { it.timeMs <= positionMs }
        val end = litTill(lines, at, byEar)
        return if (end != null && positionMs > end) -1 else at
    }

    /**
     * Where in the song the line lit by [indexAt] changes: as each line heard starts, and just past the
     * end of one lit only till it ends. Lines not heard start never, so they're left out.
     */
    fun changes(lines: List<LyricLine>, byEar: Boolean): List<Long> =
        lines.indices.flatMap { index -> listOfNotNull(lines[index].timeMs.takeIf { lines[index].heard }, litTill(lines, index, byEar)?.plus(1)) }

    /**
     * Where line [at] goes dark before an untimed line, or as it finishes when timed by ear.
     * A normal timed sheet stays lit until the next line.
     */
    private fun litTill(lines: List<LyricLine>, at: Int, byEar: Boolean): Long? =
        lines.getOrNull(at)?.endMs?.takeIf { byEar || lines.getOrNull(at + 1)?.timeMs == LyricLine.UNMATCHED_CUE }

    /** Where the next of [times] after [positionMs] is, when the line or word lit changes; null after the last. */
    fun nextAfter(times: List<Long>, positionMs: Long): Long? = times.filter { it > positionMs }.minOrNull()

    /** The fraction is decimals of a second: ".5" is half of one, ".05" a twentieth. */
    private fun MatchResult.toMillis(): Long {
        val (minutes, seconds, fraction) = destructured.toList().map(::plain)
        val millis = fraction.padEnd(3, '0').take(3).toLong()
        return (minutes.toLong() * 60 + seconds.toLong()) * 1000 + millis
    }

    /** [text] with its digits as 0 to 9, as no number is read from those that take two characters each, like "𝟙". */
    private fun plain(text: String): String = text.codePoints().toArray().joinToString("") { code ->
        val digit = Character.digit(code, 10)
        if (digit < 0) String(Character.toChars(code)) else digit.toString()
    }
}

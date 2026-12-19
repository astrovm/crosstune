package com.astrovm.crosstune

import java.text.Normalizer
import kotlin.math.abs

/** A while of the song heard, from [fromMs] to [toMs] in it, and each word heard sung in it, with where in the song it starts. */
internal data class HeardStretch(val fromMs: Long, val toMs: Long, val words: List<Pair<String, Long>>, val aligned: Map<Int, Long> = emptyMap())

/**
 * A piece of a word heard: where it's sung, about, and where its word starts, with [within] letters of the word before it.
 * [letterMs] if its word is a phrase of unspaced writing, with its letters spread over it, and [followed] if another word
 * was heard after it, so that's how fast they were sung. A sound the model tells of, as "[Music]", counts as heard after
 * it: the singing stopped there. [opening] if its word is the first thing heard in its while.
 */
internal class HeardPiece(val text: String, val ms: Long, val wordMs: Long, val within: Int, val opening: Boolean, val letterMs: Long?, val followed: Boolean)

/** Words as they sound, near enough to tell the same word heard and written. */
internal object SpokenWords {
    /** Match unspaced writing by letters, as the model can split the same phrase anywhere. */
    fun pieces(text: String): List<String> = text.split(' ').flatMap { word -> writing.matchesIn(plain(word)).map { it.value }.toList() }

    /**
     * [text]'s pieces heard from [ms], each with where it starts: a word of unspaced writing is matched a letter
     * at a time, and each letter is sung a little after the one before, not all at the word's start: a phrase
     * spread till [untilMs], where the next word is heard, or the while ends, as [phraseLetterMs] has it. A shorter
     * word heard alone is sung a letter each [SungTiming.LETTER_MS], as a rest or a word missed after it says
     * nothing of its pace. [followed] if a word was heard after it; [opening] if it's the first thing heard in its while.
     * [previousLetterMs] is the pace of a phrase heard right before it, if any.
     */
    fun heardFrom(text: String, ms: Long, opening: Boolean, untilMs: Long, followed: Boolean, previousLetterMs: Long? = null): List<HeardPiece> {
        val pieces = pieces(text)
        val spread = phraseLetterMs(pieces, ms, untilMs, if (followed) null else previousLetterMs)
        var before = 0
        return pieces.map { piece -> HeardPiece(piece, ms + before * (spread ?: SungTiming.LETTER_MS), ms, before, opening, spread, followed).also { before += sungLetters(piece) } }
    }

    /**
     * How long each letter of [pieces], heard as one word from [fromMs], takes when they're a phrase sung till
     * [untilMs], within [SungTiming.SPREAD_LETTER_MS]; null when they aren't a phrase. The speech model hears a
     * Japanese or Chinese line, or a whole while, as one word: [PHRASE_LETTERS] or more of their letters. Korean is
     * written with spaces, so a long word of it is still a word. When only the end of the hearing says where this
     * phrase ends, [previousLetterMs] gives the pace of the phrase before it.
     */
    fun phraseLetterMs(pieces: List<String>, fromMs: Long, untilMs: Long, previousLetterMs: Long? = null): Long? {
        if (pieces.count { phraseLetter.matches(it) } < PHRASE_LETTERS) return null
        val letters = pieces.sumOf { sungLetters(it) }
        val duration = untilMs - fromMs
        // With no next word, a while can end in a rest. If even the slowest singing wouldn't fill it and the phrase
        // would fit twice at the pace just heard, keep that pace.
        if (previousLetterMs != null && duration > letters * maxOf(SungTiming.SPREAD_LETTER_MS.last, 2 * previousLetterMs)) return previousLetterMs
        return (duration / letters).coerceIn(SungTiming.SPREAD_LETTER_MS)
    }

    /**
     * How many letters [piece] takes to sing, each about [SungTiming.LETTER_MS]: a letter of unspaced writing is a
     * whole syllable, or a word, and takes as long as [UNSPACED_LETTERS] of ours.
     */
    fun sungLetters(piece: String): Int = if (unspaced.matches(piece)) UNSPACED_LETTERS else piece.length

    /** Picked on the songs heard, as scripts/syncreplay/measurements.md has it: a Japanese letter, as whisper hears it, is near 300 ms. */
    private const val UNSPACED_LETTERS = 4

    /** As many letters of unspaced writing as make a phrase, more than a word of a few syllables. */
    private const val PHRASE_LETTERS = 5

    private val unspaced = phoneRegex("[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}\\p{sc=Hangul}]")
    private val phraseLetter = phoneRegex("[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}]")
    private val writing = phoneRegex("[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}\\p{sc=Hangul}]|[^\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}\\p{sc=Hangul}]+")

    /** A word as it sounds, near enough: lower case, without accents or anything but letters and digits. */
    private fun plain(word: String): String =
        Normalizer.normalize(word.lowercase(), Normalizer.Form.NFKC).flatMap { letter ->
            if (letter < '\u0250') Normalizer.normalize(letter.toString(), Normalizer.Form.NFKD).toList() else listOf(letter)
        }.filter { it.isLetterOrDigit() }.joinToString("")
}

/**
 * Words found with no timing put in time by the singing heard. Each line is looked for all through
 * what was heard, as a chorus is sung more than once; then the most lines that can all be right at
 * once, in order and far enough apart to be sung, say where each starts.
 */
internal object SungTiming {
    /**
     * [lines] put in time by what was [heard] of the song, [lengthMs] long: each line heard starts where
     * it's sung, and ends where the next starts or, with the next not heard, once it's sung through. A
     * line not heard is [LyricLine.NOT_HEARD], so it's never lit. None at all when none is heard.
     */
    fun timed(lines: List<String>, heard: List<HeardStretch>, lengthMs: Long, knownLength: Boolean = true): List<LyricLine> {
        val starts = linesMs(lines, heard, lengthMs, knownLength)
        if (starts.isEmpty()) return emptyList()
        return lines.mapIndexed { index, text ->
            val start = starts[index] ?: return@mapIndexed LyricLine(LyricLine.NOT_HEARD, text)
            LyricLine(start, text, endMs = if (index + 1 in starts) null else start + SpokenWords.pieces(text).sumOf { it.length } * SUNG_LETTER_MS + LINGER_MS)
        }
    }

    /** Where each of [lines] heard sung starts in the song, [lengthMs] long, by index. Lines not heard have none. */
    fun linesMs(lines: List<String>, heard: List<HeardStretch>, lengthMs: Long, knownLength: Boolean = true): Map<Int, Long> {
        val stretches = heard.sortedBy { it.fromMs }
        val written = written(lines)
        if (written.isEmpty()) return emptyMap()
        val total = written.last().letters + SpokenWords.sungLetters(written.last().text)
        val byLine = written.groupBy { it.line }
        val end = written.last().written + written.last().text.length
        // Before the end, an unplaced copy may simply not have been sung yet. A guessed length can't say the song ended.
        val oneCompletePlay = knownLength && heard.isNotEmpty() && heardOnePlay(heard, lengthMs)
        val phrases = stretches.map { sung(it.words, it.fromMs, it.toMs).phrases }
        val candidates = byLine.flatMap { (line, pieces) ->
            // The song's end bounds the last chorus just as the next heard line bounds an earlier one.
            val latest = lengthMs - (end - pieces.first().written) * FAST_LETTER_MS
            val expected = lengthMs * (INTRO + (1 - INTRO - OUTRO) * pieces.first().letters / total)
            val unspaced = pieces.any { SpokenWords.sungLetters(it.text) > it.text.length }
            // Each while alone, as words heard at the end of one and the start of the next weren't sung together.
            val each = phrases.map { stretch ->
                stretch.flatMap { found(it, pieces) }
                    .map { it to it.score - PRIOR * maxOf(0.0, abs(it.ms - expected) / lengthMs - TOLERANCE) }
                    .filter { (match, support) -> support >= MIN_SUPPORT && (!oneCompletePlay || match.ms <= latest) }
            }
            each.withIndex().flatMap { (at, its) ->
                its.map { (match, support) ->
                    val again = each.indices.any { other -> heardAgain(stretches[at], stretches[other]) && each[other].any { (it) -> abs(it.ms - match.ms) <= AGAIN_MS } }
                    Placed(line, match.ms, support, match.words, match.heardMs, pieces.first().written, match.owned, again, unspaced)
                }
            }
        }
        val firstLetters = byLine.mapValues { (_, its) -> its.first().letters }
        val durations = byLine.mapValues { (_, pieces) -> pieces.sumOf { SpokenWords.sungLetters(it.text) } * LETTER_MS }
        val chain = backed(sure(candidates, byLine.keys.max() + 2, durations, lines.map { SpokenWords.pieces(it) }, if (oneCompletePlay) lines else emptyList()), firstLetters)
        val placed = chain + filled(chain, firstLetters, stretches, byLine)
        return refineAligned(placed.filter { placed -> stretches.any { placed.ms in it.fromMs - EDGE_MS..it.toMs } }.associate { it.line to it.ms }, stretches)
    }

    /**
     * Whether [other] heard the same part of the song as [stretch] again: from elsewhere, and over some of the same
     * time. One play's whiles follow each other, and a line sung across where one ends and the next starts can be
     * found in both, from its first words and its last: that's one singing heard once.
     */
    private fun heardAgain(stretch: HeardStretch, other: HeardStretch) =
        other.fromMs != stretch.fromMs && other.fromMs < stretch.toMs && stretch.fromMs < other.toMs

    /** The nonempty hearing covers the first play from near its start through its end, without a restart or a long gap. */
    private fun heardOnePlay(heard: List<HeardStretch>, lengthMs: Long): Boolean {
        val first = heard.first()
        if (first.fromMs > COMPLETE_MARGIN_MS || heard.last().toMs < lengthMs - COMPLETE_MARGIN_MS) return false
        return heard.zipWithNext().all { (a, b) -> b.fromMs >= a.fromMs && b.fromMs - a.toMs <= COMPLETE_GAP_MS }
    }

    /** A raw ASR word has one time even when it covers many written syllables. */
    private fun singleWord(placed: Placed) = placed.heardMs.start.ms == placed.heardMs.endInclusive.ms

    /** A piece's place in the singing: its word's time, then its position in that word. No guessed time between letters. */
    internal data class HeardAt(val ms: Long, private val within: Int) : Comparable<HeardAt> {
        override fun compareTo(other: HeardAt): Int {
            val time = ms.compareTo(other.ms)
            return if (time != 0) time else within.compareTo(other.within)
        }
    }

    /**
     * A line put at [ms], by [words] heard alike, over [heardMs]. An empty span for a line filled between two.
     * [heardAgain] when another while, heard from elsewhere in the song, found it at about the same place too.
     * [unspaced] when any piece of the line is in unspaced writing.
     */
    internal class Placed(
        val line: Int,
        val ms: Long,
        val support: Double,
        val words: Int,
        val heardMs: ClosedRange<HeardAt>,
        writtenBefore: Int,
        val owned: Set<HeardAt> = emptySet(),
        val heardAgain: Boolean = false,
        val unspaced: Boolean = false,
    ) {
        // b.ms - a.ms >= (b.writtenBefore - a.writtenBefore) * FAST_LETTER_MS, rearranged once.
        val orderMs = ms - writtenBefore * FAST_LETTER_MS
    }

    /** Where a line is found in a while: where it starts, how sure, by how many words heard, and when the first and last of them start. */
    internal data class Found(val ms: Long, val score: Double, val words: Int, val heardMs: ClosedRange<HeardAt>, val owned: Set<HeardAt>)

    /**
     * The lines of the best chain of [candidates] that it can't do about as well without: with one gone,
     * another line found at its time often takes its place, as a chorus sung again has the same words.
     * Of two such chains, nothing heard says which is right, so the line isn't put at all, unless two whiles
     * heard from different places found it at the same time: a chance match seldom is. Unless two found another
     * place for it, or another line at its place, as a line sung twice with about the same words. [lineWords] are
     * each line's words, to tell such a line from a copy of this one.
     */
    internal fun sure(candidates: List<Placed>, lines: Int, durations: Map<Int, Long>, lineWords: List<List<String>>, text: List<String> = emptyList()): List<Placed> {
        val sorted = candidates.sortedBy { it.ms }
        val (ending, from) = ending(sorted)
        val best = chained(sorted, ending, from)
        val weight = best.sumOf { it.support }
        val present = best.map { it.line }.toSet()
        val (starting, after) = starting(sorted, lines)
        return best.filterIndexed { index, placed ->
            val previous = best.getOrNull(index - 1)
            val elsewhere = sorted.indices.filter { sorted[it].line == placed.line && elsewhere(placed, sorted[it], durations.getValue(placed.line)) }
                .maxOfOrNull { ending[it] + starting[it] - sorted[it].support } ?: 0.0
            val before = sorted.indices.filter { sorted[it].line < placed.line }
            val skipped = maxOf(
                before.maxOfOrNull { ending[it] + after[it][placed.line + 1] } ?: 0.0,
                sorted.indices.filter { sorted[it].line > placed.line }.maxOfOrNull { starting[it] } ?: 0.0,
            )
            // A whole repeated chorus can move together, so skipping one line cannot find its alternative.
            // A copy already in the best chain has its own hearing and is not an alternative to this one.
            val otherChorus = if (text.isEmpty() || placed.support < CHORUS_SUPPORT) 0.0 else sorted.indices
                .filter { k -> unplacedCopy(placed, sorted[k], text, present) }
                .maxOfOrNull { ending[it] + starting[it] - sorted[it].support } ?: 0.0
            // Two whiles finding it at once outweigh what only one found: only what two found is as likely.
            val alternative = if (placed.heardAgain) foundAgainInstead(placed, previous, sorted, ending, starting, durations, lineWords) else maxOf(elsewhere, skipped)
            alternative < weight - placed.support * SURE_SHARE && otherChorus < weight * CHORUS_CHAIN_SHARE
        }
    }

    /**
     * The best chain through something else two whiles found: [placed]'s line elsewhere, or another line at its place,
     * as near as two whiles agree, as a line sung with about the same words as another can be. That line has to be heard
     * by as many words: a short line whose words are some of this one's is found inside it. Or it's an earlier skipped
     * line when not enough time has passed since [previous] to sing the lines before [placed] at an everyday pace (or
     * when no earlier line is placed): both plays hear the same sound and can mishear words as the later line's
     * (Issue #1396). Once enough time has passed for the skipped lines, the fuller later match is kept. A copy with the
     * same words is this line sung again, not another line: where it goes is for where it's likely sung and the lines'
     * order to say.
     */
    private fun foundAgainInstead(
        placed: Placed,
        previous: Placed?,
        sorted: List<Placed>,
        ending: DoubleArray,
        starting: DoubleArray,
        durations: Map<Int, Long>,
        lineWords: List<List<String>>,
    ): Double {
        val tooSoon = previous == null || placed.ms - previous.ms < skippedDurationMs(previous.line, placed.line, durations)
        return sorted.indices.filter {
            val other = sorted[it]
            other.heardAgain && when {
                other.line < placed.line -> sameTimeAlternative(placed, previous, other, tooSoon, lineWords)
                other.line == placed.line -> elsewhere(placed, other, durations.getValue(placed.line))
                else -> sameTimeAlternative(placed, previous, other, tooSoon = false, lineWords)
            }
        }.maxOfOrNull { ending[it] + starting[it] - sorted[it].support } ?: 0.0
    }

    /** Everyday singing time for the lines from [fromLine] up to [toLine]. */
    private fun skippedDurationMs(fromLine: Int, toLine: Int, durations: Map<Int, Long>): Long =
        (fromLine until toLine).sumOf { durations[it] ?: 0L } * SUNG_LETTER_MS / LETTER_MS

    private fun sameTimeAlternative(placed: Placed, previous: Placed?, other: Placed, tooSoon: Boolean, lineWords: List<List<String>>): Boolean {
        if (abs(other.ms - placed.ms) > AGAIN_MS || lineWords[other.line] == lineWords[placed.line]) return false
        if (other.words >= placed.words) return true
        return tooSoon && (previous == null || other.line > previous.line)
    }

    private fun unplacedCopy(placed: Placed, other: Placed, text: List<String>, present: Set<Int>): Boolean =
        other.line !in present && abs(other.ms - placed.ms) < CHORUS_PLACE_MS && text[other.line].equals(text[placed.line], ignoreCase = true)

    /** One phrase heard as one word has no internal timing to make two separate singings one observation. */
    private fun elsewhere(a: Placed, b: Placed, durationMs: Long): Boolean {
        val singleWords = singleWord(a) && singleWord(b)
        val samePlaceMs = if (singleWords) minOf(SAME_PLACE_MS, durationMs) else SAME_PLACE_MS
        return abs(a.ms - b.ms) > samePlaceMs
    }

    /** Best weight and predecessor at each candidate, from the earlier lines that can precede it. */
    private fun ending(sorted: List<Placed>): Pair<DoubleArray, IntArray> {
        val ending = DoubleArray(sorted.size) { sorted[it].support }
        val from = IntArray(sorted.size)
        val scores = ChainScores(sorted, ending, reverse = false)
        for (group in sorted.indices.groupBy { sorted[it].line }.toSortedMap().values) {
            for (k in group) {
                val before = scores.best(k)
                if (before >= 0) {
                    ending[k] += ending[before]
                    from[k] = before + 1
                }
            }
            group.forEach(scores::add)
        }
        return ending to from
    }

    /** Best weight from each candidate, and from each later line that can follow it. */
    private fun starting(sorted: List<Placed>, lines: Int): Pair<DoubleArray, Array<DoubleArray>> {
        val starting = DoubleArray(sorted.size) { sorted[it].support }
        val after = Array(sorted.size) { DoubleArray(lines) }
        val scores = ChainScores(sorted, starting, reverse = true)
        val groups = sorted.indices.groupBy { sorted[it].line }
        for (line in lines - 2 downTo 0) {
            val group = groups[line].orEmpty()
            for (k in group) starting[k] += scores.weight(k)
            group.forEach(scores::add)
            for (k in sorted.indices) {
                if (sorted[k].line >= line) continue
                after[k][line] = if (group.isEmpty()) after[k][line + 1] else scores.weight(k)
            }
        }
        return starting to after
    }

    /**
     * Best chain weights by two bounds: the start corrected for the letters before
     * it, and the first or last heard piece. A prior line must have orderMs no greater than this
     * one and end no later than its first heard piece. Lines enter together, so none follows itself.
     * The prefix tree stores each one-based index at index - 1. Zero ends a query and has no row to update.
     */
    internal class ChainScores(candidates: List<Placed>, private val weights: DoubleArray, reverse: Boolean) {
        private val times = candidates.map { it.orderMs }.distinct().sorted().toLongArray()
        private val places = candidates.flatMap { listOf(it.heardMs.start, it.heardMs.endInclusive) }.distinct().sorted()
        private val xs = IntArray(candidates.size) { k ->
            val at = times.binarySearch(candidates[k].orderMs)
            if (reverse) times.size - at else at + 1
        }
        private val inserted = IntArray(candidates.size) { k ->
            val at = places.binarySearch(if (reverse) candidates[k].heardMs.start else candidates[k].heardMs.endInclusive)
            if (reverse) places.lastIndex - at else at
        }
        private val asked = IntArray(candidates.size) { k ->
            val at = places.binarySearch(if (reverse) candidates[k].heardMs.endInclusive else candidates[k].heardMs.start)
            if (reverse) places.lastIndex - at else at
        }
        private val rows = Array(times.size) { mutableListOf<Int>() }.let { pending ->
            for (k in candidates.indices) {
                var x = xs[k]
                while (x <= pending.size) {
                    pending[x - 1] += inserted[k]
                    x += x and -x
                }
            }
            pending.map { it.distinct().sorted().toIntArray() }
        }
        private val best = rows.map { IntArray(it.size) { -1 } }
        // These bounds do not change as weights enter. Look up each path once, including its y bound.
        private val updates = Array(candidates.size) { k ->
            buildList {
                var x = xs[k]
                while (x <= rows.size) {
                    val at = rows[x - 1].binarySearch(inserted[k])
                    check(at >= 0) { "A chain point is missing from its row" }
                    add(x - 1)
                    add(at + 1)
                    x += x and -x
                }
            }.toIntArray()
        }
        private val queries = Array(candidates.size) { k ->
            buildList {
                var x = xs[k]
                while (x > 0) {
                    val at = rows[x - 1].binarySearch(asked[k])
                    add(x - 1)
                    add(if (at >= 0) at + 1 else -at - 1)
                    x -= x and -x
                }
            }.toIntArray()
        }

        fun add(k: Int) {
            val path = updates[k]
            for (at in path.indices step 2) {
                val row = best[path[at]]
                var y = path[at + 1]
                while (y <= row.size) {
                    if (better(k, row[y - 1])) row[y - 1] = k
                    y += y and -y
                }
            }
        }

        fun best(k: Int): Int {
            var found = -1
            val path = queries[k]
            for (at in path.indices step 2) {
                val row = best[path[at]]
                var y = path[at + 1]
                while (y > 0) {
                    if (better(row[y - 1], found)) found = row[y - 1]
                    y -= y and -y
                }
            }
            return found
        }

        fun weight(k: Int): Double {
            val found = best(k)
            return if (found >= 0) weights[found] else 0.0
        }

        // The pairwise pass keeps the first candidate on equal weights. Keep that tie rule here too.
        private fun better(a: Int, b: Int): Boolean =
            a >= 0 && (b < 0 || weights[a] > weights[b] || weights[a] == weights[b] && a < b)
    }

    /**
     * Lines found by few words, kept only beside a line placed where they'd follow: two words alike
     * by chance are common enough, two lines in a row by chance aren't. Closer to one than its syllables take
     * at a quick pace, it may be that line's own words: the end of a Japanese line can start the next.
     * In spaced writing, a lone match also needs [SURE_SUPPORT], and a one-play pair needs [PAIR_SUPPORT]
     * together so weak partial hits cannot back each other far from where they are sung.
     */
    private fun backed(chain: List<Placed>, firstLetters: Map<Int, Int>): List<Placed> = chain.filterIndexed { k, placed ->
        val beside = listOfNotNull(chain.getOrNull(k - 1), chain.getOrNull(k + 1)).map { other -> if (other.line < placed.line) other to placed else placed to other }
        val letters = { a: Placed, b: Placed -> firstLetters.getValue(b.line) - firstLetters.getValue(a.line) }
        val strong = placed.words >= SURE_WORDS && (placed.unspaced || placed.support >= SURE_SUPPORT)
        strong || beside.none { (a, b) -> b.ms - a.ms < letters(a, b) * FAST_LETTER_MS } && beside.any { (a, b) ->
            b.line - a.line <= NEIGHBOR_LINES && b.ms - a.ms <= letters(a, b) * SLOW_LETTER_MS + NEIGHBOR_MS && pairBacked(a, b)
        }
    }

    private fun pairBacked(a: Placed, b: Placed): Boolean {
        val unspacedPair = a.unspaced && b.unspaced
        val heardAgain = a.heardAgain || b.heardAgain
        return unspacedPair || heardAgain || a.support + b.support >= PAIR_SUPPORT
    }

    /**
     * Lines between two placed close together, all heard, where their letters put them between: each
     * only with a voice heard while it'd be sung, as a line is never put where nothing was heard.
     */
    private fun filled(chain: List<Placed>, firstLetters: Map<Int, Int>, stretches: List<HeardStretch>, written: Map<Int, List<Written>>): List<Placed> =
        chain.zipWithNext().flatMap { (a, b) ->
            val between = (a.line + 1 until b.line).filter { it in firstLetters }
            // Lines next to each other, or with only lines with no words between, have nothing to put.
            if (between.isEmpty()) return@flatMap emptyList()
            val heard = stretches.filter { a.ms >= it.fromMs && b.ms <= it.toMs }
            val from = firstLetters.getValue(a.line)
            val to = firstLetters.getValue(b.line)
            val put = between.map { line -> Placed(line, a.ms + (b.ms - a.ms) * (firstLetters.getValue(line) - from) / (to - from), 0.0, 0, HeardAt(1, 0)..HeardAt(0, 0), written.getValue(line).first().written) }
            // Heard in no one while from one to the other, no voice says anything is sung between.
            val wordsHeard = heard.flatMap { sung(it.words, it.fromMs, it.toMs).words }
            val fills = if (b.ms - a.ms > FILL_MS) farFills(put, a, b, written, wordsHeard)
                else nearFills(put, a, b, written, wordsHeard)
            // Use the chain's minimum pace too. Conflicting words do not say which fill is right; keep neither.
            val latestBefore = fills.runningFold(a.orderMs) { latest, placed -> maxOf(latest, placed.orderMs) }
            val earliestAfter = fills.asReversed().runningFold(b.orderMs) { earliest, placed -> minOf(earliest, placed.orderMs) }.asReversed()
            fills.filterIndexed { k, placed -> placed.orderMs >= latestBefore[k] && placed.orderMs <= earliestAfter[k + 1] }
        }

    /** Keep voice slots fixed, but carry each actual start's minimum pace into the next guess. */
    private fun nearFills(put: List<Placed>, a: Placed, b: Placed, written: Map<Int, List<Written>>, heard: List<HeardPiece>): List<Placed> {
        val voice = heard.filter { HeardAt(it.wordMs, it.within) !in a.owned && HeardAt(it.wordMs, it.within) !in b.owned }
        var previousOrder = a.orderMs
        return put.mapIndexedNotNull { k, guess ->
            val slotEnd = put.getOrNull(k + 1)?.ms ?: b.ms
            if (voice.none { it.ms in guess.ms until slotEnd }) return@mapIndexedNotNull null
            val pieces = written.getValue(guess.line)
            // Sung and written letters weigh scripts differently. Actual starts can also be later than guesses.
            val nearGuess = guess.ms + (guess.orderMs.coerceIn(previousOrder, b.orderMs) - guess.orderMs)
            val after = maxOf(nearGuess, a.heardMs.endInclusive.ms)
            // A one-word match stays in its original voice slot, so it cannot borrow a later line's word.
            // Each word looked at is heard at the guess or after it, so the nearest is the first.
            val word = if (pieces.size == 1) voice.filter { it.ms in after until slotEnd && likeness(it.text, pieces.single().text) >= ALIKE }
                .map { it.ms }.minOrNull() else null
            val placed = Placed(guess.line, word ?: after, guess.support, guess.words, guess.heardMs, pieces.first().written)
            // Leave room for every written letter before the next anchor. No later guess can move that anchor.
            if (placed.orderMs > b.orderMs) null else {
                previousOrder = placed.orderMs
                placed
            }
        }
    }

    /** Across a long gap, only a unique word between both anchors can identify a missing line. */
    private fun farFills(put: List<Placed>, a: Placed, b: Placed, written: Map<Int, List<Written>>, heard: List<HeardPiece>): List<Placed> {
        val wordLines = (listOf(a.line) + put.map { it.line } + b.line).flatMap { written.getValue(it) }.groupBy { it.text }
            .mapValues { (_, pieces) -> pieces.map { it.line }.distinct().size }
        val inside = heard.filter { HeardAt(it.wordMs, it.within) > a.heardMs.endInclusive && HeardAt(it.wordMs, it.within) < b.heardMs.start }
        val span = maxOf(a.ms, a.heardMs.endInclusive.ms) until b.ms
        return put.mapNotNull { guess ->
            val pieces = written.getValue(guess.line)
            distinctWordStarts(pieces, inside, span, wordLines).singleOrNull()?.takeIf { it in span }?.let { ms ->
                Placed(guess.line, ms, guess.support, guess.words, guess.heardMs, pieces.first().written)
            }
        }
    }

    /** One of the line's longest words, unique among these lines and their anchors, heard exactly once. */
    internal fun distinctWordStarts(pieces: List<Written>, heard: List<HeardPiece>, span: LongRange, wordLines: Map<String, Int>): List<Long> {
        val longest = pieces.map { it.text.length }.max()
        return heard.filter { it.ms in span }.flatMap { word ->
            pieces.filter { it.text == word.text && it.text.length > 1 && it.text.length == longest && wordLines.getValue(it.text) == 1 && matchScore(word.text, it) >= MIN_SUPPORT }
                .map { word.ms - it.before * LETTER_MS }
        }.distinct()
    }

    /**
     * Each place in [heard] a line's [pieces] are sung, as far as they can be told: where the line
     * starts there, and how sure. Local matches, so one line can be found where each chorus is.
     */
    internal fun found(heard: List<HeardPiece>, pieces: List<Written>): List<Found> {
        val n = heard.size
        val m = pieces.size
        val best = Array(n + 1) { DoubleArray(m + 1) }
        val score = Array(n) { i -> DoubleArray(m) { j -> matchScore(heard[i].text, pieces[j]) } }
        val ends = mutableListOf<Pair<Int, Int>>()
        for (i in 1..n) for (j in 1..m) {
            best[i][j] = maxOf(0.0, best[i - 1][j - 1] + score[i - 1][j - 1], best[i - 1][j] - SKIP_HEARD, best[i][j - 1] - SKIP_WRITTEN)
            if (best[i][j] >= MIN_SUPPORT) ends += i to j
        }
        // The stable sort keeps equal scores in row-major order.
        ends.sortByDescending { (i, j) -> best[i][j] }
        val taken = mutableSetOf<List<Pair<Int, Int>>>()
        val out = mutableListOf<Found>()
        for ((endI, endJ) in ends) {
            val pairs = traced(best, score, endI, endJ)
            // At exactly ALIKE, matchScore gives MATCH_BASE. Only mismatches score less.
            val alike = pairs.filter { (h, w) -> score[h][w] >= MATCH_BASE }
            // Followed back from the end, the pairs come last word first.
            for (from in 0..alike.size - MIN_WORDS) {
                val selected = alike.dropLast(from)
                if (!taken.add(selected)) continue
                val clues = clues(selected, pieces, heard) ?: continue
                val match = matched(heard, pieces, score, selected, clues)
                if (match.score >= MIN_SUPPORT) {
                    out += match
                    withOpening(heard, pieces, score, selected.last(), match)?.let(out::add)
                }
            }
        }
        return out
    }

    /**
     * The start of a long line can survive in a separate phrase even when the middle was misheard.
     * Look for the line's own opening at the start of the preceding phrase. Keep the later match alone
     * too, so a neighboring line can still claim the earlier phrase.
     */
    private fun withOpening(heard: List<HeardPiece>, pieces: List<Written>, score: Array<DoubleArray>, first: Pair<Int, Int>, match: Found): Found? {
        val (h, w) = first
        if (heard[h].letterMs == null || heard[h].within != 0) return null
        if (w < MIN_WORDS || !pieces.first().unique) return null
        val start = (h - 1 downTo 0).firstOrNull { heard[it].within == 0 } ?: return null
        if (heard[start].opening || heard[start].letterMs == null) return null
        val prefix = (0 until MIN_WORDS).map { start + it to it }
        if (prefix.any { (i, j) -> heard[i].text != pieces[j].text }) return null
        val opening = matched(heard, pieces, score, prefix.reversed(), prefix)
        return Found(opening.ms, opening.score + match.score, opening.words + match.words,
            opening.heardMs.start..match.heardMs.endInclusive, opening.owned + match.owned)
    }

    /** The local match, last pair first. Keep its shorter matches too, so a neighbor can own its own words. */
    private fun traced(best: Array<DoubleArray>, score: Array<DoubleArray>, endI: Int, endJ: Int): List<Pair<Int, Int>> {
        var i = endI
        var j = endJ
        val pairs = mutableListOf<Pair<Int, Int>>()
        // The first row and column stay 0, so the trace stops before it leaves the table.
        while (best[i][j] > 0) {
            when {
                abs(best[i][j] - best[i - 1][j - 1] - score[i - 1][j - 1]) < 1e-9 -> { pairs += (i - 1 to j - 1); i--; j-- }
                abs(best[i][j] - best[i - 1][j] + SKIP_HEARD) < 1e-9 -> i--
                else -> j--
            }
        }
        return pairs
    }

    /** A repeated syllable counts once in a fragment. Short words support it once two longer ones identify it. */
    private fun clues(pairs: List<Pair<Int, Int>>, pieces: List<Written>, heard: List<HeardPiece>) =
        if (pairs.size == pieces.size) pairs else pairs.distinctBy { (h, _) -> heard[h].wordMs to heard[h].text }
            .takeIf { distinct -> distinct.count { (_, w) -> SpokenWords.sungLetters(pieces[w].text) > 1 } >= MIN_WORDS }

    /** The support and span of just these pairs, without charging the words a neighboring line consumes. */
    private fun matched(
        heard: List<HeardPiece>, pieces: List<Written>, score: Array<DoubleArray>, pairs: List<Pair<Int, Int>>, clues: List<Pair<Int, Int>>
    ): Found {
        val skipped = pairs.reversed().zipWithNext().sumOf { (a, b) ->
            (b.first - a.first - 1) * SKIP_HEARD + (b.second - a.second - 1) * SKIP_WRITTEN
        }
        // All matched letters own their place, but a repeated clue cannot make a weak fragment stand alone.
        val support = clues.sumOf { (h, w) -> score[h][w] } - skipped
        val owned = pairs.map { (h, _) -> HeardAt(heard[h].wordMs, heard[h].within) }.toSet()
        val span = owned.min()..owned.max()
        return Found(startOf(pairs.map { (h, w) -> heard[h] to pieces[w] }), support, clues.size, span, owned)
    }

    /**
     * Where a line starts, by the words heard in it, [alike] to its pieces: each word heard starts where in
     * the line its first letter is. The first says where the line starts, and with others after it, how fast
     * the letters before it go by; a line is sung as fast as a rap or held a while. With one, they go by a
     * letter each [LETTER_MS].
     */
    private fun startOf(alike: List<Pair<HeardPiece, Written>>): Long {
        // Each word heard once, by the first of its pieces found: how many letters into the line it starts, and when.
        // The speech model puts the first word of a while at the while's start, however late it's sung, so a line's
        // first word heard first says nothing of where the line starts, unless it's all that's heard of it.
        val timed = alike.filter { (heard, written) ->
            !heard.opening || written.before - heard.within > 0 || alike.any { (other, next) ->
                !other.opening && other.wordMs > heard.wordMs &&
                    other.wordMs - heard.wordMs <= (next.before - written.before) * LETTER_MS
            }
        }.ifEmpty { alike }
        val words = timed.groupBy { (heard, _) -> heard.wordMs }
            .map { (_, its) -> its.minBy { (_, written) -> written.before } }
            .sortedBy { (heard, written) -> written.before - heard.within }
        val (firstAt, firstMs) = words.first().let { (heard, written) -> written.before - heard.within to heard.wordMs }
        val (lastAt, lastMs) = words.last().let { (heard, written) -> written.before - heard.within to heard.wordMs }
        // A phrase heard up to the next word says how fast this singer goes, even through the letters before it.
        val sung = words.first().first.takeIf { it.followed }?.letterMs?.coerceAtLeast(LETTER_MS) ?: LETTER_MS
        val pace = if (lastAt > firstAt) ((lastMs - firstMs).toDouble() / (lastAt - firstAt)).coerceIn(MIN_PACE_MS, sung.toDouble()) else sung.toDouble()
        return words.map { (heard, written) ->
            val at = written.before - heard.within
            // Letters heard before the line starts went by at their own word's pace, as a line can start inside a
            // phrase heard as one word; the line's letters before the word heard go by at the line's.
            heard.wordMs - (minOf(at, 0) * (heard.letterMs?.toDouble() ?: pace) + maxOf(at, 0) * pace).toLong()
        }.min()
    }

    /**
     * The most [candidates] that can all be right at once: one place for each line at most, in order,
     * and each far enough after the last for the lines between to be sung, however fast.
     */
    private fun chained(sorted: List<Placed>, best: DoubleArray, from: IntArray): List<Placed> {
        if (sorted.isEmpty()) return emptyList()
        var k = best.indices.maxBy { best[it] } + 1
        val chain = mutableListOf<Placed>()
        while (k > 0) {
            chain += sorted[k - 1]
            k = from[k - 1]
        }
        return chain.reversed()
    }

    /** The pieces of [lines]' words, each with its line, the letters sung before it in its line and in all, and the letters written before it in all. */
    private fun written(lines: List<String>): List<Written> {
        var all = 0
        var allWritten = 0
        val pieces = lines.withIndex().flatMap { (line, text) ->
            var before = 0
            SpokenWords.pieces(text).map { piece ->
                Written(piece, line, before, all, allWritten).also {
                    before += SpokenWords.sungLetters(piece)
                    all += SpokenWords.sungLetters(piece)
                    allWritten += piece.length
                }
            }
        }
        // A word in many lines says little of which it is, though a line sung again says nothing against its words; one letter, as "a" or "の", even less.
        for (same in pieces.groupBy { it.text }.values) {
            val count = same.map { lines[it.line] }.distinct().size
            same.forEach {
                it.unique = same.size == 1
                it.weight = (if (it.text.length < 2) SHORT else 1.0) / kotlin.math.sqrt(count.toDouble())
            }
        }
        return pieces
    }

    /** The model can mark the accompaniment between two sung words, even bracketing each word with notes. */
    private fun sung(words: List<Pair<String, Long>>, fromMs: Long, toMs: Long): HeardSections {
        val cues = SoundCues()
        var rest: Long? = null
        var previousLetterMs: Long? = null
        val sections = HeardSections()
        var section = mutableListOf<HeardPiece>()
        var afterShortCue = false
        words.forEachIndexed { index, (word, ms) ->
            val text = cues.singingIn(word)
            val opening = index == 0 && ms - HEARD_LATE_MS <= fromMs + EDGE_MS
            if (text != word) {
                // The model pins the first sound to the start of the recording. Words
                // attached to it can come much later and have no time of their own.
                if (opening) return@forEachIndexed
                rest = rest ?: ms
                previousLetterMs = null
            }
            if (text.isEmpty()) return@forEachIndexed
            // A sound told of first, as "[Music]", takes the while's start, so the first word after it is heard where it's sung.
            val heard = SpokenWords.heardFrom(
                text, ms - HEARD_LATE_MS, opening = opening,
                untilMs = (words.getOrNull(index + 1)?.second ?: toMs) - HEARD_LATE_MS, followed = index + 1 < words.size,
                previousLetterMs = previousLetterMs
            )
            previousLetterMs = heard.firstOrNull()?.letterMs
            if (heard.isEmpty()) return@forEachIndexed
            val since = rest
            if (since != null && section.isNotEmpty()) {
                sections.add(section, afterShortCue)
                section = mutableListOf()
                afterShortCue = ms - since < MUSIC_BREAK_MS
            }
            rest = null
            section.addAll(heard)
        }
        if (section.isNotEmpty()) sections.add(section, afterShortCue)
        return sections
    }

    private class HeardSections {
        // Fills count each word once, even when matching can try it on either side of a cue.
        val words = mutableListOf<HeardPiece>()
        val phrases = mutableListOf<List<HeardPiece>>()

        fun add(section: List<HeardPiece>, afterShortCue: Boolean) {
            words.addAll(section)
            if (afterShortCue && joined(section)) return
            phrases += section
        }

        // Only words with their own times can continue across a short cue. Keep a whole
        // phrase available on its own side when it also contains spread syllables.
        private fun joined(section: List<HeardPiece>): Boolean {
            val previous = phrases.last()
            val before = previous.takeLastWhile { it.letterMs == null }
            val after = section.takeWhile { it.letterMs == null }
            if (before.isEmpty() || after.isEmpty()) return false
            if (before.size == previous.size) phrases.removeAt(phrases.lastIndex)
            phrases += before + after
            return after.size == section.size
        }
    }

    /** How alike a word heard and one written sound: 1 the same, 0 nothing alike, by the letters one needs changed to make the other. */
    private fun likeness(heard: String, written: String): Double {
        if (heard == written) return 1.0
        if (heard.length < 2 || written.length < 2) return 0.0
        val row = IntArray(written.length + 1) { it }
        for (i in 1..heard.length) {
            var diagonal = row[0]
            row[0] = i
            for (j in 1..written.length) {
                val above = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, diagonal + if (heard[i - 1] == written[j - 1]) 0 else 1)
                diagonal = above
            }
        }
        return 1.0 - row[written.length].toDouble() / maxOf(heard.length, written.length)
    }

    private fun matchScore(heard: String, written: Written): Double {
        val like = likeness(heard, written.text)
        return if (like < ALIKE) -MISMATCH else MATCH * written.weight * (like - ALIKE) / (1 - ALIKE) + MATCH_BASE
    }

    internal class Written(val text: String, val line: Int, val before: Int, val letters: Int, val written: Int) {
        var weight = 1.0
        var unique = false
    }

    // Measured with `scripts/syncreplay/syncreplay.py untimed` on the recordings there: each the one that timed
    // the most lines within a second of when they're sung, of those tried, with few placed far off.

    /** Words alike a line has to have to be found: one alike by chance is common. */
    private const val MIN_WORDS = 2

    /**
     * Words alike a line found needs to stand alone, and in spaced writing the support it needs alone
     * or with a neighbor next to it where it'd follow.
     */
    private const val SURE_WORDS = 3
    private const val SURE_SUPPORT = 2.0
    private const val PAIR_SUPPORT = 2.8
    private const val NEIGHBOR_LINES = 1
    private const val SLOW_LETTER_MS = 200L
    private const val NEIGHBOR_MS = 2_000L

    /** Lines between two found this close together, in one while heard, are put between them. */
    private const val FILL_MS = 8_000L

    /** A gap at least this long after a music cue separates even individually timed words. */
    private const val MUSIC_BREAK_MS = 4_000L

    /**
     * A line in the best chain is sure only if the best without it, found this near where it is, weighs
     * less by more than this share of its own weight.
     */
    private const val SAME_PLACE_MS = 6_000L
    private const val SURE_SHARE = 0.5

    /** An unplaced copy may own the same hearing when its whole chain comes close to the best one. */
    private const val CHORUS_PLACE_MS = 2_000L
    private const val CHORUS_SUPPORT = 2.0
    private const val CHORUS_CHAIN_SHARE = 0.9
    private const val COMPLETE_MARGIN_MS = 1_000L
    private const val COMPLETE_GAP_MS = 10_000L

    /** How near two whiles have to find a line to agree on it: the speech model's word starts move about this much between whiles. */
    private const val AGAIN_MS = 500L

    /** How sure a line found has to be, by its words alike, as [matchScore] has them. */
    private const val MIN_SUPPORT = 1.0

    /** How alike, by its letters, a word heard has to be to be taken for one written. */
    private const val ALIKE = 0.5
    private const val MATCH = 2.0
    private const val MATCH_BASE = 0.2
    private const val MISMATCH = 1.0

    /** How much less a word of one letter says, as "a" or "の". */
    private const val SHORT = 0.5

    /** What a word heard and not written costs, as one misheard; or one written and not heard. */
    private const val SKIP_HEARD = 0.5
    private const val SKIP_WRITTEN = 0.5

    /**
     * Where a line is likely sung, by the letters before it: from [INTRO] of the song to all but its
     * [OUTRO]. Found further from there than [TOLERANCE] of the song, it's that much less sure, as a
     * chorus sung again elsewhere.
     */
    private const val PRIOR = 4.0
    private const val TOLERANCE = 0.25
    private const val INTRO = 0.1
    private const val OUTRO = 0.1

    /** About how long a letter takes to sing, to tell where a line starts by a word heard in it. */
    const val LETTER_MS = 70L

    /**
     * How long a letter of a phrase heard as one word takes, spread over the time to the next word heard: a Japanese
     * syllable, 4 letters, from 160 ms to 500 ms. Picked on the songs heard, as scripts/syncreplay/measurements.md has it.
     */
    val SPREAD_LETTER_MS = 40L..125L

    /**
     * How fast a letter may go by, as the words heard in a line say: a rap's. Never slower than [LETTER_MS], as a
     * word held or a rest makes the words after it look slow, and the earliest word heard then says where it starts.
     */
    private const val MIN_PACE_MS = 20.0

    /** Faster than anyone sings, a letter written at a time, as a Japanese or Korean one too: lines found closer together than that can't both be right. */
    private const val FAST_LETTER_MS = 60L

    /** How far before what was heard a line found in it may start: its first words may be just before. */
    private const val EDGE_MS = 1_000L

    /** About how late the speech model has a word start: a little after it's sung. */
    const val HEARD_LATE_MS = 550L

    /** About how long a line takes to sing, a letter written at a time, at an everyday pace, and a moment more it stays lit after. */
    private const val SUNG_LETTER_MS = 120L
    private const val LINGER_MS = 1_000L

    /** Hybrid cross-attention DTW refinement bounds (Issue #667). */
    private const val ALIGN_MAX_LINES = 14
    private const val ALIGN_EDGE_MS = 1_000L
    private const val ALIGN_END_GUARD_MS = 500L
    private const val ALIGN_AGREE_MS = 1_000L
    private const val ALIGN_MIN_DURATION_MS = 200L
    private const val ALIGN_LATE_MS = 300L
    private const val ALIGN_MAX_SHIFT_MS = 4_000L
    private val alignPhraseLetter = phoneRegex("[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}]")

    /** Whether [text] contains unspaced phrase script (Japanese or Chinese) that Whisper tends to group into long blobs. */
    fun hasPhraseLetter(text: String): Boolean = alignPhraseLetter.containsMatchIn(text)

    /**
     * Refines unspaced-script lines placed inside [window] via cross-attention DTW on the same encoded audio.
     * Runs both the tight contiguous span and a 1-line padded span, keeping only lines where both agree away
     * from the window boundaries (Issue #667).
     */
    fun alignWindow(window: AlignmentWindow, aligner: LineAligner): Map<Int, Long> {
        val duration = window.audioDurationMs
        if (duration <= 0L) return emptyMap()
        val inWindow = window.placed.filter { (line, ms) -> line in window.lines.indices && ms in window.fromMs - EDGE_MS..window.toMs }.keys.sorted()
        val targets = inWindow.filter { hasPhraseLetter(window.lines[it]) }
        if (targets.isEmpty()) return emptyMap()
        val lo = inWindow.first()
        val hi = inWindow.last()
        val span0 = (lo..minOf(hi, lo + ALIGN_MAX_LINES - 1)).toList()
        val padLo = maxOf(0, lo - 1)
        val padHi = minOf(window.lines.lastIndex, hi + 1, padLo + ALIGN_MAX_LINES - 1)
        val span1 = (padLo..padHi).toList()
        val first = alignSpan(aligner, window.language, window.lines, span0, duration) ?: return emptyMap()
        val second = if (span1 == span0) first else alignSpan(aligner, window.language, window.lines, span1, duration) ?: return emptyMap()
        return buildMap {
            for (line in targets) {
                agreedStartMs(first[line], second[line], duration)?.let {
                    put(line, window.fromMs + ((it - ALIGN_LATE_MS) * window.speed).toLong())
                }
            }
        }
    }

    private fun alignSpan(
        aligner: LineAligner,
        language: String?,
        lines: List<String>,
        indices: List<Int>,
        durationMs: Long,
    ): Map<Int, LongRange>? {
        val spans = aligner.align(language, indices.map(lines::get), durationMs) ?: return null
        if (spans.size != indices.size) return null
        return indices.zip(spans).toMap()
    }

    private fun agreedStartMs(first: LongRange?, second: LongRange?, durationMs: Long): Long? {
        if (first == null || second == null) return null
        if (!inAlignedWindow(first, durationMs) || !inAlignedWindow(second, durationMs)) return null
        if (abs(first.first - second.first) > ALIGN_AGREE_MS) return null
        val start = (first.first + second.first) / 2
        val end = (first.last + second.last) / 2
        return start.takeIf { end - start >= ALIGN_MIN_DURATION_MS }
    }

    private fun inAlignedWindow(span: LongRange, durationMs: Long): Boolean =
        span.first in ALIGN_EDGE_MS..(durationMs - ALIGN_EDGE_MS) && span.last in span.first..(durationMs - ALIGN_END_GUARD_MS)

    /** Applies DTW-refined starts from [stretches] when consistent with [base] and neighboring line order. */
    private fun refineAligned(base: Map<Int, Long>, stretches: List<HeardStretch>): Map<Int, Long> {
        if (base.isEmpty() || stretches.none { it.aligned.isNotEmpty() }) return base
        val refined = base.toMutableMap()
        for ((line, baseMs) in base) {
            val best = stretches.mapNotNull { stretch ->
                stretch.aligned[line]?.takeIf { abs(it - baseMs) <= ALIGN_MAX_SHIFT_MS }?.let { obs ->
                    minOf(obs - stretch.fromMs, stretch.toMs - obs) to obs
                }
            }.maxByOrNull { it.first }
            if (best != null) refined[line] = best.second
        }
        val ordered = refined.keys.sorted()
        var changed = true
        while (changed) {
            changed = false
            for (i in ordered.indices) {
                val line = ordered[i]
                val ms = refined.getValue(line)
                val baseMs = base.getValue(line)
                if (ms == baseMs) continue
                val before = ordered.getOrNull(i - 1)?.let(refined::getValue) ?: Long.MIN_VALUE
                val after = ordered.getOrNull(i + 1)?.let(refined::getValue) ?: Long.MAX_VALUE
                if (ms < before || ms > after) {
                    refined[line] = baseMs
                    changed = true
                }
            }
        }
        return refined
    }
}

/** Aligns known lyric lines against the already-encoded audio window via cross-attention DTW, returning relative ms spans. */
internal fun interface LineAligner {
    fun align(language: String?, lines: List<String>, durationMs: Long): List<LongRange>?
}

/** Known lines and coarse placements inside one heard window, ready for cross-attention DTW refinement. */
internal data class AlignmentWindow(
    val language: String?,
    val lines: List<String>,
    val placed: Map<Int, Long>,
    val fromMs: Long,
    val toMs: Long,
    val audioDurationMs: Long = toMs - fromMs,
    val speed: Float = 1f,
)

/** The model can spread a sound like "(upbeat music)" across several words. Read them in order. */
internal class SoundCues {
    private var inside = false

    /** The first words after the cue can run right up against its closing bracket. */
    fun singingIn(text: String): String {
        var rest = text
        while (inside || rest.startsWith('[') || rest.startsWith('(')) {
            val close = rest.indexOfAny(charArrayOf(']', ')'))
            inside = close < 0
            if (inside) return ""
            rest = rest.substring(close + 1).trimStart()
        }
        return if (rest == "♪") "" else rest
    }
}

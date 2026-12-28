package com.astrovm.crosstune

import kotlin.math.abs
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.ConcurrentLinkedQueue

/** What LRCLIB's Retry-After asks for when it's busy. */
internal const val LYRICS_BUSY_PAUSE_MS = 1_000L

/** How far apart two recordings' lengths can be and still be the same one. */
internal const val SAME_RECORDING_LENGTH_MS = 3_000L

/** Whether all that's sung of [lines] is in a recording of [playingMs], or there's no telling. */
internal fun endIn(lines: List<LyricLine>, playingMs: Long?): Boolean =
    playingMs == null || (SyncedLyrics.lastSungMs(lines) ?: 0) <= playingMs + SAME_RECORDING_LENGTH_MS

/**
 * A credit line: who wrote, composed, arranged, produced or published it, in Chinese, Japanese or English: "SP：…".
 * A Chinese label of two characters or more needs no colon: "编曲 Someone".
 */
private val netEaseCredit = phoneRegex(
    """^\s*(?:(?:作词|作詞|作曲|编曲|編曲|制作人|製作人)\s+\S|(?:作词|作詞|作曲|编曲|編曲|制作人|製作人|词|詞|曲|Lyricist|Lyrics|Composer|Arranger|Producer|OP|SP)\s*[:：])""",
    RegexOption.IGNORE_CASE
)

/** What parts a title's words. */
private val whitespace = phoneRegex("""\s+""")

/** What a contributor ends a song with, not sung: "END", "THE END", "music...". */
private val closingFiller = phoneRegex("""(?:the\s+)?end\.?|music\s*(?:\.{2,}|…)""", RegexOption.IGNORE_CASE)

/** A note under a heading, not sung: wholly in brackets, "（Some Writer / Another）", or who it's by, "BY SOMEONE". */
private val headingNote = phoneRegex("""^(?:[（(\[].*[）)\]]|by\s+\S.*)""", RegexOption.IGNORE_CASE)

/** A year, as after the artist under a heading: "The Band（1972）". */
private val year = phoneRegex("""(?:19|20)\d\d""")

/** A credit NetEase opens some songs with, a short label and who: "Producers: …", "Writers：…", "母帯工程師：…". */
private val netEaseOpeningCredit = phoneRegex("""^([^:：]{1,40}?)\s*[:：]\s*\S""")

/** A credit NetEase closes some songs with, a part and who played it: "Bass Guitar : John Deacon", "贝斯：Someone". */
private val netEaseClosingCredit = phoneRegex("""^([^:：]{1,60})\s*[:：]\s*\S""")

/** Where it was made, or who published it, which can come among those credits: "Recorded at Rockfield Studio, …". */
private val netEaseStudio = phoneRegex("""^(?:(?:Recorded|Mixed|Mastered)\b[^:：]*\bat|Published by)\b""", RegexOption.IGNORE_CASE)

/** Who sings a line, in a duet's words, rather than who played on it: "Male : …", "Chorus : …". */
private val sungPart = phoneRegex("""^(?:male|female|both|all|verse|chorus|hook|bridge|rap|intro|outro|pre-?chorus|男|女|合)(?:\s*\d+)?$""", RegexOption.IGNORE_CASE)

/** A line NetEase's contributors fill an intro or an outro with, not sung: the song's name, "♪Artist - Song", or a dash. */
private val netEaseFiller = phoneRegex("""^(?:♪.*\s[-–]\s.*|[-–—]+)""")

/** A part's name, which some of NetEase's contributors head each part with: "[Verse 1]", "[Chorus: Drake]". */
private val netEasePart = phoneRegex("""\[(?:intro|verse|pre-?chorus|chorus|post-?chorus|hook|bridge|interlude|refrain|outro)\b[^\]]*\]""", RegexOption.IGNORE_CASE)

/**
 * The lines without what NetEase's contributors fill a song's quiet parts with: a note in 【】, which
 * may run over a few lines, as the artist's own words on the song in a solo, [netEaseFiller]s, and
 * the parts' names. Who sings a line, "【A】" before it, is no note, and one never closed is left be.
 */
private fun <T> List<T>.withoutNotes(text: (T) -> String): List<T> {
    val notes = mutableSetOf<Int>()
    var opened: Int? = null
    for ((index, item) in withIndex()) {
        val line = text(item).trim()
        val start = opened ?: index.takeIf { line.startsWith("【") && line.indexOf('】').let { it == -1 || it == line.lastIndex } }
        if (start != null && line.endsWith("】")) {
            notes += start..index
            opened = null
        } else {
            opened = start
        }
    }
    return filterIndexed { index, item -> index !in notes && text(item).trim().let { !netEaseFiller.matches(it) && !netEasePart.matches(it) } }
}

/**
 * The lines after what NetEase's contributors open some songs with, before anything sung: credits
 * in any language, and the song's name and its artist's, one on each line, with more credits after
 * them. A sung line that looks like a credit, "Me : still here", only comes after something sung.
 */
private fun <T> List<T>.withoutOpeningCredits(song: MusicMetadata, text: (T) -> String): List<T> {
    val lines = map { text(it).trim() }
    val credits = afterCredits(lines, 0)
    return drop(afterCredits(lines, credits + headingLines(lines.drop(credits), song)))
}

/** Where the credits from [from] on end: blank lines and "Label: name", with a label that isn't a sung part. */
private fun afterCredits(lines: List<String>, from: Int): Int {
    var start = from
    while (start < lines.size && isOpeningCredit(lines[start])) start++
    return start
}

private fun isOpeningCredit(line: String): Boolean {
    if (line.isEmpty()) return true
    val label = netEaseOpeningCredit.find(line)?.groupValues?.get(1)?.trim() ?: return false
    return label.codePoints().anyMatch(Character::isLetter) && !sungPart.matches(label) && label.split(' ').size <= 3
}

/**
 * How many of [lines]' first are a heading, none when they open with none: the name then the artist,
 * or the other way round; a whole heading line; or the artist alone. The name alone only with credits
 * or a note under it, as a song may open with its name. The name may be without what the store adds
 * to it: "Let Down" for "Let Down (Remastered)".
 */
private fun headingLines(lines: List<String>, song: MusicMetadata): Int {
    val titles = setOf(song.title, SongNames.bareTitle(SongNames.narrowName(song.title))).map(::nameKey)
    val artist = nameKey(song.artist)
    val names = lines.filter { it.isNotEmpty() }.take(2).map(::nameKey).sorted()
    val first = lines.firstOrNull() ?: return 0
    var at = 0
    when {
        titles.any { names == listOf(it, artist).sorted() } -> repeat(2) { while (lines[at].isEmpty()) at++; at++ }
        isHeading(first, song) -> {
            at++
            // A guest, under it: "（feat. Dwele）".
            while (lines.getOrNull(at)?.let(guestCredit::matches) == true) at++
        }
        // The artist alone: a song may open with its own name, but not with its singer's.
        nameKey(first) == artist -> at++
        nameKey(first) in titles -> at = titleAloneLines(lines, artist)
    }
    return at
}

/** How many lines the song's name alone, [lines]' first, heads them with: none unless credits or a note under it make it a heading. */
private fun titleAloneLines(lines: List<String>, artist: String): Int {
    val next = (1 until lines.size).firstOrNull { lines[it].isNotEmpty() } ?: return 0
    if (afterCredits(lines, next) == next && !isHeadingNote(lines[next], artist)) return 0
    return 1 + lines.listIterator(1).asSequence().takeWhile { it.isEmpty() || isHeadingNote(it, artist) }.count()
}

/** Whether [line] is a note under a heading: wholly in brackets, who it's by, or the [artist] and a year. */
private fun isHeadingNote(line: String, artist: String): Boolean =
    headingNote.matches(line) || (year.containsMatchIn(line) && artist.isNotEmpty() && artist in nameKey(line))

/** The lines before a heading or a filler a contributor ends a song with: "END", or the names again. */
private fun <T> List<T>.withoutClosingHeading(song: MusicMetadata, text: (T) -> String): List<T> {
    var end = size
    while (true) {
        val last = (end - 1 downTo 0).firstOrNull { text(this[it]).isNotBlank() } ?: break
        val line = text(this[last]).trim()
        if (closingFiller.matches(line) || isHeading(line, song)) end = last else break
    }
    return take(end)
}

/**
 * Whether [line] is only the song's name and its artist's, as a heading, with what NetEase's
 * contributors write around them: their names in Chinese, guests, "lyrics" and "Explicit", spaced
 * or not, brackets closed or not. "Leif Erikson （夫·埃里克森）-Interpol （国际刑警乐队）", "Kanye West -
 * Flashing Lights lyrics", "MeAcostumbre（feat.BadBunny（我习惯了（Explicit-Arcangel/BadBunny（坏痞兔", "晴天 - 周杰伦 (Jay Chou)".
 */
private fun isHeading(line: String, song: MusicMetadata): Boolean {
    // Narrowed before its tag goes, so a tag in wide brackets, "（Ｌｉｖｅ）", goes too.
    val title = nameKey(SongNames.bareTitle(SongNames.narrowName(song.title)))
    val artists = SongNames.artists(song.artist)
    var rest = nameKey(withoutLatinNames(line, artists + title))
    if (title.isEmpty() || title !in rest || artists.none { it in rest }) return false
    // Longest first, so a name doesn't break up a longer one holding it.
    val said = (listOf(title) + artists + SongNames.narrowName(song.title).split(' ').map(SongNames::normalize) + headingWords)
    said.sortedByDescending { it.length }.forEach { rest = rest.replace(it, "") }
    return rest.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
}

private val smallLatin = ('a'..'z').toSet()

/**
 * [line] without what brackets after one of [names] in another script say in Latin letters: the same name in them, as "周杰伦 (Jay
 * Chou)".
 */
private fun withoutLatinNames(line: String, names: Set<String>): String {
    val others = names.filterNot { it.hasLatin() }
    val parts = SongNames.narrowName(line).split('(')
    return parts.first() + parts.zipWithNext { before, part ->
        val said = part.substringBefore(')')
        val sameName = nameKey(said).all(smallLatin::contains) && others.any { nameKey(before).endsWith(it) }
        " " + if (sameName) part.drop(said.length) else part
    }.joinToString("")
}

/**
 * [text] as a heading's names are compared, as [SongNames.artists] reads a credit: narrow and without signs, so a wide
 * "Ｈｉｒｏｋｏ Ｍｉｔａ" is "Hiroko Mita", "℃-ute" is "ute" and "Song™" is "Song", on either side.
 */
private fun nameKey(text: String) = SongNames.normalize(SongNames.narrowName(text))

/** What a heading may say besides the names. */
private val headingWords = listOf("lyrics", "explicit", "featuring", "feat", "ft", "and", "the")

/** A line that's only a guest's credit: "（feat. Dwele）", "ft. Someone". */
private val guestCredit = phoneRegex("""(?i)^\s*+[(（\[]?\s*+(?:feat\.?|ft\.?|featuring)\s[^)）\]]++[)）\]]?\s*+""")

/** A line of the header some LRCLIB answers open with: "Artist: …", "Album: …", "Title: …". */
private val namesHeader = phoneRegex("""(?:artist|album|title)\s*:.*""", RegexOption.IGNORE_CASE)

/** Brackets a lyrics line uses, in matching pairs: (), [], （）, 【】. */
private const val INSTRUMENTAL_OPEN = "([（【"
private const val INSTRUMENTAL_CLOSE = ")]）】"

/**
 * A line that only marks an instrumental stretch, in either case, optionally inside one pair of
 * brackets: "[Instrumental]", "（instrumental）". A sung line that merely says the word stays.
 */
private fun isInstrumentalMark(line: String): Boolean {
    val text = line.trim()
    if (text.equals("instrumental", ignoreCase = true)) return true
    val first = text.firstOrNull() ?: return false
    val open = INSTRUMENTAL_OPEN.indexOf(first)
    return open != -1 && open == INSTRUMENTAL_CLOSE.indexOf(text.last()) && text.drop(1).dropLast(1).trim().equals("instrumental", ignoreCase = true)
}

/** The lines without all NetEase's contributors add to a song's words: credits, a heading, notes, parts' names and an instrumental mark. */
private fun <T> List<T>.withoutNetEaseExtras(song: MusicMetadata, text: (T) -> String): List<T> =
    filterNot { netEaseCredit.containsMatchIn(text(it)) || isInstrumentalMark(text(it)) }.withoutOpeningCredits(song, text).withoutClosingCredits(text).withoutClosingHeading(song, text).withoutNotes(text)

/** Words without the "Artist: … / Album: … / Title: …" some LRCLIB answers open with, all an instrumental's may have. */
private fun withoutNamesHeader(words: String): String {
    val lines = words.lines()
    val header = lines.takeWhile { namesHeader.matches(it.trim()) }.size
    return if (header >= 2) lines.drop(header).joinToString("\n") else words
}

/** An apostrophe ending a word, before a space or the line's end, not one escaped: "friend' and". */
private val apostropheForComma = phoneRegex("""(?<=\p{L})'(?=\s|$)""")

/**
 * The lines without those NetEase opens a song with that pass in a moment, quicker than anything is
 * sung: credits, headings and a contributor's notes, like "Lucky guy" in 105 ms a word. Once the song
 * has begun, a quick line is sung.
 */
private fun List<LyricLine>.withoutOpeningMoments(): List<LyricLine> =
    dropWhile { line -> (line.endMs ?: line.timeMs) - line.timeMs < MOMENT_MS_A_WORD * line.words.size.coerceAtLeast(1) }

/** How quick a word NetEase times is, at most, to be no singing; all of a song's opening credits and headings are, in its word-by-word words. */
private const val MOMENT_MS_A_WORD = 150L

private class NetEaseLine(val text: String, val timeMs: Long? = null)

/**
 * NetEase's word-by-word lines with the letters it lost put back from [lrc], its lyrics timed a line at a time.
 * Line pairs in song order can place a spelling. Without a sure pair, only put back an accented spelling if the
 * song never uses another possible spelling.
 */
private fun List<LyricLine>.withLettersOf(lrc: List<NetEaseLine>): List<LyricLine> {
    if (any { line -> line.text.any { isLostLetter(it) || isMark(it) } }) return this
    val matches = spellingWords { spelled.matchesIn(it.text) } ?: return this
    val lrcWords = lrc.spellingWords { line ->
        spelled.matchesIn(Normalizer.normalize(line.text, Normalizer.Form.NFC)).map { it.value.lowercase() }
    } ?: return this
    val forms = lrcWords.flatten().distinct().associateWith(::netEaseSpellings)
    val accented = forms.flatMap { (word, variants) -> variants.filter { it != word }.map { it to word } }.groupBy({ it.first }, { it.second })
    if (accented.isEmpty()) return this
    val spellings = NetEaseLineSpellings(lrc.timedSpellings(lrcWords), forms, accented)
    val timed = mapIndexed { index, line -> NetEaseSpellingLine(line.timeMs, matches[index].map { it.value.lowercase() }) }
    val pairs = spellings.pairs(timed)
    return mapIndexed { index, line ->
        val words = timed[index].words
        val paired = pairs[index]
        val repairs = buildMap {
            for ((at, match) in matches[index].withIndex()) {
                val spelling = spellings.accentAt(words[at], paired?.spellingAt(at))
                if (spelling != null) put(match.range, spelling.inCaseOf(match.value))
            }
        }
        line.respelled(repairs)
    }
}

/** A song usually has a few hundred words. Above 2,048 in either copy, keep the timed words and skip the spelling index. */
private const val MAX_NETEASE_SPELLING_WORDS = 2_048
private const val MIN_NETEASE_PAIRED_WORDS = 3

/** The copies can be a little apart (233 ms at the median on report 190). Don't take a spelling from a distant repeat. */
private const val NETEASE_SPELLING_WINDOW_MS = 1_000

/** One more pair is worth more than all the time differences that can add up in a song. */
private const val NETEASE_PAIR_BONUS =
    (MAX_NETEASE_SPELLING_WORDS / MIN_NETEASE_PAIRED_WORDS + 1) * NETEASE_SPELLING_WINDOW_MS

private class NetEaseSpellingLine(val timeMs: Long, val words: List<String>)

private fun List<NetEaseLine>.timedSpellings(wordsByLine: List<List<String>>): List<NetEaseSpellingLine> =
    mapIndexedNotNull { index, line ->
        val words = wordsByLine[index]
        line.timeMs?.takeIf { words.size >= MIN_NETEASE_PAIRED_WORDS }?.let { NetEaseSpellingLine(it, words) }
    }

private fun <T, W> List<T>.spellingWords(wordsIn: (T) -> Sequence<W>): List<List<W>>? {
    var left = MAX_NETEASE_SPELLING_WORDS
    return map { line ->
        val words = wordsIn(line).take(left + 1).toList()
        left -= words.size
        if (left < 0) return null
        words
    }
}

/** As [word] was written, with the accented letters left out, or with only their plain forms left; only as written for one longer than any is. */
private fun netEaseSpellings(word: String): Set<String> =
    if (word.any(::isLostLetter) && word.length <= MOST_LETTERS) setOf(word, word.filterNot(::isLostLetter), withoutMarks(word).filterNot(::isLostLetter)) else setOf(word)

/** Undo just the accent repairs NetEase's old copy shows, one whole word at a time. Everything else must still match. */
private fun String.wasSpelled(old: String): Boolean {
    if (this == old) return true
    if (tooManyMarks.containsMatchIn(this)) return false
    val before = spelled.matchesIn(old).iterator()
    return spelled.replaceEach(this) { word ->
        val was = if (before.hasNext()) before.next().value else null
        was?.takeIf { it in netEaseSpellings(word.value) } ?: word.value
    } == old
}

/** A line in the other copy, with at most one word skipped or different. */
private class NetEaseLinePair(private val line: List<String>, private val gap: Int, private val shift: Int) {
    fun spellingAt(at: Int): String? = when {
        at < gap -> line[at]
        shift <= 0 && at == gap -> null
        else -> line[at + shift]
    }
}

/** Where the longer line has an extra word, only if it could not also be the word just before it. */
private fun oneExtraWord(shorter: Int, shares: (Int, Int) -> Boolean): Int? {
    val gap = (0 until shorter).firstOrNull { !shares(it, it) } ?: shorter
    if ((gap until shorter).any { !shares(it, it + 1) }) return null
    return gap.takeUnless { gap > 0 && shares(gap - 1, gap) }
}

/** Best scores for the prefixes of both copies, either skipping a line or pairing them in order. A zero score just skips both lines. */
private fun netEasePairPrefixes(scores: List<IntArray>, width: Int): Array<IntArray> {
    val prefixes = Array(scores.size + 1) { IntArray(width + 1) }
    for ((i, row) in scores.withIndex()) {
        val before = prefixes[i]
        val through = prefixes[i + 1]
        for (j in row.indices) through[j + 1] = maxOf(before[j + 1], through[j], before[j] + row[j])
    }
    return prefixes
}

/** The same scores from the end of the song. Only the next row is needed at each step. */
private fun netEasePairSuffix(row: IntArray, after: IntArray): IntArray {
    val through = IntArray(after.size)
    for (j in row.indices.reversed()) through[j] = maxOf(after[j], through[j + 1], after[j + 1] + row[j])
    return through
}

/** A line has no sure partner if a best alignment can skip it or pair it with a different line. */
private fun netEaseSurePair(row: IntArray, before: IntArray, after: IntArray, best: Int): Int? {
    if (before.indices.any { before[it] + after[it] == best }) return null
    return row.indices.singleOrNull { row[it] > 0 && before[it] + row[it] + after[it + 1] == best }
}

private fun netEaseLineAlignment(scores: List<IntArray>, width: Int): List<Int?> {
    val prefixes = netEasePairPrefixes(scores, width)
    val best = prefixes.last()[width]
    val pairs = MutableList<Int?>(scores.size) { null }
    var after = IntArray(width + 1)
    for (i in scores.indices.reversed()) {
        val row = scores[i]
        pairs[i] = netEaseSurePair(row, prefixes[i], after, best)
        after = netEasePairSuffix(row, after)
    }
    return pairs
}

private class NetEaseLineSpellings(
    private val lrc: List<NetEaseSpellingLine>,
    private val forms: Map<String, Set<String>>,
    private val accented: Map<String, List<String>>
) {
    /** Pair as many compatible lines as possible, then keep their total time difference as small as possible. */
    fun pairs(yrc: List<NetEaseSpellingLine>): Map<Int, NetEaseLinePair> {
        val sung = yrc.withIndex().filter { it.value.words.size >= MIN_NETEASE_PAIRED_WORDS }
        val scores = sung.map { (_, line) -> IntArray(lrc.size) { pairScore(line, lrc[it]) } }
        val alignment = netEaseLineAlignment(scores, lrc.size)
        return buildMap {
            for ((i, partner) in alignment.withIndex()) {
                if (partner == null) continue
                val (index, line) = sung[i]
                pairWith(line.words, lrc[partner].words)?.let { put(index, it) }
            }
        }
    }

    private fun pairScore(yrc: NetEaseSpellingLine, lrc: NetEaseSpellingLine): Int {
        val distance = abs(yrc.timeMs - lrc.timeMs)
        if (distance > NETEASE_SPELLING_WINDOW_MS || pairWith(yrc.words, lrc.words) == null) return 0
        return NETEASE_PAIR_BONUS - distance.toInt()
    }

    private fun pairWith(words: List<String>, line: List<String>): NetEaseLinePair? {
        fun shares(yrc: Int, lrc: Int) = words[yrc] in forms.getValue(line[lrc])
        return when (line.size - words.size) {
            0 -> sameLengthPair(line) { shares(it, it) }
            1 -> oneExtraWord(words.size, ::shares)?.let { NetEaseLinePair(line, it, 1) }
            -1 -> oneExtraWord(line.size) { shorter, longer -> shares(longer, shorter) }?.let { NetEaseLinePair(line, it, -1) }
            else -> null
        }
    }

    private fun sameLengthPair(line: List<String>, shares: (Int) -> Boolean): NetEaseLinePair? {
        val gap = line.indices.firstOrNull { !shares(it) } ?: line.size
        if (gap < line.size && (line.size == MIN_NETEASE_PAIRED_WORDS || (gap + 1 until line.size).any { !shares(it) })) return null
        return NetEaseLinePair(line, gap, 0)
    }

    fun accentAt(plain: String, paired: String?): String? {
        val candidates = accented[plain] ?: return null
        if (paired != null) return paired.takeIf { it in candidates }
        return candidates.singleOrNull()?.takeUnless { plain in forms }
    }
}

/** A repair must cover the whole word in a single timed piece. It can't tell which syllable lost a letter. */
private fun LyricLine.respelled(repairs: Map<IntRange, String>): LyricLine {
    if (repairs.isEmpty()) return this
    var at = 0
    val respelled = words.map { word ->
        val start = at.also { at += word.text.length }
        word.copy(text = spelled.replaceEach(word.text) { run ->
            repairs[(start + run.range.first)..(start + run.range.last)] ?: run.value
        })
    }
    return copy(text = respelled.joinToString("") { it.text }.trim(), words = respelled)
}

/**
 * A tag of the LRC format on a line of its own, as "[ar: Artist]" or "[artist: Artist [live]]", which names, and isn't
 * sung. Only those, and only alone: "[Chorus: Ana]" opens a line that is, and so does a tag with words after it.
 * Each run is taken whole, never given back, as a pattern that may give back goes a step deeper for each letter it
 * reads, and a long line runs out of stack.
 */
private val lrcTag = phoneRegex(
    """^\s*\[(?:ar|ti|al|au|by|re|ve|la|id|length|offset|tool|#|artist|artiste|title|titre|album|author)\s*:[^\[\]]*+(?:\[[^\[\]]*+][^\[\]]*+)*+]\s*$""",
    RegexOption.IGNORE_CASE
)

/**
 * More accents in a row than Unicode bounds text a normalizer reads with: 30 (UAX #15, stream-safe text). Putting a
 * longer run in order takes time on its square, seconds for a crafted line, and no sung word has one.
 */
private val tooManyMarks = phoneRegex("""\p{M}{31}""")

/** A word as it's spelled: letters and their marks, with an apostrophe between letters, as in "it's". Taken whole, as [lrcTag] is. */
private val spelled = phoneRegex("""[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*+""")

/** A letter NetEase's word-by-word words can lose: a Latin one past plain ASCII, as í, ñ or ß. */
private fun isLostLetter(letter: Char) =
    letter.code > 0x7F && letter.isLetter() && Character.UnicodeScript.of(letter.code) == Character.UnicodeScript.LATIN

/** An accent written apart from its letter, as an "e" and then "´" are. */
private fun isMark(character: Char) = Character.getType(character) == Character.NON_SPACING_MARK.toInt()

/** [word] with its accents taken off: "aqui" for "aquí". */
private fun withoutMarks(word: String) = Normalizer.normalize(word, Normalizer.Form.NFD).filterNot(::isMark)

/**
 * This word, in lower case, written in the case [written] is: letter by letter when only accents were taken off
 * ("iPhone" for "iPhöne"), or else all in capitals, with a capital first, or in none.
 */
private fun String.inCaseOf(written: String): String = when {
    length == written.length -> zip(written) { letter, was -> if (was.isUpperCase()) letter.uppercaseChar() else letter }.joinToString("")
    written.length > 1 && written.none(Char::isLowerCase) -> uppercase()
    written.first().isUpperCase() -> replaceFirstChar(Char::uppercaseChar)
    else -> this
}

/**
 * The lines up to the credits NetEase closes some songs with: at least two, with nothing sung after
 * them up to the end, where the studios and publishers can be among them.
 */
private fun <T> List<T>.withoutClosingCredits(text: (T) -> String): List<T> {
    var start = size
    var credits = 0
    var index = size
    while (index-- > 0) {
        val line = text(this[index]).trim()
        val part = netEaseClosingCredit.find(line)?.groupValues?.get(1)?.trim()
        when {
            line.isEmpty() -> continue
            part != null && isClosingCreditLabel(part) -> credits++
            netEaseStudio.containsMatchIn(line) -> Unit
            else -> break
        }
        start = index
    }
    return if (credits >= 2) take(start) else this
}

/**
 * Whether [label] names who played, rather than a time or who sings the line. A time ends on a
 * digit, as "7" in "7:30" and "When it's 11" in "When it's 11:30".
 */
private fun isClosingCreditLabel(label: String): Boolean =
    label.codePoints().anyMatch(Character::isLetter) && !Character.isDigit(label.codePointBefore(label.length)) && !sungPart.matches(label)

/**
 * A song's words, from LRCLIB, which asks for no account and no key. Its answers are
 * crowdsourced, so what it gives back is checked against the song asked about before it's
 * believed: the words of a song with the same name by someone else are no use at all.
 *
 * Timed words come with when each line is sung, so they can follow the song as it plays; the plain
 * words are what's shown when nothing says where in the song it is.
 */
internal class LyricsFinder(
    private val client: OkHttpClient,
    /** The app's own version, which LRCLIB asks a caller to give so a problem can be traced back. */
    private val versionName: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** How long to wait before asking again after a failed lookup; tests pass 0, so they don't wait. */
    private val busyPauseMs: Long = LYRICS_BUSY_PAUSE_MS,
    /**
     * What songs' words were, so a song shown again needs no lookup. Only words found are kept: a
     * song without any is asked about again, since the places with words keep getting more.
     */
    private val cache: LookupCache? = null,
    /** The song's video id on YouTube Music, whose own words come timed for it; null when it isn't there. */
    private val youTubeMusicSong: (suspend (MusicMetadata) -> String?)? = null,
    /**
     * Where the answers are matched and scored: off the main thread, which drew late while a famous
     * song's hundred namesakes were gone through, and one at a time as the main thread did them, so
     * what's asked, and in which order, stays the same.
     */
    private val matching: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    /** How long a song's whole lookup may take; tests pass less, so they don't wait. */
    private val totalTimeoutMs: Long = TOTAL_TIMEOUT_MS
) {
    /** A song's words, or why there are none to show. */
    internal sealed interface Lyrics {
        /**
         * The words themselves, and their [lines] with when each is sung, when the service has them
         * timed. [lengthMs] is how long the recording they're timed for lasts, when the service says.
         */
        /** [source] is where the words came from, and their timing when it was borrowed, so a report can say. */
        /**
         * Words found for the song. [markedInstrumental] when LRCLIB's copies of the very recording, or its title, say no one
         * sings in it, which can be wrong (Issue #861): they're kept, downloaded and timed as any, and hidden only once a
         * listen hears sound in it and no voice.
         */
        data class Found(
            val words: String,
            val lines: List<LyricLine> = emptyList(),
            val lengthMs: Long? = null,
            val source: String? = null,
            val markedInstrumental: Boolean = false,
            /** Whether some of their lines are timed as another sheet has them, not as the place they came from does. */
            val timesBorrowed: Boolean = false,
            /** The alternate timed sheet couldn't be checked, so the plain words aren't final. */
            val retryTiming: Boolean = false
        ) : Lyrics {
            /** Whether they're timed for a recording as long as [playingMs], or there's no telling they aren't: sung past its end, they're another's. */
            fun timedFor(playingMs: Long?) = asLongAs(playingMs) != false && endIn(lines, playingMs)

            /** Whether they're timed for a recording as long as [ms]: null when either length is null. */
            fun asLongAs(ms: Long?): Boolean? = lengthMs?.let { timed -> ms?.let { abs(timed - it) <= SAME_LENGTH_MS } }

            /** Whether they're the words of the song a cover covers, it having none of its own. */
            val ofTheOriginal get() = source?.endsWith(OF_THE_ORIGINAL) == true

            /** Whether their lines are timed as the place they came from has them, not with times borrowed for other words. */
            val timesItsOwn get() = !timesBorrowed
        }

        /** The service answered, and holds none for this song. */
        data object None : Lyrics

        /** The service says the song has no words: it's an instrumental. */
        data object Instrumental : Lyrics

        /**
         * No service has words, and the store files the song under a genre that has none, or LRCLIB's marks or the
         * title say no one sings in it: most likely an instrumental, though a singer may still sing it.
         */
        data object LikelyInstrumental : Lyrics

        /** The service wouldn't answer, or was too slow: worth saying rather than claiming none. */
        data object Unavailable : Lyrics
    }

    /**
     * What there is to show for [metadata]'s song: YouTube Music's own words, which come from the
     * labels' lyrics services and are timed for the song as released, beside LRCLIB's. A song from
     * Japan, say, is often on LRCLIB under its own names, not the ones in Latin letters a music app
     * shows, so those are asked for too, and NetEase, which has many more such songs, last. Words
     * found anywhere win; otherwise "none" from any of them is believed over one that wouldn't answer.
     */
    suspend fun lyricsOf(metadata: MusicMetadata, timeoutMs: Long = TIMEOUT_MS): Lyrics =
        firstLook(metadata, timeoutMs).let { first -> if (first.final) first.lyrics else retimed(metadata, first.lyrics, timeoutMs) }

    /** What [firstLook] found, whether it still needs timing, and whether it came from the offline fallback. */
    data class FirstLook(val lyrics: Lyrics, val final: Boolean, val fallback: Boolean = false)

    /**
     * [lyricsOf] in two steps, so the words can show as soon as they're found: first what's kept, or
     * found, then [retimed], which may take a while longer.
     */
    suspend fun firstLook(metadata: MusicMetadata, timeoutMs: Long = TIMEOUT_MS): FirstLook {
        // Only a song has words, and without an artist there's nothing to check an answer against.
        if (metadata.type != ItemType.TRACK || metadata.artist.isBlank() || metadata.title.isBlank()) return FirstLook(Lyrics.None, final = true)
        val saved = savedLook(metadata)
        // Kept for this very recording, since its length is in the key, so even words timed for another take are the best found for it.
        return saved.current?.let { (words, provisional) -> FirstLook(asKept(words, metadata), final = !provisional) }
            ?: lookForNewWords(metadata, timeoutMs, saved)
    }

    /** The services may have better words now. An older sheet is still useful when they have none. */
    private suspend fun lookForNewWords(metadata: MusicMetadata, timeoutMs: Long, saved: SavedLook): FirstLook {
        // Kept under a version before, NetEase's words are checked again: for its credits, and for letters it lost. Others still do.
        val previous = saved.earlier
        val checkCredit = saved.netEaseEarlier
        previous?.takeUnless { checkCredit }?.let { (words, provisional) -> return FirstLook(asKept(words, metadata), final = !provisional) }
        val lookup = Answers()
        val tie = ArtistTie(metadata, lookup)
        // Look up the names in the title with whatever time is left. If that runs out of time, keep what was found before it.
        var before = Best(Lyrics.Unavailable)
        val inTime = withTimeoutOrNull(totalTimeoutMs) {
            withContext(lookup + matching) {
                before = best(metadata, timeoutMs, tie).orOriginal(metadata, timeoutMs, tie)
                val answer = before.orEmbeddedCredit(metadata, timeoutMs)
                // A title may still name a singer. Only ask for albums once all the searches for words have missed.
                if (saved.fillingMiss(answer.lyrics) != Lyrics.None || saidInstrumental(metadata, Lyrics.None, lookup) != Lyrics.None) return@withContext answer
                val artist = tie.albumArtist()
                if (artist != null && wordlessAlbums(artist, timeoutMs)) return@withContext Best(Lyrics.LikelyInstrumental)
                verifiedCredit(metadata, timeoutMs, lookup)?.let(::Best) ?: answer
            }
        }
        val picked = inTime ?: before
        val available = saved.fillingMiss(lookup.known(picked.lyrics, metadata, late = inTime == null))
        val clean = (available as? Lyrics.Found)?.let { words -> withContext(matching) { cleaned(words, metadata, lookup.copies.toList()) } }
        // When all there was is a note on how it's sung, "(x2)", nothing is left.
        val found = if (clean?.words?.isBlank() == true) Lyrics.None else clean ?: available
        if (found == Lyrics.Unavailable) keptUnderName(metadata)?.let { return FirstLook(asKept(it, metadata), final = true, fallback = true) }
        // Once this recording is confirmed instrumental, none of NetEase's old lyrics for it may return offline, under any
        // version kept before: the one before the initials upgrade too, though NetEase's words there aren't checked again.
        if (found == Lyrics.Instrumental) discardNetEase(metadata)
        return settled(metadata, found, picked.own, lookup)
    }

    /** [netEaseEarlier]: whether NetEase's words were kept under a version before its checks, shown or not, so they're checked again. */
    private class SavedLook(
        val current: Pair<Lyrics.Found, Boolean>?,
        val earlier: Pair<Lyrics.Found, Boolean>?,
        val netEaseEarlier: Boolean = earlier?.first?.source?.startsWith(NETEASE) == true,
        private val beforeUpgrade: Lyrics.Found? = null
    ) {
        fun fillingMiss(answer: Lyrics): Lyrics = if (answer == Lyrics.None) beforeUpgrade ?: answer else answer
    }

    private suspend fun savedLook(metadata: MusicMetadata): SavedLook {
        val version = cacheVersion(metadata)
        val current = keptAt(metadata, version)
        if (current != null) return SavedLook(current, null)
        // The service can be the only side that named a guest. The cached sheet has no artist to
        // check, so look up the credit again. Keep that recording first in the offline fallback.
        if (beforeGuestCheck.any { keptAt(metadata, it) != null }) return SavedLook(null, null)
        val earlier = keptEarlier(metadata)
        val sheet = earlier?.first
        // Versions 17 to 19 can also hold a partial match or split band credit from another site.
        // Short credits could never match part of a name. Keep YouTube Music and the upgrades below.
        val recheck = SongNames.couldMatchPart(SongNames.withGuests(metadata.artist, metadata.title)) || SongNames.bandName(metadata.artist) != null
        if (sheet != null && sheet.source != YOUTUBE_MUSIC && recheck) return SavedLook(null, null)
        if (version != INITIALS_CACHE_VERSION && version != LEAD_ARTIST_CACHE_VERSION) return SavedLook(null, earlier)
        val prior = keptAt(metadata, CACHE_VERSION)
        // Keep existing sheets that might have corrections. Plain words are still useful if a new search has none.
        // NetEase's words from before its checks aren't among them: main's recheck drops them when the services have none.
        val unchecked = sheet?.source?.startsWith(NETEASE) == true
        val fallback = if (prior != null) prior.first else sheet?.takeUnless { unchecked }
        return SavedLook(prior?.takeIf { keptBeforeUpgrade(version, it.first, metadata) },
            earlier?.takeIf { keptBeforeUpgrade(version, it.first, metadata) }, unchecked, fallback)
    }

    /** Whether a sheet kept before [version] is already good enough to skip the upgrade lookup. */
    private fun keptBeforeUpgrade(version: Int, words: Lyrics.Found, metadata: MusicMetadata): Boolean =
        if (version == LEAD_ARTIST_CACHE_VERSION) timing(words) >= WELL_TIMED && fits(words, metadata) else words.lines.isNotEmpty()

    private suspend fun keptAt(metadata: MusicMetadata, version: Int) = cached(metadata, version)?.let { fromCache(it, metadata) }

    private suspend fun cached(metadata: MusicMetadata, version: Int): String? =
        cacheKeys(metadata, version).firstNotNullOfOrNull { cache?.get(it) }

    /** The sheet v2.29.2 showed for this recording, only if the same lines have just gained their accents. */
    suspend fun beforeAccents(song: MusicMetadata, lines: List<LyricLine>): String? {
        val version = beforeNetEaseLetters(song)
        val kept = cacheKeys(song, version).firstNotNullOfOrNull { cache?.peek(it) } ?: return null
        return withContext(matching) {
            val old = fromCache(kept)?.first ?: return@withContext null
            if (old.source != NETEASE || !old.timesItsOwn || old.lines.size != lines.size) return@withContext null
            val same = old.lines.indices.all { i ->
                val line = lines[i]
                line.timeMs == old.lines[i].timeMs && line.text.wasSpelled(old.lines[i].text)
            }
            if (same) wordsFingerprint(old.lines) else null
        }
    }

    /** The words kept for [metadata]'s recording under the newest version before this one that has them, and whether they're still to be timed. */
    private suspend fun keptEarlier(metadata: MusicMetadata) =
        keptBefore(metadata).firstNotNullOfOrNull { version -> cached(metadata, version) }?.let { fromCache(it, metadata) }

    /** Drops NetEase's words kept for [metadata]'s recording under every version still read; another site's stay. */
    private suspend fun discardNetEase(metadata: MusicMetadata) {
        val cache = cache ?: return
        for (key in keptVersions.flatMap { cacheKeys(metadata, it) }) {
            val kept = cache.get(key) ?: continue
            if (fromCache(kept)?.first?.source?.startsWith(NETEASE) == true) cache.discard(key, kept)
        }
    }

    /** [found], as the first look gives it: kept, and final when they're the recording's own words. */
    private suspend fun settled(metadata: MusicMetadata, found: Lyrics, own: Boolean, lookup: Answers): FirstLook {
        val said = if (own) found else saidInstrumental(metadata, found, lookup)
        // Kept at once, so the song shown again soon, or offline, needs no lookup; still to be timed better,
        // unless they're the recording's own, which no copy found elsewhere times better.
        cache?.let { cache ->
            toCache(said, provisional = !own)?.let { cache.put(cacheKey(metadata), it) }
            cache.save()
        }
        return FirstLook(asJapanWrites(said), final = own)
    }

    /**
     * [found], as LRCLIB's marks, the title, or the store's wordless genre for untimed-only words say no one sings in
     * the recording: its words marked so, or with none, likely an instrumental, which a voice heard says is sung after
     * all. Not a cover's words, from the song it covers, nor a track's to sing along to, which show the song's words as
     * they always did (Issue #921, Issue #922).
     */
    private fun saidInstrumental(metadata: MusicMetadata, found: Lyrics, lookup: Answers): Lyrics {
        val said = lookup.marks(metadata.title) || SongNames.saysInstrumental(metadata.title, metadata.artist) ||
            isWordlessUntimed(found, lookup)
        if (!said || SongNames.sungAlong(metadata.title, metadata.artist) ||
            metadata.instrumentalAlbum?.let { SongNames.sungAlong(it, "") } == true) return found
        return when {
            found is Lyrics.Found -> if (found.ofTheOriginal) found else found.copy(markedInstrumental = true)
            found == Lyrics.None || found == Lyrics.Instrumental -> Lyrics.LikelyInstrumental
            else -> found
        }
    }

    /** Untimed words of a recording the store files in [WORDLESS_GENRES] wait for a voice check (Issue #921). */
    private fun isWordlessUntimed(found: Lyrics, lookup: Answers): Boolean =
        found is Lyrics.Found && found.lines.isEmpty() && lookup.wordless

    /**
     * With nothing reachable, e.g. offline, the newest words kept for another recording of the song: a
     * song kept offline, played from an app that names its recording otherwise, still has its words.
     */
    private suspend fun keptUnderName(metadata: MusicMetadata): Lyrics.Found? {
        val names = cachedNames(metadata)
        val candidates = cache?.entries().orEmpty().filter { (key) ->
            key.isCachedUnder(names) && RecordingKey.sameInstrumentalAlbum(key, metadata)
        }.mapNotNull { (key, kept) -> fromCache(kept, metadata)?.let { (words) -> key to words } }
        // The very recording's own words come first, kept under an older cache version or not, and then those of any as long,
        // which another app may name otherwise: the ones that can follow the song first, of them the nearest to its length, and the
        // newest of those as near.
        val recording = RecordingKey.everyOfWords(metadata)
        val (key, words) = candidates.lastOrNull { (key) -> key.substringAfter('\u0000') in recording }
            ?: candidates.asReversed().mapNotNull { entry -> gapToKept(metadata, entry.first, entry.second)?.let { it to entry } }
                .minWithOrNull(compareBy({ (_, entry) -> entry.second.lines.isEmpty() || !fits(entry.second, metadata) }, { it.first }))?.second
            ?: candidates.lastOrNull() ?: return null
        if (key.substringAfter('\u0000') in recording) return words
        // A different recording can lend its words. Its instrumental votes apply to that recording, unless both are
        // on the one instrumental album: then the mark is the album's, whatever each app says the length is.
        val marked = metadata.instrumentalAlbum != null || SongNames.saysInstrumental(metadata.title, metadata.artist)
        // Nor do its times, unless it's as long: where the words don't say how long theirs is, its app did, and with no telling
        // they're only read.
        val length = words.lengthMs ?: RecordingKey.lengthIn(key)
        return words.copy(
            markedInstrumental = words.markedInstrumental && marked, lengthMs = length,
            lines = if (length != null && metadata.lengthMs != null) words.lines else emptyList()
        )
    }

    /** How far [words] kept under [key] say their recording is from being as long as [song]'s, or null when they're another's or don't say. */
    private fun gapToKept(song: MusicMetadata, key: String, words: Lyrics.Found): Long? {
        val length = words.lengthMs ?: RecordingKey.lengthIn(key) ?: return null
        return song.lengthMs?.let { abs(length - it) }?.takeIf { it <= SAME_LENGTH_MS }
    }

    /** The sheets on the phone for [song]. The reading cache keys use the whole sheet as shown, timed or plain. */
    suspend fun cachedLineSets(song: MusicMetadata): List<List<String>> {
        val names = cachedNames(song, FIRST_SUNG_LYRICS_CACHE..LEAD_ARTIST_CACHE_VERSION)
        return cache?.entries().orEmpty().flatMap { (key, json) ->
            if (!key.isCachedUnder(names)) return@flatMap emptyList()
            val found = fromCache(json)?.first ?: return@flatMap emptyList()
            if (!cachedLengthFits(found, key, song.lengthMs)) return@flatMap emptyList()
            // The old app may have shown the words before it started writing China's kanji as Japan does.
            listOf(found, asJapanWrites(found)).flatMap { words -> listOf(words.lines.map { it.text }, words.words.lines()) }
                .filter { lines -> lines.isNotEmpty() }
        }.distinct()
    }

    private fun cachedLengthFits(words: Lyrics.Found, key: String, wanted: Long?): Boolean {
        // A card keeps the lyric sheet's length when it has one, not the app's length in the key.
        val kept = words.lengthMs ?: RecordingKey.lengthIn(key)
        return sameLength(wanted, kept)
    }

    /** Whether two lengths can be one recording's: they are when either is unknown. */
    private fun sameLength(one: Long?, other: Long?) = one == null || other == null || abs(one - other) <= SAME_RECORDING_LENGTH_MS

    private fun cachedNames(
        metadata: MusicMetadata,
        versions: Iterable<Int> = keptVersions
    ): List<String> {
        val names = listOf(RecordingKey.nameOfWords(metadata)) + RecordingKey.everyOfWords(metadata)
        return versions.flatMap { version -> names.map { "$version\u0000$it" } }
    }

    private fun String.isCachedUnder(names: List<String>) = names.any { name -> this == name || startsWith("$name\u0000") }

    /**
     * [found], timed as a well-timed copy of the song times them when they're timed badly or not at
     * all and there's one, and kept so.
     */
    suspend fun retimed(metadata: MusicMetadata, found: Lyrics, timeoutMs: Long = TIMEOUT_MS): Lyrics {
        val answer = if (found is Lyrics.Found) {
            timedByInitials(metadata, timedBetter(metadata, found, timeoutMs).copy(markedInstrumental = found.markedInstrumental), timeoutMs)
        } else {
            found
        }
        keep(metadata, answer)
        return asJapanWrites(answer)
    }

    /**
     * [found], kept for [metadata] for good, timed as they are: words put in time by hand keep the lines
     * that timing is saved for, not the ones [retimed] found meanwhile.
     */
    suspend fun keep(metadata: MusicMetadata, found: Lyrics) {
        cache?.let { cache ->
            toCache(found, provisional = (found as? Lyrics.Found)?.retryTiming == true)?.let { cache.put(cacheKey(metadata), it) }
            cache.save()
        }
    }

    /** [words], timed as a well-timed copy of the song times them, when there's one in time. */
    private suspend fun timedBetter(metadata: MusicMetadata, words: Lyrics.Found, timeoutMs: Long): Lyrics.Found =
        withTimeoutOrNull(BORROW_TIMEOUT_MS) { withContext(matching) { timedWell(metadata, words, timeoutMs) } } ?: words

    /**
     * [found] as it would be shown now. A sheet kept when a mark such as "[Instrumental]" was still
     * taken for words, and that mark is all it holds, is an instrumental: looking it up again can't
     * say more, and a blank sheet would show nothing. One with only credits has none.
     */
    private fun asKept(found: Lyrics.Found, song: MusicMetadata): Lyrics {
        val clean = asJapanWrites(cleaned(found, song))
        val blank = clean.words.isBlank() && clean.lines.all { it.text.isBlank() }
        return if (!blank) clean else if (found.words.lineSequence().any(::isInstrumentalMark)) Lyrics.Instrumental else Lyrics.None
    }

    /**
     * Words in Japanese as Japan writes them, as NetEase, a Chinese site, often has them written
     * China's way: see [Readings.asJapanWrites].
     */
    private fun asJapanWrites(found: Lyrics): Lyrics = (found as? Lyrics.Found)?.let(::asJapanWrites) ?: found

    private fun asJapanWrites(found: Lyrics.Found): Lyrics.Found {
        if (Readings.scriptOf(found.words.lines()) != Script.JAPANESE) return found
        return found.copy(
            words = found.words.lines().joinToString("\n", transform = Readings::asJapanWrites),
            lines = found.lines.map { line ->
                // The comma left off a line is left off its last word.
                val words = line.words.map { it.copy(text = Readings.inJapansKanji(it.text)) }.toMutableList()
                val last = words.indexOfLast { it.text.isNotBlank() }
                if (last >= 0) words[last] = words[last].copy(text = Readings.asJapanWrites(words[last].text))
                line.copy(text = Readings.asJapanWrites(line.text), words = words)
            }
        )
    }

    /**
     * The song, whatever the case or spacing of its name. Words kept by versions that didn't ask
     * YouTube Music or check timings may be worse than what's there now, so they're asked for again.
     */
    private fun cacheKey(metadata: MusicMetadata) = cacheKeys(metadata, cacheVersion(metadata)).first()

    /** Every key its words may be kept under, the one for now first. */
    private fun cacheKeys(metadata: MusicMetadata, version: Int) = RecordingKey.everyOfWords(metadata).map { "$version\u0000$it" }

    /**
     * [found] timed as a well-timed copy of the song on LRCLIB times the same words, which may be
     * written otherwise there, e.g. in romaji; nothing when there's none, or it needs none.
     *
     * A copy under the song's own name and as long is the song, and times words timed badly or not at all. A
     * song named with more, "Song (2018 Remix) (2024 Remaster)", is often only there under its bare
     * name, where a copy may be another take of it, so such copies count only when about as long as
     * the song. They time badly timed words they agree with roughly, and they even retime words
     * that seem well timed when two of them agree with each other and not with those: such words,
     * from a place that names recordings loosely, are timed for another take.
     */
    private suspend fun timedWell(metadata: MusicMetadata, found: Lyrics.Found, timeoutMs: Long): Lyrics.Found? {
        val wellTimed = timing(found) >= WELL_TIMED
        val bare = SongNames.bareTitle(metadata.title).takeIf { it != metadata.title }
        if (wellTimed && bare == null) return null
        val rough = found.lines.filter { it.text.isNotBlank() }
        // Each line written as shown, spaces and all, so what's worked out for it stays with it once it's timed (Issue #1578).
        val lines = rough.map { it.text }.ifEmpty { found.words.lines().filter(String::isNotBlank) }
        val sounds = soundsOf(lines)
        // Another take's times can run past the end of this one, which then has no line to follow.
        val length = metadata.lengthMs ?: metadata.heardLengthMs ?: found.lengthMs
        suspend fun timedAs(copy: Answer): List<LyricLine>? {
            val other = copy.synced().filter { it.text.isNotBlank() }
            if (other.isEmpty() || SyncedLyrics.rushed(other)) return null
            return BorrowedTimings.retime(lines, sounds, other, soundsOf(other.map { it.text }))?.takeIf { endIn(it, length) }
        }
        if (!wellTimed) {
            copiesAsLong(metadata, found, timeoutMs).firstNotNullOfOrNull { copy -> timedAs(copy)?.let { borrowing(found, it, copy.lengthMs()) } }?.let { return it }
        }
        if (bare == null || rough.isEmpty()) return null
        val timings = TimingEvidence.independent(takesNamed(metadata, bare, timeoutMs).mapNotNull { timedAs(it) })
        return betterTiming(rough, wellTimed, timings)?.let { borrowing(found, it) }
    }

    /** Which of [timings], other takes' of the same words, times [rough] better than it's timed; none when none does. */
    private fun betterTiming(rough: List<LyricLine>, wellTimed: Boolean, timings: List<List<LyricLine>>): List<LyricLine>? {
        if (!wellTimed) return timings.firstOrNull { BorrowedTimings.agrees(rough, it) }
        // Well timed, the words are kept unless two copies agree with each other, and neither with them.
        val agreed = timings.firstOrNull { one -> timings.count { BorrowedTimings.agrees(one, it, CLOSE_MS) } >= 2 }
        return agreed?.takeUnless { BorrowedTimings.agrees(rough, it, CLOSE_MS * 2) }
    }

    /** LRCLIB's copies of [metadata]'s song under its own name that are as long as it and as the recording [found] is of, where each says. */
    private suspend fun copiesAsLong(metadata: MusicMetadata, found: Lyrics.Found, timeoutMs: Long): List<Answer> {
        val lengths = listOf(metadata.lengthMs ?: metadata.heardLengthMs, found.lengthMs)
        return copiesNamed(metadata, metadata.title, timeoutMs).filter { copy -> lengths.all { sameLength(it, copy.lengthMs()) } }
    }

    /**
     * LRCLIB's copies of [metadata]'s song under its [bare] name that may be the same take: about as long
     * as the song, where it or else a store says how long it is, and one for each timing.
     */
    private suspend fun takesNamed(metadata: MusicMetadata, bare: String, timeoutMs: Long): List<Answer> {
        val lengthMs = metadata.lengthMs ?: metadata.heardLengthMs ?: withTimeoutOrNull(timeoutMs) { inStore(metadata) }?.lengthMs
        return copiesNamed(metadata, bare, timeoutMs)
            .filter { copy -> lengthMs == null || copy.lengthMs()?.let { abs(it - lengthMs) <= SAME_TAKE_LENGTH_MS } != false }
            .distinctBy { copy -> copy.synced().filter { it.text.isNotBlank() }.map { it.timeMs } }
    }

    /** [found]'s words with [lines], LRCLIB's timing for them, a recording's of [lengthMs] when it's to be held to it. */
    private fun borrowing(found: Lyrics.Found, lines: List<LyricLine>, lengthMs: Long? = null) =
        Lyrics.Found(found.words, lines, lengthMs, "${found.source}$TIMED_BY$LRCLIB", timesBorrowed = true)

    /** LRCLIB's copies of [metadata]'s song under [title]; none when it won't answer. */
    private suspend fun copiesNamed(metadata: MusicMetadata, title: String, timeoutMs: Long): List<Answer> {
        val named = metadata.copy(title = title)
        val answers = withTimeoutOrNull(timeoutMs) {
            answeredOr(null) { answersFor(named) }
        }
        return answers.orEmpty().filter { it.isExact(named) || it.belongsTo(named) }
    }

    /** Each line as the letters it's said with: words in Japanese, Chinese or Korean written out in Latin ones. */
    private suspend fun soundsOf(lines: List<String>): List<String> = withContext(matching) {
        val script = Readings.scriptOf(lines)
        (if (script == null) lines else Readings.of(lines, script).map { it.romanized }).map(BorrowedTimings::sound)
    }


    /**
     * YouTube Music's words and those from everywhere else, asked for at once; the better of them.
     * YouTube Music only adds words: it not having them doesn't mean the song has none.
     */
    private suspend fun best(metadata: MusicMetadata, timeoutMs: Long, tie: ArtistTie): Best = coroutineScope {
        val official = async { fromYouTubeMusic(metadata, timeoutMs)?.seen() }
        // Words timed word by word beat any timed a line at a time, and only NetEase has them.
        val byWord = async { (fromNetEase(metadata, null, timeoutMs).seen() as? Lyrics.Found)?.takeIf { timing(it) == WORD_TIMED } }
        val elsewhere = async { anywhere(metadata, timeoutMs, recording = tie) }
        val own = official.await()
        // Other copies cannot improve this recording's own times. Only capitalized words need
        // their case evidence before those copies are cancelled.
        if (own != null && isTimedForThisVideo(own, metadata)) {
            finishCaseEvidence(own, timeoutMs, { elsewhere.await(); byWord.await() }) { byWord.cancel(); elsewhere.cancel() }
            return@coroutineScope Best(own, own = true)
        }
        val rest = elsewhere.await()
        val found = pickBestBase(own, rest, metadata)
        val word = byWord.await() ?: return@coroutineScope Best(found)
        // Another take's words, timed word by word, don't beat this one's, timed a line at a time.
        if (found is Lyrics.Found && fits(found, metadata) && !fits(word, metadata)) return@coroutineScope Best(found)
        Best(if (found is Lyrics.Found) rushedTimedAs(word, found) else word)
    }

    /** Whether [own] has the times of the very recording that plays, and doesn't go on past its end. */
    private fun isTimedForThisVideo(own: Lyrics.Found, metadata: MusicMetadata): Boolean =
        RecordingKey.youTubeId(metadata) != null && isTimedForThisTake(own, metadata)

    private fun isTimedForThisTake(own: Lyrics.Found, metadata: MusicMetadata): Boolean = timing(own) >= WELL_TIMED && fits(own, metadata)

    private suspend fun finishCaseEvidence(
        own: Lyrics.Found, timeoutMs: Long, awaitCopies: suspend () -> Unit, cancelCopies: () -> Unit
    ) {
        if (needsSentenceCase(own.words)) {
            // Keep this recording's times, but let the copies already requested supply names: what they found isn't used here.
            withTimeoutOrNull(timeoutMs) { awaitCopies() }
        }
        cancelCopies()
    }

    private fun pickBestBase(own: Lyrics.Found?, rest: Lyrics, metadata: MusicMetadata): Lyrics {
        // YouTube Music's words for another edit of the song, found by its name, give way to words
        // timed as well for this one.
        if (own == null || isBetterTake(own, rest, metadata)) return rest
        return if (isOnlyThisTakes(own, rest, metadata)) own else better(own, rest)
    }

    /** Whether [own] is timed well for this take, so that [rest], however well it's timed, is no better when it's another's. */
    private fun isOnlyThisTakes(own: Lyrics.Found, rest: Lyrics, metadata: MusicMetadata): Boolean =
        rest is Lyrics.Found && !fits(rest, metadata) && isTimedForThisTake(own, metadata)

    private fun isBetterTake(own: Lyrics.Found, rest: Lyrics, metadata: MusicMetadata): Boolean {
        if (fits(own, metadata) || rest !is Lyrics.Found || rest.lengthMs == null) return false
        return fits(rest, metadata) && timing(rest) >= timing(own)
    }

    /**
     * [word]'s lines with those that go by faster than anyone sings them put back where [other], the
     * same words timed another way, has them, as far from its other lines. Whoever timed them word by
     * word fell behind and hurried to catch up, as NetEase's Expresso Love opens, 5 s late; a quick line
     * that's no later there than the rest was only sung quickly. Its words spread out up to the next line.
     */
    private fun rushedTimedAs(word: Lyrics.Found, other: Lyrics.Found): Lyrics.Found {
        val same = BorrowedTimings.sameLines(word.lines, other.lines)
        if (same.size < MIN_SAME_LINES || timedApart(word, other)) return word
        val gap = same.map { (ours, theirs) -> theirs.timeMs - ours.timeMs }.sorted()[same.size / 2]
        val back = same.filter { (ours, theirs) -> rushed(ours) && ours.timeMs - theirs.timeMs + gap > JUMP_MS }.associate { (ours, theirs) -> ours to theirs.timeMs - gap }
        val lines = word.lines.mapIndexed { index, line ->
            val at = back[line]
            val end = line.endMs
            if (at == null || end == null) return@mapIndexed line
            val until = minOf(end, word.lines.getOrNull(index + 1)?.let { back[it] ?: it.timeMs } ?: end)
            line.copy(timeMs = at, endMs = until, words = line.words.map { it.copy(timeMs = at + (it.timeMs - line.timeMs) * (until - at) / (end - line.timeMs).coerceAtLeast(1)) })
        }
        // Put back past the line before, the sheets aren't telling the same story.
        return if (TimingEvidence.usable(lines)) word.copy(lines = lines, timesBorrowed = lines != word.lines) else word
    }

    /** Whether [line] goes by faster than anyone sings it, by the words it's timed with. */
    private fun rushed(line: LyricLine): Boolean =
        line.words.isNotEmpty() && line.endMs != null && line.endMs - line.timeMs < RUSHED_MS_A_WORD * line.words.size

    /** These words, kept for a song in capitals to take its names from, as they've been fetched anyway. */
    private suspend fun <T : Lyrics> T.seen(): T = also { if (it is Lyrics.Found) currentCoroutineContext()[Answers]?.keep(it) }

    /** With no words of its own for a cover, the words of the song it covers. */
    private suspend fun Best.orOriginal(metadata: MusicMetadata, timeoutMs: Long, tie: ArtistTie): Best =
        if (lyrics is Lyrics.None || lyrics is Lyrics.Instrumental || lyrics is Lyrics.LikelyInstrumental) original(metadata, timeoutMs, tie)?.let(::Best) ?: this else this

    /** A video title or a player's artist field can name both the song and the singer. */
    private suspend fun Best.orEmbeddedCredit(metadata: MusicMetadata, timeoutMs: Long): Best {
        if (lyrics !is Lyrics.None) return this
        if (RecordingKey.localFile(metadata)) LabelTitles.videoFileNames(metadata.title)?.let { (artist, title) ->
            val named = metadata.copy(title = title, artist = artist)
            return fullCredit(named, timeoutMs)?.let(::Best) ?: this
        }
        val names = withTimeoutOrNull(timeoutMs) { namedInTitle(metadata) }
        val found = names?.let { anywhere(it, timeoutMs) as? Lyrics.Found }
            ?: labelSong(metadata, timeoutMs)
            ?: afterRepeatedTitle(metadata, timeoutMs)
        return found?.let(::Best) ?: this
    }

    /** A dash can belong to the artist. Try "Song - Singer" only after the full credit failed. */
    private suspend fun afterRepeatedTitle(metadata: MusicMetadata, timeoutMs: Long): Lyrics.Found? {
        val credit = MetadataParsers.creditedSong(metadata.artist) ?: return null
        if (credit.title != metadata.title || !namesSinger(credit.artist)) return null
        return anywhere(metadata.copy(artist = credit.artist), timeoutMs) as? Lyrics.Found
    }

    private fun namesSinger(artist: String) =
        !artist.equals("Topic", ignoreCase = true) && !MetadataParsers.noArtist(artist) && SongNames.artists(artist).isNotEmpty()

    /** Store-verified credits for one recording, with the store's track length. */
    private class VerifiedTrack(val songs: List<MusicMetadata>, val lengthMs: Long)

    /** When both player fields need reinterpreting, require evidence independent of the proposed credit. */
    private suspend fun verifiedCredit(metadata: MusicMetadata, timeoutMs: Long, lookup: Answers): Lyrics.Found? {
        val track = withTimeoutOrNull(timeoutMs) {
            answeredOr(null) { soundtrack(metadata, lookup) ?: translatedMaster(metadata, lookup) }
        } ?: return lyricInTitle(metadata, timeoutMs)
        var fallback: Lyrics.Found? = null
        for (song in track.songs) {
            val found = verifiedWords(song, timeoutMs) { it.asLongAs(track.lengthMs) == true && it.timedFor(metadata.lengthMs) } ?: continue
            fallback = if (fallback == null) found else betterNamed(fallback, found, metadata)
            // The time can run out while the other names are asked for.
            lookup.keep(fallback)
            if (romanizedScript(fallback.words) == null && timing(fallback) >= WELL_TIMED) return fallback
        }
        return fallback
    }

    /** Some players put a sung line in the title. Only a complete line can confirm the song in the artist field. */
    private suspend fun lyricInTitle(metadata: MusicMetadata, timeoutMs: Long): Lyrics.Found? {
        val credit = MetadataParsers.creditedSong(metadata.artist) ?: return null
        val line = metadata.title.trim()
        if (line.codePoints().filter(Character::isLetter).count() < MIN_LINE_LETTERS || line.split(whitespace).size < MIN_LINE_WORDS) return null
        if (SongNames.same(line, credit.title) || SongNames.same(line, credit.artist)) return null
        if (!namesSinger(credit.artist)) return null
        return verifiedWords(credit.copy(lengthMs = metadata.lengthMs), timeoutMs) { words ->
            words.timedFor(metadata.lengthMs) && words.words.lineSequence().any { it.trim() == line } &&
                (words.lines.isEmpty() || words.lines.any { it.text.trim() == line })
        }
    }

    private suspend fun verifiedWords(song: MusicMetadata, timeoutMs: Long, accepts: (Lyrics.Found) -> Boolean): Lyrics.Found? =
        fromYouTubeMusic(song, timeoutMs, verifyCredit = true)?.takeIf(accepts) ?: fullCredit(song, timeoutMs)?.takeIf(accepts)

    /** Only LRCLIB answers naming both fields in full may lend words to a reconstructed credit. */
    private suspend fun fullCredit(named: MusicMetadata, timeoutMs: Long): Lyrics.Found? = withTimeoutOrNull(timeoutMs) {
        answeredOr(null) {
            val matching = answersFor(named).orEmpty().filter { it.isFullCredit(named) }
            wordsOf(matching, named) { null } as? Lyrics.Found
        }
    }

    /** Search only YouTube Music. If it didn't answer, show the plain words and try timing again next time. */
    private suspend fun timedByInitials(metadata: MusicMetadata, plain: Lyrics.Found, timeoutMs: Long): Lyrics.Found {
        if (plain.lines.isNotEmpty() || plain.ofTheOriginal) return plain
        val title = localInitials(metadata) ?: return plain
        // Without the recording's length, a take of another length could lend times that are off: none are borrowed.
        val playingMs = metadata.lengthMs ?: metadata.heardLengthMs ?: return plain
        val retry = plain.copy(retryTiming = true)
        return withTimeoutOrNull(timeoutMs) {
            try {
                val body = YouTubeMusicApi.body().put("query", "$title ${metadata.artist}").put("params", YouTubeMusicApi.SONGS)
                val id = YouTubeMusicApi.initialVideo(JSONObject(post(YouTubeMusicApi.SEARCH_URL, body)), title, metadata.artist)
                withMatchingTimes(plain, id?.let { lyricsForVideo(it) }, playingMs)
            } catch (failure: ServiceApis.ServiceException) {
                // Reopening the same file won't change a rejected query or a missing video. Keep trying after outages.
                when (failure.code) {
                    400, 404, 410, 422 -> plain
                    else -> retry
                }
            } catch (_: IOException) {
                retry
            } catch (_: JSONException) {
                // An answer that isn't what it should be won't be next time either: a miss, so the plain words are kept for good.
                plain
            }
        } ?: retry
    }

    private fun withMatchingTimes(plain: Lyrics.Found, timed: Lyrics.Found?, playingMs: Long): Lyrics.Found {
        if (timed == null || timed.lengthMs == null) return plain
        if (!timed.timedFor(playingMs) || timing(timed) < WELL_TIMED || !TimingEvidence.usable(timed.lines, timed.lengthMs)) return plain
        val lines = BorrowedTimings.matchingLines(plain.words.lines(), timed.lines) ?: return plain
        return plain.copy(lines = lines, lengthMs = timed.lengthMs, source = "${plain.source}$TIMED_BY$YOUTUBE_MUSIC", timesBorrowed = true)
    }

    /**
     * The words of the song a label's title names first, without what it says of the upload, "Film: Song Full Song |
     * Singers", see [LabelTitles.song], on YouTube Music, where the reports' film songs had theirs and nothing else had
     * any (Issue #1325). Asked by the player's artist first, a singer or the channel that uploads it, then by the title's
     * other parts in turn, until one has words: a film's name may be credited with another take. A part that is the
     * player's artist, in any case, accents or punctuation, isn't asked twice; one that holds more names than it, or
     * another name with it, "Singer (feat. Other)", is. A channel costs one lookup: the one report whose title names
     * the player's artist names its channel, which had no take of its own. A player's artist or a part with no letter
     * or digit names no one, and asked under it, another artist's song of the same name could be taken: it isn't asked.
     */
    private suspend fun labelSong(metadata: MusicMetadata, timeoutMs: Long): Lyrics.Found? {
        val parts = LabelTitles.parts(metadata.title)
        val song = LabelTitles.song(parts) ?: return null
        val named = { name: String -> SongNames.artists(name).isNotEmpty() }
        val player = listOf(metadata.artist).filter(named)
        val others = parts.drop(1).filter { part -> named(part) && player.none { SongNames.normalize(part) == SongNames.normalize(it) } }
        val artists = player + others.take(MAX_LABEL_CREDITS)
        return artists.firstNotNullOfOrNull { artist -> fromYouTubeMusic(metadata.copy(title = song, artist = artist, url = null, recordingId = null), timeoutMs) }
    }

    /**
     * The song and artist [metadata]'s title names, as LRCLIB has them: the whole title as one of its
     * artists' names then one of their songs, or the other way around, or, for a title in parts apart by
     * bars, its first part and another, one the song and the other the artist. Null when none is, or the
     * title is one word.
     */
    private suspend fun namedInTitle(metadata: MusicMetadata): MusicMetadata? {
        val parts = LabelTitles.parts(metadata.title)
        // A title of one word can't name both an artist and a song, so LRCLIB isn't asked again for it. One in parts has the bars' spaces.
        if (metadata.title.trim().split(whitespace).size < 2) return null
        val asks = if (parts.size > 1) parts.drop(1).take(MAX_TITLE_PARTS).map { listOf(parts.first(), it) } else listOf(listOf(metadata.title))
        for (ask in asks) {
            val answers = answeredOr(null) { answersFor(ask.joinToString(" ")) } ?: return null
            // "Love Song (Live)" can also read as "Love Song" by Live. A version tag is not an artist credit.
            val bare = SongNames.bareTitle(metadata.title)
            val version = bare != metadata.title && SongNames.isRecordingLabel(metadata.title.trim().removePrefix(bare))
            answers.firstOrNull { it.namedBy(ask) && !(version && SongNames.same(bare, it.title)) }
                ?.let { return metadata.copy(title = it.title, artist = it.artist, url = null, recordingId = null) }
        }
        return null
    }

    /**
     * The words of the song [cover] covers, by its first singer: timed only when that recording is as
     * long as this one, as a cover is sung in its own time.
     */
    private suspend fun original(cover: MusicMetadata, timeoutMs: Long, tie: ArtistTie): Lyrics.Found? {
        val artist = coveredArtist(cover, tie) ?: return null
        val title = SongNames.coverOf(cover.title)?.title ?: cover.title
        tie.lookup.isForTheCover(cover)
        val found = anywhere(cover.copy(title = title, artist = artist, url = null, recordingId = null), timeoutMs) as? Lyrics.Found
        tie.lookup.isForTheCover(null)
        return found?.let { ofTheOriginal(it, cover) }
    }

    /**
     * Who first sang the song [cover] covers: named in its title, or the first singer of a song of
     * its name. A title that doesn't say it's a cover, as Marc Strain's "Smalltown Boy", may be the
     * singer's own song of a famous name, as Haley Reinhart's "Creep" is next to Stone Temple
     * Pilots': it's a cover only when that singer is far ahead and Apple credits their song to a
     * writer of this one. One that says it is takes either: covers of a famous song can come close
     * to its singer's own count, and the writers still tell.
     */
    private suspend fun coveredArtist(cover: MusicMetadata, tie: ArtistTie): String? {
        val covered = SongNames.coverOf(cover.title)
        covered?.artist?.let { return it }
        val title = if (covered == null) cover.title else covered.title
        val first = firstSinger(title, cover, tie) ?: return null
        val saysSo = covered != null
        return first.artist.takeIf { (saysSo && first.farAhead) || ((saysSo || first.farAhead) && writtenBySame(cover, first.id, tie)) }
    }

    /** Whether Apple credits [cover], as the iTunes Store has it, and the store's song [id] to a writer in common. */
    private suspend fun writtenBySame(cover: MusicMetadata, id: Long, tie: ArtistTie): Boolean {
        val own = inStore(cover, tie)?.id ?: return false
        val theirs = writersOf(id).takeIf { it.isNotEmpty() } ?: return false
        return writersOf(own).any { it in theirs }
    }

    /** Who Apple Music's page for the store's song [id] says wrote it; none when it says none, or won't answer. */
    private suspend fun writersOf(id: Long): Set<String> = try {
        credit.matchesIn(browserPage("$APPLE_MUSIC_SONG_URL$id")).filter { writerRole.containsMatchIn(it.groupValues[2]) }.map { it.groupValues[1].lowercase() }.toSet()
    } catch (_: IOException) {
        emptySet()
    }

    /** A label may credit just the actors and its channel. Require the film in the soundtrack album itself. */
    private suspend fun soundtrack(metadata: MusicMetadata, lookup: Answers): VerifiedTrack? {
        val parts = LabelTitles.parts(metadata.title)
        if (parts.size != FILM_UPLOAD_PARTS || parts.last() != metadata.artist || ',' !in parts[2]) return null
        val song = LabelTitles.song(parts) ?: return null
        if (!isLanguageLyrics(parts.first().removePrefix(song))) return null
        val film = parts[1]
        val album = "$film (Original Motion Picture Soundtrack)"
        val releases = setOf(album, "$album - EP", "$album - Single")
        val onAlbum = songsNamed("$song $film", lookup).filter { it.optString("collectionName") in releases }
        val exact = onAlbum.filter { it.optString("trackName") == song }
        val track = if (exact.isNotEmpty()) exact.singleOrNull() else onAlbum.singleOrNull { isSoundtrackPrefix(it.optString("trackName"), song) }
        return track?.let(::verifiedTrack)
    }

    private fun verifiedTrack(track: JSONObject): VerifiedTrack? {
        val artist = track.nonBlankString("artistName")?.takeIf(::namesSinger) ?: return null
        val length = track.positiveLong("trackTimeMillis") ?: return null
        return VerifiedTrack(listOf(MusicMetadata(track.optString("trackName"), artist, lengthMs = length)), length)
    }

    /** The artist field may be the Japanese title. Require the same master, track and artist in both stores. */
    private suspend fun translatedMaster(metadata: MusicMetadata, lookup: Answers): VerifiedTrack? {
        val tag = masterTag(metadata.title) ?: return null
        if (!metadata.artist.endsWith(tag) || !metadata.artist.hasJapanese() || !metadata.title.removeSuffix(tag).hasLatin()) return null
        val (us, jp) = translatedMasterPair(metadata, lookup) ?: return null
        val verified = verifiedTrack(us) ?: return null
        val primary = verified.songs.first()
        val usBare = primary.title.removeSuffix(tag)
        val jpBare = jp.optString("trackName").removeSuffix(tag)
        val jpArtists = listOfNotNull(primary.artist, jp.nonBlankString("artistName")?.takeIf(::namesSinger)).distinct()
        val extra = listOf(primary.copy(title = usBare)) + jpArtists.map { primary.copy(title = jpBare, artist = it) }
        return VerifiedTrack(verified.songs + extra, verified.lengthMs)
    }

    private suspend fun translatedMasterPair(metadata: MusicMetadata, lookup: Answers): Pair<JSONObject, JSONObject>? {
        val us = songsNamed(metadata.title, lookup).singleOrNull { it.optString("trackName") == metadata.title }
        if (us != null) verifiedStorePair(us, country = "jp", otherTitle = metadata.artist)?.let { return us to it }
        val jp = songsNamed(metadata.artist, lookup, country = "jp").singleOrNull { it.optString("trackName") == metadata.artist } ?: return null
        return verifiedStorePair(jp, country = "us", otherTitle = metadata.title)?.let { it to jp }
    }

    /** Confirm [track] in [country] under [otherTitle] with the same track and artist IDs. */
    private suspend fun verifiedStorePair(track: JSONObject, country: String, otherTitle: String): JSONObject? {
        val id = track.positiveLong("trackId") ?: return null
        val artist = track.positiveLong("artistId") ?: return null
        val other = (parse(itunesLookupUrl(id, country = country)) as? JSONObject)?.optJSONArray("results").objects().singleOrNull() ?: return null
        return other.takeIf { it.optLong("trackId") == id && it.optLong("artistId") == artist && it.optString("trackName") == otherTitle }
    }

    /** Reuse the original title search when checking the other store's name for the recording. */
    private suspend fun songsNamed(song: String, lookup: Answers, country: String = "us"): List<JSONObject> {
        val search = itunesSearchUrl(song, entity = "song", country = country, limit = SONGS_OF_A_NAME)
        return (lookup.of(search) { parse(search) } as? JSONObject)?.optJSONArray("results").objects()
    }

    /**
     * Who most likely first sang [song], as the iTunes Store has the most songs of that name by them.
     * Being many times more than anyone else's says it's theirs by itself: a famous song's covers are
     * many, but by as many singers. A name many songs share, as "Hello", has no one [FirstSinger.farAhead].
     */
    private suspend fun firstSinger(song: String, cover: MusicMetadata, tie: ArtistTie): FirstSinger? = answeredOr(null) {
        val results = songsNamed(song, tie.lookup)
        // A namesake singing this very song rules out a guess from albums, even though
        // the shared name keeps that singer out of the search for the original.
        tie.checkRivals(results.filter {
            val title = it.optString("trackName")
            sameTitle(title, song) || (song != cover.title && sameTitle(title, cover.title))
        })
        val songs = results.filter {
            val artist = it.optString("artistName")
            SongNames.same(SongNames.bareTitle(it.optString("trackName")), song) && artist.isNotBlank() && !SongNames.sameArtist(artist, cover.artist)
        }
        val singers = songs.groupBy { it.optString("artistName") }.entries.sortedByDescending { it.value.size }
        val next = singers.getOrNull(1)?.value?.size ?: 0
        singers.firstOrNull()?.takeIf { it.value.size >= MIN_FIRST_SINGER_SONGS }?.let { FirstSinger(it.key, it.value.first().optLong("trackId"), it.value.size >= FIRST_SINGER_LEAD * next) }
    }

    /** Who first sang a song, and one of their recordings of it in the iTunes Store, by its [id]. */
    private data class FirstSinger(val artist: String, val id: Long, val farAhead: Boolean)

    /** What [best] found, and whether it's the recording's own words, timed for it. */
    private class Best(val lyrics: Lyrics, val own: Boolean = false)

    /**
     * Words found over none, the better timed of two, and [first] among equals; with no words, an
     * instrumental over "none", and "none" over one that wouldn't answer.
     */
    private fun better(first: Lyrics, second: Lyrics): Lyrics = when {
        first is Lyrics.Found && second is Lyrics.Found -> if (timing(second) > timing(first)) second else first
        first is Lyrics.Found -> first
        second is Lyrics.Found -> second
        first is Lyrics.Instrumental || second is Lyrics.Instrumental -> Lyrics.Instrumental
        first is Lyrics.LikelyInstrumental || second is Lyrics.LikelyInstrumental -> Lyrics.LikelyInstrumental
        first is Lyrics.None || second is Lyrics.None -> Lyrics.None
        else -> Lyrics.Unavailable
    }

    /** Words as kept: the plain words and each timed line, and whether they're still to be timed better. */
    private fun toCache(answer: Lyrics, provisional: Boolean = false): String? = (answer as? Lyrics.Found)?.let { found ->
        JSONObject().apply {
            put("words", found.words)
            if (provisional) put("provisional", true)
            if (found.markedInstrumental) put("marked", true)
            found.lengthMs?.let { put("length", it) }
            found.source?.let { put("source", it) }
            if (found.timesBorrowed) put("borrowed", true)
            put("lines", JSONArray().apply { found.lines.forEach { put(lineToCache(it)) } })
        }.toString()
    }

    /** A line as kept: when, what, when each of its words is, when they're timed, and when it ends, when that's known. */
    private fun lineToCache(line: LyricLine): JSONArray = JSONArray().put(line.timeMs).put(line.text).apply {
        if (line.words.isNotEmpty() || line.endMs != null) put(JSONArray().apply { line.words.forEach { put(JSONArray().put(it.timeMs).put(it.text)) } })
        line.endMs?.let { put(it) }
    }

    private fun lineFromCache(kept: JSONArray): LyricLine {
        val words = kept.optJSONArray(2)?.let { list -> (0 until list.length()).map { list.getJSONArray(it).let { word -> TimedWord(word.getLong(0), word.getString(1)) } } }
        return LyricLine(kept.getLong(0), kept.getString(1), words.orEmpty(), kept.optLong(3, -1L).takeIf { it >= 0 })
    }

    /** Words kept, and whether they're still to be timed better. */
    private fun fromCache(kept: String): Pair<Lyrics.Found, Boolean>? {
        // "None", as earlier versions kept, isn't words, nor is a mark alone, "♪", so they're asked again.
        return try {
            val json = JSONObject(kept)
            val lines = json.getJSONArray("lines").let { list ->
                (0 until list.length()).map { index -> lineFromCache(list.getJSONArray(index)) }
            }
            val source = json.optString("source").ifEmpty { null }
            val words = json.getString("words").takeIf(SyncedLyrics::couldBeSung) ?: return null
            Lyrics.Found(words, lines, json.positiveLong("length"), source, json.optBoolean("marked"), keptBorrowed(json, source)) to json.optBoolean("provisional")
        } catch (_: JSONException) {
            null
        }
    }

    /** The same for [song], when they're still words, or a mark, once cleaned: a sheet of NetEase's can be nothing but credits. */
    private fun fromCache(kept: String, song: MusicMetadata): Pair<Lyrics.Found, Boolean>? =
        fromCache(kept)?.takeIf { (found) -> found.source?.startsWith(NETEASE) != true || asKept(found, song) != Lyrics.None }

    /**
     * Under the title as given, then, for one that's two names joined by a dash, as YouTube Music
     * gives "ミステリー・ガール - Mystery Girl", under each of them, and last under its bare title: a
     * video named "Song (Loop y Extendido)" has the song's words, though no one keeps them under that.
     * Words in Latin letters, Japanese in romaji or Korean, found under one give way to the song's
     * own, in its script, under another, when they're timed as well. For the [recording] played, the names
     * LRCLIB's copies mark instrumental under are noted in the lookup's [Answers], as the words found may be
     * another recording's (Issue #861).
     */
    private suspend fun anywhere(metadata: MusicMetadata, timeoutMs: Long, recording: ArtistTie? = null): Lyrics {
        var fallback: Lyrics.Found? = null
        // "Live" in "Kite - Live" says which version it is, and can be another song's name.
        val names = SongNames.titleNames(metadata.title).filter { it == metadata.title || !SongNames.isOnlyAVersion(it) }.distinct()
        val answers = (names + SongNames.bareTitle(metadata.title)).distinct().map { title ->
            val kept = fallback
            // A bare title may name another edit; timedWell checks whether its times can be lent.
            if (title !in names && kept != null && romanizedScript(kept.words) == null) return kept
            val marks = Marks()
            withContext(marks) { underName(metadata.copy(title = title), metadata, timeoutMs, recording, marks) }.also { answer ->
                // The bare title is another recording's name, as "Song" is for "Song (Piano Version)".
                if (recording != null && title in names) recording.lookup.note(title, marks, answer)
                if (answer is Lyrics.Found) {
                    val native = romanizedScript(answer.words) == null
                    fallback = if (kept == null) answer else betterNamed(kept, answer, metadata)
                    // Untimed words, or another recording's, stay as a fallback while the other names may have this one's.
                    if (native && isTimedForThisTake(answer, metadata) && fallback === answer) return answer
                }
            }
        }
        return fallback ?: answers.reduce(::better)
    }

    /**
     * Across a title's names, words timed well for this take win over another's, then better timing
     * does, and among equals, the song's own script.
     */
    private fun betterNamed(first: Lyrics.Found, second: Lyrics.Found, metadata: MusicMetadata): Lyrics.Found {
        if (isOnlyThisTakes(first, second, metadata)) return first
        if (isOnlyThisTakes(second, first, metadata)) return second
        if (timing(second) > timing(first)) return second
        val ownScript = romanizedScript(first.words) != null && romanizedScript(second.words) == null
        return if (ownScript && timing(second) == timing(first)) second else first
    }

    /**
     * LRCLIB's words first. Words only there in Latin letters, Japanese in romaji or Korean, give
     * way to the song's own, in its script, from wherever else has them; words with no timings give
     * way to timed ones, which can follow the song.
     */
    private suspend fun underName(metadata: MusicMetadata, requested: MusicMetadata, timeoutMs: Long, tie: ArtistTie?, marks: Marks): Lyrics {
        val first = fromLrclib(metadata, timeoutMs, requested)
        val check = UnderNameCheck.of(first, metadata) ?: return first
        val answers = mutableListOf(first)
        val recording = withTimeoutOrNull(timeoutMs) { inStore(metadata, tie) }
        if (recording != null && recording.genre in WORDLESS_GENRES) marks.wordless = true
        // A song given in its own script is often kept under the store's names in Latin letters, ILLIT's
        // Magnetic for 아일릿's; one given in Latin letters, under the names its own country gives it.
        val own = recording?.let { inLatin(metadata, it) ?: withTimeoutOrNull(timeoutMs) { ownNames(metadata, it.id) } }
        // The recording playing is the one to time them for; the store's may be another take.
        val lengthMs = metadata.lengthMs ?: recording?.lengthMs
        findBetterUnderName(metadata, own, lengthMs, timeoutMs, check, answers)?.let { return it }
        // None better: the best timed of what was found, the first among equals, e.g. words timed
        // badly over untimed ones, as they still mostly follow the song and can be put in time by hand.
        val best = answers.reduce { best, next ->
            if (best is Lyrics.Found && isOnlyThisTakes(best, next, metadata)) best else better(best, next)
        }
        // LRCLIB, which has most songs' words, busy all along while the others had none: asked once
        // more, as they took a while. Still busy, it isn't known that the song has none.
        val last = if (first !is Lyrics.Unavailable || best !is Lyrics.None) best else fromLrclib(metadata, timeoutMs, requested)
        // No service has words for a song the store files as classical or jazz, and a note hears nothing sung either:
        // it's most likely an instrumental, which isn't a problem to report, unless someone's heard singing it. Words anywhere still win, as above.
        val original = tie.takeIf { metadata.title == requested.title }
        return if (last is Lyrics.None && wordless(recording, metadata, original)) Lyrics.LikelyInstrumental else last
    }

    /** What keeps LRCLIB's first answer from being final, and what an alternate source must improve on. */
    private class UnderNameCheck(
        private val firstFound: Boolean,
        private val romanized: Script?,
        val untimed: Boolean,
        private val otherTake: Lyrics.Found?,
        private val metadata: MusicMetadata
    ) {
        // Words in Latin letters are only bettered by words in the song's script, untimed words by timed
        // ones, and another take's by this one's. Those timed well for this one give way to none timed for another.
        fun accepts(answer: Lyrics, timedApart: (Lyrics.Found, Lyrics.Found) -> Boolean): Boolean {
            if (answer !is Lyrics.Found) return false
            if (romanized != null && !answer.words.isIn(romanized)) return false
            if (untimed && timing(answer) < WELL_TIMED) return false
            val thisTake = answer.timedFor(metadata.lengthMs)
            if (otherTake != null) return answer.lengthMs != null && thisTake && !timedApart(otherTake, answer)
            return !firstFound || untimed || answer.lines.isEmpty() || thisTake
        }

        // NetEase's words are often someone's own copy, with typos and lines missing, so untimed ones only
        // stand in for those Letras keeps, when it hasn't any. Better than what LRCLIB gave, they still win.
        fun acceptsNetEase(answer: Lyrics, timedApart: (Lyrics.Found, Lyrics.Found) -> Boolean): Boolean =
            accepts(answer, timedApart) && (firstFound || timing(answer) > 0)

        /** What LRCLIB has under the song's [own] name is its first answer, and may be bettered as one, when it has none under the other. */
        fun after(own: Lyrics?): UnderNameCheck? = if (own is Lyrics.Found && !firstFound) of(own, metadata) else this

        companion object {
            fun of(first: Lyrics, metadata: MusicMetadata): UnderNameCheck? {
                val romanized = (first as? Lyrics.Found)?.let { romanizedScript(it.words) }
                // Words timed badly are no better than untimed ones: both give way to words timed well.
                val untimed = first is Lyrics.Found && timing(first) < WELL_TIMED
                // Words timed for a recording that isn't as long as the one playing are another take's, so
                // they give way to words from somewhere else that are timed for one that is.
                val otherTake = (first as? Lyrics.Found)?.takeUnless { it.timedFor(metadata.lengthMs) }
                val bettered = romanized != null || untimed || otherTake != null
                if (first is Lyrics.Found && !bettered) return null
                return UnderNameCheck(first is Lyrics.Found, romanized, untimed, otherTake, metadata)
            }
        }
    }

    private suspend fun findBetterUnderName(
        metadata: MusicMetadata,
        own: MusicMetadata?,
        lengthMs: Long?,
        timeoutMs: Long,
        given: UnderNameCheck,
        answers: MutableList<Lyrics>
    ): Lyrics? {
        val ownAnswer = own?.let { fromLrclib(it, timeoutMs) }
        val check = given.after(ownAnswer) ?: return ownAnswer
        fun judged(answer: Lyrics, netEase: Boolean = false): Lyrics? {
            answers += answer
            val ok = if (netEase) check.acceptsNetEase(answer, ::timedApart) else check.accepts(answer, ::timedApart)
            return if (ok) answer else null
        }
        suspend fun tried(answer: Lyrics, netEase: Boolean = false): Lyrics? = judged(answer.seen(), netEase)
        ownAnswer?.let { judged(it) }?.let { return it }
        // Under its own names the artist may still be credited as the music app names them, as
        // "I Re'in For Re'in" is, rather than "アイリーン・フォーリーン".
        tried(fromNetEase(own ?: metadata, lengthMs, timeoutMs, alsoBy = metadata.artist), netEase = true)?.let { return it }
        own?.let { tried(fromNetEase(metadata, lengthMs, timeoutMs), netEase = true) }?.let { return it }
        // Letras's and Genius's words are untimed, so they can't better untimed ones.
        if (check.untimed) return null
        return findUntimedUnderName(metadata, own, timeoutMs) { tried(it) }
    }

    private suspend fun findUntimedUnderName(
        metadata: MusicMetadata,
        own: MusicMetadata?,
        timeoutMs: Long,
        tryAnswer: suspend (Lyrics) -> Lyrics?
    ): Lyrics? {
        tryAnswer(fromLetras(metadata, timeoutMs))?.let { return it }
        // Genius, last: it keeps words the others don't, mostly from newer rap and Latin pop, often under the song's own names.
        tryAnswer(fromGenius(metadata, timeoutMs))?.let { return it }
        return own?.let { tryAnswer(fromGenius(it, timeoutMs)) }
    }

    /**
     * Whether the store files the song as one of the genres without words. A song the store doesn't
     * list has no genre of its own, so its artist's is asked for instead: a pianist's unlisted piece is
     * still the pianist's kind of music.
     */
    private suspend fun wordless(recording: Recording?, metadata: MusicMetadata, tie: ArtistTie?): Boolean =
        if (recording != null) recording.genre in WORDLESS_GENRES else artistGenre(metadata.artist, tie) in WORDLESS_ARTIST_GENRES

    /** Only the title as played can identify a namesake. Other spellings can still turn up a rival or the recording itself. */
    private class ArtistTie(private val playing: MusicMetadata, val lookup: Answers) {
        private var original = emptyList<JSONObject>()
        private val hits = mutableListOf<JSONObject>()
        private var candidate: Long? = null
        private var namesakeIds = emptySet<Long>()

        fun checkRivals(songs: List<JSONObject>) {
            hits += songs
        }

        fun searched(title: String, songs: List<JSONObject>, matched: Boolean) {
            if (matched) {
                original = emptyList()
                return
            }
            if (title == playing.title) original = songs.filter {
                it.optString("wrapperType") == "track" && it.optString("kind") == "song" &&
                    it.optLong("trackId") > 0 && it.optString("trackName").isNotBlank()
            }
        }

        fun consider(namesakes: List<JSONObject>, leaders: Set<String>) {
            val profile = namesakes.singleOrNull { it.positiveLong("amgArtistId") != null } ?: return
            val genre = profile.optString("primaryGenreName")
            if (genre !in WORDLESS_ARTIST_GENRES || genre !in leaders) return
            val whole = SongNames.normalize(playing.artist)
            if (whole.isEmpty() || SongNames.normalize(profile.optString("artistName")) != whole) return
            candidate = profile.positiveLong("artistId")
            namesakeIds = namesakes.map { it.optLong("artistId") }.toSet()
        }

        fun albumArtist(): Long? {
            val id = candidate ?: return null
            if (original.none { it.optLong("artistId") == id }) return null
            val rival = hits.any { song ->
                val other = song.optLong("artistId")
                other > 0 && other != id && (other in namesakeIds || SongNames.sameArtist(song.optString("artistName"), playing.artist))
            }
            return id.takeUnless { rival }
        }
    }

    /** The genre the US iTunes Store files [artist] under: null when it has no one by that name, or won't answer, and blank when it names none. */
    private suspend fun artistGenre(artist: String, tie: ArtistTie?): String? = answeredOr(null) {
        val artists = (parse(itunesSearchUrl(artist, entity = "musicArtist")) as? JSONObject)?.optJSONArray("results").objects()
        // Namesakes go by the genre more of them share than any other, as a DJ of a jazz trumpeter's name may be listed first.
        // Between two, keep the first listed. In a larger tie the first name might be a label (Issue #1324).
        val namesakes = artists.filter { SongNames.sameArtist(it.optString("artistName"), artist) }
        val shared = namesakes.groupingBy { it.optString("primaryGenreName") }.eachCount()
        val most = shared.maxByOrNull { it.value } ?: return@answeredOr null
        val leaders = shared.filterValues { it == most.value }.keys
        if (namesakes.size <= 2 || leaders.size == 1) return@answeredOr most.key
        tie?.consider(namesakes, leaders)
        null
    }

    /** A singer may be filed under Jazz too. Require two or more of this artist's albums and a strict majority (Issue #1352). */
    private suspend fun wordlessAlbums(artist: Long, timeoutMs: Long): Boolean = answeredOr(false) {
        val lookup = itunesLookupUrl(artist, country = "us", entity = "album", limit = 10)
        val reply = withTimeoutOrNull(timeoutMs) { parse(lookup) }
        val albums = (reply as? JSONObject)?.optJSONArray("results").objects()
            .filter { it.optString("wrapperType") == "collection" && it.optString("collectionType") == "Album" }
            .take(10)
            .filter { it.optLong("artistId") == artist && it.optInt("trackCount") > 1 && it.positiveLong("collectionId") != null }
            .distinctBy { it.optLong("collectionId") }
        val wordless = albums.count { it.optString("primaryGenreName") in WORDLESS_ALBUM_GENRES }
        wordless >= 2 && wordless * 2 > albums.size
    }

    /**
     * Whether [other]'s lines are timed so unlike [one]'s, the same words lined up line by line, that no
     * take of the song is sung both ways: the gap between them jumps more often than not. Another take
     * moves them all alike, or in a step or two where it's cut. NetEase has "Every Little Thing She Does
     * Is Magic" timed for a recording as long as The Police's video, a few seconds off here, hardly
     * there, while LRCLIB's, for the album, are on time.
     */
    private fun timedApart(one: Lyrics.Found, other: Lyrics.Found): Boolean {
        val gaps = BorrowedTimings.sameLines(one.lines, other.lines).map { (ours, theirs) -> theirs.timeMs - ours.timeMs }
        if (gaps.size < MIN_SAME_LINES) return false
        return gaps.zipWithNext().count { (a, b) -> abs(b - a) > JUMP_MS } * 2 > gaps.size - 1
    }

    /**
     * YouTube Music's words for the song, from the page its app shows them on. They come timed when
     * its lyrics service has them so, and are otherwise the words alone. Null when it has none, or
     * doesn't answer in time.
     */
    private suspend fun fromYouTubeMusic(metadata: MusicMetadata, timeoutMs: Long, verifyCredit: Boolean = false): Lyrics.Found? {
        val find = youTubeMusicSong
        if (find == null && RecordingKey.youTubeId(metadata) == null) return null
        return withTimeoutOrNull(timeoutMs) {
            answeredOr(null) {
                val videoId = RecordingKey.youTubeId(metadata) ?: find?.invoke(metadata) ?: return@withTimeoutOrNull null
                lyricsForVideo(videoId, metadata.takeIf { verifyCredit })
            }
        }
    }

    private suspend fun lyricsForVideo(videoId: String, expected: MusicMetadata? = null): Lyrics.Found? {
        val watching = post(YouTubeMusicApi.NEXT_URL, YouTubeMusicApi.body().put("videoId", videoId))
        // A song without words has no page for them.
        val page = lyricsPage.find(watching)?.groupValues?.get(1) ?: return null
        val video = MetadataParsers.youtubeMusicVideo(JSONObject(watching), videoId)
        // A search match can be a different take. Never use a conflicting credit to confirm a guess.
        if (expected != null && video != null) {
            if (video.title != expected.title || video.artist != expected.artist) return null
        }
        // Only YouTube Music's app is given them timed.
        val words = youTubeMusicWords(JSONObject(post(YouTubeMusicApi.BROWSE_URL, YouTubeMusicApi.body(YouTubeMusicApi.APP_CLIENT, YouTubeMusicApi.APP_CLIENT_VERSION).put("browseId", page))))
        // Timed for that very release, which, found by its name, may be another edit of the song.
        return words?.copy(lengthMs = video?.lengthMs)
    }

    private suspend fun post(url: String, body: JSONObject): String {
        val request = Request.Builder().url(url).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw ServiceApis.ServiceException(response.code)
            response.body.stringAtMost()
        }
    }

    /**
     * A song LRCLIB is busy for is asked about again, a moment later, as it asks, since it often turns
     * away many lookups in a row; an answer of "none" is final. When a multi-artist credit has no
     * well-timed copy fitting the recording under the full credit, LRCLIB is also asked under the lead
     * artist while still checking every answer against the full [metadata]. All the tries together get
     * [LRCLIB_TIMEOUT_MS], so the other places still get their turn. Words found are kept as seen at once,
     * as the time of the whole lookup can run out while the store or the lead artist's are asked for.
     */
    private suspend fun fromLrclib(metadata: MusicMetadata, timeoutMs: Long, requested: MusicMetadata = metadata): Lyrics {
        var kept: Lyrics.Found? = null
        return withTimeoutOrNull(LRCLIB_TIMEOUT_MS) {
            val first = lrclib(metadata, metadata, timeoutMs)?.seen() ?: return@withTimeoutOrNull null
            kept = first as? Lyrics.Found
            if (!needsLeadArtist(first, metadata)) return@withTimeoutOrNull first
            val lead = SongNames.leadArtist(metadata.artist) ?: return@withTimeoutOrNull first
            val fallbackMarks = Marks()
            val fallback = withContext(fallbackMarks) {
                // Even a search by bare title must keep a version the player named.
                val take = if (requested.title != metadata.title && namesTake(requested.title, metadata.title)) requested else metadata
                lrclib(metadata.copy(artist = lead), take, timeoutMs)
            } ?: Lyrics.Unavailable
            val chosen = betterLrclib(first, fallback, metadata)
            if (chosen === fallback) {
                if (fallbackMarks.marked) currentCoroutineContext()[Marks]?.marked = true
                fallback.seen()
            }
            chosen
        } ?: lateLrclib(kept ?: Lyrics.Unavailable, metadata)
    }

    /**
     * What LRCLIB has for [metadata] when its time ran out: [found], or the copy it puts first when that's better, if the store
     * never said which copy is the song's.
     */
    private suspend fun lateLrclib(found: Lyrics, metadata: MusicMetadata): Lyrics {
        val seen = currentCoroutineContext()[Answers]
        val unsure = seen?.unsure ?: return found
        seen.unsure = null
        return betterLrclib(found, unsure, metadata).also { if (it === unsure) it.seen() }
    }

    /** Whether LRCLIB's answer for a multi-artist credit still leaves room for a timed copy under its lead artist. */
    private fun needsLeadArtist(first: Lyrics, metadata: MusicMetadata): Boolean = when (first) {
        is Lyrics.None -> true
        is Lyrics.Found -> timing(first) < WELL_TIMED || !fits(first, metadata)
        else -> false
    }

    /**
     * Between LRCLIB's answer for the full credit and for the lead artist alone: with none for the
     * full credit, the lead artist's stands (including when LRCLIB wouldn't answer for it); with
     * words already found, only a well-timed copy fitting the recording replaces them, and another
     * take only gives way to a copy whose own length fits.
     */
    private fun betterLrclib(first: Lyrics, fallback: Lyrics, metadata: MusicMetadata): Lyrics {
        if (first !is Lyrics.Found) return fallback
        if (fallback !is Lyrics.Found || timing(fallback) < WELL_TIMED || !fits(fallback, metadata)) return first
        return if (timing(first) < WELL_TIMED || fallback.lengthMs != null) fallback else first
    }

    /** LRCLIB's answer for [query], checked against [metadata], or null when it was busy for every try. */
    private suspend fun lrclib(query: MusicMetadata, metadata: MusicMetadata, timeoutMs: Long): Lyrics? {
        for (pause in generateSequence(0L) { busyPauseMs }.take(TRIES)) {
            delay(pause)
            // No list at all means it wouldn't answer, which is not a song without words.
            val answers = withTimeoutOrNull(timeoutMs) { answeredOr(null) { answersFor(query) } } ?: continue
            // The store gets a time of its own to say how long the song is, so it being slow loses no copy.
            return wordsOf(answers, metadata, lead = query.artist != metadata.artist) { storeLength(metadata, timeoutMs, wordsAmongCopies(it, null)) } ?: Lyrics.None
        }
        return null
    }

    /** How long the store says [metadata] is. The time can run out before it does, so [unsure] is kept meanwhile. */
    private suspend fun storeLength(metadata: MusicMetadata, timeoutMs: Long, unsure: Lyrics?): Long? {
        val seen = currentCoroutineContext()[Answers]
        seen?.unsure = unsure as? Lyrics.Found
        val length = withTimeoutOrNull(timeoutMs) { inStore(metadata) }?.lengthMs
        seen?.unsure = null
        return length
    }

    /** Prefer exact names, of a copy that says something: one someone sent with only a note, "(x2)", doesn't. Under the lead artist alone even a close match must name the same take. */
    private fun namedCopies(answers: List<Answer>, metadata: MusicMetadata, lead: Boolean): List<Answer> {
        val copies = if (lead) answers.filter { it.sameTake(metadata) } else answers
        return copies.filter { it.isExact(metadata) && it.saysSomething() }.ifEmpty { copies.filter { it.belongsTo(metadata) } }
    }

    /** The song's words among [answers], or that it's an instrumental; null for neither. [storeLength] is told its copies. */
    private suspend fun wordsOf(answers: List<Answer>, metadata: MusicMetadata, lead: Boolean = false, storeLength: suspend (List<Answer>) -> Long?): Lyrics? {
        // Count instrumental tags before choosing words. An album can name a track with or without that tag (Issue #861).
        if (noOneSings(answers, metadata)) currentCoroutineContext()[Marks]?.marked = true
        val named = namedCopies(answers, metadata, lead)
        // Timed copies of different lengths are different takes, e.g. a live one named the same, so
        // the one as long as the song comes first: as the app playing it or its service says, or
        // else the iTunes Store, asked only then.
        val lengths = named.filter { it.synced().isNotEmpty() }.mapNotNull { it.lengthMs() }
        val takes = lengths.isNotEmpty() && lengths.max() - lengths.min() > SAME_LENGTH_MS
        val lengthMs = metadata.lengthMs ?: if (takes) metadata.heardLengthMs ?: storeLength(named) else null
        return wordsAmongCopies(named, lengthMs)
    }

    /** The words of the first of a song's copies, [named], that can follow a recording as long as [lengthMs]; that it's an instrumental, or null for neither. */
    private fun wordsAmongCopies(named: List<Answer>, lengthMs: Long?): Lyrics? {
        val songs = lengthMs?.let { length -> named.sortedBy { copy -> copy.lengthMs()?.let { abs(it - length).takeIf { gap -> gap <= SAME_LENGTH_MS } } ?: Long.MAX_VALUE } } ?: named
        val timed = songs.filter { it.synced().isNotEmpty() }
        val song = lengthMs?.let { length -> timed.firstOrNull { it.canFollow(length) } } ?: timed.firstOrNull() ?: songs.firstOrNull { it.plain() != null } ?: songs.firstOrNull() ?: return null
        val lines = song.synced()
        // Timed words are the words too, once their timings are taken off.
        val words = song.plain() ?: lines.joinToString("\n") { it.text }.trim().ifEmpty { return Lyrics.Instrumental.takeIf { named.any(Answer::instrumental) } }
        return Lyrics.Found(words, lines, song.lengthMs(), LRCLIB)
    }

    /**
     * Whether LRCLIB's copies of the very recording [metadata] names mostly say no one sings in it: two at least,
     * as one may be a copy sent with no words, as a sung song of 欅坂46's has, unless a marked copy confirms the
     * played instrumental album itself. Another recording's copies say nothing of it, so they're left out
     * (Issue #861, Issue #1089).
     */
    private fun noOneSings(answers: List<Answer>, metadata: MusicMetadata): Boolean {
        val artists = SongNames.artists(metadata.artist)
        val copies = answers.filter { it.isRecording(metadata, artists) }
        val marked = copies.filter(Answer::instrumental)
        val enough = marked.size >= MIN_MARKED || marked.any { it.sameInstrumentalAlbum(metadata) }
        return enough && marked.size * 2 > copies.size
    }

    /**
     * Whether [found] is timed for a recording as long as the one playing, or either length isn't
     * known, so there's no telling it isn't.
     */
    private fun fits(found: Lyrics.Found, metadata: MusicMetadata) = found.timedFor(metadata.lengthMs)

    /** A recording in the iTunes Store: its [id], how long it lasts, when that's given, and the [names] it's under there. */
    private data class Recording(val id: Long, val lengthMs: Long?, val names: MusicMetadata, val genre: String = "")

    /**
     * The song in the US iTunes Store, which names it as music apps do, in Latin letters: by the
     * artist given, or by one it only writes in another script, or, for an artist given in another
     * script, as Korea's store gives 아일릿 for ILLIT, by one as long. Under another title, as it
     * translates 체포하겠어 as You're Under Arrest, it's the song when the store of the country that
     * writes the names given has it under them. A movement the player numbers "1." and the store
     * "I.", or the other way around, is asked for again under that spelling when the first search
     * doesn't find it. Null when it's not there.
     */
    private suspend fun inStore(metadata: MusicMetadata, tie: ArtistTie? = null): Recording? =
        recordingInStore(metadata, tie) ?: movementSpelledTheOtherWay(metadata.title)?.let { recordingInStore(metadata.copy(title = it), tie) }

    /** [inStore] asked once, under [metadata]'s title as given. */
    private suspend fun recordingInStore(metadata: MusicMetadata, tie: ArtistTie?): Recording? = answeredOr(null) {
        val songs = (parse(itunesSearchUrl("${metadata.title} ${metadata.artist}", entity = "song")) as? JSONObject)?.optJSONArray("results").objects()
        // A regional lookup can fail after the US search has already identified a rival.
        tie?.checkRivals(songs)
        // Null when either's length isn't known.
        fun asLong(song: JSONObject) = metadata.lengthMs?.let { length -> song.positiveLong("trackTimeMillis")?.let { abs(it - length) <= SAME_RECORDING_LENGTH_MS } }
        val ofTheName = songs.filter { sameTitle(it.optString("trackName"), metadata.title) && it.nonBlankString("artistName") != null }
        val named = ofTheName.firstOrNull { SongNames.sameArtist(it.optString("artistName"), metadata.artist) }
            ?: ofTheName.firstOrNull { couldBeTheirs(it.optString("artistName"), metadata.artist, asLong(it)) }
            ?: songs.firstOrNull { asLong(it) != false }?.takeIf { namedAtHome(metadata, it.optLong("trackId")) }
        tie?.searched(metadata.title, songs, named != null)
        named?.let { song ->
            val names = metadata.copy(title = song.optString("trackName"), artist = song.optString("artistName"))
            Recording(song.optLong("trackId"), song.positiveLong("trackTimeMillis"), names, song.optString("primaryGenreName")).takeIf { it.id > 0 }
        }
    }

    /**
     * Whether [artist], as the store names one, may be the one [playing] in another script. The two can't be compared, so the
     * length mustn't say it's another's song: whether it's [asLong], null when either's isn't known.
     */
    private fun couldBeTheirs(artist: String, playing: String, asLong: Boolean?): Boolean = when {
        !artist.hasLatin() -> asLong != false && (playing.hasLatin() || !creditsInOneScript(artist, playing))
        else -> asLong == true && !playing.hasLatin()
    }

    /** The store's title is the one playing, also when only its movement index is written the other way. */
    private fun sameTitle(storeTitle: String, playedTitle: String): Boolean {
        if (SongNames.same(storeTitle, playedTitle)) return true
        val spelled = movementSpelledTheOtherWay(playedTitle) ?: return false
        return SongNames.same(storeTitle, spelled)
    }

    /**
     * [title] with its movement index written the other way: "I." for "1.", and "4." for "IV.".
     * Only an index at the start or after a colon, so "Op. 3" and "I Want You" stay as written.
     * Null when there is none, or it isn't a movement from 1 to [MAX_MOVEMENT].
     */
    private fun movementSpelledTheOtherWay(title: String): String? {
        val match = MOVEMENT_INDEX.find(title) ?: return null
        val token = match.groupValues[2]
        val number = movementNumber(token) ?: return null
        val spelled = if (token.first().isDigit()) romanNumeral(number) else number.toString()
        val start = match.range.first + match.groupValues[1].length
        return title.replaceRange(start, start + token.length, spelled)
    }

    /** [token] as a movement number. Digits must not be padded, and a Roman index must be the usual spelling, so "IIII" is not "IV". */
    private fun movementNumber(token: String): Int? {
        if (token.first().isDigit()) {
            // One in digits of two characters after the first, as "1𝟙", is no number to read.
            return token.toIntOrNull()?.takeIf { it in 1..MAX_MOVEMENT && token == it.toString() }
        }
        return romanValue(token).takeIf { it in 1..MAX_MOVEMENT && romanNumeral(it).equals(token, ignoreCase = true) }
    }

    /**
     * [token] read as a Roman number. A smaller letter before a larger one is subtracted, so "IV" is 4. 0 for
     * anything else, as digits that take two characters each, like "𝟙", are.
     */
    private fun romanValue(token: String): Int {
        val values = token.map { ROMAN_VALUES[it.uppercaseChar()] ?: return 0 }
        return values.indices.sumOf { index ->
            val value = values[index]
            val next = values.getOrNull(index + 1) ?: 0
            if (next > value) -value else value
        }
    }

    /** [number] in Roman numerals, the usual way, which writes 1 to [MAX_MOVEMENT]. */
    private fun romanNumeral(number: Int): String {
        var left = number
        return ROMAN_PARTS.joinToString("") { (part, value) ->
            val times = left / value
            left -= times * value
            part.repeat(times)
        }
    }

    /** Whether the store of the country that writes [metadata]'s names so has recording [id] under them. */
    private suspend fun namedAtHome(metadata: MusicMetadata, id: Long): Boolean {
        val store = SongNames.homeStore(metadata.title + metadata.artist) ?: return false
        val song = (parse(itunesLookupUrl(id, country = store)) as? JSONObject)?.optJSONArray("results")?.optJSONObject(0) ?: return false
        return SongNames.same(song.optString("trackName"), metadata.title) && SongNames.sameArtist(song.optString("artistName"), metadata.artist)
    }

    /** [recording]'s names in Latin letters, when [metadata]'s artist isn't written in them. */
    private fun inLatin(metadata: MusicMetadata, recording: Recording) = recording.names.takeIf { !metadata.artist.hasLatin() && it.artist.hasLatin() }

    /**
     * The song's names as written where it comes from, say in Japanese, when they're not the ones
     * given: the Japanese iTunes Store names recording [id] in its own. Null when it's not there, or
     * has no other names.
     */
    private suspend fun ownNames(metadata: MusicMetadata, id: Long): MusicMetadata? = answeredOr(null) {
        (parse(itunesLookupUrl(id, country = "jp")) as? JSONObject)?.optJSONArray("results")?.optJSONObject(0)?.let { song ->
            val title = song.nonBlankString("trackName")?.trim() ?: return@let null
            val artist = song.nonBlankString("artistName")?.trim() ?: return@let null
            metadata.copy(title = title, artist = artist).takeIf { !(SongNames.same(title, metadata.title) && SongNames.same(artist, metadata.artist)) }
        }
    }

    /**
     * NetEase Cloud Music's words for the song, which has many from Japan, Korea and China that
     * LRCLIB hasn't. Only a song of the same name by the same artist is taken, and the credits it
     * opens its words with are left off.
     */
    private suspend fun fromNetEase(metadata: MusicMetadata, lengthMs: Long?, timeoutMs: Long, alsoBy: String = metadata.artist): Lyrics = withTimeoutOrNull(timeoutMs) {
        answeredOr(Lyrics.Unavailable) {
            val search = NETEASE_SEARCH_URL.toHttpUrl().newBuilder()
                .addQueryParameter("s", "${metadata.title} ${metadata.artist}")
                .addQueryParameter("type", "1")
                .addQueryParameter("limit", "10")
                .build()
            val result = (fromNetEaseOnce(search.toString()) as? JSONObject)?.optJSONObject("result")
                ?: return@answeredOr Lyrics.Unavailable
            val songs = result.optJSONArray("songs") ?: return@answeredOr Lyrics.None
            val credits = listOf(SongNames.withGuests(metadata.artist, metadata.title), alsoBy).distinct()
            val wanted = lengthMs ?: metadata.lengthMs
            val matching = songs.objects().filter { matchesNetEaseSong(it, metadata.title, credits, wanted) }
            // Of the same song, the recording as long as the one playing is the one timed for it.
            val chosen = matching.firstOrNull { song -> wanted != null && abs(song.optLong("duration") - wanted) <= SAME_LENGTH_MS } ?: matching.firstOrNull()
                ?: return@answeredOr Lyrics.None
            fetchNetEaseLyrics(chosen, metadata)
        }
    } ?: Lyrics.Unavailable

    private fun matchesNetEaseSong(song: JSONObject, title: String, credits: List<String>, wantedLengthMs: Long?): Boolean {
        val artists = song.optJSONArray("artists").objects().map { it.optString("name") }
        val sameLength = wantedLengthMs != null && abs(song.optLong("duration") - wantedLengthMs) <= SAME_RECORDING_LENGTH_MS
        val name = song.optString("name")
        val album = song.optJSONObject("album")?.optString("name").orEmpty()
        if (!matchesNetEaseTitle(title, name, album, sameLength)) return false
        return artists.any { artist -> credits.any { credit -> matchesNetEaseArtist(artist, credit, sameLength) } }
    }

    // Its album may say what version it is, "Song" on "… Remix". A Japanese title NetEase writes
    // with China's kanji, as it does many, is the same written so; one with kanji Japan simplified
    // its own way, 楽 for 乐, counts when the recording lasts as long.
    private fun matchesNetEaseTitle(title: String, name: String, album: String, sameLength: Boolean): Boolean {
        if (SongNames.sameVersion(title, name, album)) return true
        if (SongNames.sameVersion(SongNames.asChinaWrites(title), SongNames.asChinaWrites(name), SongNames.asChinaWrites(album))) return true
        return sameLength && SongNames.sameButKanji(title, name)
    }

    private fun matchesNetEaseArtist(artist: String, credit: String, sameLength: Boolean): Boolean {
        if (SongNames.sameArtist(artist, credit)) return true
        return sameLength && SongNames.artistNames(credit).any { sameArtistInLatin(artist, it) }
    }

    private suspend fun fetchNetEaseLyrics(chosen: JSONObject, metadata: MusicMetadata): Lyrics {
        val id = chosen.optLong("id")
        val recordingMs = chosen.positiveLong("duration")
        val lyric = NETEASE_LYRIC_URL.toHttpUrl().newBuilder()
            .addQueryParameter("id", id.toString())
            // The newest version, "-1". "1" says the app has version 1 already, so NetEase answers with
            // nothing for every song whose words are still at version 1.
            .addQueryParameter("lv", "-1")
            // Timed word by word as well, for the songs it has so.
            .addQueryParameter("yv", "-1")
            .build()
        val answer = fromNetEaseOnce(lyric.toString()) as? JSONObject
        val byWord = answer?.optJSONObject("yrc")?.nonBlankString("lyric").orEmpty()
        val lrc = answer?.optJSONObject("lrc")?.nonBlankString("lyric").orEmpty()
        // It flags an instrumental itself, and its note, "Pure music, please enjoy", takes the words' place. Its
        // credits go on to name the players, so they're not looked at once it says so.
        if (answer?.optBoolean("pureMusic") == true || lrc.contains(NETEASE_INSTRUMENTAL)) return Lyrics.Instrumental
        return netEaseRead(lrc, byWord, metadata, recordingMs)
    }

    /**
     * Letras.com's words for the song, which has many in Spanish and Portuguese that no one else
     * does, from the page its own search points to. They come untimed. It only answers a request
     * that looks like a browser's, and sends one for another song when the address is guessed, so
     * the address is the search's own.
     */
    private suspend fun fromLetras(metadata: MusicMetadata, timeoutMs: Long): Lyrics = withTimeoutOrNull(timeoutMs) {
        answeredOr(Lyrics.Unavailable) {
            val search = LETRAS_SEARCH_URL.toHttpUrl().newBuilder()
                .addQueryParameter("q", "${metadata.title} ${metadata.artist}")
                .addQueryParameter("wt", "json")
                // Answered as a call to this function, which is taken off.
                .addQueryParameter("callback", "letras")
                .build()
            val docs = JSONObject(browserPage(search.toString()).substringAfter('(').substringBeforeLast(')')).optJSONObject("response")?.optJSONArray("docs")
                ?: return@answeredOr Lyrics.Unavailable
            val song = docs.objects().firstOrNull { isLetrasMatch(it, metadata) } ?: return@answeredOr Lyrics.None
            val page = LETRAS_URL.toHttpUrl().newBuilder().addPathSegment(song.optString("dns")).addPathSegment(song.optString("url")).build()
            parseLetrasPage(withoutLetrasAds(browserPage(page.toString())))
        }
    } ?: Lyrics.Unavailable

    private fun isLetrasMatch(doc: JSONObject, metadata: MusicMetadata): Boolean =
        doc.optString("t") == LETRAS_SONG && SongNames.sameVersion(metadata.title, doc.optString("txt")) &&
            doc.optString("art").let { SongNames.sameArtist(it, metadata.artist) || SongNames.leadInside(it, SongNames.withGuests(metadata.artist, metadata.title)) }

    private fun parseLetrasPage(shown: String): Lyrics {
        // A song in another language has Letras's own translation beside it: its words are the ones on the left.
        val content = letrasOriginal(shown) ?: letrasDesktopWords.firstBetween(shown) ?: letrasWords.firstBetween(shown)
        // An instrumental's page says so where the words would be, in the page's language.
        if (content?.contains(LETRAS_INSTRUMENTAL) == true) return Lyrics.Instrumental
        val words = content
            ?.replace(letrasStanza, "\n\n")?.replace(letrasBreak, "\n")?.let(::withoutTags)
            ?.let { ChordFinder.unescape(it).trim() }?.takeIf(SyncedLyrics::couldBeSung)
        return words?.let { Lyrics.Found(it, source = LETRAS) } ?: Lyrics.None
    }

    /**
     * Genius's words for the song, from the page its own search points to. They come untimed. Its
     * search answers a request that looks like a browser's, and sorts songs from the many pages of
     * lists, scripts and books it keeps too, so a result has to be the song by title and artist.
     * A song it marks as instrumental has none to find.
     */
    private suspend fun fromGenius(metadata: MusicMetadata, timeoutMs: Long): Lyrics = withTimeoutOrNull(timeoutMs) {
        answeredOr(Lyrics.Unavailable) {
            val search = GENIUS_SEARCH_URL.toHttpUrl().newBuilder().addQueryParameter("q", "${metadata.title} ${metadata.artist}").build()
            val sections = JSONObject(browserPage(search.toString())).optJSONObject("response")?.optJSONArray("sections")
                ?: return@answeredOr Lyrics.Unavailable
            val credit = SongNames.withGuests(metadata.artist, metadata.title)
            val songs = sections.objects().flatMap { it.optJSONArray("hits").objects() }
                .filter { it.optString("type") == "song" }.mapNotNull { it.optJSONObject("result") }
                .filter { result ->
                    listOf("artist_names", "primary_artist_names").any {
                        result.textAt(it).let { artist -> artist.isNotEmpty() && (SongNames.sameArtist(artist, metadata.artist) || SongNames.leadInside(artist, credit)) }
                    }
                }
            val song = songs.firstOrNull { SongNames.sameVersion(metadata.title, it.textAt("title")) }
                ?: songs.filter { geniusAlternateTitle(metadata, it.textAt("title")) }.distinctBy { it.optString("path") }.singleOrNull()
                ?: return@answeredOr Lyrics.None
            if (song.optBoolean("instrumental")) return@answeredOr Lyrics.Instrumental
            val path = song.nonBlankString("path")?.takeIf { it.startsWith('/') } ?: return@answeredOr Lyrics.None
            val page = GENIUS_URL.toHttpUrl().newBuilder().encodedPath(path).build()
            geniusWords(browserPage(page.toString()), song.optString("title"))?.let { Lyrics.Found(it, source = GENIUS) } ?: Lyrics.None
        }
    } ?: Lyrics.Unavailable

    /** Genius may put a Latin name after the original script, with one letter misspelled. */
    private fun geniusAlternateTitle(song: MusicMetadata, title: String): Boolean {
        val parts = GENIUS_ALTERNATE_TITLE.matchEntire(title) ?: return false
        val native = parts.groupValues[1]
        if (native.codePoints().noneMatch { Character.isLetter(it) && Character.UnicodeScript.of(it) != Character.UnicodeScript.LATIN }) return false
        if (SongNames.saysAnotherVersion(title, song.title, song.artist)) return false
        val wanted = SongNames.normalize(song.title)
        val alternate = SongNames.normalize(parts.groupValues[2])
        if (!GENIUS_LATIN_NAME.matches(wanted)) return false
        if (wanted == alternate) return true
        return wanted.length in GENIUS_FUZZY_LENGTH..GENIUS_MAX_TITLE && SongNames.oneEditApart(wanted, alternate)
    }

    /**
     * The words in a Genius page's boxes of lyrics, without the name it opens them with, "Song Lyrics",
     * and the verse tags between, "[Chorus: Artist]". Null when there are none.
     */
    private fun geniusWords(page: String, title: String): String? {
        // A box of lyrics starts with the page's language menu ("Translations", "Romanization") and the name it opens with,
        // all marked as not part of the words.
        val body = withoutGeniusNotWords(page)
        val boxes = geniusBoxes(body).filter { it.isNotBlank() }.joinToString("\n")
        val text = ChordFinder.unescape(withoutTags(boxes.replace(letrasBreak, "\n")))
        val lines = text.lines().map { it.trim() }
        // The first box opens with the song's name and "Lyrics", and maybe how the page calls it.
        val opening = lines.firstOrNull()?.takeIf { it.startsWith(title) && " Lyrics" in it }
        val words = lines.drop(if (opening != null) 1 else 0).filterNot { geniusTag.matches(it) }
            .joinToString("\n").replace(blankLines, "\n\n").trim()
        return words.takeIf(SyncedLyrics::couldBeSung)
    }

    /** A page that only answers a request that looks like a browser's. */
    private suspend fun browserPage(url: String): String {
        val request = Request.Builder().url(url).asPhoneBrowser().get().build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw IOException("Page returned ${response.code}")
            response.body.stringAtMost()
        }
    }

    /**
     * The words on YouTube Music's lyrics page, each line with when it starts if they're timed; a
     * note, "♪", where nothing is sung. Null when the page has none, e.g. "Lyrics not available".
     */
    private fun youTubeMusicWords(page: JSONObject): Lyrics.Found? {
        val data = page.optJSONObject("contents")?.optJSONObject("elementRenderer")?.optJSONObject("newElement")?.optJSONObject("type")
            ?.optJSONObject("componentType")?.optJSONObject("model")?.optJSONObject("timedLyricsModel")?.optJSONObject("lyricsData")
            ?.optJSONArray("timedLyricsData") ?: return null
        val all = data.objects()
        val texts = all.map { line -> line.nonBlankString("lyricLine").orEmpty().trim().takeUnless(SyncedLyrics::isMusicMark).orEmpty() }
        val words = texts.filter { it.isNotEmpty() }.joinToString("\n")
        if (!SyncedLyrics.couldBeSung(words)) return null
        val starts = all.mapNotNull { it.optJSONObject("cueRange")?.optString("startTimeMilliseconds").orEmpty().let(SyncedLyrics::millis) }
        if (starts.size < all.size) return Lyrics.Found(words, source = YOUTUBE_MUSIC)
        return Lyrics.Found(words, SyncedLyrics.withPauses(texts.zip(starts) { text, start -> LyricLine(start, text) }.sortedBy { it.timeMs }), source = YOUTUBE_MUSIC)
    }

    /** NetEase's words timed word by word, spelled as [lrc] spells them, without credits; null when it hasn't them so. */
    private fun netEaseWordByWord(yrc: String, lrc: String, song: MusicMetadata): Lyrics.Found? {
        val lines = SyncedLyrics.parseWordByWord(yrc).withoutNetEaseExtras(song) { it.text }.withoutOpeningMoments()
        if (lines.isEmpty()) return null
        val sung = netEaseLines(lrc.lines().filterNot { tooManyMarks.containsMatchIn(it) }.joinToString("\n"), song).filterNot { lrcTag.matches(it.text) }
        val repaired = lines.withLettersOf(sung)
        return Lyrics.Found(repaired.joinToString("\n") { it.text }, repaired, source = NETEASE)
    }

    /**
     * NetEase's words. A mark such as "[Instrumental]" and nothing sung is an instrumental. Words it
     * keeps garbled are none, so another site's are looked for, even when a mark is among them.
     */
    private fun netEaseRead(lrc: String, yrc: String, song: MusicMetadata, recordingMs: Long?): Lyrics {
        val sheets = listOfNotNull(netEaseWordByWord(yrc, lrc, song), netEaseWords(lrc, song))
        // More words than any song has are no song's.
        val sung = sheets.filter { !readAsGbk(it.words) && SyncedLyrics.couldBeSung(it.words) }.map { it.copy(lengthMs = recordingMs) }
        val first = sung.firstOrNull()
        return when {
            // One sung past the song's end, as another recording's is, gives way to one that isn't.
            first != null -> sung.drop(1).firstOrNull { !fits(first, song) && it.lines.isNotEmpty() && fits(it, song) } ?: first
            sheets.isEmpty() && hasInstrumentalMark(lrc, yrc) -> Lyrics.Instrumental
            else -> Lyrics.None
        }
    }

    /** Whether [lrc], or NetEase's word-by-word [yrc], has a line that only marks an instrumental. */
    private fun hasInstrumentalMark(lrc: String, yrc: String): Boolean {
        val timed = SyncedLyrics.parse(lrc).map { it.text }
        val lines = if (timed.isNotEmpty()) timed else lrc.lines()
        return (lines + SyncedLyrics.parseWordByWord(yrc).map { it.text }).any(::isInstrumentalMark)
    }

    /** NetEase's words, without the credits, such as "作词 : …", it puts first or last; null for none. */
    private fun netEaseWords(lrc: String, song: MusicMetadata): Lyrics.Found? {
        val lines = SyncedLyrics.withPauses(SyncedLyrics.parse(lrc).withoutNetEaseExtras(song) { it.text })
        val words = netEaseLines(lrc, song).joinToString("\n") { it.text }.trim()
        if (words.isEmpty()) return null
        return Lyrics.Found(words, lines, source = NETEASE)
    }

    /** The lines of NetEase's [lrc] sung, without its tags and credits: those with timings, or all when none has one. */
    private fun netEaseLines(lrc: String, song: MusicMetadata): List<NetEaseLine> {
        val lines = if (lrc.lineSequence().any(SyncedLyrics::isTimed)) SyncedLyrics.parse(lrc).map { NetEaseLine(it.text, it.timeMs) } else lrc.lines().map { NetEaseLine(it) }
        return lines.withoutNetEaseExtras(song) { it.text }
    }

    /** What the service said, or null when it said something that isn't a list of answers. */
    private suspend fun answersFor(metadata: MusicMetadata): List<Answer>? = answersAt(
        SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("track_name", metadata.title)
            .addQueryParameter("artist_name", metadata.artist)
            .build().toString()
    )

    /** What LRCLIB found for the words [said], wherever in a song's names they are; null as [answersFor]. */
    private suspend fun answersFor(said: String): List<Answer>? =
        answersAt(SEARCH_URL.toHttpUrl().newBuilder().addQueryParameter("q", said).build().toString())

    private suspend fun answersAt(url: String): List<Answer>? {
        // LRCLIB answers with a plain list of what it found. Its errors come back as an object
        // naming itself, which is no list of answers, so the difference between "none" and
        // "wouldn't answer" rests on it.
        val list = parse(url) as? JSONArray ?: return null
        return list.objects().mapNotNull(Answer::of).take(MOST_COPIES)
    }

    /** A same-length cover can still be by someone else. Check the reading of an alternate credit. */
    private fun sameArtistInLatin(one: String, other: String): Boolean {
        val first = Normalizer.normalize(one, Normalizer.Form.NFKC)
        val second = Normalizer.normalize(other, Normalizer.Form.NFKC)
        if (first.hasLatin() == second.hasLatin()) return false
        val (latin, original) = if (first.hasLatin()) first to second else second to first
        val reading = when {
            original == "パイパー" -> "Piper" // NetEase uses the Japanese spelling of the band's name.
            original.hasHangul() -> Readings.romaja(original)
            original.hasJapanese() -> Readings.romaji(original)
            else -> return false
        }
        return SongNames.normalize(latin) == SongNames.normalize(reading)
    }

    /** NetEase's answer at [url], asked once in a lookup however many of its names ask for it. */
    private suspend fun fromNetEaseOnce(url: String): Any =
        (currentCoroutineContext()[Answers] ?: Answers()).of(url) { parse(url, NETEASE_REFERER) }

    /** What each address answered in one lookup, and the [copies] of the words found in it. */
    private class Answers : AbstractCoroutineContextElement(Answers) {
        companion object Key : CoroutineContext.Key<Answers>

        val copies = ConcurrentLinkedQueue<Lyrics.Found>()

        @Volatile
        private var cover: MusicMetadata? = null

        /** The words found from now on are of the song [cover] covers, as it has none of its own: they say so if the time runs out. */
        fun isForTheCover(cover: MusicMetadata?) {
            this.cover = cover
        }

        fun keep(found: Lyrics.Found) {
            copies.add(told(found))
        }

        /** [found], saying so when it's of the song the cover covers. */
        private fun told(found: Lyrics.Found) = cover?.let { ofTheOriginal(found, it) } ?: found

        /** The recording's names LRCLIB's copies mark instrumental under. */
        val marked = ConcurrentLinkedQueue<String>()

        /** Whether words were found under one of the recording's names that isn't [marked]. */
        @Volatile
        private var named = false

        /** Whether the store files the recording under a genre in [WORDLESS_GENRES] (Issue #921). */
        @Volatile
        var wordless = false

        /**
         * The words LRCLIB has while the store is asked which of its copies is the song's: shown only if the time runs out before
         * it says.
         */
        @Volatile
        var unsure: Lyrics.Found? = null

        /** The best timed of the words found so far, any for a recording as long as [song] first. */
        fun bestSeen(song: MusicMetadata): Lyrics =
            (copies + listOfNotNull(unsure?.let(::told))).maxWithOrNull(compareBy({ it.timedFor(song.lengthMs) }, { timing(it) })) ?: Lyrics.Unavailable

        /**
         * What was [picked] for [song], or the best of the words seen when that says nothing or the time ran out, [late], which it
         * only does while there are no words to show: one place that never answers doesn't take away what another found long
         * before, under any of the song's names.
         */
        fun known(picked: Lyrics, song: MusicMetadata, late: Boolean): Lyrics =
            if (late || picked == Lyrics.Unavailable) bestSeen(song) as? Lyrics.Found ?: picked else picked

        fun note(title: String, marks: Marks, answer: Lyrics) {
            if (marks.marked) marked.add(title) else if (answer is Lyrics.Found) named = true
            if (marks.wordless) wordless = true
        }

        /**
         * Whether LRCLIB marks the recording played as [title] instrumental: under that name, or under another of
         * its names with no words found under the rest, as a sung song may have a name an instrumental has too.
         */
        fun marks(title: String) = title in marked || (marked.isNotEmpty() && !named)

        private val answers = mutableMapOf<String, CompletableDeferred<Any>>()

        suspend fun of(url: String, ask: suspend () -> Any): Any {
            val mine = CompletableDeferred<Any>()
            val asked = synchronized(answers) { answers.putIfAbsent(url, mine) }
            if (asked != null) return asked.await()
            return try {
                ask().also { mine.complete(it) }
            } catch (e: Throwable) {
                // Not answered: asked again by whoever needs it next.
                synchronized(answers) { answers.remove(url) }
                mine.completeExceptionally(IOException("Not answered", e))
                throw e
            }
        }
    }

    /** Whether LRCLIB's copies, or the store's genre, under one name mark the recording instrumental: see [noOneSings]. */
    private class Marks : AbstractCoroutineContextElement(Marks) {
        companion object Key : CoroutineContext.Key<Marks>

        @Volatile
        var marked = false

        @Volatile
        var wordless = false
    }

    private suspend fun parse(url: String, referer: String? = null): Any {
        val request = Request.Builder().url(url)
            // NetEase only answers a request that seems to come from its own site.
            .apply { referer?.let { header("Referer", it) } }
            // LRCLIB turns away a request that doesn't say who it is, answering with an error page
            // rather than lyrics, so it names the app and leaves a way to be told about a problem.
            .header("User-Agent", "Crosstune/$versionName (https://github.com/astrovm/crosstune)")
            .get()
            .build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw IOException("Lyrics service returned ${response.code}")
            JSONTokener(response.body.stringAtMost()).nextValue()
        }
    }

    /** One answer: whose song it claims to be, and its words. */
    private class Answer(val title: String, val artist: String, private val json: JSONObject) {
        /** The album it's on, or nothing when it doesn't say. */
        private val album = json.nonBlankString("albumName").orEmpty()

        fun isFullCredit(song: MusicMetadata): Boolean =
            SongNames.sameName(title, song.title) &&
                SongNames.artistNames(artist).map(SongNames::normalize) == SongNames.artistNames(song.artist).map(SongNames::normalize)

        /**
         * Whether [said], a title in one piece, is this answer's artist and song together, either way
         * around; or, in two pieces, one is its song and the other its artist.
         */
        fun namedBy(said: List<String>): Boolean {
            val (first, second) = said.first() to said.last()
            if (said.size > 1) return (SongNames.same(title, first) && SongNames.sameArtist(artist, second)) || (SongNames.same(title, second) && SongNames.sameArtist(artist, first))
            val whole = SongNames.normalize(first)
            val (song, by) = SongNames.normalize(title) to SongNames.normalize(artist)
            return song.isNotEmpty() && by.isNotEmpty() && (whole == by + song || whole == song + by)
        }

        /**
         * Its plain words, read once, as they're asked for again and again while the copies are compared. Anyone can send a copy,
         * so more than a song could have are none.
         */
        private val plainWords by lazy {
            (json.opt("plainLyrics") as? String)?.let(::withoutNamesHeader)?.trim()?.takeIf(SyncedLyrics::couldBeSung)
        }

        fun plain(): String? = plainWords

        /** Whether it says the song has no words. */
        fun instrumental(): Boolean = json.optBoolean("instrumental")

        /** Whether it has any words, or says the song has none. */
        fun saysSomething(): Boolean = plain() != null || synced().isNotEmpty() || instrumental()

        /** How long the recording it's for lasts, when it says. */
        fun lengthMs(): Long? = (json.opt("duration") as? Number)?.toDouble()?.let { (it * 1000).toLong() }?.takeIf { it > 0 }

        /** Its timed words, read once, as they're asked for again and again while the copies are compared. */
        private val syncedLines by lazy {
            (json.opt("syncedLyrics") as? String)?.let { SyncedLyrics.withPauses(SyncedLyrics.parse(it)) }?.takeIf { TimingEvidence.usable(it, lengthMs()) }.orEmpty()
        }

        /** The words with when each line is sung, empty when it has none timed. */
        fun synced(): List<LyricLine> = syncedLines

        /**
         * Its lines are timed for a recording as long as [playingMs]: words timed past its end are another's, whether LRCLIB says how
         * long that one is or not.
         */
        fun canFollow(playingMs: Long): Boolean =
            endIn(synced(), playingMs) && lengthMs().let { it == null || abs(it - playingMs) <= SAME_LENGTH_MS }

        /**
         * The very song asked about, name for name. A title compared without its edition tag would
         * make a remaster the same song as the plain recording, so [SongNames.sameName] is used on
         * its own here and no tag is taken off: when both this and a plain-titled answer are there,
         * the plain one wins. [belongsTo] takes the tag off, so no song's words are lost over it.
         */
        fun isExact(metadata: MusicMetadata) =
            SongNames.sameName(title, metadata.title) && SongNames.sameArtist(artist, metadata.artist)

        /**
         * The very recording, name for name but for a guest or remaster tag, so not "Song (Inst.)" for "Song (feat.
         * Guest)"; by its artist, not one whose name holds theirs, "Band Piano Tribute"; and as long, when both say.
         * An album of instrumentals names its tracks as the sung ones. On that same album a copy may add
         * an instrumental tag to the title, as LRCLIB does for "Accordian". [artists] are [metadata]'s, as
         * [SongNames.artists] reads them, read once for all the copies.
         */
        fun isRecording(metadata: MusicMetadata, artists: Set<String>): Boolean {
            if (SongNames.artists(artist).none { it in artists }) return false
            val playedAlbum = metadata.instrumentalAlbum
            val sameInstrumentalAlbum = sameInstrumentalAlbum(metadata)
            // A copy with no album says nothing against the played one: it goes by its length and title, as it always did.
            val albumsMatter = playedAlbum != null || SongNames.albumOfInstrumentals(album)
            if (album.isNotBlank() && albumsMatter && !sameInstrumentalAlbum) return false
            val sameTitle = SongNames.same(title, metadata.title)
            if (!sameTitle && !(sameInstrumentalAlbum && addsInstrumentalTagTo(metadata.title))) return false
            val copyMs = lengthMs() ?: return true
            val playingMs = metadata.lengthMs ?: return true
            return abs(copyMs - playingMs) <= SAME_LENGTH_MS
        }

        /** Whether this copy's album matches [metadata]'s named instrumental album. */
        fun sameInstrumentalAlbum(metadata: MusicMetadata): Boolean {
            val playedAlbum = metadata.instrumentalAlbum ?: return false
            return RecordingKey.sameAlbum(playedAlbum, album)
        }

        /** LRCLIB may add its instrumental tag after the title the album uses. */
        private fun addsInstrumentalTagTo(played: String): Boolean {
            val name = Normalizer.normalize(SongNames.withoutEditionTag(title), Normalizer.Form.NFKC).trim()
            val bracket = bracketTags(name, TitleDelimiters.normalizedOpens, TitleDelimiters.normalizedCloses).lastOrNull()?.takeIf { it.last == name.lastIndex }
            val start = bracket?.first
                ?: name.indices.lastOrNull { name[it] in TitleDelimiters.tagDashes && isBetweenSpaces(name, it) }
                ?: return false
            val prefix = name.substring(0, start)
            if (!SongNames.same(prefix, played)) return false
            val tag = name.substring(start + 1, bracket?.last ?: name.length).trim()
            // The tag may name the version as instrumental. A tag like "Instrumental Remix" also names a different mix.
            val words = instrumentalTagWord.matchesIn(SongNames.unaccented(tag)).map(MatchResult::value)
                .filterNot { it in INSTRUMENTAL_VERSION_WORDS }.toList()
            if (words.size != 1 && words != listOf("off", "vocal")) return false
            // Check the original title: stripping edition tags can remove a singer credited after this tag.
            // LRCLIB joins "Off-Vocal" with a hyphen, which the title reader would treat as a second dash.
            val credited = Normalizer.normalize(title, Normalizer.Form.NFKC).replace("off-vocal", "off vocal", ignoreCase = true)
            return SongNames.saysInstrumental(credited, artist)
        }

        /**
         * The same song, near enough: LRCLIB credits an artist as others do, so "Randy" is in
         * "Randy Nota Loca", and a title in another script is written out in letters.
         */
        fun belongsTo(metadata: MusicMetadata) =
            (SongNames.wordsMatch(title, metadata.title) || SongNames.sameVersion(metadata.title, title, album)) &&
                SongNames.leadInside(artist, SongNames.withGuests(metadata.artist, metadata.title))

        /** The lead artist alone can have another take just as long, even a live remix of a remix. */
        fun sameTake(metadata: MusicMetadata): Boolean {
            if (!SongNames.sameVersion(metadata.title, title, album)) return false
            if (namesTake(title, metadata.title)) return false
            return takeLabels(metadata.title, album = false).containsAll(takeLabels(album, album = true))
        }

        companion object {
            private val albumLabels = setOf(
                "live", "envivo", "aovivo", "endirecto", "unplugged", "remix",
                "acoustic", "acustico", "acustica", "karaoke", "instrumental", "demo"
            )
            private val venues = listOf("live at ", "live in ", "live from ")

            // Read all the tags, so a remaster or single tag cannot hide a live take or remix.
            // An album can itself be called "En Vivo". A song called "Live Forever" has no version tag.
            private fun takeLabels(name: String, album: Boolean): Set<String> {
                val text = SongNames.withoutFeaturing(name).trim()
                // A suffix like "24-bit Remaster" may itself contain a hyphen.
                val bare = SongNames.bareTitle(SongNames.withoutEditionTag(text))
                val nameOnly = bare.lowercase()
                val isLabel = album && (SongNames.normalize(bare) in albumLabels || venues.any(nameOnly::startsWith))
                val notes = if (isLabel) text else text.removePrefix(bare)
                return SongNames.words(notes).mapNotNullTo(mutableSetOf()) { word ->
                    when (word) {
                        in SongNames.liveWords -> "live"
                        "acoustic", "acustico", "acustica" -> "acoustic"
                        "remix", "unplugged", "karaoke", "instrumental", "demo" -> word
                        else -> null
                    }
                }
            }

            fun of(json: JSONObject?): Answer? {
                if (json == null) return null
                val title = (json.opt("trackName") as? String)?.trim().orEmpty()
                val artist = (json.opt("artistName") as? String)?.trim().orEmpty()
                if (title.isEmpty() || artist.isEmpty()) return null
                return Answer(title, artist, json)
            }
        }
    }

    internal companion object {
        // Compare the two titles alone. An artist called Live must not hide a live recording.
        private fun namesTake(title: String, other: String) =
            SongNames.saysAnotherVersion(SongNames.withoutEditionTag(title), other, "")

        const val TIMEOUT_MS = 5_000L
        const val TOTAL_TIMEOUT_MS = 30_000L
        const val LRCLIB_TIMEOUT_MS = 12_000L
        const val TRIES = 5

        const val SEARCH_URL = "https://lrclib.net/api/search"

        /** How many of a title's other parts are asked about with its first, as its artist; the song's singers come early. */
        private const val MAX_TITLE_PARTS = 3
        private const val MAX_LABEL_CREDITS = 4
        private const val MIN_LINE_LETTERS = 10
        private const val MIN_LINE_WORDS = 3
        private const val FILM_UPLOAD_PARTS = 4
        private const val SONG_WITH = " Song With "
        private const val LYRICS_WORD = " Lyrics"
        private const val MIN_SOUNDTRACK_PREFIX_WORDS = 2
        private const val MIN_SOUNDTRACK_PREFIX_LETTERS = 6
        private const val MASTER_TAG_LENGTH = 14
        private const val MASTER_YEAR_END = 6

        private fun isLanguageLyrics(tail: String): Boolean {
            if (!tail.startsWith(SONG_WITH, ignoreCase = true) || !tail.endsWith(LYRICS_WORD, ignoreCase = true)) return false
            return tail.substring(SONG_WITH.length, tail.length - LYRICS_WORD.length).all(Char::isLetter)
        }

        private val SOUNDTRACK_ALTERNATE_WORDS = setOf("reprise", "version", "part", "pt")

        private fun isSoundtrackPrefix(trackName: String, song: String): Boolean {
            val name = trackName.trim()
            val letterWords = name.split(whitespace).count { it.any(Char::isLetter) }
            if (letterWords < MIN_SOUNDTRACK_PREFIX_WORDS && name.count(Char::isLetter) < MIN_SOUNDTRACK_PREFIX_LETTERS) return false
            if (!song.startsWith("$name ", ignoreCase = true)) return false
            val tail = song.substring(name.length)
            return !SongNames.saysAnotherVersion(tail, "", "") && SongNames.words(tail).none { it in SOUNDTRACK_ALTERNATE_WORDS }
        }

        private fun masterTag(title: String): String? =
            title.takeLast(MASTER_TAG_LENGTH).takeIf {
                it.startsWith(" (") && it.endsWith(" Master)") && it.substring(2, MASTER_YEAR_END).all { c -> c in '0'..'9' }
            }

        const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"
        const val ITUNES_LOOKUP_URL = "https://itunes.apple.com/lookup"
        const val LETRAS_URL = "https://www.letras.com/"
        const val APPLE_MUSIC_SONG_URL = "https://music.apple.com/us/song/"
        const val LETRAS_SEARCH_URL = "https://solr.sscdn.co/letras/m1/"
        const val LETRAS_INSTRUMENTAL = "instrumental-lyric"
        const val LETRAS_SONG = "2"
        /**
         * The iTunes Store genres whose songs measured as having no words, across the reports of songs no
         * service had words for: every one in these genres was an instrumental, a piano piece, a quartet, an
         * organ trio or rain. Rap, Latin and Pop ones, which do, are never among them.
         */
        @JvmField val WORDLESS_GENRES = setOf("Classical", "New Age", "Jazz", "Latin Jazz", "Bop")

        /** An artist's genre is the store's finer one for a jazz player: "Mainstream Jazz", where their songs are "Jazz". */
        @JvmField val WORDLESS_ARTIST_GENRES = WORDLESS_GENRES + "Mainstream Jazz"

        private val WORDLESS_ALBUM_GENRES = WORDLESS_GENRES + "Instrumental"

        /** 39 is XXXIX. 40 is XL, and a movement index doesn't go that high. */
        private const val MAX_MOVEMENT = 39

        /** Parts that write [MAX_MOVEMENT] and below, largest first. */
        private val ROMAN_PARTS = listOf("X" to 10, "IX" to 9, "V" to 5, "IV" to 4, "I" to 1)

        private val ROMAN_VALUES = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)

        /**
         * A movement index at the start of a title or after a colon: "1. Allegro", "Op. 3: IV. Allegro".
         * The period keeps a pronoun, "I Want You", and a work number, "Op. 3", from being read as one.
         */
        private val MOVEMENT_INDEX = phoneRegex("""(^|:\s*)(\d{1,2}|[IVXLCDM]{1,7})\.(?=\s)""", RegexOption.IGNORE_CASE)
        private const val GENIUS_FUZZY_LENGTH = 7
        private const val GENIUS_MAX_TITLE = 256
        private val GENIUS_LATIN_NAME = phoneRegex("[a-z0-9]+")
        private val GENIUS_ALTERNATE_TITLE = phoneRegex("""^([^()]++)\(([^()]++)\)""")
        const val GENIUS_URL = "https://genius.com/"
        const val GENIUS_SEARCH_URL = "https://genius.com/api/search/multi"

        // Where words came from, as reports name them.
        const val LRCLIB = "lrclib"

        /** Said after the source of a cover's words that are the original's. */
        const val OF_THE_ORIGINAL = ", the original's"

        /**
         * [found], as the words of the song [cover] covers: timed only when that recording is as long as this one, as a cover is
         * sung in its own time.
         */
        private fun ofTheOriginal(found: Lyrics.Found, cover: MusicMetadata): Lyrics.Found {
            val asLong = found.lengthMs != null && cover.lengthMs != null && found.timedFor(cover.lengthMs)
            return found.copy(lines = if (asLong) found.lines else emptyList(), source = "${found.source}$OF_THE_ORIGINAL")
        }

        /** How a source names the place its words borrowed their timing from. */
        const val TIMED_BY = ", timed by "

        /**
         * Whether words kept as [json] have borrowed times: said so, or, kept before that was, timed by
         * LRCLIB as their source says. Lines put back by another sheet's then can't be told apart.
         */
        fun keptBorrowed(json: JSONObject, source: String?) = json.optBoolean("borrowed") || source?.contains(TIMED_BY) == true

        /** How many of the iTunes Store's songs of a name are asked for, to tell whose it first was. */
        private const val SONGS_OF_A_NAME = 50

        /**
         * How many of them its first singer has, and how many times as many as anyone else: measured,
         * Evanescence has 10 "Bring Me to Life"s to Halocene's 3, Bronski Beat 20 "Smalltown Boy"s to 3,
         * and no one is that far ahead for "Hello" (4 to 3), "Home" (3 to 3) or "Creep" (6 to 5).
         */
        private const val MIN_FIRST_SINGER_SONGS = 5
        private const val FIRST_SINGER_LEAD = 3
        const val YOUTUBE_MUSIC = "youtube_music"
        const val NETEASE = "netease"
        const val LETRAS = "letras"
        const val GENIUS = "genius"
        const val LETRAS_BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        val letrasWords = PageParts(phoneRegex("""<div class="lyric-content"""), phoneRegex("</div>"), tagEnd = "\">")

        /** The same box as Letras sends it to a computer's browser. */
        val letrasDesktopWords = PageParts(phoneRegex("""<div class="lyric-original"""), phoneRegex("</div>"), tagEnd = "\">")

        /**
         * On a page with Letras's own translation beside the song, the song's words, after its name, as main's
         * `<div class="lyric-translation-left">\s*(?:<strong>.*?</strong>)?(.*?)</div>` read them: after the name only when
         * a `</div>` follows it, and up to the first `</div>`.
         */
        fun letrasOriginal(page: String): String? {
            val open = page.indexOf(LETRAS_LEFT).orNone() ?: return null
            val words = spacesEnd(page, open + LETRAS_LEFT.length)
            if (page.startsWith(STRONG, words)) {
                // From the `<strong>`, which isn't a `</strong>`.
                val nameEnd = page.indexOf(STRONG_END, words).orNone()?.plus(STRONG_END.length)
                nameEnd?.let { page.indexOf(BOX_END, it).orNone() }?.let { return page.substring(nameEnd, it) }
            }
            val end = page.indexOf(BOX_END, words).orNone() ?: return null
            return page.substring(words, end)
        }

        private const val LETRAS_LEFT = """<div class="lyric-translation-left">"""
        private const val STRONG = "<strong>"
        private const val STRONG_END = "</strong>"
        private const val BOX_END = "</div>"
        private val letrasAd = phoneRegex("""<div id="pub_""")
        internal val geniusNotWords = PageParts(phoneRegex("""<div\b"""), null, holds = "data-exclude-from-selection=\"true\"")
        internal val geniusBox = PageParts(phoneRegex("""<div\b"""), null, holds = "data-lyrics-container=\"true\"")
        private val geniusTag = phoneRegex("""^\[[^\]]*]""")

        /** [page] without the ads Letras puts between a song's verses, each a box of boxes, taken out whole. */
        internal fun withoutLetrasAds(page: String): String =
            withoutBoxes(page, letrasAd.matchesIn(page).map { it.range.first }) { window -> letrasAd.find(window)?.range?.first }

        /** [page] without the boxes Genius marks as not part of a song's words, its language menu and the name it opens with. */
        internal fun withoutGeniusNotWords(page: String): String =
            withoutBoxes(page, geniusNotWords.allIn(page).map { it.whole.first }) { window -> geniusNotWords.firstIn(window)?.whole?.first }

        /**
         * What's in each of [body]'s boxes of lyrics, to where it closes, or to the end where it doesn't. A box whose tag
         * ends on the `>` of a `</div>`, `<div data-lyrics-container="true"</div>`, closes there, as main counted, so it
         * has no words, where main threw. A box inside another is in its words already, so it isn't read again: main read
         * it again, and on a page of boxes that never close, each to the end, that was time and memory squared.
         */
        internal fun geniusBoxes(body: String): Sequence<String> = sequence {
            val tags = BoxTags(body)
            var read = 0
            for (box in geniusBox.allIn(body)) {
                if (box.whole.first < read) continue
                val words = box.whole.last + 1
                read = (tags.closing(tags.at(box.whole.first)) ?: body.length).coerceAtLeast(words)
                yield(body.substring(words, read))
            }
        }

        /**
         * [page] without each box that starts where [openings] says, the first again and again, and all that's inside it,
         * as main took them out: from the first opening on the page left, to the `</div>` where as many have closed as
         * opened since. A box that never closes ends it: it and all after it stay. [openings] are where one opens on
         * [page], in order; [joined] finds where one opens in a short text, as a cut can join a `<di` to a `v` after it.
         * Each opening and each tag is looked for once, so a page of boxes is read in time in step with it, where main
         * looked again from the start of the page for each.
         */
        private fun withoutBoxes(page: String, openings: Sequence<Int>, joined: (String) -> Int?): String {
            val tags = BoxTags(page)
            val kept = StringBuilder()
            val opens = openings.iterator()
            var from = 0
            var next = -1
            val nextCloses = NextFound(page, ">")
            while (true) {
                // One a cut made is first, as all before the cut opened none. It opens before the cut and ends after.
                val tail = minOf(kept.length, JOIN_REACH)
                // To the next `>`, which it takes: the opening's tag ends on it, or the opening ends before it.
                val window = kept.substring(kept.length - tail) + page.substring(from, minOf(page.length, nextCloses.from(from) + 1))
                val across = joined(window)?.takeIf { it < tail }
                if (across != null) {
                    val end = tags.endFrom(tags.firstFrom(from)) ?: break
                    kept.setLength(kept.length - tail + across)
                    from = end
                    continue
                }
                while (next < from) next = if (opens.hasNext()) opens.next() else return kept.append(page, from, page.length).toString()
                val end = tags.end(tags.at(next)) ?: break
                kept.append(page, from, next)
                from = end
            }
            return kept.append(page, from, page.length).toString()
        }

        /** How far before a cut a box's opening can start and still be one only once the cut joins it, `<div id="pub_` less a letter. */
        private const val JOIN_REACH = 12

        /** Someone credited on an Apple Music song page, and their roles. */
        private val credit = phoneRegex(""""name":"([^"]+)","roleNames":\[([^\]]*)]""")
        private val writerRole = phoneRegex("Songwriter|Composer|Lyricist")
        private val letrasStanza = phoneRegex("""(?:<br\s*/?>\s*)?</p>\s*<p>""")
        private val letrasBreak = phoneRegex("""<br\s*/?>""")
        private val blankLines = phoneRegex("""\n{3,}""")
        const val NETEASE_SEARCH_URL = "https://music.163.com/api/search/get"
        const val NETEASE_LYRIC_URL = "https://music.163.com/api/song/lyric"
        const val NETEASE_REFERER = "https://music.163.com/"

        /**
         * Bumped when words kept from before should be looked up again, the words kept as shown too: 8 for Japanese songs NetEase writes
         * with China's kanji, and words in romaji found under a song's name in Latin letters; 11 for
         * Korean songs found in Latin letters; 12 for Korean words NetEase keeps garbled; 13 for commas it keeps as apostrophes, and the notes it opens with for a moment;
         * 14 for untimed words kept before the other title names were checked for timings; 15 for lines timed late and rushed; 16 for spaces and name capitals in saved words;
         * 17 for a song's words kept for an instrumental recording of it; 18 to check alternate NetEase artist credits again; 20 for the
         * letters NetEase's word-by-word words lose, such as í (report 190).
         */
        const val CACHE_VERSION = 26
        private const val INSTRUMENTAL_ALBUM_CACHE_VERSION = 27
        private const val INITIALS_CACHE_VERSION = 28
        private const val LEAD_ARTIST_CACHE_VERSION = 29

        // The first credit checks applied to requests naming multiple artists only.
        private val beforeGuestCheck = 25 downTo 20

        fun cacheVersion(song: MusicMetadata) = when {
            SongNames.leadArtist(song.artist) != null -> LEAD_ARTIST_CACHE_VERSION
            song.instrumentalAlbum != null -> INSTRUMENTAL_ALBUM_CACHE_VERSION
            localInitials(song) != null -> INITIALS_CACHE_VERSION
            else -> CACHE_VERSION
        }

        private fun localInitials(song: MusicMetadata): String? =
            if (RecordingKey.localFile(song)) LabelTitles.initials(song.title, song.artist) else null

        private const val BEFORE_NETEASE_ARTIST_CHECK = 17
        private const val BEFORE_NETEASE_LETTERS = 18
        private const val BEFORE_NETEASE_LETTERS_ON_INSTRUMENTAL_ALBUMS = 19

        /** Every version words are kept under that's still shown, offline, the newest first. */
        private val keptVersions = LEAD_ARTIST_CACHE_VERSION downTo 15

        /** The versions [song]'s words may be kept under from before, the newest first: NetEase's are checked again, others still do. */
        private fun keptBefore(song: MusicMetadata) = listOf(beforeNetEaseLetters(song), BEFORE_NETEASE_ARTIST_CHECK)

        private fun beforeNetEaseLetters(song: MusicMetadata) =
            if (song.instrumentalAlbum == null) BEFORE_NETEASE_LETTERS else BEFORE_NETEASE_LETTERS_ON_INSTRUMENTAL_ALBUMS

        /** The lyrics cache when the app first kept sung readings. Older sheets can't have a matching answer. */
        private const val FIRST_SUNG_LYRICS_CACHE = 6

        /**
         * [found] without what's since learned to be left out: a site's ad, a mark where nothing is sung, "♪", and a note on how the song is played,
         * "（repeat and fade）", from any site, and what NetEase's contributors add; a song a site keeps in capitals, in sentence case. Words kept from before
         * get each fix too, with no need to look them up again.
         */
        fun cleaned(found: Lyrics.Found, song: MusicMetadata, copies: List<Lyrics.Found> = emptyList()): Lyrics.Found {
            val spacing = LyricSpacing(copies.map { it.words } + found.words)
            val spaced = found.copy(words = spacing.apply(found.words), lines = found.lines.map { line ->
                line.copy(text = spacing.apply(line.text), words = line.words.zip(spacing.apply(line.words.map { it.text }, line.text)) { word, text -> word.copy(text = text) })
            })
            val netEase = spaced.source?.startsWith(NETEASE) == true
            // A whole song in capitals, as some sites keep it, reads as it's written elsewhere: in sentences.
            val shouting = needsSentenceCase(spaced.words.ifBlank { spaced.lines.joinToString("\n") { it.text } })
            if (!netEase && !shouting && !hasAdOrBreak(spaced)) return if (spaced == found) found else spaced
            // Where NetEase's contributors wrote apostrophes escaped, their commas are apostrophes: "friend' and he\'s back".
            val commas = netEase && "\\'" in spaced.words
            fun mend(text: String) = mended(if (commas) text.replace(apostropheForComma, ",") else text)
            fun <T> List<T>.clean(text: (T) -> String) = filterNot { SyncedLyrics.isSitesAd(text(it)) }.let { if (netEase) it.withoutNetEaseExtras(song, text) else it }
            val words = spaced.words.lines().map(::mend).mapNotNull(::withoutNotesOrMarks)
                .clean { it }.joinToString("\n").trim()
            val lines = spaced.lines.map { line -> line.copy(text = mend(line.text), words = line.words.map { it.copy(text = mend(it.text)) }) }
                .mapNotNull(::withoutNotesOrMarks)
                .clean { it.text }
            val kept = spaced.copy(words = words, lines = SyncedLyrics.withPauses(lines))
            return if (shouting) restoredCase(inSentenceCase(kept), (copies.map { it.words } + spaced.words).map(::caseEvidence)) else kept
        }

        /** [line] without its performance notes; null when they, or a mark for the music, are all there is. */
        private fun withoutNotesOrMarks(line: String): String? =
            withoutPerformanceNotes(line).takeUnless { it.isBlank() && line.isNotBlank() || SyncedLyrics.isMusicMark(it) }

        /** The same for a timed [line], where a mark for the music leaves a blank one, as a pause is. */
        private fun withoutNotesOrMarks(line: LyricLine): LyricLine? =
            withoutPerformanceNotes(line)?.let { if (SyncedLyrics.isMusicMark(it.text)) LyricLine(it.timeMs, "") else it }

        /** Names' capitals from [copies] of the words, in the words and each timed line alike. */
        private fun restoredCase(found: Lyrics.Found, copies: List<String>): Lyrics.Found {
            val casing = LyricCase(copies)
            val texts = casing.apply(found.lines.map { it.text })
            val timed = casing.apply(found.lines.map { line -> line.words.joinToString("") { it.text } })
            return found.copy(words = casing.apply(found.words), lines = found.lines.mapIndexed { index, line ->
                line.copy(text = texts[index], words = line.words.withTextsFrom(timed[index]))
            })
        }

        private fun hasAdOrBreak(found: Lyrics.Found) = (found.words.lines() + found.lines.map { it.text }).any {
            SyncedLyrics.isSitesAd(it) || SyncedLyrics.isMusicMark(it) || mended(it) != it || withoutPerformanceNotes(it) != it
        }

        private fun inSentenceCase(found: Lyrics.Found): Lyrics.Found {
            val whole = inCapitals(found.words)
            val dotlessI = hasDotlessI(found.words)
            fun sentence(line: String): String {
                val normal = inSentenceCase(line, dotlessI)
                val capitals = capitalLetters(line)
                return if (whole) normal else line.mapIndexed { at, letter -> if (at in capitals) normal[at] else letter }.joinToString("")
            }
            return found.copy(
                words = found.words.lines().joinToString("\n", transform = ::sentence),
                lines = found.lines.map { line ->
                    if (whole || capitalLine(line.text)) line.copy(text = sentence(line.text), words = line.words.withTextsFrom(sentence(line.words.joinToString("") { it.text }))) else line
                }
            )
        }

        /** How long looking for a well-timed copy of badly timed words can take. */
        const val BORROW_TIMEOUT_MS = 15_000L

        /** How much longer or shorter another copy's recording can be and still be the same take, remastered or not. */
        const val SAME_TAKE_LENGTH_MS = 15_000L

        /** More copies of a song than LRCLIB ever answers with, which is 20: each is lined up with the words it may time. */
        private const val MOST_COPIES = 50

        /** How far apart two copies of the same take of a song may be in length. */
        const val SAME_LENGTH_MS = SAME_RECORDING_LENGTH_MS

        private val instrumentalTagWord = phoneRegex("""[\p{L}\p{N}]+""")
        private val INSTRUMENTAL_VERSION_WORDS = setOf("ver", "version", "versao")

        /** Fewer LRCLIB copies marked instrumental than this may be a copy someone sent with no words. */
        const val MIN_MARKED = 2

        /** How close two copies' times are, on the middle line, when they're timed alike. */
        const val CLOSE_MS = 2_500L

        /** Lines two copies must have alike to tell how differently they're timed, and how far a gap between them jumps to count. */
        private const val MIN_SAME_LINES = 6
        private const val JUMP_MS = 1_500L

        /** How quick a line's words are, at most, to be said in a hurry; the fastest rap on the songs tried is 165 ms a word. */
        private const val RUSHED_MS_A_WORD = 200L


        /** What NetEase writes for a song without words: "pure music, please enjoy". */
        const val NETEASE_INSTRUMENTAL = "纯音乐，请欣赏"

    }


}


/** The page YouTube Music shows a song's words on, by its id. */
private val lyricsPage = phoneRegex(""""browseId":"(MPLY[^"]+)${'"'}""")

/** How well words are timed: well, so they follow the song; badly; or not at all. */
private const val WELL_TIMED = 2

/** Timed well, and word by word. */
private const val WORD_TIMED = 3

private fun timing(answer: LyricsFinder.Lyrics): Int {
    val lines = if (answer is LyricsFinder.Lyrics.Found) answer.lines else emptyList()
    return when {
        lines.isEmpty() -> 0
        SyncedLyrics.rushed(lines) -> 1
        lines.all { it.text.isBlank() || it.words.isNotEmpty() } -> WORD_TIMED
        else -> WELL_TIMED
    }
}

/** Whether any of it is written in Japanese: kana, or the kanji Japanese shares with Chinese. */
internal fun String.hasJapanese() = any { it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' }

/** Whether any of it is written in Hangul. */
private fun String.hasHangul() = any { it in '\uAC00'..'\uD7A3' }

/** Whether any of it is written in [script], Japanese or Korean. */
private fun String.isIn(script: Script) = if (script == Script.KOREAN) hasHangul() else hasJapanese()

/**
 * A word that could be Japanese in Latin letters: syllables like "ka", "shi", "tsu", "n", and doubled consonants. Each letter
 * is read in one way only, here and below: with two, a made-up word of 40 letters would be read in a million.
 */
private val romajiWord = phoneRegex("""^(?:(?:ch|sh|ts|y(?=y)|[kgsztdnhbpmrwfj])?y?[aiueo]|n(?![aiueoy])|([kstpgdbc])(?=\1))+$""")

/** Little words Japanese can't do without, which English rarely uses. */
private val romajiParticles = setOf("ni", "wa", "ga", "wo", "de", "mo", "kara", "made", "yo", "ne", "dake", "kimi", "boku", "watashi", "anata")

/**
 * Whether [words] are Japanese written in Latin letters: most words read as Japanese syllables, and
 * its little words show up again and again. English has a few such words, never that many.
 */
internal fun isRomaji(words: String): Boolean = !words.hasJapanese() && isRomaji(latinWords(words))

/** What splits words in Latin letters apart. */
private val latinWordBreak = phoneRegex("[^a-z']+")

/** [words] in lower case, split into the words in Latin letters among them. */
private fun latinWords(words: String) = words.lowercase().split(latinWordBreak).filter { it.isNotEmpty() }

/** [isRomaji] for [all] the words of a text with no Japanese in it, as [latinWords] has them. */
private fun isRomaji(all: List<String>): Boolean = all.isRomanized(romajiWord, romajiParticles)

/** More letters than any word has. Reading a longer one, syllable by syllable, could run out of memory for the way back. */
private const val LONGEST_WORD = 100

private fun List<String>.isRomanized(syllable: Regex, littleWords: Set<String>): Boolean =
    count { it in littleWords } >= 3 && count { it.length <= LONGEST_WORD && syllable.matches(it) } * 20 >= size * 9

/**
 * A word that could be Korean in Latin letters: syllables like "geu", "saek", "ttae", "jeong". A second vowel is a syllable of
 * its own, and a consonant before a vowel starts one.
 */
private val romanizedKoreanWord =
    phoneRegex("""^(?:(?:kk|tt|pp|ss|jj|ch|[gkndtrlmbpsjh])?(?:y[aeou]|w[aeio]|[aeiou])(?:(?:ng|[nlmgbd]|([ktps])(?!\1[aeiouwy]))(?![aeiouwy]))?)+$""")

/** Little words Korean songs can't do without, which other languages rarely use. */
private val koreanLittleWords = setOf(
    "neon", "nan", "nal", "neol", "nae", "naega", "naege", "nega", "neoui", "neoreul", "nareul", "naneun", "neoneun",
    "geu", "geudae", "uri", "wae", "mwo", "dasi", "jigeum", "ige", "jeongmal", "neomu", "hamkke",
)

/**
 * Whether [words] are Korean written in Latin letters, as ILLIT's "Geu ttae aiseutineun nae mat":
 * most words read as Korean syllables, and its little words show up again and again. Hindi and
 * Indonesian read as such syllables too, but never use those words.
 */
internal fun isRomanizedKorean(words: String): Boolean = !words.hasHangul() && !words.hasJapanese() && isRomanizedKorean(latinWords(words))

/** [isRomanizedKorean] for [all] the words of a text with no Hangul or Japanese in it, as [latinWords] has them. */
private fun isRomanizedKorean(all: List<String>): Boolean = all.isRomanized(romanizedKoreanWord, koreanLittleWords)

/** What [words] are written in, when it's Japanese or Korean in Latin letters: Japanese first, when they'd read as either. Split into words once for both. */
internal fun romanizedScript(words: String): Script? {
    if (words.hasJapanese()) return null
    val all = latinWords(words)
    return when {
        isRomaji(all) -> Script.JAPANESE
        !words.hasHangul() && isRomanizedKorean(all) -> Script.KOREAN
        else -> null
    }
}

/**
 * As a phone's browser asks for a page, which Letras and Cifra Club, sites of the same company,
 * answer only that way: they turn away a request with any less.
 */
internal fun Request.Builder.asPhoneBrowser(): Request.Builder = header("User-Agent", LyricsFinder.LETRAS_BROWSER)
    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
    .header("Accept-Language", "es-AR,es;q=0.9,en;q=0.8")
    .header("Upgrade-Insecure-Requests", "1")
    .header("Sec-Fetch-Mode", "navigate")
    .header("Sec-Fetch-Dest", "document")
    .header("Sec-Fetch-Site", "none")

private val BOX_TAG = phoneRegex("""<div\b|</div>""")

/**
 * The `<div` and `</div>` tags of [page], as main's `<div\b|</div>` found them, and where each box closes as main
 * counted them: at the first `</div>` after it where as many have closed as opened since. Each is looked for once:
 * for each place in the tags, the first tag after it where fewer are open than there.
 */
internal class BoxTags(page: String) {
    private val starts: IntArray
    private val ends: IntArray

    /**
     * For each place between the tags, by how many come before it, the first place after it where fewer boxes are open
     * than there, or 0 for none: no place after another is the first.
     */
    private val fewerOpen: IntArray

    init {
        val found = BOX_TAG.matchesIn(page).toList()
        starts = IntArray(found.size) { found[it].range.first }
        ends = IntArray(found.size) { found[it].range.last + 1 }
        val open = IntArray(found.size + 1)
        found.forEachIndexed { at, tag -> open[at + 1] = open[at] + if (tag.value == "</div>") -1 else 1 }
        fewerOpen = IntArray(open.size)
        val waiting = ArrayDeque<Int>()
        for (count in open.indices) {
            while (waiting.isNotEmpty() && open[waiting.last()] > open[count]) fewerOpen[waiting.removeLast()] = count
            waiting.addLast(count)
        }
    }

    /** Which tag starts at [place], which is one's. */
    fun at(place: Int): Int = starts.binarySearch(place)

    /** Which tag is the first at [place] or after it, or how many there are for none. */
    fun firstFrom(place: Int): Int = starts.binarySearch(place).let { if (it < 0) -it - 1 else it }

    /** Where the `</div>` that closes the box tag [tag] opens starts, or null where none does. */
    fun closing(tag: Int): Int? = fewerOpen[tag + 1].takeIf { it != 0 }?.let { starts[it - 1] }

    /** Where the box tag [tag] opens ends, past its `</div>`, or null where none closes it. */
    fun end(tag: Int): Int? = endFrom(tag + 1)

    /** Where a box opened before tag [tag], with all after it in it, ends, past its `</div>`, or null where none closes it. */
    fun endFrom(tag: Int): Int? = fewerOpen[tag].takeIf { it != 0 }?.let { ends[it - 1] }
}

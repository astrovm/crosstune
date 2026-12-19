package com.astrovm.crosstune

import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/** How far a timed line can be from the singing and still give reading evidence. */
internal const val READING_TIMING_MS = 700L

/** A reading heard for this one stretch, not for every place its kanji occur. */
internal data class HeardReading(val line: Int, val start: Int, val word: String, val before: String, val kana: String)

internal class AmbiguousReadings private constructor(private val words: Map<String, List<Form>>) {
    private data class Form(val ending: String, val reading: String)

    /** A run of whole parts the line can read another way. The dictionary's reading is always an option. */
    internal data class Word(val start: Int, val text: String, val before: String, val options: List<String>) {
        fun prompts(line: String) = options.map { line.replaceRange(start, start + text.length, it) }
    }

    fun candidates(line: LineReading, human: List<String>): List<Word> {
        val text = line.parts.joinToString("") { it.text }
        val starts = line.parts.runningFold(0) { at, part -> at + part.text.length }
        val out = mutableListOf<Word>()
        var first = 0
        while (first < line.parts.size) {
            val last = (first..line.parts.lastIndex).takeWhile { index -> line.parts[index].isReadKanji() }
            val picked = last.asReversed().firstNotNullOfOrNull { end ->
                val at = starts[first]
                val span = at until starts[end + 1]
                val kanji = text.substring(span)
                val forms = words[kanji] ?: return@firstNotNullOfOrNull null
                if (overlaps(text, span, human)) return@firstNotNullOfOrNull null
                val next = Readings.hiragana(text.substring(span.last + 1))
                val alternatives = forms.filter { it.fits(next) }.map { Readings.hiragana(it.reading.removeSuffix(it.ending)) }
                val before = line.parts.subList(first, end + 1).joinToString("") { it.reading.orEmpty() }
                val options = (alternatives + Readings.hiragana(before)).distinct()
                Word(at, kanji, before, options).takeIf { options.size > 1 }?.let { end to it }
            }
            if (picked != null) out += picked.second
            first = (picked?.first ?: first) + 1
        }
        return out
    }

    private fun Form.fits(after: String): Boolean {
        if (ending.isEmpty()) return after.firstOrNull()?.let { it !in 'ぁ'..'ゖ' || it in PARTICLES } ?: true
        val stem = ending.dropLast(1)
        val next = after.getOrNull(stem.length)
        if (!after.startsWith(stem) || next == null) return false
        val last = ending.last()
        return last == 'る' && reading.getOrNull(reading.length - 2) in ICHIDAN || next in ROWS[last].orEmpty()
    }

    companion object {
        private const val PARTICLES = "のがをにはへとでもやだじなかよねさぞわっ"
        private val ICHIDAN = "えけげせぜてでねへべぺめれいきぎしじちぢにひびぴみり".toSet()
        private val ROWS = mapOf(
            'う' to "わいうえおっ", 'く' to "かきくけこい", 'ぐ' to "がぎぐげごい", 'す' to "さしすせそ",
            'つ' to "たちつてとっ", 'ぬ' to "なにぬねのん", 'ぶ' to "ばびぶべぼん", 'む' to "まみむめもん",
            'る' to "らりるれろっ", 'い' to "くかけさいそ",
        )

        /**
         * Curated lyricist substitutions and multi-reading compounds omitted from JMdict's common-only
         * table, merged into [bundled] so monthly JMdict refreshes of ambiguous-readings.txt keep them.
         */
        private val LYRIC_READINGS = listOf(
            "一瞬\tいっしゅん,ひととき",
            "何歳\tいくつ,なんさい",
            "前世\tぜんせ,ぜんせい",
            "十色\tじゅういろ,といろ",
            "宇宙\tうちゅう,そら",
            "宙\tそら,ちゅう",
            "幸福\tこうふく,しあわせ",
            "時間\tじかん,とき",
            "春風\tしゅんぷう,はるかぜ",
            "本気\tほんき,まじ",
            "永遠\tえいえん,とわ",
            "永久\tえいきゅう,とわ",
            "現在\tいま,げんざい",
            "生命\tいのち,せいめい",
            "理由\tりゆう,わけ",
            "瞬間\tしゅんかん,とき",
            "破片\tかけら,はへん",
            "能力\tちから,のうりょく",
            "身体中\tからだじゅう,しんたいじゅう",
            "運命\tうんめい,さだめ",
            "都会\tとかい,まち",
        )

        val bundled by lazy {
            checkNotNull(AmbiguousReadings::class.java.getResourceAsStream("ambiguous-readings.txt"))
                .bufferedReader().useLines { lines -> read(lines + LYRIC_READINGS.asSequence()) }
        }

        fun read(lines: Sequence<String>): AmbiguousReadings {
            val words = mutableMapOf<String, MutableList<Form>>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith('#')) continue
                val form = line.substringBefore('\t')
                val head = form.takeWhile(Readings::isHan)
                val ending = form.substring(head.length)
                for (reading in line.substringAfter('\t').split(',')) words.getOrPut(head) { mutableListOf() } += Form(ending, reading)
            }
            return AmbiguousReadings(words)
        }
    }
}

private fun Ruby.isReadKanji() = reading != null && text.isNotEmpty() && text.all(Readings::isHan) && by !in setOf(Reader.LYRICS, Reader.SUNG, Reader.CHATGPT, Reader.USER)

/** Keep human ruby even when it agreed with the dictionary and so did not change any of its parts. */
private fun overlaps(line: String, span: IntRange, human: List<String>) = human.any { word ->
    word.isNotEmpty() && generateSequence(line.indexOf(word).takeIf { it >= 0 }) { at ->
        line.indexOf(word, at + 1).takeIf { it >= 0 }
    }.any { it < span.last + 1 && it + word.length > span.first }
}

/** A reading changes only when the current parts still say what the hearing compared. */
internal fun withHeardReadings(read: List<LineReading>, fixes: List<HeardReading>, human: List<ReadingFix>): List<LineReading> {
    val byLine = fixes.groupBy(HeardReading::line)
    val protected = human.groupBy(ReadingFix::line)
    return read.mapIndexed { i, line ->
        val here = byLine[i] ?: return@mapIndexed line
        val text = line.parts.joinToString("") { it.text }
        val parts = line.parts.toMutableList()
        for (fix in here.sortedByDescending(HeardReading::start)) {
            val starts = parts.runningFold(0) { at, part -> at + part.text.length }
            val end = fix.start + fix.word.length
            val a = starts.indexOf(fix.start)
            val b = starts.indexOf(end)
            if (a < 0 || b <= a || !text.startsWith(fix.word, fix.start)) continue
            val span = parts.subList(a, b)
            if (span.all(Ruby::isReadKanji) && span.joinToString("") { it.reading.orEmpty() } == fix.before &&
                !overlaps(text, fix.start until end, protected[i].orEmpty().map(ReadingFix::kanji))) {
                span.clear()
                parts.add(a, Ruby(fix.word, fix.kana, Reader.HEARD))
            }
        }
        if (parts == line.parts) line else Readings.readAs(parts)
    }
}

/** Queries for one already encoded window and, on its first use, the song's silence reference. */
internal data class ReadingWindow(
    val queries: List<ReadingQuery>,
    val silence: List<String>,
    val reference: ReadingSilence = ReadingSilence(),
    val delivery: ReadingDelivery? = null,
) {
    val texts = queries.flatMap(ReadingQuery::text).distinct()

    fun only(keep: (ReadingQuery) -> Boolean): ReadingWindow? {
        val wanted = queries.filter(keep)
        if (wanted.isEmpty()) return null
        if (wanted.size == queries.size) return this
        return copy(queries = wanted, silence = reference.missing(wanted.flatMap(ReadingQuery::text).distinct()))
    }
}

/** [ReadingOffer.STARTED] hands off the context. [ReadingOffer.QUEUED] keeps only the sound. */
internal fun interface ReadingDelivery {
    fun start(
        decode: suspend (ReadingWindow) -> ReadingScores?,
        release: () -> Unit,
        later: suspend (ReadingWindow) -> ReadingScores?,
    ): ReadingOffer
}

internal enum class ReadingOffer { STARTED, QUEUED, DROPPED }

/** Release transferred audio after its first score, even if its job was canceled before it ran. */
internal class ReadingLease(release: () -> Unit) {
    private val owned = AtomicReference<(() -> Unit)?>(release)

    fun close() {
        owned.getAndSet(null)?.invoke()
    }

    fun releaseWhenDone(job: Job) {
        job.invokeOnCompletion { close() }
    }
}

internal data class ReadingWork(val window: ReadingWindow, val score: suspend (ReadingWindow) -> Unit)

/** Keep the newest sound offered for each word, with room for at most three 640 KB recordings. */
internal class ReadingBacklog {
    private val waiting = ArrayDeque<ReadingWork>()

    fun add(work: ReadingWork) {
        val newer = work.window.queries.mapTo(mutableSetOf(), ReadingQuery::target)
        repeat(waiting.size) {
            val older = waiting.removeFirst()
            older.window.only { it.target !in newer }?.let { waiting.addLast(older.copy(window = it)) }
        }
        if (waiting.size == MAX_WINDOWS) waiting.removeFirst()
        waiting.addLast(work)
    }

    fun next(): ReadingWork? = waiting.removeFirstOrNull()

    private companion object {
        const val MAX_WINDOWS = 3
    }
}

internal data class ReadingQuery(
    val line: Int,
    val word: AmbiguousReadings.Word,
    val text: List<String>,
) {
    val target get() = line to word
}

internal data class ReadingScores(
    val window: ReadingWindow,
    val audio: Map<String, Float>,
    val silence: Map<String, Float>,
)

/** Called on the worker that owns the Whisper context, after it hears the same sound. */
internal fun interface ReadingScorer {
    suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean
}

/** Each result is kept as soon as it arrives, including when the player moves during a batch. */
internal class ReadingSilence {
    private val scores = mutableMapOf<String, Float>()

    @Synchronized
    fun missing(texts: List<String>) = texts.filterNot(scores::containsKey)

    @Synchronized
    fun put(text: String, score: Float) { if (score.isFinite()) scores[text] = score }

    @Synchronized
    fun forQueries(queries: List<ReadingQuery>) = queries.flatMap(ReadingQuery::text).mapNotNull { text ->
        scores[text]?.let { text to it }
    }.toMap()
}

internal suspend fun ReadingWindow.decode(scorer: ReadingScorer): ReadingScores? {
    val heard = mutableMapOf<String, Float>()
    if (!scorer.score(texts, false) { text, score -> heard[text] = score }) return null
    val missing = reference.missing(silence)
    if (missing.isNotEmpty() && !scorer.score(missing, true, reference::put)) return null
    return ReadingScores(this, heard, reference.forQueries(queries))
}

/** Each sung occurrence can put its own reading right, without rewriting matching text elsewhere. */
internal class HeardReadingPlan(
    private val lines: List<String>,
    read: List<LineReading>,
    human: List<ReadingFix>,
    private var kept: List<HeardReading>,
    table: AmbiguousReadings,
    referenceFor: (List<List<AmbiguousReadings.Word>>) -> ReadingSilence = { ReadingSilence() },
) {
    private val words = lines.mapIndexed { i, text ->
        val line = read.getOrNull(i)
        if (line == null || line.parts.joinToString("") { it.text } != text) emptyList()
        else table.candidates(line, human.filter { it.line == i }.map(ReadingFix::kanji))
    }
    private val silence = referenceFor(words)
    private val heard = mutableSetOf<Pair<Int, AmbiguousReadings.Word>>()

    val heardCount: Int get() = heard.size

    fun hasUnheard(): Boolean = words.withIndex().any { (line, candidates) -> candidates.any { (line to it) !in heard } }

    /** A queued window can wait while another one hears some of its words. */
    fun stillNeeded(window: ReadingWindow): ReadingWindow? = window.only { it.target !in heard }

    fun inWindow(timed: List<LyricLine>, from: Long, to: Long): ReadingWindow? {
        if (timed.size != lines.size) return null
        val inside = timed.indices.filter { i ->
            val line = timed[i]
            line.text.isNotBlank() && line.timeMs in (from + READING_TIMING_MS) until to &&
                (line.endMs ?: minOf(timed.getOrNull(i + 1)?.timeMs ?: Long.MAX_VALUE, line.timeMs + MAX_LINE_MS)) <= to - READING_TIMING_MS
        }
        val requests = inside.flatMap { i ->
            words[i].filterNot { i to it in heard }.map { word -> query(inside, i, word) }
        }
        if (requests.isEmpty()) return null
        val prompts = requests.flatMap(ReadingQuery::text).distinct()
        return ReadingWindow(requests, silence.missing(prompts), silence)
    }

    private fun query(inside: List<Int>, index: Int, word: AmbiguousReadings.Word): ReadingQuery {
        val variants = word.prompts(lines[index])
        return ReadingQuery(index, word, variants.map { text -> inside.joinToString(" ") { if (it == index) text else lines[it] } })
    }

    fun heard(scores: ReadingScores, aligned: Boolean = true): List<HeardReading> {
        if (!aligned) return kept
        for (query in scores.window.queries) {
            val values = query.text.mapNotNull { text ->
                val audio = scores.audio[text]
                val quiet = scores.silence[text]
                // Comparing the same prompt with and without sound takes out its text-only lead.
                if (audio?.isFinite() == true && quiet?.isFinite() == true) audio.toDouble() - quiet else null
            }
            val word = query.word
            if (values.size != word.options.size || !heard.add(query.line to word)) continue
            val order = values.indices.sortedByDescending { values[it] }
            val best = word.options[order[0]].takeIf { values[order[0]] - values[order[1]] >= MARGIN }
            kept = kept.filterNot { it.line == query.line && it.start == word.start }
            if (best != null && best != Readings.hiragana(word.before)) {
                kept += HeardReading(query.line, word.start, word.text, word.before, best)
            }
        }
        return kept
    }

    private companion object {
        const val MAX_LINE_MS = 10_000L
        const val MARGIN = 9
    }
}

internal class HeardReadingStore(private val cache: LookupCache) {
    suspend fun load(song: MusicMetadata, lines: List<String>): List<HeardReading> {
        val saved = cache.get(key(song, lines)) ?: return emptyList()
        return try {
            val rows = JSONObject(saved).getJSONArray("fixes")
            (0 until rows.length()).map { i ->
                val row = rows.getJSONArray(i)
                HeardReading(row.getInt(0), row.getInt(1), row.getString(2), row.getString(3), row.getString(4))
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    suspend fun save(song: MusicMetadata, lines: List<String>, fixes: List<HeardReading>, pins: List<String> = emptyList()) {
        val key = key(song, lines)
        val saved = JSONObject().put("track", track(song)).put(
            "fixes", JSONArray(fixes.map { JSONArray(listOf(it.line, it.start, it.word, it.before, it.kana)) }),
        )
        cache.put(key, saved.toString())
        for (pin in pins) withContext(Pinning(pin)) { cache.get(key) }
        cache.save()
    }

    suspend fun pin(song: MusicMetadata, pin: String) = withContext(Pinning(pin)) {
        val title = prefix(song)
        val track = track(song)
        for ((key, saved) in cache.entries()) {
            if (key.startsWith(title) || track != null && cachedTrack(saved) == track) cache.get(key)
        }
        cache.save()
    }

    // A linked song can keep the playback recording's file without borrowing that recording's readings.
    private fun track(song: MusicMetadata) = RecordingKey.trackIdentity(song.url)?.let { (service, id) -> "${service.name}:$id" }

    private fun cachedTrack(saved: String): String? = try {
        JSONObject(saved).optString("track")
    } catch (_: JSONException) {
        null
    }

    private fun prefix(song: MusicMetadata) = "v3|${RecordingKey.of(song)}|"

    private fun key(song: MusicMetadata, lines: List<String>): String = prefix(song) + wordsSheetId(lines)
}

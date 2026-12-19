package com.astrovm.crosstune

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** A word heard sung, and when it starts, [atMs] into what was heard. */
internal data class HeardWord(val text: String, val atMs: Long)

/**
 * Hears the words sung in [samples], 16 kHz mono, in [language] when it's known: none when none are,
 * as in an intro; null when the model fails on them, as out of memory, so they're not heard at all.
 */
internal fun interface WordHearing {
    fun words(samples: FloatArray, language: String?): List<HeardWord>?
}

/** Encode a whole window for forced scoring, without transcribing its words again. */
internal interface ReadingEncoder : ReadingScorer {
    fun encode(samples: FloatArray): Boolean
}

/** Score one prompt at a time so a move or pause can stop the rest. Encode silence only once. */
internal suspend fun scoreReadings(
    lines: List<String>,
    silence: Boolean,
    received: (String, Float) -> Unit,
    decode: (ByteArray, Boolean) -> FloatArray?,
): Boolean {
    for (index in lines.indices) {
        currentCoroutineContext().ensureActive()
        val score = decode(lines[index].encodeToByteArray(), silence && index == 0)?.singleOrNull() ?: return false
        received(lines[index], score)
    }
    return true
}

/** Reports the time for a completed batch, and only when the caller wants it. */
internal class TimedReadingScorer(
    private val clock: () -> Long,
    private val logging: () -> Boolean,
    private val report: (count: Int, silence: Boolean, elapsedMs: Long) -> Unit,
    private val decode: (ByteArray, Boolean) -> FloatArray?,
) : ReadingScorer {
    override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean {
        val start = clock()
        val completed = scoreReadings(lines, silence, received, decode)
        if (completed && logging()) report(lines.size, silence, clock() - start)
        return completed
    }
}

/** What was heard sung, from [startedAtMs] on the clock that counts since the phone started. */
internal data class Sung(val startedAtMs: Long, val words: List<HeardWord>, val readings: ReadingScores? = null, val aligned: Map<Int, Long> = emptyMap()) {
    /** When, into what was heard, the first word's sung, not just the sound the model tells of, as "[MUSIC]", "(upbeat music)" or "♪"; null when none is. */
    val voiceAtMs: Long?
        get() {
            val cues = SoundCues()
            return words.firstOrNull { word ->
                cues.singingIn(word.text).any(Char::isLetterOrDigit)
            }?.atMs
        }

    /**
     * Whether someone's heard singing: a voice, and not one word said over and over, as the speech
     * model makes of rain, waves or other noise with no one in it.
     */
    val sings: Boolean
        get() {
            val cues = SoundCues()
            val said = words.map { cues.singingIn(it.text) }
                .map { it.filter(Char::isLetterOrDigit).lowercase() }.filter(String::isNotEmpty)
            return said.isNotEmpty() && (said.size < LOOPED_WORDS || said.distinct().size > 1)
        }

    private companion object {
        /** A word heard this many times, and no other, is the speech model going round on noise. */
        const val LOOPED_WORDS = 3
    }
}

/** One recorded singing window, whose recorder is already closed and ready to decode. */
internal interface RecordedSinging {
    val startedAtMs: Long

    suspend fun decode(
        language: String?,
        readings: (suspend (Sung) -> ReadingWindow?)? = null,
        align: (suspend (Sung) -> AlignmentWindow?)? = null,
    ): Sung?
}

/** A [SingingHearing] that closes its recorder before decoding so the next capture can overlap decode. */
internal interface OverlappingSingingHearing : SingingHearing {
    suspend fun capture(
        language: String?,
        first: (suspend (Sung) -> Boolean)? = null,
    ): RecordedSinging?
}

/** Hears the words of the song the phone plays now; null when it can't. */
internal interface SingingHearing {
    /**
     * What's sung in the next while the phone plays, in [language] when it's known: no words when none
     * are, as in an intro; null only when it can't be heard at all, e.g. for want of the speech model or
     * of sound to hear, or the model failing on it. Given [first],
     * what's sung in its first [SingingListener.FIRST_SECONDS] is told it as soon as that's heard,
     * while the rest still is. When [first] says to, as many seconds from [SingingListener.AGAIN_SECONDS]
     * in are heard and told it too, as the speech model sometimes hears singing as music alone,
     * depending on just where what it hears starts.
     */
    suspend fun hear(
        language: String?,
        readings: (suspend (Sung) -> ReadingWindow?)? = null,
        align: (suspend (Sung) -> AlignmentWindow?)? = null, first: (suspend (Sung) -> Boolean)? = null,
    ): Sung?

    /** Whether the last try heard nothing for want of the speech model, which wasn't fetched then, e.g. on mobile data. */
    val missesModel: Boolean

    /**
     * Whether the last try heard no sound at all: the phone is turned all the way down, or the music
     * app keeps its sound to itself. Nothing can be told of the song from that, a voice or none.
     */
    val heardNoSound: Boolean

    /** Fetches the speech model now, on any network; whether it's here after. */
    suspend fun fetchModel(): Boolean

    /** Fetches the speech model now while the network allows it (unmetered); whether it's here after. */
    suspend fun fetchModelIfAllowed(): Boolean
}

/**
 * Hears [SECONDS] of what the phone plays, through [sound], and the words sung in it with the
 * speech model [model] gives, through [hearing]. The sound stays on the phone.
 */
/**
 * Logcat tag for checking the lyrics' timing on a phone, off unless turned on with
 * `adb shell setprop log.tag.CrosstuneTiming DEBUG`: each line lit is logged with where the song is,
 * and each while heard is kept, so `scripts/syncreplay/syncreplay.py phone` can tell how far off each line lit.
 */
internal const val TIMING_LOG = "CrosstuneTiming"

internal class SingingListener(
    private val sound: Microphone,
    private val model: suspend () -> File?,
    private val hearing: (File) -> WordHearing?,
    /** Reading the sound blocks. */
    private val recordDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Hearing the words takes a few seconds of CPU. */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** The speech model fetched now, whatever the network; null when it couldn't be. */
    private val fetch: suspend () -> File? = { null },
    /** Where each while heard is kept, for checking the lyrics' timing against the song; nowhere unless that's turned on ([TIMING_LOG]). */
    private val keepTo: File? = null,
    /** The speech model fetched now while the network allows it (unmetered); null when it couldn't be. */
    private val fetchIfAllowed: suspend () -> File? = { null }
) : OverlappingSingingHearing {
    @Volatile
    override var missesModel = false
        private set

    @Volatile
    override var heardNoSound = false
        private set

    override suspend fun fetchModel(): Boolean = fetch() != null

    override suspend fun fetchModelIfAllowed(): Boolean = fetchIfAllowed() != null

    override suspend fun hear(
        language: String?,
        readings: (suspend (Sung) -> ReadingWindow?)?,
        align: (suspend (Sung) -> AlignmentWindow?)?,
        first: (suspend (Sung) -> Boolean)?,
    ): Sung? = capture(language, first)?.decode(language, readings, align)

    override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging? {
        // A phone that won't share its sound has nothing to hear, so the model isn't fetched for it.
        val recording = withContext(recordDispatcher) { sound.open() }
        heardNoSound = recording == null
        missesModel = false
        if (recording == null) return null
        val (file, heard) = recording.use {
            // The model first, so what's heard is fresh when it's listened to.
            val file = model()
            missesModel = file == null
            if (file == null) return null
            file to (
                coroutineScope {
                    // The seconds heard again, if the first say to, once they're in.
                    val again = CompletableDeferred<Pair<Long, ShortArray>>()
                    val heard = withContext(recordDispatcher) {
                        record(recording, again) { startedAt, part ->
                            // Told back where it was asked, while the rest is still heard.
                            // Nothing heard in them tells nothing.
                            if (first != null) this@coroutineScope.launch {
                                if (tell(file, startedAt to part, language, first) == true) {
                                    // Heard again only once: what's said to the seconds again would ask for nothing more.
                                    tell(file, again.await(), language, first)
                                }
                            }
                        }
                    }
                    // Sound that ended before them has none to hear again.
                    again.cancel()
                    heard
                    // A phone turned all the way down may give no recording at all, as its silence isn't taken for sound.
                } ?: return null.also { heardNoSound = true }
                )
        }
        // No sound at all has no words to hear, so the speech model isn't run on it.
        heardNoSound = heard.second.all { it.toInt() == 0 }
        if (heardNoSound) return null
        keepTo?.let { File(it, "heard-${heard.first}.pcm").writeBytes(ByteBuffer.allocate(heard.second.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(heard.second) }.array()) }
        return object : RecordedSinging {
            override val startedAtMs = heard.first
            override suspend fun decode(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
            ): Sung? = words(file, heard, language, readings, align)
        }
    }

    /** The sound in [part], from when it started, heard with [model] and told [first]: whether it says to hear the first seconds again; null when nothing's heard in it. */
    private suspend fun tell(model: File, part: Pair<Long, ShortArray>, language: String?, first: suspend (Sung) -> Boolean): Boolean? =
        words(model, part, language)?.takeIf { it.words.isNotEmpty() }?.let { first(it) }

    /** The words sung in [audio], heard with [model], in [language] when it's known: none when none are sung; null when it can't be loaded or fails on them. */
    private suspend fun words(
        model: File,
        audio: Pair<Long, ShortArray>,
        language: String?,
        readings: (suspend (Sung) -> ReadingWindow?)? = null,
        align: (suspend (Sung) -> AlignmentWindow?)? = null,
    ): Sung? {
        val caller = currentCoroutineContext().minusKey(Job)
        return withContext(computeDispatcher) {
            val hears = hearing(model) ?: return@withContext null
            val release = { (hears as? Closeable)?.close(); Unit }
            var handedOff = false
            try {
                Busy.during {
                    val samples = audio.second
                    val words = hears.words(samples.asFloats(), language) ?: return@during null
                    val base = Sung(audio.first, words)
                    val alignment = align?.let { withContext(caller) { it(base) } }
                    val aligned = if (alignment != null && hears is LineAligner) SungTiming.alignWindow(alignment, hears) else emptyMap()
                    val sung = if (aligned.isEmpty()) base else base.copy(aligned = aligned)
                    // Place the timing on the caller before decoding readings. Keep this context's audio encoding.
                    val window = readings?.let { withContext(caller) { it(sung) } }
                    val scorer = hears as? ReadingScorer
                    if (window == null || scorer == null) return@during sung
                    val delivery = window.delivery ?: return@during sung.copy(readings = window.decode(scorer))
                    withContext(caller) {
                        handedOff = delivery.start(
                            { wanted -> withContext(computeDispatcher) { Busy.during { wanted.decode(scorer) } } },
                            release,
                            { wanted -> scoreLater(model, samples, wanted) },
                        ) == ReadingOffer.STARTED
                    }
                    sung
                }
            } finally {
                if (!handedOff) release()
            }
        }
    }

    private fun ShortArray.asFloats() = FloatArray(size) { this[it] / 32768f }

    private suspend fun scoreLater(model: File, samples: ShortArray, window: ReadingWindow): ReadingScores? =
        withContext(computeDispatcher) {
            val hears = hearing(model) ?: return@withContext null
            try {
                Busy.during {
                    val encoder = hears as? ReadingEncoder ?: return@during null
                    if (!encoder.encode(samples.asFloats())) return@during null
                    window.decode(encoder)
                }
            } finally {
                (hears as? Closeable)?.close()
            }
        }

    /**
     * When the sound started, and all of it; null when there's no sound to hear, or not all of it.
     * Its first [FIRST_SECONDS] are given to [heardFirst] as soon as they're in, and as many from
     * [AGAIN_SECONDS] in, with when they started, to [again].
     */
    private suspend fun record(recording: Recording, again: CompletableDeferred<Pair<Long, ShortArray>>, heardFirst: (Long, ShortArray) -> Unit): Pair<Long, ShortArray>? {
        val audio = ShortArray(SAMPLES)
        val startedAt = clock()
        var recorded = 0
        while (recorded < audio.size) {
            val read = runInterruptible { recording.read(audio, recorded, minOf(CHUNK, audio.size - recorded)) }
            if (read <= 0) return null
            if (recorded < FIRST_SAMPLES && recorded + read >= FIRST_SAMPLES) heardFirst(startedAt, audio.copyOf(FIRST_SAMPLES))
            if (!again.isCompleted && recorded + read >= AGAIN_END) again.complete(startedAt + AGAIN_SECONDS * 1000L to audio.copyOfRange(AGAIN_SAMPLES, AGAIN_END))
            recorded += read
        }
        return startedAt to audio
    }

    companion object {
        /** Enough for a few lines, and short enough for a phone to hear in a few seconds. */
        const val SECONDS = 20
        /** Enough to tell whether the voice has started, so a song's words timed into its intro are known to be soon. */
        const val FIRST_SECONDS = 8
        /**
         * How far into a while its first seconds are heard again, when they heard no voice: on 4 songs,
         * 8 seconds heard as music alone though sung were 28% of them, and both those and the 8 from 4
         * seconds later, 8%.
         */
        const val AGAIN_SECONDS = 4
        private const val SAMPLES = ShazamSignature.SAMPLE_RATE * SECONDS
        private const val FIRST_SAMPLES = ShazamSignature.SAMPLE_RATE * FIRST_SECONDS
        private const val AGAIN_SAMPLES = ShazamSignature.SAMPLE_RATE * AGAIN_SECONDS
        private const val AGAIN_END = AGAIN_SAMPLES + FIRST_SAMPLES
        private const val CHUNK = ShazamSignature.SAMPLE_RATE / 10
    }
}

/** The words whisper.cpp heard, as [NativeWhisper] gives them: a line each, its start in milliseconds, a tab, the word. */
internal object HeardWords {
    fun parse(bytes: ByteArray): List<HeardWord> =
        String(bytes, Charsets.UTF_8).lineSequence().mapNotNull { line ->
            val at = line.substringBefore('\t').toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            HeardWord(line.substringAfter('\t').trim(), at).takeIf { it.text.isNotEmpty() }
        }.toList()
}

/** Only an explicit dismissal discards a partial download when its job stops. */
internal class ModelDownloadDismissed : CancellationException("Speech model download dismissed")

/**
 * whisper.cpp's tiny model, which hears words on the phone, fetched the first time it's needed and
 * kept in [dir]. Only while [mayFetch] (on an unmetered network), as it's about 32 MB.
 */
internal class WhisperModel(
    private val client: OkHttpClient,
    private val dir: File,
    private val mayFetch: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val url: String = URL,
    private val sha256: String = SHA256
) {
    private val file get() = File(dir, NAME)

    /** One fetch at a time, as both write the same part. */
    private val fetching = Mutex()

    /** The model if it is already on the phone; never starts a network download. */
    suspend fun ready(): File? = withContext(ioDispatcher) { file.takeIf { it.isFile } }

    /** The model, fetched now if it may be; null while it isn't here and can't be. */
    suspend fun file(): File? = get(anyway = false)

    /** The model, fetched now whatever the network, when asked for by hand; null when it couldn't be. */
    suspend fun fetchAnyway(): File? = try {
        get(anyway = true)
    } catch (dismissed: ModelDownloadDismissed) {
        // Not now can arrive while the automatic download still owns the prefix. Wait for it to let go.
        withContext(NonCancellable + ioDispatcher) {
            fetching.withLock {
                DownloadParts(dir, url, sha256, SIZE).sweep(published = true)
                Unit
            }
        }
        throw dismissed
    }

    private suspend fun get(anyway: Boolean): File? = withContext(ioDispatcher) {
        fetching.withLock {
            sweepStale(dir, url, sha256)
            file.takeIf { it.isFile } ?: if (anyway || mayFetch()) fetch(anyway) else null
        }
    }

    private suspend fun fetch(anyway: Boolean): File? =
        file.takeIf {
            client.fetchChecked(
                url, sha256, it, SIZE, keepGoing = if (anyway) { { true } } else mayFetch,
                installed = it::isFile, resumeOnCancel = true
            )
        }

    companion object {
        private const val NAME = "ggml-tiny-q5_1.bin"
        const val URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin"
        const val SHA256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
        const val SIZE = 32_152_673L

        /** Deletes leftover speech-model part files in [dir], including legacy `ggml-tiny-q5_1.bin.part`. */
        fun sweepStale(dir: File, url: String = URL, sha256: String = SHA256) {
            sweepStaleTemps(dir) { isFetchPartName(it, NAME) }
            DownloadParts(dir, url, sha256, SIZE).sweep(published = File(dir, NAME).isFile)
        }
    }
}

/**
 * How far the words heard sung are from the timed words: matched in order, word by word, each
 * pair says how far off the words are, and where most agree is how far they are.
 */
internal object SungAlignment {
    /**
     * How much later the timed [lines] are sung than they're timed, earlier when it's less than
     * none; null when too few words heard match them to tell. [songAt] is where the song is at a
     * moment of [sung], by the clock the words follow.
     */
    fun shiftMs(sung: Sung, songAt: (Long) -> Long, lines: List<LyricLine>): Long? {
        val pieces = heardPieces(sung, songAt)
        if (pieces.isEmpty()) return null
        val timed = lines.filter { it.heard }
        // A rest can stretch the last syllables of a phrase past the next line. Keep any shift the
        // word starts tell us, even one found further away, before trying the syllables instead.
        val shift = near(pieces, timed)?.shiftMs ?: far(pieces, timed)
        if (shift != null) return shift
        // Syllable times are estimates. Fragments on either side of music must stand on their own.
        return pieces.groupBy { it.section }.values.firstNotNullOfOrNull { section ->
            if (section.none { it.ms != it.wordMs }) null
            else near(section, timed, syllables = true)?.shiftMs
        }
    }

    /**
     * The first of [lines], [shiftMs] off as a whole, sung at [fromMs] or after it, when heard there but no
     * line's told where. Only a timed line: one a timing sheet couldn't place has no time to be off from.
     * With none timed after [fromMs], the last timed one, as it's still sung. -1 when none is timed, though
     * then nothing says how far off the lines are.
     */
    fun firstSungFrom(lines: List<LyricLine>, shiftMs: Long, fromMs: Long): Int =
        lines.indexOfFirst { it.heard && it.timeMs + shiftMs >= fromMs }.takeIf { it >= 0 } ?: lines.indexOfLast { it.heard }

    /**
     * Where each of [lines] heard sung starts, by index, once they're [shiftMs] off as a whole. A line
     * timed word by word is placed by most of its words heard. One timed a line at a time is placed by
     * its first two words heard one after the other, or by the words heard just before a pair, as many
     * as come before it in the line, a few at most, and matching none: the model often mishears a
     * line's first word. One heard only a little off, as near as a word is heard, or heard but not
     * told where it starts, stays [shiftMs] off.
     */
    fun linesMs(sung: Sung, songAt: (Long) -> Long, lines: List<LyricLine>, shiftMs: Long): Map<Int, Long> =
        heardStarts(sung, songAt, lines, shiftMs).mapNotNull { start ->
            val line = start.line
            val startMs = start.ms ?: return@mapNotNull (line to lines[line].timeMs + shiftMs).takeIf { start.words >= 2 }
            val off = startMs - lines[line].timeMs - shiftMs
            if (abs(off) > LINE_OFF_MS) null else line to lines[line].timeMs + shiftMs + if (abs(off) >= OWN_LINE_MS) off else 0L
        }.toMap()

    /**
     * Each of [lines] heard in [sung], about [shiftMs] off as a whole, in order: where it's heard to start, null when
     * nothing heard tells, as [linesMs] has it, and how many of its words were heard together.
     */
    private fun heardStarts(sung: Sung, songAt: (Long) -> Long, lines: List<LyricLine>, shiftMs: Long): List<HeardStart> {
        val heard = heardPieces(sung) { songAt(it) - HEARD_LATE_MS }
        if (heard.isEmpty()) return emptyList()
        val from = heard.first().ms - LINE_OFF_MS
        val to = latestMs(heard) + LINE_OFF_MS
        val near = lines.indices.filter { lines[it].heard && lines[it].timeMs + shiftMs in from..to }
        // When a line's later words are guessed to be sung tells nothing here, so the next line's start isn't needed.
        val timed = near.flatMap { line -> wordsOf(lines[line], null, line) }
        val pairs = matched(heard.map { it.text }, timed.map { it.text })
        val matchedHeard = pairs.map { it.first }.toSet()
        return pairs.groupBy { (_, t) -> timed[t].line }.map { (line, matches) ->
            // Keep the order across repeated lines, but count only words sung together for each one.
            val its = together(matches, heard)
            val startMs = if (lines[line].words.isNotEmpty()) {
                val offs = its.mapNotNull { (h, t) -> timed[t].ms?.let { heard[h].ms - it } }
                offs.takeIf { it.size >= 2 }?.sorted()?.let { it[it.size / 2] + lines[line].timeMs }
            } else {
                prefixStart(its, timed, heard, matchedHeard)
            }
            HeardStart(line, startMs, its.size)
        }
    }

    /** The [line]th line heard, where it's heard to start, when told, and how many of its [words] were heard together. */
    private class HeardStart(val line: Int, val ms: Long?, val words: Int)

    /** A distinct phrase supplies enough content without waiting for several sparse lines. */
    fun canPlaceAlone(line: LyricLine, lines: List<LyricLine>): Boolean {
        val words = pieces(line.text)
        return distinctLine(words, line, lines, words.size)
    }

    private fun distinctLine(heard: List<String>, line: LyricLine, lines: List<LyricLine>, support: Int = matched(heard, pieces(line.text)).size): Boolean {
        return support >= MIN_WORDS && lines.none { it !== line && matched(heard, pieces(it.text)).size * FAR_CLEARLY >= support }
    }

    private fun together(matches: List<Pair<Int, Int>>, heard: List<Heard>) =
        matches.groupBy { (h) -> heard[h].section }.values.maxBy { it.size }

    private fun prefixStart(its: List<Pair<Int, Int>>, timed: List<Word>, heard: List<Heard>, matchedHeard: Set<Int>): Long? {
        val (h, t) = its.first()
        val before = t - timed.indexOfFirst { it.line == timed[t].line }
        // A pair: the next word of the line heard right after.
        val pair = its.getOrNull(1) == (h + 1 to t + 1) && heard[h + 1].ms - heard[h].ms < PAIR_MS
        // A misheard word can supply the start of a phrase only on the same side of a break.
        if (h < before || heard[h - before].section != heard[h].section) return null
        return heard[h - before].ms.takeIf { pair && before <= MAX_MISHEARD && (h - before until h).none { it in matchedHeard } }
    }

    private fun distinctLineShift(heard: List<Heard>, near: List<LyricLine>, timed: List<Word>, pairs: List<Pair<Int, Int>>, lines: List<LyricLine>): Long? {
        val used = pairs.map { it.first }.toSet()
        val shifts = pairs.groupBy { (_, t) -> timed[t].line }.mapNotNull { (line, matches) ->
            val its = together(matches, heard)
            if (!distinctLine(its.map { (h) -> heard[h].text }, near[line], lines)) return@mapNotNull null
            val known = its.mapNotNull { (h, t) -> timed[t].ms?.let { (heard[h].ms - it) to line } }
            val shift = agreed(known, AGREE_MS) { it.size * 2 > known.size }
                ?: prefixStart(its, timed, heard, used)?.minus(near[line].timeMs)
            shift?.let { it to line }
        }
        return agreed(shifts, AGREE_MS) { it.size * 2 > shifts.size }
    }

    private class NearMatch(val shiftMs: Long, val matching: Int, val lines: Set<Int>)

    /**
     * How far off the lines timed near what was [heard] are, and how many words heard match them; null when too few.
     * Try the word starts first. Use [syllables] only for a phrase that runs across lines.
     */
    private fun near(heard: List<Heard>, lines: List<LyricLine>, syllables: Boolean = false): NearMatch? {
        fun guessedAt(piece: Heard) = if (syllables) piece.ms else piece.wordMs
        // Only the lines near what was heard, so a chorus sung again elsewhere isn't matched to it.
        val from = heard.first().ms - MAX_SHIFT_MS
        val to = latestMs(heard) + MAX_SHIFT_MS
        val nearIndices = lines.indices.filter { lines[it].timeMs in from..to }
        val near = nearIndices.map(lines::get)
        val timed = near.indices.flatMap { line -> wordsOf(near[line], near.getOrNull(line + 1)?.timeMs, line) }
        val pairs = matched(heard.map { it.text }, timed.map { it.text })
        // Lines timed a line at a time have a time for their first words only, so a few lines are enough.
        val told = agreed(pairs.mapNotNull { (h, t) -> timed[t].ms?.let { (heard[h].ms - it) to timed[t].line } }, AGREE_MS) {
            it.size >= MIN_WORDS || it.distinctBy { (_, line) -> line }.size >= MIN_LINES
        }
            ?: distinctLineShift(heard, near, timed, pairs, lines)
            // Or else when the rest of a line's words are sung by where they are in it: a guess, so it takes more of them.
            ?: agreed(pairs.map { (h, t) -> (guessedAt(heard[h]) - timed[t].guessMs) to timed[t].line }, GUESSED_AGREE_MS) {
                it.size >= MIN_GUESSED && it.distinctBy { (_, line) -> line }.size >= MIN_LINES
            }
            ?: return null
        if (syllables && !crossesLine(heard, timed, pairs, told)) return null
        val shift = told - HEARD_LATE_MS
        val matchedLines = buildSet {
            for ((h, t) in pairs) {
                if (agreesWith(heard[h].ms, guessedAt(heard[h]), timed[t], told)) add(nearIndices[timed[t].line])
            }
        }
        return NearMatch(shift, pairs.size, matchedLines).takeIf { abs(shift) <= MAX_SHIFT_MS }
    }

    private fun agreesWith(pieceMs: Long, guessedMs: Long, word: Word, told: Long): Boolean {
        val ms = word.ms
        return if (ms != null) abs(pieceMs - ms - told) <= AGREE_MS
        else abs(guessedMs - word.guessMs - told) <= GUESSED_AGREE_MS
    }

    /**
     * A phrase heard as one word can tell where the next line starts. Its first match in that line
     * must agree with the shift, or an unrelated match could make a rest count as singing.
     */
    private fun crossesLine(heard: List<Heard>, timed: List<Word>, pairs: List<Pair<Int, Int>>, shift: Long) =
        pairs.zipWithNext().any { (a, b) ->
            val next = heard[b.first]
            val word = timed[b.second]
            heard[a.first].word == next.word && timed[a.second].line != word.line &&
                next.ms != next.wordMs && abs(next.ms - word.guessMs - shift) <= GUESSED_AGREE_MS
        }

    /**
     * Lines timed much further off than [near] looks, e.g. for a release with a longer intro, as
     * YouTube Music's own words for one of its releases can be: each place in the song the words
     * heard could be is tried, and the one where by far the most of them agree, over several lines,
     * is where they are. A chorus heard that's sung as much elsewhere tells nothing.
     */
    private fun far(heard: List<Heard>, lines: List<LyricLine>): Long? {
        val timed = lines.indices.flatMap { line -> wordsOf(lines[line], lines.getOrNull(line + 1)?.timeMs, line) }
        val tries = heard.flatMap { piece -> timed.filter { it.text == piece.text }.map { piece.ms - it.guessMs } }.map { it / FAR_STEP_MS * FAR_STEP_MS }.distinct()
        val found = tries.mapNotNull { offset ->
            // Near reads only when lines and their words start, so their ends stay.
            near(heard, lines.map { it.copy(timeMs = it.timeMs + offset, words = it.words.map { word -> word.copy(timeMs = word.timeMs + offset) }) })
                ?.let { NearMatch(offset + it.shiftMs, it.matching, it.lines) }
        }.sortedByDescending { it.matching }
        val best = found.firstOrNull()?.takeIf { it.matching >= MIN_FAR_WORDS } ?: return null
        val other = found.firstOrNull { abs(it.shiftMs - best.shiftMs) > AGREE_MS }
        // Where the lines are is a place too, though the words heard there may not agree how far off they are.
        // Exclude the matched lines themselves: a line shifted 10-19 s still overlaps the 20 s hearing window.
        val stays = abs(best.shiftMs) > MAX_SHIFT_MS && matchingWhereTimed(heard, lines, best.lines) * FAR_CLEARLY >= best.matching
        return best.shiftMs.takeIf { !stays && (other == null || other.matching * FAR_CLEARLY < best.matching) }
    }

    /**
     * How far off the timed [lines] are by two whiles heard one after the other, [earlier] by [earlierAt]'s clock
     * and then [sung] by [songAt]'s, when neither tells it alone: words timed for another take are off all
     * through the song, so the few words each while makes out, sung one after the other where their lines
     * would be that far off, agree. Each while counts on lines of its own, with words enough of its own, and
     * neither is heard better elsewhere, nor about as well where the lines are timed, as a chorus heard as
     * another would be. Only where by far the most of their words agree across the whole song, as a chorus
     * sung again would agree as well somewhere else. Null when they don't. How far is where most of their
     * words say, or where the lines either heard start say, when two or more of those agree about as far off.
     */
    fun corroboratedMs(earlier: Sung, earlierAt: (Long) -> Long, sung: Sung, songAt: (Long) -> Long, lines: List<LyricLine>): Long? {
        val whiles = listOf(heardPieces(earlier, earlierAt), heardPieces(sung, songAt))
        if (whiles.any { it.isEmpty() } || whiles[1].first().ms < latestMs(whiles[0])) return null
        val timed = lines.filter { it.heard }
        val words = timed.indices.flatMap { line -> wordsOf(timed[line], timed.getOrNull(line + 1)?.timeMs, line) }
        val sameText = words.groupBy { it.text }
        val tries = whiles.flatten().flatMap { piece -> sameText[piece.text].orEmpty().map { Math.floorDiv(piece.ms - it.guessMs, FAR_STEP_MS) * FAR_STEP_MS } }.distinct()
        val found = tries.associateWith { offset -> whiles.map { runsAt(it, words, offset) } }
        val (best, both) = found.entries.maxByOrNull { (_, both) -> both.sumOf { it.size } } ?: return null
        val count = both.sumOf { it.size }
        val its = both.map { pairs -> pairs.map { it.second }.toSet() }
        // Half of what one while must make out to place lines this far off, in each: a couple of letters of a Japanese
        // word, heard in one while, agree with almost anything the other heard.
        val enough = both.all { it.size >= MIN_FAR_WORDS / 2 } && its.sumOf { it.size } >= MIN_LINES && its[0].none { it in its[1] }
        val clearly = found.filterKeys { abs(it - best) > 2 * LINE_OFF_MS }.values.all { other ->
            other.sumOf { it.size } * FAR_CLEARLY < count && other.indices.all { other[it].size <= both[it].size }
        }
        if (!enough || !clearly) return null
        // As for [far], where the lines are timed is a place too: a while whose words match the lines timed while it was
        // heard about half as well as they agree here is more likely a chorus heard as another. Counted alike, one after
        // the other, as a Japanese line's letters one at a time match almost any other line's.
        if (abs(best) > MAX_SHIFT_MS && whiles.indices.any { runsWhereTimed(whiles[it], timed, its[it]) * FAR_CLEARLY >= both[it].size }) return null
        val offs = both.flatten().map { it.first }.sorted()
        val guessed = offs[offs.size / 2] - HEARD_LATE_MS
        // Where in a line a word is sung is a guess by its letters, a second or more off, but where a line starts is
        // what its timing says. Lines heard starting about as far off, two that agree at least, tell more closely.
        val starts = listOf(earlier to earlierAt, sung to songAt).flatMap { (heard, at) ->
            heardStarts(heard, at, lines, guessed).mapNotNull { start -> start.ms?.let { (it - lines[start.line].timeMs) to start.line } }
        }.filter { abs(it.first - guessed) <= 2 * LINE_OFF_MS }.distinctBy { it.second }
        return agreed(starts, AGREE_MS) { it.size >= 2 } ?: guessed
    }

    /**
     * The pieces of [heard] that match [words] [offsetMs] later than they're timed, within a line of it, and the next
     * or last heard matching the next or last word too, so not one alone: how far off each is, and its line.
     */
    private fun runsAt(heard: List<Heard>, words: List<Word>, offsetMs: Long): List<Pair<Long, Int>> {
        val from = heard.first().ms - LINE_OFF_MS
        val to = latestMs(heard) + LINE_OFF_MS
        val near = words.filter { it.guessMs + offsetMs in from..to }
        val pairs = matched(heard.size, near.size) { h, t -> heard[h].text == near[t].text && abs(heard[h].ms - near[t].guessMs - offsetMs) <= LINE_OFF_MS }
        val run = inRuns(pairs)
        return pairs.filter { it in run }.map { (h, t) -> (heard[h].ms - near[t].guessMs) to near[t].line }
    }

    /** Which of [pairs] are of a heard piece matching a word right after or before another heard matching the word next to it. */
    private fun inRuns(pairs: List<Pair<Int, Int>>) =
        pairs.zipWithNext().filter { (a, b) -> b.first == a.first + 1 && b.second == a.second + 1 }.flatMap { it.toList() }.toSet()

    /** How many words [heard] match the lines timed to be sung while they were heard, however far off each says it is. */
    private fun matchingWhereTimed(heard: List<Heard>, lines: List<LyricLine>, exclude: Set<Int>) = matchedWhereTimed(heard, lines, exclude).size

    /** Of those, how many are heard one after the other matching words one after the other, as [runsAt] counts them. */
    private fun runsWhereTimed(heard: List<Heard>, lines: List<LyricLine>, exclude: Set<Int>) = inRuns(matchedWhereTimed(heard, lines, exclude)).size

    private fun matchedWhereTimed(heard: List<Heard>, lines: List<LyricLine>, exclude: Set<Int>): List<Pair<Int, Int>> {
        val lastMs = latestMs(heard)
        val here = lines.filterIndexed { index, line ->
            index !in exclude && line.timeMs <= lastMs && (lines.getOrNull(index + 1)?.timeMs ?: Long.MAX_VALUE) > heard.first().ms
        }
        // Which words only: not when, nor which line.
        val timed = here.flatMap { wordsOf(it, null, 0) }
        return matched(heard.map { it.text }, timed.map { it.text })
    }

    /** When the latest of [heard] is heard: a phrase spread over the time it's sung can go on past the next word heard. */
    private fun latestMs(heard: List<Heard>) = heard.fold(heard.first().ms) { latest, piece -> maxOf(latest, piece.ms) }

    /** Where most of [shifts], each with its line, agree within [within] ms; null when they're too few to tell, or split. */
    private fun agreed(shifts: List<Pair<Long, Int>>, within: Long, enough: (List<Pair<Long, Int>>) -> Boolean): Long? {
        if (shifts.isEmpty()) return null
        val agreed = shifts.map { (shift) -> shifts.filter { abs(it.first - shift) <= within } }.maxBy { it.size }
        if (!enough(agreed) || agreed.size * 2 < shifts.size) return null
        return agreed.map { it.first }.sorted()[agreed.size / 2]
    }

    /** A word of the [line]th line, when it's sung if the lyrics say, and about when by where it is in the line. */
    private class Word(val text: String, val ms: Long?, val guessMs: Long, val line: Int)

    /**
     * A line's words, each with when it's sung: every one timed word by word, or else its first, as
     * the line starts with it. Its first that's sung, so a line opening with "♪" or "-" keeps its time.
     * The rest are guessed by their letters, the line sung over most of the time until [nextMs].
     */
    private fun wordsOf(line: LyricLine, nextMs: Long?, index: Int): List<Word> {
        val words = line.words.ifEmpty { listOf(TimedWord(line.timeMs, line.text)) }.flatMap { word ->
            pieces(word.text).mapIndexed { at, text -> text to word.timeMs.takeIf { at == 0 } }
        }
        val letters = words.sumOf { it.first.length }
        val sungFor = (nextMs ?: (line.timeMs + LAST_LINE_MS)) - line.timeMs
        var before = 0
        return words.map { (text, ms) ->
            Word(text, ms, ms ?: (line.timeMs + sungFor * before * 4 / 5 / letters), index).also { before += text.length }
        }
    }

    private fun pieces(text: String) = SpokenWords.pieces(text)

    /** A piece of a word heard: where it's sung, about, and where its word starts, by the song's clock. */
    private class Heard(val text: String, val ms: Long, val wordMs: Long, val word: Int, val section: Int)

    /**
     * The pieces of the words in [sung], each where it's sung by [songAt]'s clock. The speech model hears a Japanese
     * line as one word: its letters are spread till the next word heard, as [SpokenWords.phraseLetterMs] has it, and
     * the last word's a letter each [SungTiming.LETTER_MS], as nothing heard after it says how long it went on.
     * A word's other pieces are all at its start.
     */
    private fun heardPieces(sung: Sung, songAt: (Long) -> Long): List<Heard> = buildList {
        val cues = SoundCues()
        var section = 0
        sung.words.forEachIndexed { index, word ->
            val text = cues.singingIn(word.text)
            if (text != word.text) section = size
            if (text.isEmpty()) return@forEachIndexed
            val ms = songAt(sung.startedAtMs + word.atMs)
            // A parenthesized echo can run into the next phrase, as in "(Oh, oh)Tonight".
            // The written words can match the echo too. Keep its share of the phrase's time.
            val its = pieces(if (text != word.text && ')' in word.text) word.text else text)
            val untilMs = sung.words.getOrNull(index + 1)?.let { songAt(sung.startedAtMs + it.atMs) } ?: (ms + its.sumOf { SpokenWords.sungLetters(it) } * SungTiming.LETTER_MS)
            val letterMs = SpokenWords.phraseLetterMs(its, ms, untilMs) ?: 0L
            var before = 0
            for (piece in its) {
                add(Heard(piece, ms + before * letterMs, ms, index, section))
                before += SpokenWords.sungLetters(piece)
            }
        }
    }

    /** Which of [heard] match which of [timed], in order, as many as can: index pairs. */
    private fun matched(heard: List<String>, timed: List<String>) = matched(heard.size, timed.size) { h, t -> heard[h] == timed[t] }

    /** Which of [heard] heard match which of [timed] timed, by [same], in order, as many as can: index pairs. */
    private fun matched(heard: Int, timed: Int, same: (Int, Int) -> Boolean): List<Pair<Int, Int>> {
        val most = Array(heard + 1) { IntArray(timed + 1) }
        for (h in heard - 1 downTo 0) for (t in timed - 1 downTo 0) {
            most[h][t] = if (same(h, t)) most[h + 1][t + 1] + 1 else maxOf(most[h + 1][t], most[h][t + 1])
        }
        val pairs = mutableListOf<Pair<Int, Int>>()
        var h = 0
        var t = 0
        while (h < heard && t < timed) {
            when {
                same(h, t) -> pairs += (h++ to t++)
                most[h + 1][t] >= most[h][t + 1] -> h++
                else -> t++
            }
        }
        return pairs
    }

    /** Words heard that must match, and agree, to tell; or as few as the lines they're in, when in this many. */
    private const val MIN_WORDS = 5
    private const val MIN_LINES = 3

    /** How far apart words may say the words are and still agree: about how far off one is heard. */
    private const val AGREE_MS = 400L

    /** Guessed words that must agree to tell, and how far apart they may be: more, as a guess is further off. */
    private const val MIN_GUESSED = 8
    private const val GUESSED_AGREE_MS = 500L

    /** About how long a last line is sung, with no next one to say. */
    private const val LAST_LINE_MS = 3_000L

    /**
     * The model hears a word about this long after it starts: measured against where each word of a
     * song is really sung, both on a phone and from the recording itself.
     */
    const val HEARD_LATE_MS = 400L

    /** Words timed further off than this are only found where by far the most words heard agree. */
    const val MAX_SHIFT_MS = 10_000L

    /** Words heard that must match to place lines timed further off, and by how many times more than anywhere else. */
    private const val MIN_FAR_WORDS = 8
    private const val FAR_CLEARLY = 2

    /** A line heard further than this from where the rest are is another line; one heard less than [OWN_LINE_MS] off isn't off by itself. */
    private const val LINE_OFF_MS = 1_000L
    private const val OWN_LINE_MS = 150L

    /** How many of a line's first words may be misheard, and it still be told where it starts by the words heard in their place. */
    private const val MAX_MISHEARD = 2

    /** Two words heard further apart than this aren't sung one after the other. */
    private const val PAIR_MS = 1_000L

    /** How close together the places tried for far-off lines are: as close as words heard can tell apart. */
    private const val FAR_STEP_MS = 1_000L
}

/** What was heard sung of songs whose words have no timing, per recording and words, so they're timed from the start when played again. */
internal class HeardSongs(private val cache: LookupCache) {
    suspend fun load(song: MusicMetadata, words: String): List<HeardStretch> {
        val json = cache.get(keyOf(song, words)) ?: return emptyList()
        // Kept by an older Crosstune some other way, it's heard again.
        return runCatching { JSONArray(json).let { all -> (0 until all.length()).map { stretch(all.getJSONObject(it)) } } }.getOrDefault(emptyList())
    }

    suspend fun save(song: MusicMetadata, words: String, heard: List<HeardStretch>) {
        val kept = heard.takeLast(MAX_STRETCHES).map { stretch ->
            JSONObject().put("from", stretch.fromMs).put("to", stretch.toMs)
                .put("words", JSONArray(stretch.words.map { (text, ms) -> JSONArray().put(text).put(ms) }))
                .apply {
                    if (stretch.aligned.isNotEmpty()) {
                        put("aligned", JSONObject().apply { stretch.aligned.forEach { (line, ms) -> put(line.toString(), ms) } })
                    }
                }
        }
        cache.keep(keyOf(song, words), JSONArray(kept).toString())
    }

    private fun stretch(json: JSONObject): HeardStretch {
        val words = json.getJSONArray("words")
        val aligned = json.optJSONObject("aligned")?.let { map ->
            buildMap { map.keys().forEach { key -> key.toIntOrNull()?.let { put(it, map.getLong(key)) } } }
        }.orEmpty()
        return HeardStretch(
            json.getLong("from"),
            json.getLong("to"),
            (0 until words.length()).map { words.getJSONArray(it).let { word -> word.getString(0) to word.getLong(1) } },
            aligned,
        )
    }

    companion object {
        /** Other words for the song are other lines, so they're heard again. */
        fun keyOf(song: MusicMetadata, words: String) = RecordingKey.of(song) + "\u0000" + words.hashCode().toString(16)

        /**
         * Half an hour heard: a song up to 15 minutes long heard through twice, as hearing stops there, so
         * none of it is lost. Hearing a longer one stops here too. The oldest go first.
         */
        const val MAX_STRETCHES = 90
    }
}

/** The songs whose words were heard sung and lined up, per recording and words, so each is heard once. */
internal class SungStore(private val preferences: SharedPreferences) {
    fun heard(song: MusicMetadata, lines: List<LyricLine>): Boolean = keyOf(song, wordsFingerprint(lines)) in all(TIMING)

    fun save(song: MusicMetadata, lines: List<LyricLine>) = save(TIMING, song, lines)

    fun scored(song: MusicMetadata, lines: List<LyricLine>): Boolean = keyOf(song, wordsFingerprint(lines)) in all(READINGS)

    fun saveScores(song: MusicMetadata, lines: List<LyricLine>) = save(READINGS, song, lines)

    private fun save(key: String, song: MusicMetadata, lines: List<LyricLine>) {
        // The oldest go first once there are many.
        val words = keyOf(song, wordsFingerprint(lines))
        val all = (all(key) - words).toList().takeLast(MAX_SONGS - 1) + words
        preferences.edit { putString(key, all.joinToString("\n")) }
    }

    /** Changes of spelling keep the timing heard, but the new spelling can have different readings to listen for. */
    fun carry(song: MusicMetadata, from: String, lines: List<LyricLine>) {
        if (keyOf(song, from) in all(TIMING)) save(song, lines)
    }

    private fun all(key: String): Set<String> = preferences.getString(key, null)?.split('\n')?.toCollection(LinkedHashSet()) ?: emptySet()

    /** Other words for the song are timed their own way, so they're heard again. */
    private fun keyOf(song: MusicMetadata, words: String) = (RecordingKey.of(song) + "\u0000" + words).replace('\n', ' ')

    private companion object {
        const val TIMING = "sung_heard"
        const val READINGS = "sung_readings_scored"
        const val MAX_SONGS = 300
    }
}

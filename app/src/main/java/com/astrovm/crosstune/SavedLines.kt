package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

/** A line kept to study later, with what helped read it then, and the song it's from. */
internal data class SavedLine(
    val text: String,
    val reading: String? = null,
    val romanized: String? = null,
    val translation: String? = null,
    val title: String,
    val artist: String,
    /** What ChatGPT said the line means, when asked. */
    val explanation: String? = null,
    /** How many days it waits to come back once learned, as in Anki; 0, still being learned. */
    val interval: Int = 0,
    /** How fast that grows, in percent, as in Anki: lower, for a line that's hard. */
    val ease: Int = START_EASE,
    /** 1, on its last learning step, or relearning after a miss; 0, on the first. */
    val step: Int = 0,
    /** When it's next practised, in milliseconds since 1970; 0, right away. */
    val due: Long = 0,
    /** Where it's sung, to play it again; null when not timed. */
    val startMs: Long? = null,
    /**
     * Where the words of it end, when the words say so, or else where the next line starts.
     * The last line, with no next one, is given a few seconds. Null when not timed.
     */
    val endMs: Long? = null,
    /** Where the next line starts, when one does, so play stops there instead of running into it. */
    val nextMs: Long? = null,
    /** How long the recording the words were timed on lasts, when that's known. */
    val lengthMs: Long? = null,
    /** The app's last video lead, for when it cannot name the recording at practice time. */
    val leadMs: Long = 0,
    /** The app it played in, by package, which plays it again. */
    val app: String? = null,
    /** The song's cover, when it had one. */
    val artworkUrl: String? = null,
    /** For a word, the line it's sung in. */
    val line: String? = null,
    /** The line in pieces, each with how it reads over it when that isn't plain from it, e.g. kanji with their kana. */
    val ruby: List<Ruby>? = null,
    /** Its reading put right by hand, which stays when the song's are read again. */
    val readByHand: Boolean = false,
    /** Its romaji as a keyboard spells it, when that's not as [romanized] says it. */
    val typed: String? = null,
    /** How the other kinds of card it makes, by [CardType.id], are going, each as [interval], [ease], [step] and [due] are for the first kind. */
    val reviews: Map<String, Review> = emptyMap(),
    /** Which kind of card it is now, by [CardType.id]; its own schedule is the one in [interval], [ease], [step] and [due]. Not kept. */
    val cardType: String = READ_TYPE,
    /**
     * The [Readings.VERSION] that read it, so it's read again once the dictionary reads otherwise: what of its
     * [ruby] has no [Ruby.by] is that version's. Null when not read, or kept before this was, when what UtaTen
     * or ChatGPT put right wasn't marked either, so the dictionary's can't be told from theirs.
     */
    val readWith: Int? = null,
    /** Which copy of the same words was kept, even when none of them had times yet. */
    val repeat: SavedRepeat? = null,
    /** The recording and words whose singing gave this time, so it can change as the hearing is refined. */
    val heardFor: String? = null,
    /** True when the playing video supplied [lengthMs] because the lyrics had no length. */
    val videoLength: Boolean = false,
) {
    /** It as the card of kind [id], with that card's schedule in the place of the first kind's. */
    fun forType(id: String): SavedLine {
        if (id == READ_TYPE) return copy(cardType = id)
        val review = reviews[id] ?: Review()
        return copy(cardType = id, interval = review.interval, ease = review.ease, step = review.step, due = review.due)
    }

    /** Whether it was read by an older dictionary than this version's, and is to be read again. */
    val readByOlder get() = readWith != null && readWith < Readings.VERSION

    /**
     * Whether it can be read again, keeping what was put right in it, see [marked]. A word read by hand, with no parts,
     * stays as it is.
     */
    val rereadable get() = !readByHand || ruby != null

    /**
     * Its parts, with what the user put right in them marked as theirs. A line read by hand before the user's readings
     * were marked has none: the parts [script]'s dictionary reads otherwise now count as the user's, and the rest as the
     * dictionary's, to be read again. Null when it has no parts.
     */
    fun marked(script: Script): List<Ruby>? {
        val parts = ruby ?: return null
        if (!readByHand || parts.any { it.by != null }) return parts
        val dictionary = Readings.of(listOf(text), script).single().parts.placed().toSet()
        return parts.placed().map { (at, part) -> if (part.reading != null && (at to part) !in dictionary) part.copy(by = Reader.USER) else part }
    }

    /** It read as [read] says, by this version's dictionary; with none, as nothing reads it. */
    fun readBy(read: LineReading?): SavedLine = copy(
        reading = read?.reading?.takeIf { it != text },
        romanized = read?.romanized?.takeIf { it.isNotBlank() && it != read.reading },
        ruby = read?.parts?.takeIf { parts -> parts.any { it.reading != null } },
        typed = read?.typed?.takeIf { it.isNotBlank() && it != read.romanized },
        readWith = read?.let { Readings.VERSION }
    )

    /**
     * It read as [now], the same line read as its song's words read now, but for the readings UtaTen, ChatGPT or
     * the user put right in it, which stay where they are in the line: UtaTen's and ChatGPT's where [now] has only the
     * dictionary's, and the user's over all. Where
     * [now] splits the line otherwise around one, so it can't take it, as one word 三本 for 三 and 本 put right one
     * by one, that stretch stays as it was. Unchanged when the two don't write the same line. Read in [script].
     */
    fun rereadAs(now: SavedLine, script: Script): SavedLine {
        val parts = now.ruby ?: listOf(Ruby(text))
        val kept = ruby ?: return copy(reading = now.reading, romanized = now.romanized, ruby = now.ruby, typed = now.typed, readWith = now.readWith)
        val marked = { user: Boolean -> { index: Int ->
            kept[index].reading != null && kept[index].by?.takeUnless { it == Reader.HEARD }?.let { it == Reader.USER } == user
        } }
        // UtaTen's and ChatGPT's stay where [now] puts nothing right; the user's, over what [now] puts right too.
        val theirs = keptOver(kept, parts, over = false, marked(false)) ?: return this
        val read = keptOver(kept, theirs, over = true, marked(true)) ?: return this
        if (read == parts) return copy(reading = now.reading, romanized = now.romanized, ruby = now.ruby, typed = now.typed, readWith = now.readWith)
        return readBy(Readings.readAs(read, script))
    }

    /**
     * It, line [was] of its song's words before they changed, read as the words read now, in [script], with what UtaTen,
     * ChatGPT or the user put right in [was] laid over it where the same letters moved: the user's over all, the rest where
     * nothing's put right there already, see [rereadAs]. Read by the dictionary first, when the words weren't read yet as
     * it moved. Still read by hand while something the user put right is in it.
     */
    fun carrying(was: SavedLine, script: Script): SavedLine {
        val kept = was.marked(script)?.takeIf { parts -> parts.any { it.by != null && it.reading != null } } ?: return this
        val now = if (readWith != null) this else readBy(Readings.of(listOf(text), script).single())
        val carried = copy(ruby = movedTo(kept, was.text, text)).rereadAs(now, script)
        return carried.copy(readByHand = was.readByHand && carried.ruby.orEmpty().any { it.by == Reader.USER })
    }

    /**
     * It with what [edited], [seen] read again by hand, changed in [seen], where it changed it: the rest stays as it's
     * kept now, put right meanwhile or not. Null when that changes nothing, or it's another line now.
     */
    fun editedAs(seen: SavedLine, edited: SavedLine): SavedLine? {
        val parts = ruby
        val seenParts = seen.ruby
        val editedParts = edited.ruby
        // A word, read as a whole.
        if (seenParts == null || editedParts == null) {
            return if (parts != null) null else copy(reading = edited.reading, romanized = edited.romanized, readByHand = true, typed = edited.typed).takeIf { it != this }
        }
        if (parts == null) return null
        val before = seenParts.placed().toSet()
        val placed = editedParts.placed()
        val read = keptOver(editedParts, parts, over = true) { placed[it] !in before } ?: return null
        return if (read == parts) null else readByHand(Readings.readAs(read))
    }

    /** It read as [read] says, put right by hand. */
    private fun readByHand(read: LineReading) = copy(
        ruby = read.parts, reading = read.reading, romanized = read.romanized.takeIf { it.isNotBlank() }, readByHand = true,
        typed = read.typed.takeIf { it.isNotBlank() && it != read.romanized }
    )

    /** Whether it can be played in the music app: it knows where it's sung. */
    val timed get() = startMs != null && endMs != null

    /** It in Latin letters, as typed when [typed] and it's spelled otherwise, or as said; null when it has none. */
    fun latin(typed: Boolean): String? = (if (typed) this.typed ?: romanized else romanized)?.takeIf { it.isNotBlank() }

    /** It as [shown], when it can be, spelled as the [lyrics] are: its kanji in kana, for Japanese, or its Latin letters; otherwise as written. */
    fun shownAs(shown: WordsAs, lyrics: Learning): String = when (shown) {
        WordsAs.KANA -> (ruby?.kana ?: reading)?.takeIf { it.any(Readings::isJapanese) }?.inHiragana(lyrics.katakanaAsHiragana)
        WordsAs.LATIN -> latin(lyrics.romajiTyped)
        WordsAs.WRITTEN -> null
    } ?: text

    /** Whether it can be practised: it has a reading or a meaning to recall, or a sound to recall it by. */
    val practisable get() = translation != null || reading != null || timed

    /** Adopt a correction without changing this card's reading, side or review schedule. */
    fun withTimingFrom(line: SavedLine) = copy(
        startMs = line.startMs, endMs = line.endMs, nextMs = line.nextMs, lengthMs = line.lengthMs ?: lengthMs,
        videoLength = if (line.lengthMs != null) line.videoLength else videoLength,
        leadMs = line.leadMs, app = line.app ?: app, artworkUrl = artworkUrl ?: line.artworkUrl, repeat = line.repeat, heardFor = line.heardFor
    )

    fun isSame(other: SavedLine) = text == other.text && title == other.title && artist == other.artist

    /** Whether it's from [song]. */
    fun isOf(song: MusicMetadata) = title == song.title && artist == song.artist

    /** What of it can be read otherwise: its kanji, each with its reading, or a word as a whole. */
    val readable: List<Ruby> get() = ruby?.filter { it.reading != null } ?: listOfNotNull(reading?.takeIf { line != null }?.let { Ruby(text, it) })

    /**
     * Read as [readings] say, one for each of [readable], in kana, put right by hand: on its
     * words, in its kana and in its romaji. Kana written after a kanji, れる of 流れる, may be left
     * in or out; a reading that isn't kana is left out.
     */
    fun readAs(readings: List<String>): SavedLine {
        val parts = ruby
        if (parts == null) {
            val first = readings.firstOrNull() ?: return this
            val word = Readings.hiragana(first.trim())
            if (word.isEmpty() || !word.all(Readings::isKana) || line == null) return this
            return copy(reading = word, romanized = Readings.romaji(word), readByHand = true, typed = Readings.romaji(word, typed = true).takeIf { it != Readings.romaji(word) })
        }
        val out = parts.map { listOf(it) }.toMutableList()
        parts.indices.filter { parts[it].reading != null }.forEachIndexed { index, at ->
            val given = readings.getOrNull(index)?.trim()?.takeIf { it != parts[at].reading } ?: return@forEachIndexed
            // The part alone, with the kana written after it, so the reading lands on it and on no other with the same kanji.
            val end = (at + 1 until parts.size).firstOrNull { parts[it].reading != null || parts[it].text.any(Readings::isHan) } ?: parts.size
            val alone = parts.subList(at, end)
            val read = Readings.corrected(listOf(LineReading(alone, "", "")), listOf(ReadingFix(0, parts[at].text, given, Reader.USER))).first().parts
            if (read == alone) return@forEachIndexed
            out[at] = read
            for (i in at + 1 until end) out[i] = emptyList()
        }
        val read = out.flatten()
        return if (read == parts) this else readByHand(Readings.readAs(read))
    }
}

/** The card kept for [text] in the song whose words are open. */
internal fun UiState.savedLine(text: String): SavedLine? {
    val song = lyricsFor ?: return null
    return savedLines.firstOrNull { it.text == text && it.isOf(song) }
}

/** The index among [count] identical lines, counting from zero. */
internal data class SavedRepeat(
    val index: Int,
    val count: Int,
    val sheet: String?,
    val before: String?,
    val after: String?,
) {
    fun find(lines: List<String>, matches: List<Int>, timed: List<LyricLine>, savedAt: Long?): Int? {
        if (sheet != null && sheet == repeatSheetId(lines)) return matches.getOrNull(index)

        // Another source can insert a chorus or replace an earlier copy. The ordinal no longer identifies it.
        val byContext = matches.groupBy { line ->
            listOf(before to neighbour(lines, line, -1), after to neighbour(lines, line, 1))
                .count { (saved, here) -> saved != null && saved == here }
        }
        val strength = byContext.keys.maxOrNull() ?: return null
        val candidates = byContext.getValue(strength)
        if (strength > 0) candidates.singleOrNull()?.let { return it }
        return savedAt?.let { nearest(lines, candidates, timed, it) }
    }

    private fun nearest(lines: List<String>, candidates: List<Int>, timed: List<LyricLine>, start: Long): Int? {
        val distances = candidates.groupBy { index ->
            val row = timed.getOrNull(index)?.takeIf { it.heard && it.text == lines[index] } ?: return null
            abs(row.timeMs - start)
        }
        val closest = distances.keys.min()
        // With no unique context, a different repeat far from the original time isn't a match.
        return distances.getValue(closest).singleOrNull().takeIf { closest <= MAX_TIME_CHANGE_MS }
    }

    companion object {
        fun of(lines: List<String>, line: Int, index: Int, count: Int) =
            SavedRepeat(index, count, repeatSheetId(lines), neighbour(lines, line, -1), neighbour(lines, line, 1))

        // Timing can add or drop gaps without changing the order of the lines someone could save.
        // Heard readings use the actual line numbers, so their sheet still includes the gaps.
        private fun repeatSheetId(lines: List<String>) = wordsSheetId(lines.filterNot(String::isBlank))

        private fun neighbour(lines: List<String>, line: Int, side: Int) =
            lines.getOrNull(line + side)?.takeUnless { it.isBlank() || it == lines[line] }?.let(::wordsDigest)

        private const val MAX_TIME_CHANGE_MS = 2_000L
    }
}

/** The same ordered lyrics, without depending on the source or on any timing. */
internal fun wordsSheetId(lines: List<String>): String = wordsDigest(JSONArray(lines).toString())

private fun wordsDigest(text: String) =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).hex()

/**
 * The text layers and sizes picked independently for one side of a practice card. The words are written as
 * the lyrics write them, unless [wordsAs] is picked for this side; their Latin letters are always spelled as the lyrics spell them.
 */
internal data class CardSide(
    val words: Boolean = true,
    val wordsAs: WordsAs? = null,
    val readings: Boolean = false,
    val latin: Boolean = false,
    val translation: Boolean = false,
    val wordsScale: Float = 1f,
    val translationScale: Float = wordsScale,
    val readingScale: Float = 0.55f,
    val sound: Boolean = false
) {
    /** Whether no text layer is shown, so the side is the line itself, played, or nothing. */
    val bare: Boolean get() = !words && !readings && !latin && !translation

    /** How this side writes [line]'s words when the lyrics write them as [lyrics]: in kana only where it has kana, in Latin letters only where it has another script. */
    fun writes(line: SavedLine, lyrics: WordsAs): WordsAs {
        val script = cardScript(line)
        return when (val shown = wordsAs ?: lyrics) {
            WordsAs.KANA -> if (script == Script.JAPANESE) shown else WordsAs.WRITTEN
            WordsAs.LATIN -> if (script != null) shown else WordsAs.WRITTEN
            WordsAs.WRITTEN -> shown
        }
    }

    fun toJson(): JSONObject = JSONObject().put("words", words).put(PICKED_WORDS_AS, wordsAs?.name ?: JSONObject.NULL).put("readings", readings).put("latin", latin)
        .put("translation", translation).put("wordsScale", wordsScale.toDouble()).put("translationScale", translationScale.toDouble()).put("readingScale", readingScale.toDouble()).put("sound", sound)

    companion object {
        /** Null, or missing, the side writes the words as the lyrics do. */
        private const val PICKED_WORDS_AS = "pickedWordsAs"

        fun fromJson(json: JSONObject, defaults: CardSide): CardSide {
            val words = json.optDouble("wordsScale", defaults.wordsScale.toDouble()).toFloat().coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE)
            return CardSide(
                words = json.optBoolean("words", defaults.words),
                wordsAs = if (json.has(PICKED_WORDS_AS)) wordsAsNamed(json.optString(PICKED_WORDS_AS)) else if (json.has("wordsAs")) changedWordsAs(json.optString("wordsAs")) else defaults.wordsAs,
                readings = json.optBoolean("readings", defaults.readings),
                latin = json.optBoolean("latin", defaults.latin),
                translation = json.optBoolean("translation", defaults.translation),
                wordsScale = words,
                // Kept before it had a size of its own, it was as big as the words.
                translationScale = json.optDouble("translationScale", words.toDouble()).toFloat().coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE),
                readingScale = json.optDouble("readingScale", defaults.readingScale.toDouble()).toFloat().coerceIn(MIN_READING_SCALE, MAX_READING_SCALE)
            ).let {
                // Kept before it had a layer of its own, a side with no text was the line, played.
                it.copy(sound = if (json.has("sound")) json.optBoolean("sound") else defaults.sound || it.bare)
            }
        }

        /** Read from the keys it was kept under before there were kinds of card. */
        fun load(preferences: SharedPreferences, prefix: String, defaults: CardSide) = CardSide(
            words = preferences.getBoolean("${prefix}_words", defaults.words),
            wordsAs = changedWordsAs(preferences.getString("${prefix}_words_as", null)) ?: defaults.wordsAs,
            readings = preferences.getBoolean("${prefix}_readings", defaults.readings),
            latin = preferences.getBoolean("${prefix}_latin", defaults.latin),
            translation = preferences.getBoolean("${prefix}_translation", defaults.translation),
            wordsScale = preferences.getFloat("${prefix}_words_scale", defaults.wordsScale).coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE),
            translationScale = preferences.getFloat("${prefix}_words_scale", defaults.wordsScale).coerceIn(MIN_WORDS_SCALE, MAX_WORDS_SCALE),
            readingScale = preferences.getFloat("${prefix}_reading_scale", defaults.readingScale).coerceIn(MIN_READING_SCALE, MAX_READING_SCALE)
        ).let { it.copy(sound = preferences.getBoolean("${prefix}_sound", defaults.sound || it.bare)) }
    }
}

/** Each side keeps its own text layers, without changing the lyrics display settings. */
internal data class CardOptions(
    val front: CardSide = CardSide(),
    val back: CardSide = CardSide(readings = true, latin = true, translation = true, sound = true)
) {
    companion object {
        /** What was kept before there were kinds of card. */
        fun load(preferences: SharedPreferences): CardOptions {
            val front = CardSide(wordsAs = changedWordsAs(preferences.getString("card_front", null)))
            val back = CardSide(
                readings = preferences.getBoolean("card_readings", true),
                latin = preferences.getBoolean("card_latin", true),
                translation = preferences.getBoolean("card_translation", true),
                sound = true
            )
            return CardOptions(CardSide.load(preferences, "card_front", front), CardSide.load(preferences, "card_back", back))
        }
    }
}

private fun wordsAsNamed(name: String?): WordsAs? = WordsAs.entries.firstOrNull { it.name == name }

/** Kept before sides followed the lyrics, every side said how it wrote the words, as written unless changed: only a change was picked. */
private fun changedWordsAs(name: String?): WordsAs? = wordsAsNamed(name)?.takeIf { it != WordsAs.WRITTEN }

/** The lines kept, newest first, on the phone only. */
internal class SavedLinesStore(private val preferences: SharedPreferences) {

    private val leads = LeadStore(preferences)

    /** A named video has its own intro. Only an unnamed video can use the lead kept with the card. */
    fun leadFor(line: SavedLine, playing: Following?): Long {
        if (playing?.video != true) return 0L
        val lead = videoLead(line, playing) ?: return 0L
        val extra = if (line.videoLength) null else playing.durationMs?.let { duration -> line.lengthMs?.let { duration - it } }
        // Cards kept before videoLength stored the video's own length when the words gave none.
        val range = if (extra == 0L) LeadTiming.possible(0L).first..LeadTiming.possible(null).last else LeadTiming.possible(extra)
        return if (lead in range) lead else 0L
    }

    private fun videoLead(line: SavedLine, playing: Following): Long? {
        val recording = playing.recording
        if (recording == null) return line.leadMs.takeIf { line.app == null || line.app == playing.appPackage }
        // Some players give the video length with its name. Others give only the name.
        val song = MusicMetadata(line.title, line.artist, recordingId = recording)
        return leads.loadMostRecent(song.copy(lengthMs = playing.durationMs), song)
    }

    /**
     * The lines last read, with what they were read from, so they're only read again once that changes, here or anywhere
     * else the lines are kept: reading hundreds of them, and writing them as Japan writes, takes a while for each card graded.
     */
    @Volatile
    private var known: Pair<String, List<SavedLine>>? = null

    fun load(): List<SavedLine> = load(preferences.getString(KEY, null))

    /** The lines [kept] says, as kept. */
    private fun load(kept: String?): List<SavedLine> {
        if (kept == null) return emptyList()
        known?.takeIf { it.first == kept }?.let { return it.second }
        return read(kept).also { known = kept to it }
    }

    /** The lines [kept] says, read from it. */
    private fun read(kept: String): List<SavedLine> {
        val array = runCatching { JSONArray(kept) }.getOrNull() ?: return emptyList()
        return asJapanWrites(array.objects().mapNotNull { json ->
            val text = json.optString("text").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            SavedLine(
                text, json.text("reading"), json.text("romanized"), json.text("translation"), json.optString("title"), json.optString("artist"), json.text("explanation"),
                json.interval(), json.optInt("ease", START_EASE), json.optInt("step"), json.optLong("due"), json.time("start"), json.time("end"), json.time("next"), json.span("length"), json.optLong("lead"), json.text("app"), json.text("artwork"),
                json.text("line"), json.ruby()?.inLettersOf(text), json.optBoolean("byHand"), json.text("typed"), json.reviews(),
                readWith = (json.opt(READ_WITH) as? Int)?.takeIf { it > 0 },
                repeat = json.repeat(), heardFor = json.text("heardFor"), videoLength = json.optBoolean("videoLength")
            )
        })
    }

    /**
     * Lines of a Japanese song kept as a Chinese site wrote them, as Japan writes them, as the
     * song's words show now: see [Readings.asJapanWrites]. Their readings, worked out from China's
     * kanji, are left to be worked out again, but for those put right by hand.
     */
    private fun asJapanWrites(lines: List<SavedLine>): List<SavedLine> {
        val japanese = songsWithKana(lines)
        return lines.map { line ->
            val text = Readings.asJapanWrites(line.text)
            val sungIn = line.line?.let(Readings::asJapanWrites)
            when {
                line.title to line.artist !in japanese || (text == line.text && sungIn == line.line) -> line
                line.readByHand -> line.copy(text = text, line = sungIn, ruby = line.ruby?.let { parts ->
                    parts.mapIndexed { index, part -> part.copy(text = if (index == parts.lastIndex) Readings.asJapanWrites(part.text) else Readings.inJapansKanji(part.text)) }
                })
                else -> line.copy(text = text, line = sungIn, reading = null, romanized = null, ruby = null, typed = null)
            }
        }
    }

    /**
     * Keeps [line], or lets it go when it's kept already. With [MAX] kept, the one learned best makes
     * room, the oldest of those, rather than one still being learned.
     */
    fun toggle(line: SavedLine): List<SavedLine> {
        val saved = load()
        if (saved.any { it.isSame(line) }) return save(saved.filterNot { it.isSame(line) })
        val room = if (saved.size < MAX) saved else saved.minus(saved.asReversed().maxBy { it.interval })
        return save(listOf(line) + room.take(MAX - 1))
    }

    fun remove(line: SavedLine): List<SavedLine> = removeAll(listOf(line))

    fun removeAll(lines: List<SavedLine>): List<SavedLine> = save(load().filterNot { kept -> lines.any(kept::isSame) })

    /** Keeps each of [lines] not kept yet, in their order, before the rest, as far as there's room. */
    fun addAll(lines: List<SavedLine>): List<SavedLine> {
        val saved = load()
        val new = lines.filter { line -> saved.none { it.isSame(line) } }.distinctBy { Triple(it.text, it.title, it.artist) }
        var kept = saved
        new.asReversed().forEach { line ->
            kept = if (kept.size < MAX) listOf(line) + kept else listOf(line) + kept.minus(kept.asReversed().maxBy { it.interval })
        }
        return save(kept)
    }

    /**
     * Puts timing, the app and the cover on [line], kept before without them, or [again] over its timing, for the next time it's practised.
     * A correction to [heardFor] only replaces a time still from that hearing when we write it.
     * A length it already has stays when the new timing has none, so a later look at the words does not forget the recording.
     */
    fun timed(line: SavedLine, again: Boolean = false, heardFor: String? = null, legacy: SavedLine? = null): List<SavedLine> = update(line) {
        val fromHere = heardFor != null && it.heardFor == heardFor
        val replace = again || fromHere || it == legacy
        if (!it.timed || replace) it.withTimingFrom(line) else it
    }

    /** Keeps each line kept as the first of [changes] as the second, practised as far as it had been. */
    fun replaceAll(changes: List<Pair<SavedLine, SavedLine>>): List<SavedLine> =
        save(load().map { kept -> changes.firstOrNull { it.first.isSame(kept) }.let { change -> if (change == null) kept else change.second } })

    /**
     * The lines kept as [change] makes them, worked out [on] another thread, as reading them again takes a while,
     * and kept on the caller's; worked out again from those kept then when lines are kept otherwise meanwhile, so
     * nothing kept meanwhile is lost. Null, and none kept, when [change] gives none.
     */
    suspend fun change(on: CoroutineDispatcher, change: suspend (List<SavedLine>) -> List<SavedLine>?): List<SavedLine>? {
        while (true) {
            val since = preferences.getString(KEY, null)
            val changed = withContext(on) { change(load(since)) } ?: return null
            if (preferences.getString(KEY, null) == since) return save(changed)
        }
    }

    /** Keeps [explanation] with the line [text] of [title] by [artist], when that line's kept. */
    fun explain(text: String, title: String, artist: String, explanation: String): List<SavedLine> =
        update(SavedLine(text, title = title, artist = artist)) { it.copy(explanation = explanation) }

    /** [line], as the kind of card it is, practised at [now], as [grade] says, and when it's due next, as in Anki. */
    fun practised(line: SavedLine, grade: Grade, now: Long): List<SavedLine> = update(line) { kept ->
        val card = answered(kept.forType(line.cardType), grade, now)
        if (line.cardType == READ_TYPE) kept.copy(interval = card.interval, ease = card.ease, step = card.step, due = card.due)
        else kept.copy(reviews = kept.reviews + (line.cardType to Review(card.interval, card.ease, card.step, card.due)))
    }

    /** Keeps the line kept as [line] as [change] makes it. */
    private fun update(line: SavedLine, change: (SavedLine) -> SavedLine): List<SavedLine> = save(load().map { if (it.isSame(line)) change(it) else it })

    private fun save(lines: List<SavedLine>): List<SavedLine> {
        val array = JSONArray()
        lines.forEach { line ->
            array.put(
                JSONObject().put("text", line.text).put("reading", line.reading).put("romanized", line.romanized)
                    .put("translation", line.translation).put("title", line.title).put("artist", line.artist)
                    .put("explanation", line.explanation).put("interval", line.interval).put("ease", line.ease).put("step", line.step).put("due", line.due)
                    .put("heardFor", line.heardFor).put("start", line.startMs).put("end", line.endMs).put("next", line.nextMs).put("length", line.lengthMs).put("lead", line.leadMs).put("app", line.app)
                    .put("artwork", line.artworkUrl).put("line", line.line).put("typed", line.typed)
                    .put("ruby", line.ruby?.let(::rubyJson))
                    .apply {
                        if (line.readByHand) put("byHand", true)
                        if (line.reviews.isNotEmpty()) put("reviews", reviewsJson(line.reviews))
                        line.readWith?.let { put(READ_WITH, it) }
                        line.repeat?.let { put("repeat", JSONArray(listOf(it.index, it.count, it.sheet, it.before, it.after))) }
                        if (line.videoLength) put("videoLength", true)
                    }
            )
        }
        preferences.edit { putString(KEY, array.toString()) }
        return lines
    }

    private fun JSONObject.text(name: String): String? = optString(name).takeIf { has(name) && it.isNotEmpty() }

    private fun JSONObject.repeat(): SavedRepeat? = optJSONArray("repeat")?.let {
        val count = it.optInt(1)
        val index = it.optInt(0, -1)
        fun text(at: Int) = if (it.isNull(at)) null else it.optString(at)
        SavedRepeat(index, count, text(2), text(3), text(4)).takeIf { count > 1 && index in 0 until count }
    }

    /**
     * The pieces of a line with their readings, as [text, reading or null] each, then what put the reading right
     * when something did; kept over kana among kanji, they're moved off them.
     */
    private fun JSONObject.ruby(): List<Ruby>? = optJSONArray("ruby")?.let { array ->
        (0 until array.length()).mapNotNull { index -> array.optJSONArray(index)?.let { Ruby(it.optString(0), it.optString(1).takeIf { _ -> !it.isNull(1) }, Reader.of(it.optString(2))) } }
    }?.takeIf { it.isNotEmpty() }?.let(Readings::rubied)

    /** The days it waits, or, saved before Anki's way, as long as its old box did. */
    private fun JSONObject.interval(): Int = if (has("interval")) optInt("interval") else optInt("box").let { if (it > 0) LEGACY_DAYS[minOf(it, LEGACY_DAYS.size) - 1] else 0 }

    private fun JSONObject.reviews(): Map<String, Review> {
        val json = optJSONObject("reviews") ?: return emptyMap()
        return json.keys().asSequence().mapNotNull { id ->
            json.optJSONObject(id)?.let { id to Review(it.optInt("interval"), it.optInt("ease", START_EASE), it.optInt("step"), it.optLong("due")) }
        }.toMap()
    }

    private fun rubyJson(parts: List<Ruby>) = JSONArray(
        parts.map { part -> JSONArray().put(part.text).put(part.reading ?: JSONObject.NULL).also { array -> part.by?.let { array.put(it.key) } } }
    )

    private fun reviewsJson(reviews: Map<String, Review>) = JSONObject().apply {
        reviews.forEach { (id, review) -> put(id, JSONObject().put("interval", review.interval).put("ease", review.ease).put("step", review.step).put("due", review.due)) }
    }

    private fun JSONObject.time(name: String): Long? = if (has(name)) optLong(name, -1).takeIf { it >= 0 } else null

    /** A recording's length in ms, when one was kept. 0 is not a song. */
    private fun JSONObject.span(name: String): Long? = time(name)?.takeIf { it > 0 }

    companion object {
        private const val KEY = "saved_lines"
        private const val READ_WITH = "readWith"

        /** How many lines are kept at most. */
        const val MAX = 500
        private const val MINUTE_MS = 60 * 1000L
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private val LEGACY_DAYS = listOf(1, 3, 7, 16, 35, 75, 150)

        /** [line] once answered as [grade] at [now], with when it's next due: Anki's steps of 1 and 10 minutes, then days. */
        fun answered(line: SavedLine, grade: Grade, now: Long): SavedLine {
            if (line.interval == 0 || line.step == 1) return answeredLearning(line, grade, now)
            val hard = maxOf(line.interval + 1, (line.interval * 1.2).roundToInt())
            val good = maxOf(hard + 1, (line.interval * line.ease / 100.0).roundToInt())
            val easy = maxOf(good + 1, (line.interval * line.ease * 1.3 / 100.0).roundToInt())
            return when (grade) {
                // A miss starts it over from a day, after ten minutes, and it's harder from then on.
                Grade.AGAIN -> line.copy(interval = 1, ease = maxOf(MIN_EASE, line.ease - 20), step = 1, due = now + 10 * MINUTE_MS)
                Grade.HARD -> line.copy(ease = maxOf(MIN_EASE, line.ease - 15)).returnsIn(hard, now)
                Grade.GOOD -> line.returnsIn(good, now)
                Grade.EASY -> line.copy(ease = line.ease + 15).returnsIn(easy, now)
            }
        }

        private fun answeredLearning(line: SavedLine, grade: Grade, now: Long): SavedLine {
            val first = line.interval == 0 && line.step == 0
            return when (grade) {
                Grade.AGAIN -> line.copy(step = if (line.interval == 0) 0 else 1, due = now + if (line.interval == 0) MINUTE_MS else 10 * MINUTE_MS)
                Grade.HARD -> line.copy(due = now + if (first) 11 * MINUTE_MS / 2 else 10 * MINUTE_MS)
                Grade.GOOD -> if (first) line.copy(step = 1, due = now + 10 * MINUTE_MS) else line.copy(interval = maxOf(line.interval, 1), step = 0, due = now + maxOf(line.interval, 1) * DAY_MS)
                Grade.EASY -> (if (line.interval == 0) 4 else line.interval + 1).let { line.copy(interval = it, step = 0, due = now + it * DAY_MS) }
            }
        }

        private fun SavedLine.returnsIn(days: Int, now: Long) = minOf(days, MAX_DAYS).let { copy(interval = it, due = now + it * DAY_MS) }

        /** How long [line] waits before it's practised again, answered as [grade]. */
        fun waitFor(line: SavedLine, grade: Grade): Long = answered(line, grade, 0).due
    }
}

/**
 * [kept] with each of [lines], the same lines read again, in [script], read as it says, but those that can't be; see
 * [SavedLine.rereadable], [SavedLine.marked] and [SavedLine.rereadAs].
 */
internal fun rereadAs(kept: List<SavedLine>, lines: List<SavedLine>, script: Script): List<SavedLine> = kept.map { line ->
    val again = lines.firstOrNull { it.isSame(line) }
    if (again == null || !line.rereadable) line else line.copy(ruby = line.marked(script)).rereadAs(again, script)
}

/**
 * [kept] with each line a song's words, in [script], [moved] to, as the second of each pair, carrying what was put right in
 * the line it was, the first; see [SavedLine.carrying]. Null when that changes none.
 */
internal fun carried(kept: List<SavedLine>, moved: List<Pair<SavedLine, SavedLine>>, script: Script): List<SavedLine>? =
    kept.map { line -> moved.firstOrNull { it.second.isSame(line) }?.first?.let { line.carrying(it, script) } ?: line }.takeIf { it != kept }

/**
 * [kept], the parts of line [was], laid over line [now], the same words changed: each part put right where its letters
 * moved, as the two lines are lined up letter by letter, and every other letter of [now] alone. One whose letters don't
 * all move together goes where its text is in [now], when it's there once and no part's laid over it; otherwise nowhere.
 * [now] alone when [kept] doesn't write [was].
 */
internal fun movedTo(kept: List<Ruby>, was: String, now: String): List<Ruby> {
    if (kept.joinToString("") { it.text } != was) return listOf(Ruby(now))
    val moves = lettersMoved(was, now)
    val laid = arrayOfNulls<Ruby>(now.length)
    val taken = BooleanArray(now.length)
    fun lay(part: Ruby, at: Int) {
        laid[at] = part
        for (letter in part.text.indices) taken[at + letter] = true
    }
    val apart = mutableListOf<Ruby>()
    for ((at, part) in kept.readingsToMove()) {
        val to = moves[at]
        // Its first letter is where it moved to; the rest have to follow it.
        if (to >= 0 && (1 until part.text.length).all { moves[at + it] == to + it }) lay(part, to) else apart += part
    }
    for (part in apart) {
        val at = now.indexOf(part.text)
        if (at >= 0 && at == now.lastIndexOf(part.text) && part.text.indices.none { taken[at + it] }) lay(part, at)
    }
    return buildList {
        var at = 0
        while (at < now.length) {
            val part = laid[at] ?: Ruby(now[at].toString())
            add(part)
            // Each part laid has a letter. A step at the least, so no part could ever hold the line where it is.
            at += maxOf(part.text.length, 1)
        }
    }
}

/** A saved reading with no letters has nowhere to go, and would take a letter's place in the new line. */
private fun List<Ruby>.readingsToMove() = placed().filter { (_, part) ->
    part.text.isNotEmpty() && part.by != null && part.reading != null
}

/**
 * Where each letter of [was] is in [now], lined up as the most letters in the same order: -1 for one that's not there.
 * Of lineups as long, the one that takes each letter as early as it can.
 */
private fun lettersMoved(was: String, now: String): IntArray {
    // How many letters line up from each place in both on.
    val longest = Array(was.length + 1) { IntArray(now.length + 1) }
    for (i in was.indices.reversed()) for (j in now.indices.reversed()) {
        longest[i][j] = if (was[i] == now[j]) longest[i + 1][j + 1] + 1 else maxOf(longest[i + 1][j], longest[i][j + 1])
    }
    val moves = IntArray(was.length) { -1 }
    var i = 0
    var j = 0
    while (i < was.length && j < now.length) {
        when {
            was[i] == now[j] && longest[i][j] == longest[i + 1][j + 1] + 1 -> moves[i++] = j++
            longest[i + 1][j] >= longest[i][j + 1] -> i++
            else -> j++
        }
    }
    return moves
}

/** The songs of [lines], by name and artist, with kana in a line of theirs: they're in Japanese. */
private fun songsWithKana(lines: List<SavedLine>): Set<Pair<String, String>> =
    lines.filter { line -> line.text.any(Readings::isJapanese) }.map { it.title to it.artist }.toSet()

/**
 * These parts of [line] in its own letters. Before version 40 a katakana word right after a kanji was kept in hiragana,
 * 空うめぇ for 空ウメェ. Parts that say something else stay as they are.
 */
private fun List<Ruby>.inLettersOf(line: String): List<Ruby> {
    val written = joinToString("") { it.text }
    if (written.length != line.length || Readings.hiragana(written) != Readings.hiragana(line)) return this
    return placed().map { (at, part) -> part.copy(text = line.substring(at, at + part.text.length)) }
}

/** Each part where it starts in the line, with it. */
private fun List<Ruby>.placed(): List<Pair<Int, Ruby>> = zip(runningFold(0) { at, part -> at + part.text.length }) { part, at -> at to part }

/**
 * [now], parts of a line, with the parts of [kept], the same line in parts, that [carried] says laid over where they are
 * in it, with as much around them as it takes to reach where both split the line, so the parts on each side still
 * write it. Each stays only where [now] has nothing put right of its own there, but [over] it. Null when the two
 * don't write the same line.
 */
internal fun keptOver(kept: List<Ruby>, now: List<Ruby>, over: Boolean, carried: (Int) -> Boolean): List<Ruby>? {
    if (kept.joinToString("") { it.text } != now.joinToString("") { it.text }) return null
    val keptAt = kept.runningFold(0) { at, part -> at + part.text.length }
    val nowAt = now.runningFold(0) { at, part -> at + part.text.length }
    val cuts = keptAt.intersect(nowAt.toSet()).sorted()
    // Each stretch from where it starts to where it ends; ones that overlap are one.
    val stretches = mutableListOf<Pair<Int, Int>>()
    for (index in kept.indices.filter(carried)) {
        val from = cuts.last { it <= keptAt[index] }
        val to = cuts.first { it >= keptAt[index + 1] }
        val last = stretches.lastOrNull()
        if (last != null && from < last.second) stretches[stretches.lastIndex] = last.first to maxOf(last.second, to) else stretches += from to to
    }
    val stretchOf = { from: Int, to: Int -> stretches.firstOrNull { from >= it.first && to <= it.second } }
    val taken = stretches.filter { stretch ->
        over || now.indices.none { stretchOf(nowAt[it], nowAt[it + 1]) == stretch && now[it].by != null && now[it].by != Reader.HEARD }
    }
    val ours = now.indices.filter { stretchOf(nowAt[it], nowAt[it + 1]) !in taken }.map { nowAt[it] to now[it] }
    val theirs = kept.indices.filter { stretchOf(keptAt[it], keptAt[it + 1]) in taken }.map { keptAt[it] to kept[it] }
    return (ours + theirs).sortedBy { it.first }.map { it.second }
}

/**
 * [now], lines read, with what [from] put right in [kept], the same lines as read before, laid over them where [now] has
 * nothing put right there; see [keptOver]. So readings read again show what was put right in them until what put it
 * right answers again. A line that isn't the same as it was is as [now] reads it.
 */
internal fun keeping(kept: List<LineReading>, now: List<LineReading>, from: Set<Reader>): List<LineReading> = now.mapIndexed { index, line ->
    val parts = kept.getOrNull(index)?.parts ?: return@mapIndexed line
    keptOver(parts, line.parts, over = false) { parts[it].reading != null && parts[it].by in from }?.takeIf { it != line.parts }?.let(Readings::readAs) ?: line
}

/**
 * [kept], the lines kept, with those read by an older dictionary read as this version's reads them, whether or not their
 * song is opened again, see [SavedLine.rereadAs]. A line counts as Japanese from what it stores itself:
 * kana in it, or in a reading kept for it. Not from kana in another line of the song. One taken for Japanese for a mark
 * alone is read in its own script, unless its song has kana. Each line is read alone, as a song's are. Null when none is.
 */
internal fun readAgain(kept: List<SavedLine>): List<SavedLine>? {
    val japanese = songsWithKana(kept)
    val mistaken = { line: SavedLine -> line.title to line.artist !in japanese && line.readForItsMarks() }
    val older = { line: SavedLine -> line.readByOlder && line.rereadable && (line.wasReadAsJapanese() || mistaken(line)) }
    if (kept.none(older)) return null
    return kept.map { line ->
        when {
            !older(line) -> line
            mistaken(line) -> line.readBy(Readings.scriptOf(listOf(line.text))?.let { Readings.of(listOf(line.text), it).single() })
            else -> line.copy(ruby = line.marked(Script.JAPANESE)).rereadAs(line.readBy(Readings.of(listOf(line.text), Script.JAPANESE).first()), Script.JAPANESE)
        }
    }
}

/**
 * Whether only a mark made it Japanese, as the ・ of 我爱你・我想你 did before version 40. It has no kana, and was left with
 * a character or a Korean letter unread, as the Japanese dictionary leaves most lines in another language. What a site,
 * ChatGPT or the user put right in it says it is Japanese.
 */
private fun SavedLine.readForItsMarks(): Boolean {
    val parts = ruby ?: listOf(Ruby(text))
    return text.any(Readings::isKana) && text.none(Readings::isJapanese) && !readByHand && parts.none { it.by != null } &&
        parts.any { part -> part.reading == null && part.text.any { Readings.isHan(it) || Readings.isHangul(it) } }
}

/** Legacy full lines only. An old hand edit can't reliably be told apart from the old dictionary's reading (Issue #963). */
internal val SavedLine.needsCachedReading: Boolean
    get() = readWith == null && line == null && !readByHand && wasReadAsJapanese()

/**
 * Whether this line was read as Japanese. Kana in the line, or in a reading kept for it, says so.
 * [readWith] alone does not: a line of any script keeps that, and a Chinese reading is not kana.
 */
private fun SavedLine.wasReadAsJapanese(): Boolean {
    if (text.any(Readings::isJapanese)) return true
    return readingsKept().any { it.any(Readings::isJapanese) }
}

/** The line and the readings kept on it, so kana there says it was read as Japanese. */
private fun SavedLine.readingsKept(): List<String> = buildList {
    reading?.let { add(it) }
    ruby?.forEach { part ->
        add(part.text)
        part.reading?.let { add(it) }
    }
}

/**
 * Where a line kept from a song's words, [kept], is in its words now, [lines], once they've changed,
 * e.g. found again on another site, or written in Japanese from romaji: the same words but for their
 * spacing, punctuation, case or kanji; else, when kept sung at [keptAtMs] and the words are timed,
 * [timesMs], the one line sung then; else words much the same, clearly more than any other line's.
 * -1 when none is clearly it.
 */
internal fun lineNow(kept: String, keptAtMs: Long?, lines: List<String>, timesMs: List<Long>?): Int {
    val words = plainWords(kept).ifEmpty { return -1 }
    val plain = lines.map(::plainWords)
    plain.indexOf(words).takeIf { it >= 0 }?.let { return it }
    if (keptAtMs != null && timesMs != null) {
        timesMs.indices.filter { plain[it].isNotEmpty() && abs(timesMs[it] - keptAtMs) <= SAME_MOMENT_MS }.singleOrNull()?.let { return it }
    }
    val likeness = plain.map { likeness(words, it) }
    val best = likeness.indices.maxByOrNull { likeness[it] } ?: return -1
    return best.takeIf { likeness[it] >= MUCH_THE_SAME && likeness.count { like -> like == likeness[it] } == 1 } ?: -1
}

/** A line's words alone, as Japan writes them, in lower case, without spaces or punctuation. */
private fun plainWords(line: String) = Readings.inJapansKanji(line).lowercase().filter(Char::isLetterOrDigit)

/** How alike [one] and [other] are, from 0 to 1, by the pairs of letters they share. */
private fun likeness(one: String, other: String): Double {
    if (one.length < 2 || other.length < 2) return 0.0
    val left = other.windowed(2).groupingBy { it }.eachCount().toMutableMap()
    var shared = 0
    one.windowed(2).forEach { pair ->
        val count = left[pair] ?: 0
        if (count > 0) {
            shared++
            left[pair] = count - 1
        }
    }
    return 2.0 * shared / (one.length - 1 + other.length - 1)
}

/** How close in time a line sung is to the one kept, to be the same line written otherwise. */
private const val SAME_MOMENT_MS = 500L

/** How alike a line's words are to a kept line's to be that line, changed a little. */
private const val MUCH_THE_SAME = 0.7

/** Where a line's ease starts, and the least it falls to, in percent, as in Anki. */
private const val START_EASE = 250
private const val MIN_EASE = 130

/** How a line's card of one kind is going: the days it waits, its ease, its step, and when it's due; as for a new card, by default. */
internal data class Review(val interval: Int = 0, val ease: Int = START_EASE, val step: Int = 0, val due: Long = 0)

/** The longest a line waits, as in Anki: a hundred years. */
private const val MAX_DAYS = 36_500

/** How a card was answered, once turned, as Anki has it: missed, known with trouble, known, or known without a thought. */
internal enum class Grade { AGAIN, HARD, GOOD, EASY }

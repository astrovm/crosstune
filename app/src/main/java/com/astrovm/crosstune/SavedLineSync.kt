package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Keeps saved lines toggled, timed, read, translated, and migrated when a song's lyrics or timing change.
 */
internal class SavedLineSync(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val store: SavedLinesStore,
    private val systemDispatcher: CoroutineDispatcher,
    private val appFollowing: () -> Following?,
    private val appLeadMs: () -> Long?,
    private val timedHearing: () -> String?,
    private val wordsLength: () -> Long?,
    private val onTimingChanged: () -> Unit,
    private val onPractiseSong: () -> Unit
) {
    private var uiState by screen

    /** Keep a translation behind a pending move, so it finds the line under its new words. */
    private val updates = Mutex()

    /** Keeps line [index] of the words shown, with what helps read it, or lets it go when it's kept. */
    fun toggle(index: Int) {
        val line = savedLineAt(index) ?: return
        uiState = uiState.copy(savedLines = store.toggle(line))
    }

    /** A card kept before repeats were recorded. The chosen line must still be on this song's sheet. */
    fun useLineTime(saved: SavedLine, index: Int, cue: LyricLine) {
        if (uiState.savedLine(cue.text) != saved || !cue.heard) return
        if (uiState.lyricLines.getOrNull(index) != cue) return
        uiState = uiState.copy(savedLines = store.timed(timedAt(saved, index)))
    }

    /**
     * The lines of a song chosen to learn: lines [add] of the words shown kept, each with what helps
     * read it, and [remove] let go; then, when asked to [practise], the song's practised on its own.
     */
    fun choose(add: List<Int>, remove: List<SavedLine>, practise: Boolean) {
        val lines = add.sorted().mapNotNull(::savedLineAt)
        if (lines.isNotEmpty()) uiState = uiState.copy(savedLines = store.addAll(lines))
        if (remove.isNotEmpty()) uiState = uiState.copy(savedLines = store.removeAll(remove))
        if (practise) onPractiseSong()
    }

    /** Keeps [lines] let go again, as they were, practised as far as they had been. */
    fun keepAgain(lines: List<SavedLine>) {
        uiState = uiState.copy(savedLines = store.addAll(lines))
    }

    /**
     * Line [index] of the words shown, as it's kept: with what helps read it, where it's sung,
     * where the next line starts, and the app playing it, to play it again.
     */
    private fun savedLineAt(index: Int): SavedLine? {
        val song = uiState.lyricsFor ?: return null
        val text = uiState.wordLines.getOrNull(index) ?: return null
        val learning = uiState.learning
        return timedAt(
            SavedLine(
                text,
                translation = learning.translations.getOrNull(index),
                title = song.title,
                artist = song.artist,
                explanation = learning.explanation?.takeIf { it.index == index && it.done }?.text
            ).readBy(learning.lines.getOrNull(index)),
            index
        )
    }

    /** [saved], timed as line [index] of the timed words shown, when they are, with the app playing them. */
    fun timedAt(saved: SavedLine, index: Int): SavedLine {
        val lines = uiState.lyricLines
        val kept = saved.atOccurrence(uiState.wordLines, index)
        val line = lines.getOrNull(index)?.takeIf { it.heard } ?: return kept.copy(artworkUrl = uiState.lyricsFor?.artworkUrl)
        // A correction can put the opening before zero. Save only the part the player can reach.
        val from = line.timeMs.coerceAtLeast(0L)
        val next = nextStart(lines, index)
        // Timed again, it stays with the app it was kept from, when none follows the words now.
        val app = appFollowing()
        val (lengthMs, videoLength) = recordingLength(app)
        return kept.copy(
            startMs = from, endMs = endOf(line, next).coerceAtLeast(from + 1),
            nextMs = next?.takeIf { it > from }, lengthMs = lengthMs, videoLength = videoLength,
            heardFor = timedHearing().takeIf { uiState.lyricsTimedByEar },
            leadMs = appLeadMs()?.takeIf { app?.video == true } ?: saved.leadMs.takeIf { app == null } ?: 0L,
            app = app?.appPackage ?: saved.app, artworkUrl = uiState.lyricsFor?.artworkUrl ?: saved.artworkUrl
        )
    }

    /**
     * How long the recording these words were timed on lasts, and whether that came only from a playing video.
     * The words say, when they do. Otherwise the app that was playing them, when it says a real length. 0 is not one.
     */
    private fun recordingLength(app: Following?): Pair<Long?, Boolean> {
        wordsLength()?.let { return it to false }
        val duration = app?.recordingDuration(uiState.lyricsFor)?.takeIf { it > 0 } ?: return null to false
        return duration to app.video
    }

    /**
     * Lines of [song] kept are read as its lines are now, put right, but for what the user put right in
     * them, and those that can't tell that apart; only those with no reading yet when [unread].
     */
    suspend fun reread(song: MusicMetadata, unread: Boolean = false) {
        val lines = uiState.wordLines
        val timed = uiState.lyricLines
        val learning = uiState.learning
        val script = learning.script ?: return
        fun qualifies(saved: SavedLine) = saved.isOf(song) && saved.line == null && saved.rereadable && (!unread || saved.ruby == null)
        if (uiState.savedLines.none(::qualifies)) return
        store.change(systemDispatcher) { kept ->
            val again = kept.filter(::qualifies).mapNotNull { saved ->
                saved.occurrenceIn(lines, timed)?.let { saved.readBy(learning.lines.getOrNull(it)) }
            }
            again.takeIf { it.isNotEmpty() }?.let { rereadAs(kept, it, script) }
        }?.let { uiState = uiState.copy(savedLines = it) }
    }

    private fun SavedLine.atOccurrence(lines: List<String>, index: Int): SavedLine {
        val words = line ?: text
        val matches = lines.indices.filter { lines[it] == words }
        val place = matches.indexOf(index)
        if (place < 0 || matches.size == 1) return this
        return copy(repeat = SavedRepeat.of(lines, index, place, matches.size))
    }

    private fun SavedLine.needsOccurrence(texts: List<String>): Boolean {
        val words = line ?: text
        return repeat == null && heardFor == null && texts.indexOf(words) != texts.lastIndexOf(words)
    }

    /** Older cards only have a time. Don't choose between repeats until they can all be compared. */
    private fun SavedLine.occurrenceIn(lines: List<String>, timed: List<LyricLine>): Int? {
        val words = line ?: text
        val matches = lines.indices.filter { lines[it] == words }
        repeat?.let { return it.find(lines, matches, timed, startMs) }
        matches.singleOrNull()?.let { return it }
        val start = startMs ?: return null
        val starts = matches.map { index ->
            timed.getOrNull(index)?.takeIf { it.heard && it.text == words }?.timeMs ?: return null
        }
        return starts.indices.minByOrNull { abs(starts[it] - start) }?.let(matches::get)
    }

    /**
     * Lines of [song] kept from its words as they were, before they changed, e.g. found again on another
     * site, are kept as the lines they are now, practised as far as they had been: read and translated as
     * these are, and where these are sung, with what was put right in them. One kept already as it is now is left as it was,
     * but for one read as Japanese when these words aren't, see [takenForJapanese].
     */
    fun follow(song: MusicMetadata) {
        val lines = uiState.wordLines
        readInOwnScript(song, lines, uiState.learning.script)
        val times = uiState.lyricLines.takeIf { it.isNotEmpty() }?.map { it.timeMs }
        val kept = uiState.savedLines.filter { it.isOf(song) }
        val taken = kept.mapTo(mutableSetOf()) { it.text }
        val changes = kept.mapNotNull { saved ->
            val was = saved.line ?: saved.text
            if (was in lines) return@mapNotNull null
            val index = lineNow(was, saved.startMs, lines, times).takeIf { it >= 0 } ?: return@mapNotNull null
            val now = lines[index]
            // A word kept stays with its line, while it's still sung in it.
            if (saved.line != null) return@mapNotNull (saved to saved.copy(line = now).atOccurrence(lines, index)).takeIf { saved.text in now }
            if (!taken.add(now)) return@mapNotNull null
            val read = savedLineAt(index) ?: return@mapNotNull null
            val moved = saved.copy(text = now, reading = read.reading, romanized = read.romanized, ruby = read.ruby, readByHand = false, typed = read.typed, readWith = read.readWith, translation = read.translation ?: saved.translation, repeat = read.repeat)
            saved to if (times != null) timedAt(moved, index) else moved
        }
        if (changes.isEmpty()) return
        // Move the words and their corrections together. Reading them may need the dictionary, away from the screen.
        val script = uiState.learning.script
        scope.launch {
            updates.withLock {
                store.change(systemDispatcher) { current ->
                    followedSavedLines(current, changes, song, script)
                }?.let { uiState = uiState.copy(savedLines = it) }
            }
        }
    }

    /** Lines of [song] kept as Japanese before its words were known not to be are read in [script], theirs; with none, they have no reading. */
    private fun readInOwnScript(song: MusicMetadata, lines: List<String>, script: Script?) {
        val mistaken = { saved: SavedLine -> saved.takenForJapanese(song, lines) }
        if (script == Script.JAPANESE || uiState.savedLines.none(mistaken)) return
        scope.launch {
            updates.withLock {
                store.change(systemDispatcher) { kept ->
                    // Null once none is kept so any more, as when it was let go meanwhile.
                    kept.takeIf { it.any(mistaken) }?.map { saved ->
                        if (mistaken(saved)) saved.readBy(script?.let { Readings.of(listOf(saved.text), it).single() }) else saved
                    }
                }?.let { uiState = uiState.copy(savedLines = it) }
            }
        }
    }

    private fun followedSavedLines(current: List<SavedLine>, changes: List<Pair<SavedLine, SavedLine>>, song: MusicMetadata, script: Script?): List<SavedLine> {
        // Another save can finish while the readings are worked out. Keep its destination and edits.
        val occupied = current.filter { it.isOf(song) }.mapTo(mutableSetOf()) { it.text }
        return current.map { saved ->
            val change = changes.firstOrNull { it.first.isSame(saved) }
            if (change == null) saved else {
                val (was, moved) = change
                if (saved.line != null) {
                    if (saved.line == was.line) saved.copy(line = moved.line, repeat = moved.repeat) else saved
                } else if (!occupied.add(moved.text)) saved
                else movedSavedLine(saved, was, moved, script)
            }
        }
    }

    private fun movedSavedLine(saved: SavedLine, was: SavedLine, moved: SavedLine, script: Script?): SavedLine {
        // Bounds are one edit: mixing an old end with a newer start can reverse the window.
        val timing = if (saved.startMs == was.startMs && saved.endMs == was.endMs && saved.nextMs == was.nextMs) moved else saved
        val length = if (saved.lengthMs == was.lengthMs) moved else saved
        val replacement = saved.copy(
            text = moved.text, reading = moved.reading, romanized = moved.romanized, ruby = moved.ruby,
            readByHand = false, typed = moved.typed, readWith = moved.readWith, repeat = moved.repeat,
            translation = if (saved.translation == was.translation) moved.translation else saved.translation,
            startMs = timing.startMs, endMs = timing.endMs, nextMs = timing.nextMs, heardFor = timing.heardFor,
            lengthMs = length.lengthMs, videoLength = length.videoLength,
            leadMs = if (saved.leadMs == was.leadMs) moved.leadMs else saved.leadMs,
            app = if (saved.app == was.app) moved.app else saved.app,
            artworkUrl = if (saved.artworkUrl == was.artworkUrl) moved.artworkUrl else saved.artworkUrl
        )
        return if (script == null) replacement else replacement.carrying(saved, script)
    }

    /** Lines of [song] kept are translated as its lines are now, e.g. into another language. */
    fun retranslate(song: MusicMetadata) {
        val lines = uiState.wordLines
        val timed = uiState.lyricLines
        val translations = uiState.learning.translations
        // Keep this result even if the user closes the words while a move finishes.
        scope.launch {
            updates.withLock {
                val changes = store.load().filter { it.isOf(song) && it.line == null }.mapNotNull { saved ->
                    val now = saved.occurrenceIn(lines, timed)?.let(translations::getOrNull)?.takeIf { it != saved.translation } ?: return@mapNotNull null
                    saved to saved.copy(translation = now)
                }
                if (changes.isNotEmpty()) uiState = uiState.copy(savedLines = store.replaceAll(changes))
            }
        }
    }

    /**
     * Lines of [song] kept from the video [app] plays, before its intro was known, start where the song
     * does in it now that it is, so practice plays them, not the intro.
     */
    fun videoLead(song: MusicMetadata, app: String?, lead: Long) {
        val off = uiState.savedLines.filter { it.isOf(song) && it.timed && it.app == app && it.leadMs != lead }
        if (off.isNotEmpty()) uiState = uiState.copy(savedLines = store.replaceAll(off.map { it to it.copy(leadMs = lead) }))
    }

    /**
     * Lines of [song] kept before they could be timed are timed now, by the timed words found for it;
     * [again], all its lines are, as when the words were put in time by hand.
     */
    fun time(song: MusicMetadata, again: Boolean = false, before: List<LyricLine> = uiState.lyricLines, heardFor: String? = null) {
        val lines = uiState.lyricLines
        val texts = uiState.wordLines
        uiState.savedLines.filter { it.isOf(song) }.forEach { saved ->
            // Only withdraw a time supplied by this recording's singing, even if another time happened to agree.
            val fromHere = heardFor != null && saved.heardFor == heardFor
            // A legacy card has a time but no occurrence. Upgrade it only once we can compare every repeat.
            val legacy = saved.takeIf { heardFor != null && it.needsOccurrence(texts) }
            val replace = again || fromHere || legacy != null
            if (saved.timed && !replace) return@forEach
            val index = saved.occurrenceIn(texts, before) ?: saved.occurrenceIn(texts, lines) ?: return@forEach
            val now = when {
                lines.getOrNull(index)?.heard == true -> timedAt(saved, index)
                fromHere -> saved.copy(startMs = null, endMs = null, nextMs = null, heardFor = null)
                else -> return@forEach
            }
            uiState = uiState.copy(savedLines = store.timed(now, again, heardFor, legacy))
        }
        onTimingChanged()
    }

    companion object {
        /**
         * Where [line] ends: where the words say, when they're timed that closely, or
         * else where the next line starts; the last line, with no next one, is given a few seconds.
         */
        internal fun endOf(line: LyricLine, next: Long?) = line.endMs ?: next ?: (line.timeMs + MainViewModel.LAST_LINE_MS)

        /** Where the line after [index] starts, when one starts later than this one. */
        internal fun nextStart(lines: List<LyricLine>, index: Int): Long? {
            val line = lines[index]
            for (at in index + 1 until lines.size) {
                val next = lines[at]
                if (next.heard && next.timeMs > line.timeMs) return next.timeMs
            }
            return null
        }
    }
}

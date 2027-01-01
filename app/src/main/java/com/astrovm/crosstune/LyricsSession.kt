package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages the open lyrics sheet: fetching, look-ahead, caching, retiming, script restoration, line repeat, and song transitions. */
internal class LyricsSession(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val matcher: ExactMatcher,
    private val lyricsFinder: LyricsFinder?,
    private val playback: PlaybackSource?,
    private val interception: LinkInterception,
    private val systemDispatcher: CoroutineDispatcher,
    private val now: () -> Long,
    private val tutor: ChatGptTutor?,
    private val keptOnDisk: LookupCache?,
    private val lookAhead: Boolean,
    private val historyStore: HistoryStore,
    private val syncStore: LyricsSyncStore,
    private val savedLineSync: SavedLineSync,
    private val lyricsLearning: LyricsLearning,
    private val tutoring: Tutoring,
    private val reporting: Reporting,
    private val playingNow: PlayingNow,
    private val chordsController: ChordsController,
    private val unsungVoice: UnsungVoice,
    private val singingSync: SingingSync,
    private val lyricsTiming: LyricsTiming,
    private val usesChatGpt: () -> Boolean,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    private val namesByTitleAlone: (Unnamed, MusicMetadata) -> Boolean,
    private val openPlayer: (MusicMetadata, String?, String?, Boolean, Unnamed?, Int?, Long?, PlayerSession.BeforeAd?) -> Unit,
    private val wordsBackInSight: () -> Unit,
    private val showPeekAfterLyrics: (MusicMetadata, List<LyricLine>, String, Boolean) -> Unit
) {
    private var uiState by screen

    /** The timed words as found, before the lines put in time by hand, [LyricsTiming.syncPoints], move them. */
    var foundLines: List<LyricLine> = emptyList()
        private set
    var found: LyricsFinder.Lyrics.Found? = null
        private set

    /** Whether [foundLines] are timed as the words' place has them, so timing set by hand holds for other spellings at those times. */
    val ownTimes get() = found?.timesItsOwn == true

    /** How long the recording the words are timed for is, when they're timed and say. */
    val wordsMs get() = wordsLength()?.takeIf { foundLines.isNotEmpty() }

    fun wordsLength(): Long? = found?.lengthMs

    /** The words found in Latin letters, written in Japanese or Korean by ChatGPT, line by line, once they are. */
    private var restored: List<String>? = null

    /** The words of the songs shown lately, by recording, the last one shown last. */
    private val kept = RecentMap<String, KeptWords>(MainViewModel.KEPT_SONGS)

    /** The words of songs shown, by recording, while they're being looked up ahead. */
    private val lookingAhead = HashMap<String, Deferred<LyricsFinder.FirstLook>>()

    private var lyricsJob: Job? = null

    val findingWords get() = lyricsJob?.isActive == true

    private var lyricsFromFallback = false
    private var lyricsCanPreview: Boolean? = null

    private var restoreJob: Job? = null
    private var repeatJob: Job? = null
    private var nextJob: Job? = null

    /** Whether the open lyrics follow the songs Radio Garden puts in its queue. */
    var followingRadioLyrics by mutableStateOf(false)
        private set

    /** Set once the song shown was playing while its words were open, so the next song an app plays takes over. */
    var shownPlayed = false
        private set

    /** Set while Crosstune is out of sight with no words floating, when the words don't go on to the next song. */
    var nextPaused = false
        private set

    /** Set while the words float over other apps, where they're all there is of Crosstune to see. */
    private var wordsFloat = false

    fun loadKeptFromDisk() {
        // Read as the app starts, before anyone can open them, so they show at once as they were left.
        keptOnDisk?.let { disk ->
            scope.launch {
                val read = withContext(systemDispatcher) { disk.entries().mapNotNull { (key, json) -> KeptWords.from(json)?.let { key to it } } }
                // Any shown since are newer.
                read.forEach { (key, words) -> if (key !in kept) kept[key] = words }
            }
        }
    }

    /** [lines] as they show: in the song's script when found in Latin letters and written so, timed as found. */
    fun shown(lines: List<LyricLine>): List<LyricLine> =
        // Written otherwise, the line's words are no longer the ones timed.
        restored?.let { written -> lines.mapIndexed { index, line -> written.getOrNull(index)?.let { line.copy(text = it, words = emptyList()) } ?: line } } ?: lines

    /** Whether [song]'s words are the ones shown. */
    fun shown(song: MusicMetadata) = uiState.lyricsFor?.let { sameSong(it, song) } == true

    fun wordLines(): List<String> = uiState.wordLines

    /** [requested] as its words are looked up: as the app playing it has it, when one does. */
    fun asPlayed(requested: MusicMetadata): MusicMetadata {
        val current = playback?.recording(requested)?.takeIf { sameSong(it, requested) && it.recordingId != null } ?: return requested
        val sourceUrl = requested.url ?: uiState.link?.url?.takeIf { uiState.result?.copy(artworkUrl = requested.artworkUrl) == requested }
        return RecordingKey.asPlayed(requested, current, sourceUrl)
    }

    /**
     * Looks up the words of the song shown as it shows, so they're there, or on their way, when
     * opened; once found they're kept by the finder, so only one still on its way is held here.
     */
    fun lookAhead() {
        // A link going straight to the user's app shows nothing here to open the words of.
        val finder = lyricsFinder?.takeIf { lookAhead && !uiState.handingOff } ?: return
        val song = uiState.result?.takeIf { it.type == ItemType.TRACK }?.let(::asPlayed) ?: return
        val key = RecordingKey.ofWords(song)
        if (key in lookingAhead || key in kept) return
        lookUpAhead(finder, key, song)
    }

    /**
     * Looks up [song]'s words, held under [key] till they're found. Held before the lookup runs: answered at once from
     * what's kept, it'd be dropped before it was held, then held for good, and the song never looked up ahead again.
     */
    fun lookUpAhead(finder: LyricsFinder, key: String, song: MusicMetadata): Deferred<LyricsFinder.FirstLook> =
        scope.asyncKept({ look -> lookingAhead[key] = look; look.invokeOnCompletion { lookingAhead.remove(key) } }) { finder.firstLook(song) }

    fun keptForPeek(key: String, asked: MusicMetadata): KeptWords? =
        kept[key]?.takeIf { it.madeWith == madeWith(asked) }

    fun lookingAheadOrStart(finder: LyricsFinder, key: String, asked: MusicMetadata): Deferred<LyricsFinder.FirstLook> =
        lookingAhead[key] ?: lookUpAhead(finder, key, asked)

    /**
     * The sheet kept with [song]'s words, when they were kept with these very [lines] but worked out otherwise, as
     * translated into another language since, even before the app was closed: it shows with the words, on the same
     * frame, as it would if they'd been kept as they are.
     */
    fun keptSheet(song: MusicMetadata, lines: List<String>): ChordSheet? {
        val words = kept[RecordingKey.ofWords(song)] ?: return null
        return words.chords.sheet.takeIf { words.wordLines == lines }
    }

    /**
     * Fetches the shown song's words and shows them. A song with no words of its own says so
     * rather than showing nothing, so it isn't read as a lookup that hasn't answered. Timed words
     * follow the song while something says where it is.
     */
    fun showLyrics() {
        // Retry asks again for the words shown, which after listening along may be another song than the result's.
        showLyricsFor(uiState.lyricsFor ?: uiState.result ?: return, playing = followingRadioLyrics)
    }

    /** A radio queue has a song name but no song clock. Listen to the phone to find the position. */
    fun showQueueLyrics(song: MusicMetadata) {
        val firstSong = !followingRadioLyrics
        followingRadioLyrics = true
        playingNow.alongByPhone = true
        showLyricsFor(song, playing = true)
        if (firstSong) lyricsTiming.listenAlong()
    }

    fun showLyricsFor(requested: MusicMetadata, playing: Boolean = false) {
        val song = asPlayed(requested)
        // Only a song has words, and one whose artist is unknown can't be looked up safely.
        val finder = lyricsFinder ?: return
        if (song.type != ItemType.TRACK || song.artist.isBlank()) return
        // Already showing these words, or on the way, so a second tap doesn't fetch them again. A lookup
        // that failed is worth asking again, so Retry is the one case that does fetch.
        if (uiState.lyricsFor == song && (uiState.lyrics.isNotEmpty() || uiState.isLoadingLyrics)) return
        // A song just heard, or playing as it's shown, is followed on to the next one; one picked to read stays.
        shownPlayed = playing || lyricsTiming.isHeard(song)
        val sendAfterLeaving = leaveWords()
        keepShown()
        resetLyricsSession()
        if (showKept(song)) {
            lyricsTiming.follow(song)
        } else {
            loadFreshLyrics(finder, song)
        }
        reporting.offerOwed(song)
        watchNext(song)
        if (sendAfterLeaving) reporting.sendOwed()
        // A song Crosstune just heard is still playing nearby, so it keeps listening, to stay in time with it.
        if (lyricsTiming.isHeard(song)) lyricsTiming.listenAlong()
    }

    private fun resetLyricsSession() {
        lyricsJob?.cancel()
        stopLearning()
        lyricsTiming.resetSession()
        foundLines = emptyList()
        found = null
        lyricsFromFallback = false
        lyricsCanPreview = null
        singingSync.resetSession()
        unsungVoice.reset()
        restored = null
    }

    private fun loadFreshLyrics(finder: LyricsFinder, song: MusicMetadata) {
        scope.launchKept({ lyricsJob = it }) {
            var first: LyricsFinder.FirstLook? = null
            // No words found, and whether it's taken for an instrumental: worked out once that shows, as it may wait on the app.
            var noWords: Boolean? = null
            uiState = uiState.copy(
                lyricsFor = song, lyricsPlaybackCover = null, lyrics = "", lyricLines = emptyList(), lyricsSynced = false, lyricsTimedByEar = false, lyricsOffTake = false, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = true, learning = uiState.learning.fresh(), chords = uiState.chords.fresh(),
                canFollowApps = playback?.hasAccess() == true
            )
            try {
                // A lookup that failed says so, rather than claiming the song has no words. The words
                // show as soon as they're found, and their timing may get better after.
                val look = lookingAhead.remove(RecordingKey.ofWords(song))?.await() ?: finder.firstLook(song)
                first = look
                noWords = applyFirstLook(song, look)
            } finally {
                if (isActive) uiState = uiState.copy(isLoadingLyrics = false)
            }
            noWords?.let { unsungVoice.noWordsFound(song, likelyInstrumental = it) }
            lyricsTiming.follow(song)
            first.takeIf { !it.final }?.let { retime(song, it.lyrics) }
            reporting.reportUntimed()
        }
    }

    private suspend fun applyFirstLook(song: MusicMetadata, look: LyricsFinder.FirstLook): Boolean? {
        lyricsFromFallback = look.fallback
        return when (val answer = look.lyrics) {
            is LyricsFinder.Lyrics.Found -> {
                if (!look.fallback) lyricsFinder?.let { syncStore.recoverHandTiming(song, answer, it) }
                if (answer.markedInstrumental) unsungVoice.held(song, answer, look.final) else showWords(song, answer)
                null
            }
            // No words were shown while looking, so there's none to clear.
            LyricsFinder.Lyrics.None -> false
            // Having no words is what an instrumental is, not a problem.
            LyricsFinder.Lyrics.Instrumental -> {
                uiState = uiState.copy(lyricsInstrumental = true)
                null
            }
            // Taken for an instrumental by its genre, which can be wrong: heard for a voice first.
            LyricsFinder.Lyrics.LikelyInstrumental -> {
                uiState = uiState.copy(lyricsInstrumental = true)
                true
            }
            LyricsFinder.Lyrics.Unavailable -> {
                uiState = uiState.copy(lyrics = "", lyricsFailed = true)
                null
            }
        }
    }

    /** [answer], the words found for [song], shown. */
    suspend fun showWords(song: MusicMetadata, answer: LyricsFinder.Lyrics.Found, heardSinging: Boolean = false) {
        lyricsCanPreview = !answer.markedInstrumental || heardSinging
        useFoundTiming(song, answer)
        val lines = lyricsTiming.adjustedLines(song, lyricsTiming.syncPoints)
        uiState = uiState.copy(
            lyrics = answer.words, lyricLines = lines, lyricsSynced = lyricsTiming.syncPoints.isNotEmpty(), lyricsFailed = false,
            lyricsInstrumental = false, lyricsOffTake = lyricsTiming.timedForAnother(song),
            learning = uiState.learning.fresh(Readings.displayScriptOf(linesShown(lines, answer.words)))
        )
        // Words with no timing, heard sung before, are timed as they were heard.
        if (answer.lines.isEmpty()) singingSync.loadUntimed(song, answer)
        savedLineSync.follow(song)
        savedLineSync.time(song, heardFor = HeardSongs.keyOf(song, answer.words).takeIf { answer.lines.isNotEmpty() })
        lyricsLearning.learn()
        chordsController.load()
        restoreIfNeeded(song)
    }

    /** Restore saved points for these timestamps, including when retiming returns the sheet they were set on. */
    private fun useFoundTiming(song: MusicMetadata, answer: LyricsFinder.Lyrics.Found) {
        foundLines = answer.lines
        found = answer
        lyricsTiming.useFoundTiming(song, foundLines)
    }

    /**
     * Keeps the words shown as the app's left, for when they're opened again: once all that's on for
     * them is worked out, as it still is while Android lets the app run, e.g. timing them better.
     */
    fun keep() {
        // One at a time, as one that ends can start another, e.g. the translation once the words are found.
        val busy = listOfNotNull(lyricsJob, lyricsLearning.activeReadingsJob, restoreJob, lyricsLearning.activeTranslationJob, chordsController.activeJob).firstOrNull { it.isActive }
        if (busy == null) keepShown() else scope.launch { busy.join(); keep() }
    }

    /**
     * Keeps the words shown for when they're opened again, once all that's on for them is worked out;
     * left before that, they're looked up again.
     */
    private fun keepShown() {
        val song = uiState.lyricsFor ?: return
        if (!wordsReadyToKeep()) return
        val learning = uiState.learning
        val key = RecordingKey.ofWords(song)
        val hearing = lyricsLearning.sheetFor(song)
        // Where lines were heard this time only isn't kept: next time the app's clock may be sure.
        val points = lyricsTiming.withGuess(lyricsTiming.syncPoints)
        val lines = if (singingSync.heardPoints.isEmpty() && points == lyricsTiming.syncPoints) uiState.lyricLines else lyricsTiming.linesFrom(song, points)
        val words = KeptWords(
            uiState.lyrics, lines, uiState.lyricsSynced, found, foundLines, restored, points,
            // A translation that failed is asked for again.
            learning.copy(lines = hearing?.base ?: learning.lines, translations = if (learning.translationFailed) emptyList() else learning.translations),
            // Chords none were found for are looked for again.
            madeWith(song), uiState.chords.takeIf { it.sheet != null } ?: uiState.chords.fresh(), lyricsTiming.wordsPace, canPreview = lyricsCanPreview,
            humanReadings = hearing?.human.orEmpty(),
            withoutChatGpt = keptReadingsWithoutChatGpt(song, learning),
        )
        kept[key] = words
        keptOnDisk?.let { disk ->
            scope.launch { disk.keep(key, words.json()) }
        }
    }

    /** Words borrowed offline still need a lookup, and work in progress can be kept when it finishes. */
    fun wordsReadyToKeep(): Boolean =
        !lyricsFromFallback && found?.retryTiming != true && uiState.lyrics.isNotEmpty() && !uiState.isLoadingLyrics && lyricsJob?.isActive != true &&
            lyricsLearning.activeReadingsJob == null && restoreJob?.isActive != true && !uiState.learning.translating && !uiState.chords.loading

    /**
     * Shows [song]'s words as they were left, when they're kept and were worked out as they would
     * be now, and says whether they were. Words with more in them than would be shown now, e.g. a
     * credit since left out, are worked out again.
     */
    private fun showKept(song: MusicMetadata): Boolean {
        val kept = kept[RecordingKey.ofWords(song)]?.takeIf {
            (it.madeWith == madeWith(song) || !usesChatGpt() && it.withoutChatGpt != null && it.withoutChatGpt == keptReadingsWithoutChatGpt(song, it.learning)) &&
                it.canPreview != false && it.found?.let { found -> LyricsFinder.cleaned(found, song) == found } != false
        } ?: return false
        singingSync.restoreKeptHearing(if (kept.timedByEar) HeardSongs.keyOf(song, kept.sourceWords) else null)
        found = kept.found
        foundLines = kept.foundLines
        lyricsCanPreview = kept.canPreview
        restored = kept.japanese
        lyricsTiming.applyKeptTiming(song, foundLines, kept)
        val sameTranslation = kept.madeWith == madeWith(song)
        uiState = uiState.copy(
            lyricsFor = song, lyricsPlaybackCover = null, lyrics = kept.lyrics, lyricLines = kept.lines, lyricsSynced = kept.synced, lyricsTimedByEar = kept.timedByEar, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = false,
            learning = uiState.learning.fresh(kept.learning.script).copy(
                lines = kept.learning.lines, names = kept.learning.names, readingsUnfinished = kept.learning.readingsUnfinished,
                translations = kept.learning.translations.takeIf { sameTranslation }.orEmpty(),
                titleMeaning = kept.learning.titleMeaning.takeIf { sameTranslation }, fromRomaji = kept.learning.fromRomaji
            ),
            chords = kept.chords.copy(on = uiState.chords.on), canFollowApps = playback?.hasAccess() == true
        )
        uiState = uiState.copy(lyricsOffTake = lyricsTiming.timedForAnother(song))
        savedLineSync.follow(song)
        savedLineSync.time(song)
        // Whatever's switched on since, and wasn't worked out then.
        lyricsLearning.resumeKept(song, kept.learning, kept.humanReadings)
        lyricsLearning.learn()
        chordsController.load()
        restoreIfNeeded(song)
        return true
    }

    /**
     * What a song's words are worked out with: how they're looked up and read, as words looked up or read
     * before a fix are looked up again, the language they're translated into, those left untranslated, and,
     * signed in, ChatGPT, how it's asked to translate and its model, which translate them, put their
     * readings right and write romaji in Japanese.
     */
    private fun madeWith(song: MusicMetadata) =
        listOf(LyricsFinder.cacheVersion(song), Readings.VERSION, lyricsLearning.translateInto(), uiState.learning.untranslated.sorted(), usesChatGpt(), uiState.learning.chatGptTranslation, TRANSLATION_VERSION, uiState.chatGpt.model).toString()

    /**
     * [found], [song]'s words as shown, timed better once that's worked out, e.g. from another copy
     * of the song; kept as they are when they're put in time by hand meanwhile.
     */
    suspend fun retime(song: MusicMetadata, found: LyricsFinder.Lyrics) {
        // Words held while a voice is listened for aren't shown yet: they're timed once they are.
        if (found !is LyricsFinder.Lyrics.Found || (found.markedInstrumental && found !== this.found)) return
        val finder = lyricsFinder ?: return
        // Put in time by hand, they stay as they are, next time too: that timing is kept for these lines (Issue #1164).
        // No copy is looked for then, and they're kept for good, so none is next time either.
        if (byHand(song)) return finder.keep(song, found)
        val better = finder.retimed(song, found) as? LyricsFinder.Lyrics.Found ?: return
        if (better.lines == found.lines) {
            if (better.retryTiming != found.retryTiming && shown(song)) this.found = better
            return
        }
        // Or put in time by hand while the copies were looked for, which kept the better times meanwhile.
        if (byHand(song)) return finder.keep(song, found)
        if (!mayRetime(song)) return
        val was = wordLines()
        // Words found in Latin letters that ChatGPT wrote in their own script stay so, each line with the line it was
        // written for, wherever the copy has it (Issue #1578).
        restored = carryRestored(found, better)
        useFoundTiming(song, better)
        uiState = uiState.copy(lyricLines = shown(lyricsTiming.adjustedLines(song, lyricsTiming.syncPoints)), lyricsSynced = lyricsTiming.syncPoints.isNotEmpty(), lyricsTimedByEar = false, lyricsOffTake = lyricsTiming.timedForAnother(song))
        val moved = MovedLines(was, wordLines())
        if (wordLines() != was) linesMoved(moved)
        // A line repeated is played from where the copy times it now.
        uiState.repeating?.let { line ->
            stopRepeating()
            moved.of(line)?.let(::repeatLine)
        }
        savedLineSync.follow(song)
        // A synchronized copy also replaces provisional times from the singing heard for these words.
        savedLineSync.time(song, heardFor = HeardSongs.keyOf(song, found.words))
        // They may end elsewhere now, so a place heard past the end of what plays may be in them, or no longer.
        lyricsTiming.keepInTime()
    }

    private fun carryRestored(found: LyricsFinder.Lyrics.Found, better: LyricsFinder.Lyrics.Found): List<String>? =
        restored?.let { written ->
            val now = better.lines.map { it.text }
            MovedLines(found.lines.map { it.text }.ifEmpty { found.words.lines() }, now).from.mapIndexed { line, at -> at?.let(written::getOrNull) ?: now[line] }
        }

    /**
     * The words shown are in other lines now, as [moved] says, e.g. timed by another copy that leaves out their blank lines:
     * what was worked out line by line moves with its line (Issue #1578). What's still being worked out goes on, as asking
     * again costs data, and moves with its line once it's done, see [forShown].
     */
    private fun linesMoved(moved: MovedLines) {
        lyricsLearning.linesMoved(moved)
        tutoring.linesMoved(moved::of)
        // What a line now never had, or failed to get, as a translation asked offline, is asked for again.
        lyricsLearning.learn()
    }

    /**
     * [done], worked out line by line for [lines], for the lines shown now, which another copy of the song may have timed
     * meanwhile, leaving some out; null when a line shown now isn't one of those.
     */
    private fun <T> forShown(lines: List<String>, done: List<T>): List<T>? = MovedLines(lines, wordLines()).carried(done)

    /** Whether [song]'s words may still be timed anew: they're still shown, and no one has put them in time, by hand or by the singing. */
    private fun mayRetime(song: MusicMetadata) = shown(song) && lyricsTiming.syncPoints.isEmpty() && !lyricsTiming.hasHandGap

    /** Whether [song]'s words are the ones shown, and put in time by hand. */
    private fun byHand(song: MusicMetadata) = shown(song) && lyricsTiming.keptByHand

    /**
     * A song heard along the way joins Recent, as one Crosstune listened for does: by its Apple Music
     * link when Shazam knows it, or else by its name, its cover found by its name when it came with none,
     * or only with the one its app shows, which is kept for a while only.
     */
    fun remember(heard: Heard.Song) {
        val link = heard.appleMusicId?.let { (MusicLinks.parse("https://www.shazam.com/song/$it") as? LinkInput.Link)?.link }
            ?: MusicLinks.recognizedSong(heard.metadata).let { MusicLink(null, ItemType.TRACK, it.url, it.url) }
        uiState = uiState.copy(history = historyStore.add(HistoryEntry(link, heard.metadata)))
        // Named by an app that gave no cover on the web, it's found by its name, so Recent and its words show one.
        if (heard.metadata.artworkUrl?.startsWith("https://") == true) return
        scope.launch {
            val cover = withContext(systemDispatcher) { matcher.cover(heard.metadata, MainViewModel.COVER_TIMEOUT_MS) } ?: return@launch
            val shown = uiState.lyricsFor?.takeIf { it == heard.metadata }
            uiState = uiState.copy(
                history = historyStore.update(link.url, heard.metadata.copy(artworkUrl = cover)),
                lyricsFor = shown?.copy(artworkUrl = cover) ?: uiState.lyricsFor
            )
        }
    }

    /**
     * Once the song shown was playing, the next song a music app plays takes over its words: when the
     * app goes on to it, or it's skipped to, or another app plays it instead. When the app goes on to
     * what names no song, e.g. an ad or a video by its title alone, and stays there [MainViewModel.NAMELESS_NEXT_MS],
     * the words close to the player on it, see [leaveWordsFor]. Until one of these, e.g. for a song
     * picked to read while another plays, the words stay. Not while Crosstune is out of sight, with no
     * words floating; back in sight, it catches up.
     */
    private fun watchNext(song: MusicMetadata) {
        nextJob?.cancel()
        nextJob = null
        val source = playback?.takeIf { it.hasAccess() && !nextPaused } ?: return
        val queue = if (followingRadioLyrics) snapshotFlow { uiState.playingUnnamed?.confirmedQueueSong } else flowOf(null)
        scope.launchKept({ nextJob = it }) {
            // The app the song shown plays in, as seen here: following it for its words may not have started yet, as it
            // waits for them to be found.
            var playedIn = lyricsTiming.playedPackage
            combine(source.follow(song), source.nowPlayingUpdates(), source.unnamedUpdates(), queue, ::Next).collectLatest { next ->
                val app = next.app
                app?.appPackage?.let { playedIn = it }
                if (app?.clock?.playing == true) shownPlayed = true
                // Practice moves the music app from song to song, which the words stay out of.
                if (uiState.practice != null) return@collectLatest
                val skips = (app?.canSkipNext == true) to (app?.canSkipPrevious == true)
                if (skips != (uiState.canSkipNext to uiState.canSkipPrevious)) uiState = uiState.copy(canSkipNext = skips.first, canSkipPrevious = skips.second)
                // An app still on the song shown, by another name, e.g. "Song - Remastered", or paused there, plays no other.
                if (app != null) {
                    showLyricsPlaybackCover(song, app, next.playing)
                    return@collectLatest
                }
                if (!shownPlayed) return@collectLatest
                // Gone on to what names no song, e.g. a video by its title alone, the app plays the song shown no more. Both
                // packages are of sessions seen playing, so the app is installed and is the same one only by its package. A
                // station whose queue the words follow is no app's song, so there's none to go on from; nor is there while
                // what names no song plays, as a named one would play first. What says nothing at all is a gap, not a thing played.
                // Floating over the app, the words are all there is to see of Crosstune: they stay until the next song.
                val nameless = next.unnamed?.takeIf { !wordsFloat && it.app == playedIn && !it.name.isNullOrBlank() }
                    ?: return@collectLatest showNextLyrics(song, next.playing, next.queued)
                waitToLeaveWordsFor(nameless, song)
            }
        }
    }

    /** The picture can finish saving after the title takes over. It isn't a change to which words are open. */
    private fun showLyricsPlaybackCover(song: MusicMetadata, app: Following, playing: Heard.Song?) {
        val shown = uiState.lyricsFor ?: return
        val cover = playing?.metadata?.artworkUrl ?: return
        if (shown.artworkUrl != null || uiState.lyricsPlaybackCover == cover) return
        if (!sameSong(shown, song) || !sameSong(playing.metadata, song) || !sameApp(app.appPackage, playing.app, interception::isInstalled)) return
        uiState = uiState.copy(lyricsPlaybackCover = cover)
    }

    /** An app may say the next song's title alone for a moment. Anything new it says cancels this wait. */
    private suspend fun waitToLeaveWordsFor(next: Unnamed, song: MusicMetadata) {
        // Like the player, the words stay when YouTube reports the same video by its title alone.
        if (namesByTitleAlone(next, song)) return
        delay(MainViewModel.NAMELESS_NEXT_MS)
        // The user can float the words or start practice during the wait.
        if (!wordsFloat && uiState.practice == null) leaveWordsFor(next, song)
    }

    /** What [watchNext] watches: where the song shown is in its [app], the song [playing] first, or what names none, and a station's [queued] song. */
    private class Next(val app: Following?, val playing: Heard.Song?, val unnamed: Unnamed?, val queued: MusicMetadata?)

    /**
     * The app the words followed went on to [next], which names no song: the words are the song before's, so they go,
     * down to the player on what the app plays now, as it names it, with no words to show. A player under the words
     * that took it up already is opened on it again all the same, to know the words left from it.
     * Within [MainViewModel.ADS_MS] the words return when the app names a song or YouTube gives the same video's title.
     */
    private fun leaveWordsFor(next: Unnamed, song: MusicMetadata) {
        val previous = PlayerSession.BeforeAd(song)
        openPlayer(next.played, next.app, null, true, next, next.session, previous.untilMs, previous)
        dismissLyrics()
    }

    private fun showNextLyrics(song: MusicMetadata, playing: Heard.Song?, queued: MusicMetadata?) {
        if (playing != null) {
            if (sameSong(playing.metadata, song)) return
            wordsGoOnTo(playing)
        } else if (queued != null) {
            if (RadioGarden.sameSong(queued, song)) return
            lyricsTiming.clearHeard()
            remember(Heard.Song(queued, appleMusicId = null))
            showQueueLyrics(queued)
        }
    }

    /** The words go on to [playing], the song their app went on to, which joins Recent. */
    fun wordsGoOnTo(playing: Heard.Song) {
        remember(playing)
        showLyricsFor(playing.metadata, playing = true)
    }

    /** The words start or stop [floating] over other apps; stopped, what the app went on to meanwhile catches up. */
    fun floatWords(floating: Boolean) {
        val stopped = wordsFloat && !floating
        wordsFloat = floating
        if (stopped) uiState.lyricsFor?.let(::watchNext)
    }

    /** Crosstune went out of sight with no words floating: the words stay on the song they show until it's back. */
    fun pauseFollowingNext() {
        reporting.reportFarIfStillMoved(singingSync.movedFar, lyricsTiming.syncPoints)
        nextPaused = true
        nextJob?.cancel()
        nextJob = null
        // Out of sight, the singing isn't heard either, until it's back.
        singingSync.pauseOutOfSight()
        unsungVoice.cancelVoice()
    }

    fun resumeFollowingNext() {
        if (!nextPaused) return
        nextPaused = false
        uiState.lyricsFor?.let(::watchNext) ?: wordsBackInSight()
        singingSync.hearSinging()
    }

    /** Has the music app the words follow go on to its [next] song, or back to the one before, whose words then show. */
    fun skipSong(next: Boolean) {
        val song = uiState.lyricsFor ?: return
        if (!(if (next) uiState.canSkipNext else uiState.canSkipPrevious)) return
        shownPlayed = true
        playback?.skip(song, next)
        playingNow.movedOn(uiState.following?.appPackage)
    }

    private fun leaveWords(): Boolean {
        val sendAfterLeaving = reporting.leaveWords(singingSync.movedFar, lyricsTiming.syncPoints, lyricsTiming.hasHandGap)
        lyricsTiming.onLeaveWords()
        singingSync.onLeaveWords()
        uiState = uiState.copy(reportOfferFor = emptySet(), singingModel = null)
        return sendAfterLeaving
    }

    // Show the Latin spelling while waiting. Even if the whole sheet was saved, an
    // unsuccessful answer last time must not prevent a new try when the words reopen.
    private fun restoreIfNeeded(song: MusicMetadata) {
        if (restored == null && usesChatGpt()) romanizedScript(uiState.lyrics)?.let { writeInOwnScript(song, it) }
    }

    /**
     * Has ChatGPT write [song]'s words, found in Latin letters, in [script], Japanese or Korean, each
     * line timed as found; then they're worked out again in it, with readings of their own.
     */
    private fun writeInOwnScript(song: MusicMetadata, script: Script) {
        val lines = wordLines()
        scope.launchKept({ restoreJob = it }) {
            val written = tutor?.fromRomaji(song, lines, script) ?: return@launchKept
            if (uiState.lyricsFor != song) return@launchKept
            val forNow = forShown(lines, written) ?: return@launchKept
            val keys = lineKeys(wordLines())
            restored = forNow
            stopLearning()
            uiState = uiState.copy(
                lyrics = forNow.joinToString("\n"),
                lyricLines = shown(uiState.lyricLines),
                learning = uiState.learning.fresh(Readings.displayScriptOf(forNow)).copy(fromRomaji = true, originalLineKeys = keys),
                chords = uiState.chords.fresh()
            )
            savedLineSync.follow(song)
            lyricsLearning.learn()
            chordsController.load()
        }
    }

    /**
     * From the words down to their song's player: the one under them, or one opened on their song when
     * they were opened on their own, over that song's card, as the words may have gone on to another.
     */
    fun lyricsToPlayer() {
        val song = uiState.lyricsFor ?: return
        if (uiState.player == null) {
            openPlayer(song, uiState.following?.appPackage, null, shownPlayed, null, null, null, null)
            if (uiState.result?.let { sameSong(it, song) } != true) playingNow.showSong(song)
        }
        dismissLyrics()
    }

    /**
     * Closes the words. The next song starts without them, rather than showing the last one's, and
     * what was heard is forgotten, so words opened later don't listen along to what plays by then.
     */
    fun dismissLyrics() {
        followingRadioLyrics = false
        lyricsTiming.clearHeardSong()
        // Words held for a listen are closed with the rest: nothing shows them, or looks them up, once they're gone.
        unsungVoice.cancelHeld()
        val sendAfterLeaving = leaveWords()
        keepShown()
        previewHeardLyrics()
        lyricsJob?.cancel()
        lyricsJob = null
        nextJob?.cancel()
        nextJob = null
        shownPlayed = false
        uiState = uiState.copy(canSkipNext = false, canSkipPrevious = false)
        stopLearning()
        lyricsTiming.stopFollowing()
        lyricsTiming.stopListeningAlong()
        uiState = uiState.copy(
            lyricsFor = null, lyricsPlaybackCover = null, lyrics = "", lyricLines = emptyList(), lyricsSynced = false, lyricsTimedByEar = false, lyricsOffTake = false, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = false,
            learning = uiState.learning.fresh(), chords = uiState.chords.fresh()
        )
        if (sendAfterLeaving) reporting.sendOwed()
    }

    /** Refresh the player's preview from the lyrics shown when the user returns to it. */
    private fun previewHeardLyrics() {
        val shown = uiState.lyricsFor ?: return
        if (lyricsCanPreview != true) return
        val song = uiState.player?.song ?: return
        if (RecordingKey.ofWords(asPlayed(song)) == RecordingKey.ofWords(shown)) {
            showPeekAfterLyrics(song, uiState.lyricLines, uiState.lyrics, uiState.lyricsTimedByEar)
        }
    }

    /** What was being worked out is for words no longer shown. */
    private fun stopLearning() {
        lyricsLearning.stop()
        singingSync.clearReadingPlayback()
        chordsController.cancel()
        restoreJob?.cancel()
        tutoring.stop()
        stopRepeating()
        uiState = uiState.copy(word = null)
    }

    fun repeatWindow(lines: List<LyricLine>, index: Int): LineWindow? {
        val line = lines.getOrNull(index)?.takeIf { it.heard } ?: return null
        val next = SavedLineSync.nextStart(lines, index)
        return LineWindow(line.timeMs, LineWindow.playedUntil(line.timeMs, SavedLineSync.endOf(line, next), next))
    }

    /**
     * Has the music app play line [index] over and over: back to its start each time it reaches the
     * next line, until stopped. Only while the words follow an app that can be moved.
     */
    fun repeatLine(index: Int) {
        val song = uiState.lyricsFor ?: return
        val (start, end) = repeatWindow(uiState.lyricLines, index) ?: return
        if (uiState.following?.let { it.canSeek && it.timingKnown } != true) return
        repeatJob?.cancel()
        uiState = uiState.copy(repeating = index)
        playback?.seekTo(song, lyricsTiming.inApp(start))
        playingNow.movedOn(uiState.following?.appPackage)
        var sought = now()
        scope.launchKept({ repeatJob = it }) {
            while (isActive) {
                delay(REPEAT_CHECK_MS)
                val position = uiState.following?.clock?.positionAt(now()) ?: continue
                // The app takes a moment to say where it went, so it isn't sent back again meanwhile.
                if (position >= end && now() - sought >= SEEK_SETTLE_MS) {
                    playback?.seekTo(song, lyricsTiming.inApp(start))
                    sought = now()
                }
            }
        }
    }

    fun stopRepeating() {
        repeatJob?.cancel()
        repeatJob = null
        uiState = uiState.copy(repeating = null)
    }

    companion object {
        private const val REPEAT_CHECK_MS = 100L
        private const val SEEK_SETTLE_MS = 1_000L
    }
}

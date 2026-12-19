package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Aligns timed lyrics to heard singing, times untimed lyrics by ear, and scores heard Japanese readings. */
internal class SingingSync(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val systemDispatcher: CoroutineDispatcher,
    private val now: () -> Long,
    private val singing: SingingHearing?,
    private val lyricsLanguage: LyricsLanguage?,
    private val heardUntimed: LookupCache?,
    private val mayCalibrate: () -> Boolean,
    private val syncStore: LyricsSyncStore,
    private val sungStore: SungStore,
    private val savedLineSync: SavedLineSync,
    private val lyricsLearning: LyricsLearning,
    private val reporting: Reporting,
    private val playingNow: PlayingNow,
    private val hearVoice: () -> Unit,
    private val foundLines: () -> List<LyricLine>,
    private val found: () -> LyricsFinder.Lyrics.Found?,
    private val wordsMs: () -> Long?,
    private val syncPoints: () -> List<SyncPoint>,
    private val pace: () -> Double,
    private val keptByHand: () -> Boolean,
    private val timedByHand: () -> Boolean,
    private val hasHandGap: () -> Boolean,
    private val appFollowing: () -> Following?,
    private val playerLengthMs: () -> Long?,
    private val leadLengthMs: () -> Long?,
    private val shazamLeads: () -> Boolean,
    private val nextPaused: () -> Boolean,
    private val waitingForStream: () -> Boolean,
    private val songMayNotHaveStarted: () -> Boolean,
    private val byEar: (Following) -> Following,
    private val adjustedLines: (MusicMetadata, List<SyncPoint>) -> List<LyricLine>,
    private val setSync: (MusicMetadata, List<SyncPoint>) -> Unit,
    private val showPoints: (MusicMetadata) -> Unit,
    private val followAgain: () -> Unit,
    private val repeatWindow: (List<LyricLine>, Int) -> LineWindow?,
    private val stopRepeating: () -> Unit,
    private val repeatLine: (Int) -> Unit,
    private val arbitrateSingingShift: (MusicMetadata, Long, Following) -> Pair<Long, Following>?,
    private val clearPlayGap: (Following, Boolean) -> Unit
) {
    private var uiState by screen

    /** Hearing the words sung, to line them up, or to time them; [singingTries] since the app's clock last started or jumped. */
    private var singingJob: Job? = null

    /** A replay heard only to choose readings. Turning them off must leave a timing pass running. */
    private var readingOnlyJob: Job? = null
    private var readingScoreJob: Job? = null
    private val readingDecoder = Mutex()
    private var readingPlayback: Pair<String?, Int>? = null

    /** What was heard sung of the song shown, its words found with no timing, to time them by: this time, and the times before. */
    private var heardStretches: List<HeardStretch> = emptyList()

    /** The [heardStretches] the lines shown were timed by: the timing of the last while heard is stopped when Crosstune goes out of sight. */
    private var timedBy: List<HeardStretch> = emptyList()
    private var timingJob: Job? = null

    /** The hearing that supplied the lines on screen, including a sheet restored before we follow its player. */
    var timedHearing: String? = null
        private set
    private var timedWithPlayerLength: Long? = null
    private var singingTries = 0

    /**
     * Whether the app's clock is known to be where the song is: Crosstune saw it say so as the song
     * started. Picked up partway, or after a pause or a move, it may be most of a second behind, as
     * YouTube Music's often is, so the singing heard then puts this time right, and only this time,
     * unless the words are heard far further off than that.
     */
    private var clockSure = false

    /** The app's clock as last said, to tell when it jumps rather than plays on. */
    var lastAppClock: PlaybackClock? = null
        private set

    /** Where lines were heard sung by the app's clock, unsure, so for this time only; and whether they were. */
    var heardPoints: List<SyncPoint> = emptyList()
        private set

    /** Whether no singing was heard where the words are timed, and none found yet: no line is shown sung till it is. */
    var unheard = false
        private set

    /** Whether singing was heard this time in a video as long as the recording the words are timed for, so they're in time where they are: see [showWhereTimed]. */
    var sungWhereTimed = false
        private set
    private var heardThisTime = false

    /** How far off the words as found a whole while heard last said they are, far enough off to say they're off themselves, with the app's clock unsure: they're kept so once another while agrees. */
    private var farOffMs: Long? = null

    /** A hearing kept before this listening session, not another hearing in this session. */
    private var pendingBeforePlay: PendingShift? = null

    /** Whether the lines shown were moved this time by a while found further off than near lines are looked at, and nothing agreed yet. */
    var movedFar = false
        private set

    /** Whether the words are being lined up to the singing, through the song, with the app's clock sure; lines heard so far stay till it's done. */
    private var liningUp = false

    val singingModel = SingingModelFetcher(screen, scope, singing) {
        // The misses were for want of the speech model, which is here now.
        singingTries = 0
        hearSinging()
    }

    val activeSingingJob: Job? get() = singingJob

    /** The lines put in time: where they were heard this time, with the app's clock unsure, or else as kept. */
    private val shownPoints get() = heardPoints.ifEmpty { syncPoints() }

    /** Fetches the speech model offered, on any network, then hears the singing again with it. */
    fun fetchSingingModel() = singingModel.fetch()

    /** The speech model isn't wanted for now. */
    fun closeSingingModel() = singingModel.close()

    fun cancelReadingScore() {
        readingScoreJob?.cancel()
    }

    fun cancelReadingOnly() {
        readingOnlyJob?.cancel()
    }

    fun clearReadingPlayback() {
        readingPlayback = null
    }

    fun resetSession() {
        heardStretches = emptyList()
        timedBy = emptyList()
        timedHearing = null
        timedWithPlayerLength = null
    }

    fun restoreKeptHearing(hearing: String?) {
        timedHearing = hearing
    }

    suspend fun loadUntimed(song: MusicMetadata, answer: LyricsFinder.Lyrics.Found) {
        heardStretches = heardUntimed?.let { HeardSongs(it).load(song, answer.words) }.orEmpty()
        timeByEar(song, answer)
    }

    fun pauseOutOfSight() {
        singingJob?.cancel()
        stopTimingSinging()
    }

    fun onNewPlay() {
        // A while of singing heard in what played would be placed in what plays now.
        singingJob?.cancel()
        singingJob = null
        stopTimingSinging()
        singingTries = 0
        clockSure = false
        lastAppClock = null
        forgetHeard()
        unheard = false
        sungWhereTimed = false
        heardThisTime = false
        farOffMs = null
        liningUp = false
    }

    fun onLeaveWords() {
        singingModel.clearOffers()
    }

    fun onHandTimed() {
        // Put in time by hand, the singing isn't heard to put them in time too.
        liningUp = false
        singingJob?.cancel()
    }

    fun onResetSync(song: MusicMetadata) {
        // Undone while the singing was being heard through the song, it isn't heard on.
        if (liningUp) {
            liningUp = false
            singingJob?.cancel()
            sungStore.save(song, foundLines())
        }
    }

    fun onSetSync(song: MusicMetadata) {
        clearPending(song)
        // Put in time by hand or for good, what was heard this time only gives way.
        heardPoints = emptyList()
        sungWhereTimed = false
        movedFar = false
    }

    /**
     * Lines the timed words up to the singing, once for the song and its words: what the phone plays
     * is heard a while at a time, through the song, and each line heard moves to where it's sung, as
     * putting it in time by hand would, which Reset undoes. Only while a music app on the phone plays
     * it, lined up otherwise, with nothing put in time by hand, and Crosstune in sight with the words.
     */
    fun hearSinging() {
        hearVoice()
        if (waitingForStream()) return
        val song = uiState.lyricsFor ?: return
        val lines = foundLines()
        if (lines.isEmpty()) return hearUntimed(song)
        val hearing = singing ?: return
        val initial = canHearSinging() ?: return
        // With the app's clock sure, the words are heard once for the song; unsure, once each time it's picked up.
        val putInTime = shouldPutInTime(song, lines)
        if (!putInTime && !needsReadingHearing(song, lines)) return
        scope.launchKept({
            singingJob = it
            readingOnlyJob = it.takeUnless { putInTime }
        }) {
            playingNow.byEarLetsGo()
            try {
                hearOn(hearing, song, lines, initial, putInTime)
            } finally {
                // Given up on, or stopped, nothing says the words are wrong, so they're shown as timed.
                if (putInTime) doubtTiming(false)
            }
        }
    }

    private fun canHearSinging(): Following? {
        if (singingJob?.isActive == true || singingTries >= MainViewModel.SINGING_TRIES) return null
        if (shazamLeads() || nextPaused() || !mayCalibrate()) return null
        return linedUpFollowing()
    }

    private fun shouldPutInTime(song: MusicMetadata, lines: List<LyricLine>): Boolean {
        if (!clockSure) return !heardThisTime
        if ((uiState.lyricsSynced && !liningUp) || timedByHand()) return false
        return !hasHandGap() && !sungStore.heard(song, lines)
    }

    private fun needsReadingHearing(song: MusicMetadata, lines: List<LyricLine>): Boolean =
        lyricsLearning.hearingReadings(song, lines)?.plan?.hasUnheard() == true && !sungStore.scored(song, lines)

    /**
     * Hears [song], its words found with no timing, a while at a time as a music app on the phone plays
     * it, and times each line heard sung where it's sung; lines not heard stay untimed, never lit. What's
     * heard is kept, so the words are timed from the start next time, and heard on till the song's been
     * heard through [MainViewModel.UNTIMED_HEARINGS] times. Only while Crosstune is in sight with the words.
     */
    private fun hearUntimed(song: MusicMetadata) {
        val sheet = found() ?: return
        val words = sheet.words
        if (nextPaused() || appFollowing() == null) return
        // The player can tell us its length while the microphone is busy, or when we can't use it at all.
        val timing = timeSavedSinging(song, sheet)
        val hearing = singing ?: return
        if (!mayHearUntimed()) return
        val store = heardUntimed?.let(::HeardSongs)
        scope.launchKept({ singingJob = it }) {
            playingNow.byEarLetsGo()
            timing.join()
            // A few whiles in a row with nothing sung heard, it's let be till the app's clock starts or jumps.
            while (!heardEnough(song, sheet) && singingTries < MainViewModel.SINGING_TRIES) {
                val heard = hearStretch(hearing, song, sheet) ?: return@launchKept
                // A calculation still running for the earlier stretches can no longer tell us where the lines go.
                stopTimingSinging()
                heardStretches = heardStretches + heard
                launchKept({ timingJob = it }) {
                    store?.save(song, words, heardStretches)
                    timeByEar(song, sheet)
                }.join()
                // Where the lines in this while were put, by their number, so the phone check and a report can tell; never the words.
                val timed = uiState.lyricLines.withIndex().filter { it.value.heard }
                val here = timed.filter { it.value.timeMs in heard.fromMs..heard.toMs }.joinToString(" ") { "${it.index}>${it.value.timeMs}" }
                TimingLog.note("by ear ${heard.fromMs} heard ${heard.words.size} words, ${timed.size} lines timed, here $here")
            }
        }
    }

    /** Whether the words found with no timing may be heard now: nothing else hears, and a music app on the phone plays them. */
    private fun mayHearUntimed(): Boolean {
        // A few whiles in a row with nothing sung heard, the hearing itself lets be.
        if (singingJob?.isActive == true || shazamLeads()) return false
        return mayCalibrate() && appFollowing()?.let { it.app != null && it.clock.playing } == true
    }

    /** The next while of [song] heard, in song time by the app's clock; null when nothing could be heard, or it can't be placed. */
    private suspend fun hearStretch(hearing: SingingHearing, song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found): HeardStretch? {
        val clock = untimedClock() ?: return null
        singingTries++
        val lines = uiState.lyrics.lines()
        val sung = hearOnce(hearing, lines, null, align = { heard, language ->
            alignmentWindow(heard, clock, song, sheet, lines, language)
        }) ?: return null
        if (!sameUntimedClock(clock)) return null
        if (sung.words.isNotEmpty()) singingTries = 0
        val stretch = stretchFrom(sung, clock)
        return stretch.copy(aligned = sung.aligned)
    }

    private fun sameUntimedClock(clock: PlaybackClock): Boolean {
        val playing = untimedClock() ?: return false
        return foundLines().isEmpty() && abs(playing.positionAt(now()) - clock.positionAt(now())) <= MainViewModel.STEADY_CLOCK_MS
    }

    private fun stretchFrom(sung: Sung, clock: PlaybackClock): HeardStretch {
        val from = clock.positionAt(sung.startedAtMs)
        val to = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val heard = sung.words.filter { it.atMs >= 0 }.map { it.text to clock.positionAt(sung.startedAtMs + it.atMs) }
        return HeardStretch(from, to, heard)
    }

    private suspend fun alignmentWindow(
        heard: Sung,
        clock: PlaybackClock,
        song: MusicMetadata,
        sheet: LyricsFinder.Lyrics.Found,
        lines: List<String>,
        language: String?,
    ): AlignmentWindow? {
        if (!sameUntimedClock(clock) || lines.none(SungTiming::hasPhraseLetter)) return null
        val stretch = stretchFrom(heard, clock)
        val all = heardStretches + stretch
        val playerLength = playerLengthMs()
        val length = untimedLengthMs(song, sheet) ?: all.fold(0L) { end, it -> maxOf(end, it.toMs) }
        val placed = withContext(systemDispatcher) { SungTiming.linesMs(lines, all, length, playerLength != null) }
        return AlignmentWindow(language, lines, placed, stretch.fromMs, stretch.toMs, SingingListener.SECONDS * 1_000L, clock.speed)
    }

    private fun untimedClock(): PlaybackClock? {
        val app = appFollowing() ?: return null
        return byEar(app).clock.takeIf { it.playing }
    }

    /**
     * Whether [song] has been heard through [MainViewModel.UNTIMED_HEARINGS] times, about: hearing more would hardly
     * time more lines. A song too long for that to be kept, or with no length said anywhere, once as
     * much is heard as is kept: what's heard past it would be gone next time, and heard again.
     */
    private fun heardEnough(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found): Boolean {
        val kept = HeardSongs.MAX_STRETCHES * SingingListener.SECONDS * 1000L
        val wanted = untimedLengthMs(song, sheet)?.let { it * MainViewModel.UNTIMED_HEARINGS } ?: kept
        return heardStretches.sumOf { it.toMs - it.fromMs } >= minOf(wanted, kept)
    }

    /** How long [song] is, where the app plays it, as the singing heard is timed by its clock: as the app says, or else the song or its words. */
    private fun untimedLengthMs(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found) = playerLengthMs() ?: song.songDurationMs ?: sheet.lengthMs

    private fun stopTimingSinging() {
        timingJob?.cancel()
        timingJob = null
    }

    /** [song]'s words, found with no timing, timed by the singing heard in [heardStretches], once any line's been heard. */
    private fun timeSavedSinging(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found): Job {
        timingJob?.takeIf { it.isActive }?.let { return it }
        return scope.launchKept({ timingJob = it }) {
            // Shown from what was kept, what was heard before isn't loaded yet.
            if (heardStretches.isEmpty()) heardStretches = heardUntimed?.let { HeardSongs(it).load(song, sheet.words) }.orEmpty()
            timeByEar(song, sheet)
        }
    }

    private suspend fun timeByEar(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found) {
        val heard = heardStretches
        if (heard.isEmpty()) return
        val words = uiState.lyrics
        while (heard !== timedBy || timedWithPlayerLength != playerLengthMs()) {
            // A lyric source or another recording can give the wrong length. Only the player says this one ended.
            val playerLength = playerLengthMs()
            val length = untimedLengthMs(song, sheet) ?: heard.fold(0L) { end, stretch -> maxOf(end, stretch.toMs) }
            val lines = withContext(systemDispatcher) { SungTiming.timed(words.lines(), heard, length, playerLength != null) }
            // Timed words found meanwhile, or these written otherwise, as in their own script: this is out of date.
            if (uiState.lyrics.takeIf { foundLines().isEmpty() } != words) return
            // A duration reported during the calculation supersedes it before it reaches the screen or practice.
            if (playerLength != playerLengthMs()) continue
            timedBy = heard
            timedHearing = HeardSongs.keyOf(song, sheet.words)
            timedWithPlayerLength = playerLength
            val before = uiState.lyricLines
            uiState = uiState.copy(lyricLines = lines, lyricsTimedByEar = lines.isNotEmpty())
            followAgain()
            uiState.repeating?.let { index ->
                if (repeatWindow(before, index) != repeatWindow(lines, index)) {
                    stopRepeating()
                    repeatLine(index)
                }
            }
            savedLineSync.time(song, before = before, heardFor = timedHearing)
        }
    }

    /** Hears the singing a while at a time, through the song, and puts the words where it's heard. */
    private suspend fun hearOn(
        hearing: SingingHearing,
        song: MusicMetadata,
        lines: List<LyricLine>,
        initial: Following,
        putInTime: Boolean,
    ) = coroutineScope {
        if (putInTime) pendingBeforePlay = syncStore.pending(song, lines)
        val pass = SingingPass(this, hearing, song, lines, initial, putInTime)
        if (pass.run()) pass.finish()
    }

    private enum class StepOutcome { CONTINUE, FINISHED, ABORTED }

    /** Stateful loop for [hearOn], keeping pre-captured audio overlapped with the previous decode. */
    private inner class SingingPass(
        private val scope: CoroutineScope,
        private val hearing: SingingHearing,
        private val song: MusicMetadata,
        private val lines: List<LyricLine>,
        initial: Following,
        private val putInTime: Boolean,
    ) {
        private val readings = ReadingPass(scope, song, lines, putInTime)
        private val overlapping = hearing as? OverlappingSingingHearing
        private val lineTexts = lines.map { it.text }
        private var lastPlaying = initial
        private var heardTo: Long? = null
        private var straightOn = false
        private var found = false
        // Recent whiles heard, for a later one to agree with when neither tells how far off the words are alone,
        // even across an intervening quiet or noisy stretch.
        private val earlier = ArrayDeque<Pair<Sung, PlaybackClock>>()
        private var nextCapture: PreCapture? = null
        private var done = false

        suspend fun run(): Boolean {
            while (!done) {
                when (step()) {
                    StepOutcome.CONTINUE -> Unit
                    StepOutcome.FINISHED -> break
                    StepOutcome.ABORTED -> {
                        cancelPreCapture()
                        return false
                    }
                }
            }
            cancelPreCapture()
            return true
        }

        suspend fun finish() = readings.finished()

        private suspend fun cancelPreCapture() {
            val active = nextCapture ?: return
            nextCapture = null
            active.job.cancelAndJoin()
        }

        private suspend fun step(): StepOutcome {
            val shown = LyricsSync.adjust(lines, shownPoints, pace())
            val pre = takeUsablePreCapture(nextCapture, lastPlaying.clock, shown, heardTo, straightOn)
            nextCapture = null
            val current = overlapping
            return if (current == null) stepSequential(shown) else stepOverlapping(current, pre, shown)
        }

        private fun earlyCheck(
            playing: Following,
            shown: List<LyricLine>,
            voiced: () -> Unit,
            onAdjusted: (Following) -> Unit,
        ): (suspend (Sung) -> Boolean)? = if (putInTime) {
            heardFirst(song, lines, playing, shown, heardTo == null, voiced) {
                onAdjusted(it)
                earlier.clear()
            }
        } else null

        private suspend fun stepSequential(shown: List<LyricLine>): StepOutcome {
            delay(untilSung(shown, lastPlaying.clock, heardTo, straightOn, putInTime) ?: return StepOutcome.FINISHED)
            var activePlaying = linedUpFollowing() ?: return StepOutcome.ABORTED
            var voiced = false
            singingTries++
            val early = earlyCheck(activePlaying, shown, { voiced = true }) { activePlaying = it }
            hearOnce(hearing, lineTexts, early) { sung ->
                recordSung(activePlaying, shown, voiced, sung)?.also { activePlaying = it.first }?.second
            } ?: return StepOutcome.ABORTED
            lastPlaying = activePlaying
            return if (stillPlays(song, lines, activePlaying)) StepOutcome.CONTINUE else StepOutcome.ABORTED
        }

        private suspend fun stepOverlapping(
            current: OverlappingSingingHearing,
            pre: Deferred<RecordedSinging?>?,
            shown: List<LyricLine>,
        ): StepOutcome {
            if (pre == null) delay(untilSung(shown, lastPlaying.clock, heardTo, straightOn, putInTime) ?: return StepOutcome.FINISHED)
            var voiced = false
            val (playing, recorded) = nextRecordedWindow(current, pre, song, lines, lineTexts, lastPlaying, shown, { voiced = true }) { p, s, v, onAdjusted ->
                earlyCheck(p, s, v, onAdjusted)
            } ?: return StepOutcome.ABORTED
            var activePlaying = playing
            // Skip pre-capture while timing is doubted (unheard) or searching blind (straightOn) so the next
            // window keeps 8 s heardFirst recovery and avoids chaining unaligned 20 s recordings across far-off intros.
            if (!unheard && !straightOn) {
                nextCapture = scope.startPreCapture(current, song, lines, lineTexts, { activePlaying }, found)
            }
            recorded.decode(singingLanguage(lineTexts), readings = { sung ->
                recordSung(activePlaying, shown, voiced, sung)?.also { activePlaying = it.first }?.second
            }) ?: return StepOutcome.ABORTED
            lastPlaying = activePlaying
            return if (stillPlays(song, lines, activePlaying)) StepOutcome.CONTINUE else StepOutcome.ABORTED
        }

        private suspend fun recordSung(playing: Following, shown: List<LyricLine>, voiced: Boolean, sung: Sung): Pair<Following, ReadingWindow?>? =
            applyHeardWindow(song, lines, playing, shown, putInTime, earlier, found, voiced, heardTo == null, sung, readings)?.let {
                if (it.lagApplied) earlier.clear()
                rememberEarlier(earlier, it.heard)
                straightOn = it.straightOn
                found = it.found
                heardTo = it.heardTo
                done = it.done
                it.playing to it.window
            }
    }

    private fun rememberEarlier(earlier: ArrayDeque<Pair<Sung, PlaybackClock>>, heard: Pair<Sung, PlaybackClock>) {
        if (earlier.size == CORROBORATION_WHILES) earlier.removeLast()
        earlier.addFirst(heard)
    }

    private suspend fun nextRecordedWindow(
        hearing: OverlappingSingingHearing,
        pre: Deferred<RecordedSinging?>?,
        song: MusicMetadata,
        lines: List<LyricLine>,
        lineTexts: List<String>,
        before: Following,
        shown: List<LyricLine>,
        voiced: () -> Unit,
        earlyFor: (Following, List<LyricLine>, () -> Unit, (Following) -> Unit) -> (suspend (Sung) -> Boolean)?,
    ): Pair<Following, RecordedSinging>? {
        if (pre != null) {
            val recorded = pre.await()
            val current = linedUpFollowing()
            if (recorded == null || current == null || !stillPlays(song, lines, before)) return null
            singingTries++
            return current to recorded
        }
        var playing = linedUpFollowing() ?: return null
        singingTries++
        val early = earlyFor(playing, shown, voiced) { playing = it }
        val recorded = captureOnce(hearing, lineTexts, early) ?: return null
        if (!stillPlays(song, lines, playing)) return null
        return playing to recorded
    }

    private suspend fun takeUsablePreCapture(
        pre: PreCapture?,
        clock: PlaybackClock,
        shown: List<LyricLine>,
        heardTo: Long?,
        straightOn: Boolean,
    ): Deferred<RecordedSinging?>? {
        if (pre == null) return null
        val pos = pre.startedAtWallMs()?.let(clock::positionAt)
        if (!unheard && pos != null && MainViewModel.preCaptureCovers(shown, pos, clock.speed, heardTo, straightOn)) return pre.job
        pre.job.cancelAndJoin()
        return null
    }

    private fun CoroutineScope.startPreCapture(
        hearing: OverlappingSingingHearing,
        song: MusicMetadata,
        lines: List<LyricLine>,
        lineTexts: List<String>,
        playing: () -> Following,
        aligned: Boolean,
    ): PreCapture? {
        val latest = LyricsSync.adjust(lines, shownPoints, pace())
        val initial = playing()
        val hereMs = initial.clock.positionAt(now())
        val delayMs = MainViewModel.preCaptureDelayMs(latest, hereMs, initial.clock.speed, aligned) ?: return null
        var startedWallMs: Long? = null
        val job = asyncKept({}) {
            delay(delayMs)
            if (!stillPlays(song, lines, playing())) return@asyncKept null
            startedWallMs = now()
            captureOnce(hearing, lineTexts, first = null)
        }
        return PreCapture({ startedWallMs }, job)
    }

    private suspend fun applyHeardWindow(
        song: MusicMetadata,
        lines: List<LyricLine>,
        playing: Following,
        shown: List<LyricLine>,
        putInTime: Boolean,
        earlier: List<Pair<Sung, PlaybackClock>>,
        found: Boolean,
        voiced: Boolean,
        first: Boolean,
        sung: Sung,
        readings: ReadingPass,
    ): HeardWindowResult? {
        if (!stillPlays(song, lines, playing)) return null
        var current = playing
        var clock = current.clock
        // Nothing where the words are timed may mean they're far off. Hear the next while straight on.
        var (shift, corroborated) = heardShiftOf(earlier, sung, clock, shown, putInTime)
        // Worked out off the main thread: a seek or a change of speed meanwhile leaves what was heard behind.
        if (!stillPlays(song, lines, current)) return null
        var lagApplied = false
        if (putInTime && shift != null) {
            arbitrateSingingShift(song, shift, current)?.let { (lag, adjusted) ->
                current = adjusted
                clock = adjusted.clock
                shift -= lag
                lagApplied = true
            }
        }
        val nowFound = if (putInTime) foundSinging(found, sung, clock, shown, shift, voiced) else found
        val end = sung.startedAtMs + SingingListener.SECONDS * 1000L
        val heardTo = clock.positionAt(end)
        val done = if (putInTime) placeHearing(song, lines, sung, clock, shown, shift, first, corroborated) else stopReadingPass(shift)
        return HeardWindowResult(current, sung to clock, lagApplied, shift == null, nowFound, heardTo, done, readings.window(sung, current, shown, shift, end))
    }

    private class PreCapture(
        val startedAtWallMs: () -> Long?,
        val job: Deferred<RecordedSinging?>,
    )

    private data class HeardWindowResult(
        val playing: Following,
        val heard: Pair<Sung, PlaybackClock>,
        val lagApplied: Boolean,
        val straightOn: Boolean,
        val found: Boolean,
        val heardTo: Long,
        val done: Boolean,
        val window: ReadingWindow?,
    )

    private suspend fun heardShiftOf(
        earlier: List<Pair<Sung, PlaybackClock>>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, putInTime: Boolean
    ): Pair<Long?, Boolean> {
        SungAlignment.shiftMs(sung, clock::positionAt, shown)?.let { return it to false }
        if (!putInTime) return null to false
        val agreed = corroborated(earlier, sung, clock, shown)
        return agreed to (agreed != null)
    }

    /**
     * How far off the [shown] lines are by [sung] and a while heard [earlier], when it alone can't tell: only words
     * timed far off, as for another take, and only while nothing's kept for them yet. Never over timing kept from
     * before, nor lines put in time by hand, as two whiles that each heard little can't undo what's kept, and what
     * they agree on is kept for good. Worked out off the main thread, so asked again once it's back.
     */
    private suspend fun corroborated(earlier: List<Pair<Sung, PlaybackClock>>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>): Long? {
        if (earlier.isEmpty() || !mayKeepPending()) return null
        val candidates = earlier.toList()
        return withContext(systemDispatcher) {
            candidates.firstNotNullOfOrNull { (before, itsClock) ->
                SungAlignment.corroboratedMs(before, itsClock::positionAt, sung, clock::positionAt, shown)
            }
        }?.takeIf { abs(it) >= MainViewModel.WORDS_OFF_MS && mayKeepPending() }
    }

    private fun stopReadingPass(shift: Long?): Boolean {
        if (shift != null) singingTries = 0
        return singingTries >= MainViewModel.SINGING_TRIES
    }

    /** A slow decoder must not stop the next capture or lose the words heard in it. */
    private inner class ReadingPass(
        private val scope: CoroutineScope,
        private val song: MusicMetadata,
        private val lines: List<LyricLine>,
        private val putInTime: Boolean,
    ) {
        private var lastScored: LyricsLearning.HeardReadingSheet? = null
        private var scoring: Job? = null
        private var pending: ReadingBacklog? = null

        fun window(sung: Sung, playing: Following, shown: List<LyricLine>, shift: Long?, end: Long): ReadingWindow? {
            // Score the lines that fit after this window moves them. A far match may be a different chorus.
            val readingShift = shift?.takeIf { abs(it) < MainViewModel.WORDS_OFF_MS } ?: return null
            val sheet = lyricsLearning.hearingReadings(song, lines) ?: return null
            val clock = playing.clock
            val points = if (putInTime) shownPoints else heardAt(sung, clock, shown, readingShift, shownPoints).second
            val window = sheet.plan.inWindow(adjustedLines(song, points), clock.positionAt(sung.startedAtMs), clock.positionAt(end)) ?: return null
            if (!bindReadingPlayback(sheet.song, playing)) return null
            return window.copy(delivery = ReadingDelivery { decode, release, later ->
                deliver(sheet, playing, window, decode, release, later)
            })
        }

        private fun deliver(
            sheet: LyricsLearning.HeardReadingSheet,
            playing: Following,
            window: ReadingWindow,
            decode: suspend (ReadingWindow) -> ReadingScores?,
            release: () -> Unit,
            later: suspend (ReadingWindow) -> ReadingScores?,
        ): ReadingOffer {
            // The recognizer hands the window back later. A new sheet can arrive before it offers the context.
            if (sheet !== lyricsLearning.currentSheet || !stillPlays(song, lines, playing) || !uiState.learning.reads) return ReadingOffer.DROPPED
            if (scoring?.isActive == true) {
                checkNotNull(pending).add(ReadingWork(window) { score(sheet, playing, it, later) })
                return ReadingOffer.QUEUED
            }
            // A canceled native call may still be coming out. Wait for it without holding another context.
            val reuse = readingScoreJob?.isCompleted != false
            val backlog = ReadingBacklog()
            val first = if (reuse) decode else later
            val lease = if (reuse) ReadingLease(release) else null
            val job = scope.launch(start = CoroutineStart.LAZY) {
                drain(ReadingWork(window) { score(sheet, playing, it, first) }, backlog, lease)
            }
            pending = backlog
            scoring = job
            readingScoreJob = job
            lease?.releaseWhenDone(job)
            job.start()
            return if (reuse) ReadingOffer.STARTED else ReadingOffer.QUEUED
        }

        private suspend fun drain(first: ReadingWork, backlog: ReadingBacklog, lease: ReadingLease?) {
            readingDecoder.withLock {
                try {
                    first.score(first.window)
                } finally {
                    lease?.close()
                }
                while (true) {
                    val work = backlog.next() ?: break
                    work.score(work.window)
                }
            }
        }

        private suspend fun score(
            sheet: LyricsLearning.HeardReadingSheet,
            playing: Following,
            window: ReadingWindow,
            decode: suspend (ReadingWindow) -> ReadingScores?,
        ) {
            if (sheet !== lyricsLearning.currentSheet || !stillPlays(song, lines, playing)) return
            val wanted = sheet.plan.stillNeeded(window) ?: return
            val scores = decode(wanted) ?: return
            if (!stillPlays(song, lines, playing) || !mayCalibrate() || sheet !== lyricsLearning.hearingReadings(song, lines)) return
            if (uiState.wordLines != sheet.lines) return
            val heard = sheet.plan.heardCount
            lyricsLearning.keepHeardReadings(sheet, scores)
            if (sheet.plan.heardCount != heard) lastScored = sheet
        }

        suspend fun finished() {
            // A finished timing pass doesn't say the readings are done. The last batch can still be stopped.
            scoring?.join()
            val atEnd = clockSure && singingTries == 0
            val sheet = lastScored ?: return
            if (atEnd && !sheet.plan.hasUnheard() && sheet === lyricsLearning.hearingReadings(song, lines)) {
                sungStore.saveScores(song, lines)
            }
        }
    }

    private fun placeHearing(song: MusicMetadata, lines: List<LyricLine>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long?, first: Boolean, corroborated: Boolean): Boolean {
        if (shift == null) {
            TimingLog.note("sung nothing to place, clock sure $clockSure")
            return singingTries >= MainViewModel.SINGING_TRIES
        }
        singingTries = 0
        TimingLog.note("sung $shift off, clock sure $clockSure, first $first")
        if (clockSure) placeForGood(song, lines, sung, clock, shown, shift, first)
        else placeThisTime(song, sung, clock, shown, shift, whole = true, corroborated)
        return false
    }

    /**
     * The first few seconds of a while, told as soon as they're heard: lines sung in them are put where
     * they're heard at once, not once the whole while is, as words timed far off are wrong all the while.
     * On the song's [first] while, no voice where the [shown] lines are timed doubts them instead: lines
     * timed into an intro aren't shown sung all the while it's heard. But the speech model sometimes
     * hears singing as music alone, depending on just where what it hears starts, so it's only doubted
     * when the seconds heard again a little later, as asked for, have none either. On any while, a voice
     * there lifts that doubt, as soon as it's heard, and is told [voiced].
     */
    private fun heardFirst(
        song: MusicMetadata,
        lines: List<LyricLine>,
        playing: Following,
        shown: List<LyricLine>,
        first: Boolean,
        voiced: () -> Unit,
        onLagApplied: (Following) -> Unit,
    ): suspend (Sung) -> Boolean {
        var quiet = 0
        val clock = playing.clock
        return heard@{ heard ->
            if (!stillPlays(song, lines, playing)) return@heard false
            val shift = SungAlignment.shiftMs(heard, clock::positionAt, shown)
            when {
                shift != null -> {
                    voiced()
                    val adjusted = arbitrateSingingShift(song, shift, playing)
                    if (adjusted != null) {
                        onLagApplied(adjusted.second)
                        placeHeard(song, heard, adjusted.second.clock, shown, shift - adjusted.first)
                    } else {
                        placeHeard(song, heard, clock, shown, shift)
                    }
                    false
                }
                !noVoice(heard, clock, shown) -> {
                    voiced()
                    if (voiceNearLine(heard, clock, shown)) doubtTiming(false)
                    false
                }
                !first -> false
                // Music alone, heard once: heard again a little later before it's believed.
                ++quiet < MainViewModel.QUIET_HEARINGS -> true
                else -> {
                    doubtTiming(true)
                    false
                }
            }
        }
    }

    /** The lines heard in [sung] put where they're sung, [shift] off as a whole, before the rest of the while is in. */
    private fun placeHeard(song: MusicMetadata, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long) {
        doubtTiming(false)
        if (!clockSure) placeThisTime(song, sung, clock, shown, shift, whole = false)
        else placeSung(song, SungAlignment.linesMs(sung, clock::positionAt, shown, shift.takeIf { abs(it) >= MainViewModel.SINGING_NUDGE_MS } ?: 0L))
    }

    private suspend fun singingLanguage(lines: List<String>): String? = lyricsLanguage?.of(lines)?.substringBefore('-')

    /** What's heard sung, in the words' language, its [first] seconds told as they're heard; null when it can't be heard, as for want of the speech model, which is fetched in the background if allowed or offered by hand. */
    private suspend fun hearOnce(
        hearing: SingingHearing,
        lines: List<String>,
        first: (suspend (Sung) -> Boolean)?,
        align: (suspend (Sung, String?) -> AlignmentWindow?)? = null,
        readings: (suspend (Sung) -> ReadingWindow?)? = null,
    ): Sung? {
        val language = singingLanguage(lines)
        val sung = hearing.hear(language, readings, align?.let { plan -> { heard -> plan(heard, language) } }, first)
        if (sung == null && hearing.missesModel) singingModel.fetchIfAllowed(hearing, offer = true)
        return sung
    }

    private suspend fun captureOnce(
        hearing: OverlappingSingingHearing,
        lines: List<String>,
        first: (suspend (Sung) -> Boolean)?,
    ): RecordedSinging? {
        val captured = hearing.capture(singingLanguage(lines), first)
        if (captured == null && hearing.missesModel) singingModel.fetchIfAllowed(hearing, offer = true)
        return captured
    }

    /** Whether [song] still plays as it did by [before], with the same words. */
    private fun stillPlays(song: MusicMetadata, lines: List<LyricLine>, before: Following): Boolean {
        return uiState.lyricsFor == song && foundLines() == lines && samePlayback(before, uiState.following)
    }

    /** A sheet can follow another app's clock, but doesn't take readings from a new session until reopened. */
    private fun bindReadingPlayback(song: MusicMetadata, playing: Following): Boolean {
        // A title match can still follow another take for timing. Its sound does not belong to this sheet.
        if (song.recordingId != null && song.recordingId != playing.recording) return false
        val source = playing.appPackage to playing.session
        val previous = readingPlayback
        if (previous != null) return previous == source
        readingPlayback = source
        return true
    }

    /**
     * Whether singing's been found where the words are, [found] before or now, [shift] off. Till it is,
     * no voice heard where they're timed doubts them, so no line's shown sung; a voice heard there, even
     * with too few of its words made out to place them, says they're not timed into an intro after all,
     * as the speech model sometimes hears a while of singing as music alone. So does one [voiced] in
     * the while's first seconds, though the whole while is heard as music alone. A while it made out
     * nothing in at all, not even music, says nothing either way, so it leaves them as they are.
     */
    private fun foundSinging(found: Boolean, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long?, voiced: Boolean): Boolean {
        if (found) return true
        if (sung.words.isNotEmpty()) {
            val quiet = shift == null && !voiced && noVoice(sung, clock, shown)
            if (quiet) doubtTiming(true) else if (shift != null || voiceNearLine(sung, clock, shown)) doubtTiming(false)
        }
        return shift != null
    }

    /** Whether no voice was heard in [sung] by when the first lines [shown] in it should have been sung. */
    private fun noVoice(sung: Sung, clock: PlaybackClock, shown: List<LyricLine>): Boolean {
        val voiceAt = sung.voiceAtMs?.let { clock.positionAt(sung.startedAtMs + it) } ?: return true
        val sungBy = shown.filter { it.text.isNotBlank() && it.timeMs >= clock.positionAt(sung.startedAtMs) }.getOrNull(MainViewModel.SINGING_LINES - 1)?.timeMs
        return sungBy != null && voiceAt > sungBy
    }

    /** Whether the voice in [sung] is near a non-blank line in [shown] at or after the while starts, rather than inside a long instrumental break. */
    private fun voiceNearLine(sung: Sung, clock: PlaybackClock, shown: List<LyricLine>): Boolean {
        val start = clock.positionAt(sung.startedAtMs)
        val voiceAt = sung.voiceAtMs?.let { clock.positionAt(sung.startedAtMs + it) } ?: return false
        return shown.any { it.text.isNotBlank() && it.timeMs >= start && abs(it.timeMs - voiceAt) <= SungAlignment.MAX_SHIFT_MS }
    }

    /**
     * The lines heard in [sung] put where they're sung for this time only, the app's [clock] unsure:
     * it may be off as much as the words. Words timed for another take drift further off as it goes,
     * so it's heard on through the song. Lines heard but none told where, the first is [shift] off.
     * Heard [MainViewModel.WORDS_OFF_MS] off or more, it's the words that are off, not the clock, so what's heard
     * this time is kept, and they start where they're sung next time; still unsure, it isn't done.
     * That's a problem found too: a song is mostly picked up playing, the words opened after it started.
     * But in a music app, one while alone can be matched to the wrong lines, as a chorus heard seconds
     * from where it's sung, or a line the speech model hears over and over: words timed for another take
     * are off all through the song, so they're kept that far off only once a later while, [whole] or its
     * first seconds, is heard about as far off: the further off, the more they drift, as the take's pace
     * differs too. Till then they stay where they are, even after lines heard near. One found further off
     * than near lines are looked at moves them this time only: that's found only where by far the most
     * words heard agree, across the whole song, so it's likely right, but a chorus sung again may still be
     * timed differently there. A whole while found that far off is a problem only if the words stay
     * moved till they're left or Crosstune goes out of sight. Till another agrees, each is heard where
     * they're kept first: heard there, it puts them back, even if it fits where they're shown now too, as the next chorus may.
     */
    private fun placeThisTime(song: MusicMetadata, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long, whole: Boolean, corroborated: Boolean = false) {
        heardThisTime = true
        val kept = LyricsSync.adjust(foundLines(), syncPoints(), pace())
        // Moved far this time: heard where the words are kept, that move was wrong. The whole while's undone
        // again, as it's placed against the lines shown before its first seconds put them back.
        val keptShift = if (movedFar) SungAlignment.shiftMs(sung, clock::positionAt, kept) else null
        if (keptShift != null && abs(keptShift) < MainViewModel.WORDS_OFF_MS) {
            if (whole) {
                movedFar = false
                clearPending(song)
            }
            reporting.clearFarReport()
            farOffMs = null
            heardPoints = heardAt(sung, clock, kept, keptShift, syncPoints()).second
            showPoints(song)
            return
        }
        val (line, heard) = heardAt(sung, clock, shown, shift, shownPoints)
        // How far off the words as found are, by this while: the lines shown may be moved already.
        val offMs = shift + shown[line].timeMs - foundLines()[line].timeMs
        val fromMs = clock.positionAt(sung.startedAtMs)
        val toMs = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val current = PendingShift(offMs, minOf(fromMs, toMs), maxOf(fromMs, toMs))
        // Found by two whiles together, a second while already agrees.
        val agrees = corroborated || farOffMs?.let { abs(it - offMs) < agreeingMs(offMs) } == true ||
            pendingAgrees(current, whole)
        when {
            keeps(shift, agrees) -> return keepFarOff(song, heard)
            abs(shift) >= MainViewModel.WORDS_OFF_MS -> {
                // Remembered for the next while to agree with. Found by the far matcher alone, where by far the
                // most words heard agree, they're shown there this time; otherwise they stay where they are.
                if (whole) {
                    farOffMs = offMs
                    rememberPending(song, current)
                }
                if (abs(shift) <= SungAlignment.MAX_SHIFT_MS) return showWhereTimed()
                movedFar = true
                if (whole) reporting.reportFarIfLeftMoved(syncPoints())
            }
            // Near where they're shown, moved there this time by a while found far off: this one says so too,
            // even after its first seconds put them back for now, so the problem waits to be found again.
            whole -> heardNear(song, offMs)
        }
        heardPoints = heard
        showPoints(song)
    }

    /**
     * In a video as long as the recording the words are timed for, with nothing yet saying where they are, where they
     * stay is where they're timed: singing was heard, so they're shown sung there, not left dark till a second while
     * agrees with one heard far off (report 161).
     */
    private fun showWhereTimed() {
        if (shownPoints.isNotEmpty() || appFollowing()?.video != true || mayHaveIntro()) return
        // Said so, not by a point where they're timed: one would stay in the points a second while far off adds to.
        sungWhereTimed = true
        followAgain()
    }

    private fun mayKeepPending() = syncPoints().isEmpty() && !keptByHand() && !timedByHand()

    private fun heardNear(song: MusicMetadata, offMs: Long) {
        if (!movedFar) clearPending(song)
        farOffMs = offMs.takeIf { movedFar }
        if (movedFar) reporting.reportFarIfLeftMoved(syncPoints())
    }

    private fun pendingAgrees(current: PendingShift, whole: Boolean): Boolean {
        if (!whole || !mayKeepPending()) return false
        val previous = pendingBeforePlay ?: return false
        return current.toMs > current.fromMs && previous.separateFrom(current) &&
            abs(previous.offsetMs - current.offsetMs) < agreeingMs(current.offsetMs)
    }

    private fun rememberPending(song: MusicMetadata, pending: PendingShift) {
        if (mayKeepPending()) {
            pendingBeforePlay = null
            syncStore.rememberPending(song, foundLines(), pending)
        }
    }

    private fun clearPending(song: MusicMetadata) {
        pendingBeforePlay = null
        syncStore.clearPending(song)
    }

    /** The first line heard in [sung], [shift] off from the [lines] shown, and the points it puts them at, over [points]. Lines heard but none told where, the first is [shift] off. */
    private fun heardAt(sung: Sung, clock: PlaybackClock, lines: List<LyricLine>, shift: Long, points: List<SyncPoint>): Pair<Int, List<SyncPoint>> {
        val placed = SungAlignment.linesMs(sung, clock::positionAt, lines, shift).ifEmpty { mapOf(SungAlignment.firstSungFrom(lines, shift, clock.positionAt(sung.startedAtMs)) to null) }
        return placed.keys.first() to placed.entries.fold(points) { kept, (at, ms) -> LyricsSync.with(kept, SyncPoint(foundLines()[at].timeMs, ms ?: (lines[at].timeMs + shift))) }
    }

    /**
     * Whether a while heard [shift] from the lines shown, and [agrees] with the last one heard far off, keeps
     * them there for good. Near them, only once they were moved there this time by a while found far off.
     * Far from them, in a video, whose words are often seconds off, timed for the release without its intro,
     * one while says so, unless they were put in time by hand, which one while alone never undoes, or the
     * video is as long as the recording they're timed for: it has no intro they lack, so one while far off is
     * more likely a chorus heard as another (reports 161 and 162), and it takes a second to agree.
     */
    private fun keeps(shift: Long, agrees: Boolean) =
        if (abs(shift) < MainViewModel.WORDS_OFF_MS) movedFar && agrees else (mayHaveIntro() && !keptByHand()) || agrees

    /**
     * Whether a video plays that isn't as long as the recording the words are timed for, or with no telling: a longer
     * one may have more before the song than it, a shorter one may cut some of it, so where the words are isn't sure.
     */
    private fun mayHaveIntro(): Boolean {
        val app = appFollowing()?.takeIf { it.video } ?: return false
        return found()?.asLongAs(app.durationMs) != true
    }

    /** The lines [heard] far off kept so, as two whiles agree they are: the words are off, not the clock. The first time, that's a problem found, as those heard off with the clock sure are. */
    private fun keepFarOff(song: MusicMetadata, heard: List<SyncPoint>) {
        val first = syncPoints().isEmpty()
        farOffMs = null
        setSync(song, heard)
        if (first) reporting.problemFound(SongProblem.SUNG_OFF)
    }

    /**
     * How far apart two whiles may say words [offMs] off are and still agree: words timed for another take
     * drift further off through the song, the further off they are, as its pace differs too.
     */
    private fun agreeingMs(offMs: Long) = maxOf(MainViewModel.SUNG_OFF_MS, abs(offMs) / MainViewModel.WORDS_OFF_DRIFT)

    /**
     * The lines heard in [sung] put where they're sung for good, the app's [clock] sure; the [first]
     * heard far off is a problem found. Keep the timing once there's no more singing to hear.
     */
    private fun placeForGood(song: MusicMetadata, lines: List<LyricLine>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long, first: Boolean) {
        val wholeMs = shift.takeIf { abs(it) >= MainViewModel.SINGING_NUDGE_MS } ?: 0L
        placeSung(song, SungAlignment.linesMs(sung, clock::positionAt, shown, wholeMs))
        if (first && abs(shift) >= MainViewModel.SUNG_OFF_MS) reporting.problemFound(SongProblem.SUNG_OFF)
        val end = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val done = untilSung(LyricsSync.adjust(lines, shownPoints, pace()), clock, end) == null
        liningUp = !done
        if (done) sungStore.save(song, lines)
    }

    /**
     * Each line of the words [placed] where it was heard sung, by its index, as putting it in time by
     * hand would: the lines between stretch to fit, and those past the last go on at the pace they set.
     */
    private fun placeSung(song: MusicMetadata, placed: Map<Int, Long>) {
        val lines = foundLines()
        val shown = LyricsSync.adjust(lines, syncPoints(), pace())
        if (placed.none { (line, ms) -> ms != shown[line].timeMs }) return
        setSync(song, placed.entries.fold(syncPoints()) { kept, (line, ms) -> LyricsSync.with(kept, SyncPoint(lines[line].timeMs, ms)) })
    }

    /**
     * Forgets where lines were heard this time, as the app's clock is sure now, or it stopped. Not that singing was
     * heard where they're timed in a video as long as their recording: that's so wherever it's played from.
     */
    private fun forgetHeard() {
        val song = uiState.lyricsFor ?: return
        if (heardPoints.isEmpty()) return
        heardPoints = emptyList()
        movedFar = false
        reporting.clearFarReport()
        showPoints(song)
    }

    /**
     * Whether the app's [clock] plays on from where it was, or jumped: picked up, moved, or played
     * again after a pause from somewhere else. Said fresh as the song starts, it's sure; jumped
     * otherwise, it may be behind, so the singing is heard again.
     */
    fun noteClock(playing: Following) {
        val clock = playing.clock
        val at = now()
        val last = lastAppClock
        lastAppClock = clock
        val jumped = last != null && abs(clock.positionAt(at) - last.positionAt(at)) > MainViewModel.SAME_CLOCK_MS
        val starts = clock.playing && clock.positionMs <= MainViewModel.SURE_START_MS && at - clock.atMs <= MainViewModel.SURE_START_MS
        if (starts) {
            // Each time it's played again, the singing may be heard a few more times.
            if (!clockSure || jumped) resetPlayHearing(playing, clearGapTiming = true)
            clockSure = true
            // The play that ended may have left the words moved far by a while alone.
            reporting.reportFarIfStillMoved(movedFar, syncPoints())
            forgetHeard()
        } else if (last == null || jumped) {
            clockSure = false
            resetPlayHearing(playing, clearGapTiming = false)
        }
    }

    private fun resetPlayHearing(playing: Following, clearGapTiming: Boolean) {
        heardThisTime = false
        farOffMs = null
        singingTries = 0
        clearPlayGap(playing, clearGapTiming)
    }

    /**
     * Whether a music app on the phone plays the song, lined up with its words, or a video well into
     * its song with no hearing it could have, as every answer may be a part played again: the singing
     * is what's left to line it up by.
     */
    private fun playingLinedUp() = uiState.following?.let { it.app != null && it.clock.playing && (it.timingKnown || unheard || !songMayNotHaveStarted()) } == true

    private fun linedUpFollowing(): Following? = if (playingLinedUp()) uiState.following else null

    /**
     * Whether to [doubt] where the words are timed, with no singing heard there, so no line's shown sung till it's found.
     * Not once Shazam has placed the song in what the app plays, in a recording as long as the one the words are timed
     * for: then they're in time, and the speech model sometimes hears singing as music alone (Issue #689).
     */
    fun doubtTiming(doubt: Boolean) {
        val doubted = doubt && !placedByShazam()
        if (unheard == doubted) return
        unheard = doubted
        followAgain()
    }

    /** Whether Shazam put where the song is in what the app plays this time, in a recording as long as the one the words are timed for. */
    private fun placedByShazam() = wordsMs() != null && found()?.asLongAs(leadLengthMs()) == true

    /** [MainViewModel.untilSung] from where [clock] has the song now. */
    private fun untilSung(lines: List<LyricLine>, clock: PlaybackClock, after: Long?, straightOn: Boolean = false, putInTime: Boolean = true): Long? =
        MainViewModel.untilSung(lines, clock.positionAt(now()), clock.speed, after, straightOn, putInTime && clockSure)

    /** Stop a window waiting to hear or score an old position. Its silence scores belong to the sheet, not the clock. */
    fun stopInterruptedReadings(previous: Following?, current: Following?) {
        if (lyricsLearning.currentSheet == null || foundLines().isEmpty()) return
        val before = previous?.takeIf { it.clock.playing } ?: return
        if (samePlayback(before, current)) return
        singingJob?.cancel()
        singingJob = null
    }

    private fun samePlayback(before: Following, current: Following?): Boolean {
        if (current == null) return false
        val at = now()
        return before.session == current.session && before.appPackage == current.appPackage && before.recording == current.recording &&
            current.clock.playing && current.clock.speed == before.clock.speed &&
            abs(current.clock.positionAt(at) - before.clock.positionAt(at)) <= MainViewModel.STEADY_CLOCK_MS
    }

    companion object {
        /** How many recent whiles stay available for two-while corroboration across an intervening noisy stretch. */
        private const val CORROBORATION_WHILES = 2
    }
}

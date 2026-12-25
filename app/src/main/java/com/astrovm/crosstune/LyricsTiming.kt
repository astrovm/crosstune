package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.text.Normalizer
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Manages playback following for lyrics, Shazam listen-along, lead/gap/pace calibration, and hand sync. */
internal class LyricsTiming(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val playback: PlaybackSource?,
    private val listener: SongHearing,
    private val now: () -> Long,
    private val listenAlongPauseMs: Long,
    private val quietPauseMs: Long,
    private val mayCalibrate: () -> Boolean,
    private val syncStore: LyricsSyncStore,
    private val leadStore: LeadStore,
    private val gapStore: ShazamGapStore,
    private val savedLineSync: SavedLineSync,
    private val reporting: Reporting,
    private val playingNow: PlayingNow,
    private val unsungVoice: UnsungVoice,
    private val singingSync: SingingSync,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    private val foundLines: () -> List<LyricLine>,
    private val found: () -> LyricsFinder.Lyrics.Found?,
    private val ownTimes: () -> Boolean,
    private val wordsMs: () -> Long?,
    private val shownLines: (List<LyricLine>) -> List<LyricLine>,
    private val followingRadioLyrics: () -> Boolean,
    private val showLyricsFor: (MusicMetadata) -> Unit,
    private val remember: (Heard.Song) -> Unit
) {
    private var uiState by screen

    var syncPoints: List<SyncPoint> = emptyList()
        private set

    /**
     * How much of the song plays per ms of its words past the lines put in time: a recording sped up
     * or slowed, as uploads can be, plays its words that much sooner or later as it goes on.
     */
    var wordsPace = 1.0
        private set

    /**
     * How the words go on past the lines put in time: at [wordsPace], unless the video's own speed is
     * already taken off its clock ([leadSpeed]), which would count that speed twice.
     */
    val pace get() = if (leadSpeedTaken) 1.0 else wordsPace

    /** Whether the words shown were put in time by hand, rather than moved to the singing heard. */
    var timedByHand = false
        private set

    /** Whether the timing kept for the words shown was put in time by hand, this time or before; one while alone never undoes it. */
    var keptByHand = false
        private set

    private var followJob: Job? = null
    private var alongJob: Job? = null

    val activeAlongJob: Job? get() = alongJob

    /** Told when the app playing the song shown starts playing it, e.g. after a pause, so listening along wakes. */
    private val appPlaysAgain = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The last song Crosstune heard, so its words can follow on from where it was heard. */
    private var heardSong: MusicMetadata? = null

    /** Where [heardSong] is, as far as hearing it can tell, kept steady against what one hearing gets wrong. */
    private var heardClock: PlaybackClock? = null

    /** The recording Shazam matched [heardClock] to, and the gap moved it by, so a gap learnt later moves it too. */
    private var heardMatch: String? = null
    private var heardGapMs = 0L

    /** One recording length heard from Shazam, paired with the recording it matched so a later hearing past it can drop it. */
    private data class HeardLength(val matchId: String?, val lengthMs: Long)

    /**
     * How long the recording [heardClock] follows may be, as each hearing of the song since it was first heard said: Shazam
     * may name a short edit and then the album take, and either may be what plays.
     */
    private var heardLengths: Set<HeardLength> = emptySet()

    /**
     * How many listens in a row named nothing, since the song shown was last heard, or listening along started. One, as a
     * quiet bridge or talk over the song gives, stops [heardClock], but the song may still be playing; two say it stopped.
     */
    private var emptyListens = 0

    /** What put [heardClock] where it is, which says how far to trust it. */
    private var heardBy = HeardBy.HEARING

    /** A place heard far from where the words are, held until a second hearing agrees with it. */
    private var unconfirmed: PlaybackClock? = null

    /** When the song was last heard, so a hearing long ago isn't held against an app's say. */
    private var heardAtMs = 0L

    /** Where the app playing the song says it is, before taking off how far its video is ahead. */
    var appFollowing: Following? = null
        private set

    /** The name of the app last seen playing the song shown, kept once it stops or goes on, which is often when a report goes. */
    var playedIn: String? = null
        private set

    /** The package and the speed of the app [playedIn] names, kept the same way: a report about timing says which player and how fast. */
    var playedPackage: String? = null
        private set
    private var playedSpeed: Float? = null

    // Players can omit the length briefly when buffering. Keep their last positive answer for this play.
    var playerLengthMs: Long? = null
        private set

    /** How far the video an app plays is ahead of its song, as last heard; null until it's been heard. */
    var appLeadMs: Long? = null
        private set

    /**
     * How far the video is ahead by the last hearing alone, while hearings don't agree on it yet: the
     * words follow from there meanwhile, rather than stand still, but it's never kept.
     */
    private var guessedLeadMs: Long? = null

    /** Where in what the app plays how far it's ahead was taken: a video may go a little slower or faster than the song, as an old transfer does, so it's only that far ahead there. */
    private var leadFromMs = 0L

    /** How fast each hearing of the video said it goes, wherever it said it is: a part played again is heard elsewhere, but at this speed. */
    private val leadSpeeds = mutableListOf<Float>()

    /** The recording Shazam matched the hearings [appLeadMs] was learnt from to, this time. */
    private var leadMatch: String? = null

    /**
     * How long the recording Shazam placed the song in to learn [appLeadMs] was: as long as the one the words are timed
     * for, the song was placed in them. Kept with the lead, so a lead kept from an earlier play says it too.
     */
    var leadLengthMs: Long? = null
        private set

    /**
     * The app the words follow, by its package, and the recording it last named: when it goes on to another of the
     * song, another video of it or another app, how far the last one was ahead says nothing of this one (Issue #1392).
     */
    private data class LeadPlay(val app: String?, val recording: String?, val session: Int)
    private var leadPlay: LeadPlay? = null

    private data class StreamLead(val song: MusicMetadata, val play: LeadPlay, val leadMs: Long)
    private val streamLeadState = MutableStateFlow<StreamLead?>(null)
    val streamLead: Flow<Any?> = streamLeadState

    /**
     * Shazam's gap for the recording it [match]ed, as it was before the words were put in time by hand
     * by moving it, and the music apps' [leads] then, so Reset puts them all back; and the line that moved it.
     */
    private data class HandGap(val match: String, val gapMs: Long?, val leads: List<HandLead>, val lineMs: Long)

    /** How far [app] was ahead, [ms], before the words were moved by hand in it; [here] till it goes on to another play of the song. */
    private data class HandLead(val app: Following, val ms: Long, val here: Boolean = true)
    private var handGap: HandGap? = null

    val hasHandGap: Boolean get() = handGap != null

    private var leadTiming = LeadTiming()
    private var gapTiming = LeadTiming()

    /** The recording Shazam matched the hearings [gapTiming] holds to, as each has a gap of its own. */
    private var gapMatch: String? = null

    /** Shazam gap in the player-lag range waiting for singing alignment to arbitrate. */
    private var pendingGap: PendingGap? = null

    /** Most recent singing shift measured against the raw player clock in this play. */
    private var singingShiftMs: Long? = null
    private var autoCalibrating = false
    private var calibrationAttempted = false

    /**
     * The song whose lining up by itself was stopped as the app played it no more, as for an ad. That isn't giving up: while the
     * song stays open, its words aren't taken as off, and it starts again once the song plays.
     */
    private var liningCutShort: MusicMetadata? = null

    /**
     * Whether Shazam hears what a music app plays, though it says where it is: to tell how far off the
     * words are ([leading]), or, timed for it, to learn Shazam's own gap to them.
     */
    private val lining get() = leading || appFollowing?.let { !it.video && it.clock.playing && learnsGap(it) } == true

    /**
     * Whether Shazam hears how far off the words are now, which the singing waits for; while it only
     * learns its own gap, which says nothing of where they're sung, both hear the same sound at once.
     */
    val shazamLeads get() = leading && alongJob?.isActive == true

    /** Whether a music app plays a release the words aren't timed for, and how far off they are isn't known yet. */
    private val leading get() = appFollowing?.let { !it.video && it.clock.playing && needsLead(it) && appLeadMs == null } == true

    private val playerSpeed get() = appFollowing?.clock?.speed ?: 1f

    private val waitingStream get() = appFollowing?.takeIf { it.streamClock && appLeadMs == null }

    val waitingForStream get() = waitingStream != null

    /** The lines put in time: where they were heard this time, with the app's clock unsure, or else as kept. */
    private val shownPoints get() = singingSync.heardPoints.ifEmpty { syncPoints }

    fun isHeard(song: MusicMetadata) = heardSong?.let { sameSong(it, song) } == true

    fun clearHeard() {
        heardSong = null
        hear(null)
    }

    fun clearHeardSong() {
        heardSong = null
    }

    fun onSongHeard(heard: Heard.Song) {
        heardSong = heard.metadata
        // Its words aren't found yet, so the gap for them moves it once they are.
        hear(heard.clock, heard.matchId, lengths = setOfNotNull(heardLengthOf(heard)))
        heardAtMs = now()
    }

    fun resetSession() {
        stopFollowing()
        syncPoints = emptyList()
        wordsPace = 1.0
        keptByHand = false
        handGap = null
    }

    fun useFoundTiming(song: MusicMetadata, lines: List<LyricLine>) {
        val own = ownTimes()
        syncStore.pending(song, lines)
        syncPoints = syncStore.load(song, lines, own)
        wordsPace = syncStore.pace(song, lines, own)
        keptByHand = syncStore.byHand(song, lines, own)
    }

    fun applyKeptTiming(song: MusicMetadata, lines: List<LyricLine>, kept: KeptWords) {
        syncStore.pending(song, lines)
        syncPoints = kept.syncPoints
        wordsPace = kept.pace
        keptByHand = syncStore.byHand(song, lines, ownTimes())
    }

    fun onLeaveWords() {
        timedByHand = false
    }

    /**
     * Where [song] is, as Crosstune last heard it, when that's the song it heard. Not past the end of what the phone
     * plays and of the words too: that place is in a longer recording of the song than both, and the words followed
     * there would light a line minutes off till it's heard again (report 162). Past the end of a radio edit only, it's
     * in the longer recording the words are timed for, where they are.
     */
    private fun heardFollowing(song: MusicMetadata): Following? =
        heardClock?.takeIf { heardSong?.let { sameSong(it, song) } == true && !pastWhatPlays(it) }?.let { Following(it, app = null, canSeek = false) }

    /**
     * Keeps the microphone listening along with the words: every little while it asks what's
     * playing nearby and how far into it, so a pause, a skip or the next song is followed. Only
     * while the words are on screen and Crosstune is in sight.
     */
    fun listenAlong() {
        if (alongJob?.isActive == true) return
        uiState = uiState.copy(listeningAlong = true)
        listeningAlong()
        // Being lined up by ear, the words aren't offered to put in time by hand meanwhile.
        uiState.lyricsFor?.let { uiState = uiState.copy(lyricsOffTake = timedForAnother(it)) }
    }

    /**
     * Hears what plays, to keep the words in time: what a music app plays through its own sound first, as
     * does what an app with no song named plays, else the microphone; [quietly], never the microphone.
     */
    private suspend fun hearAlong(quietly: Boolean) =
        if (lining || playingNow.alongByPhone) listener.listenToPlaying(byMicrophone = !quietly) else listener.listen()

    private fun listeningAlong() = scope.launchKept({ alongJob = it }) {
        playingNow.byEarLetsGo()
        // One listen that named nothing before it rested, out of sight, isn't in a row with the ones now. Two said the
        // music stopped, and still do.
        if (emptyListens < 2) emptyListens = 0
        var quiet = 0
        var calibrationTries = 0
        var version: HeardVersion? = null
        while (isActive) {
            // A video's long intro isn't the song: what's heard there, before the song may have started, is no try.
            if (autoCalibrating && !songMayNotHaveStarted() && calibrationTries++ >= 5) {
                stopListeningAlong()
                return@launchKept
            }
            // Only to learn Shazam's gap, nobody asked to listen, so never with the microphone.
            val quietly = autoCalibrating && appFollowing?.let(::learnsGap) == true
            // Shazam measures against wall time, so its speed already includes the player's rate.
            // Keep that rate and stream clock before capture: the player can change or pause while Shazam answers.
            val capturedSpeed = playerSpeed
            val capturedClock = appFollowing?.clock
            // Radio lyrics already listen. Use that answer if it is still for the current queue claim.
            val radio = playingNow.confirmedRadioQueue()?.takeIf { followingRadioLyrics() && playingNow.mayUseMicrophone() }
            val started = now()
            val heard = hearAlong(quietly)
            checkRadioQueueFromLyrics(radio, heard)
            val previous = version
            version = null
            when (heard) {
                is Heard.Song -> {
                    quiet = 0
                    version = heardAlong(heard, capturedSpeed, capturedClock, previous)
                    delay(heardSongPauseMs(started))
                }
                // Nothing heard, the music has most likely stopped, so the words stop where they are,
                // and the microphone rests, longer each time, until the app playing it plays again.
                Heard.Nothing -> {
                    heardNothingAlong()
                    val rest = quietPauseMs * (1L shl minOf(quiet, MainViewModel.QUIET_PAUSE_DOUBLINGS))
                    quiet++
                    withTimeoutOrNull(rest) { appPlaysAgain.first() }
                }
                // What played a while ago is no use to keep in time with now, so it isn't sent later.
                is Heard.Unsent -> {
                    missedAlong()
                    delay(listenAlongPauseMs * 2)
                }
                is Heard.Failed -> {
                    // Without the microphone there's nothing to listen with; anything else, e.g. the
                    // network or Shazam being busy, is tried again in a while.
                    if (heard.error == AppError.MICROPHONE) {
                        stopListeningAlong()
                        if (!quietly) uiState = uiState.copy(error = AppError.MICROPHONE, canRetry = false)
                        return@launchKept
                    }
                    missedAlong()
                    delay(listenAlongPauseMs * 2)
                }
            }
        }
    }

    /** Pause after a song is heard while listening along: paced tightly while auto-calibrating. */
    private fun heardSongPauseMs(startedAtMs: Long): Long = if (autoCalibrating) {
        minOf(listenAlongPauseMs, (CALIBRATION_STEP_MS - (now() - startedAtMs)).coerceAtLeast(0L))
    } else {
        listenAlongPauseMs
    }

    /**
     * Nothing heard: the words stop where they are. Only a second listen in a row that names nothing says the song
     * stopped, as far as another version of it heard next goes ([emptyListens]).
     */
    private fun heardNothingAlong() {
        emptyListens = if (heardClock?.playing == true) 1 else emptyListens + 1
        heardClock?.takeIf { it.playing }?.let { clock ->
            putHeard(clock.copy(positionMs = clock.positionAt(now()), atMs = now(), playing = false), HeardBy.EMPTY_LISTEN)
            keepInTime()
        }
    }

    /**
     * A listen that heard nothing of the song, as it failed or couldn't be sent: what played meanwhile isn't known, so
     * after one that named nothing, it's as good as a second.
     */
    private fun missedAlong() {
        emptyListens++
    }

    private fun checkRadioQueueFromLyrics(radio: PlayingNow.QueueCheck?, heard: Heard) {
        if (radio?.isDueAt(now()) == true) playingNow.checkQueueHearing(radio, heard)
    }

    // A player can give the same song two titles separated by a dash. A hearing that uses
    // the second half for a take instead ("Song - Night Remix") needs the same check as "Song (Night Remix)".
    private fun sameHeardTake(song: MusicMetadata, shown: MusicMetadata): Boolean =
        sameSong(song, shown) && (song.title == shown.title || Takes.takesInTags(song.title) == Takes.takesInTags(shown.title))

    /**
     * The song heard: the one shown keeps in time with it; another one takes over the words, once
     * the one shown was heard playing, as the next song. A song picked to read stays.
     */
    private fun heardAlong(hearing: Heard.Song, playerSpeed: Float, capturedClock: PlaybackClock?, previous: HeardVersion?): HeardVersion? {
        TimingLog.note("fingerprint ${hearing.offsetMs} at ${hearing.startedAtMs} match ${hearing.matchId} received ${now()} speed ${hearing.speed} length ${hearing.metadata.lengthMs} app ${appFollowing?.clock} video ${appFollowing?.video} duration ${appFollowing?.durationMs} lead $appLeadMs guessed $guessedLeadMs")
        val song = hearing.metadata
        val shown = uiState.lyricsFor ?: return null
        dropContradictedLength(hearing, shown)
        // A longer take can add just a guest and still pass sameSong. Don't learn its place as a seek in the original.
        val same = sameHeardTake(song, shown)
        val guest = same && anotherGuestTake(song, shown)
        if (same && !guest) {
            emptyListens = 0
        } else {
            if (!mayChangeSong(shown)) return null
            heldFor(hearing, shown, guest)?.let { held ->
                return listenForVersion(held, hearing, previous, guest)
            }
        }
        followHearing(hearing, shown, playerSpeed, capturedClock, guest)
        return null
    }

    private fun listenForVersion(held: PlaybackClock, hearing: Heard.Song, previous: HeardVersion?, guest: Boolean): HeardVersion? {
        val at = now()
        val version = hearing.clock?.takeIf { abs(it.positionAt(at) - held.positionAt(at)) > MainViewModel.SAME_RECORDING_MS }
            ?.let { HeardVersion(hearing, it, previous) }
        if (version != null && version.confirmed(guest)) {
            changeHeardSong(hearing)
            return null
        }
        // Stopped by a listen that named nothing, the old recording went on by a guess.
        putHeard(held, if (held !== heardClock) HeardBy.GUESS else heardBy)
        keepInTime()
        return version
    }

    private fun followHearing(hearing: Heard.Song, shown: MusicMetadata, playerSpeed: Float, capturedClock: PlaybackClock?, guest: Boolean) {
        val song = hearing.metadata
        noteHeardSpeed(shown, hearing, playerSpeed)
        appFollowing?.takeIf(::learnsGap)?.let { learnGap(it, shown, hearing, playerSpeed) }
        appFollowing?.let { learnPace(it, shown, hearing, playerSpeed) }
        val gap = if (sameHeardTake(song, shown)) gapOf(hearing) else 0L
        val heard = hearing.copy(offsetMs = hearing.offsetMs?.plus(gap))
        val kept = keepsHeardRecording(heard, hearing, shown, guest)
        if (!kept && followHeardSong(heard, hearing, song, shown, gap)) return
        learnLead(shown, hearing, heard, capturedClock)
        if (!kept) guessHeardLead(song, shown, heard)
        keepInTime()
    }

    /** Another name can take over only after this song was heard and its app no longer says it plays. */
    private fun mayChangeSong(shown: MusicMetadata): Boolean {
        if (followingRadioLyrics() && uiState.playingUnnamed?.confirmedQueueSong != null) return false
        return heardSong?.let { sameSong(it, shown) } == true && appFollowing?.clock?.playing != true
    }

    /**
     * Where [shown] still plays, when [hearing] names another version of it, a remix or a live take, while [shown] should
     * still be playing. Wait for agreement before changing the words (Issues #1525 and #1574). A recording
     * that shares the singing can match well into the song. Taken as the next song, the words would load again and an
     * open menu close. [shown] should still be playing unless the version started once it was over ([stillPlays]), or two
     * listens in a row named nothing ([playingOn]). Without its length, nothing says it still plays, so the version takes
     * over, as before. One heard right where [shown] is is the same recording, which [keepsHeardRecording] keeps in time
     * with.
     */
    private fun heldFor(hearing: Heard.Song, shown: MusicMetadata, guest: Boolean): PlaybackClock? {
        val song = hearing.metadata
        val clock = playingOn() ?: return null
        if (!guest && !versionOf(song, shown)) return null
        if (!stillPlays(clock, startOf(hearing))) return null
        return clock.takeUnless { hearing.clock?.let { at -> sameRecordingThere(song, shown, at, clock) } == true }
    }

    /**
     * Where the song last heard is now, playing: where it was heard to be. Stopped by one listen that named nothing, it may
     * have played on through it, so it's put on from there by one listen at most. Paused after it, it didn't play on, and
     * putting it on by all that time would light lines before they're sung. Two such listens in a row say it stopped, as
     * does the music app stopping it.
     */
    private fun playingOn(): PlaybackClock? {
        val heard = heardClock ?: return null
        if (heard.playing) return heard
        if (heardBy != HeardBy.EMPTY_LISTEN || emptyListens > 1) return null
        val ranOn = heard.copy(playing = true).positionAt(heard.atMs + minOf(now() - heard.atMs, ONE_LISTEN_MS))
        return PlaybackClock(ranOn, now(), heard.speed)
    }

    /** When what [hearing] heard started playing, by where in it it was heard, or now, with no place heard. */
    private fun startOf(hearing: Heard.Song): Long = hearing.clock?.let { it.atMs - (it.positionMs / it.speed).toLong() } ?: now()

    /**
     * Whether the song shown still plays, for a version of it that [started] then. [clock], where it is, and a far hearing
     * not yet believed ([unconfirmed]), as after a seek, which may be right, are each a place it may be. One of them has to
     * be inside the longest length it was heard to have, and neither may say it was over, by any of those lengths, when
     * the version started. A place and a length are each a moment off, so a version that started a few seconds before an
     * end started once it was over.
     */
    private fun stillPlays(clock: PlaybackClock, started: Long): Boolean {
        val length = heardLengths.maxOfOrNull(HeardLength::lengthMs) ?: return false
        val places = listOfNotNull(clock, unconfirmed)
        return places.any { it.positionAt(now()) < length } && places.none { at -> heardLengths.any { at.positionAt(started) >= it.lengthMs - END_SLACK_MS } }
    }

    /**
     * Whether [song] is a version of [shown]: one name once what each adds after it goes, "Song (Night Remix)" for
     * "Song", by one of its artists. One of the same name by someone else may be another song, as one playing in the
     * room. A remix, though, can credit just the remixer. Two parts are two songs. Two recordings the music app tells
     * apart, as a single and its album take, aren't: the app says it went on to the other.
     */
    private fun versionOf(song: MusicMetadata, shown: MusicMetadata): Boolean {
        if (song.recordingId != null && shown.recordingId != null) return false
        if (partsOf(song.title) != partsOf(shown.title)) return false
        if (SongNames.releasesOfOneSong(song, shown)) return true
        val remix = Takes.Take.REMIX in Takes.takesInTags(song.title) || mixedBy(song)
        return remix && SongNames.same(SongNames.bareTitle(song.title), SongNames.bareTitle(shown.title))
    }

    /**
     * Whether [song]'s tag is a mix it names as its own artist's, "Song (DJ Moth Extended Mix)" by DJ Moth, which says it's
     * a remix without the word. "Song (Extended Mix)" by someone else says nothing of whose song it is.
     */
    private fun mixedBy(song: MusicMetadata): Boolean {
        val tags = SongNames.wordList(song.title).drop(SongNames.wordList(SongNames.bareTitle(song.title)).size)
        if (tags.lastOrNull() != MIX) return false
        val label = tags.dropLast(1)
        return SongNames.artistNames(song.artist).map(SongNames::wordList).any { name -> name.isNotEmpty() && name in label.windowed(name.size) }
    }

    private fun anotherGuestTake(song: MusicMetadata, shown: MusicMetadata): Boolean {
        if (song.title == shown.title) return false
        val length = song.lengthMs ?: return false
        if (heardLengths.isEmpty() || heardLengths.any { abs(length - it.lengthMs) <= ExactMatcher.SAME_LENGTH_MS }) return false
        return SongNames.withoutFeaturing(song.title) != song.title || SongNames.withoutFeaturing(shown.title) != shown.title
    }

    /**
     * The parts of a song that [title]'s tags name, by number, in any language: "2" in "Song (Part 2)", "Song (Parte 2)" or
     * "Song (パート２)". A year, as in "Song (2019 Remaster)", is no part. After "part" or "pt", any word names one, "two" in
     * "Song (Part Two)" or "ii" in "Song (Pt. II)". Only tags are read, so "Spare Part (Night Remix)" names none.
     */
    private fun partsOf(title: String): Set<String> {
        // Full-width digits, as Japanese titles write them, are the digits.
        val name = Normalizer.normalize(title, Normalizer.Form.NFKC)
        val tags = SongNames.wordList(name).drop(SongNames.wordList(SongNames.bareTitle(name)).size)
        // The size of a record names a version, as in "12 Inch Remix", never a part of the song.
        val numbers = tags.filterIndexed { index, word ->
            word.length < YEAR_DIGITS && word.all(Char::isDigit) && tags.getOrNull(index + 1) !in RECORD_UNITS
        }
        val named = tags.zipWithNext().filter { (word, _) -> word in PART_WORDS }.map { it.second }
        return (numbers + named).toSet()
    }

    private fun noteHeardSpeed(shown: MusicMetadata, hearing: Heard.Song, playerSpeed: Float) {
        if (hearing.clock != null) {
            heardAtMs = now()
            val pacedBefore = pace
            leadSpeeds += hearing.speed / playerSpeed
            if (pace != pacedBefore) showPoints(shown)
        }
    }

    private fun learnLead(shown: MusicMetadata, hearing: Heard.Song, heard: Heard.Song, capturedClock: PlaybackClock?) {
        appFollowing?.takeIf { needsLead(it, shownPoints) }?.let { app ->
            // A chorus heard as its repeat must pass the same check as the hearing it would replace.
            if (app.streamClock && unconfirmed != null) return
            heard.clock?.let { clock -> heardLead(app, clock, capturedClock) }?.let { lead ->
                appLeadMs = lead
                leadFromMs = app.clock.positionAt(now())
                leadMatch = hearing.matchId
                leadLengthMs = validLengthMs(hearing)
                rememberStreamLead(shown, app, lead)
                TimingLog.note("lead $lead from hearing at ${hearing.offsetMs}")
                keepLead(shown, app, lead)
                if (autoCalibrating) stopListeningAlong()
                // Where the song is now known, a doubt from music alone heard where the words are timed may go.
                singingSync.doubtTiming(singingSync.unheard)
            }
        }
    }

    /**
     * A stream can have been playing for hours when a song starts. Use its clock only to follow
     * movement from where the song was heard. That offset belongs to this play alone.
     */
    private fun heardLead(app: Following, clock: PlaybackClock, captured: PlaybackClock?): Long? =
        if (app.streamClock) streamOffset(app, clock, captured) else leadTiming.heard(app.clock, clock, extraIn(app))

    /** How far on [app]'s stream was when the song was where [clock] heard it. */
    private fun streamOffset(app: Following, clock: PlaybackClock, captured: PlaybackClock?): Long {
        // The stream's clock as the hearing began keeps a pause and resume while Shazam answered exact.
        val stream = captured?.takeIf { it.playing } ?: app.clock
        val at = if (stream.playing) clock.atMs else stream.atMs
        return stream.positionAt(at) - clock.positionAt(at)
    }

    /**
     * Heard by another name of the song right where the song shown is, well into it, it's the same
     * recording on another release, as Shazam sometimes names it, not the next song, which starts over.
     * Another song heard there is still another song, e.g. one the phone plays, the room's named first.
     */
    private fun keepsHeardRecording(heard: Heard.Song, hearing: Heard.Song, shown: MusicMetadata, guest: Boolean): Boolean {
        val clock = playingOn()
        val at = heard.clock
        if (at == null || clock == null || !sameRecordingThere(heard.metadata, shown, at, clock)) return false
        // Stopped by a listen that named nothing, it's put where it's heard.
        putHeard(steadied(heardClock, at))
        // The clock may follow this release now, so the song may be over once this release is. A take that adds a guest at
        // another length only starts the same: its length would let it pass as the song shown, and two hearings of it
        // further on move the words there.
        if (!guest) heardLengths = heardLengths + listOfNotNull(heardLengthOf(hearing))
        return true
    }

    private fun sameRecordingThere(song: MusicMetadata, shown: MusicMetadata, at: PlaybackClock, clock: PlaybackClock): Boolean {
        if (!clock.playing || heardSong?.let { sameSong(it, shown) } != true || !SongNames.releasesOfOneSong(song, shown)) return false
        return MainViewModel.sameRecordingPlace(clock.positionAt(now()), at.positionAt(now()))
    }

    /** Whether this hearing needs no further clock update. */
    private fun followHeardSong(heard: Heard.Song, hearing: Heard.Song, song: MusicMetadata, shown: MusicMetadata, gap: Long): Boolean {
        if (!sameHeardTake(song, shown)) {
            changeHeardSong(heard)
            return true
        }
        if (heardSong?.let { sameSong(it, song) } != true) {
            heardSong = song
            hear(heard.clock, hearing.matchId, gap, setOfNotNull(heardLengthOf(hearing)))
            unconfirmed = null
        } else {
            // Heard with no place in it, it stays where it was, and goes on as a first hearing with no place does.
            heard.clock?.let { hear(steadied(heardClock, it), hearing.matchId, gap, heardLengths + listOfNotNull(heardLengthOf(hearing))) }
        }
        return false
    }

    private fun changeHeardSong(heard: Heard.Song) {
        heardSong = heard.metadata
        hear(heard.clock, heard.matchId, lengths = setOfNotNull(heardLengthOf(heard)))
        unconfirmed = null
        remember(heard)
        showLyricsFor(heard.metadata)
    }

    private fun guessHeardLead(song: MusicMetadata, shown: MusicMetadata, heard: Heard.Song) {
        // A part played again is heard as its other time, again and again, so where the song is steadies on
        // that: with nothing to go by yet, the first answer the video could have is taken as soon as it's heard.
        appFollowing?.takeIf { mayGuessLead(it) && guessedLeadMs == null && sameSong(song, shown) }?.let { guessLead(it, heard.clock) }
    }

    /** Whether the video playing may still be before its song: it isn't yet as far in as it's longer than the song. */
    fun songMayNotHaveStarted(): Boolean {
        val app = appFollowing?.takeIf { it.video } ?: return false
        val extra = extraIn(app) ?: return false
        return app.clock.positionAt(now()) < extra
    }

    /** How much longer what [app] plays is than what the words are timed for, when both are known. */
    private fun extraIn(app: Following) = app.durationMs?.let { playing -> found()?.lengthMs?.let { playing - it } }

    /**
     * Whether [app] plays the very release the words are timed for, as long, so where it is is where
     * they are: what's heard then tells how far Shazam's place is from theirs, once for the song.
     */
    private fun learnsGap(app: Following): Boolean {
        if (app.streamClock || appLeadMs != null || pendingGap != null) return false
        val words = wordsMs() ?: return false
        return !app.video && app.durationMs != null && found()?.timedFor(app.durationMs) == true && syncPoints.isEmpty() &&
            uiState.lyricsFor?.let { !gapStore.knows(it, words) } == true
    }

    private fun learnGap(app: Following, shown: MusicMetadata, heard: Heard.Song, playerSpeed: Float) {
        if (abs(heard.speed / playerSpeed - 1f) >= MainViewModel.MIN_SKEW) return
        val match = heard.matchId ?: return
        val words = wordsMs() ?: return
        if (match != gapMatch) {
            gapMatch = match
            gapTiming = LeadTiming()
        }
        val gap = heard.clock?.let { gapTiming.heard(app.clock, it, -MainViewModel.MAX_GAP_MS..MainViewModel.MAX_GAP_MS) } ?: return
        when (val decision = GapArbitrator.decide(gap, singingShiftMs)) {
            is GapArbitration.Save -> {
                gapStore.save(shown, words, match, decision.gapMs)
                TimingLog.note("gap ${decision.gapMs} to match $match")
            }
            GapArbitration.Hold -> {
                pendingGap = PendingGap(words, match, gap)
                TimingLog.note("gap $gap to match $match held for singing")
            }
            is GapArbitration.PlayerLag -> TimingLog.note("gap $gap matches singing $singingShiftMs, player lag")
            GapArbitration.Discard -> TimingLog.note("gap $gap discarded against singing $singingShiftMs")
        }
        if (autoCalibrating) stopListeningAlong()
    }

    /** Adjusts the current play's clock via [leadTaken] for transient player lag without persisting to [LeadStore]. */
    private fun applyPlayerLag(app: Following, lagMs: Long): Following {
        appLeadMs = lagMs
        leadFromMs = app.clock.positionAt(now())
        // Transient player lag on a normal-speed recording must not activate leadSpeed scaling.
        leadSpeeds.clear()
        val placed = inSong(app.copy(timingKnown = true))
        uiState = uiState.copy(following = placed)
        return placed
    }

    /**
     * Records [shift] measured by singing against raw [foundLines] on the raw player clock and arbitrates
     * any held [pendingGap]. Returns the transient player lag and updated [Following] when [appLeadMs] changed, else null.
     */
    fun arbitrateSingingShift(song: MusicMetadata, shift: Long, playing: Following): Pair<Long, Following>? {
        if (appLeadMs != null || shownPoints.isNotEmpty()) return null
        singingShiftMs = shift
        val pending = pendingGap ?: return null
        pendingGap = null
        return when (val decision = GapArbitrator.decide(pending.gapMs, shift)) {
            is GapArbitration.Save -> {
                gapStore.save(song, pending.wordsMs, pending.match, decision.gapMs)
                TimingLog.note("gap ${decision.gapMs} to match ${pending.match} confirmed by singing $shift")
                null
            }
            is GapArbitration.PlayerLag -> {
                TimingLog.note("player lag ${decision.lagMs} confirmed by singing $shift")
                decision.lagMs to applyPlayerLag(playing, decision.lagMs)
            }
            else -> {
                TimingLog.note("gap ${pending.gapMs} discarded by singing $shift")
                null
            }
        }
    }

    /** Clears transient gap-arbitration state when playback restarts or seeks, and resets [gapTiming] on restarts. */
    fun clearPlayGap(playing: Following, clearGapTiming: Boolean) {
        pendingGap = null
        singingShiftMs = null
        if (!needsLead(playing)) appLeadMs = null
        if (clearGapTiming) {
            gapTiming = LeadTiming()
            gapMatch = null
        }
    }

    private data class PendingGap(val wordsMs: Long, val match: String, val gapMs: Long)

    /**
     * How fast [app] plays [shown] against how its words are timed, by the middle heard speed of the
     * recording Shazam matched: words timed for a release play that much sooner or later as it goes
     * on. Words that say they're timed for one as long as this keep its pace.
     */
    private fun learnPace(app: Following, shown: MusicMetadata, heard: Heard.Song, playerSpeed: Float) {
        // Words found with no timing are timed by ear, by the clock of what plays: there's no release they're timed for to pace.
        val lines = foundLines()
        if (heard.clock == null || !sameSong(heard.metadata, shown) || lines.isEmpty()) return
        if (found()?.asLongAs(app.recordingDuration(shown)) == true) return
        val speed = medianSpeed()
        val heardPace = if (abs(speed - 1) >= MainViewModel.MIN_SKEW) 1.0 / speed else 1.0
        if (heardPace == wordsPace) return
        wordsPace = heardPace
        TimingLog.note("pace $heardPace from speed ${heard.speed} player speed $playerSpeed median $speed")
        syncStore.save(shown, lines, withGuess(syncPoints), heardPace, keptByHand, ownTimes())
        showPoints(shown)
    }

    /** How far the words are from Shazam's place in [heard], as learnt for the recording it matched. */
    private fun gapOf(heard: Heard.Song): Long = heard.matchId?.let { match -> wordsMs()?.let { gapStore.load(it, match) } } ?: 0L

    /** The length [hearing] reports, when its own place in the matched recording isn't already past it. */
    private fun validLengthMs(hearing: Heard.Song): Long? =
        hearing.metadata.lengthMs?.takeIf { hearing.offsetMs == null || hearing.offsetMs < it }

    private fun heardLengthOf(hearing: Heard.Song): HeardLength? =
        validLengthMs(hearing)?.let { HeardLength(hearing.matchId, it) }

    /**
     * Drops any earlier length kept for [hearing]'s matched recording once [hearing] itself is heard at or past it:
     * Shazam's Apple Music link can name a shorter edit than the recording [Heard.Song.matchId] matched (Issue #722).
     */
    private fun dropContradictedLength(hearing: Heard.Song, shown: MusicMetadata) {
        val match = hearing.matchId ?: return
        val offset = hearing.offsetMs ?: return
        heardLengths = heardLengths.filterNotTo(mutableSetOf()) { it.matchId == match && it.lengthMs <= offset }
        val leadLength = leadLengthMs ?: return
        if (leadMatch != match || leadLength > offset) return
        leadLengthMs = null
        appFollowing?.let { app -> appLeadMs?.let { keepLead(shown, app, it) } }
    }

    /** Where the song is heard to be, by Shazam's place in the recording it matched, [match], moved by [gapMs]. */
    private fun hear(clock: PlaybackClock?, match: String? = null, gapMs: Long = 0L, lengths: Set<HeardLength> = emptySet()) {
        putHeard(clock)
        heardMatch = match
        heardGapMs = gapMs
        heardLengths = lengths
    }

    /** [heardClock] put at [clock], by what [by] says. */
    private fun putHeard(clock: PlaybackClock?, by: HeardBy = HeardBy.HEARING) {
        heardClock = clock
        heardBy = by
    }

    /**
     * Whether [clock], a place heard in what an app with no song named plays on the phone, is past the end of it, as the
     * app has it, and past the end of the words, or with none found yet to say it isn't. When the words don't say how
     * long their recording is, leave room for the last line to be sung and for an outro after its start as shown.
     */
    private fun pastWhatPlays(clock: PlaybackClock): Boolean {
        // A live stream says it's 0 long: that's no length to be past.
        val length = uiState.playingUnnamed.followingForHearing?.durationMs?.takeIf { playingNow.alongByPhone && it > 0 } ?: return false
        val wordsEnd = wordsMs() ?: uiState.lyricLines.lastOrNull()?.takeIf { it.heard }?.let { it.timeMs + WORDS_OUTRO_MS }
        return clock.positionAt(now()) > maxOf(length, wordsEnd ?: length)
    }

    /**
     * Where the song was heard, moved by the gap now known for the recording Shazam matched, e.g.
     * once the words are found, or after they're put in time by hand.
     */
    private fun placeHeard() {
        val match = heardMatch ?: return
        val words = wordsMs() ?: return
        val gap = gapStore.load(words, match) ?: 0L
        if (gap == heardGapMs) return
        // Moved, it's still what put it there, a guess too.
        putHeard(heardClock?.let { it.copy(positionMs = it.positionMs + gap - heardGapMs) }, heardBy)
        heardGapMs = gap
        unconfirmed = null
    }

    /**
     * Where the song is, from a new hearing of it. Each hearing is off by a moment, so one close to
     * where the words already are changes nothing; one far off, e.g. the chorus heard as its other
     * time, is only believed once a second hearing agrees, as a skip would. A song that had stopped
     * starts again from where it's heard, as does one last heard past the end of what plays, which
     * isn't followed there, so there's nothing to hold a hearing to (report 162).
     */
    private fun steadied(current: PlaybackClock?, heard: PlaybackClock): PlaybackClock {
        if (current == null || !holdsAgainst(current)) return heard.also { unconfirmed = null }
        val at = now()
        if (abs(heard.positionAt(at) - current.positionAt(at)) <= MainViewModel.STEADY_MS) return current.also { unconfirmed = null }
        val earlier = unconfirmed
        if (earlier != null && abs(heard.positionAt(at) - earlier.positionAt(at)) <= MainViewModel.STEADY_MS) return heard.also { unconfirmed = null }
        unconfirmed = heard
        return current
    }

    /** Whether [current] is a place to hold a far hearing against: it plays, as heard, not by guess, and not past what plays. */
    private fun holdsAgainst(current: PlaybackClock) = current.playing && heardBy != HeardBy.GUESS && !pastWhatPlays(current)

    /**
     * The words shown keep to where the song was heard, unless a music app playing it says, more
     * exactly. A video the app plays may open with more than the song, so how far it's ahead is
     * taken from where the song was just heard, and taken off.
     */
    fun keepInTime() {
        val shown = uiState.lyricsFor ?: return
        uiState = uiState.copy(following = appFollowing.let { if (it != null) inSong(it) else heardFollowing(shown) }, lyricsOffTake = timedForAnother(shown))
        singingSync.hearSinging()
    }

    /** Untimed words are placed on the player's clock, except on a stream, where only the hearing locates the song. */
    fun byEar(app: Following) = if (app.streamClock) leadTaken(app) else app

    /** What the app plays followed again as [inSong] has it now, as whether the lines are known to be in time changed. */
    fun followAgain() {
        uiState = uiState.copy(following = appFollowing.let { if (it != null) inSong(it) else uiState.following })
    }

    fun showPoints(song: MusicMetadata) {
        uiState = uiState.copy(lyricLines = linesFrom(song, shownPoints))
    }

    /**
     * The lines found, put in time by [points] and at the words' pace, as they show. Words found with no
     * timing have no lines found: those shown were timed by ear, by the clock of what plays at the speed
     * it plays, so no point or pace moves them, and they stay as they are.
     */
    fun linesFrom(song: MusicMetadata, points: List<SyncPoint>) = if (foundLines().isEmpty()) uiState.lyricLines else shownLines(adjustedLines(song, points))

    /** Only lines heard, or put in time by hand, can bring a longer take's ending into this recording. */
    fun adjustedLines(song: MusicMetadata, points: List<SyncPoint>): List<LyricLine> {
        val duration = if (keptByHand) null else appFollowing?.recordingDuration(song) ?: song.songDurationMs
        return LyricsSync.adjust(foundLines(), points, pace, duration, found()?.lengthMs)
    }

    /**
     * Whether what [app] plays may be ahead of, or behind, where the words are timed: a video, which
     * may open with more than the song, or a release not as long as the one they're timed for.
     */
    private fun needsLead(app: Following) = app.streamClock || app.video || found()?.timedFor(app.durationMs) == false

    /** Corrections are in song time. Even corrected words need a hearing to place them in a stream. */
    private fun needsLead(app: Following, points: List<SyncPoint>) = app.streamClock || points.isEmpty() && needsLead(app)

    /**
     * Whether [song]'s lines are timed for a recording not as long as the one playing (the app's own, for a video), so likely off, and
     * not put right yet. Not while Shazam lines them up, a music app's release or a video by itself: once it's done without a lead
     * it trusts, as a video lined up by a guess from one hearing is, they are, and putting them in time by hand is offered then.
     */
    fun timedForAnother(song: MusicMetadata) =
        foundLines().isNotEmpty() && syncPoints.isEmpty() && handGap == null && appLeadMs == null && found()?.timedFor(song.songDurationMs ?: appFollowing?.recordingDuration(song)) == false &&
            !((lining || autoCalibrating) && alongJob?.isActive == true) && liningCutShort != song.identity

    /** Whether how far [app]'s video is ahead may still be guessed: not lined up yet, by hearings or the singing, and well into its song. */
    private fun mayGuessLead(app: Following) = app.video && appLeadMs == null && shownPoints.isEmpty() && !songMayNotHaveStarted()

    /** Takes how far [app]'s video is ahead of [song] from its last hearing, when that's a lead a video could have. */
    private fun guessLead(app: Following, song: MusicMetadata) = guessLead(app, recentHearing(song))

    private fun recentHearing(song: MusicMetadata) = heardClock?.takeIf { isHeard(song) && now() - heardAtMs <= MainViewModel.HEARD_LATELY_MS }

    private fun guessLead(app: Following, heard: PlaybackClock?) {
        val at = heard?.takeIf { it.playing && app.clock.playing } ?: return
        val from = app.clock.positionAt(at.atMs)
        (from - at.positionMs).takeIf { it in LeadTiming.possible(extraIn(app)) }?.let { lead ->
            guessedLeadMs = lead
            leadFromMs = from
            TimingLog.note("lead guessed $lead")
        }
    }

    /**
     * Where the song is in what [app] plays: its place less how far it was heard to be ahead of the
     * words. A video not yet heard, so not lined up, gives way to where the song was heard, if it was;
     * while it's being lined up, it goes by the last hearing. With no singing heard where the words
     * are timed, and none found yet, no line's shown sung.
     */
    private fun inSong(app: Following): Following {
        if (!app.timingKnown) return app
        if (uiState.lyricsTimedByEar) return byEar(app)
        val placed = leadTaken(app)
        // A stream or video can have a real player position before we know the song's place in it.
        return if (singingSync.unheard || !placed.timingKnown) placed.copy(timingKnown = false, reportedPositionMs = app.clock.positionMs) else placed
    }

    /** [app]'s place less how far it was heard to be ahead of the words, as [inSong] has it. */
    private fun leadTaken(app: Following): Following {
        if (appLeadMs == null) {
            if (app.streamClock) return app.copy(timingKnown = false)
            if (!app.video) return app 
        } 
        val known = shownPoints.isNotEmpty() || singingSync.sungWhereTimed 
        val lead = leadNow ?: return if (calibrationAttempted || known) app.copy(timingKnown = known) 
            else uiState.lyricsFor?.let(::heardFollowing) ?: app.copy(timingKnown = false) 
        val speed = leadSpeed 
        val position = leadFromMs - lead + ((app.clock.positionMs - leadFromMs) * speed).toLong() 
        return app.copy(clock = app.clock.copy(positionMs = position, speed = app.clock.speed * speed), reportedPositionMs = app.clock.positionMs) 
    } 

    /** [positionMs] in the song, where the app playing it has it: later, in a video ahead of it. */ 
    fun inApp(positionMs: Long): Long { 
        val lead = leadNow?.takeIf { appFollowing != null } ?: return positionMs 
        return leadFromMs + ((positionMs - leadFromMs + lead) / leadSpeed).toLong() 
    } 

    /** Middle heard speed, or the value in the middle pair closest to normal speed when hearings are even. */ 
    private fun medianSpeed(): Float { 
        val sorted = leadSpeeds.sorted() 
        val mid = sorted.size / 2 
        return if (sorted.size % 2 == 1) sorted[mid] else 1f.coerceIn(sorted[mid - 1], sorted[mid]) 
    } 

    /** How fast the video goes by the song, as most hearings of it say, once enough have: one's speed is well off at times, so it's their middle one. */ 
    private val leadSpeed: Float 
        get() { 
            if (leadSpeeds.size < MainViewModel.LEAD_SPEED_HEARINGS) return 1f 
            return medianSpeed().takeIf { it in LEAD_SPEEDS } ?: 1f 
        } 

    /** Whether [leadTaken] takes the speed off [appFollowing]'s clock, which it does once it has a lead and enough hearings to tell the speed. */ 
    private val leadSpeedTaken: Boolean 
        get() = leadNow != null && leadSpeed != 1f && appFollowing?.let { it.video || appLeadMs != null } == true 

    /** How far the video is ahead: as lined up, or else as last heard. */ 
    private val leadNow get() = appLeadMs ?: guessedLeadMs 

    fun stopListeningAlong() { 
        autoCalibrating = false
        pauseListeningAlong()
        // Not lined up by ear after all, the words may be put in time by hand.
        uiState = uiState.copy(listeningAlong = false, lyricsOffTake = uiState.lyricsFor?.let(::timedForAnother) == true)
        // Shazam done with the phone's sound, the singing in it is heard.
        singingSync.hearSinging()
    }

    /** Crosstune went out of sight: the microphone stops, and starts again when it's back. */
    fun pauseListeningAlong() {
        alongJob?.cancel()
        alongJob = null
    }

    fun resumeListeningAlong() {
        if (uiState.listeningAlong) listenAlong()
    }

    /**
     * Follows [song] as it plays, for its timed words: in the music app playing it, or else from
     * where Crosstune heard it, which can't tell a pause or a skip but is close while it plays on.
     * Words that aren't timed still follow the app, to play and pause it from them.
     */
    fun follow(song: MusicMetadata) {
        stopFollowing()
        gapTiming = LeadTiming()
        gapMatch = null
        placeHeard()
        uiState = uiState.copy(following = heardFollowing(song))
        val source = playback?.takeIf { it.hasAccess() } ?: return
        scope.launchKept({ followJob = it }) {
            source.follow(song).collect { playing -> handleFollowing(song, playing) }
        }
    }

    /** Where the song stopped, once the player has left it. */
    private fun stoppedClock(): PlaybackClock? {
        if (waitingForStream) return null
        val last = appFollowing ?: return null
        // While waiting for a title, a jump to zero holds the song's last position. Leaving
        // the song confirms that stop. A zero with unknown timing is still waiting for a position.
        if (!last.timingKnown && last.clock.positionMs == 0L) return null
        val placed = inSong(last.copy(timingKnown = true))
        if (!placed.canSyncLine) return null
        val at = now()
        return PlaybackClock(placed.clock.positionAt(at), at, playing = false)
    }

    private fun handleFollowing(song: MusicMetadata, playing: Following?) {
        if (playing?.clock?.playing == true && appFollowing?.clock?.playing != true) appPlaysAgain.tryEmit(Unit)
        // The app stopped it, was closed or went on to another song: the words stop where it left
        // them, rather than run on from where the song was heard before, until it's heard again.
        val left = if (playing == null) stoppedClock() else null
        if (left != null && heardSong?.let { sameSong(it, song) } == true) hear(left)
        singingSync.stopInterruptedReadings(appFollowing, playing)
        recordFollowing(song, playing)
        loadSavedLead(song, playing)
        // Heard before the app said where it is, or before the song could have started, the answer goes by now.
        if (playing?.let(::mayGuessLead) == true && guessedLeadMs == null) guessLead(playing, song)
        calibrateIfNeeded(playing)
        // What the app plays tells whether the words are timed for it.
        uiState = uiState.copy(following = if (playing != null) inSong(playing) else heardFollowing(song) ?: left?.let { Following(it, app = null, canSeek = false) }, lyricsOffTake = timedForAnother(song), lyricLines = if (shownPoints.isEmpty()) uiState.lyricLines else linesFrom(song, shownPoints))
        singingSync.hearSinging()
    }

    private fun recordFollowing(song: MusicMetadata, playing: Following?) {
        appFollowing = playing
        playing?.app?.let { playedIn = it }
        playing?.let {
            playedPackage = it.appPackage
            playedSpeed = it.clock.speed
        }
        // Gone on to another video of the song, or to another app, it's heard and lined up again, as a new play
        // would be: how far the last one was ahead, where the song was heard in it and where its lines were heard
        // sung, by its clock, say nothing of this one.
        val wasUnnamed = leadPlay?.recording == null
        if (playing?.let(::playsAnother) == true) switchedPlay()
        playing?.recordingDuration(song)?.takeIf { it > 0 }?.let { playerLengthMs = it }
        // A video can first name itself after we finished listening or correcting by hand. A switch above clears the previous lead.
        if (wasUnnamed && playing?.recording != null && needsLead(playing)) {
            handGap = handGap?.let { hand -> hand.copy(leads = hand.leads.map { if (it.here) it.copy(app = playing) else it }) }
            appLeadMs?.let { keepLead(song, playing, it) }
        }
        playing?.let(singingSync::noteClock)
        // Listening by itself only lines up what the app plays: once it plays this no more, there's
        // nothing for it, and the microphone would hear the room, as between two songs.
        if (playing == null && autoCalibrating) {
            liningCutShort = song.identity
            calibrationAttempted = false
            stopListeningAlong()
        }
    }

    private fun loadSavedLead(song: MusicMetadata, playing: Following?) {
        if (playing == null || appLeadMs != null) return
        // Recognition may already have placed this song before its words opened.
        if (playing.streamClock) {
            val lead = recentHearing(song)?.let { streamOffset(playing, it, null) } ?: streamLeadFor(song, playing) ?: return
            appLeadMs = lead
            leadFromMs = playing.clock.positionAt(now())
            leadMatch = heardMatch
            rememberStreamLead(song, playing, lead)
            return
        }
        if (!needsLead(playing) || !keptFor(song, playing)) return
        // Kept for words timed otherwise, or kept wrongly, as a false answer once was, it can't be how far this one's ahead.
        leadStore.load(song)?.takeIf { it in LeadTiming.possible(extraIn(playing)) }?.let { lead ->
            appLeadMs = lead
            leadLengthMs = leadStore.placedInMs(song)
            leadFromMs = playing.clock.positionAt(now())
            if (playing.video) savedLineSync.videoLead(song, playing.appPackage, lead)
        }
    }

    private fun calibrateIfNeeded(playing: Following?) {
        if (playing == null || !playing.clock.playing || calibrationAttempted) return
        // Playing the release the words are timed for, it's heard too, once, to put them right on any other.
        val lines = appLeadMs == null && needsLead(playing, syncPoints)
        if ((lines || learnsGap(playing)) && mayCalibrate()) {
            calibrationAttempted = true
            liningCutShort = null
            if (!uiState.listeningAlong) autoCalibrating = true
            listenAlong()
        }
    }

    fun stopFollowing() {
        followJob?.cancel()
        followJob = null
        unsungVoice.cancelVoice()
        newPlay()
        appFollowing = null
        leadPlay = null
        playedIn = null
        playedPackage = null
        playedSpeed = null
        uiState = uiState.copy(following = null)
    }

    /**
     * Whether [app] plays another recording of the song than it did till now: another app's, or another the same app
     * names, as another video of it. One that names none for a moment, or names one only now, plays the one it did.
     */
    private fun playsAnother(app: Following): Boolean {
        val before = leadPlay
        // Even the same station playing the same song starts a new clock in a new session or on reconnect.
        leadPlay = LeadPlay(app.appPackage, app.recording, app.session)
        if (before == null) return false
        if (before.app != app.appPackage) return true
        if (app.streamClock && (before.session != app.session || restartedStream(singingSync.lastAppClock, app.clock))) return true
        if (app.recording == null) {
            leadPlay = before
            return false
        }
        return before.recording != null && before.recording != app.recording
    }

    /** A stream clock resets to its start on reconnect, even in the same session. */
    private fun restartedStream(last: PlaybackClock?, clock: PlaybackClock): Boolean =
        last != null && clock.positionMs <= MainViewModel.SURE_START_MS && last.positionAt(now()) - clock.positionAt(now()) > STALE_CLOCK_MS

    private fun rememberStreamLead(song: MusicMetadata, app: Following, lead: Long) {
        if (app.streamClock) streamLeadState.value = StreamLead(song, LeadPlay(app.appPackage, app.recording, app.session), lead)
    }

    fun streamLeadFor(song: MusicMetadata, app: Following): Long? =
        streamLeadState.value?.takeIf { sameSong(it.song, song) && it.play == LeadPlay(app.appPackage, app.recording, app.session) }?.leadMs

    fun playerFollowing(song: MusicMetadata, app: Following, previous: PlaybackClock?): Following {
        if (app.streamClock && restartedStream(previous, app.clock)) streamLeadState.value = null
        val lead = streamLeadFor(song, app) ?: return app
        return app.copy(clock = app.clock.copy(positionMs = app.clock.positionMs - lead))
    }

    /**
     * Another video of the song, or another app, plays it now: forgets what was learnt of the last one and drops any
     * hearing begun in it. Auto-calibration starts again below only if this play needs it; manual listening goes on afresh.
     */
    private fun switchedPlay() {
        newPlay()
        streamLeadState.value = null
        hear(null)
        handGap = handGap?.let { hand -> hand.copy(leads = hand.leads.map { it.copy(here = false) }) }
        if (alongJob?.isActive != true) return
        pauseListeningAlong()
        if (autoCalibrating) {
            autoCalibrating = false
            uiState = uiState.copy(listeningAlong = false)
        } else {
            listenAlong()
        }
    }

    /**
     * Forgets what was learnt of what played: where its clock was, the singing heard by it, and how far it's ahead of the
     * words, with the hearings that was learnt by, so the next play is heard and lined up again, or its lead loaded.
     */
    private fun newPlay() {
        playerLengthMs = null
        singingSync.onNewPlay()
        appLeadMs = null
        guessedLeadMs = null
        leadMatch = null
        leadLengthMs = null
        leadTiming = LeadTiming()
        leadSpeeds.clear()
        gapTiming = LeadTiming()
        gapMatch = null
        pendingGap = null
        singingShiftMs = null
        calibrationAttempted = false
        liningCutShort = null
    }

    /** Whether a lead kept for [song], which is kept for the recording it names, is how far what [app] plays is ahead: another video of it, or another app's, is another recording. */
    private fun keptFor(song: MusicMetadata, app: Following) = !app.streamClock && app.recording == song.recordingId

    /**
     * [lead], how far what [app] plays is ahead of [song]'s words, kept for it and the lines saved from it, when it's the
     * recording the words were opened for, with how long the recording Shazam placed the song in to learn it was, [lengthMs].
     */
    private fun keepLead(song: MusicMetadata, app: Following, lead: Long, lengthMs: Long? = leadLengthMs) {
        if (!keptFor(song, app)) {
            // A link or an unnamed song can open the words before the player identifies its own video.
            lateVideo(song, app)?.let { leadStore.save(it, lead, lengthMs) }
            return
        }
        leadStore.save(song, lead, lengthMs)
        if (app.video) savedLineSync.videoLead(song, app.appPackage, lead)
    }

    private fun lateVideo(song: MusicMetadata, app: Following): MusicMetadata? =
        if (app.video && app.recording != null) MusicMetadata(song.title, song.artist, recordingId = app.recording, lengthMs = app.durationMs) else null

    /** The words can follow a song heard through the microphone even with no player to ask. */
    private fun withLyricsPlayback(action: (PlaybackSource, MusicMetadata, Following) -> Unit) {
        val song = uiState.lyricsFor ?: return
        val following = uiState.following ?: return
        val source = playback ?: return
        action(source, song, following)
    }

    /** Moves the music app playing the song to a line of its words. */
    fun seekLyrics(positionMs: Long) = withLyricsPlayback { source, song, app ->
        if (app.canSeek && app.timingKnown) {
            source.seekTo(song, inApp(positionMs))
            playingNow.movedOn(app.appPackage)
        }
    }

    /**
     * Line [index] is being sung right now, the user says: it's put there, and the lines around it
     * move with it. Only while something says where the song is.
     */
    fun syncLine(index: Int) {
        val song = uiState.lyricsFor ?: return
        val line = foundLines().getOrNull(index)?.takeIf { it.heard } ?: return
        val following = uiState.following ?: return
        if (!following.canSyncLine) return
        val position = following.clock.positionAt(now())
        val stream = waitingStream
        if (stream != null) {
            // The first tap places the song in this stream. Keep any corrections to the words themselves.
            val lead = position - uiState.lyricLines[index].timeMs
            leadFromMs = position
            appLeadMs = lead
            rememberStreamLead(song, stream, lead)
            if (autoCalibrating) stopListeningAlong()
            return keepInTime()
        }
        handTimed(song)
        val point = SyncPoint(line.timeMs, position.coerceAtLeast(0L))
        val hand = handGap
        val sameGap = hand == null || hand.lineMs == line.timeMs
        if (syncPoints.isEmpty() && sameGap && moveGap(song, point.songMs - point.lineMs, line.timeMs)) return
        // Another line put in time after the gap moved stretches the words from the one that moved it, now in place.
        setSync(song, LyricsSync.with(if (syncPoints.isEmpty() && hand != null) listOf(SyncPoint(hand.lineMs, hand.lineMs)) else syncPoints, point))
    }

    /**
     * Plays or pauses the song in the music app the words follow: that app's session, as the player and the bar ask it, rather than
     * any app with the song, which may be another, or a session of the same app that isn't the one playing (Issue #1522).
     */
    fun playPause() = withLyricsPlayback { source, song, app ->
        if (app.app != null) source.playPause(song, !app.clock.playing, app.appPackage, app.session)
    }

    /** All the words [deltaMs] later in the song (earlier, when it's negative), for a song heard a little off. */
    fun nudgeSync(deltaMs: Long) {
        uiState.lyricsFor?.takeIf { foundLines().isNotEmpty() }?.let(::handTimed)
        nudge(deltaMs)
    }

    /** The words being put in time by hand: offered to be reported by itself now, while they're seen, but sent once they're left. */
    private fun handTimed(song: MusicMetadata) {
        timedByHand = true
        // Kept so with the words, as the points or Shazam's gap moved are, past leaving them.
        keptByHand = true
        syncStore.save(song, foundLines(), withGuess(syncPoints), wordsPace, byHand = true, ownTimes = ownTimes())
        singingSync.onHandTimed()
        reporting.offerHandTiming()
    }

    private fun nudge(deltaMs: Long) {
        val song = uiState.lyricsFor ?: return
        val first = foundLines().firstOrNull { it.heard } ?: return
        if (syncPoints.isEmpty() && moveGap(song, deltaMs, handGap?.lineMs ?: first.timeMs)) return
        setSync(song, if (syncPoints.isEmpty()) listOf(SyncPoint(first.timeMs, first.timeMs + deltaMs)) else syncPoints.map { it.copy(songMs = it.songMs + deltaMs) })
    }

    /**
     * The player's timing now, with the lead [leadTaken] goes by: none (zero) for an app followed on its
     * own clock, as an audio player is until a lead is heard. With no lead to say, the log starts by
     * saying why, so a report never leaves it to be guessed.
     */
    fun currentPlayerTiming(): PlayerTiming {
        val app = appFollowing
        val lead = if (app != null && !app.video && appLeadMs == null) 0L else leadNow.takeIf { app != null }
        val reason = when {
            app == null -> "no player followed"
            lead == null -> "video not calibrated"
            else -> null
        }
        val log = TimingLog.lastMinute()
        return PlayerTiming(playedPackage, playedSpeed, lead, uiState.linesEarlyMs, if (reason == null) log else "lead unavailable: $reason\n$log")
    }

    /**
     * Each line put in time by hand, and where it's heard: those the words moved from, and the one
     * that moved Shazam's gap, by as much as it moved.
     */
    fun handTiming(): List<HandTiming> {
        val lines = foundLines()
        fun line(ms: Long) = lines.firstOrNull { it.timeMs == ms }?.text.orEmpty()
        val gap = handGap?.let { hand ->
            val now = wordsMs()?.let { gapStore.load(it, hand.match) } ?: return@let null
            HandTiming(line(hand.lineMs), hand.lineMs, hand.lineMs + (hand.gapMs ?: 0L) - now)
        }
        return syncPoints.map { HandTiming(line(it.lineMs), it.lineMs, it.songMs) } + listOfNotNull(gap)
    }

    /** The words back in time as they were found, and Shazam's gap as it was before they were moved by hand. */
    fun resetSync() {
        val song = uiState.lyricsFor ?: return
        timedByHand = false
        reporting.resetSync(song)
        singingSync.onResetSync(song)
        handGap?.let { hand ->
            handGap = null
            wordsMs()?.let { words -> hand.gapMs?.let { gapStore.save(song, words, hand.match, it) } ?: gapStore.forget(words, hand.match) }
            hand.leads.forEach { putLeadBack(song, it) }
            placeHeard()
        }
        setSync(song, emptyList())
    }

    /**
     * The words heard by Shazam put [shiftMs] later, by hand: it's how far Shazam's place in the
     * recording it matched is from them, so it's learnt as that recording's gap, for every release
     * Shazam matches to it, rather than kept for this one alone. False when they're not lined up by
     * Shazam, or the gap would be too far to believe.
     */
    private fun moveGap(song: MusicMetadata, shiftMs: Long, lineMs: Long): Boolean {
        val words = wordsMs() ?: return false
        val app = appFollowing
        // Words following a music app playing the release they're timed for are off themselves, not Shazam.
        val match = (if (app == null) heardMatch?.takeIf { heardClock != null } else leadMatch?.takeIf { needsLead(app) && appLeadMs != null }) ?: return false
        val before = gapStore.load(words, match)
        val gap = (before ?: 0L) - shiftMs
        if (abs(gap) > MainViewModel.MAX_GAP_MS) return false
        val hand = handGap ?: HandGap(match, before, emptyList(), lineMs)
        // Moved by hand in another play of the song since, its lead is put back by Reset too.
        val lead = app?.let { played -> appLeadMs?.let { HandLead(played, it) } }?.takeIf { hand.leads.none(HandLead::here) }
        handGap = hand.copy(leads = hand.leads + listOfNotNull(lead))
        gapStore.save(song, words, match, gap)
        TimingLog.note("gap moved by hand to $gap")
        reporting.noteCorrection()
        app?.let { played -> appLeadMs?.let { moveLead(song, played, it + shiftMs) } }
        placeHeard()
        uiState = uiState.copy(lyricsSynced = true, lyricsOffTake = false)
        keepInTime()
        reporting.keepOwed()
        return true
    }

    /** The music app's video put [leadMs] ahead of the words, and kept so, for it and the lines saved from it. */
    private fun moveLead(song: MusicMetadata, app: Following, leadMs: Long) {
        // Moved by as much as the words were, from where the video's speed is already taken from.
        appLeadMs = leadMs
        keepLead(song, app, leadMs)
        // Hearings from before were taken with the gap as it was.
        leadTiming = LeadTiming()
    }

    /**
     * How far an app was ahead before the words were moved by hand in it, [lead], put back: kept again for the recording
     * it's kept for, even once the app stopped, and followed again while that play goes on; not once another plays.
     */
    private fun putLeadBack(song: MusicMetadata, lead: HandLead) {
        val stored = if (keptFor(song, lead.app)) song else lateVideo(song, lead.app)
        keepLead(song, lead.app, lead.ms, stored?.let(leadStore::placedInMs))
        if (!lead.here) return
        appLeadMs = lead.ms
        leadTiming = LeadTiming()
    }

    fun setSync(song: MusicMetadata, points: List<SyncPoint>) {
        singingSync.onSetSync(song)
        syncPoints = points
        TimingLog.note("lines in time ${points.takeLast(MainViewModel.MAX_NOTED_POINTS).joinToString(" ") { "${it.lineMs}>${it.songMs}" }}")
        if (timedByHand) reporting.noteCorrection()
        reporting.clearFarReport()
        // Kept for the words as found, which is how they're found next time. Put in time by the singing, they no longer are by hand.
        keptByHand = timedByHand
        syncStore.save(song, foundLines(), withGuess(points), wordsPace, keptByHand, ownTimes())
        val before = uiState.lyricLines
        uiState = uiState.copy(lyricLines = linesFrom(song, points), lyricsSynced = points.isNotEmpty(), lyricsOffTake = false)
        keepInTime()
        // Lines kept to practise play from where they're heard now.
        savedLineSync.time(song, again = true, before = before)
        reporting.keepOwed()
    }

    /** [points] put in time from a video's guessed lead, as they are without it: where they're kept, as next time nothing's heard yet. */
    fun withGuess(points: List<SyncPoint>): List<SyncPoint> {
        if (guessedLeadMs == null || appLeadMs != null) return points
        return points.map { it.copy(songMs = inApp(it.songMs)) }
    }

    companion object {
        /** The last timestamp starts the line, so leave room for singing and a short outro. In the replay cache, 4 of 5 durationless sheets ended within 30 s of it. */
        private const val WORDS_OUTRO_MS = 30_000L

        /** Words a title names a part of a song by, before its number: "Part Two", "Pt. II". */
        private val PART_WORDS = setOf("part", "pt")
        private val RECORD_UNITS = setOf("inch", "inches")

        /** The last word of a tag that names a mix, as "(DJ Moth Extended Mix)" does. */
        private const val MIX = "mix"

        /** A number this long in a title's tag is a year, not a part. */
        private const val YEAR_DIGITS = 4

        /** How long one listen is, at most as long as a song plays on through one that names nothing. */
        private const val ONE_LISTEN_MS = ShazamSignature.SAMPLES * 1000L / ShazamSignature.SAMPLE_RATE

        /** How far before the song shown is over a version can start and still be the next song: a place and a length are each a moment off. */
        private const val END_SLACK_MS = 5_000L

        private val LEAD_SPEEDS = 0.9f..1.1f

        /** Start-to-start spacing between auto-calibration listens so three fingerprints span 8 s without an 8 s wait between each. */
        private const val CALIBRATION_STEP_MS = 4_500L
    }
}

/** What put where the song is heard to be where it is. */
private enum class HeardBy {
    /** Shazam heard it there, or the music app stopped it there. */
    HEARING,

    /** A listen that named nothing stopped it there: the song may still be playing. */
    EMPTY_LISTEN,

    /** It went on from such a stop by a guess, which the next place heard puts right. */
    GUESS
}

package com.astrovm.crosstune

import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Radio Garden's clock measures the stream. A song heard in it has its own clock. */
internal val PlayingUnnamed?.followingForHearing: Following?
    get() = this?.takeUnless { it.playing.app == RadioGarden.PACKAGE }?.following

/** Manages song recognition, held offline listens, the playing-now bar, radio queue checks, and by-ear naming. */
internal class PlayingNow(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val matcher: ExactMatcher,
    private val lyricsFinder: LyricsFinder?,
    private val playback: PlaybackSource?,
    private val interception: LinkInterception,
    private val listener: SongHearing,
    private val now: () -> Long,
    private val mayCalibrate: () -> Boolean,
    private val mayCapture: () -> Boolean,
    private val effectChannel: Channel<Effect>,
    private val offlineKeeping: OfflineKeeping,
    private val searchAndRecent: SearchAndRecent,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    private val followingRadioLyrics: () -> Boolean,
    private val activeHearingJobs: () -> List<Job>,
    private val cancelContentWork: () -> Unit,
    private val clearHeard: () -> Unit,
    private val onSongHeard: (Heard.Song) -> Unit,
    private val showLyricsFor: (MusicMetadata) -> Unit,
    private val showQueueLyrics: (MusicMetadata) -> Unit,
    private val openPlayer: (MusicMetadata, String?, Unnamed?) -> Unit
) {
    private var uiState by screen

    /** What [UiState.playingNow] is made of: the song heard playing, and the one an app is followed on. */
    private var heardNow: MusicMetadata? = null
    var followedNow: Pair<MusicMetadata, Following>? = null
        private set

    /** Whether the bar with what's playing is on screen, the only time a song's named by ear on its own. */
    private val barInSight = MutableStateFlow(false)

    /** When the song an app names none for is listened to next, on the [now] clock, and how many times in a row nothing was heard. */
    private var nextByEarAtMs = 0L
    private var quietByEar = 0

    /** A new one each time what plays may have changed, to listen again at once; see [forgetHeardByEar]. */
    private val byEarAgain = MutableStateFlow(Any())

    /** The song last heard by ear, and where the app said it was then, to tell where in it it is now; see [fits]. */
    private var heardFrom: HeardFrom? = null

    /**
     * The song [heard] by ear, and how the app said it played it then, [following]: its session, length, queue and clock.
     * Whatever the app says next is checked against that, never against a follow that went or started over since, so
     * nothing lost or reset meanwhile lets it through. Null when the app said nothing of it then.
     */
    private class HeardFrom(val heard: Heard.Song, val following: Following?, startedAtMs: Long) {
        /** Where the app was on its clock when the sound heard started, going by at [appSpeed]; null when it didn't say. */
        val appAtMs = following?.clock?.positionAt(startedAtMs)
        val appSpeed = following?.clock?.speed ?: 1f
    }

    /**
     * Whether the song shown is what an app on the phone plays with no song named, as heard there, so
     * listening along with its words hears the phone's own sound first, as the microphone hears the room too.
     */
    var alongByPhone = false

    /** What an app plays now with no song named, as Android says while it plays; null while none does, or it's paused. */
    private var liveUnnamed: Unnamed? = null

    /**
     * The last one seen playing, and how it's followed in its app, paused too, as long as the app has it,
     * as a song is; see [PlayingUnnamed.following]. A song or another one seen playing since takes its place.
     */
    private var followedUnnamed: Pair<Unnamed, Following>? = null

    /** What the last listen by ear could hear with, as [earsNow] has it, when it named no song; null after one that did. */
    private var unheardWith: List<Boolean>? = null

    /** Whether the last listen by ear to what an app plays now, with no song named, named none: talk, a song Shazam doesn't know, or a failure. */
    private var unheardByEar = false

    /** The work naming a song by ear, which a listen asked for waits on, so the microphone isn't opened twice. */
    private var byEar: Job? = null

    /** The one listen by ear going on, which listening along or hearing the singing stops and waits on first. */
    private var byEarListen: Job? = null

    /**
     * The words of the song last named by ear, looked for ahead, apart from listening: a slow lookup
     * holds neither the next listen nor one asked for.
     */
    private var byEarLook: Job? = null

    /** Whether Try again listens again, since listening failed before a song was found. */
    var retryListens = false
        private set

    /** A song heard while Shazam couldn't be reached, and whether its words were asked for. */
    private var held: Pair<Heard.Unsent, Boolean>? = null

    /** The [followedBy] of what its app has said how it plays, since it's watched. */
    private val followSaid = MutableStateFlow<List<Any?>?>(null)

    private var queueCheck: QueueCheck? = null
    private var lastConfirmedQueue: QueueCheck? = null
    private var queueExpiry: Job? = null

    val hasHeld: Boolean get() = held != null

    fun clearRetryListens() {
        retryListens = false
    }

    /**
     * Listens for a song playing nearby, then shows it as a pasted link would: by its Apple Music
     * link when Shazam knows it, like a Shazam link, or else by its name, like a Now Playing song.
     * With [lyrics], its words open as soon as it's named. The microphone permission is already granted.
     */
    fun listen(lyrics: Boolean) {
        // The words of what's playing are the song's heard in what an app plays, while it's still on, without listening again.
        if (lyrics) {
            confirmedRadioQueue()?.song?.let { song ->
                showSong(song)
                return showQueueLyrics(song)
            }
            // Shown as any song is, which stops whatever else was under way, and keeps the player on this song under its words.
            // Only when a tap would open it too; else it's listened to again.
            uiState.playingUnnamed?.heard?.takeIf(::opens)?.let { heard -> return showHeard(heard, lyrics = true, byPhone = true, checked = null) }
        }
        // The bar goes while it listens, and its own listening with it, so the microphone isn't opened twice.
        barInSight.value = false
        cancelContentWork()
        clearHeard()
        retryListens = true
        uiState = uiState.copy(
            listening = true, isLoading = false, isMatching = false, error = null, linkText = "", result = null,
            destinationUrls = emptyMap(), selectedDestination = null, link = null, showDestinationPicker = false,
            handlingIncomingLink = false, handingOff = false
        )
        val byEar = byEar
        // Its words are of what an app plays with no song named, heard from the phone's own sound first, as the
        // microphone hears the room too; with no app playing, one on a speaker it's cast to, or to name a song, the
        // microphone hears what's nearby.
        val unnamed = lyrics && playback?.playsHereWithoutSong() == true
        searchAndRecent.launchJob {
            byEar?.cancelAndJoin()
            var checked: CheckedPlayerSong? = null
            val heard = try {
                if (unnamed) listener.listenToPlaying() else listener.listen { playing ->
                    val found = checkPlayerSong(playing)
                    checked = found
                    found?.lookup?.match != ExactMatcher.Match.Missing
                }
            } finally {
                if (isActive) uiState = uiState.copy(listening = false)
            }
            answer(heard, lyrics, byPhone = unnamed, checked = checked?.takeIf { it.song == heard })
        }
    }

    /** Checks the catalog before showing the app's identification. A search that fails tells us nothing about it. */
    private suspend fun checkPlayerSong(playing: Heard.Song): CheckedPlayerSong? {
        if (!uiState.exactMatch) return null
        val destination = uiState.defaultDestination
        val service = destination.matchService ?: return null
        if (!canMatchExactly(service, playing.metadata.type)) return null
        return CheckedPlayerSong(playing, destination, matcher.lookup(service, playing.metadata))
    }

    /** Shows what listening found, its words too when asked for [lyrics]; [byPhone] when it's what an app on the phone plays. */
    private fun answer(heard: Heard, lyrics: Boolean, byPhone: Boolean, checked: CheckedPlayerSong?) {
        when (heard) {
            is Heard.Song -> showHeard(heard, lyrics, byPhone, checked)
            Heard.Nothing -> showListenError(AppError.NO_MATCH)
            is Heard.Failed -> showListenError(heard.error)
            is Heard.Unsent -> {
                held = heard to lyrics
                // Offline, it waits, as a link does; online, the network failed some other way, and says so.
                if (uiState.offline) uiState = uiState.copy(heardWaits = true) else showListenError(AppError.NETWORK)
            }
        }
    }

    fun forgetHeld() {
        held = null
        uiState = uiState.copy(heardWaits = false)
    }

    /** Asks Shazam about the song heard offline, now the phone is back online. */
    fun nameHeld() {
        val (heard, lyrics) = held ?: return
        forgetHeld()
        uiState = uiState.copy(isLoading = true, error = null)
        searchAndRecent.launchJob {
            val named = heard.send()
            uiState = uiState.copy(isLoading = false)
            answer(named, lyrics, byPhone = false, checked = null)
        }
    }

    /** What [MainViewModel.watchPlayingNow] needs to start watching music apps. */
    internal class WatchStart(val previous: MusicMetadata?, val previousUnnamed: Unnamed?, val source: PlaybackSource)

    fun prepareWatch(): WatchStart? {
        val previous = uiState.playingNow?.song
        val shownUnnamed = uiState.playingUnnamed
        val previousUnnamed = shownUnnamed?.playing
        heardNow = null
        followedNow = null
        liveUnnamed = null
        followedUnnamed = null
        followSaid.value = null
        // The station may have paused out of sight. Keep expired text tied to its old deadline.
        if (lastConfirmedQueue?.isConfirmedAt(now()) == true) forgetRadioPlayback()
        if (shownUnnamed != null && shownUnnamed.playing.app == RadioGarden.PACKAGE) {
            uiState = uiState.copy(playingUnnamed = shownUnnamed.copy(heard = null, confirmedQueueSong = null))
        }
        val source = playback?.takeIf { it.hasAccess() }
        if (source == null) {
            uiState = uiState.copy(playingNow = null, playingUnnamed = null)
            return null
        }
        return WatchStart(previous, previousUnnamed, source)
    }

    suspend fun watchNowPlaying(source: PlaybackSource) {
        source.nowPlayingUpdates()
            .onEach { heard ->
                heardNow = heard?.metadata
                showPlayingNow()
            }
            // Clock updates keep the offer current without restarting its lyrics lookup.
            .distinctUntilChangedBy { it?.metadata }
            .collectLatest { heard -> heard?.let { lyricsFinder?.firstLook(it.metadata) } }
    }

    suspend fun followNowPlaying(source: PlaybackSource, previous: MusicMetadata?) {
        source.nowPlayingUpdates()
            .mapNotNull { it?.metadata }
            // Paused apps don't announce a playing song; ask the last one's app whether it still has it.
            .onStart { previous?.let { emit(it) } }
            .distinctUntilChanged()
            .collectLatest { song ->
                source.follow(song).collect { following ->
                    followedNow = following?.let { song to it }
                    showPlayingNow()
                    offlineKeeping.likeKept(song, following)
                }
            }
    }

    fun followResultSession(source: PlaybackSource, song: MusicMetadata, app: String, link: String): Flow<Following?> {
        val installed = interception::isInstalled
        val packages = MusicService.ofOwnApp(app)?.appPackages.orEmpty()
            .filter { installed(it) && sameApp(app, it, installed) }.ifEmpty { listOf(app) }
        return combine(packages.map { source.follow(song, it) }) { sessions ->
            sessions.filterNotNull().filter { it.canContinueIn(app, link, interception::isInstalled) }.maxByOrNull { it.clock.playing }
        }
    }

    /**
     * Follows the last thing an app played with no song named in that app, for the bar's buttons and where it is,
     * and keeps it on the bar once it's paused, as long as the app has it, as a song is. A song seen playing since,
     * or another one with no song named, takes its place.
     */
    suspend fun followUnnamed(source: PlaybackSource, previous: Unnamed?) {
        merge<Unnamed?>(source.unnamedUpdates().filterNotNull(), source.nowPlayingUpdates().filterNotNull().map { null })
            // Paused, it isn't said to play; ask the last one's app whether it still has it.
            .onStart { previous?.let { emit(it) } }
            // The session too: the same app can start another for the same station, and the bar's buttons follow that one.
            .distinctUntilChangedBy { it?.followedBy }
            .collectLatest { unnamed ->
                followedUnnamed = null
                followSaid.value = null
                showUnnamed()
                // The notification identifies the station, but there is no clock or transport to follow by name.
                if (unnamed?.reportsState != true) return@collectLatest
                source.follow(unnamed.played, unnamed.app, unnamed.session).collect { following ->
                    followedUnnamed = following?.let { unnamed to it }
                    if (unnamed.app != RadioGarden.PACKAGE) checkHeard(following)
                    showUnnamed()
                    followSaid.value = unnamed.followedBy
                }
            }
    }

    /** What an app with no song named is followed by: its session too, see [followUnnamed]. */
    private val Unnamed.followedBy get() = listOf(app, played, reportsState, session)

    /**
     * Waits a moment for the app with no song named to say how it plays, which a song heard in it is checked by.
     * Watched anew, as when Crosstune is back in sight, its app says so a moment after it's known to play. Listened
     * to before that, the song heard had nothing to be checked by and was dropped, and it took a second listen to name it.
     */
    private suspend fun untilFollowSaid() {
        val station = liveUnnamed?.takeIf { it.reportsState && it.app != RadioGarden.PACKAGE } ?: return
        withTimeoutOrNull(MainViewModel.FOLLOW_SAID_MS) { followSaid.first { it == station.followedBy } }
    }

    /**
     * Keeps the song heard by ear on what the app with no song named plays only while what it says of it, [now], is what
     * it said when the song was heard, as [HeardFrom] has it. When it says nothing it can be told by, as no position, or
     * said nothing then, what plays can't be told from the song heard: it goes, as no song is better than the wrong one.
     */
    private fun checkHeard(now: Following?) {
        val from = heardFrom?.takeIf { it.heard === uiState.playingUnnamed?.heard } ?: return
        val was = from.following
        val another = if (was == null || now == null) was != now else mayPlayAnother(was, now)
        if (another) forgetHeardByEar()
    }

    /**
     * Whether what an app with no song named played on may be another now, as it was followed [was] and is [now]: it
     * isn't where it should be by now, as after a skip or a seek, its queue or its length changed, or it plays in a new
     * session. Each may be the next file, with the same blank name.
     */
    private fun mayPlayAnother(was: Following, now: Following): Boolean {
        val at = now()
        return abs(was.clock.positionAt(at) - now.clock.positionAt(at)) > MainViewModel.BY_EAR_JUMP_MS ||
            was.upNext != now.upNext || otherLength(was.durationMs, now.durationMs) || was.session != now.session
    }

    /**
     * Whether an app's length, [was] then [now], says it plays another: any change but one that only grows, as a
     * station's does that says how long it's played, VRadio's by a minute each minute (Issue #998).
     */
    private fun otherLength(was: Long?, now: Long?) = if (was == null || now == null) was != now else now < was

    /**
     * What plays may have changed, as by a skip, a seek, or a song up next played: the song heard in it isn't known to be
     * on, so it's shown no more, and what plays is listened to again at once.
     */
    private fun forgetHeardByEar() {
        uiState.playingUnnamed?.let { uiState = uiState.copy(playingUnnamed = it.copy(heard = null)) }
        heardFrom = null
        nextByEarAtMs = 0L
        quietByEar = 0
        unheardByEar = false
        unheardWith = null
        byEarAgain.value = Any()
    }

    /** A button Crosstune sent to [app] may have moved what it plays on: see [forgetHeardByEar]. Only for the app that names no song. */
    fun movedOn(app: String?) {
        if (app != null && app == uiState.playingUnnamed?.playing?.app) forgetHeardByEar()
    }

    /**
     * Shows what an app plays with no song named: what plays now, else the last one, paused, while its app has it,
     * unless a song plays. The song heard in it stays only while it plays on, as it isn't known once it's paused.
     */
    private fun showUnnamed() {
        val shown = liveUnnamed ?: followedUnnamed?.first?.takeIf { heardNow == null }
        val following = followedUnnamed?.takeIf { (followed) -> shown?.reportsState == true && followed.app == shown.app && followed.played == shown.played }?.second
        val song = confirmedRadioQueue(shown)?.song
        val heard = uiState.playingUnnamed?.takeIf {
            liveUnnamed != null && (it.playing == shown || it.playing.sameRadioPlayback(shown))
        }?.heard?.takeIf { song == null || RadioGarden.sameSong(song, it.metadata) }
        uiState = uiState.copy(playingUnnamed = shown?.let { PlayingUnnamed(it, heard, following, song) })
        showPlayingNow()
    }

    /** The queue and logo can change while the same Radio Garden station plays on. */
    private fun Unnamed.sameRadioPlayback(other: Unnamed?): Boolean {
        if (app != RadioGarden.PACKAGE || other?.isRadioSession(name, session) != true) return false
        return where == other.where
    }

    /** Tells whether the bar with what's playing is on screen, as it comes and goes. */
    fun playingBarInSight(shown: Boolean) {
        barInSight.value = shown
    }

    /** Stops a listen by ear, and waits till it lets go of the microphone and the phone's sound, so neither is opened twice. */
    suspend fun byEarLetsGo() {
        byEarListen?.cancelAndJoin()
    }

    /**
     * Shows the song [heard] by ear on the bar till it should be over, or a while when that isn't known,
     * then what the app plays alone again, though nothing new was heard yet, and in or out of sight. Only
     * while the app plays what it played as it was heard, [startedWith]: see [checkHeard]. False when it went on
     * while it was listened to, as to its next file, so what was heard is of what it played before.
     */
    private fun showHeardByEar(heard: Heard.Song, startedWith: Following?): Boolean {
        heardFrom = HeardFrom(heard, startedWith, heard.startedAtMs ?: now())
        uiState.playingUnnamed?.let { uiState = uiState.copy(playingUnnamed = it.copy(heard = heard)) }
        checkHeard(uiState.playingUnnamed.followingForHearing)
        if (heardFrom?.heard !== heard) return false
        scope.launch {
            delay(endOf(heard)?.minus(now()) ?: MainViewModel.BY_EAR_UNKNOWN_MS)
            // Only this hearing: a song heard since stays till its own end.
            uiState.playingUnnamed?.takeIf { it.heard === heard }?.let { uiState = uiState.copy(playingUnnamed = it.copy(heard = null)) }
        }
        return true
    }

    /**
     * Names the song while the station's bar is on screen. Checks any title and artist from its queue
     * first, then listens by ear. The confirmed title stays while this station's next claim is checked.
     */
    suspend fun nameUnnamed(source: PlaybackSource) {
        source.unnamedUpdates().distinctUntilChanged().collectLatest { unnamed ->
            // Started, paused or played again, it's listened to at once once it plays.
            if (unnamed?.sameRadioPlayback(liveUnnamed) != true) {
                nextByEarAtMs = 0L
                quietByEar = 0
                unheardByEar = false
            }
            liveUnnamed = unnamed
            val check = updateRadioQueue(unnamed)
            showUnnamed()
            if (unnamed == null) return@collectLatest
            coroutineScope {
                if (check != null) {
                    if (confirmedRadioQueue() == null) confirmQueueSong(check) else launch { confirmQueueSong(check) }
                }
                // The phone has nothing to hear when the station plays away. A skip restarts the listen.
                if (!unnamed.away) {
                    combine(barInSight, byEarAgain) { inSight, again -> again.takeIf { inSight } }
                        .distinctUntilChanged().collectLatest { if (it != null) nameByEar() }
                }
            }
        }
    }

    internal class QueueCheck(
        val station: String?,
        val session: Int?,
        val song: MusicMetadata,
        private val firstSeen: Long
    ) {
        var confirmed = false
            private set
        private var lengthMs = QUEUE_SONG_UNKNOWN_MS
        private var lastEvidence = firstSeen
        var until = firstSeen + QUEUE_SONG_UNKNOWN_MS
            private set

        val expiresAt get() = lastEvidence + lengthMs * 2

        fun isConfirmedAt(at: Long) = confirmed && at < expiresAt

        fun isDueAt(at: Long) = at >= until

        fun waitForListen(at: Long, microphone: Boolean): Long {
            if (!isConfirmedAt(at)) return 0L
            val pause = when {
                !isDueAt(at) -> until - at
                microphone -> return 0L
                else -> MainViewModel.EARS_CHECK_MS
            }
            return minOf(pause, expiresAt - at)
        }

        fun confirm(durationMs: Long?) {
            confirmed = true
            lengthMs = durationMs ?: QUEUE_SONG_UNKNOWN_MS
            if (durationMs != null) until = firstSeen + durationMs + QUEUE_SONG_MARGIN_MS
        }

        fun heardAt(at: Long) {
            lastEvidence = at
            until = at + lengthMs
        }

        fun forget() {
            confirmed = false
            until = 0L
        }

        fun isForStation(unnamed: Unnamed): Boolean = unnamed.isRadioSession(station, session)

        fun isForSong(unnamed: Unnamed): Boolean =
            isForStation(unnamed) && unnamed.queueSong?.let { RadioGarden.sameSong(song, it) } == true
    }

    fun confirmedRadioQueue(): QueueCheck? = confirmedRadioQueue(liveUnnamed)

    private fun confirmedRadioQueue(unnamed: Unnamed?): QueueCheck? =
        unnamed?.let { live -> lastConfirmedQueue?.takeIf { it.isForStation(live) && it.isConfirmedAt(now()) } }

    fun refreshConfirmedRadioQueue() {
        lastConfirmedQueue?.takeIf { it.confirmed }?.let(::refreshQueueExpiry)
    }

    private fun updateRadioQueue(unnamed: Unnamed?): QueueCheck? {
        if (unnamed == null) {
            // The live broadcast can move on while this session is paused or stopped.
            forgetRadioPlayback()
            return null
        }
        val previous = queueCheck
        val last = lastConfirmedQueue
        if (last != null && !last.isForStation(unnamed)) clearRadioQueue(last)
        val song = unnamed.queueSong
        val check = when {
            song == null -> previous?.takeIf { it.isForStation(unnamed) }
            last?.isForSong(unnamed) == true -> last
            previous?.isForSong(unnamed) == true -> previous
            else -> QueueCheck(unnamed.name, unnamed.session, song, now())
        }
        queueCheck = check
        logRadioQueueUpdate(unnamed, check, kept = check === previous || check === last)
        return check?.takeIf { song != null && !it.confirmed }
    }

    private fun forgetRadioPlayback() {
        clearRadioQueue(lastConfirmedQueue ?: queueCheck)
        queueCheck = null
    }

    private fun clearRadioQueue(check: QueueCheck?) {
        queueExpiry?.cancel()
        queueExpiry = null
        lastConfirmedQueue = null
        check?.let { logRadioQueue("forgotten", it.station, it.song, it.session) }
    }

    private fun logRadioQueueUpdate(unnamed: Unnamed, check: QueueCheck?, kept: Boolean) {
        if (unnamed.app != RadioGarden.PACKAGE) return
        val action = when {
            check == null -> "none"
            kept -> "kept"
            else -> "new"
        }
        logRadioQueue(action, unnamed.name, unnamed.queueSong, unnamed.session)
    }

    private fun logRadioQueue(action: String, station: String?, song: MusicMetadata?, session: Int?) {
        if (Log.isLoggable(TIMING_LOG, Log.DEBUG)) {
            Log.d(TIMING_LOG, "radio queue check=$action station=$station session=$session title=${song?.title} artist=${song?.artist}")
        }
    }

    /** The catalog checks a fresh name once. Further evidence comes from the broadcast. */
    private suspend fun confirmQueueSong(check: QueueCheck) {
        combine(barInSight, snapshotFlow { followingRadioLyrics() }) { bar, lyrics -> bar || lyrics }.first { it }
        val remaining = check.until - now()
        val found = withTimeoutOrNull(remaining) { matcher.findRadioSong(check.song) } ?: return
        check.confirm(found.lengthMs)
        lastConfirmedQueue = check
        logRadioQueue("confirmed", check.station, check.song, check.session)
        showUnnamed()
        refreshQueueExpiry(check)
        byEarAgain.value = Any()
    }

    /** Recheck on resume because the title ages during sleep and the dispatcher delay does not. */
    private fun refreshQueueExpiry(check: QueueCheck) {
        queueExpiry?.cancel()
        if (!check.isConfirmedAt(now())) {
            forgetQueueSong(check)
            return
        }
        scope.launchKept({ queueExpiry = it }) {
            while (check.isConfirmedAt(now())) delay(check.expiresAt - now())
            forgetQueueSong(check)
        }
    }

    fun mayUseMicrophone() = uiState.phone != Phone.TV && mayCalibrate()

    /** Once the listen is due, check for newly granted access while the title is still valid. */
    private suspend fun waitForQueueCheck(check: QueueCheck) {
        while (true) {
            val pause = check.waitForListen(now(), mayUseMicrophone())
            if (pause == 0L) return
            delay(pause)
        }
    }

    private fun forgetQueueSong(check: QueueCheck) {
        check.forget()
        logRadioQueue("forgotten", check.station, check.song, check.session)
        showUnnamed()
    }

    /** Keeps the title when it was heard again. Other answers go through ordinary naming by ear. */
    fun checkQueueHearing(check: QueueCheck, heard: Heard): Boolean {
        if (check !== confirmedRadioQueue()) return false
        val matched = heard is Heard.Song && RadioGarden.sameSong(check.song, heard.metadata)
        if (matched) {
            check.heardAt(now())
        } else {
            queueExpiry?.cancel()
            forgetQueueSong(check)
        }
        return matched
    }

    /**
     * Listens to what plays, again once the song heard should be over, as the next one has started by
     * then. Shared sound first; then the microphone, if it was allowed before and this isn't a TV, whatever
     * the phone plays through, as it can't tell a speaker or a car from headphones. Any failure is quiet:
     * what plays stays named as the app has it.
     */
    private suspend fun nameByEar() {
        byEar = currentCoroutineContext()[Job]
        while (true) {
            val waiting = confirmedRadioQueue()
            if (waiting != null) waitForQueueCheck(waiting) else untilByEar()
            // Before the others are waited for, so nothing comes between their end and this listen's start.
            untilFollowSaid()
            // Listening along with the words, or hearing them sung, has the microphone and the phone's sound till it's done.
            activeHearingJobs().forEach { it.join() }
            val ears = earsNow()
            val byMicrophone = mayUseMicrophone()
            val check = confirmedRadioQueue()
            if (check != null && (!byMicrophone || !check.isDueAt(now()))) continue
            // How the app said it played as the sound to hear started, which what it says after is checked against.
            val startedWith = uiState.playingUnnamed.followingForHearing
            // Stopped for one of those, it's tried again once that's done.
            val heard = coroutineScope {
                val listening = async { listener.listenToPlaying(byMicrophone) }
                byEarListen = listening
                listening.join()
                listening.takeUnless { it.isCancelled }?.await()
            } ?: continue
            if (check != null && checkQueueHearing(check, heard)) continue
            unheardByEar = heard !is Heard.Song
            val wait = showByEarResult(heard, startedWith) ?: return
            nextByEarAtMs = now() + wait
            unheardWith = ears.takeUnless { heard is Heard.Song }
        }
    }

    /** Shows the result and gives the wait before listening again. Null when playback moved while listening. */
    private fun showByEarResult(heard: Heard, startedWith: Following?): Long? {
        return when (heard) {
            is Heard.Song -> {
                quietByEar = 0
                // Shown till it should be over, which may be well before the next listen. Heard in what the app
                // played before it went on, it's never shown, and dropping it listens again at once, in place of this.
                if (!showHeardByEar(heard, startedWith)) return null
                byEarLook?.cancel()
                lyricsFinder?.let { finder -> scope.launchKept({ byEarLook = it }) { finder.firstLook(heard.metadata) } }
                untilOver(heard)
            }
            // Talk, ads or a pause: no song plays, so none is shown, and the next try waits longer each time.
            Heard.Nothing -> {
                uiState.playingUnnamed?.let { uiState = uiState.copy(playingUnnamed = it.copy(heard = null)) }
                MainViewModel.BY_EAR_RETRY_MS shl minOf(quietByEar++, MainViewModel.QUIET_PAUSE_DOUBLINGS)
            }
            else -> MainViewModel.BY_EAR_RETRY_MS
        }
    }

    /**
     * Waits till the next listen by ear. After one that named no song, a new way to hear starts it at
     * once, the rests from the shortest: the microphone or the phone's own sound allowed, or no longer.
     */
    private suspend fun untilByEar() {
        while (now() < nextByEarAtMs) {
            val with = unheardWith ?: return delay(nextByEarAtMs - now())
            // Never a wait of nothing, which would check the ears again and again with no time gone by.
            delay(minOf(MainViewModel.EARS_CHECK_MS, nextByEarAtMs - now()).coerceAtLeast(1))
            if (with != earsNow()) {
                quietByEar = 0
                nextByEarAtMs = now()
            }
        }
    }

    /** What naming by ear can hear with now: the microphone allowed, the phone's own sound shared. */
    private fun earsNow() = listOf(mayCalibrate(), mayCapture())

    /**
     * When the song [heard] should be over, on the [now] clock, from its length and where in it it was heard, going by
     * at the speed it was heard at; null when either isn't known.
     */
    private fun endOf(heard: Heard.Song): Long? {
        val length = heard.metadata.lengthMs ?: return null
        val at = heard.offsetMs ?: return null
        return endOf(heard, length, at)
    }

    /** When the song [heard], [length] long, should be over, heard [at] that far into it. */
    private fun endOf(heard: Heard.Song, length: Long, at: Long) = (heard.startedAtMs ?: now()) + ((length - at) / heard.speed).toLong()

    /**
     * How long until the next listen: a little after the song [heard] should be over, as the next one has
     * started by then, or a while when its length isn't known.
     */
    private fun untilOver(heard: Heard.Song): Long {
        val end = endOf(heard) ?: return MainViewModel.BY_EAR_UNKNOWN_MS
        return (end - now() + MainViewModel.BY_EAR_AFTER_MS).coerceIn(MainViewModel.BY_EAR_SOONEST_MS, MainViewModel.BY_EAR_LATEST_MS)
    }

    /**
     * Shows the song heard in what an app plays, as a pasted link would, when it's safe to. With none heard
     * when it can't be named by ear, what Crosstune once took it for, a song by its title alone, opens as
     * that did, card and player, as the user asks for it, never by itself. Else, the player on what the app
     * plays, as it names it.
     */
    fun openPlayingUnnamed() {
        val playing = uiState.playingUnnamed ?: return
        confirmedRadioQueue(playing.playing)?.song?.let { return showSong(it) }
        playing.heard?.let { heard ->
            if (opens(heard)) return showHeard(heard, lyrics = false, byPhone = true, checked = null)
            // No longer where it could be, the bar no longer shows it either.
            if (!fits(heard)) forgetHeardByEar()
        }
        if (!playing.playing.reportsState) return peekPlayingUnnamed()
        val song = playing.playing.asSong?.takeIf { cantName(playing.playing) } ?: return peekPlayingUnnamed()
        if (uiState.result?.let { sameSong(it, song) } != true) showSong(song)
        if (uiState.player?.song != song) openPlayer(song, playing.playing.app, null)
    }

    /**
     * Whether what [unnamed] plays can't be named by ear now: it plays away from the phone, nothing can hear it, or the
     * last listen to it named no song. The phone's own sound is heard when it's shared, or, with the microphone
     * allowed, through Android's own, the way the visuals hear it, on a TV and through headphones too.
     */
    private fun cantName(unnamed: Unnamed): Boolean {
        val ears = mayCapture() || mayCalibrate()
        return unnamed.away || !ears || unheardByEar
    }

    /**
     * Whether a tap opens the song [heard], as opening the wrong song is worse than opening none: only
     * while it's known to be still on ([fits]), and not when only the microphone heard it, as that may be
     * another song in the room.
     */
    private fun opens(heard: Heard.Song) = !heard.inRoom && fits(heard)

    /**
     * Whether where the song [heard] should be now is inside it, which takes its length: from where in it it was
     * heard, on by as much as the app's clock went since, when it said where it was then and says now. When it said
     * neither, by the time gone by, as the bar's own timer goes ([endOf]). When it said only one, as while its follow
     * starts over, what plays can't be told from the song heard, so it isn't.
     */
    private fun fits(heard: Heard.Song): Boolean {
        val length = heard.metadata.lengthMs ?: return false
        val at = heard.offsetMs ?: return false
        val from = heardFrom?.takeIf { it.heard === heard }
        val clock = uiState.playingUnnamed.followingForHearing?.clock
        val appAt = from?.appAtMs
        if (from == null || appAt == null || clock == null) return appAt == null && clock == null && now() < endOf(heard, length, at)
        return (at + (clock.positionAt(now()) - appAt) / from.appSpeed * heard.speed).toLong() in 0 until length
    }

    /** The player on what an app plays with no song named, as the app names it, with its buttons, as a swipe up from the bar opens it. */
    fun peekPlayingUnnamed() {
        val unnamed = uiState.playingUnnamed?.playing ?: return
        openPlayer(unnamed.played, unnamed.app, unnamed)
    }

    private fun showPlayingNow() {
        // A song another app paused isn't offered over what an app plays now, even with no song named, as a
        // station; over what says nothing a song could be read from, as a vlog, it is, as Crosstune always had it.
        val song = heardNow ?: followedNow?.first?.takeIf { uiState.playingUnnamed?.playing?.said != true }
        uiState = uiState.copy(playingNow = song?.let { NowPlaying(it, followedNow?.takeIf { (followed) -> followed == song }?.second) })
    }

    /**
     * Opens the player on the song playing now, which then stays in sight. Its card is shown under
     * the player, so its link, Copy and Share are a swipe down away.
     */
    fun openPlayingNow() {
        val now = uiState.playingNow ?: return
        val song = withCollectionTrackAlbum(now.song)
        if (uiState.result?.let { sameSong(it, song) } != true) showSong(song)
        if (uiState.player?.song != song) openPlayer(song, now.following?.appPackage, null)
    }

    /** The player on the song playing now, alone, as a swipe up from the bar opens it before it's let go. */
    fun peekPlayingNow() {
        val now = uiState.playingNow ?: return
        openPlayer(withCollectionTrackAlbum(now.song), now.following?.appPackage, null)
    }

    /** A player may name the track opened from its collection and leave the album out. */
    private fun withCollectionTrackAlbum(song: MusicMetadata): MusicMetadata {
        if (song.album != null) return song
        val id = RecordingKey.trackIdentity(song.url) ?: return song
        val album = uiState.result?.tracks?.firstNotNullOfOrNull { track ->
            track.album?.takeIf { RecordingKey.trackIdentity(track.url) == id }
        } ?: return song
        return song.copy(album = album)
    }

    /** Pauses the song playing now, or plays it again: as its button shows, playing when its app doesn't say where it is. */
    fun playingNowPlayPause() {
        val bar = onTheBar() ?: return
        playback?.playPause(bar.song, bar.following?.clock?.playing == false, bar.app, bar.session)
    }

    fun playingNowSkip() {
        val bar = onTheBar() ?: return
        playback?.skip(bar.song, true, bar.app, bar.session)
        movedOn(bar.app)
    }

    /**
     * What the bar's buttons are for: the song playing now, or what an app plays with no song named, as the app
     * names it, asked of that app by package, so they reach it whatever it calls it, even nothing.
     */
    private class BarTarget(val song: MusicMetadata, val following: Following?, val app: String?, val session: Int?)

    private fun onTheBar(): BarTarget? =
        uiState.playingNow?.let { BarTarget(it.song, it.following, null, it.following?.session) }
            ?: uiState.playingUnnamed?.takeIf { it.canControl }?.let { BarTarget(it.playing.played, it.following, it.playing.app, it.playing.session) }

    /**
     * Shows [song] as a result, like a pasted link, by the Shazam page [appleMusicId] names when it's
     * known. The player's own song's card goes under it; any other song takes the player's place.
     */
    fun showSong(song: MusicMetadata) = showSong(song, null, null)

    private fun showSong(song: MusicMetadata, appleMusicId: String?, checked: CheckedPlayerSong?) {
        val input = appleMusicId?.let { MusicLinks.parse("https://www.shazam.com/song/$it") } ?: MusicLinks.recognizedSong(song)
        uiState = uiState.copy(linkText = (input as? LinkInput.RecognizedSong)?.text ?: (input as LinkInput.Link).link.url)
        searchAndRecent.resolve(input, openWhenReady = false, underPlayer = uiState.player?.let { sameSong(it.song, song) } == true, checked = checked)
    }

    private fun showHeard(heard: Heard.Song, lyrics: Boolean, byPhone: Boolean, checked: CheckedPlayerSong?) {
        TimingLog.note("recognized ${heard.offsetMs} at ${heard.startedAtMs} match ${heard.matchId} received ${now()} speed ${heard.speed} length ${heard.metadata.lengthMs}")
        retryListens = false
        showSong(heard.metadata, heard.appleMusicId, checked)
        alongByPhone = byPhone
        // Once it's shown, as showing it forgets what was heard for whatever was shown before.
        onSongHeard(heard)
        // Asked for its words, they open straight away, and keep listening along, song after song.
        if (lyrics) showLyricsFor(heard.metadata)
    }

    fun stopListening() {
        searchAndRecent.cancelJob()
        uiState = uiState.copy(listening = false)
    }

    private fun showListenError(error: AppError) {
        uiState = uiState.copy(error = error, canRetry = error.canRetry)
        if (error == AppError.RECOGNITION_UNAVAILABLE) effectChannel.trySend(Effect.RecognizeElsewhere)
    }

    companion object {
        private const val QUEUE_SONG_UNKNOWN_MS = 90_000L
        private const val QUEUE_SONG_MARGIN_MS = 10_000L
    }
}

package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Manages play queues, starting playback in music apps, ad/left watches, and the player overlay and controls. */
internal class PlayerSession(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val matcher: ExactMatcher,
    private val lyricsFinder: LyricsFinder?,
    private val playback: PlaybackSource?,
    private val interception: LinkInterception,
    private val now: () -> Long,
    private val lookAhead: Boolean,
    private val playQueue: PlayQueue?,
    private val queueOrder: QueueOrder?,
    private val sleepTimer: SleepTimer?,
    private val qobuzNumbers: QobuzNumbers?,
    private val effectChannel: Channel<Effect>,
    private val oneTapFixes: OneTapFixes,
    private val appSettings: AppSettings,
    private val searchAndRecent: SearchAndRecent,
    private val playingNow: PlayingNow,
    private val streamLead: Flow<Any?>,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    private val asPlayed: (MusicMetadata) -> MusicMetadata,
    private val keptWords: (String, MusicMetadata) -> KeptWords?,
    private val lookUpAhead: (LyricsFinder, String, MusicMetadata) -> Deferred<LyricsFinder.FirstLook>,
    private val nextPaused: () -> Boolean,
    private val playerFollowing: (MusicMetadata, Following, PlaybackClock?) -> Following,
    private val streamLeadFor: (MusicMetadata, Following) -> Long?,
    private val wordsGoOnTo: (Heard.Song) -> Unit,
    private val showLyricsFor: (MusicMetadata, Boolean) -> Unit,
    private val systemDispatcher: CoroutineDispatcher,
    private val coverSound: CoverSound?
) {
    private var uiState by screen

    private var trackJob: Job? = null

    /** Waiting for the song an app was opened on, and any ads it plays first, to come back to it then. */
    private var adJob: Job? = null

    /**
     * What each app was seen to go on to play for a link, by the name it gives it. Asked for that link again while still
     * on it, an app may do nothing, as YouTube Music does, so there's no change to see.
     */
    private val playedAs = mutableMapOf<Pair<String, String>, MusicMetadata>()

    private var leftJob: Job? = null

    /** Apps already seen to keep playing behind Crosstune, so [watchLeft] need not undo a user's pause there. */
    private val backgroundApps = mutableSetOf<String>()

    private var playerJob: Job? = null
    private var peekJob: Job? = null

    /** How many plays are taking the sound for their covers now. */
    private var takingSound = 0

    /** Crosstune no longer covers the app playing, closed or back in sight itself. */
    fun uncover() {
        uiState = uiState.copy(coveringApp = false)
        // Not while it's being taken for a cover about to come up: this is then the end of one before, or of none.
        if (takingSound == 0) coverSound?.letGo()
    }

    /**
     * The phone's own sound is taken before an app is covered, while Crosstune's still in front, and kept until
     * the cover goes: under it Android can't be asked, as the ask opens a screen over the app, and one that only
     * plays in front then stops. Already covering, it's kept as it is.
     */
    private suspend fun hearUnderCover() {
        val sound = coverSound?.takeIf { !uiState.coveringApp } ?: return
        takingSound++
        try {
            withContext(systemDispatcher) { sound.keep() }
        } catch (canceled: CancellationException) {
            // The play given up meanwhile, no cover comes to let go of it.
            sound.letGo()
            throw canceled
        } finally {
            takingSound--
        }
    }

    /** YouTube can name an ad first and give just the video's title when the song comes back. */
    internal class BeforeAd(val song: MusicMetadata) {
        val untilMs: Long = SystemClock.elapsedRealtime() + MainViewModel.ADS_MS
    }

    fun cancelLeftWatch() {
        leftJob?.cancel()
    }

    fun cancelTrackWork() {
        qobuzNumbers?.off()
        trackJob?.cancel()
        trackJob = null
        uiState = uiState.copy(queueProgress = null, isMatching = false)
    }

    suspend fun playOn(source: PlaybackSource, song: MusicMetadata, app: String?, session: Int?, mayPlay: () -> Boolean) {
        if (!mayPlay() || source.resume(song, app, session) || !mayPlay()) return
        if (uiState.canFloatOverApps) {
            hearUnderCover()
            uiState = uiState.copy(coveringApp = true)
        }
        if (!source.bringToFront(song, app, session, mayPlay)) uncover()
    }

    /**
     * Plays the result's songs in YouTube Music or YouTube, as one queue of the first [MainViewModel.MAX_QUEUE],
     * which is all YouTube takes; [playQueue] plays a longer list on from there. In an app that takes
     * no list, they play song by song. [shuffled], the whole list is shuffled first, as the app would
     * only shuffle the part it was given.
     */
    fun playAll(shuffled: Boolean) {
        val destination = uiState.resultDestination
        val service = destination.matchService ?: return
        val all = uiState.result?.tracks.orEmpty().let { if (shuffled) it.shuffled() else it }
        val name = uiState.result?.title
        if (service.playsSongBySong) return playSongBySong(all, service, destination, name)
        val tracks = all.take(MainViewModel.MAX_QUEUE)
        cancelTrackWork()
        scope.launchKept({ trackJob = it }) {
            uiState = uiState.copy(queueProgress = 0 to tracks.size)
            try {
                val queue = matcher.youtubeQueue(service, tracks) { looked -> uiState = uiState.copy(queueProgress = looked to tracks.size) }
                if (queue == null) return@launchKept appSettings.showError(AppError.NOT_FOUND)
                // In Crosstune's player, as one song plays, from the list's first song found.
                val app = destination.packageName
                val first = queue.songs.first()
                openPlayer(first, app, queue.url, played = false, unnamed = null, session = null, wordsBackUntilMs = null, beforeAd = null)
                // Before the app's asked, so what it played until then isn't taken for the list's start.
                playOn(all, service, destination, queue, name)
                val asked = app != null && playback?.playList(app, queue.url, mustStart = true) == true
                if (!playThere(first, app, queue.url, asked, exact = true, list = true)) {
                    effectChannel.send(searchAndRecent.opening(queue.url, app, finishAfterOpen = false, song = first))
                }
            } finally {
                if (isActive) uiState = uiState.copy(queueProgress = null)
            }
        }
    }

    /**
     * Plays [tracks] in the app [destination] is, which takes no list, one after another: the first
     * asked for here, with the player on it, and [playQueue] asking for each next one as the one before
     * ends. With no app to ask, the first opens there, as it would on its own. An app that plays none
     * asked for is opened on each song's own link instead, coming to the front for it.
     */
    private fun playSongBySong(tracks: List<MusicMetadata>, service: MusicService, destination: Destination, name: String?) {
        val app = destination.packageName ?: return
        val first = tracks.first()
        cancelTrackWork()
        // The old list must not advance while the first song of its replacement is being found.
        if (service.playsAskedSongs) playQueue?.stop()
        scope.launchKept({ trackJob = it }) {
            uiState = uiState.copy(isMatching = true)
            val match = try {
                matcher.lookForList(service, first)
            } finally {
                if (isActive) uiState = uiState.copy(isMatching = false)
            }
            val link = (match as? ExactMatcher.Match.Found)?.url
            if (!service.playsAskedSongs) {
                link ?: return@launchKept openTrack(first, match)
                openPlayer(first, app, link, played = false, unnamed = null, session = null, wordsBackUntilMs = null, beforeAd = null)
                // Before the app's opened, so what it played until then isn't taken for the list's start.
                playQueue?.play(tracks, service, app, 1, listOf(first), name)
                if (!playThere(first, app, link, asked = false, exact = true, list = true)) {
                    playQueue?.stop()
                    effectChannel.send(searchAndRecent.opening(link, app, finishAfterOpen = false, song = first))
                }
                return@launchKept
            }
            openPlayer(first, app, link, played = false, unnamed = null, session = null, wordsBackUntilMs = null, beforeAd = null)
            if (playback?.startFirstTrack(first, app, link) == true) {
                playQueue?.play(tracks, service, app, 1, listOf(first), name)
            } else {
                closePlayer()
                if (link == null) openTrack(first)
                else effectChannel.send(searchAndRecent.opening(link, app, finishAfterOpen = false, song = first))
            }
        }
    }

    private suspend fun PlaybackSource.startFirstTrack(song: MusicMetadata, app: String, link: String?): Boolean {
        if (!playSong(song, app, link, mustStart = true)) return false
        val requested = RecordingKey.tidalMediaId(link) ?: return true
        // TIDAL can still report the old edition as playing until it processes the command.
        val sessions = plays(app)
        if (!RecordingKey.anotherTidalTrack(sessions.first()?.song?.recordingId, link)) return true
        return withTimeoutOrNull(MainViewModel.LOAD_SONG_MS) {
            sessions.first { it?.playing == true && it.song.recordingId == "$app:$requested" }
        } != null
    }

    /** Plays the rest of [tracks], the list called [name], on in the app [destination] is, after [queue], their first [MainViewModel.MAX_QUEUE]. */
    suspend fun playOn(tracks: List<MusicMetadata>, service: MusicService, destination: Destination, queue: YouTubeQueue, name: String?) {
        playQueue?.play(tracks, service, destination.packageName ?: return, MainViewModel.MAX_QUEUE, queue.songs, name)
    }

    /** Opens one of a playlist's songs where the result goes, matched like a song of its own. */
    fun openTrack(track: MusicMetadata) = openTrack(track, null)

    /** When Play all already asked for the first song, opening its search must not start another lookup. */
    private fun openTrack(track: MusicMetadata, previous: ExactMatcher.Match?) {
        val destination = uiState.resultDestination
        cancelTrackWork()
        scope.launchKept({ trackJob = it }) {
            // A song from a playlist on the same service is opened by its own link.
            track.url?.takeIf { destination.matchService != null && MusicLinks.serviceFor(it) == destination.matchService }?.let { url ->
                effectChannel.send(searchAndRecent.opening(destination.adapt(url).forSharing(), destination.packageName, finishAfterOpen = false, song = track))
                return@launchKept
            }
            // YouTube and YouTube Music play the same videos, so one opens as itself in the other.
            track.url?.let { MusicLinks.linkFor(it) }?.youtubeVideoOn(destination.matchService)?.let { url ->
                effectChannel.send(searchAndRecent.opening(destination.adapt(url).forSharing(), destination.packageName, finishAfterOpen = false, song = track))
                return@launchKept
            }
            val match = destination.matchService?.takeIf { uiState.exactMatch }?.let { service ->
                if (previous != null) return@let previous
                uiState = uiState.copy(isMatching = true)
                try {
                    matcher.lookFor(service, track)
                } finally {
                    if (isActive) uiState = uiState.copy(isMatching = false)
                }
            }
            val exactUrl = (match as? ExactMatcher.Match.Found)?.url
            val url = exactUrl?.let(destination::adapt) ?: destination.searchUrl(searchQuery(track))
            val service = destination.matchService
            // Not found there, as opposed to no answer, e.g. offline, which just searches.
            if (match == ExactMatcher.Match.Missing && service != null && canBeMissing(service, track)) {
                return@launchKept searchAndRecent.openMissing(track, track.url?.let(MusicLinks::linkFor), destination, url, finishAfterOpen = false)
            }
            effectChannel.send(searchAndRecent.opening(url.forSharing(), destination.packageName, finishAfterOpen = false, song = track))
        }
    }

    /**
     * Has the song's app play it in the background, in Crosstune's player; opened on the song and left again
     * when it can't be asked, as Spotify. A tap can open a search if that's the only link. Autoplay stays on the card
     * when the app wouldn't play anything from the search.
     */
    fun playResult(tapped: Boolean) {
        qobuzNumbers?.off()
        val destination = uiState.resultDestination as? Destination.Service ?: return
        appSettings.adoptDefault(destination)
        if (uiState.result == null) return
        searchAndRecent.clearPendingPlay()
        // On a TV the song's words cover the app it plays in, which Android has to let them first.
        if (uiState.phone == Phone.TV && !uiState.canFloatOverApps) {
            // Allowed now, which only the activity looks up again when it resumes, so play goes on knowing it.
            if (!oneTapFixes.fix(OneTapFix.FLOAT) { appSettings.setCanFloatOverApps(true); playResult(tapped) }) oneTapFixes.fixSteps(listOf(Need.Float))
            return
        }
        searchAndRecent.replaceHandingOver {
            uiState = uiState.copy(playingResult = true)
            try {
                val link = searchAndRecent.prepareDestination(destination) ?: return@replaceHandingOver
                val song = uiState.result ?: return@replaceHandingOver
                playPreparedSong(song, destination, link, tapped)
            } finally {
                uiState = uiState.copy(playingResult = false)
            }
        }
    }

    private suspend fun playPreparedSong(song: MusicMetadata, destination: Destination.Service, link: String, tapped: Boolean) {
        val source = playback
        val app = destination.packageName
        // Already in that app, playing or paused, it carries on from where it is.
        val there = source?.takeIf { it.hasAccess() }?.let { playingNow.followResultSession(it, song, app, link).first() }
        if (there != null) {
            openPlayer(song, there.appPackage, link, played = false, unnamed = null, session = there.session, wordsBackUntilMs = null, beforeAd = null)
            if (!there.clock.playing) source.playPause(song, true, there.appPackage, there.session)
            return
        }
        val exact = uiState.destinationUrls[destination]?.exact != false
        val service = destination.service
        // Spotify can't play a search. Leave the Search button on the card unless the user already pressed Play.
        if (!service.playsAskedSongs && !exact) {
            if (tapped) effectChannel.send(searchAndRecent.opening(link, app, finishAfterOpen = false, song = song))
            return
        }
        openPlayer(song, app, link, played = false, unnamed = null, session = null, wordsBackUntilMs = null, beforeAd = null)
        // Other apps can be asked by name. YouTube Music needs its own exact link, and Spotify is opened on it.
        val asked = service.playsAskedSongs && (exact || service != MusicService.YOUTUBE_MUSIC) &&
            source?.playSong(song, app, link, mustStart = true) == true
        if (!playThere(song, app, link, asked, exact, list = false)) {
            searchAndRecent.open(destination, finishAfterOpen = false, tapped = true, preparedUrl = link)
        }
    }

    /**
     * [song] playing in [app], with the player on it, once [app] was [asked] to play it in the background: seen to play it
     * there, or with no way to see, that's that, as an app may say yes and not play it. An app that couldn't be asked is
     * opened on its [exact] [link], and, when Crosstune can see it play there, left again once it does, as practice does,
     * unless it wouldn't play in the background, where it would stop. Seen not to play it there, it's left in front, with
     * the player closed, and the rest of a [list] isn't played on. False, with the player closed, when it could be neither.
     */
    private suspend fun playThere(song: MusicMetadata, app: String?, link: String, asked: Boolean, exact: Boolean, list: Boolean): Boolean {
        leftJob?.cancel()
        adJob?.cancel()
        val source = playback?.takeIf { it.hasAccess() }
        if (asked && (source == null || playsAsAsked(source, song, app, link, exact))) return true
        if (source == null || !exact || app == null) return false.also { closePlayer() }
        val mayComeBack = source.unlockGuard()
        notePlayingInBackground(source, app)
        if (!openWatched(source, song, app, link)) return false.also { closePlayer() }
        val holdStart = HoldStart(now)
        // Kept as the wait after the ads is, so closing the player meanwhile, with Back or another link, ends this one too.
        val (seen, busy) = coroutineScope { asyncKept({ adJob = it }) { seenPlayingOrBusy(source, song, app, link, holdStart) }.await() }
        if (!busy) return true.also { leftOrNot(source, seen, song, app, list, mayComeBack) }
        // Still on something else, as the ads YouTube without Premium plays first, it's left there, or covered, until the
        // song's on: left during an ad, it might stop, and that's no song to see stop and bring it back for.
        scope.launchKept({ adJob = it }) {
            leftOrNot(source, seenPlaying(source, song, app, link, holdStart, withinMs = MainViewModel.ADS_MS), song, app, list, mayComeBack)
        }
        return true
    }

    /**
     * Left once it plays [song], not once it shows it: YouTube Music, left before it starts, never does. Never [seen]
     * playing, as Apple Music signed out, it stays in front, where it says why, and the player and a [list] to play on go.
     */
    private fun leftOrNot(back: PlaybackSource, seen: Seen?, song: MusicMetadata, app: String, list: Boolean, mayComeBack: () -> Boolean) {
        if (seen == null) {
            // Out from under the cover, which would hide why.
            uncover()
            closePlayer()
            if (list) playQueue?.stop()
            return
        }
        // Locked meanwhile, nobody's looking any more, as for a list's later song.
        if (!mayComeBack()) return
        val following = seen.following
        // The hold gives the state that started it. Read the app now, before our return can stop it.
        val before = following?.let { lastLookIn(back, song, app, it.session) }
        val hadStarted = before?.playing == true
        if (!mayComeBack()) return
        back.comesBack()
        val watched = following?.takeIf { shouldWatchLeft(back, app, before, it) } ?: return
        watchLeft(song, watched.appPackage, watched.session, hadStarted, mayComeBack)
    }

    private fun notePlayingInBackground(source: PlaybackSource, app: String) {
        if (uiState.coveringApp) return
        source.nowPlaying()?.takeIf { !it.ad }?.app?.takeIf { sameApp(app, it, interception::isInstalled) }?.let { backgroundApps += it }
    }

    private fun shouldWatchLeft(back: PlaybackSource, app: String, before: PlaybackMatch?, following: Following): Boolean {
        if (before?.paused == true || following.appPackage in backgroundApps) return false
        return back.comesBackByItself() && !back.playsOnlyInFront(app)
    }

    private fun lastLookIn(source: PlaybackSource, song: MusicMetadata, app: String, session: Int): PlaybackMatch? =
        source.matching(song).firstOrNull {
            it.session == session && sameApp(app, it.app, interception::isInstalled) && it.following?.ad == false
        }

    /**
     * Whether [app], asked for [song], was seen to play it. Someone else's song it stopped when there's no [exact] link to take over.
     * An ad under the song's name counts: the app has the song, and nothing leaves it.
     */
    private suspend fun playsAsAsked(source: PlaybackSource, song: MusicMetadata, app: String?, link: String, exact: Boolean): Boolean {
        // Played in that app, not another that has it too.
        val seen = seenPlaying(source, song, app, link, holdStart = null, withinMs = MainViewModel.LOAD_SONG_MS) ?: return false
        val cover = coverIn(seen, song, app) ?: return true
        if (!exact) source.playPause(cover, false)
        return false
    }

    /** [app] opened on [song]'s [link], watched from before that if Qobuz's, as it can stay on a loading page there. */
    private suspend fun openWatched(source: PlaybackSource, song: MusicMetadata, app: String, link: String): Boolean {
        if (uiState.canFloatOverApps && (uiState.phone == Phone.TV || source.playsOnlyInFront(app))) hearUnderCover()
        val pending = if (MusicService.ofOwnApp(app) == MusicService.QOBUZ) qobuzNumbers?.prepare(song, app, link) else null
        return source.openSong(app, link).also { pending?.started(it) }
    }

    /**
     * What [app], asked by name, was [seen] to play when it's someone else's song. It plays what comes first in its search,
     * which can be a cover: Qobuz played tribute albums for Despacito and Gangnam Style. It may also play on from what it
     * was left on as it wakes. An app's other name for the artist only has it opened on the song's link, which plays the same song.
     */
    private fun coverIn(seen: Seen, song: MusicMetadata, app: String?): MusicMetadata? {
        // YouTube Music is asked by its own link, not by name, and its artists are often the channel's.
        if (seen.following != null || MusicService.ofPackage(app) == MusicService.YOUTUBE_MUSIC) return null
        return seen.playing?.metadata?.takeUnless { SongNames.sameArtist(it.artist, song.artist) }
    }

    /**
     * What [app], opened on [song], is seen to do with it, see [seenPlaying], and, not seen to play it, whether it played
     * anything else meanwhile. Playing an ad first, YouTube without Premium names it the ad's way, or nothing, and gets
     * to the song once it's over, even with nothing to say for a moment in between. Spotify's free plan marks its ad as one,
     * and names nothing it plays meanwhile. Paused, or still on the song it was on before, it isn't getting anywhere.
     */
    private suspend fun seenPlayingOrBusy(source: PlaybackSource, song: MusicMetadata, app: String?, link: String, holdStart: HoldStart): Pair<Seen?, Boolean> {
        val over = uiState.player?.over
        val busy = app?.let {
            combine(source.plays(it), source.unnamedUpdates(), source.adUpdates(it)) { plays, unnamed, ad ->
                ad || plays?.takeIf { now -> now.playing }?.song?.let { played -> over == null || !sameSong(played, over) } == true ||
                    unnamed != null && sameApp(it, unnamed.app, interception::isInstalled)
            }
        }
        return seenOrBusy(busy, app?.let(source::adUpdates), holdStart.play) { seenPlaying(source, song, app, link, holdStart, withinMs = START_SONG_MS) }
    }

    /** What an app was seen doing with a song it was asked for: playing it as that song, or something it calls otherwise. */
    private class Seen(val following: Following?, val playing: Heard.Song?, val canLearn: Boolean)

    /** The first song seen playing after this open, shared by the wait before and the wait after any ads. */
    private class HoldStart(now: () -> Long) {
        lateinit var song: Watched

        /** How long the song's played across both waits, and whether it was paused too early to count, see [HeldPlay]. */
        val play = HeldPlay<Watched>(now)

        fun remember(value: Watched) {
            if (!::song.isInitialized) song = value
        }
    }

    /**
     * What [app] is seen, [withinMs], to do: to have [song], or, whatever the app names it, to have gone on to play
     * something other than what it played when asked. Null if neither. With a [holdStart], the song has to play, and either
     * has to stay so for [SONG_HELD_MS], with no ad and no break: the song itself playing or paused, the other one
     * playing, or paused with the app's own session still on it, see [stillIn]. Without one, being seen is enough.
     */
    private suspend fun seenPlaying(
        source: PlaybackSource, song: MusicMetadata, app: String?, link: String, holdStart: HoldStart?, withinMs: Long
    ): Seen? {
        val over = uiState.player?.over
        val seen = { following: Following?, playing: Heard.Song? ->
            if (following != null) {
                sameApp(app, following.appPackage, interception::isInstalled) && !RecordingKey.anotherTidalTrack(following.recording, link)
            } else playing != null && !RecordingKey.anotherTidalTrack(playing.metadata.recordingId, link) && startedAsked(playing, app, over, link)
        }
        val held = withTimeoutOrNull(withinMs) {
            val both = combine(source.follow(song), source.nowPlayingUpdates(), ::Pair)
            // Played, then on it for a moment, paused or not: Spotify says an ad's playing state under the next song's name a
            // moment before it marks the ad. A pause too early in Spotify won't let that mark arrive, see [playBeforePauseMs].
            if (holdStart != null) {
                both.firstHeldSong(app?.let(source::plays) ?: flowOf(null), seen, holdStart, MusicService.ofPackage(app).playBeforePauseMs())
            } else {
                both.first { (following, playing) -> seen(following, playing) }.let { (following, playing) -> Seen(following, playing, canLearn = true) }
            }
        } ?: return null
        // Seen to go on to it from another song, that's what the app calls the song at that link. Not from nothing, as an
        // app may show what it played last a moment first. Nor a later song that replaced the first song in the hold.
        val wentOn = held.playing?.takeIf { held.canLearn && held.following == null && over != null && !sameSong(it.metadata, over) }
        if (app != null && wentOn != null) playedAs[app to link] = wentOn.metadata
        return held
    }

    /**
     * The first of these [seen] to play and stay on for [SONG_HELD_MS], with no ad and no break, see [seenPlaying]; a song
     * named only the app's way also stays on while paused, as long as the app's session [plays] it, see [stillIn].
     */
    private suspend fun Flow<Pair<Following?, Heard.Song?>>.firstHeldSong(
        plays: Flow<AppPlays?>, seen: (Following?, Heard.Song?) -> Boolean, holdStart: HoldStart, playBeforePauseMs: Long
    ): Seen {
        val held = stillIn(plays).firstHeld(
            SONG_HELD_MS,
            keeps = { seen(it.following, it.named) && it.following?.ad != true },
            starts = { value -> value.following?.let { it.clock.playing } ?: (value.playing != null) },
            same = ::sameHeldSong,
            playBeforePauseMs = playBeforePauseMs,
            onStarted = holdStart::remember,
            play = holdStart.play
        )
        return Seen(held.following, held.playing, canLearn = sameHeldSong(holdStart.song, held))
    }

    /** The song [following] by its own name, what [playing] plays, and the song still [named] when paused. */
    private class Watched(val following: Following?, val playing: Heard.Song?, val named: Heard.Song?)

    private fun sameHeldSong(start: Watched, now: Watched): Boolean {
        val followed = start.following
        if (followed != null) return now.following?.let { it.appPackage == followed.appPackage && it.session == followed.session } == true
        return now.following == null && start.playing?.let { old ->
            now.named?.let { it.app == old.app && it.session == old.session && sameSong(it.metadata, old.metadata) }
        } == true
    }

    /**
     * Each of these, with the song last seen playing that the app's own session, as [plays] gives it, is still on. A song
     * the app names its own way is named only while it plays, so paused, only the app's session still has it (Issue #1395).
     * Not one that ended, nor another song it went on to.
     */
    private fun Flow<Pair<Following?, Heard.Song?>>.stillIn(plays: Flow<AppPlays?>): Flow<Watched> =
        combine(this, plays, ::Pair).runningFold(null) { before: Watched?, (now, inApp) ->
            val still = before?.named?.takeIf { inApp?.keeps(it) == true }
            Watched(now.first, now.second, now.second ?: still)
        }.filterNotNull()

    private fun AppPlays.keeps(named: Heard.Song): Boolean =
        !ended && !ad && session != null && session == named.session && sameSong(song, named.metadata)

    /**
     * An app that stops as Crosstune comes back over it may only play in front. Play it on once, covered if
     * needed, but only in the same app and session that had the song. A pause from Crosstune ends the watch.
     *
     * A song still loading has [MainViewModel.LOAD_SONG_MS] to play, then [START_MS] to stop. If it was already playing just before
     * the return, count a stop on the first look too. A stopped session must still have the song to play on.
     */
    private fun watchLeft(song: MusicMetadata, app: String?, session: Int, hadStarted: Boolean, mayPlay: () -> Boolean) {
        leftJob?.cancel()
        val source = playback ?: return
        if (uiState.coveringApp) return
        scope.launchKept({ leftJob = it }) {
            // The player can follow the song elsewhere after a session goes away. This watch cannot.
            val states = source.follow(song, app, session)
                .map { it?.takeIf { it.appPackage == app && it.session == session } }.produceIn(this)
            val updates = states.receiveAsFlow()
            val playing = hadStarted || withTimeoutOrNull(MainViewModel.LOAD_SONG_MS) { updates.first { it == null || it.clock.playing } } != null
            val stopped = if (playing) {
                withTimeoutOrNull(START_MS) {
                    // YouTube can report STOPPED with the song still in its session. A session that actually
                    // lost the song can't play it on. An ad under the song's name isn't a stop.
                    updates.first { it == null || !it.clock.playing && !it.ad && !it.loading } != null ||
                        source.matching(song).any { it.app == app && it.session == session }
                }
            } else {
                false
            }
            states.cancel()
            if (stopped == true) {
                qobuzNumbers?.off()
                playOn(source, song, app, session, mayPlay)
            } else if (stopped == null) {
                noteBackgroundPlay(source, song, app, session, mayPlay)
            }
        }
    }

    private fun noteBackgroundPlay(source: PlaybackSource, song: MusicMetadata, app: String?, session: Int, mayPlay: () -> Boolean) {
        if (app == null || !mayPlay()) return
        val stillPlaying = source.matching(song).any {
            it.app == app && it.session == session && it.following?.clock?.playing == true && !it.following.ad
        }
        if (stillPlaying) backgroundApps += app
    }

    /** Opens the player on [song], asked of [app] at [link], and follows it there as it plays; [unnamed] when it names no song. */
    fun openPlayer(
        song: MusicMetadata,
        app: String?,
        link: String?,
        played: Boolean,
        unnamed: Unnamed?,
        session: Int?,
        wordsBackUntilMs: Long?,
        beforeAd: BeforeAd?
    ) {
        // The app may be on another song as it's asked, which isn't the one it goes on to play.
        val over = playback?.takeIf { !played && it.hasAccess() }?.nowPlaying()?.takeIf { sameApp(app, it.app, interception::isInstalled) }?.metadata
        val stationApp = unnamed?.takeUnless { it.reportsState }?.let { it.label ?: it.app }
        uiState = uiState.copy(
            player = PlayerState(song, app, link, played = played, over = over, songless = unnamed != null, stationAppLabel = stationApp, session = session, wordsBackUntilMs = wordsBackUntilMs),
            canFollowApps = playback?.hasAccess() == true
        )
        followPlayer(beforeAd)
        peekWords()
    }

    /**
     * The player's song's words, for the line being sung under its buttons: as they were shown, or
     * looked up as the song's card looks them up ahead, which opening them then shares.
     */
    private fun peekWords() {
        peekJob?.cancel()
        // What names no song has no words to look up.
        val song = uiState.player?.takeIf { !it.songless }?.song ?: return
        val asked = asPlayed(song)
        val key = RecordingKey.ofWords(asked)
        keptWords(key, asked)?.let { words ->
            if (words.canPreview == true) return showPeek(song, words.lines, words.lyrics, words.timedByEar)
            if (words.canPreview == false) return
        }
        val finder = lyricsFinder?.takeIf { lookAhead && asked.type == ItemType.TRACK && asked.artist.isNotBlank() } ?: return
        val look = lookUpAhead(finder, key, asked)
        scope.launchKept({ peekJob = it }) {
            val result = look.await()
            val words = result.lyrics as? LyricsFinder.Lyrics.Found ?: return@launchKept
            if (!result.fallback && !words.markedInstrumental) showPeek(song, words.lines, words.words, byEar = false)
        }
    }

    /** Refresh the player's preview from the lyrics shown when the user returns to it. */
    fun showPeekAfterLyrics(song: MusicMetadata, lines: List<LyricLine>, words: String, byEar: Boolean) {
        peekJob?.cancel()
        showPeek(song, lines, words, byEar)
    }

    /** [lines] under [song]'s player, while it shows it, timed [byEar] or not; words that aren't timed show their first line. */
    private fun showPeek(song: MusicMetadata, lines: List<LyricLine>, words: String, byEar: Boolean) {
        // The cover can arrive while these words load; it does not change which song they belong to.
        val player = uiState.player?.takeIf { it.song.copy(artworkUrl = null) == song.copy(artworkUrl = null) } ?: return
        val shown = lines.ifEmpty { words.lines().filter { it.isNotBlank() }.take(1).map { LyricLine(0, it) } }
        uiState = uiState.copy(player = player.copy(lines = shown, linesByEar = byEar))
    }

    /**
     * Follows the player's song in its app. Once it played, the next song the app plays takes over,
     * as the words do; not in practice, which moves the app from song to song.
     */
    fun followPlayer(beforeAd: BeforeAd?) {
        playerJob?.cancel()
        playerJob = null
        val opened = uiState.player ?: return
        val source = playback?.takeIf { it.hasAccess() } ?: return
        if (opened.stationOnly) {
            scope.launchKept({ playerJob = it }) { followStationDisplay(source) }
            return
        }
        val song = opened.song
        scope.launchKept({ playerJob = it }) {
            var lastClock: PlaybackClock? = null
            combine(source.follow(song, opened.followApp, opened.session), source.nowPlayingUpdates(), source.unnamedUpdates(), streamLead) { following, playing, unnamed, _ ->
                Triple(following, playing, unnamed)
            }.collect { (following, playing, unnamed) ->
                val player = uiState.player ?: return@collect
                val played = player.played || following?.clock?.playing == true
                // Paused, the app still has the song, maybe by another name, e.g. in its own language; only once it's on another is it the next.
                // Not yet played, the asked app going on to a song is the one asked for, whatever its name there, e.g.
                // in another script or with the artist's name written otherwise, which the app's session can't be matched by.
                val next = playing?.takeIf { (played || startedAsked(it, player.app, player.over, player.link)) && following == null && uiState.practice == null && !sameSong(it.metadata, song) }
                // In the app that plays it, which may not be the one the song before played in.
                if (next != null) return@collect openNext(player, next)
                if (tookUpUnnamed(unnamed, playing, following, played, player, beforeAd)) return@collect
                val previous = lastClock
                if (following != null) lastClock = following.clock
                val shown = following?.let { playerFollowing(song, it, previous) }
                uiState = uiState.copy(player = player.withCurrentCover(playing, unnamed, shown).copy(following = shown, played = played))
            }
        }
    }

    /** A stateless station has no transport to follow. Keep its display only while it is current. */
    private suspend fun followStationDisplay(source: PlaybackSource) {
        source.unnamedUpdates().collect { station ->
            val player = uiState.player?.takeIf { it.stationOnly } ?: return@collect
            if (station == null || station.app != player.app || station.reportsState) {
                closePlayer()
            } else {
                uiState = uiState.copy(player = player.copy(song = station.played, stationAppLabel = station.label ?: station.app, session = station.session))
            }
        }
    }

    /** A bitmap cover can be saved after the song has already reached the player. */
    private fun PlayerState.withCurrentCover(playing: Heard.Song?, unnamed: Unnamed?, following: Following?): PlayerState {
        val current = if (songless) unnamed?.let { it.played to it.app } else playing?.let { it.metadata to it.app }
        val (metadata, packageName) = current ?: return this
        val matches = if (songless) metadata.copy(artworkUrl = song.artworkUrl) == song else sameSong(metadata, song)
        val cover = metadata.artworkUrl?.takeIf {
            matches && sameApp(following?.appPackage ?: app, packageName, interception::isInstalled)
        } ?: return this
        return copy(song = song.copy(artworkUrl = cover))
    }

    /**
     * Opens the player on [next], the song its app went on to. Words that closed to this player as its app went on to
     * what names no song, e.g. an ad or a station's talk, come back with it. Anything else opened since, a song's card or
     * another song, opened another player or none, and in practice no player goes on. Words open over this one follow
     * what plays, so they go on to [next] as well. Out of sight with no words floating, the player keeps
     * them only until [PlayerState.wordsBackUntilMs], see [wordsBackInSight]. The player can look up the words ahead,
     * but they don't open and Crosstune doesn't listen along meanwhile.
     */
    private fun openNext(player: PlayerState, next: Heard.Song) {
        val wordsBack = next.app == player.app && player.wordsBackUntilMs?.let { SystemClock.elapsedRealtime() <= it } == true
        val later = wordsBack && nextPaused()
        openPlayer(
            next.metadata, next.app ?: player.following?.appPackage ?: player.app,
            link = null, played = true, unnamed = null, session = null,
            wordsBackUntilMs = player.wordsBackUntilMs.takeIf { later }, beforeAd = null
        )
        if (wordsBack && !later) wordsGoOnTo(next)
    }

    /** The player's song, which its app went on to while Crosstune was out of sight, gets the words it kept for it, once. */
    fun wordsBackInSight() {
        val player = uiState.player?.takeUnless { it.songless } ?: return
        val untilMs = player.wordsBackUntilMs ?: return
        uiState = uiState.copy(player = player.copy(wordsBackUntilMs = null))
        if (SystemClock.elapsedRealtime() <= untilMs) wordsGoOnTo(Heard.Song(player.song, null, app = player.app))
    }

    /**
     * Shows what the player's own app goes on to once the song has [played], with no named song [playing].
     * A station with no state has no transport to follow. YouTube can give just the video's title through
     * an ad or after it. Keep the song in the first case and bring it back in the second.
     */
    private fun tookUpUnnamed(unnamed: Unnamed?, playing: Heard.Song?, following: Following?, played: Boolean, player: PlayerState, beforeAd: BeforeAd?): Boolean {
        val next = unnamedNext(unnamed, playing, played) ?: return false
        if (stillOnSong(next, following, player.song) || namesByTitleAlone(next, player.song)) return false
        if (beforeAd != null && SystemClock.elapsedRealtime() <= beforeAd.untilMs && namesByTitleAlone(next, beforeAd.song)) {
            openNext(player, Heard.Song(beforeAd.song, null, app = next.app))
        } else {
            // A second ad must not replace the song we can go back to or start its wait again.
            val previous = beforeAd ?: BeforeAd(player.song)
            openPlayer(
                next.played, next.app,
                link = null, played = true, unnamed = next, session = next.session,
                wordsBackUntilMs = player.wordsBackUntilMs, beforeAd = previous
            )
        }
        return true
    }

    /** [unnamed], once the player's song [played], in the player's own app, with no named song [playing] and outside practice. */
    private fun unnamedNext(unnamed: Unnamed?, playing: Heard.Song?, played: Boolean): Unnamed? {
        val app = uiState.player?.let { it.following?.appPackage ?: it.app }
        return unnamed?.takeIf { playing == null && played && uiState.practice == null && it.app == app }
    }

    /**
     * Whether the app is still on [song] while it plays [next]: another session still [following] it, or the player's own
     * session under the song's own name. Only what reports its state can be still on it.
     */
    private fun stillOnSong(next: Unnamed, following: Following?, song: MusicMetadata): Boolean {
        val sameSong = next.session == uiState.player?.session && next.played.copy(artworkUrl = song.artworkUrl) == song
        return next.reportsState && (following != null || sameSong)
    }

    /**
     * Whether [next] is [song] named by its title alone, which the song's own app going on to nothing does: YouTube without
     * Premium, brought back over the ad it plays first, names it so (Issue #1223). Only YouTube, and only what reports its
     * state: another app's item by the same title, as an untagged file's, is what it plays. So is a song taken by its title
     * alone.
     */
    fun namesByTitleAlone(next: Unnamed, song: MusicMetadata): Boolean =
        next.reportsState && MusicService.ofPackage(next.app) == MusicService.YOUTUBE && !song.unnamed && song.artist.isNotBlank() &&
            next.name?.let { SongNames.wholeTitle(it, song.title) } == true

    /**
     * Whether [playing] is what the [app] asked for a song has gone on to play, rather than what it played [over] before; or,
     * still on that, what it was seen to play for the same [link] before.
     */
    private fun startedAsked(playing: Heard.Song, app: String?, over: MusicMetadata?, link: String?): Boolean =
        // An ad under the song's name is no song started: free YouTube Music plays them so.
        app != null && !playing.ad && sameApp(app, playing.app, interception::isInstalled) &&
            (over == null || !sameSong(playing.metadata, over) || link?.let { playedAs[app to it] }?.let { sameSong(playing.metadata, it) } == true)

    fun closePlayer() {
        // Nor brought back to it, or Crosstune to the app, once an ad's over.
        leftJob?.cancel()
        adJob?.cancel()
        // A list plays on, but isn't come back to either.
        playQueue?.leaveBe()
        playerJob?.cancel()
        playerJob = null
        peekJob?.cancel()
        playback?.forgetAsks()
        uiState = uiState.copy(player = null)
    }

    /** Brings the app the player's song plays in forward as it is, which opening the song there would restart. */
    fun openPlayerApp() {
        val player = uiState.player ?: return
        val app = player.following?.appPackage ?: player.app ?: return
        qobuzNumbers?.off()
        effectChannel.trySend(Effect.Show(app, finishAfterOpen = false, saysWhenItFails = false))
    }

    private fun showPlayerSong(song: MusicMetadata) {
        if (uiState.result?.let { sameSong(it, song) } != true) playingNow.showSong(song)
    }

    /**
     * The player's song's card under it, for its menu: looked up once that's opened on a song the
     * card isn't of, e.g. the next one its app went on to, rather than each song as it plays.
     */
    fun playerMenu() {
        val song = uiState.player?.takeIf { !it.songless }?.song ?: return
        showPlayerSong(song)
    }

    /** Closes the player on the song's card, with the apps to open it in over it. */
    fun playerOpenWith() {
        closePlayer()
        uiState = uiState.copy(showDestinationPicker = true, pickerHides = null)
    }

    /** The app the player's buttons ask, by package: for what names no song, its own, whatever it calls it, even nothing; else whichever plays the song. */
    private val PlayerState.askedOf: String? get() = app.takeIf { songless }

    /** The app to follow while its selected session is still available. */
    private val PlayerState.followApp: String? get() = askedOf ?: app.takeIf { session != null }

    /**
     * Plays or pauses the player's song; asked of its app again when it isn't playing it. What names no song has no
     * name to be asked for by, so once its app is on to another, the app plays whatever it has.
     */
    fun playerPlayPause() {
        val player = uiState.player ?: return
        if (player.stationOnly) return
        val following = player.following ?: return run {
            if (player.songless) {
                player.app?.let { playback?.playApp(it, player.session) }
                return
            }
            // Still being asked for, a second ask would start it over.
            if (!uiState.playingResult) scope.launch {
                // On a TV, YouTube lets go of a song once Crosstune is in front, so it's opened on it again, covered.
                if (playback?.playSong(player.song, player.app, player.link) == false && uiState.phone == Phone.TV) {
                    player.app?.let { app -> player.link?.let { hearUnderCover(); playback.openSong(app, it) } }
                }
            }
        }
        playback?.playPause(player.song, !following.clock.playing, player.askedOf, following.session)
    }

    /** Has the app go on to its [next] song, or back to the one before, which the player then shows. */
    fun playerSkip(next: Boolean) {
        val player = uiState.player ?: return
        val following = player.following ?: return
        if (!(if (next) following.canSkipNext else following.canSkipPrevious)) return
        uiState = uiState.copy(player = player.copy(played = true))
        playback?.skip(player.song, next, player.askedOf, following.session)
        playingNow.movedOn(player.app)
    }

    /** Has the app shuffle, or play in order again. */
    fun playerShuffle() {
        val player = uiState.player ?: return
        val shuffles = player.following?.shuffle ?: return
        playback?.shuffle(player.song, !shuffles, player.askedOf, player.following.session)
    }

    /** Has the app repeat the next way, as music apps go round them: not at all, all of its list, then the song. */
    fun playerRepeat() {
        val player = uiState.player ?: return
        val repeats = player.following?.repeat ?: return
        playback?.repeat(player.song, Repeat.entries[(repeats.ordinal + 1) % Repeat.entries.size], player.askedOf, player.following.session)
    }

    /** Presses the app's own like for the player's song. */
    fun playerLike() {
        val player = uiState.player ?: return
        if (player.following?.like == null) return
        playback?.like(player.song, player.askedOf, player.following.session)
    }

    /** Plays the song up next from the session that supplied the row. */
    fun playerPlayQueued(id: Long, session: Int) {
        val player = uiState.player?.takeUnless { it.stationOnly } ?: return
        uiState = uiState.copy(player = player.copy(played = true))
        playback?.playQueued(player.song, id, player.askedOf, session)
        playingNow.movedOn(player.app)
    }

    /** Plays the list on from the song up next at [index], one it still has to ask the app for. */
    fun playerPlayLater(index: Int) {
        val player = uiState.player?.takeUnless { it.stationOnly } ?: return
        val apps = player.following?.upNext.orEmpty().count { it.id != null }
        uiState = uiState.copy(player = player.copy(played = true))
        scope.launch { playQueue?.playFrom(index - apps) }
        playingNow.movedOn(player.app)
    }

    /**
     * Moves the song up next at [from] to [to]: the app's songs among themselves, by the order
     * Crosstune keeps over the app's, and a list's still to ask for among theirs.
     */
    fun playerMoveQueued(from: Int, to: Int) {
        val following = uiState.player?.following ?: return
        val upNext = following.upNext
        val moved = upNext.getOrNull(from) ?: return
        val onto = upNext.getOrNull(to) ?: return
        val apps = upNext.count { it.id != null }
        when {
            moved.id != null && onto.id != null -> queueOrder?.move(following, from, to)
            moved.id == null && onto.id == null -> scope.launch { playQueue?.move(from - apps, to - apps) }
        }
    }

    /** The player's song's card, under it, with its links. */
    fun playerCard() {
        val song = uiState.player?.takeIf { !it.songless }?.song ?: return
        closePlayer()
        showPlayerSong(song)
    }

    /** Pauses the music in [minutes], or once the player's song ends, without them. */
    fun playerSleep(minutes: Int?) {
        val timer = sleepTimer ?: return
        if (minutes != null) return timer.after(minutes)
        uiState.player?.let { timer.afterSong(it.song, it.askedOf, it.following?.session ?: it.session) }
    }

    fun playerSleepOff() {
        sleepTimer?.off()
    }

    /** [songMs] is where in the song: a stream's clock is that far on from where the song started in it. */
    fun playerSeek(songMs: Long) {
        val player = uiState.player ?: return
        if (player.following?.canSeek != true) return
        val positionMs = songMs + (streamLeadFor(player.song, player.following) ?: 0L)
        playback?.seekTo(player.song, positionMs, player.askedOf, player.following.session)
        playingNow.movedOn(player.app)
    }

    /** The player's song's words, over it. */
    fun playerLyrics() {
        val player = uiState.player?.takeIf { !it.songless } ?: return
        showLyricsFor(player.song, player.played)
    }
}

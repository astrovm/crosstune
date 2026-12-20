package com.astrovm.crosstune

import com.astrovm.crosstune.PracticeClockLog.Companion.clock
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withTimeoutOrNull
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Where in a song it is: [positionMs] at [atMs] on the clock that counts since the phone started,
 * moving on at [speed] while [playing].
 */
internal data class PlaybackClock(val positionMs: Long, val atMs: Long, val speed: Float = 1f, val playing: Boolean = true) {
    fun positionAt(nowMs: Long): Long = if (playing) positionMs + ((nowMs - atMs) * speed).toLong() else positionMs

    /**
     * How long from [nowMs] until the song is where something next changes: [changesAt] gives that
     * place, after the one it's handed, or null when nothing changes again. Null too for a song that
     * isn't moving on. So what follows the song sleeps to its next change, where looking every frame
     * kept the phone busy the whole song, with nothing new to draw.
     */
    fun untilMs(nowMs: Long, changesAt: (Long) -> Long?): Long? {
        if (!playing || speed <= 0f) return null
        val position = positionAt(nowMs)
        val next = changesAt(position) ?: return null
        return ceil((next - position) / speed.toDouble()).toLong().coerceAtLeast(1)
    }
}

/** The clock the timing log last had from an app, so what the app says again to the same effect isn't kept over what's new. */
internal class NotedClock {
    @Volatile
    var clock: PlaybackClock? = null
}

/**
 * An app's clock can be a moment behind the song, as YouTube Music's often is, by over a second
 * after a pause. The song plays on from where it really is, so the words would come in late.
 *
 * Where it says it paused can be behind where the song really stopped, and so can where it says it
 * plays again from: where it was playing on to is believed instead, until the app says it's somewhere
 * else, e.g. moved to another place.
 *
 * While it keeps playing, saying it's a moment back is stale too: as each song starts, YouTube
 * Music says it's at the start, then says so again most of a second later. Where it was playing on to
 * is kept. Further back is a move, e.g. to an earlier part, and so is any move Crosstune asks for.
 */
internal class SteadyClock(
    /** The app's clock that's late, if Crosstune saw it fall behind; see [LateClock]. */
    private val late: LateClock?,
    /** What the timing log last had of the app's clock, shared by every follower of it, as each one hears the same. */
    private val noted: NotedClock = NotedClock(),
    /** Told of a clock the app fell behind on. */
    private val learn: (LateClock) -> Unit
) {
    private var last: PlaybackClock? = null
    /** Where the app said it paused, when that was a moment behind; and where it had really got to. */
    private var said: Long? = null
    private var stopped = 0L

    fun of(clock: PlaybackClock): PlaybackClock = steady(clock).also {
        if (isNews(clock)) {
            noted.clock = clock
            TimingLog.note("said ${clock.positionMs} at ${clock.atMs} playing ${clock.playing} speed ${clock.speed}, kept ${it.positionMs} at ${it.atMs}")
        }
    }

    /** Whether [clock] says something the last one noted didn't: it plays or stops, changes speed, or is somewhere else than that one was going. */
    private fun isNews(clock: PlaybackClock): Boolean {
        val was = noted.clock ?: return true
        return was.playing != clock.playing || was.speed != clock.speed || abs(was.positionAt(clock.atMs) - clock.positionMs) > SAME_CLOCK_NOTE_MS
    }

    private fun steady(clock: PlaybackClock): PlaybackClock {
        // Picked up on a clock the app fell behind on, it's as far behind as it fell.
        val was = last ?: return (late?.ahead(clock) ?: clock).also { last = it }
        val behind = was.takeIf { it.playing }?.let { it.positionAt(clock.atMs) - clock.positionMs }
        val stale = behind != null && behind in 1..STALE_CLOCK_MS
        if (stale && clock.playing && clock.speed == was.speed) return was.also { fellBehind(clock, behind) }
        return (resumed(was, clock) ?: stoppedAt(clock, behind, stale)).also { last = it }
    }

    /** Played again from a moment behind where it stopped, as YouTube Music says it is, it plays on from where it stopped. */
    private fun resumed(was: PlaybackClock, clock: PlaybackClock): PlaybackClock? =
        clock.takeIf { !was.playing && it.playing && was.positionMs - it.positionMs in 1..STALE_CLOCK_MS }?.copy(positionMs = was.positionMs)

    private fun fellBehind(clock: PlaybackClock, behind: Long) {
        if (behind >= SAYING_MS) learn(LateClock(clock, behind))
    }

    /** [clock], or where it really stopped when it says it paused a moment behind that, till it says it's elsewhere. */
    private fun stoppedAt(clock: PlaybackClock, behind: Long?, stale: Boolean): PlaybackClock {
        if (behind != null && !clock.playing) {
            said = clock.positionMs.takeIf { stale }
            stopped = clock.positionMs + behind
        } else if (clock.positionMs != said) {
            said = null
        }
        return if (said != null) clock.copy(positionMs = stopped) else clock
    }
}

/**
 * A clock an app fell [lagMs] behind on. A song YouTube Music starts from a link, it says is at the
 * start, which is right, then says so again most of a second later: 0.7 to 1 s behind, a little more
 * or less each time. All it says after, even just now, goes on from that late clock, till it plays
 * the song from elsewhere, or another song. A screen that starts following then would be that late.
 */
internal data class LateClock(val clock: PlaybackClock, private val lagMs: Long) {
    /** [other] moved on by [lagMs] of the song when it goes on from this clock; null when it doesn't. */
    fun ahead(other: PlaybackClock): PlaybackClock? = other.takeIf {
        it.playing && it.speed == clock.speed && abs(clock.positionAt(it.atMs) - it.positionMs) <= SAME_CLOCK_MS
    }?.let { it.copy(positionMs = it.positionMs + lagMs) }
}

/**
 * A song followed as it plays: where it is, the app playing it if one is, by name and package, and
 * whether a line can be jumped to. In a [video] the app says where the video is, which may have
 * more before the song starts. The app may also go on to its next song, or back to the one before.
 */
internal data class Following(
    val clock: PlaybackClock,
    val app: String?,
    val canSeek: Boolean,
    val appPackage: String? = null,
    val video: Boolean = false,
    val canSkipNext: Boolean = false,
    val canSkipPrevious: Boolean = false,
    /** How long what it plays is, when it says; for a video, the video. */
    val durationMs: Long? = null,
    /**
     * The recording it plays, as [RecordingKey.playing] names it: by the app's own id for it, or else its length. Null
     * when it says neither. Another video of the same song is another recording, though it's named the same.
     */
    val recording: String? = null,
    /** The player clock is in the lyrics' recording, rather than an uncalibrated video. */
    val timingKnown: Boolean = true,
    /** Whether it shuffles; null when it doesn't say, or can't be told to. */
    val shuffle: Boolean? = null,
    /** How it repeats; null when it doesn't say, or can't be told to. */
    val repeat: Repeat? = null,
    /** The app's own button to like the song, or keep it in the user's collection there, as the app shows it now. */
    val like: AppAction? = null,
    /** What the app plays after it, as far as it says. */
    val upNext: List<Queued> = emptyList(),
    /** The list it plays from, when Crosstune is playing one through: see [PlayQueue]. */
    val from: String? = null,
    /** It plays an ad under the song's name, as YouTube Music's free plan does, and the song waits at its start: see [PlaybackClock]. */
    val ad: Boolean = false,
    /**
     * Which session plays it, by a number each session keeps, in every follow, even one started over: an app may start a
     * new one for what it plays next, and say nothing else of it, as a player of files with no title may.
     */
    val session: Int = 0,
    /** The session is still getting ready to play, not paused by the user. */
    val loading: Boolean = false,
    /** The player's own position when the song still needs placing, or a correction moved [clock]. */
    val reportedPositionMs: Long? = null
)

/**
 * One of a music app's own buttons, as its session shows it: what it does, and what it's called and drawn
 * with, an [icon] of the app's, there. For a like, [liked] says whether the song's liked there already;
 * null when that can't be told, so it's never pressed blind.
 */
internal data class AppAction(private val action: String, val name: String, val icon: Int, val liked: Boolean? = null)

/**
 * A song waiting to play: [id] is the app's number for it in its queue, to play it now; none for one
 * Crosstune asks for later. [art] is a link to its cover, when known.
 */
internal data class Queued(val title: String, val artist: String, val id: Long? = null, val art: String? = null)

/**
 * A song an app plays, and its place in the app's queue, by the number the app gave it there; null
 * for an app that shows no queue, as YouTube doesn't. YouTube Music numbers what it's asked to play
 * one after another, then what it plays on after those; TIDAL numbers each song by what it is.
 * [ended] once the app stopped at the song's end, as YouTube does after a list's last song.
 * [previousId] is the number of the song before it in the queue. [playing] now, not paused, loading, or stopped at the end.
 * [session] identifies the app's media session. [ad] means the app still gives the song's name during an ad.
 */
internal data class AppPlays(
    val song: MusicMetadata,
    val queueId: Long?,
    val ended: Boolean = false,
    val previousId: Long? = null,
    val playing: Boolean = true,
    val session: Int? = null,
    val ad: Boolean = false,
    val paused: Boolean = !playing && !ended
)

/** A matching session and controls bound to its token, even when its app has other sessions. */
internal data class PlaybackMatch(
    val following: Following?, val source: PlaybackSource,
    val app: String? = following?.appPackage, val session: Int = following?.session ?: 0,
    val playing: Boolean = following?.clock?.playing == true, val appSessions: Int = 1,
    val paused: Boolean = following?.let { !it.clock.playing && !it.loading } == true
)

/** What's playing on the phone, as far as Android lets Crosstune see. */
internal interface PlaybackSource : AutoCloseable {
    /** Lets go of this source's connections when its owner goes away. */
    override fun close()

    /** Whether Android lets Crosstune see what plays, which the user allows in its settings. */
    fun hasAccess(): Boolean

    /**
     * Where [song] is in the app playing it, as that changes; null while no app plays it. Only [app], by package, when
     * one is named. A named song with both [app] and [session] can follow the same song in any app if that session goes away.
     * Asked of [app], what plays with no song named is [song] by just what it calls it, as
     * [Unnamed.played], even nothing; see [playingUnnamed]. So is it for each control asked of [app] below.
     */
    fun follow(song: MusicMetadata, app: String? = null, session: Int? = null): Flow<Following?>

    /** Existing sessions that have [song], including paused sessions. No app is started. */
    fun matching(song: MusicMetadata): List<PlaybackMatch>

    /** Moves the app playing [song], [app] when named, to [positionMs]. */
    fun seekTo(song: MusicMetadata, positionMs: Long, app: String? = null, session: Int? = null)

    /** Has the app playing [song], [app] when named, [play] it, or pause it. */
    fun playPause(song: MusicMetadata, play: Boolean, app: String? = null, session: Int? = null)

    /** Pauses whatever [app], by package, plays: a song asked to play there may have gone on into another, which isn't left playing. */
    fun pauseApp(app: String)

    /** Has [app], by package, play whatever it has: what names no song can't be asked for by a name, once its app is on to another. */
    fun playApp(app: String, session: Int? = null)

    /**
     * Has the app [song] is paused in play it on, from where it is, in the background. False when it
     * says it can't or hasn't started within a couple of seconds, as YouTube Music without Premium,
     * then known to [playsOnlyInFront], or already known to; or when no app has it.
     */
    suspend fun resume(song: MusicMetadata, app: String? = null, session: Int? = null): Boolean

    /**
     * Brings the app [song] is paused in to the front and plays on from where it was.
     * Returns false if it can't, or if [mayPlay] disallows opening the app or sending Play.
     */
    suspend fun bringToFront(song: MusicMetadata, app: String? = null, session: Int? = null, mayPlay: () -> Boolean = { true }): Boolean

    /** Has the app playing [song], [app] when named, go on to its [next] song, or back to the one before, and play it. */
    fun skip(song: MusicMetadata, next: Boolean, app: String? = null, session: Int? = null)

    /** Has the app playing [song], [app] when named, shuffle, or play in order. */
    fun shuffle(song: MusicMetadata, on: Boolean, app: String? = null, session: Int? = null)

    /** Has the app playing [song], [app] when named, repeat [how], or, one with a repeat button of its own, the next way it goes on to there. */
    fun repeat(song: MusicMetadata, how: Repeat, app: String? = null, session: Int? = null)

    /** The player or Crosstune closed, or a song was opened in an app: what Crosstune asked an app is no longer watched for its answer. */
    fun forgetAsks()

    /** Presses the own like of the app playing [song], [app] when named, which likes it there, or no longer, as the app has it. */
    fun like(song: MusicMetadata, app: String? = null, session: Int? = null)

    /** Has the app playing [song] play [id] in its queue. When given, [session] identifies the queue's owner. */
    fun playQueued(song: MusicMetadata, id: Long, app: String? = null, session: Int? = null)

    /**
     * Has [app] play [song] in the background by name, or TIDAL and YouTube Music use its
     * [link] there when it's known. Crosstune wakes [app] if necessary. Without a [link],
     * the music app that last played is asked when [app] can't be, unless not [orLastPlayed], as a practice
     * card follows [app] alone. False with no app to ask, and, when [mustStart], when the app says it can't
     * play it or hasn't started within a couple of seconds, as YouTube Music in the background without
     * Premium: the caller then opens the song in the app.
     */
    suspend fun playSong(song: MusicMetadata, app: String?, link: String? = null, mustStart: Boolean = false, orLastPlayed: Boolean = true): Boolean

    /**
     * Opens [app] on a song's [link], for when it isn't running and so has nothing to ask in the
     * background, or won't play there; false when it can't be. It comes to the front, so Crosstune
     * [comesBack] once it plays, unless it won't play in the background.
     */
    fun openSong(app: String, link: String): Boolean

    /** Brings Crosstune back to the front, over the app [openSong] opened, unless it only plays in front. */
    fun comesBack()

    /**
     * Whether Crosstune can [comesBack] by itself over an app [openSong] opened: Android lets it only once it may show
     * over other apps. Without that, the app stays in front, and Crosstune, behind it, can't open another either.
     */
    fun comesBackByItself(): Boolean

    /** Whether the phone is in use, its screen on and unlocked, so an app [openSong] opens comes to the front now. */
    fun unlocked(): Boolean

    /** Changes when the phone locks or the user leaves through Home or Recent apps during a wait. */
    fun lockCount(): Long

    /** Whether the phone has no PIN, pattern or password, so its screen turned on is all it takes to use it. */
    fun lockless(): Boolean

    /** Turns the screen on, as a song opened with it off waits for it in Spotify; it goes off as it times out. */
    fun wakeScreen()

    /** Whether [app] was seen to play only in front, as YouTube Music without Premium, so [comesBack] leaves it there. */
    fun playsOnlyInFront(app: String): Boolean

    /**
     * The song an app is playing right now, and where it is, when it's what plays first, see [whatPlays]; null when
     * none is, none can be seen, or what plays before it names no song, e.g. a station that played since.
     */
    fun nowPlaying(): Heard.Song?

    /** A song the first playing app names with an artist of its own, ready for song recognition. */
    fun songForRecognition(): Heard.Song?

    /** Whether the first session plays on the phone without naming a song for recognition. */
    fun playsHereWithoutSong(): Boolean

    /** The matching recording, including one paused in its music app. */
    fun recording(song: MusicMetadata): MusicMetadata?

    /** The song playing now, updated when music apps start, pause, stop, or change songs. */
    @MainThread
    fun nowPlayingUpdates(): Flow<Heard.Song?>

    /**
     * What an app plays while it names no song, e.g. a radio station, a file with no tags or a video that
     * doesn't say it's music, when it's what plays first, see [whatPlays]; null when none plays, or a song
     * plays first, which [nowPlaying] has. On the phone it's named by listening; cast to a speaker, it's
     * [Unnamed.away], with nothing on the phone to hear.
     */
    fun playingUnnamed(): Unnamed?

    /** What plays first, named or not, on the phone or not, as [playsFirst] ranks it. Null when nothing plays, or none can be seen. */
    fun whatPlays(): WhatPlays?

    /** [playingUnnamed], updated when apps start, pause, stop, or change what they play. */
    @MainThread
    fun unnamedUpdates(): Flow<Unnamed?>

    /** What [app] plays, playing or paused, and where in its queue, as that changes; null while it plays nothing. */
    @MainThread
    fun plays(app: String): Flow<AppPlays?>

    /** Whether [app] plays an ad it marks as one, see [WhatPlays.Ad], as that changes: Spotify's free plan, between songs. */
    @MainThread
    fun adUpdates(app: String): Flow<Boolean>

    /** Has [app] play the list of songs at [link], from its first, in the background where it can; false with no app to ask, or, if [mustStart], see [playSong]. */
    suspend fun playList(app: String, link: String, mustStart: Boolean = false): Boolean

    /**
     * Whether Android holds this access back until "Allow restricted settings" is turned on for
     * Crosstune, as it does from Android 13 for an app installed from a downloaded file.
     */
    fun restricted(): Boolean
}

/**
 * What music apps tell Android they're playing, through their media sessions. Android only shows
 * those to an app that may read notifications, so [NowPlayingListener] is that app's part.
 */
internal class MediaSessionPlayback(
    private val context: Context,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val waker: AppWaker = MediaBrowserWaker(context),
    /** How long an app asked to play has to start. */
    private val startMs: Long = START_MS,
    /** How long an app asked to play on from behind has to keep playing. */
    private val playsOnMs: Long = PLAYS_ON_MS,
    private val modes: AppModes = SessionModes(context),
    /** An app's queue; Robolectric shows a test none. */
    private val queueOf: (MediaController) -> List<MediaSession.QueueItem>? = MediaController::getQueue,
    private val lengths: SteadyLengths = SteadyLengths(context.appPreferences()),
    /** Spotify's words for a song it picked, kept so Recent can take them off songs saved with them. */
    private val recommendedWords: RecommendedWords = RecommendedWords(context.appPreferences()),
    /** The apps that refused repeating the song, shared by every playback source; see [RepeatOneWatch]. */
    private val repeatOneRefusals: RepeatOneRefusals = RepeatOneRefusals(),
    /** How a title and artist read in a media session. */
    readSong: (String, String, Boolean) -> MusicMetadata? = { title, artist, musicVideo ->
        if (musicVideo) MetadataParsers.playerSong(title, artist) else MetadataParsers.sessionSong(title, artist)
    },
    /** What an app calls one of its drawings, by its number there; Robolectric has no other app's. */
    private val drawingName: (String, Int) -> String? = { app, id -> runCatching { context.packageManager.getResourcesForApplication(app).getResourceEntryName(id) }.getOrNull() },
    private val clockLog: PracticeClockLog = PracticeClockLog.of(context),
    private val radioNotices: StateFlow<Set<MediaSession.Token>> = RadioNotice.tokens,
    /** How many follows are on each session, as an ask of one is watched while any follows it; a test holds one as it's counted. */
    private val followers: ConcurrentHashMap<MediaSession.Token, Int> = ConcurrentHashMap()
) : PlaybackSource {
    private val listener = ComponentName(context, NowPlayingListener::class.java)
    private val covers = PlaybackCovers.shared(context)

    override fun close() {
        (modes as? AutoCloseable)?.close()
    }

    /**
     * How each title and artist an app says read as a song's, by [readSong]: read once, as a long one takes a while, and
     * each change is asked of many times over, for what plays first, what it's called, and whether it has a song.
     */
    private val songsRead = KeptReads<Triple<String, String, Boolean>, MusicMetadata?>(SONGS_READ_KEPT) { (title, artist, musicVideo) ->
        readSong(title, artist, musicVideo)
    }

    /**
     * The title and artist [metadata] gives, as other services write them: Presto Music's "Davis, M: So What" by
     * "Cannonball Adderley (alto saxophone), Miles Davis (trumpet)" is "So What" by "Miles Davis", see [Presto.song].
     */
    private fun MediaController.names(metadata: MediaMetadata): Pair<String, String> {
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        return when (MusicService.ofPackage(packageName)) {
            MusicService.SPOTIFY -> {
                // A sponsored session thanks the sponsor in the artist field. Split only a complete credit,
                // at the last separator so any earlier one stays in the song's name.
                if (artist.isSpotifySponsor()) {
                    val song = title.substringBeforeLast(SPOTIFY_WORDS_AFTER, "").trim()
                    val credit = title.substringAfterLast(SPOTIFY_WORDS_AFTER).trim()
                    if (song.isNotEmpty() && credit.isNotEmpty()) return song to credit
                }
                title to artistOf(metadata, artist)
            }
            MusicService.PRESTO_MUSIC -> Presto.song(title, Presto.musicians(artist)).let { it.title to it.artist }
            else -> (if (packageName == VRADIO) vRadioTitle(title, artist) else title) to artist
        }
    }

    // Reading extras can unpack an app's own classes, which aren't available here.
    private fun PlaybackState.recommends() = runCatching { extras?.getBoolean(RECOMMENDATION) }.getOrNull() == true

    private fun knownLabel(words: String) = words == RECOMMENDED_FOR_YOU || words in recommendedWords.known()

    private fun MediaController.artistOf(metadata: MediaMetadata, artist: String): String {
        val words = artist.substringAfterLast(SPOTIFY_WORDS_AFTER, "")
        if (words.isBlank()) return artist
        val state = playbackStateNow ?: return artist
        // Spotify can take the mark off before replacing the credit it marked.
        if (!marked(metadata, state)) return artist
        // The mark can be for either neighbouring song, even if Spotify repeats it. An album
        // by Kira doesn't tell us whether "Kira • Lumen" is a whole name (Issue #1410).
        // Learn unfamiliar words only if the active queue item gives the same recording's
        // credit without them. Keep recognizing words learnt in any language.
        if (!knownLabel(words)) {
            val item = queuedRecording(metadata, state.activeQueueItemId) ?: return artist
            if (item.description.subtitle?.toString() != artist.substringBeforeLast(SPOTIFY_WORDS_AFTER)) return artist
        }
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        return recommendedWords.credit(artist, album, words)
    }

    private fun MediaController.marked(metadata: MediaMetadata, state: PlaybackState) = synchronized(queueWatchers) {
        val watch = queueWatchers[sessionToken]
        if (watch != null && watch.item == SessionItem(metadata)) watch.marked else state.recommends()
    }

    private fun MediaController.songName(title: String, artist: String): MusicMetadata? {
        val musicVideo = MusicService.ofPackage(packageName) == MusicService.YOUTUBE_MUSIC
        return songsRead.of(Triple(title, artist, musicVideo))
    }

    private val observed = ObservedSessions.of(context)
    private val sessionNumbers = observed.numbers

    private val sessions: MediaSessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val shared = SharedSessions.of(context)
    private val audio: AudioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    /** The clock each Android media session last fell behind on. */
    private val late = observed.late
    private val notedClocks = ConcurrentHashMap<String, NotedClock>()
    // A session can publish the next item's clock before its name. Only compare IDs while it is watched.
    private data class QueueMetadata(
        val id: Long, val item: SessionItem, val clock: PlaybackClock? = null,
        val renamedAt: Long? = null, val reportedId: Long? = null, val waitingId: Long? = null, val waitingAt: Long = 0
    ) {
        fun confirmed(id: Long) = QueueMetadata(id, item, clock)
    }
    private val queueMetadata = observed.metadata
    private val queueGraceMs = 1_500L

    /** Evidence shared by every screen watching a session, even one waiting for a different song. */
    private class Watch {
        var count = 0
        var song: SongClock? = null
        // A credit can outlast its mark and a mark can follow its credit. Keep the former
        // with the exact item, and give the latter a moment before looking up lyrics.
        var item = SessionItem(null)
        var marked = false
        var waitingForMark: Long? = null

        fun credit(current: SessionItem, recommended: Boolean) {
            marked = recommended || (marked && !item.renamed(current))
            item = current
        }
    }
    private val queueWatchers = observed.watchers
    /** Playback history of each watched YouTube Music session, guarded by [queueWatchers]. */
    private val adEnds = observed.adEnds
    private val restarts = observed.restarts

    private fun watchQueue(controller: MediaController) = synchronized(queueWatchers) {
        val token = controller.sessionToken
        val watch = queueWatchers.getOrPut(token) { shared.lengths.watch(token); Watch() }
        watch.count++
        // Already on an ad as it's first watched, its end is seen against that. Watched again, what it says now is
        // taken as said: as its sessions change, the app's word of who sings a song can be lost on its way here,
        // and the song's start after its ad would look like another song's.
        if (controller.namesAdsAsSongs()) {
            adEnds.computeIfAbsent(token) { YouTubeMusicAdEnd() }
        }
        controller.playbackHeard(controller.metadataNow, controller.playbackStateNow)
    }

    private fun unwatchQueue(token: MediaSession.Token) = synchronized(queueWatchers) {
        val watch = queueWatchers.getValue(token)
        watch.count--
        if (watch.count == 0) {
            queueWatchers.remove(token)
            queueMetadata.remove(token)
            adEnds.remove(token)
            shared.lengths.leave(token)
            restarts.remove(token)
        }
    }

    private fun unwatchQueues(watched: List<Pair<MediaController, MediaController.Callback>>) =
        watched.forEach { (controller, _) -> unwatchQueue(controller.sessionToken) }

    private fun unregisterQueues(watched: List<Pair<MediaController, MediaController.Callback>>) =
        watched.forEach { (controller, callback) -> shared.stopListening(controller, callback) }

    private fun MediaController.metadataArrived() {
        if (!readable()) return
        val metadata = metadataNow
        val state = playbackStateNow
        val id = state?.activeQueueItemId ?: MediaSession.QueueItem.UNKNOWN_ID.toLong()
        val item = SessionItem(metadata)
        synchronized(queueWatchers) {
            val watch = queueWatchers[sessionToken] ?: return
            val previous = queueMetadata[sessionToken] ?: QueueMetadata(id, watch.item)
            val renamed = previous.item.renamed(item)
            if (renamed && MusicService.ofPackage(packageName) == MusicService.SPOTIFY) watch.waitForMark(item, state)
            playbackHeard(metadata, state)
            if (watch.marked) watch.waitingForMark = null
            val clock = state?.takeUnless { it.state in NOT_PLAYING }?.saidClock() ?: previous.clock
            // A name that already received its new state cannot claim the next queue number as well.
            queueMetadata[sessionToken] = if (renamed) {
                val at = if (watch.song?.waitingForState == true) SystemClock.uptimeMillis() else null
                QueueMetadata(id, item, clock, at)
            } else previous.copy(id = id, item = item, clock = clock, waitingId = null)
        }
    }

    /** Keep a possible Spotify label out of the bar's lyrics search until its mark can arrive. */
    private fun Watch.waitForMark(item: SessionItem, state: PlaybackState?) {
        val words = item.artist.substringAfterLast(SPOTIFY_WORDS_AFTER, "")
        waitingForMark = if (state != null && words.isNotBlank() && knownLabel(words)) SystemClock.uptimeMillis() + queueGraceMs else null
    }

    /** Free YouTube Music plays its ads under the next song's name, with all of the song's details but its length. */
    private fun MediaController.namesAdsAsSongs(): Boolean = MusicService.ofPackage(packageName) == MusicService.YOUTUBE_MUSIC

    /**
     * YouTube without Premium plays its ad before a video under the video's name too, with the ad's length. Unlike a
     * video, the ad can't be moved in, so only what can't be is taken for one: a video can be short too (Issue #1257).
     */
    private fun MediaController.playsUnmovableAd(): Boolean = MusicService.ofPackage(packageName) == MusicService.YOUTUBE &&
        playbackStateNow?.let { it.actions and PlaybackState.ACTION_SEEK_TO == 0L } == true

    private fun adItem(metadata: MediaMetadata?, state: PlaybackState?): YouTubeMusicAdEnd.Item =
        YouTubeMusicAdEnd.Item(metadata?.getString(MediaMetadata.METADATA_KEY_TITLE), metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            state?.activeQueueItemId?.takeUnless { it == MediaSession.QueueItem.UNKNOWN_ID.toLong() })

    private fun PlaybackState.adClock(): PlaybackClock? {
        if (position < 0 || lastPositionUpdateTime <= 0 || state !in AD_STATES) return null
        val speed = playbackSpeed.takeIf { it > 0f } ?: 1f
        return PlaybackClock(position, lastPositionUpdateTime, speed, playing = state == PlaybackState.STATE_PLAYING)
    }

    private data class SessionItem(private val mediaId: String?, private val rawTitle: String?, private val rawArtist: String?) {
        val title = rawTitle.orEmpty()
        val artist = rawArtist.orEmpty()

        constructor(metadata: MediaMetadata?) : this(
            metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        )

        // A player can reuse one ID for a stream, or fill in a blank ID or a missing credit later.
        private fun differentRecording(next: SessionItem) =
            !mediaId.isNullOrBlank() && !next.mediaId.isNullOrBlank() && mediaId != next.mediaId

        fun renamed(next: SessionItem) = rawTitle != next.rawTitle || rawArtist != next.rawArtist || differentRecording(next)

        fun sameSong(next: SessionItem): Boolean {
            if (differentRecording(next)) return false
            return (title == next.title || SongNames.same(title, next.title)) && SongNames.compatibleArtists(artist, next.artist)
        }
    }

    /** The last song and state heard together, even when an app gives no queue number (Issue #1348). */
    private class SongClock(
        val item: SessionItem, val length: Long, val clock: PlaybackClock, state: PlaybackState, private val recommended: Boolean
    ) {
        private val queueId = state.activeQueueItemId
        private val mode = state.state
        private val updatedAt = state.lastPositionUpdateTime
        private var titleDue = Long.MIN_VALUE
        var queueTitleDue: Long? = null
        var waiting: PlaybackClock? = null
        var refreshAt: Long? = null
        var waitingForState = false

        fun titleConfirmed() {
            titleDue = Long.MIN_VALUE
            queueTitleDue = null
        }

        // Repeating the old title can release the queue display. It doesn't use up the new
        // state when the actual title follows. Only a change starts the interval.
        fun beforeTitle(was: SongClock, queueMatches: Boolean, until: Long) {
            // A number can change on the very same position report, as a paused song is
            // renumbered. A new position too can mean the next item, even if the app
            // repeats the old title before it sends the new one.
            queueTitleDue = when {
                queueId == was.queueId -> was.queueTitleDue
                queueMatches || updatedAt == was.updatedAt && clock.positionMs == was.clock.positionMs -> null
                else -> until
            }
            titleDue = when {
                recommended != was.recommended -> until
                queueId == was.queueId -> was.titleDue
                !queueMatches -> until
                else -> Long.MIN_VALUE
            }
        }

        // A new mark alone might shorten the previous artist's real name. Wait for the
        // corresponding title, then trust the mark if the title stays the same.
        fun sawMark(next: SongClock, until: Long): Boolean {
            if (recommended || !next.recommended || SPOTIFY_WORDS_AFTER !in item.artist) return false
            if (refreshAt == null) refreshAt = until
            return true
        }

        // Android projects a playing clock forward. Even a later report can be from the old
        // song on the same clock. A pause or stop, though, keeps the player's own timestamp.
        fun continues(next: SongClock): Boolean {
            if (SystemClock.uptimeMillis() <= titleDue) return false
            if (queueId != next.queueId || recommended != next.recommended || mode != next.mode) return false
            if (mode in STILL && next.updatedAt > updatedAt) return false
            return clock.speed == next.clock.speed && abs(clock.positionAt(next.clock.atMs) - next.clock.positionMs) <= SAME_CLOCK_MS
        }

        fun waitForState(until: Long) {
            if (waitingForState) return
            waitingForState = true
            waiting = PlaybackClock(0, clock.atMs, playing = false)
            refreshAt = until
        }
    }

    /**
     * A jump to the start can be a seek, a replay or the next song. Show a possible seek in the
     * middle straight away. Keep the old clock too, in case a new title follows.
     */
    private fun SongClock.sawStart(state: PlaybackState, next: PlaybackClock): Boolean {
        if (state.activeQueueItemId != MediaSession.QueueItem.UNKNOWN_ID.toLong() || next.positionMs >= queueGraceMs) return false
        val before = clock.positionAt(next.atMs)
        if (before - next.positionMs <= ENDED_WITHIN_MS) return false
        // Repeated states neither move where the song stopped nor extend the wait for its successor.
        if (refreshAt == null) {
            val canSeek = state.actions and PlaybackState.ACTION_SEEK_TO != 0L
            waiting = when {
                canSeek && abs(before - length) > ENDED_WITHIN_MS -> null
                clock.playing -> clock.copy(positionMs = before, atMs = next.atMs, playing = false)
                else -> clock
            }
            refreshAt = SystemClock.uptimeMillis() + queueGraceMs
        }
        return true
    }

    /** Spotify can change the name and the state half a second apart, in either order. */
    private fun MediaController.heardClock(metadata: MediaMetadata?, state: PlaybackState?) {
        val watch = queueWatchers.getValue(sessionToken)
        val item = SessionItem(metadata)
        val recommended = MusicService.ofPackage(packageName) == MusicService.SPOTIFY && state?.recommends() == true
        val clock = state?.takeUnless { it.state in NO_CLOCK }?.saidClock()
        // Remember the last seek even when the only screen open follows the next song.
        val matches = state == null || clockMatches(state)
        if (clock != null && state.state != PlaybackState.STATE_STOPPED) queueClock(this, state, clock, matches, clock.atMs)
        val length = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0
        if (clock == null || item.title.isBlank() || packageName == VRADIO) {
            watch.song = null
            watch.credit(item, recommended)
            return
        }
        val next = SongClock(item, length, clock, state, recommended)
        val was = watch.song
        val accepted = was == null || watch.acceptsClock(was, next, state, matches)
        if (accepted) watch.song = next
        watch.credit(item, accepted && recommended)
    }

    private fun Watch.acceptsClock(was: SongClock, next: SongClock, state: PlaybackState, queueMatches: Boolean): Boolean {
        val until = SystemClock.uptimeMillis() + queueGraceMs
        val oldState = was.continues(next)
        if (!oldState) waitingForMark = null
        if (!was.item.sameSong(next.item)) {
            if (oldState) was.waitForState(until)
            // The report can name the song we were waiting for while the getter is
            // already on the one after it. Its title can still follow a repeated name.
            if (!queueMatches && item == next.item) next.beforeTitle(was, queueMatches, until)
            return !oldState
        }
        // A different length under the same name can already be the song after a YouTube ad.
        if (was.waitingForState || next.length != was.length) return true
        next.beforeTitle(was, queueMatches, until)
        return !was.sawStart(state, next.clock) && !was.sawMark(next, until)
    }

    private fun MediaController.playbackHeard(metadata: MediaMetadata?, state: PlaybackState?) {
        heardClock(metadata, state)
        val history = adEnds[sessionToken] ?: return
        val clock = state?.adClock()
        val pause = state?.takeIf { it.state == PlaybackState.STATE_PAUSED }?.saidClock()
        val old = history.heard(adItem(metadata, state), clock, SystemClock.uptimeMillis(), now(), pause) ?: return
        lengths.forgetAd(old.title, old.artist, old.length, packageName)
        // Another screen may have seen the provisional origin before the length, and learnt its lead.
        val learnt = late[sessionToken]
        if (learnt != null && clock != null && learnt.ahead(clock) != null) late.remove(sessionToken, learnt)
        restarts.merge(sessionToken, 1L, Long::plus)
    }

    private fun MediaController.adEnding(metadata: MediaMetadata?, state: PlaybackState): Boolean =
        synchronized(queueWatchers) { adEnds[sessionToken]?.waitsFor(adItem(metadata, state)) == true }

    /** Record the state even for an ad or a song no screen currently follows. */
    private fun MediaController.playbackArrived() {
        if (!readable()) return
        synchronized(queueWatchers) {
            if (sessionToken in queueWatchers) playbackHeard(metadataNow, playbackStateNow)
        }
    }

    /** Which item in its queue the session says it plays, as [reported]: told, so nothing is read; see [playbackArrived]. */
    private fun MediaController.stateArrived(reported: PlaybackState?) = synchronized(queueWatchers) {
        if (sessionToken !in queueWatchers) return@synchronized
        shared.lengths.heard(sessionToken, reported?.saidClock())
        val previous = queueMetadata[sessionToken] ?: return@synchronized
        if (reported == null || reported.activeQueueItemId == MediaSession.QueueItem.UNKNOWN_ID.toLong()) {
            // A repeated state with no number must not make a repeated credit start another wait.
            if (previous.id != MediaSession.QueueItem.UNKNOWN_ID.toLong()) queueMetadata.remove(sessionToken)
            return@synchronized
        }
        // A report can be ahead of the getter or a whole item behind it. Remember what the
        // report named, but keep the last pair until the getter shows that item too.
        val id = reported.activeQueueItemId
        val renamed = previous.renamedAt ?: return@synchronized
        if (id != previous.id && SystemClock.uptimeMillis() - renamed <= queueGraceMs) {
            queueMetadata[sessionToken] = previous.copy(reportedId = id, renamedAt = null)
        }
    }

    /** The active item, only when the queue identifies the recording by its media ID at that number and no other. */
    private fun MediaController.queuedRecording(metadata: MediaMetadata?, id: Long): MediaSession.QueueItem? {
        if (id == MediaSession.QueueItem.UNKNOWN_ID.toLong()) return null
        val media = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        if (media.isNullOrBlank()) return null
        val queue = SessionReads.queue(this, queueOf).orEmpty()
        return queue.singleOrNull { it.description.mediaId == media }?.takeIf { it.queueId == id }
    }

    // A new queue number alone cannot tell a seek from the next song starting under the old name (Issue #1278).
    private fun MediaController.clockMatches(state: PlaybackState): Boolean {
        val id = state.activeQueueItemId
        if (id == MediaSession.QueueItem.UNKNOWN_ID.toLong()) return true
        return synchronized(queueWatchers) {
            val watch = queueWatchers[sessionToken] ?: return@synchronized true
            val metadata = metadataNow
            val first = QueueMetadata(id, SessionItem(metadata))
            val previous = queueMetadata[sessionToken]
            val known = if (previous == null || previous.id == MediaSession.QueueItem.UNKNOWN_ID.toLong()) first else previous
            val time = SystemClock.uptimeMillis()
            val next = when {
                known.id == id -> known.copy(waitingId = null)
                // With no report at all, a getter can still confirm a title waiting for state.
                known.reportedId == id || (known.reportedId == null && watch.song?.waitingForState == true) -> known.confirmed(id)
                queuedRecording(metadata, id) != null -> {
                    // A queue that caught up with a seek can confirm this same recording.
                    if (known.item == first.item) watch.song?.titleConfirmed()
                    known.confirmed(id)
                }
                known.waitingId == null -> known.copy(waitingId = id, waitingAt = time)
                time - known.waitingAt >= queueGraceMs -> known.confirmed(id)
                else -> known.copy(waitingId = id)
            }
            queueMetadata[sessionToken] = next
            next.id == id
        }
    }

    /** A single refresh covers all pending sessions, without extending a wait when more states arrive. */
    private fun scheduleQueueRefresh(controllers: List<MediaController>, refresh: Runnable) = scheduleQueueRefresh(controllers, refresh, Long.MIN_VALUE)

    /**
     * The same, only for the waits that are over later than [after]. A refresh that just ended the waits over by then
     * asks so: one still left from before would have it run again at once, and again, with no end.
     */
    private fun scheduleQueueRefresh(controllers: List<MediaController>, refresh: Runnable, after: Long) {
        val deadline = synchronized(queueWatchers) {
            controllers.flatMap {
                val watch = queueWatchers.getValue(it.sessionToken)
                listOfNotNull(queueMetadata[it.sessionToken]?.takeIf { entry -> entry.waitingId != null }?.waitingAt?.plus(queueGraceMs),
                    watch.waitingForMark,
                    watch.song?.refreshAt, watch.song?.queueTitleDue,
                    adEnds[it.sessionToken]?.waitingSince?.plus(AD_END_MS))
            }.filter { it > after }.minOrNull()
        }
        handler.removeCallbacks(refresh)
        if (deadline != null) handler.postAtTime(refresh, deadline)
    }

    /** Ends the waits of [controllers] that are over by [time]. */
    private fun expireQueueWaits(controllers: List<MediaController>, time: Long) = synchronized(queueWatchers) {
        controllers.forEach { controller ->
            val watch = queueWatchers.getValue(controller.sessionToken)
            val deadline = watch.waitingForMark
            if (deadline != null && time >= deadline) watch.waitingForMark = null
            queueMetadata.computeIfPresent(controller.sessionToken) { _, previous ->
                val id = previous.waitingId
                if (id != null && time - previous.waitingAt >= queueGraceMs) previous.confirmed(id) else previous
            }
            val song = watch.song
            song?.expireQueueTitle(time)
            if (song?.refreshAt?.let { time >= it } == true) {
                // With no new title, accept a replay. With no new state, check once for a lost
                // callback, but never give the next song its predecessor's clock.
                if (song.waitingForState) song.refreshAt = null else watch.song = null
                if (controller.readable()) controller.heardClock(controller.metadataNow, controller.playbackStateNow)
            }
            val history = adEnds[controller.sessionToken]
            if (history?.waitingSince?.let { time - it >= AD_END_MS } == true) {
                // Even if the callback was lost, the getter can now show a different origin.
                if (controller.readable()) controller.playbackHeard(controller.metadataNow, controller.playbackStateNow)
                history.expire(time)
            }
        }
    }

    private fun SongClock.expireQueueTitle(time: Long) {
        val deadline = queueTitleDue ?: return
        if (time >= deadline) queueTitleDue = null
    }

    private class ObserverGuard(private val active: () -> Boolean) {
        private val lock = Any()
        private var closed = false

        fun act(action: () -> Unit) = synchronized(lock) {
            if (!closed && active()) action()
        }

        fun close(cleanup: () -> Unit) = synchronized(lock) {
            closed = true
            cleanup()
        }
    }

    private fun queueRefresh(guard: ObserverGuard, controllers: () -> List<MediaController>, update: () -> Unit): Runnable {
        lateinit var refresh: Runnable
        val due = Runnable {
            guard.act {
                val time = SystemClock.uptimeMillis()
                expireQueueWaits(controllers(), time)
                update()
                guard.act { scheduleQueueRefresh(controllers(), refresh, after = time) }
            }
        }
        // Each follower has its own timer to cancel. Those due together share one read from Android.
        refresh = Runnable { shared.soon(due) }
        return refresh
    }

    /**
     * The timer and the screen use different playback sources. They must agree on the session's
     * number and on which song owns its clock, even if the timer joins between the two reports.
     * The last follower to leave clears the watch, whichever source started it.
     */
    private class ObservedSessions {
        val numbers = SessionNumbers(SESSIONS_KEPT)
        val late = ConcurrentHashMap<MediaSession.Token, LateClock>()
        val watchers = mutableMapOf<MediaSession.Token, Watch>()
        val metadata = ConcurrentHashMap<MediaSession.Token, QueueMetadata>()
        val adEnds = mutableMapOf<MediaSession.Token, YouTubeMusicAdEnd>()
        val restarts = ConcurrentHashMap<MediaSession.Token, Long>()

        companion object {
            private val apps = WeakHashMap<Context, ObservedSessions>()
            fun of(context: Context): ObservedSessions = synchronized(apps) {
                apps.getOrPut(context.applicationContext) { ObservedSessions() }
            }
        }
    }

    private fun queueClock(controller: MediaController, state: PlaybackState, reported: PlaybackClock, matches: Boolean, at: Long): PlaybackClock =
        synchronized(queueWatchers) {
            val entry = queueMetadata[controller.sessionToken]
            val previous = entry?.clock
            val clock = retainedQueueClock(previous, state, reported, matches, at)
            val changed = previous?.playing != clock.playing
            if (entry != null) {
                if (matches || changed) {
                    queueMetadata[controller.sessionToken] = entry.copy(id = if (previous == null) state.activeQueueItemId else entry.id,
                        clock = clock, waitingId = if (previous == null) null else entry.waitingId)
                }
            }
            clock
        }

    private fun retainedQueueClock(previous: PlaybackClock?, state: PlaybackState, reported: PlaybackClock, matches: Boolean, at: Long): PlaybackClock {
        if (matches || previous == null) return reported
        if (state.state == PlaybackState.STATE_PLAYING) {
            val time = now()
            return previous.copy(positionMs = previous.positionAt(time), atMs = time, playing = true)
        }
        return if (previous.playing) previous.copy(positionMs = previous.positionAt(at), atMs = at, playing = false) else previous
    }
    /** Replaced each time Crosstune moves a song, so a move a moment back isn't taken for a stale clock. */
    @Volatile
    private var moves = Any()
    /** The apps that wouldn't play in the background when asked, as YouTube Music without Premium; see [comesBack]. */
    private val onlyInFront: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The app [openSong] last opened. */
    @Volatile
    private var opened: String? = null
    private val preferences = context.appPreferences()

    init {
        // Older builds muted the music while an app was opened for a card. One that stopped on the way left it muted: it is heard again.
        if (preferences.getBoolean(QUIETED_KEY, false)) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            preferences.edit { remove(QUIETED_KEY) }
        }
    }

    override fun hasAccess(): Boolean = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    override fun restricted(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            runCatching { context.packageManager.getInstallSourceInfo(context.packageName).packageSource }.getOrNull() in fromAFile

    override fun matching(song: MusicMetadata): List<PlaybackMatch> = runCatching {
        val active = activeSessions()
        val counts = active.groupingBy { it.packageName }.eachCount()
        active.mapNotNull { controller ->
            val state = controller.playbackStateNow ?: return@mapNotNull null
            if (!controller.has(song, null)) return@mapNotNull null
            val number = sessionNumbers.of(controller.sessionToken)
            PlaybackMatch(following(controller, song.lengthMs, state)?.copy(session = number), forSession(controller.sessionToken), controller.packageName, number,
                state.state == PlaybackState.STATE_PLAYING, counts.getValue(controller.packageName), paused = state.state == PlaybackState.STATE_PAUSED)
        }
    }.getOrDefault(emptyList())

    private fun forSession(token: MediaSession.Token): PlaybackSource = object : PlaybackSource by this {
        override fun follow(song: MusicMetadata, app: String?, session: Int?) = followSession(song, app, token, session)
        override fun seekTo(song: MusicMetadata, positionMs: Long, app: String?, session: Int?) = seekIn(song, positionMs, app, token, session)
        override fun playPause(song: MusicMetadata, play: Boolean, app: String?, session: Int?) = playPauseIn(song, play, app, token, session)
        override fun pauseApp(app: String) = pauseSession(token, app)
    }

    private fun pauseSession(token: MediaSession.Token, app: String?) {
        controlling {
            activeSessions().filter { it.playbackStateNow != null && it.sessionToken == token && (app == null || it.packageName == app) }
                .forEach { it.clockCommand("pause") { pause() } }
        }
    }

    override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = followSession(song, app, null, session)

    private fun followSession(song: MusicMetadata, app: String?, token: MediaSession.Token?, session: Int?): Flow<Following?> = callbackFlow {
        val clockObserver = PracticeClockLog.nextId()
        clockLog.note("follow_begin", now) { put("observer", clockObserver) }
        var followed: MediaController? = null
        var modesWatched: () -> Unit = {}
        var watched: List<MediaController> = emptyList()
        var renamed: List<Pair<MediaController, MediaController.Callback>> = emptyList()
        val guard = ObserverGuard { isActive }
        val clocks = FollowedClock()
        /** What the followed session last said it plays, by the item it was of, kept while it errs on it; see [stalled]. */
        var lastSeen: Pair<SessionItem?, Following>? = null
        // What it plays next only for the one followed, as reading an app's queue takes a while.
        fun steadily(controller: MediaController): Following? {
            val seen = following(controller, song.lengthMs, songLength = controller.streamSongLength(song))?.let {
                it.copy(clock = clocks.of(controller, it), upNext = upNext(controller), session = sessionNumbers.of(controller.sessionToken)).also { seen ->
                    clockLog.note("followed_clock", now) { at ->
                        put("observer", clockObserver)
                        put("app", controller.packageName)
                        put("session", seen.session)
                        clock(seen, at)
                    }
                }
            }
            lastSeen = keptThroughError(controller, seen, lastSeen)
            return lastSeen?.second
        }
        // What the followed app says is read once all it said with it is told: see SharedSessions.soon.
        val steady = Runnable {
            guard.act {
                val playing = followed
                if (playing?.readable() != false) trySend(playing?.let(::steadily))
            }
        }
        val callback = object : MediaController.Callback() {
            // What it plays next.
            override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = shared.soon(steady)
        }
        fun pick(controllers: List<MediaController>) = SessionReads.together { guard.act {
            // One that can't be read any more is left out, as from the next sessions Android gives.
            val playing = controllerToFollow(song, controllers.readable(), app, token, session)
            guard.act {
                if (playing?.sessionToken != followed?.sessionToken) {
                    // Moved on from the session, as to another app, what was asked of it is no longer watched.
                    leftSession(followed?.sessionToken)
                    shared.stopListening(followed, callback)
                    modesWatched()
                    followed = playing
                    joinedSession(playing?.sessionToken)
                    lastSeen = null
                    clocks.switchTo(playing)
                    shared.listen(playing, callback)
                    // An app's shuffle and repeat aren't in what Android says of how it plays, so they're watched apart.
                    // What the session before posted, said once another is followed, is no longer this one's.
                    // Said of one that can't be read any more, it's let go, as Android 8 to 14 let it go.
                    modesWatched = playing?.let { app -> modes.watch(app, handler) { if (followed?.sessionToken == app.sessionToken) shared.soon(steady) } } ?: {}
                }
                trySend(playing?.let(::steadily))
            }
        } }
        val refreshQueue = queueRefresh(guard, { watched }) { pick(watched) }
        val picked = Runnable { pick(watched); guard.act { scheduleQueueRefresh(watched, refreshQueue) } }
        // An app moving on to another song, e.g. YouTube from an ad to the video, may now play it, or no longer.
        fun watch(controllers: List<MediaController>) = guard.act {
            val before = renamed
            renamed = emptyList()
            watched = controllers
            watchControllers(before, controllers, record = { renamed = renamed + it }) { controller ->
                // The session's own history, read whether or not this follower is still open: see changes.
                val metadataHeard = Runnable { controller.metadataArrived() }
                val stateHeard = Runnable { controller.playbackArrived() }
                object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        shared.soon(metadataHeard)
                        shared.soon(picked)
                    }
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        controller.stateArrived(state)
                        shared.soon(stateHeard)
                        controller.noteMediaReport(clockObserver, state)
                        // A session may first report playback state without changing its title or joining the active list again.
                        shared.soon(picked)
                    }
                }
            }
            pick(controllers)
            // Started while a session waits, as on an ad's end, it's told when the wait's over too.
            guard.act { scheduleQueueRefresh(watched, refreshQueue) }
        }
        var listed: List<MediaController> = emptyList()
        // The sessions there are now, as Android tells: an app's session gone is let go of, as reading them does. Not once this
        // follower stopped, as its list may be older than another follower's connection.
        val relisted = Runnable { guard.act { val ok = listed.readable(); modes.retain(ok.mapTo(HashSet()) { it.sessionToken }); watch(ok) } }
        val changed = MediaSessionManager.OnActiveSessionsChangedListener { listed = it.orEmpty(); shared.soon(relisted) }
        // Without the user's say-so, e.g. taken back meanwhile, Android shows none, and says so by throwing.
        val watching = runCatching {
            shared.listenForSessions(changed, listener)
            watch(activeSessions())
        }.isSuccess
        if (!watching) trySend(null)
        awaitClose {
            guard.close {
                shared.stopListeningForSessions(changed)
                handler.removeCallbacks(refreshQueue)
                stopWatching(renamed)
                shared.stopListening(followed, callback)
                modesWatched()
                // Crosstune closed right after asking, what it asked of the app is no longer its to undo.
                leftSession(followed?.sessionToken)
                clockLog.note("follow_end", now) { put("observer", clockObserver) }
            }
        }
    }.distinctUntilChanged()

    private fun watchControllers(
        before: List<Pair<MediaController, MediaController.Callback>>,
        controllers: List<MediaController>,
        record: (Pair<MediaController, MediaController.Callback>) -> Unit,
        callbackFor: (MediaController) -> MediaController.Callback
    ) {
        unregisterQueues(before)
        try {
            controllers.forEach { controller ->
                val callback = callbackFor(controller)
                shared.listen(controller, callback)
                watchQueue(controller)
                record(controller to callback)
            }
        } finally {
            unwatchQueues(before)
        }
    }

    private fun stopWatching(watched: List<Pair<MediaController, MediaController.Callback>>) {
        watched.forEach { (controller, callback) ->
            shared.stopListening(controller, callback)
            unwatchQueue(controller.sessionToken)
        }
    }

    /**
     * What [controller] shows, by the item it's of: [seen], or, while it errs, what it said last of that same item ([last]),
     * [stalled]. Another item, even while it errs, keeps nothing of the one before.
     */
    private fun keptThroughError(controller: MediaController, seen: Following?, last: Pair<SessionItem?, Following>?): Pair<SessionItem?, Following>? {
        val item = itemOf(controller.metadataNow)
        return if (controller.playbackStateNow?.state == PlaybackState.STATE_ERROR) {
            last?.takeIf { (was, _) -> was == item }?.let { (_, kept) -> item to stalled(controller, kept) }
        } else seen?.let { item to it }
    }

    /**
     * What [controller] shows while it errs: [last], what it last said. An app that errs, as Spotify's free plan when told
     * to repeat the song (Issue #1453), may say nothing it can do. Its player keeps what it last showed, stopped there, so
     * Play, skip, Repeat and Shuffle still reach the session; its own modes, once it says them again, show. Seeking and
     * its like, which it would drop, are there only while it still says it takes them.
     */
    private fun stalled(controller: MediaController, last: Following): Following {
        val state = controller.playbackStateNow
        val at = now()
        return last.copy(
            clock = last.clock.copy(positionMs = last.clock.positionAt(at), atMs = at, playing = false),
            canSeek = ((state?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L,
            shuffle = modes.shuffles(controller) ?: last.shuffle, repeat = modes.repeats(controller) ?: last.repeat,
            like = state?.let { controller.likeIn(it) }
        )
    }

    private fun controllerToFollow(
        song: MusicMetadata, controllers: List<MediaController>, app: String?, token: MediaSession.Token?, session: Int?
    ): MediaController? {
        val released = session?.let { number ->
            app != null && token == null && !song.unnamed && controllers.none { sessionNumbers.peek(it.sessionToken) == number }
        } == true
        return if (released) appFor(song, controllers) else appFor(song, controllers, app, token, session)
    }

    /** The clock of the app a screen follows, steadied; see [of] for when it's begun again. */
    private inner class FollowedClock {
        private lateinit var clocks: SteadyClock
        private var movesSeen = moves
        private var adEnded = false
        private var restart = 0L
        private var ending = false
        private var learningAllowed = true

        fun switchTo(controller: MediaController?) {
            adEnded = false
            restart = 0L
            ending = false
            begin(controller)
        }

        private fun begin(controller: MediaController?) {
            val token = controller?.sessionToken
            clocks = SteadyClock(token?.let(late::get), notedClocks.getOrPut(controller?.packageName.orEmpty(), ::NotedClock)) {
                if (token != null && learningAllowed) late[token] = it
            }
            movesSeen = moves
        }

        /**
         * [said]'s clock, steadied. Moved by Crosstune, where the app says next is believed, even a moment back. So
         * is where a song starts under its ad and when its own start is seen. A later start can also be seen when
         * the window ends, even when the callback was lost. The getter's projected timestamp alone cannot show that.
         */
        fun of(controller: MediaController, said: Following): PlaybackClock {
            if (!said.timingKnown) return said.clock
            val latest = restarts[controller.sessionToken] ?: 0L
            val inWindow = synchronized(queueWatchers) { adEnds[controller.sessionToken]?.sawReset == true }
            val restarted = latest != restart
            learningAllowed = !inWindow && !ending && !restarted
            ending = inWindow
            restart = latest
            val starts = said.ad || adEnded || restarted
            adEnded = said.ad
            if (starts || moves !== movesSeen) begin(controller)
            return clocks.of(said.clock)
        }
    }

    /**
     * The app playing [song], among all that have it: one playing it beats one paused on it. It's the
     * one followed, so it's the one moved, played, paused and skipped too. Only [app]'s, by package, when one is named.
     */
    @VisibleForTesting
    internal fun appFor(song: MusicMetadata, controllers: List<MediaController> = activeSessions(), app: String? = null, token: MediaSession.Token? = null, session: Int? = null): MediaController? =
        controllers.filter { it.playbackStateNow != null && (app == null || it.packageName == app) && (token == null || it.sessionToken == token) && (session == null || sessionNumbers.peek(it.sessionToken) == session) && it.has(song, app) }
            .maxByOrNull { if (it.playbackStateNow?.state == PlaybackState.STATE_PLAYING) 1 else 0 }

    /**
     * Whether it has [song], by its name. What names no song, asked for as [Unnamed.played], e.g. a station or a
     * file with no title, is only asked of [app] by package, by just what it's called, even nothing: so a station's
     * buttons reach it whatever it's called, and never the station before, as "Los 40" and "Los 40 Classic". Its
     * app may name who sings it later on, and still has it. A song, even one with no artist, as a song shared from
     * Google is, is had by its name, as any app names it ([SongNames.names]).
     */
    private fun MediaController.has(song: MusicMetadata, app: String?): Boolean {
        if (!song.unnamed) return plays(song)
        val metadata = metadataNow
        val (title, artist) = metadata.calls(said(this, snapshot = metadata))
        val said = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        return app != null && title == song.title && (artist == song.artist || !Songless.namesNoSong(said, artist, songName(said, artist)))
    }

    /**
     * What it calls what it plays, as what names no song is shown and asked for by: its title, read as Crosstune
     * once read a song's, "Fake Song" from "Fake Song.mp3", "" with none; and its artist, as the app has it.
     */
    private fun MediaMetadata?.calls(named: MusicMetadata?): Pair<String, String> {
        val title = this?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }.orEmpty()
        val read = named?.takeIf { it.artist.isBlank() }?.title?.takeIf { it.isNotBlank() }
        return (read ?: title) to this?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
    }

    /** What it plays, as what names no song is shown. */
    private fun MediaController.unnamed(): Unnamed {
        val told = SessionReads.said(this)
        val metadata = told.metadata
        val named = said(this, snapshot = metadata)
        val (title, artist) = metadata.calls(named)
        val garden = packageName == RadioGarden.PACKAGE
        val state = playbackStateNow
        val queueSong = if (garden) RadioGarden.queueSong(title, SessionReads.queue(this, queueOf), state?.activeQueueItemId) else null
        return Unnamed(packageName, labelOf(packageName), title.ifEmpty { null }, metadata?.let { coverOf(it, told.number, sessionToken) }, artist,
            where = place(), said = named != null, caption = garden || named?.unnamed == true, reportsState = state != null,
            session = sessionNumbers.of(sessionToken), queueSong = queueSong)
    }

    override fun seekTo(song: MusicMetadata, positionMs: Long, app: String?, session: Int?) = seekIn(song, positionMs, app, null, session)

    private fun seekIn(song: MusicMetadata, positionMs: Long, app: String?, token: MediaSession.Token?, session: Int?) {
        // Taken back meanwhile, the words just stay where they are. An app that doesn't offer a seek,
        // as Spotify's free plan, errors its player if one is sent, so it isn't.
        controlling {
            val controller = appFor(song, app = app, token = token, session = session) ?: return
            val actions = controller.playbackStateNow?.actions ?: 0L
            if (actions and PlaybackState.ACTION_SEEK_TO == 0L) return
            moves = Any()
            synchronized(queueWatchers) {
                queueWatchers[controller.sessionToken]?.song = null
                // The next jump can be our own seek. Start fresh on this session
                // so it cannot confirm an earlier ad transition.
                adEnds.computeIfPresent(controller.sessionToken) { _, _ -> YouTubeMusicAdEnd() }
            }
            controller.clockCommand("seek", positionMs) { seekTo(positionMs) }
        }
    }

    override fun playPause(song: MusicMetadata, play: Boolean, app: String?, session: Int?) = playPauseIn(song, play, app, null, session)

    private fun playPauseIn(song: MusicMetadata, play: Boolean, app: String?, token: MediaSession.Token?, session: Int?) {
        // Taken back meanwhile, the song just keeps on as it was.
        controlling { appFor(song, app = app, token = token, session = session)?.clockCommand(if (play) "play" else "pause") { if (play) play() else pause() } }
    }

    override fun pauseApp(app: String) {
        // Taken back meanwhile, it plays on.
        controlling {
            activeSessions().filter { it.packageName == app && it.playbackStateNow?.state == PlaybackState.STATE_PLAYING }.forEach { it.clockCommand("pause") { pause() } }
        }
    }

    private fun MediaController.clockCommand(command: String, position: Long? = null, act: MediaController.TransportControls.() -> Unit) {
        noteCommand(command, position)
        if (command == "play") modes.afterTold { controlling { transportControls.act() } } else transportControls.act()
    }

    private fun MediaController.noteCommand(command: String, position: Long? = null) {
        // Played or paused from Crosstune, a watched ask to repeat the song is no longer the latest.
        if (command != "seek") endRepeatWatch()
        clockLog.note("media_command", now) {
            put("app", packageName)
            put("session", sessionNumbers.peek(sessionToken) ?: org.json.JSONObject.NULL)
            put("command", command)
            put("target_ms", position ?: org.json.JSONObject.NULL)
        }
    }

    /**
     * Play goes after what the app was told, e.g. repeat off after a refusal. Wait for the command itself:
     * an app already playing can keep playing the old song when asking for the new one fails.
     */
    private suspend fun MediaController.askToPlay(command: String, act: MediaController.TransportControls.() -> Unit): Boolean = try {
        noteCommand(command)
        suspendCancellableCoroutine<Unit> { sent ->
            modes.afterTold {
                if (sent.isActive) sent.resumeWith(runCatching { transportControls.act() })
            }
        }
        true
    } catch (failure: RuntimeException) {
        if (failure is CancellationException) throw failure
        false
    }

    override fun playApp(app: String, session: Int?) {
        controlling {
            activeSessions().filter { it.packageName == app && it.playbackStateNow != null && (session == null || sessionNumbers.peek(it.sessionToken) == session) }
                .minWithOrNull(nearestFirst)?.clockCommand("play") { play() }
        }
    }

    override suspend fun resume(song: MusicMetadata, app: String?, session: Int?): Boolean {
        val controller = runCatching { appFor(song, app = app, session = session) }.getOrNull() ?: return false
        return watchStart(controller, mustStart = true, holdMs = playsOnMs) { controller.askToPlay("play") { play() } }
    }

    // Opened as from its icon, which brings back the screen it was on, song and all; a link would start it over.
    override suspend fun bringToFront(song: MusicMetadata, app: String?, session: Int?, mayPlay: () -> Boolean): Boolean {
        val playing = runCatching { appFor(song, app = app, session = session) }.getOrNull() ?: return false
        val opens = context.packageManager.getLaunchIntentForPackage(playing.packageName) ?: return false
        val back = CompletableDeferred<Unit>()
        val callback = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                if (state?.state == PlaybackState.STATE_PAUSED || state?.state == PlaybackState.STATE_PLAYING) back.complete(Unit)
            }
        }
        playing.registerCallback(callback, handler)
        try {
            if (!mayPlay() || runCatching { context.startActivity(opens.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) return false
            opened = playing.packageName
            // Back in front, YouTube Music puts the song where it was, paused; asked to play before that, it starts it over.
            withTimeoutOrNull(startMs) { back.await() }
            // While waiting, the app can lose its playback state or replace this session.
            val current = runCatching { appFor(song, app = playing.packageName, token = playing.sessionToken, session = session) }.getOrNull() ?: return false
            return mayPlay() && current.askToPlay("play") { play() }
        } finally {
            playing.unregisterCallback(callback)
        }
    }

    override fun skip(song: MusicMetadata, next: Boolean, app: String?, session: Int?) = moveOn(song, app, session) { if (next) skipToNext() else skipToPrevious() }

    override fun playQueued(song: MusicMetadata, id: Long, app: String?, session: Int?) = moveOn(song, app, session) { skipToQueueItem(id) }

    /** Has the app playing [song], [named] when it is, go on to another, as [move] asks it, and play it. */
    private fun moveOn(song: MusicMetadata, named: String?, session: Int?, move: MediaController.TransportControls.() -> Unit) {
        // Moved on from the song, an ask to repeat it is no longer the latest.
        endRepeatWatch()
        // After what the app was told of its modes, as repeat off on its refusal, or it plays again before off.
        modes.afterTold {
            // Taken back meanwhile, the song just keeps on as it was.
            controlling {
                val app = appFor(song, app = named, session = session) ?: return@controlling
                val paused = (app.playbackStateNow ?: return@controlling).state != PlaybackState.STATE_PLAYING
                app.transportControls.run {
                    move()
                    // Paused, the song moved on to would wait unheard, with the words still on the last one.
                    if (paused) play()
                }
            }
        }
    }

    override fun shuffle(song: MusicMetadata, on: Boolean, app: String?, session: Int?) {
        // Taken back meanwhile, it plays on as it did.
        controlling { appFor(song, app = app, session = session)?.let { modes.shuffle(it, on) } }
    }

    override fun repeat(song: MusicMetadata, how: Repeat, app: String?, session: Int?) {
        // A newer ask is the one that counts.
        endRepeatWatch()
        // Taken back meanwhile, it plays on as it did.
        controlling {
            val playing = appFor(song, app = app, session = session) ?: return
            // One with a button of its own for it goes on to its next way as when it's tapped there: YouTube Music
            // only repeats a mix's song, never the endless mix, and won't be told to.
            val own = playing.playbackStateNow?.customActions?.firstOrNull { it.action in REPEATS }
            if (own != null) {
                playing.transportControls.sendCustomAction(own, Bundle())
                return
            }
            // One that refused the song goes from all of its list to not repeating, as a tap goes round.
            val asked = if (how == Repeat.ONE && repeatOneRefusals.refuses(playing.packageName)) Repeat.OFF else how
            if (asked == Repeat.ONE) RepeatOneWatch(playing).also(repeatWatch::set).start()
            modes.repeat(playing, asked)
        }
    }

    override fun forgetAsks() = endRepeatWatch()

    /** The last ask to repeat the song, watched for a refusal; see [RepeatOneWatch]. */
    private val repeatWatch = AtomicReference<RepeatOneWatch?>(null)

    private fun endRepeatWatch() {
        repeatWatch.get()?.end()
    }

    private fun joinedSession(joined: MediaSession.Token?) {
        joined?.let { followers.merge(it, 1, Int::plus) }
    }

    /** A follow moved on from the session [left], or ended: once none follows it, an ask of it is no longer watched. */
    private fun leftSession(left: MediaSession.Token?) {
        left ?: return
        // The ask as the follow leaves, read first: a newer one, asked while it's counted out, isn't this follow's to end.
        val asked = repeatWatch.get()?.takeIf { it.token == left }
        val stillFollowed = followers.computeIfPresent(left) { _, follows -> (follows - 1).takeIf { it > 0 } } != null
        if (!stillFollowed) asked?.end()
    }

    /**
     * Spotify's free plan answers being told to repeat the song with an error, its player stopped (Issue #1453). The
     * [app] that goes into an error after it's told, still on the same song and with no newer ask, play, pause or skip from
     * Crosstune between, is remembered as refusing it, and told not to repeat. Once that reached it, it's played again,
     * as pressing play in Spotify brings it back: only if it was playing when asked, and nobody paused it since.
     */
    private inner class RepeatOneWatch(private val app: MediaController) : MediaController.Callback() {
        val token: MediaSession.Token = app.sessionToken
        private val item = itemOf(app.metadataNow)
        private val played = app.playbackStateNow?.state == PlaybackState.STATE_PLAYING
        /** Whether it's in an error now: one it was in already when asked isn't its answer. */
        private var erring = app.playbackStateNow?.state == PlaybackState.STATE_ERROR
        private var paused = false
        private var refused = false
        private var modesWatched: () -> Unit = {}
        private val timeUp = Runnable { end() }

        fun start() {
            app.registerCallback(this, handler)
            handler.postDelayed(timeUp, REPEAT_ONE_ANSWER_MS)
        }

        // Its time running out after it ended only ends it again, which does nothing.
        fun end() {
            repeatWatch.compareAndSet(this, null)
            app.unregisterCallback(this)
            modesWatched()
        }

        /** Whether it's still the ask that counts: what the app's modes posted before it ended may still come. */
        private val current get() = repeatWatch.get() === this

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (itemOf(metadata) != item) end()
        }

        override fun onSessionDestroyed() = end()

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            // Saying nothing of how it plays isn't leaving the error.
            val now = state?.state ?: return
            if (now == PlaybackState.STATE_PAUSED) paused = true
            val erred = now == PlaybackState.STATE_ERROR && !erring
            erring = now == PlaybackState.STATE_ERROR
            if (!refused && erred) refuse() else if (refused && !erring) offReached()
        }

        /** Whether it still says it has the song it was asked of: what it says comes before it's told so. */
        private val sameItem get() = itemOf(app.metadataNow) == item

        private fun refuse() {
            // One that can't be read any more can't be told it refused; see [readable].
            if (!app.readable() || !sameItem) return end()
            refused = true
            repeatOneRefusals.refused(app.packageName)
            modes.repeat(app, Repeat.OFF)
            if (!played) return end()
            // Played before off, it could err again. Off is sent once Media3 says it, even while the app says it can't
            // be told to, so play then goes after it, though the app may not have taken it yet.
            handler.removeCallbacks(timeUp)
            handler.postDelayed(timeUp, REPEAT_OFF_REACHES_MS)
            modesWatched = modes.watch(app, handler) { said -> if (current && said == Repeat.OFF) offReached() }
        }

        private fun offReached() {
            // As it is now, which may be ahead of what it said so far: paused, or on another song, it's left so.
            // Saying nothing of how it plays now, it isn't known to have stopped: it's left so.
            if (!app.readable()) return end()
            val now = app.playbackStateNow?.state ?: return end()
            val again = !paused && now != PlaybackState.STATE_PLAYING && now != PlaybackState.STATE_PAUSED && sameItem &&
                runCatching { activeSessions().any { it.sessionToken == app.sessionToken } }.getOrDefault(false)
            end()
            if (again) app.clockCommand("play") { play() }
        }
    }

    /** The app's own button to like what it plays, as [state] shows it. */
    private fun MediaController.likeIn(state: PlaybackState): AppAction? =
        state.customActions.firstOrNull { it.action in LIKES }?.let { AppAction(it.action, it.name.toString(), it.icon, liked(packageName, it)) }

    /** Which item a session plays, by what it says of it. */
    private fun itemOf(metadata: MediaMetadata?) = metadata?.let(::SessionItem)

    override fun like(song: MusicMetadata, app: String?, session: Int?) {
        // Taken back meanwhile, nothing's liked.
        controlling {
            val playing = appFor(song, app = app, session = session) ?: return
            val like = playing.playbackStateNow?.customActions?.firstOrNull { it.action in LIKES } ?: return
            playing.transportControls.sendCustomAction(like, Bundle())
        }
    }

    override suspend fun playSong(song: MusicMetadata, app: String?, link: String?, mustStart: Boolean, orLastPlayed: Boolean): Boolean {
        // Without the user's say-so Android shows none, and says so by throwing; an app can still be woken.
        val apps = activeSessionsOrEmpty().filter { it.packageName != context.packageName }
        // Not running, the app's woken, as Android Auto wakes one; another app wouldn't have its link.
        val asked = apps.firstOrNull { sameApp(app, it.packageName, context::hasApp) }
            ?: app?.let { waker.wake(MusicService.appsFor(it)) }
            ?: apps.takeIf { link == null && (app == null || orLastPlayed) }?.maxByOrNull { it.playbackStateNow?.lastPositionUpdateTime ?: 0L }
            ?: return false
        return watchStart(asked, mustStart) { ask(asked, song, link) }
    }

    /**
     * Runs [ask]; false if it throws. If [mustStart], also waits for [asked] to say it plays: an app that
     * can't play in the background says so with an error, or says nothing, and plays nothing either way.
     * One already playing, e.g. another song, is taken to go on with this one. One known to play only in front isn't asked unless it plays, in front.
     * Said to play, the last state it says within the next [holdMs] ms also has to be neither stopped nor failed, or it only plays in front.
     */
    private suspend fun watchStart(asked: MediaController, mustStart: Boolean, holdMs: Long = 0, ask: suspend () -> Boolean): Boolean {
        // Known to play only in front, it isn't asked from behind again: YouTube Music, stopped, opens itself on the song from the start.
        if (mustStart && asked.packageName in onlyInFront && asked.playbackStateNow?.state != PlaybackState.STATE_PLAYING) return false
        val states = Channel<Int?>(Channel.UNLIMITED)
        val callback = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                states.trySend(state?.state)
            }
        }
        // Listening before it's asked, so an answer that comes at once isn't missed.
        if (mustStart) asked.registerCallback(callback, handler)
        try {
            if (!ask()) return false
            if (!mustStart) return true
            val said = states.receiveAsFlow()
            val started = asked.playbackStateNow?.state == PlaybackState.STATE_PLAYING ||
                withTimeoutOrNull(startMs) { said.first { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_ERROR } } == PlaybackState.STATE_PLAYING
            return (started && keptOn(said, holdMs)).also { if (!it) onlyInFront += asked.packageName }
        } finally {
            if (mustStart) asked.unregisterCallback(callback)
        }
    }

    /**
     * Whether the last state an app says within [holdMs] ms, after it said it plays, is neither stopped nor failed. [said]
     * has the states after that one; none at all counts as playing on. Stopped soon after, as YouTube without Premium does
     * from behind, it didn't play on. Stopped for a moment and playing again, it did.
     */
    private suspend fun keptOn(said: Flow<Int?>, holdMs: Long): Boolean {
        var last: Int? = null
        withTimeoutOrNull(holdMs) { said.collect { last = it } }
        return last != PlaybackState.STATE_STOPPED && last != PlaybackState.STATE_ERROR
    }

    // Asked the way a voice assistant asks, which music apps answer without coming to the front.
    private suspend fun ask(asked: MediaController, song: MusicMetadata, link: String?): Boolean {
        val wanted = Bundle().apply {
            putString(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
            putString(MediaStore.EXTRA_MEDIA_TITLE, song.title)
            putString(MediaStore.EXTRA_MEDIA_ARTIST, song.artist)
        }
        val service = MusicService.ofPackage(asked.packageName)
        // TIDAL's name search can play the studio recording even when the request names a live one.
        if (service == MusicService.TIDAL) {
            val id = RecordingKey.tidalMediaId(link)
            if (id != null) return asked.askToPlay("play_from_media_id") { playFromMediaId(id, Bundle()) }
        }
        // YouTube Music says it plays what's asked for by name, but doesn't; a link of its own it plays.
        return if (link != null && service == MusicService.YOUTUBE_MUSIC) asked.askToPlay("play_from_uri") { playFromUri(Uri.parse(link), Bundle()) }
        else asked.askToPlay("play_from_search") { playFromSearch(searchQuery(song), wanted) }
    }

    // The app may be installed as a build patched from it, under a name of its own, or as its TV app.
    // Opened, the app loads that song, and an error as it does is no answer to what was asked of it before.
    override fun openSong(app: String, link: String): Boolean = (openSearch(app, link) || MusicService.appLinksIn(app, link).any { (packageName, its) ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(its)).setPackage(packageName)
            // Qobuz may have to be opened again if the song doesn't start, see [QobuzNumbers].
            val openedApp = if (MusicService.ofOwnApp(packageName) == MusicService.QOBUZ) {
                context.openLeavingTimeToOpenAgain(intent)
            } else {
                context.tryStartMusicActivity(intent)
            }
            openedApp.also { if (it) opened = packageName }
        }.getOrDefault(false)
    }).also { if (it) endRepeatWatch() }

    // An app that opens no page of its website's is asked for the search in the link, if it holds one.
    private fun openSearch(app: String, link: String): Boolean {
        val search = MusicService.searchIn(app, link, asking = null)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        return context.tryStartActivityTwice(search).also { if (it) opened = app }
    }

    override fun playsOnlyInFront(app: String) = onlyInFront.any { sameApp(app, it, context::hasApp) }

    override fun unlocked(): Boolean = context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private val phoneLocks by lazy { PhoneLocks.shared(context) }

    override fun lockCount(): Long = phoneLocks.count()

    override fun lockless(): Boolean = !context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    override fun wakeScreen() {
        // Android's replacement, an activity that turns the screen on, is blocked from the background unless
        // Crosstune may show over other apps (seen on Android 16); this wake lock works for every app.
        @Suppress("DEPRECATION")
        val wakes = PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
        context.getSystemService(PowerManager::class.java).newWakeLock(wakes, "crosstune:next song").acquire(WAKE_MS)
    }

    // From the background, Android only lets the activity start if Crosstune may show over other apps, and a
    // blocked start doesn't say so. Otherwise a notification is one tap back: Android sends that tap itself.
    // Left alone when the app opened wouldn't play in the background, as it would stop as soon as it's left.
    override fun comesBack() {
        if (opened?.let(onlyInFront::contains) == true) return
        val back = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try {
            context.startActivity(back)
        } catch (_: RuntimeException) {
            // A phone that won't let it start from behind may say so by throwing: the notice still brings it back.
        }
        if (!comesBackByItself()) context.noticeToReturn(back)
    }

    override fun comesBackByItself(): Boolean = Settings.canDrawOverlays(context)

    // What plays first, as [whatPlays] ranks it, so the bar, the sleep timer and practice never disagree.
    override fun nowPlaying(): Heard.Song? = (whatPlays() as? WhatPlays.Named)?.song

    override fun songForRecognition(): Heard.Song? = firstPlayingApp()?.let { playing(it, forRecognition = true) }

    // An ad isn't listened to for a song: it has none.
    override fun playsHereWithoutSong(): Boolean = firstPlayingApp()?.let {
        it.place() == Place.PHONE && !it.playsAd() && playing(it, forRecognition = true) == null
    } == true

    override fun playingUnnamed(): Unnamed? = (whatPlays() as? WhatPlays.Nameless)?.playing

    override fun whatPlays(): WhatPlays? =
        firstPlayingApp()?.let { app ->
            // Without playback state this is a station, not a song whose transport can be followed.
            if (app.playsAd()) WhatPlays.Ad(app.packageName)
            else app.playbackStateNow?.let { playing(app) }?.let(WhatPlays::Named) ?: WhatPlays.Nameless(app.unnamed())
        }

    private fun firstPlayingApp(): MediaController? =
        playingApps().minWithOrNull(compareBy(playsFirst) { Rank(said(it) != null, it.place(), it.playbackStateNow?.lastPositionUpdateTime ?: 0L) })

    override fun unnamedUpdates(): Flow<Unnamed?> = changes(::playingUnnamed)

    private fun MediaController.noteMediaReport(observer: Int, state: PlaybackState?) {
        controlling {
            val app = packageName ?: return@controlling
            clockLog.note("media_report", now) {
                put("observer", observer)
                put("app", app)
                put("session", sessionNumbers.peek(sessionToken) ?: org.json.JSONObject.NULL)
                put("present", state != null)
                if (state != null) {
                    put("state", state.state)
                    put("position_ms", state.position)
                    put("updated_ms", state.lastPositionUpdateTime)
                    put("speed", state.playbackSpeed.toString())
                    put("actions", state.actions)
                }
            }
        }
    }

    /** The sessions that can be read now; see [readable]. */
    private fun List<MediaController>.readable() = filter { it.readable() }

    /**
     * Whether the session can be read now. The system's media service answers for a session, not its app, so an app that
     * dies doesn't stop it. A transaction that fails, or the service itself failing, does: Android 8 to 14 then give no app,
     * and Android 16 throws as its app, how it plays or what it plays is asked. That session is left out, so the others still show.
     */
    private fun MediaController.readable() = try {
        playbackStateNow
        metadataNow
        packageName != null
    } catch (_: RuntimeException) {
        false
    }

    private fun activeSessions(): List<MediaController> = SessionReads.active { sessions.getActiveSessions(listener).readable() }.also { controllers ->
        val active = controllers.map { it.sessionToken }.toSet()
        late.keys.retainAll(active)
        covers.retainSessions(active)
        modes.retain(active)
        shared.lengths.retain(active)
    }

    /**
     * Has [control] reach the music apps. One that can't be reached is left as it is: notification access taken back
     * meanwhile, a transaction to the system's media service that failed, as for a parcel too large or that can't be
     * read, as an app's own extras, or that service itself failing. Android says each by throwing a RuntimeException of some kind.
     */
    private inline fun controlling(control: () -> Unit) {
        try {
            control()
        } catch (_: RuntimeException) {
            // The app plays on as it did.
        }
    }

    private fun activeSessionsOrEmpty(): List<MediaController> = runCatching { activeSessions() }.getOrDefault(emptyList())

    /**
     * The apps playing now, in no order: [whatPlays] ranks them, by [playsFirst] alone. Without the user's say-so Android shows none, and says so by
     * throwing. An app may still say it plays long after it stopped, e.g. a browser tab left behind, so one
     * playing on the phone is only believed while the phone is playing something. Cast to a TV, or
     * played on a computer, the phone itself stays quiet.
     */
    private fun playingApps(): List<MediaController> {
        val sounding = SessionReads.sounding(audio::isMusicActive)
        val all = if (hasAccess()) activeSessionsOrEmpty() else emptyList()
        val eligible = all.filter { it.packageName != context.packageName && !it.leftBehind() }
        val playing = eligible.filter { it.playbackStateNow?.state == PlaybackState.STATE_PLAYING && (sounding || it.remote()) }
        if (playing.isNotEmpty() || !sounding) return playing
        // The phone's sound does not say whose it is: Android withholds the app from the audio playback
        // configurations an ordinary app can read, and a session with no state has no clock to follow.
        // So the sound only counts when this session is the one candidate: no other session without
        // state could be the source. Simple Radio also puts up a foreground media notification for the
        // exact session and takes it down at pause, even when the title stays.
        val notices = radioNotices.value
        val radio = eligible.filter { it.playbackStateNow == null }.singleOrNull()?.takeIf {
            it.packageName == RadioNotice.PACKAGE && it.local() && it.sessionToken in notices &&
                !it.metadataNow?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()
        }
        return listOfNotNull(radio)
    }

    /** What the app [packageName] is called, as Android shows it. */
    private fun labelOf(packageName: String): String? = SessionReads.label(packageName) {
        runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() } }.getOrNull()
    }

    override fun recording(song: MusicMetadata): MusicMetadata? {
        if (!hasAccess()) return null
        return activeSessionsOrEmpty()
            .filter { it.packageName != context.packageName && it.plays(song) }
            .sortedWith(nearestFirst)
            // plays() already checked the session's title and artist. YouTube's video-title
            // parser can mistake a bilingual title's first half for an artist.
            .firstNotNullOfOrNull { playing(it, song.lengthMs, songLength = it.streamSongLength(song))?.let { heard -> heard.metadata.copy(title = song.title, artist = song.artist) } }
    }

    override fun nowPlayingUpdates(): Flow<Heard.Song?> = changes {
        nowPlaying()?.takeUnless { song ->
            synchronized(queueWatchers) { queueWatchers.any { (token, watch) -> watch.waitingForMark != null && sessionNumbers.peek(token) == song.session } }
        }
    }

    /** A session between two reports is still playing. A lookup must wait for its choice or an actual stop. */
    private data class ActiveSong(val confirmed: AppPlays?)

    override fun plays(app: String): Flow<AppPlays?> = changes {
        activeSessionsOrEmpty()
            .filter { sameApp(app, it.packageName, context::hasApp) }
            .firstNotNullOfOrNull(::appPlays)
    }.transform { active ->
        if (active == null) emit(null) else active.confirmed?.let { emit(it) }
    }

    private fun appPlays(controller: MediaController): ActiveSong? {
        // Pair the song, its place in the queue and the end check with the same playback state.
        val playback = controller.playbackStateNow ?: return null
        val ended = controller.ended(playback)
        // An ad is no song the app plays, nor one it was asked to. What it plays after is.
        if (controller.playsAd() || (!ended && playback.state in NOT_PLAYING)) return null
        val playing = playing(controller)
        // YouTube can give a video a title and an artist without saying it's music.
        val song = playing?.metadata ?: controller.named() ?: return null
        val number = playback.activeQueueItemId.takeIf { it != MediaSession.QueueItem.UNKNOWN_ID.toLong() }
        // A playlist can stop or renumber itself on a mismatched pair. If the number never
        // arrives, follow the title as we do for a player that doesn't number its songs.
        val id = if (number == null) null else when (controller.queueReport()) {
            QueueReport.WAIT -> return ActiveSong(null)
            QueueReport.TITLE_ONLY -> null
            QueueReport.READY -> number
        }
        val queue = SessionReads.queue(controller, queueOf).orEmpty()
        val previous = queue.getOrNull(queue.indexOfFirst { it.queueId == id } - 1)?.queueId
        return ActiveSong(AppPlays(song, id, ended, previous, playing = !ended && playback.state == PlaybackState.STATE_PLAYING,
            session = sessionNumbers.of(controller.sessionToken), ad = playing?.ad ?: false, paused = playback.state == PlaybackState.STATE_PAUSED))
    }

    override fun adUpdates(app: String): Flow<Boolean> = changes {
        // Only the app's own sessions: the other builds that stand for an app are all of YouTube or YouTube Music, whose ad
        // marks aren't believed.
        activeSessionsOrEmpty().any {
            it.packageName == app && it.playsAd() && it.playbackStateNow?.state == PlaybackState.STATE_PLAYING
        }
    }.distinctUntilChanged()

    /**
     * How long the song the app plays is: as it said first, while it plays on, see [keptLength],
     * then steadied in [SteadyLengths]. Its clock goes by [saidLength].
     */
    private fun MediaController.lengthOf(metadata: MediaMetadata, asked: Long?): Long? =
        metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }?.let { raw ->
            songUnderAd(metadata, asked) ?: steady(metadata, keptLength(metadata, raw))
        }

    /**
     * How long the app itself says what it plays is, steadied in [SteadyLengths] unless [keptLength] is holding an
     * earlier radio length (so growing stream lengths do not enter [SteadyLengths], Issue #1644). Under an ad, the
     * song's: see [songUnderAd].
     */
    private fun MediaController.saidLength(metadata: MediaMetadata, asked: Long? = null): Long? =
        metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }?.let { raw ->
            songUnderAd(metadata, asked) ?: if (keptLength(metadata, raw) != raw) raw else steady(metadata, raw)
        }

    private fun MediaController.steady(metadata: MediaMetadata, duration: Long): Long = lengths.of(
        metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
        metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
        duration,
        packageName,
    )

    /**
     * How long the song is, as its session said first, while it plays on. A radio app without a media ID can say how
     * long its stream has played, and a little more, as the song's length, and longer each minute the same song plays
     * on, as VRadio does, with a new playback state (Issue #1581). Taken as the song's, the song turned into another
     * recording each minute, and its words loaded again. So a longer length said for the same unnamed recording, after
     * a real playback state moved forward, isn't the song's, and the first one stays; it's still how long it has played,
     * for its clock (Issue #998). Sessions with a media ID already keep one recording across duration fixes, and
     * metadata-only corrections (even when Android 16 projects [getPlaybackState] forward) still take the new length.
     * Apps that say an ad's length under the song's name, then the song's, have their own way, see [songUnderAd].
     */
    private fun MediaController.canKeepLength(metadata: MediaMetadata): Boolean =
        !namesAdsAsSongs() && !playsUnmovableAd() && metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).isNullOrBlank()

    private fun MediaController.keptLength(metadata: MediaMetadata, said: Long): Long {
        if (!canKeepLength(metadata)) return said
        val state = playbackStateNow
        return shared.lengths.of(sessionToken, metadata, state?.activeQueueItemId, state?.saidClock(), said, now())
    }

    /** Where this state says what plays is, when it says. */
    private fun PlaybackState.saidClock(): PlaybackClock? = takeIf { position >= 0 }?.clock()

    /** Where this state says what plays is: from when it last said so, as since then it moved on at its own speed. */
    private fun PlaybackState.clock(): PlaybackClock =
        PlaybackClock(position, lastPositionUpdateTime.takeIf { it > 0 } ?: now(), playbackSpeed.takeIf { it > 0f } ?: 1f, state == PlaybackState.STATE_PLAYING)

    /**
     * Free YouTube Music can report the next song's name with the ad's duration. YouTube can also
     * disable seeking during a pre-roll. In either case, use the longer song duration only when
     * the player reports less than [LONGEST_AD_MS] and the link or a previous play gives us evidence.
     * A short recording that matches [asked] keeps its own duration. Without a known longer version
     * we take the player at its word.
     */
    private fun MediaController.songUnderAd(metadata: MediaMetadata, asked: Long?): Long? {
        if (!namesAdsAsSongs() && !playsUnmovableAd()) return null
        val length = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)
        if (length !in 1 until LONGEST_AD_MS) return null
        // As long as the song asked for, it's that song: a short version, e.g. a radio edit, of one heard longer before.
        if (asked != null && abs(asked - length) <= ExactMatcher.SAME_LENGTH_MS) return null
        val known = lengths.known(metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(), metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty())
        // The one said last, of the song's versions, when not asked for one.
        return (listOfNotNull(asked) + known.asReversed()).firstOrNull { it >= LONGEST_AD_MS }
    }

    /**
     * Whether it plays an ad between songs, as it marks one: Spotify's free plan marks each with [ADVERTISEMENT], and
     * names it as a song, by the advertiser (Issue #1323). Only the mark tells, as the rest is said in the phone's
     * language, and an ad's length is a short song's too.
     */
    private fun MediaController.playsAd(): Boolean = metadataNow?.let { marksAd(it) } == true

    /**
     * Whether [metadata] is of an ad, as this app marks one. YouTube Music and YouTube have rules of their own for their
     * ads, see [songUnderAd]: YouTube Music keeps the song's name through its ads, and the bar and the player keep the song.
     * YouTube Music was seen not to mark its ads: two in a row on the Samsung (2026-11-30) said no mark. YouTube's weren't
     * seen, as none came in 7 videos. Should either mark them, its own rules still hold.
     */
    private fun MediaController.marksAd(metadata: MediaMetadata): Boolean =
        MusicService.ofPackage(packageName) !in YOUTUBE_APPS && metadata.getLong(ADVERTISEMENT) != 0L

    /** What plays, as the app names it. */
    private fun MediaController.named(): MusicMetadata? =
        metadataNow?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?.let { MusicMetadata(it, metadataNow?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()) }

    private fun MediaController.waitingClock() = synchronized(queueWatchers) { queueWatchers[sessionToken]?.song?.waiting }

    private enum class QueueReport { READY, WAIT, TITLE_ONLY }

    /** A player can correct a title without repeating the state. The queue can resume while the clock stays unknown. */
    private fun MediaController.queueReport() = synchronized(queueWatchers) {
        val song = queueWatchers[sessionToken]?.song
        when {
            song == null -> QueueReport.READY
            song.queueTitleDue != null -> QueueReport.WAIT
            !song.waitingForState -> QueueReport.READY
            song.refreshAt != null -> QueueReport.WAIT
            else -> QueueReport.TITLE_ONLY
        }
    }

    /** Only the song's own pause or stop can mark the end of a playlist. */
    private fun MediaController.ended(state: PlaybackState): Boolean {
        if (waitingClock() != null) return false
        val duration = metadataNow?.let { saidLength(it) } ?: return false
        return state.state in STILL && state.position >= duration - ENDED_WITHIN_MS
    }

    override suspend fun playList(app: String, link: String, mustStart: Boolean): Boolean {
        val asked = activeSessionsOrEmpty().firstOrNull { sameApp(app, it.packageName, context::hasApp) }
            ?: waker.wake(MusicService.appsFor(app))
            ?: return false
        return watchStart(asked, mustStart) { asked.askToPlay("play_from_uri") { playFromUri(Uri.parse(link), Bundle()) } }
    }

    /** What [read] says, again whenever an app starts, pauses, stops, changes songs or its queue. */
    private fun <T> changes(read: () -> T): Flow<T> = callbackFlow {
        var watched: List<Pair<MediaController, MediaController.Callback>> = emptyList()
        val guard = ObserverGuard { isActive }
        fun update() { trySend(SessionReads.together(read)) }
        val refreshQueue = queueRefresh(guard, { watched.map { it.first } }, ::update)
        fun updateQueue() {
            update()
            // A lookup can finish on this report and stop the list, closing both observers before update returns.
            guard.act { scheduleQueueRefresh(watched.map { it.first }, refreshQueue) }
        }
        // What the sessions say is read once all they said with it is told: see SharedSessions.soon.
        val told = Runnable { guard.act(::update) }
        val moved = Runnable { guard.act(::updateQueue) }
        val coverChanges = launch { covers.updates.collect { shared.soon(told) } }
        fun watch(controllers: List<MediaController>) = guard.act {
            val before = watched
            watched = emptyList()
            watchControllers(before, controllers, record = { watched = watched + it }) { controller ->
                // Metadata can change while no screen was watching this session.
                covers.forget(controller.sessionToken)
                // What the session said is the session's, shared by every screen that watches it, and true still as
                // this one closes. Each read asks whether a screen watches it, so none needs this screen open.
                val metadataHeard = Runnable { controller.metadataArrived() }
                val stateHeard = Runnable { controller.playbackArrived() }
                object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        covers.forget(controller.sessionToken)
                        shared.soon(metadataHeard)
                        shared.soon(moved)
                    }
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        controller.stateArrived(state)
                        shared.soon(stateHeard)
                        shared.soon(moved)
                    }
                    override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = shared.soon(told)
                    // An ended session says nothing new, so the cover it had is still its cover till it's unlisted.
                    override fun onSessionDestroyed() = shared.soon(told)
                    override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = shared.soon(told)
                }
            }
            updateQueue()
        }
        var listed: List<MediaController> = emptyList()
        val relisted = Runnable { watch(listed.readable()) }
        val changed = MediaSessionManager.OnActiveSessionsChangedListener { listed = it.orEmpty(); shared.soon(relisted) }
        // Audio can fall silent before a player updates its session, or start after it says PLAYING.
        val sounding = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = shared.soon(told)
        }
        // A state flow, so it also says what plays first, even when Android won't let the sessions be watched.
        launch { radioNotices.collect { shared.soon(told) } }
        // Heard without access too, so once it's back, a follower started without it hears what plays: see SharedSessions.allowedAgain.
        audio.registerAudioPlaybackCallback(sounding, handler)
        try {
            shared.listenForSessions(changed, listener)
            watch(activeSessions())
        } catch (_: RuntimeException) {
            // Without notification access Android refuses session watching; radio notices still flow above.
        }
        awaitClose {
            guard.close {
                coverChanges.cancel()
                handler.removeCallbacks(refreshQueue)
                shared.stopListeningForSessions(changed)
                audio.unregisterAudioPlaybackCallback(sounding)
                stopWatching(watched)
            }
        }
    }.distinctUntilChanged()

    /** A song's own length from recognition or a link, rather than VRadio's growing stream duration. */
    private fun MediaController.streamSongLength(song: MusicMetadata): Long? =
        if (packageName == VRADIO) song.songDurationMs else null

    /** What [controller] plays, as a song, unless it names none; [asked] is how long the song asked for is, when known. */
    private fun playing(controller: MediaController, asked: Long? = null, forRecognition: Boolean = false, songLength: Long? = null): Heard.Song? {
        if (controller.packageName == RadioGarden.PACKAGE) return null
        val told = SessionReads.said(controller)
        val metadata = told.metadata ?: return null
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        // A dash in a browser tab or stream title can look like an artist and song. For recognition,
        // use the audio when the session only supplies that title.
        if (forRecognition && MetadataParsers.noArtist(artist)) return null
        if (Songless.namesNoSong(title, artist, controller.songName(title, artist))) return null
        val named = said(controller, asked, metadata) ?: return null
        val artwork = coverOf(metadata, told.number, controller.sessionToken)
        // Where a video is isn't where its song is, as it may open with more, so it isn't given.
        // Nor where a song waiting for an ad to end is, as it isn't playing yet.
        val follows = following(controller, asked)
        val clock = follows?.songClock()
        val id = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        val uri = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)
        val duration = controller.lengthOf(metadata, asked)
        return Heard.Song(named.copy(
            lengthMs = songLength ?: named.lengthMs,
            artworkUrl = artwork,
            url = uri?.takeIf(String::isNotBlank) ?: id?.takeIf { MusicLinks.parse(it) is LinkInput.Link },
            recordingId = RecordingKey.playing(controller.packageName, id, duration),
            playedBy = controller.packageName
        ), appleMusicId = null, offsetMs = clock?.positionMs, startedAtMs = clock?.atMs, app = controller.packageName,
            speed = clock?.speed ?: 1f, ad = follows?.ad == true, session = sessionNumbers.of(controller.sessionToken))
    }

    /**
     * What [controller] says it plays, read as a song's title and artist, even a station's name, as Crosstune
     * once took it; null when it says nothing a song could be read from, e.g. no title, or a video that doesn't
     * say it's music. What plays is ranked by it, see [playsFirst].
     */
    private fun said(controller: MediaController, asked: Long? = null, snapshot: MediaMetadata? = controller.metadataNow): MusicMetadata? {
        val metadata = snapshot ?: return null
        // An ad says the advertiser's name where a song's title goes, and Spotify "Advertisement • 1 of 2" where its artist does.
        if (controller.marksAd(metadata)) return null
        val (said, by) = controller.names(metadata)
        val named = controller.songName(said, by) ?: return null
        if (named.unnamed) return named.takeUnless { controller.isVideo() }
        val (title, artist) = named
        // With no album outside a music app it's most likely a video, "Artist - Song (Official Video)" by "ArtistVEVO",
        // named as a song the way a YouTube link is; a video that doesn't say it's music is no song.
        // YouTube Music plays videos with no album too, all of them music, "Queen - Bohemian Rhapsody (Lyrics)" by "7clouds".
        // A music app's "Song - Remastered" stays whole.
        // A song's length tells its versions apart; a video's is the video's, which may open with more.
        return when {
            !controller.isVideo() -> MusicMetadata(
                title, artist, lengthMs = controller.lengthOf(metadata, asked),
                album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)?.ifBlank { null }
            )
            MusicService.ofPackage(controller.packageName) == MusicService.YOUTUBE_MUSIC ->
                MetadataParsers.youtubeVideo(title, artist)?.let { it.copy(album = youtubeMusicInstrumentalAlbum(metadata, it.artist)) }
            // A computer's video, as KDE Connect shows one, is only a song when it says so plainly: a
            // talk show's "Show - Episode 12" isn't, though a video on the phone named so is taken as one.
            controller.mirrored() -> MetadataParsers.musicVideo(title, artist, byDash = false)
            else -> MetadataParsers.musicVideo(title, artist)
        }
    }

    /**
     * When YouTube Music omits [MediaMetadata.METADATA_KEY_ALBUM], its display subtitle can still carry
     * "Artist • Album" (or "Artist • Album • Year"). Recover only a confirmed instrumental album for the same artist,
     * leaving regular videos unclassified as albums (Issue #1089).
     */
    private fun youtubeMusicInstrumentalAlbum(metadata: MediaMetadata, artist: String): String? {
        val subtitle = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: return null
        val parts = subtitle.split(" • ")
        if (parts.size < 2 || !SongNames.sameArtist(parts[0], artist)) return null
        return parts[1].trim().takeIf(SongNames::albumOfInstrumentals)
    }

    /** The cover the app shows: its link on the web, or the picture itself; see [ownCover]. */
    private fun coverOf(metadata: MediaMetadata, said: Long?, session: MediaSession.Token): String? =
        listOf(MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            .mapNotNull(metadata::getString).firstOrNull { it.startsWith("https://") } ?: ownCover(metadata, said, session)

    /**
     * The cover the app shows, when it gives no link to one, e.g. YouTube Music for a song no other
     * store has: kept as a file with the covers downloaded, once a song, so it shows like those.
     */
    private fun ownCover(metadata: MediaMetadata, said: Long?, session: MediaSession.Token?): String? = SessionReads.cover(metadata) {
        // Asking whether it has a picture doesn't take the picture out, as reading it does.
        if (COVERS.none(metadata::containsKey)) null else covers.of(said, session, listOf(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_ARTIST,
            MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_MEDIA_ID, MediaMetadata.METADATA_KEY_MEDIA_URI).map(metadata::getString)) {
            COVERS.firstNotNullOfOrNull(metadata::getBitmap)
        }
    }

    private fun following(controller: MediaController, asked: Long?, playbackState: PlaybackState? = controller.playbackStateNow, songLength: Long? = null): Following? {
        // Stopped, or failing, e.g. a video that won't play in the background, it plays nothing to follow.
        val state = playbackState?.takeIf { it.state !in NOT_PLAYING } ?: return null
        val matches = controller.clockMatches(state)
        // An app that doesn't say where it is gives nothing to keep the words in time with.
        if (state.position < 0) return null
        val app = labelOf(controller.packageName)
        val said = state.clock()
        // Under an ad, the song waits at its start until the ad's over. So does one that stops to load as its ad ends.
        val metadata = controller.metadataNow
        val loading = state.state == PlaybackState.STATE_BUFFERING || state.state == PlaybackState.STATE_CONNECTING
        val adLoading = state.state == PlaybackState.STATE_BUFFERING && controller.adEnding(metadata, state)
        val ad = adLoading || metadata?.let { controller.songUnderAd(it, asked) } != null
        val reported = if (ad) said.copy(positionMs = 0, playing = false) else said
        val waiting = if (ad) null else controller.waitingClock()
        val clock = queueClock(controller, state, reported, matches, said.atMs)
        val duration = metadata?.let { controller.lengthOf(it, asked) }
        return Following(
            waiting ?: clock, app, state.actions and PlaybackState.ACTION_SEEK_TO != 0L, controller.packageName, controller.isVideo(),
            canSkipNext = state.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            canSkipPrevious = state.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
            durationMs = songLength ?: metadata?.let { controller.saidLength(it, asked) },
            recording = RecordingKey.playing(controller.packageName, metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), duration),
            shuffle = modes.shuffles(controller),
            repeat = modes.repeats(controller),
            like = controller.likeIn(state),
            ad = ad,
            timingKnown = waiting == null,
            loading = loading || waiting != null
        )
    }

    /**
     * Whether the song [app] plays is liked there, as its [like] shows: Spotify says so by which button it
     * shows, the others by how they draw the one button, whatever the language. Null when it can't be told.
     */
    private fun liked(app: String, like: PlaybackState.CustomAction): Boolean? = when (like.action) {
        SPOTIFY_LIKED -> true
        SPOTIFY_LIKE -> false
        // YouTube Music's is filled once liked and outlined before; TIDAL's, filled or plain.
        else -> drawingName(app, like.icon)?.let { drawing ->
            when {
                "fill" in drawing -> true
                "outline" in drawing || drawing.endsWith("favorite") -> false
                else -> null
            }
        }
    }

    /** The songs after the one [controller] plays, in its queue; none when it doesn't say where in it it is. */
    private fun upNext(controller: MediaController): List<Queued> {
        if (controller.queueReport() == QueueReport.WAIT) return emptyList()
        val queue = SessionReads.queue(controller, queueOf).orEmpty()
        val at = queue.indexOfFirst { it.queueId == controller.playbackStateNow?.activeQueueItemId }
        if (at < 0) return emptyList()
        return queue.drop(at + 1).map {
            val art = it.description.iconUri?.toString()?.replace(SIZED_COVER, "=w$QUEUED_COVER_PX-h$QUEUED_COVER_PX")
            Queued(it.description.title?.toString().orEmpty(), it.description.subtitle?.toString().orEmpty(), it.queueId, art)
        }
    }

    /** Music apps also play singles and local files with no album tag; YouTube Music leaves it out only for videos. */
    private fun MediaController.isVideo(): Boolean =
        packageName != VRADIO && metadataNow?.getString(MediaMetadata.METADATA_KEY_ALBUM).isNullOrBlank() &&
            MusicService.ofPackage(packageName).let {
                it == MusicService.YOUTUBE || it == MusicService.YOUTUBE_MUSIC ||
                    (it == null && !MetadataParsers.noArtist(metadataNow?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()))
            }

    /**
     * A session left behind, e.g. a browser tab that once played: it says it plays, but not where,
     * and hasn't said anything for long.
     */
    private fun MediaController.leftBehind(): Boolean {
        val state = playbackStateNow ?: return false
        return state.position < 0 && now() - state.lastPositionUpdateTime > LEFT_BEHIND_MS
    }

    private fun MediaController.route(): Int? = SessionReads.route(this)

    private fun MediaController.local(): Boolean = route() == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL

    /** Playing on another device, e.g. a TV a music app casts to, or a computer KDE Connect shows here. */
    private fun MediaController.remote(): Boolean = route() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE

    /** A music app's own song, cast to a TV: still the phone's, played and paused from it. */
    private fun MediaController.cast(): Boolean = remote() && MusicService.ofPackage(packageName) != null

    /** Only shown here from another device, e.g. a computer's player through KDE Connect: what the phone itself plays comes first. */
    private fun MediaController.mirrored(): Boolean = remote() && !cast()

    private fun MediaController.place(): Place = if (mirrored()) Place.ELSEWHERE else if (cast()) Place.CAST else Place.PHONE

    /**
     * What the phone itself plays, then what it casts, then what another device plays; among each, the
     * one that last said where it is, over one that said so long ago. A computer's player says so every
     * second, but the phone's own music app is what the phone plays.
     */
    private val nearestFirst = compareBy<MediaController> { it.place() }.thenByDescending { it.playbackStateNow?.lastPositionUpdateTime ?: 0L }

    /** Whether what this app has [playing] is known to be another recording than [song], whatever it's named. */
    private fun MediaController.anotherRecording(playing: MediaMetadata, song: MusicMetadata): Boolean {
        val length = lengthOf(playing, song.lengthMs)
        val recording = RecordingKey.playing(packageName, playing.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), length)
        if (song.recordingId?.startsWith("$packageName:") == true && recording != null && song.recordingId != recording) return true
        // Far from as long as the song, it's another version of it, e.g. the album's take of a single; a video may open with more.
        // As far off as a song found for a link may be, or the one Crosstune had the app play wouldn't be followed there:
        // a remaster on Deezer is 3:28, and the same song on YouTube Music 3:32.
        return packageName != VRADIO && !isVideo() && length != null && song.lengthMs?.let { abs(it - length) > ExactMatcher.SAME_LENGTH_MS } == true
    }

    private fun MediaController.plays(song: MusicMetadata): Boolean {
        if (packageName == RadioGarden.PACKAGE) return false
        val playing = metadataNow ?: return false
        // An ad has no song, whatever it's named: one taken for a song before, as by an earlier Crosstune, is over.
        if (marksAd(playing) || anotherRecording(playing, song)) return false
        val (title, artist) = names(playing)
        if (MetadataParsers.noArtist(artist)) return playsWithNoArtist(title, artist, song)
        return SongNames.names(title, artist, song)
    }

    /** A station or untagged file has no artist to support a partial title match. */
    private fun MediaController.playsWithNoArtist(title: String, artist: String, song: MusicMetadata): Boolean {
        val named = songName(title, artist)
        if (named?.unnamed == true) return false
        val fileTitle = MetadataParsers.withoutAudioExtension(title)
        if (fileTitle != title && named != null && named.artist.isNotBlank()) {
            if (!SongNames.sameArtist(named.artist, song.artist)) return false
            // Files can be asked for by the track or by their whole literal title, including both sides of the dash.
            val requested = MetadataParsers.withoutAudioExtension(song.title)
            return (SongNames.names(named.title, "", song) && SongNames.wholeTitle(named.title, song.title)) ||
                SongNames.wholeTitle(fileTitle, requested, keepNotes = true)
        }
        if (!SongNames.names(title, "", song)) return false
        return SongNames.wholeTitle(title, song.title) || named?.creditMatches(song) == true
    }

    private fun MusicMetadata.creditMatches(song: MusicMetadata): Boolean =
        artist.isNotBlank() && SongNames.sameArtist(artist, song.artist) && SongNames.wholeTitle(title, song.title)
}

/** Installed from a file rather than by an app store, which Android 13 and later restrict settings for. */
private val fromAFile = setOf(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE, PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)

/** How long an app asked to play in the background has to say it does, before it's taken as not playing. */
internal const val START_MS = 3_000L

/** How long an app asked to play on from behind has to keep playing: YouTube without Premium stops 8 ms after it says it plays. */
internal const val PLAYS_ON_MS = 1_000L


/**
 * What [read] makes of each key, read once while kept: only the [kept] asked of last are kept. Its reads aren't
 * locked, so two at once may read one key twice, which costs a read and nothing else.
 */
internal class KeptReads<K, V>(kept: Int, private val read: (K) -> V) {
    /** Each key read, the one asked of least lately first. */
    private val values = RecentMap<K, Read<V>>(kept)

    /** What a key read as, even null. */
    private class Read<V>(val value: V)

    fun of(key: K): V {
        synchronized(values) { values[key] }?.let { return it.value }
        val value = read(key)
        synchronized(values) { values[key] = Read(value) }
        return value
    }
}

/**
 * VRadio reports a single clock across songs (Issue #1600). Its duration grows by the minute and can
 * match a song by chance. Neither a whole-minute duration nor a missing seek button tells us this
 * about another app.
 */
private const val VRADIO = "com.ilv.vradio"

internal val Following.streamClock: Boolean get() = appPackage == VRADIO

/** A first tap can place a stream or a video on its own clock. An ad or a pending song has no place to mark. */
internal val Following.canSyncLine: Boolean get() = !ad && (timingKnown || reportedPositionMs != null)

/** The stream length can identify a session, but only a link or a hearing can say how long its song is. */
internal val MusicMetadata.songDurationMs: Long? get() = if (playedBy == VRADIO) null else lengthMs

internal fun Following.recordingDuration(song: MusicMetadata?): Long? = if (streamClock) song?.songDurationMs else durationMs

private fun Following.songClock(): PlaybackClock? =
    clock.takeIf { it.playing && !video && !streamClock }

/** A station stream can repeat the artist at the start of the title ("Artist - Song"). */
private fun vRadioTitle(title: String, artist: String): String {
    val left = title.substringBefore(" - ", "")
    val right = title.substringAfter(" - ", "").trim()
    return if (right.isNotEmpty() && SongNames.same(left, artist)) right else title
}

/** How many titles and artists apps said are kept as read: more than a phone has apps playing at once. */
private const val SONGS_READ_KEPT = 32

/** How many sessions keep their numbers: more than a phone has apps playing at once. */
private const val SESSIONS_KEPT = 32

/**
 * Each session's number, by its token, the same in every follow of it; see [Following.session]. Only the [kept]
 * numbered or asked of last keep theirs. Numbering is locked, unlike [KeptReads], as a session numbered twice at
 * once would get two numbers, and whoever was handed the other one would find no app by it.
 */
internal class SessionNumbers(kept: Int) {
    /** Each session's number, the one asked of least lately first. */
    private val numbers = RecentMap<MediaSession.Token, Int>(kept)
    private var numbered = 0

    /** A session's number, without numbering it or making it the one asked of last. */
    @Synchronized
    fun peek(token: MediaSession.Token): Int? = numbers.entries.firstOrNull { it.key == token }?.value

    @Synchronized
    fun of(token: MediaSession.Token): Int = numbers.getOrPut(token) { numbered++ }
}

/** Whether an older build left the phone's music muted for a card, to be heard again at the next start. */
internal const val QUIETED_KEY = "quieted_music"

/** How long a session that doesn't say where it is can stay quiet before it's taken as left behind. */
internal const val LEFT_BEHIND_MS = 10 * 60_000L

/**
 * The size in a cover's link, as YouTube Music's say how big to draw it: the 60 pixels it gives other
 * apps blur at a row's size, so a bigger one of the same cover is asked for.
 */
private val SIZED_COVER = phoneRegex("=w\\d+-h\\d+")
private const val QUEUED_COVER_PX = 180

/** How far behind where it was playing on to an app may say it is, and still be believed to be there instead. */
internal const val STALE_CLOCK_MS = 2_000L

/** A clock said this little behind is just how long saying it took, as YouTube Music says a song starts twice within a tenth or so. */
internal const val SAYING_MS = 300L

/** An app saying where it is to within this of where it was going is saying the same, and the timing log keeps it once. */
private const val SAME_CLOCK_NOTE_MS = 20L

/**
 * Where an app marks what it plays as an ad, 1 for one, as AndroidX's media library has it: Spotify says 0 for each
 * song, and its free plan 1 for each ad. Android's own [MediaMetadata] has no name for it.
 */
private const val ADVERTISEMENT = "android.media.metadata.ADVERTISEMENT"

/** The apps whose ads Crosstune knows by rules of their own, not by a mark: see [MediaSessionPlayback]'s songUnderAd. */
private val YOUTUBE_APPS = setOf(MusicService.YOUTUBE, MusicService.YOUTUBE_MUSIC)

/** Where Spotify marks a song it picked by itself, in its playback state's extras: see [MediaSessionPlayback]'s artistOf. */
private const val RECOMMENDATION = "com.spotify.music.extra.IS_RECOMMENDATION"

/** The exact trailing words seen on Spotify Free 9.2.8.2987 in English (Ireland). */
private const val RECOMMENDED_FOR_YOU = "Recommended for you"

// Spotify 9.2.10's sponsored_content_subtitle. Match the player's language independently
// of ours. In Japanese the sponsor comes first. A separator alone can belong to a real title.
private fun String.isSpotifySponsor(): Boolean =
    startsWith("Limited ads, thanks to ") ||
        startsWith("Anuncios limitados gracias a ") ||
        endsWith("の提供で、広告を限定して配信しています")

/** Exclusive cutoff for the duration check. Some ads exceed it (151,018 ms in Issue #1221). */
internal const val LONGEST_AD_MS = 150_000L

/**
 * How long YouTube Music has, once its ad ended, to start the song: it took 0.2 to 0.8 s on a phone. An ad's end is
 * also said no later than this into what plays: under 0.1 s there, and heard up to 0.7 s in when the phone was busy.
 */
internal const val AD_END_MS = 1_500L

private val AD_STATES = setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING)

/** Two clocks this close go on from the same: what an app says on a clock is exact to the millisecond. */
internal const val SAME_CLOCK_MS = 50L

/** Where an app puts the cover it shows, the song's own before its album's. */
private val COVERS = listOf(MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON)


/**
 * A music app's own button to like a song, or keep it, by what the app's session calls it. Most call it
 * the same whether it's liked or not, and what it's called and drawn with there says which; Spotify
 * shows one of two.
 */
private val LIKES = setOf(
    SPOTIFY_LIKE,
    SPOTIFY_LIKED,
    "thumbs_up_action", // YouTube Music
    "com.aspiro.tidal.player.action.TOGGLE_FAVORITE", // TIDAL
    "waze.thumbUp" // Amazon Music
)

/** Spotify's like, which it shows while the song isn't in the user's collection, and the one it shows once it is. */
private const val SPOTIFY_LIKE = "ADD_TO"
private const val SPOTIFY_LIKED = "CHECK_FILL"

/** A music app's own button to repeat, which goes round its ways as it does there, by what the app's session calls it. */
private val REPEATS = setOf("loop_mode_action") // YouTube Music

/** How long an app told to repeat the song has to refuse it with an error, as Spotify's free plan does at once. */
private const val REPEAT_ONE_ANSWER_MS = 3_000L

/** How long an app that refused repeating the song has to say it no longer repeats, before it's played again. */
private const val REPEAT_OFF_REACHES_MS = 3_000L

/** A stop still gives a position that can mark the end of its song. */
private val NO_CLOCK = setOf(PlaybackState.STATE_NONE, PlaybackState.STATE_ERROR)
private val NOT_PLAYING = NO_CLOCK + PlaybackState.STATE_STOPPED

/** States an app rests in, once its song ends with nothing after it. */
private val STILL = setOf(PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED)

/** How short of its song's length an app may stop, and still have played it to its end. YouTube stops a little past it. */
private const val ENDED_WITHIN_MS = 2_000L

/**
 * How long the screen is held on for Spotify to play a song opened with it off: 0.5 to 3 s worked on the Samsung.
 * Android counts the wake as using the phone, so the screen then stays on until it times out.
 */
private const val WAKE_MS = 1_000L

/** The notice that brings Crosstune back after a music app covered it. */
internal const val RETURN_CHANNEL = "return"

/** 1 is floating lyrics, 3 is ChatGPT sign-in, 4 is hearing, and 5 is a practice reminder. */
internal const val RETURN_NOTICE_ID = 6

/** Set once Android has been asked for the notice, so it isn't asked on every card. */
internal const val KEY_ASKED_RETURN = "asked_return_notifications"

/** Removes the notice, once Crosstune is in front again or the tap opened it. */
internal fun Context.dismissReturnToCard() {
    getSystemService(NotificationManager::class.java).cancel(RETURN_NOTICE_ID)
}

/**
 * Asks [launch] for notification permission once, while Crosstune is still in front, when it can't
 * show over other apps. Returns whether it asked, so what would leave can wait for the answer.
 * Turned down, the music app stays in front and Back still returns.
 */
internal fun Context.askToReturnToCard(launch: (String) -> Unit): Boolean {
    if (Settings.canDrawOverlays(this)) return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
    val prefs = appPreferences()
    if (prefs.getBoolean(KEY_ASKED_RETURN, false)) return false
    prefs.edit { putBoolean(KEY_ASKED_RETURN, true) }
    launch(android.Manifest.permission.POST_NOTIFICATIONS)
    return true
}

/** One tap back to the card. Android sends the tap, so it can start the activity the app itself no longer can. */
private fun Context.noticeToReturn(back: Intent) {
    val notices = getSystemService(NotificationManager::class.java)
    // In Crosstune's language: this is the app's own context, which below Android 13 speaks the phone's.
    val words = AppLanguage.words(this)
    notices.createNotificationChannel(NotificationChannel(RETURN_CHANNEL, words.getString(R.string.return_channel), NotificationManager.IMPORTANCE_HIGH))
    val options = ActivityOptions.makeBasic()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        options.setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS)
    }
    val open = PendingIntent.getActivity(this, RETURN_NOTICE_ID, back, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, options.toBundle())
    notices.notify(
        RETURN_NOTICE_ID,
        NotificationCompat.Builder(this, RETURN_CHANNEL)
            .setSmallIcon(R.drawable.ic_lyrics)
            .setContentTitle(words.getString(R.string.return_title))
            .setContentText(words.getString(R.string.return_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
    )
}

/**
 * Only Simple Radio's foreground media notification marker and session token are kept, never its content.
 */
internal object RadioNotice {
    const val PACKAGE = "com.streema.simpleradio"
    private val current = MutableStateFlow<Set<MediaSession.Token>>(emptySet())
    val tokens: StateFlow<Set<MediaSession.Token>> = current

    fun refresh(notices: Array<out StatusBarNotification>) {
        current.value = notices.asSequence().filter { it.packageName == PACKAGE }.mapNotNull { notice ->
            val notification = notice.notification
            val flags = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            if (notification.category != Notification.CATEGORY_TRANSPORT || notification.flags and flags != flags) null
            else runCatching {
                BundleCompat.getParcelable(notification.extras, Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            }.getOrNull()
        }.toSet()
    }
}

class NowPlayingListener : NotificationListenerService() {
    // Android starts Crosstune again for this after stopping it, so a playlist it played through carries on.
    override fun onListenerConnected() {
        refreshRadio()
        // Connected as notification access is given back, too: the followers of what plays need a new listener.
        SharedSessions.of(applicationContext).allowedAgain()
        MainActivity.playQueue(applicationContext).resume()
    }

    override fun onListenerDisconnected() = RadioNotice.refresh(emptyArray())

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == RadioNotice.PACKAGE) refreshRadio()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == RadioNotice.PACKAGE) refreshRadio()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        onNotificationRemoved(sbn)
        if (reason == REASON_CLICK && sbn.packageName != packageName) {
            PhoneLocks.shared(applicationContext).leftApp()
        }
    }

    private fun refreshRadio() = RadioNotice.refresh(runCatching { activeNotifications.orEmpty() }.getOrDefault(emptyArray()))
}

package com.astrovm.crosstune

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * A music app the test plays from: whether Crosstune may see it, or Android holds that back for now,
 * what it plays, and where it was moved to.
 */
internal class FakePlayback : PlaybackSource {
    var access = false
    var restricted = false
    val playing = MutableStateFlow<Following?>(null)
    val seeks: MutableList<Long> = CopyOnWriteArrayList()
    /** Each ask to play (true) or pause (false). */
    val plays: MutableList<Boolean> = CopyOnWriteArrayList()
    /** Each ask to go on to the next song (true) or back to the one before (false). */
    val skips: MutableList<Boolean> = CopyOnWriteArrayList()
    /** Each ask to shuffle (true) or play in order (false). */
    val shuffled: MutableList<Boolean> = CopyOnWriteArrayList()
    /** Each way it was asked to repeat. */
    val repeated: MutableList<Repeat> = CopyOnWriteArrayList()
    /** How many times it was told the player closed. */
    var asksForgotten = 0
    /** Run each time it's told so, to see what had happened by then. */
    var onAsksForgotten: () -> Unit = {}
    /** How many times its like was pressed. */
    var liked = 0
    /** Each song up next it was asked to play now, by its number. */
    val queuedPlayed: MutableList<Long> = CopyOnWriteArrayList()
    /** Each song asked for by name, and the app asked. */
    val songsAsked: MutableList<Pair<MusicMetadata, String?>> = CopyOnWriteArrayList()
    /** Each song's link given with it, when there was one. */
    val linksAsked: MutableList<String?> = CopyOnWriteArrayList()
    /** Whether there's an app to ask for a song. */
    var canPlaySongs = true
    /** Whether an app asked to play in the background starts; false as YouTube Music without Premium, which never does. */
    var startsInBackground = true
    /** The apps that can be asked for songs in the background, running or woken; any, when null. */
    var running: Set<String>? = null
    /** Whether it was seen not to play in the background, as the phone learns it, by failing to when asked. */
    private var onlyInFront = false
    /** Each app opened on a song's link, and the link. */
    val opened: MutableList<Pair<String, String>> = CopyOnWriteArrayList()
    /** How many times Crosstune came back to the front. */
    var cameBack = 0
    private val songs = MutableStateFlow<Heard.Song?>(null)

    /** [onThePhone], as its app names it, which a follow reads apart from [songs], whose watchers a test counts. */
    private val named = MutableStateFlow<Heard.Song?>(null)
    var onThePhone: Heard.Song?
        get() = songs.value
        set(value) {
            songs.value = value
            named.value = value
        }

    override fun close() = Unit

    override fun hasAccess() = access

    override fun restricted() = restricted

    /** Each song followed, once per time it's asked. */
    val followed: MutableList<MusicMetadata> = CopyOnWriteArrayList()

    /** What each app, by package, plays when a test has it apart from the rest; [playing] for any other. */
    val appPlaying = mutableMapOf<String, MutableStateFlow<Following?>>()

    /** The app each follow was asked for, null for any. */
    val followedApps: MutableList<String?> = CopyOnWriteArrayList()
    val followedSessions: MutableList<Int?> = CopyOnWriteArrayList()

    /** Till done, following says nothing, as an app may take a moment to say what it plays. */
    @Volatile
    var said: CompletableDeferred<Unit>? = null

    /** Additional sessions, including another session from an app already in [appPlaying]. */
    val extraSessions = mutableListOf<MutableStateFlow<Following?>>()
    val ignoredSeeks = mutableSetOf<Int>()
    val sessionSongs = mutableMapOf<Int, MusicMetadata>()
    val seekedSessions: MutableList<Int> = CopyOnWriteArrayList()
    private val sessionNumbers = mutableMapOf<MutableStateFlow<Following?>, Int>()
    private fun number(flow: MutableStateFlow<Following?>) = sessionNumbers.getOrPut(flow) { sessionNumbers.size }

    override fun matching(song: MusicMetadata): List<PlaybackMatch> {
        val all = (listOf(playing) + appPlaying.values + extraSessions).distinct()
        val counts = all.mapNotNull { it.value?.appPackage }.groupingBy { it }.eachCount()
        return all.mapNotNull { flow ->
            val state = flow.value ?: return@mapNotNull null
            val app = state.appPackage
            if (app != null && app == playsAd) return@mapNotNull null
            val ownSong = sessionSongs[number(flow)]
            val matches = if (ownSong == null) has(unnamed.value?.takeIf { it.app == app }?.played, onThePhone?.takeIf { it.app == app }?.metadata, song, null)
                else SongNames.names(ownSong.title, ownSong.artist, song)
            if (!matches) return@mapNotNull null
            PlaybackMatch(state.copy(session = number(flow)), forSession(flow), appSessions = counts[app] ?: 1)
        }
    }

    private fun forSession(flow: MutableStateFlow<Following?>): PlaybackSource = object : PlaybackSource by this {
        override fun follow(song: MusicMetadata, app: String?, session: Int?) = followed(song, app, flow.map { it?.copy(session = number(flow)) }, sessionSongs[number(flow)])
        override fun seekTo(song: MusicMetadata, positionMs: Long, app: String?, session: Int?) {
            seeks += positionMs
            seekedApps += app
            seekedSessions += number(flow)
            if (number(flow) !in ignoredSeeks) moved(flow, { _, _ -> positionMs }, { it.playing })
        }
        override fun playPause(song: MusicMetadata, play: Boolean, app: String?, session: Int?) {
            plays += play
            playedApps += app
            playedSongs += song
            moved(flow, { clock, at -> clock.positionAt(at) }, { play })
            onPlay(app, play)
        }
        override fun pauseApp(app: String) {
            pausedApps += app
            moved(flow, { clock, at -> clock.positionAt(at) }, { false })
        }
    }

    override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> {
        followedSessions += session
        return followed(song, app, app?.let(appPlaying::get) ?: playing)
    }

    private fun followed(song: MusicMetadata, app: String?, from: Flow<Following?>, ownSong: MusicMetadata? = null): Flow<Following?> {
        followed += song
        followedApps += app
        if (followsNow.loops()) return emptyFlow()
        val flow = if (ownSong == null) followedAs(song, app, from) else from.map { state -> state?.takeIf { SongNames.names(ownSong.title, ownSong.artist, song) } }
        return said?.let { later -> flow { later.await(); emitAll(flow) } } ?: flow
    }

    /**
     * What [app] plays, as following [song], matched as the real source does. [unnamed] is what the app it's
     * asked of plays, [app] or else the one followed, while it's there; any other app plays [song].
     */
    private fun followedAs(song: MusicMetadata, app: String?, flow: Flow<Following?>): Flow<Following?> =
        combine(flow, unnamed, named) { following, now, phone ->
            following?.takeIf {
                val asked = app ?: following.appPackage
                has(now?.takeIf { it.app == asked }?.played, phone?.takeIf { asked != null && it.app == asked }?.metadata, song, app)
            }
        }

    /**
     * Whether an app that plays [there], what names no song, or the song it [names], has [song], as the real source
     * has it: what names no song, asked for as [Unnamed.played], only of its [app], by just what it's called, or by
     * its title once the app names who sings it; a song, by its name, as [SongNames.names] has it. With nothing
     * [there], the app plays [song].
     */
    private fun has(there: MusicMetadata?, names: MusicMetadata?, song: MusicMetadata, app: String?): Boolean {
        if (song.unnamed) return app != null && (there?.let { it.title == song.title && it.artist == song.artist } ?: (names?.title == song.title))
        return there == null || SongNames.names(there.title, there.artist, song)
    }

    /** Whether what started isn't believed yet, as the phone's sound takes a moment to follow what an app says it plays. */
    var quietYet = false

    override fun nowPlaying() = (whatPlays() as? WhatPlays.Named)?.song

    /** Whether the artist on the player bar came from a title with no separate artist field. */
    var artistReadFromTitle = false

    override fun songForRecognition() = nowPlaying()?.takeUnless { artistReadFromTitle }

    override fun playsHereWithoutSong(): Boolean = when (val first = whatPlays()) {
        is WhatPlays.Named -> songWhere == Place.PHONE && artistReadFromTitle
        is WhatPlays.Nameless -> !first.playing.away
        is WhatPlays.Ad, null -> false
    }

    override fun recording(song: MusicMetadata) = onThePhone?.metadata

    /** Whether what's on the phone is yet to be said, as by a session slow to answer: [nowPlayingUpdates] says nothing till it's false. */
    val nowPlayingLate = MutableStateFlow(false)

    override fun nowPlayingUpdates(): Flow<Heard.Song?> = changes { (firstOf(onThePhone) as? WhatPlays.Named)?.song }.onStart { nowPlayingLate.first { !it } }

    /** How many are listening for what's on the phone. */
    val nowPlayingWatchers get() = songs.subscriptionCount.value

    /**
     * What an app has with no song named, e.g. a radio station, playing or paused, as its session says. It counts
     * as [PlaybackSource.playingUnnamed] only while it plays, as Android has it: while what the app plays, its own
     * in [appPlaying] or else [playing], isn't paused. A test that doesn't say how it plays has it playing.
     */
    val unnamed = MutableStateFlow<Unnamed?>(null)

    private fun playingOnly(unnamed: Unnamed?, following: Following?) = unnamed?.takeIf { !it.reportsState || following?.clock?.playing != false }

    /** Where [onThePhone] plays: on the phone, cast to a TV by its music app, or on another device, as KDE Connect shows a computer's. */
    var songWhere = Place.PHONE

    /**
     * When [onThePhone] and [unnamed] last said where they are, on their app's clock: of two in the same place, the
     * one that said so last plays first. [unnamed] plays [Unnamed.where] it says, as the real source has it.
     */
    var songAt = 0L
    var unnamedAt = 0L

    override fun playingUnnamed() = (whatPlays() as? WhatPlays.Nameless)?.playing

    private val ad = MutableStateFlow<String?>(null)

    /**
     * The app, by package, playing an ad between songs, which comes before all else, as it's what plays now: see
     * [WhatPlays.Ad]. Meanwhile that app plays no song, see [plays], and each change is said, as the real source's are.
     */
    var playsAd: String?
        get() = ad.value
        set(value) { ad.value = value }

    override fun whatPlays() = firstOf(onThePhone.takeUnless { quietYet })

    private fun firstOf(song: Heard.Song?): WhatPlays? = playsAd?.let(WhatPlays::Ad) ?: ranked(song)

    override fun adUpdates(app: String): Flow<Boolean> = ad.map { it == app }.distinctUntilChanged()

    // Ranked as the real source ranks them, by [playsFirst]; the song first when they tie.
    private fun ranked(song: Heard.Song?): WhatPlays? {
        val named = song?.let { WhatPlays.Named(it) to Rank(true, songWhere, songAt) }
        val nameless = playingOnly(unnamed.value, flowOf(unnamed.value?.app).value)?.let {
            WhatPlays.Nameless(it) to Rank(it.said, it.where, unnamedAt)
        }
        return listOfNotNull(named, nameless).minWithOrNull(compareBy(playsFirst) { it.second })?.first
    }

    override fun unnamedUpdates(): Flow<Unnamed?> = changes { (firstOf(onThePhone) as? WhatPlays.Nameless)?.playing }

    /** [read] again each time the song, what names none, or how that app plays changes, as Android says any of them did. */
    private fun <T> changes(read: () -> T): Flow<T> = channelFlow {
        combine(songs, unnamed, ad) { _, now, _ -> now }.collectLatest { now -> if (now == null) send(read()) else flowOf(now.app).collect { send(read()) } }
    }.distinctUntilChanged()

    /** The app each seek was sent to, null for any. */
    val seekedApps: MutableList<String?> = CopyOnWriteArrayList()

    /** The app each ask to play or pause was sent to, null for any. */
    val playedApps: MutableList<String?> = CopyOnWriteArrayList()
    val playedSongs: MutableList<MusicMetadata> = CopyOnWriteArrayList()

    /** Runs when an app is asked to play, for a test to have the app do as it would, e.g. pause itself. */
    var onPlay: (String?, Boolean) -> Unit = { _, _ -> }

    /**
     * Whether the app goes where it's sent, and plays or pauses when asked, saying so as it does, as a real one does. Off,
     * it only ever says what a test has it say, as one that ignores what it's asked, or for a test that says it all itself.
     */
    var obeys = false

    /** The clock the app says where it is on, as the code under test reads it. */
    var clock: () -> Long = System::currentTimeMillis

    /** What [app] plays, as followed: its own when a test has it apart, else [playing]. */
    private fun flowOf(app: String?) = app?.let(appPlaying::get) ?: playing

    /** Has what [app] plays say it's at [positionMs], playing or not, from now, as an app does once it's done what it was asked. */
    private fun moved(app: String?, positionMs: (PlaybackClock, Long) -> Long, playing: (PlaybackClock) -> Boolean) {
        moved(flowOf(app), positionMs, playing)
    }

    private fun moved(flow: MutableStateFlow<Following?>, positionMs: (PlaybackClock, Long) -> Long, playing: (PlaybackClock) -> Boolean) {
        val now = flow.value ?: return
        val at = clock()
        if (obeys) flow.value = now.copy(clock = PlaybackClock(positionMs(now.clock, at), at, now.clock.speed, playing(now.clock)))
    }

    val controlSeekSessions: MutableList<Int?> = CopyOnWriteArrayList()
    val playedSessions: MutableList<Int?> = CopyOnWriteArrayList()

    override fun seekTo(song: MusicMetadata, positionMs: Long, app: String?, session: Int?) {
        seeks += positionMs
        seekedApps += app
        controlSeekSessions += session
        moved(app, { _, _ -> positionMs }, { it.playing })
    }

    override fun playPause(song: MusicMetadata, play: Boolean, app: String?, session: Int?) {
        plays += play
        playedApps += app
        playedSongs += song
        playedSessions += session
        moved(app, { clock, at -> clock.positionAt(at) }, { play })
        onPlay(app, play)
    }

    /** Each app paused whatever it played, by package, once per pause: an app a card stopped is paused again while it's kept so. */
    val pausedApps: MutableList<String> = CopyOnWriteArrayList()

    /** Each app asked, by package, to play whatever it has. */
    val appsPlayed: MutableList<String> = CopyOnWriteArrayList()

    override fun playApp(app: String, session: Int?) {
        appsPlayed += app
    }

    override fun pauseApp(app: String) {
        pausedApps += app
        moved(app, { clock, at -> clock.positionAt(at) }, { false })
    }

    /** Each attempt to resume, including when the session no longer has the song. */
    var resumeAttempts = 0

    /** Require a session that still has the song, as the real source does. */
    var requireSongToResume = true

    private fun hasSongToResume(song: MusicMetadata, app: String?, session: Int?): Boolean =
        !requireSongToResume || (listOf(playing) + appPlaying.values + extraSessions).distinct().any { flow ->
            val state = flow.value ?: return@any false
            val name = state.appPackage
            if (app != null && name != app || session != null && state.session != session && number(flow) != session) return@any false
            val own = sessionSongs[number(flow)] ?: onThePhone?.takeIf { it.app == name }?.metadata
            has(unnamed.value?.takeIf { it.app == name }?.played ?: own, own, song, app)
        }

    // Asked to play on, as the phone's, it does unless it only plays in front.
    override suspend fun resume(song: MusicMetadata, app: String?, session: Int?): Boolean {
        resumeAttempts++
        if (!hasSongToResume(song, app, session)) return false
        plays += true
        playedApps += app
        playedSessions += session
        onPlay(app, true)
        return startsInBackground.also { if (!it) onlyInFront = true }
    }

    /** Each song an app was brought to the front to play on. */
    val broughtToFront: MutableList<MusicMetadata> = CopyOnWriteArrayList()

    override suspend fun bringToFront(song: MusicMetadata, app: String?, session: Int?, mayPlay: () -> Boolean): Boolean {
        if (!opens || !hasSongToResume(song, app, session) || !mayPlay()) return false
        broughtToFront += song
        return true
    }

    override suspend fun playSong(song: MusicMetadata, app: String?, link: String?, mustStart: Boolean, orLastPlayed: Boolean): Boolean {
        // An app that can't be, with a link only it has, or for a card that follows it alone, leaves no other to ask.
        if (!canPlaySongs || (app != null && (link != null || !orLastPlayed) && running?.contains(app) == false)) return false
        if (mustStart && !startsInBackground) return false.also { onlyInFront = true }
        songsAsked += song to app
        linksAsked += link
        return true
    }

    /** Whether an app can be opened on a song; false as if it couldn't, e.g. gone since. */
    var opens = true

    override fun openSong(app: String, link: String): Boolean {
        if (!opens) return false
        opened += app to link
        return true
    }

    // As the phone's: an app seen not to play in the background is left in front, where it plays.
    override fun playsOnlyInFront(app: String) = onlyInFront

    /** Whether the phone's screen is on and unlocked. */
    var unlocked = true
        set(value) {
            if (field && !value) locks++
            field = value
        }

    private var locks = 0L

    override fun unlocked() = unlocked

    override fun lockCount() = locks

    /** Whether the phone has no PIN, pattern or password. */
    var lockless = false

    override fun lockless() = lockless

    /** How many times the screen was turned on for a moment. */
    var woken = 0

    override fun wakeScreen() {
        woken++
    }

    override fun comesBack() {
        if (!onlyInFront) cameBack++
    }

    /** Whether Crosstune may show over other apps, so it comes back over one it opened by itself. */
    var comesBackByItself = true

    override fun comesBackByItself() = comesBackByItself

    /** The app each control other than play, pause and seek was sent to, null for any: skips, shuffle, repeat, like and a queued song. */
    val controlledApps: MutableList<String?> = CopyOnWriteArrayList()
    val controlledSessions: MutableList<Int?> = CopyOnWriteArrayList()

    override fun skip(song: MusicMetadata, next: Boolean, app: String?, session: Int?) {
        skips += next
        controlledApps += app
        controlledSessions += session
    }

    override fun shuffle(song: MusicMetadata, on: Boolean, app: String?, session: Int?) {
        shuffled += on
        controlledApps += app
        controlledSessions += session
    }

    override fun repeat(song: MusicMetadata, how: Repeat, app: String?, session: Int?) {
        repeated += how
        controlledApps += app
        controlledSessions += session
    }

    override fun forgetAsks() {
        asksForgotten++
        onAsksForgotten()
    }

    override fun like(song: MusicMetadata, app: String?, session: Int?) {
        liked++
        controlledApps += app
        controlledSessions += session
    }

    val queuedSessions: MutableList<Int?> = CopyOnWriteArrayList()

    override fun playQueued(song: MusicMetadata, id: Long, app: String?, session: Int?) {
        queuedPlayed += id
        queuedSessions += session
        controlledApps += app
    }

    private val inApps = mutableMapOf<String, MutableStateFlow<AppPlays?>>()

    /** What [app] plays, as a test has it. */
    fun inApp(app: String): MutableStateFlow<AppPlays?> = inApps.getOrPut(app) { MutableStateFlow(null) }

    // Each song the test has the app play is said, even many at once, as the real source says each change.
    override fun plays(app: String): Flow<AppPlays?> = channelFlow {
        ad.collectLatest { adIn -> if (adIn == app) send(null) else inApp(app).collect { send(it) } }
    }

    /** Each list an app was asked to play, and its link. */
    val listsAsked: MutableList<Pair<String, String>> = CopyOnWriteArrayList()

    override suspend fun playList(app: String, link: String, mustStart: Boolean): Boolean {
        if (!canPlaySongs) return false
        if (mustStart && !startsInBackground) return false.also { onlyInFront = true }
        listsAsked += app to link
        return true
    }

    /** Follows with no time gone by: see [Looping]. */
    private val followsNow = Looping()
}

/**
 * Counts calls made with no time gone by on the phone's clock, which only a loop makes [atMost] of: a fake asked
 * that often answers no more, so a loop fails its test on the count at once, not by running out of memory.
 */
internal class Looping(private val atMost: Int = 100) {
    private var at = -1L
    private var calls = 0

    /** Counts this call: true once there are more than [atMost] at this moment. */
    fun loops(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now != at) {
            at = now
            calls = 0
        }
        return ++calls > atMost
    }
}

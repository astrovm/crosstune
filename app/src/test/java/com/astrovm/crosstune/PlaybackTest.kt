package com.astrovm.crosstune

import android.app.ActivityOptions
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.app.SearchManager
import android.content.ComponentName
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.InstallSourceInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.URI
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import org.junit.Test
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowMediaController
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector
import org.robolectric.shadows.PlaybackInfoBuilder
import org.robolectric.shadows.ShadowMediaSessionManager
import org.robolectric.shadows.ShadowSettings

/** Following what a music app plays, through the media sessions Android shows Crosstune once allowed. */
@RunWith(RobolectricTestRunner::class)
class PlaybackTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    /** Each app woken to be asked for a song, as its packages, and the player it wakes as; none, when null. */
    private val woken = mutableListOf<List<String>>()
    private var wakes: MediaController? = null
    private val modes = FakeModes()
    private var queueFailure: RuntimeException? = null
    /** Each app's queue, by its package, as Robolectric shows none. */
    private val queues = mutableMapOf<String, List<MediaSession.QueueItem>>()
    private val radioNotices = MutableStateFlow<Set<MediaSession.Token>>(emptySet())
    private val playback = MediaSessionPlayback(app, now = { NOW }, waker = { woken += it; wakes }, startMs = 200, playsOnMs = 200, modes = modes,
        queueOf = {
            queueFailure?.let { failure -> throw failure }
            queues[it.packageName]
        }, clockLog = PracticeClockLog(true), radioNotices = radioNotices)
    private val song = MusicMetadata("Blinding Lights", "The Weeknd")
    private val collecting = mutableListOf<Job>()
    private val closing = mutableListOf<AutoCloseable>()

    private fun <T : AutoCloseable> T.closeAfterTest(): T = also(closing::add)

    private fun sessionModes(connect: (MediaSession.Token, (Player) -> Unit) -> Unit) =
        SessionModes(app, connect).closeAfterTest()

    @Before
    fun nothingAskedYet() {
        // Robolectric omits the app's own permission that Android grants at install for private receivers before API 33.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        AppAsked.calls.clear()
        // The phone's clock starts over: one left later by a test before would answer for times it never got to.
        AnsweredByNow.phone = 0
    }

    @After
    fun tearDown() {
        collecting.forEach(Job::cancel)
        if (closing.isNotEmpty()) {
            closing.forEach(AutoCloseable::close)
            shadowOf(Looper.getMainLooper()).idle()
        }
        // The counted shadow also keeps the Android list listeners it has seen.
        CountedReads.Sessions.reset()
        OddControllers.odd.clear()
        // AndroidX keeps the allowed listeners until the setting changes, which a cleared one doesn't
        // count as, so the access would carry over into the tests after.
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        NotificationManagerCompat.getEnabledListenerPackages(app)
    }

    /** Something on the phone is making sound, as Android tells it. */
    private fun sounding(on: Boolean = true) = shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(on)

    private fun allow() {
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", ComponentName(app, NowPlayingListener::class.java).flattenToString())
    }

    private fun player(packageName: String, label: String, title: String, artist: String?, state: Int = PlaybackState.STATE_PLAYING, actions: Long = PlaybackState.ACTION_SEEK_TO or MODES, art: Map<String, String> = emptyMap(), at: Long = PLAYED_AT, album: String? = null, position: Long = 42_000, duration: Long? = null): MediaController {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo = ApplicationInfo().apply { this.packageName = packageName; nonLocalizedLabel = label }
            }
        )
        val controller = MediaController(app, MediaSession(app, packageName).sessionToken)
        shadowOf(controller).setPackageName(packageName)
        shadowOf(controller).setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .apply { if (artist != null) putString(MediaMetadata.METADATA_KEY_ARTIST, artist) }
                .apply { art.forEach { (key, uri) -> putString(key, uri) } }
                .apply { if (album != null) putString(MediaMetadata.METADATA_KEY_ALBUM, album) }
                .apply { if (duration != null) putLong(MediaMetadata.METADATA_KEY_DURATION, duration) }.build()
        )
        shadowOf(controller).setPlaybackState(PlaybackState.Builder().setState(state, position, 1f, at).setActions(actions).build())
        return controller
    }

    /** Each follower's own callbacks for [controller]'s session, as Android tells them through the app's one watch of it. */
    private fun followers(controller: MediaController) = SharedSessions.of(app).listening(controller)

    private fun followed(song: MusicMetadata = this.song, from: MediaSessionPlayback = playback): MutableList<Following?> {
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { from.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        return seen
    }

    private fun offered(): MutableList<Heard.Song?> {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Heard.Song?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        return seen
    }

    private val sponsor = "Limited ads, thanks to Some Brand"

    private fun sponsoredPlayback(
        title: String = "Song • Ana, Bea",
        artist: String = sponsor,
        packageName: String = "com.spotify.music"
    ) {
        allow()
        sounding()
        val music = player(packageName, "Music App", title, artist, album = "An Album", duration = 180_000,
            art = mapOf(MediaMetadata.METADATA_KEY_ART_URI to "https://example.com/cover.jpg"))
        shadowOf(sessions).addController(music)
    }

    private fun withSponsoredModel(check: (MainViewModel, FakeSpotify) -> Unit) {
        sponsoredPlayback()
        withPlayingModel(check)
    }

    private fun withPlayingModel(check: (MainViewModel, FakeSpotify) -> Unit) {
        val fake = FakeSpotify()
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else "{}")
        }
        val client = fake.inlineClient()
        val model = MainViewModel(
            LinkResolver(client, Dispatchers.Unconfined), ExactMatcher(client, ioDispatcher = Dispatchers.Unconfined),
            lyricsFinder = LyricsFinder(client, "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined),
            playback = playback, preferences = app.appPreferences(),
            interception = LinkInterception(app), artwork = ArtworkLoader(client, Dispatchers.Unconfined),
            listener = SongHearing { Heard.Nothing }, systemDispatcher = Dispatchers.Unconfined,
            translationLanguage = { "en" }, mayCalibrate = { false }, mayCapture = { false },
            newLinePlayer = { error("No practice audio while following a song") }, phone = Phone.OTHER
        )
        try {
            model.viewModelScope.launch { model.watchPlayingNow() }
            shadowOf(Looper.getMainLooper()).idle()
            check(model, fake)
        } finally {
            model.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun theBarShowsTheSongAndAllArtistsInASponsoredSession() = withSponsoredModel { model, _ ->
        val playing = checkNotNull(model.uiState.playingNow).song
        assertEquals("Song" to "Ana, Bea", playing.title to playing.artist)
    }

    @Test
    fun recentKeepsTheSongAndAllArtistsInASponsoredSession() = withSponsoredModel { model, _ ->
        model.openPlayingNow()
        shadowOf(Looper.getMainLooper()).idle()
        val kept = HistoryStore(app.appPreferences()).load().single().metadata
        assertEquals("Song" to "Ana, Bea", kept.title to kept.artist)
    }

    @Test
    fun theLyricsFinderLooksUpTheSongAndAllArtistsInASponsoredSession() = withSponsoredModel { model, fake ->
        model.peekPlayingNow()
        model.playerLyrics()
        shadowOf(Looper.getMainLooper()).idle()
        val asked = fake.requestedUrls.map { it.toHttpUrl() }.first { it.host == "lrclib.net" && it.queryParameter("track_name") != null }
        assertEquals("Song" to "Ana, Bea", asked.queryParameter("track_name") to asked.queryParameter("artist_name"))
    }

    @Test
    fun theMatcherLooksUpTheSongAndAllArtistsInASponsoredSession() = withSponsoredModel { model, fake ->
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        shadowOf(Looper.getMainLooper()).idle()
        model.openPlayingNow()
        shadowOf(Looper.getMainLooper()).idle()
        val asked = fake.requestedUrls.indexOfFirst { it.toHttpUrl().encodedPath == "/youtubei/v1/search" }
        assertTrue("No catalog search was sent", asked >= 0)
        assertEquals("Song Ana, Bea", JSONObject(fake.requestBodies[asked]).getString("query"))
    }

    @Test
    fun spanishSponsoredPlaybackShowsTheArtistsInTheBarAndRecent() {
        sponsoredPlayback(artist = "Anuncios limitados gracias a Marca")
        withPlayingModel { model, _ ->
            val playing = checkNotNull(model.uiState.playingNow).song
            assertEquals("Song" to "Ana, Bea", playing.title to playing.artist)
            model.openPlayingNow()
            shadowOf(Looper.getMainLooper()).idle()
            val kept = HistoryStore(app.appPreferences()).load().single().metadata
            assertEquals("Song" to "Ana, Bea", kept.title to kept.artist)
        }
    }

    @Test
    fun japaneseSponsoredPlaybackNamesTheSponsorFirst() {
        sponsoredPlayback(title = "曲 • Live • 歌手", artist = "提供者の提供で、広告を限定して配信しています")
        val named = checkNotNull(playback.songForRecognition()).metadata
        assertEquals("曲 • Live" to "歌手", named.title to named.artist)
        assertNotNull(followed(MusicMetadata("曲 • Live", "歌手")).last())
    }

    @Test
    fun spanishSponsorWordsInsideAnArtistNameLeaveTheTitleAlone() {
        val artist = "Ana, Anuncios limitados gracias a Marca"
        sponsoredPlayback(artist = artist)
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song • Ana, Bea" to artist, named.title to named.artist)
    }

    @Test
    fun japaneseSponsorWordsInsideAnArtistNameLeaveTheTitleAlone() {
        val artist = "提供者の提供で、広告を限定して配信しています feat. Ana"
        sponsoredPlayback(artist = artist)
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song • Ana, Bea" to artist, named.title to named.artist)
    }

    @Test
    fun aSponsoredSongKeepsTheSeparatorInItsTitle() {
        sponsoredPlayback(title = "Song • Reprise • Ana")
        val named = checkNotNull(playback.songForRecognition()).metadata
        assertEquals("Song • Reprise" to "Ana", named.title to named.artist)
        assertNotNull(followed(MusicMetadata("Song • Reprise", "Ana")).last())
    }

    @Test
    fun spotifysSongTitleWithASeparatorStaysWholeWithARealArtist() {
        sponsoredPlayback(title = "Song • Reprise", artist = "Ana")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song • Reprise" to "Ana", named.title to named.artist)
    }

    @Test
    fun spotifyRequiresTheSponsorWordingAtTheStartOfTheArtistField() {
        sponsoredPlayback(artist = "Ana, $sponsor")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song • Ana, Bea" to "Ana, $sponsor", named.title to named.artist)
    }

    @Test
    fun spotifyKeepsBothFieldsWhenTheSponsoredTitleHasNoSeparator() {
        sponsoredPlayback(title = "Song")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song" to sponsor, named.title to named.artist)
    }

    @Test
    fun spotifyKeepsTheSongWhenTheSponsorLineHasNoCredit() {
        sponsoredPlayback(title = "Song •  ")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song •" to sponsor, named.title.trim() to named.artist)
    }

    @Test
    fun spotifyKeepsTheCreditWhenThereIsNoTitleBeforeIt() {
        sponsoredPlayback(title = "  • Ana")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("• Ana" to sponsor, named.title.trim() to named.artist)
    }

    @Test
    fun anotherAppWithTheSameWordingKeepsBothFields() {
        sponsoredPlayback(packageName = "com.example.player")
        val named = checkNotNull(playback.nowPlaying()).metadata
        assertEquals("Song • Ana, Bea" to sponsor, named.title to named.artist)
    }

    /**
     * Spotify 9.2.2, free, on the Samsung (Issue #1341): a song it picked by itself after an album ended, as its
     * session said it. [recommended] is what its playback state's extras said, null for no extras.
     */
    private fun spotifyRecommends(artist: String, albumArtist: String?, recommended: Boolean? = true): MediaController {
        val music = player("com.spotify.music", "Spotify", "Technologic", artist, album = "Human After All", duration = 284_000)
        says(music, artist, albumArtist, recommended)
        shadowOf(sessions).addController(music)
        return music
    }

    /** [music] says [artist] and [albumArtist] for the same song, and [recommended] in its extras. */
    private fun says(music: MediaController, artist: String, albumArtist: String?, recommended: Boolean? = true) {
        shadowOf(music).setMetadata(MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, albumArtist).build())
        val extras = recommended?.let { android.os.Bundle().apply { putBoolean("com.spotify.music.extra.IS_RECOMMENDATION", it) } }
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState).setExtras(extras).build())
    }

    private fun nextSpotifySong(title: String, artist: String, albumArtist: String, recommended: Boolean) =
        spotify(title, artist, "Album", 190_000).also { says(it, artist, albumArtist, recommended) }

    @Test
    fun aSongSpotifyRecommendsIsByItsArtistAlone() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val heard = (playback.whatPlays() as WhatPlays.Named).song.named
        assertEquals("Technologic" to "Daft Punk", heard.title to heard.artist)
        assertEquals("Daft Punk", playback.nowPlaying()?.named?.artist)
        assertEquals("Daft Punk", runBlocking { playback.plays("com.spotify.music").first() }?.song?.artist)
        // What's saved and looked up is the song Crosstune follows, by its artist alone.
        assertNotNull(followed(MusicMetadata("Technologic", "Daft Punk")).last())
        // Spotify's own words are kept, for Recent to take them off songs saved with them (Issue #1415). After one
        // artist only, they could be a name's second half, from a mark left on from the song before (Issue #1410).
        assertEquals(setOf("Recommended for you"), heardWords())
        assertEquals(emptySet<String>(), recommendedWords().known())
        // After a second artist, they're Spotify's.
        says(music, "Justice • Recommended for you", "Justice")
        assertEquals("Justice", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        assertEquals(setOf("Recommended for you"), recommendedWords().known())
    }

    @Test
    fun aMarkLeftOnFromTheSongBeforeTeachesNoName() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        (playback.whatPlays() as WhatPlays.Named).song.named
        says(music, "Justice • Recommended for you", "Justice")
        (playback.whatPlays() as WhatPlays.Named).song.named
        // Two metadata changes before the old recommendation mark goes away. Recent must not
        // take a part shared by two names as a new translation of Spotify's words (Issue #1410).
        for (name in listOf("Kira", "Nova")) {
            says(music, "$name • Lumen", name)
            assertEquals("$name • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        }
        assertEquals(setOf("Recommended for you"), recommendedWords().known())
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditWhenTheMarkArrivesFirstDoesNotChangeThePreviousArtist() {
        allow()
        sounding()
        val music = spotifyRecommends("Kira • Lumen", "Kira", recommended = false)
        val seen = offered()
        val picked = nextSpotifySong("Genesis", "Justice • Recommended for you", "Justice", recommended = true)
        music.saysStateOf(picked)
        music.saysMetadataOf(picked)
        assertEquals(listOf("Kira • Lumen", "Justice"), seen.map { it?.metadata?.artist }.distinct())
        assertEquals(setOf("Recommended for you"), heardWords())
    }

    @Test
    fun spotifyCreditWhenTheMetadataArrivesFirstKeepsTheNameUntilSpotifyMarksIt() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).build())
        val seen = offered()
        val picked = nextSpotifySong("Genesis", "Justice • Recommended for you", "Justice", recommended = true)
        music.saysMetadataOf(picked)
        assertEquals("Justice • Recommended for you", playback.nowPlaying()?.metadata?.artist)
        assertNull(playback.nowPlaying()?.offsetMs)
        assertFalse(seen.any { it?.metadata?.artist == "Justice • Recommended for you" })
        assertEquals(emptySet<String>(), heardWords())
        music.saysStateOf(picked)
        assertEquals("Justice", seen.last()?.metadata?.artist)
        // The mark came in its own state, even though the two clocks read alike.
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(setOf("Recommended for you"), heardWords())
    }

    @Test
    fun spotifyCreditWithoutANewStateStillReachesTheBarWithTheOriginalName() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        val seen = offered()
        val name = "Kira • Recommended for you"
        val next = nextSpotifySong("Next", name, "Kira", recommended = false)
        music.saysMetadataOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        music.saysStateOf(music)
        music.saysMetadataOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499))
        assertFalse(seen.any { it?.metadata?.artist == name })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(name, seen.last()?.metadata?.artist)
        assertNull(seen.last()?.offsetMs)
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditWaitsOnlyForItsOwnSessionAndDeadline() {
        allow()
        sounding()
        val other = spotifyRecommends("Paused", "Paused", recommended = false)
        shadowOf(other).setPlaybackState(PlaybackState.Builder(other.playbackState)
            .setState(PlaybackState.STATE_PAUSED, 0, 0f, PLAYED_AT).build())
        val music = spotifyRecommends("Playing", "Playing", recommended = false)
        val seen = offered()
        other.saysMetadataOf(nextSpotifySong("Other", "Nova • Recommended for you", "Nova", recommended = false))
        assertEquals("Playing", seen.last()?.metadata?.artist)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val name = "Kira • Recommended for you"
        music.saysMetadataOf(nextSpotifySong("Next", name, "Kira", recommended = false))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499))
        assertFalse(seen.any { it?.metadata?.artist == name })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(name, seen.last()?.metadata?.artist)
    }

    @Test
    fun spotifyCreditWaitEndsWhenTheLastWatcherLeaves() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        val seen = offered()
        val name = "Kira • Recommended for you"
        music.saysMetadataOf(nextSpotifySong("Next", name, "Kira", recommended = false))
        assertFalse(seen.any { it?.metadata?.artist == name })
        collecting.single().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(name, offered().last()?.metadata?.artist)
    }

    @Test
    fun aLateCreditCannotStartAnotherWaitAfterItsLastWatcherLeaves() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        offered()
        val callbacks = followers(music)
        collecting.single().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        val name = "Kira • Recommended for you"
        val next = nextSpotifySong("Next", name, "Kira", recommended = false)
        shadowOf(music).setMetadata(next.metadata)
        callbacks.forEach { it.onMetadataChanged(next.metadata) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(name, offered().last()?.metadata?.artist)
    }

    @Test
    fun spotifyCreditIsReleasedByAnUnmarkedStateOrAReplacementSong() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        val seen = offered()
        val name = "Kira • Recommended for you"
        val next = nextSpotifySong("Next", name, "Kira", recommended = false)
        music.saysMetadataOf(next)
        music.saysStateOf(next)
        assertEquals(name, seen.last()?.metadata?.artist)
        music.saysMetadataOf(spotify("Another", name, "Album", 180_000))
        music.saysMetadataOf(spotify("Ordinary", "Kira • Lumen", "Album", 190_000))
        assertEquals("Kira • Lumen", seen.last()?.metadata?.artist)
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditArrivingBeforeItsMarkDoesNotSendTheLabelToTheLyricsFinder() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous", recommended = false)
        val picked = nextSpotifySong("Genesis", "Justice • Recommended for you", "Justice", recommended = true)
        withPlayingModel { model, fake ->
            music.saysMetadataOf(picked)
            music.saysStateOf(music)
            music.saysStateOf(picked)
            assertEquals("Justice", model.uiState.playingNow?.song?.artist)
            val requests = fake.requestedUrls.map { it.toHttpUrl() }
                .filter { it.host == "lrclib.net" && it.queryParameter("track_name") == "Genesis" }
            assertEquals(listOf("Justice"), requests.map { it.queryParameter("artist_name") }.distinct())
            model.openPlayingNow()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Justice", HistoryStore(app.appPreferences()).load().single().metadata.artist)
        }
    }

    @Test
    fun spotifyRemovingTheMarkBeforeTheNextTitleDoesNotLookUpTheOldLabel() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val next = nextSpotifySong("Genesis", "Justice", "Justice", recommended = false)
        withPlayingModel { model, fake ->
            assertEquals("Daft Punk", model.uiState.playingNow?.song?.artist)
            music.saysStateOf(next)
            music.saysMetadataOf(music)
            music.saysStateOf(next)
            music.saysMetadataOf(next)
            assertEquals("Justice", model.uiState.playingNow?.song?.artist)
            val requests = fake.requestedUrls.map { it.toHttpUrl() }
                .filter { it.host == "lrclib.net" && it.queryParameter("track_name") == "Technologic" }
            assertEquals(listOf("Daft Punk"), requests.map { it.queryParameter("artist_name") }.distinct())
        }
    }

    @Test
    fun theUnmarkedStateBelongsToTheNextArtistEvenWhenTheClocksReadAlike() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val name = "Kira • Recommended for you"
        val next = nextSpotifySong("Next Song", name, "Kira", recommended = false)
        shadowOf(next).setPlaybackState(PlaybackState.Builder(music.playbackState).setExtras(null).build())
        val seen = offered()
        music.saysStateOf(next)
        music.saysMetadataOf(music)
        assertEquals("Daft Punk", playback.nowPlaying()?.named?.artist)
        assertTrue(seen.all { it?.named?.artist == "Daft Punk" })
        music.saysMetadataOf(next)
        assertEquals(name, seen.last()?.named?.artist)
        assertEquals(42_000L, seen.last()?.offsetMs)
        assertEquals(emptySet<String>(), recommendedWords().known())
    }

    @Test
    fun anOldMarkCannotStayOnTheNextArtistsWholeName() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val name = "Kira • Recommended for you"
        val next = nextSpotifySong("Next Song", name, "Kira", recommended = false)
        val seen = offered()
        music.saysMetadataOf(next)
        music.saysStateOf(music)
        music.saysStateOf(next)
        assertEquals(name, seen.last()?.named?.artist)
        assertEquals(name, playback.nowPlaying()?.named?.artist)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun anUnmatchedMarkDoesNotShortenThePreviousArtistsWholeName() {
        allow()
        sounding()
        val name = "Kira • Recommended for you"
        val music = spotifyRecommends(name, "Kira", recommended = false)
        val next = nextSpotifySong("Genesis", "Justice • Recommended for you", "Justice", recommended = true)
        val seen = offered()
        music.saysStateOf(next)
        music.saysMetadataOf(music)
        music.saysMetadataOf(next)
        assertEquals(listOf(name, "Justice"), seen.map { it?.named?.artist }.distinct())
        assertEquals(emptySet<String>(), recommendedWords().known())
    }

    @Test
    fun aNewMarkAloneDoesNotShortenThePreviousArtistsWholeName() {
        allow()
        sounding()
        val name = "Kira • Recommended for you"
        val music = spotifyRecommends(name, "Kira", recommended = false)
        val next = nextSpotifySong("Genesis", "Justice • Recommended for you", "Justice", recommended = true)
        shadowOf(next).setPlaybackState(PlaybackState.Builder(next.playbackState)
            .setState(PlaybackState.STATE_PLAYING, 42_000, 1f, PLAYED_AT).build())
        val seen = offered()
        music.saysStateOf(next)
        assertEquals(name, playback.nowPlaying()?.named?.artist)
        music.saysMetadataOf(next)
        assertEquals(listOf(name, "Justice"), seen.map { it?.named?.artist }.distinct())
        assertEquals(42_000L, seen.last()?.offsetMs)
        assertEquals(emptySet<String>(), recommendedWords().known())
    }

    @Test
    fun aMarkForTheSongAlreadyOnScreenIsAcceptedAtTheFirstDeadline() {
        allow()
        sounding()
        val name = "Daft Punk • Recommended for you"
        val music = spotifyRecommends(name, "Daft Punk", recommended = false)
        val seen = offered()
        says(music, name, "Daft Punk")
        music.saysStateOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        music.saysStateOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499))
        assertEquals(name, seen.last()?.named?.artist)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals("Daft Punk", seen.last()?.named?.artist)
    }

    @Test
    @Config(shadows = [CountedReads.Controller::class])
    fun aMarkWithNoLabelToRemoveNeedsNoExtraRead() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk", "Daft Punk", recommended = false)
        val seen = offered()
        says(music, "Daft Punk", "Daft Punk")
        music.saysStateOf(music)
        CountedReads.reset()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(CountedReads.counts(), 0, CountedReads.states.get())
        assertEquals("Daft Punk", seen.last()?.named?.artist)
    }

    @Test
    fun thePreviousSpotifyCreditSurvivesTheWaitForANewTitle() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val next = nextSpotifySong("Genesis", "Justice", "Justice", recommended = false)
        val seen = offered()
        music.saysStateOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals("Daft Punk", playback.nowPlaying()?.named?.artist)
        assertTrue(seen.all { it?.named?.artist == "Daft Punk" })
        music.saysMetadataOf(next)
        assertEquals("Justice", seen.last()?.named?.artist)
    }

    @Test
    fun spotifyCanStopGivingAPositionBeforeItChangesTheArtist() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val seen = offered()
        val unknown = PlaybackState.Builder(music.playbackState).setExtras(null)
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f, NOW).build()
        shadowOf(music).executeOnPlaybackStateChanged(unknown)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Daft Punk", seen.last()?.named?.artist)
        assertEquals("Daft Punk", playback.nowPlaying()?.named?.artist)
        assertNull(seen.last()?.offsetMs)
    }

    @Test
    fun aCreditFirstSeenWithoutAPositionKeepsItsMarkUntilTheNextItem() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val unknown = PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f, NOW).build()
        shadowOf(music).setPlaybackState(unknown)
        val seen = offered()
        music.saysMetadataOf(music)
        assertEquals("Daft Punk", seen.last()?.named?.artist)
        shadowOf(music).executeOnPlaybackStateChanged(PlaybackState.Builder(unknown).setExtras(null).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Daft Punk", seen.last()?.named?.artist)
        assertNull(seen.last()?.offsetMs)
    }

    @Test
    fun correctingTheCaseOfTheTitleKeepsTheCreditThatWasAlreadyMarked() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val seen = offered()
        val same = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "TECHNOLOGIC").build()
        shadowOf(music).executeOnMetadataChanged(same)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("TECHNOLOGIC", seen.last()?.named?.title)
        assertEquals("Daft Punk", seen.last()?.named?.artist)
    }

    @Test
    fun aRepeatedTitleDoesNotHideAnUnmarkedArtistsWholeName() {
        allow()
        sounding()
        val name = "Kira • Recommended for you"
        val music = spotifyRecommends(name, "Kira", recommended = false)
        val seen = offered()
        music.saysMetadataOf(music)
        assertEquals(listOf(name), seen.map { it?.named?.artist }.distinct())
    }

    @Test
    fun spotifyCreditAfterTwoStaleMarksStaysWholeInRecentAndWhilePlaying() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val seen = offered()
        val names = listOf("Kira", "Nova")
        val entries = names.map { name ->
            val track = MusicMetadata("Song by $name", "$name • Lumen", playedBy = music.packageName)
            val url = MusicLinks.recognizedSong(track).url
            HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), track)
        }
        val history = HistoryStore(app.appPreferences())
        history.replace(entries)
        // The previous state can be reported again after each new name. Neither is a new label.
        for (name in names) {
            val next = nextSpotifySong("Song by $name", "$name • Lumen", name, recommended = false)
            music.saysMetadataOf(next)
            music.saysStateOf(music)
        }
        music.saysStateOf(nextSpotifySong("Song by Nova", "Nova • Lumen", "Nova", recommended = false))
        history.tidy()
        assertEquals(entries.map { it.metadata.artist }, HistoryStore(app.appPreferences()).load().map { it.metadata.artist })
        assertEquals(listOf("Daft Punk", "Kira • Lumen", "Nova • Lumen"), seen.map { it?.metadata?.artist }.distinct())
        assertEquals(setOf("Recommended for you"), heardWords())
        assertEquals(emptySet<String>(), recommendedWords().known())
    }

    @Test
    fun spotifyCreditWithAMarkButNoLabelKeepsTheWholeArtist() {
        allow()
        sounding()
        val music = spotifyRecommends("Kira • Lumen", "Kira")
        for (name in listOf("Kira • Lumen", "Kira • Lumen Blue", "Kira • Recommended for you • Lumen")) {
            says(music, name, "Kira")
            assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        }
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditWithoutAStateStillNamesTheRecording() {
        allow()
        val name = "Kira • Recommended for you"
        val music = spotifyRecommends("Previous", "Previous")
        shadowOf(music).setPlaybackState(null)
        val seen = offered()
        music.saysMetadataOf(nextSpotifySong("Technologic", name, "Kira", recommended = true))
        assertNull(seen.last())
        assertEquals(name, playback.recording(MusicMetadata("Technologic", name))?.artist)
        assertNull(playback.recording(MusicMetadata("Technologic", "Another artist")))
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditNeedsAWholeLeadBeforeAnUnfamiliarLabelIsLearned() {
        allow()
        sounding()
        val name = "Daft Punk • Recommended for you"
        val music = spotifyRecommends(name, "Daft")
        for (album in listOf("Daft", "Various Artists", null)) {
            says(music, name, album)
            assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        }
        assertEquals(emptySet<String>(), heardWords())
        says(music, name, "Daft Punk")
        assertEquals("Daft Punk", playback.nowPlaying()?.metadata?.artist)
    }

    // A second credit for the same recording, independent of the album artist. This is a fake
    // queue, not evidence that a given version of Spotify supplies one.
    private fun MediaController.queuedCredit(credit: String?, id: Long = 7, media: String? = "track") {
        shadowOf(this).setMetadata(MediaMetadata.Builder(metadata).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "track").build())
        shadowOf(this).setPlaybackState(PlaybackState.Builder(playbackState).setActiveQueueItemId(7).build())
        val description = MediaDescription.Builder().setMediaId(media).setTitle("Technologic").setSubtitle(credit).build()
        queues[packageName] = listOf(MediaSession.QueueItem(description, id))
    }

    @Test
    fun spotifyCreditCannotBeConfirmedByAnotherItemOrAQueueThatCannotBeRead() {
        allow()
        sounding()
        val name = "Kira • Lumen"
        val music = spotifyRecommends(name, "Kira")
        shadowOf(music).setMetadata(MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "track").build())
        var reads = 0
        val source = MediaSessionPlayback(app, modes = modes, queueOf = {
            reads++
            emptyList()
        })
        assertEquals(name, source.nowPlaying()?.metadata?.artist)
        assertEquals(0, reads)
        music.queuedCredit("Kira", id = 8)
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit("Kira", media = "different")
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit(null)
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit(name)
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit("Kira")
        val first = queues.getValue(music.packageName).single()
        queues[music.packageName] = listOf(first, MediaSession.QueueItem(first.description, 8))
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit("Kira")
        queueFailure = SecurityException("Queue access lost")
        assertEquals(name, playback.nowPlaying()?.metadata?.artist)
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun spotifyCreditCanChangeLanguagesAndUseAnEarlierLabelWithoutAQueue() {
        allow()
        sounding()
        // Use the existing synthetic fixture. Only the English label was seen on the phone.
        val words = "Te recomendamos esto"
        val music = spotifyRecommends("Maya • $words", "Maya")
        assertEquals("Maya • $words", playback.nowPlaying()?.metadata?.artist)
        music.queuedCredit("Maya")
        assertEquals("Maya", playback.nowPlaying()?.metadata?.artist)
        says(music, "Ana • $words", "Ana")
        music.queuedCredit("Ana")
        assertEquals("Ana", playback.nowPlaying()?.metadata?.artist)
        assertEquals(setOf(words), recommendedWords().known())
        queues.clear()
        says(music, "Justice • Recommended for you", "Justice")
        assertEquals("Justice", playback.nowPlaying()?.metadata?.artist)
        says(music, "Pharrell Williams, Daft Punk • $words", "Various Artists")
        assertEquals("Pharrell Williams, Daft Punk", playback.nowPlaying()?.metadata?.artist)
    }

    @Test
    fun recommendationWordsBelongToTheStateThatMarkedTheSong() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        val offered = offered()
        assertEquals("Daft Punk", offered.last()?.metadata?.artist)
        fun metadata(name: String, albumArtist: String) {
            shadowOf(music).setMetadata(MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_ARTIST, name)
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, albumArtist).build())
            shadowOf(music).executeOnMetadataChanged(music.metadata)
            shadowOf(Looper.getMainLooper()).idle()
        }
        metadata("Kira • Lumen", "Kira")
        assertEquals("Kira • Lumen", offered.last()?.metadata?.artist)
        // A new state identifies the queue item that also gives the artist alone.
        metadata("Maya • Te recomendamos esto", "Maya")
        assertEquals("Maya • Te recomendamos esto", offered.last()?.metadata?.artist)
        music.queuedCredit("Maya")
        shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Maya", offered.last()?.metadata?.artist)
        assertEquals(setOf("Recommended for you", "Te recomendamos esto"), heardWords())
        assertEquals(emptySet<String>(), recommendedWords().known())
    }

    @Test
    fun theStartOfAnArtistNameIsNotACreditAndNoMarkLeavesWordsAlone() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Lumen", "Daft")
        assertEquals("Daft Punk • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        says(music, "Kira • Lumen", "Kira", recommended = false)
        assertEquals("Kira • Lumen", playback.nowPlaying()?.named?.artist)
        assertEquals(emptySet<String>(), heardWords())
        says(music, "Maya • Te recomendamos esto", "Maya")
        music.queuedCredit("Maya")
        assertEquals("Maya", playback.nowPlaying()?.named?.artist)
    }

    @Test
    fun aMarkBeforeTheNewMetadataHasNoLabelUntilTheCreditArrives() {
        allow()
        sounding()
        val music = spotifyRecommends("Previous", "Previous")
        assertEquals("Previous", playback.nowPlaying()?.named?.artist)
        says(music, "Previous •  ", "Previous")
        assertEquals("Previous •", playback.nowPlaying()?.named?.artist?.trim())
        says(music, "Guest • Recommended for you", null)
        assertEquals("Guest • Recommended for you", playback.nowPlaying()?.named?.artist)
        assertEquals(emptySet<String>(), heardWords())
        says(music, "Solo • Recommended for you", "Solo")
        assertEquals("Solo", playback.nowPlaying()?.named?.artist)
        assertEquals(setOf("Recommended for you"), heardWords())
    }

    @Test
    fun wordsHeardFromTwoDifferentArtistsAlsoNameRecommendationsOnACompilation() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        assertEquals("Daft Punk", playback.nowPlaying()?.named?.artist)
        says(music, "Justice • Recommended for you", "Justice")
        assertEquals("Justice", playback.nowPlaying()?.named?.artist)
        for (album in listOf("Various Artists", "Daft Punk", null)) {
            says(music, "Pharrell Williams, Daft Punk • Recommended for you", album)
            assertEquals("Pharrell Williams, Daft Punk", playback.nowPlaying()?.named?.artist)
        }
        // Even a known label can be part of a real name. An exact album artist or an unmarked state keeps it.
        val literal = "Kira • Recommended for you"
        says(music, literal, literal)
        assertEquals(literal, playback.nowPlaying()?.named?.artist)
        says(music, literal, "Kira", recommended = false)
        assertEquals(literal, playback.nowPlaying()?.named?.artist)
    }

    private fun recommendedWords() = RecommendedWords(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))

    /** The words Spotify said after one artist only, as kept. */
    private fun heardWords(): Set<String> = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        .getString(RecommendedWords.KEY, null)?.let { org.json.JSONObject(it).getJSONObject("heard").keys().asSequence().toSet() }.orEmpty()

    @Test
    fun aSongSpotifyRecommendsKeepsAllItsArtists() {
        allow()
        sounding()
        // Measured with one artist only (Issue #1341); a song whose first artist is the album artist keeps all of them.
        // One whose first artist isn't keeps the words (Issue #1405).
        spotifyRecommends("Daft Punk, Pharrell Williams • Te recomendamos esto", "Daft Punk")
            .queuedCredit("Daft Punk, Pharrell Williams")
        assertEquals("Daft Punk, Pharrell Williams", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        assertEquals(setOf("Te recomendamos esto"), heardWords())
    }

    @Test
    fun anArtistWithADotInTheNameStaysWhole() {
        allow()
        sounding()
        // Not marked as recommended: what Spotify says is the artist.
        val music = spotifyRecommends("Kira • Lumen", "Kira", recommended = false)
        assertEquals("Kira • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        // Marked, but nothing follows the album artist: there are no words to cut.
        says(music, "Kira • Lumen", "Kira • Lumen")
        assertEquals("Kira • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        // Marked, with no album artist to tell who sings it alone, or no extras at all.
        says(music, "Kira • Lumen", null)
        assertEquals("Kira • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        says(music, "Kira • Lumen", "Kira", recommended = null)
        assertEquals("Kira • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        // Nothing was cut, so there are no words of Spotify's to keep.
        assertEquals(emptySet<String>(), heardWords())
    }

    @Test
    fun aRecommendedArtistWithADotInTheNameLosesOnlyTheWords() {
        allow()
        sounding()
        spotifyRecommends("Kira • Lumen • Recommended for you", "Kira")
        assertEquals("Kira • Lumen", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
        assertEquals(setOf("Recommended for you"), heardWords())
    }

    @Test
    fun anotherAppsSongWithSpotifysMarkKeepsItsArtist() {
        allow()
        sounding()
        // Only Spotify's mark is Spotify's: another app saying the same is taken as it says it.
        val music = player("com.example.player", "Player", "Technologic", "Daft Punk • Recommended for you", album = "Human After All")
        says(music, "Daft Punk • Recommended for you", "Daft Punk")
        shadowOf(sessions).addController(music)
        assertEquals("Daft Punk • Recommended for you", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
    }

    @Test
    @Config(sdk = [30])
    fun extrasThatCantBeReadLeaveTheArtistWhole() {
        allow()
        sounding()
        val music = spotifyRecommends("Daft Punk • Recommended for you", "Daft Punk")
        // Spotify's extras with one of its own things in them, read where its class isn't, as Crosstune reads them.
        val parcel = android.os.Parcel.obtain()
        parcel.writeBundle(android.os.Bundle().apply {
            putBoolean("com.spotify.music.extra.IS_RECOMMENDATION", true)
            putParcelable("thing", SpotifysOwn())
        })
        parcel.setDataPosition(0)
        val unreadable = parcel.readBundle(object : ClassLoader(null) {})
        parcel.recycle()
        // Before Android 13 the first read unparcels them all, and throws.
        org.junit.Assert.assertThrows(android.os.BadParcelableException::class.java) {
            android.os.Bundle(unreadable).getBoolean("com.spotify.music.extra.IS_RECOMMENDATION")
        }
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState).setExtras(unreadable).build())
        assertEquals("Daft Punk • Recommended for you", (playback.whatPlays() as WhatPlays.Named).song.named.artist)
    }

    /** A thing of Spotify's own in its extras, of a class Crosstune doesn't have. */
    class SpotifysOwn : android.os.Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(dest: android.os.Parcel, flags: Int) = dest.writeInt(1)

        companion object {
            @JvmField
            val CREATOR = object : android.os.Parcelable.Creator<SpotifysOwn> {
                override fun createFromParcel(source: android.os.Parcel) = SpotifysOwn().also { source.readInt() }
                override fun newArray(size: Int) = arrayOfNulls<SpotifysOwn>(size)
            }
        }
    }

    @Test
    fun aNewItemWithoutAnEarlierClockIsFollowedImmediately() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, state = PlaybackState.STATE_STOPPED)
        fun state(id: Long, mode: Int) = PlaybackState.Builder().setState(mode, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(3, PlaybackState.STATE_STOPPED))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val followed = followed(MusicMetadata("Next Song", song.artist))
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(0L, followed.last()?.clock?.positionMs)
        val seek = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 5_000, 1f, PLAYED_AT).setActiveQueueItemId(4).build()
        shadowOf(music).executeOnPlaybackStateChanged(seek)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(5_000L, seen.last()?.offsetMs)
    }

    @Test
    fun theFirstReportedClockClearsItsPendingQueueWait() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, state = PlaybackState.STATE_STOPPED)
        fun state(id: Long, mode: Int) = PlaybackState.Builder().setState(mode, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(3, PlaybackState.STATE_STOPPED))
        shadowOf(sessions).addController(music)
        offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idle()
        val field = MediaSessionPlayback::class.java.getDeclaredField("queueMetadata").apply { isAccessible = true }
        val entry = checkNotNull((field.get(playback) as Map<*, *>)[music.sessionToken])
        val waitingId = entry.javaClass.getDeclaredField("waitingId").apply { isAccessible = true }
        assertNull(waitingId.get(entry))
    }

    @Test
    fun aPauseDuringTheQueueWindowDoesNotMoveAfterItStopped() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        var time = PLAYED_AT
        val source = MediaSessionPlayback(app, now = { time }, modes = modes)
        fun state(id: Long, mode: Int, at: Long) = PlaybackState.Builder().setState(mode, 0, 1f, at).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, PlaybackState.STATE_PLAYING, PLAYED_AT))
        shadowOf(sessions).addController(music)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        time += 300
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PAUSED, time))
        shadowOf(Looper.getMainLooper()).idle()
        val paused = seen.last()?.clock
        time += 700
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PAUSED, time - 700))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(paused, seen.last()?.clock)
        assertEquals(false, paused?.playing)
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING, time))
        shadowOf(Looper.getMainLooper()).idle()
        time += 300
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING, time))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(600L, seen.last()?.clock?.positionAt(time))
    }

    @Test
    fun followingAloneAcceptsMetadataBeforeTheNewState() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76, 42_000))
        shadowOf(sessions).addController(music)
        val nextSong = MusicMetadata("Next Song", song.artist)
        val seen = followed(nextSong)
        assertEquals(42_000L, playback.matching(song).single().following?.clock?.positionMs)
        val metadata = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, nextSong.title).build()
        shadowOf(music).executeOnMetadataChanged(metadata)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(26, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, seen.last()?.clock?.positionMs)
    }

    @Test
    fun fastSkipsShareTheFirstMismatchDeadline() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 10_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 120_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        shadowOf(music).executeOnPlaybackStateChanged(state(3, 20_000))
        shadowOf(Looper.getMainLooper()).idle()
        val field = MediaSessionPlayback::class.java.getDeclaredField("queueMetadata").apply { isAccessible = true }
        val entry = checkNotNull((field.get(playback) as Map<*, *>)[music.sessionToken])
        val pendingId = entry.javaClass.getDeclaredField("waitingId").apply { isAccessible = true }
        assertEquals(3L, pendingId.get(entry))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(99))
        assertEquals(142_000L, seen.last()?.offsetMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(20_000L, seen.last()?.offsetMs)
    }

    @Test
    fun thePlayerShowsTheLatestQueueItemAtTheFirstDeadline() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = followed()
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 10_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_400))
        shadowOf(music).executeOnPlaybackStateChanged(state(3, 20_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(99))
        assertEquals(142_000L, seen.last()?.clock?.positionAt(NOW))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(20_000L, seen.last()?.clock?.positionMs)
    }

    @Test
    fun ofTwoAppsWithTheSongTheOnePlayingItSaysSo() {
        allow()
        shadowOf(sessions).addController(player("com.example.music", "Other", song.title, song.artist, state = PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist))
        // Practice plays a line in the app playing the song, of those that can move in it.
        assertEquals(mapOf("com.example.music" to false, "com.spotify.music" to true), playback.matching(song).associate { it.app to it.playing })
    }

    @Test
    fun aRefreshExpiresAnUnselectedSessionsPendingQueueId() {
        allow()
        val first = player("com.spotify.music", "Spotify", song.title, song.artist)
        val second = player("com.example.music", "Other", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        fun state(id: Long, mode: Int) = PlaybackState.Builder().setState(mode, 42_000, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(first).setPlaybackState(state(5, PlaybackState.STATE_PLAYING))
        shadowOf(second).setPlaybackState(state(7, PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(first)
        shadowOf(sessions).addController(second)
        followed()
        assertEquals(2, playback.matching(song).size)
        shadowOf(second).setPlaybackState(state(8, PlaybackState.STATE_PAUSED))
        assertEquals(2, playback.matching(song).size)
        shadowOf(first).executeOnPlaybackStateChanged(state(5, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        val field = MediaSessionPlayback::class.java.getDeclaredField("queueMetadata").apply { isAccessible = true }
        val entries = field.get(playback) as Map<*, *>
        val entry = checkNotNull(entries[second.sessionToken])
        val waiting = entry.javaClass.getDeclaredField("waitingId").apply { isAccessible = true }
        val id = entry.javaClass.getDeclaredField("id").apply { isAccessible = true }
        assertNull(waiting.get(entry))
        assertEquals(8L, id.get(entry))
    }

    @Test
    fun aRefreshSchedulesTheNextSessionsLaterDeadline() {
        allow()
        val first = player("com.spotify.music", "Spotify", song.title, song.artist)
        val second = player("com.example.music", "Other", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        fun state(id: Long, mode: Int, position: Long) = PlaybackState.Builder().setState(mode, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(first).setPlaybackState(state(5, PlaybackState.STATE_PLAYING, 42_000))
        shadowOf(second).setPlaybackState(state(7, PlaybackState.STATE_PAUSED, 42_000))
        shadowOf(sessions).addController(first)
        shadowOf(sessions).addController(second)
        val seen = followed()
        assertEquals(2, playback.matching(song).size)
        shadowOf(second).setPlaybackState(state(8, PlaybackState.STATE_PAUSED, 0))
        assertEquals(2, playback.matching(song).size)
        shadowOf(first).executeOnPlaybackStateChanged(state(5, PlaybackState.STATE_PLAYING, 42_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        shadowOf(first).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING, 10_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(142_000L, seen.last()?.clock?.positionAt(NOW))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals(10_000L, seen.last()?.clock?.positionMs)
    }

    @Test
    fun homeRefreshExpiresAnUnselectedSessionsPendingQueueId() {
        allow()
        sounding()
        val first = player("com.spotify.music", "Spotify", song.title, song.artist)
        val second = player("com.example.music", "Other", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        fun state(id: Long, mode: Int) = PlaybackState.Builder().setState(mode, 42_000, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(first).setPlaybackState(state(5, PlaybackState.STATE_PLAYING))
        shadowOf(second).setPlaybackState(state(7, PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(first)
        shadowOf(sessions).addController(second)
        offered()
        assertEquals(2, playback.matching(song).size)
        shadowOf(second).setPlaybackState(state(8, PlaybackState.STATE_PAUSED))
        assertEquals(2, playback.matching(song).size)
        shadowOf(first).executeOnPlaybackStateChanged(state(5, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        val field = MediaSessionPlayback::class.java.getDeclaredField("queueMetadata").apply { isAccessible = true }
        val entries = field.get(playback) as Map<*, *>
        val entry = checkNotNull(entries[second.sessionToken])
        val waiting = entry.javaClass.getDeclaredField("waitingId").apply { isAccessible = true }
        val id = entry.javaClass.getDeclaredField("id").apply { isAccessible = true }
        assertNull(waiting.get(entry))
        assertEquals(8L, id.get(entry))
    }

    @Test
    fun repeatedStatesScheduleOnlyOneNeededRefresh() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5))
        shadowOf(sessions).addController(music)
        var reads = 0
        val counted = object : AppModes by modes {
            override fun shuffles(app: MediaController): Boolean? { reads++; return modes.shuffles(app) }
        }
        val source = MediaSessionPlayback(app, now = { NOW }, modes = counted)
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song).collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        repeat(9) { shadowOf(music).executeOnPlaybackStateChanged(state(5)) }
        shadowOf(Looper.getMainLooper()).idle()
        val unchanged = reads
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(unchanged, reads)
        repeat(9) { shadowOf(music).executeOnPlaybackStateChanged(state(4)) }
        shadowOf(Looper.getMainLooper()).idle()
        val pending = reads
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(pending + 1, reads)
        shadowOf(music).executeOnPlaybackStateChanged(state(3))
        shadowOf(Looper.getMainLooper()).idle()
        collecting.forEach(Job::cancel)
        val closed = reads
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(closed, reads)
        assertTrue(shadowOf(music).callbacks.isEmpty())
    }

    @Test
    fun metadataCancelsThePendingRefreshForHomeAndThePlayer() {
        allow()
        sounding()
        for (home in listOf(false, true)) {
            val music = player("com.spotify.music", "Spotify", song.title, song.artist)
            fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
                .setActiveQueueItemId(id).build()
            shadowOf(music).setPlaybackState(state(5))
            shadowOf(sessions).clearControllers()
            shadowOf(sessions).addController(music)
            var reads = 0
            val counted = object : AppModes by modes {
                override fun shuffles(app: MediaController): Boolean? { reads++; return modes.shuffles(app) }
            }
            val source = MediaSessionPlayback(app, now = { NOW }, modes = counted, radioNotices = radioNotices)
            val job = CoroutineScope(Dispatchers.Unconfined).launch {
                if (home) source.nowPlayingUpdates().collect {} else source.follow(song).collect {}
            }
            collecting += job
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(music).executeOnPlaybackStateChanged(state(4))
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(music).executeOnMetadataChanged(music.metadata)
            shadowOf(Looper.getMainLooper()).idle()
            val afterMetadata = reads
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
            assertEquals(afterMetadata, reads)
            job.cancel()
        }
    }

    @Test
    fun closingAnObserverRemovesItsPendingRefresh() {
        allow()
        sounding()
        for (home in listOf(false, true)) {
            val music = player("com.spotify.music", "Spotify", song.title, song.artist)
            fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
                .setActiveQueueItemId(id).build()
            shadowOf(music).setPlaybackState(state(5))
            shadowOf(sessions).clearControllers()
            shadowOf(sessions).addController(music)
            val source = MediaSessionPlayback(app, now = { NOW }, modes = modes, radioNotices = radioNotices)
            val handler = MediaSessionPlayback::class.java.getDeclaredField("handler").apply { isAccessible = true }.get(source) as android.os.Handler
            val job = CoroutineScope(Dispatchers.Unconfined).launch {
                if (home) source.nowPlayingUpdates().collect {} else source.follow(song).collect {}
            }
            collecting += job
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(music).executeOnPlaybackStateChanged(state(4))
            shadowOf(Looper.getMainLooper()).idle()
            val queue = Looper.getMainLooper().queue
            val head = android.os.MessageQueue::class.java.getDeclaredField("mMessages").apply { isAccessible = true }
            val next = android.os.Message::class.java.getDeclaredField("next").apply { isAccessible = true }
            fun callbacks(): List<Runnable> {
                val found = mutableListOf<Runnable>()
                var message = head.get(queue) as? android.os.Message
                while (message != null) {
                    if (message.target == handler) message.callback?.let(found::add)
                    message = next.get(message) as? android.os.Message
                }
                return found
            }
            val pending = callbacks()
            assertTrue(pending.isNotEmpty())
            // A timer hands the refresh to SharedSessions.soon. The refresh holds the guard.
            val refreshes = pending.map { timer ->
                timer.javaClass.declaredFields.single { it.type == Runnable::class.java }.apply { isAccessible = true }.get(timer)
            }
            val guardField = refreshes.flatMap { runnable -> runnable.javaClass.declaredFields.map { runnable to it } }
                .first { (_, field) -> field.type.simpleName == "ObserverGuard" }
            val guard = guardField.second.apply { isAccessible = true }.get(guardField.first)
            val active = guard.javaClass.getDeclaredField("active").apply { isAccessible = true }.get(guard) as Function0<*>
            assertEquals(true, active.invoke())
            job.cancel()
            assertTrue(pending.none(handler::hasCallbacks))
            assertEquals(false, active.invoke())
        }
    }

    @Test
    fun closingHomeAndPlayerUnregistersTheirAndroidListeners() {
        allow()
        val listenerField = ShadowMediaSessionManager::class.java.getDeclaredField("listeners").apply { isAccessible = true }
        val audioShadow = shadowOf(app.getSystemService(AudioManager::class.java))
        val audioField = audioShadow.javaClass.getDeclaredField("audioPlaybackCallbacks").apply { isAccessible = true }
        fun listeners() = (listenerField.get(null) as Set<*>).toSet()
        fun audioCallbacks() = (audioField.get(audioShadow) as Set<*>).toSet()
        val beforeListeners = listeners()
        val beforeAudio = audioCallbacks()
        val follow = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect {} }
        collecting += follow
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(beforeListeners.size + 1, listeners().size)
        follow.cancel()
        assertEquals(beforeListeners, listeners())
        val home = CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect {} }
        collecting += home
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(beforeListeners.size + 1, listeners().size)
        assertEquals(beforeAudio.size + 1, audioCallbacks().size)
        home.cancel()
        assertEquals(beforeListeners, listeners())
        assertEquals(beforeAudio, audioCallbacks())
    }

    @Test
    fun closingHomeStopsHearingOfSavedCovers() {
        allow()
        val source = MediaSessionPlayback(app, now = { NOW }, modes = modes, radioNotices = radioNotices)
        val covers = MediaSessionPlayback::class.java.getDeclaredField("covers").apply { isAccessible = true }.get(source)
        val changed = covers.javaClass.getDeclaredField("changed").apply { isAccessible = true }.get(covers)
        val subscribers = changed.javaClass.getMethod("getSubscriptionCount").apply { isAccessible = true }.invoke(changed) as kotlinx.coroutines.flow.StateFlow<*>
        val before = subscribers.value as Int
        val home = CoroutineScope(Dispatchers.Unconfined).launch { source.nowPlayingUpdates().collect {} }
        collecting += home
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before + 1, subscribers.value)
        home.cancel()
        assertEquals(before, subscribers.value)
    }

    @Test
    @Config(shadows = [CountedSessions::class])
    fun coversSavedTogetherReadWhatPlaysOnce() {
        allow()
        shadowOf(sessions).addController(player("com.example.player", "Player", "First Song", "Fake Artist"))
        // Covers are saved off the screen thread; this is the count they share with the screen.
        val saved = PlaybackCovers::class.java.getDeclaredField("changed").apply { isAccessible = true }.get(PlaybackCovers.shared(app))
        val save = MutableStateFlow::class.java.getMethod("setValue", Any::class.java)
        offered()
        // How many times the sessions are read once [count] covers are saved before the screen thread gets to them.
        fun readsFor(count: Int): Int {
            val before = CountedSessions.reads
            repeat(count) { save.invoke(saved, PlaybackCovers.shared(app).updates.value + 1) }
            shadowOf(Looper.getMainLooper()).idle()
            return CountedSessions.reads - before
        }
        val one = readsFor(1)
        assertTrue(one > 0)
        assertEquals(one, readsFor(2))
    }

    @Implements(MediaSessionManager::class)
    class CountedSessions : ShadowMediaSessionManager() {
        @Implementation
        override fun getActiveSessions(notificationListener: ComponentName?): List<MediaController> {
            reads++
            return super.getActiveSessions(notificationListener)
        }

        companion object {
            var reads = 0
        }
    }

    @Test
    fun aDirectReadAcceptsTheNewQueueIdAtTheGraceDeadline() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        offered()
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 0))
        shadowOf(Looper.getMainLooper()).idle()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1_499))
        assertEquals(142_000L, playback.nowPlaying()?.offsetMs)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertEquals(0L, playback.nowPlaying()?.offsetMs)
    }

    @Test
    fun directReadsWithNoObserverOrANewlyKnownQueueKeepTheirClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 42_000, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5))
        shadowOf(sessions).addController(music)
        assertEquals(42_000L, playback.nowPlaying()?.offsetMs)
        shadowOf(music).setPlaybackState(state(MediaSession.QueueItem.UNKNOWN_ID.toLong()))
        offered()
        shadowOf(music).executeOnMetadataChanged(music.metadata)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).setPlaybackState(state(6))
        assertEquals(42_000L, playback.nowPlaying()?.offsetMs)
    }

    @Test
    fun aDirectReadKeepsItsSnapshotWhenAnObserverStartsDuringIt() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(position: Long, at: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, at)
            .setActiveQueueItemId(5).build()
        shadowOf(music).setPlaybackState(state(42_000, 0))
        shadowOf(sessions).addController(music)
        lateinit var source: MediaSessionPlayback
        var starting = true
        source = MediaSessionPlayback(app, modes = modes, now = {
            if (starting) {
                starting = false
                shadowOf(music).setPlaybackState(state(90_000, NOW))
                collecting += CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song).collect {} }
                shadowOf(Looper.getMainLooper()).idle()
            }
            NOW
        })
        assertEquals(42_000L, source.matching(song).single().following?.clock?.positionMs)
    }

    @Test
    fun anUnknownQueueIdUsesTheReportedClockBeforeItsCallback() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        offered()
        shadowOf(music).setPlaybackState(state(MediaSession.QueueItem.UNKNOWN_ID.toLong(), 120_000))
        assertEquals(120_000L, playback.nowPlaying()?.offsetMs)
    }

    @Test
    fun theLastSameItemSeekIsTheClockKeptDuringTheNextItem() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        shadowOf(music).executeOnPlaybackStateChanged(state(5, 90_000))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(90_000L, seen.last()?.offsetMs)
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(190_000L, seen.last()?.offsetMs)
    }

    @Test
    fun metadataIsRecentThroughTheGraceDeadline() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun changingSessionsAndClosingBothObserversReleasesTheirQueueEntries() {
        allow()
        sounding()
        val first = player("com.spotify.music", "Spotify", song.title, song.artist)
        val next = player("com.example.music", "Other", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 42_000, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(first).setPlaybackState(state(5))
        shadowOf(next).setPlaybackState(state(6))
        shadowOf(sessions).addController(first)
        offered()
        followed()
        val field = MediaSessionPlayback::class.java.getDeclaredField("queueMetadata").apply { isAccessible = true }
        fun entries() = field.get(playback) as Map<*, *>
        assertTrue(first.sessionToken in entries())
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(next)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(first.sessionToken in entries())
        assertTrue(next.sessionToken in entries())
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(entries().isEmpty())
    }

    @Test
    fun aDestroyedSessionDoesNotReturnWhenTheQueueWaitEnds() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5))
        shadowOf(sessions).addController(music)
        val seen = offered()
        followed()
        shadowOf(music).executeOnPlaybackStateChanged(state(4))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnSessionDestroyed()
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNull(seen.last())
        assertTrue(shadowOf(music).callbacks.isEmpty())
    }

    @Test
    fun cancellingDuringARefreshCannotRegisterTheNextSessionAfterCleanup() {
        allow()
        val first = player("com.spotify.music", "Spotify", song.title, song.artist)
        val next = player("com.example.music", "Other", "Unrelated", "", state = PlaybackState.STATE_PAUSED)
        fun state(id: Long, mode: Int) = PlaybackState.Builder().setState(mode, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(first).setPlaybackState(state(5, PlaybackState.STATE_PLAYING))
        shadowOf(next).setPlaybackState(state(7, PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(first)
        shadowOf(sessions).addController(next)
        lateinit var watching: Job
        var cancelled = false
        val source = MediaSessionPlayback(app, now = { NOW }, modes = modes, readSong = { title, artist, _ ->
            if (title == song.title && artist.isBlank()) {
                watching.cancel()
                cancelled = true
                song
            } else {
                MusicMetadata(title, artist)
            }
        })
        watching = CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song).collect {} }
        collecting += watching
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(first).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(first).setPlaybackState(state(4, PlaybackState.STATE_PAUSED))
        shadowOf(next).setPlaybackState(state(7, PlaybackState.STATE_PLAYING))
        shadowOf(next).setMetadata(MediaMetadata.Builder(next.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, song.title).build())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertTrue(cancelled)
        assertTrue(shadowOf(first).callbacks.isEmpty())
        assertTrue(shadowOf(next).callbacks.isEmpty())
    }

    @Test
    fun queueIdChangesWithoutMetadataEventuallyUseTheNewClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed()
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 42_000))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, following.last()?.clock?.playing)
        shadowOf(music).executeOnPlaybackStateChanged(state(4, 120_000))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(120_000L, seen.last()?.offsetMs)
        assertEquals(120_000L, following.last()?.clock?.positionMs)
    }

    @Test
    fun aQueueRenumberingShowsASeekAsSoonAsTheActiveItemNamesTheSameRecording() {
        allow()
        sounding()
        val track = "spotify:track:original"
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, art = mapOf(MediaMetadata.METADATA_KEY_MEDIA_ID to track))
        fun state(id: Long, position: Long) = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, position, 1f, NOW)
            .setActiveQueueItemId(id).setActions(PlaybackState.ACTION_SEEK_TO).build()
        fun item(id: Long, mediaId: String?) =
            MediaSession.QueueItem(MediaDescription.Builder().setMediaId(mediaId).setTitle(song.title).build(), id)
        shadowOf(music).setPlaybackState(state(5, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed()
        fun report(position: Long, vararg queue: MediaSession.QueueItem) {
            queues[music.packageName] = queue.toList()
            shadowOf(music).setPlaybackState(state(4, position))
            shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
            shadowOf(Looper.getMainLooper()).idle()
        }

        // The queue can change while the app says no metadata. Even a matching item then
        // says nothing about which recording the new clock belongs to.
        val original = music.metadata
        assertEquals("com.spotify.music:$track", following.last()?.recording)
        shadowOf(music).setMetadata(null)
        queues[music.packageName] = listOf(item(4, track))
        shadowOf(music).setPlaybackState(state(4, 10_000))
        shadowOf(music).callbacks.toList().forEach { it.onQueueChanged(null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(following.last()?.recording)
        assertEquals(42_000L, following.last()?.clock?.positionMs)
        shadowOf(music).setMetadata(original)

        // The queue still names item 5, or the next item is another recording with the same title.
        report(0, item(5, track))
        assertEquals(42_000L, seen.last()?.offsetMs)
        report(100, item(4, "spotify:track:another"))
        assertEquals(42_000L, following.last()?.clock?.positionMs)
        report(200, item(4, null))
        assertEquals(42_000L, seen.last()?.offsetMs)
        // The same recording twice could be the next item starting, not a seek.
        report(300, item(5, track), item(4, track))
        assertEquals(42_000L, following.last()?.clock?.positionMs)
        queueFailure = android.os.BadParcelableException("The music app added a class of its own")
        report(400, item(4, track))
        assertEquals(42_000L, seen.last()?.offsetMs)
        assertEquals(42_000L, following.last()?.clock?.positionMs)
        queueFailure = null
        report(120_000, item(4, track), item(6, "spotify:track:next"))
        assertEquals(120_000L, seen.last()?.offsetMs)
        assertEquals(120_000L, following.last()?.clock?.positionMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(120_000L, following.last()?.clock?.positionMs)

        // If access stays denied the existing deadline still releases the clock, even without new metadata.
        queueFailure = SecurityException("Queue access lost")
        shadowOf(music).setPlaybackState(state(3, 83_000))
        shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499))
        assertEquals(120_000L, following.last()?.clock?.positionMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(83_000L, following.last()?.clock?.positionMs)
        assertEquals(83_000L, seen.last()?.offsetMs)
    }

    private fun queuedYouTubeSong(title: String, id: Long, position: Long) =
        player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", title, song.artist, album = "After Hours", duration = 240_000).also {
            shadowOf(it).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
                .setActiveQueueItemId(id).build())
        }

    @Test
    fun aNewTitleCannotTakeThePreviousSongsNumberInAManagedQueue() = splitQueueUpdate(titleFirst = true)

    @Test
    fun aNewNumberCannotMoveThePreviousTitleInAManagedQueue() = splitQueueUpdate(titleFirst = false)

    @Test
    fun aRepeatedTitleCannotGiveTheNextNumberToThePreviousSong() = splitQueueUpdate(titleFirst = false, repeated = true)

    private fun splitQueueUpdate(titleFirst: Boolean, repeated: Boolean = false) {
        allow()
        val service = MusicService.YOUTUBE_MUSIC
        val tracks = listOf("First Song", "Second Song").map { MusicMetadata(it, song.artist) }
        val first = queuedYouTubeSong(tracks.first().title, 26, if (repeated) 0 else 60_000)
        val second = queuedYouTubeSong(tracks.last().title, 27, 0)
        // Both starts can say zero. A new timestamp still distinguishes their clocks.
        if (repeated) shadowOf(second).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, PLAYED_AT + 1, 27, 0))
        queues[service.packageName] = listOf(25L, 26L, 27L).map { MediaSession.QueueItem(MediaDescription.Builder().setMediaId("test-$it").build(), it) }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val file = File(app.noBackupFilesDir, "play_queue.json")
        val queue = PlayQueue(playback, { _, _ -> null }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        val seen = mutableListOf<AppPlays?>()
        try {
            runBlocking { queue.play(tracks, service, service.packageName, tracks.size, tracks, "Test list") }
            scope.launch { playback.plays(service.packageName).collect { seen += it } }
            shadowOf(sessions).addController(first)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(26L, seen.last()?.queueId)
            assertEquals(25L, seen.last()?.previousId)
            if (titleFirst) first.saysMetadataOf(second) else first.saysStateOf(second)
            if (repeated) first.saysMetadataOf(first)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(if (titleFirst) 1_501 else 250))
            if (titleFirst) first.saysStateOf(second) else first.saysMetadataOf(second)
            assertTrue("The playlist stopped after $seen", file.exists())
            assertEquals(26L, JSONObject(file.readText()).getLong("first"))
            assertEquals("[0,1]", JSONObject(file.readText()).getJSONArray("heard").toString())
            assertEquals(tracks.last().title, seen.last()?.song?.title)
            assertEquals(27L, seen.last()?.queueId)
            assertEquals(26L, seen.last()?.previousId)
            val expected = buildList {
                add("First Song" to 26L)
                // The title is safe on its own when the number takes longer than the grace period.
                if (titleFirst) add("Second Song" to null)
                add("Second Song" to 27L)
            }
            assertEquals(expected, seen.filterNotNull().map { it.song.title to it.queueId }.distinct())
        } finally {
            scope.cancel()
        }
    }

    private fun playlistUpdates(music: MediaController): List<AppPlays?> {
        val seen = mutableListOf<AppPlays?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.plays(music.packageName).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        return seen
    }

    @Test
    fun spotifyCanNameItsNextSongDuringTheLookupForOurs() = duringSpotifyLookup(titleFirst = true, opens = true) {
        saysStateOf(it)
    }

    @Test
    fun spotifyCanNumberItsNextSongDuringTheLookupForOurs() = duringSpotifyLookup(titleFirst = false, opens = true) {
        saysMetadataOf(it)
    }

    @Test
    fun aDifferentChoiceInSpotifyDuringTheLookupStillWins() = duringSpotifyLookup(titleFirst = true, opens = false) {
        isAt(PlaybackState.STATE_PLAYING, NOW, 83)
    }

    @Test
    fun aPauseInSpotifyDuringTheLookupStillWins() = duringSpotifyLookup(titleFirst = true, opens = false) {
        isAt(PlaybackState.STATE_PAUSED, NOW, 27)
    }

    @Test
    fun aStopInSpotifyDuringTheLookupStillWins() = duringSpotifyLookup(titleFirst = false, opens = false) {
        isAt(PlaybackState.STATE_STOPPED, NOW, 27)
    }

    @Test
    fun losingSpotifyDuringTheLookupStopsTheList() = duringSpotifyLookup(titleFirst = true, opens = false) {
        shadowOf(sessions).clearControllers()
    }

    @Test
    fun theFirstSongInANewSessionCanFinishItsLastObserver() {
        allow()
        for (playlist in listOf(true, false)) {
            shadowOf(sessions).clearControllers()
            val music = queuedYouTubeSong("First Song", 26, 60_000)
            val reader = CoroutineScope(Dispatchers.Unconfined).launch {
                if (playlist) playback.plays(music.packageName).first { it != null }
                else playback.follow(MusicMetadata("First Song", song.artist)).first { it != null }
            }
            collecting += reader
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(reader.isCompleted)
            shadowOf(sessions).addController(music)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(reader.isCompleted)
            assertFalse(reader.isCancelled)
            assertTrue(shadowOf(music).callbacks.isEmpty())
        }
    }

    /** The lookup finishes between Spotify's two reports, half a second apart. */
    private fun duringSpotifyLookup(titleFirst: Boolean, opens: Boolean, finish: MediaController.(MediaController) -> Unit) {
        allow()
        sounding()
        val tracks = listOf("First Song", "Our Song", "Last Song").map { MusicMetadata(it, "Fake Band") }
        val music = spotify(tracks.first().title, "Fake Band", "Album", 180_000, id = "spotify:track:first")
        val other = spotify("Album Song", "Fake Band", "Album", 120_000, id = "spotify:track:album")
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 26, 60_000))
        shadowOf(other).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0))
        val opened = mutableListOf<Pair<String, String>>()
        val source = object : PlaybackSource by playback {
            override fun openSong(app: String, link: String) = opened.add(app to link)
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val file = File(app.noBackupFilesDir, "play_queue.json")
        val lookup = CompletableDeferred<String>()
        val asked = mutableListOf<MusicMetadata>()
        val queue = PlayQueue(source, { _, _ -> null }, { _, track -> asked += track; lookup.await() }, file, scope, Dispatchers.Unconfined)
        val link = "https://open.spotify.com/track/ours"
        try {
            runBlocking { queue.play(tracks, MusicService.SPOTIFY, music.packageName, 1, tracks.take(1)) }
            shadowOf(sessions).addController(music)
            shadowOf(Looper.getMainLooper()).idle()
            queue.skipping(source).skip(tracks.first(), true)
            assertEquals(listOf(tracks[1]), asked)
            if (titleFirst) music.saysMetadataOf(other) else music.saysStateOf(other)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
            lookup.complete(link)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
            assertTrue("The list stopped between Spotify's reports", file.exists())
            assertTrue("The link opened before Spotify finished reporting its choice", opened.isEmpty())
            music.finish(other)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(if (opens) listOf(music.packageName to link) else emptyList(), opened)
            assertEquals(opens, file.exists())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aTitleChangeWithoutANewStateReleasesTheQueueButNeverTheOldClock() {
        allow()
        val music = queuedYouTubeSong("First Song", 26, 60_000)
        queues[music.packageName] = listOf("First Song", "Next Song").mapIndexed { index, title ->
            MediaSession.QueueItem(MediaDescription.Builder().setTitle(title).build(), 26L + index)
        }
        shadowOf(sessions).addController(music)
        val seen = playlistUpdates(music)
        val renamed = followed(MusicMetadata("New Name", song.artist))
        music.saysMetadataOf(queuedYouTubeSong("New Name", 26, 60_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499))
        assertEquals(emptyList<Queued>(), renamed.now().upNext)
        assertEquals(listOf("First Song"), seen.mapNotNull { it?.song?.title }.distinct())
        music.saysMetadataOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals("New Name", seen.last()?.song?.title)
        assertNull(seen.last()?.queueId)
        assertNull(seen.last()?.previousId)
        assertEquals(listOf("Next Song"), renamed.now().upNext.map { it.title })
        assertFalse(renamed.now().timingKnown)
        assertNull(renamed.now().reportedPositionMs)
        assertFalse(renamed.now().canSyncLine)
        assertEquals("New Name", playlistUpdates(music).last()?.song?.title)
        music.saysStateOf(queuedYouTubeSong("New Name", 27, 1_000))
        assertEquals(27L, seen.last()?.queueId)
        assertEquals(26L, seen.last()?.previousId)
        assertTrue(renamed.now().timingKnown)
        assertEquals(1_000L, renamed.now().clock.positionMs)
    }

    @Test
    fun thePlaylistHearsANewNumberWhenNoNewTitleComes() {
        allow()
        val music = queuedYouTubeSong("First Song", 26, 60_000)
        shadowOf(sessions).addController(music)
        val other = spotify("Another Song", "Fake Band", "Album", 180_000, position = 20_000, at = NOW)
        shadowOf(sessions).addController(other)
        val seen = playlistUpdates(music)
        assertEquals(26L, seen.last()?.queueId)
        // Refreshing the other session first must leave this one waiting for its own deadline.
        other.saysMetadataOf(spotify("Later Song", "Fake Band", "Album", 120_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        music.saysStateOf(queuedYouTubeSong("First Song", 51, 0))
        music.saysMetadataOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499))
        assertEquals(listOf(26L), seen.map { it?.queueId }.distinct())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(51L, seen.last()?.queueId)
    }

    @Test
    fun aMatchingRecordingConfirmsTheNewNumberWithoutWaitingForAnotherTitle() {
        allow()
        val music = firstQueuedRecording()
        val seen = playlistUpdates(music)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 17_000)
        assertEquals(listOf(26L), seen.mapNotNull { it?.queueId }.distinct())
        music.namesRecordingAt27("spotify:track:first")
        music.saysStateOf(music)
        assertEquals(27L, seen.last()?.queueId)
    }

    @Test
    fun aSongWaitingForItsNumberIsNotAlsoNextInTheQueue() {
        allow()
        val music = queuedYouTubeSong("First Song", 26, 60_000)
        val next = queuedYouTubeSong("Second Song", 27, 0)
        queues[music.packageName] = listOf("First Song", "Second Song", "Third Song").mapIndexed { index, title ->
            MediaSession.QueueItem(MediaDescription.Builder().setTitle(title).build(), 26L + index)
        }
        shadowOf(sessions).addController(music)
        val seen = followed(MusicMetadata("Second Song", song.artist))
        music.saysMetadataOf(next)
        assertEquals(emptyList<Queued>(), seen.now().upNext)
        music.saysStateOf(next)
        assertEquals(listOf("Third Song"), seen.now().upNext.map { it.title })
    }

    @Test
    fun youtubeMusicMetadataArrivingAfterItsNewQueueIdRestoresTheClock() {
        allow()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        // No screen follows the old song or asks for its position.
        val seen = followed(MusicMetadata("Next Song", song.artist))
        music.saysStateOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(75))
        assertNull(seen.last())
        music.saysMetadataOf(next)
        assertEquals(PlaybackClock(0, PLAYED_AT), seen.now().clock)
        assertTrue(seen.now().timingKnown)
        assertFalse(seen.now().loading)
    }

    @Test
    fun repeatingThePreviousTitleDoesNotUseUpTheNextQueueItemsClock() {
        allow()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        val seen = followed(MusicMetadata("Next Song", song.artist))
        music.saysStateOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(75))
        music.saysMetadataOf(music)
        assertNull(seen.last())
        music.saysMetadataOf(next)
        assertTrue(seen.now().timingKnown)
        assertFalse(seen.now().loading)
        assertEquals(PlaybackClock(0, PLAYED_AT), seen.now().clock)
    }

    @Test
    fun theQueueRemembersASeekEvenIfNobodyWasFollowingThatSong() {
        allow()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        val future = followed(MusicMetadata("Next Song", song.artist))
        music.saysStateOf(queuedYouTubeSong(song.title, 76, 55_000))
        music.saysStateOf(next)
        val previous = followed()
        assertEquals(155_000L, previous.now().clock.positionAt(NOW))
        music.saysMetadataOf(music)
        assertEquals(0L, previous.now().clock.positionMs)
        music.saysMetadataOf(next)
        assertTrue(future.now().timingKnown)
        assertEquals(PlaybackClock(0, PLAYED_AT), future.now().clock)
    }

    @Test
    fun twoQueueChangesWithNoListenerForTheCurrentSongKeepTheLastConfirmedClock() {
        allow()
        val music = firstQueuedRecording()
        followed(MusicMetadata("Later", song.artist))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 200)
        music.saysMetadataOf(music)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 28)
        assertEquals(200L, followed().now().clock.positionAt(NOW))
    }

    @Test
    fun aTitleThatAlreadyHasItsStateCannotClaimTheNextQueueItemsClock() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 16_000)
        music.saysMetadataOf(spotify("Second", song.artist, "Album", 180_000))
        assertEquals(16_000L, seen.last()?.offsetMs)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 28, 0))
        assertEquals(16_000L, playback.nowPlaying()?.offsetMs)
    }

    @Test
    fun aConfirmedTitleDoesNotClaimTheNextReportEvenWhenItComesQuickly() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 16_000)
        music.saysMetadataOf(spotify("Second", song.artist, "Album", 180_000))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 28, 0)
        assertEquals(16_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify("Third", song.artist, "Album", 180_000))
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aTitleWaitingThroughBufferingStillGetsItsQueueItemsClockStraightAway() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.saysMetadataOf(spotify("Second", song.artist, "Album", 180_000))
        music.isAt(PlaybackState.STATE_BUFFERING, NOW, 26, 42_000)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 0)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aMissingPositionForTheCurrentTitleDoesNotConfirmTheNextQueueItem() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 16_000)
        music.saysMetadataOf(spotify("Second", song.artist, "Album", 180_000))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, PlaybackState.PLAYBACK_POSITION_UNKNOWN)
        music.saysMetadataOf(music)
        assertNull(seen.last()?.offsetMs)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 28, 0))
        assertEquals(16_000L, playback.nowPlaying()?.offsetMs)
    }

    @Test
    fun aNewQueueItemCanBeTheFirstPlayingClockAfterAStop() {
        allow()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_STOPPED, PLAYED_AT, 76, 42_000))
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        val seen = followed(MusicMetadata("Next Song", song.artist))
        music.saysStateOf(next)
        music.saysMetadataOf(music)
        music.saysMetadataOf(next)
        assertTrue(seen.now().timingKnown)
        assertEquals(PlaybackClock(0, PLAYED_AT), seen.now().clock)
    }

    /** Two Spotify recordings with identical display names and lengths. Only their IDs tell them apart. */
    private fun firstQueuedRecording(position: Long = 42_000) =
        spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:first").also {
            shadowOf(it).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 26, position))
            shadowOf(sessions).addController(it)
        }

    private fun MediaController.namesRecordingAt27(track: String) {
        val item = MediaDescription.Builder().setMediaId(track).setTitle(song.title).build()
        queues[packageName] = listOf(MediaSession.QueueItem(item, 27))
    }

    @Test
    fun aSeekConfirmedByTheQueueDoesNotGiveTheNextRecordingItsClock() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27, 17_000)
        assertEquals(42_000L, seen.last()?.offsetMs)
        music.namesRecordingAt27("spotify:track:first")
        music.saysStateOf(music)
        assertEquals(17_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        assertNull(seen.last()?.offsetMs)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 28)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun theQueueCanConfirmANewRecordingWhenItsTitleArrives() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        val track = "spotify:track:second"
        music.namesRecordingAt27(track)
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = track))
        assertEquals(0L, seen.last()?.offsetMs)
        assertTrue(followed().now().timingKnown)
    }

    @Test
    fun fillingInABlankMediaIdIsNotTheTitleOfTheNextQueueItem() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = " "))
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:first"))
        assertEquals(42_000L, seen.last()?.offsetMs)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        assertEquals(42_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aRepeatedQueueChangeCanOnlyConfirmOneTitleAndOnlyThroughTheDeadline() {
        allow()
        sounding()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        val seen = offered()
        music.saysStateOf(next)
        music.saysMetadataOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        music.saysMetadataOf(next)
        assertEquals(0L, seen.last()?.offsetMs)
        music.saysMetadataOf(queuedYouTubeSong("Another Song", 28, 0))
        assertNull(seen.last()?.offsetMs)
        val last = queuedYouTubeSong("Last Song", 29, 200)
        music.saysStateOf(queuedYouTubeSong("Another Song", 28, 100))
        music.saysStateOf(last)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        music.saysStateOf(last)
        music.saysMetadataOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(501))
        music.saysMetadataOf(last)
        assertNull(seen.last()?.offsetMs)
    }

    @Test
    fun theBarKeepsThePreviousYouTubeMusicClockUntilTheNewTitleArrives() {
        allow()
        sounding()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        shadowOf(sessions).addController(music)
        val seen = offered()
        music.saysStateOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(75))
        assertEquals(142_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(next)
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun sameMetadataBeforeNextQueueItemEventuallyUsesItsClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76))
        shadowOf(sessions).addController(music)
        val seen = offered()
        shadowOf(music).executeOnMetadataChanged(music.metadata)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(77))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(100_000L, seen.last()?.offsetMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun bufferingBetweenNewMetadataAndQueueItemStillUsesItsClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long, playing: Int) = PlaybackState.Builder().setState(playing, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76, PlaybackState.STATE_PLAYING))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(76, PlaybackState.STATE_BUFFERING))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(26, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun firstMetadataAfterStoppedSessionCanTakeTheNewQueueId() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, state = PlaybackState.STATE_STOPPED)
        fun state(id: Long, playing: Int) = PlaybackState.Builder().setState(playing, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(3, PlaybackState.STATE_STOPPED))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(4, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun nextQueueItemDoesNotGiveTheOldSongItsClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).setActions(PlaybackState.ACTION_SEEK_TO).build()
        shadowOf(music).setPlaybackState(state(76, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed()
        assertEquals(42_000L, seen.last()?.offsetMs)
        shadowOf(music).setPlaybackState(state(26, 0))
        shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(142_000L, seen.last()?.offsetMs)
        assertEquals(true, following.last()?.clock?.playing)
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).setMetadata(next)
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aLateQueueCallbackDoesNotGiveTheNextItemItsClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW - 100, 26, 42_000))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 28, 0))
        val late = recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(late) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(42_100L, seen.last()?.offsetMs)
        // The report named item 27. Give the title of 28 a chance to arrive before using its clock.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun theItemAheadOfALateQueueCallbackStillGetsItsOwnClock() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.saysMetadataOf(spotify("Middle", song.artist, "Album", 180_000))
        val late = recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 28, 200))
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(late) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(42_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify("Last Song", song.artist, "Album", 180_000))
        assertEquals(200L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(200, NOW), followed(MusicMetadata("Last Song", song.artist)).now().clock)
    }

    @Test
    fun aRepeatedMiddleTitleCannotUseUpTheClockOneItemAheadOfTheReport() {
        allow()
        val music = firstQueuedRecording()
        val following = followed(MusicMetadata("Last Song", song.artist))
        music.saysMetadataOf(spotify("Middle", song.artist, "Album", 180_000))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1_500))
        val late = recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 28, 200))
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(late) }
        shadowOf(Looper.getMainLooper()).idle()
        music.saysMetadataOf(music)
        assertNull(following.last())
        music.saysMetadataOf(spotify("Last Song", song.artist, "Album", 180_000))
        assertTrue(following.now().timingKnown)
        assertEquals(PlaybackClock(200, NOW), following.now().clock)
    }

    @Test
    fun anOldQueueReportDoesNotPreventTheGetterFromConfirmingTheNewRecording() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        val old = music.playbackState
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0))
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(old) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, seen.last()?.offsetMs)
        assertTrue(followed().now().timingKnown)
    }

    @Test
    fun aTitleAndQueueItemFirstReadTogetherDoNotConfirmAnotherTitle() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 27, 200))
        music.saysMetadataOf(spotify("Second", song.artist, "Album", 180_000))
        assertEquals(200L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify("Third", song.artist, "Album", 180_000))
        assertNull(seen.last()?.offsetMs)
    }

    @Test
    fun aReportAheadOfTheGetterCannotConfirmThePreviousRecording() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        val next = recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(next) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last()?.offsetMs)
        val following = followed()
        assertFalse(following.now().timingKnown)
        shadowOf(music).setPlaybackState(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(0L, seen.last()?.offsetMs)
        assertTrue(following.now().timingKnown)
        assertEquals(PlaybackClock(0, NOW), following.now().clock)
    }

    @Test
    fun theNextRecordingOfTheSameSongNeverGetsThePreviousQueueItemsClock() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        val following = followed()
        assertEquals(42_000L, seen.last()?.offsetMs)
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        assertEquals("com.spotify.music:spotify:track:second", following.now().recording)
        assertFalse(following.now().timingKnown)
        assertNull(following.now().reportedPositionMs)
        assertNull(seen.last()?.offsetMs)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(0, NOW), following.now().clock)
        assertTrue(following.now().timingKnown)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(0, NOW), following.now().clock)
    }

    @Test
    fun aLostQueueReportDoesNotLendThePreviousRecordingItsClock() {
        allow()
        sounding()
        val music = firstQueuedRecording()
        val seen = offered()
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = "spotify:track:second"))
        assertNull(seen.last()?.offsetMs)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(0, NOW), followed().now().clock)
    }

    @Test
    fun aNewFollowerCanReadTheFirstPositionEvenIfItsQueueCallbackWasLost() {
        allow()
        val music = firstQueuedRecording(PlaybackState.PLAYBACK_POSITION_UNKNOWN)
        val track = "spotify:track:second"
        followed()
        music.saysMetadataOf(spotify(song.title, song.artist, "Album", 180_000, id = track))
        music.namesRecordingAt27(track)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW, 27, 0))
        val seen = followed()
        assertTrue(seen.now().timingKnown)
        assertEquals(PlaybackClock(0, NOW), seen.now().clock)
    }

    @Test
    fun theFirstTitleCanFollowANewQueueNumberAndAnArtistAlone() {
        allow()
        val music = queuedYouTubeSong(song.title, 76, 42_000)
        shadowOf(music).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).build())
        shadowOf(sessions).addController(music)
        val next = queuedYouTubeSong("Next Song", 27, 0)
        val seen = followed(MusicMetadata("Next Song", song.artist))
        music.saysStateOf(next)
        music.saysMetadataOf(next)
        assertTrue(seen.now().timingKnown)
        assertEquals(PlaybackClock(0, PLAYED_AT), seen.now().clock)
    }

    @Test
    fun metadataBeforeTheQueueChangeStillGetsTheNewClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build()
        shadowOf(music).setMetadata(next)
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).setPlaybackState(state(26))
        shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Next Song", seen.last()?.named?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun changedArtistBeforeTheQueueChangeGetsTheNewClock() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76))
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_ARTIST, "Other Artist").build()
        shadowOf(music).executeOnMetadataChanged(next)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(music).executeOnPlaybackStateChanged(state(26))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Other Artist", seen.last()?.named?.artist)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun followingAloneKeepsTheOldClockUntilMetadataArrives() {
        allow()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist, position = 42_000)
        fun state(id: Long, position: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, PLAYED_AT)
            .setActiveQueueItemId(id).build()
        shadowOf(music).setPlaybackState(state(76, 42_000))
        shadowOf(sessions).addController(music)
        val seen = followed()
        shadowOf(music).executeOnPlaybackStateChanged(state(26, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(142_000L, seen.last()?.clock?.positionAt(NOW))
        assertEquals(true, seen.last()?.clock?.playing)
        shadowOf(music).executeOnMetadataChanged(music.metadata)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0L, seen.last()?.clock?.positionMs)
    }

    @Test
    fun sameQueueItemAndMissingQueueKeepTheirClocks() {
        allow()
        sounding()
        val music = player("com.spotify.music", "Spotify", song.title, song.artist)
        fun state(id: Long, position: Long, playbackState: Int = PlaybackState.STATE_PLAYING) {
            val value = PlaybackState.Builder().setState(playbackState, position, 1f, PLAYED_AT)
                .setActiveQueueItemId(id).setActions(PlaybackState.ACTION_SEEK_TO).build()
            shadowOf(music).setPlaybackState(value)
            shadowOf(music).executeOnPlaybackStateChanged(value)
            shadowOf(Looper.getMainLooper()).idle()
        }
        state(76, 42_000)
        shadowOf(sessions).addController(music)
        val seen = offered()
        state(76, 0) // Replay.
        assertEquals(0L, seen.last()?.offsetMs)
        state(76, 20_000) // Seek.
        assertEquals(20_000L, seen.last()?.offsetMs)
        state(76, 20_000, PlaybackState.STATE_PAUSED)
        assertNull(seen.last()?.offsetMs)
        val adEnded = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 200_000).build()
        shadowOf(music).setMetadata(adEnded)
        shadowOf(music).executeOnMetadataChanged(adEnded)
        state(76, 0, PlaybackState.STATE_BUFFERING)
        state(76, 0)
        assertEquals(0L, seen.last()?.offsetMs)
        state(MediaSession.QueueItem.UNKNOWN_ID.toLong(), 12_000)
        assertEquals(12_000L, seen.last()?.offsetMs)
        state(MediaSession.QueueItem.UNKNOWN_ID.toLong(), 0)
        assertEquals(0L, seen.last()?.offsetMs)
        state(99, 1_000)
        assertEquals(1_000L, seen.last()?.offsetMs)
        collecting.forEach(Job::cancel)
        state(100, 2_000)
        assertEquals(2_000L, offered().last()?.offsetMs)
    }

    @Test
    fun clockEvidenceKeepsEveryRawCallbackIncludingRepeatsAndMissingState() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist,
            state = PlaybackState.STATE_PAUSED, position = 29_952, at = 100)
        shadowOf(sessions).addController(controller)
        followed(fixture)
        val report = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 29_952, 0f, 200)
            .setActions(PlaybackState.ACTION_SEEK_TO).build()
        repeat(2) { shadowOf(controller).executeOnPlaybackStateChanged(report) }
        shadowOf(controller).executeOnPlaybackStateChanged(null)
        shadowOf(Looper.getMainLooper()).idle()
        val reports = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }.filter { it.getString("event") == "media_report" }
        assertEquals(3, reports.size)
        assertEquals(listOf(29_952L, 29_952L), reports.take(2).map { it.getLong("position_ms") })
        assertEquals(listOf(200L, 200L), reports.take(2).map { it.getLong("updated_ms") })
        assertTrue(reports.take(2).all { it.getDouble("speed") == 0.0 && it.getLong("actions") == PlaybackState.ACTION_SEEK_TO })
        assertTrue(reports.all { it.getString("app") == "com.example.fixture" })
        assertEquals(1, reports.map { it.getInt("session") }.distinct().size)
        assertFalse(reports.last().getBoolean("present"))
        assertTrue(reports.all { !it.has("title") && !it.has("artist") && !it.has("extras") })
    }

    @Test
    fun clockEvidenceKeepsUnknownPositionsAndNonFiniteSpeedWithoutErrorText() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist)
        shadowOf(sessions).addController(controller)
        followed(fixture)
        val error = PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, -1, Float.NaN, 200)
            .setErrorMessage("Fixture private detail").build()
        shadowOf(controller).executeOnPlaybackStateChanged(error)
        shadowOf(Looper.getMainLooper()).idle()
        val row = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }.single { it.getString("event") == "media_report" }
        assertEquals(-1L, row.getLong("position_ms"))
        assertEquals("NaN", row.getString("speed"))
        assertEquals(PlaybackState.STATE_ERROR, row.getInt("state"))
        assertFalse(row.toString().contains("Fixture private detail"))
    }

    @Test
    fun clockEvidenceSeparatesParallelFollowersWithoutDroppingRepeats() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist)
        shadowOf(sessions).addController(controller)
        followed(fixture)
        followed(fixture)
        val report = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 29_952, 1f, 200).build()
        repeat(2) { shadowOf(controller).executeOnPlaybackStateChanged(report) }
        shadowOf(Looper.getMainLooper()).idle()
        val raw = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }.filter { it.getString("event") == "media_report" }
        assertEquals(4, raw.size)
        val streams = raw.groupBy { it.getInt("observer") }
        assertEquals(2, streams.size)
        val began = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }
            .filter { it.getString("event") == "follow_begin" }.map { it.getInt("observer") }.toSet()
        assertEquals(streams.keys, began)
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        val ended = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }
            .filter { it.getString("event") == "follow_end" }.map { it.getInt("observer") }.toSet()
        assertEquals(began, ended)
        assertTrue(streams.values.all { it.size == 2 })
    }

    @Test
    fun peekingAtASessionsNumberNeitherNumbersItNorKeepsItLonger() {
        val numbers = SessionNumbers(2)
        val (first, second, third) = List(3) { MediaSession(app, "session$it").sessionToken }
        assertNull(numbers.peek(first))
        assertEquals(0, numbers.of(first))
        assertEquals(1, numbers.of(second))
        assertEquals(0, numbers.peek(first))
        assertEquals(2, numbers.of(third))
        assertNull(numbers.peek(first))
        assertEquals(3, numbers.of(first))
    }

    @Test
    fun aSessionNumberedFromManyThreadsAtOnceGetsOneNumber() {
        val tokens = List(200) { MediaSession(app, "shared$it").sessionToken }
        val numbers = SessionNumbers(tokens.size)
        val threads = 8
        // Each thread waits for all the others before each new session, so they number it together.
        val together = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val got = List(threads) { pool.submit<List<Int>> { tokens.map { together.await(5, TimeUnit.SECONDS); numbers.of(it) } } }
            val seen = got.map { it.get(30, TimeUnit.SECONDS) }
            assertTrue(seen.all { it == seen.first() })
            assertEquals(tokens.size, seen.first().toSet().size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun clockEvidenceDoesNotAllocateControlNumbersForUnrelatedReports() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val selected = player("com.example.selected", "Selected", fixture.title, fixture.artist)
        val unrelated = player("com.example.unrelated", "Unrelated", "Other Track", "Other Artist")
        shadowOf(sessions).addController(selected)
        shadowOf(sessions).addController(unrelated)
        followed(fixture)
        val report = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 20, 1f, 200).build()
        shadowOf(unrelated).executeOnPlaybackStateChanged(report)
        shadowOf(Looper.getMainLooper()).idle()
        playback.playPause(MusicMetadata("Other Track", "Other Artist"), false, "com.example.unrelated")
        val unrelatedReports = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }
            .filter { it.optString("app") == "com.example.unrelated" }
        assertTrue(unrelatedReports.isNotEmpty())
        assertTrue(unrelatedReports.all { it.isNull("session") })
        val next = MusicMetadata("Next Fixture", "Fixture Artist")
        shadowOf(sessions).addController(player("com.example.next", "Next", next.title, next.artist))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, playback.matching(next).single().session)
    }

    @Test
    fun anotherPlaybackFollowsASessionByTheNumberThisOneGaveIt() {
        allow()
        val other = MusicMetadata("Other Track", "Other Artist")
        shadowOf(sessions).addController(player("com.example.other", "Other", other.title, other.artist))
        shadowOf(sessions).addController(player("com.example.music", "Music", song.title, song.artist))
        // The sleep timer's own playback, which numbered another app's session first, then is handed the player's number.
        val timers = MediaSessionPlayback(app, now = { NOW }, modes = modes, queueOf = { queues[it.packageName] }, clockLog = PracticeClockLog(true), radioNotices = radioNotices)
        timers.matching(other)
        val session = playback.matching(song).single().session
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { timers.follow(song, "com.example.music", session).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("com.example.music"), seen.map { it?.appPackage })
    }

    @Test
    fun clockEvidenceKeepsALateCallbacksOriginalSession() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val first = player("com.example.first", "First", fixture.title, fixture.artist)
        shadowOf(sessions).addController(first)
        val seen = followed(fixture)
        val oldCallbacks = followers(first)
        val next = player("com.example.next", "Next", fixture.title, fixture.artist)
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(next)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("com.example.next", seen.last()?.appPackage)
        val late = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 29_952, 1f, 200).build()
        oldCallbacks.forEach { it.onPlaybackStateChanged(late) }
        shadowOf(Looper.getMainLooper()).idle()
        val raw = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }.filter { it.getString("event") == "media_report" }
        assertEquals(listOf("com.example.first"), raw.map { it.getString("app") })
        assertEquals("com.example.next", seen.last()?.appPackage)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun clockEvidenceRecordsTheSessionThatGetsEachControl() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist)
        shadowOf(sessions).addController(controller)
        val target = playback.matching(fixture).single()
        target.source.seekTo(fixture, 43_270, target.app)
        target.source.playPause(fixture, true, target.app)
        target.source.playPause(fixture, false, target.app)
        target.source.pauseApp(checkNotNull(target.app))
        val commands = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }.filter { it.getString("event") == "media_command" }
        assertEquals(listOf("seek", "play", "pause", "pause"), commands.map { it.getString("command") })
        assertTrue(commands.all { it.getInt("session") == target.session && it.getString("app") == target.app })
        assertEquals(43_270L, commands.first().getLong("target_ms"))
        assertEquals(4, asked().size)
    }

    @Test
    fun clockEvidenceIncludesTheCorrectedClockTheFollowerUses() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist,
            state = PlaybackState.STATE_PAUSED, position = 1_234, at = 100, duration = 56_789)
        shadowOf(sessions).addController(controller)
        val seen = followed(fixture)
        val state = checkNotNull(seen.last())
        val row = ShadowLog.getLogsForTag("CrosstuneClock").map { JSONObject(it.msg) }
            .last { it.getString("event") == "followed_clock" }
        assertEquals(state.session, row.getInt("session"))
        assertEquals(state.appPackage, row.getString("app"))
        assertTrue(row.getBoolean("present"))
        assertEquals(state.clock.positionMs, row.getLong("position_ms"))
        assertEquals(state.clock.atMs, row.getLong("updated_ms"))
        assertEquals(state.clock.positionAt(NOW), row.getLong("projected_ms"))
        assertEquals(state.clock.speed.toString(), row.getString("speed"))
        assertEquals(state.clock.playing, row.getBoolean("playing"))
        assertEquals(state.canSeek, row.getBoolean("can_seek"))
        assertEquals(state.ad, row.getBoolean("ad"))
        assertEquals(state.durationMs, row.getLong("duration_ms"))
        assertEquals(state.session, row.getInt("reported_session"))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun clockEvidenceRecordsNoPauseForAMismatchedPackageButAllowsAnUnspecifiedOne() {
        ShadowLog.setLoggable("CrosstuneClock", android.util.Log.DEBUG)
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player("com.example.fixture", "Fixture", fixture.title, fixture.artist)
        shadowOf(sessions).addController(controller)
        val target = playback.matching(fixture).single().source
        target.playPause(fixture, false, "com.example.other")
        assertTrue(asked().isEmpty())
        assertTrue(ShadowLog.getLogsForTag("CrosstuneClock").isEmpty())
        target.playPause(fixture, false, null)
        assertEquals(1, asked().size)
        val row = JSONObject(ShadowLog.getLogsForTag("CrosstuneClock").single().msg)
        assertEquals("media_command", row.getString("event"))
        assertEquals("pause", row.getString("command"))
        assertEquals("com.example.fixture", row.getString("app"))
    }

    @Test
    fun musicAnOlderBuildLeftMutedForACardIsHeardAtTheNextStartOnce() {
        val audio = app.getSystemService(AudioManager::class.java)
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        preferences.edit().putBoolean(QUIETED_KEY, true).commit()
        MediaSessionPlayback(app, now = { NOW })
        assertFalse(audio.isStreamMute(AudioManager.STREAM_MUSIC))
        assertFalse(preferences.contains(QUIETED_KEY))
        // A mute the user made afterwards is theirs: the next start leaves it.
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        MediaSessionPlayback(app, now = { NOW })
        assertTrue(audio.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    @Test
    fun thePhoneIsUnlockedWithItsScreenOnAndNoLockShowing() {
        assertTrue(playback.unlocked())
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        assertFalse(playback.unlocked())
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        assertFalse(playback.unlocked())
    }

    @Test
    @Config(sdk = [26, 36])
    fun aScreenOffEventInvalidatesAWaitAcrossPlaybackSourcesButNotTheNextWait() {
        val mayPlay = playback.unlockGuard()
        val other = MediaSessionPlayback(app)
        assertTrue(mayPlay())
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1L, other.lockCount())
        assertFalse(mayPlay())
        assertTrue(other.unlockGuard()())
    }

    @Test
    @Config(sdk = [26, 36])
    fun onlyLeavingThroughHomeOrRecentAppsInvalidatesTheWaitWhenSystemDialogsClose() {
        fun close(reason: String?) {
            app.sendBroadcast(Intent(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS).putExtra("reason", reason))
            shadowOf(Looper.getMainLooper()).idle()
        }
        for (reason in listOf("homekey", "recentapps")) {
            val waiting = playback.unlockGuard()
            close(null)
            close("dream")
            assertTrue(waiting())
            close(reason)
            assertFalse(waiting())
            assertTrue(playback.unlockGuard()())
        }
    }

    @Test
    @Config(sdk = [26, 36])
    fun dismissingTheLockScreenInvalidatesAnEarlierWaitEvenWithoutAScreenOffEvent() {
        val mayPlay = playback.unlockGuard()
        // System UI can send the protected unlock broadcast without holding our private permission.
        // A broadcast from this test's own app would get through that restriction.
        val receivers = shadowOf(app).registeredReceivers
        val unlock = receivers.single { it.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) }
        val home = receivers.single { it.intentFilter.hasAction(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS) }
        assertNull(unlock.broadcastPermission)
        assertEquals(0, unlock.flags and ContextCompat.RECEIVER_NOT_EXPORTED)
        if (Build.VERSION.SDK_INT >= 33) {
            assertNotEquals(0, home.flags and ContextCompat.RECEIVER_NOT_EXPORTED)
        } else {
            assertEquals("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION", home.broadcastPermission)
        }
        val lock = shadowOf(app.getSystemService(KeyguardManager::class.java))
        lock.setKeyguardLocked(true)
        val startedLocked = playback.unlockGuard()
        assertFalse(mayPlay())
        lock.setKeyguardLocked(false)
        assertFalse(startedLocked())
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1L, playback.lockCount())
        assertFalse(mayPlay())
        assertTrue(playback.unlockGuard()())
    }

    @Test
    fun aTvStillChecksWhetherItIsInteractiveButDoesNotRecordLockEvents() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val mayPlay = playback.unlockGuard()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        val service = org.robolectric.Robolectric.buildService(NowPlayingListener::class.java).create().get()
        shadowOf(service).addActiveNotification("com.google.android.deskclock", 1, Notification())
        val clicked = service.activeNotifications.single()
        service.onNotificationRemoved(clicked, null, NotificationListenerService.REASON_CLICK)
        assertTrue(mayPlay())
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        assertFalse(mayPlay())
    }

    @Test
    fun clickingAnotherAppsNotificationCancelsAReturnWhileLeavingOthersAlone() {
        val service = org.robolectric.Robolectric.buildService(NowPlayingListener::class.java).create().get()
        val shadow = shadowOf(service)
        fun posted(pkg: String, id: Int, notification: Notification = Notification()): StatusBarNotification {
            shadow.addActiveNotification(pkg, id, notification)
            return service.activeNotifications.last { it.packageName == pkg && it.id == id }
        }
        val other = posted("com.google.android.deskclock", 1)
        val own = posted(app.packageName, 2)
        val mayPlay = playback.unlockGuard()
        // Dismissing another app's notification or clicking Crosstune's own keeps the wait alive.
        service.onNotificationRemoved(other, null, NotificationListenerService.REASON_CANCEL)
        service.onNotificationRemoved(other, null, NotificationListenerService.REASON_APP_CANCEL)
        service.onNotificationRemoved(own, null, NotificationListenerService.REASON_CLICK)
        assertTrue(mayPlay())
        assertEquals(0L, playback.lockCount())
        // Clicking another app's notification opens it and cancels any pending auto-return.
        service.onNotificationRemoved(other, null, NotificationListenerService.REASON_CLICK)
        assertFalse(mayPlay())
        assertEquals(1L, playback.lockCount())
        assertTrue(playback.unlockGuard()())
        // Removing Simple Radio's notification through the 3-arg callback still refreshes its radio notice.
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val radioNotice = Notification().apply {
            category = Notification.CATEGORY_TRANSPORT
            flags = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            extras.putParcelable(Notification.EXTRA_MEDIA_SESSION, station.sessionToken)
        }
        val radioKey = shadow.addActiveNotification(RadioNotice.PACKAGE, 3, radioNotice)
        val radio = service.activeNotifications.single { it.packageName == RadioNotice.PACKAGE }
        try {
            service.onListenerConnected()
            assertEquals(setOf(station.sessionToken), RadioNotice.tokens.value)
            service.cancelNotification(radioKey)
            service.onNotificationRemoved(radio, null, NotificationListenerService.REASON_APP_CANCEL)
            assertEquals(emptySet<MediaSession.Token>(), RadioNotice.tokens.value)
        } finally {
            RadioNotice.refresh(emptyArray())
        }
    }

    @Test
    fun thePhoneIsLocklessWithNoPinPatternOrPasswordAndItsScreenIsWokenAndHeldASecond() {
        assertTrue(playback.lockless())
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        assertFalse(playback.lockless())
        playback.wakeScreen()
        val lock = checkNotNull(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock())
        assertEquals("crosstune:next song", shadowOf(lock).tag)
        assertTrue(lock.isHeld)
        // Let go a second later, after which the screen times out as usual.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(999))
        assertTrue(lock.isHeld)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2))
        assertFalse(lock.isHeld)
    }

    @Test
    fun anAdYouTubeMusicPlaysUnderTheNextSongsNameIsntTakenForTheSong() {
        allow()
        sounding()
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        // The song played before, 5:25 long.
        lengths.of("It's Raining Men", "The Weather Girls", 325_474)
        // Free YouTube Music plays a 15 second ad named as the song up next, with all of the song's details but its length.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "It's Raining Men", "The Weather Girls", album = "Success",
            position = 5_000, duration = 15_069)
        shadowOf(sessions).addController(music)
        val raining = MusicMetadata("It's Raining Men", "The Weather Girls")
        val seen = followed(raining)
        // It's the song, waiting at its start, as long as the song is, and the ad's length is never kept as one of the song's.
        assertEquals(PlaybackClock(0, PLAYED_AT, playing = false), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        assertTrue(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.ad)
        assertEquals(325_474L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.durationMs)
        assertEquals(325_474L, checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.metadata.lengthMs)
        assertNull(checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.offsetMs)
        assertTrue(checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.ad)
        assertEquals("com.google.android.apps.youtube.music:duration:325474", playback.recording(raining)?.recordingId)
        assertEquals("com.google.android.apps.youtube.music:duration:325474", seen.last()?.recording)
        assertEquals(listOf(325_474L), lengths.known("It's Raining Men", "The Weather Girls"))
        // Then the song itself starts over from 0, and plays.
        val song = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 325_474).build()
        shadowOf(music).setMetadata(song)
        shadowOf(music).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT + 15_069).setActions(PlaybackState.ACTION_SEEK_TO).build())
        shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(PlaybackClock(0, PLAYED_AT + 15_069), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        assertFalse(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.ad)
        assertEquals(325_474L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.durationMs)
        assertFalse(checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.ad)
    }

    @Test
    fun anAdIsKnownByTheLengthOfTheSongAskedFor() {
        allow()
        // Never played before, but opened from a link that says how long it is.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Cross My Heart", "Jody Watley", album = "Larger Than Life",
            position = 5_000, duration = 17_066)
        shadowOf(sessions).addController(music)
        val asked = MusicMetadata("Cross My Heart", "Jody Watley", lengthMs = 210_674)
        assertEquals(PlaybackClock(0, PLAYED_AT, playing = false), checkNotNull(followed(asked).last()) { "Expected followed(asked).last() to be non-null" }.clock)
        assertEquals(210_674L, playback.recording(asked)?.lengthMs)
    }

    @Test
    fun aShortVersionAskedForIsntTakenForAnAdThoughALongerOnePlayedBefore() {
        allow()
        // The album version played before, 4:13 long.
        SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).of("Song 2", "Blur", 253_000)
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Song 2", "Blur", album = "Blur", position = 5_000, duration = 90_000)
        shadowOf(sessions).addController(music)
        // Asked for its 1:31 radio edit, by a link that says how long it is: YouTube Music's 1:30 is that edit, playing, not an ad.
        val edit = MusicMetadata("Song 2", "Blur", lengthMs = 91_000)
        val seen = followed(edit)
        assertEquals(PlaybackClock(5_000, PLAYED_AT), checkNotNull(seen.last()).clock)
        assertFalse(checkNotNull(seen.last()).ad)
        assertEquals(90_000L, checkNotNull(seen.last()).durationMs)
        // A link's length may be off by as much as any two recordings of the song are.
        assertFalse(checkNotNull(followed(edit.copy(lengthMs = 90_000 + ExactMatcher.SAME_LENGTH_MS)).last()).ad)
        // Not when nothing's asked: a short version heard without a link still waits for "its ad" to end (Issue #1222).
        assertTrue(checkNotNull(followed(edit.copy(lengthMs = null)).last()).ad)
    }

    @Test
    fun theAppsReportStillMarksAnAdUnderTheSongsNameWhenPaused() {
        allow()
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val title = "Cross My Heart"
        val artist = "Jody Watley"
        SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).of(title, artist, 210_674)
        val player = player(music, "YouTube Music", title, artist, state = PlaybackState.STATE_PAUSED, album = "Larger Than Life",
            position = 5_000, duration = 17_066)
        shadowOf(sessions).addController(player)
        val ad = checkNotNull(runBlocking { playback.plays(music).first() })
        assertTrue(ad.ad)
        player.says(title, artist, 210_674)
        val song = checkNotNull(runBlocking { playback.plays(music).first() })
        assertFalse(song.ad)
        assertEquals(checkNotNull(ad.session), song.session)
    }

    @Test
    fun youTubesAdsBeforeAVideoAreWaitedOutWhenTheSongIsKnownLonger() {
        allow()
        sounding()
        // Recorded on a Samsung (Issue #1257): Play in YouTube of a song YouTube Music said is 5:59 long. Two ads came
        // first, under the video's name, each with its own length, and neither could be moved in.
        val video = player(MusicService.YOUTUBE.packageName, "YouTube", "Bohemian Rhapsody", "Queen", actions = YOUTUBE_AD, position = 2_382, duration = 13_000)
        shadowOf(sessions).addController(video)
        val seen = followed(MusicMetadata("Bohemian Rhapsody", "Queen", lengthMs = 359_491))
        // So the song waits at its start through them, as long as it is.
        assertTrue(seen.now().ad)
        assertEquals(PlaybackClock(0, PLAYED_AT, playing = false), seen.now().clock)
        assertEquals(359_491L, seen.now().durationMs)
        video.playsVideo(10_000, 420, PLAYED_AT + 16_414, YOUTUBE_AD)
        assertTrue(seen.now().ad)
        assertEquals(PlaybackClock(0, PLAYED_AT + 16_414, playing = false), seen.now().clock)
        // Then the video, which can be moved in: the song, from where YouTube says it is.
        video.playsVideo(359_000, 85, PLAYED_AT + 31_470, YOUTUBE_VIDEO)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(85, PLAYED_AT + 31_470), seen.now().clock)
        assertEquals(359_000L, seen.now().durationMs)
    }

    @Test
    fun aYouTubeVideoThatCanBeMovedInOrIsAsLongAsAskedIsntTakenForAnAd() {
        allow()
        fun video(actions: Long) = player(MusicService.YOUTUBE.packageName, "YouTube", "Song 2", "Blur", actions = actions, position = 5_000, duration = 120_000)
            .also { ShadowMediaSessionManager.reset(); shadowOf(sessions).addController(it) }
        // A short video, though the song is known longer: one that can be moved in is the video.
        video(YOUTUBE_VIDEO)
        val long = MusicMetadata("Song 2", "Blur", lengthMs = 253_000)
        assertFalse(checkNotNull(followed(long).last()).ad)
        // One that can't, as long as the song asked for, is the song.
        video(YOUTUBE_AD)
        val short = followed(long.copy(lengthMs = 121_000))
        assertFalse(checkNotNull(short.last()).ad)
        assertEquals(PlaybackClock(5_000, PLAYED_AT), checkNotNull(short.last()).clock)
        // With no length known for it, e.g. from a YouTube link, an ad is still taken for the video, as Issue #1221 says for YouTube Music.
        assertFalse(checkNotNull(followed(long.copy(lengthMs = null)).last()).ad)
    }

    /** Heard to play something else under the same name, as long as [lengthMs]. */
    private fun MediaController.playsVideo(lengthMs: Long, position: Long, updated: Long, actions: Long) {
        shadowOf(this).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)).putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs).build())
        shadowOf(this).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, updated).setActions(actions).build())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun theDurationCheckTreatsRecordingsAtTheAdCutoffAsSongs() {
        allow()
        val asked = MusicMetadata("Cross My Heart", "Jody Watley", lengthMs = 210_674)
        fun said(duration: Long) = player("com.google.android.apps.youtube.music", "YouTube Music", "Cross My Heart", "Jody Watley", album = "Larger Than Life",
            position = 1_000, duration = duration).also { ShadowMediaSessionManager.reset(); shadowOf(sessions).addController(it) }
        // Just before each song, YouTube Music says it's 0 long for a moment: the song, where it says.
        said(0)
        assertEquals(PlaybackClock(1_000, PLAYED_AT), checkNotNull(followed(asked).last()) { "Expected followed(asked).last() to be non-null" }.clock)
        // Once it says a length, however short, that's the ad's, and the song is as long as asked.
        said(1)
        assertEquals(210_674L, playback.recording(asked)?.lengthMs)
        // At the cutoff, keep this version even though a longer one played before.
        SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).of("Cross My Heart", "Jody Watley", 210_674)
        said(LONGEST_AD_MS)
        assertEquals(LONGEST_AD_MS, playback.recording(asked.copy(lengthMs = null))?.lengthMs)
        // An earlier short ad can still play under the name of a song of exactly that length.
        said(17_066)
        assertEquals(LONGEST_AD_MS, playback.recording(asked.copy(lengthMs = LONGEST_AD_MS))?.lengthMs)
        // However short it says it is, it's an ad.
        said(1)
        assertEquals(LONGEST_AD_MS, playback.recording(asked.copy(lengthMs = LONGEST_AD_MS))?.lengthMs)
    }

    @Test
    fun aShortSongIsntTakenForAnAd() {
        allow()
        sounding()
        // A short duration alone tells us nothing about ads.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Her Majesty", "The Beatles", album = "Abbey Road", duration = 23_000)
        shadowOf(sessions).addController(music)
        val majesty = MusicMetadata("Her Majesty", "The Beatles")
        assertEquals(PlaybackClock(42_000, PLAYED_AT), checkNotNull(followed(majesty).last()) { "Expected followed(majesty).last() to be non-null" }.clock)
        assertEquals(23_000L, checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.metadata.lengthMs)
        // Nor a song said shorter in another app, where no ads play under a song's name.
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        lengths.of("Bizarre Love Triangle", "New Order", 262_000)
        val other = player("com.spotify.music", "Spotify", "Bizarre Love Triangle", "New Order", album = "Substance", duration = 120_000)
        shadowOf(sessions).addController(other)
        assertEquals(120_000L, playback.recording(MusicMetadata("Bizarre Love Triangle", "New Order"))?.lengthMs)
    }

    /**
     * Spotify's session on a free plan, as the Samsung logged it with SessionLogCheck (Spotify 9.2.2, 2026-11-30): each song
     * says it's no ad. A song can't be moved in or gone back from there.
     */
    private fun spotify(title: String, artist: String, album: String?, lengthMs: Long, ad: Boolean = false, position: Long = 0, at: Long = PLAYED_AT,
        actions: Long = SPOTIFY_FREE_ACTIONS, id: String = "spotify:track:0000000000000000000000"): MediaController =
        player("com.spotify.music", "Spotify", title, artist, actions = actions, at = at, album = album, position = position, duration = lengthMs).also {
            shadowOf(it).setMetadata(MediaMetadata.Builder(it.metadata).putLong(ADVERTISEMENT, if (ad) 1 else 0)
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, id).build())
        }

    /**
     * An ad, as it said of one between two songs: it's one, by the advertiser, here made up, with the artist in the phone's
     * language, no album, an ad's id, and nothing to do but pause it. Reports 119, 146, 154, 155 and 156 were such ads.
     */
    private fun spotifyAd(at: Long = PLAYED_AT) = spotify("Fake Brand", "Advertisement • 1 of 1", "", 25_056, ad = true, position = 105, at = at,
        actions = SPOTIFY_AD_ACTIONS, id = "spotify:ad:00000000000000000000000000000000")

    /** [controller] goes on to what [next] says, as Spotify does from a song to an ad and on. */
    private fun MediaController.goesOnTo(next: MediaController) {
        shadowOf(this).setMetadata(next.metadata)
        shadowOf(this).setPlaybackState(next.playbackState)
        shadowOf(this).executeOnMetadataChanged(next.metadata)
        shadowOf(this).executeOnPlaybackStateChanged(next.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun anAdSpotifyPlaysIsNoSong() {
        allow()
        sounding()
        val ad = spotifyAd()
        shadowOf(sessions).addController(ad)
        // An app asked to play a song waits it out, as it's on its way there; another app plays no ad.
        assertTrue(runBlocking { playback.adUpdates("com.spotify.music").first() })
        assertFalse(runBlocking { playback.adUpdates("com.example.player").first() })
        // Not shown, not looked up, not heard for a song, nor asked of the app as one.
        assertNull(playback.nowPlaying())
        assertEquals(WhatPlays.Ad("com.spotify.music"), playback.whatPlays())
        assertNull(playback.playingUnnamed())
        assertNull(playback.songForRecognition())
        assertFalse(playback.playsHereWithoutSong())
        assertNull(runBlocking { playback.plays("com.spotify.music").first() })
        // Nor is it the song an earlier Crosstune took it for.
        val named = MusicMetadata("Fake Brand", "Advertisement • 1 of 1")
        assertNull(followed(named).last())
        assertNull(playback.recording(named))
        // Paused, it isn't on its way anywhere.
        shadowOf(ad).setPlaybackState(PlaybackState.Builder(ad.playbackState).setState(PlaybackState.STATE_PAUSED, 105, 0f, PLAYED_AT).build())
        assertFalse(runBlocking { playback.adUpdates("com.spotify.music").first() })
    }

    @Test
    fun theSongAfterASpotifyAdIsFollowedFromItsStart() {
        allow()
        sounding()
        val music = spotify("Harder, Better, Faster, Stronger", "Daft Punk", "Discovery", 224_000, position = 200_000)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val before = MusicMetadata("Harder, Better, Faster, Stronger", "Daft Punk")
        val following = followed(before)
        val ads = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.adUpdates("com.spotify.music").collect { ads += it } }
        assertEquals("Harder, Better, Faster, Stronger", seen.last()?.metadata?.title)
        // The ad: nothing's offered, and the song before isn't followed into it.
        music.goesOnTo(spotifyAd(at = PLAYED_AT + 24_000))
        assertNull(seen.last())
        assertNull(following.last())
        assertEquals(listOf(false, true), ads)
        // The song after it, from its start.
        music.goesOnTo(spotify("Short Song", "Fake Band", "Fake Album", 31_000, position = 101, at = PLAYED_AT + 54_000))
        val after = checkNotNull(seen.last()) { "Expected the song after the ad to be offered" }
        assertEquals(MusicMetadata("Short Song", "Fake Band"), after.metadata.let { MusicMetadata(it.title, it.artist) })
        assertEquals(101L, after.offsetMs)
        assertEquals(PLAYED_AT + 54_000, after.startedAtMs)
        assertEquals(PlaybackClock(101, PLAYED_AT + 54_000), checkNotNull(followed(MusicMetadata("Short Song", "Fake Band")).last()) { "Expected the song to be followed" }.clock)
        assertEquals(listOf(false, true, false), ads)
    }

    /** [next]'s metadata alone, said by this session, as Spotify may say it a moment before its state. */
    private fun MediaController.saysMetadataOf(next: MediaController) {
        shadowOf(this).setMetadata(next.metadata)
        shadowOf(this).executeOnMetadataChanged(next.metadata)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** [next]'s state alone, said by this session, as Spotify may say it a moment before its metadata. */
    private fun MediaController.saysStateOf(next: MediaController) {
        shadowOf(this).setPlaybackState(next.playbackState)
        shadowOf(this).executeOnPlaybackStateChanged(next.playbackState)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** [controller] buffering where it is, [position], as Spotify's session says at the end of each song and ad. */
    private fun MediaController.buffering(position: Long, at: Long): MediaController = also {
        shadowOf(it).setPlaybackState(PlaybackState.Builder(it.playbackState).setState(PlaybackState.STATE_BUFFERING, position, 0f, at).build())
    }

    /** Spotify on the Samsung gave the other half of a song change within half a second (Issue #1348). */
    @Test
    fun aNewTitleDoesNotStartWhereThePreviousSongPaused() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 31_000)
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PAUSED, 30_500, 0f, NOW - 500).build())
        shadowOf(sessions).addController(music)
        val after = MusicMetadata("Next Song", "Another Band")
        val next = spotify(after.title, after.artist, "Another Album", 180_000, at = NOW, id = "spotify:track:next")
        val seen = offered()
        val following = followed(after)
        music.saysMetadataOf(next)
        music.saysStateOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val waiting = checkNotNull(following.last())
        assertEquals(0L, waiting.clock.positionMs)
        assertFalse(waiting.clock.playing)
        assertFalse(waiting.timingKnown)
        assertTrue(waiting.loading)
        assertTrue(waiting.canSkipNext)
        assertFalse(waiting.canSeek)
        assertNull(seen.last())
        assertEquals(0L, playback.matching(after).single().following?.clock?.positionMs)
        music.saysStateOf(next)
        assertEquals(PlaybackClock(0, NOW), following.last()?.clock)
        assertEquals(true, following.last()?.timingKnown)
        assertEquals(0L, seen.last()?.offsetMs)
        assertEquals(NOW, seen.last()?.startedAtMs)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aTimerJoiningAfterTheNewTitleCannotPauseALongWayPastItsEnd() = timerJoiningAt(60_000)

    @Test
    @Config(shadows = [AppAsked::class])
    fun aTimerJoiningAfterTheNewTitleCannotPauseInsideTheOldSongsLastHalfSecond() = timerJoiningAt(29_900)

    @Test
    fun aNewWatchDoesNotInheritTheWaitAfterTheLastScreenLeft() {
        allow()
        val appSong = spotify("First Song", "Fake Band", "Album", 180_000, position = 29_900, at = NOW)
        val after = MusicMetadata("Second Song", "Fake Band", lengthMs = 30_000)
        shadowOf(sessions).addController(appSong)
        val screen = followed(after)
        appSong.saysMetadataOf(spotify(after.title, after.artist, "Album", 30_000))
        assertFalse(screen.now().timingKnown)
        collecting.single().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        // No one was listening in between. This can be the new song's own place now.
        val fresh = followed(after, MediaSessionPlayback(app, now = { NOW }, modes = modes))
        assertTrue(fresh.now().timingKnown)
        assertEquals(29_900L, fresh.now().clock.positionMs)
    }

    private fun timerJoiningAt(position: Long) {
        allow()
        sounding()
        val music = spotify("First Song", "Fake Band", "Album", 180_000, position = position, at = NOW)
        val after = MusicMetadata("Second Song", "Fake Band", lengthMs = 30_000)
        val next = spotify(after.title, after.artist, "Album", 30_000, position = 0, at = NOW)
        shadowOf(sessions).addController(music)
        val screen = followed(after)
        music.saysMetadataOf(next)
        assertFalse(screen.now().timingKnown)
        // The timer has its own playback source and can outlive the screen that saw the change.
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val timer = SleepTimer(MediaSessionPlayback(app, now = { NOW }, modes = modes), scope) { NOW }
        try {
            timer.afterSong(after, music.packageName, screen.now().session)
            shadowOf(Looper.getMainLooper()).idle()
            collecting.single().cancel()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
            assertEquals(emptyList<String>(), asked())
            assertEquals(Sleep(), timer.set.value)
            music.saysStateOf(next)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(29_499))
            assertEquals(emptyList<String>(), asked())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            assertEquals(listOf("pause"), asked())
            assertNull(timer.set.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aPlaylistCannotEndTheNextSongAtThePreviousSongsPause() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 31_000)
        fun paused(at: Long) = PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PAUSED, 30_500, 0f, at).build()
        shadowOf(music).setPlaybackState(paused(NOW - 500))
        shadowOf(sessions).addController(music)
        val seen = mutableListOf<AppPlays?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.plays(music.packageName).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.ended)
        val after = MusicMetadata("Next Song", "Another Band")
        music.saysMetadataOf(spotify(after.title, after.artist, "Album", 31_000))
        assertEquals(after.title, seen.last()?.song?.title)
        assertEquals(false, seen.last()?.ended)
        music.saysStateOf(music)
        assertEquals(false, seen.last()?.ended)
        shadowOf(music).executeOnPlaybackStateChanged(paused(NOW - 501))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, seen.last()?.ended)
        // The callback can arrive before the getter catches up to it.
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(paused(NOW)) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, seen.last()?.ended)
        // The very same position with a new timestamp is the new song's own pause.
        shadowOf(music).executeOnPlaybackStateChanged(paused(NOW))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.ended)
        assertEquals(PlaybackClock(30_500, NOW, playing = false), playback.matching(after).single().following?.clock)
    }

    @Test
    fun aPreviousStopDoesNotEndANewShortSongWhenOnlyItsTitleArrives() {
        allow()
        val music = player("com.example.music", "Music", song.title, song.artist, state = PlaybackState.STATE_STOPPED,
            position = 30_500, duration = 180_000, at = NOW - 500)
        shadowOf(sessions).addController(music)
        val seen = mutableListOf<AppPlays?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.plays(music.packageName).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        val next = player(music.packageName, "Music", "Next Song", song.artist, state = PlaybackState.STATE_STOPPED,
            position = 30_500, duration = 31_000, at = NOW)
        music.saysMetadataOf(next)
        music.saysStateOf(music)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertTrue(seen.all { it == null })
        music.saysStateOf(next)
        assertEquals("Next Song", seen.last()?.song?.title)
        assertEquals(true, seen.last()?.ended)
    }

    @Test
    fun aCorrectionToTheSpellingOfTheSameRecordingNeedsNoNewState() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 180_000, position = 30_500, at = NOW,
            actions = PlaybackState.ACTION_SEEK_TO)
        shadowOf(sessions).addController(music)
        val following = followed()
        music.saysMetadataOf(spotify(song.title.uppercase(), "The Wéeknd", "After Hours", 180_000))
        assertTrue(following.now().timingKnown)
        music.saysMetadataOf(spotify(song.title, song.artist, "After Hours", 180_000, id = " "))
        assertTrue(following.now().timingKnown)
        music.saysMetadataOf(spotify(song.title, song.artist, "After Hours", 180_000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(PlaybackClock(30_500, NOW), following.now().clock)
        assertTrue(following.now().timingKnown)
        assertTrue(following.now().canSeek)
        assertFalse(following.now().loading)
    }

    @Test
    fun aPlayerCanTakeBackANewTitleWithoutRepeatingTheClockOrId() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 180_000, position = 30_500, at = NOW)
        shadowOf(sessions).addController(music)
        val seen = offered()
        music.saysMetadataOf(spotify("Next Song", song.artist, "After Hours", 180_000))
        assertNull(seen.last()?.offsetMs)
        music.saysMetadataOf(player(music.packageName, "Spotify", song.title, song.artist, album = "After Hours", duration = 180_000))
        assertEquals(song.title, seen.last()?.metadata?.title)
        assertEquals(30_500L, seen.last()?.offsetMs)
        assertEquals(NOW, seen.last()?.startedAtMs)
    }

    @Test
    fun aNewRecordingCanHaveTheSameTitleOrReuseTheSameMediaId() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "Album", 180_000, position = 30_500, at = NOW)
        shadowOf(sessions).addController(music)
        val seen = offered()
        fun changed(title: String, artist: String, id: String, position: Long) {
            val next = spotify(title, artist, "Album", 180_000, position = position, at = NOW, id = id)
            music.saysMetadataOf(next)
            assertEquals(title to artist, seen.last()?.metadata?.let { it.title to it.artist })
            assertNull("$title, $artist, $id", seen.last()?.offsetMs)
            music.saysStateOf(next)
            assertEquals(position, seen.last()?.offsetMs)
        }
        changed(song.title, "Another Band", "spotify:track:next", 10_000)
        changed(song.title, "Another Band", "station", 20_000)
        changed("Next Song", "Another Band", "station", 30_000)
        changed("Next Song", song.artist, " ", 40_000)
        changed("Next Song", "Another Band", "", 50_000)
    }

    @Test
    fun aLostStateCallbackStillLetsTheGetterConfirmWhereTheNewSongStarted() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "Album", 180_000, position = 30_500, at = NOW)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = spotify("Next Song", "Another Band", "Album", 210_000, position = 100, at = NOW + 500)
        music.saysMetadataOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        music.saysMetadataOf(next)
        shadowOf(music).setPlaybackState(next.playbackState)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499))
        assertNull(seen.last()?.offsetMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(100L, seen.last()?.offsetMs)
        assertEquals(NOW + 500, seen.last()?.startedAtMs)
    }

    @Test
    @Config(shadows = [CountedReads.Controller::class])
    fun aRepeatedStateAfterTheDeadlineDoesNotAskAndroidTwice() {
        allow()
        val music = spotify(song.title, song.artist, "Album", 180_000, position = 30_500, at = NOW)
        val old = music.playbackState
        shadowOf(sessions).addController(music)
        val after = MusicMetadata("Next Song", "Another Band")
        val following = followed(after)
        music.saysMetadataOf(spotify(after.title, after.artist, "Album", 210_000))
        CountedReads.reset()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertEquals(CountedReads.counts(), 1, CountedReads.states.get())
        assertFalse(following.now().timingKnown)
        // Read the report once. A deadline left in the past would ask again immediately.
        CountedReads.reset()
        shadowOf(music).executeOnPlaybackStateChanged(old)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CountedReads.counts(), 1, CountedReads.states.get())
        assertFalse(following.now().timingKnown)
    }

    @Test
    fun aNewStartDoesNotRewindThePreviousSongWhileItsTitleIsStillShowing() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 31_000).buffering(30_500, NOW - 500)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val before = followed()
        val after = MusicMetadata("Next Song", "Another Band")
        val following = followed(after)
        val next = spotify(after.title, after.artist, "Another Album", 180_000, at = NOW, id = "spotify:track:next")
        music.saysStateOf(next)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(PlaybackClock(30_500, NOW - 500, playing = false), before.last()?.clock)
        assertNull(seen.last()?.offsetMs)
        assertNull(playback.nowPlaying()?.offsetMs)
        music.saysMetadataOf(next)
        assertNull(before.last())
        assertEquals(PlaybackClock(0, NOW), following.last()?.clock)
        assertEquals(after.title, seen.last()?.metadata?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aPlayerWithoutSeekCanChangeSongsBeforeItSaysHowLongTheFirstOneIs() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 0).buffering(30_500, NOW - 500)
        shadowOf(sessions).addController(music)
        val before = followed()
        val seen = offered()
        val next = spotify("Next Song", "Another Band", "Another Album", 180_000, at = NOW)
        music.saysStateOf(next)
        assertEquals(30_500L, before.now().clock.positionMs)
        assertNull(seen.last()?.offsetMs)
        music.saysMetadataOf(next)
        assertEquals("Next Song", seen.last()?.metadata?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    fun aJumpThatCouldBeASeekMayStillGetANewTitle() {
        allow()
        sounding()
        val music = player("com.example.music", "Music", song.title, song.artist, album = "After Hours",
            position = 30_500, at = NOW, duration = 180_000)
        shadowOf(sessions).addController(music)
        val seen = offered()
        assertEquals(30_500L, seen.last()?.offsetMs)
        val next = player("com.example.music", "Music", "Next Song", "Another Band", album = "Another Album",
            position = 0, at = NOW, duration = 210_000)
        music.saysStateOf(next)
        assertEquals(0L, seen.last()?.offsetMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        music.saysMetadataOf(next)
        assertEquals("Next Song", seen.last()?.metadata?.title)
        assertEquals(0L, seen.last()?.offsetMs)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aWaitKeepsItsSessionsControlsAndLeavesAnotherSessionAlone() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 31_000).buffering(30_500, NOW - 500)
        shadowOf(sessions).addController(music)
        val after = MusicMetadata("Next Song", "Another Band")
        val other = spotify(after.title, after.artist, "Another Album", 180_000, position = 7_500, at = NOW)
        val following = followed(after)
        music.saysMetadataOf(other)
        val pending = playback.matching(after).single()
        assertEquals(false, pending.following?.timingKnown)
        pending.source.playPause(after, play = true)
        assertEquals(listOf("play"), asked())
        shadowOf(sessions).addController(other)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(PlaybackClock(7_500, NOW), following.now().clock)
        assertTrue(following.now().timingKnown)
        assertEquals(false, playback.matching(after).single { it.session == pending.session }.following?.timingKnown)
    }

    @Test
    fun aProjectedClockStillBelongsToTheSongItStartedWith() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 180_000, position = 30_000, at = NOW - 500)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val next = spotify("Next Song", "Another Band", "Another Album", 210_000, position = 50, at = NOW)
        val old = music.playbackState
        // Android 16's getter advances the old clock even without a new state from the player.
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PLAYING, 30_500 + SAME_CLOCK_MS, 1f, NOW).build())
        music.saysMetadataOf(next)
        assertEquals("Next Song", seen.last()?.metadata?.title)
        assertNull(seen.last()?.offsetMs)
        val following = followed(MusicMetadata("Next Song", "Another Band"))
        assertEquals(false, following.last()?.timingKnown)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(old) }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(following.now().timingKnown)
        music.saysMetadataOf(next)
        assertNull(playback.nowPlaying()?.offsetMs)
        music.saysStateOf(next)
        assertEquals(PlaybackClock(50, NOW), following.last()?.clock)
        assertEquals(50L, seen.last()?.offsetMs)
    }

    @Test
    fun aDelayedReportProjectedToTheGetterIsStillTheOldSongsClock() {
        allow()
        sounding()
        val music = spotify(song.title, song.artist, "After Hours", 180_000, position = 30_000, at = NOW - 500)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val after = MusicMetadata("Next Song", "Another Band")
        val following = followed(after)
        val next = spotify(after.title, after.artist, "Another Album", 210_000, position = 50, at = NOW)
        val old = music.playbackState
        shadowOf(music).setPlaybackState(PlaybackState.Builder(old).setState(PlaybackState.STATE_PLAYING, 30_500, 1f, NOW).build())
        music.saysMetadataOf(next)
        assertFalse(following.now().timingKnown)
        val late = PlaybackState.Builder(old).setState(PlaybackState.STATE_PLAYING, 30_250, 1f, NOW - 250).build()
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(late) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last()?.offsetMs)
        assertFalse(following.now().timingKnown)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertFalse(following.now().timingKnown)
        music.saysStateOf(next)
        assertEquals(PlaybackClock(50, NOW), following.now().clock)
        assertEquals(50L, seen.last()?.offsetMs)
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun aSessionCanDisappearWhileItsNewStartWaitsForATitle() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 31_000).buffering(30_500, NOW - 500)
        shadowOf(sessions).addController(music)
        val following = followed()
        music.saysStateOf(spotify(song.title, song.artist, "After Hours", 31_000, at = NOW))
        assertFalse(following.now().timingKnown)
        OddControllers.odd[music] = Odd.METADATA_FAILS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        assertNull(following.last())
        OddControllers.odd.remove(music)
        assertEquals(true, playback.matching(song).single().following?.timingKnown)
        music.saysStateOf(music)
        assertEquals(PlaybackClock(0, NOW), following.now().clock)
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun aSessionCanDisappearWhileItsAdEnds() {
        allow()
        val music = youTubeMusic(song.title, song.artist, 20_000, NOW - 20_000, 26)
        val following = followed()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says(song.title, song.artist, 210_000)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 100, 26)
        assertTrue(following.now().ad)
        OddControllers.odd[music] = Odd.METADATA_FAILS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertNull(following.last())
        OddControllers.odd.remove(music)
        assertEquals(false, playback.matching(song).single().following?.ad)
    }

    @Test
    fun aChangedSpeedAlreadyInTheGetterIsANewState() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 180_000, position = 30_500, at = NOW)
        shadowOf(sessions).addController(music)
        val after = MusicMetadata("Next Song", "Another Band")
        val following = followed(after)
        shadowOf(music).setPlaybackState(PlaybackState.Builder(music.playbackState)
            .setState(PlaybackState.STATE_PLAYING, 30_500, 1.25f, NOW).build())
        music.saysMetadataOf(spotify(after.title, after.artist, "Another Album", 210_000))
        assertEquals(PlaybackClock(30_500, NOW, 1.25f), following.last()?.clock)
    }

    @Test
    fun aReplayAtTheEndWaitsOnlyUntilTheFirstDeadlineForAnotherTitle() {
        allow()
        sounding()
        // All the sessions share a refresh, including one which has yet to say where it is.
        val quiet = player("com.example.music", "Music", "Quiet", "Another Band")
        shadowOf(quiet).setPlaybackState(null)
        shadowOf(sessions).addController(quiet)
        val other = spotifyRecommends("Other", "Other", recommended = false)
        shadowOf(other).setPlaybackState(PlaybackState.Builder(other.playbackState)
            .setState(PlaybackState.STATE_PAUSED, 0, 0f, PLAYED_AT).build())
        val music = spotify(song.title, song.artist, "After Hours", 31_000).buffering(30_500, NOW - 500)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed()
        // The other session's recommendation wait expires first, on the same timer.
        other.saysMetadataOf(nextSpotifySong("Other", "Nova • Recommended for you", "Nova", recommended = false))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        music.saysStateOf(spotify(song.title, song.artist, "After Hours", 31_000, at = NOW))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        val again = spotify(song.title, song.artist, "After Hours", 31_000, position = 1_000, at = NOW + 1_000)
        music.saysStateOf(again)
        music.saysMetadataOf(again)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(499))
        assertEquals(30_500L, following.last()?.clock?.positionMs)
        assertNull(seen.last()?.offsetMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(PlaybackClock(1_000, NOW + 1_000), following.last()?.clock)
        assertEquals(true, following.last()?.timingKnown)
        assertEquals(1_000L, seen.last()?.offsetMs)
        // Once confirmed, that replay is the old clock at the next change.
        music.saysMetadataOf(spotify("Next", "Another Band", "Album", 210_000))
        assertNull(seen.last()?.offsetMs)
    }

    @Test
    fun aPlayingSongStaysWhereItReachedWhenAnotherStartIsHeard() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 31_000, at = NOW - 30_500)
        shadowOf(sessions).addController(music)
        val following = followed()
        val unknown = MediaSession.QueueItem.UNKNOWN_ID.toLong()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, unknown)
        val stopped = PlaybackClock(30_500, NOW, playing = false)
        assertEquals(stopped, following.now().clock)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 250, unknown, position = 250, afterMs = 250)
        assertEquals(stopped, following.now().clock)
    }

    @Test
    fun aSeekablePlayerWaitsOnlyWhenJumpingFromTheEndToTheStartWithoutAQueueNumber() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 31_000, position = 28_999, at = NOW)
        shadowOf(sessions).addController(music)
        val following = followed()
        val unknown = MediaSession.QueueItem.UNKNOWN_ID.toLong()
        fun plays(position: Long, item: Long = unknown) = music.isAt(PlaybackState.STATE_PLAYING, NOW, item, position)
        plays(0) // There were still more than two seconds to go.
        assertEquals(0L, following.now().clock.positionMs)
        plays(29_000)
        plays(1_500) // Past the window for a new start.
        assertEquals(1_500L, following.now().clock.positionMs)
        plays(29_000, 7)
        plays(0, 7) // An identified replay.
        assertEquals(0L, following.now().clock.positionMs)
        plays(29_000)
        plays(1_499)
        assertEquals(29_000L, following.now().clock.positionMs)
        assertFalse(following.now().timingKnown)
    }

    @Test
    fun aSmallCorrectionInsideAShortSongIsNoChangeOfSong() {
        allow()
        val music = spotify(song.title, song.artist, "After Hours", 3_000, position = 3_000, at = NOW)
        shadowOf(sessions).addController(music)
        val following = followed()
        music.isAt(PlaybackState.STATE_PLAYING, NOW, MediaSession.QueueItem.UNKNOWN_ID.toLong(), 1_000)
        assertTrue(following.now().timingKnown)
        assertEquals(1_000L, playback.matching(song).single().following?.clock?.positionMs)
        // The corrected clock still belongs to this song when the next title arrives.
        val after = MusicMetadata("Next Song", "Another Band")
        music.saysMetadataOf(spotify(after.title, after.artist, "Another Album", 180_000))
        assertEquals(false, playback.matching(after).single().following?.timingKnown)
    }

    @Test
    fun aRestartUnderAnAdStillLeavesTheSongAtZeroWithoutAQueueNumber() {
        allow()
        val unknown = MediaSession.QueueItem.UNKNOWN_ID.toLong()
        val music = youTubeMusic(song.title, song.artist, 15_000, NOW - 15_000, unknown)
        val following = followed(song.copy(lengthMs = 180_000))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, unknown, position = 14_950)
        assertTrue(following.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, unknown)
        assertTrue(following.now().ad)
        assertEquals(0L, following.now().clock.positionMs)
        music.says(song.title, song.artist, 180_000)
        assertFalse(following.now().ad)
        assertEquals(PlaybackClock(0, NOW), following.now().clock)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aCorrectionToTheAlbumAndASeekBackFromTheEndNeedNoWait() {
        allow()
        val music = player("com.example.music", "Music", song.title, song.artist, position = 30_500, at = NOW, duration = 31_000)
        shadowOf(sessions).addController(music)
        val following = followed()
        val correction = player("com.example.music", "Music", song.title, song.artist, album = "After Hours",
            position = 0, at = NOW, duration = 31_000)
        music.saysMetadataOf(correction)
        assertEquals(PlaybackClock(30_500, NOW), following.last()?.clock)
        playback.seekTo(song, 0)
        assertEquals(listOf("seekTo 0"), asked())
        music.saysStateOf(correction)
        assertEquals(PlaybackClock(0, NOW), following.last()?.clock)
        assertEquals(true, following.last()?.timingKnown)
    }

    /**
     * Spotify says an ad's metadata and its state apart, either first. The Samsung's log, read four times a second, saw
     * each song and ad end buffering for about a second, then what came next say both within a quarter second; once,
     * a state that plays came a quarter second before the ad's metadata. Whichever comes first, the ad is no song.
     */
    @Test
    fun anAdsMetadataSaidBeforeItsStateIsNoSongAndTheSongAfterStartsAtItsOwn() {
        allow()
        sounding()
        val before = MusicMetadata("Harder, Better, Faster, Stronger", "Daft Punk")
        val after = MusicMetadata("Short Song", "Fake Band")
        val music = spotify(before.title, before.artist, "Discovery", 224_000).buffering(223_000, PLAYED_AT + 23_000)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed(before)
        // The ad's name, with the song's state: no song, and the song before isn't followed into it.
        val ad = spotifyAd(at = PLAYED_AT + 24_000)
        music.saysMetadataOf(ad)
        assertNull(seen.last())
        assertNull(following.last())
        music.saysStateOf(ad)
        assertNull(seen.last())
        assertNull(following.last())
        // The next song waits at the start. The ad's final position is no place in that song.
        music.saysStateOf(spotifyAd().buffering(24_059, PLAYED_AT + 48_000))
        val followingAfter = followed(after)
        val next = spotify(after.title, after.artist, "Fake Album", 31_000, position = 101, at = PLAYED_AT + 54_000)
        music.saysMetadataOf(next)
        assertNull(seen.last())
        assertEquals(0L, followingAfter.last()?.clock?.positionMs)
        assertEquals(false, followingAfter.last()?.timingKnown)
        music.saysStateOf(next)
        assertEquals(101L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(101, PLAYED_AT + 54_000), followingAfter.last()?.clock)
    }

    @Test
    fun anAdsStateSaidBeforeItsMetadataIsNoSongAndTheSongAfterStartsAtItsOwn() {
        allow()
        sounding()
        val before = MusicMetadata("Harder, Better, Faster, Stronger", "Daft Punk")
        val after = MusicMetadata("Short Song", "Fake Band")
        val music = spotify(before.title, before.artist, "Discovery", 224_000).buffering(223_000, PLAYED_AT + 23_000)
        shadowOf(sessions).addController(music)
        val seen = offered()
        val following = followed(before)
        // The ad's state cannot rewind the song that just ended. Then the ad's name: no song.
        val ad = spotifyAd(at = PLAYED_AT + 24_000)
        music.saysStateOf(ad)
        assertEquals(before.title, seen.last()?.metadata?.title)
        assertEquals(PlaybackClock(223_000, PLAYED_AT + 23_000, playing = false), following.last()?.clock)
        assertNull(seen.last()?.offsetMs)
        music.saysMetadataOf(ad)
        assertNull(seen.last())
        assertNull(following.last())
        // The next song's state, with the ad's name: no song yet. Then its name: the song, from its start.
        music.saysStateOf(spotifyAd().buffering(24_059, PLAYED_AT + 48_000))
        val followingAfter = followed(after)
        val next = spotify(after.title, after.artist, "Fake Album", 31_000, position = 101, at = PLAYED_AT + 54_000)
        music.saysStateOf(next)
        assertNull(seen.last())
        assertNull(followingAfter.last())
        music.saysMetadataOf(next)
        assertEquals(101L, seen.last()?.offsetMs)
        assertEquals(PlaybackClock(101, PLAYED_AT + 54_000), followingAfter.last()?.clock)
    }

    @Test
    fun aMarkIsNotBelievedFromTheYouTubeApps() {
        allow()
        sounding()
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        lengths.of("It's Raining Men", "The Weather Girls", 325_474)
        // Should YouTube Music mark its ad, played under the next song's name, the song is still what plays, under an ad.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "It's Raining Men", "The Weather Girls", album = "Success",
            position = 5_000, duration = 15_069)
        shadowOf(music).setMetadata(MediaMetadata.Builder(music.metadata).putLong(ADVERTISEMENT, 1).build())
        shadowOf(sessions).addController(music)
        val raining = MusicMetadata("It's Raining Men", "The Weather Girls")
        val seen = checkNotNull(followed(raining).last()) { "Expected the song to be followed under the ad" }
        assertTrue(seen.ad)
        assertEquals(325_474L, seen.durationMs)
        assertTrue(checkNotNull(playback.nowPlaying()) { "Expected the song to be shown under the ad" }.ad)
        assertTrue(playback.whatPlays() is WhatPlays.Named)
        // Nor from YouTube, whose video is what plays.
        ShadowMediaSessionManager.reset()
        val video = player("com.google.android.youtube", "YouTube", "Fake Song", "Fake Band", album = "Fake Album", duration = 200_000)
        shadowOf(video).setMetadata(MediaMetadata.Builder(video.metadata).putLong(ADVERTISEMENT, 1).build())
        shadowOf(sessions).addController(video)
        assertEquals("Fake Song", playback.nowPlaying()?.metadata?.title)
        assertEquals("Fake Song", runBlocking { playback.plays("com.google.android.youtube").first() }?.song?.title)
    }

    @Test
    fun noSongIsTakenForAnAdButOneMarkedSo() {
        allow()
        sounding()
        fun said(controller: MediaController): WhatPlays? {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(controller)
            return playback.whatPlays()
        }
        // A song as short as an ad, said by Spotify as no ad, or by an app that doesn't say.
        assertTrue(said(spotify("Short Song", "Fake Band", "Fake Album", 25_056)) is WhatPlays.Named)
        assertTrue(said(player("com.example.player", "Fake Player", "Short Song", "Fake Band", album = "Fake Album", duration = 25_056)) is WhatPlays.Named)
        // A podcast's episode, with no album, and a song with no artist, which is named by ear.
        assertTrue(said(spotify("Episode 12", "Fake Show", "", 3_600_000, id = "spotify:episode:0000000000000000000000")) is WhatPlays.Named)
        assertTrue(said(spotify("Fake Song", "", "", 200_000)) is WhatPlays.Nameless)
        // A song in another app plays before an ad.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(spotifyAd(at = PLAYED_AT + 5))
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Short Song", "Fake Band", album = "Fake Album", duration = 25_056))
        assertEquals("Short Song", (playback.whatPlays() as? WhatPlays.Named)?.song?.metadata?.title)
    }

    /**
     * Free YouTube Music's session as a phone recorded it (the Samsung, 2026-11-26): what it [says] and where it [isAt],
     * each with the phone's own numbers, in the order and at the pace they came.
     */
    private fun youTubeMusic(title: String, artist: String, lengthMs: Long, updated: Long, item: Long, state: Int = PlaybackState.STATE_PLAYING): MediaController =
        player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", title, artist, album = "", duration = lengthMs).also {
            shadowOf(it).setPlaybackState(recorded(state, updated, item, 0))
            shadowOf(sessions).addController(it)
        }

    private fun recorded(state: Int, updated: Long, item: Long, position: Long) =
        PlaybackState.Builder().setState(state, position, 1f, updated).setActions(2_600_887).setActiveQueueItemId(item).build()

    private fun MediaController.says(title: String, artist: String, lengthMs: Long, afterMs: Long = 0) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(afterMs))
        shadowOf(this).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist).putString(MediaMetadata.METADATA_KEY_ALBUM, "")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs).build())
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Heard to say where it is. */
    private fun MediaController.isAt(state: Int, updated: Long, item: Long, position: Long = 0, afterMs: Long = 0) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(afterMs))
        shadowOf(this).executeOnPlaybackStateChanged(recorded(state, updated, item, position))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun MutableList<Following?>.now(): Following = checkNotNull(last()) { "Expected the song to be followed" }

    /** When what plays on this clock was at its start. */
    private fun PlaybackClock.startedAt(): Long = atMs - positionMs

    /** The lengths kept for a song, read again from where they're kept. */
    private fun keptLengths(title: String, artist: String) =
        SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).known(title, artist)

    /**
     * A phone's Android, asked where a session is. For one that plays, it answers with where that's got to by then, as
     * if said just then, and never with what the app said. Each time it's asked is a moment after the last. Robolectric's
     * own answers with what the app said, which no phone does.
     */
    @Implements(MediaController::class)
    class AnsweredByNow : ShadowMediaController() {
        @Implementation
        override fun getPlaybackState(): PlaybackState? {
            val said = super.getPlaybackState()
            if (said == null || said.state != PlaybackState.STATE_PLAYING) return said
            phone = maxOf(phone, said.lastPositionUpdateTime) + 1
            return PlaybackState.Builder(said).setState(said.state, said.position + phone - said.lastPositionUpdateTime, said.playbackSpeed, phone).build()
        }

        companion object {
            /** The phone's clock when it was last asked, as its sessions count it. */
            var phone = 0L
        }
    }

    @Test
    fun whenAnAdEndsTheSongStartsOverFromWhereYouTubeMusicSaysItPlays() {
        allow()
        // Played before, so its ads are known by its length. Two play before it now, 22.8 and 10.1 s long.
        SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).of("Waka Waka", "Shakira", 210_721)
        val music = youTubeMusic("Waka Waka", "Shakira", 22_762, updated = 1_613_530_296, item = 26)
        val seen = followed(MusicMetadata("Waka Waka", "Shakira"))
        assertEquals(PlaybackClock(0, 1_613_530_296, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        // The first ad ends: it says it's at the start, how long the next ad is, then stops to load it and plays.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_553_078, 26, afterMs = 21_782)
        music.says("Waka Waka", "Shakira", 10_077, afterMs = 57)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_553_339, 26, afterMs = 205)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_553_340, 26, afterMs = 3)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_553_340, 26, afterMs = 1)
        music.says("Waka Waka", "Shakira", 10_077, afterMs = 35)
        assertTrue(seen.now().ad)
        // The second ends the same way, into the song. It's said to play still, so it plays: one that only had its
        // length put right would say the same.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 10_222)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        assertEquals(PlaybackClock(0, 1_613_563_599), seen.now().clock)
        assertFalse(seen.now().ad)
        // Then it stops to load the song. That's no stop of the song's: it waits at its start, as under the ad.
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_563_857, 26, afterMs = 169)
        assertEquals(PlaybackClock(0, 1_613_563_857, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_859, 26, afterMs = 1)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_859, 26)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 93)
        // The song's clock starts where YouTube Music says it plays, not a quarter of a second before, where the ad left off.
        assertEquals(PlaybackClock(0, 1_613_563_859), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(210_721L, seen.now().durationMs)
        // It never stopped other than under an ad or to load: a stop of its own is what YouTube Music is brought back for.
        assertTrue(seen.filterNotNull().none { it.ad == it.clock.playing })
        assertEquals(listOf(210_721L), keptLengths("Waka Waka", "Shakira"))
        // Long after, the song's still where that clock has it.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(PlaybackClock(0, 1_613_563_859), seen.now().clock)
    }

    @Test
    fun anAdsLengthIsDroppedOnceItEndsWithOnlyTheHomeScreenOpen() {
        allow()
        sounding()
        // The second ad of the Samsung's recording in anAdsEndIsSeenThoughNoScreenHeardWhoSingsTheSong, with no lyrics open: only the bar
        // at the bottom shows what plays. YouTube Music says the song's length, then where it is, and nothing after.
        val title = "Mr. Brightside (Official Music Video)"
        val music = youTubeMusic(title, "The Killers", 13_049, updated = 1_643_574_237, item = 26)
        offered()
        music.isAt(PlaybackState.STATE_PLAYING, 1_643_587_435, 26, afterMs = 13_198)
        music.says(title, "The Killers", 227_601, afterMs = 60)
        repeat(3) { music.isAt(PlaybackState.STATE_PLAYING, 1_643_588_234, 26, afterMs = if (it == 0) 739 else 1) }
        // Where it says it is shows the ad's over, so its length isn't kept as one of the song's.
        assertEquals(listOf(227_601L), keptLengths(title, "The Killers"))
    }

    @Test
    fun anAdOnASongsFirstPlayIsDroppedOnceItEnds() {
        allow()
        sounding()
        // A link opened for the first time: nothing says how long the song is, and an ad starts just as a song does.
        val music = youTubeMusic("Bohemian Rhapsody (Digital Remaster)", "Queen", 15_061, updated = 1_613_334_471, item = -1)
        val rhapsody = MusicMetadata("Bohemian Rhapsody (Digital Remaster)", "Queen")
        val seen = followed(rhapsody)
        val shown = offered()
        // So the first ad, 15 s long, is taken for the song while it plays.
        assertEquals(PlaybackClock(0, 1_613_334_471), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(15_061L, seen.now().durationMs)
        assertEquals(listOf(15_061L), keptLengths("Bohemian Rhapsody (Digital Remaster)", "Queen"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_334_571, 76, afterMs = 1_100)
        // The length changes first. Until the second start is confirmed, the first length is still kept.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_349_656, 76, afterMs = 14_085)
        music.says("Bohemian Rhapsody (Digital Remaster)", "Queen", 20_131, afterMs = 69)
        assertEquals(PlaybackClock(0, 1_613_349_656), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(listOf(15_061L, 20_131L), keptLengths("Bohemian Rhapsody (Digital Remaster)", "Queen"))
        assertFalse(checkNotNull(shown.last()) { "Expected what plays to be shown" }.ad)
        // What follows stops to load, which is followed as an ad's wait, not as a song stopped.
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_349_924, 76, afterMs = 202)
        assertEquals(PlaybackClock(0, 1_613_349_924, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_349_926, 76, afterMs = 3)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_349_926, 76, afterMs = 4)
        music.says("Bohemian Rhapsody (Digital Remaster)", "Queen", 20_131, afterMs = 11)
        // Nothing tells the second ad from a song either, so it's followed from its own start.
        assertEquals(PlaybackClock(0, 1_613_349_926), seen.now().clock)
        assertFalse(seen.now().ad)
        assertFalse(checkNotNull(shown.last()) { "Expected what plays to be shown" }.ad)
        // Then the song, 5:59 long: it starts over from where YouTube Music says it plays, as long as it is.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_370_251, 76, afterMs = 20_308)
        music.says("Bohemian Rhapsody (Digital Remaster)", "Queen", 359_491, afterMs = 59)
        assertFalse(seen.now().ad)
        assertEquals(359_491L, seen.now().durationMs)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_370_525, 76, afterMs = 215)
        assertEquals(PlaybackClock(0, 1_613_370_525, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_370_527, 76, afterMs = 4)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_370_527, 76, afterMs = 2)
        music.says("Bohemian Rhapsody (Digital Remaster)", "Queen", 359_491, afterMs = 57)
        assertEquals(PlaybackClock(0, 1_613_370_527), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(359_491L, seen.now().durationMs)
        assertFalse(checkNotNull(shown.last()) { "Expected what plays to be shown" }.ad)
        // Neither ad's length is kept as one of the song's, and no stop was seen that wasn't an ad's.
        assertEquals(listOf(359_491L), keptLengths("Bohemian Rhapsody (Digital Remaster)", "Queen"))
        assertTrue(seen.filterNotNull().none { it.ad == it.clock.playing })
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aSongStartsOverAfterItsAdsOnAPhoneThatAnswersWhereItIsByNow() {
        allow()
        // A first play on the Samsung, 2026-11-26: two ads, 23.3 and 26.7 s long, then the song, 4:04 long.
        AnsweredByNow.phone = 1_640_857_608
        val music = youTubeMusic("Take On Me", "a-ha", 23_266, updated = 1_640_856_189, item = 1)
        val seen = followed(MusicMetadata("Take On Me", "a-ha"))
        assertEquals(1_640_856_189, seen.now().clock.startedAt())
        // The first ad ends into the second. Asked where it is as its new length comes, 0.15 s on, the phone answers as
        // of then, and again a moment later as of that: no answer is the app's own word, so none tells what's new.
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_879_556, 1, afterMs = 21_948)
        AnsweredByNow.phone = 1_640_879_707
        music.says("Take On Me", "a-ha", 26_730, afterMs = 101)
        assertEquals(1_640_879_556, seen.now().clock.startedAt())
        assertTrue(seen.now().clock.playing)
        // One that loads is answered as it said so itself, and that's the wait of an ad that ends.
        music.isAt(PlaybackState.STATE_BUFFERING, 1_640_880_148, 1, afterMs = 441)
        assertEquals(PlaybackClock(0, 1_640_880_148, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        // Then it says it plays, twice, and the second ad is followed from there.
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_880_149, 1, afterMs = 1)
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_880_149, 1, afterMs = 1)
        music.says("Take On Me", "a-ha", 26_730, afterMs = 50)
        assertEquals(1_640_880_149, seen.now().clock.startedAt())
        assertFalse(seen.now().ad)
        // The second ad ends into the song the same way.
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_907_009, 1, afterMs = 26_860)
        AnsweredByNow.phone = 1_640_907_157
        music.says("Take On Me", "a-ha", 244_018, afterMs = 68)
        assertEquals(1_640_907_009, seen.now().clock.startedAt())
        assertTrue(seen.now().clock.playing)
        assertEquals(244_018L, seen.now().durationMs)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_640_907_323, 1, afterMs = 249)
        assertEquals(PlaybackClock(0, 1_640_907_323, playing = false), seen.now().clock)
        assertTrue(seen.now().ad)
        // The song's clock is its own: it started where YouTube Music said it plays, 0.3 s after the ad's last word.
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_907_324, 1, afterMs = 1)
        assertEquals(1_640_907_324, seen.now().clock.startedAt())
        assertFalse(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, 1_640_907_326, 1, afterMs = 1)
        music.says("Take On Me", "a-ha", 244_018, afterMs = 44)
        // Once PLAYING closes the window, the ordinary steady clock keeps the start 2 ms earlier.
        assertEquals(1_640_907_324, seen.now().clock.startedAt())
        assertFalse(seen.now().ad)
        assertEquals(244_018L, seen.now().durationMs)
        // It never stopped other than to load after an ad, and neither ad's length is kept as one of the song's.
        assertTrue(seen.filterNotNull().none { it.ad == it.clock.playing })
        assertEquals(listOf(244_018L), keptLengths("Take On Me", "a-ha"))
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aSongsClockIsItsOwnAfterItsAdThoughNoScreenHearsItSayItPlays() {
        allow()
        // On the Samsung, 2026-11-26: a 30 s ad before a song that came up next, with no stop to load the song.
        val music = youTubeMusic("Charmless Man", "Blur", 30_069, updated = 1_641_909_859, item = 27)
        val seen = followed(MusicMetadata("Charmless Man", "Blur"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_641_939_993, 27, afterMs = 30_134)
        AnsweredByNow.phone = 1_641_940_028
        music.says("Charmless Man", "Blur", 214_064, afterMs = 106)
        assertEquals(1_641_939_993, seen.now().clock.startedAt())
        assertEquals(214_064L, seen.now().durationMs)
        // Half a second on, YouTube Music says the song plays from its start. No screen heard it there: each started
        // to watch again as the length changed, and what's said meanwhile is lost. Only asking tells, when the time
        // the song has to start is up.
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, 1_641_940_586, 27, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS - 1))
        assertEquals(1_641_939_993, seen.now().clock.startedAt())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(1_641_940_586, seen.now().clock.startedAt())
        // It played all along, and was never shown as an ad.
        assertTrue(seen.filterNotNull().all { it.clock.playing && !it.ad })
        assertEquals(listOf(214_064L), keptLengths("Charmless Man", "Blur"))
        // From then on its clock is kept steady as any song's: said again a moment behind, it's where it was.
        music.isAt(PlaybackState.STATE_PLAYING, 1_641_941_086, 27, afterMs = 5_000)
        assertEquals(1_641_940_586, seen.now().clock.startedAt())
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowerOpenedDuringAnAdEndDoesNotTeachALateClock() {
        allow()
        val music = youTubeMusic("Charmless Man", "Blur", 30_069, updated = 1_641_909_859, item = 27)
        val song = MusicMetadata("Charmless Man", "Blur")
        followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, 1_641_939_993, 27, afterMs = 30_134)
        AnsweredByNow.phone = 1_641_940_028
        music.says("Charmless Man", "Blur", 214_064, afterMs = 106)
        val second = followed(song)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, 1_641_940_586, 27, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        val third = followed(song)
        assertEquals(1_641_940_586, second.now().clock.startedAt())
        assertEquals(1_641_940_586, third.now().clock.startedAt())
    }

    @Test
    fun aPositionReadDuringAnAdEndDoesNotTeachTheAdsClock() {
        allow()
        val music = youTubeMusic("Charmless Man", "Blur", 30_069, updated = NOW - 30_069, item = 27)
        val song = MusicMetadata("Charmless Man", "Blur")
        followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        music.says("Charmless Man", "Blur", 214_064)
        val second = followed(song)
        collecting.first().cancel()
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 500, 27, 0))
        shadowOf(music).callbacks.toList().forEach { it.onQueueChanged(mutableListOf()) }
        assertEquals(NOW, second.now().clock.startedAt())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        val third = followed(song)
        assertEquals(NOW + 500, third.now().clock.startedAt())
    }

    @Test
    fun anEarlyPositionReadDoesNotHideTheLostRestartAtWindowEnd() {
        allow()
        val music = youTubeMusic("Charmless Man", "Blur", 30_069, updated = NOW - 30_069, item = 27)
        val seen = followed(MusicMetadata("Charmless Man", "Blur"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        music.says("Charmless Man", "Blur", 214_064)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 500, 27, 0))
        shadowOf(music).callbacks.toList().forEach { it.onQueueChanged(mutableListOf()) }
        assertEquals(NOW, seen.now().clock.startedAt())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(NOW + 500, seen.now().clock.startedAt())
    }

    @Test
    fun aFollowerOpenedInTheWindowRetakesTheClockWhenTheWindowEnds() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val song = MusicMetadata("Faded", "Alan Walker")
        followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 40_000)
        val second = followed(song)
        collecting.first().cancel()
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 500, 26, 100))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(100L, second.now().clock.positionAt(NOW + 500))
    }

    @Test
    fun anUnchangedStartDoesNotRetakeAnotherSessionsClockCorrection() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val first = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 40_000)
        val other = youTubeMusic("Alone", "Alan Walker", 60_000, updated = NOW - 500, item = 27)
        val second = followed(MusicMetadata("Alone", "Alan Walker"))
        other.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        assertEquals(500L, second.now().clock.positionAt(NOW))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(0L, first.now().clock.positionAt(NOW))
    }

    @Test
    fun aFollowerOpenedDuringAnAdEndLearnsALaterLateClock() {
        allow()
        val music = youTubeMusic("Charmless Man", "Blur", 30_069, updated = NOW - 30_069, item = 27)
        val song = MusicMetadata("Charmless Man", "Blur")
        followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        music.says("Charmless Man", "Blur", 214_064)
        val second = followed(song)
        collecting.first().cancel()
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 593, 27, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(NOW + 593, second.now().clock.startedAt())
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 1_093, 27)
        assertEquals(NOW + 593, second.now().clock.startedAt())
        val third = followed(song)
        assertEquals(NOW + 593, third.now().clock.startedAt())
    }

    @Test
    fun aFollowerThatHeardNeitherAdEndStillTakesTheSongsOwnStart() {
        allow()
        // Issue #1291: paused just in, it's followed here; another screen alone hears two ads end before the song.
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26, state = PlaybackState.STATE_PAUSED)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PAUSED, NOW, 26, 300))
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        assertEquals(PlaybackClock(300, NOW, playing = false), seen.now().clock)
        val here = followers(music)
        followed(MusicMetadata("Alone", "Alan Walker"))
        val elsewhere = followers(music).filter { it !in here }
        fun heardElsewhere(at: Long, position: Long = 0) {
            val state = recorded(PlaybackState.STATE_PLAYING, at, 26, position)
            shadowOf(music).setPlaybackState(state)
            elsewhere.forEach { it.onPlaybackStateChanged(state) }
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun saidElsewhere(lengthMs: Long) {
            val metadata = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Faded")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Alan Walker").putString(MediaMetadata.METADATA_KEY_ALBUM, "")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs).build()
            shadowOf(music).setMetadata(metadata)
            elsewhere.forEach { it.onMetadataChanged(metadata) }
            shadowOf(Looper.getMainLooper()).idle()
        }
        heardElsewhere(NOW + 1_000, position = 300)
        // The first ad ends: at its start again, the next one's length, then its own start half a second on.
        heardElsewhere(NOW + 20_700)
        saidElsewhere(40_000)
        heardElsewhere(NOW + 21_200)
        // The second ends into the song the same way.
        heardElsewhere(NOW + 61_200)
        saidElsewhere(200_000)
        heardElsewhere(NOW + 61_700)
        assertTrue(seen.now().clock == PlaybackClock(300, NOW, playing = false))
        // Then this screen hears it play: from the song's start, not from where it was paused, as it would if two ends
        // looked like none.
        here.forEach { it.onPlaybackStateChanged(music.playbackState) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(PlaybackClock(0, NOW + 61_700), seen.now().clock)
    }

    @Test
    fun anotherSessionsAdEndIsTakenOnlyOnceItsOwnWaitIsOver() {
        allow()
        // Issue #1291: two sessions' ads end half a second apart, so each waits till its own time is up.
        val faded = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val alone = youTubeMusic("Alone", "Alan Walker", 20_000, updated = NOW - 19_500, item = 27)
        val seen = followed(MusicMetadata("Alone", "Alan Walker"))
        faded.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        faded.says("Faded", "Alan Walker", 40_000)
        alone.isAt(PlaybackState.STATE_PLAYING, NOW + 500, 27, afterMs = 500)
        alone.says("Alone", "Alan Walker", 40_000)
        assertEquals(NOW + 500, seen.now().clock.startedAt())
        // The song's own start, half a second on, that only asking tells.
        shadowOf(alone).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 27, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS - 500))
        assertEquals(NOW + 500, seen.now().clock.startedAt())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(NOW + 1_000, seen.now().clock.startedAt())
    }

    @Test
    fun makingRoomForASongKeepsTheOthersLengthsForgettable() {
        // Issue #1291: the oldest song goes to make room; a length YouTube Music alone said of another can still turn out an ad's.
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        repeat(501) { lengths.of("Song $it", "Band", 200_000, "music") }
        assertTrue(lengths.known("Song 0", "Band").isEmpty())
        lengths.forget("Song 1", "Band", 200_000, "music")
        assertTrue(lengths.known("Song 1", "Band").isEmpty())
    }

    @Test
    fun anAdThatEndsWithNoStopToLoadIsFollowedFromWhereYouTubeMusicSaysNext() {
        allow()
        // On the Samsung, 2026-11-26: a 10 s ad into a 13 s one, with no stop to load between them.
        val music = youTubeMusic("Together Forever (2022 Remaster)", "Rick Astley", 10_077, updated = 1_641_478_893, item = 3)
        val seen = followed(MusicMetadata("Together Forever (2022 Remaster)", "Rick Astley"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_641_489_105, 3, afterMs = 9_312)
        music.says("Together Forever (2022 Remaster)", "Rick Astley", 13_056, afterMs = 58)
        repeat(3) { music.isAt(PlaybackState.STATE_PLAYING, 1_641_489_639, 3, afterMs = if (it == 0) 476 else 4) }
        music.says("Together Forever (2022 Remaster)", "Rick Astley", 13_056, afterMs = 15)
        // Half a second behind the first ad's last word, that's where the second started.
        assertEquals(PlaybackClock(0, 1_641_489_639), seen.now().clock)
        assertEquals(13_056L, seen.now().durationMs)
        assertTrue(seen.filterNotNull().all { it.clock.playing && !it.ad })
        // No clock of YouTube Music's fell behind there: a song picked up later is where it says.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(PlaybackClock(0, 1_641_489_639), followed(MusicMetadata("Together Forever (2022 Remaster)", "Rick Astley")).now().clock)
    }

    @Test
    fun anAdsEndIsSeenThoughNoScreenHeardWhoSingsTheSong() {
        allow()
        // On the Samsung, 2026-11-26: a song's first play, with a 23 s ad and a 13 s one before it. YouTube Music
        // names the song with nobody singing it, then says where in its queue it is.
        val title = "Mr. Brightside (Official Music Video)"
        val music = youTubeMusic(title, "", 23_219, updated = 1_643_550_344, item = -1)
        followed(MusicMetadata(title, "The Killers"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_643_550_716, 26, position = 193, afterMs = 372)
        // A tenth of a second on it says who sings it. No screen heard that: each started to watch again as the
        // app's sessions changed, and what's said meanwhile is lost. One that watches again asks.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(105))
        shadowOf(music).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Killers").putString(MediaMetadata.METADATA_KEY_ALBUM, "")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 23_219).build())
        val seen = followed(MusicMetadata(title, "The Killers"))
        // The first ad ends into the second, with no stop to load it, which starts half a second behind.
        music.isAt(PlaybackState.STATE_PLAYING, 1_643_573_716, 26, afterMs = 22_895)
        music.says(title, "The Killers", 13_049, afterMs = 67)
        repeat(3) { music.isAt(PlaybackState.STATE_PLAYING, 1_643_574_237, 26, afterMs = if (it == 0) 460 else 1) }
        music.says(title, "The Killers", 13_049, afterMs = 35)
        assertEquals(PlaybackClock(0, 1_643_574_237), seen.now().clock)
        assertEquals(listOf(13_049L), keptLengths(title, "The Killers"))
        // The second ends into the song the same way, most of a second behind.
        music.isAt(PlaybackState.STATE_PLAYING, 1_643_587_435, 26, afterMs = 13_198)
        music.says(title, "The Killers", 227_601, afterMs = 60)
        repeat(3) { music.isAt(PlaybackState.STATE_PLAYING, 1_643_588_234, 26, afterMs = if (it == 0) 739 else 1) }
        assertEquals(PlaybackClock(0, 1_643_588_234), seen.now().clock)
        assertEquals(227_601L, seen.now().durationMs)
        assertEquals(listOf(227_601L), keptLengths(title, "The Killers"))
        // No clock of YouTube Music's fell behind at either end: a screen that follows later is where it says.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(PlaybackClock(0, 1_643_588_234), followed(MusicMetadata(title, "The Killers")).now().clock)
    }

    @Test
    fun aSeekAReplayAndTheNextSongAreNoAdsEnd() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = 1_613_451_644, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        // Moved to 1:46, it says so three times.
        repeat(3) { music.isAt(PlaybackState.STATE_PLAYING, 1_613_465_902, 26, position = 106_266, afterMs = if (it == 0) 13_259 else 2) }
        assertEquals(PlaybackClock(106_266, 1_613_465_902), seen.now().clock)
        // Played again from the start: at 0 on the same item, with nothing said of the song and no stop to load it.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_470_073, 26, afterMs = 4_326)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_470_236, 26, afterMs = 1)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_470_237, 26, afterMs = 1)
        assertEquals(PlaybackClock(0, 1_613_470_073), seen.now().clock)
        // The next song is another item, 0 long for a moment, then as long as it is.
        val next = followed(MusicMetadata("Tokyo Drift x Satisfaction", "Aviral kapasia"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_474_459, 27, afterMs = 4_232)
        music.isAt(PlaybackState.STATE_PAUSED, 1_613_474_460, 27, afterMs = 5)
        music.says("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia", 0, afterMs = 70)
        music.says("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia", 151_208, afterMs = 119)
        music.says("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia", 151_208, afterMs = 87)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_474_738, 27, afterMs = 711)
        assertEquals(PlaybackClock(0, 1_613_474_738), next.now().clock)
        assertEquals(151_208L, next.now().durationMs)
        assertTrue((seen + next).filterNotNull().none { it.ad })
        assertEquals(listOf(212_532L), keptLengths("Faded", "Alan Walker"))
        assertEquals(listOf(151_208L), keptLengths("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia"))
    }

    @Test
    fun aSongSaidNoLengthForAMomentIsNoAdsEnd() {
        allow()
        // Opened again on the song it was left on, YouTube Music says it's 0 long, then as long as it was.
        val music = youTubeMusic("Perfect", "Ed Sheeran", 281_890, updated = 1_613_420_402, item = -1, state = PlaybackState.STATE_PAUSED)
        val seen = followed(MusicMetadata("Perfect", "Ed Sheeran"))
        music.says("Perfect", "Ed Sheeran", 0, afterMs = 45)
        music.says("Perfect", "Ed Sheeran", 281_890, afterMs = 200)
        assertFalse(seen.now().ad)
        assertEquals(listOf(281_890L), keptLengths("Perfect", "Ed Sheeran"))
    }

    @Test
    fun onlyAnotherLengthForTheSameItemOfYouTubeMusicIsAnAdsEnd() {
        allow()
        // An ad's end shows in a stop to load right after it: an ad's wait then, and a stop of the song's own otherwise.
        // A second longer or shorter, it's the same song still.
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = 1_613_451_644, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_471_644, 26)
        music.says("Faded", "Alan Walker", 20_000 + SteadyLengths.SAME_MS)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_471_700, 26)
        assertFalse(seen.now().clock.playing)
        assertFalse(seen.now().ad)
        // At the next end, the larger length change and restart are an ad transition.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_471_750, 26)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_493_250, 26)
        music.says("Faded", "Alan Walker", 20_001 + 2 * SteadyLengths.SAME_MS)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_493_250, 26)
        assertFalse(seen.now().ad)
        // Another item by the same name, as another take of the song queued after it, is the next song.
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_493_300, 27, afterMs = AD_END_MS)
        music.says("Faded", "Alan Walker", 212_532)
        assertFalse(seen.now().ad)
        // And said by another singer, or by another name, it's another song.
        val sung = followed(MusicMetadata("Faded", "Alan Walker & Iselin Solheim"))
        music.says("Faded", "Alan Walker & Iselin Solheim", 180_000)
        assertFalse(sung.now().ad)
        val alone = followed(MusicMetadata("Alone", "Alan Walker & Iselin Solheim"))
        music.says("Alone", "Alan Walker & Iselin Solheim", 160_000)
        assertFalse(alone.now().ad)
        // A change while the new item's still loading isn't an ad.
        music.says("Alone", "Alan Walker & Iselin Solheim", 200_000)
        assertFalse(alone.now().ad)
        // Another app's ads never play under a song's name: a new length there is the song's own.
        val other = player("com.spotify.music", "Spotify", "Bizarre Love Triangle", "New Order", album = "Substance", duration = 120_000)
        shadowOf(other).setPlaybackState(recorded(PlaybackState.STATE_BUFFERING, 1_613_451_900, 7, 0))
        shadowOf(sessions).addController(other)
        val triangle = followed(MusicMetadata("Bizarre Love Triangle", "New Order"))
        shadowOf(other).executeOnMetadataChanged(MediaMetadata.Builder(other.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 262_000).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(triangle.now().ad)
        assertEquals(listOf(120_000L, 262_000L), keptLengths("Bizarre Love Triangle", "New Order"))
    }

    @Test
    fun anotherLengthSaidPartwayThroughASongIsNoAdsEnd() {
        allow()
        // Not from a recording: a song that goes on as another take of itself where it was, as its video, which is longer.
        // An ad's end is said back at its start, under 0.1 s into what plays next.
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = NOW - AD_END_MS, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.says("Faded", "Alan Walker", 233_000)
        assertEquals(PlaybackClock(0, NOW - AD_END_MS), seen.now().clock)
        // So neither length is taken for an ad's, and a stop to load is the song's own, where it is.
        assertEquals(listOf(212_532L, 233_000L), keptLengths("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_BUFFERING, NOW, 26, position = AD_END_MS)
        assertEquals(PlaybackClock(AD_END_MS, NOW, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        // Paused, it's where it said it is, however long ago.
        music.isAt(PlaybackState.STATE_PAUSED, NOW - 60_000, 26, position = AD_END_MS)
        music.says("Faded", "Alan Walker", 212_532)
        assertEquals(PlaybackClock(AD_END_MS, NOW - 60_000, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        // Nor can an end be told with nothing said of where it is.
        shadowOf(music).setPlaybackState(null)
        music.says("Faded", "Alan Walker", 233_000)
        assertEquals(listOf(212_532L, 233_000L), keptLengths("Faded", "Alan Walker"))
        // Even nearer the start, a paused song is still paused where it says.
        music.isAt(PlaybackState.STATE_PAUSED, NOW - 60_000, 26, position = AD_END_MS - 1)
        music.says("Faded", "Alan Walker", 212_532)
        assertEquals(PlaybackClock(AD_END_MS - 1, NOW - 60_000, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(listOf(212_532L, 233_000L), keptLengths("Faded", "Alan Walker"))
    }

    @Test
    fun uptownFunkStarts224MsAfterItsAdsLastWord() {
        allow()
        val music = youTubeMusic("Uptown Funk", "Mark Ronson", 27_093, updated = 1_649_556_524, item = 201)
        val seen = followed(MusicMetadata("Uptown Funk", "Mark Ronson"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_649_583_843, 201)
        music.says("Uptown Funk", "Mark Ronson", 270_442, afterMs = 84)
        music.isAt(PlaybackState.STATE_PLAYING, 1_649_584_067, 201, afterMs = 140)
        assertEquals(1_649_584_067, seen.now().clock.startedAt())
    }

    @Test
    fun helloStarts202MsAfterItsAdsLastWord() {
        allow()
        val music = youTubeMusic("Hello", "Adele", 111_316, updated = 1_649_923_391, item = 226)
        val seen = followed(MusicMetadata("Hello", "Adele"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_650_034_899, 226)
        music.says("Hello", "Adele", 366_898, afterMs = 66)
        music.isAt(PlaybackState.STATE_PLAYING, 1_650_035_101, 226, afterMs = 136)
        assertEquals(1_650_035_101, seen.now().clock.startedAt())
    }

    @Test
    fun aSeekAcrossAPodcastAdWaitsForTheActualResume() = seekAcrossMidroll(Midroll.CAPTURE)

    @Test
    fun aSeekAcrossAPodcastAdStillResumesAfterAProjectedClockUpdate() = seekAcrossMidroll(Midroll.PROJECTED)

    @Test
    fun aSeekAcrossAPodcastAdStillResumesWhenTheLengthArrivesFirst() = seekAcrossMidroll(Midroll.LENGTH_FIRST)

    @Test
    fun aProjectedResumeWithoutBufferingUsesTheSecondClock() = seekAcrossMidroll(Midroll.LATE_READ)

    @Test
    fun roundingTheEpisodeLengthDoesNotCancelTheRestart() = seekAcrossMidroll(Midroll.ROUNDED)

    @Test
    fun aMidrollStallCanOmitTheEpisodeQueueId() = seekAcrossMidroll(Midroll.UNKNOWN_STALL)

    @Test
    fun aStallAtTheEndOfTheAdKeepsTheCompletedClock() = seekAcrossMidroll(Midroll.AD_STALL)

    @Test
    fun theEpisodeLengthCanArriveWhileStalledAtTheCompletedAd() = seekAcrossMidroll(Midroll.STALLED_LENGTH)

    private enum class Midroll { CAPTURE, PROJECTED, LENGTH_FIRST, LATE_READ, ROUNDED, UNKNOWN_STALL, AD_STALL, STALLED_LENGTH }

    private fun seekAcrossMidroll(order: Midroll) {
        val lengthFirst = order == Midroll.LENGTH_FIRST || order == Midroll.STALLED_LENGTH
        allow()
        // Samsung, YouTube Music 9.50.51. The player gives the target while it still says the
        // ad's length. It then buffers there and repeats the target 527 ms after the first report.
        val title = "Long episode"
        val artist = "Episode series"
        val music = youTubeMusic(title, artist, 13_201_380, updated = 3_668_017_753, item = 101)
        // Metadata can report the episode while the getter still holds the original
        // ad clock. Advance elapsed time with the test looper just as on the phone.
        val base = 3_668_017_753L - android.os.SystemClock.elapsedRealtime()
        val source = MediaSessionPlayback(app, now = { base + android.os.SystemClock.elapsedRealtime() }, modes = modes)
        val seen = followed(MusicMetadata(title, artist), source)
        assertEquals(13_201_380L, seen.now().durationMs)
        music.says(title, artist, 13_201_000, afterMs = 156_631)
        music.says(title, artist, 41_258, afterMs = 70)
        music.isAt(PlaybackState.STATE_PLAYING, 3_668_174_608, 101, afterMs = 154)
        music.says(title, artist, 41_258, afterMs = 32)
        assertTrue(seen.now().ad)
        if (order == Midroll.LENGTH_FIRST) music.says(title, artist, 13_201_380, afterMs = 41_226)
        if (order == Midroll.AD_STALL || order == Midroll.STALLED_LENGTH) {
            music.isAt(PlaybackState.STATE_BUFFERING, 3_668_215_866, 101, position = 41_258, afterMs = 41_226)
        }
        if (order == Midroll.STALLED_LENGTH) {
            music.says(title, artist, 13_201_380, afterMs = 18)
            assertEquals(0L, seen.now().clock.positionMs)
            assertTrue(seen.now().ad)
        }
        val delay = when (order) {
            Midroll.AD_STALL, Midroll.LENGTH_FIRST -> 81L
            Midroll.STALLED_LENGTH -> 63L
            else -> 41_307L
        }
        music.isAt(PlaybackState.STATE_PLAYING, 3_668_215_947, 101, position = 1_761_991, afterMs = delay)
        if (!lengthFirst) music.says(title, artist, 13_201_380, afterMs = 18)
        if (order == Midroll.PROJECTED) music.isAt(PlaybackState.STATE_PLAYING, 3_668_215_998, 101, position = 1_762_042, afterMs = 33)
        if (order == Midroll.ROUNDED) music.says(title, artist, 13_201_000, afterMs = 33)
        val projectedMs = if (order == Midroll.LATE_READ) 51L else 0L
        if (order == Midroll.LATE_READ) {
            music.isAt(PlaybackState.STATE_PLAYING, 3_668_216_525, 101, position = 1_762_042, afterMs = 560)
        } else {
            val wait = when (order) {
                Midroll.PROJECTED, Midroll.ROUNDED -> 475L
                Midroll.LENGTH_FIRST, Midroll.STALLED_LENGTH -> 526L
                else -> 508L
            }
            val queue = if (order == Midroll.UNKNOWN_STALL) MediaSession.QueueItem.UNKNOWN_ID.toLong() else 101L
            music.isAt(PlaybackState.STATE_BUFFERING, 3_668_216_473, queue, position = 1_761_991, afterMs = wait)
            assertTrue(seen.now().ad)
            assertEquals(0L, seen.now().clock.positionMs)
            music.isAt(PlaybackState.STATE_PLAYING, 3_668_216_474, 101, position = 1_761_991, afterMs = 1)
        }
        music.says(title, artist, 13_201_380, afterMs = 25)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(1_761_991 + projectedMs, 3_668_216_474 + projectedMs), seen.now().clock)
        assertEquals(listOf(13_201_380L), keptLengths(title, artist))
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aBufferedEpisodeTargetWaitsForTheSecondPlayingOrigin() = afterCompletedAd(LeadIn.BUFFERING)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aSecondStallAtTheEpisodeTargetKeepsTheActualResume() = afterCompletedAd(LeadIn.BUFFERING, stallAgain = true)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aProvisionalZeroBeforeTheEpisodeTargetDoesNotKeepTheClockAhead() = afterCompletedAd(LeadIn.ZERO)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aBufferedEpisodeTargetCanPrecedeAProvisionalZero() = afterCompletedAd(LeadIn.BUFFERING_THEN_ZERO)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterPlayingPastTheBufferedTargetKeepsBothLengths() = afterCompletedAd(LeadIn.BUFFERING, rewind = true)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterRepeatedBufferingKeepsBothLengths() = rewindAfterBuffering(50_000, 50_000)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterBufferingAtZeroKeepsBothLengths() = rewindAfterBuffering(0, 0, metadataFirst = false)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterBufferingAtTheOldAdEndKeepsBothLengths() = rewindAfterBuffering(30_000, 30_000)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterThePlayerBuffersAtTheTargetThenZeroKeepsBothLengths() = rewindAfterBuffering(50_000, 0)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterTheTargetAndAStaleAdPositionKeepsBothLengths() =
        rewindAfterBuffering(50_000, 30_000, metadataFirst = false)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterAnOldZeroArrivesLateKeepsBothLengths() = rewindAfterBuffering(30_000, 30_000, lateZero = true)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aLateZeroBeforeTheEpisodeDurationCannotEraseARecording() =
        rewindAfterBuffering(30_000, 30_000, metadataFirst = false, lateZero = true)

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aRewindAfterAProvisionalPlayingZeroKeepsBothLengths() = rewindAfterBuffering(50_000, 0, playing = true)

    private fun rewindAfterBuffering(
        first: Long,
        last: Long,
        metadataFirst: Boolean = true,
        lateZero: Boolean = false,
        playing: Boolean = false,
    ) {
        allow()
        val title = "Episode after two stalls"
        val artist = "Series"
        val episode = MusicMetadata(title, artist)
        AnsweredByNow.phone = 10_000
        val music = youTubeMusic(title, artist, 30_000, updated = 10_000, item = 101)
        val source = playbackOn { AnsweredByNow.phone }
        val seen = followed(episode, source)
        AnsweredByNow.phone = 40_500
        music.isAt(PlaybackState.STATE_BUFFERING, 40_500, 101, position = 30_000, afterMs = 30_500)
        if (metadataFirst) {
            AnsweredByNow.phone = 40_510
            music.says(title, artist, 240_000, afterMs = 10)
        }
        AnsweredByNow.phone = 40_550
        music.isAt(PlaybackState.STATE_BUFFERING, 40_550, 101, position = first, afterMs = if (metadataFirst) 40 else 50)
        AnsweredByNow.phone = 41_590
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_BUFFERING
        music.isAt(state, 41_590, 101, position = last, afterMs = 1_040)
        if (lateZero) {
            AnsweredByNow.phone = 41_595
            music.isAt(PlaybackState.STATE_BUFFERING, 40_550, 101, position = 0, afterMs = 5)
        }
        AnsweredByNow.phone = 41_600
        music.isAt(PlaybackState.STATE_PLAYING, 41_600, 101, position = 50_000, afterMs = if (lateZero) 5 else 10)
        if (!metadataFirst) {
            AnsweredByNow.phone = 41_610
            music.says(title, artist, 240_000, afterMs = 10)
        }
        source.seekTo(episode, 49_000)
        AnsweredByNow.phone = 41_900
        music.isAt(PlaybackState.STATE_PLAYING, 41_900, 101, position = 49_000, afterMs = if (metadataFirst) 300 else 290)
        assertEquals(49_000L, seen.now().clock.positionAt(41_900))
        assertEquals(listOf(30_000L, 240_000L), keptLengths(title, artist))
    }

    private inner class EpisodeAfterAd(initialSpeed: Float) {
        init {
            allow()
        }

        val title = "Playback speed after buffering"
        val artist = "Series"
        var now = 10_000L
        val music = youTubeMusic(title, artist, 30_000, updated = now, item = 101)
        val source = playbackOn { now }
        val episode = MusicMetadata(title, artist)
        val seen = followed(episode, source)

        fun report(at: Long, position: Long, speed: Float, state: Int = PlaybackState.STATE_PLAYING) {
            val elapsed = at - now
            now = at
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(elapsed))
            val reading = PlaybackState.Builder(recorded(state, at, 101, position)).setState(state, position, speed, at).build()
            shadowOf(music).executeOnPlaybackStateChanged(reading)
            shadowOf(Looper.getMainLooper()).idle()
        }

        init {
            report(40_000, 50_000, initialSpeed)
            music.says(title, artist, 240_000)
        }

        fun doubleSpeedAfterBriefStall() {
            report(40_100, 50_100, 1f, PlaybackState.STATE_BUFFERING)
            report(40_110, 50_100, 2f)
        }
    }

    @Test
    fun aShortStallBeforeDoubleSpeedStillFollowsTheActualEpisodeStart() = with(EpisodeAfterAd(1f)) {
        doubleSpeedAfterBriefStall()
        report(40_710, 51_300, 2f)
        report(41_010, 51_300, 2f)
        assertEquals(51_300L, seen.now().clock.positionAt(now))
        assertEquals(listOf(240_000L), keptLengths(title, artist))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aRewindRequestedByCrosstuneCannotConfirmAnAdRestart() = with(EpisodeAfterAd(1f)) {
        doubleSpeedAfterBriefStall()
        report(41_310, 52_500, 2f)
        source.seekTo(episode, 51_500)
        assertEquals(listOf("seekTo 51500"), asked())
        report(41_320, 51_500, 2f)
        assertEquals(51_500L, seen.now().clock.positionAt(now))
        assertEquals(listOf(30_000L, 240_000L), keptLengths(title, artist))

        // A later ad in this session still needs its own restart check.
        music.says(title, artist, 20_000)
        report(42_000, 0, 1f)
        assertTrue(seen.now().ad)
        assertEquals(listOf(30_000L, 240_000L), keptLengths(title, artist))
        report(62_000, 60_000, 1f)
        music.says(title, artist, 240_000)
        report(62_300, 60_000, 1f)
        assertFalse(seen.now().ad)
        assertEquals(60_000L, seen.now().clock.positionAt(now))
        assertEquals(listOf(30_000L, 240_000L), keptLengths(title, artist))
    }

    @Test
    fun aSlowdownAfterConfirmedBufferingStillDropsTheAdLength() = with(EpisodeAfterAd(2f)) {
        report(40_100, 50_200, 1f, PlaybackState.STATE_BUFFERING)
        report(40_200, 50_200, 1f, PlaybackState.STATE_BUFFERING)
        report(40_300, 50_375, 1f)
        assertEquals(listOf(240_000L), keptLengths(title, artist))
        assertEquals(50_375L, seen.now().clock.positionAt(now))
    }

    @Test
    fun aRoundedGetterBeforeAShortStallKeepsBothRecordings() = with(EpisodeAfterAd(1.5f)) {
        report(40_099, 50_148, 1.5f)
        report(40_200, 50_300, 1f, PlaybackState.STATE_BUFFERING)
        report(40_560, 50_850, 2f)
        assertEquals(listOf(30_000L, 240_000L), keptLengths(title, artist))
        report(40_860, 50_850, 2f)
        assertEquals(listOf(240_000L), keptLengths(title, artist))
        assertEquals(50_850L, seen.now().clock.positionAt(now))
    }

    private enum class LeadIn { BUFFERING, ZERO, BUFFERING_THEN_ZERO }

    private fun afterCompletedAd(leadIn: LeadIn, stallAgain: Boolean = false, rewind: Boolean = false) {
        allow()
        val title = "Episode after loading"
        val artist = "Series"
        AnsweredByNow.phone = 10_000
        val music = youTubeMusic(title, artist, 30_000, updated = 10_000, item = 101)
        val seen = followed(MusicMetadata(title, artist), playbackOn { AnsweredByNow.phone })
        AnsweredByNow.phone = 40_500
        music.isAt(PlaybackState.STATE_BUFFERING, 40_500, 101, position = 30_000, afterMs = 30_500)
        AnsweredByNow.phone = 40_510
        music.says(title, artist, 240_000, afterMs = 10)
        if (leadIn != LeadIn.ZERO) {
            val at = if (leadIn == LeadIn.BUFFERING) 41_500L else 41_400L
            AnsweredByNow.phone = at
            music.isAt(PlaybackState.STATE_BUFFERING, at, 101, position = 40_000, afterMs = at - 40_510)
        }
        if (leadIn != LeadIn.BUFFERING) {
            AnsweredByNow.phone = 41_500
            music.isAt(PlaybackState.STATE_PLAYING, 41_500, 101, afterMs = if (leadIn == LeadIn.ZERO) 990 else 100)
        }
        AnsweredByNow.phone = 41_600
        music.isAt(PlaybackState.STATE_PLAYING, 41_600, 101, position = if (rewind) 50_000 else 40_000, afterMs = 100)
        if (stallAgain) {
            AnsweredByNow.phone = 41_899
            music.isAt(PlaybackState.STATE_BUFFERING, 41_899, 101, position = 40_000, afterMs = 299)
        }
        AnsweredByNow.phone = 41_900
        val position = if (rewind) 45_000L else 40_000L
        music.isAt(PlaybackState.STATE_PLAYING, 41_900, 101, position = position, afterMs = if (stallAgain) 1 else 300)
        assertEquals(position, seen.now().clock.positionAt(41_900))
        assertEquals(if (rewind) listOf(30_000L, 240_000L) else listOf(240_000L), keptLengths(title, artist))
    }

    @Test
    fun aRepeatedAdCanReportARoundedLengthBeforeItsSavedLength() {
        allow()
        val title = "Repeat"
        val artist = "Performer"
        val music = youTubeMusic(title, artist, 30_258, updated = NOW, item = 26)
        val seen = followed(MusicMetadata(title, artist))
        for (queue in listOf(26L, 27L)) {
            val start = if (queue == 26L) NOW else NOW + 40_000
            if (queue == 27L) {
                music.isAt(PlaybackState.STATE_PLAYING, start, queue, afterMs = 9_242)
                music.says(title, artist, 30_000)
                music.says(title, artist, 30_258, afterMs = 10)
            }
            music.isAt(PlaybackState.STATE_PLAYING, start + 30_258, queue, afterMs = if (queue == 26L) 30_258 else 30_248)
            music.says(title, artist, 120_000, afterMs = 10)
            music.isAt(PlaybackState.STATE_PLAYING, start + 30_758, queue, afterMs = 490)
            assertEquals(PlaybackClock(0, start + 30_758), seen.now().clock)
            assertEquals("queue $queue", listOf(120_000L), keptLengths(title, artist))
        }
    }

    @Test
    fun aSkippedAdCanGiveTheSongLengthWhilePaused() = skippedAd(batched = false)

    @Test
    fun aSkippedAdsPauseAndSongLengthCanBeReadTogether() = skippedAd(batched = true)

    private fun skippedAd(batched: Boolean) {
        allow()
        // Samsung, Issue #1289. Skip ad paused the ad, changed the length while paused,
        // then played the song from zero. Both starts have the very same timestamp.
        val song = MusicMetadata("Single song", "Performer")
        val music = youTubeMusic("Single song", "Performer", 42_730, updated = 3_668_476_985, item = 202)
        val seen = followed(song)
        if (batched) {
            // Both callbacks read the same current pair when the main thread catches up.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(11_693))
            shadowOf(music).executeOnPlaybackStateChanged(recorded(PlaybackState.STATE_PAUSED, 3_668_488_653, 202, 11_728))
            shadowOf(music).executeOnMetadataChanged(MediaMetadata.Builder(music.metadata)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 265_311).build())
            shadowOf(Looper.getMainLooper()).idle()
        } else {
            music.isAt(PlaybackState.STATE_PAUSED, 3_668_488_653, 202, 11_728, afterMs = 11_668)
            music.says("Single song", "Performer", 265_311, afterMs = 25)
        }
        assertFalse(seen.now().clock.playing)
        assertEquals(listOf(42_730L, 265_311L), keptLengths("Single song", "Performer"))
        music.isAt(PlaybackState.STATE_PLAYING, 3_668_488_755, 202, afterMs = 77)
        music.isAt(PlaybackState.STATE_PLAYING, 3_668_488_755, 202, afterMs = 1)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(0, 3_668_488_755), seen.now().clock)
        assertEquals(listOf(265_311L), keptLengths("Single song", "Performer"))
    }

    @Test
    fun anEpisodeGoesOnFromWhereItWasAfterAnAdInItsMiddle() {
        allow()
        // Recorded on the Samsung (Issue #1289): free YouTube Music names a podcast's episode with no artist, and plays an ad
        // 104,160 ms into it, under its name. How the ad ends wasn't recorded: here it ends as a song's ad does, and the
        // episode goes on from where it was.
        val episode = "GTA 6, Crime, Jewel Heists, Prison, Corrupt Cops, Mafia, Miami & Money | Lex Fridman Podcast #505"
        val music = youTubeMusic(episode, "", 12_074_051, updated = PLAYED_AT, item = 451)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch {
            playback.follow(MusicMetadata(episode, "", unnamed = true), MusicService.YOUTUBE_MUSIC.packageName).collect { seen += it }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(12_074_051L, seen.now().durationMs)
        val paused = PLAYED_AT + 104_160
        music.isAt(PlaybackState.STATE_PAUSED, paused, 451, position = 104_160, afterMs = 100)
        music.says(episode, "", 12_074_000)
        music.isAt(PlaybackState.STATE_PAUSED, paused + 50, 451)
        music.says(episode, "", 28_501)
        music.isAt(PlaybackState.STATE_PLAYING, paused + 100, 451)
        assertTrue(seen.now().ad)
        assertEquals(12_074_051L, seen.now().durationMs)
        music.says(episode, "", 12_074_000, afterMs = 28_501)
        music.isAt(PlaybackState.STATE_PLAYING, paused + 28_700, 451, position = 104_160, afterMs = 100)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(104_160, paused + 28_700), seen.now().clock)
        // The ad's length is never kept as the episode's.
        assertEquals(listOf(12_074_051L), keptLengths(episode, ""))
    }

    @Test
    fun aFirstKnownLengthDoesNotTurnBufferingIntoAnAd() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 0, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 100, 26, position = 123, afterMs = 100)
        assertFalse(seen.now().ad)
        assertEquals(123L, seen.now().clock.positionMs)
    }

    @Test
    fun aMissingLengthDoesNotTurnBufferingIntoAnAd() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.says("Faded", "Alan Walker", 0)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 100, 26, position = 123, afterMs = 100)
        assertFalse(seen.now().ad)
        assertEquals(123L, seen.now().clock.positionMs)
    }

    @Test
    fun aLengthExactlyAtTheSameLengthBoundaryIsNotAnAdEnd() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 20_000 + SteadyLengths.SAME_MS)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 100, 26, position = 123, afterMs = 100)
        assertFalse(seen.now().ad)
        assertEquals(123L, seen.now().clock.positionMs)
    }

    // Two ad ends on an emulator (Issue #1477), as each follow heard them: the song's start, then its length, then a screen
    // that starts to follow again. Asked where it is, the phone answers by that start.
    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowStartedAgainAsALongAdEndsStartsWhereItsSongDid() =
        assertEquals(668_185L, adEndFollowedAgain(93_158, 668_185, 668_188, 668_369, 264_591, 668_737).clock.startedAt())

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowStartedAgainAsAShortAdEndsStartsWhereItsSongDid() =
        assertEquals(370_296L, adEndFollowedAgain(10_054, 370_296, 370_308, 370_464, 30_080, 370_688).clock.startedAt())

    // The same, if YouTube Music says its song starts again as no follow listens, as the Samsung heard after each ad end.
    // Each first clock says where the emulator's follow had it, to the millisecond, when it read it.
    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowStartedAgainAsALongAdEndsStartsWhereTheAppSaysThoughNoFollowHeardIt() =
        assertEquals(86L, adEndFollowedAgain(93_158, 668_185, 668_188, 668_369, 264_591, 668_737, unheard = 668_652).clock.positionAt(668_738))

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowStartedAgainAsAShortAdEndsStartsWhereTheAppSaysThoughNoFollowHeardIt() =
        assertEquals(179L, adEndFollowedAgain(10_054, 370_296, 370_308, 370_464, 30_080, 370_688, unheard = 370_510).clock.positionAt(370_689))

    // An emulator's sound after each ad end came nearer its second start than its first, in 8 of 8 (Issue #1477), as the
    // Samsung's did. A follow that hears both, the second 84 to 751 ms after the first, starts where the second says.
    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowThatHearsBothStartsAsAnAdEndsTakesTheSecond() =
        assertEquals(668_652L, adEndHeardThrough(93_158, 668_185, 668_188, 668_369, 264_591, second = 668_652).clock.startedAt())

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aFollowThatHearsASecondStartSoonAfterTheFirstTakesIt() =
        assertEquals(370_380L, adEndHeardThrough(10_054, 370_296, 370_300, 370_310, 30_080, second = 370_380).clock.startedAt())

    @Test
    fun aStateHeardLongAfterItWasSaidStartsWhereItSays() {
        allow()
        // Asked where it is, this phone answers with what the app said, its time and all, as Robolectric's does. Its
        // clock reads 359879: said at 359407, 1 s in, the state is heard 472 ms later.
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = 300_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"), playbackOn { 359_879 })
        music.isAt(PlaybackState.STATE_PLAYING, 359_407, 26, position = 1_000)
        assertEquals(359_407L - 1_000, seen.now().clock.startedAt())
    }

    /** Media sessions read as [playback] reads them, on a phone whose clock reads [now]. */
    private fun playbackOn(now: () -> Long) = MediaSessionPlayback(app, now = now, waker = { woken += it; wakes }, startMs = 200, playsOnMs = 200,
        modes = modes, queueOf = { queues[it.packageName] }, clockLog = PracticeClockLog(true), radioNotices = radioNotices)

    /**
     * Free YouTube Music's [ad] ending into its song on an emulator, all on its clock, with a follow that hears it all:
     * the song's start at [start], heard at [heard]; its [length] at [lengthAt]; and its start again at [second].
     */
    private fun adEndHeardThrough(ad: Long, start: Long, heard: Long, lengthAt: Long, length: Long, second: Long): Following {
        allow()
        AnsweredByNow.phone = start - ad
        val music = youTubeMusic("Faded", "Alan Walker", ad, updated = start - ad, item = 58)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"), playbackOn { AnsweredByNow.phone })
        AnsweredByNow.phone = heard - 1
        music.isAt(PlaybackState.STATE_PLAYING, start, 58, afterMs = ad)
        AnsweredByNow.phone = lengthAt - 1
        music.says("Faded", "Alan Walker", length, afterMs = lengthAt - heard)
        assertEquals(start, seen.now().clock.startedAt())
        AnsweredByNow.phone = second
        music.isAt(PlaybackState.STATE_PLAYING, second, 58, afterMs = second - lengthAt)
        return seen.now()
    }

    /**
     * Free YouTube Music's [ad] ending into its song, which it says starts at [start], heard at [heard], with the
     * song's [length] heard at [lengthAt], and on an emulator, all on its clock. Every follow ends as the length
     * changes; one starts again, asked where the song is at [askedAt]. [unheard] is a start it says meanwhile that
     * no follow hears.
     */
    private fun adEndFollowedAgain(ad: Long, start: Long, heard: Long, lengthAt: Long, length: Long, askedAt: Long, unheard: Long? = null): Following {
        allow()
        AnsweredByNow.phone = start - ad
        val music = youTubeMusic("Faded", "Alan Walker", ad, updated = start - ad, item = 58)
        val song = MusicMetadata("Faded", "Alan Walker")
        followed(song)
        AnsweredByNow.phone = heard - 1
        music.isAt(PlaybackState.STATE_PLAYING, start, 58, afterMs = ad)
        AnsweredByNow.phone = lengthAt - 1
        music.says("Faded", "Alan Walker", length, afterMs = lengthAt - heard)
        collecting.forEach { it.cancel() }
        collecting.clear()
        if (unheard != null) shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, unheard, 58, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(askedAt - lengthAt))
        AnsweredByNow.phone = askedAt
        return followed(song).now()
    }

    @Test
    fun threeAdEndsEachRestartTheFollowedClock() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        var at = NOW
        repeat(3) { index ->
            at += 20_000L + index * 20_000L
            music.isAt(PlaybackState.STATE_PLAYING, at, 26)
            music.says("Faded", "Alan Walker", 40_000L + index * 20_000L)
            music.isAt(PlaybackState.STATE_PLAYING, at + 500, 26)
            assertEquals(at + 500, seen.now().clock.startedAt())
            at += 500
        }
    }

    @Test
    fun threeAdEndsEachToldAllAtOnceRestartTheFollowedClock() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        fun isAt(updated: Long, item: Long) {
            val state = recorded(PlaybackState.STATE_PLAYING, updated, item, 0)
            shadowOf(music).setPlaybackState(state)
            shadowOf(music).executeOnPlaybackStateChanged(state)
        }
        var at = NOW
        repeat(3) { index ->
            at += 20_000L + index * 20_000L
            // As the ad ends, YouTube Music says where it is, the song's length, where it is in no item of its queue,
            // then where it is in the song's item, all at once: told in one turn of the main thread, they're read on
            // the next, so what's queued is set before the length is read, not after, as when each was read as told.
            isAt(at, 26)
            val next = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 40_000L + index * 20_000L).build()
            shadowOf(music).setMetadata(next)
            shadowOf(music).executeOnMetadataChanged(next)
            isAt(at + 250, MediaSession.QueueItem.UNKNOWN_ID.toLong())
            isAt(at + 500, 26)
            shadowOf(Looper.getMainLooper()).idle()
            // The song starts again where its last word puts it, as when each is told apart with no unknown item between.
            assertEquals(at + 500, seen.now().clock.startedAt())
            at += 500
        }
    }

    @Test
    fun threeAdEndsRetimingAFollowerThatMissesEachLength() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val song = MusicMetadata("Faded", "Alan Walker")
        val first = followed(song)
        val firstCallbacks = shadowOf(music).callbacks.toSet()
        followed(song)
        val secondCallbacks = shadowOf(music).callbacks.filterNot { it in firstCallbacks }
        var at = NOW
        repeat(3) { index ->
            at += 20_000L + index * 20_000L
            val before = recorded(PlaybackState.STATE_PLAYING, at, 26, 0)
            shadowOf(music).setPlaybackState(before)
            shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(before) }
            shadowOf(Looper.getMainLooper()).idle()
            val next = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 40_000L + index * 20_000L).build()
            shadowOf(music).setMetadata(next)
            secondCallbacks.forEach { it.onMetadataChanged(next) }
            shadowOf(Looper.getMainLooper()).idle()
            val playing = recorded(PlaybackState.STATE_PLAYING, at + 500, 26, 0)
            shadowOf(music).setPlaybackState(playing)
            shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(playing) }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(at + 500, first.now().clock.startedAt())
            at += 500
        }
    }

    @Test
    fun twoAdEndsRetimingAFollowerThatMissesTheFirstRestart() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val song = MusicMetadata("Faded", "Alan Walker")
        val first = followed(song)
        val firstCallbacks = followers(music).toSet()
        followed(song)
        val secondCallbacks = followers(music).filterNot { it in firstCallbacks }
        var at = NOW
        repeat(2) { index ->
            at += 20_000L + index * 20_000L
            val provisional = recorded(PlaybackState.STATE_PLAYING, at, 26, 0)
            shadowOf(music).setPlaybackState(provisional)
            // The first follower misses the first transition entirely, then hears the second for the same title.
            secondCallbacks.forEach { it.onPlaybackStateChanged(provisional) }
            shadowOf(Looper.getMainLooper()).idle()
            val next = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 40_000L + index * 20_000L).build()
            shadowOf(music).setMetadata(next)
            secondCallbacks.forEach { it.onMetadataChanged(next) }
            shadowOf(Looper.getMainLooper()).idle()
            if (index == 1) firstCallbacks.forEach { it.onQueueChanged(mutableListOf()) }
            shadowOf(Looper.getMainLooper()).idle()
            at += 250
            val playing = recorded(PlaybackState.STATE_PLAYING, at, 26, 0)
            shadowOf(music).setPlaybackState(playing)
            val callbacks = if (index == 0) secondCallbacks else followers(music)
            callbacks.forEach { it.onPlaybackStateChanged(playing) }
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(at, first.now().clock.startedAt())
    }

    @Test
    fun anAdsLostRestartIsRetimedAtTheReportedSpeed() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val initial = PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW, 26, 100))
            .setState(PlaybackState.STATE_PLAYING, 0, 2f, NOW - 10_000).build()
        shadowOf(music).setPlaybackState(initial)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        val first = PlaybackState.Builder(initial).setState(PlaybackState.STATE_PLAYING, 100, 2f, NOW).build()
        shadowOf(music).executeOnPlaybackStateChanged(first)
        shadowOf(Looper.getMainLooper()).idle()
        music.says("Faded", "Alan Walker", 40_000)
        shadowOf(music).setPlaybackState(PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 26, 1_000))
            .setState(PlaybackState.STATE_PLAYING, 1_000, 2f, NOW + 1_000).build())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(1_000L, seen.now().clock.positionAt(NOW + 1_000))
    }

    /** A 10 s ad of Faded's, played at [speed] up to its end, then the song's length, [untimed] and its start, as the getter says it. */
    private fun anAdEndsInto(speed: Float = 1f, untimed: PlaybackState? = null, start: PlaybackState): MutableList<Following?> {
        val music = youTubeMusic("Faded", "Alan Walker", 10_000, updated = NOW, item = 26)
        shadowOf(music).setPlaybackState(PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW - 10_000, 26, 0))
            .setState(PlaybackState.STATE_PLAYING, 0, speed, NOW - 10_000).build())
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        shadowOf(music).executeOnPlaybackStateChanged(PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW, 26, 100))
            .setState(PlaybackState.STATE_PLAYING, 100, speed, NOW).build())
        shadowOf(Looper.getMainLooper()).idle()
        music.says("Faded", "Alan Walker", 40_000)
        untimed?.let {
            shadowOf(music).executeOnPlaybackStateChanged(it)
            shadowOf(Looper.getMainLooper()).idle()
        }
        shadowOf(music).setPlaybackState(start)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        return seen
    }

    @Test
    fun anAdSaidToPlayAtNoSpeedPlaysAtItsOwn() {
        allow()
        val start = PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 26, 1_000))
            .setState(PlaybackState.STATE_PLAYING, 1_000, 0f, NOW + 1_000).build()
        assertEquals(1_000L, anAdEndsInto(speed = 0f, start = start).now().clock.positionAt(NOW + 1_000))
    }

    @Test
    fun theStartOfAnotherQueueItemOfTheSameNameIsNoAdsEnd() {
        allow()
        // The same song next in the queue: what played before may well have been the song, so its length is kept.
        anAdEndsInto(start = recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 27, 1_000))
        assertEquals(listOf(10_000L, 40_000L), keptLengths("Faded", "Alan Walker"))
    }

    @Test
    fun aStateSaidWithNoTimeCannotShowAnAdEnded() {
        allow()
        // With no time said, where it is can't be told, so the start that comes next proves nothing either.
        val untimed = PlaybackState.Builder(recorded(PlaybackState.STATE_PLAYING, NOW, 26, 0)).setState(PlaybackState.STATE_PLAYING, 0, 1f, 0).build()
        anAdEndsInto(untimed = untimed, start = recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 26, 1_000))
        assertEquals(listOf(10_000L, 40_000L), keptLengths("Faded", "Alan Walker"))
    }

    @Test
    fun theSongsStartAfterItsAdForgetsTheAdsLength() {
        allow()
        anAdEndsInto(start = recorded(PlaybackState.STATE_PLAYING, NOW + 1_000, 26, 1_000))
        assertEquals(listOf(40_000L), keptLengths("Faded", "Alan Walker"))
    }

    @Test
    fun aRestartAfterAnAdDoesNotUseTheAdsLastPosition() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 21_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26, position = 1_000)
        music.says("Faded", "Alan Walker", 40_000)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 500, 26, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(0L, seen.now().clock.positionAt(NOW + 500))
    }

    @Test
    fun aLateCallbackStillReadsTheCurrentPause() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 1_000, 26, position = 42_000)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PAUSED, NOW + 1_400, 26, 42_400))
        val old = recorded(PlaybackState.STATE_PLAYING, NOW + 700, 26, 41_700)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(old) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(PlaybackClock(42_400, NOW + 1_400, playing = false), seen.now().clock)
    }

    @Test
    fun switchingSessionsDropsTheOldAdClock() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val spotify = player("com.spotify.music", "Spotify", "Faded", "Alan Walker", state = PlaybackState.STATE_PAUSED,
            position = 42_000, at = NOW)
        shadowOf(sessions).addController(spotify)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 160, 26, afterMs = 160)
        shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 42_000, 1f, NOW + 200).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("com.spotify.music", seen.now().appPackage)
        assertEquals(PlaybackClock(42_000, NOW + 200), seen.now().clock)
    }

    @Test
    fun playingClosesTheWindowEvenWithTheBufferingTimestamp() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 160, 26, afterMs = 160)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 160, 26)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 560, 26, position = 400, afterMs = 400)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(400, NOW + 560, playing = false), seen.now().clock)
    }

    @Test
    fun aPauseAfterTheSongStartsIsNotAnAdWait() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 160, 26, afterMs = 160)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 560, 26, position = 400, afterMs = 400)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(400, NOW + 560, playing = false), seen.now().clock)
    }

    @Test
    fun anAdsLengthDoesNotEraseAnotherAppsLengthFromThisRun() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Faded", "Alan Walker", album = "", duration = 212_532)
        shadowOf(sessions).addController(spotify)
        followed(MusicMetadata("Faded", "Alan Walker"))
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = NOW, item = 26)
        followed(MusicMetadata("Faded", "Alan Walker"))
        music.says("Faded", "Alan Walker", 233_000)
        assertEquals(listOf(212_532L, 233_000L), keptLengths("Faded", "Alan Walker"))
    }

    @Test
    fun anOlderPlaybackReportCannotResetARealLengthFix() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = NOW - 1_200, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW - 1_200, 26, position = 0)
        music.says("Faded", "Alan Walker", 233_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 300, 26, 1_500))
        val old = recorded(PlaybackState.STATE_PLAYING, NOW - 1_500, 26, 0)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(old) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1_500, seen.now().clock.positionAt(NOW + 300))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS))
        assertEquals(1_500, seen.now().clock.positionAt(NOW + 300))
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 1_800, 26, 0))
        shadowOf(music).callbacks.toList().forEach { it.onQueueChanged(mutableListOf()) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(PlaybackClock(0, NOW + 1_800), seen.now().clock)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 2_000, 26, afterMs = 200)
        assertEquals(PlaybackClock(0, NOW + 1_800), seen.now().clock)
    }

    @Test
    fun anOldMetadataCallbackCannotRenewAnAdsEnd() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val song = MusicMetadata("Faded", "Alan Walker")
        followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        val oldMetadata = music.metadata
        val callbacks = shadowOf(music).callbacks.toList()
        shadowOf(music).setMetadata(MediaMetadata.Builder(oldMetadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 233_000).build())
        val seen = followed(song)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 1, 26)
        assertTrue(seen.now().ad)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        callbacks.forEach { it.onMetadataChanged(oldMetadata) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertFalse(seen.now().ad)
    }

    @Test
    fun aNewSongsMetadataDropsTheOldWindowBeforeItsQueueIdChanges() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        followed(MusicMetadata("Faded", "Alan Walker"))
        val next = followed(MusicMetadata("Alone", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        val metadata = MediaMetadata.Builder(music.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Alone")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 160_000).build()
        shadowOf(music).setMetadata(metadata)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 300, 26, position = 42_000, afterMs = 300)
        assertFalse(next.now().ad)
        assertEquals(PlaybackClock(42_000, NOW + 300, playing = false), next.now().clock)
    }

    @Test
    fun aThirdLengthNearTheFirstKeepsTheRecordingKey() {
        allow()
        val song = MusicMetadata("Faded", "Alan Walker")
        val music = youTubeMusic(song.title, song.artist, 212_532, updated = NOW, item = 26)
        followed(song)
        val pinned = checkNotNull(playback.recording(song))
        val first = pinned.recordingId
        val pinnedFollower = followed(pinned)
        music.says(song.title, song.artist, 233_000)
        music.says(song.title, song.artist, 213_000)
        assertEquals(first, checkNotNull(playback.recording(song)).recordingId)
        assertNotNull(pinnedFollower.last())
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        assertEquals(212_532L, lengths.of(song.title, song.artist, 213_000))
    }

    @Test
    fun anEarlyLengthCorrectionKeepsTheRealPauseAndBothLengths() {
        allow()
        val song = MusicMetadata("Faded", "Alan Walker")
        val music = youTubeMusic(song.title, song.artist, 212_532, updated = NOW - 250, item = 26)
        val seen = followed(song)
        music.says(song.title, song.artist, 233_000)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 250, 26, position = 500, afterMs = 250)
        assertEquals(PlaybackClock(500, NOW + 250, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(listOf(212_532L, 233_000L), keptLengths(song.title, song.artist))
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aDuplicatePlayingAfterALengthCorrectionDoesNotMoveTheClockBack() {
        allow()
        val song = MusicMetadata("Faded", "Alan Walker")
        AnsweredByNow.phone = NOW - 500
        val music = youTubeMusic(song.title, song.artist, 212_532, updated = NOW - 500, item = 26)
        val seen = followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW - 250, 26, afterMs = 250)
        music.says(song.title, song.artist, 233_000, afterMs = 250)
        music.isAt(PlaybackState.STATE_PLAYING, NOW - 250, 26, afterMs = 100)
        assertEquals(600L, seen.now().clock.positionAt(NOW + 100))
    }

    @Test
    @Config(shadows = [AnsweredByNow::class])
    fun aDuplicateAdOriginDoesNotEndTheWaitBeforeBuffering() {
        allow()
        val song = MusicMetadata("Hello (Official Music Video)", "Adele")
        val adAt = 1_676_092_865L
        val endAt = 1_676_123_117L
        val songAt = 1_676_123_353L
        AnsweredByNow.phone = adAt
        val music = youTubeMusic(song.title, song.artist, 30_069, updated = adAt, item = 502)
        val seen = followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, endAt, 502, afterMs = endAt - adAt)
        music.says(song.title, song.artist, 366_898, afterMs = 29)
        // Replay the recorded end with a duplicate of its first origin and a load before the real start.
        music.isAt(PlaybackState.STATE_PLAYING, endAt, 502, afterMs = 50)
        music.isAt(PlaybackState.STATE_BUFFERING, songAt - 1, 502, afterMs = 156)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, songAt, 502, afterMs = 1)
        assertEquals(songAt, seen.now().clock.startedAt())
        assertEquals(listOf(366_898L), keptLengths(song.title, song.artist))
    }

    @Test
    fun anActualPauseAtZeroIsNotABufferingAd() {
        allow()
        val song = MusicMetadata("Faded", "Alan Walker")
        val music = youTubeMusic(song.title, song.artist, 20_000, updated = NOW - 20_000, item = 26)
        val seen = followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says(song.title, song.artist, 212_532)
        music.isAt(PlaybackState.STATE_PAUSED, NOW, 26)
        assertEquals(PlaybackClock(0, NOW, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(listOf(20_000L, 212_532L), keptLengths(song.title, song.artist))
    }

    @Test
    fun aSongAlreadyPlayingWhenItsLengthChangesCanPause() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26, afterMs = 100)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 500, 26, position = 500, afterMs = 400)
        assertFalse(seen.now().ad)
        assertEquals(PlaybackClock(500, NOW + 500, playing = false), seen.now().clock)
    }

    @Test
    fun aSongPlayingAtTheBufferingTimestampCanPauseAfterTheLengthChanges() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 160, 26, afterMs = 160)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 160, 26)
        music.isAt(PlaybackState.STATE_PAUSED, NOW + 560, 26, position = 400, afterMs = 400)
        assertFalse(seen.now().ad)
        // This was an early correction. The usual steady clock keeps its lead across the load and pause.
        assertEquals(PlaybackClock(560, NOW + 560, playing = false), seen.now().clock)
    }

    @Test
    fun aLateAdCallbackStillRetimesTheSongAlreadyPlayingInTheGetter() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_000, updated = NOW - 20_000, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says("Faded", "Alan Walker", 212_532)
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_PLAYING, NOW + 500, 26, 0))
        val old = recorded(PlaybackState.STATE_PLAYING, NOW, 26, 0)
        shadowOf(music).callbacks.toList().forEach { it.onPlaybackStateChanged(old) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(NOW + 500, seen.now().clock.startedAt())
    }

    @Test
    fun lateAdMetadataDoesNotLeaveAFollowerOnTheProvisionalOrigin() {
        allow()
        val song = MusicMetadata("Charmless Man", "Blur")
        val music = youTubeMusic(song.title, song.artist, 30_069, updated = NOW - 30_069, item = 27)
        val first = followed(song)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 593, 27, afterMs = 593)
        assertEquals(NOW, first.now().clock.startedAt())
        music.says(song.title, song.artist, 214_064)
        assertEquals(NOW + 593, first.now().clock.startedAt())
        assertEquals(NOW + 593, followed(song).now().clock.startedAt())
        assertEquals(listOf(214_064L), keptLengths(song.title, song.artist))
    }

    @Test
    fun aSongWhoseLengthIsPutRightAsItStartsPlaysOn() {
        allow()
        // Not from a recording: 1.2 s into a song, YouTube Music says another length for it, with no stop to load.
        // No previous playback reached the old length. The clock is steadied as for any song.
        val music = youTubeMusic("Faded", "Alan Walker", 212_532, updated = NOW - 1_200, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        music.says("Faded", "Alan Walker", 233_000)
        assertEquals(PlaybackClock(0, NOW - 1_200), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(233_000L, seen.now().durationMs)
        // So does a show or a stream that grows as it plays.
        music.says("Faded", "Alan Walker", 250_000, afterMs = 100)
        assertEquals(PlaybackClock(0, NOW - 1_200), seen.now().clock)
        assertFalse(seen.now().ad)
        // It says it started a moment later. The ordinary steady clock keeps following the earlier report.
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 300, 26, afterMs = 200)
        assertEquals(PlaybackClock(0, NOW - 1_200), seen.now().clock)
        assertTrue(seen.filterNotNull().all { it.clock.playing && !it.ad })
    }

    @Test
    fun skippingAYouTubeMusicAdForgetsItsLengthAndStartsFromTheSongsOwnClock() {
        allow()
        val song = MusicMetadata("Charmless Man", "Blur")
        val adAt = NOW - 5_000
        val music = youTubeMusic(song.title, song.artist, 30_069, updated = adAt, item = 27)
        val seen = followed(song)
        // Skip ad 5 s into the 30 s ad: playback resets to 0, then the song's length and buffering/start arrive.
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 27)
        music.says(song.title, song.artist, 214_064, afterMs = 60)
        music.isAt(PlaybackState.STATE_BUFFERING, NOW + 100, 27, afterMs = 40)
        assertTrue(seen.now().ad)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 350, 27, afterMs = 250)
        assertFalse(seen.now().ad)
        assertEquals(NOW + 350, seen.now().clock.startedAt())
        assertEquals(listOf(214_064L), keptLengths(song.title, song.artist))
    }

    @Test
    fun aSongSkippedAsItsAdEndsDoesntKeepTheNextOneWaiting() {
        allow()
        val music = youTubeMusic("Faded", "Alan Walker", 20_131, updated = 1_613_431_513, item = 26)
        val seen = followed(MusicMetadata("Faded", "Alan Walker"))
        val next = followed(MusicMetadata("Tokyo Drift x Satisfaction", "Aviral kapasia"))
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_451_644, 26)
        music.says("Faded", "Alan Walker", 212_532)
        // Skipped 0.3 s on: the next item of the queue, paused at 0:42 where it was left, then its name and length.
        music.isAt(PlaybackState.STATE_PAUSED, 1_613_451_944, 27, position = 42_000, afterMs = 300)
        assertFalse(seen.now().ad)
        music.says("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia", 151_208, afterMs = 70)
        assertEquals(PlaybackClock(42_000, 1_613_451_944, playing = false), next.now().clock)
        assertFalse(next.now().ad)
        // Back on the song before, whose ad ends again, and on to the next: this time its name comes first, with
        // the queue still said to be on the song before, stopped to load.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_460_000, 26, afterMs = 8_000)
        music.says("Faded", "Alan Walker", 20_131)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_480_131, 26, afterMs = 20_131)
        music.says("Faded", "Alan Walker", 212_532)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_480_231, 26, afterMs = 100)
        assertTrue(seen.now().ad)
        music.says("Tokyo Drift x Satisfaction (Official Video)", "Aviral kapasia", 151_208, afterMs = 100)
        assertEquals(PlaybackClock(0, 1_613_480_231, playing = false), next.now().clock)
        assertFalse(next.now().ad)
    }

    @Test
    fun aLengthKeptFromBeforeIsntForgottenForAnAdsNearIt() {
        allow()
        // Kept from another day: a 10.5 s take of the song, as another app or link had it, and the song itself.
        val before = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        before.of("Waka Waka", "Shakira", 10_500)
        // A 10.1 s ad under the song's name is as long as that take, give or take what the same length is said by.
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        val seen = followed(MusicMetadata("Waka Waka", "Shakira"))
        assertEquals(10_500L, seen.now().durationMs)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 10_222)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        assertEquals(210_721L, seen.now().durationMs)
        // The ad's end forgets only what the ad itself added, which is nothing here.
        assertEquals(listOf(10_500L, 210_721L), keptLengths("Waka Waka", "Shakira"))
    }

    @Test
    fun aSongThatStopsToLoadAfterItsAdWaitsNoLongerThanItsAppHasToStartIt() {
        allow()
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        val waka = MusicMetadata("Waka Waka", "Shakira")
        val seen = followed(waka)
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 10_222)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_563_857, 26, afterMs = 169)
        assertTrue(seen.now().ad)
        // A screen that starts following meanwhile waits with it.
        val later = followed(waka)
        assertEquals(PlaybackClock(0, 1_613_563_857, playing = false), later.now().clock)
        assertTrue(later.now().ad)
        // Just short of the time YouTube Music has to start the song, it still waits.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS - 170))
        assertTrue(seen.now().ad)
        assertTrue(later.now().ad)
        // Then it's taken at its word: stopped, as any song that loads.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(PlaybackClock(0, 1_613_563_857, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        assertFalse(later.now().ad)
    }

    @Test
    fun aSongWaitsOutItsOwnTimeAfterItsAdWhenAnotherAppsWaitEndsFirst() {
        allow()
        val waka = MusicMetadata("Waka Waka", "Shakira")
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        // Another app has the song too, paused, and goes on to another place in its queue without saying what's there.
        val other = player("com.spotify.music", "Spotify", "Waka Waka", "Shakira", state = PlaybackState.STATE_PAUSED)
        fun paused(id: Long) = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 42_000, 1f, PLAYED_AT).setActiveQueueItemId(id).build()
        shadowOf(other).setPlaybackState(paused(7))
        shadowOf(sessions).addController(other)
        val seen = followed(waka)
        assertEquals(2, playback.matching(waka).size)
        shadowOf(other).setPlaybackState(paused(8))
        assertEquals(2, playback.matching(waka).size)
        // A second into that app's wait, YouTube Music's ad ends, and it stops to load the song.
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 913)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_563_857, 26)
        assertEquals(MusicService.YOUTUBE_MUSIC.packageName, seen.now().appPackage)
        assertTrue(seen.now().ad)
        // The other app's wait is over half a second on, which is looked at for both: the song has a second left to wait.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(seen.now().ad)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS - 501))
        assertTrue(seen.now().ad)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(MusicService.YOUTUBE_MUSIC.packageName, seen.now().appPackage)
        assertFalse(seen.now().ad)
    }

    @Test
    fun aSongsWaitAfterItsAdEndsOnTimeForWhatOnlyWatchesWhatPlays() {
        allow()
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        val waka = MusicMetadata("Waka Waka", "Shakira")
        val seen = mutableListOf<Following?>()
        val following = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(waka).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 10_222)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_563_857, 26, afterMs = 169)
        assertTrue(seen.now().ad)
        // As the song loads, the bar starts to watch what plays, and the screen that followed the song closes.
        offered()
        following.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        fun waits() = playback.matching(waka).single().following?.ad
        assertEquals(true, waits())
        // YouTube Music says no more, so nothing but the time YouTube Music had ends the wait: just short of it, the
        // song still waits, and then it's taken at its word.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AD_END_MS - 170))
        assertEquals(true, waits())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(false, waits())
    }

    @Test
    fun aSongIsntKeptWaitingOnceNoScreenWatchesItsAdEnd() {
        allow()
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        val waka = MusicMetadata("Waka Waka", "Shakira")
        val seen = mutableListOf<Following?>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(waka).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        music.isAt(PlaybackState.STATE_PLAYING, 1_613_563_599, 26, afterMs = 10_222)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 87)
        music.isAt(PlaybackState.STATE_BUFFERING, 1_613_563_857, 26, afterMs = 169)
        assertTrue(seen.now().ad)
        // No screen watches any more, so none would see the wait's time run out: one that watches next takes the
        // song as it says it is.
        watching.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        val next = followed(waka)
        assertEquals(PlaybackClock(0, 1_613_563_857, playing = false), next.now().clock)
        assertFalse(next.now().ad)
    }

    @Test
    fun anAdThatEndsWhileNoScreenWatchesIsntTakenToEndLater() {
        allow()
        val music = youTubeMusic("Waka Waka", "Shakira", 10_077, updated = 1_613_553_340, item = 26)
        val waka = MusicMetadata("Waka Waka", "Shakira")
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(waka).collect { } }
        shadowOf(Looper.getMainLooper()).idle()
        watching.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        // The ad ends into the song with no screen watching.
        shadowOf(music).setMetadata(MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 210_721).build())
        shadowOf(music).setPlaybackState(recorded(PlaybackState.STATE_BUFFERING, 1_613_563_859, 26, 0))
        // A screen that watches from then on takes the song for what it is, as YouTube Music says how long it is once more.
        val seen = followed(waka)
        music.says("Waka Waka", "Shakira", 210_721, afterMs = 93)
        assertEquals(PlaybackClock(0, 1_613_563_859, playing = false), seen.now().clock)
        assertFalse(seen.now().ad)
        assertEquals(listOf(10_077L, 210_721L), keptLengths("Waka Waka", "Shakira"))
    }

    @Test
    fun reopeningDuringARealLengthCorrectionKeepsTheSteadyClock() {
        allow()
        val track = MusicMetadata("Song", "Artist")
        val music = youTubeMusic(track.title, track.artist, 20_000, updated = NOW - 20_000, item = 26)
        val first = followed(track)
        music.says(track.title, track.artist, 40_000)
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 500, 26, position = 20_000, afterMs = 500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        assertEquals(21_500L, first.now().clock.positionAt(NOW + 1_500))
        assertEquals(21_500L, followed(track).now().clock.positionAt(NOW + 1_500))
    }

    @Test
    fun anAdRestartLeavesAnotherSessionsMatchingClockCorrectionAlone() {
        allow()
        val ad = MusicMetadata("Faded", "Alan Walker")
        val music = youTubeMusic(ad.title, ad.artist, 20_000, updated = NOW - 20_000, item = 26)
        followed(ad)
        music.isAt(PlaybackState.STATE_PLAYING, NOW, 26)
        music.says(ad.title, ad.artist, 40_000)
        val track = MusicMetadata("Alone", "Alan Walker")
        val other = youTubeMusic(track.title, track.artist, 60_000, updated = NOW, item = 27)
        val first = followed(track)
        other.isAt(PlaybackState.STATE_PLAYING, NOW + 500, 27)
        assertEquals(500L, first.now().clock.positionAt(NOW + 500))
        // Once this screen closes, it cannot relearn its correction from the other session's callbacks.
        collecting.last().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        music.isAt(PlaybackState.STATE_PLAYING, NOW + 500, 26)
        assertEquals(listOf(40_000L), keptLengths(ad.title, ad.artist))
        assertEquals(500L, followed(track).now().clock.positionAt(NOW + 500))
    }

    @Test
    fun forgettingAnEvictedLengthCannotEvictAnotherRecordingIdentity() {
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        lengths.of("Evicted", "Artist", 20_000, "player")
        repeat(500) { index ->
            val title = "Track $index"
            lengths.of(title, "Artist", 20_000, "player")
            lengths.of(title, "Artist", 40_000, "player")
            lengths.forget(title, "Artist", 20_000, "player")
        }
        assertTrue(lengths.known("Evicted", "Artist").isEmpty())
        lengths.forget("Evicted", "Artist", 20_000, "player")
        assertEquals(20_000L, lengths.of("Track 0", "Artist", 20_500))
    }

    @Test
    fun aSongSaidASecondLongerIsStillTheSameRecording() {
        allow()
        // YouTube Music says the same song is 220 seconds long, then 221.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours", duration = 220_000)
        shadowOf(sessions).addController(music)
        val seen = followed()
        assertEquals(220_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.durationMs)
        val longer = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 221_000).build()
        shadowOf(music).setMetadata(longer)
        shadowOf(music).executeOnMetadataChanged(longer)
        shadowOf(Looper.getMainLooper()).idle()
        // Still followed, as long as it was, and keyed the same; any app saying so the next day too.
        assertEquals(220_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.durationMs)
        val played = MusicMetadata("Blinding Lights", "The Weeknd")
        assertEquals("com.google.android.apps.youtube.music:duration:220000", playback.recording(played)?.recordingId)
        assertEquals(220_000L, playback.recording(played)?.lengthMs)
        assertEquals(220_000L, SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).of("Blinding Lights", "The Weeknd", 218_500))
        // Further apart, it's another recording, e.g. a longer edit.
        val edit = MediaMetadata.Builder(music.metadata).putLong(MediaMetadata.METADATA_KEY_DURATION, 221_501).build()
        shadowOf(music).setMetadata(edit)
        assertEquals(221_501L, playback.recording(played)?.lengthMs)
    }

    @Test
    fun aSongFoundForALinkIsFollowedThoughItsAppHasItSomeSecondsLonger() {
        allow()
        // Deezer's remaster is 3:28. YouTube Music, sent to the song found for it, plays it as 3:32.9, by another name.
        val there = player("com.google.android.apps.youtube.music", "YouTube Music", "愛が止まらない ～TURN IT INTO LOVE～", "Wink",
            album = "愛が止まらない ～TURN IT INTO LOVE～", state = PlaybackState.STATE_PLAYING, duration = 212_903)
        shadowOf(sessions).addController(there)
        val linked = MusicMetadata("愛が止まらない ～Turn it into love～ (Original Remastered 2018)", "WINK", lengthMs = 208_000)
        assertEquals(212_903L, playback.recording(linked)?.lengthMs)
        assertEquals(true, followed(linked).last()?.clock?.playing)
        assertEquals("com.google.android.apps.youtube.music:duration:212903", followed(linked).last()?.recording)
    }

    @Test
    fun anotherVersionOfASongPausedInItsAppIsntTheOneAskedFor() {
        allow()
        // The 4:22 album take paused in YouTube Music, which tells its versions apart by length alone.
        val album = player("com.google.android.apps.youtube.music", "YouTube Music", "Bizarre Love Triangle", "New Order", album = "Brotherhood",
            state = PlaybackState.STATE_PAUSED, duration = 262_000)
        shadowOf(sessions).addController(album)
        // The 2:54 single, as Recent has it, isn't that one, so it's played, not carried on.
        val single = MusicMetadata("Bizarre Love Triangle", "New Order", lengthMs = 174_000)
        assertNull(playback.recording(single))
        assertNull(followed(single).last())
        // The album take is, said a second longer elsewhere too, or as far off as one take's length is said to be, and so is a song of no known length.
        assertEquals(262_000L, playback.recording(single.copy(lengthMs = 263_000))?.lengthMs)
        assertEquals(262_000L, playback.recording(single.copy(lengthMs = 262_000 + ExactMatcher.SAME_LENGTH_MS))?.lengthMs)
        assertEquals(262_000L, playback.recording(single.copy(lengthMs = 262_000 - ExactMatcher.SAME_LENGTH_MS))?.lengthMs)
        assertNull(playback.recording(single.copy(lengthMs = 262_000 + ExactMatcher.SAME_LENGTH_MS + 1)))
        assertNull(playback.recording(single.copy(lengthMs = 262_000 - ExactMatcher.SAME_LENGTH_MS - 1)))
        assertEquals(262_000L, playback.recording(single.copy(lengthMs = null))?.lengthMs)
        // A video may open with more than its song, so its length tells nothing.
        val video = player("com.google.android.apps.youtube.music", "YouTube Music", "Bizarre Love Triangle", "New Order", state = PlaybackState.STATE_PAUSED, duration = 262_000)
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(video)
        assertEquals("Bizarre Love Triangle", playback.recording(single)?.title)
    }

    @Test
    fun songLengthsKeptAreTheLatestFiveHundred() {
        val prefs = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val lengths = SteadyLengths(prefs)
        repeat(501) { lengths.of("Song $it", "Band", 200_000) }
        val again = SteadyLengths(prefs)
        // The 500th newest entry is still there after reopening the stored lengths.
        assertEquals(listOf(200_000L), again.known("Song 1", "Band"))
        // The first is gone, so it's taken as said; the last is kept.
        assertEquals(201_000L, again.of("Song 0", "Band", 201_000))
        assertEquals(200_000L, again.of("Song 500", "Band", 201_000))
        // Kept the wrong way, it starts over.
        prefs.edit().putString("song_lengths", "not json").commit()
        assertEquals(201_000L, SteadyLengths(prefs).of("Song 500", "Band", 201_000))
    }

    @Test
    fun retiredRecordingLengthsStayOrderedButDoNotNameAds() {
        val prefs = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val lengths = SteadyLengths(prefs)
        lengths.of("Faded", "Alan Walker", 212_532, "music")
        lengths.forget("Faded", "Alan Walker", 212_532, "music")
        lengths.of("Faded", "Alan Walker", 233_000, "music")
        val again = SteadyLengths(prefs)
        assertEquals(212_532L, again.of("Faded", "Alan Walker", 213_000))
        assertEquals(233_000L, again.of("Faded", "Alan Walker", 234_000))
        assertEquals(listOf(233_000L, 212_532L), again.known("Faded", "Alan Walker"))
    }

    @Test
    fun retiredRecordingLengthsAreBounded() {
        val prefs = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val lengths = SteadyLengths(prefs)
        repeat(501) {
            val title = "Ad $it"
            lengths.of(title, "Band", 10_000, "music")
            lengths.forget(title, "Band", 10_000, "music")
        }
        val again = SteadyLengths(prefs)
        assertEquals(10_500L, again.of("Ad 0", "Band", 10_500))
        assertEquals(10_000L, again.of("Ad 1", "Band", 10_500))
        assertEquals(10_000L, again.of("Ad 500", "Band", 10_500))
    }

    @Test
    fun adCleanupUsesTheSameIdentityAndOwnershipAsTheOriginalLookup() {
        val lengths = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        lengths.forgetAd(null, null, 30_000, "music")
        assertEquals(emptyList<Long>(), lengths.known("", ""))
        lengths.of("", "", 30_000, "music")
        lengths.forgetAd(null, null, 31_501, "music")
        assertEquals(listOf(30_000L), lengths.known("", ""))
        lengths.forgetAd(null, null, 31_500, "music")
        assertEquals(emptyList<Long>(), lengths.known("", ""))
        assertEquals(30_000L, lengths.of("", "", 30_258, "music"))
        lengths.of("", "", 30_300, "other")
        lengths.forgetAd(null, null, 30_258, "music")
        assertEquals(listOf(30_000L), lengths.known("", ""))
    }

    @Test
    fun aLengthThatWasAnAdsIsNoLongerOneOfTheSongs() {
        val prefs = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        // Kept from another day: a short take of the song, as some app played it.
        SteadyLengths(prefs).of("Waka Waka", "Shakira", 10_500)
        val lengths = SteadyLengths(prefs)
        lengths.of("Waka Waka", "Shakira", 22_762)
        lengths.of("Waka Waka", "Shakira", 210_721)
        lengths.of("Roar", "Katy Perry", 22_762)
        // Only a length first said since Crosstune started can turn out an ad's: one kept from before stays, and so
        // does one an ad is merely as long as, give or take.
        lengths.forget("Waka Waka", "Shakira", 10_500)
        lengths.forget("Waka Waka", "Shakira", 10_077)
        lengths.forget("Waka Waka", "Shakira", 22_763)
        assertEquals(listOf(10_500L, 22_762L, 210_721L), SteadyLengths(prefs).known("Waka Waka", "Shakira"))
        lengths.forget("Waka Waka", "Shakira", 22_762)
        assertEquals(listOf(10_500L, 210_721L), lengths.known("Waka Waka", "Shakira"))
        // Kept so, and only for that song.
        assertEquals(listOf(10_500L, 210_721L), SteadyLengths(prefs).known("Waka Waka", "Shakira"))
        assertEquals(listOf(22_762L), SteadyLengths(prefs).known("Roar", "Katy Perry"))
        // Said again, it's one of the song's again, and an ad's again if an ad it was.
        lengths.of("Waka Waka", "Shakira", 22_762)
        assertEquals(listOf(10_500L, 210_721L, 22_762L), SteadyLengths(prefs).known("Waka Waka", "Shakira"))
        lengths.forget("Waka Waka", "Shakira", 22_762)
        assertEquals(listOf(10_500L, 210_721L), SteadyLengths(prefs).known("Waka Waka", "Shakira"))
        // With its only length gone, a song has none, as one never played; one with none has none to forget.
        lengths.forget("Roar", "Katy Perry", 22_762)
        lengths.forget("Firework", "Katy Perry", 22_762)
        assertEquals(emptyList<Long>(), SteadyLengths(prefs).known("Roar", "Katy Perry"))
        assertFalse(checkNotNull(prefs.getString("song_lengths", null)) { "Expected the lengths to be kept" }.contains("roar", ignoreCase = true))
    }

    @Test
    fun aPausedRecordingStillIdentifiesTheLyricsCache() {
        assertNull(playback.recording(song))
        allow()
        assertNull(playback.recording(song))
        val paused = player("com.google.android.apps.youtube.music", "YouTube Music", "ブラインディング - Blinding Lights", song.artist,
            state = PlaybackState.STATE_PAUSED, duration = 240_000)
        shadowOf(sessions).addController(paused)
        assertEquals("com.google.android.apps.youtube.music:duration:240000", playback.recording(song)?.recordingId)
        assertEquals(song.title, playback.recording(song)?.title)
        assertEquals(song.artist, playback.recording(song)?.artist)
        assertNull(playback.recording(song.copy(title = "Another song")))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun anEmptyMediaUriLeavesTheTrackIdAvailableToIdentifyTheRecording() {
        allow()
        val id = "1234567890Abcdefghijkl"
        val opened = song.copy(url = "https://open.spotify.com/track/$id", album = "Fixture Album (Instrumentals)")
        val linked = player("com.spotify.music", "Spotify", song.title, song.artist, art = mapOf(
            MediaMetadata.METADATA_KEY_MEDIA_URI to "",
            MediaMetadata.METADATA_KEY_MEDIA_ID to "spotify:track:$id"
        ))
        shadowOf(sessions).addController(linked)
        val recording = requireNotNull(playback.recording(opened))
        assertEquals("spotify:track:$id", recording.url)
        assertEquals(opened.instrumentalAlbum, RecordingKey.asPlayed(opened, recording).instrumentalAlbum)
    }

    @Test
    fun anInstrumentalAlbumNamedByThePlayerLetsTheLyricsLookupRecognizeTheRecording() {
        allow()
        sounding()
        val song = MusicMetadata("Fixture Song", "Fixture Artist")
        val playing = player("com.spotify.music", "Spotify", song.title, song.artist, album = "Fixture Album (Instrumentals)", duration = 200_000)
        shadowOf(sessions).addController(playing)
        val heard = requireNotNull(playback.nowPlaying()).named
        val fake = FakeSpotify()
        fake.handler = { request ->
            val answer = if (request.url.host == "lrclib.net") """[
                {"id":1,"trackName":"Fixture Song","artistName":"Fixture Artist","albumName":"Fixture Album","duration":200,
                 "syncedLyrics":"[00:01.000] Studio first\n[00:05.000] Studio second"},
                {"id":2,"trackName":"Fixture Song","artistName":"Fixture Artist","albumName":"Fixture Album (Instrumentals)","duration":200,"instrumental":true},
                {"id":3,"trackName":"Fixture Song","artistName":"Fixture Artist","albumName":"Fixture Album (Instrumentals)","duration":200,"instrumental":true}
            ]""" else "{}"
            FakeSpotify.html(request, answer)
        }
        val recording = RecordingKey.asPlayed(song, heard)
        val found = runBlocking { LyricsFinder(fake.client(), "2.3.3", busyPauseMs = 0).lyricsOf(recording) }
        assertEquals(found.toString(), true, (found as? LyricsFinder.Lyrics.Found)?.markedInstrumental)
    }

    @Test
    fun theOfferedSongTracksPlaybackAndMetadataWithoutReopeningTheApp() {
        allow()
        sounding()
        val seen = offered()
        assertEquals(listOf<Heard.Song?>(null), seen)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(song, seen.last()?.named)

        // Repeated position updates and pause/resume sequences keep agreeing with Android.
        val random = kotlin.random.Random(42)
        repeat(30) {
            val state = listOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED)[random.nextInt(3)]
            shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, it * 1000L, 1f, NOW).build())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(if (state == PlaybackState.STATE_PLAYING) song else null, seen.last()?.named)
        }
        shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, NOW).build())
        shadowOf(spotify).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Next Artist").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(MusicMetadata("Next Song", "Next Artist"), seen.last()?.named)
        shadowOf(spotify).executeOnMetadataChanged(null)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    fun theOfferTracksAudioAndStopsWatchingWhenClosed() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        val seen = offered()
        assertNull(seen.last())
        fun audio(on: Boolean) {
            sounding(on)
            shadowOf(app.getSystemService(AudioManager::class.java)).setActivePlaybackConfigurationsFor(
                if (on) listOf(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()) else emptyList(), true)
            shadowOf(Looper.getMainLooper()).idle()
        }
        audio(true)
        assertEquals(song, seen.last()?.named)
        audio(false)
        assertNull(seen.last())
        audio(true)
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        assertTrue(shadowOf(spotify).callbacks.isEmpty())
        shadowOf(sessions).addController(spotify)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, shadowOf(spotify).callbacks.size)
        // A dead session's last metadata must not be offered, even before its list is updated.
        sounding(false)
        shadowOf(spotify).executeOnSessionDestroyed()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(spotify).callbacks.isEmpty())
        val count = seen.size
        audio(true)
        shadowOf(sessions).addController(player("com.other", "Other", "New", "Artist", album = "Album"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(count, seen.size)
    }

    @Test
    fun anOfferCannotReadSessionsWithoutAccess() {
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist))
        assertEquals(listOf<Heard.Song?>(null), offered())
    }

    @Test
    fun revokingAccessOrReceivingAnOldCallbackCannotKeepAnOldOffer() {
        allow()
        sounding()
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        val seen = offered()
        assertEquals(song, seen.last()?.named)
        val oldCallbacks = shadowOf(spotify).callbacks.toList()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        oldCallbacks.forEach { it.onPlaybackStateChanged(null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        allow()
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        oldCallbacks.forEach { it.onMetadataChanged(null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    @Config(shadows = [DeniedSessions::class])
    fun androidRefusingTheSubscriptionOffersNothingAndStillCloses() {
        allow()
        sounding()
        assertEquals(listOf<Heard.Song?>(null), offered())
    }

    @Implements(MediaSessionManager::class)
    class DeniedSessions : ShadowMediaSessionManager() {
        @Implementation
        override fun addOnActiveSessionsChangedListener(listener: MediaSessionManager.OnActiveSessionsChangedListener, component: ComponentName?, handler: android.os.Handler?) {
            throw SecurityException("Notification access was revoked")
        }
    }

    @Test
    fun itsAllowedOnlyOnceTheUserSaysSo() {
        assertFalse(playback.hasAccess())
        allow()
        assertTrue(playback.hasAccess())
        // Its part of Android's notification access is only there to be allowed.
        assertNotNull(NowPlayingListener())
    }

    @Test
    fun androidHoldsItBackForAnAppInstalledFromAFile() {
        // Installed by a store, or with nothing known about it, nothing's held back.
        assertFalse(playback.restricted())
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, null, null, null, null, null, PackageInstaller.PACKAGE_SOURCE_STORE)
        assertFalse(playback.restricted())
        // A file downloaded, or one copied over, has to have restricted settings allowed first.
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, null, null, null, null, null, PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        assertTrue(playback.restricted())
        shadowOf(app.packageManager).setInstallSourceInfo(app.packageName, null, null, null, null, null, PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE)
        assertTrue(playback.restricted())
    }

    @Test
    @Config(sdk = [33], shadows = [FromADownload::class])
    fun fromAndroid13ItIsHeldBack() {
        assertTrue(playback.restricted())
    }

    // Robolectric sets where an app came from with Android 14's constructor, which Android 13 hasn't, so this hands back Android 13's own.
    @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
    class FromADownload : ShadowApplicationPackageManager() {
        @Implementation
        override fun getInstallSourceInfo(packageName: String): Any = InstallSourceInfo::class.java
            .getConstructor(String::class.java, SigningInfo::class.java, String::class.java, String::class.java, Integer.TYPE)
            .newInstance(null, null, null, null, PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
    }

    @Test
    @Config(sdk = [31])
    fun beforeAndroid13NothingIsHeldBack() {
        assertFalse(playback.restricted())
    }

    @Test
    fun theAppPlayingTheSongIsFollowedWithWhereItIs() {
        allow()
        // Another song in one app, and this one, as a video, in another.
        shadowOf(sessions).addController(player("com.other.player", "Other", "Something Else", "Someone"))
        shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", "The Weeknd - Blinding Lights (Official Video)", "TheWeekndVEVO"))
        assertEquals(Following(PlaybackClock(42_000, PLAYED_AT, 1f, true), "YouTube", canSeek = true, appPackage = "com.google.android.youtube", video = true), followed().last())
    }

    @Test
    fun itFollowsAlongAsTheAppPausesStopsOrStarts() {
        allow()
        val youtube = player("com.google.android.youtube", "YouTube", "Blinding Lights", null)
        shadowOf(sessions).addController(youtube)
        val seen = followed()
        assertTrue(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.playing)

        shadowOf(youtube).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 50_000, 0f, 0).build())
        shadowOf(Looper.getMainLooper()).idle()
        // Paused, at 0 speed, it's still followed, just not moving; with no time of its own, it's now.
        assertEquals(PlaybackClock(50_000, NOW, 1f, false), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        assertFalse(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSeek)

        // A video that won't play, e.g. in the background without an account, errs: it's kept where it was, stopped,
        // so the player's buttons still reach it.
        val paused = seen.last()
        shadowOf(youtube).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, 0).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(paused, seen.last())
        // Back to playing, then gone quiet with no state at all.
        shadowOf(youtube).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        shadowOf(youtube).executeOnPlaybackStateChanged(null)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    fun aPauseSaidAMomentBehindPlaysOnFromWhereItReallyStopped() {
        allow()
        // Playing from 42 s since PLAYED_AT, so 10 s later it's at 52 s; YouTube Music says it paused 400 ms before.
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours")
        shadowOf(sessions).addController(music)
        val seen = followed()
        fun says(state: Int, position: Long, at: Long) {
            shadowOf(music).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, position, 1f, at).build())
            shadowOf(Looper.getMainLooper()).idle()
        }

        says(PlaybackState.STATE_PAUSED, 51_600, PLAYED_AT + 10_000)
        assertEquals(PlaybackClock(52_000, PLAYED_AT + 10_000, 1f, false), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // Played again from where it said, it goes on from where it really stopped.
        says(PlaybackState.STATE_PLAYING, 51_600, PLAYED_AT + 20_000)
        assertEquals(PlaybackClock(52_000, PLAYED_AT + 20_000, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // The same again, e.g. as the app names the song anew, changes nothing.
        shadowOf(music).executeOnMetadataChanged(checkNotNull(music.metadata) { "Expected music.metadata to be non-null" })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(52_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)

        // Moved elsewhere, it's where the app says.
        says(PlaybackState.STATE_PLAYING, 90_000, PLAYED_AT + 25_000)
        assertEquals(90_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        // Said to pause right where it was, or ahead, or well behind, e.g. moved back as it paused, it's believed.
        says(PlaybackState.STATE_PAUSED, 95_000, PLAYED_AT + 30_000)
        assertEquals(95_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        says(PlaybackState.STATE_PLAYING, 95_000, PLAYED_AT + 40_000)
        says(PlaybackState.STATE_PAUSED, 100_500, PLAYED_AT + 45_000)
        assertEquals(100_500L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        says(PlaybackState.STATE_PLAYING, 100_500, PLAYED_AT + 50_000)
        says(PlaybackState.STATE_PAUSED, 105_500 - STALE_CLOCK_MS - 1, PLAYED_AT + 55_000)
        assertEquals(105_500 - STALE_CLOCK_MS - 1, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        // Up to a second behind is still taken as where it stopped.
        says(PlaybackState.STATE_PLAYING, 110_000, PLAYED_AT + 60_000)
        says(PlaybackState.STATE_PAUSED, 115_000 - STALE_CLOCK_MS, PLAYED_AT + 65_000)
        assertEquals(115_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        // Moved while paused, it's where it was moved to.
        says(PlaybackState.STATE_PAUSED, 30_000, PLAYED_AT + 70_000)
        assertEquals(30_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        // Played again from a moment behind where it stopped, up to two seconds, it plays on from where it stopped.
        says(PlaybackState.STATE_PLAYING, 30_000 - STALE_CLOCK_MS, PLAYED_AT + 75_000)
        assertEquals(PlaybackClock(30_000, PLAYED_AT + 75_000, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        says(PlaybackState.STATE_PAUSED, 40_000, PLAYED_AT + 85_000)
        says(PlaybackState.STATE_PLAYING, 39_999, PLAYED_AT + 90_000)
        assertEquals(40_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        // Further behind, or right there, or ahead, it's where the app says.
        says(PlaybackState.STATE_PAUSED, 50_000, PLAYED_AT + 95_000)
        says(PlaybackState.STATE_PLAYING, 50_000 - STALE_CLOCK_MS - 1, PLAYED_AT + 100_000)
        assertEquals(50_000 - STALE_CLOCK_MS - 1, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        says(PlaybackState.STATE_PAUSED, 60_000, PLAYED_AT + 105_000)
        says(PlaybackState.STATE_PLAYING, 60_000, PLAYED_AT + 110_000)
        assertEquals(60_000L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
        says(PlaybackState.STATE_PAUSED, 70_000, PLAYED_AT + 115_000)
        says(PlaybackState.STATE_PLAYING, 70_500, PLAYED_AT + 120_000)
        assertEquals(70_500L, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock.positionMs)
    }

    @Test
    fun aClockSaidAMomentBehindWhileItPlaysOnIsStale() {
        allow()
        // The player starts the song at PLAYED_AT, then says it's at the start again 700 ms later.
        val music = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", position = 0)
        shadowOf(sessions).addController(music)
        val seen = followed()
        fun says(position: Long, at: Long, speed: Float = 1f) {
            shadowOf(music).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, speed, at).setActions(PlaybackState.ACTION_SEEK_TO).build())
            shadowOf(Looper.getMainLooper()).idle()
        }
        val started = PlaybackClock(0, PLAYED_AT, 1f, true)
        assertEquals(started, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)

        says(0, PLAYED_AT + 700)
        assertEquals(started, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        says(899, PLAYED_AT + 900)
        assertEquals(started, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // Up to a second behind, it's still where it was playing on to.
        says(1_000, PLAYED_AT + 1_000 + STALE_CLOCK_MS)
        assertEquals(started, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // Right where it was playing on to, or ahead, it's believed.
        says(2_000, PLAYED_AT + 2_000)
        assertEquals(PlaybackClock(2_000, PLAYED_AT + 2_000, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        says(3_200, PLAYED_AT + 3_000)
        assertEquals(PlaybackClock(3_200, PLAYED_AT + 3_000, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // Further back is a move to an earlier part.
        says(4_200 - STALE_CLOCK_MS - 1, PLAYED_AT + 4_000)
        assertEquals(PlaybackClock(4_200 - STALE_CLOCK_MS - 1, PLAYED_AT + 4_000, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // Played at another speed, it's believed even a moment back.
        says(5_000, PLAYED_AT + 6_000, 1.5f)
        assertEquals(PlaybackClock(5_000, PLAYED_AT + 6_000, 1.5f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)

        // Moved a moment back by Crosstune, e.g. to the start of the line being sung, it's where it was moved to.
        playback.seekTo(song, 6_000)
        says(6_000, PLAYED_AT + 7_000, 1.5f)
        assertEquals(PlaybackClock(6_000, PLAYED_AT + 7_000, 1.5f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        // And from then on, a moment back is stale again.
        says(6_000, PLAYED_AT + 7_500, 1.5f)
        assertEquals(PlaybackClock(6_000, PLAYED_AT + 7_000, 1.5f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
    }

    @Test
    fun aClockPickedUpWhereTheAppFellBehindIsAsFarBehindAsItFell() {
        allow()
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", position = 0)
        shadowOf(sessions).addController(music)
        fun says(position: Long, at: Long, state: Int = PlaybackState.STATE_PLAYING, speed: Float = 1f) {
            shadowOf(music).setPlaybackState(PlaybackState.Builder().setState(state, position, speed, at).setActions(PlaybackState.ACTION_SEEK_TO).build())
            shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun pickedUp(song: MusicMetadata = this.song): PlaybackClock? {
            var clock: PlaybackClock? = null
            CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { clock = it?.clock } }.also { shadowOf(Looper.getMainLooper()).idle() }.cancel()
            return clock
        }
        // Before Crosstune has seen it fall behind, it's where the app says.
        assertEquals(PlaybackClock(0, PLAYED_AT, 1f, true), pickedUp())

        // Started from a link: it says so again 100 ms later, just how long saying it takes, then 800 ms on, which it goes on from.
        val seen = followed()
        says(0, PLAYED_AT + 100)
        says(0, PLAYED_AT + 800)
        assertEquals(PlaybackClock(0, PLAYED_AT, 1f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        collecting.forEach(Job::cancel)
        // Another screen picks it up as far behind, even said just now.
        says(NOW - 5 - PLAYED_AT - 800, NOW - 5)
        assertEquals(PlaybackClock(NOW - 5 - PLAYED_AT, NOW - 5, 1f, true), pickedUp())
        // Within a moment of it, it's the same clock; further, it isn't.
        says(NOW - PLAYED_AT - 800 + SAME_CLOCK_MS, NOW)
        assertEquals(PlaybackClock(NOW - PLAYED_AT + SAME_CLOCK_MS, NOW, 1f, true), pickedUp())
        says(NOW - PLAYED_AT - 800 - SAME_CLOCK_MS - 1, NOW)
        assertEquals(PlaybackClock(NOW - PLAYED_AT - 800 - SAME_CLOCK_MS - 1, NOW, 1f, true), pickedUp())
        // Paused, or at another speed, it's where the app says.
        says(10_000, NOW - PLAYED_AT - 800 + 10_000 / 2, speed = 2f)
        says(10_000, NOW, PlaybackState.STATE_PAUSED)
        assertEquals(PlaybackClock(10_000, NOW, 1f, false), pickedUp())
        says(NOW - PLAYED_AT - 800, NOW, speed = 2f)
        assertEquals(PlaybackClock(NOW - PLAYED_AT - 800, NOW, 2f, true), pickedUp())

        // Played from the start again in the app, it's right, so it's where the app says.
        says(0, NOW - 30_000)
        assertEquals(PlaybackClock(30_000, NOW, 1f, true), pickedUp().let { checkNotNull(it) { "Expected it to be non-null" }.copy(positionMs = it.positionAt(NOW), atMs = NOW) })

        // Another app it didn't happen in is where it says.
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Save Your Tears", "The Weeknd", position = NOW - 5 - PLAYED_AT - 800, at = NOW - 5))
        assertEquals(PlaybackClock(NOW - 5 - PLAYED_AT - 800, NOW - 5, 1f, true), pickedUp(MusicMetadata("Save Your Tears", "The Weeknd")))
    }

    @Test
    fun aClockFallenBehindIsMovedOnByHowFarItFellAtAnySpeed() {
        allow()
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", position = 0)
        shadowOf(sessions).addController(music)
        fun says(position: Long, at: Long, speed: Float) {
            shadowOf(music).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, speed, at).setActions(PlaybackState.ACTION_SEEK_TO).build())
            shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun pickedUp(): PlaybackClock? {
            var clock: PlaybackClock? = null
            CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { clock = it?.clock } }.also { shadowOf(Looper.getMainLooper()).idle() }.cancel()
            return clock
        }
        // At twice the speed, said again from the start 400 ms on: 800 ms of the song behind.
        says(0, PLAYED_AT, 2f)
        val seen = followed()
        says(0, PLAYED_AT + 400, 2f)
        assertEquals(PlaybackClock(0, PLAYED_AT, 2f, true), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.clock)
        collecting.forEach(Job::cancel)
        // Picked up later, it's those 800 ms ahead, where the first said it would be.
        says(2 * (NOW - PLAYED_AT - 400), NOW, 2f)
        assertEquals(PlaybackClock(2 * (NOW - PLAYED_AT), NOW, 2f, true), pickedUp())
    }

    @Test
    fun aClockSaidJustLongEnoughBehindToBeLateIsLearnt() {
        allow()
        val music = player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", position = 0)
        shadowOf(sessions).addController(music)
        fun says(position: Long, at: Long) {
            shadowOf(music).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, at).setActions(PlaybackState.ACTION_SEEK_TO).build())
            shadowOf(music).executeOnPlaybackStateChanged(music.playbackState)
            shadowOf(Looper.getMainLooper()).idle()
        }
        followed()
        says(0, PLAYED_AT + SAYING_MS)
        collecting.forEach(Job::cancel)
        var clock: PlaybackClock? = null
        CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { clock = it?.clock } }.also { shadowOf(Looper.getMainLooper()).idle() }.cancel()
        assertEquals(PlaybackClock(SAYING_MS, PLAYED_AT + SAYING_MS, 1f, true), clock)
    }

    @Test
    fun onlyTheSameSongByTheSameArtistIsFollowed() {
        allow()
        // Same name, someone else's; no name at all; no session at all.
        shadowOf(sessions).addController(player("com.a", "A", "Blinding Lights", "A Cover Band"))
        shadowOf(sessions).addController(player("com.b", "B", "", "The Weeknd"))
        assertNull(followed().last())

        // Its app starts playing it later.
        val seen = followed()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Spotify", seen.last()?.app)
    }

    /** What a fresh follow of [asked] sees when [apps], as package to its song's title, play by [RecordingTagPairs.ARTIST]. */
    private fun followsAmong(asked: String, vararg apps: Pair<String, String>): Following? {
        ShadowMediaSessionManager.reset()
        val fresh = MediaSessionPlayback(app, now = { NOW }, waker = { woken += it; wakes }, startMs = 200, modes = modes, queueOf = { queues[it.packageName] }, clockLog = PracticeClockLog(true))
        apps.forEach { (packageName, title) -> shadowOf(sessions).addController(player(packageName, packageName, title, RecordingTagPairs.ARTIST)) }
        var seen: Following? = null
        val job = CoroutineScope(Dispatchers.Unconfined).launch { fresh.follow(MusicMetadata(asked, RecordingTagPairs.ARTIST)).collect { seen = it } }
        shadowOf(Looper.getMainLooper()).idle()
        job.cancel()
        return seen
    }

    @Test
    fun onlyTheExactTaggedNameIsFollowedNeverAnotherBaseNameWithTheSameTag() {
        allow()
        sounding()
        val wrong = mutableListOf<String>()
        for ((asked, other) in RecordingTagPairs.wrongPicks) {
            followsAmong(asked, "com.fake.other" to other)?.let { wrong += "$asked followed $other in ${it.app}" }
            // Both playing: the one named exactly as asked is followed.
            val both = followsAmong(asked, "com.fake.other" to other, "com.fake.exact" to asked)?.app
            if (both != "com.fake.exact") wrong += "both: $asked followed $both, wanted its own"
        }
        for (name in RecordingTagPairs.exactNames) {
            val app = followsAmong(name, "com.fake.exact" to name)?.app
            if (app != "com.fake.exact") wrong += "exact: $name followed $app"
        }
        for ((asked, playing) in RecordingTagPairs.same) {
            val app = followsAmong(asked, "com.fake.exact" to playing)?.app
            if (app != "com.fake.exact") wrong += "same: $asked followed $app, wanted $playing"
        }
        assertEquals("${wrong.size} wrong follows", emptyList<String>(), wrong)
    }

    @Test
    fun prestoMusicsSongIsNamedAsOtherServicesNameItAndFollowed() {
        allow()
        sounding()
        // As Presto names it on a phone: who wrote it first, and every musician with what they play.
        val seen = followed(MusicMetadata("So What", "Miles Davis"))
        shadowOf(sessions).addController(
            player("com.prestomusic.app", "Presto Music", "Davis, M: So What", "Cannonball Adderley (alto saxophone), Bill Evans (piano), Miles Davis (trumpet)")
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Presto Music", seen.last()?.app)
        assertEquals(MusicMetadata("So What", "Miles Davis"), playback.nowPlaying()?.named?.let { MusicMetadata(it.title, it.artist) })
    }

    @Test
    fun aJapaneseVideoIsFollowedAndNamedAsTheSongInItsBrackets() {
        allow()
        sounding()
        val seen = followed(MusicMetadata("曲名", "アーティスト"))
        shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", "アーティスト「曲名」 Official Music Video", "アーティスト"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("YouTube", seen.last()?.app)
        assertEquals(MusicMetadata("曲名", "アーティスト"), playback.nowPlaying()?.named)
    }

    @Test
    fun aVideoYouTubeMusicPatchedWithMorphePlaysIsNamedByTheAppThoughItsNamesSayLittle() {
        allow()
        sounding()
        // As seen on a phone: an upload with no album, titled oddly, under a channel that isn't the artist.
        val morphe = "app.morphe.android.apps.youtube.music"
        shadowOf(sessions).addController(player(morphe, "YouTube Music", "Police, The   Every Little Thing She Does Is Magic Audio Flac", "keyloginhot"))
        val playing = checkNotNull(playback.nowPlaying())
        assertEquals(morphe, playing.app)
        assertTrue(SongNames.wordsMatch(playing.metadata.title, "Every Little Thing She Does Is Magic"))
        // A video's place isn't its song's, so it's heard for that.
        assertNull(playing.clock)
    }

    @Test
    fun anAppMovingOnToTheSongIsFollowedFromThen() {
        allow()
        // YouTube plays an ad first, then the video, in the same session.
        val youtube = player("com.google.android.youtube", "YouTube", "An Ad", "Advertiser")
        shadowOf(sessions).addController(youtube)
        val seen = followed()
        assertNull(seen.last())
        val video = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "The Weeknd - Blinding Lights (Official Video)")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "TheWeekndVEVO").build()
        shadowOf(youtube).setMetadata(video)
        shadowOf(youtube).executeOnMetadataChanged(video)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("YouTube", seen.last()?.app)
    }

    @Test
    fun aPlayingRecordingKeepsItsIdAndLink() {
        allow()
        sounding()
        val link = "https://music.youtube.com/watch?v=abcdefghijk"
        val controller = player("com.google.android.apps.youtube.music", "YouTube Music", "Demo", "Band",
            art = mapOf(MediaMetadata.METADATA_KEY_MEDIA_ID to "video-one", MediaMetadata.METADATA_KEY_MEDIA_URI to link))
        shadowOf(sessions).addController(controller)
        assertEquals("com.google.android.apps.youtube.music:video-one", playback.nowPlaying()?.named?.recordingId)
        assertEquals(link, playback.nowPlaying()?.named?.url)
        // Followed, it names the same recording, so how far it's ahead is kept for it, and another one is told apart.
        assertEquals("com.google.android.apps.youtube.music:video-one", followed(checkNotNull(playback.nowPlaying()).metadata).last()?.recording)
        val other = checkNotNull(playback.nowPlaying()) { "Expected playback.nowPlaying() to be non-null" }.metadata.copy(recordingId = "com.google.android.apps.youtube.music:video-two")
        assertNull(followed(other).last())
        val uriId = player("com.spotify.music", "Spotify", "Demo", "Band", art = mapOf(MediaMetadata.METADATA_KEY_MEDIA_ID to "spotify:track:4Z8W4fKeB5YxbusRsdQVPb"))
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(uriId)
        assertEquals("spotify:track:4Z8W4fKeB5YxbusRsdQVPb", playback.nowPlaying()?.named?.url)
        // An id that isn't a link, or none, gives no link.
        for (art in listOf(mapOf(MediaMetadata.METADATA_KEY_MEDIA_ID to "video-one"), emptyMap())) {
            shadowOf(sessions).clearControllers()
            shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Demo", "Band", art = art))
            assertNull(playback.nowPlaying()?.named?.url)
        }
    }

    @Test
    fun aSongPlayingSaysHowLongItIs() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours", duration = 200_040))
        assertEquals(200_040L, playback.nowPlaying()?.named?.lengthMs)
    }

    @Test
    fun aVideosLengthIsntTheSongs() {
        allow()
        sounding()
        // A video's length is the video's, which may open with more than the song.
        shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", "The Weeknd - Blinding Lights (Official Video)", "TheWeekndVEVO", duration = 262_000))
        assertEquals("Blinding Lights", playback.nowPlaying()?.named?.title)
        assertNull(playback.nowPlaying()?.named?.lengthMs)
    }

    @Test
    fun followingStopsListeningToEveryApp() {
        allow()
        val playing = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        val other = player("com.other", "Other", "Another Song", "Someone")
        shadowOf(sessions).addController(playing)
        shadowOf(sessions).addController(other)
        followed()
        assertEquals(true, shadowOf(other).callbacks.isNotEmpty())
        // Another app starting doesn't leave the others listened to twice.
        val before = shadowOf(playing).callbacks.size
        shadowOf(sessions).addController(player("com.third", "Third", "Third Song", "Someone"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, shadowOf(playing).callbacks.size)
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Any>(), shadowOf(playing).callbacks + shadowOf(other).callbacks)
        // An app showing up later is listened to in its place.
        val later = player("com.later", "Later", "Song", "Band")
        followed()
        shadowOf(sessions).addController(later)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, shadowOf(later).callbacks.isNotEmpty())
    }

    @Test
    fun aLoneStationWithNoPlaybackStateNeedsSoundAndItsOwnMediaNotice() {
        allow()
        val station = player("com.streema.simpleradio", "Simple Radio", "Fixture FM", null)
        shadowOf(station).setPlaybackState(null)
        shadowOf(station).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build())
        shadowOf(sessions).addController(station)
        radioNotices.value = setOf(station.sessionToken)
        assertNull(playback.whatPlays())

        sounding()
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "Old Fixture", "Old Artist", at = NOW - LEFT_BEHIND_MS - 1, position = -1))
        assertEquals(Unnamed("com.streema.simpleradio", "Simple Radio", "Fixture FM", reportsState = false), playback.playingUnnamed().sessionless())
        assertNull(playback.nowPlaying())

        sounding(false)
        assertNull(playback.whatPlays())
    }

    @Test
    fun theStationOnlyCountsTheSoundWhenNoOtherSessionCouldBeItsSource() {
        allow()
        sounding()
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        shadowOf(station).setPlaybackState(null)
        shadowOf(station).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build())
        shadowOf(sessions).addController(station)
        radioNotices.value = setOf(station.sessionToken)
        // An app that says it stopped is not where the sound comes from, so the station still shows.
        val stopped = player("com.spotify.music", "Spotify", "Old Song", "Old Artist", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(stopped)
        assertEquals("Blue 100.7 FM", playback.playingUnnamed()?.name)

        // A second session with no state could be the one making the sound, so it is no one's.
        val other = player("com.example.player", "Player", song.title, song.artist, album = "Album")
        val reported = checkNotNull(other.playbackState)
        shadowOf(other).setPlaybackState(null)
        shadowOf(sessions).addController(other)
        assertNull(playback.whatPlays())

        // An app that reports playing wins, as it always did.
        shadowOf(other).setPlaybackState(reported)
        assertEquals(song.title, (playback.whatPlays() as WhatPlays.Named).song.named.title)
    }

    @Test
    fun aStoppedRadioSessionDoesNotBorrowAnotherAppsSound() {
        allow()
        sounding()
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val old = player(RadioNotice.PACKAGE, "Simple Radio", "Other FM", null)
        shadowOf(station).setPlaybackState(null)
        shadowOf(station).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build())
        shadowOf(sessions).addController(station)
        val shown = mutableListOf<String?>()
        val watch = CoroutineScope(Dispatchers.Unconfined).launch { playback.unnamedUpdates().collect { shown += it?.name } }
        collecting += watch
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(playback.whatPlays())
        radioNotices.value = setOf(old.sessionToken)
        assertNull(playback.whatPlays())
        radioNotices.value = setOf(station.sessionToken)
        assertEquals("Blue 100.7 FM", playback.playingUnnamed()?.name)
        shadowOf(Looper.getMainLooper()).idle()

        // The session and global audio stay active. Only the notification for Blue went away.
        radioNotices.value = emptySet()
        assertNull(playback.whatPlays())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(null, "Blue 100.7 FM", null), shown)
        watch.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, radioNotices.subscriptionCount.value)
    }

    @Test
    fun radioNoticeKeepsOnlyOngoingForegroundMediaSessionTokensFromSimpleRadio() {
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val listener = org.robolectric.Robolectric.buildService(NowPlayingListener::class.java).create().get()
        fun notice(pkg: String, ongoing: Boolean = true, service: Boolean = true, media: Boolean = true, token: Boolean = true): StatusBarNotification {
            val notification = Notification().apply {
                category = if (media) Notification.CATEGORY_TRANSPORT else Notification.CATEGORY_MESSAGE
                if (ongoing) flags = flags or Notification.FLAG_ONGOING_EVENT
                if (service) flags = flags or Notification.FLAG_FOREGROUND_SERVICE
                if (token) extras.putParcelable(Notification.EXTRA_MEDIA_SESSION, station.sessionToken)
            }
            listener.cancelAllNotifications()
            shadowOf(listener).addActiveNotification(pkg, 1, notification)
            return listener.activeNotifications.single()
        }
        try {
            RadioNotice.refresh(arrayOf(notice("other.app"), notice(RadioNotice.PACKAGE, ongoing = false),
                notice(RadioNotice.PACKAGE, service = false), notice(RadioNotice.PACKAGE, media = false), notice(RadioNotice.PACKAGE, token = false)))
            assertEquals(emptySet<MediaSession.Token>(), RadioNotice.tokens.value)
            RadioNotice.refresh(arrayOf(notice(RadioNotice.PACKAGE)))
            assertEquals(setOf(station.sessionToken), RadioNotice.tokens.value)
        } finally {
            RadioNotice.refresh(emptyArray())
        }
        assertEquals(emptySet<MediaSession.Token>(), RadioNotice.tokens.value)
    }

    @Test
    fun aRadioNotificationChangesTheStationUntilItIsRemovedOrAccessIsLost() {
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val service = org.robolectric.Robolectric.buildService(NowPlayingListener::class.java).create().get()
        val notice = Notification().apply {
            category = Notification.CATEGORY_TRANSPORT
            flags = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            extras.putParcelable(Notification.EXTRA_MEDIA_SESSION, station.sessionToken)
        }
        val shadow = shadowOf(service)
        val key = shadow.addActiveNotification(RadioNotice.PACKAGE, 1, notice)
        val posted = service.activeNotifications.single()
        try {
            service.onListenerConnected()
            assertEquals(setOf(station.sessionToken), RadioNotice.tokens.value)
            service.cancelNotification(key)
            service.onNotificationRemoved(posted)
            assertEquals(emptySet<MediaSession.Token>(), RadioNotice.tokens.value)
            shadow.addActiveNotification(RadioNotice.PACKAGE, 1, notice)
            service.onNotificationPosted(service.activeNotifications.single())
            assertEquals(setOf(station.sessionToken), RadioNotice.tokens.value)
        } finally {
            service.onListenerDisconnected()
        }
        assertEquals(emptySet<MediaSession.Token>(), RadioNotice.tokens.value)
    }

    @Test
    fun aSessionThatNamesNothingYetMatchesNoSong() {
        allow()
        // An app that says it plays, but not what.
        val starting = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(starting).setMetadata(null)
        shadowOf(sessions).addController(starting)
        assertTrue(playback.matching(song).isEmpty())
        assertNull(playback.recording(song))
    }

    @Test
    fun radioWithoutPlaybackStateDoesNotOfferASongOrTransport() {
        allow()
        sounding()
        val station = player(RadioNotice.PACKAGE, "Simple Radio", song.title, song.artist)
        shadowOf(station).setPlaybackState(null)
        shadowOf(station).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build())
        shadowOf(sessions).addController(station)
        radioNotices.value = setOf(station.sessionToken)
        assertNull(playback.nowPlaying())
        assertEquals(false, playback.playingUnnamed()?.reportsState)
        assertNull(playback.appFor(song, app = RadioNotice.PACKAGE))
        assertNull(playback.appFor(song))
        assertTrue(playback.matching(song).isEmpty())
        val paused = player("com.example.music", "Music", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(paused)
        assertEquals(paused, playback.appFor(song))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun aNoticeCannotMakeAnUnknownOrRemoteRouteLocal() {
        allow()
        sounding()
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        shadowOf(station).setPlaybackState(null)
        shadowOf(sessions).addController(station)
        radioNotices.value = setOf(station.sessionToken)
        assertNull(playback.whatPlays())
        shadowOf(station).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        assertNull(playback.whatPlays())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun playByPackageDoesNotAskASessionWithoutPlaybackState() {
        val radio = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val paused = checkNotNull(radio.playbackState)
        shadowOf(radio).setPlaybackState(null)
        shadowOf(sessions).addController(radio)
        playback.playApp(RadioNotice.PACKAGE)
        assertEquals(emptyList<String>(), asked())

        shadowOf(radio).setPlaybackState(paused)
        playback.playApp(RadioNotice.PACKAGE)
        assertEquals(listOf("play"), asked())
    }

    @Test
    fun aRouteChangeAloneUpdatesTheNotifiedRadioStation() {
        allow()
        sounding()
        val station = player(RadioNotice.PACKAGE, "Simple Radio", "Blue 100.7 FM", null)
        val local = PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build()
        val remote = PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build()
        shadowOf(station).setPlaybackState(null)
        shadowOf(station).setPlaybackInfo(local)
        shadowOf(sessions).addController(station)
        radioNotices.value = setOf(station.sessionToken)
        val shown = mutableListOf<String?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.unnamedUpdates().collect { shown += it?.name } }
        shadowOf(Looper.getMainLooper()).idle()
        for (route in listOf(remote, local)) {
            shadowOf(station).setPlaybackInfo(route)
            shadowOf(station).callbacks.toList().forEach { it.onAudioInfoChanged(route) }
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf("Blue 100.7 FM", null, "Blue 100.7 FM"), shown)
    }

    @Test
    fun aPlayerThatReportsItsStateLateIsFollowedWithoutAnotherMetadataEvent() {
        allow()
        val controller = player("com.example.music", "Music", song.title, song.artist)
        shadowOf(controller).setPlaybackState(null)
        shadowOf(sessions).addController(controller)
        val updates = followed()
        assertNull(updates.last())
        val callbacks = shadowOf(controller).callbacks.toList()
        assertTrue(callbacks.isNotEmpty())
        val started = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 500L, 1f, PLAYED_AT).build()
        shadowOf(controller).setPlaybackState(started)
        // Robolectric changes the getter but does not deliver the platform callback.
        callbacks.forEach { it.onPlaybackStateChanged(started) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("com.example.music", updates.last()?.appPackage)
        assertEquals(true, updates.last()?.clock?.playing)
    }

    @Test
    fun audioAloneDoesNotPickBetweenUnknownSessionsOrHideAReportedSong() {
        allow()
        sounding()
        val station = player("com.streema.simpleradio", "Simple Radio", "Fixture FM", null)
        val other = player("com.example.radio", "Other Radio", "Other FM", null)
        for (controller in listOf(station, other)) {
            shadowOf(controller).setPlaybackState(null)
            shadowOf(sessions).addController(controller)
        }
        assertNull(playback.whatPlays())

        shadowOf(sessions).addController(player("com.example.music", "Music", song.title, song.artist, album = "Fixture Album"))
        assertEquals(song.copy(album = "Fixture Album"), playback.nowPlaying()?.named)
    }

    @Test
    fun localSoundDoesNotPromoteAStatelessRemoteOrAPlayerWithoutATitle() {
        allow()
        sounding()
        val remote = player("com.example.remote", "Remote", "Remote FM", null)
        shadowOf(remote).setPlaybackState(null)
        shadowOf(remote).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        shadowOf(sessions).addController(remote)
        assertNull(playback.whatPlays())

        val local = player("com.example.local", "Local", " ", null)
        shadowOf(local).setPlaybackState(null)
        shadowOf(sessions).addController(local)
        assertNull(playback.whatPlays())
    }

    @Test
    fun aTabLeftBehindWithoutAPlaceIsNoSong() {
        allow()
        sounding()
        // Says it plays "YouTube Music", but not where, and hasn't said anything for long.
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "YouTube Music", "music.youtube.com", at = NOW - LEFT_BEHIND_MS - 1, position = -1))
        assertNull(playback.nowPlaying())
        // Said just now, it's still named, but with no place to follow.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.radio", "Radio", "Blinding Lights", "The Weeknd", album = "Live", at = NOW, position = -1))
        assertEquals(song.copy(album = "Live"), playback.nowPlaying()?.named)
        assertNull(playback.nowPlaying()?.clock)
        assertNull(followed().last())
        // Silent for no longer than that, or saying it's at the very start, it's still named.
        for ((at, position) in listOf(NOW - LEFT_BEHIND_MS to -1L, NOW - LEFT_BEHIND_MS - 1 to 0L)) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.radio", "Radio", "Blinding Lights", "The Weeknd", album = "Live", at = at, position = position))
            assertEquals("$at $position", song.copy(album = "Live", playedBy = "com.radio"), playback.nowPlaying()?.metadata)
        }
        // As the phone's own clock counts it too, which the app keeps time by.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.radio", "Radio", "Blinding Lights", "The Weeknd", album = "Live", at = android.os.SystemClock.elapsedRealtime(), position = -1))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LEFT_BEHIND_MS + 1))
        assertNull(MediaSessionPlayback(app).nowPlaying())
    }

    @Test
    fun whatPlaysOnAnotherDeviceIsntWhatThePhonePlays() {
        allow()
        sounding()
        // A video on the computer, shown through KDE Connect, says where it is more often than the music app on the phone.
        val computer = player("org.kde.kdeconnect_tp", "KDE Connect", "Fake Talk Show - Episode 12", "Fake Channel", at = NOW)
        shadowOf(computer).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        shadowOf(sessions).addController(computer)
        assertNull(playback.nowPlaying())
        shadowOf(sessions).addController(player("com.music", "Music", "Blinding Lights", "The Weeknd", album = "After Hours", at = NOW - 60_000))
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
    }

    @Test
    fun aSongNamedByItsPlayerKeepsItsPlaybackRate() {
        allow()
        sounding()
        val music = player("com.music", "Music", "Blinding Lights", "The Weeknd", album = "After Hours", at = NOW)
        shadowOf(music).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 42_000, 1.05f, NOW).build())
        shadowOf(sessions).addController(music)
        assertEquals(1.05f, playback.nowPlaying()?.clock?.speed)
    }

    @Test
    fun aSongAComputerPlaysIsFollowedWhenThePhonePlaysNothing() {
        allow()
        fun computer(title: String, artist: String, album: String? = null) = player("org.kde.kdeconnect_tp", "KDE Connect", title, artist, album = album, at = NOW).also {
            shadowOf(it).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        }
        // A music player on the computer, shown through KDE Connect (#609): the phone itself is quiet.
        val strawberry = computer("Blinding Lights", "The Weeknd", album = "After Hours")
        shadowOf(sessions).addController(strawberry)
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
        assertEquals(42_000L, playback.nowPlaying()?.clock?.positionMs)
        assertEquals(song.title, playback.recording(song)?.title)
        // Followed, so its controls reach it.
        assertEquals(strawberry.sessionToken, playback.appFor(song)?.sessionToken)
        assertEquals(false, followed().last()?.video)

        // What the phone itself plays comes first, though the computer said where it is later.
        sounding()
        shadowOf(sessions).addController(player("com.music", "Music", "Save Your Tears", "The Weeknd", album = "After Hours", at = NOW - 60_000))
        assertEquals("Save Your Tears", playback.nowPlaying()?.named?.title)

        // A browser's music video on the computer, saying it's one, is its song, followed as a video.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(computer("The Weeknd - Blinding Lights (Official Video)", "TheWeekndVEVO"))
        assertEquals(song, playback.nowPlaying()?.named)
        assertNull(playback.nowPlaying()?.clock)
        // Spotify's page in a browser names it by the page's title.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(computer("Blinding Lights - song and lyrics by The Weeknd | Spotify", "Spotify"))
        assertEquals(song, playback.nowPlaying()?.named)
        // A computer's video that only puts a dash in its name isn't taken for a song.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(computer("Fake Talk Show - Episode 12", "Fake Channel"))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun aSongAMusicAppCastsToATvIsWhatThePhonePlays() {
        allow()
        fun remote(controller: MediaController) = controller.also {
            shadowOf(it).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        }
        // Cast, the phone itself plays nothing, and the computer's video shown through KDE Connect still isn't it.
        shadowOf(sessions).addController(remote(player("org.kde.kdeconnect_tp", "KDE Connect", "Fake Talk Show - Episode 12", "Fake Channel", at = NOW)))
        shadowOf(sessions).addController(remote(player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours", at = NOW - 60_000)))
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
        assertEquals(song.title, playback.recording(song)?.title)

        // A song the phone itself plays comes first, though the cast one said where it is later.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(remote(player("com.spotify.music", "Spotify", "Save Your Tears", "The Weeknd", album = "After Hours", at = NOW)))
        shadowOf(sessions).addController(player("com.music", "Music", "Blinding Lights", "The Weeknd", album = "After Hours", at = NOW - 60_000))
        assertEquals("Save Your Tears", playback.nowPlaying()?.named?.title)
        sounding()
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
    }

    @Test
    fun aVideosPlaceIsntGivenAsItsSongsButIsFollowedAsAVideo() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", "The Weeknd - Blinding Lights (Official Video)", "TheWeekndVEVO"))
        assertEquals(song, playback.nowPlaying()?.named)
        assertNull(playback.nowPlaying()?.clock)
        assertEquals(true, followed().last()?.video)
        // A music app's place is the song's.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals(42_000L, playback.nowPlaying()?.clock?.positionMs)
        assertEquals(false, followed().last()?.video)
    }

    @Test
    fun theOnePlayingWinsOverOnePausedOnTheSameSong() {
        allow()
        shadowOf(sessions).addController(player("com.paused", "Paused", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(player("com.playing", "Playing", "Blinding Lights", "The Weeknd"))
        assertEquals("Playing", followed().last()?.app)
    }

    @Test
    fun theSongPlayingOnThePhoneIsNamedWithWhereItIsAndTheAppPlayingIt() {
        // Not allowed yet, Android shows nothing. Empty rather than unset, which would keep what another test allowed.
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        assertNull(playback.nowPlaying())
        allow()
        sounding()
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals(Heard.Song(song.copy(album = "After Hours", playedBy = "com.spotify.music"), appleMusicId = null, offsetMs = 42_000, startedAtMs = PLAYED_AT,
            app = "com.spotify.music", session = playback.matching(song).single().session), playback.nowPlaying())
    }

    @Test
    fun onlyAnAppPlayingSomethingNamesIt() {
        allow()
        sounding()
        // Paused, with no title, with no metadata, or Crosstune itself: none are a song playing.
        shadowOf(sessions).addController(player("com.paused", "Paused", "Something Else", "Someone", state = PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(player("com.notitle", "No Title", "", "Someone"))
        shadowOf(sessions).addController(MediaController(app, MediaSession(app, "com.nothing").sessionToken).also { shadowOf(it).setPackageName("com.nothing") })
        shadowOf(sessions).addController(player(app.packageName, "Crosstune", "Its Own Preview", "Someone"))
        assertNull(playback.nowPlaying())

        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
    }

    @Test
    fun localFilesWithThinTagsStillCountAsPlaying() {
        allow()
        sounding()
        // A file that names its artist is a song; one that names nobody plays with no song named, and is listened to.
        for ((input, expected) in listOf(
            Triple("org.videolan.vlc", "Fake Artist - Fake Song.mp3", null) to MusicMetadata("Fake Song", "Fake Artist"),
            Triple("org.videolan.vlc", "Fake Song", "Unknown Artist") to null,
            Triple("com.sec.android.app.music", "Fake Artist - Fake Song", "<unknown>") to MusicMetadata("Fake Song", "Fake Artist"),
            Triple("com.maxmpz.audioplayer", "Fake Song", "") to null,
            Triple("com.example.player", "Fake Artist - Fake Song.FLAC", "unknown") to MusicMetadata("Fake Song", "Fake Artist"),
            Triple("com.example.player", "Unknown Artist - Fake Song.ogg", null) to null,
            Triple("com.example.player", "AUD-20240101-WA0003.opus", "<unknown>") to null
        )) {
            val (packageName, title, artist) = input
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player(packageName, "Player", title, artist))
            assertEquals(title, expected, playback.nowPlaying()?.named)
            // Followed by what the app has where the artist goes, as the app has it, and shown by its title as a song's is read.
            val shown = mapOf("Unknown Artist - Fake Song.ogg" to "Fake Song", "AUD-20240101-WA0003.opus" to "AUD-20240101-WA0003")[title] ?: title
            assertEquals(title, if (expected == null) Unnamed(packageName, "Player", shown, artist = artist.orEmpty()) else null, playback.playingUnnamed().sessionless())
        }
        // A title with a real artist is a song, even one shaped like a recording's name.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.example.player", "Player", "Demo 20230415", "Fake Artist", album = "Fake Album"))
        assertEquals(MusicMetadata("Demo 20230415", "Fake Artist", album = "Fake Album"), playback.nowPlaying()?.named)
        assertNull(playback.playingUnnamed())
    }

    @Test
    fun aRadioSongsTrailingSeparatorDoesNotReachItsLookups() {
        allow()
        sounding()
        val expected = MusicMetadata("Fake Song", "Fake Artist", album = "Fake Radio Stream")
        for (dash in listOf("-", "–", "—")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.radio", "Fake Radio", "Fake Song $dash ", "Fake Artist", album = "Fake Radio Stream"))
            assertEquals(dash, expected, playback.nowPlaying()?.named)
            assertEquals(dash, "com.example.radio", playback.appFor(expected)?.packageName)
            assertEquals(dash, "com.example.radio", followed(expected).last()?.appPackage)
        }
    }

    @Test
    fun anAppThatStillSaysItPlaysLongAfterItStoppedIsNotBelieved() {
        allow()
        // A browser tab left saying it plays, and the app really playing, which said where it is since.
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "Cuando Perriabas", "Bad Bunny", album = "Single", at = PLAYED_AT - 10_000_000))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours"))
        // Nothing sounding: neither is, really.
        sounding(false)
        assertNull(playback.nowPlaying())
        sounding()
        assertEquals(song.copy(album = "After Hours"), playback.nowPlaying()?.named)
    }

    @Test
    fun aVideoIsNamedAsTheSongItsTitleNames() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "The Weeknd - Blinding Lights (Official Video)", "TheWeekndVEVO"))
        assertEquals(song, playback.nowPlaying()?.named)
        // A title that's only what a video adds names nothing.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "(Official Video)", "Someone"))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun anArtistsOwnVideoAndLocalizedMusicTagsAreOfferedAsPlaying() {
        allow()
        sounding()
        for ((title, artist) in listOf("The Weeknd - Blinding Lights" to "The Weeknd", "Blinding Lights (Video Oficial)" to "The Weeknd")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", title, artist))
            assertEquals(song, playback.nowPlaying()?.named)
        }
    }

    @Test
    fun aVideoThatDoesntSayItsMusicIsNoSong() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.google.android.youtube", "YouTube", "A New Approach To An Ancient Linux Terminal Problem", "Brodie Robertson"))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun aMusicAppsSongIsTakenAsItsNamed() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Here Comes The Sun - Remastered 2019", "The Beatles", album = "Abbey Road"))
        assertEquals(MusicMetadata("Here Comes The Sun - Remastered 2019", "The Beatles", album = "Abbey Road"), playback.nowPlaying()?.named)
    }

    @Test
    fun musicAppsWithoutAnAlbumKeepTheirSongNamesAndPlaybackPosition() {
        allow()
        sounding()
        for (service in MusicService.entries.filter { it != MusicService.YOUTUBE && it != MusicService.YOUTUBE_MUSIC }) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player(service.packageName, service.name, "River - Road", "The Walkers", duration = 180_000))
            val song = MusicMetadata("River - Road", "The Walkers", lengthMs = 180_000, recordingId = "${service.packageName}:duration:180000")
            val heard = playback.nowPlaying()
            assertEquals(service.name, song, heard?.named)
            assertEquals(service.name, 42_000L, heard?.offsetMs)
            assertEquals(service.name, false, followed(song).last()?.video)
        }
    }

    @Test
    fun youTubeMusicVideosAreReadAsTheSongTheyNameAndItsSongsStayWhole() = MusicService.YOUTUBE_MUSIC.packageNames.forEach { music ->
        allow()
        sounding()
        // ReVanced's and the like, patched from it, too.
        // As YouTube Music names them: a video, its official one included, has no album; a song has its own.
        for ((playing, heard) in listOf(
            Triple("Queen - Bohemian Rhapsody (Lyrics)", "7clouds", null) to MusicMetadata("Bohemian Rhapsody", "Queen"),
            Triple("Never Gonna Give You Up", "Rick Astley", null) to MusicMetadata("Never Gonna Give You Up", "Rick Astley"),
            Triple("Bohemian Rhapsody - Remastered 2011", "Queen", "A Night at the Opera") to MusicMetadata("Bohemian Rhapsody - Remastered 2011", "Queen", lengthMs = 354_000)
        )) {
            val (title, artist, album) = playing
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player(music, "YouTube Music", title, artist, album = album, duration = 354_000))
            val now = playback.nowPlaying()
            assertEquals(title, heard.copy(recordingId = "$music:duration:354000", album = album), now?.named)
            // Where a video is isn't where its song is.
            assertEquals(title, if (album == null) null else 42_000L, now?.offsetMs)
            assertEquals(title, album == null, followed(heard).last()?.video)
        }
    }

    @Test
    fun youTubeMusicAlbumlessSessionsRecoverOnlyAnInstrumentalAlbumFromDisplaySubtitle() {
        allow()
        sounding()
        val music = MusicService.YOUTUBE_MUSIC.packageName
        // When YouTube Music omits METADATA_KEY_ALBUM but puts "Artist • Instrumental Album" in DISPLAY_SUBTITLE,
        // recover the instrumental album while keeping video classification intact.
        for (subtitle in listOf(
            "Madlib & Madvillain • Madvillainy Instrumentals",
            "Madlib & Madvillain •  Madvillainy Instrumentals  • 2004"
        )) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(
                player(
                    music, "YouTube Music", "Accordian", "Madlib & Madvillain",
                    album = null, duration = 114_000,
                    art = mapOf(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE to subtitle)
                )
            )
            val now = requireNotNull(playback.nowPlaying())
            assertEquals(subtitle, "Madvillainy Instrumentals", now.named.album)
            assertEquals(subtitle, "Madvillainy Instrumentals", now.named.instrumentalAlbum)
            assertNull(subtitle, now.offsetMs)
            assertEquals(subtitle, true, followed(now.named).last()?.video)
        }

        // Regular videos and non-instrumental or mismatched subtitles stay album-less videos.
        for ((title, artist, subtitle) in listOf(
            Triple("Queen - Bohemian Rhapsody (Lyrics)", "7clouds", "7clouds"),
            Triple("Never Gonna Give You Up", "Rick Astley", "Rick Astley • 1.6B views"),
            Triple("Bohemian Rhapsody", "Queen", "Queen • A Night at the Opera"),
            Triple("Accordian", "Madlib & Madvillain", "Other Artist • Madvillainy Instrumentals")
        )) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(
                player(
                    music, "YouTube Music", title, artist,
                    album = null, duration = 200_000,
                    art = mapOf(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE to subtitle)
                )
            )
            val now = requireNotNull(playback.nowPlaying())
            assertNull(subtitle, now.named.album)
            assertNull(subtitle, now.named.instrumentalAlbum)
            assertEquals(subtitle, true, followed(now.named).last()?.video)
        }

        // An unparseable video title with no album still yields no song.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player(music, "YouTube Music", "(Official Video)", "Band", album = null))
        assertNull(playback.nowPlaying())
    }

    @Test
    fun aBuildPatchedFromAnAppIsAskedAndOpenedAsThatApp() {
        val patched = "app.morphe.android.apps.youtube.music"
        val official = MusicService.YOUTUBE_MUSIC.packageName
        allow()
        shadowOf(sessions).addController(player(patched, "YouTube Music", "Other", "Band"))
        assertTrue(runBlocking { playback.playSong(song, official, "https://music.youtube.com/watch?v=other000000") })
        assertTrue(woken.isEmpty())
        assertEquals("Other", runBlocking { playback.plays(official).first() }?.song?.title)
        // Only the patched build installed, the song's opened there.
        shadowOf(app).checkActivities(true)
        val opens = ComponentName(patched, "$patched.UrlActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(opens)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            opens, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https") }
        )
        assertTrue(playback.openSong(official, "https://music.youtube.com/watch?v=other000000"))
        assertEquals(patched, shadowOf(app).nextStartedActivity.`package`)
        assertFalse(playback.openSong("com.example.gone", "https://music.youtube.com/watch?v=other000000"))
        // Installed, YouTube Music is an app of its own, and not running: it's woken to be asked, and what the build plays isn't its.
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = official })
        assertFalse(runBlocking { playback.playSong(song, official, "https://music.youtube.com/watch?v=other000000") })
        assertEquals(listOf(MusicService.YOUTUBE_MUSIC.packageNames), woken)
        assertNull(runBlocking { playback.plays(official).first() })
    }

    @Test
    fun qobuzOpensThroughAScreenThatLeavesTimeToOpenItAgainAndOtherAppsDirectly() {
        val qobuz = MusicService.QOBUZ.packageName
        val link = "https://play.qobuz.com/track/1"
        // With nothing to open it, that's said, and nothing's started.
        assertFalse(playback.openSong(qobuz, link))
        assertNull(shadowOf(app).nextStartedActivity)
        val opens = ComponentName(qobuz, "$qobuz.DeepLink")
        shadowOf(app.packageManager).addActivityIfNotPresent(opens)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            opens, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https"); addDataAuthority("open.qobuz.com", null) }
        )
        assertTrue(playback.openSong(qobuz, link))
        val through = shadowOf(app).nextStartedActivity
        assertEquals(OpenSongActivity::class.java.name, through.component?.className)
        assertTrue(through.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        // It opens the song there, the way the app's own link does, and closes.
        val screen = org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, through).create().get()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(qobuz, opened.`package`)
        assertEquals("https://open.qobuz.com/track/1", opened.dataString)
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(screen.isFinishing)
        // Any other app, with nothing to open again, is opened as it was.
        assertTrue(playback.openSong("com.spotify.music", "https://open.spotify.com/track/1"))
        val direct = shadowOf(app).nextStartedActivity
        assertEquals("com.spotify.music", direct.`package`)
        assertEquals("https://open.spotify.com/track/1", direct.dataString)
        assertTrue(direct.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun tidalSearchReplacesThePreviousQueryAndCancelsAnOlderPendingSearch() {
        shadowOf(app).checkActivities(true)
        val tidal = MusicService.TIDAL.packageName
        val target = ComponentName(tidal, "$tidal.DeepLink")
        shadowOf(app.packageManager).addActivityIfNotPresent(target)
        shadowOf(app.packageManager).addIntentFilterForActivity(target, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("tidal")
        })
        for (query in listOf("First", "Second")) {
            assertTrue(playback.openSong(tidal, MusicService.TIDAL.searchUrl(query)))
            val through = requireNotNull(shadowOf(app).nextStartedActivity)
            assertEquals(OpenSongActivity::class.java.name, through.component?.className)
            org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, through).create()
            val before = requireNotNull(shadowOf(app).nextStartedActivity)
            assertEquals("tidal://my-collection", before.dataString)
            assertTrue(before.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        }
        // A second request replaces the pending first search instead of reopening the old one later.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val second = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals("tidal://search?q=Second", second.dataString)
        assertEquals(tidal, second.`package`)
        assertTrue(second.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(shadowOf(app).nextStartedActivity)

        // Switching services also cancels the search, through either launch path.
        val spotify = MusicService.SPOTIFY.packageName
        val spotifyScreen = ComponentName(spotify, "$spotify.Player")
        shadowOf(app.packageManager).addActivityIfNotPresent(spotifyScreen)
        shadowOf(app.packageManager).addIntentFilterForActivity(spotifyScreen, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("https")
        })
        for (throughScreen in listOf(false, true)) {
            assertTrue(playback.openSong(tidal, MusicService.TIDAL.searchUrl("Old")))
            val waiting = requireNotNull(shadowOf(app).nextStartedActivity)
            org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, waiting).create()
            assertEquals("tidal://my-collection", shadowOf(app).nextStartedActivity.dataString)
            val next = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://open.spotify.com/track/new")).setPackage(spotify)
            if (throughScreen) {
                assertTrue(app.openLeavingTimeToOpenAgain(next))
                val bridge = requireNotNull(shadowOf(app).nextStartedActivity)
                org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, bridge).create()
            } else {
                assertTrue(app.tryStartMusicActivity(next))
            }
            assertEquals(next.dataString, shadowOf(app).nextStartedActivity.dataString)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
            assertNull("The old TIDAL search must not cover the new service", shadowOf(app).nextStartedActivity)
        }
    }

    @Test
    fun onATvAYouTubeMusicSongOpensInYouTubesTvApp() {
        // YouTube Music's TV app opens its home for a song's link; YouTube's plays it, as YouTube's.
        shadowOf(app).checkActivities(true)
        val tv = ComponentName(MusicService.YOUTUBE_TV, "${MusicService.YOUTUBE_TV}.ShellActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(tv)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            tv, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https") }
        )
        assertTrue(playback.openSong(MusicService.YOUTUBE_MUSIC.packageName, "https://music.youtube.com/watch?v=other000000&list=RDAMVMother000000"))
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(MusicService.YOUTUBE_TV, opened.`package`)
        assertEquals("https://www.youtube.com/watch?v=other000000&list=RDAMVMother000000", opened.dataString)
        // What it plays is YouTube's.
        assertEquals(MusicService.YOUTUBE, MusicService.ofPackage(MusicService.YOUTUBE_TV))
        // Other services' links, and YouTube Music's that aren't its site, go to their own apps only.
        assertEquals(listOf(MusicService.SPOTIFY.packageName to "https://open.spotify.com/track/x"), MusicService.SPOTIFY.appLinks("https://open.spotify.com/track/x"))
        assertEquals(MusicService.YOUTUBE_MUSIC.packageNames, MusicService.YOUTUBE_MUSIC.appLinks("vnd.youtube.music:x").map { it.first })
        assertEquals(MusicService.YOUTUBE_MUSIC.packageNames, MusicService.YOUTUBE_MUSIC.appLinks("https://www.youtube.com/watch?v=x").map { it.first })
    }

    @Test
    fun aSongOpensInAnAppThatTakesOnlyItsOwnLinksThroughOneOfThose() {
        // Qobuz's app opens open.qobuz.com, as Qobuz shares, and no web player link (#673).
        shadowOf(app).checkActivities(true)
        val qobuz = ComponentName(MusicService.QOBUZ.packageName, "${MusicService.QOBUZ.packageName}.DeepLinkActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(qobuz)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            qobuz, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https"); addDataAuthority("open.qobuz.com", null) }
        )
        assertTrue(playback.openSong(MusicService.QOBUZ.packageName, "https://play.qobuz.com/track/12"))
        org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, shadowOf(app).nextStartedActivity).create()
        assertEquals("https://open.qobuz.com/track/12", shadowOf(app).nextStartedActivity.dataString)
    }

    @Test
    fun linksAnAppDoesntOpenAreTriedAfterInTheFormItDoes() {
        val qobuz = MusicService.QOBUZ.packageName
        // Qobuz's app has no link to a search for something: a path after /search opens its home, and it ignores a query (#673).
        assertEquals(
            listOf(qobuz to "https://play.qobuz.com/search?q=Song%20Band", qobuz to "https://open.qobuz.com/search"),
            MusicService.QOBUZ.appLinks("https://play.qobuz.com/search?q=Song%20Band")
        )
        assertEquals("https://open.qobuz.com/album/studio2", MusicService.QOBUZ.appLinks("https://play.qobuz.com/album/studio2?ref=x").last().second)
        assertEquals("https://open.qobuz.com/search", MusicService.QOBUZ.appLinks("https://play.qobuz.com/search").last().second)
        assertEquals(
            "deezer-query://www.deezer.com/search?query=Song%20Band%20%26%20Co",
            MusicService.DEEZER.appLinks(MusicService.DEEZER.searchUrl("Song Band & Co")).last().second
        )
        assertEquals("tidal://search?q=Song%20Band%20%26%20Co", MusicService.TIDAL.appLinks(MusicService.TIDAL.searchUrl("Song Band & Co")).last().second)
        // What the apps open themselves goes as it is, and nothing else.
        for (link in listOf(
            "https://www.deezer.com/track/1", "https://www.deezer.com/search", "https://www.deezer.com/en/search/x", "https://deezer.page.link/x",
            "https://listen.tidal.com/search/x", "https://listen.tidal.com/search", "https://tidal.com/browse/track/1", "deezer://www.deezer.com/search/x"
        )) {
            val service = if ("deezer" in link) MusicService.DEEZER else MusicService.TIDAL
            assertEquals(link, listOf(service.packageName to link), service.appLinks(link))
        }
        assertEquals(listOf(qobuz to "https://open.qobuz.com/track/12"), MusicService.QOBUZ.appLinks("https://open.qobuz.com/track/12"))
        assertEquals(listOf(MusicService.SPOTIFY.packageName to "https://play.qobuz.com/track/12"), MusicService.SPOTIFY.appLinks("https://play.qobuz.com/track/12"))
        assertEquals(listOf(MusicService.DEEZER.packageName to "https://listen.tidal.com/search?q=x"), MusicService.DEEZER.appLinks("https://listen.tidal.com/search?q=x"))
    }

    @Test
    fun bandcampsAppIsAskedForASongBySearchAsItOpensNoPageOfItsWebsite() {
        val bandcamp = MusicService.BANDCAMP.packageName
        // A search link holds what to ask; a song's page doesn't, so it's asked for by the name it's given.
        val search = MusicService.BANDCAMP.searchUrl("Song Band & Co")
        assertEquals("Song Band & Co", MusicService.BANDCAMP.appSearch(search, asking = null))
        assertEquals("Song Band & Co", MusicService.BANDCAMP.appSearch(search, asking = "Other"))
        assertEquals("Song Band", MusicService.BANDCAMP.appSearch("https://band.bandcamp.com/track/song", asking = "Song Band"))
        assertNull(MusicService.BANDCAMP.appSearch("https://band.bandcamp.com/track/song", asking = null))
        assertNull(MusicService.BANDCAMP.appSearch("https://band.bandcamp.com/track/song", asking = " "))
        assertNull(MusicService.BANDCAMP.appSearch("https://bandcamp.com/search", asking = null))
        assertNull(MusicService.BANDCAMP.appSearch("not a link", asking = "Song Band"))
        // Other apps open their links, or are asked another way.
        assertNull(MusicService.QOBUZ.appSearch(MusicService.QOBUZ.searchUrl("Song"), asking = "Song"))
        assertNull(MusicService.searchIn(MusicService.SPOTIFY.packageName, "https://open.spotify.com/track/x", "Song"))
        assertNull(MusicService.searchIn(bandcamp, "https://band.bandcamp.com/track/song", null))
        val intent = checkNotNull(MusicService.searchIn(bandcamp, "https://band.bandcamp.com/track/song", "Song Band")) { "Expected MusicService.searchIn(bandcamp, \"https://band.bandcamp.com/track/song\", \"Song Band\") to be non-null" }
        assertEquals(Intent.ACTION_SEARCH, intent.action)
        assertEquals(ComponentName(bandcamp, MusicService.BANDCAMP_SEARCH_ACTIVITY), intent.component)
        assertEquals("Song Band", intent.getStringExtra(SearchManager.QUERY))
    }

    @Test
    fun aSearchIsSentToBandcampsAppTwiceAndAnAppThatIsGoneIsLeftToTheBrowser() {
        shadowOf(app).checkActivities(true)
        val bandcamp = MusicService.BANDCAMP.packageName
        val component = ComponentName(bandcamp, MusicService.BANDCAMP_SEARCH_ACTIVITY)
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEARCH).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        assertTrue(playback.openSong(bandcamp, MusicService.BANDCAMP.searchUrl("Song Band")))
        // Through a screen of its own, which leaves time for the second however long Crosstune's been up.
        val through = shadowOf(app).nextStartedActivity
        assertEquals(OpenSongActivity::class.java.name, through.component?.className)
        assertTrue(org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, through).create().get().isFinishing)
        // The second goes a moment after the first, once the app has started.
        val first = shadowOf(app).nextStartedActivity
        assertNull(shadowOf(app).nextStartedActivity)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SECOND_START_MS))
        val sent = listOf(first, shadowOf(app).nextStartedActivity)
        assertTrue(sent.all { it.action == Intent.ACTION_SEARCH && it.getStringExtra(SearchManager.QUERY) == "Song Band" && it.component == component })
        assertNull(shadowOf(app).nextStartedActivity)
        // A song's page holds no words to ask for, and an app that isn't there takes nothing.
        assertFalse(playback.openSong(bandcamp, "https://band.bandcamp.com/track/song"))
        shadowOf(app.packageManager).removeActivity(component)
        assertFalse(playback.openSong(bandcamp, MusicService.BANDCAMP.searchUrl("Song Band")))
    }

    @Test
    fun aLinkAnAppDoesntOpenDoesntCountAsOpeningIt() = runBlocking {
        allow()
        val qobuz = MusicService.QOBUZ.packageName
        val session = player(qobuz, "Qobuz", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(session)
        val fails = CoroutineScope(Dispatchers.Unconfined).async { playback.resume(song) }
        shadowOf(session).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(fails.await())
        assertFalse(playback.openSong(qobuz, "https://play.qobuz.com/track/12"))
        // Nothing of Qobuz's is in front, so there's nothing to stay behind.
        playback.comesBack()
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun comingBackWithNothingOpenedYetComesBack() {
        playback.comesBack()
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
    }

    @Test
    fun comingBackWithoutOverlayLeavesANotificationThatBringsTheCardBack() {
        ShadowSettings.setCanDrawOverlays(false)
        playback.comesBack()
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        val notice = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals(app.getString(R.string.return_title), notice.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(app.getString(R.string.return_text), notice.notification.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(notice.notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, app.getSystemService(NotificationManager::class.java).getNotificationChannel("return").importance)
        val back = shadowOf(notice.notification.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, back.component?.className)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT, back.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS, returnNoticeMode(checkNotNull(notice.notification.contentIntent) { "Expected notice.notification.contentIntent to be non-null" }))
        app.dismissReturnToCard()
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    /** Android 14 is the first release that records who may start an activity from a notification. */
    @Test
    @Config(sdk = [34])
    fun theWayBackNoticeMayStartTheCardFromAndroidFourteen() {
        ShadowSettings.setCanDrawOverlays(false)
        playback.comesBack()
        val notice = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS, returnNoticeMode(checkNotNull(notice.notification.contentIntent) { "Expected notice.notification.contentIntent to be non-null" }))
    }

    @Test
    fun theWayBackIsAskedOnceUntilNotificationsAreAllowed() {
        ShadowSettings.setCanDrawOverlays(false)
        val asked = mutableListOf<String>()
        assertTrue(app.askToReturnToCard { asked += it })
        assertEquals(listOf(android.Manifest.permission.POST_NOTIFICATIONS), asked)
        // Asked already, a later card doesn't ask again.
        assertFalse(app.askToReturnToCard { asked += it })
        assertEquals(1, asked.size)
        // Allowed, or able to show over other apps, there's nothing to ask.
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().remove(KEY_ASKED_RETURN).commit()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(app.askToReturnToCard { asked += it })
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        ShadowSettings.setCanDrawOverlays(true)
        assertFalse(app.askToReturnToCard { asked += it })
        assertEquals(1, asked.size)
    }

    /** Before Android 13 a notification needs no permission, so nothing is asked. */
    @Test
    @Config(sdk = [31])
    fun beforeAndroidThirteenTheWayBackIsNotAsked() {
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(app.askToReturnToCard { error("asked") })
    }

    /** Android 13 is the first release that can ask, and it does when notifications are still off. */
    @Test
    @Config(sdk = [33])
    fun onAndroidThirteenTheWayBackIsAskedWhenNotificationsAreOff() {
        ShadowSettings.setCanDrawOverlays(false)
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().remove(KEY_ASKED_RETURN).commit()
        val asked = mutableListOf<String>()
        assertTrue(app.askToReturnToCard { asked += it })
        assertEquals(listOf(android.Manifest.permission.POST_NOTIFICATIONS), asked)
    }

    private fun returnNoticeMode(open: android.app.PendingIntent) =
        shadowOf(open).options?.getInt("android.activity.pendingIntentCreatorBackgroundActivityStartMode", -1) ?: -1

    @Test
    fun comingBackOverOtherAppsDoesntPostThatNotification() {
        ShadowSettings.setCanDrawOverlays(true)
        playback.comesBack()
        assertEquals(MainActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test
    fun qobuzOpenedIsLeftInFrontWhenItOnlyPlaysThere() = runBlocking {
        allow()
        val qobuz = MusicService.QOBUZ.packageName
        val session = player(qobuz, "Qobuz", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(session)
        val fails = CoroutineScope(Dispatchers.Unconfined).async { playback.resume(song) }
        shadowOf(session).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(fails.await())
        assertTrue(playback.playsOnlyInFront(qobuz))
        val component = ComponentName(qobuz, "$qobuz.DeepLinkActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            component, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https"); addDataAuthority("play.qobuz.com", null) }
        )
        assertTrue(playback.openSong(qobuz, "https://play.qobuz.com/track/12"))
        assertEquals(OpenSongActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        // Behind Crosstune it would stop, and the screen that opened it counts as opening it.
        playback.comesBack()
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test
    fun bandcampAskedBySearchIsLeftInFrontWhenItOnlyPlaysThere() = runBlocking {
        allow()
        val bandcamp = MusicService.BANDCAMP.packageName
        val session = player(bandcamp, "Bandcamp", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(session)
        val fails = CoroutineScope(Dispatchers.Unconfined).async { playback.resume(song) }
        shadowOf(session).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(fails.await())
        assertTrue(playback.playsOnlyInFront(bandcamp))
        val component = ComponentName(bandcamp, MusicService.BANDCAMP_SEARCH_ACTIVITY)
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEARCH).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        assertTrue(playback.openSong(bandcamp, MusicService.BANDCAMP.searchUrl("Song Band")))
        org.robolectric.Robolectric.buildActivity(OpenSongActivity::class.java, shadowOf(app).nextStartedActivity).create()
        assertEquals(bandcamp, shadowOf(app).nextStartedActivity.component?.packageName)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SECOND_START_MS))
        shadowOf(app).nextStartedActivity
        // Behind Crosstune it would stop, and the search that opened it counts as opening it.
        playback.comesBack()
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test
    fun aSpotifyPagePlayingInABrowserIsItsSong() {
        allow()
        sounding()
        // A browser names a page that says nothing of what it plays by its title, on its site (#590).
        shadowOf(sessions).addController(player("com.android.chrome", "Chrome", "new trick – música, letra e videoclipe de ROSÉ | Spotify", "open.spotify.com"))
        assertEquals(MusicMetadata("new trick", "ROSÉ"), playback.nowPlaying()?.named)
    }

    @Test
    fun aFileOfNoArtistPlaysWithoutOneAndACompilationsIsReadFromItsTitle() {
        allow()
        sounding()
        // Android's word for a file with no artist is no artist (#591): the file plays (#780), with no song named, so it's listened to.
        shadowOf(sessions).addController(player("com.other.player", "Other", "Your FYP, but make it a playlist (256k)", "<unknown>", album = "Downloads"))
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.other.player", "Other", "Your FYP, but make it a playlist (256k)", artist = "<unknown>"), playback.playingUnnamed().sessionless())
        // A compilation's file names its artist in the title, whatever the language it says so in.
        for (various in listOf("Various Artists", "Varios Artistas", "VA")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.other.player", "Other", "Vanishing Point - Provision", various, album = "Metal Compilation"))
            assertEquals(MusicMetadata("Provision", "Vanishing Point", album = "Metal Compilation"), playback.nowPlaying()?.named?.copy(lengthMs = null))
            assertEquals(MusicMetadata("Provision", "Vanishing Point", album = "Metal Compilation", playedBy = "com.other.player"), playback.recording(MusicMetadata("Provision", "Vanishing Point"))?.copy(lengthMs = null, recordingId = null))
        }
        // With no artist in its title either, it plays, but there's nobody to name, so it's listened to.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.other.player", "Other", "Provision", "Various Artists", album = "Metal Compilation"))
        assertNull(playback.nowPlaying())
        assertEquals("Provision", playback.playingUnnamed()?.name)
    }

    @Test
    fun aRadioStationIsPlayedWithNoSongNamed() {
        allow()
        sounding()
        // As VRadio names a station it has no song for: no artist, its own name as the album, a length that grows (#998).
        val cover = "https://example.com/logo.png"
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "RTP Antena 2", "", album = "VRadio", duration = 120_000, art = mapOf(MediaMetadata.METADATA_KEY_ART_URI to cover)))
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2", cover), playback.playingUnnamed().sessionless())
        // An artist named as the app that plays them is a song, as "Trust Me" by Pandora in the Pandora app.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.pandora.android", "Pandora", "Trust Me", "Pandora", album = "Fake Album"))
        assertEquals(MusicMetadata("Trust Me", "Pandora", album = "Fake Album"), playback.nowPlaying()?.named?.copy(lengthMs = null))
        assertNull(playback.playingUnnamed())
        // As Radio Garden names one: the station, where it is as the artist, and no length, as a video has.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.jonathanpuckey.radiogarden", "Radio Garden", "Fake FM", "Lisbon, Portugal", duration = -1))
        assertNull(playback.nowPlaying())
        assertEquals("Fake FM", playback.playingUnnamed()?.name)
        // A station that sends what it plays, as ICY says it, names the song.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Artist - Fake Song", "", album = "VRadio"))
        assertEquals(MusicMetadata("Fake Song", "Fake Artist", album = "VRadio"), playback.nowPlaying()?.named?.copy(lengthMs = null))
        assertNull(playback.playingUnnamed())
    }

    /**
     * As VRadio played a station on a TV (Issue #1581): no ID, and as the song's length, how long its stream has played and up
     * to 3 minutes more, said longer each minute the song plays on, with the stream's place as the song's.
     */
    private fun MediaController.radioSays(
        title: String,
        lengthMs: Long,
        position: Long,
        at: Long,
        album: String = "VRadio",
        playing: Boolean = true,
        artist: String = "Fake Artist",
        mediaId: String? = null,
        sendStateCallback: Boolean = true,
    ) {
        val mode = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val state = PlaybackState.Builder().setState(mode, position, 1f, at).setActions(2_355).build()
        shadowOf(this).setPlaybackState(state)
        if (sendStateCallback) shadowOf(this).executeOnPlaybackStateChanged(state)
        val meta = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist).putString(MediaMetadata.METADATA_KEY_ALBUM, album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs)
            .apply { mediaId?.let { putString(MediaMetadata.METADATA_KEY_MEDIA_ID, it) } }
            .build()
        shadowOf(this).executeOnMetadataChanged(meta)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aRadioFollowsAndPausesTheSongHeardEvenThoughTheStreamIsLonger() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio",
            at = NOW, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val heard = MusicMetadata("Fake Song", "Fake Artist", lengthMs = 240_000)
        val seen = followed(heard)
        assertEquals(364_000L, seen.last()?.clock?.positionMs)
        playback.playPause(heard, false)
        assertEquals(listOf("pause"), asked())
        for (wrong in listOf(heard.copy(artist = "Other Artist"), heard.copy(title = "Other Song"),
            heard.copy(recordingId = "com.ilv.vradio:duration:120000"))) {
            assertNull(playback.appFor(wrong))
            playback.playPause(wrong, false)
            assertEquals(emptyList<String>(), asked())
        }
        radio.radioSays("Other Song", 600_000, 424_000, NOW + 60_000)
        assertNull(seen.last())
        playback.playPause(heard, false)
        assertEquals(emptyList<String>(), asked())
        // A different player with the same label still has to play the right recording.
        shadowOf(sessions).addController(player("org.example.player", "VRadio", "Fake Song", "Fake Artist",
            album = "VRadio", at = NOW, position = 364_000, duration = 540_000))
        assertNull(playback.appFor(heard))
        playback.playPause(heard, false)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun theDurationOfAnOrdinaryPlayerStillDistinguishesRecordingsAtTheLimit() {
        allow()
        sounding()
        val app = "org.example.player"
        val track = MusicMetadata("Fake Song", "Fake Artist")
        shadowOf(sessions).addController(player(app, "VRadio", track.title, track.artist, album = "VRadio", duration = 240_000))
        fun plays(length: Long?) = playback.appFor(track.copy(lengthMs = length))?.packageName
        assertEquals(app, plays(null))
        assertEquals(app, plays(240_000))
        for (sign in listOf(-1, 1)) {
            assertEquals(app, plays(240_000 + sign * ExactMatcher.SAME_LENGTH_MS))
            assertNull(plays(240_000 + sign * (ExactMatcher.SAME_LENGTH_MS + 1)))
        }
    }

    @Test
    fun aRadioNamesTheSongWithoutAnAlbumWhenNothingIsHeard() = runBlocking {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist",
            at = NOW, position = 364_000, duration = 540_000))
        val fallback = PlayingFirst(playback, SongHearing { Heard.Nothing }).listen()
        assertEquals("Fake Song", (fallback as? Heard.Song)?.metadata?.title)
        assertEquals("Fake Artist", playback.nowPlaying()?.metadata?.artist)
        assertNull(playback.songForRecognition()?.clock)
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Song - Live", "Fake Artist"))
        assertEquals("Fake Song - Live", playback.nowPlaying()?.metadata?.title)
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Artist - ", "Fake Artist"))
        assertEquals("Fake Artist", playback.nowPlaying()?.metadata?.title)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun theSleepTimerWaitsForTheNextRadioSongEvenWhenTheStreamHasOutlastedTheRecording() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio",
            at = NOW, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val timer = SleepTimer(playback, scope) { NOW }
        try {
            timer.afterSong(MusicMetadata("Fake Song", "Fake Artist", lengthMs = 240_000))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(emptyList<String>(), asked())
            assertEquals(Sleep(), timer.set.value)
            radio.radioSays("Other Song", 540_000, position = 365_000, at = NOW)
            assertEquals(listOf("pause"), asked())
            assertNull(timer.set.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aRadioKeepsTheLengthOfTheRecordingHeardInTheStream() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio",
            at = NOW, position = 364_000, duration = 540_000))
        val heard = MusicMetadata("Fake Song", "Fake Artist", lengthMs = 240_000)
        val playing = checkNotNull(playback.recording(heard))
        val song = RecordingKey.asPlayed(heard, playing)
        assertEquals(240_000L, song.lengthMs)
        assertEquals(240_000L, followed(song).last()?.durationMs)
        assertEquals(240_000L, followed(heard).last()?.durationMs)
        assertEquals(240_000L, followed(song).last()?.recordingDuration(song))
    }

    @Test
    fun aSessionThatNamesNoArtistGivesNoRecordingOfTheSong() {
        allow()
        sounding()
        val app = "org.example.player"
        shadowOf(sessions).addController(player(app, "Player", "Fake Song", null))
        val track = MusicMetadata("Fake Song", "Fake Artist")
        // Asked for by name, the session has the song, but with no one named as its artist it names no recording of it.
        assertEquals(app, playback.appFor(track)?.packageName)
        assertNull(playback.recording(track))
    }

    @Test
    fun aSessionWithNothingNamedIsFollowedWithNoLengthAndAsNoVideo() {
        allow()
        sounding()
        val app = "org.example.player"
        val untitled = player(app, "Player", "", null)
        shadowOf(untitled).setMetadata(null)
        shadowOf(sessions).addController(untitled)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(MusicMetadata("", "", unnamed = true), app).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val followed = checkNotNull(seen.last())
        assertEquals(app, followed.appPackage)
        assertNull(followed.durationMs)
        assertFalse(followed.video)
    }

    @Test
    fun aRadioWithNoAlbumStillHasAStreamClock() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake Artist - Fake Song", "Fake Artist",
            at = NOW, position = 364_000, duration = 540_000))
        val heard = MusicMetadata("Fake Song", "Fake Artist", lengthMs = 240_000)
        val stream = checkNotNull(followed(heard).last())
        assertEquals(heard.title, playback.nowPlaying()?.metadata?.title)
        assertTrue(stream.streamClock)
        assertFalse(stream.video)
    }

    @Test
    fun aRadioNamesBothSongsButOnlyTheHearingSaysWhereTheyAre() = runBlocking {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio",
            at = NOW - 240_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        fun named(title: String): Heard.Song {
            val song = checkNotNull(playback.nowPlaying())
            assertEquals(title, song.metadata.title)
            assertEquals(song, playback.songForRecognition())
            return song
        }
        val first = named("Fake Song")
        radio.radioSays("Other Song", 780_000, position = 604_000, at = NOW)
        val next = named("Other Song")
        assertEquals(listOf(null, null), listOf(first.offsetMs, next.offsetMs))
        assertNull(first.startedAtMs)
        assertNull(next.startedAtMs)
        val heard = Heard.Song(MusicMetadata("Other Song", "Fake Artist"), null, offsetMs = 12_000, startedAtMs = NOW)
        assertEquals(heard, PlayingFirst(playback, SongHearing { heard }).listen())
        assertEquals(next, PlayingFirst(playback, SongHearing { Heard.Nothing }).listen())
        // Neither the label nor an unseekable four-minute song makes another app a stream.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("org.example.player", "VRadio", "Other Song", "Fake Artist", album = "VRadio",
            at = NOW, position = 64_000, duration = 240_000, actions = 2_355))
        val ordinary = named("Other Song")
        assertEquals(64_000L, ordinary.offsetMs)
        assertEquals(ordinary, PlayingFirst(playback, SongHearing { error("the player already placed the song") }).listen())
    }

    @Test
    fun aSongARadioSaysLongerEachMinuteItPlaysOnStaysOneRecordingTillTheNextSong() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song (1969)", "Fake Artist", album = "VRadio", at = NOW - 180_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val first = checkNotNull(playback.nowPlaying()).metadata
        assertEquals(540_000L, first.lengthMs)
        assertEquals("com.ilv.vradio:duration:540000", first.recordingId)
        assertNull(first.songDurationMs)
        val offered = offered()
        val seen = followed(first)
        // Each minute it says a minute more, and where it played on to.
        radio.radioSays("Fake Song (1969)", 600_000, position = 424_000, at = NOW - 120_000)
        assertEquals(first, playback.nowPlaying()?.metadata)
        // Even when the playback state callback flushes (and duplicates identically) before metadata arrives, it stays one recording.
        val splitState = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 483_500, 1f, NOW - 60_000).setActions(2_355).build()
        shadowOf(radio).setPlaybackState(splitState)
        shadowOf(radio).executeOnPlaybackStateChanged(splitState)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(radio).executeOnPlaybackStateChanged(splitState)
        shadowOf(Looper.getMainLooper()).idle()
        radio.radioSays("Fake Song (1969)", 660_000, position = 483_500, at = NOW - 60_000, sendStateCallback = false)
        assertEquals(first, playback.nowPlaying()?.metadata)
        // A -8 s drift stays within SAME_LENGTH_MS and keeps 540 s.
        radio.radioSays("Fake Song (1969)", 652_000, position = 483_500, at = NOW - 60_000, sendStateCallback = false)
        assertEquals(first, playback.nowPlaying()?.metadata)
        radio.radioSays("Fake Song (1969)", 660_000, position = 483_500, at = NOW - 60_000, sendStateCallback = false)
        assertEquals(first, playback.nowPlaying()?.metadata)
        assertEquals(listOf(first), offered.map { it?.metadata }.distinct())
        assertEquals(first.recordingId, playback.recording(first)?.recordingId)
        assertNotNull("the song stopped being followed", seen.last())
        // Its clock still goes by how long it says it has played (Issue #998).
        assertEquals(660_000L, seen.last()?.durationMs)
        val follow = checkNotNull(seen.last())
        assertNull(follow.recordingDuration(first))
        assertNull(follow.recordingDuration(null))
        // Retained growing radio lengths are not stored as extra SteadyLengths (Issue #1644).
        val steady = SteadyLengths(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, android.content.Context.MODE_PRIVATE))
        assertEquals(listOf(540_000L), steady.known("Fake Song (1969)", "Fake Artist"))

        // The next song is another recording, of its own length as it said it first.
        radio.radioSays("Other Song (1970)", 720_000, position = 544_000, at = NOW)
        val next = checkNotNull(playback.nowPlaying()).metadata
        assertEquals(720_000L, next.lengthMs)
        assertEquals("com.ilv.vradio:duration:720000", next.recordingId)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun theSleepTimerRecognizesARadioSongTheScreenHasSeenGrow() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio", at = NOW - 120_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        offered()
        radio.radioSays("Fake Song", 600_000, position = 424_000, at = NOW - 60_000)
        val heard = checkNotNull(playback.nowPlaying())
        assertEquals(540_000L, heard.metadata.lengthMs)

        // The timer has its own playback source and keeps listening when the screen closes.
        val source = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val timer = SleepTimer(source, scope) { NOW }
        try {
            timer.afterSong(heard.metadata, heard.app, heard.session)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(emptyList<String>(), asked())
            assertNotNull(timer.set.value)
            collecting.single().cancel()
            radio.radioSays("Fake Song", 660_000, position = 484_000, at = NOW)
            assertEquals(heard.metadata, source.nowPlaying()?.metadata)
            assertNotNull(timer.set.value)
            radio.radioSays("Other Song", 720_000, position = 544_000, at = NOW)
            assertEquals(listOf("pause"), asked())
            assertNull(timer.set.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aRadioSessionThatLeavesAndReturnsDoesNotInheritItsOldLength() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio", at = NOW - 60_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        assertEquals(540_000L, playback.nowPlaying()?.metadata?.lengthMs)
        shadowOf(sessions).clearControllers()
        assertNull(playback.nowPlaying())

        // The app can activate the same session again after a gap, even with the same title.
        radio.radioSays("Fake Song", 600_000, position = 424_000, at = NOW)
        shadowOf(sessions).addController(radio)
        assertEquals(600_000L, playback.nowPlaying()?.metadata?.lengthMs)
    }

    @Test
    fun aRadioClockReadTwiceBeforeTheLengthGrowsStillCountsAsProgress() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio", at = NOW - 60_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val first = checkNotNull(playback.nowPlaying()).metadata
        radio.radioSays("Fake Song", 540_000, position = 424_000, at = NOW)
        repeat(2) { assertEquals(first, playback.nowPlaying()?.metadata) }
        radio.radioSays("Fake Song", 600_000, position = 424_000, at = NOW)
        assertEquals(first, playback.nowPlaying()?.metadata)
    }

    @Test
    fun aRadioWatchMeasuresProgressFromWhereTheListenerRejoined() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio", at = NOW - 120_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val first = checkNotNull(playback.nowPlaying()).metadata
        // A seek happened while nobody was listening. The first callback advances from the new position.
        radio.radioSays("Fake Song", 540_000, position = 24_000, at = NOW - 60_000)
        offered()
        radio.radioSays("Fake Song", 600_000, position = 84_000, at = NOW)
        assertEquals(first, playback.nowPlaying()?.metadata)
    }

    @Test
    fun aRadioClockCarriesAcrossReadersOnlyWhileSomeoneIsListening() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song", "Fake Artist", album = "VRadio", at = NOW - 120_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        offered()
        val first = checkNotNull(playback.nowPlaying()).metadata
        // The screen hears the clock. The timer joins before the longer duration arrives.
        val state = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 424_000, 1f, NOW - 60_000).build()
        shadowOf(radio).executeOnPlaybackStateChanged(state)
        shadowOf(Looper.getMainLooper()).idle()
        val timer = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val seen = followed(first, timer)
        collecting.first().cancel()
        radio.radioSays("Fake Song", 600_000, position = 424_000, at = NOW - 60_000, sendStateCallback = false)
        assertEquals(600_000L, seen.last()?.durationMs)
        assertEquals(first, timer.nowPlaying()?.metadata)

        // After a gap, a callback from the old watch and Android's projected clock are no evidence of progress.
        val old = shadowOf(radio).callbacks.single()
        collecting.last().cancel()
        shadowOf(Looper.getMainLooper()).idle()
        offered()
        old.onPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 484_000, 1f, NOW).build())
        radio.radioSays("Fake Song", 660_000, position = 484_000, at = NOW, sendStateCallback = false)
        assertEquals(660_000L, playback.nowPlaying()?.metadata?.lengthMs)
    }

    @Test
    fun filesWithTheSameTagsHaveTheirOwnLengthsWhenTheQueueItemOrUriChanges() {
        allow()
        sounding()
        val player = player("com.example.player", "Player", "Fake Song", "Fake Artist", album = "Fake Album")
        shadowOf(sessions).addController(player)
        fun file(id: Long, path: Int, length: Long, position: Long): MusicMetadata {
            shadowOf(player).setPlaybackState(PlaybackState.Builder().setActiveQueueItemId(id)
                .setState(PlaybackState.STATE_PLAYING, position, 1f, NOW).build())
            shadowOf(player).setMetadata(MediaMetadata.Builder(player.metadata)
                .putString(MediaMetadata.METADATA_KEY_MEDIA_URI, "file:///music/$path.mp3")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, length).build())
            return checkNotNull(playback.nowPlaying()).metadata
        }
        assertEquals(180_000L, file(1, 1, 180_000, 10_000).lengthMs)
        val second = file(2, 2, 240_000, 60_000)
        assertEquals(240_000L, second.lengthMs)
        assertEquals("com.example.player:duration:240000", second.recordingId)
        assertEquals(300_000L, file(3, 2, 300_000, 90_000).lengthMs)
        assertEquals(360_000L, file(3, 3, 360_000, 120_000).lengthMs)
    }

    @Test
    fun aRadioSongPausedAndResumedStillKeepsItsFirstLength() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song (1969)", "Fake Artist", album = "VRadio", at = NOW - 240_000, position = 364_000, duration = 540_000)
        shadowOf(sessions).addController(radio)
        val offered = offered()
        val first = checkNotNull(playback.nowPlaying()).metadata
        assertEquals(540_000L, first.lengthMs)
        // Minute 1: retains 540 s when VRadio says 600 s.
        radio.radioSays("Fake Song (1969)", 600_000, position = 424_000, at = NOW - 180_000)
        assertEquals(first, playback.nowPlaying()?.metadata)
        // Pause for 60 s at 434 s, then resume at 434 s with duration still 600 s.
        radio.radioSays("Fake Song (1969)", 600_000, position = 434_000, at = NOW - 120_000, playing = false)
        radio.radioSays("Fake Song (1969)", 600_000, position = 434_000, at = NOW - 60_000, playing = true)
        assertEquals(first, playback.nowPlaying()?.metadata)
        // Minute 2 (60 s after resume): 660 s still matches the resumed clock and keeps 540 s.
        radio.radioSays("Fake Song (1969)", 660_000, position = 494_000, at = NOW, playing = true)
        assertEquals(first, playback.nowPlaying()?.metadata)
        assertEquals(listOf(first), offered.filterNotNull().map { it.metadata }.distinct())
    }

    @Test
    fun aRadioSongSaidFromItsStartAndAsLateAsAnAppMayBeKeepsItsFirstLength() {
        allow()
        sounding()
        // As VRadio said on a TV as a song began: from 0.
        val radio = player("com.ilv.vradio", "VRadio", "Fake Song (1969)", "Fake Artist", album = "VRadio", at = NOW - 120_000, position = 0, duration = 120_000)
        shadowOf(sessions).addController(radio)
        assertEquals(120_000L, playback.nowPlaying()?.metadata?.lengthMs)
        radio.radioSays("Fake Song (1969)", 180_000, position = 60_000, at = NOW - 60_000)
        assertEquals(120_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Two seconds behind where it was going, as late as an app may say so, it still played on.
        radio.radioSays("Fake Song (1969)", 240_000, position = 118_000, at = NOW)
        assertEquals(120_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // A late restart to 0 drops the retained length.
        radio.radioSays("Fake Song (1969)", 240_000, position = 0, at = NOW)
        assertEquals(240_000L, playback.nowPlaying()?.metadata?.lengthMs)
        ShadowMediaSessionManager.reset()
        // Exactly 8 s longer is within SAME_LENGTH_MS (not retained), so it returns 188 s; +9 s longer while playing on keeps the first.
        val other = player("com.ilv.vradio", "VRadio", "Other Song (1970)", "Fake Artist", album = "VRadio", at = NOW - 120_000, position = 10_000, duration = 180_000)
        shadowOf(sessions).addController(other)
        assertEquals(180_000L, playback.nowPlaying()?.metadata?.lengthMs)
        other.radioSays("Other Song (1970)", 188_000, position = 70_000, at = NOW - 60_000)
        assertEquals(188_000L, playback.nowPlaying()?.metadata?.lengthMs)
        other.radioSays("Other Song (1970)", 196_000, position = 70_000, at = NOW - 60_000, playing = false)
        assertEquals(196_000L, playback.recording(MusicMetadata("Other Song (1970)", "Fake Artist"))?.lengthMs)
        // Playing on to +9 s longer keeps 196 s.
        other.radioSays("Other Song (1970)", 196_000, position = 70_000, at = NOW - 60_000, playing = true)
        assertEquals(196_000L, playback.nowPlaying()?.metadata?.lengthMs)
        other.radioSays("Other Song (1970)", 205_000, position = 130_000, at = NOW, playing = true)
        assertEquals(196_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Shrinking duration takes the new shorter length.
        other.radioSays("Other Song (1970)", 150_000, position = 130_000, at = NOW)
        assertEquals(150_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Same title with a different artist starts a new recording length.
        other.radioSays("Other Song (1970)", 220_000, position = 130_000, at = NOW, artist = "Another Artist")
        assertEquals(220_000L, playback.nowPlaying()?.metadata?.lengthMs)
    }

    @Test
    fun aSongSaidLongerWithNoWordItPlayedOnIsAsLongAsSaidThen() {
        allow()
        sounding()
        // Android 16 projects getPlaybackState() forward even on a metadata-only duration correction with no state callback,
        // including right after unwatched -> watched or background -> foreground watch restarts.
        val early = player("com.example.early", "Early", "Fake Song", "Fake Artist", album = "Fake Album", at = NOW - 15_000, position = 1_000, duration = 180_000)
        shadowOf(sessions).addController(early)
        // Unwatched read first, then watch starts with Android 16's projected getter on unchanged duration, then metadata-only growth.
        assertEquals(180_000L, playback.nowPlaying()?.metadata?.lengthMs)
        shadowOf(early).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 4_000, 1f, NOW - 12_000).setActions(2_355).build())
        val job1 = CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect {} }.also { collecting += it }
        shadowOf(Looper.getMainLooper()).idle()
        early.radioSays("Fake Song", 240_000, position = 6_000, at = NOW - 10_000, album = "Fake Album", sendStateCallback = false)
        assertEquals(240_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Real callback advances heard state, then app backgrounds (cancels watcher) and foregrounds with projected getter + metadata-only growth.
        early.radioSays("Fake Song", 240_000, position = 8_000, at = NOW - 8_000, album = "Fake Album")
        job1.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(early).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 12_000, 1f, NOW - 4_000).setActions(2_355).build())
        val job2 = CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect {} }.also { collecting += it }
        shadowOf(Looper.getMainLooper()).idle()
        early.radioSays("Fake Song", 290_000, position = 14_000, at = NOW - 2_000, album = "Fake Album", sendStateCallback = false)
        assertEquals(290_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Put right as it plays with the same position (not moving forward) also takes the new length.
        early.radioSays("Fake Song", 340_000, position = 14_000, at = NOW, album = "Fake Album")
        assertEquals(340_000L, playback.nowPlaying()?.metadata?.lengthMs)
        job2.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        // A player with a media ID keeps its recording ID anyway, so duration corrections always apply immediately.
        val withId = player("com.example.id", "WithId", "Tagged Song", "Fake Artist", album = "Fake Album", art = mapOf(MediaMetadata.METADATA_KEY_MEDIA_ID to "track-1"), at = NOW - 5_000, position = 1_000, duration = 180_000)
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(withId)
        assertEquals(180_000L, playback.nowPlaying()?.metadata?.lengthMs)
        withId.radioSays("Tagged Song", 240_000, position = 6_000, at = NOW, album = "Fake Album", mediaId = "track-1")
        assertEquals(240_000L, playback.nowPlaying()?.metadata?.lengthMs)
        ShadowMediaSessionManager.reset()
        // A preview, then the whole song under its name, from its start.
        val music = player("com.example.player", "Player", "Fake Song", "Fake Artist", album = "Fake Album", at = NOW - 25_000, position = 4_000, duration = 30_000)
        shadowOf(sessions).addController(music)
        assertEquals(30_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Further on than it said, but well behind where it was going, as after a seek back: it didn't play on.
        music.radioSays("Fake Song", 200_000, position = 20_000, at = NOW, album = "Fake Album")
        assertEquals(200_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // From its start, it started over.
        music.radioSays("Fake Song", 230_000, position = 0, at = NOW, album = "Fake Album")
        assertEquals(230_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Paused further on, it isn't playing on either.
        music.radioSays("Fake Song", 260_000, position = 5_000, at = NOW, album = "Fake Album", playing = false)
        assertEquals(260_000L, playback.recording(MusicMetadata("Fake Song", "Fake Artist"))?.lengthMs)
        // Said longer again where it doesn't say where it is, it can't be playing on, so that's its length too.
        music.radioSays("Fake Song", 330_000, position = PlaybackState.PLAYBACK_POSITION_UNKNOWN, at = NOW, album = "Fake Album")
        assertEquals(330_000L, playback.nowPlaying()?.metadata?.lengthMs)
        // Nor, said where it is again, did it play on from anywhere it said.
        music.radioSays("Fake Song", 400_000, position = 250_000, at = NOW, album = "Fake Album")
        assertEquals(400_000L, playback.nowPlaying()?.metadata?.lengthMs)
    }

    @Test
    fun pausedRadioGardenDoesNotUseAnotherAppsSound() {
        allow()
        sounding()
        val station = "1LIVE"
        val radio = player(RadioGarden.PACKAGE, "Radio Garden", station, null, at = NOW)
        val morphe = player("app.morphe.android.apps.youtube.music", "YT Music Morphe", song.title, song.artist,
            state = PlaybackState.STATE_PAUSED, album = "After Hours")
        shadowOf(sessions).addController(radio)
        shadowOf(sessions).addController(morphe)
        val stations = mutableListOf<String?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.unnamedUpdates().collect { stations += it?.name } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(station, stations.last())

        fun switchTo(playing: MediaController, paused: MediaController) {
            val started = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).build()
            val stopped = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 0f, NOW).build()
            shadowOf(playing).setPlaybackState(started)
            shadowOf(paused).setPlaybackState(stopped)
            shadowOf(paused).executeOnPlaybackStateChanged(stopped)
            shadowOf(playing).executeOnPlaybackStateChanged(started)
            shadowOf(Looper.getMainLooper()).idle()
        }

        // The phone stays audible while focus moves between the apps. Radio Garden keeps its station metadata.
        switchTo(morphe, radio)
        assertNull(stations.last())
        assertEquals(morphe.packageName, playback.nowPlaying()?.app)

        switchTo(radio, morphe)
        assertEquals(station, stations.last())
        assertNull(playback.nowPlaying())
    }

    @Test
    fun radioGardenStationMetadataCannotBeOpenedOrMatchedAsASong() {
        allow()
        sounding()
        val station = "Artist - Song"
        val packageName = RadioGarden.PACKAGE
        shadowOf(sessions).addController(player(packageName, "Radio Garden", station, "Cologne", album = "Radio Garden"))
        val item = MediaSession.QueueItem(MediaDescription.Builder().setTitle(station).setSubtitle(station).build(), 0)
        queues[packageName] = listOf(item)

        val unnamed = checkNotNull(playback.playingUnnamed())
        assertEquals(station, unnamed.name)
        assertNull(unnamed.queueSong)
        assertNull(unnamed.asSong)
        assertNull(playback.songForRecognition())
        assertTrue(playback.matching(MusicMetadata(station, "Cologne")).isEmpty())
        assertNotNull(playback.appFor(unnamed.played, app = packageName))
    }

    @Test
    fun anotherAppsQueueDoesNotNameItsStation() {
        allow()
        sounding()
        val packageName = "com.example.radio"
        shadowOf(sessions).addController(player(packageName, "Other Radio", "1LIVE", null))
        val item = MediaSession.QueueItem(MediaDescription.Builder().setTitle("1LIVE").setSubtitle("The Kid LAROI - A PLACE TO GO").build(), 0)
        queues[packageName] = listOf(item)
        assertNull(checkNotNull(playback.playingUnnamed()).queueSong)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aRadioStationWithABroadcastCaptionKeepsItsWholeName() {
        allow()
        sounding()
        val title = "Fake FM - Hits 24/7"
        val app = "com.ilv.vradio"
        shadowOf(sessions).addController(player(app, "VRadio", title, "", album = "VRadio", actions = PlaybackState.ACTION_SEEK_TO))
        assertNull(playback.nowPlaying())
        val station = Unnamed(app, "VRadio", title, caption = true)
        assertEquals(WhatPlays.Nameless(station), playback.whatPlays().sessionless())
        val wrong = MusicMetadata("Hits 24/7", "Fake FM")
        playback.seekTo(wrong, 10_000, app)
        playback.playPause(wrong, false, app)
        assertEquals(emptyList<String>(), asked())
        playback.playPause(station.played, false, app)
        assertEquals(listOf("pause"), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aBroadcastCaptionCannotOpenOrControlASongWithItsFullName() {
        allow()
        sounding()
        val title = "Fake FM - Hits 24/7"
        val app = "com.ilv.vradio"
        shadowOf(sessions).addController(player(app, "VRadio", title, "", album = "VRadio", actions = PlaybackState.ACTION_SEEK_TO))
        val song = MusicMetadata(title, "Fake Artist")
        playback.seekTo(song, 10_000, app)
        playback.playPause(song, false, app)
        assertEquals(emptyList<String>(), asked())
        val station = checkNotNull(playback.playingUnnamed())
        assertNull(station.asSong)
        assertTrue(station.said)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aCreditedAudioFilenameCanBeFollowedAndControlled() {
        allow()
        val packageName = "com.example.player"
        for (name in listOf("Live.mp3", "Paperkite.flac", "Acoustic.OPUS")) {
            ShadowMediaSessionManager.reset()
            val session = player(packageName, "Player", "Fixture Artist - $name", "", duration = 200_000L)
            shadowOf(sessions).addController(session)
            val song = MusicMetadata(name.substringBeforeLast('.'), "Fixture Artist")
            assertNull(name, playback.appFor(song.copy(artist = "Wrong Artist"), app = packageName))
            assertNull(name, playback.appFor(MusicMetadata("Fixture Artist", ""), app = packageName))
            val prefix = MusicMetadata("Fixture Artist", "Wrong Artist")
            assertNull(name, playback.appFor(prefix, app = packageName))
            playback.seekTo(prefix, 10_000, packageName)
            playback.playPause(prefix, false, packageName)
            assertEquals(name, emptyList<String>(), asked())
            assertEquals(name, session, playback.appFor(song, app = packageName))
            playback.seekTo(song, 10_000, packageName)
            playback.playPause(song, false, packageName)
            assertEquals(name, listOf("seekTo 10000", "pause"), asked())
            assertEquals(name, session, playback.appFor(song.copy(artist = ""), app = packageName))
            val fullTitle = MusicMetadata("Fixture Artist - ${song.title}", "")
            assertEquals(name, session, playback.appFor(fullTitle, app = packageName))
            val fullBy = fullTitle.copy(title = "Fixture Artist – ${song.title}", artist = "Fixture Artist")
            assertEquals(name, session, playback.appFor(fullBy, app = packageName))
            assertNull(name, playback.appFor(fullBy.copy(artist = "Wrong Artist"), app = packageName))
            if (name == "Paperkite.flac") {
                assertNull(name, playback.appFor(song.copy(title = "Paperkite (Live)"), app = packageName))
            }
        }
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anArtistlessRecordingLabelCannotControlTheTitleWithoutItsTag() {
        allow()
        sounding()
        val app = "com.other.player"
        shadowOf(sessions).addController(player(app, "Other", "Fake Song - Remastered", "", album = "Fake Album"))
        playback.playPause(MusicMetadata("Fake Song", "Fake Artist"), false, app)
        assertEquals(emptyList<String>(), asked())
        assertNull(checkNotNull(playback.playingUnnamed()).asSong)
    }

    @Test
    fun whatPlayedLastOnThePhoneComesFirstNamedOrNot() {
        allow()
        sounding()
        // With no title at all, it still plays, named by nothing.
        shadowOf(sessions).addController(player("com.example.player", "Player", "", null, at = PLAYED_AT + 1))
        assertEquals(Unnamed("com.example.player", "Player", null), playback.playingUnnamed().sessionless())
        // The one that played last is the one told.
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "RTP Antena 2", "", at = PLAYED_AT + 2))
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2"), playback.playingUnnamed().sessionless())
        // A song that played before it doesn't take its place, as the sleep timer and practice have the station too.
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", at = PLAYED_AT))
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2"), playback.playingUnnamed().sessionless())
        // A song played since does.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "RTP Antena 2", "", at = PLAYED_AT + 2))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", at = PLAYED_AT + 3))
        assertEquals(song, playback.nowPlaying()?.named)
        assertNull(playback.playingUnnamed())
    }

    @Test
    fun anAppNamingNoSongCountsOnlyWhilePlaying() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "RTP Antena 2", "", state = PlaybackState.STATE_PAUSED))
        assertNull(playback.playingUnnamed())
        // Played on a speaker elsewhere, it counts, away, as the phone has nothing of it to hear.
        ShadowMediaSessionManager.reset()
        val cast = player("com.ilv.vradio", "VRadio", "RTP Antena 2", "")
        shadowOf(cast).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
        shadowOf(sessions).addController(cast)
        assertEquals(true, playback.playingUnnamed()?.away)
        // Nor with no access to what apps play.
        ShadowMediaSessionManager.reset()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        NotificationManagerCompat.getEnabledListenerPackages(app)
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "RTP Antena 2", ""))
        assertNull(playback.playingUnnamed())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppNamingNoSongIsFollowedAndAskedByItsPackageWhateverItCallsItPausedToo() {
        allow()
        sounding()
        // A file with no title at all, as a player may name one.
        val file = player("com.example.player", "Fake Player", "", null)
        shadowOf(sessions).addController(file)
        val unnamed = checkNotNull(playback.playingUnnamed())
        assertEquals(Unnamed("com.example.player", "Fake Player", null), unnamed.sessionless())
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(unnamed.played, unnamed.app).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.clock?.playing)
        // Its buttons reach it by its package; by its name, which is none, nothing does.
        playback.playPause(unnamed.played, false, unnamed.app)
        playback.skip(unnamed.played, true, unnamed.app)
        assertEquals(listOf("pause", "skipToNext"), asked())
        playback.playPause(unnamed.played, false)
        playback.skip(unnamed.played, true)
        assertEquals(emptyList<String>(), asked())
        // Paused, it no longer counts as playing, but it's still followed, paused, as a song is.
        shadowOf(file).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 42_000, 0f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(playback.playingUnnamed())
        assertEquals(false, seen.last()?.clock?.playing)
        playback.playPause(unnamed.played, true, unnamed.app)
        assertEquals(listOf("play"), asked())
        // Stopped, it has nothing to follow.
        shadowOf(file).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongIsNeverTakenForWhatItsAppPlaysWithNoSongNamed() {
        allow()
        sounding()
        // The same app plays a song now: asked by package for what named none, it isn't that.
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Fake Song", "Fake Band"))
        playback.playPause(MusicMetadata("", ""), false, "com.example.player")
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongAskedOfAnAppIsNeverWhatItPlaysWithNoSongNamed() {
        allow()
        sounding()
        val fakeSong = MusicMetadata("Fake Song", "Fake Band")
        // A card's song asked of its app, as it loads with no title yet, or as it plays a station: it isn't that.
        listOf(player("com.example.player", "Fake Player", "", null), player("com.example.player", "Fake Player", "Fake FM", "")).forEach { other ->
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(other)
            val seen = mutableListOf<Following?>()
            collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(fakeSong, "com.example.player").collect { seen += it } }
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(seen.last())
            playback.seekTo(fakeSong, 10_000, "com.example.player")
            playback.playPause(fakeSong, false, "com.example.player")
            assertEquals(emptyList<String>(), asked())
        }
        // The station is reached as it's called, there.
        playback.playPause(MusicMetadata("Fake FM", ""), false, "com.example.player")
        assertEquals(listOf("pause"), asked())
    }

    /** [controller] played elsewhere, on a speaker or a computer, as Android says. */
    private fun elsewhere(controller: MediaController) = controller.also {
        shadowOf(it).setPlaybackInfo(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE).build())
    }

    @Test
    fun aMirroredBrowserTitleCanHaveTheBarWhileRecognitionListensToTheRoom() {
        allow()
        sounding(false)
        val nearby = Heard.Song(MusicMetadata("Demo", "Fake Band"), null)
        val listener = PlayingFirst(playback, SongHearing { nearby }, SongHearing { error("The phone is quiet") })
        for (app in listOf("org.kde.kdeconnect_tp", "com.example.desktop")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(elsewhere(player(app, "Desktop player", "Fake Streamer - Twitch", null)))
            assertEquals("Twitch", playback.nowPlaying()?.named?.title)
            assertFalse(playback.playsHereWithoutSong())
            assertEquals(app, nearby, runBlocking { listener.listen() })
        }
    }

    @Test
    fun aBrowserTitleOnThePhoneWithNoArtistStillNeedsAudioToNameTheSong() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.browser", "Browser", "Fake Show - Episode 12", "<unknown>"))
        assertEquals("Episode 12", playback.nowPlaying()?.named?.title)
        assertTrue(playback.playsHereWithoutSong())
        val nearby = Heard.Song(MusicMetadata("Demo", "Fake Band"), null)
        val listener = PlayingFirst(playback, SongHearing { nearby }, SongHearing { Heard.Failed(AppError.MICROPHONE) })
        assertEquals(nearby, runBlocking { listener.listen() })
        assertEquals(nearby.copy(inRoom = true), runBlocking { listener.listenToPlaying() })
    }

    @Test
    fun anUploadYouTubeMusicPlaysByItsTitleAloneNamesNoSongAndIsWhatItsAppPlays() {
        allow()
        sounding()
        // As a public upload played on the Samsung, with no artist and no album (Issue #1353).
        val title = "Tum Hi Ho (Aashiqui 2) Full HD Video Song | Arijit Singh | AdityaRoy Kapur,Shraddha Kapoor RE-UPLOAD"
        shadowOf(sessions).addController(player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", title, null))
        assertNull(playback.nowPlaying())
        val unnamed = checkNotNull(playback.playingUnnamed())
        assertEquals(MusicService.YOUTUBE_MUSIC.packageName, unnamed.app)
        assertEquals(title, unnamed.name)
    }

    @Test
    fun aMusicAppWithARemoteSpeakerCanStillNameItsSong() {
        allow()
        sounding(false)
        val music = elsewhere(player("com.example.player", "Music Player", "Demo", "Fake Band", album = "Fake Album"))
        shadowOf(sessions).addController(music)
        val playing = checkNotNull(playback.nowPlaying())
        val listener = PlayingFirst(playback, SongHearing { Heard.Nothing })
        assertEquals(playing, runBlocking { listener.listen() })
    }

    @Test
    fun aMirroredMusicPlayerCanNameTheSongWhenItSuppliesItsArtist() {
        allow()
        sounding(false)
        shadowOf(sessions).addController(elsewhere(player(
            "org.kde.kdeconnect_tp", "Desktop player", "Demo", "Fake Band", album = "Fake Album"
        )))
        val playing = checkNotNull(playback.nowPlaying())
        assertEquals("Demo", playing.metadata.title)
        val listener = PlayingFirst(playback, SongHearing { Heard.Nothing })
        assertEquals(playing, runBlocking { listener.listen() })
    }

    @Test
    fun whatPlaysFirstIsRankedNamedOrNotOnThePhoneOrNot() {
        allow()
        // A station cast to a speaker plays, and has the bar, though the phone has nothing of it to hear.
        shadowOf(sessions).addController(elsewhere(player("com.ilv.vradio", "VRadio", "Fake FM", "")))
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "Fake FM", where = Place.ELSEWHERE), playback.playingUnnamed().sessionless())
        assertEquals(WhatPlays.Nameless(Unnamed("com.ilv.vradio", "VRadio", "Fake FM", where = Place.ELSEWHERE)), playback.whatPlays().sessionless())
        // A station on the phone comes before a song on a computer, though the computer's said so since: the bar has the station.
        ShadowMediaSessionManager.reset()
        sounding()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake FM", ""))
        shadowOf(sessions).addController(elsewhere(player("org.kde.kdeconnect_tp", "KDE Connect", "Fake Song", "Fake Band", album = "Fake Album", at = PLAYED_AT + 5)))
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "Fake FM"), playback.playingUnnamed().sessionless())
        assertEquals(WhatPlays.Nameless(Unnamed("com.ilv.vradio", "VRadio", "Fake FM")), playback.whatPlays().sessionless())
        // A music app's item with no song named, cast to a TV, is the phone's own, so it comes before a newer song on a computer.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(elsewhere(player("com.spotify.music", "Spotify", "Fake Episode", "")))
        shadowOf(sessions).addController(elsewhere(player("org.kde.kdeconnect_tp", "KDE Connect", "Fake Song", "Fake Band", album = "Fake Album", at = PLAYED_AT + 5)))
        assertEquals(WhatPlays.Nameless(Unnamed("com.spotify.music", "Spotify", "Fake Episode", where = Place.CAST)), playback.whatPlays().sessionless())
        // Both on the phone, and both saying what they play, the one that said where it is last comes first, either way.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake FM", "", at = PLAYED_AT + 5))
        assertEquals(WhatPlays.Nameless(Unnamed("com.ilv.vradio", "VRadio", "Fake FM")), playback.whatPlays().sessionless())
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.ilv.vradio", "VRadio", "Fake FM", ""))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", at = PLAYED_AT + 5))
        assertEquals(song, (playback.whatPlays() as WhatPlays.Named).song.named)
        // A song on the phone comes before a station cast.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(elsewhere(player("com.ilv.vradio", "VRadio", "Fake FM", "", at = PLAYED_AT + 5)))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        assertEquals(song, (playback.whatPlays() as WhatPlays.Named).song.named)
        assertEquals(song, playback.nowPlaying()?.named)
        assertNull(playback.playingUnnamed())
        // Nothing plays.
        ShadowMediaSessionManager.reset()
        assertNull(playback.whatPlays())
    }

    @Test
    fun whatSaysNoSongComesAfterEveryAppThatSaysOne() {
        allow()
        sounding()
        // A video that doesn't say it's music, on the phone, comes after a song cast to a speaker.
        val vlog = { player("com.google.android.youtube", "YouTube", "Fake Vlog Day 3", "Fake Channel", at = PLAYED_AT + 5) }
        shadowOf(sessions).addController(vlog())
        shadowOf(sessions).addController(elsewhere(player("com.spotify.music", "Spotify", "Fake Song", "Fake Band", album = "Fake Album")))
        assertEquals(MusicMetadata("Fake Song", "Fake Band", album = "Fake Album"), playback.nowPlaying()?.named?.copy(lengthMs = null))
        assertNull(playback.playingUnnamed())
        assertEquals(MusicMetadata("Fake Song", "Fake Band", album = "Fake Album"), (playback.whatPlays() as WhatPlays.Named).song.named.copy(lengthMs = null))
        // And after a song on a computer.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(vlog())
        shadowOf(sessions).addController(elsewhere(player("org.kde.kdeconnect_tp", "KDE Connect", "Fake Song", "Fake Band", album = "Fake Album")))
        assertEquals(MusicMetadata("Fake Song", "Fake Band", album = "Fake Album"), playback.nowPlaying()?.named?.copy(lengthMs = null))
        // A session with no title comes after a song, though it said where it is since.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Fake Song", "Fake Band", album = "Fake Album"))
        shadowOf(sessions).addController(player("com.example.player", "Player", "", null, at = PLAYED_AT + 5))
        assertEquals(MusicMetadata("Fake Song", "Fake Band", album = "Fake Album"), playback.nowPlaying()?.named?.copy(lengthMs = null))
        // With nothing else playing, it's what plays.
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(vlog())
        assertNull(playback.nowPlaying())
        assertEquals(Unnamed("com.google.android.youtube", "YouTube", "Fake Vlog Day 3", artist = "Fake Channel", said = false), playback.playingUnnamed().sessionless())
    }

    @Test
    fun anArtistlessVideoWithARecordingLabelDoesNotHideASong() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Fake Song", "Fake Band", album = "Fake Album"))
        val video = player("com.google.android.youtube", "YouTube", "Fake Show - Live", "", at = PLAYED_AT + 5)
        shadowOf(sessions).addController(video)
        assertEquals("Fake Song", playback.nowPlaying()?.named?.title)
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(video)
        assertEquals(Unnamed("com.google.android.youtube", "YouTube", "Fake Show - Live", said = false), playback.playingUnnamed().sessionless())
    }

    @Test
    fun aMusicVideoKeepsItsCreditEvenWhenItsSongIsCalledLive() {
        allow()
        sounding()
        val title = "Fake Artist - Live"
        val video = player("com.google.android.youtube", "YouTube", title, "")
        shadowOf(sessions).addController(video)
        assertNull(playback.nowPlaying())
        ShadowMediaSessionManager.reset()
        val musicApp = "com.google.android.apps.youtube.music"
        shadowOf(sessions).addController(player(musicApp, "YouTube Music", title, ""))
        val song = MusicMetadata("Live", "Fake Artist")
        assertEquals(song, playback.nowPlaying()?.named)
        assertNotNull(playback.appFor(song, app = musicApp))
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(video)
        assertNull(playback.nowPlaying())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aStationCastToASpeakerIsReachedThereByItsApp() {
        allow()
        shadowOf(sessions).addController(elsewhere(player("com.ilv.vradio", "VRadio", "Fake FM", "", actions = PlaybackState.ACTION_SKIP_TO_NEXT)))
        val away = checkNotNull(playback.playingUnnamed())
        playback.playPause(away.played, false, away.app)
        playback.skip(away.played, true, away.app)
        assertEquals(listOf("pause", "skipToNext"), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aStationIsNeverTheOneBeforeThatSharesItsWords() {
        allow()
        sounding()
        // A station isn't the one before it, sharing its words: "Los 40" isn't "Los 40 Classic", the next one.
        val radio = player("com.ilv.vradio", "VRadio", "Los 40", "")
        shadowOf(sessions).addController(radio)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(MusicMetadata("Los 40", "", unnamed = true), "com.ilv.vradio").collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.clock?.playing)
        shadowOf(radio).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Los 40 Classic").putString(MediaMetadata.METADATA_KEY_ARTIST, "").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        // Asked with no app, a station isn't reached by its name either.
        playback.playPause(MusicMetadata("Los 40 Classic", "", unnamed = true), false)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongWithNoArtistIsFollowedInAnAppThatNamesItFully() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Fake Song", "Fake Band", album = "Fake Album"))
        // As Google shares a song, or Recent kept one from a file named by its title alone.
        val shared = MusicMetadata("Fake Song", "")
        listOf("com.spotify.music", null).forEach { app ->
            val seen = mutableListOf<Following?>()
            collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(shared, app).collect { seen += it } }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$app", true, seen.last()?.clock?.playing)
        }
        playback.playPause(shared, false)
        assertEquals(listOf("pause"), asked())
        // What names no song is never a song, though it's called the same.
        assertNull(playback.appFor(shared.copy(unnamed = true)))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongStaysFollowedAndTimedAsItsAppNamesWhoSingsItMidSong() {
        allow()
        sounding()
        val file = player("com.example.player", "Player", "Fake Song", "", position = 0, duration = 200_000)
        shadowOf(sessions).addController(file)
        // Asked as a song with no artist, and as what the app plays with no song named, as its bar and timer have it.
        val unnamed = checkNotNull(playback.playingUnnamed()).played
        val asks = listOf(MusicMetadata("Fake Song", "") to null, unnamed to "com.example.player")
        val seen = asks.map { (song, app) ->
            mutableListOf<Following?>().also { seen -> collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song, app).collect { seen += it } } }
        }
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val timer = SleepTimer(playback, scope)
        timer.afterSong(unnamed, "com.example.player")
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(file).executeOnMetadataChanged(MediaMetadata.Builder(file.metadata).putString(MediaMetadata.METADATA_KEY_ARTIST, "Fake Band").build())
        shadowOf(Looper.getMainLooper()).idle()
        seen.forEach { assertEquals(true, it.last()?.clock?.playing) }
        // The timer waits for the song's end: nothing is paused yet.
        assertEquals(emptyList<String>(), asked())
        assertEquals(Sleep(), timer.set.value)
        scope.cancel()
    }

    @Test
    fun aSongIsFollowedInAnAppThatSendsNoArtistByItsTitleAsTheAppDressesIt() {
        allow()
        sounding()
        val asked = MusicMetadata("Fake Song", "Fake Band")
        val dressed = listOf("Fake Song [Explicit]", "Fake Song (Official Audio)", "Fake Song (From \"Fake Movie\")", "01 Fake Song", "01. Fake Song", "Fake Song (Live)", "Fake Song (Acoustic)", "Fake Song (Extended Mix)")
        for (title in dressed + listOf("1. Fake Song", "01 Fake Song (Live) [Explicit].mp3")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.player", "Player", title, ""))
            assertEquals(title, "com.example.player", playback.appFor(asked)?.packageName)
            assertEquals(title, "com.example.player", playback.appFor(asked, app = "com.example.player")?.packageName)
        }
    }

    @Test
    fun anAppGoingOnInANewSessionThatSaysWhatTheLastOneDidIsFollowedAsANewOne() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "", null))
        val unnamed = checkNotNull(playback.playingUnnamed())
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(unnamed.played, unnamed.app).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val first = checkNotNull(seen.last()).session
        // It goes on to its next file in a new session, which says just what the last one did.
        shadowOf(sessions).clearControllers()
        val next = player("com.example.player", "Fake Player", "", null)
        shadowOf(sessions).addController(next)
        shadowOf(Looper.getMainLooper()).idle()
        val second = checkNotNull(seen.last()).session
        assertNotEquals(first, second)
        // Saying where it is again, it's the same session still.
        shadowOf(next).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 43_000, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(43_000L, seen.last()?.clock?.positionMs)
        assertEquals(second, seen.last()?.session)
    }

    @Test
    fun aTitleAndArtistAskedOfLeastLatelyIsReadAgainOnceMoreThanTheKeptAreAsked() {
        val reads = mutableListOf<String>()
        val songs = KeptReads<String, MusicMetadata?>(2) { title -> reads += title; MusicMetadata(title, "Fake Band").takeIf { title != "Untitled" } }
        assertEquals(MusicMetadata("One", "Fake Band"), songs.of("One"))
        assertNull(songs.of("Untitled"))
        // Both kept, each read once, even one that names no song; "One" is asked of last.
        assertEquals(MusicMetadata("One", "Fake Band"), songs.of("One"))
        assertEquals(listOf("One", "Untitled"), reads)
        // A third takes the place of the one asked of least lately.
        assertEquals(MusicMetadata("Three", "Fake Band"), songs.of("Three"))
        assertEquals(MusicMetadata("One", "Fake Band"), songs.of("One"))
        assertNull(songs.of("Untitled"))
        assertEquals(listOf("One", "Untitled", "Three", "Untitled"), reads)
    }

    @Test
    fun aSessionKeepsItsNumberInAFollowStartedOverAndANewOneGetsAnother() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "", null))
        val unnamed = checkNotNull(playback.playingUnnamed())
        fun follow(): Pair<Job, MutableList<Following?>> {
            val seen = mutableListOf<Following?>()
            val job = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(unnamed.played, unnamed.app).collect { seen += it } }
            shadowOf(Looper.getMainLooper()).idle()
            return job to seen
        }
        val (first, before) = follow()
        val one = checkNotNull(before.last()).session
        first.cancel()
        // Followed again, as when Crosstune comes back in sight, it's the same session, by the same number.
        val (again, after) = follow()
        assertEquals(one, checkNotNull(after.last()).session)
        // The app goes on in a new session, which says just what the last one did: another number.
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "", null))
        shadowOf(Looper.getMainLooper()).idle()
        val two = checkNotNull(after.last()).session
        assertNotEquals(one, two)
        again.cancel()
        // A follow started over on it has its number, never the first one's.
        val (last, seen) = follow()
        assertEquals(two, checkNotNull(seen.last()).session)
        last.cancel()
    }

    @Test
    fun vRadioSaysItHasPlayedLongerEachMinuteInOneSession() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "RTP Antena 2", "", album = "VRadio", duration = 60_000)
        shadowOf(sessions).addController(radio)
        val unnamed = checkNotNull(playback.playingUnnamed())
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(unnamed.played, unnamed.app).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        for (length in listOf(120_000L, 180_000L)) {
            val grown = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "RTP Antena 2").putString(MediaMetadata.METADATA_KEY_ARTIST, "")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "VRadio").putLong(MediaMetadata.METADATA_KEY_DURATION, length).build()
            shadowOf(radio).setMetadata(grown)
            shadowOf(radio).executeOnMetadataChanged(grown)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf(60_000L, 120_000L, 180_000L), seen.map { it?.durationMs })
        assertEquals(1, seen.map { it?.session }.distinct().size)
        assertEquals(unnamed, playback.playingUnnamed())
    }

    @Test
    fun eachTitleAndArtistAnAppSaysIsReadOnce() {
        allow()
        sounding()
        val reads = mutableListOf<Pair<String, String>>()
        val playback = MediaSessionPlayback(app, now = { NOW }, waker = { null }, modes = modes, queueOf = { queues[it.packageName] }, readSong = { title, artist, _ ->
            reads += title to artist
            MetadataParsers.playerSong(title, artist)
        })
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Fake Song.mp3", ""))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        // What plays first, what it's called, and following it in its app, as the bar asks for each change.
        val unnamed = checkNotNull(playback.playingUnnamed())
        playback.whatPlays()
        playback.nowPlaying()
        playback.unnamedUpdates()
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(unnamed.played, unnamed.app).collect { seen += it } }
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, seen.size)
        assertEquals(reads.distinct(), reads)
    }

    @Test
    fun aFileNamedWithANumberIsNeverASongOfTheWordAfterIt() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.player", "Player", "07 Years.mp3", ""))
        // The bar shows the title as a song's was read from a file, past its extension.
        assertEquals("07 Years", playback.playingUnnamed()?.name)
        // A song is had by what the app sends, as SongNames takes it: one word only as the whole title.
        assertNull(playback.appFor(MusicMetadata("Years", "Fake Band")))
        assertNull(playback.appFor(MusicMetadata("Years", "Fake Band"), app = "com.example.player"))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aFileIsShownByItsTitleAsASongsWasReadFromIt() {
        allow()
        sounding()
        for ((title, artist) in listOf("Fake Song.mp3" to "", "Unknown Artist - Fake Song.ogg" to null, "Fake Song" to "")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.player", "Player", title, artist))
            val unnamed = checkNotNull(playback.playingUnnamed())
            assertEquals(title, "Fake Song", unnamed.name)
            // Its buttons still reach it by that name.
            playback.playPause(unnamed.played, false, unnamed.app)
            assertEquals(title, listOf("pause"), asked())
        }
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongIsFollowedInAnAppThatSendsNoArtist() {
        allow()
        sounding()
        // The app names the song, with no one who sings it: what's asked is the song, as heard.
        val plain = player("com.example.player", "Player", "Fake Song", "")
        shadowOf(sessions).addController(plain)
        val asked = MusicMetadata("Fake Song", "Fake Band")
        listOf("com.example.player", null).forEach { app ->
            val seen = mutableListOf<Following?>()
            collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(asked, app).collect { seen += it } }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(true, seen.last()?.clock?.playing)
            assertEquals("com.example.player", playback.appFor(asked, app = app)?.packageName)
        }
        playback.playPause(asked, false)
        assertEquals(listOf("pause"), asked())
        // A one-word name only by the whole title: "Fake" isn't "Fake Song".
        assertNull(playback.appFor(MusicMetadata("Fake", "Fake Band")))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anArtistInTheTitleDoesNotSupportAPartialSongOrAnotherArtist() {
        allow()
        sounding()
        for ((title, artist) in listOf("Fake Band - Fake Song Two" to "Fake Band", "Other Band - Fake Song" to "Fake Band", "Lantern Band - Fake Song.mp3" to "Corvo feat. Lantern")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.player", "Fake Player", title, ""))
            val wanted = MusicMetadata("Fake Song", artist)
            assertNull(title, playback.appFor(wanted))
            playback.seekTo(wanted, 10_000)
            playback.playPause(wanted, false)
        }
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun aParsedArtistCannotBeTakenFromTheSongsOwnTitle() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Other Band - Fake Band Song", ""))
        assertNull(playback.appFor(MusicMetadata("Fake Band Song", "Fake Band")))
    }

    @Test
    fun aWholePlayerTitleKeepsNonLatinVowels() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "काला", ""))
        assertNull(playback.appFor(MusicMetadata("किला", "Fake Band")))
        assertFalse(SongNames.wholeTitle("काला", "किला"))
    }

    @Test
    fun aWholePlayerTitleKeepsItsWordBoundaries() {
        allow()
        sounding()
        for ((title, asked) in listOf("Apart" to "A Part", "A Part" to "Apart", "Glass Lantern" to "Glasslantern", "ガラス" to "カラス")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.player", "Fake Player", title, ""))
            assertNull(title, playback.appFor(MusicMetadata(asked, "Fake Band")))
        }
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aBoundSongPauseDoesNotReachANewTitleInTheSameSession() {
        allow()
        val wanted = MusicMetadata("Fake Song", "Fake Band")
        val controller = player("com.example.player", "Fake Player", wanted.title, wanted.artist)
        shadowOf(sessions).addController(controller)
        val chosen = playback.matching(wanted).single()
        shadowOf(controller).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Fake Song Radio").putString(MediaMetadata.METADATA_KEY_ARTIST, "").build())
        chosen.source.playPause(wanted, false, chosen.app)
        assertEquals(emptyList<String>(), asked())
        // An explicit app pause still reaches that session regardless of its song.
        chosen.source.pauseApp(requireNotNull(chosen.app))
        assertEquals(listOf("pause"), asked())
    }

    @Test
    fun aMissingArtistDoesNotEraseAOneWordTitlesRecording() {
        allow()
        sounding()
        for ((title, asked) in listOf("Hello (Live)" to "Hello", "Hello" to "Hello (Live)")) {
            ShadowMediaSessionManager.reset()
            shadowOf(sessions).addController(player("com.example.player", "Fake Player", title, ""))
            assertNull("$title is not $asked", playback.appFor(MusicMetadata(asked, "Fake Band")))
        }
    }

    @Test
    fun anUnknownArtistStillNeedsTheWholeTitleBeforeItsSessionIsSelected() {
        allow()
        sounding()
        for (artist in listOf("", "<unknown>", "Unknown Artist", "Various Artists")) {
            ShadowMediaSessionManager.reset()
            val source = MediaSessionPlayback(app, now = { NOW }, modes = modes)
            shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Fake Song.mp3", artist))
            assertEquals(artist, "com.example.player", source.appFor(MusicMetadata("Fake Song", "Fake Band"))?.packageName)
            assertNull(artist, source.appFor(MusicMetadata("Fake Song Two", "Fake Band")))
        }
        assertTrue(SongNames.wholeTitle("Canción Azul", "Cancion Azul"))
        assertTrue(SongNames.wholeTitle("ガラス", "カ\u3099ラス"))
        assertTrue(SongNames.wholeTitle("Fake-Song", "Fake Song"))
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Fake Band - Fake Song", ""))
        assertEquals("com.example.player", playback.appFor(MusicMetadata("Fake Band - Fake Song", ""))?.packageName)
        assertFalse(SongNames.wholeTitle("\u093E", "\u093E"))
        assertFalse(SongNames.wholeTitle("", ""))
        assertFalse(SongNames.wholeTitle("", "Fake Song"))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSessionWithNoArtistCannotBeControlledByWordsItsTitleShares() {
        allow()
        sounding()
        val cases = listOf(
            "Hotel California Radio" to "Hotel California",
            "Los 40 Classic" to "Los 40",
            "Fake Song" to "Fake Song Two",
            "Fake Song Two" to "Fake Song",
            "Hello World (Live)" to "Hello (Live)"
        )
        for ((title, askedTitle) in cases) {
            ShadowMediaSessionManager.reset()
            val source = MediaSessionPlayback(app, now = { NOW }, modes = modes)
            shadowOf(sessions).addController(player("com.example.player", "Fake Player", title, ""))
            val song = MusicMetadata(askedTitle, "Fake Band")
            for (of in listOf("com.example.player", null)) {
                assertNull("$title is not $askedTitle in $of", source.appFor(song, app = of))
                val seen = mutableListOf<Following?>()
                val job = CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song, of).collect { seen += it } }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("$title is not followed for $askedTitle in $of", listOf<Following?>(null), seen)
                job.cancel()
                source.seekTo(song, 10_000, of)
                source.playPause(song, false, of)
            }
        }
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppIsAskedToPlayWhateverItHas() {
        allow()
        shadowOf(sessions).addController(player("com.example.player", "Fake Player", "Fake Song.mp3", "<unknown>", state = PlaybackState.STATE_PAUSED))
        playback.playApp("com.example.player")
        playback.playApp("com.example.gone")
        assertEquals(listOf("play"), asked())
    }

    @Test
    fun aStationIsFollowedOnlyUntilItsAppIsOnToTheNext() {
        allow()
        sounding()
        val radio = player("com.ilv.vradio", "VRadio", "Fake FM", "")
        shadowOf(sessions).addController(radio)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(MusicMetadata("Fake FM", ""), "com.ilv.vradio").collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.clock?.playing)
        // Skipped to the next station, it plays on, but not the one followed.
        shadowOf(radio).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Other FM").putString(MediaMetadata.METADATA_KEY_ARTIST, "").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    fun anAppNamingNoSongIsToldAsItChanges() {
        allow()
        sounding()
        val seen = mutableListOf<Unnamed?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.unnamedUpdates().collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val radio = player("com.ilv.vradio", "VRadio", "RTP Antena 2", "")
        shadowOf(sessions).addController(radio)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2"), seen.last().sessionless())
    }

    @Test
    fun aFilePlayingInABrowserIsNoSong() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.brave.browser", "Brave", "example.com/music/song.mp3", "example.com"))
        assertNull(playback.nowPlaying())
        // A song named with dots, by an artist named with one, is one.
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "will.i.am/remix", "will.i.am band", at = PLAYED_AT - 1))
        shadowOf(sessions).addController(player("com.other.player", "Other", "Mr. Brightside", "The Killers", at = PLAYED_AT - 2))
        assertEquals("will.i.am/remix", playback.nowPlaying()?.named?.title)
        // Nor is one whose title starts with an artist that's no site.
        shadowOf(sessions).addController(player("com.deezer.android.app", "Deezer", "Band/Remix", "Band", at = PLAYED_AT + 1))
        assertEquals("Band/Remix", playback.nowPlaying()?.named?.title)
    }

    @Test
    fun itsCoverComesAlongWhenItsOnTheWeb() {
        allow()
        sounding()
        val cover = "https://i.scdn.co/image/cover"
        // A cover only the app itself can open is left out; the album's is used when the song has none.
        shadowOf(sessions).addController(
            player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", album = "After Hours", art = mapOf(MediaMetadata.METADATA_KEY_ART_URI to "content://com.spotify/cover", MediaMetadata.METADATA_KEY_ALBUM_ART_URI to cover))
        )
        assertEquals(cover, playback.nowPlaying()?.named?.artworkUrl)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aBitmapCoverNeverEncodesOnTheScreenThread() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        assertEquals(0, CoverBitmap.mainEncodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun repeatedPlaybackReadsEncodeABitmapOnlyOnce() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        repeat(10) { playback.nowPlaying() }
        assertEquals(1, CoverBitmap.encodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun parcelledBitmapCopiesReuseTheSessionsSavedCover() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        val first = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        repeat(10) {
            val metadata = requireNotNull(controller.metadata)
            val bitmap = requireNotNull(metadata.getBitmap(MediaMetadata.METADATA_KEY_ART))
            val copy = requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
            shadowOf(controller).setMetadata(MediaMetadata.Builder(metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, copy).build())
            assertEquals(first, playback.nowPlaying()?.named?.artworkUrl)
        }
        assertEquals(1, CoverBitmap.encodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aFailedSessionCoverCanSaveOnTheNextRead() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        val directory = File(app.cacheDir, ARTWORK_DIR)
        directory.deleteRecursively()
        directory.writeText("not a directory")
        val failed = java.util.concurrent.CountDownLatch(1)
        CoverBitmap.before = Runnable { failed.countDown() }
        try {
            assertNull(playback.nowPlaying()?.named?.artworkUrl)
            assertTrue(failed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Wait for the writer to finish its failed attempt, not only enter compress().
            val writer = PlaybackCovers.shared(app)
            val lock = PlaybackCovers::class.java.getDeclaredField("writing").apply { isAccessible = true }
                .get(writer) as kotlinx.coroutines.sync.Mutex
            runBlocking { lock.lock(); lock.unlock() }
            assertTrue(directory.delete())
            assertNotNull(coverWhenReady { playback.nowPlaying()?.named?.artworkUrl })
        } finally {
            CoverBitmap.before = Runnable { }
            if (directory.isFile) directory.delete()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aStationSaidAgainKeepsItsCoverSoItStaysTheSameStation() {
        allow()
        sounding()
        CoverBitmap.before = Runnable { }
        // As VRadio has a station: its name alone, its logo as a picture, and all of it said again each half minute.
        val controller = player("com.ilv.vradio", "VRadio", "Fake FM", "", album = "VRadio", duration = 60_000)
        fun logo() = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, logo()).build())
        val seen = java.util.concurrent.CopyOnWriteArrayList<Unnamed?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.unnamedUpdates().collect { seen += it } }
        shadowOf(sessions).addController(controller)
        val cover = coverWhenReady { shadowOf(Looper.getMainLooper()).idle(); seen.lastOrNull()?.artworkUrl }
        val station = seen.last()
        seen.clear()
        // Said again a minute on: the same logo, as another picture of it, and a longer length.
        val again = MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, logo()).putLong(MediaMetadata.METADATA_KEY_DURATION, 120_000).build()
        val saves = PlaybackCovers.shared(app).updates.value
        shadowOf(controller).setMetadata(again)
        shadowOf(controller).executeOnMetadataChanged(again)
        shadowOf(Looper.getMainLooper()).idle()
        // The logo is saved again, as it may be another, and is the same one.
        runBlocking { withTimeout(5_000L) { PlaybackCovers.shared(app).updates.first { it > saves } } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(cover, playback.playingUnnamed()?.artworkUrl)
        // Never without it meanwhile, which made it another station, and dropped the song heard in it.
        assertTrue("it was $seen", seen.all { it == station })
        collecting.forEach(Job::cancel)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aCoverKeptWhileItsSavedAgainIsOnlyForItsOwnSessionAndName() {
        val controller = aBitmapCover()
        val other = player("com.other.player", "Other", "Other Song", "Other Artist")
        val writer = PlaybackCovers(File(app.cacheDir, "kept-cover"))
        val song = listOf("Fake Song", "Fake Artist", "Fake Album", null, null)
        val next = listOf("Next Song", "Fake Artist", "Fake Album", null, null)
        fun picture(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val red = coverWhenReady { writer.of(picture(Color.RED), controller.sessionToken, song) }
        // Another song said: its cover is never the one before.
        writer.forget(controller.sessionToken)
        val blue = picture(Color.BLUE)
        assertNull(writer.of(blue, controller.sessionToken, next))
        val second = coverWhenReady { writer.of(blue, controller.sessionToken, next) }
        assertNotEquals(red, second)
        // The same song said again with a new picture: the one before stays till the new one is saved, then gives way.
        val entered = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        CoverBitmap.before = Runnable { entered.countDown(); finish.await() }
        try {
            writer.forget(controller.sessionToken)
            val green = picture(Color.GREEN)
            assertEquals(second, writer.of(green, controller.sessionToken, next))
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(second, writer.of(green, controller.sessionToken, next))
            // Not for another app that shares the picture, which has none yet.
            assertNull(writer.of(green, other.sessionToken, listOf("Other Song", "Other Artist", null, null, null)))
            finish.countDown()
            assertNotEquals(second, coverWhenReady { writer.of(green, controller.sessionToken, next)?.takeIf { it != second } })
        } finally {
            finish.countDown()
            CoverBitmap.before = Runnable { }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aNumberedCoverUsesThePreviousFileWhileSavingAndRebuildsAMissingFile() {
        val token = MediaSession(app, "numbered-cover").sessionToken
        val writer = PlaybackCovers(File(app.cacheDir, "numbered-cover"))
        val name = listOf(song.title, song.artist)
        fun picture(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        fun saved(times: Long) = runBlocking { withTimeout(5_000L) { writer.updates.first { it >= times } } }
        val red = picture(Color.RED)
        val blue = picture(Color.BLUE)
        assertNull(writer.of(1L, token, name) { red })
        saved(1L)
        val redUrl = checkNotNull(writer.of(1L, token, name) { error("The saved red cover was read again") })

        val entered = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        CoverBitmap.before = Runnable {
            entered.countDown()
            check(finish.await(5, TimeUnit.SECONDS)) { "The test didn't let the blue cover finish saving" }
        }
        try {
            assertEquals(redUrl, writer.of(2L, token, name) { blue })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(redUrl, writer.of(2L, token, name) { error("The blue cover was read again while saving") })
        } finally {
            finish.countDown()
            CoverBitmap.before = Runnable { }
        }
        saved(2L)
        val blueUrl = checkNotNull(writer.of(2L, token, name) { error("The saved blue cover was read again") })
        assertNotEquals(redUrl, blueUrl)

        // Android can clear a cached file while the same song and metadata are still current.
        val cached = File(URI(blueUrl))
        assertTrue(cached.delete())
        assertNull(writer.of(2L, token, name) { blue })
        saved(3L)
        assertTrue(cached.isFile)
        assertEquals(blueUrl, writer.of(2L, token, name) { error("The rebuilt blue cover was read again") })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun newArtForTheSameSessionAndSongReplacesTheSavedCover() {
        val controller = aBitmapCover()
        val seen = offered()
        shadowOf(sessions).addController(controller)
        val first = coverWhenReady { shadowOf(Looper.getMainLooper()).idle(); seen.lastOrNull()?.named?.artworkUrl }
        val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val metadata = MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, blue).build()
        shadowOf(controller).setMetadata(metadata)
        shadowOf(controller).executeOnMetadataChanged(metadata)
        val second = coverWhenReady {
            shadowOf(Looper.getMainLooper()).idle()
            seen.lastOrNull()?.named?.artworkUrl?.takeIf { it != first }
        }
        assertNotEquals(first, second)
        assertEquals(second, playback.nowPlaying()?.named?.artworkUrl)
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        val green = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, green).build())
        val reopened = offered()
        assertNotEquals(second, coverWhenReady {
            shadowOf(Looper.getMainLooper()).idle()
            reopened.lastOrNull()?.named?.artworkUrl?.takeIf { it != second }
        })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun collectingATemporaryTokenCannotDiscardAnActiveSessionsCover() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        val binderType = MediaSession.Token::class.java.getDeclaredField("mBinder").type
        val binder = android.os.Binder()
        val stable = java.lang.reflect.Proxy.newProxyInstance(binderType.classLoader, arrayOf(binderType)) { _, method, _ ->
            check(method.name == "asBinder") { "Unexpected token call: ${method.name}" }
            binder
        }
        val token = copyCoverToken(controller.sessionToken, stable)
        // Release the bitmap written by a temporary token wrapper. Keep the live Binder token.
        val writer = PlaybackCovers(File(app.cacheDir, "temporary-session-cover"))
        val (cover, bitmap) = saveThroughATemporaryToken(writer, controller, token)
        assertEquals(1L, runBlocking { withTimeout(5_000L) { writer.updates.first { it > 0 } } })
        val end = System.nanoTime() + 5_000_000_000L
        while (bitmap.get() != null && System.nanoTime() < end) {
            System.gc()
            System.runFinalization()
            Thread.sleep(10)
        }
        assertNull("the temporary bitmap was still retained", bitmap.get())
        val original = requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART))
        val name = listOf("Fake Song", "Fake Artist", "Fake Album", null, null)
        writer.retainSessions(setOf(token))
        assertEquals(cover, writer.of(original, token, name))
        assertEquals(1L, writer.updates.value)
        // Removing the alias starts a new save, which returns the same file once it is ready.
        writer.retainSessions(emptySet())
        assertNull(writer.of(original, token, name))
        assertEquals(cover, coverWhenReady { writer.of(original, token, name) })
        assertEquals(2L, runBlocking { withTimeout(5_000L) { writer.updates.first { it >= 2 } } })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun readingActiveSessionsDropsAnInactiveCoversAlias() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        val original = requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART))
        val copied = Bitmap.createBitmap(original)
        val writer = PlaybackCovers.shared(app)
        val name = listOf("Fake Song", "Fake Artist", "Fake Album", null, null)
        val saved = coverWhenReady { writer.of(copied, controller.sessionToken, name) }
        assertEquals(saved, writer.of(original, controller.sessionToken, name))
        shadowOf(sessions).clearControllers()
        assertNull(playback.nowPlaying())
        assertNull(writer.of(original, controller.sessionToken, name))
        assertEquals(saved, coverWhenReady { writer.of(original, controller.sessionToken, name) })
        assertEquals(2, CoverBitmap.encodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aFailedCoverDoesNotDiscardAnotherSessionsSavedAlias() {
        val controller = aBitmapCover()
        val other = player("com.other", "Other", "Other Song", "Fake Artist")
        val original = requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART))
        val copied = Bitmap.createBitmap(original)
        val writer = PlaybackCovers.shared(app)
        val name = listOf("Fake Song", "Fake Artist", "Fake Album", null, null)
        val saved = coverWhenReady { writer.of(copied, controller.sessionToken, name) }
        val directory = File(app.cacheDir, ARTWORK_DIR)
        val moved = File(app.cacheDir, "held-artwork")
        assertTrue(directory.renameTo(moved))
        directory.writeText("not a directory")
        val failed = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            assertNull(writer.of(failed, other.sessionToken, listOf("Other Song")))
            val field = PlaybackCovers::class.java.getDeclaredField("entries").apply { isAccessible = true }
            val entries = field.get(writer) as Map<*, *>
            val end = System.nanoTime() + 5_000_000_000L
            while (synchronized(entries) { entries.containsKey(failed) } && System.nanoTime() < end) Thread.sleep(5)
            assertFalse(synchronized(entries) { entries.containsKey(failed) })
            assertTrue(directory.delete())
            assertTrue(moved.renameTo(directory))
            assertEquals(saved, writer.of(original, controller.sessionToken, name))
            assertEquals(2, CoverBitmap.encodes.get())
        } finally {
            if (directory.isFile) directory.delete()
            if (moved.isDirectory) moved.renameTo(directory)
        }
    }

    private fun copyCoverToken(original: MediaSession.Token, binder: Any): MediaSession.Token {
        val uid = MediaSession.Token::class.java.getDeclaredField("mUid").apply { isAccessible = true }.get(original)
        val constructor = MediaSession.Token::class.java.declaredConstructors.single { it.parameterCount == 2 }.apply { isAccessible = true }
        return constructor.newInstance(uid, binder) as MediaSession.Token
    }

    private fun saveThroughATemporaryToken(writer: PlaybackCovers, controller: MediaController, originalToken: MediaSession.Token): Pair<String, java.lang.ref.WeakReference<Bitmap>> {
        // Two different token wrappers share the same Binder, as across system queries.
        val binder = requireNotNull(MediaSession.Token::class.java.getDeclaredField("mBinder").apply { isAccessible = true }.get(originalToken))
        val token = copyCoverToken(originalToken, binder)
        org.junit.Assert.assertNotSame(originalToken, token)
        assertEquals(originalToken, token)
        val original = requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART))
        val bitmap = requireNotNull(original.copy(Bitmap.Config.ARGB_8888, false))
        val name = listOf("Fake Song", "Fake Artist", "Fake Album", null, null)
        val cover = coverWhenReady { writer.of(bitmap, token, name) }
        return cover to java.lang.ref.WeakReference(bitmap)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aSavedCoverUpdatesTheSongWithoutAnotherPlaybackEvent() {
        val controller = aBitmapCover()
        val seen = offered()
        shadowOf(sessions).addController(controller)
        val cover = coverWhenReady {
            shadowOf(Looper.getMainLooper()).idle()
            seen.lastOrNull()?.named?.artworkUrl
        }
        assertEquals(cover, playback.nowPlaying()?.named?.artworkUrl)
        assertEquals(1, CoverBitmap.encodes.get())
        assertEquals(0, CoverBitmap.mainEncodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun playbackReadersShareTheSameSavedBitmapAndRecreateAnEvictedFile() {
        shadowOf(sessions).addController(aBitmapCover())
        val cover = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        val other = MediaSessionPlayback(app).closeAfterTest()
        assertEquals(cover, other.nowPlaying()?.named?.artworkUrl)
        assertEquals(1, CoverBitmap.encodes.get())
        assertTrue(File(URI(cover)).delete())
        assertEquals(cover, coverWhenReady { other.nowPlaying()?.named?.artworkUrl })
        assertEquals(2, CoverBitmap.encodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun changingABitmapGivesItANewFileWithoutChangingItsOldOne() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        val first = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        val bytes = File(URI(first)).readBytes()
        requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART)).eraseColor(Color.BLUE)
        val second = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        assertNotEquals(first, second)
        org.junit.Assert.assertArrayEquals(bytes, File(URI(first)).readBytes())
        assertEquals(2, CoverBitmap.encodes.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aSlowOldCoverCannotBeShownForTheNextSong() {
        val first = aBitmapCover()
        val entered = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        CoverBitmap.before = Runnable { entered.countDown(); finish.await() }
        val seen = offered()
        try {
            shadowOf(sessions).addController(first)
            playback.nowPlaying()
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val second = player("com.example.next", "Next", "Next Song", "Next Artist", at = PLAYED_AT + 1, album = "Next Album")
            val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            shadowOf(second).setMetadata(MediaMetadata.Builder(second.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, blue).build())
            shadowOf(sessions).addController(second)
            assertEquals("Next Song", playback.nowPlaying()?.named?.title)
            finish.countDown()
            val cover = coverWhenReady {
                shadowOf(Looper.getMainLooper()).idle()
                seen.lastOrNull()?.takeIf { it.metadata.title == "Next Song" }?.metadata?.artworkUrl
            }
            assertEquals(cover, playback.nowPlaying()?.named?.artworkUrl)
            val old = coverWhenReady { PlaybackCovers.shared(app).of(requireNotNull(requireNotNull(first.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART))) }
            assertNotEquals(old, cover)
            assertTrue(seen.filter { it?.named?.title == "Next Song" }.none { it?.named?.artworkUrl == old })
        } finally {
            finish.countDown()
            CoverBitmap.before = Runnable { }
        }
    }

    @Test
    fun aReadAskedForBeforeClosingCannotReadPlaybackAgain() {
        allow()
        sounding()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val source = MediaSessionPlayback(app, readSong = { title, artist, _ ->
            reads.incrementAndGet()
            MusicMetadata(title, artist)
        }).closeAfterTest()
        val controller = player("com.example.player", "Player", "First Song", "Fake Artist", album = "Fake Album")
        shadowOf(sessions).addController(controller)
        val job = CoroutineScope(Dispatchers.Unconfined).launch { source.nowPlayingUpdates().collect {} }
        collecting += job
        shadowOf(Looper.getMainLooper()).idle()
        // Open, what the app says is read on the main thread's next turn.
        val open = reads.get()
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Second Song").build())
        shadowOf(controller).callbacks.toList().forEach { it.onQueueChanged(null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Not read while open: $open, then ${reads.get()}", reads.get() > open)
        val before = reads.get()
        // The app says something again, and the screen closes before it's read.
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putString(MediaMetadata.METADATA_KEY_TITLE, "Next Song").build())
        shadowOf(controller).callbacks.toList().forEach { it.onQueueChanged(null) }
        job.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, reads.get())
    }

    private fun coverWhenReady(read: () -> String?): String {
        val end = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < end) {
            read()?.let { return it }
            Thread.sleep(5)
        }
        error("The bitmap cover was not saved: encodes=${CoverBitmap.encodes.get()}, result=${CoverBitmap.result}, named=${playback.nowPlaying()?.named}, unnamed=${playback.playingUnnamed()}, artDir=${File(app.cacheDir, ARTWORK_DIR).let { it.toString() + ":file=" + it.isFile + ":dir=" + it.isDirectory }}")
    }

    private fun aBitmapCover(): MediaController {
        allow()
        sounding()
        CoverBitmap.before = Runnable { }
        CoverBitmap.encodes.set(0)
        CoverBitmap.mainEncodes.set(0)
        val controller = player("com.example.player", "Player", "Fake Song", "Fake Artist", album = "Fake Album")
        val shown = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, shown).build())
        return controller
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun itsCoverIsTheOneItsAppShowsWhenThatsAllItGives() {
        allow()
        sounding()
        val controller = player("com.google.android.apps.youtube.music", "YouTube Music", "Moon Song", "Some Singer", album = "Best Of")
        val shown = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, shown).build())
        shadowOf(sessions).addController(controller)
        val cover = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        // Kept with the covers, the same each time it's asked for.
        assertEquals(File(app.cacheDir, ARTWORK_DIR).canonicalFile, File(URI(cover)).canonicalFile.parentFile)
        assertEquals(cover, playback.nowPlaying()?.named?.artworkUrl)
        val loaded = runBlocking { ArtworkLoader(FakeSpotify().client(), Dispatchers.Unconfined, File(app.cacheDir, ARTWORK_DIR)).load(cover) }
        assertEquals(8, loaded?.width)
        // With none at all, there's none.
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Other Song", "Some Singer", album = "Best Of", at = PLAYED_AT + 1))
        assertNull(playback.nowPlaying()?.named?.artworkUrl)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun metadataCallbackForgetsCachedCoverEvenIfListenerClosesBeforeReading() {
        allow()
        sounding()
        val controller = player("com.example.player", "Player", "Same Song", "Same Artist", album = "Same Album")
        val red = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, red).build())
        shadowOf(sessions).addController(controller)
        val job = CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect {} }
        collecting += job
        shadowOf(Looper.getMainLooper()).idle()
        val oldCover = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val updated = MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, blue).build()
        shadowOf(controller).setMetadata(updated)
        shadowOf(controller).callbacks.toList().forEach { it.onMetadataChanged(updated) }
        // Close the listener before the main looper runs, so later reads have no session metadata number.
        job.cancel()
        val newCover = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl?.takeIf { it != oldCover } }
        assertNotEquals(oldCover, newCover)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun filesWithTheSameTitleUseTheirOwnCovers() {
        allow()
        sounding()
        val first = player("com.example.first", "First", "Fake Song", "")
        val second = player("com.example.second", "Second", "Fake Song", "")
        val red = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        shadowOf(first).setMetadata(MediaMetadata.Builder(first.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, red).build())
        shadowOf(second).setMetadata(MediaMetadata.Builder(second.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, blue).build())
        // Named by nobody, they're listened to, and shown by their covers meanwhile.
        shadowOf(sessions).addController(first)
        val firstCover = coverWhenReady { playback.playingUnnamed()?.artworkUrl }
        ShadowMediaSessionManager.reset()
        shadowOf(sessions).addController(second)
        val secondCover = coverWhenReady { playback.playingUnnamed()?.artworkUrl }
        assertNotNull(firstCover)
        assertNotNull(secondCover)
        assertNotEquals(firstCover, secondCover)
        shadowOf(second).setMetadata(MediaMetadata.Builder(second.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, null).build())
        assertNull(playback.playingUnnamed()?.artworkUrl)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aCoverThatCouldntBeKeptIsntTakenForOneTheNextTime() {
        allow()
        sounding()
        val controller = player("com.google.android.apps.youtube.music", "YouTube Music", "Moon Song", "Some Singer", album = "Best Of")
        val gone = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { recycle() }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, gone).build())
        shadowOf(sessions).addController(controller)
        assertNull(playback.nowPlaying()?.named?.artworkUrl)
        // Given whole the next time, it's kept whole.
        val shown = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, shown).build())
        val cover = coverWhenReady { playback.nowPlaying()?.named?.artworkUrl }
        val loaded = runBlocking { ArtworkLoader(FakeSpotify().client(), Dispatchers.Unconfined, File(app.cacheDir, ARTWORK_DIR)).load(cover) }
        assertEquals(8, loaded?.width)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aCoverIsNotReturnedWhenItsFileCannotBeWritten() {
        allow()
        sounding()
        val controller = player("com.example.player", "Player", "Fake Song", "")
        val cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        shadowOf(controller).setMetadata(MediaMetadata.Builder(controller.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, cover).build())
        shadowOf(sessions).addController(controller)
        File(app.cacheDir, ARTWORK_DIR).writeText("not a directory")
        assertNull(playback.nowPlaying()?.named?.artworkUrl)
        // Named by nobody, it's shown with no cover too.
        assertEquals("Fake Song", playback.playingUnnamed()?.name)
        assertNull(playback.playingUnnamed()?.artworkUrl)
        // Named by somebody, it's a song, still with no cover.
        ShadowMediaSessionManager.reset()
        val named = player("com.example.player", "Player", "Fake Song", "Fake Artist", album = "Fake Album")
        shadowOf(named).setMetadata(MediaMetadata.Builder(named.metadata).putBitmap(MediaMetadata.METADATA_KEY_ART, cover).build())
        shadowOf(sessions).addController(named)
        assertEquals("Fake Song", playback.nowPlaying()?.named?.title)
        assertNull(playback.nowPlaying()?.named?.artworkUrl)
    }

    @Test
    fun aSelectedFullSessionIsFollowedInsteadOfItsAppsPlayingPreview() {
        allow()
        val preview = player("com.example.player", "Player", song.title, song.artist, duration = 30_000)
        val full = player("com.example.player", "Player", song.title, song.artist, state = PlaybackState.STATE_PAUSED, duration = 200_000)
        shadowOf(sessions).addController(preview)
        shadowOf(sessions).addController(full)
        val chosen = playback.matching(song).single { it.following?.durationMs == 200_000L }
        val source = chosen.source
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { source.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(200_000L, seen.last()?.durationMs)
    }

    @Test
    fun aSelectedSessionsControlsCannotReachAnotherSessionInTheSameApp() {
        allow()
        val preview = player("com.example.player", "Player", song.title, song.artist, duration = 30_000)
        val full = player("com.example.player", "Player", song.title, song.artist, state = PlaybackState.STATE_PAUSED, duration = 200_000)
        shadowOf(sessions).addController(preview)
        shadowOf(sessions).addController(full)
        val chosen = playback.matching(song).single { it.following?.durationMs == 200_000L }
        val source = chosen.source
        source.pauseApp("com.example.other")
        assertEquals(0L, shadowOf(full.transportControls).lastPerformedAction)
        assertEquals(0L, shadowOf(preview.transportControls).lastPerformedAction)
        source.seekTo(song, 60_000)
        assertEquals(60_000L, shadowOf(full.transportControls).seekToPositionMs)
        source.playPause(song, true, chosen.app)
        assertEquals(PlaybackState.ACTION_PLAY, shadowOf(full.transportControls).lastPerformedAction)
        source.playPause(song, false, chosen.app)
        assertEquals(PlaybackState.ACTION_PAUSE, shadowOf(full.transportControls).lastPerformedAction)
        source.playPause(song, false)
        source.pauseApp("com.example.player")
        assertEquals(PlaybackState.ACTION_PAUSE, shadowOf(full.transportControls).lastPerformedAction)
        assertEquals(0L, shadowOf(preview.transportControls).lastPerformedAction)
    }

    @Test
    fun aBoundSessionWaitsForItsClockAndNeverFollowsItsAppsOtherSession() {
        allow()
        val preview = player("com.example.player", "Player", song.title, song.artist, duration = 30_000)
        val full = player("com.example.player", "Player", song.title, song.artist, state = PlaybackState.STATE_PAUSED, position = -1, duration = 200_000)
        shadowOf(sessions).addController(preview)
        shadowOf(sessions).addController(full)
        val chosen = playback.matching(song).single { it.following == null }
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { chosen.source.follow(song, chosen.app).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        shadowOf(full).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 60_000, 1f, NOW).setActions(PlaybackState.ACTION_SEEK_TO).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(200_000L, seen.last()?.durationMs)
        assertEquals(60_000L, seen.last()?.clock?.positionMs)
        shadowOf(full).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Other fake song").putString(MediaMetadata.METADATA_KEY_ARTIST, "Fake artist").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        chosen.source.seekTo(song, 60_000, chosen.app)
        chosen.source.playPause(song, true, chosen.app)
        assertEquals(0L, shadowOf(preview.transportControls).lastPerformedAction)
        // Cleanup still reaches the owned session after its metadata changed.
        chosen.source.pauseApp("com.example.player")
        assertEquals(PlaybackState.ACTION_PAUSE, shadowOf(full.transportControls).lastPerformedAction)
        assertEquals(0L, shadowOf(preview.transportControls).lastPerformedAction)
    }

    @Test
    fun matchingSessionCountsIncludeItsAppsOtherSongs() {
        allow()
        shadowOf(sessions).addController(player("com.example.player", "Player", song.title, song.artist, album = "Album"))
        shadowOf(sessions).addController(player("com.example.player", "Player", "Another fake song", "Fake artist"))
        val match = playback.matching(song).single()
        assertEquals("com.example.player", match.app)
        assertEquals(2, match.appSessions)
        assertEquals(2, playback.matching(MusicMetadata("Another fake song", "Fake artist")).single().appSessions)
    }

    @Test
    fun matchingSessionsIncludeASeekablePausedAppBehindAnUnseekablePlayingApp() {
        allow()
        val free = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", actions = 0)
        val seekable = player("com.example.player", "Player", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(free)
        shadowOf(sessions).addController(seekable)
        shadowOf(sessions).addController(player("com.example.other", "Other", "Another Song", "The Weeknd"))
        val matches = playback.matching(song).map { requireNotNull(it.following) }.associateBy { it.appPackage }
        assertEquals(setOf("com.spotify.music", "com.example.player"), matches.keys)
        assertFalse(matches.getValue("com.spotify.music").canSeek)
        assertTrue(matches.getValue("com.spotify.music").clock.playing)
        assertTrue(matches.getValue("com.example.player").canSeek)
        assertFalse(matches.getValue("com.example.player").clock.playing)
        assertTrue(woken.isEmpty())
        assertTrue(AppAsked.calls.isEmpty())
        assertTrue(playback.matching(MusicMetadata("Absent", "Band")).isEmpty())
    }

    @Test
    @Config(shadows = [DeniedMatchingSessions::class])
    fun matchingSessionsAreEmptyWhenAccessWasRevoked() {
        assertTrue(playback.matching(song).isEmpty())
    }

    @Test
    @Config(shadows = [DeniedMatchingSessions::class])
    fun eachControlLeavesTheAppsAloneWhenAccessWasRevoked() {
        playback.seekTo(song, 30_000)
        playback.playPause(song, play = true)
        playback.playPause(song, play = false)
        playback.pauseApp("com.spotify.music")
        playback.playApp("com.spotify.music")
        playback.skip(song, next = true)
        playback.playQueued(song, 7)
        playback.shuffle(song, on = true)
        playback.repeat(song, Repeat.ALL)
        playback.like(song)
        assertTrue(modes.told.isEmpty())
        assertTrue(modes.toldRepeat.isEmpty())
    }

    /** Each control asked of the app playing [song], and of [session]'s own app. */
    private fun everyControl(session: PlaybackSource, app: String) {
        playback.seekTo(song, 30_000)
        playback.playPause(song, play = true)
        playback.playPause(song, play = false)
        playback.pauseApp(app)
        playback.playApp(app)
        playback.skip(song, next = true)
        playback.playQueued(song, 7)
        playback.shuffle(song, on = true)
        playback.repeat(song, Repeat.ALL)
        playback.like(song)
        session.pauseApp(app)
    }

    @Test
    @Config(shadows = [FailingSessions::class])
    fun eachControlLeavesTheAppsAloneOnceAndroidCantReachThem() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        val session = playback.matching(song).single().source
        // Access taken back, and Android's own media sessions failing, as a phone's may.
        for (failure in listOf(SecurityException("Notification access was revoked"), RuntimeException(RemoteException("Media session service died")))) {
            FailingSessions.failure = failure
            try {
                everyControl(session, "com.spotify.music")
            } finally {
                FailingSessions.failure = null
            }
        }
        assertTrue(modes.told.isEmpty())
        assertEquals(PlaybackState.STATE_PLAYING, spotify.playbackState?.state)
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun eachControlLeavesAnAppAloneWhoseSessionCantBeRead() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        val session = playback.matching(song).single().source
        // A transaction to the media service that failed, as for a parcel too large, is said by throwing as it's asked how it plays.
        OddControllers.odd[spotify] = Odd.STATE_FAILS
        everyControl(session, "com.spotify.music")
        assertTrue(modes.told.isEmpty())
    }

    /** A session for [song] as Android gives one it can't read, as [odd] says. */
    private fun odd(odd: Odd, state: Int = PlaybackState.STATE_PLAYING, app: String = "com.example.${odd.name.lowercase()}") =
        player(app, "Odd", "Blinding Lights", "The Weeknd", state = state).also { OddControllers.odd[it] = odd }

    @Test
    @Config(shadows = [OddControllers::class])
    fun sessionsThatCantBeReadAreLeftOutAndTheOthersStillShow() {
        allow()
        Odd.entries.forEach { shadowOf(sessions).addController(odd(it)) }
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        val matches = playback.matching(song)
        assertEquals(listOf("com.spotify.music"), matches.map { it.app })
        everyControl(matches.single().source, "com.spotify.music")
        assertEquals(listOf("com.spotify.music" to true), modes.told)
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun aSongFollowedStaysFollowedAsSessionsThatCantBeReadCome() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        val seen = followed()
        for (each in Odd.entries) {
            // Each said by Android as the sessions change, playing where the one followed is paused.
            shadowOf(sessions).addController(odd(each))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(each.name, "com.spotify.music", seen.last()?.appPackage)
        }
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun whatPlaysStaysShownAsSessionsThatCantBeReadCome() {
        allow()
        sounding()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        val seen = offered()
        for (each in Odd.entries) {
            shadowOf(sessions).addController(odd(each))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(each.name, song.title, seen.last()?.metadata?.title)
        }
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun aSessionThatCantBeReadAnyMoreIsLeftOutAsItAndTheOthersSayTheyChanged() {
        allow()
        sounding()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        // YouTube Music, as Crosstune reads how it plays as soon as it says so, to see where its ads end.
        val other = player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        shadowOf(sessions).addController(other)
        val follows = followed()
        val shown = offered()
        assertEquals(MusicService.YOUTUBE_MUSIC.packageName, follows.last()?.appPackage)
        val playing = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT).setActions(PlaybackState.ACTION_SEEK_TO).build()
        shadowOf(spotify).setPlaybackState(playing)
        for (each in listOf(Odd.STATE_FAILS, Odd.METADATA_FAILS, Odd.PACKAGE_FAILS)) {
            OddControllers.odd[other] = each
            // What each says, as Android tells each callback it gave, on the screen's thread.
            for (said in listOf(other, spotify)) shadowOf(said).callbacks.toList().forEach {
                it.onMetadataChanged(spotify.metadata.takeIf { said == spotify })
                it.onPlaybackStateChanged(playing)
                it.onQueueChanged(null)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(each.name, "com.spotify.music", follows.last()?.appPackage)
            assertEquals(each.name, song.title, shown.last()?.metadata?.title)
            OddControllers.odd.remove(other)
        }
    }

    @Test
    fun comingBackWhereThePhoneRefusesTheStartStillLeavesTheNotice() {
        ShadowSettings.setCanDrawOverlays(false)
        val refusing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw SecurityException("Background activity start not allowed")
        }
        MediaSessionPlayback(refusing, now = { NOW }, modes = modes).comesBack()
        val notice = app.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals(app.getString(R.string.return_title), notice.notification.extras.getString(Notification.EXTRA_TITLE))
    }

    /** Android's media sessions, failing as [failure] says while it's set. */
    @Implements(MediaSessionManager::class)
    class FailingSessions : ShadowMediaSessionManager() {
        @Implementation
        override fun getActiveSessions(component: ComponentName?): List<MediaController> = failure?.let { throw it } ?: super.getActiveSessions(component)

        companion object {
            @Volatile
            var failure: RuntimeException? = null
        }
    }

    /** How Android gives a session it can't read: Android 8 to 14 name no app, Android 16 throws as it's read. */
    enum class Odd { UNNAMED, PACKAGE_FAILS, STATE_FAILS, METADATA_FAILS }

    /**
     * Controllers as Android gives them once a transaction to the system's media service fails, or the service itself
     * does, each as [odd] says.
     */
    @Implements(MediaController::class)
    class OddControllers : ShadowMediaController() {
        @RealObject
        private lateinit var real: MediaController

        private fun failing(read: Odd) {
            if (odd[real] == read) throw RuntimeException(RemoteException("Transaction to the media service failed"))
        }

        @Implementation
        override fun getPlaybackState(): PlaybackState? {
            failing(Odd.STATE_FAILS)
            return super.getPlaybackState()
        }

        @Implementation
        override fun getMetadata(): MediaMetadata? {
            failing(Odd.METADATA_FAILS)
            return super.getMetadata()
        }

        @Implementation
        fun getPackageName(): String? {
            failing(Odd.PACKAGE_FAILS)
            return if (odd[real] == Odd.UNNAMED) null else reflector(Unshadowed::class.java, real).getPackageName()
        }

        @ForType(MediaController::class)
        interface Unshadowed {
            @Direct
            fun getPackageName(): String?
        }

        companion object {
            val odd: MutableMap<MediaController, Odd> = java.util.Collections.synchronizedMap(java.util.IdentityHashMap())
        }
    }

    @Implements(MediaSessionManager::class)
    class DeniedMatchingSessions : ShadowMediaSessionManager() {
        @Implementation
        override fun getActiveSessions(component: ComponentName?): List<MediaController> {
            throw SecurityException("Notification access was revoked")
        }
    }

    @Test
    fun matchingSessionsWithNoClockKeepTheirHandlesForLaterReports() {
        allow()
        shadowOf(sessions).addController(player("com.example.stopped", "Stopped", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_STOPPED))
        shadowOf(sessions).addController(player("com.example.unknown", "Unknown", "Blinding Lights", "The Weeknd", position = -1))
        val matches = playback.matching(song)
        assertEquals(setOf("com.example.stopped", "com.example.unknown"), matches.map { it.app }.toSet())
        assertTrue(matches.all { it.following == null })
    }

    @Test
    fun aMatchSaysWhetherItsAppPlaysTheSongNow() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        shadowOf(sessions).addController(player("com.example.paused", "Paused", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        assertEquals(mapOf("com.spotify.music" to true, "com.example.paused" to false), playback.matching(song).associate { it.app to it.playing })
    }

    @Test
    fun theLastLookCanTellAPauseFromASessionGettingReadyToPlay() {
        allow()
        val original = player("com.example.player", "Player", song.title, song.artist)
        shadowOf(sessions).addController(original)
        val session = playback.matching(song).single().session
        fun says(state: Int): PlaybackMatch {
            shadowOf(original).setPlaybackState(PlaybackState.Builder().setState(state, 42_000, 1f).build())
            return playback.matching(song).single().also { assertEquals(session, it.session) }
        }
        val playing = says(PlaybackState.STATE_PLAYING)
        assertTrue(playing.playing)
        assertFalse(playing.paused)
        val paused = says(PlaybackState.STATE_PAUSED)
        assertTrue(paused.paused)
        assertFalse(paused.playing)
        for (loading in listOf(PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING)) {
            val match = says(loading)
            assertFalse(match.paused)
            assertTrue(checkNotNull(match.following).loading)
        }
        val stopped = says(PlaybackState.STATE_STOPPED)
        assertFalse(stopped.paused)
        assertNull(stopped.following)
    }

    @Test
    fun anAppAskedForIsTheOnlyOneControlledEvenWhenAnotherPlaysTheSong() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals("com.spotify.music", playback.appFor(song, app = "com.spotify.music")?.packageName)
        assertEquals("com.google.android.apps.youtube.music", playback.appFor(song, app = "com.google.android.apps.youtube.music")?.packageName)
        assertNull(playback.appFor(song, app = "com.example.other"))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aLineTappedMovesTheAppThere() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        playback.seekTo(song, 61_000)
        assertEquals(listOf("seekTo 61000"), asked())
        // Nothing playing it, nothing to move.
        playback.seekTo(MusicMetadata("Other", "Band"), 1_000)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSeekTheAppDoesntOfferIsntSent() {
        allow()
        // Playing, with skip and pause, and no seek: what Spotify's free plan advertises.
        val playingButStuck = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", actions = playingButStuck)
        shadowOf(sessions).addController(spotify)
        playback.seekTo(song, 45_000)
        // No playback state at all is the same: nothing was offered, so nothing is sent.
        shadowOf(spotify).setPlaybackState(null)
        playback.seekTo(song, 45_000)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun theAppPlayingItIsTheOneControlledAsItsTheOneFollowed() {
        allow()
        // Spotify, first, is paused on the song, and YouTube Music plays it.
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals("com.google.android.apps.youtube.music", checkNotNull(followed().last()) { "Expected followed().last() to be non-null" }.appPackage)
        assertEquals("com.google.android.apps.youtube.music", playback.appFor(song)?.packageName)
        assertNull(playback.appFor(MusicMetadata("Other", "Band")))
    }

    @Test
    fun ofTwoAppsPlayingItTheFirstIsTheOneControlled() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours"))
        assertEquals("com.spotify.music", playback.appFor(song)?.packageName)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppIsPausedByItsNameWhateverItPlaysOnlyWhenItPlays() {
        allow()
        // TIDAL went on from the card's song into another; YouTube Music is paused already.
        shadowOf(sessions).addController(player(MusicService.TIDAL.packageName, "TIDAL", "Wake Me Up Before You Go-Go", "Wham!"))
        shadowOf(sessions).addController(player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED))
        playback.pauseApp(MusicService.YOUTUBE_MUSIC.packageName)
        assertEquals(emptyList<String>(), asked())
        playback.pauseApp(MusicService.TIDAL.packageName)
        assertEquals(listOf("pause"), asked())
    }

    @Test
    fun anAppFollowedThatSaysItPlaysBeforeSayingItsNewSongIsNoLongerFollowed() {
        allow()
        val tidal = player(MusicService.TIDAL.packageName, "TIDAL", "Blinding Lights", "The Weeknd", album = "After Hours")
        shadowOf(sessions).addController(tidal)
        val seen = followed()
        assertEquals(MusicService.TIDAL.packageName, seen.last()?.appPackage)
        // Its preview over, it goes on to the next song, and says it plays before it says it's another.
        shadowOf(tidal).setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Wake Me Up Before You Go-Go").putString(MediaMetadata.METADATA_KEY_ARTIST, "Wham!").build()
        )
        shadowOf(tidal).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).setActions(PlaybackState.ACTION_SEEK_TO).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun theAppPlayingItIsAskedToPlayOrPause() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd"))
        playback.playPause(song, play = false)
        assertEquals(listOf("pause"), asked())
        playback.playPause(song, play = true)
        assertEquals(listOf("play"), asked())
        // Nothing playing it, nothing to ask.
        playback.playPause(MusicMetadata("Other", "Band"), play = true)
        playback.playPause(MusicMetadata("Other", "Band"), play = false)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppStoppedASecondAfterItSaysItPlaysHasntPlayedOn() = runBlocking {
        val youTube = MusicService.YOUTUBE.packageName
        allow()
        val stopped = player(youTube, "YouTube", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_STOPPED)
        shadowOf(sessions).addController(stopped)
        val says = { state: Int -> shadowOf(stopped).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, 0, 1f, PLAYED_AT).build()); shadowOf(Looper.getMainLooper()).idle() }
        val resumes = { by: MediaSessionPlayback -> CoroutineScope(Dispatchers.Unconfined).async { by.resume(song) } }
        // Stopped for a moment, then playing again, it did play on.
        val flickers = resumes(playback)
        says(PlaybackState.STATE_PLAYING)
        says(PlaybackState.STATE_STOPPED)
        says(PlaybackState.STATE_PLAYING)
        assertTrue(flickers.await())
        assertFalse(playback.playsOnlyInFront(youTube))
        // Asked from behind, YouTube without Premium says it plays, then stops at once: it only plays in front.
        shadowOf(stopped).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 1f, PLAYED_AT).build())
        val fails = resumes(playback)
        says(PlaybackState.STATE_PLAYING)
        says(PlaybackState.STATE_STOPPED)
        assertFalse(fails.await())
        assertEquals(listOf("play", "play"), asked())
        assertTrue(playback.playsOnlyInFront(youTube))
        // Saying it plays before Crosstune looks, then failing, it didn't either.
        val fresh = MediaSessionPlayback(app, now = { NOW }, startMs = 200, playsOnMs = 200, modes = modes)
        shadowOf(stopped).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).build())
        val quick = resumes(fresh)
        says(PlaybackState.STATE_ERROR)
        assertFalse(quick.await())
        assertTrue(fresh.playsOnlyInFront(youTube))
        // Failing before it ever says it plays, it isn't held to the second.
        val other = MediaSessionPlayback(app, now = { NOW }, startMs = 200, playsOnMs = 200, modes = modes)
        shadowOf(stopped).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 1f, PLAYED_AT).build())
        val failsAtOnce = resumes(other)
        says(PlaybackState.STATE_ERROR)
        assertTrue(failsAtOnce.isCompleted)
        assertFalse(failsAtOnce.await())
        assertTrue(other.playsOnlyInFront(youTube))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongPausedPlaysOnFromBehindOrInFrontWhereItWas() = runBlocking {
        val music = MusicService.YOUTUBE_MUSIC.packageName
        allow()
        val youTubeMusic = player(music, "YouTube Music", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(youTubeMusic)
        val says = { state: Int -> shadowOf(youTubeMusic).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, 0, 1f, PLAYED_AT).build()); shadowOf(Looper.getMainLooper()).idle() }
        val resumes = { CoroutineScope(Dispatchers.Unconfined).async { playback.resume(song) } }
        // Playing on, it did.
        val plays = resumes()
        says(PlaybackState.STATE_PLAYING)
        assertTrue(plays.await())
        assertEquals(listOf("play"), asked())
        assertFalse(playback.playsOnlyInFront(music))
        // Failing to, as YouTube Music without Premium does from behind, it only plays in front.
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 1f, PLAYED_AT).build())
        val fails = resumes()
        says(PlaybackState.STATE_ERROR)
        assertFalse(fails.await())
        assertEquals(listOf("play"), asked())
        assertTrue(playback.playsOnlyInFront(music))
        // Known to now, it isn't asked from behind again, nor waited on.
        val known = resumes()
        assertTrue(known.isCompleted)
        assertFalse(known.await())
        assertEquals(emptyList<String>(), asked())
        // Brought to the front as from its icon, on the screen it was on, not its link; and left there.
        assertFalse(playback.bringToFront(song))
        val icon = ComponentName(music, "$music.MusicActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(icon)
        shadowOf(app.packageManager).addIntentFilterForActivity(icon, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        assertFalse(playback.bringToFront(song, mayPlay = { false }))
        assertNull(shadowOf(app).nextStartedActivity)
        // Asked to play once it says it's back, paused where it was.
        val brought = CoroutineScope(Dispatchers.Unconfined).async { playback.bringToFront(song) }
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(icon, opened.component)
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse(brought.isCompleted)
        // Still stopped, or loading, it isn't back yet.
        says(PlaybackState.STATE_STOPPED)
        says(PlaybackState.STATE_BUFFERING)
        assertFalse(brought.isCompleted)
        assertEquals(emptyList<String>(), asked())
        says(PlaybackState.STATE_PAUSED)
        assertTrue(brought.isCompleted)
        assertTrue(brought.await())
        assertEquals(listOf("play"), asked())
        assertTrue(shadowOf(youTubeMusic).getCallbacks().isEmpty())
        playback.comesBack()
        assertNull(shadowOf(app).nextStartedActivity)
        // Back already playing, it's back too.
        val playing = CoroutineScope(Dispatchers.Unconfined).async { playback.bringToFront(song) }
        says(PlaybackState.STATE_PLAYING)
        assertTrue(playing.isCompleted)
        assertEquals(listOf("play"), asked())
        // Saying nothing, it's asked anyway, a moment later.
        assertTrue(playback.bringToFront(song))
        assertEquals(listOf("play"), asked())
        // Gone by the time it's opened, it can't be.
        val gone = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
        }
        assertFalse(MediaSessionPlayback(gone, now = { NOW }, startMs = 200, modes = modes).bringToFront(song))
        assertTrue(shadowOf(youTubeMusic).getCallbacks().isEmpty())
        // No app has it: nothing to play on, or bring.
        val other = MusicMetadata("Other", "Band")
        assertFalse(playback.resume(other))
        assertFalse(playback.bringToFront(other))
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun bringingAPlayerForwardDoesNotSendPlayAfterItsSessionLosesState() = runTest {
        val radio = RadioNotice.PACKAGE
        allow()
        val original = player(radio, "Simple Radio", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        val other = player(radio, "Simple Radio", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(original)
        val icon = ComponentName(radio, "$radio.RadioActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(icon)
        shadowOf(app.packageManager).addIntentFilterForActivity(icon, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })

        val brought = async(start = CoroutineStart.UNDISPATCHED) { playback.bringToFront(song, radio) }
        assertEquals(icon, shadowOf(app).nextStartedActivity.component)
        shadowOf(original).setPlaybackState(null)
        shadowOf(sessions).addController(other)

        assertFalse(brought.await())
        assertTrue(asked().isEmpty())
        assertTrue(shadowOf(original).getCallbacks().isEmpty())
    }

    @Test
    fun theAppPlayingItSaysHowLongTheSongIsWhenItKnows() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", duration = 200_000))
        assertEquals(200_000L, checkNotNull(followed().last()) { "Expected followed().last() to be non-null" }.durationMs)
        // One that says nothing of it, or nothing sensible, has none.
        shadowOf(sessions).addController(player("com.soundcloud.android", "SoundCloud", "Other Song", "Band", duration = 0))
        assertNull(checkNotNull(followed(MusicMetadata("Other Song", "Band")).last()) { "Expected followed(MusicMetadata(\"Other Song\", \"Band\")).last() to be non-null" }.durationMs)
    }

    @Test
    fun theAppPlayingItSaysWhetherItCanGoOnToTheNextSongOrBack() {
        allow()
        val skips = PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", actions = skips)
        shadowOf(sessions).addController(spotify)
        val seen = followed()
        assertTrue(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSkipNext)
        assertTrue(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSkipPrevious)
        assertFalse(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSeek)
        shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT).setActions(PlaybackState.ACTION_SKIP_TO_NEXT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSkipNext)
        assertFalse(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSkipPrevious)
        shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.canSkipNext)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun theAppPlayingItIsAskedToGoOnToTheNextSongOrBack() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        // Playing, it goes on playing.
        playback.skip(song, next = true)
        assertEquals(listOf("skipToNext"), asked())
        playback.skip(song, next = false)
        assertEquals(listOf("skipToPrevious"), asked())
        playback.playQueued(song, 3)
        assertEquals(listOf("skipToQueueItem 3"), asked())
        // Paused, the song moved on to is played, or it would wait unheard.
        shadowOf(spotify).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 1_000, 0f, PLAYED_AT).build())
        playback.skip(song, next = true)
        assertEquals(listOf("skipToNext", "play"), asked())
        playback.skip(song, next = false)
        assertEquals(listOf("skipToPrevious", "play"), asked())
        playback.playQueued(song, 3)
        assertEquals(listOf("skipToQueueItem 3", "play"), asked())
        // Nothing playing it, nothing to ask.
        playback.skip(MusicMetadata("Other", "Band"), next = true)
        playback.playQueued(MusicMetadata("Other", "Band"), 3)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aQueueTapDoesNotMoveToAnotherSessionWithTheSameTitle() {
        val radio = RadioNotice.PACKAGE
        allow()
        val original = player(radio, "Simple Radio", song.title, song.artist)
        val other = player(radio, "Simple Radio", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(original)
        shadowOf(sessions).addController(other)
        val session = requireNotNull(followed().last()).session
        playback.playQueued(song, 3, radio, session)
        assertEquals(listOf("skipToQueueItem 3"), asked())

        shadowOf(original).setPlaybackState(null)
        playback.playQueued(song, 3, radio, session)
        assertTrue(asked().isEmpty())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aPlayerControlDoesNotReachAnotherSessionAfterItsOwnLosesState() = runBlocking {
        val radio = RadioNotice.PACKAGE
        allow()
        val original = player(radio, "Simple Radio", song.title, song.artist)
        val other = player(radio, "Simple Radio", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(original)
        shadowOf(sessions).addController(other)
        val session = requireNotNull(followed().last()).session

        playback.playPause(song, false, radio, session)
        playback.playPause(song, true, radio, session)
        assertTrue(playback.resume(song, radio, session))
        playback.seekTo(song, 1_000, radio, session)
        playback.skip(song, true, radio, session)
        playback.playApp(radio, session)
        assertEquals(listOf("pause", "play", "play", "seekTo 1000", "skipToNext", "play"), asked())
        playback.shuffle(song, true, radio, session)
        playback.repeat(song, Repeat.ALL, radio, session)
        assertEquals(listOf(radio to true), modes.told)
        assertEquals(listOf(radio to Repeat.ALL), modes.toldRepeat)

        shadowOf(original).setPlaybackState(null)
        playback.playPause(song, false, radio, session)
        playback.playPause(song, true, radio, session)
        playback.seekTo(song, 1_000, radio, session)
        playback.skip(song, true, radio, session)
        playback.playApp(radio, session)
        playback.shuffle(song, false, radio, session)
        playback.repeat(song, Repeat.ONE, radio, session)
        playback.like(song, radio, session)
        assertFalse(playback.resume(song, radio, session))
        assertFalse(playback.bringToFront(song, radio, session))
        assertNull(playback.follow(song, radio, session).first())
        assertTrue(asked().isEmpty())
        assertEquals(listOf(radio to true), modes.told)
        assertEquals(listOf(radio to Repeat.ALL), modes.toldRepeat)
    }

    /**
     * A music app's shuffle and repeat as the app has them, what it's told, and who's watching them. As the real
     * one, it reads them only while the app says it can be told to, and tells its watchers what the app said whatever.
     */
    private class FakeModes : AppModes {
        var on: Boolean? = null
        val told = mutableListOf<Pair<String, Boolean>>()
        var repeats: Repeat? = null
        val toldRepeat = mutableListOf<Pair<String, Repeat>>()
        val watching = mutableListOf<(Repeat?) -> Unit>()

        private fun lets(app: MediaController, action: Long) = ((app.playbackStateNow?.actions ?: 0L) and action) != 0L

        override fun shuffles(app: MediaController) = on.takeIf { lets(app, SET_SHUFFLE_MODE) }

        override fun shuffle(app: MediaController, on: Boolean) {
            told += app.packageName to on
        }

        override fun repeats(app: MediaController) = repeats.takeIf { lets(app, SET_REPEAT_MODE) }

        override fun repeat(app: MediaController, how: Repeat) {
            toldRepeat += app.packageName to how
        }

        override fun watch(app: MediaController, handler: android.os.Handler, changed: (Repeat?) -> Unit): () -> Unit {
            watching += changed
            return { watching -= changed }
        }

        override fun retain(active: Set<MediaSession.Token>) = Unit

        // What it's told is told at once, so what comes after can go at once too.
        override fun afterTold(act: () -> Unit) = act()

        /** Each watcher is told how the app repeats now, as it says it. */
        fun said() = watching.toList().forEach { it(repeats) }
    }

    @Test
    @Config(shadows = [TakenAccess::class])
    fun anAppThatStartsOnceNotificationAccessIsBackIsSeenByEachFollower() {
        allow()
        sounding()
        val before = offered()
        val access = Shadow.extract<TakenAccess>(sessions)
        access.take()
        access.give()
        // A screen opened again starts following once access is back.
        val again = java.util.concurrent.CopyOnWriteArrayList<Heard.Song?>()
        val restarted = MediaSessionPlayback(app, now = { NOW }).closeAfterTest()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { restarted.nowPlayingUpdates().collect { again += it } }
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(song.title, again.last()?.metadata?.title)
        // And the follower from before access was taken away, as it's still on screen.
        assertEquals(song.title, before.last()?.metadata?.title)
    }

    /** Android connects the app's notification listener, as it does once notification access is given back. */
    private fun listenerConnected() {
        org.robolectric.Robolectric.buildService(NowPlayingListener::class.java).create().get().onListenerConnected()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(shadows = [TakenAccess::class])
    fun anAppThatStartsOnceNotificationAccessIsBackIsSeenByTheFollowersRunningThoughNoneStarts() {
        allow()
        sounding()
        val shown = offered()
        val followed = java.util.concurrent.CopyOnWriteArrayList<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { followed += it } }
        shadowOf(Looper.getMainLooper()).idle()
        val access = Shadow.extract<TakenAccess>(sessions)
        access.take()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        shadowOf(Looper.getMainLooper()).idle()
        // Given back with Crosstune still in front, as with lyrics floating over another app: no follower starts.
        allow()
        access.give()
        listenerConnected()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(song.title, shown.last()?.metadata?.title)
        assertNotNull(followed.last())
    }

    @Test
    @Config(shadows = [TakenAccess::class])
    fun aFollowerStartedWithoutNotificationAccessSeesWhatPlaysOnceItsBack() {
        sounding()
        val access = Shadow.extract<TakenAccess>(sessions)
        access.take()
        val shown = offered()
        val followed = java.util.concurrent.CopyOnWriteArrayList<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { followed += it } }
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist))
        // Connected while access is still away, it's asked again once it's back.
        listenerConnected()
        assertNull(shown.last())
        assertNull(followed.last())
        allow()
        access.give()
        listenerConnected()
        assertEquals(song.title, shown.last()?.metadata?.title)
        assertNotNull(followed.last())
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun theNotificationListenerConnectingWithNoFollowerGivesAndroidNoListener() {
        allow()
        listenerConnected()
        assertEquals(emptySet<Any>(), CountedReads.Sessions.listening)
        // One that started and stopped since leaves none either.
        val job = CoroutineScope(Dispatchers.Unconfined).launch { playback.nowPlayingUpdates().collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, CountedReads.Sessions.listening.size)
        job.cancel()
        listenerConnected()
        assertEquals(emptySet<Any>(), CountedReads.Sessions.listening)
    }

    @Test
    fun anAppIsAskedHowItShufflesAndRepeatsOnlyWhereItSaysItCanBeToldTo() {
        allow()
        // Its player, as Media3 shows it once connected: it shuffles, and repeats its whole list.
        val connected = OwnPlayer(shuffles = true)
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = sessionModes { _, give -> give(connected) })
        // The support library's words for what an app can be told, which Android's own have none for.
        val shuffles = 1L shl 21
        val repeats = 1L shl 18
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or shuffles)
        shadowOf(sessions).addController(spotify)
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        fun says(actions: Long) {
            shadowOf(spotify).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 42_000, 1f, PLAYED_AT).setActions(actions).build())
            shadowOf(Looper.getMainLooper()).idle()
        }
        // It says it can be told to shuffle, and nothing more: how it shuffles shows, and how it repeats doesn't.
        assertEquals(true, seen.last()?.shuffle)
        assertNull(seen.last()?.repeat)
        says(PlaybackState.ACTION_SEEK_TO or repeats)
        assertNull(seen.last()?.shuffle)
        assertEquals(Repeat.ALL, seen.last()?.repeat)
        // Saying neither, it shows neither, though it can be told other things.
        says(PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT)
        assertEquals(listOf(null, null), listOf(seen.last()?.shuffle, seen.last()?.repeat))
        assertNotNull(seen.last())
    }

    @Test
    fun howAnAppShufflesIsFollowedAsItChangesItOnceConnected() {
        allow()
        val own = OwnPlayer(shuffles = true)
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = sessionModes { _, give -> give(own) })
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or (1L shl 21)))
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.shuffle)
        // It stops shuffling, and says so to Crosstune's player of it, though its session's playback state stays the same.
        own.shuffles = false
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, seen.last()?.shuffle)
    }

    @Test
    fun shuffleAndRepeatCommandsReachTheMedia3Player() {
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = false)
        val modes = sessionModes { _, give -> give(own) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = (1L shl 21) or (1L shl 18))
        shadowOf(sessions).addController(spotify)
        try {
            assertFalse(own.shuffleModeEnabled)
            assertEquals(Player.REPEAT_MODE_ALL, own.repeatMode)
            playback.shuffle(song, on = true)
            playback.repeat(song, Repeat.ONE)
            looper.idle()
            assertTrue(own.shuffleModeEnabled)
            assertEquals(Player.REPEAT_MODE_ONE, own.repeatMode)

            playback.shuffle(song, on = false)
            playback.repeat(song, Repeat.OFF)
            looper.idle()
            assertFalse(own.shuffleModeEnabled)
            assertEquals(Player.REPEAT_MODE_OFF, own.repeatMode)

            playback.repeat(song, Repeat.ALL)
            looper.idle()
            assertEquals(Player.REPEAT_MODE_ALL, own.repeatMode)
        } finally {
            playback.close()
            looper.idle()
        }
    }

    @Test
    fun closingModesStopsShuffleUpdatesBeforeTheControllerIsReleased() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = true)
        val modes = sessionModes { _, give -> give(own) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        val heard = mutableListOf<Boolean>()
        modes.watch(spotify, Handler(Looper.getMainLooper())) { heard += own.shuffleModeEnabled }
        own.shuffles = false
        looper.idle()
        assertEquals(listOf(false), heard)

        modes.close()
        assertFalse(own.released)
        // Media3 can still report a change before the posted release runs.
        own.shuffles = true
        looper.idle()
        assertTrue(own.released)
        assertEquals(listOf(false), heard)
    }

    @Test
    fun aModesWatcherIsToldHowTheSessionRepeatsEvenWhileItSaysItCantBeTold() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = false)
        val modes = sessionModes { _, give -> give(own) }
        // As Spotify's free plan, erring: it says nothing it can be told (Issue #1453).
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 0L)
        shadowOf(sessions).addController(spotify)
        val heard = mutableListOf<Repeat?>()
        val stop = modes.watch(spotify, Handler(Looper.getMainLooper())) { heard += it }
        own.repeats = Player.REPEAT_MODE_ONE
        looper.idle()
        assertNull(modes.repeats(spotify))
        assertEquals(listOf<Repeat?>(Repeat.ONE), heard)
        own.repeats = Player.REPEAT_MODE_OFF
        looper.idle()
        assertEquals(listOf(Repeat.ONE, Repeat.OFF), heard)
        stop()
    }

    @Test
    fun aModesWatcherIsToldTheLastWayASessionSaidItRepeatsInABurst() {
        allow()
        val own = OwnPlayer(shuffles = false)
        var told: Player.Listener? = null
        // Media3's own player tells its listeners once a turn: this one is told as Media3 would tell it twice in one.
        val connected = object : ForwardingPlayer(own) {
            override fun addListener(listener: Player.Listener) {
                told = listener
                super.addListener(listener)
            }
        }
        val modes = sessionModes { _, give -> give(connected) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        val heard = mutableListOf<Repeat?>()
        val stop = modes.watch(spotify, Handler(Looper.getMainLooper())) { heard += it }
        shadowOf(Looper.getMainLooper()).idle()
        heard.clear()
        val repeatChanged = Player.Events(FlagSet.Builder().add(Player.EVENT_REPEAT_MODE_CHANGED).build())
        // Off, then all of its list, before the main thread's next turn: off is no longer how it repeats, so none is told it.
        own.repeats = Player.REPEAT_MODE_OFF
        checkNotNull(told).onEvents(connected, repeatChanged)
        own.repeats = Player.REPEAT_MODE_ALL
        checkNotNull(told).onEvents(connected, repeatChanged)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(heard.toString(), listOf<Repeat?>(Repeat.ALL), heard.distinct())
        assertTrue(heard.toString(), heard.size >= 2)
        stop()
    }

    @Test
    fun releasingAModesSessionStopsItsPlayersFinalUpdate() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = false) { it.shuffles = false }
        val modes = sessionModes { _, give -> give(own) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        val heard = mutableListOf<Boolean>()
        val stopWatching = modes.watch(spotify, Handler(Looper.getMainLooper())) { heard += own.shuffleModeEnabled }
        try {
            own.shuffles = true
            looper.idle()
            assertEquals(listOf(true), heard)

            // The session ends while it still has a watcher. A change during release must not reach that watcher.
            shadowOf(spotify).executeOnSessionDestroyed()
            looper.idle()
            assertTrue(own.released)
            assertFalse(own.shuffleModeEnabled)
            assertEquals(listOf(true), heard)
        } finally {
            stopWatching()
            modes.close()
            looper.idle()
        }
    }

    @Test
    fun clearingTheViewModelReleasesItsConnectionsWhileSpotifyStillPlays() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        val youtube = player("com.google.android.apps.youtube.music", "YouTube Music", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        shadowOf(sessions).addController(youtube)
        val connected = OwnPlayer(shuffles = true)
        var answer: ((Player) -> Unit)? = null
        val modes = sessionModes { token, give ->
            if (token == spotify.sessionToken) give(connected) else answer = give
        }
        val source = MediaSessionPlayback(app, modes = modes)
        val store = ViewModelStore()
        val client = FakeSpotify().client()
        ViewModelProvider.create(store, viewModelFactory {
            initializer {
                MainViewModel(
                    LinkResolver(client), ExactMatcher(client),
                    playback = object : PlaybackSource by source {},
                    preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE),
                    interception = LinkInterception(app),
                    artwork = ArtworkLoader(client), listener = SongHearing { Heard.Nothing }, phone = Phone.OTHER,
                    translationLanguage = { "en" }, mayCalibrate = { false }, mayCapture = { false },
                    newLinePlayer = { error("Not used") },
                )
            }
        })[MainViewModel::class]
        assertEquals(true, modes.shuffles(spotify))
        assertNull(modes.shuffles(youtube))
        looper.idle()
        assertEquals(listOf(1, 1), listOf(followers(spotify).size, followers(youtube).size))
        assertEquals(2, modes.sessions())

        store.clear()
        looper.idle()
        val late = OwnPlayer(shuffles = false)
        checkNotNull(answer)(late)

        assertEquals(listOf(true, true), listOf(connected.released, late.released))
        assertEquals(listOf(0, 0), listOf(followers(spotify).size, followers(youtube).size))
        assertNull(modes.shuffles(spotify))
        modes.watch(spotify, Handler(Looper.getMainLooper())) { error("The cleared view model still watches Spotify") }
        looper.idle()
        assertEquals(0, modes.sessions())
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun anOlderListDoesNotStopAnotherFollowerHearingShuffle() = followsSpotifyAfterAnOlderList { spotify, seen, idle ->
        assertEquals(true, seen.last()?.shuffle)
        spotify.shuffles = false
        idle()
        assertEquals(false, seen.last()?.shuffle)
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun anOlderListDoesNotStopAnotherFollowerHearingRepeat() = followsSpotifyAfterAnOlderList { spotify, seen, idle ->
        assertEquals(Repeat.ALL, seen.last()?.repeat)
        spotify.repeats = Player.REPEAT_MODE_ONE
        idle()
        assertEquals(Repeat.ONE, seen.last()?.repeat)
    }

    private fun followsSpotifyAfterAnOlderList(check: (OwnPlayer, List<Following?>, () -> Unit) -> Unit) {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist,
            state = PlaybackState.STATE_PAUSED, actions = (1L shl 21) or (1L shl 18))
        shadowOf(sessions).addController(spotify)
        val first = CoroutineScope(Dispatchers.Unconfined).launch {
            playback.follow(MusicMetadata("Another song", song.artist)).collect {}
        }
        looper.idle()
        // An older list is told, but the next follower gets a fresh list before the first one acts on it.
        CountedReads.Sessions.listening.single().onActiveSessionsChanged(emptyList())
        val seen = mutableListOf<Following?>()
        val second = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        try {
            looper.idle()
            // No later session list, playback state, or metadata comes to make Spotify be read again.
            check(players.single(), seen) { looper.idle() }
            assertFalse(players.single().released)
            // The old list cannot release the connection until the last follower there stops.
            second.cancel()
            looper.idle()
            assertTrue(players.single().released)
        } finally {
            first.cancel()
            second.cancel()
            playback.close()
            looper.idle()
        }
    }

    @Test
    fun aSessionThatIsListedAgainKeepsItsConnectionWhenItsLastFollowerStops() {
        allow()
        val handler = Handler(Looper.getMainLooper())
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = true)
        val modes = sessionModes { _, give -> give(own) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist)
        shadowOf(sessions).addController(spotify)
        try {
            val stop = modes.watch(spotify, handler) {}
            stop()
            looper.idle()
            assertFalse(own.released)

            val first = modes.watch(spotify, handler) {}
            val second = modes.watch(spotify, handler) {}
            val third = modes.watch(spotify, handler) {}
            modes.retain(emptySet())
            first()
            second()
            looper.idle()
            assertFalse(own.released)

            modes.retain(setOf(spotify.sessionToken))
            third()
            looper.idle()
            assertFalse(own.released)
            assertEquals(1, modes.sessions())
        } finally {
            modes.close()
            looper.idle()
        }
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun aFollowerThatStoppedDoesntLetGoOfTheConnectionANewOneFollowsShuffleThrough() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        val first = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(MusicMetadata("Another song", song.artist)).collect {} }
        looper.idle()
        // An older list is told, and the follower it was told to stops before acting on it.
        CountedReads.Sessions.listening.single().onActiveSessionsChanged(emptyList())
        first.cancel()
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        looper.idle()
        // The stopped follower's list lets go of nothing: the new follower still hears shuffle through its connection.
        assertFalse(players.last().released)
        players.last().shuffles = false
        looper.idle()
        assertEquals(false, seen.last()?.shuffle)
    }

    @Test
    fun anAppThatStopsAndStartsAgainKeepsOneConnectionForItsShuffleAndLetsGoOfTheOld() {
        allow()
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val shuffles = PlaybackState.ACTION_SEEK_TO or (1L shl 21)
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist, actions = shuffles))
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { MediaSessionPlayback(app, now = { NOW }, modes = modes).follow(song).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, seen.last()?.shuffle)
        // Spotify stops, and starts again, with a new session.
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist, actions = shuffles))
        shadowOf(Looper.getMainLooper()).idle()
        // Shown as before, through one connection: the old one let go of.
        assertEquals(true, seen.last()?.shuffle)
        assertEquals(1, modes.sessions())
        assertEquals(listOf(true, false), players.map(OwnPlayer::released))
    }

    @Test
    fun anAppsSessionThatEndsHasItsConnectionForItsShuffleLetGoOf() {
        allow()
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or (1L shl 21))
        shadowOf(sessions).addController(spotify)
        assertEquals(true, modes.shuffles(spotify))
        shadowOf(Looper.getMainLooper()).idle()
        // Ended as Spotify stops, though Android may still list it a moment.
        shadowOf(spotify).executeOnSessionDestroyed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, modes.sessions())
        assertEquals(listOf(true), players.map(OwnPlayer::released))
        assertEquals(emptyList<MediaController.Callback>(), SharedSessions.of(app).listening(spotify))
    }

    @Test
    fun anAppsSessionNoLongerListedHasItsConnectionForItsShuffleLetGoOfAsSessionsAreRead() {
        allow()
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or (1L shl 21))
        shadowOf(sessions).addController(spotify)
        assertEquals(true, modes.shuffles(spotify))
        // Gone, with no follower to hear it: what plays, asked, reads the sessions there are.
        shadowOf(sessions).clearControllers()
        assertNull(playback.nowPlaying())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, modes.sessions())
        assertEquals(listOf(true), players.map(OwnPlayer::released))
    }

    @Test
    @Config(shadows = [TakenAccess::class])
    fun anAppsSessionGoneWhileAndroidTellsTheModesNoListHasItsConnectionLetGoOfAsSessionsAreRead() {
        allow()
        val access = Shadow.extract<TakenAccess>(sessions)
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val youtube = player("com.google.android.apps.youtube.music", "YouTube Music", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(youtube)
        val stop = modes.watch(youtube, Handler(Looper.getMainLooper())) {}
        // Access taken and given back: Android dropped the modes' list listener, and nothing asked for one again.
        access.take()
        access.give()
        shadowOf(Looper.getMainLooper()).idle()
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        assertEquals(true, modes.shuffles(spotify))
        assertEquals(2, modes.sessions())
        // Spotify's session goes, unheard: what plays, asked, reads the sessions there are.
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(youtube)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, modes.sessions())
        playback.nowPlaying()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, modes.sessions())
        assertEquals(listOf(false, true), players.map(OwnPlayer::released))
        stop()
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun anAppsSessionUnlistedAfterTheLastFollowerStopsLetsGoOfItsConnectionWithoutAnotherRead() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = true)
        val modes = sessionModes { _, give -> give(own) }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        val seen = mutableListOf<Following?>()
        val follower = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect { seen += it } }
        try {
            looper.idle()
            assertEquals(true, seen.last()?.shuffle)

            follower.cancel()
            looper.idle()
            assertFalse(own.released)
            assertEquals(1, followers(spotify).size)

            val reads = CountedReads.active.get()
            shadowOf(sessions).clearControllers()
            looper.idleFor(Duration.ofSeconds(5))
            assertEquals(reads, CountedReads.active.get())
            assertEquals(0, modes.sessions())
            assertTrue(own.released)
            assertTrue(followers(spotify).isEmpty())
            assertTrue(CountedReads.Sessions.listening.isEmpty())
        } finally {
            follower.cancel()
            playback.close()
            looper.idle()
        }
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun aSessionUnlistedBeforeItsModesListListenerStartsLetsGoOfItsConnection() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = true)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        val youtube = player("com.google.android.apps.youtube.music", "YouTube Music", "Another song", song.artist)
        val modes = sessionModes { _, give ->
            assertTrue(CountedReads.Sessions.listening.isEmpty())
            // Matching already read the list, but Android unlists Spotify before the connection can watch it.
            shadowOf(sessions).clearControllers()
            shadowOf(sessions).addController(youtube)
            give(own)
        }
        val playback = MediaSessionPlayback(app, now = { NOW }, modes = modes)
        shadowOf(sessions).addController(spotify)
        shadowOf(sessions).addController(youtube)
        try {
            val reads = CountedReads.active.get()
            assertEquals(1, playback.matching(song).size)
            looper.idle()
            assertEquals(0, modes.sessions())
            assertTrue(own.released)
            assertTrue(followers(spotify).isEmpty())
            assertTrue(CountedReads.Sessions.listening.isEmpty())
            // One read found the match, and one after subscribing saw Spotify gone.
            assertEquals(reads + 2, CountedReads.active.get())
        } finally {
            playback.close()
            looper.idle()
        }
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun aSessionUnlistedBeforeItsModesListListenerStartsKeepsItsConnectionWhileWatched() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val own = OwnPlayer(shuffles = true)
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        val modes = sessionModes { _, give ->
            shadowOf(sessions).clearControllers()
            give(own)
        }
        val heard = mutableListOf<Boolean>()
        val stop = modes.watch(spotify, Handler(Looper.getMainLooper())) { heard += own.shuffleModeEnabled }
        try {
            own.shuffles = false
            looper.idle()
            assertEquals(listOf(false), heard)
            assertFalse(own.released)
        } finally {
            stop()
            looper.idle()
        }
        assertEquals(0, modes.sessions())
        assertTrue(own.released)
        assertTrue(followers(spotify).isEmpty())
        assertTrue(CountedReads.Sessions.listening.isEmpty())
    }

    @Test
    @Config(shadows = [CountedReads.Sessions::class])
    fun theModesListWatchStaysUntilItsLastConnectionGoes() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val players = mutableListOf<OwnPlayer>()
        val modes = sessionModes { _, give -> give(OwnPlayer(shuffles = true).also { players += it }) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        val youtube = player("com.google.android.apps.youtube.music", "YouTube Music", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        shadowOf(sessions).addController(youtube)
        try {
            val reads = CountedReads.active.get()
            assertEquals(true, modes.shuffles(spotify))
            val listener = CountedReads.Sessions.listening.single()
            assertEquals(true, modes.shuffles(youtube))
            assertEquals(setOf(listener), CountedReads.Sessions.listening)
            assertEquals(true, modes.shuffles(spotify))
            assertEquals(reads + 2, CountedReads.active.get())
            looper.idle()

            listener.onActiveSessionsChanged(listOf(youtube))
            looper.idle()
            assertEquals(listOf(true, false), players.map(OwnPlayer::released))
            assertEquals(setOf(listener), CountedReads.Sessions.listening)

            shadowOf(sessions).clearControllers()
            looper.idle()
            assertEquals(listOf(true, true), players.map(OwnPlayer::released))
            assertTrue(CountedReads.Sessions.listening.isEmpty())
        } finally {
            modes.close()
            looper.idle()
        }
    }

    @Test
    @Config(shadows = [TakenAccess::class])
    fun aModesConnectionHearsTheListWhenAccessComesBackWithoutAFollower() {
        allow()
        val looper = shadowOf(Looper.getMainLooper())
        val access = Shadow.extract<TakenAccess>(sessions)
        val own = OwnPlayer(shuffles = true)
        val modes = sessionModes { _, give -> give(own) }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = 1L shl 21)
        shadowOf(sessions).addController(spotify)
        try {
            access.take()
            // A read already holding the controller can open its connection while Android refuses the list watch.
            assertEquals(true, modes.shuffles(spotify))
            looper.idle()
            shadowOf(sessions).clearControllers()
            assertFalse(own.released)

            access.give()
            listenerConnected()
            assertTrue(own.released)
            assertTrue(followers(spotify).isEmpty())
        } finally {
            modes.close()
            looper.idle()
        }
    }

    @Test
    fun aConnectionForAnAppsShuffleThatAnswersOnceItsSessionWentIsLetGoOfAtOnce() {
        allow()
        var connected: ((Player) -> Unit)? = null
        val modes = sessionModes { _, give -> connected = give }
        val spotify = player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or (1L shl 21))
        shadowOf(sessions).addController(spotify)
        // Asked before it's connected, it doesn't say yet.
        assertNull(modes.shuffles(spotify))
        modes.retain(emptySet())
        shadowOf(Looper.getMainLooper()).idle()
        val late = OwnPlayer(shuffles = true)
        checkNotNull(connected)(late)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(late.released)
        assertEquals(0, modes.sessions())
        assertEquals(emptyList<MediaController.Callback>(), SharedSessions.of(app).listening(spotify))
    }

    @Test
    fun anAppThatCanBeToldToShuffleIsConnectedToThroughMedia3() {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", song.title, song.artist, actions = PlaybackState.ACTION_SEEK_TO or (1L shl 21)))
        // The connection Crosstune makes, with the player it gives kept, to let it go once done; one that comes after the
        // test is let go at once.
        val media3 = throughMedia3(app)
        val connected = mutableListOf<Player>()
        var done = false
        val modes = sessionModes { token, give -> media3(token) { if (done) it.release() else { connected += it; give(it) } } }
        val seen = mutableListOf<Following?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { MediaSessionPlayback(app, now = { NOW }, modes = modes).follow(song).collect { seen += it } }
        try {
            // Media3 finds the app's session on a thread of its own, then connects on the main thread.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (seen.lastOrNull()?.shuffle == null && System.nanoTime() < deadline) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            // Connected, it shows how the app shuffles: off, as a test's session says nothing through Media3, where
            // unconnected it would show nothing.
            assertEquals(false, seen.last()?.shuffle)
        } finally {
            done = true
            modes.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
        // Let go, so the tests after this one don't run with it still connected.
        assertEquals(emptyList<Player>(), connected.filterIsInstance<androidx.media3.session.MediaController>().filter { it.isConnected })
    }

    @Test
    fun anAppSayingNothingOfWhatItPlaysIsntTheOneThatHasTheSong() {
        allow()
        val silent = player("com.example.silent", "Silent", song.title, song.artist)
        shadowOf(silent).setMetadata(null)
        val paused = player("com.example.music", "Music", song.title, song.artist, state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(silent)
        shadowOf(sessions).addController(paused)
        // The one playing names nothing, so it's the paused one that's played, paused and followed.
        assertEquals(paused, playback.appFor(song))
    }

    @Test
    fun radioGardenNamesTheSongItsStationPlaysFromItsQueueWhenAskedStraightAway() {
        allow()
        sounding()
        val station = "1LIVE"
        shadowOf(sessions).addController(player(RadioGarden.PACKAGE, "Radio Garden", station, "Cologne", album = "Radio Garden"))
        queues[RadioGarden.PACKAGE] = listOf(MediaSession.QueueItem(MediaDescription.Builder().setTitle(station).setSubtitle("The Kid LAROI - A PLACE TO GO").build(), 0))
        // Asked outside any screen's watch, its queue is read as one is.
        assertEquals(MusicMetadata("A PLACE TO GO", "The Kid LAROI"), checkNotNull(playback.playingUnnamed()).queueSong)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(shadows = [CoverBitmap::class])
    fun aPictureChangedUnderTheSameNameIsReadAgainOnceItsAppSaysSoWhileItsFollowed() {
        val controller = aBitmapCover()
        shadowOf(sessions).addController(controller)
        // Followed, its session is listened to, so its picture is read again only when it says new metadata.
        followed(MusicMetadata("Fake Song", "Fake Artist"))
        val first = coverWhenReady { playback.nowPlaying()?.metadata?.artworkUrl }
        requireNotNull(requireNotNull(controller.metadata).getBitmap(MediaMetadata.METADATA_KEY_ART)).eraseColor(Color.BLUE)
        shadowOf(controller).executeOnMetadataChanged(controller.metadata)
        shadowOf(Looper.getMainLooper()).idle()
        val second = coverWhenReady { playback.nowPlaying()?.metadata?.artworkUrl?.takeIf { it != first } }
        assertNotEquals(first, second)
    }

    @Test
    fun theAppPlayingItSaysWhetherItShufflesAndIsToldTo() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        // One that can't be told to shows nothing of it.
        val seen = followed()
        assertNull(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.shuffle)
        modes.on = false
        modes.said()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.shuffle)
        // Turned on in the app, it shows at once, though nothing else changed.
        modes.on = true
        modes.said()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.shuffle)

        playback.shuffle(song, on = false)
        assertEquals(listOf("com.spotify.music" to false), modes.told)
        // Nothing playing it, nothing to tell.
        playback.shuffle(MusicMetadata("Other", "Band"), on = true)
        assertEquals(1, modes.told.size)

        // An app no longer followed, or no longer followed at all, is no longer watched.
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(modes.watching.isEmpty())
        shadowOf(sessions).addController(spotify)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, modes.watching.size)
        collecting.forEach(Job::cancel)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(modes.watching.isEmpty())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun theAppPlayingItSaysHowItRepeatsAndIsToldTo() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).addController(spotify)
        val seen = followed()
        assertNull(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.repeat)
        // Changed in the app, it shows at once, though nothing else changed.
        modes.repeats = Repeat.ONE
        modes.said()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Repeat.ONE, checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.repeat)

        playback.repeat(song, Repeat.ALL)
        assertEquals(listOf("com.spotify.music" to Repeat.ALL), modes.toldRepeat)
        assertEquals(emptyList<String>(), asked())
        // Nothing playing it, nothing to tell.
        playback.repeat(MusicMetadata("Other", "Band"), Repeat.OFF)
        assertEquals(1, modes.toldRepeat.size)
        // With a repeat button of its own, it's that button that's pressed, as YouTube Music won't be told.
        shadowOf(spotify).setPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT)
                .addCustomAction(PlaybackState.CustomAction.Builder("loop_mode_action", "Repeat off", 1).build()).build()
        )
        playback.repeat(song, Repeat.ALL)
        assertEquals(1, modes.toldRepeat.size)
        assertEquals(listOf("sendCustomAction loop_mode_action"), asked())
    }

    /** What an app says of how it plays, as Spotify does once its player errors. */
    private fun MediaController.says(state: Int, actions: Long = PlaybackState.ACTION_SEEK_TO or MODES) {
        shadowOf(this).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, 1_000, 1f, PLAYED_AT).setActions(actions).build())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSessionInErrorKeepsItsLastStateStoppedAndItsButtonsReachIt() {
        allow()
        val controls = PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or MODES
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_PAUSED, actions = controls)
        val like = PlaybackState.CustomAction.Builder("ADD_TO", "Add to collection", 6).build()
        shadowOf(spotify).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 42_000, 1f, PLAYED_AT).setActions(controls).addCustomAction(like).build())
        shadowOf(sessions).addController(spotify)
        modes.repeats = Repeat.ALL
        modes.on = false
        val seen = followed()
        val before = checkNotNull(seen.last()) { "Expected a song followed" }
        assertEquals(AppAction("ADD_TO", "Add to collection", 6, liked = false), before.like)
        // Spotify's free plan errs when told to repeat the song, and says nothing it can do (Issue #1453): the player
        // keeps where it was, stopped, with Repeat, Shuffle and skip. Seeking and the like, which it would drop, go.
        spotify.says(PlaybackState.STATE_ERROR, actions = 0)
        val stalled = checkNotNull(seen.last()) { "Expected the player kept in an error" }
        assertEquals(before.copy(clock = before.clock.copy(atMs = NOW, playing = false), canSeek = false, like = null), stalled)
        // Saying it takes them again while it errs, they're back, and so are its own modes.
        modes.repeats = Repeat.OFF
        modes.on = true
        shadowOf(spotify).executeOnPlaybackStateChanged(
            PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).setActions(controls).addCustomAction(like).build()
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(stalled.copy(canSeek = true, like = before.like, repeat = Repeat.OFF, shuffle = true), seen.last())
        // Play asks that session to play, not for the song again.
        playback.playPause(song, true, null, stalled.session)
        assertEquals(listOf("play"), asked())
        assertTrue(woken.isEmpty())
        // Playing again, it's followed as it says.
        spotify.says(PlaybackState.STATE_PLAYING, controls)
        assertEquals(true, seen.last()?.clock?.playing)
    }

    @Test
    fun aSessionFirstSeenInErrorOrAnotherSessionsErrorShowsNothing() {
        allow()
        val spotify = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd", state = PlaybackState.STATE_ERROR)
        shadowOf(sessions).addController(spotify)
        val seen = followed()
        assertNull(seen.last())
        // Followed in one session, then only in another that errs, nothing of the first is shown for it.
        val other = player("com.spotify.music", "Spotify", "Blinding Lights", "The Weeknd")
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(other)
        shadowOf(Looper.getMainLooper()).idle()
        val playing = checkNotNull(seen.last()) { "Expected the other session followed" }
        assertTrue(playing.clock.playing)
        // Playing when it errs, it's stopped where it got to.
        other.says(PlaybackState.STATE_ERROR)
        assertEquals(PlaybackClock(playing.clock.positionAt(NOW), NOW, playing.clock.speed, playing = false), seen.last()?.clock)
        other.says(PlaybackState.STATE_PLAYING)
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(spotify)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
        // Stopped, rather than failing, it plays nothing to follow, as before.
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(other)
        shadowOf(Looper.getMainLooper()).idle()
        other.says(PlaybackState.STATE_STOPPED)
        assertNull(seen.last())
    }

    /** A music app [app] with the song, as Spotify's free plan, which refuses repeating it (Issue #1453). */
    private fun music(app: String, state: Int = PlaybackState.STATE_PLAYING): MediaController {
        allow()
        return player(app, app, song.title, song.artist, state = state).also { shadowOf(sessions).addController(it) }
    }

    /** What each app was told of repeating, in turn. */
    private fun told(app: String, vararg how: Repeat) = how.map { app to it }

    /** The app's way of repeating, as it says it, to each that watches it. */
    private fun reportsRepeat(how: Repeat?) {
        modes.repeats = how
        modes.said()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(shadows = [OddControllers::class])
    fun howTheAppRepeatsIsLetGoOnceItsSessionCantBeRead() {
        val spotify = music("com.spotify.music")
        val seen = followed()
        reportsRepeat(Repeat.ALL)
        assertEquals(Repeat.ALL, seen.last()?.repeat)
        for (each in listOf(Odd.STATE_FAILS, Odd.METADATA_FAILS, Odd.PACKAGE_FAILS)) {
            OddControllers.odd[spotify] = each
            reportsRepeat(Repeat.OFF)
            assertEquals(each.name, Repeat.ALL, seen.last()?.repeat)
            OddControllers.odd.remove(spotify)
        }
    }

    @Test
    @Config(shadows = [AppAsked::class, OddControllers::class])
    fun anAskToRepeatTheSongIsLetGoOnceItsSessionCantBeRead() {
        for (each in listOf(Odd.STATE_FAILS, Odd.METADATA_FAILS, Odd.PACKAGE_FAILS)) {
            // Its error, said once it can't be read, isn't taken as a refusal.
            val app = "refusing.${each.name.lowercase()}"
            val erring = music(app)
            playback.repeat(song, Repeat.ONE, app)
            OddControllers.odd[erring] = each
            erring.says(PlaybackState.STATE_ERROR)
            assertEquals(each.name, told(app, Repeat.ONE), modes.toldRepeat.filter { (told, _) -> told == app })
            OddControllers.odd.remove(erring)
            // Refused while it could be read, off reaching it once it can't isn't followed by play.
            val refused = refusing("off.${each.name.lowercase()}")
            OddControllers.odd[refused] = each
            reportsRepeat(Repeat.OFF)
            assertEquals(each.name, emptyList<String>(), asked())
            OddControllers.odd.remove(refused)
            // Let go, it isn't played though off is said again once it can be read.
            reportsRepeat(Repeat.OFF)
            assertEquals(each.name, emptyList<String>(), asked())
        }
    }

    /** [app], told to repeat the song, refuses it with an error, and is told not to repeat. */
    private fun refusing(app: String, state: Int = PlaybackState.STATE_PLAYING): MediaController = music(app, state).also {
        playback.repeat(song, Repeat.ONE, app)
        it.says(PlaybackState.STATE_ERROR)
        assertEquals(told(app, Repeat.ONE, Repeat.OFF), modes.toldRepeat.filter { (told, _) -> told == app })
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppThatRefusesRepeatingTheSongIsToldOffThenPlayedOnceOffReachedItAndNeverToldToAgain() {
        val spotify = music("com.spotify.music")
        val seen = followed()
        reportsRepeat(Repeat.ALL)
        playback.repeat(song, Repeat.ONE)
        assertEquals(told("com.spotify.music", Repeat.ONE), modes.toldRepeat)
        // Spotify's free plan answers with an error at once: it's told not to repeat, but not played before that reached it.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_999))
        spotify.says(PlaybackState.STATE_ERROR, actions = 0)
        assertEquals(told("com.spotify.music", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
        assertEquals(emptyList<String>(), asked())
        // The player keeps the song where it was, stopped, with its repeat.
        val stalled = checkNotNull(seen.last()) { "Expected the player kept in the error" }
        assertFalse(stalled.clock.playing)
        assertEquals(Repeat.ALL, stalled.repeat)
        // Erring again, or another way said, is not off reaching it.
        spotify.says(PlaybackState.STATE_ERROR, actions = 0)
        reportsRepeat(Repeat.ALL)
        assertEquals(emptyList<String>(), asked())
        // Off reached it, so it's played again, once, as pressing play in Spotify brings it back.
        reportsRepeat(Repeat.OFF)
        assertEquals(listOf("play"), asked())
        // The player shows the way it last read while the app says it can't be told to, until it says it can again.
        assertEquals(Repeat.ALL, seen.last()?.repeat)
        spotify.says(PlaybackState.STATE_PLAYING)
        assertEquals(Repeat.OFF, seen.last()?.repeat)
        reportsRepeat(Repeat.OFF)
        spotify.says(PlaybackState.STATE_BUFFERING)
        assertEquals(emptyList<String>(), asked())

        // Asked again, from all of its list, it's told not to repeat, and nothing's watched.
        spotify.says(PlaybackState.STATE_PLAYING)
        playback.repeat(song, Repeat.ONE)
        assertEquals(Repeat.OFF, modes.toldRepeat.last().second)
        spotify.says(PlaybackState.STATE_ERROR)
        reportsRepeat(Repeat.OFF)
        assertEquals(3, modes.toldRepeat.size)
        assertEquals(emptyList<String>(), asked())
        // The other ways are told as asked.
        playback.repeat(song, Repeat.ALL)
        assertEquals("com.spotify.music" to Repeat.ALL, modes.toldRepeat.last())
        // Seen repeating the song, which may only be Media3 saying what it was asked, it's still not asked to.
        spotify.says(PlaybackState.STATE_PLAYING)
        reportsRepeat(Repeat.ONE)
        playback.repeat(song, Repeat.ONE)
        assertEquals("com.spotify.music" to Repeat.OFF, modes.toldRepeat.last())
        // Started over, Crosstune asks it again: it may have erred for another reason, or have another plan now.
        MediaSessionPlayback(app, now = { NOW }, modes = modes, clockLog = PracticeClockLog(true)).repeat(song, Repeat.ONE)
        assertEquals("com.spotify.music" to Repeat.ONE, modes.toldRepeat.last())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun everyPlaybackSourceCrosstuneMakesKnowsWhatAnotherLearnedAppsRefuse() {
        val screen = MainActivity.sessionPlayback(app)
        val queue = MainActivity.sessionPlayback(app)
        val spotify = music("refused.everywhere")
        screen.repeat(song, Repeat.ONE, "refused.everywhere")
        spotify.says(PlaybackState.STATE_ERROR)
        spotify.says(PlaybackState.STATE_PLAYING)
        assertEquals(emptyList<String>(), asked())
        // Told not to repeat rather than to repeat the song, the queue's watches nothing: no error of it is played again.
        queue.repeat(song, Repeat.ONE, "refused.everywhere")
        spotify.says(PlaybackState.STATE_ERROR)
        spotify.says(PlaybackState.STATE_BUFFERING)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppThatRefusedIsPlayedAgainOnlyWhenItLeavesTheErrorSoonNeitherPlayingNorPaused() {
        // Leaving the error, it's played again; already playing, or paused, it's left so.
        refusing("left.error").says(PlaybackState.STATE_BUFFERING)
        assertEquals(listOf("play"), asked())
        // Once it's out of the error, it's no longer watched: buffering later on is not played over.
        val playsAgain = refusing("plays.again")
        playsAgain.says(PlaybackState.STATE_PLAYING)
        playsAgain.says(PlaybackState.STATE_BUFFERING)
        refusing("paused.after").says(PlaybackState.STATE_PAUSED)
        assertEquals(emptyList<String>(), asked())
        // Only soon after: off that never reaches it leaves Play to the user.
        val late = refusing("just.in.time")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_999))
        late.says(PlaybackState.STATE_BUFFERING)
        assertEquals(listOf("play"), asked())
        // Refused late in the time to answer, it has the whole time again for off to reach it.
        val lateAnswer = music("late.answer")
        playback.repeat(song, Repeat.ONE, "late.answer")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_999))
        lateAnswer.says(PlaybackState.STATE_ERROR)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_999))
        lateAnswer.says(PlaybackState.STATE_BUFFERING)
        assertEquals(listOf("play"), asked())
        val never = refusing("too.late")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000))
        never.says(PlaybackState.STATE_BUFFERING)
        reportsRepeat(Repeat.OFF)
        assertEquals(emptyList<String>(), asked())
        // Paused when asked, it's not played.
        refusing("was.paused", PlaybackState.STATE_PAUSED).says(PlaybackState.STATE_BUFFERING)
        // Paused in the app after it's asked, it's not played either.
        val pausedThere = music("paused.there")
        playback.repeat(song, Repeat.ONE, "paused.there")
        pausedThere.says(PlaybackState.STATE_PAUSED)
        pausedThere.says(PlaybackState.STATE_ERROR)
        assertEquals(told("paused.there", Repeat.ONE, Repeat.OFF), modes.toldRepeat.filter { it.first == "paused.there" })
        pausedThere.says(PlaybackState.STATE_BUFFERING)
        // Nor one played or paused from Crosstune meanwhile, or no longer among the sessions Android shows.
        refusing("played.here")
        playback.playPause(song, true, "played.here")
        assertEquals(listOf("play"), asked())
        reportsRepeat(Repeat.OFF)
        val gone = refusing("gone")
        shadowOf(sessions).clearControllers()
        gone.says(PlaybackState.STATE_BUFFERING)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun anErrorCountsAsARefusalOnlySoonAfterTheLatestAskOnTheSameSongAndSession() {
        // Too late, it's something else.
        val slow = music("slow")
        playback.repeat(song, Repeat.ONE, "slow")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000))
        slow.says(PlaybackState.STATE_ERROR)
        // Asked twice before it answers, it's told off once.
        val twice = music("twice")
        playback.repeat(song, Repeat.ONE, "twice")
        playback.repeat(song, Repeat.ONE, "twice")
        twice.says(PlaybackState.STATE_ERROR)
        assertEquals(told("twice", Repeat.ONE, Repeat.ONE, Repeat.OFF), modes.toldRepeat.filter { it.first == "twice" })
        // Tapped again meanwhile, its error answers the newer ask, which wasn't to repeat the song.
        val tapped = music("tapped")
        playback.repeat(song, Repeat.ONE, "tapped")
        playback.repeat(song, Repeat.OFF, "tapped")
        tapped.says(PlaybackState.STATE_ERROR)
        // On to another song, or another session, or with the player closed, or paused from Crosstune, it's no answer.
        val movedOn = music("moved.on")
        playback.repeat(song, Repeat.ONE, "moved.on")
        movedOn.says("Another Song", song.artist, 200_000)
        movedOn.says(PlaybackState.STATE_ERROR)
        val ended = music("ended")
        playback.repeat(song, Repeat.ONE, "ended")
        shadowOf(ended).executeOnSessionDestroyed()
        shadowOf(Looper.getMainLooper()).idle()
        ended.says(PlaybackState.STATE_ERROR)
        val closed = music("closed")
        playback.repeat(song, Repeat.ONE, "closed")
        playback.forgetAsks()
        closed.says(PlaybackState.STATE_ERROR)
        val pausedHere = music("paused.here")
        playback.repeat(song, Repeat.ONE, "paused.here")
        playback.playPause(song, false, "paused.here")
        pausedHere.says(PlaybackState.STATE_ERROR)
        // Already in an error when asked, the same error again is no answer.
        val stale = music("stale", PlaybackState.STATE_ERROR)
        playback.repeat(song, Repeat.ONE, "stale")
        stale.says(PlaybackState.STATE_ERROR)
        assertEquals(
            told("slow", Repeat.ONE) + told("twice", Repeat.ONE, Repeat.ONE, Repeat.OFF) + told("tapped", Repeat.ONE, Repeat.OFF) +
                told("moved.on", Repeat.ONE) + told("ended", Repeat.ONE) + told("closed", Repeat.ONE) + told("paused.here", Repeat.ONE) + told("stale", Repeat.ONE),
            modes.toldRepeat
        )
        // None of them refused: asked again, each is told to repeat the song.
        val apps = listOf("slow", "tapped", "ended", "closed", "paused.here")
        apps.forEach { playback.repeat(song, Repeat.ONE, it) }
        playback.forgetAsks()
        assertEquals(apps.map { it to Repeat.ONE }, modes.toldRepeat.takeLast(5))
        // Out of that error and into another after the ask, it's an answer.
        stale.says(PlaybackState.STATE_BUFFERING)
        playback.repeat(song, Repeat.ONE, "stale")
        stale.says(PlaybackState.STATE_ERROR)
        assertEquals("stale" to Repeat.OFF, modes.toldRepeat.last())
    }

    @Test
    fun anErrorFromAnotherSessionOfTheSameAppIsNoAnswerAndAnErrorSentBeforeTheAskEndedIsIgnored() {
        val asked = music("two.sessions")
        val other = music("two.sessions", PlaybackState.STATE_PAUSED)
        playback.repeat(song, Repeat.ONE, "two.sessions")
        other.says(PlaybackState.STATE_ERROR)
        assertEquals(told("two.sessions", Repeat.ONE), modes.toldRepeat)
        // Sent as the ask ended, it arrives after: no answer either.
        shadowOf(asked).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).build())
        playback.forgetAsks()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(told("two.sessions", Repeat.ONE), modes.toldRepeat)
        // So is a new song sent then.
        asked.says(PlaybackState.STATE_PLAYING)
        playback.repeat(song, Repeat.ONE, "two.sessions")
        shadowOf(asked).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Another Song").build())
        playback.forgetAsks()
        shadowOf(Looper.getMainLooper()).idle()
        // The same song said again is still the song asked of.
        asked.says(song.title, song.artist, 200_000)
        playback.repeat(song, Repeat.ONE, "two.sessions")
        asked.says(song.title, song.artist, 200_000)
        asked.says(PlaybackState.STATE_ERROR)
        assertEquals(told("two.sessions", Repeat.ONE, Repeat.ONE, Repeat.ONE, Repeat.OFF), modes.toldRepeat)
    }

    /** What [app] says it plays now, without telling it yet, as Android's getters may be ahead of its callbacks. */
    private fun MediaController.nowSays(state: Int? = null, title: String? = null) {
        if (state != null) shadowOf(this).setPlaybackState(PlaybackState.Builder().setState(state, 1_000, 1f, PLAYED_AT).setActions(MODES).build())
        if (title != null) shadowOf(this).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).build())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppThatRefusedIsPlayedAgainOnlyAsItIsNowNotAsItLastSaid() {
        // Paused, or on another song, by the time off is said, it's left so, though it hasn't said so yet.
        refusing("paused.meanwhile").nowSays(PlaybackState.STATE_PAUSED)
        reportsRepeat(Repeat.OFF)
        refusing("moved.on.meanwhile").nowSays(title = "Another Song")
        reportsRepeat(Repeat.OFF)
        assertEquals(emptyList<String>(), asked())
        // Saying nothing of how it plays isn't leaving the error.
        val silent = refusing("says.nothing")
        shadowOf(silent).executeOnPlaybackStateChanged(null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), asked())
        // Still in the error, it's played once off is said.
        silent.nowSays(PlaybackState.STATE_ERROR)
        reportsRepeat(Repeat.OFF)
        assertEquals(listOf("play"), asked())
        // On another song by the time its error comes, the error isn't its answer.
        val other = music("other.song.erring")
        playback.repeat(song, Repeat.ONE, "other.song.erring")
        other.nowSays(title = "Another Song")
        other.says(PlaybackState.STATE_ERROR)
        assertEquals(told("other.song.erring", Repeat.ONE), modes.toldRepeat.filter { it.first == "other.song.erring" })
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppThatRefusedAndNowSaysNothingOfHowItPlaysIsNotPlayed() {
        // Its error said, then no state at all by the time off is said: nothing's sent.
        val gone = refusing("says.nothing.now")
        shadowOf(gone).setPlaybackState(null)
        reportsRepeat(Repeat.OFF)
        assertEquals(emptyList<String>(), asked())
        // That ended the ask: back in its error, off said again, it still isn't played.
        gone.nowSays(PlaybackState.STATE_ERROR)
        reportsRepeat(Repeat.OFF)
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun anAskIsNoLongerWatchedOnceItsFollowEnds() {
        // Crosstune closed right after it asked, the app's error later is no answer to it.
        val left = music("closed.on")
        val following = CoroutineScope(Dispatchers.Unconfined).launch { playback.follow(song).collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        playback.repeat(song, Repeat.ONE, "closed.on")
        following.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        left.says(PlaybackState.STATE_ERROR)
        assertEquals(told("closed.on", Repeat.ONE), modes.toldRepeat)
    }

    @Test
    fun anAskStaysWatchedWhileAnotherFollowOfItsAppIsOn() {
        // A brief look at what plays ends while the player still follows the app: the error after is still its answer.
        val shared = music("followed.twice")
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val player = scope.launch { playback.follow(song).collect {} }
        val brief = scope.launch { playback.follow(song).collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        playback.repeat(song, Repeat.ONE, "followed.twice")
        brief.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        shared.says(PlaybackState.STATE_ERROR)
        assertEquals(told("followed.twice", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
        player.cancel()
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun movingOnFromTheSongEndsAnAskToRepeatIt() {
        // Skipped, or a song picked from its queue, before the app says it: its error after is no answer.
        val skipped = music("skipped.on")
        playback.repeat(song, Repeat.ONE, "skipped.on")
        playback.skip(song, next = true, app = "skipped.on")
        skipped.says(PlaybackState.STATE_ERROR)
        val picked = music("picked.on")
        playback.repeat(song, Repeat.ONE, "picked.on")
        playback.playQueued(song, 3, "picked.on")
        picked.says(PlaybackState.STATE_ERROR)
        assertEquals(told("skipped.on", Repeat.ONE) + told("picked.on", Repeat.ONE), modes.toldRepeat)
        assertEquals(listOf("skipToNext", "skipToQueueItem 3"), asked())
        // Refused, then moved on before off is said: off said is no cue to play.
        refusing("refused.then.skipped")
        playback.skip(song, next = true, app = "refused.then.skipped")
        reportsRepeat(Repeat.OFF)
        assertEquals(listOf("skipToNext", "play"), asked())
        refusing("refused.then.picked")
        playback.playQueued(song, 3, "refused.then.picked")
        reportsRepeat(Repeat.OFF)
        assertEquals(listOf("skipToQueueItem 3", "play"), asked())
    }

    /** A source told of modes as SessionModes tells an app, on the main thread, in turn: what it's told waits there a moment. */
    private fun toldInTurn(): MediaSessionPlayback {
        val main = android.os.Handler(Looper.getMainLooper())
        val inTurn = object : AppModes by modes {
            override fun repeat(app: MediaController, how: Repeat) {
                main.post { AppAsked.calls += "repeat $how" }
            }
            override fun afterTold(act: () -> Unit) {
                main.post(act)
            }
        }
        return MediaSessionPlayback(app, now = { NOW }, modes = inTurn)
    }

    /** [app] asked by [source] to repeat the song, and its error, heard: off is told, and waits to go out. */
    private fun refusedJustNow(source: MediaSessionPlayback, app: String) {
        val refusing = music(app)
        source.repeat(song, Repeat.ONE, app)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(refusing).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 1_000, 1f, PLAYED_AT).setActions(MODES).build())
        shadowOf(Looper.getMainLooper()).runOneTask()
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSkipAfterARefusalGoesOutAfterTheOffItWasTold() {
        // The user skips before off went out: the skip, and its play, go after it.
        val source = toldInTurn()
        refusedJustNow(source, "skipped.as.it.refused")
        source.skip(song, next = true, app = "skipped.as.it.refused")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("repeat ONE", "repeat OFF", "skipToNext", "play"), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aPlayAfterARefusalGoesOutAfterTheOffItWasTold() {
        // Played before off went out, it would err again, with nothing watching: play goes after it.
        val source = toldInTurn()
        refusedJustNow(source, "played.as.it.refused")
        source.playPause(song, play = true, app = "played.as.it.refused")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("repeat ONE", "repeat OFF", "play"), asked())
        // Played from the bar, by its app, the same.
        refusedJustNow(source, "bar.played.as.it.refused")
        source.playApp("bar.played.as.it.refused")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("repeat ONE", "repeat OFF", "play"), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongAskedForAfterARefusalGoesOutAfterTheOffItWasTold() = runBlocking {
        // Another song tapped before off went out, as from Recent: it's asked for after off, or the app errs again.
        val source = toldInTurn()
        refusedJustNow(source, "asked.as.it.refused")
        val sent = async(start = CoroutineStart.UNDISPATCHED) { source.playSong(song, "asked.as.it.refused", link = null, mustStart = false, orLastPlayed = false) }
        assertFalse(sent.isCompleted)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.await())
        val asked = asked()
        assertEquals(listOf("repeat ONE", "repeat OFF"), asked.take(2))
        assertTrue(asked.toString(), asked.drop(2).single().startsWith("playFromSearch"))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aListAskedForAfterARefusalGoesOutAfterTheOffItWasTold() = runBlocking {
        val source = toldInTurn()
        refusedJustNow(source, "list.asked.as.it.refused")
        val sent = async(start = CoroutineStart.UNDISPATCHED) { source.playList("list.asked.as.it.refused", "https://open.spotify.com/playlist/1") }
        assertFalse(sent.isCompleted)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.await())
        assertEquals(listOf("repeat ONE", "repeat OFF", "playFromUri https://open.spotify.com/playlist/1"), asked())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSkipEndsTheAskAsItsTappedThoughItGoesOutAfter() {
        // Its error already waiting as the user skips: the skip ended the ask, so the error is no refusal.
        val source = toldInTurn()
        val skipped = music("skipped.before.its.error")
        source.repeat(song, Repeat.ONE, "skipped.before.its.error")
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(skipped).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 1_000, 1f, PLAYED_AT).setActions(MODES).build())
        source.skip(song, next = true, app = "skipped.before.its.error")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("repeat ONE", "skipToNext", "play"), asked())
    }

    @Test
    fun anAppsModesDoWhatComesAfterOnceWhatItWasToldWentOut() {
        // SessionModes tells apps on the main thread, in turn, so what comes after waits there too.
        var done = false
        SessionModes(app).afterTold { done = true }
        assertFalse(done)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(done)
    }

    @Test
    fun anAskMadeAsTheLastFollowOfItsAppLeavesStaysWatched() {
        // The old follow leaves, and before it's done a new one comes and asks: the new ask is the new follow's.
        val shared = music("asked.as.it.left")
        var meanwhile: () -> Unit = {}
        val followers = object : ConcurrentHashMap<MediaSession.Token, Int>() {
            override fun computeIfPresent(key: MediaSession.Token, remappingFunction: java.util.function.BiFunction<in MediaSession.Token, in Int, out Int?>): Int? =
                super.computeIfPresent(key, remappingFunction).also { meanwhile().also { meanwhile = {} } }
        }
        val source = MediaSessionPlayback(app, now = { NOW }, modes = modes, followers = followers)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val old = scope.launch { source.follow(song).collect {} }
        shadowOf(Looper.getMainLooper()).idle()
        meanwhile = {
            collecting += scope.launch { source.follow(song).collect {} }
            source.repeat(song, Repeat.ONE, "asked.as.it.left")
        }
        old.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        shared.says(PlaybackState.STATE_ERROR)
        assertEquals(told("asked.as.it.left", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
    }

    @Test
    fun aSongOpenedInAnAppEndsAnAskToRepeatTheOneBefore() {
        // The app loads the song opened in it: an error as it does is no answer to the ask before.
        val spotify = music("com.spotify.music")
        playback.repeat(song, Repeat.ONE, "com.spotify.music")
        assertTrue(playback.openSong("com.spotify.music", "https://open.spotify.com/track/1"))
        spotify.says(PlaybackState.STATE_ERROR)
        // Nothing opened, the ask stays watched.
        val kept = music("kept.on")
        playback.repeat(song, Repeat.ONE, "kept.on")
        shadowOf(app).checkActivities(true)
        assertFalse(playback.openSong("com.example.gone", "https://music.youtube.com/watch?v=other000000"))
        kept.says(PlaybackState.STATE_ERROR)
        assertEquals(told("com.spotify.music", Repeat.ONE) + told("kept.on", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
    }

    @Test
    fun anAskEndsWithItsSongThoughTheAppComesBackToIt() {
        // Moved on to another song, then back, an error on the song asked of is no answer: the ask ended with it.
        val away = music("away.and.back")
        playback.repeat(song, Repeat.ONE, "away.and.back")
        away.says("Another Song", song.artist, 0)
        away.says(song.title, song.artist, 0)
        away.says(PlaybackState.STATE_ERROR)
        // On another song when its error came, then back on the one asked of, a new error is no answer either.
        val back = music("back.before.its.error")
        playback.repeat(song, Repeat.ONE, "back.before.its.error")
        back.nowSays(title = "Another Song")
        back.says(PlaybackState.STATE_ERROR)
        back.nowSays(title = song.title)
        back.says(PlaybackState.STATE_PLAYING)
        back.says(PlaybackState.STATE_ERROR)
        assertEquals(told("away.and.back", Repeat.ONE) + told("back.before.its.error", Repeat.ONE), modes.toldRepeat)
    }

    @Test
    fun anAskIsNoLongerWatchedOnceTheSongIsFollowedElsewhere() {
        val left = music("left.behind")
        followed()
        playback.repeat(song, Repeat.ONE, "left.behind")
        // Out of the list Android shows, without ending, it's no longer followed, nor watched.
        shadowOf(sessions).clearControllers()
        shadowOf(Looper.getMainLooper()).idle()
        left.says(PlaybackState.STATE_ERROR)
        assertEquals(told("left.behind", Repeat.ONE), modes.toldRepeat)
        // Followed still, it's watched.
        shadowOf(sessions).addController(left)
        shadowOf(Looper.getMainLooper()).idle()
        left.says(PlaybackState.STATE_PLAYING)
        playback.repeat(song, Repeat.ONE, "left.behind")
        left.says(PlaybackState.STATE_ERROR)
        assertEquals(told("left.behind", Repeat.ONE, Repeat.ONE, Repeat.OFF), modes.toldRepeat)
    }

    @Test
    fun anAskOfAnAppNotFollowedStaysWatchedAsTheFollowMovesBetweenOthers() {
        val first = music("first.app")
        val asked = music("asked.app", PlaybackState.STATE_PAUSED)
        val seen = followed()
        assertEquals("first.app", seen.last()?.appPackage)
        playback.repeat(song, Repeat.ONE, "asked.app")
        // The follow leaves the first app for a third: the ask of the paused one, never followed, is still watched.
        shadowOf(sessions).clearControllers()
        // The third goes in first, so the asked one is never the only one, nor followed.
        music("third.app")
        shadowOf(sessions).addController(asked)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("third.app", seen.last()?.appPackage)
        first.says(PlaybackState.STATE_PAUSED)
        asked.says(PlaybackState.STATE_ERROR)
        assertEquals(told("asked.app", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
    }

    @Test
    fun whatAnErringSessionShowsIsOnlyEverItsOwnAndOfTheItemItErrsOn() {
        music("first.app")
        val seen = followed()
        val late = modes.watching.toList()
        // Followed in another app now, the first's modes, posted before, change nothing shown.
        val second = music("second.app")
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(second)
        shadowOf(Looper.getMainLooper()).idle()
        val followingSecond = checkNotNull(seen.last()) { "Expected the second app followed" }
        assertEquals("second.app", followingSecond.appPackage)
        late.forEach { it(Repeat.ALL) }
        assertEquals(followingSecond, seen.last())
        // Erring, it's its own state that's kept.
        second.says(PlaybackState.STATE_ERROR)
        assertEquals("second.app", seen.last()?.appPackage)
        assertEquals(followingSecond.session, seen.last()?.session)
        // Another item while it errs, even under the same name, keeps nothing of the one before.
        shadowOf(second).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "another").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen.last())
    }

    @Test
    @Config(shadows = [CountedReads.Controller::class])
    fun aModeChangeIsReadOnceForEveryFollowerOfTheSession() {
        music("com.spotify.music")
        val first = followed()
        val second = followed()
        CountedReads.reset()
        modes.repeats = Repeat.ONE
        modes.said()
        assertEquals(CountedReads.counts(), 0, CountedReads.states.get())
        shadowOf(Looper.getMainLooper()).idle()
        // Both followers show it, from one read of the session, together on the main thread's next turn.
        assertEquals(listOf<Repeat?>(Repeat.ONE, Repeat.ONE), listOf(first.last()?.repeat, second.last()?.repeat))
        assertEquals(CountedReads.counts(), 1, CountedReads.states.get())
        assertTrue(CountedReads.counts(), CountedReads.metadata.get() <= 1)
    }

    @Test
    @Config(shadows = [CountedReads.Controller::class])
    fun aModeTheSessionBeforePostedReadsNothingOnceAnotherIsFollowed() {
        music("first.app")
        followed()
        val late = modes.watching.toList()
        val second = music("second.app")
        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(second)
        shadowOf(Looper.getMainLooper()).idle()
        val current = modes.watching.toList()
        CountedReads.reset()
        late.forEach { it(Repeat.ALL) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CountedReads.counts(), 0, CountedReads.states.get() + CountedReads.metadata.get())
        // The followed session's own is read.
        current.forEach { it(Repeat.ALL) }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(CountedReads.counts(), CountedReads.states.get() > 0)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSeekKeepsTheAskWatchedAndAModeSaidAfterItEndedIsNoAnswer() {
        val seeking = music("seeking")
        playback.repeat(song, Repeat.ONE, "seeking")
        playback.seekTo(song, 1_000, "seeking")
        assertEquals(listOf("seekTo 1000"), asked())
        seeking.says(PlaybackState.STATE_ERROR)
        assertEquals(told("seeking", Repeat.ONE, Repeat.OFF), modes.toldRepeat)
        // Off, as the app posts it, arriving once the player closed, plays nothing.
        val late = modes.watching.toList()
        playback.forgetAsks()
        late.forEach { it(Repeat.OFF) }
        assertEquals(emptyList<String>(), asked())
        // Another item under the same name, by its id, is another song.
        val other = music("other.item")
        shadowOf(other).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "one").build())
        playback.repeat(song, Repeat.ONE, "other.item")
        shadowOf(other).executeOnMetadataChanged(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "two").build())
        shadowOf(Looper.getMainLooper()).idle()
        other.says(PlaybackState.STATE_ERROR)
        assertEquals(told("other.item", Repeat.ONE), modes.toldRepeat.filter { it.first == "other.item" })
    }

    @Test
    fun whatOneAppRefusedIsKnownToEveryPlaybackSourceAndNoOtherApp() {
        val shared = RepeatOneRefusals()
        val screen = MediaSessionPlayback(app, now = { NOW }, modes = modes, clockLog = PracticeClockLog(true), repeatOneRefusals = shared)
        val queue = MediaSessionPlayback(app, now = { NOW }, modes = modes, clockLog = PracticeClockLog(true), repeatOneRefusals = shared)
        val spotify = music("com.spotify.music")
        music("other.app")
        screen.repeat(song, Repeat.ONE, "com.spotify.music")
        spotify.says(PlaybackState.STATE_ERROR)
        queue.repeat(song, Repeat.ONE, "com.spotify.music")
        queue.repeat(song, Repeat.ONE, "other.app")
        // One with its own memory, as a test's, knows nothing of it.
        playback.repeat(song, Repeat.ONE, "com.spotify.music")
        assertEquals(
            told("com.spotify.music", Repeat.ONE, Repeat.OFF, Repeat.OFF) + told("other.app", Repeat.ONE) + told("com.spotify.music", Repeat.ONE),
            modes.toldRepeat
        )
    }

    @Test
    fun anAppsOwnRepeatButtonIsPressedForTheSongWithNothingWatched() {
        val music = music(MusicService.YOUTUBE_MUSIC.packageName)
        shadowOf(music).setPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT)
                .addCustomAction(PlaybackState.CustomAction.Builder("loop_mode_action", "Repeat all", 1).build()).build()
        )
        playback.repeat(song, Repeat.ONE)
        music.says(PlaybackState.STATE_ERROR)
        assertTrue(modes.toldRepeat.isEmpty())
    }

    @Test
    @Config(shadows = [FixtureResourceNames.Packages::class])
    fun whetherASongIsLikedIsToldByHowItsAppDrawsTheLikeInAnyLanguage() {
        allow()
        // As YouTube Music and TIDAL name their drawings.
        val drawings = mapOf(
            R.drawable.ic_thumb_up to "yt_fill_experimental_thumb_up_vd_theme_24",
            R.drawable.ic_heart to "yt_outline_experimental_thumb_up_vd_theme_24",
            R.drawable.ic_bookmark_added to "ic_favorite_filled", R.drawable.ic_bookmark to "ic_favorite",
            R.drawable.ic_playlist_add to "thumb_up_selected"
        )
        val drawn = MediaSessionPlayback(app, now = { NOW }, modes = modes, drawingName = { _, id -> drawings[id] })
        val music = player(FixtureResourceNames.MUSIC_PACKAGE, "Fixture", "Blinding Lights", "The Weeknd", album = "After Hours")
        fun liked(action: String, icon: Int): Boolean? {
            shadowOf(music).setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT)
                    .addCustomAction(PlaybackState.CustomAction.Builder(action, "Gefällt mir", icon).build()).build()
            )
            var seen: Following? = null
            val watching = CoroutineScope(Dispatchers.Unconfined).launch { drawn.follow(song).collect { seen = it } }
            shadowOf(Looper.getMainLooper()).idle()
            watching.cancel()
            return seen?.like?.liked
        }
        shadowOf(sessions).addController(music)
        assertEquals(true, liked("thumbs_up_action", R.drawable.ic_thumb_up))
        assertEquals(false, liked("thumbs_up_action", R.drawable.ic_heart))
        assertEquals(true, liked("com.aspiro.tidal.player.action.TOGGLE_FAVORITE", R.drawable.ic_bookmark_added))
        assertEquals(false, liked("com.aspiro.tidal.player.action.TOGGLE_FAVORITE", R.drawable.ic_bookmark))
        // A drawing it can't read, or none it can find, says nothing, so the like is never pressed blind.
        assertNull(liked("waze.thumbUp", R.drawable.ic_playlist_add))
        assertNull(liked("waze.thumbUp", R.drawable.ic_shuffle))
        // With a drawing whose name says nothing about the like state, the state is unknown.
        shadowOf(music).setPlaybackState(
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT)
                .addCustomAction(PlaybackState.CustomAction.Builder("thumbs_up_action", "Like", R.drawable.ic_thumb_up).build()).build()
        )
        assertEquals(AppAction("thumbs_up_action", "Like", R.drawable.ic_thumb_up), followed().last()?.like)
    }

    @Test
    @Config(shadows = [FixtureResourceNames::class, FixtureResourceNames.Packages::class])
    fun theDefaultDrawingLookupReadsTheMusicAppsResourceName() {
        allow()
        val fixture = MusicMetadata("Fixture Track", "Fixture Artist")
        val controller = player(FixtureResourceNames.MUSIC_PACKAGE, "Fixture", fixture.title, fixture.artist, album = "Fixture Album")
        shadowOf(controller).setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT)
            .addCustomAction(PlaybackState.CustomAction.Builder("thumbs_up_action", "Fixture favorite", R.drawable.ic_thumb_up).build()).build())
        shadowOf(sessions).addController(controller)
        FixtureResourceNames.Packages.requestedPackages.clear()
        assertEquals(true, followed(fixture).last()?.like?.liked)
        assertEquals(setOf(FixtureResourceNames.MUSIC_PACKAGE), FixtureResourceNames.Packages.requestedPackages.toSet())
    }

    @Test
    @Config(shadows = [AppAsked::class, FixtureResourceNames.Packages::class])
    fun theAppsOwnLikeIsFollowedAsItShowsIt() {
        allow()
        val like = { name: String, icon: Int -> PlaybackState.CustomAction.Builder("thumbs_up_action", name, icon).build() }
        val music = player(FixtureResourceNames.MUSIC_PACKAGE, "Fixture", "Blinding Lights", "The Weeknd", album = "After Hours")
        fun state(vararg actions: PlaybackState.CustomAction) =
            PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, PLAYED_AT).apply { actions.forEach(::addCustomAction) }.build()
        val shuffle = PlaybackState.CustomAction.Builder("shuffle_action", "Shuffle off", R.drawable.ic_shuffle).build()
        shadowOf(music).setPlaybackState(state(shuffle))
        shadowOf(sessions).addController(music)
        val seen = followed()
        // An app's other buttons aren't its like.
        assertNull(checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.like)
        // As the app names and draws it, which changes once it's liked.
        shadowOf(music).executeOnPlaybackStateChanged(state(like("Like", R.drawable.ic_thumb_up)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AppAction("thumbs_up_action", "Like", R.drawable.ic_thumb_up), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.like)
        shadowOf(music).executeOnPlaybackStateChanged(state(like("Remove like", R.drawable.ic_heart)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AppAction("thumbs_up_action", "Remove like", R.drawable.ic_heart), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.like)
        // TIDAL's and Amazon Music's are theirs.
        shadowOf(music).executeOnPlaybackStateChanged(state(PlaybackState.CustomAction.Builder("com.aspiro.tidal.player.action.TOGGLE_FAVORITE", "Add to My Collection", R.drawable.ic_bookmark).build()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Add to My Collection", checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.like?.name)
        shadowOf(music).executeOnPlaybackStateChanged(state(PlaybackState.CustomAction.Builder("waze.thumbUp", "Thumbs up on", R.drawable.ic_playlist_add).build()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Thumbs up on", checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.like?.name)

        // Spotify's is one of two, the second once the song's in the user's collection.
        shadowOf(music).executeOnPlaybackStateChanged(state(PlaybackState.CustomAction.Builder("ADD_TO", "Add to collection", R.drawable.ic_bookmark).build()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AppAction("ADD_TO", "Add to collection", R.drawable.ic_bookmark, liked = false), seen.last()?.like)
        shadowOf(music).executeOnPlaybackStateChanged(state(PlaybackState.CustomAction.Builder("CHECK_FILL", "Remove from collection", R.drawable.ic_bookmark_added).build()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AppAction("CHECK_FILL", "Remove from collection", R.drawable.ic_bookmark_added, liked = true), seen.last()?.like)

        // The like it shows now is the one pressed.
        shadowOf(music).setPlaybackState(state(shuffle, like("Like", R.drawable.ic_thumb_up)))
        playback.like(song)
        assertEquals(listOf("sendCustomAction thumbs_up_action"), asked())
        // With none, or no app playing it, nothing is pressed, and no other button is.
        shadowOf(music).setPlaybackState(state(shuffle))
        playback.like(song)
        shadowOf(music).setPlaybackState(state())
        playback.like(song)
        playback.like(MusicMetadata("Other", "Band"))
        assertEquals(emptyList<String>(), asked())
    }

    @Test
    fun whatTheAppPlaysNextIsFollowedAndPlayedAtOnce() {
        allow()
        val music = player(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours")
        val at = { id: Long, state: Int -> PlaybackState.Builder().setState(state, 1_000, 1f, PLAYED_AT).setActiveQueueItemId(id).build() }
        shadowOf(music).setPlaybackState(at(2, PlaybackState.STATE_PLAYING))
        shadowOf(sessions).addController(music)
        val seen = followed()
        // No queue, nothing next.
        assertEquals(emptyList<Queued>(), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.upNext)
        val item = { id: Long, title: String, artist: String?, icon: String? ->
            MediaSession.QueueItem(
                MediaDescription.Builder().setMediaId("$id").setTitle(title).apply { if (artist != null) setSubtitle(artist) }.setIconUri(icon?.let(android.net.Uri::parse)).build(),
                id
            )
        }
        queues[music.packageName] = listOf(
            item(1, "Before", "Band", null),
            item(2, "Blinding Lights", "The Weeknd", null),
            item(3, "Save Your Tears", "The Weeknd", "https://yt3.googleusercontent.com/cover=w60-h60-l90-rj"),
            item(4, "Untitled", null, "content://covers/4")
        )
        // Seen as the app's queue changes, each with its cover, as big as it's shown when the app sizes it.
        shadowOf(music).getCallbacks().forEach { it.onQueueChanged(null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf(Queued("Save Your Tears", "The Weeknd", 3, "https://yt3.googleusercontent.com/cover=w180-h180-l90-rj"), Queued("Untitled", "", 4, "content://covers/4")),
            checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.upNext
        )
        // First in its queue, all the rest is next.
        shadowOf(music).executeOnPlaybackStateChanged(at(1, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(3L, 4L), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.upNext.drop(1).map { it.id })
        assertEquals("Blinding Lights", checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.upNext.first().title)
        // Not saying where in it it is, there's no telling what's next.
        shadowOf(music).executeOnPlaybackStateChanged(at(9, PlaybackState.STATE_PLAYING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Queued>(), checkNotNull(seen.last()) { "Expected seen.last() to be non-null" }.upNext)

        // Robolectric doesn't pass what's asked on to the app, so this only checks asking is safe, playing or paused; the phone shows the rest.
        playback.playQueued(song, 3)
        shadowOf(music).setPlaybackState(at(2, PlaybackState.STATE_PAUSED))
        playback.playQueued(song, 3)
        playback.playQueued(MusicMetadata("Other", "Band"), 3)
    }

    /**
     * What an app is asked, which Robolectric doesn't pass on to it: every call on its transport controls, in
     * order, with what it was asked. A test that needs them says `@Config(shadows = [AppAsked::class])`.
     */
    @Implements(MediaController.TransportControls::class)
    class AppAsked {
        @Implementation
        fun seekTo(pos: Long) {
            calls += "seekTo $pos"
        }

        @Implementation
        fun play() {
            calls += "play"
        }

        @Implementation
        fun pause() {
            calls += "pause"
        }

        @Implementation
        fun skipToNext() {
            calls += "skipToNext"
        }

        @Implementation
        fun skipToPrevious() {
            calls += "skipToPrevious"
        }

        @Implementation
        fun skipToQueueItem(id: Long) {
            calls += "skipToQueueItem $id"
        }

        @Implementation
        fun sendCustomAction(action: PlaybackState.CustomAction, args: android.os.Bundle?) {
            calls += "sendCustomAction ${action.action}"
        }

        @Implementation
        fun playFromUri(uri: android.net.Uri?, extras: android.os.Bundle?) {
            calls += "playFromUri $uri"
        }

        @Implementation
        fun playFromMediaId(id: String?, extras: android.os.Bundle?) {
            calls += "playFromMediaId $id"
        }

        @Implementation
        fun playFromSearch(query: String?, extras: android.os.Bundle?) {
            val of = { key: String -> extras?.getString(key) }
            calls += "playFromSearch $query | ${of(android.provider.MediaStore.EXTRA_MEDIA_TITLE)} | ${of(android.provider.MediaStore.EXTRA_MEDIA_ARTIST)} | ${of(android.provider.MediaStore.EXTRA_MEDIA_FOCUS)}"
        }

        companion object {
            val calls = mutableListOf<String>()
        }
    }

    /** What the apps were asked since last looked, in order. */
    private fun asked() = AppAsked.calls.toList().also { AppAsked.calls.clear() }

    @Test
    @Config(shadows = [AppAsked::class])
    fun tidalPlaysTheLinkedRecordingAndSearchesOnlyWithoutATidalTrack() = runBlocking {
        allow()
        val tidal = MusicService.TIDAL.packageName
        shadowOf(sessions).addController(player(tidal, "TIDAL", "Other", "Band"))
        val live = MusicMetadata("Thunderstruck (Live - 1991)", "AC/DC")
        assertTrue(playback.playSong(live, tidal, "https://tidal.com/browse/track/35986331"))
        assertEquals(listOf("playFromMediaId TRACK::35986331"), asked())
        for (link in listOf(null, "https://www.deezer.com/track/92720126", "https://tidal.com/album/123", "https://tidal.com/track/bad", "https://tidal.com/track/0")) {
            assertTrue(playback.playSong(live, tidal, link))
            assertTrue(asked().single().startsWith("playFromSearch "))
        }
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppIsAskedForASongByTheNameItsStoreKnowsIt() = runBlocking {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Other", "Band"))
        // Searched as a video calls it, Qobuz lists only tributes (Issue #673).
        assertTrue(playback.playSong(MusicMetadata("Despacito ft. Daddy Yankee", "Luis Fonsi"), "com.spotify.music"))
        assertEquals(listOf("playFromSearch Despacito Luis Fonsi | Despacito ft. Daddy Yankee | Luis Fonsi | vnd.android.cursor.item/audio"), asked())
    }

    @Test
    fun aSongIsAskedForByNameFromTheAppItWasIn() = runBlocking {
        // Without access, or with no music app to ask, there's no one to ask.
        assertFalse(playback.playSong(song, "com.spotify.music"))
        allow()
        assertFalse(playback.playSong(song, "com.spotify.music"))
        // Crosstune's own session isn't asked.
        shadowOf(sessions).addController(player(app.packageName, "Crosstune", "Other", "Band"))
        assertFalse(playback.playSong(song, null))
        // The app it was in is asked; without it, the one that played last. Robolectric doesn't pass
        // what's asked on to the app, so this only checks asking is safe; the phone shows the rest.
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Other", "Band", at = PLAYED_AT - 1))
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Other", "Band"))
        assertTrue(playback.playSong(song, "com.spotify.music"))
        assertTrue(playback.playSong(song, "com.example.gone"))
        assertTrue(playback.playSong(song, null))
        // YouTube Music is given the song's link there; another app, asked by name, has no use for one.
        assertTrue(playback.playSong(song, "com.google.android.apps.youtube.music", "https://music.youtube.com/watch?v=other000000"))
        assertTrue(playback.playSong(song, "com.spotify.music", "https://music.youtube.com/watch?v=other000000"))
    }

    @Test
    @Config(shadows = [AskThrows::class])
    fun aPlayingAppThatThrowsDidNotStartTheSong() = runBlocking {
        allow()
        val tidal = MusicService.TIDAL.packageName
        val playing = player(tidal, "TIDAL", "Other", "Band")
        shadowOf(sessions).addController(playing)
        // A rejected command needs no further callback, even when the old song keeps playing.
        val direct = async(start = CoroutineStart.UNDISPATCHED) { playback.playSong(song, tidal, mustStart = true) }
        assertTrue(direct.isCompleted)
        assertFalse(direct.await())
        val source = toldInTurn()
        val sent = async(Dispatchers.Unconfined) { source.playSong(song, tidal, "https://tidal.com/browse/track/35986331", mustStart = true) }
        assertFalse(sent.isCompleted)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isCompleted)
        assertFalse(sent.await())
        assertFalse(source.playsOnlyInFront(tidal))
        assertTrue(shadowOf(playing).getCallbacks().isEmpty())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aSongCancelledBeforeItsTurnIsNeverAskedFor() = runBlocking {
        allow()
        val playing = player("com.spotify.music", "Spotify", "Other", "Band")
        shadowOf(sessions).addController(playing)
        val source = toldInTurn()
        val sent = async(start = CoroutineStart.UNDISPATCHED) { source.playSong(song, playing.packageName, mustStart = true) }
        sent.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        sent.join()
        assertEquals(emptyList<String>(), asked())
        assertTrue(sent.isCancelled)
        assertTrue(shadowOf(playing).getCallbacks().isEmpty())
    }

    @Test
    @Config(shadows = [AskThrows::class])
    fun anAppThatThrowsWhenAskedIsNotTakenToPlay() = runBlocking {
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Other", "Band", state = PlaybackState.STATE_PAUSED))
        // The command itself failed, even when the caller doesn't need to wait for playback to start.
        assertFalse(playback.playSong(song, "com.spotify.music"))
        assertFalse(playback.playSong(song, "com.spotify.music", mustStart = true))
        // An ask that throws before scheduling is not taken to have succeeded even when it need not start.
        val broken = MediaSessionPlayback(app, now = { NOW }, waker = { null }, startMs = 200, playsOnMs = 200, modes = object : AppModes by modes {
            override fun afterTold(act: () -> Unit): Unit = throw IllegalStateException("The app is gone")
        })
        assertFalse(broken.playSong(song, "com.spotify.music"))
        assertFalse(broken.playSong(song, "com.spotify.music", mustStart = true))
    }

    /** An app's controls that throw at a search, as asking it for a song by name does. */
    @Implements(MediaController.TransportControls::class)
    class AskThrows {
        @Implementation
        fun playFromMediaId(id: String?, extras: android.os.Bundle?): Unit = throw IllegalStateException("The app is gone")

        @Implementation
        fun playFromSearch(query: String?, extras: android.os.Bundle?): Unit = throw IllegalStateException("The app is gone")
    }

    @Test
    fun withNoAppToAskTheOneThatPlayedLastIsAskedWhereverItIsListed() = runBlocking {
        allow()
        // The one that played last plays still, so it's started at once; one paused since earlier would never start.
        val last = { player("com.spotify.music", "Spotify", "Other", "Band", at = PLAYED_AT) }
        val earlier = { player("com.example.player", "Player", "Other", "Band", state = PlaybackState.STATE_PAUSED, at = PLAYED_AT - 1) }
        for (listed in listOf(listOf(earlier, last), listOf(last, earlier))) {
            shadowOf(sessions).clearControllers()
            listed.forEach { shadowOf(sessions).addController(it()) }
            assertTrue(playback.playSong(song, null, mustStart = true))
        }
    }

    @Test
    fun aBufferingQueueIsNotAPause() = runBlocking {
        allow()
        val tidal = MusicService.TIDAL.packageName
        val controller = player(tidal, "TIDAL", "Radio", "Band", state = PlaybackState.STATE_BUFFERING)
        shadowOf(sessions).addController(controller)
        assertFalse(checkNotNull(playback.plays(tidal).first()).paused)
        shadowOf(controller).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 0f, PLAYED_AT).build())
        assertTrue(checkNotNull(playback.plays(tidal).first()).paused)
    }

    @Test
    @Config(shadows = [QueueShown::class])
    fun theQueueIsTheOneTheAppsSessionShows() = runBlocking {
        allow()
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val youTubeMusic = player(music, "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours")
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).setActiveQueueItemId(108).build())
        shadowOf(sessions).addController(youTubeMusic)
        QueueShown.queue = listOf(155L, 108L).map { MediaSession.QueueItem(MediaDescription.Builder().setMediaId("TRACK::$it").build(), it) }
        assertEquals(155L, MediaSessionPlayback(app).plays(music).first()?.previousId)
    }

    /** An app's queue, as its session shows it, which Robolectric's sessions never do. */
    @Implements(MediaController::class)
    class QueueShown : ShadowMediaController() {
        @Implementation
        fun getQueue(): List<MediaSession.QueueItem>? = queue

        companion object {
            var queue: List<MediaSession.QueueItem>? = null
        }
    }

    @Test
    fun whatAnAppPlaysIsFollowedWithItsPlaceInItsQueue() {
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val seen = mutableListOf<AppPlays?>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { playback.plays(music).collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        // Without access, nothing.
        assertEquals(listOf<AppPlays?>(null), seen)
        allow()
        val youTubeMusic = player(music, "YouTube Music", "Blinding Lights", "The Weeknd", album = "After Hours")
        val queued = { state: Int, id: Long -> PlaybackState.Builder().setState(state, 0, 1f, PLAYED_AT).setActiveQueueItemId(id).build() }
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_PLAYING, 107))
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Other", "Band", album = "Album"))
        shadowOf(sessions).addController(youTubeMusic)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Blinding Lights" to 107L, seen.last()?.let { it.song.title to it.queueId })
        assertEquals(true, seen.last()?.playing)
        // Paused it still plays it, though not now; stopped, it plays nothing.
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_PAUSED, 108))
        assertEquals(108L to false, runBlocking { playback.plays(music).first() }?.let { it.queueId to it.playing })
        // Loading, not yet.
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_BUFFERING, 108))
        assertEquals(false, runBlocking { playback.plays(music).first() }?.playing)
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_STOPPED, 108))
        assertNull(runBlocking { playback.plays(music).first() })
        // What's before it in the queue, by its number; none for the first, or a song not in it.
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_PLAYING, 108))
        val item = { id: Long -> MediaSession.QueueItem(MediaDescription.Builder().setMediaId("TRACK::$id").build(), id) }
        queues[music] = listOf(item(155), item(108), item(143))
        // Seen again as the queue changes, as TIDAL puts a song there after it starts playing it.
        shadowOf(youTubeMusic).getCallbacks().forEach { it.onQueueChanged(queues[music]) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(155L, seen.last()?.previousId)
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_PLAYING, 155))
        assertNull(runBlocking { playback.plays(music).first() }?.previousId)
        shadowOf(youTubeMusic).setPlaybackState(queued(PlaybackState.STATE_PLAYING, 9))
        assertNull(runBlocking { playback.plays(music).first() }?.previousId)
        // An app with no queue gives no place in it.
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).build())
        assertNull(runBlocking { playback.plays(music).first() }?.queueId)
        // Each app's is its own.
        assertEquals("Other", runBlocking { playback.plays("com.spotify.music").first() }?.song?.title)
        assertNull(runBlocking { playback.plays("com.example.gone").first() })
        // Stopped or paused at its song's end, it played it through, as YouTube stops after a list's last song, a little past it.
        val youTube = MusicService.YOUTUBE.packageName
        // Named as YouTube names a song, with no album, as any video: not one that says it's music, but what it was asked to play.
        val atEnd = player(youTube, "YouTube", "Self Control", "Laura Branigan", PlaybackState.STATE_STOPPED, position = 246_479, duration = 246_000)
        shadowOf(sessions).addController(atEnd)
        val ended = { state: Int, position: Long ->
            shadowOf(atEnd).setPlaybackState(PlaybackState.Builder().setState(state, position, 1f, PLAYED_AT).build())
            runBlocking { playback.plays(youTube).first() }?.ended
        }
        assertEquals(AppPlays(MusicMetadata("Self Control", "Laura Branigan"), null, ended = true, playing = false),
            runBlocking { playback.plays(youTube).first() }?.copy(session = null))
        assertEquals(true, ended(PlaybackState.STATE_PAUSED, 244_000))
        // Short of it, paused it's still playing it, and stopped it plays nothing.
        assertEquals(false, ended(PlaybackState.STATE_PAUSED, 243_999))
        assertNull(ended(PlaybackState.STATE_STOPPED, 243_999))
        assertEquals(false, ended(PlaybackState.STATE_PLAYING, 246_000))
        assertNull(ended(PlaybackState.STATE_ERROR, 246_000))
        // A video that says it's music is named as its song.
        shadowOf(atEnd).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Laura Branigan - Self Control (Official Video)").putString(MediaMetadata.METADATA_KEY_ARTIST, "LauraBraniganVEVO").build())
        assertEquals(false, ended(PlaybackState.STATE_PLAYING, 0))
        assertEquals("Self Control", runBlocking { playback.plays(youTube).first() }?.song?.title)
        // Nothing named, or saying nothing of how it plays, nothing to follow.
        shadowOf(atEnd).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, " ").putString(MediaMetadata.METADATA_KEY_ARTIST, "Laura Branigan").build())
        assertNull(ended(PlaybackState.STATE_PLAYING, 0))
        shadowOf(atEnd).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Self Control").putString(MediaMetadata.METADATA_KEY_ARTIST, "Laura Branigan").putLong(MediaMetadata.METADATA_KEY_DURATION, 246_000).build())
        shadowOf(atEnd).setPlaybackState(null)
        assertNull(runBlocking { playback.plays(youTube).first() })
    }

    @Test
    fun theSessionThatNamedThePlayingSongIsStillIdentifiableAfterItPauses() {
        allow()
        sounding()
        val appPackage = MusicService.YOUTUBE_MUSIC.packageName
        val original = player(appPackage, "YouTube Music", song.title, song.artist)
        shadowOf(sessions).addController(original)
        val heard = checkNotNull(playback.nowPlaying())
        val session = checkNotNull(heard.session)
        val paused = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 42_000, 0f).build()
        shadowOf(original).setPlaybackState(paused)
        assertNull(playback.nowPlaying())
        assertEquals(session, runBlocking { playback.plays(appPackage).first() }?.session)

        shadowOf(sessions).clearControllers()
        shadowOf(sessions).addController(player(appPackage, "YouTube Music", song.title, song.artist, state = PlaybackState.STATE_PAUSED))
        val replacement = checkNotNull(runBlocking { playback.plays(appPackage).first() })
        assertEquals(heard.metadata.title, replacement.song.title)
        assertNotEquals(session, replacement.session)
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aListIsAskedOfTheAppOrTheAppWokenForIt() = runBlocking {
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val list = "https://music.youtube.com/watch?v=first000000&list=TLGG"
        // Nothing running, and nothing to wake.
        assertFalse(playback.playList(music, list))
        assertEquals(MusicService.YOUTUBE_MUSIC.packageNames, woken.single())
        // Woken, it's asked.
        assertEquals(emptyList<String>(), asked())
        wakes = player(music, "YouTube Music", "Other", "Band")
        assertTrue(playback.playList(music, list))
        // The list's own link, as a list is only played by its link.
        assertEquals(listOf("playFromUri $list"), asked())
        // Running, it's asked as it is.
        woken.clear()
        allow()
        shadowOf(sessions).addController(player(music, "YouTube Music", "Other", "Band"))
        assertTrue(playback.playList(music, list))
        assertEquals(listOf("playFromUri $list"), asked())
        assertTrue(woken.isEmpty())
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun aPlaylistUsesAPatchedAppOnlyWhenTheOfficialAppIsMissing() = runBlocking {
        val official = MusicService.YOUTUBE_MUSIC.packageName
        val patched = "app.morphe.android.apps.youtube.music"
        val link = "https://music.youtube.com/watch?v=fake0000000&list=fake-list"
        allow()
        shadowOf(sessions).addController(player(patched, "Patched Player", "Fake Song", "Fake Artist"))
        assertTrue(playback.playList(official, link))
        assertEquals(listOf("playFromUri $link"), asked())
        assertTrue(woken.isEmpty())
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = official })
        assertFalse(playback.playList(official, link))
        assertTrue(asked().isEmpty())
        assertEquals(listOf(MusicService.YOUTUBE_MUSIC.packageNames), woken)
    }

    @Test
    fun anAppAskedToStartIsTakenToPlayOnlyOnceItSaysSo() = runBlocking {
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val link = "https://music.youtube.com/watch?v=other000000"
        allow()
        val youTubeMusic = player(music, "YouTube Music", "Other", "Band", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(youTubeMusic)
        val says = { state: Int -> shadowOf(youTubeMusic).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(state, 0, 1f, PLAYED_AT).build()); shadowOf(Looper.getMainLooper()).idle() }
        // Each failing way is seen by a Crosstune that hasn't learned yet that the app only plays in front.
        val fresh = { MediaSessionPlayback(app, now = { NOW }, waker = { woken += it; wakes }, startMs = 200, modes = modes, queueOf = { queues[it.packageName] }, clockLog = PracticeClockLog(true)) }
        val asks = { by: MediaSessionPlayback -> CoroutineScope(Dispatchers.Unconfined).async { by.playSong(song, music, link, mustStart = true) } }
        // Playing it, it did.
        val plays = asks(playback)
        says(PlaybackState.STATE_PLAYING)
        assertTrue(plays.await())
        // Failing to, as YouTube Music does in the background without Premium, it can't, however soon it says so.
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 1f, PLAYED_AT).build())
        val fails = asks(playback)
        says(PlaybackState.STATE_ERROR)
        assertTrue(fails.isCompleted)
        assertFalse(fails.await())
        // Known to play only in front now, it isn't asked from behind again, nor waited on.
        val known = asks(playback)
        assertTrue(known.isCompleted)
        assertFalse(known.await())
        // Saying nothing, or only that it's loading, it hasn't started in time.
        assertFalse(asks(fresh()).await())
        val loading = asks(fresh())
        says(PlaybackState.STATE_BUFFERING)
        assertFalse(loading.await())
        // With no state at all, it hasn't started either.
        shadowOf(youTubeMusic).setPlaybackState(null)
        assertFalse(asks(fresh()).await())
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 1f, PLAYED_AT).build())
        // Already playing, as after another song or in front, it goes on to this one; not asked to start, it's only asked.
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, PLAYED_AT).build())
        assertTrue(playback.playSong(song, music, link, mustStart = true))
        shadowOf(youTubeMusic).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 1f, PLAYED_AT).build())
        assertTrue(playback.playSong(song, music, link))
        // Nothing keeps listening to it once it has answered.
        assertTrue(shadowOf(youTubeMusic).getCallbacks().isEmpty())
        // A list is the same.
        val lists = fresh()
        val list = CoroutineScope(Dispatchers.Unconfined).async { lists.playList(music, link, mustStart = true) }
        says(PlaybackState.STATE_ERROR)
        assertFalse(list.await())
        val played = CoroutineScope(Dispatchers.Unconfined).async { fresh().playList(music, link, mustStart = true) }
        says(PlaybackState.STATE_PLAYING)
        assertTrue(played.await())
        // It wouldn't play in the background, so opened on the song, it's left in front, where it plays: behind Crosstune it'd stop.
        assertTrue(playback.playsOnlyInFront(music))
        assertTrue(playback.openSong(music, link))
        assertEquals(music, shadowOf(app).nextStartedActivity.`package`)
        playback.comesBack()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun aBuildSeenToPlayOnlyInFrontStandsInForTheAppItsBuiltFrom() = runBlocking {
        val official = MusicService.YOUTUBE_MUSIC.packageName
        val morphe = "app.morphe.android.apps.youtube.music"
        allow()
        val build = player(morphe, "YT Music Morphe", "Other", "Band", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(build)
        val fails = CoroutineScope(Dispatchers.Unconfined).async { playback.playSong(song, morphe, "https://music.youtube.com/watch?v=other000000", mustStart = true) }
        shadowOf(build).executeOnPlaybackStateChanged(PlaybackState.Builder().setState(PlaybackState.STATE_ERROR, 0, 1f, PLAYED_AT).build())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(fails.await())
        // YouTube Music asked for while only the build is installed is the build; installed, it's an app of its own, not seen yet.
        assertTrue(playback.playsOnlyInFront(official))
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = official })
        assertFalse(playback.playsOnlyInFront(official))
    }

    @Test
    @Config(shadows = [AppAsked::class])
    fun anAppNotRunningIsWokenInTheBackgroundToBeAsked() = runBlocking {
        val youTubeMusic = MusicService.YOUTUBE_MUSIC.packageName
        val link = "https://music.youtube.com/watch?v=other000000"
        val byName = "playFromSearch Blinding Lights The Weeknd | Blinding Lights | The Weeknd | vnd.android.cursor.item/audio"
        // Even without access, as itself or a build patched from it, whichever is installed.
        wakes = player(youTubeMusic, "YouTube Music", "Other", "Band")
        assertTrue(playback.playSong(song, youTubeMusic, link))
        assertEquals(MusicService.YOUTUBE_MUSIC.packageNames, woken.single())
        // YouTube Music says it plays what's asked for by name, but doesn't: it's given the song's link.
        assertEquals(listOf("playFromUri $link"), asked())
        assertTrue(playback.playSong(song, "com.example.player"))
        assertEquals(listOf("com.example.player"), woken.last())
        // With no link to give, it's asked by name, as YouTube Music is too.
        assertEquals(listOf(byName), asked())
        assertTrue(playback.playSong(song, youTubeMusic))
        assertEquals(listOf(byName), asked())
        // It can't be: with the song's link there, no other app is asked; without, the one that played last.
        wakes = null
        allow()
        shadowOf(sessions).addController(player("com.spotify.music", "Spotify", "Other", "Band"))
        assertFalse(playback.playSong(song, youTubeMusic, link))
        assertEquals(emptyList<String>(), asked())
        assertTrue(playback.playSong(song, youTubeMusic))
        assertEquals(listOf(byName), asked())
        // For a practice card, which follows the app it names alone, no other is asked for it; with none named, the one that played last still is.
        assertFalse(playback.playSong(song, youTubeMusic, orLastPlayed = false))
        assertEquals(emptyList<String>(), asked())
        assertTrue(playback.playSong(song, null, orLastPlayed = false))
        assertEquals(listOf(byName), asked())
        // An app running isn't woken; with no app given, none is.
        woken.clear()
        // Another app than YouTube Music has no use for the link, so it's asked by name.
        assertTrue(playback.playSong(song, "com.spotify.music", link))
        assertEquals(listOf(byName), asked())
        assertTrue(playback.playSong(song, null))
        assertEquals(listOf(byName), asked())
        assertTrue(woken.isEmpty())
    }

    @Test
    fun aBuildChosenByNameIsAskedAndOpenedAsThatBuildAlone() {
        val morphe = "app.morphe.android.apps.youtube.music"
        val revanced = "app.revanced.android.apps.youtube.music"
        val official = MusicService.YOUTUBE_MUSIC.packageName
        val link = "https://music.youtube.com/watch?v=other000000"
        // The official app and another build have a session too, which the chosen one is not.
        wakes = player(morphe, "YT Music Morphe", "Other", "Band", state = PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(player(official, "YouTube Music", "Other", "Band"))
        shadowOf(sessions).addController(player(revanced, "YT Music", "Other", "Band"))
        allow()
        assertTrue(runBlocking { playback.playSong(song, morphe, link) })
        assertEquals(listOf(morphe), woken.single())
        val installed = { packageName: String -> packageName == official }
        assertTrue(sameApp(morphe, morphe, installed))
        assertFalse(sameApp(morphe, official, installed))
        assertFalse(sameApp(morphe, revanced, installed))
        // Installed, the official app is only itself; without it, a build stands in for it.
        assertFalse(sameApp(official, morphe, installed))
        assertTrue(sameApp(official, morphe) { false })
        assertFalse(sameApp(null, morphe) { false })
        // Opened in it, though the official app would take the link too.
        shadowOf(app).checkActivities(true)
        for (opener in listOf(official, morphe)) {
            val opens = ComponentName(opener, "$opener.UrlActivity")
            shadowOf(app.packageManager).addActivityIfNotPresent(opens)
            shadowOf(app.packageManager).addIntentFilterForActivity(
                opens, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https") }
            )
        }
        assertTrue(playback.openSong(morphe, link))
        assertEquals(morphe, shadowOf(app).nextStartedActivity.`package`)
        assertEquals(listOf(morphe to link), MusicService.appLinksIn(morphe, link))
        assertEquals(MusicService.YOUTUBE_MUSIC.appLinks(link), MusicService.appLinksIn(official, link))
        assertEquals(MusicService.YOUTUBE_MUSIC.packageNames, MusicService.appsFor(official))
    }

    @Test
    fun anAppNotRunningIsOpenedOnTheSongAndCrosstuneComesBackOverIt() {
        val youTubeMusic = "com.google.android.apps.youtube.music"
        // Never seen failing to play in the background, it's taken to play there.
        assertFalse(playback.playsOnlyInFront(youTubeMusic))
        // Opened on the song's link, in that app.
        assertTrue(playback.openSong(youTubeMusic, "https://music.youtube.com/watch?v=other000000"))
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, opened.action)
        assertEquals("https://music.youtube.com/watch?v=other000000", opened.dataString)
        assertEquals(youTubeMusic, opened.`package`)
        // Then Crosstune's brought back over it, as it was.
        playback.comesBack()
        val back = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, back.component?.className)
        assertTrue(back.flags and android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
    }

    /** The session number a station carries is checked on its own; these compare what else it says. */
    private fun Unnamed?.sessionless() = this?.copy(session = null)

    private fun WhatPlays?.sessionless() = if (this is WhatPlays.Nameless) WhatPlays.Nameless(playing.copy(session = null)) else this

    private companion object {
        /** Where an app marks an ad, 1 for one, as AndroidX's media library has it. */
        const val ADVERTISEMENT = "android.media.metadata.ADVERTISEMENT"
        /** What free Spotify lets be done while it plays a song: play, pause, stop and skip, but no seek or going back. */
        const val SPOTIFY_FREE_ACTIONS = 404_131L
        /** And while it plays an ad: pause, play or stop it, and no skip. */
        const val SPOTIFY_AD_ACTIONS = 141_827L
        const val NOW = 500_000L
        const val PLAYED_AT = 400_000L
        // The support library's words for what an app may be told, as SessionModes reads them.
        const val SET_REPEAT_MODE = 1L shl 18
        const val SET_SHUFFLE_MODE = 1L shl 21
        /** An app that says it can be told to shuffle and repeat. */
        const val MODES = SET_REPEAT_MODE or SET_SHUFFLE_MODE

        /** What YouTube said it can do, recorded on a Samsung: under an ad before a video, all but move in it. */
        const val YOUTUBE_AD = 8_359L
        const val YOUTUBE_VIDEO = YOUTUBE_AD or PlaybackState.ACTION_SEEK_TO
    }
}

/**
 * What the app named, once it's checked that the song says which app played it, as [Heard.Song.app] does: Recent knows the
 * app from the song alone. The rest is compared as the app named it.
 */
private val Heard.Song.named: MusicMetadata
    get() = metadata.also { assertEquals("the app on ${it.title}", app, it.playedBy) }.copy(playedBy = null)

/** An app's player, as Media3 shows it once connected. */
private class OwnPlayer(shuffles: Boolean, private val asItReleases: (OwnPlayer) -> Unit = {}) : SimpleBasePlayer(Looper.getMainLooper()) {
    var shuffles = shuffles
        set(value) {
            field = value
            invalidateState()
        }

    var repeats = Player.REPEAT_MODE_ALL
        set(value) {
            field = value
            invalidateState()
        }

    /** Whether Crosstune let go of it, as of an app's session gone. */
    var released = false
        private set

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_TIMELINE, Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_RELEASE).build())
        .setPlaylist(listOf(MediaItemData.Builder("song").build()))
        .setShuffleModeEnabled(shuffles).setRepeatMode(repeats).build()

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): com.google.common.util.concurrent.ListenableFuture<*> {
        shuffles = shuffleModeEnabled
        return com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): com.google.common.util.concurrent.ListenableFuture<*> {
        repeats = repeatMode
        return com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }

    override fun handleRelease(): com.google.common.util.concurrent.ListenableFuture<*> {
        asItReleases(this)
        released = true
        return com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }
}

package com.astrovm.crosstune

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationUserState
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.Duration
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

/**
 * The view model on its own, with only the parts a test hands it: what it does when a part is
 * missing, as the ones "nullable so tests need none" are, and the corners the screens never reach.
 */
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private val made = mutableListOf<MainViewModel>()

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        prefs().edit().clear().putBoolean("setup_complete", true).commit()
        File(app.cacheDir, "lookups.json").delete()
    }

    @After
    fun tearDown() {
        made.eachThenThrow { it.onClearedForTest() }
    }

    private fun MainViewModel.onClearedForTest() {
        MainViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(this)
    }

    private fun MainViewModel.learningField(name: String): Any? {
        val learning = MainViewModel::class.java.getDeclaredField("lyricsLearning").apply { isAccessible = true }.get(this)
        return LyricsLearning::class.java.getDeclaredField(name).apply { isAccessible = true }.get(learning)
    }

    private fun MainViewModel.playerSession(): PlayerSession =
        MainViewModel::class.java.getDeclaredField("playerSession").apply { isAccessible = true }.get(this) as PlayerSession

    private fun MainViewModel.playerField(name: String): Any? =
        PlayerSession::class.java.getDeclaredField(name).apply { isAccessible = true }.get(playerSession())

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    /**
     * Runs what's due on the main thread. First it says what state changed, as Compose does each frame in the app:
     * with no screen here, a wait on the state through `snapshotFlow` would otherwise never hear of a change.
     */
    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Lets [ms] pass for what waits on the clock, once what changed is said as in [idle]. */
    private fun pass(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    /** Lets an app's song play on long enough to be taken for it, see [SONG_HELD_MS]. */
    private fun playsOn() = pass(SONG_HELD_MS)

    private fun model(
        playback: PlaybackSource? = null,
        oneTap: OneTapSetup? = null,
        chatGpt: ChatGpt? = null,
        tutor: ChatGptTutor? = null,
        updates: UpdateChecker? = null,
        keptOnDisk: LookupCache? = null,
        sleepTimer: SleepTimer? = null,
        phone: Phone = Phone.OTHER,
        lyricsFinder: LyricsFinder? = null,
        chordFinder: ChordFinder? = null,
        songSearcher: SongSearcher? = null,
        reports: ReportSender? = null,
        listener: SongHearing = SongHearing { Heard.Nothing },
        queueOrder: QueueOrder? = null,
        offline: OfflineSongs? = null,
        heardReadings: HeardReadingStore? = null,
        qobuzNumbers: QobuzNumbers? = null,
        playQueue: PlayQueue? = null,
        lookAhead: Boolean = true,
        reminders: PracticeReminders? = null,
        sungReadings: SungReadings? = null,
        mayCalibrate: () -> Boolean = { false },
        mayCapture: () -> Boolean = { false },
        coverSound: CoverSound? = null,
        systemDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        translator: Translator? = null,
        newLinePlayer: (() -> LinePlayer)? = null,
        lyricsLanguage: LyricsLanguage? = null,
        singing: SingingHearing? = null,
        resolverClient: OkHttpClient? = null,
        matchCache: LookupCache? = null,
        uniDic: UniDic? = null
    ): MainViewModel {
        val client = fake.client()
        return MainViewModel(
            LinkResolver(resolverClient ?: client, Dispatchers.Unconfined),
            ExactMatcher(client, ioDispatcher = Dispatchers.Unconfined, cache = matchCache),
            lyricsFinder = lyricsFinder,
            chordFinder = chordFinder,
            playback = playback,
            preferences = prefs(),
            interception = LinkInterception(app),
            artwork = ArtworkLoader(client, Dispatchers.Unconfined),
            listener = listener,
            systemDispatcher = systemDispatcher,
            translationLanguage = { Translator.languageOf(java.util.Locale.getDefault()) },
            translator = translator,
            chatGpt = chatGpt,
            tutor = tutor,
            oneTap = oneTap,
            updates = updates,
            keptOnDisk = keptOnDisk,
            sleepTimer = sleepTimer,
            phone = phone,
            songSearcher = songSearcher,
            reports = reports,
            queueOrder = queueOrder,
            playQueue = playQueue,
            lookAhead = lookAhead,
            qobuzNumbers = qobuzNumbers,
            offline = offline,
            heardReadings = heardReadings,
            reminders = reminders,
            sungReadings = sungReadings,
            uniDic = uniDic,
            mayCalibrate = mayCalibrate,
            mayCapture = mayCapture,
            coverSound = coverSound,
            newLinePlayer = newLinePlayer,
            lyricsLanguage = lyricsLanguage,
            singing = singing
        ).also { made += it }
    }

    @Test
    fun withNoAppPickedTheOneOfferedIsTheSameBeforeAndAfterAndroidsLookAtLinks() {
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.SPOTIFY.packageName, "Spotify"))
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
        // Android's look at apps and links held, as it is for a while on a phone.
        val held = model(systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        assertFalse(held.uiState.systemStateKnown)
        assertEquals(Destination.Service(MusicService.SPOTIFY), held.uiState.defaultDestination)
        assertFalse(held.uiState.hasDefault)
        val looked = model()
        looked.refreshSystemState()
        idle()
        until("Android said which apps there are") { looked.uiState.systemStateKnown }
        assertEquals(Destination.Service(MusicService.SPOTIFY), looked.uiState.defaultDestination)
        assertFalse(looked.uiState.hasDefault)
    }

    @Test
    fun aSongOpenedOrPlayedWithNoAppPickedMakesItsAppTheOneLinksGoTo() {
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.SPOTIFY.packageName, "Spotify"))
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
        fake.handler = { request -> FakeSpotify.html(request, """{"title":"Dakare Ni Kita Onna","author_name":"Kingo Hamada"}""") }
        fun shown(): MainViewModel = model().also { model ->
            model.refreshSystemState()
            idle()
            model.onUrlChange(ytLink)
            model.resolveTypedInput()
            until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
            assertFalse(model.uiState.hasDefault)
        }
        val ytMusicApp = Destination.Service(MusicService.YOUTUBE_MUSIC)
        val opened = shown()
        opened.openResult(ytMusicApp)
        assertEquals("YOUTUBE_MUSIC", prefs().getString("default_target", null))
        assertEquals(ytMusicApp, opened.uiState.selectedDestination)
        // Opened again with no app named, it's the one picked before.
        opened.openResult()
        assertEquals(ytMusicApp, opened.uiState.selectedDestination)
        // Played, it's the app it plays in, the one offered.
        prefs().edit().remove("default_target").commit()
        shown().playResult()
        assertEquals("SPOTIFY", prefs().getString("default_target", null))
    }

    @Test
    fun refreshingTheOnlyMusicAppDoesNotReplaceAnExistingChoiceOrKeepRefreshing() {
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.SPOTIFY.packageName, "Spotify"))
        prefs().edit().putString("default_target", MusicService.YOUTUBE_MUSIC.name).commit()
        val lookups = ArrayDeque<Runnable>()
        val model = model(systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                lookups.addLast(block)
            }
        })
        model.refreshSystemState()
        repeat(8) {
            lookups.removeFirstOrNull()?.run()
            idle()
        }
        assertTrue("Picking a default must not start a new chain of system lookups", lookups.isEmpty())
        assertTrue(model.uiState.systemStateKnown)
        assertTrue(model.uiState.hasDefault)
        assertEquals(Destination.Service(MusicService.YOUTUBE_MUSIC), model.uiState.defaultDestination)
    }

    @Test
    fun aFreshInstallOpensTheStartingSourcesLinksAndAsksToAllowThemBeforeAndroidAnswers() {
        prefs().edit().putBoolean("setup_complete", false).commit()
        // Android's look at apps and links held, as it is for a while on a phone.
        val model = model(systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        assertFalse(model.uiState.systemStateKnown)
        assertTrue(MusicService.SPOTIFY in model.uiState.intercepted)
        assertTrue(model.uiState.showLinkSettingsHelper)
    }

    @Test
    fun aSourceTurnedOnAsksToAllowItsLinksAndAndroidIsAskedAgainWhatItAllows() {
        val youtube = LinkInterception.HOSTS.getValue(MusicService.YOUTUBE)
        var allowed = true
        FakeDomainVerification.install(app) { if (allowed) youtube.associateWith { DomainVerificationUserState.DOMAIN_STATE_SELECTED } else emptyMap() }
        prefs().edit().putBoolean("link_settings_helper_dismissed", true).commit()
        val model = model()
        model.refreshSystemState()
        until("Android said YouTube's links open here") { model.uiState.unapprovedHosts?.get(MusicService.YOUTUBE)?.isEmpty() == true }
        // Turned off, nothing more is asked of Android.
        model.setIntercepted(MusicService.YOUTUBE, false)
        assertFalse(model.uiState.showLinkSettingsHelper)
        // Android forgot them meanwhile, so turned on again, they're asked for again.
        allowed = false
        model.setIntercepted(MusicService.YOUTUBE, true)
        assertTrue(model.uiState.showLinkSettingsHelper)
        until("Android said YouTube's links don't open here any more") { model.uiState.unapprovedHosts?.get(MusicService.YOUTUBE) == youtube }
    }

    @Test
    fun aFrontendMovedToAnotherSiteForgetsTheLinksRecentKeptForTheOldOneAtOnce() {
        val link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1")
        val kept = PreparedLink("https://music.youtube.com/watch?v=kept", exact = true, matchingEnabled = false)
        val old = PreparedLink("https://yewtu.be/watch?v=kept", exact = true, matchingEnabled = false)
        HistoryStore(prefs()).add(HistoryEntry(link, MusicMetadata("Track", "Band"), mapOf("YOUTUBE_MUSIC" to kept, "frontend:INVIDIOUS" to old)))
        // Android's look at apps and links held, which would read Recent again.
        val model = model(systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        assertTrue(model.setFrontendInstance(Frontend.INVIDIOUS, "https://inv.example.org"))
        assertEquals(mapOf("YOUTUBE_MUSIC" to kept), model.uiState.history.single().destinationLinks)
    }

    @Test
    fun aDefaultChangedWhileAwayFindsTheShownSongWhereItNowGoes() {
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.SPOTIFY.packageName, "Spotify"))
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, "{}")
            else FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987"))
        }
        val model = model()
        model.refreshSystemState()
        idle()
        model.onUrlChange("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8")
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        assertTrue(fake.requestedUrls.none { "music.youtube.com" in it })
        // Another of Crosstune's screens made YouTube Music where songs go.
        prefs().edit().putString("default_target", MusicService.YOUTUBE_MUSIC.name).commit()
        model.refreshSystemState()
        until("looked for the song in YouTube Music") { fake.requestedUrls.any { "music.youtube.com" in it } }
    }

    @Test
    @Config(sdk = [34])
    fun aReminderKeptIsOnTheBellFromTheFirstFrameAndNoneKeptIsOff() {
        assertFalse(model().uiState.reminder.on)
        val reminders = PracticeReminders(app)
        reminders.sessionDone()
        reminders.turn(true)
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val alarms = shadowOf(alarmManager)
        val originallySet = checkNotNull(alarms.peekNextScheduledAlarm()).triggerAtMs
        alarmManager.cancelAll()
        assertNull(alarms.peekNextScheduledAlarm())
        val first = model(reminders = reminders).uiState.reminder
        assertTrue(first.on)
        assertEquals(reminders.state.minute, first.minute)
        assertEquals(originallySet, alarms.peekNextScheduledAlarm()?.triggerAtMs)
    }

    @Test
    fun anotherNameHeardIsTheSameRecordingOnlyWellIntoTheSongAndCloseToWhereItIs() {
        val after = MainViewModel.SAME_RECORDING_AFTER_MS
        val near = MainViewModel.SAME_RECORDING_MS
        // From 30 s in, a hearing up to 10 s either side of where the song shown is counts as it.
        assertTrue(MainViewModel.sameRecordingPlace(after, after + near))
        assertTrue(MainViewModel.sameRecordingPlace(after + near, after))
        assertFalse(MainViewModel.sameRecordingPlace(after, after + near + 1))
        // Earlier than that, it may just as well be the next song, which starts over.
        assertFalse(MainViewModel.sameRecordingPlace(after - 1, after - 1))
    }

    @Test
    fun aLineThatSaysWhichItIsIsHeardAloneFromItsVeryMillisecondButNotOneLater() {
        // Every line too far from the next to hear three, but "Every river finds the sea" has five words no other line shares.
        val lines = listOf(
            LyricLine(0, "Sing to me tonight"), LyricLine(3_000, "Under the yellow moon"), LyricLine(40_000, "Every river finds the sea"),
            LyricLine(60_000, "Hold the morning light"), LyricLine(80_000, "Dancing on the water"), LyricLine(99_000, "Never let it go")
        )
        // Right at its start, it's heard from now.
        assertEquals(0L, MainViewModel.untilSung(lines, here = 40_000, speed = 1f, after = null))
        // A millisecond in, its first words are gone, so it isn't heard alone now.
        assertTrue(MainViewModel.untilSung(lines, here = 40_001, speed = 1f, after = null).let { it == null || it > 0 })
        // Before it, from a second and a half ahead of it, as fast as the song goes by: 1.5 s of the song at double speed.
        assertEquals(750L, MainViewModel.untilSung(lines, here = 37_000, speed = 2f, after = null))
    }

    @Test
    fun aModelWithoutTheOptionalPartsLeavesTheirFeaturesAlone() {
        val model = model()
        model.setUpInOneTap()
        assertFalse(model.uiState.settingUpInOneTap)
        assertFalse(model.fixInOneTap(OneTapFix.LINKS))
        assertFalse(model.uiState.canSetUpInOneTap || model.uiState.oneTapRoot || model.uiState.shizukuStopped)
        assertFalse(model.uiState.canFollowApps || model.uiState.followRestricted)
        var done = 0
        model.signInWithChatGpt { done++ }
        model.cancelChatGptSignIn()
        model.pickChatGptModel("gpt-6")
        model.signOutOfChatGpt()
        idle()
        assertEquals(0, done)
        assertEquals(ChatGptState(), model.uiState.chatGpt)
        assertNull(prefs().getString("chatgpt_model", null))
        // No small player was given, so a card has none to show.
        assertNull(model.linePlayerView())
    }

    @Test
    fun clearingTheScreenReleasesItsPracticePlayer() {
        val picture = android.view.View(app)
        var releases = 0
        var created = 0
        val player = object : LinePlayer {
            override fun view() = picture
            override fun show(videoId: String, startMs: Long, endMs: Long, expectedMs: Long?, play: Boolean, done: (LineEnd) -> Unit) = Unit
            override fun pause() = Unit
            override fun release() { releases++ }
        }
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer {
            model(newLinePlayer = {
                created++
                player
            })
        } }
        val screen = ViewModelProvider.create(store, factory)[MainViewModel::class]
        made.remove(screen)
        try {
            assertSame(picture, screen.linePlayerView())
            assertEquals(1, created)
            assertEquals(0, releases)
        } finally {
            store.clear()
        }
        assertEquals(1, releases)
        assertNull(screen.linePlayerView())
        assertEquals(1, created)
    }

    @Test
    fun withNoLyricsServiceASongKeptOfflineHasNothingToFetchAndIsKept() = runBlocking {
        val kept = OfflineSongs(File(app.cacheDir, "kept-no-lyrics/songs.json"), emptyList(), null, Dispatchers.Unconfined)
        val song = MusicMetadata("Song", "Band")
        kept.keep(song)
        val model = model(offline = kept)
        model.offlineKeeping.unmeteredChanged(true)
        idle()
        assertEquals(listOf(true), model.uiState.keptOffline.map { it.done })
        File(app.cacheDir, "kept-no-lyrics").deleteRecursively()
        Unit
    }

    @Test
    fun keepingTheDisplayedSongOfflinePreservesTheReadingItAlreadyHeard() = runBlocking {
        val dir = File(app.cacheDir, "kept-heard-reading").apply { deleteRecursively() }
        val file = File(dir, "heard.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined, maxEntries = 1)
        val onDisk = cache()
        val store = HeardReadingStore(onDisk)
        val kept = OfflineSongs(File(dir, "songs.json"), listOf(onDisk), null, Dispatchers.Unconfined)
        val lines = listOf("明日の予定")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = "com.spotify")
            playing.value = following(playing = false)
        }
        val model = model(playback = playback, offline = kept, heardReadings = store, lookAhead = false)
        model.viewModelScope.launch { model.watchPlayingNow() }
        until("the song is on the bar") { model.uiState.playingNow != null }
        model.openPlayingNow()
        until("the song card is open") { model.uiState.result != null }
        val shown = checkNotNull(model.uiState.result)
        store.save(shown, lines, fix)
        model.offlineKeeping.keep()
        until("the song is kept offline") { model.uiState.keptOffline.isNotEmpty() }
        val reopened = HeardReadingStore(cache())
        reopened.save(MusicMetadata("Another", "Band"), lines, fix)
        assertEquals(fix, reopened.load(shown, lines))
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun keepingALinkAlsoPinsThePlaybackRecordingThatSuppliedTheReading() = runBlocking {
        val dir = File(app.cacheDir, "kept-linked-reading").apply { deleteRecursively() }
        val file = File(dir, "heard.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined, maxEntries = 1)
        val onDisk = cache()
        val store = HeardReadingStore(onDisk)
        val kept = OfflineSongs(File(dir, "songs.json"), listOf(onDisk), null, Dispatchers.Unconfined)
        val linked = song.copy(url = "https://open.spotify.com/track/6rqhFgbbKwnb9MLmUQDhG6")
        val played = linked.copy(recordingId = "com.spotify.music:the-recording", lengthMs = 60_000)
        val lines = listOf("明日の予定")
        val fix = listOf(HeardReading(0, 0, "明日", "あした", "あす"))
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(linked, null, app = "com.spotify")
            playing.value = following(playing = false)
        }
        val model = model(playback = playback, offline = kept, heardReadings = store, lookAhead = false)
        model.viewModelScope.launch { model.watchPlayingNow() }
        until("the song is on the bar") { model.uiState.playingNow != null }
        model.openPlayingNow()
        until("the linked song card is open") { model.uiState.result?.url == linked.url }
        assertTrue(RecordingKey.of(checkNotNull(model.uiState.result)) != RecordingKey.of(played))
        store.save(played, lines, fix)
        model.offlineKeeping.keep()
        until("the linked song is kept offline") { model.uiState.keptOffline.isNotEmpty() }
        val reopened = HeardReadingStore(cache())
        reopened.save(MusicMetadata("Another", "Band"), lines, fix)
        assertEquals(fix, reopened.load(played, lines))
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun failedChordDownloadIsNotKeptAndRetriesOnTheNextNetwork() = runBlocking {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val dir = File(app.cacheDir, "kept-chord-failure").apply { deleteRecursively() }
        val kept = OfflineSongs(File(dir, "songs.json"), emptyList(), null, Dispatchers.Unconfined)
        kept.keep(MusicMetadata("Hush", "Band", lengthMs = 60_000))
        var down = true
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, timed)
                "www.ultimate-guitar.com" -> if (down) throw java.io.IOException("offline") else FakeSpotify.html(request, "")
                "solr.sscdn.co" -> FakeSpotify.html(request, "({\"response\":{\"docs\":[]}})")
                else -> FakeSpotify.html(request, "")
            }
        }
        val lyrics = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val chords = ChordFinder(fake.inlineClient(), Dispatchers.Unconfined)
        val model = model(offline = kept, lyricsFinder = lyrics, chordFinder = chords)
        model.offlineKeeping.unmeteredChanged(true)
        idle()
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.any { "ultimate-guitar.com" in it })
        assertEquals(listOf(false), model.uiState.keptOffline.map { it.done })
        down = false
        model.offlineKeeping.unmeteredChanged(true)
        idle()
        assertEquals(listOf(true), model.uiState.keptOffline.map { it.done })
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun handoverDuringAFailedOfflineRoundStartsOneMoreRound() = runBlocking {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val dir = File(app.cacheDir, "kept-handover").apply { deleteRecursively() }
        val kept = OfflineSongs(File(dir, "songs.json"), emptyList(), null, Dispatchers.Unconfined)
        kept.keep(MusicMetadata("Hush", "Band", lengthMs = 60_000))
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val first = checkNotNull(connectivity.activeNetwork)
        val second = ReflectionHelpers.callConstructor(Network::class.java, ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 987))
        val free = ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
        val lyrics = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val release = CompletableDeferred<Unit>()
        var pages = 0
        val chords = ChordFinder(fake.inlineClient(), Dispatchers.Unconfined, chordWiki = ChordWikiPages {
            pages++
            if (pages == 1) {
                release.await()
                throw ChordWikiStopped(ChordWikiCheck.AUTOMATIC)
            }
            ""
        }, chordWikiPauseMs = 0)
        val model = model(offline = kept, lyricsFinder = lyrics, chordFinder = chords)
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).unmetered().collect(model.offlineKeeping::unmeteredChanged) }
        val callback = shadowOf(connectivity).networkCallbacks.single()
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 川の道を歩いていく\n[00:10.00] 朝の光に歌っている"}]""")
                "music.163.com" -> FakeSpotify.html(request, """{"result":{}}""")
                "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                else -> FakeSpotify.html(request, "")
            }
        }
        val firstRound = model.offlineKeeping.rounds + 1
        callback.onCapabilitiesChanged(first, free)
        idle()
        assertEquals(1, pages)
        assertEquals(firstRound, model.offlineKeeping.rounds)
        callback.onCapabilitiesChanged(second, free)
        callback.onCapabilitiesChanged(second, free)
        idle()
        assertEquals(firstRound, model.offlineKeeping.rounds)
        release.complete(Unit)
        idle()
        assertEquals(firstRound + 1, model.offlineKeeping.rounds)
        assertEquals(listOf(true), model.uiState.keptOffline.map { it.done })
        watching.cancel()
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun chordWikiChecksLeaveTheSongPendingUntilTheNextNetwork() = runBlocking {
        for (check in listOf(ChordWikiCheck.AUTOMATIC, ChordWikiCheck.INTERACTIVE)) {
            prefs().edit().putBoolean("lyrics_chords", true).commit()
            val dir = File(app.cacheDir, "kept-wiki-$check").apply { deleteRecursively() }
            val kept = OfflineSongs(File(dir, "songs.json"), emptyList(), null, Dispatchers.Unconfined)
            kept.keep(MusicMetadata("Hush", "Band", lengthMs = 60_000))
            var blocked = true
            fake.handler = { request ->
                when (request.url.host) {
                    "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 川の道を歩いていく\n[00:10.00] 朝の光に歌っている"}]""")
                    "music.163.com" -> FakeSpotify.html(request, """{"result":{}}""")
                    "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                    else -> FakeSpotify.html(request, "")
                }
            }
            val lyrics = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
            var pages = 0
            val chords = ChordFinder(fake.inlineClient(), Dispatchers.Unconfined, chordWiki = ChordWikiPages {
                pages++
                if (blocked) throw ChordWikiStopped(check) else ""
            }, chordWikiPauseMs = 0)
            val model = model(offline = kept, lyricsFinder = lyrics, chordFinder = chords)
            model.offlineKeeping.unmeteredChanged(true)
            idle()
            assertTrue("$check: no wiki request", pages > 0)
            assertEquals("$check", listOf(false), model.uiState.keptOffline.map { it.done })
            blocked = false
            model.offlineKeeping.unmeteredChanged(true)
            idle()
            assertEquals("$check", listOf(true), model.uiState.keptOffline.map { it.done })
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFixThatFailsLeavesTheStepToDoByHandAndKeepsTheListOpen() {
        val shell = FakeShell(does = { false })
        val model = model(oneTap = OneTapSetup(app, listOf(shell)))
        assertTrue(model.uiState.canSetUpInOneTap)
        // From the list of fixes, a failed one still comes back to it.
        model.openFixes()
        for ((fix, need) in listOf(OneTapFix.LINKS to Need.Links, OneTapFix.FOLLOW to Need.Follow, OneTapFix.FLOAT to Need.Float)) {
            assertTrue(model.fixInOneTap(fix))
            idle()
            pass(2_000)
            assertEquals(Fixes(list = true, steps = listOf(need), failed = true), model.uiState.fixes)
            assertNull(model.uiState.fixingInOneTap)
        }
        // Closed, it is not listed again by the next failure.
        model.closeFixes()
        assertTrue(model.fixInOneTap(OneTapFix.LINKS))
        idle()
        assertEquals(Fixes(list = false, steps = listOf(Need.Links), failed = true), model.uiState.fixes)
    }

    @Test
    fun aFixAskedWhileOneRunsIsTheSameFixAndRunsOnce() {
        val shell = FakeShell()
        shell.answer = kotlinx.coroutines.CompletableDeferred()
        val model = model(oneTap = OneTapSetup(app, listOf(shell)))
        var then = 0
        assertTrue(model.fixInOneTap(OneTapFix.LINKS) { then++ })
        assertEquals(OneTapFix.LINKS, model.uiState.fixingInOneTap)
        assertTrue(model.fixInOneTap(OneTapFix.LINKS) { then++ })
        shell.answer.complete(Unit)
        idle()
        assertEquals(1, then)
        assertNull(model.uiState.fixingInOneTap)
    }

    @Test
    fun settingUpInOneTapWaitsForAndroidToLetItFollowMusicAppsButNotForever() {
        val shell = FakeShell()
        val playback = FakePlayback()
        val model = model(playback = playback, oneTap = OneTapSetup(app, listOf(shell)))
        model.setUpInOneTap()
        // A second ask while one runs does nothing more.
        model.setUpInOneTap()
        assertTrue(model.uiState.settingUpInOneTap)
        idle()
        assertTrue(model.uiState.settingUpInOneTap)
        // Android never lets it: it stops waiting after a second, not a moment later, and says it worked.
        pass(950)
        assertTrue(model.uiState.settingUpInOneTap)
        pass(100)
        assertFalse(model.uiState.settingUpInOneTap)
        assertFalse(model.uiState.oneTapFailed)
        assertEquals(1, shell.ran.count { "allow_listener" in it })
    }

    @Test
    fun settingUpInOneTapStopsWaitingOnceAndroidLetsItFollow() {
        val shell = FakeShell()
        val playback = FakePlayback()
        val model = model(playback = playback, oneTap = OneTapSetup(app, listOf(shell)))
        model.setUpInOneTap()
        idle()
        pass(250)
        playback.access = true
        pass(300)
        assertFalse(model.uiState.settingUpInOneTap)
        assertTrue(model.uiState.canFollowApps)
    }

    @Test
    fun shizukuStartingAndStoppingChangesWhatOneTapOffers() {
        val shell = FakeShell(ready = false)
        val model = model(oneTap = OneTapSetup(app, listOf(shell)))
        assertFalse(model.uiState.canSetUpInOneTap)
        shell.ready = true
        checkNotNull(shell.changed) { "Expected shell.changed to be non-null" }.invoke()
        assertTrue(model.uiState.canSetUpInOneTap)
        // Cleared, it stops listening.
        model.onClearedForTest()
        assertNull(shell.changed)
    }

    private val song = MusicMetadata("Hush", "Band")

    private fun following(playing: Boolean = true, app: String = "com.spotify", skipNext: Boolean = false, skipPrevious: Boolean = false, seek: Boolean = true, shuffle: Boolean? = null, repeat: Repeat? = null, like: AppAction? = null, upNext: List<Queued> = emptyList()) =
        Following(PlaybackClock(1_000, android.os.SystemClock.elapsedRealtime(), playing = playing), "Spotify", seek, app, canSkipNext = skipNext, canSkipPrevious = skipPrevious, shuffle = shuffle, repeat = repeat, like = like, upNext = upNext)

    /** A model whose music app plays [song], offered as playing now, with the player open on it when [open]. */
    private fun playingModel(
        playback: FakePlayback,
        open: Boolean = true,
        sleepTimer: SleepTimer? = null,
        phone: Phone = Phone.OTHER,
        lyricsFinder: LyricsFinder? = null,
        keptOnDisk: LookupCache? = null,
        reports: ReportSender? = null,
        listener: SongHearing = SongHearing { Heard.Nothing },
        queueOrder: QueueOrder? = null,
        playQueue: PlayQueue? = null,
        lookAhead: Boolean = true,
        chordFinder: ChordFinder? = null,
        sungReadings: SungReadings? = null,
        heardReadings: HeardReadingStore? = null,
        translator: Translator? = null,
        lyricsLanguage: LyricsLanguage? = null,
        systemDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        chatGpt: ChatGpt? = null,
        tutor: ChatGptTutor? = null,
        uniDic: UniDic? = null,
        song: MusicMetadata = this.song,
        mayCalibrate: () -> Boolean = { false },
        singing: SingingHearing? = null
    ): MainViewModel {
        playback.access = true
        playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
        val ordered = queueOrder?.ordering(playback) ?: playback
        val model = model(
            playback = playQueue?.skipping(ordered) ?: ordered, sleepTimer = sleepTimer, phone = phone,
            lyricsFinder = lyricsFinder, chordFinder = chordFinder, keptOnDisk = keptOnDisk, reports = reports, listener = listener,
            queueOrder = queueOrder, playQueue = playQueue, lookAhead = lookAhead, sungReadings = sungReadings,
            heardReadings = heardReadings, translator = translator, lyricsLanguage = lyricsLanguage, systemDispatcher = systemDispatcher,
            chatGpt = chatGpt, tutor = tutor, uniDic = uniDic, mayCalibrate = mayCalibrate, singing = singing
        )
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        if (open) {
            model.peekPlayingNow()
            idle()
        }
        return model
    }

    private val station = Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2", "https://example.com/logo.png")

    /** Hears [answers] in turn, the last one from then on, and keeps whether each time it was let use the microphone. */
    private class EarsOnThePhone(vararg answers: Heard) : SongHearing {
        var answers = answers.toList()
        val asked = mutableListOf<Boolean>()
        /** Listens with no time gone by: see [Looping]. */
        private val listensNow = Looping()
        /** How many times the microphone listened for a song nearby, rather than to what the phone plays, and what it heard. */
        var nearby = 0
        var heardNearby: Heard = Heard.Nothing
        /** Holds a listen for a song nearby till it's completed. */
        var holdNearby: CompletableDeferred<Unit>? = null
        /** Holds a listen to what plays, once asked, till it's completed. */
        var holdPlaying: CompletableDeferred<Unit>? = null
        /** How many listens to what plays were stopped while held. */
        var stopped = 0
        override suspend fun listen(): Heard {
            nearby++
            holdNearby?.await()
            return heardNearby
        }
        override suspend fun listenToPlaying(byMicrophone: Boolean): Heard {
            asked += byMicrophone
            // Listened to over and over with no time going by is a loop: it stops here, so the test fails on the count, at once.
            if (listensNow.loops()) awaitCancellation()
            try {
                holdPlaying?.await()
            } catch (e: CancellationException) {
                stopped++
                throw e
            }
            return answers[minOf(asked.size, answers.size) - 1]
        }
    }

    /** A model following [playback], which plays a radio station with no song named, as VRadio does (#998). */
    private fun radioModel(
        ears: SongHearing,
        playback: FakePlayback = FakePlayback(),
        phone: Phone = Phone.OTHER,
        mayCalibrate: () -> Boolean = { true },
        lyricsFinder: LyricsFinder? = null,
        mayCapture: () -> Boolean = { false },
        sleepTimer: SleepTimer? = null,
        watch: Boolean = true
    ): MainViewModel {
        playback.access = true
        playback.unnamed.value = station
        val model = model(playback = playback, listener = ears, phone = phone, mayCalibrate = mayCalibrate, lyricsFinder = lyricsFinder, mayCapture = mayCapture, sleepTimer = sleepTimer)
        if (watch) model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        return model
    }

    /** Watches what plays on [model], as while Crosstune is in sight, till the job is cancelled; anything it throws goes in [thrown]. */
    private fun watching(model: MainViewModel, thrown: MutableList<Throwable>): Job =
        model.viewModelScope.launch(CoroutineExceptionHandler { _, e -> thrown += e }) { model.watchPlayingNow() }

    private fun heardSong(lengthMs: Long? = 200_000, offsetMs: Long? = 50_000) =
        Heard.Song(MusicMetadata("Fake Song", "Fake Artist", lengthMs = lengthMs), "1234", offsetMs, android.os.SystemClock.elapsedRealtime())

    /** A file with no title, as a player may name one: nothing a tap could take for a song, so a tap opens what was heard, or the player. */
    private val untitled = Unnamed("com.example.untitled", "Untitled Player", null, said = false)

    @Test
    fun radioGardenDoesNotCheckAQueueClaimThatExpiredBeforeTheBarWasShown() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(Heard.Nothing)
        val model = radioModel(ears, playback)
        val radio = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE",
            queueSong = MusicMetadata("A PLACE TO GO", "The Kid LAROI"))
        playback.unnamed.value = radio
        idle()
        assertEquals(PlayingUnnamed(radio), model.uiState.playingUnnamed)
        assertTrue(ears.asked.isEmpty())
        pass(91_000)
        model.playingBarInSight(true)
        idle()
        assertEquals(listOf(true), ears.asked)
        assertTrue(fake.requestedUrls.none { "itunes.apple.com/search?" in it })
        assertEquals(PlayingUnnamed(radio), model.uiState.playingUnnamed)
    }

    @Test
    fun radioGardenQueueUsesTheExactListenAndExpiryBoundaries() {
        val check = MainViewModel.QueueCheck("1LIVE", 1, MusicMetadata("Song", "Band"), firstSeen = 10_000L)
        check.confirm(180_000L)
        val due = 200_000L
        val expiry = 370_000L
        assertFalse(check.isDueAt(due - 1))
        assertTrue(check.isDueAt(due))
        assertEquals(1L, check.waitForListen(due - 1, microphone = true))
        assertEquals(0L, check.waitForListen(due, microphone = true))
        assertEquals(1_000L, check.waitForListen(due, microphone = false))
        assertEquals(1L, check.waitForListen(expiry - 1, microphone = false))
        assertTrue(check.isConfirmedAt(expiry - 1))
        assertFalse(check.isConfirmedAt(expiry))
        assertEquals(0L, check.waitForListen(expiry, microphone = false))
    }

    @Test
    fun aStationWithoutPlaybackStateIsNamedByEarAndATapOpensTheSongHeard() {
        // Simple Radio says only the station's name (Issue #1000): what it plays is heard, as for any station.
        val hears = EarsOnThePhone(heardSong())
        val playback = FakePlayback()
        val model = radioModel(hears, playback, mayCapture = { true })
        playback.unnamed.value = station.copy(reportsState = false)
        model.playingBarInSight(true)
        idle()
        assertEquals(station.name, model.uiState.playingUnnamed?.playing?.name)
        assertEquals(1, hears.asked.size)
        assertEquals(hears.answers[0], model.uiState.playingUnnamed?.heard)
        assertNull(model.uiState.playingUnnamed?.following)

        model.openPlayingUnnamed()
        idle()
        // The song heard opens, as a Shazam result: its card, not the station's player.
        assertTrue(model.uiState.linkText.contains("1234"))
        assertNull(model.uiState.player)
    }

    @Test
    fun aStationWithoutPlaybackStateIsListenedToOnlyInSightAndItsListenStopsWhenItGoes() {
        val hears = EarsOnThePhone(heardSong())
        val playback = FakePlayback()
        val model = radioModel(hears, playback, mayCapture = { true })
        hears.holdPlaying = CompletableDeferred()
        playback.unnamed.value = station.copy(reportsState = false)
        idle()
        assertTrue(hears.asked.isEmpty())
        model.playingBarInSight(true)
        idle()
        assertEquals(1, hears.asked.size)

        // Simple Radio takes its notification down as it stops: the listen under way stops with it, and none starts.
        playback.unnamed.value = null
        idle()
        assertEquals(1, hears.stopped)
        checkNotNull(hears.holdPlaying).complete(Unit)
        idle()
        assertEquals(1, hears.asked.size)
        assertNull(model.uiState.playingUnnamed)
    }

    @Test
    fun aStationWithoutPlaybackStateOpensItsPlayerForASongHeardATapWouldntOpen() {
        // One that may be another song playing in the room, and one that may be over by now: never the station's
        // name as a song, which it doesn't say it plays.
        for (heard in listOf(heardSong().copy(inRoom = true), heardSong(lengthMs = null))) {
            val playback = FakePlayback()
            val model = radioModel(EarsOnThePhone(heard), playback, mayCapture = { true })
            playback.unnamed.value = station.copy(reportsState = false)
            model.playingBarInSight(true)
            idle()
            assertEquals(heard, model.uiState.playingUnnamed?.heard)
            model.openPlayingUnnamed()
            idle()
            assertNull(model.uiState.result)
            assertFalse(model.uiState.linkText.contains("1234"))
            assertTrue(checkNotNull(model.uiState.player).stationOnly)
        }
    }

    /** A model on [untitled] playing in [playback], with its bar in sight, and the song [ears] heard first in it shown. */
    private fun untitledHeard(ears: EarsOnThePhone, playback: FakePlayback = FakePlayback()): MainViewModel {
        val model = radioModel(ears, playback)
        playback.unnamed.value = untitled
        idle()
        model.playingBarInSight(true)
        idle()
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        return model
    }

    @Test
    fun aSkipOnTheBarDropsTheSongHeardAndListensAgainAtOnce() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = untitledHeard(ears, playback)
        ears.holdPlaying = CompletableDeferred()
        model.playingNowSkip()
        idle()
        assertEquals(listOf(true), playback.skips)
        assertEquals(listOf<String?>(untitled.app), playback.controlledApps)
        // The app goes on to its next file, with the same blank name: the song heard isn't known to be on, so it's
        // shown no more, even while what plays is listened to, at once.
        assertEquals(PlayingUnnamed(untitled), model.uiState.playingUnnamed)
        assertEquals(2, ears.asked.size)
        checkNotNull(ears.holdPlaying).complete(Unit)
        idle()
        assertEquals(PlayingUnnamed(untitled), model.uiState.playingUnnamed)
        // A tap opens the player on what plays, never the song heard before.
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
        assertNull(model.uiState.result)
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun aSkipASeekOrASongUpNextPlayedFromThePlayerDropsTheSongHeard() {
        val controls = listOf<Pair<String, (MainViewModel) -> Unit>>(
            "next" to { it.playerSkip(true) }, "back" to { it.playerSkip(false) }, "seek" to { it.playerSeek(90_000) },
            "queued" to { it.playerPlayQueued(7, 0) }, "later" to { it.playerPlayLater(1) }
        )
        for ((name, control) in controls) {
            // The app doesn't say it moved, as some don't: what was sent is enough.
            val playback = FakePlayback().apply {
                playing.value = following(app = untitled.app, skipNext = true, skipPrevious = true, upNext = listOf(Queued("Fake Next", "", 7)))
            }
            val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
            val model = untitledHeard(ears, playback)
            model.peekPlayingUnnamed()
            idle()
            control(model)
            idle()
            assertNull(name, model.uiState.playingUnnamed?.heard)
            assertEquals(name, 2, ears.asked.size)
        }
    }

    @Test
    fun aControlSentToAnotherAppKeepsTheSongHeard() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = radioModel(ears, playback)
        // The player on the station, before another app plays a file with no title, and a song's heard in that.
        model.peekPlayingUnnamed()
        idle()
        playback.unnamed.value = untitled
        idle()
        model.playingBarInSight(true)
        idle()
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        // The station's player plays a song up next there: the file plays on, and so does the song heard in it.
        model.playerPlayQueued(7, 41)
        idle()
        assertEquals(listOf<String?>(station.app), playback.controlledApps)
        assertEquals(listOf<Int?>(41), playback.queuedSessions)
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        assertEquals(1, ears.asked.size)
    }

    @Test
    fun whatTheAppSaysOfWhereItIsOrWhatsNextDropsTheSongHeardWhenItMayPlayAnother() {
        fun now() = SystemClock.elapsedRealtime()
        val changes = listOf<Pair<String, (Following) -> Following>>(
            "back to the start" to { it.copy(clock = PlaybackClock(0, now())) },
            "forward" to { it.copy(clock = PlaybackClock(it.clock.positionAt(now()) + 30_000, now())) },
            "back" to { it.copy(clock = PlaybackClock(it.clock.positionAt(now()) - 3_000, now())) },
            "a moment past a moment off" to { it.copy(clock = PlaybackClock(it.clock.positionAt(now()) + MainViewModel.BY_EAR_JUMP_MS + 1, now())) },
            "queue" to { it.copy(upNext = emptyList()) },
            "session" to { it.copy(session = it.session + 1) },
            "length" to { it.copy(durationMs = 180_000) }
        )
        val kept = changes.filter { (name, change) ->
            val start = following(app = untitled.app).copy(durationMs = 300_000, upNext = listOf(Queued("Fake Next", "", 7)))
            val playback = FakePlayback().apply { playing.value = start }
            val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
            val model = untitledHeard(ears, playback)
            pass(5_000)
            // Playing on, as an app says now and then, keeps it, even a moment off, or played faster from where it is.
            playback.playing.value = start.copy(clock = PlaybackClock(start.clock.positionAt(now()) + MainViewModel.BY_EAR_JUMP_MS, now()))
            idle()
            playback.playing.value = start.copy(clock = PlaybackClock(start.clock.positionAt(now()), now(), speed = 1.5f))
            idle()
            assertEquals(name, ears.answers[0], model.uiState.playingUnnamed?.heard)
            assertEquals(name, 1, ears.asked.size)
            playback.playing.value = change(checkNotNull(playback.playing.value))
            idle()
            model.uiState.playingUnnamed?.heard != null || ears.asked.size != 2
        }.map { it.first }
        // Each, alone, has it listened to again at once, with no song shown meanwhile.
        assertEquals(emptyList<String>(), kept)
    }

    @Test
    fun aTapOpensTheSongHeardOnlyWhileWhereItShouldBeIsInsideIt() {
        fun now() = SystemClock.elapsedRealtime()
        val start = following(app = untitled.app)
        val playback = FakePlayback().apply { playing.value = start }
        // Heard 50 s into a song of 200 s.
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = untitledHeard(ears, playback)
        // The app plays twice as fast from where it is: 80 s on, it's 160 s further, past the song's end, though
        // by the time alone it would still be on.
        playback.playing.value = start.copy(clock = PlaybackClock(start.clock.positionAt(now()), now(), speed = 2f))
        idle()
        pass(80_000)
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
        assertEquals(true, model.uiState.player?.songless)
        // The bar agrees: the song heard is no longer shown.
        assertNull(model.uiState.playingUnnamed?.heard)
    }

    @Test
    fun aTapOpensTheSongHeardWhileItsStillOnByTheTimeGoneWhenTheAppSaysNotWhereItIs() {
        // Heard 50 s into a song of 200 s, sped up by a quarter, in an app that doesn't say where it is.
        fun sped() = heardSong().copy(speed = 1.25f)
        val on = untitledHeard(EarsOnThePhone(sped(), Heard.Nothing))
        pass(100_000)
        // 125 s of it went by: 175 s in, still on.
        on.openPlayingUnnamed()
        idle()
        assertTrue(on.uiState.linkText.contains("1234"))
        val over = untitledHeard(EarsOnThePhone(sped(), Heard.Nothing))
        pass(125_000)
        // 156 s went by: past its end, though 150 s of the time alone would not be.
        assertNull(over.uiState.playingUnnamed?.heard)
        over.openPlayingUnnamed()
        idle()
        assertFalse(over.uiState.linkText.contains("1234"))
        assertEquals(true, over.uiState.player?.songless)
        // Tapped just as it ends, 120 s on, before the bar's own timer took it off: what plays may be the next one.
        val ending = untitledHeard(EarsOnThePhone(sped(), Heard.Nothing))
        ShadowSystemClock.advanceBy(Duration.ofMillis(120_000))
        assertEquals("1234", ending.uiState.playingUnnamed?.heard?.appleMusicId)
        ending.openPlayingUnnamed()
        idle()
        assertFalse(ending.uiState.linkText.contains("1234"))
        assertEquals(true, ending.uiState.player?.songless)
    }

    @Test
    fun aTapOpensTheSongHeardByWhereTheAppsClockSaysItIsFromWhereItWasWhenTheSoundHeardStarted() {
        fun now() = SystemClock.elapsedRealtime()
        // Well into the phone's day, so a time and a length on its clock aren't alike.
        pass(1_000_000)
        // The app plays twice as fast, 150 s into what it plays; the sound heard started 10 s back, 50 s into a song
        // of 200 s, at the speed it plays. So it was 130 s into what it plays then, and the song is 70 s in now.
        val start = following(app = untitled.app).copy(clock = PlaybackClock(150_000, now(), speed = 2f))
        fun heard() = heardSong().copy(speed = 2f, startedAtMs = now() - 10_000)
        val on = untitledHeard(EarsOnThePhone(heard(), Heard.Nothing), FakePlayback().apply { playing.value = start })
        // 20 s on, the app's 40 s further: 110 s in.
        pass(20_000)
        on.openPlayingUnnamed()
        idle()
        assertTrue(on.uiState.linkText.contains("1234"))
        // Then the app plays faster still, from where it is: 32.5 s on, it's 130 s further, just at the song's end,
        // though by the time alone it's still on, and the bar shows it.
        val playback = FakePlayback().apply { playing.value = start.copy(clock = PlaybackClock(150_000, now(), speed = 2f)) }
        val over = untitledHeard(EarsOnThePhone(heard(), Heard.Nothing), playback)
        playback.playing.value = checkNotNull(playback.playing.value).copy(clock = PlaybackClock(150_000, now(), speed = 4f))
        idle()
        pass(32_500)
        assertEquals("1234", over.uiState.playingUnnamed?.heard?.appleMusicId)
        over.openPlayingUnnamed()
        idle()
        assertFalse(over.uiState.linkText.contains("1234"))
        assertEquals(true, over.uiState.player?.songless)
        // 60 s on at twice the speed, the app's 120 s further: the song is 190 s in, still on, as the app's clock goes
        // by at the speed it played at when the song was heard, not at the speed of time.
        val late = untitledHeard(EarsOnThePhone(heard(), Heard.Nothing), FakePlayback().apply { playing.value = start.copy(clock = PlaybackClock(150_000, now(), speed = 2f)) })
        pass(60_000)
        late.openPlayingUnnamed()
        idle()
        assertTrue(late.uiState.linkText.contains("1234"))
        // Heard at its very start, it opens at once.
        val first = untitledHeard(EarsOnThePhone(heardSong(offsetMs = 0), Heard.Nothing), FakePlayback().apply { playing.value = following(app = untitled.app) })
        first.openPlayingUnnamed()
        idle()
        assertTrue(first.uiState.linkText.contains("1234"))
    }

    @Test
    fun aSkipASeekOrALineRepeatedFromTheWordsOfAFileDropsTheSongHeardInIt() {
        // A file called as the song heard in it, with no artist: its words follow the file's app, and their buttons move it.
        val file = Unnamed("com.example.player", "Fake Player", "Fake Song")
        val words = """[{"trackName":"Fake Song","artistName":"Fake Artist","duration":200,"syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[00:20.00] Three"}]"""
        val controls = listOf<Pair<String, (MainViewModel) -> Unit>>(
            "next" to { it.skipSong(true) }, "back" to { it.skipSong(false) }, "seek" to { it.seekLyrics(10_000) }, "repeat" to { it.repeatLine(1) }
        )
        for ((name, control) in controls) {
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") words else "") }
            val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
            val playback = FakePlayback().apply { playing.value = following(app = file.app, skipNext = true, skipPrevious = true) }
            val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
            val model = radioModel(ears, playback, lyricsFinder = finder)
            playback.unnamed.value = file
            idle()
            model.playingBarInSight(true)
            idle()
            assertEquals(name, ears.answers[0], model.uiState.playingUnnamed?.heard)
            model.listen(lyrics = true)
            idle()
            assertEquals(name, listOf("One", "Two", "Three"), model.uiState.lyricLines.map { it.text })
            assertEquals(name, file.app, model.uiState.following?.appPackage)
            control(model)
            idle()
            assertNull(name, model.uiState.playingUnnamed?.heard)
        }
    }

    @Test
    fun theWordsSkipOnlyTheWayTheAppLetsThem() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(skipNext = true))
        until("the app lets it skip on") { model.uiState.canSkipNext }
        model.skipSong(false)
        assertEquals(emptyList<Boolean>(), playback.skips.toList())
        model.skipSong(true)
        assertEquals(listOf(true), playback.skips.toList())
    }

    @Test
    fun closedWordsSkipNeitherWayTillTheAppLetsThemAgain() {
        val model = lyricsModel(FakePlayback(), app = following(skipNext = true, skipPrevious = true))
        until("the app lets it skip both ways") { model.uiState.canSkipNext && model.uiState.canSkipPrevious }
        model.dismissLyrics()
        assertFalse(model.uiState.canSkipNext)
        assertFalse(model.uiState.canSkipPrevious)
    }

    @Test
    fun aFollowThatSaysNoPositionDropsTheSongHeardSoNeitherATapNorTheWordsButtonOpenIt() {
        fun now() = SystemClock.elapsedRealtime()
        for (words in listOf(false, true)) {
            // A file that's the song heard in it: 50 s into both, 200 s long.
            val start = following(app = untitled.app).copy(clock = PlaybackClock(50_000, now()), durationMs = 200_000)
            val playback = FakePlayback().apply { playing.value = start }
            val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
            val model = untitledHeard(ears, playback)
            pass(10_000)
            // The app goes on to its next file by itself: a moment with no position, then the start of the next file,
            // as long, with nothing up next.
            playback.playing.value = null
            idle()
            assertNull("words $words", model.uiState.playingUnnamed?.heard)
            assertEquals("words $words", 2, ears.asked.size)
            playback.playing.value = start.copy(clock = PlaybackClock(0, now()))
            idle()
            pass(5_000)
            if (words) model.listen(lyrics = true) else model.openPlayingUnnamed()
            idle()
            assertFalse("words $words", model.uiState.linkText.contains("1234"))
            assertNull("words $words", model.uiState.lyricsFor)
        }
    }

    @Test
    fun comingBackToCrosstuneDropsTheSongHeardThenListensAgainAtOnceOnceTheBarIsInSight() {
        fun now() = SystemClock.elapsedRealtime()
        for (held in listOf(true, false)) {
            val start = following(app = untitled.app).copy(clock = PlaybackClock(50_000, now()), durationMs = 200_000)
            val playback = FakePlayback().apply { playing.value = start }
            val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
            val model = radioModel(ears, playback, watch = false)
            val thrown = mutableListOf<Throwable>()
            var watch = watching(model, thrown)
            playback.unnamed.value = untitled
            idle()
            model.playingBarInSight(true)
            idle()
            assertEquals("held $held", ears.answers[0], model.uiState.playingUnnamed?.heard)
            // Crosstune goes out of sight, and stops following.
            model.playingBarInSight(false)
            watch.cancel()
            idle()
            assertEquals("held $held", emptyList<Throwable>(), thrown)
            // Meanwhile the app goes on to the start of its next file.
            playback.playing.value = start.copy(clock = PlaybackClock(0, now()))
            // Back, the follow starts over, and may take a moment to say anything: the song heard before isn't shown,
            // and nothing is listened to till the bar is in sight.
            if (held) playback.said = CompletableDeferred()
            ears.holdPlaying = CompletableDeferred()
            watch = watching(model, thrown)
            idle()
            assertNull("held $held", model.uiState.playingUnnamed?.heard)
            assertEquals("held $held", 1, ears.asked.size)
            model.openPlayingUnnamed()
            idle()
            assertFalse("held $held", model.uiState.linkText.contains("1234"))
            assertEquals("held $held", true, model.uiState.player?.songless)
            // In sight, what plays now is listened to at once, or after the moment its app is given to say how it plays.
            model.playingBarInSight(true)
            idle()
            if (held) {
                assertEquals(1, ears.asked.size)
                pass(MainViewModel.FOLLOW_SAID_MS)
            }
            assertEquals("held $held", 2, ears.asked.size)
            watch.cancel()
            idle()
            assertEquals("held $held", emptyList<Throwable>(), thrown)
        }
    }

    @Test
    fun thePlayerOnAStationIsOpenedOnceThoughItsAppSaysNothingOfIt() {
        // The station plays, and its app says nothing a follow could go by.
        val playback = FakePlayback()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        val before = playback.followed.size
        model.peekPlayingUnnamed()
        idle()
        assertEquals(PlayerState(station.played, station.app, played = true, songless = true), model.uiState.player)
        // It's followed once: the app having nothing to say is no next station to open the player on again.
        assertEquals(listOf(station.played), playback.followed.drop(before))
    }

    @Test
    fun watchingWhatPlaysStopsCleanlyWhetherAListenIsUnderWayOrWaitsForTheNext() {
        for (underWay in listOf(true, false)) {
            val playback = FakePlayback()
            val ears = EarsOnThePhone(heardSong())
            if (underWay) ears.holdPlaying = CompletableDeferred()
            val model = radioModel(ears, playback, watch = false)
            val thrown = mutableListOf<Throwable>()
            val watch = watching(model, thrown)
            model.playingBarInSight(true)
            idle()
            assertEquals("under way $underWay", 1, ears.asked.size)
            assertEquals("under way $underWay", !underWay, model.uiState.playingUnnamed?.heard != null)
            // Crosstune goes, with the bar still in sight: the listen, or the wait for the next one, stops with it.
            watch.cancel()
            idle()
            ears.holdPlaying?.complete(Unit)
            pass(300_000)
            assertEquals("under way $underWay", emptyList<Throwable>(), thrown)
            assertTrue("under way $underWay", watch.isCancelled)
            assertEquals("under way $underWay", 1, ears.asked.size)
        }
    }

    @Test
    fun anAppThatGoesOnWhileItsListenedToHasNoSongShownFromWhatItPlayedBefore() {
        fun now() = SystemClock.elapsedRealtime()
        val start = following(app = untitled.app).copy(clock = PlaybackClock(50_000, now()), durationMs = 200_000)
        val playback = FakePlayback().apply { playing.value = start }
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        ears.holdPlaying = CompletableDeferred()
        val model = radioModel(ears, playback)
        playback.unnamed.value = untitled
        idle()
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        // While it's listened to, the app goes on to its next file by itself.
        playback.playing.value = start.copy(clock = PlaybackClock(0, now()))
        idle()
        checkNotNull(ears.holdPlaying).complete(Unit)
        idle()
        // What was heard was the file before: it's never shown, and what plays now is listened to at once.
        assertNull(model.uiState.playingUnnamed?.heard)
        assertEquals(2, ears.asked.size)
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
    }

    @Test
    fun anAppThatSaysWhereItIsOnlyOnceTheSongWasHeardCantBeToldFromIt() {
        val playback = FakePlayback()
        // It says no position as the song's heard: the song heard goes by the time gone by.
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = untitledHeard(ears, playback)
        // Then it says where it is, which can't be told from where it was.
        playback.playing.value = following(app = untitled.app)
        idle()
        assertNull(model.uiState.playingUnnamed?.heard)
        assertEquals(2, ears.asked.size)
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
    }

    @Test
    fun aStationWatchedAgainIsNamedByItsFirstListen() {
        // Back in sight, what plays is watched anew, and its app says how it plays a moment after it's known to play.
        // Heard before that, the song had nothing to be checked by, and was dropped for a second listen.
        val playback = FakePlayback().apply { playing.value = following(app = station.app) }
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears, playback, watch = false)
        model.playingBarInSight(true)
        val thrown = mutableListOf<Throwable>()
        val watch = watching(model, thrown)
        idle()
        assertEquals(1, ears.asked.size)
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        watch.cancel()
        idle()
        val again = watching(model, thrown)
        idle()
        assertEquals(2, ears.asked.size)
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        // A song its app names, then the station again: followed anew there too, and named by one listen.
        playback.unnamed.value = null
        playback.onThePhone = Heard.Song(MusicMetadata("Named Song", "Named Artist"), null, app = station.app)
        idle()
        assertNull(model.uiState.playingUnnamed)
        val asked = ears.asked.size
        playback.onThePhone = null
        playback.unnamed.value = station
        idle()
        assertEquals(asked + 1, ears.asked.size)
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        again.cancel()
        assertEquals(emptyList<Throwable>(), thrown)
    }

    @Test
    fun aStationThatSaysHowLongItsPlayedIsListenedToOncePerSong() {
        // VRadio says it has played a minute more each minute, and plays on (Issue #998).
        val start = following(app = station.app).copy(durationMs = 60_000)
        val playback = FakePlayback().apply { playing.value = start }
        // The first song heard 50 s into it, of 200 s, so over 150 s on; the next one a long one, on past the test.
        val ears = EarsOnThePhone(heardSong(), heardSong(lengthMs = 600_000))
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        val listens = mutableListOf(ears.asked.size)
        val shown = mutableListOf(model.uiState.playingUnnamed?.heard)
        for (minute in 1..3) {
            pass(60_000)
            playback.playing.value = start.copy(durationMs = 60_000L * (minute + 1))
            idle()
            listens += ears.asked.size
            shown += model.uiState.playingUnnamed?.heard
        }
        // Once at the start, and again once the song heard is over, 160 s on; each shown till then.
        assertEquals(listOf(1, 1, 1, 2), listens)
        assertEquals(listOf(ears.answers[0], ears.answers[0], ears.answers[0], ears.answers[1]), shown)
    }

    @Test
    fun aSongHeardIsDroppedOnAPauseSoASeekWhilePausedNeverOpensIt() {
        fun now() = SystemClock.elapsedRealtime()
        val start = following(app = untitled.app).copy(clock = PlaybackClock(50_000, now()), durationMs = 200_000)
        val playback = FakePlayback().apply { playing.value = start }
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = untitledHeard(ears, playback)
        // Paused 10 s on: what plays isn't known once it's paused.
        pass(10_000)
        playback.playing.value = start.copy(clock = PlaybackClock(60_000, now(), playing = false))
        idle()
        assertNull(model.uiState.playingUnnamed?.heard)
        // Moved back to the start while paused, then played again: listened to at once, the song before never opened.
        playback.playing.value = start.copy(clock = PlaybackClock(0, now(), playing = false))
        idle()
        playback.playing.value = start.copy(clock = PlaybackClock(0, now()))
        idle()
        assertEquals(2, ears.asked.size)
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
    }

    @Test
    fun anAppWhoseLengthShrinksAsItPlaysOnPlaysAnother() {
        fun now() = SystemClock.elapsedRealtime()
        // Where it is goes on with no jump, as a stream counts on through its songs, but it says a shorter length.
        val start = following(app = untitled.app).copy(clock = PlaybackClock(50_000, now()), durationMs = 300_000)
        val playback = FakePlayback().apply { playing.value = start }
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = untitledHeard(ears, playback)
        pass(10_000)
        playback.playing.value = start.copy(durationMs = 240_000)
        idle()
        assertNull(model.uiState.playingUnnamed?.heard)
        assertEquals(2, ears.asked.size)
    }

    @Test
    fun aListenUnderWayWhenSkippedNeverShowsWhatItHeard() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        ears.holdPlaying = CompletableDeferred()
        val model = radioModel(ears, playback)
        playback.unnamed.value = untitled
        idle()
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        model.playingNowSkip()
        idle()
        checkNotNull(ears.holdPlaying).complete(Unit)
        idle()
        assertEquals(2, ears.asked.size)
        assertNull(model.uiState.playingUnnamed?.heard)
    }

    @Test
    fun aSongHeardInOneAppIsNeverOpenedFromTheNextApp() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        assertEquals(ears.answers[0], model.uiState.playingUnnamed?.heard)
        playback.unnamed.value = untitled
        idle()
        assertNull(model.uiState.playingUnnamed?.heard)
        assertEquals(2, ears.asked.size)
        model.openPlayingUnnamed()
        idle()
        assertFalse(model.uiState.linkText.contains("1234"))
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun withTheMicrophoneAllowedThePhonesOwnSoundIsHeardOnAPhoneAndOnATvSoATapOpensWhatTheBarShows() {
        for (tv in listOf(false, true)) {
            val playback = FakePlayback()
            // A song of no known length: shown on the bar, but never opened.
            val ears = EarsOnThePhone(heardSong(lengthMs = null))
            val model = radioModel(ears, playback, phone = if (tv) Phone.TV else Phone.OTHER)
            model.playingBarInSight(true)
            idle()
            // Heard through Android's own sound, as the microphone permission allows. The microphone is let in only where
            // that won't share it, and never on a TV.
            assertEquals("tv $tv", listOf(!tv), ears.asked)
            assertEquals("tv $tv", ears.answers[0], model.uiState.playingUnnamed?.heard)
            // So it can be named by ear: a tap opens the player on the station, never the station as a song.
            model.openPlayingUnnamed()
            idle()
            assertNull("tv $tv", model.uiState.result)
            assertEquals("tv $tv", true, model.uiState.player?.songless)
        }
    }

    @Test
    fun anAppPlayingWithNoSongNamedIsShownAsItIsAndNamedByEarOnlyWhileItsBarIsInSight() {
        val heard = heardSong()
        val ears = EarsOnThePhone(heard)
        val model = radioModel(ears)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
        assertNull(model.uiState.playingNow)
        // Nothing heard yet, a tap has no song to show: it opens the station's player.
        model.openPlayingUnnamed()
        assertNull(model.uiState.result)
        assertEquals(true, model.uiState.player?.songless)
        model.closePlayer()
        assertTrue(ears.asked.isEmpty())
        model.playingBarInSight(true)
        idle()
        assertEquals(listOf(true), ears.asked)
        assertEquals(PlayingUnnamed(station, heard), model.uiState.playingUnnamed)
        // Listened to again once the song should be over: 150 s of it left, and a little after.
        pass(MainViewModel.BY_EAR_AFTER_MS + 149_000)
        assertEquals(1, ears.asked.size)
        pass(1_500)
        assertEquals(2, ears.asked.size)
        // Out of sight, it stops, and back in, it waits as it would have.
        model.playingBarInSight(false)
        pass(MainViewModel.BY_EAR_LATEST_MS)
        assertEquals(2, ears.asked.size)
        model.playingBarInSight(true)
        idle()
        assertEquals(3, ears.asked.size)
    }

    @Test
    fun theMicrophoneNamesWhatPlaysOnlyWhenAllowedAlreadyAndNotOnATv() {
        // Whatever the phone plays through: it can't tell a Bluetooth speaker or a car from headphones.
        val allowed = EarsOnThePhone(Heard.Nothing)
        radioModel(allowed).playingBarInSight(true)
        idle()
        assertEquals(listOf(true), allowed.asked)
        // Never asked for: only the phone's own sound, when it shares it.
        val notAllowed = EarsOnThePhone(Heard.Failed(AppError.MICROPHONE))
        val model = radioModel(notAllowed, mayCalibrate = { false })
        model.playingBarInSight(true)
        idle()
        assertEquals(listOf(false), notAllowed.asked)
        // Failing quietly, the station stays shown as it is.
        assertNull(model.uiState.error)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
        val tv = EarsOnThePhone(Heard.Nothing)
        radioModel(tv, phone = Phone.TV).playingBarInSight(true)
        idle()
        assertEquals(listOf(false), tv.asked)
    }

    @Test
    fun nothingHeardShowsTheStationAgainAndRestsLongerEachTime() {
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        assertNotNull(model.uiState.playingUnnamed?.heard)
        pass(MainViewModel.BY_EAR_AFTER_MS + 150_000)
        // Talk between songs: the song heard is over, and no other plays yet.
        assertEquals(2, ears.asked.size)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(3, ears.asked.size)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(3, ears.asked.size)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(4, ears.asked.size)
    }

    @Test
    fun aNewWayToHearListensAgainAtOnceAfterNoSongWasHeard() {
        var micAllowed = false
        var shared = false
        // With no microphone allowed and the phone's own sound not shared, nothing's heard.
        val playback = FakePlayback()
        val ears = EarsOnThePhone(Heard.Failed(AppError.MICROPHONE), Heard.Nothing)
        val model = radioModel(ears, playback, mayCalibrate = { micAllowed }, mayCapture = { shared })
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_RETRY_MS)
        pass(MainViewModel.BY_EAR_RETRY_MS * 2)
        assertEquals(3, ears.asked.size)
        // Shizuku shares the phone's own sound: heard again within a second, not at the end of a rest that grew.
        shared = true
        pass(MainViewModel.EARS_CHECK_MS)
        assertEquals(4, ears.asked.size)
        // The rests start over from the shortest.
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(5, ears.asked.size)
        // The microphone's allowed: at once too, and with it.
        micAllowed = true
        pass(MainViewModel.EARS_CHECK_MS)
        assertEquals(6, ears.asked.size)
        assertEquals(true, ears.asked.last())
    }

    @Test
    fun aSongHeardIsNotListenedToAgainForANewWayToHear() {
        var shared = false
        val ears = EarsOnThePhone(heardSong())
        radioModel(ears, mayCapture = { shared }).playingBarInSight(true)
        idle()
        shared = true
        pass(MainViewModel.EARS_CHECK_MS * 5)
        assertEquals(1, ears.asked.size)
    }

    @Test
    fun aSongOfNoKnownLengthOrAFailureIsListenedToAgainInAWhile() {
        val ears = EarsOnThePhone(heardSong(lengthMs = null), Heard.Failed(AppError.NETWORK), Heard.Unsent { Heard.Nothing }, heardSong(offsetMs = null), heardSong(offsetMs = 199_000))
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_UNKNOWN_MS)
        assertEquals(2, ears.asked.size)
        // Its time up, the song heard is no longer shown, and a failure names no other.
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(3, ears.asked.size)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(4, ears.asked.size)
        pass(MainViewModel.BY_EAR_UNKNOWN_MS)
        assertEquals(5, ears.asked.size)
        // Heard right at its end, it's still given a moment, as the end may be misheard.
        pass(MainViewModel.BY_EAR_SOONEST_MS - 1_000)
        assertEquals(5, ears.asked.size)
        pass(1_000)
        assertEquals(6, ears.asked.size)
    }

    @Test
    fun theAppsOwnNameForASongWinsAndAnotherStationStartsOver() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        // Another station is listened to at once.
        val other = station.copy(name = "Fake FM")
        playback.unnamed.value = other
        idle()
        assertEquals(2, ears.asked.size)
        assertEquals(PlayingUnnamed(other, ears.answers[0] as Heard.Song), model.uiState.playingUnnamed)
        // The app names the song: its name is shown, and no more is listened to.
        playback.unnamed.value = null
        playback.onThePhone = Heard.Song(song, null, app = "com.ilv.vradio")
        idle()
        assertNull(model.uiState.playingUnnamed)
        assertEquals(song, model.uiState.playingNow?.song)
        pass(MainViewModel.BY_EAR_LATEST_MS)
        assertEquals(2, ears.asked.size)
    }

    @Test
    fun aSongHeardIsNeitherShownNorOpenedOnceItShouldBeOver() {
        val ears = EarsOnThePhone(heardSong(), Heard.Failed(AppError.NETWORK))
        // The station's app has what it plays, as a player on it follows it.
        val model = radioModel(ears, playback = FakePlayback().apply { playing.value = following(app = station.app) })
        model.playingBarInSight(true)
        idle()
        assertNotNull(model.uiState.playingUnnamed?.heard)
        // Away from Crosstune for 20 minutes, while the station played on.
        model.playingBarInSight(false)
        pass(20 * 60_000L)
        // Back, the bar shows the station alone, and the next listen fails: the old song isn't shown again.
        model.playingBarInSight(true)
        idle()
        assertEquals(2, ears.asked.size)
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        assertNull(model.uiState.playingUnnamed?.heard)
        // A tap never opens the old song: as nothing named it, it opens the station by its name, as a song.
        model.openPlayingUnnamed()
        idle()
        assertEquals(MusicMetadata("RTP Antena 2", "", artworkUrl = station.artworkUrl), model.uiState.result)
        assertEquals(MusicMetadata("RTP Antena 2", "", artworkUrl = station.artworkUrl), model.uiState.player?.song)
    }

    @Test
    fun aTitleWithNoArtistOpensAsASongOnATapOnceNothingCanNameIt() {
        // A file named by its title alone; nothing can hear it: no microphone allowed, nor the phone's own sound.
        // Its listen hasn't answered yet: it can't name it, as it can't hear it. It has its cover, so none is looked up.
        val file = Unnamed("com.example.player", "Fake Player", "Fake Song", "https://example.com/cover.png")
        val unanswered = SongHearing { awaitCancellation() }
        val heardBy = { mayCapture: Boolean ->
            val playback = FakePlayback().apply { access = true; unnamed.value = file; playing.value = following(app = file.app) }
            model(playback = playback, listener = unanswered, mayCapture = { mayCapture }).also { model ->
                model.viewModelScope.launch { model.watchPlayingNow() }
                model.playingBarInSight(true)
                idle()
            }
        }
        // Able to hear it, a tap has the player on it as its app names it, while it's listened to.
        val hearing = heardBy(true)
        hearing.openPlayingUnnamed()
        idle()
        assertEquals(true, hearing.uiState.player?.songless)
        val model = heardBy(false)
        // Nothing opens by itself.
        assertNull(model.uiState.result)
        assertNull(model.uiState.player)
        // A tap opens it as Crosstune once took it, a song by its title: its card, and its player, which follows it.
        model.openPlayingUnnamed()
        idle()
        assertEquals(MusicMetadata("Fake Song", "", artworkUrl = file.artworkUrl), model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        assertNotNull(model.uiState.player?.following)
        assertEquals(MusicMetadata("Fake Song", "", artworkUrl = file.artworkUrl), model.uiState.result)
        // Tapped again, its player closed, the card already up stays as it is, with the service picked on it,
        // not looked up again; the player opens again.
        val picked = Destination.Service(MusicService.YOUTUBE_MUSIC)
        model.selectDefault(Destination.Service(MusicService.SPOTIFY))
        model.selectResultDestination(picked)
        idle()
        model.closePlayer()
        model.openPlayingUnnamed()
        idle()
        assertEquals(MusicMetadata("Fake Song", "", artworkUrl = file.artworkUrl), model.uiState.result)
        assertEquals(picked, model.uiState.resultDestination)
        assertEquals(MusicMetadata("Fake Song", "", artworkUrl = file.artworkUrl), model.uiState.player?.song)
        // What says nothing a song could be read from, as a vlog, only ever has the player on what the app plays.
        val vlog = Unnamed("com.google.android.youtube", "YouTube", "Fake Vlog Day 3", artist = "Fake Channel", said = false)
        val video = model(playback = FakePlayback().apply { access = true; unnamed.value = vlog })
        video.viewModelScope.launch { video.watchPlayingNow() }
        video.playingBarInSight(true)
        idle()
        video.openPlayingUnnamed()
        idle()
        assertEquals(true, video.uiState.player?.songless)
        assertNull(video.uiState.result)
    }

    @Test
    fun aStationOpensAsASongOnATapOnlyOnceItsListenNamedNothingOrItPlaysAway() {
        val ears = EarsOnThePhone(Heard.Nothing)
        // The station's app has what it plays, as its player follows it.
        val radio = FakePlayback().apply { playing.value = following(app = station.app) }
        val model = radioModel(ears, playback = radio, mayCapture = { true })
        // It can be heard, and isn't listened to yet: a tap has the player on the station.
        model.openPlayingUnnamed()
        assertEquals(true, model.uiState.player?.songless)
        model.closePlayer()
        // Listened to, it names nothing: a tap opens it as a song by its name.
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        model.openPlayingUnnamed()
        idle()
        assertEquals(MusicMetadata("RTP Antena 2", "", artworkUrl = station.artworkUrl), model.uiState.player?.song)
        // Another station, out of the bar's sight, isn't listened to yet: what the last one named says nothing of it, so a
        // tap has its player, as at first.
        model.closePlayer()
        model.playingBarInSight(false)
        radio.unnamed.value = station.copy(name = "Fake FM")
        idle()
        model.openPlayingUnnamed()
        idle()
        assertEquals(1, ears.asked.size)
        assertEquals(true, model.uiState.player?.songless)
        // Cast to a speaker, it's never listened to, so a tap opens it as a song at once.
        val playback = FakePlayback().apply { playing.value = following(app = station.app) }
        val away = radioModel(EarsOnThePhone(heardSong()), playback = playback, mayCapture = { true })
        playback.unnamed.value = station.copy(where = Place.ELSEWHERE)
        away.playingBarInSight(true)
        idle()
        away.openPlayingUnnamed()
        idle()
        assertEquals(false, away.uiState.player?.songless)
    }

    @Test
    fun aMusicAppsItemCastToATvComesBeforeANewerSongOnAComputer() {
        val episode = Unnamed("com.spotify.music", "Spotify", "Fake Episode", where = Place.CAST)
        val computer = MusicMetadata("Fake Song", "Fake Band")
        val playback = FakePlayback().apply {
            access = true
            unnamed.value = episode
            onThePhone = Heard.Song(computer, null, app = "org.kde.kdeconnect_tp")
            songWhere = Place.ELSEWHERE
            songAt = 5
        }
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(WhatPlays.Nameless(episode), playback.whatPlays())
        assertEquals(episode, model.uiState.playingUnnamed?.playing)
        assertNull(model.uiState.playingNow)
    }

    @Test
    fun aSongHeardIsGoneWhenCrosstuneComesBackAfterItShouldBeOver() {
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        assertNotNull(model.uiState.playingUnnamed?.heard)
        // Crosstune stops watching while it's out of sight, and watches again when it's back.
        model.playingBarInSight(false)
        pass(20 * 60_000L)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    @Test
    fun aSongHeardIsShownAndOpenedTillItShouldBeOverAndNotAMomentAfter() {
        // 150 s of it left: a second before, a tap shows it, as a Shazam link would.
        val before = radioModel(EarsOnThePhone(heardSong(), Heard.Failed(AppError.NETWORK)))
        before.playingBarInSight(true)
        idle()
        pass(149_000)
        assertNotNull(before.uiState.playingUnnamed?.heard)
        before.openPlayingUnnamed()
        idle()
        assertTrue(before.uiState.linkText, before.uiState.linkText.endsWith("/song/1234"))
        // At its end it goes from the bar, though the next listen is a while off, and a tap opens no song.
        val ears = EarsOnThePhone(heardSong(), Heard.Failed(AppError.NETWORK))
        val over = radioModel(ears)
        over.playingBarInSight(true)
        idle()
        pass(150_000)
        assertEquals(1, ears.asked.size)
        assertEquals(PlayingUnnamed(station), over.uiState.playingUnnamed)
        over.openPlayingUnnamed()
        idle()
        assertNull(over.uiState.result)
        // Nor out of the bar's sight, once it's over.
        val away = radioModel(EarsOnThePhone(heardSong()))
        away.playingBarInSight(true)
        idle()
        away.playingBarInSight(false)
        pass(151_000)
        away.openPlayingUnnamed()
        idle()
        assertNull(away.uiState.result)
    }

    @Test
    fun anotherStationIsListenedToWithTheRestsFromTheShortestAgain() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(Heard.Nothing)
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_RETRY_MS)
        pass(MainViewModel.BY_EAR_RETRY_MS * 2)
        assertEquals(3, ears.asked.size)
        // Talk on one station says nothing of the next: it's listened to at once, then after the shortest rest.
        playback.unnamed.value = station.copy(name = "Fake FM")
        idle()
        assertEquals(4, ears.asked.size)
        pass(MainViewModel.BY_EAR_RETRY_MS)
        assertEquals(5, ears.asked.size)
    }

    @Test
    fun aListenByHandHasTheMicrophoneAloneThoughTheStationChangesMeanwhile() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(Heard.Nothing)
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        val hold = CompletableDeferred<Unit>()
        ears.holdNearby = hold
        model.listen()
        idle()
        assertTrue(model.uiState.listening)
        // Another station while it listens: no listen by ear opens the microphone a second time.
        playback.unnamed.value = station.copy(name = "Fake FM")
        idle()
        assertEquals(1, ears.asked.size)
        hold.complete(Unit)
        idle()
        // The bar back in sight, the new station is listened to.
        model.playingBarInSight(true)
        idle()
        assertEquals(2, ears.asked.size)
    }

    /** Takes [takesMs] to hear [heard], timed from when it began to listen, as a recording is. */
    private class SlowEars(val takesMs: Long, val heard: Heard.Song) : SongHearing {
        override suspend fun listen(): Heard = Heard.Nothing
        override suspend fun listenToPlaying(byMicrophone: Boolean): Heard {
            val from = SystemClock.elapsedRealtime()
            delay(takesMs)
            return heard.copy(startedAtMs = from)
        }
    }

    @Test
    fun aSongHeardGoesAtItsEndFromWhenTheListenBeganNotWhenItEnded() {
        // 150 s of it left when the listen began, which took 10 s.
        val model = radioModel(SlowEars(10_000, heardSong()))
        model.playingBarInSight(true)
        pass(10_000)
        assertNotNull(model.uiState.playingUnnamed?.heard)
        pass(139_999)
        assertNotNull(model.uiState.playingUnnamed?.heard)
        pass(1)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    /** 600 s of it left as it's heard now: listened to again sooner, at the longest rest. */
    private fun longSong() = heardSong(lengthMs = 650_000)

    @Test
    fun aLongSongHeardStaysTillItsEndThroughAFailedListen() {
        val long = longSong()
        val model = radioModel(EarsOnThePhone(long, Heard.Failed(AppError.NETWORK)))
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_LATEST_MS)
        // That listen failed, which says nothing of the song: it stays till its end, to the moment.
        assertEquals(long, model.uiState.playingUnnamed?.heard)
        pass(600_000 - MainViewModel.BY_EAR_LATEST_MS - 1)
        assertEquals(long, model.uiState.playingUnnamed?.heard)
        pass(1)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    @Test
    fun aLongSongHeardGoesForTalkHeardBeforeItsEnd() {
        // No song plays, so none is shown, though it had a while left.
        val model = radioModel(EarsOnThePhone(longSong(), Heard.Nothing))
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_LATEST_MS)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    @Test
    fun anotherSongHeardBeforeTheFirstsEndStaysTillItsOwn() {
        // Timed from when it was heard, 360 s in: its end is at 960 s, the first one's at 600 s.
        val next = Heard.Song(MusicMetadata("Other Fake Song", "Fake Artist", lengthMs = 650_000), "5678", 50_000, null)
        val model = radioModel(EarsOnThePhone(longSong(), next, Heard.Failed(AppError.NETWORK)))
        model.playingBarInSight(true)
        idle()
        pass(600_000)
        assertEquals(next, model.uiState.playingUnnamed?.heard)
        pass(MainViewModel.BY_EAR_LATEST_MS - 1)
        assertEquals(next, model.uiState.playingUnnamed?.heard)
        pass(1)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    @Test
    fun backInSightMidRestTheNextListenIsOnTime() {
        val ears = EarsOnThePhone(Heard.Nothing)
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        // Out of sight half a second into the rest after nothing was heard, and back at once.
        pass(500)
        model.playingBarInSight(false)
        idle()
        model.playingBarInSight(true)
        idle()
        pass(MainViewModel.BY_EAR_RETRY_MS - 501)
        assertEquals(1, ears.asked.size)
        pass(1)
        assertEquals(2, ears.asked.size)
    }

    @Test
    fun aSongHeardWithNoEndKnownIsShownButATapNeverOpensIt() {
        // Without its length, or where in it it was heard, it may be over any time.
        for (heard in listOf(heardSong(lengthMs = null), heardSong(offsetMs = null))) {
            val model = radioModel(EarsOnThePhone(heard))
            model.playingBarInSight(true)
            idle()
            assertEquals(heard, model.uiState.playingUnnamed?.heard)
            model.openPlayingUnnamed()
            idle()
            assertNull(model.uiState.result)
            // The station's player opens instead.
            assertEquals(station.played, model.uiState.player?.song)
        }
    }

    @Test
    fun aSongOnlyTheMicrophoneHeardIsShownButATapNeverOpensIt() {
        // It may be another song playing in the room, not the station's (#1002).
        val heard = heardSong().copy(inRoom = true)
        val model = radioModel(EarsOnThePhone(heard))
        model.playingBarInSight(true)
        idle()
        assertEquals(heard, model.uiState.playingUnnamed?.heard)
        model.openPlayingUnnamed()
        idle()
        assertNull(model.uiState.result)
        assertEquals(station.played, model.uiState.player?.song)
    }

    @Test
    fun theWordsOfWhatsPlayingListenAgainForASongOnTheBarATapWouldntOpen() {
        // One that may be over by now, and one that may be another song playing in the room (#1002).
        for (heard in listOf(heardSong(lengthMs = null), heardSong().copy(inRoom = true))) {
            val ears = EarsOnThePhone(heard, Heard.Nothing)
            val model = radioModel(ears)
            model.playingBarInSight(true)
            idle()
            assertEquals(heard, model.uiState.playingUnnamed?.heard)
            model.listen(lyrics = true)
            idle()
            // Listened to again, what the phone plays first, and nothing was heard: no song opens.
            assertEquals(2, ears.asked.size)
            assertNull(model.uiState.lyricsFor)
            assertNull(model.uiState.result)
            assertEquals(AppError.NO_MATCH, model.uiState.error)
        }
    }

    @Test
    fun theWordsOfWhatsPlayingStopAListenByHandForTheSongOnTheBar() {
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears, lyricsFinder = finder)
        model.playingBarInSight(true)
        idle()
        // A listen by hand for a song nearby, which hears another one once it's done.
        val hold = CompletableDeferred<Unit>()
        ears.holdNearby = hold
        ears.heardNearby = Heard.Song(MusicMetadata("Other Fake Song", "Other Fake Band"), "5678", 10_000, null)
        model.listen()
        idle()
        assertTrue(model.uiState.listening)
        // The words of what's playing meanwhile: the song on the bar's, and the listen by hand stops.
        model.listen(lyrics = true)
        idle()
        hold.complete(Unit)
        idle()
        assertEquals("Fake Song", model.uiState.lyricsFor?.title)
        assertTrue(model.uiState.linkText, model.uiState.linkText.endsWith("/song/1234"))
        assertFalse(model.uiState.listening)
        // Heard playing, its player down from the words knows it was played.
        model.lyricsToPlayer()
        assertEquals(true, model.uiState.player?.played)
    }

    @Test
    fun theWordsOfTheSongHeardOpenOverItsOwnPlayerAsItsCardWould() {
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val heard = heardSong()
        // The song plays in an app that names it, and its player is open.
        val playback = FakePlayback().apply {
            appPlaying[station.app] = MutableStateFlow(following(app = station.app))
            playing.value = following()
            onThePhone = Heard.Song(heard.metadata, null, 0, SystemClock.elapsedRealtime())
        }
        val model = radioModel(EarsOnThePhone(heard), playback, lyricsFinder = finder)
        model.openPlayingNow()
        idle()
        assertEquals(heard.metadata, model.uiState.player?.song)
        // Then it's paused there, and a station plays it, heard on its bar.
        playback.playing.value = following(playing = false)
        playback.onThePhone = null
        model.playingBarInSight(true)
        idle()
        assertEquals(heard, model.uiState.playingUnnamed?.heard)
        assertEquals(heard.metadata, model.uiState.player?.song)
        // Its words open over its player, which stays under them, as its card does.
        model.listen(lyrics = true)
        idle()
        assertEquals("Fake Song", model.uiState.lyricsFor?.title)
        assertEquals(heard.metadata, model.uiState.player?.song)
    }

    @Test
    fun aSongHeardPastTheEndOfWhatThePhonePlaysIsntFollowedThere() {
        // As report 162 went: what plays names no song, and is heard as a longer recording of it, at a place past its
        // own end. That place is in the other recording: the words followed there would light a line minutes off.
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val now = SystemClock.elapsedRealtime()
        val past = Heard.Song(MusicMetadata("Fake Song", "Fake Artist", lengthMs = 445_000), "1234", 331_000, now)
        // Heard where it can be, it's followed; heard by the microphone, as when it plays away, it may be another song nearby.
        // A live stream, which says it's 0 long, has no end to be past.
        data class Case(val heard: Heard.Song, val where: Place, val length: Long, val followed: Long?)
        val cases = listOf(
            Case(past, Place.PHONE, 236_000, null), Case(past.copy(offsetMs = 74_000), Place.PHONE, 236_000, 74_000),
            Case(past, Place.CAST, 236_000, 331_000), Case(past, Place.PHONE, 0, 331_000)
        )
        for ((heard, where, length, followed) in cases) {
            val playback = FakePlayback().apply { playing.value = following(app = station.app).copy(clock = PlaybackClock(74_000, now), durationMs = length) }
            val ears = EarsOnThePhone(heard).apply { heardNearby = heard }
            val model = radioModel(ears, playback, lyricsFinder = finder)
            playback.unnamed.value = station.copy(where = where)
            idle()
            model.playingBarInSight(true)
            idle()
            model.listen(lyrics = true)
            idle()
            assertEquals("$where ${heard.offsetMs} $length", "Fake Song", model.uiState.lyricsFor?.title)
            assertEquals("$where ${heard.offsetMs} $length", followed, model.uiState.following?.clock?.positionMs)
        }
    }

    @Test
    fun aPlaceHeardPastTheEndOfWhatThePhonePlaysDoesntHoldUpTheNextOneHeardInIt() {
        // As report 162 went, the first hearing is past the end of what plays, and isn't followed. The next, in what
        // plays, is where the song is: not a place far from the one not followed, to wait for a second hearing to agree.
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val now = SystemClock.elapsedRealtime()
        val past = Heard.Song(MusicMetadata("Fake Song", "Fake Artist", lengthMs = 445_000), "1234", 331_000, now)
        val playback = FakePlayback().apply { playing.value = following(app = station.app).copy(clock = PlaybackClock(74_000, now), durationMs = 236_000) }
        val ears = EarsOnThePhone(past).apply { heardNearby = past }
        val model = radioModel(ears, playback, lyricsFinder = finder)
        model.playingBarInSight(true)
        idle()
        model.listen(lyrics = true)
        idle()
        assertEquals("Fake Song", model.uiState.lyricsFor?.title)
        assertNull(model.uiState.following)
        ears.answers = listOf(Heard.Song(MusicMetadata("Fake Song", "Fake Artist", lengthMs = 236_000), "1234", 79_000, SystemClock.elapsedRealtime()))
        model.listenAlong()
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        val at = model.uiState.following?.clock?.positionAt(SystemClock.elapsedRealtime())
        assertTrue("$at", at != null && at in 79_000L..100_000L)
    }

    @Test
    fun aPlaceHeardPastTheEndOfWhatThePhonePlaysIsFollowedWhereTimedWordsWithNoLengthGo() {
        // Words with no recording length can still follow a place before their last line, past the end of a 200 s
        // radio edit. A place far past the last line of a shorter sheet isn't followed.
        // One at the very end of the edit is still in it.
        val now = SystemClock.elapsedRealtime()
        for ((lastLine, at, followed) in listOf(Triple("05:20.00", 260_000L, 260_000L), Triple("00:20.00", 260_000L, null), Triple("00:20.00", 200_000L, 200_000L))) {
            val words = """[{"trackName":"Fake Song","artistName":"Fake Artist","syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[$lastLine] Three"}]"""
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") words else "") }
            val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
            val heard = Heard.Song(MusicMetadata("Fake Song", "Fake Artist"), "1234", at, now)
            val playback = FakePlayback().apply { playing.value = following(app = station.app).copy(clock = PlaybackClock(200_000, now), durationMs = 200_000) }
            val ears = EarsOnThePhone(heard).apply { heardNearby = heard }
            val model = radioModel(ears, playback, lyricsFinder = finder)
            idle()
            model.playingBarInSight(true)
            idle()
            model.listen(lyrics = true)
            idle()
            assertEquals("$lastLine $at", listOf("One", "Two", "Three"), model.uiState.lyricLines.map { it.text })
            assertEquals("$lastLine $at", followed, model.uiState.following?.clock?.positionMs)
        }
    }

    private fun followRadioEditWithWords(words: String, heard: Heard.Song, ears: EarsOnThePhone): MainViewModel {
        val answer = """[{"trackName":"Fake Song","artistName":"Fake Artist","syncedLyrics":"$words"}]"""
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") answer else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val playback = FakePlayback().apply {
            playing.value = following(app = station.app).copy(clock = PlaybackClock(190_000, SystemClock.elapsedRealtime()), durationMs = 200_000)
        }
        ears.heardNearby = heard
        val model = radioModel(ears, playback, lyricsFinder = finder)
        model.playingBarInSight(true)
        idle()
        model.listen(lyrics = true)
        idle()
        assertEquals("Fake Song", model.uiState.lyricsFor?.title)
        return model
    }

    private fun litRadioLineIndex(model: MainViewModel): Int? = model.uiState.run {
        val at = following?.takeIf { it.timingKnown }?.clock?.positionAt(SystemClock.elapsedRealtime()) ?: return null
        SyncedLyrics.indexAt(lyricLines, at, byEar = false).takeIf { it >= 0 }
    }

    private fun litRadioLine(model: MainViewModel): String? =
        litRadioLineIndex(model)?.let { model.uiState.lyricLines[it].text }

    @Test
    fun theLastTimedLineOfWordsWithNoLengthIsLitWhileItsSungPastTheEndOfAnEdit() {
        val heard = heardSong(lengthMs = null, offsetMs = 255_000)
        val model = followRadioEditWithWords("""[00:10] One\n[04:10] Last""", heard, EarsOnThePhone(heard))
        assertEquals("Last", litRadioLine(model))
    }

    @Test
    fun theOnlyTimedLineOfWordsWithNoLengthStaysLitPastTheEndOfAnEdit() {
        val heard = heardSong(lengthMs = null, offsetMs = 205_000)
        val model = followRadioEditWithWords("[03:15] Only", heard, EarsOnThePhone(heard))
        assertEquals("Only", litRadioLine(model))
    }

    @Test
    fun theLastTimedLineOfWordsWithNoLengthStaysLitThroughAnOutroButNotFarPastIt() {
        val words = """[00:10] One\n[04:10] Last"""
        val outro = heardSong(lengthMs = null, offsetMs = 280_000)
        assertEquals("Last", litRadioLine(followRadioEditWithWords(words, outro, EarsOnThePhone(outro))))
        val past = heardSong(lengthMs = null, offsetMs = 280_001)
        assertNull(litRadioLine(followRadioEditWithWords(words, past, EarsOnThePhone(past))))
    }

    @Test
    fun aClockThatPlayedIntoTheLastTimedLineStillWaitsForTwoFarHearings() {
        val heard = heardSong(lengthMs = null, offsetMs = 249_000)
        val ears = EarsOnThePhone(heard)
        val model = followRadioEditWithWords("""[00:10] One\n[04:10] Last""", heard, ears)
        assertEquals("One", litRadioLine(model))
        ears.answers = listOf(heardSong(lengthMs = null, offsetMs = 79_000))
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("One far hearing", "Last", litRadioLine(model))
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("Two agreeing hearings", "One", litRadioLine(model))
    }

    @Test
    fun aLastLineMovedLaterCanStillBeFollowedAndWaitsForTwoFarHearings() {
        val heard = heardSong(lengthMs = null, offsetMs = 274_000)
        val ears = EarsOnThePhone(heard)
        val model = followRadioEditWithWords("""[00:50] One\n[04:10] Last""", heard, ears)
        assertEquals(1, litRadioLineIndex(model))
        model.nudgeSync(40_000)
        assertEquals(290_000L, model.uiState.lyricLines.last().timeMs)
        pass(2 * MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("At the moved line", 1, litRadioLineIndex(model))
        ears.answers = listOf(heardSong(lengthMs = null, offsetMs = 100_000))
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("One far hearing", 1, litRadioLineIndex(model))
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("Two agreeing hearings", 0, litRadioLineIndex(model))
    }

    @Test
    fun aLastLineMovedEarlierDoesNotHoldUpAValidHearing() {
        val heard = heardSong(lengthMs = null, offsetMs = 260_000)
        val ears = EarsOnThePhone(heard)
        val model = followRadioEditWithWords("""[00:50] One\n[04:10] Last""", heard, ears)
        assertEquals(1, litRadioLineIndex(model))
        model.nudgeSync(-40_000)
        assertEquals(210_000L, model.uiState.lyricLines.last().timeMs)
        assertNull("Past the moved line and its outro", litRadioLineIndex(model))
        ears.answers = listOf(heardSong(lengthMs = null, offsetMs = 79_000))
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals("First valid hearing", 0, litRadioLineIndex(model))
    }

    @Test
    fun wordsTimedAnewAreFollowedWhereTheyNowGo() {
        // The remix's own words end at 20 s, so a place heard at 260 s, past the end of the 200 s radio edit that plays,
        // isn't followed. Two copies under the song's bare name agree the lines are 280 s later: timed anew by them,
        // the words go past that place, so they follow it there and then, not once the song's heard again. The copies
        // are matched only once the song's been heard along with the words shown, as when they take a while to answer.
        val now = SystemClock.elapsedRealtime()
        fun answer(title: String, shiftS: Int) = listOf(0, 10, 20).zip(listOf("One", "Two", "Three")) { at, line ->
            "[%02d:%02d.00] %s".format(java.util.Locale.ROOT, (at + shiftS) / 60, (at + shiftS) % 60, line)
        }.joinToString("\\n").let { """{"trackName":"$title","artistName":"Fake Artist","syncedLyrics":"$it"}""" }
        fake.handler = { request ->
            val title = request.url.queryParameter("track_name")
            FakeSpotify.html(
                request,
                when {
                    request.url.host != "lrclib.net" -> ""
                    title == "Fake Song (2018 Remix)" -> "[${answer("Fake Song (2018 Remix)", 0)}]"
                    title == "Fake Song" -> "[${answer("Fake Song", 280)},${answer("Fake Song", 281)}]"
                    else -> "[]"
                }
            )
        }
        lateinit var model: MainViewModel
        val held = mutableListOf<Runnable>()
        val matching = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext) = model.uiState.lyricLines.isNotEmpty()
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held += block
            }
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = matching)
        val heard = Heard.Song(MusicMetadata("Fake Song (2018 Remix)", "Fake Artist"), "1234", 260_000, now)
        val playback = FakePlayback().apply { playing.value = following(app = station.app).copy(clock = PlaybackClock(200_000, now), durationMs = 200_000) }
        val ears = EarsOnThePhone(heard).apply { heardNearby = heard }
        model = radioModel(ears, playback, lyricsFinder = finder)
        idle()
        model.playingBarInSight(true)
        idle()
        model.listen(lyrics = true)
        idle()
        assertEquals(0L, model.uiState.lyricLines.first().timeMs)
        assertNull(model.uiState.following)
        while (held.isNotEmpty()) held.removeAt(0).run()
        idle()
        assertEquals(280_000L, model.uiState.lyricLines.first().timeMs)
        assertEquals(260_000L, model.uiState.following?.clock?.positionMs)
    }

    @Test
    fun aPlaceHeardPastTheEndOfWhatThePhonePlaysIsFollowedOnlyWhereTheWordsAre() {
        // A radio edit, 200 s, of the 330 s recording the words are timed for, heard there 60 s ahead of the edit: past its
        // end, the place is still in the words, so they follow it. Words for a 236 s recording, as in report 162, end
        // before that place, so they don't.
        val now = SystemClock.elapsedRealtime()
        for ((wordsSeconds, followed) in listOf(330 to 260_000L, 236 to null)) {
            val words = """[{"trackName":"Fake Song","artistName":"Fake Artist","duration":$wordsSeconds,"syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[00:20.00] Three"}]"""
            fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") words else "") }
            val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
            val heard = Heard.Song(MusicMetadata("Fake Song", "Fake Artist", lengthMs = wordsSeconds * 1000L), "1234", 260_000, now)
            val playback = FakePlayback().apply { playing.value = following(app = station.app).copy(clock = PlaybackClock(200_000, now), durationMs = 200_000) }
            val ears = EarsOnThePhone(heard).apply { heardNearby = heard }
            val model = radioModel(ears, playback, lyricsFinder = finder)
            idle()
            model.playingBarInSight(true)
            idle()
            model.listen(lyrics = true)
            idle()
            assertEquals("$wordsSeconds s", listOf("One", "Two", "Three"), model.uiState.lyricLines.map { it.text })
            assertEquals("$wordsSeconds s", followed, model.uiState.following?.clock?.positionMs)
        }
    }

    @Test
    fun aStationsButtonsFollowItsAppAsItPausesAndPlays() {
        val playback = FakePlayback()
        playback.playing.value = Following(PlaybackClock(1_000, 0, playing = true), "VRadio", canSeek = false)
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertEquals(true, model.uiState.playingUnnamed?.following?.clock?.playing)
        playback.playing.value = Following(PlaybackClock(2_000, 0, playing = false), "VRadio", canSeek = false)
        idle()
        assertEquals(false, model.uiState.playingUnnamed?.following?.clock?.playing)
    }

    @Test
    fun aSongIsOfferedAsSoonAsItsAppNamesItBeforeItSaysHowItPlays() {
        val playback = FakePlayback()
        playback.playing.value = following()
        playback.said = CompletableDeferred()
        val model = playingModel(playback, open = false)
        assertEquals(song, model.uiState.playingNow?.song)
        assertNull(model.uiState.playingNow?.following)
        // The next song it names is offered at once too, though the app is yet to say how either plays.
        val next = MusicMetadata("Moon", "Luna")
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        idle()
        assertEquals(next, model.uiState.playingNow?.song)
        playback.said?.complete(Unit)
        idle()
        assertNotNull(model.uiState.playingNow?.following)
    }

    @Test
    fun anotherStationIsNotShownAsTheLastWasFollowedTillItsAppSaysHowItIs() {
        val playback = FakePlayback()
        playback.playing.value = Following(PlaybackClock(1_000, 0, playing = true), "VRadio", canSeek = false)
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertEquals(true, model.uiState.playingUnnamed?.following?.clock?.playing)
        // Another station, whose app takes a moment to say how it plays.
        val other = Unnamed("com.example.radio", "Fake Radio", "Fake FM")
        playback.said = CompletableDeferred()
        playback.unnamed.value = other
        idle()
        assertEquals(other, model.uiState.playingUnnamed?.playing)
        assertNull(model.uiState.playingUnnamed?.following)
        playback.said?.complete(Unit)
        idle()
        assertEquals(true, model.uiState.playingUnnamed?.following?.clock?.playing)
    }

    @Test
    fun anOpenStationPlayerStopsOfferingTransportWhenTheSameStationLosesState() {
        val state = MutableStateFlow<Following?>(following(app = station.app))
        val playback = FakePlayback().apply { appPlaying[station.app] = state }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        model.peekPlayingUnnamed()
        idle()
        assertEquals(true, model.uiState.player?.following?.clock?.playing)

        state.value = null
        playback.unnamed.value = station.copy(reportsState = false)
        idle()
        assertNull(model.uiState.player?.following)
        model.playerPlayPause()
        assertTrue(playback.appsPlayed.isEmpty())
        assertTrue(playback.plays.isEmpty())
        assertEquals(true, model.uiState.player?.stationOnly)
        assertEquals(station.played.title, model.uiState.player?.song?.title)
    }

    @Test
    fun aStaleQueueActionCannotControlAReadOnlyStationPlayer() {
        val state = MutableStateFlow<Following?>(following(app = station.app, upNext = listOf(Queued("Next song", "Band", id = 7))))
        val playback = FakePlayback().apply { appPlaying[station.app] = state }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        model.peekPlayingUnnamed()
        idle()
        assertEquals(listOf(7L), model.uiState.player?.following?.upNext?.mapNotNull { it.id })

        state.value = null
        playback.unnamed.value = station.copy(reportsState = false)
        idle()
        assertEquals(true, model.uiState.player?.stationOnly)
        model.playerPlayQueued(7, 0)
        model.playerPlayLater(0)
        assertTrue(playback.queuedPlayed.isEmpty())
    }

    @Test
    fun aReadOnlyStationWithoutAnAppLabelUsesItsPackageName() {
        val playback = FakePlayback()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        playback.unnamed.value = station.copy(label = null, reportsState = false)
        idle()
        model.peekPlayingUnnamed()
        idle()
        assertEquals(station.app, model.uiState.player?.stationAppLabel)
        assertEquals(true, model.uiState.player?.stationOnly)
    }

    @Test
    fun sameNamedStationsFollowTheNewAppAndOnlyWhenItReportsState() {
        val other = station.copy(app = "com.example.radio", label = "Other Radio")
        val playback = FakePlayback().apply {
            appPlaying[station.app] = MutableStateFlow(following(app = station.app))
            appPlaying[other.app] = MutableStateFlow(following(app = other.app))
        }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertEquals(station.app, model.uiState.playingUnnamed?.following?.appPackage)

        playback.unnamed.value = other
        idle()
        assertEquals(other.app, model.uiState.playingUnnamed?.following?.appPackage)

        playback.unnamed.value = other.copy(reportsState = false)
        idle()
        assertNull(model.uiState.playingUnnamed?.following)
        assertEquals(false, model.uiState.playingUnnamed?.canControl)

        playback.unnamed.value = other
        idle()
        assertEquals(other.app, model.uiState.playingUnnamed?.following?.appPackage)
    }

    @Test
    fun aStationBackAfterASongPlayedOverItIsNotShownAsItWasTillItsAppSaysHowItIs() {
        val playback = FakePlayback()
        val radio = MutableStateFlow<Following?>(Following(PlaybackClock(1_000, 0, playing = true), "VRadio", canSeek = false))
        playback.appPlaying[station.app] = radio
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertEquals(1_000L, model.uiState.playingUnnamed?.following?.clock?.positionMs)
        // A song plays over it, the station's paused behind it, then the song's app is closed: nothing's left on the bar.
        playback.playing.value = following()
        playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
        idle()
        radio.value = Following(PlaybackClock(5_000, 0, playing = false), "VRadio", canSeek = false)
        playback.playing.value = null
        playback.onThePhone = null
        idle()
        assertNull(model.uiState.playingUnnamed)
        // Played again, its app takes a moment to say how it plays: it isn't shown as it was before the song.
        playback.said = CompletableDeferred()
        radio.value = Following(PlaybackClock(5_000, 0, playing = true), "VRadio", canSeek = false)
        idle()
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        assertNull(model.uiState.playingUnnamed?.following)
        playback.said?.complete(Unit)
        idle()
        assertEquals(5_000L, model.uiState.playingUnnamed?.following?.clock?.positionMs)
    }

    private fun stationAt(positionMs: Long, playing: Boolean) =
        Following(PlaybackClock(positionMs, 0, playing = playing), station.label, canSeek = false, appPackage = station.app)

    /** A model on [station] playing, with its bar in sight, which [ears] named nothing in. */
    private fun stationPlaying(ears: EarsOnThePhone, playback: FakePlayback = FakePlayback()): MainViewModel {
        playback.playing.value = stationAt(1_000, playing = true)
        return radioModel(ears, playback).also { it.playingBarInSight(true); idle() }
    }

    private fun FakePlayback.pauses() {
        playing.value = stationAt(2_000, playing = false)
        idle()
    }

    @Test
    fun aPausedStationStaysOnTheBarWithItsButtonsAndIsntListenedToTillItPlaysAgain() {
        val ears = EarsOnThePhone(heardSong(), Heard.Nothing)
        val playback = FakePlayback()
        val model = stationPlaying(ears, playback)
        assertEquals(1, ears.asked.size)
        assertEquals(heardSong().metadata, model.uiState.playingUnnamed?.heard?.metadata)
        // Paused from its app, or the bar: it stays, with Play, as a paused song does. The song heard in it isn't known now.
        playback.pauses()
        assertEquals(PlayingUnnamed(station, following = playback.playing.value), model.uiState.playingUnnamed)
        assertNull(model.uiState.playingNow)
        // Nothing plays to hear, however long it's paused.
        pass(MainViewModel.BY_EAR_LATEST_MS * 2)
        assertEquals(1, ears.asked.size)
        // Its Play asks its app, by package.
        model.playingNowPlayPause()
        assertEquals(listOf(true), playback.plays)
        assertEquals(listOf<String?>(station.app), playback.playedApps)
        // Played again, it's listened to at once.
        playback.playing.value = stationAt(2_000, playing = true)
        idle()
        assertEquals(2, ears.asked.size)
        assertEquals(true, model.uiState.playingUnnamed?.following?.clock?.playing)
    }

    @Test
    fun aPausedStationItsAppNoLongerHasLeavesTheBar() {
        val playback = FakePlayback()
        val model = stationPlaying(EarsOnThePhone(Heard.Nothing), playback)
        playback.pauses()
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        // Stopped, as a song's app stops it, the app has nothing to play on.
        playback.unnamed.value = null
        playback.playing.value = null
        idle()
        assertNull(model.uiState.playingUnnamed)
    }

    @Test
    fun aSongPlayedSinceTakesAPausedStationsPlaceEvenOnceItsPausedToo() {
        val radio = MutableStateFlow<Following?>(stationAt(1_000, playing = true))
        val playback = FakePlayback().apply { appPlaying[station.app] = radio }
        val model = stationPlaying(EarsOnThePhone(Heard.Nothing), playback)
        radio.value = stationAt(2_000, playing = false)
        idle()
        val spotify = MusicService.SPOTIFY.packageName
        val song = MusicMetadata("Other Fake Song", "Fake Artist")
        playback.playing.value = following(app = spotify)
        playback.onThePhone = Heard.Song(song, null, 0, SystemClock.elapsedRealtime(), app = spotify)
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
        assertNull(model.uiState.playingUnnamed)
        // Paused too, the song stays, as it played last; the station doesn't come back.
        playback.playing.value = following(playing = false, app = spotify)
        playback.onThePhone = null
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
        assertNull(model.uiState.playingUnnamed)
    }

    @Test
    fun aPausedStationIsAskedOfItsAppAgainOnceCrosstuneIsBack() {
        val playback = FakePlayback()
        val model = stationPlaying(EarsOnThePhone(Heard.Nothing), playback)
        playback.pauses()
        // Left and back: its app isn't said to play it, so it's asked whether it still has it.
        val watching = model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(PlayingUnnamed(station, following = playback.playing.value), model.uiState.playingUnnamed)
        watching.cancel()
    }

    @Test
    fun aStationsButtonsAskItsAppByPackageOnTheBarAndInItsPlayer() {
        val playback = FakePlayback()
        val model = stationPlaying(EarsOnThePhone(Heard.Nothing), playback)
        playback.unnamed.value = station.copy(session = 41)
        playback.playing.value = Following(
            PlaybackClock(1_000, 0, playing = true), "VRadio", canSeek = true, canSkipNext = true, shuffle = false, repeat = Repeat.OFF, like = AppAction("like", "Like", 0), session = 41
        )
        idle()
        model.playingNowPlayPause()
        model.playingNowSkip()
        model.peekPlayingUnnamed()
        idle()
        model.playerPlayPause()
        model.playerSkip(true)
        model.playerShuffle()
        model.playerRepeat()
        model.playerLike()
        model.playerPlayQueued(3, 41)
        model.playerSeek(1_000)
        assertEquals(listOf<String?>(station.app, station.app), playback.playedApps)
        assertEquals(List<String?>(6) { station.app }, playback.controlledApps)
        assertEquals(listOf<String?>(station.app), playback.seekedApps)
        assertTrue(41 in playback.followedSessions)
        assertEquals(listOf<Int?>(41, 41), playback.playedSessions)
        assertEquals(List<Int?>(5) { 41 }, playback.controlledSessions)
        assertEquals(listOf<Int?>(41), playback.queuedSessions)
        assertEquals(listOf<Int?>(41), playback.controlSeekSessions)
        // Closed, what it asked is no longer watched for the app's answer.
        assertEquals(0, playback.asksForgotten)
        model.closePlayer()
        assertEquals(1, playback.asksForgotten)
        // Crosstune gone, nothing it asked is watched either.
        model.onClearedForTest()
        assertEquals(2, playback.asksForgotten)
    }

    @Test
    fun theWordsOfAStationsSongStillHearWhatThePhonePlaysAfterALinkIsOnlyHandedOn() {
        // Links go straight to YouTube Music.
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).commit()
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears, lyricsFinder = finder)
        model.playingBarInSight(true)
        idle()
        model.listen(lyrics = true)
        idle()
        val song = model.uiState.lyricsFor
        assertEquals("Fake Song", song?.title)
        // A link only handed on leaves the words floating, and how they're kept in time, as they were.
        model.resolveIncoming("see https://soundcloud.com/discover.", keepWords = true)
        idle()
        assertEquals(song, model.uiState.lyricsFor)
        // Still listening along with them, after its pause, it's what the phone plays that's heard, never the room.
        val asked = ears.asked.size
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertTrue(ears.asked.size > asked)
        assertEquals(0, ears.nearby)
    }

    @Test
    fun theWordsOfWhatsPlayingAreTheSongHeardOnTheBarFirstThenThePhonesOwnSound() {
        fake.handler = { request -> FakeSpotify.html(request, "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears, lyricsFinder = finder)
        model.playingBarInSight(true)
        idle()
        // Still on: its words, named with no listen again. Listening along with them hears what the phone plays,
        // its own sound first, never the microphone alone, which hears the room too: see SongListenerTest.
        model.listen(lyrics = true)
        idle()
        assertEquals("Fake Song", model.uiState.lyricsFor?.title)
        assertTrue(model.uiState.linkText, model.uiState.linkText.endsWith("/song/1234"))
        assertEquals(0, ears.nearby)
        model.dismissLyrics()
        // Over, it's what the phone plays that's heard, the same way.
        model.playingBarInSight(false)
        pass(151_000)
        val asked = ears.asked.size
        model.listen(lyrics = true)
        idle()
        assertTrue(ears.asked.size > asked)
        assertEquals(0, ears.nearby)
        // A song named nearby is listened along with by the microphone, as before.
        ears.heardNearby = heardSong()
        model.listen()
        idle()
        model.showLyrics()
        model.listenAlong()
        idle()
        assertTrue(ears.nearby > 1)
        // With no app playing, the microphone hears what's nearby.
        val nothing = EarsOnThePhone(heardSong())
        model(playback = FakePlayback().apply { access = true }, listener = nothing).listen(lyrics = true)
        idle()
        assertEquals(1, nothing.nearby)
        assertTrue(nothing.asked.isEmpty())
    }

    @Test
    fun aStationKeepsTheBarsButtonsAndItsPlayerWithNothingThatTakesItForASong() {
        val playback = FakePlayback()
        val ears = EarsOnThePhone(Heard.Nothing)
        val vradio = following(app = station.app, skipNext = true)
        playback.playing.value = vradio
        val model = radioModel(ears, playback)
        // Followed in its app, as a song is.
        assertEquals(PlayingUnnamed(station, following = vradio), model.uiState.playingUnnamed)
        assertEquals(station.played, playback.followed.last())
        assertEquals(station.app, playback.followedApps.last())
        // The bar's buttons pause it and skip, as for a song.
        model.playingNowPlayPause()
        model.playingNowSkip()
        assertEquals(listOf(false), playback.plays)
        assertEquals(listOf(true), playback.skips)
        // A swipe up, or a tap with no song heard, opens its player, with its buttons and where it is.
        model.peekPlayingUnnamed()
        idle()
        val player = checkNotNull(model.uiState.player)
        assertTrue(player.songless)
        assertEquals("RTP Antena 2", player.song.title)
        assertEquals(vradio, player.following)
        assertEquals("Spotify", player.byLine)
        // No card, words or link, and nothing kept in Recent.
        model.playerCard()
        model.playerMenu()
        model.playerLyrics()
        idle()
        assertNull(model.uiState.result)
        assertNull(model.uiState.lyricsFor)
        assertTrue(model.uiState.history.isEmpty())
        assertEquals(station.played, model.uiState.player?.song)
        // Skipped to the next station, the player takes it up, as it would the next song, its logo too. The app goes
        // on playing, so what it plays is still followed there: just not as the station before.
        val other = station.copy(name = "Fake FM", artworkUrl = "https://example.com/fake-fm.png")
        playback.unnamed.value = other
        idle()
        assertEquals(other.played, model.uiState.player?.song)
        assertEquals("https://example.com/fake-fm.png", model.uiState.player?.song?.artworkUrl)
        assertEquals(true, model.uiState.player?.songless)
        assertEquals(vradio, model.uiState.player?.following)
        // The bar's buttons follow it too, as the one before is no longer there to follow.
        assertEquals(PlayingUnnamed(other, following = vradio), model.uiState.playingUnnamed)
        // The app names the song: the player's on it, as a song.
        playback.unnamed.value = null
        playback.onThePhone = Heard.Song(song, null, app = station.app)
        idle()
        assertEquals(song, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        assertEquals(song.artist, model.uiState.player?.byLine)
    }

    @Test
    fun aSongPlayedOverAStationTakesItsPlaceOnTheBarOnceBothArePaused() {
        val playback = FakePlayback()
        val radio = MutableStateFlow<Following?>(following(app = station.app))
        playback.appPlaying[station.app] = radio
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        // The user plays a song in another app, over the station, then pauses the station behind it, then the song.
        playback.playing.value = following()
        playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
        radio.value = following(playing = false, app = station.app)
        idle()
        playback.playing.value = following(playing = false)
        playback.onThePhone = null
        idle()
        // The song keeps the bar: the station doesn't come back paused, though its app still has it.
        assertNull(model.uiState.playingUnnamed)
        assertEquals(song, model.uiState.playingNow?.song)
    }

    @Test
    fun practiceOutsideLyricsKeepsTheAppThatPlayedBefore() {
        val packageName = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, 4_000, SystemClock.elapsedRealtime(), app = packageName)
        }
        val model = model(playback = playback)
        idle()
        assertNull(model.uiState.lyricsFor)
        model.startPractice()
        idle()
        assertEquals(song, model.uiState.practice?.before?.song)
        assertEquals(packageName, model.uiState.practice?.before?.app)
    }

    @Test
    fun practiceOverTheWordsOfASongPlayingGoesBackToItInItsAppAndStopsRepeatingALine() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.repeatLine(0)
        assertEquals(0, model.uiState.repeating)
        // Another app's song is what the phone says plays, but the words follow the one their app plays.
        playback.onThePhone = Heard.Song(MusicMetadata("Elsewhere", "Other"), null, 4_000, SystemClock.elapsedRealtime(), app = "com.other")
        model.startPractice()
        idle()
        assertNull(model.uiState.repeating)
        assertEquals(song, model.uiState.practice?.before?.song)
        assertEquals("com.spotify", model.uiState.practice?.before?.app)
    }

    @Test
    fun practiceOverAnAdKeepsNothingToGoBackTo() {
        val playback = FakePlayback().apply {
            access = true
            playsAd = MusicService.SPOTIFY.packageName
        }
        val model = model(playback = playback)
        idle()
        model.startPractice()
        idle()
        assertNotNull(model.uiState.practice)
        assertNull(model.uiState.practice?.before)
    }

    @Test
    fun practiceOverAStationKeepsItToPlayOnAfter() {
        val playback = FakePlayback().apply { playing.value = following(app = station.app) }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        model.startPractice()
        idle()
        assertEquals(Before(station.played, 0, station.app, songless = true), model.uiState.practice?.before)
    }

    @Test
    fun practiceGoesBackToAStationCastOrOnThePhoneNotToASongOnAComputer() {
        // Cast to a speaker, it's what played.
        val cast = FakePlayback().apply { playing.value = following(app = station.app) }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), cast)
        cast.unnamed.value = station.copy(where = Place.ELSEWHERE)
        idle()
        assertEquals(true, model.uiState.playingUnnamed?.playing?.away)
        model.startPractice()
        idle()
        assertEquals(Before(station.played, 0, station.app, songless = true), model.uiState.practice?.before)
        // On the phone, with a song on a computer: the station's what the phone played.
        val both = FakePlayback().apply {
            playing.value = following(app = station.app)
            onThePhone = Heard.Song(MusicMetadata("Fake Song", "Fake Band"), null, app = "org.kde.kdeconnect_tp")
            songWhere = Place.ELSEWHERE
        }
        val other = radioModel(EarsOnThePhone(Heard.Nothing), both)
        other.startPractice()
        idle()
        assertEquals(Before(station.played, 0, station.app, songless = true), other.uiState.practice?.before)
    }

    @Test
    fun aStationOnThePhoneHasTheBarOverASongOnAComputerAsTheTimerAndPracticeHaveIt() {
        val computer = MusicMetadata("Fake Song", "Fake Band")
        val playback = FakePlayback().apply {
            playing.value = following(app = station.app)
            onThePhone = Heard.Song(computer, null, app = "org.kde.kdeconnect_tp")
            songWhere = Place.ELSEWHERE
        }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertNull(model.uiState.playingNow)
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        // Once the station's gone, the computer's song has the bar.
        playback.unnamed.value = null
        idle()
        assertEquals(computer, model.uiState.playingNow?.song)
        assertNull(model.uiState.playingUnnamed)
        // And the station back has it again.
        playback.unnamed.value = station
        idle()
        assertNull(model.uiState.playingNow)
        assertEquals(station, model.uiState.playingUnnamed?.playing)
    }

    @Test
    fun aStationCastToASpeakerHasItsBarAndButtonsButIsNeverListenedTo() {
        val ears = EarsOnThePhone(heardSong())
        val vradio = following(app = station.app, skipNext = true)
        val playback = FakePlayback().apply { playing.value = vradio }
        val model = radioModel(ears, playback)
        val away = station.copy(where = Place.ELSEWHERE)
        playback.unnamed.value = away
        model.playingBarInSight(true)
        idle()
        assertEquals(PlayingUnnamed(away, following = vradio), model.uiState.playingUnnamed)
        assertNull(model.uiState.playingNow)
        // Its sound isn't on the phone: nothing listens to it, however long it plays.
        pass(MainViewModel.BY_EAR_LATEST_MS * 2)
        assertTrue(ears.asked.isEmpty())
        assertEquals(0, ears.nearby)
        // Its buttons reach it by package, as a song's.
        model.playingNowPlayPause()
        model.playingNowSkip()
        assertEquals(listOf(false), playback.plays)
        assertEquals(listOf(true), playback.skips)
        assertEquals(listOf<String?>(station.app), playback.playedApps)
        assertEquals(listOf<String?>(station.app), playback.controlledApps)
        // Words asked for name what's nearby, not the phone's sound, which has none of it.
        model.listen(lyrics = true)
        idle()
        assertTrue(ears.asked.isEmpty())
        assertEquals(1, ears.nearby)
    }

    @Test
    fun aSongsPlayerIsntTakenUpByAStationAnotherAppPlays() {
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback)
        assertEquals(song, model.uiState.player?.song)
        // Spotify lets go of the song, and VRadio plays a station: no next song of Spotify's.
        playback.appPlaying[station.app] = MutableStateFlow(following(app = station.app))
        playback.playing.value = null
        playback.onThePhone = null
        playback.unnamed.value = station
        idle()
        assertEquals(song, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        // Spotify going on to one is.
        val file = Unnamed("com.spotify", "Spotify", "Fake Episode")
        playback.unnamed.value = file
        idle()
        assertEquals(file.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun aSongsPlayerIsntTakenUpByItsOwnAppNamingItByItsTitleAlone() {
        // Issue #1223, on the Samsung: YouTube without Premium played the song, stopped as Crosstune came back, and was
        // brought back over its ad, which it named by the song's title alone. The player took that for something new and
        // showed "Never Gonna Give You Up" over "YouTube", with no menu, through the ads and the song.
        val youTube = MusicService.YOUTUBE.packageName
        val video = MusicMetadata("Never Gonna Give You Up", "Rick Astley")
        val playback = FakePlayback().apply {
            access = true
            playing.value = following(app = youTube)
            onThePhone = Heard.Song(video, null, app = youTube)
        }
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        model.peekPlayingNow()
        idle()
        assertEquals(video, model.uiState.player?.song)
        playback.playing.value = null
        playback.onThePhone = null
        playback.unnamed.value = Unnamed(youTube, "YouTube", "Never Gonna Give You Up")
        idle()
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        // Once it names the song again, the player follows it there.
        playback.unnamed.value = null
        playback.playing.value = following(app = youTube)
        playback.onThePhone = Heard.Song(video, null, app = youTube)
        idle()
        assertEquals(video, model.uiState.player?.song)
        assertEquals(youTube, model.uiState.player?.following?.appPackage)
        // A video by another title, with no song named, is something new.
        val vlog = Unnamed(youTube, "YouTube", "Fake Vlog Day 3")
        playback.playing.value = null
        playback.onThePhone = null
        playback.unnamed.value = vlog
        idle()
        assertEquals(vlog.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    /** A model whose player is open on [video] from YouTube's now playing bar. */
    private fun youTubePlayer(playback: FakePlayback, video: MusicMetadata): MainViewModel {
        val youTube = MusicService.YOUTUBE.packageName
        playback.access = true
        playback.playing.value = following(app = youTube)
        playback.onThePhone = Heard.Song(video, null, app = youTube)
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        model.peekPlayingNow()
        idle()
        assertEquals(video, model.uiState.player?.song)
        return model
    }

    /** What YouTube says in place of a song during an ad. */
    private fun FakePlayback.youTubeNames(name: String?) {
        playing.value = null
        onThePhone = null
        unnamed.value = Unnamed(MusicService.YOUTUBE.packageName, "YouTube", name)
        idle()
    }

    @Test
    fun aSongsPlayerComesBackWhenYouTubeNamesItByItsTitleAloneAfterAnotherAd() {
        val youTube = MusicService.YOUTUBE.packageName
        val video = MusicMetadata("A Step in the Rain", "Test Band")
        val playback = FakePlayback()
        val model = youTubePlayer(playback, video)
        playback.youTubeNames(video.title)
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        playback.youTubeNames("Fake Ad Brand")
        assertEquals(true, model.uiState.player?.songless)
        playback.youTubeNames(video.title)
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        playback.unnamed.value = null
        playback.playing.value = following(app = youTube)
        playback.onThePhone = Heard.Song(video, null, app = youTube)
        idle()
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        assertEquals(youTube, model.uiState.player?.following?.appPackage)
    }

    @Test
    fun aSongsPlayerComesBackWhenYouTubeNamesItByItsTitleAloneAfterAnAdNamedNothing() {
        val video = MusicMetadata("A Step in the Rain", "Test Band")
        val playback = FakePlayback()
        val model = youTubePlayer(playback, video)
        playback.youTubeNames(null)
        assertEquals(true, model.uiState.player?.songless)
        playback.youTubeNames(video.title)
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
    }

    @Test
    fun aSongsPlayerGoesOnToItsSongNamedWithItsArtistAfterTwoAds() {
        val youTube = MusicService.YOUTUBE.packageName
        val video = MusicMetadata("A Step in the Rain", "Test Band")
        val playback = FakePlayback()
        val model = youTubePlayer(playback, video)
        playback.youTubeNames(video.title)
        playback.youTubeNames("Fake Ad Brand")
        assertEquals(true, model.uiState.player?.songless)
        playback.unnamed.value = null
        playback.playing.value = following(app = youTube)
        playback.onThePhone = Heard.Song(video, null, app = youTube)
        idle()
        assertEquals(video, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
    }

    @Test
    fun aSongsPlayerStaysOnANewVideoByAnotherTitleAfterAnAd() {
        val video = MusicMetadata("A Step in the Rain", "Test Band")
        val playback = FakePlayback()
        val model = youTubePlayer(playback, video)
        playback.youTubeNames("Fake Ad Brand")
        val vlog = Unnamed(MusicService.YOUTUBE.packageName, "YouTube", "Fake Vlog Day 3")
        playback.youTubeNames(vlog.name)
        assertEquals(vlog.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun onlyYouTubeNamingTheSongByItsTitleAloneKeepsThePlayerOnIt() {
        // Each of YouTube's apps names its song so over an ad. Another app's item by the song's title, as an untagged file
        // after the tagged one, or YouTube Music's, is what it plays, and so is what reports no state, which has no
        // transport to follow.
        val song = MusicMetadata("Intro", "Band A")
        fun playerAfter(next: Unnamed): PlayerState? {
            val playback = FakePlayback().apply {
                access = true
                playing.value = following(app = next.app)
                onThePhone = Heard.Song(song, null, app = next.app)
            }
            val model = model(playback = playback)
            model.viewModelScope.launch { model.watchPlayingNow() }
            idle()
            model.peekPlayingNow()
            idle()
            assertEquals(song, model.uiState.player?.song)
            playback.playing.value = null
            playback.onThePhone = null
            playback.unnamed.value = next
            idle()
            return model.uiState.player
        }
        for (app in MusicService.YOUTUBE.packageNames) {
            assertEquals(app, song, playerAfter(Unnamed(app, "YouTube", song.title))?.song)
        }
        val others = listOf("org.example.files", MusicService.YOUTUBE_MUSIC.packageName).map { Unnamed(it, "Files", song.title) } +
            Unnamed(MusicService.YOUTUBE.packageName, "YouTube", song.title, reportsState = false)
        for (next in others) {
            val player = playerAfter(next)
            assertEquals(next.toString(), next.played, player?.song)
            assertEquals(next.toString(), true, player?.songless)
        }
    }

    @Test
    fun aPlayerStopsFollowingWhenItsAppOnlyNamesTheSongByTitle() {
        val app = MusicService.YOUTUBE.packageName
        val video = MusicMetadata("Fake Song", "Fake Band")
        val clock = following(app = app)
        val playback = FakePlayback().apply {
            access = true
            playing.value = clock
            onThePhone = Heard.Song(video, null, app = app)
        }
        val source = object : PlaybackSource by playback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = playback.playing
        }
        val model = model(playback = source)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        model.peekPlayingNow()
        idle()
        assertEquals(clock, model.uiState.player?.following)

        // The app renames the item before the follow flow says it has lost the song.
        playback.onThePhone = null
        playback.unnamed.value = Unnamed(app, "YouTube", video.title)
        idle()
        playback.playing.value = null
        idle()

        assertEquals(video, model.uiState.player?.song)
        assertNull(model.uiState.player?.following)
    }

    @Test
    fun aSongsPlayerOpenedBeforeItsAppIsKnownIsTakenUpByWhatThatAppGoesOnTo() {
        // The bar has the song before any app is seen to play it: its player opens for no app.
        val playback = FakePlayback()
        val model = playingModel(playback)
        assertEquals(song, model.uiState.player?.song)
        assertNull(model.uiState.player?.app)
        // Then Spotify is seen to play it.
        playback.playing.value = following()
        idle()
        assertEquals("com.spotify", model.uiState.player?.following?.appPackage)
        // Spotify going on to an episode with no song named is the next one, as it's the app the song played in.
        val episode = Unnamed("com.spotify", "Spotify", "Fake Episode")
        playback.onThePhone = null
        playback.unnamed.value = episode
        idle()
        assertEquals(episode.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun aVideoThatDoesntSayItsMusicComesAfterASongCastOrOnAComputer() {
        // A video that doesn't say it's music says nothing a song could be read from, though it has a name.
        val vlog = Unnamed("com.google.android.youtube", "YouTube", "Fake Vlog Day 3", artist = "Fake Channel", said = false)
        val computer = MusicMetadata("Fake Song", "Fake Band")
        val playback = FakePlayback().apply {
            access = true
            unnamed.value = vlog
            unnamedAt = 2
            onThePhone = Heard.Song(computer, null, app = "org.kde.kdeconnect_tp")
            songWhere = Place.ELSEWHERE
        }
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(computer, model.uiState.playingNow?.song)
        assertNull(model.uiState.playingUnnamed)
        assertEquals(computer, (playback.whatPlays() as WhatPlays.Named).song.metadata)
        // A station is taken for what it says, and the phone's comes first.
        playback.unnamed.value = station
        idle()
        assertEquals(station, model.uiState.playingUnnamed?.playing)
        assertNull(model.uiState.playingNow)
    }

    @Test
    fun aStationsPlayerWhoseAppWentOnToAnotherHasTheAppPlayNeverSearchesForIt() {
        // An untitled file, whose app then stops on another, paused: nothing has the file to follow.
        val file = Unnamed("com.example.player", "Fake Player", null, artist = "<unknown>")
        val playback = FakePlayback().apply { playing.value = following(app = file.app) }
        val model = model(playback = playback.apply { access = true; unnamed.value = file })
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        model.peekPlayingUnnamed()
        idle()
        assertEquals(true, model.uiState.player?.songless)
        playback.playing.value = following(playing = false, app = file.app)
        playback.unnamed.value = Unnamed(file.app, "Fake Player", "Other.mp3", artist = "<unknown>")
        idle()
        assertNull(model.uiState.player?.following)
        model.playerPlayPause()
        idle()
        assertEquals(listOf(file.app), playback.appsPlayed.toList())
        assertTrue(playback.songsAsked.isEmpty())
    }

    @Test
    fun aSongsSleepTimerFollowsItInTheSessionItsPlayerFollows() {
        val playback = FakePlayback().apply { playing.value = following().copy(session = 7) }
        val scope = MainScope()
        val model = playingModel(playback, sleepTimer = SleepTimer(playback, scope))
        assertEquals(7, model.uiState.player?.following?.session)
        val followed = playback.followedSessions.size
        model.playerSleep(null)
        idle()
        assertEquals(listOf<Int?>(7), playback.followedSessions.drop(followed))
        scope.cancel()
    }

    @Test
    fun anotherSessionOfTheSameAppSayingTheSameStationIsTakenUpOnItsOwnSession() {
        val playback = FakePlayback()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        model.peekPlayingUnnamed()
        idle()
        assertEquals(station.played, model.uiState.player?.song)
        assertNull(model.uiState.player?.session)
        playback.unnamed.value = station.copy(session = 9)
        idle()
        assertEquals(9, model.uiState.player?.session)
    }

    @Test
    fun theSameSessionSayingTheSameStationAgainKeepsItsPlayerOnIt() {
        val playback = FakePlayback()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        playback.unnamed.value = station.copy(session = 9)
        idle()
        val followed = playback.followed.size
        model.peekPlayingUnnamed()
        idle()
        assertEquals(9, model.uiState.player?.session)
        // Followed once, not opened again on the station it's already on.
        assertEquals(followed + 1, playback.followed.size)
        // Only where it plays changed: the same session on the same station, with nothing new to follow.
        playback.unnamed.value = station.copy(session = 9, where = Place.CAST)
        idle()
        assertEquals(followed + 1, playback.followed.size)
        assertEquals(9, model.uiState.player?.session)
    }

    @Test
    fun openingAnUnnamedPlayerFollowsItsSessionOnlyOnce() {
        val current = station.copy(session = 9)
        val playback = FakePlayback().apply {
            access = true
            unnamed.value = current
        }
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(current, model.uiState.playingUnnamed?.playing)

        // The session names the station but gives no clock. Opening it must not keep reopening it.
        val followed = playback.followedSessions.size
        model.peekPlayingUnnamed()
        idle()

        assertEquals(listOf(current.session), playback.followedSessions.drop(followed))
        assertEquals(current.played, model.uiState.player?.song)
        assertNull(model.uiState.player?.following)
    }

    @Test
    fun theBarFollowsTheNewSessionWhenAnAppStartsAnotherForTheSameStation() {
        val playback = FakePlayback()
        radioModel(EarsOnThePhone(Heard.Nothing), playback)
        idle()
        assertEquals(null, playback.followedSessions.last())
        // The old session is gone and the app made a new one: the bar must follow that one, or its buttons reach nothing.
        playback.unnamed.value = station.copy(session = 9)
        idle()
        assertEquals(9, playback.followedSessions.last())
    }

    @Test
    fun aStationsSleepTimerFollowsItInItsApp() {
        val playback = FakePlayback().apply { playing.value = following(app = station.app) }
        val scope = MainScope()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback, sleepTimer = SleepTimer(playback, scope))
        model.peekPlayingUnnamed()
        idle()
        // As the station, never as a song another app may have.
        val followed = playback.followed.size
        model.playerSleep(null)
        idle()
        assertEquals(listOf(station.played), playback.followed.drop(followed))
        assertEquals(listOf<String?>(station.app), playback.followedApps.drop(followed))
        // With no end, it waits for the station to stop.
        assertTrue(playback.plays.isEmpty())
        assertTrue(model.uiState.sleep != null)
        scope.cancel()
    }

    @Test
    fun aFileWithNoArtistKeepsItsPlayerAndIsFollowedByWhatItsAppHasForOne() {
        // A file with a title and "<unknown>" for its artist, followed in its app by both, as the app has them.
        val file = Unnamed("com.example.player", "Player", "Fake Song", artist = "<unknown>")
        val playback = FakePlayback().apply { access = true; unnamed.value = file }
        val model = model(playback = playback)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(MusicMetadata("Fake Song", "<unknown>", unnamed = true), playback.followed.last())
        model.openPlayingUnnamed()
        idle()
        assertEquals(true, model.uiState.player?.songless)
        assertEquals(MusicMetadata("Fake Song", "<unknown>", unnamed = true), playback.followed.last())
        assertEquals("com.example.player", playback.followedApps.last())
        // Its words aren't looked up, as "<unknown>" names no one.
        assertTrue(model.uiState.player?.lines.orEmpty().isEmpty())
    }

    /** Listens until it's stopped, and keeps each time it was, and whether it was let use the microphone. */
    private class LongEars(val closingMs: Long) : SongHearing {
        val asked = mutableListOf<Boolean>()
        var stopped = 0
        /** Whether the last listen by ear had closed the microphone when one was asked for by hand. */
        var closedFirst: Boolean? = null
        private var open = false
        override suspend fun listen(): Heard {
            closedFirst = !open
            return Heard.Nothing
        }
        override suspend fun listenToPlaying(byMicrophone: Boolean): Heard {
            asked += byMicrophone
            open = true
            try {
                awaitCancellation()
            } finally {
                stopped++
                // Letting the microphone go takes a moment.
                withContext(NonCancellable) { delay(closingMs) }
                open = false
            }
        }
    }

    @Test
    fun aListenByHandWaitsForTheMicrophoneToBeLetGo() {
        val ears = LongEars(closingMs = 500)
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        model.listen()
        pass(1_000)
        assertEquals(1, ears.stopped)
        assertEquals(true, ears.closedFirst)
    }

    /** Ears that take [closingMs] to let go, and keep count of the most listens that ever had them at once. */
    private class SharedEars(val closingMs: Long) : SongHearing {
        var listens = 0
        var mostAtOnce = 0
        private var open = 0
        private suspend fun held(): Heard {
            listens++
            mostAtOnce = maxOf(mostAtOnce, ++open)
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(closingMs) }
                open--
            }
        }
        override suspend fun listen() = held()
        override suspend fun listenToPlaying(byMicrophone: Boolean) = held()
    }

    @Test
    fun aListenByHandHasTheEarsAloneThoughAnotherStationCameWhileTheLastListenLetGo() {
        val playback = FakePlayback()
        val ears = SharedEars(closingMs = 500)
        val model = radioModel(ears, playback)
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.listens)
        // Another station: the listen on the last one starts to let go, and a listen by hand comes meanwhile.
        // The listen by hand waits only on that last one; the next station's is put off till the bar's gone
        // from sight, which the listen by hand already said, so it never starts.
        playback.unnamed.value = station.copy(name = "Fake FM")
        model.listen()
        pass(2_000)
        assertTrue("listened by hand", ears.listens >= 2)
        assertEquals(1, ears.mostAtOnce)
    }

    @Test
    fun listeningAlongWaitsForTheListenByEarToLetGoAndTheListenByEarWaitsForItToStop() {
        val ears = LongEars(closingMs = 500)
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        // The words open while a listen by ear goes on: listening along waits till the microphone's let go.
        model.listenAlong()
        pass(1_000)
        assertEquals(1, ears.stopped)
        assertEquals(true, ears.closedFirst)
        // Listening along has it meanwhile: naming by ear waits till it's done, then goes on.
        pass(MainViewModel.BY_EAR_LATEST_MS)
        assertEquals(1, ears.asked.size)
        model.pauseListeningAlong()
        idle()
        assertEquals(2, ears.asked.size)
    }

    @Test
    fun aSongAnotherAppPausedIsNotOfferedOverAStationPlaying() {
        val playback = FakePlayback()
        val model = playingModel(playback, open = false)
        assertEquals(song, model.uiState.playingNow?.song)
        // Spotify pauses, and keeps its song; VRadio starts.
        playback.playing.value = following(playing = false)
        playback.onThePhone = null
        // VRadio's followed apart from Spotify, which has the song paused.
        playback.appPlaying[station.app] = MutableStateFlow(null)
        playback.unnamed.value = station
        idle()
        assertNull(model.uiState.playingNow)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
        // VRadio stops: the paused song is offered again.
        playback.unnamed.value = null
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
    }

    @Test
    fun aStationStartingHidesAPausedSongThoughTheSongsAppSaysNothingNew() {
        // Android tells of a change only in the app it's in: Spotify, which has the song paused, says nothing as VRadio starts.
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = "com.spotify")
        }
        val source = object : PlaybackSource by playback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = playback.follow(song, app, session).distinctUntilChanged()
        }
        val model = model(playback = source)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        playback.playing.value = following(playing = false)
        playback.onThePhone = null
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
        playback.appPlaying[station.app] = MutableStateFlow(null)
        playback.unnamed.value = station
        idle()
        assertNull(model.uiState.playingNow)
        assertEquals(PlayingUnnamed(station), model.uiState.playingUnnamed)
    }

    @Test
    fun aSongAnotherAppPausedKeepsItsBarOverWhatSaysNothingASongCouldBeReadFrom() {
        val vlog = Unnamed("com.google.android.youtube", "YouTube", "Fake Vlog Day 3", artist = "Fake Channel", said = false)
        val untitled = Unnamed("com.example.player", "Fake Player", null)
        listOf(vlog, untitled).forEach { other ->
            val playback = FakePlayback()
            val model = playingModel(playback, open = false)
            // Spotify pauses, and keeps its song; a vlog, or a file with no title, starts in another app.
            playback.playing.value = following(playing = false)
            playback.onThePhone = null
            playback.appPlaying[other.app] = MutableStateFlow(following(app = other.app))
            playback.unnamed.value = other
            idle()
            // The bar keeps the paused song, to play again.
            assertEquals(other.name, song, model.uiState.playingNow?.song)
            assertEquals(false, model.uiState.playingNow?.following?.clock?.playing)
        }
    }

    @Test
    fun lookingUpTheWordsOfASongHeardDoesNotHoldTheNextListen() {
        var asked = 0
        fake.handler = { request ->
            // The lookup takes 10 s, all on its first ask.
            if (asked++ == 0) ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
            FakeSpotify.html(request, "")
        }
        // Answered on the main thread, so the lookup is done when the looper idles, with no real clock in it.
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val heardAt = SystemClock.elapsedRealtime()
        // 5 s of the song left: listened to again as soon as it ever is after a song.
        val ears = EarsOnThePhone(heardSong(offsetMs = 195_000))
        radioModel(ears, lyricsFinder = finder).playingBarInSight(true)
        idle()
        assertEquals(1, ears.asked.size)
        assertTrue("the words were looked for", asked > 0)
        assertEquals(heardAt + 10_000, SystemClock.elapsedRealtime())
        pass(heardAt + MainViewModel.BY_EAR_SOONEST_MS - SystemClock.elapsedRealtime() - 500)
        assertEquals(1, ears.asked.size)
        pass(1_000)
        assertEquals(2, ears.asked.size)
    }

    @Test
    fun theWordsOfASongHeardAreLookedForNoMoreOnceAnotherSongIsHeard() {
        val asked = mutableListOf<String>()
        // Every place is busy, so a lookup asks again after each pause, on the test's clock, till it gives up.
        fake.handler = { request ->
            asked += request.url.toString()
            FakeSpotify.html(request, "", code = 503)
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 2_000, matching = Dispatchers.Main)
        val playback = FakePlayback()
        val other = Heard.Song(MusicMetadata("Other Fake Song", "Other Fake Band", lengthMs = 200_000), "5678", 50_000, null)
        val ears = EarsOnThePhone(heardSong(), other)
        radioModel(ears, playback, lyricsFinder = finder).playingBarInSight(true)
        idle()
        val first = { asked.count { "Other" !in it } }
        assertTrue("the first song's words were looked for", first() > 0)
        // Another station, and another song heard on it at once, before the first song's lookup is done.
        playback.unnamed.value = station.copy(name = "Fake FM")
        idle()
        assertEquals(2, ears.asked.size)
        assertTrue("the second song's words were looked for", asked.any { "Other" in it })
        val then = first()
        pass(LyricsFinder.TOTAL_TIMEOUT_MS)
        assertEquals(then, first())
    }

    @Test
    fun listeningByHandStopsListeningByEar() {
        val ears = EarsOnThePhone(heardSong())
        val model = radioModel(ears)
        model.playingBarInSight(true)
        idle()
        model.listen()
        idle()
        pass(MainViewModel.BY_EAR_LATEST_MS)
        assertEquals(1, ears.asked.size)
    }

    @Test
    fun silenceIsNoSongFoundAndOnlyShazamBeingOutOfReachOpensAnotherApp() {
        val effects = mutableListOf<Effect>()
        val silent = EarsOnThePhone(Heard.Nothing)
        val model = radioModel(silent)
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.listen()
        idle()
        assertEquals(AppError.NO_MATCH, model.uiState.error)
        assertTrue(effects.isEmpty())
        // Shazam failing to answer is the other case: another app is opened to name it (#1095).
        silent.heardNearby = Heard.Failed(AppError.RECOGNITION_UNAVAILABLE)
        model.listen()
        idle()
        assertEquals(AppError.RECOGNITION_UNAVAILABLE, model.uiState.error)
        assertEquals(listOf<Effect>(Effect.RecognizeElsewhere), effects)
    }

    @Test
    fun withNoAccessNothingPlayingIsShown() {
        val playback = FakePlayback()
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        assertNotNull(model.uiState.playingUnnamed)
        playback.access = false
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertNull(model.uiState.playingUnnamed)
    }

    @Test
    fun theControlsOfAPlayerNotOpenDoNothing() {
        val playback = FakePlayback()
        val model = model(playback = playback)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.openPlayerApp()
        model.playerMenu()
        model.playerPlayPause()
        model.playerSkip(next = true)
        model.playerShuffle()
        model.playerRepeat()
        model.playerLike()
        model.playerPlayQueued(1, 0)
        model.playerPlayLater(0)
        model.playerMoveQueued(0, 1)
        model.playerCard()
        model.playerSeek(500)
        model.playerLyrics()
        model.playerSleep(null)
        model.playerSleep(5)
        model.playerSleepOff()
        idle()
        assertNull(model.uiState.player)
        assertTrue(effects.isEmpty())
        assertTrue(playback.songsAsked.isEmpty() && playback.plays.isEmpty() && playback.skips.isEmpty() && playback.seeks.isEmpty())
        assertTrue(playback.shuffled.isEmpty() && playback.repeated.isEmpty() && playback.queuedPlayed.isEmpty() && playback.liked == 0)
        assertNull(model.uiState.sleep)
    }

    @Test
    fun theSongPlayingNowIsOfferedAndItsButtonsReachItsApp() {
        val playback = FakePlayback()
        val model = model(playback = playback)
        // Nothing playing: its buttons and the player have nothing to act on.
        model.openPlayingNow()
        model.peekPlayingNow()
        model.playingNowPlayPause()
        model.playingNowSkip()
        assertNull(model.uiState.player)
        assertTrue(playback.plays.isEmpty() && playback.skips.isEmpty())

        playback.access = true
        playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        assertEquals(song, model.uiState.playingNow?.song)
        // The app doesn't say where it is yet, so only that something was asked.
        model.playingNowPlayPause()
        assertEquals(1, playback.plays.size)
        playback.playing.value = following(playing = true)
        idle()
        playback.plays.clear()
        model.playingNowPlayPause()
        assertEquals(listOf(false), playback.plays.toList())
        playback.playing.value = following(playing = false)
        idle()
        model.playingNowPlayPause()
        assertEquals(listOf(false, true), playback.plays.toList())
        model.playingNowSkip()
        assertEquals(listOf(true), playback.skips.toList())
    }

    @Test
    fun openingTheSongPlayingNowShowsItsCardAndItsPlayerOnce() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback, open = false)
        model.openPlayingNow()
        idle()
        assertEquals(song, model.uiState.player?.song)
        assertEquals("com.spotify", model.uiState.player?.following?.appPackage)
        // Opened again, the same player stays as it is.
        val player = model.uiState.player
        model.openPlayingNow()
        idle()
        assertEquals(player, model.uiState.player)
        // The card of the player's song is under it already; closing it leaves the card.
        model.playerMenu()
        model.playerCard()
        assertNull(model.uiState.player)
    }

    @Test
    fun aSongFromAnotherAppStillGoesBackThereOnceItsPlayerClosesOnItsCard() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback, open = false)
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Hush", "Band · Song · 2020")) }
        model.resolveIncoming("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", show = true)
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        assertTrue(model.uiState.fromAnotherApp)
        model.peekPlayingNow()
        idle()
        assertEquals(song, model.uiState.player?.song)
        // Its card is the one under the player, so it isn't looked up again, which would forget where it came from.
        model.playerCard()
        idle()
        assertNull(model.uiState.player)
        assertTrue(model.uiState.fromAnotherApp)
    }

    @Test
    fun theSongPlayingNowOpenedAgainIsntLookedUpAgain() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback, open = false)
        model.openPlayingNow()
        // Its cover is looked for a while first.
        until("shown") { pass(1_000); model.uiState.result == song && !model.uiState.isLoading }
        // Opened again, its card is already there: a lookup would empty it and show loading as it starts, before any
        // answer, asked for or kept.
        model.openPlayingNow()
        assertEquals(false to song, model.uiState.isLoading to model.uiState.result)
        idle()
        assertEquals(false to song, model.uiState.isLoading to model.uiState.result)
    }

    private val spotifyApp = MusicService.SPOTIFY.packageName

    /**
     * A song Spotify picked, as Playback names it when Spotify keeps its words after the artist and gives no media ID or
     * length (Issue #1405): nothing but the song itself says Spotify played it.
     */
    private val pickedBySpotify = MusicMetadata("Moon", "Luna • Recommended for you", playedBy = MusicService.SPOTIFY.packageName)

    /** Spotify playing [song], with its words believed, followed when [followed], else only named so far. */
    private fun spotifyPlays(playback: FakePlayback, song: MusicMetadata = pickedBySpotify, followed: Boolean = true): MainViewModel {
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Daft Punk")
            seen("Recommended for you", "Justice")
        }
        playback.playing.value = following(app = spotifyApp).takeIf { followed }
        val model = playingModel(playback, open = false)
        playback.onThePhone = Heard.Song(song, null, app = spotifyApp)
        idle()
        return model
    }

    /** Recent has [pickedBySpotify] as Spotify's song, by its artist alone. */
    private fun savedAsSpotifys(model: MainViewModel) {
        // Its cover is looked for a while first.
        until("saved") { pass(1_000); model.uiState.history.any { it.metadata.title == "Moon" } }
        val saved = model.uiState.history.first { it.metadata.title == "Moon" }
        assertEquals("Luna" to spotifyApp, saved.metadata.artist to saved.playedBy)
    }

    @Test
    fun aSongSpotifyPlaysOpenedFromTheBarIsSavedAsSpotifys() {
        val model = spotifyPlays(FakePlayback())
        model.openPlayingNow()
        savedAsSpotifys(model)
    }

    @Test
    fun aSongSpotifyPlaysOpenedFromTheBarBeforeItsFollowedIsSavedAsSpotifys() {
        val model = spotifyPlays(FakePlayback(), followed = false)
        assertNull(model.uiState.playingNow?.following)
        model.openPlayingNow()
        savedAsSpotifys(model)
    }

    @Test
    fun aSongSpotifyPlaysOpenedFromItsPlayersCardIsSavedAsSpotifys() {
        val model = spotifyPlays(FakePlayback())
        model.peekPlayingNow()
        assertTrue(model.uiState.history.isEmpty())
        model.playerCard()
        savedAsSpotifys(model)
    }

    @Test
    fun aSongSpotifyPlaysOpenedFromItsPlayersMenuIsSavedAsSpotifys() {
        val model = spotifyPlays(FakePlayback())
        model.peekPlayingNow()
        model.playerMenu()
        savedAsSpotifys(model)
    }

    @Test
    fun undoKeepsNewLookupsAndCannotRestoreAnExpiredRemoval() {
        val model = model()
        fun choose(title: String) {
            model.chooseSong(MusicMetadata(title, "Band"))
            until("saved $title") { model.uiState.history.firstOrNull()?.metadata?.title == title }
        }
        choose("First")
        model.clearHistory()
        choose("Second")
        model.undoClearHistory()
        assertEquals(listOf("Second", "First"), model.uiState.history.map { it.metadata.title })
        model.removeHistoryEntry(model.uiState.history.first())
        model.forgetClearedHistory()
        model.undoClearHistory()
        assertEquals("First", model.uiState.history.single().metadata.title)
        assertEquals(model.uiState.history, HistoryStore(prefs()).load())
    }

    @Test
    fun aSongSpotifyPlaysLookedUpAgainIsSavedAsSpotifys() {
        // Offline: a song an app plays is known by its name, so its lookup can't fail, only its cover isn't found.
        fake.handler = { throw java.io.IOException("offline") }
        val model = spotifyPlays(FakePlayback())
        model.openPlayingNow()
        savedAsSpotifys(model)
        assertNull(model.uiState.error)
        // Taken out of Recent, the lookup is tried again, as Retry does.
        model.removeHistoryEntry(model.uiState.history.single())
        model.retry()
        savedAsSpotifys(model)
    }

    @Test
    fun theSongTheWordsFollowSpotifyToIsSavedAsSpotifys() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = spotifyApp))
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Daft Punk")
            seen("Recommended for you", "Justice")
        }
        goesOnTo(playback, pickedBySpotify, app = spotifyApp)
        until("the next song's words") { model.uiState.lyricsFor == pickedBySpotify }
        savedAsSpotifys(model)
    }

    @Test
    fun theSongTheWordsFollowSpotifyToTakenBackToItsPlayerIsSavedAsSpotifys() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = spotifyApp))
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Daft Punk")
            seen("Recommended for you", "Justice")
        }
        // The words alone, with no player, go on to Spotify's next song; back to the player, its card shows under it.
        model.closePlayer()
        goesOnTo(playback, pickedBySpotify, app = spotifyApp)
        until("the next song's words") { model.uiState.lyricsFor == pickedBySpotify }
        model.lyricsToPlayer()
        assertEquals(pickedBySpotify, model.uiState.player?.song)
        savedAsSpotifys(model)
    }

    /** Recent with "Technologic" saved by Spotify's words, with [playedBy] as it was stored, if at all. */
    private fun savedWithSpotifysWords(playedBy: String?) {
        val url = "https://www.google.com/search?q=Technologic%20by%20Daft%20Punk%20%E2%80%A2%20Recommended%20for%20you"
        val source = playedBy?.let { ",\"playedBy\":\"$it\"" }.orEmpty()
        prefs().edit().putString(HistoryStore.KEY_HISTORY,
            """[{"service":"RECOGNIZED_SONG","type":"TRACK","id":"$url","url":"$url","title":"Technologic","artist":"Daft Punk • Recommended for you"$source}]"""
        ).commit()
    }

    /** [model] opens Recent's only song again by its link, as Recent and the widget reopen it, and Spotify's words are learned after. */
    private fun openedAgainThenWordsLearned(model: MainViewModel): String {
        model.onUrlChange(model.uiState.history.single().link.url)
        model.resolveTypedInput()
        // Its cover is looked for a while first.
        until("looked up again") { pass(1_000); model.uiState.result != null && !model.uiState.isLoading }
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Justice")
            seen("Recommended for you", "Kavinsky")
        }
        idle()
        return model.uiState.history.single().metadata.artist
    }

    @Test
    fun aSongSavedBeforeItsAppWasKeptOpenedAgainStillLosesSpotifysWords() {
        savedWithSpotifysWords(playedBy = null)
        val model = model()
        assertEquals("Daft Punk", openedAgainThenWordsLearned(model))
        assertEquals("Daft Punk", HistoryStore(prefs()).load().single().metadata.artist)
        // Not knowing which app played it is Recent's to know: the song looked up names none.
        assertNull(model.uiState.result?.playedBy)
    }

    @Test
    fun aSongSpotifyPlayedReadAfterARestartAndOpenedAgainStillLosesSpotifysWords() {
        savedWithSpotifysWords(playedBy = spotifyApp)
        val model = model()
        // Read back, it's the song that was kept.
        assertEquals(spotifyApp, model.uiState.history.single().metadata.playedBy)
        assertEquals("Daft Punk", openedAgainThenWordsLearned(model))
    }

    /**
     * Recent with only [songs], saved by their names, as it stores them: played by [playedBy], or before Crosstune kept
     * which app played them when that's null.
     */
    private fun savedBeforeItsAppWasKept(vararg songs: MusicMetadata, playedBy: String? = null) {
        val entries = org.json.JSONArray()
        songs.forEach { song ->
            val url = MusicLinks.recognizedSong(song).url
            entries.put(
                org.json.JSONObject().put("service", "RECOGNIZED_SONG").put("type", "TRACK").put("id", url).put("url", url)
                    .put("title", song.title).put("artist", song.artist).putOpt("playedBy", playedBy)
            )
        }
        prefs().edit().putString(HistoryStore.KEY_HISTORY, entries.toString()).commit()
    }

    private fun learn(words: String) = RecommendedWords(prefs()).run {
        seen(words, "Justice")
        seen(words, "Kavinsky")
    }

    @Test
    fun aSongWhoseWordsCameOffOpenedAgainLosesNoMoreOfItsArtist() {
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "A • Guest • Recommended for you"))
        learn("Recommended for you")
        val model = model()
        assertEquals("A • Guest", model.uiState.history.single().metadata.artist)
        // Opened again from Recent by its name, then "Guest" is learned too, and Crosstune starts again.
        model.onUrlChange(model.uiState.history.single().link.url)
        model.resolveTypedInput()
        until("looked up again") { pass(1_000); model.uiState.result != null && !model.uiState.isLoading }
        learn("Guest")
        idle()
        assertEquals("A • Guest", model.uiState.history.single().metadata.artist)
        assertEquals("A • Guest", model().uiState.history.single().metadata.artist)
    }

    @Test
    fun aSongAnotherAppPlayedOpenedAgainKeepsAnArtistThatEndsLikeSpotifysWords() {
        // YouTube Music's song, whose name only looks like one with Spotify's words after it.
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Kira • Lumen"), playedBy = MusicService.YOUTUBE_MUSIC.packageName)
        learn("Lumen")
        val model = model()
        model.onUrlChange(model.uiState.history.single().link.url)
        model.resolveTypedInput()
        until("looked up again") { pass(1_000); model.uiState.result != null && !model.uiState.isLoading }
        idle()
        assertEquals("Kira • Lumen", model.uiState.history.single().metadata.artist)
        assertEquals("Kira • Lumen", model().uiState.history.single().metadata.artist)
    }

    /** Opens [text] from the link field and waits for it to be looked up and saved. */
    private fun open(model: MainViewModel, text: String) {
        model.onUrlChange(text)
        model.resolveTypedInput()
        until("looked up") { pass(1_000); model.uiState.result != null && !model.uiState.isLoading }
        idle()
    }

    @Test
    fun aSongTypedOnceItsOldEntryIsRemovedIsntTakenForSpotifys() {
        // Another song saved before its app was kept stays in Recent: it's not the one typed.
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Luna • Recommended for you"), MusicMetadata("Sun", "Sol • Recommended for you"))
        val model = model()
        val moon = { history: List<HistoryEntry> -> history.single { it.metadata.title == "Moon" } }
        open(model, moon(model.uiState.history).link.url)
        model.removeHistoryEntry(moon(model.uiState.history))
        // Typed as a new song: it's no longer the entry Recent had, so nobody says Spotify played it.
        open(model, "Moon by Luna • Recommended for you")
        learn("Recommended for you")
        idle()
        assertEquals("Luna • Recommended for you", moon(model.uiState.history).metadata.artist)
        assertEquals("Luna • Recommended for you", moon(model().uiState.history).metadata.artist)
    }

    @Test
    fun aSongSpotifyPlayedTypedOnceItsEntryIsRemovedIsntTakenForSpotifys() {
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Luna • Recommended for you"), playedBy = MusicService.SPOTIFY.packageName)
        val model = model()
        open(model, model.uiState.history.single().link.url)
        model.removeHistoryEntry(model.uiState.history.single())
        // Typed as a new song: what played the removed entry went with it.
        open(model, "Moon by Luna • Recommended for you")
        learn("Recommended for you")
        idle()
        assertEquals("Luna • Recommended for you", model.uiState.history.single().metadata.artist)
        assertEquals(null, model.uiState.history.single().playedBy)
    }

    /**
     * The artist Recent keeps for "Moon", saved as [first] played it, opened again, then saved again meanwhile as [then]
     * played it, then typed again by its name, once Spotify's words are believed.
     */
    private fun openedAgainOnceReplaced(first: String, then: String): String {
        val song = MusicMetadata("Moon", "Luna • Recommended for you")
        savedBeforeItsAppWasKept(song, playedBy = first)
        val model = model()
        open(model, model.uiState.history.single().link.url)
        savedBeforeItsAppWasKept(song, playedBy = then)
        model.refreshSystemState()
        until("Recent read again") { idle(); model.uiState.history.single().playedBy == then }
        open(model, "Moon by Luna • Recommended for you")
        assertEquals(then, model.uiState.history.single().playedBy)
        learn("Recommended for you")
        idle()
        return model.uiState.history.single().metadata.artist
    }

    @Test
    fun aSpotifySongSavedAgainAsYouTubeMusicsKeepsItsArtistWhole() {
        assertEquals("Luna • Recommended for you", openedAgainOnceReplaced(first = MusicService.SPOTIFY.packageName, then = ytMusic))
    }

    @Test
    fun aYouTubeMusicSongSavedAgainAsSpotifysLosesSpotifysWords() {
        assertEquals("Luna", openedAgainOnceReplaced(first = ytMusic, then = MusicService.SPOTIFY.packageName))
    }

    @Test
    fun aSongTypedByTheNameItHadBeforeSpotifysWordsCameOffKeepsThemOff() {
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Luna • Recommended for you"))
        val model = model()
        open(model, model.uiState.history.single().link.url)
        // Learned while it's on screen, so Recent calls it "Luna" as the field still reads back its old name.
        learn("Recommended for you")
        until("words came off") { idle(); model.uiState.history.single().metadata.artist == "Luna" }
        open(model, "Moon by Luna • Recommended for you")
        assertEquals("Luna", model.uiState.history.single().metadata.artist)
        assertEquals("Luna", model().uiState.history.single().metadata.artist)
    }

    @Test
    fun spotifysWordsLearnedWhileOpenStayOffOnceForgotten() {
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Luna • Recommended for you"))
        val model = model()
        learn("Recommended for you")
        until("words came off") { idle(); model.uiState.history.single().metadata.artist == "Luna" }
        // Words of more languages than are kept are believed since, so these are forgotten: Recent keeps "Luna" saved.
        (1..8).forEach { learn("Words $it") }
        assertEquals("Luna", model().uiState.history.single().metadata.artist)
    }

    @Test
    fun aSongShazamNamedOpenedAgainIsntTakenForAnEntrySavedMeanwhile() {
        val heard = MusicMetadata("Moon", "Luna • Recommended for you")
        val model = model(listener = SongHearing { Heard.Song(heard, appleMusicId = null) })
        model.listen()
        until("heard") { pass(1_000); model.uiState.result == heard && !model.uiState.isLoading }
        // Meanwhile another Crosstune read it from an old Recent, from before it kept which app played a song.
        savedBeforeItsAppWasKept(heard)
        model.refreshSystemState()
        until("Recent read again") { idle(); model.uiState.history.single().playedByUnknown }
        // Opened again by the name Shazam gave it: still Shazam's song, whose words stay.
        open(model, "Moon by Luna • Recommended for you")
        learn("Recommended for you")
        idle()
        assertEquals("Luna • Recommended for you", model.uiState.history.single().metadata.artist)
    }

    @Test
    fun aSongOpenedAgainOnceItsEntryIsReplacedTakesTheNewEntrysMarks() {
        val song = MusicMetadata("Moon", "Luna • Recommended for you")
        savedBeforeItsAppWasKept(song)
        val model = model()
        open(model, model.uiState.history.single().link.url)
        // Meanwhile another Crosstune saved it again, as YouTube Music played it.
        savedBeforeItsAppWasKept(song, playedBy = MusicService.YOUTUBE_MUSIC.packageName)
        model.refreshSystemState()
        until("Recent read again") { idle(); model.uiState.history.single().playedBy == MusicService.YOUTUBE_MUSIC.packageName }
        open(model, "Moon by Luna • Recommended for you")
        learn("Recommended for you")
        idle()
        assertEquals("Luna • Recommended for you", model.uiState.history.single().metadata.artist)
        assertEquals("Luna • Recommended for you", model().uiState.history.single().metadata.artist)
    }

    @Test
    fun aSongOpenedAgainTwiceAfterARestartStillLosesSpotifysWords() {
        savedBeforeItsAppWasKept(MusicMetadata("Moon", "Luna • Recommended for you"))
        open(model(), "Moon by Luna • Recommended for you")
        // Started again, then opened twice: the second time by the name the first one left in the field.
        val model = model()
        open(model, "Moon by Luna • Recommended for you")
        open(model, "Moon by Luna • Recommended for you")
        learn("Recommended for you")
        idle()
        assertEquals("Luna", model.uiState.history.single().metadata.artist)
        assertEquals("Luna", model().uiState.history.single().metadata.artist)
    }

    @Test
    fun aSongShazamNamesAsAnOldEntryIsCalledIsntTakenForSpotifys() {
        // Saved before Crosstune kept which app played it, so it may be Spotify's; Shazam then names a song by that name.
        val heard = MusicMetadata("Moon", "Luna • Recommended for you")
        savedBeforeItsAppWasKept(heard)
        val model = model(listener = SongHearing { Heard.Song(heard, appleMusicId = null) })
        model.listen()
        until("heard") { pass(1_000); model.uiState.result == heard && !model.uiState.isLoading }
        learn("Recommended for you")
        idle()
        // The words were Shazam's, so they stay; Recent has one entry for the song, as Shazam named it.
        assertEquals(listOf("Luna • Recommended for you"), model.uiState.history.map { it.metadata.artist })
        assertEquals(listOf("Luna • Recommended for you"), HistoryStore(prefs()).load().map { it.metadata.artist })
    }

    @Test
    fun aPlayerWithAnAppSendsItsButtonsThere() {
        val playback = FakePlayback()
        val sleep = SleepTimer(playback, MainScope())
        playback.playing.value = following(playing = true, skipNext = true, shuffle = false, repeat = Repeat.OFF, like = AppAction("like", "Like", 0))
        val model = playingModel(playback, sleepTimer = sleep)
        assertEquals(true, model.uiState.player?.following?.canSkipNext)
        model.playerPlayPause()
        assertEquals(listOf(false), playback.plays.toList())
        // The previous song can't be asked for.
        model.playerSkip(next = false)
        assertTrue(playback.skips.isEmpty())
        model.playerSkip(next = true)
        assertEquals(listOf(true), playback.skips.toList())
        model.playerShuffle()
        assertEquals(listOf(true), playback.shuffled.toList())
        model.playerRepeat()
        assertEquals(listOf(Repeat.ALL), playback.repeated.toList())
        model.playerLike()
        assertEquals(1, playback.liked)
        model.playerPlayQueued(7, 0)
        assertEquals(listOf(7L), playback.queuedPlayed.toList())
        model.playerSeek(4_000)
        assertEquals(listOf(4_000L), playback.seeks.toList())
        // Nothing queued to move, and no queue of Crosstune's to play on from.
        model.playerMoveQueued(0, 1)
        model.playerPlayLater(0)
        idle()
        model.playerSleep(10)
        assertTrue(model.uiState.sleep?.atMs != null)
        model.playerSleep(null)
        assertNull(model.uiState.sleep?.atMs)
        assertTrue(model.uiState.sleep != null)
        model.playerSleepOff()
        assertNull(model.uiState.sleep)
    }

    @Test
    fun aSongMovedOnToFromThePlayerShowsThereEvenIfItsTheOneTheAppWasOnWhenAsked() {
        val before = MusicMetadata("Before", "Someone")
        for (move in listOf<(MainViewModel) -> Unit>({ it.playerSkip(next = false) }, { it.playerPlayQueued(7, 0) }, { it.playerPlayLater(0) })) {
            val playback = FakePlayback().apply { access = true }
            val model = ytMusicModel(playback)
            playback.onThePhone = Heard.Song(before, null, app = ytMusic)
            model.playResult()
            until("asked") { playback.songsAsked.isNotEmpty() }
            // It has the song, paused, so only a move from the player says it went on.
            playback.onThePhone = Heard.Song(checkNotNull(model.uiState.result), null, app = ytMusic)
            playback.playing.value = following(playing = false, app = ytMusic, skipPrevious = true)
            until("following it") { model.uiState.player?.following != null }
            move(model)
            // It goes back to the song it was on before, the one it went on to from the player.
            playback.onThePhone = Heard.Song(before, null, app = ytMusic)
            playback.playing.value = null
            until("on the song it was on before") { model.uiState.player?.song?.title == "Before" }
            // Its card is that song's, not the one under the player. The field has its name only while
            // it's looked up, so the card is checked once the lookup is over.
            model.playerCard()
            until("looked up") { !model.uiState.isLoading }
            assertEquals("Before", model.uiState.result?.title)
        }
    }

    @Test
    fun aClosedPlayerNoLongerFollowsItsSongSoTheNextOneKeepsItsLink() {
        val playback = FakePlayback()
        val model = playingModel(playback)
        assertEquals(song, model.uiState.player?.song)
        model.closePlayer()
        // Then a song is played in YouTube Music from its card.
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        fake.handler = { request -> FakeSpotify.html(request, """{"title":"Dakare Ni Kita Onna","author_name":"Kingo Hamada"}""") }
        model.refreshSystemState()
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        model.playResult()
        until("asked") { playback.songsAsked.isNotEmpty() }
        val link = checkNotNull(model.uiState.player?.link)
        playback.onThePhone = Heard.Song(checkNotNull(model.uiState.result), null, app = ytMusic)
        playback.playing.value = following(app = ytMusic)
        until("following it") { model.uiState.player?.following != null }
        idle()
        // Still the player it was asked from, not one the closed player's follower took for the next song.
        assertEquals(link, model.uiState.player?.link)
    }

    @Test
    fun aPlayerWhoseAppSaysNothingOfTheseButtonsLeavesThemBe() {
        val playback = FakePlayback()
        playback.playing.value = following(seek = false)
        val model = playingModel(playback)
        model.playerShuffle()
        model.playerRepeat()
        model.playerLike()
        model.playerSeek(3_000)
        model.playerSkip(next = true)
        assertTrue(playback.shuffled.isEmpty() && playback.repeated.isEmpty() && playback.liked == 0 && playback.seeks.isEmpty() && playback.skips.isEmpty())
        // A sleep timer needs none of that, and without one nothing is set.
        model.playerSleep(null)
        assertNull(model.uiState.sleep)
    }

    @Test
    fun aPlayerWhoseAppLetGoIsAskedToPlayTheSongAgain() {
        val playback = FakePlayback()
        val model = playingModel(playback)
        assertNull(model.uiState.player?.following)
        model.playerPlayPause()
        idle()
        // No app followed it, so it is asked of whichever plays.
        assertEquals(listOf<Pair<MusicMetadata, String?>>(song to null), playback.songsAsked.toList())
    }

    @Test
    fun theSongAppsMoveOnToIsTheNextOneOnceThePlayerPlayed() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback)
        val next = MusicMetadata("Calm", "Band")
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        idle()
        assertEquals(next, model.uiState.player?.song)
    }

    private fun teachingCalls(model: MainViewModel) {
        model.tutoring.explainLine(0)
        model.tutoring.askAboutLine(0, "why")
        model.tutoring.explainSong()
        model.tutoring.askAboutSong("why")
        model.tutoring.findWordsToKnow()
        model.tutoring.aboutArtist()
        model.tutoring.findExamples(0)
        model.tutoring.lookUpWord(Word("a"), 0)
        model.toggleSavedLine(0)
        model.chooseLines(listOf(0), emptyList(), practise = true)
        model.practiseSong()
        model.tutoring.toggleSavedWord(KeyWord("a", null, "b"))
        model.seekLyrics(1_000)
        model.syncLine(0)
        model.playPause()
        model.nudgeSync(100)
        model.resetSync()
        model.repeatLine(0)
        model.lyricsToPlayer()
        idle()
    }

    @Test
    fun theTeachingButtonsDoNothingWithoutWordsShownOrWithoutChatGpt() {
        val before = model().uiState.learning
        val chatGpt = ChatGpt(fake.client(), File(app.cacheDir, "chatgpt-vm.json"), "com.example.crosstune", Dispatchers.Unconfined)
        val tutor = ChatGptTutor(chatGpt, LookupCache(File(app.cacheDir, "answers-vm.json"), Dispatchers.Unconfined))
        for (made in listOf(model(), model(chatGpt = chatGpt, tutor = tutor))) {
            teachingCalls(made)
            assertEquals(before, made.uiState.learning)
            assertNull(made.uiState.lyricsFor)
            assertTrue(made.uiState.savedLines.isEmpty())
            assertNull(made.uiState.practice)
        }
        assertTrue(fake.requestedUrls.isEmpty())
    }

    private val timed = """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[00:20.00] Three"}]"""

    /** The words of [song] shown over its player, timed as LRCLIB has them, followed in a music app that plays them. */
    private fun lyricsModel(
        playback: FakePlayback,
        answer: String? = timed,
        app: Following? = following(),
        keptOnDisk: LookupCache? = null,
        reports: ReportSender? = null,
        words: Boolean = true,
        listener: SongHearing = SongHearing { Heard.Nothing },
        translator: Translator? = null,
        chatGpt: ChatGpt? = null,
        tutor: ChatGptTutor? = null,
        song: MusicMetadata = this.song,
        cache: LookupCache? = null,
        mayCalibrate: () -> Boolean = { false },
        singing: SingingHearing? = null
    ): MainViewModel {
        fake.handler = { request ->
            // No answer at all is a service that can't be reached.
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, answer ?: throw java.io.IOException("offline")) else FakeSpotify.html(request, "")
        }
        playback.playing.value = app
        // Answered on the thread that asks, so a lookup ahead is done before the words are, and none is
        // still on its way when a test counts what was asked.
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = cache)
        val model = playingModel(
            playback, lyricsFinder = finder, keptOnDisk = keptOnDisk, reports = reports, listener = listener,
            translator = translator, chatGpt = chatGpt, tutor = tutor, song = song,
            mayCalibrate = mayCalibrate, singing = singing
        )
        model.playerLyrics()
        if (words) until("found the words") { model.uiState.lyrics.isNotEmpty() }
        else until("looked for the words") { model.uiState.lyricsFor != null && !model.uiState.isLoadingLyrics }
        return model
    }

    @Test
    fun wordsOnTheirWayAsTheSongShowsArentLookedUpAgainWhenOpened() {
        fun asked(ahead: Boolean): List<String> {
            val held = CountDownLatch(1)
            fake.requestedUrls.clear()
            fake.handler = { request ->
                if (request.url.host == "lrclib.net") held.await(10, TimeUnit.SECONDS)
                FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[]" else "")
            }
            fun ofLrclib() = fake.requestedUrls.filter { it.startsWith("https://lrclib.net") }
            val playback = FakePlayback().apply { playing.value = following() }
            try {
                val model = playingModel(playback, lyricsFinder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0), lookAhead = ahead)
                until("asked as the song shows") { !ahead || ofLrclib().isNotEmpty() }
                model.playerLyrics()
                held.countDown()
                until("looked for the words") { model.uiState.lyricsFor != null && !model.uiState.isLoadingLyrics }
                return ofLrclib()
            } finally {
                held.countDown()
            }
        }
        assertEquals(asked(ahead = false), asked(ahead = true))
    }

    @Test
    fun replacingOrClosingAWordCancelsItsRequestEvenWhenTheOldAnswerIsOnItsWay() {
        class WaitingWord {
            val asked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
        }
        val pending = listOf("nuit", "soir", "lune").associateWith { WaitingWord() }
        val dictionary = FakeSpotify()
        dictionary.handler = { request ->
            val word = (request.body as FormBody).value(0)
            pending[word]?.let { answer ->
                answer.asked.countDown()
                check(answer.release.await(5, TimeUnit.SECONDS)) { "The test did not release the answer for $word" }
            }
            FakeSpotify.html(request, """[["Meaning of $word","fr"]]""")
        }
        val client = dictionary.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                (call.request().body as? FormBody)?.value(0)?.let { pending[it]?.cancelled?.countDown() }
            }
        }).build()
        val answers = LookupCache(File(app.cacheDir, "meaning-test.json"), Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), translator = Translator(client, answers, Dispatchers.Unconfined))

        fun holdThenChange(word: String, change: () -> Unit) {
            val answer = pending.getValue(word)
            model.tutoring.lookUpWord(Word(word), 0)
            try {
                until("looked up $word") { answer.asked.count == 0L }
                assertTrue(model.uiState.word?.looking == true)
                change()
                assertTrue("The request for $word was cancelled", answer.cancelled.await(1, TimeUnit.SECONDS))
            } finally {
                answer.release.countDown()
            }
        }

        holdThenChange("nuit") { model.tutoring.lookUpWord(Word("jour"), 0) }
        until("showed the new word") { model.uiState.word?.meaning == "Meaning of jour" }
        holdThenChange("soir") { model.tutoring.dismissWord() }
        assertNull(model.uiState.word)
        holdThenChange("lune") { model.dismissLyrics() }
        assertNull(model.uiState.word)
        assertNull(model.uiState.lyricsFor)
    }

    @Test
    fun chordsSwitchedOffWhileTheyreLookedUpStopBeingLookedUp() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, timed)
                "www.ultimate-guitar.com" -> {
                    asked.countDown()
                    answer.await(5, TimeUnit.SECONDS)
                    FakeSpotify.html(request, "")
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val client = fake.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.host == "www.ultimate-guitar.com") cancelled.countDown()
            }
        }).build()
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = playingModel(playback, lyricsFinder = finder, chordFinder = ChordFinder(client, Dispatchers.Unconfined))
        try {
            model.playerLyrics()
            until("asked for the chords") { asked.count == 0L }
            model.setChords(false)
            assertTrue("The chords' lookup was stopped", cancelled.await(1, TimeUnit.SECONDS))
            assertFalse(model.uiState.chords.loading)
        } finally {
            answer.countDown()
        }
    }

    private fun lrclibAsked() = fake.requestedUrls.count { "lrclib.net" in it }

    @Test
    fun aPatchedAppsCoverReachesTheLyricsOnlyWhileItsOfficialAppIsMissing() {
        val official = MusicService.YOUTUBE_MUSIC.packageName
        val patched = "app.morphe.android.apps.youtube.music"
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = official))
        assertNull(model.uiState.lyricsPlaybackCover)

        val first = "file:///patched-app.jpg"
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = first), null, app = patched)
        idle()
        assertEquals(first, model.uiState.lyricsPlaybackCover)

        shadowOf(app.packageManager).installPackage(installedApp(official, "YouTube Music"))
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///another-cover.jpg"), null, app = patched)
        idle()
        assertEquals(first, model.uiState.lyricsPlaybackCover)
        assertEquals(song, model.uiState.lyricsFor)
    }

    /**
     * The Japanese words of [song] shown over its player with their readings, read by the dictionary on the phone alone, with
     * no UniDic on its way; UtaTen answers as [utaTen] does, and there's none when that's null.
     */
    private fun readingsModel(utaTen: ((okhttp3.Request) -> okhttp3.Response)?): MainViewModel {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"都会の夜"}]""")
                // UtaTen answers a moment after the dictionary's readings show, as it does on a phone, so a test waits for what it says.
                "utaten.com" -> {
                    Thread.sleep(UTATEN_MS)
                    utaTen?.invoke(request) ?: FakeSpotify.html(request, "")
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = playingModel(playback, lyricsFinder = finder, sungReadings = utaTen?.let { SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined) })
        model.playerLyrics()
        until("read the words") { model.uiState.learning.lines.isNotEmpty() }
        idle()
        return model
    }

    @Test
    fun wordsWithNothingToPutTheirReadingsRightAreDoneOnceRead() {
        // No UtaTen, no ChatGPT, and no UniDic to wait for: nothing's left to read them again for.
        val model = readingsModel(utaTen = null)
        assertEquals(listOf(Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる")), model.uiState.learning.lines.single().parts)
        assertFalse(model.uiState.learning.readingsUnfinished)
    }

    @Test
    fun wordsUtaTenCantBeAskedAboutAreLeftToBeReadAgain() {
        val model = readingsModel { throw java.io.IOException("offline") }
        until("the readings left to be read again") { model.uiState.learning.readingsUnfinished }
        assertTrue(fake.requestedUrls.any { "utaten.com" in it })
        assertEquals(listOf(Ruby("都会", "とかい"), Ruby("の"), Ruby("夜", "よる")), model.uiState.learning.lines.single().parts)
    }

    @Test
    fun wordsUtaTenSingsOtherwiseReadAsTheyreSungAndAreDone() {
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        val model = readingsModel { request ->
            if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
            else FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br /></div>""")
        }
        until("UtaTen's readings") { model.uiState.learning.lines.single().parts.first().by == Reader.SUNG }
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よる")), model.uiState.learning.lines.single().parts)
        assertFalse(model.uiState.learning.readingsUnfinished)
    }

    /** Runs what's sent to it only once [release]d, as a busy phone does what's worked out away from the screen. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = mutableListOf<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(held) { held += block }
        }

        val waiting get() = synchronized(held) { held.size }

        fun release() {
            while (true) synchronized(held) { held.removeFirstOrNull() }?.run() ?: return
        }
    }

    private val blankBetweenVerses = listOf("都会の夜", "", "夜の海")

    /** A Google Translate answer to [request]: each line asked, between angle brackets. */
    private fun googleAnswer(request: okhttp3.Request): okhttp3.Response {
        val lines = googleAsked(request)
        return FakeSpotify.html(request, JSONArray(lines.map { JSONArray().put("<$it>").put("ja") }).toString())
    }

    private fun googleAsked(request: okhttp3.Request) = FakeSpotify.bodyOf(request).split("&").map { java.net.URLDecoder.decode(it.removePrefix("q="), "UTF-8") }

    /** UtaTen's page for [blankBetweenVerses], which sings 都会 as まち. */
    private fun utaTenAnswer(request: okhttp3.Request): okhttp3.Response {
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        return if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
        else FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br />${ruby("夜", "よる")}の${ruby("海", "うみ")}<br /></div>""")
    }

    /**
     * Japanese words with no timing and a blank line between their verses, kept from a lookup still to be timed, read and
     * translated, then timed by an LRCLIB copy of the song, which has no blank line, once [copying] lets it. Google is
     * asked the lines [google] is told of, after it returns; UtaTen, when there's [utaTen], as it answers; signed in with
     * [chatGpt], [openAi] answers what [chatGptFirst] doesn't. The words are read on [system].
     */
    private fun timedByACopy(
        google: ((List<String>) -> Unit)? = null,
        system: CoroutineDispatcher = Dispatchers.Unconfined,
        timed: Boolean = true,
        words: List<String> = blankBetweenVerses,
        keptAt: List<Long>? = null,
        copy: String = "[00:10.00] 都会の夜\\n[00:20.00] 夜の海",
        copying: CountDownLatch? = null,
        chatGpt: ChatGpt? = null,
        openAi: FakeOpenAi? = null,
        chatGptFirst: (okhttp3.Request) -> okhttp3.Response? = { null },
        utaTen: ((okhttp3.Request) -> okhttp3.Response)? = null,
        playback: FakePlayback = FakePlayback(),
        lyricsLanguage: LyricsLanguage? = null
    ): MainViewModel {
        prefs().edit().putBoolean("lyrics_readings", true).putBoolean("lyrics_translation", true).putString("translate_into", "en").commit()
        Readings.uniDic = null
        val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { delete() }, Dispatchers.Unconfined)
        val lines = JSONArray().apply { keptAt?.zip(words)?.forEach { (at, line) -> put(JSONArray().put(at).put(line)) } }
        val kept = JSONObject().put("words", words.joinToString("\n")).put("source", "letras").put("lines", lines).put("provisional", true)
        runBlocking { cache.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> {
                    copying?.await()
                    FakeSpotify.html(request, if (timed) """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"$copy"}]""" else "[]")
                }
                "clients5.google.com" -> {
                    google?.invoke(googleAsked(request))
                    googleAnswer(request)
                }
                "utaten.com" -> utaTen?.invoke(request) ?: FakeSpotify.html(request, "")
                else -> chatGptFirst(request) ?: openAi?.answer(request) ?: FakeSpotify.html(request, "")
            }
        }
        val finder = LyricsFinder(if (copying == null) fake.inlineClient() else fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = cache)
        val translator = Translator(if (google == null) fake.inlineClient() else fake.client(), LookupCache(File.createTempFile("translations", ".json").apply { delete() }, Dispatchers.Unconfined), Dispatchers.Unconfined)
        val tutor = chatGpt?.let { ChatGptTutor(it, LookupCache(File.createTempFile("answers", ".json").apply { delete() }, Dispatchers.Unconfined)) }
        val sung = utaTen?.let { SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined) }
        val model = playingModel(playback.apply { playing.value = following() }, lyricsFinder = finder, translator = translator, lyricsLanguage = lyricsLanguage, systemDispatcher = system, chatGpt = chatGpt, tutor = tutor, sungReadings = sung)
        model.playerLyrics()
        until("the words") { model.uiState.lyrics.isNotEmpty() && (copying != null || !model.findingWords) }
        return model
    }

    private fun readingOf(line: String) = Readings.of(listOf(line), Script.JAPANESE).single()

    private val readByTheCopy get() = listOf(readingOf("都会の夜"), readingOf("夜の海"))

    @Test
    fun wordsTimedByACopyWithoutTheirBlankLineKeepEachLinesReadingAndTranslationWithItsLine() {
        val untimed = timedByACopy(timed = false)
        // Untimed, the blank line is a line of its own, read and translated as one.
        assertEquals(blankBetweenVerses, untimed.uiState.wordLines)
        assertEquals(3, untimed.uiState.learning.lines.size)
        val model = timedByACopy()
        assertEquals(listOf("都会の夜", "夜の海"), model.uiState.wordLines)
        assertEquals(listOf(10_000L, 20_000L), model.uiState.lyricLines.map { it.timeMs })
        // Each line read and translated as itself, not as the line before it was (Issue #1578).
        assertEquals(readByTheCopy, model.uiState.learning.lines)
        assertEquals("よるのうみ", model.uiState.learning.lines[1].kana)
        assertEquals(listOf("<都会の夜>", "<夜の海>"), model.uiState.learning.translations)
        // A line kept is kept with its own.
        model.toggleSavedLine(1)
        val saved = model.uiState.savedLines.single()
        assertEquals("夜の海", saved.text)
        assertEquals("<夜の海>", saved.translation)
        assertEquals(SavedLine("夜の海", title = "Hush", artist = "Band").readBy(readingOf("夜の海")).reading, saved.reading)
    }

    @Test
    fun readingsDoneWhenACopyTimesTheWordsMoveWithTheirLinesAtOnceWithoutBeingReadAgain() {
        val system = HeldDispatcher()
        val copying = CountDownLatch(1)
        val model = timedByACopy(system = system, copying = copying)
        until("read") { system.release(); model.uiState.learning.lines.size == 3 }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        // Shown at once, though nothing read away from the screen has been let run since.
        assertEquals(readByTheCopy, model.uiState.learning.lines)
    }

    @Test
    fun readingsAndTranslationsStillBeingWorkedOutWhenACopyTimesTheWordsLandOnTheirLinesAndAreAskedForOnce() {
        val system = HeldDispatcher()
        val copying = CountDownLatch(1)
        // Google holds its answer for the lines as they were till after the copy timed them.
        val first = CountDownLatch(1)
        val asked = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val model = timedByACopy(google = { lines -> asked += lines; if (asked.size == 1) first.await() }, system = system, copying = copying)
        until("reading, and asking Google") { system.waiting > 0 && asked.isNotEmpty() }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        assertEquals(listOf("都会の夜", "夜の海"), model.uiState.wordLines)
        first.countDown()
        until("read and translated") { system.release(); !model.uiState.learning.translating && model.uiState.learning.lines.isNotEmpty() }
        assertEquals(readByTheCopy, model.uiState.learning.lines)
        assertEquals(listOf("<都会の夜>", "<夜の海>"), model.uiState.learning.translations)
        // The lines were asked for once, and then the song's name.
        until("the song's name translated") { model.uiState.learning.titleMeaning != null }
        assertEquals(listOf(listOf("都会の夜", "夜の海"), listOf("Hush")), asked)
    }

    @Test
    fun readingsUtaTenWasStillAskedForWhenACopyTimesTheWordsLandOnTheirLinesAndAreAskedForOnce() {
        val copying = CountDownLatch(1)
        // UtaTen holds its first answer, for the lines as they were, till after the copy timed them.
        val first = CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val model = timedByACopy(copying = copying, utaTen = { request -> if (asked.incrementAndGet() == 1) first.await(); utaTenAnswer(request) })
        until("asking UtaTen") { model.uiState.learning.lines.size == 3 && asked.get() == 1 }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        // The dictionary's readings move with their lines meanwhile.
        assertEquals(readByTheCopy, model.uiState.learning.lines)
        first.countDown()
        until("UtaTen's readings") { model.uiState.learning.lines.firstOrNull()?.parts?.first()?.by == Reader.SUNG }
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("の"), Ruby("夜", "よる")), model.uiState.learning.lines[0].parts)
        assertEquals(readingOf("夜の海"), model.uiState.learning.lines[1])
        // Its search and its page, once.
        Thread.sleep(300)
        idle()
        assertEquals(2, asked.get())
    }

    @Test
    fun aLineWithSpacesAtItsEndsKeepsWhatWasWorkedOutForItWhenACopyTimesTheWords() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val model = timedByACopy(google = { asked += it }, words = listOf("都会の夜", "", "夜の海 "))
        until("translated") { !model.uiState.learning.translating && model.uiState.learning.titleMeaning != null }
        // Written as shown, the space too, and read and translated once.
        assertEquals(listOf("都会の夜", "夜の海 "), model.uiState.wordLines)
        assertEquals(listOf(readingOf("都会の夜"), readingOf("夜の海 ")), model.uiState.learning.lines)
        assertEquals(listOf("<都会の夜>", "<夜の海 >"), model.uiState.learning.translations)
        assertEquals(listOf(listOf("都会の夜", "夜の海 "), listOf("Hush")), asked)
    }

    @Test
    fun theSongsNameStillBeingTranslatedWhenACopyTimesTheWordsIsStillShown() {
        val copying = CountDownLatch(1)
        val naming = CountDownLatch(1)
        val named = java.util.concurrent.atomic.AtomicBoolean()
        val model = timedByACopy(google = { if (it == listOf("Hush")) { named.set(true); naming.await() } }, copying = copying)
        until("the lines translated, and the song's name asked") { model.uiState.learning.translations.size == 3 && named.get() }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        naming.countDown()
        until("the song's name translated") { model.uiState.learning.titleMeaning == "<Hush>" }
        assertEquals(listOf("<都会の夜>", "<夜の海>"), model.uiState.learning.translations)
    }

    /** ChatGPT's answer to [request] streamed [first] at once, and the rest only once [held] lets it. */
    private fun heldStream(request: okhttp3.Request, first: String, rest: String, held: CountDownLatch): okhttp3.Response =
        steppedStream(request, listOf(CountDownLatch(0) to first, held to rest))

    /** ChatGPT's answer to [request] streamed a part at a time, each once its latch lets it. */
    private fun steppedStream(
        request: Request,
        steps: List<Pair<CountDownLatch, String>>,
        onRead: () -> Unit = {},
        onClose: () -> Unit = {}
    ): Response {
        val parts = ArrayDeque(steps)
        val source = object : okio.Source {
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                val (gate, part) = parts.removeFirstOrNull() ?: return -1
                onRead()
                gate.await()
                val bytes = part.encodeToByteArray()
                sink.write(bytes)
                return bytes.size.toLong()
            }

            override fun timeout() = okio.Timeout.NONE

            override fun close() = onClose()
        }
        val body = source.buffer().asResponseBody(null)
        return FakeSpotify.html(request, "").newBuilder().body(body).build()
    }

    @Test
    fun linesChatGptWasStillTranslatingWhenACopyTimesTheWordsLandOnTheirLinesAndAreAskedForOnce() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val copying = CountDownLatch(1)
        val streaming = CountDownLatch(1)
        val translating = java.util.concurrent.atomic.AtomicInteger()
        fun asked(request: okhttp3.Request) = JSONObject(okio.Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi, chatGptFirst = { request ->
            val body = request.takeIf { it.url.toString() == ChatGpt.RESPONSES_URL }?.let(::asked)
            val lines = body?.takeIf { it.getString("instructions").startsWith("You translate") }?.getJSONArray("input")?.getJSONObject(0)?.getString("content")?.let(::JSONArray)
            val answer = lines?.let { JSONArray((0 until it.length()).map { i -> "<${it.getString(i)}>" }).toString() }
            when {
                answer == null -> null
                // The first translation, the lines as they were, comes a line at a time, and stops after the first.
                translating.getAndIncrement() == 0 -> heldStream(request, FakeOpenAi.stream(answer.substringBefore(",") + ",", end = null), FakeOpenAi.stream(answer.substringAfter(",")), streaming)
                else -> FakeSpotify.html(request, FakeOpenAi.stream(answer))
            }
        })
        until("the first line translated") { model.uiState.learning.translations.firstOrNull() == "<都会の夜>" }
        assertTrue(model.uiState.learning.translating)
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        // What came so far moves with its line.
        assertEquals(listOf("<都会の夜>", null), model.uiState.learning.translations)
        streaming.countDown()
        until("the lines now translated") { model.uiState.learning.translations == listOf("<都会の夜>", "<夜の海>") && !model.uiState.learning.translating }
        // Asked once, as the song's lines, and then the song's name.
        assertEquals(2, translating.get())
    }

    @Test
    fun linesChatGptStreamsAfterACopyTimedTheWordsShowOnTheirLinesAsTheyCome() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val copying = CountDownLatch(1)
        val first = CountDownLatch(1)
        val rest = CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        fun asked(request: okhttp3.Request) = JSONObject(okio.Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi, chatGptFirst = { request ->
            val body = request.takeIf { it.url.toString() == ChatGpt.RESPONSES_URL }?.let(::asked)
            val lines = body?.takeIf { it.getString("instructions").startsWith("You translate") }?.getJSONArray("input")?.getJSONObject(0)?.getString("content")?.let(::JSONArray)
            val answer = lines?.let { JSONArray((0 until it.length()).map { i -> "<${it.getString(i)}>" }).toString() }
            // The lines as they were, the first only once the copy timed them, then the rest.
            answer?.takeIf { asked.compareAndSet(false, true) }?.let {
                steppedStream(request, listOf(first to FakeOpenAi.stream(it.substringBefore(",") + ",", end = null), rest to FakeOpenAi.stream(it.substringAfter(","))))
            }
        })
        until("asked to translate") { asked.get() && model.uiState.learning.translating }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        first.countDown()
        // Shown as it comes, on its line, while the rest is still being written.
        until("the first line translated") { model.uiState.learning.translations == listOf("<都会の夜>", null) }
        assertTrue(model.uiState.learning.translating)
        rest.countDown()
        until("the lines translated") { model.uiState.learning.translations == listOf("<都会の夜>", "<夜の海>") && !model.uiState.learning.translating }
    }

    @Test
    fun readingsChatGptWasStillPuttingRightWhenACopyTimesTheWordsLandOnTheirLines() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val checking = CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        // ChatGPT reads 海 of the third line as かい, once the copy timed the words.
        openAi.reply = { body ->
            200 to FakeOpenAi.stream(
                if ("You check the readings" in body.getString("instructions")) {
                    asked.set(true)
                    checking.await()
                    """[{"line": 3, "kanji": "海", "reading": "かい"}]"""
                } else {
                    "[]"
                }
            )
        }
        val copying = CountDownLatch(1)
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi)
        until("asked to check the readings") { asked.get() }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        assertEquals(readByTheCopy, model.uiState.learning.lines)
        checking.countDown()
        until("put right") { model.uiState.learning.lines.getOrNull(1)?.parts?.any { it.by == Reader.CHATGPT } == true }
        assertEquals(Ruby("海", "かい", Reader.CHATGPT), model.uiState.learning.lines[1].parts.last())
        assertEquals(readingOf("都会の夜"), model.uiState.learning.lines[0])
    }

    /** Stop the reader at its first byte, then between two pieces of the same reply. */
    private inner class LineStream(private val instruction: String, private val answer: String) {
        private val requests = java.util.concurrent.atomic.AtomicInteger()
        private val started = CountDownLatch(1)
        private val first = CountDownLatch(1)
        private val rest = CountDownLatch(1)
        private val closed = CountDownLatch(1)

        fun respond(request: Request): Response? {
            if (request.url.toString() != ChatGpt.RESPONSES_URL || instruction !in JSONObject(FakeSpotify.bodyOf(request)).getString("instructions")) return null
            requests.incrementAndGet()
            return steppedStream(
                request,
                listOf(first to FakeOpenAi.stream(answer.take(3), end = null), rest to FakeOpenAi.stream(answer.drop(3))),
                onRead = started::countDown, onClose = closed::countDown
            )
        }

        private lateinit var pending: Set<Job>

        fun start(model: MainViewModel, request: () -> Unit) {
            val before = model.jobs()
            request()
            pending = model.jobs() - before
            until("reading the original reply") { started.count == 0L }
        }

        fun finish(cancelled: Boolean = false, partial: (() -> Boolean)? = null) {
            first.countDown()
            try {
                if (partial != null) until("the first part on the moved line", partial)
            } finally {
                rest.countDown()
            }
            ended(pending)
            assertEquals("the response closed", 0L, closed.count)
            assertEquals("cancel only a removed line", cancelled, pending.single().isCancelled)
            assertEquals(1, requests.get())
        }
    }

    /** The sheet can lose an answer as it's rewritten, before a reply already on the wire finishes. */
    @Test
    fun anAnswerDoesNotPutHelpBackOnAClearedSheet() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chat = account(openAi, accountFile(), signedIn = true)
        val model = model()
        val tutor = ChatGptTutor(chat, LookupCache(File.createTempFile("help", ".json").apply { delete() }, Dispatchers.Unconfined))
        val sea = Word("海")
        val sheet = androidx.compose.runtime.mutableStateOf(UiState(lyricsFor = song, lyrics = "夜の海", word = WordMeaning(sea)))
        val help = Tutoring(sheet, model.viewModelScope, tutor, null, SavedLinesStore(prefs()), { "en" }, { true }) { line, _ -> line }
        val explanation = LineStream("explain that line", "Hello")
        val examples = LineStream("example sentences", """[{"sentence":"海が見える","meaning":"I see the sea"}]""")
        fake.handler = { request -> explanation.respond(request) ?: examples.respond(request) ?: checkNotNull(openAi.answer(request)) }
        explanation.start(model) { help.explainLine(0) }
        examples.start(model) { help.findExamples(0) }
        assertTrue(sheet.value.learning.explanation?.writing == true)
        assertNotNull(sheet.value.learning.examples)
        sheet.value = sheet.value.copy(learning = Learning())
        explanation.finish()
        examples.finish()
        assertEquals(Learning(), sheet.value.learning)
        assertTrue(sheet.value.savedLines.isEmpty())
    }

    @Test
    fun aRemovedVerseLosesItsFinishedHelpEvenWithoutARequest() {
        val help = Learning(
            explanation = LineExplanation(1, "The sea", done = true),
            questionsAbout = 1, questions = listOf(LineQuestion("why", "Because", done = true)),
            examples = WordExamples(Word("海"), 1)
        )
        val sheet = androidx.compose.runtime.mutableStateOf(UiState(lyricsFor = song, lyrics = "City", learning = help))
        val tutoring = Tutoring(sheet, model().viewModelScope, null, null, SavedLinesStore(prefs()), { "en" }, { true }) { line, _ -> line }
        tutoring.linesMoved(MovedLines(listOf("City", "Sea"), listOf("City"))::of)
        assertEquals(Learning(), sheet.value.learning)
    }

    /**
     * Words whose line [line] ChatGPT explained, and is still giving example sentences of 海 for when another copy of the
     * song times them without their blank line, till it answers: the examples as the words were timed, and the model.
     */
    private fun examplesAskedWhileACopyTimesThem(line: Int): Pair<WordExamples?, MainViewModel> {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val copying = CountDownLatch(1)
        val stream = LineStream("example sentences", """[{"sentence":"海が見える","meaning":"I see the sea"}]""")
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi, chatGptFirst = stream::respond)
        until("signed in, and translated") { model.uiState.chatGpt.email != null && model.uiState.learning.translations.isNotEmpty() }
        model.tutoring.explainLine(line)
        until("explained") { model.uiState.learning.explanation?.done == true }
        model.tutoring.lookUpWord(Word("海"), line)
        stream.start(model) { model.tutoring.findExamples(line) }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        val then = model.uiState.learning.examples
        stream.finish(cancelled = line == 1)
        return then to model
    }

    @Test
    fun examplesStillBeingWrittenForALineThatStaysWhereItWasLandOnIt() {
        val (then, model) = examplesAskedWhileACopyTimesThem(0)
        assertEquals(0, then?.index)
        until("the examples") { model.uiState.learning.examples?.asking?.value != null }
        assertEquals(0, model.uiState.learning.examples?.index)
    }

    @Test
    fun aRemovedLineReceivesNoLateExamples() {
        val (then, model) = examplesAskedWhileACopyTimesThem(1)
        assertNull(then)
        assertNull(model.uiState.learning.examples)
    }

    @Test
    fun examplesStillBeingWrittenFollowTheirLineAfterTiming() {
        val (then, model) = examplesAskedWhileACopyTimesThem(2)
        assertEquals(1, then?.index)
        until("the examples") { model.uiState.learning.examples?.asking?.value != null }
        val examples = model.uiState.learning.examples
        assertEquals(1, examples?.index)
        assertEquals(listOf(Example("海が見える", "I see the sea")), examples?.asking?.value)
    }

    /**
     * Words whose line 夜の海 ChatGPT explained, gave [examples] for, as its answer, and a question about line [asking] was
     * asked of, answered before or after the move, when another copy of the song times the words without their blank line.
     */
    private fun askedOfALineWhileACopyTimesThem(examples: String, asking: Int, answered: Boolean = false): MainViewModel {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val copying = CountDownLatch(1)
        val stream = LineStream("Answer the last question", "Because")
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi, chatGptFirst = stream::respond)
        until("signed in") { model.uiState.chatGpt.email != null }
        model.tutoring.explainLine(2)
        until("explained") { model.uiState.learning.explanation?.done == true }
        openAi.reply = { body -> 200 to FakeOpenAi.stream(if ("example sentences" in body.getString("instructions")) examples else "Hello") }
        model.tutoring.lookUpWord(Word("海"), 2)
        model.tutoring.findExamples(2)
        until("the examples") { model.uiState.learning.examples?.asking?.let { it.value != null || it.failed } == true }
        stream.start(model) { model.tutoring.askAboutLine(asking, "why") }
        assertEquals(asking, model.uiState.learning.questionsAbout)
        if (answered) {
            stream.finish()
            until("answered") { model.uiState.learning.questions.lastOrNull()?.done == true }
        }
        copying.countDown()
        until("the words timed by the copy") { idle(); model.uiState.lyricLines.size == 2 }
        val learning = model.uiState.learning
        assertEquals(1, learning.explanation?.index)
        assertEquals("Hello", learning.explanation?.text)
        assertEquals(1, learning.examples?.index)
        if (!answered) {
            when (asking) {
                1 -> assertNull(learning.questionsAbout)
                else -> {
                    assertEquals(if (asking == 0) 0 else 1, learning.questionsAbout)
                    assertEquals(listOf(LineQuestion("why")), learning.questions)
                }
            }
            if (asking == 2) stream.finish {
                val now = model.uiState.learning
                now.questionsAbout == 1 && now.questions == listOf(LineQuestion("why", "Bec"))
            } else stream.finish(cancelled = asking == 1)
        }
        return model
    }

    @Test
    fun whatChatGptSaidOfALineMovesWithItWhenACopyTimesTheWords() {
        val model = askedOfALineWhileACopyTimesThem("""[{"sentence":"海が見える","meaning":"I see the sea"}]""", asking = 2, answered = true)
        val learning = model.uiState.learning
        assertEquals(listOf(Example("海が見える", "I see the sea")), learning.examples?.asking?.value)
        // Asked, and answered, before the words were timed anew: they're still about 夜の海, where it is now.
        assertEquals(1, learning.questionsAbout)
        assertEquals(listOf(LineQuestion("why", "Because", done = true)), learning.questions)
    }

    @Test
    fun aQuestionStillBeingAnsweredAboutALineThatStaysWhereItWasIsAnswered() {
        // Examples that couldn't be had are still for that line.
        val model = askedOfALineWhileACopyTimesThem("not a list", asking = 0)
        assertTrue(model.uiState.learning.examples?.asking?.failed == true)
        // 都会の夜 is still line 0: the question goes on.
        assertEquals(0, model.uiState.learning.questionsAbout)
        until("answered") { model.uiState.learning.questions.lastOrNull()?.done == true }
        assertEquals(listOf(LineQuestion("why", "Because", done = true)), model.uiState.learning.questions)
        assertEquals(0, model.uiState.learning.questionsAbout)
    }

    @Test
    fun aRemovedLineReceivesNoLateAnswer() {
        val model = askedOfALineWhileACopyTimesThem("not a list", asking = 1)
        assertNull(model.uiState.learning.questionsAbout)
        assertTrue(model.uiState.learning.questions.isEmpty())
    }

    @Test
    fun aQuestionStillBeingAnsweredFollowsItsLineAfterTiming() {
        val model = askedOfALineWhileACopyTimesThem("not a list", asking = 2)
        until("answered") { model.uiState.learning.questions.lastOrNull()?.done == true }
        assertEquals(1, model.uiState.learning.questionsAbout)
        assertEquals(listOf(LineQuestion("why", "Because", done = true)), model.uiState.learning.questions)
    }

    /**
     * Words whose line [line] ChatGPT is still explaining when another copy of the song times them without their blank
     * line, once ChatGPT answers: the explanation as the words were timed, and the model.
     */
    private fun explainedWhileACopyTimesThem(line: Int): Pair<LineExplanation?, MainViewModel> {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val copying = CountDownLatch(1)
        val stream = LineStream("explain that line", "Hello")
        val model = timedByACopy(copying = copying, chatGpt = chatGpt, openAi = openAi, chatGptFirst = stream::respond)
        until("signed in, and translated") { model.uiState.chatGpt.email != null && model.uiState.learning.translations.isNotEmpty() }
        stream.start(model) { model.tutoring.explainLine(line) }
        assertEquals(LineExplanation(line), model.uiState.learning.explanation)
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
        val then = model.uiState.learning.explanation
        if (line == 2) stream.finish { model.uiState.learning.explanation == LineExplanation(1, "Hel") }
        else stream.finish(cancelled = line == 1)
        return then to model
    }

    @Test
    fun aLineStillBeingExplainedThatStaysWhereItWasIsExplained() {
        // 都会の夜 is still line 0.
        val (then, model) = explainedWhileACopyTimesThem(0)
        assertEquals(LineExplanation(0), then)
        until("explained") { model.uiState.learning.explanation?.done == true }
        assertEquals(LineExplanation(0, "Hello", done = true), model.uiState.learning.explanation)
    }

    @Test
    fun anExplanationStillBeingWrittenFollowsItsLineAfterTiming() {
        val (then, model) = explainedWhileACopyTimesThem(2)
        assertEquals(LineExplanation(1), then)
        until("explained") { model.uiState.learning.explanation?.done == true }
        assertEquals(LineExplanation(1, "Hello", done = true), model.uiState.learning.explanation)
    }

    @Test
    fun aRemovedLineReceivesNoLateExplanation() {
        val (then, model) = explainedWhileACopyTimesThem(1)
        assertNull(then)
        assertNull(model.uiState.learning.explanation)
    }

    /**
     * Words timed too fast to sing, with a blank line, each line repeated as [line] is till another copy of the song times
     * them, which has no blank line; what's repeated then, and where the app was sent since.
     */
    private fun repeatedWhileACopyTimesThem(line: Int): Pair<Int?, List<Long>> {
        val copying = CountDownLatch(1)
        val playback = FakePlayback()
        val model = timedByACopy(
            words = listOf("都会の夜", "", "夜の海", "星の空"), keptAt = listOf(0L, 100L, 200L, 300L),
            copy = "[00:10.00] 都会の夜\\n[00:20.00] 夜の海\\n[00:30.00] 星の空", copying = copying, playback = playback
        )
        until("the words timed as found") { model.uiState.lyricLines.size == 4 }
        model.repeatLine(line)
        assertEquals(line, model.uiState.repeating)
        val sent = playback.seeks.size
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 3 }
        idle()
        // Read as their lines are, too.
        assertEquals(listOf("夜の海", "星の空").map(::readingOf), model.uiState.learning.lines.drop(1))
        return model.uiState.repeating to playback.seeks.drop(sent)
    }

    @Test
    fun aLineRepeatedWhenACopyTimesTheWordsWithoutTheirBlankLineIsRepeatedWhereItsSungNow() {
        val (repeating, sent) = repeatedWhileACopyTimesThem(2)
        assertEquals(1, repeating)
        // From where the copy has it, 20 s, no longer 0.2 s.
        assertEquals(listOf(20_000L), sent)
    }

    @Test
    fun aBlankLineRepeatedWhenACopyLeavesItOutStopsBeingRepeated() {
        val (repeating, sent) = repeatedWhileACopyTimesThem(1)
        assertNull(repeating)
        assertEquals(emptyList<Long>(), sent)
    }

    @Test
    fun choosingAnOldRepeatSurvivesReopeningAndCannotBeChangedByALateTap() {
        val store = SavedLinesStore(prefs())
        val old = SavedLine("Bring me home", title = song.title, artist = song.artist)
        val other = old.copy(artist = "Another band")
        val unique = old.copy(text = "One more verse")
        val opening = old.copy(text = "After dark")
        store.addAll(listOf(unique, other, old, opening))
        val chorus = listOf(opening.text, old.text, "Before dawn")
        val timed = chorus + chorus + unique.text
        fun open() = timedByACopy(
            words = chorus + "" + chorus + unique.text,
            copy = timed.mapIndexed { i, text -> "[00:${10 + 5 * i}.00] $text" }.joinToString("\\n")
        )
        val model = open()
        val cues = model.uiState.lyricLines
        assertEquals(40_000L, model.uiState.savedLines.single { it.text == unique.text }.startMs)
        fun card() = store.load().single { it.isSame(old) }
        val saved = card()
        assertFalse(saved.timed)
        model.useLineTime(model.uiState.savedLines.single { it.isSame(opening) }, 0, cues.first())
        assertEquals(10_000L, store.load().single { it.isSame(opening) }.startMs)
        model.useLineTime(other, 4, cues[4])
        // The same cue may still exist elsewhere after the sheet changes.
        model.useLineTime(saved, 1, cues[4])
        model.useLineTime(saved, cues.size, cues[4])
        model.useLineTime(saved, 4, cues[4].copy(timeMs = 30_001))
        assertEquals(saved, card())
        model.useLineTime(saved, 4, cues[4])
        assertEquals(30_000L, card().startMs)
        assertEquals(35_000L, card().endMs)
        model.useLineTime(saved, 1, cues[1])
        model.dismissLyrics()
        model.useLineTime(saved, 1, cues[1])
        assertFalse(store.load().single { it.isSame(other) }.timed)
        val reopened = open()
        val choice = reopened.uiState.savedLines.single { it.isSame(old) }
        assertEquals(30_000L, choice.startMs)
        assertEquals(35_000L, choice.endMs)
        assertEquals(SavedRepeat.of(timed, 4, 1, 2), choice.repeat)
    }

    @Test
    fun aRepeatedLineKeepsItsOwnAudioWhenTimingDropsTheGapBetweenChoruses() {
        val chorus = listOf("After dark", "Bring me home", "Before dawn")
        val timed = chorus + chorus
        val copying = CountDownLatch(1)
        val model = timedByACopy(
            words = chorus + "" + chorus,
            copy = timed.mapIndexed { i, line -> "[00:${10 + 5 * i}.00] $line" }.joinToString("\\n"),
            copying = copying
        )
        try {
            model.toggleSavedLine(5)
            assertFalse(model.uiState.savedLines.single().timed)
        } finally {
            copying.countDown()
        }
        until("the copy times both choruses") { model.uiState.lyricLines.size == timed.size && !model.findingWords }
        val card = SavedLinesStore(prefs()).load().single()
        assertEquals("Bring me home", card.text)
        assertEquals(30_000L, card.startMs)
        assertEquals(35_000L, card.endMs)
    }

    @Test
    fun aLineKeptBeforeACopyTimedTheWordsIsTimedByIt() {
        SavedLinesStore(prefs()).addAll(listOf(SavedLine("夜の海", title = "Hush", artist = "Band")))
        val model = timedByACopy()
        val saved = model.uiState.savedLines.single()
        assertEquals(20_000L, saved.startMs)
        assertTrue(saved.timed)
    }

    @Test
    fun reopeningAKeptSheetRetriesWritingTheWordsInTheirOwnScriptAfterABrokenReply() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val romaji = listOf("ashita no sora wa aoi kara", "kimi to aruku michi de", "boku wa zutto matte iru yo")
        val japanese = listOf("明日の空は青いから", "君と歩く道で", "僕はずっと待っているよ")
        val tries = java.util.concurrent.atomic.AtomicInteger()
        openAi.reply = { body ->
            val reply = when {
                "restore song lyrics written in romaji" !in body.getString("instructions") -> "[]"
                tries.incrementAndGet() == 1 -> JSONArray(listOf("明日の空は\n青いから") + japanese.drop(1)).toString()
                else -> JSONArray(japanese).toString()
            }
            200 to FakeOpenAi.stream(reply)
        }
        val model = timedByACopy(
            words = romaji, chatGpt = chatGpt, openAi = openAi,
            copy = "[00:10.00] ashita no sora wa aoi kara\\n[00:20.00] kimi to aruku michi de\\n[00:30.00] boku wa zutto matte iru yo"
        )
        until("the original words with the failed reply finished") { tries.get() == 1 && model.wordsReadyToKeep() }
        assertEquals(romaji, model.uiState.wordLines)
        repeat(2) {
            model.dismissLyrics()
            model.playerLyrics()
            until("the restored words ready to keep") {
                model.uiState.wordLines == japanese && model.wordsReadyToKeep()
            }
            assertEquals(2, tries.get())
        }
    }

    @Test
    fun wordsChatGptWroteInTheirOwnScriptStaySoEachOnItsLineWhenACopyTimesThem() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val romaji = listOf("ashita no sora wa aoi kara", "", "kimi to aruku michi de", "boku wa zutto matte iru yo")
        val japanese = listOf("明日の空は青いから", "", "君と歩く道で", "僕はずっと待っているよ")
        openAi.reply = { body -> 200 to FakeOpenAi.stream(if ("restore song lyrics written in romaji" in body.getString("instructions")) JSONArray(japanese).toString() else "[]") }
        val copying = CountDownLatch(1)
        // Found in romaji, with a blank line between the verses.
        val model = timedByACopy(
            words = romaji,
            copy = "[00:10.00] ashita no sora wa aoi kara\\n[00:20.00] kimi to aruku michi de\\n[00:30.00] boku wa zutto matte iru yo",
            copying = copying, chatGpt = chatGpt, openAi = openAi
        )
        until("written in Japanese, and read") { model.uiState.learning.fromRomaji && model.uiState.wordLines == japanese && model.uiState.learning.lines.size == 4 }
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.size == 3 }
        val shown = japanese.filter { it.isNotEmpty() }
        // Still in Japanese, each line where the copy times it, read as itself.
        assertEquals(listOf(10_000L, 20_000L, 30_000L), model.uiState.lyricLines.map { it.timeMs })
        assertEquals(lineKeys(romaji.filter { it.isNotEmpty() }), model.uiState.learning.originalLineKeys)
        assertEquals(shown, model.uiState.wordLines)
        assertEquals(shown.map(::readingOf), model.uiState.learning.lines)
        // And so as they're put in time.
        model.nudgeSync(500)
        assertEquals(shown, model.uiState.wordLines)
    }

    @Test
    fun wordsStillBeingWrittenInTheirOwnScriptWhenACopyTimesThemLandOnTheTimedLines() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val chatGpt = account(openAi, accountFile(), signedIn = true)
        val romaji = listOf("ashita no sora wa aoi kara", "", "kimi to aruku michi de", "boku wa zutto matte iru yo")
        val japanese = listOf("明日の空は青いから", "", "君と歩く道で", "僕はずっと待っているよ")
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        val restoring = CountDownLatch(1)
        openAi.reply = { body ->
            if ("restore song lyrics written in romaji" in body.getString("instructions")) {
                asked.set(true)
                restoring.await()
                200 to FakeOpenAi.stream(JSONArray(japanese).toString())
            } else {
                200 to FakeOpenAi.stream("[]")
            }
        }
        val copying = CountDownLatch(1)
        try {
            val model = timedByACopy(
                words = romaji,
                copy = "[00:10.00] ashita no sora wa aoi kara\\n[00:20.00] kimi to aruku michi de\\n[00:30.00] boku wa zutto matte iru yo",
                copying = copying, chatGpt = chatGpt, openAi = openAi
            )
            until("asking ChatGPT to write the words in Japanese") { asked.get() }
            // Another copy times the words, leaving out the blank line, while ChatGPT is still answering.
            copying.countDown()
            until("the words timed by the copy") { model.uiState.lyricLines.size == 3 }
            assertFalse(model.uiState.learning.fromRomaji)
            // ChatGPT answers for the 4 untimed lines; the restoration still lands on the 3 timed lines.
            restoring.countDown()
            val shown = japanese.filter { it.isNotEmpty() }
            until("written in Japanese on the timed lines, and read") {
                model.uiState.learning.fromRomaji && model.uiState.wordLines == shown && model.uiState.learning.lines == shown.map(::readingOf)
            }
            assertEquals(listOf(10_000L, 20_000L, 30_000L), model.uiState.lyricLines.map { it.timeMs })
            assertEquals(lineKeys(romaji.filter { it.isNotEmpty() }), model.uiState.learning.originalLineKeys)
            model.nudgeSync(500)
            assertEquals(shown, model.uiState.wordLines)
        } finally {
            copying.countDown()
            restoring.countDown()
        }
    }

    @Test
    fun untranslatedSongTimedWhileDetectingLanguageKeepsNullTranslationsAligned() {
        val copying = CountDownLatch(1)
        val detecting = CompletableDeferred<String?>()
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        val language = LyricsLanguage {
            asked.set(true)
            detecting.await()
        }
        try {
            val model = timedByACopy(copying = copying, lyricsLanguage = language)
            until("detecting the song's language") { asked.get() && model.uiState.learning.translating }
            // Another copy times the words without the blank line while language detection suspends.
            copying.countDown()
            until("the words timed by the copy") { model.uiState.lyricLines.size == 2 }
            // Song is already in the language being translated into ("en"): no translations needed.
            detecting.complete("en")
            until("language detection finished") { !model.uiState.learning.translating }
            assertEquals(listOf(null, null), model.uiState.learning.translations)
        } finally {
            copying.countDown()
            detecting.complete(null)
        }
    }

    @Test
    fun aLineRepeatedWhenACopyTimesTheWordsWithTheSameLinesIsRepeatedWhereItsSungNow() {
        val copying = CountDownLatch(1)
        val playback = FakePlayback()
        val model = timedByACopy(
            words = listOf("都会の夜", "夜の海", "星の空"), keptAt = listOf(0L, 100L, 200L),
            copy = "[00:10.00] 都会の夜\\n[00:20.00] 夜の海\\n[00:30.00] 星の空", copying = copying, playback = playback
        )
        until("the words timed as found") { model.uiState.lyricLines.size == 3 }
        model.repeatLine(1)
        val sent = playback.seeks.size
        copying.countDown()
        until("the words timed by the copy") { model.uiState.lyricLines.firstOrNull()?.timeMs == 10_000L }
        idle()
        assertEquals(1, model.uiState.repeating)
        // From where the copy has it, 20 s, no longer 0.1 s.
        assertEquals(listOf(20_000L), playback.seeks.drop(sent))
    }

    @Test
    fun aTranslationThatFailedBeforeACopyTimesTheWordsIsAskedForAgain() {
        val copying = CountDownLatch(1)
        val asked = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val model = timedByACopy(google = { lines -> asked += lines; if (asked.size == 1) throw java.io.IOException("offline") }, copying = copying)
        until("the translation failed") { model.uiState.learning.translationFailed && !model.uiState.learning.translating }
        copying.countDown()
        until("translated as the copy times the words") { model.uiState.learning.translations == listOf("<都会の夜>", "<夜の海>") }
        assertFalse(model.uiState.learning.translationFailed)
        // Once offline, and once again.
        assertEquals(List(2) { listOf("都会の夜", "夜の海") }, asked.filter { it != listOf("Hush") })
    }

    @Test
    fun heardReadingsAndHumanRubyMoveWithTheirLinesWhenAnotherCopyTimesTheWords() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        val untimed = listOf("都会の夜", "", "明日の海")
        val copying = CountDownLatch(1)
        val ruby = """<span class="ruby"><span class="rb">海</span><span class="rt">かい</span></span>"""
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> {
                    copying.await(10, TimeUnit.SECONDS)
                    FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 都会の夜\n[00:09.00] 明日の海"}]""")
                }
                "utaten.com" -> {
                    if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                    else FakeSpotify.html(request, """<div class="hiragana" >都会の夜<br /><br />明日の${ruby}<br /></div>""")
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val dir = File(app.cacheDir, "moved-heard-readings").apply { deleteRecursively() }
        val lyrics = LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined)
        val kept = JSONObject().put("words", untimed.joinToString("\n")).put("provisional", true).put("source", "lrclib").put("lines", JSONArray())
        runBlocking { lyrics.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        val heardOnDisk = File(dir, "heard.json")
        runBlocking { HeardReadingStore(LookupCache(heardOnDisk, Dispatchers.Unconfined)).save(song, untimed, listOf(HeardReading(2, 0, "明日", "あした", "あす"))) }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = lyrics)
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(
            playback, lyricsFinder = finder, lookAhead = false,
            sungReadings = SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined),
            heardReadings = HeardReadingStore(LookupCache(heardOnDisk, Dispatchers.Unconfined))
        )
        try {
            model.playerLyrics()
            until("heard and human readings loaded on untimed lines") {
                model.uiState.learning.lines.size == 3 &&
                    model.uiState.learning.lines[2].parts.first() == Ruby("明日", "あす", Reader.HEARD) &&
                    model.uiState.learning.lines[2].parts.last() == Ruby("海", "かい", Reader.SUNG)
            }
            copying.countDown()
            until("the words timed by the other copy") { model.uiState.lyricLines.size == 2 }
            assertEquals(listOf("都会の夜", "明日の海"), model.uiState.wordLines)
            assertEquals(Ruby("明日", "あす", Reader.HEARD), model.uiState.learning.lines[1].parts.first())
            assertEquals(Ruby("海", "かい", Reader.SUNG), model.uiState.learning.lines[1].parts.last())
            val sheet = checkNotNull(model.learningField("heardReadingSheet"))
            assertEquals(listOf("都会の夜", "明日の海"), sheet.javaClass.getDeclaredMethod("getLines").invoke(sheet))
            assertEquals(listOf(HeardReading(1, 0, "明日", "あした", "あす")), sheet.javaClass.getDeclaredMethod("getFixes").invoke(sheet))
            val movedHuman = (sheet.javaClass.getDeclaredMethod("getHuman").invoke(sheet) as List<*>).filterIsInstance<ReadingFix>()
            assertTrue(movedHuman.any { it.line == 1 && it.kanji == "海" && it.reading == "かい" })
            val movedBase = (sheet.javaClass.getDeclaredMethod("getBase").invoke(sheet) as List<*>).filterIsInstance<LineReading>()
            assertEquals(2, movedBase.size)
            assertEquals(Ruby("明日", "あした"), movedBase[1].parts.first())
            assertEquals(Ruby("海", "かい", Reader.SUNG), movedBase[1].parts.last())
            assertEquals(model.uiState.learning.lines, sheet.javaClass.getDeclaredMethod("shown").invoke(sheet))
        } finally {
            copying.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun readingsHeardStillLoadingWhenAnotherCopyTimesTheWordsLandOnTheirMovedLines() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        val untimed = listOf("都会の夜", "", "明日の海")
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val ruby = """<span class="ruby"><span class="rb">海</span><span class="rt">かい</span></span>"""
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> {
                    check(asked.await(5, TimeUnit.SECONDS)) { "The heard-readings store was never asked" }
                    FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 都会の夜\n[00:09.00] 明日の海"}]""")
                }
                "utaten.com" -> {
                    if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                    else FakeSpotify.html(request, """<div class="hiragana" >都会の夜<br /><br />明日の${ruby}<br /></div>""")
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val dir = File(app.cacheDir, "late-heard-readings").apply { deleteRecursively() }
        val lyrics = LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined)
        val kept = JSONObject().put("words", untimed.joinToString("\n")).put("provisional", true).put("source", "lrclib").put("lines", JSONArray())
        runBlocking { lyrics.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        val heardOnDisk = File(dir, "heard.json")
        runBlocking { HeardReadingStore(LookupCache(heardOnDisk, Dispatchers.Unconfined)).save(song, untimed, listOf(HeardReading(2, 0, "明日", "あした", "あす"))) }
        val heardIo = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                asked.countDown()
                Thread { answer.await(10, TimeUnit.SECONDS); block.run() }.start()
            }
        }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = lyrics)
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(
            playback, lyricsFinder = finder, lookAhead = false,
            sungReadings = SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined),
            heardReadings = HeardReadingStore(LookupCache(heardOnDisk, heardIo))
        )
        try {
            model.playerLyrics()
            until("the words timed by the other copy") { model.uiState.lyricLines.size == 2 }
            assertEquals(listOf("都会の夜", "明日の海"), model.uiState.wordLines)
            val readings = model.learningField("readingsJob") as Job
            assertTrue("The heard-readings load must still be on its way", readings.isActive)
            answer.countDown()
            until("the heard and human readings landed on their moved line") {
                readings.isCompleted &&
                    model.uiState.learning.lines.getOrNull(1)?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) &&
                    model.uiState.learning.lines.getOrNull(1)?.parts?.lastOrNull() == Ruby("海", "かい", Reader.SUNG)
            }
            val sheet = checkNotNull(model.learningField("heardReadingSheet"))
            assertEquals(listOf("都会の夜", "明日の海"), sheet.javaClass.getDeclaredMethod("getLines").invoke(sheet))
            assertEquals(listOf(HeardReading(1, 0, "明日", "あした", "あす")), sheet.javaClass.getDeclaredMethod("getFixes").invoke(sheet))
            val movedHuman = (sheet.javaClass.getDeclaredMethod("getHuman").invoke(sheet) as List<*>).filterIsInstance<ReadingFix>()
            assertTrue(movedHuman.any { it.line == 1 && it.kanji == "海" && it.reading == "かい" })
            assertTrue(movedHuman.none { it.line == 2 })
        } finally {
            answer.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun readingsHeardForChangedWordsStayOffThem() = lateReadingsForChangedWords(LateReadings.HEARD)

    @Test
    fun utaTensReadingsForChangedWordsStayOffThem() = lateReadingsForChangedWords(LateReadings.UTATEN)

    @Test
    fun chatGptsReadingsForChangedWordsStayOffThem() = lateReadingsForChangedWords(LateReadings.CHATGPT)

    private enum class LateReadings { HEARD, UTATEN, CHATGPT }

    /**
     * Words are shown while [late] (heard readings on disk, UtaTen, or ChatGPT) is still answering. Meanwhile the
     * same song's shown lines change text so a line no longer matches any line [late] was asked about. Once [late]
     * answers, it leaves the shown readings, heard-readings sheet, saved cards, and later reading sources untouched.
     */
    private fun lateReadingsForChangedWords(late: LateReadings) {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        val original = listOf("都会の夜", "明日の海")
        val changed = listOf(LyricLine(3_000L, "都会の夜"), LyricLine(9_000L, "別の海"))
        val savedBefore = SavedLine(
            "都会の夜", reading = "みやこのよる", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("都会", "みやこ"), Ruby("の"), Ruby("夜", "よる"))
        )
        SavedLinesStore(prefs()).addAll(listOf(savedBefore))
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val heardLoads = java.util.concurrent.atomic.AtomicInteger(0)
        val chatGptCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val ruby = """<span class="ruby"><span class="rb">都会</span><span class="rt">まち</span></span>"""
        val openAi = FakeOpenAi(System::currentTimeMillis)
        openAi.reply = {
            chatGptCalls.incrementAndGet()
            if (late == LateReadings.CHATGPT && asked.count > 0) {
                asked.countDown()
                answer.await(10, TimeUnit.SECONDS)
            }
            200 to FakeOpenAi.stream("""[{"line":1,"kanji":"都会","reading":"まち"}]""")
        }
        val chatGpt = if (late != LateReadings.HEARD) account(openAi, accountFile(), signedIn = true) else null
        fake.handler = { request ->
            openAi.answer(request) ?: when (request.url.host) {
                "utaten.com" -> {
                    if (late == LateReadings.UTATEN && asked.count > 0) {
                        asked.countDown()
                        answer.await(10, TimeUnit.SECONDS)
                    }
                    if (late == LateReadings.CHATGPT) {
                        FakeSpotify.html(request, "歌詞が見つかりませんでした")
                    } else if (request.url.encodedPath == "/search") {
                        FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                    } else {
                        FakeSpotify.html(request, """<div class="hiragana" >${ruby}の夜<br />明日の海<br /></div>""")
                    }
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val dir = File(app.cacheDir, "changed-words-${late.name.lowercase()}").apply { deleteRecursively() }
        val lyrics = LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined)
        val kept = JSONObject().put("words", original.joinToString("\n")).put("provisional", false).put("source", "lrclib").put("lines", JSONArray())
        runBlocking { lyrics.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        val heardOnDisk = File(dir, "heard.json")
        if (late == LateReadings.HEARD) {
            runBlocking { HeardReadingStore(LookupCache(heardOnDisk, Dispatchers.Unconfined)).save(song, original, listOf(HeardReading(0, 0, "都会", "とかい", "まち"))) }
        }
        val heardIo = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                heardLoads.incrementAndGet()
                if (late == LateReadings.HEARD) {
                    asked.countDown()
                    Thread { answer.await(10, TimeUnit.SECONDS); block.run() }.start()
                } else {
                    block.run()
                }
            }
        }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = lyrics)
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(
            playback, lyricsFinder = finder, lookAhead = false,
            sungReadings = SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined),
            heardReadings = HeardReadingStore(LookupCache(heardOnDisk, heardIo)),
            chatGpt = chatGpt,
            tutor = chatGpt?.let { ChatGptTutor(it, LookupCache(File(dir, "tutor.json"), Dispatchers.Unconfined)) }
        )
        try {
            model.playerLyrics()
            until("waiting for $late") { asked.count == 0L }
            val readings = model.learningField("readingsJob") as Job
            assertTrue("The late source must still be on its way", readings.isActive)
            // Same song stays shown, while a line's text changes so MovedLines(original, now).from contains null.
            MainViewModel::class.java.getDeclaredMethod("setUiState", UiState::class.java)
                .apply { isAccessible = true }
                .invoke(model, model.uiState.copy(lyricLines = changed))
            assertEquals(listOf("都会の夜", "別の海"), model.uiState.wordLines)
            val heardLoadsBeforeAnswer = heardLoads.get()
            answer.countDown()
            until("the late source answered") { readings.isCompleted }
            idle()
            assertEquals(Ruby("都会", "とかい"), model.uiState.learning.lines.first().parts.first())
            assertTrue(model.uiState.learning.lines.flatMap { it.parts }.none { it.reading == "まち" })
            assertEquals("みやこのよる", model.uiState.savedLines.single().reading)
            when (late) {
                LateReadings.HEARD -> {
                    assertNull(model.learningField("heardReadingSheet"))
                    assertEquals(0, fake.requestedUrls.count { "utaten.com" in it })
                }
                LateReadings.UTATEN -> {
                    assertEquals(heardLoadsBeforeAnswer, heardLoads.get())
                    assertEquals(0, chatGptCalls.get())
                }
                LateReadings.CHATGPT -> {
                    assertEquals(heardLoadsBeforeAnswer, heardLoads.get())
                    assertEquals(1, chatGptCalls.get())
                }
            }
        } finally {
            answer.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun priorHumanRubyStaysOnItsMovedLineWhenRereadingSuspendsAcrossRetime() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        val untimed = listOf("", "海の夜", "明日の海")
        val copying = CountDownLatch(1)
        val uniDicFetch = CountDownLatch(1)
        val readingSuspended = CountDownLatch(1)
        val resumeReading = CountDownLatch(1)
        val holdReading = java.util.concurrent.atomic.AtomicBoolean(false)
        val utatenSearchCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val ruby = """<span class="ruby"><span class="rb">海</span><span class="rt">かい</span></span>"""
        val jar = TestUniDic.jar.readBytes()
        fake.handler = { request ->
            when {
                request.url.toString() == "https://maven.test/unidic.jar" -> {
                    uniDicFetch.await(10, TimeUnit.SECONDS)
                    FakeSpotify.image(request, jar)
                }
                request.url.host == "lrclib.net" -> {
                    copying.await(10, TimeUnit.SECONDS)
                    FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 海の夜\n[00:09.00] 明日の海"}]""")
                }
                request.url.host == "utaten.com" -> {
                    if (request.url.encodedPath == "/search") {
                        if (utatenSearchCalls.incrementAndGet() == 1) {
                            FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Hush</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                        } else {
                            FakeSpotify.html(request, "歌詞が見つかりませんでした")
                        }
                    } else {
                        FakeSpotify.html(request, """<div class="hiragana" ><br />海の夜<br />明日の${ruby}<br /></div>""")
                    }
                }
                else -> FakeSpotify.html(request, "")
            }
        }
        val dir = File(app.cacheDir, "prior-human-reread-retime").apply { deleteRecursively() }
        val lyrics = LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined)
        val kept = JSONObject().put("words", untimed.joinToString("\n")).put("provisional", true).put("source", "lrclib").put("lines", JSONArray())
        runBlocking { lyrics.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        val heardOnDisk = File(dir, "heard.json")
        val systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (holdReading.compareAndSet(true, false)) {
                    Thread {
                        readingSuspended.countDown()
                        resumeReading.await(10, TimeUnit.SECONDS)
                        block.run()
                    }.start()
                } else {
                    block.run()
                }
            }
        }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = lyrics)
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(
            playback, lyricsFinder = finder, lookAhead = false,
            sungReadings = SungReadings(fake.client(), ioDispatcher = Dispatchers.Unconfined),
            heardReadings = HeardReadingStore(LookupCache(heardOnDisk, Dispatchers.Unconfined)),
            systemDispatcher = systemDispatcher,
            uniDic = UniDic(fake.client(), File(dir, "unidic"), mayFetch = { true }, ioDispatcher = Dispatchers.IO, url = "https://maven.test/unidic.jar", room = 0)
        )
        try {
            model.playerLyrics()
            until("initial untimed readings with human ruby loaded") {
                model.uiState.learning.lines.size == 3 &&
                    model.uiState.learning.lines[2].parts.last() == Ruby("海", "かい", Reader.SUNG)
            }
            holdReading.set(true)
            uniDicFetch.countDown()
            until("reread suspended on systemDispatcher") { readingSuspended.count == 0L }
            copying.countDown()
            until("the words timed by the other copy while reread is suspended") { model.uiState.lyricLines.size == 2 }
            resumeReading.countDown()
            until("reread finished") {
                val job = model.learningField("readingsJob") as? Job
                job != null && job.isCompleted && !model.uiState.learning.readingsUnfinished && model.uiState.learning.lines.size == 2
            }
            assertEquals(listOf("海の夜", "明日の海"), model.uiState.wordLines)
            assertEquals(Ruby("海", "うみ"), model.uiState.learning.lines[0].parts.first())
            assertEquals(Ruby("海", "かい", Reader.SUNG), model.uiState.learning.lines[1].parts.last())
            val sheet = checkNotNull(model.learningField("heardReadingSheet"))
            val movedHuman = (sheet.javaClass.getDeclaredMethod("getHuman").invoke(sheet) as List<*>).filterIsInstance<ReadingFix>()
            assertTrue(movedHuman.any { it.line == 1 && it.kanji == "海" && it.reading == "かい" })
            assertTrue(movedHuman.none { it.line == 0 })
        } finally {
            copying.countDown()
            uniDicFetch.countDown()
            resumeReading.countDown()
            Readings.uniDic = null
            dir.deleteRecursively()
        }
    }

    @Test
    fun aLateLyricsAnswerCannotReplaceTheNextSongsWords() = lateLyrics { model, playback ->
        val next = MusicMetadata("Moon", "Luna")
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        until("the next song's words") { model.uiState.lyricsFor == next && model.uiState.lyrics.contains("Moon words") }
    }

    @Test
    fun aLateLyricsAnswerCannotReopenClosedWords() = lateLyrics { model, _ ->
        model.dismissLyrics()
        assertNull(model.uiState.lyricsFor)
    }

    /** Their letters alone, they'd both be the band's one song with no name. */
    @Test
    fun wordsShownForASongNamedBySignsAreNotShownForAnother() {
        val note = MusicMetadata("♪", "Band")
        val star = MusicMetadata("★", "Band")
        val file = File.createTempFile("lyrics", ".json").apply { delete() }
        val cache = LookupCache(file, Dispatchers.Unconfined)
        runBlocking {
            for ((song, words) in listOf(note to "Of the note", star to "Of the star")) {
                cache.put("${LyricsFinder.CACHE_VERSION}\u0000${RecordingKey.ofWords(song)}", """{"words":"$words","lines":[]}""")
            }
        }
        val playback = FakePlayback()
        val model = lyricsModel(playback, song = note, cache = cache)
        for ((song, words) in listOf(note to "Of the note", star to "Of the star", note to "Of the note")) {
            playback.playing.value = null
            playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
            until("the words of ${song.title}") { model.uiState.lyricsFor == song && model.uiState.lyrics == words }
        }
        file.delete()
    }

    private fun lateLyrics(leave: (MainViewModel, FakePlayback) -> Unit) {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host != "lrclib.net") FakeSpotify.html(request, "")
            else if (request.url.toString().contains("Hush")) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
                FakeSpotify.html(request, timed)
            } else {
                FakeSpotify.html(request, """[{"trackName":"Moon","artistName":"Luna","duration":60,"plainLyrics":"Moon words"}]""")
            }
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0)
        val model = playingModel(playback, lyricsFinder = finder, lookAhead = false)
        try {
            model.playerLyrics()
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            val session = MainViewModel::class.java.getDeclaredField("lyricsSession").apply { isAccessible = true }.get(model)
            val field = LyricsSession::class.java.getDeclaredField("lyricsJob").apply { isAccessible = true }
            val old = field.get(session) as Job
            leave(model, playback)
            val expectedSong = model.uiState.lyricsFor
            val expectedWords = model.uiState.lyrics
            release.countDown()
            until("the old lookup finished") { old.isCompleted }
            idle()
            assertEquals(expectedSong, model.uiState.lyricsFor)
            assertEquals(expectedWords, model.uiState.lyrics)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun closingWordsStopsTheirAppFollowerBeforeItCanSetTheClockAgain() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        val withWords = playback.playing.subscriptionCount.value
        assertNotNull(model.uiState.following)
        model.dismissLyrics()
        idle()
        assertEquals(withWords - 2, playback.playing.subscriptionCount.value)
        playback.playing.value = following(app = "com.tidal")
        idle()
        assertNull(model.uiState.following)
    }

    @Test
    fun thePlayerStopsFollowingThePreviousSongWhenTheAppGoesOn() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback)
        val before = playback.playing.subscriptionCount.value
        val next = MusicMetadata("Moon", "Luna")
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        until("the next song in the player") { model.uiState.player?.song == next }
        idle()
        assertEquals(before, playback.playing.subscriptionCount.value)
    }

    @Test
    fun aCoverSavedLaterReachesAnOpenPlayerForAnUnnamedFile() {
        val playback = FakePlayback().apply { playing.value = following(app = station.app) }
        val model = radioModel(EarsOnThePhone(Heard.Nothing), playback)
        playback.unnamed.value = station.copy(artworkUrl = null)
        idle()
        model.peekPlayingUnnamed()
        idle()
        val opened = requireNotNull(model.uiState.player)
        val cover = "file:///unnamed-cover.jpg"
        playback.unnamed.value = station.copy(artworkUrl = cover)
        idle()
        assertEquals(opened.copy(song = opened.song.copy(artworkUrl = cover)), model.uiState.player)
        playback.unnamed.value = station.copy(artworkUrl = null)
        idle()
        assertEquals(cover, model.uiState.player?.song?.artworkUrl)
        playback.unnamed.value = station.copy(app = "com.other", artworkUrl = "file:///wrong-app.jpg")
        idle()
        assertEquals(cover, model.uiState.player?.song?.artworkUrl)
        playback.unnamed.value = station.copy(artworkUrl = cover)
        playback.playing.value = null
        idle()
        val withoutClock = requireNotNull(model.uiState.player)
        val followingWork = model.playerField("playerJob")
        val laterCover = "file:///new-station-art.jpg"
        playback.unnamed.value = station.copy(artworkUrl = laterCover)
        idle()
        assertEquals(withoutClock.copy(song = withoutClock.song.copy(artworkUrl = laterCover)), model.uiState.player)
        org.junit.Assert.assertSame(followingWork, model.playerField("playerJob"))
        playback.unnamed.value = station.copy(name = "Another Station", artworkUrl = "file:///next-station.jpg")
        idle()
        assertEquals("Another Station", model.uiState.player?.song?.title)
        assertEquals("file:///next-station.jpg", model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aCoverArrivesAfterTheOpenPlayerMovesToAnUntaggedFile() {
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback)
        val file = Unnamed("com.spotify", "Player", "ct2-untagged", artist = "Unknown Artist")
        playback.unnamed.value = file
        playback.onThePhone = null
        idle()
        assertTrue(requireNotNull(model.uiState.player).songless)
        assertEquals("ct2-untagged", model.uiState.player?.song?.title)
        val cover = "file:///untagged-art.jpg"
        playback.unnamed.value = file.copy(artworkUrl = cover)
        idle()
        assertEquals(cover, model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aCoverSavedLaterReachesTheOpenPlayer() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback)
        val cover = "file:///fake-cover.jpg"
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = cover), null, app = "com.spotify")
        idle()
        assertEquals(cover, model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aNamedSongsLateCoverDoesNotNeedIdenticalServiceMetadata() {
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback)
        playback.onThePhone = Heard.Song(song.copy(url = "https://example.com/song", lengthMs = 180_000, artworkUrl = "file:///service-cover.jpg"), null, app = "com.spotify")
        idle()
        assertEquals(song.copy(artworkUrl = "file:///service-cover.jpg"), model.uiState.player?.song)
    }

    @Test
    fun aDifferentSongsCoverCannotReplaceTheSongStillFollowed() {
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback)
        playback.onThePhone = Heard.Song(song.copy(title = "Another Song", artworkUrl = "file:///other-song.jpg"), null, app = "com.spotify")
        idle()
        assertEquals(song, model.uiState.player?.song)
    }

    @Test
    fun aLateCoverUsesTheFollowingSessionsAppBeforeTheRequestedApp() {
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback)
        playback.playing.value = following(app = "com.other")
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///following-app.jpg"), null, app = "com.other")
        idle()
        assertEquals("file:///following-app.jpg", model.uiState.player?.song?.artworkUrl)
        playback.playing.value = following().copy(appPackage = null)
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///requested-app.jpg"), null, app = "com.spotify")
        idle()
        assertEquals("file:///requested-app.jpg", model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aCoverFromAnotherAppDoesNotReplaceThePlayersCover() {
        val playback = FakePlayback()
        playback.playing.value = following()
        val model = playingModel(playback)
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///another-app.jpg"), null, app = "com.other")
        idle()
        assertNull(model.uiState.player?.song?.artworkUrl)
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///current.jpg"), null, app = "com.spotify")
        idle()
        assertEquals("file:///current.jpg", model.uiState.player?.song?.artworkUrl)
        playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
        idle()
        assertEquals("file:///current.jpg", model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aCoverFromAPatchedAppReplacesItsMissingOfficialAppOnly() {
        val official = MusicService.YOUTUBE_MUSIC.packageName
        val patched = "app.morphe.android.apps.youtube.music"
        val playback = FakePlayback().apply { playing.value = following(app = official) }
        val model = playingModel(playback)
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///patched.jpg"), null, app = patched)
        idle()
        assertEquals("file:///patched.jpg", model.uiState.player?.song?.artworkUrl)
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = official })
        playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///other-app.jpg"), null, app = patched)
        idle()
        assertEquals("file:///patched.jpg", model.uiState.player?.song?.artworkUrl)
    }

    @Test
    fun aCoverArrivingWhileThePlayersWordsLoadDoesNotDropThem() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                arrived.countDown()
                release.await()
                FakeSpotify.html(request, timed)
            } else FakeSpotify.html(request, "")
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0)
        val model = playingModel(playback, lyricsFinder = finder)
        try {
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            val peek = model.playerField("peekJob") as Job
            playback.onThePhone = Heard.Song(song.copy(artworkUrl = "file:///late-cover.jpg"), null, app = "com.spotify")
            idle()
            release.countDown()
            until("the player's words finished loading") { peek.isCompleted }
            assertEquals(listOf("One", "Two", "Three"), model.uiState.player?.lines?.map { it.text })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun wordsStillLoadingAsThePlayerClosesShowOnceItsOpenedAgain() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                arrived.countDown()
                release.await()
                FakeSpotify.html(request, timed)
            } else FakeSpotify.html(request, "")
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback, lyricsFinder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0))
        try {
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            model.closePlayer()
            idle()
            assertNull(model.uiState.player)
            model.peekPlayingNow()
            idle()
            assertTrue(model.uiState.player?.lines.orEmpty().isEmpty())
        } finally {
            release.countDown()
        }
        until("the player's words") { model.uiState.player?.lines.orEmpty().isNotEmpty() }
        assertEquals(listOf("One", "Two", "Three"), model.uiState.player?.lines?.map { it.text })
    }

    @Test
    fun wordsWithNoTimesShowTheirFirstLineUnderThePlayer() {
        val plain = """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"\n\nPlain one\nPlain two"}]"""
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") plain else "") }
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback, lyricsFinder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0))
        until("the player's words") { model.uiState.player?.lines.orEmpty().isNotEmpty() }
        assertEquals(listOf("Plain one"), model.uiState.player?.lines?.map { it.text })
    }

    @Test
    fun wordsReadFromDiskWhileThePlayerLooksThemUpStayOverWhatTheLookupFindsLater() {
        val disk = File(app.cacheDir, "kept-peek.json").apply { delete() }
        val first = lyricsModel(FakePlayback(), keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        first.keep()
        first.dismissLyrics()
        idle()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                arrived.countDown()
                release.await()
                FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Fresh"}]""")
            } else FakeSpotify.html(request, "")
        }
        // The kept words are still being read as the player opens, so it looks them up.
        val reads = ArrayDeque<Runnable>()
        val reading = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                reads.addLast(block)
            }
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0)
        val model = playingModel(playback, lyricsFinder = finder, keptOnDisk = LookupCache(disk, reading))
        try {
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            val looking = model.playerField("peekJob") as Job
            while (reads.isNotEmpty()) {
                reads.removeFirst().run()
                idle()
            }
            model.peekPlayingNow()
            idle()
            assertEquals(listOf("One", "Two", "Three"), model.uiState.player?.lines?.map { it.text })
            release.countDown()
            until("the lookup was done") { looking.isCompleted }
            assertEquals(listOf("One", "Two", "Three"), model.uiState.player?.lines?.map { it.text })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun timedWordsFollowTheAppAndItsButtonsMoveIt() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        assertEquals(listOf("One", "Two", "Three"), model.uiState.lyricLines.map { it.text })
        model.seekLyrics(10_000)
        assertEquals(listOf(10_000L), playback.seeks.toList())
        model.playPause()
        assertEquals(listOf(false), playback.plays.toList())
        // Another line sung now puts the words in time, and putting them back undoes it.
        model.syncLine(1)
        assertTrue(model.uiState.lyricsSynced)
        model.nudgeSync(500)
        assertTrue(model.uiState.lyricsSynced)
        model.resetSync()
        assertFalse(model.uiState.lyricsSynced)
        model.repeatLine(1)
        assertEquals(1, model.uiState.repeating)
        assertEquals(10_000L, playback.seeks.last())
        model.stopRepeating()
        assertNull(model.uiState.repeating)
        // Back to the player: the song's words go, and its player stays.
        model.lyricsToPlayer()
        assertNull(model.uiState.lyricsFor)
        assertEquals(song, model.uiState.player?.song)
    }

    @Test
    fun theLyricsButtonsLeaveAPositionHeardWithNoPlayerAlone() {
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = model(lyricsFinder = finder, listener = ScriptedEars(heardNow(), heardNow()))
        model.listen(lyrics = true)
        until("following the song heard") { model.uiState.following != null }
        val heard = checkNotNull(model.uiState.following)
        assertTrue(heard.clock.playing)
        assertNull(heard.app)
        model.playPause()
        model.seekLyrics(20_000)
        idle()
        assertEquals(heard, model.uiState.following)
    }

    @Test
    fun theLyricsButtonsWaitForAnAppEvenWhenTheMicrophoneKnowsThePosition() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = null, listener = ScriptedEars(heardNow()))
        assertNull(model.uiState.following)
        model.playPause()
        model.listenAlong()
        idle()
        val heard = checkNotNull(model.uiState.following)
        assertNull(heard.app)
        assertTrue(heard.clock.playing)
        model.playPause()
        model.seekLyrics(20_000)
        assertTrue(playback.plays.isEmpty())
        assertTrue(playback.seeks.isEmpty())
        // The session can resume before it tells us where to seek in the new song.
        playback.playing.value = following(playing = false).copy(timingKnown = false, session = 42)
        idle()
        assertFalse(checkNotNull(model.uiState.following).timingKnown)
        model.seekLyrics(20_000)
        model.playPause()
        idle()
        assertTrue(playback.seeks.isEmpty())
        assertEquals(listOf(true), playback.plays)
        assertEquals(listOf("com.spotify"), playback.playedApps)
        assertEquals(listOf(42), playback.playedSessions)
    }

    @Test
    fun repeatingAnotherLineStopsRepeatingTheOneBefore() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.repeatLine(0)
        model.repeatLine(1)
        assertEquals(listOf(0L, 10_000L), playback.seeks.toList())
        // Past the first line, in the second: it plays on.
        playback.playing.value = following().copy(clock = PlaybackClock(12_000, android.os.SystemClock.elapsedRealtime()))
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        assertEquals(listOf(0L, 10_000L), playback.seeks.toList())
        assertEquals(1, model.uiState.repeating)
    }

    @Test
    fun aRepeatedLineGoesBackRightAtItsEndOnceTheAppHadASecondToMove() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.repeatLine(0)
        // Held right where the line ends, as the next starts: back to its start, but not before the app had a second to move.
        playback.playing.value = following().copy(clock = PlaybackClock(10_000, android.os.SystemClock.elapsedRealtime(), playing = false))
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertEquals(listOf(0L), playback.seeks.toList())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals(listOf(0L, 0L), playback.seeks.toList())
    }

    @Test
    fun linesOfTheWordsAreKeptAndLetGo() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.toggleSavedLine(1)
        assertEquals(listOf("Two"), model.uiState.savedLines.map { it.text })
        assertEquals(10_000L, model.uiState.savedLines.single().startMs)
        assertEquals(20_000L, model.uiState.savedLines.single().nextMs)
        assertEquals(60_000L, model.uiState.savedLines.single().lengthMs)
        model.toggleSavedLine(1)
        assertTrue(model.uiState.savedLines.isEmpty())
        // A line that isn't there is no line to keep.
        model.toggleSavedLine(9)
        model.chooseLines(listOf(2, 0), emptyList(), practise = false)
        assertEquals(listOf("One", "Three"), model.uiState.savedLines.map { it.text }.sorted())
        val one = model.uiState.savedLines.first { it.text == "One" }
        model.chooseLines(emptyList(), listOf(one), practise = false)
        assertEquals(listOf("Three"), model.uiState.savedLines.map { it.text })
        model.keepAgain(listOf(one))
        assertEquals(2, model.uiState.savedLines.size)
        model.tutoring.toggleSavedWord(KeyWord("Two", null, "dos"))
        assertTrue(model.uiState.savedLines.any { it.text == "Two" && it.translation == "dos" && it.startMs == 10_000L })
        // A word of the first line plays from that line too.
        model.tutoring.toggleSavedWord(KeyWord("on", null, "en"))
        assertEquals(0L, model.uiState.savedLines.single { it.text == "on" }.startMs)
        model.tutoring.toggleSavedWord(KeyWord("Absent", null, "ausente"))
        assertTrue(model.uiState.savedLines.any { it.text == "Absent" && it.startMs == null })
        model.dismissLyrics()
        assertNull(model.uiState.lyricsFor)
    }

    @Test
    fun aSavedLineKeepsWhereTheNextLineStartsAndHowLongTheRecordingIs() {
        val fromWords = lyricsModel(FakePlayback(), app = following().copy(durationMs = 0))
        fromWords.toggleSavedLine(1)
        val two = fromWords.uiState.savedLines.single { it.text == "Two" }
        // The words are a minute long. The app saying 0 does not replace that.
        assertEquals(20_000L, two.nextMs)
        assertEquals(60_000L, two.lengthMs)
        fromWords.toggleSavedLine(2)
        val three = fromWords.uiState.savedLines.single { it.text == "Three" }
        assertNull(three.nextMs)
        assertEquals(20_000L + MainViewModel.LAST_LINE_MS, three.endMs)

        // No length on the words: the app's length is kept, and 0 is not one.
        // Each look starts with no line kept, so saving Two keeps it rather than letting the last one go.
        val none = """[{"trackName":"Hush","artistName":"Band","syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[00:20.00] Three"}]"""
        prefs().edit().remove("saved_lines").commit()
        val fromApp = lyricsModel(FakePlayback(), answer = none, app = following().copy(durationMs = 180_000))
        fromApp.toggleSavedLine(1)
        assertEquals(180_000L, fromApp.uiState.savedLines.single().lengthMs)
        prefs().edit().remove("saved_lines").commit()
        val zero = lyricsModel(FakePlayback(), answer = none, app = following().copy(durationMs = 0))
        zero.toggleSavedLine(1)
        assertNull(zero.uiState.savedLines.single().lengthMs)
        prefs().edit().remove("saved_lines").commit()
        val missing = lyricsModel(FakePlayback(), answer = none)
        missing.toggleSavedLine(1)
        assertNull(missing.uiState.savedLines.single().lengthMs)
        assertEquals(20_000L, missing.uiState.savedLines.single().nextMs)
    }

    @Test
    fun repeatSkipsUnheardLinesAndEchoesButKeepsAnEarlierExplicitEnd() {
        val model = model()
        val lines = listOf(
            LyricLine(1_000, "One"), LyricLine(LyricLine.NOT_HEARD, "Missing"),
            LyricLine(1_000, "Echo", endMs = 2_000), LyricLine(5_000, "Last")
        )
        assertEquals(LineWindow(1_000, 5_000), model.repeatWindow(lines, 0))
        assertNull(model.repeatWindow(lines, 1))
        assertEquals(LineWindow(1_000, 2_000 + MainViewModel.LINE_TAIL_MS), model.repeatWindow(lines, 2))
        assertEquals(LineWindow(5_000, 5_000 + MainViewModel.LAST_LINE_MS + MainViewModel.LINE_TAIL_MS), model.repeatWindow(lines, 3))
    }

    @Test
    fun theNextLineOfASavedLineIsTheNextOneSungLater() {
        // Two lines with one time, as a line and its echo are: the next one starts later, not at once.
        val echo = """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] One\n[00:10.00] Two\n[00:10.00] Echo\n[00:20.00] Three"}]"""
        val model = lyricsModel(FakePlayback(), answer = echo)
        assertEquals(listOf(0L, 10_000L, 10_000L, 20_000L), model.uiState.lyricLines.map { it.timeMs })
        model.toggleSavedLine(1)
        val two = model.uiState.savedLines.single()
        assertEquals("Two", two.text)
        assertEquals(20_000L, two.nextMs)
        assertEquals(20_000L, two.endMs)
    }

    @Test
    fun anOldJapaneseLineIsReadAgainInPracticeWithoutOpeningItsSong() {
        val song = MusicMetadata("Three Flowers", "Demo Band")
        val text = "三本の花"
        val line = SavedLine(
            text, reading = "さんほんのはな", romanized = "sanhon no hana", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな")), interval = 12, due = 123L
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        assertNull(store.load().single().readWith)
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = SungReadings.CACHE_VERSION, answer = "[]")
        }
        model.startPractice()
        idle()

        assertNull(model.uiState.lyricsFor)
        assertEquals("さんぼんのはな", model.uiState.practice?.line?.reading)
        assertEquals("sanbon no hana", model.uiState.practice?.line?.romanized)
        assertEquals(12, model.uiState.practice?.line?.interval)
        assertEquals(123L, model.uiState.practice?.line?.due)
        assertEquals(Readings.VERSION, store.load().single().readWith)
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineStaysAsKeptWithoutAnExactCachedAnswerOrIfItWasEdited() {
        val text = "三本の花"
        val parts = listOf(Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな"))
        val noLyrics = SavedLine(text, reading = "さんほんのはな", title = "No lyrics", artist = "Band", ruby = parts)
        val noSung = noLyrics.copy(title = "No sung readings")
        val corrupt = noLyrics.copy(title = "Broken cache")
        val oldNone = noLyrics.copy(title = "Old none")
        val olderNone = noLyrics.copy(title = "Older none")
        val different = noLyrics.copy(title = "Different line")
        val otherTake = noLyrics.copy(title = "Other take", lengthMs = 80_000L)
        val current = noLyrics.copy(title = "Current dictionary", readWith = Readings.VERSION)
        val edited = noLyrics.copy(title = "Edited", reading = "さんほんのか", readByHand = true, ruby = parts.dropLast(1) + Ruby("花", "か"))
        val word = noLyrics.copy(title = "Word", text = "三本", reading = "さんほん", ruby = parts.take(1), line = text)
        val chinese = noLyrics.copy(title = "Chinese", text = "你好", reading = "nǐ hǎo", ruby = listOf(Ruby("你", "nǐ"), Ruby("好", "hǎo")))
        val kept = listOf(noLyrics, noSung, corrupt, oldNone, olderNone, different, otherTake, current, edited, word, chinese)
        val store = SavedLinesStore(prefs())
        store.addAll(kept)
        val raw = prefs().getString("saved_lines", null) + " "
        prefs().edit().putString("saved_lines", raw).commit()

        val model = modelWithReadingCache { lyrics, sung ->
            kept.filter { it != noLyrics }.forEach { line ->
                lyrics.putCachedLyrics(MusicMetadata(line.title, line.artist), if (line == different) "三本の花に" else line.text)
            }
            sung.putCachedSung(MusicMetadata(noLyrics.title, noLyrics.artist), listOf(text), version = SungReadings.CACHE_VERSION, answer = "[]")
            sung.putCachedSung(MusicMetadata(noSung.title, noSung.artist), listOf("違う歌詞", text), version = SungReadings.CACHE_VERSION, answer = "[]")
            sung.putCachedSung(MusicMetadata(corrupt.title, corrupt.artist), listOf(text), version = SungReadings.CACHE_VERSION, answer = "not json")
            sung.putCachedSung(MusicMetadata(oldNone.title, oldNone.artist), listOf(text), version = 3, answer = "[]")
            sung.putCachedSung(MusicMetadata(olderNone.title, olderNone.artist), listOf(text), version = 2, answer = "[]")
            sung.putCachedSung(MusicMetadata(different.title, different.artist), listOf("三本の花に"), version = SungReadings.CACHE_VERSION, answer = "[]")
            for (line in listOf(otherTake, current, edited, word, chinese)) {
                sung.putCachedSung(MusicMetadata(line.title, line.artist), listOf(line.text), version = SungReadings.CACHE_VERSION, answer = "[]")
            }
        }
        idle()
        assertEquals(kept, model.uiState.savedLines)
        assertEquals(kept, store.load())
        assertEquals(raw, prefs().getString("saved_lines", null))
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldCompatibleLyricsCacheStillRefreshesAKeptLine() {
        val song = MusicMetadata("City Counters", "Band", lengthMs = 60_000L + SAME_RECORDING_LENGTH_MS)
        val text = "都会の三本"
        val line = SavedLine(text, reading = "まちのさんほん", title = song.title, artist = song.artist, lengthMs = song.lengthMs)
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text, version = 13)
            sung.putCachedSung(song, listOf(text), version = 2, answer = """[[0,"都会","まち"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        assertEquals("まちのさんぼん", refreshed.reading)
        assertEquals(Ruby("都会", "まち", Reader.SUNG), refreshed.ruby?.first())
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineIgnoresARecordingWhosePayloadHasTheWrongLength() {
        val song = MusicMetadata("City Counters", "Band", lengthMs = 60_000L)
        val text = "都会の三本"
        val line = SavedLine(text, reading = "まちのさんほん", title = song.title, artist = song.artist, lengthMs = song.lengthMs)
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            val key = "16\u0000${RecordingKey.of(song.copy(lengthMs = null))}"
            lyrics.put(key, """{"words":"$text","lines":[],"length":80000}""")
            sung.putCachedSung(song, listOf(text), version = SungReadings.CACHE_VERSION, answer = "[]")
        }
        idle()
        assertEquals(line, model.uiState.savedLines.single())
        assertEquals(line, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineStaysAsKeptWhenPositiveCachedVersionsDisagree() {
        val song = MusicMetadata("Two cities", "Band")
        val text = "都会の三本"
        val line = SavedLine(text, reading = "まちのさんほん", title = song.title, artist = song.artist)
        val unambiguous = line.copy(text = "三本の花", reading = "さんほんのはな")
        val lines = listOf(text, unambiguous.text)
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line, unambiguous))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, lines.joinToString("\n"))
            sung.putCachedSung(song, lines, version = 2, answer = """[[0,"都会","まち"]]""")
            sung.putCachedSung(song, lines, version = 3, answer = """[[0,"都会","みやこ"]]""")
            sung.putCachedSung(song, lines, version = SungReadings.CACHE_VERSION, answer = """[[0,"都会","まち"]]""")
        }
        idle()
        assertEquals(line, model.uiState.savedLines.first())
        assertEquals("さんぼんのはな", model.uiState.savedLines.last().reading)
        assertEquals(model.uiState.savedLines, store.load())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineKeepsItsCachedPronunciationWhenTheNewDictionaryJoinsItsParts() {
        val song = MusicMetadata("Counters", "Band")
        val text = "三本と三匹"
        val line = SavedLine(
            text, reading = "さんもととさんひき", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三", "さん"), Ruby("本", "もと"), Ruby("と"), Ruby("三匹", "さんひき"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text, version = 6)
            sung.putCachedSung(song, listOf(text), version = 1, answer = """[[0,"本","もとと"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        // The fix's 本 cuts through the dictionary's 三本, so that stretch stays as the card had it, and no fix is named for it.
        assertEquals("さんもととさんびき", refreshed.reading)
        assertEquals(Ruby("本", "もと"), refreshed.ruby?.get(1))
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineReadsTheWordNextToACutStretchWithTheNewDictionary() {
        val song = MusicMetadata("Counters", "Band")
        val text = "三本三匹"
        val line = SavedLine(
            text, reading = "さんもとさんひき", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三", "さん"), Ruby("本", "もと"), Ruby("三匹", "さんひき"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = 3, answer = """[[0,"本","もとと"]]""")
        }
        idle()
        // The stretch of 三本 stays as the card had it. 三匹 right after it is the dictionary's.
        assertEquals("さんもとさんびき", model.uiState.savedLines.single().reading)
        assertEquals(listOf(Ruby("三", "さん"), Ruby("本", "もと"), Ruby("三匹", "さんびき")), model.uiState.savedLines.single().ruby)
    }

    @Test
    fun anOldLineNamesTheCachedFixItKeptWhereTheNewDictionaryJoinsItsParts() {
        val song = MusicMetadata("Counters", "Band")
        val text = "三本と三匹"
        val line = SavedLine(
            text, reading = "さんもととさんひき", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三", "さん"), Ruby("本", "もと"), Ruby("と"), Ruby("三匹", "さんひき"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text, version = 6)
            sung.putCachedSung(song, listOf(text), version = 1, answer = """[[0,"本","もと"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        assertEquals("さんもととさんびき", refreshed.reading)
        assertEquals(Ruby("本", "もと", Reader.SUNG), refreshed.ruby?.get(1))
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineJoinsTheCachedFixOverTheWordsTheNewDictionaryJoins() {
        val song = MusicMetadata("Counters", "Band")
        val text = "三本の花"
        val line = SavedLine(
            text, reading = "さんほんのはな", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三", "さん"), Ruby("本", "ほん"), Ruby("の"), Ruby("花", "はな"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = 3, answer = """[[0,"三本","さんぽん"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        assertEquals("さんぽんのはな", refreshed.reading)
        assertEquals(Ruby("三本", "さんぽん", Reader.SUNG), refreshed.ruby?.first())
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineKeepsACachedFixForTheOneWordItWasKeptFor() {
        val song = MusicMetadata("Same Word", "Band")
        val text = "本と本"
        val line = SavedLine(
            text, reading = "ほんとほん", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("本", "ほん"), Ruby("と"), Ruby("本", "ほん"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = 3, answer = """[[0,"本","ぼん"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        assertEquals("ぼんとほん", refreshed.reading)
        assertEquals(listOf(Ruby("本", "ぼん", Reader.SUNG), Ruby("と"), Ruby("本", "ほん")), refreshed.ruby)
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun anOldLineDoesNotBorrowTheCachedPronunciationOfAnEarlierOccurrence() {
        val song = MusicMetadata("More Counters", "Band")
        val text = "本と三本の花"
        val line = SavedLine(
            text, reading = "ほんとさんほんのはな", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("本", "ほん"), Ruby("と"), Ruby("三", "さん"), Ruby("本", "ほん"), Ruby("の"), Ruby("花", "はな"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = 3, answer = """[[0,"本","ほん"],[0,"本","ぼん"]]""")
        }
        idle()
        val refreshed = model.uiState.savedLines.single()
        // The second fix, ぼん, cuts through the dictionary's 三本, which already reads さんぼん: the card takes that. The first
        // fix, ほん, is the dictionary's own reading already, and is not lent to the 本 of 三本.
        assertEquals("ほんとさんぼんのはな", refreshed.reading)
        assertEquals(listOf(Ruby("本", "ほん"), Ruby("と"), Ruby("三本", "さんぼん"), Ruby("の"), Ruby("花", "はな")), refreshed.ruby)
        assertEquals(refreshed, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    @Test
    fun aKeptLineDoesNotTakeAnArbitraryReadingWhenTwoCachedOccurrencesDisagree() {
        val song = MusicMetadata("Two cities", "Band")
        val text = "都会の三本"
        val line = SavedLine(
            text, reading = "まちのさんほん", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("三本", "さんほん"))
        )
        val store = SavedLinesStore(prefs())
        store.addAll(listOf(line))
        val model = modelWithReadingCache { lyrics, sung ->
            lyrics.putCachedLyrics(song, "$text\n$text")
            sung.putCachedSung(song, listOf(text, text), version = SungReadings.CACHE_VERSION, answer = """[[0,"都会","まち"],[1,"都会","みやこ"]]""")
        }
        idle()
        assertEquals(line, model.uiState.savedLines.single())
        assertEquals(line, store.load().single())
        assertTrue(fake.requestedUrls.isEmpty())
    }

    /** With [tutored], ChatGPT's answers kept on the phone are the ones it fills. */
    private fun modelWithReadingCache(tutored: (suspend (LookupCache) -> Unit)? = null, fill: suspend (LookupCache, LookupCache) -> Unit): MainViewModel {
        val lyrics = LookupCache(File(app.cacheDir, "old-practice-lyrics.json"), Dispatchers.Unconfined)
        val sung = LookupCache(File(app.cacheDir, "old-practice-sung.json"), Dispatchers.Unconfined)
        runBlocking { fill(lyrics, sung) }
        fake.handler = { error("Practice must not request ${it.url}") }
        val client = fake.client()
        val tutor = tutored?.let { fillAnswers ->
            val answers = LookupCache(File(app.cacheDir, "old-practice-answers.json"), Dispatchers.Unconfined)
            runBlocking { fillAnswers(answers) }
            ChatGptTutor(ChatGpt(client, File(app.cacheDir, "old-practice-chatgpt.json"), app.packageName, Dispatchers.Unconfined), answers)
        }
        return model(lyricsFinder = LyricsFinder(client, "test", cache = lyrics), sungReadings = SungReadings(client, sung), tutor = tutor)
    }

    @Test
    fun anOldLineStaysAsKeptWhenChatGptKeptAnswersForOtherSongsButNotThisOne() {
        // ChatGPT may have put 都会 right, and its answer for these words has since been dropped to make room.
        val song = MusicMetadata("Two cities", "Band")
        val text = "都会の三本"
        val line = SavedLine(
            text, reading = "みやこのさんほん", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("都会", "みやこ"), Ruby("の"), Ruby("三本", "さんほん"))
        )
        SavedLinesStore(prefs()).addAll(listOf(line))
        val model = modelWithReadingCache(tutored = { it.put("readings|gpt-x|Another song|Band|42", "[]") }) { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = SungReadings.CACHE_VERSION, answer = "[]")
        }
        idle()
        assertEquals(line, model.uiState.savedLines.single())
        assertEquals(line, SavedLinesStore(prefs()).load().single())
    }

    @Test
    fun anOldLineIsReadAgainWhenChatGptNeverKeptAnyAnswer() {
        val song = MusicMetadata("Three Flowers", "Demo Band")
        val text = "三本の花"
        val line = SavedLine(
            text, reading = "さんほんのはな", title = song.title, artist = song.artist,
            ruby = listOf(Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな"))
        )
        SavedLinesStore(prefs()).addAll(listOf(line))
        val model = modelWithReadingCache(tutored = { it.put("translation|gpt-x|Another song", "[]") }) { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.putCachedSung(song, listOf(text), version = SungReadings.CACHE_VERSION, answer = "[]")
        }
        idle()
        assertEquals("さんぼんのはな", model.uiState.savedLines.single().reading)
    }

    @Test
    fun aLineThatNoCachedAnswerCoversIsLookedAtAgainWithoutCountingAsUsedAgain() {
        val song = MusicMetadata("Counters", "Band")
        val text = "三本の花"
        val line = SavedLine(text, reading = "さんほんのはな", title = song.title, artist = song.artist, ruby = listOf(Ruby("三本", "さんほん"), Ruby("の"), Ruby("花", "はな")))
        SavedLinesStore(prefs()).addAll(listOf(line))
        // Kept by an older version, with ChatGPT's answers kept for other songs only: nothing can confirm the line.
        val sungKey = "utaten|2|${SongNames.normalize(song.title)}|${SongNames.normalize(song.artist)}|${listOf(text).hashCode()}"
        lateinit var kept: LookupCache
        lateinit var before: List<Pair<String, String>>
        modelWithReadingCache(tutored = { it.put("readings|gpt-x|Another song|Band|42", "[]") }) { lyrics, sung ->
            lyrics.putCachedLyrics(song, text)
            sung.put(sungKey, "[]")
            sung.put("other", "newer")
            kept = sung
            before = sung.entries()
        }
        idle()
        assertEquals(before, runBlocking { kept.entries() })
    }

    private suspend fun LookupCache.putCachedLyrics(song: MusicMetadata, text: String, version: Int = 16) =
        put("$version\u0000${RecordingKey.of(song.copy(lengthMs = 60_000))}", JSONObject().put("words", text).put("lines", JSONArray()).toString())

    private suspend fun LookupCache.putCachedSung(song: MusicMetadata, lines: List<String>, version: Int, answer: String) =
        put("utaten|$version|${SongNames.normalize(song.title)}|${SongNames.normalize(song.artist)}|${lines.hashCode()}", answer)

    @Test
    fun aLineTimedAgainKeepsItsIntroOnlyWithNoAppPlayingIt() {
        // Kept from a video whose song starts 3 s in, before the words had times.
        val oldCover = "https://example.net/old-cover.jpg"
        val kept = SavedLine("Two", translation = null, title = "Hush", artist = "Band", leadMs = 3_000, app = "com.video", artworkUrl = oldCover)
        SavedLinesStore(prefs()).addAll(listOf(kept))
        val alone = lyricsModel(FakePlayback(), app = null)
        val timed = alone.uiState.savedLines.single()
        assertEquals(10_000L, timed.startMs)
        assertEquals(3_000L, timed.leadMs)
        assertEquals("com.video", timed.app)
        assertEquals(oldCover, timed.artworkUrl)

        // The words are put in time by hand while a music app plays them. It has no intro, so
        // the line is the app's now, and starts where the words say. If no cover was kept, take the song's.
        prefs().edit().remove("saved_lines").commit()
        SavedLinesStore(prefs()).addAll(listOf(kept.copy(artworkUrl = null)))
        val cover = "https://example.net/current-cover.jpg"
        val inApp = lyricsModel(FakePlayback(), song = song.copy(artworkUrl = cover))
        assertEquals(3_000L, inApp.uiState.savedLines.single().leadMs)
        inApp.syncLine(1)
        val moved = inApp.uiState.savedLines.single()
        assertEquals(0L, moved.leadMs)
        assertEquals("com.spotify", moved.app)
        assertEquals(cover, moved.artworkUrl)
    }

    @Test
    fun aSavedLineUsesAKnownVideoLeadButNotAfterTheVideoGoesAway() {
        val recording = song.copy(recordingId = "video-release", artworkUrl = "https://example.net/video-cover.jpg")
        LeadStore(prefs()).save(recording, 4_000)
        val playback = FakePlayback()
        val video = following(app = "com.example.video").copy(video = true, durationMs = 65_000, recording = recording.recordingId)
        val model = lyricsModel(playback, app = video, song = recording)
        model.toggleSavedLine(0)
        val first = model.uiState.savedLines.single()
        assertEquals(0L, first.startMs)
        assertEquals(4_000L, first.leadMs)
        assertEquals(video.appPackage, first.app)
        assertEquals(recording.artworkUrl, first.artworkUrl)

        playback.playing.value = null
        idle()
        model.toggleSavedLine(1)
        val quiet = model.uiState.savedLines.single { it.text == "Two" }
        assertEquals(10_000L, quiet.startMs)
        assertEquals(0L, quiet.leadMs)
        assertNull(quiet.app)

        val music = following()
        playback.playing.value = music
        idle()
        model.toggleSavedLine(2)
        val onlyMusic = model.uiState.savedLines.single { it.text == "Three" }
        assertEquals(0L, onlyMusic.leadMs)
        assertEquals(music.appPackage, onlyMusic.app)
    }

    @Test
    fun wordsWithoutTimingCantBeMovedOrRepeated() {
        val playback = FakePlayback()
        val cover = "https://example.net/plain-cover.jpg"
        val model = lyricsModel(playback, answer = """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"Plain one\nPlain two"}]""", song = song.copy(artworkUrl = cover))
        assertEquals("Plain one\nPlain two", model.uiState.lyrics)
        assertTrue(model.uiState.lyricLines.isEmpty())
        model.syncLine(0)
        model.nudgeSync(500)
        model.repeatLine(0)
        assertFalse(model.uiState.lyricsSynced)
        assertNull(model.uiState.repeating)
        model.toggleSavedLine(1)
        assertEquals(listOf("Plain two"), model.uiState.savedLines.map { it.text })
        assertNull(model.uiState.savedLines.single().startMs)
        assertEquals(cover, model.uiState.savedLines.single().artworkUrl)
    }

    /** Idles until [done] holds, since the account is read and the browser answered on real threads. */
    /** The jobs the model has going: a lookup it starts is one, to wait for till it ends rather than for a time. */
    private fun MainViewModel.jobs() = viewModelScope.coroutineContext.job.children.toSet()

    /** Waits till each of a lookup's [jobs] has ended, then lets what they left for the main thread run. */
    private fun ended(jobs: Set<Job>) {
        assertTrue("no lookup to wait for", jobs.isNotEmpty())
        until("the held lookup ends") { jobs.all { it.isCompleted } }
        idle()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Never $what" }
            idle()
            Thread.sleep(10)
        }
    }

    private fun accountFile() = File(app.noBackupFilesDir, "chatgpt.json").apply { delete() }

    /** An account [openAi] answers for, signed in already when [signedIn]. */
    private fun account(
        openAi: FakeOpenAi,
        file: File,
        signedIn: Boolean,
        backend: FakeSpotify = fake,
        client: OkHttpClient = backend.client()
    ): ChatGpt {
        backend.handler = { request -> openAi.answer(request) ?: FakeSpotify.html(request, "") }
        val account = ChatGpt(client, file, app.packageName)
        if (signedIn) {
            val result = kotlinx.coroutines.runBlocking {
                account.signIn(open = { url ->
                    openAi.authorize = url.toHttpUrl()
                    kotlin.concurrent.thread { openAi.comeBack() }
                })
            }
            assertEquals(ChatGptSignInResult.SIGNED_IN, result)
        }
        return account
    }

    @Test
    fun aLineQuestionUsesOnlyFinishedAnswersAndTheExplanationOfThatLine() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled.countDown()
            }
        }).build()
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val cache = File.createTempFile("line-answers", ".json", app.cacheDir).apply { delete() }
        val tutor = ChatGptTutor(account, LookupCache(cache, Dispatchers.Unconfined))
        val model = lyricsModel(FakePlayback(), chatGpt = account, tutor = tutor)
        fun prompt(request: JSONObject) = request.getJSONArray("input").getJSONObject(0).getString("content")
        openAi.reply = { request ->
            val text = prompt(request)
            val answer = when {
                text.endsWith("Question: Still waiting?") || text.endsWith("Line 2: Two") -> {
                    check(release.await(15, TimeUnit.SECONDS)) { "The test did not release an older request" }
                    "An old reply"
                }
                text.endsWith("Line 1: One") -> "The first line's explanation"
                else -> "A finished answer"
            }
            200 to FakeOpenAi.stream(answer)
        }

        fun ask(index: Int, question: String): String {
            model.tutoring.askAboutLine(index, question)
            until("answered $question") { model.uiState.learning.questions.lastOrNull()?.let { it.question == question && it.done } == true }
            return openAi.asked.map(::prompt).single { it.endsWith("Question: $question") }
        }

        try {
            model.tutoring.askAboutLine(0, "  ")
            assertTrue(model.uiState.learning.questions.isEmpty())
            model.tutoring.askAboutSong("  ")
            assertTrue(model.uiState.learning.songQuestions.isEmpty())
            model.tutoring.explainLine(0)
            until("explained the first line") { model.uiState.learning.explanation?.done == true }
            ask(0, "First question?")
            model.tutoring.askAboutLine(0, "Still waiting?")
            assertTrue(model.uiState.learning.questions.last().writing)
            until("sent the question that is still waiting") { openAi.asked.any { prompt(it).endsWith("Question: Still waiting?") } }

            val sameLine = ask(0, "Next question?")
            assertEquals("The previous question is cancelled", 0L, cancelled.count)
            assertTrue(sameLine.contains("What you said about it:\nThe first line's explanation"))
            assertTrue(sameLine.contains("Question: First question?\nAnswer: A finished answer"))
            assertFalse(sameLine.contains("Still waiting?"))
            assertEquals(listOf("First question?", "Next question?"), model.uiState.learning.questions.map { it.question })

            val anotherLine = ask(1, "New line?")
            assertFalse(anotherLine.contains("What you said about it:"))
            assertFalse(anotherLine.contains("Next question?"))
            assertEquals(listOf("New line?"), model.uiState.learning.questions.map { it.question })

            model.tutoring.explainLine(1)
            assertTrue(model.uiState.learning.explanation?.writing == true)
            assertFalse(ask(1, "Before the explanation?").contains("What you said about it:"))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun askingAgainStopsTheAnswerStillOnItsWayAndShowsWhatsAskedAtOnce() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val release = CountDownLatch(1)
        val cancelled = java.util.concurrent.atomic.AtomicInteger()
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled.incrementAndGet()
            }
        }).build()
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val answers = LookupCache(File.createTempFile("asked-again", ".json", app.cacheDir).apply { delete() }, Dispatchers.Unconfined)
        val translator = Translator(fake.client(), answers, Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), translator = translator, chatGpt = account, tutor = ChatGptTutor(account, answers))
        until("read the account") { model.uiState.chatGpt.email != null }
        val examplesAsked = java.util.concurrent.atomic.AtomicInteger()
        openAi.reply = { request ->
            val instructions = request.getString("instructions")
            val text = request.getJSONArray("input").getJSONObject(0).getString("content")
            val held = text.endsWith("Line 2: Two") || text.endsWith("Question: Old?") || "6 to 10 words" in instructions ||
                "example sentences" in instructions && examplesAsked.incrementAndGet() == 1
            if (held) check(release.await(15, TimeUnit.SECONDS)) { "The test did not release an older request" }
            200 to FakeOpenAi.stream(if ("a word in it" in instructions) """{"meaning": "uno", "type": "number"}""" else "An answer")
        }

        fun replaced(what: String, count: Int) = until("stopped the older $what") { cancelled.get() == count }

        try {
            model.tutoring.explainLine(1)
            until("asked about the second line") { openAi.asked.size == 1 }
            model.tutoring.explainLine(0)
            replaced("explanation", 1)
            model.tutoring.askAboutSong("Old?")
            until("asked the old question") { openAi.asked.size == 3 }
            model.tutoring.askAboutSong("New?")
            replaced("question", 2)
            model.tutoring.lookUpWord(Word("One"), 0)
            until("found what the word means") { model.uiState.word?.meaning == "uno" }
            model.tutoring.findExamples(0)
            // Sentences for the word are on their way.
            assertEquals(WordExamples(Word("One"), 0), model.uiState.learning.examples)
            until("asked for sentences") { examplesAsked.get() == 1 }
            model.tutoring.findExamples(1)
            replaced("sentences", 3)
            model.tutoring.findWordsToKnow()
            // So are the words to know.
            assertEquals(Asking<List<KeyWord>>(), model.uiState.learning.wordsToKnow)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun sentencesStillOnTheirWayStopOnceAnotherWordIsLookedUpOrTheWordIsClosed() {
        val leaving = mapOf<String, (Tutoring) -> Unit>("another word" to { it.lookUpWord(Word("Two"), 1) }, "the word closed" to { it.dismissWord() })
        for ((name, leave) in leaving) {
            val openAi = FakeOpenAi(System::currentTimeMillis)
            val backend = FakeSpotify()
            val release = CountDownLatch(1)
            val cancelled = java.util.concurrent.atomic.AtomicInteger()
            val client = backend.client().newBuilder().eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled.incrementAndGet()
                }
            }).build()
            val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
            val answers = LookupCache(File.createTempFile("left-sentences", ".json", app.cacheDir).apply { delete() }, Dispatchers.Unconfined)
            val translator = Translator(fake.client(), answers, Dispatchers.Unconfined)
            val model = lyricsModel(FakePlayback(), translator = translator, chatGpt = account, tutor = ChatGptTutor(account, answers))
            until("read the account") { model.uiState.chatGpt.email != null }
            val asked = CountDownLatch(1)
            openAi.reply = { request ->
                val instructions = request.getString("instructions")
                if ("example sentences" in instructions) {
                    asked.countDown()
                    check(release.await(15, TimeUnit.SECONDS)) { "The test did not release the sentences" }
                }
                200 to FakeOpenAi.stream(if ("a word in it" in instructions) """{"meaning": "uno", "type": "number"}""" else "An answer")
            }
            try {
                model.tutoring.lookUpWord(Word("One"), 0)
                until("found what the word means") { model.uiState.word?.meaning == "uno" }
                model.tutoring.findExamples(0)
                assertTrue(name, asked.await(15, TimeUnit.SECONDS))
                leave(model.tutoring)
                assertNull(name, model.uiState.learning.examples)
                until("stopped the sentences for $name") { cancelled.get() == 1 }
            } finally {
                release.countDown()
            }
            idle()
            assertNull(name, model.uiState.learning.examples)
        }
    }

    @Test
    fun whatTheSongCoversIsAskedOnceAtATimeAndAgainOnlyIfItWasntFound() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val account = account(openAi, accountFile(), signedIn = true, backend = FakeSpotify())
        val answers = LookupCache(File.createTempFile("song-facts", ".json", app.cacheDir).apply { delete() }, Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), chatGpt = account, tutor = ChatGptTutor(account, answers))
        val release = CountDownLatch(1)
        fun factsAsked() = openAi.asked.count { "covers and samples" in it.getString("instructions") }
        openAi.reply = { request ->
            if ("covers and samples" in request.getString("instructions")) check(release.await(15, TimeUnit.SECONDS)) { "The test did not release the song's covers" }
            // Nothing it covers or samples can be read from this.
            200 to FakeOpenAi.stream("An answer")
        }
        try {
            model.tutoring.explainSong()
            until("asked what the song covers") { factsAsked() == 1 }
            model.tutoring.explainSong()
        } finally {
            release.countDown()
        }
        until("explained the song") { model.uiState.learning.songExplanation?.done == true }
        assertEquals(1, factsAsked())
        // Not found, it's asked again the next time, once the first ask is over.
        until("asked what the song covers again") { factsAsked() == 2 || run { model.tutoring.explainSong(); false } }
        assertNull(model.uiState.learning.songFacts)
    }

    @Test
    fun eachAnswerShowsAsChatGptWritesIt() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        // Each answer stops before its end until the test has seen what was written of it.
        val ending = java.util.concurrent.atomic.AtomicReference(CountDownLatch(1))
        // Ahead of the fake service, which answers without passing the request on.
        val holding = okhttp3.Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (chain.request().url.toString() != ChatGpt.RESPONSES_URL) return@Interceptor response
            val events = response.body.string().split("\n\n").filter { it.isNotEmpty() }.toMutableList()
            val source = object : okio.Source {
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    val next = events.removeFirstOrNull() ?: return -1
                    if ("response.completed" in next) check(ending.get().await(15, TimeUnit.SECONDS)) { "The test did not let the answer end" }
                    val bytes = "$next\n\n".encodeToByteArray()
                    sink.write(bytes)
                    return bytes.size.toLong()
                }

                override fun timeout() = okio.Timeout.NONE

                override fun close() = Unit
            }
            response.newBuilder().body(source.buffer().asResponseBody(response.body.contentType())).build()
        }
        val client = backend.client().newBuilder().apply { interceptors().add(0, holding) }.build()
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val cache = File.createTempFile("written-answers", ".json", app.cacheDir).apply { delete() }
        val translator = Translator(backend.client(), LookupCache(File(app.cacheDir, "written-translations.json").apply { delete() }, Dispatchers.Unconfined), Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), chatGpt = account, tutor = ChatGptTutor(account, LookupCache(cache, Dispatchers.Unconfined)), translator = translator)

        fun writes(what: String, ask: () -> Unit, written: () -> Pair<String, Boolean>?) {
            ask()
            until("wrote $what so far") { written() == ("Hello" to true) }
            ending.getAndSet(CountDownLatch(1)).countDown()
            until("finished $what") { written() == ("Hello" to false) }
        }

        try {
            writes("the line", { model.toggleSavedLine(0); model.tutoring.explainLine(0) }) { model.uiState.learning.explanation?.let { it.text to it.writing } }
            // Kept before it was explained, the line shows its explanation too.
            assertEquals("Hello", model.uiState.savedLines.single().explanation)
            writes("the line's answer", { model.tutoring.askAboutLine(0, "Why?") }) { model.uiState.learning.questions.lastOrNull()?.let { it.answer to it.writing } }
            writes("the song", { model.tutoring.explainSong() }) { model.uiState.learning.songExplanation?.let { it.text to it.writing } }
            writes("the song's answer", { model.tutoring.askAboutSong("Why?") }) { model.uiState.learning.songQuestions.lastOrNull()?.let { it.answer to it.writing } }
            writes("the artist", { model.tutoring.aboutArtist() }) { model.uiState.learning.artist?.let { it.text to it.writing } }
            // The words' translation, each line as it's written.
            openAi.reply = { 200 to FakeOpenAi.stream("[\"Uno\", ", "\"Dos\", \"Tres\"]") }
            model.setTranslation(true)
            until("translated the lines so far") { model.uiState.learning.let { it.translating && it.translations == listOf("Uno", "Dos", "Tres") } }
            ending.getAndSet(CountDownLatch(1)).countDown()
            until("translated the lines") { model.uiState.learning.let { !it.translating && it.translations == listOf("Uno", "Dos", "Tres") } }
        } finally {
            ending.get().countDown()
        }
    }

    @Test
    fun whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutALine() =
        askedWhileTheOneBeforeIsHalfWritten({ askAboutLine(0, it) }) { it.learning.questions }

    @Test
    fun whatAnOlderAnswerWroteLastNeverLandsOnTheNextQuestionAboutTheSong() =
        askedWhileTheOneBeforeIsHalfWritten({ askAboutSong(it) }) { it.learning.songQuestions }

    @Test
    fun whatAnOlderExplanationWroteLastNeverLandsOnTheSameLineExplainedAgain() =
        droppedWhileHalfWritten("the number of one line", { tutoring.explainLine(0) }, { tutoring.explainLine(0) }) { it.learning.explanation }

    @Test
    fun whatTheSongsExplanationWroteLastNeverLandsOnTheOneAnotherModelWrites() =
        droppedWhileHalfWritten("explain the song in four parts", { tutoring.explainSong() }, { pickChatGptModel("gpt-6-terra"); tutoring.explainSong() }) { it.learning.songExplanation }

    @Test
    fun theArtistsAnswerIsWrittenAgainByAnotherModelPicked() =
        droppedWhileHalfWritten("get to know the artists", { tutoring.aboutArtist() }, { pickChatGptModel("gpt-6-terra"); tutoring.aboutArtist() }) { it.learning.artist }

    @Test
    fun whatTheArtistsAnswerWroteLastNeverLandsOnTheOneAskedOnceTheWordsAreOpenedAgain() =
        droppedWhileHalfWritten("get to know the artists", { tutoring.aboutArtist() }, { dismissLyrics(); playerLyrics(); tutoring.aboutArtist() }) { it.learning.artist }

    /**
     * Has an answer asked for with [ask], whose request holds [about], half written, with what was read of it not shown
     * yet, as it's read on the network's thread and shown on the main one. [again] drops it and asks again: [shown] then
     * holds the new answer, still to be written, not the older one's text.
     */
    private fun droppedWhileHalfWritten(about: String, ask: MainViewModel.() -> Unit, again: MainViewModel.() -> Unit, shown: (UiState) -> LineExplanation?) {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val account = account(openAi, accountFile(), signedIn = true, backend = backend)
        val cache = File.createTempFile("dropped-answers", ".json", app.cacheDir).apply { delete() }
        val model = lyricsModel(FakePlayback(), chatGpt = account, tutor = ChatGptTutor(account, LookupCache(cache, Dispatchers.Unconfined)))
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val sent = CountDownLatch(1)
        val start = CountDownLatch(1)
        val read = CountDownLatch(1)
        val rest = CountDownLatch(1)
        val next = CountDownLatch(1)
        backend.handler = { request ->
            when {
                request.url.toString() != ChatGpt.RESPONSES_URL || about !in FakeSpotify.bodyOf(request) -> openAi.answer(request) ?: FakeSpotify.html(request, "")
                asked.incrementAndGet() == 1 -> {
                    sent.countDown()
                    check(start.await(15, TimeUnit.SECONDS)) { "The test did not let the answer start" }
                    halfWritten(request, "Half an answer", read, rest)
                }
                else -> {
                    check(next.await(15, TimeUnit.SECONDS)) { "The test did not let the next answer come" }
                    checkNotNull(openAi.answer(request))
                }
            }
        }
        openAi.reply = { 200 to FakeOpenAi.stream("An answer") }
        fun written() = shown(model.uiState)?.let { it.text to it.writing }

        try {
            until("read the account") { model.uiState.chatGpt.email != null }
            model.ask()
            until("sent the question") { sent.count == 0L }
            // From here the main thread shows nothing until it's asked again: what's read is on its way.
            start.countDown()
            assertTrue(read.await(15, TimeUnit.SECONDS))

            model.again()
            idle()
            assertEquals("" to true, written())

            next.countDown()
            until("answered again") { written()?.second == false }
            assertEquals("An answer" to false, written())
        } finally {
            listOf(start, rest, next).forEach { it.countDown() }
        }
    }

    /**
     * Asks a question with [ask] while the one before is half written, with what was read of it not shown yet, as
     * it's read on the network's thread and shown on the main one. [questions] then hold the new one, still to be
     * answered, not the older one's text.
     */
    private fun askedWhileTheOneBeforeIsHalfWritten(ask: Tutoring.(String) -> Unit, questions: (UiState) -> List<LineQuestion>) {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val account = account(openAi, accountFile(), signedIn = true, backend = backend)
        val cache = File.createTempFile("line-answers", ".json", app.cacheDir).apply { delete() }
        val model = lyricsModel(FakePlayback(), chatGpt = account, tutor = ChatGptTutor(account, LookupCache(cache, Dispatchers.Unconfined)))
        val sent = CountDownLatch(1)
        val start = CountDownLatch(1)
        val read = CountDownLatch(1)
        val rest = CountDownLatch(1)
        val next = CountDownLatch(1)
        fun asked(request: Request, question: String) = FakeSpotify.bodyOf(request).contains("Question: $question")
        backend.handler = { request ->
            when {
                request.url.toString() != ChatGpt.RESPONSES_URL -> openAi.answer(request) ?: FakeSpotify.html(request, "")
                asked(request, "Half written?") -> {
                    sent.countDown()
                    check(start.await(15, TimeUnit.SECONDS)) { "The test did not let the answer start" }
                    halfWritten(request, "Half an answer", read, rest)
                }
                else -> {
                    if (asked(request, "The next one?")) check(next.await(15, TimeUnit.SECONDS)) { "The test did not let the next answer come" }
                    checkNotNull(openAi.answer(request))
                }
            }
        }
        openAi.reply = { 200 to FakeOpenAi.stream("An answer") }
        fun shown() = questions(model.uiState)

        try {
            model.tutoring.ask("The first one?")
            until("answered the first question") { shown().lastOrNull()?.done == true }
            model.tutoring.ask("Half written?")
            until("sent the question") { sent.count == 0L }
            // From here the main thread shows nothing until the next question is asked: what's read is on its way.
            start.countDown()
            assertTrue(read.await(15, TimeUnit.SECONDS))

            model.tutoring.ask("The next one?")
            idle()
            assertEquals(listOf("The first one?", "The next one?"), shown().map { it.question })
            assertEquals(LineQuestion("The next one?"), shown().last())

            next.countDown()
            until("answered the next question") { shown().last().done }
            assertEquals(LineQuestion("The next one?", "An answer", done = true), shown().last())
        } finally {
            listOf(start, rest, next).forEach { it.countDown() }
        }
    }

    /**
     * ChatGPT's answer to [request] with [written] and no more until [rest] counts down; [read] counts down once
     * that much was read, so a test can act while an answer is half written.
     */
    private fun halfWritten(request: Request, written: String, read: CountDownLatch, rest: CountDownLatch): Response {
        val first = Buffer().writeUtf8(FakeOpenAi.stream(written, end = null))
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (!first.exhausted()) return first.read(sink, byteCount)
                read.countDown()
                check(rest.await(15, TimeUnit.SECONDS)) { "The test did not let the answer end" }
                return -1
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit
        }
        return FakeSpotify.html(request, "").newBuilder().body(source.buffer().asResponseBody(null)).build()
    }

    @Test
    fun closingLyricsStopsEveryAnswerStillBeingWrittenForThoseWords() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val release = CountDownLatch(1)
        val cancelled = ConcurrentHashMap.newKeySet<Call>()
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled += call
            }
        }).build()
        client.dispatcher.maxRequestsPerHost = 12
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val answers = LookupCache(File(app.cacheDir, "teaching-cancel.json"), Dispatchers.Unconfined)
        val tutor = ChatGptTutor(account, answers)
        val translator = Translator(fake.client(), answers, Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), translator = translator, chatGpt = account, tutor = tutor)
        until("read the account") { model.uiState.chatGpt.email != null }
        openAi.reply = {
            check(release.await(5, TimeUnit.SECONDS)) { "The test did not release the teaching answers" }
            200 to FakeOpenAi.stream("An old answer")
        }

        try {
            model.tutoring.lookUpWord(Word("One"), 0)
            model.tutoring.findExamples(0)
            model.tutoring.explainLine(0)
            model.tutoring.askAboutLine(0, "Why this word?")
            model.tutoring.explainSong()
            model.tutoring.askAboutSong("Why this song?")
            model.tutoring.findWordsToKnow()
            model.tutoring.aboutArtist()
            // Explaining the song also looks for its covers and samples, for nine replies in all.
            until("started all nine requests") { openAi.asked.size >= 9 }
            assertEquals(9, openAi.asked.size)
            model.dismissLyrics()

            assertEquals("Every request for the closed song was cancelled", 9, cancelled.size)
            assertNull(model.uiState.lyricsFor)
            assertNull(model.uiState.word)
            assertNull(model.uiState.learning.examples)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun closingLyricsStopsTheChordsReadingsAndTranslationForThoseWords() {
        val held = setOf("utaten.com", "clients5.google.com")
        val started = ConcurrentHashMap.newKeySet<String>()
        val cancelled = ConcurrentHashMap.newKeySet<String>()
        val release = CountDownLatch(1)
        val backend = FakeSpotify().apply {
            handler = { request ->
                val host = request.url.host
                if (host in held) {
                    started += host
                    check(release.await(8, TimeUnit.SECONDS)) { "The test did not release $host" }
                }
                FakeSpotify.html(request, "", code = 503)
            }
        }
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                cancelled += call.request().url.host
            }
        }).build()
        val chordsStarted = CompletableDeferred<Unit>()
        val chordsStopped = CompletableDeferred<Unit>()
        val chords = ChordFinder(client, Dispatchers.Unconfined, chordWiki = ChordWikiPages {
            chordsStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                chordsStopped.complete(Unit)
            }
        })
        val reading = SungReadings(client, ioDispatcher = Dispatchers.Unconfined)
        val answers = LookupCache(File(app.cacheDir, "closed-translation.json"), Dispatchers.Unconfined)
        val translation = Translator(client, answers, Dispatchers.Unconfined)
        fake.handler = { request -> FakeSpotify.html(request, """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"川の道を歩いていく\n朝の光に歌っている"}]""") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val playback = FakePlayback().apply { playing.value = following() }
        val model = playingModel(playback, lyricsFinder = finder, chordFinder = chords, sungReadings = reading, translator = translation)
        try {
            model.playerLyrics()
            until("showed Japanese words") { model.uiState.lyrics.startsWith("川の道") }
            model.setReadings(true)
            model.setTranslation(true)
            model.setChords(true)
            until("asked for chords, readings and translation") { chordsStarted.isCompleted && started.containsAll(held) }

            model.dismissLyrics()
            idle()

            assertTrue("The chord lookup was stopped", chordsStopped.isCompleted)
            assertEquals(held, cancelled.intersect(held))
            assertNull(model.uiState.lyricsFor)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun switchingModelsStopsTheOldExplanationsAndTranslatesAgain() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val backend = FakeSpotify()
        val release = CountDownLatch(1)
        val cancelled = ConcurrentHashMap.newKeySet<Call>()
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled += call
            }
        }).build()
        client.dispatcher.maxRequestsPerHost = 8
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val answers = LookupCache(File(app.cacheDir, "changing-teacher.json"), Dispatchers.Unconfined)
        val tutor = ChatGptTutor(account, answers)
        val translator = Translator(fake.client(), answers, Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), translator = translator, chatGpt = account, tutor = tutor)
        val chosen = "gpt-6-terra"
        try {
            until("read the account") { model.uiState.chatGpt.email != null }
            assertNotEquals(chosen, model.uiState.chatGpt.model)
            openAi.reply = {
                check(release.await(12, TimeUnit.SECONDS)) { "The test did not release the teaching answers" }
                200 to FakeOpenAi.stream("An old answer")
            }
            model.setChatGptTranslation(true)
            model.setTranslation(true)
            model.tutoring.explainLine(0)
            model.tutoring.explainSong()
            // Translation, both explanations, and the song facts are all in flight.
            until("started the four requests") { openAi.asked.size >= 4 }
            model.pickChatGptModel(chosen)

            assertEquals(3, cancelled.size)
            assertNull(model.uiState.learning.explanation)
            assertNull(model.uiState.learning.songExplanation)
            until("started a translation with the selected model") { openAi.asked.any { it.optString("model") == chosen } }
        } finally {
            model.viewModelScope.cancel()
            release.countDown()
            model.onClearedForTest()
        }
    }

    @Test
    fun anAccountSignedInBeforeIsShownWithItsModelsAndTheOnePicked() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val account = account(openAi, accountFile(), signedIn = true)
        prefs().edit().putString("chatgpt_model", "gpt-6-terra").commit()
        val model = model(chatGpt = account)
        until("read the account") { model.uiState.chatGpt.models.isNotEmpty() }
        assertEquals(FakeOpenAi.EMAIL, model.uiState.chatGpt.email)
        assertEquals(listOf("gpt-6.1-sol", "gpt-6-terra"), model.uiState.chatGpt.models.map { it.slug })
        assertEquals("gpt-6-terra", account.picked)
        model.pickChatGptModel("gpt-6.1-sol")
        assertEquals("gpt-6.1-sol", model.uiState.chatGpt.model)
        assertEquals("gpt-6.1-sol", prefs().getString("chatgpt_model", null))
        assertEquals("gpt-6.1-sol", account.picked)
        model.signOutOfChatGpt()
        assertEquals(ChatGptState(), model.uiState.chatGpt)
        until("revoked") { fake.requestedUrls.any { it.startsWith(ChatGpt.REVOKE_URL) } }
    }

    @Test
    fun anAccountThatCantBeReadIsLeftSignedOut() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = model(chatGpt = account(openAi, accountFile(), signedIn = false))
        idle()
        Thread.sleep(200)
        idle()
        assertEquals(ChatGptState(), model.uiState.chatGpt)
    }

    @Test
    fun signingInWithChatGptOpensTheBrowserThenWelcomesOnceAndAsksTheModels() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = model(chatGpt = account(openAi, accountFile(), signedIn = false))
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        var done = 0
        model.signInWithChatGpt { done++ }
        assertTrue(model.uiState.chatGpt.signingIn)
        until("opened the browser") { effects.isNotEmpty() }
        val open = effects.single() as Effect.Open
        openAi.authorize = open.url.toHttpUrl()
        kotlin.concurrent.thread { openAi.comeBack() }
        until("signed in") { model.uiState.chatGpt.email != null && model.uiState.chatGpt.models.isNotEmpty() }
        assertEquals(FakeOpenAi.EMAIL, model.uiState.chatGpt.email)
        assertTrue(model.uiState.chatGpt.welcome)
        assertFalse(model.uiState.chatGpt.signingIn)
        assertEquals(1, done)
        model.dismissChatGptWelcome()
        assertFalse(model.uiState.chatGpt.welcome)
        assertTrue(prefs().getBoolean("chatgpt_welcomed", false))
    }

    @Test
    fun aSignInTheBrowserNeverAnswersEndsWhenCancelledAndOneThatReplacesItWinsTheEnd() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = model(chatGpt = account(openAi, accountFile(), signedIn = false))
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        var first = 0
        model.signInWithChatGpt { first++ }
        until("opened the browser") { effects.isNotEmpty() }
        model.cancelChatGptSignIn()
        assertFalse(model.uiState.chatGpt.signingIn)
        until("stopped") { first == 1 }
        // A second sign-in replacing a first one is the only one to say it's over.
        var second = 0
        var replaced = 0
        fun browserPort(at: Int): Int {
            val authorize = (effects[at] as Effect.Open).url.toHttpUrl()
            return checkNotNull(authorize.queryParameter("redirect_uri")).toHttpUrl().port
        }
        try {
            model.signInWithChatGpt { replaced++ }
            until("the replaced sign-in opened the browser") { effects.size == 2 }
            val oldPort = browserPort(1)
            model.signInWithChatGpt { second++ }
            until("the replacement can open its own browser") { effects.size == 3 }
            // The new callback may reuse the same port, but the old listener cannot keep a different one.
            if (browserPort(2) != oldPort) until("the replaced browser listener closed") {
                try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", oldPort), 500) }
                    false
                } catch (_: ConnectException) {
                    true
                }
            }
            model.cancelChatGptSignIn()
            until("the replacement stopped") { second == 1 }
            assertEquals(0, replaced)
            assertEquals(ChatGptState(), model.uiState.chatGpt)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun signingOutWhileTheBrowserIsOpenStopsWaitingForIt() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = model(chatGpt = account(openAi, accountFile(), signedIn = false))
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        var done = 0
        try {
            model.signInWithChatGpt { done++ }
            until("opened the browser") { effects.isNotEmpty() }
            model.signOutOfChatGpt()
            until("stopped") { done == 1 }
            assertEquals(ChatGptState(), model.uiState.chatGpt)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun aSignInTheBrowserRefusesShowsWhyAndSignsNobodyIn() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = model(chatGpt = account(openAi, accountFile(), signedIn = false))
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.signInWithChatGpt { }
        until("opened the browser") { effects.isNotEmpty() }
        openAi.authorize = (effects.single() as Effect.Open).url.toHttpUrl()
        kotlin.concurrent.thread { openAi.comeBack("error=access_denied&state=${openAi.authorize.queryParameter("state")}") }
        until("failed") { model.uiState.chatGpt.problem != null }
        assertNull(model.uiState.chatGpt.email)
        assertFalse(model.uiState.chatGpt.welcome)
        assertFalse(model.uiState.chatGpt.signingIn)
    }

    private val catalogue = mapOf("Hush" to "Band", "Moon" to "Luna", "Stars" to "Orbit")

    /** Deezer holding the [catalogue] songs a search names, Apple nothing, and ChatGPT the account's. */
    private fun searchableCatalogue(openAi: FakeOpenAi) {
        fake.handler = { request ->
            val asked = request.url.queryParameter("q").orEmpty()
            when {
                openAi.answer(request) != null -> checkNotNull(openAi.answer(request)) { "Expected openAi.answer(request) to be non-null" }
                request.url.host == "api.deezer.com" -> {
                    val tracks = catalogue.filter { (title, _) -> title in asked }.entries.joinToString(",") { (title, artist) ->
                        """{"id":${title.length},"title":"$title","link":"https://www.deezer.com/track/${title.length}","artist":{"name":"$artist"},"album":{"cover_big":"https://cdn/$title.jpg"}}"""
                    }
                    FakeSpotify.html(request, """{"data":[$tracks]}""")
                }
                request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                else -> FakeSpotify.html(request, "")
            }
        }
    }

    /** A model signed in with ChatGPT, which [openAi] answers for, searching [catalogue]. */
    private fun searchingModel(openAi: FakeOpenAi): MainViewModel {
        val account = account(openAi, accountFile(), signedIn = true)
        searchableCatalogue(openAi)
        val tutor = ChatGptTutor(account, LookupCache(File.createTempFile("answers", ".json", app.cacheDir).apply { delete() }, Dispatchers.Unconfined))
        val model = model(chatGpt = account, tutor = tutor, songSearcher = SongSearcher(fake.client(), country = "AR", ioDispatcher = Dispatchers.Unconfined))
        until("read the account") { model.uiState.chatGpt.email != null }
        return model
    }

    @Test
    fun aSearchWithNothingToSearchByOrNothingSearchedIsAnInvalidLink() {
        val searching = model(songSearcher = SongSearcher(fake.client(), ioDispatcher = Dispatchers.Unconfined))
        for ((model, words) in listOf(model() to "Hush Band", searching to "   ", searching to "https://example.com/song")) {
            model.searchSongs(words)
            idle()
            assertEquals(AppError.INVALID_URL, model.uiState.error)
            assertTrue(model.uiState.songSearch.isEmpty())
            assertFalse(model.uiState.isSearchingSongs)
        }
    }

    @Test
    fun wordsThatNameNothingStopTheLookupTheyReplace() {
        val model = model()
        val held = CountDownLatch(1)
        val answer = fake.handler
        fake.handler = { request -> held.await(5, TimeUnit.SECONDS); answer(request) }
        try {
            model.chooseSong(MusicMetadata("Moon", "Luna"))
            assertTrue(model.lookingUp)
            model.onUrlChange("An unrelated name")
            model.resolveTypedInput()
            assertFalse(model.uiState.isLoading)
            assertFalse(model.lookingUp)
        } finally {
            held.countDown()
        }
        pass(1_000)
        assertEquals(AppError.INVALID_URL, model.uiState.error)
        assertNull(model.uiState.result)
    }

    @Test
    fun closingTheSearchSheetCancelsTheCatalogueRequest() {
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val catalogue = FakeSpotify()
        catalogue.handler = { request ->
            asked.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "The test did not release the catalogue request" }
            FakeSpotify.html(request, "{}")
        }
        val client = catalogue.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) = cancelled.countDown()
        }).build()
        val model = model(songSearcher = SongSearcher(client, country = "AR", ioDispatcher = Dispatchers.Unconfined))
        model.searchSongs("Hush Band")
        try {
            until("asked the catalogue") { asked.count == 0L }
            assertTrue(model.uiState.isSearchingSongs)
            model.dismissSongSearch()
            assertTrue("The old search was cancelled", cancelled.await(1, TimeUnit.SECONDS))
            assertFalse(model.uiState.isSearchingSongs)
            assertTrue(model.uiState.songSearch.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aSongSearchNoServiceAnswersIsntOneThatFoundNothing() {
        fake.handler = { throw java.io.IOException("offline") }
        val model = model(songSearcher = SongSearcher(fake.client(), country = "AR", ioDispatcher = Dispatchers.Unconfined))
        model.searchSongs("Hush")
        until("failed") { model.uiState.songSearchFailed && !model.uiState.isAskingForSongs }
        assertTrue(model.uiState.songSearch.isEmpty())
        // Closed, there's nothing to say of it.
        model.dismissSongSearch()
        assertFalse(model.uiState.songSearchFailed)
        // Searched again, the last one's failure isn't this one's.
        model.searchSongs("Hush")
        until("failed again") { model.uiState.songSearchFailed && !model.uiState.isAskingForSongs }
        fake.handler = { request ->
            assertFalse(model.uiState.songSearchFailed)
            FakeSpotify.html(request, """{"data":[],"results":[]}""")
        }
        model.searchSongs("Moon")
        until("answered") { model.uiState.songSearchQuery == "Moon" && !model.uiState.isSearchingSongs }
        assertFalse(model.uiState.songSearchFailed)
        assertTrue(model.uiState.songSearch.isEmpty())
    }

    @Test
    fun aSongSearchShowsWhatTheCatalogueHoldsAndChoosingOneResolvesItsOwnLink() {
        searchableCatalogue(FakeOpenAi(System::currentTimeMillis))
        val model = model(songSearcher = SongSearcher(fake.client(), country = "AR", ioDispatcher = Dispatchers.Unconfined))
        model.searchSongs("  Hush  ")
        until("found") { model.uiState.songSearch.isNotEmpty() }
        assertEquals("Hush", model.uiState.songSearchQuery)
        assertEquals(listOf("Hush"), model.uiState.songSearch.map { it.title })
        assertFalse(model.uiState.isAskingForSongs)
        assertEquals(0, model.uiState.songsFromChatGpt)
        // Choosing a song closes the search and cleans its own link just as if it had been pasted.
        model.chooseSong(MusicMetadata("Hush", "Band", url = "https://deezer.com/track/4?utm_source=catalogue"))
        assertTrue(model.uiState.songSearch.isEmpty())
        assertEquals("", model.uiState.songSearchQuery)
        assertEquals("https://www.deezer.com/track/4", model.uiState.linkText)
        // Its lookup runs on another thread and ends by clearing the box, which would clear the next song's name as well.
        until("looked the link up") { !model.uiState.isLoading }
        // One without is looked up by its name. Its cover is held, as the box empties once it's found.
        val coverHeld = CountDownLatch(1)
        val answer = fake.handler
        fake.handler = { request -> coverHeld.await(5, TimeUnit.SECONDS); answer(request) }
        try {
            model.chooseSong(MusicMetadata("Moon", "Luna"))
            assertEquals(MusicLinks.recognizedSong(MusicMetadata("Moon", "Luna")).text, model.uiState.linkText)
            model.openNamedSong("Stars", "Orbit")
            assertEquals(MusicLinks.recognizedSong(MusicMetadata("Stars", "Orbit")).text, model.uiState.linkText)
        } finally {
            coverHeld.countDown()
        }
        until("looked the song up") { !model.uiState.isLoading }
    }

    @Test
    fun aSongSearchStopsTheLookupItReplaces() {
        searchableCatalogue(FakeOpenAi(System::currentTimeMillis))
        val model = model(songSearcher = SongSearcher(fake.client(), country = "AR", ioDispatcher = Dispatchers.Unconfined))
        val held = CountDownLatch(1)
        val answer = fake.handler
        fake.handler = { request -> held.await(5, TimeUnit.SECONDS); answer(request) }
        try {
            model.chooseSong(MusicMetadata("Moon", "Luna"))
            assertTrue(model.uiState.isLoading)
            model.searchSongs("Hush")
            assertFalse(model.uiState.isLoading)
        } finally {
            held.countDown()
        }
        until("found") { model.uiState.songSearch.isNotEmpty() }
        // The song looked up before never shows over what was searched.
        pass(1_000)
        assertNull(model.uiState.result)
        assertFalse(model.uiState.isLoading)
    }

    @Test
    fun theNextSongHeardIsFollowedOnlyOnceItsWordsAreFound() {
        val ears = ScriptedEars(heardNow())
        val playback = FakePlayback()
        val moonHeld = CountDownLatch(1)
        fake.handler = { request ->
            when {
                request.url.host != "lrclib.net" -> FakeSpotify.html(request, "")
                "Moon" in request.url.toString() -> { moonHeld.await(10, TimeUnit.SECONDS); FakeSpotify.html(request, timed.replace("Hush", "Moon").replace("Band", "Luna")) }
                else -> FakeSpotify.html(request, timed)
            }
        }
        playback.playing.value = null
        // Looked up on a thread of its own, so the next song's words can be held while it's shown.
        val model = playingModel(playback, lyricsFinder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0), listener = ears)
        model.playerLyrics()
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        playback.onThePhone = null
        model.listenAlong()
        idle()
        assertNotNull(model.uiState.following)
        val next = MusicMetadata("Moon", "Luna")
        ears.queue.add(heardNow(of = next, at = 1_000, match = "m2"))
        pass(8_500)
        until("the next song shown") { model.uiState.lyricsFor == next }
        // Its place has no lines to light yet, so nothing follows it, rather than the last song's place or its own.
        assertNull(model.uiState.following)
        moonHeld.countDown()
        until("found its words") { model.uiState.lyrics.isNotEmpty() }
        until("followed") { model.uiState.following != null }
    }

    @Test
    fun guestCreditDoesNotProveASongSuggestedByChatGpt() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        openAi.reply = { _ ->
            200 to FakeOpenAi.stream("""[{"title":"Stars","artist":"Corvo feat. Orbit Sky"},{"title":"Moon","artist":"Luna"}]""")
        }
        model.searchSongs("songs about a quiet night")
        until("named") { model.uiState.songsFromChatGpt > 0 }
        assertEquals(listOf("Moon"), model.uiState.songSearch.map { it.title })
    }

    @Test
    fun aSongChatGptNamesIsLeftOutWhenItsSearchFails() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        val answer = fake.handler
        fake.handler = { request -> if ("Hush" in request.url.toString()) FakeSpotify.html(request, "", code = 500) else answer(request) }
        openAi.reply = { _ -> 200 to FakeOpenAi.stream("""[{"title":"Hush","artist":"Band"},{"title":"Moon","artist":"Luna"}]""") }
        model.searchSongs("songs about a quiet night")
        until("named") { model.uiState.songsFromChatGpt > 0 }
        assertEquals(listOf("Moon"), model.uiState.songSearch.map { it.title })
    }

    @Test
    fun aDescriptionIsAlsoAskedOfChatGptAndItsSongsLeadAsAPlaylist() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        openAi.reply = { _ ->
            200 to FakeOpenAi.stream("""[{"title":"Hush","artist":"Band"},{"title":"Moon","artist":"Luna"},{"title":"Made Up","artist":"Nobody"},{"title":"Stars","artist":"Orbit"},{"title":"hush","artist":"BAND"}]""")
        }
        // Too short a search to be a description: only the catalogue is asked.
        model.searchSongs("Hush")
        until("found") { model.uiState.songSearch.isNotEmpty() }
        assertTrue(openAi.asked.isEmpty())
        // Too few of ChatGPT's songs make no playlist.
        model.playlistFromSearch()
        assertNull(model.uiState.result)

        model.searchSongs("quiet songs about hush and moon")
        until("named") { model.uiState.songsFromChatGpt == 3 }
        assertEquals(listOf("Hush", "Moon", "Stars"), model.uiState.songSearch.map { it.title })
        assertFalse(model.uiState.isAskingForSongs)
        model.playlistFromSearch()
        val playlist = checkNotNull(model.uiState.result) { "Expected model.uiState.result to be non-null" }
        assertEquals(ItemType.PLAYLIST, playlist.type)
        assertEquals("quiet songs about hush and moon", playlist.title)
        assertEquals(listOf("Hush", "Moon", "Stars"), playlist.tracks.map { it.title })
        assertEquals("https://cdn/Hush.jpg", playlist.artworkUrl)
        assertTrue(model.uiState.songSearch.isEmpty())
        assertFalse(model.uiState.songsLike)

        // A song the catalogue found too is listed once, as ChatGPT's.
        model.searchSongs("quiet songs like Moon")
        until("named") { model.uiState.songSearchQuery == "quiet songs like Moon" && model.uiState.songsFromChatGpt == 3 }
        assertEquals(listOf("Hush", "Moon", "Stars"), model.uiState.songSearch.map { it.title })
    }

    @Test
    fun aDescriptionIsThreeWordsOrMore() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        openAi.reply = { _ -> 200 to FakeOpenAi.stream("[]") }
        model.searchSongs("hush moon")
        until("found") { model.uiState.songSearchQuery == "hush moon" && !model.uiState.isSearchingSongs }
        assertTrue(openAi.asked.isEmpty())
        model.searchSongs("hush moon stars")
        until("asked") { openAi.asked.isNotEmpty() }
    }

    @Test
    fun searchingForSongsByDescriptionShowsThatAnAnswerIsPending() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        openAi.reply = {
            asked.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "The test did not release the song description answer" }
            200 to FakeOpenAi.stream("[]")
        }
        model.searchSongs("quiet songs about Hush")
        try {
            until("asked for descriptive matches") { asked.count == 0L }
            assertTrue(model.uiState.isAskingForSongs)
        } finally {
            release.countDown()
        }
        until("finished the description") { !model.uiState.isSearchingSongs && !model.uiState.isAskingForSongs }
        assertEquals(listOf("Hush"), model.uiState.songSearch.map(MusicMetadata::title))
    }

    @Test
    fun aDescriptionChatGptNamesNothingRealForLeavesTheCatalogueSongsAlone() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        openAi.reply = { _ -> 200 to FakeOpenAi.stream("""[{"title":"Made Up","artist":"Nobody"}]""") }
        model.searchSongs("a song named Hush maybe")
        until("asked") { openAi.asked.isNotEmpty() }
        until("answered") { !model.uiState.isAskingForSongs && model.uiState.songSearchQuery.isNotEmpty() }
        assertEquals(0, model.uiState.songsFromChatGpt)
        assertEquals(listOf("Hush"), model.uiState.songSearch.map { it.title })
    }

    @Test
    fun songsLikeOneAreFoundInTheCatalogueAndSayWhenNoneAre() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = searchingModel(openAi)
        openAi.reply = { _ -> 200 to FakeOpenAi.stream("""[{"title":"Moon","artist":"Luna"},{"title":"Made Up","artist":"Nobody"},{"title":"Stars","artist":"Orbit"},{"title":"Swapped","artist":"Moon"}]""") }
        model.songsLike(song)
        until("listed") { model.uiState.songsLike }
        assertFalse(model.uiState.isLoading)
        assertEquals(listOf("Moon", "Stars"), model.uiState.result?.tracks?.map { it.title })
        assertEquals("Hush", model.uiState.result?.title)
        // None of them in the catalogue is an error to read, not an empty list. While ChatGPT thinks, the last list is gone.
        val release = CountDownLatch(1)
        openAi.reply = { _ -> release.await(5, TimeUnit.SECONDS); 200 to FakeOpenAi.stream("""[{"title":"Made Up","artist":"Nobody"}]""") }
        try {
            model.songsLike(MusicMetadata("Other", "Band"))
            assertTrue(model.uiState.isLoading)
            assertNull(model.uiState.result)
        } finally {
            release.countDown()
        }
        until("failed") { model.uiState.error == AppError.NO_SONGS_LIKE }
        assertFalse(model.uiState.isLoading)
        // Without ChatGPT or a catalogue there is nothing to ask.
        val before = model().uiState
        val bare = model()
        bare.songsLike(song)
        assertEquals(before, bare.uiState)
    }

    @Test
    fun wordsLeftAreKeptAndComeBackWithoutAskingAgain() {
        val model = lyricsModel(FakePlayback())
        val asked = lrclibAsked()
        assertTrue(asked > 0)
        model.keep()
        model.dismissLyrics()
        assertEquals("", model.uiState.lyrics)
        model.playerLyrics()
        idle()
        assertEquals("One\nTwo\nThree", model.uiState.lyrics)
        assertEquals(3, model.uiState.lyricLines.size)
        assertEquals(asked, lrclibAsked())
        assertFalse(model.uiState.isLoadingLyrics)
    }

    @Test
    fun wordsLeftWhileStillLookedUpAreKeptOnceFound() {
        val disk = File(app.cacheDir, "kept-later.json").apply { delete() }
        val held = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") held.await(5, TimeUnit.SECONDS)
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "")
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val first = playingModel(playback, lyricsFinder = finder, keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        try {
            first.playerLyrics()
            idle()
            assertTrue(first.uiState.isLoadingLyrics)
            first.keep()
        } finally {
            held.countDown()
        }
        until("found") { first.uiState.lyrics == "One\nTwo\nThree" }
        first.dismissLyrics()
        idle()
        val second = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals("One\nTwo\nThree", second.uiState.lyrics)
    }

    @Test
    fun wordsKeptOnDiskShowAtOnceInTheNextSession() {
        val disk = File(app.cacheDir, "kept-vm.json").apply { delete() }
        val first = lyricsModel(FakePlayback(), keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        first.keep()
        first.dismissLyrics()
        idle()
        // Another session whose services have nothing shows the words it kept.
        val second = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals("One\nTwo\nThree", second.uiState.lyrics)
    }

    @Test
    fun timedLinesKeptWithoutTheLookupCanStillLearnThePaceOfTheSong() = runBlocking {
        val disk = File(app.cacheDir, "kept-no-lookup.json").apply { delete() }
        val cache = LookupCache(disk, Dispatchers.Unconfined)
        lyricsModel(FakePlayback(), keptOnDisk = cache).dismissLyrics()
        idle()
        // The lines and their times survived, but nothing says which recording they were timed for.
        val (key, json) = cache.entries().single()
        cache.keep(key, checkNotNull(KeptWords.from(json)).copy(found = null).json())
        val model = lyricsModel(
            FakePlayback(), answer = "[]", app = following().copy(durationMs = 60_000),
            keptOnDisk = LookupCache(disk, Dispatchers.Unconfined), listener = ScriptedEars(heardNow().copy(speed = 1.25f))
        )
        assertFalse(model.uiState.lyricsOffTake)
        assertEquals(listOf(0L, 10_000L, 20_000L), model.uiState.lyricLines.map { it.timeMs })
        model.listenAlong()
        idle()
        model.stopListeningAlong()
        // From the first line put in time, ten seconds of the words take eight seconds to sing.
        model.nudgeSync(500)
        assertEquals(listOf(500L, 8_500L, 16_500L), model.uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun aLineKeptFromOtherWordsMovesToItsLineInTheKeptWordsOpenedAgain() {
        val disk = File(app.cacheDir, "kept-other-words.json").apply { delete() }
        lyricsModel(FakePlayback(), answer = timed.replace("Two", "Two again"), keptOnDisk = LookupCache(disk, Dispatchers.Unconfined)).dismissLyrics()
        idle()
        lyricsModel(FakePlayback()).toggleSavedLine(1)
        val model = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals(listOf("One", "Two again", "Three"), model.uiState.lyricLines.map { it.text })
        until("the kept line moved") { model.uiState.savedLines.single().text == "Two again" }
    }

    private val skyKeptAsJapanese = SavedLine(
        "天空・世界", reading = "てんくう・せかい", romanized = "tenkū・sekai", translation = "sky and world", title = "Hush", artist = "Band",
        interval = 4, ease = 270, step = 1, due = 9_000, ruby = listOf(Ruby("天空", "てんくう"), Ruby("・"), Ruby("世界", "せかい")), readWith = 39
    )

    /** [cards], kept before, once [song]'s [words] show, with [readings] on or off. */
    private fun cardsOnceShown(words: List<String>, cards: List<SavedLine>, readings: Boolean = false): List<SavedLine> {
        prefs().edit().putBoolean("lyrics_readings", readings).commit()
        SavedLinesStore(prefs()).addAll(cards)
        val model = lyricsModel(FakePlayback(), answer = """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"${words.joinToString("\\n")}"}]""")
        assertEquals(words, model.uiState.wordLines)
        idle()
        until("the readings are worked out") { model.learningField("readingsJob").let { it == null || (it as Job).isCompleted } }
        assertEquals(readings, model.uiState.learning.lines.isNotEmpty())
        return model.uiState.savedLines.also { assertEquals(it, SavedLinesStore(prefs()).load()) }
    }

    @Test
    fun aCardKeptAsJapaneseForAMarkIsReadAsItsSongIsOnceItOpens() {
        val love = skyKeptAsJapanese.copy(text = "我爱你", reading = "わが爱你", romanized = "waga爱你", ruby = listOf(Ruby("我", "わが"), Ruby("爱你")))
        val byHand = skyKeptAsJapanese.copy(text = "山", reading = "やま", romanized = null, ruby = listOf(Ruby("山", "やま", Reader.USER)), readByHand = true, readWith = Readings.VERSION)
        val other = skyKeptAsJapanese.copy(title = "Other", readWith = Readings.VERSION)
        val words = listOf("天空・世界", "我爱你", "山")
        val inPinyin = Readings.of(words, Script.CHINESE)
        for (readings in listOf(false, true)) {
            prefs().edit().remove("saved_lines").commit()
            val cards = cardsOnceShown(words, listOf(skyKeptAsJapanese, love, byHand, other), readings)
            // Practised as far as they were, and translated as they were.
            assertEquals(listOf(skyKeptAsJapanese.readBy(inPinyin[0]), love.readBy(inPinyin[1]), byHand, other), cards)
            assertEquals(listOf("wǒ", "ài", "nǐ"), cards[1].ruby?.map { it.reading })
        }
    }

    @Test
    fun aCardWhoseCharactersWereChangedToJapansTakesItsSongsLineAndReadingOnceItOpens() {
        // Taken for Japanese, the song's own characters were too: 爱 was 愛.
        val changed = skyKeptAsJapanese.copy(
            text = "我愛你・我想你", reading = "わが愛你・わがそう你", romanized = "waga愛你・wagasō你",
            ruby = listOf(Ruby("我", "わが"), Ruby("愛你・"), Ruby("我", "わが"), Ruby("想", "そう"), Ruby("你"))
        )
        val words = listOf("我爱你・我想你", "天空・世界")
        val card = cardsOnceShown(words, listOf(changed), readings = true).single()
        assertEquals(changed.copy(text = words[0]).readBy(Readings.of(words, Script.CHINESE).first()), card.copy(artworkUrl = null))
    }

    @Test
    fun aCardLetGoWhileItsReadInItsSongsScriptStaysGone() {
        prefs().edit().putBoolean("lyrics_readings", false).commit()
        val other = skyKeptAsJapanese.copy(title = "Other", readWith = Readings.VERSION)
        SavedLinesStore(prefs()).addAll(listOf(skyKeptAsJapanese.copy(readWith = Readings.VERSION), other))
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Hush","artistName":"Band","duration":60,"plainLyrics":"天空・世界\n我爱你"}]""" else "")
        }
        // Held from when the words show, which is when the card is to be read.
        var shown: MainViewModel? = null
        val reading = ArrayDeque<Runnable>()
        val held = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) =
                if (shown?.uiState?.wordLines.isNullOrEmpty()) block.run() else reading.addLast(block)
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = playingModel(FakePlayback().apply { playing.value = following() }, lyricsFinder = finder, lookAhead = false, systemDispatcher = held)
        shown = model
        model.playerLyrics()
        until("showed the words") { model.uiState.wordLines == listOf("天空・世界", "我爱你") }
        idle()
        assertTrue("The card must still be on its way to be read", reading.isNotEmpty())
        model.toggleSavedLine(0)
        while (reading.isNotEmpty()) {
            reading.removeFirst().run()
            idle()
        }
        assertEquals(listOf(other), model.uiState.savedLines)
        assertEquals(listOf(other), SavedLinesStore(prefs()).load())
    }

    @Test
    fun aKanjiCardOfAJapaneseSongStaysJapaneseOnceItOpens() {
        val people = skyKeptAsJapanese.copy(text = "人・人々", reading = "ひと・ひと々", ruby = listOf(Ruby("人", "ひと"), Ruby("・"), Ruby("人", "ひと"), Ruby("々")))
        for (readings in listOf(false, true)) {
            prefs().edit().remove("saved_lines").commit()
            val cards = cardsOnceShown(listOf("人・人々", "天空・世界", "人は歌う"), listOf(people, skyKeptAsJapanese), readings)
            assertEquals(listOf("ひと・ひと々", "てんくう・せかい"), cards.map { it.reading })
        }
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10ACardOfAChineseSongKeptAsJapaneseIsLeftWithNoReadingAndAKoreanOneIsReadInKorean() {
        val unread = skyKeptAsJapanese.copy(reading = null, romanized = null, ruby = null, readWith = null)
        assertEquals(listOf(unread), cardsOnceShown(listOf("天空・世界", "我爱你"), listOf(skyKeptAsJapanese)))
        prefs().edit().remove("saved_lines").commit()
        val korean = skyKeptAsJapanese.copy(text = "愛・사랑", reading = "あい・사랑", ruby = listOf(Ruby("愛", "あい"), Ruby("・사랑")))
        val words = listOf("愛・사랑", "너・나")
        assertEquals(listOf(korean.readBy(Readings.of(words, Script.KOREAN).first())), cardsOnceShown(words, listOf(korean)))
    }

    @Test
    fun keptWordsOpenedAgainAreTranslatedWhenTranslationWasTurnedOnSince() {
        val model = lyricsModel(FakePlayback(), translator = failingTranslator("kept-then-translated"))
        model.dismissLyrics()
        model.setTranslation(true)
        model.playerLyrics()
        assertEquals("One\nTwo\nThree", model.uiState.lyrics)
        // Translated, or tried: these services answer nothing.
        until("translated") { model.uiState.learning.let { it.translations.isNotEmpty() || it.translationFailed } }
    }

    @Test
    fun keptWordsOpenedAgainLookUpChordsTurnedOnSince() {
        val playback = FakePlayback()
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        playback.playing.value = following()
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = playingModel(playback, lyricsFinder = finder, chordFinder = ChordFinder(fake.inlineClient(), Dispatchers.Unconfined))
        model.playerLyrics()
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        model.dismissLyrics()
        model.setChords(true)
        model.playerLyrics()
        assertEquals("One\nTwo\nThree", model.uiState.lyrics)
        // Looked up, or tried: these services answer nothing.
        until("looked the chords up") { model.uiState.chords.tried }
    }

    @Test
    fun aLineKeptBeforeItCouldBeTimedIsTimedByKeptWordsOpenedInTheNextSession() {
        val disk = File(app.cacheDir, "kept-then-timed.json").apply { delete() }
        lyricsModel(FakePlayback(), keptOnDisk = LookupCache(disk, Dispatchers.Unconfined)).dismissLyrics()
        idle()
        // Kept with no timing, as from words that had none.
        prefs().edit().putString("saved_lines", """[{"text":"Two","title":"Hush","artist":"Band"}]""").commit()
        val model = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals(10_000L, model.uiState.savedLines.single().startMs)
    }

    /** A translator these services answer nothing to, so every translation fails. */
    private fun failingTranslator(name: String) =
        Translator(fake.client(), LookupCache(File(app.cacheDir, "$name.json").apply { delete() }, Dispatchers.Unconfined), Dispatchers.Unconfined)

    @Test
    fun aTranslationThatFailedIsAskedForAgainOnRetry() {
        val model = lyricsModel(FakePlayback(), translator = failingTranslator("retried-translation"))
        model.setTranslation(true)
        until("failed") { model.uiState.learning.translationFailed && !model.uiState.learning.translating }
        val asked = fake.requestedUrls.size
        model.retryTranslation()
        until("failed again") { model.uiState.learning.translationFailed && fake.requestedUrls.size > asked }
    }

    @Test
    fun aSongWithNoWordsFoundHasNothingTranslatedNotEvenItsName() {
        // Answered on the thread that asks, so a request made is counted before the test looks.
        val translator = Translator(fake.inlineClient(), LookupCache(File(app.cacheDir, "nothing-translated.json").apply { delete() }, Dispatchers.Unconfined), Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), answer = "[]", words = false, translator = translator)
        fake.requestedUrls.clear()
        model.setTranslation(true)
        idle()
        assertEquals(emptyList<String>(), fake.requestedUrls.toList())
        assertFalse(model.uiState.learning.translating)
    }

    @Test
    fun aWordLookedUpClosesWhenTheLanguageTranslatedIntoChanges() {
        val model = lyricsModel(FakePlayback(), translator = failingTranslator("word-then-language"))
        model.tutoring.lookUpWord(Word("One"), 0)
        assertEquals("One", model.uiState.word?.word?.text)
        model.setTranslateInto("es")
        assertNull(model.uiState.word)
    }

    private val japanese = timed.replace("One", "夜の歌").replace("Two", "君の声").replace("Three", "星の光")

    @Test
    fun japaneseWordsAreReadOnceRomajiIsTurnedOn() {
        // Not read at all, with readings switched off.
        prefs().edit().putBoolean("lyrics_readings", false).commit()
        val model = lyricsModel(FakePlayback(), answer = japanese)
        assertTrue(model.uiState.learning.lines.isEmpty())
        model.setRomanized(true)
        until("read") { model.uiState.learning.lines.isNotEmpty() }
    }

    @Test
    fun japaneseWordsAreReadOnceTheyShowInKana() {
        // Not read at all, with readings switched off.
        prefs().edit().putBoolean("lyrics_readings", false).commit()
        val model = lyricsModel(FakePlayback(), answer = japanese)
        assertTrue(model.uiState.learning.lines.isEmpty())
        model.setWordsAs(WordsAs.KANA)
        until("read") { model.uiState.learning.lines.isNotEmpty() }
    }

    @Test
    fun wordsLeftForTheNextSongTheAppPlaysAreKeptLikeWordsClosed() {
        val disk = File(app.cacheDir, "kept-moved-on.json").apply { delete() }
        val playback = FakePlayback()
        val model = lyricsModel(playback, keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        val next = MusicMetadata("Moon", "Luna")
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        until("the next song's words") { model.uiState.lyricsFor == next && !model.uiState.isLoadingLyrics }
        idle()
        // Another session whose services have nothing shows the words left.
        val second = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals("One\nTwo\nThree", second.uiState.lyrics)
    }

    @Test
    fun theWordsOfTwentySongsAreKeptTheOldestOneIncluded() = runBlocking {
        val disk = File(app.cacheDir, "kept-twenty.json").apply { delete() }
        val first = lyricsModel(FakePlayback(), keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        first.keep()
        first.dismissLyrics()
        idle()
        // Nineteen songs' words kept after this one's.
        val cache = LookupCache(disk, Dispatchers.Unconfined)
        val words = cache.entries().single().second
        (1..19).forEach { cache.keep("other $it", words) }
        val second = lyricsModel(FakePlayback(), answer = "[]", keptOnDisk = LookupCache(disk, Dispatchers.Unconfined))
        assertEquals("One\nTwo\nThree", second.uiState.lyrics)
    }

    @Test
    fun signingOutDuringAJapaneseReadingCheckCancelsItAndClosesTheUnfinishedSheet() {
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val backend = FakeSpotify()
        val client = backend.client().newBuilder().eventListener(object : EventListener() {
            override fun canceled(call: Call) {
                if (call.request().url.toString() == ChatGpt.RESPONSES_URL) cancelled.countDown()
            }
        }).build()
        val openAi = FakeOpenAi(System::currentTimeMillis).apply {
            reply = {
                check(release.await(10, TimeUnit.SECONDS)) { "The test did not release the reading check" }
                200 to FakeOpenAi.stream("[]")
            }
        }
        val account = account(openAi, accountFile(), signedIn = true, backend = backend, client = client)
        val tutor = ChatGptTutor(account, LookupCache(File(app.cacheDir, "reading-signout.json")))
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") {
                """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 明日を描こう"}]"""
            } else "")
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0)
        val playback = FakePlayback().apply { playing.value = following(playing = false) }
        val model = playingModel(playback, lyricsFinder = finder, chatGpt = account, tutor = tutor, lookAhead = false)
        until("read the account") { model.uiState.chatGpt.email != null }
        try {
            model.playerLyrics()
            model.setReadings(true)
            until("checking the Japanese reading") { openAi.asked.any { "check the readings" in it.getString("instructions") } }
            assertEquals(song, model.uiState.lyricsFor)

            // Dismissing the lyrics first would cancel the request on its own.
            model.signOutOfChatGpt()
            idle()
            assertNull(model.uiState.chatGpt.email)
            assertTrue("The reading check was still running after sign-out", cancelled.await(1, TimeUnit.SECONDS))
            assertNull(model.uiState.lyricsFor)
            assertTrue(model.uiState.learning.lines.isEmpty())
            assertTrue(model.uiState.learning.readings)
            assertEquals(song, model.uiState.player?.song)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun japaneseReadingsUseAnAccountThatLoadsDuringTheDictionaryWork() {
        val accountRead = HeldDispatcher()
        val dictionary = HeldDispatcher()
        val file = accountFile()
        val openAi = FakeOpenAi(System::currentTimeMillis).apply {
            reply = { 200 to FakeOpenAi.stream("""[{"line":1,"kanji":"明日","reading":"あす"}]""") }
        }
        account(openAi, file, signedIn = true)
        val restored = ChatGpt(fake.client(), file, app.packageName, accountRead)
        val tutor = ChatGptTutor(restored, LookupCache(File(app.cacheDir, "late-account.json"), Dispatchers.Unconfined))
        fake.handler = { request ->
            openAi.answer(request) ?: FakeSpotify.html(request, if (request.url.host == "lrclib.net") {
                """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 明日を描こう"}]"""
            } else "")
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0)
        val playback = FakePlayback().apply { playing.value = following(playing = false) }
        val model = playingModel(playback, lyricsFinder = finder, chatGpt = restored, tutor = tutor, systemDispatcher = dictionary, lookAhead = false)
        model.playerLyrics()
        model.setReadings(true)
        until("start the dictionary") { model.uiState.learning.script == Script.JAPANESE && dictionary.waiting > 0 }
        assertNull(model.uiState.chatGpt.email)
        runBlocking(Dispatchers.IO) { accountRead.release() }
        until("load the saved account") { model.uiState.chatGpt.email != null }
        until("apply the correction after loading the account") {
            dictionary.release()
            runBlocking(Dispatchers.IO) { accountRead.release() }
            model.uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.CHATGPT)
        }
    }

    @Test
    fun signingOutLeavesFinishedJapaneseWordsOpen() {
        val model = finishedJapaneseSheet()
        val lines = model.uiState.learning.lines
        model.signOutOfChatGpt()
        idle()
        assertNull(model.uiState.chatGpt.email)
        assertEquals(song, model.uiState.lyricsFor)
        assertEquals(lines, model.uiState.learning.lines)
    }

    private fun finishedJapaneseSheet(openAi: FakeOpenAi = FakeOpenAi(System::currentTimeMillis)): MainViewModel {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val kept = SavedLinesStore(prefs())
        kept.addAll(listOf(SavedLine("明日を描こう", title = song.title, artist = song.artist)))
        openAi.reply = { 200 to FakeOpenAi.stream("""[{"line":1,"kanji":"明日","reading":"あす"}]""") }
        val account = account(openAi, accountFile(), signedIn = true)
        fake.handler = { request ->
            openAi.answer(request) ?: FakeSpotify.html(request, if (request.url.host == "lrclib.net") {
                """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:03.00] 明日を描こう"}]"""
            } else "")
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0)
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = "com.spotify")
            playing.value = following(playing = false)
        }
        val tutor = ChatGptTutor(account, LookupCache(File(app.cacheDir, "kept-chatgpt.json").apply { delete() }, Dispatchers.Unconfined))
        val model = model(playback = playback, lyricsFinder = finder, chatGpt = account, tutor = tutor, lookAhead = false)
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        until("read the account") { model.uiState.chatGpt.email != null }
        model.peekPlayingNow()
        idle()
        model.playerLyrics()
        val correction = Ruby("明日", "あす", Reader.CHATGPT)
        until("show ChatGPT's correction") { model.uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == correction }
        until("the practice card has ChatGPT's correction") { kept.load().single().ruby?.firstOrNull() == correction }
        // The card can reach storage before the job that updated it has finished. Closing during
        // that job deliberately discards an unfinished sheet.
        until("the finished sheet can be kept") { model.wordsReadyToKeep() }
        return model
    }

    @Test
    fun aFinishedJapaneseSheetKeepsChatGptsReadingAfterSignOut() {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val model = finishedJapaneseSheet(openAi)
        val correction = model.uiState.learning.lines.single().parts.first()
        val asked = lrclibAsked()
        model.dismissLyrics()
        model.signOutOfChatGpt()
        model.playerLyrics()
        idle()
        assertEquals(correction, model.uiState.learning.lines.single().parts.first())
        assertEquals(asked, lrclibAsked())
        assertEquals(1, openAi.asked.size)
    }

    @Test
    fun aReportOwedAtStartupGoesWithItsOriginalIdAndPayload() {
        val auto = AutoReports(prefs())
        auto.allowed = true
        val report = Report("1", song, problem = SongProblem.NO_TIMING, id = "original").json()
        auto.owe(song, SongProblem.NO_TIMING, report)
        fake.handler = { request -> FakeSpotify.html(request, "", code = 204) }
        model(reports = ReportSender(fake.client(), "2", Dispatchers.Unconfined))
        until("the report went") { auto.reported(song, SongProblem.NO_TIMING) }
        assertEquals(listOf(report), fake.requestBodies)
    }

    @Test
    fun wordsNoServiceHasOfferToReportAndAreReportedOnceTheUserAllows() {
        val sender = ReportSender(fake.client(), "9.9.9", Dispatchers.Unconfined)
        val model = lyricsModel(FakePlayback(), answer = "[]", reports = sender, words = false)
        assertEquals("", model.uiState.lyrics)
        assertFalse(model.uiState.lyricsFailed)
        assertTrue(model.uiState.reportOffer)
        assertTrue(fake.requestedUrls.none { it.startsWith(ReportSender.URL) })
        model.allowAutoReports(true)
        assertFalse(model.uiState.reportOffer)
        assertTrue(model.uiState.autoReports == true)
        until("reported") { fake.requestedUrls.any { it.startsWith(ReportSender.URL) } }
        until("remembered") { AutoReports(prefs()).reported(song, SongProblem.NO_LYRICS) }
        // Reported once: finding the same again sends nothing more.
        model.dismissLyrics()
        val sent = fake.requestedUrls.count { it.startsWith(ReportSender.URL) }
        model.playerLyrics()
        until("looked again") { model.uiState.lyricsFor != null && !model.uiState.isLoadingLyrics }
        idle()
        assertEquals(sent, fake.requestedUrls.count { it.startsWith(ReportSender.URL) })
    }

    @Test
    fun wordsNoServiceHasAreNotOfferedAgainOnceTheUserRefused() {
        val model = lyricsModel(FakePlayback(), answer = "[]", reports = ReportSender(fake.client(), "9.9.9", Dispatchers.Unconfined), words = false)
        assertTrue(model.uiState.reportOffer)
        model.allowAutoReports(false)
        assertFalse(model.uiState.reportOffer)
        model.dismissLyrics()
        model.playerLyrics()
        until("looked again") { model.uiState.lyricsFor != null && !model.uiState.isLoadingLyrics }
        assertFalse(model.uiState.reportOffer)
        assertTrue(fake.requestedUrls.none { it.startsWith(ReportSender.URL) })
    }

    @Test
    fun wordsThatCantBeLookedUpSayItAndRetryAsksAgain() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, answer = null, words = false)
        assertTrue(model.uiState.lyricsFailed)
        assertEquals("", model.uiState.lyrics)
        fake.handler = { request -> if (request.url.host == "lrclib.net") FakeSpotify.html(request, timed) else FakeSpotify.html(request, "") }
        model.showLyrics()
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        assertFalse(model.uiState.lyricsFailed)
    }

    @Test
    fun aReportIsSentWithTheCommentAndSaysHowItWent() {
        val model = lyricsModel(FakePlayback(), reports = ReportSender(fake.client(), "9.9.9", Dispatchers.Unconfined))
        model.sendReport("Out of time")
        until("sent") { model.uiState.report == ReportStatus.SENT }
        assertTrue(fake.requestedUrls.any { it.startsWith(ReportSender.URL) })
        model.closeReport()
        assertNull(model.uiState.report)
        val none = model()
        none.sendReport("Nothing to send with")
        assertNull(none.uiState.report)
    }

    /** Hears one thing after another, then nothing. */
    private class ScriptedEars(vararg heard: Heard) : SongHearing {
        val queue = ArrayDeque(heard.toList())
        var asked = 0
        override suspend fun listen(): Heard {
            asked++
            return queue.removeFirstOrNull() ?: Heard.Nothing
        }
    }

    private fun heardNow(of: MusicMetadata = song, at: Long = 12_000, match: String? = "m1", appleMusicId: String? = null) =
        Heard.Song(of, appleMusicId, offsetMs = at, startedAtMs = android.os.SystemClock.elapsedRealtime(), matchId = match)

    @Test
    fun closingTheWordsReportsTheGapWithTheLogFromWhenItMoved() {
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val sender = ReportSender(fake.client(), "9.9.9", Dispatchers.Unconfined)
        val model = model(lyricsFinder = finder, listener = ScriptedEars(heardNow()), reports = sender)
        model.allowAutoReports(true)
        model.listen(lyrics = true)
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        model.nudgeSync(500)
        val kept = AutoReports(prefs()).owed().single()
        assertEquals(-500L, ShazamGapStore(prefs()).load(60_000, "m1"))
        TimingLog.note("after moving the gap")
        model.dismissLyrics()
        until("sent the gap") { ReportSender.URL in fake.requestedUrls }
        val sent = JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals(kept.id, sent.getString("id"))
        assertEquals(SongProblem.TIMED_BY_HAND.key, sent.getString("problem"))
        assertEquals(JSONObject(kept.json).getJSONObject("song").getString("log"), sent.getJSONObject("song").getString("log"))
    }

    @Test
    fun aListenThatHearsNothingLeavesWhereTheSongBeforeWasHeardOutOfTheWordsPutInTimeByHand() {
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = model(lyricsFinder = finder, listener = ScriptedEars(heardNow(), Heard.Nothing))
        model.listen(lyrics = true)
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        model.dismissLyrics()
        // Listened to again, nothing is heard.
        model.listen()
        until("listened") { !model.uiState.listening }
        // The song's words opened from its card, with nothing to say where it is.
        model.chooseSong(song)
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        model.showLyrics()
        until("found the words again") { model.uiState.lyrics.isNotEmpty() }
        val before = model.uiState.lyricLines.map { it.timeMs }
        // Put later by hand, the lines move, rather than Shazam's place in what was heard before.
        model.nudgeSync(500)
        assertNotEquals(before, model.uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun keptWordsTimedForAnotherReleaseThanTheOneOpenedAreStillOfferedToPutInTimeByHand() {
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        // A release longer than the minute the words are timed for, opened from its card, with nothing heard and no app to follow.
        val longer = song.copy(lengthMs = 200_000)
        val model = model(lyricsFinder = finder)
        model.chooseSong(longer)
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        model.showLyrics()
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        assertTrue(model.uiState.lyricsOffTake)
        model.dismissLyrics()
        // Opened again, its words come back as they were kept, and so does the offer.
        model.showLyrics()
        until("the kept words") { model.uiState.lyrics.isNotEmpty() }
        assertTrue(model.uiState.lyricsOffTake)
    }

    @Test
    fun wordsListenedAlongToFollowTheSongHeardItsSilenceItsSkipsAndTheNextSong() {
        val ears = ScriptedEars(heardNow())
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = null, listener = ears)
        // No app says what plays, so only the microphone does.
        playback.onThePhone = null
        model.listenAlong()
        // A second ask while it listens does nothing more.
        model.listenAlong()
        assertTrue(model.uiState.listeningAlong)
        idle()
        assertEquals(1, ears.asked)
        val first = checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }
        assertNull(first.app)
        assertTrue(first.clock.playing)
        assertTrue(first.clock.positionAt(android.os.SystemClock.elapsedRealtime()) >= 12_000)
        // Heard nothing: the music most likely stopped, so the words stop where they are.
        pass(8_500)
        assertEquals(2, ears.asked)
        assertFalse(checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }.clock.playing)
        // Heard again, far from where the words are, it's where the song is now.
        ears.queue.add(heardNow(at = 50_000))
        pass(8_500)
        assertTrue(checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }.clock.playing)
        assertTrue(checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }.clock.positionAt(android.os.SystemClock.elapsedRealtime()) >= 50_000)
        // Heard a moment off, nothing moves.
        val placed = checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }.clock
        ears.queue.add(heardNow(at = 50_000 + 8_500 + 700))
        pass(8_500)
        assertEquals(placed, checkNotNull(model.uiState.following) { "Expected model.uiState.following to be non-null" }.clock)
        // The next song takes over the words, and joins Recent.
        val next = MusicMetadata("Moon", "Luna")
        ears.queue.add(heardNow(of = next, at = 1_000, match = "m2", appleMusicId = "1234"))
        pass(8_500)
        repeat(6) { if (model.uiState.lyricsFor != next) pass(2_000) }
        assertEquals("asked ${ears.asked}, left ${ears.queue.size}, ${model.uiState.error}, history ${model.uiState.history.map { it.metadata.title }}, loading ${model.uiState.isLoadingLyrics}, following ${model.uiState.following}", next, model.uiState.lyricsFor)
        assertEquals(next, model.uiState.history.first().metadata)
        // The network failing is tried again, the microphone going is the end of it.
        val asked = ears.asked
        ears.queue.add(Heard.Failed(AppError.NETWORK))
        pass(8_500)
        pass(16_000)
        assertTrue(ears.asked > asked + 1)
        assertTrue(model.uiState.listeningAlong)
        ears.queue.add(Heard.Failed(AppError.MICROPHONE))
        pass(8_500)
        assertEquals(AppError.MICROPHONE, model.uiState.error)
        assertFalse(model.uiState.canRetry)
        assertFalse(model.uiState.listeningAlong)
    }

    @Test
    fun theNextSongHeardFirstBackInSightIsListenedAlongToOnceAndStopsWhenOutOfSightAgain() {
        val next = MusicMetadata("Moon", "Luna")
        val ears = ScriptedEars(heardNow())
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = null, listener = ears)
        playback.onThePhone = null
        model.listenAlong()
        idle()
        assertEquals(1, ears.asked)
        // Out of sight, the song changes; back in sight, the first thing heard is the next song, which takes over the words.
        model.pauseListeningAlong()
        ears.queue.add(heardNow(of = next, at = 1_000, match = "m2"))
        model.resumeListeningAlong()
        repeat(6) { if (model.uiState.lyricsFor != next) pass(2_000) }
        assertEquals(next, model.uiState.lyricsFor)
        // One hearing a round, from one listen along.
        val asked = ears.asked
        repeat(3) { ears.queue.add(heardNow(of = next, at = 20_000L + it * 8_000, match = "m2")) }
        pass(3 * 8_000L + 500)
        assertEquals(asked + 3, ears.asked)
        // Out of sight again, nothing more is heard.
        model.pauseListeningAlong()
        val paused = ears.asked
        pass(30_000)
        assertEquals(paused, ears.asked)
    }

    @Test
    fun theNextSongTakenOverBackInSightIsWatchedOnceAndNotOutOfSight() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.pauseFollowingNext()
        idle()
        val watchers = playback.playing.subscriptionCount.value
        // Out of sight, the app goes on to the next song; back in sight, it takes over the words.
        val calm = MusicMetadata("Calm", "Band")
        playback.playing.value = null
        playback.onThePhone = Heard.Song(calm, null, app = "com.spotify")
        idle()
        assertEquals(song, model.uiState.lyricsFor)
        model.resumeFollowingNext()
        until("the next song's words") { model.uiState.lyricsFor == calm }
        // Out of sight again, nothing's left watching for the next one, so a third song leaves the words.
        model.pauseFollowingNext()
        idle()
        assertEquals("watchers out of sight", watchers, playback.playing.subscriptionCount.value)
        playback.onThePhone = Heard.Song(MusicMetadata("Third", "Band"), null, app = "com.spotify")
        pass(2_000)
        assertEquals(calm, model.uiState.lyricsFor)
    }

    /**
     * A public upload played with its title alone and no artist, which names no song, as YouTube Music played one (Issue #1353);
     * here in the app the other tests play in.
     */
    private val upload = Unnamed("com.spotify", "Spotify", "Tum Hi Ho (Aashiqui 2) Full HD Video Song | Arijit Singh | AdityaRoy Kapur,Shraddha Kapoor RE-UPLOAD", said = false)

    @Test
    fun theWordsOfASongPlayedGoOnceItsAppGoesOnToWhatNamesNoSong() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        // The app goes on to what names no song, on its own clock: the song before isn't played there any more.
        playback.onThePhone = null
        playback.unnamed.value = upload
        pass(5_000)
        assertNull("the words of the song before stayed", model.uiState.lyricsFor)
        assertTrue(model.uiState.lyrics.isEmpty())
        // Its player shows it as it names it, with no words, and so does the bar.
        assertEquals(upload.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
        assertTrue(model.uiState.player?.lines.orEmpty().isEmpty())
        assertNull(model.uiState.playingNow)
        assertEquals(upload, model.uiState.playingUnnamed?.playing)
    }

    @Test
    fun theWordsOpenedWithNoPlayerUnderThemGoToOneOnWhatNamesNoSong() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.closePlayer()
        idle()
        assertEquals(song, model.uiState.lyricsFor)
        playback.onThePhone = null
        playback.unnamed.value = upload
        pass(5_000)
        assertNull(model.uiState.lyricsFor)
        assertEquals(upload.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    @Test
    fun aMomentWithNothingNamedBetweenTwoSongsLeavesTheWordsToTheNextOne() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        val next = MusicMetadata("Moon", "Luna")
        // Going on, the app says nothing at all for a moment, then the next song's title alone, then who sings it.
        playback.onThePhone = null
        playback.unnamed.value = Unnamed("com.spotify", "Spotify", null)
        pass(1_000)
        playback.unnamed.value = Unnamed("com.spotify", "Spotify", "Moon")
        pass(1_000)
        assertEquals(song, model.uiState.lyricsFor)
        // Then it names the next song, as the other tests have an app go on to one.
        playback.unnamed.value = null
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = "com.spotify")
        until("the next song's words") { model.uiState.lyricsFor == next }
        pass(5_000)
        assertEquals(next, model.uiState.lyricsFor)
    }

    @Test
    fun theWordsOfARadiosSongStayAsItSaysTheSongLongerEachMinuteThenGoOnToTheNextSong() =
        radioWords(364_000, 540_000)

    @Test
    fun aRadioStreamNamedWithoutAPositionStillHasNoSongClock() {
        val playback = FakePlayback()
        val ears = ScriptedEars(Heard.Song(song, null))
        val radio = following(app = station.app, seek = false)
        val model = lyricsModel(playback, app = radio, listener = ears, answer = "[]", words = false)
        model.listenAlong()
        idle()
        assertEquals(1, ears.asked)
        assertTrue(model.uiState.following?.timingKnown == false)
        model.stopListeningAlong()
        // Another player may give a position even when no lyrics were found.
        playback.playing.value = following()
        idle()
        assertTrue(model.uiState.following?.timingKnown == true)
        assertEquals(playback.playing.value?.clock, model.uiState.following?.clock)
    }

    @Test
    fun aRadioStreamUsesTheHearingThatNamedTheSongWhileTheNextListenIsPending() {
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = station.app)
            playing.value = following(app = station.app, seek = false).copy(
                clock = PlaybackClock(47_000, SystemClock.elapsedRealtime()), durationMs = 60_000
            )
        }
        val heard = heardNow()
        val answers = ArrayDeque(listOf(heard))
        val listener = PlayingFirst(playback, SongHearing { answers.removeFirstOrNull() ?: awaitCancellation() })
        val model = model(playback = playback, lyricsFinder = finder, listener = listener)
        model.listen(lyrics = true)
        until("following the named song") { model.uiState.following?.appPackage == station.app }
        assertTrue(model.uiState.following?.timingKnown == true)
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(checkNotNull(heard.startedAtMs)))
    }

    @Test
    fun aRadioStreamDoesNotTeachAGapToAnotherPlayerOfTheSameSong() {
        val playback = FakePlayback()
        val now = SystemClock.elapsedRealtime()
        val radio = following(app = station.app, seek = false).copy(clock = PlaybackClock(14_000, now), durationMs = 60_000)
        val model = lyricsModel(playback, app = radio, listener = SongHearing { heardNow(at = 12_000 + SystemClock.elapsedRealtime() - now) })
        model.listenAlong()
        pass(3 * MainViewModel.LISTEN_ALONG_PAUSE_MS)
        model.stopListeningAlong()
        assertNull(ShazamGapStore(prefs()).load(60_000, "m1"))
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(now))
    }

    private fun radioStream() = following(app = station.app, seek = false, skipNext = true).copy(
        clock = PlaybackClock(364_000, SystemClock.elapsedRealtime()), durationMs = 540_000, session = 41
    )

    @Test
    fun onlyTheSongsOwnLengthCanKeepALongerTakesEndingOutOfARadioEdit() {
        val edit = song.copy(lengthMs = 18_000)
        val lines = listOf(LyricLine(0, "One"), LyricLine(10_000, "Two"), LyricLine(20_000, "Three"))
        LyricsSyncStore(prefs()).save(edit, lines, listOf(SyncPoint(10_000, 5_000)))
        fun times(metadata: MusicMetadata, app: Following): List<Long> {
            val model = lyricsModel(FakePlayback(), song = metadata, app = app)
            until("following the player") { model.uiState.following != null }
            return model.uiState.lyricLines.drop(1).map { it.timeMs }
        }
        // The second line was heard five seconds early. The last one is beyond the end of the edit.
        assertEquals(listOf(5_000L, 20_000L), times(edit, following()))
        assertEquals(listOf(5_000L, 20_000L), times(edit, radioStream()))
        // If the 18 seconds came from VRadio itself, they say nothing about where the song ends.
        val stream = radioStream().copy(clock = PlaybackClock(12_000, SystemClock.elapsedRealtime()), durationMs = 18_000)
        assertEquals(listOf(5_000L, 15_000L), times(edit.copy(playedBy = station.app), stream))
    }

    @Test
    fun aRadioStreamStartsOverInANewSessionEvenWhenTheSongAndDurationMatch() {
        val playback = FakePlayback()
        val radio = radioStream().copy(clock = PlaybackClock(87_000, SystemClock.elapsedRealtime()), recording = "same")
        val ears = ScriptedEars(heardNow())
        val model = lyricsModel(playback, app = radio, listener = ears)
        model.listenAlong()
        idle()
        model.stopListeningAlong()
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(radio.clock.atMs))
        playback.playing.value = null
        idle()
        assertFalse(checkNotNull(model.uiState.following).clock.playing)
        val start = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(0, start), session = 42)
        idle()
        val waiting = checkNotNull(model.uiState.following)
        assertFalse(waiting.timingKnown)
        assertTrue(waiting.canSkipNext)
        ears.queue.add(heardNow(at = 3_000).copy(startedAtMs = start))
        model.listenAlong()
        idle()
        assertEquals(3_000L, model.uiState.following?.clock?.positionAt(start))
        assertTrue(checkNotNull(model.uiState.following).timingKnown)
    }

    @Test
    fun aRadioStreamNeedsAPlaceEvenWithSavedTimingAndAVideoTitle() {
        val lines = listOf(LyricLine(0, "One"), LyricLine(10_000, "Two"), LyricLine(20_000, "Three"))
        val store = LyricsSyncStore(prefs())
        val saved = listOf(SyncPoint(10_000, 11_000))
        store.save(song, lines, saved, byHand = true)
        val model = lyricsModel(FakePlayback(), app = radioStream().copy(video = true))
        assertTrue(model.uiState.lyricsSynced)
        assertFalse(checkNotNull(model.uiState.following).timingKnown)
        val tap = SystemClock.elapsedRealtime()
        model.syncLine(1)
        assertEquals(11_000L, model.uiState.following?.clock?.positionAt(tap))
        assertEquals(saved, store.load(song, lines))
    }

    @Test
    fun aRadioStreamRestartsInTheSameSessionWithTheSameRecording() {
        val playback = FakePlayback()
        val radio = radioStream().copy(recording = "same")
        val ears = ScriptedEars(heardNow())
        val model = lyricsModel(playback, app = radio, listener = ears)
        model.listenAlong()
        idle()
        model.stopListeningAlong()
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(radio.clock.atMs))
        pass(1_000)
        val restart = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(0, restart))
        idle()
        val waiting = checkNotNull(model.uiState.following)
        assertEquals(0L, waiting.clock.positionAt(restart))
        assertFalse(waiting.timingKnown)
        assertTrue(waiting.canSkipNext)
        // The result places the song at the restart, even if a frame passes before it arrives.
        pass(15)
        ears.queue.add(heardNow(at = 3_000).copy(startedAtMs = restart))
        model.listenAlong()
        idle()
        assertEquals(3_000L, model.uiState.following?.clock?.positionAt(restart))
        assertEquals(3_015L, model.uiState.following?.clock?.positionAt(restart + 15))
        assertTrue(checkNotNull(model.uiState.following).timingKnown)
        // A jump to just past the start window, or within the stale-clock tolerance, is not a restart.
        pass(5_000)
        val lateStart = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(MainViewModel.SURE_START_MS + 1, lateStart))
        idle()
        assertTrue(checkNotNull(model.uiState.following).timingKnown)
        val steadyStart = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(500, steadyStart))
        idle()
        pass(STALE_CLOCK_MS)
        val withinTolerance = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(500, withinTolerance))
        idle()
        assertTrue(checkNotNull(model.uiState.following).timingKnown)
        // Exactly at SURE_START_MS with a drop beyond STALE_CLOCK_MS is a restart, even with no player open underneath.
        model.closePlayer()
        pass(STALE_CLOCK_MS + MainViewModel.SURE_START_MS - 499)
        val exactRestart = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(MainViewModel.SURE_START_MS, exactRestart))
        idle()
        assertFalse(checkNotNull(model.uiState.following).timingKnown)
    }

    @Test
    fun aRadioStreamLeadCarriesAcrossPlayerAndWordsUntilRestartOrAnotherSong() {
        val playback = FakePlayback()
        val radio = radioStream().copy(canSeek = true, recording = "same")
        val ears = ScriptedEars(heardNow())
        val model = lyricsModel(playback, app = radio, listener = ears)
        model.listenAlong()
        idle()
        model.stopListeningAlong()
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(radio.clock.atMs))
        // Moving down to the player and back up to the words keeps the stream offset without listening again.
        model.lyricsToPlayer()
        idle()
        assertEquals(12_000L, model.uiState.player?.following?.clock?.positionAt(radio.clock.atMs))
        model.playerLyrics()
        idle()
        assertTrue(checkNotNull(model.uiState.following).timingKnown)
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(radio.clock.atMs))
        // Moving to the player again, a stream restart there clears the offset.
        model.lyricsToPlayer()
        idle()
        pass(1_000)
        val restart = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = PlaybackClock(0, restart))
        idle()
        assertEquals(0L, model.uiState.player?.following?.clock?.positionAt(restart))
        model.playerSeek(10_000)
        assertEquals(listOf(10_000L), playback.seeks)
        model.playerLyrics()
        idle()
        assertFalse(checkNotNull(model.uiState.following).timingKnown)
        // A different song on the same session and recording does not inherit the old offset.
        ears.queue.add(heardNow(at = 5_000))
        model.listenAlong()
        idle()
        model.stopListeningAlong()
        model.lyricsToPlayer()
        idle()
        playback.playing.value = null
        val other = MusicMetadata("Other Song", "Fake Artist", lengthMs = 200_000)
        playback.onThePhone = Heard.Song(other, null, app = station.app)
        idle()
        playback.playing.value = radio.copy(clock = PlaybackClock(100_000, restart))
        idle()
        assertEquals(100_000L, model.uiState.player?.following?.clock?.positionAt(restart))
    }

    @Test
    fun aRadioStreamPausedWhenListenStartsUsesTheCurrentClockWhenTheAnswerArrives() {
        val playback = FakePlayback()
        val pausedAt = SystemClock.elapsedRealtime()
        val paused = radioStream().copy(clock = PlaybackClock(372_000, pausedAt, playing = false))
        val answer = CompletableDeferred<Heard>()
        val model = lyricsModel(playback, app = paused, listener = SongHearing { answer.await() })
        model.listenAlong()
        idle()
        pass(3_000)
        // Still paused: the hearing is anchored at the pause time.
        answer.complete(Heard.Song(song, null, offsetMs = 17_000, startedAtMs = pausedAt - 3_000))
        idle()
        val stopped = checkNotNull(model.uiState.following)
        assertFalse(stopped.clock.playing)
        assertEquals(20_000L, stopped.clock.positionAt(SystemClock.elapsedRealtime()))
        model.stopListeningAlong()
        // Starting while paused and resuming before the answer arrives anchors to the resumed clock.
        val playback2 = FakePlayback()
        val answer2 = CompletableDeferred<Heard>()
        val paused2 = radioStream().copy(clock = PlaybackClock(372_000, SystemClock.elapsedRealtime(), playing = false))
        val model2 = lyricsModel(playback2, app = paused2, listener = SongHearing { answer2.await() })
        model2.listenAlong()
        idle()
        pass(3_000)
        val resumed = SystemClock.elapsedRealtime()
        playback2.playing.value = paused2.copy(clock = PlaybackClock(372_000, resumed, playing = true))
        idle()
        answer2.complete(Heard.Song(song, null, offsetMs = 20_000, startedAtMs = resumed))
        idle()
        assertEquals(21_000L, model2.uiState.following?.clock?.positionAt(resumed + 1_000))
    }

    @Test
    fun aRadioStreamResumesBeforeTheAnswerArrives() = answerAfterPause(resumeFirst = true)

    @Test
    fun aRadioStreamStopsWhereItPausedWhileTheAnswerWasOnItsWay() = answerAfterPause(resumeFirst = false)

    private fun answerAfterPause(resumeFirst: Boolean) {
        val playback = FakePlayback()
        val answer = CompletableDeferred<Heard>()
        val radio = radioStream()
        val model = lyricsModel(playback, app = radio, listener = SongHearing { answer.await() })
        model.listenAlong()
        idle()
        val heard = heardNow()
        pass(8_000)
        val pause = SystemClock.elapsedRealtime()
        val paused = PlaybackClock(radio.clock.positionAt(pause), pause, playing = false)
        playback.playing.value = radio.copy(clock = paused)
        pass(3_000)
        val resumed = SystemClock.elapsedRealtime()
        fun resume() {
            playback.playing.value = radio.copy(clock = paused.copy(atMs = resumed, playing = true))
            idle()
        }
        if (resumeFirst) resume()
        answer.complete(heard)
        idle()
        val placed = checkNotNull(model.uiState.following)
        assertEquals(resumeFirst, placed.clock.playing)
        assertEquals(20_000L, placed.clock.positionAt(resumed))
        if (!resumeFirst) resume()
        assertEquals(21_000L, model.uiState.following?.clock?.positionAt(resumed + 1_000))
    }

    @Test
    fun aRadioStreamWaitsForASecondHearingBeforeJumpingToAnotherChorus() {
        val radio = radioStream()
        val answers = ArrayDeque(listOf(52_000L, 140_000L, 148_000L))
        val model = lyricsModel(FakePlayback(), app = radio, listener = SongHearing { heardNow(at = answers.removeFirst()) })
        model.listenAlong()
        idle()
        fun position() = model.uiState.following?.clock?.positionAt(SystemClock.elapsedRealtime())
        assertEquals(52_000L, position())
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals(60_000L, position())
        pass(MainViewModel.LISTEN_ALONG_PAUSE_MS)
        assertEquals(148_000L, position())
        model.stopListeningAlong()
    }

    @Test
    fun aRadioStreamCanBePlacedByTappingALineBeforeAnythingIsHeard() {
        val playback = FakePlayback()
        val radio = radioStream()
        val named = song.copy(recordingId = "com.ilv.vradio:duration:540000")
        val model = lyricsModel(playback, app = radio.copy(recording = named.recordingId), song = named)
        val tap = SystemClock.elapsedRealtime()
        model.syncLine(1)
        val placed = checkNotNull(model.uiState.following)
        assertTrue(placed.timingKnown)
        assertEquals(10_000L, placed.clock.positionAt(tap))
        assertEquals(12_000L, placed.clock.positionAt(tap + 2_000))
        assertTrue(placed.canSkipNext)
        assertNull(LeadStore(prefs()).load(named))
        assertTrue(LyricsSyncStore(prefs()).load(named, model.uiState.lyricLines).isEmpty())
        playback.playing.value = radio.copy(clock = PlaybackClock(radio.clock.positionAt(tap) + 6_000, tap + 6_000, playing = false))
        idle()
        assertEquals(16_000L, model.uiState.following?.clock?.positionMs)
        model.syncLine(2)
        assertTrue(model.uiState.lyricsSynced)
        assertEquals(16_000L, model.uiState.lyricLines[2].timeMs)
    }

    @Test
    fun aTapThatPlacesTheWordsAlsoPlacesThePlayerForThisStreamOnly() {
        val playback = FakePlayback()
        val radio = radioStream().copy(recording = "same")
        val model = lyricsModel(playback, app = radio)
        val tap = SystemClock.elapsedRealtime()
        model.syncLine(1)
        model.lyricsToPlayer()
        idle()
        val player = checkNotNull(model.uiState.player?.following)
        assertEquals(10_000L, player.clock.positionAt(tap))
        assertEquals(12_000L, player.clock.positionAt(tap + 2_000))
        model.playerLyrics()
        idle()
        val words = checkNotNull(model.uiState.following)
        assertTrue(words.timingKnown)
        assertEquals(10_000L, words.clock.positionAt(tap))
        playback.playing.value = radio.copy(session = 42)
        idle()
        assertFalse(checkNotNull(model.uiState.following).timingKnown)
    }

    @Test
    fun aRadioStreamCannotReuseALeadFromTheSameSongOnAnotherDay() {
        val recording = "com.ilv.vradio:duration:180000"
        val named = song.copy(recordingId = recording, lengthMs = 180_000)
        LeadStore(prefs()).save(named, 40_000)
        val playback = FakePlayback()
        val radio = following(app = station.app, seek = false, skipNext = true).copy(
            clock = PlaybackClock(87_000, SystemClock.elapsedRealtime()), durationMs = 180_000, recording = recording
        )
        val ears = ScriptedEars(heardNow().copy(startedAtMs = radio.clock.atMs))
        val model = lyricsModel(playback, app = radio, listener = ears, song = named)
        val waiting = checkNotNull(model.uiState.following)
        assertFalse(waiting.timingKnown)
        assertTrue(waiting.canSkipNext)
        playback.playing.value = null
        idle()
        assertNull(model.uiState.following)
        playback.playing.value = radio
        idle()
        model.listenAlong()
        idle()
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(radio.clock.atMs))
        assertTrue(model.uiState.following?.timingKnown == true)
        model.stopListeningAlong()
        playback.playing.value = radio.copy(clock = radio.clock.copy(playing = false))
        pass(5_000)
        assertEquals(12_000L, model.uiState.following?.clock?.positionAt(SystemClock.elapsedRealtime()))
        val resumed = SystemClock.elapsedRealtime()
        playback.playing.value = radio.copy(clock = radio.clock.copy(atMs = resumed))
        pass(1_000)
        assertEquals(13_000L, model.uiState.following?.clock?.positionAt(resumed + 1_000))
        // A music player with the same display name and no seek button really is 32 seconds into the song.
        playback.playing.value = radio.copy(appPackage = "org.example.player", app = "VRadio",
            clock = PlaybackClock(32_000, SystemClock.elapsedRealtime()), durationMs = 60_000, recording = null)
        idle()
        assertEquals(playback.playing.value?.clock, model.uiState.following?.clock)
        assertTrue(model.uiState.following?.timingKnown == true)
    }

    @Test
    fun aRadioStreamAsLongAsTheWordsStaysWithTheSingingForBothSongs() =
        radioWords(64_000, 240_000)

    @Test
    fun aRadioStreamKeepsTheRecognizedLengthInTheWordsAndPlayer() =
        radioWords(364_000, 540_000, recognize = true)

    private fun radioWords(start: Long, length: Long, recognize: Boolean = false) {
        // As VRadio played a station on a TV (Issue #1581), through Android's sessions as Crosstune reads them: no ID, and as the
        // song's length, how long its stream has played and up to 3 minutes more, longer each minute it plays on.
        val restoreAccess = grantNotificationAccess(app)
        shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(true)
        val sessions = shadowOf(app.getSystemService(MediaSessionManager::class.java))
        val receiver = MediaSession(app, "com.ilv.vradio")
        val radio = MediaController(app, receiver.sessionToken)
        shadowOf(radio).setPackageName("com.ilv.vradio")
        var started = SystemClock.elapsedRealtime()
        fun says(title: String, lengthMs: Long, position: Long, at: Long = started) {
            // The length and where it is together, as a TV showed: where it is is there by the time the length is told of.
            val metadata = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Fake Artist").putString(MediaMetadata.METADATA_KEY_ALBUM, "VRadio")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs).build()
            val state = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, position, 1f, at).setActions(2_355).build()
            shadowOf(radio).setPlaybackState(state)
            shadowOf(radio).callbacks.toList().forEach { it.onPlaybackStateChanged(state) }
            shadowOf(radio).setMetadata(metadata)
            shadowOf(radio).callbacks.toList().forEach { it.onMetadataChanged(metadata) }
            idle()
        }
        says("Fake Song", length, start)
        sessions.addController(radio)
        val media = MediaSessionPlayback(app)
        val phone = FakePlayback().apply { access = true }
        val playback = object : PlaybackSource by phone {
            override fun nowPlaying() = media.nowPlaying()
            override fun nowPlayingUpdates() = media.nowPlayingUpdates()
            override fun follow(song: MusicMetadata, app: String?, session: Int?) = media.follow(song, app, session)
            override fun recording(song: MusicMetadata) = media.recording(song)
        }
        fake.handler = { request ->
            val other = "Other" in request.url.toString()
            if (request.url.host != "lrclib.net") FakeSpotify.html(request, "")
            else if (recognize) FakeSpotify.html(request, """[
                {"trackName":"Fake Song","artistName":"Fake Artist","duration":540,"syncedLyrics":"[00:00.00] Long take"},
                {"trackName":"Fake Song","artistName":"Fake Artist","duration":240,"syncedLyrics":"[00:00.00] Short take"}
            ]""")
            else FakeSpotify.html(request, """[{"trackName":"${if (other) "Other Song" else "Fake Song"}","artistName":"Fake Artist","duration":240,"syncedLyrics":"[00:00.00] ${if (other) "Later" else "One"}\n[00:10.00] Two\n[00:20.00] Three"}]""")
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val ears = SongHearing {
            val named = checkNotNull(media.nowPlaying()).metadata
            Heard.Song(MusicMetadata(named.title, named.artist, lengthMs = 240_000), null, 0, started, matchId = "m1")
        }
        val model = model(playback = playback, lyricsFinder = finder, listener = ears, mayCalibrate = { true })
        fun place(elapsed: Long): Long? = model.uiState.following?.takeIf { it.timingKnown }?.clock?.positionAt(started + elapsed)
        fun line(): Int? = place(12_000)?.let { SyncedLyrics.indexAt(model.uiState.lyricLines, it, byEar = false) }
        val watching = model.viewModelScope.launch { model.watchPlayingNow() }
        try {
            until("the radio's song is offered") { model.uiState.playingNow != null }
            if (recognize) {
                model.listen(lyrics = true)
                until("found the recognized song's words") { model.uiState.lyrics.isNotEmpty() && model.uiState.following != null }
                assertEquals("Short take", model.uiState.lyrics)
                assertEquals(240_000L, model.uiState.lyricsFor?.lengthMs)
                assertEquals(240_000L, model.uiState.following?.durationMs)
                assertEquals(12_000L, place(12_000))
                model.seekLyrics(30_000)
                assertEquals(listOf(394_000L), phone.seeks)
                model.lyricsToPlayer()
                until("the player follows the recognized song") { model.uiState.player?.following != null }
                assertEquals(240_000L, model.uiState.player?.song?.lengthMs)
                assertEquals(240_000L, model.uiState.player?.following?.durationMs)
                assertEquals(12_000L, model.uiState.player?.following?.clock?.positionAt(started + 12_000))
                model.playerSeek(45_000)
                assertEquals(listOf(394_000L, 409_000L), phone.seeks)
                return
            }
            model.peekPlayingNow()
            idle()
            model.playerLyrics()
            until("found the words") { model.uiState.lyrics.isNotEmpty() }
            val shown = checkNotNull(model.uiState.lyricsFor)
            val recent = model.uiState.history.size
            // Issue #1600: even when the stream and the words both say 4:00, only the hearing places the song.
            passTo(started + 12_000)
            val places = mutableListOf(place(12_000))
            val lines = mutableListOf(line())
            // Each minute the same song plays on, the radio says it's a minute longer: the words stay, never looked for again.
            for (minute in 1..3) {
                val elapsed = minute * 60_000L
                passTo(started + elapsed)
                says("Fake Song", length + elapsed, start + elapsed, started + elapsed)
                places.add(place(elapsed))
                assertEquals("the words loaded again after $minute minutes", shown, model.uiState.lyricsFor)
                assertFalse(model.uiState.isLoadingLyrics)
                assertEquals(recent, model.uiState.history.size)
            }
            // The next song's words load.
            passTo(started + 240_000)
            started = SystemClock.elapsedRealtime()
            says("Other Song", length + 240_000, start + 240_000)
            until("the next song's words") { model.uiState.lyricsFor?.title == "Other Song" && model.uiState.lyrics.contains("Later") }
            passTo(started + 12_000)
            places.add(place(12_000))
            lines.add(line())
            assertEquals(listOf(12_000L, 60_000L, 120_000L, 180_000L, 12_000L), places)
            assertEquals(listOf(1, 1), lines)
            assertNull(LeadStore(prefs()).load(shown))
        } finally {
            watching.cancel()
            sessions.clearControllers()
            receiver.release()
            shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(false)
            restoreAccess()
        }
    }

    @Test
    fun whatNamesNoSongInAnotherAppLeavesTheWordsOfASongItsAppStopped() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        // The song's app let go of it, and another plays what names no song: the words stay where the song stopped.
        playback.playing.value = null
        playback.onThePhone = null
        playback.unnamed.value = upload.copy(app = "com.other")
        pass(5_000)
        assertEquals(song, model.uiState.lyricsFor)
    }

    private val youTube = "com.google.android.youtube"

    /** An ad YouTube plays without Premium, which it names by its title alone. */
    private fun ad(title: String) = Unnamed(youTube, "YouTube", title, said = false)

    @Test
    fun youTubeNamingTheSongByItsTitleAloneKeepsTheWordsAndPlayer() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = youTube))
        playback.playing.value = null
        playback.onThePhone = null
        playback.unnamed.value = ad(song.title)
        pass(5_000)
        assertEquals("the same YouTube video lost its words", song, model.uiState.lyricsFor)
        assertEquals(song, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)

        // A different title is still something else playing without a song named.
        val next = ad("Shop now at Example")
        playback.unnamed.value = next
        pass(5_000)
        assertNull(model.uiState.lyricsFor)
        assertEquals(next.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
    }

    /** [playback]'s app [app] going on from what names no song to [next], by name. */
    private fun goesOnTo(playback: FakePlayback, next: MusicMetadata, app: String = youTube) {
        playback.unnamed.value = null
        playback.playing.value = null
        playback.onThePhone = Heard.Song(next, null, app = app)
    }

    @Test
    fun theWordsComeBackWhenYouTubeGivesOnlyTheTitleAfterTwoAds() {
        val (playback, model) = closedOnAnAd()
        val back = checkNotNull(model.uiState.player?.wordsBackUntilMs)
        playback.unnamed.value = ad("Another ad")
        passTo(back)
        playback.unnamed.value = ad(song.title)
        idle()
        assertEquals(song, model.uiState.player?.song)
        assertEquals(false, model.uiState.player?.songless)
        assertEquals(song, model.uiState.lyricsFor)
    }

    @Test
    fun theTitleAloneCannotBringTheWordsBackAfterTheTimeForTwoAds() {
        val (playback, model) = closedOnAnAd()
        passTo(checkNotNull(model.uiState.player?.wordsBackUntilMs) + 1)
        val next = ad(song.title)
        playback.unnamed.value = next
        idle()
        assertEquals(next.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
        assertNull(model.uiState.lyricsFor)
    }

    @Test
    fun theTitleAloneOnAStationDoesNotBringBackThePreviousSong() {
        val (playback, model) = closedOnAnAd()
        val station = ad(song.title).copy(reportsState = false)
        playback.unnamed.value = station
        idle()
        assertEquals(station.played, model.uiState.player?.song)
        assertEquals(true, model.uiState.player?.songless)
        assertNull(model.uiState.lyricsFor)
    }

    @Test
    fun theWordsThatCloseOnAnAdBetweenTwoVideosComeBackWithTheNextOne() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = youTube))
        val next = MusicMetadata("Moon", "Luna")
        // YouTube without Premium plays two 15 s ads between two videos, each by its title alone.
        playback.onThePhone = null
        playback.unnamed.value = ad("Shop now at Example")
        pass(15_000)
        assertNull("the words stayed on the ad", model.uiState.lyricsFor)
        assertEquals(ad("Shop now at Example").played, model.uiState.player?.song)
        playback.unnamed.value = ad("Try Example free")
        pass(15_000)
        assertEquals(ad("Try Example free").played, model.uiState.player?.song)
        assertNull(model.uiState.lyricsFor)
        // Then the next video, by name: its words show, over its player.
        goesOnTo(playback, next)
        until("the next video's words") { model.uiState.lyricsFor == next }
        assertEquals(next, model.uiState.player?.song)
        // It joins Recent, as any song the words go on to.
        assertEquals(next, model.uiState.history.first().metadata)
        pass(5_000)
        assertEquals(next, model.uiState.lyricsFor)
    }

    @Test
    fun theWordsThatCloseOnAStationsNameBetweenTwoSongsComeBackWithTheNextOne() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = station.app))
        val next = MusicMetadata("Moon", "Luna")
        // Between two songs the station talks, and its app says the station's name alone.
        playback.onThePhone = null
        playback.unnamed.value = station.copy(said = false)
        pass(30_000)
        assertNull("the words stayed on the talk", model.uiState.lyricsFor)
        goesOnTo(playback, next, station.app)
        until("the next song's words") { model.uiState.lyricsFor == next }
        pass(5_000)
        assertEquals(next, model.uiState.lyricsFor)
    }

    @Test
    fun theWordsThatClosedComeBackOnlyForTheSameAppSoonAndWithThePlayerStillOpen() {
        val next = MusicMetadata("Moon", "Luna")
        // Two ads long: the next video named as the time's up still gets them back.
        closedOnAnAd().let { (playback, model) ->
            passTo(checkNotNull(model.uiState.player?.wordsBackUntilMs))
            goesOnTo(playback, next)
            idle()
            assertEquals("words not back at the end of the time", next, model.uiState.lyricsFor)
        }
        // Longer than two ads, it was more than an ad: the next video plays in the player alone.
        closedOnAnAd().let { (playback, model) ->
            passTo(checkNotNull(model.uiState.player?.wordsBackUntilMs) + 1)
            goesOnTo(playback, next)
            until("the player on the next video") { model.uiState.player?.song == next }
            pass(5_000)
            assertNull("words came back long after", model.uiState.lyricsFor)
        }
        // Another app playing a song isn't the one whose words closed.
        closedOnAnAd().let { (playback, model) ->
            goesOnTo(playback, next, app = "com.spotify")
            until("the player on the next song") { model.uiState.player?.song == next }
            pass(5_000)
            assertNull("words came back for another app", model.uiState.lyricsFor)
        }
        // Closed, the player brings nothing back.
        closedOnAnAd().let { (playback, model) ->
            model.closePlayer()
            goesOnTo(playback, next)
            pass(5_000)
            assertNull("words came back after the player was closed", model.uiState.lyricsFor)
        }
    }

    /** The words of [song], played in YouTube, closed on an ad it went on to. */
    private fun closedOnAnAd(): Pair<FakePlayback, MainViewModel> {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = youTube))
        playback.onThePhone = null
        playback.unnamed.value = ad("Shop now at Example")
        pass(5_000)
        assertNull(model.uiState.lyricsFor)
        return playback to model
    }

    /** The clock moved on to [atMs], as [android.os.SystemClock.elapsedRealtime] has it. */
    private fun passTo(atMs: Long) {
        val left = atMs - android.os.SystemClock.elapsedRealtime()
        assertTrue("already past", left >= 0)
        pass(left)
    }

    @Test
    fun theWordsThatClosedOnAnAdWaitForCrosstuneToBeBackForTheNextVideo() {
        val (playback, model) = closedOnAnAd()
        val next = MusicMetadata("Moon", "Luna")
        // Out of sight and back on the ad, nothing comes back, and the next video in sight still brings the words.
        model.pauseFollowingNext()
        model.resumeFollowingNext()
        assertNull(model.uiState.lyricsFor)
        assertTrue("the ad joined Recent", model.uiState.history.none { it.metadata.unnamed })
        // Out of sight, the next video starts: its words do not open and Crosstune does not listen along.
        model.pauseListeningAlong()
        model.pauseFollowingNext()
        goesOnTo(playback, next)
        until("the player on the next video") { model.uiState.player?.song == next }
        pass(5_000)
        assertNull("words opened out of sight", model.uiState.lyricsFor)
        assertFalse(model.uiState.listeningAlong)
        // Back in sight as the time is up, they still show, and the video joins Recent.
        passTo(checkNotNull(model.uiState.player?.wordsBackUntilMs))
        model.resumeFollowingNext()
        until("the next video's words") { model.uiState.lyricsFor == next }
        assertEquals(next, model.uiState.history.first().metadata)
        // Once: closed, they stay closed when Crosstune is left and back again.
        model.dismissLyrics()
        model.pauseFollowingNext()
        model.resumeFollowingNext()
        pass(5_000)
        assertNull("closed words came back", model.uiState.lyricsFor)
    }

    @Test
    fun theWordsKeptForTheNextVideoDoNotOpenWhenCrosstuneComesBackTooLate() {
        val (playback, model) = closedOnAnAd()
        val untilMs = checkNotNull(model.uiState.player?.wordsBackUntilMs)
        val next = MusicMetadata("Moon", "Luna")
        model.pauseFollowingNext()
        goesOnTo(playback, next)
        until("the player on the next video") { model.uiState.player?.song == next }
        assertEquals(untilMs, model.uiState.player?.wordsBackUntilMs)
        assertNull(model.uiState.lyricsFor)
        // The player stays on the last video, as when autoplay is off.
        passTo(untilMs + 1)
        model.resumeFollowingNext()
        assertNull("kept words opened after the time was up", model.uiState.lyricsFor)
        assertNull(model.uiState.player?.wordsBackUntilMs)
        assertEquals(next, model.uiState.player?.song)
    }

    @Test
    fun theWordsThatStartFloatingDuringTheWaitStayOverTheAd() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = youTube))
        playback.onThePhone = null
        playback.unnamed.value = ad("Shop now at Example")
        pass(1_000)
        assertEquals(song, model.uiState.lyricsFor)
        model.floatWords(true)
        // Past the 3 s wait from when the ad started, the overlay still has the words.
        pass(MainViewModel.NAMELESS_NEXT_MS)
        assertEquals("words closed after they started floating", song, model.uiState.lyricsFor)
        assertTrue(model.uiState.lyricLines.isNotEmpty())
    }

    @Test
    fun floatingWordsStayOverAnAdUntilTheNextVideoAndGoOnceTheyStopFloating() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, app = following(app = youTube))
        val next = MusicMetadata("Moon", "Luna")
        model.floatWords(true)
        // Floating over YouTube, the words are all of Crosstune there is: an ad leaves them as they are.
        playback.onThePhone = null
        playback.unnamed.value = ad("Shop now at Example")
        pass(10_000)
        assertEquals("floating words closed on an ad", song, model.uiState.lyricsFor)
        // The next video takes them over.
        goesOnTo(playback, next)
        until("the next video's words") { model.uiState.lyricsFor == next }
        playback.playing.value = following(app = youTube)
        idle()
        // Back from floating on another ad, Crosstune shows the player on it.
        playback.onThePhone = null
        playback.unnamed.value = ad("Try Example free")
        pass(10_000)
        assertEquals(next, model.uiState.lyricsFor)
        model.floatWords(false)
        pass(5_000)
        assertNull("words stayed on the ad once in sight", model.uiState.lyricsFor)
        assertEquals(ad("Try Example free").played, model.uiState.player?.song)
    }

    @Test
    fun theWordsOfASongStillLoadingGoOnceItsAppGoesOnToWhatNamesNoSong() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
                FakeSpotify.html(request, timed)
            } else FakeSpotify.html(request, "")
        }
        val playback = FakePlayback().apply { playing.value = following() }
        val finder = LyricsFinder(fake.client(), "test", Dispatchers.IO, busyPauseMs = 0)
        val model = playingModel(playback, lyricsFinder = finder, lookAhead = false)
        try {
            model.playerLyrics()
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            idle()
            assertTrue(model.uiState.isLoadingLyrics)
            // Still looking the words up, the app goes on to an upload by its title alone.
            playback.onThePhone = null
            playback.unnamed.value = upload
            pass(5_000)
            assertNull("the words still loading stayed", model.uiState.lyricsFor)
            assertEquals(upload.played, model.uiState.player?.song)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun theWordsLeftOutOfSightGoBackInSightOnceTheirAppIsOnWhatNamesNoSong() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        model.pauseFollowingNext()
        playback.onThePhone = null
        playback.unnamed.value = upload
        pass(5_000)
        assertEquals(song, model.uiState.lyricsFor)
        model.resumeFollowingNext()
        pass(5_000)
        assertNull("the words stayed back in sight", model.uiState.lyricsFor)
    }

    @Test
    fun whatSaysNothingAtAllInTheWordsAppLeavesTheWords() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        playback.onThePhone = null
        playback.unnamed.value = Unnamed("com.spotify", "Spotify", null)
        pass(30_000)
        assertEquals(song, model.uiState.lyricsFor)
    }

    @Test
    fun practiceStartedAsTheAppGoesOnToWhatNamesNoSongKeepsTheWords() {
        val playback = FakePlayback()
        val model = lyricsModel(playback)
        playback.onThePhone = null
        playback.unnamed.value = upload
        pass(1_000)
        model.startPractice()
        until("practice") { model.uiState.practice != null }
        pass(5_000)
        assertEquals("practice closed the words", song, model.uiState.lyricsFor)
    }

    /** The music app at [ms] into the song now. */
    private fun appAt(playback: FakePlayback, ms: Long) {
        playback.playing.value = following().copy(clock = PlaybackClock(ms, android.os.SystemClock.elapsedRealtime()))
        idle()
    }

    @Test
    fun netEaseAccentsKeepManualTimingFromBeforeSeparateTimeFingerprints() {
        val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { deleteOnExit() }, Dispatchers.Unconfined)
        val old = listOf(LyricLine(10_000, "Aqu estoy, nio"), LyricLine(20_000, "La cancion"))
        val fixed = listOf(LyricLine(10_000, "Aquí estoy, niño"), LyricLine(20_000, "La canción"))
        val key = RecordingKey.of(song)
        val sheet = """{"words":"Aqu estoy, nio\nLa cancion","source":"netease","lines":[[10000,"Aqu estoy, nio"],[20000,"La cancion"]]}"""
        runBlocking { cache.put("18\u0000$key", sheet) }
        // v2.29.2 kept only a fingerprint of the lines with their times.
        val entry = JSONObject("""{"words":"${wordsFingerprint(old)}","points":[[10000,12000]],"pace":0.97,"hand":true}""")
        prefs().edit().putString("lyrics_sync", JSONObject().put(key, entry).toString()).commit()
        SungStore(prefs()).save(song, old)
        fake.handler = { request ->
            val body = when (request.url.encodedPath) {
                "/api/search/get" -> """{"result":{"songs":[{"id":2,"name":"Hush","artists":[{"name":"Band"}]}]}}"""
                "/api/song/lyric" -> """{"lrc":{"lyric":"[00:10.00]Aquí estoy, niño\n[00:20.00]La canción"},"yrc":{"lyric":"[10000,3000](10000,600,0)Aqu (10600,600,0)estoy, (11200,600,0)nio\n[20000,3000](20000,600,0)La (20600,600,0)cancion"}}"""
                else -> if (request.url.host == "lrclib.net") "[]" else """{"results":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined, cache = cache)
        val model = playingModel(FakePlayback(), lyricsFinder = finder)
        model.playerLyrics()
        until("found the words") { model.uiState.lyrics.isNotEmpty() }
        assertEquals(fixed.map { it.text }, model.uiState.lyricLines.map { it.text })
        assertEquals(listOf(12_000L, 21_700L), model.uiState.lyricLines.map { it.timeMs })
        assertTrue(model.uiState.lyricsSynced)
        assertTrue(LyricsSyncStore(prefs()).byHand(song, fixed))
        assertTrue(SungStore(prefs()).heard(song, fixed))
        assertTrue(JSONObject(checkNotNull(prefs().getString("lyrics_sync", null))).getJSONObject(key).has("times"))
    }

    @Test
    fun linesPutInTimeByHandStayPutWhenAFixRespellsTheirWords() {
        val playback = FakePlayback()
        fun words(one: String, two: String) = """[{"trackName":"Hush","artistName":"Band","duration":200,"syncedLyrics":"[00:10.00] $one\n[00:20.00] $two\n[01:50.00] Three"}]"""
        val model = lyricsModel(playback, answer = words("La cancion", "Aqu estoy"))
        assertEquals(10_000L, model.uiState.lyricLines[0].timeMs)
        appAt(playback, 12_000)
        model.syncLine(0)
        assertEquals(12_000L, model.uiState.lyricLines[0].timeMs)
        // Looked up again once a fix gives the words their accents back, the lines are where they were put, still by hand.
        val again = lyricsModel(playback, answer = words("La canción", "Aquí estoy"))
        assertEquals(listOf("La canción", "Aquí estoy", "Three"), again.uiState.lyricLines.map { it.text })
        assertEquals(model.uiState.lyricLines.map { it.timeMs }, again.uiState.lyricLines.map { it.timeMs })
        assertTrue(again.uiState.lyricsSynced)
    }

    @Test
    fun wordsHeardSungStayHeardWhenTheirTimingMovesToTheirRespelling() {
        val playback = FakePlayback()
        fun words(one: String) = """[{"trackName":"Hush","artistName":"Band","duration":200,"syncedLyrics":"[00:10.00] $one\n[00:20.00] Two\n[01:50.00] Three"}]"""
        val model = lyricsModel(playback, answer = words("La cancion"))
        appAt(playback, 12_000)
        model.syncLine(0)
        val heard = checkNotNull(model.uiState.lyricsFor)
        SungStore(prefs()).save(heard, listOf(LyricLine(10_000, "La cancion"), LyricLine(20_000, "Two"), LyricLine(110_000, "Three")))
        // Looked up again respelled, the timing set by hand moves to the new words, and so does that they were heard sung.
        val again = lyricsModel(playback, answer = words("La canción"), reports = ReportSender(fake.client(), "9.9.9", Dispatchers.Unconfined))
        assertTrue(again.uiState.lyricsSynced)
        assertTrue(SungStore(prefs()).heard(heard, listOf(LyricLine(10_000, "La canción"), LyricLine(20_000, "Two"), LyricLine(110_000, "Three"))))
        again.sendReport("Off")
        until("sent") { again.uiState.report == ReportStatus.SENT }
        val sent = JSONObject(fake.requestBodies[fake.requestedUrls.indexOfLast { it.startsWith(ReportSender.URL) }])
        assertTrue(sent.getJSONObject("song").getBoolean("sung"))
    }

    @Test
    fun linesPutInTimeByHandOnTimesBorrowedForOtherWordsHoldForThoseWordsOnly() {
        val playback = FakePlayback()
        // Letras' words, timed by an LRCLIB copy of the song, as kept from an earlier lookup.
        fun borrowed(one: String) = LookupCache(File.createTempFile("lyrics", ".json").apply { delete() }, Dispatchers.Unconfined).also { cache ->
            val lines = JSONArray().put(JSONArray().put(10_000).put(one)).put(JSONArray().put(20_000).put("Two")).put(JSONArray().put(110_000).put("Three"))
            val kept = JSONObject().put("words", "$one\nTwo\nThree").put("source", "letras, timed by lrclib").put("lines", lines)
            runBlocking { cache.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
        }
        val model = lyricsModel(playback, answer = "[]", cache = borrowed("La cancion"))
        appAt(playback, 12_000)
        model.syncLine(0)
        assertEquals(12_000L, model.uiState.lyricLines[0].timeMs)
        // The same words come back to it; others timed by the same copy, even spelled alike, may be other lines at those times.
        assertEquals(12_000L, lyricsModel(playback, answer = "[]", cache = borrowed("La cancion")).uiState.lyricLines[0].timeMs)
        val other = lyricsModel(playback, answer = "[]", cache = borrowed("La canción"))
        assertEquals("La canción", other.uiState.lyricLines[0].text)
        assertEquals(10_000L, other.uiState.lyricLines[0].timeMs)
        assertFalse(other.uiState.lyricsSynced)
    }

    /** Letras' words, kept with times from a YouTube Music sheet that couldn't place the first line. */
    private val partlyTimed = listOf(LyricLine.UNMATCHED_CUE to "Zero", 10_000L to "One", 20_000L to "Two", 110_000L to "Three")

    private fun partlyTimedCache(partlyTimed: List<Pair<Long, String>> = this.partlyTimed) = LookupCache(File.createTempFile("lyrics", ".json").apply { delete() }, Dispatchers.Unconfined).also { cache ->
        val lines = JSONArray().apply { partlyTimed.forEach { (ms, text) -> put(JSONArray().put(ms).put(text)) } }
        val kept = JSONObject().put("words", partlyTimed.joinToString("\n") { it.second }).put("source", "letras, timed by youtube_music")
            .put("borrowed", true).put("lines", lines)
        runBlocking { cache.put("${LyricsFinder.cacheVersion(song)}\u0000${RecordingKey.of(song)}", kept.toString()) }
    }

    @Test
    fun choosingTheSecondOfTwoEqualCuesKeepsItsOccurrence() {
        val store = SavedLinesStore(prefs())
        val card = SavedLine("Again", title = song.title, artist = song.artist)
        store.toggle(card)
        val repeated = """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:10.00][00:10.00] Again\n[00:20.00] End"}]"""
        val model = lyricsModel(FakePlayback(), answer = repeated)
        val cues = model.uiState.lyricLines
        assertEquals(cues[0], cues[1])
        model.useLineTime(card, 1, cues[1])
        assertEquals(SavedRepeat.of(cues.map { it.text }, 1, 1, 2), store.load().single().repeat)
        assertEquals(20_000L, store.load().single().endMs)
    }

    @Test
    fun choosingAnOpeningRepeatAfterMovingTheWordsEarlierSurvivesReload() {
        val store = SavedLinesStore(prefs())
        val card = SavedLine("Again", title = song.title, artist = song.artist, due = 555, interval = 8)
        store.toggle(card)
        val repeated = """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Again\n[00:10.00] Middle\n[00:20.00] Again"}]"""
        val model = lyricsModel(FakePlayback(), answer = repeated, app = null)
        model.nudgeSync(-500)
        val cue = model.uiState.lyricLines.first()
        assertEquals(-500L, cue.timeMs)
        model.useLineTime(card, 0, cue)
        val saved = store.load().single()
        assertEquals(0L, saved.startMs)
        assertEquals(9_500L, saved.endMs)
        assertEquals(9_500L, saved.nextMs)
        assertEquals(555L, saved.due)
        assertEquals(8, saved.interval)
        assertEquals(SavedRepeat.of(model.uiState.wordLines, 0, 0, 2), saved.repeat)
        assertEquals(model.uiState.savedLines.single(), saved)
        // A next cue moved to zero cannot mark the end of a playable line.
        model.nudgeSync(-9_500)
        val clipped = store.load().single()
        assertEquals(0L, clipped.startMs)
        assertEquals(1L, clipped.endMs)
        assertNull(clipped.nextMs)
        assertEquals(saved.repeat, clipped.repeat)
        assertEquals(model.uiState.savedLines.single(), clipped)
    }

    @Test
    fun choosingARepeatWithNoRealTimeLeavesTheCardUnchanged() {
        val card = SavedLine("Zero", title = song.title, artist = song.artist)
        SavedLinesStore(prefs()).toggle(card)
        val model = lyricsModel(FakePlayback(), answer = "[]", cache = partlyTimedCache(partlyTimed + (120_000L to card.text)))
        val cue = model.uiState.lyricLines.first()
        assertEquals(LyricLine.UNMATCHED_CUE, cue.timeMs)
        model.useLineTime(card, 0, cue)
        assertEquals(card, SavedLinesStore(prefs()).load().single())
    }

    @Test
    fun aLineTheTimingSheetCouldNotPlaceIsNeverPutInTimeByHand() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, answer = "[]", cache = partlyTimedCache())
        appAt(playback, 12_000)
        model.syncLine(0)
        assertFalse(model.uiState.lyricsSynced)
        assertEquals(partlyTimed.map { it.first }, model.uiState.lyricLines.map { it.timeMs })
        // A line it placed is.
        model.syncLine(1)
        assertEquals(listOf(LyricLine.UNMATCHED_CUE, 12_000L), model.uiState.lyricLines.take(2).map { it.timeMs })
    }

    @Test
    fun movingAllTheWordsGoesByTheFirstLineTheTimingSheetPlaced() {
        val playback = FakePlayback()
        val model = lyricsModel(playback, answer = "[]", cache = partlyTimedCache())
        model.nudgeSync(500)
        assertEquals(listOf(LyricLine.UNMATCHED_CUE, 10_500L, 20_500L, 110_500L), model.uiState.lyricLines.map { it.timeMs })
        // Then one line put in time stretches the words from there.
        appAt(playback, 21_000)
        model.syncLine(2)
        assertEquals(listOf(LyricLine.UNMATCHED_CUE, 10_500L, 21_000L), model.uiState.lyricLines.take(3).map { it.timeMs })
    }

    @Test
    fun aRecordingHeardPlayingFasterThanTheWordsAreTimedForGoesOnAtItsPace() {
        val playback = FakePlayback()
        val words = """[{"trackName":"Hush","artistName":"Band","duration":200,"syncedLyrics":"[00:10.00] One\n[00:20.00] Two\n[01:50.00] Three"}]"""
        // Shazam hears it 3.5% faster than the recording it matches, as Bizarre Love Triangle's upload.
        val faster = Heard.Song(song, null, offsetMs = 1_000, startedAtMs = android.os.SystemClock.elapsedRealtime(), matchId = "m1", speed = 1.035f)
        val ears = ScriptedEars(faster)
        val model = lyricsModel(playback, answer = words, listener = ears)
        model.listenAlong()
        idle()
        assertEquals(1, ears.asked)
        model.stopListeningAlong()
        // Kept at once for the next time the song plays, with the words.
        val found = listOf(LyricLine(10_000, "One"), LyricLine(20_000, "Two"), LyricLine(110_000, "Three"))
        assertEquals(1 / 1.035, LyricsSyncStore(prefs()).pace(song, found), 0.0001)
        // Two lines put in time, too close together to tell a pace of their own: "Three", 90 s of the words on, comes 3 s sooner.
        appAt(playback, 12_000)
        model.syncLine(0)
        appAt(playback, 22_000)
        model.syncLine(1)
        fun gap(of: MainViewModel = model) = of.uiState.lyricLines.let { it[2].timeMs - it[1].timeMs }
        assertEquals((90_000 / 1.035).toLong().toDouble(), gap().toDouble(), 1.0)
        // Played again, it goes on at that pace from the start.
        val again = lyricsModel(playback, answer = words)
        assertEquals((90_000 / 1.035).toLong().toDouble(), gap(again).toDouble(), 1.0)
        // Heard just as much off as Shazam tells, it's off all the same; a hair less, it goes on as timed.
        val skewedEars = ScriptedEars(faster.copy(speed = 1f + MainViewModel.MIN_SKEW))
        val skewed = lyricsModel(playback, answer = words, listener = skewedEars)
        skewed.listenAlong()
        idle()
        skewed.stopListeningAlong()
        assertEquals(90_000 / (1.0 + MainViewModel.MIN_SKEW), gap(skewed).toDouble(), 1.0)
        val normalEars = ScriptedEars(faster.copy(speed = Math.nextDown(1f + MainViewModel.MIN_SKEW)))
        val normal = lyricsModel(playback, answer = words, listener = normalEars)
        normal.listenAlong()
        idle()
        normal.stopListeningAlong()
        assertEquals(90_000L, gap(normal))
        // Heard as another song, or with no place in it, Shazam's speed says nothing of this one.
        val ignoredEars = ScriptedEars(
            faster.copy(metadata = MusicMetadata("Moon", "Luna")),
            faster.copy(offsetMs = null),
        )
        val ignored = lyricsModel(playback, answer = words, listener = ignoredEars)
        ignored.listenAlong()
        pass(20_000)
        ignored.stopListeningAlong()
        assertEquals(90_000L, gap(ignored))
    }

    @Test
    fun wordsTimedForARecordingAsLongAsTheOnePlayingKeepItsPace() {
        val playback = FakePlayback()
        // The app says it's as long as the recording the words are timed for: they're timed for it, sped up or not.
        val words = """[{"trackName":"Hush","artistName":"Band","duration":200,"syncedLyrics":"[00:10.00] One\n[00:20.00] Two\n[01:50.00] Three"}]"""
        val ears = ScriptedEars(Heard.Song(song, null, offsetMs = 1_000, startedAtMs = android.os.SystemClock.elapsedRealtime(), matchId = "m1", speed = 1.035f))
        val model = lyricsModel(playback, answer = words, app = following().copy(durationMs = 200_000), listener = ears)
        model.listenAlong()
        idle()
        assertEquals(1, ears.asked)
        model.stopListeningAlong()
        playback.playing.value = following().copy(clock = PlaybackClock(12_000, android.os.SystemClock.elapsedRealtime()), durationMs = 200_000)
        idle()
        model.syncLine(0)
        playback.playing.value = following().copy(clock = PlaybackClock(22_000, android.os.SystemClock.elapsedRealtime()), durationMs = 200_000)
        idle()
        model.syncLine(1)
        assertEquals(90_000L, model.uiState.lyricLines.let { it[2].timeMs - it[1].timeMs })
    }

    @Test
    fun stepsToFixGoOneByOneAndComeBackToTheListOnlyIfTheyCameFromIt() {
        val model = model()
        // With nothing being fixed there is nothing to go on or back from.
        model.nextFix()
        model.fixBack()
        assertNull(model.uiState.fixes)
        model.fixSteps(listOf(Need.Links, Need.Follow))
        assertEquals(Need.Links, model.uiState.fixes?.need)
        model.nextFix()
        assertEquals(Need.Follow, model.uiState.fixes?.need)
        // After the last step, out: they didn't come from the list.
        model.nextFix()
        assertNull(model.uiState.fixes)
        model.fixSteps(listOf(Need.Links))
        model.fixBack()
        assertNull(model.uiState.fixes)
        // From the list, they come back to it.
        model.openFixes()
        model.fixSteps(listOf(Need.Links, Need.Follow))
        assertEquals(Fixes(list = true, steps = listOf(Need.Links, Need.Follow)), model.uiState.fixes)
        model.nextFix()
        model.nextFix()
        assertEquals(Fixes(list = true), model.uiState.fixes)
        model.fixSteps(listOf(Need.Float))
        model.fixBack()
        assertEquals(Fixes(list = true), model.uiState.fixes)
        model.closeFixes()
        assertNull(model.uiState.fixes)
    }

    @Test
    fun thePlayersAppOpensInFrontFromTheAppItFollowsOrElseTheOneItWasOpenedWith() {
        val playback = FakePlayback()
        playback.playing.value = following(app = "com.tidal")
        val model = playingModel(playback)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        until("following the app") { model.uiState.player?.following?.appPackage == "com.tidal" }
        model.openPlayerApp()
        idle()
        assertEquals(listOf<Effect>(Effect.Show("com.tidal", finishAfterOpen = false, saysWhenItFails = false)), effects)
        // Played on in another app than the one it was opened with, that one comes forward.
        assertEquals("com.tidal", model.uiState.player?.app)
        playback.playing.value = following(app = "com.deezer")
        until("following the other app") { model.uiState.player?.following?.appPackage == "com.deezer" }
        model.openPlayerApp()
        idle()
        assertEquals(Effect.Show("com.deezer", finishAfterOpen = false, saysWhenItFails = false), effects.last())
        // The app let go: the one the song plays in is still the one to open.
        playback.playing.value = null
        until("the app let go") { model.uiState.player?.following == null }
        val opened = model.uiState.player?.app
        assertTrue(opened != null)
        model.openPlayerApp()
        idle()
        assertEquals(Effect.Show(checkNotNull(opened) { "Expected opened to be non-null" }, finishAfterOpen = false, saysWhenItFails = false), effects.last())
        assertEquals(3, effects.size)
    }

    @Test
    fun theVisualsShadeShowsAtEachStepOfTheSliderAndIsKeptOnceItsLetGo() {
        val model = model()
        val before = model.uiState.visualsShade
        model.setVisualsShade(0.3f, save = false)
        assertEquals(0.3f, model.uiState.visualsShade)
        assertEquals(before, model().uiState.visualsShade)
        model.setVisualsShade(0.4f, save = true)
        assertEquals(0.4f, model().uiState.visualsShade)
    }

    @Test
    fun savedChoicesFallBackIndependentlyAndOldTranslationsUseTheWordsSize() {
        prefs().edit().putString("theme", "retired").putString("not_found", "SEARCH")
            .putString("lyrics_words_as", "retired").putFloat("words_scale", 1.4f).commit()
        val state = model().uiState
        assertEquals(ThemeMode.SYSTEM, state.theme)
        assertEquals(NotFoundAction.SEARCH, state.notFoundAction)
        assertEquals(WordsAs.WRITTEN, state.learning.wordsAs)
        assertEquals(1.4f, state.learning.translationScale)
        assertNull(state.learning.centered)
    }

    @Test
    fun floatingOptionsChangeAtOnceButAreSavedTogetherOnlyWhenAsked() {
        val model = model()
        assertEquals(FloatingOptions(), model.uiState.floating)
        val moved = FloatingOptions(background = 0.6f, scale = 1.2f, previousLine = true, nextLine = false,
            locked = true, left = 25, top = 80, visuals = true)
        model.setFloating(moved, save = false)
        assertEquals(moved, model.uiState.floating)
        assertEquals(FloatingOptions(), model().uiState.floating)
        model.setFloating(moved, save = true)
        assertEquals(moved, model().uiState.floating)
    }

    @Test
    fun theReadingSettingsAreKeptAndShownAtOnce() {
        val model = model()
        model.setReadings(true)
        model.setRomanized(true)
        model.setTranslation(true)
        model.setRomajiTyped(true)
        model.setKatakanaAsHiragana(true)
        model.setWordsCentered(true)
        model.setWordsAs(WordsAs.KANA)
        model.setChatGptTranslation(false)
        idle()
        val learning = model.uiState.learning
        assertTrue(learning.readings && learning.romanized && learning.translation && learning.romajiTyped && learning.katakanaAsHiragana)
        assertEquals(true, learning.centered)
        assertEquals(WordsAs.KANA, learning.wordsAs)
        assertFalse(learning.chatGptTranslation)
        val kept = prefs()
        assertTrue(kept.getBoolean("lyrics_readings", false) && kept.getBoolean("lyrics_romanized", false) && kept.getBoolean("lyrics_translation", false))
        assertTrue(kept.getBoolean("lyrics_romaji_typed", false) && kept.getBoolean("words_centered", false))
        assertEquals("KANA", kept.getString("lyrics_words_as", null))
        assertTrue(kept.contains("translation_chatgpt") && !kept.getBoolean("translation_chatgpt", true))
        model.retryTranslation()
        assertFalse(model.uiState.learning.translationFailed)
        // A second model starts the way the first was left.
        assertEquals(learning.wordsAs, model().uiState.learning.wordsAs)
        assertTrue(model().uiState.learning.katakanaAsHiragana)
    }

    @Test
    fun theSizesAreKeptOnlyOnceLetGo() {
        val model = model()
        model.setReadingScale(0.7f, save = false)
        model.setWordsScale(1.4f, save = false)
        model.setTranslationScale(0.8f, save = false)
        assertEquals(listOf(0.7f, 1.4f, 0.8f), model.uiState.learning.let { listOf(it.readingScale, it.wordsScale, it.translationScale) })
        assertFalse(prefs().contains("reading_scale") || prefs().contains("words_scale") || prefs().contains("translation_scale"))
        model.setReadingScale(0.6f, save = true)
        model.setWordsScale(1.5f, save = true)
        model.setTranslationScale(0.9f, save = true)
        assertEquals(listOf(0.6f, 1.5f, 0.9f), listOf("reading_scale", "words_scale", "translation_scale").map { prefs().getFloat(it, 0f) })
    }

    @Test
    fun theLanguagesAreKeptOnlyIfTheAppKnowsThemAndTranslatingAgainStartsAfresh() {
        val model = model()
        model.setUntranslated(setOf("es", "ja", "xx"))
        assertEquals(setOf("es", "ja"), model.uiState.learning.untranslated)
        assertEquals(setOf("es", "ja"), prefs().getStringSet("untranslated_languages", null))
        model.setTranslateInto("es-AR")
        assertEquals("es-AR", model.uiState.learning.into)
        assertEquals("es-AR", prefs().getString("translate_into", null))
        // One it doesn't translate into is the app's own language.
        model.setTranslateInto("xx")
        assertNull(model.uiState.learning.into)
        assertFalse(prefs().contains("translate_into"))
        model.setTranslateInto("de")
        model.setTranslateInto(null)
        assertNull(model.uiState.learning.into)
        assertFalse(prefs().contains("translate_into"))
    }

    @Test
    fun cardKindsAreKeptOnlyWhenAskedAndOneStaysOn() {
        val model = model()
        val kinds = model.uiState.cardTypes
        model.setCardTypes(kinds.map { it.copy(on = false) }, save = false)
        assertEquals(kinds.mapIndexed { index, _ -> index == 0 }, model.uiState.cardTypes.map { it.on })
        assertFalse(prefs().contains("card_types"))
        val second = kinds.mapIndexed { index, type -> type.copy(on = index == 1) }
        model.setCardTypes(second, save = true)
        assertEquals(second, model.uiState.cardTypes)
        assertTrue(prefs().contains("card_types"))
        assertEquals(second.map { it.on }, loadCardTypes(prefs()).map { it.on })
    }

    @Test
    fun chordsSwitchedOnAndOffAreKeptAndStopLookingThemUp() {
        val model = model()
        model.setChords(true)
        assertTrue(model.uiState.chords.on)
        assertTrue(prefs().getBoolean("lyrics_chords", false))
        model.setChords(false)
        assertFalse(model.uiState.chords.on || model.uiState.chords.loading)
        assertTrue(prefs().contains("lyrics_chords") && !prefs().getBoolean("lyrics_chords", true))
    }

    @Test
    fun textThatIsNoMusicLinkIsRejectedAndAServiceLinkItCantConvertGoesStraightToItsApp() {
        val model = model()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        for (text in listOf("hello there", null, "https://example.com/page")) {
            model.onUrlChange("")
            model.resolveIncoming(text)
            idle()
            assertEquals(text.toString(), AppError.INVALID_URL, model.uiState.error)
            assertNull(model.uiState.result)
        }
        assertTrue(effects.isEmpty())
        model.resolveIncoming("see https://soundcloud.com/discover.")
        idle()
        val open = effects.single() as Effect.Open
        assertEquals(Triple("https://soundcloud.com/discover", "com.soundcloud.android", true), Triple(open.url, open.packageName, open.finishAfterOpen))
    }

    @Test
    fun aRecognizedSongCanBeLookedUpAgainByItsNameWithoutSearchingTheCatalogue() {
        val first = MusicMetadata("Rain", "Orbit", artworkUrl = "https://example.com/rain.jpg")
        val second = MusicMetadata("Stars", "Orbit", artworkUrl = "https://example.com/stars.jpg")
        val model = model()

        fun lookUp(text: String, song: MusicMetadata) {
            model.onUrlChange(text)
            model.resolveTypedInput()
            until("lookup finishes for $text") { model.uiState.result != null || model.uiState.error != null }
            assertEquals(song, model.uiState.result)
            assertNull(model.uiState.error)
        }

        model.chooseSong(first)
        until("the first song is looked up") { model.uiState.result == first }
        val firstLink = model.uiState.history.single { it.metadata == first }.link.url
        model.chooseSong(second)
        until("the second song is looked up") { model.uiState.result == second }

        // An earlier result comes from Recent, by its link or by its name, not from the last request.
        lookUp("  $firstLink  ", first)
        model.chooseSong(second)
        until("the second song is looked up again") { model.uiState.result == second }
        lookUp("Rain by Orbit", first)
        model.clearHistory()
        // Once gone from Recent, it's the name typed and nothing more.
        lookUp("Rain by Orbit", MusicMetadata("Rain", "Orbit"))

        // Words that name neither a known song nor a link must not open the last request again.
        model.onUrlChange("An unrelated name")
        model.resolveTypedInput()
        idle()
        assertEquals(AppError.INVALID_URL, model.uiState.error)
        assertNull(model.uiState.result)
    }

    @Test
    fun theNameOfASongInRecentByItsLinkIsNotTakenForThatSong() {
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val model = model()
        model.onUrlChange("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8")
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        val song = model.uiState.history.single().metadata
        // Only a song named without a link reads back by its name; this one's name is just words.
        model.onUrlChange(MusicLinks.recognizedSong(song).text)
        model.resolveTypedInput()
        idle()
        assertEquals(AppError.INVALID_URL, model.uiState.error)
    }

    @Test
    fun theWordsStayForALinkOnlyHandedOnWhileTheyFloatAndMakeWayForOneShown() {
        // Links go straight to YouTube Music.
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).commit()
        val model = lyricsModel(FakePlayback())
        val song = model.uiState.lyricsFor
        assertNotNull(song)
        // A page Crosstune hands on as it is, and a song it looks up first.
        model.resolveIncoming("see https://soundcloud.com/discover.", keepWords = true)
        idle()
        assertEquals(song, model.uiState.lyricsFor)
        assertTrue(model.uiState.handingOff)
        model.resolveIncoming("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC", keepWords = true)
        idle()
        assertEquals(song, model.uiState.lyricsFor)
        // Handed on, it's done with, so Crosstune opened shows the words.
        model.handedOn()
        assertFalse(model.uiState.handingOff)
        assertFalse(model.uiState.handlingIncomingLink)
        // A link to show here is what's shown, floating or not.
        model.resolveIncoming("see https://soundcloud.com/discover.", show = true, keepWords = true)
        idle()
        assertNull(model.uiState.lyricsFor)
    }

    @Test
    fun aSongPastedByNameAfterALinkFromAnotherAppIsNoLongerThatLink() {
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val model = model()
        model.resolveIncoming("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", show = true)
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        assertTrue(model.uiState.handlingIncomingLink)
        // The pasted song's lookup waits till the test has looked, as once it's found the field shows the song's own link.
        val looked = CountDownLatch(1)
        val page = FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")
        fake.handler = { request ->
            looked.await(10, TimeUnit.SECONDS)
            FakeSpotify.html(request, page)
        }
        // Turned or restored, Crosstune would look the other app's link up again.
        model.pasteLink("https://www.google.com/search?q=Iris&kgmid=%2Fg%2F11c2p4p6vv")
        assertEquals("https://www.google.com/search?q=Iris&kgmid=%2Fg%2F11c2p4p6vv", model.uiState.linkText)
        assertFalse(model.uiState.handlingIncomingLink)
        assertFalse(model.uiState.handingOff)
        looked.countDown()
        until("looked the pasted song up") { !model.uiState.isLoading }
    }

    @Test
    fun wordsTypedOverALinkFromAnotherAppAreNoLongerThatLink() {
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val model = model()
        model.resolveIncoming("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", show = true)
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        assertTrue(model.uiState.handlingIncomingLink)
        // Typed and sent, even words Crosstune can't open, turned or restored it doesn't look the other app's link up again.
        model.onUrlChange("An unrelated name")
        model.resolveTypedInput()
        idle()
        assertEquals(AppError.INVALID_URL, model.uiState.error)
        assertFalse(model.uiState.handlingIncomingLink)
    }

    @Test
    fun anEmptyClipboardSaysSoWhetherItIsPastedOrCameFromTheTile() {
        val model = model()
        for (text in listOf(null, "", "  ")) {
            model.onUrlChange("")
            model.pasteLink(text)
            assertEquals(AppError.CLIPBOARD_EMPTY, model.uiState.error)
            model.onUrlChange("")
            assertNull(model.uiState.error)
            model.resolveClipboard(text, null, show = false, after = AfterLookup.OPEN)
            assertEquals(AppError.CLIPBOARD_EMPTY, model.uiState.error)
        }
        assertEquals("", model.uiState.linkText)
        assertTrue(model.readyForCopy)
        model.onUrlChange("https://open.spotify.com/track/abc")
        assertFalse(model.readyForCopy)
    }

    @Test
    fun aLinkPastedWithWordsAroundItFillsInTheLinkAloneAndWordsWithNoLinkFillInAsTheyAre() {
        // The lookup waits till the test has looked, as once it's found the field shows the song's own link.
        val looked = CountDownLatch(1)
        val page = FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")
        fake.handler = { request ->
            looked.await(10, TimeUnit.SECONDS)
            FakeSpotify.html(request, page)
        }
        val model = model()
        model.pasteLink("Listen to this: https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8 so good")
        assertEquals("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", model.uiState.linkText)
        looked.countDown()
        until("looked the pasted link up") { !model.uiState.isLoading }
        model.pasteLink("  An unrelated name  ")
        assertEquals("An unrelated name", model.uiState.linkText)
    }

    /** The first link to music is what the text is about, however it's written, and not the first address in it. */
    @Test
    fun theFirstMusicLinkOfAPastedTextIsLookedUp() {
        val looked = CountDownLatch(1)
        fake.handler = { request ->
            looked.await(10, TimeUnit.SECONDS)
            FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987"))
        }
        val song = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"
        for ((text, link) in listOf(
            "spotify:track:4cOdK2wGLETKBW3PvgPWqT\nhttps://www.deezer.com/track/1" to song,
            "https://example.com/a\nspotify:track:4cOdK2wGLETKBW3PvgPWqT" to song,
            "https://example.com/a and https://spotify.link/abc" to "https://spotify.link/abc"
        )) {
            val model = model()
            model.pasteLink(text)
            assertEquals(text, link, model.uiState.linkText)
            assertNull(text, model.uiState.error)
            until("asked for it") { fake.requestedUrls.any { it.startsWith(link) } }
            assertTrue(text, fake.requestedUrls.none { "deezer" in it || "example" in it })
            fake.requestedUrls.clear()
        }
        // The same for one another app shares, and for an older Shazam link, asked for by its key.
        val short = "https://example.com/a and https://spotify.link/abc"
        val shazam = "https://example.com/a\nhttps://www.shazam.com/track/20066955/kiss-the-rain"
        for ((text, link) in listOf(short to "https://spotify.link/abc", shazam to "https://www.shazam.com/track/20066955")) {
            val pasted = model()
            pasted.pasteLink(text)
            assertEquals(text, link, pasted.uiState.linkText)
            val shared = model()
            shared.resolveIncoming(text, null, show = true, after = AfterLookup.OPEN, keepWords = false)
            assertEquals(text, link, shared.uiState.linkText)
        }
        looked.countDown()
        // One that's no music's is shown, and why it doesn't open.
        val model = model()
        model.pasteLink("See https://example.com/a")
        assertEquals("https://example.com/a", model.uiState.linkText)
        assertEquals(AppError.INVALID_URL, model.uiState.error)
    }

    private val ytMusic = MusicService.YOUTUBE_MUSIC.packageName
    private val morpheMusic = "app.morphe.android.apps.youtube.music"
    private val ytLink = "https://music.youtube.com/watch?v=sPmul8b17AU"

    /** A model with YouTube Music on the phone and set as where songs go, and [ytLink] looked up, shown as the result. */
    private fun ytMusicModel(playback: PlaybackSource, phone: Phone = Phone.OTHER, oneTap: OneTapSetup? = null, packageName: String = ytMusic, lyricsFinder: LyricsFinder? = null, playQueue: PlayQueue? = null, coverSound: CoverSound? = null): MainViewModel {
        shadowOf(app.packageManager).installPackage(installedApp(packageName, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        fake.handler = { request -> FakeSpotify.html(request, """{"title":"Dakare Ni Kita Onna","author_name":"Kingo Hamada"}""") }
        val model = model(playback = playback, phone = phone, oneTap = oneTap, lyricsFinder = lyricsFinder, playQueue = playQueue, coverSound = coverSound)
        model.refreshSystemState()
        idle()
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        return model
    }

    private fun appPlays(playback: FakePlayback, playing: Boolean = true, packageName: String = ytMusic) {
        playback.playing.value = Following(PlaybackClock(0, android.os.SystemClock.elapsedRealtime(), playing = playing), "Music", canSeek = true, appPackage = packageName)
    }

    @Test
    fun oneTapAllowsTvPlaybackBeforeAndroidReportsTheOverlayPermissionAgain() {
        val grants = java.util.concurrent.atomic.AtomicInteger()
        val shell = FakeShell(does = { "SYSTEM_ALERT_WINDOW" !in it || grants.incrementAndGet() == 1 })
        shell.answer = CompletableDeferred()
        val playback = FakePlayback()
        val model = ytMusicModel(playback, phone = Phone.TV, oneTap = OneTapSetup(app, listOf(shell)))
        val song = checkNotNull(model.uiState.result)
        model.playResult()
        assertEquals(OneTapFix.FLOAT, model.uiState.fixingInOneTap)
        assertTrue(playback.songsAsked.isEmpty())
        shell.answer.complete(Unit)
        until("the grant was handled") { playback.songsAsked.isNotEmpty() || model.uiState.fixes?.failed == true }
        assertTrue(model.uiState.canFloatOverApps)
        assertEquals(1, grants.get())
        assertEquals(listOf(song to ytMusic), playback.songsAsked)
    }

    /** Holds the app's answer while an open is waiting to see if the song is already playing. */
    private fun pendingOpen(action: (MainViewModel, MutableSharedFlow<Following?>, List<Effect>, FakePlayback) -> Unit) {
        val playback = FakePlayback().apply { access = true }
        val answers = MutableSharedFlow<Following?>(extraBufferCapacity = 1)
        val source = object : PlaybackSource by playback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = answers
        }
        val model = ytMusicModel(source, packageName = morpheMusic)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.openResult()
        until("the first open waiting on the app") { answers.subscriptionCount.value == 1 }
        action(model, answers, effects, playback)
    }

    @Test
    fun aSongPastedAsNowPlayingSharesItFillsInItsNameRatherThanItsSearch() {
        // The lookup waits till the test has looked, as once it's done the field shows what it found.
        val looked = CountDownLatch(1)
        fake.handler = { request ->
            looked.await(10, TimeUnit.SECONDS)
            FakeSpotify.html(request, "")
        }
        val model = model()
        model.pasteLink("Moon by Luna\nhttps://www.google.com/search?q=Moon+by+Luna")
        assertEquals("Moon by Luna", model.uiState.linkText)
        looked.countDown()
        until("looked the pasted song up") { !model.uiState.isLoading }
    }

    @Test
    fun openingAgainCancelsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, _ ->
        model.openResult()
        idle()
        until("only the new open waiting") { answers.subscriptionCount.value == 1 }
        assertTrue(answers.tryEmit(null))
        until("opened once") { effects.isNotEmpty() }
        assertEquals(1, effects.size)
    }

    @Test
    fun playingCancelsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, playback ->
        model.playResult()
        idle()
        // The Play request checks the session before opening the player. The previous Open was canceled.
        assertEquals(1, answers.subscriptionCount.value)
        assertNull(model.uiState.player)
        assertTrue(answers.tryEmit(null))
        until("the app asked to play") { playback.songsAsked.isNotEmpty() }
        assertEquals(1, playback.songsAsked.size)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun openingTheOriginalCancelsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, _ ->
        model.openOriginal()
        until("the old open stopped") { answers.subscriptionCount.value == 0 }
        assertEquals(listOf(ytLink), effects.filterIsInstance<Effect.Open>().map { it.url })
    }

    @Test
    fun closedWithNoAppPickedTheLinkIsReadyForTheAppPickedForLinksMeanwhile() {
        // Shared from the app links go to, a song asks where else to open it.
        prefs().edit().putString("default_target", "SPOTIFY").putBoolean("links_in_crosstune", false).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Made Up Song", "Made Up Band · Song · 2001")) }
        val model = model()
        model.resolveIncoming("https://open.spotify.com/track/0madeUpTrackId0000000a")
        model.refreshSystemState()
        until("the apps to open it in") { model.uiState.showDestinationPicker }
        // Meanwhile links go to another app, picked in another window, which nothing's found for while the apps show.
        val ytMusic = Destination.Service(MusicService.YOUTUBE_MUSIC)
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        model.refreshSystemState()
        idle()
        assertEquals(ytMusic, model.uiState.resultDestination)
        assertNull(model.uiState.destinationUrls[ytMusic])
        // Closed with none picked, the card's app has its link found, ready to open or share.
        model.dismissDestinationPicker()
        until("the link for the card's app") { model.uiState.destinationUrls[ytMusic] != null }
    }

    @Test
    fun aSongFoundBeforeAndroidSaysWhichAppsThereAreStillAsksWhereToOpenIt() {
        // Shared from the app links go to, the song is found before Android has said which apps are on the phone.
        prefs().edit().putString("default_target", "SPOTIFY").putBoolean("links_in_crosstune", false).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Made Up Tune", "Made Up Group · Song · 1999")) }
        val model = model()
        model.resolveIncoming("https://open.spotify.com/track/0madeUpTrackId0000000b")
        until("the song") { model.uiState.result != null }
        assertFalse(model.uiState.showDestinationPicker)
        // Once it has, the apps to open it in show.
        model.refreshSystemState()
        until("the apps to open it in") { model.uiState.showDestinationPicker }
    }

    @Test
    fun openingTheOriginalClosesTheAppsOfferedForTheLink() {
        // Shared from the app links go to, it would only go back there, so the apps to open it in show.
        prefs().edit().putString("default_target", "SPOTIFY").putBoolean("links_in_crosstune", false).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val model = model()
        model.resolveIncoming("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8")
        model.refreshSystemState()
        until("the apps to open it in") { model.uiState.showDestinationPicker }
        model.openOriginal()
        assertFalse(model.uiState.showDestinationPicker)
    }

    @Test
    fun searchingCancelsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, _ ->
        model.searchResult()
        until("the old open stopped") { answers.subscriptionCount.value == 0 }
        // Only the search opens: the song it was waiting to open doesn't follow it.
        assertTrue(answers.tryEmit(null))
        idle()
        assertEquals(1, effects.size)
        assertTrue(effects.filterIsInstance<Effect.Open>().single().url.contains("/search"))
    }

    @Test
    fun searchingCancelsTheOpenWaitingOnTheAppWhenTheLinkIsAlreadyMade() = recentCardWaitingOnTheApp({ it.openResult() }) { _, _ -> }

    @Test
    fun searchingCancelsThePlayWaitingOnTheAppWhenTheLinkIsAlreadyMade() = recentCardWaitingOnTheApp({ it.playResult() }) { _, playback ->
        assertTrue(playback.songsAsked.isEmpty())
    }

    /** A Recent card whose link is made, with [start]'s Open or Play waiting on the app when Search is pressed. */
    private fun recentCardWaitingOnTheApp(start: (MainViewModel) -> Unit, check: (MainViewModel, FakePlayback) -> Unit) {
        val playback = FakePlayback().apply { access = true }
        val answers = MutableSharedFlow<Following?>(extraBufferCapacity = 1)
        val source = object : PlaybackSource by playback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = answers
        }
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        fake.handler = { FakeSpotify.html(it, "{}", code = 503) }
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band"), mapOf("YOUTUBE_MUSIC" to PreparedLink(ytLink, exact = true, matchingEnabled = true)))
        HistoryStore(prefs()).add(entry)
        val model = model(playback = source)
        model.refreshSystemState()
        idle()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.showHistoryEntry(entry)
        until("the card ready") { !model.lookingUp }
        assertEquals(ytLink, model.destinationUrl())
        start(model)
        until("waiting on the app") { answers.subscriptionCount.value == 1 }
        model.searchResult()
        until("the wait stopped") { answers.subscriptionCount.value == 0 }
        assertTrue(answers.tryEmit(null))
        idle()
        // Only the search opens, and the link made before stays without another lookup.
        assertTrue(effects.filterIsInstance<Effect.Open>().single().url.contains("/search"))
        assertFalse(model.lookingUp)
        assertEquals(ytLink, model.destinationUrl())
        assertTrue(fake.requestedUrls.none { "music.youtube.com" in it })
        check(model, playback)
    }

    @Test
    fun searchingDuringAnOpensOwnLookupLeavesTheCardReady() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") check(release.await(10, TimeUnit.SECONDS))
            FakeSpotify.html(request, "{}", code = 503)
        }
        // An older matcher found this, so the card and Open each look it up again.
        val older = PreparedLink(ytLink, exact = true, matchingEnabled = true, olderMatcher = 1)
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band"), mapOf("YOUTUBE_MUSIC" to older))
        HistoryStore(prefs()).add(entry)
        val model = model()
        try {
            model.showHistoryEntry(entry)
            until("the card's lookup started") { model.uiState.isMatching }
            model.openResult()
            until("Open's lookup started") { model.uiState.isMatching }
            model.searchResult()
            // The Open stopped with its lookup, and the card has its link, so nothing is left matching.
            assertFalse(model.lookingUp)
            assertFalse(model.uiState.isMatching)
            assertEquals(older, model.uiState.destinationUrls[model.uiState.resultDestination])
        } finally {
            release.countDown()
        }
    }

    @Test
    fun searchingDuringTheMatchAfterAPlayThatCannotStartLeavesTheMatchRunning() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") {
                asked.incrementAndGet()
                check(release.await(10, TimeUnit.SECONDS))
                FakeSpotify.html(request, recentRecordings("live0000000" to "The Album"))
            } else FakeSpotify.html(request, "{}", code = 503)
        }
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band", album = "The Album"))
        HistoryStore(prefs()).add(entry)
        val model = model()
        model.refreshSystemState()
        idle()
        try {
            // YouTube Music isn't on the phone, so Play can't start here, and the card matches instead.
            model.showHistoryEntry(entry, play = true)
            until("the match asked YouTube Music") { asked.get() == 1 }
            model.searchResult()
            assertTrue(model.lookingUp)
            release.countDown()
            until("the match ended") { !model.lookingUp }
            // Asked once: Search didn't start the match over.
            assertEquals(1, asked.get())
            assertEquals("https://music.youtube.com/watch?v=live0000000", model.destinationUrl())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun searchingACardLeftWithoutALinkMakesItsLink() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "music.youtube.com") {
                check(release.await(10, TimeUnit.SECONDS))
                FakeSpotify.html(request, recentRecordings("live0000000" to "The Album"))
            } else FakeSpotify.html(request, "{}", code = 503)
        }
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band", album = "The Album"))
        HistoryStore(prefs()).add(entry)
        val model = model()
        try {
            model.showHistoryEntry(entry)
            until("the match started") { model.uiState.isMatching }
            // Opening the original stops the match, so the card has no link and nothing is making one.
            model.openOriginal()
            idle()
            assertFalse(model.lookingUp)
            assertNull(model.destinationUrl())
            model.searchResult()
            assertTrue(model.lookingUp)
            release.countDown()
            until("the link made for Copy and Share") { model.destinationUrl() == "https://music.youtube.com/watch?v=live0000000" }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun searchingBeforeAndroidSaysWhatsOnThePhoneStillMakesTheLinkToShare() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        // Android's look at apps held, so a song from Recent waits on it to know whether it can play.
        val model = model(systemDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        })
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        val link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1")
        model.showHistoryEntry(HistoryEntry(link, MusicMetadata("Track", "Band")), play = true)
        idle()
        assertNull(model.destinationUrl())
        model.searchResult()
        idle()
        assertTrue(effects.filterIsInstance<Effect.Open>().single().url.contains("search"))
        // Copy and Share still have the song's link, though the wait that was to make it is over.
        until("the link made") { model.destinationUrl() != null }
    }

    @Test
    fun aSongOpenedFromItsShortcutInRecentLeavesSettings() {
        val link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1")
        HistoryStore(prefs()).add(HistoryEntry(link, MusicMetadata("Track", "Band")))
        val model = model()
        assertEquals(listOf(link.url), model.uiState.history.map { it.link.url })
        model.openRecent(link.url)
        assertTrue(model.uiState.leaveSettings)
    }

    @Test
    fun aVideoFromTheWidgetGoingStraightToItsAppOpensAsItselfThereAndStopsTheOpenAlreadyWaiting() {
        // Straight to the app: the widget's ▶ hands the song off, with nothing left here to finish after it.
        prefs().edit().putBoolean("links_in_crosstune", false).commit()
        val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(MusicService.YOUTUBE, ItemType.TRACK, "dQw4w9WgXcQ", url), MusicMetadata("Saved", "Band")))
        pendingOpen { model, answers, effects, _ ->
            val asked = fake.requestedUrls.size
            model.openRecent(url)
            assertTrue(model.uiState.handingOff)
            until("the open waiting before stopped") { answers.subscriptionCount.value == 0 }
            until("the video opened") { effects.isNotEmpty() }
            // YouTube Music plays the same videos, so it opens as itself there, not as a search for its name.
            assertEquals(listOf("https://music.youtube.com/watch?v=dQw4w9WgXcQ"), effects.filterIsInstance<Effect.Open>().map { it.url })
            assertEquals(asked, fake.requestedUrls.size)
        }
    }

    @Test
    fun copyKeepsTheSameYouTubeVideoOrUsesThePreparedAndFallbackLinks() {
        val target = Destination.Service(MusicService.YOUTUBE_MUSIC)
        prefs().edit().putString("default_target", target.key).commit()
        val model = model(lookAhead = false)
        val original = "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"
        val source = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "4uLU6hMCjMI75M1A2tKUQC", original)
        val search = "https://music.youtube.com/search?q=Hush+Band"
        fun show(link: MusicLink, prepared: PreparedLink) {
            model.showHistoryEntry(HistoryEntry(link, song, mapOf(target.key to prepared)))
            idle()
        }

        assertNull(model.destinationUrl())
        show(source, PreparedLink("$ytLink&si=tracking", exact = true, matchingEnabled = true))
        assertFalse(model.uiState.resultMissing)
        assertEquals(ytLink, model.destinationUrl())

        val notFound = PreparedLink(search, exact = false, matchingEnabled = true)
        show(source, notFound)
        assertTrue(model.uiState.resultMissing)
        assertEquals(original, model.destinationUrl())
        model.selectNotFoundAction(NotFoundAction.SEARCH)
        assertEquals(search, model.destinationUrl())

        model.selectNotFoundAction(NotFoundAction.ASK)
        val named = MusicLinks.recognizedSong(song).url
        show(MusicLink(null, ItemType.TRACK, named, named), notFound)
        assertTrue(model.uiState.resultMissing)
        assertEquals(search, model.destinationUrl())

        val video = MusicLink(MusicService.YOUTUBE, ItemType.TRACK, "sPmul8b17AU", "https://www.youtube.com/watch?v=sPmul8b17AU")
        val differentVideo = "https://music.youtube.com/watch?v=VDuDQNkSC6g"
        show(video, PreparedLink(differentVideo, exact = true, matchingEnabled = true))
        assertEquals(ytLink, model.destinationUrl())
    }

    @Test
    fun choosingAnotherAppStopsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, _ ->
        model.selectResultDestination(model.uiState.destinations.first { it != model.uiState.resultDestination })
        until("the old open stopped") { answers.subscriptionCount.value == 0 }
        assertTrue(effects.isEmpty())
    }

    @Test
    fun anUncheckedRecentCardShowsBeforeTheAlbumAnswers() = withHeldRecentAlbum { model, entry, release, _ ->
        assertEquals(entry.metadata, model.uiState.result)
        assertFalse(model.uiState.isLoading)
        assertFalse(model.uiState.isMatching)
        release.countDown()
        until("the album on the card and in Recent") { !model.lookingUp }
        assertEquals(entry.metadata.copy(album = "The Album"), model.uiState.result)
        assertEquals(model.uiState.result, model.uiState.history.single().metadata)
        assertTrue(HistoryStore(prefs()).load().single().albumChecked)
    }

    @Test
    fun searchingAnUncheckedRecentCardStillPreparesItsLinkAfterTheAlbumChanges() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val freshId = "live0000000"
        withHeldRecentAlbum(other = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, recentRecordings(freshId to "The Album"))
            else FakeSpotify.html(request, "{}", code = 503)
        }) { model, _, release, _ ->
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            model.searchResult()
            idle()
            assertEquals(1, effects.size)
            assertTrue(effects.filterIsInstance<Effect.Open>().single().url.contains("/search"))
            assertNull(model.uiState.result?.album)
            release.countDown()
            until("the album answered and destination preparation finished") { model.uiState.result?.album == "The Album" && !model.lookingUp }
            val fresh = "https://music.youtube.com/watch?v=$freshId"
            assertEquals(fresh, model.destinationUrl())
            assertEquals(fresh, HistoryStore(prefs()).load().single().destinationLinks["YOUTUBE_MUSIC"]?.url)
            assertEquals(1, effects.size)
        }
    }

    @Test
    fun searchingACardWhoseLinkIsAlreadyMadeDoesNotLookItUpAgain() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        // An older matcher found this. YouTube Music doesn't answer now, so the card keeps it, to be looked up again next time.
        fake.handler = { FakeSpotify.html(it, "{}", code = 503) }
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val older = PreparedLink(ytLink, exact = true, matchingEnabled = true, olderMatcher = 1)
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band", album = "The Album"), mapOf("YOUTUBE_MUSIC" to older))
        HistoryStore(prefs()).add(entry)
        val model = model()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.showHistoryEntry(entry)
        until("the card's link was made") { !model.lookingUp && model.uiState.resultDestination in model.uiState.destinationUrls }
        val made = model.uiState.destinationUrls.getValue(model.uiState.resultDestination)
        assertEquals(older, made)
        val asked = fake.requestedUrls.count { "music.youtube.com" in it }
        assertTrue(asked > 0)
        model.searchResult()
        assertFalse(model.uiState.isMatching)
        assertFalse(model.lookingUp)
        idle()
        assertTrue(effects.filterIsInstance<Effect.Open>().single().url.contains("/search"))
        assertEquals(asked, fake.requestedUrls.count { "music.youtube.com" in it })
        assertEquals(made, model.uiState.destinationUrls[model.uiState.resultDestination])
    }

    @Test
    fun anUncheckedRecentCardCanShareTheOriginalLinkWhileItsAlbumIsHeld() {
        prefs().edit().putString("default_target", "DEEZER").commit()
        withHeldRecentAlbum { model, entry, _, _ ->
            assertEquals(entry.link.url, model.destinationUrl())
        }
    }

    @Test
    fun anUncheckedRecentCardCanUseItsSavedMatchWhileOffline() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val saved = PreparedLink(ytLink, exact = true, matchingEnabled = true)
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band"), mapOf("YOUTUBE_MUSIC" to saved), albumChecked = false)
        HistoryStore(prefs()).add(entry)
        val model = model()
        model.connectionChanged(online = false)
        model.showHistoryEntry(entry)
        idle()
        assertEquals(entry.metadata, model.uiState.result)
        assertEquals(ytLink, model.destinationUrl())
        assertFalse(model.lookingUp)
        assertTrue(fake.requestedUrls.none { it == "https://api.deezer.com/track/123" })
    }

    @Test
    fun aLateRecentAlbumDoesNotReplaceTheNewerCard() = withHeldRecentAlbum { model, entry, release, finished ->
        val next = HistoryEntry(checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/456")), MusicMetadata("Next", "Band"))
        model.showHistoryEntry(next)
        release.countDown()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        idle()
        assertEquals(next.link, model.uiState.link)
        assertEquals(next.metadata, model.uiState.result)
        assertEquals(entry, HistoryStore(prefs()).load().single())
    }

    @Test
    fun aFailedRecentAlbumCheckLeavesTheCardAndCanBeTriedAgain() = withHeldRecentAlbum(code = 503) { model, entry, release, _ ->
        assertEquals(entry.metadata, model.uiState.result)
        assertFalse(model.uiState.isLoading)
        release.countDown()
        until("the failed album check finished") { !model.lookingUp }
        assertEquals(entry.metadata, model.uiState.result)
        assertFalse(model.uiState.isLoading)
        assertNull(model.uiState.error)
        assertEquals(entry, HistoryStore(prefs()).load().single())
        assertEquals(ytLink, model.destinationUrl())
        model.clear()
        assertNull(model.uiState.result)
        model.showHistoryEntry(model.uiState.history.single())
        until("the reopened card checked its album again") { !model.lookingUp }
        assertEquals(2, fake.requestedUrls.count { it == "https://api.deezer.com/track/123" })
        assertEquals(entry.metadata, model.uiState.result)
        assertNull(model.uiState.error)
        assertFalse(HistoryStore(prefs()).load().single().albumChecked)
    }

    @Test
    fun aRecentAlbumCheckThatFindsNoAlbumKeepsTheSavedMatch() = withHeldRecentAlbum(album = "") { model, entry, release, _ ->
        release.countDown()
        until("the album check finished") { !model.lookingUp }
        assertNull(model.uiState.result?.album)
        assertEquals(entry.copy(albumChecked = true), HistoryStore(prefs()).load().single())
    }

    @Test
    fun aRecentAlbumCheckRestoresTheLatestMatchForItsOwnLinkNotTheNewestEntry() {
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        withHeldRecentAlbum(album = "") { model, entry, release, _ ->
            val anotherUrl = "https://music.youtube.com/watch?v=other000000"
            val another = HistoryEntry(
                checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/456")),
                MusicMetadata("Another", "Band"),
                mapOf("YOUTUBE_MUSIC" to PreparedLink(anotherUrl, exact = true, matchingEnabled = true))
            )
            val recent = HistoryStore(prefs())
            val latest = "https://music.youtube.com/watch?v=latest00000"
            recent.remember(entry.link.url, "YOUTUBE_MUSIC", PreparedLink(latest, exact = true, matchingEnabled = true))
            recent.add(another)
            release.countDown()
            until("the album check finished") { !model.lookingUp }
            assertEquals(another, model.uiState.history.first())
            assertEquals(entry.metadata, model.uiState.result)
            assertEquals(latest, model.destinationUrl())
        }
    }

    @Test
    fun aRecentAlbumCheckCanFinishTheCardAfterRecentWasCleared() = withHeldRecentAlbum { model, _, release, _ ->
        model.clearHistory()
        release.countDown()
        until("the album check finished") { !model.lookingUp }
        assertEquals("The Album", model.uiState.result?.album)
        assertTrue(model.uiState.history.isEmpty())
        assertTrue(HistoryStore(prefs()).load().isEmpty())
    }

    @Test
    fun aRecentSongSetToPlayRightAwayPlaysOnceWhenItsAlbumAnswers() = playRecentAlbum(tapPlay = false)

    @Test
    fun tappingPlayOnTheSavedCardDoesNotPlayAgainWhenTheAlbumAnswers() = playRecentAlbum(tapPlay = true)

    @Test
    fun aFreshRecentMatchPlaysTheRecordingOnTheAlbumThatJustArrived() = playRecentRecording(savedStudio = false, tapOpen = false)

    @Test
    fun playingARecentSongMatchesAgainWhenItsSavedLinkPredatesTheAlbum() = playRecentRecording(savedStudio = true, tapOpen = false)

    @Test
    fun openingARecentSongMatchesAgainWhenItsSavedLinkPredatesTheAlbum() = playRecentRecording(savedStudio = true, tapOpen = true)

    @Test
    fun aRecentAlbumDoesNotReuseAnAlbumlessLookupFromTheMatcherCache() {
        val oldSearch = FakeSpotify().apply {
            handler = { FakeSpotify.html(it, recentRecordings(ytLink.substringAfter("v=") to "Studio")) }
        }
        val cache = LookupCache(File(app.cacheDir, "lookups.json"), Dispatchers.Unconfined)
        val matcher = ExactMatcher(oldSearch.client(), ioDispatcher = Dispatchers.Unconfined, cache = cache)
        // The same source link was matched before it had an album.
        val source = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val saved = runBlocking { matcher.lookup(MusicService.YOUTUBE_MUSIC, MusicMetadata("Remember", "Band"), link = source) }
        assertEquals(ExactMatcher.Match.Found(ytLink), saved.match)
        playRecentRecording(savedStudio = false, tapOpen = false, matchCache = cache)
    }

    private fun playRecentRecording(savedStudio: Boolean, tapOpen: Boolean, matchCache: LookupCache? = null) {
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val playback = FakePlayback()
        val studio = PreparedLink(ytLink, exact = true, matchingEnabled = true)
        val links = if (savedStudio) mapOf("YOUTUBE_MUSIC" to studio, "YOUTUBE" to studio) else emptyMap()
        val liveAlbum = "Live at the Hall"
        val liveId = "live0000000"
        val liveUrl = "https://music.youtube.com/watch?v=$liveId"
        withHeldRecentAlbum(playback = playback, play = false, links = links, album = liveAlbum, matchCache = matchCache, other = { request ->
            val body = when (request.url.host) {
                "music.youtube.com" -> recentRecordings(ytLink.substringAfter("v=") to "Studio", liveId to liveAlbum)
                "itunes.apple.com" -> """{"results":[]}"""
                "api.deezer.com" -> """{"data":[]}"""
                else -> "{}"
            }
            FakeSpotify.html(request, body)
        }) { model, entry, release, _ ->
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            if (tapOpen) model.openResult() else model.playResult()
            assertTrue(playback.songsAsked.isEmpty())
            assertTrue(effects.isEmpty())
            assertTrue(fake.requestedUrls.none { "youtubei/v1/search" in it })
            release.countDown()
            until("the destination action finished") {
                !model.lookingUp && if (tapOpen) effects.isNotEmpty() else playback.songsAsked.isNotEmpty()
            }
            if (tapOpen) {
                assertEquals(listOf(liveUrl), effects.filterIsInstance<Effect.Open>().map { it.url })
                assertTrue(playback.songsAsked.isEmpty())
            } else {
                assertEquals(listOf(entry.metadata.copy(album = liveAlbum) to ytMusic), playback.songsAsked)
                assertEquals(listOf(liveUrl), playback.linksAsked)
            }
            assertEquals(mapOf("YOUTUBE_MUSIC" to studio.copy(url = liveUrl)), HistoryStore(prefs()).load().single().destinationLinks)
        }
    }

    @Test
    fun tappingPlayWhileTheRecentAlbumIsHeldOpensSpotifySearchWhenThereIsNoMatch() = playRecentWithNoSpotifyMatch(tapPlay = true)

    @Test
    fun autoPlayingARecentSongAfterTheAlbumAnswersWithoutASpotifyMatchLeavesSearchOnTheCard() = playRecentWithNoSpotifyMatch(tapPlay = false)

    private fun playRecentWithNoSpotifyMatch(tapPlay: Boolean) {
        val spotify = MusicService.SPOTIFY
        shadowOf(app.packageManager).installPackage(installedApp(spotify.packageName, "Spotify"))
        prefs().edit().putString("default_target", "SPOTIFY").commit()
        val playback = FakePlayback()
        withHeldRecentAlbum(playback = playback, play = !tapPlay, links = emptyMap(), other = { request ->
            val body = if (request.url.host == "labs.api.listenbrainz.org") "[]" else """{"results":[]}"""
            FakeSpotify.html(request, body)
        }) { model, _, release, _ ->
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            assertTrue(model.uiState.canPlayResult)
            if (tapPlay) model.playResult()
            assertTrue(effects.isEmpty())
            release.countDown()
            until("Play finished finding the link") { !model.uiState.playingResult && !model.lookingUp }
            assertFalse(model.uiState.canPlayResult)
            assertNull(model.uiState.player)
            assertTrue(playback.songsAsked.isEmpty())
            val expected = if (tapPlay) listOf("https://open.spotify.com/search/Remember%20Band") else emptyList()
            assertEquals(expected, effects.filterIsInstance<Effect.Open>().map { it.url })
        }
    }

    @Test
    fun openingTheSavedCardsOriginalLinkDoesNotAlsoPlayItInTheDefaultApp() {
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val playback = FakePlayback()
        withHeldRecentAlbum(playback = playback) { model, entry, release, _ ->
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            model.openOriginal()
            // Android can report the destination again after the original app opens.
            model.selectResultDestination(Destination.Service(MusicService.YOUTUBE_MUSIC))
            release.countDown()
            until("the original opened and the saved card filled in") { effects.isNotEmpty() && !model.lookingUp }
            assertEquals(listOf(entry.link.url), effects.filterIsInstance<Effect.Open>().map { it.url })
            assertEquals("The Album", model.uiState.result?.album)
            assertTrue(playback.songsAsked.isEmpty())
        }
    }

    private fun playRecentAlbum(tapPlay: Boolean) {
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").commit()
        val playback = FakePlayback()
        withHeldRecentAlbum(playback = playback, links = emptyMap()) { model, entry, release, _ ->
            if (tapPlay) {
                assertTrue(model.uiState.canPlayResult)
                model.playResult()
            }
            assertTrue(playback.songsAsked.isEmpty())
            release.countDown()
            until("the saved song asked for") { playback.songsAsked.isNotEmpty() && !model.lookingUp }
            // Preparing the link again must not pick up an autoplay request left behind by the tap.
            model.selectResultDestination(Destination.Service(MusicService.YOUTUBE_MUSIC))
            idle()
            val enriched = entry.metadata.copy(album = "The Album")
            assertEquals(listOf(enriched to ytMusic), playback.songsAsked)
            assertEquals(listOf(ytLink), playback.linksAsked)
            assertEquals(enriched, model.uiState.result)
        }
    }

    private fun withHeldRecentAlbum(
        code: Int = 200,
        playback: FakePlayback? = null,
        play: Boolean = playback != null,
        links: Map<String, PreparedLink> = mapOf("YOUTUBE_MUSIC" to PreparedLink(ytLink, exact = true, matchingEnabled = true)),
        album: String = "The Album",
        matchCache: LookupCache? = null,
        other: (Request) -> Response = { request ->
            if (request.url.host == "music.youtube.com") FakeSpotify.html(request, recentRecordings(ytLink.substringAfter("v=") to "The Album"))
            else FakeSpotify.html(request, "{}", code = 503)
        },
        verify: (MainViewModel, HistoryEntry, CountDownLatch, CountDownLatch) -> Unit
    ) {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val entry = HistoryEntry(link, MusicMetadata("Remember", "Band"), links, albumChecked = false)
        HistoryStore(prefs()).add(entry)
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/track/123") {
                arrived.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                FakeSpotify.html(request, """{"title":"Remember","artist":{"name":"Band"},"album":{"title":"$album"}}""", code = code)
            } else {
                other(request)
            }
        }
        val resolverClient = fake.client().apply { dispatcher.idleCallback = Runnable { finished.countDown() } }
        val model = model(playback = playback, resolverClient = resolverClient, matchCache = matchCache)
        try {
            model.refreshSystemState()
            until("the system and Recent loaded") { model.uiState.systemStateKnown && model.uiState.history.isNotEmpty() }
            model.showHistoryEntry(model.uiState.history.single(), play = play)
            idle()
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            verify(model, entry, release, finished)
        } finally {
            release.countDown()
        }
    }

    private fun recentRecordings(vararg recordings: Pair<String, String>): String = recordings.joinToString(",", "{\"contents\":[", "]}") { (id, album) ->
        """{"musicResponsiveListItemRenderer":{
            "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Remember"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Band • $album • 3:00"}]}}}
            ],"playlistItemData":{"videoId":"$id"}
        }}"""
    }

    @Test
    fun cancellingAHandoffStopsTheOpenAlreadyWaitingOnTheApp() = pendingOpen { model, answers, effects, _ ->
        model.cancelHandoff()
        until("the old open stopped") { answers.subscriptionCount.value == 0 }
        assertTrue(effects.isEmpty())
    }

    @Test
    fun whatAnotherBuildOfTheAppPlaysIsNotTakenForTheSongTheAskedAppWasOn() {
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        fun over(playingIn: String): MusicMetadata? {
            val playback = FakePlayback().apply { access = true }
            val model = ytMusicModel(playback)
            playback.onThePhone = Heard.Song(MusicMetadata("Other", "Someone"), null, app = playingIn)
            model.playResult()
            until("the player opened") { model.uiState.player != null }
            return model.uiState.player?.over
        }
        assertEquals("Other", over(ytMusic)?.title)
        // Its own app is on the phone, so Morphe's is another app's song.
        assertNull(over(morpheMusic))
    }

    @Test
    fun withoutItsOwnAppWhatTheTvAppPlaysIsTheSongTheAskedAppWasOn() {
        val tv = MusicService.YOUTUBE_TV
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback, packageName = tv)
        // YouTube's TV app plays YouTube Music's songs, but is no app of its own to pick, so YouTube Music's stands for it.
        assertEquals(Destination.Service(MusicService.YOUTUBE_MUSIC), model.uiState.resultDestination)
        playback.onThePhone = Heard.Song(MusicMetadata("Other", "Someone"), null, app = tv)
        model.playResult()
        until("the player opened") { model.uiState.player != null }
        assertEquals("Other", model.uiState.player?.over?.title)
    }

    @Test
    fun aSongPausedInItsAppIsNotPlayedTillTheAppSaysItPlays() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback, packageName = morpheMusic)
        // Already in its app, paused: it's asked to carry on, and the app says nothing yet.
        appPlays(playback, playing = false, packageName = morpheMusic)
        model.playResult()
        until("carried on") { playback.plays.isNotEmpty() }
        assertEquals(false, model.uiState.player?.played)
        appPlays(playback, packageName = morpheMusic)
        until("played") { model.uiState.player?.played == true }
    }

    @Test
    fun aSongAnotherBuildOfTheAppAskedPlaysIsntTakenForIt() {
        val playback = FakePlayback().apply { access = true }
        // Both builds of YouTube Music are on the phone, and the one asked is the official one.
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        val model = ytMusicModel(playback)
        model.playResult()
        idle()
        assertEquals(ytMusic, playback.songsAsked.single().second)
        // The other build plays the song: not the app asked, so that one's opened on it.
        appPlays(playback, packageName = morpheMusic)
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to ytLink, playback.opened.single())
    }

    @Test
    fun aSongAskedOfItsAppPlaysInThePlayerAndOnlyOpensTheAppWhenItWouldNot() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback, packageName = morpheMusic)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        // Asked, and seen playing: Crosstune stays, in its player.
        model.playResult()
        idle()
        assertEquals(ytLink, playback.linksAsked.single())
        assertEquals("Dakare Ni Kita Onna", model.uiState.player?.song?.title)
        assertTrue(model.uiState.playingResult)
        appPlays(playback, packageName = morpheMusic)
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(effects.isEmpty())
        // Already in its app, paused: it carries on, not asked again.
        model.closePlayer()
        appPlays(playback, playing = false, packageName = morpheMusic)
        model.playResult()
        until("carried on") { playback.plays.isNotEmpty() }
        assertEquals(listOf(true), playback.plays.toList())
        assertEquals(1, playback.songsAsked.size)
        // Asked, never playing: opened on its link, left to come back.
        model.closePlayer()
        playback.playing.value = null
        model.playResult()
        idle()
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(morpheMusic to ytLink, playback.opened.single())
        // And it waits again for the app to play it there, before leaving it.
        assertEquals(0, playback.cameBack)
        appPlays(playback, packageName = morpheMusic)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        // Its app gone, there is no player: the app is opened by the system.
        model.closePlayer()
        playback.playing.value = null
        playback.opens = false
        model.playResult()
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("opened by the system") { effects.isNotEmpty() }
        assertNull(model.uiState.player)
        assertTrue(effects.single() is Effect.Open)
    }

    @Test
    fun aPlayTapOpensSpotifyOnTheSongAndComesBackOnceItPlays() {
        val spotify = MusicService.SPOTIFY.packageName
        val link = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val playback = FakePlayback().apply { access = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(link)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        until("Play offered, with the song's own link") { model.uiState.canPlayResult }
        model.playResult()
        // Spotify plays no song another app asks for, so it's opened on the song's own link.
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(spotify to link, playback.opened.single())
        assertTrue(playback.songsAsked.isEmpty())
        assertEquals(0, playback.cameBack)
        // Left once it plays the song.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
        // Never playing there, as an app signed out, it's left in front, where it says why, with no player.
        model.closePlayer()
        playback.playing.value = null
        playback.opened.clear()
        model.playResult()
        until("opened there again") { playback.opened.isNotEmpty() }
        assertNotNull(model.uiState.player)
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertEquals(1, playback.cameBack)
    }

    @Test
    fun aPlayTapOnASpotifySongWaitsOutTheAdsBeforeIt() {
        val spotify = MusicService.SPOTIFY.packageName
        val link = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val playback = FakePlayback().apply { access = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(link)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        until("Play offered, with the song's own link") { model.uiState.canPlayResult }
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // The free plan plays two ads first, each marked as one, together longer than a song takes to start.
        playback.playsAd = spotify
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        assertNotNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
        // Between the two, Spotify buffers for about a second with nothing marked, as the phone logged.
        playback.playsAd = null
        pass(1_000)
        playback.playsAd = spotify
        pass(30_000)
        assertNotNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
        // Then the song, from its start: left once it plays, with the player on it.
        playback.playsAd = null
        playback.playing.value = Following(PlaybackClock(101, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
        assertEquals(spotify to link, playback.opened.single())
    }

    @Test
    fun aSongStartedAsItsLoadTimeEndsIsStillPlayedOnToBeComeBackTo() {
        val spotify = MusicService.SPOTIFY.packageName
        val link = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val playback = FakePlayback().apply { access = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(link)
        model.resolveTypedInput()
        until("Play offered, with the song's own link") { model.uiState.canPlayResult && !model.uiState.isLoading }
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // No ad, a slow start: the song plays half a second before a song should have started, and is played on after.
        pass(MainViewModel.LOAD_SONG_MS - 500)
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("came back") { playback.cameBack == 1 }
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
    }

    @Test
    fun anAdsPlayingStateSaidUnderTheSongsNameBeforeItsMarkIsntTheSongAfterAPlayTap() {
        val spotify = MusicService.SPOTIFY.packageName
        val link = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val playback = FakePlayback().apply { access = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(link)
        model.resolveTypedInput()
        until("Play offered, with the song's own link") { model.uiState.canPlayResult && !model.uiState.isLoading }
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // As the phone logged: the ad's playing state, said under the song's name, and 0.27 s on, its mark.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
        pass(270)
        playback.playing.value = null
        playback.playsAd = spotify
        pass(30_000)
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
        // Then the song, come back to once it's played on.
        playback.playsAd = null
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("came back") { playback.cameBack == 1 }
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
    }

    /** A Play tap on a Spotify song, which Spotify, playing none another app asks for, is opened on; [before] it, what's set up. */
    private fun playTappedInSpotify(playback: FakePlayback, source: PlaybackSource = playback, before: () -> Unit = {}): MainViewModel {
        val spotify = MusicService.SPOTIFY.packageName
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val model = model(playback = source)
        model.refreshSystemState()
        idle()
        before()
        model.onUrlChange("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8")
        model.resolveTypedInput()
        until("Play offered, with the song's own link") { model.uiState.canPlayResult && !model.uiState.isLoading }
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        return model
    }

    private fun spotifyFollowed(playing: Boolean = true, positionMs: Long = 0) = Following(
        PlaybackClock(positionMs, SystemClock.elapsedRealtime(), playing = playing), "Music", canSeek = true, appPackage = MusicService.SPOTIFY.packageName
    )

    @Test
    fun aSongOnlyShownAfterAPlayTapIsntComeBackToUntilItPlays() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        // Spotify shows the song, not playing yet, for longer than it takes one that plays to be come back to.
        playback.playing.value = spotifyFollowed(playing = false)
        pass(2 * SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
        playback.playing.value = spotifyFollowed()
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("came back") { playback.cameBack == 1 }
    }

    @Test
    fun leavingSpotifyForHomeBeforeTheSongStartsDoesNotBringCrosstuneOverTheLauncher() {
        val playback = FakePlayback().apply { access = true }
        val media = MediaSessionPlayback(app)
        val source = object : PlaybackSource by playback {
            override fun lockCount() = media.lockCount()
        }
        val model = playTappedInSpotify(playback, source)
        pass(2_300)
        app.sendBroadcast(Intent(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS).putExtra("reason", "homekey"))
        idle()
        playback.playing.value = spotifyFollowed()
        playsOn()
        idle()
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
        assertFalse(model.uiState.playingResult)
    }

    @Test
    fun aLockAndUnlockDuringTheAdsBeforeASpotifySongBringsNothingBack() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        playback.playsAd = MusicService.SPOTIFY.packageName
        pass(START_SONG_MS + 1_000)
        until("waiting out the ad") { !model.uiState.playingResult }
        playback.unlocked = false
        playback.unlocked = true
        playback.playsAd = null
        playback.playing.value = spotifyFollowed()
        playsOn()
        idle()
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
    }

    @Test
    fun aSongPausedJustAfterItStartsAfterAPlayTapIsStillComeBackTo() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        // It plays, and half a second on it's paused, by the user or a call: still the song, with no ad.
        playback.playing.value = spotifyFollowed()
        pass(500)
        playback.playing.value = spotifyFollowed(playing = false)
        pass(SONG_HELD_MS - 501)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("came back") { playback.cameBack == 1 }
        // And the player stays on it, paused as long as it is.
        pass(START_SONG_MS + MainViewModel.ADS_MS)
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
    }

    @Test
    fun aSongPausedBeforeCrosstuneComesBackAfterAPlayTapStaysPaused() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        playback.playing.value = spotifyFollowed()
        pass(500)
        playback.playing.value = spotifyFollowed(playing = false)
        pass(SONG_HELD_MS - 500)
        until("came back") { playback.cameBack == 1 }
        // Paused by the user while Spotify was in front, not by Crosstune coming back over it: it's left paused.
        pass(START_MS)
        assertEquals(0, playback.resumeAttempts)
    }

    /** A session update at the last look before the return, or at the moment the return is requested. */
    private fun aroundTheReturn(
        playback: FakePlayback, beforeReturn: () -> Unit = {}, atReturn: () -> Unit = {}
    ): PlaybackSource = object : PlaybackSource by playback {
        private var looked = false

        override fun matching(song: MusicMetadata): List<PlaybackMatch> {
            if (!looked) beforeReturn()
            looked = true
            return playback.matching(song)
        }

        override fun comesBack() {
            atReturn()
            playback.comesBack()
        }
    }

    private fun cameBackOverSpotify(playback: FakePlayback, source: PlaybackSource = playback) {
        playTappedInSpotify(playback, source)
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("came back") { playback.cameBack == 1 }
    }

    @Test
    fun aSongPausedBeforeCrosstuneAsksToComeBackStaysPaused() {
        val playback = FakePlayback().apply { access = true }
        val paused = spotifyFollowed(playing = false, positionMs = 500)
        cameBackOverSpotify(playback, aroundTheReturn(playback, beforeReturn = { playback.playing.value = paused }))
        assertEquals(paused, playback.playing.value)
        pass(START_MS)
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun anAppAlreadyStoppedByTheFirstLookAfterTheReturnPlaysAgain() {
        val playback = FakePlayback().apply { access = true }
        cameBackOverSpotify(playback, aroundTheReturn(playback, atReturn = { playback.playing.value = spotifyFollowed(playing = false, positionMs = 200) }))
        idle()
        assertEquals(listOf(true), playback.plays)
    }

    @Test
    fun aSongStillLoadingByTheFirstLookAfterTheReturnThatThenStopsPlaysAgain() {
        val playback = FakePlayback().apply { access = true }
        val loading = spotifyFollowed(playing = false).copy(loading = true)
        cameBackOverSpotify(playback, aroundTheReturn(playback, atReturn = { playback.playing.value = loading }))
        idle()
        assertEquals(0, playback.resumeAttempts)
        playback.playing.value = spotifyFollowed(positionMs = 300)
        idle()
        playback.playing.value = spotifyFollowed(playing = false, positionMs = 400)
        idle()
        assertEquals(listOf(true), playback.plays)
    }

    @Test
    fun anAdAtTheLastLookBeforeTheReturnIsntAPause() {
        val playback = FakePlayback().apply { access = true }
        val ad = spotifyFollowed(playing = false).copy(ad = true)
        cameBackOverSpotify(playback, aroundTheReturn(playback, beforeReturn = { playback.playing.value = ad }))
        assertEquals(0, playback.resumeAttempts)
        playback.playing.value = spotifyFollowed(positionMs = 300)
        idle()
        playback.playing.value = spotifyFollowed(playing = false, positionMs = 400)
        idle()
        assertEquals(listOf(true), playback.plays)
    }

    @Test
    fun anotherAppPausedOnTheSongAtTheLastLookIsntTheAppsPause() {
        val playback = FakePlayback().apply { access = true }
        playback.appPlaying[ytMusic] = MutableStateFlow(spotifyFollowed(playing = false).copy(appPackage = ytMusic))
        val source = aroundTheReturn(playback, beforeReturn = { playback.playing.value = null }, atReturn = { playback.playing.value = spotifyFollowed() })
        cameBackOverSpotify(playback, source)
        playback.playing.value = spotifyFollowed(playing = false)
        idle()
        assertEquals(listOf(true), playback.plays)
        assertEquals(listOf(MusicService.SPOTIFY.packageName), playback.playedApps)
    }

    @Test
    fun anotherSessionPausedOnTheSongAtTheLastLookDoesNotSuppressRecovery() {
        val playback = FakePlayback().apply { access = true }
        val source = aroundTheReturn(playback, beforeReturn = { playback.playing.value = null }, atReturn = { playback.playing.value = spotifyFollowed() })
        playTappedInSpotify(playback, source)
        playback.playing.value = spotifyFollowed()
        // Give the primary session its number before the other session reports its match.
        playback.matching(MusicMetadata("Never Gonna Give You Up", "Rick Astley"))
        playback.extraSessions += MutableStateFlow(spotifyFollowed(playing = false).copy(session = 1))
        playsOn()
        until("came back") { playback.cameBack == 1 }
        playback.playing.value = spotifyFollowed(playing = false)
        idle()
        assertEquals(listOf(true), playback.plays)
        assertEquals(listOf(0), playback.playedSessions)
    }

    @Test
    fun aPauseInAnotherBuildIsTheAppsWhenTheAppAskedForIsntInstalled() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val source = aroundTheReturn(playback, beforeReturn = { appPlays(playback, playing = false, packageName = morpheMusic) })
        val model = ytMusicModel(source, packageName = morpheMusic)
        model.selectResultDestination(Destination.Service(MusicService.YOUTUBE_MUSIC))
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic, playback.opened.single().first)
        appPlays(playback, packageName = morpheMusic)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        assertNoWatchAfterPause(playback, morpheMusic)
    }

    @Test
    fun aPauseInAnotherBuildIsntTheAppsWhenTheAppAskedForIsInstalled() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val source = aroundTheReturn(playback, beforeReturn = {
            shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
            appPlays(playback, playing = false, packageName = morpheMusic)
        }, atReturn = { appPlays(playback, packageName = morpheMusic) })
        val model = ytMusicModel(source, packageName = morpheMusic)
        model.selectResultDestination(Destination.Service(MusicService.YOUTUBE_MUSIC))
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic, playback.opened.single().first)
        appPlays(playback, packageName = morpheMusic)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        appPlays(playback, playing = false, packageName = morpheMusic)
        idle()
        assertEquals(listOf(true), playback.plays)
    }

    private fun assertNoWatchAfterPause(playback: FakePlayback, packageName: String) {
        assertEquals(false, playback.playing.value?.clock?.playing)
        // Even if the user plays and pauses it again, the return didn't stop the song.
        appPlays(playback, packageName = packageName)
        idle()
        appPlays(playback, playing = false, packageName = packageName)
        idle()
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun aMarkedAdAfterTheSongPlayedIsNotRetried() {
        val playback = FakePlayback().apply { access = true }
        cameBackOverSpotify(playback)
        playback.playsAd = MusicService.SPOTIFY.packageName
        playback.playing.value = null
        idle()
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun aSongLetGoOfAfterItPlayedIsNotRetriedWithoutItsSession() {
        val playback = FakePlayback().apply { access = true }
        cameBackOverSpotify(playback)
        playback.playing.value = null
        idle()
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun aPauseASecondAfterCrosstuneComesBackStillLooksLikeTheAppsStop() {
        val playback = FakePlayback().apply { access = true }
        cameBackOverSpotify(playback)
        pass(1_000)
        playback.playing.value = spotifyFollowed(playing = false, positionMs = 1_000)
        idle()
        assertEquals(listOf(true), playback.plays)
    }

    @Test
    fun aPauseStaysPausedWhenCrosstuneCannotComeBackByItselfOrLeftTheAppInFront() {
        val noOverlay = FakePlayback().apply { access = true; comesBackByItself = false }
        val model = playTappedInSpotify(noOverlay)
        noOverlay.playing.value = spotifyFollowed()
        playsOn()
        until("done playing it") { !model.uiState.playingResult }
        assertEquals(1, noOverlay.cameBack)
        pass(500)
        noOverlay.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(0, noOverlay.resumeAttempts)

        val inFront = FakePlayback().apply { access = true; canPlaySongs = false }
        val frontOnly = object : PlaybackSource by inFront {
            override fun playsOnlyInFront(app: String) = true
        }
        val frontModel = ytMusicModel(frontOnly)
        frontModel.playResult()
        until("opened there") { inFront.opened.isNotEmpty() }
        assertFalse(frontModel.uiState.coveringApp)
        appPlays(inFront)
        playsOn()
        until("done playing it") { !frontModel.uiState.playingResult }
        pass(500)
        appPlays(inFront, playing = false)
        idle()
        assertEquals(0, inFront.resumeAttempts)
    }

    @Test
    fun anAppSeenToKeepPlayingBehindCrosstuneIsLeftPausedOnLaterPlays() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("came back first") { playback.cameBack == 1 }
        pass(START_MS)
        assertEquals(0, playback.resumeAttempts)
        model.closePlayer()
        playback.playing.value = null
        model.playResult()
        until("opened again") { playback.opened.size == 2 }
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("came back second") { playback.cameBack == 2 }
        pass(500)
        playback.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(0, playback.resumeAttempts)

        // Never playing during the watch does not prove background playback.
        val neverPlayed = FakePlayback().apply { access = true }
        val loading = spotifyFollowed(playing = false).copy(loading = true)
        val loadingModel = playTappedInSpotify(neverPlayed, aroundTheReturn(neverPlayed, beforeReturn = { neverPlayed.playing.value = loading }))
        neverPlayed.playing.value = spotifyFollowed()
        playsOn()
        until("came back while loading") { neverPlayed.cameBack == 1 }
        pass(MainViewModel.LOAD_SONG_MS)
        assertEquals(0, neverPlayed.resumeAttempts)
        loadingModel.closePlayer()
        neverPlayed.playing.value = null
        loadingModel.playResult()
        until("opened after timeout") { neverPlayed.opened.size == 2 }
        neverPlayed.playing.value = spotifyFollowed()
        playsOn()
        until("came back after timeout") { neverPlayed.cameBack == 2 }
        neverPlayed.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(listOf(true), neverPlayed.plays)

        // Dropping the session right after return does not prove background playback either.
        val dropped = FakePlayback().apply { access = true }
        val droppedModel = playTappedInSpotify(dropped)
        dropped.playing.value = spotifyFollowed()
        playsOn()
        until("came back before drop") { dropped.cameBack == 1 }
        dropped.playing.value = null
        idle()
        assertEquals(0, dropped.resumeAttempts)
        droppedModel.closePlayer()
        droppedModel.playResult()
        until("opened after drop") { dropped.opened.size == 2 }
        dropped.playing.value = spotifyFollowed()
        playsOn()
        until("came back after drop") { dropped.cameBack == 2 }
        dropped.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(listOf(true), dropped.plays)

        // Locking the phone during the watch does not prove background playback either.
        val lockedDuring = FakePlayback().apply { access = true }
        val lockedModel = playTappedInSpotify(lockedDuring)
        lockedDuring.playing.value = spotifyFollowed()
        playsOn()
        until("came back before lock") { lockedDuring.cameBack == 1 }
        lockedDuring.unlocked = false
        pass(START_MS)
        assertEquals(0, lockedDuring.resumeAttempts)
        lockedDuring.unlocked = true
        lockedModel.closePlayer()
        lockedDuring.playing.value = null
        lockedModel.playResult()
        until("opened after unlock") { lockedDuring.opened.size == 2 }
        lockedDuring.playing.value = spotifyFollowed()
        playsOn()
        until("came back after unlock") { lockedDuring.cameBack == 2 }
        lockedDuring.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(listOf(true), lockedDuring.plays)
    }

    @Test
    fun anAppAlreadyPlayingBehindCrosstuneIsLeftPausedAfterOpeningANewSong() {
        val spotify = MusicService.SPOTIFY.packageName
        val already = FakePlayback().apply { access = true }
        playTappedInSpotify(already) { already.onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = spotify) }
        already.playing.value = spotifyFollowed()
        playsOn()
        until("came back") { already.cameBack == 1 }
        pass(500)
        already.playing.value = spotifyFollowed(playing = false, positionMs = 500)
        idle()
        assertEquals(0, already.resumeAttempts)

        // When only a patched build is installed, its background play counts for the service.
        val buildOnly = FakePlayback().apply {
            access = true
            canPlaySongs = false
            onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = morpheMusic)
        }
        val buildModel = ytMusicModel(buildOnly, packageName = morpheMusic)
        buildModel.selectResultDestination(Destination.Service(MusicService.YOUTUBE_MUSIC))
        buildModel.playResult()
        until("opened build") { buildOnly.opened.isNotEmpty() }
        appPlays(buildOnly, packageName = morpheMusic)
        playsOn()
        until("came back over build") { buildOnly.cameBack == 1 }
        appPlays(buildOnly, playing = false, packageName = morpheMusic)
        idle()
        assertEquals(0, buildOnly.resumeAttempts)

        // When the official app is installed, another build playing does not mark that build for it.
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        val both = FakePlayback().apply {
            access = true
            canPlaySongs = false
            onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = morpheMusic)
        }
        val bothModel = ytMusicModel(both)
        bothModel.playResult()
        until("opened official") { both.opened.size == 1 }
        bothModel.closePlayer()
        both.onThePhone = null
        shadowOf(app.packageManager).removePackage(ytMusic)
        bothModel.playResult()
        until("opened fallback build") { both.opened.size == 2 }
        appPlays(both, packageName = morpheMusic)
        playsOn()
        until("came back over fallback build") { both.cameBack == 1 }
        appPlays(both, playing = false, packageName = morpheMusic)
        idle()
        assertEquals(listOf(true), both.plays)

        // While covering an app, what plays under the cover isn't playing in the background behind Crosstune.
        val covered = FakePlayback().apply { access = true; canPlaySongs = false }
        var frontOnly = true
        val source = object : PlaybackSource by covered {
            override fun playsOnlyInFront(app: String) = frontOnly
        }
        val coveredModel = ytMusicModel(source)
        coveredModel.setCanFloatOverApps(true)
        coveredModel.playResult()
        until("opened covered") { covered.opened.size == 1 }
        assertTrue(coveredModel.uiState.coveringApp)
        covered.onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = ytMusic)
        coveredModel.closePlayer()
        coveredModel.playResult()
        until("opened while still covered") { covered.opened.size == 2 }
        frontOnly = false
        coveredModel.uncover()
        covered.onThePhone = null
        coveredModel.closePlayer()
        coveredModel.playResult()
        until("opened uncovered") { covered.opened.size == 3 }
        appPlays(covered)
        playsOn()
        until("came back uncovered") { covered.cameBack == 1 }
        appPlays(covered, playing = false)
        idle()
        assertEquals(listOf(true), covered.plays)
    }

    @Test
    fun aLockAndUnlockDuringTheLastLookBeforeTheReturnBringsNothingBack() {
        val playback = FakePlayback().apply { access = true }
        val source = aroundTheReturn(playback, beforeReturn = {
            playback.unlocked = false
            playback.unlocked = true
        })
        playTappedInSpotify(playback, source)
        playback.playing.value = spotifyFollowed()
        playsOn()
        assertEquals(0, playback.cameBack)
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun anAdUnderTheSongsNameJustAfterItStartsIsntTheSongAfterAPlayTap() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // It plays, and a moment on an ad starts under the song's name, as YouTube Music's free plan does, with the song
        // waiting at its start.
        appPlays(playback)
        pass(300)
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true, appPackage = ytMusic, ad = true)
        pass(4_700 - 1)
        assertEquals(0, playback.cameBack)
        // Then the song itself, played on for a moment.
        pass(1)
        appPlays(playback)
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("came back") { playback.cameBack == 1 }
    }

    @Test
    fun aSongTheAppGoesOnFromAtOnceIsntLearnedAsTheLinksSongAfterAPlayTap() {
        val spotify = MusicService.SPOTIFY.packageName
        val next = MusicMetadata("Next Song", "Someone Else")
        val playback = FakePlayback().apply { access = true }
        // Spotify's on another song as it's opened.
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = spotify) }
        // It plays the link's song, and half a second on goes on to another, as one it can't play here.
        playback.onThePhone = Heard.Song(MusicMetadata("Never Gonna Give You Up", "Rick Astley"), null, app = spotify)
        pass(500)
        playback.onThePhone = Heard.Song(next, null, app = spotify)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        // Tapped again, with Spotify still on that other song, it isn't taken for the link's.
        model.closePlayer()
        model.playResult()
        until("opened there again") { playback.opened.size == 2 }
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertEquals(1, playback.cameBack)
        assertNull(model.uiState.player)
    }

    @Test
    fun aPlayTapCountsPlaybackOnBothSidesOfTheAdWait() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        pass(11_900)
        playback.playsAd = MusicService.SPOTIFY.packageName
        pass(300)
        playback.playsAd = null
        playback.playing.value = spotifyFollowed()
        pass(999)
        assertEquals(0, playback.cameBack)
        pass(1)
        assertEquals(1, playback.cameBack)
    }

    @Test
    fun aPlayTapCountsTheSongFromItsResumeJustBeforeTheAdWait() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        pass(11_900)
        playback.playsAd = MusicService.SPOTIFY.packageName
        pass(300)
        playback.playsAd = null
        playback.playing.value = spotifyFollowed()
        pass(550)
        playback.playing.value = spotifyFollowed(playing = false)
        pass(50)
        playback.playing.value = spotifyFollowed()
        pass(999)
        assertEquals(0, playback.cameBack)
        pass(1)
        assertEquals(1, playback.cameBack)
    }

    @Test
    fun anotherSongIsNotLearnedForTheLinkAcrossTheAdWaitBoundary() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val green = MusicMetadata("Green Room", "Band")
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        assertEquals("Old Song", model.uiState.player?.over?.title)
        assertTrue(model.uiState.playingResult)

        playback.playsAd = spotify
        pass(12_300)
        playback.playsAd = null
        // The first wait sees the requested song start at 12.3 s, and the user pause it at 12.9 s, late enough to count.
        // It ends at 13 s, before the song's held; the second sees it only paused, never starting.
        playback.playing.value = spotifyFollowed()
        pass(600)
        playback.playing.value = spotifyFollowed(playing = false)
        pass(150)
        until("waiting after the first window") { !model.uiState.playingResult }
        pass(150)
        assertEquals(0, playback.cameBack)
        assertEquals("Old Song", model.uiState.player?.over?.title)
        playback.playing.value = null
        playback.inApp(spotify).value = AppPlays(green, null, session = 7)
        playback.onThePhone = Heard.Song(green, null, app = spotify, session = 7)
        playsOn()
        until("back over the song that held") { playback.cameBack == 1 }
        assertFalse(green in learnedSongNames(model))

        model.closePlayer()
        model.playResult()
        until("opened the link again") { playback.opened.size == 2 }
        pass(START_SONG_MS + 1_000)
        assertEquals(1, playback.cameBack)
        assertNull(model.uiState.player)
    }

    @Test
    fun theFirstOtherwiseNamedSongThatHoldsCanTeachItsLinksName() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val named = MusicMetadata("Blue Window", "The Stars")
        val model = playTappedInSpotify(playback) {
            playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Someone"), null, app = spotify)
        }
        playback.inApp(spotify).value = AppPlays(named, null, session = 7)
        playback.onThePhone = Heard.Song(named, null, app = spotify, session = 7)
        playsOn()
        until("back over the named song") { playback.cameBack == 1 }
        assertEquals(listOf(named), learnedSongNames(model).toList())
    }

    private fun learnedSongNames(model: MainViewModel): Collection<*> =
        (model.playerField("playedAs") as Map<*, *>).values

    /** Spotify, opened on a link, plays [song] under its own name for [ms], and it's paused there. */
    private fun spotifyPlaysThenPauses(playback: FakePlayback, song: MusicMetadata, ms: Long) {
        val spotify = MusicService.SPOTIFY.packageName
        playback.inApp(spotify).value = AppPlays(song, null, session = 7)
        playback.onThePhone = Heard.Song(song, null, app = spotify, session = 7)
        pass(ms)
        playback.inApp(spotify).value = AppPlays(song, null, playing = false, session = 7)
        playback.onThePhone = null
    }

    @Test
    fun aSpotifySongPausedInItsFirstHalfSecondEndsTheWaitWithTheFirstWindow() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val green = MusicMetadata("Green Room", "Band")
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        spotifyPlaysThenPauses(playback, MusicMetadata("Blue Window", "Band"), 400)
        pass(START_SONG_MS)
        // Its 400 ms of play kept nothing else busy: the wait ended with its first window, and Spotify's left as it is.
        assertNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
        // So another song played later isn't come back over.
        playback.inApp(spotify).value = AppPlays(green, null, session = 8)
        playback.onThePhone = Heard.Song(green, null, app = spotify, session = 8)
        pass(SONG_HELD_MS * 2)
        assertEquals(0, playback.cameBack)
        assertFalse(green in learnedSongNames(model))
    }

    @Test
    fun anAdMarkedAfterAnEarlySpotifyPauseIsStillWaitedOut() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val blue = MusicMetadata("Blue Window", "Band")
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        spotifyPlaysThenPauses(playback, blue, 200)
        pass(500)
        // Played again, Spotify marks the ad before it says anything plays under the song's name, and the ad runs past 13 s.
        playback.playsAd = spotify
        pass(START_SONG_MS)
        assertNotNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
        playback.playsAd = null
        playback.inApp(spotify).value = AppPlays(blue, null, session = 7)
        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        playsOn()
        until("back after the ad") { playback.cameBack == 1 }
    }

    @Test
    fun aSpotifySongPausedAfterHalfASecondAcrossTheFirstWindowIsStillComeBackTo() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val blue = MusicMetadata("Blue Window", "Band")
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        playback.playsAd = spotify
        pass(12_500)
        playback.playsAd = null
        pass(100)
        // It plays from 12.6 s, and the user pauses it at 13.2 s: 600 ms of play, though only 200 ms of it in the second wait.
        spotifyPlaysThenPauses(playback, blue, 600)
        playsOn()
        until("back over the paused song") { playback.cameBack == 1 }
        assertNotNull(model.uiState.player)
    }

    @Test
    fun aSpotifySongPausedAcrossTheFirstWindowStillNeedsHalfASecondWhenItPlaysAgain() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        playback.playsAd = spotify
        pass(12_200)
        playback.playsAd = null
        // Plays past the half second, then pauses before the 1 s hold finishes and before the 13 s first window ends.
        playback.playing.value = spotifyFollowed()
        pass(600)
        playback.playing.value = spotifyFollowed(playing = false)
        // Crosses the 13 s boundary while paused into the second wait, then plays only 200 ms before pausing again.
        pass(12_200)
        playback.playing.value = spotifyFollowed()
        pass(200)
        playback.playing.value = spotifyFollowed(playing = false)
        playsOn()
        idle()
        assertEquals(0, playback.cameBack)
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("back after a real play") { playback.cameBack == 1 }
    }

    @Test
    fun aSpotifySongPausedEarlyThenPlayedAgainAcrossTheFirstWindowIsStillComeBackTo() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val blue = MusicMetadata("Blue Window", "Band")
        playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        spotifyPlaysThenPauses(playback, blue, 200)
        // Paused early, then played again near the end of the first window with no ad: the second window finishes its hold.
        pass(12_400)
        playback.inApp(spotify).value = AppPlays(blue, null, session = 7)
        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        pass(400)
        playsOn()
        until("back after playing again") { playback.cameBack == 1 }
    }

    @Test
    fun anotherSessionPausedEarlyOnTheSameSongIsntItsEarlyPause() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        val song = MusicMetadata("Never Gonna Give You Up", "Rick Astley")
        playback.inApp(MusicService.SPOTIFY.packageName).value = AppPlays(song, null)
        playback.playing.value = spotifyFollowed()
        pass(200)
        // Not the session the hold began with: it breaks the hold, but nobody paused the song, and Spotify's still busy.
        playback.playing.value = spotifyFollowed(playing = false).copy(session = 7)
        pass(START_SONG_MS)
        assertNotNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun aSpotifySongPausedEarlyThenPlayedAgainStillWaitsOutTheAdAfterIt() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val blue = MusicMetadata("Blue Window", "Band")
        val model = playTappedInSpotify(playback) { playback.onThePhone = Heard.Song(MusicMetadata("Old Song", "Band"), null, app = spotify) }
        spotifyPlaysThenPauses(playback, blue, 200)
        pass(500)
        // Played again, it's no early pause any more: the ad marked then runs past the first window, and is waited out.
        playback.inApp(spotify).value = AppPlays(blue, null, session = 7)
        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        pass(270)
        playback.playsAd = spotify
        playback.onThePhone = null
        pass(START_SONG_MS)
        assertNotNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
        playback.playsAd = null
        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        playsOn()
        until("back after the ad") { playback.cameBack == 1 }
    }

    @Test
    fun aSpotifyAdPausedBeforeItsMarkCannotFinishTheHold() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback().apply { access = true }
        val blue = MusicMetadata("Blue Window", "Band")
        playTappedInSpotify(playback)
        playback.inApp(spotify).value = AppPlays(blue, null, session = 7)
        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        pass(200)
        // Spotify still names the next song. The marker only comes after the paused ad resumes.
        playback.inApp(spotify).value = AppPlays(blue, null, playing = false, session = 7)
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)

        playback.onThePhone = Heard.Song(blue, null, app = spotify, session = 7)
        pass(270)
        playback.playsAd = spotify
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
        playback.playsAd = null
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("back after the song plays") { playback.cameBack == 1 }
    }

    @Test
    fun spotifyPausedJustBeforeHalfASecondWaitsForTheSongToPlayAgain() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        playback.playing.value = spotifyFollowed()
        pass(499)
        playback.playing.value = spotifyFollowed(playing = false)
        playsOn()
        assertEquals(0, playback.cameBack)
        playback.playing.value = spotifyFollowed()
        playsOn()
        until("back after a fresh hold") { playback.cameBack == 1 }
    }

    @Test
    fun anotherSessionPlayingTheSameFollowedSongHasToHoldForItsOwnSecond() {
        val playback = FakePlayback().apply { access = true }
        playTappedInSpotify(playback)
        playback.playing.value = spotifyFollowed()
        pass(600)
        playback.playing.value = spotifyFollowed().copy(session = 7)
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("the replacement session held for its own second") { playback.cameBack == 1 }
    }

    @Test
    fun closingThePlayerBeforeTheSongPlaysAfterAPlayTapBringsNothingBack() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        // Back from the player while Spotify loads the song: then it plays, and Crosstune stays out of its way.
        model.closePlayer()
        playback.playing.value = spotifyFollowed()
        playsOn()
        idle()
        assertEquals(0, playback.cameBack)
        assertNull(model.uiState.player)
        assertFalse(model.uiState.playingResult)
    }

    @Test
    fun aPhoneLockedBeforeTheSongPlaysAfterAPlayTapIsntComeBackTo() {
        val playback = FakePlayback().apply { access = true }
        val model = playTappedInSpotify(playback)
        playback.unlocked = false
        playback.playing.value = spotifyFollowed()
        playsOn()
        idle()
        assertEquals(0, playback.cameBack)
        // Nobody's looking, so it isn't come back to, but the player's still on the song.
        assertEquals("Never Gonna Give You Up", model.uiState.player?.song?.title)
    }

    @Test
    fun backOrAnotherLinkDuringTheAdsBeforeASpotifySongEndsTheWaitForIt() {
        val spotify = MusicService.SPOTIFY.packageName
        val link = "https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8"
        shadowOf(app.packageManager).installPackage(installedApp(spotify, "Spotify"))
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        fake.handler = { request -> FakeSpotify.html(request, FakeSpotify.trackPage("Never Gonna Give You Up", "Rick Astley · Song · 1987")) }
        val playback = FakePlayback().apply { access = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        fun playUnderAd() {
            playback.playsAd = null
            playback.playing.value = null
            model.onUrlChange(link)
            model.resolveTypedInput()
            until("Play offered") { model.uiState.canPlayResult && !model.uiState.isLoading }
            val opened = playback.opened.size
            model.playResult()
            until("opened there") { playback.opened.size > opened }
            playback.playsAd = spotify
            pass(START_SONG_MS + 1_000)
            until("done playing it") { !model.uiState.playingResult }
            assertNotNull(model.uiState.player)
        }
        fun songStarts() {
            playback.playsAd = null
            playback.playing.value = Following(PlaybackClock(101, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = spotify)
            pass(1_000)
        }
        // Back from the player during the ad: the song that comes after isn't come back to.
        playUnderAd()
        model.closePlayer()
        songStarts()
        assertEquals(0, playback.cameBack)
        // Another link during the ad: neither.
        playUnderAd()
        model.onUrlChange("https://open.spotify.com/track/7qiZfU4dY1lWllzX7mPBI3")
        model.resolveTypedInput()
        until("looked the other up") { !model.uiState.isLoading }
        songStarts()
        assertEquals(0, playback.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun closingThePlayerDuringTheAdsBeforeAListsLaterSongDropsOnlyTheComeBackForIt() {
        val spotify = MusicService.SPOTIFY.packageName
        val playback = FakePlayback()
        val tracks = (1..3).map { MusicMetadata("List $it", "Band") }
        val time = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(time))
        val queue = PlayQueue(playback, { _, _ -> null }, { _, song -> "https://open.spotify.com/track/${song.title}" }, File(app.noBackupFilesDir, "play_queue_ads.json"), scope, Dispatchers.Unconfined)
        fun plays(title: String, id: Long) {
            playback.inApp(spotify).value = AppPlays(MusicMetadata(title, "Band"), id)
        }
        try {
            plays("Before", 2)
            runBlocking { queue.play(tracks, MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
            val model = model(playback = playback, playQueue = queue)
            plays("List 1", 3)
            plays("Album", 4)
            assertEquals("https://open.spotify.com/track/List 2", playback.opened.last().second)
            // Back from the player, or another link, during the ads before the list's next song: not come back to.
            playback.playsAd = spotify
            time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
            model.closePlayer()
            playback.playsAd = null
            plays("List 2", 5)
            time.advanceTimeBy(SONG_HELD_MS + 1)
            assertEquals(0, playback.cameBack)
            // The list goes on all the same, and comes back for its songs after.
            plays("Album", 6)
            assertEquals("https://open.spotify.com/track/List 3", playback.opened.last().second)
            plays("List 3", 7)
            time.advanceTimeBy(SONG_HELD_MS + 1)
            assertEquals(1, playback.cameBack)
        } finally {
            queue.stop()
            scope.cancel()
        }
    }

    @Test
    fun theOfficialYouTubeAppsOpenedOnTheSongAreLeftOnceTheyPlayAsAnyOtherIs() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to ytLink, playback.opened.single())
        appPlays(playback)
        playsOn()
        until("done playing it") { !model.uiState.playingResult }
        // With Premium it plays on behind Crosstune, as Morphe does; without, it's brought back in front once it stops.
        assertEquals(1, playback.cameBack)
        assertEquals("Dakare Ni Kita Onna", model.uiState.player?.song?.title)
    }

    @Test
    fun anotherBuildOfTheAppPlayingTheSongIsNotTakenForTheAppItWasOpenedIn() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // YouTube Music's own app is there, so what Morphe plays isn't it playing the song.
        appPlays(playback, packageName = morpheMusic)
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertEquals(0, playback.cameBack)
        assertNull(model.uiState.player)
    }

    @Test
    fun closingThePlayerDoesNotBringBackAnAppThatStopsOnceLeft() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        appPlays(playback)
        playsOn()
        until("left the playing app") { playback.cameBack == 1 && !model.uiState.playingResult }
        model.closePlayer()
        // Still within the wait to see if it stops now that Crosstune is in front.
        appPlays(playback, playing = false)
        pass(START_MS)
        assertTrue(playback.plays.isEmpty())
        assertNull(model.uiState.player)
    }

    @Test
    fun playingAgainDoesNotBringBackAnAppThatStopsAsItsOpenedAgain() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        appPlays(playback)
        playsOn()
        until("left the playing app") { playback.cameBack == 1 && !model.uiState.playingResult }
        // At its end under an ad, which is no stop to bring it back for, there's no song to go on with, so playing it again opens it there again.
        playback.playing.value = Following(PlaybackClock(9_500, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true, appPackage = ytMusic, durationMs = 10_000, ad = true)
        playback.opened.clear()
        model.playResult()
        until("opened there again") { playback.opened.isNotEmpty() }
        // Still within the wait to see if it stops once left, it stops as it's opened on the song again.
        appPlays(playback, playing = false)
        pass(START_MS)
        assertTrue(playback.plays.isEmpty())
    }

    @Test
    fun aSongItsAppCantBeAskedForIsOpenedThereAndWithNoAccessIsTakenAsPlayed() {
        val playback = FakePlayback().apply { access = false; canPlaySongs = false }
        val model = ytMusicModel(playback, packageName = morpheMusic)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.playResult()
        until("opened by the system") { effects.isNotEmpty() }
        assertTrue(playback.songsAsked.isEmpty())
        assertNull(model.uiState.player)
        // With no way to see the app play, being asked is enough.
        playback.canPlaySongs = true
        model.playResult()
        until("asked") { playback.songsAsked.isNotEmpty() }
        until("done") { !model.uiState.playingResult }
        assertEquals(1, effects.size)
        assertEquals("Dakare Ni Kita Onna", model.uiState.player?.song?.title)
    }

    @Test
    fun aCoveredAppThatPlaysNothingComesOutFromUnderTheCoverAndOneThatPlaysHasTheWordsOverIt() {
        // YouTube Music without Premium: asked from behind, it doesn't start, so it's covered as it's opened.
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = ytMusicModel(playback, lyricsFinder = finder)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertTrue(model.uiState.coveringApp)
        // Never playing, as signed out, it comes out from under the cover, where it says why.
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertFalse(model.uiState.coveringApp)
        // Playing under the cover, it isn't left in front bare: the words show over it.
        playback.opened.clear()
        model.playResult()
        until("opened there again") { playback.opened.isNotEmpty() }
        appPlays(playback)
        playsOn()
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(model.uiState.coveringApp)
        assertEquals("Dakare Ni Kita Onna", model.uiState.lyricsFor?.title)
    }

    @Test
    fun thePhonesOwnSoundIsTakenBeforeAnAppIsCoveredAndKeptUntilTheCoverGoes() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        // What happened, in order: Android's ask opens a screen, so the sound is taken before the app opens, not over it.
        val went = mutableListOf<String>()
        val watched = object : PlaybackSource by playback {
            override fun openSong(app: String, link: String) = playback.openSong(app, link).also { went += "opened" }
        }
        var covered: Boolean? = null
        lateinit var model: MainViewModel
        val sound = object : CoverSound {
            override fun keep() {
                covered = model.uiState.coveringApp
                // Crosstune back in sight meanwhile, as when Android's ask closes, isn't the cover going: it's still to come.
                model.uncover()
                went += "kept"
            }

            override fun letGo() {
                went += "let go"
            }
        }
        model = ytMusicModel(watched, coverSound = sound)
        // Not covered, as Android doesn't let Crosstune show over other apps, nothing's taken.
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertFalse("kept" in went)
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        went.clear()
        playback.opened.clear()
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there again") { playback.opened.isNotEmpty() }
        assertEquals(listOf("kept", "opened"), went)
        assertEquals(false, covered)
        assertTrue(model.uiState.coveringApp)
        // Never playing, it comes out from under the cover, and the sound is let go of.
        pass(START_SONG_MS + 1_000)
        until("given up on it again") { !model.uiState.playingResult }
        assertEquals("let go", went.last())
    }

    @Test
    fun aPlayGivenUpWhileTheSoundIsTakenLetsGoOfItAsNoCoverComes() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val went = mutableListOf<String>()
        lateinit var model: MainViewModel
        val sound = object : CoverSound {
            override fun keep() {
                if ("kept" !in went) model.viewModelScope.coroutineContext[Job]?.children?.forEach { it.cancel() }
                went += "kept"
            }

            override fun letGo() {
                went += "let go"
            }
        }
        model = ytMusicModel(playback, coverSound = sound)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("taken") { "kept" in went }
        idle()
        assertEquals(listOf("kept", "let go"), went)
        assertTrue(playback.opened.isEmpty())
        assertFalse(model.uiState.coveringApp)
        // No take is left counted: the next play's cover lets go of the sound when it goes.
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        assertEquals(listOf("kept", "let go", "kept"), went)
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertEquals(listOf("kept", "let go", "kept", "let go"), went)
    }

    @Test
    fun theSoundIsLetGoOfWithTheModelAndNotTakenForAnAppThatPlaysBehindCrosstune() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val went = mutableListOf<String>()
        val sound = object : CoverSound {
            override fun keep() {
                went += "kept"
            }

            override fun letGo() {
                went += "let go"
            }
        }
        val model = ytMusicModel(playback, coverSound = sound)
        model.setCanFloatOverApps(true)
        // An app not known to play only in front isn't covered when it's opened, so nothing's taken for it.
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        idle()
        assertEquals(emptyList<String>(), went)
        // The model gone, as when the app's swiped away, no cover's left to let go of the sound.
        model.onClearedForTest()
        assertEquals(listOf("let go"), went)
    }

    @Test
    fun aSongPlayedOnFromUnderTheCoverTakesNoSoundAsTheAskWouldOpenOverTheApp() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        var kept = 0
        val sound = object : CoverSound {
            override fun keep() {
                kept++
            }

            override fun letGo() = Unit
        }
        val model = ytMusicModel(playback, lyricsFinder = finder, coverSound = sound)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        appPlays(playback)
        playsOn()
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(model.uiState.coveringApp)
        assertEquals(1, kept)
        // Paused and played on, it's brought to the front under the same cover.
        appPlays(playback, playing = false)
        until("seen paused") { model.uiState.player?.following?.clock?.playing == false }
        model.playerPlayPause()
        until("brought to the front") { playback.broughtToFront.isNotEmpty() }
        assertEquals(1, kept)
        // Out from under the cover, played on it's taken again, before the app is in front.
        model.uncover()
        playback.broughtToFront.clear()
        model.playerPlayPause()
        until("brought to the front again") { playback.broughtToFront.isNotEmpty() }
        assertEquals(2, kept)
    }

    @Test
    fun anAppPlayingAnAdFirstStaysCoveredWithThePlayerOnAndTheWordsShowOnceTheSongPlays() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = ytMusicModel(playback, lyricsFinder = finder)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Without Premium, an ad plays first, by the ad's name, for longer than Crosstune waits for the song.
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(model.uiState.coveringApp)
        assertNotNull(model.uiState.player)
        assertNull(model.uiState.lyricsFor)
        appPlays(playback)
        playsOn()
        until("the words over it") { model.uiState.lyricsFor != null }
        assertEquals("Dakare Ni Kita Onna", model.uiState.lyricsFor?.title)
        assertTrue(model.uiState.coveringApp)
    }

    @Test
    fun anAppStillOnAnAdIsLeftInFrontAsLeftItMightStopAndLeftOnceTheSongPlays() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // The initial Play must complete normally, separate from the wait for the ad to end.
        val playFailure = CompletableDeferred<Throwable>()
        checkNotNull(model.viewModelScope.coroutineContext[Job]).children.forEach { child ->
            child.invokeOnCompletion { cause ->
                if (cause != null && cause !is CancellationException) playFailure.complete(cause)
            }
        }
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        assertFalse("Play failed while starting the ad wait", playFailure.isCompleted)
        // Left during the ad, YouTube without Premium would stop, with no song to see stop and bring it back for.
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
        // Two ads, each as long as YouTube Music's longest.
        pass(2 * LONGEST_AD_MS - START_SONG_MS - 2_000)
        appPlays(playback)
        playsOn()
        until("back once the song's on") { playback.cameBack == 1 }
        assertTrue(effects.isEmpty())
        assertEquals(ytMusic to ytLink, playback.opened.single())
    }

    @Test
    fun aSingleSongThatStaysOnAnAdLeavesAnExistingListAlone() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val file = File(app.noBackupFilesDir, "play_queue_while_ad.json")
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val queue = PlayQueue(playback, { _, songs -> YouTubeQueue(ytLink, songs) }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        try {
            runBlocking { queue.play(listOf(song, song.copy(title = "Next")), MusicService.YOUTUBE_MUSIC, ytMusic, 1, listOf(song)) }
            assertTrue(file.exists())
            val model = ytMusicModel(playback, playQueue = queue)
            model.playResult()
            until("opened on the single song") { playback.opened.isNotEmpty() }
            playback.inApp(ytMusic).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
            pass(START_SONG_MS + 1_000)
            until("waiting out the ad") { !model.uiState.playingResult }
            assertNotNull(model.uiState.player)

            pass(MainViewModel.ADS_MS)
            until("given up on the song") { model.uiState.player == null }
            assertTrue(file.exists())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun anAppOnSomethingElseLongerThanAnyAdsIsTakenAsNotGettingToTheSong() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val model = ytMusicModel(playback)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        pass(MainViewModel.ADS_MS - 2_000)
        assertNotNull(model.uiState.player)
        assertTrue(model.uiState.coveringApp)
        // Out from under the cover, which would hide why, as an app that plays nothing is.
        pass(3_000)
        until("given up on it") { model.uiState.player == null }
        assertFalse(model.uiState.coveringApp)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun aTapOnThePlayerDuringTheAdStillComesBackOnceTheSongPlays() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        // YouTube Music says the ad is the song, not playing yet, so the player shows it paused.
        appPlays(playback, playing = false)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        model.playerPlayPause()
        pass(1_000)
        appPlays(playback)
        playsOn()
        until("back once the song's on") { playback.cameBack == 1 }
    }

    @Test
    fun playAgainDuringTheAdComesBackOnceTheSongPlays() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        model.playResult()
        until("opened there again") { playback.opened.size == 2 }
        pass(START_SONG_MS + 1_000)
        until("done playing it again") { !model.uiState.playingResult }
        appPlays(playback)
        playsOn()
        until("back once the song's on") { playback.cameBack >= 1 }
        pass(1_000)
        // The first wait went with the second Play.
        assertEquals(1, playback.cameBack)
    }

    @Test
    fun theSongPlayingOnceThePlayerIsClosedDuringTheAdBringsNothingBack() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Calidad garantizada", "PedidosYa"), null)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        model.closePlayer()
        appPlays(playback)
        pass(1_000)
        assertEquals(0, playback.cameBack)
        assertNull(model.uiState.player)
    }

    @Test
    fun anAdUnderTheSongsOwnNameIsntTakenForTheSong() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Free YouTube Music plays its ad as the song itself, playing, which Crosstune can follow only by what it's called.
        val asked = MusicMetadata("Dakare Ni Kita Onna", "Kingo Hamada")
        playback.inApp(ytMusic).value = AppPlays(asked, null)
        playback.onThePhone = Heard.Song(asked, null, app = ytMusic, ad = true)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        // Left during it, YouTube Music would stop.
        assertEquals(0, playback.cameBack)
        playback.onThePhone = Heard.Song(asked, null, app = ytMusic)
        playsOn()
        until("back once the song's on") { playback.cameBack == 1 }
    }

    @Test
    fun theSongNamedOtherwiseOnceTheAdsOverStillComesBack() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        val asked = MusicMetadata("Dakare Ni Kita Onna", "Kingo Hamada")
        playback.inApp(ytMusic).value = AppPlays(asked, null)
        playback.onThePhone = Heard.Song(asked, null, app = ytMusic, ad = true)
        pass(START_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        // The app names the song its own way once it's on, and the player follows it by that name, with no link.
        val named = MusicMetadata("抱かれにきた女", "浜田省吾")
        playback.onThePhone = Heard.Song(named, null, app = ytMusic)
        playsOn()
        until("back once the song's on") { playback.cameBack == 1 }
        assertEquals(named, model.uiState.player?.song)
        // Never seen by the name it was asked for, it isn't taken for an app that let go of the song once left.
        pass(START_MS + 1_000)
        assertTrue(playback.plays.isEmpty())
    }

    @Test
    fun aSongNamedOtherwisePausedInItsFirstSecondIsStillTheSongPlayStarted() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = playNamedOtherwise(playback)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, playing = false, session = namedOtherwiseSession)
        playback.onThePhone = null
        pass(SONG_HELD_MS - 501)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("back as for a song that plays on") { playback.cameBack == 1 }
        // And the player stays on it, paused as long as it is, past any wait for ads.
        pass(MainViewModel.LOAD_SONG_MS + MainViewModel.ADS_MS)
        assertNotNull(model.uiState.player)
        assertEquals(1, playback.cameBack)
    }

    @Test
    fun aSongNamedOtherwiseStaysTheSongThroughWhatItsPausedSessionSaysAgain() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        playNamedOtherwise(playback)
        // Paused, it's named no more before its session says so, and then says it again, as with a cover that came late.
        playback.onThePhone = null
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, playing = false, session = namedOtherwiseSession)
        pass(200)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise.copy(artworkUrl = "https://example.com/cover.jpg"), null,
            playing = false, session = namedOtherwiseSession)
        pass(SONG_HELD_MS - 700)
        until("back as for a song that plays on") { playback.cameBack == 1 }
    }

    @Test
    fun anotherSongPausedInTheFirstSecondOfOneNamedOtherwiseIsntTakenForIt() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = playNamedOtherwise(playback)
        // The app went on to another song and was paused there: no longer on the one it played.
        playback.inApp(ytMusic).value = AppPlays(MusicMetadata("Another", "Someone else"), null, playing = false, session = namedOtherwiseSession)
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
        // Once it plays one on, that's taken.
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, session = namedOtherwiseSession)
        playback.onThePhone = Heard.Song(namedOtherwise, null, app = ytMusic, session = namedOtherwiseSession)
        playsOn()
        until("back once one plays on") { playback.cameBack == 1 }
    }

    @Test
    fun aSongNamedOtherwiseThatEndsInItsFirstSecondIsntKeptByItsSession() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        playNamedOtherwise(playback)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, ended = true, playing = false, session = namedOtherwiseSession)
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun anotherPausedSessionOnTheSameSongCannotFinishItsHold() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        playNamedOtherwise(playback)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, playing = false, session = namedOtherwiseSession + 1)
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun anAdUnderTheOtherwiseNamedSongDoesNotKeepItsHoldWhilePaused() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        playNamedOtherwise(playback)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, playing = false, session = namedOtherwiseSession, ad = true)
        playback.onThePhone = null
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun anotherOtherwiseNamedSongThatPlaysHasToHoldForItsOwnSecond() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        playNamedOtherwise(playback)
        val other = MusicMetadata("Another", "Someone else")
        playback.inApp(ytMusic).value = AppPlays(other, null, session = namedOtherwiseSession)
        playback.onThePhone = Heard.Song(other, null, app = ytMusic, session = namedOtherwiseSession)
        pass(SONG_HELD_MS - 1)
        assertEquals(0, playback.cameBack)
        pass(1)
        until("back once the new song has held") { playback.cameBack == 1 }
    }

    @Test
    fun aLockAndUnlockDuringThePausedHoldOfASongNamedOtherwiseBringsNothingBack() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = playNamedOtherwise(playback)
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, playing = false, session = namedOtherwiseSession)
        playback.onThePhone = null
        playback.unlocked = false
        playback.unlocked = true
        pass(SONG_HELD_MS)
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
    }

    /** A song YouTube Music names its own way. */
    private val namedOtherwise = MusicMetadata("抱かれにきた女", "浜田省吾")
    private val namedOtherwiseSession = 17

    /** A Play tap on a YouTube Music link whose song the app plays, named its own way, for half a second. */
    private fun playNamedOtherwise(playback: FakePlayback): MainViewModel {
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        playback.inApp(ytMusic).value = AppPlays(namedOtherwise, null, session = namedOtherwiseSession)
        playback.onThePhone = Heard.Song(namedOtherwise, null, app = ytMusic, session = namedOtherwiseSession)
        pass(500)
        return model
    }

    @Test
    fun anAdPausedInItsFirstSecondIsntTheSongPlayStarted() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Free YouTube Music plays its ad under the song's own name, and half a second on it's paused.
        val asked = MusicMetadata("Dakare Ni Kita Onna", "Kingo Hamada")
        playback.inApp(ytMusic).value = AppPlays(asked, null)
        playback.onThePhone = Heard.Song(asked, null, app = ytMusic, ad = true)
        pass(500)
        playback.inApp(ytMusic).value = AppPlays(asked, null, playing = false)
        playback.onThePhone = null
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("done playing it") { !model.uiState.playingResult }
        // Busy with the ad, it's waited for, but never come back to.
        assertEquals(0, playback.cameBack)
        assertNotNull(model.uiState.player)
        pass(MainViewModel.ADS_MS)
        until("given up on it") { model.uiState.player == null }
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun theSongBeforePausedInItsFirstSecondIsntTheSongPlayStarted() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback)
        val before = MusicMetadata("Old song", "Someone")
        playback.onThePhone = Heard.Song(before, null, app = ytMusic)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Asked for a link it doesn't go to, it plays on what it was on, and half a second on that's paused.
        playback.inApp(ytMusic).value = AppPlays(before, null)
        pass(500)
        playback.inApp(ytMusic).value = AppPlays(before, null, playing = false)
        playback.onThePhone = null
        pass(MainViewModel.LOAD_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun anAppPausedOnAnotherSongIsntTakenAsGettingToIt() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val model = ytMusicModel(playback)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Left paused on a song before, the app says so until it plays another; this one it never does, as signed out.
        playback.inApp(playback.opened.single().first).value = AppPlays(MusicMetadata("Old song", "Someone"), null, playing = false)
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertFalse(model.uiState.coveringApp)
    }

    @Test
    fun anAppStillPlayingTheSongItWasOnIsntTakenAsGettingToIt() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val model = ytMusicModel(playback)
        model.setCanFloatOverApps(true)
        val before = MusicMetadata("Old song", "Someone")
        playback.onThePhone = Heard.Song(before, null, app = ytMusic)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // Asked for a link it doesn't go to, it plays on what it was on, which is no ad before the song.
        playback.inApp(ytMusic).value = AppPlays(before, null)
        pass(START_SONG_MS + 1_000)
        until("given up on it") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertFalse(model.uiState.coveringApp)
    }

    @Test
    fun anAppPlayingAnAdItNamesNotAtAllStaysCoveredToo() {
        val playback = FakePlayback().apply { access = true; startsInBackground = false }
        val model = ytMusicModel(playback)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        // YouTube on a TV plays its ad with no name at all, then has nothing to say a moment before the song.
        playback.unnamed.value = Unnamed(playback.opened.single().first, label = null, name = null)
        pass(1_000)
        playback.unnamed.value = null
        pass(START_SONG_MS)
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(model.uiState.coveringApp)
        assertNotNull(model.uiState.player)
    }

    @Test
    fun anUnnamedAdFromTheTvAppOnlyCountsWhenTheMusicAppIsAbsent() {
        val tv = MusicService.YOUTUBE_TV
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback, packageName = tv)
        model.playResult()
        until("opened through YouTube Music") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to ytLink, playback.opened.single())
        playback.unnamed.value = Unnamed(tv, label = null, name = null)
        pass(START_SONG_MS + 1_000)
        until("waiting out the TV ad") { !model.uiState.playingResult }
        assertNotNull(model.uiState.player)

        model.closePlayer()
        playback.unnamed.value = null
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        model.playResult()
        until("opened through YouTube Music again") { playback.opened.size == 2 }
        assertEquals(ytMusic to ytLink, playback.opened.last())
        playback.unnamed.value = Unnamed(tv, label = null, name = null)
        pass(START_SONG_MS + 1_000)
        until("done waiting for the music app") { !model.uiState.playingResult }
        assertNull(model.uiState.player)
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun aSongNamedByTheTvAppOnlyCountsWhenTheMusicAppIsAbsent() {
        val tv = MusicService.YOUTUBE_TV
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val model = ytMusicModel(playback, packageName = tv)
        model.playResult()
        until("opened through YouTube Music") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to ytLink, playback.opened.single())
        val named = MusicMetadata("抱かれにきた女", "浜田省吾")
        playback.onThePhone = Heard.Song(named, null, app = tv)
        pass(START_SONG_MS + 1_000)
        until("accepted the song named by the TV app") { !model.uiState.playingResult }
        assertEquals(1, playback.cameBack)
        assertEquals(named, model.uiState.player?.song)

        model.closePlayer()
        playback.onThePhone = null
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        model.playResult()
        until("opened through YouTube Music again") { playback.opened.size == 2 }
        assertEquals(ytMusic to ytLink, playback.opened.last())
        playback.onThePhone = Heard.Song(named, null, app = tv)
        pass(START_SONG_MS + 1_000)
        until("done waiting for the music app") { !model.uiState.playingResult }
        assertEquals(1, playback.cameBack)
        assertNull(model.uiState.player)
    }

    @Test
    fun aListWhoseAppPlaysNothingIsNotPlayedOn() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val file = File(app.noBackupFilesDir, "play_queue_nothing.json")
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined)
        val queue = PlayQueue(playback, { _, songs -> YouTubeQueue("https://music.youtube.com/watch?v=x&list=TL", songs) }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        try {
            val model = playlistModel(playback, MusicService.YOUTUBE_MUSIC, playQueue = queue)
            model.playAll()
            until("opened on the list") { playback.opened.isNotEmpty() }
            assertNotNull(model.uiState.player)
            // Kept as the list it is, so its songs say they're from it, Crosstune started again too.
            assertEquals("Road Trip", JSONObject(file.readText()).getString("name"))
            pass(START_SONG_MS + 1_000)
            until("given up on it") { model.uiState.player == null }
            // Nothing's kept to play on from, now or once Crosstune starts again.
            until("the list let go") { !file.exists() }
            // A song of its own that plays nothing leaves a list playing elsewhere alone.
            runBlocking { queue.play(listOf(song, song.copy(title = "Next")), MusicService.YOUTUBE_MUSIC, ytMusic, 1, listOf(song)) }
            assertTrue(file.exists())
            val single = ytMusicModel(playback, playQueue = queue)
            single.playResult()
            until("opened on the song") { playback.opened.size == 2 }
            pass(START_SONG_MS + 1_000)
            until("given up on it") { !single.uiState.playingResult }
            assertTrue(file.exists())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun aPlayTapAsksTheOfficialAppForTheSongByItsLink() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback)
        model.playResult()
        until("the official app is asked") { playback.songsAsked.isNotEmpty() }
        assertEquals(ytMusic, playback.songsAsked.single().second)
        assertEquals(ytLink, playback.linksAsked.single())
    }

    @Test
    fun aPausedSongResumesUntilItsFinalSecondAndThenStartsAgain() {
        for ((position, resumes) in listOf(198_999L to true, 199_000L to false)) {
            val playback = FakePlayback().apply { access = true }
            val model = ytMusicModel(playback)
            try {
                playback.playing.value = Following(
                    PlaybackClock(position, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true,
                    appPackage = ytMusic, durationMs = 200_000L
                )
                model.playResult()
                until("the app was asked to play or resume") { playback.plays.isNotEmpty() || playback.linksAsked.isNotEmpty() }
                assertEquals("Resume at $position", if (resumes) listOf(true) else emptyList(), playback.plays)
                assertEquals("Start at $position", if (resumes) emptyList() else listOf(ytLink), playback.linksAsked)
            } finally {
                model.clear()
            }
        }
    }

    @Test
    fun anAbsentOfficialDestinationResumesThePausedBuildThatStandsInForIt() {
        val playback = FakePlayback().apply { access = true }
        val sessionNumber = 23
        val source = object : PlaybackSource by playback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> {
                val wanted = if (session == sessionNumber) morpheMusic else app
                return playback.follow(song, wanted, session).map { it?.takeIf { wanted == null || it.appPackage == wanted } }
            }
        }
        val model = ytMusicModel(source, packageName = morpheMusic)
        val official = Destination.Service(MusicService.YOUTUBE_MUSIC)
        model.selectResultDestination(official)
        assertEquals(official, model.uiState.resultDestination)
        val morphe = MutableStateFlow<Following?>(null)
        playback.appPlaying[morpheMusic] = morphe
        // The exact-package follow must find the paused build even when another app plays the song.
        appPlays(playback, packageName = MusicService.SPOTIFY.packageName)
        val watching = model.viewModelScope.launch { model.watchPlayingNow() }
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        try {
            idle()
            morphe.value = Following(PlaybackClock(60_000, 0, playing = false), "YT Music Morphe", canSeek = true,
                appPackage = morpheMusic, session = sessionNumber)
            until("the build's paused song can play") { model.uiState.canPlayResult }
            model.playResult()
            until("the same session resumes") { playback.plays.isNotEmpty() }
            assertEquals(listOf(morpheMusic), playback.playedApps.toList())
            assertEquals(listOf(sessionNumber), playback.playedSessions.toList())
            until("the player follows that session") { model.uiState.player?.following?.appPackage == morpheMusic }
            assertTrue(effects.isEmpty())
            assertTrue(playback.songsAsked.isEmpty())
        } finally {
            watching.cancel()
        }
    }

    @Test
    fun theCoverTakesNoSoundIfThePhoneLocksDuringAutomaticResume() {
        val playback = FakePlayback().apply { access = true; canPlaySongs = false; startsInBackground = false }
        var kept = 0
        val sound = object : CoverSound {
            override fun keep() {
                kept++
            }

            override fun letGo() = Unit
        }
        val model = ytMusicModel(playback, coverSound = sound)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("opened there") { playback.opened.isNotEmpty() }
        appPlays(playback)
        playsOn()
        until("came back") { playback.cameBack == 1 }
        assertEquals(0, kept)

        // The background resume fails just as the phone locks. Don't prepare the cover for a foreground retry.
        playback.onPlay = { _, playing -> if (playing) playback.unlocked = false }
        appPlays(playback, playing = false)
        idle()
        assertEquals(1, playback.resumeAttempts)
        assertEquals("The cover must not take sound once the phone locks", 0, kept)
    }

    @Test
    fun aQueueChangeDoesNotMakeWatchLeftResumeAPlayingSong() = watchARealSession { controller, state, resumes ->
        shadowOf(controller).executeOnPlaybackStateChanged(state(PlaybackState.STATE_PLAYING, 4))
        idle()
        assertTrue(resumes.isEmpty())
    }

    @Test
    fun watchLeftResumesAStoppedSessionThatStillHasTheSongAfterPlaying() = watchARealSession { controller, state, resumes ->
        shadowOf(controller).executeOnPlaybackStateChanged(state(PlaybackState.STATE_STOPPED, 5))
        idle()
        assertEquals(1, resumes.size)
    }

    @Test
    fun watchLeftLeavesStopAloneWhileTheSessionIsStillLoading() = watchARealSession(PlaybackState.STATE_BUFFERING) { controller, state, resumes ->
        shadowOf(controller).executeOnPlaybackStateChanged(state(PlaybackState.STATE_STOPPED, 5))
        idle()
        assertTrue(resumes.isEmpty())
    }

    private fun watchARealSession(
        firstState: Int = PlaybackState.STATE_PLAYING,
        check: (MediaController, (Int, Long) -> PlaybackState, List<Pair<String?, Int?>>) -> Unit
    ) {
        val requested = MusicMetadata("Track", "Band")
        val receiver = MediaSession(app, "watch-left")
        val controller = MediaController(app, receiver.sessionToken)
        val packageName = MusicService.SPOTIFY.packageName
        shadowOf(controller).setPackageName(packageName)
        shadowOf(controller).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, requested.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, requested.artist).build())
        fun state(playbackState: Int, id: Long) = PlaybackState.Builder().setState(playbackState, 42_000, 1f)
            .setActiveQueueItemId(id).build()
        shadowOf(controller).setPlaybackState(state(firstState, 5))
        val sessions = shadowOf(app.getSystemService(MediaSessionManager::class.java))
        sessions.addController(controller)
        val media = MediaSessionPlayback(app)
        val resumes = mutableListOf<Pair<String?, Int?>>()
        val fakePlayback = FakePlayback().apply { access = true }
        val playback = object : PlaybackSource by fakePlayback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?) = media.follow(song, app, session)
            override fun matching(song: MusicMetadata) = media.matching(song)
            override suspend fun resume(song: MusicMetadata, app: String?, session: Int?): Boolean {
                resumes += app to session
                return true
            }
        }
        val model = model(playback)
        try {
            val session = media.matching(requested).single().session
            PlayerSession::class.java.getDeclaredMethod(
                "watchLeft", MusicMetadata::class.java, String::class.java, Int::class.java, Boolean::class.java, Function0::class.java
            ).apply { isAccessible = true }.invoke(model.playerSession(), requested, packageName, session, false, playback.unlockGuard())
            idle()
            assertTrue(shadowOf(controller).getCallbacks().isNotEmpty())
            check(controller, ::state, resumes)
            assertEquals(List(resumes.size) { packageName to session }, resumes)
        } finally {
            model.onClearedForTest()
            sessions.clearControllers()
            receiver.release()
        }
    }

    @Test
    fun thePlayerFollowsTheRequestedSongAcrossAppsAfterItsSessionIsReleased() {
        val sessions = shadowOf(app.getSystemService(MediaSessionManager::class.java))
        val media = MediaSessionPlayback(app)
        val receivers = mutableListOf<MediaSession>()
        val requested = MusicMetadata("Dakare Ni Kita Onna", "Kingo Hamada")
        fun publish(packageName: String, state: Int, position: Long, song: MusicMetadata = requested): MediaSession {
            val receiver = MediaSession(app, packageName).also { receivers += it }
            val controller = MediaController(app, receiver.sessionToken)
            shadowOf(controller).apply {
                setPackageName(packageName)
                setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist).build())
                setPlaybackState(PlaybackState.Builder().setState(state, position, 1f).build())
            }
            sessions.addController(controller)
            return receiver
        }
        val old = publish(ytMusic, PlaybackState.STATE_PAUSED, 15_000)
        val resumes = mutableListOf<Int?>()
        val fakePlayback = FakePlayback().apply { access = true }
        val playback = object : PlaybackSource by fakePlayback {
            override fun follow(song: MusicMetadata, app: String?, session: Int?) = media.follow(song, app, session)

            override suspend fun resume(song: MusicMetadata, app: String?, session: Int?): Boolean {
                resumes += session
                sessions.clearControllers()
                old.release()
                receivers.remove(old)
                return media.resume(song, app, session)
            }

            override suspend fun bringToFront(song: MusicMetadata, app: String?, session: Int?, mayPlay: () -> Boolean) =
                media.bringToFront(song, app, session, mayPlay)
        }
        val model = ytMusicModel(playback)
        val watching = model.viewModelScope.launch { model.watchPlayingNow() }
        try {
            until("the paused session is offered") { model.uiState.canPlayResult }
            val oldNumber = media.matching(checkNotNull(model.uiState.result)).single().session
            model.playResult()
            until("Play reached the released session") { resumes.isNotEmpty() }
            assertEquals(listOf(oldNumber), resumes)
            assertEquals(oldNumber, model.uiState.player?.session)
            assertTrue(media.matching(checkNotNull(model.uiState.result)).isEmpty())

            val spotify = MusicService.SPOTIFY.packageName
            val next = MusicMetadata("Next Song", "Next Artist")
            publish(spotify, PlaybackState.STATE_PAUSED, 30_000)
            publish(ytMusic, PlaybackState.STATE_PLAYING, 0, next)
            // Heard on the main thread's next turn, as Android tells it, before the phone says the next song plays.
            idle()
            fakePlayback.onThePhone = Heard.Song(next, null, app = ytMusic)
            idle()
            assertEquals(requested.title, model.uiState.player?.song?.title)
            assertEquals(spotify, model.uiState.player?.following?.appPackage)
            assertEquals(30_000L, model.uiState.player?.following?.clock?.positionMs)

            fakePlayback.onThePhone = null
            idle()
            sessions.clearControllers()
            publish(ytMusic, PlaybackState.STATE_PLAYING, 45_000)
            idle()
            val followed = checkNotNull(model.uiState.player?.following)
            assertEquals(ytMusic, followed.appPackage)
            assertTrue(followed.session != oldNumber)
            assertEquals(45_000L, followed.clock.positionMs)
        } finally {
            watching.cancel()
            model.closePlayer()
            sessions.clearControllers()
            receivers.forEach(MediaSession::release)
        }
    }

    @Test
    fun aPausedSongWithZeroDurationCanResumeFromTheCard() = resumesWithUnknownDuration(0)

    @Test
    fun aPausedSongWithNegativeDurationCanResumeFromTheCard() = resumesWithUnknownDuration(-1)

    private fun resumesWithUnknownDuration(durationMs: Long) {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback)
        val watching = model.viewModelScope.launch { model.watchPlayingNow() }
        try {
            playback.playing.value = Following(PlaybackClock(0, 0, playing = false), "YouTube Music", canSeek = true,
                appPackage = ytMusic, durationMs = durationMs)
            idle()
            assertTrue(model.uiState.canPlayResult)
            model.playResult()
            until("the paused session resumes") { playback.plays.isNotEmpty() }
            assertEquals(listOf(true), playback.plays)
            assertEquals(listOf(ytMusic), playback.playedApps)
        } finally {
            watching.cancel()
        }
    }

    @Test
    fun onATvPlayingWaitsForTheWordsToBeAllowedOverTheApp() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback, phone = Phone.TV)
        model.playResult()
        idle()
        assertEquals(Need.Float, model.uiState.fixes?.need)
        assertTrue(playback.songsAsked.isEmpty())
        model.closeFixes()
        model.setCanFloatOverApps(true)
        model.playResult()
        until("asked") { playback.songsAsked.isNotEmpty() }
        // Nothing to play with no song, or from a destination that isn't an app.
        val bare = model()
        bare.playResult()
        idle()
        assertNull(bare.uiState.player)
    }

    @Test
    fun onATvTheOneTapThatAllowsTheWordsOverTheAppGoesOnToPlay() {
        val playback = FakePlayback().apply { access = true }
        // Only the first ask to float over apps works, so play asking again would end rather than ask forever.
        var floats = 0
        val shell = FakeShell(does = { "SYSTEM_ALERT_WINDOW" !in it || ++floats == 1 })
        val model = ytMusicModel(playback, phone = Phone.TV, oneTap = OneTapSetup(app, listOf(shell)))
        model.playResult()
        idle()
        pass(2_000)
        // Allowed once, play goes on knowing it, rather than asking again.
        assertEquals(1, floats)
        until("asked") { playback.songsAsked.isNotEmpty() }
        assertTrue(model.uiState.canFloatOverApps)
        assertNull(model.uiState.fixes)
    }

    @Test
    fun thePlayersUpNextIsMovedAmongTheAppsSongsAndTheListsOwnApartWhereTheyCantMeet() {
        val playback = FakePlayback()
        val order = QueueOrder(playback, MainScope())
        playback.playing.value = following(upNext = listOf(Queued("A", "x", 1), Queued("B", "x", 2), Queued("L1", "y"), Queued("L2", "y")))
        val model = playingModel(playback, queueOrder = order)
        val upNext = { model.uiState.player?.following?.upNext?.map { it.title } }
        until("following") { upNext() != null }
        // One of the app's onto one of the list's, or either one out of the queue, is no move.
        model.playerMoveQueued(0, 2)
        model.playerMoveQueued(2, 0)
        model.playerMoveQueued(9, 0)
        model.playerMoveQueued(0, 9)
        // The list's own are the list's to move, and there is none here.
        model.playerMoveQueued(2, 3)
        model.playerPlayLater(2)
        idle()
        assertEquals(listOf("A", "B", "L1", "L2"), upNext())
        assertTrue(model.uiState.player?.played == true)
        // The app's are moved by the order Crosstune keeps over theirs.
        model.playerMoveQueued(0, 1)
        until("moved") { upNext() == listOf("B", "A", "L1", "L2") }
        order.off()
    }

    @Test
    fun aListCanPlayFromItsFirstWaitingSongWhenTheAppIsNoLongerFollowed() {
        val playback = FakePlayback()
        val ytMusic = MusicService.YOUTUBE_MUSIC.packageName
        val tracks = listOf(song, MusicMetadata("List 1", "Band"), MusicMetadata("List 2", "Band"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = PlayQueue(
            playback,
            { _, songs -> YouTubeQueue("https://music.youtube.com/watch?v=${songs.first().title}&list=TL", songs) },
            { _, _ -> null },
            File(app.noBackupFilesDir, "play_queue_unfollowed.json"),
            scope,
            Dispatchers.Unconfined
        )
        try {
            runBlocking { queue.play(tracks, MusicService.YOUTUBE_MUSIC, ytMusic, 1, tracks.take(1)) }
            val model = playingModel(playback, playQueue = queue)
            assertNull(model.uiState.player?.following)
            model.playerPlayLater(0)
            until("the first waiting song asked for") { playback.listsAsked.isNotEmpty() }
            assertEquals("https://music.youtube.com/watch?v=List 1&list=TL", playback.listsAsked.single().second)
        } finally {
            queue.stop()
            scope.cancel()
        }
    }

    @Test
    fun aListsSongsUpNextAreMovedAndPlayedFromByTheirPlaceAmongTheAppsOwnAheadOfThem() {
        val playback = FakePlayback()
        val ytMusic = MusicService.YOUTUBE_MUSIC.packageName
        // The playing song, two the app has queued from this part, then six still to ask for.
        val tracks = listOf(song) + (1..2).map { MusicMetadata("App $it", "Band") } + (1..6).map { MusicMetadata("List $it", "Band") }
        val queue = PlayQueue(
            playback,
            { _, songs -> YouTubeQueue("https://music.youtube.com/watch?v=${songs.first().title}&list=TL", songs) },
            { _, _ -> null },
            File(app.noBackupFilesDir, "play_queue_model.json"),
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            Dispatchers.Unconfined
        )
        runBlocking { queue.play(tracks, MusicService.YOUTUBE_MUSIC, ytMusic, 3, tracks.take(3), "Road Trip") }
        playback.playing.value = following(app = ytMusic, upNext = listOf(Queued("App 1", "Band", 1), Queued("App 2", "Band", 2)))
        val model = playingModel(playback, playQueue = queue)
        val upNext = { model.uiState.player?.following?.upNext?.map { it.title } }
        val all = listOf("App 1", "App 2", "List 1", "List 2", "List 3", "List 4", "List 5", "List 6")
        until("following") { upNext() == all }
        // One of the app's onto one of the list's, or the other way, is no move.
        model.playerMoveQueued(0, 2)
        model.playerMoveQueued(2, 0)
        idle()
        assertEquals(all, upNext())
        // The list's own move by their place among the list's, past the app's two ahead of them.
        model.playerMoveQueued(3, 4)
        until("moved") { upNext() == listOf("App 1", "App 2", "List 1", "List 3", "List 2", "List 4", "List 5", "List 6") }
        // Tapped, the list plays on from there, as the app is asked for it.
        model.playerPlayLater(5)
        until("asked") { playback.listsAsked.isNotEmpty() }
        assertEquals("https://music.youtube.com/watch?v=List 4&list=TL", playback.listsAsked.single().second)
        assertTrue(model.uiState.player?.played == true)
        queue.stop()
    }

    @Test
    fun aPlayerTheAppLetGoIsAskedAgainAndOnATvOpenedCoveredWhenItWontPlayInTheBackground() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback, phone = Phone.TV)
        model.setCanFloatOverApps(true)
        model.playResult()
        until("asked") { playback.songsAsked.isNotEmpty() }
        // Still being asked for, a second ask would start it over.
        model.playerPlayPause()
        idle()
        assertEquals(1, playback.songsAsked.size)
        appPlays(playback)
        until("done") { !model.uiState.playingResult }
        // The app lets go; asked again, it won't, and on a TV it is opened on the song, covered.
        playback.playing.value = null
        until("let go") { model.uiState.player?.following == null }
        playback.canPlaySongs = false
        model.playerPlayPause()
        until("opened on it") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to ytLink, playback.opened.single())
    }

    @Test
    fun aSongOfAListOpensAsItsOwnLinkOrAsTheVideoOfTheOtherYouTubeOrIsLookedUpAndSaysWhenMissing() {
        val playback = FakePlayback().apply { access = true }
        val model = ytMusicModel(playback)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.openTrack(MusicMetadata("A", "x", url = ytLink))
        until("opened") { effects.size == 1 }
        assertTrue((effects[0] as Effect.Open).url.contains("sPmul8b17AU") && (effects[0] as Effect.Open).packageName == ytMusic)
        model.openTrack(MusicMetadata("B", "x", url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        until("opened the video") { effects.size == 2 }
        assertTrue((effects[1] as Effect.Open).url.startsWith("https://music.youtube.com/") && "dQw4w9WgXcQ" in (effects[1] as Effect.Open).url)
        // One with no link is looked up, and where it isn't, searched, or offered, or opened where it came from, as set.
        val search = "https://music.youtube.com/search?q=Moon%20Luna"
        val searched = { effects.map { it as Effect.Open }.takeLast(1).map { it.url to it.packageName } }
        model.selectNotFoundAction(NotFoundAction.SEARCH)
        model.openTrack(MusicMetadata("Moon", "Luna"))
        until("searched") { effects.size == 3 }
        assertEquals(listOf(search to ytMusic), searched())
        assertEquals("SEARCH", prefs().getString("not_found", null))
        // With no link it came from, "where it came from" is a search too.
        model.selectNotFoundAction(NotFoundAction.ORIGINAL)
        model.openTrack(MusicMetadata("Moon", "Luna"))
        until("searched again") { effects.size == 4 }
        assertEquals(listOf(search to ytMusic), searched())
        // With one, it opens there.
        val spotify = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT"
        model.openTrack(MusicMetadata("Moon", "Luna", url = spotify))
        until("opened where it came from") { effects.size == 5 }
        assertEquals(listOf(spotify to MusicService.SPOTIFY.packageName), searched())
        // Asked, it is offered both ways, and either one is taken or the offer is let go.
        model.selectNotFoundAction(NotFoundAction.ASK)
        model.openTrack(MusicMetadata("Moon", "Luna", url = spotify))
        until("offered") { model.uiState.notFoundOffer != null }
        model.takeNotFoundOffer(original = true)
        assertNull(model.uiState.notFoundOffer)
        assertEquals(listOf(spotify to MusicService.SPOTIFY.packageName), searched())
        model.openTrack(MusicMetadata("Moon", "Luna", url = spotify))
        until("offered again") { model.uiState.notFoundOffer != null }
        model.takeNotFoundOffer(original = false)
        assertEquals(listOf(search to ytMusic), searched())
        model.takeNotFoundOffer(original = true)
        assertEquals(7, effects.size)
        model.openTrack(MusicMetadata("Moon", "Luna"))
        until("offered with nothing to open") { model.uiState.notFoundOffer != null }
        model.takeNotFoundOffer(original = true)
        assertEquals(listOf(search to ytMusic), searched())
        // Taken without remembering, it's asked again next time.
        assertEquals(NotFoundAction.ASK, model.uiState.notFoundAction)
        // Remembered with nothing to open, what's kept is the search it was.
        model.openTrack(MusicMetadata("Moon", "Luna"))
        until("offered with nothing to open again") { model.uiState.notFoundOffer != null }
        model.takeNotFoundOffer(original = true, remember = true)
        assertEquals(NotFoundAction.SEARCH, model.uiState.notFoundAction)
        // Remembered where it came from, it opens there from then on without asking.
        model.selectNotFoundAction(NotFoundAction.ASK)
        model.openTrack(MusicMetadata("Moon", "Luna", url = spotify))
        until("offered once more") { model.uiState.notFoundOffer != null }
        model.takeNotFoundOffer(original = true, remember = true)
        assertEquals(NotFoundAction.ORIGINAL, model.uiState.notFoundAction)
        assertEquals("ORIGINAL", prefs().getString("not_found", null))
        val before = effects.size
        model.openTrack(MusicMetadata("Moon", "Luna", url = spotify))
        until("opened without asking") { effects.size == before + 1 }
        assertNull(model.uiState.notFoundOffer)
    }

    @Test
    fun aSongKnownByNameAndMissingFromItsAppWaitsHereWhenItCameInAndIsSearchedThereWhenTapped() {
        shadowOf(app.packageManager).installPackage(installedApp(ytMusic, "YouTube Music"))
        prefs().edit().putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).commit()
        // YouTube Music answers, with nothing by that name.
        fake.handler = { request -> FakeSpotify.html(request, """{"title":"Dakare Ni Kita Onna","author_name":"Kingo Hamada"}""") }
        val model = model()
        model.refreshSystemState()
        idle()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.selectNotFoundAction(NotFoundAction.ASK)
        // Come in from Now Playing, with no link of its own to open instead, it stays here to say so.
        model.resolveIncoming("Moon by Luna\nhttps://www.google.com/search?q=Moon+by+Luna")
        until("found missing") { model.uiState.resultMissing && !model.lookingUp }
        idle()
        assertEquals(emptyList<Effect>(), effects)
        // A tap on its app searches there.
        model.openResult()
        until("searched") { effects.isNotEmpty() }
        val opened = effects.single() as Effect.Open
        assertEquals("https://music.youtube.com/search?q=Moon%20Luna" to ytMusic, opened.url to opened.packageName)
    }

    @Test
    fun aSongOfAListStillLookedUpNeverOpensOnceAnotherIsTapped() {
        val model = ytMusicModel(FakePlayback().apply { access = true })
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.selectNotFoundAction(NotFoundAction.SEARCH)
        val asked = CountDownLatch(1)
        val held = CountDownLatch(1)
        val answer = fake.handler
        fake.handler = { request -> asked.countDown(); held.await(); answer(request) }
        var lookup = emptySet<Job>()
        try {
            val before = model.jobs()
            model.openTrack(MusicMetadata("Moon", "Luna"))
            until("the lookup asks") { asked.count == 0L }
            lookup = model.jobs() - before
            assertTrue(model.uiState.isMatching)
            // Another one opens by its own link, and the one looked up is dropped.
            model.openTrack(MusicMetadata("A", "x", url = ytLink))
            until("opened") { effects.size == 1 }
            assertFalse(model.uiState.isMatching)
        } finally {
            held.countDown()
        }
        ended(lookup)
        assertEquals(1, effects.size)
        // Looked up to the end, it opens, and says it's done.
        model.openTrack(MusicMetadata("Moon", "Luna"))
        until("searched") { effects.size == 2 }
        assertFalse(model.uiState.isMatching)
    }

    @Test
    fun aSongOfAListStillLookedUpIsDroppedForTheWholeListOrAnotherApp() {
        fun dropped(model: MainViewModel, instead: (MainViewModel) -> Unit) {
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            model.selectNotFoundAction(NotFoundAction.SEARCH)
            val asked = CountDownLatch(1)
            val held = CountDownLatch(1)
            val answer = fake.handler
            fake.handler = { request -> asked.countDown(); held.await(); answer(request) }
            var lookup = emptySet<Job>()
            try {
                val before = model.jobs()
                model.openTrack(MusicMetadata("Moon", "Luna"))
                until("the lookup asks") { asked.count == 0L }
                lookup = model.jobs() - before
                assertTrue(model.uiState.isMatching)
                instead(model)
            } finally {
                held.countDown()
            }
            ended(lookup)
            assertTrue(effects.none { "Moon" in (it as? Effect.Open)?.url.orEmpty() })
        }
        dropped(ytMusicModel(FakePlayback().apply { access = true })) { it.playAll() }
        // The song's no longer looked up the moment the list's own songs are.
        dropped(playlistModel(FakePlayback().apply { access = true }, MusicService.YOUTUBE_MUSIC)) { model ->
            model.playAll()
            assertEquals(0 to 2, model.uiState.queueProgress)
            assertFalse(model.uiState.isMatching)
        }
        dropped(ytMusicModel(FakePlayback().apply { access = true })) { it.openOriginal() }
        dropped(ytMusicModel(FakePlayback().apply { access = true })) { model ->
            model.selectResultDestination(model.uiState.destinations.first { it != model.uiState.resultDestination })
        }
        // In an app that takes no list, as Tidal, the first song is asked for instead.
        val playback = FakePlayback().apply { access = true }
        dropped(playlistModel(playback, MusicService.TIDAL)) { it.playAll() }
        until("asked for the first song") { playback.songsAsked.isNotEmpty() }
        val (song, app) = playback.songsAsked.single()
        assertEquals("First Song", song.title)
        assertEquals(MusicService.TIDAL.packageName, app)
    }

    private val playlistLink = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
    private val queueLink = "https://music.youtube.com/watch?v=first000000&list=TLGGqueue"

    /** A model whose songs go to [service], on the phone, with a playlist of two songs looked up and shown, YouTube finding the first. */
    private fun playlistModel(playback: FakePlayback, service: MusicService, found: Boolean = true, playQueue: PlayQueue? = null): MainViewModel {
        val embed = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[
            {"title":"First Song","subtitle":"Band"},{"title":"Second Song","subtitle":""}]}}}}}}</script>"""
        fake.handler = { request ->
            when {
                request.url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, embed)
                request.url.encodedPath == "/watch_videos" -> FakeSpotify.html(request, "").newBuilder().code(303)
                    .header("Location", "https://www.youtube.com/watch?v=first000000&list=TLGGqueue").build()
                request.url.host == "music.youtube.com" && found -> FakeSpotify.html(request, """{"contents":[{"musicResponsiveListItemRenderer":{
                    "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"First Song"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Band • Album • 3:00"}]}}}],
                    "playlistItemData":{"videoId":"first000000"}}}]}""")
                request.url.host == "music.youtube.com" -> FakeSpotify.html(request, "{}")
                else -> FakeSpotify.html(request, FakeSpotify.trackPage("Road Trip | Spotify", "playlist"))
            }
        }
        shadowOf(app.packageManager).installPackage(installedApp(service.packageName, "Music"))
        prefs().edit().putString("default_target", service.name).commit()
        val model = model(playback = playback, playQueue = playQueue)
        model.refreshSystemState()
        idle()
        model.onUrlChange(playlistLink)
        model.resolveTypedInput()
        until("looked the playlist up") { model.uiState.result?.tracks?.size == 2 && !model.uiState.isLoading }
        return model
    }

    @Test
    fun everyMusicAppOnThePhoneIsKnownToThePracticeOfCards() {
        shadowOf(app.packageManager).installPackage(installedApp("com.spotify.music", "Spotify"))
        shadowOf(app.packageManager).installPackage(installedApp("app.morphe.android.apps.youtube.music", "Morphe"))
        val model = model(playback = FakePlayback())
        model.refreshSystemState()
        idle()
        until("the apps are read") { model.uiState.musicApps.size == 2 }
        assertEquals(setOf("com.spotify.music", "app.morphe.android.apps.youtube.music"), model.uiState.musicApps.toSet())
    }

    @Test
    fun aPlaylistPlaysAllAtOnceInTheMusicAppsPlayerOrSaysWhenYouTubeFindsNone() {
        val playback = FakePlayback().apply { access = true }
        val model = playlistModel(playback, MusicService.YOUTUBE_MUSIC)
        // The app plays the list as soon as it is asked.
        appPlays(playback)
        model.playAll()
        until("asked for the list") { playback.listsAsked.isNotEmpty() }
        assertEquals(listOf(ytMusic to queueLink), playback.listsAsked.toList())
        assertEquals("First Song", model.uiState.player?.song?.title)
        until("done asking") { model.uiState.queueProgress == null }
        // Shuffled, the whole list is, then asked for the same way.
        model.closePlayer()
        model.playAll(shuffled = true)
        until("asked again") { playback.listsAsked.size == 2 }
        until("done asking again") { model.uiState.queueProgress == null }
        // The app won't play it in the background: it is opened on the list, no player.
        model.closePlayer()
        playback.canPlaySongs = false
        model.playAll()
        until("opened") { playback.opened.isNotEmpty() }
        assertEquals(ytMusic to queueLink, playback.opened.single())
        playsOn()
        until("done opening") { model.uiState.queueProgress == null }
        // Where YouTube finds none of its songs there is nothing to play.
        val none = playlistModel(FakePlayback().apply { access = true }, MusicService.YOUTUBE_MUSIC, found = false)
        none.playAll()
        until("said so") { none.uiState.error == AppError.NOT_FOUND }
        assertNull(none.uiState.queueProgress)
        assertNull(none.uiState.player)
    }

    @Test
    fun playingASpotifyListDoesNotAskForTheFirstSongAgainWhenOpeningSearch() {
        val playback = FakePlayback().apply { access = true }
        val model = playlistModel(playback, MusicService.SPOTIFY)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        for ((status, attempts) in listOf(503 to 2, 429 to 1)) {
            val asked = java.util.concurrent.atomic.AtomicInteger()
            fake.handler = { request ->
                if (request.url.host == "labs.api.listenbrainz.org") asked.incrementAndGet()
                FakeSpotify.html(request, "Try later", code = status)
            }
            effects.clear()
            model.playAll()
            until("opened search after $status") { effects.any { it is Effect.Open } }
            val opened = effects.filterIsInstance<Effect.Open>().single()
            assertEquals(MusicService.SPOTIFY.packageName, opened.packageName)
            assertTrue(opened.url.startsWith("https://open.spotify.com/search/"))
            assertEquals("ListenBrainz requests after $status", attempts, asked.get())
            assertFalse(model.uiState.isMatching)
        }
    }

    @Test
    fun aPlaylistForAnAppThatTakesNoListPlaysItsFirstSongByNameOrOpensItThereWhenItCant() {
        val playback = FakePlayback().apply { access = true }
        val model = playlistModel(playback, MusicService.TIDAL)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.playAll()
        until("asked for the first song") { playback.songsAsked.isNotEmpty() }
        assertEquals(MusicMetadata("First Song", "Band") to MusicService.TIDAL.packageName, playback.songsAsked.single().let { (song, app) -> song.copy(url = null, type = ItemType.TRACK) to app })
        assertEquals("First Song", model.uiState.player?.song?.title)
        assertTrue(effects.isEmpty())
        // Not asked in the background, the player is closed and the song opened in the app.
        model.closePlayer()
        playback.canPlaySongs = false
        model.playAll()
        until("opened in the app") { effects.isNotEmpty() }
        assertNull(model.uiState.player)
        assertEquals(MusicService.TIDAL.packageName, (effects.single() as Effect.Open).packageName)
    }

    @Test
    fun aPlaylistsSongsShowTheirCoversAsFoundKeepThemInRecentWhenLeftPartwayAndFindTheRestWhenOpenedAgain() {
        val embed = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[
            {"title":"First Song","subtitle":"Band"},{"title":"Second Song","subtitle":"Band"}]}}}}}}</script>"""
        fun deezer(title: String) = """{"data":[{"title":"$title","artist":{"name":"Band"},"album":{"cover_big":"https://covers.test/$title"}}]}"""
        val asked = CountDownLatch(1)
        val held = CountDownLatch(1)
        fake.handler = { request ->
            when {
                request.url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, embed)
                request.url.host != "api.deezer.com" -> FakeSpotify.html(request, FakeSpotify.trackPage("Road Trip | Spotify", "playlist"))
                "First" in request.url.toString() -> FakeSpotify.html(request, deezer("First Song"))
                else -> {
                    asked.countDown()
                    held.await()
                    FakeSpotify.html(request, deezer("Second Song"))
                }
            }
        }
        val model = model()
        var lookup = emptySet<Job>()
        try {
            val before = model.jobs()
            model.onUrlChange(playlistLink)
            model.resolveTypedInput()
            until("the second cover is asked for") { asked.count == 0L }
            lookup = model.jobs() - before
            until("the first cover shows") { model.uiState.result?.tracks?.firstOrNull()?.artworkUrl == "https://covers.test/First Song" }
            assertNull(model.uiState.result?.tracks?.get(1)?.artworkUrl)
            // Left before the second is found: the first stays with the playlist in Recent, and the second is no longer looked for.
            model.clear()
        } finally {
            held.countDown()
        }
        ended(lookup)
        assertEquals(listOf("https://covers.test/First Song", null), model.uiState.history.single().metadata.tracks.map { it.artworkUrl })
        // Opened again from Recent, the cover still missing is looked for.
        model.showHistoryEntry(model.uiState.history.single())
        until("the second cover shows") { model.uiState.result?.tracks?.getOrNull(1)?.artworkUrl == "https://covers.test/Second Song" }
    }

    /** The old watch must stop even when the chosen app keeps playing the same song. */
    private fun pendingQobuzAction(action: (MainViewModel, FakePlayback, MutableList<Effect>) -> Unit) {
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = "com.spotify")
            playing.value = following()
        }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var looked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> looked++; "https://play.qobuz.com/track/2" }, { true }, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.viewModelScope.launch { model.watchPlayingNow() }
        idle()
        model.peekPlayingNow()
        idle()
        numbers.prepare(MusicMetadata("Pending", "Artist"), MusicService.QOBUZ.packageName, "https://play.qobuz.com/track/1").started(true)
        assertEquals(1, looked)
        try {
            action(model, playback, effects)
            pass(QobuzNumbers.WAIT_MS * 2)
            assertTrue(playback.opened.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun askingThePlayersAppAgainCancelsThePendingQobuzRetry() = pendingQobuzAction { model, playback, _ ->
        playback.playing.value = null
        until("the app let go") { model.uiState.player?.following == null }
        model.playerPlayPause()
        idle()
        assertEquals(1, playback.songsAsked.size)
    }

    @Test
    fun pausingThePlayerCancelsThePendingQobuzRetry() = pendingQobuzAction { model, playback, _ ->
        model.playerPlayPause()
        assertEquals(listOf(false), playback.plays.toList())
    }

    @Test
    fun bringingThePlayersAppForwardCancelsThePendingQobuzRetry() = pendingQobuzAction { model, _, effects ->
        model.openPlayerApp()
        idle()
        assertEquals(Effect.Show("com.spotify", finishAfterOpen = false, saysWhenItFails = false), effects.single())
    }

    @Test
    fun clearingTheSongCancelsThePendingQobuzRetry() = pendingQobuzAction { model, _, _ ->
        model.clear()
        assertNull(model.uiState.result)
    }

    @Test
    fun aNonMusicVideoCancelsThePendingQobuzRetryBeforeBeingHandedOn() = pendingQobuzAction { model, _, effects ->
        fake.handler = { request -> FakeSpotify.html(request, """{"x":{"musicVideoType":"MUSIC_VIDEO_TYPE_UGC"}}""") }
        val video = "https://www.youtube.com/watch?v=aaaaaaaaaaa"
        model.setOnlyMusicVideos(true)
        model.resolveIncoming(video)
        until("video handed on") { effects.any { it is Effect.Open } }
        assertEquals(video, (effects.last() as Effect.Open).url)
    }

    @Test
    fun onlyMusicVideosTurnedOffShowsOffAndStaysOff() {
        val model = model()
        assertTrue(model.uiState.onlyMusicVideos)
        model.setOnlyMusicVideos(false)
        assertFalse(model.uiState.onlyMusicVideos)
        assertFalse(model().uiState.onlyMusicVideos)
    }

    @Test
    fun playingAnAlreadyPlayingSongCancelsThePendingQobuzWatch() {
        val spotify = MusicService.SPOTIFY.packageName
        prefs().edit().putString("default_target", MusicService.SPOTIFY.name).commit()
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = spotify)
            playing.value = following(app = spotify)
        }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        val numbers = QobuzNumbers(playback, { _, _ -> "https://play.qobuz.com/track/2" }, { true }, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        try {
            model.openNamedSong(song.title, song.artist)
            until("song ready") { model.uiState.destinationUrls.isNotEmpty() }
            numbers.prepare(MusicMetadata("Pending", "Artist"), MusicService.QOBUZ.packageName, "https://play.qobuz.com/track/1").started(true)
            model.playResult()
            pass(QobuzNumbers.WAIT_MS * 2)
            assertTrue(playback.songsAsked.isEmpty())
            assertTrue(playback.plays.isEmpty())
            assertTrue(playback.opened.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aBackgroundQobuzOpenIsntHeldByItsStore() {
        fake.handler = { request -> FakeSpotify.html(request, """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Hush">Hush</a>
                <p class="ListItem__artists">Band • Album</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;1"></button>
            </div></li>""") }
        val qobuz = MusicService.QOBUZ.packageName
        shadowOf(app.packageManager).installPackage(installedApp(qobuz, "Music"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val playback = FakePlayback().apply { access = true; canPlaySongs = false }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var looked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> looked++; kotlinx.coroutines.awaitCancellation() }, { true }, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        try {
            model.openNamedSong(song.title, song.artist)
            until("song ready") { model.uiState.destinationUrls.isNotEmpty() }
            model.playResult()
            until("first open") { playback.opened.isNotEmpty() }
            assertEquals(1, looked)
            // And what's asked next stops the retry, the old song staying where it is.
            model.openPlayerApp()
            idle()
            assertTrue(effects.any { it is Effect.Show })
            pass(QobuzNumbers.WAIT_MS * 2)
            assertEquals(listOf(qobuz to "https://play.qobuz.com/track/1"), playback.opened.toList())
            assertTrue(effects.none { it is Effect.Open })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aBackgroundQobuzOpenStartsItsPlaybackWatch() = watchedQobuzOpen { playback, qobuz ->
        pass(QobuzNumbers.WAIT_MS)
        assertEquals(listOf(qobuz to "https://play.qobuz.com/track/1", qobuz to "https://play.qobuz.com/track/2"), playback.opened.toList())
    }

    @Test
    fun resumingQobuzAfterTheComeBackDoesNotOpenItsOtherNumber() {
        // A phone session can stay ahead of a remote Qobuz session in nowPlaying, even
        // though Qobuz's own session says it plays the song and can be followed by name.
        val onThePhone = Heard.Song(MusicMetadata("Another song", "Another artist"), null, app = MusicService.SPOTIFY.packageName)
        watchedQobuzOpen(onThePhone) { playback, qobuz ->
            playback.playing.value = following(app = qobuz)
            playsOn()
            until("Crosstune came back") { playback.cameBack == 1 }
            playback.playing.value = following(playing = false, app = qobuz)
            until("the Qobuz session was asked to resume") { playback.plays == listOf(true) }
            assertEquals(listOf(qobuz), playback.playedApps)
            pass(QobuzNumbers.WAIT_MS)
            // Play on in that session, not by opening an alternate link from the beginning.
            assertEquals(listOf(qobuz to "https://play.qobuz.com/track/1"), playback.opened.toList())
        }
    }

    private fun watchedQobuzOpen(onThePhone: Heard.Song? = null, check: (FakePlayback, String) -> Unit) {
        fake.handler = { request -> FakeSpotify.html(request, """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Hush">Hush</a>
                <p class="ListItem__artists">Band • Album</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;1"></button>
            </div></li>""") }
        val qobuz = MusicService.QOBUZ.packageName
        shadowOf(app.packageManager).installPackage(installedApp(qobuz, "Music"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val playback = FakePlayback().apply {
            access = true
            canPlaySongs = false
            this.onThePhone = onThePhone
        }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var looked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> looked++; "https://play.qobuz.com/track/2" }, { true }, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        try {
            model.openNamedSong(song.title, song.artist)
            until("song ready") { model.uiState.destinationUrls.isNotEmpty() }
            model.playResult()
            until("first open") { playback.opened.isNotEmpty() }
            check(playback, qobuz)
            assertEquals(1, looked)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun onlyASongOpenedInQobuzsAppByItsNumberIsWatched() {
        val song = """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Thriller">Thriller</a>
                <p class="ListItem__artists">Michael Jackson • Thriller</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;625089"></button>
            </div></li>"""
        var found = true
        fake.handler = { request ->
            when {
                request.url.host == "www.qobuz.com" -> FakeSpotify.html(request, if (found) song else "")
                else -> FakeSpotify.html(request, """{"title":"Thriller","author_name":"Michael Jackson"}""")
            }
        }
        val playback = FakePlayback().apply { access = true }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var asked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> asked++; "https://play.qobuz.com/track/2" }, app::hasApp, scope)
        fun opened(service: MusicService?, link: String = ytLink, action: (MainViewModel) -> Unit = { it.openResult() }): Int {
            asked = 0
            playback.opened.clear()
            service?.let { shadowOf(app.packageManager).installPackage(installedApp(it.packageName, "Music")) }
            prefs().edit().putString("default_target", service?.name ?: MusicService.QOBUZ.name).commit()
            val model = model(playback = playback, qobuzNumbers = numbers)
            model.refreshSystemState()
            idle()
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            model.onUrlChange(link)
            model.resolveTypedInput()
            until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
            until("destination prepared") { model.uiState.destinationUrls[model.uiState.resultDestination] != null }
            // A previous handoff must lose its retry even when this one is another app or a search.
            numbers.prepare(MusicMetadata("Previous", "Artist"), MusicService.QOBUZ.packageName, "https://play.qobuz.com/track/99").started(true)
            asked = 0
            playback.opened.clear()
            action(model)
            until("opened") { effects.isNotEmpty() || model.uiState.resultMissing }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(QobuzNumbers.WAIT_MS))
            idle()
            if (service != MusicService.QOBUZ || !found) assertTrue(playback.opened.isEmpty())
            return asked
        }
        try {
            // Not installed, it opens on the web, where nothing's seen to play.
            assertEquals(0, opened(null))
            assertEquals(1, opened(MusicService.QOBUZ))
            // Any other app's left alone, and a search has no number to swap.
            assertEquals(0, opened(MusicService.DEEZER))
            assertEquals(0, opened(MusicService.DEEZER, action = { it.searchResult() }))
            assertEquals(0, opened(MusicService.DEEZER, action = { it.openOriginal() }))
            assertEquals(0, opened(MusicService.DEEZER, action = {
                it.openTrack(MusicMetadata("Next", "Artist", url = "https://www.deezer.com/track/42"))
            }))
            // Another song, as one looked up before is opened on the number kept with it.
            found = false
            assertEquals(0, opened(MusicService.QOBUZ, "https://music.youtube.com/watch?v=aaaaaaaaaaa"))
            assertEquals(0, opened(MusicService.QOBUZ, "https://music.youtube.com/watch?v=bbbbbbbbbbb", action = { it.searchResult() }))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aSongOpenedBeforeAndroidSaidWhatsInstalledIsStillWatched() {
        // A link that came in with Qobuz's number kept opens at once, while the look at what's installed is still running.
        val song = """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Thriller">Thriller</a>
                <p class="ListItem__artists">Michael Jackson • Thriller</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;625089"></button>
            </div></li>"""
        fake.handler = { request ->
            when {
                request.url.host == "www.qobuz.com" -> FakeSpotify.html(request, song)
                else -> FakeSpotify.html(request, """{"title":"Thriller","author_name":"Michael Jackson"}""")
            }
        }
        val playback = FakePlayback().apply { access = true }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var asked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> asked++; null }, app::hasApp, scope)
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        idle()
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.QOBUZ.packageName, "Qobuz"))
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        assertEquals(emptySet<MusicService>(), model.uiState.installed)
        model.openResult()
        until("opened") { effects.isNotEmpty() }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(QobuzNumbers.WAIT_MS))
        idle()
        scope.cancel()
        assertEquals(1, asked)
    }

    @Test
    fun aCoverPlayedForASongAskedByNameGivesWayToTheExactLink() {
        // Asked by name, Qobuz played a tribute album for Despacito, and K-Pop All-Stars for Gangnam Style, though it has both.
        val page = """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Despacito">Despacito</a>
                <p class="ListItem__artists">Luis Fonsi • Vida</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;39267477"></button>
            </div></li>"""
        fake.handler = { request ->
            when {
                request.url.host == "www.qobuz.com" -> FakeSpotify.html(request, page)
                else -> FakeSpotify.html(request, """{"title":"Despacito","author_name":"Luis Fonsi"}""")
            }
        }
        val qobuz = MusicService.QOBUZ.packageName
        shadowOf(app.packageManager).installPackage(installedApp(qobuz, "Qobuz"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val playback = FakePlayback().apply { access = true; quietYet = true }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var looked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> looked++; null }, { true }, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        idle()
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        fun plays(title: String, artist: String) {
            playback.onThePhone = Heard.Song(MusicMetadata(title, artist), null, app = qobuz)
        }
        // The right artist, whatever else the app calls it: it stays in the background.
        model.playResult()
        until("asked by name") { playback.songsAsked.isNotEmpty() }
        plays("Despacito (Remastered)", "Luis Fonsi")
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(playback.opened.isEmpty())
        // Someone else's: the song's own link plays what was asked for.
        model.closePlayer()
        playback.onThePhone = null
        playback.songsAsked.clear()
        model.playResult()
        until("asked by name again") { playback.songsAsked.isNotEmpty() }
        plays("Despacito (Tribute To Luis Fonsi)", "Brava HitMakers")
        until("opened on its link") { playback.opened.isNotEmpty() }
        assertEquals(qobuz to "https://play.qobuz.com/track/39267477", playback.opened.single())
        assertTrue(playback.plays.isEmpty())
        // Opened on its number, that's watched as well, as it may stay on a loading page.
        playback.onThePhone = null
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(QobuzNumbers.WAIT_MS))
        until("watched") { looked == 1 }
        scope.cancel()
    }

    @Test
    fun aCoverPlayedForASongThatIsntThereIsPausedAndSaysSo() {
        fake.handler = { request ->
            when {
                request.url.host == "www.qobuz.com" -> FakeSpotify.html(request, "")
                else -> FakeSpotify.html(request, """{"title":"Song","author_name":"Band"}""")
            }
        }
        val qobuz = MusicService.QOBUZ.packageName
        shadowOf(app.packageManager).installPackage(installedApp(qobuz, "Qobuz"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val playback = FakePlayback().apply { access = true; quietYet = true }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        // Asked before the lookup has said it isn't there, as a link handed in is.
        model.playResult()
        until("asked by name") { playback.songsAsked.isNotEmpty() }
        playback.onThePhone = Heard.Song(MusicMetadata("Song (Tribute)", "Someone Else"), null, app = qobuz)
        until("paused it") { playback.plays.isNotEmpty() }
        assertEquals(listOf(false), playback.plays.toList())
        until("closed the player") { model.uiState.player == null }
        assertTrue(model.uiState.resultMissing)
        assertTrue(playback.opened.isEmpty())
    }

    @Test
    fun aSongOfAListOpenedInQobuzsAppIsWatchedOnlyWhenOpenedByItsNumber() {
        val song = """
            <li><div class="ListItem">
                <a href="/x/album/slug/a1" class="ListItem__title" title="Thriller">Thriller</a>
                <p class="ListItem__artists">Michael Jackson • Thriller</p>
                <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;625089"></button>
            </div></li>"""
        var found = true
        fake.handler = { request -> FakeSpotify.html(request, if (found) song else "") }
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.QOBUZ.packageName, "Qobuz"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        val playback = FakePlayback().apply { access = true }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate)
        var asked = 0
        val numbers = QobuzNumbers(playback, { _, _ -> asked++; null }, app::hasApp, scope)
        val model = model(playback = playback, qobuzNumbers = numbers)
        model.refreshSystemState()
        idle()
        val effects = mutableListOf<Effect>()
        model.viewModelScope.launch { model.effects.collect { effects += it } }
        model.selectNotFoundAction(NotFoundAction.SEARCH)
        try {
            model.openTrack(MusicMetadata("Thriller", "Michael Jackson"))
            until("opened on its number") { effects.size == 1 }
            assertTrue((effects[0] as Effect.Open).url.endsWith("/track/625089"))
            assertEquals(1, asked)
            // A search has no number to swap.
            found = false
            model.openTrack(MusicMetadata("Song Not There", "Band"))
            until("searched") { effects.size == 2 }
            assertTrue("search" in (effects[1] as Effect.Open).url)
            assertEquals(1, asked)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun anAppSeenToHaveTheSongIsntTakenForACoverWhateverItCallsTheArtist() {
        fake.handler = { request ->
            when {
                request.url.host == "www.qobuz.com" -> FakeSpotify.html(request, """
                    <li><div class="ListItem">
                        <a href="/x/album/slug/a1" class="ListItem__title" title="Despacito">Despacito</a>
                        <p class="ListItem__artists">Luis Fonsi • Vida</p>
                        <button data-url="&#x2F;v4&#x2F;ajax&#x2F;popin-add-cart&#x2F;track&#x2F;39267477"></button>
                    </div></li>""")
                else -> FakeSpotify.html(request, """{"title":"Despacito","author_name":"Luis Fonsi"}""")
            }
        }
        val qobuz = MusicService.QOBUZ.packageName
        shadowOf(app.packageManager).installPackage(installedApp(qobuz, "Qobuz"))
        prefs().edit().putString("default_target", MusicService.QOBUZ.name).commit()
        // What the phone says it plays names someone else, and it was already on that as it's asked.
        val playback = FakePlayback().apply { access = true; onThePhone = Heard.Song(MusicMetadata("Despacito", "Fonsi Family"), null, app = qobuz) }
        val model = model(playback = playback)
        model.refreshSystemState()
        idle()
        model.onUrlChange(ytLink)
        model.resolveTypedInput()
        until("looked the song up") { model.uiState.result != null && !model.uiState.isLoading }
        model.playResult()
        until("asked by name") { playback.songsAsked.isNotEmpty() }
        playback.playing.value = following(app = qobuz)
        until("done playing it") { !model.uiState.playingResult }
        assertTrue(playback.opened.isEmpty())
        assertTrue(playback.plays.isEmpty())
    }

    /** Opens the links of [sources], as Settings → Open links from does, with YouTube Music where songs play. */
    private fun listeningInYouTubeMusicWithLinksFrom(vararg sources: MusicService) {
        DestinationStore(prefs()).setDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        sources.forEach { LinkInterception(app).setEnabled(it, true) }
        // Gone through once, so a change can be seen to bring it back; and on a version that keeps what Crosstune
        // turned off, so YouTube Music's links being off is the user's own doing.
        prefs().edit().putBoolean("link_settings_helper_dismissed", true).putStringSet("links_off_for_the_app", emptySet()).commit()
    }

    private val fourSources = setOf(MusicService.SPOTIFY, MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.TIDAL)

    @Test
    fun linksTurnedOffForTheMusicAppOpenHereAgainOnceSongsPlayElsewhere() {
        listeningInYouTubeMusicWithLinksFrom(*fourSources.toTypedArray())
        val model = model()
        model.refreshSystemState()
        assertEquals(fourSources, model.uiState.intercepted)
        assertFalse(model.uiState.showLinkSettingsHelper)

        // TIDAL's links would only go back to TIDAL.
        model.selectDefault(Destination.Service(MusicService.TIDAL))
        assertEquals(fourSources - MusicService.TIDAL, model.uiState.intercepted)
        assertFalse(model.uiState.showLinkSettingsHelper)

        // Playing in YouTube Music again, they're worth opening here again, and Android may have to allow them again.
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(fourSources, model.uiState.intercepted)
        assertTrue(model.uiState.showLinkSettingsHelper)
        // Once back, they're nothing Crosstune turned off any more.
        assertTrue(prefs().getStringSet("links_off_for_the_app", null).orEmpty().isEmpty())

        // A web frontend is somewhere else to play songs too.
        model.selectDefault(Destination.Service(MusicService.TIDAL))
        model.selectDefault(Destination.Alternative(Frontend.INVIDIOUS))
        assertEquals(fourSources, model.uiState.intercepted)
    }

    @Test
    fun linksTheUserTurnedOffStayOffAfterTheirAppIsPickedAndLeft() {
        listeningInYouTubeMusicWithLinksFrom(*fourSources.toTypedArray())
        val model = model()
        model.setIntercepted(MusicService.TIDAL, false)
        model.selectDefault(Destination.Service(MusicService.TIDAL))
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(fourSources - MusicService.TIDAL, model.uiState.intercepted)

        // Turned off by Crosstune, then on and off again by the user, the choice is the user's.
        model.setIntercepted(MusicService.DEEZER, true)
        model.selectDefault(Destination.Service(MusicService.DEEZER))
        assertFalse(MusicService.DEEZER in model.uiState.intercepted)
        model.setIntercepted(MusicService.DEEZER, true)
        model.setIntercepted(MusicService.DEEZER, false)
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(setOf(MusicService.SPOTIFY, MusicService.APPLE_MUSIC), model.uiState.intercepted)
    }

    @Test
    fun linksTurnedOffForTheMusicAppComeBackAfterARestart() {
        listeningInYouTubeMusicWithLinksFrom(*fourSources.toTypedArray())
        val before = model()
        before.selectDefault(Destination.Service(MusicService.TIDAL))
        assertFalse(LinkInterception(app).isEnabled(MusicService.TIDAL))
        before.onClearedForTest()

        val after = model()
        after.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(fourSources, after.uiState.intercepted)
    }

    @Test
    fun linksTurnedOffWhenTheirRuleGoesOpenHereAgainWithARule() {
        listeningInYouTubeMusicWithLinksFrom(MusicService.SPOTIFY, MusicService.YOUTUBE_MUSIC)
        DestinationStore(prefs()).setRule(MusicService.YOUTUBE_MUSIC, Destination.Service(MusicService.SPOTIFY))
        val model = model()
        model.refreshSystemState()
        assertEquals(setOf(MusicService.SPOTIFY, MusicService.YOUTUBE_MUSIC), model.uiState.intercepted)

        // Without the rule they'd only go back to YouTube Music, where songs still play.
        model.setRule(MusicService.YOUTUBE_MUSIC, null)
        assertEquals(setOf(MusicService.SPOTIFY), model.uiState.intercepted)
        model.setRule(MusicService.YOUTUBE_MUSIC, Destination.Service(MusicService.APPLE_MUSIC))
        assertEquals(setOf(MusicService.SPOTIFY, MusicService.YOUTUBE_MUSIC), model.uiState.intercepted)
        assertTrue(model.uiState.showLinkSettingsHelper)

        // Picked as the music app, a rule for its links brings them back too.
        model.selectDefault(Destination.Service(MusicService.SPOTIFY))
        assertFalse(MusicService.SPOTIFY in model.uiState.intercepted)
        model.setRule(MusicService.SPOTIFY, Destination.Service(MusicService.DEEZER))
        assertTrue(MusicService.SPOTIFY in model.uiState.intercepted)
    }

    /** An install from before Crosstune kept what it turned off: TIDAL is the music app, and its links are off. */
    private fun updatedWithTidalsLinksOff() {
        DestinationStore(prefs()).setDefault(Destination.Service(MusicService.TIDAL))
        (fourSources - MusicService.TIDAL).forEach { LinkInterception(app).setEnabled(it, true) }
    }

    private fun takenAsTurnedOff(): Set<String>? = prefs().getStringSet("links_off_for_the_app", null)

    @Test
    fun anUpdateWithTheMusicAppsLinksOffGetsThemBackOnceSongsPlayElsewhere() {
        updatedWithTidalsLinksOff()
        val model = model()
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(fourSources, model.uiState.intercepted)
    }

    @Test
    fun theMusicAppsLinksOffAreTakenAsCrosstunesOnlyOnce() {
        // Written already, even with nothing in it, they're the user's.
        updatedWithTidalsLinksOff()
        prefs().edit().putStringSet("links_off_for_the_app", emptySet()).commit()
        model().selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(fourSources - MusicService.TIDAL, LinkInterception(app).let { links -> fourSources.filter(links::isEnabled).toSet() })

        // With nothing to take, the first start writes it all the same, so links turned off after it stay off.
        prefs().edit().clear().putBoolean("setup_complete", true).commit()
        updatedWithTidalsLinksOff()
        LinkInterception(app).setEnabled(MusicService.TIDAL, true)
        model().onClearedForTest()
        assertEquals(emptySet<String>(), takenAsTurnedOff())
        LinkInterception(app).setEnabled(MusicService.TIDAL, false)
        model().selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertFalse(LinkInterception(app).isEnabled(MusicService.TIDAL))
    }

    @Test
    fun onlyTheMusicAppsOwnLinksOffWithNoRuleAreTakenAsCrosstunes() {
        fun taken(phone: Phone = Phone.OTHER, setUp: () -> Unit = {}): Set<String>? {
            prefs().edit().clear().putBoolean("setup_complete", true).commit()
            MusicService.entries.filter { it.opensTappedLinks }.forEach { LinkInterception(app).setEnabled(it, false) }
            updatedWithTidalsLinksOff()
            setUp()
            model(phone = phone).onClearedForTest()
            return takenAsTurnedOff()
        }
        assertEquals(setOf("TIDAL"), taken())
        // A TV opens no links, so it turned none off.
        assertEquals(emptySet<String>(), taken(Phone.TV))
        // Shown in Crosstune first, the app's own links come here too, so Crosstune never turned them off.
        assertEquals(emptySet<String>(), taken { prefs().edit().putBoolean("links_in_crosstune", true).commit() })
        // Sent elsewhere by a rule, they were worth opening.
        assertEquals(emptySet<String>(), taken { DestinationStore(prefs()).setRule(MusicService.TIDAL, Destination.Service(MusicService.SPOTIFY)) })
        assertEquals(emptySet<String>(), taken { LinkInterception(app).setEnabled(MusicService.TIDAL, true) })
        // With no app picked, YouTube Music only stands in for one.
        assertEquals(emptySet<String>(), taken { prefs().edit().remove("default_target").commit() })
        // An app whose links Crosstune never opens, or a web frontend, had none to turn off.
        assertEquals(emptySet<String>(), taken { DestinationStore(prefs()).setDefault(Destination.Service(MusicService.QOBUZ)) })
        assertEquals(emptySet<String>(), taken { DestinationStore(prefs()).setDefault(Destination.Alternative(Frontend.INVIDIOUS)) })
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12LinksBackOnAskForANewLinkTestThoughOnePassed() {
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.TIDAL.packageName, "TIDAL"))
        listeningInYouTubeMusicWithLinksFrom(*fourSources.toTypedArray())
        val model = model()
        model.refreshSystemState()
        idle()
        model.linkTested(testHost(MusicService.TIDAL))
        val tidalApp = Need.StopApp(LinkApp(MusicService.TIDAL.packageName, "TIDAL")).key
        assertTrue(tidalApp in model.uiState.linksTested)
        assertEquals(true, model.uiState.linksCheck())
        model.selectDefault(Destination.Service(MusicService.TIDAL))
        assertEquals(true, model.uiState.linksCheck())

        // Back on, Android may ask which app opens them again, so the links show to fix; TIDAL's app was checked already.
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        assertEquals(false, model.uiState.linksCheck())
        assertTrue(tidalApp in model.uiState.linksTested)
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12ALinkTurnedOnByHandAsksForANewLinkTestThoughOnePassed() {
        listeningInYouTubeMusicWithLinksFrom(*fourSources.toTypedArray())
        val model = model()
        model.refreshSystemState()
        model.linkTested(testHost(MusicService.SPOTIFY))
        // Turning one off leaves the rest as they were tested.
        model.setIntercepted(MusicService.DEEZER, false)
        assertEquals(true, model.uiState.linksCheck())
        model.setIntercepted(MusicService.YOUTUBE, true)
        assertEquals(false, model.uiState.linksCheck())
    }

    /** Whether the fix list has Crosstune's links done: null when Android can't tell. */
    private fun UiState.linksCheck(): Boolean? = checks().single { it.need == Need.Links }.done

    @Test
    fun onATvPickingAndLeavingAMusicAppOpensNoLinks() {
        DestinationStore(prefs()).setDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        val model = model(phone = Phone.TV)
        model.selectDefault(Destination.Service(MusicService.TIDAL))
        model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
        model.setRule(MusicService.YOUTUBE_MUSIC, null)
        model.setRule(MusicService.YOUTUBE_MUSIC, Destination.Service(MusicService.SPOTIFY))
        assertTrue(model.uiState.intercepted.isEmpty())
    }

    @Test
    fun singingWithoutLyricsLanguagePassesNullLanguage() {
        val seen = mutableListOf<String?>()
        val called = CompletableDeferred<Unit>()
        val stub = object : SingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? {
                seen += language
                called.complete(Unit)
                return null
            }
        }
        val playback = FakePlayback()
        val lyrics = """[{"trackName":"Hush","artistName":"Band","duration":60,"syncedLyrics":"[00:01.00] One\n[00:04.00] Two\n[00:07.00] Three"}]"""
        lyricsModel(playback, answer = lyrics, app = following(), mayCalibrate = { true }, singing = stub)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
        idle()
        assertTrue(called.isCompleted)
        assertEquals(listOf<String?>(null), seen)
    }

    @Test
    fun heardReadingForAnUnpinnedSongIsNotPinnedToAnotherOfflineSong() = runBlocking {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        Readings.uniDic = null
        val dir = File(app.cacheDir, "unpinned-heard-reading").apply { deleteRecursively() }
        val file = File(dir, "heard.json")
        fun cache() = LookupCache(file, Dispatchers.Unconfined, maxEntries = 1)
        val onDisk = cache()
        val store = HeardReadingStore(onDisk)
        val kept = OfflineSongs(File(dir, "songs.json"), listOf(onDisk), null, Dispatchers.Unconfined)
        kept.keep(MusicMetadata("Other", "OtherBand", lengthMs = 60_000))
        val lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val timed = JSONArray().put(
            JSONObject().put("trackName", song.title).put("artistName", song.artist).put("duration", 40)
                .put("syncedLyrics", lines.mapIndexed { i, text -> "[00:%02d.00] %s".format((i + 1) * 3, text) }.joinToString("\n"))
        ).toString()
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") timed else "") }
        val clock = PlaybackClock(2_000, SystemClock.elapsedRealtime(), playing = true)
        val heardWords = listOf("あすの予定", "古い箱", "机の上", "乾いた紙").mapIndexed { i, text ->
            HeardWord(text, (i + 1) * 3_000L + SungAlignment.HEARD_LATE_MS - clock.positionMs)
        }
        val scorer = ReadingScorer { texts, silence, received ->
            for (text in texts) received(text, if (!silence && "あすの予定" in text) -5f else -30f)
            true
        }
        val recordings = Channel<Sung>(capacity = 1)
        val singing = object : SingingHearing {
            override var missesModel = false
            override var heardNoSound = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?
            ): Sung {
                val sung = recordings.receive()
                val window = checkNotNull(readings?.invoke(sung))
                val delivery = window.delivery ?: return sung.copy(readings = window.decode(scorer))
                delivery.start({ it.decode(scorer) }, {}, { it.decode(scorer) })
                return sung
            }
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun fetchModel() = false
        }
        val playback = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, app = "com.spotify")
            playing.value = following(playing = true).copy(clock = clock, durationMs = 40_000)
        }
        val finder = LyricsFinder(fake.inlineClient(), "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined)
        val model = model(
            playback = playback, lyricsFinder = finder, offline = kept, heardReadings = store,
            singing = singing, mayCalibrate = { true }, lookAhead = false
        )
        try {
            model.viewModelScope.launch { model.watchPlayingNow() }
            until("song on bar") { model.uiState.playingNow != null }
            model.peekPlayingNow()
            idle()
            model.playerLyrics()
            // An instant lookup can start recording before the dictionary and saved readings are ready.
            until("reading sheet ready") { model.learningField("heardReadingSheet") != null }
            assertEquals(Ruby("明日", "あした"), model.uiState.learning.lines.first().parts.first())
            recordings.send(Sung(clock.atMs, heardWords))
            until("heard reading applied") { model.uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) }
            val reopened = HeardReadingStore(cache())
            assertTrue(HeardReading(0, 0, "明日", "あした", "あす") in reopened.load(song, lines))
            reopened.save(MusicMetadata("Evictor", "Band"), lines, listOf(HeardReading(0, 0, "明日", "あした", "あす")))
            assertEquals(emptyList<HeardReading>(), reopened.load(song, lines))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun openingAYouTubeMusicSongPlayingInYouTubeTvContinuesThereOnlyWhenYouTubeMusicIsNotInstalled() {
        val url = "https://music.youtube.com/watch?v=sPmul8b17AU"
        val track = MusicMetadata("Night Song", "Band", ItemType.TRACK, url = url)
        fake.handler = { request -> FakeSpotify.html(request, """{"title":"Night Song","author_name":"Band"}""") }
        val youtubeTv = MusicService.YOUTUBE_MUSIC.appPackages.last()
        val playback = FakePlayback().apply {
            access = true
            playing.value = following(app = youtubeTv)
        }
        fun openTapped(): Effect {
            val model = model(playback = playback, lookAhead = false)
            val effects = mutableListOf<Effect>()
            model.viewModelScope.launch { model.effects.collect { effects += it } }
            model.selectDefault(Destination.Service(MusicService.YOUTUBE_MUSIC))
            model.showHistoryEntry(HistoryEntry(MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.TRACK, "sPmul8b17AU", url), track))
            until("song card open") { model.uiState.result != null }
            model.openResult(Destination.Service(MusicService.YOUTUBE_MUSIC), finishAfterOpen = false)
            until("effect sent") { effects.isNotEmpty() }
            return effects.single()
        }
        assertEquals(Effect.Show(youtubeTv, finishAfterOpen = false), openTapped())
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
        assertTrue(openTapped() is Effect.Open)
    }

    private companion object {
        /** How long UtaTen takes to answer: a slow one, as a test machine with much else to do may be. */
        const val UTATEN_MS = 200L
    }
}

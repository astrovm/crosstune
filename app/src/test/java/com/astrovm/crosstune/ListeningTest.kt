package com.astrovm.crosstune

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.swipeDown

import androidx.compose.ui.test.hasClickAction

import androidx.compose.ui.test.longClick

import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.graphics.asAndroidBitmap

import androidx.compose.ui.test.performSemanticsAction

import androidx.compose.ui.semantics.SemanticsActions

import androidx.lifecycle.ViewModelProvider

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import android.app.AppOpsManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.Manifest
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowMediaSessionManager
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.shadow.api.Shadow
import org.robolectric.android.controller.ServiceController
import android.view.WindowManager
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.widget.ImageView
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.app.NotificationManager
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.AudioManager
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import java.text.NumberFormat
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Crosstune naming a song playing nearby itself: asking for the microphone, listening, and what it finds. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h2000dp")
class ListeningTest {
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).let {
        it.isAccessible = true
        it.get(owner)
    }

    private fun chordFinder(activity: MainActivity): ChordFinder =
        field(ViewModelProvider(activity)[MainViewModel::class.java], "chordFinder") as ChordFinder

    private fun wikiPages(activity: MainActivity): ChordWikiPages = field(chordFinder(activity), "chordWiki") as ChordWikiPages

    @Test
    fun chordDiagnosticsDoNotLogSongNamesInNonDebuggableBuilds() {
        val debuggable = android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
        val originalFlags = app.applicationInfo.flags
        ShadowLog.setLoggable(ChordFinder.CHORD_LOG, android.util.Log.INFO)
        fake.handler = { FakeSpotify.html(it, "{}") }
        try {
            for ((debug, title) in listOf(false to "Release fixture", true to "Debug fixture")) {
                app.applicationInfo.flags = if (debug) originalFlags or debuggable else originalFlags and debuggable.inv()
                val activity = launch()
                assertEquals(debug, activity.applicationInfo.flags and debuggable != 0)
                val finder = chordFinder(activity)
                runBlocking { finder.chordsOf(MusicMetadata(title, "Fixture artist"), listOf("Fixture line"), timeoutMs = 100) }
                assertEquals(debug, ShadowLog.getLogsForTag(ChordFinder.CHORD_LOG).any { it.msg.contains("lookup title=$title ") })
                controller?.destroyAndSettle()
                controller = null
            }
        } finally {
            app.applicationInfo.flags = originalFlags
        }
    }

    private fun wikiWeb(view: android.view.View): android.webkit.WebView? = when (view) {
        is android.webkit.WebView -> view
        is android.view.ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { wikiWeb(view.getChildAt(it)) }
        else -> null
    }

    @Test
    fun chordWikiPagesFollowTheRecreatedActivity() {
        val first = launch()
        val model = ViewModelProvider(first)[MainViewModel::class.java]
        val pages = wikiPages(first)
        val oldRoot = first.window.decorView
        val normal = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch { pages.page("https://ja.chordwiki.org/") }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(wikiWeb(oldRoot))
        normal.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(normal.isCancelled)
        assertNull(wikiWeb(oldRoot))
        controller = requireNotNull(controller).recreate()
        val current = requireNotNull(controller).get()
        assertSame(model, ViewModelProvider(current)[MainViewModel::class.java])
        var result: Result<String>? = null
        val lookup = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch { result = runCatching { pages.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        val old = wikiWeb(oldRoot)
        val live = wikiWeb(current.window.decorView)
        assertTrue("old decor has page=${old != null}; live decor has page=${live != null}", old == null && live != null)
        prefs().edit().putString("theme", "DARK").commit()
        controller = requireNotNull(controller).recreate()
        shadowOf(Looper.getMainLooper()).idle()
        // The lookup's screen is gone, so it isn't over: the same page opens on the next one.
        assertNull(result)
        assertNull(live?.parent)
        val themed = requireNotNull(controller).get()
        assertSame(model, ViewModelProvider(themed)[MainViewModel::class.java])
        assertNull(wikiWeb(current.window.decorView))
        assertNotNull(wikiWeb(themed.window.decorView))
        lookup.cancel()
    }

    @Test
    fun destroyingTheActivityRemovesItsPendingWikiPageAndKeepsTheLookupWaiting() {
        val activity = launch()
        val pages = wikiPages(activity)
        val root = activity.window.decorView
        var result: Result<String>? = null
        val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch { result = runCatching { pages.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        val page = wikiWeb(root)
        assertNotNull(page)
        requireNotNull(controller).pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        val removed = page?.parent == null
        val waiting = result == null && job.isActive
        job.cancel()
        assertTrue("page removed=$removed; request waiting=$waiting", removed && waiting)
    }

    @Test
    fun wikiRequestWithoutAnActivityWaitsWithoutOpeningAPage() {
        val activity = launch()
        val pages = wikiPages(activity)
        val root = activity.window.decorView
        requireNotNull(controller).pause().stop().destroy()
        var result: Result<String>? = null
        val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch { result = runCatching { pages.page("https://ja.chordwiki.org/") } }
        shadowOf(Looper.getMainLooper()).idle()
        val waiting = result == null && job.isActive
        val old = wikiWeb(root)
        job.cancel()
        assertTrue("waiting=$waiting; destroyed decor has page=${old != null}", waiting && old == null)
    }

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    /** The widget drawn as the app draws it, which a test that counts redraws puts back, so later ones draw it so too. */
    private val redrawBefore = MainActivity.redrawRecentWidget
    private val realSoundTap = MainActivity.soundTapFactory
    private val fake = FakeSpotify()
    private var microphone = FakeMicrophone()
    private var controller: ActivityController<MainActivity>? = null
    private var releaseSession: (() -> Unit)? = null

    /** Put back after, so other tests still tell the phone as the app does. */
    private val realPhone = MainActivity.phoneFactory

    /** Put back after, so other tests read Japanese as the app does. */
    private val realUniDic = MainActivity.uniDicFactory

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.microphoneFactory = { microphone }
        // Unit tests have no GPU or native library to draw visuals with.
        MainActivity.milkdropFactory = { NoMilkdrop }
        MainActivity.soundTapFactory = { null }
        // Visuals are on from the start; the tests about turning them on start with them off.
        prefs().edit().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).putBoolean("play_right_away", false).putBoolean("visuals", false).putBoolean(KEY_ASKED_RETURN, true).commit()
        TimingLog.clear()
        File(app.cacheDir, "lookups.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "sung_readings.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        MainActivity.lyricsBusyPauseMs = 0
        PhoneAppOps.projectMedia = AppOpsManager.MODE_DEFAULT
        // Each song shown would look up its lyrics too, which tests counting what's asked don't expect.
        MainActivity.lookAheadLyrics = false
        shazamAnswers(MATCH)
    }

    @After
    fun tearDown() {
        try {
            controller?.destroyAndSettle()
        } finally {
            releaseSession?.invoke()
        }
        // Anything still listening hears the end.
        microphone.end()
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.networkDispatcher = Dispatchers.IO
        MainActivity.lyricsMatchingDispatcher = null
        MainActivity.microphoneFactory = { AudioRecordMicrophone() }
        MainActivity.listenAlongPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.quietPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.clock = SystemClock::elapsedRealtime
        MainActivity.hearingFactory = null
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.lyricsBusyPauseMs = LYRICS_BUSY_PAUSE_MS
        MainActivity.lookAheadLyrics = true
        MainActivity.redrawRecentWidget = redrawBefore
        MainActivity.milkdropFactory = ::NativeMilkdrop
        MainActivity.soundTapFactory = realSoundTap
        MainActivity.lyricsLanguageFactory = null
        MainActivity.phoneFactory = realPhone
        MainActivity.uniDicFactory = realUniDic
        Readings.uniDic = null
        File(app.noBackupFilesDir, "unidic").deleteRecursively()
        FloatingLyricsService.host = null
        FloatingLyricsService.covering = false
        ShadowSettings.setCanDrawOverlays(false)
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.chordWikiFactory = { ChordWikiBrowser(it) }
        MainActivity.connectionFactory = ::AndroidConnection
        PhoneAppOps.projectMedia = AppOpsManager.MODE_DEFAULT
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    private fun launch(intent: Intent = Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java)): MainActivity {
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        composeRule.waitForIdle()
        return checkNotNull(controller) { "Expected controller to be non-null" }.get()
    }

    private fun allowMicrophone() = shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

    /** Shazam answers [body]; Apple Music knows Iris. */
    private fun shazamAnswers(body: String, code: Int = 200) {
        fake.handler = { request ->
            when (request.url.host) {
                "amp.shazam.com" -> FakeSpotify.html(request, body, code = code)
                else -> FakeSpotify.html(request, """{"results":[{"trackName":"Iris","artistName":"The Goo Goo Dolls"}]}""")
            }
        }
    }

    private fun shazamRequests() = fake.requestedUrls.count { it.startsWith("https://amp.shazam.com/") }

    /** Closes the words, not the offer to follow the music app above them, which has a Dismiss of its own. */
    private fun closeWords() {
        composeRule.onNode(hasContentDescription(string(R.string.dismiss_button)) and !hasAnySibling(hasText(string(R.string.follow_turn_on)))).performClick()
        composeRule.waitForIdle()
    }

    private fun click(text: String) {
        val button = hasText(text) or hasContentDescription(text)
        // A song's rarer tools, like Download, are behind its card's ⋮.
        if (composeRule.onAllNodes(button).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithContentDescription(string(R.string.more_button)).performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNode(button).performClick()
        composeRule.waitForIdle()
    }

    /**
     * Waits for [condition], meanwhile running what background work hands back to the main thread,
     * which Compose's own wait leaves queued until something else runs it: on a slow machine, words
     * found in the background never reached the screen.
     */
    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(timeoutMs, condition)

    /** The player is told by its cover: a song's card has a ⋮ too. */
    private fun playerShown() = composeRule.onAllNodes(hasTestTag(PLAYER_COVER_TAG)).fetchSemanticsNodes().isNotEmpty()

    private fun barShown() = composeRule.onAllNodesWithTag(NOW_PLAYING_TAG).fetchSemanticsNodes().isNotEmpty()

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String) = waitUntil(TIMEOUT_MS) { shown(text) }

    /**
     * Whether Download says [state] of how keeping what's on the card goes. A song's is a row behind the card's ⋮, opened
     * here and left open, so the next look sees it change.
     */
    private fun keepingSays(state: Int): Boolean {
        // A list's Download is in its row of tools, said to screen readers.
        if (described(string(state))) return true
        if (composeRule.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() && described(string(R.string.more_button))) {
            composeRule.onNodeWithContentDescription(string(R.string.more_button)).performClick()
            composeRule.waitForIdle()
        }
        return shown(string(state))
    }

    private fun waitForKeeping(state: Int) = waitUntil(TIMEOUT_MS) { keepingSays(state) }

    private fun waitForDescription(label: String) = waitUntil(TIMEOUT_MS) { described(label) }

    /** Whether [reading] is drawn over a line's words. */
    private fun readingShown(reading: String) = composeRule.onAllNodes(
        androidx.compose.ui.test.SemanticsMatcher("reads $reading") { reading in it.config.getOrElseNullable(ReadingsShown) { null }.orEmpty() },
        useUnmergedTree = true
    ).fetchSemanticsNodes().isNotEmpty()

    private fun recognize() = click(string(R.string.recognize_button))

    /** Recent can already show the song's name before recognition opens its card. */
    private fun waitForSongCardLyrics() = waitForText(string(R.string.lyrics_button))

    @Test
    fun aSongPlayingOnThePhoneIsNamedByItsAppWithoutListening() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Iris")
        composeRule.onNodeWithTag(RESULT_TAG).assertExists()
        assertEquals(0, microphone.opened)
        assertEquals(0, shazamRequests())
        assertEquals(playing, HistoryStore(prefs()).load().first().metadata)
    }

    @Test
    fun aPlayerSongMissingFromTheChosenCatalogIsRecognizedByShazam() {
        val playing = MusicMetadata("Misleading Stream Title", "Radio Host", artworkUrl = "https://example.com/stream.jpg")
        playerSongForCatalog(playing)
        fake.handler = { request ->
            val body = when {
                request.url.host == "amp.shazam.com" -> MATCH
                request.url.encodedPath == "/lookup" -> """{"results":[{"trackName":"Iris","artistName":"The Goo Goo Dolls"}]}"""
                else -> """{"results":[]}"""
            }
            FakeSpotify.html(request, body)
        }
        allowMicrophone()
        launch()
        microphone.play(1.0)
        microphone.end()
        recognize()
        waitUntil(TIMEOUT_MS) {
            fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/search?") } &&
                controllerModel().uiState.result != null
        }

        assertEquals(1, shazamRequests())
        assertEquals(1, microphone.opened)
        assertEquals("Iris", controllerModel().uiState.result?.title)
        assertEquals(listOf("Iris"), HistoryStore(prefs()).load().map { it.metadata.title })
    }

    @Test
    fun aPlayerSongFoundInTheChosenCatalogUsesTheCheckedLinkWithoutListening() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls", artworkUrl = "https://example.com/iris.jpg")
        playerSongForCatalog(playing)
        val track = "https://music.apple.com/us/song/1109658204"
        fake.handler = { request ->
            FakeSpotify.html(request, """{"results":[{"trackName":"Iris","artistName":"The Goo Goo Dolls","trackViewUrl":"$track"}]}""")
        }
        allowMicrophone()
        launch()
        recognize()
        waitUntil(TIMEOUT_MS) { controllerModel().destinationUrl() == track }

        assertEquals(playing, controllerModel().uiState.result)
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://itunes.apple.com/search?") })
        assertEquals(0, microphone.opened)
        assertEquals(0, shazamRequests())
    }

    @Test
    fun aCatalogRequestThatFailsKeepsThePlayerSongWithoutStartingTheMic() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls", artworkUrl = "https://example.com/iris.jpg")
        playerSongForCatalog(playing)
        fake.handler = { request -> FakeSpotify.html(request, "Unavailable", code = 503) }
        allowMicrophone()
        launch()
        recognize()
        waitUntil(TIMEOUT_MS) { controllerModel().destinationUrl() != null }

        assertEquals(playing, controllerModel().uiState.result)
        assertFalse(controllerModel().uiState.resultMissing)
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://itunes.apple.com/search?") })
        assertEquals(0, microphone.opened)
        assertEquals(0, shazamRequests())
    }

    @Test
    fun aVideoNamedFromAudioOnlyChecksTheCatalogOnce() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls", artworkUrl = "https://example.com/iris.jpg")
        playerSongForCatalog(playing, hasClock = false)
        MainActivity.hearingFactory = {
            SongHearing { Heard.Song(playing, null, 5_000, SystemClock.elapsedRealtime(), matchId = "iris") }
        }
        fake.handler = { request -> FakeSpotify.html(request, "Unavailable", code = 503) }
        allowMicrophone()
        launch()
        recognize()
        waitUntil(TIMEOUT_MS) { controllerModel().destinationUrl() != null }

        assertEquals(playing, controllerModel().uiState.result)
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://itunes.apple.com/search?") })
    }

    @Test
    fun lyricsHearPhoneAudioWhenTheLocalPlayerOnlySuppliesAStreamTitle() {
        val phoneAudio = FakeMicrophone()
        val cleanSound = MainActivity.cleanSoundFactory
        MainActivity.cleanSoundFactory = { phoneAudio }
        playerSongForCatalog(MusicMetadata("Stream", "Fake Host"), artistReadFromTitle = true)
        allowMicrophone()
        phoneAudio.play(0.1)
        phoneAudio.play(1.0)
        phoneAudio.end()
        microphone.end()
        try {
            launch()
            click(string(R.string.tile_lyrics_label))
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.let { it.lyricsFor?.title == "Iris" || it.error != null } }
            // Listening along can open another probe after the lyrics appear.
            assertTrue(phoneAudio.opened >= 2)
            assertEquals(0, microphone.opened)
            assertEquals(1, shazamRequests())
            assertEquals("Iris", controllerModel().uiState.lyricsFor?.title)
        } finally {
            MainActivity.cleanSoundFactory = cleanSound
            phoneAudio.end()
        }
    }

    private fun playerSongForCatalog(song: MusicMetadata, hasClock: Boolean = true, artistReadFromTitle: Boolean = false) {
        prefs().edit().putString("default_target", "APPLE_MUSIC").putBoolean("links_in_crosstune", true).commit()
        MainActivity.playbackFactory = { FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(song, null, 42_000L.takeIf { hasClock }, SystemClock.elapsedRealtime(), app = "com.example.player")
            this.artistReadFromTitle = artistReadFromTitle
            // Keep the direct session read available while holding the bar's lyrics prefetch.
            nowPlayingLate.value = true
        } }
    }

    @Test
    fun theMicAndItsRetryHearTheSongWhenASessionOnlySuppliesAStreamTitle() {
        MainActivity.playbackFactory = {
            FakePlayback().apply {
                access = true
                songWhere = Place.ELSEWHERE
                artistReadFromTitle = true
                onThePhone = Heard.Song(
                    MusicMetadata("Twitch", "Fake Streamer"), null, 42_000, SystemClock.elapsedRealtime(),
                    app = "com.example.desktop"
                )
            }
        }
        shazamAnswers(NO_MATCH)
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        microphone.play(1.0)
        microphone.end()
        recognize()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.let { it.error != null || it.result != null } }
        assertEquals(1, microphone.opened)
        waitForText(string(R.string.error_no_match))
        assertEquals(1, shazamRequests())

        shazamAnswers(MATCH)
        microphone.play(1.0)
        microphone.end()
        click(string(R.string.retry_button))
        waitForText("Iris")
        composeRule.onNodeWithTag(RESULT_TAG).assertExists()
        assertEquals(2, microphone.opened)
        assertEquals(listOf("Iris"), HistoryStore(prefs()).load().map { it.metadata.title })
    }

    @Test
    fun radioGardenChecksItsQueueBeforeListeningAndOpensTheConfirmedSong() {
        radioGarden("Groove Salad", "Transient - Innercalm")
        radioGardenCatalog(title = "Innercalm", artist = "Transient")
        var listens = 0
        MainActivity.hearingFactory = { SongHearing { listens++; kotlinx.coroutines.awaitCancellation() } }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { listens > 0 || shown("Innercalm") }
        assertEquals("Radio Garden already supplied a song", 0, listens)
        assertTrue(shown("Transient · Radio Garden"))
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "Innercalm" }
        assertEquals(listOf("Innercalm"), HistoryStore(prefs()).load().map { it.metadata.title })
    }

    @Test
    fun radioGardenKeepsTheConfirmedTitleAcrossMissingAndUnusableQueueText() {
        val song = "The Kid LAROI - A PLACE TO GO"
        val queueSubtitle = radioGarden("1LIVE", song)
        radioGardenCatalog(lengthMs = 180_000L)
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        launch()
        waitForText("A PLACE TO GO")
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(60))

        for (text in listOf(null, song, "Die junge Nacht der ARD", "the kid laroi - a place to go")) {
            composeRule.runOnIdle { queueSubtitle(text) }
            composeRule.waitForIdle()
            assertEquals("A PLACE TO GO", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
            assertTrue(shown("A PLACE TO GO"))
        }
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })
        main.idleFor(java.time.Duration.ofSeconds(301))
        waitForText("1LIVE")
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        composeRule.runOnIdle { queueSubtitle(song) }
        composeRule.waitForIdle()
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })
        assertFalse(shown("A PLACE TO GO"))
        val logs = ShadowLog.getLogsForTag(TIMING_LOG).map { it.msg }
        for (status in listOf("new", "confirmed", "kept", "forgotten")) {
            assertTrue(logs.any { "radio queue check=$status station=1LIVE" in it })
        }
        assertTrue(logs.any { "radio queue source station=1LIVE" in it && "Die junge Nacht der ARD" in it })
        assertFalse("radio queue" in TimingLog.lastMinute())
    }

    @Test
    fun radioGardenKeepsTheConfirmedTitleUntilADifferentQueueSongIsVerified() {
        val queueSubtitle = radioGarden("1LIVE", "Band - First Song")
        fake.handler = { request ->
            val body = when (request.url.queryParameter("term")) {
                "First Song Band" -> gardenTrack("First Song", "Band")
                "Second Song Band" -> gardenTrack("Second Song", "Band")
                else -> "{}"
            }
            FakeSpotify.html(request, body)
        }
        launch()
        waitForText("First Song")

        composeRule.runOnIdle { queueSubtitle("ARD - Die junge Nacht der ARD") }
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { "junge%20Nacht" in it } }
        assertEquals("First Song", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
        assertTrue(shown("First Song"))
        composeRule.runOnIdle { queueSubtitle("Band - Second Song") }
        waitForText("Second Song")
        assertFalse(shown("First Song"))
    }

    @Test
    fun radioGardenKeepsTheHeardTitleWhileTheQueuePolls() {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1)
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        val hearing = FakeHearing()
        MainActivity.playbackFactory = { radio }
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearing.song("Love Sober", 8.0, artist = "KAMRAD")
        waitForText("Love Sober")

        val polls = listOf(null, "Die junge Nacht der ARD", "Bad Bunny - DtMF", "Bad Bunny - DtMF")
        for ((index, subtitle) in polls.withIndex()) {
            val item = MediaSession.QueueItem(MediaDescription.Builder().setTitle("1LIVE").setSubtitle(subtitle).build(), 0)
            val claim = RadioGarden.queueSong("1LIVE", if (subtitle != null) listOf(item) else emptyList())
            val update = station.copy(artworkUrl = "https://example.test/station-$index.png", queueSong = claim)
            composeRule.runOnIdle { radio.unnamed.value = update }
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == update }
            assertEquals("Love Sober", controllerModel().uiState.playingUnnamed?.heard?.metadata?.title)
            assertTrue(shown("Love Sober"))
            assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
            assertEquals(1, hearing.listens)
        }
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { "DtMF" in it } }

        radioGardenCatalog("Down", "Jay Sean", lengthMs = 10_000L)
        composeRule.runOnIdle { radio.unnamed.value = station.copy(queueSong = MusicMetadata("Down", "Jay Sean")) }
        waitForText("Down")
        assertNull(controllerModel().uiState.playingUnnamed?.heard)
        assertFalse(shown("Love Sober"))
    }

    @Test
    fun movingRadioGardenToAnotherOutputClearsTheSongHeardOnThePhone() {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1)
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        val hearing = FakeHearing()
        MainActivity.playbackFactory = { radio }
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearing.song("Love Sober", 8.0, artist = "KAMRAD")
        waitForText("Love Sober")

        val cast = station.copy(where = Place.CAST)
        composeRule.runOnIdle { radio.unnamed.value = cast }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == cast }
        assertNull(controllerModel().uiState.playingUnnamed?.heard)
        assertFalse(shown("Love Sober"))
        assertTrue(shown("1LIVE"))
    }

    @Test
    fun radioGardenUsesTheHearingClockUntilPlaybackPausesOrChangesSession() {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1)
        val following = Following(PlaybackClock(30_000, SystemClock.elapsedRealtime()), "Radio Garden", canSeek = false,
            appPackage = station.app, session = 1)
        val radio = FakePlayback().apply { access = true; unnamed.value = station; playing.value = following }
        MainActivity.playbackFactory = { radio }
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.following == following && hearing.listens > 0 }
        hearing.song("DtMF", 8.0, artist = "Bad Bunny")
        waitForText("DtMF")

        val refreshed = following.copy(clock = PlaybackClock(0, SystemClock.elapsedRealtime()))
        composeRule.runOnIdle { radio.playing.value = refreshed }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.following == refreshed }
        assertEquals("DtMF", controllerModel().uiState.playingUnnamed?.heard?.metadata?.title)
        assertTrue(shown("DtMF"))

        composeRule.runOnIdle { radio.playing.value = refreshed.copy(clock = refreshed.clock.copy(playing = false)) }
        waitForText("1LIVE")
        assertFalse(shown("DtMF"))
        val listens = hearing.listens
        composeRule.runOnIdle { radio.playing.value = refreshed }
        waitUntil(TIMEOUT_MS) { hearing.listens > listens }
        hearing.song("Love Sober", 8.0, artist = "KAMRAD")
        waitForText("Love Sober")

        composeRule.runOnIdle { radio.unnamed.value = station.copy(session = 2) }
        waitForText("1LIVE")
        assertFalse(shown("Love Sober"))
    }

    @Test
    fun radioGardenOpensTheHeardSongFromTheBarUsingItsOwnClock() {
        val session = 1
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = session)
        val stream = Following(PlaybackClock(250_000, SystemClock.elapsedRealtime()), "Radio Garden", canSeek = false,
            appPackage = station.app, session = session)
        val radio = FakePlayback().apply { access = true; unnamed.value = station; playing.value = stream }
        val hearing = FakeHearing()
        MainActivity.playbackFactory = { radio }
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.following == stream && hearing.listens > 0 }
        val song = MusicMetadata("DtMF", "Bad Bunny", lengthMs = 180_000)
        val heard = Heard.Song(song, appleMusicId = null, offsetMs = 8_000, startedAtMs = SystemClock.elapsedRealtime())
        hearing.next.trySend(heard)
        waitForText(song.title)

        composeRule.onNode(hasTestTag(NOW_PLAYING_TAG) and hasText(song.title)).performClick()
        waitUntil(TIMEOUT_MS) {
            val state = controllerModel().uiState
            state.result != null || state.player?.songless == true
        }

        val state = controllerModel().uiState
        assertEquals(song.title, state.result?.title)
        assertFalse(state.player?.songless == true)
        assertSame(heard, state.playingUnnamed?.heard)
    }

    @Test
    fun radioGardenDropsTheConfirmedTitleWhenTheStationChanges() {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", queueSong = MusicMetadata("First Song", "Band"))
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        MainActivity.playbackFactory = { radio }
        radioGardenCatalog("First Song", "Band")
        launch()
        waitForText("First Song")

        composeRule.runOnIdle { radio.unnamed.value = station.copy(name = "Groove Salad", queueSong = null) }
        waitForText("Groove Salad")
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertFalse(shown("First Song"))
    }

    @Test
    fun radioGardenDoesNotCarryAStoppedSessionsTitleToTheSameStationInANewSession() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        radioGardenPlaybackWentAway(radio)
        composeRule.runOnIdle { radio.unnamed.value = station.copy(session = 2, queueSong = null) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing?.session == 2 }
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertTrue(shown("1LIVE"))
    }

    @Test
    fun radioGardenDoesNotCarryAConfirmedTitleAcrossAnImmediateSessionChange() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        composeRule.runOnIdle { radio.unnamed.value = station.copy(session = 2, queueSong = null) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing?.session == 2 }
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertTrue(shown("1LIVE"))
    }

    @Test
    fun radioGardenShowsTheStationAfterPauseUntilTheNewSongIsConfirmed() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        radioGardenPlaybackWentAway(radio)
        val show = MusicMetadata("Die junge Nacht der ARD", "ARD")
        composeRule.runOnIdle { radio.unnamed.value = station.copy(queueSong = show) }
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { "junge%20Nacht" in it } }
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertTrue(shown("1LIVE"))

        radioGardenCatalog("Second Song", "Band")
        composeRule.runOnIdle { radio.unnamed.value = station.copy(queueSong = MusicMetadata("Second Song", "Band")) }
        waitForText("Second Song")
        assertFalse(shown("First Song"))
    }

    @Test
    fun radioGardenConfirmsTheSameQueueSongAgainAfterPause() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        radioGardenPlaybackWentAway(radio)
        val answering = CountDownLatch(1)
        fake.handler = { request ->
            answering.await(30, TimeUnit.SECONDS)
            FakeSpotify.html(request, gardenTrack("First Song", "Band", 180_000L))
        }
        try {
            composeRule.runOnIdle { radio.unnamed.value = station }
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == station }
            assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
            assertTrue(shown("1LIVE"))
            waitUntil(TIMEOUT_MS) { fake.requestedUrls.count { "itunes.apple.com/search?" in it } == 2 }
            answering.countDown()
            waitForText("First Song")
        } finally {
            answering.countDown()
        }
    }

    @Test
    fun radioGardenKeepsTheConfirmedTitleWhenTheVisibleBarFollowsTheStationAgain() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        val stream = Following(PlaybackClock(30_000, SystemClock.elapsedRealtime()), "Radio Garden", canSeek = false,
            appPackage = station.app, session = 1)
        composeRule.runOnIdle { radio.playing.value = stream }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.following == stream }
        val follows = radio.followed.size
        val withNewLogo = station.copy(artworkUrl = "https://example.test/1live.png")
        val transportReady = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            composeRule.runOnIdle {
                radio.said = transportReady
                radio.unnamed.value = withNewLogo
            }
            waitUntil(TIMEOUT_MS) {
                radio.followed.size > follows && controllerModel().uiState.playingUnnamed?.playing == withNewLogo
            }
            assertNull(controllerModel().uiState.playingUnnamed?.following)
            assertEquals("First Song", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
            composeRule.onNode(hasTestTag(NOW_PLAYING_TAG) and hasText("First Song")).assertIsDisplayed()
            assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })

            transportReady.complete(Unit)
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.following == stream }
            composeRule.onNode(hasTestTag(NOW_PLAYING_TAG) and hasText("First Song")).assertIsDisplayed()
        } finally {
            transportReady.complete(Unit)
        }
    }

    @Test
    fun restartingTheWatcherClearsTheRadioTitleBeforeTheFirstNewPlaybackUpdate() {
        radioGardenSessionWithConfirmedTitle()
        val model = controllerModel()
        requireNotNull(controller).pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("First Song", model.uiState.playingUnnamed?.confirmedQueueSong?.title)

        val watcher = CoroutineScope(Dispatchers.Main).launch(start = CoroutineStart.UNDISPATCHED) { model.watchPlayingNow() }
        try {
            // The restarted watcher has registered its collectors, and the main looper has not delivered their updates.
            val bar = requireNotNull(model.uiState.playingUnnamed)
            assertEquals("1LIVE", bar.playing.name)
            assertNull(bar.confirmedQueueSong)
        } finally {
            watcher.cancel()
        }
    }

    @Test
    fun radioGardenConfirmsTheQueueAgainWhenThePlaybackWatcherRestarts() {
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        val activity = requireNotNull(controller)
        val main = shadowOf(Looper.getMainLooper())
        activity.pause().stop()
        main.idle()
        radio.unnamed.value = null
        main.idle()
        radio.unnamed.value = station
        main.idle()

        val answering = CountDownLatch(1)
        fake.handler = { request ->
            answering.await(30, TimeUnit.SECONDS)
            FakeSpotify.html(request, gardenTrack("First Song", "Band", 180_000L))
        }
        try {
            val follows = radio.followed.size
            activity.restart().resume()
            waitUntil(TIMEOUT_MS) {
                radio.followed.size > follows && controllerModel().uiState.playingUnnamed?.playing == station
            }
            assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
            assertTrue(shown("1LIVE"))
            waitUntil(TIMEOUT_MS) { fake.requestedUrls.count { "itunes.apple.com/search?" in it } == 2 }
            answering.countDown()
            waitForText("First Song")
        } finally {
            answering.countDown()
        }
    }

    private fun radioGardenSessionWithConfirmedTitle(): Pair<FakePlayback, Unnamed> {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1,
            queueSong = MusicMetadata("First Song", "Band"))
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        MainActivity.playbackFactory = { radio }
        radioGardenCatalog("First Song", "Band", lengthMs = 180_000L)
        launch()
        waitForText("First Song")
        return radio to station
    }

    private fun radioGardenPlaybackWentAway(radio: FakePlayback) {
        composeRule.runOnIdle { radio.unnamed.value = null }
        waitUntil(TIMEOUT_MS) { !barShown() }
    }

    @Test
    fun radioGardenDoesNotCarryAConfirmationOrItsTimerAcrossSessions() {
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        val refreshed = station.copy(artworkUrl = "https://example.test/1live.png")
        composeRule.runOnIdle { radio.unnamed.value = refreshed }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == refreshed }
        val newSession = station.copy(session = 2, queueSong = null)
        composeRule.runOnIdle { radio.unnamed.value = newSession }
        waitForText("1LIVE")
        val back = station.copy(queueSong = null)
        composeRule.runOnIdle { radio.unnamed.value = back }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == back }
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertTrue(shown("1LIVE"))

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(361))
        val decisions = ShadowLog.getLogsForTag(TIMING_LOG).map { it.msg }.filter {
            "station=1LIVE session=1 title=First Song artist=Band" in it
        }
        assertEquals(listOf("new", "confirmed", "kept", "forgotten"), decisions.map { it.substringAfter("check=").substringBefore(' ') })
    }

    @Test
    fun radioGardenKeepsTheOriginalDeadlineForAnUnverifiedTitleAcrossAQueueGap() {
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1,
            queueSong = MusicMetadata("First Song", "Band"))
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        val hearing = FakeHearing()
        MainActivity.playbackFactory = { radio }
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val gap = station.copy(queueSong = null)
        composeRule.runOnIdle { radio.unnamed.value = gap }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == gap }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(91))
        composeRule.runOnIdle { radio.unnamed.value = station }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingUnnamed?.playing == station && hearing.listens >= 3 }
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })
        assertTrue(shown("1LIVE"))
    }

    @Test
    fun radioGardenLogsAnUnverifiedTitleAsForgottenWhenItsPlaybackGoesAway() {
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        val station = Unnamed(RadioGarden.PACKAGE, "Radio Garden", "1LIVE", session = 1,
            queueSong = MusicMetadata("First Song", "Band"))
        val radio = FakePlayback().apply { access = true; unnamed.value = station }
        val hearing = FakeHearing()
        MainActivity.playbackFactory = { radio }
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        radioGardenPlaybackWentAway(radio)
        val decisions = ShadowLog.getLogsForTag(TIMING_LOG).map { it.msg }.filter {
            "station=1LIVE session=1 title=First Song artist=Band" in it
        }
        assertEquals("forgotten", decisions.last().substringAfter("check=").substringBefore(' '))
    }

    @Test
    fun radioGardenChecksAShorterSongAtItsOwnDeadlineWhenTheCatalogAnswersLate() {
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        val (radio, station) = radioGardenSessionWithConfirmedTitle()
        val second = station.copy(queueSong = MusicMetadata("Second Song", "Band"))
        val answering = CountDownLatch(1)
        fake.handler = { request ->
            answering.await(30, TimeUnit.SECONDS)
            FakeSpotify.html(request, gardenTrack("Second Song", "Band", 20_000))
        }
        try {
            composeRule.runOnIdle { radio.unnamed.value = second }
            waitUntil(TIMEOUT_MS) {
                controllerModel().uiState.playingUnnamed?.playing == second &&
                    fake.requestedUrls.count { "itunes.apple.com/search?" in it } == 2
            }
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofSeconds(2))
            assertTrue(shown("First Song"))
            answering.countDown()
            waitForText("Second Song")
            main.idleFor(java.time.Duration.ofSeconds(27))
            assertEquals(0, hearing.listens)
            main.idleFor(java.time.Duration.ofSeconds(2))
            assertEquals(1, hearing.listens)
            assertTrue(shown("Second Song"))
        } finally {
            answering.countDown()
        }
    }

    @Test
    fun radioGardenListensWhenItsQueueNamesOnlyTheCity() {
        val queueSubtitle = radioGarden("1LIVE", "Cologne, Germany")
        radioGardenCatalog()
        var listens = 0
        var stopped = 0
        MainActivity.hearingFactory = {
            SongHearing {
                listens++
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    stopped++
                }
            }
        }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { listens == 1 }
        assertTrue(shown("1LIVE"))
        assertTrue(fake.requestedUrls.none { "/search?" in it })
        assertTrue(HistoryStore(prefs()).load().isEmpty())
        composeRule.runOnIdle { queueSubtitle("The Kid LAROI - A PLACE TO GO") }
        waitForText("A PLACE TO GO")
        assertEquals(1 to 1, listens to stopped)
        composeRule.runOnIdle { queueSubtitle("Cologne, Germany") }
        assertTrue(shown("A PLACE TO GO"))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(181))
        waitUntil(TIMEOUT_MS) { listens == 2 && shown("1LIVE") }
        assertFalse(shown("A PLACE TO GO"))
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.songless == true }
        assertTrue(HistoryStore(prefs()).load().isEmpty())
    }

    @Test
    fun radioGardenListensWhenItsQueueLooksLikeASongTheCatalogDoesNotKnow() {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO")
        radioGardenCatalog(artist = "Someone else")
        var listens = 0
        MainActivity.hearingFactory = { SongHearing { listens++; kotlinx.coroutines.awaitCancellation() } }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { listens == 1 }
        assertTrue(fake.requestedUrls.any { it.startsWith("https://itunes.apple.com/search?") })
        assertTrue(shown("1LIVE"))
        assertFalse(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenListensWhenAppleMusicReturnsADifferentKanaTitle() {
        radioGarden("1LIVE", "Band - ガラス")
        radioGardenCatalog(title = "カラス", artist = "Band")
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens > 0 || shown("ガラス") }
        assertEquals(1, hearing.listens)
        assertTrue(shown("1LIVE"))
        assertFalse(shown("ガラス"))
    }

    @Test
    fun radioGardenUsesTheActiveItemInAMultiItemQueue() {
        radioGarden("1LIVE", "Previous - Old song", activeId = 1, otherSubtitle = "The Kid LAROI - A PLACE TO GO")
        radioGardenCatalog()
        allowMicrophone()
        launch()
        waitForText("A PLACE TO GO")
        assertTrue(fake.requestedUrls.any { "A%20PLACE%20TO%20GO" in it })
        assertFalse(fake.requestedUrls.any { "Old%20song" in it })
    }

    @Test
    fun radioGardenIgnoresASingleItemThatIsNotActive() {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO", activeId = 1)
        radioGardenCatalog()
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens > 0 || shown("A PLACE TO GO") }
        assertEquals(1, hearing.listens)
        assertTrue(shown("1LIVE"))
        assertTrue(fake.requestedUrls.none { "itunes.apple.com/search?" in it })
    }

    @Test
    fun radioGardenUsesASingleItemWhenThereIsNoActiveId() {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO", activeId = MediaSession.QueueItem.UNKNOWN_ID.toLong())
        radioGardenCatalog()
        launch()
        waitForText("A PLACE TO GO")
    }

    @Test
    fun radioGardenKeepsAThreeMinuteSongUntilTheDeadlineListenHearsSilence() {
        val queueSubtitle = radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO")
        radioGardenCatalog(lengthMs = 180_000L)
        prefs().edit().putBoolean("playing_bar", false).commit()
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        val main = shadowOf(Looper.getMainLooper())
        waitUntil(TIMEOUT_MS) { field(checkNotNull(field(controllerModel(), "playingNow")), "queueCheck") != null }
        main.idleFor(java.time.Duration.ofSeconds(30))
        assertTrue(fake.requestedUrls.none { "itunes.apple.com/search?" in it })
        composeRule.runOnIdle { controllerModel().setPlayingBar(true) }
        waitForText("A PLACE TO GO")
        main.idleFor(java.time.Duration.ofSeconds(120))
        composeRule.runOnIdle { queueSubtitle("The Kid LAROI - A PLACE TO GO") }
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(35))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(6))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(shown("A PLACE TO GO"))
        hearing.next.trySend(Heard.Nothing)
        waitForText("1LIVE")
        assertFalse(shown("A PLACE TO GO"))
        composeRule.runOnIdle { queueSubtitle("The Kid LAROI - A PLACE TO GO") }
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.songless == true }
        assertTrue(HistoryStore(prefs()).load().isEmpty())
    }

    @Test
    fun radioGardenKeepsALongBroadcastAfterHearingTheSameSong() {
        val hearing = startRadioGardenWithKnownLength()
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(191))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(shown("A PLACE TO GO"))
        hearing.song("A PLACE TO GO", 190.0, artist = "The Kid LAROI")
        composeRule.waitForIdle()
        assertNull(controllerModel().uiState.playingUnnamed?.heard)
        main.idleFor(java.time.Duration.ofSeconds(169))
        assertEquals(1, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        assertNotNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
    }

    @Test
    fun radioGardenKeepsTheRepeatedSongAndChecksAgainAfterItsLength() {
        val hearing = startRadioGardenWithKnownLength()
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(191))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearing.song("A PLACE TO GO", 11.0, artist = "The Kid LAROI")
        composeRule.waitForIdle()
        main.idleFor(java.time.Duration.ofSeconds(179))
        assertEquals(1, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(2))
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertNotNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
    }

    @Test
    fun radioGardenClearsTheConfirmedSongWhenARecheckHearsADifferentSong() {
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        val hearing = startRadioGardenWithKnownLength()
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(191))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(shown("A PLACE TO GO"))
        hearing.song("Next song", 8.0)
        waitForText("Next song")
        assertFalse(shown("A PLACE TO GO"))
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        main.idleFor(java.time.Duration.ofSeconds(170))
        assertEquals(1, ShadowLog.getLogsForTag(TIMING_LOG).count { "radio queue check=forgotten station=1LIVE" in it.msg })
    }

    @Test
    fun radioGardenUsesTheHeardSongWhenTheQueueExpiresDuringAListen() {
        val hearing = startRadioGardenWithKnownLength()
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(191))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        main.idleFor(java.time.Duration.ofSeconds(170))
        waitForText("1LIVE")

        hearing.song("Next song", 8.0)
        composeRule.waitForIdle()
        assertEquals("Next song", controllerModel().uiState.playingUnnamed?.heard?.metadata?.title)
        assertTrue(shown("Next song"))
    }

    @Test
    fun radioGardenKeepsAConfirmedSongForTwiceItsLengthWithoutTheMicrophone() {
        val hearing = startRadioGardenWithKnownLength(byMicrophone = false)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(191))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(168))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(2))
        waitForText("1LIVE")
        assertFalse(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenExpiresTheTitleOffScreenAfterMicrophoneAccessIsRevoked() {
        val hearing = startRadioGardenWithKnownLength()
        val main = shadowOf(Looper.getMainLooper())
        composeRule.runOnIdle { controllerModel().setPlayingBar(false) }
        waitUntil(TIMEOUT_MS) { !barShown() }
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)

        main.idleFor(java.time.Duration.ofSeconds(359))
        assertEquals("A PLACE TO GO", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
        main.idleFor(java.time.Duration.ofSeconds(2))
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
        assertEquals(0, hearing.listens)

        composeRule.runOnIdle { controllerModel().setPlayingBar(true) }
        waitForText("1LIVE")
        assertFalse(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenExpiresTheTitleOnReturnFromDeepSleep() {
        startRadioGardenWithKnownLength(byMicrophone = false)
        val activity = requireNotNull(controller)
        val model = controllerModel()
        activity.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        val uptime = SystemClock.uptimeMillis()
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(361))
        assertEquals(uptime, SystemClock.uptimeMillis())
        assertEquals("A PLACE TO GO", model.uiState.playingUnnamed?.confirmedQueueSong?.title)

        // Run the activity's resume refresh without a new station update or an uptime tick.
        model.refreshSystemState()
        assertNull(model.uiState.playingUnnamed?.confirmedQueueSong)
        activity.restart().resume()
        waitForText("1LIVE")
        assertFalse(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenUsesOnlyTheRemainingTimeWhenWakingBeforeExpiry() {
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        startRadioGardenWithKnownLength(byMicrophone = false)
        val model = controllerModel()
        composeRule.runOnIdle { model.setPlayingBar(false) }
        waitUntil(TIMEOUT_MS) { !barShown() }
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(355))

        model.refreshSystemState()
        assertEquals("A PLACE TO GO", model.uiState.playingUnnamed?.confirmedQueueSong?.title)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(6))
        assertNull(model.uiState.playingUnnamed?.confirmedQueueSong)
        main.idleFor(java.time.Duration.ofSeconds(355))
        assertEquals(1, ShadowLog.getLogsForTag(TIMING_LOG).count { "radio queue check=forgotten station=1LIVE" in it.msg })
    }

    @Test
    fun radioGardenChecksAtTheTrackDeadlineIfMicrophoneAccessIsGrantedWhileWaiting() {
        val hearing = startRadioGardenWithKnownLength(byMicrophone = false)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(60))
        allowMicrophone()

        main.idleFor(java.time.Duration.ofSeconds(125))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(6))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenChecksSoonAfterMicrophoneAccessIsGrantedPastTheTrackDeadline() {
        val hearing = startRadioGardenWithKnownLength(byMicrophone = false)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(200))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))

        allowMicrophone()
        main.idleFor(java.time.Duration.ofSeconds(2))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(shown("A PLACE TO GO"))
    }

    private fun startRadioGardenWithKnownLength(byMicrophone: Boolean = true): FakeHearing {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO")
        radioGardenCatalog(lengthMs = 180_000L)
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        if (byMicrophone) allowMicrophone()
        launch()
        waitForText("A PLACE TO GO")
        return hearing
    }

    @Test
    fun radioGardenRenewsTheTitleByEarWhenAppleMusicGivesNoLength() {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO")
        radioGardenCatalog()
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitForText("A PLACE TO GO")
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(85))
        assertEquals(0, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(6))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearing.song("A PLACE TO GO", 91.0, artist = "The Kid LAROI")
        composeRule.waitForIdle()
        assertEquals("A PLACE TO GO", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
        main.idleFor(java.time.Duration.ofSeconds(89))
        assertEquals(1, hearing.listens)
        assertTrue(shown("A PLACE TO GO"))
        main.idleFor(java.time.Duration.ofSeconds(2))
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertEquals("A PLACE TO GO", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
    }

    @Test
    fun radioGardenConfirmsALongVowelSpelledWithAWaveDash() {
        radioGarden("1LIVE", "Band - スーパースター")
        radioGardenCatalog(title = "スーパ～スタ〜", artist = "Band")
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens > 0 || shown("スーパースター") }
        assertEquals(0, hearing.listens)
        assertTrue(shown("スーパースター"))
    }

    @Test
    fun radioGardenDoesNotSendANewsLabelOrContactDetailsToAppleMusic() {
        val queueSubtitle = radioGarden("1LIVE", "Radio Desk - Noticias")
        radioGardenCatalog(lengthMs = 180_000L)
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(fake.requestedUrls.none { "itunes.apple.com/search?" in it })
        composeRule.runOnIdle { queueSubtitle("The Kid LAROI - A PLACE TO GO") }
        waitForText("A PLACE TO GO")
        composeRule.runOnIdle { queueSubtitle("Visit example.com - Call 555 1234") }
        assertTrue(shown("A PLACE TO GO"))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(191))
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        hearing.next.trySend(Heard.Nothing)
        waitForText("1LIVE")
        assertFalse(shown("A PLACE TO GO"))
        assertEquals(1, fake.requestedUrls.count { "itunes.apple.com/search?" in it })
    }

    @Test
    fun radioGardenListensWhenAppleMusicCannotBeReached() {
        radioGarden("1LIVE", "The Kid LAROI - A PLACE TO GO")
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com") throw IOException("Apple Music unreachable")
            FakeSpotify.html(request, "{}")
        }
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertTrue(fake.requestedUrls.any { "itunes.apple.com/search?" in it })
        assertTrue(shown("1LIVE"))
        assertFalse(shown("A PLACE TO GO"))
    }

    @Test
    fun radioGardenDropsTheAppleMusicAnswerForAPreviousQueueItem() {
        val queueSubtitle = radioGarden("1LIVE", "Band - First Song")
        val answering = CountDownLatch(1)
        val first = CountDownLatch(1)
        val second = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        fake.handler = { request ->
            val body = when (request.url.queryParameter("term")) {
                "First Song Band" -> {
                    first.await(30, TimeUnit.SECONDS)
                    answering.countDown()
                    gardenTrack("First Song", "Band")
                }
                "Second Song Band" -> {
                    second.countDown()
                    releaseSecond.await(30, TimeUnit.SECONDS)
                    gardenTrack("Second Song", "Band")
                }
                else -> "{}"
            }
            FakeSpotify.html(request, body)
        }
        try {
            launch()
            waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { "First%20Song" in it } }
            composeRule.runOnIdle { queueSubtitle("Band - Second Song") }
            waitUntil(TIMEOUT_MS) { second.count == 0L }
            assertEquals("The old response is still held", 1L, answering.count)
            first.countDown()
            waitUntil(TIMEOUT_MS) { answering.count == 0L }
            assertTrue(shown("1LIVE"))
            assertFalse(shown("First Song"))
            releaseSecond.countDown()
            waitForText("Second Song")
            assertFalse(shown("First Song"))
        } finally {
            first.countDown()
            releaseSecond.countDown()
        }
    }

    @Test
    fun radioGardenListensForTheClockAndFollowsTheNextQueueSongsWords() {
        val (queueSubtitle, hearing) = radioGardenWithWords()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "First Song" }
        hearing.song("First Song", 12.0)
        waitUntil(TIMEOUT_MS) { (controllerModel().uiState.following?.clock?.positionMs ?: 0) >= 12_000 }
        composeRule.runOnIdle { queueSubtitle("Band - Second Song") }
        waitForText("The chorus of Second Song")
        assertFalse(shown("The chorus of First Song"))
        assertNull(controllerModel().uiState.following)
        assertNull(field(checkNotNull(field(controllerModel(), "lyricsTiming")), "heardClock"))
        assertTrue(HistoryStore(prefs()).load().any { it.metadata.title == "Second Song" })
        hearing.song("Second Song", 3.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.clock?.positionMs == 3_000L }
    }

    @Test
    fun radioGardenKeepsFreshQueueLyricsWhenTheMicrophoneHearsAnotherSong() {
        val (_, hearing) = radioGardenWithWords()
        hearing.song("First Song", 12.0)
        waitUntil(TIMEOUT_MS) { (controllerModel().uiState.following?.clock?.positionMs ?: 0) >= 12_000 }
        hearing.song("Unrelated Song", 2.0)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 3 }
        assertTrue(HistoryStore(prefs()).load().none { it.metadata.title == "Unrelated Song" })
        assertTrue(shown("The chorus of First Song"))
    }

    @Test
    fun radioGardenUsesTheExistingLyricsListenToCheckTheQueueAtTheDeadline() {
        val (_, hearing) = radioGardenWithWords(lengthMs = 180_000L)
        hearing.song("First Song", 12.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.clock?.positionMs == 12_000L }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(191))
        assertEquals("First Song", controllerModel().uiState.playingUnnamed?.confirmedQueueSong?.title)
        hearing.song("Second Song", 10.0)
        waitForText("The chorus of Second Song")
        assertNull(controllerModel().uiState.playingUnnamed?.confirmedQueueSong)
    }

    @Test
    fun radioGardenFollowsTheNextQueueSongWhileItsWordsFloat() {
        val (queueSubtitle) = radioGardenWithWords()
        val floating = floatNow()
        try {
            composeRule.runOnIdle { queueSubtitle("Band - Second Song") }
            waitUntil(TIMEOUT_MS) {
                controllerModel().uiState.lyricsFor?.title == "Second Song" &&
                    "The chorus of Second Song" in controllerModel().uiState.lyrics
            }
        } finally {
            floating.destroy()
        }
    }

    @Test
    fun closingFloatingRadioLyricsStopsWatchingTheMusicApp() {
        val watching = AtomicInteger()
        radioGardenWithWords { playback ->
            object : PlaybackSource by playback {
                override fun nowPlayingUpdates() = playback.nowPlayingUpdates()
                    .onStart { watching.incrementAndGet() }
                    .onCompletion { watching.decrementAndGet() }
            }
        }
        val floating = floatNow()
        try {
            assertTrue(controllerModel().followingRadioLyrics)
            waitUntil(TIMEOUT_MS) { watching.get() > 0 }

            floating.command(FloatingLyricsService.ACTION_CLOSE)

            waitUntil(TIMEOUT_MS) { watching.get() == 0 }
            assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        } finally {
            floating.destroy()
        }
    }

    private fun radioGardenWithWords(
        lengthMs: Long? = null, observe: (PlaybackSource) -> PlaybackSource = { it }
    ): Pair<(String) -> Unit, FakeHearing> {
        val queueSubtitle = radioGarden("1LIVE", "Band - First Song")
        val factory = MainActivity.playbackFactory
        MainActivity.playbackFactory = { observe(factory(it)) }
        val hearing = FakeHearing()
        MainActivity.hearingFactory = { hearing }
        MainActivity.listenAlongPauseMs = 0
        fake.handler = { request ->
            val title = if ("Second" in request.url.toString()) "Second Song" else "First Song"
            val body = when (request.url.host) {
                "itunes.apple.com" -> gardenTrack(title, "Band", lengthMs)
                "lrclib.net" -> """[{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:00.00] The start of $title\n[00:10.00] The chorus of $title"}]"""
                else -> "{}"
            }
            FakeSpotify.html(request, body)
        }
        allowMicrophone()
        launch()
        waitForText("First Song")
        click(string(R.string.tile_lyrics_label))
        waitForText("The chorus of First Song")
        return queueSubtitle to hearing
    }

    private fun radioGardenCatalog(title: String = "A PLACE TO GO", artist: String = "The Kid LAROI", lengthMs: Long? = null) {
        fake.handler = { request ->
            val body = if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/search") {
                gardenTrack(title, artist, lengthMs)
            } else "{}"
            FakeSpotify.html(request, body)
        }
    }

    private fun gardenTrack(title: String, artist: String, lengthMs: Long? = null): String {
        val length = lengthMs?.let { ""","trackTimeMillis":$it""" }.orEmpty()
        return """{"results":[{"trackName":"$title","artistName":"$artist",
            "trackViewUrl":"https://music.apple.com/us/album/fixture/123?i=456"$length}]}"""
    }

    /**
     * An app's media session as Android hands it to Crosstune, which has notification access and hears the phone
     * sounding. All of it is put back after the test. It shows once it's added to the phone's sessions.
     */
    private fun appSession(packageName: String, label: String, tag: String): MediaController {
        val audio = app.getSystemService(AudioManager::class.java)
        val sounding = audio.isMusicActive
        val session = MediaSession(app, tag)
        val restoreAccess = grantNotificationAccess(app)
        releaseSession = {
            session.release()
            ShadowMediaSessionManager.reset()
            shadowOf(audio).setIsMusicActive(sounding)
            restoreAccess()
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            this.packageName = packageName
            applicationInfo = ApplicationInfo().apply { this.packageName = packageName; nonLocalizedLabel = label }
        })
        shadowOf(audio).setIsMusicActive(true)
        return MediaController(app, session.sessionToken).also { shadowOf(it).setPackageName(packageName) }
    }

    /** Radio Garden's Android session announces a station and puts the stream text in a single queue item. */
    private fun radioGarden(station: String, subtitle: String, activeId: Long = 0, otherSubtitle: String? = null): (String?) -> Unit {
        val controller = appSession(RadioGarden.PACKAGE, "Radio Garden", "KotlinAudioPlayer")
        shadowOf(controller).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, station).build())
        shadowOf(controller).setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_PLAYING, 0, 1f, SystemClock.elapsedRealtime()).setActiveQueueItemId(activeId).build())
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(controller)
        fun item(text: String, id: Long) =
            MediaSession.QueueItem(MediaDescription.Builder().setTitle(station).setSubtitle(text).build(), id)
        fun queue(text: String?) = listOfNotNull(text?.let { item(it, 0) }, otherSubtitle?.let { item(it, 1) }).toMutableList()
        var items = queue(subtitle)
        MainActivity.playbackFactory = { MediaSessionPlayback(it, queueOf = { items }) }
        return { text ->
            items = queue(text)
            shadowOf(controller).callbacks.forEach { it.onQueueChanged(items) }
        }
    }

    @Test
    fun aSongSpotifyPickedSavedWithItsWordsIsLookedUpByItsArtistAloneOnceSpotifyPicksAgain() {
        // As a build before PR #1406 saved a song Spotify picked by itself (Issue #1415): Spotify's words after the
        // artist, and a YouTube Music link found by that name. Songs saved since sit above it.
        val url = "https://www.google.com/search?q=Technologic%20by%20Daft%20Punk%20%E2%80%A2%20Recommended%20for%20you#length=284000"
        val newer = (1..3).joinToString(",") { n ->
            val song = "https://www.google.com/search?q=Song%20$n%20by%20Band%20$n"
            """{"service":"RECOGNIZED_SONG","type":"TRACK","id":"$song","url":"$song","title":"Song $n","artist":"Band $n"}"""
        }
        prefs().edit().putString(
            HistoryStore.KEY_HISTORY,
            """[$newer,{"service":"RECOGNIZED_SONG","type":"TRACK","id":"$url","url":"$url","title":"Technologic",
              "artist":"Daft Punk • Recommended for you","tracks":[],"length":284000,"destinations":{"YOUTUBE_MUSIC":
              {"url":"https://music.youtube.com/watch?v=wrongsong00","exact":true,"matchingEnabled":true,"matcher":$SONG_MATCH_VERSION}}}]"""
        ).commit()
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") FakeSpotify.html(request, """[{"trackName":"Technologic","artistName":"Daft Punk","plainLyrics":"Buy it, use it"}]""")
            else FakeSpotify.html(request, "{}")
        }
        // Spotify 9.2.4, free, as the Samsung had it: a song it picked by itself after a song from a search ended.
        val spotify = appSession(MusicService.SPOTIFY.packageName, "Spotify", "spotify")
        fun picks(title: String, artist: String) {
            shadowOf(spotify).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "$artist • Recommended for you")
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST, artist).putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000).build())
            shadowOf(spotify).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, SystemClock.elapsedRealtime())
                .setExtras(android.os.Bundle().apply { putBoolean("com.spotify.music.extra.IS_RECOMMENDATION", true) }).build())
        }
        picks("D.A.N.C.E.", "Justice")
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(spotify)
        MainActivity.playbackFactory = { MediaSessionPlayback(it) }
        val redraws = java.util.concurrent.atomic.AtomicInteger()
        MainActivity.redrawRecentWidget = { redraws.incrementAndGet() }
        // The lyrics lookup runs alongside the link search. Finish both on the thread that asks
        // so we see every name they used, including one asked for after reading an answer.
        MainActivity.httpClientFactory = { fake.inlineClient() }
        MainActivity.networkDispatcher = Dispatchers.Unconfined
        MainActivity.lyricsMatchingDispatcher = Dispatchers.Unconfined
        MainActivity.lookAheadLyrics = true
        launch()
        val model = controllerModel()
        fun saved() = model.uiState.history.first { it.metadata.title == "Technologic" }.metadata.artist
        waitUntil(TIMEOUT_MS) { barShown() && redraws.get() > 0 }
        // After one artist, Spotify's words could be a name's second half.
        assertEquals("Daft Punk • Recommended for you", saved())
        val drawn = redraws.get()
        // Spotify picks a song by another artist.
        picks("Nightcall", "Kavinsky")
        shadowOf(spotify).executeOnMetadataChanged(spotify.metadata)
        shadowOf(spotify).executeOnPlaybackStateChanged(spotify.playbackState)
        waitUntil(TIMEOUT_MS) { saved() == "Daft Punk" }
        // Saved so, and drawn again in the widget, though it's below the songs the launcher shows. A phone tells what
        // watches Recent from outside the screen of a change each frame; here the test does.
        assertEquals("Daft Punk", HistoryStore(prefs()).load().first { it.metadata.title == "Technologic" }.metadata.artist)
        waitUntil(TIMEOUT_MS) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); redraws.get() > drawn }
        assertTrue(composeRule.onAllNodes(hasText("Recommended for you", substring = true)).fetchSemanticsNodes().isEmpty())
        composeRule.onNode(hasText("Technologic") and hasClickAction()).performScrollTo().performClick()
        fun lyricsAsked() = fake.requestedUrls.filter { it.startsWith(LyricsFinder.SEARCH_URL) }.map { it.toHttpUrl() }
            .filter { it.queryParameter("track_name") == "Technologic" }
        waitUntil(TIMEOUT_MS) { lyricsAsked().isNotEmpty() && model.uiState.result?.title == "Technologic" }
        assertEquals(listOf("Daft Punk"), lyricsAsked().map { it.queryParameter("artist_name") }.distinct())
        assertEquals(MusicMetadata("Technologic", "Daft Punk", lengthMs = 284_000), model.uiState.result)
        // Nothing is asked for by the name with the words, by link or YouTube Music's search, and the link found by it
        // isn't opened.
        waitUntil(TIMEOUT_MS) { !model.lookingUp && fake.requestBodies.any { "Technologic" in it } }
        val asked = fake.requestedUrls + fake.requestBodies
        assertTrue(asked.toString(), asked.none { "Recommended" in it || "%E2%80%A2" in it || "•" in it })
        assertTrue(model.uiState.destinationUrls.values.none { "wrongsong00" in it.url })
    }

    /**
     * What Recent saves of a song [packageName] plays, opened from the bar, once Spotify's words are believed: its
     * artist with them, as Spotify 9.2.4 names some songs it picks (Issue #1405), and no media ID or length.
     */
    private fun savedFromTheBar(packageName: String, label: String): String {
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Daft Punk")
            seen("Recommended for you", "Justice")
        }
        val playing = appSession(packageName, label, label)
        shadowOf(playing).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Let It Happen")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Tame Impala • Recommended for you").build())
        shadowOf(playing).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f, SystemClock.elapsedRealtime()).build())
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(playing)
        MainActivity.playbackFactory = { MediaSessionPlayback(it) }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        val model = controllerModel()
        waitUntil(TIMEOUT_MS) { model.uiState.history.any { it.metadata.title == "Let It Happen" } }
        val saved = model.uiState.history.single().metadata.artist
        assertEquals(saved, HistoryStore(prefs()).load().single().metadata.artist)
        return saved
    }

    @Test
    fun aSongSpotifyPlaysWithItsWordsAndNoIdIsSavedByItsArtistAlone() {
        assertEquals("Tame Impala", savedFromTheBar(MusicService.SPOTIFY.packageName, "Spotify"))
    }

    @Test
    fun aSongAnotherAppPlaysWithSpotifysWordsAndNoIdIsSavedAsItsAppNamesIt() {
        assertEquals("Tame Impala • Recommended for you", savedFromTheBar(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
    }

    @Test
    fun spotifysWordsLearnedOnceTheScreenIsGoneAreLeftForTheNextOne() {
        // A song Spotify picked, saved before PR #1406, and a screen that came and went.
        val url = "https://www.google.com/search?q=Technologic%20by%20Daft%20Punk%20%E2%80%A2%20Recommended%20for%20you"
        val saved = """[{"service":"RECOGNIZED_SONG","type":"TRACK","id":"$url","url":"$url","title":"Technologic","artist":"Daft Punk • Recommended for you"}]"""
        prefs().edit().putString(HistoryStore.KEY_HISTORY, saved).commit()
        launch()
        val model = controllerModel()
        checkNotNull(controller).destroyAndSettle()
        controller = null
        // Spotify's words are learned with no screen up: the screen that's gone doesn't save Recent again, or keep a
        // copy of it; the next screen reads it without them.
        RecommendedWords(prefs()).seen("Recommended for you", "Justice")
        RecommendedWords(prefs()).seen("Recommended for you", "Kavinsky")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(saved, prefs().getString(HistoryStore.KEY_HISTORY, null))
        assertEquals("Daft Punk • Recommended for you", model.uiState.history.single().metadata.artist)
        launch()
        assertEquals("Daft Punk", controllerModel().uiState.history.single().metadata.artist)
    }

    @Test
    fun whenAnAdEndsTheBarAndThePlayerShowTheSongAtItsStartAsLongAsItIs() {
        // Free YouTube Music as a phone had it (the Samsung, 2026-11-26): a song's first play there, behind two ads under
        // its name, 15 and 20 s long, with nothing to tell them from the song by until each ends.
        val title = "Bohemian Rhapsody (Digital Remaster)"
        val music = appSession(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music", "YouTube music")
        fun long(ms: Long) = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Queen")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "").putLong(MediaMetadata.METADATA_KEY_DURATION, ms).build()
        fun at(state: Int) = PlaybackState.Builder().setState(state, 0, 1f, SystemClock.elapsedRealtime()).setActions(2_600_887).setActiveQueueItemId(76).build()
        fun says(metadata: MediaMetadata) {
            shadowOf(music).executeOnMetadataChanged(metadata)
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun isAt(state: Int, afterMs: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(afterMs))
            shadowOf(music).executeOnPlaybackStateChanged(at(state))
            shadowOf(Looper.getMainLooper()).idle()
        }
        shadowOf(music).setMetadata(long(15_061))
        shadowOf(music).setPlaybackState(at(PlaybackState.STATE_PLAYING))
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(music)
        MainActivity.playbackFactory = { MediaSessionPlayback(it) }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertTrue(shown(title))
        assertTrue(described(string(R.string.lyrics_pause)))
        // The first ad ends into the second. Said to play still, it's shown playing; while the second loads, it isn't.
        isAt(PlaybackState.STATE_PLAYING, afterMs = 15_000)
        says(long(20_131))
        composeRule.waitForIdle()
        assertTrue(described(string(R.string.lyrics_pause)))
        isAt(PlaybackState.STATE_BUFFERING, afterMs = 202)
        waitForDescription(string(R.string.lyrics_play))
        assertFalse(described(string(R.string.lyrics_pause)))
        isAt(PlaybackState.STATE_PLAYING, afterMs = 3)
        waitForDescription(string(R.string.lyrics_pause))
        // Opened now, the player has the second ad for the song, as long as the ad is.
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player != null }
        waitForText("0:20")
        // The ad over, the player is on the song, as long as it is, and it waits at its start while it loads.
        isAt(PlaybackState.STATE_PLAYING, afterMs = 20_000)
        says(long(359_491))
        waitForText("5:59")
        assertTrue(shown(title))
        isAt(PlaybackState.STATE_BUFFERING, afterMs = 215)
        waitForDescription(string(R.string.lyrics_play))
        assertFalse(described(string(R.string.lyrics_pause)))
        assertTrue(shown("0:00"))
        // Said to play, it does, from its start.
        isAt(PlaybackState.STATE_PLAYING, afterMs = 4)
        waitForDescription(string(R.string.lyrics_pause))
        assertFalse(described(string(R.string.lyrics_play)))
        assertTrue(shown("0:00"))
        assertTrue(shown("5:59"))
    }

    @Test
    fun aRadioStationKeepsItsButtonsAndPlayerAsItIsUntilItsSongIsHeardAndThenATapShowsTheSong() {
        // VRadio names only the station (#998).
        val radio = FakePlayback().apply {
            access = true
            unnamed.value = Unnamed("com.ilv.vradio", "VRadio", "RTP Antena 2")
            playing.value = Following(PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = true), "VRadio", canSeek = false, appPackage = "com.ilv.vradio", canSkipNext = true)
        }
        MainActivity.playbackFactory = { radio }
        val heard = kotlinx.coroutines.CompletableDeferred<Heard>()
        MainActivity.hearingFactory = { SongHearing { heard.await() } }
        // It can be heard, by the microphone, and is being listened to.
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertTrue(shown("RTP Antena 2"))
        assertTrue(shown("VRadio"))
        // Its buttons are the app's, as for a song.
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_pause)) and hasClickAction()).performClick()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_next_song)) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(false), radio.plays)
        assertEquals(listOf(true), radio.skips)
        // A tap opens its player, as the app names it: no song, so no menu with its link, no words, and nothing kept.
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.songless == true }
        composeRule.waitForIdle()
        assertTrue(shown("RTP Antena 2"))
        assertFalse(described(string(R.string.more_button)))
        assertFalse(described(string(R.string.lyrics_button)))
        assertTrue(composeRule.onAllNodesWithTag(RESULT_TAG).fetchSemanticsNodes().isEmpty())
        closeWords()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertNull(controllerModel().uiState.player)
        // A swipe up opens the same player.
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput { swipe(center, center - Offset(0f, 1500f)) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.songless == true }
        closeWords()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Its song heard, which has a while left, a tap shows it, as a Shazam result.
        heard.complete(Heard.Song(MusicMetadata("Fake Song", "Fake Band", lengthMs = 200_000), null, 50_000, SystemClock.elapsedRealtime()))
        waitForText("Fake Song")
        assertTrue(shown("Fake Band \u00b7 VRadio"))
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag(RESULT_TAG).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(HistoryStore(prefs()).load().none { it.metadata.title == "RTP Antena 2" })
    }

    @Test
    fun aStationWithoutPlaybackStateOpensItsAppInsteadOfOfferingPlay() {
        val radio = FakePlayback().apply {
            access = true
            unnamed.value = Unnamed("com.streema.simpleradio", "Simple Radio", "Blue 100.7 FM", reportsState = false)
        }
        MainActivity.playbackFactory = { radio }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertFalse(described(string(R.string.lyrics_pause)))
        assertFalse(described(string(R.string.lyrics_next_song)))
        composeRule.runOnIdle {
            controllerModel().playingNowPlayPause()
            controllerModel().playingNowSkip()
        }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitForDescription(string(R.string.open_app_button, "Simple Radio"))
        assertFalse(described(string(R.string.lyrics_play)))
        assertFalse(described(string(R.string.lyrics_pause)))
        composeRule.runOnIdle { controllerModel().playerPlayPause() }
        assertTrue(radio.appsPlayed.isEmpty())
        assertTrue(radio.plays.isEmpty())
        assertTrue(radio.skips.isEmpty())
    }

    @Test
    fun aStatelessStationWithNoMicrophoneDoesNotFollowAPausedSessionWithTheSameName() {
        val radio = FakePlayback().apply {
            access = true
            val station = Unnamed("com.streema.simpleradio", "Simple Radio", "Blue 100.7 FM", reportsState = false)
            unnamed.value = station
            playing.value = Following(PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = false), "Simple Radio", canSeek = true, appPackage = station.app)
        }
        MainActivity.playbackFactory = { radio }
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertNull(controllerModel().uiState.playingUnnamed?.following)
        assertFalse(described(string(R.string.lyrics_play)))
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitForDescription(string(R.string.open_app_button, "Simple Radio"))
        assertEquals(true, controllerModel().uiState.player?.songless)
        assertEquals("Simple Radio", controllerModel().uiState.player?.stationAppLabel)
        assertNull(controllerModel().uiState.player?.following)
        assertNull(controllerModel().uiState.result)
    }

    @Test
    fun theOpenStationPlayerUpdatesWithoutFollowingAnUnverifiedSession() {
        val radio = FakePlayback().apply {
            access = true
            unnamed.value = Unnamed("com.streema.simpleradio", "Simple Radio", "Blue 100.7 FM", reportsState = false)
        }
        MainActivity.playbackFactory = { radio }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitForDescription(string(R.string.open_app_button, "Simple Radio"))

        val next = requireNotNull(radio.unnamed.value).copy(name = "Another FM")
        composeRule.runOnIdle { radio.unnamed.value = next }
        composeRule.waitForIdle()
        assertEquals("Another FM", controllerModel().uiState.player?.song?.title)
        assertNull(controllerModel().uiState.player?.following)
        assertFalse(described(string(R.string.lyrics_play)))

        composeRule.runOnIdle { radio.unnamed.value = next.copy(reportsState = true) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player == null && barShown() }
    }

    @Test
    fun aStationIsListenedToOnlyWhileItsBarIsInSightNotUnderItsPlayer() {
        val radio = FakePlayback().apply { access = true; unnamed.value = Unnamed("com.ilv.vradio", "VRadio", "Fake FM") }
        MainActivity.playbackFactory = { radio }
        var listens = 0
        var stopped = 0
        MainActivity.hearingFactory = {
            SongHearing {
                listens++
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    stopped++
                }
            }
        }
        launch()
        waitUntil(TIMEOUT_MS) { listens == 1 }
        // Its player covers the bar, and the main screen with it: the listen stops.
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.songless == true }
        composeRule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1 to 1, listens to stopped)
        // Back on the bar, it's listened to again.
        closeWords()
        waitUntil(TIMEOUT_MS) { listens == 2 }
        assertEquals(1, stopped)
    }

    /**
     * A station named by ear, with the microphone allowed, that heard no song: Shizuku or root then
     * shares the phone's own sound, after a second. Returns how many times it was listened to.
     */
    private fun listensWhenTheSoundIsShared(): Int {
        allowMicrophone()
        val radio = FakePlayback().apply { access = true; unnamed.value = Unnamed("com.ilv.vradio", "VRadio", "Fake FM") }
        MainActivity.playbackFactory = { radio }
        var listens = 0
        MainActivity.hearingFactory = {
            SongHearing {
                listens++
                Heard.Nothing
            }
        }
        launch()
        waitUntil(TIMEOUT_MS) { listens == 1 }
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        return listens
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun fromAndroid10TheStationIsListenedToAgainAtOnceWhenItsSoundIsShared() {
        assertEquals(2, listensWhenTheSoundIsShared())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun beforeAndroid10SharingTheSoundIsNoNewWayToHear() {
        // Android 9 can't capture what other apps play, shared or not.
        assertEquals(1, listensWhenTheSoundIsShared())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.Q])
    fun theActivityRequiresBothMicrophoneAndSharedSoundAccessToCapture() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        launch()
        val capture = ReflectionHelpers.getField<() -> Boolean>(checkNotNull(field(controllerModel(), "playingNow")), "mayCapture")

        assertFalse("Shared sound alone can't be captured without microphone access", capture())
        allowMicrophone()
        assertTrue("With both grants the Activity offers capture", capture())
        PhoneAppOps.projectMedia = AppOpsManager.MODE_IGNORED
        assertFalse("Microphone access alone doesn't grant capture", capture())
    }

    @Test
    fun theBarOfWhatsPlayingCanBeTurnedOff() {
        val playing = MusicMetadata("Demo", "Band")
        MainActivity.playbackFactory = {
            FakePlayback().apply {
                access = true
                onThePhone = Heard.Song(playing, null, 1_000, SystemClock.elapsedRealtime())
                this.playing.value = Following(PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = MusicService.YOUTUBE_MUSIC.packageName)
            }
        }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        click(string(R.string.settings_button))
        val bar = composeRule.onNodeWithText(string(R.string.setting_playing_bar)).performScrollTo()
        bar.assertIsOn()
        bar.performClick()
        bar.assertIsOff()
        assertFalse(prefs().getBoolean("playing_bar", true))
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertFalse(barShown())
        // Kept for the next launch, and back on, it shows again.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        launch()
        composeRule.waitForIdle()
        assertFalse(barShown())
        click(string(R.string.settings_button))
        composeRule.onNodeWithText(string(R.string.setting_playing_bar)).performScrollTo().assertIsOff().performClick()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        waitUntil(TIMEOUT_MS) { barShown() }
    }

    @Test
    fun aSongPlayingAsTheAppOpensIsOfferedWithItsWordsAlreadyFetched() {
        val playing = MusicMetadata("Demo", "Band")
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(playing, null, 1_000, SystemClock.elapsedRealtime())
            this.playing.value = Following(PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true, appPackage = MusicService.YOUTUBE_MUSIC.packageName)
        }
        MainActivity.playbackFactory = { phone }
        fake.handler = { request -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky\nStars"}]""") }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        assertTrue(shown("Band \u00b7 Music"))
        // Fetched before they're asked for, so asking shows them with no wait.
        val kept = java.io.File(app.cacheDir, "lyrics.json")
        waitUntil(TIMEOUT_MS) { kept.exists() && "Stars" in kept.readText() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performClick()
        waitForDescription(string(R.string.lyrics_button))
        click(string(R.string.lyrics_button))
        waitForText("Night sky")
        // Shown from what was kept: the sites the words come from were each asked once.
        assertEquals(1, fake.requestedUrls.count { it.startsWith("https://music.163.com/") })
        // Named by the app, nothing was listened to.
        assertEquals(0, microphone.opened)
    }

    @Test
    fun tappingTheSongPlayingShowsItAndItsOfferGoes() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        click("Iris")
        // The song's player opens, so the bar has nothing left to offer.
        waitUntil(TIMEOUT_MS) { !barShown() }
        assertFalse(barShown())
        assertEquals(0, microphone.opened)
    }

    @Test
    fun theBarSwipesUpToThePlayerAndStaysWithTheSongsCardUnderIt() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        // A swipe the way a finger goes, well past the bar.
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput { swipe(center, center - Offset(0f, 1500f)) }
        // Its player opens, with the song's card made under it for its link tools.
        waitForDescription(string(R.string.more_button))
        assertFalse(barShown())
        closeWords()
        // The card shows the song that plays, and the bar stays, a swipe from its player.
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag(RESULT_TAG).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(barShown())
        assertEquals(playing, HistoryStore(prefs()).load().first().metadata)
    }

    @Test
    fun thePlayersMenuOnTheSongItsAppWentOnToHasThatSongsLinks() {
        val first = MusicMetadata("Iris", "The Goo Goo Dolls")
        val next = MusicMetadata("Slide", "The Goo Goo Dolls")
        val phone = FakePlayback().apply { access = true; onThePhone = Heard.Song(first, null, 42_000, SystemClock.elapsedRealtime()) }
        MainActivity.playbackFactory = { phone }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput { swipe(center, center - Offset(0f, 1500f)) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "Iris" }
        // The app goes on to the next song, which the player takes up.
        phone.onThePhone = Heard.Song(next, null, 0, SystemClock.elapsedRealtime())
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.song == next }
        // Its menu is still there, the next song not looked up till it's opened, so Recent only gets songs that are.
        assertTrue(HistoryStore(prefs()).load().none { it.metadata == next })
        click(string(R.string.more_button))
        // Looking it up leaves the player open, its menu over it.
        assertEquals(next, controllerModel().uiState.player?.song)
        val copy = hasText(string(R.string.copy_link_button)) and isEnabled()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(copy).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("Slide", controllerModel().uiState.result?.title)
        composeRule.onNodeWithContentDescription(string(R.string.dismiss_button)).assertExists()
        composeRule.onNode(copy).performClick()
        composeRule.waitForIdle()
        // The link copied is the next song's, not the one the card was of before.
        val copied = checkNotNull(app.getSystemService(ClipboardManager::class.java).primaryClip) { "Expected app.getSystemService(ClipboardManager::class.java).primaryClip to be non-null" }.getItemAt(0).text.toString()
        assertTrue(copied, copied.contains("Slide") && !copied.contains("Iris"))
        // Still in the player, which is on the song the card now is.
        assertEquals(next, controllerModel().uiState.player?.song)
    }

    @Test
    fun thePlayersPeekGoesOnToANextSongWithFewerLinesThanTheOneBeforeHadSung() {
        // Each song's words have a line each 3 s: the long song 60, the next one 42.
        fake.handler = { request ->
            val title = request.url.queryParameter("track_name")
            val synced = (0 until if (title == "Long") 60 else 42).joinToString("\\n") { "[%02d:%02d.00] $title line $it".format(it * 3 / 60, it * 3 % 60) }
            FakeSpotify.html(request, """[{"trackName":"$title","artistName":"Band","syncedLyrics":"$synced"}]""")
        }
        // The player's peek looks the words up ahead, as on a phone.
        MainActivity.lookAheadLyrics = true
        // Far into the long song, past where the next song's words end, as when Spotify went on in issue 1358.
        val started = SystemClock.elapsedRealtime()
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(MusicMetadata("Long", "Band"), null, 158_000, started)
            playing.value = Following(PlaybackClock(158_000, started), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput { swipe(center, center - Offset(0f, 1500f)) }
        waitForText("Long line 52")
        // The app goes on to the next song, whose words are found at once, all before the next frame: the peek shows its first line.
        composeRule.runOnIdle {
            val now = SystemClock.elapsedRealtime()
            phone.playing.value = null
            phone.onThePhone = Heard.Song(MusicMetadata("Short", "Band"), null, 0, now)
            phone.playing.value = Following(PlaybackClock(0, now), "Music", canSeek = true)
        }
        waitForText("Short line 0")
        assertFalse(shown("Long line 52"))
    }

    @Test
    fun theSongsCardFoundUnderThePlayerLeavesThePlayerAsItWas() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        val phone = FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) }
        MainActivity.playbackFactory = { phone }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput { swipe(center, center - Offset(0f, 1500f)) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "Iris" }
        composeRule.waitForIdle()
        // Followed once by the bar and once by the player, which its card didn't close and open again.
        assertEquals(listOf(playing, playing), phone.followed)
        assertEquals(playing, controllerModel().uiState.player?.song)
    }

    @Test
    fun aShortSwipeUpFromTheBarGoesBackAndLeavesTheBarBe() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput {
            down(center)
            moveBy(Offset(0f, -80f))
        }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.player?.song == playing }
        assertNull(controllerModel().uiState.result)
        composeRule.onRoot().performTouchInput { up() }
        // The player opened as the finger began, and is put away again as it lets go early.
        waitUntil(TIMEOUT_MS) { barShown() && !playerShown() }
    }

    @Test
    fun aSwipeUpFromTheBarLetGoEarlyLeavesTheCardShown() {
        inRecent("Demo")
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        composeRule.onAllNodes(hasText("Demo") and hasClickAction()).onLast().performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "Demo" && barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput {
            down(center)
            moveBy(Offset(0f, -80f))
            up()
        }
        waitUntil(TIMEOUT_MS) { barShown() && !playerShown() }
        // The card shown is still the one there was, and the song playing didn't join Recent.
        assertEquals("Demo", controllerModel().uiState.result?.title)
        assertTrue(HistoryStore(prefs()).load().none { it.metadata == playing })
    }

    @Test
    fun aSwipeUpFromTheBarTakenAwayHalfwayGoesBackToo() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        composeRule.onNodeWithTag(NOW_PLAYING_TAG).performTouchInput {
            down(center)
            moveBy(Offset(0f, -80f))
            cancel()
        }
        waitUntil(TIMEOUT_MS) { barShown() && !playerShown() }
    }

    @Test
    fun theWordsPulledDownALittleAndLetGoStay() {
        wordsOf(null, "Night sky\\nStars")
        waitUntil(TIMEOUT_MS) { shown("Night sky") }
        composeRule.onRoot().performTouchInput {
            down(center)
            moveBy(Offset(0f, 150f))
            // Back up, the pull is undone before the words scroll.
            moveBy(Offset(0f, -100f))
            moveBy(Offset(0f, -100f))
            up()
        }
        composeRule.waitForIdle()
        assertTrue(shown("Night sky"))
    }

    @Test
    fun theOfferUpdatesWhileTheScreenStaysOpenAndResubscribesOnResume() {
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        launch()
        assertFalse(barShown())
        val first = Heard.Song(MusicMetadata("First Test Song", "First Test Artist"), null, 1000, SystemClock.elapsedRealtime())
        composeRule.runOnIdle { phone.onThePhone = first }
        waitForText("First Test Song")
        assertTrue(barShown())
        composeRule.runOnIdle { phone.onThePhone = null }
        composeRule.waitForIdle()
        assertFalse(barShown())
        val next = first.copy(metadata = MusicMetadata("Next Test Song", "Next Test Artist"))
        composeRule.runOnIdle { phone.onThePhone = next }
        waitForText("Next Test Song")
        assertFalse(shown("First Test Song"))
        // Position updates don't keep asking for the same song's lyrics.
        composeRule.runOnIdle { phone.onThePhone = next.copy(offsetMs = 2000) }
        composeRule.waitForIdle()
        assertTrue(shown("Next Test Song"))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause()
        val model = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]
        phone.onThePhone = null
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(next.metadata, model.uiState.playingNow?.song)
        checkNotNull(controller) { "Expected controller to be non-null" }.resume()
        // Back on screen it asks again what plays, and the bar goes once that's answered: on a busy machine the answer
        // can come after the screen is idle, so wait for the bar itself.
        waitUntil(TIMEOUT_MS) { !barShown() }
        composeRule.runOnIdle { phone.onThePhone = first }
        waitForText("First Test Song")
        click("First Test Song")
        // The song's player opens, so the bar has nothing left to offer.
        waitUntil(TIMEOUT_MS) { !barShown() }
    }

    @Test
    fun theBarPausesAnAppThatDoesntSayWhereItIs() {
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        // A radio app plays, and never says where it is: the bar shows it playing, so its button pauses it.
        phone.onThePhone = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null)
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        click(string(R.string.lyrics_pause))
        assertEquals(listOf(false), phone.plays)
    }

    @Test
    fun theBarSkipsOnFromTheEndOfAPartOfALongPlaylistToTheNext() {
        val music = MusicService.YOUTUBE_MUSIC.packageName
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        File(app.cacheDir, "queue_lookups.json").delete()
        fake.handler = { request ->
            val body = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
            when {
                request.url.encodedPath == "/watch_videos" -> FakeSpotify.html(request, "").newBuilder().code(303)
                    .header("Location", "https://www.youtube.com/watch?v=x&list=TLGGnext").build()
                // Each song is found as itself, its video named after its number.
                request.url.encodedPath == "/youtubei/v1/search" -> {
                    val number = checkNotNull(Regex("Song (\\d+)").find(body)) { "Expected Regex(\"Song (\\\\d+)\").find(body) to be non-null" }.groupValues[1]
                    FakeSpotify.html(request, """{"contents":[{"musicResponsiveListItemRenderer":{
                        "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song $number"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Band • Album • 3:00"}]}}}],
                        "playlistItemData":{"videoId":"${number.padStart(11, '0')}"}}}]}""")
                }
                else -> FakeSpotify.html(request, "", code = 404)
            }
        }
        // A list of 60 played through by Crosstune: YouTube Music played the first 50, and is on the last of those.
        val tracks = (1..60).map { MusicMetadata("Song $it", "Band") }
        runBlocking { MainActivity.playQueue(app).play(tracks, MusicService.YOUTUBE_MUSIC, music, 50, tracks.take(50)) }
        for (number in 1..50) phone.inApp(music).value = AppPlays(MusicMetadata("Song $number", "Band"), 99L + number)
        phone.onThePhone = Heard.Song(MusicMetadata("Song 50", "Band"), null, 60_000, SystemClock.elapsedRealtime())
        // As YouTube at a list's last video, the app can't skip on by itself.
        phone.playing.value = Following(
            PlaybackClock(60_000, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = music, durationMs = 200_000
        )
        launch()
        waitForText("Band \u00b7 YouTube Music")
        click(string(R.string.lyrics_next_song))
        waitUntil(TIMEOUT_MS) { phone.listsAsked.isNotEmpty() }
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=00000000051&list=TLGGnext"), phone.listsAsked)
        assertTrue(phone.skips.isEmpty())
    }

    @Test
    fun theBarForTheSongPlayingPausesSkipsAndOpensItsPlayerAndStaysWhilePaused() {
        val youTubeMusic = MusicService.YOUTUBE_MUSIC.packageName
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        phone.onThePhone = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 42_000, SystemClock.elapsedRealtime())
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Before its app says where it is, it's the song and its artist.
        assertTrue(shown("The Goo Goo Dolls"))
        val now = SystemClock.elapsedRealtime()
        phone.playing.value = Following(
            PlaybackClock(60_000, now, playing = true), "YouTube Music", canSeek = true, appPackage = youTubeMusic,
            canSkipNext = true, durationMs = 200_000
        )
        waitForText("The Goo Goo Dolls \u00b7 YouTube Music")
        // Its buttons are the app's.
        click(string(R.string.lyrics_pause))
        assertEquals(listOf(false), phone.plays)
        click(string(R.string.lyrics_next_song))
        assertEquals(listOf(true), phone.skips)
        // The app can't go on to another song.
        phone.playing.value = Following(PlaybackClock(60_000, now, playing = true), "YouTube Music", canSeek = true, appPackage = youTubeMusic, durationMs = 200_000)
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_next_song)) and !isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        // Paused, the app stops saying it plays it, but still has it: the bar stays, to play it again.
        phone.playing.value = Following(PlaybackClock(60_000, now, playing = false), "YouTube Music", canSeek = true, appPackage = youTubeMusic, durationMs = 200_000)
        phone.onThePhone = null
        waitForDescription(string(R.string.lyrics_play))
        assertTrue(barShown())
        click(string(R.string.lyrics_play))
        assertEquals(listOf(false, true), phone.plays)
        // Returning while it's still paused keeps the song, but checks that its app still has it.
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop().restart().resume()
        waitForDescription(string(R.string.lyrics_play))
        assertTrue(barShown())
        // A tap on the song opens its player, and closing that brings the bar back.
        click("Iris")
        waitForDescription(string(R.string.player_playing_in, "YouTube Music"))
        assertFalse(barShown())
        closeWords()
        // Once the song the tap looked up is found, which happens off the main thread.
        waitUntil(TIMEOUT_MS) { barShown() }
        // The app letting it go takes the bar away.
        phone.playing.value = null
        waitUntil(TIMEOUT_MS) { !barShown() }
        // An old offer mustn't come back after its app has let the song go.
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop().restart().resume()
        composeRule.waitForIdle()
        assertFalse(barShown())
    }

    @Test
    fun theSongPlayingIsOfferedOnlyWhileNothingElseIsOnScreen() {
        val phone = FakePlayback().apply { access = true; onThePhone = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 42_000, SystemClock.elapsedRealtime()) }
        MainActivity.playbackFactory = { phone }
        shazamAnswers(NO_MATCH)
        allowMicrophone()
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Typing a song in, it gives way.
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("Other Song")
        composeRule.waitForIdle()
        assertFalse(barShown())
        composeRule.onAllNodes(hasSetTextAction())[0].performTextClearance()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Stopped meanwhile, Crosstune listens itself, and what it heard is shown alone.
        phone.onThePhone = null
        recognize()
        waitForText(string(R.string.listening_text))
        assertFalse(barShown())
        microphone.play(1.0)
        microphone.end()
        waitForText(string(R.string.error_no_match))
        assertFalse(barShown())
    }

    @Test
    fun anotherSongOpenKeepsTheSongPlayingOfferedAndClosesWithItsBoxEmpty() {
        val url = "https://www.google.com/search?q=A%20Song%20by%20Example%20Band"
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), MusicMetadata("A Song", "Example Band")))
        MainActivity.playbackFactory = { FakePlayback().apply { access = true; onThePhone = Heard.Song(MusicMetadata("Iris", "The Goo Goo Dolls"), null, 42_000, SystemClock.elapsedRealtime()) } }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Found by its name, the song leaves the box empty, yet still closes.
        click("A Song")
        // Its card waits on a cover it has none of, asked of the fake network on a thread of its own.
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag(RESULT_TAG).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(barShown())
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("Other Song")
        composeRule.waitForIdle()
        assertFalse(barShown())
        composeRule.onAllNodes(hasSetTextAction())[0].performTextClearance()
        waitUntil(TIMEOUT_MS) { barShown() }
        click(string(R.string.clear_button))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RESULT_TAG).assertDoesNotExist()
        assertTrue(barShown())
    }

    @Test
    fun withoutAccessToMusicAppsNothingIsOfferedAsPlaying() {
        val playing = MusicMetadata("Iris", "The Goo Goo Dolls")
        val phone = FakePlayback().apply { access = true; onThePhone = Heard.Song(playing, null, 42_000, SystemClock.elapsedRealtime()) }
        MainActivity.playbackFactory = { phone }
        launch()
        waitUntil(TIMEOUT_MS) { barShown() }
        // Access taken away while away, what was offered goes with it.
        phone.access = false
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        composeRule.waitForIdle()
        assertFalse(barShown())
        assertFalse(shown("Iris"))
    }

    @Test
    fun itListensThenShowsTheSongLikeAShazamLink() {
        allowMicrophone()
        launch()
        // With no other app, Crosstune listens itself.
        recognize()
        // It listens until there's something to hear.
        waitForText(string(R.string.listening_text))
        waitUntil(TIMEOUT_MS) { microphone.opened == 1 }
        microphone.play(3.0)
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText("Iris")).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(RESULT_TAG).assertExists()
        assertTrue(shown("https://music.apple.com/us/song/1109658204"))
        assertTrue(fake.requestedUrls.contains("https://itunes.apple.com/lookup?id=1109658204&country=us"))
        assertTrue(microphone.closed)
        assertEquals(MusicService.APPLE_MUSIC, HistoryStore(prefs()).load().first().link.service)
        assertTrue(!shown(string(R.string.listening_text)))
    }

    @Test
    fun theWordsOfASongHeardFollowOnFromWhereItWasHeard() {
        // Shazam says the sound sent starts 12.5 seconds into the song.
        val synced = """[{"trackName":"Demo","artistName":"Band","syncedLyrics":"[00:00.00] Start\n[00:10.00] Ten\n[10:00.00] Late"}]"""
        fake.handler = { request ->
            when (request.url.host) {
                "amp.shazam.com" -> FakeSpotify.html(request, """{"matches":[{"id":"1","offset":12.5}],"track":{"title":"Demo","subtitle":"Band"}}""")
                "lrclib.net" -> FakeSpotify.html(request, synced)
                else -> FakeSpotify.html(request, "{}")
            }
        }
        allowMicrophone()
        launch()
        microphone.play(3.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        // No music app plays it, so it follows what Crosstune heard: the line sung from 10 seconds in.
        waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText("Ten") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("Late") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, false)).assertExists()
    }

    @Test
    fun aSongAppleMusicDoesntHaveIsKnownByName() {
        shazamAnswers("""{"matches":[{"id":"1"}],"track":{"title":"Demo","subtitle":"Band","images":{"coverart":"https://example.com/demo.jpg"}}}""")
        allowMicrophone()
        launch()
        microphone.play(3.0)
        recognize()
        waitForText("Demo")
        composeRule.onNodeWithTag(RESULT_TAG).assertExists()
        val saved = HistoryStore(prefs()).load().first()
        assertEquals(MusicMetadata("Demo", "Band", artworkUrl = "https://example.com/demo.jpg"), saved.metadata)
        assertEquals(null, saved.link.service)
        // Shazam's cover is enough; nothing else is looked up. The cover loads on its own, after the title shows, by the
        // card or by the launcher's shortcut to Recent (`AppShortcuts`): on a busy machine its request came after the
        // title was seen, and the wait is for either.
        fun hosts() = fake.requestedUrls.map { it.toHttpUrl().host }.distinct()
        waitUntil(TIMEOUT_MS) { "example.com" in hosts() }
        assertEquals(listOf("amp.shazam.com", "example.com"), hosts())
    }

    @Test
    fun noMatchSaysSoAndTryAgainListensAgain() {
        shazamAnswers(NO_MATCH)
        allowMicrophone()
        launch()
        microphone.play(1.0)
        microphone.end()
        recognize()
        waitForText(string(R.string.error_no_match))
        assertEquals(1, shazamRequests())

        shazamAnswers(MATCH)
        microphone.play(1.0)
        microphone.end()
        click(string(R.string.retry_button))
        waitForText("Iris")
        assertEquals(2, microphone.opened)
        assertTrue(!shown(string(R.string.error_no_match)))
    }

    @Test
    fun offlineItsTheNetworkError() {
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        // Asked again with more sound once, in case it was a moment, then it says so.
        microphone.play(12.0)
        recognize()
        waitForText(string(R.string.error_network))
        // Try again listens again, rather than looking anything up.
        shazamAnswers(MATCH)
        microphone.play(3.0)
        click(string(R.string.retry_button))
        waitForText("Iris")
        assertEquals(2, microphone.opened)
    }

    /** A song named by ear, Demo by Band, whose card shows; LRCLIB has its words. */
    private fun demoCard() {
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        fake.handler = { request ->
            FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky\nStars","syncedLyrics":"[00:00.00] Night sky\n[00:30.00] Stars"}]""")
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
    }

    @Test
    fun aSongKeptOfflineIsFetchedOnWiFiAndKeptWhereAndroidDoesntClearIt() {
        val connection = FakeConnection(unmetered = false)
        MainActivity.connectionFactory = { connection }
        demoCard()
        fake.requestedUrls.clear()
        click(string(R.string.keep_offline))
        // On mobile data, it waits for Wi-Fi.
        waitForKeeping(R.string.keeping_offline)
        assertEquals(0, fake.requestedUrls.count { "lrclib.net" in it })
        connection.unmetered.value = true
        waitForKeeping(R.string.kept_offline)
        // Away from the app's cache, which Android may clear to make room.
        waitUntil(TIMEOUT_MS) { File(app.noBackupFilesDir, "kept/lyrics.json").let { it.isFile && "Night sky" in it.readText() } }
        // Tapped again, it's let go.
        click(string(R.string.kept_offline))
        waitForKeeping(R.string.keep_offline)
    }

    @Test
    fun aSongLrclibMarksInstrumentalKeptOfflineKeepsItsWordsAndTheirTranslation() {
        // Review of PR #919: two of LRCLIB's copies marked instrumental and one with words, kept with Download. On main,
        // its words, and what goes with them, are kept, and show offline.
        MainActivity.connectionFactory = { FakeConnection() }
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        val marked = """{"trackName":"Demo","artistName":"Band","instrumental":true}"""
        fake.handler = { request ->
            when (request.url.host) {
                "lrclib.net" -> FakeSpotify.html(request, """[$marked,$marked,{"trackName":"Demo","artistName":"Band","syncedLyrics":"[00:00.00] Night sky\n[00:30.00] Stars"}]""")
                else -> FakeSpotify.html(request, "{}")
            }
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        waitUntil(TIMEOUT_MS) { File(app.noBackupFilesDir, "kept/lyrics.json").let { it.isFile && "Night sky" in it.readText() } }
        assertTrue(fake.requestedUrls.any { it.startsWith(Translator.GOOGLE_URL) })
        // Offline, with no app on the phone playing it to listen to, they show.
        fake.handler = { request -> throw java.io.IOException("offline ${request.url.host}") }
        click(string(R.string.lyrics_button))
        waitForText("Night sky")
    }

    /** Demo, as Spotify follows it, with its like showing whether it's [liked] there, or not saying. */
    private fun demoFollowed(liked: Boolean?) = Following(
        PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = true), "Spotify", canSeek = true,
        appPackage = MusicService.SPOTIFY.packageName, like = AppAction("ADD_TO", "Add to collection", 1, liked)
    )

    /** An app the test can see, playing Demo when [liked] says how its like shows, or nothing yet. */
    private fun appPlayingDemo(playing: Boolean = true, liked: Boolean? = false): FakePlayback {
        val music = FakePlayback().apply {
            access = true
            if (playing) {
                onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, 1_000, SystemClock.elapsedRealtime())
                this.playing.value = demoFollowed(liked)
            }
        }
        MainActivity.playbackFactory = { music }
        MainActivity.connectionFactory = { FakeConnection() }
        return music
    }

    @Test
    fun aSongKeptOfflineWhileItPlaysIsLikedInItsAppOnceSoItDownloadsThereToo() {
        val music = appPlayingDemo()
        demoCard()
        click(string(R.string.keep_offline))
        waitUntil(TIMEOUT_MS) { music.liked == 1 }
        // The app then shows it liked; unliked there later, it stays so.
        music.playing.value = demoFollowed(liked = true)
        music.playing.value = demoFollowed(liked = false)
        composeRule.waitForIdle()
        assertEquals(1, music.liked)
    }

    @Test
    fun keepingOneSongOfflineDoesNotLikeTheDifferentSongThatIsPlaying() {
        val music = appPlayingDemo(playing = false)
        demoCard()
        music.onThePhone = Heard.Song(MusicMetadata("Another", "Band"), null, 1_000, SystemClock.elapsedRealtime())
        music.playing.value = demoFollowed(liked = false)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.playingNow?.song?.title == "Another" }
        assertEquals("Demo", controllerModel().uiState.result?.title)
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        assertEquals(0, music.liked)
    }

    @Test
    fun aSongKeptOfflineIsLikedInItsAppTheNextTimeItPlays() {
        val music = appPlayingDemo(playing = false)
        demoCard()
        click(string(R.string.keep_offline))
        composeRule.waitForIdle()
        assertEquals(0, music.liked)
        music.playing.value = demoFollowed(liked = false)
        music.onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, 1_000, SystemClock.elapsedRealtime())
        waitUntil(TIMEOUT_MS) { music.liked == 1 }
    }

    /** Keeps Demo for offline while it plays where its like shows [liked], and checks it isn't pressed. */
    private fun keptWithoutALike(liked: Boolean?) {
        val music = appPlayingDemo(liked = liked)
        demoCard()
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        composeRule.waitForIdle()
        assertEquals(0, music.liked)
    }

    // Pressed, its like would unlike it.
    @Test
    fun aSongKeptOfflineIsntPressedWhereItsLikedAlready() = keptWithoutALike(liked = true)

    @Test
    fun aSongKeptOfflineIsntPressedWhereItsAppDoesntShowWhetherItsLiked() = keptWithoutALike(liked = null)

    @Test
    fun switchedOffASongKeptOfflineIsntLikedInItsApp() {
        prefs().edit().putBoolean("offline_likes", false).commit()
        val music = appPlayingDemo()
        demoCard()
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        composeRule.waitForIdle()
        assertEquals(0, music.liked)
    }

    @Test
    fun aJapaneseSongKeptOfflineKeepsHowItsKanjiAreSungToo() {
        MainActivity.connectionFactory = { FakeConnection() }
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        fake.handler = { request ->
            when {
                request.url.host != "utaten.com" -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""")
                request.url.encodedPath == "/search" ->
                    FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                else -> FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br /></div>""")
            }
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        // The dictionary reads 都会 as とかい; it's sung まち, and that's kept too.
        waitUntil(TIMEOUT_MS) { File(app.noBackupFilesDir, "kept/sung_readings.json").let { it.isFile && "まち" in it.readText() } }
    }

    /**
     * Whether a Japanese song's title and artist go to UtaTen with the words shown as [readings], [romaji]
     * and [wordsAs] say: while its words show or, [offline], while it's kept offline.
     */
    private fun utaTenAsked(readings: Boolean, romaji: Boolean, wordsAs: WordsAs, offline: Boolean): Boolean {
        prefs().edit().putBoolean("lyrics_readings", readings).putBoolean("lyrics_romanized", romaji).putString("lyrics_words_as", wordsAs.name).commit()
        val asked = { fake.requestedUrls.any { it.toHttpUrl().host == "utaten.com" } }
        val sites = { request: okhttp3.Request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } }
        if (offline) {
            MainActivity.connectionFactory = { FakeConnection() }
            MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
            fake.handler = { request -> sites(request) ?: FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""") }
            allowMicrophone()
            launch()
            recognize()
            waitForText("Demo")
            click(string(R.string.keep_offline))
            // Kept once all it needs is looked up, UtaTen too when it's asked.
            waitForKeeping(R.string.kept_offline)
        } else {
            wordsOf(null, "都会の夜", sites = sites)
            // Asked once the words are read, a moment after they show; with nothing to read, they're not.
            if (readings || romaji || wordsAs != WordsAs.WRITTEN) waitUntil(TIMEOUT_MS) { asked() } else waitUntil(TIMEOUT_MS) { shown("都会の夜") }
        }
        composeRule.waitForIdle()
        return asked()
    }

    @Test
    fun aJapaneseSongsNameGoesToUtaTenWithReadingsOn() {
        assertTrue(utaTenAsked(readings = true, romaji = false, wordsAs = WordsAs.WRITTEN, offline = false))
    }

    @Test
    fun aJapaneseSongsNameGoesToUtaTenWithRomajiOn() {
        assertTrue(utaTenAsked(readings = false, romaji = true, wordsAs = WordsAs.WRITTEN, offline = false))
    }

    @Test
    fun aJapaneseSongsNameGoesToUtaTenWithItsWordsShownInKana() {
        assertTrue(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.KANA, offline = false))
    }

    @Test
    fun aJapaneseSongsNameDoesntGoToUtaTenWithItsWordsShownAsWritten() {
        assertFalse(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.WRITTEN, offline = false))
    }

    @Test
    fun aJapaneseSongKeptOfflineHasItsNameGoToUtaTenWithReadingsOn() {
        assertTrue(utaTenAsked(readings = true, romaji = false, wordsAs = WordsAs.WRITTEN, offline = true))
    }

    @Test
    fun aJapaneseSongKeptOfflineHasItsNameGoToUtaTenWithRomajiOn() {
        assertTrue(utaTenAsked(readings = false, romaji = true, wordsAs = WordsAs.WRITTEN, offline = true))
    }

    @Test
    fun aJapaneseSongKeptOfflineHasItsNameGoToUtaTenWithItsWordsShownInKana() {
        assertTrue(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.KANA, offline = true))
    }

    @Test
    fun aJapaneseSongKeptOfflineDoesntHaveItsNameGoToUtaTenWithItsWordsShownAsWritten() {
        assertFalse(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.WRITTEN, offline = true))
    }

    @Test
    fun aJapaneseSongsNameGoesToUtaTenWithItsWordsShownInLatinLetters() {
        assertTrue(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.LATIN, offline = false))
    }

    @Test
    fun aJapaneseSongKeptOfflineHasItsNameGoToUtaTenWithItsWordsShownInLatinLetters() {
        assertTrue(utaTenAsked(readings = false, romaji = false, wordsAs = WordsAs.LATIN, offline = true))
    }

    /**
     * Whether a Japanese song's name goes to UtaTen when readings, on as its words are being read, are turned off before
     * they're read: as they show or, [offline], as it's kept offline.
     */
    private fun utaTenAskedOnceTurnedOff(offline: Boolean): Boolean {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        val asked = { fake.requestedUrls.any { it.toHttpUrl().host == "utaten.com" } }
        val sites = { request: okhttp3.Request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } }
        if (offline) {
            MainActivity.connectionFactory = { FakeConnection() }
            MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
            fake.handler = { request -> sites(request) ?: FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""") }
            allowMicrophone()
            launch()
            recognize()
            waitForText("Demo")
            gate.held = true
            click(string(R.string.keep_offline))
        } else {
            wordsOf(null, "都会の夜", sites = sites, before = { gate.held = true })
        }
        // The words are being read, away from the screen, when readings are turned off.
        waitUntil(TIMEOUT_MS) { gate.queued.isNotEmpty() }
        composeRule.runOnIdle { controllerModel().setReadings(false) }
        gate.letGo()
        if (offline) waitForKeeping(R.string.kept_offline)
        else waitUntil(TIMEOUT_MS) { shown("都会の夜") }
        // Asked at once when it is: the fake answers at once.
        val until = System.currentTimeMillis() + 3_000
        while (!asked() && System.currentTimeMillis() < until) composeRule.waitForIdle()
        return asked()
    }

    @Test
    fun aJapaneseSongsNameDoesntGoToUtaTenOnceReadingsAreTurnedOffWhileItsWordsAreRead() {
        assertFalse(utaTenAskedOnceTurnedOff(offline = false))
    }

    @Test
    fun aJapaneseSongKeptOfflineDoesntHaveItsNameGoToUtaTenOnceReadingsAreTurnedOffWhileItsWordsAreRead() {
        assertFalse(utaTenAskedOnceTurnedOff(offline = true))
    }

    @Test
    fun wordsReadAsReadingsAreTurnedOffShowNoReadingAndAreReadAgainOnceOn() {
        assertFalse(utaTenAskedOnceTurnedOff(offline = false))
        assertTrue(controllerModel().uiState.learning.lines.isEmpty())
        composeRule.runOnIdle { controllerModel().setReadings(true) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.lines.isNotEmpty() }
    }

    /** How many requests reached UtaTen. */
    private fun utatenRequests() = fake.requestedUrls.count { it.toHttpUrl().host == "utaten.com" }

    /**
     * How many requests reach UtaTen when readings are turned off after the first one has already left,
     * while the words show or, [offline], while the song is kept offline. The first answer is held until then.
     */
    private fun utatenRequestsOnceTheFirstIsOut(offline: Boolean): Int {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val hold = CountDownLatch(1)
        val started = CountDownLatch(1)
        val ruby = """<span class="ruby"><span class="rb">都会</span><span class="rt">まち</span></span>"""
        val search = """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>"""
        val page = """<div class="hiragana" >${ruby}の${ruby.replace("都会", "夜").replace("まち", "よる")}<br /></div>"""
        val sites = { request: okhttp3.Request ->
            if (request.url.host != "utaten.com") null
            else {
                // The first request is the search. Held, so readings can be turned off before the song's page is opened.
                if (started.count == 1L) {
                    started.countDown()
                    hold.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }
                FakeSpotify.html(request, if (request.url.encodedPath == "/search") search else page)
            }
        }
        if (offline) {
            MainActivity.connectionFactory = { FakeConnection() }
            MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
            fake.handler = { request -> sites(request) ?: FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""") }
            allowMicrophone()
            launch()
            recognize()
            waitForText("Demo")
            click(string(R.string.keep_offline))
        } else {
            wordsOf(null, "都会の夜", sites = sites)
        }
        // Idle the screen while the first request is out: waiting here without that never lets it leave.
        waitUntil(TIMEOUT_MS) { started.count == 0L }
        composeRule.runOnIdle { controllerModel().setReadings(false) }
        hold.countDown()
        // The fake answers at once, so a second request would already have left.
        val until = System.currentTimeMillis() + 3_000
        while (utatenRequests() < 2 && System.currentTimeMillis() < until) {
            composeRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
        return utatenRequests()
    }

    @Test
    fun noFurtherUtaTenRequestLeavesOnceReadingsAreTurnedOffAfterTheFirstHasLeft() {
        assertEquals(fake.requestedUrls.filter { "utaten.com" in it }.toString(), 1, utatenRequestsOnceTheFirstIsOut(offline = false))
    }

    @Test
    fun noFurtherUtaTenRequestLeavesFromASongKeptOfflineOnceReadingsAreTurnedOffAfterTheFirstHasLeft() {
        assertEquals(fake.requestedUrls.filter { "utaten.com" in it }.toString(), 1, utatenRequestsOnceTheFirstIsOut(offline = true))
        val kept = listOf(File(app.cacheDir, "sung_readings.json"), File(app.noBackupFilesDir, "kept/sung_readings.json"))
            .filter { it.isFile }.joinToString { it.readText() }
        assertFalse("a result was kept after readings were turned off: $kept", "utaten|${SungReadings.CACHE_VERSION}|" in kept)
    }

    @Test
    fun aSongKeptOfflineBeforeNoneWasCachedAgainStillShowsHowItsKanjiAreSungWithNoNetwork() {
        MainActivity.connectionFactory = { FakeConnection() }
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        fake.handler = { request ->
            when {
                request.url.host != "utaten.com" -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""")
                request.url.encodedPath == "/search" ->
                    FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                else -> FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br /></div>""")
            }
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        val pinned = File(app.noBackupFilesDir, "kept/sung_readings.json")
        waitUntil(TIMEOUT_MS) { pinned.isFile && "まち" in pinned.readText() && "utaten|${SungReadings.CACHE_VERSION}|" in pinned.readText() }
        controller?.destroyAndSettle()
        // What version 3, the oldest whose readings are still used, kept for this song, still pinned: the version is in the key.
        pinned.writeText(pinned.readText().replace("utaten|${SungReadings.CACHE_VERSION}|", "utaten|3|"))
        File(app.cacheDir, "sung_readings.json").delete()
        fake.requestedUrls.clear()
        fake.handler = { request ->
            if (request.url.host == "utaten.com") throw IOException("offline")
            FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"都会の夜"}]""")
        }
        launch()
        recognize()
        waitForText("Demo")
        waitForKeeping(R.string.kept_offline)
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { readingShown("まち") || readingShown("とかい") || utatenRequests() > 0 }
        assertEquals(fake.requestedUrls.filter { "utaten.com" in it }.toString(), 0, utatenRequests())
        assertTrue(readingShown("まち"))
        assertFalse(readingShown("とかい"))
    }

    @Test
    fun withNoRoomLeftASongKeptOfflineSaysSo() {
        prefs().edit().putInt("offline_space_mb", 0).commit()
        MainActivity.connectionFactory = { FakeConnection() }
        demoCard()
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.offline_out_of_space)
        // Given room, it's fetched at once.
        controllerModel().offlineKeeping.setSpace(200)
        waitForKeeping(R.string.kept_offline)
    }

    @Test
    fun whatsKeptOfflineStillShowsKeptWhenTheAppIsOpenedAgain() {
        MainActivity.connectionFactory = { FakeConnection() }
        demoCard()
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        controller?.destroyAndSettle()
        launch()
        recognize()
        waitForText("Demo")
        waitForKeeping(R.string.kept_offline)
    }

    @Test
    fun aSongWhoseWordsCantBeReachedIsNotKeptUntilTheyCanBe() {
        MainActivity.connectionFactory = { FakeConnection() }
        val down = java.util.concurrent.atomic.AtomicBoolean(true)
        // Only the words looked up to keep it: the song is looked up, and refused, before it's kept.
        val refusedWords = java.util.concurrent.atomic.AtomicInteger()
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        fake.handler = { request ->
            if (down.get()) {
                if (request.url.host == "lrclib.net") refusedWords.incrementAndGet()
                throw IOException("offline")
            }
            FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky"}]""")
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.keep_offline))
        waitUntil(TIMEOUT_MS) { refusedWords.get() > 0 && keepingSays(R.string.keeping_offline) }
        assertFalse(keepingSays(R.string.kept_offline))
        // The next network it tries again.
        down.set(false)
        controllerModel().offlineKeeping.unmeteredChanged(true)
        waitForKeeping(R.string.kept_offline)
    }

    @Test
    fun aSongWhoseSungReadingsCantBeReachedIsKeptWithTheRestOfItsAlbumAndTheyreAskedForOnTheNextNetwork() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        MainActivity.connectionFactory = { FakeConnection() }
        val down = java.util.concurrent.atomic.AtomicBoolean(true)
        val embed = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"trackList":[
            {"title":"First Song","subtitle":"Band"},{"title":"Second Song","subtitle":"Band"}]}}}}}}</script>"""
        // The Japanese song first, so its readings failing comes before the other's words are looked up.
        val englishAsked = java.util.concurrent.atomic.AtomicBoolean(false)
        fake.handler = { request ->
            val url = request.url.toString()
            when {
                request.url.host == "utaten.com" -> if (down.get()) throw IOException("offline") else utaTenSingsMachi(request)
                request.url.host == "open.spotify.com" && request.url.encodedPath.startsWith("/embed/") -> FakeSpotify.html(request, embed)
                request.url.host == "open.spotify.com" -> FakeSpotify.html(request, FakeSpotify.trackPage("Road Trip | Spotify", "album"))
                "Second" in url -> FakeSpotify.html(request, """[{"trackName":"Second Song","artistName":"Band","plainLyrics":"Night sky"}]""").also { englishAsked.set(true) }
                else -> FakeSpotify.html(request, """[{"trackName":"First Song","artistName":"Band","plainLyrics":"都会の夜"}]""")
            }
        }
        launch()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy")
        click(string(R.string.resolve_button))
        waitForText("First Song")
        click(string(R.string.keep_offline))
        // Both kept: the English one's words too, after UtaTen failed for the Japanese one.
        waitForKeeping(R.string.kept_offline)
        assertTrue(utatenRequests() > 0)
        assertTrue(englishAsked.get())
        val pinned = File(app.noBackupFilesDir, "kept/sung_readings.json")
        assertFalse(pinned.isFile && "まち" in pinned.readText())
        // Kept as still to be read, the Japanese one only.
        val songs = File(app.noBackupFilesDir, "kept/songs.json")
        assertEquals(1, org.json.JSONArray(songs.readText()).getJSONObject(0).getJSONArray("unread").length())
        // The next network costing no data, they're asked for again, and kept.
        down.set(false)
        controllerModel().offlineKeeping.unmeteredChanged(true)
        waitUntil(TIMEOUT_MS) { pinned.isFile && "まち" in pinned.readText() && org.json.JSONArray(songs.readText()).getJSONObject(0).getJSONArray("unread").length() == 0 }
    }

    @Test
    fun aNetworkBackWhileTheLastOneStillFailsIsTriedAgainToo() {
        MainActivity.connectionFactory = { FakeConnection() }
        val model = java.util.concurrent.atomic.AtomicReference<MainViewModel>()
        // The time round that keeps it. Told by the round, not by what's asked: the song's card asks the same
        // services, and its requests can arrive late, after the tap that keeps it (Issue #938).
        val keeping = java.util.concurrent.atomic.AtomicInteger(Int.MAX_VALUE)
        val telling = java.util.concurrent.atomic.AtomicBoolean(false)
        val told = CountDownLatch(1)
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        fake.handler = { request ->
            val round = model.get()?.offlineKeeping?.rounds ?: 0
            when {
                round < keeping.get() -> throw IOException("offline")
                round == keeping.get() -> {
                    // The next network comes while each request of the first time round still fails on the one that
                    // went away: none fails before it's told, so the fetch is still running when it hears.
                    if (telling.compareAndSet(false, true)) {
                        // Told even when the telling fails, so the test ends on that failure and not on a wait.
                        try {
                            networkBackNow()
                        } finally {
                            told.countDown()
                        }
                    }
                    told.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    throw IOException("offline")
                }
                else -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky"}]""")
            }
        }
        allowMicrophone()
        launch()
        model.set(controllerModel())
        recognize()
        waitForText("Demo")
        composeRule.waitForIdle()
        keeping.set(model.get().offlineKeeping.rounds + 1)
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        // Told while the first time round failed, and kept the next time round, which that started.
        assertTrue(telling.get())
        assertEquals(keeping.get() + 1, model.get().offlineKeeping.rounds)
    }

    /**
     * The next network, told to the app on its own thread before the request asked on the last one
     * fails: told after, it'd only start over, and going round again wouldn't be what's tried.
     */
    private fun networkBackNow() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return controllerModel().offlineKeeping.unmeteredChanged(true)
        val told = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            controllerModel().offlineKeeping.unmeteredChanged(true)
            told.countDown()
        }
        assertTrue(told.await(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test
    fun aSongWithNoWordsAnywhereIsKeptAllTheSame() {
        MainActivity.connectionFactory = { FakeConnection() }
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        fake.handler = { request -> FakeSpotify.html(request, "[]") }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
    }

    /** Kept offline with [switchedOn] set in advance, the hosts asked once it's kept. */
    private fun hostsAskedKeepingWith(switchedOn: String?): List<String> {
        switchedOn?.let { prefs().edit().putBoolean(it, true).commit() }
        MainActivity.connectionFactory = { FakeConnection() }
        demoCard()
        // These checks need successful chord-site responses, not the lyrics JSON used by the card.
        val sites = chordSitesWithNone()
        val answer = fake.handler
        fake.handler = { request -> sites(request) ?: answer(request) }
        fake.requestedUrls.clear()
        click(string(R.string.keep_offline))
        waitForKeeping(R.string.kept_offline)
        return fake.requestedUrls.toList()
    }

    @Test
    fun aSongKeptOfflineKeepsNeitherTranslationNorChordsUnlessSwitchedOn() {
        val plain = hostsAskedKeepingWith(null)
        assertTrue(plain.any { "lrclib.net" in it })
        assertFalse(plain.any { "translate" in it || "mymemory" in it })
        assertFalse(plain.any { "ultimate-guitar" in it })
    }

    @Test
    fun aSongKeptOfflineKeepsItsTranslationWhenSwitchedOn() {
        prefs().edit().putString("translate_into", "de").commit()
        assertTrue(hostsAskedKeepingWith("lyrics_translation").any { GOOGLE_TRANSLATE_HOST in it && "tl=de" in it })
    }

    @Test
    fun aSongKeptOfflineInALanguageItsReaderKnowsIsNotSentToBeTranslated() {
        prefs().edit().putString("translate_into", "de-AT").putStringSet("untranslated_languages", setOf("fr")).commit()
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "de" } }
        assertFalse(hostsAskedKeepingWith("lyrics_translation").any { GOOGLE_TRANSLATE_HOST in it || "mymemory" in it })
    }

    @Test
    fun aSongKeptOfflineInALanguageLeftUntranslatedIsNotSentToBeTranslated() {
        prefs().edit().putString("translate_into", "de").putStringSet("untranslated_languages", setOf("fr")).commit()
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "fr" } }
        assertFalse(hostsAskedKeepingWith("lyrics_translation").any { GOOGLE_TRANSLATE_HOST in it || "mymemory" in it })
    }

    @Test
    fun aSongKeptOfflineKeepsItsChordsWhenSwitchedOn() {
        assertTrue(hostsAskedKeepingWith("lyrics_chords").any { "ultimate-guitar" in it })
    }

    @Test
    fun aKeptSongWaitsForFailedChordsAndFinishesWhenTheNetworkComesBack() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val connection = FakeConnection()
        MainActivity.connectionFactory = { connection }
        demoCard()
        val sites = chordSitesWithNone()
        val answer = fake.handler
        val up = java.util.concurrent.atomic.AtomicBoolean(false)
        fake.handler = { request ->
            if (request.url.host == "www.ultimate-guitar.com" && !up.get()) throw IOException("offline chords")
            sites(request) ?: answer(request)
        }
        fake.requestedUrls.clear()
        click(string(R.string.keep_offline))
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { "ultimate-guitar.com" in it } }
        val job = composeRule.runOnIdle { checkNotNull(controllerModel().offlineKeeping.keeping) { "Expected the fetching to have started" } }
        waitUntil(TIMEOUT_MS) { job.isCompleted }
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.keptOffline.single().done })
        assertFalse(keepingSays(R.string.kept_offline))
        up.set(true)
        connection.unmetered.value = false
        composeRule.waitForIdle()
        connection.unmetered.value = true
        waitForKeeping(R.string.kept_offline)
    }

    @Test
    fun offlineASongHeardIsNamedOnceBackFromWhatWasHeard() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        microphone.play(12.0)
        recognize()
        // It waits, lit up where songs are named, with no error saying why: the offline icon does.
        waitForDescription(string(R.string.heard_waits))
        assertFalse(shown(string(R.string.error_network)))
        shazamAnswers(MATCH)
        fake.requestedUrls.clear()
        connection.online.value = true
        // Named from the sound heard then, without listening again.
        waitForText("Iris")
        assertEquals(1, shazamRequests())
        assertEquals(1, microphone.opened)
        assertFalse(described(string(R.string.heard_waits)))
    }

    @Test
    fun aSongHeardJustBeforeGoingOfflineWaitsToo() {
        val connection = FakeConnection()
        MainActivity.connectionFactory = { connection }
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        microphone.play(12.0)
        recognize()
        waitForText(string(R.string.error_network))
        connection.online.value = false
        waitForDescription(string(R.string.heard_waits))
        assertFalse(shown(string(R.string.error_network)))
        shazamAnswers(MATCH)
        connection.online.value = true
        waitForText("Iris")
        assertEquals(1, microphone.opened)
    }

    @Test
    fun aSongHeardOfflineIsForgottenOnceSomethingElseIsTyped() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        microphone.play(12.0)
        recognize()
        waitForDescription(string(R.string.heard_waits))
        composeRule.onNode(hasSetTextAction()).performTextInput("Some name")
        composeRule.waitForIdle()
        assertFalse(described(string(R.string.heard_waits)))
        shazamAnswers(MATCH)
        fake.requestedUrls.clear()
        connection.online.value = true
        composeRule.waitForIdle()
        assertFalse(controllerModel().uiState.isLoading)
        assertEquals(0, shazamRequests())
    }

    @Test
    fun aSongHeardOfflineIsForgottenOnceListeningAgainIsCancelled() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        microphone.play(12.0)
        recognize()
        waitForDescription(string(R.string.heard_waits))
        // The mic, lit while it waits, listens again.
        click(string(R.string.heard_waits))
        waitForText(string(R.string.listening_text))
        click(string(R.string.cancel_button))
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.listening_text)) }
        assertFalse(described(string(R.string.heard_waits)))
        shazamAnswers(MATCH)
        fake.requestedUrls.clear()
        connection.online.value = true
        composeRule.waitForIdle()
        assertFalse(controllerModel().uiState.isLoading)
        assertEquals(0, shazamRequests())
    }

    @Test
    fun aSongHeardOfflineShazamDoesntKnowSaysSoOnceBack() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        fake.handler = { throw IOException("offline") }
        allowMicrophone()
        launch()
        microphone.play(12.0)
        recognize()
        waitForDescription(string(R.string.heard_waits))
        // Shazam's answer is held, to see it's being asked.
        val answer = java.util.concurrent.CountDownLatch(1)
        fake.handler = { request -> answer.await(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS); FakeSpotify.html(request, NO_MATCH) }
        connection.online.value = true
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.isLoading }
        answer.countDown()
        waitForText(string(R.string.error_no_match))
        assertFalse(controllerModel().uiState.isLoading)
        assertFalse(described(string(R.string.heard_waits)))
    }

    @Test
    fun cancelStopsListening() {
        allowMicrophone()
        launch()
        recognize()
        waitForText(string(R.string.listening_text))
        click(string(R.string.cancel_button))
        waitUntil(TIMEOUT_MS) { microphone.closed }
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.listening_text)) }
        assertEquals(0, shazamRequests())
        assertTrue(composeRule.onAllNodes(hasText(string(R.string.error_no_match))).fetchSemanticsNodes().isEmpty())
        // Back stops it too.
        recognize()
        waitForText(string(R.string.listening_text))
        waitUntil(TIMEOUT_MS) { microphone.opened == 2 }
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        waitUntil(TIMEOUT_MS) { microphone.closed }
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.listening_text)) }
    }

    @Test
    fun leavingCrosstuneStopsListeningButTurningThePhoneDoesnt() {
        allowMicrophone()
        launch()
        recognize()
        waitForText(string(R.string.listening_text))
        // A rotation recreates the screen, still listening.
        controller = checkNotNull(controller) { "Expected controller to be non-null" }.recreate()
        composeRule.waitForIdle()
        assertTrue(shown(string(R.string.listening_text)))
        assertTrue(!microphone.closed)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        waitUntil(TIMEOUT_MS) { microphone.closed }
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        assertTrue(!shown(string(R.string.listening_text)))
    }

    @Test
    fun itAsksForTheMicrophoneFirstAndOffersSettingsWithoutIt() {
        val activity = launch()
        recognize()
        val asked = shadowOf(activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())
        assertEquals(0, microphone.opened)
        activity.answer(asked, PackageManager.PERMISSION_DENIED)
        composeRule.waitForIdle()
        waitForText(string(R.string.error_microphone))
        // No Try again: Android won't ask again, so the way is in its settings.
        assertTrue(!described(string(R.string.retry_button)))
        click(string(R.string.open_settings_button))
        val settings = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
        assertEquals("package:${app.packageName}", settings.dataString)

        // Tapped again later, Android won't ask, so the steps to its page show instead.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        val next = launch()
        recognize()
        waitForText(string(R.string.fix_mic_title))
        assertNull(shadowOf(next).lastRequestedPermission)

        // Allowed there, the steps go, and it listens right away.
        allowMicrophone()
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.fix_mic_title)) }
        recognize()
        waitForText(string(R.string.listening_text))
        waitUntil(TIMEOUT_MS) { microphone.opened == 1 }
    }

    @Test
    fun theMicrophoneAskedForToListenAlongIsForThatThoughTheScreenTurns() {
        val hearing = FakeHearing()
        demoWords(hearing)
        click(string(R.string.lyrics_stop_listening))
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        click(string(R.string.lyrics_listen_along))
        val asked = shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())
        // Turned while Android asks, then allowed: it listens along, rather than for a new song.
        checkNotNull(controller) { "Expected controller to be non-null" }.recreate()
        allowMicrophone()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().answer(asked, PackageManager.PERMISSION_GRANTED)
        hearing.song("Demo", 3.0)
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_stop_listening)) }
        assertFalse(controllerModel().uiState.listening)
    }

    @Test
    fun theFloatingWordsMicrophoneAsksForItBackInCrosstune() {
        val hearing = FakeHearing()
        floatOverApps(hearing)
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).performClick()
        composeRule.waitForIdle()
        click(string(R.string.lyrics_stop_listening))
        // Taken back meanwhile, the microphone is asked for in Crosstune, which comes to the front.
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        click(string(R.string.lyrics_listen_along))
        assertEquals(MainActivity::class.java.name, checkNotNull(shadowOf(app).nextStartedActivity.component) { "Expected shadowOf(app).nextStartedActivity.component to be non-null" }.className)
        val before = hearing.listens
        checkNotNull(controller) { "Expected controller to be non-null" }.restart()
        val asked = shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())
        allowMicrophone()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().answer(asked, PackageManager.PERMISSION_GRANTED)
        waitUntil(TIMEOUT_MS) { hearing.listens > before }
        // Asked once: back again, it isn't asked again.
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        checkNotNull(controller) { "Expected controller to be non-null" }.restart()
        assertEquals(asked, shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).lastRequestedPermission)
    }

    @Test
    fun whenShazamIsBusyAnotherAppListensInstead() {
        fun install(component: ComponentName, filter: IntentFilter) {
            val pm = shadowOf(app.packageManager)
            pm.addActivityIfNotPresent(component)
            pm.addIntentFilterForActivity(component, filter)
        }
        fun listenFilter(action: String) = IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT) }
        fun recognizeBusy(again: Boolean = false) {
            microphone.play(3.0)
            if (again) composeRule.onNodeWithContentDescription(string(R.string.retry_button)).performClick() else recognize()
            waitForText(string(R.string.error_recognition_unavailable))
        }
        shazamAnswers("", code = 429)
        allowMicrophone()
        launch()
        // With no other app, it's only said.
        recognizeBusy()
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(described(string(R.string.retry_button)))

        // Shazam's app opens straight away, even without its listening shortcut.
        shadowOf(app.packageManager).installPackage(installedApp(SongRecognizers.SHAZAM, "Shazam"))
        install(ComponentName(SongRecognizers.SHAZAM, "Main"), IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        shadowOf(app.packageManager).installPackage(installedApp(SongRecognizers.GOOGLE, "Google"))
        install(ComponentName(SongRecognizers.GOOGLE, "MusicSearch"), listenFilter(SongRecognizers.GOOGLE_SONG_SEARCH))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        recognizeBusy(again = true)
        assertEquals(Intent.ACTION_MAIN, shadowOf(app).nextStartedActivity.action)
        assertNull(shadowOf(app).nextStartedActivity)

        // With it, Shazam listens right away.
        install(ComponentName(SongRecognizers.SHAZAM, "Tagging"), listenFilter(SongRecognizers.SHAZAM_LISTEN))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        recognizeBusy(again = true)
        assertEquals(SongRecognizers.SHAZAM_LISTEN, shadowOf(app).nextStartedActivity.action)
        // Back from it, the others are still offered. Not Crosstune: it's what just failed.
        assertTrue(!shown(string(R.string.open_app_button, string(R.string.app_name))))
        click(string(R.string.open_app_button, "Google"))
        assertEquals(SongRecognizers.GOOGLE_SONG_SEARCH, shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun theWidgetsButtonListensButOtherAppsCant() {
        allowMicrophone()
        launch(Intent(MainActivity.ACTION_LISTEN).setClassName(app, MainActivity.LISTEN_ALIAS))
        waitForText(string(R.string.listening_text))
        waitUntil(TIMEOUT_MS) { microphone.opened == 1 }
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()

        // MainActivity itself is exported; asked directly, it doesn't listen.
        microphone = FakeMicrophone()
        launch(Intent(MainActivity.ACTION_LISTEN).setClass(app, MainActivity::class.java))
        assertTrue(!shown(string(R.string.listening_text)))
        assertEquals(0, microphone.opened)
    }

    /** Hears whatever a test says, one song or silence per listen, and counts the listens. */
    private class FakeHearing : SongHearing {
        val next = Channel<Heard>(Channel.UNLIMITED)
        val active = AtomicInteger()
        val listenStartedAt = CopyOnWriteArrayList<Long>()

        @Volatile
        var listens = 0

        override suspend fun listen(): Heard {
            listenStartedAt += SystemClock.elapsedRealtime()
            listens++
            active.incrementAndGet()
            try {
                return next.receive()
            } finally {
                active.decrementAndGet()
            }
        }

        /** [title] by [artist], heard [seconds] into it, just now, in the recording Shazam calls [matchId], [lengthMs] long. */
        fun song(title: String, seconds: Double, matchId: String? = null, artist: String = "Band", lengthMs: Long? = null, speed: Float = 1f) =
            next.trySend(Heard.Song(MusicMetadata(title, artist, lengthMs = lengthMs), null, (seconds * 1000).toLong(), SystemClock.elapsedRealtime(), matchId, speed = speed))
    }

    /**
     * Listening along with [hearing] for ears; LRCLIB has "<title> one" at the start of each song,
     * "<title> two" from 10 seconds in, and "<title> three" from 40.
     */
    private fun listeningAlong(hearing: FakeHearing) {
        MainActivity.listenAlongPauseMs = 0
        MainActivity.quietPauseMs = 0
        MainActivity.hearingFactory = { hearing }
        timedWordsOfAnySong()
    }

    /** Every song's words are timed: "<title> one" from the start, "two" at 10 seconds and "three" at 40. */
    private fun timedWordsOfAnySong() {
        fake.handler = { request ->
            val title = request.url.queryParameter("track_name")
            FakeSpotify.html(request, """[{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:00.00] $title one\n[00:10.00] $title two\n[00:40.00] $title three"}]""")
        }
    }

    /** [title] by Band in Recent, found by its name. */
    private fun inRecent(title: String) {
        val url = "https://www.google.com/search?q=${title.replace(" ", "%20")}%20by%20Band"
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), MusicMetadata(title, "Band")))
    }

    /** A music app on the phone playing [song], 2 seconds in, that can go on to the next song and back. */
    private fun appPlaying(song: String? = "Demo", skips: Boolean = true) = FakePlayback().apply {
        access = true
        if (song != null) {
            onThePhone = Heard.Song(MusicMetadata(song, "Band"), null, 2_000, SystemClock.elapsedRealtime())
            playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "Music", canSeek = true, canSkipNext = skips, canSkipPrevious = skips)
        }
    }.also { phone -> MainActivity.playbackFactory = { phone } }

    /** The app moves on to [song], which it plays from the start. */
    private fun FakePlayback.goesOnTo(song: String) {
        composeRule.settle(controller?.get())
        playing.value = null
        onThePhone = Heard.Song(MusicMetadata(song, "Band"), null, 0, SystemClock.elapsedRealtime())
    }

    /** Opens the words of [title] from Recent, as from its card, below the song playing when one is. */
    private fun openWordsFromRecent(title: String) {
        composeRule.onAllNodes(hasText(title) and hasClickAction()).onLast().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_button)) or hasText(string(R.string.lyrics_button))).onLast().performClick()
        waitForText("$title one")
    }

    @Test
    fun wordsOfASongPlayingGoOnToTheNextSongTheAppPlays() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        phone.goesOnTo("Other")
        waitForText("Other one")
        assertFalse(shown("Demo one"))
        // Named by the app, nothing was listened to, and it joins Recent.
        assertEquals(0, microphone.opened)
        assertEquals("Other", HistoryStore(prefs()).load().first().metadata.title)
    }

    @Test
    fun wordsOfASongPickedWhileAnotherPlaysStayUntilItPlays() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying(song = null)
        phone.onThePhone = Heard.Song(MusicMetadata("Other", "Band"), null, 2_000, SystemClock.elapsedRealtime())
        launch()
        openWordsFromRecent("Demo")
        // Another song comes on: the words picked stay.
        composeRule.runOnIdle { phone.onThePhone = Heard.Song(MusicMetadata("Third", "Band"), null, 0, SystemClock.elapsedRealtime()) }
        Thread.sleep(300)
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        assertFalse(shown("Other one") || shown("Third one"))
        // Once the song picked plays, the next one takes over.
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "Music", canSeek = true) }
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        phone.goesOnTo("Fourth")
        waitForText("Fourth one")
    }

    @Test
    fun theSongAnAppPlaysByAnotherNameKeepsItsWords() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        // The app says it still plays the song shown, while what plays goes by another name.
        composeRule.runOnIdle { phone.onThePhone = Heard.Song(MusicMetadata("Demo (Remix)", "Band"), null, 3_000, SystemClock.elapsedRealtime()) }
        Thread.sleep(300)
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        assertFalse(shown("Demo (Remix) one"))
        // Paused there, it's still the song shown.
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(3_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true) }
        Thread.sleep(300)
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        assertFalse(shown("Demo (Remix) one"))
    }

    @Test
    fun wordsAskedForFromTheSearchBarGoOnToTheNextSongTheAppPlays() {
        timedWordsOfAnySong()
        val phone = appPlaying("Demo")
        allowMicrophone()
        launch()
        click(string(R.string.tile_lyrics_label))
        waitForText("Demo one")
        phone.goesOnTo("Other")
        waitForText("Other one")
        assertEquals(0, microphone.opened)
    }

    @Test
    fun outOfSightTheWordsStayAndCatchUpOnceBack() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        phone.goesOnTo("Other")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Demo", controllerModel().uiState.lyricsFor?.title)
        assertFalse(fake.requestedUrls.any { "Other" in it })
        checkNotNull(controller) { "Expected controller to be non-null" }.restart().resume()
        waitForText("Other one")
    }

    @Test
    fun swipingTheSongHasTheAppGoOnToTheNextSongOrBack() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        val song = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        // Held still, the song swiped away stays out while it waits for the next one.
        composeRule.mainClock.autoAdvance = false
        song.performTouchInput { swipeLeft() }
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(listOf(true), phone.skips)
        // Swiped a little way meanwhile, it's that little way that counts, not where it was: it stays.
        song.performTouchInput { swipe(center, center + Offset(width * 0.1f, 0f)) }
        composeRule.mainClock.advanceTimeBy(500)
        assertEquals(listOf(true), phone.skips)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        song.performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(listOf(true, false), phone.skips)
        // Taken away halfway, e.g. by the phone's own gesture, it springs back and skips nothing.
        song.performTouchInput {
            down(center)
            moveBy(Offset(-width * 0.4f, 0f))
            moveBy(Offset(-width * 0.2f, 0f))
            cancel()
        }
        composeRule.waitForIdle()
        assertEquals(listOf(true, false), phone.skips)
        // A screen reader offers both.
        fun action(label: Int) = composeRule.runOnIdle {
            song.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == string(label) }.action()
        }
        action(R.string.lyrics_next_song)
        action(R.string.lyrics_previous_song)
        assertEquals(listOf(true, false, true, false), phone.skips)
        // The app goes on to the song skipped to, and its words show.
        phone.goesOnTo("Other")
        waitForText("Other one")
    }

    @Test
    fun swipingTheSongOfAnAppThatCantSkipDoesNothing() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo", skips = false)
        launch()
        openWordsFromRecent("Demo")
        val song = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        song.performTouchInput { swipeLeft() }
        song.performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertTrue(phone.skips.isEmpty())
        assertFalse(SemanticsActions.CustomActions in song.fetchSemanticsNode().config)
        assertTrue(shown("Demo one"))
    }

    @Test
    fun aTapOnTheSongGoesDownToItsPlayerOverItsCard() {
        val hearing = FakeHearing()
        demoWords(hearing)
        // The words go on to the next song heard, while the card is still the first one's.
        hearing.song("Other", 3.0)
        waitUntil(TIMEOUT_MS) { lit("Other one") }
        // Opened on their own, a tap on their song opens a player on it, over that song's card.
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).performClick()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasTestTag(PLAYER_COVER_TAG)).fetchSemanticsNodes().isNotEmpty() }
        assertNull(controllerModel().uiState.lyricsFor)
        assertEquals("Other", controllerModel().uiState.player?.song?.title)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.result?.title == "Other" }
        // Opened from that player, a tap goes back down to it, as it was.
        val player = controllerModel().uiState.player
        val lyrics = string(R.string.lyrics_button)
        composeRule.onAllNodes(hasContentDescription(lyrics) or SemanticsMatcher("opens the words") {
            SemanticsActions.OnClick in it.config && it.config[SemanticsActions.OnClick].label == lyrics
        }).onLast().performClick()
        waitForText("Other one")
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor == null }
        assertSame(player, controllerModel().uiState.player)
    }

    @Test
    fun aTapOnWordsAskedForFromTheSearchBarOpensAPlayerInTheAppPlayingThem() {
        timedWordsOfAnySong()
        val phone = appPlaying("Demo")
        phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(appPackage = "com.example.music")
        allowMicrophone()
        launch()
        click(string(R.string.tile_lyrics_label))
        waitForText("Demo one")
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).performClick()
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor == null }
        assertEquals("com.example.music", controllerModel().uiState.player?.app)
        assertEquals("Demo", controllerModel().uiState.result?.title)
    }

    @Test
    fun wordsHeardWithTheMicrophoneCantBeSwipedToAnotherSong() {
        val hearing = FakeHearing()
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        demoWords(hearing)
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertTrue(phone.skips.isEmpty())
        assertTrue(lit("Demo one"))
    }

    private fun described(label: String) = composeRule.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()

    private fun lit(line: String) = composeRule.onAllNodes(hasText(line) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        .fetchSemanticsNodes().isNotEmpty()

    /** Recognizes Demo 2 seconds in, and opens its words, which keep listening along. */
    private fun demoWords(hearing: FakeHearing) {
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") && described(string(R.string.lyrics_stop_listening)) }
    }

    @Test
    fun hearingNothingRestsTheMicrophoneUntilTheAppPlayingTheSongPlaysAgain() {
        val hearing = FakeHearing()
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        listeningAlong(hearing)
        MainActivity.quietPauseMs = 60_000
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") && hearing.listens == 2 }

        // Nothing heard, the music has stopped: the microphone rests rather than listening on and on.
        hearing.next.trySend(Heard.Nothing)
        Thread.sleep(300)
        composeRule.waitForIdle()
        assertEquals(2, hearing.listens)
        // The app playing it plays again, so it listens again straight away.
        phone.playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true)
        composeRule.waitForIdle()
        assertEquals(2, hearing.listens)
        phone.playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
    }

    @Test
    fun aHearingUpToTwoSecondsOffChangesNothingAndOneFurtherOffOnlyOnceTheNextAgrees() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        // Every hearing says where the song was at the same moment, so time passing changes none of them.
        val at = SystemClock.elapsedRealtime()
        fun heard(ms: Long) = hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, ms, at))
        fun place() = controllerModel().uiState.following?.clock?.positionAt(at)
        heard(10_000)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 && place() != null }
        val start = checkNotNull(place())
        fun hearAgain(ms: Long): Long? {
            val listens = hearing.listens
            heard(ms)
            waitUntil(TIMEOUT_MS) { hearing.listens == listens + 1 }
            composeRule.waitForIdle()
            return place()
        }
        // Two seconds off, twice, is still where the words are.
        assertEquals(start, hearAgain(12_000))
        assertEquals(start, hearAgain(12_000))
        // Five seconds off is believed once a second hearing agrees, two seconds from it.
        assertEquals(start, hearAgain(15_000))
        assertEquals(start + 7_000, hearAgain(17_000))
    }

    @Test
    fun hearingNothingAgainRestsTheMicrophoneTwiceAsLongEachTime() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        MainActivity.quietPauseMs = 1_000
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") && hearing.listens == 2 }
        val main = shadowOf(android.os.Looper.getMainLooper())
        listOf(1_000L, 2_000L, 4_000L).forEachIndexed { index, rest ->
            hearing.next.trySend(Heard.Nothing)
            composeRule.waitForIdle()
            main.idleFor(java.time.Duration.ofMillis(rest - 100))
            assertEquals(2 + index, hearing.listens)
            main.idleFor(java.time.Duration.ofMillis(100))
            waitUntil(TIMEOUT_MS) { hearing.listens == 3 + index }
        }
    }

    @Test
    fun listeningAlongASongHeardOfflineOrShazamBusyIsListenedForAgainAfterALongerPause() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        MainActivity.listenAlongPauseMs = 1_000
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") }
        val main = shadowOf(android.os.Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofSeconds(1))
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }

        // Heard offline, it isn't sent later, as it'd be no use then: twice the pause after a song heard.
        hearing.next.trySend(Heard.Unsent { error("Never sent") })
        composeRule.waitForIdle()
        main.idleFor(java.time.Duration.ofMillis(1_900))
        assertEquals(2, hearing.listens)
        main.idleFor(java.time.Duration.ofMillis(200))
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        // Shazam busy, the same.
        hearing.next.trySend(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE))
        composeRule.waitForIdle()
        main.idleFor(java.time.Duration.ofMillis(1_900))
        assertEquals(3, hearing.listens)
        main.idleFor(java.time.Duration.ofMillis(200))
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
    }

    @Test
    fun theMicrophoneTakenAwayWhileListeningAlongIsSaidOnTheWords() {
        val hearing = FakeHearing()
        demoWords(hearing)
        hearing.next.trySend(Heard.Failed(AppError.MICROPHONE))
        waitForText(string(AppError.MICROPHONE.messageRes))
        // Still on the words, with a way to allow it.
        assertTrue(lit("Demo one"))
        click(string(R.string.open_settings_button))
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun anotherSongHeardEarlyOnTakesOverThoughItsWhereTheSongShownIs() {
        val hearing = FakeHearing()
        demoWords(hearing)
        // A few seconds in, it may as well be the next song, skipped to.
        hearing.song("Other", 3.0)
        waitUntil(TIMEOUT_MS) { lit("Other one") }
    }

    @Test
    fun anotherReleaseOfTheSongHeardWhereItIsKeepsItsWordsButTheNextSongTakesOver() {
        val hearing = FakeHearing()
        demoWords(hearing)
        // Heard twice further on, as a skip is, it's 41 seconds in.
        hearing.song("Demo", 41.0)
        hearing.song("Demo", 41.0)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }
        val asked = fake.requestedUrls.size
        // Well into it, Shazam names it otherwise, a moment on from where it is: the same recording.
        hearing.song("Demo (Live at Home)", 42.0)
        hearing.song("Demo (Live at Home)", 43.0)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 4 }
        composeRule.waitForIdle()
        assertTrue(lit("Demo three"))
        assertTrue(fake.requestedUrls.drop(asked).none { "Live" in java.net.URLDecoder.decode(it, "UTF-8") })
        assertEquals("Demo", HistoryStore(prefs()).load().first().metadata.title)
        // The next song, from its start, takes over.
        hearing.song("Other", 1.0)
        waitUntil(TIMEOUT_MS) { lit("Other one") }
    }

    @Test
    fun anotherReleaseNamedInWideBracketsOrAfterALongDashKeepsItsWordsToo() {
        // Issue #1575: Shazam may write the release's tag in full-width brackets, 【】 or after an em dash.
        val hearing = FakeHearing()
        demoWords(hearing)
        hearing.song("Demo", 41.0)
        hearing.song("Demo", 41.0)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }
        val asked = fake.requestedUrls.size
        listOf("Demo（Live at Home）", "Demo【Live at Home】", "Demo〔Live at Home〕", "Demo — Live at Home", "Demo—Live at Home").forEachIndexed { at, release ->
            hearing.song(release, 42.0 + at)
        }
        // Two listens for the song, then one each: the next listen is asked once the last is taken.
        waitUntil(TIMEOUT_MS) { hearing.listens >= 9 }
        composeRule.waitForIdle()
        assertTrue(lit("Demo three"))
        assertTrue(fake.requestedUrls.drop(asked).none { "Live" in java.net.URLDecoder.decode(it, "UTF-8") })
        assertEquals("Demo", HistoryStore(prefs()).load().first().metadata.title)
        // A name quoted in 「」 is another song, not a release of it.
        hearing.song("Demo「Live at Home」", 48.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "Demo「Live at Home」" }
    }

    @Test
    fun anotherSongHeardNearWhereTheSongShownIsTakesOverAsItsNoReleaseOfIt() {
        // As on a phone: a song in the room was named, then the one the phone plays was heard again and
        // again, well into it and 6 seconds from where the one shown had got to.
        val hearing = FakeHearing()
        demoWords(hearing)
        hearing.song("Demo", 41.0)
        hearing.song("Demo", 41.0)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }
        hearing.song("Other", 35.0)
        waitUntil(TIMEOUT_MS) { lit("Other two") }
        assertEquals("Other", HistoryStore(prefs()).load().first().metadata.title)
        // Nor is one of the same name by someone else.
        hearing.song("Other", 36.0, artist = "Someone Else")
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.artist == "Someone Else" }
    }

    /**
     * Recognizes [title] by [artist], [lengthMs] long, 2 seconds in, opens its words, which keep listening along, and
     * hears it again [seconds] into it, twice, as a skip is believed. LRCLIB has "<title> one" from the start of each
     * song, "two" from 10 seconds in, "three" from 40 and "four" from 300, timed for a recording [wordsSeconds] long, when
     * that's given. Shazam calls the recording it hears [matchId]. Every name here is made up.
     */
    private fun versionsWords(
        hearing: FakeHearing,
        seconds: Double,
        title: String = LANTERNS,
        artist: String = "Band",
        lengthMs: Long? = LANTERNS_MS,
        matchId: String? = null,
        wordsSeconds: Int? = null
    ) {
        listeningAlong(hearing)
        val duration = wordsSeconds?.let { "\"duration\":$it," }.orEmpty()
        fake.handler = { request ->
            val name = request.url.queryParameter("track_name")
            val by = request.url.queryParameter("artist_name")
            FakeSpotify.html(request, """[{"trackName":"$name","artistName":"$by",$duration"syncedLyrics":"[00:00.00] $name one\n[00:10.00] $name two\n[00:40.00] $name three\n[05:00.00] $name four"}]""")
        }
        allowMicrophone()
        launch()
        hearing.song(title, 2.0, matchId, artist = artist, lengthMs = lengthMs)
        recognize()
        waitForText(title)
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("$title one") && described(string(R.string.lyrics_stop_listening)) }
        hearing.song(title, seconds, matchId, artist = artist, lengthMs = lengthMs)
        hearing.song(title, seconds, matchId, artist = artist, lengthMs = lengthMs)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 4 }
    }

    /** Whether the words shown are still [title]'s, and none were looked for since [asked] of LRCLIB's requests. */
    private fun keptWordsOf(title: String, asked: Int): Boolean {
        composeRule.waitForIdle()
        return controllerModel().uiState.lyricsFor?.title == title && fake.requestedUrls.size == asked
    }

    /** Hears [title] by [artist] [seconds] into it, and waits till it's taken in, as listen [listens] starts after it. */
    private fun FakeHearing.heard(title: String, seconds: Double, listens: Int, artist: String = "Band", lengthMs: Long? = 336_000, matchId: String? = null) {
        song(title, seconds, matchId, artist = artist, lengthMs = lengthMs)
        waitUntil(TIMEOUT_MS) { this.listens >= listens }
    }

    /** Where the words follow the song now, in it. */
    private fun followedAt(): Long =
        checkNotNull(controllerModel().uiState.following) { "Expected the words to follow the song" }.clock.positionAt(SystemClock.elapsedRealtime())

    /** Moves the clock on till the words followed are [ms] into the song, once what's left to do, which moves it too, is done. */
    private fun followTo(ms: Long) {
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms - followedAt()))
    }

    @Test
    fun anotherVersionOfTheSongShownHeardWhileItStillPlaysLeavesItsWordsAndWhatsOpen() {
        // As on the crosstune-phone emulator (Issue #1525): named right, then, 36 seconds in, Shazam named a remix with
        // another credit, so the words loaded again and the open Study menu closed.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS two") }
        click(string(R.string.lyrics_study))
        waitForText(string(R.string.practice_song))
        // The song itself, heard where it is by a match with no length: the length it had still holds.
        hearing.heard(LANTERNS, 37.0, listens = 5, lengthMs = null)
        val asked = fake.requestedUrls.size
        // A remix by the band, heard far from where the song shown is: not the same recording, but the same song, still
        // playing.
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        // The same remix with another credit that has the band in it.
        hearing.heard("$LANTERNS (Night Remix)", 50.0, listens = 7, artist = "Band & DJ Moth")
        assertTrue(keptWordsOf(LANTERNS, asked))
        // A live take its app names as a recording of its own: the song shown, heard, has none to tell it apart from.
        val live = MusicMetadata("$LANTERNS (Live)", "Band", lengthMs = 220_000, recordingId = RecordingKey.playing("music", null, 220_000))
        hearing.next.trySend(Heard.Song(live, null, 60_000, SystemClock.elapsedRealtime()))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 8 }
        assertTrue(keptWordsOf(LANTERNS, asked))
        // A versus credit can name the band second, without an ampersand.
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 9, artist = "DJ Moth vs. Band")
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue(lit("$LANTERNS two"))
        assertTrue("The Study menu closed", shown(string(R.string.practice_song)))
        assertEquals(LANTERNS, HistoryStore(prefs()).load().first().metadata.title)
    }

    // The new title shows while its words are still loading. Following starts once they arrive.
    private fun waitForHeardVersion(title: String) = waitUntil(TIMEOUT_MS) {
        val shown = controllerModel().uiState
        shown.lyricsFor?.title == title && shown.following != null
    }

    @Test
    fun aRemixerAloneDoesNotCloseStudyButTwoHearingsFollowingTheRemixDoChangeTheWords() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        click(string(R.string.lyrics_study))
        waitForText(string(R.string.practice_song))
        val asked = fake.requestedUrls.size
        val remix = "$LANTERNS (Night Remix)"
        hearing.heard(remix, 81.0, listens = 5, artist = "DJ Moth")
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue(followedAt() < 50_000)
        waitForText(string(R.string.practice_song))
        // The correction breaks the streak. When playback really changes, two places that agree are enough.
        hearing.heard(LANTERNS, 37.0, listens = 6, lengthMs = LANTERNS_MS)
        hearing.heard(remix, 6.0, listens = 7, artist = "DJ Moth")
        assertTrue(keptWordsOf(LANTERNS, asked))
        followTo(43_000)
        hearing.song(remix, 12.0, artist = "DJ Moth", lengthMs = 336_000)
        waitForHeardVersion(remix)
        assertEquals("DJ Moth", controllerModel().uiState.lyricsFor?.artist)
        assertTrue("The remix is ${followedAt()} ms in", followedAt() in 12_000..19_999)
    }

    @Test
    fun aRemixHeardWithoutAPlaceOrNearTheStartDoesNotConfirmASwitch() {
        val hearing = FakeHearing()
        versionsWords(hearing, 8.0)
        val asked = fake.requestedUrls.size
        val remix = "$LANTERNS (Night Remix)"
        hearing.next.trySend(Heard.Song(MusicMetadata(remix, "Band", lengthMs = 336_000), null))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        assertTrue(keptWordsOf(LANTERNS, asked))
        // Even two matching positions near the start can belong to the release already playing.
        hearing.heard(remix, 15.0, listens = 6)
        hearing.heard(remix, 15.0, listens = 7)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue("The original is ${followedAt()} ms in", followedAt() < 15_000)
    }

    @Test
    fun aRemixTenSecondsAwayDoesNotCountAsTheFirstOfTwoFarHearings() {
        val hearing = FakeHearing()
        // After 30 seconds the same place on two releases already identifies the recording.
        versionsWords(hearing, 20.0)
        val asked = fake.requestedUrls.size
        val remix = MusicMetadata("$LANTERNS (Night Remix)", "Band", lengthMs = 336_000)
        fun hearBehind(gapMs: Long) {
            val at = SystemClock.elapsedRealtime()
            val shown = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
            hearing.next.trySend(Heard.Song(remix, null, shown - gapMs, at))
        }

        hearBehind(10_000)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        hearBehind(10_001)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        assertTrue(keptWordsOf(LANTERNS, asked))
        hearBehind(10_001)
        waitForHeardVersion(remix.title)
    }

    @Test
    fun aRemixAfterADashByTheSameBandStillNeedsTwoHearingsAndThenChangesTheWords() = confirmRemix("Night Remix")

    @Test
    fun aRemixAfterADashCanNameTheRecordSizeWithoutBeingAnotherPart() = confirmRemix("12 Inch Remix")

    private fun confirmRemix(cut: String) {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val asked = fake.requestedUrls.size
        val remix = "$LANTERNS - $cut"
        hearing.heard(remix, 6.0, listens = 5, lengthMs = 336_000)
        assertTrue(keptWordsOf(LANTERNS, asked))
        followTo(42_000)
        hearing.song(remix, 12.0, lengthMs = 336_000)
        waitForHeardVersion(remix)
        assertTrue("The remix is ${followedAt()} ms in", followedAt() in 12_000..19_999)
    }

    @Test
    fun theSameLiveTakeHasToBeHeardInARowAtPlacesThatAgreeToChangeTheWords() {
        val hearing = FakeHearing()
        versionsWords(hearing, 120.0)
        val asked = fake.requestedUrls.size
        val live = "$LANTERNS (Live)"
        hearing.heard(live, 81.0, listens = 5)
        hearing.heard(live, 6.0, listens = 6)
        hearing.next.trySend(Heard.Nothing)
        hearing.heard(live, 6.0, listens = 8)
        hearing.next.trySend(Heard.Song(MusicMetadata(live, "Band", lengthMs = 336_000), null))
        hearing.heard(live, 6.0, listens = 10)
        hearing.song(live, 6.0, "hall", lengthMs = 336_000)
        hearing.song(live, 6.0, "park", lengthMs = 336_000)
        hearing.song(live, 6.0, "park", lengthMs = 302_000)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 13 }
        assertTrue(keptWordsOf(LANTERNS, asked))
        hearing.song(live, 6.0, "park", lengthMs = 302_000)
        waitForHeardVersion(live)
        assertTrue(followedAt() in 6_000..15_000)
    }

    @Test
    fun twoMatchesThatAddOnlyAGuestOnALongerTakeLeaveTheWordsAndTheirPlaceAlone() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val asked = fake.requestedUrls.size
        val guest = "$LANTERNS (feat. DJ Moth)"
        hearing.heard(guest, 81.0, listens = 5)
        hearing.heard(guest, 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue("The original is ${followedAt()} ms in", followedAt() < 50_000)
        hearing.song(guest, 81.0, lengthMs = 336_000)
        waitForHeardVersion(guest)
        assertTrue(followedAt() >= 81_000)
    }

    @Test
    fun addingAGuestWithNoLengthDoesNotProveAChangeOfRecording() = guestWithoutBothLengths(LANTERNS_MS, null)

    @Test
    fun addingAGuestToASongOfUnknownLengthDoesNotProveAChangeOfRecording() = guestWithoutBothLengths(null, 336_000)

    private fun guestWithoutBothLengths(first: Long?, next: Long?) {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, lengthMs = first)
        val guest = "$LANTERNS (feat. DJ Moth)"
        hearing.heard(guest, 81.0, listens = 5, lengthMs = next)
        hearing.heard(guest, 81.0, listens = 6, lengthMs = next)
        assertEquals(LANTERNS, controllerModel().uiState.lyricsFor?.title)
        assertTrue("The seek put the song at ${followedAt()} ms", followedAt() >= 81_000)
    }

    @Test
    fun aLongerTakeWithTheSameNameInDifferentCaseCanStillPlaceASeek() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.heard(LANTERNS.lowercase(), 81.0, listens = 5)
        hearing.heard(LANTERNS.lowercase(), 81.0, listens = 6)
        assertEquals(LANTERNS, controllerModel().uiState.lyricsFor?.title)
        assertTrue("The seek put the song at ${followedAt()} ms", followedAt() >= 81_000)
    }

    @Test
    fun aGuestNamedOnTheSameLengthRecordingStillLetsTwoHearingsFollowASeek() {
        assertTrue(positionWithGuest(LANTERNS_MS) >= 81_000)
    }

    @Test
    fun aGuestOnATakeEightSecondsLongerStillLetsTwoHearingsFollowASeek() {
        assertTrue(positionWithGuest(LANTERNS_MS + 8_000) >= 81_000)
    }

    @Test
    fun aGuestOnATakeMoreThanEightSecondsLongerDoesNotMoveTheOriginal() {
        assertTrue(positionWithGuest(LANTERNS_MS + 8_001) < 50_000)
    }

    private fun positionWithGuest(lengthMs: Long): Long {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val guest = "$LANTERNS (feat. DJ Moth)"
        hearing.heard(guest, 81.0, listens = 5, lengthMs = lengthMs)
        hearing.heard(guest, 81.0, listens = 6, lengthMs = lengthMs)
        assertEquals(LANTERNS, controllerModel().uiState.lyricsFor?.title)
        return followedAt()
    }

    @Test
    fun aGuestTakeHeardWhereTheSongShownIsStillNeedsThreeFarHearingsToTakeOver() {
        // Heard right where the song shown is, the longer take with a guest shares its start, but its length isn't the
        // song shown's: two hearings of it further on are no seek in the original.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val asked = fake.requestedUrls.size
        val guest = "$LANTERNS (feat. DJ Moth)"
        hearing.heard(guest, 40.0, listens = 5)
        hearing.heard(guest, 81.0, listens = 6)
        hearing.heard(guest, 81.0, listens = 7)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue("The original is ${followedAt()} ms in", followedAt() < 50_000)
        hearing.song(guest, 81.0, lengthMs = 336_000)
        waitForHeardVersion(guest)
        assertTrue("The guest take is ${followedAt()} ms in", followedAt() >= 81_000)
    }

    @Test
    fun aRemixerCreditedVersusTheBandDoesNotCloseStudyButTwoHearingsThatAgreeChangeTheWords() =
        twoHearingsOfAVersion("$LANTERNS (Night Remix)", "DJ Moth vs. Band")

    @Test
    fun anExtendedMixNamedByItsRemixerAloneDoesNotCloseStudyButTwoHearingsThatAgreeChangeTheWords() =
        twoHearingsOfAVersion("$LANTERNS (DJ Moth Extended Mix)", "DJ Moth")

    @Test
    fun aClubMixNamedByItsRemixerAloneNeedsTwoHearingsThatAgreeToo() = twoHearingsOfAVersion("$LANTERNS (DJ Moth Club Mix)", "DJ Moth")

    @Test
    fun aDubMixNamedByItsRemixerAloneNeedsTwoHearingsThatAgreeToo() = twoHearingsOfAVersion("$LANTERNS (DJ Moth Dub Mix)", "DJ Moth")

    @Test
    fun aVipMixNamedByItsRemixerAloneNeedsTwoHearingsThatAgreeToo() = twoHearingsOfAVersion("$LANTERNS [DJ Moth VIP Mix]", "DJ Moth")

    @Test
    fun aMixAfterADashNamedByItsRemixerAloneNeedsTwoHearingsThatAgreeToo() = twoHearingsOfAVersion("$LANTERNS - DJ Moth Mix", "DJ Moth")

    /**
     * Hears [title] by [artist] 81 seconds into it, with Study open on the song shown 36 seconds in: the words, their place
     * and Study stay. Heard there again, it takes over, where it's heard.
     */
    private fun twoHearingsOfAVersion(title: String, artist: String) {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        click(string(R.string.lyrics_study))
        waitForText(string(R.string.practice_song))
        val asked = fake.requestedUrls.size
        hearing.heard(title, 81.0, listens = 5, artist = artist)
        assertTrue("$title by $artist", keptWordsOf(LANTERNS, asked))
        assertTrue("The original is ${followedAt()} ms in", followedAt() < 50_000)
        assertTrue("The Study menu closed", shown(string(R.string.practice_song)))
        hearing.song(title, 81.0, artist = artist, lengthMs = 336_000)
        waitForHeardVersion(title)
        assertEquals(artist, controllerModel().uiState.lyricsFor?.artist)
        assertTrue("$title is ${followedAt()} ms in", followedAt() >= 81_000)
    }

    // Without the artist credited naming the mix as theirs, nothing says it's this song's: it may be a song of their own.
    @Test
    fun aMixThatNamesNoRemixerIsAnotherSongByAnotherArtist() = takesOverAtOnce("$LANTERNS (Extended Mix)", "DJ Moth")

    @Test
    fun aMixThatNamesSomeoneOtherThanItsArtistIsAnotherSongByThem() = takesOverAtOnce("$LANTERNS (DJ Moth Extended Mix)", "Someone Else")

    @Test
    fun aMixWithASymbolOnlyArtistIsAnotherSongByThem() = takesOverAtOnce("$LANTERNS (DJ Moth Extended Mix)", "..., Someone Else")

    private fun takesOverAtOnce(title: String, artist: String) {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.song(title, 81.0, artist = artist, lengthMs = 336_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.artist == artist }
        assertEquals(title, controllerModel().uiState.lyricsFor?.title)
    }

    @Test
    fun aVersionHeardTwiceDoesNotOverruleAnAppStillPlayingTheSongShown() {
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        phone.playing.value = Following(PlaybackClock(38_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_following_app, "Music")) }
        val asked = fake.requestedUrls.size
        hearing.heard("$LANTERNS (Live)", 81.0, listens = 5)
        hearing.heard("$LANTERNS (Live)", 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue(followedAt() < 50_000)
    }

    @Test
    fun anotherReleaseHeardRightWhereTheSongShownIsStillKeepsItInTime() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0)
        // Twice, 6 seconds on from where it was: the same recording on another release, so the song shown moves there.
        hearing.heard("$LANTERNS (Live at Home)", 47.0, listens = 5, lengthMs = LANTERNS_MS)
        // The second by a match with no length: the length it had still holds.
        hearing.heard("$LANTERNS (Live at Home)", 47.0, listens = 6, lengthMs = null)
        composeRule.waitForIdle()
        assertEquals(LANTERNS, controllerModel().uiState.lyricsFor?.title)
        assertTrue("The song shown is ${followedAt()} ms in", followedAt() >= 47_000)
        val asked = fake.requestedUrls.size
        hearing.heard("$LANTERNS (Night Remix)", 120.0, listens = 7)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun aShorterReleaseHeardWhereTheSongShownIsEndsItWhereThatReleaseEnds() {
        // Shazam named the album take, 310 seconds long, then the 220 second edit a station plays, right where it was: the
        // words follow the edit, so it's over once the edit is.
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 310_000)
        hearing.heard("$LANTERNS (Live at Home)", 42.0, listens = 5, lengthMs = 220_000)
        assertEquals(LANTERNS, controllerModel().uiState.lyricsFor?.title)
        followTo(221_000)
        hearing.song("$LANTERNS (Night Remix)", 1.0)
        assertEquals("$LANTERNS (Night Remix)", controllerModel().uiState.lyricsFor?.title)
    }

    @Test
    fun theSongShownHeardAgainAsAShorterTakeEndsWhereThatTakeEnds() {
        // Skipped on to 150 seconds, the same name is matched now to a take 220 seconds long: the words follow that take.
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 310_000)
        hearing.heard(LANTERNS, 150.0, listens = 5, lengthMs = 220_000)
        hearing.heard(LANTERNS, 150.0, listens = 6, lengthMs = 220_000)
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() >= 150_000)
        followTo(221_000)
        hearing.song("$LANTERNS (Night Remix)", 1.0)
        assertEquals("$LANTERNS (Night Remix)", controllerModel().uiState.lyricsFor?.title)
    }

    @Test
    fun theSongShownHeardAsAVersionOfItWhileItStillPlaysIsKeptToo() {
        // The other way round: the remix was named, and Shazam then names the original, which says no version.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, title = "$LANTERNS (Night Remix)", lengthMs = 336_000)
        val asked = fake.requestedUrls.size
        hearing.heard(LANTERNS, 81.0, listens = 5, lengthMs = LANTERNS_MS)
        assertTrue(keptWordsOf("$LANTERNS (Night Remix)", asked))
    }

    @Test
    fun anotherSongHeardWhileTheSongShownStillPlaysTakesOver() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        // One of the same name by someone else may be another song, as one in the room, even saying it's a version.
        hearing.song("$LANTERNS (Live)", 81.0, artist = "Someone Else", lengthMs = 262_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.artist == "Someone Else" }
        hearing.song(LANTERNS, 81.0, artist = "Other Act", lengthMs = 262_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.artist == "Other Act" }
        // Another song, by whoever, is the next song, skipped to.
        hearing.song("Glass Harbor", 12.0, artist = "Other Act", lengthMs = 240_000)
        waitUntil(TIMEOUT_MS) { lit("Glass Harbor two") }
    }

    @Test
    fun anotherPartOfTheSongShownTakesOver() {
        // Part 2 of a song is a song of its own, not a version of part 1.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, title = "$LANTERNS (Part 1)")
        hearing.song("$LANTERNS (Part 2)", 12.0, lengthMs = LANTERNS_MS)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS (Part 2) two") }
        hearing.song("$LANTERNS, Pt. 3", 12.0, lengthMs = LANTERNS_MS)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS, Pt. 3 two") }
    }

    @Test
    fun aVersionNamedInWideBracketsOrAfterAnEmDashWhileTheSongShownStillPlaysIsKeptToo() {
        // Issue #1575: versions named in full-width brackets, 【】, 〔〕 or after an em dash are read as versions of the song shown.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val asked = fake.requestedUrls.size
        val versions = listOf(
            "$LANTERNS（Night Remix）", "$LANTERNS【Night Remix】", "$LANTERNS〔Night Remix〕",
            "$LANTERNS — Night Remix", "$LANTERNS—Remix",
        )
        versions.forEachIndexed { at, version ->
            hearing.heard(version, 81.0 + at, listens = 5 + at, lengthMs = 336_000)
        }
        assertTrue(keptWordsOf(LANTERNS, asked))
        // A name quoted in 「」 is another song, not a version of the song shown.
        hearing.song("$LANTERNS「Night Remix」", 86.0, lengthMs = 336_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS「Night Remix」" }
    }

    @Test
    fun aVersionThatStartedOnceTheSongShownIsOverTakesOver() {
        val hearing = FakeHearing()
        versionsWords(hearing, 290.0)
        val asked = fake.requestedUrls.size
        followTo(300_000)
        val at = SystemClock.elapsedRealtime()
        // A sped-up remix, heard at twice the pace of the recording Shazam matched, 6,002 ms into that: it started 3,001
        // ms before, 296,999 ms into the song shown. That's more than 5 seconds, what a place or a length may be off by,
        // before the song shown is over, so it's the song shown still playing.
        val remix = MusicMetadata("$LANTERNS (Night Remix)", "Band", lengthMs = 336_000)
        hearing.next.trySend(Heard.Song(remix, null, 6_002, at, speed = 2f))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        assertTrue(keptWordsOf(LANTERNS, asked))
        // Heard 6,000 ms in, it started 5 seconds before the end, close enough to start once the song shown is over: the
        // next song, as a playlist may have it.
        hearing.next.trySend(Heard.Song(remix, null, 6_000, at, speed = 2f))
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS (Night Remix) one") }
    }

    @Test
    fun aVersionHeardOnceTheSongShownIsOverTakesOver() {
        // A remix heard 81 seconds in started while the song shown played, but once that's over, the remix is what plays.
        val hearing = FakeHearing()
        versionsWords(hearing, 290.0)
        val asked = fake.requestedUrls.size
        followTo(LANTERNS_MS - 1_000)
        hearing.song("$LANTERNS (Night Remix)", 81.0, lengthMs = 336_000)
        assertTrue(keptWordsOf(LANTERNS, asked))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        // At its very end, the clock moved on to the millisecond, and the remix taken in at once, as the test runs
        // listening on Dispatchers.Unconfined, before a frame moves the clock on.
        followTo(LANTERNS_MS)
        assertEquals(LANTERNS_MS, followedAt())
        hearing.song("$LANTERNS (Night Remix)", 81.0, lengthMs = 336_000)
        assertEquals("$LANTERNS (Night Remix)", controllerModel().uiState.lyricsFor?.title)
    }

    @Test
    fun oneFarHearingNearTheEndDoesntEndTheSongForAVersionThatStartedBeforeThat() {
        // Heard 36 seconds in, then once at 295 of its 302, not believed yet. 10 seconds on, a remix is heard 81 seconds
        // into it: it started well before the song would be over even by that far hearing, so it's the song shown.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.heard(LANTERNS, 295.0, listens = 5, lengthMs = LANTERNS_MS)
        val asked = fake.requestedUrls.size
        val heardAt = followedAt()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        // The version leaves the place it's heard at alone: one far hearing of the song is still only believed once a
        // second agrees.
        hearing.heard(LANTERNS, 150.0, listens = 7, lengthMs = LANTERNS_MS)
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() < heardAt + 15_000)
    }

    @Test
    fun aFarHearingBackNearTheStartKeepsTheSongShownGoingPastWhereItWasThought() {
        // Heard 280 seconds in, then sought back: heard once at 30, not believed yet. 25 seconds on, where the song shown
        // was would be past its end, but a remix heard 55 seconds in started while it still played.
        val hearing = FakeHearing()
        versionsWords(hearing, 280.0)
        hearing.heard(LANTERNS, 30.0, listens = 5, lengthMs = LANTERNS_MS)
        val asked = fake.requestedUrls.size
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(25))
        hearing.heard("$LANTERNS (Night Remix)", 55.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun aLongerReleaseHeardWhereTheSongShownIsDoesntKeepTheNextSongOut() {
        // Named as a 200 second edit 41 seconds in, then, a moment on, by the same name as a 400 second release: either may
        // be what plays. A remix from its start once the edit would be over is the next song.
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000)
        hearing.heard(LANTERNS, 42.0, listens = 5, lengthMs = 400_000)
        followTo(250_000)
        hearing.song("$LANTERNS (Night Remix)", 1.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Night Remix)" }
    }

    @Test
    fun aShorterLengthForTheSameShazamMatchIsDroppedOnceHeardAtOrPastIt() {
        // Issue #722: match "extended" first reports Apple Music's 200 s edit length, alongside a 360 s album match.
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000, matchId = "extended")
        hearing.heard(LANTERNS, 42.0, listens = 5, lengthMs = 360_000, matchId = "album")
        // A hearing of the same match without an offset keeps the stored length intact.
        hearing.next.trySend(Heard.Song(MusicMetadata(LANTERNS, "Band"), null, matchId = "extended"))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        // Heard at 199 s (just inside 200 s) with no length reported: does not drop the 200 s length.
        followTo(199_000)
        hearing.heard(LANTERNS, 199.0, listens = 7, lengthMs = null, matchId = "extended")
        // Both steps preserved the 200 s length: stillPlays still sees the 200 s mark until 200 s contradicts it.
        followTo(200_000)
        // Heard at 200 s (exact boundary): drops "extended"'s 200 s length while keeping "album"'s 360 s.
        hearing.heard(LANTERNS, 200.0, listens = 8, lengthMs = null, matchId = "extended")
        followTo(220_000)
        val asked = fake.requestedUrls.size
        // A remix heard 15 s in started at 205 s (past 200 s - 5 s), yet still inside 360 s, so Lanterns stays.
        hearing.heard("$LANTERNS (Night Remix)", 15.0, listens = 9)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun aHearingJustInsideOrWithoutOffsetKeepsTheSameMatchsLength() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000, matchId = "extended")
        // Keep a longer album length alongside "extended" so dropping 200 s would leave Lanterns playing at 211 s.
        hearing.heard(LANTERNS, 42.0, listens = 5, lengthMs = 360_000, matchId = "album")
        hearing.next.trySend(Heard.Song(MusicMetadata(LANTERNS, "Band"), null, matchId = "extended"))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        followTo(199_000)
        hearing.heard(LANTERNS, 199.0, listens = 7, lengthMs = null, matchId = "extended")
        followTo(211_000)
        // A remix heard 15 s in started at 196 s (>= 200 s - 5 s): the 200 s length is still stored, so the remix takes over.
        hearing.song("$LANTERNS (Night Remix)", 15.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Night Remix)" }
    }

    @Test
    fun aVersionHeardAtTheExactEndBoundaryTakesOver() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000)
        followTo(200_000)
        val at = SystemClock.elapsedRealtime()
        assertEquals(200_000L, followedAt())
        // Started at 150 s (well inside 200 s - 5 s), yet now is at the exact 200 s end boundary (not < 200 s).
        hearing.next.trySend(Heard.Song(MusicMetadata("$LANTERNS (Night Remix)", "Band", lengthMs = 336_000), null, 50_000L, at))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        waitForHeardVersion("$LANTERNS (Night Remix)")
    }

    @Test
    fun aVersionStartingAtTheExactEndSlackBoundaryTakesOverWhileStillPlaying() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000)
        followTo(199_000)
        val at = SystemClock.elapsedRealtime()
        assertEquals(199_000L, followedAt())
        // Now is 199 s (< 200 s), and the version started at 195 s (exact 200 s - 5 s end-slack boundary).
        hearing.next.trySend(Heard.Song(MusicMetadata("$LANTERNS (Night Remix)", "Band", lengthMs = 336_000), null, 4_000L, at))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        waitForHeardVersion("$LANTERNS (Night Remix)")
    }

    @Test
    fun aHearingPastOneMatchsLengthDoesNotDropAnotherMatchsLength() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0, lengthMs = 200_000, matchId = "short")
        hearing.heard(LANTERNS, 42.0, listens = 5, lengthMs = 360_000, matchId = "album")
        // Hearing "album" at 210 s does not contradict "short"'s 200 s length: they are different Shazam matches.
        followTo(210_000)
        hearing.heard(LANTERNS, 210.0, listens = 6, lengthMs = 360_000, matchId = "album")
        followTo(220_000)
        hearing.song("$LANTERNS (Night Remix)", 15.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Night Remix)" }
    }

    @Test
    fun aHearingAlreadyAtOrPastItsReportedLengthDoesNotRecordThatLength() {
        // Even if a hearing arrives with offset == lengthMs (exact boundary), that contradictory length is ignored.
        val hearing = FakeHearing()
        listeningAlong(hearing)
        fake.handler = { request ->
            val name = request.url.queryParameter("track_name")
            val by = request.url.queryParameter("artist_name")
            FakeSpotify.html(request, """[{"trackName":"$name","artistName":"$by","syncedLyrics":"[00:00.00] $name one\n[00:10.00] $name two\n[00:40.00] $name three\n[05:00.00] $name four"}]""")
        }
        allowMicrophone()
        launch()
        hearing.song(LANTERNS, 200.0, matchId = "extended", lengthMs = 200_000)
        recognize()
        waitForText(LANTERNS)
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS three") && described(string(R.string.lyrics_stop_listening)) && hearing.listens >= 2 }
        hearing.heard(LANTERNS, 205.0, listens = 3, lengthMs = 360_000, matchId = "album")
        followTo(220_000)
        val asked = fake.requestedUrls.size
        hearing.heard("$LANTERNS (Night Remix)", 15.0, listens = 4)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun partsNamedInOtherWaysAreSongsOfTheirOwn() {
        // Two tags with different small numbers name two songs, whatever language says "part". After "part" or "pt", a
        // Roman number does too.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, title = "$LANTERNS (Parte 1)")
        val parts = listOf("(Parte 2)", "(パート3)", "(パート４)", "(パート５)", "(Teil 6)", "(Pt. 2)", "(Pt. 3)", "(Part II)", "(Part III)", "(Pt. II)", "(Pt. III)", "(Take 101)", "(Take 102)")
        parts.forEachIndexed { at, part ->
            hearing.song("$LANTERNS $part", 12.0, lengthMs = LANTERNS_MS)
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS $part" && hearing.listens >= 5 + at }
        }
    }

    @Test
    fun aPartNamedInWordsIsASongOfItsOwn() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, title = "$LANTERNS (Part One)")
        hearing.song("$LANTERNS (Part Two)", 12.0, lengthMs = LANTERNS_MS)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Part Two)" }
    }

    @Test
    fun aTitleWithPartInItOrAYearInATagIsTheSameSongForAVersion() {
        // "Part" with no number after it is no part, and a year is no part number.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, title = "Spare Part (2019 Remaster)")
        val asked = fake.requestedUrls.size
        hearing.heard("Spare Part (Night Remix)", 81.0, listens = 5)
        assertTrue(keptWordsOf("Spare Part (2019 Remaster)", asked))
        hearing.heard("Spare Part (Live 2021)", 81.0, listens = 6)
        assertTrue(keptWordsOf("Spare Part (2019 Remaster)", asked))
    }

    @Test
    fun oneListenWithNoMatchMidSongDoesntEndIt() {
        // A quiet bridge, or talk over the song: Shazam names nothing once, and the words stop where they are. A while
        // into the song, so how long ago that was doesn't look like where the clock started.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20))
        val asked = fake.requestedUrls.size
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        assertEquals(false, controllerModel().uiState.following?.clock?.playing)
        val stopped = followedAt()
        // The song may still be playing, so a version heard next is the song shown, and the words go on, from about where
        // they stopped.
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertEquals(true, controllerModel().uiState.following?.clock?.playing)
        assertTrue("The words followed are ${followedAt() - stopped} ms on", followedAt() - stopped < 5_000)
        // The version heard said music plays, so one more listen that names nothing is a first again.
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 7 }
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 8)
        assertTrue(keptWordsOf(LANTERNS, asked))
        // Two in a row is a stop, so whatever plays next is another start.
        hearing.next.trySend(Heard.Nothing)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 10 }
        hearing.song("$LANTERNS (Night Remix)", 50.0)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS (Night Remix) three") }
    }

    @Test
    fun theSongHeardWithNoPlaceBetweenTwoListensWithNoMatchSaysItStillPlays() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        val asked = fake.requestedUrls.size
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        // Named again by a match that gives no place in it: music plays, so the next listen that names nothing is a first.
        hearing.next.trySend(Heard.Song(MusicMetadata(LANTERNS, "Band", lengthMs = LANTERNS_MS), null))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 7 }
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 8)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun aPauseAfterOneListenWithNoMatchDoesntPutTheWordsAheadOfTheSong() {
        // Paused for 20 seconds right after a listen that named nothing, then played on: a version heard then says the
        // song shown plays, but not how far it got.
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        val stopped = followedAt()
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20))
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        // The words go on by one 12 second listen at most, not by the whole pause.
        assertTrue("The words followed are ${followedAt() - stopped} ms on", followedAt() - stopped in 12_000L..13_000L)
        // That's a guess, so the next place the song is heard at is believed at once.
        hearing.heard(LANTERNS, 70.0, listens = 7, lengthMs = LANTERNS_MS)
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() in 70_000L..71_000L)
    }

    @Test
    fun anotherReleaseHeardWhereTheSongStoppedAtOneListenWithNoMatchKeepsItThere() {
        val hearing = FakeHearing()
        versionsWords(hearing, 41.0)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        val asked = fake.requestedUrls.size
        // The same recording on another release, 6 seconds on from where the words stopped: the song shown, there.
        hearing.heard("$LANTERNS (Live at Home)", 47.0, listens = 6, lengthMs = LANTERNS_MS)
        assertTrue(keptWordsOf(LANTERNS, asked))
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() in 47_000L..48_000L)
    }

    @Test
    fun aListenWithNoMatchBeforeLeavingAndOneAfterComingBackArentTwoInARow() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        // Out of sight, listening along rests; back, it listens again.
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        checkNotNull(controller) { "Expected controller to be non-null" }.restart().resume()
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        val asked = fake.requestedUrls.size
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 7 }
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 8)
        assertTrue(keptWordsOf(LANTERNS, asked))
    }

    @Test
    fun twoListensWithNoMatchBeforeLeavingStillSayTheSongStoppedOnceBack() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        checkNotNull(controller) { "Expected controller to be non-null" }.restart().resume()
        waitUntil(TIMEOUT_MS) { hearing.listens >= 7 }
        // The music stopped before Crosstune left, so a version heard once it's back is another start.
        hearing.song("$LANTERNS (Night Remix)", 50.0)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS (Night Remix) three") }
    }

    @Test
    fun aListenThatHeardNothingOfTheSongAfterOneWithNoMatchCountsAsASecond() {
        // A 240 second song stops at 200 at a listen that names nothing, then the phone is offline 48 seconds, and a remix
        // is heard 8 seconds in. Nothing says the song shown played on, and if it did, it's over.
        val hearing = FakeHearing()
        versionsWords(hearing, 200.0, lengthMs = 240_000)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        hearing.next.trySend(Heard.Unsent { Heard.Nothing })
        waitUntil(TIMEOUT_MS) { hearing.listens >= 6 }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(48))
        hearing.song("$LANTERNS (Night Remix)", 8.0, lengthMs = 336_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Night Remix)" && hearing.listens >= 7 }
        // A listen that failed, as offline, is one too.
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 8 }
        hearing.next.trySend(Heard.Failed(AppError.NETWORK))
        waitUntil(TIMEOUT_MS) { hearing.listens >= 9 }
        hearing.song("$LANTERNS (Live)", 30.0, lengthMs = 280_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Live)" }
    }

    @Test
    fun anotherReleaseHeardWhereTheAppStoppedTheSongTakesOverAsBefore() {
        // Only a listen that named nothing leaves the song maybe playing: the app stopping it says it stopped.
        val phone = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(39_500, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0, lengthMs = 200_000)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo two") && described(string(R.string.lyrics_following_app, "Music")) }
        phone.playing.value = Following(PlaybackClock(39_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        phone.playing.value = null
        waitUntil(TIMEOUT_MS) { !described(string(R.string.lyrics_following_app, "Music")) }
        // Another release, 6 seconds on from where the app stopped it: taken as the next song, as before.
        hearing.song("Demo (Live at Home)", 45.0, lengthMs = 200_000)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "Demo (Live at Home)" }
    }

    @Test
    fun wordsPutInTimeByHandAfterAGuessStillBelieveTheNextPlaceHeard() {
        val hearing = FakeHearing()
        versionsWords(hearing, 36.0, matchId = "lanterns", wordsSeconds = 302)
        hearing.next.trySend(Heard.Nothing)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 5 }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20))
        // Held on by a guess, then line three tapped as it's sung, which moves Shazam's gap for the recording.
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        val before = followedAt()
        composeRule.runOnIdle { controllerModel().syncLine(2) }
        assertTrue("The words followed are ${followedAt()} ms in, from $before", followedAt() < before - 5_000)
        // Moved by hand, it's still a guess: the next place heard is believed at once.
        hearing.heard(LANTERNS, 150.0, listens = 7, lengthMs = LANTERNS_MS)
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() in 150_000L..151_000L)
    }

    @Test
    fun aSeekToNearTheEndHeardOnceEndsTheSongWhereThatHearingSaysItEnds() {
        // With the microphone only, the song is sought from 40 seconds to 230 of its 240. One hearing so far off isn't
        // believed yet, so the words stay; but the song may be over where that hearing says, so a version that starts
        // there is the next song.
        val hearing = FakeHearing()
        versionsWords(hearing, 40.0, lengthMs = 240_000)
        hearing.heard(LANTERNS, 230.0, listens = 5, lengthMs = 240_000)
        val asked = fake.requestedUrls.size
        // Still inside it either way, a version then is the song shown.
        hearing.heard("$LANTERNS (Night Remix)", 81.0, listens = 6)
        assertTrue(keptWordsOf(LANTERNS, asked))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11))
        assertTrue("The words followed are ${followedAt()} ms in", followedAt() < 240_000)
        hearing.song("$LANTERNS (Night Remix)", 1.0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "$LANTERNS (Night Remix)" }
    }

    @Test
    fun aVersionOfASongWhoseLengthIsntKnownTakesOverAsBefore() {
        val hearing = FakeHearing()
        // Nothing says it's still playing.
        versionsWords(hearing, 36.0, lengthMs = null)
        hearing.song("$LANTERNS (Night Remix)", 50.0)
        waitUntil(TIMEOUT_MS) { lit("$LANTERNS (Night Remix) three") }
    }

    @Test
    fun wordsFollowedByEarWhileWhatPlaysCantBeSeenStillSayHowToFollowTheMusicApp() {
        MainActivity.playbackFactory = { FakePlayback() }
        val hearing = FakeHearing()
        demoWords(hearing)
        // The microphone hears the room as well as the phone, so it isn't the music app's place to go by.
        waitForText(string(R.string.lyrics_follow_allow))
    }

    @Test
    fun aSongHeardAlongWithNoCoverGetsOneByItsNameInRecentAndItsWords() {
        val hearing = FakeHearing()
        demoWords(hearing)
        val lyrics = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && "Kite" in request.url.queryParameter("q").orEmpty()) {
                FakeSpotify.html(request, """{"data":[{"title":"Kite","artist":{"name":"Band"},"album":{"cover_big":"https://cdn/kite.jpg"}}]}""")
            } else {
                lyrics(request)
            }
        }
        hearing.song("Kite", 0.0)
        waitUntil(TIMEOUT_MS) { lit("Kite one") }
        waitUntil(TIMEOUT_MS) { HistoryStore(prefs()).load().firstOrNull()?.metadata?.artworkUrl == "https://cdn/kite.jpg" }
        assertEquals("Kite", HistoryStore(prefs()).load().first().metadata.title)
        // Its words show it too.
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.artworkUrl == "https://cdn/kite.jpg" }
        // One the app named with a cover keeps it, and none is looked for.
        val asked = fake.requestedUrls.size
        hearing.next.trySend(Heard.Song(MusicMetadata("Third", "Band", artworkUrl = "https://cdn/third.jpg"), null, 0, SystemClock.elapsedRealtime()))
        waitUntil(TIMEOUT_MS) { HistoryStore(prefs()).load().first().metadata.title == "Third" }
        composeRule.waitForIdle()
        assertEquals("https://cdn/third.jpg", HistoryStore(prefs()).load().first().metadata.artworkUrl)
        assertTrue(fake.requestedUrls.drop(asked).none { "deezer" in it && "Third" in it })
        // One with only the cover its app shows, kept for a while only, gets one that lasts once it's found.
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && "Fourth" in request.url.queryParameter("q").orEmpty()) {
                FakeSpotify.html(request, """{"data":[{"title":"Fourth","artist":{"name":"Band"},"album":{"cover_big":"https://cdn/fourth.jpg"}}]}""")
            } else {
                lyrics(request)
            }
        }
        val shown = File(app.cacheDir, "$ARTWORK_DIR/playing-fourth.jpg").toURI().toString()
        hearing.next.trySend(Heard.Song(MusicMetadata("Fourth", "Band", artworkUrl = shown), null, 0, SystemClock.elapsedRealtime()))
        waitUntil(TIMEOUT_MS) { HistoryStore(prefs()).load().first().metadata.artworkUrl == "https://cdn/fourth.jpg" }
    }

    @Test
    fun twoVersionsOfASongHeardAlongAreTwoInRecent() {
        // Of one name, as a song's single and album take can be, each as long as its app says, which is all YouTube Music tells them apart by.
        fun kite(lengthMs: Long) = Heard.Song(
            MusicMetadata("Kite", "Band", lengthMs = lengthMs, recordingId = RecordingKey.playing("music", null, lengthMs)), null, 0, SystemClock.elapsedRealtime()
        )
        val hearing = FakeHearing()
        demoWords(hearing)
        hearing.next.trySend(kite(174_000))
        waitUntil(TIMEOUT_MS) { HistoryStore(prefs()).load().first().metadata.title == "Kite" }
        hearing.next.trySend(kite(262_000))
        waitUntil(TIMEOUT_MS) { HistoryStore(prefs()).load().first().metadata.lengthMs == 262_000L }
        assertEquals(listOf(262_000L, 174_000L), HistoryStore(prefs()).load().filter { it.metadata.title == "Kite" }.map { it.metadata.lengthMs })
    }

    @Test
    fun aSongHeardByAnotherNameDoesntReplaceTheWordsOfTheOneAnAppPlays() {
        val phone = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        // Followed in the app, which shows instead of the microphone, still listening along.
        waitUntil(TIMEOUT_MS) { lit("Demo one") && described(string(R.string.lyrics_following_app, "Music")) }
        // Shazam names it otherwise while the app plays it: the words stay.
        hearing.song("Demo (Remix)", 5.0)
        waitUntil(TIMEOUT_MS) { hearing.listens >= 3 }
        assertTrue(shown("Demo one"))
        assertFalse(shown("Demo (Remix) one"))
        // The app no longer plays it: the song heard takes over.
        phone.playing.value = null
        hearing.song("Other", 1.0)
        waitUntil(TIMEOUT_MS) { lit("Other one") }
    }

    @Test
    fun aNewTitleConfirmsWhereThePreviousSongStoppedBeforeItsPlayerJumpedToZero() {
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        demoWords(FakeHearing())
        val end = Following(PlaybackClock(39_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = false)
        phone.playing.value = end
        waitUntil(TIMEOUT_MS) { lit("Demo two") && described(string(R.string.lyrics_following_app, "Music")) }
        // The player reported the next song's zero before its title. The old position is held until the title arrives.
        val held = end.copy(timingKnown = false, loading = true)
        phone.playing.value = held
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following == held }
        phone.playing.value = null
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.app == null }
        val stopped = checkNotNull(controllerModel().uiState.following).clock
        assertFalse(stopped.playing)
        assertEquals(39_000L, stopped.positionMs)
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
    }

    @Test
    fun theWordsStopWhereTheAppStopped() {
        val phone = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(39_500, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo two") && described(string(R.string.lyrics_following_app, "Music")) }
        phone.playing.value = Following(PlaybackClock(39_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        // Closed, or on to a song of its own: the words stay where it was, not back to where the song was heard.
        phone.playing.value = null
        waitUntil(TIMEOUT_MS) { !described(string(R.string.lyrics_following_app, "Music")) }
        Thread.sleep(1_500)
        composeRule.waitForIdle()
        assertTrue(lit("Demo two"))
        assertFalse(lit("Demo one") || lit("Demo three"))
        // Heard again, they go on from there.
        hearing.song("Demo", 45.0)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }
    }

    @Test
    fun wordsClosedAndOpenedAgainDontListenAlongToWhatPlaysByThen() {
        val hearing = FakeHearing()
        demoWords(hearing)
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_stop_listening)) }
        closeWords()
        waitForText(string(R.string.lyrics_button))
        // The music moves on meanwhile; the words opened again are still the song shown, and don't listen.
        hearing.song("Other", 1.0)
        val listens = hearing.listens
        click(string(R.string.lyrics_button))
        waitForText("Demo one")
        Thread.sleep(500)
        composeRule.waitForIdle()
        assertEquals(listens, hearing.listens)
        assertFalse(shown("Other one"))
        assertFalse(described(string(R.string.lyrics_stop_listening)))
    }

    @Test
    fun wordsOutOfTimeArePutInTimeByTappingTheLineHeard() {
        val synced = """[{"trackName":"Demo","artistName":"Band","syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"}]"""
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") synced else "{}") }
        // The music app is paused 5 seconds in, where it's singing the second line, not the first as the words have it.
        val demo = MusicMetadata("Demo", "Band")
        // A line kept to practise, timed as the words were found.
        prefs().edit().putString("saved_lines", """[{"text":"Demo two","title":"Demo","artist":"Band","start":10000,"end":40000}]""").commit()
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(demo, null, 5_000, SystemClock.elapsedRealtime())
            playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") }

        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        // Nothing to reset before a line is put in time.
        assertFalse(shown(string(R.string.lyrics_sync_reset)))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        // Tapped while putting the words in time, the app isn't moved.
        assertEquals(emptyList<Long>(), phone.seeks)
        // Kept for the song, so it's in time next time too.
        assertEquals(listOf(SyncPoint(10_000, 5_000)), LyricsSyncStore(prefs()).load(demo, SyncedLyrics.parse("[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three")))
        // The line kept to practise plays from where it's heard now.
        fun kept() = SavedLinesStore(prefs()).load().single().let { it.startMs to it.endMs }
        assertEquals(5_000L to 35_000L, kept())

        // Reset puts them back as found.
        click(string(R.string.lyrics_sync_reset))
        waitUntil(TIMEOUT_MS) { lit("Demo one") }
        assertFalse(shown(string(R.string.lyrics_sync_reset)))
        assertEquals(10_000L to 40_000L, kept())

        // Done, a line tapped moves the app again: to where it is now that the words are in time.
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        click(string(R.string.lyrics_sync_done))
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.lyrics_sync_hint)) }
        composeRule.onNodeWithText("Demo three").performClick()
        waitUntil(TIMEOUT_MS) { phone.seeks.isNotEmpty() }
        assertEquals(listOf(35_000L), phone.seeks)
    }

    private val demoLines = "[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"

    /** Demo's words timed for a take [takeSeconds] long, found while the music app plays it [playingMs] long, 5 seconds in. */
    private fun demoWordsTimedFor(takeSeconds: Int, playingMs: Long?): FakePlayback {
        val synced = """[{"trackName":"Demo","artistName":"Band","duration":$takeSeconds,"syncedLyrics":"$demoLines"}]"""
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") synced else "{}") }
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, 5_000, SystemClock.elapsedRealtime())
            playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true, durationMs = playingMs)
        }
        MainActivity.playbackFactory = { phone }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { lit("Demo one") }
        return phone
    }

    @Test
    fun wordsAreNudgedHalfASecondAtATimeWhilePuttingThemInTime() {
        demoWordsTimedFor(takeSeconds = 308, playingMs = 308_000)
        val demo = MusicMetadata("Demo", "Band")
        val found = SyncedLyrics.parse(demoLines)
        fun kept() = LyricsSyncStore(prefs()).load(demo, found)
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        // With nothing tapped yet, the first nudge puts the first line in time, half a second on.
        click(string(R.string.lyrics_sync_later))
        assertEquals(listOf(SyncPoint(0, 500)), kept())
        click(string(R.string.lyrics_sync_later))
        click(string(R.string.lyrics_sync_earlier))
        assertEquals(listOf(SyncPoint(0, 500)), kept())
        // Once a line is tapped, a nudge moves from there.
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        click(string(R.string.lyrics_sync_earlier))
        assertEquals(listOf(SyncPoint(0, 0), SyncPoint(10_000, 4_500)), kept())
        // A report on them says how they were put in time.
        composeRule.runOnIdle { controllerModel().sendReport("Comes in late") }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.report == ReportStatus.SENT }
        assertEquals("Comes in late", sentReport().getString("comment"))
        val song = sentReport().getJSONObject("song")
        assertTrue(song.getBoolean("synced"))
        assertEquals(308_000L, song.getLong("lengthMs"))
        assertEquals(
            """[{"line":"Demo one","timedMs":0,"heardMs":0},{"line":"Demo two","timedMs":10000,"heardMs":4500}]""",
            song.getJSONArray("timing").toString()
        )
    }

    @Test
    fun wordsTimedForALongerTakeThanThePlayingOneOfferToPutThemInTime() {
        demoWordsTimedFor(takeSeconds = 295, playingMs = 308_000)
        // Off by 13 seconds, so the timing is offered without being asked for, once.
        waitForText(string(R.string.lyrics_sync_hint))
        click(string(R.string.lyrics_sync_done))
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.lyrics_sync_hint)) }
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.lyrics_sync_hint)))
    }

    @Test
    fun wordsTimedForTheTakePlayingOrOneNotKnownAreNotOffered() {
        demoWordsTimedFor(takeSeconds = 308, playingMs = 309_000)
        Thread.sleep(500)
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.lyrics_sync_hint)))
    }

    @Test
    fun wordsWithNoLengthToCompareAreNotOffered() {
        demoWordsTimedFor(takeSeconds = 295, playingMs = null)
        Thread.sleep(500)
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.lyrics_sync_hint)))
    }

    private fun videoWithWords(
        hearing: FakeHearing,
        permission: Boolean = true,
        video: Boolean = true,
        durationMs: Long? = 62_000,
        synced: String = "[00:00.00] Demo one\\n[00:10.00] Demo two\\n[00:40.00] Demo three",
        recording: String? = "video:demo",
        opened: String? = "video:demo",
        appPackage: String? = null,
        appLengthMs: Long? = null,
        lyricsSeconds: Int? = 52,
        pauseMs: Long = 0,
        speed: Float = 1f,
    ): FakePlayback {
        listeningAlong(hearing)
        MainActivity.listenAlongPauseMs = pauseMs
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":$lyricsSeconds,"syncedLyrics":"$synced"}]""" else "{}") }
        val song = MusicMetadata("Demo", "Band", recordingId = opened)
        val phone = FakePlayback().apply {
            access = true
            // A music app says where it is; a video's app can't.
            onThePhone = if (video) Heard.Song(song.copy(title = "デモ - Demo", lengthMs = appLengthMs), null) else Heard.Song(song, null, 12_000, SystemClock.elapsedRealtime())
            playing.value = Following(PlaybackClock(12_000, SystemClock.elapsedRealtime(), speed = speed), "YouTube", canSeek = true, appPackage = appPackage, video = video, durationMs = durationMs, recording = recording)
        }
        MainActivity.playbackFactory = { phone }
        inRecent("Demo")
        if (permission) allowMicrophone()
        launch()
        openWordsFromRecent("Demo")
        return phone
    }

    @Test
    fun aRadioStreamCanBePutInTimeByHandWhileWaitingForRecognition() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 540_000, appPackage = "com.ilv.vradio")
        playerAt(phone, 364_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        assertFalse(checkNotNull(controllerModel().uiState.following).timingKnown)
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        assertFalse(controllerModel().uiState.listeningAlong)
        assertNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor)))
        playerAt(phone, 399_000)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }
    }

    @Test
    fun videoIntrosAreConfirmedAutomaticallyAndRememberedForTheRecording() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        assertEquals("video:demo", song.recordingId)
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 9_000..11_000)
        assertFalse(controllerModel().uiState.lyricsOffTake)
        assertTrue(controllerModel().uiState.following.toString(), controllerModel().uiState.following?.timingKnown == true)
        assertTrue(controllerModel().uiState.following.toString(), controllerModel().uiState.following?.canSeek == true)
        composeRule.onNodeWithText("Demo two").performClick()
        assertTrue(phone.seeks.last() in 19_000..21_000)
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        assertEquals(3, hearing.listens)
        assertFalse(controllerModel().uiState.listeningAlong)
    }

    @Test
    fun autoCalibratingConfirmsThreeFingerprintsUnderFifteenSecondsWithDefaultPause() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, pauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        val appClock = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock
        val main = shadowOf(Looper.getMainLooper())
        val firstStart = hearing.listenStartedAt[0]
        // Three 3.5 s Shazam listens spaced 4.5 s start-to-start span 9 s and confirm in 12.5 s (< 15 s).
        for (index in 0..2) {
            val startedAt = hearing.listenStartedAt[index]
            if (index > 0) assertEquals(4_500L, startedAt - hearing.listenStartedAt[index - 1])
            val remainingListen = (startedAt + 3_500L - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            main.idleFor(java.time.Duration.ofMillis(remainingListen))
            hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, appClock.positionAt(startedAt) - 10_000L, startedAt))
            main.idle()
            if (index < 2) {
                main.idleFor(java.time.Duration.ofMillis(900))
                assertEquals(index + 1, hearing.listens)
                main.idleFor(java.time.Duration.ofMillis(100))
                assertEquals(index + 2, hearing.listens)
            }
        }
        val elapsedMs = SystemClock.elapsedRealtime() - firstStart
        assertTrue("Expected auto-calibration under 15 s, took $elapsedMs ms", elapsedMs < 15_000L)
        assertEquals(10_000L, LeadStore(prefs()).load(song))
        assertFalse(controllerModel().uiState.listeningAlong)
        assertEquals(3, hearing.listens)
    }

    @Test
    fun autoCalibratingRespectsShorterPauseAndSkipsPauseAfterSlowListen() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, pauseMs = 1_000L)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val appClock = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock
        val main = shadowOf(Looper.getMainLooper())
        // Listen 1 finishes right away, so remaining calibration step (~4.5 s) exceeds listenAlongPauseMs (1 s): cap at 1 s.
        val firstStart = hearing.listenStartedAt[0]
        hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, appClock.positionAt(firstStart) - 10_000L, firstStart))
        main.idle()
        main.idleFor(java.time.Duration.ofMillis(900))
        assertEquals(1, hearing.listens)
        main.idleFor(java.time.Duration.ofMillis(100))
        assertEquals(2, hearing.listens)
        // Listen 2 takes 5 s (>= 4.5 s calibration step), so the next listen begins immediately with 0 ms pause.
        val secondStart = hearing.listenStartedAt[1]
        main.idleFor(java.time.Duration.ofMillis(5_000))
        val answeredAt = SystemClock.elapsedRealtime()
        hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, appClock.positionAt(secondStart) - 10_000L, secondStart))
        main.idle()
        assertEquals(3, hearing.listens)
        assertEquals(answeredAt, hearing.listenStartedAt[2])
    }

    @Test
    fun manualListeningAlongStillWaitsTheFullPauseAfterASongIsHeard() {
        val hearing = FakeHearing()
        videoWithWords(hearing, pauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS, permission = false)
        assertEquals(0, hearing.listens)
        allowMicrophone()
        composeRule.runOnIdle { controllerModel().listenAlong() }
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(java.time.Duration.ofMillis(3_500))
        hearing.song("Demo", 5.0)
        main.idle()
        main.idleFor(java.time.Duration.ofMillis(MainViewModel.LISTEN_ALONG_PAUSE_MS - 100))
        assertEquals(1, hearing.listens)
        main.idleFor(java.time.Duration.ofMillis(100))
        assertEquals(2, hearing.listens)
    }

    /** The song heard at [hearings], 10 seconds apart, while the video, [leadMs] ahead of it, plays; [listened] times listened before. */
    private fun hearIntro(phone: FakePlayback, hearing: FakeHearing, hearings: IntRange, leadMs: Long = 10_000, lengthMs: Long? = null, listened: Int = 0, matchId: String? = null) {
        for (index in hearings) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + leadMs, SystemClock.elapsedRealtime()))
                hearing.song("Demo", position / 1000.0, matchId, lengthMs = lengthMs)
            }
            if (index < hearings.last) waitUntil(TIMEOUT_MS) { hearing.listens == listened + index + 2 }
        }
    }

    /** Where the words have the song now, by what they follow. */
    private fun wordsAt() = checkNotNull(controllerModel().uiState.following) { "Expected the words to follow something" }.clock.positionAt(SystemClock.elapsedRealtime())

    /**
     * Issue #1392: a YouTube video, [first] named, lined up 10 seconds ahead of the words, which were [opened] for a
     * recording, then [next] plays the same song 20 seconds in, as another video or another app does: it's heard again,
     * as a new play would be, not followed 10 seconds behind. Its hearings put it 25 seconds ahead, where the words then
     * follow it, and it's kept as itself alone. Then it goes on [after].
     */
    private fun anotherPlayOfTheSong(opened: String?, first: String?, next: Following, after: (FakePlayback, FakeHearing) -> Unit = { _, _ -> }) {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, recording = first, opened = opened, appPackage = YOUTUBE)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected words shown" }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle { assertEquals(22_000.0, wordsAt().toDouble(), 1_000.0) }
        val kept = LeadStore(prefs()).load(song)
        composeRule.runOnIdle { phone.playing.value = next.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("followed as far behind as the last video was: ${controllerModel().uiState.following}", 20_000.0, wordsAt().toDouble(), 1_000.0)
            assertFalse(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following).timingKnown)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        hearIntro(phone, hearing, 0..2, leadMs = 25_000, listened = 3)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle {
            assertEquals(22_000.0, wordsAt().toDouble(), 1_000.0)
            assertTrue(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following).timingKnown)
        }
        // How far the first one's ahead stays kept for it: the next isn't the recording the words were opened for.
        assertEquals(kept, LeadStore(prefs()).load(song))
        after(phone, hearing)
    }

    /**
     * Words opened from YouTube are for the video it played then, which YouTube names: another video there isn't followed
     * at all, its own words open (PlaybackTest's aPlayingRecordingKeepsItsIdAndLink). Opened by the song's name alone, as
     * from Recent, a link or the microphone, they're for no recording, so another video in YouTube is followed on.
     */
    @Test
    fun anotherVideoOfTheSongIsHeardAgainNotFollowedAsFarBehindAsTheLast() =
        anotherPlayOfTheSong(null, "$YOUTUBE:demo", Following(PlaybackClock(0, 0), "YouTube", canSeek = true, appPackage = YOUTUBE, video = true, durationMs = 90_000, recording = "$YOUTUBE:live")) { _, _ ->
            // Words for no recording keep no lead.
            assertNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor)))
        }

    @Test
    fun anotherAppPlayingTheSongIsHeardAgainAndKeepsItsLeadOnceItNamesWhatItPlays() =
        anotherPlayOfTheSong("$YOUTUBE:demo", "$YOUTUBE:demo", Following(PlaybackClock(0, 0), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000)) { phone, hearing ->
            assertEquals(10_000.0, checkNotNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor))).toDouble(), 1_000.0)
            // Naming what it plays only now, it plays what it did: it isn't heard again.
            composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value).copy(recording = "$NEWPIPE:demo") }
            composeRule.waitForIdle()
            composeRule.runOnIdle { assertEquals(22_000.0, wordsAt().toDouble(), 1_000.0) }
            assertEquals(6, hearing.listens)
        }

    @Test
    fun anotherAppPlayingTheSongIsHeardAgainThoughNeitherNamesWhatItPlays() =
        anotherPlayOfTheSong(null, null, Following(PlaybackClock(0, 0), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000)) { _, _ ->
            // Words opened for no recording keep no lead.
            assertNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor)))
        }

    @Test
    fun aHearingOfTheLastVideoAnsweredAfterAnotherStartsIsntTakenForOneOfIt() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, recording = "$YOUTUBE:demo", opened = null, appPackage = YOUTUBE)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Two hearings are too few to know the first video's lead by, and a third is begun in it.
        hearIntro(phone, hearing, 0..1)
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        composeRule.runOnIdle {
            phone.playing.value = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, appPackage = YOUTUBE, video = true, durationMs = 90_000, recording = "$YOUTUBE:live")
        }
        // The next video is heard afresh, at the very places the first was heard at, and lined up by those hearings alone.
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        hearIntro(phone, hearing, 0..2, leadMs = 25_000, listened = 3)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle { assertEquals(22_000.0, wordsAt().toDouble(), 1_000.0) }
    }

    /** A video lined up 10 seconds ahead of the words, by three hearings, the last 22 seconds into the song. */
    private fun videoLinedUp(hearing: FakeHearing, opened: String? = null, recording: String? = "$YOUTUBE:demo", matchId: String? = null): FakePlayback {
        val phone = videoWithWords(hearing, recording = recording, opened = opened, appPackage = YOUTUBE)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearIntro(phone, hearing, 0..2, matchId = matchId)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        return phone
    }

    @Test
    fun anotherVideoIsntPlacedByWhereTheSongWasHeardInTheLast() {
        val phone = videoLinedUp(FakeHearing())
        // Another video as long as the first, 12 seconds in, past where its song may start. The place the song was heard
        // at in the first, 2 seconds in as it goes on from the first hearing, would make it 10 seconds ahead, which a
        // video that long could be.
        composeRule.runOnIdle {
            phone.playing.value = Following(PlaybackClock(12_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, appPackage = YOUTUBE, video = true, durationMs = 62_000, recording = "$YOUTUBE:live")
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals("placed by where the last video was heard: ${controllerModel().uiState.following}", 12_000.0, wordsAt().toDouble(), 1_000.0) }
    }

    @Test
    fun listeningAlongGoesOnInAnotherAppPlayingTheSong() {
        val hearing = FakeHearing()
        videoLinedUp(hearing).let { phone ->
            composeRule.runOnIdle { controllerModel().listenAlong() }
            waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
            // A music app with no length to tell, which needs nothing heard to line it up: what's heard is still heard, afresh.
            composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "Music", canSeek = true, appPackage = NEWPIPE) }
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 5 }
        assertTrue(controllerModel().uiState.listeningAlong)
    }

    @Test
    fun calibratingAVideoStopsWhenAnotherAppNeedsNoLead() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, recording = "$YOUTUBE:demo", opened = null, appPackage = YOUTUBE)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Switched to a music app with no length to tell, which needs no lead heard, while calibrating the video:
        // nobody asked to listen along, so it stops listening instead of hearing the other app.
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "Music", canSeek = true, appPackage = NEWPIPE) }
        composeRule.waitForIdle()
        assertFalse(controllerModel().uiState.listeningAlong)
        assertEquals(1, hearing.listens)
    }

    @Test
    fun wordsOpenedAgainByEarWhileAnotherAppPlaysAreLinedUpByThatHearing() {
        val hearing = FakeHearing()
        val phone = videoLinedUp(hearing)
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        // Closed, the song goes on in another app, 12 seconds into its video, and it's named by ear there, 2 seconds into
        // the song: a new follow, no other play of one, so where it was heard puts the video 10 seconds ahead at once.
        composeRule.runOnIdle {
            phone.playing.value = Following(PlaybackClock(12_000, SystemClock.elapsedRealtime()), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 62_000)
            controllerModel().listen(lyrics = true)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        composeRule.runOnIdle {
            hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, 2_000, checkNotNull(phone.playing.value).clock.atMs))
        }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.app == "NewPipe" }
        composeRule.runOnIdle { assertEquals("not lined up by the hearing that named it: ${controllerModel().uiState.following}", 2_000.0, wordsAt().toDouble(), 1_000.0) }
    }

    @Test
    fun aLeadMovedByHandInAnotherAppIsntKeptForTheVideoTheWordsWereOpenedFor() {
        val hearing = FakeHearing()
        val phone = videoLinedUp(hearing, opened = "$YOUTUBE:demo")
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected words shown" }
        val kept = checkNotNull(LeadStore(prefs()).load(song)) { "Expected the first video's lead kept" }
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000) }
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        hearIntro(phone, hearing, 0..2, leadMs = 25_000, listened = 3, matchId = "reference")
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        // Put in time by hand in the other app, by two seconds: that app's lead moves, not the one kept for the first video.
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(20_000.0, wordsAt().toDouble(), 1_000.0) }
        assertEquals(kept, LeadStore(prefs()).load(song))
    }

    @Test
    fun leadsMovedByHandInOneAppAndThenAnotherAreEachPutBackByReset() {
        val hearing = FakeHearing()
        val phone = videoLinedUp(hearing, opened = "$YOUTUBE:demo", matchId = "reference")
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected words shown" }
        val kept = checkNotNull(LeadStore(prefs()).load(song)) { "Expected the first video's lead kept" }
        // Put in time by hand in the first video, then the song goes on in another app, lined up there, and put in time by hand again.
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.waitForIdle()
        assertTrue(LeadStore(prefs()).load(song).toString(), LeadStore(prefs()).load(song) != kept)
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000) }
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        hearIntro(phone, hearing, 0..2, leadMs = 25_000, listened = 3, matchId = "reference")
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        val learnt = composeRule.runOnIdle { wordsAt() }
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertTrue("not moved by hand: ${wordsAt()}", kotlin.math.abs(wordsAt() - learnt) > 1_000) }
        // Reset puts both back: the other app's lead where it was learnt, and the first video's as it was kept.
        composeRule.runOnIdle { controllerModel().resetSync() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals("the other app's lead isn't put back: ${controllerModel().uiState.following}", learnt.toDouble(), wordsAt().toDouble(), 200.0) }
        assertEquals(kept, LeadStore(prefs()).load(song))
    }

    @Test
    fun aMusicAppsLeadDoesntMoveTheLinesSavedFromIt() {
        // A line kept from the music app, timed as the words are: its release isn't a video with an intro to skip.
        SavedLinesStore(prefs()).toggle(SavedLine("Demo two", title = "Demo", artist = "Band", startMs = 10_000, endMs = 40_000))
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected words shown" }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null }
        composeRule.waitForIdle()
        assertEquals(0L, SavedLinesStore(prefs()).load().single().leadMs)
    }

    @Test
    fun aVideoLengthOnACardIsNotTheLengthOfTheWordsOnAnotherVideo() {
        videoWithWords(FakeHearing(), permission = false, durationMs = 230_000, lyricsSeconds = null)
        waitForText("Demo two")
        composeRule.runOnIdle { controllerModel().toggleSavedLine(1) }
        val store = SavedLinesStore(prefs())
        val card = store.load().single()
        assertEquals(230_000L, card.lengthMs)
        val edit = MusicMetadata(card.title, card.artist, recordingId = "video:other", lengthMs = 220_000)
        val playing = Following(PlaybackClock(0, 0), "Video", canSeek = true, video = true, recording = edit.recordingId, durationMs = edit.lengthMs)
        LeadStore(prefs()).save(edit, 20_000)
        assertEquals(20_000L, store.leadFor(card, playing))
    }

    @Test
    fun aVideoNamedAfterAHandCorrectionRestoresItsOriginalLeadOnReset() {
        val phone = videoLinedUp(FakeHearing(), recording = null, matchId = "reference")
        val playing = checkNotNull(phone.playing.value)
        val video = MusicMetadata("Demo", "Band", recordingId = "$YOUTUBE:demo", lengthMs = playing.durationMs)
        val leads = LeadStore(prefs())
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.runOnIdle { phone.playing.value = playing.copy(recording = video.recordingId) }
        composeRule.waitForIdle()
        val corrected = checkNotNull(leads.load(video))
        assertEquals(12_000.0, corrected.toDouble(), 1_000.0)
        composeRule.runOnIdle { controllerModel().resetSync() }
        composeRule.waitForIdle()
        assertEquals(corrected - 2_000, leads.load(video))
    }

    @Test
    fun anAudioAppsLengthOnACardWithoutLyricsLengthStillBoundsVideoLeads() {
        videoWithWords(FakeHearing(), permission = false, video = false, durationMs = 230_000, lyricsSeconds = null)
        waitForText("Demo two")
        composeRule.runOnIdle { controllerModel().toggleSavedLine(1) }
        val card = SavedLinesStore(prefs()).load().single()
        assertEquals(230_000L, card.lengthMs)
        assertFalse(card.videoLength)
    }

    @Test
    fun zeroLyricsDurationFallsBackToTheVideosOwnLength() {
        videoWithWords(FakeHearing(), permission = false, durationMs = 230_000, lyricsSeconds = 0)
        waitForText("Demo two")
        composeRule.runOnIdle { controllerModel().toggleSavedLine(1) }
        val card = SavedLinesStore(prefs()).load().single()
        assertEquals(230_000L, card.lengthMs)
        assertTrue(card.videoLength)
    }

    @Test
    fun aLateVideoNameAfterASwitchKeepsEarlierAppsResetLeadAndRestoresItsOwnLength() {
        val hearing = FakeHearing()
        val phone = videoLinedUp(hearing, opened = "$YOUTUBE:demo", matchId = "reference")
        val firstSong = checkNotNull(controllerModel().uiState.lyricsFor)
        val leads = LeadStore(prefs())
        val firstOriginal = checkNotNull(leads.load(firstSong))
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.waitForIdle()
        // Switch to another app playing an unnamed video, line it up with a known Shazam length, correct it, then let it name itself.
        val secondPlaying = Following(PlaybackClock(20_000, SystemClock.elapsedRealtime()), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000)
        composeRule.runOnIdle { phone.playing.value = secondPlaying }
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        hearIntro(phone, hearing, 0..2, leadMs = 25_000, lengthMs = 52_000, listened = 3, matchId = "reference")
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle { controllerModel().nudgeSync(2_000) }
        composeRule.waitForIdle()
        val secondVideo = MusicMetadata("Demo", "Band", recordingId = "$NEWPIPE:late", lengthMs = 90_000)
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value).copy(recording = secondVideo.recordingId) }
        composeRule.waitForIdle()
        val secondCorrected = checkNotNull(leads.load(secondVideo))
        assertEquals(52_000L, leads.placedInMs(secondVideo))
        // Reset restores both the first video's original lead and the second video's original lead with its placedInMs.
        composeRule.runOnIdle { controllerModel().resetSync() }
        composeRule.waitForIdle()
        assertEquals(firstOriginal, leads.load(firstSong))
        assertEquals(secondCorrected - 2_000, leads.load(secondVideo))
        assertEquals(52_000L, leads.placedInMs(secondVideo))
    }

    @Test
    fun aNonVideoAppPlayingAnotherRecordingDoesNotSaveALateVideoLead() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, opened = "audio:opened", recording = "audio:other")
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        val other = MusicMetadata("Demo", "Band", recordingId = "audio:other", lengthMs = 62_000)
        assertNull(LeadStore(prefs()).load(other))
    }

    @Test
    fun theSameVideoPausedMovedAndNamedOnlyLaterKeepsItsLead() = practiceAfterLateName("$YOUTUBE:demo")

    @Test
    fun aVideoNamedAfterOpeningTheWordsWithoutAnIdKeepsItsOwnIntroForPractice() = practiceAfterLateName(null)

    @Test
    fun aVideoNamedAfterOpeningAnotherLinkKeepsItsOwnIntroForPractice() = practiceAfterLateName("$YOUTUBE:other")

    private fun practiceAfterLateName(opened: String?) {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, recording = null, opened = opened, appPackage = YOUTUBE)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        fun says(clock: PlaybackClock, recording: String?) {
            composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value).copy(clock = clock, recording = recording) }
            composeRule.waitForIdle()
        }
        val now = SystemClock.elapsedRealtime()
        // It names what it plays, is paused, says nothing of it for a moment, as it loads, and plays on from further in.
        says(PlaybackClock(32_000, now), "$YOUTUBE:demo")
        says(PlaybackClock(33_000, now, playing = false), "$YOUTUBE:demo")
        assertEquals(33_000L, controllerModel().uiState.following?.reportedPositionMs)
        says(PlaybackClock(33_000, now, playing = false), null)
        says(PlaybackClock(45_000, now), "$YOUTUBE:demo")
        composeRule.runOnIdle {
            assertEquals(35_000.0, wordsAt().toDouble(), 1_000.0)
            assertTrue(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following).timingKnown)
        }
        assertEquals(3, hearing.listens)
        phone.obeys = true
        composeRule.runOnIdle {
            controllerModel().toggleSavedLine(1)
            controllerModel().startPractice()
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        val saved = SavedLinesStore(prefs()).load().single()
        assertEquals("Demo two", saved.text)
        assertEquals(10_000.0, saved.leadMs.toDouble(), 1_000.0)
        assertEquals(listOf(10_000L + saved.leadMs), phone.seeks.toList())
        val song = checkNotNull(controllerModel().uiState.lyricsFor)
        val leads = LeadStore(prefs())
        if (opened == "$YOUTUBE:demo") {
            assertEquals(saved.leadMs, leads.load(song))
        } else {
            assertNull(leads.load(song))
            assertEquals(saved.leadMs, leads.load(song.copy(recordingId = "$YOUTUBE:demo", lengthMs = 62_000)))
        }
    }

    @Test
    fun aVideoLinedUpOnlyByAGuessIsOfferedTheTimingOnceListeningGivesUp() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // The first hearing gives a guess of how far the video is ahead; the next ones don't agree with it or each other.
        for ((index, lead) in listOf(10_000L, 3_000L, 7_000L, 1_000L, 9_000L).withIndex()) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + lead, SystemClock.elapsedRealtime()))
                hearing.song("Demo", position / 1000.0)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 || !controllerModel().uiState.listeningAlong }
            // Not while it's lined up by ear.
            if (controllerModel().uiState.listeningAlong) assertFalse("The timing was offered while the video was being lined up", shown(string(R.string.lyrics_sync_hint)))
        }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        val ui = controllerModel().uiState
        assertTrue("The clock isn't the guess: ${ui.following}", ui.following?.timingKnown == true)
        assertTrue("The words aren't taken as off", ui.lyricsOffTake)
        // Given up with no lead it trusts, the words are offered to put in time by hand.
        waitForText(string(R.string.lyrics_sync_hint))
    }

    @Test
    fun anAdWhileAVideoIsLinedUpByAGuessNeitherOffersTheTimingNorUsesTheOfferUp() {
        val hearing = FakeHearing()
        // Its app says how long the video is, as YouTube does, so the song keeps that length once the app plays it no more.
        val phone = videoWithWords(hearing, appLengthMs = 62_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // The first hearing gives a guess of how far the video is ahead, and the clock goes by it.
        hearIntro(phone, hearing, 0..0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.timingKnown == true }
        // An ad: the app plays the song no more, which stops lining it up.
        composeRule.runOnIdle { phone.playing.value = null }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.waitForIdle()
        assertFalse("The words were taken as off as the ad played", controllerModel().uiState.lyricsOffTake)
        assertFalse("The timing was offered as the ad played", shown(string(R.string.lyrics_sync_hint)))
        // The song back, it's lined up again; the hearings don't agree, so it gives up, and only then is the timing offered.
        val listened = hearing.listens
        composeRule.runOnIdle {
            phone.playing.value = Following(PlaybackClock(32_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, video = true, durationMs = 62_000)
        }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.listeningAlong && hearing.listens > listened }
        assertFalse("The timing was offered as the video was lined up again", shown(string(R.string.lyrics_sync_hint)))
        for ((index, lead) in listOf(3_000L, 7_000L, 1_000L, 9_000L, 5_000L, 2_000L).withIndex()) {
            composeRule.runOnIdle {
                val position = 22_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + lead, SystemClock.elapsedRealtime()))
                hearing.song("Demo", position / 1000.0)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens > listened + index + 1 || !controllerModel().uiState.listeningAlong }
            if (!controllerModel().uiState.listeningAlong) break
        }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        waitForText(string(R.string.lyrics_sync_hint))
    }

    @Test
    fun aSongWhoseLiningUpAnAdCutShortIsOfferedTheTimingWhenOpenedAgainAndHeardByHand() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, appLengthMs = 62_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearIntro(phone, hearing, 0..0)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.timingKnown == true }
        // An ad cuts lining it up short, and the words are closed.
        composeRule.runOnIdle { phone.playing.value = null }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        // Opened again with its app playing nothing, it's heard by hand where it plays nearby: the words are timed for a
        // recording of another length, so the timing is offered.
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        val listened = hearing.listens
        composeRule.runOnIdle { controllerModel().listenAlong() }
        waitUntil(TIMEOUT_MS) { hearing.listens > listened }
        composeRule.runOnIdle { hearing.song("Demo", 20.0) }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.timingKnown == true }
        assertTrue("The words aren't taken as off", controllerModel().uiState.lyricsOffTake)
        waitForText(string(R.string.lyrics_sync_hint))
    }

    @Test
    fun aVideoShazamPlacedInTheWordsRecordingIsntDoubtedByMusicAloneHeardWhereTheyreTimed() = musicAloneHeardWithALeadFrom(52_000, doubted = false)

    @Test
    fun aVideoShazamPlacedInAnotherTakeIsStillDoubtedByMusicAloneHeardWhereTheyreTimed() = musicAloneHeardWithALeadFrom(100_000, doubted = true)

    @Test
    fun aVideoShazamPlacedInTheWordsRecordingIsntDoubtedWhenPlayedAgainWithItsLeadKept() = musicAloneHeardWithALeadFrom(52_000, doubted = false) { phone, voice ->
        // Played again later, its lead's kept, so Shazam isn't asked again: what it placed the song in is kept with it.
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        musicAloneAgain(phone, voice, atMs = 35_000)
        assertEquals(TimingLog.lastMinute(), true, controllerModel().uiState.following?.timingKnown)
    }

    @Test
    fun aRecordingShazamPlacedOneSongInDoesntLiftADoubtFromTheNext() = musicAloneHeardWithALeadFrom(52_000, doubted = false) { phone, voice ->
        // The next song's words are as long as the last's, and a music app plays the very release they're timed for. No
        // fingerprint placed it, so music alone heard where they're timed still doubts them.
        val synced = "[00:00.00] Other one\\n[00:10.00] Other two\\n[00:30.00] Sing to me tonight\\n[00:33.00] Under the bright stars\\n[00:36.00] Hold the morning light"
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Other","artistName":"Band","duration":52,"syncedLyrics":"$synced"}]""" else "{}")
        }
        composeRule.runOnIdle {
            phone.playing.value = Following(PlaybackClock(25_000, SystemClock.elapsedRealtime()), "Music", canSeek = true, durationMs = 52_000)
            controllerModel().dismissLyrics()
            controllerModel().openNamedSong("Other", "Band")
        }
        waitForText("Other")
        click(string(R.string.lyrics_button))
        waitForText("Other one")
        musicAloneAgain(phone, voice, atMs = 25_000)
        assertEquals(TimingLog.lastMinute(), false, controllerModel().uiState.following?.timingKnown)
    }

    @Test
    fun aVideoLeadLengthContradictedByALaterHearingOfTheSameMatchIsInvalidated() {
        // Issue #722: a video's lead learned from a match that first reported a 52 s Apple Music edit length loses that
        // placed-in length (in memory and in LeadStore) once the same match is heard at or past 52 s.
        val realSinging = MainActivity.singingFactory
        val voice = NoVoice(answers = 0)
        MainActivity.singingFactory = { _, _ -> voice }
        try {
            val hearing = FakeHearing()
            val phone = videoWithWords(
                hearing,
                durationMs = 120_000,
                synced = "[00:00.00] Demo one\\n[00:10.00] Demo two\\n[00:30.00] Sing to me tonight\\n[00:33.00] Under the bright stars\\n[00:36.00] Hold the morning light"
            )
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
            val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
            hearIntro(phone, hearing, 0..2, leadMs = 10_000, lengthMs = 52_000, matchId = "extended")
            waitUntil(TIMEOUT_MS) { LeadStore(prefs()).placedInMs(song) == 52_000L && !controllerModel().uiState.listeningAlong }
            val before = hearing.listens
            composeRule.runOnIdle { controllerModel().listenAlong() }
            waitUntil(TIMEOUT_MS) { hearing.listens > before }
            // The same match heard just inside 52 s still keeps the 52 s lead length (both on confirm and within 3 s without re-confirming).
            val afterInside = hearing.listens + 1
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected something playing" }.copy(clock = PlaybackClock(61_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", 51.0, matchId = "extended", lengthMs = 52_000)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens >= afterInside }
            assertEquals(52_000L, LeadStore(prefs()).placedInMs(song))
            val afterStillInside = hearing.listens + 1
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected something playing" }.copy(clock = PlaybackClock(61_500, SystemClock.elapsedRealtime()))
                hearing.song("Demo", 51.5, matchId = "extended", lengthMs = null)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens >= afterStillInside }
            assertEquals(52_000L, LeadStore(prefs()).placedInMs(song))
            // A different match heard past 52 s (within 3 s of 51 s so leadTiming doesn't re-confirm) keeps "extended"'s length.
            val afterOther = hearing.listens + 1
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected something playing" }.copy(clock = PlaybackClock(62_500, SystemClock.elapsedRealtime()))
                hearing.song("Demo", 52.5, matchId = "other", lengthMs = null)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens >= afterOther }
            assertEquals(52_000L, LeadStore(prefs()).placedInMs(song))
            // The same match heard at 52 s (exact boundary, within 3 s of 51 s) drops leadLengthMs and LeadStore.placedInMs while keeping the lead.
            val afterPast = hearing.listens + 1
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected something playing" }.copy(clock = PlaybackClock(62_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", 52.0, matchId = "extended", lengthMs = null)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens >= afterPast }
            composeRule.runOnIdle { controllerModel().stopListeningAlong() }
            assertNotNull(LeadStore(prefs()).load(song))
            assertNull(LeadStore(prefs()).placedInMs(song))
            // Without that contradicted length, music alone heard where the words are timed doubts them again.
            musicAloneAgain(phone, voice, atMs = 35_000)
            assertEquals(TimingLog.lastMinute(), false, controllerModel().uiState.following?.timingKnown)
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun aVideoLeadLearnedFromAHearingAtOrPastItsReportedLengthDoesNotTrustThatLength() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, durationMs = 120_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        // Three hearings 10 s apart, the confirming third at 52 s while Apple Music's edit length is 52 s:
        // the lead is still learned, but the contradicted length is not kept.
        for ((index, position) in listOf(32_000L, 42_000L, 52_000L).withIndex()) {
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + 10_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", position / 1000.0, matchId = "extended", lengthMs = 52_000)
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        assertNull(LeadStore(prefs()).placedInMs(song))
    }

    /** What plays put [atMs] in, a little before lines are sung, and one more while heard there, as music alone. */
    private fun musicAloneAgain(phone: FakePlayback, voice: NoVoice, atMs: Long) {
        TimingLog.clear()
        composeRule.runOnIdle {
            voice.answers = voice.hears + 1
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected something playing" }.copy(clock = PlaybackClock(atMs, SystemClock.elapsedRealtime()))
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20))
        waitUntil(TIMEOUT_MS) { "sung nothing to place" in TimingLog.lastMinute() }
        composeRule.waitForIdle()
    }

    /**
     * Issue #689: the speech model heard a sung while as music alone before the video's lead was known, and the lines
     * stayed dark for a minute, though every fingerprint put the song where the words are timed, in a recording as long
     * as theirs, [lengthMs]. One of another length may be another take, with more before the song than the one they're
     * timed for: there they're still [doubted] once the lead is known. Then the test goes on [after].
     */
    private fun musicAloneHeardWithALeadFrom(lengthMs: Long, doubted: Boolean, after: (FakePlayback, NoVoice) -> Unit = { _, _ -> }) {
        val realSinging = MainActivity.singingFactory
        // One while heard, as music alone: the next takes as long as a while does on the phone, past the lead.
        val voice = NoVoice(answers = 1)
        MainActivity.singingFactory = { _, _ -> voice }
        try {
            val hearing = FakeHearing()
            // Lines sung after where the song's placed, enough of them to be heard for.
            val phone = videoWithWords(hearing, synced = "[00:00.00] Demo one\\n[00:10.00] Demo two\\n[00:30.00] Sing to me tonight\\n[00:33.00] Under the bright stars\\n[00:36.00] Hold the morning light")
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
            val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
            // Two hearings are too few to know the lead by.
            hearIntro(phone, hearing, 0..1, lengthMs = lengthMs)
            waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
            assertNull(LeadStore(prefs()).load(song))
            // The singing's heard where the next lines are sung, some seconds on, as music alone: no line's shown sung.
            TimingLog.clear()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20))
            waitUntil(TIMEOUT_MS) { "sung nothing to place" in TimingLog.lastMinute() }
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.timingKnown == false }
            // The third, where the video is now, puts the song where the words are timed.
            composeRule.runOnIdle {
                val at = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime())
                hearing.song("Demo", (at - 10_000) / 1000.0, lengthMs = lengthMs)
            }
            waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null }
            composeRule.waitForIdle()
            assertEquals(TimingLog.lastMinute(), !doubted, controllerModel().uiState.following?.timingKnown)
            after(phone, voice)
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun aVideoWhoseExtraIsAfterTheSongIsLinedUpWhereItStarts() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        // Ten seconds longer than the words' take, all of it at the end: the song starts where the video does.
        hearIntro(phone, hearing, 0..2, leadMs = 0)
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in -1_000..1_000)
        assertTrue(controllerModel().uiState.following.toString(), controllerModel().uiState.following?.timingKnown == true)
    }

    @Test
    fun aMusicAppPlayingAnotherReleaseThanTheWordsAreTimedForIsHeardAndLinedUp() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        // The release is heard, though its app says where it is, and meanwhile the words aren't offered to put in time by hand.
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        composeRule.waitForIdle()
        assertFalse(controllerModel().uiState.lyricsOffTake)
        assertFalse(shown(string(R.string.lyrics_sync_hint)))
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 9_000..11_000)
        assertFalse(controllerModel().uiState.lyricsOffTake)
        // The words follow the app, ten seconds behind it, and a line tapped is played where the release has it.
        val following = checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }
        assertTrue(following.toString(), following.clock.positionAt(SystemClock.elapsedRealtime()) in 20_000..24_000)
        composeRule.onNodeWithText("Demo two").performClick()
        assertTrue(phone.seeks.last() in 19_000..21_000)
        // Opened again, the release is lined up at once, with no listening.
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        assertEquals(3, hearing.listens)
        assertFalse(controllerModel().uiState.lyricsOffTake)
    }

    @Test
    fun anotherReleaseLinedUpByEarAgainBackInSightIsNotOfferedToPutInTimeByHandMeanwhile() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Out of sight, the listening stops, and the app going on finds the words timed for another release.
        composeRule.runOnIdle {
            controllerModel().pauseListeningAlong()
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(14_000, SystemClock.elapsedRealtime()))
        }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsOffTake }
        // Back in sight, it's heard again, and meanwhile not offered.
        composeRule.runOnIdle {
            controllerModel().resumeListeningAlong()
            assertFalse(controllerModel().uiState.lyricsOffTake)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertFalse(controllerModel().uiState.lyricsOffTake)
    }

    @Test
    fun theReleaseTheWordsAreTimedForTeachesHowFarShazamsPlaceIsFromTheirs() {
        val hearing = FakeHearing()
        // As long as the words' take: where the app is, is where the words are.
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        // Shazam matches it to a recording twenty seconds ahead of it, as one with a longer intro.
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime()))
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = "longer")
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") != null && !controllerModel().uiState.listeningAlong }
        assertTrue(checkNotNull(ShazamGapStore(prefs()).load(52_000, "longer")) { "Expected ShazamGapStore(prefs()).load(52_000, \"longer\") to be non-null" } in -21_000..-19_000)
        // Nothing to line up, the app's place stays the words'.
        assertNull(LeadStore(prefs()).load(song))
        assertTrue(controllerModel().uiState.following.toString(), controllerModel().uiState.following?.timingKnown == true)
        // Learnt, it isn't listened for again.
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        assertEquals(3, hearing.listens)
        assertFalse(controllerModel().uiState.listeningAlong)
    }

    @Test
    fun listeningStartedOnlyToLearnShazamsGapStopsOnceItsLearnt() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime()))
                // Listened on, it would ask what's playing nearby, as the app no longer answers at once, again and again.
                if (index == 2) phone.onThePhone = null
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = "longer")
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") != null }
        composeRule.waitForIdle()
        assertEquals(3, hearing.listens)
        assertFalse(controllerModel().uiState.listeningAlong)
    }

    @Test
    fun hearingsShazamMatchedToAnotherRecordingDoNotAddUpToItsGap() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Three agreeing hearings, but the last matched to another recording, which has a gap of its own.
        for ((index, match) in listOf("longer", "longer", "other").withIndex()) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime()))
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = match)
            }
            waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        assertNull(ShazamGapStore(prefs()).load(52_000, "other"))
        assertNull(ShazamGapStore(prefs()).load(52_000, "longer"))
        assertTrue(controllerModel().uiState.listeningAlong)
    }

    @Test
    fun listeningAlongAskedForGoesOnOnceShazamsGapIsLearnt() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000, permission = false)
        allowMicrophone()
        composeRule.runOnIdle { controllerModel().listenAlong() }
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime()))
                // Learnt, it asks what's playing nearby, not the app, which would answer at once, again and again, with no pause between.
                if (index == 2) phone.onThePhone = null
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = "longer")
            }
            waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        assertNotNull(ShazamGapStore(prefs()).load(52_000, "longer"))
        assertTrue(controllerModel().uiState.listeningAlong)
        // What it learnt goes in the timing log for a report about the timing.
        assertTrue(TimingLog.lastMinute(), Regex("gap -?\\d+ to match longer").containsMatchIn(TimingLog.lastMinute()))
    }

    @Test
    fun skewedHearingsDoNotTeachShazamsGap() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000, permission = false)
        allowMicrophone()
        composeRule.runOnIdle { controllerModel().listenAlong() }
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        phone.onThePhone = null
        var expectedListens = 1
        fun sendThree(matchId: String, speed: Float) {
            for (index in 0..2) {
                composeRule.runOnIdle {
                    val position = 2_000L + index * 10_000
                    phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime()))
                    hearing.song("Demo", (position + 20_000) / 1000.0, matchId = matchId, speed = speed)
                }
                expectedListens++
                waitUntil(TIMEOUT_MS) { hearing.listens == expectedListens }
            }
        }
        // Skewed hearings at or beyond MIN_SKEW (faster or slower) must not write a drifting gap to ShazamGapStore.
        sendThree("faster", 1f + MainViewModel.MIN_SKEW)
        assertNull(ShazamGapStore(prefs()).load(52_000, "faster"))
        sendThree("slower", 1f - MainViewModel.MIN_SKEW)
        assertNull(ShazamGapStore(prefs()).load(52_000, "slower"))
        // Just under MIN_SKEW is treated as normal speed and still saves the gap.
        sendThree("normal", Math.nextDown(1f + MainViewModel.MIN_SKEW))
        val saved = ShazamGapStore(prefs()).load(52_000, "normal")
        assertTrue(saved.toString(), saved != null && saved in -21_000..-19_000)
    }

    @Test
    fun spedUpPlayerAtMatchingShazamSpeedStillTeachesShazamsGap() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false, durationMs = 52_000, speed = 1.5f)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Player runs at 1.5x and Shazam hears 1.5x too: relative skew is 0, so the gap is still learnt.
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position, SystemClock.elapsedRealtime(), speed = 1.5f))
                if (index == 2) phone.onThePhone = null
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = "sped", speed = 1.5f)
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "sped") != null && !controllerModel().uiState.listeningAlong }
        val saved = ShazamGapStore(prefs()).load(52_000, "sped")
        assertTrue(saved.toString(), saved != null && saved in -21_000..-19_000)
    }

    /** Controlled singing stub whose single window returns when [deliver] completes. */
    private class ScriptedSinging(
        private val deliver: suspend (first: (suspend (Sung) -> Boolean)?) -> Sung?,
    ) : SingingHearing {
        override val missesModel = false
        override val heardNoSound = false
        override suspend fun fetchModel() = true
        override suspend fun fetchModelIfAllowed() = false

        override suspend fun hear(
            language: String?,
            readings: (suspend (Sung) -> ReadingWindow?)?,
            align: (suspend (Sung) -> AlignmentWindow?)?,
            first: (suspend (Sung) -> Boolean)?,
        ): Sung? = deliver(first)?.also { readings?.invoke(it).let {} }
    }

    /** Controlled overlapping singing stub whose single window returns when [deliver] completes. */
    private class ScriptedOverlappingSinging(
        private val deliver: suspend (first: (suspend (Sung) -> Boolean)?) -> Sung?,
    ) : OverlappingSingingHearing {
        override val missesModel = false
        override val heardNoSound = false
        override suspend fun fetchModel() = true
        override suspend fun fetchModelIfAllowed() = false

        override suspend fun hear(
            language: String?,
            readings: (suspend (Sung) -> ReadingWindow?)?,
            align: (suspend (Sung) -> AlignmentWindow?)?,
            first: (suspend (Sung) -> Boolean)?,
        ): Sung? = deliver(first)?.also { readings?.invoke(it).let {} }

        override suspend fun capture(
            language: String?,
            first: (suspend (Sung) -> Boolean)?,
        ): RecordedSinging? {
            val sung = deliver(first) ?: return null
            return object : RecordedSinging {
                override val startedAtMs = sung.startedAtMs
                override suspend fun decode(
                    language: String?,
                    readings: (suspend (Sung) -> ReadingWindow?)?,
                    align: (suspend (Sung) -> AlignmentWindow?)?,
                ): Sung = sung.also { readings?.invoke(it).let {} }
            }
        }
    }

    private val arbitrationSynced =
        "[00:00.00] Demo one\\n[00:13.50] Sing to me tonight\\n[00:16.50] Under the yellow moon\\n[00:19.50] Every river finds the sea\\n[00:22.50] Hold the morning light"

    private fun sungLines(startedAt: Long, fromMs: Long, shiftMs: Long): Sung {
        val texts = listOf("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "Hold the morning light")
        val times = listOf(13_500L, 16_500L, 19_500L, 22_500L)
        return Sung(
            startedAt,
            texts.flatMapIndexed { index, line ->
                line.split(' ').mapIndexed { word, text ->
                    HeardWord(text, times[index] + shiftMs + SungAlignment.HEARD_LATE_MS + word * 200L - fromMs)
                }
            }.filter { it.atMs >= 0 },
        )
    }

    /** Sends three Shazam hearings 4 s apart on a smoothly advancing player clock with [offsetAheadMs] above player time. */
    private fun sendSmoothHearings(
        phone: FakePlayback,
        hearing: FakeHearing,
        matchId: String,
        offsetAheadMs: Long,
        stopOnLast: Boolean = true,
        speed: Float = 1f,
    ) {
        val main = shadowOf(Looper.getMainLooper())
        val start = hearing.listens
        for (index in 0..2) {
            if (index > 0) main.idleFor(java.time.Duration.ofSeconds(4))
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                if (stopOnLast && index == 2) phone.onThePhone = null
                hearing.song("Demo", (appPos + offsetAheadMs) / 1000.0, matchId = matchId, speed = speed)
            }
            if (index < 2) {
                main.idleFor(java.time.Duration.ofSeconds(5))
                waitUntil(TIMEOUT_MS) { hearing.listens == start + index + 1 }
            }
        }
    }

    @Test
    fun playerClockLagOnNonVideoMorpheIsNotSavedAsShazamGapAndAdjustsClockViaLeadTaken() {
        val realSinging = MainActivity.singingFactory
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sungCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (sungCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    gate.await()
                    sungLines(capturedAt, capturedFrom, shiftMs = -900L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(
                hearing,
                video = false,
                durationMs = 52_000,
                synced = arbitrationSynced,
                appPackage = "app.morphe.android.apps.youtube.music",
            )
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && sungCalls == 1 }
            val song = checkNotNull(controllerModel().uiState.lyricsFor)
            // Player clock lags real audio by 900 ms (Shazam hears +900 ms ahead of app.clock).
            // Using 900 ms also kills `shift -= lag` -> `shift += lag` (-1800 ms < WORDS_OFF_MS would shift lyricLines),
            // and speed = 1.002f (< MIN_SKEW) populates leadSpeeds so asserting speed == 1f kills removing leadSpeeds.clear().
            sendSmoothHearings(phone, hearing, matchId = "lagged", offsetAheadMs = 900L, speed = 1.002f)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            // Held in memory until singing arbitrates: NOT saved to ShazamGapStore.
            assertNull(ShazamGapStore(prefs()).load(52_000, "lagged"))
            assertTrue(TimingLog.lastMinute(), "held for singing" in TimingLog.lastMinute())
            // Singing hears -900 ms lag on the same smoothly playing clock.
            gate.complete(Unit)
            waitUntil(TIMEOUT_MS) {
                val at = SystemClock.elapsedRealtime()
                val shownPos = controllerModel().uiState.following?.clock?.positionAt(at) ?: 0L
                val rawPos = phone.playing.value?.clock?.positionAt(at) ?: 0L
                shownPos - rawPos in 700L..1_100L
            }
            // Player lag confirmed: ShazamGapStore, LeadStore, LyricsSyncStore, speed, and displayed lines stay clean.
            assertNull(ShazamGapStore(prefs()).load(52_000, "lagged"))
            assertNull(LeadStore(prefs()).load(song))
            assertEquals(1f, checkNotNull(controllerModel().uiState.following).clock.speed)
            assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(song, SyncedLyrics.parse(arbitrationSynced.replace("\\n", "\n"))))
            assertEquals(13_500L, controllerModel().uiState.lyricLines[1].timeMs)
            val log = TimingLog.lastMinute()
            assertTrue(log, "player lag" in log && "confirmed by singing" in log)
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun genuineOneSecondShazamIntroGapSavesOnceSingingConfirmsAccuratePlayerClock() {
        val realSinging = MainActivity.singingFactory
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sungCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (sungCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    gate.await()
                    sungLines(capturedAt, capturedFrom, shiftMs = 0L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && sungCalls == 1 }
            // Shazam's matched recording has a genuine 1 s longer intro than this release.
            sendSmoothHearings(phone, hearing, matchId = "intro1s", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            assertNull(ShazamGapStore(prefs()).load(52_000, "intro1s"))
            // Singing confirms the player clock is accurate (shift = 0 ms) -> genuine -1 s Shazam gap is saved.
            gate.complete(Unit)
            waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "intro1s") != null }
            val saved = checkNotNull(ShazamGapStore(prefs()).load(52_000, "intro1s"))
            assertTrue(saved.toString(), saved in -1_200L..-800L)
            assertTrue(TimingLog.lastMinute(), "to match intro1s confirmed by singing" in TimingLog.lastMinute())
            composeRule.runOnIdle {
                val at = SystemClock.elapsedRealtime()
                val shownPos = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                val rawPos = checkNotNull(phone.playing.value).clock.positionAt(at)
                assertTrue("Expected unshifted clock: shown=$shownPos raw=$rawPos", kotlin.math.abs(shownPos - rawPos) < 200L)
            }
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun earlySingingCheckResolvesHeldPlayerLagAndOffTakeSingingDiscardsHeldGap() {
        val realSinging = MainActivity.singingFactory
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val afterFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sungCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { first ->
                    if (sungCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    gate.await()
                    // Lag is -1_000 ms while singing hears -700 ms -> residual +300 ms must shift line 1 to 13_800 ms right in first().
                    val sung = sungLines(capturedAt, capturedFrom, shiftMs = -700L)
                    first?.invoke(sung)
                    firstDone.complete(Unit)
                    afterFirst.await()
                    sung
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && sungCalls == 1 }
            sendSmoothHearings(phone, hearing, matchId = "earlylag", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            // While pendingGap is held, learnsGap must return false so listening again does not overwrite pendingGap.
            composeRule.runOnIdle { controllerModel().listenAlong() }
            waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                hearing.song("Demo", (appPos + 1_000L) / 1000.0, matchId = "earlylag")
                controllerModel().listenAlong()
            }
            gate.complete(Unit)
            waitUntil(TIMEOUT_MS) { firstDone.isCompleted }
            composeRule.runOnIdle {
                val at = SystemClock.elapsedRealtime()
                val shownPos = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                val rawPos = checkNotNull(phone.playing.value).clock.positionAt(at)
                assertTrue("Expected +1 s player lag: shown=$shownPos raw=$rawPos", shownPos - rawPos in 800L..1_200L)
                // Kills `shift - adjusted.first` -> `shift + adjusted.first` (-1_700 ms) and removing `placeHeard(...)`.
                assertEquals(13_800L, controllerModel().uiState.lyricLines[1].timeMs)
            }
            afterFirst.complete(Unit)
            composeRule.waitForIdle()
            assertNull(ShazamGapStore(prefs()).load(52_000, "earlylag"))
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Overlapping singing early check also resolves held player lag and updates active playing clock.
        controller?.destroyAndSettle()
        val overlapGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val overlapFirstDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        var overlapCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedOverlappingSinging { first ->
                    if (overlapCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    overlapGate.await()
                    val sung = sungLines(capturedAt, capturedFrom, shiftMs = -1_000L)
                    first?.invoke(sung)
                    overlapFirstDone.complete(Unit)
                    sung
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && overlapCalls == 1 }
            sendSmoothHearings(phone, hearing, matchId = "overlaplag", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            overlapGate.complete(Unit)
            waitUntil(TIMEOUT_MS) { overlapFirstDone.isCompleted }
            composeRule.runOnIdle {
                val at = SystemClock.elapsedRealtime()
                val shownPos = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                val rawPos = checkNotNull(phone.playing.value).clock.positionAt(at)
                assertTrue("Expected +1 s player lag on overlapping path: shown=$shownPos raw=$rawPos", shownPos - rawPos in 800L..1_200L)
            }
            assertNull(ShazamGapStore(prefs()).load(52_000, "overlaplag"))
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Held gap is discarded when singing shows the lyrics sheet itself is far off (>= WORDS_OFF_MS).
        controller?.destroyAndSettle()
        val discardGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var discardCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (discardCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    discardGate.await()
                    sungLines(capturedAt, capturedFrom, shiftMs = -3_000L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && discardCalls == 1 }
            sendSmoothHearings(phone, hearing, matchId = "offtake", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            discardGate.complete(Unit)
            waitUntil(TIMEOUT_MS) { "discarded by singing" in TimingLog.lastMinute() }
            assertNull(ShazamGapStore(prefs()).load(52_000, "offtake"))
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun singingBeforeShazamBlocksPlayerLagAndDiscardsOffTakeGap() {
        val realSinging = MainActivity.singingFactory
        for ((matchId, singingShiftMs, expectedLog) in listOf(
            Triple("singlag", -1_000L, "player lag"),
            Triple("singoff", -3_000L, "discarded against singing"),
        )) {
            controller?.destroyAndSettle()
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            var sungCalls = 0
            try {
                MainActivity.singingFactory = { _, _ ->
                    ScriptedSinging { _ ->
                        if (sungCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                        val capturedAt = SystemClock.elapsedRealtime()
                        val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                        gate.await()
                        sungLines(capturedAt, capturedFrom, shiftMs = singingShiftMs)
                    }
                }
                val hearing = FakeHearing()
                val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
                waitUntil(TIMEOUT_MS) { hearing.listens == 1 && sungCalls == 1 }
                gate.complete(Unit)
                composeRule.waitForIdle()
                sendSmoothHearings(phone, hearing, matchId = matchId, offsetAheadMs = 1_000L)
                waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
                assertNull(matchId, ShazamGapStore(prefs()).load(52_000, matchId))
                assertTrue(TimingLog.lastMinute(), expectedLog in TimingLog.lastMinute())
            } finally {
                MainActivity.singingFactory = realSinging
            }
        }
    }

    @Test
    fun adjustedOrRestartedPlayDoesNotPoisonShazamGapAndUnnamedAudioDoesNotKeepLead() {
        val realSinging = MainActivity.singingFactory
        val window1 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val window2 = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sungCalls = 0
        val twoWindowSynced = arbitrationSynced +
            "\\n[00:35.00] Follow the road again\\n[00:38.00] Over the silver ridge\\n[00:41.00] Into the quiet dawn"
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    val call = sungCalls++
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    when (call) {
                        0 -> {
                            window1.await()
                            // Window 1 hears -1 s lag on raw lines (writes heardPoints on unconfirmed clock).
                            sungLines(capturedAt, capturedFrom, shiftMs = -1_000L)
                        }
                        1 -> {
                            window2.await()
                            // Window 2 hears 0 ms against already-shifted shown lines (34s/37s/40s): must NOT overwrite singingShiftMs to 0!
                            val texts = listOf("Follow the road again", "Over the silver ridge", "Into the quiet dawn")
                            val times = listOf(35_000L, 38_000L, 41_000L)
                            Sung(
                                capturedAt,
                                texts.flatMapIndexed { index, line ->
                                    line.split(' ').mapIndexed { word, text ->
                                        HeardWord(text, times[index] - 1_000L + SungAlignment.HEARD_LATE_MS + word * 200L - capturedFrom)
                                    }
                                }.filter { it.atMs >= 0 },
                            )
                        }
                        else -> kotlinx.coroutines.awaitCancellation()
                    }
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = twoWindowSynced)
            // videoWithWords starts at positionMs = 12_000 (clockSure == false), so Window 1 writes heardPoints.
            waitUntil(TIMEOUT_MS) { sungCalls >= 1 }
            window1.complete(Unit)
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricLines[1].timeMs == 12_500L }
            // Advance clock so Window 2 runs after heardTo (~32 s).
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofSeconds(22))
            waitUntil(TIMEOUT_MS) { sungCalls >= 2 }
            window2.complete(Unit)
            composeRule.waitForIdle()
            // Shazam now finishes with +1 s offset: singingShiftMs must still be -1 s (not overwritten to 0 by Window 2).
            sendSmoothHearings(phone, hearing, matchId = "multiwin", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            assertNull(ShazamGapStore(prefs()).load(52_000, "multiwin"))
            // Restarting the same play from 0:00 (jumped == true) clears stale singingShiftMs so a fresh Shazam offset holds instead of using it.
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 0L, atMs = now, playing = true),
                )
            }
            composeRule.waitForIdle()
            val afterRestartAt = SystemClock.elapsedRealtime()
            composeRule.runOnIdle { controllerModel().listenAlong() }
            waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
            sendSmoothHearings(phone, hearing, matchId = "postrestart", offsetAheadMs = 1_000L, stopOnLast = false)
            assertNull(ShazamGapStore(prefs()).load(52_000, "postrestart"))
            assertTrue(TimingLog.lastMinute(), "to match postrestart held for singing" in TimingLog.lastMinute())
            assertTrue(afterRestartAt > 0L)
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun restartAndSeekClearHeldGapStaleSingingShiftAndTransientPlayerLag() {
        // Finding 2 & 4: (a) Restart from 0:00 while clockSure == true and heardPoints.isEmpty() clears pendingGap so
        // Play 2's accurate 0 ms singing does NOT save Play 1's stale -1 s lag into ShazamGapStore;
        // (b) Restart clears transient appLeadMs on same-length non-video playback back to raw player clock;
        // (c) Mid-song seek clears stale singingShiftMs so subsequent Shazam offset holds instead of using it.
        val realSinging = MainActivity.singingFactory

        // Part A: Play 1 starts from 0:00 (clockSure == true), holds pendingGap, then restarts from 0:00 before Play 2 sings 0 ms.
        val play1Gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val play2Gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var callsA = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    val call = callsA++
                    val at = SystemClock.elapsedRealtime()
                    val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                    when (call) {
                        0 -> {
                            play1Gate.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        1 -> {
                            play2Gate.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        else -> kotlinx.coroutines.awaitCancellation()
                    }
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            // Start Play 1 cleanly from 0:00 so clockSure == true and heardPoints is empty.
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 0L, atMs = now, playing = true),
                )
            }
            composeRule.waitForIdle()
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofSeconds(13))
            waitUntil(TIMEOUT_MS) { hearing.listens >= 1 && callsA >= 1 }
            // Hold pendingGap = -1 s on Play 1 (clockSure == true, heardPoints.isEmpty()).
            sendSmoothHearings(phone, hearing, matchId = "stalehold", offsetAheadMs = 1_000L, stopOnLast = false)
            waitUntil(TIMEOUT_MS) { "to match stalehold held for singing" in TimingLog.lastMinute() }
            // User restarts to 0:00 (jumped == true while clockSure == true && heardPoints.isEmpty()): must clear pendingGap!
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 0L, atMs = now, playing = true),
                )
            }
            play1Gate.complete(Unit)
            composeRule.waitForIdle()
            // Next steady tick from Play 2 starts singing for Play 2 after Play 1's stale job exited.
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 100L, atMs = now, playing = true),
                )
            }
            main.idleFor(java.time.Duration.ofSeconds(13))
            waitUntil(TIMEOUT_MS) { callsA >= 2 }
            play2Gate.complete(Unit)
            composeRule.waitForIdle()
            // Because pendingGap was cleared on restart, accurate 0 ms singing on Play 2 must NOT save stalehold to ShazamGapStore.
            assertNull(ShazamGapStore(prefs()).load(52_000, "stalehold"))
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Part B: Apply transient PlayerLag (-1 s), then restart to 0:00 -> clears appLeadMs back to raw player clock.
        controller?.destroyAndSettle()
        prefs().edit().clear().commit()
        val lagGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var callsB = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (callsB++ > 0) kotlinx.coroutines.awaitCancellation()
                    val at = SystemClock.elapsedRealtime()
                    val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                    lagGate.await()
                    sungLines(at, from, shiftMs = -1_000L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && callsB == 1 }
            sendSmoothHearings(phone, hearing, matchId = "lagreset", offsetAheadMs = 1_000L, stopOnLast = false)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            lagGate.complete(Unit)
            waitUntil(TIMEOUT_MS) {
                val at = SystemClock.elapsedRealtime()
                val shownPos = controllerModel().uiState.following?.clock?.positionAt(at) ?: 0L
                val rawPos = phone.playing.value?.clock?.positionAt(at) ?: 0L
                shownPos - rawPos in 800L..1_200L
            }
            // Restart to 0:00 -> transient appLeadMs on same-length non-video must clear back to raw player clock!
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 0L, atMs = now, playing = true),
                )
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                val at = SystemClock.elapsedRealtime()
                val shownPos = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                val rawPos = checkNotNull(phone.playing.value).clock.positionAt(at)
                assertTrue("Expected transient appLeadMs cleared on restart: shown=$shownPos raw=$rawPos", kotlin.math.abs(shownPos - rawPos) < 200L)
            }
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Part C: Mid-song play (clockSure == false -> syncPoints stays empty) records singingShiftMs = -1 s,
        // then seeks to 25 s -> noteClock else-if(jumped) must clear singingShiftMs so Shazam holds instead of deciding PlayerLag.
        controller?.destroyAndSettle()
        prefs().edit().clear().commit()
        val shiftGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var callsC = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (callsC++ > 0) kotlinx.coroutines.awaitCancellation()
                    val at = SystemClock.elapsedRealtime()
                    val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                    shiftGate.await()
                    sungLines(at, from, shiftMs = -1_000L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && callsC == 1 }
            shiftGate.complete(Unit)
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricLines[1].timeMs == 12_500L }
            // Seek to 25 s (starts == false, jumped == true): clears singingShiftMs!
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 25_000L, atMs = now, playing = true),
                )
            }
            composeRule.waitForIdle()
            sendSmoothHearings(phone, hearing, matchId = "postseek", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            assertNull(ShazamGapStore(prefs()).load(52_000, "postseek"))
            assertTrue(TimingLog.lastMinute(), "to match postseek held for singing" in TimingLog.lastMinute())
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Part D: Play 1 records 2 lagged (-1000 ms) Shazam hearings with matchId = "samegap", then restarts to 0:00
        // (resetPlayHearing) on an accurate 0 ms clock; 1 accurate hearing for the SAME matchId + accurate singing must
        // NOT combine with Play 1's stale gapTiming points to save -1000 ms into ShazamGapStore.
        controller?.destroyAndSettle()
        prefs().edit().clear().commit()
        val restartGapGate1 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val restartGapGate2 = kotlinx.coroutines.CompletableDeferred<Unit>()
        var callsD = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    val call = callsD++
                    val at = SystemClock.elapsedRealtime()
                    val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                    when (call) {
                        0 -> {
                            restartGapGate1.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        1 -> {
                            restartGapGate2.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        else -> kotlinx.coroutines.awaitCancellation()
                    }
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && callsD == 1 }
            val main = shadowOf(Looper.getMainLooper())
            // Two lagged (-1000 ms) hearings on Play 1 (span >= 8 s, not yet 3 points so pendingGap is still null).
            for (index in 0..1) {
                if (index > 0) main.idleFor(java.time.Duration.ofSeconds(4))
                composeRule.runOnIdle {
                    val now = SystemClock.elapsedRealtime()
                    val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                    hearing.song("Demo", (appPos + 1_000L) / 1000.0, matchId = "samegap")
                }
                main.idleFor(java.time.Duration.ofSeconds(5))
                waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
            }
            // Restart Play 2 from 0:00 -> resetPlayHearing must clear gapTiming and gapMatch!
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                phone.playing.value = checkNotNull(phone.playing.value).copy(
                    clock = PlaybackClock(positionMs = 0L, atMs = now, playing = true),
                )
            }
            restartGapGate1.complete(Unit)
            composeRule.waitForIdle()
            main.idleFor(java.time.Duration.ofSeconds(4))
            // Send 1 accurate (0 ms) hearing for the SAME matchId on Play 2.
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                phone.onThePhone = null
                hearing.song("Demo", appPos / 1000.0, matchId = "samegap")
            }
            main.idleFor(java.time.Duration.ofSeconds(10))
            waitUntil(TIMEOUT_MS) { callsD >= 2 }
            restartGapGate2.complete(Unit)
            composeRule.waitForIdle()
            assertNull(ShazamGapStore(prefs()).load(52_000, "samegap"))
            assertFalse(TimingLog.lastMinute(), "to match samegap held for singing" in TimingLog.lastMinute())
        } finally {
            MainActivity.singingFactory = realSinging
        }

        // Part E: Same stale gapTiming scenario across an app switch (switchedPlay -> newPlay).
        controller?.destroyAndSettle()
        prefs().edit().clear().commit()
        val switchGapGate1 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val switchGapGate2 = kotlinx.coroutines.CompletableDeferred<Unit>()
        var callsE = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    val call = callsE++
                    val at = SystemClock.elapsedRealtime()
                    val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                    when (call) {
                        0 -> {
                            switchGapGate1.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        1 -> {
                            switchGapGate2.await()
                            sungLines(at, from, shiftMs = 0L)
                        }
                        else -> kotlinx.coroutines.awaitCancellation()
                    }
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(hearing, video = false, durationMs = 52_000, synced = arbitrationSynced)
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && callsE == 1 }
            val main = shadowOf(Looper.getMainLooper())
            for (index in 0..1) {
                if (index > 0) main.idleFor(java.time.Duration.ofSeconds(4))
                composeRule.runOnIdle {
                    val now = SystemClock.elapsedRealtime()
                    val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                    hearing.song("Demo", (appPos + 1_000L) / 1000.0, matchId = "switchgap")
                }
                main.idleFor(java.time.Duration.ofSeconds(5))
                waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
            }
            // Switch to another music app playing the same song mid-song (12 s, so starts == false and ONLY newPlay()
            // clears gapTiming/gapMatch, not noteClock's restart branch). Waiting 6 s puts Hearing 3 at ~18 s (>4 s clear
            // of both Hearing 1 at ~13 s and Hearing 2 at ~22 s) so LeadTiming's 3 s dedup guard cannot mask a missing reset.
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                val cur = checkNotNull(phone.playing.value)
                phone.playing.value = cur.copy(
                    appPackage = "com.other.music",
                    session = cur.session + 1,
                    clock = PlaybackClock(positionMs = 12_000L, atMs = now, playing = true),
                )
            }
            switchGapGate1.complete(Unit)
            composeRule.waitForIdle()
            main.idleFor(java.time.Duration.ofSeconds(6))
            waitUntil(TIMEOUT_MS) { hearing.listens >= 4 }
            composeRule.runOnIdle {
                val now = SystemClock.elapsedRealtime()
                val appPos = checkNotNull(phone.playing.value).clock.positionAt(now)
                phone.onThePhone = null
                hearing.song("Demo", appPos / 1000.0, matchId = "switchgap")
            }
            composeRule.waitForIdle()
            waitUntil(TIMEOUT_MS) { callsE >= 2 }
            switchGapGate2.complete(Unit)
            composeRule.waitForIdle()
            assertNull(ShazamGapStore(prefs()).load(52_000, "switchgap"))
            assertFalse(TimingLog.lastMinute(), "to match switchgap held for singing" in TimingLog.lastMinute())
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun unnamedNonVideoRecordingWithPlayerLagDoesNotPersistLeadWhenNamedLater() {
        val realSinging = MainActivity.singingFactory
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sungCalls = 0
        try {
            MainActivity.singingFactory = { _, _ ->
                ScriptedSinging { _ ->
                    if (sungCalls++ > 0) kotlinx.coroutines.awaitCancellation()
                    val capturedAt = SystemClock.elapsedRealtime()
                    val capturedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(capturedAt)
                    gate.await()
                    sungLines(capturedAt, capturedFrom, shiftMs = -1_000L)
                }
            }
            val hearing = FakeHearing()
            val phone = videoWithWords(
                hearing,
                video = false,
                durationMs = 52_000,
                synced = arbitrationSynced,
                recording = null,
                opened = null,
            )
            waitUntil(TIMEOUT_MS) { hearing.listens == 1 && sungCalls == 1 }
            val song = checkNotNull(controllerModel().uiState.lyricsFor)
            sendSmoothHearings(phone, hearing, matchId = "unnamedlag", offsetAheadMs = 1_000L)
            waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
            gate.complete(Unit)
            waitUntil(TIMEOUT_MS) {
                val at = SystemClock.elapsedRealtime()
                val shownPos = controllerModel().uiState.following?.clock?.positionAt(at) ?: 0L
                val rawPos = phone.playing.value?.clock?.positionAt(at) ?: 0L
                shownPos - rawPos in 800L..1_200L
            }
            // Now the non-video player names its recording: needsLead(playing) is false so LeadStore must stay empty.
            composeRule.runOnIdle {
                phone.playing.value = checkNotNull(phone.playing.value).copy(recording = "named-audio")
            }
            composeRule.waitForIdle()
            assertNull(LeadStore(prefs()).load(song))
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    @Test
    fun playerLagClearsEarlierUnconfirmedWhilesFromCorroboration() {
        // Both the early and full decode must forget unconfirmed words when the player clock changes.
        val realSinging = MainActivity.singingFactory
        val corrLines = listOf(
            0L to "Demo one",
            13_500L to "Sing to me tonight",
            16_500L to "Under the yellow moon",
            19_500L to "Every river finds the sea",
            22_500L to "Hold the morning light",
            36_000L to "Silver bells ring softly",
            39_000L to "Across the quiet valley",
            42_000L to "Golden lanterns glow tonight",
            45_000L to "Until the morning breaks",
            50_000L to "Waves roll past the harbor",
            53_000L to "Stars fade in the east",
            56_000L to "Lanterns line the shore",
            59_000L to "Shadows leave the sand",
            62_000L to "Daylight meets the bay",
        )
        val corrSynced = corrLines.joinToString("\\n") { (ms, text) ->
            val secs = ms / 1000
            val hundredths = (ms % 1000) / 10
            "[%02d:%02d.%02d] %s".format(java.util.Locale.US, secs / 60, secs % 60, hundredths, text)
        }
        fun partialWords(firstLine: Int, startedAt: Long, fromMs: Long): Sung =
            Sung(
                startedAt,
                (firstLine..(firstLine + 1)).flatMap { idx ->
                    val (lineMs, text) = corrLines[idx]
                    text.split(' ').take(3).mapIndexed { i, word ->
                        HeardWord(word, lineMs + 12_000L + SungAlignment.HEARD_LATE_MS + i * 200L - fromMs)
                    }
                }.filter { it.atMs in 0 until SingingListener.SECONDS * 1_000L },
            )

        // The third capture can start as soon as the second ends (53.225 s on CI) or near the next line.
        // Each fragment must need the other to establish the 12 s shift.
        val lines = corrLines.map { (ms, text) -> LyricLine(ms, text) }
        val firstWindow = partialWords(1, 12_000L, 12_000L)
        assertNull(SungAlignment.shiftMs(firstWindow, { it }, lines))
        for (start in listOf(53_225L, 58_500L)) {
            val thirdWindow = partialWords(11, start, start)
            assertEquals("Third capture at $start ms", 6, thirdWindow.words.size)
            assertNull(SungAlignment.shiftMs(thirdWindow, { it }, lines))
            assertEquals(12_000L, SungAlignment.corroboratedMs(firstWindow, { it }, thirdWindow, { it }, lines))
        }

        for (inEarly in listOf(false, true)) {
            controller?.destroyAndSettle()
            val w1 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val w2 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val w3 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val fragments = CopyOnWriteArrayList<Sung>()
            var calls = 0
            try {
                MainActivity.singingFactory = { _, _ ->
                    ScriptedSinging { first ->
                        val call = calls++
                        val at = SystemClock.elapsedRealtime()
                        val from = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                        when (call) {
                            0 -> {
                                w1.await()
                                // The first fragment alone leaves the 12 s shift unconfirmed.
                                partialWords(1, at, from).also { fragments += it }
                            }
                            1 -> {
                                w2.await()
                                // Window 2 (from ~34 s): hears -1 s player lag on lines 5..8 -> resolves held Shazam gap and clears `earlier`.
                                val sung = Sung(
                                    at,
                                    (5..8).flatMap { idx ->
                                        val (lineMs, text) = corrLines[idx]
                                        text.split(' ').mapIndexed { i, word ->
                                            HeardWord(word, lineMs - 1_000L + SungAlignment.HEARD_LATE_MS + i * 200L - from)
                                        }
                                    }.filter { it.atMs in 0 until SingingListener.SECONDS * 1_000L },
                                )
                                if (inEarly) {
                                    first?.invoke(sung)
                                    // Immediately return partial far-shifted words matching Window 1 (+12 s on shifted clock):
                                    // kills removing `earlier.clear()` inside `earlyCheck` before Window 2's full decode runs.
                                    val shiftedFrom = checkNotNull(controllerModel().uiState.following).clock.positionAt(at)
                                    partialWords(5, at, shiftedFrom).also { fragments += it }
                                } else {
                                    sung
                                }
                            }
                            2 -> {
                                w3.await()
                                // At 68.4–71.8 s all six words fit even when this capture starts at 53.225 s.
                                partialWords(11, at, from).also { fragments += it }
                            }
                            else -> kotlinx.coroutines.awaitCancellation()
                        }
                    }
                }
                val hearing = FakeHearing()
                val phone = videoWithWords(hearing, video = false, durationMs = 90_000, synced = corrSynced, lyricsSeconds = 90)
                waitUntil(TIMEOUT_MS) { hearing.listens == 1 && calls >= 1 }
                // Complete Window 1 (stores unconfirmed far while in `earlier`), then hold a 1 s Shazam gap.
                w1.complete(Unit)
                val main = shadowOf(Looper.getMainLooper())
                main.idleFor(java.time.Duration.ofSeconds(22))
                waitUntil(TIMEOUT_MS) { calls >= 2 }
                sendSmoothHearings(phone, hearing, matchId = "clrearlier$inEarly", offsetAheadMs = 1_000L)
                waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
                // Window 2 resolves PlayerLag (+1 s clock shift) and must clear `earlier`.
                w2.complete(Unit)
                waitUntil(TIMEOUT_MS) {
                    val now = SystemClock.elapsedRealtime()
                    val shownPos = controllerModel().uiState.following?.clock?.positionAt(now) ?: 0L
                    val rawPos = phone.playing.value?.clock?.positionAt(now) ?: 0L
                    shownPos - rawPos in 800L..1_200L
                }
                if (!inEarly) {
                    // Advance into Window 3 (~58.5 s on shifted clock) and deliver words that corroborate with Window 1 unless `earlier` was cleared.
                    main.idleFor(java.time.Duration.ofSeconds(12))
                    waitUntil(TIMEOUT_MS) { calls >= 3 }
                    w3.complete(Unit)
                }
                waitUntil(TIMEOUT_MS) { fragments.size >= 2 }
                assertEquals("inEarly=$inEarly fragments=$fragments", listOf(6, 6), fragments.map { it.words.size })
                composeRule.waitForIdle()
                // Outlier filtering can leave a line in place even when stale timing was saved.
                val state = controllerModel().uiState
                assertFalse("inEarly=$inEarly saved timing from before the clock correction", state.lyricsSynced)
                assertEquals("inEarly=$inEarly moved the lyrics after the clock correction", 13_500L, state.lyricLines[1].timeMs)
            } finally {
                MainActivity.singingFactory = realSinging
            }
        }
    }

    @Test
    fun anotherReleaseShazamMatchesToARecordingWithAKnownGapIsLinedUpByIt() {
        // Learnt on the release the words are timed for, which names it its own way: Shazam's recording is twenty seconds ahead of them.
        ShazamGapStore(prefs()).save(MusicMetadata("デモ - Demo", "Band"), 52_000, "longer", -20_000)
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        // This release is ten seconds ahead of the words, so thirty behind Shazam's place: not a lead it could
        // have, unless Shazam's gap is taken off.
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + 10_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", (position + 20_000) / 1000.0, matchId = "longer")
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 9_000..11_000)
    }

    /** A video with words on it, lined up by Shazam, whose recording is five seconds ahead of the words: learnt as the video's lead, not yet as Shazam's gap. */
    private fun videoLinedUpByShazam(): Pair<FakePlayback, MusicMetadata> {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        composeRule.runOnIdle { controllerModel().toggleSavedLine(1) }
        // The video is ten seconds ahead of the words, but Shazam's recording five ahead of them, which isn't known yet.
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + 10_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", (position + 5_000) / 1000.0, matchId = "longer")
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 4_000..6_000)
        return phone to song
    }

    @Test
    fun wordsPutInTimeByHandOnAVideoLinedUpByShazamTeachItsGapForEveryRelease() {
        val (phone, song) = videoLinedUpByShazam()
        val lines = SyncedLyrics.parse("[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three")
        // Ten seconds into the words, the second line is tapped as it's sung: the words were five seconds ahead.
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        // That's Shazam's gap, for any release it matches to that recording, and this video's lead put right, the line saved from it
        // too; nothing kept for this release alone.
        assertTrue(ShazamGapStore(prefs()).load(52_000, "longer").toString(), checkNotNull(ShazamGapStore(prefs()).load(52_000, "longer")) { "Expected ShazamGapStore(prefs()).load(52_000, \"longer\") to be non-null" } in -5_600..-4_400)
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 9_400..10_600)
        assertTrue(SavedLinesStore(prefs()).load().single().leadMs in 9_400..10_600)
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(song, lines))
        // Still, they were put in time by hand, kept so past leaving them, so one while heard off doesn't move them.
        assertTrue(LyricsSyncStore(prefs()).byHand(song, lines))
        assertFalse(controllerModel().uiState.lyricsOffTake)
        // Another line tapped after stretches the words from the one that moved them, for this release.
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(55_000, SystemClock.elapsedRealtime())) }
        composeRule.onNodeWithText("Demo three").performClick()
        waitUntil(TIMEOUT_MS) { LyricsSyncStore(prefs()).load(song, lines).isNotEmpty() }
        val points = LyricsSyncStore(prefs()).load(song, lines)
        assertEquals(SyncPoint(10_000, 10_000), points.first())
        assertEquals(40_000L, points.last().lineMs)
        assertTrue(points.toString(), points.last().songMs in 44_400..45_600)
        // Reset puts it all back as it was.
        click(string(R.string.lyrics_sync_reset))
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") == null }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 4_000..6_000)
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(song, lines))
    }

    /**
     * A video's lead moved by hand from 5 to 10 seconds, then put back by Reset once [next] plays the song instead, or
     * nothing does: it's kept put back for the video, and what plays now isn't followed by it.
     */
    private fun movedByHandThenReset(next: Following?) {
        val (phone, song) = videoLinedUpByShazam()
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value).copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        assertTrue(checkNotNull(LeadStore(prefs()).load(song)) in 9_400..10_600)
        composeRule.runOnIdle { phone.playing.value = next?.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { controllerModel().resetSync() }
        composeRule.waitForIdle()
        val kept = LeadStore(prefs()).load(song)
        val at = if (next != null) composeRule.runOnIdle { wordsAt() } else null
        val wrong = listOfNotNull(
            "the reset isn't kept for the first video: kept $kept".takeIf { kept !in 4_000L..6_000L },
            "the other app is followed by the first video's lead: at $at".takeIf { at != null && kotlin.math.abs(at - 20_000) > 1_000 },
        )
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    @Test
    fun aLeadMovedByHandAndResetOnceAnotherAppPlaysIsPutBackForTheFirstVideoAlone() =
        movedByHandThenReset(Following(PlaybackClock(0, 0), "NewPipe", canSeek = true, appPackage = NEWPIPE, video = true, durationMs = 90_000))

    @Test
    fun aLeadMovedByHandAndResetOnceTheAppStoppedIsKeptPutBack() = movedByHandThenReset(null)

    @Test
    fun aGapAsFarAsOneCanBeIsStillLearntByHand() {
        videoLinedUpByShazam()
        // Put a whole minute earlier by hand: as far off as Shazam's place can be believed to be.
        composeRule.runOnIdle { controllerModel().nudgeSync(-MainViewModel.MAX_GAP_MS) }
        assertEquals(MainViewModel.MAX_GAP_MS, ShazamGapStore(prefs()).load(52_000, "longer"))
    }

    @Test
    fun aGapMovedByHandOffersToReportByItselfAndTheOfferStaysOnceTheBarGoes() {
        val (phone, _) = videoLinedUpByShazam()
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") != null }
        // The gap moved, not the lines: a way to put the words in time by hand all the same.
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }, SyncedLyrics.parse("[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three")))
        assertEquals(setOf(SongProblem.TIMED_BY_HAND), controllerModel().uiState.reportOfferFor)
        // Owed at once, so it isn't lost if the app is killed before the words are left.
        assertTrue(prefs().getString("auto_reports_owed", "[]").orEmpty().contains("timed_by_hand"))
        click(string(R.string.lyrics_sync_done))
        composeRule.mainClock.advanceTimeBy(8_000)
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodes(hasText(string(R.string.auto_report_offer))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aGapMovedByHandAloneIsReportedAsTheWordsAreLeftWhenReportsAreAllowed() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        val (phone, _) = videoLinedUpByShazam()
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") != null }
        fun timedByHand() = fake.requestedUrls.indices.count { fake.requestedUrls[it] == ReportSender.URL && "timed_by_hand" in fake.requestBodies[it] }
        assertEquals(0, timedByHand())
        // No line was put in time, only Shazam's gap moved: that's words put in time by hand all the same.
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        waitUntil(TIMEOUT_MS) { timedByHand() == 1 }
    }

    @Test
    fun aGapMovedByTheArrowsOffersToReportByItselfAndTheOfferStaysOnceTheBarGoes() {
        val (phone, _) = videoLinedUpByShazam()
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime())) }
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        val before = ShazamGapStore(prefs()).load(52_000, "longer")
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_sync_later))).performClick()
        waitUntil(TIMEOUT_MS) { ShazamGapStore(prefs()).load(52_000, "longer") != before }
        // The gap moved, not the lines: the arrows are a way to put the words in time by hand too.
        assertEquals(setOf(SongProblem.TIMED_BY_HAND), controllerModel().uiState.reportOfferFor)
        click(string(R.string.lyrics_sync_done))
        composeRule.mainClock.advanceTimeBy(8_000)
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodes(hasText(string(R.string.auto_report_offer))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun wordsOfASongHeardPutInTimeByHandMoveShazamsGapAndResetPutsItBack() {
        // Shazam hears 12.5 seconds into the recording it matched, which is ten seconds ahead of the words, as learnt before.
        ShazamGapStore(prefs()).save(MusicMetadata("Demo", "Band"), 600_000, "1", -10_000)
        val synced = """[{"trackName":"Demo","artistName":"Band","duration":600,"syncedLyrics":"[00:00.00] Start\n[00:10.00] Ten\n[05:00.00] Late"}]"""
        fake.handler = { request ->
            when (request.url.host) {
                "amp.shazam.com" -> FakeSpotify.html(request, """{"matches":[{"id":"1","offset":12.5}],"track":{"title":"Demo","subtitle":"Band"}}""")
                "lrclib.net" -> FakeSpotify.html(request, synced)
                else -> FakeSpotify.html(request, "{}")
            }
        }
        allowMicrophone()
        launch()
        microphone.play(3.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        val song = MusicMetadata("Demo", "Band")
        val lines = SyncedLyrics.parse("[00:00.00] Start\n[00:10.00] Ten\n[05:00.00] Late")
        fun gap() = ShazamGapStore(prefs()).load(600_000, "1")
        // Once the words are found, the place heard is moved by that gap: two and a half seconds in, not twelve.
        waitUntil(TIMEOUT_MS) { lit("Start") }
        // The second line is tapped as it's sung, so Shazam's recording is less ahead than learnt.
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        // The song can play on while the words load and the timing controls open.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(4))
        val original = composeRule.runOnIdle { checkNotNull(controllerModel().uiState.following).clock }
        val beforeTap = SystemClock.elapsedRealtime()
        composeRule.onNodeWithText("Ten").performClick()
        val afterTap = SystemClock.elapsedRealtime()
        waitUntil(TIMEOUT_MS) { lit("Ten") }
        // Gap = original gap - (song position at the tap - line time).
        val tapped = checkNotNull(gap()) { "Expected gap() to be non-null" }
        assertTrue(tapped.toString(), tapped in (-original.positionAt(afterTap))..(-original.positionAt(beforeTap)))
        // Nudged half a second later, the gap moves along.
        click(string(R.string.lyrics_sync_later))
        waitUntil(TIMEOUT_MS) { gap() == tapped - 500 }
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(song, lines))
        composeRule.runOnIdle { controllerModel().sendReport("") }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.report == ReportStatus.SENT }
        val moved = sentReport().getJSONObject("song").getJSONArray("timing").getJSONObject(0)
        assertEquals("Ten", moved.getString("line"))
        // Moved as far as the gap moved from what was learnt before.
        assertEquals(10_000L, moved.getLong("timedMs"))
        assertEquals(-10_000L - checkNotNull(gap()) { "Expected gap() to be non-null" }, moved.getLong("heardMs") - moved.getLong("timedMs"))
        // Reset puts back the gap learnt before, and the words with it, at once.
        click(string(R.string.lyrics_sync_reset))
        composeRule.runOnIdle {
            val now = SystemClock.elapsedRealtime()
            assertEquals(original.positionAt(now), checkNotNull(controllerModel().uiState.following).clock.positionAt(now))
        }
        assertEquals(-10_000L, gap())
        // A line tapped too far from Shazam's place to be its gap is kept for these words alone.
        composeRule.onNodeWithText("Late").performClick()
        waitUntil(TIMEOUT_MS) { LyricsSyncStore(prefs()).load(song, lines).isNotEmpty() }
        assertEquals(-10_000L, gap())
    }

    @Test
    fun learningShazamsGapNeverTakesTheMicrophone() {
        val hearing = FakeHearing()
        videoWithWords(hearing, video = false, durationMs = 52_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // The phone won't share its sound: it stops, with nothing wrong to say, as nobody asked it to listen.
        hearing.next.trySend(Heard.Failed(AppError.MICROPHONE))
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.waitForIdle()
        assertNull(controllerModel().uiState.error)
        assertEquals(1, hearing.listens)
    }

    /** A video first named by its fingerprint, as opening lyrics of what is playing does. */
    @Test
    fun aPausedVideoOfASongHeardGoesByWhereItWasHeardTillItsLinedUp() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":52,"syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"}]""" else "{}") }
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "video:demo"), null)
            // Paused, the video isn't heard to line it up, so how far it's ahead stays unknown.
            playing.value = Following(PlaybackClock(12_000, SystemClock.elapsedRealtime(), playing = false), "YouTube", canSeek = true, video = true, durationMs = 62_000)
        }
        MainActivity.playbackFactory = { phone }
        allowMicrophone()
        launch()
        composeRule.runOnIdle { controllerModel().listen(lyrics = true) }
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, 2_000, SystemClock.elapsedRealtime(), "reference"))
        waitForText("Demo one")
        composeRule.runOnIdle {
            val following = checkNotNull(controllerModel().uiState.following) { "Expected the words to follow the song" }
            // Where Shazam heard it, not the video's own place, which says nothing of the words.
            assertNull(following.app)
            assertTrue(following.timingKnown)
        }
    }

    private fun heardVideo(hearing: FakeHearing, recognizedMs: Long? = null, heardSeconds: Double = 2.0, playerMs: Long = 12_000, playerSpeed: Float = 1f): FakePlayback {
        listeningAlong(hearing)
        fake.handler = { request -> FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":52,"syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"}]""" else "{}") }
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "video:demo"), null)
            playing.value = Following(PlaybackClock(playerMs, SystemClock.elapsedRealtime(), speed = playerSpeed), "YouTube", canSeek = true, video = true, durationMs = 62_000, recording = "video:demo")
        }
        MainActivity.playbackFactory = { phone }
        allowMicrophone()
        launch()
        composeRule.runOnIdle { controllerModel().listen(lyrics = true) }
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Heard from the moment the player said where it is, so how far apart they are is exact.
        hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band", lengthMs = recognizedMs), null, kotlin.math.round(heardSeconds * 1000).toLong(), checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock.atMs, "reference"))
        waitForText("Demo one")
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        return phone
    }

    /**
     * Hears music and no voice in whatever it's given, as an instrumental's: counts how often it's asked. Past
     * [answers] whiles, the next is still being heard, as a while on the phone takes 20 seconds.
     */
    private class NoVoice(@Volatile var answers: Int = Int.MAX_VALUE) : SingingHearing {
        @Volatile
        var hears = 0

        override val missesModel = false
        override val heardNoSound = false

        override suspend fun fetchModel() = true
        override suspend fun fetchModelIfAllowed() = false

        override suspend fun hear(language: String?, readings: (suspend (Sung) -> ReadingWindow?)?, align: (suspend (Sung) -> AlignmentWindow?)?, first: (suspend (Sung) -> Boolean)?): Sung {
            if (hears >= answers) kotlinx.coroutines.awaitCancellation()
            hears++
            return Sung(0, listOf(HeardWord("[Music]", 0))).also { readings?.invoke(it).let {} }
        }
    }

    @Test
    fun wordsAMarkHoldsShowAtOnceForASongNoAppOnThePhonePlays() {
        // Review of PR #919: named by Shazam as it plays on another device, or in an app Crosstune can't see, with two of
        // LRCLIB's copies marked instrumental and one with timed words, or a title saying so. On main, the words show at once.
        val marked = """{"trackName":"Demo","artistName":"Band","instrumental":true}"""
        val cases = listOf(
            Triple("another device", "Demo", FakePlayback().apply { access = true }),
            // Without notification access, Android shows Crosstune no app's session, whatever plays.
            Triple("app not seen", "Demo", FakePlayback().apply { access = false; playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "Music", canSeek = true) }),
            Triple("title", "Demo (Instrumental)", FakePlayback().apply { access = true })
        )
        val realSinging = MainActivity.singingFactory
        try {
            for ((case, title, phone) in cases) {
                controller?.destroyAndSettle()
                File(app.cacheDir, "lyrics.json").delete()
                File(app.cacheDir, "kept_words.json").delete()
                val hearing = FakeHearing()
                listeningAlong(hearing)
                val copies = if (title == "Demo") "$marked,$marked," else ""
                fake.handler = { request ->
                    FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[$copies{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two"}]""" else "{}")
                }
                val singing = NoVoice()
                MainActivity.singingFactory = { _, _ -> singing }
                MainActivity.playbackFactory = { phone }
                allowMicrophone()
                launch()
                composeRule.runOnIdle { controllerModel().listen(lyrics = true) }
                waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
                hearing.song(title, 2.0)
                try {
                    waitForText("Demo one")
                } catch (e: Throwable) {
                    throw AssertionError(case, e)
                }
                assertFalse(case, described(string(R.string.lyrics_instrumental)))
                assertEquals(case, 0, singing.hears)
            }
        } finally {
            MainActivity.singingFactory = realSinging
        }
    }

    /** Heard twice: the first answer opens the words, the second keeps them in time. */
    private fun heardTwice(): List<String> {
        val hearing = FakeHearing()
        heardVideo(hearing)
        hearing.song("Demo", 12.0, matchId = "reference")
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        return ShadowLog.getLogsForTag(TIMING_LOG).map { it.msg }
    }

    /** The phone check reads every fingerprint from this log, so it replays what the phone was told. */
    @Test
    fun aTimingCheckLogsEachAnswerShazamGave() {
        ShadowLog.setLoggable(TIMING_LOG, android.util.Log.DEBUG)
        val logged = heardTwice()
        assertTrue(logged.toString(), logged.any { it.startsWith("recognized 2000 ") })
        val answer = logged.first { it.startsWith("fingerprint 12000 ") }
        assertTrue(answer, " app PlaybackClock(" in answer)
        assertTrue(answer, " video true duration 62000 lead " in answer)
    }

    @Test
    fun nothingAboutTimingIsLoggedUnlessAsked() {
        assertEquals(emptyList<String>(), heardTwice())
    }

    /** Each answer [songMs] into the song, playing at [speed], heard just now; waits for the next listen. */
    private fun hearsAt(hearing: FakeHearing, songMs: Long, speed: Float) {
        val before = hearing.listens
        hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, songMs, SystemClock.elapsedRealtime(), "reference", speed = speed))
        waitUntil(TIMEOUT_MS) { hearing.listens > before }
    }

    private fun playerAt(phone: FakePlayback, positionMs: Long) {
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(positionMs, SystemClock.elapsedRealtime())) }
        composeRule.waitForIdle()
    }

    /** Followed from one answer 10 seconds into the video, as Shazam's other answers, wherever they say it is, say how fast it goes. */
    private fun videoHeardGoingAt(hearing: FakeHearing, speeds: List<Float>): FakePlayback {
        val phone = heardVideo(hearing)
        // Each impossible as a place in it, as a part played again is.
        speeds.forEach { hearsAt(hearing, 200_000, it) }
        return phone
    }

    @Test
    fun thePlayersSpeedIsNotCountedAgainAsTheRecordingsSpeed() {
        val hearing = FakeHearing()
        heardVideo(hearing, playerSpeed = 1.05f)
        composeRule.runOnIdle {
            controllerModel().syncLine(0)
        }
        repeat(3) { hearsAt(hearing, 200_000, 1.05f) }
        composeRule.runOnIdle {
            assertEquals(1.05f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f)
            assertEquals(40_000L, wordsSpan())
        }
    }

    @Test
    fun thePlayersSpeedAtCaptureIsUsedWhenItChangesBeforeTheAnswer() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing, playerSpeed = 1.05f)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        repeat(2) { hearsAt(hearing, 200_000, 1.05f) }
        // The third capture is already waiting for its answer at 1.05, then the player changes rate.
        composeRule.runOnIdle {
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(12_000, SystemClock.elapsedRealtime(), speed = 1.25f))
        }
        hearsAt(hearing, 200_000, 1.05f)
        composeRule.runOnIdle {
            assertEquals(1.25f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f)
            assertEquals(40_000L, wordsSpan())
        }
    }

    @Test
    fun aMusicAppsLeadTakesTheRecordingsSpeedOffItsClockOnlyOnce() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Avoid the app's immediate answer being fed back into automatic calibration after each reply.
        composeRule.runOnIdle { phone.onThePhone = null }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle {
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(32_000, SystemClock.elapsedRealtime(), speed = 1.05f))
            controllerModel().listenAlong()
            controllerModel().syncLine(0)
        }
        repeat(4) { hearsAt(hearing, 200_000, 0.945f) }
        composeRule.runOnIdle {
            assertEquals(0.945f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f)
            assertEquals(40_000L, wordsSpan())
        }
    }

    @Test
    fun aVideoSlowerThanItsSongKeepsToItAsItPlays() {
        val phone = videoHeardGoingAt(FakeHearing(), listOf(0.99f, 0.97f, 0.99f))
        playerAt(phone, 42_000)
        composeRule.runOnIdle {
            val at = SystemClock.elapsedRealtime()
            // 2 seconds into the song 12 into the video, and 30 seconds of the video later, 29.7 of the song.
            assertEquals(31_700.0, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(at).toDouble(), 150.0)
            assertEquals(0.99f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f)
        }
    }

    /** How far "Demo three" is from "Demo one" in the words as shown, 40 s as they're found. */
    private fun wordsSpan() = controllerModel().uiState.lyricLines.let { it[2].timeMs - it[0].timeMs }

    @Test
    fun aVideosSpeedIsntCountedTwiceOnceItIsTakenOffItsClock() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        // Heard going slower than the recording the words are timed for, the lines past the one put in time go on at its pace...
        hearsAt(hearing, 200_000, 0.9f)
        composeRule.runOnIdle { assertEquals(40_000 / 0.9, wordsSpan().toDouble(), 1.0) }
        assertTrue(TimingLog.lastMinute(), Regex("pace 1\\.11\\d* from speed 0\\.9\\d* player speed 1\\.0").containsMatchIn(TimingLog.lastMinute()))
        // ...until the video's speed, once enough hearings agree, is taken off its clock: it's the clock that goes at it then.
        repeat(2) { hearsAt(hearing, 200_000, 0.9f) }
        composeRule.runOnIdle { assertEquals(0.9f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f) }
        composeRule.runOnIdle { assertEquals(40_000L, wordsSpan()) }
    }

    @Test
    fun aVideoTooFarOffItsSongsSpeedToTakeItOffItsClockKeepsThePaceOfItsWords() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        repeat(3) { hearsAt(hearing, 200_000, 0.5f) }
        composeRule.runOnIdle { assertEquals(1f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f) }
        composeRule.runOnIdle { assertEquals(80_000L, wordsSpan()) }
    }

    @Test
    fun aSingleOffSpeedHearingDoesNotSkewANormalVideosPace() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        repeat(2) { hearsAt(hearing, 200_000, 1f) }
        // One slow outlier and one fast outlier must not move wordsPace or save a skewed pace to LyricsSyncStore.
        hearsAt(hearing, 200_000, 0.95f)
        composeRule.runOnIdle { assertEquals(40_000L, wordsSpan()) }
        hearsAt(hearing, 200_000, 1.05f)
        composeRule.runOnIdle { assertEquals(40_000L, wordsSpan()) }
        val found = SyncedLyrics.parse("[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three")
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        assertEquals(1.0, LyricsSyncStore(prefs()).pace(song, found), 0.0001)
    }

    @Test
    fun oppositeOffSpeedHearingsCancelOutToNormalPace() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        hearsAt(hearing, 200_000, 0.95f)
        composeRule.runOnIdle { assertEquals(40_000 / 0.95, wordsSpan().toDouble(), 1.0) }
        hearsAt(hearing, 200_000, 1.05f)
        composeRule.runOnIdle { assertEquals(40_000L, wordsSpan()) }
    }

    @Test
    fun twoDifferentSlowHearingsKeepTheSlowerPaceClosestToNormal() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        hearsAt(hearing, 200_000, 0.95f)
        hearsAt(hearing, 200_000, 0.90f)
        composeRule.runOnIdle { assertEquals(40_000 / 0.95, wordsSpan().toDouble(), 1.0) }
    }

    @Test
    fun twoDifferentFastHearingsKeepTheFasterPaceClosestToNormal() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        hearsAt(hearing, 200_000, 1.05f)
        hearsAt(hearing, 200_000, 1.10f)
        composeRule.runOnIdle { assertEquals(40_000 / 1.05, wordsSpan().toDouble(), 1.0) }
    }

    @Test
    fun anEvenSplitOfNormalAndFastHearingsKeepsClockAndPaceAtNormalSpeed() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing)
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        hearsAt(hearing, 200_000, 1f)
        hearsAt(hearing, 200_000, 1.05f)
        composeRule.runOnIdle { assertEquals(40_000L, wordsSpan()) }
        hearsAt(hearing, 200_000, 1f)
        hearsAt(hearing, 200_000, 1.05f)
        composeRule.runOnIdle {
            assertEquals(1f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f)
            assertEquals(40_000L, wordsSpan())
        }
    }

    @Test
    fun aLineOfASlowVideoIsSoughtWhereItIs() {
        val phone = videoHeardGoingAt(FakeHearing(), listOf(0.99f, 0.99f, 0.99f))
        playerAt(phone, 12_000)
        composeRule.runOnIdle { controllerModel().seekLyrics(40_000) }
        // 38 seconds of the song after its second 2, at 12 in the video, take 38.4 of the video.
        assertEquals(50_384.0, phone.seeks.last().toDouble(), 100.0)
    }

    @Test
    fun oneOrTwoAnswersDontSayHowFastAVideoGoes() {
        val phone = videoHeardGoingAt(FakeHearing(), listOf(0.5f, 0.5f))
        playerAt(phone, 42_000)
        composeRule.runOnIdle {
            assertEquals(32_000.0, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime()).toDouble(), 150.0)
        }
    }

    @Test
    fun aVideoIsntTakenToGoAtASpeedNoVideoGoes() {
        val phone = videoHeardGoingAt(FakeHearing(), listOf(0.5f, 0.5f, 0.5f))
        playerAt(phone, 42_000)
        composeRule.runOnIdle {
            assertEquals(32_000.0, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime()).toDouble(), 150.0)
        }
    }

    @Test
    fun aLengthHeardOnlyTellsTakesApartWhenThePlayerDoesNotKnowIt() {
        heardVideo(FakeHearing(), recognizedMs = 52_000)
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        assertEquals(52_000L, song.heardLengthMs)
        // It isn't said to be this recording's length, so the words looked up and kept stay the player's.
        assertNull(song.lengthMs)
        assertEquals(RecordingKey.of(MusicMetadata("Demo", "Band", recordingId = "video:demo")), RecordingKey.of(song))
    }

    /** The song heard [leadMs] behind what the video plays now, as the answer's taken to say. */
    private fun heardBehind(hearing: FakeHearing, phone: FakePlayback, leadMs: Long, speed: Float = 1f) =
        hearsAt(hearing, checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime()) - leadMs, speed)

    /** How far the video is ahead of the words followed, as they go now. */
    private fun followedBehind(phone: FakePlayback) = SystemClock.elapsedRealtime().let { at ->
        checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock.positionAt(at) - checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(at)
    }

    private fun assertLinedUp(lined: Boolean) =
        composeRule.runOnIdle { assertEquals(controllerModel().uiState.following.toString(), lined, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown) }

    // A video 10 seconds longer than its words may be 8 seconds behind them, or 18 ahead.
    @Test
    fun aVideoAsFarBehindItsWordsAsOneCouldBeIsLinedUp() {
        heardVideo(FakeHearing(), heardSeconds = 33.0, playerMs = 25_000)
        assertLinedUp(true)
    }

    @Test
    fun aVideoAnyFurtherBehindItsWordsIsnt() {
        heardVideo(FakeHearing(), heardSeconds = 33.001, playerMs = 25_000)
        assertLinedUp(false)
    }

    @Test
    fun aVideoAsFarAheadOfItsWordsAsOneCouldBeIsLinedUp() {
        heardVideo(FakeHearing(), heardSeconds = 7.0, playerMs = 25_000)
        assertLinedUp(true)
    }

    @Test
    fun aVideoAnyFurtherAheadOfItsWordsIsnt() {
        heardVideo(FakeHearing(), heardSeconds = 6.999, playerMs = 25_000)
        assertLinedUp(false)
    }

    @Test
    fun theOneRightAnswerAfterAFalseOneLinesAVideoUp() {
        val hearing = FakeHearing()
        val phone = heardVideo(hearing, heardSeconds = 39.0)
        assertLinedUp(false)
        heardBehind(hearing, phone, 10_000)
        assertLinedUp(true)
        composeRule.runOnIdle { assertEquals(10_000.0, followedBehind(phone).toDouble(), 100.0) }
    }

    /** Heard while the video, 4 seconds ahead, can't be told from its 10 seconds of extra yet; then [laterMs] on, the player says where it is. */
    private fun heardBeforeItMayHaveStarted(laterMs: Long): FakePlayback {
        // A phone's been on a while, so how long ago it was heard isn't told by the clock's own reading.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(2))
        val phone = heardVideo(FakeHearing(), heardSeconds = 1.0, playerMs = 5_000)
        assertLinedUp(false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(laterMs))
        composeRule.runOnIdle { SystemClock.elapsedRealtime().let { at -> phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.clock.positionAt(at), at)) } }
        composeRule.waitForIdle()
        return phone
    }

    @Test
    fun aVideoHeardBeforeItsSongMayHaveStartedIsLinedUpOnceItMayHave() {
        val phone = heardBeforeItMayHaveStarted(8_000)
        assertLinedUp(true)
        composeRule.runOnIdle { assertEquals(4_000.0, followedBehind(phone).toDouble(), 100.0) }
    }

    @Test
    fun aVideoHeardLongAgoIsntLinedUpByThat() {
        heardBeforeItMayHaveStarted(61_000)
        assertLinedUp(false)
    }

    @Test
    fun aVideoFollowedAgainGoesAsFastAsItsHeardToFromThenOn() {
        val hearing = FakeHearing()
        val phone = videoHeardGoingAt(hearing, listOf(0.9f, 0.9f, 0.9f))
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        val listens = hearing.listens
        composeRule.runOnIdle { controllerModel().listen(lyrics = true) }
        waitUntil(TIMEOUT_MS) { hearing.listens > listens }
        heardBehind(hearing, phone, 10_000)
        composeRule.runOnIdle { assertEquals(1f, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.speed, 0.001f) }
    }

    @Test
    fun aVideoOpenedAgainWellIntoItIsTakenToGoSlowerOnlyFromThere() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        playerAt(phone, 100_000)
        val listens = hearing.listens
        composeRule.runOnIdle { controllerModel().listen(lyrics = true) }
        waitUntil(TIMEOUT_MS) { hearing.listens > listens }
        // The first opens the words, so it's from after that they're followed.
        repeat(4) { hearsAt(hearing, 200_000, 0.9f) }
        playerAt(phone, 130_000)
        // 30 seconds of the video from where it was opened, 27 of the song.
        composeRule.runOnIdle { assertEquals(checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } + 3_000.0, followedBehind(phone).toDouble(), 500.0) }
    }

    @Test
    fun aLineOfASlowVideoTappedAsItsSungIsWhereItsSungAndGoesOnFromThere() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + 10_000, SystemClock.elapsedRealtime()))
                hearing.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, position + 5_000, SystemClock.elapsedRealtime(), "longer", speed = 0.9f))
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null && !controllerModel().uiState.listeningAlong }
        playerAt(phone, 20_000)
        click(string(R.string.lyrics_sync))
        waitForText(string(R.string.lyrics_sync_hint))
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        playerAt(phone, 50_000)
        // 30 seconds of the video from where the line, 10 seconds in, was tapped: 27 of the song.
        composeRule.runOnIdle { assertEquals(37_000.0, checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime()).toDouble(), 500.0) }
    }

    @Test
    fun aLeadKeptThatNoVideoOfTheseWordsCouldHaveGivesWayToWhatsHeard() {
        LeadStore(prefs()).save(MusicMetadata("Demo", "Band", recordingId = "video:demo"), -27_000)
        val phone = heardVideo(FakeHearing())
        composeRule.runOnIdle { assertEquals(10_000.0, followedBehind(phone).toDouble(), 100.0) }
    }

    @Test
    fun aLeadKeptAsFarAheadAsAVideoOfTheseWordsCouldBeIsKeptTo() {
        LeadStore(prefs()).save(MusicMetadata("Demo", "Band", recordingId = "video:demo"), 18_000)
        val phone = heardVideo(FakeHearing())
        composeRule.runOnIdle { assertEquals(18_000.0, followedBehind(phone).toDouble(), 100.0) }
    }

    @Test
    fun aLeadKeptAsFarBehindAsAVideoOfTheseWordsCouldBeIsKeptTo() {
        LeadStore(prefs()).save(MusicMetadata("Demo", "Band", recordingId = "video:demo"), -8_000)
        val phone = heardVideo(FakeHearing())
        composeRule.runOnIdle { assertEquals(-8_000.0, followedBehind(phone).toDouble(), 100.0) }
    }

    @Test
    fun aVideoDoesNotStartAtAnImpossibleFingerprintPosition() {
        heardVideo(FakeHearing(), heardSeconds = 39.0)
        assertFalse(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun aFingerprintJumpCannotReplaceTheVideosExistingLead() {
        val hearing = FakeHearing()
        heardVideo(hearing)
        val before = checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock
        // The same reference gives two consistent but false positions, 37 seconds ahead.
        repeat(2) { index ->
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
            composeRule.runOnIdle { hearing.song("Demo", (before.positionAt(SystemClock.elapsedRealtime()) + 37_000) / 1000.0, matchId = "reference") }
            waitUntil(TIMEOUT_MS) { hearing.listens == index + 3 }
        }
        composeRule.runOnIdle {
            val at = SystemClock.elapsedRealtime()
            assertTrue(controllerModel().uiState.following.toString(), kotlin.math.abs(checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(at) - before.positionAt(at)) < 1_000)
        }
    }

    @Test
    fun oneHearingFollowsAVideoMeanwhileButIsntKept() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        // Heard 2 seconds into the song, 12 into the video: the words go by that until hearings agree, rather than stand still.
        hearIntro(phone, hearing, 0..0)
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(23_000, SystemClock.elapsedRealtime())) }
        waitUntil(TIMEOUT_MS) { lit("Demo two") }
        assertFalse(lit("Demo one"))
        composeRule.onNodeWithText("Demo three").performClick()
        assertTrue(phone.seeks.toString(), phone.seeks.last() in 49_000..51_000)
        assertNull(LeadStore(prefs()).load(song))
    }

    @Test
    fun aHearingNoVideoCouldBeAheadByIsNoGuess() {
        val hearing = FakeHearing()
        videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // 30 seconds into the song, but only 12 into the video, which can't be behind its song.
        hearing.song("Demo", 30.0)
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertFalse(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun aLeadLongerThanAllTheVideoHasMoreIsNoGuess() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // 30 seconds ahead, in a video only 10 longer than the song.
        composeRule.runOnIdle {
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(32_000, SystemClock.elapsedRealtime()))
            hearing.song("Demo", 2.0)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertFalse(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun aHearingBeforeAVideosSongMayHaveStartedIsNoGuess() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // 5 seconds into a video 10 longer than the song, what's heard may be a bit of it played before it starts.
        composeRule.runOnIdle {
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(5_000, SystemClock.elapsedRealtime()))
            hearing.song("Demo", 0.0)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertFalse(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun aHearingAMinuteOldStillGuessesHowFarTheVideoIsAhead() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Heard 5 seconds into a video 10 longer than the song, before its song may have started: no guess yet.
        var heardAt = 0L
        composeRule.runOnIdle {
            heardAt = SystemClock.elapsedRealtime()
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(5_000, heardAt))
            hearing.song("Demo", 0.0)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        assertFalse(checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
        // A minute after it was heard, the app says it plays on: that hearing is still fresh enough to guess by.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(heardAt + MainViewModel.HEARD_LATELY_MS - SystemClock.elapsedRealtime()))
        phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(65_000, SystemClock.elapsedRealtime()))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(controllerModel().uiState.following.toString(), checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun withNotificationAccessTakenAwayTheWordsNoLongerFollowTheApp() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.following?.app == "YouTube" }
        // Back from Android's settings with access taken away, what the app says no longer moves the words.
        phone.access = false
        composeRule.runOnIdle { controllerModel().refreshFollowing() }
        composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(30_000, SystemClock.elapsedRealtime())) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertFalse(controllerModel().uiState.canFollowApps)
            assertNull(controllerModel().uiState.following.toString(), controllerModel().uiState.following?.app)
        }
    }

    @Test
    fun aVideoMayHaveStartedItsSongFromTheMomentItsAsFarInAsItsLongerThanTheSong() {
        // Held still as the app says where it plays, so the check reads just that place, not one a frame on.
        var held: Long? = null
        MainActivity.clock = { held ?: SystemClock.elapsedRealtime() }
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Heard 5 seconds into a video 10 longer than the song, before its song may have started: no guess yet.
        var heardAt = 0L
        composeRule.runOnIdle {
            heardAt = SystemClock.elapsedRealtime()
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(5_000, heardAt))
            hearing.song("Demo", 0.0)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        // The app says where it played a millisecond ago: a millisecond before the song may have started, then just as it
        // may have. Held there, the check reads just that place; the phone's own clock would read it a millisecond on.
        for ((positionMs, guessed) in listOf(9_999L to false, 10_000L to true)) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(heardAt + positionMs - 5_000 - SystemClock.elapsedRealtime()))
            held = SystemClock.elapsedRealtime() - 1
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(positionMs, checkNotNull(held)))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            held = null
            assertEquals("$positionMs ${TimingLog.lastMinute()}", guessed, TimingLog.lastMinute().contains("lead guessed"))
        }
    }

    @Test
    fun wordsPutInTimeByHandFromAGuessKeepToIt() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        hearIntro(phone, hearing, 0..0)
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        assertTrue(TimingLog.lastMinute(), Regex("lead guessed -?\\d+").containsMatchIn(TimingLog.lastMinute()))
        // Heard again, 16 seconds ahead this time: the words stay where they were put.
        composeRule.runOnIdle {
            phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000, SystemClock.elapsedRealtime()))
            hearing.song("Demo", 4.0)
        }
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        composeRule.runOnIdle {
            val at = checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime())
            assertTrue(at.toString(), at in 9_000..11_500)
        }
    }

    @Test
    fun aReportOnWordsPutInTimeFromAGuessSaysTheLeadGuessed() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // Heard 10 seconds into the video's lead, once: a guess, not yet confirmed by three hearings.
        hearIntro(phone, hearing, 0..0)
        waitUntil(TIMEOUT_MS) { hearing.listens == 2 }
        composeRule.runOnIdle { controllerModel().syncLine(0) }
        composeRule.runOnIdle { controllerModel().sendReport("") }
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.contains(ReportSender.URL) }
        val song = JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)]).getJSONObject("song")
        assertEquals(10_000.0, song.getDouble("leadMs"), 1_500.0)
        assertFalse(song.getString("log").contains("lead unavailable"))
    }

    @Test
    fun linesKeptBeforeAVideosIntroIsConfirmedStartWhereTheSongDoesOnceItIs() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        composeRule.runOnIdle { controllerModel().toggleSavedLine(1) }
        assertEquals(0L, controllerModel().uiState.savedLines.single().leadMs)
        hearIntro(phone, hearing, 0..2)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.savedLines.single().leadMs in 9_000..11_000 }
        assertEquals(controllerModel().uiState.savedLines, SavedLinesStore(prefs()).load())
        assertTrue(TimingLog.lastMinute(), Regex("lead -?\\d+ from hearing at").containsMatchIn(TimingLog.lastMinute()))
    }

    @Test
    fun practiceAfterRestartUsesTheOpenVideoEvenWhenTheCardWasSavedFromAnother() {
        val first = MusicMetadata("Demo", "Band", recordingId = "$YOUTUBE:demo")
        val live = first.copy(recordingId = "$YOUTUBE:live")
        LeadStore(prefs()).apply {
            save(first, 3_000)
            save(live, 8_000)
        }
        SavedLinesStore(prefs()).toggle(SavedLine("Demo two", title = "Demo", artist = "Band", translation = "Dos",
            startMs = 10_000, endMs = 15_000, leadMs = 3_000, app = YOUTUBE))
        val phone = FakePlayback().apply {
            access = true
            obeys = true
            playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube",
                canSeek = true, appPackage = YOUTUBE, video = true, durationMs = 90_000, recording = live.recordingId)
        }
        MainActivity.playbackFactory = { phone }
        launch()
        click("${string(R.string.saved_practice)}, ${string(R.string.practice_due, 1)}")
        click(string(R.string.practice_all_songs))
        // Practice checks the session on a timer. Let the paused main looper run those checks.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals(listOf(18_000L), phone.seeks.toList())
    }

    @Test
    fun linesKeptBeforeAnIntroWasKnownStartWhereTheSongDoesOnceItsRemembered() {
        val song = MusicMetadata("Demo", "Band", recordingId = "video:demo")
        LeadStore(prefs()).save(song, 10_000)
        // Kept from the video by a version that didn't know its intro.
        SavedLinesStore(prefs()).toggle(SavedLine("Demo two", title = "Demo", artist = "Band", startMs = 10_000, endMs = 40_000))
        val hearing = FakeHearing()
        videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().leadMs == 10_000L }
    }

    @Test
    fun listeningByItselfStopsOnceTheAppPlaysTheSongNoMore() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // The video ended, and the app is on its way to the next one.
        composeRule.runOnIdle { phone.playing.value = null }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        // What it was listening for when it stopped isn't followed by more listening.
        hearing.next.trySend(Heard.Nothing)
        composeRule.waitForIdle()
        assertEquals(1, hearing.listens)
    }

    @Test
    fun aVideoTellingAStoryBeforeItsSongIsLinedUpOnceTheSongStarts() {
        // A minute and fifty seconds longer than the song, as IU's Good Day video opens with a scene.
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, durationMs = 162_000)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        // What plays under the scene is heard, more times than the tries: the song may not have started, so none counts.
        repeat(6) { index ->
            composeRule.runOnIdle { phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(20_000L + index * 10_000, SystemClock.elapsedRealtime())) }
            hearing.song("Wonderland", 5.0 + index * 10)
            waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        assertTrue(controllerModel().uiState.listeningAlong)
        // Then the song, 100 seconds in.
        for (index in 0..2) {
            composeRule.runOnIdle {
                val position = 2_000L + index * 10_000
                phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(clock = PlaybackClock(position + 100_000, SystemClock.elapsedRealtime()))
                hearing.song("Demo", position / 1000.0)
            }
            if (index < 2) waitUntil(TIMEOUT_MS) { hearing.listens == index + 8 }
        }
        val song = checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }
        waitUntil(TIMEOUT_MS) { LeadStore(prefs()).load(song) != null }
        assertTrue(LeadStore(prefs()).load(song).toString(), checkNotNull(LeadStore(prefs()).load(song)) { "Expected LeadStore(prefs()).load(song) to be non-null" } in 99_000..101_000)
    }

    @Test
    fun aVideoHeardWhereItsSongIsAtOnceTriesFiveTimes() = triesFiveTimes(durationMs = 52_000)

    @Test
    fun aVideoOfNoKnownLengthTriesFiveTimes() = triesFiveTimes(durationMs = null)

    /** As long as the song, or of no length it says, there's no story known before it to wait out. */
    private fun triesFiveTimes(durationMs: Long?) {
        val hearing = FakeHearing()
        videoWithWords(hearing, durationMs = durationMs)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        repeat(5) { index ->
            hearing.song("Wonderland", 5.0 + index * 10)
            if (index < 4) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        assertEquals(5, hearing.listens)
    }

    @Test
    fun aReleaseNotHeardAfterFiveTriesIsOfferedToPutInTimeByHand() {
        val hearing = FakeHearing()
        videoWithWords(hearing, video = false)
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        repeat(5) { index ->
            hearing.next.trySend(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE))
            if (index < 4) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        assertTrue(controllerModel().uiState.lyricsOffTake)
        waitForText(string(R.string.lyrics_sync_hint))
        assertNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }))
    }

    @Test
    fun automaticVideoCalibrationNeedsPermissionAndStopsAfterFiveFailedAttempts() {
        val hearing = FakeHearing()
        val phone = videoWithWords(hearing, permission = false)
        composeRule.waitForIdle()
        assertEquals(0, hearing.listens)
        assertFalse(checkNotNull(controllerModel().uiState.following) { "Expected controllerModel().uiState.following to be non-null" }.timingKnown)
        assertFalse(lit("Demo one"))
        composeRule.runOnIdle {
            controllerModel().seekLyrics(10_000)
            controllerModel().repeatLine(1)
        }
        assertTrue(phone.seeks.isEmpty())
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        allowMicrophone()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { hearing.listens == 1 }
        repeat(5) { index ->
            hearing.next.trySend(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE))
            if (index < 4) waitUntil(TIMEOUT_MS) { hearing.listens == index + 2 }
        }
        waitUntil(TIMEOUT_MS) { !controllerModel().uiState.listeningAlong }
        assertEquals(5, hearing.listens)
        assertNull(LeadStore(prefs()).load(checkNotNull(controllerModel().uiState.lyricsFor) { "Expected controllerModel().uiState.lyricsFor to be non-null" }))
    }

    @Test
    fun aVideoFollowedIsLinedUpWithItsSongByWhereItWasHeard() {
        // YouTube plays the song's video, which opens with 45 seconds before the song.
        val phone = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(47_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, appPackage = "com.google.android.youtube", video = true)
        }
        MainActivity.playbackFactory = { phone }
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        // Heard 2 seconds into the song, so its first line, not where the video is.
        waitUntil(TIMEOUT_MS) { lit("Demo one") }
        assertFalse(lit("Demo three"))
        // A line tapped moves the video to it, 45 seconds on.
        composeRule.onNodeWithText("Demo two").performClick()
        waitUntil(TIMEOUT_MS) { phone.seeks.isNotEmpty() }
        assertTrue(phone.seeks.toString(), phone.seeks.last() in 54_000..56_000)
    }

    @Test
    fun wordsListeningAlongKeepSteadyFollowSkipsAndTheNextSong() {
        val hearing = FakeHearing()
        demoWords(hearing)

        // Heard far from where the words are, once, it might be the chorus heard as its other time:
        // nothing moves until a second hearing agrees, as a real skip would.
        hearing.song("Demo", 12.5)
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        assertTrue(lit("Demo one"))
        // Close to where they are, a hearing changes nothing either.
        hearing.song("Demo", 2.5)
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }
        assertTrue(lit("Demo one"))
        hearing.song("Demo", 12.5)
        hearing.song("Demo", 12.6)
        waitUntil(TIMEOUT_MS) { lit("Demo two") }

        // Nothing heard, the song's taken to have stopped; heard again further on, it follows on from there.
        hearing.next.trySend(Heard.Nothing)
        hearing.song("Demo", 41.0)
        waitUntil(TIMEOUT_MS) { lit("Demo three") }

        // Shazam busy, it's asked again, and the next song takes over the words.
        hearing.next.trySend(Heard.Failed(AppError.RECOGNITION_UNAVAILABLE))
        hearing.next.trySend(Heard.Song(MusicMetadata("Other", "Band"), "1109658204", 0, SystemClock.elapsedRealtime()))
        waitUntil(TIMEOUT_MS) { lit("Other one") }
        assertTrue(shown("Other"))
        // Each song heard along the way joins Recent: by its Apple Music link when Shazam knows one.
        val recent = HistoryStore(prefs()).load()
        assertEquals(listOf("Other", "Demo"), recent.map { it.metadata.title })
        assertEquals(MusicService.APPLE_MUSIC, recent.first().link.service)
        assertEquals(null, recent[1].link.service)
        waitUntil(TIMEOUT_MS) { hearing.listens == 10 }

        // Stopped, it listens no more, and the words stay.
        click(string(R.string.lyrics_stop_listening))
        hearing.song("Demo", 0.0)
        composeRule.waitForIdle()
        assertEquals(10, hearing.listens)
        assertTrue(shown("Other one"))
        assertTrue(described(string(R.string.lyrics_listen_along)))
    }

    @Test
    fun withoutTheMicrophoneListeningAlongStopsAndSaysSo() {
        val hearing = FakeHearing()
        demoWords(hearing)
        hearing.next.trySend(Heard.Failed(AppError.MICROPHONE))
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_listen_along)) }
        // The words stay; closed, the song says why it stopped.
        closeWords()
        waitForText(string(R.string.error_microphone))
    }

    @Test
    fun listeningAlongPausesOutOfSightAndTurnsOffAndOn() {
        val hearing = FakeHearing()
        demoWords(hearing)
        // The next song, one with no Apple Music link, joins Recent by its name.
        hearing.song("Third", 0.0)
        waitUntil(TIMEOUT_MS) { lit("Third one") }
        val third = HistoryStore(prefs()).load().first()
        assertEquals("Third", third.metadata.title)
        assertEquals(null, third.link.service)

        // Out of sight, it stops listening; back, it listens again.
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        waitUntil(TIMEOUT_MS) { hearing.listens == 4 }

        // Turned off and on from the words themselves.
        click(string(R.string.lyrics_stop_listening))
        click(string(R.string.lyrics_listen_along))
        waitUntil(TIMEOUT_MS) { hearing.listens == 5 }
    }

    @Test
    fun listeningForWordsOnAFreshInstallShowsListeningThenTheWordsThenTheMainScreen() {
        prefs().edit().putBoolean("setup_complete", false).commit()
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch(MainActivity.lyricsIntent(app))
        // Listening is in sight, to be stopped, on a fresh install too.
        waitForText(string(R.string.listening_text))
        hearing.song("Demo", 2.0)
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        // Done with the words, the main screen's under them.
        controllerModel().dismissLyrics()
        composeRule.waitForIdle()
        assertFalse(shown("Demo one"))
        waitForText(string(R.string.spotify_link_placeholder))
    }

    @Test
    fun lyricsFromAnywhereNameTheSongAndShowItsWordsListeningAlong() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        hearing.song("Demo", 2.0)
        launch(MainActivity.lyricsIntent(app))
        // No result to tap Lyrics on first: the words open as soon as the song is named, and keep listening.
        waitUntil(TIMEOUT_MS) { lit("Demo one") && described(string(R.string.lyrics_stop_listening)) }
    }

    @Test
    fun lyricsOpenedAgainRetryTheLocalTimingThatDidNotAnswer() {
        val artist = "Cloud Harbor"
        val song = MusicMetadata("$artist - Winter X Tide", artist, lengthMs = 140_000, url = "file:///music/fake.ogg")
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        val first = "The light is low beside the water"
        val second = "I count the boats beyond the harbor"
        val initialsFailed = java.util.concurrent.atomic.AtomicBoolean()
        val page = """{"contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[
            {"lyricLine":"$first","cueRange":{"startTimeMilliseconds":"2000"}},
            {"lyricLine":"$second","cueRange":{"startTimeMilliseconds":"7000"}}]}}}}}}}}}"""
        val row = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"fake-initials"},"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"W X T"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$artist"},{"text":" • "},{"text":"A release"}]}}}]}}"""
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request,
                    """[{"trackName":"Winter X Tide","artistName":"$artist","plainLyrics":"$first\n$second"}]""")
                request.url.encodedPath == "/youtubei/v1/search" && "\"query\":\"W X T $artist\"" in FakeSpotify.bodyOf(request) ->
                    if (!initialsFailed.getAndSet(true)) {
                        FakeSpotify.html(request, "unavailable", code = 503)
                    } else FakeSpotify.html(request, row)
                request.url.encodedPath == "/youtubei/v1/next" -> FakeSpotify.html(request, """{"browseId":"MPLY_fake","panel":{"playlistPanelVideoRenderer":""" +
                    """{"videoId":"fake-initials","title":{"runs":[{"text":"W X T"}]},"longBylineText":{"runs":[{"text":"$artist"}]},"lengthText":{"runs":[{"text":"2:20"}]},"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}""")
                request.url.encodedPath == "/youtubei/v1/browse" -> FakeSpotify.html(request, page)
                request.url.host == "music.163.com" -> FakeSpotify.html(request, """{"result":{"songs":[]}}""")
                else -> FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        hearing.next.trySend(Heard.Song(song, null, 2_000, SystemClock.elapsedRealtime()))
        launch(MainActivity.lyricsIntent(app))
        waitForText(first)
        waitUntil(TIMEOUT_MS) { initialsFailed.get() && !controllerModel().findingWords }
        assertTrue(controllerModel().uiState.lyricLines.isEmpty())
        closeWords()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricLines.map { it.timeMs } == listOf(2_000L, 7_000L) }
        assertTrue(shown(first))
    }

    @Test
    fun theLyricsButtonOnTheMainScreenNamesTheSongAndShowsItsWords() {
        val hearing = FakeHearing()
        listeningAlong(hearing)
        allowMicrophone()
        launch()
        // Named without a cover, the song gets Deezer's, which the words show too.
        val words = fake.handler
        val cover = "https://cdn.example/demo.jpg"
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com") {
                FakeSpotify.html(request, """{"data":[{"title":"Demo","artist":{"name":"Band"},"album":{"cover_big":"$cover"}}]}""")
            } else {
                words(request)
            }
        }
        hearing.song("Demo", 2.0)
        click(string(R.string.tile_lyrics_label))
        // No result to tap Lyrics on first: the words open as soon as the song is named.
        waitUntil(TIMEOUT_MS) { lit("Demo one") && described(string(R.string.lyrics_stop_listening)) }
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.contains(cover) }
    }

    @Test
    fun leavingCrosstuneNeverFloatsTheWordsByThemselves() {
        ShadowSettings.setCanDrawOverlays(true)
        demoWords(FakeHearing())
        // Even with the song playing and listened along to: only Float does.
        checkNotNull(controller) { "Expected controller to be non-null" }.userLeaving()
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        assertEquals(null, shadowOf(app).nextStartedService)
    }

    @Test
    fun visualsMoveBehindTheWordsUntilTurnedOff() {
        demoWords(FakeHearing())
        assertTrue(visualsShown().isEmpty())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        // On, the button opens what else they can do.
        assertTrue(described(string(R.string.visuals_options)))
        // The words are still there, over them.
        assertTrue(lit("Demo one"))
        // Kept for next time.
        assertTrue(prefs().getBoolean("visuals", false))

        click(string(R.string.visuals_options))
        click(string(R.string.visuals_hide))
        waitUntil(TIMEOUT_MS) { visualsShown().isEmpty() }
        assertTrue(described(string(R.string.visuals_show)))
        assertFalse(prefs().getBoolean("visuals", true))
    }

    @Test
    fun visualsFollowHowHotThePhoneIsOnlyWhileTheyShow() {
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        demoWords(FakeHearing())
        assertEquals(0, power.thermalStatusListeners.size)
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        assertEquals(1, power.thermalStatusListeners.size)
        click(string(R.string.visuals_options))
        click(string(R.string.visuals_hide))
        waitUntil(TIMEOUT_MS) { visualsShown().isEmpty() }
        assertEquals(0, power.thermalStatusListeners.size)
    }

    @Test
    fun visualsWithoutTheMicrophoneAskForItThenStartOverHearingTheMusic() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        click(string(R.string.visuals_options))
        assertFalse(shown(string(R.string.fix_mic_title)))
        click(string(R.string.visuals_options))

        // Taken away meanwhile, they can't hear the music, and their menu offers it first.
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        composeRule.waitForIdle()
        val deaf = visualsShown().single()
        click(string(R.string.visuals_options))
        click(string(R.string.fix_mic_title))
        val asked = shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())

        // Allowed, they start over, hearing it, and the menu has nothing to fix.
        allowMicrophone()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().answer(asked, PackageManager.PERMISSION_GRANTED)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        waitUntil(TIMEOUT_MS) { visualsShown().singleOrNull()?.let { it !== deaf } == true }
        click(string(R.string.visuals_options))
        assertFalse(shown(string(R.string.fix_mic_title)))
    }

    @Test
    fun visualsMoveBehindTheWordsFromTheStart() {
        prefs().edit().remove("visuals").commit()
        demoWords(FakeHearing())
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        // Behind the window, so the words over them don't redraw it with every frame.
        assertTrue(visualsShown().single() is MilkdropBehind)
        assertTrue(described(string(R.string.visuals_options)))
        assertTrue(lit("Demo one"))
    }

    @Test
    fun onlyTheVisualsCanShowUntilATapBringsTheWordsBack() {
        demoWords(FakeHearing())
        val window = checkNotNull(controller).get().window
        fun bars() = checkNotNull(window.decorView.rootWindowInsets).let(WindowInsetsCompat::toWindowInsetsCompat)
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        assertTrue(bars().isVisible(status))
        assertTrue(bars().isVisible(navigation))
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        click(string(R.string.visuals_options))
        click(string(R.string.visuals_only))
        // The words and the buttons make way, the visuals stay.
        waitUntil(TIMEOUT_MS) { !shown("Demo one") }
        assertFalse(described(string(R.string.visuals_options)))
        assertTrue(visualsShown().isNotEmpty())
        waitUntil(TIMEOUT_MS) { !bars().isVisible(status) && !bars().isVisible(navigation) }
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            WindowCompat.getInsetsController(window, window.decorView).systemBarsBehavior)
        // A tap anywhere brings the words back.
        val showWords = string(R.string.visuals_show_words)
        composeRule.onNode(SemanticsMatcher("shows the words") {
            androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config && it.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label == showWords
        }).performClick()
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        assertTrue(visualsShown().isNotEmpty())
        waitUntil(TIMEOUT_MS) { bars().isVisible(status) && bars().isVisible(navigation) }
    }

    @Test
    fun keepingTheScreenAwakeFollowsTheSongAndEndsWhenLyricsClose() {
        val phone = demoWordsTimedFor(takeSeconds = 308, playingMs = 308_000)
        val window = checkNotNull(controller).get().window
        fun awake() = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        fun playing(on: Boolean) {
            val following = checkNotNull(phone.playing.value)
            phone.playing.value = following.copy(clock = following.clock.copy(playing = on))
        }
        assertFalse(awake())
        playing(true)
        waitUntil(TIMEOUT_MS) { awake() }
        playing(false)
        waitUntil(TIMEOUT_MS) { !awake() }
        playing(true)
        waitUntil(TIMEOUT_MS) { awake() }
        closeWords()
        waitUntil(TIMEOUT_MS) { !awake() }
    }

    @Test
    fun aSwipeInFromASideBringsTheWordsBackAsFarAsItGoes() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        val visualsOnly = onlyVisuals()
        // Partway in from either side, the words come as far as the finger has, and go again as it's let go short.
        for (side in listOf(2f, -2f)) {
            visualsOnly.performTouchInput {
                val from = if (side > 0) side else width + side
                val way = if (side > 0) 1f else -1f
                down(Offset(from, centerY))
                moveTo(Offset(from + way * width * 0.05f, centerY))
                moveTo(Offset(from + way * width * 0.1f, centerY))
            }
            waitUntil(TIMEOUT_MS) { shown("Demo one") }
            visualsOnly.performTouchInput { up() }
            waitUntil(TIMEOUT_MS) { !shown("Demo one") }
        }
        // Further, they're back for good.
        visualsOnly.performTouchInput { swipe(Offset(width - 2f, centerY), Offset(width * 0.4f, centerY)) }
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        assertTrue(described(string(R.string.visuals_options)))
        assertTrue(visualsShown().isNotEmpty())
        // A slide that starts away from the sides isn't one, so the words don't follow it.
        val again = onlyVisuals()
        again.performTouchInput {
            down(center)
            moveTo(center + Offset(width * 0.1f, 0f))
            moveTo(center + Offset(width * 0.3f, 0f))
        }
        composeRule.waitForIdle()
        assertFalse(shown("Demo one"))
        again.performTouchInput { up() }
    }

    @Test
    fun backBringsTheWordsBackFromOnlyTheVisuals() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        onlyVisuals()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        // The words, not the screen before them, with their tools working again.
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        click(string(R.string.visuals_options))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.visuals_only)) }
    }

    @Test
    fun aSwipeCountsFromRightAtTheSidesEdgeAndBringsTheWordsBackFromAFifthOfTheWay() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        val side = with(composeRule.density) { 32.dp.toPx() }
        // Starting right at the edge of either side's strip, the words follow.
        for (fromLeft in listOf(true, false)) {
            val visualsOnly = onlyVisuals()
            visualsOnly.performTouchInput {
                val from = if (fromLeft) side else width - side
                val way = if (fromLeft) 1f else -1f
                down(Offset(from, centerY))
                moveTo(Offset(from + way * width * 0.05f, centerY))
                moveTo(Offset(from + way * width * 0.1f, centerY))
            }
            waitUntil(TIMEOUT_MS) { shown("Demo one") }
            visualsOnly.performTouchInput { up() }
            waitUntil(TIMEOUT_MS) { !shown("Demo one") }
            visualsOnly.performClick()
            waitUntil(TIMEOUT_MS) { shown("Demo one") }
        }
        // Let go exactly a fifth of the way across, they're back.
        val visualsOnly = onlyVisuals()
        visualsOnly.performTouchInput {
            val fifth = width * 0.2f
            down(Offset(0f, centerY))
            moveTo(Offset(fifth / 2, centerY))
            moveTo(Offset(fifth, centerY))
            up()
        }
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        click(string(R.string.visuals_options))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.visuals_only)) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTenthOfTheWayInTheWordsAreOnlyFaintlyBack() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        val visualsOnly = onlyVisuals()
        visualsOnly.performTouchInput {
            down(Offset(2f, centerY))
            moveTo(Offset(2f + width * 0.05f, centerY))
            moveTo(Offset(2f + width * 0.1f, centerY))
        }
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        composeRule.waitForIdle()
        val faint = inked("Demo one")
        visualsOnly.performTouchInput { up() }
        waitUntil(TIMEOUT_MS) { !shown("Demo one") }
        visualsOnly.performClick()
        waitUntil(TIMEOUT_MS) { shown("Demo one") }
        composeRule.waitForIdle()
        assertTrue("$faint against ${inked("Demo one")}", faint * 2 < inked("Demo one"))
    }

    /** How far the letters of [text]'s line stand out from what's behind them, summed across a row through it. */
    private fun inked(text: String): Float {
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val line = composeRule.onNodeWithText(text).getBoundsInRoot()
        val density = composeRule.density.density
        val y = ((line.top.value + line.bottom.value) / 2 * density).toInt()
        val background = android.graphics.Color.luminance(image.getPixel(1, y))
        return ((line.left.value * density).toInt() until (line.right.value * density).toInt())
            .sumOf { kotlin.math.abs(android.graphics.Color.luminance(image.getPixel(it, y)) - background).toDouble() }.toFloat()
    }

    /** Only the visuals shown, from the words with them; gives what a tap or a swipe on them lands on. */
    private fun onlyVisuals(): SemanticsNodeInteraction {
        click(string(R.string.visuals_options))
        click(string(R.string.visuals_only))
        waitUntil(TIMEOUT_MS) { !shown("Demo one") }
        val showWords = string(R.string.visuals_show_words)
        return composeRule.onNode(SemanticsMatcher("shows the words") {
            androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config && it.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label == showWords
        })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWordsShowThroughTheirFadedEdges() {
        demoWords(FakeHearing())
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        // A row through the first line, which sits clear of the edges, has its letters on it.
        val line = composeRule.onNodeWithText("Demo one").getBoundsInRoot()
        val density = composeRule.density.density
        val y = ((line.top.value + line.bottom.value) / 2 * density).toInt()
        val row = ((line.left.value * density).toInt() until (line.right.value * density).toInt()).map { image.getPixel(it, y) }
        val background = image.getPixel(1, y)
        assertTrue(row.count { kotlin.math.abs(android.graphics.Color.luminance(it) - android.graphics.Color.luminance(background)) > 0.3f } > 10)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theVisualsCanBeDarkenedOrSkippedAndTheBarMakesWayAfterAWhile() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        // How bright they are, kept once let go: turned down, they're shaded more.
        click(string(R.string.visuals_options))
        composeRule.onNode(hasContentDescription(string(R.string.visuals_brightness))).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.2f)) }
        composeRule.waitForIdle()
        assertEquals(0.7f, prefs().getFloat("visuals_shade", 0f), 0.01f)
        // On to the next, with the menu closing.
        click(string(R.string.visuals_next))
        assertEquals(1, controllerModel().uiState.visualsSkips)
        assertFalse(shown(string(R.string.visuals_next)))
        assertTrue(visualsShown().isNotEmpty())
        // Never this one again, with the menu closing.
        click(string(R.string.visuals_options))
        click(string(R.string.visuals_drop))
        assertFalse(shown(string(R.string.visuals_drop)))
        assertEquals(1, controllerModel().uiState.visualsDrops)

        // Scrolling the words is a touch like any other: the bar stays, and makes way a few seconds after the last.
        composeRule.onNode(androidx.compose.ui.test.hasScrollAction() and androidx.compose.ui.test.hasAnyDescendant(hasText("Demo one")))
            .performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        assertTrue(described(string(R.string.visuals_options)))
        composeRule.mainClock.advanceTimeBy(5_500)
        composeRule.waitForIdle()
        assertFalse(described(string(R.string.visuals_options)))
    }

    @Test
    fun theVisualsMenuSetsHowLongEachShows() {
        demoWords(FakeHearing())
        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        click(string(R.string.visuals_options))
        // Beside the visuals' other options, with no hidden long press.
        assertTrue(shown(string(R.string.visuals_next)))
        assertFalse(shown(string(R.string.setting_skip_heavy_visuals)))
        // Swapping every few seconds.
        composeRule.onNode(hasContentDescription(string(R.string.setting_visuals_change)))
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        composeRule.waitForIdle()
        assertEquals(5_000L, prefs().getLong("visuals_change_ms", 0))
        assertEquals(5_000L, controllerModel().uiState.visualsSettings.changeMs)
        assertTrue(shown("5 sec"))
        assertTrue(visualsShown().isNotEmpty())
    }

    @Test
    fun eachVisualHasAStillAndPlaysOneAtATimeOnceTapped() {
        val names = milkdropPresets(app.assets)
        names.forEach { assertNotNull(it, milkdropThumb(app.assets, it)) }
        // Each of a kind, once; listed and swiped through kind by kind.
        val inOrder = milkdropKinds(app.assets).flatMap { it.second }
        assertEquals(names, inOrder.sorted())
        val heavy = names[40]
        prefs().edit().putStringSet("visuals_heavy", setOf(heavy)).putBoolean("visuals_sized", true).commit()
        launch()
        click(string(R.string.settings_button))
        composeRule.onNodeWithText(string(R.string.visuals_list_summary, names.size - 1, names.size)).performScrollTo().performClick()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        // Tapped, the heavy one plays though it's off, on its own to swipe from, and is switched on from there.
        composeRule.onNodeWithText(heavy).performScrollTo().performClick()
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        // In a box of its own, clipped like the views around it.
        assertTrue(visualsShown().single() is MilkdropView)
        assertTrue(shown(string(R.string.visuals_position, inOrder.indexOf(heavy) + 1, names.size)))
        assertTrue(shown(string(R.string.visual_heavy)))
        click(string(R.string.visual_show))
        assertEquals(setOf(heavy), prefs().getStringSet("visuals_keep", null))
        // Back in the list, where it was.
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertTrue(visualsShown().isEmpty())
        composeRule.onNodeWithText(heavy).assertIsDisplayed()
    }

    @Test
    fun floatingLyricsCanFloatOverTheVisuals() {
        prefs().edit().putBoolean("floating_visuals", true).commit()
        val floating = floatOverApps(FakeHearing())
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
        assertTrue(floating.get().let { service -> windowViews(service).any { root -> root.allViews().any { it is MilkdropView } } })
        floating.destroy()
    }

    @Test
    fun visualsAskForTheMicrophoneFirstWhichAndroidNeedsToShareWhatPlays() {
        demoWords(FakeHearing())
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val activity = checkNotNull(controller) { "Expected controller to be non-null" }.get()
        click(string(R.string.visuals_show))
        val asked = shadowOf(activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked.requestedPermissions.toList())
        assertTrue(visualsShown().isEmpty())
        allowMicrophone()
        activity.answer(asked, PackageManager.PERMISSION_GRANTED)
        composeRule.waitForIdle()
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
    }

    /** The visuals on screen, which draw nothing here, with no GPU. */
    private fun visualsShown(): List<View> {
        fun find(view: View): List<View> = when (view) {
            is MilkdropBehind, is MilkdropView -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { find(view.getChildAt(it)) }
            else -> emptyList()
        }
        return find(checkNotNull(controller) { "Expected controller to be non-null" }.get().window.decorView)
    }

    /** projectM, when it can't start. */
    private object NoMilkdrop : Milkdrop {
        override fun open(width: Int, height: Int) = false
        override fun size(width: Int, height: Int) = Unit
        override fun show(preset: String, smooth: Boolean) = false
        override fun hear(samples: ByteArray, count: Int) = Unit
        override fun draw() = Unit
        override fun darken(shade: Float) = Unit
        override fun finish() = Unit
        override fun close() = Unit
    }

    @Test
    fun wordsFoundUntimedTakeTheTimesOfATimedCopyOnceItsFound() {
        MainActivity.listenAlongPauseMs = 0
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        var asked = 0
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                // Answering late, as on a slow machine.
                Thread.sleep(500)
                // Found untimed at first, shown as they are; a timed copy comes from asking again.
                val timed = if (++asked == 1) "" else ""","syncedLyrics":"[00:01.00] Night sky\n[00:05.00] Stars${'"'}"""
                FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky\nStars"$timed}]""")
            } else {
                FakeSpotify.html(request, """{"results":[]}""")
            }
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        // Looked for in more places first, as they're untimed, which can take a while on a slow machine.
        waitUntil(TIMEOUT_MS * 3) { controllerModel().uiState.lyricLines.isNotEmpty() }
        assertEquals(listOf(LyricLine(1_000, "Night sky"), LyricLine(5_000, "Stars")), controllerModel().uiState.lyricLines)
        assertEquals(2, asked)
    }

    @Test
    fun wordsThatArentTimedHaveNothingToFloat() {
        MainActivity.hearingFactory = { FakeHearing().apply { song("Plain", 2.0) } }
        fake.handler = { request -> FakeSpotify.html(request, """[{"trackName":"Plain","artistName":"Band","plainLyrics":"Just words"}]""") }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Plain")
        click(string(R.string.lyrics_button))
        waitForText("Just words")
        assertFalse(described(string(R.string.floating_float)))
    }

    @Test
    fun wordsThatArentTimedStillFollowTheAppPlayingThem() {
        val phone = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "Music", canSeek = true)
        }
        MainActivity.playbackFactory = { phone }
        MainActivity.hearingFactory = { FakeHearing().apply { song("Plain", 2.0) } }
        fake.handler = { request -> FakeSpotify.html(request, """[{"trackName":"Plain","artistName":"Band","plainLyrics":"Just words"}]""") }
        allowMicrophone()
        launch()
        recognize()
        waitForText("Plain")
        click(string(R.string.lyrics_button))
        waitForText("Just words")
        // The app playing them shows, to pause it from the words; with no times, there's nothing to put in time.
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_following_app, "Music")) }
        assertFalse(described(string(R.string.lyrics_sync)))
        click(string(R.string.lyrics_following_app, "Music"))
        waitUntil(TIMEOUT_MS) { phone.plays.lastOrNull() == false }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun floatingOnToASongWithoutTimedWordsShowsTheSongWhole() {
        val title = "A Song With A Name Long Enough To Need Several Lines Of The Floating Window To Be Read Whole"
        val hearing = FakeHearing()
        demoWords(hearing)
        floatNow()
        // The next song heard has only plain words.
        fake.handler = { request -> FakeSpotify.html(request, """[{"trackName":"$title","artistName":"Band","plainLyrics":"Just words"}]""") }
        hearing.song(title, 2.0)
        val floating = hasText(title) and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(FLOATING_LYRICS_TAG))
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(floating, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(shown("Band"))
        // Never cut short: every line it takes is shown.
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeRule.onNode(floating, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertTrue(layouts.single().lineCount > 2)
        assertFalse(layouts.single().hasVisualOverflow)
    }

    /** Floats the words on screen with Float, Android letting them over other apps, and Crosstune goes out of sight. */
    private fun floatNow(): ServiceController<FloatingLyricsService> {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        click(string(R.string.floating_float))
        val started = shadowOf(app).nextStartedService
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(started.component) { "Expected started.component to be non-null" }.className)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        return Robolectric.buildService(FloatingLyricsService::class.java, started).create().startSettled().also { composeRule.waitForIdle() }
    }

    /** Floats Demo's words on [background], with Android letting them over other apps. */
    private fun floatOverApps(hearing: FakeHearing, background: Float = 0f): ServiceController<FloatingLyricsService> {
        prefs().edit().putFloat("floating_background", background).commit()
        demoWords(hearing)
        return floatNow()
    }

    private fun View.allViews(): List<View> =
        listOf(this) + ((this as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).allViews() } } ?: emptyList())

    private fun windowViews(service: FloatingLyricsService): List<View> =
        Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java)).views

    private fun overlays(service: FloatingLyricsService): List<View> =
        windowViews(service).filter { (it.layoutParams as WindowManager.LayoutParams).type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY }

    private fun overlay(service: FloatingLyricsService): View = overlays(service).single { it !is ImageView }

    /** Where Android has [view]'s window, as the service last told it, rather than the service's own copy of it. */
    private fun shownAt(view: View): WindowManager.LayoutParams = ReflectionHelpers.getField(view.parent, "mWindowAttributes")

    /** One of the words' own buttons: [sizeDp] across, its icon white, a quarter in from the edge of a round [fill]. */
    private fun assertFloatingButton(button: ImageView, sizeDp: Int, fill: Int) {
        val size = (sizeDp * app.resources.displayMetrics.density).toInt()
        assertEquals(size, button.layoutParams.width)
        assertEquals(size / 4, button.paddingLeft)
        assertEquals(android.graphics.PorterDuffColorFilter(android.graphics.Color.WHITE, android.graphics.PorterDuff.Mode.SRC_ATOP), button.colorFilter)
        val spot = button.background as android.graphics.drawable.GradientDrawable
        assertEquals(android.graphics.drawable.GradientDrawable.OVAL, spot.shape)
        assertEquals(fill, spot.color?.defaultColor)
    }

    /** The button beside locked words, which still takes a touch. */
    private fun unlockButton(service: FloatingLyricsService): ImageView? =
        overlays(service).filterIsInstance<ImageView>().singleOrNull { it.contentDescription == string(R.string.floating_unlock) }

    /** Where the words are dropped to close them, shown while they're dragged. */
    private fun closeTarget(service: FloatingLyricsService): ImageView? =
        overlays(service).filterIsInstance<ImageView>().singleOrNull { it.contentDescription == string(R.string.floating_close) }

    /** Taps the floating words, which puts their buttons out, or away. */
    private fun tapWords() {
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).performClick()
        composeRule.waitForIdle()
    }

    /** Opens the floating words' settings, from their buttons. */
    private fun floatingSettings() {
        tapWords()
        click(string(R.string.floating_customize))
        composeRule.onNodeWithTag(FLOATING_CUSTOMIZE_TAG).assertExists()
    }

    @Test
    fun wordsLeftAtTheBottomMoveUpToFitAndBackWithoutForgettingWhereTheyWere() {
        // Left lower than they fit, e.g. on a smaller screen, or once their buttons are out.
        prefs().edit().putInt("floating_top", 100_000).commit()
        val floating = floatOverApps(FakeHearing())
        val view = overlay(floating.get())
        shadowOf(Looper.getMainLooper()).idle()
        val window = view.layoutParams as WindowManager.LayoutParams
        assertEquals(app.resources.displayMetrics.heightPixels - view.measuredHeight, window.y)
        assertEquals(window.y, shownAt(view).y)
        assertEquals(100_000, prefs().getInt("floating_top", -1))
    }

    @Test
    fun floatingWordsGoAcrossTheScreenShortOfItsSidesAsItTurns() {
        // Left at the far right of a wider screen.
        prefs().edit().putInt("floating_left", 100_000).commit()
        val floating = floatOverApps(FakeHearing())
        val view = overlay(floating.get())
        val window = view.layoutParams as WindowManager.LayoutParams
        fun margin() = (32 * app.resources.displayMetrics.density).toInt()
        assertEquals(app.resources.displayMetrics.widthPixels - 2 * margin(), window.width)
        assertEquals(app.resources.displayMetrics.widthPixels - window.width, window.x)
        // Turned narrower, on a sharper screen, they fit it.
        org.robolectric.RuntimeEnvironment.setQualifiers("w300dp-h700dp-xhdpi")
        floating.get().onConfigurationChanged(app.resources.configuration)
        assertEquals(app.resources.displayMetrics.widthPixels - 2 * margin(), window.width)
        assertEquals(app.resources.displayMetrics.widthPixels - window.width, window.x)
        assertEquals(window.width, shownAt(view).width)
        // On a big screen, they're no wider than reads at a glance.
        org.robolectric.RuntimeEnvironment.setQualifiers("w1200dp-h800dp-xhdpi")
        floating.get().onConfigurationChanged(app.resources.configuration)
        assertEquals((560 * app.resources.displayMetrics.density).toInt(), window.width)
    }

    @Test
    @Config(qualifiers = "w411dp-h2000dp-xhdpi")
    fun lockedWordsAlwaysHaveAWayOutEvenFloatingLockedFromLastTime() {
        // Locked when they last floated, at the bottom, lower than they fit, and with no notification to unlock them from.
        prefs().edit().putBoolean("floating_locked", true).putInt("floating_top", 100_000).commit()
        val floating = floatOverApps(FakeHearing())
        val service = floating.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shownAt(overlay(service)).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        val unlock = checkNotNull(unlockButton(service)) { "Expected unlockButton(service) to be non-null" }
        assertEquals(string(R.string.floating_unlock), unlock.contentDescription)
        assertTrue(unlock.drawable != null)
        assertFloatingButton(unlock, sizeDp = 48, fill = 0xCC000000.toInt())
        // It takes touches, at the words' top right corner, moved up with them.
        val button = unlock.layoutParams as WindowManager.LayoutParams
        assertTrue(button.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
        val words = overlay(service).layoutParams as WindowManager.LayoutParams
        assertEquals(words.y, button.y)
        assertEquals(shownAt(overlay(service)).y, shownAt(unlock).y)
        assertTrue(shownAt(unlock).y < 100_000)
        assertEquals(words.x + words.width - button.width, button.x)

        unlock.performClick()
        composeRule.waitForIdle()
        assertTrue((overlay(service).layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
        assertFalse(prefs().getBoolean("floating_locked", true))
        assertEquals(null, unlockButton(service))
        // Locked again, from their settings, it's back, with the settings put away; closed, it goes with the words.
        floatingSettings()
        click(string(R.string.floating_lock))
        assertTrue(unlockButton(service) != null)
        composeRule.onNodeWithTag(FLOATING_CUSTOMIZE_TAG).assertDoesNotExist()
        floating.destroy()
        assertTrue(overlays(service).isEmpty())
    }

    private fun ServiceController<FloatingLyricsService>.command(action: String) {
        get().onStartCommand(Intent(app, FloatingLyricsService::class.java).setAction(action), 0, 2)
        // Compose waits 2 s for a screen to be resumed when none is, as after the words close.
        if (overlays(get()).isNotEmpty()) composeRule.waitForIdle() else composeRule.settle(controller?.get())
    }

    @Test
    fun seeThroughWordsFloatInTheirOwnWindowStillListeningAlong() {
        val hearing = FakeHearing()
        val floating = floatOverApps(hearing)
        val service = floating.get()
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
        assertTrue(shown("Demo two"))
        // Out of sight, it still listens along.
        val listens = hearing.listens
        hearing.song("Demo", 12.0)
        waitUntil(TIMEOUT_MS) { hearing.listens > listens }
        val notification = shadowOf(service.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(string(R.string.floating_notification), shadowOf(notification).contentTitle)

        // Tapped, they show what they can do, until tapped again, however long that takes. A click, so
        // TalkBack can too.
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertHasClickAction()
        tapWords()
        assertTrue(described(string(R.string.floating_close)))
        assertTrue(described(string(R.string.floating_customize)))
        composeRule.mainClock.advanceTimeBy(60_000)
        composeRule.waitForIdle()
        assertTrue(described(string(R.string.floating_close)))
        tapWords()
        assertFalse(described(string(R.string.floating_close)))
        // A touch anywhere else puts them away too, and is let through to what's there.
        tapWords()
        val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, 0f, 0f, 0)
        assertTrue(overlay(service).dispatchTouchEvent(outside))
        outside.recycle()
        composeRule.waitForIdle()
        assertFalse(described(string(R.string.floating_close)))
        // With no app to play and pause, it's the microphone: stop listening along, and start it again.
        tapWords()
        click(string(R.string.lyrics_stop_listening))
        assertTrue(described(string(R.string.lyrics_listen_along)))
        click(string(R.string.lyrics_listen_along))
        assertTrue(described(string(R.string.lyrics_stop_listening)))

        // Locked, touches go through to the app below, and the notification can unlock them.
        click(string(R.string.floating_customize))
        click(string(R.string.floating_lock))
        val window = shownAt(overlay(service))
        assertTrue(window.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertEquals(0.8f, window.alpha)
        assertTrue(prefs().getBoolean("floating_locked", false))
        val locked = shadowOf(service.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(listOf(string(R.string.floating_unlock), string(R.string.floating_close)), locked.actions.map { it.title.toString() })
        floating.command(FloatingLyricsService.ACTION_UNLOCK)
        assertTrue(shownAt(overlay(service)).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
        assertFalse(prefs().getBoolean("floating_locked", true))

        // Open Crosstune, in their settings, brings it back, and back in sight they stop floating.
        floatingSettings()
        click(string(R.string.floating_open))
        assertEquals(MainActivity::class.java.name, checkNotNull(shadowOf(service).nextStartedActivity.component) { "Expected shadowOf(service).nextStartedActivity.component to be non-null" }.className)
        checkNotNull(controller) { "Expected controller to be non-null" }.start()
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStoppedService.component) { "Expected shadowOf(app).nextStoppedService.component to be non-null" }.className)
        assertEquals(null, FloatingLyricsService.host)
    }

    @Test
    fun comingBackFromFloatingStopsTheMicrophoneTheNextTimeTheScreenGoesAway() {
        val hearing = FakeHearing()
        val floating = floatOverApps(hearing)
        val screen = checkNotNull(controller)
        try {
            waitUntil(TIMEOUT_MS) { hearing.active.get() == 1 }

            screen.restart().resume()
            assertNull(FloatingLyricsService.host)
            waitUntil(TIMEOUT_MS) { hearing.active.get() == 1 }
            screen.pause().stop()
            composeRule.settle(screen.get())

            assertEquals(0, hearing.active.get())
        } finally {
            floating.destroy()
        }
    }

    @Test
    fun floatingWordsAreDraggedUpAndDownAndStayWhereTheyWereLeft() {
        // Where they were left last time, in the app's dark look.
        prefs().edit().putInt("floating_top", 300).putString("theme", "DARK").commit()
        val floating = floatOverApps(FakeHearing())
        val view = overlay(floating.get())
        val top = (view.layoutParams as WindowManager.LayoutParams).y
        assertEquals(300, top)
        fun touch(action: Int, y: Float): Boolean = MotionEvent.obtain(0, 0, action, 100f, y, 0).let { view.dispatchTouchEvent(it).also { _ -> it.recycle() } }
        // On the words, a finger's wobble, as far as Android's slop, is still a tap; past it, a drag. Android is told
        // each touch was taken, by the words and then by their window, as it moves under the finger.
        val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop
        assertTrue(touch(MotionEvent.ACTION_DOWN, 20f))
        assertTrue(touch(MotionEvent.ACTION_MOVE, 20f + slop))
        assertEquals(top, (view.layoutParams as WindowManager.LayoutParams).y)
        touch(MotionEvent.ACTION_MOVE, 320f)
        assertTrue(touch(MotionEvent.ACTION_MOVE, 420f))
        assertTrue(touch(MotionEvent.ACTION_UP, 420f))
        assertEquals(top + 400, (view.layoutParams as WindowManager.LayoutParams).y)
        assertEquals(top + 400, shownAt(view).y)
        assertEquals(top + 400, prefs().getInt("floating_top", -1))
        // Never off the screen.
        touch(MotionEvent.ACTION_DOWN, 20f)
        touch(MotionEvent.ACTION_MOVE, -100_000f)
        touch(MotionEvent.ACTION_CANCEL, -100_000f)
        assertEquals(0, prefs().getInt("floating_top", -1))
        val bottom = view.resources.displayMetrics.heightPixels - view.height
        assertTrue(view.height > 0)
        touch(MotionEvent.ACTION_DOWN, 20f)
        touch(MotionEvent.ACTION_MOVE, 100_000f)
        touch(MotionEvent.ACTION_UP, 100_000f)
        assertEquals(bottom, (view.layoutParams as WindowManager.LayoutParams).y)
        assertEquals(bottom, prefs().getInt("floating_top", -1))
        floating.destroy()
        assertTrue(windowViews(floating.get()).none { (it.layoutParams as WindowManager.LayoutParams).type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY })
    }

    @Test
    fun floatingWordsCanBeLeftAtTheTopLeftCorner() {
        prefs().edit().putInt("floating_left", 0).putInt("floating_top", 0).commit()
        val floating = floatOverApps(FakeHearing())
        val window = overlay(floating.get()).layoutParams as WindowManager.LayoutParams
        assertEquals(0, window.x)
        assertEquals(0, window.y)
        floating.destroy()
    }

    @Test
    fun floatingWordsLeftAtTheTopShowThereFromTheirFirstFrame() {
        prefs().edit().putInt("floating_top", 0).commit()
        demoWords(FakeHearing())
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        click(string(R.string.floating_float))
        val started = shadowOf(app).nextStartedService
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        // Started as Android starts it, and looked at before Android measures them, which would only move them there after a frame elsewhere.
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, started).create()
        floating.get().onStartCommand(started, 0, 1)
        assertEquals(0, shownAt(overlay(floating.get())).y)
        mainThreadSettles()
        floating.destroy()
    }

    @Test
    fun floatingWordsAreMovedSidewaysOrPinchedBiggerWhereTheyAre() {
        val floating = floatOverApps(FakeHearing())
        val view = overlay(floating.get())
        val window = view.layoutParams as WindowManager.LayoutParams
        val screen = app.resources.displayMetrics.widthPixels
        // Never moved, they float across the middle, a quarter down the screen.
        assertEquals(app.resources.displayMetrics.heightPixels / 4, window.y)
        assertEquals(window.y, shownAt(view).y)
        val (left, width) = window.x to window.width
        fun touch(action: Int, x: Float, y: Float = 20f) = MotionEvent.obtain(0, 0, action, x, y, 0).also { view.dispatchTouchEvent(it) }.recycle()
        // Dragged sideways, even from a side, they move, as wide as they were.
        touch(MotionEvent.ACTION_DOWN, view.width - 2f)
        touch(MotionEvent.ACTION_MOVE, view.width - 22f)
        touch(MotionEvent.ACTION_UP, view.width - 22f)
        assertEquals(left - 20, window.x)
        assertEquals(width, window.width)
        assertEquals(left - 20, prefs().getInt("floating_left", -1))
        // Kept on screen.
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 100_000f)
        touch(MotionEvent.ACTION_UP, 100_000f)
        assertEquals(screen - window.width, window.x)

        // Two fingers spread apart make the words bigger, as big as they go.
        fun pinch(action: Int, spread: Float) {
            val ids = arrayOf(MotionEvent.PointerProperties().apply { id = 0 }, MotionEvent.PointerProperties().apply { id = 1 })
            val at = arrayOf(MotionEvent.PointerCoords().apply { x = 100f; y = 20f }, MotionEvent.PointerCoords().apply { x = 100f + spread; y = 20f })
            MotionEvent.obtain(0, 0, action, 2, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0).also { view.dispatchTouchEvent(it) }.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 100f)
        pinch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f)
        pinch(MotionEvent.ACTION_MOVE, 0f)
        assertEquals(1f, controllerModel().uiState.floating.scale, 0.01f)
        pinch(MotionEvent.ACTION_MOVE, 150f)
        composeRule.waitForIdle()
        assertEquals(1.5f, controllerModel().uiState.floating.scale, 0.01f)
        // Put down on one spot, two fingers pinch nothing till they're put down apart.
        pinch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0f)
        pinch(MotionEvent.ACTION_MOVE, 50f)
        composeRule.waitForIdle()
        assertEquals(1.5f, controllerModel().uiState.floating.scale, 0.01f)
        pinch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 100f)
        pinch(MotionEvent.ACTION_MOVE, 10_000f)
        pinch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0f)
        pinch(MotionEvent.ACTION_MOVE, 0f)
        touch(MotionEvent.ACTION_UP, 100f)
        assertEquals(FloatingOptions.MAX_SCALE, prefs().getFloat("floating_scale", 1f))
        floating.destroy()
        assertTrue(windowViews(floating.get()).none { (it.layoutParams as WindowManager.LayoutParams).type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY })
    }

    private fun controllerModel() = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]

    private val sliders = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun floatingWordsKeepTheirHeightThroughShorterLinesTillTheNextSong() {
        val hearing = FakeHearing()
        floatOverApps(hearing)
        // "Long" starts with a line that takes a few rows, then short ones; any other song's are short.
        fake.handler = { request ->
            val title = request.url.queryParameter("track_name")
            val first = if (title == "Long") "A first line long enough to need a few rows of the floating window to show it whole" else "$title one"
            FakeSpotify.html(request, """[{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:00.00] $first\n[00:10.00] $title two\n[00:20.00] $title three"}]""")
        }
        fun height() = composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).fetchSemanticsNode().boundsInWindow.height
        hearing.song("Long", 2.0)
        waitUntil(TIMEOUT_MS) { shown("A first line long enough to need a few rows of the floating window to show it whole") }
        val tall = height()
        // Shorter lines don't pull up what's under them.
        hearing.song("Long", 12.0)
        hearing.song("Long", 12.1)
        waitUntil(TIMEOUT_MS) { shown("Long three") && !shown("A first line long enough to need a few rows of the floating window to show it whole") }
        assertEquals(tall, height(), 1f)
        // The next song starts from its own.
        hearing.song("Short", 2.0)
        waitUntil(TIMEOUT_MS) { shown("Short one") && !shown("Long two") }
        assertTrue(height() < tall - 10f)
    }

    @Test
    @Config(qualifiers = "w411dp-h2000dp-xhdpi")
    fun floatingWordsDroppedOnTheCloseTargetClose() {
        val floating = floatOverApps(FakeHearing())
        val service = floating.get()
        val view = overlay(service)
        fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).also { view.dispatchTouchEvent(it) }.recycle()
        // Not there until they're dragged.
        assertEquals(null, closeTarget(service))
        touch(MotionEvent.ACTION_DOWN, 100f, 20f)
        touch(MotionEvent.ACTION_MOVE, 100f, 60f)
        val target = checkNotNull(closeTarget(service)) { "Expected closeTarget(service) to be non-null" }
        val spot = target.layoutParams as WindowManager.LayoutParams
        // Near the bottom, in the middle, and touches go through it.
        assertEquals((app.resources.displayMetrics.widthPixels - spot.width) / 2, spot.x)
        val display = app.resources.displayMetrics
        assertEquals(display.heightPixels - spot.height - (72 * display.density).toInt(), spot.y)
        assertTrue(spot.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(target.drawable != null)
        assertFloatingButton(target, sizeDp = 56, fill = 0xCC000000.toInt())
        // Ringed in white, so it shows over a dark app too.
        val ring = Shadow.extract<org.robolectric.shadows.ShadowGradientDrawable>(target.background)
        assertEquals((2 * display.density).toInt(), ring.strokeWidth)
        assertEquals(android.graphics.Color.WHITE, ring.strokeColor)
        fun fill() = checkNotNull((target.background as android.graphics.drawable.GradientDrawable).color) { "Expected (target.background as android.graphics.drawable.GradientDrawable).color to be non-null" }.defaultColor
        val idle = fill()
        // Over it, it turns red, with a tick felt once; off it again, it's back as it was.
        val (centerX, centerY) = spot.x + spot.width / 2f to spot.y + spot.height / 2f
        touch(MotionEvent.ACTION_MOVE, centerX, centerY)
        assertEquals(0xFFD32F2F.toInt(), fill())
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, shadowOf(target).lastHapticFeedbackPerformed())
        // Near it is enough, for a finger that covers it.
        touch(MotionEvent.ACTION_MOVE, centerX + spot.width, centerY)
        assertEquals(0xFFD32F2F.toInt(), fill())
        touch(MotionEvent.ACTION_MOVE, centerX + spot.width * 1.5f, centerY)
        assertEquals(idle, fill())
        // Let go elsewhere, it goes, and they stay floating.
        touch(MotionEvent.ACTION_UP, centerX + spot.width * 1.5f, centerY)
        assertEquals(null, closeTarget(service))
        assertFalse(shadowOf(service).isStoppedBySelf)
        // A drag cut short over it doesn't close them either.
        touch(MotionEvent.ACTION_DOWN, 100f, 20f)
        touch(MotionEvent.ACTION_MOVE, centerX, centerY)
        touch(MotionEvent.ACTION_CANCEL, centerX, centerY)
        assertEquals(null, closeTarget(service))
        assertFalse(shadowOf(service).isStoppedBySelf)
        // Dropped on it, they close; dragged straight onto it again, it still turns red.
        touch(MotionEvent.ACTION_DOWN, 100f, 20f)
        touch(MotionEvent.ACTION_MOVE, centerX, centerY)
        assertEquals(0xFFD32F2F.toInt(), checkNotNull((checkNotNull(closeTarget(service)) { "Expected closeTarget(service) to be non-null" }.background as android.graphics.drawable.GradientDrawable).color) { "Expected (closeTarget(service).background as android.graphics.drawable.GradientDrawable).color to be non-null" }.defaultColor)
        touch(MotionEvent.ACTION_UP, centerX, centerY)
        assertEquals(null, closeTarget(service))
        assertTrue(shadowOf(service).isStoppedBySelf)
        // Closed some other way mid-drag, the target goes with them.
        touch(MotionEvent.ACTION_DOWN, 100f, 20f)
        touch(MotionEvent.ACTION_MOVE, 100f, 60f)
        assertTrue(closeTarget(service) != null)
        floating.destroy()
        assertTrue(overlays(service).isEmpty())
    }

    @Test
    fun floatingWordsOfAnAppPlayingPlayAndPauseIt() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        floatNow()
        tapWords()
        // The app plays the song, so its words play and pause it, rather than listen along.
        assertFalse(described(string(R.string.lyrics_listen_along)) || described(string(R.string.lyrics_stop_listening)))
        click(string(R.string.lyrics_pause))
        assertEquals(listOf(false), phone.plays)
        composeRule.runOnIdle { phone.playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true) }
        composeRule.waitForIdle()
        click(string(R.string.lyrics_play))
        assertEquals(listOf(false, true), phone.plays)
    }

    /** Whether the floating words show [text], in any line or the song's name. */
    private fun floats(text: String) = composeRule.onAllNodes(
        hasText(text, substring = true) and androidx.compose.ui.test.hasAnyAncestor(hasTestTag(FLOATING_LYRICS_TAG)), useUnmergedTree = true
    ).fetchSemanticsNodes().isNotEmpty()

    private val youTube = "com.google.android.youtube"

    /** YouTube playing Demo, whose words float over it. */
    private fun demoFloatingOverYouTube(): FakePlayback {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = FakePlayback().apply {
            access = true
            onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, 2_000, SystemClock.elapsedRealtime(), app = youTube)
            playing.value = Following(PlaybackClock(2_000, SystemClock.elapsedRealtime()), "YouTube", true, youTube)
        }
        MainActivity.playbackFactory = { phone }
        launch()
        openWordsFromRecent("Demo")
        floatNow()
        assertTrue(floats("Demo"))
        return phone
    }

    /** YouTube goes on to an ad it names by its title alone, and plays it for 10 s, with Crosstune out of sight. */
    private fun FakePlayback.playsAnAd() {
        val activity = checkNotNull(controller).get()
        composeRule.settle(activity)
        onThePhone = null
        unnamed.value = Unnamed(youTube, "YouTube", "Shop now at Example", said = false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        composeRule.settle(activity)
    }

    /** Back in Crosstune on the ad, the words are gone to its player, which shows it by its title. */
    private fun backInCrosstuneOnThePlayerOfTheAd() {
        checkNotNull(controller).start().resume()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        composeRule.waitForIdle()
        assertEquals(null, FloatingLyricsService.host)
        waitForText("Shop now at Example")
        assertFalse("the words stayed on the ad back in Crosstune", shown("Demo one") || shown("Demo two"))
    }

    @Test
    fun floatingWordsClosedOverAnAdGoToThePlayerOnItBackInCrosstune() {
        val phone = demoFloatingOverYouTube()
        tapWords()
        click(string(R.string.floating_close))
        phone.playsAnAd()
        backInCrosstuneOnThePlayerOfTheAd()
    }

    @Test
    fun floatingWordsStayOverAnAdAndGoToThePlayerOnItBackInCrosstune() {
        // Floating, the words are all of Crosstune there is, so an ad leaves them as they are.
        demoFloatingOverYouTube().playsAnAd()
        assertTrue("the floating words closed on the ad", floats("Demo"))
        // Back in Crosstune, they stop floating, and on the ad they go to its player.
        backInCrosstuneOnThePlayerOfTheAd()
    }

    @Test
    fun floatingWordsAreChangedOnThemselves() {
        val hearing = FakeHearing()
        val floating = floatOverApps(hearing)
        val view = overlay(floating.get())
        floatingSettings()
        // In their place, the buttons, which come back with Done.
        assertFalse(described(string(R.string.floating_close)))
        // Size is a share of its largest, and the band runs from none to full.
        val percent = NumberFormat.getPercentInstance()
        assertTrue(shown(percent.format(sizeShare(1f, FloatingOptions.MIN_SCALE..FloatingOptions.MAX_SCALE))))
        assertTrue(shown(percent.format(sizeShare(0f, 0f..FloatingOptions.MAX_BACKGROUND))))

        // Their size, and the band behind them, slid, are kept once let go; each slider named for TalkBack.
        composeRule.onNode(sliders and hasContentDescription(string(R.string.floating_overlay_size))).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1.4f)) }
        composeRule.onNode(sliders and hasContentDescription(string(R.string.floating_background))).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.5f)) }
        composeRule.waitForIdle()
        assertEquals(0.5f, controllerModel().uiState.floating.background, 0.01f)
        assertEquals(0.5f, prefs().getFloat("floating_background", 0f), 0.01f)
        assertEquals(1.4f, prefs().getFloat("floating_scale", 1f), 0.01f)
        // A drag on a slider is the slider's, and doesn't move them.
        val top = (view.layoutParams as WindowManager.LayoutParams).y
        val slider = composeRule.onAllNodes(sliders)[0].fetchSemanticsNode().boundsInWindow
        fun touch(action: Int, y: Float) = MotionEvent.obtain(0, 0, action, slider.center.x, y, 0).also { view.dispatchTouchEvent(it) }.recycle()
        touch(MotionEvent.ACTION_DOWN, slider.center.y)
        touch(MotionEvent.ACTION_MOVE, slider.center.y + 200f)
        touch(MotionEvent.ACTION_UP, slider.center.y + 200f)
        assertEquals(top, (view.layoutParams as WindowManager.LayoutParams).y)
        // A vertical gesture over settings belongs to their scroll area, not the floating window.
        val setting = composeRule.onNode(hasText(string(R.string.floating_previous_line))).fetchSemanticsNode().boundsInWindow
        fun overSettings(action: Int, y: Float) = MotionEvent.obtain(0, 0, action, setting.center.x, y, 0).also { view.dispatchTouchEvent(it) }.recycle()
        overSettings(MotionEvent.ACTION_DOWN, setting.center.y)
        overSettings(MotionEvent.ACTION_MOVE, setting.center.y - 100f)
        overSettings(MotionEvent.ACTION_UP, setting.center.y - 100f)
        assertEquals(top, (view.layoutParams as WindowManager.LayoutParams).y)

        // The line before the one sung shows too, once there is one; the next one, no longer.
        click(string(R.string.floating_previous_line))
        click(string(R.string.floating_next_line))
        assertTrue(prefs().getBoolean("floating_previous_line", false))
        assertFalse(prefs().getBoolean("floating_next_line", true))
        // The visuals behind them are switched on and off the same way.
        click(string(R.string.floating_visuals))
        assertTrue(prefs().getBoolean("floating_visuals", false))
        click(string(R.string.floating_visuals))
        assertFalse(prefs().getBoolean("floating_visuals", true))
        hearing.song("Demo", 12.5)
        hearing.song("Demo", 12.6)
        waitUntil(TIMEOUT_MS) { shown("Demo two") && shown("Demo one") && !shown("Demo three") }

        // Done puts it all away.
        click(string(R.string.floating_done))
        composeRule.onNodeWithTag(FLOATING_CUSTOMIZE_TAG).assertDoesNotExist()
        assertFalse(described(string(R.string.floating_close)))
        // Tapped again, all of it goes too, and next time only the buttons come out.
        floatingSettings()
        tapWords()
        composeRule.onNodeWithTag(FLOATING_CUSTOMIZE_TAG).assertDoesNotExist()
        tapWords()
        composeRule.onNodeWithTag(FLOATING_CUSTOMIZE_TAG).assertDoesNotExist()
        assertTrue(described(string(R.string.floating_close)))
    }

    @Test
    fun theFloatButtonFloatsTheWordsAtOnceOnceAndroidAllowsIt() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        demoWords(FakeHearing())
        click(string(R.string.floating_float))
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStartedService.component) { "Expected shadowOf(app).nextStartedService.component to be non-null" }.className)
        // Crosstune goes behind the app the words float over.
        assertTrue(shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).isTaskMovedToBack)
    }

    @Test
    @Config(qualifiers = "w411dp-h2000dp-night")
    fun theFloatingWordsUseThePhonesDarkThemeUntilTheAppChoosesAnother() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        demoWords(FakeHearing())
        click(string(R.string.floating_float))
        val host = checkNotNull(FloatingLyricsService.host)
        assertTrue(host.dark)

        val model = ViewModelProvider(checkNotNull(controller).get())[MainViewModel::class.java]
        composeRule.runOnIdle { model.selectTheme(ThemeMode.LIGHT) }
        assertFalse(host.dark)
        composeRule.runOnIdle { model.selectTheme(ThemeMode.DARK) }
        assertTrue(host.dark)
    }

    @Test
    @Config(sdk = [33])
    fun theFloatButtonShowsHowToLetItAndFloatsOnceAllowed() {
        ShadowSettings.setCanDrawOverlays(false)
        demoWords(FakeHearing())
        // Shown how first, which can be put off.
        click(string(R.string.floating_float))
        waitForText(string(R.string.floating_permission_title))
        click(string(R.string.setup_skip_for_now))
        assertFalse(shown(string(R.string.floating_permission_title)))
        assertEquals(null, shadowOf(app).nextStartedActivity)

        click(string(R.string.floating_float))
        click(string(R.string.fix_open_settings))
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, shadowOf(app).nextStartedActivity.action)
        // Back, allowed: Android 13 asks about their notification once, and they float either way.
        ShadowSettings.setCanDrawOverlays(true)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        composeRule.waitForIdle()
        assertTrue(prefs().getBoolean("asked_floating_notifications", false))
        val activity = checkNotNull(controller).get()
        val request = checkNotNull(shadowOf(activity).lastRequestedPermission)
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(activity).grantPermissions(*request.requestedPermissions)
        activity.answer(request, PackageManager.PERMISSION_GRANTED)
        composeRule.waitForIdle()
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStartedService.component) { "Expected shadowOf(app).nextStartedService.component to be non-null" }.className)
    }

    @Test
    fun theFloatButtonLeftUnallowedFloatsNothingLater() {
        ShadowSettings.setCanDrawOverlays(false)
        demoWords(FakeHearing())
        click(string(R.string.floating_float))
        click(string(R.string.fix_open_settings))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        composeRule.waitForIdle()
        assertEquals(null, shadowOf(app).nextStartedService)
        // Put off, allowing it later doesn't float them out of the blue.
        click(string(R.string.setup_skip_for_now))
        ShadowSettings.setCanDrawOverlays(true)
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().resume()
        composeRule.waitForIdle()
        assertEquals(null, shadowOf(app).nextStartedService)
    }

    @Test
    fun withShizukuTheFloatButtonLetsItAndFloatsInOneTap() {
        ShadowSettings.setCanDrawOverlays(false)
        val shell = FakeShell { command -> if ("SYSTEM_ALERT_WINDOW" in command) ShadowSettings.setCanDrawOverlays(true); true }
        MainActivity.shellFactory = { listOf(shell) }
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        demoWords(FakeHearing())
        click(string(R.string.floating_float))
        val user = (android.os.Process.myUid() / 100_000).toString()
        assertEquals(
            listOf(
                // Lyrics hear music apps' own sound cleanly, without Android asking each time.
                listOf("appops", "set", "--user", user, app.packageName, "android:project_media", "allow"),
                listOf("appops", "set", "--user", user, app.packageName, "SYSTEM_ALERT_WINDOW", "allow"),
                // Locked, the words unlock from their notification, which Android 13 asks about.
                listOf("pm", "grant", "--user", user, app.packageName, Manifest.permission.POST_NOTIFICATIONS)
            ),
            shell.ran
        )
        waitUntil(TIMEOUT_MS) { shadowOf(app).nextStartedService?.component?.className == FloatingLyricsService::class.java.name }
        assertFalse(shown(string(R.string.floating_permission_title)))
    }

    @Test
    fun aLinkOnlyHandedOnWhileTheWordsFloatLeavesThemFloating() {
        // Links go straight to another player; this one is a song, already in Recent.
        prefs().edit().putBoolean("links_in_crosstune", false).commit()
        DestinationStore(prefs()).apply { setDefault(addCustom("Player", "player://search/{query}")) }
        val link = "https://music.apple.com/us/song/1109658204"
        HistoryStore(prefs()).add(HistoryEntry((MusicLinks.parse(link) as LinkInput.Link).link, MusicMetadata("Iris", "Band")))
        floatOverApps(FakeHearing())
        val first = checkNotNull(controller) { "Expected controller to be non-null" }.get()
        // Reaching the screen that floats them, as Android does: in sight first, then the link.
        checkNotNull(controller) { "Expected controller to be non-null" }.start()
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStoppedService.component) { "Expected shadowOf(app).nextStoppedService.component to be non-null" }.className)
        checkNotNull(controller) { "Expected controller to be non-null" }.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        checkNotNull(controller) { "Expected controller to be non-null" }.resume()
        waitUntil(TIMEOUT_MS) { shadowOf(app).peekNextStartedActivity() != null }
        val opened = shadowOf(app).nextStartedActivity
        assertEquals("player://search/Iris%20Band", opened.dataString)
        // In a task of its own, so Crosstune stepping back doesn't take it along.
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStartedService.component) { "Expected shadowOf(app).nextStartedService.component to be non-null" }.className)
        assertFalse(first.isFinishing)
        // The words they float are still there, and opening Crosstune shows them, not the hand-off.
        val model = ViewModelProvider(first)[MainViewModel::class.java]
        assertEquals("Demo", model.uiState.lyricsFor?.title)
        assertFalse(model.uiState.handingOff)

        // A link reaching a new screen, over another app, leaves the words floating from the first.
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, Intent(app, FloatingLyricsService::class.java)).create().startSettled()
        composeRule.waitForIdle()
        val host = FloatingLyricsService.host
        val second = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(link))).setup()
        waitUntil(TIMEOUT_MS) { shadowOf(app).peekNextStartedActivity() != null }
        assertEquals("player://search/Iris%20Band", shadowOf(app).nextStartedActivity.dataString)
        assertTrue(second.get().isFinishing)
        assertNull(shadowOf(app).nextStoppedService)
        assertSame(host, FloatingLyricsService.host)
        second.destroy()
        assertSame(host, FloatingLyricsService.host)
        floating.destroy()
    }

    @Test
    fun bringingForwardTheChosenMusicAppCanLeaveThePreviousLyricsFloating() {
        val apple = MusicService.APPLE_MUSIC.packageName
        val launcher = ComponentName(apple, "ExamplePlayer")
        shadowOf(app.packageManager).apply {
            installPackage(installedApp(apple, "Apple Music"))
            addActivityIfNotPresent(launcher)
            addIntentFilterForActivity(launcher, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        val phone = FakePlayback().apply { access = true }
        MainActivity.playbackFactory = { phone }
        prefs().edit().putString("default_target", "SPOTIFY").commit()
        val link = "https://open.spotify.com/track/11dFghVXANMlKmJXsNCbNl"
        HistoryStore(prefs()).add(HistoryEntry((MusicLinks.parse(link) as LinkInput.Link).link, MusicMetadata("Iris", "Band")))
        val floating = floatOverApps(FakeHearing())
        val screen = checkNotNull(controller)
        try {
            phone.playing.value = Following(PlaybackClock(60_000, SystemClock.elapsedRealtime()), "Apple Music", canSeek = true, appPackage = apple)
            fake.handler = { request ->
                FakeSpotify.html(request, """{"results":[{"trackName":"Iris","artistName":"Band","trackViewUrl":"https://music.apple.com/us/song/1"}]}""")
            }
            screen.start().newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))).resume()
            waitUntil(TIMEOUT_MS) { controllerModel().uiState.showDestinationPicker }
            waitForText(string(R.string.picker_title))
            assertNull(FloatingLyricsService.host)

            click(string(R.string.open_in_apple_music))

            waitUntil(TIMEOUT_MS) { shadowOf(app).peekNextStartedActivity() != null }
            assertEquals(launcher, shadowOf(app).nextStartedActivity.component)
            assertFalse(screen.get().isFinishing)
            val service = checkNotNull(shadowOf(app).nextStartedService)
            assertEquals(FloatingLyricsService::class.java.name, service.component?.className)
            assertEquals("Demo", controllerModel().uiState.lyricsFor?.title)
        } finally {
            floating.destroy()
        }
    }

    @Test
    fun floatingWordsCloseFromThemselvesTheNotificationOrCrosstuneClosing() {
        prefs().edit().putString("theme", "LIGHT").commit()
        val floating = floatOverApps(FakeHearing(), background = 0.6f)
        tapWords()
        click(string(R.string.floating_close))
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)

        floating.command(FloatingLyricsService.ACTION_CLOSE)
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)

        checkNotNull(controller) { "Expected controller to be non-null" }.destroy()
        controller = null
        assertEquals(null, FloatingLyricsService.host)
    }

    @Test
    fun closingTheFloatingWordsStopsListeningAlongTillCrosstuneIsBack() {
        val hearing = FakeHearing()
        val floating = floatOverApps(hearing)
        // Floating, they listen along, out of sight.
        hearing.song("Demo", 3.0)
        waitUntil(TIMEOUT_MS) { hearing.listens == 3 }
        floating.command(FloatingLyricsService.ACTION_CLOSE)
        composeRule.waitForIdle()
        hearing.song("Demo", 4.0)
        Thread.sleep(200)
        composeRule.waitForIdle()
        assertEquals(3, hearing.listens)
        // Back in sight, they listen along again.
        checkNotNull(controller) { "Expected controller to be non-null" }.restart()
        waitUntil(TIMEOUT_MS) { hearing.listens > 3 }
    }

    @Test
    fun closingFloatingWordsStopsFollowingSongsUntilCrosstuneReturns() {
        timedWordsOfAnySong()
        inRecent("Demo")
        val phone = appPlaying("Demo")
        launch()
        openWordsFromRecent("Demo")
        val floating = floatNow()
        phone.goesOnTo("Other")
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricsFor?.title == "Other" }

        floating.command(FloatingLyricsService.ACTION_CLOSE)
        phone.goesOnTo("Third")
        composeRule.settle(controller?.get())
        assertEquals("Other", controllerModel().uiState.lyricsFor?.title)

        checkNotNull(controller).restart().resume()
        waitForText("Third one")
    }

    @Test
    fun withoutAnythingToFloatOutOfOrAllowedTheWindowStopsAtOnce() {
        FloatingLyricsService.host = null
        FloatingLyricsService.covering = false
        val alone = Robolectric.buildService(FloatingLyricsService::class.java).create().startCommand(0, 1)
        assertTrue(shadowOf(alone.get()).isStoppedBySelf)
        // Nothing binds to it: it's only started.
        assertEquals(null, alone.get().onBind(Intent()))
        // An unlock from an old notification finds nothing to unlock.
        alone.command(FloatingLyricsService.ACTION_UNLOCK)

        // Taken back in Android's settings since Crosstune was left.
        val hearing = FakeHearing()
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        demoWords(hearing)
        click(string(R.string.floating_float))
        val started = shadowOf(app).nextStartedService
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        ShadowSettings.setCanDrawOverlays(false)
        val service = Robolectric.buildService(FloatingLyricsService::class.java, started).create().startCommand(0, 1).get()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(windowViews(service).none { (it.layoutParams as WindowManager.LayoutParams).type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY })
        // Crosstune is told, so it doesn't listen along for words that aren't there.
        composeRule.settle(controller?.get())
        val listens = hearing.listens
        hearing.song("Demo", 4.0)
        Thread.sleep(200)
        composeRule.settle(controller?.get())
        assertEquals(listens, hearing.listens)
    }

    @Test
    fun floatingWordsWithoutTheMicrophoneOpenCrosstuneToAskForIt() {
        val hearing = FakeHearing()
        val floating = floatOverApps(hearing)
        tapWords()
        click(string(R.string.lyrics_stop_listening))
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        click(string(R.string.lyrics_listen_along))
        assertEquals(MainActivity::class.java.name, checkNotNull(shadowOf(app).nextStartedActivity.component) { "Expected shadowOf(app).nextStartedActivity.component to be non-null" }.className)
        floating.get()
    }

    /** Google Translate translating each line it's asked into "[line]", or answering [code]. */
    private fun translation(request: okhttp3.Request, code: Int = 200): okhttp3.Response {
        return FakeSpotify.html(request, googleRows(request) { "[$it]" }, code = code)
    }

    /** Google Translate's answer to [request]: each line it asked as [row], and the language it was in. */
    private fun googleRows(request: okhttp3.Request, row: (String) -> String): String =
        org.json.JSONArray(FakeSpotify.bodyOf(request).split("&").map { org.json.JSONArray().put(row(java.net.URLDecoder.decode(it.removePrefix("q="), "UTF-8"))).put("en") }).toString()

    /** MyMemory, where Google Translate can't: answering [code], with each row of what it's asked as "[row]". */
    private fun myMemoryTranslation(request: okhttp3.Request, code: Int = 200): okhttp3.Response {
        val rows = request.url.queryParameter("q").orEmpty().split("\n").joinToString("\\n") { "[$it]" }
        return FakeSpotify.html(request, """{"responseData":{"translatedText":"$rows"},"responseStatus":200}""", code = code)
    }

    /**
     * For a test that has Google Translate answer later, with [translationsAnswerNow]: what's asked before that, the song's
     * name's translation still out on the fake's own threads too, keeps the answer it was asked under.
     */
    private fun translationsLaterAnswered() {
        fake.answerAsAsked = true
    }

    /** A request can end before the app reads its answer and asks for more. Wait for the words themselves. */
    private fun waitForFinishedWords(timeoutMs: Long = TIMEOUT_MS) = waitUntil(timeoutMs) { controllerModel().wordsReadyToKeep() }

    /** The title follows the lines in a separate request, after the screen stops saying it's translating. */
    private fun waitForTranslatedTitle() {
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.titleMeaning != null }
        assertEquals("[Demo]", controllerModel().uiState.learning.titleMeaning)
    }

    /**
     * An answer the fake holds until the test lets it go, on the fake's own thread. A wait that runs out lets the answer go
     * early, and a throw there might never reach the test, so it's noted and [holding] fails the test instead: what the
     * test checked meanwhile wasn't checked while held.
     */
    private class Held {
        private val latch = CountDownLatch(1)
        private val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)

        fun await() {
            if (!latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) timedOut.set(true)
        }

        /**
         * Runs [checks] while the answer is held, then lets it go, passing or failing, so no held answer blocks the fake's
         * threads into the next test. A check that failed is the failure reported, not a wait that ran out after it.
         */
        fun <T> holding(checks: () -> T): T {
            val result = try {
                checks()
            } catch (failed: Throwable) {
                latch.countDown()
                throw failed
            }
            latch.countDown()
            assertFalse("A held answer went out after $TIMEOUT_MS ms, before the test let it go", timedOut.get())
            return result
        }
    }

    /** Google Translate answers from now on; everything else, the words too, as before. */
    private fun translationsAnswerNow() {
        val before = fake.handler
        fake.handler = { request -> if (request.url.host == GOOGLE_TRANSLATE_HOST) translation(request) else before(request) }
    }

    /**
     * Hears Demo, whose words LRCLIB has as [synced] lines, or else as [plain] ones; Google Translate,
     * and MyMemory where it can't, answer [translations], and [openAi] for ChatGPT when signed in.
     */
    private fun wordsOf(
        synced: String?,
        plain: String,
        translations: Int = 200,
        openAi: FakeOpenAi? = null,
        title: String = "Demo",
        artist: String = "Band",
        sites: (okhttp3.Request) -> okhttp3.Response? = { null },
        before: () -> Unit = {}
    ) {
        MainActivity.listenAlongPauseMs = 0
        MainActivity.hearingFactory = { FakeHearing().apply { song(title, 2.0, artist = artist) } }
        fake.handler = { request ->
            openAi?.answer(request) ?: sites(request) ?: when (request.url.host) {
                GOOGLE_TRANSLATE_HOST -> translation(request, translations)
                "api.mymemory.translated.net" -> myMemoryTranslation(request, translations)
                else -> {
                    val timed = synced?.let { ""","syncedLyrics":"$it${'"'}""" }.orEmpty()
                    FakeSpotify.html(request, """[{"trackName":"$title","artistName":"$artist","plainLyrics":"$plain"$timed}]""")
                }
            }
        }
        allowMicrophone()
        launch()
        recognize()
        waitForText(title)
        before()
        click(string(R.string.lyrics_button))
    }

    /** What the last report sent said. */
    private fun sentReport(): org.json.JSONObject =
        org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOfLast { it == ReportSender.URL }])

    /** Opens the readings palette. Tapping its button again closes it, so a second call stays put. */
    private fun learnMenu() {
        if (composeRule.onAllNodesWithTag("lyrics-display-options").fetchSemanticsNodes().isEmpty()) {
            val label = string(R.string.lyrics_learn)
            waitUntil(TIMEOUT_MS) { composeRule.onAllNodes((hasText(label) or hasContentDescription(label)) and isEnabled()).fetchSemanticsNodes().size == 1 }
            click(label)
        }
    }

    /** Opens the readings palette with what waits under More unfolded. */
    private fun sizesMenu() {
        learnMenu()
        if (!described(string(R.string.lyrics_words_size))) {
            composeRule.onNodeWithText(string(R.string.more_button)).performScrollTo().performClick()
            composeRule.waitForIdle()
        }
    }

    /** Opens the study card. Tapping its button again closes it, so a second call stays put. */
    private fun studyMenu() {
        if (composeRule.onAllNodesWithTag("lyrics-study-options").fetchSemanticsNodes().isEmpty()) {
            click(string(R.string.lyrics_study))
        }
    }

    /** Opens what the song's about, from the song at the top, at [tab]. */
    private fun aboutSong(tab: Int? = null) {
        click(string(R.string.lyrics_about_song))
        tab?.let { click(string(it)) }
    }

    /**
     * How many times ChatGPT was asked something with [instruction] in its instructions. Opening the song's
     * sheet asks what the song means too, from a network thread, so the count of every request isn't steady.
     */
    private fun FakeOpenAi.askedFor(instruction: String) = asked.count { instruction in it.getString("instructions") }

    /** Signed in with ChatGPT before Crosstune opens, which [openAi] answers for; it answers each feature as asked. */
    private fun signedInWithChatGpt(): FakeOpenAi {
        val openAi = FakeOpenAi(System::currentTimeMillis)
        val file = File(app.noBackupFilesDir, "chatgpt.json").apply { delete() }
        fake.handler = { request -> openAi.answer(request) ?: FakeSpotify.html(request, "") }
        val result = runBlocking {
            ChatGpt(fake.client(), file, app.packageName).signIn(open = { url ->
                openAi.authorize = url.toHttpUrl()
                kotlin.concurrent.thread { openAi.comeBack() }
            })
        }
        assertEquals(ChatGptSignInResult.SIGNED_IN, result)
        openAi.reply = { body ->
            val instructions = body.getString("instructions")
            val input = body.getJSONArray("input").getJSONObject(0).getString("content")
            200 to when {
                "a word in it" in instructions -> FakeOpenAi.stream("""{"meaning": "the heavens", "type": "noun"}""")
                "restore song lyrics written in romaji" in instructions -> FakeOpenAi.stream(org.json.JSONObject(input).getJSONArray("lines").let { lines -> org.json.JSONArray((0 until lines.length()).map { ROMAJI_JAPANESE[lines.getString(it)] ?: lines.getString(it) }) }.toString())
                "restore song lyrics written in Latin letters to Korean" in instructions -> FakeOpenAi.stream(org.json.JSONObject(input).getJSONArray("lines").let { lines -> org.json.JSONArray((0 until lines.length()).map { ROMANIZED_HANGUL[lines.getString(it)] ?: lines.getString(it) }) }.toString())
                "6 to 10 words" in instructions -> FakeOpenAi.stream("""[{"word": "sky", "reading": "", "meaning": "cielo"}, {"word": "Stars", "reading": "", "meaning": "estrellas"}]""")
                "covers and samples" in instructions -> FakeOpenAi.stream("""{"original": {"title": "First Demo", "artist": "Old Band"}, "samples": [{"title": "Beat", "artist": "Drummer"}]}""")
                "get to know the artists" in instructions -> FakeOpenAi.stream("Origin: Rome\n---\nNight pop.\n---\nSunrise · 2020")
                "example sentences" in instructions -> FakeOpenAi.stream("""[{"sentence": "The sky is blue.", "meaning": "El cielo es azul."}]""")
                "You recommend songs" in instructions -> FakeOpenAi.stream("""[{"title": "Moon", "artist": "Luna"}, {"title": "Made Up", "artist": "Nobody"}]""")
                "about this song, in at most 80 words" in instructions -> FakeOpenAi.stream("It's ", "about stars.")
                "you can only help with the song" in instructions -> FakeOpenAi.stream("Because ", "it rhymes.")
                "You check the readings" in instructions -> FakeOpenAi.stream("[{\"line\": 1, \"kanji\": \"君\", \"reading\": \"きみ\"}]")
                "explain that line" in instructions -> FakeOpenAi.stream("Looking up ", "at night.\n--", "-\nA noun and its adjective.")
                "explain the song in four parts" in instructions -> FakeOpenAi.stream("Year: 1985\n---\nA night ", "under the stars.\n---\nCalm · warm\n---\n“Stars”\nThey shine.")
                else -> FakeOpenAi.stream(org.json.JSONArray(input).let { lines -> org.json.JSONArray((0 until lines.length()).map { "«${lines.getString(it)}»" }) }.toString())
            }
        }
        return openAi
    }

    @Test
    fun signedInWithChatGptTheSongIsTranslatedWholeLinesExplainedAndWordsLookedUpInThem() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        // The whole song at once, and Google Translate isn't asked, nor MyMemory.
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        assertTrue(shown("«Night sky»"))
        assertFalse(fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it || "mymemory" in it })

        // A line opens to study; ChatGPT explains it as it writes, and keeps it with the line once saved.
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        click(string(R.string.lyrics_explain_line))
        waitUntil(TIMEOUT_MS) { shown("Looking up at night.") }
        // In its parts, each under its label.
        waitUntil(TIMEOUT_MS) { shown("A noun and its adjective.") }
        assertTrue(shown(string(R.string.explanation_in_song)) && shown(string(R.string.explanation_language)))
        click(string(R.string.lyrics_save_line))
        assertEquals("Looking up at night.\n---\nA noun and its adjective.", SavedLinesStore(prefs()).load().single().explanation)

        // A word in it means what it does in that line.
        val line = hasText("Night sky") and androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG)
        waitUntil(TIMEOUT_MS) { runCatching { composeRule.onNode(line).performFirstLinkClick() }.isSuccess }
        waitUntil(TIMEOUT_MS) { shown("the heavens") }
        assertEquals("noun", controllerModel().uiState.word?.type)
        val asked = openAi.asked.last().getJSONArray("input").getJSONObject(0).getString("content")
        assertEquals("Night sky", org.json.JSONObject(asked).getString("line"))
    }

    @Test
    fun signedInTranslationsComeFromChatGptOrGoogleTranslateAsPicked() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        // Over the words, where Google Translate is picked instead.
        learnMenu()
        composeRule.onNodeWithText(string(R.string.setting_translation_server)).performScrollTo()
        click(string(R.string.setting_translation_server))
        click("Google Translate")
        assertFalse(prefs().getBoolean("translation_chatgpt", true))
        // The words are translated again, by Google Translate now.
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
    }

    @Test
    fun howEarlyLinesLightIsSetOverTheWords() {
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        sizesMenu()
        // Words in Latin letters have one layer to add, which needs no caption.
        assertFalse(shown(string(R.string.lyrics_add)))
        // A moment before the voice unless set otherwise, said beside it.
        assertTrue(shown("0.4 sec"))
        // With no translation showing, nothing about one to set.
        assertFalse(shown(string(R.string.setting_translate_into)))
        composeRule.onNode(hasContentDescription(string(R.string.setting_lines_early))).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(LINES_EARLY_STEPS.indexOf(1_000L).toFloat())) }
        composeRule.waitForIdle()
        assertEquals(1_000L, prefs().getLong("lines_early_ms", 0))
        assertTrue(shown("1 sec"))
    }

    @Test
    fun lyricsCanBeTranslatedIntoALanguageOtherThanTheApps() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        wordsOf(null, "Night sky\\nStars")
        learnMenu()
        fun into() = composeRule.onNodeWithText(string(R.string.setting_translate_into)).performScrollTo().performClick()
        // Right under the layer it changes, over the sizes.
        val row = composeRule.onNodeWithText(string(R.string.setting_translate_into)).getBoundsInRoot()
        assertTrue(row.top >= composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).getBoundsInRoot().bottom)
        assertTrue(row.bottom <= composeRule.onNodeWithText(string(R.string.more_button)).getBoundsInRoot().top)
        into()
        // Each language by its flag.
        assertTrue(shown("🇦🇷"))
        assertTrue(shown("🇯🇵"))
        composeRule.onNodeWithText("日本語").performClick()
        composeRule.waitForIdle()
        assertEquals("ja", prefs().getString("translate_into", null))
        composeRule.onNodeWithText("日本語").assertExists()

        // Or into one as it's spoken somewhere; the menu marks the one it's set to.
        into()
        composeRule.onNode(hasText("日本語") and isSelected()).assertExists()
        composeRule.onNodeWithText("Español (Argentina)").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("es-AR", prefs().getString("translate_into", null))

        // Back to the app's own language.
        into()
        composeRule.onAllNodesWithText(string(R.string.translate_into_app_language)).onLast().performClick()
        composeRule.waitForIdle()
        assertNull(prefs().getString("translate_into", null))
    }

    @Test
    fun whatTheWordsAreTranslatedIntoAndTheLanguagesLeftAloneAreSetOverTheWords() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        wordsOf(null, "Night sky\\nStars")
        learnMenu()
        // Signed out, Google Translate is all there is, so there's no one to pick.
        assertFalse(shown(string(R.string.setting_translation_server)))
        // The languages left alone are set once, so they wait with the sizes. None at first, and it says so.
        assertFalse(shown(string(R.string.setting_untranslated)))
        composeRule.onNodeWithText(string(R.string.more_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(shown(string(R.string.untranslated_none)))
        composeRule.onNodeWithText(string(R.string.setting_untranslated)).performScrollTo().performClick()
        // As many as wanted, with the list staying open.
        composeRule.onNodeWithText("English").performClick()
        composeRule.onNodeWithText("Français").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("en", "fr"), prefs().getStringSet("untranslated_languages", null))
        // Picked again, one is translated again.
        composeRule.onNodeWithText("English").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("fr"), prefs().getStringSet("untranslated_languages", null))
        // Beside the setting, the ones picked, as well as in the list.
        composeRule.onAllNodesWithText("Français").assertCountEquals(2)
        composeRule.onAllNodesWithText("English").assertCountEquals(1)
    }

    @Test
    fun theModelAskedIsPickedInSettingsAndTranslatesAnew() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        openAi.models = { 200 to FakeOpenAi.modelsJson("gpt-6.1-sol" to "list", "gpt-6.1-luna" to "list") }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        assertEquals("gpt-6.1-luna", openAi.asked.last().getString("model"))
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        click(string(R.string.settings_button))
        click(string(R.string.settings_chatgpt_title))
        composeRule.onNodeWithText(string(R.string.chatgpt_model)).performScrollTo()
        click(string(R.string.chatgpt_model))
        click("gpt-6.1-sol")
        assertEquals("gpt-6.1-sol", prefs().getString("chatgpt_model", null))
        // Translated again, by the model picked.
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { openAi.asked.last().getString("model") == "gpt-6.1-sol" }
    }

    @Test
    fun theWordsAreClosedByASwipeDownFromTheTopNotByPullingThemDown() {
        wordsOf(null, "Night sky\\nStars")
        waitUntil(TIMEOUT_MS) { shown("Night sky") }
        // Pulled down from the first line, they only scroll, which they can't: they stay.
        composeRule.onNode(hasText("Night sky")).performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertTrue(shown("Night sky"))
        // From the top of the screen, it closes them.
        composeRule.onRoot().performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown("Night sky") }
    }

    @Test
    fun anAnswerOfPlainWordsIsShownAsItIs() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("explain the song in four parts" in body.getString("instructions")) 200 to FakeOpenAi.stream("A song about the night sky.") else answers(body) }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        aboutSong()
        waitForText("A song about the night sky.")
    }

    @Test
    fun whatTheSongMeansIsInTheTranslateMenuSignedIn() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        val explained = openAi.reply
        openAi.reply = { body -> if ("explain the song in four parts" in body.getString("instructions")) 500 to "" else explained(body) }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        aboutSong()
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_song_meaning_failed)) }
        // Asked again, it's explained.
        openAi.reply = explained
        click(string(R.string.retry_button))
        waitUntil(TIMEOUT_MS) { shown("A night under the stars.") }
        // What's known about it as a table, its story, mood as chips and its key line with what it means.
        assertTrue(shown("Year") && shown("1985") && shown("Calm") && shown("warm") && shown("“Stars”") && shown("They shine."))
        // The key line sits right of its bar: 3dp bar and 12dp gap, past the story's edge.
        val edge = { text: String -> composeRule.onNode(hasText(text)).fetchSemanticsNode().boundsInRoot.left }
        assertEquals(15 * app.resources.displayMetrics.density, edge("“Stars”") - edge("A night under the stars."), 0.5f)
        val asked = openAi.asked.count { "explain the song in four parts" in it.getString("instructions") }
        // Closed and opened again, it's there, not asked again.
        composeRule.onNode(hasText("A night under the stars.")).performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown("A night under the stars.") }
        aboutSong()
        waitForText("A night under the stars.")
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.songExplanation?.done == true }
        assertEquals(asked, openAi.asked.count { "explain the song in four parts" in it.getString("instructions") })
    }

    @Test
    fun aLineExplainedCanBeAskedAboutAgainAndAgain() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        // Nothing to ask about before it's explained.
        assertFalse(shown(string(R.string.lyrics_ask_line)))
        click(string(R.string.lyrics_explain_line))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_ask_line)) }
        composeRule.onNode(hasText(string(R.string.lyrics_ask_line))).performTextInput("Why night?")
        click(string(R.string.lyrics_ask_send))
        waitUntil(TIMEOUT_MS) { shown("Because it rhymes.") }
        assertTrue(shown("Why night?"))
        // The next question goes with the last one and its answer.
        composeRule.onNode(hasText(string(R.string.lyrics_ask_line))).performTextInput("And stars?")
        click(string(R.string.lyrics_ask_send))
        waitUntil(TIMEOUT_MS) { openAi.asked.last().getJSONArray("input").getJSONObject(0).getString("content").endsWith("Question: And stars?") }
        assertTrue(openAi.asked.last().getJSONArray("input").getJSONObject(0).getString("content").contains("Question: Why night?\nAnswer: Because it rhymes."))
        // Failing says so.
        val answers = openAi.reply
        openAi.reply = { 500 to "" }
        composeRule.onNode(hasText(string(R.string.lyrics_ask_line))).performTextInput("Again?")
        click(string(R.string.lyrics_ask_send))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_ask_failed)) }
        // An unanswered question is not part of the history sent on the next attempt.
        openAi.reply = answers
        composeRule.onNode(hasText(string(R.string.lyrics_ask_line))).performTextInput("Which words rhyme?")
        click(string(R.string.lyrics_ask_send))
        fun lastPrompt() = openAi.asked.last().getJSONArray("input").getJSONObject(0).getString("content")
        waitUntil(TIMEOUT_MS) { lastPrompt().endsWith("Question: Which words rhyme?") }
        assertFalse(lastPrompt().contains("Question: Again?"))
    }

    @Test
    fun kanjiAreReadAsTheyreSungWhereALyricsSiteSaysAndLinesKeptAreReadSoButOnesPutRightByHand() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよる","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よる"]]},""" +
                """{"text":"都会の朝","reading":"とかいのあした","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["朝","あした"]],"byHand":true}]"""
        ).commit()
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        wordsOf(null, "都会の夜\\n都会の朝", sites = { request ->
            when {
                request.url.host != "utaten.com" -> null
                request.url.encodedPath == "/search" ->
                    FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                else -> FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br />${ruby("都会", "まち")}の${ruby("朝", "あさ")}<br /></div>""")
            }
        })
        // The dictionary reads 都会 as とかい; it's sung まち.
        waitUntil(TIMEOUT_MS) { readingShown("まち") }
        assertFalse(readingShown("とかい"))
        val kept = SavedLinesStore(prefs()).load()
        assertEquals("まちのよる", kept.first { it.text == "都会の夜" }.reading)
        // Where it's put right by hand, before that was marked, it stays so: the dictionary reads 朝 あさ. The rest is read as it's sung.
        assertEquals("まちのあした", kept.first { it.text == "都会の朝" }.reading)
        assertEquals(Ruby("朝", "あした", Reader.USER), kept.first { it.text == "都会の朝" }.ruby?.last())
    }

    /** UtaTen's answer for a song it hasn't: its search, saying it found no words. */
    private fun utaTenHasNone(request: okhttp3.Request) =
        FakeSpotify.html(request, """<section class="contentBox"><div class="contentBox__body"><p class="noItem">ごめんなさい。歌詞が見つかりませんでした。<br /></p></div></section>""")

    /** Kept as a version before [Readings.VERSION] 4 kept them, which read 三本 as さんほん: no word of what read them. */
    private val keptBeforeVersion4 =
        """{"text":"三本の花","reading":"さんほんのはな","romanized":"sanhon no hana","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["花","はな"]]},""" +
            """{"text":"三本の木","reading":"さんほんのき","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["木","き"]],"byHand":true},""" +
            """{"text":"都会の三本","reading":"まちのさんほん","title":"Demo","artist":"Band","ruby":[["都会","まち","utaten"],["の",null],["三本","さんほん"]]},""" +
            """{"text":"三本","reading":"さんほん","translation":"three","title":"Demo","artist":"Band","line":"三本の花"}"""

    @Test
    fun linesKeptReadByAnOlderDictionaryAreReadAsTheDictionaryReadsThemNowButForWhatItDidntRead() {
        prefs().edit().putString("saved_lines", "[$keptBeforeVersion4]").commit()
        // UtaTen hasn't the song, and ChatGPT isn't signed in: the dictionary's readings are all there are.
        wordsOf(null, "三本の花\\n三本の木\\n都会の三本", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { readingShown("さんぼん") }
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().first { it.text == "三本の花" }.reading == "さんぼんのはな" }
        val kept = SavedLinesStore(prefs()).load()
        val line = kept.first { it.text == "三本の花" }
        assertEquals(listOf(Ruby("三本", "さんぼん"), Ruby("の"), Ruby("花", "はな")), line.ruby)
        assertEquals("sanbon no hana", line.romanized)
        assertEquals(Readings.VERSION, readWith("三本の花", "Demo"))
        // Put right by hand, it stays so.
        assertEquals("さんほんのき", kept.first { it.text == "三本の木" }.reading)
        // UtaTen's まち stays, and the dictionary's 三本 is read as it is now.
        val sung = kept.first { it.text == "都会の三本" }
        assertEquals("まちのさんぼん", sung.reading)
        assertEquals(Ruby("都会", "まち", Reader.SUNG), sung.ruby?.first())
        // A word kept has ChatGPT's reading, which the dictionary leaves.
        assertEquals("さんほん", kept.first { it.line != null }.reading)
    }

    /**
     * The line 都会の夜 kept read as it's sung, まち, before what read it was marked, once its song's words are read
     * again and UtaTen answers as [utaTen] does.
     */
    private fun keptSungUnmarked(utaTen: (okhttp3.Request) -> okhttp3.Response): SavedLine {
        val kept = """{"text":"都会の夜","reading":"まちのよる","title":"Demo","artist":"Band","ruby":[["都会","まち"],["の",null],["夜","よる"]]}"""
        prefs().edit().putString("saved_lines", "[$kept]").commit()
        wordsOf(null, "都会の夜", sites = { request -> utaTen(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { it.toHttpUrl().host == "utaten.com" } && readingShown("よる") }
        composeRule.waitForIdle()
        return SavedLinesStore(prefs()).load().single()
    }

    @Test
    fun aReadingKeptAsItsSungButUnmarkedStaysAndIsMarkedWhenUtaTenSingsItSo() {
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        val line = keptSungUnmarked { request ->
            if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
            else FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br /></div>""")
        }
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().ruby?.first()?.by == Reader.SUNG }
        assertEquals("まちのよる", SavedLinesStore(prefs()).load().single().reading)
        assertEquals("都会の夜", line.text)
    }

    @Test
    fun aReadingKeptAsItsSungButUnmarkedIsTheDictionarysOnceUtaTenHasNoneForTheSong() {
        // Kept unmarked, it can't be told from the dictionary's: with nothing from UtaTen nor ChatGPT, the dictionary's is all there is.
        keptSungUnmarked(::utaTenHasNone)
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().reading == "とかいのよる" }
    }

    @Test
    fun aReadingKeptAsItsSungButUnmarkedStaysAsKeptWhenUtaTenCantBeAsked() {
        val kept = keptSungUnmarked { request -> FakeSpotify.html(request, "", code = 503) }
        assertEquals("まちのよる", kept.reading)
        assertEquals(listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("夜", "よる")), kept.ruby)
        assertNull(readWith("都会の夜", "Demo"))
    }

    @Test
    fun aReadingKeptAsItsSungButUnmarkedStaysAsKeptWhenUtaTenAnswersWithAPageItDoesntWrite() {
        // A page that asks whether it's a person, say: not a search that found nothing.
        val kept = keptSungUnmarked { request -> FakeSpotify.html(request, "<html><body>Just a moment...</body></html>") }
        assertEquals("まちのよる", kept.reading)
        assertEquals(listOf(Ruby("都会", "まち"), Ruby("の"), Ruby("夜", "よる")), kept.ruby)
    }

    /** UtaTen's search finding Demo by Band, and its page, which sings 都会 as まち and 夜 as よる. */
    private fun utaTenSingsMachi(request: okhttp3.Request): okhttp3.Response {
        val ruby = { kanji: String, kana: String -> """<span class="ruby"><span class="rb">$kanji</span><span class="rt">$kana</span></span>""" }
        return if (request.url.encodedPath == "/search") FakeSpotify.html(request, """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
        else FakeSpotify.html(request, """<div class="hiragana" >${ruby("都会", "まち")}の${ruby("夜", "よる")}<br /></div>""")
    }

    private fun lrclibRequests() = fake.requestedUrls.count { it.toHttpUrl().host == "lrclib.net" }

    /** The words shown closed, as they're kept, and opened again: kept, so LRCLIB isn't asked again. */
    private fun closedAndOpenedAgain(timeoutMs: Long = TIMEOUT_MS, meanwhile: () -> Unit = {}) {
        val looked = closedAndOpenedHolding(meanwhile)
        waitForFinishedWords(timeoutMs)
        assertEquals(looked, lrclibRequests())
    }

    /**
     * [closedAndOpenedAgain] for a test that holds an answer meanwhile, so the words can't finish until it lets go:
     * how often LRCLIB was asked before, for the test to check once it has.
     */
    private fun closedAndOpenedHolding(meanwhile: () -> Unit): Int {
        val looked = lrclibRequests()
        composeRule.runOnIdle { controllerModel().dismissLyrics() }
        meanwhile()
        click(string(R.string.lyrics_button))
        composeRule.waitForIdle()
        return looked
    }

    /** Lets what's still being worked out away from the screen finish, as the fakes answer at once. */
    private fun settle() {
        val looper = shadowOf(Looper.getMainLooper())
        // Neither a frozen test clock nor a task that keeps posting another can hold the wait open.
        repeat(25) {
            var left = 100
            while (left-- > 0 && !looper.isIdle) looper.runOneTask()
            Thread.sleep(20)
        }
    }

    @Test
    fun aSungReadingUtaTenCouldntGiveIsAskedForAgainWhenTheWordsShowAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val up = java.util.concurrent.atomic.AtomicBoolean(false)
        wordsOf(null, "都会の夜", sites = { request ->
            when {
                request.url.host != "utaten.com" -> null
                up.get() -> utaTenSingsMachi(request)
                else -> throw java.io.IOException("offline")
            }
        })
        waitUntil(TIMEOUT_MS) { utatenRequests() > 0 && readingShown("とかい") }
        waitForFinishedWords()
        val asked = utatenRequests()
        closedAndOpenedAgain { up.set(true) }
        // UtaTen couldn't be asked then, so it's asked now, and the words read as they're sung.
        waitUntil(TIMEOUT_MS) { readingShown("まち") }
        assertTrue(utatenRequests() > asked)
    }

    @Test
    fun aSongUtaTenHasNoPageForIsntAskedForAgainWhenItsWordsShowAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        wordsOf(null, "都会の夜", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { utatenRequests() > 0 && readingShown("とかい") }
        waitForFinishedWords()
        assertFalse(controllerModel().uiState.learning.readingsUnfinished)
        val asked = utatenRequests()
        val disk = File(app.cacheDir, "kept_words.json")
        composeRule.runOnIdle { controllerModel().keep() }
        waitUntil(TIMEOUT_MS) { disk.exists() && runBlocking { LookupCache(disk, Dispatchers.Unconfined).entries().isNotEmpty() } }
        val kept = runBlocking { LookupCache(disk, Dispatchers.Unconfined).entries() }.single().second
        val restored = requireNotNull(KeptWords.from(kept))
        assertEquals("都会の夜", restored.lyrics)
        assertFalse(restored.learning.readingsUnfinished)
        closedAndOpenedAgain()
        waitUntil(TIMEOUT_MS) { readingShown("とかい") }
        assertEquals(asked, utatenRequests())
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        launch()
        recognize()
        waitForSongCardLyrics()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { readingShown("とかい") }
        waitForFinishedWords()
        assertFalse(controllerModel().uiState.learning.readingsUnfinished)
        assertEquals(asked, utatenRequests())
    }

    @Test
    fun readingsChatGptCouldntCheckAreCheckedAgainWhenTheWordsShowAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        val up = java.util.concurrent.atomic.AtomicBoolean(false)
        openAi.reply = { body -> if (!up.get() && "You check the readings" in body.getString("instructions")) 500 to "" else answers(body) }
        wordsOf(null, "都会の夜", openAi = openAi, sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { openAi.askedFor("You check the readings") > 0 && readingShown("とかい") }
        settle()
        val asked = openAi.askedFor("You check the readings")
        closedAndOpenedAgain { up.set(true) }
        waitUntil(TIMEOUT_MS) { openAi.askedFor("You check the readings") > asked }
    }

    @Test
    fun readingsMadeBeforeUniDicCameAreReadWithItWhenTheWordsShowAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        // Not fetched here: on a metered network, say.
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { false }) }
        wordsOf(null, "君が溢した涙", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { utatenRequests() > 0 && readingShown("なみだ") }
        settle()
        assertFalse(readingShown("こぼ"))
        // UniDic comes meanwhile, as for another song shown on Wi-Fi.
        closedAndOpenedAgain(UNIDIC_MS) { TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files")) }
        waitUntil(UNIDIC_MS) { readingShown("こぼ") }
    }

    @Test
    fun wordsWaitForUniDicOnThePhoneToBeReadRatherThanBeingReadWithoutItFirst() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        val loading = Gate().apply { held = true }
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { false }, ioDispatcher = loading) }
        wordsOf(null, "君が溢した涙", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { loading.queued.isNotEmpty() }
        settle()
        assertTrue(controllerModel().uiState.learning.lines.isEmpty())
        loading.letGo()
        waitUntil(UNIDIC_MS) { readingShown("こぼ") }
        assertFalse(controllerModel().uiState.learning.readingsUnfinished)
    }

    @Test
    fun linesKeptReadAgainAsTheAppStartsAreReadWithUniDicOnThePhone() {
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { false }) }
        prefs().edit().putString("saved_lines", """[{"text":"君が溢した涙","reading":"きみがあふしたなみだ","title":"Demo","artist":"Band","readWith":3}]""").commit()
        launch()
        waitUntil(UNIDIC_MS) { readWith("君が溢した涙", "Demo") == Readings.VERSION }
        assertTrue("こぼ" in SavedLinesStore(prefs()).load().single().reading.orEmpty())
    }

    @Test
    fun aLineKeptFollowsItsWordsWhenTheyChangeWithWhatWasPutRightInIt() {
        prefs().edit().putBoolean("lyrics_readings", true).putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"まちのよ","title":"Demo","artist":"Band","ruby":[["都会","まち","utaten"],["の",null],["夜","よ","user"]],"byHand":true,"readWith":${Readings.VERSION}}]"""
        ).commit()
        val movedWithoutCorrection = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (key == "saved_lines") {
                val line = SavedLinesStore(preferences).load().singleOrNull()
                if (line?.text == "都会の夜に" && line.ruby.orEmpty().none { it.by == Reader.USER }) movedWithoutCorrection.set(true)
            }
        }
        prefs().registerOnSharedPreferenceChangeListener(listener)
        // Found again with a word more, and UtaTen has none for it now.
        wordsOf(null, "都会の夜に", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        // The marks are laid away from the screen, after the line takes its new words.
        waitUntil(TIMEOUT_MS) { utatenRequests() > 0 && SavedLinesStore(prefs()).load().single().ruby.orEmpty().any { it.by == Reader.USER } }
        settle()
        val line = SavedLinesStore(prefs()).load().single()
        prefs().unregisterOnSharedPreferenceChangeListener(listener)
        assertFalse("The moved line was saved without the user's correction", movedWithoutCorrection.get())
        assertEquals("都会の夜に", line.text)
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("夜", "よ", Reader.USER)), line.ruby.orEmpty().filter { it.reading != null })
        assertEquals("まちのよに", line.reading)
        assertTrue(line.readByHand)
        // Practised as it's kept now.
        assertEquals(listOf(line), controllerModel().uiState.savedLines)
    }

    @Test
    fun aMovedLineKeepsANewerTimingAndTranslation() {
        aLineMovesWhile { store, old ->
            store.replaceAll(listOf(old to old.copy(
                startMs = 7_000, endMs = 9_000, nextMs = 10_000, lengthMs = 200_000,
                leadMs = 800, app = "demo.player", artworkUrl = "https://example.invalid/cover", translation = "New translation"
            )))
        }
        val moved = SavedLinesStore(prefs()).load().single()
        assertEquals("Night sky above", moved.text)
        assertEquals(7_000L, moved.startMs)
        assertEquals(9_000L, moved.endMs)
        assertEquals(10_000L, moved.nextMs)
        assertEquals(200_000L, moved.lengthMs)
        assertEquals(800L, moved.leadMs)
        assertEquals("demo.player", moved.app)
        assertEquals("https://example.invalid/cover", moved.artworkUrl)
        assertEquals("New translation", moved.translation)
    }

    @Test
    fun aMovedLineKeepsTheWholeNewTimingWhenOnlyItsStartChanged() {
        aLineMovesWhile(timed = true) { store, old ->
            store.replaceAll(listOf(old to old.copy(startMs = 4_000)))
        }
        val moved = SavedLinesStore(prefs()).load().single()
        assertEquals(4_000L, moved.startMs)
        assertEquals(5_000L, moved.endMs)
        assertEquals(6_000L, moved.nextMs)
    }

    @Test
    fun aLineSavedAtTheDestinationWhileAMoveWaitsIsNotDuplicated() {
        aLineMovesWhile { store, old ->
            store.addAll(listOf(old.copy(text = "Night sky above", translation = "Kept separately", interval = 8, due = 123_000)))
        }
        val kept = SavedLinesStore(prefs()).load()
        assertEquals(kept.size, kept.distinctBy { Triple(it.text, it.title, it.artist) }.size)
        val destination = kept.single { it.text == "Night sky above" }
        assertEquals("Kept separately", destination.translation)
        assertEquals(8, destination.interval)
        assertEquals(123_000L, destination.due)
        assertTrue(kept.any { it.text == "Night sky" })
    }

    @Test
    fun aWordSavedAtTheDestinationWhileAMoveWaitsIsNotDuplicated() {
        aLineMovesWhile { store, old ->
            store.addAll(listOf(old.copy(text = "Night sky above", line = "Under the Night sky above", translation = "Kept word", interval = 8)))
        }
        val kept = SavedLinesStore(prefs()).load()
        assertEquals(kept.size, kept.distinctBy { Triple(it.text, it.title, it.artist) }.size)
        val destination = kept.single { it.text == "Night sky above" }
        assertEquals("Kept word", destination.translation)
        assertEquals("Under the Night sky above", destination.line)
        assertEquals(8, destination.interval)
        assertTrue(kept.any { it.text == "Night sky" })
    }

    /** Hold the move's background work while another save changes the current store. */
    private fun aLineMovesWhile(timed: Boolean = false, change: (SavedLinesStore, SavedLine) -> Unit) {
        val timing = if (timed) ""","start":1000,"end":5000,"next":6000""" else ""
        prefs().edit().putString(
            "saved_lines", """[{"text":"Night sky","title":"Demo","artist":"Band","readWith":${Readings.VERSION}$timing}]"""
        ).commit()
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        val synced = if (timed) "[00:01.00] Night sky above\\n[00:03.00] Clear dawn" else null
        wordsOf(synced, "Night sky above", translations = 503, before = { gate.held = true })
        try {
            waitUntil(TIMEOUT_MS) { gate.queued.isNotEmpty() }
            val store = SavedLinesStore(prefs())
            change(store, store.load().single())
        } finally {
            gate.letGo()
        }
        settle()
    }

    @Test
    fun aLineKeptWithNothingPutRightFollowsItsWordsWhenTheyChange() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよる","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よる"]],"readWith":${Readings.VERSION}}]"""
        ).commit()
        wordsOf(null, "都会の夜に", sites = { request -> utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.savedLines.singleOrNull()?.text == "都会の夜に" }
        settle()
        assertEquals(SavedLinesStore(prefs()).load(), controllerModel().uiState.savedLines)
    }

    @Test
    fun aLineKeptCarriesWhatTheUserPutRightWhenItsWordsChangeWithReadingsOff() {
        // Readings are on unless turned off, and reading the words would keep the line again and show it as kept.
        prefs().edit().putBoolean("lyrics_readings", false).putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよ","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よ","user"]],"byHand":true,"readWith":${Readings.VERSION}}]"""
        ).commit()
        wordsOf(null, "都会の夜に")
        // Nothing reads the words on screen, so the line's read by the dictionary away from it, with the user's 夜.
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.savedLines.singleOrNull()?.let { it.text == "都会の夜に" && it.ruby.orEmpty().any { part -> part.by == Reader.USER } } == true }
        settle()
        val line = SavedLinesStore(prefs()).load().single()
        assertEquals("都会の夜に", line.text)
        assertEquals(Ruby("夜", "よ", Reader.USER), line.ruby.orEmpty().last { it.reading != null })
        assertEquals(listOf(line), controllerModel().uiState.savedLines)
    }

    @Test
    fun readingsReadAgainKeepWhatChatGptPutRightWhileUtaTenIsAskedAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("You check the readings" in body.getString("instructions")) 200 to FakeOpenAi.stream("[{\"line\": 1, \"kanji\": \"夜\", \"reading\": \"よ\"}]") else answers(body) }
        val held = java.util.concurrent.atomic.AtomicBoolean(false)
        val asked = CountDownLatch(1)
        val hold = Held()
        val looked = hold.holding {
            wordsOf(null, "都会の夜", openAi = openAi, sites = { request ->
                when {
                    request.url.host != "utaten.com" -> null
                    held.get() -> {
                        asked.countDown()
                        hold.await()
                        throw java.io.IOException("offline")
                    }
                    else -> throw java.io.IOException("offline")
                }
            })
            // UtaTen couldn't be asked, so they're read again when they show again; ChatGPT put 夜 right meanwhile.
            waitUntil(TIMEOUT_MS) { readingShown("よ") }
            waitForFinishedWords()
            assertTrue(controllerModel().uiState.learning.readingsUnfinished)
            val lrclibBefore = closedAndOpenedHolding { held.set(true) }
            assertTrue(asked.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            composeRule.waitForIdle()
            // Read again, but what ChatGPT put right stays until it answers again.
            assertTrue(readingShown("よ"))
            assertFalse(readingShown("よる"))
            assertEquals(Reader.CHATGPT, controllerModel().uiState.learning.lines.single().parts.last().by)
            lrclibBefore
        }
        // UtaTen fails again once let go, so the words are left to be read again; ChatGPT's 夜 still shows.
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.readingsUnfinished }
        // Kept, they weren't looked up again.
        waitForFinishedWords()
        assertEquals(looked, lrclibRequests())
        assertTrue(readingShown("よ"))
    }

    @Test
    fun aLineKeptIsReadAsItsSungWhenChatGptCantCheckTheWords() {
        prefs().edit().putBoolean("lyrics_readings", true).putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよる","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よる"]],"readWith":${Readings.VERSION}}]"""
        ).commit()
        // UniDic is on the phone already, so only ChatGPT leaves the readings to be read again.
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("You check the readings" in body.getString("instructions")) 500 to "" else answers(body) }
        wordsOf(null, "都会の夜", openAi = openAi, sites = { request -> if (request.url.host == "utaten.com") utaTenSingsMachi(request) else null })
        // ChatGPT's answer comes after UtaTen's, so the words are left to be read again only then.
        waitUntil(TIMEOUT_MS) { readingShown("まち") && controllerModel().uiState.learning.readingsUnfinished }
        // UtaTen's readings go into the line kept now, as ChatGPT may not answer for a while; the words wait for it.
        assertEquals("まちのよる", SavedLinesStore(prefs()).load().single().reading)
    }

    @Test
    fun aLineKeptIsReadAgainByTheDictionaryWhenNothingElseCanPutItRight() {
        // Kept by an app that read 夜 wrong, before it marked which dictionary read a line.
        prefs().edit().putBoolean("lyrics_readings", true).putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよ","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よ"]]}]"""
        ).commit()
        // UniDic is on the phone already, so the readings aren't left for it to read again.
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        wordsOf(null, "都会の夜", sites = { request -> if (request.url.host == "utaten.com") utaTenHasNone(request) else null })
        // UtaTen hasn't the song, and there's no ChatGPT: the dictionary's readings are all there are.
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().reading == "とかいのよる" }
        assertFalse(controllerModel().uiState.learning.readingsUnfinished)
    }

    @Test
    fun aLinePutRightByHandIsReadByANewerDictionaryButWhereTheUserPutItRight() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"三本の木","reading":"さんほんのこ","title":"Other","artist":"Band","ruby":[["三本","さんほん"],["の",null],["木","こ","user"]],"byHand":true,"readWith":3}]"""
        ).commit()
        launch()
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().reading == "さんぼんのこ" }
        val line = SavedLinesStore(prefs()).load().single()
        assertEquals(listOf(Ruby("三本", "さんぼん"), Ruby("木", "こ", Reader.USER)), line.ruby.orEmpty().filter { it.reading != null })
        assertTrue(line.readByHand)
        assertEquals(Readings.VERSION, readWith("三本の木", "Other"))
    }

    @Test
    fun aLinePutRightByHandTakesHowItsSungButWhereTheUserPutItRight() {
        prefs().edit().putBoolean("lyrics_readings", true).putString(
            "saved_lines",
            """[{"text":"都会の夜","reading":"とかいのよ","title":"Demo","artist":"Band","ruby":[["都会","とかい"],["の",null],["夜","よ","user"]],"byHand":true,"readWith":${Readings.VERSION}}]"""
        ).commit()
        // UtaTen sings 夜 as よる: the user's よ stays, and its 都会 is sung まち.
        wordsOf(null, "都会の夜", sites = { request -> utaTenSingsMachi(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { readingShown("まち") }
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().reading == "まちのよ" }
        val line = SavedLinesStore(prefs()).load().single()
        assertEquals(listOf(Ruby("都会", "まち", Reader.SUNG), Ruby("夜", "よ", Reader.USER)), line.ruby.orEmpty().filter { it.reading != null })
        assertTrue(line.readByHand)
    }

    /** Which [Readings.VERSION] read the line [text] of [title] kept, as kept; null when that isn't said. */
    private fun readWith(text: String, title: String): Int? {
        val kept = org.json.JSONArray(prefs().getString("saved_lines", null))
        val line = (0 until kept.length()).map(kept::getJSONObject).first { it.getString("text") == text && it.getString("title") == title }
        return if (line.has("readWith")) line.getInt("readWith") else null
    }

    @Test
    fun linesKeptOfASongNotOpenedAgainAreReadAsTheDictionaryReadsThemNowWhenTheyreKnownToBeItsReadings() {
        prefs().edit().putString(
            "saved_lines",
            "[" + keptBeforeVersion4.replace("\"Demo\"", "\"Other\"") + "," +
                // Kept by a version that said which dictionary read it: what isn't marked as put right is the dictionary's.
                """{"text":"三本の花","reading":"さんほんのはな","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["花","はな"]],"readWith":3},""" +
                """{"text":"都会の三本","reading":"まちのさんほん","title":"Demo","artist":"Band","ruby":[["都会","まち","utaten"],["の",null],["三本","さんほん"]],"readWith":3},""" +
                """{"text":"三本の木","reading":"さんほんのき","title":"Demo","artist":"Band","ruby":[["三本","さんほん","user"],["の",null],["木","き"]],"byHand":true,"readWith":3}]"""
        ).commit()
        launch()
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().first { it.text == "三本の花" && it.title == "Demo" }.reading == "さんぼんのはな" }
        val kept = SavedLinesStore(prefs()).load()
        val demo = kept.filter { it.title == "Demo" }
        assertEquals(Readings.VERSION, readWith("三本の花", "Demo"))
        assertEquals("まちのさんぼん", demo.first { it.text == "都会の三本" }.reading)
        assertEquals("さんほんのき", demo.first { it.text == "三本の木" }.reading)
        // Kept before that was said, UtaTen's readings were kept unmarked, as the dictionary's are: they wait for the song to be opened again.
        val other = kept.filter { it.title == "Other" }
        assertEquals(listOf("さんほんのはな", "さんほんのき", "まちのさんほん", "さんほん"), other.map { it.reading })
        assertTrue(other.all { readWith(it.text, "Other") == null })
    }

    @Test
    fun aKeptLineReadWithVersion32ReadsItsFullWidthNumberAgainOnStartup() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"２１人","reading":"にひとり","romanized":"ni hitori","title":"Demo","artist":"Band","ruby":[["２","に"],["１人","ひとり"]],"readWith":32}]"""
        ).commit()
        launch()
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().romanized == "21nin" }
        val kept = SavedLinesStore(prefs()).load().single()
        assertEquals("21にん", kept.reading)
        assertEquals(listOf(Ruby("２１"), Ruby("人", "にん")), kept.ruby.orEmpty().map { it.copy(by = null) })
        assertEquals(Readings.VERSION, readWith("２１人", "Demo"))
    }

    @Test
    fun linesKeptPractisedWhileTheyreReadAgainAsTheAppStartsArePractisedAndReadAgain() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"三本の花","reading":"さんほんのはな","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["花","はな"]],"readWith":3},""" +
                """{"text":"都会の三本","reading":"まちのさんほん","title":"Demo","artist":"Band","ruby":[["都会","まち","utaten"],["の",null],["三本","さんほん"]],"readWith":3}]"""
        ).commit()
        val gate = Gate().apply { held = true }
        MainActivity.systemDispatcher = gate
        launch()
        // Read again away from the screen, and meanwhile practised.
        waitUntil(TIMEOUT_MS) { gate.queued.isNotEmpty() }
        val store = SavedLinesStore(prefs())
        store.practised(store.load().first { it.text == "都会の三本" }, Grade.EASY, 1_000_000L)
        gate.letGo()
        waitUntil(TIMEOUT_MS) { store.load().all { it.readWith == Readings.VERSION } }
        val sung = store.load().first { it.text == "都会の三本" }
        assertEquals("まちのさんぼん", sung.reading)
        assertEquals(4, sung.interval)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.savedLines == store.load() }
    }

    @Test
    fun aCardStartedWhileKeptLinesAreReadAgainShowsTheReadingTheyHaveNow() {
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"三本の花","reading":"さんほんのはな","title":"Demo","artist":"Band","ruby":[["三本","さんほん"],["の",null],["花","はな"]],"readWith":3,"interval":4,"due":9}]"""
        ).commit()
        val gate = Gate().apply { held = true }
        MainActivity.systemDispatcher = gate
        launch()
        waitUntil(TIMEOUT_MS) { gate.queued.isNotEmpty() }
        click("${string(R.string.saved_practice)}, ${string(R.string.practice_due, 1)}")
        click(string(R.string.practice_all_songs))
        click(string(R.string.practice_show))
        assertTrue("the card copied the reading from before the refresh", readingShown("さんほん"))
        gate.letGo()
        waitUntil(TIMEOUT_MS) { readingShown("さんぼん") }
        assertFalse(readingShown("さんほん"))
        val practice = controllerModel().uiState.practice
        assertEquals(listOf("三本の花"), practice?.queue?.map { it.text })
        assertEquals(0, practice?.done)
        assertEquals(4, practice?.queue?.single()?.interval)
        assertEquals(9L, practice?.queue?.single()?.due)
    }

    @Test
    fun japaneseWordsWrittenChinasWayAreReadAsJapanWritesThemAndSoAreLinesKeptFromThem() {
        // Kept from words a Chinese site wrote with 瞬间 for 瞬間, and China's comma, so read wrong.
        prefs().edit().putString(
            "saved_lines",
            """[{"text":"真実の瞬间はいつも，","reading":"しんじつのまどか间はいつも，","title":"Demo","artist":"Band","ruby":[["真実","しんじつ"],["の",null],["瞬","まどか"],["间はいつも，",null]]},""" +
                // Read as it's sung, marked so: UtaTen has nothing for the song now, and it stays.
                """{"text":"都会の夜","reading":"まちのよる","title":"Demo","artist":"Band","ruby":[["都会","まち","utaten"],["の",null],["夜","よる"]]}]"""
        ).commit()
        wordsOf(null, "真実の瞬间はいつも，\\n仆や君のため，\\n都会の夜")
        waitUntil(TIMEOUT_MS) { readingShown("しゅんかん") && readingShown("ぼく") }
        assertTrue(shown("真実の瞬間はいつも"))
        val kept = SavedLinesStore(prefs()).load()
        assertEquals("真実の瞬間はいつも", kept[0].text)
        assertEquals("しんじつのしゅんかんはいつも", kept[0].reading)
        // One read already, as it's sung, stays so.
        assertEquals("まちのよる", kept[1].reading)
    }

    @Test
    fun kanjiTheShippedDictionaryCantReadAreReadOnceUniDicIsFetched() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }, room = 0) }
        val jar = TestUniDic.jar.readBytes()
        wordsOf(null, "君が溢した涙", sites = { request ->
            when {
                request.url.toString() == UniDic.URL -> FakeSpotify.image(request, jar)
                // Looking for the sung readings takes until it's here, so the words are still being read.
                request.url.host == "utaten.com" -> {
                    val until = System.currentTimeMillis() + UNIDIC_MS
                    while (Readings.uniDic == null && System.currentTimeMillis() < until) Thread.sleep(20)
                    utaTenHasNone(request)
                }
                else -> null
            }
        })
        // Fetched while the words show: that's 46 MB checked and 150 MB unpacked on disk, which a busy machine takes seconds over.
        waitUntil(UNIDIC_MS) { Readings.uniDic != null }
        // They're read again with it, which the screen shows at once.
        waitUntil(TIMEOUT_MS) { readingShown("こぼ") }
        assertTrue(readingShown("きみ") && readingShown("なみだ"))
        assertEquals(1, fake.requestedUrls.count { it == UniDic.URL })
    }

    @Test
    fun unidicMakesTheReadingsFreshWhenItFinishesWhileReadingsAreOff() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }, room = 0) }
        val ready = CountDownLatch(1)
        val jar = TestUniDic.jar.readBytes()
        try {
            wordsOf(null, "君が溢した涙", sites = { request ->
                when {
                    request.url.toString() == UniDic.URL -> {
                        check(ready.await(UNIDIC_MS, TimeUnit.MILLISECONDS))
                        FakeSpotify.image(request, jar)
                    }
                    request.url.host == "utaten.com" -> utaTenHasNone(request)
                    else -> null
                }
            })
            waitUntil(TIMEOUT_MS) { readingShown("なみだ") && utatenRequests() > 0 }
            settle()
            composeRule.runOnIdle { controllerModel().setReadings(false) }
            assertTrue(controllerModel().uiState.learning.lines.isNotEmpty())
        } finally {
            ready.countDown()
        }
        waitUntil(UNIDIC_MS) { Readings.uniDic != null }
        composeRule.waitForIdle()
        assertTrue(controllerModel().uiState.learning.lines.isEmpty())
        composeRule.runOnIdle { controllerModel().setReadings(true) }
        waitUntil(TIMEOUT_MS) { readingShown("こぼ") }
    }

    @Test
    fun uniDicOnThePhoneReadsTheWordsFromTheStartAndIsntFetchedAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        wordsOf(null, "君が溢した涙")
        waitUntil(TIMEOUT_MS) { readingShown("こぼ") }
        assertEquals(0, fake.requestedUrls.count { it == UniDic.URL })
    }

    @Test
    fun uniDicIsntFetchedOnAMeteredNetwork() = kotlinx.coroutines.runBlocking {
        // Robolectric's network is a phone's, which is metered.
        assertNull(checkNotNull(realUniDic(app, fake.client())) { "Expected realUniDic(app, fake.client()) to be non-null" }.tokenizer(fetch = true))
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun signedInReadingsTheDictionaryGetsWrongArePutRight() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        val openAi = signedInWithChatGpt()
        wordsOf(null, "君はアスファルト・レディ\\n夜の雨", openAi = openAi)
        // The dictionary reads 君 as くん here; ChatGPT puts it right.
        waitUntil(TIMEOUT_MS) { readingShown("きみ") }
        assertFalse(readingShown("くん"))
    }

    @Test
    fun choosingTheSecondChorusTimesTheOldCardAndKeepsItsReviews() {
        // As saved before 2.30, with no timestamp or record of which chorus was kept.
        val old = """[{"text":"君","title":"Demo","artist":"Band","reading":"きみ","byHand":true,"ruby":[["君","きみ","user"]],
            "interval":8,"ease":220,"step":1,"due":555,"reviews":{"listen":{"interval":7,"ease":180,"step":1,"due":777}},
            "translation":"You","explanation":"A friend."}]"""
        prefs().edit().putString("saved_lines", old).commit()
        val before = SavedLinesStore(prefs()).load().single()
        val chorus = listOf("After dark", "君", "Before dawn")
        val lines = chorus + chorus
        wordsOf(lines.mapIndexed { i, text -> "[00:${10 + 5 * i}.00] $text" }.joinToString("\\n"), (chorus + "" + chorus).joinToString("\\n"))
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyricLines.size == lines.size }
        assertFalse(SavedLinesStore(prefs()).load().single().timed)
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[4].performSemanticsAction(SemanticsActions.OnLongClick)
        waitForText("Use this timing")
        click("Use this timing")
        val kept = SavedLinesStore(prefs()).load().single()
        assertEquals(30_000L, kept.startMs)
        assertEquals(35_000L, kept.endMs)
        assertEquals(35_000L, kept.nextMs)
        assertEquals(SavedRepeat.of(lines, 4, 1, 2), kept.repeat)
        assertEquals(before, kept.copy(startMs = null, endMs = null, nextMs = null, lengthMs = null, artworkUrl = null, repeat = null))
        assertEquals(kept, controllerModel().uiState.savedLines.single())
    }

    @Test
    fun aLineSavedIsPractisedStraightFromTheStudyMenu() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Night sky»") }
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        click(string(R.string.lyrics_save_line))
        // The sheet closed, back to the words.
        composeRule.onNode(hasText(string(R.string.lyrics_save_line)) or hasText(string(R.string.lyrics_line_saved))).performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.lyrics_line_saved)) }
        // The study menu says how many of this song's are due.
        studyMenu()
        assertTrue(shown(string(R.string.practice_due, 1)))
        click(string(R.string.practice_song))
        click(string(R.string.practice_show))
        click(string(R.string.practice_good))
        assertEquals(1, SavedLinesStore(prefs()).load().single().step)
        // Nothing else is due: one practised.
        waitForText(app.resources.getQuantityString(R.plurals.practice_done, 1, 1))
        // Closed, it's back to the words.
        click(string(R.string.floating_close))
        waitForText("«Night sky»")
    }

    @Test
    fun savedLinesArePractisedAsCardsTurnedThenSaidHowWellTheyWereKnown() {
        val saved = """[{"text":"Night sky","translation":"Cielo nocturno","title":"Demo","artist":"Band"},{"text":"Stars","translation":"Estrellas","title":"Demo","artist":"Band","box":1,"due":1}]"""
        prefs().edit().putString("saved_lines", saved).putBoolean("lyrics_translation", true).commit()
        wordsOf(null, "Night sky\nStars")
        waitForText("[Stars]")
        studyMenu()
        click(string(R.string.practice_song))
        // The one practised before first, the line on its face, its meaning to think of; with how far along it is.
        waitForDescription(string(R.string.practice_progress, 0, 2))
        assertFalse(shown("[Stars]") || shown(string(R.string.practice_good)))
        // Not turned yet, it can't be said how well it was known.
        controllerModel().gradePractice(Grade.GOOD)
        assertEquals(1L, SavedLinesStore(prefs()).load().first { it.text == "Stars" }.due)
        // Tapped, the card turns.
        composeRule.onNode(hasText("Stars") and androidx.compose.ui.test.hasClickAction()).performClick()
        waitForText("[Stars]")
        assertFalse(shown(string(R.string.practice_show)))
        val before = System.currentTimeMillis()
        // Known once before and known again, it's back later.
        click(string(R.string.practice_good))
        val again = SavedLinesStore(prefs()).load().first { it.text == "Stars" }
        assertEquals(3, again.interval)
        assertTrue(again.due >= before + 3 * DAY_MS)
        // The new one asks the same, and known, it's back in ten minutes.
        waitForDescription(string(R.string.practice_progress, 1, 2))
        assertTrue(shown("Night sky") && !shown("[Night sky]"))
        click(string(R.string.practice_show))
        click(string(R.string.practice_good))
        val good = SavedLinesStore(prefs()).load().first { it.text == "Night sky" }
        assertEquals(1, good.step)
        assertTrue(good.due >= before + 10 * 60_000L && good.due <= System.currentTimeMillis() + 10 * 60_000L)
        waitForText(app.resources.getQuantityString(R.plurals.practice_done, 2, 2))
    }

    @Test
    fun aTranslationThatFinishesWhileALineMovesIsKeptWithItsNewWords() = aTranslationFinishesWhileALineMoves(close = false)

    @Test
    fun closingTheWordsDoesNotLoseATranslationThatFinishedWhileALineMoves() = aTranslationFinishesWhileALineMoves(close = true)

    private fun aTranslationFinishesWhileALineMoves(close: Boolean) {
        prefs().edit().putString(
            "saved_lines", """[{"text":"Night  Sky!","translation":"Cielo","title":"Demo","artist":"Band"}]"""
        ).putBoolean("lyrics_translation", true).commit()
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        wordsOf(null, "Night sky", before = { gate.held = true })
        try {
            waitUntil(TIMEOUT_MS) { gate.queued.isNotEmpty() }
            waitUntil(TIMEOUT_MS) {
                controllerModel().uiState.learning.let { it.translations == listOf("[Night sky]") && !it.translating }
            }
            assertEquals("Night  Sky!", SavedLinesStore(prefs()).load().single().text)
            if (close) closeWords()
        } finally {
            gate.letGo()
        }
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().text == "Night sky" }
        assertEquals("[Night sky]", SavedLinesStore(prefs()).load().single().translation)
    }

    @Test
    fun linesKeptFollowTheSongsWordsWhenTheyChangeAndAreTranslatedAsTheyAreNow() {
        // Kept from the words as another site wrote them, and translated then.
        val saved = """[{"text":"Night  Sky!","translation":"Cielo","title":"Demo","artist":"Band","box":2,"due":5,"explanation":"Looking up.","start":500,"end":4000},""" +
            """{"text":"Stars shine bright","title":"Demo","artist":"Band","box":1,"byHand":true},""" +
            """{"text":"Stars shine so  bright","title":"Demo","artist":"Band"},""" +
            """{"text":"Moonlight","translation":"Luz de luna","title":"Demo","artist":"Band","box":3,"byHand":true},""" +
            """{"text":"sky","line":"Night  Sky!","translation":"cielo","title":"Demo","artist":"Band"},""" +
            """{"text":"shines","line":"Stars shines bright","translation":"brilla","title":"Demo","artist":"Band"},""" +
            """{"text":"Rain on the roof","translation":"Lluvia","title":"Demo","artist":"Band"},""" +
            """{"text":"Night sky","translation":"Noche","title":"Other","artist":"Band"}]"""
        prefs().edit().putString("saved_lines", saved).putBoolean("lyrics_translation", true).commit()
        wordsOf("[00:01.00] Night sky\\n[00:05.00] Stars shine so bright\\n[00:09.00] Moonlight", "Night sky\\nStars shine so bright\\nMoonlight")
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().any { it.translation == "[Night sky]" } }
        val kept = SavedLinesStore(prefs()).load()
        // Each the line it is now, practised as far as it was, translated and timed as the song is now.
        assertEquals(listOf("Night sky", "Stars shine so bright", "Stars shine so  bright", "Moonlight", "sky", "shines", "Rain on the roof", "Night sky"), kept.map { it.text })
        assertEquals(listOf(3, 1), kept.take(2).map { it.interval })
        assertEquals(7, kept[3].interval)
        assertEquals(5L, kept[0].due)
        assertEquals("Looking up.", kept[0].explanation)
        assertEquals(1_000L to 5_000L, kept[0].startMs to kept[0].endMs)
        // Its reading put right by hand was for words no longer sung.
        assertFalse(kept[1].readByHand)
        assertEquals(listOf("[Night sky]", "[Stars shine so bright]"), kept.take(2).map { it.translation })
        assertEquals("[Moonlight]", kept[3].translation)
        // A word stays with its line, with its own meaning, while it's still sung in it.
        assertEquals("Night sky", kept[4].line)
        assertEquals("cielo", kept[4].translation)
        assertEquals("Stars shines bright", kept[5].line)
        // A line no longer sung, and another song's, are left as they were; so is one whose line is kept already.
        assertEquals("Lluvia", kept[6].translation)
        assertEquals("Noche", kept[7].translation)
    }

    @Test
    fun aLineKeptKeepsItsTranslationWhenTheWordsChangeAndNothingIsTranslatedNow() {
        // Kept from the words as another site wrote them, and translated then; translation is off now.
        val saved = """[{"text":"Night  Sky!","translation":"Cielo","title":"Demo","artist":"Band","box":2,"due":5}]"""
        prefs().edit().putString("saved_lines", saved).putBoolean("lyrics_translation", false).commit()
        wordsOf(null, "Night sky")
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().text == "Night sky" }
        val kept = SavedLinesStore(prefs()).load().single()
        // The practice and the translation it had go with the line to its new words.
        assertEquals(3, kept.interval)
        assertEquals("Cielo", kept.translation)
    }

    @Test
    fun aTimedLineKeptInRomajiFollowsItOnceWrittenInJapanese() {
        prefs().edit().putString("saved_lines", """[{"text":"hoshi ga hikaru","title":"Demo","artist":"Band","box":2,"start":1000,"end":30000}]""").commit()
        val openAi = signedInWithChatGpt()
        wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi)
        waitUntil(TIMEOUT_MS) { SavedLinesStore(prefs()).load().single().text == "星が光る" }
        val kept = SavedLinesStore(prefs()).load().single()
        assertEquals(3, kept.interval)
        assertEquals(1000L, kept.startMs)
        assertEquals(30000L, kept.endMs)
    }

    @Test
    fun savedLinesArePractisedAsCardsSignedOut() {
        prefs().edit().putString("saved_lines", """[{"text":"Night sky","translation":"Cielo nocturno","title":"Demo","artist":"Band"}]""").commit()
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        wordsOf(null, "Night sky\\nStars")
        waitForText("[Stars]")
        studyMenu()
        click(string(R.string.practice_song))
        click(string(R.string.practice_show))
        // The meaning the song has now, not the one it had when kept.
        waitForText("[Night sky]")
        // Missed, it's back in ten minutes, and once more before the session's done.
        click(string(R.string.practice_again))
        assertEquals(0, SavedLinesStore(prefs()).load().single().step)
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.practice?.missed == 1 && shown(string(R.string.practice_show)) }
        assertEquals(1, checkNotNull(controllerModel().uiState.practice) { "Expected controllerModel().uiState.practice to be non-null" }.queue.size)
        // Back goes back to the words.
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        assertNull(controllerModel().uiState.practice)
        waitForText("[Stars]")
    }

    @Test
    fun aLineSavedFirstGetsItsExplanationAndAUsedUpPlanSaysSo() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        val explained = openAi.reply
        openAi.reply = { 429 to "" }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        // ChatGPT can't translate with the plan used up, so Google Translate does, as before.
        waitForText("[Stars]")
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[1].performClick()
        click(string(R.string.lyrics_save_line))
        click(string(R.string.lyrics_explain_line))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.chatgpt_limit_reached)) }
        assertTrue(shown(string(R.string.chatgpt_manage_usage)))
        // Anything else failing says so, and it can be asked again.
        openAi.reply = { 500 to "" }
        click(string(R.string.lyrics_explain_line))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_explain_failed)) }
        openAi.reply = explained
        click(string(R.string.lyrics_explain_line))
        waitUntil(TIMEOUT_MS) { shown("Looking up at night.") }
        // Saved before it was explained, the line keeps the explanation too.
        assertEquals("Looking up at night.\n---\nA noun and its adjective.", SavedLinesStore(prefs()).load().single().explanation)
    }

    @Test
    fun theLineSheetShowsJapaneseWithItsReadingsOverItAndItsWordsToTap() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        // Readings are on from the start.
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        composeRule.onAllNodes(hasText("夜空に星が")).onFirst().performTouchInput { longClick() }
        composeRule.waitForIdle()
        // In the sheet, the line as the lyrics show it: its kanji with their readings over them.
        val inSheet = androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG))
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText("よぞら") and inSheet).fetchSemanticsNodes().isNotEmpty() }
        // Each of its words still taps for its meaning, with its reading over it, once the dictionary
        // that finds them is loaded; the line may show a moment without its readings meanwhile.
        waitUntil(TIMEOUT_MS) {
            if (composeRule.onAllNodes(hasText("よぞら") and inSheet).fetchSemanticsNodes().isNotEmpty()) {
                try {
                    composeRule.onAllNodes(hasText("夜空") and inSheet).onFirst().performFirstLinkClick()
                } catch (_: AssertionError) {
                    // Gone, or not a link yet, it's tapped on the next try.
                }
            }
            composeRule.waitForIdle()
            shown("yozora")
        }
    }

    @Test
    fun signedOutTheSongsSheetOffersChatGptAndReportsAProblemFromItsCorner() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        // The song's mark opens its sheet signed out too, with the way to sign in for what's in it.
        assertFalse(described(string(R.string.report_problem)))
        aboutSong()
        assertTrue(shown(string(R.string.chatgpt_continue)))
        assertFalse(shown(string(R.string.lyrics_songs_like)))
        click(string(R.string.song_tab_artist))
        assertTrue(shown(string(R.string.chatgpt_continue)))
        click(string(R.string.chatgpt_continue))
        assertEquals(ChatGptSignInService::class.java.name, checkNotNull(shadowOf(app).nextStartedService.component) { "Expected shadowOf(app).nextStartedService.component to be non-null" }.className)
        click(string(R.string.cancel_button))

        // A problem is an icon in the sheet's corner, across from the song's name.
        val report = composeRule.onNode(hasContentDescription(string(R.string.report_problem))).getBoundsInRoot()
        val titles = composeRule.onAllNodesWithText("Demo")
        val title = titles[titles.fetchSemanticsNodes().size - 1].getBoundsInRoot()
        assertTrue(report.left > title.right)
        assertTrue(report.top < title.bottom && report.bottom > title.top)
        // Sending it is in LyricsReportTest, whose screen is a phone's.
    }

    @Test
    fun signedInTheSongsSheetSaysWhatItMeansAndOffersAReportToo() {
        val openAi = signedInWithChatGpt()
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat", openAi = openAi)
        waitForText("Sky full of stars")
        aboutSong()
        assertFalse(shown(string(R.string.chatgpt_continue)))
        assertTrue(shown(string(R.string.lyrics_songs_like)))
        assertTrue(described(string(R.string.report_problem)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWordsCanBeMadeBiggerOrSmallerAndStaySo() {
        // Kept bigger than they go, from a build that let them, they're as big as they go now.
        prefs().edit().putFloat("words_scale", 5f).commit()
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertEquals(MAX_WORDS_SCALE, controllerModel().uiState.learning.wordsScale)
        val big = composeRule.onNodeWithText("Sky full of stars").getBoundsInRoot().let { it.bottom - it.top }
        sizesMenu()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_words_size))).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(MIN_WORDS_SCALE)) }
        composeRule.waitForIdle()
        assertEquals(MIN_WORDS_SCALE, prefs().getFloat("words_scale", 0f), 0.01f)
        assertTrue(shown(NumberFormat.getPercentInstance().format(sizeShare(MIN_WORDS_SCALE, MIN_WORDS_SCALE..MAX_WORDS_SCALE))))
        assertTrue(composeRule.onNodeWithText("Sky full of stars").getBoundsInRoot().let { it.bottom - it.top } < big)
    }

    @Test
    fun theTranslationHasASizeOfItsOwnThatStartsAsBigAsTheWordsWere() {
        prefs().edit().putFloat("words_scale", 1.5f).putBoolean("lyrics_translation", true).commit()
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertEquals(1.5f, controllerModel().uiState.learning.translationScale, 0f)
        sizesMenu()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_translation_size))).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(MAX_WORDS_SCALE)) }
        composeRule.waitForIdle()
        assertEquals(MAX_WORDS_SCALE, prefs().getFloat("translation_scale", 0f), 0.01f)
        assertEquals(1.5f, controllerModel().uiState.learning.wordsScale, 0f)
        // With the translation off there's no size to pick.
        click(string(R.string.lyrics_translation))
        assertFalse(composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_translation_size))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun lyricsDisplayShowsEveryLayerAsOneTapAndKeepsWordsClearOfThePalette() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        learnMenu()
        // Readings, Latin and the translation are chips with no page of their own.
        listOf(R.string.lyrics_readings, R.string.lyrics_romanized, R.string.lyrics_translation).forEach { assertTrue(described(string(it))) }
        // The chips are named as what's added, apart from how the words show over them: Latin is in both.
        val add = composeRule.onNodeWithText(string(R.string.lyrics_add)).getBoundsInRoot()
        assertTrue(add.top >= composeRule.onNodeWithText(string(R.string.lyrics_show_as)).getBoundsInRoot().bottom)
        assertTrue(add.bottom <= composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).getBoundsInRoot().top)
        assertEquals(2, composeRule.onAllNodesWithText(string(R.string.lyrics_display_latin), useUnmergedTree = true).fetchSemanticsNodes().size)
        // The sizes, the alignment and how early lines light wait folded under one row, so the palette stays short; tapped again, they fold back.
        assertFalse(described(string(R.string.lyrics_words_size)))
        assertFalse(described(string(R.string.lyrics_align_center)))
        assertFalse(described(string(R.string.setting_lines_early)))
        click(string(R.string.more_button))
        listOf(R.string.lyrics_words_size, R.string.lyrics_reading_size, R.string.lyrics_align_center, R.string.setting_lines_early).forEach { assertTrue(described(string(it))) }
        // A screen reader is told it's unfolded, and can fold it.
        composeRule.onNodeWithText(string(R.string.more_button)).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        composeRule.onNodeWithText(string(R.string.more_button)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(described(string(R.string.lyrics_words_size)))
        val palette = composeRule.onNodeWithTag("lyrics-display-options").getBoundsInRoot()
        assertTrue(composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].getBoundsInRoot().bottom <= palette.top)
        // Back closes them without leaving the song.
        checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics-display-options").assertDoesNotExist()
        assertTrue(shown("食べる"))
        learnMenu()
        // The icon also closes the palette.
        click(string(R.string.lyrics_learn))
        composeRule.onNodeWithTag("lyrics-display-options").assertDoesNotExist()
    }

    @Test
    fun tappingOutsideTheLyricsPaletteClosesIt() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        learnMenu()
        // The top of the scrim is the words, clear of the card.
        composeRule.onNodeWithTag("lyrics-menu-scrim").performTouchInput {
            down(topCenter)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics-display-options").assertDoesNotExist()
        composeRule.onNodeWithTag("lyrics-menu-scrim").assertDoesNotExist()
        assertTrue(shown("食べる"))
        // Held on the words, it also goes, and the line does not open to study.
        learnMenu()
        composeRule.onNodeWithText("夜空に星が").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics-display-options").assertDoesNotExist()
        composeRule.onNodeWithTag("lyrics-menu-scrim").assertDoesNotExist()
        composeRule.onNodeWithTag(STUDY_LINE_TAG).assertDoesNotExist()
        assertTrue(shown("食べる"))
    }

    @Test
    fun studyAndVisualsOpenAsCardsClearOfTheWordsAndATouchOutsideClosesThem() {
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitForText("Stars")
        click(string(R.string.lyrics_study))
        composeRule.onNodeWithTag("lyrics-study-options").assertExists()
        assertTrue(shown(string(R.string.practice_song)))
        val study = composeRule.onNodeWithTag("lyrics-study-options").getBoundsInRoot()
        assertTrue(composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].getBoundsInRoot().bottom <= study.top)
        composeRule.onNodeWithTag("lyrics-menu-scrim").performTouchInput {
            down(topCenter)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics-study-options").assertDoesNotExist()

        click(string(R.string.visuals_show))
        waitUntil(TIMEOUT_MS) { visualsShown().isNotEmpty() }
        click(string(R.string.visuals_options))
        composeRule.onNodeWithTag("lyrics-visuals-options").assertExists()
        assertTrue(shown(string(R.string.visuals_brightness)))
        assertTrue(shown(string(R.string.visuals_next)))
        val percent = NumberFormat.getPercentInstance()
        assertTrue(shown(percent.format(sizeShare(DEFAULT_VISUALS_SHADE, 0f..MAX_VISUALS_SHADE))))
        // All the way down is the darkest they get, counted as phones count brightness, from 100%.
        val brightness = hasContentDescription(string(R.string.visuals_brightness))
        composeRule.onNode(brightness).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        composeRule.waitForIdle()
        assertEquals(MAX_VISUALS_SHADE, prefs().getFloat("visuals_shade", 0f), 0.01f)
        assertTrue(shown(percent.format(sizeShare(0f, 0f..MAX_VISUALS_SHADE))))
        composeRule.onNode(brightness).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(MAX_VISUALS_SHADE)) }
        composeRule.waitForIdle()
        assertEquals(0f, prefs().getFloat("visuals_shade", 1f), 0.01f)
        assertTrue(shown(percent.format(1f)))
        val visuals = composeRule.onNodeWithTag("lyrics-visuals-options").getBoundsInRoot()
        assertTrue(composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].getBoundsInRoot().bottom <= visuals.top)
        composeRule.onNodeWithTag("lyrics-menu-scrim").performTouchInput {
            down(topCenter)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics-visuals-options").assertDoesNotExist()
        assertTrue(shown("Night sky"))
    }

    @Test
    fun readingsAreOnFromTheStartAndCanBeMadeBigger() {
        // Kept bigger than they go, from a build that let them, they're as big as they go now.
        prefs().edit().putFloat("reading_scale", 5f).commit()
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\nたべる")
        waitForText("夜空に星が")
        assertEquals(MAX_READING_SCALE, controllerModel().uiState.learning.readingScale)
        sizesMenu()
        val size = hasContentDescription(string(R.string.lyrics_reading_size))
        composeRule.onNode(size).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.6f)) }
        composeRule.waitForIdle()
        assertEquals(0.6f, controllerModel().uiState.learning.readingScale, 0.01f)
        assertEquals(0.6f, prefs().getFloat("reading_scale", 0f), 0.01f)
        // The small end reads 1% while keeping readings at a readable size.
        composeRule.onNode(size).performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(MIN_READING_SCALE)) }
        composeRule.waitForIdle()
        assertEquals(MIN_READING_SCALE, controllerModel().uiState.learning.readingScale, 0.0001f)
        assertEquals(MIN_READING_SCALE, prefs().getFloat("reading_scale", 0f), 0.0001f)
        assertTrue(shown(NumberFormat.getPercentInstance().format(sizeShare(MIN_READING_SCALE, MIN_READING_SCALE..MAX_READING_SCALE))))
        // Without readings, there's no size to change.
        click(string(R.string.lyrics_readings))
        composeRule.waitForIdle()
        assertFalse(composeRule.onAllNodes(size).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun japaneseWordsShowOnlyInKanaOrRomajiAlsoFloating() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        learnMenu()
        // Only in kana, readings over kanji have nothing to sit over; romaji can still go under.
        click(string(R.string.lyrics_only_kana))
        waitUntil(TIMEOUT_MS) { shown("よぞらにほしが") && shown("たべる") }
        assertFalse(shown("夜空に星が"))
        assertFalse(described(string(R.string.lyrics_readings)))
        assertEquals("KANA", prefs().getString("lyrics_words_as", null))
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("yozora ni hoshi ga") }
        // Only in romaji, it isn't said twice.
        click(string(R.string.lyrics_only_latin))
        waitUntil(TIMEOUT_MS) { !shown("よぞらにほしが") }
        assertEquals(1, composeRule.onAllNodes(hasText("yozora ni hoshi ga")).fetchSemanticsNodes().size)
        assertFalse(described(string(R.string.lyrics_romanized)))
        // Floating, too.
        val floating = floatNow()
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
        assertTrue(shown("yozora ni hoshi ga"))
        assertFalse(shown("夜空に星が"))
        floating.destroy()
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        // As written again.
        learnMenu()
        click(string(R.string.lyrics_as_written))
        waitUntil(TIMEOUT_MS) { shown("夜空に星が") }
        assertEquals("WRITTEN", prefs().getString("lyrics_words_as", null))
    }

    /** The chords over Demo's line [line], once they're drawn. */
    private fun chordsOver(line: String): List<String>? =
        composeRule.onAllNodes(hasText(line), useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrElseNullable(ChordsShown) { null } }

    @Test
    fun chordsSwitchedOnShowOverTheWordsFromNowOn() {
        wordsOf(null, "Walking down the river road\\nSinging to the morning light")
        waitForText("Walking down the river road")
        val words = fake.handler
        var up = false
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        fake.handler = { request ->
            when (request.url.host) {
                "www.ufret.jp" -> FakeSpotify.html(request, "")
                "www.ultimate-guitar.com" -> if (up) {
                    FakeSpotify.html(request, page("""{"results":[{"song_name":"Demo","artist_name":"Band","type":"Chords","votes":5,"tab_url":"https://tabs.ultimate-guitar.com/tab/demo-1"}]}"""))
                } else {
                    throw IOException("offline")
                }
                "tabs.ultimate-guitar.com" -> FakeSpotify.html(
                    request,
                    page("""{"tab_view":{"meta":{"capo":3},"wiki_tab":{"content":"[ch]G[/ch]      [ch]C[/ch]\nWalking down the river road\n[ch]D[/ch]\nSinging to the morning light"}}}""")
                )
                else -> words(request)
            }
        }
        // A site that won't answer is said, not taken for no chords; switched off and on, it's asked again.
        studyMenu()
        click(string(R.string.lyrics_chords))
        assertTrue(prefs().getBoolean("lyrics_chords", false))
        // Said only once its search was answered: an answer still out when it comes back up would find them.
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_chords_failed)) }
        assertTrue(fake.requestedUrls.any { it.startsWith("https://www.ultimate-guitar.com/search.php") })
        assertNull(chordsOver("Walking down the river road"))
        up = true
        click(string(R.string.lyrics_chords))
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
        assertTrue(shown(string(R.string.lyrics_capo, 3)))
        assertEquals(listOf("D"), chordsOver("Singing to the morning light"))

        // Switched off, they go; on again, they're back with no lookup.
        val asked = fake.requestedUrls.size
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == null }
        assertFalse(prefs().getBoolean("lyrics_chords", true))
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") != null }
        waitForFinishedWords()
        assertEquals(asked, fake.requestedUrls.size)
    }

    /** Ultimate Guitar's pages for Demo's chords, down while [up] says so. The other sites have none. */
    private fun chordSitesThatAreUp(up: () -> Boolean): (okhttp3.Request) -> okhttp3.Response? {
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        return { request ->
            when (request.url.host) {
                "www.ufret.jp" -> FakeSpotify.html(request, "")
                "www.ultimate-guitar.com" -> if (up()) {
                    FakeSpotify.html(request, page("""{"results":[{"song_name":"Demo","artist_name":"Band","type":"Chords","votes":5,"tab_url":"https://tabs.ultimate-guitar.com/tab/demo-1"}]}"""))
                } else {
                    throw IOException("offline")
                }
                "tabs.ultimate-guitar.com" -> FakeSpotify.html(
                    request,
                    page("""{"tab_view":{"meta":{"capo":0},"wiki_tab":{"content":"[ch]G[/ch]      [ch]C[/ch]\nWalking down the river road\n[ch]D[/ch]\nSinging to the morning light"}}}""")
                )
                else -> null
            }
        }
    }

    /**
     * ChordWiki's check can run out of time, or stop and ask a person to click. The words say which,
     * and trying again looks the song up once more. The app does not click the check.
     */
    @Test
    fun chordWikiCheckThatDoesntFinishSaysWhyAndTryAgain() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        File(app.cacheDir, "chords.json").delete()
        File(app.noBackupFilesDir, "kept/chords.json").delete()
        val timeout = string(R.string.lyrics_chords_wiki_timeout)
        val check = string(R.string.lyrics_chords_wiki_check)
        val generic = string(R.string.lyrics_chords_failed)
        val line = "川の道を歩いていく"
        val chordPro = "{title:川の道}\n[Am]$line\n[F]朝の光に歌っている"
        var stage = 0
        val entered = CountDownLatch(1)
        val held = CountDownLatch(1)
        val enteredAgain = CountDownLatch(1)
        val heldAgain = CountDownLatch(1)
        MainActivity.chordWikiFactory = {
            ChordWikiPages {
                withContext(Dispatchers.IO) {
                    when (++stage) {
                        1 -> {
                            entered.countDown()
                            held.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            throw ChordWikiStopped(ChordWikiCheck.AUTOMATIC)
                        }
                        2 -> {
                            enteredAgain.countDown()
                            heldAgain.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            throw ChordWikiStopped(ChordWikiCheck.INTERACTIVE)
                        }
                        else -> chordPro
                    }
                }
            }
        }
        wordsOf(null, "$line\\n朝の光に歌っている", title = "川の道", artist = "歩く人", sites = chordSitesWithNone())
        // Held, so the words are up and the chords are still on their way. Nothing says they failed yet.
        // The test thread is the main thread, so this pumps it instead of waiting on the latch.
        waitUntil(TIMEOUT_MS) { entered.count == 0L }
        assertTrue(composeRule.runOnIdle { controllerModel().uiState.chords.loading })
        assertFalse(shown(timeout))
        assertFalse(shown(check))
        assertFalse(shown(generic))
        assertNull(chordsOver(line))
        held.countDown()
        // The check ran out of time. The plain words say that, and a tap looks again.
        waitUntil(TIMEOUT_MS) { shown(timeout) }
        assertFalse(shown(generic))
        assertFalse(shown(check))
        assertTrue(shown(string(R.string.retry_button)))
        assertNull(chordsOver(line))
        click(string(R.string.retry_button))
        // Held again, so the first reason goes while the next answer is still out.
        waitUntil(TIMEOUT_MS) { enteredAgain.count == 0L }
        waitUntil(TIMEOUT_MS) { !shown(timeout) }
        assertFalse(shown(check))
        heldAgain.countDown()
        // A check a person has to do. The app does not do it. Trying again is the way on.
        waitUntil(TIMEOUT_MS) { shown(check) }
        assertFalse(shown(timeout))
        assertFalse(shown(generic))
        assertTrue(shown(string(R.string.retry_button)))
        assertNull(chordsOver(line))
        assertEquals(2, stage)
        click(string(R.string.retry_button))
        waitUntil(TIMEOUT_MS) { chordsOver(line) == listOf("Am") }
        assertFalse(shown(check))
        assertFalse(shown(timeout))
        assertFalse(shown(generic))
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.chords.failed })
    }

    @Test
    fun chordsThatCouldntBeLoadedSayWhyAndTryAgain() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        var up = false
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSitesThatAreUp { up })
        // The words are there without chords; only saying so tells that from a song with none.
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_chords_failed)) }
        assertNull(chordsOver("Walking down the river road"))
        assertTrue(shown(string(R.string.retry_button)))
        up = true
        click(string(R.string.retry_button))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
        assertFalse(shown(string(R.string.lyrics_chords_failed)))
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.chords.failed })
    }

    @Test
    fun chordsSwitchedOffAfterTheyCouldntBeLoadedStopSayingSo() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSitesThatAreUp { false })
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_chords_failed)) }
        studyMenu()
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.lyrics_chords_failed)) }
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.chords.failed })
    }

    @Test
    fun offlineTheChordsThatCouldntBeLoadedSaySoAndComeOnceTheInternetIsBack() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        var up = false
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSitesThatAreUp { up })
        // The bar says it's offline; the words say what that cost, with nothing to tap: they come back by themselves.
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_chords_failed)) }
        assertTrue(described(string(R.string.offline)))
        assertFalse(shown(string(R.string.retry_button)))
        up = true
        connection.online.value = true
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
        assertFalse(shown(string(R.string.lyrics_chords_failed)))
    }

    /** Every chord site answers, and none has a sheet for Demo. */
    private fun chordSitesWithNone(): (okhttp3.Request) -> okhttp3.Response? {
        val chordHosts = setOf("www.cifraclub.com.br", "acordes.lacuerda.net", "www.ufret.jp")
        val noResults = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject("""{"results":[]}""")))).toString()
        return { request ->
            when (request.url.host) {
                "www.ultimate-guitar.com" -> FakeSpotify.html(request, """<div class="js-store" data-content="${noResults.replace("&", "&amp;").replace("\"", "&quot;")}"></div>""")
                // The other names U-FRET asks for, with none.
                "music.163.com" -> FakeSpotify.html(request, """{"result":{}}""")
                "itunes.apple.com" -> FakeSpotify.html(request, """{"results":[]}""")
                // Cifra Club answers its search as a call to a function.
                "solr.sscdn.co" -> FakeSpotify.html(request, """cb({"response":{"docs":[]}})""")
                in chordHosts -> FakeSpotify.html(request, "")
                else -> null
            }
        }
    }

    @Test
    fun chordsNoSiteHasAreNotACouldntLoad() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSitesWithNone())
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.chords.let { it.loading || it.tried } }
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.chords.failed })
        assertFalse(shown(string(R.string.lyrics_chords_failed)))
    }

    @Test
    fun chordsFoundStayWhenSwitchedOffAndOnAndAreNotLookedUpAgain() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        var up = true
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSitesThatAreUp { up })
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
        // Were they asked for again now, the sites that are down would take the chords away.
        up = false
        studyMenu()
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == null }
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { !controllerModel().uiState.chords.loading } }
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
        assertFalse(shown(string(R.string.lyrics_chords_failed)))
    }

    @Test
    fun chordsSwitchedOffWhileBeingLookedUpAreLookedUpWhenSwitchedOnAgain() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val held = CountDownLatch(1)
        var hold = true
        val sites = chordSitesThatAreUp { true }
        // Ultimate Guitar is slow to answer the first time.
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = { request ->
            if (hold && request.url.host == "www.ultimate-guitar.com") held.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            sites(request)
        })
        waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { controllerModel().uiState.chords.loading } }
        studyMenu()
        click(string(R.string.lyrics_chords))
        assertFalse(composeRule.runOnIdle { controllerModel().uiState.chords.loading })
        // The lookup that was cancelled doesn't count: switched on again, the chords are asked for.
        hold = false
        held.countDown()
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
    }

    @Test
    fun noChordsFoundAreLookedForAgainWhenSwitchedOffAndOn() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        var listed = false
        val none = chordSitesWithNone()
        val some = chordSitesThatAreUp { true }
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = { request -> if (listed) some(request) else none(request) })
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.chords.let { it.loading || it.tried } }
        assertNull(chordsOver("Walking down the river road"))
        // A site has the song's chords by now: switched off and on, they're found.
        listed = true
        studyMenu()
        click(string(R.string.lyrics_chords))
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
    }

    /** Ultimate Guitar with Demo's chords: G and C over its first line, D over its second. */
    private fun demoChordSites(): (okhttp3.Request) -> okhttp3.Response? {
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        return { request ->
            when (request.url.host) {
                "www.ultimate-guitar.com" ->
                    FakeSpotify.html(request, page("""{"results":[{"song_name":"Demo","artist_name":"Band","type":"Chords","votes":5,"tab_url":"https://tabs.ultimate-guitar.com/tab/demo-1"}]}"""))
                "tabs.ultimate-guitar.com" ->
                    FakeSpotify.html(request, page("""{"tab_view":{"meta":{"capo":0},"wiki_tab":{"content":"[ch]G[/ch]      [ch]C[/ch]\nWalking down the river road\n[ch]D[/ch]\nSinging to the morning light"}}}"""))
                else -> null
            }
        }
    }

    @Test
    fun wordsKeptWithoutChordsHaveThemLookedUpOnceSwitchedOnAndOpenedAgain() {
        prefs().edit().putBoolean("lyrics_translation", true).putString("translate_into", "pt-BR").commit()
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = demoChordSites())
        // Kept once translated, with chords off, so with no sheet.
        waitUntil(TIMEOUT_MS) { shown("[Singing to the morning light]") && composeRule.runOnIdle { controllerModel().uiState.learning.titleMeaning == "[Demo]" } }
        composeRule.runOnIdle {
            controllerModel().dismissLyrics()
            controllerModel().setChords(true)
            // Translated into another language since, the words kept are worked out again, and the chords they never had are looked up.
            controllerModel().setTranslateInto("de")
            controllerModel().showLyrics()
        }
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
    }

    @Test
    fun wordsOpenedAgainShowAtOnceAsTheyWereLeft() {
        prefs().edit().putBoolean("lyrics_chords", true).putBoolean("lyrics_translation", true).putString("translate_into", "pt-BR").commit()
        val chordSites = demoChordSites()
        wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = chordSites)
        // The title is translated after the lines. Finish that initial request before counting any reopen work.
        waitUntil(TIMEOUT_MS) {
            chordsOver("Walking down the river road") == listOf("G", "C") && shown("[Singing to the morning light]") &&
                composeRule.runOnIdle { controllerModel().uiState.learning.titleMeaning == "[Demo]" }
        }
        val asked = fake.requestedUrls.size
        composeRule.runOnIdle { controllerModel().dismissLyrics() }

        // Opened again, they're all there before anything else gets a turn, and nothing's asked again.
        composeRule.runOnUiThread {
            controllerModel().showLyrics()
            val state = controllerModel().uiState
            assertFalse(state.isLoadingLyrics)
            assertEquals("Walking down the river road\nSinging to the morning light", state.lyrics)
            assertEquals(listOf("[Walking down the river road]", "[Singing to the morning light]"), state.learning.translations)
            assertNotNull(state.chords.sheet)
            assertEquals("[Demo]", state.learning.titleMeaning)
        }
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
        assertTrue(shown("[Singing to the morning light]"))
        waitForFinishedWords()
        val again = fake.requestedUrls.drop(asked)
        assertTrue(again.toString(), again.none { "ultimate-guitar" in it || GOOGLE_TRANSLATE_HOST in it || "lrclib" in it })

        // Translated into another language since, the lines are translated again, and the words and chords are the ones
        // kept: with every answer held, they're there at once, before anything could come from the network.
        val beforeGerman = fake.requestedUrls.size
        val held = Held()
        held.holding {
            val answers = fake.handler
            fake.handler = { request ->
                held.await()
                answers(request)
            }
            composeRule.runOnIdle {
                controllerModel().dismissLyrics()
                controllerModel().setTranslateInto("de")
                controllerModel().showLyrics()
            }
            composeRule.waitForIdle()
            assertTrue(shown("Walking down the river road"))
            assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
            waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it && "tl=de" in it } }
            assertNull(controllerModel().uiState.learning.titleMeaning)
        }
        waitForTranslatedTitle()
        val german = fake.requestedUrls.drop(beforeGerman)
        assertTrue(german.toString(), german.none { "ultimate-guitar" in it || "lrclib" in it })
        // The German answer, once in, leaves the words and their chords as they were.
        assertTrue(shown("Walking down the river road"))
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
    }

    /**
     * Demo's words opened with their chords and their translation into Brazilian Portuguese, left once they're kept on
     * disk, and the app closed.
     */
    private fun wordsKeptAndTheAppClosed() {
        prefs().edit().putBoolean("lyrics_chords", true).putBoolean("lyrics_translation", true).putString("translate_into", "pt-BR").commit()
        val chordSites = demoChordSites()
        // LRCLIB's second answer, a copy to time the words by, is held until the app's been left.
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val timing = Held()
        val sites = { request: okhttp3.Request ->
            if (request.url.host == "lrclib.net" && searches.incrementAndGet() == 2) timing.await()
            chordSites(request)
        }
        timing.holding {
            wordsOf(null, "Walking down the river road\\nSinging to the morning light", sites = sites)
            waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") && shown("[Singing to the morning light]") && searches.get() == 2 }
            // Left while they're still being timed, the words are kept once they are, and then Android closes the app.
            composeRule.runOnIdle { checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop() }
        }
        waitUntil(TIMEOUT_MS) { File(app.cacheDir, "kept_words.json").let { it.isFile && "river road" in it.readText() } }
        composeRule.settle(checkNotNull(controller) { "Expected controller to be non-null" }.get())
        checkNotNull(controller) { "Expected controller to be non-null" }.destroy()
        // Closed for real, the app forgets where it placed the chords over the lines too.
        placedChords.evictAll()
    }

    @Test
    fun wordsOpenedAfterTheAppWasClosedShowAtOnceAsTheyWereLeft() {
        wordsKeptAndTheAppClosed()
        val asked = fake.requestedUrls.size

        launch()
        recognize()
        waitForSongCardLyrics()
        // Opened again, they're all there before anything else gets a turn, and nothing's asked again.
        composeRule.runOnUiThread {
            controllerModel().showLyrics()
            val state = controllerModel().uiState
            assertFalse(state.isLoadingLyrics)
            assertEquals("Walking down the river road\nSinging to the morning light", state.lyrics)
            assertEquals(listOf("[Walking down the river road]", "[Singing to the morning light]"), state.learning.translations)
            assertNotNull(state.chords.sheet)
        }
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
        waitForFinishedWords()
        val again = fake.requestedUrls.drop(asked)
        assertTrue(again.toString(), again.none { "ultimate-guitar" in it || GOOGLE_TRANSLATE_HOST in it || "lrclib" in it })
    }

    @Test
    fun wordsOpenedAfterTheAppWasClosedAndTheLanguageChangedShowTheirChordsAtOnce() {
        wordsKeptAndTheAppClosed()
        // Translated into another language since, the words kept are worked out again: their chords needn't be.
        prefs().edit().putString("translate_into", "de").commit()
        val asked = fake.requestedUrls.size
        launch()
        recognize()
        waitForSongCardLyrics()
        val held = Held()
        held.holding {
            val answers = fake.handler
            fake.handler = { request ->
                held.await()
                answers(request)
            }
            // The chords are there with the words, before anything else gets a turn.
            composeRule.runOnUiThread {
                controllerModel().showLyrics()
                val state = controllerModel().uiState
                assertEquals("Walking down the river road\nSinging to the morning light", state.lyrics)
                assertNotNull(state.chords.sheet)
            }
            assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
            waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it && "tl=de" in it } }
            assertNull(controllerModel().uiState.learning.titleMeaning)
        }
        waitForTranslatedTitle()
        val again = fake.requestedUrls.drop(asked)
        assertTrue(again.toString(), again.none { "ultimate-guitar" in it || "lrclib" in it })
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
    }

    @Test
    fun wordsKeptWithOtherLinesDontLendTheirChordsWhenWorkedOutAgain() {
        wordsKeptAndTheAppClosed()
        // Kept with lines other than those found now, as words written back in their own script are: their sheet may not fit these.
        val kept = File(app.cacheDir, "kept_words.json")
        kept.writeText(kept.readText().replace("Singing to the morning light", "Singing to the evening light"))
        File(app.cacheDir, "chords.json").delete()
        // Translated into another language since, so the words are worked out again, and the chords looked up for the lines found.
        prefs().edit().putString("translate_into", "de").commit()
        val answers = fake.handler
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        fake.handler = { request ->
            if (request.url.host == "tabs.ultimate-guitar.com") {
                FakeSpotify.html(request, page("""{"tab_view":{"meta":{"capo":0},"wiki_tab":{"content":"[ch]Em[/ch]\nWalking down the river road\n[ch]D[/ch]\nSinging to the morning light"}}}"""))
            } else {
                answers(request)
            }
        }
        launch()
        recognize()
        waitForSongCardLyrics()
        composeRule.runOnIdle { controllerModel().showLyrics() }
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("Em") }
    }

    @Test
    fun wordsKeptBeforeTheirHeadingWasLeftOutShowWithoutIt() {
        wordsOf(null, "Walking down the river road\\nSinging to the morning light")
        waitForText("Walking down the river road")
        // Kept once they're timed, by a second copy from LRCLIB, which may still be on its way when the app's left.
        composeRule.runOnIdle { checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop() }
        waitUntil(TIMEOUT_MS) { File(app.cacheDir, "kept_words.json").let { it.isFile && "river road" in it.readText() } }
        composeRule.settle(checkNotNull(controller) { "Expected controller to be non-null" }.get())
        checkNotNull(controller) { "Expected controller to be non-null" }.destroy()
        // As an earlier version kept them from NetEase, opening with the song's name and its artist's.
        for (name in listOf("lyrics.json", "kept_words.json")) {
            val file = File(app.cacheDir, name)
            val entries = org.json.JSONArray(file.readText())
            for (index in 0 until entries.length()) {
                val entry = entries.getJSONArray(index)
                entry.put(1, entry.getString(1).replace("\"source\":\"lrclib\"", "\"source\":\"netease\"").replace("\"Walking", "\"Demo\\nBand\\nWalking"))
            }
            file.writeText(entries.toString())
        }
        val asked = fake.requestedUrls.size

        launch()
        recognize()
        waitForSongCardLyrics()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyrics == "Walking down the river road\nSinging to the morning light" }
        // Left out of what was kept, with no need to look them up again.
        waitForFinishedWords()
        assertTrue(fake.requestedUrls.drop(asked).none { "lrclib" in it })
    }

    @Test
    fun wordsKeptBeforeTheLookupWasFixedAreLookedUpAgain() = keptBeforeAFix("[${LyricsFinder.CACHE_VERSION}, ", "[${LyricsFinder.CACHE_VERSION - 1}, ")

    @Test
    fun wordsKeptBeforeTheirReadingsWereFixedAreWorkedOutAgain() =
        keptBeforeAFix("[${LyricsFinder.CACHE_VERSION}, ${Readings.VERSION}, ", "[${LyricsFinder.CACHE_VERSION}, ${Readings.VERSION - 1}, ")

    @Test
    fun wordsKeptBeforeChatGptWasAskedToTranslateAnotherWayAreWorkedOutAgain() =
        keptBeforeAFix(", $TRANSLATION_VERSION, null]", ", ${TRANSLATION_VERSION - 1}, null]")

    /** Words kept, then changed as they would have been before a fix, by [before] in what they were worked out with read as [after]: they're worked out again. */
    private fun keptBeforeAFix(before: String, after: String) {
        wordsOf(null, "Walking down the river road\\nSinging to the morning light")
        waitForText("Walking down the river road")
        composeRule.runOnIdle { checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop() }
        waitUntil(TIMEOUT_MS) { File(app.cacheDir, "kept_words.json").let { it.isFile && "river road" in it.readText() } }
        composeRule.settle(checkNotNull(controller) { "Expected controller to be non-null" }.get())
        checkNotNull(controller) { "Expected controller to be non-null" }.destroy()
        // As kept before the fix, with nothing saying where they came from, which only words worked out again have.
        val file = File(app.cacheDir, "kept_words.json")
        val entries = org.json.JSONArray(file.readText())
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONArray(index)
            assertTrue(entry.getString(1), before in entry.getString(1))
            entry.put(1, entry.getString(1).replace(",\"source\":\"lrclib\"", "").replace(before, after))
        }
        file.writeText(entries.toString())

        launch()
        recognize()
        waitForSongCardLyrics()
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.lyrics == "Walking down the river road\nSinging to the morning light" && !controllerModel().uiState.isLoadingLyrics }
        // Worked out again, they say where they're from, kept as the app's left.
        composeRule.runOnIdle { checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop() }
        waitUntil(TIMEOUT_MS) { File(app.cacheDir, "kept_words.json").readText().contains("\\\"source\\\":\\\"lrclib\\\"") }
    }

    @Test
    fun chordsSwitchedOffStopBeingLookedUp() {
        wordsOf(null, "Walking down the river road\\nSinging to the morning light")
        waitForText("Walking down the river road")
        val words = fake.handler
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        fake.handler = { request ->
            when (request.url.host) {
                // The first search hangs, then fails; those after it find them.
                "www.ultimate-guitar.com" -> if (searches.incrementAndGet() == 1) {
                    Thread.sleep(2_000)
                    throw IOException("timed out")
                } else {
                    FakeSpotify.html(request, page("""{"results":[{"song_name":"Demo","artist_name":"Band","type":"Chords","votes":5,"tab_url":"https://tabs.ultimate-guitar.com/tab/demo-1"}]}"""))
                }
                "tabs.ultimate-guitar.com" -> FakeSpotify.html(
                    request,
                    page("""{"tab_view":{"wiki_tab":{"content":"[ch]G[/ch]      [ch]C[/ch]\nWalking down the river road\n[ch]D[/ch]\nSinging to the morning light"}}}""")
                )
                else -> words(request)
            }
        }
        studyMenu()
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { searches.get() == 1 }
        // Off mid-lookup and on again: looked up anew, and the one dropped doesn't take them away when it ends.
        click(string(R.string.lyrics_chords))
        click(string(R.string.lyrics_chords))
        waitUntil(TIMEOUT_MS) { chordsOver("Walking down the river road") == listOf("G", "C") }
        Thread.sleep(2_500)
        composeRule.waitForIdle()
        assertEquals(listOf("G", "C"), chordsOver("Walking down the river road"))
    }

    @Test
    fun aSongWithoutChordsShowsJustItsWords() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        wordsOf("[00:01.00] Walking down the river road\\n[00:05.00] Singing to the morning light", "Walking down the river road\\nSinging to the morning light")
        // On from before, they're looked up with the words; neither site has them, and nothing says so.
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { it.startsWith("https://www.ufret.jp/search.php") } }
        assertTrue(fake.requestedUrls.any { it.startsWith("https://www.ultimate-guitar.com/search.php") })
        assertTrue(shown("Walking down the river road"))
        assertNull(chordsOver("Walking down the river road"))
    }

    @Test
    fun theNextSongsChordsAreLookedUpThoughTheLastOneHadNone() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        val hearing = FakeHearing()
        listeningAlong(hearing)
        val words = fake.handler
        val page = { content: String ->
            val store = org.json.JSONObject().put("store", org.json.JSONObject().put("page", org.json.JSONObject().put("data", org.json.JSONObject(content)))).toString()
            """<div class="js-store" data-content="${store.replace("&", "&amp;").replace("\"", "&quot;")}"></div>"""
        }
        fake.handler = { request ->
            when (request.url.host) {
                "www.ufret.jp" -> FakeSpotify.html(request, "")
                // Only Other has chords.
                "www.ultimate-guitar.com" -> FakeSpotify.html(
                    request,
                    if ("Other" in request.url.queryParameter("value").orEmpty()) {
                        page("""{"results":[{"song_name":"Other","artist_name":"Band","type":"Chords","votes":5,"tab_url":"https://tabs.ultimate-guitar.com/tab/other-1"}]}""")
                    } else {
                        page("""{"results":[]}""")
                    }
                )
                "tabs.ultimate-guitar.com" -> FakeSpotify.html(request, page("""{"tab_view":{"wiki_tab":{"content":"[ch]G[/ch]\nOther one\n[ch]C[/ch]\nOther two\n[ch]D[/ch]\nOther three"}}}"""))
                else -> words(request)
            }
        }
        allowMicrophone()
        launch()
        hearing.song("Demo", 2.0)
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { it.startsWith("https://www.ufret.jp/search.php") } }
        hearing.song("Other", 3.0)
        waitUntil(TIMEOUT_MS) { chordsOver("Other one") == listOf("G") }
    }

    @Test
    fun japaneseWordsShowTheirKanaRomajiAndTranslationAlsoFloating() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        // Readings are on from the start.
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        // Each line laid out as a whole, the kana after a kanji as written.
        assertTrue(shown("食べる") && readingShown("た"))
        learnMenu()
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("yozora ni hoshi ga") }
        click(string(R.string.lyrics_translation))
        waitUntil(TIMEOUT_MS) { shown("[夜空に星が]") }
        assertTrue(shown("[食べる]"))

        // Floating, the line being sung brings its readings over its kanji, its romaji and its translation along.
        val floating = floatNow()
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
        val floatingReadings = composeRule.onAllNodes(
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(FLOATING_LYRICS_TAG)) and
                androidx.compose.ui.test.SemanticsMatcher("has readings") { it.config.getOrElseNullable(ReadingsShown) { null } != null },
            useUnmergedTree = true
        ).fetchSemanticsNodes().single().config[ReadingsShown]
        assertEquals(listOf("よぞら", "ほし"), floatingReadings)
        // Not again as a line of kana of its own.
        assertFalse(shown("よぞらにほしが"))
        assertTrue(shown("yozora ni hoshi ga"))
        assertTrue(shown("[夜空に星が]"))
        floating.destroy()
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()

        // Switched off, each goes; kept off for the next song.
        learnMenu()
        click(string(R.string.lyrics_readings))
        click(string(R.string.lyrics_romanized))
        click(string(R.string.lyrics_translation))
        composeRule.waitForIdle()
        assertFalse(readingShown("よぞら"))
        assertFalse(shown("[食べる]"))
        assertFalse(prefs().getBoolean("lyrics_readings", true))
        assertFalse(prefs().getBoolean("lyrics_translation", true))
    }

    /** The readings drawn over the floating line's kanji; null when it has none drawn over it. */
    private fun floatingReadings() = composeRule.onAllNodes(
        androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(FLOATING_LYRICS_TAG)) and
            androidx.compose.ui.test.SemanticsMatcher("has readings") { it.config.getOrElseNullable(ReadingsShown) { null } != null },
        useUnmergedTree = true
    ).fetchSemanticsNodes().singleOrNull()?.config?.get(ReadingsShown)

    /** How many times [text] floats. */
    private fun floating(text: String) = composeRule.onAllNodes(
        hasText(text) and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(FLOATING_LYRICS_TAG)),
        useUnmergedTree = true
    ).fetchSemanticsNodes().size

    @Test
    fun aLineAllInKanaFloatsWithNothingOverIt() {
        wordsOf("[00:00.00] ひかりが\\n[00:30.00] 夜空に星が", "ひかりが\\n夜空に星が")
        waitForText("ひかりが")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        val floatingWords = floatNow()
        assertEquals(1, floating("ひかりが"))
        assertNull(floatingReadings())
        floatingWords.destroy()
    }

    @Test
    fun wordsInKanaCanShowTheirKatakanaInHiraganaThereAndFloating() {
        wordsOf("[00:00.00] ドアを叩いて\\n[00:30.00] 食べる", "ドアを叩いて\\n食べる")
        waitUntil(TIMEOUT_MS) { readingShown("たた") }
        learnMenu()
        click(string(R.string.lyrics_display_kana))
        // Only the kanji change: the katakana stays as written.
        waitUntil(TIMEOUT_MS) { shown("ドアをたたいて") }
        click(string(R.string.lyrics_katakana_as_hiragana))
        waitUntil(TIMEOUT_MS) { shown("どあをたたいて") }
        assertTrue(prefs().getBoolean("lyrics_katakana_as_hiragana", false))
        click(string(R.string.lyrics_katakana_as_hiragana))
        waitUntil(TIMEOUT_MS) { shown("ドアをたたいて") }

        // Floating, the same switch, set from the floating words' options, is the lyrics' too.
        val floatingWords = floatNow()
        assertEquals(1, floating("ドアをたたいて"))
        composeRule.runOnIdle { checkNotNull(FloatingLyricsService.host) { "Expected FloatingLyricsService.host to be non-null" }.actions.onKatakanaAsHiraganaChange(true) }
        waitUntil(TIMEOUT_MS) { floating("どあをたたいて") == 1 }
        assertTrue(prefs().getBoolean("lyrics_katakana_as_hiragana", false))
        floatingWords.destroy()
    }

    @Test
    fun floatingReadingsFollowHowTheWordsAreSetToShow() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitForText("食べる")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        // Readings off, the floating line has none, over it or under it.
        learnMenu()
        click(string(R.string.lyrics_readings))
        composeRule.waitForIdle()
        var floatingWords = floatNow()
        assertEquals(1, floating("夜空に星が"))
        assertNull(floatingReadings())
        assertEquals(0, floating("よぞらにほしが"))
        floatingWords.destroy()
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()

        // In kana, the line already is its reading: it floats once, with nothing over it.
        learnMenu()
        click(string(R.string.lyrics_readings))
        click(string(R.string.lyrics_only_kana))
        waitUntil(TIMEOUT_MS) { !shown("夜空に星が") }
        floatingWords = floatNow()
        assertEquals(1, floating("よぞらにほしが"))
        assertNull(floatingReadings())
        floatingWords.destroy()
    }

    @Test
    fun theFloatingDisplayControlsChangeTheActivitysReadingSettings() {
        prefs().edit().putBoolean("lyrics_readings", true).putBoolean("lyrics_translation", false)
            .putBoolean("lyrics_romanized", false).putBoolean("lyrics_romaji_typed", false).commit()
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        val floating = floatNow()
        fun learning() = controllerModel().uiState.learning
        fun changeSize(label: Int, value: Float) {
            composeRule.onNode(hasContentDescription(string(label)) and sliders).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { check(it(value)) }
            composeRule.waitForIdle()
        }
        try {
            floatingSettings()
            click(string(R.string.lyrics_learn))
            changeSize(R.string.lyrics_words_size, 1.5f)
            changeSize(R.string.lyrics_reading_size, 1f)
            assertEquals(1.5f, learning().wordsScale, 0f)
            assertEquals(MAX_READING_SCALE, learning().readingScale, 0f)

            click(string(R.string.lyrics_readings))
            assertFalse(learning().readings)
            composeRule.onNodeWithContentDescription(string(R.string.lyrics_reading_size)).assertDoesNotExist()
            click(string(R.string.lyrics_romanized))
            assertTrue(learning().romanized)
            composeRule.onNodeWithText(string(R.string.lyrics_romaji_typed)).performScrollTo().performClick()
            assertTrue(learning().romajiTyped)
            composeRule.onNodeWithText(string(R.string.lyrics_translation)).performScrollTo().performClick()
            assertTrue(learning().translation)
            changeSize(R.string.lyrics_translation_size, 1.4f)
            assertEquals(1.4f, learning().translationScale, 0f)

            composeRule.onNodeWithContentDescription(string(R.string.lyrics_only_kana)).performScrollTo().performClick()
            waitUntil(TIMEOUT_MS) { floating("よぞらにほしが") == 1 }
            assertEquals(WordsAs.KANA, learning().showsAs)
        } finally {
            floating.destroy()
        }
    }

    @Test
    fun theSongsNameAndArtistShowHowTheyReadAboutTheSong() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる", title = "東京", artist = "星空")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        aboutSong()
        // Readings are on from the start: over the kanji of both.
        waitUntil(TIMEOUT_MS) { readingShown("とうきょう") }
        assertTrue(readingShown("ほしぞら"))
        assertFalse(shown("tookyoo"))
    }

    @Test
    fun theSongsNameAndArtistShowInLatinLettersAsTheWordsDo() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる", title = "東京", artist = "星空")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        // In Latin letters too, as the words are; with readings off, none over them.
        learnMenu()
        click(string(R.string.lyrics_romanized))
        click(string(R.string.lyrics_readings))
        click(string(R.string.lyrics_learn))
        composeRule.waitForIdle()
        aboutSong()
        waitUntil(TIMEOUT_MS) { shown("tookyoo") }
        assertTrue(shown("hoshizora"))
        assertFalse(readingShown("とうきょう"))
        assertTrue(shown("東京"))
    }

    @Test
    fun theSongsNameIsTranslatedAboutTheSongAsTheWordsAre() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる", title = "東京", artist = "星空")
        learnMenu()
        click(string(R.string.lyrics_translation))
        waitUntil(TIMEOUT_MS) { shown("[夜空に星が]") }
        click(string(R.string.lyrics_learn))
        aboutSong()
        waitUntil(TIMEOUT_MS) { shown("[東京]") }
        // Only the title: the artist's is a name.
        assertFalse(shown("[星空]"))
    }

    @Test
    fun theSongsNameIsntTranslatedWithTranslationsOff() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる", title = "東京")
        learnMenu()
        click(string(R.string.lyrics_translation))
        waitUntil(TIMEOUT_MS) { shown("[夜空に星が]") }
        // Translated already, switched off, it goes. The name's translation comes on the fake's own threads, after the
        // words', so it's waited for as it's taken in, not as it's asked: one taken in after the check would go unseen.
        waitUntil(TIMEOUT_MS) { composeRule.runOnIdle { controllerModel().uiState.learning.titleMeaning } == "[東京]" }
        click(string(R.string.lyrics_translation))
        click(string(R.string.lyrics_learn))
        aboutSong()
        waitUntil(TIMEOUT_MS) { shown("東京") && composeRule.onAllNodes(hasText("東京")).fetchSemanticsNodes().size == 2 }
        assertFalse(shown("[東京]"))
    }

    @Test
    fun aNameAsWrittenInLatinLettersSaysItOnce() {
        wordsOf("[00:00.00] 夜空に星が\\n[00:30.00] 食べる", "夜空に星が\\n食べる", title = "Tokyo")
        waitUntil(TIMEOUT_MS) { readingShown("よぞら") }
        learnMenu()
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("yozora ni hoshi ga") }
        click(string(R.string.lyrics_learn))
        aboutSong()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText("Tokyo")).fetchSemanticsNodes().size == 2 }
        // Already in Latin letters, the name isn't written out again under itself.
        assertEquals(2, composeRule.onAllNodes(hasText("Band")).fetchSemanticsNodes().size)
        assertFalse(shown("tokyo"))
    }

    @Test
    fun japaneseRomajiCanBeSpelledAsTyped() {
        wordsOf("[00:00.00] 東京を\\n[00:30.00] 食べる", "東京を\\n食べる")
        waitForText("食べる")
        learnMenu()
        // Only with romaji shown.
        assertFalse(shown(string(R.string.lyrics_romaji_typed)))
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("tookyoo o") }
        click(string(R.string.lyrics_romaji_typed))
        waitUntil(TIMEOUT_MS) { shown("toukyou wo") }
        assertFalse(shown("tookyoo o"))
        assertTrue(prefs().getBoolean("lyrics_romaji_typed", false))
        // Only in romaji, too.
        click(string(R.string.lyrics_only_latin))
        waitUntil(TIMEOUT_MS) { !shown("東京を") }
        assertTrue(shown("toukyou wo"))
        assertTrue(shown(string(R.string.lyrics_romaji_typed)))
    }

    @Test
    fun koreanWordsFloatTheirLatinLettersOnce() {
        wordsOf("[00:00.00] 사랑해\\n[00:30.00] 좋아", "사랑해\\n좋아")
        waitForText("사랑해")
        learnMenu()
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("saranghae") }

        // Hangul's reading is its Latin letters, so floating, they show once, not as both.
        val floating = floatNow()
        composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).assertExists()
        assertEquals(1, composeRule.onAllNodesWithText("saranghae", useUnmergedTree = true).fetchSemanticsNodes().size)
        floating.destroy()
    }

    @Test
    fun wordsAlreadyInTheAppsLanguageSayNothingAndTheirWordsMeanWhatTheDictionarySays() {
        // Answered from the start: the words are looked up on the fake's own threads, so a handler swapped in after
        // wordsOf could answer that lookup too, late, and leave the song with no words.
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars", sites = { request ->
            when {
                // Already in English, each line, or word, comes back as it was.
                request.url.host == GOOGLE_TRANSLATE_HOST -> FakeSpotify.html(request, googleRows(request) { it })
                // The words, and all but the dictionary, as wordsOf answers them.
                !request.url.toString().startsWith(Translator.WIKTIONARY_URL) -> null
                request.url.encodedPath.endsWith("/night") -> FakeSpotify.html(request, """{"en":[{"definitions":[{"definition":"The time between sunset and sunrise."}]}]}""")
                else -> FakeSpotify.html(request, "{}", code = 404)
            }
        })
        waitForText("Stars")
        learnMenu()
        click(string(R.string.lyrics_translation))
        // Not an error, and nothing worth saying: there's just nothing to translate them into. Google's answer comes on the
        // fake's own threads, so it's looked at once translating is over, not once it's asked.
        waitUntil(TIMEOUT_MS) {
            fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it } && composeRule.runOnIdle { !controllerModel().uiState.learning.translating }
        }
        assertFalse(described(string(R.string.lyrics_translation_failed)))

        // The card covers the words, so it goes away before one can be held.
        click(string(R.string.lyrics_learn))
        composeRule.onNodeWithText("Night sky").performTouchInput { longClick() }
        composeRule.waitForIdle()
        val line = composeRule.onNode(hasText("Night sky") and androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG))
        waitUntil(TIMEOUT_MS) { runCatching { line.performFirstLinkClick { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag == "Night" } }.isSuccess }
        waitForText("The time between sunset and sunrise.")
        // Signed out, there are no examples to ask for.
        assertFalse(shown(string(R.string.lyrics_examples)))
        line.performFirstLinkClick { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag == "sky" }
        waitForText(string(R.string.lyrics_word_unknown))
    }

    @Test
    fun wordsAreTranslatedIntoTheLanguagePicked() {
        prefs().edit().putBoolean("lyrics_translation", true).putString("translate_into", "pt-BR").commit()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it && "tl=pt-BR" in it })
    }

    @Test
    fun songsInALanguageTheUserReadsArentTranslated() {
        var language = "en"
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { language } }
        prefs().edit().putBoolean("lyrics_translation", true).putStringSet("untranslated_languages", setOf("en", "fr")).commit()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitForText("Stars")
        waitForFinishedWords()
        assertFalse(shown("[Stars]"))
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.none { GOOGLE_TRANSLATE_HOST in it || "api.mymemory.translated.net" in it })
        // Done with, not still translating.
        assertFalse(controllerModel().uiState.learning.translating)
        // One in a language not picked is.
        language = "es"
        controllerModel().setUntranslated(setOf("en"))
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
    }

    @Test
    fun aReopenedJapaneseSheetDoesNotKeepTheTitleInAnUnwantedTranslation() {
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "ja" } }
        MainActivity.uniDicFactory = { _, _ -> null }
        prefs().edit().putBoolean("lyrics_translation", true).putBoolean("lyrics_readings", true)
            .putString("translate_into", "en").commit()
        wordsOf(null, "都会の夜", sites = { request -> if (request.url.host == "utaten.com") utaTenHasNone(request) else null })
        waitUntil(TIMEOUT_MS) {
            composeRule.runOnIdle { controllerModel().uiState.learning.titleMeaning == "[Demo]" && !controllerModel().uiState.learning.readingsUnfinished }
        }
        composeRule.runOnIdle { controllerModel().keep() }
        composeRule.runOnIdle {
            controllerModel().dismissLyrics()
            controllerModel().setUntranslated(setOf("ja"))
            controllerModel().showLyrics()
        }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.translations == listOf(null) }
        assertNull(controllerModel().uiState.learning.titleMeaning)
    }

    @Test
    fun aSongAlreadyInTheLanguageItWouldBeTranslatedIntoIsntWhateverItsVariety() {
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "es" } }
        prefs().edit().putBoolean("lyrics_translation", true).putString("translate_into", "es-AR").commit()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitForText("Stars")
        waitForFinishedWords()
        assertFalse(shown("[Stars]"))
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.none { GOOGLE_TRANSLATE_HOST in it || "api.mymemory.translated.net" in it })
    }

    @Test
    fun aSongInTraditionalChineseIsStillTranslatedIntoSimplified() {
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "zh-TW" } }
        prefs().edit().putBoolean("lyrics_translation", true).putString("translate_into", "zh-CN").commit()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
    }

    @Test
    fun aSongWhoseLanguageCantBeToldIsTranslated() {
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { null } }
        prefs().edit().putBoolean("lyrics_translation", true).putStringSet("untranslated_languages", setOf("en")).commit()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars")
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
    }

    @Test
    fun wordsAreTranslatedIntoTheAppsLanguageAsItIsNow() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        MainActivity.listenAlongPauseMs = 0
        MainActivity.hearingFactory = { FakeHearing().apply { song("Demo", 2.0) } }
        fake.handler = { request ->
            when (request.url.host) {
                GOOGLE_TRANSLATE_HOST -> translation(request, 200)
                else -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Night sky\nStars"}]""")
            }
        }
        allowMicrophone()
        launch()
        // The app's language changed since Crosstune opened, as in its settings.
        app.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags("ja")
        recognize()
        waitForText("Demo")
        click(string(R.string.lyrics_button))
        waitForText("Night sky")
        waitUntil(TIMEOUT_MS) { fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it } }
        assertTrue(fake.requestedUrls.toString(), fake.requestedUrls.any { GOOGLE_TRANSLATE_HOST in it && "tl=ja" in it })
    }

    @Test
    fun offlineTheWordsWaitForTheInternetAndComeOnceItsBack() {
        val connection = FakeConnection(online = false)
        MainActivity.connectionFactory = { connection }
        var down = true
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars", sites = { if (down) throw IOException("offline") else null })
        // Where the words would be, it says it's offline, with nothing to tap, and the bar says so too.
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithContentDescription(string(R.string.offline)).fetchSemanticsNodes().size == 2 }
        assertFalse(described(string(R.string.retry_button)))
        down = false
        connection.online.value = true
        waitForText("Night sky")
        assertFalse(described(string(R.string.offline)))
    }

    @Test
    fun offlineATranslationWaitsAndComesOnceBack() {
        val connection = FakeConnection()
        MainActivity.connectionFactory = { connection }
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        translationsLaterAnswered()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars", translations = 503)
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_translation_failed)) }
        // Offline, the bar says why, rather than a button to try again that can't work yet.
        connection.online.value = false
        waitUntil(TIMEOUT_MS) { described(string(R.string.offline)) && !described(string(R.string.lyrics_translation_failed)) }
        translationsAnswerNow()
        connection.online.value = true
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
    }

    @Test
    fun aTranslationThatCantBeDoneOffersToTryAgain() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        translationsLaterAnswered()
        wordsOf("[00:00.00] Night sky\\n[00:30.00] Stars", "Night sky\\nStars", translations = 503)
        // Shown as a button to try again, with no words of its own.
        waitUntil(TIMEOUT_MS) { described(string(R.string.lyrics_translation_failed)) }
        assertFalse(shown(string(R.string.lyrics_translation_failed)))
        assertFalse(shown("[Stars]"))
        translationsAnswerNow()
        click(string(R.string.lyrics_translation_failed))
        waitUntil(TIMEOUT_MS) { shown("[Stars]") }
        assertFalse(described(string(R.string.lyrics_translation_failed)))
        // English has no readings to offer, only a translation; it can still be learned.
        assertTrue(described(string(R.string.lyrics_study)))
        learnMenu()
        assertFalse(described(string(R.string.lyrics_as_written)))
        assertFalse(described(string(R.string.lyrics_readings)))
        assertFalse(described(string(R.string.lyrics_romanized)))
    }

    @Test
    fun russianWordsShowAsWrittenOrInLatinLettersWithTheirOwnLetterForWritten() {
        wordsOf(null, "Привет мир")
        waitForText("Привет мир")
        learnMenu()
        // Each script has a letter of its own in the picker, and only Japanese has kana.
        assertTrue(described(string(R.string.lyrics_as_written)))
        assertFalse(described(string(R.string.lyrics_only_kana)))
        assertFalse(described(string(R.string.lyrics_readings)))
        click(string(R.string.lyrics_only_latin))
        waitUntil(TIMEOUT_MS) { shown("Privet mir") }
    }

    @Test
    fun untimedKoreanWordsAreRomanizedLineByLine() {
        prefs().edit().putBoolean("lyrics_readings", true).commit()
        wordsOf(null, "사랑해\\n한국")
        waitForText("한국")
        learnMenu()
        // Hangul reads as it's written, so there are only Latin letters, and no kana.
        assertFalse(described(string(R.string.lyrics_readings)))
        assertFalse(described(string(R.string.lyrics_only_kana)))
        click(string(R.string.lyrics_romanized))
        waitUntil(TIMEOUT_MS) { shown("saranghae") }
        assertTrue(shown("hanguk"))

        // The card covers the line. Once it is out of the way, a tap opens the line to study,
        // its words looked up as the lines are translated.
        click(string(R.string.lyrics_learn))
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        composeRule.waitForIdle()
        assertFalse(shown(string(R.string.lyrics_repeat_line)))
        // The line, once, with its words to tap in it.
        val line = hasText("사랑해") and androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG)
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(line).fetchSemanticsNodes().isNotEmpty() }
        // Written once in the sheet: no list of its words besides.
        assertEquals(1, composeRule.onAllNodes(hasText("사랑해") and !androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(LYRIC_LINE_TAG)) and !androidx.compose.ui.test.hasTestTag(LYRIC_LINE_TAG)).fetchSemanticsNodes().size)
        // Its words are found as Readings splits them, a moment after it opens, then tapped.
        waitUntil(TIMEOUT_MS) { runCatching { composeRule.onNode(line).performFirstLinkClick() }.isSuccess }
        waitUntil(TIMEOUT_MS) { shown("[사랑해]") }
    }

    @Test
    fun aWordInOldKanaSaysHowItIsSpelledTodayWhileTheLyricKeepsItsOwn() {
        prefs().edit().putBoolean("lyrics_readings", true).putBoolean("lyrics_translation", true).commit()
        TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
        MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        wordsOf(null, "思ひ出")
        waitUntil(TIMEOUT_MS) { readingShown("おも") }
        // A tap on the line opens it to study, its words to tap.
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        composeRule.waitForIdle()
        // In the sheet, the line with its reading over its kanji; its word taps for its meaning.
        val word = hasText("思") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG))
        waitUntil(TIMEOUT_MS) { runCatching { composeRule.onAllNodes(word).onFirst().performFirstLinkClick() }.isSuccess }
        waitForText(string(R.string.lyrics_word_modern, "思い出"))
        // Its meaning is asked for in today's spelling (the fake answers a word in brackets): the translator knows 思い出, not 思ひ出.
        waitUntil(TIMEOUT_MS) { shown("[思い出]") }
        // The card names it; the lyric above it is as it was sent.
        assertTrue(shown("思ひ出"))
    }

    @Test
    fun aTappedWordMeansWhatItsReadingSaysInTheLineSheet() = tapsTheMark(uniDic = false)

    @Test
    fun aTappedWordMeansWhatItsReadingSaysInTheLineSheetWithUniDic() = tapsTheMark(uniDic = true)

    @Test
    fun signedInWithChatGptATappedWordGoesToOpenAiWithItsLineEvenInEnglish() {
        val openAi = signedInWithChatGpt()
        tapsTheMark(uniDic = false, openAi = openAi, meaning = "the heavens")
        // ChatGPT is asked the word in its line, as the privacy page says; the app's dictionary isn't what answers.
        val asked = openAi.asked.filter { "a word in it" in it.getString("instructions") }
        assertEquals(1, asked.size)
        val input = org.json.JSONObject(asked.single().getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals("印", input.getString("word"))
        assertEquals("それが愛の印", input.getString("line"))
        assertFalse(shown("mark; symbol; badge"))
    }

    @Test
    fun whenChatGptsAnswerFailsATappedWordMeansWhatItsReadingSays() {
        val openAi = signedInWithChatGpt()
        val replies = openAi.reply
        openAi.reply = { body -> if ("a word in it" in body.getString("instructions")) 500 to "" else replies(body) }
        tapsTheMark(uniDic = false, openAi = openAi)
        assertEquals(1, openAi.asked.count { "a word in it" in it.getString("instructions") })
    }

    /**
     * 印 sung しるし, tapped in the line's sheet, is a mark, not a seal, whichever dictionary reads the line; signed in
     * with [openAi], what ChatGPT says, [meaning].
     */
    private fun tapsTheMark(uniDic: Boolean, openAi: FakeOpenAi? = null, meaning: String = "mark; symbol; badge") {
        prefs().edit().putBoolean("lyrics_readings", true).putBoolean("lyrics_translation", true).commit()
        if (uniDic) {
            TestUniDic.files.copyRecursively(File(app.noBackupFilesDir, "unidic/files"))
            MainActivity.uniDicFactory = { _, client -> UniDic(client, File(app.noBackupFilesDir, "unidic"), mayFetch = { true }) }
        }
        wordsOf(null, "それが愛の印", openAi = openAi)
        waitUntil(TIMEOUT_MS) { readingShown("しるし") }
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        composeRule.waitForIdle()
        val word = hasText("印") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG))
        waitUntil(TIMEOUT_MS) { runCatching { composeRule.onAllNodes(word).onFirst().performFirstLinkClick() }.isSuccess }
        // Translations are into English, so the reading's own glosses show, or ChatGPT's answer, and the word isn't sent to a translator.
        waitForText(meaning)
        assertFalse(shown("[印]"))
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        /** Another app that plays videos, as NewPipe does. */
        const val NEWPIPE = "org.schabi.newpipe"
        /** YouTube, whose recordings are named after its package. */
        const val YOUTUBE = "com.google.android.youtube"
        /** A made-up song, and how long it is. */
        const val LANTERNS = "Paper Lanterns"
        const val LANTERNS_MS = 302_000L

        /** More frames than the words written again take to show, one at a time. */
        const val FRAMES_TO_SHOW = 10

        /**
         * For a dictionary that never comes to fail the test. The wait ends the moment it's here, 1 to 3 s in on a busy
         * machine, whatever this says. It stays under the 30 s mutation testing gives a test, so a change that never sets
         * the dictionary fails a test there instead of only running out of time.
         */
        const val UNIDIC_MS = 20_000L
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val NO_MATCH = """{"matches":[]}"""
        const val MATCH = """{"matches":[{"id":"1"}],"track":{"title":"Iris","subtitle":"The Goo Goo Dolls",""" +
            """"hub":{"actions":[{"type":"applemusicplay","id":"1109658204"}]}}}"""

        /** Timed words in romaji, as LRCLIB has some Japanese songs. */
        const val ROMAJI = "[00:00.00] yoru ni kimi wa\\n[00:01.00] hoshi ga hikaru\\n[00:30.00] boku mo namida\\n[09:00.00] ashita no uta"

        /** What ChatGPT writes the romaji lines of the tests in. */
        val ROMAJI_JAPANESE = mapOf("yoru ni kimi wa" to "夜に君は", "hoshi ga hikaru" to "星が光る", "boku mo namida" to "僕も涙", "ashita no uta" to "明日の歌")

        /** Timed words in Korean written in Latin letters, as LRCLIB has some Korean songs. */
        const val ROMANIZED_KOREAN = "[00:00.00] neon nae mameul molla\\n[00:01.00] geu ttae uri dasi\\n[00:30.00] naega neol bureul ttae\\n[09:00.00] haneul arae"

        /** What ChatGPT writes the Korean lines of the tests in. */
        val ROMANIZED_HANGUL = mapOf("neon nae mameul molla" to "넌 내 맘을 몰라", "geu ttae uri dasi" to "그 때 우리 다시", "naega neol bureul ttae" to "내가 널 부를 때", "haneul arae" to "하늘 아래")
    }

    /** Waits for the words, shown whole when nothing helps read them. */
    private fun waitForWords() = waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(hasText("Stars", substring = true)).fetchSemanticsNodes().isNotEmpty() }

    /** The catalogue has Moon by Luna, and whatever else ChatGPT names isn't found; otherwise as [before]. */
    private fun withCatalogue(before: (okhttp3.Request) -> okhttp3.Response) {
        fake.handler = { request ->
            val q = request.url.queryParameter("q").orEmpty()
            when {
                request.url.host == "api.deezer.com" && "Moon" in q -> FakeSpotify.html(request, """{"data":[{"id":1,"title":"Moon","link":"https://www.deezer.com/track/1","artist":{"name":"Luna"}}]}""")
                request.url.host == "api.deezer.com" && "Rain" in q -> FakeSpotify.html(request, """{"data":[{"id":2,"title":"Rain","link":"https://www.deezer.com/track/2","artist":{"name":"Cloud"}}]}""")
                request.url.host == "api.deezer.com" && "Sun" in q -> FakeSpotify.html(request, """{"data":[{"id":3,"title":"Sun","link":"https://www.deezer.com/track/3","artist":{"name":"Day"}}]}""")
                request.url.host == "api.deezer.com" || request.url.host == "itunes.apple.com" -> FakeSpotify.html(request, """{"data":[],"results":[]}""")
                else -> before(request)
            }
        }
    }

    @Test
    fun theWordsToKnowAreSavedToPractiseAndAskedAgainAfterFailing() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("6 to 10 words" in body.getString("instructions")) 500 to "" else answers(body) }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitForWords()
        aboutSong(R.string.song_tab_words)
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_words_to_know_failed)) }
        openAi.reply = answers
        click(string(R.string.retry_button))
        waitForText("cielo")
        assertTrue(shown("estrellas"))
        // Saved, it's practised like a line, with its meaning.
        click(string(R.string.lyrics_save_word, "sky"))
        assertEquals(SavedLine("sky", translation = "cielo", title = "Demo", artist = "Band", line = "Night sky"), SavedLinesStore(prefs()).load().single())
        assertTrue(composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_word_saved, "sky"))).fetchSemanticsNodes().isNotEmpty())
        // Tapped again, it's let go.
        click(string(R.string.lyrics_word_saved, "sky"))
        assertTrue(SavedLinesStore(prefs()).load().isEmpty())
        // Closed and opened again, they're there, not asked again.
        val asked = openAi.askedFor("6 to 10 words")
        composeRule.onNode(hasText("cielo")).performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown("cielo") }
        aboutSong(R.string.song_tab_words)
        waitForText("cielo")
        assertNotNull(controllerModel().uiState.learning.wordsToKnow?.value)
        assertEquals(asked, openAi.askedFor("6 to 10 words"))
        // Choosing the song's lines, those with words worth knowing say so.
        composeRule.onNode(hasText("cielo")).performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown("cielo") }
        studyMenu()
        click(string(R.string.practice_song))
        assertTrue(described(string(R.string.learn_song_new_words)))
    }

    @Test
    fun theArtistIsToldInPartsAndAskedAgainAfterFailing() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        val stillWriting = CountDownLatch(1)
        openAi.reply = { body ->
            if ("get to know the artists" in body.getString("instructions")) {
                check(stillWriting.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
                500 to ""
            } else answers(body)
        }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitForWords()
        val progress = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)
        try {
            aboutSong(R.string.song_tab_artist)
            waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(progress).fetchSemanticsNodes().isNotEmpty() }
            waitUntil(TIMEOUT_MS) { openAi.askedFor("get to know the artists") == 1 }
            assertFalse(shown("Night pop."))
            click(string(R.string.song_tab_artist))
        } finally {
            stillWriting.countDown()
        }
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_about_artist_failed)) }
        openAi.reply = answers
        click(string(R.string.retry_button))
        waitForText("Night pop.")
        assertEquals(2, openAi.askedFor("get to know the artists"))
        assertTrue(shown("Origin") && shown("Rome") && shown("Sunrise") && shown("2020"))
        composeRule.onNode(progress).assertDoesNotExist()
        // Asked about again, it's there already.
        val asked = openAi.askedFor("get to know the artists")
        composeRule.onNode(hasText("Night pop.")).performTouchInput { swipeDown() }
        waitUntil(TIMEOUT_MS) { !shown("Night pop.") }
        aboutSong(R.string.song_tab_artist)
        waitForText("Night pop.")
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.artist?.done == true }
        assertEquals(asked, openAi.askedFor("get to know the artists"))
    }

    @Test
    fun whatTheSongMeansSaysWhatItCoversAndAnswersQuestions() {
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitForWords()
        aboutSong()
        waitForText("A night under the stars.")
        // The song it covers and the one it samples.
        waitUntil(TIMEOUT_MS) { shown("Old Band") }
        assertTrue(shown(string(R.string.song_original)) && shown(string(R.string.song_samples)) && shown("Drummer"))
        // Explained, more can be asked about it.
        composeRule.onNode(hasText(string(R.string.lyrics_ask_song))).performScrollTo().performTextInput("Why stars?")
        click(string(R.string.lyrics_ask_send))
        waitForText("It's about stars.")
        val asked = openAi.asked.last().getJSONArray("input").getJSONObject(0).getString("content")
        assertTrue(asked, asked.contains("What you said about it:\nYear: 1985") && asked.endsWith("Question: Why stars?"))
        // The next goes with it; failing says so.
        openAi.reply = { 500 to "" }
        composeRule.onNode(hasText(string(R.string.lyrics_ask_song))).performScrollTo().performTextInput("And night?")
        click(string(R.string.lyrics_ask_send))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_ask_failed)) }
        // The song it covers opens like a song looked up, leaving the words.
        composeRule.onNode(hasText("First Demo")).performScrollTo().performClick()
        waitUntil(TIMEOUT_MS) { !shown(string(R.string.song_original)) && shown("First Demo") && shown("Old Band") }
    }

    @Test
    fun whatChatGptSaysAboutASongArrivingAfterTheNextSongTookOverIsntShownForIt() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        val late = java.util.concurrent.CountDownLatch(1)
        val answeredLate = java.util.concurrent.atomic.AtomicInteger()
        val aboutDemo = { body: org.json.JSONObject ->
            val instructions = body.getString("instructions")
            ("covers and samples" in instructions || "explain the song in four parts" in instructions) &&
                "Demo" in body.getJSONArray("input").getJSONObject(0).getString("content")
        }
        // What it says about Demo comes only once the next song plays, however long that takes; about any other, there's nothing to say.
        openAi.reply = { body ->
            val instructions = body.getString("instructions")
            when {
                aboutDemo(body) -> { late.await(); answers(body).also { answeredLate.incrementAndGet() } }
                "covers and samples" in instructions || "explain the song in four parts" in instructions -> 500 to ""
                else -> answers(body)
            }
        }
        // The asks about Demo the app let go of.
        val letGo = java.util.concurrent.atomic.AtomicInteger()
        MainActivity.httpClientFactory = {
            fake.client().newBuilder().eventListener(object : okhttp3.EventListener() {
                override fun canceled(call: okhttp3.Call) {
                    if (call.request().url.toString() == ChatGpt.RESPONSES_URL && aboutDemo(org.json.JSONObject(FakeSpotify.bodyOf(call.request())))) letGo.incrementAndGet()
                }
            }).build()
        }
        // Let go of at the end, passing or failing, so no answer waits past the test.
        try {
            val hearing = FakeHearing()
            listeningAlong(hearing)
            val words = fake.handler
            fake.handler = { request -> openAi.answer(request) ?: words(request) }
            allowMicrophone()
            launch()
            hearing.song("Demo", 2.0)
            recognize()
            waitForText("Demo")
            click(string(R.string.lyrics_button))
            waitUntil(TIMEOUT_MS) { lit("Demo one") }
            aboutSong()
            waitUntil(TIMEOUT_MS) { openAi.asked.count(aboutDemo) == 2 }
            hearing.song("Other", 1.0)
            waitUntil(TIMEOUT_MS) { lit("Other one") }
            // Both asks about Demo were let go of as Other took over, so their answers have nowhere to go.
            waitUntil(TIMEOUT_MS) { letGo.get() == 2 }
            late.countDown()
            waitUntil(TIMEOUT_MS) { answeredLate.get() == 2 }
            composeRule.waitForIdle()
            // Other's words don't say Demo covers First Demo, or what Demo is about.
            val learning = controllerModel().uiState.learning
            assertNull(learning.songFacts)
            assertFalse(learning.songExplanation?.text.orEmpty().contains("under the stars"))
            assertFalse(shown("Old Band") || shown("A night under the stars."))
        } finally {
            late.countDown()
        }
    }



    @Test
    fun aWordCanBeSeenInExamplesAndSaysSoWhenItCant() {
        prefs().edit().putBoolean("lyrics_translation", true).commit()
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("example sentences" in body.getString("instructions")) 500 to "" else answers(body) }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("«Stars»") }
        composeRule.onAllNodesWithTag(LYRIC_LINE_TAG)[0].performClick()
        // A whole line has no examples: only a word in it does, once it's tapped and its meaning found.
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_save_line)) }
        assertFalse(shown(string(R.string.lyrics_examples)))
        val line = hasText("Night sky") and androidx.compose.ui.test.hasTestTag(STUDY_LINE_TAG)
        waitUntil(TIMEOUT_MS) { runCatching { composeRule.onNode(line).performFirstLinkClick() }.isSuccess }
        waitUntil(TIMEOUT_MS) { shown("the heavens") }
        click(string(R.string.lyrics_examples))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.lyrics_examples_failed)) }
        openAi.reply = answers
        click(string(R.string.lyrics_examples))
        waitForText("The sky is blue.")
        assertTrue(shown("El cielo es azul."))
        val sent = org.json.JSONObject(openAi.asked.last { "example sentences" in it.getString("instructions") }.getJSONArray("input").getJSONObject(0).getString("content"))
        assertEquals("Night", sent.getString("word"))
        assertEquals("Night sky", sent.getString("line"))
        val examplesButton = hasText(string(R.string.lyrics_examples)) and androidx.compose.ui.test.hasClickAction()
        assertTrue(composeRule.onAllNodes(examplesButton).fetchSemanticsNodes().isEmpty())
        // Tapped again, the word starts without them.
        composeRule.onNode(line).performFirstLinkClick()
        waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(examplesButton).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(shown("The sky is blue."))
    }

    @Test
    fun songsLikeOneAreAPlaylistOfThoseInTheCatalogue() {
        val openAi = signedInWithChatGpt()
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitForWords()
        withCatalogue(fake.handler)
        aboutSong()
        composeRule.onNode(hasText(string(R.string.lyrics_songs_like))).performScrollTo().performClick()
        // The words close for the songs, the one the catalogue doesn't have left out.
        waitUntil(TIMEOUT_MS) { shown(string(R.string.songs_like_label)) && shown("Moon") }
        assertTrue(shown("Luna") && shown("Demo"))
        assertFalse(shown("Made Up"))
        // A link copied meanwhile doesn't replace them.
        val clip = ClipData.newPlainText("copied", "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC")
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        ClipDescription::class.java.getDeclaredMethod("setTimestamp", Long::class.javaPrimitiveType).invoke(clip.description, System.currentTimeMillis() - 1_000)
        checkNotNull(controller) { "Expected controller to be non-null" }.windowFocusChanged(false)
        checkNotNull(controller) { "Expected controller to be non-null" }.windowFocusChanged(true)
        composeRule.waitForIdle()
        assertTrue(shown(string(R.string.songs_like_label)) && shown("Moon"))
    }

    @Test
    fun songsLikeOneThatArentFoundSaySo() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("You recommend songs" in body.getString("instructions")) 200 to FakeOpenAi.stream("[]") else answers(body) }
        wordsOf(null, "Night sky\\nStars", openAi = openAi)
        waitForWords()
        withCatalogue(fake.handler)
        aboutSong()
        composeRule.onNode(hasText(string(R.string.lyrics_songs_like))).performScrollTo().performClick()
        waitUntil(TIMEOUT_MS) { shown(string(R.string.error_no_songs_like)) }
        assertFalse(shown(string(R.string.songs_like_label)))
    }

    @Test
    fun aMoodSearchedMakesAPlaylistOfChatGptsPicks() {
        val openAi = signedInWithChatGpt()
        openAi.reply = { 200 to FakeOpenAi.stream("""[{"title": "Moon", "artist": "Luna"}, {"title": "Rain", "artist": "Cloud"}, {"title": "Sun", "artist": "Day"}]""") }
        withCatalogue(fake.handler)
        launch()
        composeRule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("calm rainy night songs")
        click(string(R.string.search_button))
        waitUntil(TIMEOUT_MS) { shown(string(R.string.song_search_playlist)) }
        click(string(R.string.song_search_playlist))
        // A list named after the mood, with ChatGPT's songs, to play or share like a playlist.
        waitForDescription(string(R.string.copy_songs_button))
        val playlist = checkNotNull(controllerModel().uiState.result)
        assertEquals(ItemType.PLAYLIST, playlist.type)
        assertEquals("calm rainy night songs", playlist.title)
        assertEquals(listOf("Moon", "Rain", "Sun"), playlist.tracks.map { it.title })
        assertFalse(shown(string(R.string.song_search_playlist)))
        assertFalse(shown(string(R.string.songs_like_label)))
    }

    @Test
    fun japaneseFoundInRomajiIsWrittenInJapaneseSignedInKeepingItsTiming() {
        val openAi = signedInWithChatGpt()
        wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi)
        // In Japanese, the line being sung still lit, and the menu says ChatGPT wrote it.
        waitUntil(TIMEOUT_MS) { shown("夜に君は") && shown("明日の歌") }
        composeRule.onNode(hasText("星が光る") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).assertExists()
        assertFalse(shown("yoru ni kimi wa"))
        learnMenu()
        assertTrue(described(string(R.string.lyrics_from_romaji)))
        // Read as Japanese now, it can show in kana, or its own romaji.
        click(string(R.string.lyrics_only_kana))
        waitUntil(TIMEOUT_MS) { shown("よるにきみは") }
        click(string(R.string.lyrics_as_written))
        waitUntil(TIMEOUT_MS) { shown("夜に君は") }
    }

    @Test
    fun japaneseWrittenFromRomajiIsReadAndHasItsChordsLookedUpAgain() {
        prefs().edit().putBoolean("lyrics_readings", true).putBoolean("lyrics_chords", true).commit()
        val openAi = signedInWithChatGpt()
        val chordSites = chordSitesWithNone()
        wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi, sites = { request -> chordSites(request) ?: utaTenHasNone(request).takeIf { request.url.host == "utaten.com" } })
        waitUntil(TIMEOUT_MS) { shown("夜に君は") }
        // Read as Japanese now, and the chords looked for again, for these words.
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.learning.lines.isNotEmpty() }
        waitUntil(TIMEOUT_MS) { controllerModel().uiState.chords.let { it.loading || it.tried } }
    }

    @Test
    fun aWordLookedUpInTheRomajiClosesOnceTheyreWrittenInJapanese() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        val written = CountDownLatch(1)
        openAi.reply = { body ->
            // Written in Japanese only once a word of the romaji is looked up.
            if ("restore song lyrics written in romaji" in body.getString("instructions")) written.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            answers(body)
        }
        wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("yoru ni kimi wa") }
        composeRule.runOnIdle { controllerModel().tutoring.lookUpWord(Word("yoru"), 0) }
        assertEquals("yoru", controllerModel().uiState.word?.word?.text)
        written.countDown()
        waitUntil(TIMEOUT_MS) { shown("夜に君は") }
        // A word of words no longer shown means nothing here.
        assertNull(controllerModel().uiState.word)
    }

    @Test
    fun koreanFoundInLatinLettersIsWrittenInHangulSignedIn() {
        val openAi = signedInWithChatGpt()
        wordsOf(ROMANIZED_KOREAN, "neon nae mameul molla\\ngeu ttae uri dasi", openAi = openAi)
        waitUntil(TIMEOUT_MS) { shown("넌 내 맘을 몰라") && shown("하늘 아래") }
        assertFalse(shown("neon nae mameul molla"))
        learnMenu()
        assertTrue(described(string(R.string.lyrics_from_romanized_korean)))
        // Korean has no kana to show it in.
        assertFalse(shown(string(R.string.lyrics_only_kana)))
        // Once written, they're kept so.
        composeRule.runOnIdle { controllerModel().keep() }
        waitUntil(TIMEOUT_MS) { File(app.cacheDir, "kept_words.json").let { it.exists() && "넌 내 맘을 몰라" in it.readText() } }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun onATvTheRemoteOnAWordOfALineWrittenAgainGoesToItsFirstToolAndStaysThereAsTheNewWordsCome() {
        val explain = hasText(string(R.string.lyrics_explain_line)) and hasClickAction()
        val save = hasText(string(R.string.lyrics_save_line)) and hasClickAction()
        aWordUnderTheRemoteWrittenAgain(
            Phone.TV,
            unread = {
                // Its old words gone and the new ones not read yet, the remote is in the sheet, on its first tool.
                composeRule.onNode(explain).assertIsFocused()
            },
            after = {
                // The new words came as links, and the remote didn't jump to one of them, and still moves in the sheet.
                composeRule.onNode(explain).assertIsFocused()
                composeRule.onNode(explain).performKeyInput { pressKey(Key.DirectionRight) }
                composeRule.waitForIdle()
                composeRule.onNode(save).assertIsFocused()
            }
        )
    }

    @Test
    fun onAPhoneAWordFocusedOfALineWrittenAgainSendsNothingToItsFirstTool() {
        val explain = hasText(string(R.string.lyrics_explain_line)) and hasClickAction()
        aWordUnderTheRemoteWrittenAgain(
            Phone.PIXEL,
            unread = { composeRule.onNode(explain).assertIsNotFocused() },
            after = { composeRule.onNode(explain).assertIsNotFocused() }
        )
    }

    /**
     * On [phone], signed in, a line found in Latin letters open in its sheet with the focus on one of its words, then
     * written again in Hangul by ChatGPT: [unread] looks once its old words are gone and before its new ones are read,
     * and [after] looks once the new words are links.
     */
    private fun aWordUnderTheRemoteWrittenAgain(phone: Phone, unread: () -> Unit, after: () -> Unit = {}) {
        // Out of touch mode, as a keyboard or a remote leaves it, so a word can take the focus.
        outOfTouchMode {
            MainActivity.phoneFactory = { phone }
            val openAi = signedInWithChatGpt()
            val answers = openAi.reply
            // ChatGPT writes it again only once the focus is on a word.
            val write = CountDownLatch(1)
            openAi.reply = { body ->
                if ("restore song lyrics written in Latin letters to Korean" in body.getString("instructions")) write.await(TIMEOUT_MS * 4, TimeUnit.MILLISECONDS)
                answers(body)
            }
            val inLine = androidx.compose.ui.test.hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
            fun words() = composeRule.onAllNodes(inLine, useUnmergedTree = true)
            try {
                wordsOf(ROMANIZED_KOREAN, "neon nae mameul molla\\ngeu ttae uri dasi", openAi = openAi)
                waitForText("neon nae mameul molla")
                composeRule.onAllNodes(hasText("neon nae mameul molla")).onFirst().performTouchInput { longClick() }
                waitUntil(TIMEOUT_MS) { words().fetchSemanticsNodes().isNotEmpty() }
                words().onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
                composeRule.waitForIdle()
                words().onFirst().assertIsFocused()
                // Frame by frame from here, to see the one between the old words and the new.
                composeRule.mainClock.autoAdvance = false
                write.countDown()
                waitUntil(TIMEOUT_MS * 4) { controllerModel().uiState.lyrics.startsWith("넌 내 맘을 몰라") }
                // The first frame that shows the line as written now has none of its words as links yet.
                val written = hasTestTag(STUDY_LINE_TAG) and hasText("넌 내 맘을 몰라")
                repeat(FRAMES_TO_SHOW) { if (composeRule.onAllNodes(written).fetchSemanticsNodes().isEmpty()) composeRule.mainClock.advanceTimeByFrame() }
                composeRule.onNode(written).assertExists()
                assertTrue(words().fetchSemanticsNodes().isEmpty())
                // What that frame started runs, but no frame shows the new words.
                shadowOf(Looper.getMainLooper()).idle()
                unread()
            } finally {
                write.countDown()
                composeRule.mainClock.autoAdvance = true
            }
            waitUntil(TIMEOUT_MS) { words().fetchSemanticsNodes().isNotEmpty() }
            composeRule.waitForIdle()
            after()
        }
    }

    @Test
    fun japaneseFoundInRomajiStaysSoSignedOut() {
        wordsOf(ROMAJI, "yoru ni kimi wa")
        waitUntil(TIMEOUT_MS) { shown("yoru ni kimi wa") && shown("ashita no uta") }
    }

    @Test
    fun japaneseFoundInRomajiStaysSoWhenChatGptCantWriteIt() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        openAi.reply = { body -> if ("restore song lyrics written in romaji" in body.getString("instructions")) 500 to "" else answers(body) }
        wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi)
        waitUntil(TIMEOUT_MS * 3) { openAi.asked.any { "restore song lyrics written in romaji" in it.getString("instructions") } }
        composeRule.waitForIdle()
        assertTrue(shown("yoru ni kimi wa") && shown("ashita no uta"))
        assertFalse(shown("夜に君は"))
    }

    @Test
    fun closingLyricsCancelsTheRequestToRestoreTheirOriginalScript() {
        val openAi = signedInWithChatGpt()
        val answers = openAi.reply
        val release = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val restoration = "restore song lyrics written in romaji"
        openAi.reply = { body ->
            if (restoration in body.getString("instructions")) {
                check(release.await(8, TimeUnit.SECONDS)) { "The test did not release the script restoration" }
            }
            answers(body)
        }
        MainActivity.httpClientFactory = {
            fake.client().newBuilder().eventListener(object : okhttp3.EventListener() {
                override fun canceled(call: okhttp3.Call) {
                    if (call.request().url.toString() == ChatGpt.RESPONSES_URL && restoration in FakeSpotify.bodyOf(call.request())) {
                        cancelled.countDown()
                    }
                }
            }).build()
        }
        try {
            wordsOf(ROMAJI, "yoru ni kimi wa", openAi = openAi)
            waitUntil(TIMEOUT_MS) { shown("yoru ni kimi wa") && openAi.askedFor(restoration) == 1 }
            closeWords()
            assertTrue("The script restoration was cancelled", cancelled.await(1, TimeUnit.SECONDS))
            assertNull(controllerModel().uiState.lyricsFor)
        } finally {
            release.countDown()
        }
    }

    /** How far what's drawn for [text] is from the screen's left edge, and from its right, which doesn't change along a row of the background. */
    private fun gaps(text: String): Pair<Int, Int> {
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val bounds = composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        var left = image.width
        var right = -1
        for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
            val background = image.getPixel(0, y)
            for (x in 1 until image.width) {
                val pixel = image.getPixel(x, y)
                if (listOf(16, 8, 0).sumOf { Math.abs(((pixel shr it) and 0xff) - ((background shr it) and 0xff)) } > 60) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
        }
        return left to (image.width - 1 - right)
    }

    private fun wordsAtStart(text: String) = gaps(text).let { (left, right) -> right > left * 2 }

    private fun wordsCentered(text: String) = gaps(text).let { (left, right) -> Math.abs(left - right) < 3 && left > 50 }

    private fun alignOption(label: Int) = composeRule.onNode(hasContentDescription(string(label)))

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onAPhoneTheWordsStartAtTheStartUntilCenteredFromTheMenuAndStayCentered() {
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertEquals(null, controllerModel().uiState.learning.centered)
        assertTrue(wordsAtStart("Sky full of stars"))
        sizesMenu()
        alignOption(R.string.lyrics_align_start).assertIsSelected()
        alignOption(R.string.lyrics_align_center).assertIsNotSelected()
        click(string(R.string.lyrics_align_center))
        assertTrue(wordsCentered("Sky full of stars"))
        alignOption(R.string.lyrics_align_center).assertIsSelected()
        assertTrue(prefs().getBoolean("words_centered", false))
        // Turned over, the words are still centered.
        controller = checkNotNull(controller) { "Expected controller to be non-null" }.recreate()
        composeRule.waitForIdle()
        assertTrue(wordsCentered("Sky full of stars"))
        sizesMenu()
        click(string(R.string.lyrics_align_start))
        assertTrue(wordsAtStart("Sky full of stars"))
        assertEquals(false, prefs().getBoolean("words_centered", true))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onATvTheWordsAreCenteredUntilPickedToStartAndStayAtTheStart() {
        MainActivity.phoneFactory = { Phone.TV }
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertTrue(wordsCentered("Sky full of stars"))
        // Nothing is kept until picked.
        assertFalse(prefs().contains("words_centered"))
        sizesMenu()
        alignOption(R.string.lyrics_align_center).assertIsSelected()
        // The remote can reach and press both, at a size it can hit.
        listOf(R.string.lyrics_align_start, R.string.lyrics_align_center).forEach {
            alignOption(it).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        click(string(R.string.lyrics_align_start))
        assertTrue(wordsAtStart("Sky full of stars"))
        controller = checkNotNull(controller) { "Expected controller to be non-null" }.recreate()
        composeRule.waitForIdle()
        assertTrue(wordsAtStart("Sky full of stars"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWordsAtTheStartLastTimeAreAtTheStartOnATv() {
        MainActivity.phoneFactory = { Phone.TV }
        prefs().edit().putBoolean("words_centered", false).commit()
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertTrue(wordsAtStart("Sky full of stars"))
        assertEquals(false, controllerModel().uiState.learning.centered)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWordsCenteredLastTimeAreCenteredOnAPhone() {
        prefs().edit().putBoolean("words_centered", true).commit()
        wordsOf("[00:00.00] Sky full of stars\\n[00:30.00] Eat", "Sky full of stars\\nEat")
        waitForText("Sky full of stars")
        assertTrue(wordsCentered("Sky full of stars"))
    }
}

private const val GOOGLE_TRANSLATE_HOST = "clients5.google.com"

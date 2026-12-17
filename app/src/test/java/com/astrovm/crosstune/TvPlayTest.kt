package com.astrovm.crosstune

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import android.view.View
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import android.view.WindowManager
import android.widget.ImageView
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.isNotFocusable
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWindowManagerImpl

/** Played on a TV, the song's app is covered by Crosstune rather than left: brought in front of it, YouTube stops. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
@OptIn(ExperimentalTestApi::class)
class TvPlayTest {

    @get:Rule
    val composeRule = createRemoteComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private var phone = Phone.TV

    // YouTube on a TV has no song to be asked for in the background, so it's opened on it.
    private val playback = FakePlayback().apply {
        access = true
        running = emptySet()
    }
    private val youTubeMusic = MusicService.YOUTUBE_MUSIC.packageName
    private val morpheMusic = "app.morphe.android.apps.youtube.music"
    private val link = "https://music.youtube.com/watch?v=sPmul8b17AU"
    private val lines = "[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"

    /** Put back after, so other tests still tell the phone as the app does. */
    private val realPhone = MainActivity.phoneFactory
    private val realTieBack = FloatingLyricsService.tieBack

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        // Answered at once on the thread that asks, and asked and matched in step with the screen, so the song and its
        // words are in before a test looks: no thread of their own that a busy machine can hold past a wait.
        MainActivity.httpClientFactory = { fake.inlineClient() }
        MainActivity.networkDispatcher = Dispatchers.Unconfined
        MainActivity.lyricsMatchingDispatcher = Dispatchers.Unconfined
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.phoneFactory = { phone }
        MainActivity.checksForUpdates = { false }
        MainActivity.shellFactory = { emptyList() }
        MainActivity.playbackFactory = { playback }
        prefs().edit().clear().putString("default_target", "YOUTUBE_MUSIC").commit()
        // A TV has YouTube's TV app, which plays YouTube Music's songs too.
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_TV, "YouTube"))
        ShadowSettings.setCanDrawOverlays(true)
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"$lines"}]"""
                else """{"title":"Demo","author_name":"Band"}"""
            )
        }
    }

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.networkDispatcher = Dispatchers.IO
        MainActivity.lyricsMatchingDispatcher = null
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.phoneFactory = realPhone
        MainActivity.checksForUpdates = ::looksForUpdates
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.hearingFactory = null
        FloatingLyricsService.host = null
        FloatingLyricsService.covering = false
        FloatingLyricsService.tieBack = realTieBack
        ShadowSettings.setCanDrawOverlays(false)
    }

    private fun model() = ViewModelProvider(checkNotNull(controller).get())[MainViewModel::class.java]

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    private val play get() = string(R.string.play_in_background, "YouTube Music")

    // Told of changes outside the screen, as a phone tells it each frame, so what watches them, like the cover, sees them.
    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntil(TIMEOUT_MS) { Snapshot.sendApplyNotifications(); shadowOf(android.os.Looper.getMainLooper()).idle(); condition() }

    /** What a Back does, which is at once: a bound short enough that a Back not taken fails the test, not hangs it. */
    private fun afterBack(condition: () -> Boolean) =
        composeRule.waitUntil(BACK_MS) { Snapshot.sendApplyNotifications(); shadowOf(android.os.Looper.getMainLooper()).idle(); condition() }

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()

    // The now-playing bar has a pause button too, so the player is told by its cover.
    private fun onPlayer() = composeRule.onAllNodes(hasTestTag(PLAYER_COVER_TAG)).fetchSemanticsNodes().isNotEmpty()

    private fun click(text: String) {
        // Pressed as the remote does, which reaches what's below the TV's edge too, scrolling to it.
        composeRule.onAllNodes(hasText(text) or hasContentDescription(text))[0].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    /** The song's card, shown as a link shared to Crosstune is. */
    private fun launch(action: String = play) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_SONG, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        composeRule.waitForIdle()
        waitUntil { composeRule.onAllNodes((hasContentDescription(action) or hasText(action)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    /** YouTube plays the song, on long enough to be taken for it, see [SONG_HELD_MS]. */
    private fun playing() {
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube", canSeek = true, appPackage = MusicService.YOUTUBE_TV)
        playsOn()
    }

    /** Lets an app's song play on long enough to be taken for it, see [SONG_HELD_MS]. */
    private fun playsOn() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(SONG_HELD_MS))

    private class Listening : SongHearing {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()

        override suspend fun listen(): Heard {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
    }

    /** What watched what plays once Crosstune was behind YouTube, before its cover came up. */
    private var watchersBehindTheCover = 0

    /** Play pressed: YouTube opens on the song, Crosstune goes behind it, and the cover Crosstune started goes over it. */
    private fun playCovered(canDraw: Boolean = true, action: String = play): ServiceController<FloatingLyricsService> {
        click(action)
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val started = shadowOf(app).nextStartedService
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(started.component) { "Expected started.component to be non-null" }.className)
        assertTrue(started.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        watchersBehindTheCover = playback.nowPlayingWatchers
        ShadowSettings.setCanDrawOverlays(canDraw)
        return Robolectric.buildService(FloatingLyricsService::class.java, started).create().startSettled().also { composeRule.waitForIdle() }
    }

    private fun overlays(service: FloatingLyricsService): List<View> =
        Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java)).views
            .filter { (it.layoutParams as WindowManager.LayoutParams).type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY }

    private fun params(service: FloatingLyricsService) = overlays(service).single().layoutParams as WindowManager.LayoutParams

    private fun pressBack(service: FloatingLyricsService) {
        val view = overlays(service).single()
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        composeRule.waitForIdle()
    }

    /** Back pressed until Crosstune is left, through the words, the player and the main screen, as it closes the cover. */
    private fun backOut(service: ServiceController<FloatingLyricsService>) {
        repeat(4) { if (!shadowOf(service.get()).isStoppedBySelf) pressBack(service.get()) }
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun onATvPlayCoversYouTubeWithTheSongsWordsRatherThanComeInFrontOfIt() {
        launch()
        val floating = playCovered()
        assertEquals(youTubeMusic to link, playback.opened.single())
        // The whole screen, taking the remote's keys.
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).height)
        assertEquals(0, params(floating.get()).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        // Nothing of YouTube's video shows through it, as it would through the visuals on a TV.
        assertEquals(PixelFormat.OPAQUE, params(floating.get()).format)
        // The keyboard is left to the screen, as in the app's own window, rather than counted twice (Issue #1530):
        // left to choose, Android slides a window up for it unless something in it is said to scroll.
        assertTrue(overlays(floating.get()).single().isScrollContainer)

        // Once it plays there, its words show over it, and Crosstune stays behind.
        playing()
        waitUntil { shown("Demo one") }
        assertEquals(0, playback.cameBack)

        // Back goes back in Crosstune, from the words to the player and on to the main screen, still over YouTube.
        pressBack(floating.get())
        afterBack { composeRule.onAllNodes(hasTestTag(PLAYER_COVER_TAG)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onPlayer())
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        pressBack(floating.get())
        afterBack { !onPlayer() }
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        // From there, Back leaves Crosstune, to YouTube, which plays on.
        pressBack(floating.get())
        afterBack { shadowOf(floating.get()).isStoppedBySelf }
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        assertFalse(shown("Demo one"))
    }

    @Test
    fun homeOrTheAppsUsedLatelyTakeTheCoverAwayWithTheAppItCovers() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        fun closes(reason: String) {
            app.sendBroadcast(Intent(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS).putExtra(FloatingLyricsService.CLOSE_REASON, reason))
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        // Android closes what shows over apps for more than leaving the app, e.g. the power menu: the cover stays then.
        closes("globalactions")
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        assertTrue(model().uiState.coveringApp)
        // Home leaves the app for the launcher, and the cover goes with the app, as Back from the main screen would.
        closes("homekey")
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        assertFalse(model().uiState.coveringApp)
    }

    @Test
    fun theAppsUsedLatelyTakeTheCoverAwayToo() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        fun listening() = shadowOf(app).registeredReceivers.any { it.intentFilter.hasAction(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS) }
        assertTrue(listening())
        app.sendBroadcast(Intent(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS).putExtra(FloatingLyricsService.CLOSE_REASON, "recentapps"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        assertFalse(model().uiState.coveringApp)
        // Gone, the cover stops listening for where the user went.
        floating.destroy()
        assertFalse(listening())
    }

    /** What Compose in the cover asks of its Back owner, as it does of an activity, lives as long as the cover does, and no longer. */
    @Test
    fun theCoversBackOwnerIsInSightForAsLongAsTheCoverIsAndGoneWithIt() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        val view = overlays(floating.get()).single()
        val owner = requireNotNull(view.findViewTreeOnBackPressedDispatcherOwner())
        assertEquals(Lifecycle.State.RESUMED, owner.lifecycle.currentState)
        floating.destroy()
        assertEquals(Lifecycle.State.DESTROYED, owner.lifecycle.currentState)
        assertEquals(emptyList<View>(), overlays(floating.get()))
    }

    @Test
    fun backThatTheKeyboardTookLeavesTheCoverAsItIs() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        val view = overlays(floating.get()).single()
        // The keyboard took the press to hide, and only its end comes here, as measured on a Samsung.
        assertTrue(view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)))
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        // A whole press with its end marked canceled was pulled back, or given to the window's callback first, which is
        // how Android 16 marks every Back's end that comes on to a window like this one (Issue #1297).
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue(view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)))
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        // A whole press let go goes back, to the player.
        pressBack(floating.get())
        afterBack { onPlayer() }
        // And that press is spent: an end alone after it goes nowhere.
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        composeRule.waitForIdle()
        assertTrue(onPlayer())
        // Nor does a press that began here and ended in another window count for an end that comes later.
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        view.isPressed = true
        view.dispatchWindowFocusChanged(false)
        // The view still does what any view does when its window loses focus, such as letting go of a touch.
        assertFalse(view.isPressed)
        view.dispatchWindowFocusChanged(true)
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        composeRule.waitForIdle()
        assertTrue(onPlayer())
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    /** Android's side of the cover's window's Back, from Android 13 on, where it's told of a Back gesture as it goes. */
    private class BackWindow : OnBackInvokedDispatcher {
        private val callbacks = mutableListOf<Pair<Int, OnBackInvokedCallback>>()

        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
            callbacks += priority to callback
        }

        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
            callbacks.removeAll { it.second === callback }
        }

        /** What Android tells of a Back: the last of the highest priority, which from Android 14 on follows the gesture. */
        private val top get() = callbacks.sortedBy { it.first }.last().second

        /** What another window's part, like the keyboard's, adds after the cover's, at the cover's priority. */
        fun add(callback: OnBackInvokedCallback) = registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)

        /** A Back gesture from the screen's edge, half way across, then [letGo], or pulled back. */
        fun gesture(letGo: Boolean) {
            val callback = top
            if (callback is OnBackAnimationCallback) {
                callback.onBackStarted(BackEvent(0f, EDGE_Y, 0f, BackEvent.EDGE_LEFT))
                callback.onBackProgressed(BackEvent(HALF_X, EDGE_Y, 0.5f, BackEvent.EDGE_LEFT))
                if (letGo) callback.onBackInvoked() else callback.onBackCancelled()
            } else if (letGo) {
                callback.onBackInvoked()
            }
        }

        private companion object {
            const val EDGE_Y = 500f
            const val HALF_X = 300f
        }
    }

    /** The cover's window tied to [BackWindow] for its Back, as Android 16 ties it, for Crosstune aims at 36 and up. */
    private fun backWindow() = BackWindow().also { window -> FloatingLyricsService.tieBack = { _, back -> back.setOnBackInvokedDispatcher(window) } }

    /** Issue #1297: a Back gesture started and pulled back leaves the cover as it was; let go, it goes back once. */
    @Test
    fun aBackGesturePulledBackLeavesTheCoverWhereItWas() {
        val window = backWindow()
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        window.gesture(letGo = false)
        composeRule.waitForIdle()
        assertTrue(shown("Demo one"))
        assertFalse(onPlayer())
        // Let go, it goes back, from the words to the player.
        window.gesture(letGo = true)
        waitUntil { onPlayer() }
        // Android 16 sends the key on after the callback took it, its end marked canceled, which goes back no further.
        val view = overlays(floating.get()).single()
        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue(view.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)))
        composeRule.waitForIdle()
        assertTrue(onPlayer())
        // From the main screen, a gesture pulled back keeps the cover, and one let go closes it, leaving YouTube.
        window.gesture(letGo = true)
        waitUntil { !onPlayer() }
        window.gesture(letGo = false)
        composeRule.waitForIdle()
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        window.gesture(letGo = true)
        waitUntil { shadowOf(floating.get()).isStoppedBySelf }
    }

    /** What Android 16 does with a Back while the keyboard is up: the last callback of the same priority takes it, the keyboard's. */
    @Test
    fun aBackGestureTheKeyboardTakesHidesOnlyTheKeyboardAndTheCoverStaysWhereItIs() {
        val window = backWindow()
        launch()
        playCovered()
        playing()
        waitUntil { shown("Demo one") }
        var hid = 0
        val keyboard = OnBackInvokedCallback { hid++ }
        window.add(keyboard)
        window.gesture(letGo = true)
        composeRule.waitForIdle()
        assertEquals(1, hid)
        assertTrue(shown("Demo one"))
        assertFalse(onPlayer())
        // The keyboard hidden, its callback is gone, and the next Back is the cover's: back to the player.
        window.unregisterOnBackInvokedCallback(keyboard)
        window.gesture(letGo = true)
        afterBack { onPlayer() }
        assertEquals(1, hid)
    }

    @Test
    fun onATvBackFromTheWordsLandsOnPauseAndFromThePlayerOnPlay() {
        launch()
        val floating = playCovered()
        // The remote's, as a TV is: Robolectric starts as a touch screen, where nothing takes focus.
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { shown("Demo one") }
        // Back from the words, the remote is on the player's main button, rather than nowhere.
        pressBack(floating.get())
        afterBack { onPlayer() }
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_pause)) and hasClickAction()).assertIsFocused()
        // Back from the player, it's on the card's Play, the way the user came.
        pressBack(floating.get())
        afterBack { !onPlayer() }
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(play) and hasClickAction()).assertIsFocused()
        // The remote's other keys are the cover's, and one it has no use for, as play, goes on to Android, for the app playing.
        val cover = overlays(floating.get()).single()
        assertTrue(cover.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertFalse(cover.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
    }

    // The words' screen, told by their song at the top, as the player shows their lines too.
    private fun onWords() = composeRule.onAllNodes(hasTestTag(LYRICS_SONG_TAG)).fetchSemanticsNodes().isNotEmpty()

    /** Select on the song at the top of the words, which goes down to its player. */
    private fun selectTheWordsSong() {
        val song = composeRule.onNodeWithTag(LYRICS_SONG_TAG)
        song.requestFocus()
        song.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { onPlayer() }
        composeRule.waitForIdle()
    }

    @Test
    fun onATvTheWordsSongOpensItsPlayerOnPlayAndBackGoesBackUpToTheWordsOnTheSong() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        // Opened from the card, with no player under them: the song at their top opens one (Issue #1523).
        val words = composeRule.onNode(hasText(string(R.string.lyrics_button)) and hasClickAction())
        words.requestFocus()
        words.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { onWords() && shown("Demo two") }
        selectTheWordsSong()
        // The remote is on the player's main button, rather than nowhere.
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_play)) and hasClickAction()).assertIsFocused()
        // Back goes back to the words it came from, on the song that opened it.
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        afterBack { onWords() && !onPlayer() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).assertIsFocused()
        // From there Back goes down through the layers as ever, to the player under the words and on to the card, rather than round again.
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        afterBack { onPlayer() && !onWords() }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        afterBack { !onPlayer() && !onWords() }
        composeRule.waitForIdle()
        assertTrue(shown(string(R.string.lyrics_button)))
    }

    @Test
    fun selectingTheSongResetsTheRemoteEvenIfItLeftThePlayerOnTheLyricsPreview() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val words = composeRule.onNode(hasText(string(R.string.lyrics_button)) and hasClickAction())
        words.requestFocus()
        words.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { onWords() && shown("Demo two") }
        selectTheWordsSong()
        // Leave the remote on the line in the player, where Back would normally return it.
        val preview = composeRule.onNode(hasContentDescription(string(R.string.lyrics_button)) and hasClickAction())
        preview.requestFocus()
        preview.assertIsFocused()
        preview.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { onWords() && !onPlayer() }
        selectTheWordsSong()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_play)) and hasClickAction()).assertIsFocused()
    }

    @Test
    fun onATvTheSongOverTheWordsOfWhatPlaysGoesDownToItsPlayerOnPauseAndBackComesBackUp() {
        launch()
        val floating = playCovered()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { onWords() && shown("Demo one") }
        // Played, the player is under the words already: the song goes down to it, as Back would, on its main button.
        selectTheWordsSong()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_pause)) and hasClickAction()).assertIsFocused()
        // Went down to by the song, Back from it goes back up to the words, on the song.
        pressBack(floating.get())
        afterBack { onWords() && !onPlayer() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).assertIsFocused()
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        // Then down as ever: the player, the card, and out to YouTube.
        pressBack(floating.get())
        afterBack { onPlayer() }
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_pause)) and hasClickAction()).assertIsFocused()
        pressBack(floating.get())
        afterBack { !onPlayer() }
        pressBack(floating.get())
        afterBack { shadowOf(floating.get()).isStoppedBySelf }
    }

    @Test
    fun onATvBackFromTheWordsPlayerGoesToTheCardOnceTheNextVideoNamesNoSong() {
        launch()
        val floating = playCovered()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { onWords() && shown("Demo one") }
        selectTheWordsSong()
        val video = "Making the video"
        playback.unnamed.value = Unnamed(MusicService.YOUTUBE_TV, "YouTube", video, said = false)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.NAMELESS_NEXT_MS))
        waitUntil { onPlayer() && shown(video) }
        // The player no longer has a song whose words can open.
        pressBack(floating.get())
        afterBack { !onPlayer() && !onWords() }
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        pressBack(floating.get())
        afterBack { shadowOf(floating.get()).isStoppedBySelf }
    }

    @Test
    fun onAPhoneATapOnTheWordsSongGoesDownToItsPlayerAndBackOnToTheCard() {
        phone = Phone.PIXEL
        launch(action = string(R.string.lyrics_button))
        click(string(R.string.lyrics_button))
        waitUntil { onWords() && shown("Demo two") }
        composeRule.onNodeWithTag(LYRICS_SONG_TAG).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { onPlayer() }
        // A phone's Back from the player goes down to the card, as it always has: the words are a swipe up away.
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        afterBack { !onPlayer() && !onWords() }
    }

    @Test
    fun onATvSelectOnTheAppTheWordsFollowPausesThatAppAndItsBadgeSaysPlay() {
        launch()
        playCovered()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { onWords() && shown("Demo one") }
        val before = playback.plays.size
        // The app does what it's asked, so its badge follows.
        playback.obeys = true
        playback.clock = SystemClock::elapsedRealtime
        // Issue #1522: the app the words follow, which says so, and plays or pauses it.
        val following = composeRule.onNode(hasContentDescription(string(R.string.lyrics_following_app, "YouTube")) and hasClickAction())
        following.requestFocus()
        following.performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        assertEquals(listOf(false), playback.plays.drop(before))
        // Told to the app it names, not whichever app has the song.
        assertEquals(listOf<String?>(MusicService.YOUTUBE_TV), playback.playedApps.drop(before))
        // Its badge says what Select does next.
        waitUntil { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_play)) and hasAnyAncestor(hasContentDescription(string(R.string.lyrics_following_app, "YouTube"))), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        following.assertIsFocused()
    }

    @Test
    fun onATvTheWordsGoToThePlayerOnceTheAppGoesOnToWhatNamesNoSongAndTheRemoteLandsOnPause() {
        launch()
        playCovered()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { shown("Demo one") }
        // YouTube goes on to a video by its title alone, with no artist, which names no song (Issue #1353).
        val video = "Tum Hi Ho (Aashiqui 2) Full HD Video Song | Arijit Singh | AdityaRoy Kapur,Shraddha Kapoor RE-UPLOAD"
        playback.unnamed.value = Unnamed(MusicService.YOUTUBE_TV, "YouTube", video, said = false)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.NAMELESS_NEXT_MS))
        waitUntil { onPlayer() && !shown("Demo one") }
        assertTrue(shown(video))
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_pause)) and hasClickAction()).assertIsFocused()
    }

    @Test
    fun onATvBackFromTheStepsPlayShowsFirstLandsOnPlay() {
        ShadowSettings.setCanDrawOverlays(false)
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val playOnCard = composeRule.onNode(hasContentDescription(play) and hasClickAction())
        playOnCard.requestFocus()
        playOnCard.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { composeRule.onAllNodes(hasContentDescription(play)).fetchSemanticsNodes().isEmpty() }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { composeRule.onAllNodes(hasContentDescription(play)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
        playOnCard.assertIsFocused()
    }

    @Test
    fun onATvBackLandsOnPlayWhenTheRemoteWasLastOnAButtonThatOpensNoScreen() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val playOnCard = composeRule.onNode(hasContentDescription(play) and hasClickAction())
        // Past settings, then on the link field, which opens no screen: settings is no longer where it was.
        composeRule.onNode(hasContentDescription(string(R.string.settings_button))).requestFocus()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)).requestFocus()
        composeRule.runOnIdle { model().openFixes() }
        waitUntil { !shown(play) }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { shown(play) }
        composeRule.waitForIdle()
        playOnCard.assertIsFocused()
    }

    @Test
    fun onATvBackLeavesTheRemoteInADialogThatShowsAgain() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val settings = composeRule.onNode(hasContentDescription(string(R.string.settings_button)))
        settings.requestFocus()
        settings.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { !shown(play) }
        // Songs looked up by name while away: their sheet shows on the main screen come back to, and keeps the remote.
        composeRule.runOnIdle { model().searchSongs("moon") }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { shown(string(R.string.song_search_title)) }
        composeRule.waitForIdle()
        assertTrue(inDialog())
        settings.assertIsNotFocused()
    }

    @Test
    fun onATvTheWordsClosedUnderTheirSheetGiveTheRemoteBackToTheButtonThatOpenedThem() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val words = composeRule.onNode(hasText(string(R.string.lyrics_button)) and hasClickAction())
        words.requestFocus()
        words.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { shown("Demo two") }
        // Their sheet about the song is up as something else closes them, as a link that comes in does.
        click(string(R.string.lyrics_about_song))
        waitUntil { inDialog() }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { !shown("Demo two") }
        composeRule.waitForIdle()
        words.assertIsFocused()
    }

    @Test
    fun onATvADialogUpOnTheScreenComeBackGivesTheRemoteBackWhereItWasOnceItsPutAway() {
        launch()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val words = composeRule.onNode(hasText(string(R.string.lyrics_button)) and hasClickAction())
        words.requestFocus()
        words.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { shown("Demo two") }
        // The apps to open it in, asked for meanwhile: they show over the card come back to, and keep the remote.
        composeRule.runOnIdle { model().playerOpenWith() }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { !shown("Demo two") && shown(string(R.string.picker_title)) }
        composeRule.waitForIdle()
        assertTrue(inDialog())
        // Put away, with nothing of its own to give the remote to, it goes back to what opened the words.
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { !shown(string(R.string.picker_title)) }
        composeRule.waitForIdle()
        words.assertIsFocused()
        // Given back once, it's done: moved on, the next dialog put away doesn't take the remote back to the words.
        val settings = composeRule.onNode(hasContentDescription(string(R.string.settings_button)))
        settings.requestFocus()
        composeRule.runOnIdle { model().playerOpenWith() }
        waitUntil { shown(string(R.string.picker_title)) }
        composeRule.waitForIdle()
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { !shown(string(R.string.picker_title)) }
        composeRule.waitForIdle()
        words.assertIsNotFocused()
    }

    @Test
    fun onAPhoneBackFromTheWordsPutsNothingBackInFocus() {
        phone = Phone.PIXEL
        launch(action = string(R.string.lyrics_button))
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        val words = composeRule.onNode(hasText(string(R.string.lyrics_button)) and hasClickAction())
        words.requestFocus()
        words.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { shown("Demo two") }
        checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed()
        waitUntil { !shown("Demo two") }
        composeRule.waitForIdle()
        // A phone is touched: what it was on is no place to be put back.
        words.assertIsNotFocused()
    }

    @Test
    fun onATvBackFromPracticeOverTheWordsLeavesTheRemoteOnThem() {
        prefs().edit().putString("saved_lines", """[{"text":"Demo one","translation":"Demo uno","title":"Demo","artist":"Band","interval":3,"due":1}]""").commit()
        launch()
        val floating = playCovered()
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { shown("Demo two") }
        // The cover puts the remote on the first tool once the bar is measured.
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_learn))).assertIsFocused()
        click(string(R.string.lyrics_study))
        click(string(R.string.practice_song))
        waitUntil { !shown("Demo two") }
        pressBack(floating.get())
        afterBack { shown("Demo two") }
        composeRule.waitForIdle()
        // Practice is drawn in the words' place, the same screen, so nothing closes: the remote goes back to Study, which
        // opened it, not the bar's first button (Issue #1137).
        assertEquals(1, composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes().size)
        composeRule.onNode(hasContentDescription(string(R.string.lyrics_study))).assertIsFocused()
    }

    @Test
    fun chooseAppListsYouTubesTvAppOnceAsTheOnlyYouTubeThere() {
        launch()
        // YouTube's own app isn't on a TV, so YouTube there is its TV app, one row, not that and the app it stands in for.
        click(string(R.string.choose_app_button))
        assertEquals(1, composeRule.onAllNodes(hasText(string(R.string.target_youtube))).fetchSemanticsNodes().size)
        composeRule.onAllNodes(hasText(string(R.string.target_youtube)))[0].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        // Picked, the menu closes: YouTube is no row now, only what the button's app end is called.
        assertEquals(0, composeRule.onAllNodes(hasText(string(R.string.target_youtube))).fetchSemanticsNodes().size)
        // Picked, the song opens in that TV app.
        composeRule.onNodeWithTag(DEFAULT_MENU_TAG).assert(hasContentDescription(string(R.string.target_youtube)))
    }

    @Test
    fun backOnTheCoversMainScreenTheBarShowsWhatYouTubePlaysAndOpensItsPlayer() {
        launch()
        val floating = playCovered()
        // YouTube starts once it's covered, with Crosstune itself out of sight behind it (Issue #1105).
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, app = MusicService.YOUTUBE_TV)
        playing()
        waitUntil { shown("Demo one") }
        // The bar has a pause button too, so the player is told by its cover.
        fun onPlayer() = composeRule.onAllNodes(hasTestTag(PLAYER_COVER_TAG)).fetchSemanticsNodes().isNotEmpty()
        pressBack(floating.get())
        afterBack { onPlayer() }
        pressBack(floating.get())
        afterBack { !onPlayer() }
        waitUntil { composeRule.onAllNodes(hasTestTag(NOW_PLAYING_TAG)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(shown("Demo"))
        // Selected with the remote, it opens the player again, still over YouTube.
        composeRule.onNode(hasTestTag(NOW_PLAYING_TAG)).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { onPlayer() }
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        assertTrue(playback.nowPlayingWatchers > 0)
        // Back to the main screen and out to YouTube: with nothing of Crosstune left on the TV, it stops watching.
        pressBack(floating.get())
        afterBack { !onPlayer() }
        pressBack(floating.get())
        afterBack { shadowOf(floating.get()).isStoppedBySelf }
        waitUntil { playback.nowPlayingWatchers == 0 }
        // Android hasn't destroyed the service yet. The activity must not stop it a second time.
        assertTrue(FloatingLyricsService.covering)
        assertNull(shadowOf(app).nextStoppedService)
    }

    @Test
    fun onATvBackFromThePlayerTheBarOpenedLandsOnTheBar() {
        launch()
        val floating = playCovered()
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, app = MusicService.YOUTUBE_TV)
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        playing()
        waitUntil { shown("Demo one") }
        pressBack(floating.get())
        afterBack { onPlayer() }
        pressBack(floating.get())
        afterBack { !onPlayer() && composeRule.onAllNodes(hasTestTag(NOW_PLAYING_TAG)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitForIdle()
        // Back from the player the card's Play opened, the remote is on Play, with the bar under it.
        composeRule.onNode(hasContentDescription(play) and hasClickAction()).assertIsFocused()
        // Opened from the bar, back from the player it's on the bar.
        val bar = composeRule.onNode(hasTestTag(NOW_PLAYING_TAG))
        bar.requestFocus()
        bar.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { onPlayer() }
        pressBack(floating.get())
        afterBack { !onPlayer() }
        composeRule.waitForIdle()
        bar.assertIsFocused()
    }

    @Test
    fun backBeforeTheWordsOpenGoesBackInCrosstuneToo() {
        launch()
        val floating = playCovered()
        // Not playing yet, Back goes back from the player to the main screen, and from there to YouTube.
        pressBack(floating.get())
        afterBack { !onPlayer() }
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        pressBack(floating.get())
        afterBack { shadowOf(floating.get()).isStoppedBySelf }
    }

    @Test
    fun onATvWithoutShowingOverOtherAppsPlayShowsHowFirst() {
        ShadowSettings.setCanDrawOverlays(false)
        launch()
        click(play)
        assertTrue(shown(string(R.string.floating_permission_title)))
        assertTrue(playback.opened.isEmpty())
    }

    @Test
    fun anAppThatCantBeOpenedIsntCovered() {
        playback.opens = false
        launch()
        click(play)
        // Opened as Open does, with nothing over it.
        waitUntil { shadowOf(app).peekNextStartedActivity() != null }
        assertEquals(link, shadowOf(app).nextStartedActivity.dataString)
        assertNull(shadowOf(app).peekNextStartedService())
    }

    @Test
    fun anAppThatCantBeOpenedLeavesNothingCoveringSoPlayCoversOnceItCan() {
        playback.opens = false
        launch()
        click(play)
        waitUntil { shadowOf(app).peekNextStartedActivity() != null }
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(shadowOf(app).peekNextStartedService())

        // Nothing is left thinking it's covering, which would let the next cover go unnoticed.
        playback.opens = true
        waitUntil { composeRule.onAllNodes(hasContentDescription(play) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        playCovered()
        assertEquals(youTubeMusic to link, playback.opened.single())
    }

    @Test
    fun anAppThatNeverPlaysComesOutFromUnderTheCoverToSayWhy() {
        val listening = Listening()
        MainActivity.hearingFactory = { listening }
        launch()
        model().listenAlong()
        waitUntil { listening.started.isCompleted }
        playCovered()
        assertFalse(listening.stopped.isCompleted)
        // Signed out, it shows that instead of playing: Crosstune lets go of it, behind it as it is.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(START_SONG_MS + 1_000))
        composeRule.waitForIdle()
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStoppedService.component) { "Expected a stopped service" }.className)
        assertFalse(model().uiState.coveringApp)
        assertNull(model().uiState.player)
        assertTrue(listening.stopped.isCompleted)
        // It's paused out of sight, not turned off for when Crosstune comes back.
        assertTrue(model().uiState.listeningAlong)
    }

    @Test
    fun wordsFloatingWhenACoverIsAskedForStayOnceTheAppPlaysNothing() {
        launch()
        click(play)
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val cover = shadowOf(app).nextStartedService
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        ShadowSettings.setCanDrawOverlays(true)
        // The words float already, so the service keeps them rather than cover the app.
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, Intent(app, FloatingLyricsService::class.java)).create().startSettled()
        floating.get().onStartCommand(cover, 0, 2)
        composeRule.waitForIdle()
        assertFalse(FloatingLyricsService.covering)
        // The app plays nothing, and Crosstune lets go of it, but the words it never covered stay.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(START_SONG_MS + 1_000))
        composeRule.waitForIdle()
        assertFalse(model().uiState.coveringApp)
        assertNull(shadowOf(app).nextStoppedService)
        assertTrue(overlays(floating.get()).isNotEmpty())
    }

    @Test
    fun aToolPickedBehindMoreLeavesTheRemoteOnMore() {
        launch()
        val more = composeRule.onNode(hasContentDescription(string(R.string.more_button)))
        more.requestFocus()
        more.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        // Back puts the popup menu away before picking from it.
        val menuWindow = (composeRule.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        composeRule.runOnUiThread {
            menuWindow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            menuWindow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodes(hasText(string(R.string.copy_link_button))).fetchSemanticsNodes().size)
        more.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText(string(R.string.copy_link_button))).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        // The menu is gone, and the remote is where it was, not lost.
        assertEquals(0, composeRule.onAllNodes(hasText(string(R.string.copy_link_button))).fetchSemanticsNodes().size)
        more.assertIsFocused()
    }

    @Test
    fun theAppAtPlaysEndIsOneStepFromPlayAndBack() {
        launch()
        val button = composeRule.onAllNodes(hasContentDescription(play))[0]
        val chip = composeRule.onNode(hasTestTag(DEFAULT_MENU_TAG))
        chip.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val menuWindow = (composeRule.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        composeRule.runOnUiThread {
            menuWindow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            menuWindow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodes(isPopup()).fetchSemanticsNodes().size)
        button.requestFocus()
        button.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        chip.assertIsFocused()
        chip.performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        button.assertIsFocused()
        // Down from either end are the tools under the button.
        chip.requestFocus()
        chip.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        chip.assertIsNotFocused()
        button.assertIsNotFocused()
        assertTrue(composeRule.onNodeWithTag(CARD_TOOLS_TAG).fetchSemanticsNode().children.any { it.config.getOrNull(SemanticsProperties.Focused) == true })
    }

    @Test
    fun aCoverLetGoOfBeforeItCameUpNeverComesUp() {
        val listening = Listening()
        MainActivity.hearingFactory = { listening }
        launch()
        model().listenAlong()
        waitUntil { listening.started.isCompleted }
        click(play)
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val cover = shadowOf(app).nextStartedService
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        ShadowSettings.setCanDrawOverlays(true)
        // The app couldn't be brought in front after all, faster than Android started the cover.
        model().uncover()
        Snapshot.sendApplyNotifications()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(listening.stopped.isCompleted)
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, cover).create().startCommand(0, 1)
        composeRule.settle(checkNotNull(controller).get())
        assertTrue(listening.stopped.isCompleted)
        assertFalse(FloatingLyricsService.covering)
        assertTrue(overlays(floating.get()).isEmpty())
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)
    }

    @Test
    fun playThatCantOpenYouTubeAgainCoversNothing() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        backOut(floating)
        playback.playing.value = null
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        // Nothing opened, so there's nothing to cover, and nothing in the app goes on thinking there is.
        playback.opens = false
        waitUntil { composeRule.onAllNodes(hasContentDescription(play) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        click(play)
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(shadowOf(app).peekNextStartedService())
    }

    @Test
    fun playAgainAfterTheCoverWasClosedCoversYouTubeAgain() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        backOut(floating)
        // Back in Crosstune, YouTube lets go of the song, and Play opens it on the song again, covered again.
        playback.playing.value = null
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        waitUntil { composeRule.onAllNodes(hasContentDescription(play) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        playCovered()
        assertEquals(2, playback.opened.size)
    }

    @Test
    fun playAgainAfterAnAppWasOpenedFromTheCoverCoversYouTubeAgain() {
        launch()
        playCovered()
        playing()
        waitUntil { shown("Demo one") }
        checkNotNull(controller) { "Expected controller to be non-null" }.get().startActivity(Intent(Settings.ACTION_SETTINGS))
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStoppedService.component) { "Expected shadowOf(app).nextStoppedService.component to be non-null" }.className)
        // Robolectric doesn't stop the activity as Android would, so only the cover being closed lets it cover again.
        playback.playing.value = null
        composeRule.waitForIdle()
        click(string(R.string.lyrics_play))
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        assertTrue(shadowOf(app).nextStartedService.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
        assertEquals(2, playback.opened.size)
    }

    @Test
    fun theCoverClosedBeforeYouTubePlaysLeavesYouTubeInFrontLikeOnAPhone() {
        launch()
        val floating = playCovered()
        backOut(floating)
        assertEquals(0, playback.cameBack)
        // Backed out through the player, which closes it, Crosstune was left: it doesn't come in front once YouTube plays.
        playing()
        composeRule.waitForIdle()
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun withTheWordsAlreadyOpenTheCoverShowsThemAndCrosstuneStaysBehind() {
        launch()
        click(string(R.string.lyrics_button))
        waitUntil { shown("Demo one") }
        playCovered()
        playing()
        waitUntil { shown("Demo one") }
        // Given time to have come back, which it doesn't.
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, playback.cameBack)
    }

    @Test
    fun onATvWithoutShowingOverOtherAppsOneTapAllowsItAndPlayGoesOn() {
        ShadowSettings.setCanDrawOverlays(false)
        val shell = FakeShell { command ->
            if ("SYSTEM_ALERT_WINDOW" in command) ShadowSettings.setCanDrawOverlays(true)
            true
        }
        MainActivity.shellFactory = { listOf(shell) }
        launch()
        click(play)
        waitUntil { playback.opened.isNotEmpty() }
        assertEquals(youTubeMusic to link, playback.opened.single())
        assertTrue(shell.ran.any { "SYSTEM_ALERT_WINDOW" in it })
        // Allowed once, not over and over.
        assertEquals(1, shell.ran.count { "SYSTEM_ALERT_WINDOW" in it })
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        assertTrue(shadowOf(app).nextStartedService.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
    }

    @Test
    fun floatedFromTheCoverTheWordsFloatOverYouTube() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        floating.startSettled(Intent(app, FloatingLyricsService::class.java), 2)
        composeRule.waitForIdle()
        // A window of their own, which lets the remote's keys go on to YouTube.
        assertTrue(params(floating.get()).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        // The cover gone, closing the words closes nothing else.
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    @Test
    fun bringingCrosstuneForwardEndsItsCoverOfTheMusicApp() {
        launch()
        val cover = playCovered()
        try {
            assertTrue(model().uiState.coveringApp)
            checkNotNull(controller).restart().resume()

            assertFalse(model().uiState.coveringApp)
            assertNull(FloatingLyricsService.host)
        } finally {
            cover.destroy()
        }
    }

    @Test
    fun theFloatButtonLeavesOnlyTheLyricsOverTheMusicApp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launch()
        val cover = playCovered()
        try {
            playing()
            waitUntil { shown("Demo one") }
            assertTrue(model().uiState.coveringApp)

            click(string(R.string.floating_float))

            assertFalse(model().uiState.coveringApp)
            val started = checkNotNull(shadowOf(app).nextStartedService)
            assertFalse(started.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
            cover.startSettled(started, 2)
            composeRule.waitForIdle()
            assertTrue(params(cover.get()).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        } finally {
            cover.destroy()
        }
    }

    @Test
    fun anAppOpenedFromTheCoverShowsWithNothingOverIt() {
        launch()
        playCovered()
        checkNotNull(controller) { "Expected controller to be non-null" }.get().startActivity(Intent(Settings.ACTION_SETTINGS))
        assertEquals(FloatingLyricsService::class.java.name, checkNotNull(shadowOf(app).nextStoppedService.component) { "Expected shadowOf(app).nextStoppedService.component to be non-null" }.className)
        assertNull(FloatingLyricsService.host)
    }

    @Test
    fun openingAnotherAppLetsGoOfACoverThatHasntComeUpYet() {
        launch()
        click(play)
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val cover = shadowOf(app).nextStartedService
        assertTrue(model().uiState.coveringApp)
        assertFalse(FloatingLyricsService.covering)
        val activity = checkNotNull(controller).get()
        activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        assertEquals(Settings.ACTION_SETTINGS, shadowOf(app).nextStartedActivity.action)
        assertFalse(model().uiState.coveringApp)

        // Android may deliver the cover after the new app is in front.
        checkNotNull(controller).pause().stop()
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, cover).create().startCommand(0, 1)
        try {
            composeRule.settle(activity)
            assertTrue(overlays(floating.get()).isEmpty())
            assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        } finally {
            floating.destroy()
        }
    }

    @Test
    fun turnedTheCoverStillTakesTheWholeScreen() {
        launch()
        val floating = playCovered()
        floating.get().onConfigurationChanged(Configuration(app.resources.configuration))
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).height)
    }

    @Test
    fun withShowingOverOtherAppsTakenBackThereIsNoCover() {
        launch()
        // Taken back while Crosstune is out of sight, behind YouTube.
        val floating = playCovered(canDraw = false)
        assertTrue(overlays(floating.get()).isEmpty())
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        // Crosstune is told, so it stops watching what plays for a cover that isn't there. What's left is the
        // player's own follow of the song it opened, three watchers, and the wait for YouTube to play anything, one.
        assertTrue(watchersBehindTheCover > 4)
        waitUntil { playback.nowPlayingWatchers == 4 }
    }

    @Test
    fun withShowingOverOtherAppsTakenBackUnderTheCoverTheCoverCloses() {
        launch()
        val floating = playCovered()
        assertEquals(1, overlays(floating.get()).size)
        val appOps = shadowOf(app.getSystemService(AppOpsManager::class.java))
        val uid = app.applicationInfo.uid
        // Another app's permission changing, or Crosstune's staying allowed, leaves the cover as it is.
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, app.packageName, AppOpsManager.MODE_ALLOWED)
        composeRule.waitForIdle()
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
        // Taken back with ADB while the cover shows: Settings can't, as it takes the cover's place first.
        ShadowSettings.setCanDrawOverlays(false)
        appOps.setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, app.packageName, AppOpsManager.MODE_ERRORED)
        composeRule.waitForIdle()
        assertTrue(shadowOf(floating.get()).isStoppedBySelf)
        // Crosstune is told, so it stops watching what plays for a cover that isn't there.
        waitUntil { playback.nowPlayingWatchers == 4 }
        floating.destroy()
        assertTrue(overlays(floating.get()).isEmpty())
    }

    @Test
    fun onATvThePlayersPlayOpensYouTubeAgainOnceItLetGoOfTheSong() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        pressBack(floating.get())
        // On the player, YouTube stopped, and lets go of the song.
        playback.playing.value = null
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        composeRule.waitForIdle()
        click(string(R.string.lyrics_play))
        waitUntil { playback.opened.size == 2 }
        assertEquals(youTubeMusic to link, playback.opened.last())
    }

    @Test
    fun onAPhoneThePlayersPlayDoesntOpenTheAppItCantAsk() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        launch()
        click(play)
        waitUntil { playback.opened.size == 1 }
        // The phone's own app plays it, as it's installed.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        waitUntil { playback.cameBack == 1 }
        playback.playing.value = null
        composeRule.waitForIdle()
        click(string(R.string.lyrics_play))
        // A phone's app keeps its song in front of Crosstune too; there's nothing to open it on again for.
        assertEquals(1, playback.opened.size)
    }

    /**
     * On a phone, Play pressed in an app that only plays in front: running, it's asked
     * from behind, where it won't, so it opens on the song.
     */
    private fun playInFront() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.running = null
        playback.startsInBackground = false
        launch()
        click(play)
        waitUntil { playback.opened.size == 1 }
    }

    @Test
    fun onAPhoneAnAppThatOnlyPlaysInFrontIsCoveredWithTheSongsWordsAsOnATv() {
        playInFront()
        // Coming back would stop it, so Crosstune covers it instead, the whole screen, from as it's opened.
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val started = shadowOf(app).nextStartedService
        assertTrue(started.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, started).create().startCommand(0, 1)
        composeRule.waitForIdle()
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params(floating.get()).height)
        // Once it plays there, its words show over it, and Crosstune stays behind.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        waitUntil { shown("Demo one") }
        assertEquals(0, playback.cameBack)
        // Back goes back through Crosstune, then leaves it to the app, which plays on.
        backOut(floating)
    }

    @Test
    fun onAPhoneNotAllowedToShowOverAppsAnAppThatOnlyPlaysInFrontIsLeftThere() {
        ShadowSettings.setCanDrawOverlays(false)
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.running = null
        playback.startsInBackground = false
        launch()
        click(play)
        // Not allowed over other apps, so Play asks once for the way back, then still leaves an app that only plays in front.
        val asked = shadowOf(checkNotNull(controller) { "Expected controller to be non-null" }.get()).lastRequestedPermission
        assertEquals(android.Manifest.permission.POST_NOTIFICATIONS, asked.requestedPermissions.single())
        checkNotNull(controller) { "Expected controller to be non-null" }.get().answer(asked, android.content.pm.PackageManager.PERMISSION_DENIED)
        composeRule.waitForIdle()
        waitUntil { playback.opened.size == 1 }
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(shadowOf(app).peekNextStartedService())
        assertEquals(0, playback.cameBack)
    }

    /** On a phone, Play pressed on a song paused in an app that only plays in front. */
    private fun playOnPaused() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.startsInBackground = false
        playback.playing.value = Following(PlaybackClock(25_000, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        launch()
        click(play)
    }

    @Test
    fun onAPhoneASongPausedInAnAppThatOnlyPlaysInFrontPlaysOnThereCovered() {
        playOnPaused()
        // Asked from behind, it won't, so it's brought to the front on the song, where it was rather than from the start, and covered.
        waitUntil { playback.broughtToFront.size == 1 }
        assertEquals(listOf(true), playback.plays)
        assertTrue(playback.opened.isEmpty())
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        assertTrue(shadowOf(app).nextStartedService.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
    }

    @Test
    fun onAPhoneASongPausedInAnAppThatCantBeBroughtToTheFrontIsntCovered() {
        playback.opens = false
        playOnPaused()
        waitUntil { playback.plays.isNotEmpty() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNull(shadowOf(app).peekNextStartedService())
    }

    @Test
    fun onAPhoneAnAppOpenedOnTheSongThatStopsOnceLeftIsBroughtBackCovered() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        // Not running, it can't be asked from behind, so it's opened on the song, not known yet to play only in front.
        playback.running = emptySet()
        playback.startsInBackground = false
        launch()
        click(play)
        waitUntil { playback.opened.size == 1 }
        // Crosstune comes back once it plays there, not as soon as it shows the song: YouTube Music, left before it starts, never does.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, playback.cameBack)
        assertNull(shadowOf(app).peekNextStartedService())
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        waitUntil { playback.cameBack == 1 }
        // On to an ad under the song's name, it plays on, if not the song: nothing to bring back.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true, appPackage = morpheMusic, ad = true)
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(playback.plays.isEmpty())
        // Left, it stops, as it only plays in front: it's brought back there, covered, to play on.
        playback.playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        waitUntil { playback.broughtToFront.size == 1 }
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        assertTrue(shadowOf(app).nextStartedService.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
    }

    /** YouTube Music, opened on the song, plays it, then loads a moment, not playing, as Crosstune comes back over it. */
    private fun cameBackOverItLoading(session: Int = 0) {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.running = emptySet()
        playback.startsInBackground = false
        launch()
        click(play)
        waitUntil { playback.opened.size == 1 }
        playback.playing.value = ytMusicAt(0, playing = true).copy(session = session)
        idleFor(800)
        // The app is loading, not paused by the user, so it's still watched.
        playback.playing.value = ytMusicAt(800, playing = false).copy(session = session, loading = true)
        idleFor(SONG_HELD_MS - 800)
        waitUntil { playback.cameBack == 1 }
    }

    private fun ytMusicAt(positionMs: Long, playing: Boolean) =
        Following(PlaybackClock(positionMs, SystemClock.elapsedRealtime(), playing = playing), "YouTube Music", canSeek = true, appPackage = morpheMusic)

    private fun idleFor(ms: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test
    fun onAPhoneAnAppStillLoadingAsCrosstuneComesBackIsWatchedFromWhenItPlays() {
        cameBackOverItLoading()
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        assertTrue(playback.broughtToFront.isEmpty())
        // Left, it stops, as it only plays in front: it's brought back there, covered, to play on.
        playback.playing.value = ytMusicAt(1_500, playing = false)
        waitUntil { playback.broughtToFront.size == 1 }
        assertEquals(listOf(morpheMusic), playback.playedApps)
        assertEquals(listOf(0), playback.playedSessions)
    }

    @Test
    fun onAPhoneAnAppThatLosesTheSongWhileLoadingIsLeftAlone() {
        cameBackOverItLoading()
        // Left, the music app may let go of the song before it plays on.
        playback.playing.value = null
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(0, playback.resumeAttempts)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneAnAppThatStopsAfterThePhoneLocksIsLeftAlone() {
        cameBackOverItLoading()
        playback.unlocked = false
        idleFor(2_800)
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        idleFor(400)
        playback.playing.value = ytMusicAt(1_200, playing = false)
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(0, playback.resumeAttempts)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneAutomaticPlayIsNotSentIfThePhoneLocksWhileTheAppComesForward() {
        assertEquals(0L, foregroundPlayAfterLock(automatic = true))
    }

    @Test
    fun onAPhoneTheUsersPlayIsStillSentIfThePhoneLocksWhileTheAppComesForward() {
        assertEquals(PlaybackState.ACTION_PLAY, foregroundPlayAfterLock(automatic = false))
    }

    @Test
    fun onAPhoneAutomaticPlayIsNotSentIfThePhoneLocksAndUnlocksWhileTheAppComesForward() {
        assertEquals(0L, foregroundPlayAfterLock(automatic = true, unlockAgain = true))
    }

    @Test
    fun onAPhoneTheUsersPlayStillWorksAfterALockAndUnlockWhileTheAppComesForward() {
        assertEquals(PlaybackState.ACTION_PLAY, foregroundPlayAfterLock(automatic = false, unlockAgain = true))
    }

    private fun foregroundPlayAfterLock(automatic: Boolean, unlockAgain: Boolean = false): Long {
        val media = MediaSessionPlayback(app)
        MainActivity.playbackFactory = {
            object : PlaybackSource by playback {
                override fun unlocked() = media.unlocked()
                override fun lockCount() = media.lockCount()

                override suspend fun bringToFront(song: MusicMetadata, app: String?, session: Int?, mayPlay: () -> Boolean) =
                    media.bringToFront(song, app, session, mayPlay)
            }
        }
        cameBackOverItLoading()
        val icon = ComponentName(morpheMusic, "$morpheMusic.MusicActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(icon)
        shadowOf(app.packageManager).addIntentFilterForActivity(icon, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        val receiver = MediaSession(app, "foreground-play")
        val music = MediaController(app, receiver.sessionToken)
        val paused = PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 1_200, 0f).build()
        shadowOf(music).setPackageName(morpheMusic)
        shadowOf(music).setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Demo")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Band").build())
        shadowOf(music).setPlaybackState(paused)
        val sessions = shadowOf(app.getSystemService(MediaSessionManager::class.java))
        sessions.addController(music)
        val lock = shadowOf(app.getSystemService(KeyguardManager::class.java))
        try {
            assertEquals(0, media.matching(MusicMetadata("Demo", "Band")).single().session)
            if (automatic) {
                playback.playing.value = ytMusicAt(800, playing = true)
                composeRule.waitForIdle()
                playback.playing.value = ytMusicAt(1_200, playing = false)
            } else {
                click(string(R.string.lyrics_play))
            }
            waitUntil { shadowOf(music).getCallbacks().isNotEmpty() }
            assertEquals(icon, shadowOf(app).nextStartedActivity.component)
            assertEquals(1, playback.resumeAttempts)
            val controls = shadowOf(music.transportControls)
            assertEquals(0L, controls.lastPerformedAction)
            lock.setKeyguardLocked(true)
            if (unlockAgain) {
                app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
                idleFor(0)
                lock.setKeyguardLocked(false)
                app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
                idleFor(0)
            }
            // The app reports its paused song once it comes to the front.
            shadowOf(music).executeOnPlaybackStateChanged(paused)
            waitUntil { shadowOf(music).getCallbacks().isEmpty() }
            return controls.lastPerformedAction
        } finally {
            lock.setKeyguardLocked(false)
            sessions.clearControllers()
            receiver.release()
        }
    }

    @Test
    fun onAPhoneAnAppIsNotBroughtForwardIfThePhoneLocksDuringResume() {
        cameBackOverItLoading()
        playback.onPlay = { _, playing -> if (playing) playback.unlocked = false }
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        playback.playing.value = ytMusicAt(1_200, playing = false)
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(1, playback.resumeAttempts)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneTheWatchForAnAppsStopDoesNotPlayAfterALockAndUnlock() {
        cameBackOverItLoading()
        playback.unlocked = false
        playback.unlocked = true
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        playback.playing.value = ytMusicAt(1_200, playing = false)
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(0, playback.resumeAttempts)
    }

    @Test
    fun onAPhoneAnAppThatSkipsDoesNotResumeAnotherAppWithTheSameSong() {
        val music = MutableStateFlow<Following?>(null)
        playback.appPlaying[morpheMusic] = music
        cameBackOverItLoading()
        music.value = playback.playing.value
        idleFor(4_000)
        music.value = ytMusicAt(800, playing = true)
        playback.playing.value = music.value
        composeRule.waitForIdle()
        // YouTube Music skips. An unqualified follow falls back to Spotify's paused copy of the song.
        music.value = null
        playback.playing.value = Following(PlaybackClock(15_000, SystemClock.elapsedRealtime(), playing = false),
            "Spotify", canSeek = true, appPackage = MusicService.SPOTIFY.packageName, session = 2)
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(emptyList<Boolean>(), playback.plays)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneAnAppThatLoadsLongerThanCrosstuneWaitsToStopIsWatchedFromWhenItPlays() {
        cameBackOverItLoading()
        idleFor(2_800)
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        assertTrue(playback.broughtToFront.isEmpty())
        idleFor(400)
        playback.playing.value = ytMusicAt(1_200, playing = false)
        waitUntil { playback.broughtToFront.size == 1 }
    }

    @Test
    fun onAPhoneAnAppThatNeverPlaysAfterCrosstuneComesBackIsWatchedNoLonger() {
        cameBackOverItLoading()
        composeRule.waitForIdle()
        val watching = playback.playing.subscriptionCount.value
        // Not playing for as long as an app is given to start a song, it's taken for paused, and left to the user.
        idleFor(MainViewModel.LOAD_SONG_MS)
        playback.playing.value = null
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(playback.broughtToFront.isEmpty())
        // And it's no longer followed for it.
        assertEquals(watching - 1, playback.playing.subscriptionCount.value)
    }

    @Test
    fun onAPhoneAnAppThatLosesTheSongWhilePlayingIsNotBroughtBack() {
        cameBackOverItLoading()
        playback.playing.value = ytMusicAt(800, playing = true)
        composeRule.waitForIdle()
        playback.playing.value = null
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(0, playback.resumeAttempts)
        assertTrue(playback.broughtToFront.isEmpty())
        assertNull(shadowOf(app).peekNextStartedService())
    }

    @Test
    fun onAPhoneAnAppThatReplacesItsSessionDoesNotResumeTheNewSession() {
        cameBackOverItLoading(session = 9)
        playback.playing.value = ytMusicAt(800, playing = true).copy(session = 9)
        composeRule.waitForIdle()
        playback.playing.value = ytMusicAt(1_200, playing = false)
        composeRule.waitForIdle()
        idleFor(0)
        assertEquals(0, playback.resumeAttempts)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneAnAppOpenedOnTheSongThatPlaysOnOnceLeftIsLeftToIt() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.running = emptySet()
        launch()
        click(play)
        waitUntil { playback.opened.size == 1 }
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        waitUntil { playback.cameBack == 1 }
        // Paused from Crosstune, it isn't taken for one that stopped once left.
        click(string(R.string.lyrics_pause))
        playback.playing.value = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        composeRule.waitForIdle()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf(false), playback.plays)
        assertTrue(playback.broughtToFront.isEmpty())
    }

    @Test
    fun onAPhoneTheSongPlayingInAnotherBuildOfTheAppAskedIsntTakenForIt() {
        phone = Phone.OTHER
        shadowOf(app.packageManager).installPackage(installedApp(morpheMusic, "YouTube Music"))
        playback.running = null
        // Another build of YouTube Music plays it, not the one asked, which is on the phone.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = youTubeMusic)
        launch()
        click(play)
        waitUntil { playback.songsAsked.isNotEmpty() }
        // Not seen to play there, the app asked is opened on the song.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.LOAD_SONG_MS))
        waitUntil { playback.opened.isNotEmpty() }
        assertEquals(listOf(morpheMusic to link), playback.opened)
    }

    @Test
    fun youTubesTvAppPlaysYouTubeMusicsSongs() {
        // Its phone app isn't on a TV, so YouTube's TV app stands in for it.
        assertTrue(sameApp(youTubeMusic, MusicService.YOUTUBE_TV, app::hasApp))
        assertFalse(MusicService.YOUTUBE_TV in MusicService.SPOTIFY.appPackages)
    }

    @Test
    fun onATvThePlayerFollowsTheYouTubeSessionItResumed() {
        val tv = MusicService.YOUTUBE_TV
        val session = 23
        val paused = Following(PlaybackClock(25_000, SystemClock.elapsedRealtime(), playing = false),
            "YouTube", canSeek = true, appPackage = tv, session = session)
        playback.playing.value = paused
        playback.onPlay = { _, playing -> playback.playing.value = paused.copy(clock = paused.clock.copy(playing = playing)) }
        launch()
        val official = Destination.Service(MusicService.YOUTUBE_MUSIC)
        composeRule.runOnIdle {
            assertFalse(app.hasApp(youTubeMusic))
            assertEquals(official, model().uiState.resultDestination)
        }
        click(play)
        waitUntil { playback.plays.isNotEmpty() && onPlayer() }
        assertEquals(listOf(true), playback.plays)
        assertEquals(listOf(tv), playback.playedApps)
        assertEquals(listOf(session), playback.playedSessions)
        val pause = string(R.string.lyrics_pause)
        waitUntil { shown(pause) }
        composeRule.runOnIdle {
            val player = checkNotNull(model().uiState.player)
            assertEquals(tv, player.app)
            assertEquals(session, player.session)
            assertEquals(true, player.following?.clock?.playing)
        }
        assertTrue(session in playback.followedSessions)
        click(pause)
        assertEquals(listOf(true, false), playback.plays)
        assertEquals(listOf(session, session), playback.playedSessions)
        assertTrue(playback.opened.isEmpty())
    }

    @Test
    fun onATvTheRemoteStartsOnTheWordsBarAndRightFromALineGoesBackThere() {
        launch()
        click(string(R.string.lyrics_button))
        waitUntil { shown("Demo one") }
        val learn = composeRule.onNode(hasContentDescription(string(R.string.lyrics_learn)))
        waitUntil { runCatching { learn.assertIsFocused() }.isSuccess }
        val line = composeRule.onAllNodes(hasText("Demo two"))[0]
        line.requestFocus()
        learn.assertIsNotFocused()
        line.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        learn.assertIsFocused()
    }

    @Test
    fun onAPhoneTheWordsBarIsLeftAlone() {
        phone = Phone.OTHER
        launch(action = string(R.string.lyrics_button))
        click(string(R.string.lyrics_button))
        waitUntil { shown("Demo one") }
        val learn = composeRule.onNode(hasContentDescription(string(R.string.lyrics_learn)))
        learn.assertIsNotFocused()
        val line = composeRule.onAllNodes(hasText("Demo two"))[0]
        line.requestFocus()
        line.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        learn.assertIsNotFocused()
    }

    @Test
    fun playIsTheLastOnTheWordsBar() {
        launch()
        click(string(R.string.lyrics_button))
        waitUntil { shown("Demo one") }
        val playButton = composeRule.onNode(hasContentDescription(play)).fetchSemanticsNode().boundsInRoot
        val microphone = composeRule.onNode(hasContentDescription(string(R.string.lyrics_listen_along))).fetchSemanticsNode().boundsInRoot
        assertTrue(playButton.left > microphone.right)
    }

    /**
     * Issue #1288: on a phone, YouTube Music without Premium is covered by Crosstune's screen in a service's window,
     * from which a sheet's window of its own crashed Crosstune, with "token null is not valid".
     */
    @Test
    fun onAPhoneASheetOverTheCoverIsDrawnInItRatherThanInAWindowItCantOpen() {
        val floating = coveredInFront()
        // Any window beside the cover would be one with no token, which Android refuses.
        val windows = { Shadow.extract<ShadowWindowManagerImpl>(floating.get().getSystemService(WindowManager::class.java)).views.size }
        val before = windows()

        click(string(R.string.lyrics_about_song))
        val report = hasContentDescription(string(R.string.report_problem)) and hasAnyAncestor(isDialog())
        waitUntil { composeRule.onAllNodes(report).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, windows())
        // A dialog over the sheet, the report, stays in the cover too.
        composeRule.onNode(report).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { shown(string(R.string.report_send)) }
        assertEquals(before, windows())

        // Back puts each away, as it does a window's.
        pressBack(floating.get())
        afterBack { !shown(string(R.string.report_send)) }
        pressBack(floating.get())
        afterBack { composeRule.onAllNodes(report).fetchSemanticsNodes().isEmpty() }
        assertTrue(shown("Demo one"))
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    /** Whether the remote is on something in a dialog or a sheet. */
    private fun inDialog() = composeRule.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes().any { it.config.getOrElseNullable(SemanticsProperties.Focused) { null } == true }

    @Test
    fun onATvASheetOverTheCoverIsDrawnInItRatherThanInAWindowItCantOpen() {
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        // The cover is a window of a service's, which no other window opens from: nothing opens beside it.
        val windows = { Shadow.extract<ShadowWindowManagerImpl>(floating.get().getSystemService(WindowManager::class.java)).views.size }
        val before = windows()

        val info = composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song)))
        // The remote's, as a TV is: Robolectric starts as a touch screen, where rows take no focus.
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        info.requestFocus()
        info.performSemanticsAction(SemanticsActions.OnClick)
        val report = hasContentDescription(string(R.string.report_problem)) and hasAnyAncestor(isDialog())
        waitUntil { composeRule.onAllNodes(report).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, windows())
        // The remote starts in it, and can't leave it for the words under it.
        waitUntil { inDialog() }
        composeRule.onNode(hasText("Demo two")).assertIsNotFocused()

        // One over another: the report, over the sheet.
        composeRule.onNode(report).requestFocus()
        composeRule.onNode(report).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { shown(string(R.string.report_send)) }
        assertEquals(before, windows())
        // Where the remote starts is Send, rather than the comment, which opens the keyboard.
        waitUntil { composeRule.onNode(hasText(string(R.string.report_send)) and hasAnyAncestor(isDialog())).fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Focused) { null } == true }

        // Back puts away the one on top, and the remote goes back to what opened it, one then the other.
        pressBack(floating.get())
        afterBack { !shown(string(R.string.report_send)) }
        assertTrue(shown(string(R.string.lyrics_songs_like)) || composeRule.onAllNodes(report).fetchSemanticsNodes().isNotEmpty())
        composeRule.onNode(report).assertIsFocused()
        pressBack(floating.get())
        afterBack { composeRule.onAllNodes(report).fetchSemanticsNodes().isEmpty() }
        assertTrue(shown("Demo one"))
        info.assertIsFocused()
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    @Test
    @Config(sdk = [26], qualifiers = "w960dp-h540dp")
    fun belowAndroid13PickingALanguageInsideTheCoverUpdatesTheCoverToThatLanguage() {
        // Android 8-12 grants the app's own AndroidX receiver permission on install; Robolectric doesn't.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        // Back to the main screen, still covering YouTube, then open Settings inside the cover.
        pressBack(floating.get())
        waitUntil { onPlayer() }
        pressBack(floating.get())
        waitUntil { !onPlayer() }

        fun coverView() = overlays(floating.get()).single()
        fun coverLanguage() = coverView().context.resources.configuration.locales[0].language
        fun deliverCover(startId: Int) {
            waitUntil { shadowOf(app).peekNextStartedService() != null }
            var id = startId
            while (shadowOf(app).peekNextStartedService() != null) {
                val started = shadowOf(app).nextStartedService
                assertEquals(FloatingLyricsService::class.java.name, checkNotNull(started.component).className)
                assertTrue(started.getBooleanExtra(FloatingLyricsService.EXTRA_COVER, false))
                floating.get().onStartCommand(started, 0, id++)
                composeRule.waitForIdle()
            }
        }

        assertEquals("en", coverLanguage())
        click(string(R.string.settings_button))
        waitUntil { shown(string(R.string.setting_language)) }
        click(string(R.string.setting_language))
        waitUntil { shown("Deutsch") }
        click("Deutsch")

        // The cover is drawn again in German, and its ongoing notification speaks German too.
        deliverCover(2)
        assertEquals("de", coverLanguage())
        waitUntil { shown("Einstellungen") }
        val manager = app.getSystemService(NotificationManager::class.java)
        val notices = shadowOf(manager)
        assertEquals("Songtext schwebt über deinen Apps", shadowOf(notices.allNotifications.last()).contentTitle)
        assertEquals("Schwebender Songtext", manager.getNotificationChannel("floating_lyrics").name)

        // A second cover start with the same screen and language keeps the cover window as it is.
        val coverIntent = Intent(app, FloatingLyricsService::class.java).putExtra(FloatingLyricsService.EXTRA_COVER, true)
        val beforeSame = coverView()
        floating.get().onStartCommand(coverIntent, 0, 3)
        composeRule.waitForIdle()
        assertSame(beforeSame, coverView())

        // A recreated screen brings a new FloatingHost, so the cover redraws against the live host.
        val originalHost = checkNotNull(FloatingLyricsService.host)
        val replacementHost = object : FloatingHost by originalHost {}
        FloatingLyricsService.host = replacementHost
        floating.get().onStartCommand(coverIntent, 0, 4)
        composeRule.waitForIdle()
        assertNotSame(beforeSame, coverView())
        assertEquals("de", coverLanguage())

        // Switching back to system default inside the cover returns it to English instead of keeping German.
        // Theme also shows "Systemstandard" above Language, so pick the menu choice (the last match).
        click("Einstellungen")
        waitUntil { shown("Sprache") }
        click("Sprache")
        waitUntil { composeRule.onAllNodes(hasText("Systemstandard")).fetchSemanticsNodes().size > 1 }
        val systemDefault = composeRule.onAllNodes(hasText("Systemstandard"))
        systemDefault[systemDefault.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        deliverCover(5)
        assertEquals("en", coverLanguage())
        assertEquals(string(R.string.floating_notification), shadowOf(notices.allNotifications.last()).contentTitle)
        assertFalse(shown("Einstellungen"))

        // Returning to Crosstune after picking a language inside the cover recreates the main screen in that language too.
        val settings = composeRule.onAllNodes(hasContentDescription(string(R.string.settings_button)))
        settings[settings.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val language = composeRule.onAllNodes(hasText(string(R.string.setting_language)))
        waitUntil { language.fetchSemanticsNodes().isNotEmpty() }
        language[language.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        waitUntil { shown("Deutsch") }
        val deutsch = composeRule.onAllNodes(hasText("Deutsch"))
        deutsch[deutsch.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        deliverCover(6)
        assertTrue(model().uiState.coveringApp)
        assertTrue(FloatingLyricsService.covering)
        val main = checkNotNull(controller)
        val beforeReturn = main.get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(beforeReturn.isDestroyed)
        main.start()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(beforeReturn.isDestroyed)
    }

    @Test
    @Config(sdk = [26], qualifiers = "w960dp-h540dp")
    fun belowAndroid13FloatingLyricsStartedFromACoverFollowLanguageChangesAndSystemDefault() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        launch()
        val firstCover = playCovered()
        playing()
        waitUntil { shown("Demo one") }

        fun assertFloatedIn(
            serviceController: ServiceController<FloatingLyricsService>,
            expectedLanguage: String,
            expectedClose: String,
            expectedUnlock: String
        ) {
            val service = serviceController.get()
            val floatIntent = Intent(app, FloatingLyricsService::class.java)
            service.onStartCommand(floatIntent, 0, 2)
            composeRule.waitForIdle()
            assertFalse(FloatingLyricsService.covering)

            val overlay = overlays(service).single { it !is ImageView }
            assertEquals(expectedLanguage, overlay.context.resources.configuration.locales[0].language)

            // Tapping the floating words opens their controls in the current picked language.
            composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertTrue(composeRule.onAllNodes(hasContentDescription(expectedClose)).fetchSemanticsNodes().isNotEmpty())
            composeRule.onNodeWithTag(FLOATING_LYRICS_TAG).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()

            // Locking shows the unlock button in the current picked language.
            val host = checkNotNull(FloatingLyricsService.host)
            host.update(host.state.floating.copy(locked = true))
            composeRule.waitForIdle()
            val unlock = overlays(service).filterIsInstance<ImageView>().single()
            assertEquals(expectedUnlock, unlock.contentDescription)

            // Unlocking and dragging shows the close target in the current picked language.
            host.update(host.state.floating.copy(locked = false))
            composeRule.waitForIdle()
            assertTrue(overlays(service).filterIsInstance<ImageView>().isEmpty())
            fun touch(action: Int, y: Float) = MotionEvent.obtain(0, 0, action, 100f, y, 0).also { overlay.dispatchTouchEvent(it) }.recycle()
            touch(MotionEvent.ACTION_DOWN, 20f)
            touch(MotionEvent.ACTION_MOVE, 320f)
            val closeTarget = overlays(service).filterIsInstance<ImageView>().single()
            assertEquals(expectedClose, closeTarget.contentDescription)
            touch(MotionEvent.ACTION_CANCEL, 320f)

            serviceController.destroy()
        }

        // Cover started in English, then German is picked, then floating lyrics launch on the same service instance.
        assertEquals("en", firstCover.get().resources.configuration.locales[0].language)
        AppLanguage.set(checkNotNull(controller).get(), "de", recreate = false)
        assertFloatedIn(firstCover, expectedLanguage = "de", expectedClose = "Schließen", expectedUnlock = "Entsperren")

        // Cover started in German, then system default is picked, then floating lyrics launch on the same service instance.
        val coverIntent = Intent(app, FloatingLyricsService::class.java).putExtra(FloatingLyricsService.EXTRA_COVER, true)
        val secondCover = Robolectric.buildService(FloatingLyricsService::class.java, coverIntent).create().startCommand(0, 1)
        composeRule.waitForIdle()
        assertEquals("de", secondCover.get().resources.configuration.locales[0].language)
        AppLanguage.set(checkNotNull(controller).get(), null, recreate = false)
        assertFloatedIn(secondCover, expectedLanguage = "en", expectedClose = string(R.string.floating_close), expectedUnlock = string(R.string.floating_unlock))
    }

    @Test
    @Config(sdk = [26], qualifiers = "w960dp-h540dp")
    fun belowAndroid13CopyToastAndShareChooserFromACoverFollowPickedLanguage() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        launch()
        val firstCover = playCovered()
        playing()
        waitUntil { shown("Demo one") }

        val englishActivity = checkNotNull(controller).get()
        assertEquals("en", englishActivity.resources.configuration.locales[0].language)
        AppLanguage.set(englishActivity, "de", recreate = false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(englishActivity.isDestroyed)

        val firstHost = checkNotNull(FloatingLyricsService.host)
        firstHost.actions.onCopySearch()
        assertEquals("Suchtext kopiert", ShadowToast.getTextOfLatestToast())
        firstHost.actions.onCopyLink()
        assertEquals("Link kopiert", ShadowToast.getTextOfLatestToast())
        firstHost.actions.onShareSearch()
        val germanChooser = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, germanChooser.action)
        assertEquals("Such-Link teilen", germanChooser.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())

        firstCover.destroy()
    }

    @Test
    @Config(sdk = [26], qualifiers = "w960dp-h540dp")
    fun belowAndroid13CopyToastAndShareChooserFromACoverFollowSystemDefault() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        prefs().edit().putString(AppLanguage.KEY, "de").commit()
        val germanPlay = AppLanguage.words(app).getString(R.string.play_in_background, "YouTube Music")
        launch(action = germanPlay)
        val cover = playCovered(action = germanPlay)
        playing()
        waitUntil { shown("Demo one") }

        val germanActivity = checkNotNull(controller).get()
        assertEquals("de", germanActivity.resources.configuration.locales[0].language)
        AppLanguage.set(germanActivity, null, recreate = false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(germanActivity.isDestroyed)

        val host = checkNotNull(FloatingLyricsService.host)
        host.actions.onCopySearch()
        assertEquals(string(R.string.search_copied_to_clipboard), ShadowToast.getTextOfLatestToast())
        host.actions.onCopyLink()
        assertEquals(string(R.string.link_copied_to_clipboard), ShadowToast.getTextOfLatestToast())
        host.actions.onShareSearch()
        val englishChooser = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, englishChooser.action)
        assertEquals(string(R.string.share_search_link), englishChooser.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString())

        cover.destroy()
    }

    /** The sheet in the cover has a label for TalkBack to read and an action to put it away, which nothing else on the screen has. */
    private fun closeSheet() = hasContentDescription(string(R.string.close_sheet))

    /** On a phone, an app that only plays in front covered, playing, with the song's words over it. */
    private fun coveredInFront(): ServiceController<FloatingLyricsService> {
        playInFront()
        waitUntil { shadowOf(app).peekNextStartedService() != null }
        val started = shadowOf(app).nextStartedService
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        val floating = Robolectric.buildService(FloatingLyricsService::class.java, started).create().startCommand(0, 1)
        composeRule.waitForIdle()
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true, appPackage = morpheMusic)
        playsOn()
        waitUntil { shown("Demo one") }
        return floating
    }

    @Test
    fun onAPhoneTheSheetOverTheCoverCanBePutAwayFromItsCloseLabel() {
        coveredInFront()
        assertTrue(composeRule.onAllNodes(closeSheet()).fetchSemanticsNodes().isEmpty())

        click(string(R.string.lyrics_about_song))
        waitUntil { composeRule.onAllNodes(closeSheet()).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(closeSheet()).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { composeRule.onAllNodes(closeSheet()).fetchSemanticsNodes().isEmpty() }
        assertTrue(shown("Demo one"))
    }

    @Test
    fun onATvTheSheetOverTheCoverCanBePutAwayFromItsCloseLabelWithoutTheRemoteStoppingOnIt() {
        launch()
        playCovered()
        playing()
        waitUntil { shown("Demo one") }
        val info = composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song)))
        // The remote's, as a TV is: Robolectric starts as a touch screen, where rows take no focus.
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        info.requestFocus()
        info.performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { composeRule.onAllNodes(closeSheet()).fetchSemanticsNodes().isNotEmpty() }
        // The remote has Back for it, so the label is for TalkBack alone.
        composeRule.onNode(closeSheet()).assert(isNotFocusable())
        composeRule.onNode(closeSheet()).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { composeRule.onAllNodes(closeSheet()).fetchSemanticsNodes().isEmpty() }
        assertTrue(shown("Demo one"))
    }

    /** Issue #1297: a sheet in the cover on a phone has the handle Material's has in Crosstune, and goes swiped down by it. */
    @Test
    fun onAPhoneASheetOverTheCoverHasAHandleAndGoesSwipedDown() {
        val floating = coveredInFront()
        click(string(R.string.lyrics_about_song))
        waitUntil { shown(DRAG_HANDLE) }
        composeRule.onNode(hasContentDescription(DRAG_HANDLE)).performTouchInput { swipeDown(startY = centerY, endY = centerY + SWIPE_PX, durationMillis = SWIPE_MS) }
        waitUntil { !shown(DRAG_HANDLE) }
        assertTrue(shown("Demo one"))
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    /** A TV has no finger to drag a sheet with, so it has no handle. */
    @Test
    fun onATvASheetOverTheCoverHasNoHandle() {
        launch()
        playCovered()
        playing()
        waitUntil { shown("Demo one") }
        click(string(R.string.lyrics_about_song))
        waitUntil { composeRule.onAllNodes(hasContentDescription(string(R.string.report_problem)) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(shown(DRAG_HANDLE))
    }

    /** With the cover's Back tied to its window, as on Android 16, a sheet put away gives the remote back to what opened it. */
    @Test
    fun onATvASheetOverTheCoverPutAwayByBackThroughItsWindowGivesTheRemoteBack() {
        val window = backWindow()
        launch()
        val floating = playCovered()
        playing()
        waitUntil { shown("Demo one") }
        val info = composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song)))
        composeRule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        info.requestFocus()
        info.performKeyInput { pressKey(Key.DirectionCenter) }
        waitUntil { inDialog() }
        // Pulled back, the sheet stays, the remote in it.
        window.gesture(letGo = false)
        composeRule.waitForIdle()
        assertTrue(inDialog())
        window.gesture(letGo = true)
        waitUntil { !inDialog() && composeRule.onAllNodes(hasContentDescription(string(R.string.report_problem)) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isEmpty() }
        composeRule.waitForIdle()
        info.assertIsFocused()
        assertTrue(shown("Demo one"))
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    /**
     * Issue #1297, case 3: the player's menu over the cover on a phone is drawn inside the cover as a sheet rather than
     * a popup window, so a Back gesture closes only the menu and leaves the player and the cover as they were.
     */
    @Test
    fun onAPhoneBackOnThePlayersMenuOverTheCoverClosesOnlyTheMenu() {
        val window = backWindow()
        val floating = coveredInFront()
        pressBack(floating.get())
        afterBack { onPlayer() }
        val windows = { Shadow.extract<ShadowWindowManagerImpl>(floating.get().getSystemService(WindowManager::class.java)).views }
        val before = windows().size
        composeRule.onNode(hasContentDescription(string(R.string.more_button))).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { shown(string(R.string.copy_link_button)) }
        assertEquals(before, windows().size)
        assertTrue(shown(DRAG_HANDLE))
        window.gesture(letGo = false)
        composeRule.waitForIdle()
        assertTrue(shown(string(R.string.copy_link_button)))
        window.gesture(letGo = true)
        waitUntil { !shown(string(R.string.copy_link_button)) }
        assertTrue(onPlayer())
        assertFalse(shadowOf(floating.get()).isStoppedBySelf)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BACK_MS = 3_000L
        /** Material's own words for its sheet's handle. */
        const val DRAG_HANDLE = "Drag handle"
        const val SWIPE_PX = 900f
        const val SWIPE_MS = 200L
    }
}

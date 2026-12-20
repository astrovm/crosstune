package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

/** The song's info and the bar under the words get out of their way, and come back to a touch or the remote's key. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
@OptIn(ExperimentalTestApi::class)
class LyricsToolsTest {

    @get:Rule
    val composeRule = createRemoteComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private val realSoundTap = MainActivity.soundTapFactory
    private var phone = Phone.TV
    private val playback = FakePlayback().apply {
        access = true
        running = emptySet()
    }
    private val link = "https://music.youtube.com/watch?v=sPmul8b17AU"
    private val lines = "[00:00.00] Demo one\n[00:10.00] Demo two\n[00:40.00] Demo three"

    /** Put back after, so other tests still tell the phone as the app does. */
    private val realPhone = MainActivity.phoneFactory

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.phoneFactory = { phone }
        MainActivity.checksForUpdates = { false }
        MainActivity.shellFactory = { emptyList() }
        MainActivity.playbackFactory = { playback }
        prefs().edit().clear().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).putBoolean("play_right_away", false).putBoolean("visuals", false).commit()
        MainActivity.milkdropFactory = { NoMilkdrop }
        MainActivity.soundTapFactory = { null }
        MainActivity.lyricsBusyPauseMs = 0
        MainActivity.lookAheadLyrics = false
        File(app.cacheDir, "lookups.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        // The song is YouTube Music's, which a TV plays in YouTube's app.
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_TV, "YouTube"))
        shadowOf(app.packageManager).installPackage(installedApp(MusicService.YOUTUBE_MUSIC.packageName, "YouTube Music"))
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
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(false)
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.phoneFactory = realPhone
        MainActivity.checksForUpdates = ::looksForUpdates
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.milkdropFactory = ::NativeMilkdrop
        MainActivity.soundTapFactory = realSoundTap
        MainActivity.lyricsBusyPauseMs = LYRICS_BUSY_PAUSE_MS
        MainActivity.lookAheadLyrics = true
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(TIMEOUT_MS, condition)

    private fun described(label: String) = composeRule.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private val about get() = string(R.string.lyrics_about_song)
    private val learn get() = string(R.string.lyrics_learn)

    /** The song's words open, with the music app playing them; from here time only moves as the test moves it. */
    private fun openLyrics() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_SONG, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        composeRule.waitForIdle()
        val button = hasText(string(R.string.lyrics_button)) or hasContentDescription(string(R.string.lyrics_button))
        waitUntil { composeRule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(button)[0].performScrollTo().performClick()
        waitUntil { composeRule.onAllNodes(hasText("Demo one", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube", canSeek = true)
        composeRule.waitForIdle()
    }

    private fun passes(ms: Long) {
        composeRule.mainClock.advanceTimeBy(ms)
        composeRule.waitForIdle()
    }

    /** A touch on the song's name side of the screen, where nothing but the screen itself takes it. */
    private fun touch() {
        composeRule.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        passes(1)
    }

    /** The tools gone: let a touch start the wait, then let it run out. */
    private fun awayFromTheTools() {
        touch()
        passes(SHOWN_MS + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
    }

    /** The remote is on one of the bar's tools, whichever it lands on. */
    private fun onTheBar() = listOf(learn, string(R.string.lyrics_study), string(R.string.visuals_show)).any { label ->
        composeRule.onAllNodes(hasContentDescription(label) and isFocused()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun line(text: String) = composeRule.onAllNodes(hasText(text))[0]

    @Test
    fun theInfoAndTheBarShowForFiveSecondsThenFadeOut() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        passes(SHOWN_MS - 500)
        assertTrue(described(about))
        assertTrue(described(learn))
        passes(500 + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
        // The song and the way back stay as they were.
        assertTrue(shown("Demo"))
        assertTrue(described(string(R.string.dismiss_button)))
    }

    @Test
    fun pausedTheyStayAndPlayingAgainTheyGoFiveSecondsLater() {
        phone = Phone.OTHER
        openLyrics()
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube", canSeek = true)
        composeRule.waitForIdle()
        passes(SHOWN_MS + FADE_MS)
        assertTrue(described(about))
        assertTrue(described(learn))
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube", canSeek = true)
        composeRule.waitForIdle()
        passes(SHOWN_MS - 500)
        assertTrue(described(learn))
        passes(500 + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
    }

    @Test
    fun withNoTimeForTheWordsTheyStay() {
        phone = Phone.OTHER
        openLyrics()
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube", canSeek = true, timingKnown = false)
        composeRule.waitForIdle()
        passes(SHOWN_MS + FADE_MS)
        assertTrue(described(about))
        assertTrue(described(learn))
    }

    @Test
    fun wordsWithNoTimingsKeepThemWhilePlaying() {
        phone = Phone.OTHER
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":60,"plainLyrics":"Demo one\nDemo two"}]"""
                else """{"title":"Demo","author_name":"Band"}"""
            )
        }
        openLyrics()
        passes(SHOWN_MS + FADE_MS)
        assertTrue(described(about))
        assertTrue(described(learn))
    }

    @Test
    fun theBarComesAndGoesOverTheWordsWithoutMovingThem() {
        phone = Phone.OTHER
        openLyrics()
        val words = composeRule.onAllNodes(hasScrollAction())[0]
        touch()
        val withBar = words.getUnclippedBoundsInRoot().bottom
        val barTop = composeRule.onNodeWithContentDescription(learn).getUnclippedBoundsInRoot().top
        assertTrue("the words end at $withBar, before the bar at $barTop", withBar > barTop)
        passes(SHOWN_MS + FADE_MS)
        assertEquals(withBar, words.getUnclippedBoundsInRoot().bottom)
    }

    @Test
    fun aMenuOpensOverTheWordsWithoutMovingThem() {
        phone = Phone.OTHER
        openLyrics()
        val words = composeRule.onAllNodes(hasScrollAction())[0]
        touch()
        val before = words.getUnclippedBoundsInRoot()
        composeRule.onNodeWithContentDescription(learn).performClick()
        composeRule.waitForIdle()
        assertEquals(before, words.getUnclippedBoundsInRoot())
    }

    @Test
    fun aTouchBringsThemBackForFiveSecondsAndEachTouchStartsThemAgain() {
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        touch()
        assertTrue(described(about))
        assertTrue(described(learn))
        passes(SHOWN_MS - 1_000)
        touch()
        passes(SHOWN_MS - 1_000)
        assertTrue(described(learn))
        passes(1_000 + FADE_MS)
        assertFalse(described(learn))
    }

    @Test
    fun aLineTappedWhileTheyWereAwayMovesTheMusicThereAndBringsThemBack() {
        // A tap is aimed at its line, so the first one after a pause and play, when they've gone, moves the music too.
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        line("Demo two").performClick()
        passes(1)
        assertEquals(listOf(10_000L), playback.seeks)
        assertTrue(described(learn))
    }

    @Test
    fun aLineHeldWhileTheyWereAwayOpensToStudy() {
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        line("Demo two").performTouchInput { longClick() }
        passes(1)
        assertTrue(shown(string(R.string.lyrics_repeat_line)))
    }

    @Test
    fun aKeyOnATvBringsThemBackAsItGoesDownNotAsItComesUp() {
        openLyrics()
        line("Demo two").requestFocus()
        awayFromTheTools()
        line("Demo two").performKeyInput { keyDown(Key.DirectionDown) }
        passes(1)
        assertTrue(described(learn))
        // Letting go isn't another key to wait for.
        passes(SHOWN_MS - 1_000)
        line("Demo two").performKeyInput { keyUp(Key.DirectionDown) }
        passes(1_000 + FADE_MS)
        assertFalse(described(learn))
    }

    @Test
    fun aKeyOnATvBringsThemBackAndAnySelectKeyOnALineWaitsForTheNext() {
        openLyrics()
        line("Demo two").requestFocus()
        awayFromTheTools()
        line("Demo two").performKeyInput { pressKey(Key.DirectionCenter) }
        passes(1)
        assertTrue(playback.seeks.isEmpty())
        assertTrue(described(about))
        line("Demo two").performKeyInput { pressKey(Key.DirectionCenter) }
        passes(1)
        assertEquals(listOf(10_000L), playback.seeks)
    }

    @Test
    fun theOtherSelectKeysWaitForTheNextToo() {
        openLyrics()
        line("Demo two").requestFocus()
        awayFromTheTools()
        line("Demo two").performKeyInput { pressKey(Key.Enter) }
        awayFromTheTools()
        line("Demo two").performKeyInput { pressKey(Key.NumPadEnter) }
        assertTrue(playback.seeks.isEmpty())
    }

    @Test
    fun aKeyThatIsNotSelectGoesOnToWhatHasTheFocusAsItBringsThemBack() {
        openLyrics()
        line("Demo two").requestFocus()
        awayFromTheTools()
        line("Demo two").performKeyInput { pressKey(Key.DirectionDown) }
        passes(1)
        assertTrue(described(learn))
    }

    @Test
    fun onAPhoneAKeyDoesNothingToThem() {
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        line("Demo two").requestFocus()
        line("Demo two").performKeyInput { pressKey(Key.DirectionDown) }
        passes(1)
        assertFalse(described(learn))
    }

    @Test
    fun theyStayWhileAMenuIsOpen() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.onAllNodes(hasContentDescription(learn))[0].performClick()
        passes(1)
        passes(SHOWN_MS * 3)
        assertTrue(described(about))
        assertTrue(described(learn))
        // Closed, they have their five seconds from the touch that closed it.
        composeRule.onAllNodes(hasContentDescription(learn))[0].performClick()
        passes(SHOWN_MS - 1_000)
        assertTrue(described(learn))
        passes(1_000 + FADE_MS)
        assertFalse(described(learn))
    }

    @Test
    fun theyStayWhileTheWordsAreBeingPutInTime() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync)))[0].performClick()
        passes(1)
        passes(SHOWN_MS * 3)
        assertTrue(described(about))
        assertTrue(described(learn))
        composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync)))[0].performClick()
        passes(SHOWN_MS + FADE_MS + 1_000)
        assertFalse(described(learn))
    }

    @Test
    fun theyStayWhileAScreenReaderIsOn() {
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        // Turned on while the words show, they come back, and go again once it's off.
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        passes(1)
        assertTrue(described(about))
        assertTrue(described(learn))
        passes(SHOWN_MS * 3)
        assertTrue(described(learn))
        // A tap on a line is the line's, as there's no hiding to bring back.
        line("Demo two").performClick()
        passes(1)
        assertEquals(listOf(10_000L), playback.seeks)
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(false)
        passes(SHOWN_MS + FADE_MS)
        assertFalse(described(learn))
    }

    @Test
    fun aFingerPutDownBringsThemBackBeforeItsLifted() {
        phone = Phone.OTHER
        openLyrics()
        awayFromTheTools()
        composeRule.onRoot().performTouchInput { down(Offset(2f, 2f)) }
        passes(1)
        assertTrue(described(learn))
        composeRule.onRoot().performTouchInput { up() }
    }

    @Test
    fun anotherAccessibilityServiceStillLetsThemGo() {
        // E.g. a password manager's, which leaves taps as they are.
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        phone = Phone.OTHER
        openLyrics()
        passes(SHOWN_MS + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
    }

    @Test
    fun withAScreenReaderAlreadyOnTheyNeverGo() {
        shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        openLyrics()
        passes(SHOWN_MS * 3)
        assertTrue(described(about))
        assertTrue(described(learn))
    }

    @Test
    fun onceTheWordsArriveTheRemoteIsOnTheBarsFirstTool() {
        openLyrics()
        waitUntil { composeRule.onAllNodes(hasContentDescription(learn) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theRemoteStartsOnTheBarWhichStillGoesAndLeavesItOnTheWords() {
        openLyrics()
        waitUntil { onTheBar() }
        passes(SHOWN_MS + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
        // Handed to the line being sung, rather than left to wherever the bar's going drops it.
        assertTrue(composeRule.onAllNodes(isFocused() and hasText("Demo ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        // Any key brings them back, and the words had the remote meanwhile, so it's not lost.
        composeRule.onAllNodes(isFocused())[0].performKeyInput { pressKey(Key.DirectionUp) }
        passes(1)
        assertTrue(described(learn))
    }

    @Test
    fun theRemoteOnTheInfoDoesntKeepItEither() {
        openLyrics()
        val info = composeRule.onAllNodes(hasContentDescription(about))[0]
        info.requestFocus()
        passes(SHOWN_MS + FADE_MS)
        assertFalse(described(about))
        assertFalse(described(learn))
        // Handed down to the words, rather than left on the info that's gone.
        assertTrue(composeRule.onAllNodes(isFocused() and hasText("Demo ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        composeRule.onAllNodes(isFocused())[0].performKeyInput { pressKey(Key.DirectionDown) }
        passes(1)
        assertTrue(described(about))
    }

    @Test
    fun eachKeyOnTheBarKeepsIt() {
        openLyrics()
        waitUntil { onTheBar() }
        repeat(3) {
            passes(SHOWN_MS - 1_000)
            composeRule.onAllNodes(isFocused())[0].performKeyInput { pressKey(Key.DirectionLeft) }
            passes(1)
        }
        assertTrue(described(learn))
    }

    @Test
    fun aHiddenBarHoldsNoFocusAndRightFromALineBringsItBackWithTheFocus() {
        openLyrics()
        line("Demo two").requestFocus()
        awayFromTheTools()
        // Nothing to hold it, and nowhere to jump to.
        assertFalse(described(learn))
        line("Demo two").assertIsFocused()
        line("Demo two").performKeyInput { pressKey(Key.DirectionRight) }
        passes(1)
        assertTrue(onTheBar())
        line("Demo two").assertIsNotFocused()
    }

    @Test
    fun rightFromALineGoesToTheBarWhileItShows() {
        openLyrics()
        waitUntil { onTheBar() }
        touch()
        line("Demo two").requestFocus()
        line("Demo two").performKeyInput { pressKey(Key.DirectionRight) }
        passes(1)
        assertTrue(onTheBar())
    }

    @Test
    fun onAPhoneRightFromALineLeavesTheBarAlone() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        line("Demo two").requestFocus()
        line("Demo two").performKeyInput { pressKey(Key.DirectionRight) }
        passes(1)
        composeRule.onAllNodes(hasContentDescription(learn))[0].assertIsNotFocused()
    }

    private val offer get() = string(R.string.auto_report_offer)

    private fun offers() = composeRule.onAllNodes(hasText(offer)).fetchSemanticsNodes().size

    private fun model() = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]

    private fun yes() = composeRule.onAllNodes(hasText(string(R.string.auto_report_yes)))[0]

    private fun notNow() = composeRule.onAllNodes(hasContentDescription(string(R.string.auto_report_not_now)))[0]

    private fun startSync() {
        touch()
        composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync)))[0].performClick()
        passes(1)
    }

    /** The sync tool on, then [fix] done with it, then the tool off again and the bar left to go. */
    private fun fixedByHand(fix: () -> Unit) {
        startSync()
        fix()
        passes(1)
        composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync_done)))[0].performClick()
        passes(SHOWN_MS + FADE_MS + 1_000)
        assertFalse(described(learn))
    }

    @Test
    fun aLineCannotBeTimedWhileThePlayerIsWaitingForTheNewSongsPosition() {
        phone = Phone.OTHER
        openLyrics()
        startSync()
        fun lineAction() = line("Demo two").fetchSemanticsNode().config[SemanticsActions.OnClick].label
        fun tapWhileWaiting() {
            line("Demo two").performClick()
            passes(1)
            assertFalse(shown(string(R.string.lyrics_save_line)))
            assertTrue(described(string(R.string.lyrics_sync_done)))
            assertEquals(10_000L, model().uiState.lyricLines[1].timeMs)
            assertEquals(null, lineAction())
        }
        waitUntil { lineAction() == string(R.string.lyrics_sync_line) }
        val waiting = waitingForPosition()
        playback.playing.value = waiting
        waitUntil { model().uiState.following == waiting }
        tapWhileWaiting()
        // The timing tools stay open across an ad, but an ad's zero is not the song's position either.
        playback.playing.value = waiting.copy(timingKnown = true, loading = false, ad = true)
        waitUntil { model().uiState.following?.ad == true }
        tapWhileWaiting()
        playback.playing.value = waiting.copy(timingKnown = true, loading = false)
        waitUntil { lineAction() == string(R.string.lyrics_sync_line) }
        line("Demo two").performClick()
        composeRule.waitForIdle()
        assertEquals(0L, model().uiState.lyricLines[1].timeMs)
        assertTrue(playback.seeks.isEmpty())
    }

    @Test
    fun holdingALineStillOpensItToStudyWhileTimingWaitsForThePlayer() {
        phone = Phone.OTHER
        openLyrics()
        startSync()
        val waiting = waitingForPosition()
        playback.playing.value = waiting
        waitUntil { model().uiState.following == waiting }
        line("Demo two").performTouchInput { longClick() }
        passes(1)
        assertTrue(shown(string(R.string.lyrics_save_line)))
    }

    private fun waitingForPosition() =
        Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true, timingKnown = false, loading = true)

    @Test
    fun losingThePlayerDuringAnAdLeavesNoSongPositionToSave() {
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        val words = model().uiState.lyricLines
        val ad = waitingForPosition().copy(timingKnown = true, loading = false, ad = true)
        playback.playing.value = ad
        waitUntil { model().uiState.following?.ad == true }
        playback.playing.value = null
        waitUntil { model().uiState.following?.app == null }
        assertNull(model().uiState.following)
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs()).load(song, words))
    }

    @Test
    fun aSyncTapAlreadyOnItsWayCannotSaveTheWaitingClockAsZero() {
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        val words = model().uiState.lyricLines
        val store = LyricsSyncStore(prefs())
        val waiting = waitingForPosition()
        playback.playing.value = waiting
        waitUntil { model().uiState.following == waiting }
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(emptyList<SyncPoint>(), store.load(song, words))
        assertFalse(store.byHand(song, words))
        assertEquals(words, model().uiState.lyricLines)
        assertEquals(0, offers())
        // Losing the app before its clock arrived cannot make the waiting zero a real pause.
        playback.playing.value = null
        waitUntil { model().uiState.following?.app == null }
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(emptyList<SyncPoint>(), store.load(song, words))
        playback.playing.value = waiting.copy(timingKnown = true, loading = false)
        waitUntil { model().uiState.following?.timingKnown == true }
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(listOf(SyncPoint(10_000, 0)), store.load(song, words))
    }

    @Test
    fun aCorrectionKeptForAVideoCannotGiveItAPositionWhileItIsLoading() {
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        val before = model().uiState.lyricLines
        playback.playing.value = waitingForPosition().copy(video = true)
        waitUntil { model().uiState.following?.loading == true }
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(before, model().uiState.lyricLines)
        assertFalse(checkNotNull(model().uiState.following).timingKnown)
    }

    @Test
    fun aVideoWithItsOwnPositionCanStillBePutInTimeByHand() {
        openLyrics()
        playback.playing.value = Following(PlaybackClock(12_000, SystemClock.elapsedRealtime(), playing = false),
            "Video", canSeek = true, video = true)
        waitUntil { model().uiState.following?.timingKnown == false }
        composeRule.runOnIdle { model().syncLine(1) }
        assertEquals(12_000L, model().uiState.lyricLines[1].timeMs)
        assertTrue(model().uiState.lyricsSynced)
    }

    @Test
    fun theFirstTapCanStillPlaceALineOnARadioStream() {
        phone = Phone.OTHER
        openLyrics()
        playback.playing.value = Following(PlaybackClock(364_000, SystemClock.elapsedRealtime(), playing = false),
            "VRadio", canSeek = false, appPackage = "com.ilv.vradio")
        waitUntil { model().uiState.following?.timingKnown == false }
        startSync()
        waitUntil { shown(string(R.string.lyrics_sync_hint)) }
        line("Demo two").performClick()
        waitUntil { model().uiState.following?.timingKnown == true }
        assertEquals(10_000L, model().uiState.following?.clock?.positionMs)
        assertFalse(model().uiState.lyricsSynced)
    }

    @Test
    fun aLineTappedIntoTimeKeepsItsOfferOnScreenAfterTheBarGoes() {
        phone = Phone.OTHER
        openLyrics()
        fixedByHand { line("Demo two").performClick() }
        assertEquals(1, offers())
        // Answered where it is, it goes, and the bar stays away.
        yes().performClick()
        passes(1)
        assertEquals(0, offers())
        assertEquals(true, prefs().getBoolean("auto_reports", false))
    }

    @Test
    fun allTheWordsMovedByTheArrowsKeepTheOfferOnScreenAfterTheBarGoes() {
        phone = Phone.OTHER
        openLyrics()
        fixedByHand { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync_later)))[0].performClick() }
        assertEquals(1, offers())
        // The bar coming back for a touch brings no second one.
        touch()
        assertTrue(described(learn))
        assertEquals(1, offers())
    }

    @Test
    fun theOfferIsAskedOnceInOnePlaceAsTheBarComesAndGoes() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        val top = composeRule.onAllNodes(hasText(offer))[0].getUnclippedBoundsInRoot().top
        assertEquals(1, offers())
        passes(SHOWN_MS - 1_000)
        assertEquals(1, offers())
        passes(1_000 + FADE_MS)
        // The bar is gone and the offer didn't move for it, which would put it under a finger.
        assertFalse(described(learn))
        assertEquals(1, offers())
        assertEquals(top, composeRule.onAllNodes(hasText(offer))[0].getUnclippedBoundsInRoot().top)
        touch()
        assertEquals(1, offers())
        assertEquals(top, composeRule.onAllNodes(hasText(offer))[0].getUnclippedBoundsInRoot().top)
    }

    @Test
    fun theOfferComingInDoesntMoveTheBarsTools() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        val before = composeRule.onAllNodes(hasContentDescription(learn))[0].getUnclippedBoundsInRoot()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        assertEquals(1, offers())
        assertEquals(before, composeRule.onAllNodes(hasContentDescription(learn))[0].getUnclippedBoundsInRoot())
        // Over the bar, not over where its tools are.
        assertTrue(composeRule.onAllNodes(hasText(offer))[0].getUnclippedBoundsInRoot().bottom <= before.top)
    }

    @Test
    fun theOfferStaysWhileTheWordsAreSeenAndGoesWhenTheyAreLeft() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(SHOWN_MS * 4)
        assertEquals(1, offers())
        composeRule.runOnIdle { model().dismissLyrics() }
        passes(1)
        assertEquals(0, offers())
    }

    @Test
    fun theOfferWaitsWhileAMenuIsOpenSoItDoesntPushItUpUnderAFinger() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        composeRule.onAllNodes(hasContentDescription(learn))[0].performClick()
        passes(1)
        assertEquals(0, offers())
        // The menu closed, it's there, as it was.
        composeRule.onAllNodes(hasContentDescription(learn))[0].performClick()
        passes(1)
        assertEquals(1, offers())
    }

    @Test
    fun theOfferTakesNoTapAsItComesInSoOneAimedAtTheBarNeverLandsOnYes() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.runOnIdle { model().nudgeSync(500) }
        // The clock moves only as told from here: left to run on by itself, it goes on for as long as
        // the screen has something else to draw, and the offer would be taking taps by then.
        composeRule.mainClock.autoAdvance = false
        var frames = 0
        while (offers() == 0 && frames++ < 500) {
            composeRule.mainClock.advanceTimeByFrame()
            Thread.sleep(2)
        }
        composeRule.mainClock.advanceTimeBy(300)
        yes().performClick()
        notNow().performClick()
        composeRule.mainClock.autoAdvance = true
        passes(1)
        assertEquals(1, offers())
        assertFalse(prefs().contains("auto_reports"))
        assertEquals(0, prefs().getInt("auto_reports_closes", 0))
        // Once it's in, it takes them.
        passes(OFFER_ARMED_MS)
        yes().performClick()
        passes(1)
        assertEquals(0, offers())
        assertEquals(true, prefs().getBoolean("auto_reports", false))
    }

    @Test
    fun theOfferClosedIsNotNowAndSavesNoAnswer() {
        phone = Phone.OTHER
        openLyrics()
        touch()
        composeRule.runOnIdle { model().nudgeSync(500) }
        // Its wait starts in the frame it comes in, which the first pass is.
        passes(1)
        passes(OFFER_ARMED_MS)
        notNow().performClick()
        passes(1)
        assertEquals(0, offers())
        assertFalse(prefs().contains("auto_reports"))
        assertEquals(1, prefs().getInt("auto_reports_closes", 0))
    }

    @Test
    fun theOfferOverTheBiggestFontStillShowsItsWordsAndButtonsAboveTheBar() {
        phone = Phone.OTHER
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        try {
            openLyrics()
            touch()
            composeRule.runOnIdle { model().nudgeSync(500) }
            passes(OFFER_ARMED_MS)
            val root = composeRule.onRoot().getUnclippedBoundsInRoot()
            val box = composeRule.onAllNodes(hasText(offer))[0]
            box.assertIsDisplayed()
            yes().assertIsDisplayed()
            notNow().assertIsDisplayed()
            val bounds = box.getUnclippedBoundsInRoot()
            val bar = composeRule.onAllNodes(hasContentDescription(learn))[0].getUnclippedBoundsInRoot()
            assertTrue("$bounds is over the bar at $bar", bounds.bottom <= bar.top)
            assertTrue("$bounds is wider than the screen $root", bounds.left >= 0.dp && bounds.right <= root.right)
            // The words keep most of the screen.
            assertTrue("$bounds takes too much of $root", bounds.bottom - bounds.top <= (root.bottom - root.top) / 4)
            // The buttons are under the words, not squeezed beside them.
            assertTrue(yes().getUnclippedBoundsInRoot().top >= bounds.top + 1.dp)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun theOfferAtTheLargestFontThatFitsKeepsItsButtonsBesideItsWords() {
        phone = Phone.OTHER
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            openLyrics()
            touch()
            composeRule.runOnIdle { model().nudgeSync(500) }
            passes(OFFER_ARMED_MS)
            val words = composeRule.onAllNodes(hasText(offer))[0].getUnclippedBoundsInRoot()
            val button = yes().getUnclippedBoundsInRoot()
            assertTrue("$button is under $words, not beside it", button.top < words.bottom && button.left >= words.right)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun theOfferInGermanOverTheBiggestFontFitsAboveTheBarAndTakesLittleOfTheWords() {
        phone = Phone.OTHER
        org.robolectric.RuntimeEnvironment.setQualifiers("+de")
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        try {
            openLyrics()
            touch()
            composeRule.runOnIdle { model().nudgeSync(500) }
            passes(OFFER_ARMED_MS)
            val words = string(R.string.auto_report_offer)
            assertTrue(words, words.startsWith("Probleme"))
            val root = composeRule.onRoot().getUnclippedBoundsInRoot()
            val box = composeRule.onAllNodes(hasText(words))[0]
            box.assertIsDisplayed()
            val bounds = box.getUnclippedBoundsInRoot()
            val bar = composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_learn)))[0].getUnclippedBoundsInRoot()
            assertTrue("$bounds is over the bar at $bar", bounds.bottom <= bar.top)
            assertTrue("$bounds is wider than the screen $root", bounds.left >= 0.dp && bounds.right <= root.right)
            assertTrue("$bounds takes too much of $root", bounds.bottom - bounds.top <= (root.bottom - root.top) / 4)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun puttingTheWordsInTimeInGermanOverTheBiggestFontKeepsItsHintReadableAndSmall() = germanTimingHint()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun puttingTheWordsInTimeInGermanFitsWithAndroidsFontMeasurements() = germanTimingHint()

    private fun germanTimingHint() {
        phone = Phone.OTHER
        org.robolectric.RuntimeEnvironment.setQualifiers("+de-w411dp-h914dp")
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        try {
            openLyrics()
            touch()
            composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_sync)))[0].performClick()
            // Once a line was moved, Reset joins its tools, the widest they get.
            composeRule.runOnIdle { model().nudgeSync(500) }
            composeRule.waitForIdle()
            val root = composeRule.onRoot().getUnclippedBoundsInRoot()
            val hint = composeRule.onAllNodes(hasText(string(R.string.lyrics_sync_hint)))[0].getUnclippedBoundsInRoot()
            val reset = composeRule.onAllNodes(hasText(string(R.string.lyrics_sync_reset)))[0].getUnclippedBoundsInRoot()
            // Squeezed beside its tools, the hint went down a letter a line and over every word on the screen.
            assertTrue("$hint is too narrow to read", hint.right - hint.left >= (root.right - root.left) / 2)
            assertTrue("$hint takes too much of $root", hint.bottom - hint.top <= (root.bottom - root.top) / 4)
            assertTrue("$reset is beside $hint, not under it", reset.top >= hint.bottom)
            // At the largest type that keeps it beside its tools, it still reads.
            org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
            composeRule.waitForIdle()
            val beside = composeRule.onAllNodes(hasText(string(R.string.lyrics_sync_hint)))[0].getUnclippedBoundsInRoot()
            assertTrue("$beside is too narrow to read", beside.right - beside.left >= (root.right - root.left) / 3)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun onATvTheOfferTakesNoFocusAndAnsweringLeavesTheRemoteOnTheBar() {
        openLyrics()
        waitUntil { onTheBar() }
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        assertEquals(1, offers())
        // Not pulled off where the remote was: it's on the bar, where the song's other tools are.
        assertTrue(onTheBar())
        // Up from the bar reaches the offer, and its button answers.
        composeRule.onAllNodes(isFocused())[0].performKeyInput { pressKey(Key.DirectionUp) }
        passes(OFFER_ARMED_MS)
        assertFalse(onTheBar())
        composeRule.onAllNodes(isFocused())[0].performKeyInput { pressKey(Key.DirectionCenter) }
        passes(1)
        assertEquals(0, offers())
        // The remote goes back to the bar, not nowhere.
        assertTrue(onTheBar())
    }

    @Test
    fun onATvTheOfferComingInLeavesTheRemoteOnTheLineItWasOn() {
        openLyrics()
        waitUntil { onTheBar() }
        line("Demo two").requestFocus()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        assertEquals(1, offers())
        line("Demo two").assertIsFocused()
    }

    @Test
    fun onATvTheOfferAnsweredWhileTheRemoteIsOnALineLeavesItThere() {
        openLyrics()
        waitUntil { onTheBar() }
        line("Demo two").requestFocus()
        composeRule.runOnIdle { model().nudgeSync(500) }
        passes(1)
        passes(OFFER_ARMED_MS)
        notNow().performClick()
        passes(1)
        assertEquals(0, offers())
        // The bar takes the remote only from the offer, never from the words.
        assertFalse(onTheBar())
        line("Demo two").assertIsFocused()
    }

    @Test
    fun onATvWhileTheBarIsAwayTheOfferStaysAndAKeyBringsTheBarBackWithTheRemote() {
        openLyrics()
        line("Demo two").requestFocus()
        composeRule.runOnIdle { model().nudgeSync(500) }
        awayFromTheTools()
        assertEquals(1, offers())
        line("Demo two").assertIsFocused()
        line("Demo two").performKeyInput { pressKey(Key.DirectionRight) }
        passes(1)
        assertTrue(onTheBar())
        assertEquals(1, offers())
    }

    @Test
    fun onATvTheRemoteGoesBackToStudyFromPracticeOnlyUntilItsUsedOnTheWords() {
        prefs().edit().putString("saved_lines", """[{"text":"Demo one","translation":"Demo uno","title":"Demo","artist":"Band","interval":3,"due":1}]""").commit()
        openLyrics()
        val study = composeRule.onNode(hasContentDescription(string(R.string.lyrics_study)))
        study.performClick()
        composeRule.onAllNodes(hasText(string(R.string.practice_song)))[0].performClick()
        waitUntil { composeRule.onAllNodes(hasText("Demo two")).fetchSemanticsNodes().isEmpty() }
        composeRule.runOnIdle { checkNotNull(controller) { "Expected controller to be non-null" }.get().onBackPressedDispatcher.onBackPressed() }
        waitUntil { composeRule.onAllNodes(hasText("Demo two")).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { runCatching { study.assertIsFocused() }.isSuccess }
        // Used on the words since, the remote is sent to the bar's first tool again, as before Practice.
        line("Demo two").requestFocus()
        awayFromTheTools()
        line("Demo two").performKeyInput { pressKey(Key.DirectionRight) }
        passes(1)
        assertTrue(onTheBar())
        study.assertIsNotFocused()
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SHOWN_MS = 5_000L
        /** The offer takes no tap for 500 ms from the frame it first shows, so a frame more. */
        const val OFFER_ARMED_MS = 600L
        const val FADE_MS = 500L
    }
}

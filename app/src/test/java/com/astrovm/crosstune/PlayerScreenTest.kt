package com.astrovm.crosstune

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h2000dp")
class PlayerScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun timesReadAsAClockDoes() {
        assertEquals("0:00", clockText(0))
        assertEquals("0:00", clockText(-500))
        assertEquals("0:09", clockText(9_999))
        assertEquals("3:07", clockText(187_000))
        assertEquals("59:59", clockText(3_599_000))
        assertEquals("1:02:07", clockText(3_727_000))
    }

    @Test
    fun waitingForTheAppNamesItAsPlayDoesAPatchedBuildByItsOwnName() {
        player(following = { null })
        fun waits(app: String?) = showing { it.copy(player = it.player?.copy(app = app)) }
        fun waitsFor(name: String) = compose.onNodeWithText(context.getString(R.string.player_waiting, name)).assertIsDisplayed()
        waits(MusicService.YOUTUBE_MUSIC.packageName)
        waitsFor("YouTube Music")
        // A build patched from it, by the name Android gives it, with a word when that's the service's own (Issue #1123).
        val morphe = "app.morphe.android.apps.youtube.music"
        shadowOf(context.packageManager).installPackage(installedApp(morphe, "YT Music Morphe"))
        waits(morphe)
        waitsFor("YT Music Morphe")
        // An app that's no service's: nothing to wait for by name.
        waits("com.example.player")
        none(hasText(context.getString(R.string.player_waiting, ""), substring = true))
    }

    @Test
    fun withoutAccessToFollowAppsItOffersItAndSpinsWhileOneTapAllowsIt() {
        var allowed = 0
        player(ScreenActions(onAllowFollowing = { allowed++ }))
        showing { it.copy(canFollowApps = false) }
        val turnOn = compose.onNodeWithText(context.getString(R.string.follow_turn_on))
        turnOn.performClick()
        assertEquals(1, allowed)
        fun spins() = compose.onAllNodes(asked, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        assertTrue(!spins())
        showing { it.copy(fixingInOneTap = OneTapFix.FOLLOW) }
        turnOn.assertIsNotEnabled()
        assertTrue(spins())
    }

    @Test
    fun shuffleSitsLeftOfPreviousAsMusicAppsHaveIt() {
        compose.setContent {
            val following = Following(PlaybackClock(30_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000, shuffle = false)
            CrosstuneTheme { PlayerScreen(UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following)), ScreenActions()) }
        }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun bounds(name: Int) = compose.onNodeWithContentDescription(context.getString(name)).fetchSemanticsNode().boundsInRoot
        val shuffle = bounds(R.string.player_shuffle)
        val previous = bounds(R.string.lyrics_previous_song)
        assertTrue("Shuffle isn't left of previous: $shuffle, $previous", shuffle.right <= previous.left)
        assertEquals(previous.center.y, shuffle.center.y, 1f)
    }

    @Test
    fun shuffleOnHasADotUnderItAndNoBox() {
        var shuffles by mutableStateOf(false)
        compose.setContent {
            val following = Following(PlaybackClock(30_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000, shuffle = shuffles)
            CrosstuneTheme { PlayerScreen(UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following)), ScreenActions()) }
        }
        val name = ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.player_shuffle)
        val dp = compose.density.density
        // How much of a band of the button, [from] to [to] dp down it, is drawn on: its pixels far from
        // its edge on the same row, which is the ground behind it, as that fades from top to bottom.
        fun inked(from: Int, to: Int): Int {
            val bounds = compose.onNodeWithContentDescription(name).fetchSemanticsNode().boundsInRoot
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val xs = bounds.left.toInt() until bounds.right.toInt()
            val ys = (bounds.top + from * dp).toInt() until (bounds.top + to * dp).toInt()
            fun light(pixel: Int) = android.graphics.Color.red(pixel) + android.graphics.Color.green(pixel) + android.graphics.Color.blue(pixel)
            return ys.sumOf { y -> xs.count { x -> kotlin.math.abs(light(image.getPixel(x, y)) - light(image.getPixel(xs.first, y))) > 150 } }
        }
        // Over the icon, and under it, where the dot goes.
        val above = 0 to 10
        val under = 37 to 46
        assertTrue("Shuffle icon is not drawn", inked(12, 36) > 0)
        assertEquals(0, inked(under.first, under.second))
        shuffles = true
        compose.waitForIdle()
        assertTrue("Shuffle on has no dot under it", inked(under.first, under.second) > 0)
        assertEquals("Shuffle on is boxed in", 0, inked(above.first, above.second))
    }

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private var shown by mutableStateOf(UiState())

    private lateinit var inputModes: InputModeManager

    private lateinit var back: OnBackPressedDispatcher

    /** The player on "Song" by "Band", paused 25 seconds into its 200, followed as [following] has it on top of that. */
    private fun player(actions: ScreenActions = ScreenActions(), following: (Following) -> Following? = { it }) {
        val paused = Following(PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000)
        shown = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following(paused)))
        compose.setContent {
            inputModes = LocalInputModeManager.current
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current) { "Expected LocalOnBackPressedDispatcherOwner.current to be non-null" }.onBackPressedDispatcher
            CrosstuneTheme { PlayerScreen(shown, actions) }
        }
    }

    private fun showing(change: (UiState) -> UiState) {
        shown = change(shown)
        compose.waitForIdle()
    }

    private fun none(matcher: SemanticsMatcher) = assertTrue(compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty())

    /** A song tapped up next, on its way. */
    private val asked = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)

    private val putsAway = SemanticsMatcher("puts what plays next away") { it.config.getOrNull(SemanticsActions.OnClick)?.label == context.getString(R.string.dismiss_button) }

    /** What plays next's handle, which puts it away, rather than the player's own button that does. */
    private val handle = putsAway and hasContentDescription(context.getString(R.string.dismiss_button))

    /** The cover, small beside the song's name while what plays next is open. */
    private val smallCover = putsAway and SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription)

    @Test
    fun repeatSitsRightOfNextAndSaysHowItRepeats() {
        var repeats = 0
        player(ScreenActions(onPlayerRepeat = { repeats++ })) { it.copy(repeat = Repeat.OFF) }
        val name = context.getString(R.string.player_repeat)
        fun bounds(text: String) = compose.onNodeWithContentDescription(text).fetchSemanticsNode().boundsInRoot
        val next = bounds(context.getString(R.string.lyrics_next_song))
        assertTrue(next.right <= bounds(name).left)
        assertEquals(next.center.y, bounds(name).center.y, 1f)
        compose.onNodeWithContentDescription(name).assertIsOff().performClick()
        assertEquals(1, repeats)
        // On, it says which way, as the icon draws it.
        val how = { text: String -> SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text) }
        none(how(context.getString(R.string.player_repeat_all)))
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(repeat = Repeat.ALL))) }
        compose.onNode(hasContentDescription(name) and how(context.getString(R.string.player_repeat_all))).assertIsOn()
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(repeat = Repeat.ONE))) }
        compose.onNode(hasContentDescription(name) and how(context.getString(R.string.player_repeat_one))).assertIsOn()
        // An app that doesn't say has none.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(repeat = null))) }
        none(hasContentDescription(name))
    }

    @Test
    fun aSwipeOnTheCoverSkipsWhereTheAppCanGo() {
        val skips = mutableListOf<Boolean>()
        player(ScreenActions(onPlayerSkip = { skips += it })) { it.copy(canSkipNext = true) }
        val cover = compose.onNodeWithTag(PLAYER_COVER_TAG)
        // Left for the next song.
        cover.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(listOf(true), skips)
        // Right for the one before, which the app can't go to yet.
        cover.performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf(true), skips)
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(canSkipPrevious = true))) }
        cover.performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf(true, false), skips)
        // A short one is only a touch.
        cover.performTouchInput { swipeLeft(startX = centerX, endX = centerX - width * 0.1f) }
        compose.waitForIdle()
        assertEquals(listOf(true, false), skips)
    }

    @Test
    fun theLikeIsTheAppsOwnAsItNamesAndDrawsIt() {
        var likes = 0
        // Drawn with the app's own drawing; here Crosstune's, as the test has no other app's.
        player(ScreenActions(onPlayerLike = { likes++ })) { it.copy(appPackage = context.packageName, like = AppAction("thumbs_up_action", "Like", R.drawable.ic_bedtime)) }
        val own = compose.onNodeWithContentDescription("Like").captureToImage().asAndroidBitmap()
        compose.onNodeWithContentDescription("Like").performClick()
        assertEquals(1, likes)
        // An app whose drawing can't be had gets a thumb up, still named as the app names it.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(appPackage = "com.example.gone", like = AppAction("thumbs_up_action", "Gefällt mir", 1)))) }
        assertFalse(own.sameAs(compose.onNodeWithContentDescription("Gefällt mir").captureToImage().asAndroidBitmap()))
        compose.onNodeWithContentDescription("Gefällt mir").performClick()
        assertEquals(2, likes)
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(like = null))) }
        none(hasContentDescription("Gefällt mir"))
    }

    @Test
    fun theListItPlaysFromOpensWhatPlaysNext() {
        val played = mutableListOf<Pair<Long, Int>>()
        val later = mutableListOf<Int>()
        val covers = mutableListOf<String>()
        player(ScreenActions(onPlayerPlayQueued = { id, session -> played += id to session }, onPlayerPlayLater = { later += it }, loadArtwork = { covers += it; null })) {
            it.copy(from = "Road trip", upNext = listOf(Queued("Next Song", "Next Band", 7, art = "https://example.com/next.jpg"), Queued("Later Song", "")), session = 42)
        }
        val upNext = context.getString(R.string.player_up_next)
        compose.onNodeWithContentDescription("$upNext, Road trip").performClick()
        compose.waitForIdle()
        // Named over its songs, rather than up top, with the song playing first.
        compose.onNodeWithText(context.getString(R.string.player_playing_from)).assertExists()
        assertEquals(1, compose.onAllNodes(hasText("Road trip"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(2, compose.onAllNodes(hasText("Song"), useUnmergedTree = true).fetchSemanticsNodes().size)
        // Each with its artist, when it has one, and its cover.
        compose.onNodeWithText("Next Band", useUnmergedTree = true).assertExists()
        assertTrue("https://example.com/next.jpg" in covers)
        // A song the app has plays at a tap, the list staying open, with it on its way till it plays.
        none(asked)
        compose.onNodeWithText("Next Song").performClick()
        compose.waitForIdle()
        assertEquals(listOf(7L to 42), played)
        compose.onNodeWithText("Next Song").assertExists()
        compose.onNode(asked).assertExists()
        // Never played, it stops saying so after a while.
        compose.mainClock.advanceTimeBy(15_000)
        compose.waitForIdle()
        none(asked)
        // One still to ask for plays the list on from there.
        compose.onNodeWithText("Later Song").performClick()
        assertEquals(listOf(1), later)
        // Its handle puts it away, as does the small cover, and Back.
        compose.onNode(handle).performClick()
        compose.waitForIdle()
        none(hasText("Later Song"))
        compose.onNodeWithContentDescription("$upNext, Road trip").performClick()
        compose.waitForIdle()
        compose.onNode(smallCover).performClick()
        compose.waitForIdle()
        none(hasText("Later Song"))
        compose.onNodeWithContentDescription("$upNext, Road trip").performClick()
        compose.waitForIdle()
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        none(hasText("Later Song"))
        // Not played from a list, it's only what's next.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(from = null))) }
        compose.onNodeWithContentDescription(upNext).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(upNext).assertExists()
        none(hasText(context.getString(R.string.player_playing_from)))
        compose.onNode(handle).performClick()
        compose.waitForIdle()
        // Played from a list, with nothing after it, it's only the list's name and the song playing.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(from = "Road trip", upNext = emptyList()))) }
        compose.onNodeWithContentDescription("$upNext, Road trip").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.player_playing_from)).assertExists()
        compose.onNode(handle).performClick()
        compose.waitForIdle()
        // With nothing after it, there's nothing to open.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(from = null))) }
        none(hasContentDescription(upNext))
        // Gone with the list while open, it stays gone once there's another.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(upNext = listOf(Queued("Next Song", "Band", 7))))) }
        compose.onNodeWithContentDescription(upNext).performClick()
        compose.waitForIdle()
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(upNext = emptyList()))) }
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(upNext = listOf(Queued("Next Song", "Band", 7))))) }
        none(hasText("Next Song"))
    }

    @Test
    fun whatPlaysNextStaysOpenFromOneSongToTheNext() {
        player { it.copy(upNext = listOf(Queued("Next Song", "Band", 7))) }
        val upNext = context.getString(R.string.player_up_next)
        compose.onNodeWithContentDescription(upNext).performClick()
        compose.waitForIdle()
        val following = checkNotNull(checkNotNull(shown.player) { "Expected shown.player to be non-null" }.following) { "Expected shown.player.following to be non-null" }
        // Between them, the app says nothing for a moment.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(song = MusicMetadata("Next Song", "Band"), following = null)) }
        compose.onNodeWithText(upNext).assertExists()
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = following.copy(upNext = listOf(Queued("After", "Band", 8))))) }
        compose.onNodeWithText("After").assertExists()
        // Saying nothing on, there's nothing up next.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = null)) }
        compose.mainClock.advanceTimeBy(1_900)
        compose.onNodeWithText("After").assertExists()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        none(hasText("After"))
        // Gone with the list, it stays gone, rather than open again over the next one.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = following.copy(upNext = listOf(Queued("Again", "Band", 9))))) }
        compose.onNodeWithContentDescription(upNext).assertExists()
        none(hasText("Again"))
    }

    @Test
    fun aReadOnlyStationForgetsTheQueueEvenIfTheNextPlayerHasNotStartedFollowing() {
        player { it.copy(upNext = listOf(Queued("Old queued song", "Band", 7))) }
        val upNext = context.getString(R.string.player_up_next)
        compose.onNodeWithContentDescription(upNext).performClick()
        compose.onNodeWithText("Old queued song").assertExists()

        showing {
            it.copy(player = PlayerState(MusicMetadata("Blue 100.7 FM", ""), RadioNotice.PACKAGE, songless = true, stationAppLabel = "Simple Radio"))
        }
        compose.onNodeWithContentDescription(context.getString(R.string.open_app_button, "Simple Radio")).assertExists()
        none(hasContentDescription(upNext))
        none(hasText("Old queued song"))

        // The next player may replace the station before the screen sees it close. Its app has not reported a queue yet.
        showing { it.copy(player = PlayerState(MusicMetadata("Another song", "Band"), null)) }
        none(hasContentDescription(upNext))
    }

    @Test
    fun pulledDownWhatPlaysNextFollowsTheFingerThenGoesAwayOrBack() {
        player { it.copy(from = "Road trip", upNext = listOf(Queued("Next Song", "Band", 7), Queued("Later Song", ""))) }
        val upNext = context.getString(R.string.player_up_next)
        val open = { compose.onNodeWithContentDescription("$upNext, Road trip").performClick(); compose.waitForIdle() }
        val name = compose.onNodeWithText(context.getString(R.string.player_playing_from))
        fun top() = compose.onNodeWithText("Next Song").fetchSemanticsNode().boundsInRoot.top
        // The list's name up top only shows as it goes, so it's on its way while there's two.
        fun going() = compose.onAllNodes(hasText("Road trip"), useUnmergedTree = true).fetchSemanticsNodes().size == 2
        open()
        val opened = top()
        // Held down by its name, it goes down with the finger, and the player with it.
        name.performTouchInput { down(center); moveBy(Offset(0f, 300f)) }
        compose.waitForIdle()
        assertTrue("It didn't follow the finger: ${top()}, against $opened", top() > opened + 50f)
        assertTrue(going())
        // Back up, it comes back up, and let go there, it stays.
        name.performTouchInput { moveBy(Offset(0f, -300f)); up() }
        compose.waitForIdle()
        assertEquals(opened, top(), 1f)
        assertTrue(!going())
        // Let go a little way down, slowly, it goes back.
        name.performTouchInput { swipeDown(startY = centerY, endY = centerY + 100f, durationMillis = 2_000) }
        compose.waitForIdle()
        assertEquals(opened, top(), 1f)
        // Far enough down, it carries on, however slow.
        name.performTouchInput { swipeDown(startY = centerY, endY = centerY + 900f, durationMillis = 6_000) }
        compose.waitForIdle()
        none(hasText("Next Song"))
        // Flicked down, it goes however little it moved.
        open()
        name.performTouchInput { swipeDown(startY = centerY, endY = centerY + 100f, durationMillis = 50) }
        compose.waitForIdle()
        none(hasText("Next Song"))
        // Down past the top of its songs, it's pulled too.
        open()
        compose.onNodeWithText("Next Song").performTouchInput { down(center); moveBy(Offset(0f, 300f)) }
        compose.waitForIdle()
        assertTrue(going())
        compose.onNodeWithText("Next Song").performTouchInput { moveBy(Offset(0f, 600f)); up() }
        compose.waitForIdle()
        none(hasText("Next Song"))
        // And pushed back up there, the songs have the finger again.
        open()
        compose.onNodeWithText("Next Song").performTouchInput { down(center); moveBy(Offset(0f, 200f)); moveBy(Offset(0f, -400f)); up() }
        compose.waitForIdle()
        assertEquals(opened, top(), 1f)
    }

    @Test
    fun aSwipeBackPutsWhatPlaysNextAwayAsItGoes() {
        player { it.copy(from = "Road trip", upNext = listOf(Queued("Next Song", "Band", 7))) }
        compose.onNodeWithContentDescription("${context.getString(R.string.player_up_next)}, Road trip").performClick()
        compose.waitForIdle()
        fun top() = compose.onNodeWithText("Next Song").fetchSemanticsNode().boundsInRoot.top
        val opened = top()
        fun swipe(progress: Float) = compose.runOnIdle { back.dispatchOnBackProgressed(BackEventCompat(10f, 500f, progress, BackEventCompat.EDGE_LEFT)) }
        compose.runOnIdle { back.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
        swipe(0.5f)
        compose.waitForIdle()
        assertTrue("It didn't follow the swipe: ${top()}, against $opened", top() > opened + 50f)
        // Taken back, it's back where it was, open.
        compose.runOnIdle { back.dispatchOnBackCancelled() }
        compose.waitForIdle()
        assertEquals(opened, top(), 1f)
        compose.runOnIdle { back.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT)) }
        swipe(0.4f)
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        none(hasText("Next Song"))
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun songsUpNextMoveByTheirHandleOrAScreenReaderAmongTheirOwnKind() {
        val moved = mutableListOf<Pair<Int, Int>>()
        player(ScreenActions(onPlayerMoveQueued = { from, to -> moved += from to to })) {
            it.copy(upNext = listOf(Queued("Next Song", "Band", 7), Queued("Third Song", "Band", 8), Queued("Later Song", "")))
        }
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next)).performClick()
        compose.waitForIdle()
        val down = context.getString(R.string.player_move_down)
        val up = context.getString(R.string.player_move_up)
        fun moves(text: String) = compose.onNode(hasText(text)).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        fun order() = listOf("Next Song", "Third Song", "Later Song").sortedBy { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        // The first goes down only; one still to ask for can't go among the app's.
        assertEquals(listOf(down), moves("Next Song"))
        assertEquals(listOf(up), moves("Third Song"))
        assertEquals(emptyList<String>(), moves("Later Song"))
        compose.onNodeWithText("Next Song").performCustomAccessibilityActionWithLabel(down)
        compose.waitForIdle()
        assertEquals(listOf(0 to 1), moved)
        assertEquals(listOf("Third Song", "Next Song", "Later Song"), order())
        // By its handle, a song follows the finger to where it's let go, a frame at a time as a finger goes.
        val row = compose.onNodeWithText("Next Song").fetchSemanticsNode().boundsInRoot.top - compose.onNodeWithText("Third Song").fetchSemanticsNode().boundsInRoot.top
        fun drag(handle: Int, by: Float) {
            val at = compose.onAllNodesWithContentDescription(context.getString(R.string.player_move), useUnmergedTree = true)[handle].fetchSemanticsNode().boundsInRoot.center
            compose.onRoot().performTouchInput { down(at) }
            repeat(10) {
                compose.onRoot().performTouchInput { moveBy(Offset(0f, by / 10)) }
                compose.waitForIdle()
            }
            compose.onRoot().performTouchInput { up() }
            compose.waitForIdle()
        }
        drag(0, row * 1.5f)
        assertEquals(listOf(0 to 1, 0 to 1), moved)
        assertEquals(listOf("Next Song", "Third Song", "Later Song"), order())
        // Not into one still to ask for.
        drag(1, row * 1.5f)
        assertEquals(listOf(0 to 1, 0 to 1), moved)
        assertEquals(listOf("Next Song", "Third Song", "Later Song"), order())
    }

    @Test
    fun anAppThatErrsAndTakesNoSeekLeavesTheRemoteOffTheSliderAndItsLikeGone() {
        val like = AppAction("ADD_TO", "Add to collection", 0, liked = false)
        player { it.copy(like = like) }
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        fun focusedProgress() = compose.onAllNodes(progress and SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes().isNotEmpty()
        val play = compose.onNodeWithContentDescription(context.getString(R.string.lyrics_play))
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        // Taking seeks, up from Play is the slider.
        play.requestFocus()
        play.performKeyInput { pressKey(Key.DirectionUp) }
        compose.waitForIdle()
        assertTrue(focusedProgress())
        // Erring with no seek and no like, the slider shows where it is but takes no input, and the like goes, as the
        // remote was on it: it lands on neither.
        compose.onNodeWithContentDescription(like.name).requestFocus()
        showing { it.copy(player = checkNotNull(it.player) { "Expected a player" }.copy(following = checkNotNull(it.player.following) { "Expected it followed" }.copy(canSeek = false, like = null))) }
        compose.onNode(progress).assertIsNotEnabled()
        none(hasContentDescription(like.name))
        assertFalse(focusedProgress())
        play.requestFocus()
        play.performKeyInput { pressKey(Key.DirectionUp) }
        compose.waitForIdle()
        // It goes on up to what still works.
        val focused = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()
        assertEquals(1, focused.size)
        assertFalse(SemanticsProperties.Disabled in focused.single().config)
        assertFalse(focusedProgress())
    }

    @Test
    fun theRemoteGoesThroughWhatsNextAndTheSleepTimerAndBack() {
        val played = mutableListOf<Long>()
        val asked = mutableListOf<Int?>()
        player(ScreenActions(onPlayerPlayQueued = { id, _ -> played += id }, onPlayerSleep = { asked += it })) {
            it.copy(upNext = listOf(Queued("Next Song", "Band", 7), Queued("Later Song", "")))
        }
        fun press(node: androidx.compose.ui.test.SemanticsNodeInteraction, key: Key) {
            node.performKeyInput { pressKey(key) }
            compose.waitForIdle()
        }
        fun focused(text: String) = compose.onAllNodes(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes().isNotEmpty()
        val upNext = compose.onNodeWithContentDescription(context.getString(R.string.player_up_next))
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        upNext.requestFocus()
        press(upNext, Key.DirectionCenter)
        // It starts on the next song; down through the rest, the one still to be asked for too, and no
        // further, as it ends there; then up to play one, the list staying open.
        assertTrue(focused("Next Song"))
        press(compose.onNodeWithText("Next Song"), Key.DirectionDown)
        assertTrue(focused("Later Song"))
        press(compose.onNodeWithText("Later Song"), Key.DirectionDown)
        assertTrue(focused("Later Song"))
        press(compose.onNodeWithText("Later Song"), Key.DirectionUp)
        assertTrue(focused("Next Song"))
        press(compose.onNodeWithText("Next Song"), Key.DirectionCenter)
        assertEquals(listOf(7L), played)
        assertTrue(focused("Next Song"))
        // Put away, the remote is back where it opened it.
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        upNext.assertIsFocused()

        val sleep = compose.onNodeWithContentDescription(context.getString(R.string.player_sleep_timer))
        sleep.requestFocus()
        press(sleep, Key.DirectionCenter)
        compose.onNodeWithText(context.getString(R.string.player_sleep_minutes, 15)).performClick()
        compose.waitForIdle()
        assertEquals(listOf<Int?>(15), asked)
        sleep.assertIsFocused()

        // With the list's name up top too, opened from its button, it's still back at the button.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(from = "Road trip"))) }
        upNext.requestFocus()
        press(upNext, Key.DirectionCenter)
        assertTrue(focused("Next Song"))
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        upNext.assertIsFocused()
        // Opened from the list's name up top, it's back there.
        val list = compose.onNodeWithContentDescription("${context.getString(R.string.player_up_next)}, Road trip")
        list.requestFocus()
        press(list, Key.DirectionCenter)
        assertTrue(focused("Next Song"))
        compose.runOnIdle { back.onBackPressed() }
        compose.waitForIdle()
        list.assertIsFocused()
    }

    @Test
    fun theSleepTimerShowsTheMinutesLeftAndTurnsOff() {
        val asked = mutableListOf<Int?>()
        var off = 0
        player(ScreenActions(onPlayerSleep = { asked += it }, onPlayerSleepOff = { off++ }))
        val name = context.getString(R.string.player_sleep_timer)
        val minutes = { count: Int -> context.getString(R.string.player_sleep_minutes, count) }
        compose.onNodeWithContentDescription(name).performClick()
        compose.waitForIdle()
        // Off, there's nothing to turn off.
        none(hasText(context.getString(R.string.player_sleep_off)))
        val menuWindow = (compose.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        compose.runOnUiThread {
            menuWindow.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            menuWindow.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
        none(hasText(minutes(30)))
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(minutes(30)).performClick()
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(context.getString(R.string.player_sleep_song_end)).performClick()
        assertEquals(listOf(30, null), asked)
        // Set, the minutes left show, up to the minute it's in.
        showing { it.copy(sleep = Sleep(SystemClock.elapsedRealtime() + 90_000)) }
        compose.onNode(hasContentDescription(name) and hasText(minutes(2))).assertExists()
        showing { it.copy(sleep = Sleep(SystemClock.elapsedRealtime() - 1_000)) }
        compose.onNode(hasContentDescription(name) and hasText(minutes(1))).assertExists()
        // Till the song ends, it's only filled in.
        showing { it.copy(sleep = Sleep()) }
        none(hasText(minutes(1)))
        compose.onNodeWithContentDescription(name).performClick()
        compose.onNodeWithText(context.getString(R.string.player_sleep_off)).performClick()
        assertEquals(1, off)
        // A song of no known length has no end to pause at.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(durationMs = null))) }
        compose.onNodeWithContentDescription(name).performClick()
        compose.waitForIdle()
        none(hasText(context.getString(R.string.player_sleep_song_end)))
    }

    @Test
    fun theLineBeingSungShowsUnderTheButtonsAndOpensTheWords() {
        var opened = 0
        player(ScreenActions(onPlayerLyrics = { opened++ }))
        val lyrics = context.getString(R.string.lyrics_button)
        // Words not found yet, it's only their button.
        compose.onNodeWithContentDescription(lyrics).performClick()
        assertEquals(1, opened)
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(lines = listOf(LyricLine(1_000, "One"), LyricLine(20_000, "Two"), LyricLine(40_000, "Three")))) }
        compose.onNodeWithText("Two").performClick()
        assertEquals(2, opened)
        none(hasText("One"))
        // Before the singing, the first.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(clock = PlaybackClock(0, 0, playing = false)))) }
        compose.onNodeWithText("One").assertExists()
        // A video's clock may be the video's, so it shows none.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(video = true))) }
        none(hasText("One"))
        compose.onNodeWithContentDescription(lyrics).assertExists()
        // Words without times show their first line; a blank one, nothing.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(following = checkNotNull(it.player.following) { "Expected it.player.following to be non-null" }.copy(video = false), lines = listOf(LyricLine(0, "Untimed")))) }
        compose.onNodeWithText("Untimed").assertExists()
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(lines = listOf(LyricLine(0, " ")))) }
        compose.onNodeWithContentDescription(lyrics).assertExists()
        // Between verses, the last one sung stays up.
        showing { it.copy(player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(lines = listOf(LyricLine(1_000, "One"), LyricLine(20_000, ""), LyricLine(40_000, "Three")))) }
        compose.onNodeWithText("One").assertExists()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp")
    fun widerThanTallTheCoverSitsBesideTheRest() {
        player()
        val cover = compose.onNodeWithTag(PLAYER_COVER_TAG).fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("Song").fetchSemanticsNode().boundsInRoot
        assertTrue("The cover isn't beside the title: $cover, $title", cover.right <= title.left)
    }

    @Test
    @Config(qualifiers = "w411dp-h420dp")
    fun withTooLittleRoomTheCoverGivesWayToTheButtons() {
        player()
        none(hasTestTag(PLAYER_COVER_TAG))
        compose.onNodeWithContentDescription(context.getString(R.string.lyrics_play)).assertIsDisplayed()
    }

    @Test
    fun theCoverShowsDownToItsSmallestSizeAndNoSmaller() {
        var tall by mutableStateOf(600)
        val paused = Following(PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000)
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.size(411.dp, tall.dp)) {
                    PlayerScreen(UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = paused)), ScreenActions())
                }
            }
        }
        // Short enough that the cover is as tall as the room left for it, so the rest takes the same at any height.
        val rest = tall - compose.onNodeWithTag(PLAYER_COVER_TAG).fetchSemanticsNode().boundsInRoot.height / compose.density.density
        tall = (rest + 120).roundToInt()
        compose.waitForIdle()
        assertEquals(120f, compose.onNodeWithTag(PLAYER_COVER_TAG).fetchSemanticsNode().boundsInRoot.height / compose.density.density, 0.5f)
        tall -= 1
        compose.waitForIdle()
        none(hasTestTag(PLAYER_COVER_TAG))
    }

    @Test
    fun aSongsOwnCoverWinsButItsCardsMustBeOfTheSameSong() {
        val loaded = mutableListOf<String>()
        player(ScreenActions(loadArtwork = { loaded += it; null }))
        fun covers(vararg asked: String) {
            compose.runOnIdle {
                assertEquals(asked.toSet(), loaded.toSet())
                loaded.clear()
            }
        }
        val card = MusicMetadata("Song", "Band", artworkUrl = "file:///card.jpg")
        fun playing(song: MusicMetadata, result: MusicMetadata?) = showing { it.copy(result = result, player = checkNotNull(it.player) { "Expected it.player to be non-null" }.copy(song = song)) }
        covers()
        // A song without one takes its card's, but only when the card is that song, by its name and its artist.
        playing(MusicMetadata("Song", "Band"), card)
        covers("file:///card.jpg")
        playing(MusicMetadata("Other Song", "Band"), card)
        covers()
        playing(MusicMetadata("Song", "Other Band"), card)
        covers()
        playing(MusicMetadata("Song", "Band"), card.copy(artworkUrl = null))
        covers()
        // Its own wins over its card's.
        playing(MusicMetadata("Song", "Band", artworkUrl = "file:///own.jpg"), card)
        covers("file:///own.jpg")
    }

    @Test
    fun theSongsNameOpensItsCard() {
        var cards = 0
        player(ScreenActions(onPlayerCard = { cards++ }))
        compose.onNodeWithText("Song").performClick()
        assertEquals(1, cards)
    }

    @Test
    fun aStationsQueueShowsItAsItsAppNamesIt() {
        val following = Following(PlaybackClock(25_000, 0, playing = true), "Fake Radio", canSeek = false, upNext = listOf(Queued("Next Fake Song", "Fake Band", 7)))
        shown = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Fake FM", ""), "Fake Radio", following = following, played = true, songless = true))
        compose.setContent { CrosstuneTheme { PlayerScreen(shown, ScreenActions()) } }
        fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size
        val names = count("Fake FM") to count("Fake Radio")
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next)).performClick()
        compose.waitForIdle()
        // First in what plays next, the station by its name over its app's, as its player shows it.
        assertEquals(names.first + 1 to names.second + 1, count("Fake FM") to count("Fake Radio"))
    }

    @Test
    fun scrollableUpNextPullConsumesReversalAndDoesNotMistakeListScrollForPull() {
        val queued = (1..40).map { Queued("Queued $it", "Band", it.toLong()) }
        val following = Following(PlaybackClock(25_000, 0, playing = true), "Player", canSeek = false, from = "Road trip", upNext = queued)
        shown = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), "Player", following = following, played = true))
        var leakedPostDown = 0f
        val parentConnection = object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f) leakedPostDown += available.y
                return Offset.Zero
            }
        }
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.nestedScroll(parentConnection)) {
                    PlayerScreen(shown, ScreenActions())
                }
            }
        }
        compose.waitForIdle()
        val upNext = context.getString(R.string.player_up_next)
        compose.onNodeWithContentDescription("$upNext, Road trip").performClick()
        compose.waitForIdle()
        val fromLabel = compose.onNodeWithText(context.getString(R.string.player_playing_from))
        fun headerTop() = fromLabel.fetchSemanticsNode().boundsInRoot.top
        fun itemTop() = compose.onNodeWithText("Queued 10").fetchSemanticsNode().boundsInRoot.top
        fun going() = compose.onAllNodes(hasText("Road trip"), useUnmergedTree = true).fetchSemanticsNodes().size == 2
        val openedHeader = headerTop()
        val itemOffset = itemTop() - openedHeader

        // Pull down past the top of the scrollable list: onPostScroll must consume the drag rather than leak it to a parent.
        leakedPostDown = 0f
        compose.onNodeWithText("Queued 10").performTouchInput { down(center); moveBy(Offset(0f, 300f)) }
        compose.waitForIdle()
        assertTrue(going())
        assertEquals(0f, leakedPostDown, 0.5f)
        val pulledHeader = headerTop()
        assertTrue("Expected pull down: $pulledHeader vs $openedHeader", pulledHeader > openedHeader + 50f)

        // Push partway back up: onPreScroll must consume the upward delta so the sheet rises without scrolling the list.
        compose.onNodeWithText("Queued 10").performTouchInput { moveBy(Offset(0f, -150f)) }
        compose.waitForIdle()
        assertTrue(going())
        assertTrue("Expected sheet to rise back: ${headerTop()} vs $pulledHeader", headerTop() < pulledHeader - 20f)
        assertEquals(itemOffset, itemTop() - headerTop(), 2f)

        // Push past the top while still touching: once the pull returns to 0, the leftover delta scrolls the list.
        compose.onNodeWithText("Queued 10").performTouchInput { moveBy(Offset(0f, -450f)); up() }
        compose.waitForIdle()
        assertFalse(going())
        assertTrue("Expected list to scroll down after returning to top: ${itemTop() - headerTop()} vs $itemOffset", itemTop() - headerTop() < itemOffset - 100f)

        // Flick down while scrolled down inside the list (never past top): onPostScroll sees available.y == 0 and must not start a pull.
        compose.onNodeWithText("Queued 10").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 80f, durationMillis = 30)
        }
        compose.waitForIdle()
        fromLabel.assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w600dp-h600dp-xxhdpi")
    fun squareScreenUsesVerticalLayoutRatherThanSideBySide() {
        val following = Following(PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000)
        val state = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following))
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.size(600.dp)) { PlayerScreen(state, ScreenActions()) }
            }
        }
        compose.waitForIdle()
        val cover = compose.onNodeWithTag(PLAYER_COVER_TAG).fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("Song").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected cover ($cover) above title ($title) on a square screen", cover.bottom <= title.top)
    }

    @Test
    fun portraitTitleRowFadesInPlaceInsteadOfCrossingTheCoverDuringUpNextMorph() {
        player { it.copy(from = "Road trip", upNext = listOf(Queued("Next Song", "Band", 7))) }
        val closedTop = compose.onNodeWithText("Song").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next) + ", Road trip").performClick()
        compose.waitForIdle()
        val openedTop = compose.onAllNodesWithText("Song").fetchSemanticsNodes().map { it.boundsInRoot.top }.min()
        assertTrue("Expected opened title ($openedTop) well above closed title ($closedTop)", closedTop - openedTop > 100f)

        // Close back and check halfway through the morph: fading keeps the titles at their start/end positions instead of interpolating across the cover.
        compose.mainClock.autoAdvance = false
        compose.onAllNodesWithContentDescription(context.getString(R.string.dismiss_button))[1].performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(150)
        val midTops = compose.onAllNodes(hasText("Song") and hasClickAction()).fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertTrue(
            "Expected portrait title to stay at opened ($openedTop) or closed ($closedTop), not cross in between: $midTops",
            midTops.isNotEmpty() && midTops.all { top -> kotlin.math.abs(top - openedTop) < 30f || kotlin.math.abs(top - closedTop) < 30f }
        )
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun choosingOpenWithFromPlayerMenuDismissesTheMenu() {
        var openedWith = 0
        val song = MusicMetadata("Song", "Band")
        val following = Following(PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000)
        shown = UiState(
            canFollowApps = true,
            result = song,
            player = PlayerState(song, null, following = following)
        )
        compose.setContent {
            CrosstuneTheme { PlayerScreen(shown, ScreenActions(onPlayerOpenWith = { openedWith++ })) }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(context.getString(R.string.more_button)).performClick()
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(isPopup()).fetchSemanticsNodes().size)
        compose.onNodeWithText(context.getString(R.string.picker_title)).performClick()
        compose.waitForIdle()
        assertEquals(1, openedWith)
        assertEquals(0, compose.onAllNodes(isPopup()).fetchSemanticsNodes().size)
    }

    @Test
    fun moveDownAccessibilityActionReturnsTrueWhenMovingWithinItsGroup() {
        val moved = mutableListOf<Pair<Int, Int>>()
        val queued = listOf(Queued("Next Song", "Band", 7), Queued("Third Song", "Band", 8), Queued("Later Song", ""))
        player(ScreenActions(onPlayerMoveQueued = { from, to -> moved += from to to })) { it.copy(upNext = queued) }
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next)).performClick()
        compose.waitForIdle()
        val down = context.getString(R.string.player_move_down)
        val downAction = compose.onNodeWithText("Next Song").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single { it.label == down }
        assertTrue(compose.runOnIdle { downAction.action() })
        compose.waitForIdle()
        assertEquals(listOf(0 to 1), moved)
    }

    @Test
    fun playingRowKeepsEmptySubtitleSlotWhileQueuedRowOmitsIt() {
        val following = Following(
            PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000,
            upNext = listOf(Queued("Later Song", "", 7))
        )
        shown = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Solo Song", ""), null, following = following))
        compose.setContent { CrosstuneTheme { PlayerScreen(shown, ScreenActions()) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next)).performClick()
        compose.waitForIdle()
        val playingTitle = compose.onAllNodesWithText("Solo Song", useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.boundsInRoot.top }
        val queuedTitle = compose.onNodeWithText("Later Song", useUnmergedTree = true).fetchSemanticsNode()
        val playingRow = checkNotNull(playingTitle.parent)
        val queuedRow = checkNotNull(queuedTitle.parent)
        val playingTexts = playingRow.children.filter { SemanticsProperties.Text in it.config }
        val queuedTexts = queuedRow.children.filter { SemanticsProperties.Text in it.config }
        assertEquals("PlayingRow should keep its empty subtitle Text", 2, playingTexts.size)
        assertEquals("QueuedRow should omit its empty subtitle Text", 1, queuedTexts.size)
    }

    @Test
    fun droppingADraggedQueuedRowPerformsGestureEndHaptic() {
        val felt = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                felt += hapticFeedbackType
            }
        }
        val following = Following(
            PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000,
            upNext = listOf(Queued("Next Song", "Band", 7), Queued("Third Song", "Band", 8))
        )
        shown = UiState(canFollowApps = true, player = PlayerState(MusicMetadata("Song", "Band"), null, following = following))
        compose.setContent {
            CrosstuneTheme {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) { PlayerScreen(shown, ScreenActions()) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(context.getString(R.string.player_up_next)).performClick()
        compose.waitForIdle()
        val handle = compose.onAllNodesWithContentDescription(context.getString(R.string.player_move), useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(handle); moveBy(Offset(0f, 40f)); up() }
        compose.waitForIdle()
        assertTrue("Expected GestureEnd haptic on drop, got $felt", HapticFeedbackType.GestureEnd in felt)
    }

    @Test
    @Config(shadows = [HeldSystemClock::class])
    fun sleepButtonShowsExactWholeMinutesWithoutRoundingUp() {
        HeldSystemClock.hold()
        val following = Following(PlaybackClock(25_000, 0, playing = false), "YouTube Music", canSeek = true, durationMs = 200_000)
        shown = UiState(
            canFollowApps = true,
            sleep = Sleep(atMs = SystemClock.elapsedRealtime() + 5 * SleepTimer.MINUTE_MS),
            player = PlayerState(MusicMetadata("Song", "Band"), null, following = following)
        )
        compose.setContent { CrosstuneTheme { PlayerScreen(shown, ScreenActions()) } }
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.player_sleep_minutes, 5), useUnmergedTree = true).assertIsDisplayed()
    }
}

package com.astrovm.crosstune

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The bar of things to fix, pinned at the bottom of the main screen, never takes the page's room:
 * in a window too short for it, as a Pixel 8 made 200 dp wide (444 dp tall) at the biggest font,
 * it goes to the top of the page and scrolls with it, so Recent can still be reached.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w200dp-h444dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FixBarRoomTest {

    @get:Rule
    val compose = createComposeRule()

    private val url = "https://open.spotify.com/track/1234"
    private val link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, url, url)

    /** Everything broken that can be: apps in the way, links, following and the reminder's minute, with no Shizuku; a song playing, and one in Recent. */
    private val allBroken = UiState(
        systemStateKnown = true,
        intercepted = setOf(MusicService.SPOTIFY, MusicService.YOUTUBE_MUSIC),
        unapprovedHosts = mapOf(MusicService.SPOTIFY to listOf("open.spotify.com")),
        blockingApps = setOf(LinkApp("com.spotify.music", "Spotify"), LinkApp("com.google.android.apps.youtube.music", "YouTube Music")),
        reminder = Reminder(minute = 20 * 60, on = true, exact = false),
        playingNow = NowPlaying(MusicMetadata("Other Fake Song", "Other Fake Band"), null),
        history = listOf(HistoryEntry(link, MusicMetadata("Fake Song", "Fake Band")))
    )

    private lateinit var inputModes: InputModeManager

    private fun show(state: UiState) = show(mutableStateOf(state))

    /**
     * [state] drawn edge to edge, under a 24 dp status bar and a [navigation] bar, 24 dp for gestures as on the emulator, unless not [insets].
     * It fills the window, or is [tall] where that's set, so a test can give the page more room or less in one go.
     */
    private fun show(
        state: State<UiState>,
        tall: State<Dp?> = mutableStateOf(null),
        insets: Boolean = true,
        navigation: Int = 24,
        actions: ScreenActions = ScreenActions()
    ) {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            inputModes = LocalInputModeManager.current
            Box(tall.value?.let { Modifier.height(it) } ?: Modifier.fillMaxSize()) {
                CrosstuneTheme { CrosstuneScreen(state.value, actions) }
            }
        }
        if (insets) compose.runOnIdle {
            var context = view.context
            while (context !is Activity) context = (context as ContextWrapper).baseContext
            WindowCompat.setDecorFitsSystemWindows(context.window, false)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navigation))
                .build()
            ViewCompat.dispatchApplyWindowInsets(context.window.decorView, insets)
        }
        compose.waitForIdle()
    }

    /** Whether the bar is pinned at the bottom, over what's playing, rather than in the page. */
    private fun pinned() = bounds(fixBar()).top >= page().bottom

    /** How many bars of things to fix show, frame by frame, for [frames] frames after [change]. */
    private fun barsEachFrame(frames: Int = 60, change: () -> Unit): List<Int> {
        compose.mainClock.autoAdvance = false
        change()
        val counts = List(frames) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText(string(R.string.fix_title))).fetchSemanticsNodes().size
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return counts
    }

    /** [n] songs in Recent, so the page is longer than the window. */
    private fun recent(n: Int) = List(n) { i ->
        val url = "https://open.spotify.com/track/song$i"
        HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, url, url), MusicMetadata("Song $i", "Band"))
    }

    private fun song(i: Int) = compose.onNode(hasText("Song $i") and hasClickAction())

    private fun scrollPage(by: Float) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        compose.waitForIdle()
    }

    /** As a remote does, so the buttons take focus. */
    private fun byRemote() = compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }

    private fun string(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun recentSong() = compose.onNode(hasText("Fake Song") and hasClickAction())

    private fun fixBar() = compose.onNodeWithTag(FIX_BAR_TAG)

    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    /** Shown whole: what's on screen of it, clipped by the page, is as tall as it is. */
    private fun assertWhole(node: SemanticsNodeInteraction, what: String) {
        node.assertIsDisplayed()
        val shown = node.fetchSemanticsNode()
        assertEquals("$what shows ${shown.boundsInRoot} of ${shown.size.height} px", shown.size.height.toFloat(), shown.boundsInRoot.height, 0.5f)
    }

    /** The page's scrolling column, which the bar is inside once it's in the page. */
    private fun page(): Rect = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode().boundsInRoot

    @Test
    fun atTheBiggestFontInANarrowWindowRecentCanBeScrolledTo() {
        show(allBroken)
        // What's broken is still the first thing in sight.
        assertWhole(fixBar(), "Things to fix")
        recentSong().performScrollTo()
        compose.waitForIdle()
        assertWhole(recentSong(), "The first song in Recent")
    }

    @Test
    fun inThePageTheBarIsAtTheTopOverTheLinkField() {
        show(allBroken)
        val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
        assertTrue("${bounds(fixBar())} over ${bounds(field)}", bounds(fixBar()).bottom <= bounds(field).top)
        assertTrue(bounds(fixBar()).top >= page().top)
        // It still opens the list of things to fix.
        fixBar().assert(hasClickAction())
    }

    @Test
    fun movingIntoThePageItIsNeverInTwoPlacesAtOnce() {
        // As it opens pinned, finds it leaves the page too little room, and moves.
        val counts = barsEachFrame { compose.setContent { CrosstuneTheme { CrosstuneScreen(allBroken, ScreenActions()) } } }
        assertTrue("Bars shown, frame by frame: $counts", counts.all { it <= 1 })
        assertEquals(1, counts.last())
        assertFalse(pinned())
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun movingBackToTheBottomItIsNeverInTwoPlacesAtOnce() {
        // A window that has room for it pinned, the screen held shorter first, so it's in the page.
        val tall = mutableStateOf<Dp?>(444.dp)
        show(mutableStateOf(allBroken), tall, insets = false)
        assertFalse(pinned())
        val counts = barsEachFrame { tall.value = null }
        assertTrue("Bars shown, frame by frame: $counts", counts.all { it <= 1 })
        assertEquals(1, counts.last())
        assertTrue(pinned())
    }

    @Test
    fun withNothingPlayingInANarrowWindowRecentCanBeScrolledTo() {
        show(allBroken.copy(playingNow = null))
        assertWhole(fixBar(), "Things to fix")
        recentSong().performScrollTo()
        compose.waitForIdle()
        assertWhole(recentSong(), "The first song in Recent")
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun atANormalSizeTheBarStaysPinnedOverWhatsPlaying() {
        show(allBroken)
        val playing = bounds(compose.onNodeWithTag(NOW_PLAYING_TAG))
        // As on main: just over the bar of what's playing, and not in the page.
        assertEquals(playing.top - 8f, bounds(fixBar()).bottom, 0.5f)
        assertTrue(bounds(fixBar()).top >= page().bottom)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun inATallNarrowWindowTheBarStaysPinned() {
        show(allBroken)
        val playing = bounds(compose.onNodeWithTag(NOW_PLAYING_TAG))
        assertEquals(playing.top - 8f, bounds(fixBar()).bottom, 0.5f)
        recentSong().performScrollTo()
        assertWhole(recentSong(), "The first song in Recent")
    }

    @Test
    fun theBarLeavesThePageOnceItsFixed() {
        val state = mutableStateOf(allBroken)
        show(state)
        assertTrue(bounds(fixBar()).bottom <= page().bottom)
        state.value = allBroken.copy(intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun onATvTheRemoteGoesDownThroughTheBarToRecent() {
        show(allBroken.copy(phone = Phone.TV, playingNow = null))
        byRemote()
        val settings = compose.onNode(hasContentDescription("Settings"))
        settings.requestFocus()
        // Down from the top bar: the bar of things to fix first, then the field and its buttons, then Recent.
        val went = mutableListOf<String>()
        while (went.size < 12 && went.lastOrNull() != "Recent") {
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
            went += when {
                focused(fixBar()) -> "Things to fix"
                focused(recentSong()) -> "Recent"
                else -> "other"
            }
        }
        assertEquals("The remote went $went", "Things to fix", went.first())
        assertEquals("The remote went $went", 1, went.count { it == "Things to fix" })
        assertEquals("The remote went $went", "Recent", went.last())
        assertWhole(recentSong(), "The first song in Recent")
        assertFalse(focused(settings))
    }

    private fun focused(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }

    @Test
    fun onATvTheRemoteOnTheBarGoesWithItIntoThePage() {
        // Pinned while nothing plays; a song starting takes the room it leaves the page.
        val state = mutableStateOf(allBroken.copy(phone = Phone.TV, playingNow = null))
        show(state, insets = false)
        assertTrue(pinned())
        byRemote()
        fixBar().requestFocus()
        state.value = allBroken.copy(phone = Phone.TV)
        compose.waitForIdle()
        assertFalse(pinned())
        assertTrue("The remote is on ${focusedNode()}", focused(fixBar()))
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun onATvTheRemoteOnTheBarGoesWithItBackToTheBottom() {
        val tall = mutableStateOf<Dp?>(444.dp)
        show(mutableStateOf(allBroken.copy(phone = Phone.TV)), tall, insets = false)
        assertFalse(pinned())
        byRemote()
        fixBar().requestFocus()
        tall.value = null
        compose.waitForIdle()
        assertTrue(pinned())
        assertTrue("The remote is on ${focusedNode()}", focused(fixBar()))
    }

    @Test
    fun onATvTheRemoteElsewhereStaysWhereItIsAsTheBarMoves() {
        val state = mutableStateOf(allBroken.copy(phone = Phone.TV, playingNow = null))
        show(state, insets = false)
        byRemote()
        recentSong().performScrollTo().requestFocus()
        state.value = allBroken.copy(phone = Phone.TV)
        compose.waitForIdle()
        assertFalse(pinned())
        assertTrue("The remote is on ${focusedNode()}", focused(recentSong()))
    }

    private fun focusedNode() = compose.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.getOrElseNullable(SemanticsProperties.Text) { null } }

    @Test
    fun withNothingPlayingTheLastSongClearsAThreeButtonBar() {
        show(mutableStateOf(allBroken.copy(playingNow = null, history = recent(8))), navigation = 48)
        assertFalse(pinned())
        scrollPage(100_000f)
        val bottom = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 48
        assertTrue("Song 7 ends at ${bounds(song(7)).bottom}, under the navigation bar from $bottom", bounds(song(7)).bottom <= bottom)
    }

    @Test
    fun theBarGoesInThePageWhenPinnedItLeavesItUnderAThirdOfTheWindow() {
        // Pinned, the page's room is what it has.
        assertEquals(false, fixBarInPage(page = 300, window = 900, bar = 100, under = 24, inPage = false))
        assertEquals(true, fixBarInPage(page = 299, window = 900, bar = 100, under = 24, inPage = false))
        // In the page, the room it would take pinned comes off, with the navigation bar under it.
        assertEquals(false, fixBarInPage(page = 424, window = 900, bar = 100, under = 24, inPage = true))
        assertEquals(true, fixBarInPage(page = 423, window = 900, bar = 100, under = 24, inPage = true))
        assertEquals(false, fixBarInPage(page = 400, window = 900, bar = 100, under = 0, inPage = true))
        assertEquals(true, fixBarInPage(page = 399, window = 900, bar = 100, under = 0, inPage = true))
        // Before the bar is laid out, nothing moves.
        assertNull(fixBarInPage(page = 0, window = 900, bar = 0, under = 0, inPage = false))
        assertEquals(true, fixBarInPage(page = 0, window = 900, bar = 1, under = 0, inPage = false))
    }
}

package com.astrovm.crosstune

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.View
import org.robolectric.Shadows.shadowOf
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.material3.IconButton
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import com.astrovm.crosstune.ui.theme.AppTypography
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
     * In landscape, the navigation bar can be at a [side] instead, as many pixels wide, left where negative, right where positive.
     * It fills the window, or is [tall] where that's set, so a test can give the page more room or less in one go.
     */
    private fun show(
        state: State<UiState>,
        tall: State<Dp?> = mutableStateOf(null),
        insets: Boolean = true,
        navigation: Int = 24,
        side: Int = 0,
        actions: ScreenActions = ScreenActions()
    ) = showContent(insets, navigation, side) {
        Box(tall.value?.let { Modifier.height(it) } ?: Modifier.fillMaxSize()) {
            CrosstuneTheme { CrosstuneScreen(state.value, actions) }
        }
    }

    /** [content] drawn edge to edge, under the bars [show] says. */
    private fun showContent(insets: Boolean = true, navigation: Int = 24, side: Int = 0, content: @Composable () -> Unit) {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            inputModes = LocalInputModeManager.current
            content()
        }
        if (insets) compose.runOnIdle {
            var context = view.context
            while (context !is Activity) context = (context as ContextWrapper).baseContext
            WindowCompat.setDecorFitsSystemWindows(context.window, false)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(maxOf(-side, 0), 0, maxOf(side, 0), navigation))
                .build()
            ViewCompat.dispatchApplyWindowInsets(context.window.decorView, insets)
        }
        compose.waitForIdle()
    }

    /** Whether the bar is pinned at the bottom, over what's playing, rather than in the page. */
    private fun pinned() = bounds(fixBar()).top >= page().bottom

    /** How many bars of things to fix show, frame by frame, for [frames] frames after [change]. */
    private fun barsEachFrame(frames: Int = 60, change: () -> Unit): List<Int> = eachFrame(frames, change) {
        compose.onAllNodes(hasText(string(R.string.fix_title))).fetchSemanticsNodes().size
    }

    /** What [look] says, frame by frame, for [frames] frames after [change]. */
    private fun <T> eachFrame(frames: Int = 60, change: () -> Unit, look: () -> T): List<T> {
        compose.mainClock.autoAdvance = false
        change()
        val seen = List(frames) {
            compose.mainClock.advanceTimeByFrame()
            look()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return seen
    }

    /** [n] songs in Recent, so the page is longer than the window. */
    private fun recent(n: Int) = List(n) { i ->
        val url = "https://open.spotify.com/track/song$i"
        HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, url, url), MusicMetadata("Song $i", "Band"))
    }

    private fun song(i: Int) = compose.onNode(hasText("Song $i") and hasClickAction())

    private fun scrollPage(by: Float) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, by)) }
        compose.waitForIdle()
    }

    /** The page scrolled so song [i] is at its top. */
    private fun songAtTop(i: Int) {
        song(i).performScrollTo()
        compose.waitForIdle()
        scrollPage(bounds(song(i)).top - page().top)
        assertEquals(page().top, bounds(song(i)).top, 1f)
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
    @Config(qualifiers = "en-w411dp-h731dp", fontScale = 1f)
    fun undoAfterClearingRecentStaysAboveTheNavigationBar() {
        val removed = HistoryUndo(recent(13), removedOne = true)
        val state = mutableStateOf(allBroken.copy(playingNow = null, history = recent(12), historyUndo = removed))
        show(state, navigation = 48)
        assertTrue(pinned())
        val button = compose.onNode(hasText(string(R.string.undo_button)) and hasClickAction())
        val gap = page().bottom - bounds(button).bottom

        // Clearing Recent moves Things to fix into the page. Undo still needs the same gap under it.
        val cleared = HistoryUndo(state.value.history, removedOne = false)
        state.value = state.value.copy(history = emptyList(), historyUndo = cleared)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertWhole(button, "Undo")
        val bottom = bounds(compose.onRoot()).bottom - 48
        assertTrue("Undo at ${bounds(button)} under the navigation bar from $bottom", bounds(button).bottom <= bottom)
        assertEquals("Leave room for the navigation bar only once", gap, bottom - bounds(button).bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h731dp", fontScale = 1f)
    fun floatingPlayAllStaysAboveTheNavigationBar() {
        val (_, floating) = scrollPlaylist()
        assertWhole(floating, "Play all")
        val bottom = bounds(compose.onRoot()).bottom - 48
        assertTrue("Play all at ${bounds(floating)} under navigation from $bottom", bounds(floating).bottom <= bottom)
        assertTrue("Recent must scroll clear of Play all", bounds(song(0)).bottom <= bounds(floating).top)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h156dp", fontScale = 1f)
    fun undoOnAShortPlaylistScreenClearsTheStatusBar() {
        val (state, play) = scrollPlaylist()
        scrollPage(100_000f)
        assertWhole(play, "Play all at the end of the list")
        assertTrue(bounds(play).bottom <= bounds(compose.onRoot()).bottom - 48)
        val undo = HistoryUndo(state.value.history, removedOne = false)
        state.value = state.value.copy(history = emptyList(), historyUndo = undo)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val button = compose.onNode(hasText(string(R.string.undo_button)) and hasClickAction())
        assertWhole(button, "Undo")
        assertTrue("Undo at ${bounds(button)} under the status bar", bounds(button).top >= 24)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h196dp", fontScale = 1f)
    fun shortPlaylistLeavesRoomForTheLastRecentSong() {
        val (_, play) = scrollPlaylist()
        scrollPage(100_000f)
        assertWhole(play, "Play all")
        song(0).performScrollTo()
        compose.waitForIdle()
        assertWhole(song(0), "Last Recent song above Play all")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h207dp", fontScale = 2f)
    fun aPlaylistWithoutRecentKeepsTheSameRoomAsPlayAllMoves() {
        // A pinned 64 dp top bar would leave 71 dp. Keep the 72 dp row whether the button floats or scrolls.
        val (_, play) = scrollPlaylist(history = emptyList())
        val heights = eachFrame(frames = 12, change = {}) { page().height }
        assertTrue("Page heights: $heights", heights.all { it == 135f })
        assertWhole(play, "Play all")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h312dp", fontScale = 2f)
    fun undoAbovePinnedFixesStaysClearOfTheStatusBar() {
        val (state, _) = scrollPlaylist(canFollowApps = false)
        val undo = HistoryUndo(state.value.history, removedOne = false)
        state.value = state.value.copy(history = emptyList(), historyUndo = undo)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertTrue(pinned())
        val button = compose.onNode(hasText(string(R.string.undo_button)) and hasClickAction())
        assertWhole(button, "Undo")
        assertTrue("Undo at ${bounds(button)} under the status bar", bounds(button).top >= 24)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h235dp", fontScale = 2f)
    fun undoInTheNarrowPlaylist() = undoAboveTheWindowEdge()

    @Test
    @Config(qualifiers = "en-w200dp-h247dp", fontScale = 2f)
    fun undoInTheNarrowPlaylistJustBeforeTheTopBarPins() = undoAboveTheWindowEdge()

    @Test
    @Config(qualifiers = "de-w200dp-h235dp", fontScale = 2f)
    fun undoInALongLanguageOnTheNarrowPlaylist() = undoAboveTheWindowEdge()

    @Test
    @Config(qualifiers = "en-w320dp-h235dp", fontScale = 2f)
    fun undoInTheShortPlaylistWithFixes() = undoAboveTheWindowEdge()

    private fun undoAboveTheWindowEdge() {
        var restored = 0
        val (state, _) = scrollPlaylist(canFollowApps = false, actions = ScreenActions(onUndoClearHistory = { restored++ }))
        val undo = HistoryUndo(state.value.history, removedOne = false)
        state.value = state.value.copy(history = emptyList(), historyUndo = undo)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val button = compose.onNode(hasText(string(R.string.undo_button)) and hasClickAction())
        val message = compose.onNode(hasText(string(R.string.history_cleared)))
        assertWhole(button, "Undo")
        assertWhole(message, "Recent cleared")
        assertTrue("Undo at ${bounds(button)} under the status bar", bounds(button).top >= 24)
        assertTrue("Message at ${bounds(message)} under the status bar", bounds(message).top >= 24)
        assertTrue("Undo at ${bounds(button)} under navigation", bounds(button).bottom <= bounds(compose.onRoot()).bottom - 48)
        assertTrue("Undo needs a full tap target", bounds(button).height >= 48)
        for (id in listOf(R.string.history_cleared, R.string.undo_button)) {
            val text = compose.onNode(hasText(string(id)), useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            assertFalse("The text of ${string(id)} overflowed", layouts.single().hasVisualOverflow)
        }
        button.performClick()
        compose.waitForIdle()
        assertEquals(1, restored)
    }

    private fun scrollPlaylist(
        history: List<HistoryEntry> = recent(1),
        canFollowApps: Boolean = true,
        actions: ScreenActions = ScreenActions()
    ): Pair<MutableState<UiState>, SemanticsNodeInteraction> {
        val url = "https://open.spotify.com/playlist/1"
        val playlist = MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "1", url)
        val list = MusicMetadata("List", "", ItemType.PLAYLIST, url = url, tracks = List(40) { MusicMetadata("Track $it", "Band") })
        val state = mutableStateOf(UiState(link = playlist, result = list, installed = setOf(MusicService.YOUTUBE_MUSIC), canFollowApps = canFollowApps, history = history))
        show(state, navigation = 48, actions = actions)
        scrollPage(100_000f)
        val app = ApplicationProvider.getApplicationContext<Context>()
        val play = app.getString(R.string.play_all_in, string(R.string.target_youtube_music))
        val buttons = compose.onAllNodes(hasContentDescription(play) and hasClickAction())
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            buttons.fetchSemanticsNodes().size == 2
        }
        compose.waitForIdle()
        return state to buttons[1]
    }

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
        // As wide as pinned, so as tall: over the page's gutters, to 12 dp from the window's edges.
        assertEquals(12f, bounds(fixBar()).left, 1f)
        assertEquals(200f - 12f, bounds(fixBar()).right, 1f)
        // It still opens the list of things to fix.
        fixBar().assert(hasClickAction())
    }

    @Test
    @Config(qualifiers = "en-w200dp-h320dp", fontScale = 2f)
    fun movingIntoThePageItIsNeverInTwoPlacesAtOnce() {
        // As it opens pinned, finds it leaves the page too little room, and moves.
        val counts = barsEachFrame { compose.setContent { CrosstuneTheme { CrosstuneScreen(allBroken, ScreenActions()) } } }
        assertTrue("Bars shown, frame by frame: $counts", counts.all { it == 1 })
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
        assertTrue("Bars shown, frame by frame: $counts", counts.all { it == 1 })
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
    @Config(qualifiers = "en-w200dp-h320dp", fontScale = 2f)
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
    @Config(qualifiers = "en-w200dp-h320dp", fontScale = 2f)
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
    @Config(qualifiers = "en-w200dp-h320dp", fontScale = 2f)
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
    @Config(qualifiers = "en-w200dp-h300dp", fontScale = 2f)
    fun whereThePinnedBarsWouldLeaveThePageNoRoomTheBarCanStillBeTapped() {
        // The top bar and what's playing would take the whole window, so the top bar scrolls with the page, and the bar is under it.
        var opened = 0
        show(
            mutableStateOf(allBroken.copy(blockingApps = emptySet(), canFollowApps = true, reminder = Reminder())),
            actions = ScreenActions(onOpenFixes = { opened++ })
        )
        assertTrue(inThePage(settings()))
        assertFalse(pinned())
        fixBar().performScrollTo()
        compose.waitForIdle()
        assertWhole(fixBar(), "Things to fix")
        fixBar().performClick()
        assertEquals(1, opened)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aSongAtTheTopOfThePageStaysThereAsTheBarGoesBackToTheBottom() {
        val tall = mutableStateOf<Dp?>(444.dp)
        show(mutableStateOf(allBroken.copy(history = recent(20))), tall, insets = false)
        assertFalse(pinned())
        songAtTop(6)
        val top = bounds(song(6)).top
        val tops = eachFrame(change = { tall.value = null }) { bounds(song(6)).top }
        assertTrue(pinned())
        assertTrue("Song 6 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun aSongAtTheTopOfThePageStaysThereAsTheBarComesIntoIt() {
        val tall = mutableStateOf<Dp?>(null)
        show(mutableStateOf(allBroken.copy(history = recent(20))), tall, insets = false)
        assertTrue(pinned())
        songAtTop(6)
        val top = bounds(song(6)).top
        val tops = eachFrame(change = { tall.value = 444.dp }) { bounds(song(6)).top }
        assertFalse(pinned())
        assertTrue("Song 6 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun onATvTheSongTheRemoteIsOnStaysInSightAsTheBarGoesBackToTheBottom() {
        val tall = mutableStateOf<Dp?>(444.dp)
        show(mutableStateOf(allBroken.copy(phone = Phone.TV, history = recent(20))), tall, insets = false)
        byRemote()
        songAtTop(6)
        song(6).requestFocus()
        tall.value = null
        compose.waitForIdle()
        assertTrue(pinned())
        assertTrue(focused(song(6)))
        assertWhole(song(6), "Song 6")
    }

    @Test
    @Config(qualifiers = "en-w200dp-h591dp", fontScale = 2f)
    fun whenPlayingStopsNearTheEdgeTheBarStaysPinnedEveryFrame() {
        // Pinned over what's playing, the bars take 384 dp of a 591 dp window: the page has 10 dp over a third.
        // With nothing playing it has more, so it stays pinned throughout, even as what's playing fades out.
        val allBroken = allBroken.copy(history = recent(12))
        val state = mutableStateOf(allBroken)
        show(state)
        assertTrue("Pinned to start with", pinned())
        assertEquals(197f + 10f, page().height, 1f)
        val pinnedEachFrame = eachFrame(change = { state.value = allBroken.copy(playingNow = null) }) { pinned() }
        assertTrue("Pinned, frame by frame: $pinnedEachFrame", pinnedEachFrame.all { it })
    }

    @Test
    @Config(qualifiers = "en-w200dp-h320dp", fontScale = 2f)
    fun withNothingPlayingTheLastSongClearsAThreeButtonBar() {
        show(mutableStateOf(allBroken.copy(playingNow = null, history = recent(8))), navigation = 48)
        assertFalse(pinned())
        scrollPage(100_000f)
        val bottom = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 48
        assertTrue("Song 7 ends at ${bounds(song(7)).bottom}, under the navigation bar from $bottom", bounds(song(7)).bottom <= bottom)
    }

    @Test
    fun onATvTheRemoteElsewhereStaysWhereItIsOnceAllsFixed() {
        val state = mutableStateOf(allBroken.copy(phone = Phone.TV))
        show(state)
        byRemote()
        recentSong().performScrollTo().requestFocus()
        state.value = allBroken.copy(phone = Phone.TV, intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
        assertTrue("The remote is on ${focusedNode()}", focused(recentSong()))
    }

    @Test
    fun onATvTheRemoteOnTheBarGoesToTheLinkFieldOnceAllsFixed() {
        val state = mutableStateOf(allBroken.copy(phone = Phone.TV))
        show(state)
        assertFalse(pinned())
        byRemote()
        fixBar().requestFocus()
        state.value = allBroken.copy(phone = Phone.TV, intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
        assertTrue("The remote is on ${focusedNode()}", focused(compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))))
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun onATvTheRemoteOnThePinnedBarGoesToTheLinkFieldOnceAllsFixed() {
        val state = mutableStateOf(allBroken.copy(phone = Phone.TV))
        show(state)
        assertTrue(pinned())
        byRemote()
        fixBar().requestFocus()
        state.value = allBroken.copy(phone = Phone.TV, intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
        assertTrue("The remote is on ${focusedNode()}", focused(compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))))
    }

    @Test
    fun theSamePlaceAgainKeepsTheRemoteOnItsWayToTheBar() {
        // As when the window or a bar's inset changes just as the bar moves: the place is worked out again, the same.
        val place = FixBarPlace(scroll = ScrollState(0))
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CrosstuneTheme {
                Column {
                    if (place.inPage) FixBar(1, {}, modifier = place.bar)
                    Button(onClick = {}) { Text("Elsewhere") }
                    if (!place.inPage) FixBar(1, {}, modifier = place.bar)
                }
            }
        }
        byRemote()
        fixBar().requestFocus()
        compose.runOnIdle { place.move(toPage = true) }
        // The bar it was on is gone, and the remote with it, before the new one is given the remote.
        compose.waitForIdle()
        compose.runOnIdle { place.move(toPage = true) }
        compose.runOnIdle { place.carryFocus() }
        compose.waitForIdle()
        assertTrue("The remote is on ${focusedNode()}", focused(fixBar()))
    }

    @Test
    @Config(qualifiers = "en-w200dp-h342dp", fontScale = 2f)
    fun withNothingPlayingTheBarCountsTheNavigationBarUnderItAndStaysInThePage() {
        // With nothing playing, the top bar and the bar take 200 dp, and pinned it sits on a 48 dp navigation bar:
        // the page would have 94 dp, 20 under a third of the window, so it's in the page. Without the navigation bar
        // the page would have 28 over a third, and it would go back to the bottom, and from there come back.
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(allBroken.copy(playingNow = null, history = recent(12))), navigation = 48)
        val pinnedEachFrame = List(60) {
            compose.mainClock.advanceTimeByFrame()
            pinned()
        }
        assertTrue("Pinned, frame by frame: $pinnedEachFrame", pinnedEachFrame.drop(10).none { it })
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aSongAtTheTopOfThePageStaysThereAsTheLastFixTakesTheBarFromIt() {
        val allBroken = allBroken.copy(history = recent(20))
        val state = mutableStateOf(allBroken)
        show(state)
        assertFalse(pinned())
        songAtTop(6)
        val top = bounds(song(6)).top
        val tops = eachFrame(change = { state.value = allBroken.copy(intercepted = emptySet(), canFollowApps = true, reminder = Reminder()) }) {
            bounds(song(6)).top
        }
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
        assertTrue("Song 6 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    fun aSongAtTheTopOfThePageStaysThereAsSomethingToFixPutsTheBarInIt() {
        val fixed = allBroken.copy(history = recent(20), intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        val state = mutableStateOf(allBroken.copy(history = recent(20)))
        show(state)
        state.value = fixed
        compose.waitForIdle()
        songAtTop(6)
        val top = bounds(song(6)).top
        val tops = eachFrame(change = { state.value = allBroken.copy(history = recent(20)) }) { bounds(song(6)).top }
        assertFalse(pinned())
        assertTrue("Song 6 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    fun openingWhereThePageTakesTheBarItIsNeverPinned() {
        // As the app opens, what's broken is known a moment after the screen first shows.
        val state = mutableStateOf(allBroken.copy(systemStateKnown = false))
        show(state)
        val pinnedEachFrame = eachFrame(change = { state.value = allBroken }) { pinnedBars() }
        assertTrue("Pinned bars, frame by frame: $pinnedEachFrame", pinnedEachFrame.all { it == 0 })
        assertFalse(pinned())
    }

    @Test
    fun openingWhereThePageTakesTheBarItIsNeverPinnedFromTheFirstFrame() = neverPinnedFromTheFirstFrame(allBroken)

    @Test
    @Config(qualifiers = "en-w200dp-h280dp", fontScale = 2f)
    fun openingInAVeryShortWindowTheBarIsNeverPinnedFromTheFirstFrame() = neverPinnedFromTheFirstFrame(allBroken.copy(history = recent(20)))

    /** Opened with [state], where the page takes the bar, it's never pinned on any frame, and the top bar never moves. */
    private fun neverPinnedFromTheFirstFrame(state: UiState) {
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(state))
        val eachFrame = List(30) {
            compose.mainClock.advanceTimeByFrame()
            pinnedBars() to bounds(settings())
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("Pinned bars, frame by frame: $eachFrame", eachFrame.all { it.first == 0 })
        assertTrue("The top bar's Settings, frame by frame: $eachFrame", eachFrame.all { it.second == bounds(settings()) })
        assertFalse(pinned())
    }

    /** How many bars of things to fix are shown pinned, outside the page. */
    private fun pinnedBars() = compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().count { bar ->
        generateSequence(bar.parent) { it.parent }.none { SemanticsProperties.VerticalScrollAxisRange in it.config }
    }

    @Test
    @Config(qualifiers = "en-w200dp-h228dp", fontScale = 2f)
    fun inAPageShorterThanASongAndItsEndTheLastSongCanStillBeScrolledIntoSight() {
        // Only the top bar is left out of 228 dp: the page has 112, a song 78, and the room under it would take 32 and
        // the 24 dp navigation bar. So it gives 22 of its 32, and the song rests whole, 10 dp over the navigation bar.
        show(allBroken.copy(history = recent(8), playingNow = null, intercepted = emptySet(), canFollowApps = true, reminder = Reminder()))
        scrollPage(100_000f)
        assertWhole(song(7), "Song 7")
        val bottom = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 24 - 10
        assertEquals("Song 7 at ${bounds(song(7))}, 10 dp over the navigation bar at ${bottom + 10}", bottom, bounds(song(7)).bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h378dp", fontScale = 2f)
    fun whereThePageHoldsTheLastSongAndAllTheRoomUnderItItKeepsAllOfIt() {
        // The page has 180 dp, a song 78, the room under it 32 and a 48 dp navigation bar: 158 in all, so nothing gives.
        show(mutableStateOf(allBroken.copy(history = recent(8), playingNow = null, intercepted = emptySet(), canFollowApps = true, reminder = Reminder())), navigation = 48)
        scrollPage(100_000f)
        val bottom = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - 48 - 32
        assertEquals("Song 7 at ${bounds(song(7))}, 32 dp over the navigation bar at ${bottom + 32}", bottom, bounds(song(7)).bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun overAPinnedBarTheLastSongEnds32dpOverIt() {
        // The bar takes the navigation bar's room, so the page doesn't take it again.
        show(mutableStateOf(allBroken.copy(history = recent(20), playingNow = null)), navigation = 48)
        assertTrue(pinned())
        scrollPage(100_000f)
        assertEquals("Song 19 at ${bounds(song(19))}, the page to ${page().bottom}", page().bottom - 32, bounds(song(19)).bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun overWhatsPlayingTheLastSongEnds32dpOverIt() {
        show(mutableStateOf(allBroken.copy(history = recent(20), intercepted = emptySet(), canFollowApps = true, reminder = Reminder())), navigation = 48)
        scrollPage(100_000f)
        assertEquals("Song 19 at ${bounds(song(19))}, the page to ${page().bottom}", page().bottom - 32, bounds(song(19)).bottom, 1f)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun aPageWithNothingAtTheBottomEnds32dpOverTheNavigationBar() {
        // As Settings and the fix steps: the page keeps clear of the navigation bar, so its end doesn't again.
        showContent(navigation = 48) {
            CrosstuneTheme {
                Page(title = "Plain") { repeat(30) { Text("Row $it", Modifier.height(48.dp)) } }
            }
        }
        assertEquals(914f - 48f, page().bottom, 0.5f)
        scrollPage(100_000f)
        val last = bounds(compose.onNode(hasText("Row 29")))
        assertEquals("Row 29 at $last, the page to ${page().bottom}", page().bottom - 32, last.bottom, 1f)
    }

    @Test
    fun aSongAtTheEndOfThePageStaysThereAsTheLastFixTakesTheBarFromIt() = songStaysAsTheLastFixGoes(short = 0f)

    @Test
    fun aSongJustShortOfTheEndOfThePageStaysThereAsTheLastFixTakesTheBarFromIt() = songStaysAsTheLastFixGoes(short = 60f)

    /** Scrolled [short] of the page's end, the page, shorter by the bar, mustn't scroll on by the bar again. */
    private fun songStaysAsTheLastFixGoes(short: Float) {
        val allBroken = allBroken.copy(history = recent(20))
        val state = mutableStateOf(allBroken)
        show(state)
        assertFalse(pinned())
        scrollPage(100_000f)
        scrollPage(-short)
        val top = bounds(song(19)).top
        val tops = eachFrame(change = { state.value = allBroken.copy(intercepted = emptySet(), canFollowApps = true, reminder = Reminder()) }) {
            bounds(song(19)).top
        }
        assertTrue(compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().isEmpty())
        assertTrue("Song 19 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    fun aSongInSightAtTheEndOfThePageStaysThereAsSomethingToFixPutsTheBarInIt() {
        // Scrolled to the end, the page can only scroll on by the bar once it's laid out with it, so it's longer.
        val fixed = allBroken.copy(history = recent(20), intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        val state = mutableStateOf(allBroken.copy(history = recent(20)))
        show(state)
        state.value = fixed
        compose.waitForIdle()
        scrollPage(100_000f)
        val top = bounds(song(19)).top
        val tops = eachFrame(change = { state.value = allBroken.copy(history = recent(20)) }) { bounds(song(19)).top }
        assertFalse(pinned())
        assertTrue("Song 19 moved, frame by frame from $top: $tops", tops.all { abs(it - top) <= 1f })
    }

    @Test
    fun scrolledShortOfWhereTheBarComesInItComesInSight() = barComesInSightScrolledBy(3f)

    @Test
    fun scrolledShortOfTheBottomOfWhereTheBarComesInItComesInSight() = barComesInSightScrolledBy(20f)

    /**
     * The page scrolled [by] so little that where the bar comes in is in sight, or nearly: it shows it, rather than keep a few
     * pixels still. Where it comes in, 8 dp from the page's start, is in sight up to 8 px: the page stays where it is. Past
     * that, it scrolls back to 8, so the bar is at the top.
     */
    private fun barComesInSightScrolledBy(by: Float) {
        val fixed = allBroken.copy(history = recent(20), intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        val state = mutableStateOf(allBroken.copy(history = recent(20)))
        show(state)
        // The page's 8 dp at its top, then the bar's own 8 over the button.
        val top = bounds(fixBar()).top - page().top
        assertEquals(16f, top, 0.5f)
        state.value = fixed
        compose.waitForIdle()
        scrollPage(by)
        state.value = allBroken.copy(history = recent(20))
        compose.waitForIdle()
        assertFalse(pinned())
        assertWhole(fixBar(), "Things to fix, scrolled $by px")
        assertEquals(page().top + top - minOf(by, 8f), bounds(fixBar()).top, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun atANormalSizeTheBarIsReadOutAsSoonAsItComesWithWhatsPlaying() {
        val fixed = allBroken.copy(intercepted = emptySet(), canFollowApps = true, reminder = Reminder(), playingNow = null)
        val state = mutableStateOf(fixed)
        show(state)
        val readOut = eachFrame(frames = 30, change = { state.value = allBroken }) { pinnedBars() }
        // As on main, it's out of sight for the frame it's first laid out in.
        assertTrue("Pinned bars read out, frame by frame: $readOut", readOut.drop(1).all { it == 1 })
        assertTrue(pinned())
    }

    @Test
    fun untilItsPlacedThePinnedBarIsNeitherDrawnNorTappedNorReachedByTheRemote() {
        val place = FixBarPlace(scroll = ScrollState(0))
        var opened = 0
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CrosstuneTheme {
                Column(Modifier.background(Color.White)) {
                    Button(onClick = {}) { Text("Elsewhere") }
                    Box(Modifier.testTag("slot")) { FixBar(1, { opened++ }, modifier = place.pinnedBar) }
                }
            }
        }
        val slot = compose.onNodeWithTag("slot")
        fun drawn() = slot.captureToImage().toPixelMap().let { p -> (0 until p.width).any { x -> (0 until p.height).any { y -> p[x, y] != p[0, 0] } } }
        fun reached(): Boolean {
            byRemote()
            compose.onNode(hasText("Elsewhere") and hasClickAction()).requestFocus()
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
            return place.focused
        }
        // Laid out all the same, so it's measured for its place.
        assertTrue(bounds(slot).height > 0)
        assertFalse("Drawn before it's placed", drawn())
        slot.performTouchInput { click(center) }
        assertEquals("Tapped before it's placed", 0, opened)
        assertFalse("Reached by the remote before it's placed", reached())
        compose.runOnIdle { place.move(toPage = false) }
        compose.waitForIdle()
        assertTrue(drawn())
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Touch) }
        slot.performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals(1, opened)
        assertTrue(reached())
    }

    @Test
    fun theBarGoesInThePageWhenPinnedItLeavesItUnderAThirdOfTheWindow() {
        // Pinned, the bar takes its height from the page, and the navigation bar under it when nothing's playing.
        assertEquals(false, fixBarInPage(room = 424, window = 900, bar = 100, under = 24))
        assertEquals(true, fixBarInPage(room = 423, window = 900, bar = 100, under = 24))
        assertEquals(false, fixBarInPage(room = 400, window = 900, bar = 100, under = 0))
        assertEquals(true, fixBarInPage(room = 399, window = 900, bar = 100, under = 0))
        // Before the bar is laid out, nothing moves.
        assertNull(fixBarInPage(room = 0, window = 900, bar = 0, under = 0))
        // The page has to have room for all of it, or it stays pinned, where it can be tapped.
        assertEquals(true, fixBarInPage(room = 100, window = 900, bar = 100, under = 24))
        assertEquals(false, fixBarInPage(room = 99, window = 900, bar = 100, under = 24))
    }

    @Test
    fun theRoomUnderAPagesLastRowGivesWayWhereThePageIsShortButNeverTheNavigationBar() {
        // 32 over a 24 dp navigation bar, under a 78 dp row: the page holds all of it from 134 dp.
        assertEquals(56, endRoom(gap = 32, nav = 24, last = 78, shown = 400))
        assertEquals(56, endRoom(gap = 32, nav = 24, last = 78, shown = 134))
        assertEquals(55, endRoom(gap = 32, nav = 24, last = 78, shown = 133))
        assertEquals(25, endRoom(gap = 32, nav = 24, last = 78, shown = 103))
        assertEquals(24, endRoom(gap = 32, nav = 24, last = 78, shown = 102))
        assertEquals(24, endRoom(gap = 32, nav = 24, last = 78, shown = 82))
        // A page with no row marked keeps it all.
        assertEquals(56, endRoom(gap = 32, nav = 24, last = 0, shown = 56))
    }

    @Test
    fun thePageScrollsWithTheBarUnlessItWouldComeInJustOutOfSight() {
        // The bar, 100 tall, comes in 8 from the page's start.
        assertEquals(208, scrollWithBar(scroll = 108, top = 8, height = 100, gets = true))
        assertEquals(8, scrollWithBar(scroll = 107, top = 8, height = 100, gets = true))
        assertEquals(8, scrollWithBar(scroll = 9, top = 8, height = 100, gets = true))
        assertEquals(8, scrollWithBar(scroll = 8, top = 8, height = 100, gets = true))
        assertEquals(7, scrollWithBar(scroll = 7, top = 8, height = 100, gets = true))
        assertEquals(0, scrollWithBar(scroll = 0, top = 8, height = 100, gets = true))
        // Gone, it takes its height, as far as the page goes.
        assertEquals(8, scrollWithBar(scroll = 108, top = 8, height = 100, gets = false))
    }

    @Test
    @Config(qualifiers = "en-w560dp-h360dp", fontScale = 1f)
    fun aNavigationBarAtTheLeftKeepsThePageClearOfIt() {
        show(mutableStateOf(allBroken), navigation = 0, side = -48)
        assertEquals(48f, page().left, 0.5f)
        assertEquals(560f, page().right, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w560dp-h360dp", fontScale = 1f)
    fun aNavigationBarAtTheRightKeepsThePageClearOfIt() {
        show(mutableStateOf(allBroken), navigation = 0, side = 40)
        assertEquals(0f, page().left, 0.5f)
        assertEquals(520f, page().right, 0.5f)
    }

    @Test
    fun withANavigationBarAtTheLeftTheBarIsAsWideInBothPlacesSoItSettles() = settlesBesideANavigationBar(side = -48)

    @Test
    fun withANavigationBarAtTheRightTheBarIsAsWideInBothPlacesSoItSettles() = settlesBesideANavigationBar(side = 48)

    /**
     * Pinned under the full width and in the page between the window's sides, with a navigation bar at a [side], it was
     * 122 px tall in one and 236 in the other, so neither place held: it went back and forth for good.
     */
    private fun settlesBesideANavigationBar(side: Int) {
        show(mutableStateOf(allBroken), navigation = 0, side = side)
        assertEquals(1, compose.onAllNodesWithTag(FIX_BAR_TAG).fetchSemanticsNodes().size)
        val bar = bounds(fixBar())
        assertTrue("The bar at $bar, under the navigation bar", bar.left >= maxOf(-side, 0) && bar.right <= 200f - maxOf(side, 0))
    }

    @Test
    @Config(qualifiers = "en-w560dp-h300dp", fontScale = 1f)
    fun besideANavigationBarAtTheSideTheBarMovesOnceAsWhatsPlayingComesAndGoes() {
        // Pinned with nothing playing; a song takes the room it leaves the page, and it goes in the page, and back.
        val state = mutableStateOf(allBroken.copy(playingNow = null))
        show(state, navigation = 0, side = -48)
        assertTrue(pinned())
        val coming = placesEachFrame { state.value = allBroken }
        assertEquals("Where the bar is, frame by frame, as what's playing comes: $coming", 1, moves(true, coming))
        assertFalse(pinned())
        assertEquals(60f, bounds(fixBar()).left, 0.5f)
        val going = placesEachFrame { state.value = allBroken.copy(playingNow = null) }
        assertEquals("Where the bar is, frame by frame, as what's playing goes: $going", 1, moves(false, going))
        assertTrue(pinned())
        assertEquals(60f, bounds(fixBar()).left, 0.5f)
    }

    /** Frame by frame, whether the one bar of things to fix is pinned, or null where there isn't exactly one. */
    private fun placesEachFrame(change: () -> Unit): List<Boolean?> = eachFrame(change = change) {
        val bars = compose.onAllNodes(hasText(string(R.string.fix_title))).fetchSemanticsNodes().size
        if (bars == 1) pinnedBars() == 1 else null
    }

    /** How many times the bar moved, from pinned or not as it [was], in [places]; any frame without exactly one bar fails. */
    private fun moves(was: Boolean, places: List<Boolean?>): Int =
        (listOf(was) + places).zipWithNext().count { (before, now) -> assertNotNull("Not exactly one bar: $places", now); before != now }

    @Test
    @Config(qualifiers = "en-w560dp-h300dp", fontScale = 1f)
    fun inThePageBesideANavigationBarAtTheLeftTheBarKeepsClearOfIt() = inThePageBesideANavigationBar(side = -48)

    @Test
    @Config(qualifiers = "en-w560dp-h300dp", fontScale = 1f)
    fun inThePageBesideANavigationBarAtTheRightTheBarKeepsClearOfIt() = inThePageBesideANavigationBar(side = 40)

    /**
     * In landscape, pinned over what's playing the bar would leave the page under a third of the window, so it's in the
     * page, as wide as the page between the window's sides: a navigation bar at a [side] is clear of it.
     */
    private fun inThePageBesideANavigationBar(side: Int) {
        show(mutableStateOf(allBroken), navigation = 0, side = side)
        assertFalse(pinned())
        // The bar's own 12 dp each side, inside the room between the window's sides.
        assertEquals(maxOf(-side, 0) + 12f, bounds(fixBar()).left, 0.5f)
        assertEquals(560f - maxOf(side, 0) - 12f, bounds(fixBar()).right, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h310dp", fontScale = 2f)
    fun withOneSongInRecentItRestsWholeInAShortPageToo() {
        show(allBroken.copy(history = recent(1), playingNow = null, intercepted = emptySet(), canFollowApps = true, reminder = Reminder()))
        scrollPage(100_000f)
        assertWhole(song(0), "Song 0")
    }

    @Test
    fun aPagesLastRowTellsItsHeightUntilItsGone() {
        val end = PageEnd()
        val there = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalPageEnd provides end) {
                if (there.value) Box(Modifier.lastRow().height(50.dp).fillMaxWidth())
            }
        }
        assertEquals(50, end.last)
        there.value = false
        compose.waitForIdle()
        assertEquals(0, end.last)
    }

    @Test
    fun untilItsPlacedThePinnedBarIsntInAndroidsAccessibilityTree() {
        val place = FixBarPlace(scroll = ScrollState(0))
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            CrosstuneTheme {
                Column {
                    Text("Elsewhere")
                    FixBar(1, {}, modifier = place.pinnedBar)
                }
            }
        }
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        // What TalkBack finds with [text] in it, asking Android for each node by the semantics ids Compose numbers them with.
        // Compose's own tree for tests still has the bar's nodes while it isn't placed, so Android is asked about them too.
        fun spoken(text: String): Int {
            compose.waitForIdle()
            val provider = requireNotNull(view.accessibilityNodeProvider)
            val ids = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { it.id }
            return ids.mapNotNull { provider.createAccessibilityNodeInfo(it) }.count { it.text?.contains(text) == true }
        }
        assertEquals(1, spoken("Elsewhere"))
        assertEquals(0, spoken(string(R.string.fix_title)))
        compose.runOnIdle { place.move(toPage = false) }
        assertEquals(1, spoken(string(R.string.fix_title)))
    }

    @Test
    fun whatsPlayingIsMeasuredWholeAsItComesAndForgottenOnceItsGone() {
        val place = FixBarPlace(scroll = ScrollState(0))
        val there = mutableStateOf(false)
        compose.setContent {
            if (there.value) PlayingMeasured(place) { Box(Modifier.height(50.dp).fillMaxWidth()) }
        }
        assertEquals(0, place.playingRoom(playing = false))
        assertNull("Before it's measured", place.playingRoom(playing = true))
        there.value = true
        compose.waitForIdle()
        assertEquals(50, place.playingRoom(playing = true))
        assertEquals(0, place.playingRoom(playing = false))
        there.value = false
        compose.waitForIdle()
        assertNull("Once it's gone", place.playingRoom(playing = true))
    }

    /** Nothing to fix and nothing playing, five songs in Recent. */
    private val allFine = allBroken.copy(history = recent(5), playingNow = null, intercepted = emptySet(), canFollowApps = true, reminder = Reminder())

    private fun settings() = compose.onNode(hasContentDescription(string(R.string.settings_button)))

    /** At the page's start, whether [node] is over the page, as the top bar is as it scrolls with it, rather than above it, pinned. */
    private fun inThePage(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().positionInRoot.y >= page().top

    @Test
    @Config(qualifiers = "en-w320dp-h135dp", fontScale = 2f)
    fun onATvInAVeryShortWindowEachSongTheRemoteGoesToShowsWhole() {
        // Pinned, the top bar would take 64 of the 135 dp, and leave a song 71 of its 78 dp.
        show(mutableStateOf(allFine.copy(phone = Phone.TV)), insets = false)
        byRemote()
        settings().requestFocus()
        val songs = mutableListOf<String>()
        while (songs.size < 5) {
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
            val focused = compose.onNode(isFocused())
            val words = focused.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString()
            if (words.startsWith("Song ")) {
                songs += words
                assertWhole(focused, words)
                assertTrue("$words at ${bounds(focused)}, off the screen", bounds(focused).bottom <= 135f)
            }
            assertTrue("The remote went down to $songs and no further", compose.mainClock.currentTime < 60_000)
        }
        assertEquals(List(5) { "Song $it, Band" }, songs)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h198dp", fontScale = 2f)
    fun onAPhoneInAVeryShortWindowTheTopBarScrollsAwayAndTheLastSongShowsWhole() {
        // Pinned, the 116 dp top bar would leave the page 34 dp between the status bar and the navigation bar.
        show(allFine)
        assertTrue("The top bar at ${bounds(settings())}, under the status bar", bounds(settings()).top >= 24f)
        assertTrue(inThePage(settings()))
        // It goes up with the page, as far as the page goes.
        val top = bounds(settings()).top
        scrollPage(30f)
        assertEquals(top - 30f, bounds(settings()).top, 0.5f)
        scrollPage(100_000f)
        assertWhole(song(4), "Song 4")
        assertTrue("Song 4 ends at ${bounds(song(4)).bottom}, under the navigation bar from 174", bounds(song(4)).bottom <= 174f)
        settings().assertIsNotDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w200dp-h310dp", fontScale = 2f)
    fun inAShortWindowWhereThePageKeepsAThirdTheTopBarStaysPinned() {
        show(allFine)
        assertFalse(inThePage(settings()))
        song(4).performScrollTo()
        compose.waitForIdle()
        assertWhole(song(4), "Song 4")
        settings().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w411dp-h914dp", fontScale = 1f)
    fun atANormalSizeTheTopBarStaysPinnedOverThePage() {
        show(allFine)
        assertFalse(inThePage(settings()))
        // As on main: under the 24 dp status bar, the 64 dp top bar.
        assertEquals(88f, page().top, 0.5f)
        assertEquals(36f, bounds(settings()).top, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w320dp-h444dp", fontScale = 2f)
    fun theTopBarGoesIntoThePageAsTheWindowGetsVeryShortAndBackAsItGrows() {
        // In 130 dp the 64 dp top bar would leave a song 66 of its 78.
        val tall = mutableStateOf<Dp?>(130.dp)
        show(mutableStateOf(allFine.copy(phone = Phone.TV)), tall, insets = false)
        assertTrue(inThePage(settings()))
        tall.value = null
        compose.waitForIdle()
        assertFalse(inThePage(settings()))
        tall.value = 130.dp
        compose.waitForIdle()
        assertTrue(inThePage(settings()))
    }

    @Test
    fun theTopBarScrollsWithThePageOnlyWherePinnedItWouldLeaveItUnderAThirdOrUnderWhatItKeeps() {
        assertTrue(topBarPinned(room = 180, bar = 120, keeps = 0))
        assertFalse(topBarPinned(room = 180, bar = 121, keeps = 0))
        // At 200 dp and font 2.0, the 174 dp top bar a tall window has, under the status bar and over what's playing: 444 dp
        // keeps the bar of things to fix, 390 doesn't.
        assertTrue(topBarPinned(room = 444 - 24 - 102, bar = 174, keeps = 144))
        assertFalse(topBarPinned(room = 444 - 24 - 102, bar = 174, keeps = 145))
        assertFalse(topBarPinned(room = 390 - 24 - 102, bar = 174, keeps = 106))
        // With nothing to fix, 340 dp leaves a song 40 dp.
        assertFalse(topBarPinned(room = 340 - 24 - 102, bar = 174, keeps = 0))
        // No top bar, or one that already gave way to the keyboard.
        assertTrue(topBarPinned(room = 180, bar = 0, keeps = 0))
        assertTrue(topBarPinned(room = 60, bar = 0, keeps = 78))
    }

    @Test
    @Config(qualifiers = "en-w200dp-h340dp", fontScale = 2f)
    fun withASongPlayingInAShortWindowEachSongInRecentCanBeScrolledToWhole() = eachSongWhole(allFine.copy(playingNow = allBroken.playingNow))

    @Test
    @Config(qualifiers = "en-w200dp-h390dp", fontScale = 2f)
    fun withSomethingToFixAndASongPlayingInAShortWindowEachSongInRecentCanBeScrolledToWhole() = eachSongWhole(allBroken.copy(history = recent(5)))

    @Test
    @Config(qualifiers = "en-w200dp-h280dp", fontScale = 2f)
    fun inAShortWindowTheTopBarGoesIntoThePageAsASongStartsPlaying() {
        // With nothing playing, the page keeps 140 dp under the pinned top bar; with what's playing, 62.
        val state = mutableStateOf(allFine)
        show(state)
        assertFalse(inThePage(settings()))
        state.value = allFine.copy(playingNow = allBroken.playingNow)
        compose.waitForIdle()
        assertTrue(inThePage(settings()))
        eachSongScrolledToWhole()
    }

    @Test
    @Config(qualifiers = "en-w200dp-h298dp", fontScale = 2f)
    fun inAShortWindowTheTopBarGoesIntoThePageAsSomethingToFixComes() {
        // With a song playing, the page keeps 80 dp under the pinned top bar: a third of it, and a song, but not the bar of things to fix.
        val state = mutableStateOf(allFine.copy(playingNow = allBroken.playingNow))
        show(state)
        assertFalse(inThePage(settings()))
        state.value = allBroken.copy(history = recent(5))
        compose.waitForIdle()
        assertTrue(inThePage(settings()))
        eachSongScrolledToWhole()
    }

    @Test
    @Config(qualifiers = "en-w200dp-h298dp", fontScale = 2f)
    fun inAShortWindowTheTopBarIsPinnedAgainOnceAllsFixed() {
        val state = mutableStateOf(allBroken.copy(history = recent(5)))
        show(state)
        assertTrue(inThePage(settings()))
        state.value = allFine.copy(playingNow = allBroken.playingNow)
        compose.waitForIdle()
        assertFalse(inThePage(settings()))
    }

    /** With [state], each of the 5 songs in Recent can be scrolled into sight whole. */
    private fun eachSongWhole(state: UiState) {
        show(state)
        eachSongScrolledToWhole()
    }

    /** Each of the 5 songs in Recent can be scrolled into sight whole. */
    private fun eachSongScrolledToWhole() {
        repeat(5) {
            song(it).performScrollTo()
            compose.waitForIdle()
            assertWhole(song(it), "Song $it")
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h444dp", fontScale = 2f)
    fun onATvTheRemoteOnTheTopBarStaysThereAsTheTopBarMoves() {
        // In 130 dp the 64 dp top bar would leave a song 66 of its 78.
        val tall = mutableStateOf<Dp?>(130.dp)
        show(mutableStateOf(allFine.copy(phone = Phone.TV)), tall, insets = false)
        byRemote()
        settings().requestFocus()
        compose.waitForIdle()
        tall.value = null
        compose.waitForIdle()
        assertFalse(inThePage(settings()))
        settings().assertIsFocused()
        tall.value = 130.dp
        compose.waitForIdle()
        assertTrue(inThePage(settings()))
        settings().assertIsFocused()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h135dp", fontScale = 2f)
    fun onATvTheRemoteGoingUpToATopBarScrolledAwayBringsItBack() {
        show(mutableStateOf(allFine.copy(phone = Phone.TV)), insets = false)
        byRemote()
        song(4).requestFocus()
        compose.waitForIdle()
        settings().assertIsNotDisplayed()
        var presses = 0
        while (compose.onAllNodes(isFocused() and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty() && presses < 20) {
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
            compose.waitForIdle()
            presses++
        }
        val focused = compose.onNode(isFocused())
        assertWhole(focused, "${focused.fetchSemanticsNode().config}")
        assertTrue("The remote is on ${bounds(focused)}, off the screen", bounds(focused).top >= 0f)
    }

    @Test
    fun aPageWithoutATitleStartsAtTheTopOfTheWindow() {
        showContent(insets = false) {
            CrosstuneTheme { Page(title = null) { Text("First") } }
        }
        assertEquals(0f, bounds(compose.onNodeWithText("First")).top, 0.5f)
    }

    /** A title that takes four rows at 200 dp and font 2.0: 266 dp of the top bar, over two thirds of 380. */
    private val longTitle = "Every thing that can be fixed here"

    @Test
    @Config(qualifiers = "en-w200dp-h380dp", fontScale = 2f)
    fun aPagesTallTopBarScrollsWithItInAVeryShortWindow() {
        showContent(insets = false) {
            CrosstuneTheme { Page(title = longTitle, navigationIcon = { BackIcon() }) { repeat(30) { Text("Row $it", Modifier.height(48.dp)) } } }
        }
        assertTrue(inThePage(back()))
    }

    @Test
    @Config(qualifiers = "en-w200dp-h380dp", fontScale = 2f)
    fun aLongListsTallTopBarScrollsWithTheListInAVeryShortWindow() {
        showContent(insets = false) {
            CrosstuneTheme {
                LazyPage(title = longTitle, navigationIcon = { BackIcon() }, listState = rememberLazyListState()) {
                    items(30) { Text("Row $it", Modifier.height(48.dp)) }
                }
            }
        }
        assertTrue(inThePage(back()))
        assertTrue("Row 0 at ${bounds(compose.onNodeWithText("Row 0"))}, under the top bar to ${bounds(back()).bottom}", bounds(compose.onNodeWithText("Row 0")).top >= bounds(back()).bottom)
        val top = bounds(back()).top
        scrollPage(20f)
        assertEquals(top - 20f, bounds(back()).top, 0.5f)
        scrollPage(400f)
        back().assertIsNotDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h380dp", fontScale = 1f)
    fun aLazyPageKeepsTheRoomAboveNavigationAndFollowsItsNewList() {
        val keeps = mutableStateOf(0)
        val other = mutableStateOf(false)
        val title = mutableStateOf("One")
        val lead = mutableStateOf(false)
        val first = mutableStateOf("First")
        showContent {
            CrosstuneTheme {
                val one = rememberLazyListState()
                val two = rememberLazyListState()
                val text = first.value
                val icon: @Composable () -> Unit = if (lead.value) { { Text("Up") } } else { { BackIcon() } }
                LazyPage(title.value, icon, if (other.value) two else one, keeps.value) {
                    item { Text(text) }
                    items(30) { Text("Row $it", Modifier.height(48.dp)) }
                }
            }
        }
        assertFalse(inThePage(back()))
        // The 24 dp navigation bar is already out of the room the list can use.
        keeps.value = page().height.toInt() + 1
        compose.waitForIdle()
        assertTrue(inThePage(back()))
        scrollPage(200f)
        back().assertIsNotDisplayed()
        other.value = true
        compose.waitForIdle()
        back().assertIsDisplayed()
        compose.onNodeWithText("First").assertIsDisplayed()
        first.value = "Next"
        compose.onNodeWithText("Next").assertIsDisplayed()
        title.value = "Two"
        compose.onNodeWithText("Two").assertIsDisplayed()
        lead.value = true
        compose.onNodeWithText("Up").assertIsDisplayed()
    }

    private fun back() = compose.onNode(hasContentDescription(string(R.string.back_button)))

    @Composable
    private fun BackIcon() = IconButton(onClick = {}) { AppIcon(R.drawable.ic_arrow_back, contentDescription = string(R.string.back_button)) }

    @Test
    @Config(qualifiers = "en-w200dp-h280dp", fontScale = 2f)
    fun withTheTopBarInThePageTheBarComesInSightUnderIt() {
        val fixed = allBroken.copy(history = recent(20), intercepted = emptySet(), canFollowApps = true, reminder = Reminder())
        val state = mutableStateOf(allBroken.copy(history = recent(20)))
        show(state)
        assertTrue(inThePage(settings()))
        assertFalse(pinned())
        // Under the top bar, the page's 8 dp, then the bar's own 8 over the button: out of sight under it, to start with.
        val top = fixBar().fetchSemanticsNode().positionInRoot.y - page().top
        assertEquals(92f + 8f + 8f, top, 0.5f)
        state.value = fixed
        compose.waitForIdle()
        // Just past where the bar comes in: it comes in at the top, in sight, as the page scrolls back to it.
        scrollPage(top - 8f + 3f)
        state.value = allBroken.copy(history = recent(20))
        compose.waitForIdle()
        assertWhole(fixBar(), "Things to fix")
        assertEquals(page().top + 8f, bounds(fixBar()).top, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w320dp-h135dp", fontScale = 2f)
    fun onATvWherePinnedTheTopBarWouldLeaveUnderASongItScrollsWithThePageFromTheFirstFrame() {
        // Pinned, the 64 dp top bar would leave the page 71 dp, over a third of 135 but under a song's 78.
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(allFine.copy(phone = Phone.TV)), insets = false)
        val eachFrame = List(30) {
            compose.mainClock.advanceTimeByFrame()
            bounds(settings())
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue(inThePage(settings()))
        assertTrue("The top bar's Settings, frame by frame: $eachFrame", eachFrame.all { it == bounds(settings()) })
        repeat(5) {
            song(it).performScrollTo()
            compose.waitForIdle()
            assertWhole(song(it), "Song $it")
        }
    }
    /** [text], drawn whole, as its own words: the bar reads out as one, so it's found in the tree unmerged. */
    private fun assertDrawnWhole(text: String, where: String) =
        assertWhole("$text $where", text, compose.onNode(hasText(text), useUnmergedTree = true).textLayout())

    @Test
    @Config(qualifiers = "en-w200dp-h400dp", fontScale = 2f)
    fun inAShortNarrowWindowThingsToFixAndRecentBreakOnlyBetweenWords() = labelsBreakBetweenWords("at 200 x 400 dp")

    @Test
    @Config(qualifiers = "en-w200dp-h280dp", fontScale = 2f)
    fun inAShorterNarrowWindowThingsToFixAndRecentBreakOnlyBetweenWords() = labelsBreakBetweenWords("at 200 x 280 dp")

    /** Issue #1528: they broke as "Thing / s to / fix" and "Rece / nt". */
    private fun labelsBreakBetweenWords(where: String) {
        show(allBroken)
        assertDrawnWhole(string(R.string.fix_title), where)
        assertDrawnWhole(string(R.string.history_title), where)
    }

    private fun title() = compose.onNode(hasText(string(R.string.app_name)), useUnmergedTree = true)

    @Test
    @Config(qualifiers = "en-w200dp-h400dp", fontScale = 2f)
    fun inAShortNarrowWindowTheTitleIsOneLineBesideTheLogo() {
        titleOnOneLineBesideTheLogo()
        // It took two lines under the logo, over the actions on a row of their own: 174 of the 400 dp, under the status bar.
        assertTrue("The page starts at ${page().top} dp", page().top - 24f <= 400f / 3)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h280dp", fontScale = 2f)
    fun inAShorterNarrowWindowTheTitleIsOneLineBesideTheLogo() = titleOnOneLineBesideTheLogo()

    @Test
    @Config(qualifiers = "en-w200dp-h479dp", fontScale = 2f)
    fun theLastShortHeightFitsTheTitleOnOneLine() = titleOnOneLineBesideTheLogo()

    @Test
    @Config(qualifiers = "en-w200dp-h480dp", fontScale = 2f)
    fun at480DpTheTitleKeepsItsFullSizeEvenWhenItWraps() {
        show(allBroken)
        val drawn = title().textLayout()
        assertEquals(AppTypography.titleLarge.fontSize, drawn.layoutInput.style.fontSize)
        assertTrue("The full title uses a second line", drawn.lineCount > 1)
    }

    /** One line, beside the logo, at the largest size, a quarter sp a step, that keeps it to one: its own takes two. */
    private fun titleOnOneLineBesideTheLogo() {
        show(allBroken)
        val drawn = title().textLayout()
        assertEquals("The title's lines", 1, drawn.lineCount)
        assertWhole("The title", string(R.string.app_name), drawn)
        val logo = bounds(compose.onNodeWithTag(LOGO_TAG, useUnmergedTree = true))
        val words = bounds(title())
        assertTrue("The logo at $logo, beside the title at $words", logo.right <= words.left && logo.top < words.bottom && logo.bottom > words.top)
        val input = drawn.layoutInput
        val measurer = TextMeasurer(input.fontFamilyResolver, input.defaultLocaleList, input.density, input.layoutDirection, 0)
        fun linesAt(size: Float) = measurer.measure(input.text, input.style.copy(fontSize = size.sp), constraints = input.constraints)
        val own = AppTypography.titleLarge.fontSize.value
        assertTrue("At its own size, the title's one line", linesAt(own).lineCount > 1)
        val largest = generateSequence(own) { it - 0.25f }.first { linesAt(it).lineCount == 1 }
        val width = linesAt(largest).let { it.getLineRight(0) - it.getLineLeft(0) }
        assertEquals("The title drawn at $largest sp", width, drawn.getLineRight(0) - drawn.getLineLeft(0), 0.5f)
    }

    @Test
    @Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
    fun inATallNarrowWindowTheTitleKeepsItsSize() {
        show(allBroken)
        assertEquals(AppTypography.titleLarge.fontSize, title().textLayout().layoutInput.style.fontSize)
    }

    @Test
    @Config(qualifiers = "en-w914dp-h411dp", fontScale = 2f)
    fun inAShortWideWindowWhereTheTitleFitsALineItKeepsItsSize() {
        show(allBroken)
        val drawn = title().textLayout()
        assertEquals(AppTypography.titleLarge.fontSize, drawn.layoutInput.style.fontSize)
        assertEquals(1, drawn.lineCount)
    }
}

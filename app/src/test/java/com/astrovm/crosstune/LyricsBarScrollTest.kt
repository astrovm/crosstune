package com.astrovm.crosstune

import android.app.Application
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lyrics bar in a window too narrow for all its tools, at the largest font: it scrolls under a finger, a keyboard and a remote,
 * fades out at an end with tools past it, and keeps where it was scrolled to while it fades away and back, until the song changes
 * (Issue #1404).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w200dp-h800dp", fontScale = 2f)
class LyricsBarScrollTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val song = MusicMetadata("River Road", "The Walkers")

    private val lines = listOf(LyricLine(1_000, "Walking down the river road"), LyricLine(5_000, "Singing to the morning light"))

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(onPlayPause = { calls += "play or pause" }, onPlayResult = { calls += "play here" })

    /** Offline, with timed words a paused app's song follows: seven of the bar's slots. */
    private fun following(playing: Boolean = false, phone: Phone = Phone.OTHER) = UiState(
        lyricsFor = song,
        lyrics = lines.joinToString("\n") { it.text },
        lyricLines = lines,
        following = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = playing), "Spotify", canSeek = true),
        canFollowApps = true,
        offline = true,
        phone = phone
    )

    /**
     * The fullest bar: a found song's words, followed by a clock with no app to say which, so it can still play in its app from
     * here and the microphone offers to listen along. Eight slots, the offline mark among them.
     */
    private val eight = UiState(
        result = song,
        lyricsFor = song,
        selectedDestination = Destination.Service(MusicService.TIDAL),
        installed = setOf(MusicService.TIDAL),
        lyrics = lines.joinToString("\n") { it.text },
        lyricLines = lines,
        following = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = false), null, canSeek = false),
        canFollowApps = true,
        offline = true
    )

    private fun string(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private val followingTools get() = listOf(R.string.lyrics_learn, R.string.lyrics_study, R.string.visuals_show, R.string.floating_float, R.string.lyrics_sync).map { string(it) } +
        string(R.string.lyrics_following_app, "Spotify")

    private val eightTools get() = listOf(R.string.lyrics_learn, R.string.lyrics_study, R.string.visuals_show, R.string.floating_float, R.string.lyrics_sync, R.string.lyrics_listen_along)
        .map { string(it) } + string(R.string.play_in_background, string(MusicService.TIDAL.labelRes))

    private fun show(state: UiState, keys: Boolean = false) {
        composeRule.setContent {
            // A keyboard's or a remote's: Robolectric starts as a touch screen, where buttons take no focus.
            if (keys) {
                val input = LocalInputModeManager.current
                remember { input.requestInputMode(InputMode.Keyboard) }
            }
            CrosstuneTheme { LyricsScreen(state, actions) }
        }
        composeRule.waitForIdle()
    }

    private fun tool(name: String) = composeRule.onNode(hasContentDescription(name))

    private val bar get() = composeRule.onNodeWithTag(LYRICS_BAR_TAG)

    private fun ends(): BarEnds = bar.fetchSemanticsNode().config[BarEndsFaded]

    /** Where a finger takes [node]: an icon button draws 40 dp and takes touches 48 dp across. */
    private fun touch(node: SemanticsNodeInteraction) = with(composeRule.density) {
        node.fetchSemanticsNode().touchBoundsInRoot.let { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) }
    }

    /** [name] is drawn whole in the bar, where it can be seen and tapped, and takes a finger's width of touches. */
    private fun assertInSight(name: String) {
        val wide = touch(tool(name))
        val shown = tool(name).getUnclippedBoundsInRoot()
        val pill = bar.getUnclippedBoundsInRoot()
        assertTrue("$name takes touches ${wide.right - wide.left} wide", wide.right - wide.left >= 48.dp)
        assertTrue("$name is at ${shown.left}..${shown.right}, the bar ${pill.left}..${pill.right}", shown.left >= pill.left - 0.5.dp && shown.right <= pill.right + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun at240DpTheEndWithToolsPastItFadesAndScrolledToTheEndTheStartDoes() {
        show(following())
        assertEquals(BarEnds(start = false, end = true), ends())
        tool(followingTools.last()).performScrollTo()
        assertEquals(BarEnds(start = true, end = false), ends())
        // Back at the start, past the offline mark too.
        swipe(toEnd = false)
        assertEquals(BarEnds(start = false, end = true), ends())
    }

    @Test
    @Config(qualifiers = "ar-w240dp-h800dp", fontScale = 2f)
    fun inArabicTooTheEndWithToolsPastItFades() {
        show(following())
        assertEquals(BarEnds(start = false, end = true), ends())
        tool(followingTools.last()).performScrollTo()
        assertEquals(BarEnds(start = true, end = false), ends())
        // Back at the start, past the offline mark too.
        swipe(toEnd = false)
        assertEquals(BarEnds(start = false, end = true), ends())
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
    fun whereEveryToolFitsNeitherEndFades() {
        show(following().copy(offline = false))
        assertEquals(BarEnds(start = false, end = false), ends())
    }

    @Test
    @Config(qualifiers = "en-w960dp-h540dp")
    fun onATvNeitherEndFades() {
        show(following(phone = Phone.TV))
        assertEquals(BarEnds(start = false, end = false), ends())
    }

    /** Where the bar's tools show: the bar less its own inset at each end. */
    private fun view(): DpRect = bar.getUnclippedBoundsInRoot().let { DpRect(it.left + INSET, it.top, it.right - INSET, it.bottom) }

    /** [name], which the keyboard or the remote is on, is in view and clear of each fade showing. */
    private fun assertClearOfTheFades(name: String) {
        val tool = tool(name).getUnclippedBoundsInRoot()
        val view = view()
        val faded = ends()
        val ltr = bar.fetchSemanticsNode().layoutInfo.layoutDirection == LayoutDirection.Ltr
        // The fades at the left and at the right, as the language reads.
        val left = if (ltr) faded.start else faded.end
        val right = if (ltr) faded.end else faded.start
        assertTrue("$name at ${tool.left}..${tool.right} is in the view ${view.left}..${view.right}", tool.left >= view.left - 0.5.dp && tool.right <= view.right + 0.5.dp)
        if (left) assertTrue("$name at ${tool.left} is under the left fade, to ${view.left + FADE}", tool.left >= view.left + FADE - 0.5.dp)
        if (right) assertTrue("$name at ${tool.right} is under the right fade, from ${view.right - FADE}", tool.right <= view.right - FADE + 0.5.dp)
    }

    /** Tab from tool to tool in an overflowing bar: each, once on it, is clear of the fades. */
    private fun tabClearOfTheFades() {
        show(following(), keys = true)
        tool(followingTools.first()).requestFocus()
        composeRule.waitForIdle()
        var faded = 0
        for (name in followingTools.drop(1)) {
            composeRule.onRoot().performKeyInput { pressKey(Key.Tab) }
            composeRule.waitForIdle()
            tool(name).assertIsFocused()
            assertClearOfTheFades(name)
            if (ends().start || ends().end) faded++
        }
        assertTrue("the bar never overflowed", faded > 0)
    }

    @Test
    fun aToolTheKeyboardComesToScrollsClearOfTheFades() = tabClearOfTheFades()

    @Test
    @Config(qualifiers = "ar-w200dp-h800dp", fontScale = 2f)
    fun inArabicTooAToolTheKeyboardComesToScrollsClearOfTheFades() = tabClearOfTheFades()

    /** A TV in a window too narrow for the bar, as a split screen gives: the remote walks it, each tool clear of the fades. */
    @Test
    @Config(qualifiers = "en-w240dp-h540dp")
    fun onAnOverflowingTvBarEachToolTheRemoteComesToIsClearOfTheFades() {
        show(following(phone = Phone.TV), keys = true)
        tool(followingTools.first()).assertIsFocused()
        assertEquals(BarEnds(start = false, end = true), ends())
        for (name in followingTools.drop(1)) {
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.waitForIdle()
            tool(name).assertIsFocused()
            assertClearOfTheFades(name)
        }
        assertEquals(BarEnds(start = true, end = false), ends())
    }

    /**
     * At 240 dp the bar spreads its whole tools so the next one, the visuals', peeks out under the fade: its icon is drawn there,
     * fainter than a whole tool's.
     */
    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun at240DpTheNextToolPeeksOutUnderTheFade() {
        show(following())
        val image = bar.captureToImage().asAndroidBitmap()
        val pill = bar.getUnclippedBoundsInRoot()
        fun px(dp: androidx.compose.ui.unit.Dp) = with(composeRule.density) { dp.toPx() }.toInt()
        val middle = image.height / 2
        val viewEnd = image.width - px(INSET)
        // The bar's own colour, in its inset past the tools.
        val ground = image.getPixel(viewEnd + px(INSET) / 2, middle)
        fun ink(x: Int, y: Int) = image.getPixel(x, y).let { maxOf(abs(Color.red(it) - Color.red(ground)), abs(Color.green(it) - Color.green(ground)), abs(Color.blue(it) - Color.blue(ground))) }
        fun inkOver(from: Int, to: Int) = (from until to).maxOf { x -> (middle - px(ICON) / 2..middle + px(ICON) / 2).maxOf { y -> ink(x, y) } }
        val peeking = tool(string(R.string.visuals_show)).getUnclippedBoundsInRoot()
        assertTrue("the visuals' button starts at ${peeking.left}, past the bar's end at ${pill.right - INSET}", peeking.left < pill.right - INSET)
        assertTrue("the visuals' button ends at ${peeking.right}, inside the bar's end at ${pill.right - INSET}", peeking.right > pill.right - INSET)
        val learn = tool(string(R.string.lyrics_learn)).getUnclippedBoundsInRoot()
        val whole = inkOver(px(learn.left - pill.left), px(learn.right - pill.left))
        val peek = inkOver(viewEnd - px(FADE), viewEnd)
        assertTrue("under the fade, the peeking icon is drawn: ink $peek", peek > DRAWN)
        assertTrue("under the fade, the peeking icon is fainter than a whole one: ink $peek, whole $whole", peek < whole * 4 / 5)
    }

    /**
     * A cover found later for the song playing is still that song: the bar stays where it was scrolled to. Another name, another
     * singer or another link, each on its own, is another song, which starts at the bar's start.
     */
    @Test
    fun aCoverFoundLaterLeavesTheBarWhereItWas() {
        var shown by mutableStateOf(following())
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, actions) } }
        tool(followingTools.last()).performScrollTo()
        composeRule.waitForIdle()
        assertEquals(BarEnds(start = true, end = false), ends())
        val covered = song.copy(artworkUrl = "https://covers.example/river-road.jpg")
        shown = shown.copy(lyricsFor = covered)
        composeRule.waitForIdle()
        assertInSight(followingTools.last())
        assertEquals(BarEnds(start = true, end = false), ends())
        val renamed = covered.copy(title = "River Road Again")
        val resung = renamed.copy(artist = "The Runners")
        val elsewhere = resung.copy(url = "https://music.example/another-river-road")
        for (another in listOf(renamed, resung, elsewhere)) {
            tool(followingTools.last()).performScrollTo()
            composeRule.waitForIdle()
            assertEquals(BarEnds(start = true, end = false), ends())
            shown = shown.copy(lyricsFor = another)
            composeRule.waitForIdle()
            assertEquals("the bar for $another", BarEnds(start = false, end = true), ends())
        }
    }

    /**
     * Two recordings a player names by its own ids, with the same title and artist and no link, as a live take and the studio one,
     * are two songs: the second's bar starts at its start.
     */
    @Test
    fun anotherRecordingOfTheSameSongStartsTheBarOver() {
        val studio = song.copy(recordingId = "com.spotify.music:studio")
        var shown by mutableStateOf(following().copy(lyricsFor = studio))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, actions) } }
        tool(followingTools.last()).performScrollTo()
        composeRule.waitForIdle()
        assertEquals(BarEnds(start = true, end = false), ends())
        shown = shown.copy(lyricsFor = studio.copy(recordingId = "com.spotify.music:live"))
        composeRule.waitForIdle()
        assertEquals(BarEnds(start = false, end = true), ends())
    }

    /** A finger swipes the bar along to its last tool, which a tap then plays or pauses. */
    private fun swipeToTheLastAndTapIt() {
        show(following())
        // Across the middle of the bar, clear of the screen's edge, where a swipe is Back; as many times as it takes, as a finger would.
        swipe(toEnd = true)
        assertInSight(followingTools.last())
        assertEquals(BarEnds(start = true, end = false), ends())
        tool(followingTools.last()).performTouchInput { click() }
        assertEquals(listOf("play or pause"), calls)
    }

    @Test
    fun at200DpAFingerSwipesTheBarToItsLastToolAndTapsIt() = swipeToTheLastAndTapIt()

    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun at240DpAFingerSwipesTheBarToItsLastToolAndTapsIt() = swipeToTheLastAndTapIt()

    /** A keyboard's Tab goes from tool to tool, each brought into sight as it's reached. */
    @Test
    fun theKeyboardBringsEachToolIntoSightAsItComesToIt() {
        show(following(), keys = true)
        val first = tool(followingTools.first())
        first.requestFocus()
        composeRule.waitForIdle()
        for (name in followingTools.drop(1)) {
            composeRule.onRoot().performKeyInput { pressKey(Key.Tab) }
            composeRule.waitForIdle()
            tool(name).assertIsFocused()
            assertInSight(name)
        }
    }

    /** A TV's remote starts on the bar's first tool and walks it to its last, Right by Right. */
    @Test
    @Config(qualifiers = "en-w960dp-h540dp")
    fun aTvsRemoteWalksTheWholeBar() {
        show(following(phone = Phone.TV), keys = true)
        tool(followingTools.first()).assertIsFocused()
        for (name in followingTools.drop(1)) {
            composeRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            composeRule.waitForIdle()
            tool(name).assertIsFocused()
            assertInSight(name)
        }
    }

    /** The fullest bar's eight slots each come into sight a finger wide, and the last plays the song in its app. */
    private fun everyOneOfEightComesIntoSight() {
        show(eight)
        for (name in eightTools) {
            tool(name).performScrollTo()
            assertInSight(name)
        }
        tool(eightTools.last()).performTouchInput { click() }
        assertEquals(listOf("play here"), calls)
    }

    @Test
    fun at200DpEveryOneOfEightToolsComesIntoSight() = everyOneOfEightComesIntoSight()

    @Test
    @Config(qualifiers = "en-w240dp-h800dp", fontScale = 2f)
    fun at240DpEveryOneOfEightToolsComesIntoSight() = everyOneOfEightComesIntoSight()

    /** While the song plays, the bar fades away and comes back where it was scrolled to; the next song's starts at its start. */
    @Test
    fun theBarKeepsWhereItWasScrolledToUntilTheSongChanges() {
        var shown by mutableStateOf(following())
        composeRule.setContent { CrosstuneTheme { LyricsScreen(shown, actions) } }
        tool(followingTools.last()).performScrollTo()
        assertInSight(followingTools.last())
        // The song plays.
        shown = following(playing = true)
        passes(100)
        // Untouched, the bar goes.
        passes(TOOLS_AWAY_MS)
        assertTrue(composeRule.onAllNodes(hasContentDescription(followingTools.first())).fetchSemanticsNodes().isEmpty())
        // A touch on the song's side of the screen brings it back, where it was.
        composeRule.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        passes(TOOLS_BACK_MS)
        assertInSight(followingTools.last())
        assertEquals(BarEnds(start = true, end = false), ends())
        // The next song starts at the bar's start.
        shown = shown.copy(lyricsFor = MusicMetadata("Morning Light", "The Walkers"))
        passes(TOOLS_BACK_MS)
        assertInSight(followingTools.first())
        assertEquals(BarEnds(start = false, end = true), ends())
        assertFalse(calls.isNotEmpty())
    }

    /**
     * A finger across the middle of the bar, clear of the screen's edge, where a swipe is Back, toward its end or its start as the
     * language reads, as many times as it takes to get there.
     */
    private fun swipe(toEnd: Boolean) {
        val leftward = toEnd == (bar.fetchSemanticsNode().layoutInfo.layoutDirection == LayoutDirection.Ltr)
        repeat(SWIPES) {
            bar.performTouchInput { if (leftward) swipeLeft(startX = width * 0.8f, endX = width * 0.2f) else swipeRight(startX = width * 0.2f, endX = width * 0.8f) }
            composeRule.waitForIdle()
        }
    }

    private fun passes(ms: Long) {
        composeRule.mainClock.advanceTimeBy(ms)
        composeRule.waitForIdle()
    }

    private companion object {
        /** The bar's own inset at each end, past its tools. */
        val INSET = 6.dp

        /** How far in from an end of the bar its tools fade. */
        val FADE = 20.dp

        /** A bar icon's size. */
        val ICON = 22.dp

        /** Ink enough to be seen, out of 255. */
        const val DRAWN = 24

        /** Swipes across the bar, enough to reach its far end at 200 dp, where it's furthest. */
        const val SWIPES = 3

        /** Past the five seconds the tools stay and their fade. */
        const val TOOLS_AWAY_MS = 6_000L

        /** Past their fade back in. */
        const val TOOLS_BACK_MS = 600L
    }
}

package com.astrovm.crosstune

import android.app.Application
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * The lyrics screen in a window as narrow as a split screen or a floating window gives, at the largest font a phone has, with
 * the fullest bar there is: the song's header shows at least the start of its title beside the way back, and each of the
 * bar's buttons keeps a whole touch target (Issue #1404). Wider, and on a TV, both are as they were.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsNarrowWindowTest(private val language: String, private val widthDp: Int, private val tv: Boolean) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} dp tv={2}")
        fun windows(): List<Array<Any>> =
            listOf("ko", "de", "ja").flatMap { language -> listOf(200, 240, 360).map { arrayOf<Any>(language, it, false) } + listOf(arrayOf<Any>(language, 960, true)) }
    }

    @get:Rule
    val composeRule = createComposeRule()

    private val titles = mapOf("ko" to "봄날의 노래를 불러요", "de" to "Frühlingsgefühle am Fluss", "ja" to "春の日の歌をうたう")

    private val title get() = titles.getValue(language)

    private val lines = listOf(LyricLine(1_000, "Walking down the river road"), LyricLine(5_000, "Singing to the morning light"))

    /** Every tool the bar can hold at once: offline, timed words that a paused app's song can be put in time with. */
    private val state get() = UiState(
        lyricsFor = MusicMetadata(title, "Die Wanderer"),
        lyrics = lines.joinToString("\n") { it.text },
        lyricLines = lines,
        following = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true),
        canFollowApps = true,
        offline = true,
        phone = if (tv) Phone.TV else Phone.OTHER
    )

    private val buttons get() = listOf(
        string(R.string.lyrics_learn),
        string(R.string.lyrics_study),
        string(R.string.visuals_show),
        string(R.string.floating_float),
        string(R.string.lyrics_sync),
        string(R.string.lyrics_following_app, "Spotify")
    )

    private fun string(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private lateinit var measurer: TextMeasurer
    private lateinit var style: TextStyle

    private fun show() {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h${if (tv) 540 else 800}dp")
        RuntimeEnvironment.setFontScale(if (tv) 1f else 2f)
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                style = MaterialTheme.typography.titleMedium
                LyricsScreen(state, ScreenActions())
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun theHeaderShowsTheStartOfTheTitle() {
        show()
        val shown = composeRule.onNode(hasText(title), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val start = measurer.measure(title.take(1) + "…", style).size.width
        val room = with(composeRule.density) { (shown.right - shown.left).toPx() }
        println("measure $language $widthDp tv=$tv title ${shown.right - shown.left} wide, its first letter and … need ${with(composeRule.density) { start.toDp() }}")
        assertTrue("the title has $room px, its first letter and … need $start", room >= start)
        // The cover keeps its place beside the title wherever both fit: 240 dp and wider, and on a TV.
        val song = composeRule.onNodeWithTag(LYRICS_SONG_TAG).getUnclippedBoundsInRoot()
        assertEquals("where the title starts in the song", if (widthDp < 240) 4f else 66f, (shown.left - song.left).value, 0.5f)
    }

    @Test
    fun everyBarButtonKeepsAWholeTouchTarget() {
        show()
        val window = composeRule.onRoot().getUnclippedBoundsInRoot()
        // Where a finger takes each: an icon button draws 40 dp and takes touches 48 dp across.
        fun touch(name: String) = with(composeRule.density) {
            composeRule.onNode(hasContentDescription(name)).fetchSemanticsNode().touchBoundsInRoot.let { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) }
        }
        // Each is brought into the window, whole, to be tapped, clear of the one before it, which is still beside it.
        val bounds = buttons.map { name ->
            composeRule.onNode(hasContentDescription(name)).performScrollTo()
            name to touch(name)
        }
        bounds.forEach { (name, it) -> println("measure $language $widthDp tv=$tv $name: ${it.left}..${it.right} (${it.right - it.left}) x ${it.bottom - it.top}") }
        for ((name, it) in bounds) {
            assertTrue("$name is ${it.right - it.left} wide", it.right - it.left >= 48.dp)
            assertTrue("$name is ${it.bottom - it.top} high", it.bottom - it.top >= 48.dp)
            assertTrue("$name is at ${it.left}..${it.right} of ${window.left}..${window.right}", it.left >= window.left && it.right <= window.right)
        }
        for ((before, after) in buttons.zipWithNext()) {
            composeRule.onNode(hasContentDescription(after)).performScrollTo()
            assertTrue("$before overlaps $after", touch(before).right <= touch(after).left + 0.5.dp)
        }
        // A TV's bar, which fits, starts where it did before the bar could scroll.
        if (tv) assertEquals(360f, bounds.first().second.left.value, 0.5f)
    }
}

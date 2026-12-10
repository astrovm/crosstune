package com.astrovm.crosstune

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The Study menu on the bar, and the sheet of the song's lines to choose which to learn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsStudyTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("River Road", "The Walkers")
    private val calls = mutableListOf<String>()
    private val words = listOf("Walking down", "Walking down", "la la la", "Home again")

    private val actions = ScreenActions(
        onPractiseSong = { calls += "practise" },
        onChordsChange = { calls += "chords $it" },
        onChooseLines = { add, remove, practise -> calls += "choose $add ${remove.map { it.text }} $practise" }
    )

    private fun kept(text: String, line: String? = null, translation: String? = "meaning") =
        SavedLine(text, translation = translation, title = song.title, artist = song.artist, line = line)

    private fun open(saved: List<SavedLine> = emptyList(), learning: Learning = Learning(), chords: Boolean = false) {
        val state = UiState(
            lyricsFor = song, lyrics = words.joinToString("\n"), lyricLines = words.mapIndexed { i, text -> LyricLine(i * 1_000L, text) },
            learning = learning, savedLines = saved, chords = ChordsState(on = chords)
        )
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.waitForIdle()
    }

    /** A line of the sheet to check, not the same words behind it. */
    private fun row(text: String) = compose.onNode(hasText(text) and isToggleable())

    @Test
    fun withNoLinesKeptTheMenuOnlyOffersToPractiseAndThatChoosesThemFirst() {
        open()
        compose.onAllNodesWithText("Choose lines").assertCountEquals(0)
        val song = listOf("River Road", "The Walkers")
        fun named() = song.map { compose.onAllNodesWithText(it).fetchSemanticsNodes().size }
        val before = named()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        // The sheet says whose song it is.
        assertEquals(before.map { it + 1 }, named())
        // Each line once, the sounds-only one not picked to start with.
        row("Walking down").assertExists()
        row("Home again").assertExists()
        compose.onNodeWithContentDescription("Sung 2 times").assertExists()
        // Sung once, there's nothing to say.
        compose.onAllNodesWithText("×1").assertCountEquals(0)
        compose.onNodeWithText("Practice").performClick()
        assertEquals(listOf("choose [0, 3] [] true"), calls)
    }

    @Test
    fun aLinePickedHasItsBoxChecked() {
        open()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        // The theme's violet fills a checked box; an empty one is a grey outline.
        fun colored(text: String): Int {
            val image = row(text).captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            return pixels.count { pixel -> listOf(16, 8, 0).map { (pixel shr it) and 0xFF }.let { it.max() - it.min() > 50 } }
        }
        assertTrue(colored("Walking down") > 20)
        assertEquals(0, colored("la la la"))
    }

    @Test
    fun linesUntickedStayUntickedWhenAnotherCopyTimesTheWordsWithoutTheirBlankLine() {
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Walking down\n\nla la la\nHome again"))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        row("Walking down").performClick()
        // Timed by another copy with no blank line, while the sheet is open.
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "Walking down"), LyricLine(2_000, "la la la"), LyricLine(3_000, "Home again")))
        compose.waitForIdle()
        compose.onNodeWithText("Practice").performClick()
        // Home again alone, line 2 now.
        assertEquals(listOf("choose [2] [] true"), calls)
    }

    @Test
    fun untickedSavedLineStaysUntickedWhenAnotherCopyTimesIt() {
        val untimed = kept("Walking down")
        val untimedWord = kept("Home", line = "Home again")
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Walking down\n\nHome again", savedLines = listOf(untimed, untimedWord)))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.onNodeWithText("Choose lines").performClick()
        compose.waitForIdle()
        // Untick both the saved line and the saved word while untimed.
        row("Walking down").performClick()
        row("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Save").assertIsEnabled()
        // Another copy times the words without the blank line and times the saved lines too.
        val timed = untimed.copy(startMs = 1_000L, endMs = 2_000L)
        val timedWord = untimedWord.copy(startMs = 2_000L, endMs = 3_000L)
        state = state.copy(
            lyricLines = listOf(LyricLine(1_000, "Walking down"), LyricLine(2_000, "Home again")),
            savedLines = listOf(timed, timedWord)
        )
        compose.waitForIdle()
        // Both stay unticked even though SavedLine gained timestamps.
        row("Walking down").assertIsOff()
        row("Home").assertIsOff()
        // Re-ticking the saved line removes it from the dropped list cleanly; only the saved word is removed.
        row("Walking down").performClick()
        compose.waitForIdle()
        row("Walking down").assertIsOn()
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("choose [] [Home] false"), calls)
    }

    @Test
    fun untickedSavedLineTimedWhilePractisingKeepsPracticeCountRight() {
        val untimed = kept("Walking down", translation = null)
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Walking down\n\nHome again", savedLines = listOf(untimed)))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        row("Walking down").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Practice").assertIsNotEnabled()
        // Timed by another copy without the blank line, updating the kept line with timestamps.
        val timed = untimed.copy(startMs = 1_000L, endMs = 2_000L)
        state = state.copy(
            lyricLines = listOf(LyricLine(1_000, "Walking down"), LyricLine(2_000, "Home again")),
            savedLines = listOf(timed)
        )
        compose.waitForIdle()
        row("Walking down").assertIsOff()
        compose.onNodeWithText("Practice").assertIsNotEnabled()
        // Picking the other line enables Practice and saves both changes at the new index.
        row("Home again").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Practice").assertIsEnabled()
        compose.onNodeWithText("Practice").performClick()
        assertEquals(listOf("choose [1] [Walking down] true"), calls)
    }

    @Test
    fun linesWrittenAnewWhileChoosingStartTickedAsTheRest() {
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Walking down\nHome again\nla la la"))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        row("Home again").performClick()
        // Written anew while the sheet is open, as ChatGPT writes words found in Latin letters in their own script.
        state = state.copy(lyrics = "Caminando\nHome again\nla la la")
        compose.waitForIdle()
        compose.onNodeWithText("Practice").performClick()
        // The line written anew starts ticked, as the rest did, and what the user unticked stays unticked.
        assertEquals(listOf("choose [0] [] true"), calls)
    }

    @Test
    fun linesAllWrittenAnewWhileChoosingStartTicked() {
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Walking down\nHome again"))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNodeWithContentDescription("Study").performClick()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        // Every line written anew before any is ticked or unticked: Practice still has lines to practise.
        state = state.copy(lyrics = "Caminando\nDe vuelta")
        compose.waitForIdle()
        compose.onNodeWithText("Practice").performClick()
        assertEquals(listOf("choose [0, 1] [] true"), calls)
    }

    @Test
    fun aLineWithWordsToKnowIsStarredAndALineOnlySoundsCanBePickedToo() {
        open(learning = Learning(wordsToKnow = Asking(listOf(KeyWord("Home", null, "house")))))
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Has words to know").assertCountEquals(1)
        row("la la la").performClick()
        row("Home again").performClick()
        compose.onNodeWithText("Practice").performClick()
        assertEquals(listOf("choose [0, 2] [] true"), calls)
    }

    @Test
    fun practisingNeedsALinePickedAndPickingOneAgainAllowsIt() {
        open()
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        row("Walking down").performClick()
        row("Home again").performClick()
        compose.onNodeWithText("Practice").assertIsNotEnabled()
        row("Home again").performClick()
        compose.onNodeWithText("Practice").assertIsEnabled()
    }

    @Test
    fun withLinesKeptTheMenuCountsThemAndChoosingThemShowsTheOnesKeptChecked() {
        open(saved = listOf(kept("Walking down"), kept("Home", line = "Home again")))
        compose.onNodeWithText("2").assertExists()
        compose.onNodeWithText("Choose lines").performClick()
        compose.waitForIdle()
        // A word kept is below the lines, with the line it's sung in under it.
        compose.onNode(hasText("Home") and hasText("Home again") and isToggleable()).assertExists()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        row("Walking down").assertExists()
        row("Walking down").performClick()
        compose.onNodeWithText("Save").assertIsEnabled()
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("choose [] [Walking down] false"), calls)
    }

    @Test
    fun aLineKeptAndLetGoOfIsKeptAgainByCheckingItAndAWordOnlyLeavesWhenUnchecked() {
        open(saved = listOf(kept("Walking down"), kept("Home", line = "Home again")))
        compose.onNodeWithText("Choose lines").performClick()
        compose.waitForIdle()
        row("Walking down").performClick()
        row("Walking down").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        row("Home").performClick()
        row("Home").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        row("Home").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("choose [] [Home] false"), calls)
    }

    @Test
    fun linesToPractiseAreStudiedAndWhatIsDueIsCounted() {
        open(saved = listOf(kept("Walking down")))
        compose.onNodeWithText("1 due").assertExists()
        compose.onNodeWithText("Practice this song").performClick()
        assertEquals(listOf("practise"), calls)
    }

    @Test
    fun linesKeptWithNothingToRecallAreNotPractisedSoTheyAreChosenFirst() {
        open(saved = listOf(kept("Walking down", translation = null)))
        // Nothing is due, so there's no count to show.
        compose.onAllNodesWithText("1 due").assertCountEquals(0)
        compose.onAllNodesWithText("0 due").assertCountEquals(0)
        compose.onNodeWithText("Practice this song").performClick()
        compose.waitForIdle()
        // Practised, a line kept leaves the button on, and letting go of it leaves nothing to practise.
        compose.onNodeWithText("Practice").assertIsEnabled()
        row("Walking down").performClick()
        compose.onNodeWithText("Practice").assertIsNotEnabled()
        row("Walking down").performClick()
        compose.onNodeWithText("Practice").assertIsEnabled()
        compose.onNodeWithText("Practice").performClick()
        assertEquals(listOf("choose [] [] true"), calls)
    }

    @Test
    fun chordsAreSwitchedOnAndOffFromTheMenu() {
        open()
        compose.onNodeWithText("Chords").performClick()
        assertEquals(listOf("chords true"), calls)
    }

    @Test
    fun chordsAlreadyOnAreSwitchedOff() {
        open(chords = true)
        compose.onNodeWithText("Chords").performClick()
        assertEquals(listOf("chords false"), calls)
    }
}

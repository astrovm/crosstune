package com.astrovm.crosstune

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import kotlin.math.abs
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-rDE-w360dp-h800dp")
class WordsAsPickerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun longLabelsAtDoubleFontSizeGoOneUnderAnotherAcrossTheRowRatherThanBeCutShort() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                CrosstuneTheme {
                    Box(Modifier.width(280.dp)) {
                        WordsAsPicker(Script.JAPANESE, WordsAs.WRITTEN, {})
                    }
                }
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bounds = listOf(R.string.lyrics_as_written, R.string.lyrics_only_kana, R.string.lyrics_only_latin)
            .map { compose.onNodeWithContentDescription(app.getString(it)).getBoundsInRoot() }
        // Three labels of this length don't fit a third of 280 dp at this size, so each gets a row of its own, as wide as the picker.
        bounds.zipWithNext().forEach { (above, below) -> assertTrue("$below is not under $above", below.top >= above.bottom) }
        bounds.drop(1).forEach {
            assertEquals(bounds.first().left.value, it.left.value, 1f)
            assertEquals(bounds.first().right.value, it.right.value, 1f)
        }
    }
    @Test
    fun eachWritingIsOfferedUnderItsOwnLetterWithTheOneShownSelected() {
        var fromRomaji by mutableStateOf(false)
        compose.setContent { CrosstuneTheme { WordsAsPicker(Script.KOREAN, WordsAs.LATIN, {}, fromRomaji) } }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val written = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_as_written))
        compose.onNodeWithText("한").assertExists()
        // Kana are Japanese only.
        compose.onNodeWithContentDescription(app.getString(R.string.lyrics_only_kana)).assertDoesNotExist()
        compose.onNodeWithContentDescription(app.getString(R.string.lyrics_only_latin)).assertIsSelected()
        written.assertIsNotSelected()
        // Found in Latin letters, the words as written are ChatGPT's, and that's said on them alone.
        val fromLatin = app.getString(R.string.lyrics_from_romanized_korean)
        compose.onAllNodes(hasContentDescription(fromLatin)).assertCountEquals(0)
        fromRomaji = true
        compose.onAllNodes(hasContentDescription(fromLatin)).assertCountEquals(1)
        compose.onNode(hasContentDescription(app.getString(R.string.lyrics_as_written)) and hasContentDescription(fromLatin)).assertExists()
    }

    @Test
    fun theFollowOfferGivesLargeTextTheFullWidthBeforeItsAction() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                CrosstuneTheme {
                    Box(Modifier.width(360.dp)) {
                        LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One",
                            lyricLines = listOf(LyricLine(0, "One"))), ScreenActions())
                    }
                }
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val text = compose.onNodeWithText(app.getString(R.string.lyrics_follow_allow)).getBoundsInRoot()
        val action = compose.onNodeWithText(app.getString(R.string.follow_turn_on)).getBoundsInRoot()
        assertTrue("The action should follow the explanation: $text, $action", action.top >= text.bottom)
        assertTrue("The explanation needs the full width: $text", text.right - text.left > 300.dp)
    }

    @Test
    fun atAFontOneStepUpTheFollowOffersWordsStayBesideItsAction() {
        // 1.3 is one of Android's own font sizes: there, the words still fit beside the action.
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.3f)) {
                CrosstuneTheme {
                    Box(Modifier.width(360.dp)) {
                        LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One",
                            lyricLines = listOf(LyricLine(0, "One"))), ScreenActions())
                    }
                }
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val text = compose.onNodeWithText(app.getString(R.string.lyrics_follow_allow)).getBoundsInRoot()
        val action = compose.onNodeWithText(app.getString(R.string.follow_turn_on)).getBoundsInRoot()
        assertTrue("The action should be beside the explanation: $text, $action", action.top < text.bottom && action.left >= text.right)
    }

    @Test
    fun theFollowOfferGoesOnceDismissed() {
        compose.setContent {
            CrosstuneTheme {
                LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", lyricLines = listOf(LyricLine(0, "One"))), ScreenActions())
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        compose.onNode(hasContentDescription(app.getString(R.string.dismiss_button)) and hasAnySibling(hasText(app.getString(R.string.follow_turn_on)))).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.lyrics_follow_allow)).assertDoesNotExist()
    }

    /** The lyrics over visuals set as bright as they go, saying how they're asked to draw. */
    private fun overBrightestVisuals(): () -> VisualsPlay {
        var drawn = VisualsPlay()
        compose.setContent {
            CompositionLocalProvider(LocalVisuals provides { play, _ -> drawn = play }) {
                CrosstuneTheme {
                    LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", visuals = true,
                        visualsShade = 0f, canFollowApps = true, lyricLines = listOf(LyricLine(0, "One"))), ScreenActions())
                }
            }
        }
        compose.waitForIdle()
        return { drawn }
    }

    @Test
    fun evenTheBrightestVisualLeavesReadableWordsAndSoftensFurtherBehindAMenu() {
        val play = overBrightestVisuals()
        assertEquals("A bright visual must stay behind the words", VISUALS_CEILING, play().ceiling, 0.001f)
        assertEquals(0.5f, play().shade, 0.001f)
        val app = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithContentDescription(app.getString(R.string.lyrics_learn)).performClick()
        compose.waitForIdle()
        assertEquals("An open menu should soften the background further", 0.75f, play().shade, 0.001f)
        assertEquals(VISUALS_CEILING, play().ceiling, 0.001f)
    }

    @Test
    fun theVisualsButtonHasADotWhileTheyreOnAndARedOneWhileTheyCantHearTheMusic() {
        var state by mutableStateOf(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", lyricLines = listOf(LyricLine(0, "One"))))
        compose.setContent {
            CompositionLocalProvider(LocalVisuals provides { _, _ -> }) {
                CrosstuneTheme { LyricsScreen(state, ScreenActions()) }
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        // How many of the button's pixels are the theme's light blue, and its light red.
        fun dot(label: Int): Pair<Int, Int> {
            compose.waitForIdle()
            val image = compose.onNodeWithContentDescription(app.getString(label)).captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            val red = pixels.map { (it shr 16) and 0xFF to (it and 0xFF) }
            return red.count { (r, b) -> b > 200 && b - r > 40 } to red.count { (r, b) -> r > 200 && r - b > 40 }
        }
        assertEquals(0 to 0, dot(R.string.visuals_show))
        state = state.copy(visuals = true)
        assertTrue(dot(R.string.visuals_options).let { (blue, red) -> blue > 0 && red == 0 })
        // Not let hear the music, it's red, as things to fix are, and stays with its menu open.
        state = state.copy(microphone = MicAccess.DENIED)
        assertTrue(dot(R.string.visuals_options).second > 0)
        compose.onNodeWithContentDescription(app.getString(R.string.visuals_options)).performClick()
        assertTrue(dot(R.string.visuals_options).second > 0)
        // Hearing it with the menu open, the button is lit and there's no dot to say anything.
        state = state.copy(microphone = MicAccess.ALLOWED)
        assertEquals(0, dot(R.string.visuals_options).second)
    }

    @Test
    fun aToolOfTheBarIsSelectedWhileItsMenuIsOpen() {
        overBrightestVisuals()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val learn = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_learn))
        val visuals = compose.onNodeWithContentDescription(app.getString(R.string.visuals_options))
        learn.assertIsNotSelected()
        visuals.assertIsNotSelected()
        learn.performClick()
        learn.assertIsSelected()
        visuals.performClick()
        visuals.assertIsSelected()
        learn.assertIsNotSelected()
        val study = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_study))
        study.assertIsNotSelected()
        study.performClick()
        study.assertIsSelected()
        visuals.assertIsNotSelected()
    }

    @Test
    fun withoutWordsTheBarHasNoToolsForThemAndTheirMenuCloses() {
        val words = UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", lyricLines = listOf(LyricLine(0, "One")))
        var state by mutableStateOf(words)
        compose.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val learn = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_learn))
        val study = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_study))
        listOf(learn to "lyrics-display-options", study to "lyrics-study-options").forEach { (tool, menu) ->
            state = words
            tool.performClick()
            compose.onNodeWithTag(menu).assertExists()
            state = words.copy(lyrics = "", lyricLines = emptyList())
            compose.onNodeWithTag(menu).assertDoesNotExist()
            learn.assertDoesNotExist()
            study.assertDoesNotExist()
        }
    }

    @Test
    fun theOfferToReportComesInFaintAndIsWholeOnceItTakesTaps() {
        compose.mainClock.autoAdvance = false
        var primary = Color.Unspecified
        compose.setContent {
            CrosstuneTheme {
                primary = MaterialTheme.colorScheme.primary
                LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", lyricLines = listOf(LyricLine(0, "One")),
                    canFollowApps = true, reportOfferFor = setOf(SongProblem.SUNG_OFF)), ScreenActions())
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Yes's own color, the one most of the button is.
        fun yes(): Color {
            val image = compose.onNodeWithText(app.getString(R.string.auto_report_yes)).captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            return Color(pixels.toList().groupingBy { it }.eachCount().maxBy { it.value }.key)
        }
        compose.mainClock.advanceTimeByFrame()
        val faint = yes()
        compose.mainClock.advanceTimeBy(1_000)
        val whole = yes()
        fun far(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
        assertTrue("$whole should be $primary", far(whole, primary) < 0.04f)
        assertTrue("$faint should be fainter than $primary", far(faint, primary) > 0.1f)
    }

    @Test
    fun theVisualsAreDarkenedAsFarAsSetOverTheShadeTheWordsNeed() {
        var drawn = VisualsPlay()
        compose.setContent {
            CompositionLocalProvider(LocalVisuals provides { play, _ -> drawn = play }) {
                CrosstuneTheme {
                    LyricsScreen(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", visuals = true,
                        visualsShade = 0.5f, canFollowApps = true, lyricLines = listOf(LyricLine(0, "One"))), ScreenActions())
                }
            }
        }
        compose.waitForIdle()
        // Half of what's left over the words' own half.
        assertEquals(0.75f, drawn.shade, 0.001f)
    }

    @Test
    fun theCoversColorTintsTheTopOfTheWordsAndOverVisualsItsShadeIsAsDarkAsSet() {
        var state by mutableStateOf(UiState(lyricsFor = MusicMetadata("Demo", "Band"), lyrics = "One", canFollowApps = true,
            visualsShade = 1f, lyricLines = listOf(LyricLine(0, "One"))))
        compose.setContent {
            CompositionLocalProvider(LocalVisuals provides { _, _ -> }) {
                CrosstuneTheme { LyricsScreen(state, ScreenActions()) }
            }
        }
        fun top(): Color {
            compose.waitForIdle()
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            return Color(image.getPixel(image.width / 2, 2))
        }
        // With no cover, the theme's violet.
        val tinted = top()
        assertTrue("$tinted is tinted", tinted.blue - tinted.green > 0.1f)
        state = state.copy(visuals = true)
        val shaded = top()
        assertTrue("$shaded is dark", maxOf(shaded.red, shaded.green, shaded.blue) < 0.1f)
    }

    @Test
    fun theVisualsAloneAreDrawnAsTheyAreAndTheWordsBringTheirCeilingBack() {
        val play = overBrightestVisuals()
        val app = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithContentDescription(app.getString(R.string.visuals_options)).performClick()
        compose.onNodeWithText(app.getString(R.string.visuals_only)).performClick()
        compose.waitForIdle()
        assertEquals(0f, play().shade, 0f)
        assertEquals(1f, play().ceiling, 0f)
        val showWords = app.getString(R.string.visuals_show_words)
        compose.onNode(SemanticsMatcher("shows the words") {
            SemanticsActions.OnClick in it.config && it.config[SemanticsActions.OnClick].label == showWords
        }).performClick()
        compose.waitForIdle()
        assertEquals(0.5f, play().shade, 0.001f)
        assertEquals(VISUALS_CEILING, play().ceiling, 0.001f)
    }

    @Test
    fun changingTheScriptUpdatesWhichChoiceASegmentPicks() {
        var script by mutableStateOf(Script.JAPANESE)
        var picked: WordsAs? = null
        val onChange: (WordsAs) -> Unit = { picked = it }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1f)) {
                CrosstuneTheme {
                    Box(Modifier.width(320.dp)) {
                        WordsAsPicker(script, WordsAs.WRITTEN, onChange)
                    }
                }
            }
        }
        val app = ApplicationProvider.getApplicationContext<Application>()
        val written = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_as_written)).getBoundsInRoot()
        val latin = compose.onNodeWithContentDescription(app.getString(R.string.lyrics_only_latin)).getBoundsInRoot()
        assertEquals("Choices should share one row at 320 dp", written.top.value, latin.top.value, 1f)
        compose.runOnIdle { script = Script.KOREAN }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.lyrics_only_latin)).performClick()
        assertEquals(WordsAs.LATIN, picked)
    }
}

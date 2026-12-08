package com.astrovm.crosstune

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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

package com.astrovm.crosstune

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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

/** The lyrics bar's tools: which show, which shows its menu open, and how a row of them of different heights lines up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class BarToolsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val learn = app.getString(R.string.lyrics_learn)
    private val study = app.getString(R.string.lyrics_study)

    private fun show(lyrics: String) {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(UiState(lyricsFor = MusicMetadata("River Road", "The Walkers"), lyrics = lyrics), ScreenActions()) } }
        composeRule.waitForIdle()
    }

    /** Learning and studying are of the words, so until there are some, neither is on the bar. */
    @Test
    fun withNoWordsTheBarHasNeitherLearnNorStudy() {
        show(lyrics = "")
        composeRule.onAllNodesWithContentDescription(learn, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription(study, useUnmergedTree = true).assertCountEquals(0)
    }

    /** Learn and Study each show selected only while their own menu is open. */
    @Test
    fun learnAndStudyShowSelectedOnlyWhileTheirMenuIsOpen() {
        show(lyrics = "Demo one")
        val learnButton = composeRule.onNodeWithContentDescription(learn)
        val studyButton = composeRule.onNodeWithContentDescription(study)
        learnButton.assertIsNotSelected()
        studyButton.assertIsNotSelected()
        learnButton.performClick()
        composeRule.waitForIdle()
        learnButton.assertIsSelected()
        studyButton.assertIsNotSelected()
        studyButton.performClick()
        composeRule.waitForIdle()
        studyButton.assertIsSelected()
        learnButton.assertIsNotSelected()
    }

    /** The row is as tall as its tallest tool, and a shorter one sits in the middle of that height. */
    @Test
    fun aShorterToolSitsInTheMiddleOfTheRow() {
        composeRule.setContent {
            PeekingRow(room = 1000, modifier = Modifier.testTag("row")) {
                Box(Modifier.size(20.dp, 30.dp).testTag("short"))
                Box(Modifier.size(20.dp, 48.dp))
            }
        }
        composeRule.waitForIdle()
        val row = composeRule.onNodeWithTag("row").getUnclippedBoundsInRoot()
        val short = composeRule.onNodeWithTag("short").getUnclippedBoundsInRoot()
        assertEquals(48f, (row.bottom - row.top).value, 0.5f)
        assertEquals(9f, (short.top - row.top).value, 0.5f)
    }
}

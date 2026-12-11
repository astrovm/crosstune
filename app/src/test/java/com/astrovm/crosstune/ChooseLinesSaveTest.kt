package com.astrovm.crosstune

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The song's lines chosen to learn are saved through what the screen was last given, whatever changed while choosing. */
@RunWith(RobolectricTestRunner::class)
class ChooseLinesSaveTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val saved = mutableListOf<String>()

    /** What the screen is handed to act with, which the app hands it anew as it's drawn again. */
    private fun actions(name: String) = ScreenActions(onChooseLines = { add, _, _ -> saved += "$name $add" })

    private var actions by mutableStateOf(actions("first"))

    @Test
    fun theCoverThatReachesTheLyricsAlsoReachesTheOpenPickerWithoutChangingItsTicks() {
        val song = MusicMetadata("Night Song", "Band")
        val kept = SavedLine("Night sky", title = song.title, artist = song.artist)
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = "Night sky\nStars", savedLines = listOf(kept)))
        val cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap()
        val actions = ScreenActions(loadArtwork = { if (it == "late") cover else null })
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.onNode(hasContentDescription(app.getString(R.string.lyrics_study))).performSemanticsAction(SemanticsActions.OnClick)
        compose.onAllNodes(hasText(app.getString(R.string.choose_lines)) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        val drop = compose.onNode(isToggleable() and hasText(kept.text))
        val add = compose.onNode(isToggleable() and hasText("Stars"))
        drop.performSemanticsAction(SemanticsActions.OnClick)
        add.performSemanticsAction(SemanticsActions.OnClick)
        compose.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true).assertCountEquals(0)

        // Playback updates the cover separately from the song the lyrics were opened for.
        compose.runOnIdle { state = state.copy(lyricsPlaybackCover = "late") }
        drop.assertIsOff()
        add.assertIsOn()
        compose.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun linesChosenAreSavedThroughWhatTheScreenWasLastGiven() {
        // One line kept already, so Study offers to choose them.
        val state = UiState(
            lyricsFor = MusicMetadata("Night Song", "Band"), lyrics = "Night sky\nStars",
            savedLines = listOf(SavedLine("Night sky", title = "Night Song", artist = "Band"))
        )
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.waitForIdle()
        compose.onNode(hasContentDescription(app.getString(R.string.lyrics_study))).performSemanticsAction(SemanticsActions.OnClick)
        compose.onAllNodes(hasText(app.getString(R.string.choose_lines)) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNode(isToggleable() and hasText("Stars")).performSemanticsAction(SemanticsActions.OnClick)
        // Handed new ones while the sheet is open, and nothing else changed.
        actions = actions("second")
        compose.waitForIdle()
        compose.onNode(hasText(app.getString(R.string.save_button))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, saved.size)
        assertEquals("Saved through what the screen was given before", "second", saved.single().substringBefore(" "))
    }
}

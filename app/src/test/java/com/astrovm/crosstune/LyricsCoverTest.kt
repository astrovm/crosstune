package com.astrovm.crosstune

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsCoverTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSongsOwnCoverWinsButAnotherResultMustMatchBothItsTitleAndArtist() {
        val song = MusicMetadata("River Road", "The Walkers", artworkUrl = "own")
        val matching = song.copy(artworkUrl = "match")
        var state by mutableStateOf(UiState(lyricsFor = song, result = matching, lyrics = "Walking down"))
        val loaded = mutableListOf<String>()
        val actions = ScreenActions(loadArtwork = {
            loaded += it
            ImageBitmap(8, 8)
        })
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }

        fun cover(vararg requested: String) {
            compose.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true)
                .assertCountEquals(if (requested.isEmpty()) 0 else 1)
            compose.runOnIdle {
                assertEquals(requested.toSet(), loaded.toSet())
                loaded.clear()
            }
        }

        cover("own")
        state = state.copy(lyricsFor = song.copy(artworkUrl = null), result = matching.copy(artist = "Another Band"))
        cover()
        state = state.copy(result = matching.copy(title = "Another Song"))
        cover()
        state = state.copy(result = matching)
        cover("match")
    }
}

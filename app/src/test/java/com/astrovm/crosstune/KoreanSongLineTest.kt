package com.astrovm.crosstune

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 34, 36], qualifiers = "w260dp-h960dp")
class KoreanSongLineTest {
    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("Demo", "Band")
    private val text = "사랑해 너를 정말로 사랑해 너를 정말로"

    private fun rows(value: String): TextLayoutResult {
        val node = compose.onNodeWithText(value, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(results))
        val layout = results.single()
        assertEquals(value, layout.layoutInput.text.text)
        assertTrue("The fixture must wrap", layout.lineCount > 1)
        for (row in 1 until layout.lineCount) {
            val at = layout.getLineStart(row)
            assertEquals("A word broke at $at in $value", ' ', value[at - 1])
        }
        return layout
    }

    @Test
    fun theLinePickerKeepsTheWordsOfALineTogether() {
        val next = "너를 사랑한다면 기다릴게 언제까지나"
        compose.setContent {
            CrosstuneTheme {
                WithOverlays(true, rememberOverlays { false }, true) {
                    ChooseLinesSheet(song, listOf(text, next), emptyList(), emptyList(), { null }, false, { _, _ -> }, {})
                }
            }
        }
        rows(text)
        rows(next)
    }

    @Test
    fun theEditorKeepsTheWordsAndTheirTranslationWhole() {
        val translation = "정말로 사랑해 너를 사랑해 너를 정말로"
        val line = SavedLine(text, title = song.title, artist = song.artist, translation = translation)
        compose.setContent {
            CrosstuneTheme {
                Column(Modifier.width(220.dp)) {
                    CardSideEditor(line, CardSide(wordsAs = WordsAs.WRITTEN), Learning(), {}, false, false, {})
                }
            }
        }
        rows(text)
        rows(translation)
    }

    @Test
    fun thePlayerKeepsWordsWholeInItsTwoRows() {
        val longer = "$text $text"
        val paused = Following(PlaybackClock(25_000, 0, playing = false), "Player", canSeek = true, durationMs = 200_000)
        val player = PlayerState(song, null, following = paused, lines = listOf(LyricLine(0, longer)))
        compose.setContent {
            CrosstuneTheme { PlayerScreen(UiState(canFollowApps = true, player = player), ScreenActions()) }
        }
        val layout = rows(longer)
        assertEquals(2, layout.lineCount)
        assertTrue(layout.isLineEllipsized(1))
    }
}

package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lines of a song at the largest font in a narrow window: a word wider than a line's room makes only that line
 * smaller, so none is broken inside a word or cut at the edge, and lines with words that fit keep their size.
 * Every line here is made up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w200dp-h640dp-xxhdpi", fontScale = 2f)
class LyricsLineBreaksTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("Paper Lanterns", "The Made Up Band")

    private fun show(lines: List<String>, timed: Boolean = true, learning: Learning = Learning()) {
        val state = UiState(
            lyricsFor = song,
            lyrics = lines.joinToString("\n"),
            lyricLines = if (timed) lines.mapIndexed { index, text -> LyricLine(1_000L + index * 4_000L, text) } else emptyList(),
            learning = learning
        )
        compose.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        compose.waitForIdle()
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action) { "no text layout" }(results)
        return results.single()
    }

    private fun layoutOf(text: String): TextLayoutResult = layoutOf(compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first())

    /** Each row of [text] ends between words, and none of its letters is past the screen's edge. */
    private fun assertWhole(text: String) {
        val layout = layoutOf(text)
        val screen = compose.onRoot().fetchSemanticsNode().size.width
        for (row in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(row, visibleEnd = true)
            val between = text.getOrNull(end)?.isWhitespace() != false || text[end - 1].let { it.isWhitespace() || it == '-' }
            assertTrue("\"$text\" breaks inside a word: \"${text.substring(layout.getLineStart(row), end)}|${text.substring(end)}\" at ${layout.layoutInput.style.fontSize}", between)
        }
        for (index in text.indices.filterNot { text[it].isWhitespace() }) {
            val glyph = layout.getBoundingBox(index)
            val rows = (0 until layout.lineCount).joinToString(" / ") { "\"${text.substring(layout.getLineStart(it), layout.getLineEnd(it))}\" ${layout.getLineLeft(it)}..${layout.getLineRight(it)}" }
            assertTrue("\"$text\": '${text[index]}' at $glyph is past ${layout.size.width} px, at ${layout.layoutInput.style.fontSize} ${layout.layoutInput.style.fontWeight} ${layout.layoutInput.style.lineBreak} in ${layout.layoutInput.constraints}, rows $rows", glyph.right <= layout.size.width + 0.5f && glyph.left >= -0.5f)
        }
        assertTrue("\"$text\" is ${layout.size.width} px on a screen of $screen", layout.size.width <= screen)
    }

    private fun sizeOf(text: String) = layoutOf(text).layoutInput.style.fontSize

    private fun linesKeepTheirWordsWhole(long: String, short: String) {
        show(listOf(short, long, "♪"))
        assertWhole(long)
        assertWhole(short)
        // Only the line with a word too wide gets smaller: the others keep the size they have, a page's while the song isn't followed.
        assertEquals(22.sp, sizeOf(short))
        assertTrue("${sizeOf(long)} is not smaller than 22.sp", sizeOf(long) < 22.sp)
        // Made smaller, it's drawn in the same weight as the page around it.
        assertEquals(FontWeight.SemiBold, layoutOf(long).layoutInput.style.fontWeight)
    }

    @Test
    fun anEnglishLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("We sail on, Moonlitwanderers tonight", "We sail on tonight")

    @Test
    @Config(qualifiers = "de-w200dp-h640dp-xxhdpi")
    fun aGermanLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("Wir tanzen durch die Mondscheinträume", "Wir tanzen leise")

    @Test
    @Config(qualifiers = "es-w200dp-h640dp-xxhdpi")
    fun aSpanishLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("Bailamos inolvidablemente juntos", "Bailamos juntos")

    @Test
    fun anUntimedPageKeepsItsWordsWholeAndItsSmallerSize() {
        val long = "We sail on, Moonlitwanderers tonight"
        val page = "We sail on tonight\n$long"
        // With nothing under them to help read them, the words are one block, each line in it fitted on its own.
        show(page.lines(), timed = false)
        val laid = layoutOf(page)
        assertWhole(page)
        assertEquals(22.sp, laid.layoutInput.style.fontSize)
        val sized = laid.layoutInput.text.spanStyles.filter { it.item.fontSize.isSpecified }
        assertEquals(listOf(page.indexOf(long) to page.length), sized.map { it.start to it.end })
        assertTrue(sized.single().item.fontSize < 22.sp)
    }

    @Test
    fun aTranslationWithALongWordIsMadeSmallerNotBrokenAndOneThatFitsKeepsItsSize() {
        val long = "Wir segeln durch Unvergesslichkeiten"
        show(listOf("Into the night", "We sail on tonight"), learning = Learning(translation = true, translations = listOf("In die Nacht", long)))
        assertWhole(long)
        assertTrue(sizeOf(long) < 14.sp)
        assertEquals(14.sp, sizeOf("In die Nacht"))
        assertEquals(22.sp, sizeOf("We sail on tonight"))
    }

    @Test
    fun japaneseInLatinLettersIsFittedAsTheLettersItShows() {
        val latin = "yozoranohoshiwatarimono wa"
        show(listOf("夜空の星渡り者は"), learning = Learning(script = Script.JAPANESE, wordsAs = WordsAs.LATIN, lines = listOf(LineReading(emptyList(), "よぞらのほしわたりものは", latin))))
        assertWhole(latin)
        assertTrue(sizeOf(latin) < 22.sp)
    }

    @Test
    fun japaneseKeepsItsSizeAndItsLatinLettersUnderItAreFitted() {
        val written = "夜空の星渡り者は"
        val latin = "yozoranohoshiwatarimonotachi wa"
        show(listOf(written), learning = Learning(script = Script.JAPANESE, romanized = true, lines = listOf(LineReading(emptyList(), "よぞら", latin))))
        assertEquals(22.sp, sizeOf(written))
        assertWhole(latin)
        assertTrue(sizeOf(latin) < 22.sp * 0.62f)
    }

    @Test
    fun aWordTooLongForAnySizeIsHyphenatedAtHalfItsUsualSize() {
        val endless = "Moonlitwanderersofthenightthatneverends"
        show(listOf(endless))
        val input = layoutOf(endless).layoutInput
        assertEquals(Hyphens.Auto, input.style.hyphens)
        // Half the 22 sp a page's lines have at the usual font, as drawn at this one.
        assertEquals(11f, with(input.density) { input.style.fontSize.toDp().value }, 0.3f)
    }

    @Test
    fun aLineKeepsItsSizeAsItIsLit() {
        val long = "We sail on, Moonlitwanderers tonight"
        val lines = listOf(LyricLine(1_000, "We sail on tonight"), LyricLine(5_000, long))
        var position by mutableLongStateOf(1_500L)
        compose.setContent {
            CrosstuneTheme {
                LyricsScreen(
                    UiState(
                        lyricsFor = song, lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines, canFollowApps = true, linesEarlyMs = 0,
                        following = Following(PlaybackClock(position, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
                    ),
                    ScreenActions()
                )
            }
        }
        compose.waitForIdle()
        val unlit = sizeOf(long)
        position = 5_500L
        compose.waitForIdle()
        compose.onAllNodesWithTag(LYRIC_LINE_TAG).filterToOne(isSelected()).assertTextContains(long, substring = true)
        assertEquals(unlit, sizeOf(long))
        assertEquals(FontWeight.Bold, layoutOf(long).layoutInput.style.fontWeight)
        assertWhole(long)
    }

    @Test
    fun linesOutsideAListHaveNoRoomToFit() {
        var room = 0
        compose.setContent { room = LocalLineRoom.current }
        compose.waitForIdle()
        assertEquals(Int.MAX_VALUE, room)
    }
}

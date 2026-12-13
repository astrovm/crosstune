package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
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

/** The size a value is drawn in, to the pixel: a room as wide as its widest word keeps the size, a pixel less takes a step off. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
class FittingSizeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var style: TextStyle
    private lateinit var widthOf: (String, TextStyle) -> Int
    private lateinit var endsOf: (String, TextStyle, Int) -> List<Int>
    private lateinit var measurer: TextMeasurer
    private var fontScale = 0f

    private fun measure() {
        composeRule.setContent {
            CrosstuneTheme {
                style = MaterialTheme.typography.bodyMedium
                widthOf = rememberTextWidth()
                endsOf = rememberLineEnds()
                measurer = rememberTextMeasurer()
                fontScale = LocalDensity.current.fontScale
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aRoomAsWideAsTheWidestWordKeepsTheSizeAndAPixelLessTakesAStepOff() {
        measure()
        val value = "Kingdom United-States"
        val widest = value.replace("-", "- ").split(' ').maxOf { widthOf(it, style) }
        assertEquals(style.fontSize, valueSize(value, style, widest, fontScale, widthOf, endsOf))
        val smaller = valueSize(value, style, widest - 1, fontScale, widthOf, endsOf)
        assertTrue("$smaller is not smaller than ${style.fontSize}", smaller < style.fontSize)
        assertTrue("$smaller is a step smaller or more than ${style.fontSize}", smaller.value <= style.fontSize.value - 0.25f)
    }

    @Test
    fun aRoomNoSizeFitsGivesTheSmallestSizeWhichIsTheSizeAtTheUsualFont() {
        measure()
        assertEquals((style.fontSize.value / fontScale).sp, valueSize("Kingdom", style, 1, fontScale, widthOf, endsOf))
    }

    /** Android breaks at a value's own hyphen only with hyphenation on, and hyphenates a word of its own only where it does not fit its room whole. */
    @Test
    fun aValueIsHyphenatedAtItsOwnHyphenAndWhereAWordDoesNotFitItsRoomAndNotOtherwise() {
        measure()
        val kingdom = widthOf("Kingdom", style)
        assertEquals(Hyphens.Auto, valueHyphens("App-Sprache", style, 100_000, widthOf))
        assertEquals(Hyphens.None, valueHyphens("Kingdom", style, kingdom, widthOf))
        assertEquals(Hyphens.Auto, valueHyphens("Kingdom", style, kingdom - 1, widthOf))
        // Every word counts, not the whole value: "English (United Kingdom)" has no word wider than "Kingdom)".
        assertEquals(Hyphens.None, valueHyphens("a Kingdom b", style, kingdom, widthOf))
        assertEquals(Hyphens.Auto, valueHyphens("a Kingdom b", style, kingdom - 1, widthOf))
    }

    /** Chinese, Japanese and Korean have Android break between letters, so every word fitting is not enough: no line may end inside a word, the largest size where none does. */
    @Test
    fun aValueInLettersAndroidBreaksBetweenIsASizeSmallerWhereALineEndsInsideAWord() {
        measure()
        val value = "在 YouTube Music 中播放"
        val inside = value.indexOf('放')
        val asks = mutableListOf<TextStyle>()
        // A line ends inside "播放" while it is larger than 12.5 sp, and after "YouTube" from there on.
        val ends = { text: String, sized: TextStyle, room: Int ->
            asks += sized
            assertEquals(value, text)
            assertEquals(1000, room)
            if (sized.fontSize.value > 12.5f) listOf(inside) else listOf(value.indexOf(' ', 3))
        }
        val size = valueSize(value, style.copy(fontSize = 14.sp), 1000, 2f, widthOf, ends)
        assertEquals(12.5.sp, size)
        assertTrue("it is asked with the hyphens off, as they are drawn only where every word fits: ${asks.first().hyphens}", asks.all { it.hyphens == Hyphens.None })
        // Every line ends at a word, or there is one line: no size smaller.
        assertEquals(14.sp, valueSize(value, style.copy(fontSize = 14.sp), 1000, 2f, widthOf) { _, _, _ -> emptyList() })
        // Where nothing fits, it is the smallest.
        assertEquals(7.sp, valueSize(value, style.copy(fontSize = 14.sp), 1000, 2f, widthOf) { _, _, _ -> listOf(inside) })
    }

    /** Review h: a value with no space, as Japanese has it, is one word wider than any room, and that is no reason to give it the smallest size where its lines end between phrases. */
    @Test
    fun aValueWithNoSpaceIsSizedByWhereItsLinesEndAndNotByItsWholeWidth() {
        measure()
        val value = "システムのデフォルト"
        val whole = widthOf(value, style.copy(fontSize = 14.sp))
        val between = value.indexOf('デ')
        assertEquals(14.sp, valueSize(value, style.copy(fontSize = 14.sp), whole / 2, 2f, widthOf) { _, _, _ -> listOf(between) })
        // Where a line ends inside a phrase it is a step off, down to the smallest.
        assertEquals(12.5.sp, valueSize(value, style.copy(fontSize = 14.sp), whole / 2, 2f, widthOf) { _, sized, _ -> if (sized.fontSize.value > 12.5f) listOf(between + 1) else listOf(between) })
        assertEquals(7.sp, valueSize(value, style.copy(fontSize = 14.sp), whole / 2, 2f, widthOf) { _, _, _ -> listOf(between + 1) })
    }

    /** The size a [value] is given where, at a size above 12.5 sp, a line ends at [bad], and from there on at [good]. */
    private fun sizeWhereALineEndsAt(value: String, bad: Int, good: Int) =
        valueSize(value, style.copy(fontSize = 14.sp), 1000, 2f, widthOf) { _, sized, _ -> listOf(if (sized.fontSize.value > 12.5f) bad else good) }

    /** Review h: Unicode has a word boundary between Latin or a number and Hangul, and before a Japanese particle, where a reader has none. */
    @Test
    fun aLineIsNotToEndInsideARunOfHangulBetweenLatinAndTheHangulAfterItOrBeforeAJapaneseParticle() {
        measure()
        // Where it ends at a space, or at a phrase, the size stays.
        val music = "YouTube Music에서 재생"
        assertEquals(14.sp, sizeWhereALineEndsAt(music, music.indexOf(' '), music.indexOf(' ')))
        assertEquals(14.sp, sizeWhereALineEndsAt(music, music.indexOf('재') - 1, music.indexOf('재') - 1))
        assertEquals(12.5.sp, sizeWhereALineEndsAt(music, music.indexOf('에'), music.indexOf(' ')))
        val count = "150개 중 150개 켜짐"
        assertEquals(12.5.sp, sizeWhereALineEndsAt(count, count.indexOf('개'), count.indexOf(' ')))
        assertEquals(12.5.sp, sizeWhereALineEndsAt(count, count.lastIndexOf('개'), count.lastIndexOf(' ')))
        val system = "システムのデフォルト"
        assertEquals(12.5.sp, sizeWhereALineEndsAt(system, system.indexOf('の'), system.indexOf('デ')))
        assertEquals(14.sp, sizeWhereALineEndsAt(system, system.indexOf('デ'), system.indexOf('デ')))
        val long = "ロングー"
        assertEquals(12.5.sp, sizeWhereALineEndsAt(long, long.indexOf('ー'), long.length))
        val small = "アクセッス"
        assertEquals(12.5.sp, sizeWhereALineEndsAt(small, small.indexOf('ッ'), small.length))
        // Inside a run of Hangul.
        val hangul = "시스템 기본값"
        assertEquals(12.5.sp, sizeWhereALineEndsAt(hangul, hangul.indexOf('본'), 3))
    }

    @Test
    fun aNumberCannotBeSeparatedFromItsHanCounter() {
        val japanese = "150個中150個オン"
        for (counter in listOf(japanese.indexOf('個'), japanese.lastIndexOf('個'))) {
            assertEquals(false, endsAtWords(japanese, listOf(counter)))
        }
        assertTrue(endsAtWords(japanese, listOf(japanese.lastIndexOf("150"))))
        assertEquals(false, endsAtWords("3本", listOf(1)))
        assertEquals(false, endsAtWords("4张", listOf(1)))
    }

    @Test
    fun joinersHoldWholeWordsAndDoNotMoveTheWordBoundaries() {
        val violet = "バイオレット"
        assertEquals(violet.toList().joinToString(WORD_JOINER.toString()), joinValueWords(violet))

        val japanese = joinValueWords("6個中5個オン")
        assertTrue(japanese.startsWith("6${WORD_JOINER}個"))
        assertTrue(japanese.contains("5${WORD_JOINER}個"))
        assertTrue(endsAtWords(japanese, listOf(japanese.indexOf('オ'))))
        assertEquals(false, endsAtWords(japanese, listOf(japanese.lastIndexOf('個'))))

        assertEquals("App-Sprache", joinValueWords("App-Sprache"))
        assertEquals("YouTube${WORD_JOINER}에${WORD_JOINER}서 재${WORD_JOINER}생", joinValueWords("YouTube에서 재생"))
        val korean = "한${WORD_JOINER}국${WORD_JOINER}어"
        assertEquals("$korean (${joinValueWords("韓國語")})", joinValueWords("한국어 (韓國語)"))
        val names = "Nederlands, 日本語, 한국어"
        assertEquals("Nederlands, ${joinValueWords("日本語")}, $korean", joinValueWords(names))
        assertTrue(WORD_JOINER in joinValueWords("日本語"))
        val chinese = joinValueWords("在 YouTube Music 中播放")
        assertEquals("在 YouTube Music 中播${WORD_JOINER}放", chinese)
    }

    @Test
    @Config(sdk = [32])
    fun android12LDisplaysEachLetterWhereAccessibilityExpectsIt() {
        val value = "6個オン"
        val drawn = fittedLayout(value)
        assertEquals(value, drawn.layoutInput.text.text)
        for (i in value.indices) assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
    }

    @Test
    @Config(sdk = [26, 32])
    fun aWrappedValueHasTheSameOffsetsForDrawingAndReading() {
        val value = "バイオレット 6個オン 5個オフ"
        val drawn = fittedLayout(value, 84)
        assertTrue(drawn.lineCount > 1)
        assertEquals(value, drawn.layoutInput.text.text)
        for (i in value.indices) {
            if (value[i] != ' ') assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
        }
        val cuts = (1 until drawn.lineCount).map(drawn::getLineStart)
        for (counter in value.indices.filter { value[it] == '個' }) assertTrue("cut at $counter", counter !in cuts)
    }

    @Test
    @Config(sdk = [26, 32])
    fun anExplicitLineBreakBetweenCountersDoesNotAddABlankLine() {
        val value = "6個\n5個"
        val drawn = fittedLayout(value)
        assertEquals(value, drawn.layoutInput.text.text)
        assertEquals(2, drawn.lineCount)
        assertEquals(value.indexOf('5'), drawn.getLineStart(1))
        assertTrue(drawn.getBoundingBox(1).bottom <= drawn.getBoundingBox(3).top)
    }

    @Test
    @Config(sdk = [26, 32])
    fun aJoinerNeverGetsALineOfItsOwnEvenWhenOneLetterCannotFit() {
        val value = "6個"
        val drawn = fittedLayout(value, room = 1)
        assertEquals(value, drawn.layoutInput.text.text)
        assertEquals(listOf(0, 1), (0 until drawn.lineCount).map(drawn::getLineStart))
    }

    @Test
    @Config(sdk = [33])
    fun android13BreaksByPhraseWithoutAddingJoiners() {
        val value = "6個オン"
        val drawn = fittedLayout(value)
        assertEquals(value, drawn.layoutInput.text.text)
        assertTrue("added synthetic breaks on API 33: ${drawn.layoutInput.text.paragraphStyles}", drawn.layoutInput.text.paragraphStyles.isEmpty())
        assertEquals(LineBreak.WordBreak.Phrase, drawn.layoutInput.style.lineBreak.wordBreak)
    }

    @Test
    @Config(sdk = [34])
    fun android14StillNeedsBreaksBetweenKoreanWords() {
        val drawn = fittedLayout("한국어 메뉴")
        assertEquals("한국어 메뉴", drawn.layoutInput.text.text)
        assertTrue(drawn.layoutInput.text.paragraphStyles.isNotEmpty())
    }

    @Test
    @Config(sdk = [36])
    fun android16BreaksKoreanByPhraseWithoutExtraParagraphs() {
        val drawn = fittedLayout("한국어 메뉴")
        assertEquals("한국어 메뉴", drawn.layoutInput.text.text)
        assertTrue(drawn.layoutInput.text.paragraphStyles.isEmpty())
        assertEquals(LineBreak.WordBreak.Phrase, drawn.layoutInput.style.lineBreak.wordBreak)
    }

    private fun fittedLayout(value: String, room: Int = 300): TextLayoutResult {
        composeRule.setContent {
            CrosstuneTheme {
                // Give the text the same width it was measured for, as the menu row does.
                Box(Modifier.width(with(LocalDensity.current) { room.toDp() })) {
                    FittedValueText(value, MaterialTheme.typography.bodyMedium, room)
                }
            }
        }
        return composeRule.onNodeWithTag(MENU_VALUE_TAG).assertTextEquals(value).textLayout()
    }

    /** The very start and the very end of a text are no place inside a word, and have no letter on one side to be asked about. */
    @Test
    fun theStartAndTheEndOfATextSplitNoWord() {
        for (text in listOf("ハングル", "시스템", "150개")) {
            assertTrue(text, endsAtWords(text, listOf(0)))
            assertTrue(text, endsAtWords(text, listOf(text.length)))
        }
    }

    /** A value in the Latin script is never asked where its lines end: it is sized by its words, as it was. */
    @Test
    fun aLatinValueIsSizedByItsWordsAloneAndItsLinesAreNotAsked() {
        measure()
        assertEquals(14.sp, valueSize("Kingdom of the United States", style.copy(fontSize = 14.sp), 100_000, 2f, widthOf) { _, _, _ -> error("asked where its lines end") })
        assertEquals(false, isBrokenBetweenLetters("Kingdom ÄÖ ß é"))
        for (text in listOf("在", "시", "あ", "ア")) assertEquals(text, true, isBrokenBetweenLetters("a $text b"))
    }

    /** Korean and Japanese break by phrase; Chinese and any other keep the style's own rule. */
    @Test
    fun aValueWithHangulOrKanaBreaksByPhraseAndAnyOtherKeepsItsStylesRule() {
        measure()
        val phrase = LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase)
        for (value in listOf("시스템 기본값", "システムの", "デフォルト", "Music에서")) assertEquals(value, phrase, valueLineBreak(value, style))
        val own = style.copy(lineBreak = LineBreak.Paragraph)
        for (value in listOf("在 YouTube", "Kingdom")) assertEquals(value, LineBreak.Paragraph, valueLineBreak(value, own))
    }

    /** The line ends are where Android draws them: after "Kingdom" in a room as wide as it, none in a room for all of it. */
    @Test
    fun theLineEndsAreWhereTheTextIsDrawnToEndItsLines() {
        measure()
        val kingdom = widthOf("Kingdom", style)
        assertEquals(listOf(7, 14), endsOf("Kingdom United States", style, kingdom).take(2))
        assertEquals(emptyList<Int>(), endsOf("Kingdom United States", style, 100_000))
    }

    @Test
    fun fittedValueStyleShrinksAndHyphenatesLatinWordsWhenRoomIsTooSmall() {
        measure()
        val kingdom = widthOf("Kingdom", style)
        val shrunk = fittedValueStyle("Kingdom", style, kingdom - 1, fontScale, measurer)
        assertTrue("${shrunk.fontSize} >= ${style.fontSize}", shrunk.fontSize < style.fontSize)
        assertEquals(Hyphens.None, shrunk.hyphens)
        val tight = fittedValueStyle("Kingdom", style, 1, fontScale, measurer)
        assertEquals(Hyphens.Auto, tight.hyphens)
    }
}

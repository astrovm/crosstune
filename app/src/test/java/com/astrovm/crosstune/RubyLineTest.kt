package com.astrovm.crosstune

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Readings over a line laid out as a whole, with real text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RubyLineTest {

    @get:Rule
    val compose = createComposeRule()

    private val measurer = testTextMeasurer()

    private val style = TextStyle(fontSize = 20.sp)

    /** [parts] spaced out for their readings, [scale] times as big as the words, as measured. */
    private fun spaced(parts: List<Ruby>, scale: Float = READING_SCALE, words: TextStyle = style) =
        rubyText(parts, measurer.spacing(words, readingStyle(words, scale), Density(1f)))

    private fun laidOut(parts: List<Ruby>, width: Int, words: TextStyle = style) =
        measurer.measure(spaced(parts, words = words), words, constraints = Constraints(maxWidth = width))

    private fun readingWidth(reading: String, scale: Float = READING_SCALE) = measurer.measure(reading, readingStyle(style, scale)).size.width.toFloat()

    /**
     * How wide [part] is, spaced out, in the middle of a line: there every Android spaces each letter on both sides, where Android 15 on
     * leaves the spacing off at a line's start and end.
     */
    private fun midLineWidth(part: Ruby, scale: Float = READING_SCALE): Float {
        val around = Ruby("あ")
        val line = measurer.measure(spaced(listOf(around, part, around), scale), style).size.width
        return (line - 2 * measurer.measure("あ", style).size.width).toFloat()
    }

    /** [parts] laid out with no room made for their readings, so readings side by side run into each other where they're centred. */
    private fun unspaced(parts: List<Ruby>, width: Int) = measurer.measure(rubyText(parts) { _, _ -> 0f }, style, constraints = Constraints(maxWidth = width))

    @Test
    fun aPieceIsSpacedOutOnlyWhenItsReadingIsWider() {
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("に"), Ruby("星", "ほし"), Ruby("承", "うけたまわ"))
        val text = spaced(parts)
        assertEquals("夜空に星承", text.text)
        // Three kana at under half size fit over two kanji, and two over one; five don't fit over one.
        val spacing = text.spanStyles.single()
        assertEquals(4 to 5, spacing.start to spacing.end)
        assertTrue(spacing.item.letterSpacing.isEm)
        // Spaced out to be as wide as its reading, as measured.
        assertEquals(readingWidth("うけたまわ"), midLineWidth(Ruby("承", "うけたまわ")), 1.5f)
        assertEquals(0, spaced(listOf(Ruby("夜空", "よぞら"), Ruby("に"))).spanStyles.size)
        // Spread over each letter of a piece of two.
        val two = listOf(Ruby("今日", "きょうのひる"))
        assertEquals(0 to 2, spaced(two).spanStyles.single().let { it.start to it.end })
        assertEquals(readingWidth("きょうのひる"), midLineWidth(two.single()), 1.5f)
    }

    @Test
    fun aPieceWithNoLettersIsntSpacedOut() {
        assertEquals(0, spaced(listOf(Ruby("", "よ"), Ruby("夜"))).spanStyles.size)
    }

    @Test
    fun biggerReadingsSpaceTheirPiecesOutMore() {
        assertEquals(0, spaced(listOf(Ruby("夜空", "よぞら"))).spanStyles.size)
        // Three kana at 0.8 are wider than two kanji.
        val sky = listOf(Ruby("夜空", "よぞら"))
        assertEquals(1, spaced(sky, scale = 0.8f).spanStyles.size)
        assertEquals(readingWidth("よぞら", 0.8f), midLineWidth(sky.single(), 0.8f), 1.5f)
    }

    @Test
    fun aReadingWiderThanTheLineIsMadeSmallerToFitIt() {
        val parts = listOf(Ruby("夜", "よるよるよるよるよる"))
        val words = laidOut(parts, 60)
        val over = readingStyle(style, READING_SCALE)
        assertTrue("the reading is ${readingWidth("よるよるよるよるよる")} px wide, the line 60", readingWidth("よるよるよるよるよる") > 60f)
        val drawn = drawnReadings(parts, words, over, measurer).single()
        assertTrue("drawn from ${drawn.left} to ${drawn.right} px, in a line ${words.size.width} px wide", drawn.left >= 0f && drawn.right <= words.size.width)
        assertTrue(drawn.label.layoutInput.style.fontSize < over.fontSize)
        // One that fits stays as it is.
        val fits = drawnReadings(listOf(Ruby("夜", "よ")), laidOut(listOf(Ruby("夜", "よ")), 60), over, measurer).single()
        assertEquals(over.fontSize, fits.label.layoutInput.style.fontSize)
    }

    @Test
    fun aReadingIsMadeNoSmallerThanTheSmallest() {
        val parts = listOf(Ruby("夜", "よ".repeat(400)))
        val words = laidOut(parts, 20)
        val drawn = drawnReadings(parts, words, readingStyle(style, READING_SCALE), measurer).single()
        assertEquals(1f, drawn.label.layoutInput.style.fontSize.value, 0.001f)
    }

    @Test
    fun readingsSideBySideAreMovedApartAlongTheirRow() {
        val parts = listOf(Ruby("夜", "よるよる"), Ruby("空", "そらそら"), Ruby("にきらめく"), Ruby("星", "ほしほし"))
        val words = unspaced(parts, 400)
        val over = readingStyle(style, READING_SCALE)
        val centred = readingPlaces(parts, words).map { it.center - readingWidth(it.reading) / 2 }
        assertTrue("centred, they start at $centred", centred[1] < centred[0] + readingWidth("よるよる"))
        val drawn = drawnReadings(parts, words, over, measurer)
        assertEquals(listOf("よるよる", "そらそら", "ほしほし"), drawn.map { it.label.layoutInput.text.text })
        drawn.zipWithNext().forEach { (left, right) -> assertTrue("${left.left} to ${left.right}, then ${right.left}", left.right <= right.left) }
        assertTrue(drawn.first().left >= 0f && drawn.last().right <= words.size.width)
        // Kept at their size, as they fit side by side.
        drawn.forEach { assertEquals(over.fontSize, it.label.layoutInput.style.fontSize) }
    }

    @Test
    fun readingsTooWideSideBySideAreMadeSmallerTogether() {
        val parts = listOf(Ruby("夜", "よるよるよる"), Ruby("空", "そらそらそら"))
        val words = unspaced(parts, 400)
        assertTrue(readingWidth("よるよるよる") + readingWidth("そらそらそら") > words.size.width)
        val drawn = drawnReadings(parts, words, readingStyle(style, READING_SCALE), measurer)
        assertTrue("${drawn.map { it.left to it.right }} in ${words.size.width}", drawn[0].left >= 0f && drawn[0].right <= drawn[1].left && drawn[1].right <= words.size.width)
        assertEquals(drawn[0].label.layoutInput.style.fontSize, drawn[1].label.layoutInput.style.fontSize)
        assertTrue(drawn[0].label.layoutInput.style.fontSize < readingStyle(style, READING_SCALE).fontSize)
    }

    @Test
    fun readingsOnDifferentRowsAreLeftWhereTheyAre() {
        // Six a row: each piece starts a row, under the other's reading, and each reading stays centred over its own.
        val parts = listOf(Ruby("夜", "よる"), Ruby("あいうえお"), Ruby("空", "そら"))
        val words = unspaced(parts, 120)
        val drawn = drawnReadings(parts, words, readingStyle(style, READING_SCALE), measurer)
        assertEquals(listOf(0, 1), drawn.map { it.row })
        readingPlaces(parts, words).zip(drawn).forEach { (place, it) -> assertEquals(place.center - it.label.size.width / 2f, it.left, 0.001f) }
    }

    @Test
    fun aRowMayNotBreakOnlyInsideAPieceWithAReading() {
        // の東京に都庁舎へ: inside 東京 at 2, inside 都庁舎 at 5 and 6. Before and after each piece, and inside one with no reading, it may.
        val parts = listOf(Ruby("の"), Ruby("東京", "とうきょう"), Ruby("にの"), Ruby("都庁舎", "とちょうしゃ"), Ruby("へ"))
        assertEquals(setOf(2, 6, 7), insideReadPieces(parts))
        assertEquals(emptySet<Int>(), insideReadPieces(listOf(Ruby("夜", "よる"), Ruby("空", "そら"))))
    }

    @Test
    fun aReadingExactlyAsWideAsTheRowFitsIt() {
        val reading = "ゆめのなか"
        val wide = measurer.measure(reading, readingStyle(style, READING_SCALE)).size.width
        assertTrue(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide)(style.fontSize))
        assertFalse(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide - 1)(style.fontSize))
        // Every reading has to fit: one too wide is enough not to.
        assertFalse(measurer.readingsFit(listOf("よ", reading), style, READING_SCALE, wide - 1)(style.fontSize))
        // At the size asked, and as big beside it as asked.
        assertTrue(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide - 1)(style.fontSize * 0.5f))
        assertFalse(measurer.readingsFit(listOf(reading), style, MAX_READING_SCALE, wide)(style.fontSize))
    }

    @Test
    fun eachReadingSitsOverItsPieceOnItsRow() {
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("にきらめく"), Ruby("星", "ほし"))
        // Seven kanji and kana a row, at most: the last piece goes to the next row.
        val words = laidOut(parts, 140)
        val places = readingPlaces(parts, words)
        assertEquals(listOf("よぞら", "ほし"), places.map { it.reading })
        val sky = words.getBoundingBox(0).left to words.getBoundingBox(1).right
        assertEquals((sky.first + sky.second) / 2, places[0].center, 0.5f)
        assertEquals(words.getLineTop(0), places[0].top)
        val star = words.getBoundingBox(7)
        assertEquals(1, words.getLineForOffset(7))
        assertEquals((star.left + star.right) / 2, places[1].center, 0.5f)
        assertEquals(words.getLineTop(1), places[1].top)
        assertTrue(places[1].top > places[0].top)
    }

    @Test
    fun readingsAreDrawnOverTheirKanjiOnly() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(400.dp)) {
                    RubyLine(listOf(Ruby("あいう"), Ruby("夜空", "よぞら")), TextStyle(fontSize = 40.sp, lineHeight = 48.sp))
                }
            }
        }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        // The readings' row, over the words: drawn over 夜空, from 120 to 200, and not over あいう.
        val ground = image.getPixel(image.width - 1, 0)
        fun inked(from: Int, to: Int) = (from until to).any { x -> (0 until 16).any { y -> image.getPixel(x, y) != ground } }
        assertTrue(inked(125, 195))
        assertFalse(inked(0, 110))
    }

    @Test
    fun onlyRowsWithReadingsHaveRoomOverThem() {
        // Seven kanji and kana a row, at most: the last piece goes to the next row.
        val first = listOf(Ruby("夜空", "よぞら"), Ruby("にきらめく"), Ruby("星"))
        assertEquals(listOf(10f, 10f), rowShifts(first, laidOut(first, 140), 10f))
        val second = listOf(Ruby("夜空"), Ruby("にきらめく"), Ruby("星", "ほし"))
        assertEquals(listOf(10f, 20f), rowShifts(second, laidOut(second, 140), 10f))
        // The first row has room even with none, so a line stays where it is as its readings come.
        val none = listOf(Ruby("夜空にきらめく星"))
        assertEquals(listOf(10f, 10f), rowShifts(none, laidOut(none, 140), 10f))
        assertEquals(listOf(10f), rowShifts(none, laidOut(none, 400), 10f))
    }

    @Test
    fun aRowWithNoReadingsSitsRightUnderTheOneBefore() {
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("にきらめく星"))
        val style = TextStyle(fontSize = 40.sp, lineHeight = 48.sp)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(280.dp)) { RubyLine(parts, style) }
            }
        }
        // Seven a row: two rows, readings over the first only.
        val words = measurer.measure(spaced(parts, words = style), style, constraints = Constraints(maxWidth = 280))
        assertEquals(2, words.lineCount)
        // The words, and one row of readings, 40 × (0.45 + 0.05) high, over the first.
        assertEquals(words.size.height + 20, compose.onRoot().fetchSemanticsNode().size.height)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val ground = image.getPixel(image.width - 1, 0)
        fun inked(top: Float, bottom: Float) = (top.toInt() until bottom.toInt()).any { y -> (0 until image.width).any { x -> image.getPixel(x, y) != ground } }
        // The second row's words are right under the first's, with no room for readings between.
        assertTrue(inked(20 + words.getLineTop(1), 20 + words.getLineBottom(1)))
        assertFalse(inked(20 + words.getLineBottom(1), image.height.toFloat()))
    }

    @Test
    fun aPieceBrokenOverTwoRowsHasItsReadingOverItsFirst() {
        val parts = listOf(Ruby("あいうえお"), Ruby("夜空", "よぞら"))
        // Six a row: 夜 ends the first, 空 starts the second.
        val words = laidOut(parts, 120)
        assertEquals(0, words.getLineForOffset(5))
        assertEquals(1, words.getLineForOffset(6))
        val place = readingPlaces(parts, words).single()
        assertEquals((words.getBoundingBox(5).left + words.getLineRight(0)) / 2, place.center, 0.5f)
        assertEquals(words.getLineTop(0), place.top)
    }

    @Test
    fun piecesThatArentInTheLaidOutWordsHaveNoPlace() {
        // Words laid out for parts since replaced, a moment before they're laid out again.
        val words = laidOut(listOf(Ruby("夜")), 400)
        assertEquals(emptyList<ReadingPlace>(), readingPlaces(listOf(Ruby("夜空", "よぞら")), words))
        assertEquals(emptyList<ReadingPlace>(), readingPlaces(listOf(Ruby("", "よ")), words))
        assertEquals(listOf("よる"), readingPlaces(listOf(Ruby("夜", "よる")), words).map { it.reading })
    }

    @Test
    fun japaneseIsLaidOutAsJapaneseBrokenBetweenItsPhrases() {
        val style = TextStyle(fontSize = 20.sp)
        val japanese = style.writing("終わらない歌を歌おう クソッタレの世界のため")
        assertEquals(LocaleList("ja"), japanese.localeList)
        assertEquals(LineBreak.WordBreak.Phrase, japanese.lineBreak.wordBreak)
        // Anything else is laid out as it was.
        assertEquals(style, style.writing("Plastic Love"))
    }
}

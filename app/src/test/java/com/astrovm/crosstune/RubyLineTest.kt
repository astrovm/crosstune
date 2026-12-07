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

    private val over = readingStyle(style, READING_SCALE)

    private val floor = readingFloor(style, READING_SCALE)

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

    private fun drawn(parts: List<Ruby>, width: Int) = drawnReadings(parts, laidOut(parts, width), over, measurer, floor)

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
        val two = listOf(Ruby("心太", "ところてん"))
        assertEquals(0 to 2, spaced(two).spanStyles.single().let { it.start to it.end })
        assertEquals(readingWidth("ところてん"), midLineWidth(two.single()), 1.5f)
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
    fun aLetterOutsideTheFirstPlaneOrWithAVariantIsSpacedAsOne() {
        // 𠮷 is two UTF-16 units, and 葛 with a variant chosen is 葛 and a selector; Android spaces each as one letter.
        assertEquals(listOf(1, 1, 2), listOf("𠮷", "葛󠄀", "東京").map(::spacedLetters))
        assertEquals(readingWidth("よし", MAX_READING_SCALE), midLineWidth(Ruby("𠮷", "よし"), MAX_READING_SCALE), 1.5f)
        assertEquals(readingWidth("くず", MAX_READING_SCALE), midLineWidth(Ruby("葛󠄀", "くず"), MAX_READING_SCALE), 1.5f)
    }

    @Test
    fun readingsSideBySideAtARowsStartStayClearOfEachOther() {
        // Android 15 on leaves 東京's spacing off before it, at the row's start, so it's drawn narrower than its reading.
        val parts = listOf(Ruby("東京", "とうきょう"), Ruby("都庁", "とちょう"))
        val words = laidOut(parts, 400)
        val places = readingPlaces(parts, words, over, measurer)
        val drawn = drawnReadings(parts, words, over, measurer, floor)
        assertTrue("${drawn[0].left} to ${drawn[0].right}, then ${drawn[1].left}", drawn[0].right <= drawn[1].left)
        assertTrue(drawn.first().left >= 0f && drawn.last().right <= words.size.width)
        // Each still over the middle of its own piece; 都庁's at its size, only the one with less room made smaller.
        places.zip(drawn).forEach { (place, it) -> assertTrue("${it.left} to ${it.right}, over ${place.center}", it.left <= place.center && it.right >= place.center) }
        assertEquals(over.fontSize, drawn[1].label.layoutInput.style.fontSize)
        assertTrue(drawn[0].label.layoutInput.style.fontSize >= floor)
    }

    @Test
    fun readingsOnDifferentRowsAreLeftWhereTheyAre() {
        // Six a row: each piece starts a row, under the other's reading, and each reading stays centred over its own.
        val parts = listOf(Ruby("夜", "よる"), Ruby("あいうえお"), Ruby("空", "そら"))
        val words = laidOut(parts, 120)
        val drawn = drawnReadings(parts, words, over, measurer, floor)
        assertEquals(listOf(0, 1), drawn.map { it.row })
        readingPlaces(parts, words, over, measurer).zip(drawn).forEach { (place, it) -> assertEquals(place.center - it.label.size.width / 2f, it.left, 0.001f) }
    }

    @Test
    fun aRowBrokenInsideAPieceBreaksItsReadingOverEachRowOfIt() {
        // 東京都庁舎, spaced out for its reading, is wider than the line: what fits over it on the first row goes there, the rest under.
        val parts = listOf(Ruby("夜", "よる"), Ruby("に"), Ruby("東京都庁舎", "とうきょうとちょうしゃ"))
        val words = laidOut(parts, 100)
        assertTrue(words.lineCount > 1)
        val places = readingPlaces(parts, words, over, measurer)
        assertEquals("とうきょうとちょうしゃ", places.drop(1).joinToString("") { it.reading })
        assertEquals(listOf(0, 0, 1), places.map { it.row })
        // No row's reading starts on a small kana.
        assertTrue(places.none { it.reading.first() in "ゃゅょっ" })
        val drawn = drawnReadings(parts, words, over, measurer, floor)
        // よる keeps its size; each is over the middle of its own letters, and the one over 東京都 isn't over に.
        assertEquals(over.fontSize, drawn[0].label.layoutInput.style.fontSize)
        places.zip(drawn).forEach { (place, it) -> assertTrue("${it.left} to ${it.right}, over ${place.center}", it.left <= place.center && it.right >= place.center) }
        assertTrue("${drawn[1].left}, に ends ${words.getBoundingBox(1).right}", drawn[1].left >= words.getBoundingBox(1).right)
    }

    @Test
    fun aPieceBrokenOverTwoRowsHasItsReadingBrokenOverThem() {
        val parts = listOf(Ruby("あいうえお"), Ruby("夜空", "よぞら"))
        // Six a row: 夜 ends the first, 空 starts the second. よぞら is narrower than 夜空: what fits over 夜 stays over it, the rest over 空.
        val words = laidOut(parts, 120)
        assertEquals(0, words.getLineForOffset(5))
        assertEquals(1, words.getLineForOffset(6))
        val places = readingPlaces(parts, words, over, measurer)
        assertEquals(listOf("よぞ", "ら"), places.map { it.reading })
        assertEquals(listOf(0, 1), places.map { it.row })
        assertEquals(words.getLineTop(0), places[0].top)
        assertEquals(words.getLineTop(1), places[1].top)
    }

    @Test
    fun aReadingWiderThanItsRoomIsMadeSmallerToFitIt() {
        val parts = listOf(Ruby("承", "うけたまわ"))
        val words = laidOut(parts, 30)
        assertTrue("the reading is ${readingWidth("うけたまわ")} px wide, the line ${words.size.width}", readingWidth("うけたまわ") > words.size.width)
        val drawn = drawnReadings(parts, words, over, measurer, floor).single()
        assertTrue("drawn from ${drawn.left} to ${drawn.right} px, in a line ${words.size.width} px wide", drawn.left >= 0f && drawn.right <= words.size.width)
        val size = drawn.label.layoutInput.style.fontSize
        assertTrue("$size, between $floor and ${over.fontSize}", size < over.fontSize && size >= floor)
        // Its line height with it, so it sits at the bottom of the band, by its letters.
        assertEquals(over.lineHeight.value * size.value / over.fontSize.value, drawn.label.layoutInput.style.lineHeight.value, 0.01f)
        assertEquals(measurer.measure("うけたまわ", over).firstBaseline - drawn.label.firstBaseline, drawn.drop, 0.001f)
        assertTrue(drawn.drop > 0f)
        // One that fits stays as it is, where it is.
        val fits = drawn(listOf(Ruby("夜", "よ")), 60).single()
        assertEquals(over.fontSize, fits.label.layoutInput.style.fontSize)
        assertEquals(0f, fits.drop)
    }

    @Test
    fun aReadingIsMadeNoSmallerThanTheWordsSmallestGivesWhereItFitsAtThat() {
        val parts = listOf(Ruby("承", "うけたまわ"))
        val atFloor = measurer.measure("うけたまわ", over.copy(fontSize = floor)).size.width
        // Room for it a little over its size at the floor: a step from the size it's set at would make it smaller than that.
        val words = laidOut(parts, atFloor + 1)
        val drawn = drawnReadings(parts, words, over, measurer, floor).single()
        assertTrue("${drawn.label.layoutInput.style.fontSize}, the floor $floor", drawn.label.layoutInput.style.fontSize >= floor)
        assertTrue(drawn.right <= words.size.width)
        // With less room than it takes at the floor, it's made smaller still, to stay in it.
        val narrower = laidOut(parts, atFloor - 4)
        val small = drawnReadings(parts, narrower, over, measurer, floor).single()
        assertTrue(small.label.layoutInput.style.fontSize < floor)
        assertTrue("${small.left} to ${small.right} in ${narrower.size.width}", small.left >= 0f && small.right <= narrower.size.width)
    }

    @Test
    fun theFloorIsTheReadingsSizeOverTheWordsAtTheirSmallest() {
        assertEquals(8.sp * READING_SCALE, readingFloor(TextStyle(fontSize = 20.sp), READING_SCALE))
        assertEquals(8.sp * MAX_READING_SCALE, readingFloor(TextStyle(fontSize = 8.sp), MAX_READING_SCALE))
        // Words smaller than that have readings no smaller than they're set.
        assertEquals(6.sp * READING_SCALE, readingFloor(TextStyle(fontSize = 6.sp), READING_SCALE))
    }

    @Test
    fun eachReadingSitsOverItsPieceOnItsRow() {
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("にきらめく"), Ruby("星", "ほし"))
        // Seven kanji and kana a row, at most: the last piece goes to the next row.
        val words = laidOut(parts, 140)
        val places = readingPlaces(parts, words, over, measurer)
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
        assertEquals(listOf(10f, 10f), rowShifts(setOf(0), 2, 10f))
        assertEquals(listOf(10f, 20f), rowShifts(setOf(1), 2, 10f))
        // The first row has room even with none, so a line stays where it is as its readings come.
        assertEquals(listOf(10f, 10f), rowShifts(emptySet(), 2, 10f))
        assertEquals(listOf(10f), rowShifts(emptySet(), 1, 10f))
        assertEquals(listOf(10f, 20f, 20f, 30f), rowShifts(setOf(0, 1, 3), 4, 10f))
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
    fun piecesThatArentInTheLaidOutWordsHaveNoPlace() {
        // Words laid out for parts since replaced, a moment before they're laid out again.
        val words = laidOut(listOf(Ruby("夜")), 400)
        assertEquals(emptyList<ReadingPlace>(), readingPlaces(listOf(Ruby("夜空", "よぞら")), words, over, measurer))
        assertEquals(emptyList<ReadingPlace>(), readingPlaces(listOf(Ruby("", "よ")), words, over, measurer))
        assertEquals(listOf("よる"), readingPlaces(listOf(Ruby("夜", "よる")), words, over, measurer).map { it.reading })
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

    @Test
    fun aRowMayNotBreakOnlyInsideAPieceWithAReading() {
        // の東京にの都庁舎へ: inside 東京 at 2, inside 都庁舎 at 6 and 7. Before and after each piece, and inside one with no reading, it may.
        val parts = listOf(Ruby("の"), Ruby("東京", "とうきょう"), Ruby("にの"), Ruby("都庁舎", "とちょうしゃ"), Ruby("へ"))
        assertEquals(setOf(2, 6, 7), insideReadPieces(parts))
        assertEquals(emptySet<Int>(), insideReadPieces(listOf(Ruby("夜", "よる"), Ruby("空", "そら"))))
    }

    @Test
    fun aReadingExactlyAsWideAsTheRowFitsIt() {
        val reading = "こころざし"
        val wide = measurer.measure(reading, over).size.width
        assertTrue(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide)(style.fontSize))
        assertFalse(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide - 1)(style.fontSize))
        // Every reading has to fit: one too wide is enough not to.
        assertFalse(measurer.readingsFit(listOf("よ", reading), style, READING_SCALE, wide - 1)(style.fontSize))
        // At the size asked, and as big beside it as asked.
        assertTrue(measurer.readingsFit(listOf(reading), style, READING_SCALE, wide - 1)(style.fontSize * 0.5f))
        assertFalse(measurer.readingsFit(listOf(reading), style, MAX_READING_SCALE, wide)(style.fontSize))
    }
}

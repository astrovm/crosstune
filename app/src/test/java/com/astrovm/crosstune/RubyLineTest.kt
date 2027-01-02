package com.astrovm.crosstune

import androidx.compose.ui.Alignment
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.text.font.FontWeight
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
import org.robolectric.annotation.Config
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

    /** The readings drawn over [parts] as laid out in [width], or over [words]: on a time limit, so a loop that never ends fails. */
    private fun drawn(parts: List<Ruby>, width: Int) = drawn(parts, laidOut(parts, width))

    private fun drawn(parts: List<Ruby>, words: TextLayoutResult) = soon { drawnReadings(parts, words, over, measurer, floor) }

    /** The readings drawn on a row [width] wide at [places], on a time limit. */
    private fun row(width: Float, vararg places: ReadingPlace) = soon { measurer.rowOfReadings(places.toList(), over, floor, width) }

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
        val drawn = drawn(parts, words)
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
        val drawn = drawn(parts, words)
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
        val drawn = drawn(parts, words)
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
        val drawn = drawn(parts, words).single()
        assertTrue("drawn from ${drawn.left} to ${drawn.right} px, in a line ${words.size.width} px wide", drawn.left >= 0f && drawn.right <= words.size.width)
        // Made only as small as it takes: about as wide as the line.
        assertTrue("${drawn.label.size.width} px wide, in ${words.size.width}", drawn.label.size.width >= words.size.width - 4)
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
        val drawn = drawn(parts, words).single()
        assertTrue("${drawn.label.layoutInput.style.fontSize}, the floor $floor", drawn.label.layoutInput.style.fontSize >= floor)
        assertTrue(drawn.right <= words.size.width)
        // With less room than it takes at the floor, it's made smaller still, to stay in it.
        val narrower = laidOut(parts, atFloor - 4)
        val small = drawn(parts, narrower).single()
        assertTrue(small.label.layoutInput.style.fontSize < floor)
        assertTrue("${small.label.size.width} px wide, in ${narrower.size.width}", small.label.size.width >= narrower.size.width - 4)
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
    fun aPieceEndingALetterShortOfItsRowsEndHasItsReadingOverItselfAlone() {
        val parts = listOf(Ruby("あいう"), Ruby("夜空", "よぞら"), Ruby("えおか"))
        // Six a row: 夜空 and え end the first, お starts the second.
        val words = laidOut(parts, 120)
        assertEquals(0, words.getLineForOffset(5))
        assertEquals(1, words.getLineForOffset(6))
        val place = readingPlaces(parts, words, over, measurer).single()
        assertEquals((words.getBoundingBox(3).left + words.getBoundingBox(4).right) / 2, place.center, 0.5f)
    }

    @Test
    fun theWordsShowOnTheirFirstFrameBeforeTheirRowsAreMovedApart() {
        // Its rows are moved apart once the words are laid out, a frame later; until then the words show where they are.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(400.dp)) {
                    RubyLine(listOf(Ruby("夜空", "よぞら")), TextStyle(fontSize = 40.sp, lineHeight = 48.sp))
                }
            }
        }
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val ground = image.getPixel(image.width - 1, image.height - 1)
        assertTrue((0 until 80).any { x -> (0 until image.height).any { y -> image.getPixel(x, y) != ground } })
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
        // So is a Chinese line with the dot Unicode keeps among the kana.
        assertEquals(style, style.writing("我爱你・我想你"))
    }

    @Test
    fun koreanIsLaidOutAsKoreanBrokenBetweenItsWords() {
        val style = TextStyle(fontSize = 20.sp, lineBreak = LineBreak.Paragraph)
        val korean = style.writing("사랑해 너를 정말로")
        assertEquals(LocaleList("ko"), korean.localeList)
        assertEquals(LineBreak.WordBreak.Phrase, korean.lineBreak.wordBreak)
        assertEquals(korean, style.writing("너・나"))
        // Only how it breaks between words changes: the style's own way of filling its rows stays.
        assertEquals(LineBreak.Paragraph.strategy, korean.lineBreak.strategy)
        assertEquals(LineBreak.Paragraph.strictness, korean.lineBreak.strictness)
        // Chinese and Hebrew are laid out as they were.
        assertEquals(style, style.writing("晴天"))
        assertEquals(style, style.writing("שלום עולם"))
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

    @Test
    fun aPieceOfTwoLettersHasAPlaceAsWideAsItsSpaced() {
        // 心太 read ところてん at the biggest readings, between two に: its spacing spread over both letters, its place is its reading's width.
        val parts = listOf(Ruby("に"), Ruby("心太", "ところてん"), Ruby("に"))
        val words = measurer.measure(spaced(parts, MAX_READING_SCALE), style, constraints = Constraints(maxWidth = 400))
        val place = readingPlaces(parts, words, readingStyle(style, MAX_READING_SCALE), measurer).single()
        assertEquals(words.getBoundingBox(1).left, place.left)
        assertEquals(readingWidth("ところてん", MAX_READING_SCALE), place.right - place.left, 1.5f)
    }

    @Test
    fun aSpacedPieceEndingARowKeepsItsWholeReading() {
        // 承 read うけたまわ, last on its row, with more on the next: Android 15 on leaves its spacing after it off at the row's end, so
        // the row ends before its reading would, and still the whole reading goes over it.
        val parts = listOf(Ruby("あいう"), Ruby("承", "うけたまわ"), Ruby("えお"))
        val words = laidOut(parts, (60..400).first { laidOut(parts, it).getLineEnd(0) == 4 })
        assertEquals(listOf("うけたまわ" to 0), readingPlaces(parts, words, over, measurer).map { it.reading to it.row })
    }

    private fun place(reading: String, left: Float, right: Float) = ReadingPlace(reading, left, right, 0f)

    @Test
    fun aReadingWiderThanItsPieceStaysInItsRoomPastTheOneBefore() {
        // 都庁 drawn narrower than とちょう, right after 東京: centred, とちょう would run back over とうきょう, so it starts where 東京 ends.
        val drawn = row(200f, place("とうきょう", 0f, 45f), place("とちょう", 45f, 55f))
        assertTrue("${drawn[0].right}, then ${drawn[1].left}", drawn[1].left >= drawn[0].right)
        assertEquals(45f, drawn[1].left)
        drawn.forEach { assertEquals(over.fontSize, it.label.layoutInput.style.fontSize) }
    }

    @Test
    fun aReadingInARoomAfterAnotherIsMadeNoSmallerThanTheFloorWhereItFitsAtThat() {
        // うけたまわ after とうきょう, with a little more room than it takes at the floor, or just that: as at a row's start, no smaller.
        val atFloor = measurer.measure("うけたまわ", over.copy(fontSize = floor)).size.width
        for (room in listOf(atFloor + 1, atFloor)) {
            val drawn = row(45f + room, place("とうきょう", 0f, 45f), place("うけたまわ", 45f, 47f)).last()
            assertTrue("in $room px: ${drawn.label.layoutInput.style.fontSize}, the floor $floor", drawn.label.layoutInput.style.fontSize >= floor)
            assertTrue(drawn.left >= 45f && drawn.right <= 45f + room)
        }
    }

    @Test
    fun aReadingInARoomNarrowerThanItAtTheFloorIsMadeSmallerToStayInIt() {
        // とうきょう and うけたまわ side by side, each with less room than it takes at the floor: each made smaller still, in its own room.
        val atFloor = measurer.measure("うけたまわ", over.copy(fontSize = floor)).size.width
        val room = atFloor - 4f
        val drawn = row(2 * room, place("とうきょう", 0f, room), place("うけたまわ", room, 2 * room))
        assertTrue("${drawn[0].left} to ${drawn[0].right}, in 0 to $room", drawn[0].left >= 0f && drawn[0].right <= room)
        assertTrue("${drawn[1].left} to ${drawn[1].right}, in $room to ${2 * room}", drawn[1].left >= room && drawn[1].right <= 2 * room)
        drawn.forEach { assertTrue(it.label.layoutInput.style.fontSize < floor) }
    }

    @Test
    fun aReadingExactlyAsWideAsItsRoomKeepsItsSize() {
        val wide = measurer.measure("とうきょう", over).size.width.toFloat()
        val drawn = row(wide, place("とうきょう", 0f, wide)).single()
        assertEquals(over.fontSize, drawn.label.layoutInput.style.fontSize)
        assertEquals(0f, drawn.left)
    }

    @Test
    fun aReadingWiderThanItsRoomEvenAtItsVerySmallestIsDrawnAtThat() {
        // A piece at a row's edge with a pixel of room: うけたまわ is wider than that at any size, and is made no smaller than 1 sp.
        val drawn = row(1f, place("うけたまわ", 0f, 1f)).single()
        assertEquals(1f, drawn.label.layoutInput.style.fontSize.value, 0.001f)
    }

    @Test
    fun aReadingBrokenOverRowsBreaksWhereItsRoomEndsNeverBeforeASmallKana() {
        fun wide(text: String) = measurer.measure(text, over).size.width.toFloat()
        // As much as fits: とう in exactly its own width.
        assertEquals(2, measurer.fitting("とうきょう", over, wide("とう")))
        // とうき fits, but ょ can't start the rest: とう.
        assertEquals(2, measurer.fitting("とうきょう", over, wide("とうき") + 1))
        // All of it, where it all fits.
        assertEquals(5, measurer.fitting("とうきょう", over, 1000f))
        // At least the first letter, even with a small kana after it.
        assertEquals(1, measurer.fitting("きょう", over, 1f))
    }

    @Test
    fun aReadingInLatinLettersIsCutAtTheEndOfTheWordNearestItsShare() {
        val reading = "saranghae neoreul jeongmallo"
        // 22 letters in: "neoreul" ends 5 before, "jeongmallo" 6 after.
        assertEquals("saranghae neoreul".length, wordsTo(reading, 22f))
        assertEquals(reading.length, wordsTo(reading, 23f))
        // Past the end, all of it; under half its first word, none.
        assertEquals(reading.length, wordsTo(reading, 40f))
        assertEquals(0, wordsTo(reading, 4f))
        assertEquals(0, wordsTo(reading, -3f))
        // Two spaces between words: the first word ends at the first. A space before the first word ends none.
        assertEquals("ani".length, wordsTo("ani  ohev", 4f))
        assertEquals(" ani".length, wordsTo(" ani ohev", 3f))
    }

    @Test
    fun aRowWithTooSmallAShareOfALineReadInLatinLettersHasNoReading() {
        // 사랑해요 read saranghaeyo, one word, broken a syllable a row or so: it goes whole over the row it ends nearest, none over the rest.
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp)
        val cardOver = readingStyle(card, CardSide().readingScale)
        val parts = Readings.rubyOf("사랑해요", "saranghaeyo")
        val words = (40..200).asSequence().map { measurer.measure(rubyText(parts, measurer.spacing(card, cardOver, Density(1f))), card, constraints = Constraints(maxWidth = it)) }.first { it.getLineEnd(0) == 1 }
        assertTrue(words.lineCount > 2)
        val places = readingPlaces(parts, words, cardOver, measurer)
        assertEquals(listOf("saranghaeyo"), places.map { it.reading })
        assertTrue(places.single().row in 1 until words.lineCount)
    }

    @Test
    @Config(sdk = [26, 34, 36])
    fun aKoreanLineInACardKeepsTheLastWordAndItsReadingTogetherWithoutExtraCharacters() {
        val text = "사랑해 너를 정말로"
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold).writing(text)
        val parts = Readings.rubyOf(text, "saranghae neoreul jeongmallo")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(220.dp)) { RubyLine(parts, card, CardSide().readingScale) }
            }
        }
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(layouts))
        val words = layouts.single()
        assertEquals(text, words.layoutInput.text.text)
        val rows = (0 until words.lineCount).map { text.substring(words.getLineStart(it), words.getLineEnd(it)) }
        assertEquals(listOf("사랑해 너를 ", "정말로"), rows)
        val readings = node.config[ReadingsDrawn].map { it.label.layoutInput.text.text to it.row }
        assertEquals(listOf("saranghae neoreul" to 0, "jeongmallo" to 1), readings)
    }

    @Test
    @Config(sdk = [26, 34, 36])
    fun theBreakBeforeAKoreanWordLeavesItsStudyLinkAndItsLetterSpacingOnTheSameLetters() {
        val text = "사랑해 너를 정말로"
        val word = "정말로"
        val start = text.indexOf(word)
        val taps = mutableListOf<String>()
        val linked = buildAnnotatedString {
            append(text)
            addStyle(SpanStyle(letterSpacing = 1.sp), start, text.length)
            addLink(LinkAnnotation.Clickable(word) { taps += word }, start, text.length)
        }
        val measured = forWordBreaks(linked)
        assertEquals("정\u2060말\u2060로", measured.spanStyles.single().let { measured.text.substring(it.start, it.end) })
        val style = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold).writing(text)
        val drawn = mutableListOf<TextLayoutResult>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                LineRoom(Modifier.width(220.dp), Alignment.TopStart) {
                    SongLineText(linked, style, onTextLayout = { drawn += it })
                }
            }
        }
        val words = drawn.last()
        val shown = words.layoutInput.text
        assertEquals(start, words.getLineStart(1))
        assertEquals(text, shown.text)
        // Text adds a span of its own for the clickable word. Both must stay on the original letters.
        assertEquals(linked.spanStyles, shown.spanStyles.filter { it.item.letterSpacing.isSp })
        assertTrue(shown.spanStyles.all { it.start == start && it.end == text.length })
        val link = shown.getLinkAnnotations(0, text.length).single()
        assertEquals(start, link.start)
        assertEquals(text.length, link.end)
        assertEquals(word, (link.item as LinkAnnotation.Clickable).tag)
        val line = compose.onNodeWithText(text, useUnmergedTree = true)
        line.performTouchInput { click(words.getBoundingBox(start - 2).center) }
        assertTrue(taps.isEmpty())
        line.performTouchInput { click(words.getBoundingBox(start + 1).center) }
        assertEquals(listOf(word), taps)
    }

    @Test
    @Config(sdk = [26, 34, 36])
    fun aPlainKoreanLineBreaksAtTheSameSpaceAsOneWithReadings() {
        val text = "사랑해 너를 정말로"
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold).writing(text)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.width(220.dp)) { SongLineText(text, card) }
            }
        }
        val node = compose.onNodeWithText(text).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(layouts))
        assertEquals(text.indexOf("정말로"), layouts.single().getLineStart(1))
    }

    @Test
    fun aKoreanCardBreaksOnlyBetweenWordsAndKeepsEachWordsReadingOverIt() {
        // A Korean card as PracticeScreen lays it out, in 220 px: Android 16 breaks it at a space, not inside 정말로.
        val text = "사랑해 너를 정말로"
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold).writing(text)
        val cardOver = readingStyle(card, CardSide().readingScale)
        val parts = Readings.rubyOf(text, "saranghae neoreul jeongmallo")
        val words = measurer.measure(rubyText(parts, measurer.spacing(card, cardOver, Density(1f))), card, constraints = Constraints(maxWidth = 220))
        val rows = (0 until words.lineCount).map { text.substring(words.getLineStart(it), words.getLineEnd(it)) }
        assertEquals(listOf("사랑해 너를 ", "정말로"), rows)
        // "jeongmallo" over the row that holds all of 정말로.
        assertEquals(listOf("saranghae neoreul" to 0, "jeongmallo" to 1), readingPlaces(parts, words, cardOver, measurer).map { it.reading to it.row })
    }

    @Test
    fun aPieceReadInLatinLettersAfterAnotherGivesEachOfItsRowsItsShare() {
        // 하나, then 가나다라마바 read "ga na da ra ma ba", two syllables a row: 하나 on the first row, the piece on the next three.
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp)
        val cardOver = readingStyle(card, CardSide().readingScale)
        val parts = listOf(Ruby("하나 "), Ruby("가나다라마바", "ga na da ra ma ba"))
        val text = rubyText(parts, measurer.spacing(card, cardOver, Density(1f)))
        val words = (60..200).asSequence().map { measurer.measure(text, card, constraints = Constraints(maxWidth = it)) }
            .first { laid -> (0..3).map(laid::getLineEnd) == listOf(3, 5, 7, 9) }
        // A third of the piece on each row: a third of the reading's letters, to the nearest word end, the rest after it on the next.
        assertEquals(listOf("ga na" to 1, "da ra" to 2, "ma ba" to 3), readingPlaces(parts, words, cardOver, measurer).map { it.reading to it.row })
    }

    @Test
    fun aKoreanCardsReadingBrokenOverTwoRowsBreaksBetweenItsWords() {
        // As PracticeScreen makes a Korean card's parts: the whole line one piece, read in Latin letters, on two rows in 220 px.
        val card = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
        val cardOver = readingStyle(card, CardSide().readingScale)
        val parts = Readings.rubyOf("사랑해 너를 정말로", "saranghae neoreul jeongmallo")
        assertEquals(1, parts.size)
        val words = measurer.measure(rubyText(parts, measurer.spacing(card, cardOver, Density(1f))), card, constraints = Constraints(maxWidth = 220))
        assertEquals(2, words.lineCount)
        val places = readingPlaces(parts, words, cardOver, measurer)
        // 사랑해 너를 정 on the first row, 말로 on the second: "jeongmallo" goes over the row with more of 정말로.
        assertEquals(8, words.getLineEnd(0))
        assertEquals(listOf("saranghae neoreul" to 0, "jeongmallo" to 1), places.map { it.reading to it.row })
    }

    /** How many times the composer has recomposed and applied what changed, in all the running Recomposers. */
    private fun compositions() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }

    @Test
    fun aLineLaidOutAgainIsntComposedAgainAndStillTellsWhereItsReadingsAre() {
        // 夜空 read よぞら after four 一: on the first row in 400 px, on the second in 180. The width is read only as it's laid out.
        val parts = listOf(Ruby("一一一一"), Ruby("夜空", "よぞら"))
        var wide by mutableIntStateOf(400)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.layout { measurable, _ -> measurable.measure(Constraints.fixedWidth(wide)).let { layout(it.width, it.height) { it.place(0, 0) } } }) {
                    RubyLine(parts, TextStyle(fontSize = 40.sp, lineHeight = 48.sp))
                }
            }
        }
        fun rows() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(ReadingsDrawn)).fetchSemanticsNodes().single().config[ReadingsDrawn].map { it.row }
        assertEquals(listOf(0), rows())
        val before = compositions()
        assertTrue("no Recomposer counted", Recomposer.runningRecomposers.value.isNotEmpty())
        wide = 180
        compose.waitForIdle()
        assertEquals(listOf(1), rows())
        assertEquals("compositions as the line was laid out again", before, compositions())
    }

    @Test
    fun anUnspacedPieceUsesItsLaidOutBoundsWithoutRoundingUp() {
        val fractional = TextStyle(fontSize = 19.3.sp, lineHeight = 26.sp)
        val overFractional = readingStyle(fractional, READING_SCALE)
        val parts = listOf(Ruby("AVAV", "a"), Ruby("x"))
        val words = measurer.measure(
            rubyText(parts, measurer.spacing(fractional, overFractional, Density(1f))),
            fractional,
            constraints = Constraints(maxWidth = 400)
        )
        val laidWidth = words.getBoundingBox(3).right - words.getBoundingBox(0).left
        val measuredWidth = measurer.measure("AVAV", fractional).size.width.toFloat()
        assertTrue("Expected measured width ($measuredWidth) > laid width ($laidWidth)", measuredWidth > laidWidth)
        assertEquals(words.getBoundingBox(3).right, readingPlaces(parts, words, overFractional, measurer).single().right, 0f)
    }
}

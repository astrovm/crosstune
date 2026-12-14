package com.astrovm.crosstune

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Readings as drawn, in pixels: over the middle of their own letters, clear of each other, at the bottom of their band. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingsDrawnTest {

    @get:Rule
    val compose = createComposeRule()

    private val big = TextStyle(fontSize = 40.sp, lineHeight = 48.sp)

    /** 承 between two 一, single strokes, so each letter's ink stands apart; 承 read うけたまわ, wider than it. */
    private val between = listOf(Ruby("一"), Ruby("承", "うけたまわ"), Ruby("一"))

    private fun shot(width: Int, direction: LayoutDirection = LayoutDirection.Ltr, content: @Composable () -> Unit): Bitmap {
        compose.setContent {
            // The words black, their readings red, chords blue, to tell them apart where they touch.
            MaterialTheme(colorScheme = lightColorScheme(onSurface = Color.Black, onSurfaceVariant = Color.Red, primary = Color.Blue)) {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalLayoutDirection provides direction) { Box(Modifier.width(width.dp)) { content() } }
            }
        }
        return shot()
    }

    private fun shot(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

    private enum class Ink { WORDS, READINGS, CHORDS }

    /** Whether [kind] is drawn at [x], [y]: the words grey to black, the readings red. */
    private fun Bitmap.inked(x: Int, y: Int, kind: Ink): Boolean {
        val pixel = getPixel(x, y)
        if (pixel == getPixel(width - 1, 0)) return false
        val red = android.graphics.Color.red(pixel)
        val green = android.graphics.Color.green(pixel)
        val blue = android.graphics.Color.blue(pixel)
        return when (kind) {
            Ink.CHORDS -> blue - green > 40 && blue - red > 40
            Ink.READINGS -> red - green > 40 && red - blue > 40
            Ink.WORDS -> abs(red - green) < 40 && abs(blue - green) < 40 && green < 160
        }
    }

    /** The bands of rows with [kind] drawn, top to bottom, those up to [gap] px apart taken as one. */
    private fun Bitmap.bands(kind: Ink, gap: Int = 1): List<IntRange> {
        val rows = (0 until height).filter { y -> (0 until width).any { x -> inked(x, y, kind) } }
        return rows.fold(mutableListOf()) { bands, y ->
            if (bands.isNotEmpty() && y - bands.last().last <= gap) bands[bands.lastIndex] = bands.last().first..y else bands.add(y..y)
            bands
        }
    }

    /** The runs of columns with [kind] drawn in [rows], those up to [gap] px apart taken as one. */
    private fun Bitmap.runs(rows: IntRange, kind: Ink, gap: Int = 6): List<IntRange> {
        val columns = (0 until width).filter { x -> rows.any { y -> inked(x, y, kind) } }
        return columns.fold(mutableListOf()) { runs, x ->
            if (runs.isNotEmpty() && x - runs.last().last <= gap) runs[runs.lastIndex] = runs.last().first..x else runs.add(x..x)
            runs
        }
    }

    /** Every reading drawn: the runs of red, a reading's letters taken together. */
    private fun Bitmap.readings(gap: Int = 30): List<IntRange> = runs(0 until height, Ink.READINGS, gap)

    private fun IntRange.middle() = (first + last + 1) / 2f

    /** The reading's ink, in the band over the words, centred over 承's, the middle of the words' three runs of ink. */
    private fun assertReadingOverItsKanji(image: Bitmap) {
        val words = image.runs(image.bands(Ink.WORDS).last(), Ink.WORDS)
        assertEquals("the words' ink: $words", 3, words.size)
        val reading = image.readings().single()
        assertTrue("the reading's ink $reading is centred ${reading.middle()}, 承's ${words[1]} ${words[1].middle()}", abs(reading.middle() - words[1].middle()) <= 2f)
    }

    @Test
    fun aReadingIsDrawnOverTheMiddleOfItsLetters() {
        assertReadingOverItsKanji(shot(400) { RubyLine(between, big) })
    }

    @Test
    @Config(sdk = [34])
    fun aReadingIsDrawnOverTheMiddleOfItsLettersOnAndroid14() {
        // Android 14 and before space a row's first and last letters too.
        assertReadingOverItsKanji(shot(400) { RubyLine(between, big) })
    }

    @Test
    @Config(sdk = [26, 34, 36])
    fun aKoreanChordOverTheNextWordMovesWithItToTheStartOfTheSecondRow() {
        val text = "사랑해 너를 정말로"
        val style = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold).writing(text)
        val chords = LineChords(over = listOf(Chord(text.indexOf("정말로"), "G")))
        val image = shot(220) {
            Column { ChordedLine(LyricLine(0, text), null, chords, null, style, null, READING_SCALE) }
        }
        val words = image.bands(Ink.WORDS, gap = 6)
        assertEquals("Rows of words $words", 2, words.size)
        val chord = image.bands(Ink.CHORDS, gap = 6).single()
        assertTrue("Chord $chord above the second row $words", chord.first > words.first().last && chord.last < words.last().first)
        val left = image.runs(chord, Ink.CHORDS).first().first
        val letter = image.runs(words.last(), Ink.WORDS).first().first
        assertTrue("Chord at $left over the word at $letter", abs(left - letter) < 6)
    }

    @Test
    fun aChordedLinesReadingIsDrawnOverTheMiddleOfItsLetters() {
        val image = shot(400) {
            Column { ChordedLine(LyricLine(0, "一承一"), null, LineChords(over = listOf(Chord(0, "G"))), null, big, between, READING_SCALE) }
        }
        assertReadingOverItsKanji(image)
    }

    @Test
    fun aReadingCorrectedToOneNoWiderIsDrawn() {
        // 都会 read とかい by the dictionary, then corrected to まち: neither is wider than 都会, so the words aren't laid out again.
        var parts by mutableStateOf(listOf(Ruby("都会", "とかい")))
        shot(400) { RubyLine(parts, big) }
        val before = shot().readings().single()
        parts = listOf(Ruby("都会", "まち"))
        compose.waitForIdle()
        val after = shot().readings().single()
        // Its ink, two kana where there were three.
        assertTrue("drawn ${after.count()} px wide; とかい was ${before.count()}", after.count() < before.count() * 3 / 4)
        assertTrue(after.count() > before.count() / 2)
    }

    @Test
    fun readingsMoveWithTheWordsInTheFrameTheyMove() {
        var wide by mutableIntStateOf(400)
        // 夜空 read よぞら, narrower than it: nothing spaced out, so its reading is centred over it wherever on a row it is.
        val parts = listOf(Ruby("一一一一"), Ruby("夜空", "よぞら"))
        shot(400) { Box(Modifier.width(wide.dp)) { RubyLine(parts, big) } }
        compose.mainClock.autoAdvance = false
        // Too narrow for the row: 夜空 goes down to the next one.
        wide = 180
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        val image = shot()
        val words = image.runs(image.bands(Ink.WORDS).last(), Ink.WORDS)
        assertEquals("readings drawn in the frame the words moved", 1, image.readings().size)
        val reading = image.readings().single()
        assertTrue("the reading's ink $reading is centred ${reading.middle()}, 夜空's ${words.first()} ${words.first().middle()}", abs(reading.middle() - words.first().middle()) <= 3f)
    }

    @Test
    fun aRowBrokenInsideAPieceKeepsEachReadingOverItsOwnLetters() {
        // 東京都庁舎 is wider than the line: a row breaks inside it, and its reading with it, over what of it is on each row.
        val parts = listOf(Ruby("夜", "よる"), Ruby("に"), Ruby("東京都庁舎", "とうきょうとちょうしゃ"))
        val style = TextStyle(fontSize = 20.sp, lineHeight = 24.sp)
        val image = shot(100) { RubyLine(parts, style) }
        val rows = image.bands(Ink.WORDS)
        // Where 夜 and に are, as the line lays them out: the first row's readings are over 夜, and over what of 東京都庁舎 is on it, none over に.
        val measurer = testTextMeasurer()
        val words = measurer.measure(rubyText(parts, measurer.spacing(style, readingStyle(style, READING_SCALE), Density(1f))), style, constraints = Constraints(maxWidth = 100))
        val ni = words.getBoundingBox(1).let { it.left.toInt() until it.right.toInt() }
        val readings = image.runs(image.bands(Ink.READINGS).first(), Ink.READINGS, gap = 3)
        assertTrue("readings $readings, に at $ni", readings.none { it.first <= ni.last && it.last >= ni.first })
        // よる keeps its size: its ink as wide as よる's in its own style, over 夜.
        val yoru = image.runs(0 until image.height, Ink.READINGS, gap = 3).first().let { it.first..image.runs(image.bands(Ink.READINGS).first(), Ink.READINGS, gap = 3).last { run -> run.last < ni.first }.last }
        val alone = measurer.measure("よる", readingStyle(style, READING_SCALE)).size.width
        assertTrue("よる drawn $yoru, ${yoru.count()} px, $alone px wide in its style", yoru.count() >= alone - 4)
        // The second row has a reading over its letters too.
        assertEquals(2, rows.size)
        assertEquals(2, image.bands(Ink.READINGS).size)
    }

    @Test
    fun aReadingMadeSmallerSitsAtTheBottomOfItsBandByItsLetters() {
        // 承 alone in a line narrower than its reading: the reading is made smaller, and sits just over 承, not at the band's top.
        val style = TextStyle(fontSize = 40.sp, lineHeight = 48.sp)
        var wide by mutableIntStateOf(400)
        val full = shot(400) { Box(Modifier.width(wide.dp)) { RubyLine(listOf(Ruby("承", "うけたまわ")), style) } }.bands(Ink.READINGS)
        wide = 50
        compose.waitForIdle()
        val small = shot().bands(Ink.READINGS)
        assertTrue("made smaller: ${small.first()}, as big ${full.first()}", small.first().count() < full.first().count())
        assertTrue("its ink ends ${small.first().last}, a full one's ${full.first().last}", abs(small.first().last - full.first().last) <= 2)
    }

    /** 心太 read ところてん between two 一: a little wider than 心太 at the size readings start at, twice as wide at the biggest. */
    private val jelly = listOf(Ruby("一"), Ruby("心太", "ところてん"), Ruby("一"))

    /** The reading's ink is between the ink of the 一 at each side, over neither: its piece is spaced out as wide as it. */
    private fun assertReadingBetweenTheOnes(image: Bitmap) {
        val words = image.runs(image.bands(Ink.WORDS).last(), Ink.WORDS)
        val reading = image.readings().single()
        assertTrue("the reading's ink $reading, the words' $words", reading.first > words.first().last && reading.last < words.last().first)
    }

    @Test
    fun aPieceIsSpacedOutAgainAsItsReadingIsMadeBigger() {
        var scale by mutableFloatStateOf(READING_SCALE)
        shot(400) { RubyLine(jelly, big, scale) }
        scale = MAX_READING_SCALE
        compose.waitForIdle()
        assertReadingBetweenTheOnes(shot())
    }

    @Test
    fun aChordedLinesPieceIsSpacedOutAgainAsItsReadingIsMadeBigger() {
        var scale by mutableFloatStateOf(READING_SCALE)
        shot(400) { Column { ChordedLine(LyricLine(0, "一心太一"), null, LineChords(over = listOf(Chord(0, "G"))), null, big, jelly, scale) } }
        scale = MAX_READING_SCALE
        compose.waitForIdle()
        assertReadingBetweenTheOnes(shot())
    }

    /** 承 read しょう between two 一, then corrected to うけたまわ, far wider. */
    private val read = listOf(Ruby("一"), Ruby("承", "しょう"), Ruby("一"))
    private val corrected = listOf(Ruby("一"), Ruby("承", "うけたまわ"), Ruby("一"))

    @Test
    fun aPieceIsSpacedOutAgainAsItsReadingIsCorrectedToAWiderOne() {
        var parts by mutableStateOf(read)
        shot(400) { RubyLine(parts, big) }
        parts = corrected
        compose.waitForIdle()
        assertReadingBetweenTheOnes(shot())
    }

    @Test
    fun aChordedLinesPieceIsSpacedOutAgainAsItsReadingIsCorrectedToAWiderOne() {
        var parts by mutableStateOf(read)
        shot(400) { Column { ChordedLine(LyricLine(0, "一承一"), null, LineChords(over = listOf(Chord(0, "G"))), null, big, parts, READING_SCALE) } }
        parts = corrected
        compose.waitForIdle()
        assertReadingBetweenTheOnes(shot())
    }

    @Test
    fun aChordedLinesReadingMadeSmallerSitsAtTheBottomOfItsBandByItsLetters() {
        var wide by mutableIntStateOf(400)
        val parts = listOf(Ruby("承", "うけたまわ"))
        val full = shot(400) {
            Box(Modifier.width(wide.dp)) { Column { ChordedLine(LyricLine(0, "承"), null, LineChords(over = listOf(Chord(0, "G"))), null, big, parts, READING_SCALE) } }
        }.bands(Ink.READINGS)
        wide = 50
        compose.waitForIdle()
        val small = shot().bands(Ink.READINGS)
        assertTrue("made smaller: ${small.first()}, as big ${full.first()}", small.first().count() < full.first().count())
        assertTrue("its ink ends ${small.first().last}, a full one's ${full.first().last}", abs(small.first().last - full.first().last) <= 2)
    }

    /**
     * A practice card's words, as `SideWords` draws them, at 36 sp: rows twice as tall as the letters, so the dots under one row of
     * Arabic stay clear of the next row's reading.
     */
    private val card = TextStyle(fontSize = 36.sp, lineHeight = 72.sp, fontWeight = FontWeight.Bold)

    /**
     * A card of [text] with its [reading] on, as `PracticeScreen` makes its parts: a Hebrew or Arabic line is one piece, read in Latin
     * letters, laid out right to left. Drawn [width] px wide in an app laid out in [direction].
     */
    private fun cardShot(text: String, reading: String, width: Int, direction: LayoutDirection = LayoutDirection.Ltr): Bitmap {
        val parts = Readings.rubyOf(text, reading)
        assertEquals(listOf(Ruby(text, reading)), parts)
        return shot(width, direction) { RubyLine(parts, card, CardSide().readingScale) }
    }

    /** The readings drawn on the card, as `RubyLine` tells tests, row by row. */
    private fun drawnOnTheCard(): List<String> =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(ReadingsDrawn)).fetchSemanticsNodes().single().config[ReadingsDrawn].map { it.label.layoutInput.text.text }

    /**
     * On each of [rows] rows, the reading's ink is centred over the words' ink of the row under it, 3 px either way, and is inside the
     * line. The words of a row are what's drawn between its reading and the next row's.
     */
    private fun assertEachRowsReadingOverItsWords(image: Bitmap, rows: Int) {
        val readings = image.bands(Ink.READINGS, gap = 6)
        assertEquals("the bands of readings: $readings", rows, readings.size)
        readings.forEachIndexed { row, band ->
            val reading = image.runs(band, Ink.READINGS, gap = 30).single()
            val under = band.last + 1 until (readings.getOrNull(row + 1)?.first ?: image.height)
            val words = image.runs(under, Ink.WORDS, gap = 30).let { it.first().first..it.last().last }
            assertTrue("row $row: the reading's ink $reading is centred ${reading.middle()}, the words' $words ${words.middle()}", abs(reading.middle() - words.middle()) <= 3f)
            assertTrue("row $row: the reading's ink $reading, in ${image.width} px", reading.first > 0 && reading.last < image.width - 1)
        }
    }

    @Test
    fun aHebrewCardsReadingIsDrawnOverItsLine() {
        assertEachRowsReadingOverItsWords(cardShot("שלום עולם", "shalom olam", 300), rows = 1)
    }

    @Test
    @Config(sdk = [34])
    fun aHebrewCardsReadingIsDrawnOverItsLineOnAndroid14() {
        assertEachRowsReadingOverItsWords(cardShot("שלום עולם", "shalom olam", 300), rows = 1)
    }

    @Test
    fun anArabicCardsReadingIsDrawnOverItsLine() {
        assertEachRowsReadingOverItsWords(cardShot("حبيبي يا نور العين", "habibi ya nour el ain", 300), rows = 1)
    }

    @Test
    @Config(sdk = [34])
    fun anArabicCardsReadingIsDrawnOverItsLineOnAndroid14() {
        assertEachRowsReadingOverItsWords(cardShot("حبيبي يا نور العين", "habibi ya nour el ain", 300), rows = 1)
    }

    /** A Hebrew card on two rows: its reading broken between its words, each part over the row it reads. */
    private fun hebrewOnTwoRows(direction: LayoutDirection = LayoutDirection.Ltr) {
        assertEachRowsReadingOverItsWords(cardShot("אני אוהב אותך מאוד", "ani ohev otach meod", 260, direction), rows = 2)
        assertEquals(listOf("ani ohev otach", "meod"), drawnOnTheCard())
    }

    /** An Arabic card on two rows, as [hebrewOnTwoRows]. Android doesn't space Arabic's joined letters out, so its piece is never widened. */
    private fun arabicOnTwoRows(direction: LayoutDirection = LayoutDirection.Ltr) {
        assertEachRowsReadingOverItsWords(cardShot("حبيبي يا نور العين", "habibi ya nour el ain", 240, direction), rows = 2)
        assertEquals("habibi ya nour el ain", drawnOnTheCard().joinToString(" "))
    }

    @Test
    fun aHebrewCardsReadingBrokenOverTwoRowsIsOverEachRow() = hebrewOnTwoRows()

    @Test
    @Config(sdk = [34])
    fun aHebrewCardsReadingBrokenOverTwoRowsIsOverEachRowOnAndroid14() = hebrewOnTwoRows()

    @Test
    fun anArabicCardsReadingBrokenOverTwoRowsIsOverEachRow() = arabicOnTwoRows()

    @Test
    @Config(sdk = [34])
    fun anArabicCardsReadingBrokenOverTwoRowsIsOverEachRowOnAndroid14() = arabicOnTwoRows()

    @Test
    fun aHebrewCardStartingWithAWordInLatinLettersHasItsReadingOverItsLine() {
        // "Baby" is laid out left to right, at the line's left, and the Hebrew after it right to left: the row's last letter is in its middle.
        assertEachRowsReadingOverItsWords(cardShot("Baby אני אוהב", "baby ani ohev", 300), rows = 1)
    }

    @Test
    fun inAnAppLaidOutRightToLeftAHebrewCardsReadingIsDrawnOverItsLine() {
        // The words go to the line's right edge.
        assertEachRowsReadingOverItsWords(cardShot("שלום עולם", "shalom olam", 300, LayoutDirection.Rtl), rows = 1)
    }

    @Test
    fun inAnAppLaidOutRightToLeftAHebrewCardsReadingBrokenOverTwoRowsIsOverEachRow() = hebrewOnTwoRows(LayoutDirection.Rtl)

    @Test
    fun inAnAppLaidOutRightToLeftAnArabicCardsReadingBrokenOverTwoRowsIsOverEachRow() = arabicOnTwoRows(LayoutDirection.Rtl)
}

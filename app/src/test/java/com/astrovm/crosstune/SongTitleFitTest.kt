package com.astrovm.crosstune

import android.app.Application
import android.icu.text.BreakIterator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The song's title at the top of the sheet about it, and the lines under it, in a narrow window at a big font: their lines
 * break only where a line may, between words, and never inside a piece with a reading over it; a word too wide for a line
 * on its own is made smaller rather than broken, its readings with it. Where it fits, it's as big as ever.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SongTitleFitTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private lateinit var measurer: TextMeasurer
    private lateinit var title: TextStyle
    private lateinit var body: TextStyle
    private lateinit var artist: TextStyle

    /** The title as it's laid out in the sheet about a song named [name]. */
    private fun title(name: String): TextLayoutResult = laidOut(UiState(lyricsFor = MusicMetadata(name, "The Walkers")), name)

    /** What the open sheet shows; changed, it's shown again. */
    private val shownNow = mutableStateOf(UiState())

    /** The sheet about the song in [shown], open over its words. */
    private fun openSheet(shown: UiState) {
        shownNow.value = shown.copy(lyrics = "Walking down the river road", lyricLines = listOf(LyricLine(1_000, "Walking down the river road")))
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                title = MaterialTheme.typography.titleLarge
                body = MaterialTheme.typography.bodyMedium
                artist = MaterialTheme.typography.bodyLarge
                LyricsScreen(shownNow.value, ScreenActions())
            }
        }
        composeRule.onNode(hasContentDescription(app.getString(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
    }

    private fun node(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single()
    }

    /** [text] as it's laid out in the sheet about the song in [shown]. */
    private fun laidOut(shown: UiState, text: String): TextLayoutResult {
        openSheet(shown)
        return layoutOf(node(text))
    }

    private fun lines(layout: TextLayoutResult) = (0 until layout.lineCount).map { layout.layoutInput.text.text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }

    /**
     * Whether each line but the last ends where a line may: between words, or between the characters of a language without spaces;
     * but not inside [kept], a piece with a reading over it.
     */
    private fun breaksWhereLinesMay(layout: TextLayoutResult, kept: IntRange = IntRange.EMPTY): Boolean {
        val breaks = BreakIterator.getLineInstance().apply { setText(layout.layoutInput.text.text) }
        return (0 until layout.lineCount - 1).map(layout::getLineEnd).all { breaks.isBoundary(it) && (it <= kept.first || it > kept.last) }
    }

    /** [layout] laid out again at [size] in [style], in the same width. */
    private fun at(layout: TextLayoutResult, style: TextStyle, size: TextUnit = style.fontSize) =
        measurer.measure(layout.layoutInput.text, style.copy(fontSize = size), constraints = layout.layoutInput.constraints)

    /**
     * Whether [layout] is drawn at [size]: its first character as wide as it is laid out at that size. The size the layout says it was
     * given is the one set, not the one it's made.
     */
    private fun drawnAt(layout: TextLayoutResult, size: TextUnit, style: TextStyle = title): Boolean {
        val again = at(layout, style, size)
        return again.getBoundingBox(0) == layout.getBoundingBox(0) && lines(again) == lines(layout)
    }

    /** The text shown whole: none of it cut short or cut off. */
    private fun assertWhole(layout: TextLayoutResult) {
        assertFalse("${lines(layout)} is cut short", (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertFalse("${lines(layout)} is cut off", layout.hasVisualOverflow)
    }

    /**
     * [layout] would break a word or [kept] apart as big as [style] sets it, and as made it doesn't. A step bigger than it's made, it would
     * break one too, or a reading would be wider than a row. With readings over [parts], it's laid out at each size spaced out for them
     * at that size, as the sheet does.
     */
    private fun assertMadeToFit(layout: TextLayoutResult, style: TextStyle, kept: IntRange = IntRange.EMPTY, parts: List<Ruby>? = null) {
        fun at(size: TextUnit) = if (parts == null) at(layout, style, size) else {
            val sized = style.copy(fontSize = size)
            val spaced = rubyText(parts, measurer.spacing(sized, readingStyle(sized, READING_SCALE), composeRule.density))
            measurer.measure(spaced, sized, constraints = layout.layoutInput.constraints)
        }
        val full = at(style.fontSize)
        assertFalse("${lines(full)}, as big as it's set, keeps its words whole: nothing to show", breaksWhereLinesMay(full, kept))
        assertTrue("${lines(layout)} breaks inside a word", breaksWhereLinesMay(layout, kept))
        // And made no smaller than that takes: a step bigger, it breaks a word or a piece, or a reading is wider than a row.
        val step = (layout.layoutInput.style.fontSize.value + FITTING_STEP).sp
        val bigger = at(step)
        val readingsFit = parts == null || measurer.readingsFit(parts.mapNotNull { it.reading }, style, READING_SCALE, layout.layoutInput.constraints.maxWidth)(step)
        assertFalse("${lines(bigger)}, a step bigger, keeps its words whole too, its readings fitting: $readingsFit", breaksWhereLinesMay(bigger, kept) && readingsFit)
        assertWhole(layout)
    }

    /** The readings drawn over [text], as [RubyLine] draws them. */
    private fun readings(text: String) = node(text).fetchSemanticsNode().config[ReadingsDrawn]

    /** The size the words of [text] are drawn at, as their readings are drawn at [READING_SCALE] times it. */
    private fun wordsSize(text: String) = readings(text).first().label.layoutInput.style.fontSize / READING_SCALE

    /**
     * The readings over every row of [text], as drawn: each within the column the name is in, not over what's beside it, like the button to
     * report a problem; and none over another on its row. In a screenshot of the sheet, the band over each row has ink only where its
     * readings are, and some where each is.
     */
    private fun assertReadingsWithin(text: String) {
        val drawn = readings(text)
        val layout = layoutOf(node(text))
        val width = layout.size.width
        assertTrue("no readings drawn over \"$text\"", drawn.isNotEmpty())
        val name = node(text).fetchSemanticsNode()
        val rows = drawn.map { it.row }.toSet()
        val room = (name.size.height - layout.size.height).toFloat() / (rows + 0).size
        val shifts = rowShifts(rows, layout.lineCount, room)
        val left = name.positionInRoot.x
        val sheet = composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val background = sheet.getPixel(left.toInt() - 2, name.positionInRoot.y.toInt())
        for ((row, over) in drawn.groupBy { it.row }) {
            val top = (name.positionInRoot.y + layout.getLineTop(row) + shifts[row] - room).toInt()
            // The column and 12 px each side of it, where a reading spilling out of it would show before what's beside it, like a button.
            val across = maxOf(0, left.toInt() - 12) until minOf(sheet.width, (left + width).toInt() + 12)
            val ink = (top + 1 until top + room.toInt() - 1).flatMap { y -> across.filter { x -> sheet.getPixel(x, y) != background } }.toSet()
            val stray = ink.filter { x -> over.none { x >= left + it.left - 1 && x <= left + it.right + 1 } }
            if (stray.isNotEmpty()) fail("over row $row of ${lines(layout)}, ink at ${stray.min()} to ${stray.max()} px, where no reading is (the column from $left)")
            for (reading in over) assertTrue("\"${reading.label.layoutInput.text}\" not drawn where it says", ink.any { it >= left + reading.left && it <= left + reading.right })
        }
        for (reading in drawn) {
            assertTrue("\"${reading.label.layoutInput.text}\" drawn from ${reading.left} to ${reading.right} px, past the column, 0 to $width px", reading.left >= 0f && reading.right <= width)
        }
        for ((one, next) in drawn.sortedWith(compareBy({ it.row }, { it.left })).zipWithNext().filter { (one, next) -> one.row == next.row }) {
            assertTrue("\"${one.label.layoutInput.text}\" ends at ${one.right} px, over \"${next.label.layoutInput.text}\" from ${next.left} px", one.right <= next.left)
        }
    }

    /** How the title reads, with a reading over [kanji] and then [rest]. */
    private fun read(kanji: String, reading: String, rest: String = "") =
        LineReading(listOfNotNull(Ruby(kanji, reading), rest.takeIf { it.isNotEmpty() }?.let { Ruby(it) }), reading + rest, "Toukyou$rest")

    /** The sheet about a song named [name], read as [reading] with readings on; [name]'s layout. */
    private fun withReadings(name: String, reading: LineReading): TextLayoutResult =
        laidOut(UiState(lyricsFor = MusicMetadata(name, "The Walkers"), learning = Learning(readings = true, names = listOf(reading))), name)

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleBreaksOnlyBetweenWords() {
        val layout = title("Riverbend Lullaby")
        assertMadeToFit(layout, title)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aWordTooWideAtTheSmallestSizeWrapsWhole() {
        val layout = title("Supercalifragilisticexpialidocious")
        assertTrue("${lines(layout)} is made the smallest", drawnAt(layout, 8.sp))
        assertTrue("${lines(layout)} wraps", layout.lineCount > 1)
        assertWhole(layout)
    }

    @Test
    @Config(qualifiers = "ja-w200dp-h800dp", fontScale = 2f)
    fun aTitleWithoutSpacesBreaksBetweenItsCharactersAtItsSize() {
        val layout = title("川の道を歩いていく夜")
        assertTrue("${lines(layout)} wraps", layout.lineCount > 1)
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, title.fontSize))
        assertWhole(layout)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aTitleThatFitsIsAsBigAsEver() {
        val layout = title("River Road")
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, title.fontSize))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun aTitleWithReadingsThatFitsIsAsBigAsEver() {
        val layout = withReadings("東京 Road", read("東京", "とうきょう", " Road"))
        assertEquals(title.fontSize, wordsSize("東京 Road"))
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, title.fontSize))
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleWithReadingsOverItsKanjiBreaksOnlyBetweenWordsItsReadingsMadeSmallerWithIt() {
        val name = "東京 Riverbend"
        val reading = read("東京", "とうきょう", " Riverbend")
        val layout = withReadings(name, reading)
        assertMadeToFit(layout, title, parts = reading.parts)
        // The readings as big beside the words as ever, the words drawn at the size they say, and room over the words for them.
        val size = wordsSize(name)
        assertTrue("$size, smaller than the title's ${title.fontSize}", size < title.fontSize)
        assertTrue("${lines(layout)} is drawn at $size", drawnAt(layout, size))
        val room = node(name).fetchSemanticsNode().size.height - layout.size.height
        assertEquals("px over the title at $size for its readings", composeRule.density.rowHeight(readingStyle(title.copy(fontSize = size), READING_SCALE)), room.toFloat(), 1f)
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aPieceWithAReadingIsntBrokenOverTwoLines() {
        val reading = read("東京都庁", "とうきょうとちょう")
        val layout = withReadings("東京都庁", reading)
        assertMadeToFit(layout, title, kept = 0..3, parts = reading.parts)
        assertReadingsWithin("東京都庁")
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aPieceWithAReadingNarrowerThanItIsntBrokenOverTwoLines() {
        // Its reading is narrower than it, so only keeping the piece whole makes it smaller.
        val reading = read("四字熟語", "よじじゅくご")
        val layout = withReadings("四字熟語", reading)
        assertMadeToFit(layout, title, kept = 0..3, parts = reading.parts)
        assertReadingsWithin("四字熟語")
    }

    @Test
    @Config(qualifiers = "w160dp-h800dp", fontScale = 2f)
    fun aShortPieceWithAReadingIsntBrokenOverTwoLines() {
        val reading = read("東京", "とうきょう")
        val layout = withReadings("東京", reading)
        assertMadeToFit(layout, title, kept = 0..1, parts = reading.parts)
        assertReadingsWithin("東京")
    }

    @Test
    @Config(qualifiers = "w180dp-h800dp", fontScale = 2f)
    fun aReadingWiderThanTheLineMakesTheTitleSmaller() {
        // One kanji, so nothing to break: only its reading, wider than the line at full size, makes the title smaller, the reading with it.
        val name = "承"
        val layout = withReadings(name, read(name, "うけたまわ"))
        val full = measurer.measure("うけたまわ", readingStyle(title, READING_SCALE)).size.width
        assertTrue("the reading at full size is $full px, in a ${layout.size.width} px column", full > layout.size.width)
        val size = wordsSize(name)
        assertTrue("$size, smaller than the title's ${title.fontSize}", size < title.fontSize)
        assertTrue("${lines(layout)} is drawn at $size", drawnAt(layout, size))
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun biggerReadingsMakeTheTitleSmallerAsTheyChange() {
        val name = "志"
        val layout = withReadings(name, read(name, "こころざし"))
        assertTrue("${lines(layout)} is drawn as big as it's set", drawnAt(layout, title.fontSize))
        val big = measurer.measure("こころざし", readingStyle(title, MAX_READING_SCALE)).size.width
        assertTrue("the readings made as big as they go are $big px, in a ${layout.size.width} px column", big > layout.size.width)
        shownNow.value = shownNow.value.copy(learning = shownNow.value.learning.copy(readingScale = MAX_READING_SCALE))
        composeRule.waitForIdle()
        // The title is made smaller for them, and they're drawn as big beside it as they're set, as they fit.
        val size = readings(name).single().label.layoutInput.style.fontSize / MAX_READING_SCALE
        assertTrue("$size, smaller than the title's ${title.fontSize}", size < title.fontSize)
        assertTrue("${lines(layoutOf(node(name)))} is drawn at $size", drawnAt(layoutOf(node(name)), size))
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w160dp-h800dp", fontScale = 2f)
    fun atTheSmallestAReadingStillDrawsWithinTheColumn() {
        // Too long for the column even at the smallest the words get: its reading is made smaller still.
        val name = "東京都庁舎"
        val layout = withReadings(name, read(name, "とうきょうとちょうしゃ"))
        assertTrue("${lines(layout)} is made the smallest", drawnAt(layout, 8.sp))
        // Broken with the piece, its reading is over each row of it, no smaller than over words at 8 sp.
        assertEquals("とうきょうとちょうしゃ", readings(name).joinToString("") { it.label.layoutInput.text.text })
        assertTrue(readings(name).map { it.row }.toSet().size > 1)
        readings(name).forEach { assertTrue("${it.label.layoutInput.text}, ${it.label.layoutInput.style.fontSize}", it.label.layoutInput.style.fontSize >= readingFloor(title, READING_SCALE)) }
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aPieceSpacedForItsReadingIsKeptWholeBesideWhatCantStartARow() {
        // No row starts with っ, so 東京っ goes together. At font 2.0, 東京 spaced for its reading as measured is wider than counting letters
        // says: sized as if counted, the title fits 東京っ on a row it doesn't fit as drawn, and the row breaks inside 東京.
        val name = "東京っ子"
        val reading = LineReading(listOf(Ruby("東京", "とうきょう"), Ruby("っ"), Ruby("子", "こ")), "とうきょうっこ", "Toukyoukko")
        val layout = withReadings(name, reading)
        assertMadeToFit(layout, title, kept = 0..1, parts = reading.parts)
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w160dp-h800dp", fontScale = 2f)
    fun aPieceStillBrokenAtTheSmallestHasItsReadingWithinTheColumn() {
        val name = "東京都庁"
        withReadings(name, read(name, "とうきょうとちょう"))
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp", fontScale = 2f)
    fun readingsSideBySideDontRunIntoEachOther() {
        val name = "東京都庁"
        val reading = LineReading(listOf(Ruby("東京", "とうきょう"), Ruby("都庁", "とちょう")), "とうきょうとちょう", "Toukyou Tochou")
        withReadings(name, reading)
        assertEquals(listOf(0, 0), readings(name).map { it.row })
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp", fontScale = 2f)
    fun aPieceInTheMiddleOfARowIsAsWideAsItsReadingAsDrawn() {
        // At font 2.0 Android grows the readings' small type more than the words', so counting letters leaves the piece too narrow.
        val name = "の東京の"
        val layout = withReadings(name, LineReading(listOf(Ruby("の"), Ruby("東京", "とうきょう"), Ruby("の")), "のとうきょうの", "no Toukyou no"))
        assertEquals(1, layout.lineCount)
        val piece = layout.getLineRight(0) - layout.getLineLeft(0) - 2 * layout.getBoundingBox(0).width
        val reading = readings(name).single().label
        assertEquals(22.sp * READING_SCALE, reading.layoutInput.style.fontSize)
        assertEquals(reading.size.width.toFloat(), piece, 1.5f)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun anArtistWithReadingsKeepsAPieceOnOneRow() {
        val reading = read("四字熟語", "よじじゅくご")
        val shown = UiState(lyricsFor = MusicMetadata("Road", "四字熟語"), learning = Learning(readings = true, names = listOf(read("道", "みち"), reading)))
        openSheet(shown)
        val layout = layoutOf(node("四字熟語"))
        assertMadeToFit(layout, artist, kept = 0..3, parts = reading.parts)
        assertReadingsWithin("四字熟語")
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleInLatinLettersBreaksOnlyBetweenWords() {
        val shown = UiState(lyricsFor = MusicMetadata("東京 Riverbend", "The Walkers"), learning = Learning(romanized = true, names = listOf(read("東京", "とうきょう", " Riverbend"))))
        assertMadeToFit(laidOut(shown, "Toukyou Riverbend"), body)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun whatATitleMeansBreaksOnlyBetweenWords() {
        val shown = UiState(lyricsFor = MusicMetadata("Río", "The Walkers"), learning = Learning(translation = true, titleMeaning = "Die Uferstraße"))
        assertMadeToFit(laidOut(shown, "Die Uferstraße"), body)
    }
}

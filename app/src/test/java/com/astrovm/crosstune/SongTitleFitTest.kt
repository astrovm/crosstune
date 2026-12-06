package com.astrovm.crosstune

import android.app.Application
import android.icu.text.BreakIterator
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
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

    /** The sheet about the song in [shown], open over its words. */
    private fun openSheet(shown: UiState) {
        val state = shown.copy(lyrics = "Walking down the river road", lyricLines = listOf(LyricLine(1_000, "Walking down the river road")))
        composeRule.setContent {
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                title = MaterialTheme.typography.titleLarge
                body = MaterialTheme.typography.bodyMedium
                artist = MaterialTheme.typography.bodyLarge
                LyricsScreen(state, ScreenActions())
            }
        }
        composeRule.onNode(hasContentDescription(app.getString(R.string.lyrics_about_song))).performClick()
        composeRule.waitForIdle()
    }

    private fun node(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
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

    /** The size [layout] is drawn at in [style], of those the sheet tries, half an sp apart. */
    private fun drawnSize(layout: TextLayoutResult, style: TextStyle): TextUnit =
        generateSequence(style.fontSize.value) { it - 0.5f }.takeWhile { it >= 8f }.map { it.sp }.first { drawnAt(layout, it, style) }

    /** The text shown whole: none of it cut short or cut off. */
    private fun assertWhole(layout: TextLayoutResult) {
        assertFalse("${lines(layout)} is cut short", (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertFalse("${lines(layout)} is cut off", layout.hasVisualOverflow)
    }

    /** [layout] would break a word or [kept] apart as big as [style] sets it, and as made it doesn't. */
    private fun assertMadeToFit(layout: TextLayoutResult, style: TextStyle, kept: IntRange = IntRange.EMPTY) {
        val full = at(layout, style)
        assertFalse("${lines(full)}, as big as it's set, keeps its words whole: nothing to show", breaksWhereLinesMay(full, kept))
        assertTrue("${lines(layout)} breaks inside a word", breaksWhereLinesMay(layout, kept))
        assertWhole(layout)
    }

    /**
     * The readings over the first row of [text], as drawn: none of their ink is to the left or right of the column the name is in, where it
     * would run over what's beside it, like the button to report a problem.
     */
    private fun assertReadingsWithin(text: String) {
        val drawn = node(text).fetchSemanticsNode()
        val layout = layoutOf(node(text))
        val left = drawn.positionInRoot.x.toInt()
        val right = left + drawn.size.width
        val top = drawn.positionInRoot.y.toInt()
        // Over the words, the room the readings are drawn in.
        val room = drawn.size.height - layout.size.height
        val sheet = composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val background = sheet.getPixel(left - 2, top)
        val ink = (top until top + room).flatMap { y -> (0 until sheet.width).filter { x -> sheet.getPixel(x, y) != background } }
        assertTrue("no readings drawn over ${lines(layout)}", ink.isNotEmpty())
        assertTrue("readings over ${lines(layout)} drawn from ${ink.min()} to ${ink.max()} px, past the column from $left to $right px", ink.min() >= left && ink.max() < right)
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
        assertTrue("${lines(layout)} is as big as it's set", drawnAt(layout, title.fontSize))
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aTitleWithReadingsOverItsKanjiBreaksOnlyBetweenWordsItsReadingsMadeSmallerWithIt() {
        val name = "東京 Riverbend"
        val reading = read("東京", "とうきょう", " Riverbend")
        val layout = withReadings(name, reading)
        // Drawn with its readings over it.
        val drawn = composeRule.onNode(SemanticsMatcher.expectValue(ReadingsShown, listOf("とうきょう")) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
        assertMadeToFit(layout, title)
        // The room over the words for their readings, which are as big beside the words as ever.
        val size = drawnSize(layout, title)
        val room = drawn.fetchSemanticsNode().size.height - layout.size.height
        val over = with(composeRule.density) { (size * READING_SCALE).toPx() } * (READING_SCALE + READING_GAP) / READING_SCALE
        assertTrue("$size, smaller than the title's ${title.fontSize}", size < title.fontSize)
        assertEquals("px over the title at $size for its readings", over, room.toFloat(), 1f)
        assertReadingsWithin(name)
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun aPieceWithAReadingIsntBrokenOverTwoLines() {
        val layout = withReadings("東京都庁", read("東京都庁", "とうきょうとちょう"))
        assertMadeToFit(layout, title, kept = 0..3)
        assertReadingsWithin("東京都庁")
    }

    @Test
    @Config(qualifiers = "w160dp-h800dp", fontScale = 2f)
    fun aShortPieceWithAReadingIsntBrokenOverTwoLines() {
        val layout = withReadings("東京", read("東京", "とうきょう"))
        assertMadeToFit(layout, title, kept = 0..1)
        assertReadingsWithin("東京")
    }

    @Test
    @Config(qualifiers = "w200dp-h800dp", fontScale = 2f)
    fun anArtistWithReadingsBreaksOnlyBetweenWords() {
        val reading = read("大阪", "おおさか", " Riverbend")
        val shown = UiState(lyricsFor = MusicMetadata("Road", "大阪 Riverbend"), learning = Learning(readings = true, names = listOf(read("道", "みち"), reading)))
        openSheet(shown)
        val layout = layoutOf(node("大阪 Riverbend"))
        composeRule.onNode(SemanticsMatcher.expectValue(ReadingsShown, listOf("おおさか")) and hasAnyAncestor(isDialog()), useUnmergedTree = true).assertExists()
        assertMadeToFit(layout, artist)
        assertReadingsWithin("大阪 Riverbend")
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

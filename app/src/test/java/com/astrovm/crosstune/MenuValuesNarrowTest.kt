package com.astrovm.crosstune

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import android.view.KeyEvent
import android.view.View
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The value at the end of a menu row in a window as narrow as a split screen gives, at the largest font: where a word of it
 * wouldn't fit its room in the usual size it is drawn in the largest that does, down to the size it has at the usual font, its
 * lines as close as that size has them; where it fits, nothing changes. MenuValuesFitTest holds every language to the same.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w200dp-h2400dp-xxhdpi", fontScale = 2f)
class MenuValuesNarrowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun menu(into: String?): MenuValues = MenuValues(composeRule).also {
        it.show()
        it.into(into, true)
    }

    /** The size [name] is drawn in, which is the largest that fits its words in the room it has beside its [flag]. */
    private fun assertLargestFit(into: String, name: String, flag: String) {
        val menu = menu(into)
        val drawn = menu.layoutOf(name)
        val size = drawn.layoutInput.style.fontSize
        assertTrue("$name is as big as the usual $size", size < menu.body.fontSize)
        val room = menu.roomOf(name, flag)
        assertTrue("$name's widest word is ${menu.widest(name, drawn.layoutInput.style)} px of the $room it has", menu.widest(name, drawn.layoutInput.style) <= room)
        // A step bigger, a word of it wouldn't.
        val bigger = drawn.layoutInput.style.copy(fontSize = (size.value + 0.25f).sp)
        assertTrue("$name's widest word is ${menu.widest(name, bigger)} px in $room a step bigger than $size, and still fits", menu.widest(name, bigger) > room)
        assertEquals("$name's lines are not as close as $size has them", menu.body.lineHeight.value * size.value / menu.body.fontSize.value, drawn.layoutInput.style.lineHeight.value, 0.01f)
        // Its words fit whole at that size, so Android is not asked to hyphenate any of them.
        assertEquals("$name may be hyphenated at $size", Hyphens.None, drawn.layoutInput.style.hyphens)
        assertEquals("$name is on ${drawn.lineCount} lines", listOf("English", "(United", "Kingdom)"), (0 until drawn.lineCount).map { name.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) })
    }

    @Test
    fun aLanguageWithNoHyphenAndLongWordsIsDrawnInTheLargestSizeThatFitsItsWords() {
        assertLargestFit("en-GB", "English (United Kingdom)", checkNotNull(AppLanguage.flag("en-GB")))
    }

    @Test
    fun aWordWithAHyphenBreaksAtItAndKeepsAlmostTheUsualSize() {
        val menu = menu(null)
        val drawn = menu.layoutOf("App-Sprache")
        assertEquals(listOf("App-", "Sprache"), (0 until drawn.lineCount).map { "App-Sprache".substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) })
        // Its own hyphen is where Android breaks it, and only with hyphenation on.
        assertEquals(Hyphens.Auto, drawn.layoutInput.style.hyphens)
        // "Sprache" beside the globe asks for a shade less than the usual size, not for the half of it a whole word on a line would.
        val size = drawn.layoutInput.style.fontSize
        assertTrue("$size is not a shade less than the usual ${menu.body.fontSize}", size < menu.body.fontSize && size.value >= menu.body.fontSize.value - 1f)
        assertEquals(menu.body.lineHeight.value * size.value / menu.body.fontSize.value, drawn.layoutInput.style.lineHeight.value, 0.01f)
    }

    @Test
    @Config(qualifiers = "ja-w240dp-h2400dp-xxhdpi", fontScale = 2f)
    fun aValueWithNoSpacesEndsItsLinesBetweenItsPhrasesInTheUsualSizeAndIsNotMadeSmallerForItsWholeWidth() {
        val menu = menu(null)
        val name = "アプリの言語"
        val drawn = menu.layoutOf(name)
        assertEquals(listOf("アプリの", "言語"), (0 until drawn.lineCount).map { name.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) })
        assertEquals(menu.body.fontSize, drawn.layoutInput.style.fontSize)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h2400dp-xxhdpi", fontScale = 2f)
    fun whereTheWordsFitAtTheLargestFontTheValueKeepsTheUsualSize() {
        val menu = menu("en-GB")
        val style = menu.layoutOf("English (United Kingdom)").layoutInput.style
        assertEquals(menu.body.fontSize, style.fontSize)
        assertEquals(menu.body.lineHeight, style.lineHeight)
    }

    @Test
    @Config(qualifiers = "de-w200dp-h2400dp-xxhdpi", fontScale = 0.85f)
    fun belowTheUsualFontTheValueKeepsItsOwnSizeAndDoesNotGrow() {
        val menu = menu("en-GB")
        assertEquals(menu.body.fontSize, menu.layoutOf("English (United Kingdom)").layoutInput.style.fontSize)
    }

    /** The row a value is in: the button around it, wherever the value is drawn. */
    private fun rowOf(value: SemanticsNode): SemanticsNode {
        var row: SemanticsNode? = value
        while (row != null && SemanticsProperties.Role !in row.config) row = row.parent
        return checkNotNull(row) { "no row around ${value.config[SemanticsProperties.Text]}" }
    }

    /** A value's chevron is drawn: it has its 18 dp after the value's words, in the row, and something other than the card's color is in them. */
    private fun assertChevronAfter(into: String?, text: String, lines: Int) {
        menu(into)
        val value = composeRule.onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        val dp = composeRule.density.density
        assertEquals("$text is on ${value.textLines()} lines", lines, value.textLines())
        val end = rowOf(value).boundsInRoot.right
        assertTrue("$text ends at ${value.boundsInRoot.right} px with no room for the chevron before the row's end, $end", value.boundsInRoot.right + 18 * dp <= end + 0.5f)
        val card = composeRule.onNodeWithTag(DISPLAY_OPTIONS_TAG)
        val image = card.captureToImage().asAndroidBitmap()
        val origin = card.fetchSemanticsNode().boundsInRoot
        val from = (value.boundsInRoot.right - origin.left + 2 * dp).toInt()
        val middle = (value.boundsInRoot.center.y - origin.top).toInt()
        val background = image.getPixel(from + (18 * dp).toInt(), middle)
        val drawn = (from until from + (16 * dp).toInt()).any { x -> (middle - (6 * dp).toInt()..middle + (6 * dp).toInt()).any { y -> image.getPixel(x, y) != background } }
        assertTrue("nothing is drawn after $text, at $from..${from + 16 * dp} px, $middle px down", drawn)
    }

    private fun SemanticsNode.textLines(): Int = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { check(config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single().lineCount

    @Test
    fun aValueOnALineHasItsChevronAfterIt() = assertChevronAfter(null, "ChatGPT", 1)

    @Test
    fun aValueOnTwoLinesHasItsChevronToo() = assertChevronAfter(null, "App-Sprache", 2)

    @Test
    fun theLongestValueOnThreeLinesWithItsFlagHasItsChevronToo() = assertChevronAfter("en-GB", "English (United Kingdom)", 3)

    /** At a density that is not a whole number each part of a row rounds on its own: the room the value is sized for is the room its text has, to the pixel. */
    @Test
    @Config(qualifiers = "de-w200dp-h2400dp-208dpi", fontScale = 2f)
    fun atADensityThatIsNotWholeTheValueIsSizedForTheRoomItsTextHas() {
        val menu = menu(null)
        val drawn = menu.layoutOf("App-Sprache")
        val value = composeRule.onAllNodes(hasText("App-Sprache") and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        assertEquals("the density is 1.3", 1.3f, composeRule.density.density, 0.001f)
        // The words are measured in the room the text is given, whatever rounding the row's parts have.
        assertTrue("the widest word is ${menu.widest("App-Sprache", drawn.layoutInput.style)} px in the ${value.size.width} px its text has", menu.widest("App-Sprache", drawn.layoutInput.style) <= value.size.width)
        assertEquals(listOf("App-", "Sprache"), (0 until drawn.lineCount).map { "App-Sprache".substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) })
        val row = rowOf(value).boundsInRoot
        // The row's touch area reaches the focus ring's room past the card's padding, so the ring has its room and the words stay put.
        val chevron = with(composeRule.density) { 2.dp.roundToPx() + 16.dp.roundToPx() + ringRoomPx() }
        assertEquals("the text and its chevron are not the row's width, a pixel is lost to a rounding", row.right, value.boundsInRoot.right + chevron, 0.5f)
    }

    /** Tapping the row opens its choices, and picking one closes them. */
    @Test
    fun tappingTheRowOpensItsLanguagesAndPickingOneClosesThem() {
        menu(null)
        val french = AppLanguage.displayName("fr-FR")
        composeRule.onAllNodes(hasText("App-Sprache") and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(french).assertExists().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(french).assertDoesNotExist()
    }

    /** The back key, sent to the window the choices are in, as a keyboard or a remote sends it. */
    private fun backOutOfThePopup() {
        var window = composeRule.onNode(isPopup()).fetchSemanticsNode().root as View
        while (window.parent is View) window = window.parent as View
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
    }

    /** Backing out of the choices closes them and leaves the row as it was. */
    @Test
    fun backingOutOfTheChoicesClosesThem() {
        menu(null)
        val french = AppLanguage.displayName("fr-FR")
        composeRule.onAllNodes(hasText("App-Sprache") and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(french).assertExists()
        backOutOfThePopup()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(french).assertDoesNotExist()
    }
}

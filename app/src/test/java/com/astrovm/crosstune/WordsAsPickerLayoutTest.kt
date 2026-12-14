package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * How the Show as picker lies: a segmented row at the usual font, one choice under another where a label wouldn't fit; and what
 * it says to a screen reader and a remote in either.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class WordsAsPickerLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(onWordsAsChange = { calls += "as $it" })

    private fun bounds(script: Script) = choicesOf(script).map { composeRule.inMenu(it.description).getUnclippedBoundsInRoot() }

    @Test
    fun atTheUsualFontInEnglishTheChoicesAreOneRowOfEqualWidths() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val row = bounds(Script.JAPANESE)
        assertEquals(3, row.size)
        assertEquals("one row: $row", 1, row.map { it.top }.distinct().size)
        assertTrue("equal widths: $row", row.all { (it.right - it.left - (row[0].right - row[0].left)).value in -1f..1f })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp")
    fun inGermanAtTheUsualFontTheChoicesAreStillOneRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        assertEquals(1, bounds(Script.JAPANESE).map { it.top }.distinct().size)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanAtTheLargestFontTheChoicesGoOneUnderAnotherEachAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val stack = bounds(Script.JAPANESE)
        assertEquals("one column: $stack", 1, stack.map { it.left }.distinct().size)
        assertTrue("the same width: $stack", stack.all { (it.right - it.left - (stack[0].right - stack[0].left)).value in -1f..1f })
        assertTrue("in order, down: $stack", stack.zipWithNext().all { (above, below) -> above.bottom <= below.top })
    }

    /** The segments of a row, with ChatGPT's mark on the first, at a font a little larger than usual: one top and one bottom. */
    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 1.3f)
    fun theSegmentsOfARowAreAllOfOneHeightEvenWithTheMarkOnTheFirst() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, fromRomaji = true)
        val row = bounds(Script.JAPANESE)
        assertEquals("one row: $row", 1, row.map { it.top }.distinct().size)
        assertEquals("one height: $row", 1, row.map { it.bottom }.distinct().size)
    }

    @Test
    fun theChoicesOfARowAreOneGroupWithTheOneInUseSelected() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        composeRule.assertOneGroup(choicesOf(Script.JAPANESE).map { it.description }, choicesOf(Script.JAPANESE).first().description)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun theChoicesOfAStackAreOneGroupToo() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        composeRule.assertOneGroup(choicesOf(Script.JAPANESE).map { it.description }, choicesOf(Script.JAPANESE).first().description)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun aStackedChoiceIsPickedAndTheOneInUseIsSelected() {
        composeRule.openLearnMenu(Script.CHINESE, actions)
        val (written, latin) = choicesOf(Script.CHINESE)
        composeRule.inMenu(written.description).assertIsSelected()
        composeRule.inMenu(latin.description).performClick()
        assertEquals(listOf("as LATIN"), calls)
    }

    @Test
    fun aChoiceOfARowIsPickedToo() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        composeRule.inMenu(choicesOf(Script.JAPANESE)[1].description).performClick()
        assertEquals(listOf("as KANA"), calls)
    }

    /** ChatGPT's mark is beside the label of the written choice, and clear of it, whichever way the choices lie. */
    private fun assertTheMarkIsBesideItsLabel() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, fromRomaji = true)
        val written = choicesOf(Script.JAPANESE).first()
        val label = composeRule.textIn(written.description, written.label).getUnclippedBoundsInRoot()
        val mark = composeRule.markInMenu().getUnclippedBoundsInRoot()
        val button = composeRule.inMenu(written.description).getUnclippedBoundsInRoot()
        assertTrue("the mark $mark is over the label $label", mark.left >= label.right)
        assertTrue("the mark $mark is not level with the label $label", mark.top < label.bottom && label.top < mark.bottom)
        assertTrue("the mark $mark is outside its button $button", mark.right <= button.right && mark.left >= button.left)
    }

    @Test
    fun theMarkOfChatGptsIsBesideTheLabelOfTheWrittenChoiceInARow() = assertTheMarkIsBesideItsLabel()

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun theMarkOfChatGptsIsBesideTheLabelOfTheWrittenChoiceInAStack() = assertTheMarkIsBesideItsLabel()

    /** A stacked choice and a stacked chip, one under the other, have their glyphs and labels at the same places. */
    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun stackedChoicesAndChipsStartTheirGlyphsAndLabelsAtTheSameEdges() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val items = choicesOf(Script.JAPANESE).map { it.description to it.label } + chipsOf(Script.JAPANESE).map { it.description to it.label }
        val boxes = items.map { (name, _) -> composeRule.inMenu(name).getUnclippedBoundsInRoot() }
        val labels = items.map { (name, label) -> composeRule.textIn(name, label).getUnclippedBoundsInRoot() }
        assertEquals("one left edge for all: $boxes", 1, boxes.map { it.left }.distinct().size)
        assertEquals("one place for each label to start: $labels", 1, labels.zip(boxes) { label, box -> label.left - box.left }.map { it.value.toInt() }.distinct().size)
    }

    @Test
    fun theRemoteGoesAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val choices = choicesOf(Script.JAPANESE).map { composeRule.inMenu(it.description) }
        choices[0].requestFocus()
        composeRule.waitForIdle()
        choices[0].assertIsFocused()
        choices[0].performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        choices[1].assertIsFocused()
        choices[1].performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        choices[2].assertIsFocused()
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun stackedTheRemoteGoesDownThem() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val choices = choicesOf(Script.JAPANESE).map { composeRule.inMenu(it.description) }
        choices[0].requestFocus()
        composeRule.waitForIdle()
        choices[0].assertIsFocused()
        choices[0].performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        choices[1].assertIsFocused()
        choices[1].performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        choices[2].assertIsFocused()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.markInMenu() = inMenu(testApp.getString(R.string.lyrics_from_romaji))
}

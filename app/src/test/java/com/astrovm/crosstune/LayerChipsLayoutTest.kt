package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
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

/** How the layers' chips lie in the lyrics menu: a row of them at the usual font, one under another where a label wouldn't fit. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class LayerChipsLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(
        onReadingsChange = { calls += "readings $it" },
        onRomanizedChange = { calls += "latin $it" },
        onTranslationChange = { calls += "translation $it" }
    )

    private fun bounds(script: Script?) = chipsOf(script).map { composeRule.inMenu(it.description).getUnclippedBoundsInRoot() }

    @Test
    fun atTheUsualFontInEnglishTheChipsAreOneRowOfEqualWidthsInTheWidthTheOptionsAreMeasuredIn() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val row = bounds(Script.JAPANESE)
        assertEquals(3, row.size)
        assertEquals("one row: $row", 1, row.map { it.top }.distinct().size)
        assertTrue("equal widths: $row", row.all { (it.right - it.left - (row[0].right - row[0].left)).value in -1f..1f })
        assertTrue("56 tall at least: $row", row.all { it.bottom - it.top >= 56.dp })
        // The menu is as wide as the fit tests take it to be, less the chips' gaps: its padding and the screen's are 16 dp at each side.
        assertEquals(OPTIONS_WIDTH.value, row.last().right.value - row.first().left.value, 1f)
    }

    /** A stacked chip's letter keeps its size at any font, so it has its slot to itself and the label gets the room the large font asks for. */
    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 3.2f)
    fun inGermanAtThreeAndAFifthTheStackedChipsLettersStayInTheirSlotAndTheLabelsAreOnOneLine() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val sizes = chipsOf(Script.JAPANESE).map { chip ->
            val chipBox = composeRule.inMenu(chip.description).getUnclippedBoundsInRoot()
            val label = composeRule.textIn(chip.description, chip.label)
            val drawn = label.textLayout()
            assertEquals("${chip.label} is on more than a line", 1, drawn.lineCount)
            assertWhole(chip.label, chip.label, drawn)
            assertTrue("${chip.label} is not beside a slot of 24 dp from the chip's start", label.getUnclippedBoundsInRoot().left - chipBox.left >= 12.dp + 24.dp + 12.dp - 0.5.dp)
            drawn.layoutInput.style.fontSize
        }
        assertEquals("the chips' labels are in more than one size: $sizes", 1, sizes.distinct().size)
        for (letter in listOf("あ", "Aa")) {
            val drawn = composeRule.onAllNodes(hasText(letter) and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst()
            assertEquals("$letter is on more than a line", 1, drawn.textLayout().lineCount)
            drawn.getUnclippedBoundsInRoot().let { assertTrue("$letter is ${it.right - it.left} wide, more than its slot", it.right - it.left <= 24.dp) }
        }
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanAtTheLargestFontTheChipsGoOneUnderAnotherEachAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val stack = bounds(Script.JAPANESE)
        assertEquals("one column: $stack", 1, stack.map { it.left }.distinct().size)
        assertTrue("the same width: $stack", stack.all { (it.right - it.left - (stack[0].right - stack[0].left)).value in -1f..1f })
        assertTrue("in order, down: $stack", stack.zipWithNext().all { (above, below) -> above.bottom <= below.top })
        // A chip's words are beside its icon, so each is a line's height more than a tap target, not a column of both.
        assertTrue("short: $stack", stack.all { it.bottom - it.top < 64.dp })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp")
    fun inGermanAtTheUsualFontTheChipsAreStillOneRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        assertEquals(1, bounds(Script.JAPANESE).map { it.top }.distinct().size)
    }

    @Test
    fun aSongWithFewerLayersHasFewerChipsAndTheyAreStillOneRow() {
        composeRule.openLearnMenu(Script.KOREAN, actions)
        val two = bounds(Script.KOREAN)
        assertEquals(2, two.size)
        assertEquals(1, two.map { it.top }.distinct().size)
    }

    @Test
    fun wordsInLatinLettersHaveTheTranslationChipAlone() {
        composeRule.openLearnMenu(null, actions)
        assertEquals(1, bounds(null).size)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun aStackedChipSwitchesLikeASideBySideOne() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        for (chip in chipsOf(Script.JAPANESE)) composeRule.inMenu(chip.description).performClick()
        assertEquals(listOf("readings true", "latin true", "translation true"), calls)
    }

    @Test
    fun theRemoteGoesAcrossTheRowAndOnDownOutOfIt() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val chips = chipsOf(Script.JAPANESE).map { composeRule.inMenu(it.description) }
        chips[0].requestFocus()
        composeRule.waitForIdle()
        chips[0].assertIsFocused()
        chips[0].performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        chips[1].assertIsFocused()
        chips[1].performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        chips[2].assertIsFocused()
        // Down from the last leaves the row, for what is under it, not back along it.
        chips[2].performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        val landed = composeRule.onAllNodes(isFocused(), useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("focus is at $landed, not under the chips", landed.top >= chips.map { it.getUnclippedBoundsInRoot().bottom }.max())
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun stackedTheRemoteGoesDownThem() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val chips = chipsOf(Script.JAPANESE).map { composeRule.inMenu(it.description) }
        chips[0].requestFocus()
        composeRule.waitForIdle()
        chips[0].performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        chips[1].assertIsFocused()
        chips[1].performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        chips[2].assertIsFocused()
    }

    /** Each chip shows its label and its letter, whichever way the chips lie; the translation chip's icon has no words to find. */
    private fun assertWordsShown(script: Script, letters: List<String>) {
        composeRule.openLearnMenu(script, actions)
        chipsOf(script).zip(letters + listOf("")).forEach { (chip, letter) ->
            composeRule.textIn(chip.description, chip.label).assertExists()
            if (letter.isNotEmpty()) composeRule.textIn(chip.description, letter).assertExists()
        }
    }

    @Test
    fun inARowEachJapaneseChipShowsItsLabelAndLetter() = assertWordsShown(Script.JAPANESE, listOf("あ", "Aa"))

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inAStackEachJapaneseChipShowsItsLabelAndLetter() = assertWordsShown(Script.JAPANESE, listOf("あ", "Aa"))

    @Test
    fun inARowEachChineseChipShowsItsLabelAndLetter() = assertWordsShown(Script.CHINESE, listOf("拼", "Aa"))

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inAStackEachChineseChipShowsItsLabelAndLetter() = assertWordsShown(Script.CHINESE, listOf("拼", "Aa"))

    @Test
    fun wordsInLatinLettersHaveOnlyTheTranslationChipWithItsLabel() {
        composeRule.openLearnMenu(null, actions)
        chipsOf(null).single().let { composeRule.textIn(it.description, it.label).assertExists() }
    }
}

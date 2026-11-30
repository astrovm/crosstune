package com.astrovm.crosstune

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * The words menu's options in a window as narrow as a split screen or a floating window gives, at the largest font a phone
 * has: ChatGPT's mark keeps its size beside the written choice, and every label stays whole on one line, the labels of a
 * stack all in one size, the largest that fits them. The menu has 64 dp less than its window, so a 200 dp window is 136 dp of
 * options and a 240 dp one 176 dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
class NarrowWindowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val host = OptionsHost(composeRule)

    /** The size each stack's labels are drawn in, by what the stack is: its choices or its chips. */
    private class Sizes(val choices: TextUnit, val chips: TextUnit)

    private fun assertFitsIn(options: Dp): Sizes {
        host.learning = Learning(script = Script.JAPANESE, fromRomaji = true)
        host.show(options)
        val mark = composeRule.named(testApp.getString(R.string.lyrics_from_romaji)).getUnclippedBoundsInRoot()
        assertEquals("the mark's width in $options", 14f, (mark.right - mark.left).value, 0.01f)
        assertEquals("the mark's height in $options", 14f, (mark.bottom - mark.top).value, 0.01f)
        val written = choicesOf(Script.JAPANESE).first()
        val label = composeRule.textIn(written.description, written.label).getUnclippedBoundsInRoot()
        assertTrue("the mark $mark is over the label $label in $options", mark.left >= label.right)
        val sizes = listOf(choicesOf(Script.JAPANESE).map { it.description to it.label }, chipsOf(Script.JAPANESE).map { it.description to it.label }).mapIndexed { group, labels ->
            val sizes = labels.map { (description, text) ->
                val words = composeRule.textIn(description, text)
                val drawn = words.textLayout()
                val said = "$text in $options"
                assertEquals("$said is on more than a line", 1, drawn.lineCount)
                assertWhole(said, text, drawn)
                val room = with(host.density) { words.getUnclippedBoundsInRoot().let { (it.right - it.left).toPx() } }
                assertTrue("$said is ${drawn.getLineRight(0) - drawn.getLineLeft(0)} px of the $room it has", drawn.getLineRight(0) - drawn.getLineLeft(0) <= room + 0.5f)
                drawn.layoutInput.style.fontSize
            }
            assertEquals("the labels of stack $group in $options are in one size: $sizes", 1, sizes.distinct().size)
            assertTrue("the labels of stack $group in $options are bigger than the usual: $sizes", sizes.first() <= host.small.fontSize)
            // The largest size that fits: a step bigger, one of them would not.
            val size = sizes.first()
            if (size < host.small.fontSize) {
                val bigger = host.small.copy(fontSize = (size.value + 0.25f).sp)
                assertTrue("a step bigger than $size in $options still fits every label of stack $group", labels.any { (description, text) -> host.textPx(text, bigger) > roomOf(description, written.description) })
            }
            size
        }
        return Sizes(sizes[0], sizes[1])
    }

    /** What a stack's label has of its chip or choice [description], in pixels, as the stack works it out: less the padding, the glyph's slot and the gap, and the mark where the written choice has it. */
    private fun roomOf(description: String, written: String): Int {
        val box = composeRule.onAllNodes(hasContentDescription(description), useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val mark = if (description == written) host.px(14.dp) + host.px(4.dp) else 0
        return host.px(box.right - box.left) - host.px(12.dp) * 3 - host.px(24.dp) - mark
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanInA200DpWindowTheMarkIsWholeAndTheLabelsAreOnOneLineInOneSize() {
        val sizes = assertFitsIn(136.dp)
        assertTrue("the choices and the chips are bigger than ${host.small.fontSize} less its shrinking: ${sizes.choices}, ${sizes.chips}", sizes.choices < host.small.fontSize && sizes.chips < host.small.fontSize)
    }

    @Test
    @Config(qualifiers = "nl-w360dp-h800dp", fontScale = 2f)
    fun inDutchInA200DpWindowTheMarkIsWholeBesideOrigineelAndTheLabelsAreInOneSize() {
        val sizes = assertFitsIn(136.dp)
        assertTrue("the choices are not smaller than the chips: ${sizes.choices}, ${sizes.chips}", sizes.choices < host.small.fontSize)
    }

    @Test
    @Config(qualifiers = "ru-w360dp-h800dp", fontScale = 2f)
    fun inRussianInA240DpWindowTheMarkIsWholeToo() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h800dp", fontScale = 2f)
    fun inPolishInA240DpWindowTlumaczenieIsWholeOnOneLine() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanInA240DpWindowUbersetzungIsWholeOnOneLine() {
        assertFitsIn(176.dp)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 2f)
    fun inEnglishInA200DpWindowTheMarkIsWhole() {
        assertFitsIn(136.dp)
    }

    /** Where the labels fit in the usual size, in a stack too, nothing shrinks. */
    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanInA360DpWindowAtTheLargestFontTheStackedLabelsKeepTheUsualSize() {
        val sizes = assertFitsIn(OPTIONS_WIDTH)
        assertEquals(host.small.fontSize, sizes.choices)
        assertEquals(host.small.fontSize, sizes.chips)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 1f)
    fun inGermanInA360DpWindowAtTheUsualFontTheLabelsKeepTheUsualSize() {
        val sizes = assertFitsIn(OPTIONS_WIDTH)
        assertEquals(host.small.fontSize, sizes.choices)
        assertEquals(host.small.fontSize, sizes.chips)
    }

    /** Below the usual font a label is already smaller than the size it shrinks down to: it keeps its own size and doesn't grow. */
    @Test
    @Config(qualifiers = "en-w360dp-h800dp", fontScale = 0.85f)
    fun belowTheUsualFontTheStackedLabelsAreWholeAndTheMarkTooAndTheyKeepTheirSize() {
        val sizes = assertFitsIn(136.dp)
        assertEquals(host.small.fontSize, sizes.choices)
        assertEquals(host.small.fontSize, sizes.chips)
    }

    /** Where not even the usual size fits, a label ends in an ellipsis, so it reads as cut, and every label is as small as it goes. */
    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inAWindowTooNarrowForTheUsualSizeALabelEndsInAnEllipsisAndTheStackIsAsSmallAsItGoes() {
        host.learning = Learning(script = Script.JAPANESE, fromRomaji = true)
        host.show(90.dp)
        val layouts = (choicesOf(Script.JAPANESE).map { it.description to it.label } + chipsOf(Script.JAPANESE).map { it.description to it.label })
            .map { (description, text) -> text to composeRule.textIn(description, text).textLayout() }
        assertTrue("no label is cut: ${layouts.map { it.first }}", layouts.any { it.second.isLineEllipsized(0) })
        assertTrue("a label is on more than a line", layouts.all { it.second.lineCount == 1 })
        assertEquals("every label is as small as it goes", listOf(host.small.fontSize / 2f), layouts.map { it.second.layoutInput.style.fontSize }.distinct())
    }
}

package com.astrovm.crosstune

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
 * Where the words' layer chips and Show as picker turn from a row into a stack: at the width where the widest label, with the room
 * its button keeps, just fits whole in its share of the row, and not a pixel less. Counted in pixels, at the densities where a dp is
 * a fraction of one (2.625 and 2.8125) and every padding and gap rounds by itself, since that is where a count in dp was a pixel out.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayoutChoiceBoundaryTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** Every kind of options in turn in one composition, at the density and language the test is configured with. */
    private fun everyKind(density: Float) {
        val host = OptionsHost(composeRule)
        host.show(1000.dp)
        assertEquals(density, host.density.density, 0f)
        for (script in listOf(Script.JAPANESE, Script.KOREAN, Script.CHINESE)) {
            for (romaji in listOf(false, true)) {
                host.learning = Learning(script = script, fromRomaji = romaji)
                host.widePx(host.px(1000.dp))
                picker(host, script, romaji)
                if (script != Script.CHINESE || !romaji) chips(host, script)
            }
        }
        host.learning = Learning(script = null)
        host.widePx(host.px(1000.dp))
        chips(host, null)
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-mdpi")
    fun inEnglishAtOnePixelToTheDp() = everyKind(1f)

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-420dpi")
    fun inEnglishAtTwoAndAHalfAndABitPixelsToTheDp() = everyKind(2.625f)

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp-450dpi")
    fun inEnglishAtAnotherFractionOfAPixelToTheDp() = everyKind(2.8125f)

    @Test
    @Config(qualifiers = "de-w1000dp-h800dp-420dpi")
    fun inGermanAtTwoAndAHalfAndABitPixelsToTheDp() = everyKind(2.625f)

    @Test
    @Config(qualifiers = "de-w1000dp-h800dp-mdpi")
    fun inGermanAtOnePixelToTheDp() = everyKind(1f)

    /** In Japanese at a small font the labels are shorter than the icon of the translation chip, so the icon's width sets the chip's. */
    @Test
    @Config(qualifiers = "ja-w1000dp-h800dp-mdpi", fontScale = 0.85f)
    fun inJapaneseAtASmallFontTheIconIsWiderThanItsLabel() = everyKind(1f)

    /** Whether the label of the first of these, by what a screen reader calls it, is as far down as a chip's is under its glyph. */
    private fun chipsAreUnderTheirGlyphs(descriptions: List<String>, labels: List<String>): Boolean {
        val chip = composeRule.named(descriptions.first()).getUnclippedBoundsInRoot()
        val label = composeRule.textIn(descriptions.first(), labels.first()).getUnclippedBoundsInRoot()
        // A glyph and its room are 32 dp under the chip's top, in a row; a stack's label is centered in a chip of 48 dp or little more.
        return label.top - chip.top >= 28.dp
    }

    private fun chips(host: OptionsHost, script: Script?) {
        val layers = chipsOf(script)
        val names = layers.map { it.description }
        val labels = layers.map { it.label }
        // A letter's width is measured in the style the chip draws it in; an icon is 22 dp.
        val glyphs = listOfNotNull(
            host.textPx(if (script == Script.JAPANESE) "あ" else "拼", host.title).takeIf { script == Script.JAPANESE || script == Script.CHINESE },
            host.textPx("Aa", host.title).takeIf { script != null },
            host.px(22.dp)
        )
        val need = labels.indices.maxOf { maxOf(host.textPx(labels[it], host.small), glyphs[it]) } + host.px(4.dp) * 2
        val whole = need * layers.size + host.px(8.dp) * (layers.size - 1)
        host.widePx(whole)
        assertTrue("${layers.size} chips in $whole px", chipsAreUnderTheirGlyphs(names, labels))
        for (chip in layers) assertEquals("${chip.label} in $whole px", 1, composeRule.textIn(chip.description, chip.label).textLayout().lineCount)
        host.widePx(whole - 1)
        assertTrue("${layers.size} chips in ${whole - 1} px", !chipsAreUnderTheirGlyphs(names, labels))
    }

    private fun picker(host: OptionsHost, script: Script, romaji: Boolean) {
        val choices = choicesOf(script)
        // A choice needs the wider of its glyph and its label, ChatGPT's mark and its space on the written one, and the room at each side.
        val mark = host.px(14.dp) + host.px(4.dp)
        val need = choices.mapIndexed { index, choice ->
            maxOf(host.textPx(choice.label, host.small), host.textPx(choice.glyph, host.large)) + (if (index == 0 && romaji) mark else 0) + host.px(12.dp) * 2
        }.max()
        // The segments of a row overlap by their border.
        val whole = need * choices.size - host.px(1.dp) * (choices.size - 1)
        val names = choices.map { it.description }
        host.widePx(whole)
        assertEquals("$script in $whole px, one row", 1, names.map { composeRule.named(it).getUnclippedBoundsInRoot().top }.distinct().size)
        for (choice in choices) assertEquals("${choice.label} in $whole px", 1, composeRule.textIn(choice.description, choice.label).textLayout().lineCount)
        host.widePx(whole - 1)
        assertTrue("$script in ${whole - 1} px, one under another", names.map { composeRule.named(it).getUnclippedBoundsInRoot().top }.distinct().size == names.size)
    }
}

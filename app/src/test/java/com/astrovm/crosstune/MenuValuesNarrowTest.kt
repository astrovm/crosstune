package com.astrovm.crosstune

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
        // "Sprache" beside the globe asks for a shade less than the usual size, not for the half of it a whole word on a line would.
        val size = drawn.layoutInput.style.fontSize
        assertTrue("$size is not a shade less than the usual ${menu.body.fontSize}", size < menu.body.fontSize && size.value >= menu.body.fontSize.value - 1f)
        assertEquals(menu.body.lineHeight.value * size.value / menu.body.fontSize.value, drawn.layoutInput.style.lineHeight.value, 0.01f)
    }

    @Test
    @Config(qualifiers = "ja-w240dp-h2400dp-xxhdpi", fontScale = 2f)
    fun aValueWithNoSpacesIsOneWordAndIsDrawnWholeOnALineInASmallerSize() {
        val menu = menu(null)
        val name = "アプリの言語"
        val drawn = menu.layoutOf(name)
        assertEquals(1, drawn.lineCount)
        assertTrue("${drawn.layoutInput.style.fontSize} is as big as the usual ${menu.body.fontSize}", drawn.layoutInput.style.fontSize < menu.body.fontSize)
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
}

package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A value in Settings, whose rows keep 20 dp clear at each side and have no mark: in a window as narrow as a split screen gives,
 * at the largest font, it is drawn in the largest size that fits its words in what the row has left.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w200dp-h2400dp-xxhdpi", fontScale = 2f)
class SettingsValuesNarrowTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aValueInARowWithItsOwnMarginsIsDrawnInTheLargestSizeThatFitsItsWords() {
        lateinit var body: TextStyle
        lateinit var measurer: TextMeasurer
        lateinit var density: Density
        composeRule.setContent {
            CrosstuneTheme {
                body = MaterialTheme.typography.bodyMedium
                measurer = rememberTextMeasurer()
                density = LocalDensity.current
                SettingsScreen(UiState(), ScreenActions(), onBack = {})
            }
        }
        composeRule.waitForIdle()
        val name = testApp.getString(R.string.language_system_default)
        // The theme's row has no mark; the language's has the globe.
        val theme = testApp.getString(R.string.setting_theme)
        val rows = composeRule.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().map { value ->
            var row: SemanticsNode? = value
            while (row != null && SemanticsProperties.Role !in row.config) row = row.parent
            value to checkNotNull(row)
        }
        val (value, row) = rows.single { (_, row) -> row.hasText(theme) }
        val drawn = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { check(value.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
        val style = drawn.layoutInput.style
        val room = row.size.width - with(density) { 20.dp.roundToPx() * 2 + 18.dp.roundToPx() }
        fun widest(style: TextStyle) = name.replace("-", "- ").split(' ').maxOf { measurer.measure(it, style).size.width }
        assertTrue("$name is as big as the usual ${body.fontSize}", style.fontSize < body.fontSize)
        assertTrue("$name's widest word is ${widest(style)} px of the $room it has", widest(style) <= room)
        assertTrue("$name's widest word still fits a step bigger than ${style.fontSize}", widest(style.copy(fontSize = (style.fontSize.value + 0.25f).sp)) > room)
        assertEquals(body.lineHeight.value * style.fontSize.value / body.fontSize.value, style.lineHeight.value, 0.01f)
    }

    /** The value is drawn in its final size from the first frame on, with a mark or without, in a row where the mark's width decides the size: the row measures what it leaves the value in the pass that draws it, and does not draw once, learn the mark's width, and draw again. */
    @Test
    @Config(qualifiers = "de-w280dp-h2400dp-xxhdpi", fontScale = 2f)
    fun aValueIsDrawnInOneSizeFromTheFirstFrameWithAMarkOrWithout() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}) } }
        val name = testApp.getString(R.string.language_system_default)
        val sizes = mutableMapOf<String, MutableList<Float>>()
        repeat(7) { step ->
            if (step > 0) composeRule.mainClock.advanceTimeByFrame()
            for (value in composeRule.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes()) {
                var row: SemanticsNode? = value
                while (row != null && SemanticsProperties.Role !in row.config) row = row.parent
                val title = listOf(R.string.setting_theme, R.string.setting_language).map(testApp::getString).single { row?.hasText(it) == true }
                val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { check(value.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
                sizes.getOrPut(title) { mutableListOf() } += layout.layoutInput.style.fontSize.value
            }
        }
        assertEquals("a row of the two is not drawn: $sizes", 2, sizes.size)
        for ((title, drawn) in sizes) assertEquals("the value of $title is drawn in ${drawn.distinct()} over the frames, $drawn", 1, drawn.distinct().size)
    }

    /** Where not even the smallest size fits a word of the value, Android hyphenates it, as a last resort: no letter is cut off, and the hyphen is drawn. */
    @Test
    fun whereNotEvenTheSmallestSizeFitsAWordItIsHyphenatedAndNotCutOff() {
        composeRule.setContent { CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}) } }
        composeRule.waitForIdle()
        val name = testApp.getString(R.string.language_system_default)
        val language = testApp.getString(R.string.setting_language)
        val value = composeRule.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().single { node ->
            var row: SemanticsNode? = node
            while (row != null && SemanticsProperties.Role !in row.config) row = row.parent
            row?.hasText(language) == true
        }
        val drawn = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { check(value.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
        assertEquals("the value is not in the smallest size", 7f, drawn.layoutInput.style.fontSize.value, 0.01f)
        assertEquals("the value may not be hyphenated at the smallest size", androidx.compose.ui.text.style.Hyphens.Auto, drawn.layoutInput.style.hyphens)
        assertTrue("$name is on ${drawn.lineCount} line, not hyphenated", drawn.lineCount > 1)
        assertEquals("a letter of $name is cut off", name, (0 until drawn.lineCount).joinToString("") { name.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) })
        assertTrue("no line of $name ends in a drawn hyphen", (0 until drawn.lineCount - 1).any { drawn.getLineRight(it) - drawn.getLineLeft(it) > drawn.lettersWide(it) + 0.5f })
        assertTrue("$name is cut short", (0 until drawn.lineCount).none { drawn.isLineEllipsized(it) })
    }

    /** The size is worked out again when the font changes under a row that is on screen, where the room and the words are the same. */
    @Test
    fun whenTheFontChangesTheValueIsSizedAgain() {
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        composeRule.setContent {
            val density = LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = scale.floatValue)) {
                CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}) }
            }
        }
        composeRule.waitForIdle()
        val name = testApp.getString(R.string.language_system_default)
        val language = testApp.getString(R.string.setting_language)
        fun size(): Float {
            val value = composeRule.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().single { node ->
                var row: SemanticsNode? = node
                while (row != null && SemanticsProperties.Role !in row.config) row = row.parent
                row?.hasText(language) == true
            }
            return mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { check(value.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single().layoutInput.style.fontSize.value
        }
        // At the usual font a value is never drawn smaller than its own size, so it keeps it, and the largest font, where it has to shrink, takes it down.
        assertEquals(14f, size(), 0.01f)
        composeRule.runOnIdle { scale.floatValue = 2f }
        composeRule.waitForIdle()
        assertTrue("the value is still ${size()} sp after the font grew", size() < 14f)
    }

    private fun SemanticsNode.hasText(text: String): Boolean =
        (SemanticsProperties.Text in config && config[SemanticsProperties.Text].any { it.text == text }) || children.any { it.hasText(text) }
}

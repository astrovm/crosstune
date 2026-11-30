package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodes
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
        val drawn = mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { value.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        val style = drawn.layoutInput.style
        val room = row.size.width - with(density) { 20.dp.roundToPx() * 2 + 18.dp.roundToPx() }
        fun widest(style: TextStyle) = name.replace("-", "- ").split(' ').maxOf { measurer.measure(it, style).size.width }
        assertTrue("$name is as big as the usual ${body.fontSize}", style.fontSize < body.fontSize)
        assertTrue("$name's widest word is ${widest(style)} px of the $room it has", widest(style) <= room)
        assertTrue("$name's widest word still fits a step bigger than ${style.fontSize}", widest(style.copy(fontSize = (style.fontSize.value + 0.25f).sp)) > room)
        assertEquals(body.lineHeight.value * style.fontSize.value / body.fontSize.value, style.lineHeight.value, 0.01f)
    }

    private fun SemanticsNode.hasText(text: String): Boolean =
        (SemanticsProperties.Text in config && config[SemanticsProperties.Text].any { it.text == text }) || children.any { it.hasText(text) }
}

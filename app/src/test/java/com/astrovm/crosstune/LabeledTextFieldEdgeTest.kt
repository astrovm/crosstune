package com.astrovm.crosstune

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The label stays in the field's outline while it fits on one line, to the pixel, and goes over the field
 * from one pixel less.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabeledTextFieldEdgeTest {

    @get:Rule
    val rule = createComposeRule()

    private val label = "Reading of the word"

    /** The label's size on one line, as measured. */
    private var oneLine = IntSize.Zero

    /**
     * The field's width, in pixels, less [short] from what the label needs with the field's 16 dp on each side, each
     * side rounded to a pixel as Material does.
     */
    private fun fieldNarrowerBy(short: Int) {
        var need by mutableIntStateOf(0)
        rule.setContent {
            CrosstuneTheme {
                val measurer = rememberTextMeasurer()
                val style = MaterialTheme.typography.bodyLarge
                val side = with(LocalDensity.current) { 16.dp.roundToPx() }
                oneLine = measurer.measure(label, style, softWrap = false, maxLines = 1).size
                need = oneLine.width + 2 * side - short
                LabeledTextField(
                    value = "",
                    onValueChange = {},
                    label = label,
                    modifier = Modifier.layout { measurable, constraints ->
                        val placeable = measurable.measure(Constraints(minWidth = need, maxWidth = need, maxHeight = constraints.maxHeight))
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                    keyboardOptions = KeyboardOptions.Default,
                    shape = RectangleShape
                )
            }
        }
        rule.waitForIdle()
    }

    private fun labelIsOverTheField(): Boolean {
        val field = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable)).fetchSemanticsNode().boundsInRoot
        val words = rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        // Over the field, the field is the label and the outline under it, so the label starts where the field does.
        return words.top <= field.top
    }

    @Test
    fun aLabelThatFitsWithNothingToSpareStaysInTheOutline() {
        fieldNarrowerBy(0)
        assertTrue("the label went over a field it fits in", !labelIsOverTheField())
    }

    @Test
    fun aLabelOnePixelTooWideForTheFieldGoesOverIt() {
        fieldNarrowerBy(1)
        assertTrue("the label stayed in a field it doesn't fit in", labelIsOverTheField())
    }

    /**
     * At 1.33 the field's 16 dp is 21 px a side, 42 together, not the 43 that 32 dp rounds to: a label that is as
     * wide as 42 px less than the field is on one line in it, as Material has it, and stays there.
     */
    @Test
    @Config(qualifiers = "w411dp-h891dp-tvdpi")
    fun aLabelThatFitsWithNothingToSpareAtADensityThatRoundsEachSideStaysInTheOutline() {
        fieldNarrowerBy(0)
        assertTrue("the label went over a field it fits in", !labelIsOverTheField())
        val words = rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().size
        // On one line, not wrapped to fit a field a pixel too narrow for it: as wide as its words are.
        assertTrue("the label is $words, its words are $oneLine", words.width >= oneLine.width)
    }
}

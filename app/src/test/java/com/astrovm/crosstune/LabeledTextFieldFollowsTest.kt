package com.astrovm.crosstune

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * A field follows each of its settings as the screen changes it, one at a time with the others as they were: a
 * setting that changed and found the field as it was is what Compose's skipping would do wrong.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabeledTextFieldFollowsTest {

    @get:Rule
    val rule = createComposeRule()

    private var value by mutableStateOf("one")
    private var typed by mutableStateOf<(String) -> Unit>({})
    private var label by mutableStateOf("Name")
    private var modifier by mutableStateOf<Modifier>(Modifier.testTag("first"))
    private var keyboard by mutableStateOf(KeyboardOptions.Default)
    private var shape by mutableStateOf<Shape>(RectangleShape)
    private var enabled by mutableStateOf(true)
    private var oneLine by mutableStateOf(false)
    private var error by mutableStateOf(false)
    private var hint by mutableStateOf<(@Composable () -> Unit)?>(null)

    private fun show() {
        rule.setContent {
            LabeledTextField(value, typed, label, modifier, keyboard, shape, enabled, oneLine, error, hint)
        }
    }

    private fun field() = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable))

    private val hasError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    /** What the field is told is drawn: its outline asked for the shape. */
    private class Drawn : Shape {
        var asked = 0
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            asked++
            return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        }
    }

    private fun lines(field: SemanticsNodeInteraction): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        return layouts.single().lineCount
    }

    @Test
    fun theValueFollows() {
        show()
        field().assertTextContains("one")
        value = "two"
        rule.waitForIdle()
        field().assertTextContains("two")
    }

    @Test
    fun whatItDoesWithTypingFollows() {
        var first = 0
        var second = 0
        typed = { first++ }
        show()
        field().performTextInput("a")
        rule.waitForIdle()
        assertEquals(1, first)
        typed = { second++ }
        rule.waitForIdle()
        field().performTextInput("b")
        rule.waitForIdle()
        assertEquals(1, first)
        assertEquals(1, second)
    }

    @Test
    fun theLabelFollows() {
        show()
        rule.onNodeWithText("Name").assertExists()
        label = "Other"
        rule.waitForIdle()
        rule.onNodeWithText("Other").assertExists()
        rule.onNodeWithText("Name").assertDoesNotExist()
    }

    @Test
    fun theModifierFollows() {
        show()
        rule.onNodeWithTag("first").assertExists()
        modifier = Modifier.testTag("second")
        rule.waitForIdle()
        rule.onNodeWithTag("second").assertExists()
        rule.onNodeWithTag("first").assertDoesNotExist()
    }

    @Test
    fun theKeyboardFollows() {
        show()
        field().assert(hasImeAction(ImeAction.Default))
        keyboard = KeyboardOptions(imeAction = ImeAction.Search)
        rule.waitForIdle()
        field().assert(hasImeAction(ImeAction.Search))
    }

    @Test
    fun theShapeFollows() {
        val first = Drawn()
        val second = Drawn()
        shape = first
        show()
        // Drawn only when somebody looks.
        rule.onRoot().captureToImage()
        assertTrue(first.asked > 0)
        shape = second
        rule.waitForIdle()
        rule.onRoot().captureToImage()
        assertTrue(second.asked > 0)
    }

    @Test
    fun beingEnabledFollows() {
        show()
        field().assertIsEnabled()
        enabled = false
        rule.waitForIdle()
        field().assertIsNotEnabled()
        enabled = true
        rule.waitForIdle()
        field().assertIsEnabled()
    }

    @Test
    fun holdingOneLineFollows() {
        value = "words ".repeat(60)
        show()
        assertTrue(lines(field()) > 1)
        oneLine = true
        rule.waitForIdle()
        assertEquals(1, lines(field()))
        oneLine = false
        rule.waitForIdle()
        assertTrue(lines(field()) > 1)
    }

    @Test
    fun theErrorFollows() {
        show()
        field().assert(!hasError)
        error = true
        rule.waitForIdle()
        field().assert(hasError)
        error = false
        rule.waitForIdle()
        field().assert(!hasError)
    }

    @Test
    fun theHintFollows() {
        show()
        rule.onNodeWithText("first hint").assertDoesNotExist()
        hint = { Text("first hint") }
        rule.waitForIdle()
        rule.onNodeWithText("first hint").assertExists()
        hint = { Text("second hint") }
        rule.waitForIdle()
        rule.onNodeWithText("second hint").assertExists()
        hint = null
        rule.waitForIdle()
        rule.onNodeWithText("second hint").assertDoesNotExist()
    }

    @Test
    fun aFieldLeftToItsDefaultsIsEnabledWithNoErrorAndHoldsMoreThanOneLine() {
        rule.setContent {
            LabeledTextField("words ".repeat(60), {}, "Name", Modifier, KeyboardOptions.Default, RoundedCornerShape(4f))
        }
        field().assertIsEnabled().assert(!hasError)
        assertTrue(lines(field()) > 1)
    }
}

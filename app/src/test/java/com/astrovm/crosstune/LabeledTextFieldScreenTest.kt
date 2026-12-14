package com.astrovm.crosstune

import android.view.InputDevice
import android.view.KeyEvent as NativeKeyEvent
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.test.core.app.ApplicationProvider
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.InputDeviceBuilder
import org.robolectric.annotation.GraphicsMode

/**
 * What a field and its screen say to each other: the screen hears typing and nothing else, as it is typed, and
 * what it holds is what the field shows, however the field was changed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabeledTextFieldScreenTest {

    @get:Rule
    val rule = createComposeRule()

    private val label = "Name"

    private var held by mutableStateOf("abc")
    private val heard = mutableListOf<String>()

    private lateinit var state: TextFieldState

    /** A screen that keeps what it hears, through [keep]. */
    private fun show(keep: (String) -> String = { it }) {
        state = TextFieldState(held)
        rule.setContent {
            CrosstuneTheme {
                LabeledTextField(state, held, { heard += it; held = keep(it) }, label, Modifier, KeyboardOptions.Default, RectangleShape, enabled = true, singleLine = true, isError = false, supportingText = null)
            }
        }
        rule.waitForIdle()
    }

    // The label comes in a frame after the field, once the field has its width, so it is found by what it holds.
    private fun field() = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable))

    /** Ctrl+Z on a hardware keyboard undoes through the field's undo, which skips what is typed through. */
    private fun undo() = rule.runOnIdle { state.undoState.undo() }

    private fun SemanticsNodeInteraction.shown() = fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun movingTheCursorIsNotTyping() {
        show()
        field().performTextInputSelection(TextRange(0))
        rule.waitForIdle()
        assertEquals(emptyList<String>(), heard)
        assertEquals("abc", field().shown())
    }

    @Test
    fun aChangeTheScreenMakesIsNotTypingAndTheScreenIsNotToldOfIt() {
        show()
        held = ""
        rule.waitForIdle()
        assertEquals("", field().shown())
        // Nothing was typed, so nothing is heard, then or when the next word is.
        assertEquals(emptyList<String>(), heard)
        field().performTextInput("x")
        rule.waitForIdle()
        assertEquals(listOf("x"), heard)
    }

    @Test
    fun typingStillReachesTheScreen() {
        show()
        field().performTextInput("d")
        rule.waitForIdle()
        assertEquals(listOf("abcd"), heard)
    }

    @Test
    fun aScreenThatRefusesAChangeIsShownRefusing() {
        held = "12"
        show(keep = { it.filter(Char::isDigit) })
        field().performTextInput("a")
        rule.waitForIdle()
        assertEquals("12", held)
        assertEquals("12", field().shown())
    }

    @Test
    fun aScreenThatChangesWhatWasTypedIsShownTheChange() {
        show(keep = { it.uppercase() })
        field().performTextInput("d")
        rule.waitForIdle()
        assertEquals("ABCD", field().shown())
    }

    @Test
    fun anUndoIsHeardByTheScreen() {
        held = "Spotify"
        show()
        field().performTextInput("x")
        rule.waitForIdle()
        assertEquals("Spotifyx", held)
        undo()
        rule.waitForIdle()
        assertEquals("Spotify", held)
        assertEquals("Spotify", field().shown())
    }

    @Test
    fun aClearedFieldBroughtBackByAnUndoIsHeardByTheScreen() {
        held = "Spotify"
        show()
        field().performTextInput("x")
        rule.waitForIdle()
        held = ""
        rule.waitForIdle()
        assertEquals("", field().shown())
        undo()
        rule.waitForIdle()
        assertEquals(field().shown(), held)
    }

    @Test
    fun typingReachesTheScreenInTheFrameItsTypedIn() {
        rule.mainClock.autoAdvance = false
        rule.setContent { CrosstuneTheme { LabeledTextField(held, { heard += it; held = it }, label, Modifier, KeyboardOptions.Default, RectangleShape, singleLine = true) } }
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        field().performTextInput("d")
        // No frame has run since.
        assertEquals(listOf("abcd"), heard)
    }

    /** Where the label is drawn in the first frame it is drawn is where it stays, so it never jumps. */
    @Test
    @Config(qualifiers = "w200dp-h891dp-xxhdpi", fontScale = 2f)
    fun aFieldThatOpensWithTextAtABigFontDrawsItsLabelWhereItStays() {
        rule.mainClock.autoAdvance = false
        held = "words"
        val words = "Invidious address (optional)"
        rule.setContent {
            CrosstuneTheme { LabeledTextField(held, {}, words, Modifier, KeyboardOptions.Default, RectangleShape) }
        }
        fun drawn() = rule.onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        var first = drawn()
        var frames = 0
        while (first == null && frames++ < 10) {
            rule.mainClock.advanceTimeByFrame()
            first = drawn()
        }
        repeat(20) { rule.mainClock.advanceTimeByFrame() }
        val last = checkNotNull(drawn()) { "no label" }
        val start = checkNotNull(first) { "the label was never drawn" }
        assertEquals("top", last.top, start.top, 1f)
        assertEquals("left", last.left, start.left, 1f)
        assertEquals("width", last.width, start.width, 1f)
    }

    /** A window turned or resized has a width the field hasn't measured, so it draws no label until it has. */
    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun aWindowThatChangesSizeIsMeasuredAgainBeforeTheFieldDrawsItsLabel() {
        val wide = Configuration(ApplicationProvider.getApplicationContext<Context>().resources.configuration)
        val narrow = Configuration(wide).apply { screenWidthDp = 200 }
        var now by mutableStateOf(wide)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalConfiguration provides now) {
                CrosstuneTheme { LabeledTextField(held, {}, label, Modifier, KeyboardOptions.Default, RectangleShape) }
            }
        }
        repeat(5) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(1, rule.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().size)
        now = narrow
        // The frame that has the new size draws no label, and the next one, measured, draws it.
        val drawn = (1..6).map { rule.mainClock.advanceTimeByFrame(); rule.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().size }
        assertTrue("no frame without the label: $drawn", 0 in drawn)
        assertEquals(1, drawn.last())
    }

    /** A remote has the d-pad as well as keys, a keyboard keys alone. */
    private fun device(sources: Int): InputDevice = InputDeviceBuilder.newBuilder().setId(7).setName("device").setSources(sources).build()

    private val remote get() = device(InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD)
    private val keyboard get() = device(InputDevice.SOURCE_KEYBOARD)

    /** An arrow key from [device], which Robolectric's key events don't have of themselves. */
    private fun press(device: InputDevice, code: Int, action: Int = NativeKeyEvent.ACTION_DOWN): KeyEvent {
        val event = NativeKeyEvent(0L, 0L, action, code, 0, 0, device.id, 0, 0, device.sources)
        shadowOf(event).setDevice(device)
        return KeyEvent(event)
    }

    private fun twoFields(): Pair<SemanticsNodeInteraction, SemanticsNodeInteraction> {
        var second by mutableStateOf("two")
        rule.setContent {
            CrosstuneTheme {
                Row {
                    LabeledTextField(held, { held = it }, "First", Modifier.width(150.dp), KeyboardOptions.Default, RectangleShape, singleLine = true)
                    LabeledTextField(second, { second = it }, "Second", Modifier.width(150.dp), KeyboardOptions.Default, RectangleShape, singleLine = true)
                }
            }
        }
        rule.waitForIdle()
        val both = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsEditable))
        return both[0] to both[1]
    }

    @Test
    fun aRemotesRightArrowMovesFocusWithTheCursorInTheMiddleOfTheText() {
        val (first, second) = twoFields()
        first.requestFocus()
        first.performTextInputSelection(TextRange(1))
        first.performKeyPress(press(remote, NativeKeyEvent.KEYCODE_DPAD_RIGHT))
        rule.waitForIdle()
        second.assertIsFocused()
        // The arrow was taken: it moved focus and not the cursor of the field it left.
        assertEquals(TextRange(1), first.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun aRemotesLeftArrowMovesFocusWithTheCursorInTheMiddleOfTheText() {
        val (first, second) = twoFields()
        second.requestFocus()
        second.performTextInputSelection(TextRange(1))
        second.performKeyPress(press(remote, NativeKeyEvent.KEYCODE_DPAD_LEFT))
        rule.waitForIdle()
        first.assertIsFocused()
    }

    @Test
    fun aRemotesOtherKeysLeaveTheFocusWhereItIs() {
        val (first, _) = twoFields()
        first.requestFocus()
        first.performKeyPress(press(remote, NativeKeyEvent.KEYCODE_DPAD_CENTER))
        rule.waitForIdle()
        first.assertIsFocused()
    }

    @Test
    fun aRemotesKeyLiftedLeavesTheFocusWhereItIs() {
        val (first, _) = twoFields()
        first.requestFocus()
        first.performTextInputSelection(TextRange(1))
        first.performKeyPress(press(remote, NativeKeyEvent.KEYCODE_DPAD_RIGHT, NativeKeyEvent.ACTION_UP))
        rule.waitForIdle()
        first.assertIsFocused()
    }

    @Test
    fun aKeyboardsLeftArrowInTheSecondFieldMovesTheCursorAndKeepsTheFocus() {
        val (_, second) = twoFields()
        second.requestFocus()
        second.performTextInputSelection(TextRange(2))
        second.performKeyPress(press(keyboard, NativeKeyEvent.KEYCODE_DPAD_LEFT))
        rule.waitForIdle()
        second.assertIsFocused()
        assertEquals(TextRange(1), second.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    @Test
    fun aKeyboardsArrowsMoveTheCursorAndKeepTheFocus() {
        val (first, _) = twoFields()
        first.requestFocus()
        first.performTextInputSelection(TextRange(3))
        first.performKeyPress(press(keyboard, NativeKeyEvent.KEYCODE_DPAD_LEFT))
        rule.waitForIdle()
        first.assertIsFocused()
        assertEquals(TextRange(2), first.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }
}

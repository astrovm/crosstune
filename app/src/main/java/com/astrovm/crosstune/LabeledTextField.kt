package com.astrovm.crosstune

import android.view.InputDevice
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldLabelPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusProperties
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/**
 * A text field with its [label] on its top edge, in the field while it fits there on one line, as Material
 * has it. Where it doesn't, as at a big font in a narrow window or a long language, the whole label goes
 * above the field, over as many lines as it needs: cut short it would lose words ("(optional)"), and
 * wrapped on the edge it grows up over what is above. What a field looks like and takes is each screen's
 * to say, so its modifier, keyboard and shape are always given; the rest are as most fields have them.
 *
 * Material places a label above only for a field kept in a [TextFieldState], so the screen's [value] is
 * kept in one here. The screen hears what is typed, as it is typed, and only when the words change: moving
 * the cursor is not typing. What the screen holds is what the field shows, so a change it makes, or
 * refuses, shows here, and an undo from a hardware keyboard is told to the screen.
 */
@Composable
internal fun LabeledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    keyboardOptions: KeyboardOptions,
    shape: Shape,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    isError: Boolean = false,
    supportingText: @Composable (() -> Unit)? = null
) = LabeledTextField(rememberTextFieldState(value), value, onValueChange, label, modifier, keyboardOptions, shape, enabled, singleLine, isError, supportingText)

/** What the screen last heard of the field, or told it: the words it has. */
private class ScreensWords(var words: String)

/** The field kept in [state], for the tests to reach its undo. */
@Composable
internal fun LabeledTextField(
    state: TextFieldState,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    keyboardOptions: KeyboardOptions,
    shape: Shape,
    enabled: Boolean,
    singleLine: Boolean,
    isError: Boolean,
    supportingText: @Composable (() -> Unit)?
) {
    val typed by rememberUpdatedState(onValueChange)
    val screen by rememberUpdatedState(value)
    val heard = remember { ScreensWords(value) }
    val toScreen = remember {
        InputTransformation {
            val words = asCharSequence().toString()
            if (words != heard.words) {
                heard.words = words
                typed(words)
            }
        }
    }
    val shown = state.text.toString()
    LaunchedEffect(shown, value) {
        // A change that skips the transformation, an undo or a redo, is told to the screen.
        if (shown != heard.words) {
            heard.words = shown
            typed(shown)
            // A screen that takes it has changed `value` by then, and this has started over.
            withFrameNanos { }
        }
        // The screen's word is the one that counts: a change it makes, or won't make, shows here.
        val words = screen
        if (state.text.toString() != words) {
            heard.words = words
            state.setTextAndPlaceCursorAtEnd(words)
        }
    }
    val config = LocalConfiguration.current
    // The window is laid out again with a new size, so what was measured is not what is there.
    var width by remember(config.screenWidthDp, config.fontScale) { mutableIntStateOf(0) }
    // The label at rest is Material's big body text, wider than it is once it floats, so it's the one to fit.
    // The field's own space on each side of it is 16 dp, each side rounded to a pixel as Material does.
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyLarge
    val measurer = rememberTextMeasurer()
    val wide = remember(label, style, density) { measurer.measure(label, style, softWrap = false, maxLines = 1).size.width }
    val room = with(density) { 16.dp.roundToPx() }
    val fits = wide <= width - 2 * room
    val focus = LocalFocusManager.current
    OutlinedTextField(
        state = state,
        // Until the field has its width the label would be drawn where it doesn't fit, for a frame.
        label = if (width == 0) null else { { Text(label) } },
        labelPosition = if (fits) TextFieldLabelPosition.Cutout() else TextFieldLabelPosition.Above(),
        enabled = enabled,
        inputTransformation = toScreen,
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
        isError = isError,
        supportingText = supportingText,
        keyboardOptions = keyboardOptions,
        shape = shape,
        modifier = modifier
            .onSizeChanged { width = it.width }
            .onPreviewKeyEvent { it.remoteMove(focus) }
            // Keep the whole field, its foot and hint included, in sight as the keyboard rises: TextFieldState's
            // field narrows focusRect to the cursor line alone, leaving its bottom edge and hint under the keyboard.
            .focusProperties { focusRect = FocusProperties.UnsetFocusRect }
    )
}

/**
 * An arrow on a remote moves focus, as it did in the field Material had before: the cursor is for a keyboard,
 * and a remote that had to walk it to the end of the words would take many presses to leave the field.
 */
private fun KeyEvent.remoteMove(focus: FocusManager): Boolean {
    val native = nativeKeyEvent
    val remote = native.source != InputDevice.SOURCE_KEYBOARD && native.device?.supportsSource(InputDevice.SOURCE_DPAD) == true
    val way = when (key) {
        Key.DirectionUp -> FocusDirection.Up
        Key.DirectionDown -> FocusDirection.Down
        Key.DirectionLeft -> FocusDirection.Left
        Key.DirectionRight -> FocusDirection.Right
        else -> null
    }
    return remote && type == KeyEventType.KeyDown && way != null && focus.moveFocus(way)
}

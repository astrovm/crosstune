package com.astrovm.crosstune

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/**
 * A text field with its [label] on its top edge, in the field while it fits there on one line, as Material
 * has it. Where it doesn't, as at a big font in a narrow window or a long language, the whole label goes
 * above the field, over as many lines as it needs: cut short it would lose words ("(optional)"), and
 * wrapped on the edge it grows up over what is above. What a field looks like and takes is each screen's
 * to say, so its modifier, keyboard and shape are always given; the rest are as most fields have them.
 *
 * Material places a label above only for a field kept in a [androidx.compose.foundation.text.input.TextFieldState],
 * so the screen's [value] is kept in one here, and what is typed goes to [onValueChange].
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
) {
    val state = rememberTextFieldState(value)
    val typed by rememberUpdatedState(onValueChange)
    // What is typed goes to the screen as it is, not a frame later.
    val toScreen = remember { InputTransformation { typed(asCharSequence().toString()) } }
    // The screen's word is the one that counts: a change it makes, as a cleared field, shows here.
    LaunchedEffect(value) { if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value) }
    var width by remember { mutableIntStateOf(0) }
    // The label at rest is Material's big body text, wider than it is once it floats, so it's the one to fit.
    // The field's own space on each side of it is 16 dp.
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyLarge
    val measurer = rememberTextMeasurer()
    val wide = remember(label, style, density) { measurer.measure(label, style, softWrap = false, maxLines = 1).size.width }
    // Until it's been laid out the field is as it was on its first try.
    val fits = width == 0 || wide <= width - with(density) { 32.dp.roundToPx() }
    OutlinedTextField(
        state = state,
        label = { Text(label) },
        labelPosition = if (fits) TextFieldLabelPosition.Cutout() else TextFieldLabelPosition.Above(),
        enabled = enabled,
        inputTransformation = toScreen,
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
        isError = isError,
        supportingText = supportingText,
        keyboardOptions = keyboardOptions,
        shape = shape,
        modifier = modifier.onSizeChanged { width = it.width }
    )
}

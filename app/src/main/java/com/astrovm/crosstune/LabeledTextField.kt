package com.astrovm.crosstune

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A text field with its [label] floating on its top edge, half above it. The label stays on one line, so
 * what's above the field only has to make room for one line of it; a label that wrapped, at the biggest
 * font in a narrow window, grew up over the row above. The screen reader still has all of it.
 * Material makes room above the field for the label at the plain font only, so the room grows with the font here.
 */
@Composable
internal fun LabeledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    isError: Boolean = false,
    supportingText: @Composable (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    shape: Shape = OutlinedTextFieldDefaults.shape
) {
    // The label floats in Material's small body text.
    val line = MaterialTheme.typography.bodySmall.lineHeight
    val room = with(LocalDensity.current) { labelRoom(line.toDp(), line.value.dp) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        enabled = enabled,
        singleLine = singleLine,
        isError = isError,
        supportingText = supportingText,
        keyboardOptions = keyboardOptions,
        shape = shape,
        modifier = modifier.padding(top = room)
    )
}

/**
 * How much more room the half of the label above its field needs than at the plain font: half of what a
 * line of it grew by, from [plain] to [scaled]. Nothing at the plain font, or under it, where Material's own is enough.
 */
internal fun labelRoom(scaled: Dp, plain: Dp): Dp = ((scaled - plain) / 2).coerceAtLeast(0.dp)

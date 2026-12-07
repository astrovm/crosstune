package com.astrovm.crosstune

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow

/**
 * A text field with its [label] floating on its top edge, half above it. Material makes room above the field
 * for one line of the label, but a label that wraps, at the biggest font in a narrow window, grows up over
 * the row above. So the label stays on one line, cut short where it doesn't fit; the screen reader still
 * has all of it. What a field looks like and takes is each screen's to say, so its modifier, keyboard and
 * shape are always given; the rest are as most fields have them.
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
        modifier = modifier
    )
}

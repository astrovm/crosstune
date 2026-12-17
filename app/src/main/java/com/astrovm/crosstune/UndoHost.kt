package com.astrovm.crosstune

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/**
 * The 72 dp the page keeps over Play all has to fit the offer even with a large font. A long Undo
 * (Rückgängig) can otherwise take the entire width, leaving no message or pushing both off the top.
 * Keep half the row for the message, and fit each text separately. The host still times the offer.
 */
@Composable
internal fun UndoHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        Surface(
            modifier = Modifier.widthIn(max = 600.dp).padding(8.dp),
            shape = SnackbarDefaults.shape,
            color = SnackbarDefaults.color,
            contentColor = SnackbarDefaults.contentColor,
            shadowElevation = 6.dp
        ) {
            BoxWithConstraints(Modifier.padding(start = 12.dp, end = 4.dp)) {
                val buttonWidth = maxWidth / 2
                Row(Modifier.heightIn(max = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    UndoText(data.visuals.message, MaterialTheme.typography.bodyMedium, Modifier.weight(1f))
                    TextButton(
                        onClick = data::performAction,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp, maxWidth = buttonWidth),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
                    ) {
                        UndoText(stringResource(R.string.undo_button), MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun UndoText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val floor = with(LocalDensity.current) { 10.dp.toSp() }
    BoxWithConstraints(modifier) {
        // A word can still be split across two lines that fit. Measure with the same word
        // boundaries as Settings and give the reader the original characters at those breaks.
        val (label, fitted) = remember(text, style, constraints, measurer, floor) {
            val measured = joinValueWords(text)
            val look = style.copy(lineHeight = 1.2.em)
            fun atSize(sized: TextStyle) =
                valueAtBreaks(text, measured, measurer.measure(measured, sized, constraints = constraints))
            val size = largestSizeDownTo(look, floor) { sized ->
                val lines = measurer.measure(atSize(sized), sized, constraints = constraints)
                !lines.hasVisualOverflow && endsAtWords(text, (0 until lines.lineCount - 1).map { lines.getLineEnd(it, visibleEnd = true) })
            }
            val chosen = look.copy(fontSize = size)
            atSize(chosen) to chosen
        }
        Text(label, style = fitted)
    }
}

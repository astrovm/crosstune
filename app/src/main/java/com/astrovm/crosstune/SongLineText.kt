package com.astrovm.crosstune

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

/** A line of lyrics or its translation. Plain text can take the usual fast path unless it needs word breaks. */
@Composable
@NonRestartableComposable
internal fun SongLineText(
    text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
    minLines: Int = 1, maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip
) {
    if (needsKoreanBreaks(text)) {
        KoreanLine(AnnotatedString(text), style, maxLines) { broken ->
            Text(broken, style = style, modifier = modifier, color = color, minLines = minLines, maxLines = maxLines, overflow = overflow)
        }
    } else {
        Text(text, style = style, modifier = modifier, color = color, minLines = minLines, maxLines = maxLines, overflow = overflow)
    }
}

/** Word taps, chords and readings are all placed by offsets in the original line. */
@Composable
@NonRestartableComposable
internal fun SongLineText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    onTextLayout: (TextLayoutResult) -> Unit = {}
) {
    if (needsKoreanBreaks(text.text)) {
        KoreanLine(text, style, Int.MAX_VALUE) { broken ->
            Text(broken, style = style, modifier = modifier, color = color, onTextLayout = onTextLayout)
        }
    } else {
        Text(text, style = style, modifier = modifier, color = color, onTextLayout = onTextLayout)
    }
}

@Composable
@NonRestartableComposable
private fun KoreanLine(text: AnnotatedString, style: TextStyle, maxLines: Int, content: @Composable (AnnotatedString) -> Unit) {
    val draw: @Composable () -> Unit = {
        val width = lineRoom
        val measurer = rememberTextMeasurer()
        val broken = remember(text, style, width, measurer, maxLines) {
            val joined = forWordBreaks(text)
            // Leave the rest in the last visible paragraph so Text can show the player's ellipsis.
            val lines = measurer.measure(joined, style, maxLines = maxLines, constraints = Constraints(maxWidth = width))
            valueAtBreaks(text, joined.text, lines)
        }
        content(broken)
    }
    // The lyrics list already supplies the width for fitting type. Practice cards use their own width.
    if (lineRoom == Constraints.Infinity) LineRoom(Modifier, Alignment.TopStart, draw) else draw()
}

/** Measure with the same letter spacing that makes room for readings. Only the measurement has word joiners. */
internal fun forWordBreaks(text: AnnotatedString): AnnotatedString {
    val joined = joinValueWords(text.text)
    if (text.spanStyles.isEmpty()) return AnnotatedString(joined)
    val offsets = IntArray(text.length + 1)
    for (i in text.indices) {
        val at = joined.indexOf(text[i], offsets[i])
        offsets[i] = at
        offsets[i + 1] = at + 1
    }
    return buildAnnotatedString {
        append(joined)
        for (span in text.spanStyles) addStyle(span.item, offsets[span.start], offsets[span.end])
    }
}

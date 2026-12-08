package com.astrovm.crosstune

import android.os.Build
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A setting's [label] with what it's set to, [value], beside it on the right, or under it once the
 * two no longer fit side by side: at a big font or in a long language, the label keeps half the row
 * or all it needs, and never less than its longest word, so it's never squeezed to a word, or part of
 * one, a line beside a long value.
 */
@Composable
internal fun LabelAndValue(label: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, value: @Composable () -> Unit) {
    Layout(contents = listOf(label, value), modifier = modifier, measurePolicy = LabelAndValuePolicy(gap))
}

private class LabelAndValuePolicy(private val gap: Dp) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val label = measurables[0].single()
        val value = measurables[1].single()
        val space = gap.roundToPx()
        // Asked how tall it is at no width in particular, it's side by side.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else label.maxIntrinsicWidth(Constraints.Infinity) + space + value.maxIntrinsicWidth(Constraints.Infinity)
        val valueWidth = value.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(width)
        // Half the row, or less if it needs less, but never less than its longest word.
        val labelNeeds = maxOf(minOf(label.maxIntrinsicWidth(Constraints.Infinity), width / 2), label.minIntrinsicWidth(Constraints.Infinity))
        if (valueWidth + space + labelNeeds <= width) {
            val shown = value.measure(Constraints(maxWidth = valueWidth))
            val labelWidth = width - shown.width - space
            val named = label.measure(Constraints(minWidth = labelWidth, maxWidth = labelWidth))
            val height = maxOf(named.height, shown.height).coerceAtLeast(constraints.minHeight)
            return layout(width, height) {
                named.placeRelative(0, (height - named.height) / 2)
                shown.placeRelative(width - shown.width, (height - shown.height) / 2)
            }
        }
        val named = label.measure(Constraints(maxWidth = width))
        val shown = value.measure(Constraints(maxWidth = width))
        val below = STACKED_GAP.roundToPx()
        return layout(width, (named.height + below + shown.height).coerceAtLeast(constraints.minHeight)) {
            named.placeRelative(0, 0)
            shown.placeRelative(0, named.height + below)
        }
    }

    // Narrowest stacked, widest side by side.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        maxOf(measurables[0].single().minIntrinsicWidth(height), measurables[1].single().maxIntrinsicWidth(height))

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[0].single().maxIntrinsicWidth(height) + gap.roundToPx() + measurables[1].single().maxIntrinsicWidth(height)
}

/**
 * A [LabelAndValue]'s value: its [mark] if it has one, its [words] and its [chevron] in a row, the mark and the chevron measured first, so
 * the words get what they leave of the row: [words] is handed that room, in pixels, and as many lines as it needs keep the chevron after
 * them. [oneLine] is how wide the words are on a line, for a row that is asked how wide it would like to be. It reads only what it's
 * handed, so it's never recomposed alone.
 */
@NonRestartableComposable
@Composable
internal fun MarkedValue(oneLine: Int, mark: (@Composable () -> Unit)?, chevron: @Composable () -> Unit, words: @Composable (room: Int) -> Unit) {
    Layout(contents = listOf(mark ?: {}, chevron, { BoxWithConstraints { words(constraints.maxWidth) } }), measurePolicy = MarkedValuePolicy(oneLine))
}

private class MarkedValuePolicy(private val oneLine: Int) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val mark = measurables[0].firstOrNull()?.measure(Constraints())
        val chevron = measurables[1].single().measure(Constraints())
        val taken = (mark?.width ?: 0) + chevron.width
        val words = measurables[2].single().measure(Constraints(maxWidth = if (constraints.hasBoundedWidth) (constraints.maxWidth - taken).coerceAtLeast(0) else Constraints.Infinity))
        val height = maxOf(mark?.height ?: 0, chevron.height, words.height).coerceAtLeast(constraints.minHeight)
        return layout((taken + words.width).coerceIn(constraints.minWidth, constraints.maxWidth), height) {
            mark?.placeRelative(0, Alignment.CenterVertically.align(mark.height, height))
            words.placeRelative(mark?.width ?: 0, Alignment.CenterVertically.align(words.height, height))
            chevron.placeRelative((mark?.width ?: 0) + words.width, Alignment.CenterVertically.align(chevron.height, height))
        }
    }

    // The narrowest it can be is as wide as it is on a line: how the words wrap is only known once they are measured in a room, so no parent is
    // told they can, and none asks (a row beside its name measures the widest; a row under it hands the room).
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int = maxIntrinsicWidth(measurables, height)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        (measurables[0].firstOrNull()?.maxIntrinsicWidth(height) ?: 0) + measurables[1].single().maxIntrinsicWidth(height) + oneLine
}

/** A value in the largest size that keeps its words whole. Screen readers get the original text, not its layout hints. */
@Composable
internal fun FittedValueText(value: String, style: TextStyle, room: Int) {
    val drawn = remember(value) { if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) joinValueWords(value) else value }
    val spoken = if (drawn == value) Modifier else Modifier.semantics { text = AnnotatedString(value) }
    Text(
        text = drawn,
        style = rememberValueStyle(drawn, style, room),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag(MENU_VALUE_TAG).then(spoken)
    )
}

/** Between a label and the value under it. */
private val STACKED_GAP = 2.dp

/**
 * A [LabelAndValue] label's words. Android keeps "Song-Probleme" on one line unless words may be
 * hyphenated, so a label broke inside it at a big font; and a word wider than the whole row, as
 * "automáticamente" at the biggest, is hyphenated rather than cut at its last letter that fits.
 */
@Composable
internal fun LabelText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    Text(text = text, style = style.copy(hyphens = Hyphens.Auto), modifier = modifier)
}

/**
 * An icon, or a step's number, [lead], with its [words] beside it; or the icon over the words where a
 * word of theirs wouldn't fit beside it, as at the biggest font, so no word is broken to make room.
 * Kept [whole], the words go under the icon unless all of them fit beside it on one line, as a button's
 * one word, which a line break would split, can't be broken into lines like a sentence can; and under it,
 * they're both in the middle, as a button's are.
 */
@Composable
internal fun LeadAndWords(lead: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, top: Boolean = false, whole: Boolean = false, words: @Composable () -> Unit) {
    Layout(contents = listOf(lead, words), modifier = modifier, measurePolicy = LeadAndWordsPolicy(gap, top, whole))
}

/** Beside the words, the icon is in the middle of them, or at their [top] where more goes under them. */
private class LeadAndWordsPolicy(private val gap: Dp, private val top: Boolean, private val whole: Boolean) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val icon = measurables[0].single()
        val text = measurables[1].single()
        val space = gap.roundToPx()
        // Asked how tall it is at no width in particular, it's side by side.
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else icon.maxIntrinsicWidth(Constraints.Infinity) + space + text.maxIntrinsicWidth(Constraints.Infinity)
        val shown = icon.measure(Constraints(maxWidth = width))
        val needs = if (whole) text.maxIntrinsicWidth(Constraints.Infinity) else text.minIntrinsicWidth(Constraints.Infinity)
        if (shown.width + space + needs <= width) {
            val said = text.measure(Constraints(maxWidth = width - shown.width - space))
            val height = maxOf(shown.height, said.height).coerceAtLeast(constraints.minHeight)
            return layout((shown.width + space + said.width).coerceIn(constraints.minWidth, width), height) {
                shown.placeRelative(0, if (top) 0 else (height - shown.height) / 2)
                said.placeRelative(shown.width + space, if (top) 0 else (height - said.height) / 2)
            }
        }
        val said = text.measure(Constraints(maxWidth = width))
        val below = STACKED_GAP.roundToPx()
        val wide = maxOf(shown.width, said.width).coerceIn(constraints.minWidth, width)
        // A button's one word, kept whole, is in the middle under its icon, as the button centres the word's lines;
        // a row's words start under their icon, at the row's start.
        return layout(wide, (shown.height + below + said.height).coerceAtLeast(constraints.minHeight)) {
            shown.placeRelative(if (whole) (wide - shown.width) / 2 else 0, 0)
            said.placeRelative(if (whole) (wide - said.width) / 2 else 0, shown.height + below)
        }
    }

    // Narrowest with the icon over the words, widest beside them.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        maxOf(measurables[0].single().maxIntrinsicWidth(height), measurables[1].single().minIntrinsicWidth(height))

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[0].single().maxIntrinsicWidth(height) + gap.roundToPx() + measurables[1].single().maxIntrinsicWidth(height)
}

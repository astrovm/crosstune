package com.astrovm.crosstune

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/**
 * The buttons under a form in settings: Cancel, and the form's main action, filled, with its [icon] and
 * one word, [label]. Laid out by [SideBySideOrStacked], so at the biggest font in a narrow window neither
 * is pushed out of the card or squeezed to nothing, with no word to see or for the screen reader to say.
 * The icon goes over the word where the word wouldn't fit beside it on one line, and a word wider than its
 * whole button is broken with a hyphen, its lines centred.
 */
@Composable
internal fun FormButtons(@DrawableRes icon: Int, label: String, onClick: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    SideBySideOrStacked(
        first = { TextButton(onClick = onCancel) { LabelText(stringResource(R.string.cancel_button), LocalTextStyle.current.copy(textAlign = TextAlign.Center)) } },
        modifier = modifier
    ) {
        Button(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            LeadAndWords(lead = { AppIcon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize)) }, gap = ButtonDefaults.IconSpacing, whole = true) {
                LabelText(label, LocalTextStyle.current.copy(textAlign = TextAlign.Center))
            }
        }
    }
}

/**
 * [first] and then [second] side by side at the end of the row, while both fit at the width they ask for;
 * where they don't, [second], the main one, over [first], each the row's whole width. Asked for no width
 * in particular, they're side by side.
 */
@Composable
internal fun SideBySideOrStacked(first: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = FORM_BUTTONS_GAP, second: @Composable () -> Unit) {
    Layout(contents = listOf(first, second), modifier = modifier.fillMaxWidth(), measurePolicy = SideBySideOrStackedPolicy(gap))
}

private class SideBySideOrStackedPolicy(private val gap: Dp) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val first = measurables[0].single()
        val second = measurables[1].single()
        val space = gap.roundToPx()
        val firstWide = first.maxIntrinsicWidth(Constraints.Infinity)
        val secondWide = second.maxIntrinsicWidth(Constraints.Infinity)
        if (firstWide + space + secondWide <= constraints.maxWidth) {
            val start = first.measure(Constraints(maxWidth = firstWide))
            val end = second.measure(Constraints(maxWidth = secondWide))
            val width = constraints.constrainWidth(start.width + space + end.width)
            val height = constraints.constrainHeight(maxOf(start.height, end.height))
            // Placed in the order they're seen, as that's the order a screen reader reads them in.
            return layout(width, height) {
                start.placeRelative(width - end.width - space - start.width, (height - start.height) / 2)
                end.placeRelative(width - end.width, (height - end.height) / 2)
            }
        }
        val width = constraints.maxWidth
        val top = second.measure(Constraints.fixedWidth(width))
        val under = first.measure(Constraints.fixedWidth(width))
        return layout(width, constraints.constrainHeight(top.height + space + under.height)) {
            top.placeRelative(0, 0)
            under.placeRelative(0, top.height + space)
        }
    }
}

/** Between a form's buttons, side by side or one over the other. */
private val FORM_BUTTONS_GAP = 4.dp

/**
 * On a TV, up and down take the remote out of a one-line field to what's over or under it, whatever sends
 * the keys; a field would keep them to move its cursor, and the remote couldn't leave it. [focus] is null
 * elsewhere.
 */
internal fun Modifier.upAndDownLeave(focus: FocusManager?): Modifier = if (focus == null) this else onPreviewKeyEvent { event ->
    val down = event.key == Key.DirectionDown
    if (!down && event.key != Key.DirectionUp) return@onPreviewKeyEvent false
    if (event.type == KeyEventType.KeyDown) focus.moveFocus(if (down) FocusDirection.Down else FocusDirection.Up)
    true
}

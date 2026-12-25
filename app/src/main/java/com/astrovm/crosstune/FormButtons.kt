package com.astrovm.crosstune

import androidx.annotation.DrawableRes
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The main action's icon, which has nothing to say to a screen reader, for tests to find it by. */ 
internal const val FORM_BUTTON_ICON_TAG = "form-button-icon" 

/** 
 * The buttons under a form in settings: Cancel, and the form's main action, filled, with its [icon] and 
 * one word, [label]. Laid out by [SideBySideOrStacked], so at the biggest font in a narrow window neither 
 * is pushed out of the card or squeezed to nothing, with no word to see or for the screen reader to say. 
 * The icon goes over the word where the word wouldn't fit beside it on one line, and a word wider than its 
 * whole button is broken with a hyphen, its lines centred. 
 */ 
@Composable 
internal fun FormButtons(@DrawableRes icon: Int, label: String, onClick: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) { 
    val main = remember { FocusRequester() } 
    SideBySideOrStacked( 
        first = { TextButton(onClick = onCancel) { LabelText(stringResource(R.string.cancel_button), LocalTextStyle.current.copy(textAlign = TextAlign.Center)) } }, 
        modifier = modifier 
            .focusProperties { 
                // A remote coming down from the form's fields lands on what the form is for, though Cancel is under them too. 
                onEnter = { if (requestedFocusDirection == FocusDirection.Down) main.requestFocus() } 
                // Left and right stay with the buttons, rather than jumping the remote up the page. 
                onExit = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange() } 
            } 
            .focusGroup() 
    ) { 
        Button(onClick = onClick, contentPadding = FORM_BUTTON_PADDING, modifier = Modifier.focusRequester(main)) { 
            LeadAndWords(lead = { AppIcon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize).testTag(FORM_BUTTON_ICON_TAG)) }, gap = ButtonDefaults.IconSpacing, whole = true) { 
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

/** 
 * Around the main action's icon and word: as much on each side, so an icon over the word is in the button's 
 * middle, and as much in all as Material's for a button with an icon, 16 and 24, so it's as wide. 
 */ 
private val FORM_BUTTON_PADDING = PaddingValues(horizontal = 20.dp, vertical = ButtonDefaults.ButtonWithIconContentPadding.calculateTopPadding()) 

/** Between a form's buttons, side by side or one over the other. */ 
private val FORM_BUTTONS_GAP = 4.dp 

/** 
 * A form in settings: its fields, and its [FormButtons] under them. While one of its fields is typed in, 
 * the page shows that field and all under it over the keyboard, rather than the field alone, with its 
 * buttons under the keyboard; again as the keyboard changes, and as the form grows, as when an error 
 * shows under a field. An error that shows with nothing typed in shows too, as it can push the buttons 
 * off the page; but then the keyboard changing leaves the page where it's scrolled to. 
 */ 
@OptIn(ExperimentalLayoutApi::class) 
@Composable 
internal fun Form(content: @Composable FormInView.() -> Unit) { 
    val inView = remember { FormInView() } 
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) 
    // A TV keyboard can take room on the page without changing its reported height. 
    LaunchedEffect(inView.typedIn, keyboard, WindowInsets.isImeVisible, inView.tall) { inView.show() } 
    FormColumn( 
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp).then(inView.frame), 
        verticalArrangement = Arrangement.Top 
    ) { 
        inView.content() 
    } 
} 

/** Where a [Form] is, and which of its fields is typed in and where. */ 
@Stable 
internal class FormInView { 
    private val requester = BringIntoViewRequester() 
    private var form: LayoutCoordinates? = null 
    private val fields = mutableMapOf<Int, LayoutCoordinates>() 
    private val problems = mutableMapOf<Int, LayoutCoordinates>() 

    /** How tall the form was when a show last finished, so an error shown with nothing typed in shows once, as it appears. */ 
    private var shownAt = 0

    /** The field typed in, by its place in the form. */
    var typedIn by mutableStateOf<Int?>(null)
        private set

    /** How tall the form is, in pixels. */
    var tall by mutableIntStateOf(0)
        private set

    internal val frame = Modifier.bringIntoViewRequester(requester).onGloballyPositioned { form = it; tall = it.size.height }

    /** On the form's field at [place]. */
    fun Modifier.field(place: Int): Modifier = onGloballyPositioned { fields[place] = it }
        .onFocusChanged { if (it.isFocused) typedIn = place else if (typedIn == place) typedIn = null }

    /** On what's wrong under the form's field at [place], shown only while it's wrong. */
    fun Modifier.problem(place: Int): Modifier = onGloballyPositioned { problems[place] = it }

    /**
     * Shows the field typed in, or else the one with an error as the error appears, and what's under it.
     * Compose shows the biggest of these that fits over the keyboard, then lines up the bigger ones by their
     * top, so at the biggest font in a narrow window, from the most room to the least:
     * - the field, its error and the buttons;
     * - the error and the buttons, under as much of the field as fits;
     * - the error at the page's top, and as much of the buttons as fits under it: the main action first,
     *   as it's on top when they're one over the other;
     * - with less room than the error's line, the error's top at the page's top, and the rest of it and
     *   the buttons under the keyboard, so it reads from its start.
     * Without the error's top asked for on its own, a part bigger than the page that already covers it
     * isn't moved, and an error over the page's top stayed cut off. With no error, typing keeps the field's cursor in sight,
     * as the field itself asks.
     */
    internal suspend fun show() {
        val whole = form ?: return
        val height = whole.size.height
        val grew = height != shownAt
        // The first error in the form, as two could show in either order.
        val wrong = problems.toSortedMap().entries.firstOrNull { it.value.isAttached }
        val field = (typedIn ?: wrong?.key?.takeIf { grew })?.let(fields::get) ?: return
        fun topOf(part: LayoutCoordinates) = whole.localPositionOf(part, Offset.Zero).y
        fun from(top: Float, foot: Float = whole.size.height.toFloat()) = Rect(0f, top, whole.size.width.toFloat(), foot)
        coroutineScope {
            launch { requester.bringIntoView(from(topOf(field))) }
            if (wrong != null) {
                val top = topOf(wrong.value)
                // Each inside the one before, so Compose keeps them all and shows the biggest that fits. The
                // last, the error's top edge, always fits, so the error reads from its start, however little shows.
                launch { requester.bringIntoView(from(top)) }
                launch { requester.bringIntoView(from(top, top)) }
            }
        }
        // Only once shown: a show stopped by the next keyboard frame is tried again, as the form still grew.
        shownAt = height
    }
}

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

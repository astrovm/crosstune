package com.astrovm.crosstune

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/** The scrolling page a form is on, for how much room it shows the form in; null where no page is known to scroll it. */
internal val LocalFormPage = staticCompositionLocalOf<ScrollState?> { null }

/**
 * A [Column] for a form with fields and buttons under them. Whenever something in it asks the page to show it,
 * as a field does for its cursor with each letter typed, the page is asked to show the form under it too: the
 * cursor's line, an error under the field and the buttons, so none of them end up under the keyboard where
 * they fit over it together. Where they don't all fit in the page, only what asked is shown, as without this.
 * It only hands its parts to a [Column], so it has no scope of its own to restart: the caller's does.
 */
@Composable
@NonRestartableComposable
internal fun FormColumn(modifier: Modifier, verticalArrangement: Arrangement.Vertical, content: @Composable ColumnScope.() -> Unit) {
    // Outside the caller's modifier, so what's asked for is in the form's own space, with its padding.
    Column(modifier = Modifier.then(FormToItsFoot(LocalFormPage.current)).then(modifier), verticalArrangement = verticalArrangement, content = content)
}

private data class FormToItsFoot(private val page: ScrollState?) : ModifierNodeElement<FormToItsFootNode>() {
    override fun create() = FormToItsFootNode(page)

    override fun update(node: FormToItsFootNode) {
        node.at(page)
    }
}

/**
 * Passes what in the form asks to be shown up to the page, made bigger, from the top of the part of the form that asked
 * to the form's foot, while that fits in the page; where it doesn't, or no page is known, as it is, as without this.
 * The part is taken from the outside of what's around it, so a field's label over its box is in sight with it, and from
 * the next one in where the caller's own gap over it makes the foot too tall: the gap is dropped only where it must be.
 * Asking for the bigger one only where it fits matters, as the page shows an ask that's too big for it anyway when it's
 * the only one it keeps, which it is where what asked is already in sight, and that would take the field's own top out
 * of sight. When the form grows taller in layout while focused (as when typing clears a shorter error to restore a taller
 * hint, an error appears, or a multiline field adds a line), the foot is asked for again after layout, and followed while
 * it remains clipped by animated ancestors or the page viewport, until it reaches sight, shrinks, or the user scrolls away.
 */
private class FormToItsFootNode(private var page: ScrollState?) :
    Modifier.Node(),
    BringIntoViewModifierNode,
    LayoutAwareModifierNode,
    FocusEventModifierNode {
    private lateinit var form: LayoutCoordinates
    private var height = 0
    private var scroll = 0
    private var scrolling = 0
    private var hasFocus = false
    private var awaitingFoot = false
    private var active: LayoutCoordinates? = null
    private var footJob: Job? = null

    override fun onFocusEvent(focusState: FocusState) {
        hasFocus = focusState.hasFocus
        if (!hasFocus) {
            active = null
            resetGrowth()
        }
    }

    override fun onDetach() {
        // Compose cancels coroutineScope on detach; clear state and references in case the node is reused.
        awaitingFoot = false
        footJob = null
        active = null
        hasFocus = false
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        val newHeight = coordinates.size.height
        val newScroll = page?.value ?: 0
        val heightDelta = newHeight - height
        val away = scrolledAway()
        form = coordinates
        height = newHeight
        scroll = newScroll
        val child = activeChild
        if (heightDelta < 0) {
            resetGrowth()
            return
        }
        if (child == null) {
            awaitingFoot = false
            return
        }
        if (heightDelta > 0) {
            awaitingFoot = true
        } else if (away) {
            resetGrowth()
            return
        }
        if (awaitingFoot) followFoot(child)
    }

    private val activeChild get() = active?.takeIf { it.isAttached }

    private val ownScroll get() = scrolling > 0 || footJob?.isActive == true

    private fun scrolledAway(): Boolean {
        val externalScroll = page?.isScrollInProgress == true && !ownScroll
        val newScroll = page?.value ?: 0
        val newMax = page?.maxValue ?: 0
        val up = newScroll < scroll && newScroll < newMax
        return externalScroll || up
    }

    private fun followFoot(child: LayoutCoordinates) {
        if (!footClipped()) {
            resetGrowth()
        } else if (!ownScroll) {
            showFoot(child)
        }
    }

    private fun resumeFoot(cancelled: Boolean) {
        val child = activeChild
        if (child == null || (!cancelled && scrolledAway())) {
            resetGrowth()
        } else {
            followFoot(child)
        }
    }

    /** On the page the form is on now. */
    fun at(page: ScrollState?) {
        this.page = page
        resetGrowth()
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        // Asked again as the page scrolls and the form changes, as an error shows or goes. A child that has gone
        // since is answered with what it asked last, where it was, so the page finishes that one: no rectangle is
        // what Compose reads as the form's whole while the form is there, which would take the page to the form's
        // top. A child is laid out before it asks, so there is always a last one by then.
        val inForm = childCoordinates.partsOf(form).isNotEmpty()
        cancelFootJob()
        if (hasFocus && inForm) active = childCoordinates
        var last: Rect? = null
        try {
            scrollTo {
                // A rectangle for a child that is gone is read in its own space, which is gone too.
                val bounds = childCoordinates.takeIf { it.isAttached }?.let { boundsProvider() }
                if (bounds == null) {
                    last
                } else {
                    val asked = Rect(form.localPositionOf(childCoordinates, bounds.topLeft), bounds.size)
                    (foot(childCoordinates, asked.top) ?: asked).also { last = it }
                }
            }
            if (awaitingFoot) resumeFoot(cancelled = false)
        } catch (e: CancellationException) {
            if (inForm) awaitingFoot = false else if (awaitingFoot) resumeFoot(cancelled = true)
            throw e
        }
    }

    private suspend fun scrollTo(bounds: () -> Rect?) {
        scrolling++
        try {
            bringIntoView(bounds)
        } finally {
            scrolling--
        }
    }

    private fun cancelFootJob() {
        footJob?.cancel()
        footJob = null
    }

    private fun resetGrowth() {
        awaitingFoot = false
        cancelFootJob()
    }

    private fun footClipped(): Boolean {
        val bounds = form.boundsInRoot()
        if (bounds.isEmpty) return false
        return bounds.bottom + 0.5f < form.localToRoot(Offset(0f, form.size.height.toFloat())).y
    }

    private fun boundsOf(child: LayoutCoordinates) = Rect(form.localPositionOf(child, Offset.Zero), child.size.toSize())

    private fun showFoot(child: LayoutCoordinates) {
        val initial = foot(child)
        if (initial == null) {
            awaitingFoot = false
            return
        }
        coroutineScope.launchKept({ footJob = it }) {
            bringIntoView {
                if (!child.isAttached) initial else foot(child) ?: boundsOf(child).also { awaitingFoot = false }
            }
        }
    }

    /** From the outermost part of the form around [child] that fits the page down to the form's foot, or null if none fits. */
    private fun foot(child: LayoutCoordinates, askedTop: Float = Float.POSITIVE_INFINITY): Rect? {
        val top = child.partsOf(form).map { minOf(askedTop, form.localPositionOf(it, Offset.Zero).y) }
            .firstOrNull { form.size.height - it <= (page?.viewportSize ?: 0) }
            ?: return null
        return Rect(0f, top, form.size.width.toFloat(), form.size.height.toFloat())
    }
}

/**
 * The part of the form [this] is in, from the outside of what's around it in: the layout set straight in the form's
 * column, then the padding and the rest around what's in it, as a field's own padding for its label is. None, where
 * [this] is not in a part of the form, as when the form itself asks.
 */
private fun LayoutCoordinates.partsOf(form: LayoutCoordinates): List<LayoutCoordinates> {
    // What's in the column has the column's inside for a parent, and so has all that's around it in the same layout.
    fun inColumn(coordinates: LayoutCoordinates) = coordinates.parentLayoutCoordinates?.parentLayoutCoordinates == form.parentLayoutCoordinates
    val layout = generateSequence(this) { it.parentLayoutCoordinates }.firstOrNull(::inColumn)
    // No layout, no parts: a sequence with nothing to start from is empty.
    return generateSequence(layout) { it.parentCoordinates }.takeWhile(::inColumn).toList().asReversed()
}

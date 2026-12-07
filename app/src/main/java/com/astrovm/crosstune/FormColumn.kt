package com.astrovm.crosstune

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView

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
 * Passes what in the form asks to be shown up to the page, made bigger, from the top of what asked to the form's foot,
 * while that fits in the page; where it doesn't, or no page is known, as it is, as without this. Asking for the
 * bigger one only where it fits matters, as the page shows an ask that's too big for it anyway when it's the only one
 * it keeps, which it is where what asked is already in sight, and that would take the field's own top out of sight.
 */
private class FormToItsFootNode(private var page: ScrollState?) : Modifier.Node(), BringIntoViewModifierNode, LayoutAwareModifierNode {
    private lateinit var form: LayoutCoordinates

    override fun onPlaced(coordinates: LayoutCoordinates) {
        form = coordinates
    }

    /** On the page the form is on now. */
    fun at(page: ScrollState?) {
        this.page = page
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        // Asked again as the page scrolls and the form changes, as an error shows or goes. A child that has gone
        // since is answered with what it asked last, where it was, so the page finishes that one: no rectangle is
        // what Compose reads as the form's whole while the form is there, which would take the page to the form's
        // top. A child is laid out before it asks, so there is always a last one by then.
        var last: Rect? = null
        bringIntoView {
            val bounds = childCoordinates.takeIf { it.isAttached }?.let { boundsProvider() }
            if (bounds == null) {
                last
            } else {
                val asked = Rect(form.localPositionOf(childCoordinates, bounds.topLeft), bounds.size)
                // From the top of the part of the form that asked, not of its line or of the box inside it that asked,
                // so a field is in sight whole, its label over the box too, with what's under it.
                val part = childCoordinates.partOf(form)
                val foot = Rect(0f, minOf(asked.top, form.localPositionOf(part, Offset.Zero).y), form.size.width.toFloat(), form.size.height.toFloat())
                (if (foot.height <= (page?.viewportSize ?: 0)) foot else asked).also { last = it }
            }
        }
    }
}

/**
 * The part of the form [this] is in: the layout set straight in the form's column, taken from the outside of what's
 * around it, as a field's own padding for its label is, not from what inside it asked.
 */
private fun LayoutCoordinates.partOf(form: LayoutCoordinates): LayoutCoordinates {
    // What's in the column has the column's inside for a parent, and so has all that's around it in the same layout.
    fun inColumn(coordinates: LayoutCoordinates) = coordinates.parentLayoutCoordinates?.parentLayoutCoordinates == form.parentLayoutCoordinates
    val layout = generateSequence(this) { it.parentLayoutCoordinates }.first(::inColumn)
    return generateSequence(layout) { it.parentCoordinates }.takeWhile(::inColumn).last()
}

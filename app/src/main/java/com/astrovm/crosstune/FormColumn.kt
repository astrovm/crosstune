package com.astrovm.crosstune

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A [Column] for a form with fields and buttons under them. Whenever something in it asks the page to show it,
 * as a field does for its cursor with each letter typed, the page is asked to show the form under it too: the
 * cursor's line, an error under the field and the buttons, so none of them end up under the keyboard where
 * they fit over it together. The page shows the most that fits, and the cursor first: where they don't all fit,
 * as at the biggest font in a short window, what's typed stays in sight.
 */
@Composable
internal fun FormColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // Outside the caller's modifier, so what's asked for is in the form's own space, with its padding.
    Column(modifier = Modifier.then(FormToItsFoot).then(modifier), content = content)
}

private data object FormToItsFoot : ModifierNodeElement<FormToItsFootNode>() {
    // Always equal to itself, so Compose keeps the node and never updates it, and no test can run an update with nothing in it.
    override fun create() = FormToItsFootNode(); override fun update(node: FormToItsFootNode) = Unit
}

/**
 * Passes what in the form asks to be shown up to the page as it is, and beside it a bigger ask, from where that
 * starts to the form's foot. The page keeps the asks that hold the first one, from the smallest to the biggest,
 * and shows the biggest of them that fits.
 */
private class FormToItsFootNode : Modifier.Node(), BringIntoViewModifierNode, LayoutAwareModifierNode {
    private var form: LayoutCoordinates? = null

    override fun onPlaced(coordinates: LayoutCoordinates) {
        form = coordinates
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        // Asked again as the form changes, as an error shows or goes, and either end can be gone by then.
        fun part(toFoot: Boolean): Rect? {
            val whole = form?.takeIf { it.isAttached } ?: return null
            val child = childCoordinates.takeIf { it.isAttached } ?: return null
            val bounds = boundsProvider() ?: return null
            val start = whole.localPositionOf(child, bounds.topLeft)
            return if (toFoot) Rect(0f, start.y, whole.size.width.toFloat(), whole.size.height.toFloat()) else Rect(start, bounds.size)
        }
        coroutineScope {
            launch { bringIntoView { part(toFoot = false) } }
            launch { bringIntoView { part(toFoot = true) } }
        }
    }
}

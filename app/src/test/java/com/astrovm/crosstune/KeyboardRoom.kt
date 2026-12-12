package com.astrovm.crosstune

import android.view.View
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertTrue

/** The status bar the tests of the keyboard's room put over the screen. */
internal val STATUS_BAR = 24.dp

/**
 * A keyboard over what [rule] shows in [view], and whether a field shows whole over it: for the tests of the room
 * the keyboard leaves (Issue #1530).
 */
internal class KeyboardRoom(private val rule: ComposeTestRule, private val view: () -> View) {

    /** The keyboard, [tall] pixels over the foot of the window, or gone at 0, under a 24 dp status bar. */
    fun keyboardPx(tall: Int) {
        val bar = with(rule.density) { STATUS_BAR.roundToPx() }
        rule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view(),
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, bar, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, tall))
                    .setVisible(WindowInsetsCompat.Type.ime(), tall > 0)
                    .build()
            )
        }
        rule.waitForIdle()
    }

    fun keyboard(tall: Dp) = keyboardPx(with(rule.density) { tall.roundToPx() })

    fun windowFoot() = rule.onRoot().getUnclippedBoundsInRoot().bottom

    /** How tall what [field] matches is, before the keyboard: shown, it's as tall, not squashed. */
    fun heightOf(field: SemanticsMatcher) = rule.onNode(field).getUnclippedBoundsInRoot().height

    /**
     * Whether what [field] matches shows whole, as tall as [height]: inside each thing that scrolls it, which cuts off
     * what's past its edges, as the page under its top bar or a dialog over the keyboard, and over the keyboard, [tall].
     */
    fun shows(field: SemanticsMatcher, tall: Dp, height: Dp): Boolean {
        val bounds = shown(field)
        val scrollers = rule.onAllNodes(hasScrollAction() and hasAnyDescendant(field))
        val shownIn = List(scrollers.fetchSemanticsNodes().size) { scrollers[it].getUnclippedBoundsInRoot() }
        val top = shownIn.maxOfOrNull { it.top } ?: 0.dp
        val foot = minOf(windowFoot() - tall, shownIn.minOfOrNull { it.bottom } ?: windowFoot())
        return bounds.top >= top - 0.5.dp && bounds.bottom <= foot + 0.5.dp && (bounds.height - height).value in -0.5f..0.5f
    }

    /**
     * Where what [field] matches shows, cut by what it's in, as what scrolls it: a part scrolled out of sight is left out,
     * so a field out of sight is 0 dp tall.
     */
    private fun shown(field: SemanticsMatcher): DpRect {
        val bounds = rule.onNode(field).fetchSemanticsNode().boundsInRoot
        return with(rule.density) { DpRect(bounds.left.toDp(), bounds.top.toDp(), bounds.right.toDp(), bounds.bottom.toDp()) }
    }

    /** [shows], with what's wrong said. */
    fun assertShows(what: String, field: SemanticsMatcher, tall: Dp, height: Dp) =
        assertTrue("$what shown at ${shown(field)}, laid out at ${rule.onNode(field).getUnclippedBoundsInRoot()}, $height tall before, not whole over the keyboard", shows(field, tall, height))
}

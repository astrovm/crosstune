package com.astrovm.crosstune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** A field's label is drawn whole: no line of it cut short or off, and every line of it on the screen. */
internal fun SemanticsNodeInteractionsProvider.assertLabelWhole(text: String) {
    val node = onNodeWithText(text, useUnmergedTree = true)
    val layouts = mutableListOf<TextLayoutResult>()
    node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
    val layout = layouts.single()
    assertFalse("\"$text\" is cut short", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
    assertFalse("\"$text\" is cut off", layout.didOverflowHeight || layout.multiParagraph.height > layout.size.height + 0.5f)
    // Of the window it's in, which a dialog has of its own.
    val found = node.fetchSemanticsNode()
    val window = generateSequence(found) { it.parent }.last().size
    val words = found.boundsInRoot
    assertTrue("\"$text\" at $words is not all in its window $window", words.left >= 0f && words.top >= 0f && words.right <= window.width && words.bottom <= window.height)
}

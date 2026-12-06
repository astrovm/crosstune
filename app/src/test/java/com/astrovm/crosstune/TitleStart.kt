package com.astrovm.crosstune

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.text.BreakIterator

/** How [node]'s text is laid out on the screen. */
internal fun SemanticsNodeInteraction.laidOutText(): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    return layouts.single()
}

/**
 * [node] shows [text] on one line, whole or cut after at least its first letter as a reader sees one, never as "…" alone. Android
 * says a line cut before its first letter is cut nowhere and counts it whole, so a line that's cut and counts the whole text shown
 * shows only "…".
 */
internal fun assertShowsItsStart(node: SemanticsNodeInteraction, text: String) {
    val layout = node.laidOutText()
    assertEquals("$text is on one line", 1, layout.lineCount)
    if (!layout.isLineEllipsized(0)) return
    val first = BreakIterator.getCharacterInstance().apply { setText(text) }.next()
    val shown = layout.getLineEnd(0, visibleEnd = true)
    assertTrue("$text shows ${text.take(shown)}… of its first letter ${text.take(first)}", shown in first until text.length)
}

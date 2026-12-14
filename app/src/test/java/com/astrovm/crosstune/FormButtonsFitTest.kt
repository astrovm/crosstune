package com.astrovm.crosstune

import android.app.Application
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The buttons under the forms in settings, Add under a new app or site and Save under a web frontend's
 * site, with Cancel beside them: at the biggest font in a narrow window each is whole inside its card,
 * side by side where they fit and one over the other where they don't; at a common size, side by side
 * at the card's end, as they always were.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Android 8 lays a button out otherwise than the newest does.
@Config(sdk = [26, 36])
class FormButtonsFitTest(private val language: String, private val widthDp: Int, private val fontScale: Float) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}dp x{2}")
        fun sizes(): List<Array<Any>> = listOf(
            arrayOf("en", 200, 2f),
            arrayOf("de", 200, 2f),
            arrayOf("ja", 200, 2f),
            // Room in the stacked Add for 追加 on one line, but not for its icon beside it as well.
            arrayOf("ja", 180, 2f),
            // Android 8 at a common width showed 追加 blank, with no name for the screen reader either.
            arrayOf("ja", 411, 2f),
            arrayOf("en", 411, 1f),
            arrayOf("de", 411, 1f),
            // Right to left, mirrored: Cancel on the right, read first; and in a narrow window at the biggest font.
            arrayOf("ar", 411, 1f),
            arrayOf("ar", 200, 2f)
        )
    }

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun string(id: Int, vararg args: Any) = app.getString(id, *args)

    /** Arabic, read right to left; Crosstune has no Arabic words, so its English ones show, laid out right to left. */
    private val rtl get() = language == "ar"

    private fun show(state: UiState, page: String) {
        RuntimeEnvironment.setQualifiers("$language-w${widthDp}dp-h900dp")
        RuntimeEnvironment.setFontScale(fontScale)
        composeRule.setContent { CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}, openSource = page) } }
        composeRule.waitForIdle()
    }

    private fun button(id: Int) = composeRule.onNode(hasText(string(id)) and hasClickAction())

    private fun label(id: Int) = composeRule.onNode(hasText(string(id)) and !hasClickAction(), useUnmergedTree = true)

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        check(fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
        return layouts.single()
    }

    private fun DpRect.inside(outer: DpRect) = left >= outer.left - 0.5.dp && right <= outer.right + 0.5.dp && top >= outer.top - 0.5.dp && bottom <= outer.bottom + 0.5.dp

    private fun DpRect.overlaps(other: DpRect) = Rect(left.value, top.value, right.value, bottom.value).overlaps(Rect(other.left.value, other.top.value, other.right.value, other.bottom.value))

    /** Where a node is and how big, whole: not cut to what the window or a scrolled page shows of it. */
    private fun SemanticsNodeInteraction.unclipped(): DpRect = with(composeRule.density) {
        val node = fetchSemanticsNode()
        val at = node.positionInRoot
        DpRect(at.x.toDp(), at.y.toDp(), (at.x + node.size.width).toDp(), (at.y + node.size.height).toDp())
    }

    /** Each of the two buttons, and every line of its word, whole in the card; side by side if they fit, else one over the other. */
    private fun checkButtons(main: Int, form: String) {
        // The size asked for is the one drawn at: Japanese at 411 dp is at font 2.0 too.
        val root = composeRule.onRoot().unclipped()
        assertEquals("window width", widthDp.toFloat(), (root.right - root.left).value, 0.5f)
        assertEquals("font scale", fontScale, composeRule.density.fontScale, 0.001f)
        // The form's first field, as wide as the form.
        val field = composeRule.onAllNodes(hasSetTextAction())[0].unclipped()
        // The card: the page's margins, 16 on each side, and down from the form's fields, however far the page scrolls.
        val card = DpRect(root.left + 16.dp, field.bottom, root.right - 16.dp, Dp.Infinity)
        // Each button's room for its word: its width less its edges, 20 on each side for the main one with its icon, 12 for Cancel.
        val edges = mapOf(main to 40.dp, R.string.cancel_button to 24.dp)
        val buttons = listOf(main, R.string.cancel_button).map { id ->
            val name = string(id)
            val said = "$form, $language at ${widthDp}dp x$fontScale: \"$name\""
            val tapped = button(id)
            val bounds = tapped.unclipped()
            assertTrue("$said button at $bounds, out of the card at $card", bounds.inside(card))
            // The screen reader says its word, on the button and on the word itself: a button with no room is left out of what it reads.
            val read = tapped.fetchSemanticsNode()
            assertTrue("$said button is ${read.size} px, too small to be read", read.size.width > 0 && read.size.height > 0)
            assertEquals("$said button reads as", listOf(name), read.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            val words = label(id)
            assertEquals("$said word reads as", listOf(name), words.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            val drawn = words.unclipped()
            assertTrue("$said label at $drawn, out of its button at $bounds", drawn.right > drawn.left && drawn.inside(bounds))
            // An icon over its word is in the middle of the button, over the word's centred lines.
            if (id == main) {
                val icon = composeRule.onNodeWithTag(FORM_BUTTON_ICON_TAG, useUnmergedTree = true).unclipped()
                if (icon.bottom <= drawn.top) {
                    val off = with(composeRule.density) { ((icon.left + icon.right) / 2 - (bounds.left + bounds.right) / 2).toPx() }
                    assertEquals("$said icon's middle from its button's, in px, at $icon in $bounds", 0f, off, 1f)
                }
            }
            val layout = words.layout()
            assertFalse("$said label is cut short", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
            assertFalse("$said label is cut off at its foot", layout.didOverflowHeight)
            // Every line as wide as the word's box at most, and over its foot, so none is cut off: the box
            // itself is inside the button. A centred line's place is told across the paragraph's whole width,
            // which can be wider than the box, so its width is what's held, not where it starts.
            for (line in 0 until layout.lineCount) {
                val (lineWide, foot) = with(composeRule.density) { (layout.getLineRight(line) - layout.getLineLeft(line)).toDp() to layout.getLineBottom(line).toDp() }
                assertTrue("$said line $line, $lineWide wide, cut by its word's box at $drawn", lineWide <= drawn.right - drawn.left + 0.5.dp)
                assertTrue("$said line $line, its foot at $foot, cut by its word's box at $drawn", foot <= drawn.bottom - drawn.top + 0.5.dp)
            }
            // One word, on one line, unless it's wider than all the room the button has for it: then broken
            // with a hyphen, in a language that has them, as German's "Hinzufügen" is at 200 dp.
            if (layout.lineCount > 1) {
                val oneLine = with(composeRule.density) { layout.multiParagraph.intrinsics.maxIntrinsicWidth.toDp() }
                val room = (bounds.right - bounds.left) - edges.getValue(id)
                assertTrue("$said label broken, though its $oneLine fit in the button's $room", oneLine > room)
                // Robolectric's Android 8 has none of the hyphenation patterns a phone's has; its Android 16 has them.
                if (language != "ja" && Build.VERSION.SDK_INT > Build.VERSION_CODES.O) {
                    for (line in 0 until layout.lineCount - 1) {
                        assertTrue("$said label broken with no hyphen", layout.getLineRight(line) - layout.getLineLeft(line) > layout.lettersWide(line) + 0.5f)
                    }
                }
            }
            bounds
        }
        val (shown, cancel) = buttons
        assertFalse("$form: \"${string(main)}\" at $shown over Cancel at $cancel", shown.overlaps(cancel))
        // A screen reader reads them in the order they're seen: from the start side by side, from the top one over the other.
        val beside = shown.top < cancel.bottom && cancel.top < shown.bottom
        val cancelFirst = if (!beside) cancel.top < shown.top else if (rtl) cancel.right > shown.right else cancel.left < shown.left
        val seen = listOf(string(main), string(R.string.cancel_button)).let { if (cancelFirst) it.reversed() else it }
        val read = composeRule.onAllNodes(hasClickAction() and (hasText(string(main)) or hasText(string(R.string.cancel_button)))).fetchSemanticsNodes()
            .map { node -> node.config[SemanticsProperties.Text].single().text }
        assertEquals("$form, $language at ${widthDp}dp x$fontScale: read in the order seen", seen, read)
        if (fontScale == 1f) {
            // Side by side at the card's end, Cancel first, as they always were: on the right, right to left.
            assertEquals(shown.top, cancel.top)
            if (rtl) {
                assertTrue(shown.right <= cancel.left)
                assertEquals(field.left.value, shown.left.value, 1f)
            } else {
                assertTrue(cancel.right <= shown.left)
                assertEquals(field.right.value, shown.right.value, 1f)
            }
        }
    }

    @Test
    fun addingAnAppOrSiteHasItsButtonsWholeInTheCard() {
        show(UiState(), "sources")
        composeRule.onNode(hasText(string(R.string.add_custom_destination_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        // Tapped, the form takes no focus: only a TV's remote is taken into it, and a phone's keyboard waits for a tap.
        composeRule.onAllNodes(hasSetTextAction())[0].assertIsNotFocused()
        checkButtons(R.string.add_button, "Add an app or site")
    }

    @Test
    fun changingAFrontendsSiteHasItsButtonsWholeInTheCard() {
        show(UiState(destinations = listOf(Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be"))), Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name)
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        checkButtons(R.string.save_button, "Invidious's site")
    }
}

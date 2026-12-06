package com.astrovm.crosstune

import android.app.Application
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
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
            // Android 8 at a common width showed 追加 blank, with no name for the screen reader either.
            arrayOf("ja", 411, 2f),
            arrayOf("en", 411, 1f),
            arrayOf("de", 411, 1f)
        )
    }

    @get:Rule
    val composeRule = createComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun string(id: Int, vararg args: Any) = app.getString(id, *args)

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
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun DpRect.inside(outer: DpRect) = left >= outer.left - 0.5.dp && right <= outer.right + 0.5.dp && top >= outer.top - 0.5.dp && bottom <= outer.bottom + 0.5.dp

    private fun DpRect.overlaps(other: DpRect) = Rect(left.value, top.value, right.value, bottom.value).overlaps(Rect(other.left.value, other.top.value, other.right.value, other.bottom.value))

    /** Each of the two buttons, and its word, whole in the card; side by side if they fit, else one over the other. */
    private fun checkButtons(main: Int, form: String) {
        val root = composeRule.onRoot().getBoundsInRoot()
        // The card: the page's margins, 16 on each side.
        val card = DpRect(root.left + 16.dp, root.top, root.right - 16.dp, root.bottom)
        // The form's first field, as wide as the form.
        val field = composeRule.onAllNodes(hasSetTextAction())[0].getBoundsInRoot()
        // Cancel is the lowest, side by side or under: in sight, both are, at the one place scrolled to.
        button(R.string.cancel_button).performScrollTo()
        val buttons = listOf(main, R.string.cancel_button).map { id ->
            val name = string(id)
            val said = "$form, $language at ${widthDp}dp x$fontScale: \"$name\""
            val tapped = button(id)
            val bounds = tapped.getBoundsInRoot()
            assertTrue("$said button at $bounds, out of the card at $card", bounds.inside(card))
            // The screen reader says its word: a button with no room is left out of what it reads.
            val read = tapped.fetchSemanticsNode()
            assertTrue("$said button is ${read.size} px, too small to be read", read.size.width > 0 && read.size.height > 0)
            assertEquals("$said button reads as", listOf(name), read.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            val words = label(id)
            val drawn = words.getBoundsInRoot()
            assertTrue("$said label at $drawn, out of its button at $bounds", drawn.right > drawn.left && drawn.inside(bounds))
            val layout = words.layout()
            assertFalse("$said label is cut short", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
            assertFalse("$said label is cut off", layout.didOverflowHeight || layout.getLineRight(0) - layout.getLineLeft(0) > layout.size.width + 0.5f)
            // One word, on one line, unless it's wider than the whole button: then broken with a hyphen,
            // in a language that has them, as German's "Hinzufügen" is at 200 dp.
            if (layout.lineCount > 1) {
                val oneLine = layout.multiParagraph.intrinsics.maxIntrinsicWidth
                assertTrue("$said label broken, though its ${oneLine.toInt()} px fit in ${layout.size.width} px", oneLine > layout.size.width)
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
        if (fontScale == 1f) {
            // Side by side at the card's end, Cancel first, as they always were.
            assertEquals(shown.top, cancel.top)
            assertTrue(cancel.right <= shown.left)
            assertEquals(field.right.value, shown.right.value, 1f)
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

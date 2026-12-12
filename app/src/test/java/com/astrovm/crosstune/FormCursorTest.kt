package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Typing in a settings form with the keyboard up keeps the field, its error and the buttons over it, where they fit together. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w200dp-h700dp", fontScale = 2f)
class FormCursorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private lateinit var view: View

    private fun keyboard(tall: Dp) {
        val px = with(composeRule.density) { tall.roundToPx() }
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), px > 0).build()
            )
        }
        composeRule.waitForIdle()
    }

    private fun address() = composeRule.onNode(hasSetTextAction())

    private fun button(id: Int) = composeRule.onNode(hasText(string(id)) and hasClickAction())

    private fun bounds(id: Int) = button(id).getUnclippedBoundsInRoot()

    private fun pageNode() = composeRule.onNode(hasScrollAction() and !hasSetTextAction())

    private fun page() = pageNode().getUnclippedBoundsInRoot()

    private fun window() = composeRule.onRoot().getUnclippedBoundsInRoot()

    private fun DpRect.over(tall: Dp) = top >= page().top - 0.5.dp && bottom <= window().bottom - tall + 0.5.dp

    /** A web frontend's site, its form open: these actions take no site, so Save says what's wrong. */
    private fun siteForm() {
        val site = Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be")
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(destinations = listOf(site)), ScreenActions(), onBack = {}, openSource = Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name) }
        }
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    /** The form's height with nothing under the field but its buttons, from the field's top to Cancel's foot. */
    private fun form() = bounds(R.string.cancel_button).bottom - address().getUnclippedBoundsInRoot().top

    /** Save, whichever way it's under the keyboard, as the person types in the field and the page has scrolled on. */
    private fun save() {
        button(R.string.save_button).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    private fun type() {
        address().performTextInput("x")
        composeRule.waitForIdle()
    }

    /** As tall as the line typed in, from the text itself. */
    private fun line(): Dp {
        val layout = mutableListOf<TextLayoutResult>()
        composeRule.onNode(hasSetTextAction(), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layout)) }
        return with(composeRule.density) { layout.single().getCursorRect(0).let { it.bottom - it.top }.toDp() }
    }

    private fun scrollToTop() {
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
    }

    private fun DpRect.tall() = bottom - top

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingKeepsTheFieldAndBothButtonsOverTheKeyboardWhereTheyFit() {
        siteForm()
        val keyboard = window().bottom - page().top - form() - 20.dp
        address().requestFocus()
        keyboard(keyboard)
        type()
        assertTrue("the field under the keyboard", address().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Save under the keyboard", bounds(R.string.save_button).over(keyboard))
        assertTrue("Cancel under the keyboard", bounds(R.string.cancel_button).over(keyboard))
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingAfterAnErrorKeepsTheFieldAndBothButtonsOverTheKeyboardWhereTheyFit() {
        siteForm()
        val keyboard = window().bottom - page().top - form() - 20.dp
        address().requestFocus()
        keyboard(keyboard)
        // These actions take no site, so Save says what's wrong under the field, which pushes the buttons down.
        save()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertExists()
        assertTrue("the error leaves no room for the field and the buttons", form() + 20.dp > window().bottom - keyboard - page().top)
        type()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertDoesNotExist()
        assertTrue("the field under the keyboard", address().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Save under the keyboard", bounds(R.string.save_button).over(keyboard))
        assertTrue("Cancel under the keyboard", bounds(R.string.cancel_button).over(keyboard))
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingLeavesTheFieldWhereItIsWhereItFitsOverTheKeyboardButTheButtonsDont() {
        siteForm()
        val field = address().getUnclippedBoundsInRoot().tall()
        // Room for the whole field and 14 dp more, not for the buttons.
        val keyboard = window().bottom - page().top - field - 14.dp
        assertTrue("the buttons fit with the field", form() > field + 14.dp)
        address().requestFocus()
        keyboard(keyboard)
        address().performScrollTo()
        composeRule.waitForIdle()
        assertTrue("the field under the keyboard or the app bar", address().getUnclippedBoundsInRoot().over(keyboard))
        val before = address().getUnclippedBoundsInRoot().top
        type()
        assertEquals("the field's top, over the page's as it was", before.value, address().getUnclippedBoundsInRoot().top.value, 0.5f)
    }

    /** The keyboard up over the field, room for [room] of the page under the app bar, and the first letter typed: where the field's top goes. */
    private fun fieldTopAfterTypingWithRoom(room: (Dp) -> Dp): Pair<Float, Float> {
        siteForm()
        val keyboard = window().bottom - page().top - room(form())
        address().requestFocus()
        keyboard(keyboard)
        val before = address().getUnclippedBoundsInRoot().top.value
        type()
        return before to address().getUnclippedBoundsInRoot().top.value
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingLeavesTheFieldWhereItIsWhenTheRoomIsAbout100DpUnderTheAppBar() {
        val (before, after) = fieldTopAfterTypingWithRoom { 100.dp }
        assertEquals("the field's top, as it was", before, after, 0.5f)
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingLeavesTheFieldWhereItIsWhenTheRoomIsOnly60DpUnderTheAppBar() {
        val (before, after) = fieldTopAfterTypingWithRoom { 60.dp }
        assertEquals("the field's top, as it was", before, after, 0.5f)
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingLeavesTheFieldWholeWhenTheFormIsTenDpTooTallForTheRoomOverTheKeyboard() {
        val (before, after) = fieldTopAfterTypingWithRoom { it - 10.dp }
        assertEquals("the field's top, as it was", before, after, 0.5f)
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp")
    fun typingShowsTheCursorWhereItAndTheButtonsDontFitTogetherThoughItWasScrolledAway() {
        siteForm()
        // Room for the line typed in, not for the field or the buttons.
        val keyboard = window().bottom - page().top - line() - 30.dp
        address().requestFocus()
        keyboard(keyboard)
        scrollToTop()
        assertTrue("the field in sight, with nothing to show", !address().getUnclippedBoundsInRoot().over(keyboard))
        type()
        val field = address().getUnclippedBoundsInRoot()
        val top = window().bottom - keyboard
        assertTrue("the field at $field is under the keyboard, at $top", field.top < top - line())
        assertTrue("the field at $field is over the app bar, at ${page().top}", field.bottom > page().top + line())
        // The line typed in is what's shown, at the keyboard's edge, not the field from its top: that is under the app bar, a line over it.
        assertTrue("the field at $field has its top in sight, at ${page().top}, so the field and not the line was shown", field.top < page().top - 0.5.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp", fontScale = 1f)
    fun typingInTheFirstOfTwoFieldsKeepsTheSecondAndTheButtonsOverTheKeyboardToo() {
        addForm()
        val name = composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_name_label)))
        val keyboard = window().bottom - page().top - (bounds(R.string.add_button).bottom - name.getUnclippedBoundsInRoot().top) - 20.dp
        name.requestFocus()
        keyboard(keyboard)
        name.performTextInput("x")
        composeRule.waitForIdle()
        assertTrue("the name under the keyboard", name.getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("the address under the keyboard", template().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Add under the keyboard", bounds(R.string.add_button).over(keyboard))
        assertTrue("Cancel under the keyboard", bounds(R.string.cancel_button).over(keyboard))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp", fontScale = 1f)
    fun typingInTheSecondOfTwoFieldsAsksForTheButtonsFromThereNotFromTheFormsTop() {
        addForm()
        // Room for the second field with its label and the buttons and 12 dp more, not for the gap over the field or the first field.
        val keyboard = window().bottom - page().top - (bounds(R.string.add_button).bottom - template().getUnclippedBoundsInRoot().top) - 12.dp
        template().requestFocus()
        keyboard(keyboard)
        template().performTextInput("x")
        composeRule.waitForIdle()
        assertTrue("the address under the keyboard", template().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Add under the keyboard", bounds(R.string.add_button).over(keyboard))
        assertTrue("Cancel under the keyboard", bounds(R.string.cancel_button).over(keyboard))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w411dp-h914dp-420dpi", fontScale = 2f)
    fun typingOneCharacterAfterAShorterErrorKeepsAddAndCancelOverTheKeyboard() {
        addForm()
        val withHint = bounds(R.string.add_button).bottom - template().getUnclippedBoundsInRoot().top
        val keyboard = 336.dp
        assertTrue("the field, its hint and the buttons ($withHint) fit over the keyboard", withHint < window().bottom - keyboard - page().top)
        template().requestFocus()
        keyboard(keyboard)
        template().performTextInput("x")
        composeRule.waitForIdle()
        assertTrue("Add under the keyboard before tapping Add: ${bounds(R.string.add_button)}", bounds(R.string.add_button).over(keyboard))
        assertTrue("Cancel under the keyboard before tapping Add: ${bounds(R.string.cancel_button)}", bounds(R.string.cancel_button).over(keyboard))
        // Tapping Add with invalid input swaps the taller 4-line hint for the shorter 2-line error, shrinking the form.
        button(R.string.add_button).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText(string(R.string.custom_template_invalid))).assertExists()
        val withError = bounds(R.string.add_button).bottom - template().getUnclippedBoundsInRoot().top
        assertTrue("the error ($withError) should be shorter than the hint ($withHint)", withError < withHint - 10.dp)
        // Typing the first character clears the error and restores the taller hint; the buttons must stay over the keyboard without a second character.
        template().performTextInput("z")
        composeRule.waitForIdle()
        composeRule.onNode(hasText(string(R.string.custom_template_hint))).assertExists()
        assertTrue("the address under the keyboard: ${template().getUnclippedBoundsInRoot()}", template().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Add under the keyboard after 1 char: ${bounds(R.string.add_button)} vs ${window().bottom - keyboard}", bounds(R.string.add_button).over(keyboard))
        assertTrue("Cancel under the keyboard after 1 char: ${bounds(R.string.cancel_button)} vs ${window().bottom - keyboard}", bounds(R.string.cancel_button).over(keyboard))
    }

    @Test
    @Config(qualifiers = "w200dp-h700dp", fontScale = 2f)
    fun showingATallerErrorWhileFocusedKeepsSaveAndCancelOverTheKeyboardWhereTheyFit() {
        siteForm()
        val withoutError = form()
        // Measure the form height with the error shown, then clear it and raise the keyboard with room for field, error, and buttons.
        save()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertExists()
        val withError = form()
        assertTrue("the error ($withError) should make the form taller than without it ($withoutError)", withError > withoutError)
        // Clear the error by typing, then bring up the keyboard with room for field + error + buttons.
        address().requestFocus()
        type()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertDoesNotExist()
        val keyboard = window().bottom - page().top - withError - 20.dp
        keyboard(keyboard)
        // Scroll so the form sits just above the keyboard before the error appears.
        type()
        assertTrue("Save under the keyboard before error: ${bounds(R.string.save_button)}", bounds(R.string.save_button).over(keyboard))
        // Tapping Save shows the taller error under the focused field, pushing the buttons down.
        save()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertExists()
        assertTrue("the field under the keyboard after error: ${address().getUnclippedBoundsInRoot()}", address().getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Save under the keyboard after error: ${bounds(R.string.save_button)} vs ${window().bottom - keyboard}", bounds(R.string.save_button).over(keyboard))
        assertTrue("Cancel under the keyboard after error: ${bounds(R.string.cancel_button)} vs ${window().bottom - keyboard}", bounds(R.string.cancel_button).over(keyboard))
    }

    /** The Add app or site form, open. */
    private fun addForm() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun template() = composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_template_label)))
}

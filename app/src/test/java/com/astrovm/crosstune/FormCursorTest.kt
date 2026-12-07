package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    private fun page() = composeRule.onNode(hasScrollAction()).getUnclippedBoundsInRoot()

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

    /** The line the cursor is on, after a letter typed in front of the address: [CURSOR_LINE] tall, [UNDER_CURSOR] over the field's foot, as the outlined field pads it. */
    private fun cursor() = address().getUnclippedBoundsInRoot().let { DpRect(it.left, it.bottom - UNDER_CURSOR - CURSOR_LINE, it.right, it.bottom - UNDER_CURSOR) }

    private fun type() {
        address().performTextInput("x")
        composeRule.waitForIdle()
    }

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
    fun typingKeepsTheCursorInSightWhereItAndTheButtonsDontFitTogether() {
        siteForm()
        // Room for the line typed in and little more.
        val keyboard = window().bottom - page().top - CURSOR_LINE - UNDER_CURSOR - 4.dp
        address().requestFocus()
        keyboard(keyboard)
        type()
        assertTrue("the cursor at ${cursor()} under the keyboard or the app bar", cursor().over(keyboard))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp", fontScale = 1f)
    fun typingInTheFirstOfTwoFieldsKeepsTheSecondAndTheButtonsOverTheKeyboardToo() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        val name = composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_name_label)))
        val keyboard = window().bottom - page().top - (bounds(R.string.add_button).bottom - name.getUnclippedBoundsInRoot().top) - 20.dp
        name.requestFocus()
        keyboard(keyboard)
        name.performTextInput("x")
        composeRule.waitForIdle()
        assertTrue("the name under the keyboard", name.getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("the address under the keyboard", composeRule.onNode(hasSetTextAction() and hasText(string(R.string.custom_template_label))).getUnclippedBoundsInRoot().over(keyboard))
        assertTrue("Add under the keyboard", bounds(R.string.add_button).over(keyboard))
        assertTrue("Cancel under the keyboard", bounds(R.string.cancel_button).over(keyboard))
    }

    private companion object {
        /** As tall as the line typed in, in the field's own padding. */
        val CURSOR_LINE = 42.dp

        /** What's under the typed line, in the field, at this font. */
        val UNDER_CURSOR = 33.dp
    }
}

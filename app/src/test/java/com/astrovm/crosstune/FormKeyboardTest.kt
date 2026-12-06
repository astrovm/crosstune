package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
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

/** A form in settings with the keyboard up: what's typed in, and the buttons under it, show over the keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h700dp")
class FormKeyboardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private lateinit var view: View

    /** The keyboard, [tall] over the foot of the window, or gone at 0. */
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

    private fun field(label: Int) = composeRule.onNode(hasSetTextAction() and hasText(string(label)))

    private fun button(id: Int) = composeRule.onNode(hasText(string(id)) and hasClickAction())

    private fun SemanticsNodeInteraction.over(tall: Dp): Boolean {
        val window = composeRule.onRoot().getUnclippedBoundsInRoot()
        val bounds = getUnclippedBoundsInRoot()
        return bounds.top >= window.top && bounds.bottom <= window.bottom - tall + 0.5.dp
    }

    @Test
    fun withTheKeyboardUpTheFieldTypedInAndTheButtonsUnderItShowOverIt() {
        lateinit var focus: FocusManager
        composeRule.setContent {
            view = LocalView.current
            focus = LocalFocusManager.current
            CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        field(R.string.custom_template_label).requestFocus()
        keyboard(300.dp)
        assertTrue("Address under the keyboard", field(R.string.custom_template_label).over(300.dp))
        assertTrue("Add under the keyboard", button(R.string.add_button).over(300.dp))

        // Out of the field, nothing is typed in, so the page stays where it's scrolled to as the keyboard changes.
        composeRule.runOnIdle { focus.clearFocus() }
        composeRule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        composeRule.waitForIdle()
        assertTrue("Add still shown, scrolled to the top", !button(R.string.add_button).over(0.dp))
        keyboard(280.dp)
        assertTrue("Add brought back over the keyboard, with nothing typed in", !button(R.string.add_button).over(280.dp))

        // Typing in the first field again, it shows with all under it.
        keyboard(0.dp)
        field(R.string.custom_name_label).requestFocus()
        keyboard(300.dp)
        assertTrue("Name under the keyboard", field(R.string.custom_name_label).over(300.dp))
        assertTrue("Add under the keyboard, typing a name", button(R.string.add_button).over(300.dp))
    }

    @Test
    @Config(qualifiers = "w200dp-h900dp", fontScale = 2f)
    fun aFormThatGrowsWhileTypedInKeepsItsButtonsOverTheKeyboard() {
        val site = Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be")
        composeRule.setContent {
            view = LocalView.current
            // These actions take no site, so Save says what's wrong under the field.
            CrosstuneTheme { SettingsScreen(UiState(destinations = listOf(site)), ScreenActions(), onBack = {}, openSource = Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name) }
        }
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).requestFocus()
        // A keyboard whose top is at the foot of the form's lower button, Cancel under Save at this size, so the form has no room to grow over it.
        val foot = maxOf(button(R.string.save_button).getUnclippedBoundsInRoot().bottom, button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom)
        val keyboard = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - foot
        assertTrue("the form's foot at $foot", keyboard > 0.dp && keyboard < 600.dp)
        keyboard(keyboard)
        assertTrue("Cancel under the keyboard", button(R.string.cancel_button).over(keyboard))
        button(R.string.save_button).performClick()
        composeRule.waitForIdle()
        // The error, some lines at this size, pushes the buttons down: they're brought back over the keyboard.
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertExists()
        assertTrue("Save under the keyboard once the form grew", button(R.string.save_button).over(keyboard))
        assertTrue("Cancel under the keyboard once the form grew", button(R.string.cancel_button).over(keyboard))
        assertTrue("the field under the keyboard once the form grew", composeRule.onNode(hasSetTextAction()).over(keyboard))
    }
}

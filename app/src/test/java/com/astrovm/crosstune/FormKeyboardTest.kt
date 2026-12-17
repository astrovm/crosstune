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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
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

/** A form in settings with the keyboard up: what's typed in, and the buttons under it, show over the keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h700dp")
class FormKeyboardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private lateinit var view: View

    /** A keyboard can also be visible without asking Android for room, as Gboard is on a TV. */
    private fun keyboard(tall: Dp, visible: Boolean = tall > 0.dp) {
        val px = with(composeRule.density) { tall.roundToPx() }
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view,
                WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), visible).build()
            )
        }
        composeRule.waitForIdle()
    }

    private fun field(label: Int) = composeRule.onNode(hasSetTextAction() and hasText(string(label)))

    private fun button(id: Int) = composeRule.onNode(hasText(string(id)) and hasClickAction())

    /** The scrollable page, not a single-line text field's own horizontal scroll. */
    private fun pageNode() = composeRule.onNode(hasScrollAction() and !hasSetTextAction())

    /** The page, under its app bar and over the keyboard. */
    private fun page() = pageNode().getUnclippedBoundsInRoot()

    /** Whether this shows whole on the page: its top under the app bar, and its foot over the keyboard, [tall]. */
    private fun SemanticsNodeInteraction.over(tall: Dp): Boolean {
        val window = composeRule.onRoot().getUnclippedBoundsInRoot()
        val bounds = getUnclippedBoundsInRoot()
        return bounds.top >= page().top - 0.5.dp && bounds.bottom <= window.bottom - tall + 0.5.dp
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
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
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

    /** A web frontend's site, its form open. */
    private fun frontendSiteForm() {
        val site = Destination.Alternative(Frontend.INVIDIOUS, "https://yewtu.be")
        composeRule.setContent {
            view = LocalView.current
            // These actions take no site, so Save says what's wrong under the field.
            CrosstuneTheme { SettingsScreen(UiState(destinations = listOf(site)), ScreenActions(), onBack = {}, openSource = Destination.FRONTEND_PREFIX + Frontend.INVIDIOUS.name) }
        }
        composeRule.onNode(hasText(string(R.string.frontend_site_on, "yewtu.be")) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    /** The error's own line, not the field it's merged into. */
    private fun error(id: Int = R.string.frontend_address_invalid) = composeRule.onNode(hasText(string(id)) and !hasSetTextAction(), useUnmergedTree = true)

    /** The window's foot, where a keyboard [tall] has its top. */
    private fun keyboardTop(tall: Dp) = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - tall

    @Test
    @Config(qualifiers = "w200dp-h444dp", fontScale = 2f)
    fun anErrorThatLeavesNoRoomForTheWholeFormOverTheKeyboardShowsWithTheButtons() {
        frontendSiteForm()
        composeRule.onNode(hasSetTextAction()).requestFocus()
        keyboard(204.dp)
        button(R.string.save_button).performClick()
        composeRule.waitForIdle()
        // The field, its error and the buttons are taller than what's over the keyboard: the error and the
        // buttons show, under as much of the field as fits.
        val page = page()
        val field = composeRule.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val room = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - 204.dp - page.top
        val form = button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom - field.top
        assertTrue("the form, $form tall, fits in $room over the keyboard", form > room)
        assertTrue("the error under the keyboard", error().over(204.dp))
        assertTrue("Save under the keyboard", button(R.string.save_button).over(204.dp))
        assertTrue("Cancel under the keyboard", button(R.string.cancel_button).over(204.dp))
        assertTrue("the field at $field, out of the page at $page", field.bottom > page.top + 8.dp)
        // Typed in again, the error goes, and what's typed stays in sight, at the field's foot.
        composeRule.onNode(hasSetTextAction()).performTextInput("x")
        composeRule.waitForIdle()
        composeRule.onNode(hasText(string(R.string.frontend_address_invalid))).assertDoesNotExist()
        val again = composeRule.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue("the field at $again, its foot out of the page at $page", again.bottom > page.top && again.bottom <= page.top + room + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "w200dp-h300dp", fontScale = 2f)
    fun anErrorWithNoKeyboardBringsTheButtonsItPushedOffThePageBack() {
        frontendSiteForm()
        // The form's foot at the window's, nothing typed in.
        val foot = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -with(composeRule.density) { foot.toPx() })) }
        composeRule.waitForIdle()
        val window = composeRule.onRoot().getUnclippedBoundsInRoot().bottom
        val cancelFoot = button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom
        assertEquals("Cancel's foot at the window's, $window", window.value, cancelFoot.value, 1f)
        button(R.string.save_button).performClick()
        composeRule.waitForIdle()
        assertTrue("the error off the page", error().over(0.dp))
        assertTrue("Save off the page", button(R.string.save_button).over(0.dp))
        assertTrue("Cancel off the page", button(R.string.cancel_button).over(0.dp))
    }

    @Test
    @Config(qualifiers = "w200dp-h400dp", fontScale = 2f)
    fun anErrorWithNoRoomForBothButtonsShowsAtThePagesTopWithTheMainOne() {
        frontendSiteForm()
        val address = composeRule.onNode(hasSetTextAction())
        address.requestFocus()
        keyboard(204.dp)
        // Where the error shows in its field, then gone again as the address changes.
        button(R.string.save_button).performClick()
        composeRule.waitForIdle()
        val inField = error().getUnclippedBoundsInRoot().top - address.getUnclippedBoundsInRoot().top
        address.performTextInput("x")
        composeRule.waitForIdle()
        // The page scrolled so the error, once it shows again, starts just over the page's top.
        val by = address.getUnclippedBoundsInRoot().top + inField - (page().top - 5.dp)
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, with(composeRule.density) { by.toPx() })) }
        composeRule.waitForIdle()
        button(R.string.save_button).performClick()
        composeRule.waitForIdle()
        val room = keyboardTop(204.dp) - page().top
        assertTrue("the error and both buttons fit in $room", button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom - error().getUnclippedBoundsInRoot().top > room)
        // The error, cut off at the page's top, comes down to show whole there, and Save under it, though Cancel doesn't.
        assertEquals("the error's top at the page's", page().top.value, error().getUnclippedBoundsInRoot().top.value, 1f)
        assertTrue("the error at ${error().getUnclippedBoundsInRoot()}, under the app bar or the keyboard", error().over(204.dp))
        assertTrue("Save under the keyboard", button(R.string.save_button).over(204.dp))

        // Again with the error coming up from under the keyboard: it goes up to the page's top too, and Save shows under it.
        address.performTextInput("x")
        composeRule.waitForIdle()
        val down = address.getUnclippedBoundsInRoot().top + inField - (keyboardTop(204.dp) - 10.dp)
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, with(composeRule.density) { down.toPx() })) }
        composeRule.waitForIdle()
        button(R.string.save_button).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue("the error at ${error().getUnclippedBoundsInRoot()}, from under the keyboard", error().over(204.dp))
        assertTrue("Save at ${button(R.string.save_button).getUnclippedBoundsInRoot()}, under the keyboard", button(R.string.save_button).over(204.dp))
        assertEquals("the error's top at the page's", page().top.value, error().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    @Config(qualifiers = "w200dp-h266dp", fontScale = 2f)
    fun anErrorWithNoRoomForTheMainActionShowsAtThePagesTop() {
        frontendSiteForm()
        composeRule.onNode(hasSetTextAction()).requestFocus()
        keyboard(204.dp)
        button(R.string.save_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        val room = keyboardTop(204.dp) - page().top
        val error = error().getUnclippedBoundsInRoot()
        assertTrue("the error and Save fit in $room", button(R.string.save_button).getUnclippedBoundsInRoot().bottom - error.top > room)
        // What's wrong shows whole, at the page's top, and Save as much as fits under it.
        assertTrue("the error at $error, under the app bar or the keyboard", error().over(204.dp))
        assertEquals("the error's top at the page's", page().top.value, error.top.value, 1f)
        val save = button(R.string.save_button).getUnclippedBoundsInRoot()
        assertEquals("Save's top, right under the error at $error", error.bottom.value, save.top.value, 1f)
        assertTrue("Save at $save, none of it shown", save.top < keyboardTop(204.dp))
    }

    @Test
    @Config(qualifiers = "w200dp-h266dp", fontScale = 2f)
    fun anErrorWithLessRoomThanItsLineShowsFromItsStart() {
        frontendSiteForm()
        val address = composeRule.onNode(hasSetTextAction())
        address.requestFocus()
        keyboard(240.dp)
        val save = button(R.string.save_button)
        // Where the error shows in its field, then gone again as the address changes.
        save.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val inField = error().getUnclippedBoundsInRoot().top - address.getUnclippedBoundsInRoot().top
        val line = error().getUnclippedBoundsInRoot().let { it.bottom - it.top }
        address.performTextInput("x")
        composeRule.waitForIdle()
        // The page scrolled so the error, once it shows again, starts just over the page's top.
        val by = address.getUnclippedBoundsInRoot().top + inField - (page().top - 5.dp)
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, with(composeRule.density) { by.toPx() })) }
        composeRule.waitForIdle()
        save.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val room = keyboardTop(240.dp) - page().top
        assertTrue("the error's line, $line, fits in $room", line > room)
        // Read from its start: the error's top at the page's, the rest under the keyboard.
        assertEquals("the error's top at the page's", page().top.value, error().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    @Config(qualifiers = "w200dp-h300dp", fontScale = 2f)
    fun anErrorShownAsTheKeyboardComesUpStillBringsTheButtonsBack() {
        frontendSiteForm()
        // The form's foot at the window's, nothing typed in.
        val foot = composeRule.onRoot().getUnclippedBoundsInRoot().bottom - button(R.string.cancel_button).getUnclippedBoundsInRoot().bottom
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -with(composeRule.density) { foot.toPx() })) }
        composeRule.waitForIdle()
        // Save, and the keyboard coming up a little each frame as the error shows: each step asks again,
        // stopping the one before, and the last one still shows the error with the buttons.
        composeRule.mainClock.autoAdvance = false
        button(R.string.save_button).performClick()
        for (tall in 4..40 step 4) {
            val px = with(composeRule.density) { tall.dp.roundToPx() }
            composeRule.runOnUiThread {
                ViewCompat.dispatchApplyWindowInsets(
                    view,
                    WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), true).build()
                )
            }
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue("the error off the page", error().over(40.dp))
        assertTrue("Save off the page", button(R.string.save_button).over(40.dp))
        assertTrue("Cancel off the page", button(R.string.cancel_button).over(40.dp))
    }

    @Test
    @Config(qualifiers = "w400dp-h700dp")
    fun anErrorShownWithNothingTypedInLeavesThePageWhereItsScrolledAsTheKeyboardChanges() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        // These actions add nothing, so Add says what's wrong under the address.
        button(R.string.add_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        error(R.string.custom_template_invalid).assertExists()
        keyboard(300.dp)
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        assertTrue("Add still shown, scrolled to the top", !button(R.string.add_button).over(0.dp))
        keyboard(280.dp)
        assertTrue("Add brought back over the keyboard, with nothing typed in", !button(R.string.add_button).over(280.dp))
    }

    @Test
    @Config(qualifiers = "w960dp-h504dp-xhdpi")
    fun gboardOnATvLeavesBothButtonsInViewEvenWithoutAskingAndroidForRoom() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(phone = Phone.TV), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        field(R.string.custom_name_label).requestFocus()
        composeRule.waitForIdle()
        val bottom = page().bottom
        // Android TV at 1080p gives a visible IME with no inset. Its touchable region starts at y=600.
        // With no status bar the real TV's buttons reach y=620. This window gives the same overlap here.
        assertTrue("The button starts behind the keyboard", !button(R.string.add_button).over(224.dp))
        keyboard(0.dp, visible = true)
        assertEquals(keyboardTop(224.dp), page().bottom)
        assertTrue(button(R.string.add_button).over(224.dp))
        assertTrue(button(R.string.cancel_button).over(224.dp))
        keyboard(256.dp)
        assertEquals(keyboardTop(256.dp), page().bottom)
        keyboard(0.dp)
        assertEquals(bottom, page().bottom)
    }

    @Test
    fun aFloatingKeyboardOnAPhoneLeavesThePageAtItsFullHeight() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(phone = Phone.OTHER), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        val bottom = page().bottom
        keyboard(0.dp, visible = true)
        assertEquals(bottom, page().bottom)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    fun onATvTheFormOpenedWithTheKeyboardUpHasItsButtonsWholeOverIt() {
        composeRule.setContent {
            view = LocalView.current
            CrosstuneTheme { SettingsScreen(UiState(phone = Phone.TV), ScreenActions(), onBack = {}, openSource = "sources") }
        }
        button(R.string.add_custom_destination_button).performScrollTo().performClick()
        composeRule.waitForIdle()
        field(R.string.custom_name_label).requestFocus()
        // A little taller than Gboard on a TV at 1080p, 480 px: the form opens at the page's top, and over a keyboard
        // of up to 252 dp it shows whole with nothing scrolled; over one of 256 dp, only once the page moves up.
        keyboard(256.dp)
        assertTrue("Add at ${button(R.string.add_button).getUnclippedBoundsInRoot()}, under the keyboard", button(R.string.add_button).over(256.dp))
        // Again with the keyboard coming up a little each frame, as Gboard's does, from the field taking the remote.
        keyboard(0.dp)
        pageNode().performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -100_000f)) }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        field(R.string.custom_template_label).requestFocus()
        for (tall in 32..256 step 32) {
            val px = with(composeRule.density) { tall.dp.roundToPx() }
            composeRule.runOnUiThread {
                ViewCompat.dispatchApplyWindowInsets(
                    view,
                    WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), true).build()
                )
            }
            composeRule.mainClock.advanceTimeByFrame()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue("Add at ${button(R.string.add_button).getUnclippedBoundsInRoot()}, under the keyboard as it came up", button(R.string.add_button).over(256.dp))
    }
}

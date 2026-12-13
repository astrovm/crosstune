package com.astrovm.crosstune

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Dialogs, sheets and the room over the screen for them show what they were given last: each of their arguments,
 * changed alone, changes what's on the screen, or what a tap or Back does. Each argument comes from a state of its
 * own, so Compose works out itself whether it changed, as it does for any argument that isn't a parameter passed on.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlaysTakeWhatTheyAreGivenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val told = mutableListOf<String>()
    private var shown by mutableStateOf(true)
    private var inside by mutableStateOf(true)
    private var touch by mutableStateOf(false)
    private var overlays by mutableStateOf(Overlays { told += "put away"; false })
    private var screenContent by mutableStateOf<@Composable () -> Unit>({})
    private var onDismiss by mutableStateOf({ told += "first" })
    private var confirm by mutableStateOf(button("Yes"))
    private var dismissButton by mutableStateOf<(@Composable () -> Unit)?>(button("No"))
    private var icon by mutableStateOf<(@Composable () -> Unit)?>(words("Icon"))
    private var title by mutableStateOf<(@Composable () -> Unit)?>(words("Title"))
    private var text by mutableStateOf<(@Composable () -> Unit)?>(words("Words"))
    private var sheetContent by mutableStateOf(lines("Sheet words"))

    /** Each made at one place in the code: to Compose, the same composable lambda each time, with other words in it. */
    private fun words(text: String): @Composable () -> Unit = { Text(text) }

    private fun button(text: String): @Composable () -> Unit = { Button(onClick = { told += text }) { Text(text) } }

    private fun lines(text: String): @Composable ColumnScope.() -> Unit = { Text(text) }

    private fun room(what: @Composable () -> Unit) = compose.setContent {
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        val keys = LocalInputModeManager.current
        remember { keys.requestInputMode(InputMode.Keyboard) }
        CrosstuneTheme { WithOverlays(inside, overlays, touch) { Box { screenContent(); if (shown) what() } } }
    }

    private fun alert() = room { ScreenAlert(onDismiss, confirm, dismissButton, icon, title, text) }

    private fun sheet() = room { ScreenSheet(onDismiss, content = sheetContent) }

    @After
    fun putAwayTheFixtureBeforeRemovingItsScreen() {
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
    }

    /** [change] alone, after which [now] is on the screen and [before] isn't. */
    private fun follows(now: String, before: String, change: () -> Unit) {
        compose.runOnIdle(change)
        compose.onNodeWithText(now).assertExists()
        compose.onNodeWithText(before).assertDoesNotExist()
    }

    private fun back() {
        // After what was changed is drawn: Back goes to the handler as it is then.
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    /** Back as Android gives it to a dialog or sheet in a window of its own. */
    private fun backInItsWindow() {
        compose.waitForIdle()
        val window = (compose.onNode(isDialog()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        compose.runOnUiThread {
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
    }

    private fun tapBeside() {
        // The corner is the scrim's, beside the dialog or sheet.
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        compose.waitForIdle()
    }

    private fun roots() = compose.onAllNodes(isRoot()).fetchSemanticsNodes().size

    private val opener = FocusRequester()

    /** A screen where the remote, given back to the screen as a whole, lands on another button than the [opener]. */
    private fun twoButtons() {
        screenContent = {
            Column {
                Button(onClick = {}) { Text("First") }
                Button(onClick = {}, modifier = Modifier.focusRequester(opener)) { Text("Opener") }
            }
        }
        onDismiss = { shown = false }
    }

    private fun eachPartOfAnAlertFollows() {
        follows("Another title", "Title") { title = words("Another title") }
        follows("Other words", "Words") { text = words("Other words") }
        follows("Another icon", "Icon") { icon = words("Another icon") }
        follows("Sure", "Yes") { confirm = button("Sure") }
        follows("Never", "No") { dismissButton = button("Never") }
        // And the latest buttons are the ones that act.
        compose.onNodeWithText("Sure").performClick()
        compose.onNodeWithText("Never").performClick()
        assertEquals(listOf("Sure", "Never"), told)
    }

    @Test
    fun anAlertInsideTheScreenShowsEachPartItIsGivenAnew() {
        alert()
        eachPartOfAnAlertFollows()
    }

    @Test
    fun anAlertInItsOwnWindowShowsEachPartItIsGivenAnew() {
        inside = false
        alert()
        eachPartOfAnAlertFollows()
    }

    @Test
    fun anAlertInsideTheScreenLosesEachPartItIsNoLongerGiven() {
        alert()
        compose.runOnIdle {
            dismissButton = null
            icon = null
            title = null
            text = null
        }
        listOf("No", "Icon", "Title", "Words").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Yes").assertExists()
    }

    @Test
    fun anAlertInsideTheScreenIsPutAwayWithTheLatestDismissItWasGiven() {
        alert()
        compose.runOnIdle { onDismiss = { told += "second" } }
        back()
        compose.runOnIdle { onDismiss = { told += "third" } }
        tapBeside()
        assertEquals(listOf("second", "third"), told)
    }

    @Test
    fun anAlertInItsOwnWindowIsPutAwayWithTheLatestDismissItWasGiven() {
        inside = false
        alert()
        compose.runOnIdle { onDismiss = { told += "second" } }
        backInItsWindow()
        assertEquals(listOf("second"), told)
    }

    @Test
    fun aSheetInsideTheScreenShowsWhatItIsGivenAnew() {
        sheet()
        follows("Other sheet words", "Sheet words") { sheetContent = lines("Other sheet words") }
    }

    @Test
    fun aSheetInTheCoverShowsWhatItIsGivenAnew() {
        touch = true
        sheet()
        follows("Other sheet words", "Sheet words") { sheetContent = lines("Other sheet words") }
    }

    @Test
    fun aSheetInItsOwnWindowShowsWhatItIsGivenAnew() {
        inside = false
        sheet()
        follows("Other sheet words", "Sheet words") { sheetContent = lines("Other sheet words") }
    }

    @Test
    fun aSheetInTheCoverIsPutAwayFromItsHandleWithTheLatestDismissItWasGiven() {
        touch = true
        sheet()
        compose.runOnIdle { onDismiss = { told += "second" } }
        compose.onNodeWithContentDescription(DRAG_HANDLE).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
        assertEquals(listOf("second"), told)
    }

    @Test
    fun aSheetInItsOwnWindowIsPutAwayWithTheLatestDismissItWasGiven() {
        inside = false
        sheet()
        compose.runOnIdle { onDismiss = { told += "second" } }
        backInItsWindow()
        assertEquals(listOf("second"), told)
    }

    @Test
    fun aSheetInsideTheScreenTakesItsHandleAsTouchComesAndGoes() {
        sheet()
        compose.onNodeWithContentDescription(DRAG_HANDLE).assertDoesNotExist()
        compose.runOnIdle { touch = true }
        compose.onNodeWithContentDescription(DRAG_HANDLE).assertExists()
        compose.runOnIdle { touch = false }
        compose.onNodeWithContentDescription(DRAG_HANDLE).assertDoesNotExist()
        compose.onNodeWithText("Sheet words").assertExists()
    }

    @Test
    fun aSheetPutAwayGivesTheRemoteBackToTheOpenerItWasGiven() {
        twoButtons()
        sheetContent = { Button(onClick = {}) { Text("In the sheet") } }
        room { ScreenSheet(onDismiss, opener, sheetContent) }
        compose.onNodeWithText("In the sheet").assertIsFocused()
        back()
        compose.onNodeWithText("In the sheet").assertDoesNotExist()
        compose.onNodeWithText("Opener").assertIsFocused()
    }

    @Test
    fun anAlertMovesIntoTheScreenAndBackOutAsWhereItIsDrawnChanges() {
        inside = false
        alert()
        assertEquals(2, roots())
        compose.runOnIdle { inside = true }
        assertEquals(1, roots())
        compose.onNodeWithText("Words").assertExists()
        compose.runOnIdle { inside = false }
        assertEquals(2, roots())
        compose.onNodeWithText("Words").assertExists()
    }

    @Test
    fun theScreenUnderTheRoomForOverlaysShowsWhatItIsGivenAnew() {
        screenContent = words("Screen")
        // The screen given itself, not read inside another: each one given is another to Compose.
        compose.setContent { CrosstuneTheme { WithOverlays(inside, overlays, touch, screenContent) } }
        follows("Another screen", "Screen") { screenContent = words("Another screen") }
        compose.runOnIdle { inside = false }
        follows("A third screen", "Another screen") { screenContent = words("A third screen") }
    }

    @Test
    fun theRoomOverTheScreenGivenAnewTakesTheAlertAndIsToldWhenItGoes() {
        onDismiss = { shown = false }
        alert()
        compose.runOnIdle { overlays = Overlays { told += "new room put away"; false } }
        // The alert moved into the new room: still on the screen, and the old one was told it went.
        compose.onNodeWithText("Words").assertExists()
        assertEquals(listOf("put away"), told)
        back()
        compose.onNodeWithText("Words").assertDoesNotExist()
        assertEquals(listOf("put away", "new room put away"), told)
    }

    @Test
    fun theRoomOverTheScreenGivenAnewTakesTheSheetAndIsToldWhenItGoes() {
        onDismiss = { shown = false }
        sheet()
        compose.runOnIdle { overlays = Overlays { told += "new room put away"; false } }
        compose.onNodeWithText("Sheet words").assertExists()
        assertEquals(listOf("put away"), told)
        back()
        compose.onNodeWithText("Sheet words").assertDoesNotExist()
        assertEquals(listOf("put away", "new room put away"), told)
    }

    private companion object {
        const val DRAG_HANDLE = "Drag handle"
    }
}

package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.click
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Dialogs and sheets as windows, and, on a TV, drawn inside the screen where the remote can reach them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenOverlaysTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var alert by mutableStateOf(true)
    private var dismissed = 0
    private var confirmed = 0

    private fun screen(inside: Boolean, touch: Boolean = false, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        val keys = LocalInputModeManager.current
        remember { keys.requestInputMode(InputMode.Keyboard) }
        CrosstuneTheme { WithOverlays(inside, rememberOverlays { false }, touch) { Box { content() } } }
    }

    @Test
    fun whereDialogsAreWindowsTheyAreAndTheScreenIsLeftAlone() {
        screen(inside = false) {
            Column {
                Text("Behind")
                if (alert) ScreenAlert({ dismissed++ }, { Button(onClick = { confirmed++ }) { Text("Yes") } }, title = { Text("Title") }, text = { Text("Words") })
            }
        }
        compose.onNodeWithText("Behind").assertExists()
        compose.onNodeWithText("Title").assertExists()
        compose.onNodeWithText("Words").assertExists()
        compose.onNodeWithText("Yes").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun whereDialogsAreWindowsASheetIsOneToo() {
        screen(inside = false) {
            ScreenSheet({ dismissed++ }) { Text("Sheet words") }
        }
        compose.onNodeWithText("Sheet words").assertExists()
    }

    @Test
    fun insideTheScreenAnAlertHasItsIconTitleTextAndBothButtons() {
        screen(inside = true) {
            Text("Behind")
            ScreenAlert({ dismissed++ }, { Button(onClick = { confirmed++ }) { Text("Yes") } }, dismissButton = { Button(onClick = { dismissed++ }) { Text("No") } },
                icon = { Text("Icon") }, title = { Text("Title") }, text = { Text("Words") })
        }
        listOf("Behind", "Icon", "Title", "Words", "Yes", "No").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("No").performClick()
        assertEquals(1, dismissed)
        compose.onNodeWithText("Yes").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun anAlertWithOnlyAButtonHasNoIconTitleOrText() {
        screen(inside = true) {
            ScreenAlert({ dismissed++ }, { Button(onClick = { confirmed++ }) { Text("Ok") } })
        }
        compose.onNodeWithText("Ok").assertExists()
    }

    @Test
    fun anAlertWithATitleAndNoIconStartsItAtTheStart() {
        screen(inside = true) {
            ScreenAlert({ dismissed++ }, { Button(onClick = {}) { Text("Ok") } }, title = { Text("Title") })
        }
        compose.onNodeWithText("Title").assertExists()
    }

    @Test
    fun backPutsAnAlertAwayAndSoDoesATapBesideIt() {
        screen(inside = true) {
            ScreenAlert({ dismissed++ }, { Button(onClick = {}) { Text("Ok") } }, text = { Text("Words") })
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, dismissed)
        // The corner is the scrim's, beside the dialog.
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(2, dismissed)
    }

    @Test
    fun aSheetInsideTheScreenIsPutAwayByBackOrATapBesideIt() {
        screen(inside = true) {
            ScreenSheet({ dismissed++ }) { Text("Sheet words") }
        }
        compose.onNodeWithText("Sheet words").assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, dismissed)
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(2, dismissed)
    }

    @Test
    fun putAwayTheRemoteGoesBackToWhatOpenedIt() {
        val opener = FocusRequester()
        screen(inside = true) {
            Button(onClick = {}, modifier = Modifier.focusRequester(opener)) { Text("Opener") }
            if (alert) ScreenAlert({ alert = false }, { Button(onClick = { alert = false }) { Text("Ok") } }, opener = opener)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Ok").assertIsFocused()
        compose.onNodeWithText("Ok").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Ok").assertCountEquals(0)
        compose.onNodeWithText("Opener").assertIsFocused()
    }

    @Test
    fun anOverlayOpenedFromAnotherOneGivesTheRemoteBackToIt() {
        var second by mutableStateOf(true)
        screen(inside = true) {
            Button(onClick = {}) { Text("Screen") }
            ScreenAlert({ alert = false }, { Button(onClick = {}) { Text("First") } })
            if (second) ScreenAlert({ second = false }, { Button(onClick = { second = false }) { Text("Second") } })
        }
        compose.waitForIdle()
        compose.onNodeWithText("Second").assertIsFocused()
        compose.onNodeWithText("Second").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("First").assertIsFocused()
    }

    @Test
    fun theRemoteCantWanderFromAnOverlayToTheScreenBehindIt() {
        screen(inside = true) {
            Column {
                Button(onClick = {}) { Text("Behind") }
                ScreenAlert({ dismissed++ }, { Button(onClick = {}) { Text("Ok") } })
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Ok").assertIsFocused()
        compose.onNodeWithText("Ok").performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Ok").performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        compose.onNodeWithText("Ok").assertIsFocused()
    }

    /** A sheet in the cover, with lines enough to scroll, open till it's put away. */
    private fun coverSheet(touch: Boolean = true) = screen(inside = true, touch = touch) {
        if (alert) ScreenSheet({ dismissed++; alert = false }) {
            Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
        }
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private val handle get() = compose.onNodeWithContentDescription(DRAG_HANDLE)

    @Test
    fun inTheCoverASheetHasMaterialsHandleAndSwipedDownByItGoes() {
        coverSheet()
        val open = top("Line 0")
        // Pulled a little and let go slowly, it goes back up, still open.
        handle.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 2f), delayMillis = 100) }
        }
        compose.waitForIdle()
        assertTrue(top("Line 0") > open)
        handle.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Line 0"))
        // Swiped down, it goes, as Material's does.
        handle.performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, dismissed)
        compose.onAllNodesWithText("Line 0").assertCountEquals(0)
    }

    @Test
    fun inTheCoverASheetIsPutAwayFromItsHandleByAScreenReader() {
        coverSheet()
        handle.performSemanticsAction(SemanticsActions.Dismiss)
        assertEquals(1, dismissed)
    }

    @Test
    fun theHandlesDismissActionSaysItWasDone() {
        coverSheet()
        assertTrue(requireNotNull(handle.fetchSemanticsNode().config[SemanticsActions.Dismiss].action).invoke())
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverTheHandleIsWhereASheetStartsAndOnATvItsContentLeavesRoomAtTheTop() {
        coverSheet()
        // The words follow the handle at once.
        assertTrue(top("Line 0") - handle.fetchSemanticsNode().boundsInRoot.bottom < with(compose.density) { 23.dp.toPx() })
    }

    @Test
    fun onATvASheetsContentLeavesRoomAtTheTopWhereThePhonesHasItsHandle() {
        coverSheet(touch = false)
        // The sheet starts 48 dp down, and its content 24 dp below that.
        assertTrue(top("Line 0") >= with(compose.density) { 72.dp.toPx() })
    }

    @Test
    fun inTheCoverASheetPulledDownFromTheTopOfWhatsInItGoes() {
        coverSheet()
        compose.onNodeWithText("Line 2").performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverASheetPulledDownThenBackUpStaysOpenAndScrollsOnAfter() {
        coverSheet()
        val open = top("Line 0")
        // Down a little from the top of its lines: the sheet follows the finger.
        compose.onNodeWithText("Line 2").performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 2f), delayMillis = 100) }
        }
        compose.waitForIdle()
        assertTrue(top("Line 0") > open)
        // Then back up past where it started, let go slowly.
        compose.onNodeWithText("Line 2").performTouchInput {
            repeat(STEPS * 2) { moveBy(Offset(0f, -4f), delayMillis = 100) }
            up()
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        // The sheet went back up first, and only then did its lines scroll.
        assertTrue(top("Line 0") < open)
        // Flicked up, its lines scroll on, the sheet staying.
        compose.onNodeWithText("Line 4").performTouchInput { swipeUp(startY = centerY, endY = centerY - 200f, durationMillis = 100) }
        compose.waitForIdle()
        assertEquals(0, dismissed)
    }

    /** A sheet in the cover, as [coverSheet] is, on a screen whose density [density] changes: [content] is what's in it. */
    private fun denseSheet(density: () -> Float, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(density())) {
            CrosstuneTheme {
                WithOverlays(true, rememberOverlays { false }, true) {
                    Box { if (alert) ScreenSheet({ dismissed++; alert = false }) { content() } }
                }
            }
        }
    }

    @Test
    fun inTheCoverASheetHeldOpenGoesOnToBeHeldSoFarAfterTheScreensDensityGrows() {
        var density by mutableStateOf(1f)
        denseSheet({ density }) { Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } } }
        // Far is 56 dp: at 3 pixels to the dp that's 168. A pull of 100 slowly, short of it, from the top of the lines, and
        // then from the handle, leaves the sheet where it is. At the first density it would have been put away.
        density = 3f
        compose.waitForIdle()
        val open = top("Line 0")
        compose.onNodeWithText("Line 2").performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 10f), delayMillis = 100) }
        }
        compose.waitForIdle()
        assertTrue(top("Line 0") > open)
        compose.onNodeWithText("Line 2").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Line 0"))
        handle.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 10f), delayMillis = 100) }
            up()
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Line 0"))
    }

    @Test
    fun aChangeOfDensityDoesNotComposeASheetsContentAgainWhenItIsTheSame() {
        var density by mutableStateOf(1f)
        var composed = 0
        denseSheet({ density }) {
            SideEffect { composed++ }
            Text("Line 0")
        }
        assertEquals(1, composed)
        density = 3f
        compose.waitForIdle()
        assertEquals(1, composed)
    }

    @Test
    fun inTheCoverAPullTheSystemTakesBackSendsTheSheetBackUpAndDoesNotPutItAway() {
        coverSheet()
        val open = top("Line 0")
        // From the handle, past far, and Android takes the touch, as it does to hand it to a gesture.
        handle.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 20f), delayMillis = 100) }
        }
        compose.waitForIdle()
        assertTrue(top("Line 0") > open)
        handle.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Line 0"))
        // The same from the top of the lines.
        compose.onNodeWithText("Line 2").performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 20f), delayMillis = 100) }
        }
        compose.waitForIdle()
        assertTrue(top("Line 0") > open)
        compose.onNodeWithText("Line 2").performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Line 0"))
    }

    @Test
    fun inTheCoverAScrollThatIsNoFingersLeavesTheSheetWhereItIs() {
        coverSheet()
        val open = top("Line 0")
        val lines = compose.onNode(hasScrollAction())
        // A little way down the lines, then up again by a screen reader, farther than they went.
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 30f) }
        compose.waitForIdle()
        assertTrue(top("Line 0") < open)
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -500f) }
        compose.waitForIdle()
        assertEquals(open, top("Line 0"))
        assertEquals(0, dismissed)
    }

    @Test
    fun inTheCoverASheetIsPulledDownFromWhatDoesNotScrollInItAsWellAsFromTheHandle() {
        screen(inside = true, touch = true) {
            if (alert) ScreenSheet({ dismissed++; alert = false }) {
                Text("Header")
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.onNodeWithText("Header").performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun onATvASheetHasNoHandleAsTheRemoteCantDragIt() {
        coverSheet(touch = false)
        compose.onNodeWithText("Line 0").assertExists()
        compose.onAllNodesWithContentDescription(DRAG_HANDLE).assertCountEquals(0)
        // Nor is it dragged.
        compose.onNodeWithText("Line 2").performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        assertEquals(0, dismissed)
    }

    private companion object {
        const val LINES = 60
        const val STEPS = 10
        /** Material's own words for its handle. */
        const val DRAG_HANDLE = "Drag handle"
    }
}

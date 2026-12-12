package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * What a TV draws in the screen, dialogs and sheets, with a field typed in over the keyboard, moved through with a
 * remote (Issue #1530). A 1080p TV is 960 x 540 dp, and its keyboard can leave a dialog less room than its icon,
 * title and buttons take.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
class TvKeyboardRoomTest {

    @get:Rule
    val composeRule = createRemoteComposeRule()

    private fun string(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private lateinit var view: View

    private val room = KeyboardRoom(composeRule) { view }

    private var screen: ActivityController<ComponentActivity>? = null

    @After
    fun closeScreen() {
        screen?.pause()?.stop()?.destroy()
    }

    /** [content] over a page, drawn in the screen as on a TV, under a status bar. */
    private fun show(content: @Composable () -> Unit) {
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        screen = shown
        shown.get().setContent {
            view = LocalView.current
            CrosstuneTheme {
                WithOverlays(inside = true, rememberOverlays { false }, touch = false) {
                    // A page, which makes room for the keyboard as the app's do, so the keyboard is heard before a dialog opens.
                    Box(Modifier.fillMaxSize().imePadding())
                    content()
                }
            }
        }
        room.keyboard(0.dp)
    }

    private fun reportDialog() = show { SongReportDialog(null, onSend = {}, onDismiss = {}) }

    private val comment = hasSetTextAction()

    private val send = hasText(string(R.string.report_send)) and hasClickAction()

    @Test
    fun aDialogWithLessRoomThanItTakesShowsItsFieldWholeAndKeepsItsButtons() {
        reportDialog()
        // A field is a little shorter without the focus.
        val unfocused = room.heightOf(comment)
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        val sendHeight = room.heightOf(send)
        room.keyboard(KEYBOARD)
        room.assertShows("the comment", comment, KEYBOARD, height)
        // Send, under the keyboard, is brought over it as the remote moves there.
        composeRule.onNode(send).requestFocus()
        composeRule.onNode(send).assertIsFocused()
        room.assertShows("Send", send, KEYBOARD, sendHeight)
        // The keyboard gone, the remote is still on Send, in sight, and the field shows too, with the room back.
        room.keyboard(0.dp)
        composeRule.onNode(send).assertIsFocused()
        room.assertShows("Send, the keyboard gone", send, 0.dp, sendHeight)
        room.assertShows("the comment, the keyboard gone", comment, 0.dp, unfocused)
    }

    /** What has the remote outside the text, as Send, stays in sight as the room shrinks, as a field in it does. */
    @Test
    fun theButtonWithTheRemoteStaysInSightAsTheKeyboardComes() {
        reportDialog()
        composeRule.onNode(send).requestFocus()
        val height = room.heightOf(send)
        room.keyboard(KEYBOARD)
        composeRule.onNode(send).assertIsFocused()
        room.assertShows("Send", send, KEYBOARD, height)
    }

    @Test
    fun theFieldTypedInKeepsTheRemoteAsTheKeyboardComesAndGoes() {
        reportDialog()
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        val sendHeight = room.heightOf(send)
        room.keyboard(KEYBOARD)
        room.keyboard(0.dp)
        // Laid out as before the keyboard: the field still has the remote, and the buttons show under it.
        composeRule.onNode(comment).assertIsFocused()
        room.assertShows("the comment, the keyboard gone", comment, 0.dp, height)
        room.assertShows("Send, the keyboard gone", send, 0.dp, sendHeight)
    }

    /**
     * With the keyboard down, a text too long for the screen scrolls on its own to its last line, and the dialog's title
     * and buttons stay in sight around it.
     */
    @Test
    fun withTheKeyboardDownALongTextScrollsOnItsOwnUnderTheButtons() {
        show {
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = { Column { repeat(80) { Text("Line ${it + 1}") } } }
            )
        }
        val ok = hasText("OK") and hasClickAction()
        val okHeight = room.heightOf(ok)
        val title = hasText("Title")
        val titleHeight = room.heightOf(title)
        val last = hasText("Line 80")
        // As tall as the first: with no room left for it, it would be squashed to nothing.
        val lastHeight = room.heightOf(hasText("Line 1"))
        room.assertShows("OK", ok, 0.dp, okHeight)
        // The title too: were the whole dialog to scroll, the remote on OK would take the title off the top.
        room.assertShows("the title", title, 0.dp, titleHeight)
        composeRule.onNode(last).performScrollTo()
        room.assertShows("the last line", last, 0.dp, lastHeight)
        room.assertShows("OK, at the last line", ok, 0.dp, okHeight)
        room.assertShows("the title, at the last line", title, 0.dp, titleHeight)
    }

    /**
     * A field under the fold of a dialog comes into view as a keyboard comes up in one step, as a TV's can, with no
     * frames of it rising in between.
     */
    @Test
    fun aWrongReadingsFieldComesIntoViewWithAKeyboardUpInOneStep() {
        show { WrongReadingDialog(Word("花", "か", "ka"), listOf("か"), null, onSend = {}, onDismiss = {}) }
        val right = hasSetTextAction()
        composeRule.onNode(right).requestFocus()
        val height = room.heightOf(right)
        room.keyboard(KEYBOARD)
        room.assertShows("Right reading", right, KEYBOARD, height)
    }

    @Test
    fun aFieldUnderLinesOfTextComesIntoViewWithAKeyboardUpInOneStep() {
        show {
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = {
                    Column {
                        Text(List(5) { "A line of what the dialog says." }.joinToString("\n"))
                        OutlinedTextField(value = "", onValueChange = {}, label = { Text("Ask") })
                    }
                }
            )
        }
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        room.keyboard(KEYBOARD)
        room.assertShows("the field", comment, KEYBOARD, height)
    }

    /** A dialog with [lines] of text and a field under them, the remote on the field. */
    private fun fieldUnder(lines: Int) {
        show {
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = {
                    Column {
                        repeat(lines) { Text("Line ${it + 1}") }
                        OutlinedTextField(value = "", onValueChange = {}, label = { Text("Ask") })
                    }
                }
            )
        }
        composeRule.onNode(comment).requestFocus()
    }

    /**
     * A field under more text than the dialog shows, the text scrolled on its own to show it, stays in sight as a keyboard
     * rises 15 dp at a time, as an animated one does, and as it goes down again.
     */
    private fun staysInSightAsTheKeyboardMovesInSteps(lines: Int) {
        fieldUnder(lines)
        val height = room.heightOf(comment)
        room.assertShows("the field, the keyboard down", comment, 0.dp, height)
        val steps = (1..KEYBOARD.value.toInt() / 15).map { (it * 15).dp }
        (steps + steps.reversed().drop(1) + 0.dp).forEach { tall ->
            room.keyboard(tall)
            room.assertShows("the field, the keyboard $tall tall", comment, tall, height)
        }
    }

    @Test
    fun aFieldUnderTenLinesStaysInSightAsTheKeyboardMovesInSteps() = staysInSightAsTheKeyboardMovesInSteps(10)

    @Test
    fun aFieldUnderThirtyLinesStaysInSightAsTheKeyboardMovesInSteps() = staysInSightAsTheKeyboardMovesInSteps(30)

    /** Moving from one field to another inside a focus group in the dialog's text keeps the new field in sight. */
    @Test
    fun aSecondFieldInAFocusGroupStaysInSightAsTheKeyboardMovesInSteps() {
        show {
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = {
                    Column(Modifier.focusGroup()) {
                        repeat(30) { Text("Top ${it + 1}") }
                        OutlinedTextField(value = "", onValueChange = {}, label = { Text("First") })
                        repeat(30) { Text("Middle ${it + 1}") }
                        OutlinedTextField(value = "", onValueChange = {}, label = { Text("Second") })
                    }
                }
            )
        }
        val first = hasSetTextAction() and hasText("First")
        val second = hasSetTextAction() and hasText("Second")
        composeRule.onNode(first).requestFocus()
        composeRule.onNode(second).requestFocus()
        composeRule.onNode(second).assertIsFocused()
        val height = room.heightOf(second)
        room.assertShows("the second field, the keyboard down", second, 0.dp, height)
        val steps = (1..KEYBOARD.value.toInt() / 15).map { (it * 15).dp }
        (steps + steps.reversed().drop(1) + 0.dp).forEach { tall ->
            room.keyboard(tall)
            room.assertShows("the second field, the keyboard $tall tall", second, tall, height)
        }
    }

    /** A child brought into view earlier and then removed does not crash when another field is kept in sight. */
    @Test
    fun aDetachedBringIntoViewChildDoesNotCrashWhenTheKeyboardRises() {
        var showEarlier by mutableStateOf(true)
        val requester = BringIntoViewRequester()
        lateinit var scope: CoroutineScope
        show {
            scope = rememberCoroutineScope()
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = {
                    Column {
                        if (showEarlier) Box(Modifier.size(48.dp).bringIntoViewRequester(requester))
                        repeat(30) { Text("Line ${it + 1}") }
                        OutlinedTextField(value = "", onValueChange = {}, label = { Text("Ask") })
                    }
                }
            )
        }
        val ok = hasText("OK") and hasClickAction()
        composeRule.onNode(ok).requestFocus()
        composeRule.runOnIdle { scope.launch { requester.bringIntoView(Rect(0f, 0f, 10f, 10f)) } }
        composeRule.waitForIdle()
        composeRule.runOnIdle { showEarlier = false }
        composeRule.waitForIdle()
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        room.keyboard(15.dp)
        room.assertShows("the field, the keyboard 15 dp tall", comment, 15.dp, height)
        room.keyboard(KEYBOARD)
        room.assertShows("the field, the keyboard up", comment, KEYBOARD, height)
    }

    /** A dialog opened with the keyboard already up shows what the remote starts on. */
    @Test
    fun aDialogOpenedOverTheKeyboardShowsWhatHasTheRemote() {
        var open by mutableStateOf(false)
        show { if (open) SongReportDialog(null, onSend = {}, onDismiss = {}) }
        room.keyboard(KEYBOARD)
        composeRule.runOnIdle { open = true }
        composeRule.waitForIdle()
        val first = isFocused()
        room.assertShows("what has the remote", first, KEYBOARD, room.heightOf(first))
    }

    /** Where the room over the keyboard holds the whole dialog, its field shows whole over the keyboard, with nothing to scroll. */
    @Test
    @Config(qualifiers = "w960dp-h800dp")
    fun aDialogsFieldShowsOverTheKeyboardWhereTheDialogFits() {
        reportDialog()
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        room.keyboard(ROOMY_KEYBOARD)
        room.assertShows("the comment", comment, ROOMY_KEYBOARD, height)
    }

    /** A sheet's content scrolls, as the app's sheets' does, so the field typed in is kept in sight as the room shrinks. */
    @Test
    fun aSheetsFieldShowsOverTheKeyboard() {
        show {
            ScreenSheet(onDismiss = {}) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
                    Spacer(Modifier.height(200.dp))
                    OutlinedTextField(value = "", onValueChange = {}, label = { Text("Ask") })
                }
            }
        }
        composeRule.onNode(comment).requestFocus()
        val height = room.heightOf(comment)
        room.keyboard(KEYBOARD)
        room.assertShows("the field", comment, KEYBOARD, height)
    }

    private companion object {
        /** Over the middle of a 540 dp screen, leaving a dialog less room than its icon, title and buttons. */
        val KEYBOARD = 300.dp

        /** Over the middle of an 800 dp screen, leaving the dialog room enough. */
        val ROOMY_KEYBOARD = 400.dp
    }
}

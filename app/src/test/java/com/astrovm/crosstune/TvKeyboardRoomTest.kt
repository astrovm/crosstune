package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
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
                WithOverlays(inside = true, rememberOverlays { false }) {
                    Box(Modifier.fillMaxSize())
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

    /** With the keyboard down, a text too long for the screen scrolls on its own, and the dialog's buttons stay in sight under it. */
    @Test
    fun withTheKeyboardDownALongTextScrollsOnItsOwnUnderTheButtons() {
        show {
            ScreenAlert(
                onDismissRequest = {},
                confirmButton = { TextButton(onClick = {}) { Text("OK") } },
                title = { Text("Title") },
                text = { Text(List(80) { "A line of what the dialog says." }.joinToString("\n")) }
            )
        }
        val ok = hasText("OK") and hasClickAction()
        room.assertShows("OK", ok, 0.dp, room.heightOf(ok))
        // The title too: were the whole dialog to scroll, the remote on OK would take the title off the top.
        val title = hasText("Title")
        room.assertShows("the title", title, 0.dp, room.heightOf(title))
    }

    /** Where the room over the keyboard holds the whole dialog, its text keeps scrolling on its own, as with the keyboard down. */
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

package com.astrovm.crosstune

import android.content.Context
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * While the keyboard is up in a window wide and short, like a phone on its side, a page's top bar gives way to the field
 * typed in (Issue #1530), and it stays in reach beside the page: its back arrow placed, for a remote, a keyboard and the
 * screen reader, and its title read (Issue #1555).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w914dp-h411dp")
class BarInReachTest {

    @get:Rule
    val composeRule = createRemoteComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private lateinit var view: View

    private val room = KeyboardRoom(composeRule) { view }

    private var screen: ActivityController<ComponentActivity>? = null

    @After
    fun closeScreen() {
        screen?.pause()?.stop()?.destroy()
    }

    private fun show(content: @Composable () -> Unit) {
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        screen = shown
        shown.get().setContent {
            view = LocalView.current
            CrosstuneTheme { content() }
        }
        // The status bar, there from the start.
        room.keyboard(0.dp)
    }

    private val back = hasContentDescription(string(R.string.back_button)) and hasClickAction()

    private fun placed(node: SemanticsMatcher) = composeRule.onNode(node).fetchSemanticsNode().layoutInfo.isPlaced

    @Test
    fun theBackArrowAndTitleStayInReachBesideTheFieldTypedIn() {
        show { SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources") }
        composeRule.onNode(hasText(string(R.string.add_custom_destination_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        // The whole form in sight, as it opens.
        composeRule.onNode(hasText(string(R.string.add_button)) and hasClickAction()).performScrollTo()
        val name = hasSetTextAction() and hasText(string(R.string.custom_name_label))
        val arrowHeight = room.heightOf(back)
        val arrowWidth = composeRule.onNode(back).getUnclippedBoundsInRoot().width
        composeRule.onNode(name).requestFocus()
        val height = room.heightOf(name)
        room.keyboard(SHORT_KEYBOARD)
        room.assertShows("Name", name, SHORT_KEYBOARD, height)
        assertTrue("the back arrow placed", placed(back))
        room.assertShows("the back arrow", back, SHORT_KEYBOARD, arrowHeight)
        // Beside the page, not over it.
        val arrow = composeRule.onNode(back).getUnclippedBoundsInRoot()
        val field = composeRule.onNode(name).getUnclippedBoundsInRoot()
        assertTrue("the arrow at $arrow, beside the field at $field", arrow.right <= field.left)
        assertEquals("the arrow as wide as before", arrowWidth.value, arrow.width.value, 0.5f)
        val title = hasText(string(R.string.settings_links_title))
        assertTrue("the title placed", placed(title))
        composeRule.onNode(back).requestFocus()
        composeRule.onNode(back).assertIsFocused()
    }

    /**
     * Beside the page there must be room for the bar at its narrowest, here an arrow 48 dp wide with 4 dp at each side and
     * no title: with less, it gives way whole.
     */
    @Test
    fun theBarStaysBesideThePageWhereItHasRoomAtItsNarrowest() {
        var width by mutableIntStateOf(with(composeRule.density) { (ContentMaxWidth + 56.dp * 2).roundToPx() })
        show {
            Box(Modifier.layout { measurable, constraints ->
                val page = measurable.measure(Constraints.fixed(width, constraints.maxHeight))
                layout(page.width, page.height) { page.place(0, 0) }
            }) {
                Page(title = "", navigationIcon = { Box(Modifier.size(48.dp).semantics { contentDescription = "Arrow" }.focusable()) }) {
                    Text("Page")
                }
            }
        }
        val arrow = hasContentDescription("Arrow")
        room.keyboard(SHORT_KEYBOARD)
        assertTrue("placed with 56 dp beside the page", placed(arrow))
        composeRule.runOnIdle { width -= 2 }
        composeRule.waitForIdle()
        assertFalse("gone with less", placed(arrow))
    }

    private companion object {
        /** Leaves 120 dp of the 411 over it. */
        val SHORT_KEYBOARD = 291.dp
    }
}

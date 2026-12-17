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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
     * no title: with less, it's over the page, and scrolls with it (Issue #1625).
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
        val words = composeRule.onNode(hasText("Page")).getUnclippedBoundsInRoot()
        assertTrue("beside the page's words at $words", composeRule.onNode(arrow).getUnclippedBoundsInRoot().bottom > words.top)
        composeRule.runOnIdle { width -= 2 }
        composeRule.waitForIdle()
        val over = composeRule.onNode(arrow).getUnclippedBoundsInRoot()
        val under = composeRule.onNode(hasText("Page")).getUnclippedBoundsInRoot()
        assertTrue("with less, the arrow at $over, over the page's words at $under", placed(arrow) && over.bottom <= under.top)
    }

    /**
     * In a window too narrow for the bar beside the page, as a split screen 500 dp wide, it scrolls with the page while
     * the keyboard is up: the field typed in shows over the keyboard, and the back arrow is a scroll back up away by touch,
     * or the remote's way up, which brings it back in sight (Issue #1625). It went away whole, out of reach.
     */
    @Test
    @Config(qualifiers = "w500dp-h411dp")
    fun inAWindowTooNarrowForTheBarBesideThePageItScrollsWithThePage() {
        lateinit var focus: FocusManager
        show {
            focus = LocalFocusManager.current
            SettingsScreen(UiState(), ScreenActions(), onBack = {}, openSource = "sources")
        }
        composeRule.onNode(hasText(string(R.string.add_custom_destination_button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        val name = hasSetTextAction() and hasText(string(R.string.custom_name_label))
        val arrowHeight = room.heightOf(back)
        composeRule.onNode(name).requestFocus()
        val height = room.heightOf(name)
        room.keyboard(SHORT_KEYBOARD)
        room.assertShows("Name", name, SHORT_KEYBOARD, height)
        assertTrue("the back arrow placed", placed(back))
        assertTrue("the title placed", placed(hasText(string(R.string.settings_links_title))))
        assertFalse("the back arrow scrolled out of sight with the page", room.shows(back, SHORT_KEYBOARD, arrowHeight))
        // By touch: the page dragged back down to its top brings the bar with it.
        val page = composeRule.onNode(hasScrollAction() and hasAnyDescendant(name))
        repeat(MOST_SWIPES) {
            if (!room.shows(back, SHORT_KEYBOARD, arrowHeight)) {
                page.performTouchInput { swipeDown() }
                composeRule.waitForIdle()
            }
        }
        room.assertShows("the back arrow, the page at its top", back, SHORT_KEYBOARD, arrowHeight)
        // By the remote: the field, still typed in, back in sight, then up, field by field, to the arrow, which comes back in sight.
        composeRule.onNode(name).performScrollTo()
        composeRule.waitForIdle()
        room.assertShows("Name, typed in again", name, SHORT_KEYBOARD, height)
        // Over the form, the page lists every app and site: up through each of them.
        var moved = true
        while (moved && composeRule.onAllNodes(back and isFocused()).fetchSemanticsNodes().isEmpty()) {
            moved = composeRule.runOnIdle { focus.moveFocus(FocusDirection.Up) }
            composeRule.waitForIdle()
        }
        composeRule.onNode(back).assertIsFocused()
        room.assertShows("the back arrow, reached by the remote", back, SHORT_KEYBOARD, arrowHeight)
    }

    private companion object {
        /** More swipes than it takes from Name to the top of the page. */
        const val MOST_SWIPES = 20

        /** Leaves 120 dp of the 411 over it. */
        val SHORT_KEYBOARD = 291.dp
    }
}

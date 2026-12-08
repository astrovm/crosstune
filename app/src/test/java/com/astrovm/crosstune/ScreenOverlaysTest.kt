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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isNotFocusable
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.click
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import org.junit.After
import java.util.Locale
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
    private var contentShown by mutableStateOf(true)
    private var dismissed = 0
    private var confirmed = 0

    private fun screen(inside: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        val keys = LocalInputModeManager.current
        remember { keys.requestInputMode(InputMode.Keyboard) }
        CrosstuneTheme { WithOverlays(inside, rememberOverlays { false }) { Box { if (contentShown) content() } } }
    }

    @After
    fun putAwayTheFixtureBeforeRemovingItsScreen() {
        compose.runOnIdle { contentShown = false }
        compose.waitForIdle()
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
        val icon = compose.onNodeWithText("Icon").getBoundsInRoot()
        val title = compose.onNodeWithText("Title").getBoundsInRoot()
        assertEquals((icon.left.value + icon.right.value) / 2, (title.left.value + title.right.value) / 2, 1f)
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
            ScreenAlert({ dismissed++ }, { Button(onClick = {}) { Text("Ok") } },
                title = { Text("Title") }, text = { Text("Words") })
        }
        val title = compose.onNodeWithText("Title").getBoundsInRoot()
        val words = compose.onNodeWithText("Words").getBoundsInRoot()
        assertEquals(words.left.value, title.left.value, 1f)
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
    fun aSheetInsideTheScreenHasACloseLabelAndActionForTalkBackThatTheRemoteDoesNotStopOn() {
        screen(inside = true) {
            ScreenSheet({ dismissed++ }) { Text("Sheet words") }
        }
        val close = compose.onNode(hasContentDescription("Close sheet"))
        close.assert(isNotFocusable())
        // TalkBack is told the click was handled.
        assertEquals(true, clickLabelled("Close sheet"))
        assertEquals(1, dismissed)
    }

    /** What the scrim's label does when TalkBack clicks it, as the framework would: the result says whether it was handled. */
    private fun clickLabelled(label: String) = compose.onNode(hasContentDescription(label)).fetchSemanticsNode().config[SemanticsActions.OnClick].action?.invoke()

    @Test
    fun aSheetInsideTheScreenPutsAwayWithTheLatestDismissItWasGivenBothByTheLabelAndByATapBesideIt() {
        var dismiss by mutableStateOf<() -> Unit>({ dismissed++ })
        screen(inside = true) { ScreenSheet(dismiss) { Text("Sheet words") } }
        // Only what it puts away with changes, not the words of its label.
        dismiss = { confirmed++ }
        compose.waitForIdle()
        assertEquals(true, clickLabelled("Close sheet"))
        assertEquals(1, confirmed)
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(2, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun aSheetInsideTheScreenReadsTheLabelOfALanguageItIsChangedTo() {
        var language by mutableStateOf(Locale.US)
        compose.setContent {
            val base = LocalContext.current
            val configuration = LocalConfiguration.current
            val resources = remember(language, configuration) {
                base.createConfigurationContext(Configuration(configuration).apply { setLocale(language) }).resources
            }
            CompositionLocalProvider(LocalConfiguration provides resources.configuration, LocalResources provides resources) {
                CrosstuneTheme { WithOverlays(true, rememberOverlays { false }) { Box { ScreenSheet({ dismissed++ }) { Text("Sheet words") } } } }
            }
        }
        compose.onNode(hasContentDescription("Close sheet")).assertExists()
        // The same dismiss, so only the label has changed, and the scrim has to say the new one.
        language = Locale.GERMAN
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription("Close sheet")).assertCountEquals(0)
        assertEquals(true, clickLabelled("Ansicht am unteren Rand schließen"))
        assertEquals(1, dismissed)
    }

    /**
     * TalkBack reads a traversal group's children by their traversal index, lowest first, and those of one index
     * from the top of the screen down. The scrim fills the screen from the top, so it is read first unless its
     * index is above the sheet's, as Material's own is.
     */
    @Test
    fun aSheetInsideTheScreenIsReadBeforeItsCloseLabel() {
        screen(inside = true) { ScreenSheet({ dismissed++ }) { Text("Sheet words") } }
        val scrim = compose.onNode(hasContentDescription("Close sheet"), useUnmergedTree = true).fetchSemanticsNode()
        val group = checkNotNull(scrim.parent) { "Expected the scrim to have a parent" }
        assertEquals(true, group.config.getOrNull(SemanticsProperties.IsTraversalGroup))
        val order = group.children.sortedWith(
            compareBy<SemanticsNode> { it.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f }
                .thenBy { it.boundsInRoot.top }
                .thenBy { it.boundsInRoot.left }
        )
        assertEquals(2, order.size)
        assertEquals(scrim.id, order.last().id)
        assertEquals(true, "Sheet words" in order.first().words())
    }

    /**
     * Material's Surface is a container, not a traversal group, so Compose compares the scrim with the Surface's parts one
     * by one: the order of the group's children above passes however the Surface itself is indexed, while TalkBack would read
     * the scrim first if it didn't come after each word and button inside. (Robolectric gives no traversal order on the
     * accessibility node of a Compose view, so the indexes are what a test can read.)
     */
    @Test
    fun aSheetsCloseLabelIsReadAfterEachWordAndButtonInsideItAndNotOnlyAfterItsSurface() {
        screen(inside = true) {
            ScreenSheet({ dismissed++ }) {
                Text("Sheet words")
                Button(onClick = {}) { Text("Action") }
            }
        }
        val scrim = compose.onNode(hasContentDescription("Close sheet"), useUnmergedTree = true).fetchSemanticsNode()
        val sheet = checkNotNull(scrim.parent).children.first { it.id != scrim.id }
        val read = sheet.descendants().filter {
            val config = it.config
            config.contains(SemanticsProperties.Text) || config.contains(SemanticsProperties.ContentDescription) || config.contains(SemanticsActions.OnClick)
        }
        assertEquals(true, read.size >= 3)
        val after = scrim.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        read.forEach { assertEquals(it.config.toString(), true, after > (it.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)) }
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children + children.flatMap { it.descendants() }

    /** The text of a node and of all under it. */
    private fun SemanticsNode.words(): List<String> =
        (config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()) + children.flatMap { it.words() }

    @Test
    fun anAlertInsideTheScreenHasNoCloseSheetLabelOnItsScrim() {
        screen(inside = true) {
            ScreenAlert({ dismissed++ }, { Button(onClick = {}) { Text("Ok") } }, text = { Text("Words") })
        }
        compose.onNodeWithText("Words").assertExists()
        compose.onAllNodes(hasContentDescription("Close sheet")).assertCountEquals(0)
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
}

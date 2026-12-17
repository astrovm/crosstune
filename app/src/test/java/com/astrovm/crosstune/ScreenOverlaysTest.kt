package com.astrovm.crosstune

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isNotFocusable
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.util.fastAny
import org.junit.Assert.assertTrue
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

    private fun screen(inside: Boolean, touch: Boolean = false, putAway: (Boolean) -> Boolean = { false }, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        // The remote's, as a TV is: Robolectric starts as a touch screen, where buttons take no focus.
        val keys = LocalInputModeManager.current
        remember { keys.requestInputMode(InputMode.Keyboard) }
        CrosstuneTheme { WithOverlays(inside, rememberOverlays(putAway), touch) { Box { if (contentShown) content() } } }
    }

    @After
    fun putAwayTheFixtureBeforeRemovingItsScreen() {
        compose.runOnIdle { contentShown = false }
        compose.waitForIdle()
    }

    private fun menu(inside: Boolean, touch: Boolean) {
        screen(inside, touch) {
            Button(onClick = { alert = true }) { Text("Show menu") }
            ScreenMenu(null, expanded = alert, onDismissRequest = { alert = false; dismissed++ }) {
                DropdownMenuItem(text = { Text("Copy link") }, onClick = { alert = false; confirmed++ })
            }
        }
    }

    @Test
    fun backOnTheCoverMenuClosesOnlyTheMenuAndItCanBeOpenedAgain() {
        menu(inside = true, touch = true)
        handle.assertExists()
        compose.onNodeWithText("Copy link").assertExists()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(1, dismissed)
        compose.onNodeWithText("Show menu").performClick()
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun tappingAnAppInTheCoverDoesNotStartTypingInTheLinkField() {
        compose.setContent {
            CrosstuneTheme {
                WithOverlays(inside = true, overlays = rememberOverlays { false }, touch = true) {
                    TextField("Link", {})
                    ScreenMenu(null, alert, { alert = false }) {
                        DropdownMenuItem(text = { Text("SoundCloud") }, onClick = { alert = false })
                    }
                }
            }
        }
        compose.onNodeWithText("Link").assertIsNotFocused()
        compose.onNodeWithText("SoundCloud").performTouchInput { click() }
        compose.onNodeWithText("SoundCloud").assertDoesNotExist()
        compose.onNodeWithText("Link").assertIsNotFocused()
    }

    @Test
    fun usingKeysOnTheCoverReturnsFocusFromTheMenu() {
        alert = false
        screen(inside = true, touch = true) {
            Column {
                TextField("Link", {})
                val button = remember { RemoteTarget() }
                Button(onClick = { alert = true }, modifier = Modifier.remoteTarget(button)) { Text("Show menu") }
                ScreenMenu(button, expanded = alert, onDismissRequest = { alert = false }) {
                    DropdownMenuItem(text = { Text("Copy link") }, onClick = { alert = false })
                }
            }
        }
        val opener = compose.onNodeWithText("Show menu")
        opener.performSemanticsAction(SemanticsActions.RequestFocus)
        opener.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("Copy link").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        opener.assertIsFocused()
        compose.onNodeWithText("Link").assertIsNotFocused()
    }

    @Test
    fun theActivityMenuStaysAPopup() {
        menu(inside = false, touch = true)
        handle.assertDoesNotExist()
        compose.onNodeWithText("Copy link").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun theTvMenuStaysAPopup() {
        menu(inside = true, touch = false)
        handle.assertDoesNotExist()
        compose.onAllNodes(hasContentDescription("Close sheet")).assertCountEquals(0)
        compose.onNodeWithText("Copy link").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun aClosedCoverMenuShowsNothingUntilOpened() {
        alert = false
        menu(inside = true, touch = true)
        handle.assertDoesNotExist()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        compose.onAllNodes(hasContentDescription("Close sheet")).assertCountEquals(0)
        compose.onNodeWithText("Show menu").performClick()
        handle.assertExists()
        compose.onNodeWithText("Copy link").assertExists()
    }

    @Test
    fun aTapBesideTheCoverMenuPutsItAwayOnceAndItCanBeOpenedAgain() {
        menu(inside = true, touch = true)
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        handle.assertDoesNotExist()
        assertEquals(1, dismissed)
        compose.onNodeWithText("Show menu").performClick()
        handle.assertExists()
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun swipingDownTheCoverMenuPutsItAwayOnceAndItCanBeOpenedAgain() {
        menu(inside = true, touch = true)
        handle.performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(1, dismissed)
        compose.onNodeWithText("Show menu").performClick()
        compose.onNodeWithText("Copy link").performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        compose.waitForIdle()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(2, dismissed)
        compose.onNodeWithText("Show menu").performClick()
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(2, dismissed)
    }

    @Test
    fun pickingFromTheCoverMenuClosesItWithoutDismissingAndItCanBeOpenedAgain() {
        menu(inside = true, touch = true)
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        handle.assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
        compose.onNodeWithText("Show menu").performClick()
        handle.assertExists()
        compose.onNodeWithText("Copy link").performClick()
        compose.onNodeWithText("Copy link").assertDoesNotExist()
        assertEquals(2, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun aLongCoverMenuScrollsToItsLastChoice() {
        screen(inside = true, touch = true) {
            ScreenMenu(null, expanded = alert, onDismissRequest = { alert = false; dismissed++ }) {
                repeat(LINES) { index ->
                    DropdownMenuItem(text = { Text("Choice $index") }, onClick = { alert = false; confirmed++ })
                }
            }
        }
        compose.onNode(hasScrollAction()).assertExists()
        compose.onNodeWithText("Choice ${LINES - 1}").performScrollTo().performClick()
        compose.onNodeWithText("Choice 0").assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun aPopupMenuFollowsAChangedDismissAndChangedChoices() {
        var dismiss by mutableStateOf<() -> Unit>({ dismissed++ })
        var choices by mutableStateOf<@androidx.compose.runtime.Composable ColumnScope.() -> Unit>({
            DropdownMenuItem(text = { Text("First") }, onClick = {})
        })
        screen(inside = false, touch = true) {
            ScreenMenu(null, expanded = true, onDismissRequest = dismiss, content = choices)
        }
        compose.onNodeWithText("First").assertExists()
        // Only the choices change while the menu stays open.
        choices = { DropdownMenuItem(text = { Text("Second") }, onClick = {}) }
        compose.waitForIdle()
        compose.onNodeWithText("Second").assertExists()
        compose.onNodeWithText("First").assertDoesNotExist()
        // Only what puts it away changes, then Back on the menu's popup window calls the new one.
        dismiss = { confirmed++ }
        compose.waitForIdle()
        val window = (compose.onNode(isPopup()).fetchSemanticsNode().root as ViewRootForTest).view.rootView
        compose.runOnUiThread {
            window.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        }
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
    }

    @Test
    fun aCoverMenuFollowsAChangedDismiss() {
        var dismiss by mutableStateOf<() -> Unit>({ dismissed++ })
        screen(inside = true, touch = true) {
            ScreenMenu(null, expanded = true, onDismissRequest = dismiss) {
                DropdownMenuItem(text = { Text("Copy link") }, onClick = {})
            }
        }
        dismiss = { confirmed++ }
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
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
    fun anAlertInsideTheScreenDimsWhatIsUnderIt() {
        screen(inside = true) {
            Box(Modifier.fillMaxSize()) { Text("Behind") }
            if (alert) ScreenAlert({ alert = false }, { Button(onClick = {}) { Text("Ok") } }, text = { Text("Words") })
        }
        fun corner() = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(2, 2) and 0xFF
        val dimmed = corner()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertTrue("${corner()} beside it, $dimmed under it", corner() > dimmed)
    }

    @Test
    fun inTheCoverASheetDroppedWhileItGoesOutLeavesNothingThatPutsItAwayOnALaterTouch() {
        var behind = 0
        screen(inside = true, touch = true) {
            Button(onClick = { behind++ }) { Text("Behind") }
            if (alert) ScreenSheet({ dismissed++ }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        // Dropped by what shows it for a reason of its own, as a new song does, before it's out of sight.
        alert = false
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onAllNodesWithText("Line 0").assertCountEquals(0)
        compose.onNodeWithText("Behind").performTouchInput { click() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, behind)
        assertEquals(0, dismissed)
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
    fun aSheetInsideTheScreenPutsAwayWithTheLatestDismissItWasGivenByTheLabelByATapBesideItAndByBack() {
        var dismiss by mutableStateOf<() -> Unit>({ dismissed++ })
        screen(inside = true) { ScreenSheet(dismiss) { Text("Sheet words") } }
        // Only what it puts away with changes, not the words of its label.
        dismiss = { confirmed++ }
        compose.waitForIdle()
        assertEquals(true, clickLabelled("Close sheet"))
        assertEquals(1, confirmed)
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(2, confirmed)
        // Given another again, Back puts it away with that one.
        var backed = 0
        dismiss = { backed++ }
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, backed)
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
                CrosstuneTheme { WithOverlays(true, rememberOverlays { false }, touch = false) { Box { ScreenSheet({ dismissed++ }) { Text("Sheet words") } } } }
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
        val opener = RemoteTarget()
        screen(inside = true) {
            // Not the first thing in the screen, where the remote goes when nothing opened the alert.
            Column {
                Button(onClick = {}) { Text("First") }
                Button(onClick = {}, modifier = Modifier.remoteTarget(opener)) { Text("Opener") }
            }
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
    fun aDetachedOpenerOnTheSameScreenFallsBackToTheScreen() {
        val opener = RemoteTarget()
        screen(inside = true, putAway = { false }) {
            Column {
                Button(onClick = {}) { Text("First") }
                if (alert) {
                    Button(onClick = {}, modifier = Modifier.remoteTarget(opener)) { Text("Opener") }
                    ScreenAlert({ alert = false }, { Button(onClick = { alert = false }) { Text("Ok") } }, opener = opener)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Ok").assertIsFocused()
        compose.onNodeWithText("Ok").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Ok").assertCountEquals(0)
        compose.onNodeWithText("First").assertIsFocused()
    }

    @Test
    fun aDetachedOpenerInsideAnotherOverlayFallsBackToThatOverlay() {
        var nested by mutableStateOf(true)
        var showOpener by mutableStateOf(true)
        val opener = RemoteTarget()
        screen(inside = true) {
            Button(onClick = {}) { Text("Behind") }
            if (alert) {
                ScreenAlert({ alert = false }, { Button(onClick = {}) { Text("Parent") } }, text = {
                    if (showOpener) Button(onClick = {}, modifier = Modifier.remoteTarget(opener)) { Text("Opener") }
                })
            }
            if (nested) {
                ScreenAlert({ nested = false }, { Button(onClick = { nested = false }) { Text("Nested") } }, opener = opener)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Nested").assertIsFocused()
        showOpener = false
        compose.waitForIdle()
        compose.onNodeWithText("Nested").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Nested").assertCountEquals(0)
        compose.onNodeWithText("Parent").assertIsFocused()
    }

    @Test
    fun anOpenerGoneWithItsScreenLeavesTheRemoteToTheScreenUnderneath() {
        val opener = RemoteTarget()
        val back = RemoteTarget()
        screen(inside = true, putAway = { own -> !own && back.requestFocus() }) {
            Column {
                Button(onClick = {}) { Text("First") }
                Button(onClick = {}, modifier = Modifier.remoteTarget(back)) { Text("Back here") }
                if (alert) {
                    Button(onClick = {}, modifier = Modifier.remoteTarget(opener)) { Text("Opener") }
                    ScreenAlert({ alert = false }, { Button(onClick = { alert = false }) { Text("Ok") } }, opener = opener)
                }
            }
        }
        compose.onNodeWithText("Ok").assertIsFocused().performClick()
        compose.onNodeWithText("Back here").assertIsFocused()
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
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 30f)) }
        compose.waitForIdle()
        assertTrue(top("Line 0") < open)
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -500f)) }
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

    /** A sheet in the cover with a title that doesn't scroll over lines that do, [around] being what its screen is in. */
    private fun headedSheet(around: Modifier = Modifier, title: @androidx.compose.runtime.Composable () -> Unit = { Text("Header") }) = compose.setContent {
        CrosstuneTheme {
            Box(around) {
                WithOverlays(true, rememberOverlays { false }, true) {
                    Box {
                        if (alert) ScreenSheet({ dismissed++; alert = false }) {
                            title()
                            Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun inTheCoverASheetPulledFromItsTitleIsPutAwayByAShortFlickAndNotByASlowPullShortOfFar() {
        headedSheet()
        val open = top("Header")
        // 40 px, short of far (56), at 50 px a second, short of a flick (125 dp a second): it goes back up.
        compose.onNodeWithText("Header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 25f), delayMillis = 500)
            moveBy(Offset(0f, 15f), delayMillis = 300)
        }
        compose.waitForIdle()
        assertTrue(top("Header") > open)
        compose.onNodeWithText("Header").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Header"))
        // The same 40 px in 20 ms steps is a flick, and the speed it's lifted at puts the sheet away.
        compose.onNodeWithText("Header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 25f), delayMillis = 20)
            moveBy(Offset(0f, 15f), delayMillis = 20)
            advanceEventTime(10)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverASheetPulledFastAndShortThenHeldStillBeforeItIsLiftedGoesBackUp() {
        headedSheet()
        val open = top("Header")
        // From a title that doesn't scroll, and from the top of the lines that do: fast, 40 px, 300 ms still, then lifted.
        for (text in listOf("Header", "Line 2")) {
            compose.onNodeWithText(text).performTouchInput {
                down(center)
                moveBy(Offset(0f, 25f), delayMillis = 20)
                moveBy(Offset(0f, 15f), delayMillis = 20)
                advanceEventTime(300)
                up()
            }
            compose.waitForIdle()
            assertEquals(0, dismissed)
            assertEquals(open, top("Header"))
        }
    }

    @Test
    fun inTheCoverAPullFromTheTitleIsTakenWholeSoWhatTheSheetIsInDoesntGetItToo() {
        var unconsumed = 0
        headedSheet(Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (event.changes.fastAny { it.pressed && it.positionChange().y != 0f && !it.isConsumed }) unconsumed++
                }
            }
        })
        compose.onNodeWithText("Header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 30f))
            repeat(3) { moveBy(Offset(0f, 5f)) }
        }
        compose.waitForIdle()
        assertEquals(0, unconsumed)
        compose.onNodeWithText("Header").performTouchInput { up() }
    }

    @Test
    fun inTheCoverAPullFromTheTitleThatSomethingUnderItTakesOverGoesBackUpAtOnce() {
        // The title's own gesture takes the pull over once it's 40 px down, as a control that scrolls or drags would.
        headedSheet(title = {
            Text("Header", Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var total = 0f
                    while (true) {
                        val change = awaitPointerEvent().changes.first()
                        if (!change.pressed) break
                        total += change.positionChange().y
                        if (total > 40f) change.consume()
                    }
                }
            })
        })
        val open = top("Header")
        compose.onNodeWithText("Header").performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(0f, 15f), delayMillis = 100) }
        }
        compose.waitForIdle()
        // Back up while the finger is still down.
        assertEquals(open, top("Header"))
        compose.onNodeWithText("Header").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
    }

    @Test
    fun inTheCoverAScrollThatIsNoFingersAfterAFingerWentUpStillLeavesTheSheetWhereItIs() {
        coverSheet()
        val open = top("Line 0")
        val lines = compose.onNode(hasScrollAction())
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, 30f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Line 5").performTouchInput { down(center); up() }
        compose.waitForIdle()
        lines.performSemanticsAction(SemanticsActions.ScrollBy) { check(it(0f, -500f)) }
        compose.waitForIdle()
        assertEquals(open, top("Line 0"))
    }

    @Test
    fun inTheCoverAPullThatIsShortAndQuickPutsTheSheetAwayEvenWhenItsFirstStepIsTheOnlyOne() {
        headedSheet()
        // 25 px in one step and lifted 10 ms on: short of far, but quick.
        compose.onNodeWithText("Header").performTouchInput {
            down(center)
            moveBy(Offset(0f, 25f), delayMillis = 10)
            advanceEventTime(10)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverAPullWithTwoFingersGoesOnWithTheSecondWhenTheFirstIsLifted() {
        headedSheet()
        val open = top("Header")
        compose.onNodeWithText("Header").performTouchInput {
            down(0, center)
            down(1, center + Offset(30f, 0f))
            moveBy(0, Offset(0f, 25f), delayMillis = 20)
            moveBy(0, Offset(0f, 15f), delayMillis = 20)
            advanceEventTime(10)
            up(0)
        }
        compose.waitForIdle()
        // The first finger went up fast, and the second is still down: the sheet is still where it was pulled to.
        assertEquals(0, dismissed)
        assertTrue(top("Header") > open)
        compose.onNodeWithText("Header").performTouchInput {
            advanceEventTime(300)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Header"))
    }

    @Test
    fun inTheCoverAPullWithTwoFingersLetGoByTheSecondAtASpeedPutsTheSheetAwayAtThatSpeed() {
        headedSheet()
        compose.onNodeWithText("Header").performTouchInput {
            down(0, center)
            down(1, center + Offset(30f, 0f))
            // Slowly, short of far and short of a flick, then the first finger is lifted.
            moveBy(0, Offset(0f, 25f), delayMillis = 500)
            moveBy(0, Offset(0f, 10f), delayMillis = 300)
            up(0)
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        // The second goes on, quick, and its speed is taken from where it was when the first lifted.
        compose.onNodeWithText("Header").performTouchInput {
            moveBy(1, Offset(0f, 10f), delayMillis = 10)
            advanceEventTime(5)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverAPullWithTwoFingersLetGoByTheSecondAtOnceGoesAtTheSecondsSpeedAndNotTheFirstsAndAJumpBetweenThem() {
        headedSheet()
        val open = top("Header")
        compose.onNodeWithText("Header").performTouchInput {
            // The second finger is a long way below the first, and still.
            down(0, center)
            down(1, center + Offset(30f, 150f))
            moveBy(0, Offset(0f, 25f), delayMillis = 20)
            moveBy(0, Offset(0f, 15f), delayMillis = 20)
            advanceEventTime(10)
            up(0)
            advanceEventTime(10)
            up(1)
        }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(open, top("Header"))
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

    @Test
    fun inTheCoverASheetPutAwayIsNotSeenOpenAgainInTheFramesBeforeWhatIsShownDropsIt() {
        var closing by mutableStateOf(false)
        screen(inside = true, touch = true) {
            if (alert) ScreenSheet({ closing = true }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
            // What's shown drops the sheet a recomposition after it's put away, as the state that holds it does.
            LaunchedEffect(closing) { if (closing) alert = false }
        }
        val open = top("Line 0")
        compose.mainClock.autoAdvance = false
        handle.performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 200) }
        val tops = mutableListOf<Float>()
        repeat(FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText("Line 0").fetchSemanticsNodes().firstOrNull()?.let { tops += it.boundsInRoot.top }
        }
        // It went out, and from where it was well on its way down it was never open again before it was gone.
        val away = tops.indexOfFirst { it > open + 200f }
        assertTrue("went to $tops", away >= 0)
        assertTrue("came back in $tops", tops.drop(away).all { it > open + 200f })
        compose.onAllNodesWithText("Line 0").assertCountEquals(0)
    }

    @Test
    fun inTheCoverTheScrimStaysAsItIsWhileASheetIsDragged() {
        coverSheet()
        // The corner is the scrim's, beside the sheet: the more of it there is, the darker it is over the screen's own color.
        fun scrim() = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(2, 2) and 0xFF
        val open = scrim()
        val sheetTop = top("Line 0")
        handle.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 20f), delayMillis = 100) }
        }
        compose.waitForIdle()
        // Dragged, held, as Material's is: at full strength.
        assertTrue(top("Line 0") > sheetTop)
        assertEquals(open, scrim())
        handle.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(open, scrim())
    }

    @Test
    fun inTheCoverASheetPutAwayThatNothingDropsHidesItsScrimThenComesBackUpWithItAndIsPutAwayAgain() {
        screen(inside = true, touch = true) {
            ScreenSheet({ dismissed++ }) { Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } } }
        }
        fun scrim() = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(2, 2) and 0xFF
        val open = scrim()
        val sheetTop = top("Line 0")
        compose.mainClock.autoAdvance = false
        flick()
        var frames = 0
        while (dismissed == 0 && frames < FRAMES) {
            compose.mainClock.advanceTimeByFrame()
            frames++
        }
        // Out of sight, its scrim fading with it.
        assertEquals(1, dismissed)
        assertTrue("scrim $open then ${scrim()}", scrim() > open)
        assertTrue(top("Line 0") > sheetTop)
        // Nothing dropped it, so it's back, with its scrim, rather than stuck out of sight with Back taken.
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(sheetTop, top("Line 0"))
        assertEquals(open, scrim())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(2, dismissed)
    }

    /** A screen with buttons behind a sheet that open it on [tab], as the lyrics' song tabs and lines do, with one sheet whose state alone changes. */
    private fun tabbedSheet(chips: Boolean = false): MutableList<Int> {
        val opened = mutableListOf<Int>()
        var tab by mutableStateOf<Int?>(1)
        screen(inside = true, touch = true) {
            androidx.compose.foundation.layout.Row {
                listOf(1, 2).forEach { Button(onClick = { opened += it; tab = it }) { Text("Tab $it") } }
            }
            tab?.let { shown ->
                ScreenSheet({ dismissed++; tab = null }) {
                    // The sheet's own tabs, as the song sheet has: one tapped shows its tab in the same sheet.
                    if (chips) androidx.compose.foundation.layout.Row {
                        listOf(1, 2).forEach { Button(onClick = { opened += it; tab = it }) { Text("Chip $it") } }
                    }
                    Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Words $shown, line $it") } }
                }
            }
        }
        return opened
    }

    /** Flicked down 150 px in 60 ms, from the handle, and so let go out. */
    private fun flick() = handle.performTouchInput { swipeDown(startY = centerY, endY = centerY + 150f, durationMillis = 60) }

    /** The sheet on [tab] is flicked away, and a tap [after] frames on lands on the button for [tapped]. */
    private fun flickThenTap(tab: Int, after: Int, tapped: Int) {
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Words $tab, line 0").assertExists()
        flick()
        repeat(after) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("Tab $tapped").performTouchInput { click() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
    }

    @Test
    fun inTheCoverATapOnWhatOpensASheetWhileItGoesOutOpensItAgain() {
        val opened = tabbedSheet()
        val open = top("Words 1, line 0")
        listOf(3, 14).forEachIndexed { i, after ->
            flickThenTap(tab = 1, after = after, tapped = 1)
            // The tap is the last word: the sheet is open, where it opens, not put away by the flick after it.
            assertEquals(List(i + 1) { 1 }, opened)
            assertEquals(i + 1, dismissed)
            assertEquals("tapped at frame $after", open, top("Words 1, line 0"))
        }
    }

    @Test
    fun inTheCoverATapOnWhatOpensASheetWhileItGoesOutOpensItAgainWithAnotherFingerAlreadyDown() {
        val opened = tabbedSheet()
        val open = top("Words 1, line 0")
        val handleAt = handle.fetchSemanticsNode().boundsInRoot.center
        val tabAt = compose.onNodeWithText("Tab 1").fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            // One finger rests beside the sheet, on its scrim, right of the tabs, as another flicks the sheet down 150 px in 60 ms.
            down(0, Offset(width - 10f, 10f))
            down(1, handleAt)
            repeat(6) { moveBy(1, Offset(0f, 25f), delayMillis = 10) }
            up(1)
        }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        // A third taps what opens the sheet, the first still down.
        compose.onRoot().performTouchInput {
            down(2, tabAt)
            advanceEventTime(50)
            up(2)
        }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.onRoot().performTouchInput { up(0) }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(listOf(1), opened)
        assertEquals(1, dismissed)
        assertEquals(open, top("Words 1, line 0"))
    }

    @Test
    fun inTheCoverATapOnWhatOpensASheetWhileItGoesOutOpensItAgainWithAFingerRestingOnTheSheet() {
        val opened = tabbedSheet()
        val open = top("Words 1, line 0")
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val lineAt = compose.onNodeWithText("Words 1, line 3").fetchSemanticsNode().boundsInRoot.center
        val tabAt = compose.onNodeWithText("Tab 1").fetchSemanticsNode().boundsInRoot.center
        // One finger rests on the sheet as it slides, and another taps what opens it.
        compose.onRoot().performTouchInput { down(0, lineAt) }
        compose.onRoot().performTouchInput { down(1, tabAt) }
        compose.onRoot().performTouchInput { up(1) }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        compose.onRoot().performTouchInput { up(0) }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(listOf(1), opened)
        assertEquals(1, dismissed)
        assertEquals(open, top("Words 1, line 0"))
    }

    @Test
    fun inTheCoverATapOnASheetsOwnTabWhileItGoesOutShowsThatTab() {
        val opened = tabbedSheet(chips = true)
        val open = top("Words 1, line 0")
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        // A finger's tap on the sliding sheet: down, then up a moment after.
        compose.onNodeWithText("Chip 2").performTouchInput { down(center) }
        compose.onNodeWithText("Chip 2").performTouchInput { up() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(listOf(2), opened)
        assertEquals(1, dismissed)
        assertEquals(open, top("Words 2, line 0"))
    }

    @Test
    fun aLateCoverPreservesBothSelectedAndDroppedLines() {
        var song by mutableStateOf(MusicMetadata("Demo", "Band"))
        val saved = SavedLine("Already saved", title = song.title, artist = song.artist)
        var chosen: Pair<List<Int>, List<SavedLine>>? = null
        screen(inside = true, touch = true) {
            ChooseLinesSheet(
                song, listOf(saved.text, "Please keep this line"), emptyList(), listOf(saved), { null },
                practise = false, onSave = { add, remove -> chosen = add to remove }, onDismiss = { dismissed++ }
            )
        }
        compose.onNodeWithText(saved.text).performClick()
        compose.onNodeWithText("Please keep this line").performClick()
        compose.runOnIdle { song = song.copy(artworkUrl = "https://example.com/cover.png") }
        compose.onNodeWithText(compose.activity.getString(R.string.save_button)).performClick()
        assertEquals(listOf(1) to listOf(saved), chosen)
    }

    @Test
    fun inTheCoverSaveInChooseLinesPressedAsItGoesOutPutsItAwayOnce() {
        var saves = 0
        screen(inside = true, touch = true) {
            ChooseLinesSheet(
                MusicMetadata("Demo", "Band"), List(LINES) { "Words of line $it" }, emptyList(), emptyList(), { null },
                practise = false, onSave = { _, _ -> saves++ }, onDismiss = { dismissed++ }
            )
        }
        val save = compose.activity.getString(R.string.save_button)
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText(save).performTouchInput { down(center) }
        compose.onNodeWithText(save).performTouchInput { up() }
        assertEquals(1, saves)
        assertEquals(1, dismissed)
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverAFingerThatLandsOnASheetGoingOutAndPullsItUpCatchesIt() {
        screen(inside = true, touch = true) {
            if (alert) ScreenSheet({ dismissed++; alert = false }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        val open = handle.fetchSemanticsNode().boundsInRoot.top
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("Line 0").performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, -60f), delayMillis = 20) }
            up()
        }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        // Up where it opened, the rest of the pull scrolling its lines.
        assertEquals(open, handle.fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun inTheCoverABackGestureThatStartsWithATouchBesideASheetGoingOutIsTheSheetsBack() {
        var screenBacks = 0
        screen(inside = true, touch = true) {
            androidx.activity.compose.BackHandler { screenBacks++ }
            if (alert) ScreenSheet({ dismissed++; alert = false }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.mainClock.autoAdvance = false
        flick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        // The edge swipe's touch comes to the screen first, then Android takes it back for its gesture, and the Back comes.
        compose.onRoot().performTouchInput {
            down(Offset(1f, 10f))
            moveBy(Offset(20f, 0f), delayMillis = 20)
            cancel()
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, dismissed)
        assertEquals(0, screenBacks)
        compose.onAllNodesWithText("Line 0").assertCountEquals(0)
    }

    @Test
    fun aSheetInsideTheScreenPutAwayByBackAndATapBesideItInOneFrameIsPutAwayOnce() {
        screen(inside = true, touch = true) {
            ScreenSheet({ dismissed++ }) { Text("Sheet words") }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onRoot().performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverAButtonThatEndsASheetPressedAsItGoesOutPutsItAwayOnce() = saveWhileSliding {
        compose.onNodeWithText("Save").performTouchInput { down(center) }
        compose.onNodeWithText("Save").performTouchInput { up() }
    }

    @Test
    fun inTheCoverAQuickTapOnSaveAsTheSheetGoesOutSavesOnce() = saveWhileSliding {
        compose.onNodeWithText("Save").performTouchInput { click() }
    }

    private fun saveWhileSliding(tap: () -> Unit) {
        var saved = 0
        screen(inside = true, touch = true) {
            ScreenSheet({ dismissed++ }) {
                val putAway = sheetPutAway { dismissed++ }
                Button(onClick = {
                    saved++
                    putAway()
                }) { Text("Save") }
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.mainClock.autoAdvance = false
        flick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        tap()
        assertEquals(1, saved)
        assertEquals(1, dismissed)
        // Out of sight later, it's not put away again.
        repeat(STEPS) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, dismissed)
    }

    @Test
    fun whereASheetIsAWindowAButtonThatEndsItPutsItAwayAsItsCallerDoes() {
        screen(inside = false) {
            ScreenSheet({ dismissed++ }) {
                val putAway = sheetPutAway { dismissed += 10 }
                Button(onClick = putAway) { Text("Save") }
            }
        }
        compose.onNodeWithText("Save").performClick()
        assertEquals(10, dismissed)
    }

    @Test
    fun inTheCoverATapOnAnotherTabWhileASheetGoesOutOpensThatTab() {
        val opened = tabbedSheet()
        val open = top("Words 1, line 0")
        flickThenTap(tab = 1, after = 3, tapped = 2)
        assertEquals(listOf(2), opened)
        assertEquals(open, top("Words 2, line 0"))
        compose.onAllNodesWithText("Words 1, line 0").assertCountEquals(0)
        flickThenTap(tab = 2, after = 14, tapped = 1)
        assertEquals(listOf(2, 1), opened)
        assertEquals(open, top("Words 1, line 0"))
        compose.onAllNodesWithText("Words 2, line 0").assertCountEquals(0)
        assertEquals(2, dismissed)
    }

    @Test
    fun inTheCoverATapOnWhatIsBehindASheetFlickedAwayGoesToItAndPutsNothingAwayTwice() {
        var behind = 0
        screen(inside = true, touch = true) {
            Button(onClick = { behind++ }) { Text("Behind") }
            if (alert) ScreenSheet({ dismissed++; alert = false }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.mainClock.autoAdvance = false
        // Short and quick: a flick, not a pull past far, so the sheet is still in sight and going out when the tap comes.
        flick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        compose.onNodeWithText("Behind").performTouchInput { click() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, behind)
        assertEquals(1, dismissed)
    }

    @Test
    fun inTheCoverBackWhileASheetGoesOutPutsItAwayThenAndOnlyOnce() {
        screen(inside = true, touch = true) {
            if (alert) ScreenSheet({ dismissed++; alert = false }) {
                Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } }
            }
        }
        compose.mainClock.autoAdvance = false
        flick()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(0, dismissed)
        // The Back is the sheet's: it's put away now, not when it gets out of sight, and the screen under it stays.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, dismissed)
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, dismissed)
        compose.onAllNodesWithText("Line 0").assertCountEquals(0)
        assertTrue(!compose.activity.isFinishing)
    }

    @Test
    fun inTheCoverASheetHeldAllTheWayDownThenBackThenLiftedIsPutAwayOnce() {
        screen(inside = true, touch = true) {
            ScreenSheet({ dismissed++ }) { Column(Modifier.verticalScroll(rememberScrollState())) { repeat(LINES) { Text("Line $it") } } }
        }
        handle.performTouchInput {
            down(center)
            repeat(STEPS) { moveBy(Offset(0f, 300f), delayMillis = 100) }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        // Nothing drops it here, so it's out of sight for a while after the Back: the lift then is no second put away.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        handle.performTouchInput { up() }
        repeat(FRAMES) { compose.mainClock.advanceTimeByFrame() }
        assertEquals(1, dismissed)
    }

    private companion object {
        const val LINES = 60
        const val FRAMES = 150
        const val STEPS = 10
        /** Material's own words for its handle. */
        const val DRAG_HANDLE = "Drag handle"
    }
}

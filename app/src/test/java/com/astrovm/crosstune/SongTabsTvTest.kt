package com.astrovm.crosstune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * On a TV, the sheet about the song is drawn in the screen, and the remote goes along its tabs: at a big font in a
 * narrow window, where the row scrolls, it brings a tab that was cut off into sight, and stays on a tab it selects.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ja-w240dp-h540dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SongTabsTvTest {

    @get:Rule
    val composeRule = createRemoteComposeRule()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private var scenario: ActivityScenario<ComponentActivity>? = null

    private val state = UiState(
        lyricsFor = MusicMetadata("River Road", "The Walkers"),
        lyrics = "Walking down the river road",
        lyricLines = listOf(LyricLine(1_000, "Walking down the river road")),
        phone = Phone.TV,
        chatGpt = ChatGptState(email = "listener@example.invalid")
    )

    @After
    fun tearDown() {
        scenario?.close()
    }

    private fun string(id: Int) = app.getString(id)

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tab(tab: SongTab) = composeRule.onNode(hasText(string(tab.label)) and isTab)

    private fun press(key: Key) {
        composeRule.onRoot().performKeyInput { pressKey(key) }
        composeRule.waitForIdle()
    }

    /** How much of [tab]'s word is cut off by the row's edges, in pixels. */
    private fun cut(tab: SongTab): Float {
        val node = composeRule.onNode(hasText(string(tab.label)) and hasAnyAncestor(isTab), useUnmergedTree = true).fetchSemanticsNode()
        return node.size.width - node.boundsInRoot.width
    }

    /** The sheet about the song, opened with the remote, over the words of a song in [shown]. */
    private fun openSheet(shown: UiState = state) {
        scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { it.setContent { CrosstuneTheme { CrosstuneScreen(shown, ScreenActions()) } } }
        composeRule.waitForIdle()
        val info = composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song)))
        info.requestFocus()
        info.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 1f)
    fun fromWhatsUnderTheTabsLeftAndRightGoUpToTheTabsAtEachSide() {
        // Not signed in to ChatGPT, the way to is all that's under the tabs.
        openSheet(state.copy(chatGpt = ChatGptState()))
        tab(SongTab.MEANING).assertIsFocused().assertIsSelected()
        tab(SongTab.ARTIST).assertIsNotSelected()
        press(Key.DirectionDown)
        val signIn = composeRule.onNode(hasText(string(R.string.chatgpt_continue)) and hasAnyAncestor(isDialog()))
        signIn.assertIsFocused()
        press(Key.DirectionLeft)
        tab(SongTab.MEANING).assertIsFocused()
        press(Key.DirectionDown)
        signIn.assertIsFocused()
        press(Key.DirectionRight)
        tab(SongTab.ARTIST).assertIsFocused()
    }

    @Test
    fun theRemoteGoesAlongTheTabsAndBringsEachIntoSight() {
        openSheet()
        // The remote starts on the tab shown, in the sheet drawn over the screen.
        composeRule.onNode(isDialog()).assertExists()
        tab(SongTab.MEANING).assertIsFocused().assertIsSelected()
        assertTrue("the last tab is cut off at first, by ${cut(SongTab.ARTIST)} px", cut(SongTab.ARTIST) > 0f)
        press(Key.DirectionRight)
        tab(SongTab.WORDS).assertIsFocused()
        press(Key.DirectionRight)
        // Gone to, the row scrolls to show it whole.
        tab(SongTab.ARTIST).assertIsFocused()
        assertEquals("px of the last tab's word cut off", 0f, cut(SongTab.ARTIST), 0.5f)
        // Selected, the remote stays on it as what's under the tabs changes, and it stays in sight.
        press(Key.DirectionCenter)
        tab(SongTab.ARTIST).assertIsSelected().assertIsFocused()
        assertEquals("px of the last tab's word cut off", 0f, cut(SongTab.ARTIST), 0.5f)
        press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        tab(SongTab.WORDS).assertIsSelected().assertIsFocused()
    }
}

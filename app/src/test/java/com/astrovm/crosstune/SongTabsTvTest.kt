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
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** On a TV, the remote opens the sheet about the song and goes along its tabs, selecting each. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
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
        phone = Phone.TV
    )

    @After
    fun tearDown() {
        scenario?.close()
    }

    private fun string(id: Int) = app.getString(id)

    private fun tab(tab: SongTab) = composeRule.onNode(hasText(string(tab.label)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun press(key: Key) {
        composeRule.onNode(isDialog()).performKeyInput { pressKey(key) }
        composeRule.waitForIdle()
    }

    @Test
    fun theRemoteGoesAlongTheTabs() {
        scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { it.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } } }
        composeRule.waitForIdle()
        val info = composeRule.onNode(hasContentDescription(string(R.string.lyrics_about_song)))
        info.requestFocus()
        info.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        // The remote starts on the sheet itself, which Back puts away; one down, it's on the tab in the middle, under it.
        composeRule.onNode(isFocused() and hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).assertExists()
        press(Key.DirectionDown)
        tab(SongTab.WORDS).assertIsFocused()
        tab(SongTab.MEANING).assertIsSelected()
        press(Key.DirectionCenter)
        tab(SongTab.WORDS).assertIsSelected()
        press(Key.DirectionLeft)
        tab(SongTab.MEANING).assertIsFocused()
        press(Key.DirectionCenter)
        tab(SongTab.MEANING).assertIsSelected()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        tab(SongTab.ARTIST).assertIsFocused()
        press(Key.DirectionCenter)
        tab(SongTab.ARTIST).assertIsSelected()
    }
}

package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTouchInput
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The word looked up in a line open to study goes with its card. The app keeps the words as they were under the steps to fix
 * something, through a turn of the phone or any rebuild of its screen, and when they're come back to before the move away has
 * settled, so the card comes back with its word; any other screen over them starts them afresh, with no card, so its word goes.
 */
@RunWith(RobolectricTestRunner::class)
class LyricsWordKeptTest {

    @get:Rule
    val compose = createComposeRule()

    private val lines = listOf(LyricLine(1_000, "Night sky"), LyricLine(2_000, "Stars"))
    private var state by mutableStateOf(UiState())

    /** How many times the word was put away. */
    private var putAway = 0

    private val actions = ScreenActions(
        onLookUpWord = { word, _ -> state = state.copy(word = WordMeaning(word, meaning = "the heavens")) },
        onDismissWord = {
            putAway++
            state = state.copy(word = null)
        }
    )

    private val card = hasTestTag(STUDY_LINE_TAG) and hasText("Night sky")

    private fun words() = UiState(
        lyricsFor = MusicMetadata("Night Song", "Band"), lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines,
        following = Following(PlaybackClock(1_500, SystemClock.elapsedRealtime(), playing = false), "Music", canSeek = true), canFollowApps = true
    )

    /** The words open, their first line open to study, and a word in it looked up. */
    private fun lookUpAWord(restoring: StateRestorationTester? = null) {
        state = words()
        val screen: @Composable () -> Unit = { CrosstuneTheme { CrosstuneScreen(state, actions) } }
        if (restoring == null) compose.setContent(screen) else restoring.setContent(screen)
        compose.waitForIdle()
        compose.onNodeWithText("Night sky").performTouchInput { longClick() }
        compose.waitUntilRunningMain(5_000) { runCatching { compose.onNode(card).performFirstLinkClick() }.isSuccess }
        compose.waitForIdle()
        assertTrue("The word isn't shown", shown("the heavens"))
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun cardShown() = compose.onAllNodes(card).fetchSemanticsNodes().isNotEmpty()

    private fun becomes(next: UiState) {
        state = next
        compose.waitForIdle()
    }

    @Test
    fun aFixStepOverALineOpenToStudyLeavesItsWordForWhenTheCardComesBack() {
        lookUpAWord()
        val open = state
        becomes(state.copy(fixes = Fixes(steps = listOf(Need.Microphone))))
        assertFalse("The words are still shown under the steps", cardShown())
        becomes(state.copy(fixes = null))
        assertTrue("The card didn't come back", cardShown())
        assertEquals("The word looked up went", 0, putAway)
        assertEquals(open.word, state.word)
        assertTrue("The card came back without its word", shown("the heavens"))
    }

    @Test
    fun aFixStepOverALineOpenToStudyThatGoesElsewhereAfterPutsItsWordAway() {
        lookUpAWord()
        becomes(state.copy(fixes = Fixes(steps = listOf(Need.Microphone))))
        // The words closed meanwhile: the steps close onto the main screen, and the card that was under them is gone.
        becomes(state.copy(fixes = null, lyricsFor = null))
        assertEquals("The word looked up stayed", 1, putAway)
    }

    @Test
    fun listeningOverALineOpenToStudyPutsItsWordAway() {
        lookUpAWord()
        becomes(state.copy(listening = true))
        assertEquals("The word looked up stayed", 1, putAway)
        // The words come back afresh, with no card, and the next card opened has no word.
        becomes(state.copy(listening = false))
        assertFalse("The card came back", cardShown())
    }

    /** Listening, as from a tile or a widget, ended [frames] frames later, by Back, Stop or a microphone that didn't open. */
    private fun listenFor(frames: Int) = toggleListening(frames)

    /**
     * Listening turned on and off again each of [frames] frames apart, on a held clock, ending off: a tile or a widget
     * tapped again, or a microphone that fails each time, before the screens have finished moving.
     */
    private fun toggleListening(vararg frames: Int) {
        compose.mainClock.autoAdvance = false
        frames.forEach { held ->
            state = state.copy(listening = !state.listening)
            Snapshot.sendApplyNotifications()
            repeat(held) { compose.mainClock.advanceTimeByFrame() }
        }
        state = state.copy(listening = false)
        Snapshot.sendApplyNotifications()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun listeningEndedAtOnceBringsTheCardBackWithItsWord() {
        lookUpAWord()
        listenFor(10)
        assertTrue("The card didn't come back", cardShown())
        assertEquals("The word looked up went", 0, putAway)
        assertTrue("The card came back without its word", shown("the heavens"))
    }

    @Test
    fun listeningEndedBeforeTheMoveSettledBringsTheCardBackWithItsWord() {
        lookUpAWord()
        listenFor(25)
        assertTrue("The card didn't come back", cardShown())
        assertEquals("The word looked up went", 0, putAway)
        assertTrue("The card came back without its word", shown("the heavens"))
    }

    @Test
    fun listeningStartedAgainBeforeTheMoveSettledBringsTheCardBackWithItsWord() {
        lookUpAWord()
        // On for 10 frames, off for 3, on for 3, then off: all inside the one move.
        toggleListening(10, 3, 3)
        assertTrue("The card didn't come back", cardShown())
        assertEquals("The word looked up went", 0, putAway)
        assertTrue("The card came back without its word", shown("the heavens"))
        becomes(state.copy(fixes = Fixes(steps = listOf(Need.Microphone))))
        becomes(state.copy(fixes = null))
        assertTrue("The card didn't come back from the fix step", cardShown())
        assertTrue("The card came back from the fix step without its word", shown("the heavens"))
    }

    @Test
    fun listeningEndedOnceItsScreenSettledPutsTheCardAndItsWordAway() {
        lookUpAWord()
        listenFor(100)
        assertFalse("The card came back", cardShown())
        assertEquals("The word looked up stayed", 1, putAway)
    }

    @Test
    fun theWordsComeBackToAtOnceAreStillKeptUnderAFixStepAfter() {
        lookUpAWord()
        listenFor(10)
        becomes(state.copy(fixes = Fixes(steps = listOf(Need.Microphone))))
        becomes(state.copy(fixes = null))
        assertTrue("The card didn't come back from the fix step", cardShown())
        assertTrue("The card came back without its word", shown("the heavens"))
    }

    @Test
    fun withNoWordLookedUpNoneIsPutAway() {
        state = UiState()
        compose.setContent { CrosstuneTheme { CrosstuneScreen(state, actions) } }
        compose.waitForIdle()
        assertEquals(0, putAway)
    }

    @Test
    fun aTurnOfThePhoneBringsTheCardBackWithItsWord() {
        val restoring = StateRestorationTester(compose)
        lookUpAWord(restoring)
        restoring.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertTrue("The card didn't come back", cardShown())
        assertEquals("The word looked up went", 0, putAway)
        assertTrue("The card came back without its word", shown("the heavens"))
    }
}

package com.astrovm.crosstune

import android.app.Application
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
 * Where a TV's remote is on the lyrics screen as what's on it changes by itself: the tools going and coming back (Issue #1483),
 * the words going back to loading and coming again (Issue #1484), the visuals turned off or on (Issue #1459), and the timing
 * card, which opens by itself once for words timed for another take (Issue #1485). The screen is the TV's, 960 x 540 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
class LyricsFocusOnTvTest {
    @get:Rule val rule = createRemoteComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun string(id: Int, vararg args: Any): String = app.getString(id, *args)

    // What the screen shows, so a test can change it as the app does.
    private val screen = mutableStateOf(UiState())

    private fun change(to: (UiState) -> UiState) {
        rule.runOnIdle { screen.value = to(screen.value) }
        rule.waitForIdle()
    }

    private val song = MusicMetadata("Night Song", "Band")

    private val lines = listOf(
        LyricLine(0, "The first made up line"), LyricLine(4_000, "The second made up line"),
        LyricLine(8_000, "The third made up line"), LyricLine(12_000, "The fourth made up line"),
        LyricLine(16_000, "The fifth made up line"), LyricLine(20_000, "The sixth made up line")
    )

    private fun playing(playing: Boolean = true) = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = playing), "Music", canSeek = true)

    /** The words as they are once found, or [loading] as they are while they're looked for again. */
    private fun words(state: UiState, loading: Boolean = false) =
        if (loading) state.copy(lyrics = "", lyricLines = emptyList(), isLoadingLyrics = true)
        else state.copy(lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines, isLoadingLyrics = false)

    private fun show(
        loading: Boolean = false, following: Following? = playing(), offer: ModelOffer? = null, visuals: Boolean = true, offTake: Boolean = false,
        more: (UiState) -> UiState = { it }
    ) {
        val state = more(
            words(
                UiState(
                    phone = Phone.TV, lyricsFor = song, following = following, visuals = visuals, microphone = MicAccess.ALLOWED,
                    singingModel = offer, lyricsOffTake = offTake
                ),
                loading
            )
        )
        val actions = ScreenActions(
            onVisualsChange = { on -> screen.value = screen.value.copy(visuals = on) },
            onFetchSingingModel = { screen.value = screen.value.copy(singingModel = ModelOffer.FETCHING) },
            onCloseAutoReportOffer = { screen.value = screen.value.copy(reportOfferFor = emptySet()) },
            onDismissWord = { wordsPutAway++ },
            onRepeatLine = { pressedInTheCard += "repeat line $it" },
            onUseLineTime = { saved, index, cue -> pressedInTheCard += "time ${saved.text} $index ${cue.timeMs}" },
            onLookUpWord = { word, index -> pressedInTheCard += "look up ${word.text} in line $index" }
        )
        val started = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = started
        screen.value = state
        // On a TV, sheets and dialogs are drawn over the screen, where the remote reaches them, as the app draws them there;
        // on a phone, in windows of their own.
        started.get().setContent {
            CompositionLocalProvider(LocalVisuals provides { _, _ -> }) {
                // Kept as the app keeps it, so the screen comes back as it was when it's shown again.
                val kept = rememberSaveableStateHolder()
                CrosstuneTheme {
                    WithOverlays(inside = screen.value.phone == Phone.TV, rememberOverlays { false }, touch = screen.value.phone != Phone.TV) { if (lyricsShown.value) kept.SaveableStateProvider("lyrics") { LyricsScreen(screen.value, actions) } }
                }
            }
        }
        rule.waitForIdle()
    }

    /** What was pressed in a line's card: a word looked up, or the line played again. */
    private val pressedInTheCard = mutableListOf<String>()

    /** How many times the word looked up in a line was put away, as the line's card went. */
    private var wordsPutAway = 0

    /** Whether the words are on screen, or another screen is over them, as a fix step is, keeping what they were. */
    private val lyricsShown = mutableStateOf(true)

    /** A fix step shows over the words while [meanwhile] happens, then closes. */
    private fun awayWhile(meanwhile: () -> Unit) {
        rule.runOnIdle { lyricsShown.value = false }
        rule.waitForIdle()
        meanwhile()
        rule.runOnIdle { lyricsShown.value = true }
        rule.waitForIdle()
    }

    private fun passes(ms: Long) {
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    /** The tools gone, five seconds after the last key, and faded out. */
    private fun toolsGo() {
        passes(5_000 + 400 + 100)
        assertFalse("The bar is still there", described(R.string.lyrics_learn))
    }

    private fun described(description: Int) = rule.onAllNodes(hasContentDescription(string(description))).fetchSemanticsNodes().isNotEmpty()

    private fun tool(description: Int) = rule.onNode(hasContentDescription(string(description)) and hasClickAction())

    private fun focused(): SemanticsNodeInteraction = rule.onNode(isFocused())

    private fun press(key: Key) {
        focused().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun focus(node: SemanticsNodeInteraction) {
        node.requestFocus()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnIdle { checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** What the remote is on, by what it says. */
    private fun remoteOn() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().map {
        it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)
    }

    /** One node has the remote, and it's this one. */
    private fun assertOnlyFocused(node: SemanticsNodeInteraction) {
        assertEquals("The remote is on ${remoteOn()}", 1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        assertTrue("The remote is on ${remoteOn()}", node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
    }

    private fun assertOnALine() {
        assertEquals("The remote is on ${remoteOn()}, not a line of the words", 1, rule.onAllNodes(isFocused() and hasTestTag(LYRIC_LINE_TAG)).fetchSemanticsNodes().size)
    }

    private val download get() = rule.onNode(hasText(string(R.string.singing_model_download)) and hasClickAction())

    // Issue #1483: the tools go while timed words follow a song that plays, and the remote they had is handed to the words by name.

    @Test
    fun asTheToolsGoTheRemoteOnTheBarIsHandedToALineNotToDismiss() {
        show(offer = ModelOffer.MISSING)
        tool(R.string.lyrics_learn).assertIsFocused()
        toolsGo()
        assertOnALine()
    }

    @Test
    fun theNextKeyBringsTheToolsBackWithTheRemoteOnTheToolItLeft() {
        show(offer = ModelOffer.MISSING)
        focus(tool(R.string.floating_float))
        toolsGo()
        press(Key.DirectionUp)
        assertOnlyFocused(tool(R.string.floating_float))
    }

    @Test
    fun aSelectKeyBringsTheToolsBackOnTheToolItLeftAndSelectsNothing() {
        show()
        focus(tool(R.string.lyrics_sync))
        toolsGo()
        press(Key.DirectionCenter)
        assertOnlyFocused(tool(R.string.lyrics_sync))
        assertFalse("The timing card opened", rule.onAllNodes(hasText(string(R.string.lyrics_sync_hint))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun theToolsComingBackAsTheSongIsPausedGiveTheRemoteBackToTheToolItLeft() {
        show()
        focus(tool(R.string.lyrics_sync))
        toolsGo()
        // Paused from the music app, with no key to Crosstune: the tools stay from now on, and so does the remote on its tool.
        change { it.copy(following = playing(false)) }
        assertOnlyFocused(tool(R.string.lyrics_sync))
    }

    @Test
    fun theRemoteOnTheSongsInfoComesBackToIt() {
        show()
        focus(tool(R.string.lyrics_about_song))
        toolsGo()
        assertOnALine()
        press(Key.DirectionRight)
        assertOnlyFocused(tool(R.string.lyrics_about_song))
    }

    @Test
    fun aGapWithNothingToJumpToHandsTheRemoteToALineAroundIt() {
        // Sung now is a gap, with no words to study, in a song the app can't move in: nothing to press, so the remote goes to a line near it.
        val gapped = lines.mapIndexed { index, line -> if (index == 1) line.copy(text = "") else line }
        show(following = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = false)) {
            it.copy(lyrics = gapped.joinToString("\n") { line -> line.text }, lyricLines = gapped)
        }
        toolsGo()
        assertOnALine()
        press(Key.DirectionCenter)
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun theRemoteOnPlayInTheSongsAppComesBackToIt() {
        // Heard, so no app plays it yet, and the song's app can start it from the bar.
        show(following = Following(PlaybackClock(5_000, SystemClock.elapsedRealtime(), playing = true), app = null, canSeek = false)) {
            it.copy(result = song, installed = setOf(MusicService.YOUTUBE_MUSIC))
        }
        val play = rule.onNode(hasContentDescription(string(R.string.play_in_background, "YouTube Music")) and hasClickAction())
        focus(play)
        toolsGo()
        assertOnALine()
        press(Key.DirectionUp)
        assertOnlyFocused(play)
    }

    @Test
    fun aLineTheRemoteMovesToAfterTheToolsCameBackKeepsTheLinesKeys() {
        show()
        toolsGo()
        press(Key.DirectionDown)
        assertOnlyFocused(tool(R.string.lyrics_learn))
        // Up from the bar to the words, which then go again with the tools: a key there is the line's again.
        val line = rule.onAllNodes(hasTestTag(LYRIC_LINE_TAG) and hasText(lines[3].text))[0]
        focus(line)
        toolsGo()
        line.assertIsFocused()
        press(Key.DirectionDown)
        focused().assert(hasTestTag(LYRIC_LINE_TAG))
    }

    @Test
    fun aLineTheRemoteWasOnKeepsItAsTheToolsGoAndComeBack() {
        show()
        val line = rule.onAllNodes(hasTestTag(LYRIC_LINE_TAG) and hasText(lines[3].text))[0]
        focus(line)
        toolsGo()
        line.assertIsFocused()
        // A key on a line the remote was put on brings the tools back and goes on to the line below, as it did.
        press(Key.DirectionDown)
        assertTrue(described(R.string.lyrics_learn))
        focused().assert(hasTestTag(LYRIC_LINE_TAG))
    }

    // Issue #1484: words that go back to loading and come again leave the remote where it is, while that is still there.

    @Test
    fun wordsThatReloadLeaveTheRemoteOnTheSpeechModelOffer() {
        show(following = playing(false), offer = ModelOffer.MISSING)
        // Up from the bar is the offer over it.
        press(Key.DirectionUp)
        download.assertIsFocused()
        change { words(it, loading = true) }
        assertOnlyFocused(download)
        change { words(it) }
        assertOnlyFocused(download)
    }

    @Test
    fun wordsThatReloadLeaveTheRemoteOnTheBarToolItWasMovedTo() {
        show(following = playing(false))
        tool(R.string.lyrics_learn).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        tool(R.string.visuals_options).assertIsFocused()
        change { words(it, loading = true) }
        change { words(it) }
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    @Test
    fun theWordsArrivingMoveARemoteNoKeyHasMovedToTheBarsFirstTool() {
        show(loading = true, following = playing(false))
        tool(R.string.visuals_options).assertIsFocused()
        change { words(it) }
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun aToolThatGoesWithTheWordsLeavesTheRemoteOnTheBar() {
        show(following = playing(false))
        repeat(3) { press(Key.DirectionRight) }
        tool(R.string.floating_float).assertIsFocused()
        change { words(it, loading = true) }
        // Floating needs timed words, so it's gone, and the remote is on the bar's first tool rather than on nothing.
        assertOnlyFocused(tool(R.string.visuals_options))
        // It isn't moved back to Floating, which the remote left long ago, once the words are back.
        change { words(it) }
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    @Test
    fun fixTheTimingGoingWithWhatSaysWhereTheSongIsLeavesTheRemoteOnTheBar() {
        show(following = playing(false))
        repeat(4) { press(Key.DirectionRight) }
        tool(R.string.lyrics_sync).assertIsFocused()
        // The music app stops saying where the song is: the words can't be put in time.
        change { it.copy(following = null) }
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun fixTheTimingGoingAsTheWordsAreTimedByEarLeavesTheRemoteOnTheBar() {
        show(following = playing(false))
        repeat(4) { press(Key.DirectionRight) }
        tool(R.string.lyrics_sync).assertIsFocused()
        change { it.copy(lyricsTimedByEar = true) }
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun backFromTheStudyMenuLandsOnStudy() {
        show(following = playing(false))
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.lyrics_chords)))[0])
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.lyrics_chords))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(tool(R.string.lyrics_study))
    }

    @Test
    fun backWithTheRemoteOnTheMenusButtonClosesItAndLeavesItThere() {
        show(following = playing(false))
        press(Key.DirectionCenter)
        assertTrue(rule.onAllNodes(hasTestTag("lyrics-display-options")).fetchSemanticsNodes().isNotEmpty())
        back()
        assertTrue(rule.onAllNodes(hasTestTag("lyrics-display-options")).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun backFromAMenuOpenedOnTheShortBarLandsOnItsButtonOnceTheBarHasGrown() {
        show(loading = true, following = playing(false))
        tool(R.string.visuals_options).assertIsFocused()
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.visuals_drop)))[0])
        // The words come while the menu is open, and the bar grows from two tools to six around the button that opened it.
        change { words(it) }
        focused().assert(hasText(string(R.string.visuals_drop)))
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.visuals_drop))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    // A sheet opened from the tools keeps them, so Back gives the remote back to the tool that opened it, still there.

    @Test
    fun backFromTheSongsInfoOpenLongerThanTheToolsStayLandsOnItsButton() {
        show()
        focus(tool(R.string.lyrics_about_song))
        press(Key.DirectionCenter)
        assertTrue("The song's info didn't open", described(R.string.report_problem))
        passes(6_000)
        // Open longer than the tools stay, it keeps them, with the button that opened it.
        assertTrue("The tools went while the song's info was open", described(R.string.lyrics_learn))
        // Frame by frame, as the sheet goes: the remote is never handed to a line on the way.
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed() }
        repeat(30) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals("The remote went to a line as the sheet went", 0, rule.onAllNodes(isFocused() and hasTestTag(LYRIC_LINE_TAG)).fetchSemanticsNodes().size)
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertFalse("The song's info is still open", described(R.string.report_problem))
        assertOnlyFocused(tool(R.string.lyrics_about_song))
        // The tools stay as long as after a key, and then go as they do.
        toolsGo()
    }

    @Test
    fun backFromTheStudyMenuOpenLongerThanTheToolsStayLandsOnStudy() {
        show()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.lyrics_chords)))[0])
        passes(6_000)
        back()
        assertOnlyFocused(tool(R.string.lyrics_study))
        toolsGo()
    }

    @Test
    fun backFromAReportOfTheSongOpenLongerThanTheToolsStayLandsOnTheButtonsThatOpenedIt() {
        show()
        focus(tool(R.string.lyrics_about_song))
        press(Key.DirectionCenter)
        focus(tool(R.string.report_problem))
        press(Key.DirectionCenter)
        passes(6_000)
        assertTrue("The tools went while the report was open", described(R.string.lyrics_learn))
        // The report is on top: Back closes it, not the song's sheet under it, which keeps the tools.
        back()
        assertOnlyFocused(tool(R.string.report_problem))
        back()
        assertOnlyFocused(tool(R.string.lyrics_about_song))
    }

    @Test
    fun backFromTheLinesToPractiseOpenLongerThanTheToolsStayLandsOnStudy() {
        show()
        focus(tool(R.string.lyrics_study))
        press(Key.DirectionCenter)
        // With no line kept yet, practising the song opens its lines to choose from first.
        focus(rule.onAllNodes(hasText(string(R.string.practice_song)) and hasClickAction())[0])
        press(Key.DirectionCenter)
        passes(6_000)
        assertTrue("The tools went while the lines to practise were open", described(R.string.lyrics_learn))
        back()
        assertOnlyFocused(tool(R.string.lyrics_study))
    }

    @Test
    fun aToolThatGoesLeavesTheRemoteOnTheBarsFirstToolRatherThanOneTheToolsCameBackTo() {
        show()
        repeat(5) { press(Key.DirectionRight) }
        val source = rule.onNode(hasContentDescription(string(R.string.lyrics_following_app, "Music")) and hasClickAction())
        source.assertIsFocused()
        toolsGo()
        press(Key.DirectionUp)
        // Brought back to the music app's button, then moved on to Fix the timing, which goes as nothing says where the song is.
        press(Key.DirectionLeft)
        tool(R.string.lyrics_sync).assertIsFocused()
        change { it.copy(following = null) }
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun theReportOfferAnsweredLeavesTheRemoteOnTheBarsFirstTool() {
        show(following = playing(false)) { it.copy(reportOfferFor = setOf(SongProblem.NO_TIMING)) }
        // It can be answered only once it has shown a moment.
        passes(600)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        tool(R.string.visuals_options).assertIsFocused()
        focus(tool(R.string.auto_report_not_now))
        press(Key.DirectionCenter)
        assertFalse("The offer is still there", described(R.string.auto_report_not_now))
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun backFromPracticeLandsOnStudy() {
        show(following = playing(false))
        change { it.copy(practice = Practice()) }
        change { it.copy(practice = null) }
        assertOnlyFocused(tool(R.string.lyrics_study))
    }

    @Test
    fun backFromPracticeAsTheWordsLoadAgainLandsOnTheBarsFirstTool() {
        show(following = playing(false))
        change { it.copy(practice = Practice()) }
        // Study is on the bar only with the words.
        change { words(it.copy(practice = null), loading = true) }
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    // Issue #1459: the visuals turned off or on from the bar draw the screen afresh, and the remote stays on their button.

    @Test
    fun hidingTheVisualsLeavesTheRemoteOnTheVisualsButton() {
        show(following = playing(false))
        focus(tool(R.string.visuals_options))
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.visuals_hide)))[0])
        press(Key.DirectionCenter)
        assertFalse(screen.value.visuals)
        assertOnlyFocused(tool(R.string.visuals_show))
    }

    @Test
    fun showingTheVisualsLeavesTheRemoteOnTheVisualsButton() {
        show(following = playing(false), visuals = false)
        focus(tool(R.string.visuals_show))
        press(Key.DirectionCenter)
        assertTrue(screen.value.visuals)
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    // Issue #1485: words timed for another take open the timing card by themselves, once for the song.

    private fun timingCard() = rule.onAllNodes(hasText(string(R.string.lyrics_sync_hint))).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theTimingCardOpensByItselfOnceForWordsTimedForAnotherTake() {
        show(following = playing(false), offTake = true)
        assertTrue("The timing card didn't open", timingCard())
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        assertFalse(timingCard())
        // Still timed for another take as the singing is heard and stops being heard: not offered again.
        change { it.copy(lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertFalse("The timing card opened again", timingCard())
    }

    @Test
    fun theSongsCoverArrivingDoesntOpenTheTimingCardAgain() {
        show(following = playing(false), offTake = true)
        assertTrue("The timing card didn't open", timingCard())
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        assertFalse(timingCard())
        // A song heard comes with no cover, which is found by its name after: it's the same song, which was offered it.
        change { it.copy(lyricsFor = song.copy(artworkUrl = "https://example.com/cover.jpg")) }
        change { it.copy(lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertFalse("The timing card opened again with no key pressed", timingCard())
    }

    @Test
    fun anotherSongTimedForAnotherTakeIsOfferedTheTimingCardToo() {
        show(following = playing(false), offTake = true)
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        change { it.copy(lyricsFor = MusicMetadata("Day Song", "Band"), lyricsOffTake = false) }
        change { it.copy(lyricsOffTake = true) }
        assertTrue("The next song's timing card didn't open", timingCard())
    }

    @Test
    fun theNextSongTimedForAnotherTakeStraightAfterOneIsOfferedTheTimingCardToo() {
        show(following = playing(false), offTake = true)
        focus(tool(R.string.lyrics_sync_done))
        press(Key.DirectionCenter)
        // Its words are timed for another take too, so nothing says they're in time between the two songs.
        change { it.copy(lyricsFor = MusicMetadata("Day Song", "Band")) }
        assertTrue("The next song's timing card didn't open", timingCard())
    }

    @Test
    fun theTimingCardDoesntOpenAsAHearingLinesUpAVideo() {
        // A video's clock is in the video, not in the song, till a hearing lines it up. The screen goes by whether the words are
        // taken as off, which the view model says once the lining up is done (ListeningTest), not by the clock.
        show(following = playing(false).copy(video = true, timingKnown = false), offTake = true)
        assertFalse("The timing card opened with no clock to tap the lines against", timingCard())
        change { it.copy(following = it.following?.copy(timingKnown = true)) }
        assertFalse("The timing card opened as a hearing lined the video up", timingCard())
    }

    /** The remote, on the bar's first tool as the screen opens, taken Up into the timing card and along it to Done. */
    private fun toTheTimingCardsDone() {
        assertOnlyFocused(tool(R.string.lyrics_learn))
        press(Key.DirectionUp)
        repeat(2) { press(Key.DirectionRight) }
        assertOnlyFocused(tool(R.string.lyrics_sync_done))
    }

    @Test
    fun theTimingCardThatOpenedByItselfDoneLeavesTheRemoteOnFixTheTiming() {
        // Opened by itself, so no tool opened it; Fix the timing is where it's opened and closed.
        show(following = playing(false), offTake = true)
        toTheTimingCardsDone()
        press(Key.DirectionCenter)
        assertFalse(timingCard())
        assertOnlyFocused(tool(R.string.lyrics_sync))
    }

    @Test
    fun theTimingCardPutAwayByBackLeavesTheRemoteOnFixTheTiming() {
        show(following = playing(false), offTake = true)
        toTheTimingCardsDone()
        back()
        assertFalse(timingCard())
        assertOnlyFocused(tool(R.string.lyrics_sync))
    }

    @Test
    fun theTimingCardGoneByItselfAsTheToolsGoLeavesTheRemoteOnTheWordsNotOnDismiss() {
        show(offTake = true)
        toTheTimingCardsDone()
        // Left there while the song plays: the card keeps the tools.
        passes(6_000)
        assertOnlyFocused(tool(R.string.lyrics_sync_done))
        // The words come to be timed by ear, so they time themselves: the card goes, and the tools with it.
        change { it.copy(lyricsTimedByEar = true) }
        passes(1_000)
        assertFalse(timingCard())
        assertFalse("The bar is still there", described(R.string.lyrics_learn))
        assertOnALine()
        // The next key brings the tools back with the remote on them; Fix the timing is gone, so on the first.
        press(Key.DirectionRight)
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun theNextSongsTimingCardOpeningByItselfLeavesTheRemoteOnFixTheTiming() {
        show(following = playing(false), offTake = true)
        toTheTimingCardsDone()
        // The next song's words are timed for another take too: its own card opens in place of the last one's.
        change { it.copy(lyricsFor = MusicMetadata("Day Song", "Band")) }
        assertTrue("The next song's timing card didn't open", timingCard())
        // The last one's went with its song. A card that opens by itself takes no remote, so the remote is where it is once
        // Fix the timing opened it, on that tool, lit.
        assertOnlyFocused(tool(R.string.lyrics_sync))
        tool(R.string.lyrics_sync).assertIsSelected()
    }

    @Test
    fun theSongsCoverArrivingLeavesAMenuOpenWithTheRemoteInIt() {
        show(following = playing(false))
        focus(tool(R.string.visuals_options))
        press(Key.DirectionCenter)
        focus(rule.onAllNodes(hasText(string(R.string.visuals_drop)))[0])
        change { it.copy(lyricsFor = song.copy(artworkUrl = "https://example.com/cover.jpg")) }
        assertOnlyFocused(rule.onAllNodes(hasText(string(R.string.visuals_drop)))[0])
    }

    // A line open to study, in its card over the words: the remote stays in the card as the line changes under it, and goes back to
    // the words, never to Dismiss, as the card goes.

    /** The line on the words that says [text]. */
    private fun line(text: String) = rule.onNode(hasTestTag(LYRIC_LINE_TAG) and hasText(text))

    private val saveLine get() = rule.onNode(hasText(string(R.string.lyrics_save_line)) and hasClickAction())

    private fun wordsOfTheCard() = rule.onAllNodes(hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true)

    /** The line that says [text] open to study, as a long Select opens it, with the remote on its first word. */
    private fun studyAWordOf(text: String) {
        // The remote reaches the line by a key, as the remote can't be put on it any other way.
        focus(line(text))
        press(Key.ShiftLeft)
        line(text).performSemanticsAction(SemanticsActions.OnLongClick)
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        wordsOfTheCard().onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        wordsOfTheCard().onFirst().assertIsFocused()
    }

    private fun cardOpen() = rule.onAllNodes(hasTestTag(STUDY_LINE_TAG)).fetchSemanticsNodes().isNotEmpty()

    /** The words of the line open to study that stand out from the rest, as the one the remote is on does. */
    private fun wordsStandingOut(): List<String> {
        val results = mutableListOf<TextLayoutResult>()
        check(rule.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        val text = results.single().layoutInput.text
        return text.spanStyles.filter { it.item.background != Color.Unspecified }.map { text.text.substring(it.start, it.end) }
    }

    /** The node the remote is on is on screen, at least a sliver of it, rather than held out of sight by the list. */
    private fun assertTheRemoteIsInSight() {
        val on = focused().fetchSemanticsNode().boundsInRoot
        val screen = rule.onAllNodes(isRoot())[0].fetchSemanticsNode().boundsInRoot
        assertTrue("The remote is on ${remoteOn()}, at $on, out of $screen", on.height > 0f && on.top >= screen.top && on.bottom <= screen.bottom)
    }

    // Issue #1524: with the tools gone, the remote follows the line being sung, rather than stay on a line the words scroll away from.

    @Test
    fun withTheToolsGoneTheRemoteFollowsTheLineBeingSungAsTheWordsScrollOn() {
        show(following = playing().copy(clock = PlaybackClock(9_000, SystemClock.elapsedRealtime()))) {
            it.copy(lyrics = longSong.joinToString("\n") { one -> one.text }, lyricLines = longSong)
        }
        focus(line("Line 03 of the long song"))
        toolsGo()
        // Sung on past the middle: the line the remote was put on is long out of sight.
        change { it.copy(following = playing().copy(clock = PlaybackClock(141_000, SystemClock.elapsedRealtime()))) }
        assertOnlyFocused(line("Line 35 of the long song"))
        assertTheRemoteIsInSight()
        // The next key goes on from there, to the line below it, still in sight, rather than back up to the third.
        press(Key.DirectionDown)
        assertOnlyFocused(line("Line 36 of the long song"))
        assertTheRemoteIsInSight()
    }

    private val longSong = (1..40).map { LyricLine(it * 4_000L, "Line %02d of the long song".format(it)) }

    /** The long song, paused at [atMs] in its app, so the tools stay. */
    private fun pausedAt(atMs: Long) = playing(false).copy(clock = PlaybackClock(atMs, SystemClock.elapsedRealtime(), playing = false))

    @Test
    fun aLineTheRemoteWasMovedToStaysItsWhileTheWordsMoveOnWithItStillInSight() {
        show(following = pausedAt(9_000)) { it.copy(lyrics = longSong.joinToString("\n") { one -> one.text }, lyricLines = longSong) }
        // Paused, the tools stay; moved on a line in the app, the words move with it, and the line the remote is on is still there.
        focus(line("Line 05 of the long song"))
        change { it.copy(following = pausedAt(13_000)) }
        assertOnlyFocused(line("Line 05 of the long song"))
        assertTheRemoteIsInSight()
    }

    @Test
    fun aLineTheRemoteWasMovedToThatTheWordsMoveFarFromHandsItToTheLineBeingSung() {
        show(following = pausedAt(9_000)) { it.copy(lyrics = longSong.joinToString("\n") { one -> one.text }, lyricLines = longSong) }
        focus(line("Line 03 of the long song"))
        // Moved far on in the app while paused, the words go there, and the remote with them, with the tools still shown.
        change { it.copy(following = pausedAt(141_000)) }
        assertTrue("The bar went", described(R.string.lyrics_learn))
        assertOnlyFocused(line("Line 35 of the long song"))
        assertTheRemoteIsInSight()
    }

    @Test
    fun aLineOpenedToStudyShowsTheRemoteOnItsFirstWord() {
        show()
        focus(line("The third made up line"))
        press(Key.ShiftLeft)
        line("The third made up line").performSemanticsAction(SemanticsActions.OnLongClick)
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        // The card starts on the first of the words, as it's for them; the word the remote's on shows it, as it moves.
        assertOnlyFocused(wordsOfTheCard().onFirst())
        assertEquals("The words standing out", listOf("The"), wordsStandingOut())
        press(Key.DirectionRight)
        assertEquals("The words standing out", listOf("third"), wordsStandingOut())
    }

    /**
     * Holds every thread of [Dispatchers.Default], where a line's words are read, until the latch it gives back is let go: the
     * words come late, as when Japanese loads its dictionary the first time, or the phone is busy.
     */
    private fun holdTheReading(): CountDownLatch {
        val held = CountDownLatch(1)
        val threads = maxOf(2, Runtime.getRuntime().availableProcessors())
        val busy = CountDownLatch(threads)
        repeat(threads) {
            CoroutineScope(Dispatchers.Default).launch {
                busy.countDown()
                held.await()
            }
        }
        busy.await()
        return held
    }

    private val repeatLine get() = rule.onNode(hasText(string(R.string.lyrics_repeat_line)) and hasClickAction())

    @Test
    fun aLineWhoseWordsAreReadLateStartsOnItsFirstWordOnceTheyreThere() {
        show()
        focus(line("The third made up line"))
        press(Key.ShiftLeft)
        val held = holdTheReading()
        try {
            line("The third made up line").performSemanticsAction(SemanticsActions.OnLongClick)
            rule.waitForIdle()
            // Its tools are all the card has to take the remote, while its words are read.
            assertOnlyFocused(repeatLine)
        } finally {
            held.countDown()
        }
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertOnlyFocused(wordsOfTheCard().onFirst())
    }

    /** The Select held to open a line's card, repeating into the card, then let go there. */
    private fun letGoOfTheSelectHeld() {
        val at = SystemClock.uptimeMillis()
        focused().performKeyPress(KeyEvent(android.view.KeyEvent(at, at, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 1)))
        focused().performKeyPress(KeyEvent(android.view.KeyEvent(at, at + 50, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 0)))
        rule.waitForIdle()
    }

    @Test
    fun theSelectHeldToOpenALineLetGoOnItsFirstWordLooksNothingUp() {
        show()
        focus(line("The third made up line"))
        press(Key.ShiftLeft)
        line("The third made up line").performSemanticsAction(SemanticsActions.OnLongClick)
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        letGoOfTheSelectHeld()
        assertEquals("Pressed in the card", emptyList<String>(), pressedInTheCard)
        assertOnlyFocused(wordsOfTheCard().onFirst())
        // A Select pressed in the card is one: it looks the word up.
        press(Key.DirectionCenter)
        assertEquals(listOf("look up The in line 2"), pressedInTheCard)
    }

    @Test
    fun aLineOpenedByASelectStillHeldStartsOnItsFirstWordOnceItsWordsAreThere() {
        show()
        focus(line("The third made up line"))
        press(Key.ShiftLeft)
        val held = holdTheReading()
        try {
            line("The third made up line").performSemanticsAction(SemanticsActions.OnLongClick)
            rule.waitForIdle()
            // The Select held to open the card goes on, as a key held does, into the card, and is let go: it moved nothing.
            letGoOfTheSelectHeld()
            assertEquals("Pressed in the card", emptyList<String>(), pressedInTheCard)
        } finally {
            held.countDown()
        }
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertOnlyFocused(wordsOfTheCard().onFirst())
    }

    @Test
    fun aLineWhoseWordsAreReadLateLeavesTheRemoteWhereAKeyMovedItMeanwhile() {
        show()
        focus(line("The third made up line"))
        press(Key.ShiftLeft)
        val held = holdTheReading()
        try {
            line("The third made up line").performSemanticsAction(SemanticsActions.OnLongClick)
            rule.waitForIdle()
            press(Key.DirectionRight)
            assertOnlyFocused(saveLine)
        } finally {
            held.countDown()
        }
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertOnlyFocused(saveLine)
    }

    /** The words with the line at [index] written as [text]. */
    private fun written(state: UiState, index: Int, text: String): UiState {
        val now = lines.mapIndexed { at, one -> if (at == index) one.copy(text = text) else one }
        return state.copy(lyrics = now.joinToString("\n") { it.text }, lyricLines = now)
    }

    @Test
    fun theWordUnderTheRemoteWrittenAgainLeavesTheRemoteOnTheCardsFirstToolNotOnTheBar() {
        // With no song to follow, the tools stay, as does the bar's claim on a remote with nowhere to be.
        show(following = null)
        studyAWordOf("The first made up line")
        change { written(it, 0, "A first line written again") }
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        assertTrue("The card closed", cardOpen())
        assertOnlyFocused(saveLine)
    }

    @Test
    fun theFirstLineOpenToStudyClosesAsTheWordsGoBackToLoadingAndStaysClosed() {
        show(following = null)
        studyAWordOf("The first made up line")
        // Loading words have no lines, the first no more than the rest, so there's no empty line left to save.
        change { words(it, loading = true) }
        assertFalse("The card stayed over the loading words", cardOpen())
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        assertOnlyFocused(tool(R.string.visuals_options))
        change { words(it) }
        assertFalse("The card opened again on the words that came", cardOpen())
    }

    @Test
    fun anotherSongWhileALineIsOpenToStudySendsTheRemoteToItsWordsNotToDismiss() {
        show(following = null)
        studyAWordOf("The third made up line")
        change { it.copy(lyricsFor = MusicMetadata("Day Song", "Band")) }
        assertFalse("The card stayed for another song", cardOpen())
        // Not knowing where the new song is, the first of its lines.
        assertOnlyFocused(line("The first made up line"))
        assertEquals("The word looked up stayed", 1, wordsPutAway)
    }

    @Test
    fun backFromALineScrolledOutOfSightLandsOnTheLineBeingSung() {
        // A long song, its third line open, then sung on past the middle while the card was open.
        val long = (1..40).map { LyricLine(it * 4_000L, "Line %02d of the long song".format(it)) }
        show(following = playing().copy(clock = PlaybackClock(9_000, SystemClock.elapsedRealtime()))) {
            it.copy(lyrics = long.joinToString("\n") { one -> one.text }, lyricLines = long)
        }
        studyAWordOf("Line 02 of the long song")
        change { it.copy(following = playing().copy(clock = PlaybackClock(141_000, SystemClock.elapsedRealtime()))) }
        assertTrue("The line open is still drawn under the card", rule.onAllNodes(hasTestTag(LYRIC_LINE_TAG) and hasText("Line 02 of the long song")).fetchSemanticsNodes().isEmpty())
        back()
        assertOnlyFocused(line("Line 35 of the long song"))
    }

    @Test
    fun aLineOpenToStudyThatWentWhileAFixStepWasOverTheWordsIsClosedOnTheWayBack() {
        show()
        studyAWordOf("The sixth made up line")
        awayWhile { change { shorter(it) } }
        assertFalse("The card is over the words", cardOpen())
        // Kept under the step with its card, the word goes with it once it closes.
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        // Closed for good: the line coming back with the words doesn't open it again by itself.
        change { words(it) }
        assertFalse("The card opened again as the line came back", cardOpen())
        // Not on Dismiss, gone with the card, but where a remote no key has moved on a screen shown afresh goes, the bar's first tool.
        assertOnlyFocused(tool(R.string.lyrics_learn))
    }

    @Test
    fun backFromALineOpenToStudyThroughAFixStepLandsOnThatLine() {
        show()
        studyAWordOf("The third made up line")
        awayWhile {}
        assertTrue("The card didn't come back with the words", cardOpen())
        assertEquals("The word looked up went with the words, not with its card", 0, wordsPutAway)
        back()
        assertOnlyFocused(line("The third made up line"))
    }

    @Test
    fun onAPhoneWithAKeyboardALineGoneFromTheWordsLeavesTheRemoteOnTheLineBeingSungNotOnDismiss() {
        // Its card is a window of its own there, which gives the remote back to the line it was on, gone with the line.
        show { it.copy(phone = Phone.PIXEL) }
        studyAWordOf("The sixth made up line")
        change { shorter(it) }
        assertFalse("The card stayed", cardOpen())
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        assertOnlyFocused(line("The second made up line"))
    }

    @Test
    fun practiceOverALineOpenToStudyPutsItsWordAway() {
        show()
        studyAWordOf("The third made up line")
        change { it.copy(practice = Practice()) }
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        // Closed for good, it doesn't come back with the words after.
        change { it.copy(practice = null) }
        assertFalse("The card came back after Practice", cardOpen())
    }

    @Test
    fun fixTheTimingSaysItsOnWhileTheWordsArePutInTime() {
        show(following = playing(false))
        // Lit, and said to be on, as TalkBack reads it, only while it's at work.
        tool(R.string.lyrics_sync).assertIsNotSelected()
        focus(tool(R.string.lyrics_sync))
        press(Key.DirectionCenter)
        tool(R.string.lyrics_sync).assertIsSelected()
    }

    /** A guard: nothing runs as the screen goes now, so it passes on any version; it fails should the card put its word away then. */
    @Test
    fun theAppGoingWithALineOpenToStudyKeepsItsWord() {
        show()
        studyAWordOf("The third made up line")
        // As when the phone turns, or anything else rebuilds the app's screen: the card and its word come back with the next one.
        val going = checkNotNull(controller)
        going.pause().stop().destroy()
        controller = null
        assertEquals("The word looked up went", 0, wordsPutAway)
    }

    @Test
    fun theRemoteCanChooseTheSecondRepeatAndReturnsToIt() {
        val old = SavedLine("Stars", title = song.title, artist = song.artist)
        val cues = listOf(LyricLine(15_000, old.text), LyricLine(20_000, "Verse"), LyricLine(30_000, old.text), LyricLine(35_000, "End"))
        show(following = null) { it.copy(lyrics = cues.joinToString("\n") { cue -> cue.text }, lyricLines = cues, savedLines = listOf(old)) }
        val second = rule.onAllNodes(hasTestTag(LYRIC_LINE_TAG) and hasText(old.text))[1]
        focus(second)
        press(Key.ShiftLeft)
        second.performSemanticsAction(SemanticsActions.OnLongClick)
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        focus(rule.onNode(hasText(string(R.string.lyrics_line_saved)) and hasClickAction()))
        press(Key.DirectionRight)
        assertOnlyFocused(rule.onNode(hasText(string(R.string.lyrics_use_line_time)) and hasClickAction()))
        press(Key.DirectionCenter)
        assertEquals(listOf("time Stars 2 30000"), pressedInTheCard)
        assertFalse(cardOpen())
        assertOnlyFocused(second)
    }

    @Test
    fun backFromALineOpenToStudyLandsOnThatLineNotOnDismiss() {
        show(following = null)
        studyAWordOf("The third made up line")
        back()
        assertFalse("The card stayed", cardOpen())
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        assertOnlyFocused(line("The third made up line"))
    }

    @Test
    fun backFromALineOpenToStudyAfterTheToolsWentLandsOnThatLine() {
        show()
        studyAWordOf("The third made up line")
        toolsGo()
        back()
        assertOnlyFocused(line("The third made up line"))
    }

    @Test
    fun backFromALineWrittenAgainLandsOnThatLine() {
        show(following = null)
        studyAWordOf("The third made up line")
        change { written(it, 2, "A third line written again") }
        rule.waitUntilRunningMain(5_000) { wordsOfTheCard().fetchSemanticsNodes().isNotEmpty() }
        back()
        assertOnlyFocused(line("A third line written again"))
    }

    @Test
    fun backFromALineMovedUpWhenABlankLineBeforeItGoesLandsOnThatLine() {
        show(following = null) {
            untimed(it).copy(lyrics = "The first made up line\n\nThe third made up line\nThe fourth made up line")
        }
        studyAWordOf("The third made up line")
        // Another copy times the words without the blank line: the open line moves from index 2 to 1, and the fourth takes index 2.
        change {
            it.copy(
                lyricLines = listOf(
                    LyricLine(0, "The first made up line"),
                    LyricLine(4_000, "The third made up line"),
                    LyricLine(8_000, "The fourth made up line")
                )
            )
        }
        assertTrue("The card closed when the blank line before it went", cardOpen())
        assertEquals("The word looked up went while the card stayed open", 0, wordsPutAway)
        back()
        assertFalse("The card stayed", cardOpen())
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        assertOnlyFocused(line("The third made up line"))
    }

    /** The words written again as their first [kept] lines, so the rest are gone. */
    private fun shorter(state: UiState, kept: Int = 3): UiState {
        val now = lines.take(kept)
        return state.copy(lyrics = now.joinToString("\n") { it.text }, lyricLines = if (state.lyricLines.isEmpty()) emptyList() else now)
    }

    /** Words with no timing, read line by line, each with its translation under it. */
    private fun untimed(state: UiState) = state.copy(lyricLines = emptyList(), learning = state.learning.copy(translation = true))

    @Test
    fun aLineOpenToStudyThatsNoLongerInTheWordsClosesAndTheRemoteGoesToTheLineBeingSung() {
        // At 16.5 seconds the fifth line is sung, a third of the way down the words, below the first line in sight.
        show(following = playing().copy(clock = PlaybackClock(16_500, SystemClock.elapsedRealtime())))
        studyAWordOf("The sixth made up line")
        change { shorter(it, kept = 5) }
        assertFalse("The card stayed", cardOpen())
        assertEquals("The word looked up stayed", 1, wordsPutAway)
        assertOnlyFocused(line("The fifth made up line"))
        // Gone, it's closed for good: the words coming back long again don't open it again.
        change { words(it) }
        assertFalse("The card opened again as the line came back", cardOpen())
    }

    @Test
    fun backFromAnotherLineOpenedAfterLandsOnThatOneToo() {
        show(following = null)
        studyAWordOf("The third made up line")
        back()
        studyAWordOf("The fifth made up line")
        back()
        assertOnlyFocused(line("The fifth made up line"))
    }

    @Test
    fun backFromALineOfUntimedWordsLandsOnThatLine() {
        show(following = null, more = ::untimed)
        studyAWordOf("The third made up line")
        back()
        assertOnlyFocused(line("The third made up line"))
    }

    @Test
    fun aLineOfUntimedWordsNoLongerInThemSendsTheRemoteToTheWords() {
        show(following = null, more = ::untimed)
        studyAWordOf("The sixth made up line")
        change(::shorter)
        assertFalse("The card stayed", cardOpen())
        // No line is sung in words with no timing, so the remote goes to the first one in sight.
        assertOnlyFocused(line("The first made up line"))
    }

    @Test
    fun aLineGoneAsTheWordsGoBackToLoadingSendsTheRemoteToTheBar() {
        show(following = null)
        studyAWordOf("The third made up line")
        change { words(it, loading = true) }
        assertFalse("The card stayed", cardOpen())
        assertOnlyFocused(tool(R.string.visuals_options))
    }

    @Test
    fun focusingTheSongHeaderWhileWordsLoadKeepsTheRemoteThereWhenWordsArrive() {
        show(loading = true, following = null)
        val songHeader = rule.onNode(hasTestTag(LYRICS_SONG_TAG))
        songHeader.requestFocus()
        rule.waitForIdle()
        change { words(it, loading = false) }
        assertOnlyFocused(songHeader)
    }
}

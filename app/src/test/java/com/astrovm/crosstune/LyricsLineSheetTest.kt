package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One line open to study: its words to tap, what ChatGPT says of it, and what can be done with it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsLineSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("Night Song", "The Band")
    private val calls = mutableListOf<String>()
    private val looked = mutableListOf<Word>()
    private val waiting = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
    private var state by mutableStateOf(UiState())

    private val actions = ScreenActions(
        onLookUpWord = { word, index ->
            calls += "look ${word.text} $index"
            looked += word
        },
        onFindExamples = { calls += "examples $it" },
        onExplainLine = { calls += "explain $it" },
        onRepeatLine = { calls += "repeat $it" },
        onStopRepeating = { calls += "stop" },
        onToggleSavedLine = { calls += "toggle $it" },
        onAskAboutLine = { index, question -> calls += "ask $index $question" },
        onDismissWord = { calls += "dismissed" }
    )

    private fun base(
        learning: Learning = Learning(),
        signedIn: Boolean = false,
        timed: Boolean = false,
        lyrics: String = "Night sky\nStars",
        word: WordMeaning? = null,
        saved: List<SavedLine> = emptyList(),
        repeating: Int? = null,
        canSeek: Boolean = true
    ) = UiState(
        lyricsFor = song,
        lyrics = lyrics,
        lyricLines = if (timed) lyrics.lines().mapIndexed { i, line -> LyricLine(1_000L * (i + 1), line) } else emptyList(),
        following = if (timed) Following(PlaybackClock(1_500, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = canSeek) else null,
        canFollowApps = timed,
        // Words without timings are a page, until something helps read them line by line.
        learning = if (timed) learning else learning.copy(translation = true),
        chatGpt = if (signedIn) ChatGptState(email = "fan@example.com") else ChatGptState(),
        word = word,
        savedLines = saved,
        repeating = repeating
    )

    private fun open(first: UiState, line: String = "Night sky") {
        state = first
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.waitForIdle()
        // Held, as a line followed in time is, which a tap moves the music to.
        compose.onNodeWithText(line).performTouchInput { longClick() }
        compose.waitForIdle()
    }

    private val study = hasTestTag(STUDY_LINE_TAG)

    @Test
    fun aLineIsShownOnceWithItsWordsToTapAndSavedOrNot() {
        open(base())
        compose.onNode(study and hasText("Night sky")).assertExists()
        compose.onNodeWithText("Save line").performClick()
        assertEquals("toggle 0", calls.last())
        // Not signed in, a line can't be explained, and not followed, it can't be repeated.
        compose.onAllNodesWithText("Explain this line").assertCountEquals(0)
        compose.onAllNodesWithText("Repeat this line").assertCountEquals(0)
    }

    @Test
    fun aWordInTheLineIsLookedUpWhereItIs() {
        open(base())
        compose.waitUntil(5_000) { runCatching { compose.onNode(study and hasText("Night sky")).performFirstLinkClick() }.isSuccess }
        assertEquals("look Night 0", calls.last())
    }

    @Test
    fun aLineWrittenAgainInItsOwnScriptWhileOpenNeverLinksTheWordsItHadBefore() {
        // Korean in Latin letters, open to study, as ChatGPT reads it before writing it again in Hangul.
        open(base(lyrics = "saranghae baby\nStars"), line = "saranghae baby")
        compose.waitUntil(5_000) { runCatching { compose.onNode(study and hasText("saranghae baby")).performFirstLinkClick() }.isSuccess }
        assertEquals(Word("saranghae"), looked.last())
        looked.clear()
        // Written again in its own script, as the view model does once ChatGPT says what it is, with the line still open.
        val written = "사랑해 baby"
        compose.mainClock.autoAdvance = false
        state = state.copy(lyrics = "$written\nStars", learning = state.learning.fresh(Script.KOREAN).copy(fromRomaji = true))
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        // The first frame shows the line as it's written now, and no word of how it was written before is a link in it.
        compose.onNode(study and hasText(written)).assertExists()
        try {
            compose.onNode(study).performFirstLinkClick()
        } catch (_: AssertionError) {
            // No word a link yet is right too.
        }
        val now = Readings.words(written, Script.KOREAN)
        assertEquals(emptyList<Word>(), looked.filterNot { it in now })
        // Then its words, read in Hangul, are the links.
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) { runCatching { compose.onNode(study and hasText(written)).performFirstLinkClick() }.isSuccess && looked.isNotEmpty() }
        assertEquals(now.first(), looked.last())
    }

    @Test
    fun aLineOpenWhenAnotherCopyTimesTheWordsWithoutTheirBlankLineStaysOpen() {
        // Untimed, the blank line between the verses is a line of its own.
        open(base(lyrics = "Night sky\n\nStars"), line = "Stars")
        compose.onNode(study and hasText("Stars")).assertExists()
        // Timed by another copy of the song, which has no blank line, as the view model does while the line is open (Issue #1578).
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "Night sky"), LyricLine(2_000, "Stars")))
        compose.waitForIdle()
        compose.onNode(study and hasText("Stars")).assertExists()
        // What's done with it is done with it where it is now.
        compose.onNodeWithText("Save line").performClick()
        assertEquals("toggle 1", calls.last())
    }

    @Test
    fun aRepeatedLineOpenStaysOnItsOwnCopyWhenBlankLinesBeforeItGo() {
        state = base(lyrics = "Night sky\n\nStars\n\nStars")
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.waitForIdle()
        // The first Stars, line 2.
        compose.onAllNodesWithText("Stars")[0].performTouchInput { longClick() }
        compose.waitForIdle()
        // Timed by another copy, with no blank lines: the first Stars is line 1 now, the second line 2.
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "Night sky"), LyricLine(2_000, "Stars"), LyricLine(3_000, "Stars")))
        compose.waitForIdle()
        compose.onNodeWithText("Save line").performClick()
        assertEquals("toggle 1", calls.last())
    }

    @Test
    fun aQuestionBeingTypedAboutALineStaysWhenTheLineMoves() {
        open(base(Learning(explanation = LineExplanation(2, "Night.", done = true)), signedIn = true, lyrics = "Night sky\n\nStars"), line = "Stars")
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("why")
        // Timed by another copy with no blank line, as the view model moves the explanation with its line.
        state = state.copy(
            lyricLines = listOf(LyricLine(1_000, "Night sky"), LyricLine(2_000, "Stars")),
            learning = state.learning.copy(explanation = LineExplanation(1, "Night.", done = true))
        )
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assert(hasText("why"))
    }

    @Test
    fun aLineGoneWhileOpenClosesItsSheet() {
        open(base(lyrics = "Night sky\nStars"), line = "Stars")
        state = state.copy(lyrics = "Night sky", lyricLines = listOf(LyricLine(1_000, "Night sky")))
        compose.waitForIdle()
        compose.onAllNodes(study).assertCountEquals(0)
    }

    @Test
    fun aLineKeptShowsSavedInTheSheet() {
        open(base(saved = listOf(SavedLine("Night sky", title = song.title, artist = song.artist))))
        compose.onNodeWithText("Saved").assertExists()
    }

    @Test
    fun aLineReadWithReadingsShowsThemOverItsPiecesAndItsLatinLettersUnder() {
        val reading = LineReading(listOf(Ruby("夜", "よる"), Ruby("の"), Ruby("空", "そら")), "よるのそら", "yoru no sora", "yoru no sora")
        open(base(Learning(readings = true, romanized = true, lines = listOf(reading), script = Script.JAPANESE), lyrics = "夜の空\nStars"), line = "夜の空")
        compose.onNode(study).assertExists()
        // A piece with no reading, as the lyrics wrap it.
        compose.onNode(hasText("の") and hasAnyAncestor(study)).assertExists()
        // Once in the words behind the sheet, and once in it.
        compose.onAllNodesWithText("yoru no sora").assertCountEquals(2)
    }

    @Test
    fun aLineWhoseLatinLettersAreItsReadingShowsThemOnce() {
        val reading = LineReading(listOf(Ruby("夜", "よる")), "yoru", "yoru")
        open(base(Learning(readings = true, lines = listOf(reading)), lyrics = "夜\nStars"), line = "夜")
        compose.onAllNodesWithText("yoru").assertCountEquals(0)
    }

    @Test
    fun aLineWithoutAnyReadingIsShownAsWritten() {
        val reading = LineReading(listOf(Ruby("Night sky")), "", "")
        open(base(Learning(readings = true, lines = listOf(reading))))
        compose.onNode(study and hasText("Night sky")).assertExists()
    }

    @Test
    fun theLineTranslatedIsShownUnderIt() {
        open(base(Learning(translation = true, translations = listOf("Cielo nocturno", null))))
        compose.onAllNodesWithText("Cielo nocturno").assertCountEquals(2)
    }

    @Test
    fun aWordTappedShowsHowItReadsAndWhatItMeansAndSignedInAsksForExamples() {
        val word = WordMeaning(Word("Night", reading = "naito", romanized = "naito", typed = "naito"), "the dark hours", type = "noun")
        open(base(word = word, signedIn = true))
        compose.onNodeWithText("the dark hours").assertExists()
        compose.onNodeWithText("noun").assertExists()
        compose.onNodeWithText("naito").assertExists()
        compose.onNodeWithText("Examples").performClick()
        assertEquals("examples 0", calls.last())
    }

    @Test
    fun withoutChatGptAWordHasNoExamplesToAskFor() {
        open(base(word = WordMeaning(Word("Night"), "the dark hours")))
        compose.onAllNodesWithText("Examples").assertCountEquals(0)
    }

    @Test
    fun aWordBeingLookedUpShowsProgressAndOneNotFoundOrFailedSaysSo() {
        open(base(word = WordMeaning(Word("Night"), looking = true)))
        compose.onNode(waiting).assertExists()
        state = base(word = WordMeaning(Word("Night"), failed = true))
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't find its meaning just now.").assertExists()
        state = base(word = WordMeaning(Word("Night")))
        compose.waitForIdle()
        compose.onNodeWithText("No dictionary entry for this word.").assertExists()
    }

    @Test
    fun examplesForTheWordAreShownOrWaitedForOrFailedAndOnlyForThatWordAndLine() {
        val night = Word("Night")
        val meaning = WordMeaning(night, "the dark hours")
        open(base(Learning(examples = WordExamples(night, 0, Asking(listOf(Example("A night out.", "Una noche fuera."))))), word = meaning, signedIn = true))
        compose.onNodeWithText("A night out.").assertExists()
        compose.onNodeWithText("Una noche fuera.").assertExists()
        // Waiting for them, there is nothing to ask.
        state = base(Learning(examples = WordExamples(night, 0)), word = meaning, signedIn = true)
        compose.waitForIdle()
        compose.onNode(waiting).assertExists()
        compose.onAllNodesWithText("Examples").assertCountEquals(1)
        // Failed, they can be asked for again.
        state = base(Learning(examples = WordExamples(night, 0, Asking(failed = true))), word = meaning, signedIn = true)
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't write examples.").assertExists()
        compose.onNodeWithText("Examples").performClick()
        assertEquals("examples 0", calls.last())
        // Examples for another line are not these.
        state = base(Learning(examples = WordExamples(night, 1, Asking(listOf(Example("A night out.", "Una noche fuera."))))), word = meaning, signedIn = true)
        compose.waitForIdle()
        compose.onAllNodesWithText("A night out.").assertCountEquals(0)
    }

    @Test
    fun signedInALineCanBeExplainedUntilItIs() {
        open(base(signedIn = true))
        compose.onNodeWithText("Explain this line").performClick()
        assertEquals("explain 0", calls.last())
        state = base(Learning(explanation = LineExplanation(0, "Night.\n---\nA noun.")), signedIn = true)
        compose.waitForIdle()
        compose.onAllNodesWithText("Explain this line").assertCountEquals(0)
        compose.onNodeWithText("In the song").assertExists()
        compose.onNodeWithText("Language").assertExists()
    }

    @Test
    fun anExplanationForAnotherLineIsNotThisLines() {
        open(base(Learning(explanation = LineExplanation(1, "Stars.", done = true)), signedIn = true))
        compose.onNodeWithText("Explain this line").assertExists()
        compose.onAllNodesWithText("Stars.").assertCountEquals(0)
    }

    @Test
    fun aLineThatCouldntBeExplainedSaysSoAndCanBeAskedAgain() {
        open(base(Learning(explanation = LineExplanation(0, failed = true)), signedIn = true))
        compose.onNodeWithText("Couldn't explain this line.").assertExists()
        compose.onNodeWithText("Explain this line").performClick()
        assertEquals("explain 0", calls.last())
    }

    @Test
    fun aUsedUpPlanSaysSoAndTheLineCanBeAskedAgain() {
        open(base(Learning(explanation = LineExplanation(0, limitReached = true)), signedIn = true))
        compose.onNodeWithText("Your ChatGPT plan is used up for now.").assertExists()
        compose.onNodeWithText("Explain this line").assertExists()
    }

    @Test
    fun anExplanationBeingWrittenShowsProgressBeforeItsFirstWords() {
        open(base(Learning(explanation = LineExplanation(0, "")), signedIn = true))
        compose.onNode(waiting).assertExists()
    }

    @Test
    fun anExplainedLineCanBeAskedAboutWithItsQuestionsAndAnswers() {
        val learning = Learning(
            explanation = LineExplanation(0, "Night.", done = true),
            questionsAbout = 0,
            questions = listOf(LineQuestion("Why night?", "Because.", done = true))
        )
        open(base(learning, signedIn = true))
        compose.onNodeWithText("Why night?").assertExists()
        compose.onNodeWithText("Because.").assertExists()
        compose.onNodeWithText("Ask about this line").performScrollTo().performTextInput("And stars?")
        compose.onNodeWithContentDescription("Send").performScrollTo().performClick()
        assertEquals("ask 0 And stars?", calls.last())
    }

    @Test
    fun questionsAskedAboutAnotherLineAreNotShownHere() {
        val learning = Learning(
            explanation = LineExplanation(0, "Night.", done = true),
            questionsAbout = 1,
            questions = listOf(LineQuestion("Why stars?", "Because.", done = true))
        )
        open(base(learning, signedIn = true))
        compose.onAllNodesWithText("Why stars?").assertCountEquals(0)
        compose.onNodeWithContentDescription("Send").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun whileTheWordsFollowTheMusicALineCanBeRepeatedAndThenStopped() {
        open(base(timed = true))
        compose.onNodeWithText("Repeat this line").performClick()
        assertEquals("repeat 0", calls.last())
        state = base(timed = true, repeating = 0)
        compose.waitForIdle()
        compose.onNodeWithText("Stop repeating").performClick()
        assertEquals("stop", calls.last())
        // Another line being repeated is not this one.
        state = base(timed = true, repeating = 1)
        compose.waitForIdle()
        compose.onNodeWithText("Repeat this line").assertExists()
    }

    @Test
    fun followingAMusicAppThatCantBeMovedOrWhoseTimingIsntKnownOffersNoRepeat() {
        open(base())
        compose.onAllNodesWithText("Repeat this line").assertCountEquals(0)
    }

    @Test
    fun aWordInALineWithReadingsIsLookedUpFromTheReadPieceItIsIn() {
        val reading = LineReading(listOf(Ruby("Night", "nait"), Ruby(" sky")), "nait sky", "nait sky")
        open(base(Learning(readings = true, lines = listOf(reading)), lyrics = "Night sky\nStars"))
        // Its pieces are in the sheet and in the words behind it, and the sheet's is the last.
        compose.waitUntil(5_000) {
            runCatching { compose.onAllNodes(hasText("Night")).onLast().performFirstLinkClick() }.isSuccess
        }
        assertEquals("look Night 0", calls.last())
    }

    @Test
    fun onATvTheRemoteOnAWordWhenTheLinesReadingsComeGoesToItsFirstTool() {
        // Out of touch mode, as a remote leaves it, so a word can take the focus.
        outOfTouchMode {
            open(base(Learning(readings = true)).copy(phone = Phone.TV))
            val word = hasAnyAncestor(study) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
            compose.waitUntil(5_000) { compose.onAllNodes(word, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(word, useUnmergedTree = true).onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            compose.onAllNodes(word, useUnmergedTree = true).onFirst().assertIsFocused()
            // Its readings come, over its words: those it had go, and new ones come in their pieces.
            val reading = LineReading(listOf(Ruby("Night", "nait"), Ruby(" sky")), "nait sky", "nait sky")
            state = state.copy(learning = state.learning.copy(lines = listOf(reading)))
            compose.onNode(hasText("nait") and hasAnyAncestor(study)).assertExists()
            compose.onNode(hasText("Save line") and hasClickAction()).assertIsFocused()
        }
    }

    @Test
    fun onATvTheRemoteOnAWordWhenTheLinesReadingsChangeGoesToItsFirstTool() {
        outOfTouchMode {
            val first = LineReading(listOf(Ruby("Night", "nait"), Ruby(" "), Ruby("sky", "skai")), "nait skai", "nait skai")
            open(base(Learning(readings = true, lines = listOf(first))).copy(phone = Phone.TV))
            val word = hasAnyAncestor(study) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
            compose.waitUntil(5_000) { compose.onAllNodes(word, useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
            // Put the remote on the second piece, which goes away when the reading is rewritten as one piece.
            compose.onAllNodes(word, useUnmergedTree = true).onLast().performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            compose.onAllNodes(word, useUnmergedTree = true).onLast().assertIsFocused()
            val updated = LineReading(listOf(Ruby("Night sky", "naitskai")), "naitskai", "naitskai")
            state = state.copy(learning = state.learning.copy(lines = listOf(updated)))
            compose.onNode(hasText("naitskai") and hasAnyAncestor(study)).assertExists()
            compose.onNode(hasText("Save line") and hasClickAction()).assertIsFocused()
        }
    }

    @Test
    fun onATvTheRemoteStaysOnAWordWhenAnotherWordsReadingChanges() {
        outOfTouchMode {
            val night = Ruby("Night", "nait")
            val first = LineReading(listOf(night, Ruby(" "), Ruby("sky", "skai")), "nait skai", "nait skai")
            open(base(Learning(readings = true, lines = listOf(first)), signedIn = true).copy(phone = Phone.TV))
            val word = hasAnyAncestor(study) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
            fun words() = compose.onAllNodes(word, useUnmergedTree = true)
            compose.waitUntil(5_000) { words().fetchSemanticsNodes().size == 2 }
            words().onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
            words().onFirst().assertIsFocused()
            // The reading over the second word changes. The first word's link is still there.
            val corrected = LineReading(listOf(night, Ruby(" "), Ruby("sky", "skaɪ")), "nait skaɪ", "nait skaɪ")
            state = state.copy(learning = state.learning.copy(lines = listOf(corrected)))
            compose.onNode(hasText("skaɪ") and hasAnyAncestor(study)).assertExists()
            words().assertCountEquals(2)
            words().onFirst().assertIsFocused()
            compose.onNode(hasText("Explain this line") and hasClickAction()).assertIsNotFocused()
        }
    }

    /** The line's readings, open on a TV with the remote on its last word, "sky", with the clock held for frames by hand. */
    private fun onSkyWithTheClockHeld(signedIn: Boolean = false) {
        val first = LineReading(listOf(Ruby("Night", "nait"), Ruby(" "), Ruby("sky", "skai")), "nait skai", "nait skai")
        open(base(Learning(readings = true, lines = listOf(first)), signedIn = signedIn).copy(phone = Phone.TV))
        compose.waitUntil(5_000) { words().fetchSemanticsNodes().size == 2 }
        words().onLast().performSemanticsAction(SemanticsActions.RequestFocus)
        words().onLast().assertIsFocused()
        compose.mainClock.autoAdvance = false
    }

    private fun words() = compose.onAllNodes(hasAnyAncestor(study) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true)

    /** The line's readings rewritten, composed in the next frame. */
    private fun readAs(vararg parts: Ruby) {
        val reading = parts.joinToString("") { it.reading ?: it.text }
        state = state.copy(learning = state.learning.copy(lines = listOf(LineReading(parts.toList(), reading, reading))))
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    private val saveLine = hasText("Save line") and hasClickAction()

    @Test
    fun onATvTheRemoteOnAWordThatGoesReachesTheFirstToolTheFrameAfter() {
        outOfTouchMode {
            onSkyWithTheClockHeld()
            // "sky" goes into one piece with "Night". The frame that shows it takes the remote off the word, and the
            // next one puts it on the first tool: the window a second change has to land in.
            readAs(Ruby("Night sky", "naitskai"))
            compose.onNode(hasText("naitskai") and hasAnyAncestor(study)).assertExists()
            compose.onNode(saveLine).assertIsNotFocused()
            compose.mainClock.advanceTimeByFrame()
            compose.onNode(saveLine).assertIsFocused()
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun onATvTheRemoteOnAWordThatGoesReachesTheFirstToolWhenTheReadingsChangeAgainAtOnce() {
        outOfTouchMode {
            onSkyWithTheClockHeld()
            readAs(Ruby("Night sky", "naitskai"))
            compose.onNode(hasText("naitskai") and hasAnyAncestor(study)).assertExists()
            compose.onNode(saveLine).assertIsNotFocused()
            // Corrected in the very next frame, the one that would have put the remote on the first tool, with the
            // remote off the word already.
            readAs(Ruby("Night sky", "naɪtskaɪ"))
            compose.onNode(hasText("naɪtskaɪ") and hasAnyAncestor(study)).assertExists()
            compose.onNode(saveLine).assertIsNotFocused()
            compose.mainClock.advanceTimeByFrame()
            compose.onNode(saveLine).assertIsFocused()
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun onATvTheRemoteStaysOnAWordWhenItsOwnReadingChanges() {
        outOfTouchMode {
            onSkyWithTheClockHeld()
            readAs(Ruby("Night", "nait"), Ruby(" "), Ruby("sky", "skaɪ"))
            compose.onNode(hasText("skaɪ") and hasAnyAncestor(study)).assertExists()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            words().assertCountEquals(2)
            words().onLast().assertIsFocused()
            compose.onNode(saveLine).assertIsNotFocused()
        }
    }

    @Test
    // A TV's screen, so the line's tools sit side by side, as the remote moves between them.
    @Config(qualifiers = "w960dp-h540dp")
    fun onATvTheRemoteLandedOnAToolAndMovedOnStaysThereWhenTheReadingsChangeAgain() {
        outOfTouchMode {
            onSkyWithTheClockHeld(signedIn = true)
            val explain = hasText("Explain this line") and hasClickAction()
            // "sky" goes, and the remote lands on the line's first tool.
            readAs(Ruby("Night sky", "naitskai"))
            compose.mainClock.advanceTimeByFrame()
            compose.onNode(explain).assertIsFocused()
            compose.mainClock.autoAdvance = true
            // Moved on to the next tool, the remote is off the words, and has landed: a later change leaves it be.
            compose.onNode(explain).performKeyInput { pressKey(Key.DirectionRight) }
            compose.waitForIdle()
            compose.onNode(saveLine).assertIsFocused()
            compose.mainClock.autoAdvance = false
            readAs(Ruby("Night sky", "naɪtskaɪ"))
            compose.onNode(hasText("naɪtskaɪ") and hasAnyAncestor(study)).assertExists()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNode(saveLine).assertIsFocused()
            compose.onNode(explain).assertIsNotFocused()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp")
    fun onATvTheRemoteThatReachesAToolBeforeTheFrameThatLandsItStaysThere() {
        outOfTouchMode {
            onSkyWithTheClockHeld(signedIn = true)
            val explain = hasText("Explain this line") and hasClickAction()
            // "sky" goes, and before the frame that would land the remote on the first tool, the user moves it to
            // another one.
            readAs(Ruby("Night sky", "naitskai"))
            compose.onNode(hasText("naitskai") and hasAnyAncestor(study)).assertExists()
            compose.onNode(saveLine).performSemanticsAction(SemanticsActions.RequestFocus)
            compose.onNode(saveLine).assertIsFocused()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNode(saveLine).assertIsFocused()
            compose.onNode(explain).assertIsNotFocused()
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp")
    fun onATvTheRemoteMovedOffTheToolsAfterLandingStaysThroughALaterChange() {
        outOfTouchMode {
            onSkyWithTheClockHeld(signedIn = true)
            val explain = hasText("Explain this line") and hasClickAction()
            // The sheet's drag handle: the one thing in it the remote can reach that puts the sheet away.
            val handle = SemanticsMatcher("drag handle") { it.config.getOrNull(SemanticsActions.Dismiss)?.label == "Dismiss bottom sheet" } and
                SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)
            // "sky" goes, and the remote lands on the line's first tool.
            readAs(Ruby("Night sky", "naitskai"))
            compose.mainClock.advanceTimeByFrame()
            compose.onNode(explain).assertIsFocused()
            compose.mainClock.autoAdvance = true
            // Up on the handle, off both the words and the tools. The next change takes no word from under the remote,
            // so it has nothing to land.
            compose.onNode(handle).performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            compose.onNode(handle).assertIsFocused()
            compose.mainClock.autoAdvance = false
            readAs(Ruby("Night sky", "naɪtskaɪ"))
            compose.onNode(hasText("naɪtskaɪ") and hasAnyAncestor(study)).assertExists()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNode(handle).assertIsFocused()
            compose.onNode(explain).assertIsNotFocused()
        }
    }

    @Test
    fun onATvTheRemoteOnAToolStaysThereWhenTheLinesReadingsCome() {
        outOfTouchMode {
            open(base(Learning(readings = true), signedIn = true).copy(phone = Phone.TV))
            val save = hasText("Save line") and hasClickAction()
            val explain = hasText("Explain this line") and hasClickAction()
            compose.onNode(save).performSemanticsAction(SemanticsActions.RequestFocus)
            compose.waitForIdle()
            compose.onNode(save).assertIsFocused()
            val reading = LineReading(listOf(Ruby("Night", "nait"), Ruby(" sky")), "nait sky", "nait sky")
            state = state.copy(learning = state.learning.copy(lines = listOf(reading)))
            compose.onNode(hasText("nait") and hasAnyAncestor(study)).assertExists()
            compose.onNode(save).assertIsFocused()
            compose.onNode(explain).assertIsNotFocused()
        }
    }

    @Test
    fun aLineSavedFromAnotherSongOrByAnotherArtistIsNotSavedHere() {
        open(base(saved = listOf(
            SavedLine("Night sky", title = "Other", artist = song.artist),
            SavedLine("Night sky", title = song.title, artist = "Other"),
            SavedLine("Stars", title = song.title, artist = song.artist)
        )))
        compose.onNodeWithText("Save line").assertExists()
    }

    @Test
    fun aMusicAppThatCantBeMovedHasNoLineToRepeat() {
        open(base(timed = true, canSeek = false))
        compose.onAllNodesWithText("Repeat this line").assertCountEquals(0)
    }

    @Test
    fun theWordsGoneWhileALineIsOpenTakeTheSheetWithThem() {
        open(base(), line = "Stars")
        compose.onNodeWithText("Save line").assertExists()
        state = base(lyrics = "Night sky")
        // It fades out rather than going at once.
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Save line").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun anExplanationKeepsItsPartsInOrderLeavingOutEmptyOnesAndUnlabelledOnesHaveNoLabel() {
        open(base(Learning(explanation = LineExplanation(0, "Night.\n---\n \n---\nA third part.", done = true)), signedIn = true))
        compose.onNodeWithText("Night.").assertExists()
        compose.onNodeWithText("A third part.").assertExists()
        compose.onAllNodesWithText("In the song").assertCountEquals(1)
        compose.onAllNodesWithText("Language").assertCountEquals(0)
    }

    @Test
    fun aQuestionIsSentFromTheKeyboardOnlyWhenThereIsOneAndNoneIsBeingAnswered() {
        val explained = Learning(explanation = LineExplanation(0, "Night.", done = true), questionsAbout = 0)
        open(base(explained, signedIn = true))
        val field = compose.onNode(hasSetTextAction())
        field.performScrollTo().performImeAction()
        assertEquals(false, calls.any { it.startsWith("ask") })
        field.performTextInput("And stars?")
        field.performImeAction()
        assertEquals("ask 0 And stars?", calls.last())
        // One is being answered, so another waits.
        state = base(explained.copy(questions = listOf(LineQuestion("And stars?"))), signedIn = true)
        compose.waitForIdle()
        field.performTextInput("More?")
        field.performImeAction()
        assertEquals(1, calls.count { it.startsWith("ask") })
    }
}

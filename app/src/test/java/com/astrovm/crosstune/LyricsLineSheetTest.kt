package com.astrovm.crosstune

import android.graphics.Bitmap
import android.os.SystemClock
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlin.math.abs
import org.robolectric.Shadows.shadowOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import com.astrovm.crosstune.ui.theme.AppTypography
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isFocused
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
import androidx.compose.ui.test.isFocused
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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
        onUseLineTime = { saved, index, cue -> calls += "time ${saved.text} $index ${cue.timeMs}" },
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
    fun whileTheWordsArePutInTimeALineWithNoTimeIsNotSaidToBeSungNow() {
        val synced = mutableListOf<Int>()
        val lines = listOf(LyricLine(1_000, "Night sky"), LyricLine(LyricLine.UNMATCHED_CUE, "Stars"), LyricLine(3_000, "Moon"))
        state = base(timed = true, lyrics = "Night sky\nStars\nMoon").copy(lyricLines = lines)
        compose.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions(onSyncLine = { synced += it })) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Fix the timing").performClick()
        compose.waitForIdle()
        fun tapLabel(line: String) = compose.onNodeWithText(line).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label
        assertEquals("Sung now", tapLabel("Moon"))
        compose.onNodeWithText("Moon").performClick()
        assertEquals(listOf(2), synced)
        assertNotEquals("Sung now", tapLabel("Stars"))
        compose.onNodeWithText("Stars").performClick()
        assertEquals(listOf(2), synced)
    }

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
    fun aTimedLineOpensAsItsTimedWordsSayItNotAsThePlainWordsAtThatPlace() {
        // Timed words drawn from their own lines, which needn't match the plain words line for line.
        val timed = base(timed = true)
        open(timed.copy(lyricLines = listOf(LyricLine(1_000, "Night sky above"), LyricLine(2_000, "Stars"))), line = "Night sky above")
        compose.onNode(study and hasText("Night sky above")).assertExists()
        compose.onAllNodes(study and hasText("Night sky")).assertCountEquals(0)
    }

    @Test
    fun onAPhoneTheCardPutAwayPutsItsWordAwayAndMovesNoFocus() {
        open(base(timed = true))
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
        compose.onAllNodes(study).assertCountEquals(0)
        assertEquals(listOf("dismissed"), calls)
        // A finger leaves nothing to focus: the line the remote goes back to takes it only from a key.
        compose.onAllNodes(isFocused()).assertCountEquals(0)
    }

    @Test
    fun aWordInTheLineIsLookedUpWhereItIs() {
        open(base())
        compose.waitUntilRunningMain { runCatching { compose.onNode(study and hasText("Night sky")).performFirstLinkClick() }.isSuccess }
        assertEquals("look Night 0", calls.last())
    }

    /** Where [node]'s words are links, once they're found, which happens off the main thread. */
    private fun links(node: SemanticsMatcher): List<IntRange> = compose.onNode(node).fetchSemanticsNode().config[SemanticsProperties.Text].first()
        .let { text -> text.getLinkAnnotations(0, text.length) }.map { it.start until it.end }

    @Test
    fun aWordSungTwiceIsATapAwayBothTimes() {
        open(base(lyrics = "la la\nStars"), line = "la la")
        val line = study and hasText("la la")
        compose.waitUntilRunningMain(5_000) { links(line).isNotEmpty() }
        assertEquals(listOf(0 until 2, 3 until 5), links(line))
    }

    @Test
    fun theWordLookedUpStandsOutAndTheOthersAreUnderlined() {
        open(base(word = WordMeaning(Word("Night"), "the dark hours")))
        val line = study and hasText("Night sky")
        compose.waitUntilRunningMain(5_000) { links(line).size == 2 }
        val styles = compose.onNode(line).fetchSemanticsNode().config[SemanticsProperties.Text].first()
            .let { text -> text.getLinkAnnotations(0, text.length) }.map { it.item.styles?.style }
        assertEquals(listOf(null, TextDecoration.Underline), styles.map { it?.textDecoration })
        assertEquals(true, styles[0]?.background?.isSpecified)
        assertEquals(Color.Unspecified, styles[1]?.background)
    }

    @Test
    fun aWordSungTwiceInALineWithReadingsIsATapAwayBothTimes() {
        val reading = LineReading(listOf(Ruby("空", "そら"), Ruby("と"), Ruby("空", "そら")), "そらとそら", "sora to sora")
        open(base(Learning(readings = true, lines = listOf(reading), script = Script.JAPANESE), lyrics = "空と空\nStars"), line = "空と空")
        val pieces = compose.onAllNodes(hasText("空") and hasAnyAncestor(study))
        compose.waitUntilRunningMain(5_000) { pieces.fetchSemanticsNodes().size == 2 && links(hasText("と") and hasAnyAncestor(study)).isNotEmpty() }
        pieces.fetchSemanticsNodes().forEach { piece ->
            assertEquals(listOf(0 until 1), piece.config[SemanticsProperties.Text].first().let { it.getLinkAnnotations(0, it.length) }.map { it.start until it.end })
        }
    }

    @Test
    fun aLineWrittenAgainInItsOwnScriptWhileOpenNeverLinksTheWordsItHadBefore() {
        // Korean in Latin letters, open to study, as ChatGPT reads it before writing it again in Hangul.
        open(base(lyrics = "saranghae baby\nStars"), line = "saranghae baby")
        compose.waitUntilRunningMain(5_000) { runCatching { compose.onNode(study and hasText("saranghae baby")).performFirstLinkClick() }.isSuccess }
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
        compose.waitUntilRunningMain(5_000) { runCatching { compose.onNode(study and hasText(written)).performFirstLinkClick() }.isSuccess && looked.isNotEmpty() }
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
    fun aSavedRepeatWithoutATimeCanUseTheSecondChorus() {
        val old = SavedLine("Stars", title = song.title, artist = song.artist)
        state = base(lyrics = "Night sky\nStars\n\nNight sky\nStars", saved = listOf(old))
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Stars")[1].performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onAllNodesWithText("Use this timing").assertCountEquals(0)
        state = state.copy(lyricLines = listOf(LyricLine(10_000, "Night sky"), LyricLine(15_000, "Stars"),
            LyricLine(25_000, "Night sky"), LyricLine(30_000, "Stars")))
        compose.waitForIdle()
        compose.onNodeWithText("Saved").assertExists()
        compose.onNodeWithText("Use this timing").performClick()
        assertEquals("time Stars 3 30000", calls.first())
        compose.onNode(study).assertDoesNotExist()
    }

    @Test
    fun aWordATimedCardAndACueWithoutATimeNeverOfferToChangeTheTiming() {
        val old = SavedLine("Night sky", title = song.title, artist = song.artist)
        val timed = old.copy(startMs = 1_000, endMs = 2_000)
        open(base(timed = true, saved = listOf(timed)))
        compose.onAllNodesWithText("Use this timing").assertCountEquals(0)
        state = state.copy(savedLines = listOf(old.copy(line = "Under the Night sky")))
        compose.onAllNodesWithText("Use this timing").assertCountEquals(0)
        state = state.copy(savedLines = listOf(old), lyricLines = listOf(LyricLine(LyricLine.UNMATCHED_CUE, old.text)))
        compose.onAllNodesWithText("Use this timing").assertCountEquals(0)
        compose.onNodeWithText("Saved").performClick()
        assertEquals("toggle 0", calls.last())
    }

    @Test
    fun theSaveChipShowsItsBookmarkIconAndSelectedState() {
        fun pixelDiff(a: Bitmap, b: Bitmap): Long {
            val width = minOf(a.width, b.width)
            val height = minOf(a.height, b.height)
            var total = 0L
            for (x in 0 until width) {
                for (y in 0 until height) {
                    val first = a.getPixel(x, y)
                    val second = b.getPixel(x, y)
                    total += abs((first shr 16 and 0xFF) - (second shr 16 and 0xFF)) +
                        abs((first shr 8 and 0xFF) - (second shr 8 and 0xFF)) +
                        abs((first and 0xFF) - (second and 0xFF))
                }
            }
            return total
        }
        state = base()
        compose.setContent {
            CrosstuneTheme {
                Box {
                    LyricsScreen(state, actions)
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.testTag("refs")) {
                        Column {
                            FilterChip(
                                selected = false, onClick = {}, modifier = Modifier.testTag("ref-save-right"),
                                label = { Text("Save line") },
                                leadingIcon = { AppIcon(R.drawable.ic_bookmark, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                            FilterChip(
                                selected = false, onClick = {}, modifier = Modifier.testTag("ref-save-wrong"),
                                label = { Text("Save line") },
                                leadingIcon = { AppIcon(R.drawable.ic_bookmark_added, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                            FilterChip(
                                selected = true, onClick = {}, modifier = Modifier.testTag("ref-saved-right"),
                                label = { Text("Saved") },
                                leadingIcon = { AppIcon(R.drawable.ic_bookmark_added, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                            FilterChip(
                                selected = true, onClick = {}, modifier = Modifier.testTag("ref-saved-wrong"),
                                label = { Text("Saved") },
                                leadingIcon = { AppIcon(R.drawable.ic_bookmark, contentDescription = null, modifier = Modifier.size(18.dp)) }
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Night sky").performTouchInput { longClick() }
        compose.waitForIdle()
        val sheetSave = compose.onNode(hasText("Save line") and !hasAnyAncestor(hasTestTag("refs")))
        sheetSave.assertIsNotSelected()
        val unsavedBitmap = sheetSave.captureToImage().asAndroidBitmap()
        val saveRight = compose.onNodeWithTag("ref-save-right").captureToImage().asAndroidBitmap()
        val saveWrong = compose.onNodeWithTag("ref-save-wrong").captureToImage().asAndroidBitmap()
        assertTrue(pixelDiff(unsavedBitmap, saveRight) < pixelDiff(unsavedBitmap, saveWrong))

        state = state.copy(savedLines = listOf(SavedLine("Night sky", title = song.title, artist = song.artist)))
        compose.waitForIdle()
        val sheetSaved = compose.onNode(hasText("Saved") and !hasAnyAncestor(hasTestTag("refs")))
        sheetSaved.assertIsSelected()
        val savedBitmap = sheetSaved.captureToImage().asAndroidBitmap()
        val savedRight = compose.onNodeWithTag("ref-saved-right").captureToImage().asAndroidBitmap()
        val savedWrong = compose.onNodeWithTag("ref-saved-wrong").captureToImage().asAndroidBitmap()
        assertTrue(pixelDiff(savedBitmap, savedRight) < pixelDiff(savedBitmap, savedWrong))
    }

    @Test
    fun useThisTimingUpdatesWhenActionsSavedCardOrCueChangesAlone() {
        val seen = mutableListOf<String>()
        var currentActions by mutableStateOf(
            ScreenActions(onUseLineTime = { saved, index, cue -> seen += "first ${saved.translation} $index ${cue.timeMs}" })
        )
        val savedOne = SavedLine("Stars", translation = "one", title = song.title, artist = song.artist)
        val cuesOne = listOf(LyricLine(10_000, "Night sky"), LyricLine(15_000, "Stars"))
        state = base(timed = true, lyrics = "Night sky\nStars", saved = listOf(savedOne)).copy(lyricLines = cuesOne)
        compose.setContent { CrosstuneTheme { LyricsScreen(state, currentActions) } }
        compose.waitForIdle()

        // Change only actions while the sheet is open.
        compose.onNodeWithText("Stars").performTouchInput { longClick() }
        compose.waitForIdle()
        currentActions = ScreenActions(onUseLineTime = { saved, index, cue -> seen += "second ${saved.translation} $index ${cue.timeMs}" })
        compose.waitForIdle()
        compose.onNodeWithText("Use this timing").performClick()
        compose.waitForIdle()
        assertEquals(listOf("second one 1 15000"), seen)

        // Change only the saved card while the sheet is open.
        compose.onNodeWithText("Stars").performTouchInput { longClick() }
        compose.waitForIdle()
        state = state.copy(savedLines = listOf(savedOne.copy(translation = "two")))
        compose.waitForIdle()
        compose.onNodeWithText("Use this timing").performClick()
        compose.waitForIdle()
        assertEquals(listOf("second one 1 15000", "second two 1 15000"), seen)

        // Change only the cue while the sheet is open.
        compose.onNodeWithText("Stars").performTouchInput { longClick() }
        compose.waitForIdle()
        state = state.copy(lyricLines = listOf(LyricLine(10_000, "Night sky"), LyricLine(25_000, "Stars")))
        compose.waitForIdle()
        compose.onNodeWithText("Use this timing").performClick()
        compose.waitForIdle()
        assertEquals(listOf("second one 1 15000", "second two 1 15000", "second two 1 25000"), seen)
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
    fun aLineGoneFromTimedWordsClosesItsSheetEvenWhenUntimedLyricsHaveMoreLines() {
        open(base(lyrics = "Night sky\n\nStars"), line = "Stars")
        // Timed words drop Stars while state.lyrics still holds the untimed 3-line text.
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "Night sky")))
        compose.waitForIdle()
        compose.onAllNodes(study).assertCountEquals(0)
    }

    @Test
    fun aLineWrittenInItsOwnScriptAndThenTimedWithoutBlankLineStaysOpen() {
        // Untimed romaji with a blank line between verses; open line 2 ("tsuki").
        open(base(lyrics = "yume\n\ntsuki"), line = "tsuki")
        compose.onNode(study and hasText("tsuki")).assertExists()
        // ChatGPT rewrites the untimed words in their own script in place.
        state = state.copy(lyrics = "夢\n\n月", learning = state.learning.fresh(Script.JAPANESE).copy(fromRomaji = true))
        compose.waitForIdle()
        compose.onNode(study and hasText("月")).assertExists()
        // Another copy then times the words without the blank line (index 2 -> 1; state.lyrics still has 3 lines).
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "夢"), LyricLine(2_000, "月")))
        compose.waitForIdle()
        compose.onNode(study and hasText("月")).assertExists()
        compose.onNodeWithText("Save line").performClick()
        assertEquals("toggle 1", calls.last())
    }

    @Test
    fun aLineTimedWithoutBlankLineAndThenWrittenInItsOwnScriptStaysOpen() {
        open(base(lyrics = "yume\n\ntsuki"), line = "tsuki")
        // Another copy times the words without the blank line first (index 2 -> 1).
        state = state.copy(lyricLines = listOf(LyricLine(1_000, "yume"), LyricLine(2_000, "tsuki")))
        compose.waitForIdle()
        // ChatGPT then rewrites the timed words in Japanese in place.
        state = state.copy(
            lyrics = "夢\n月",
            lyricLines = listOf(LyricLine(1_000, "夢"), LyricLine(2_000, "月")),
            learning = state.learning.fresh(Script.JAPANESE).copy(fromRomaji = true)
        )
        compose.waitForIdle()
        compose.onNode(study and hasText("月")).assertExists()
        compose.onNodeWithText("Save line").performClick()
        assertEquals("toggle 1", calls.last())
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

    /** How the app is laid out, to change while a line is open. */
    private var laidOut by mutableStateOf(LayoutDirection.Ltr)

    /** [line] with [readings] over their words, and words of other scripts around them, open to study as the app lays out [direction]. */
    private fun openMixed(line: String, direction: LayoutDirection = LayoutDirection.Ltr, readings: Map<String, String> = mapOf("夜" to "よる", "空" to "そら")) {
        val read = readings.keys.joinToString("|")
        val reading = LineReading(Regex("$read|(?:(?!$read).)+").findAll(line).map { Ruby(it.value, readings[it.value]) }.toList(), "", "")
        state = base(Learning(readings = true, lines = listOf(reading), script = Script.JAPANESE), lyrics = "$line\nStars")
        laidOut = direction
        compose.setContent { CompositionLocalProvider(LocalLayoutDirection provides laidOut) { CrosstuneTheme { LyricsScreen(state, actions) } } }
        compose.waitForIdle()
        compose.onNodeWithText(line).performTouchInput { longClick() }
        compose.waitForIdle()
    }

    /** Where in the sheet's line the piece with [text] in it is drawn, from its left. */
    private fun left(text: String) = compose.onNode(hasText(text, substring = true) and hasAnyAncestor(study)).fetchSemanticsNode().boundsInRoot.left

    @Test
    fun arabicWordsInALineWithReadingsReadRightToLeftInTheirOrder() {
        openMixed("夜の المسافرون تحت 空")
        // As one Text of the line shows them: the Japanese left to right, and the Arabic run in it right to left, each word whole.
        assertEquals(listOf("の", "تحت", "المسافرون", "空"), listOf("の", "تحت", "المسافرون", "空").sortedBy(::left))
        assertTrue(left("夜") < left("の"))
        // The space after a word is in its piece, after its letters, and not part of its link.
        val word = compose.onNode(hasText("المسافرون ") and hasAnyAncestor(study))
        compose.waitUntilRunningMain(5_000) { word.fetchSemanticsNode().config[SemanticsProperties.Text].first().getLinkAnnotations(0, 10).isNotEmpty() }
        assertEquals(listOf(0 until 9), word.fetchSemanticsNode().config[SemanticsProperties.Text].first().getLinkAnnotations(0, 10).map { it.start until it.end })
    }

    @Test
    fun aPersianWordWithANonJoinerInItIsOnePiece() {
        openMixed("夜の می\u200Cخواهم 空")
        compose.onNode(hasText("می\u200Cخواهم ") and hasAnyAncestor(study)).assertExists()
    }

    @Test
    fun aQuestionMarkAfterAnArabicWordIsKeptWithItButIsNotPartOfItsLink() {
        openMixed("夜の المسافرون تحت؟ 空")
        val asked = compose.onNode(hasText("تحت؟ ") and hasAnyAncestor(study))
        compose.waitUntilRunningMain(5_000) { asked.fetchSemanticsNode().config[SemanticsProperties.Text].first().getLinkAnnotations(0, 4).isNotEmpty() }
        assertEquals(listOf(0 until 3), asked.fetchSemanticsNode().config[SemanticsProperties.Text].first().getLinkAnnotations(0, 4).map { it.start until it.end })
        // A word that ends where a piece starts has no link of no letters in it.
        val after = compose.onNode(hasText("の ") and hasAnyAncestor(study)).fetchSemanticsNode().config[SemanticsProperties.Text].first()
        assertTrue(after.getLinkAnnotations(0, after.length).all { it.start < it.end })
    }

    @Test
    fun aRunOfArabicThatWrapsStartsOnTheFirstRowAndReadsRightToLeftOnEach() {
        val run = listOf("سماء", "بحر", "نهر", "جبل", "شجرة", "قمر", "نجم", "ريح", "مطر", "ثلج", "رمل", "صخر", "غيم", "ورق")
        openMixed("夜の ${run.joinToString(" ")} 空")
        val tops = run.map { compose.onNode(hasText("$it ") and hasAnyAncestor(study)).fetchSemanticsNode().boundsInRoot.top }
        // It wraps, and the first word is on the first row, the last on the last.
        assertTrue(tops.first() < tops.last())
        assertEquals(tops, tops.sorted())
        // On each row, its words read right to left in the line's order.
        for (row in tops.distinct()) {
            val on = run.filterIndexed { at, _ -> tops[at] == row }
            assertEquals(on, on.sortedByDescending(::left))
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi", fontScale = 2f)
    fun anArabicWordWithoutATrailingSpaceStaysOnOneLineAtLargeFont() {
        openMixed("空の下 المسافرون تحت السماء الزرقاء", readings = mapOf("空" to "そら", "下" to "した"))
        fun linesOf(text: String): Int {
            val node = compose.onNode(hasText(text) and hasAnyAncestor(study), useUnmergedTree = true).fetchSemanticsNode()
            return mutableListOf<TextLayoutResult>().also { check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single().lineCount
        }
        // Negative letter spacing on headlineSmall made Compose's intrinsic width 1 px narrower than StaticLayout needed for Arabic without a trailing space, breaking الزرقاء into الزرقا / ء.
        for (piece in listOf("空", "の", "下", "المسافرون ", "تحت ", "السماء ", "الزرقاء")) {
            assertEquals(piece, 1, linesOf(piece))
        }
        // Row 2 has السماء and الزرقاء on the same row, reading right to left.
        fun top(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(study), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertEquals(top("السماء "), top("الزرقاء"), 0.5f)
        assertTrue(top("تحت ") < top("السماء "))
        assertTrue(left("تحت ") < left("المسافرون "))
        assertTrue(left("الزرقاء") < left("السماء "))
    }

    @Test
    fun headingAndTitleStylesKeepCursiveWordsOnOneLineAtLargeFont() {
        val measured = mutableListOf<Pair<String, Int>>()
        val styles = listOf(
            "headlineLarge" to AppTypography.headlineLarge,
            "headlineMedium" to AppTypography.headlineMedium,
            "headlineSmall" to AppTypography.headlineSmall,
            "titleLarge" to AppTypography.titleLarge
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, fontScale = 2f)) {
                val measurer = rememberTextMeasurer()
                for ((name, style) in styles) {
                    for (sample in listOf("الزرقاء", "السماء الزرقاء", "می\u200Cخواهم", "تحت")) {
                        measured += "$name '$sample'" to measurer.measure(sample, style, constraints = Constraints(0, 954, 0, 2000)).lineCount
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<Pair<String, Int>>(), measured.filter { it.second != 1 })
    }

    @Test
    fun aSpaceAfterAWordInARunOfArabicIsOneSpaceWideWhereTheLinePutsIt() {
        openMixed("夜の تحت الى ab")
        fun piece(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(study), useUnmergedTree = true).fetchSemanticsNode()
        val drawn = mutableListOf<TextLayoutResult>().also { check(piece("الى ").config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single().layoutInput
        val space = Paragraph(" ", drawn.style, Constraints(), drawn.density, drawn.fontFamilyResolver, drawn.defaultLocaleList).maxIntrinsicWidth.roundToInt()
        // الى is drawn first, its space on its left, over the end of の's. The space after the run is between تحت and ab.
        assertEquals(space.toFloat(), piece("の ").boundsInRoot.right - piece("الى ").boundsInRoot.left, 0.5f)
        assertEquals(space.toFloat(), piece("ab").boundsInRoot.left - piece("تحت ").boundsInRoot.right, 0.5f)
    }

    @Test
    fun aNumberInAnArabicRunReadsLeftToRightInItsPlace() {
        openMixed("夜の المسافرون 12 تحت 空")
        assertEquals(listOf("の", "تحت", "12", "المسافرون", "空"), listOf("の", "تحت", "12", "المسافرون", "空").sortedBy(::left))
    }

    @Test
    fun hebrewWordsInALineWithReadingsReadRightToLeftInTheirOrder() {
        openMixed("夜の שלום עולם 空")
        assertEquals(listOf("の", "עולם", "שלום", "空"), listOf("の", "עולם", "שלום", "空").sortedBy(::left))
    }

    @Test
    fun inAnAppLaidOutRightToLeftALineOfJapaneseStillReadsLeftToRight() {
        openMixed("夜の المسافرون تحت 空", LayoutDirection.Rtl)
        assertEquals(listOf("夜", "の", "تحت", "المسافرون", "空"), listOf("夜", "の", "تحت", "المسافرون", "空").sortedBy(::left))
    }

    @Test
    fun aLineThatStartsInArabicReadsRightToLeft() {
        openMixed("تحت の空")
        // Its Japanese, a run that reads left to right in it, on the left of the Arabic it comes after.
        assertEquals(listOf("の", "空", "تحت"), listOf("の", "空", "تحت").sortedBy(::left))
    }

    @Test
    fun aLineWithNoLetterThatHasAWayReadsTheAppsWay() {
        openMixed("12 ♪", readings = mapOf("12" to "じゅうに"))
        assertTrue(left("12") < left("♪"))
    }

    @Test
    fun aLineWithNoLetterThatHasAWayReadsRightToLeftInAnAppLaidOutSo() {
        openMixed("12 ♪", LayoutDirection.Rtl, mapOf("12" to "じゅうに"))
        assertTrue(left("♪") < left("12"))
    }

    @Test
    fun aLineOpenWhileTheAppTurnsToRightToLeftIsLaidOutAgain() {
        openMixed("12 ♪", readings = mapOf("12" to "じゅうに"))
        assertTrue(left("12") < left("♪"))
        // The same pieces, laid out the other way.
        laidOut = LayoutDirection.Rtl
        compose.waitForIdle()
        assertTrue(left("♪") < left("12"))
    }

    @Test
    fun aLineWrittenAgainWhileOpenIsOrderedAsItsNewPieces() {
        openMixed("夜の المسافرون تحت 空")
        // Written again with the app laid out as it was: the new words, in their own order.
        val line = "夜の שלום עולם 空"
        state = state.copy(lyrics = "$line\nStars", learning = state.learning.copy(lines = listOf(LineReading(listOf(Ruby("夜", "よる"), Ruby("の שלום עולם "), Ruby("空", "そら")), "", ""))))
        compose.waitForIdle()
        assertEquals(listOf("の", "עולם", "שלום", "空"), listOf("の", "עולם", "שלום", "空").sortedBy(::left))
    }

    @Test
    fun onATvTheRemoteGoesThroughTheWordsAsTheyAreDrawn() {
        outOfTouchMode {
            openMixed("夜の المسافرون تحت 空")
            state = state.copy(phone = Phone.TV)
            compose.waitUntilRunningMain(5_000) { words().fetchSemanticsNodes().size >= 4 }
            val lefts = words().fetchSemanticsNodes().map { it.boundsInRoot.left }.sorted()
            // From the first word, 夜 on the left, right moves to the next word drawn, one at a time, to the last.
            words().onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
            val visited = mutableListOf(focusedLeft())
            repeat(lefts.size - 1) {
                compose.onNode(isFocused(), useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionRight) }
                compose.waitForIdle()
                visited += focusedLeft()
            }
            assertEquals(lefts, visited)
        }
    }

    private fun focusedLeft() = compose.onNode(isFocused(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    /** With a screen reader on, as Android's accessibility tells it to. */
    private fun screenReaderOn() {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /**
     * The words of the line open to study, readings and all, in the order a screen reader goes through them. Compose tells each node
     * the one read after it, and hands its id to a test that asks for it as extra data.
     */
    private fun spokenOrder(): List<String> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val roots = global.getMethod("getWindowViews").invoke(global.getMethod("getInstance").invoke(null)) as List<*>
        fun composeViews(view: View): List<View> =
            (if (view.javaClass.name.endsWith("AndroidComposeView")) listOf(view) else emptyList()) +
                ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { composeViews(group.getChildAt(it)) } }.orEmpty())
        val words = compose.onAllNodes(hasAnyAncestor(study), useUnmergedTree = true).fetchSemanticsNodes()
        // The screen under the sheet has nodes of the same ids, so the sheet is the view whose node of that id is the study word.
        val word = words.first { it.config.getOrNull(SemanticsProperties.Text) != null }
        val sheet = roots.filterIsInstance<View>().flatMap(::composeViews).distinct().single { view ->
            view.accessibilityNodeProvider?.createAccessibilityNodeInfo(word.id)?.text?.toString() == word.config[SemanticsProperties.Text].joinToString("")
        }
        val provider = requireNotNull(sheet.accessibilityNodeProvider)
        val infos = words.mapNotNull { node -> provider.createAccessibilityNodeInfo(node.id)?.let { node.id to it } }.filter { it.second.text != null }.toMap()
        val next = infos.mapValues { (id, info) ->
            provider.addExtraDataToAccessibilityNodeInfo(id, info, TRAVERSAL_BEFORE, null)
            info.extras.getInt(TRAVERSAL_BEFORE, -1)
        }
        var at = infos.keys.single { id -> id !in next.values }
        return buildList {
            while (at in infos) {
                add(infos.getValue(at).text.trim().toString())
                at = next.getValue(at)
            }
        }
    }

    @Test
    fun aScreenReaderReadsTheLineInItsOrderEachReadingWithItsWord() {
        screenReaderOn()
        openMixed("夜の المسافرون تحت 空")
        val spoken = listOf("よる", "夜", "の", "المسافرون", "تحت", "そら", "空")
        assertEquals(spoken, spokenOrder())
        laidOut = LayoutDirection.Rtl
        compose.waitForIdle()
        assertEquals(spoken, spokenOrder())
    }

    @Test
    fun anArabicWordInTheLineIsLookedUpWhereItIs() {
        openMixed("夜の المسافرون تحت 空")
        compose.waitUntilRunningMain(5_000) { runCatching { compose.onNode(hasText("تحت", substring = true) and hasAnyAncestor(study)).performFirstLinkClick() }.isSuccess }
        assertEquals("look تحت 0", calls.last())
        // A word of one letter, with its reading over it, too.
        compose.onNode(hasText("夜") and hasAnyAncestor(study)).performFirstLinkClick()
        assertEquals("look 夜 0", calls.last())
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
        compose.waitUntilRunningMain {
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
            compose.waitUntilRunningMain { compose.onAllNodes(word, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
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
            compose.waitUntilRunningMain { compose.onAllNodes(word, useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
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
            compose.waitUntilRunningMain { words().fetchSemanticsNodes().size == 2 }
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
        compose.waitUntilRunningMain { words().fetchSemanticsNodes().size == 2 }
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
        compose.waitUntilRunningMain { compose.onAllNodesWithText("Save line").fetchSemanticsNodes().isEmpty() }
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

/** The extra data Compose answers with the id of the node read after this one. */
private const val TRAVERSAL_BEFORE = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

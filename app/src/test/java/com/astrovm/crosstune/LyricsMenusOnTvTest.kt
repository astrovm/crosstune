package com.astrovm.crosstune

import android.app.Application
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The lyrics menus on a TV, driven by the remote: where it is when a menu closes, and where Up from the bar lands. The screen is the
 * TV's, 960 x 540 dp, where a menu is at most 55% of its height, so the visuals' one scrolls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsMenusOnTvTest {
    @get:Rule val rule = createRemoteComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun string(id: Int) = app.getString(id)

    private var nextVisuals = 0
    private var droppedVisuals = 0
    private var shown = true
    private var practised = 0

    // What the screen shows, so a test can change it as the app does: the words come, or go, and the practice opens and closes.
    private val screen = mutableStateOf(UiState())

    private fun change(to: (UiState) -> UiState) {
        rule.runOnIdle { screen.value = to(screen.value) }
        rule.waitForIdle()
    }

    private fun show(
        hears: Boolean = true, learning: Learning = Learning(script = Script.JAPANESE, translation = true), words: Boolean = true, offer: ModelOffer? = null,
        problems: Set<SongProblem> = emptySet(), playing: Boolean = false, download: CompletableDeferred<Boolean>? = null, phone: Phone = Phone.TV
    ) {
        val state = UiState(
            reportOfferFor = problems,
            following = if (playing) Following(PlaybackClock(1_000, SystemClock.elapsedRealtime(), playing = true), "Music", canSeek = true) else null,
            phone = phone, lyricsFor = MusicMetadata("Night Song", "Band"),
            lyrics = if (words) "A made up line" else "", lyricLines = if (words) listOf(LyricLine(1_000, "A made up line")) else emptyList(),
            visuals = true, microphone = if (hears) MicAccess.ALLOWED else MicAccess.ASKABLE, learning = learning,
            chatGpt = ChatGptState(email = "me@example.com"), singingModel = offer,
            savedLines = listOf(SavedLine(text = "A made up line", translation = "Una línea inventada", title = "Night Song", artist = "Band"))
        )
        val started = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val actions = ScreenActions(
            onNextVisual = { nextVisuals++ }, onDropVisual = { droppedVisuals++ }, onVisualsChange = { shown = it }, onPractiseSong = { practised++ },
            onFetchSingingModel = {
                screen.value = screen.value.copy(singingModel = ModelOffer.FETCHING)
                started.get().lifecycleScope.launch {
                    val fetched = checkNotNull(download).await()
                    screen.value = screen.value.copy(singingModel = if (fetched) null else ModelOffer.FAILED)
                }
            },
            onCloseSingingModel = { screen.value = screen.value.copy(singingModel = null) }
        )
        controller = started
        screen.value = state
        started.get().setContent { CompositionLocalProvider(LocalVisuals provides { _, _ -> }) { CrosstuneTheme { LyricsScreen(screen.value, actions) } } }
        rule.waitForIdle()
        // The remote starts on the bar.
        rule.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        rule.waitForIdle()
    }

    private fun bar(description: Int) = rule.onNode(hasContentDescription(string(description)) and hasClickAction())

    private fun open(description: Int) {
        bar(description).performClick()
        rule.waitForIdle()
    }

    private fun row(text: Int): SemanticsNodeInteraction = rule.onAllNodes(hasText(string(text)))[0]

    private fun rowIn(card: String, text: Int): SemanticsNodeInteraction = rule.onAllNodes(hasText(string(text)) and hasAnyAncestor(hasTestTag(card)))[0]

    private fun focusRow(text: Int) {
        row(text).requestFocus()
        rule.waitForIdle()
    }

    private fun press(key: Key) {
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnIdle { checkNotNull(controller).get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun assertOnlyFocused(description: Int) {
        assertEquals(1, rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes().size)
        bar(description).assertIsFocused()
    }

    @Test
    fun backFromARowOfTheDisplayMenuLeavesTheRemoteOnTheBarButtonThatOpenedIt() {
        show()
        open(R.string.lyrics_learn)
        focusRow(R.string.setting_translate_into)
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.setting_translate_into))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(R.string.lyrics_learn)
    }

    @Test
    fun backWithTheRemoteOnTheBarButtonClosesItsMenuAndKeepsItThere() {
        show()
        open(R.string.lyrics_learn)
        bar(R.string.lyrics_learn).requestFocus()
        rule.waitForIdle()
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.setting_translate_into))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(R.string.lyrics_learn)
    }

    @Test
    fun backFromARowOfTheStudyMenuLeavesTheRemoteOnTheBarButtonThatOpenedIt() {
        show()
        open(R.string.lyrics_study)
        focusRow(R.string.lyrics_chords)
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.lyrics_chords))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(R.string.lyrics_study)
    }

    @Test
    fun backFromARowOfTheVisualsMenuLeavesTheRemoteOnTheBarButtonThatOpenedIt() {
        show()
        open(R.string.visuals_options)
        focusRow(R.string.visuals_drop)
        back()
        assertTrue(rule.onAllNodes(hasText(string(R.string.visuals_drop))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun nextVisualClosesTheVisualsMenuAndLeavesTheRemoteOnItsBarButton() {
        show()
        open(R.string.visuals_options)
        focusRow(R.string.visuals_next)
        press(Key.DirectionCenter)
        assertEquals(1, nextVisuals)
        assertTrue(rule.onAllNodes(hasText(string(R.string.visuals_next))).fetchSemanticsNodes().isEmpty())
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun droppingAVisualClosesTheVisualsMenuAndLeavesTheRemoteOnItsBarButton() {
        show()
        open(R.string.visuals_options)
        focusRow(R.string.visuals_drop)
        press(Key.DirectionCenter)
        assertEquals(1, droppedVisuals)
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun hidingTheVisualsClosesTheMenuAndLeavesTheRemoteOnItsBarButton() {
        show()
        open(R.string.visuals_options)
        focusRow(R.string.visuals_hide)
        press(Key.DirectionCenter)
        assertEquals(false, shown)
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun theVisualsBarButtonClosesTheMenuItOpened() {
        show()
        open(R.string.visuals_options)
        rule.onNodeWithTag("lyrics-visuals-options").assertExists()
        open(R.string.visuals_options)
        rule.onNodeWithTag("lyrics-visuals-options").assertDoesNotExist()
    }

    @Test
    fun fixingTheMicrophoneClosesTheVisualsMenuAndLeavesTheRemoteOnItsBarButton() {
        show(hears = false)
        open(R.string.visuals_options)
        focusRow(R.string.fix_mic_title)
        press(Key.DirectionCenter)
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun upFromTheVisualsButtonLandsOnTheLastRowOfTheMenuEvenWhenItIsBelowTheFold() {
        show()
        open(R.string.visuals_options)
        bar(R.string.visuals_options).requestFocus()
        rule.waitForIdle()
        press(Key.DirectionUp)
        val focused = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        focused.assert(hasText(string(R.string.visuals_hide)))
        val card = rule.onNodeWithTag("lyrics-visuals-options").getBoundsInRoot()
        val last = focused.getBoundsInRoot()
        assertTrue("The last row, $last, is under the card's end, $card", last.bottom <= card.bottom + 0.5.dp)
        assertTrue("The last row, $last, is above the card's start, $card", last.top >= card.top - 0.5.dp)
    }

    private fun focused() = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))

    private fun upFromTheBarButtonOfTheOpen(description: Int) {
        open(description)
        bar(description).requestFocus()
        rule.waitForIdle()
        press(Key.DirectionUp)
    }

    private fun assertOnTheCardsLastRow(card: String, last: SemanticsMatcher) {
        focused().assert(last)
        val box = rule.onNodeWithTag(card).getBoundsInRoot()
        val row = focused().getBoundsInRoot()
        assertTrue("The last row, $row, is under the card's end, $box", row.bottom <= box.bottom + 0.5.dp)
        assertTrue("The last row, $row, is above the card's start, $box", row.top >= box.top - 0.5.dp)
    }

    private val more get() = hasText(string(R.string.more_button))
    private val chords get() = hasText(string(R.string.lyrics_chords))
    private val hide get() = hasText(string(R.string.visuals_hide))

    // At the largest font the cards are taller than the 55% of the screen they get, so the row nearest the bar lies below their fold.
    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheLearnButtonLandsOnMoreAtTheEndOfTheCardAtTheLargestFont() {
        show()
        upFromTheBarButtonOfTheOpen(R.string.lyrics_learn)
        assertOnTheCardsLastRow("lyrics-display-options", more)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheLearnButtonLandsOnTheLastSettingOnceMoreIsOpen() {
        show()
        open(R.string.lyrics_learn)
        rowIn("lyrics-display-options", R.string.more_button).performSemanticsAction(SemanticsActions.Expand)
        rule.waitForIdle()
        bar(R.string.lyrics_learn).requestFocus()
        rule.waitForIdle()
        press(Key.DirectionUp)
        assertOnTheCardsLastRow("lyrics-display-options", hasContentDescription(string(R.string.setting_lines_early)))
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheStudyButtonLandsOnTheChordsAtTheEndOfTheCardAtTheLargestFont() {
        show()
        upFromTheBarButtonOfTheOpen(R.string.lyrics_study)
        assertOnTheCardsLastRow("lyrics-study-options", chords)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheVisualsButtonLandsOnHideAtTheEndOfTheCardAtTheLargestFont() {
        show(hears = false)
        upFromTheBarButtonOfTheOpen(R.string.visuals_options)
        assertOnTheCardsLastRow("lyrics-visuals-options", hide)
    }

    // With the speech model offered, over the bar, Up from the bar stops on its button first, whichever menu is open, then goes on to the card.
    private fun assertUpGoesToTheOfferThenTheCard(opener: Int, card: String, last: SemanticsMatcher, hears: Boolean = true) {
        show(hears = hears, offer = ModelOffer.MISSING)
        upFromTheBarButtonOfTheOpen(opener)
        focused().assert(hasText(string(R.string.singing_model_download)))
        press(Key.DirectionUp)
        assertOnTheCardsLastRow(card, last)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheBarWithTheLearnMenuOpenGoesToTheSpeechModelOfferAndThenTheCard() =
        assertUpGoesToTheOfferThenTheCard(R.string.lyrics_learn, "lyrics-display-options", more)

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheBarWithTheStudyMenuOpenGoesToTheSpeechModelOfferAndThenTheCard() =
        assertUpGoesToTheOfferThenTheCard(R.string.lyrics_study, "lyrics-study-options", chords)

    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheBarWithTheVisualsMenuOpenGoesToTheSpeechModelOfferAndThenTheCard() =
        assertUpGoesToTheOfferThenTheCard(R.string.visuals_options, "lyrics-visuals-options", hide, hears = false)

    // While it's being fetched the offer has no button to stop on but the one that puts it away.
    @Test
    @Config(qualifiers = "w960dp-h540dp", fontScale = 2f)
    fun upFromTheBarWhileTheSpeechModelIsFetchedStopsOnItsCloseButtonAndThenGoesToTheCard() {
        show(offer = ModelOffer.FETCHING)
        upFromTheBarButtonOfTheOpen(R.string.lyrics_study)
        focused().assert(hasContentDescription(string(R.string.singing_model_close)))
        press(Key.DirectionUp)
        assertOnTheCardsLastRow("lyrics-study-options", chords)
    }

    // With no menu open the offer is where Up from the bar goes by itself, and Up from it is the words'.
    @Test
    fun upFromTheBarWithNoMenuOpenStillGoesToTheSpeechModelOffer() {
        show(offer = ModelOffer.MISSING)
        bar(R.string.lyrics_study).requestFocus()
        rule.waitForIdle()
        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
    }

    @Test
    fun closingTheSpeechModelOfferWithTheRemoteGivesFocusBackToTheBar() {
        show(offer = ModelOffer.MISSING)
        assertOnlyFocused(R.string.lyrics_learn)
        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
        press(Key.DirectionRight)
        val close = bar(R.string.singing_model_close)
        close.assertIsFocused()
        press(Key.DirectionCenter)
        close.assertDoesNotExist()
        focused().assert(hasContentDescription(string(R.string.lyrics_learn)))
    }

    @Test
    fun closingTheSpeechModelOfferWhileItsDownloadButtonHasFocusGivesFocusBackToTheBar() {
        show(offer = ModelOffer.MISSING)
        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
        val close = bar(R.string.singing_model_close)
        close.performClick()
        close.assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_learn)
    }

    @Test
    fun closingTheSpeechModelOfferDoesNotMoveFocusFromAnotherBarTool() {
        show(offer = ModelOffer.MISSING)
        bar(R.string.lyrics_study).requestFocus()
        assertOnlyFocused(R.string.lyrics_study)
        val close = bar(R.string.singing_model_close)
        close.performClick()
        close.assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_study)
    }

    private fun startSpeechDownload(playing: Boolean = false): CompletableDeferred<Boolean> {
        val result = CompletableDeferred<Boolean>()
        show(offer = ModelOffer.MISSING, playing = playing, download = result)
        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
        press(Key.DirectionCenter)
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        return result
    }

    @Test
    fun theRemoteStaysOnTheSpeechModelOfferWhileItDownloads() {
        startSpeechDownload(playing = true)
        assertOnlyFocused(R.string.singing_model_close)
        // A slow download outlasts the bar's usual timeout while the song plays.
        rule.mainClock.advanceTimeBy(6_000)
        assertOnlyFocused(R.string.singing_model_close)
        change { it.copy(lyrics = "", lyricLines = emptyList()) }
        assertOnlyFocused(R.string.singing_model_close)
    }

    @Test
    fun aDownloadedSpeechModelGivesTheRemoteBackToTheBar() {
        val result = startSpeechDownload(playing = true)
        rule.mainClock.advanceTimeBy(6_000)
        result.complete(true)
        bar(R.string.singing_model_close).assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_learn)
        rule.mainClock.advanceTimeBy(6_000)
        bar(R.string.lyrics_learn).assertDoesNotExist()
    }

    @Test
    fun removingTheFocusedSpeechModelOfferGivesTheRemoteBackUntilTheBarTimesOut() {
        show(offer = ModelOffer.MISSING, playing = true)
        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
        rule.mainClock.advanceTimeBy(6_000)
        focused().assert(hasText(string(R.string.singing_model_download)))

        // An offer can leave the screen without Select on either of its buttons.
        change { it.copy(singingModel = null) }
        rule.onNodeWithText(string(R.string.singing_model_download)).assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_learn)
        rule.mainClock.advanceTimeBy(6_000)
        bar(R.string.lyrics_learn).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-w240dp-h540dp")
    fun theScrolledBarGoesUpToTheSpeechModelOfferAndBackToItsFirstTool() {
        show(offer = ModelOffer.MISSING, playing = true)
        open(R.string.lyrics_study)
        bar(R.string.lyrics_sync).performScrollTo().requestFocus()
        assertOnlyFocused(R.string.lyrics_sync)
        val viewport = rule.onNodeWithTag(LYRICS_BAR_TAG)
        assertTrue(viewport.fetchSemanticsNode().config[BarEndsFaded].start)

        press(Key.DirectionUp)
        focused().assert(hasText(string(R.string.singing_model_download)))
        bar(R.string.singing_model_close).performClick()
        assertOnlyFocused(R.string.lyrics_learn)
        assertFalse(viewport.fetchSemanticsNode().config[BarEndsFaded].start)
    }

    @Test
    fun aFailedSpeechModelDownloadLeavesTheRemoteOnTheOffer() {
        val result = startSpeechDownload(playing = true)
        result.complete(false)
        rule.onNodeWithText(string(R.string.singing_model_failed)).assertExists()
        assertOnlyFocused(R.string.singing_model_close)
        rule.mainClock.advanceTimeBy(6_000)
        assertOnlyFocused(R.string.singing_model_close)
    }

    @Test
    fun aDownloadedModelDoesNotTakeTheRemoteFromAnotherBarTool() {
        val result = startSpeechDownload()
        bar(R.string.lyrics_study).requestFocus()
        result.complete(true)
        bar(R.string.singing_model_close).assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_study)
    }

    @Test
    fun startingTheSpeechModelDownloadDoesNotTakeFocusFromAnotherBarTool() {
        show(offer = ModelOffer.MISSING, download = CompletableDeferred())
        bar(R.string.lyrics_study).requestFocus()
        rule.onNodeWithText(string(R.string.singing_model_download)).performClick()
        rule.onNodeWithText(string(R.string.singing_model_download)).assertDoesNotExist()
        assertOnlyFocused(R.string.lyrics_study)
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun startingTheSpeechModelDownloadOnAPhoneDoesNotFocusNotNow() {
        show(offer = ModelOffer.MISSING, download = CompletableDeferred(), phone = Phone.PIXEL)
        val download = rule.onNodeWithText(string(R.string.singing_model_download))
        download.requestFocus()
        download.assertIsFocused()
        press(Key.DirectionCenter)
        download.assertDoesNotExist()
        bar(R.string.singing_model_close).assertIsNotFocused()
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun theSpeechModelOfferGoingOnAPhoneDoesNotMoveFocusToTheBar() {
        show(offer = ModelOffer.MISSING, phone = Phone.PIXEL)
        val download = rule.onNodeWithText(string(R.string.singing_model_download))
        download.requestFocus()
        download.assertIsFocused()
        // Only a TV's remote is handed back to the bar; a phone's keyboard focus isn't moved for it.
        change { it.copy(singingModel = null) }
        download.assertDoesNotExist()
        bar(R.string.lyrics_learn).assertIsNotFocused()
    }

    // What a row's focus ring covers: a row's content starts, and ends, FOCUS_RING_ROOM inside it, while the content itself is where the card's padding puts it.
    private val density get() = app.resources.displayMetrics.density

    private fun px(dp: androidx.compose.ui.unit.Dp) = (dp.value * density).roundToInt()

    private data class Row(val id: Int, val icon: Boolean = false)

    private fun assertRowsKeepTheirContentWhereItWasAndRoomForTheRing(card: String, rows: List<Row>) {
        val box = rule.onNodeWithTag(card).getBoundsInRoot()
        val start = box.left + CARD_PADDING
        val end = box.right - CARD_PADDING
        rows.forEach { (id, icon) ->
            // A row out of the card's view has no place to measure.
            rowIn(card, id).performScrollTo()
            val name = string(id)
            val focusable = rowIn(card, id).getBoundsInRoot()
            assertEquals("$name: the row starts a ring's room before the card's padding", (start - FOCUS_RING_ROOM).value, focusable.left.value, 0.5f)
            assertEquals("$name: the row ends a ring's room after the card's padding", (end + FOCUS_RING_ROOM).value, focusable.right.value, 0.5f)
            val words = rule.onAllNodes(hasText(name) and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true)[0].getBoundsInRoot()
            // After the icon, 22 dp and the 12 beside it, where there is one.
            val where = start + if (icon) 34.dp else 0.dp
            assertEquals("$name: its words stay where the card's padding puts them", where.value, words.left.value, 0.5f)
            assertTrue("$name: its words start a ring's room inside the row", words.left - focusable.left >= FOCUS_RING_ROOM - 0.5.dp)
        }
    }

    // What the row has in the columns its ring is drawn over, seen as it's drawn: only the card's own color.
    private fun assertNothingUnderTheRing(card: String, rows: List<Row>) {
        val picture = rule.onNodeWithTag(card).captureToImage().asAndroidBitmap()
        val box = rule.onNodeWithTag(card).getBoundsInRoot()
        rows.forEach { (id, _) ->
            val focusable = rowIn(card, id).getBoundsInRoot()
            // Not where the card's own corners, 16 dp round, are what's there.
            val top = maxOf(px(focusable.top - box.top), px(CARD_CORNER))
            val bottom = minOf(px(focusable.bottom - box.top), px(box.bottom - box.top - CARD_CORNER))
            val left = px(focusable.left - box.left)
            val right = px(focusable.right - box.left)
            val room = ceil(FOCUS_RING_ROOM.value * density).toInt()
            val background = picture.getPixel(px(CARD_PADDING / 2), (top + bottom) / 2)
            for (y in top until bottom) {
                for (x in (left until left + room) + (right - room until right)) {
                    assertEquals("${string(id)}: the pixel at $x, $y, in the ring's room, is the card's color", background, picture.getPixel(x, y))
                }
            }
        }
    }

    // Whatever the remote can stop on in a card, its words keep a ring's room from its edges, chips and pickers as rows: found by what's focusable, not by name.
    private fun assertNoWordsLieUnderAFocusRing(card: String) {
        val focusable = SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused) and hasAnyAncestor(hasTestTag(card))
        val count = rule.onAllNodes(focusable, useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue("The $card has things to stop on", count > 0)
        repeat(count) { at ->
            val stop = rule.onAllNodes(focusable, useUnmergedTree = true)[at]
            stop.performScrollTo()
            val area = stop.fetchSemanticsNode()
            // A slider has a ring of its own, round all of it, and its track is in from its edge.
            if (SemanticsProperties.ProgressBarRangeInfo in area.config) return@repeat
            val box = area.boundsInRoot
            wordsIn(area).forEach { words ->
                assertTrue("$words, in $box in the $card, starts under the ring", words.left - box.left >= px(FOCUS_RING_ROOM) - 0.5f)
                assertTrue("$words, in $box in the $card, ends under the ring", box.right - words.right >= px(FOCUS_RING_ROOM) - 0.5f)
            }
        }
    }

    private fun wordsIn(node: SemanticsNode): List<androidx.compose.ui.geometry.Rect> =
        node.children.flatMap { if (SemanticsProperties.Text in it.config) listOf(it.boundsInRoot) else wordsIn(it) }

    @Test
    fun theDisplayMenusRowsLeaveTheirFocusRingRoomWithoutMovingTheirContent() {
        val card = "lyrics-display-options"
        show(learning = Learning(script = Script.JAPANESE, translation = true, romanized = true, wordsAs = WordsAs.KANA))
        open(R.string.lyrics_learn)
        // Opened by its action, not a tap: a tap's ripple fades on the platform's clock, not the test's, from about half a second after it
        // and for another half, tinting the room the ring is drawn in, which is what the pixels below look at.
        rowIn(card, R.string.more_button).performSemanticsAction(SemanticsActions.Expand)
        rule.waitForIdle()
        val rows = listOf(
            Row(R.string.setting_translate_into), Row(R.string.setting_translation_server), Row(R.string.more_button, icon = true),
            Row(R.string.setting_untranslated), Row(R.string.lyrics_romaji_typed), Row(R.string.lyrics_katakana_as_hiragana)
        )
        assertRowsKeepTheirContentWhereItWasAndRoomForTheRing(card, rows)
        rows.forEach {
            rowIn(card, it.id).performScrollTo()
            assertNothingUnderTheRing(card, listOf(it))
        }
        assertNoWordsLieUnderAFocusRing(card)
    }

    @Test
    fun theStudyMenusRowsLeaveTheirFocusRingRoomWithoutMovingTheirContent() {
        val card = "lyrics-study-options"
        show()
        open(R.string.lyrics_study)
        val rows = listOf(Row(R.string.choose_lines, icon = true), Row(R.string.practice_song, icon = true), Row(R.string.lyrics_chords, icon = true))
        assertRowsKeepTheirContentWhereItWasAndRoomForTheRing(card, rows)
        assertNothingUnderTheRing(card, rows)
        assertNoWordsLieUnderAFocusRing(card)
    }

    @Test
    fun theVisualsMenusRowsLeaveTheirFocusRingRoomWithoutMovingTheirContent() {
        val card = "lyrics-visuals-options"
        show(hears = false)
        open(R.string.visuals_options)
        val rows = listOf(
            Row(R.string.fix_mic_title, icon = true), Row(R.string.visuals_next, icon = true), Row(R.string.visuals_drop, icon = true),
            Row(R.string.visuals_only, icon = true), Row(R.string.visuals_hide, icon = true)
        )
        assertRowsKeepTheirContentWhereItWasAndRoomForTheRing(card, rows)
        rows.forEach {
            rowIn(card, it.id).performScrollTo()
            assertNothingUnderTheRing(card, listOf(it))
        }
        assertNoWordsLieUnderAFocusRing(card)
    }

    // The room is what the ring takes: read off a row that has it focused, where its pixels stop being the ring's. Material draws the ring in
    // float pixels, 4 dp of them, so at a density of 1.33 it is 5.33 pixels, six of them touched.
    private fun assertTheRingTakesNoMoreOfARowThanItsRoom() {
        show()
        open(R.string.lyrics_study)
        focusRow(R.string.lyrics_chords)
        val picture = rule.onNodeWithTag("lyrics-study-options").captureToImage().asAndroidBitmap()
        val box = rule.onNodeWithTag("lyrics-study-options").getBoundsInRoot()
        val focusable = row(R.string.lyrics_chords).getBoundsInRoot()
        // Above the row's content, beside nothing, where only the ring and what the focus tints is.
        val y = px(focusable.top - box.top + 6.dp)
        val left = px(focusable.left - box.left)
        // What Material draws, written out here rather than read off the room the app leaves, which would follow it wherever it went.
        val drawn = ceil(4 * density).toInt()
        val inside = picture.getPixel(left + drawn * 2, y)
        val ring = (0 until drawn * 2).count { picture.getPixel(left + it, y) != inside }
        assertEquals("The ring's width, in pixels", drawn, ring)
        assertEquals("The room a row leaves it, in pixels", drawn, with(Density(density)) { ringRoomPx() })
        // And the row's words start past it, where the card's padding puts them.
        val words = rule.onAllNodes(hasText(string(R.string.lyrics_chords)) and hasAnyAncestor(hasTestTag("lyrics-study-options")), useUnmergedTree = true)[0].getBoundsInRoot()
        assertTrue("The words start at ${words.left}, under the ring's ${drawn}px from ${focusable.left}", px(words.left - focusable.left) >= drawn)
    }

    @Test
    fun theFocusRingTakesNoMoreOfARowThanTheRoomItIsGiven() = assertTheRingTakesNoMoreOfARowThanItsRoom()

    // At 1.33, as a 720p TV has it.
    @Test
    @Config(qualifiers = "w960dp-h540dp-tvdpi")
    fun theFocusRingTakesNoMoreOfARowThanTheRoomItIsGivenAtTvDensity() = assertTheRingTakesNoMoreOfARowThanItsRoom()

    private companion object {
        val CARD_PADDING = 16.dp
        val CARD_CORNER = 16.dp
    }

    private fun onlyVisuals(playing: Boolean = false) {
        show(playing = playing)
        open(R.string.visuals_options)
        focusRow(R.string.visuals_only)
        press(Key.DirectionCenter)
    }

    // The bar goes with the words, so the remote goes to the one thing left on the screen, which brings the words back.
    private fun assertOnTheWayBackToTheWords() {
        assertTrue(rule.onAllNodes(hasContentDescription(string(R.string.visuals_options))).fetchSemanticsNodes().isEmpty())
        val focused = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        focused.assert(SemanticsMatcher("brings the words back") { it.config.getOrNull(SemanticsActions.OnClick)?.label == string(R.string.visuals_show_words) })
    }

    @Test
    fun onlyVisualsLeavesTheRemoteOnTheWayBackToTheWordsAndSelectGivesItToTheVisualsButton() {
        onlyVisuals()
        assertOnTheWayBackToTheWords()
        press(Key.DirectionCenter)
        assertOnlyFocused(R.string.visuals_options)
    }

    // While a song plays the bar's time runs out under the visuals too; Select still brings the words back whenever it comes.
    @Test
    fun selectOnOnlyVisualsWhileTheBarsTimeRunsGivesTheRemoteToTheVisualsButton() = selectOnOnlyVisualsAfter(3_000)

    @Test
    fun selectOnOnlyVisualsAfterTheBarsTimeRanOutGivesTheRemoteToTheVisualsButton() = selectOnOnlyVisualsAfter(6_000)

    @Test
    fun enterOnOnlyVisualsAfterTheBarsTimeRanOutGivesTheRemoteToTheVisualsButton() = selectOnOnlyVisualsAfter(6_000, Key.Enter)

    @Test
    fun backFromOnlyVisualsAfterTheBarsTimeRanOutGivesTheRemoteToTheVisualsButton() {
        onlyVisuals(playing = true)
        rule.mainClock.advanceTimeBy(6_000)
        back()
        rule.onNodeWithText("A made up line").assertExists()
        assertOnlyFocused(R.string.visuals_options)
    }

    private fun selectOnOnlyVisualsAfter(waitMs: Long, select: Key = Key.DirectionCenter) {
        onlyVisuals(playing = true)
        rule.mainClock.advanceTimeBy(waitMs)
        assertOnTheWayBackToTheWords()
        press(select)
        rule.onNodeWithText("A made up line").assertExists()
        assertOnlyFocused(R.string.visuals_options)
        // The bar's time starts again from the key that brought the words back, not from the last one before the visuals.
        rule.mainClock.advanceTimeBy(4_000)
        assertOnlyFocused(R.string.visuals_options)
    }

    // On a phone, the tap that brings the words back shows the bar too, as any touch on the words does.
    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun aTapOnOnlyVisualsAfterTheBarsTimeRanOutBringsTheWordsBackWithTheBarOnAPhone() {
        show(playing = true, phone = Phone.PIXEL)
        open(R.string.visuals_options)
        row(R.string.visuals_only).performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(6_000)
        assertTrue(rule.onAllNodes(hasContentDescription(string(R.string.visuals_options))).fetchSemanticsNodes().isEmpty())
        rule.onNode(SemanticsMatcher("brings the words back") { it.config.getOrNull(SemanticsActions.OnClick)?.label == string(R.string.visuals_show_words) }).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("A made up line").assertExists()
        bar(R.string.visuals_options).assertExists()
    }

    @Test
    fun backFromOnlyVisualsGivesTheRemoteToTheVisualsButton() {
        onlyVisuals()
        assertOnTheWayBackToTheWords()
        back()
        assertOnlyFocused(R.string.visuals_options)
    }

    @Test
    fun afterTheWordsAreBackTheNextKeyMovesTheRemoteOnFromTheVisualsButton() {
        onlyVisuals()
        press(Key.DirectionCenter)
        // The first key after the words are back moves it on from the button, as on any other screen.
        press(Key.DirectionLeft)
        assertTrue(focusedNodes().size == 1)
        bar(R.string.visuals_options).assertIsNotFocused()
    }

    // The song's lines open over the words, in a sheet of their own; away again, the remote is where it came from.
    @Test
    fun chooseLinesAndBackLeavesTheRemoteOnTheStudyButton() {
        show()
        open(R.string.lyrics_study)
        focusRow(R.string.choose_lines)
        press(Key.DirectionCenter)
        assertTrue(rule.onAllNodes(hasText(string(R.string.choose_lines))).fetchSemanticsNodes().isEmpty())
        // The sheet is a window of its own, with the remote in it too, and put away as Back does it.
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        rule.waitForIdle()
        assertEquals(1, rule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().size)
        assertOnlyFocused(R.string.lyrics_study)
    }

    // Practice takes the screen over, and gives it back with the remote on Study (Issue #1137); until then it has somewhere to be.
    @Test
    fun practisingTheSongClosesTheStudyMenuAndLeavesTheRemoteOnItsBarButton() {
        show()
        open(R.string.lyrics_study)
        focusRow(R.string.practice_song)
        press(Key.DirectionCenter)
        assertEquals(1, practised)
        assertOnlyFocused(R.string.lyrics_study)
    }

    private fun focusedNodes() = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)).fetchSemanticsNodes()

    // The remote's first key after the words are back moves it on from the visuals button, so words arriving for the song leave it
    // where the key moved it instead of pulling it back to the visuals button or the bar's first button (Issue #1484).
    @Test
    fun wordsArrivingAfterAKeyMovedTheRemoteFromTheVisualsButtonLeaveItWhereItIs() {
        show(words = false)
        open(R.string.visuals_options)
        focusRow(R.string.visuals_only)
        press(Key.DirectionCenter)
        press(Key.DirectionCenter)
        bar(R.string.visuals_options).assertIsFocused()
        press(Key.DirectionLeft)
        val movedTo = focusedNodes().single().id
        change { it.copy(lyrics = "A made up line", lyricLines = listOf(LyricLine(1_000, "A made up line"))) }
        assertEquals(movedTo, focusedNodes().single().id)
        bar(R.string.visuals_options).assertIsNotFocused()
    }

    // Practice closed with the words gone has no Study button to give the remote back to, so it goes to the bar.
    @Test
    fun practiceClosedWithNoWordsLeftLeavesTheRemoteOnTheBar() {
        show()
        change { it.copy(practice = Practice()) }
        change { it.copy(practice = null, lyrics = "", lyricLines = emptyList()) }
        bar(R.string.visuals_options).assertIsFocused()
    }

    // The remote that isn't in a menu is left where it is when the menu goes, rather than taken to the button that opened it.
    @Test
    fun aMenuTheRemoteIsNotInLeavesItWhereItIsWhenItCloses() {
        show()
        open(R.string.lyrics_study)
        bar(R.string.lyrics_learn).requestFocus()
        rule.waitForIdle()
        back()
        assertOnlyFocused(R.string.lyrics_learn)
    }

    // What a remote or a screen reader is told of the bar's tools: which of them is lit.
    @Test
    fun theBarButtonOfTheOpenMenuIsSelectedAndNoOtherIs() {
        show()
        listOf(R.string.lyrics_learn, R.string.lyrics_study, R.string.visuals_options).forEach { bar(it).assertIsNotSelected() }
        open(R.string.lyrics_study)
        bar(R.string.lyrics_study).assertIsSelected()
        bar(R.string.lyrics_learn).assertIsNotSelected()
        bar(R.string.visuals_options).assertIsNotSelected()
        open(R.string.lyrics_study)
        bar(R.string.lyrics_study).assertIsNotSelected()
        open(R.string.lyrics_learn)
        bar(R.string.lyrics_learn).assertIsSelected()
        open(R.string.lyrics_learn)
        open(R.string.visuals_options)
        bar(R.string.visuals_options).assertIsSelected()
        bar(R.string.lyrics_study).assertIsNotSelected()
    }

    private fun moreAction(action: SemanticsPropertyKey<AccessibilityAction<() -> Boolean>>): Boolean {
        val node = rowIn("lyrics-display-options", R.string.more_button).fetchSemanticsNode()
        return rule.runOnIdle { checkNotNull(node.config[action].action).invoke() }.also { rule.waitForIdle() }
    }

    private fun lines() = rule.onAllNodes(hasContentDescription(string(R.string.setting_lines_early))).fetchSemanticsNodes()

    // What a screen reader is told of More, folded or open, and that its action took.
    @Test
    fun moreIsExpandedAndCollapsedByItsActionsWhichSayTheyTook() {
        show()
        open(R.string.lyrics_learn)
        assertTrue(lines().isEmpty())
        assertTrue(moreAction(SemanticsActions.Expand))
        assertTrue(lines().isNotEmpty())
        assertTrue(moreAction(SemanticsActions.Collapse))
        assertTrue(lines().isEmpty())
    }

    // The words go while a menu is open: a menu of the words has nothing to show for them, and goes with them.
    @Test
    fun theLearnMenuShowsNothingOnceTheWordsAreGone() {
        show()
        open(R.string.lyrics_learn)
        assertTrue(rule.onAllNodes(hasText(string(R.string.setting_translate_into))).fetchSemanticsNodes().isNotEmpty())
        change { it.copy(lyrics = "", lyricLines = emptyList()) }
        assertTrue(rule.onAllNodes(hasText(string(R.string.setting_translate_into))).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theStudyMenuShowsNothingOnceTheWordsAreGone() {
        show()
        open(R.string.lyrics_study)
        assertTrue(rule.onAllNodes(hasText(string(R.string.lyrics_chords))).fetchSemanticsNodes().isNotEmpty())
        change { it.copy(lyrics = "", lyricLines = emptyList()) }
        assertTrue(rule.onAllNodes(hasText(string(R.string.lyrics_chords))).fetchSemanticsNodes().isEmpty())
    }

    // The offer to report problems answered with the remote on it gives it back to the bar, every time it is answered, the first included.
    @Test
    fun theRemoteOnTheReportOfferGoesBackToTheBarOnceItIsAnswered() {
        show(problems = setOf(SongProblem.NO_LYRICS))
        rule.mainClock.advanceTimeBy(1_000)
        val yes = rule.onNodeWithText(string(R.string.auto_report_yes))
        yes.requestFocus()
        rule.waitForIdle()
        yes.assertIsFocused()
        press(Key.DirectionCenter)
        bar(R.string.lyrics_learn).assertIsFocused()
        // Again, from the bar.
        yes.requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        bar(R.string.lyrics_learn).assertIsFocused()
    }

    // The words arrive for a song whose bar is away: the remote is not pulled onto a bar that isn't there, only to find it on the first key.
    @Test
    fun wordsThatArriveWhileTheBarIsAwayDoNotTakeTheRemoteToItWhenItComesBack() {
        show(words = false, playing = true)
        rule.mainClock.advanceTimeBy(6_000)
        change { it.copy(lyrics = "A made up line", lyricLines = listOf(LyricLine(1_000, "A made up line"))) }
        rule.mainClock.advanceTimeBy(6_000)
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(hasContentDescription(string(R.string.lyrics_learn)) and hasClickAction()).fetchSemanticsNodes().isEmpty())
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        bar(R.string.lyrics_learn).assertIsNotFocused()
    }

    // The bar goes while the remote is on it: the remote is handed to the line being sung, not left for Android to put on Dismiss (Issue #1483).
    @Test
    fun theRemoteOnTheBarGoesToTheWordsWhenTheBarGoes() {
        show(playing = true)
        assertOnlyFocused(R.string.lyrics_learn)
        rule.mainClock.advanceTimeBy(6_000)
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(hasContentDescription(string(R.string.lyrics_learn)) and hasClickAction()).fetchSemanticsNodes().isEmpty())
        assertEquals(1, focusedNodes().size)
        assertEquals(1, rule.onAllNodes(isFocused() and hasTestTag(LYRIC_LINE_TAG)).fetchSemanticsNodes().size)
    }

    /** The color the text of a captured node is drawn in: after the background, the one most of its pixels have. */
    private fun Bitmap.ink(): Int {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return pixels.toList().groupingBy { it }.eachCount().entries.sortedByDescending { it.value }[1].key
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xxhdpi")
    fun theDueCountOnPracticeIsDrawnInTheAccentAndTheLinesCountIsNot() {
        show()
        open(R.string.lyrics_study)
        val due = rule.onNodeWithText(app.getString(R.string.practice_due, 1), useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val count = rule.onNodeWithText("1", useUnmergedTree = true).captureToImage().asAndroidBitmap()
        assertNotEquals(count.ink(), due.ink())
    }
}

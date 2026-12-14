package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Setting the kinds of card and what each side shows, through the practice screen's card options. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class CardTypesPanelTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun string(id: Int) = context.getString(id)

    private val japanese = SavedLine(
        "夜空を見上げて", reading = "よぞらをみあげて", romanized = "yozora o miagete", translation = "Looking up at the night sky",
        title = "Night Song", artist = "The Band", startMs = 1_000, endMs = 4_000, ruby = listOf(Ruby("夜空", "よぞら"), Ruby("を"), Ruby("見上", "みあ"), Ruby("げて")), line = "夜空を見上げて"
    )
    private val english = SavedLine("Look up at the night sky", translation = "Mira el cielo de noche", title = "Night Song", artist = "The Band")

    private var state by mutableStateOf(UiState())
    private val changes = mutableListOf<List<CardType>>()
    private val readAs = mutableListOf<List<String>>()
    private var replays = 0
    private lateinit var back: OnBackPressedDispatcher

    @Test
    fun changingWhoSavesTheCardsKeepsTheEditorOpenAndUsesTheNewAction() {
        var actions by mutableStateOf(ScreenActions(onCardTypesChange = { _, _ -> error("Used the old action") }))
        composeRule.setContent {
            CrosstuneTheme { CardTypesPanel(japanese, DEFAULT_CARD_TYPES, false, actions, onClose = {}) }
        }
        val read = string(R.string.card_type_read)
        composeRule.onNodeWithContentDescription("$read, ${string(R.string.card_type_edit)}").performClick()
        composeRule.runOnIdle {
            actions = ScreenActions(onCardTypesChange = { list, save -> if (save) changes += list })
        }
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Read aloud")
        composeRule.runOnIdle {
            assertEquals(listOf(READ_IT.copy(name = "Read aloud"), HEAR_IT, TRANSLATE_IT), changes.last())
        }
    }

    private fun show(line: SavedLine = japanese, turned: Boolean = false, caughtUp: Boolean = false, sound: LineSound = LineSound.NONE, learning: Learning = Learning()) {
        state = UiState(
            practice = if (caughtUp) Practice() else Practice(queue = listOf(line), total = 2, done = 0, turned = turned, sound = sound),
            savedLines = listOf(line), cardTypes = DEFAULT_CARD_TYPES, learning = learning
        )
        val actions = ScreenActions(
            onCardTypesChange = { list, _ -> changes += list; state = state.copy(cardTypes = list) },
            onReadCardAs = { readAs += it },
            onReplayLine = { replays++ }
        )
        composeRule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current) { "Expected a back dispatcher" }.onBackPressedDispatcher
            CrosstuneTheme {
                colors = MaterialTheme.colorScheme
                PracticeScreen(state, actions)
            }
        }
        composeRule.waitForIdle()
    }

    private lateinit var colors: ColorScheme

    private fun openOptions() {
        composeRule.onNodeWithContentDescription(string(R.string.practice_card_options)).performClick()
        composeRule.waitForIdle()
    }

    private fun edit(title: String) {
        composeRule.onNodeWithContentDescription("$title, ${string(R.string.card_type_edit)}").performClick()
        composeRule.waitForIdle()
    }

    private val read get() = state.cardTypes.first { it.id == READ_TYPE }

    private fun pressBack() {
        composeRule.runOnIdle { back.onBackPressed() }
        composeRule.waitForIdle()
    }

    /** Back as Android gives it to the menu open over the screen, which has its own window. */
    private fun pressBackOnTheMenu() {
        val root = composeRule.onNode(isPopup()).fetchSemanticsNode().root
        val window = (root as ViewRootForTest).view.rootView
        composeRule.runOnUiThread {
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        composeRule.waitForIdle()
    }

    private fun width(node: SemanticsNodeInteraction): Dp = node.getBoundsInRoot().let { it.right - it.left }

    /** A swipe back held halfway, looked at, then let go of without going back. */
    private fun halfSwipedBack(look: () -> Unit) {
        val edge = { progress: Float -> BackEventCompat(10f, 500f, progress, BackEventCompat.EDGE_LEFT) }
        composeRule.runOnIdle {
            back.dispatchOnBackStarted(edge(0f))
            back.dispatchOnBackProgressed(edge(0.5f))
        }
        composeRule.waitForIdle()
        look()
        composeRule.runOnIdle { back.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
    }

    /** How many of [image]'s pixels in its columns [from] to [to] aren't its top left corner's color. */
    private fun ink(image: Bitmap, from: Int, to: Int): Int {
        val ground = image.getPixel(0, 0)
        return (from until to).sumOf { x -> (0 until image.height).count { y -> image.getPixel(x, y) != ground } }
    }

    @Test
    @Config(fontScale = 2f)
    fun eachKindShowsAMarkForEverythingOnASideTheSizeOfTheIconsBesideItAtTheLargestFont() {
        // A Japanese line, one kind: its words in front; behind, how they read, in Latin letters, what they mean and the sound.
        show(japanese)
        state = state.copy(cardTypes = listOf(CardType("marks", "Marks", true, CardOptions())))
        openOptions()
        val root = composeRule.onRoot().getBoundsInRoot()
        val density = composeRule.density
        for (mark in listOf(Script.JAPANESE.glyph, "あ", "a")) {
            val nodes = composeRule.onAllNodesWithText(mark, useUnmergedTree = true)
            assertTrue("no $mark drawn", nodes.fetchSemanticsNodes().isNotEmpty())
            for (index in nodes.fetchSemanticsNodes().indices) {
                val drawn = nodes[index].getBoundsInRoot()
                assertTrue("$mark at $drawn", drawn.right > drawn.left && drawn.bottom > drawn.top && drawn.left >= root.left && drawn.right <= root.right)
                val layouts = mutableListOf<TextLayoutResult>()
                nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
                // A letter as big as the 14 or 24 dp icons it stands with, not grown with the font as words are.
                val letter = with(density) { layouts.single().layoutInput.style.fontSize.toPx().toDp() }
                assertTrue("$mark is $letter", listOf(14.dp * 0.85f, 24.dp * 0.85f).any { (it - letter).value in -0.5f..0.5f })
            }
        }
    }

    @Test
    fun eachSidesMarksAreInTheOrderTheSideShowsThemWithTheArrowBetweenTheSides() {
        show(japanese)
        // In front, the words and what they mean; behind, the sound, how they read and the same in Latin letters.
        state = state.copy(cardTypes = listOf(CardType("marks", "Marks", true, CardOptions(CardSide(translation = true), CardSide(words = false, sound = true, readings = true, latin = true)))))
        openOptions()
        val glyphs = composeRule.onAllNodesWithText(Script.JAPANESE.glyph, useUnmergedTree = true)
        // The first of the front's marks big at the start, then all of each side small.
        assertEquals(2, glyphs.fetchSemanticsNodes().size)
        val small = (0 until 2).map { glyphs[it].getBoundsInRoot() }.maxBy { it.left }
        val kana = composeRule.onNodeWithText("あ", useUnmergedTree = true).getBoundsInRoot()
        val latin = composeRule.onNodeWithText("a", useUnmergedTree = true).getBoundsInRoot()
        // Between the words and how they read: what they mean, the arrow and the sound, each 14 dp with 4 dp around.
        assertEquals(4 * 4f + 3 * 14f, (kana.left - small.right).value, 1f)
        assertTrue("Latin letters come after the reading", latin.left > kana.right)
    }

    @Test
    fun aKindThatsOnIsLitAndOutlinedAndOneThatsOffIsNeither() {
        show()
        openOptions()
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        fun px(dp: Dp) = with(composeRule.density) { dp.roundToPx() }
        fun same(a: Int, b: Int) = Color(a).let { x -> Color(b).let { y -> kotlin.math.abs(x.red - y.red) + kotlin.math.abs(x.green - y.green) + kotlin.math.abs(x.blue - y.blue) < 0.03f } }
        // The kind's fill beside its first mark, and its frame's own edge 12dp to the left of that.
        fun look(title: Int): Pair<Int, Int> {
            val row = composeRule.onNodeWithContentDescription(string(title)).getBoundsInRoot()
            val y = px((row.top + row.bottom) / 2)
            return image.getPixel(px(row.left) + 2, y) to image.getPixel(px(row.left - 12.dp) + 1, y)
        }
        // Read it is on, Hear it is off.
        val (onFill, onEdge) = look(R.string.card_type_read)
        val (offFill, offEdge) = look(R.string.card_type_hear)
        assertTrue("off is lit: ${Integer.toHexString(offFill)}", same(offFill, colors.surfaceContainerHighest.toArgb()))
        assertTrue("off is outlined", same(offEdge, offFill))
        assertFalse("on isn't lit: ${Integer.toHexString(onFill)}", same(onFill, colors.surfaceContainerHighest.toArgb()))
        assertFalse("on isn't outlined", same(onEdge, onFill))
    }

    @Test
    fun theLastKindOnStaysOnAndAnotherCanBeTurnedOnAndThenAnyOff() {
        show()
        openOptions()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_hear)).performClick()
        assertTrue(state.cardTypes.first { it.id == HEAR_TYPE }.on)
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertIsEnabled().performClick()
        assertFalse(read.on)
        // Hear it is the one left on now, and stays.
        composeRule.onNodeWithContentDescription(string(R.string.card_type_hear)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertIsEnabled()
    }

    @Test
    fun aNewKindStartsLikeTheFirstOpensItsEditorAndCanBeNamedAndDeleted() {
        show()
        openOptions()
        composeRule.onNodeWithText(string(R.string.card_type_new)).performClick()
        val made = state.cardTypes.last()
        assertEquals("type1", made.id)
        assertEquals(read.options, made.options)
        composeRule.onNodeWithText(string(R.string.card_type_name)).assertExists()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Mine")
        assertEquals("Mine", state.cardTypes.last().name)
        composeRule.onNodeWithContentDescription(string(R.string.card_type_delete)).performClick()
        assertEquals(DEFAULT_CARD_TYPES.map { it.id }, state.cardTypes.map { it.id })
        // Back in the list, a second new one takes the next free name.
        composeRule.onNodeWithText(string(R.string.card_type_new)).performClick()
        assertEquals("type1", state.cardTypes.last().id)
        // With that one kept, the one after it.
        composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        composeRule.onNodeWithText(string(R.string.card_type_new)).performClick()
        assertEquals(listOf("type1", "type2"), state.cardTypes.map { it.id }.takeLast(2))
        // Deleted, it's the list that's left, so one Back closes the options.
        composeRule.onNodeWithContentDescription(string(R.string.card_type_delete)).performClick()
        pressBack()
        composeRule.onNodeWithTag("practice-card-options").assertDoesNotExist()
    }

    @Test
    fun aCursorPutInAPresetsNameLeavesItsNameAsItIs() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        // Its name follows the app's language until it is typed over.
        assertNull(read.name)
        composeRule.onNode(hasSetTextAction()).performTextInputSelection(TextRange(0))
        composeRule.waitForIdle()
        assertNull(read.name)
        assertTrue(changes.isEmpty())
        composeRule.onNodeWithContentDescription(string(R.string.card_type_reset)).assertDoesNotExist()
    }

    @Test
    fun aPresetCanComeBackAsItWasOnceItsBeenChanged() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.card_type_reset)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_delete)).assertDoesNotExist()
        val translation = composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation))
        translation.assertIsOff().performClick()
        translation.assertIsOn()
        assertFalse(state.cardTypes.first().options.front.translation == DEFAULT_CARD_TYPES.first().options.front.translation)
        composeRule.onNodeWithContentDescription(string(R.string.card_type_reset)).performClick()
        assertEquals(DEFAULT_CARD_TYPES.first(), read)
        // And back to the list, the card is itself again rather than the side that was being set.
        val layer = composeRule.onNodeWithTag("card-layer-${R.string.lyrics_translation}", useUnmergedTree = true)
        layer.assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_hear)).assertExists()
        layer.assertDoesNotExist()
    }

    @Test
    fun aSideBeingSetShowsOnTheCardOnlyWhileTheOptionsAreOpenAndANewCardPutsThemAway() {
        show()
        val layer = composeRule.onNodeWithTag("card-layer-${R.string.lyrics_translation}", useUnmergedTree = true)
        val panel = composeRule.onNodeWithTag("practice-card-options")
        openOptions()
        edit(string(R.string.card_type_read))
        layer.assertExists()
        // Put away with a side open, the card is itself again, and still once they open again.
        openOptions()
        panel.assertDoesNotExist()
        layer.assertDoesNotExist()
        openOptions()
        panel.assertExists()
        layer.assertDoesNotExist()
        // The next card starts with them away.
        state = state.copy(practice = checkNotNull(state.practice).copy(queue = listOf(japanese.copy(text = "星が見える")), done = 1))
        composeRule.waitForIdle()
        panel.assertDoesNotExist()
        openOptions()
        panel.assertExists()
    }

    @Test
    fun aKindBeingSetShowsOnTheCardInPlaceOfTheLinesOwn() {
        show()
        val meaning = composeRule.onNodeWithTag("card-layer-${R.string.lyrics_translation}", useUnmergedTree = true)
        openOptions()
        // The line is Read it's, but Translate it's front is the one set: what the line means is on.
        edit(string(R.string.card_type_translate))
        meaning.assertIsOn()
    }

    @Test
    fun theBackOfACardIsSetSeparatelyFromItsFront() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithText(string(R.string.practice_front)).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.practice_back)).assertIsNotSelected().performClick()
        composeRule.onNodeWithText(string(R.string.practice_back)).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.practice_front)).assertIsNotSelected()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).performClick()
        assertEquals(DEFAULT_CARD_TYPES.first().options.front, read.options.front)
        assertFalse(DEFAULT_CARD_TYPES.first().options.back.translation == read.options.back.translation)
        composeRule.onNodeWithText(string(R.string.practice_front)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).performClick()
        assertEquals(DEFAULT_CARD_TYPES.first().options.front.translation, !read.options.front.translation)
    }

    @Test
    fun aSwipeBackTakesAwayOnlyWhatsOnTopInTheOptions() {
        show(turned = true)
        openOptions()
        val panel = composeRule.onNodeWithTag("practice-card-options")
        val whole = width(panel)
        // In the list, it's the options that go, a tenth smaller all the way.
        halfSwipedBack { assertEquals(whole.value * 0.95f, width(panel).value, 0.5f) }
        assertEquals(whole.value, width(panel).value, 0.5f)
        // Setting a kind, the options stay and the kind goes.
        edit(string(R.string.card_type_read))
        val name = composeRule.onNode(hasSetTextAction())
        val field = width(name)
        halfSwipedBack {
            assertEquals(whole.value, width(panel).value, 0.5f)
            assertEquals(field.value * 0.95f, width(name).value, 0.5f)
        }
        pressBack()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_hear)).assertExists()
        // Fixing the reading, the same.
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).performClick()
        val title = composeRule.onNodeWithText(string(R.string.practice_fix_reading))
        val words = width(title)
        halfSwipedBack {
            assertEquals(whole.value, width(panel).value, 0.5f)
            assertEquals(words.value * 0.95f, width(title).value, 0.5f)
        }
        pressBack()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_hear)).assertExists()
        pressBack()
        panel.assertDoesNotExist()
    }

    @Test
    fun theWayTheWordsAreWrittenShowsWithACheck() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        val words = composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words))
        // The end of each choice, where the check goes.
        fun mark(choice: Int): Int {
            words.performTouchInput { longClick() }
            val image = composeRule.onNodeWithText(string(choice)).captureToImage().asAndroidBitmap()
            val end = with(composeRule.density) { 12.dp.roundToPx() }
            val ink = ink(image, image.width - end - with(composeRule.density) { 24.dp.roundToPx() }, image.width - end)
            pressBackOnTheMenu()
            return ink
        }
        // As the lyrics write them at first, then as written, once picked.
        val picked = mark(R.string.card_words_as_lyrics)
        val other = mark(R.string.lyrics_display_original)
        assertTrue("checked $picked, not $other", picked > other)
        words.performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_original)).performClick()
        assertTrue(mark(R.string.lyrics_display_original) > mark(R.string.card_words_as_lyrics))
    }

    @Test
    fun aDragWithOneFingerOnALineChangesNothing() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        changes.clear()
        // Off the line, so it's not a tap either.
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).performTouchInput { swipe(center, Offset(width * 2f, centerY)) }
        composeRule.waitForIdle()
        assertEquals(emptyList<List<CardType>>(), changes)
    }

    @Test
    fun caughtUpTheOptionsAreSetOnALineKept() {
        show(caughtUp = true)
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).assertExists()
        composeRule.onNodeWithText(string(R.string.practice_caught_up)).assertDoesNotExist()
    }

    @Test
    fun aLineWrittenInJapaneseCanBeShownInKanaOrLatinOrAsTheLyricsWriteIt() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        // How it reads goes over the words, written out on its line.
        assertEquals(1, composeRule.onAllNodes(hasText("よぞらをみあげて"), useUnmergedTree = true).fetchSemanticsNodes().size)
        val words = composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words))
        // Held, it offers the ways to write it, and Back puts them away again with nothing picked.
        words.performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_kana)).assertExists()
        pressBackOnTheMenu()
        composeRule.onNodeWithText(string(R.string.lyrics_display_kana)).assertDoesNotExist()
        composeRule.onNodeWithTag("practice-card-options").assertExists()
        words.performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_kana)).performClick()
        assertEquals(WordsAs.KANA, read.options.front.wordsAs)
        // Picked, the choices go.
        composeRule.onNodeWithText(string(R.string.lyrics_display_latin)).assertDoesNotExist()
        // Not as written any more, nothing goes over the words.
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_latin)).performClick()
        assertEquals(WordsAs.LATIN, read.options.front.wordsAs)
        // In Latin letters already, the Latin line isn't offered again.
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_original)).performClick()
        assertEquals(WordsAs.WRITTEN, read.options.front.wordsAs)
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.card_words_as_lyrics)).performClick()
        assertNull(read.options.front.wordsAs)
        // The Latin letters are spelled as the lyrics spell them, with no way to spell them otherwise here.
        val latin = composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).fetchSemanticsNode()
        assertTrue(latin.config[SemanticsActions.CustomActions].none { it.label == string(R.string.lyrics_romaji_typed) })
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).performClick()
        assertFalse(DEFAULT_CARD_TYPES.first().options.front.readings == read.options.front.readings)
    }

    @Test
    fun aSideOffersWhatGoesWithTheWordsAsTheLyricsWriteThemUnlessPicked() {
        show(learning = Learning(wordsAs = WordsAs.KANA))
        openOptions()
        edit(string(R.string.card_type_read))
        // In kana, as the lyrics are, nothing goes over the words; their Latin letters can still go under.
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).assertExists()
        // In Latin letters, there's no Latin line to add either.
        state = state.copy(learning = Learning(wordsAs = WordsAs.LATIN))
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).assertDoesNotExist()
        // Picked as written for the side, both are back.
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_original)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).assertExists()
    }

    @Test
    fun aSideInLatinLettersShowsThemOnceWithTheWordsAndAloneWithout() {
        show(learning = Learning(wordsAs = WordsAs.LATIN))
        fun front(side: CardSide) {
            state = state.copy(cardTypes = listOf(READ_IT.copy(options = CardOptions(front = side))))
            composeRule.waitForIdle()
        }
        front(CardSide(latin = true))
        assertEquals(1, composeRule.onAllNodes(hasText("yozora o miagete"), useUnmergedTree = true).fetchSemanticsNodes().size)
        front(CardSide(words = false, latin = true))
        assertEquals(1, composeRule.onAllNodes(hasText("yozora o miagete"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun aLineInChineseOffersItsReadingsOverItButNoKana() {
        show(SavedLine("我爱你", reading = "wǒ ài nǐ", romanized = "wǒ ài nǐ", translation = "I love you", title = "Night Song", artist = "The Band"))
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).assertExists()
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_kana)).assertDoesNotExist()
    }

    @Test
    fun aLineInLettersWithNoKanaHasNoWaysToWriteItButTheOne() {
        show(english)
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).performTouchInput { longClick() }
        composeRule.onNodeWithText(string(R.string.lyrics_display_kana)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.card_words_as_lyrics)).assertDoesNotExist()
        // Nor does TalkBack offer any.
        val words = composeRule.onNodeWithContentDescription(string(R.string.visuals_show_words)).fetchSemanticsNode()
        assertTrue(words.config[SemanticsActions.CustomActions].none { it.label == string(R.string.card_words_as_lyrics) || it.label == string(R.string.lyrics_display_original) })
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_readings)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_romanized)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_translation)).assertExists()
    }

    @Test
    fun aLineCanBeMadeBiggerAndSmallerByTheActionsForThoseWhoCantPinch() {
        show()
        openOptions()
        edit(string(R.string.card_type_read))
        fun act(label: String, name: Int) {
            composeRule.runOnUiThread {
                val node = composeRule.onNodeWithContentDescription(string(name)).fetchSemanticsNode()
                assertTrue(label, node.config[SemanticsActions.CustomActions].first { it.label == label }.action())
            }
            composeRule.waitForIdle()
        }
        val before = read.options.front.wordsScale
        act(string(R.string.practice_bigger), R.string.visuals_show_words)
        assertTrue(read.options.front.wordsScale > before)
        act(string(R.string.practice_smaller), R.string.visuals_show_words)
        assertEquals(before, read.options.front.wordsScale, 0.001f)
        act(string(R.string.practice_bigger), R.string.lyrics_translation)
        assertTrue(read.options.front.translationScale > DEFAULT_CARD_TYPES.first().options.front.translationScale)
        act(string(R.string.lyrics_display_kana), R.string.visuals_show_words)
        assertEquals(WordsAs.KANA, read.options.front.wordsAs)
        act(string(R.string.card_words_as_lyrics), R.string.visuals_show_words)
        assertNull(read.options.front.wordsAs)
    }

    @Test
    fun theLinesSoundCanBeShownAndPlayedOnlyWhenItCanPlay() {
        show(sound = LineSound.NONE)
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_play)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.practice_play)).performClick()
        assertTrue(read.options.front.sound)
    }

    @Test
    fun theLinesSoundPlaysFromTheOptionsOnceItHasPlayed() {
        show(sound = LineSound.PLAYED)
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_play)).assertIsEnabled().performClick()
        assertEquals(1, replays)
    }

    @Test
    fun theLinesSoundStopsFromTheOptionsWhileItPlays() {
        show(sound = LineSound.PLAYING)
        openOptions()
        edit(string(R.string.card_type_read))
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_play)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.practice_stop)).assertIsEnabled().performClick()
        assertEquals(1, replays)
    }

    @Test
    fun aTurnedCardsReadingCanBePutRightFromItsOptions() {
        show(turned = true)
        openOptions()
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).performClick()
        // It says what it's for over the fields.
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).assertExists()
        composeRule.onNodeWithText(string(R.string.save_button)).performClick()
        assertEquals(listOf(listOf("よぞら", "みあ")), readAs)
        // Back in the list.
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertExists()
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.back_button)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertExists()
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).performClick()
        composeRule.onNodeWithText(string(R.string.cancel_button)).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.card_type_read)).assertExists()
        assertEquals(1, readAs.size)
    }

    @Test
    fun aCardNotTurnedYetOffersNoReadingToFix() {
        show(turned = false)
        openOptions()
        composeRule.onNodeWithText(string(R.string.practice_fix_reading)).assertDoesNotExist()
    }
}

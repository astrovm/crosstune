package com.astrovm.crosstune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A chip in the lyrics menu's layers, as the menu draws it. */
private class Chip(val label: String, val description: String)

/** What the words get, and so which chips the menu has: Japanese all three, Korean two, words in Latin letters one. */
private fun chipsOf(script: Script?): List<Chip> {
    val app = ApplicationProvider.getApplicationContext<Application>()
    fun chip(label: Int, name: Int) = Chip(app.getString(label), app.getString(name))
    return listOfNotNull(
        chip(R.string.lyrics_reading_options, R.string.lyrics_readings).takeIf { script == Script.JAPANESE },
        chip(R.string.lyrics_display_latin, R.string.lyrics_romanized).takeIf { script != null },
        chip(R.string.lyrics_translation, R.string.lyrics_translation)
    )
}

/** The lyrics screen of a song in [script], its words [fromRomaji] or not, with the readings and translation menu open. */
internal fun ComposeContentTestRule.openLearnMenu(script: Script?, actions: ScreenActions = ScreenActions(), phone: Phone = Phone.OTHER, fromRomaji: Boolean = false) {
    val line = LyricLine(1_000, "A made up line")
    val state = UiState(
        lyricsFor = MusicMetadata("Night Song", "Band"), lyrics = line.text, lyricLines = listOf(line),
        learning = Learning(script = script, fromRomaji = fromRomaji), phone = phone
    )
    setContent {
        // A remote's, as a TV is: Robolectric starts as a touch screen, where a chip takes no focus.
        val keys = LocalInputModeManager.current
        remember { keys.requestInputMode(InputMode.Keyboard) }
        CrosstuneTheme { LyricsScreen(state, actions) }
    }
    waitForIdle()
    val learn = ApplicationProvider.getApplicationContext<Application>().getString(R.string.lyrics_learn)
    onAllNodes(hasContentDescription(learn))[0].performClick()
    waitForIdle()
}

private fun ComposeContentTestRule.chip(chip: Chip) = onNode(hasContentDescription(chip.description) and hasAnyAncestor(hasTestTag("lyrics-display-options")), useUnmergedTree = true)

/** The chip's label, as drawn: the text under or beside its icon. */
private fun ComposeContentTestRule.labelOf(chip: Chip) =
    onNode(hasText(chip.label) and hasAnyAncestor(hasContentDescription(chip.description)), useUnmergedTree = true)

private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    return layouts.single()
}

/**
 * The layers a song's words can have, in the lyrics menu, in every language the app speaks at the largest fonts, on a
 * narrow phone: each label whole, never cut short, and each chip big enough to tap and clear of its neighbours.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LayerChipsFitTest(private val language: String, private val fontScale: Float, private val chips: Int) {

    private val script = when (chips) { 3 -> Script.JAPANESE; 2 -> Script.KOREAN; else -> null }

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun everyChipHasItsLabelWholeAndRoomToTap() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        composeRule.openLearnMenu(script)
        val root = composeRule.onRoot().getUnclippedBoundsInRoot()
        val bounds = mutableListOf<DpRect>()
        for (chip in chipsOf(script)) {
            val said = "${chip.label} in $language at $fontScale"
            val box = composeRule.chip(chip).getUnclippedBoundsInRoot()
            assertTrue("$said: ${box.bottom - box.top} tall", box.bottom - box.top >= 48.dp)
            assertTrue("$said: $box is not on the screen $root", box.left >= 0.dp && box.right <= root.right)
            assertTrue("$said: $box overlaps one before it in $bounds", bounds.none { before -> box.left < before.right && before.left < box.right && box.top < before.bottom && before.top < box.bottom })
            bounds += box
            val words = composeRule.labelOf(chip)
            val drawn = words.layout()
            assertFalse("$said is cut short", (0 until drawn.lineCount).any { drawn.isLineEllipsized(it) })
            assertFalse("$said overflows its height", drawn.didOverflowHeight)
            // A label may take a second line between its words, but never breaks inside one.
            val text = chip.label
            for (line in 0 until drawn.lineCount - 1) {
                val end = drawn.getLineEnd(line, visibleEnd = true)
                assertTrue("$said breaks inside a word, at $end", text.getOrNull(end)?.isWhitespace() != false || text[end - 1].isWhitespace())
            }
            val inside = words.getUnclippedBoundsInRoot()
            assertTrue("$said at $inside is outside its chip $box", inside.left >= box.left && inside.right <= box.right)
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1} {2} chips")
        fun cases(): List<Array<Any>> {
            val languages = listOf("en", "es", "pt-rBR", "de", "fr", "it", "nl", "pl", "ru", "tr", "in", "hi", "ja", "ko", "zh-rCN", "zh-rTW")
            return languages.flatMap { language ->
                listOf(2f, 3.2f).flatMap { scale -> listOf(3, 2, 1).map { chips -> arrayOf(language, scale, chips) } }
            }
        }
    }
}

/** How the layers' chips lie in the lyrics menu: a row of them at the usual font, one under another where a label wouldn't fit. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class LayerChipsLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(
        onReadingsChange = { calls += "readings $it" },
        onRomanizedChange = { calls += "latin $it" },
        onTranslationChange = { calls += "translation $it" }
    )

    private fun bounds(script: Script?) = chipsOf(script).map { composeRule.chip(it).getUnclippedBoundsInRoot() }

    @Test
    fun atTheUsualFontInEnglishTheChipsAreOneRowOfEqualWidths() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val row = bounds(Script.JAPANESE)
        assertEquals(3, row.size)
        assertEquals("one row: $row", 1, row.map { it.top }.distinct().size)
        assertTrue("equal widths: $row", row.all { (it.right - it.left - (row[0].right - row[0].left)).value in -1f..1f })
        assertTrue("56 tall at least: $row", row.all { it.bottom - it.top >= 56.dp })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanAtTheLargestFontTheChipsGoOneUnderAnotherEachAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val stack = bounds(Script.JAPANESE)
        assertEquals("one column: $stack", 1, stack.map { it.left }.distinct().size)
        assertTrue("the same width: $stack", stack.all { (it.right - it.left - (stack[0].right - stack[0].left)).value in -1f..1f })
        assertTrue("in order, down: $stack", stack.zipWithNext().all { (above, below) -> above.bottom <= below.top })
        // A chip's words are beside its icon, so each is a line's height more than a tap target, not a column of both.
        assertTrue("short: $stack", stack.all { it.bottom - it.top < 64.dp })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp")
    fun inGermanAtTheUsualFontTheChipsAreStillOneRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        assertEquals(1, bounds(Script.JAPANESE).map { it.top }.distinct().size)
    }

    @Test
    fun aSongWithFewerLayersHasFewerChipsAndTheyAreStillOneRow() {
        composeRule.openLearnMenu(Script.KOREAN, actions)
        val two = bounds(Script.KOREAN)
        assertEquals(2, two.size)
        assertEquals(1, two.map { it.top }.distinct().size)
    }

    @Test
    fun wordsInLatinLettersHaveTheTranslationChipAlone() {
        composeRule.openLearnMenu(null, actions)
        assertEquals(1, bounds(null).size)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun aStackedChipSwitchesLikeASideBySideOne() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        for (chip in chipsOf(Script.JAPANESE)) composeRule.chip(chip).performClick()
        assertEquals(listOf("readings true", "latin true", "translation true"), calls)
    }

    @Test
    fun theRemoteGoesAcrossTheRowAndThenOnDown() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val chips = chipsOf(Script.JAPANESE)
        composeRule.chip(chips[0]).requestFocus()
        composeRule.waitForIdle()
        composeRule.chip(chips[0]).assertIsFocused()
        composeRule.chip(chips[0]).performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.chip(chips[1]).assertIsFocused()
        composeRule.chip(chips[1]).performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.chip(chips[2]).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun stackedTheRemoteGoesDownThem() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val chips = chipsOf(Script.JAPANESE)
        composeRule.chip(chips[0]).requestFocus()
        composeRule.waitForIdle()
        composeRule.chip(chips[0]).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.chip(chips[1]).assertIsFocused()
        composeRule.chip(chips[1]).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.chip(chips[2]).assertIsFocused()
    }
}

package com.astrovm.crosstune

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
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

/** A choice of the Show as picker, by what a screen reader calls it and the label it shows. */
private class Choice(val description: String, val label: String)

/** The choices the picker offers a song's words: Japanese has kana too. */
private fun choicesOf(script: Script): List<Choice> {
    val app = ApplicationProvider.getApplicationContext<Application>()
    fun choice(name: Int, label: Int) = Choice(app.getString(name), app.getString(label))
    return listOfNotNull(
        choice(R.string.lyrics_as_written, R.string.lyrics_display_original),
        choice(R.string.lyrics_only_kana, R.string.lyrics_display_kana).takeIf { script == Script.JAPANESE },
        choice(R.string.lyrics_only_latin, R.string.lyrics_display_latin)
    )
}

private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    return layouts.single()
}

/** Each choice's button, its label and their bounds, by the picker's own words. */
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.button(choice: Choice) =
    onNode(hasContentDescription(choice.description) and hasAnyAncestor(hasTestTag(MENU)), useUnmergedTree = true)

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.label(choice: Choice) =
    onNode(hasText(choice.label) and hasAnyAncestor(hasContentDescription(choice.description)), useUnmergedTree = true)

private const val MENU = "lyrics-display-options"

/**
 * The Show as picker in the lyrics menu, in every language the app speaks at the largest fonts on a narrow phone, for each
 * set of choices it can show: each label whole, none broken inside a word, and each button big enough to tap.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WordsAsPickerFitTest(private val language: String, private val fontScale: Float, private val kind: String) {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun everyChoiceHasItsLabelWholeAndRoomToTap() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h800dp")
        RuntimeEnvironment.setFontScale(fontScale)
        val script = when (kind) { "japanese", "japanese from romaji" -> Script.JAPANESE; "chinese" -> Script.CHINESE; else -> Script.KOREAN }
        composeRule.openLearnMenu(script, fromRomaji = kind.endsWith("romaji"))
        val root = composeRule.onRoot().getUnclippedBoundsInRoot()
        val bounds = mutableListOf<DpRect>()
        for (choice in choicesOf(script)) {
            val said = "${choice.label} of $kind in $language at $fontScale"
            val box = composeRule.button(choice).getUnclippedBoundsInRoot()
            assertTrue("$said: ${box.bottom - box.top} tall", box.bottom - box.top >= 48.dp)
            assertTrue("$said: $box is not on the screen $root", box.left >= 0.dp && box.right <= root.right)
            assertTrue("$said: $box overlaps one before it by more than their shared border in $bounds", bounds.none { before -> box.left < before.right - 1.dp && before.left < box.right - 1.dp && box.top < before.bottom && before.top < box.bottom })
            bounds += box
            val words = composeRule.label(choice)
            val drawn = words.textLayout()
            assertFalse("$said is cut short", (0 until drawn.lineCount).any { drawn.isLineEllipsized(it) })
            assertFalse("$said overflows its height", drawn.didOverflowHeight)
            // A label may take a second line between its words, but never breaks inside one.
            for (line in 0 until drawn.lineCount - 1) {
                val end = drawn.getLineEnd(line, visibleEnd = true)
                assertTrue("$said breaks inside a word, at $end", choice.label.getOrNull(end)?.isWhitespace() != false || choice.label[end - 1].isWhitespace())
            }
            val inside = words.getUnclippedBoundsInRoot()
            assertTrue("$said at $inside is outside its button $box", inside.left >= box.left && inside.right <= box.right)
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} x{1} {2}")
        fun cases(): List<Array<Any>> {
            val languages = listOf("en", "es", "pt-rBR", "de", "fr", "it", "nl", "pl", "ru", "tr", "in", "hi", "ja", "ko", "zh-rCN", "zh-rTW")
            val kinds = listOf("japanese", "japanese from romaji", "chinese", "korean from romaji")
            return languages.flatMap { language -> listOf(2f, 3.2f).flatMap { scale -> kinds.map { kind -> arrayOf(language, scale, kind) } } }
        }
    }
}

/** How the Show as picker lies: a segmented row at the usual font, one choice under another where a label wouldn't fit. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h800dp")
class WordsAsPickerLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()

    private val actions = ScreenActions(onWordsAsChange = { calls += "as $it" })

    private fun bounds(script: Script) = choicesOf(script).map { composeRule.button(it).getUnclippedBoundsInRoot() }

    @Test
    fun atTheUsualFontInEnglishTheChoicesAreOneRowOfEqualWidths() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val row = bounds(Script.JAPANESE)
        assertEquals(3, row.size)
        assertEquals("one row: $row", 1, row.map { it.top }.distinct().size)
        assertTrue("equal widths: $row", row.all { (it.right - it.left - (row[0].right - row[0].left)).value in -1f..1f })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp")
    fun inGermanAtTheUsualFontTheChoicesAreStillOneRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        assertEquals(1, bounds(Script.JAPANESE).map { it.top }.distinct().size)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun inGermanAtTheLargestFontTheChoicesGoOneUnderAnotherEachAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions)
        val stack = bounds(Script.JAPANESE)
        assertEquals("one column: $stack", 1, stack.map { it.left }.distinct().size)
        assertTrue("the same width: $stack", stack.all { (it.right - it.left - (stack[0].right - stack[0].left)).value in -1f..1f })
        assertTrue("in order, down: $stack", stack.zipWithNext().all { (above, below) -> above.bottom <= below.top })
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun aStackedChoiceIsPickedAndTheOneInUseIsSelected() {
        composeRule.openLearnMenu(Script.CHINESE, actions)
        val (written, latin) = choicesOf(Script.CHINESE)
        composeRule.button(written).assertIsSelected()
        composeRule.button(latin).performClick()
        assertEquals(listOf("as LATIN"), calls)
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun wordsFoundInLatinLettersKeepTheMarkOfChatGptsOnTheWrittenChoiceWhenStacked() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, fromRomaji = true)
        val app = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onAllNodesWithContentDescription(app.getString(R.string.lyrics_from_romaji), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun theRemoteGoesAcrossTheRow() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val choices = choicesOf(Script.JAPANESE)
        composeRule.button(choices[0]).requestFocus()
        composeRule.waitForIdle()
        composeRule.button(choices[0]).assertIsFocused()
        composeRule.button(choices[0]).performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.button(choices[1]).assertIsFocused()
        composeRule.button(choices[1]).performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        composeRule.button(choices[2]).assertIsFocused()
    }

    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun stackedTheRemoteGoesDownThem() {
        composeRule.openLearnMenu(Script.JAPANESE, actions, Phone.TV)
        val choices = choicesOf(Script.JAPANESE)
        composeRule.button(choices[0]).requestFocus()
        composeRule.waitForIdle()
        composeRule.button(choices[0]).assertIsFocused()
        composeRule.button(choices[0]).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.button(choices[1]).assertIsFocused()
        composeRule.button(choices[1]).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        composeRule.button(choices[2]).assertIsFocused()
    }

    /** The floating lyrics' settings hold the same picker, in a panel the width of the phone less its margins. */
    @Test
    @Config(qualifiers = "de-w360dp-h800dp", fontScale = 2f)
    fun theFloatingSettingsHaveItsChoicesWholeToo() {
        composeRule.setContent {
            val keys = LocalInputModeManager.current
            remember { keys.requestInputMode(InputMode.Keyboard) }
            CrosstuneTheme { Box(Modifier.width(328.dp)) { WordsOptions(Learning(script = Script.JAPANESE), actions) } }
        }
        composeRule.waitForIdle()
        for (choice in choicesOf(Script.JAPANESE)) {
            val drawn = composeRule.onNode(hasText(choice.label) and hasAnyAncestor(hasContentDescription(choice.description)), useUnmergedTree = true).textLayout()
            assertFalse("${choice.label} is cut short", (0 until drawn.lineCount).any { drawn.isLineEllipsized(it) })
        }
    }
}

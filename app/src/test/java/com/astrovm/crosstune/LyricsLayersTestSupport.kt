package com.astrovm.crosstune

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import androidx.compose.ui.unit.DpRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** The languages the app speaks. */
internal val APP_LANGUAGES = listOf("en", "es", "pt-rBR", "de", "fr", "it", "nl", "pl", "ru", "tr", "in", "hi", "ja", "ko", "zh-rCN", "zh-rTW")

/** The tag of the lyrics menu that holds the layers and the Show as picker. */
internal const val DISPLAY_OPTIONS_TAG = "lyrics-display-options"

internal val testApp: Application get() = ApplicationProvider.getApplicationContext()

/** A chip in the lyrics menu's layers, as the menu draws it. */
internal class Chip(val label: String, val description: String)

/** A choice of the Show as picker, by what a screen reader calls it, the label it shows and its glyph. */
internal class Choice(val description: String, val label: String, val glyph: String)

/** What the words get, and so which chips the menu has: Japanese and Chinese all three, Korean two, words in Latin letters one. */
internal fun chipsOf(script: Script?): List<Chip> {
    fun chip(label: Int, name: Int) = Chip(testApp.getString(label), testApp.getString(name))
    return listOfNotNull(
        chip(R.string.lyrics_reading_options, R.string.lyrics_readings).takeIf { script == Script.JAPANESE || script == Script.CHINESE },
        chip(R.string.lyrics_display_latin, R.string.lyrics_romanized).takeIf { script != null },
        chip(R.string.lyrics_translation, R.string.lyrics_translation)
    )
}

/** The choices the picker offers a song's words in [script]: Japanese has kana too. */
internal fun choicesOf(script: Script): List<Choice> {
    fun choice(name: Int, label: Int, glyph: String) = Choice(testApp.getString(name), testApp.getString(label), glyph)
    return listOfNotNull(
        choice(R.string.lyrics_as_written, R.string.lyrics_display_original, script.glyph),
        choice(R.string.lyrics_only_kana, R.string.lyrics_display_kana, "あ").takeIf { script == Script.JAPANESE },
        choice(R.string.lyrics_only_latin, R.string.lyrics_display_latin, "Aa")
    )
}

internal fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
    return layouts.single()
}

/**
 * A label drawn whole: every letter of it drawn, not cut short, not taller than its place, and, if it takes a second line,
 * only between its words. A line limit that breaks a word where it runs out leaves the rest undrawn without a trace on the
 * line, so the last line has to end where the label does.
 */
internal fun assertWhole(said: String, label: String, drawn: TextLayoutResult) {
    assertFalse("$said is cut short", (0 until drawn.lineCount).any { drawn.isLineEllipsized(it) })
    assertFalse("$said overflows its height", drawn.didOverflowHeight)
    assertEquals("$said stops at ${drawn.getLineEnd(drawn.lineCount - 1, visibleEnd = true)} of ${label.length} letters", label.length, drawn.getLineEnd(drawn.lineCount - 1, visibleEnd = true))
    for (line in 0 until drawn.lineCount - 1) {
        val end = drawn.getLineEnd(line, visibleEnd = true)
        assertTrue("$said breaks inside a word, at $end", label.getOrNull(end)?.isWhitespace() != false || label[end - 1].isWhitespace())
    }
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
    val learn = testApp.getString(R.string.lyrics_learn)
    onAllNodes(hasContentDescription(learn))[0].performClick()
    waitForIdle()
}

/** A chip or choice by what a screen reader calls it, wherever it is. */
internal fun ComposeContentTestRule.named(description: String): SemanticsNodeInteraction =
    onAllNodes(hasContentDescription(description), useUnmergedTree = true).onFirst()

/** The text drawn in a chip or a choice, by what a screen reader calls that. */
internal fun ComposeContentTestRule.textIn(description: String, text: String): SemanticsNodeInteraction =
    onAllNodes(hasText(text) and hasAnyAncestor(hasContentDescription(description)), useUnmergedTree = true).onFirst()

/** The same, inside the lyrics menu only. */
internal fun ComposeContentTestRule.inMenu(description: String): SemanticsNodeInteraction =
    onAllNodes(hasContentDescription(description) and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst()

/** Whether a label is under its glyph, as in a row, and not beside it, as in a stack. */
internal fun ComposeContentTestRule.labelIsUnder(description: String, glyph: SemanticsNodeInteraction, label: String): Boolean {
    val words = textIn(description, label).getUnclippedBoundsInRoot()
    return words.top >= glyph.getUnclippedBoundsInRoot().bottom - 0.5.dp
}

/**
 * The words menu's options alone, in a box [width] px wide at the screen's density, whose learning a test changes: the chips
 * and the Show as picker, as the lyrics menu and the floating settings both hold them, without the screen around them.
 * Also what a label is measured by here.
 */
internal class OptionsHost(private val rule: ComposeContentTestRule, private val actions: ScreenActions = ScreenActions()) {
    var learning by mutableStateOf(Learning())
    private var widthPx by mutableIntStateOf(0)
    private lateinit var measurer: TextMeasurer
    lateinit var small: TextStyle
    lateinit var large: TextStyle
    lateinit var title: TextStyle
    lateinit var bodyMedium: TextStyle
    lateinit var bodyLarge: TextStyle
    lateinit var colors: ColorScheme

    /** The density the options are drawn at, with the font scale. */
    lateinit var density: Density

    fun px(dp: Dp) = with(density) { dp.roundToPx() }

    fun show(width: Dp, content: @Composable () -> Unit = { WordsOptions(learning, actions) }) {
        rule.setContent {
            // A remote's, as a TV is: Robolectric starts as a touch screen, where a button takes no focus.
            val keys = LocalInputModeManager.current
            remember { keys.requestInputMode(InputMode.Keyboard) }
            CrosstuneTheme {
                measurer = rememberTextMeasurer()
                small = MaterialTheme.typography.labelSmall
                large = MaterialTheme.typography.labelLarge
                title = MaterialTheme.typography.titleMedium
                bodyMedium = MaterialTheme.typography.bodyMedium
                bodyLarge = MaterialTheme.typography.bodyLarge
                colors = MaterialTheme.colorScheme
                density = LocalDensity.current
                Column(Modifier.width(with(LocalDensity.current) { widthPx.toDp() })) { content() }
            }
        }
        widePx(px(width))
    }

    /** How wide [text] is drawn in [style], in pixels. */
    fun textPx(text: String, style: TextStyle) = measurer.measure(text, style).size.width

    fun widePx(px: Int) {
        widthPx = px
        rule.waitForIdle()
    }

    fun set(learning: Learning) {
        this.learning = learning
        rule.waitForIdle()
    }
}

/** The width the lyrics menu has for its options on a phone 360 dp wide: the screen less 16 dp at each side, less the menu's own 16 dp of padding. */
internal val OPTIONS_WIDTH = 296.dp

/** Each way the words' options can differ: the scripts, with and without ChatGPT's mark, from one chip to three and two choices to three. */
internal val OPTION_VARIANTS = listOf(
    Learning(script = Script.JAPANESE),
    Learning(script = Script.JAPANESE, fromRomaji = true),
    Learning(script = Script.CHINESE),
    Learning(script = Script.KOREAN, fromRomaji = true),
    Learning(script = null)
)

/** Each chip of [script]'s menu, said whole in [width]: room to tap, clear of the others, its label whole, and on one line where the chips share a row. */
internal fun ComposeContentTestRule.assertChipsFit(script: Script?, right: Dp, where: String) {
    val chips = chipsOf(script)
    val bounds = mutableListOf<DpRect>()
    for (chip in chips) {
        val said = "${chip.label} of ${chips.size} $where"
        val box = named(chip.description).getUnclippedBoundsInRoot()
        assertTrue("$said: ${box.bottom - box.top} tall", box.bottom - box.top >= 48.dp)
        assertTrue("$said: $box is not in the $right it has", box.left >= 0.dp && box.right <= right)
        assertTrue("$said: $box overlaps one before it in $bounds", bounds.none { before -> box.left < before.right && before.left < box.right && box.top < before.bottom && before.top < box.bottom })
        val words = textIn(chip.description, chip.label)
        val drawn = words.textLayout()
        assertWhole(said, chip.label, drawn)
        val inside = words.getUnclippedBoundsInRoot()
        assertTrue("$said at $inside is outside its chip $box", inside.left >= box.left && inside.right <= box.right)
        // Side by side they are of one height, and no label has a second line.
        if (bounds.any { it.top == box.top }) assertEquals("$said is on ${drawn.lineCount} lines in a row", 1, drawn.lineCount)
        bounds += box
    }
}

/** Each choice of [script]'s Show as picker, said whole in [width]: room to tap, clear of the others but for their shared border, label and glyph whole. */
internal fun ComposeContentTestRule.assertChoicesFit(script: Script, right: Dp, where: String) {
    val choices = choicesOf(script)
    val bounds = mutableListOf<DpRect>()
    for (choice in choices) {
        val said = "${choice.label} of ${choices.size} $where"
        val box = named(choice.description).getUnclippedBoundsInRoot()
        assertTrue("$said: ${box.bottom - box.top} tall", box.bottom - box.top >= 48.dp)
        assertTrue("$said: $box is not in the $right it has", box.left >= 0.dp && box.right <= right)
        assertTrue("$said: $box overlaps one before it by more than their shared border in $bounds", bounds.none { before -> box.left < before.right - 1.dp && before.left < box.right - 1.dp && box.top < before.bottom && before.top < box.bottom })
        val words = textIn(choice.description, choice.label)
        val drawn = words.textLayout()
        assertWhole(said, choice.label, drawn)
        val inside = words.getUnclippedBoundsInRoot()
        assertTrue("$said at $inside is outside its button $box", inside.left >= box.left && inside.right <= box.right)
        if (bounds.any { it.top == box.top }) {
            assertEquals("$said is on ${drawn.lineCount} lines in a row", 1, drawn.lineCount)
            assertEquals("$said's glyph is on more than a line", 1, textIn(choice.description, choice.glyph).textLayout().lineCount)
        }
        bounds += box
    }
}

/** The chips or choices [descriptions] are children of one selectable group, which a screen reader counts them in, and only [selected] is selected. */
internal fun ComposeContentTestRule.assertOneGroup(descriptions: List<String>, selected: String) {
    val nodes = descriptions.map { named(it).fetchSemanticsNode() }
    val parents = nodes.map { it.parent }
    val group = checkNotNull(parents.first()) { "${descriptions.first()} has no parent" }
    assertEquals("not one parent: ${parents.map { it?.id }}", listOf(group.id), parents.map { it?.id }.distinct())
    assertTrue("the parent is no selectable group", SemanticsProperties.SelectableGroup in group.config)
    assertEquals(descriptions.size, group.children.count { SemanticsProperties.Selected in it.config })
    assertEquals(listOf(selected), nodes.filter { it.config[SemanticsProperties.Selected] }.map { it.config[SemanticsProperties.ContentDescription].single() })
}

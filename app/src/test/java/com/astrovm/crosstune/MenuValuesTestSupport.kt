package com.astrovm.crosstune

import android.icu.text.BreakIterator
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.Hyphens
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.util.Locale

/**
 * The lyrics menu of a translated song, signed in with ChatGPT and with a language left untranslated, its More row open: every
 * row that has a value at its end, whose language a test changes.
 */
internal class MenuValues(private val rule: ComposeContentTestRule, private val untranslated: Set<String> = setOf("de", "ja")) {
    private var state by mutableStateOf(
        UiState(
            lyricsFor = MusicMetadata("Night Song", "Band"), lyrics = "A made up line", lyricLines = listOf(LyricLine(1_000, "A made up line")),
            learning = Learning(script = Script.JAPANESE, translation = true, untranslated = untranslated), chatGpt = ChatGptState(email = "me@example.com")
        )
    )

    /** What the values are drawn in, and what measures them, as the menu has them. */
    lateinit var body: TextStyle
    private lateinit var measurer: TextMeasurer
    lateinit var density: Density

    fun show(phone: Phone = Phone.OTHER) {
        state = state.copy(phone = phone)
        rule.setContent {
            CrosstuneTheme {
                body = MaterialTheme.typography.bodyMedium
                measurer = rememberTextMeasurer()
                density = LocalDensity.current
                LyricsScreen(state, ScreenActions())
            }
        }
        rule.waitForIdle()
        rule.onAllNodes(hasContentDescription(testApp.getString(R.string.lyrics_learn)))[0].performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText(testApp.getString(R.string.more_button))[0].performClick()
        rule.waitForIdle()
    }

    /** Translates into [tag], or the app's own language for null, by ChatGPT or Google Translate. */
    fun into(tag: String?, chatGpt: Boolean) {
        state = state.copy(learning = state.learning.copy(into = tag, chatGptTranslation = chatGpt))
        rule.waitForIdle()
    }

    /** The widest word of [text] in [style], in pixels: a word ends at a space or a hyphen. */
    fun widest(text: String, style: TextStyle): Int = text.replace("-", "- ").split(' ').maxOf { measurer.measure(it, style).size.width }

    /** The room the value [text] has at the end of its row when it is under the row's name, in pixels, less its [mark], if it has one: the menu's width less its padding and the chevron. */
    fun roomOf(text: String, mark: String? = null): Float = with(density) {
        val card = rule.onNodeWithTag(DISPLAY_OPTIONS_TAG).fetchSemanticsNode().size.width
        val marked = mark?.let { flag -> rule.onAllNodes(hasText(flag) and hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG)), useUnmergedTree = true).onFirst().fetchSemanticsNode().size.width + 6.dp.roundToPx() } ?: 0
        (card - 32.dp.roundToPx() - 18.dp.roundToPx() - marked).toFloat()
    }

    /** The lines [text] is drawn in, with the layout of its value in the menu. */
    fun layoutOf(text: String): TextLayoutResult {
        val inMenu = hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG))
        return rule.onAllNodes(hasText(text) and inMenu, useUnmergedTree = true).onFirst().textLayout()
    }

    /** What each value says, as its row draws it, with [tag] picked to translate into. */
    private fun values(tag: String?, chatGpt: Boolean): List<String> {
        val measure = MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.SHORT)
        return listOf(
            tag?.let(AppLanguage::displayName) ?: testApp.getString(R.string.translate_into_app_language),
            if (chatGpt) "ChatGPT" else "Google Translate",
            measure.format(Measure(LINES_EARLY_MS / 1000.0, MeasureUnit.SECOND)),
            AppLanguage.untranslatedTags.filter { it in untranslated }.joinToString { AppLanguage.displayName(it) }
        )
    }

    /** Every value of the menu, with [tag] picked, in the lines it is laid out in. */
    private fun layouts(tag: String?, chatGpt: Boolean): List<TextLayoutResult> {
        into(tag, chatGpt)
        val inMenu = hasAnyAncestor(hasTestTag(DISPLAY_OPTIONS_TAG))
        val values = values(tag, chatGpt)
        return values.map { value ->
            val nodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and inMenu, useUnmergedTree = true).fetchSemanticsNodes()
                .filter { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } == value }
            val found = nodes.mapNotNull { node -> mutableListOf<TextLayoutResult>().takeIf { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true }?.singleOrNull() }
            assertEquals("\"$value\" is drawn ${found.size} times in the menu, of the values $values", 1, found.size)
            found.single()
        }
    }

    /** Asserts no value of the menu is broken inside a word, cut short, or given a hyphen of its own, with each of [tags] picked. Returns how many values it looked at, each with both translators. */
    fun assertValuesWhole(tags: List<String?>, where: String): Int {
        var looked = 0
        for (chatGpt in listOf(true, false)) for (tag in tags) for (drawn in layouts(tag, chatGpt)) {
            val text = drawn.layoutInput.text.text
            val said = "$where, translating into $tag by ${if (chatGpt) "ChatGPT" else "Google"}: \"$text\" as ${(0 until drawn.lineCount).map { text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true)) }}"
            // The untranslated languages' list is the one value that runs out at the row's end, on a line, by design: its first language stays whole.
            if (drawn.layoutInput.maxLines == 1) {
                assertEquals("$said is on more than a line", 1, drawn.lineCount)
                val first = text.substringBefore(",").length
                assertTrue("$said loses its first language", drawn.getLineEnd(0, visibleEnd = true) >= first)
                looked++
                continue
            }
            assertFalse("$said is cut off", drawn.didOverflowHeight)
            assertFalse("$said is cut short", (0 until drawn.lineCount).any { drawn.isLineEllipsized(it) })
            // Where a word ends, as Unicode has it: Japanese and Chinese have no spaces, but have words.
            val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }
            for (line in 0 until drawn.lineCount - 1) {
                val end = drawn.getLineEnd(line, visibleEnd = true)
                val between = words.isBoundary(end) || text.getOrNull(end - 1) == '-'
                assertTrue("$said breaks inside a word, at $end", between)
                // A hyphen of its own, drawn where Android hyphenates a word, is a break inside it too.
                assertFalse("$said is hyphenated at $end", drawn.layoutInput.style.hyphens == Hyphens.Auto && drawn.getLineRight(line) - drawn.getLineLeft(line) > drawn.lettersWide(line) + 0.5f)
            }
            looked++
        }
        return looked
    }
}

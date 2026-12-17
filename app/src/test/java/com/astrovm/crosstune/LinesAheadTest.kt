package com.astrovm.crosstune

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The song's lines are drawn again, to be fitted ahead, only when what draws them changes: not as ChatGPT writes what a line,
 * the song or its artist means, word by word.
 */
@RunWith(RobolectricTestRunner::class)
class LinesAheadTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val lines = listOf("夜", "朝")
    private val readings = listOf(
        LineReading(listOf(Ruby("夜", "よる")), "よる", "yoru"),
        LineReading(listOf(Ruby("朝", "あさ")), "あさ", "asa")
    )
    private val look = WordsLook(26.sp, 16.dp, 600.dp)
    private val shown = Learning(readings = true, romanized = true, translation = true, script = Script.JAPANESE, lines = readings, translations = listOf("night", "morning"))

    @Test
    fun whatChatGptWritesLeavesTheLinesAsDrawnAndWhatDrawsThemDrawsThemAgain() {
        val learning = mutableStateOf(shown)
        val drawn = mutableListOf<List<FitLine>>()
        composeRule.setContent {
            MaterialTheme { drawn += rememberLinesAhead(lines, emptyList(), learning.value, look, page = false, centered = false) }
        }
        composeRule.waitForIdle()
        val first = drawn.last()
        assertEquals(listOf(FitLine.Spaced::class, FitLine.Spaced::class), first.map { it::class })

        val explained = LineExplanation(0, "the night")
        listOf<(Learning) -> Learning>(
            { it.copy(explanation = explained) },
            { it.copy(songExplanation = explained) },
            { it.copy(artist = explained) },
            { it.copy(questionsAbout = 0, questions = listOf(LineQuestion("why?", "because"))) },
            { it.copy(songFacts = SongFacts(null, emptyList())) },
            { it.copy(translating = true, into = "es", chatGptTranslation = false) }
        ).forEach { change ->
            val count = drawn.size
            learning.value = change(learning.value)
            composeRule.waitForIdle()
            assertTrue("recomposed", drawn.size > count)
            assertSame(first, drawn.last())
        }

        // Shown in Latin letters instead, each line is drawn again as them.
        learning.value = learning.value.copy(wordsAs = WordsAs.LATIN)
        composeRule.waitForIdle()
        assertNotSame(first, drawn.last())
        assertEquals(listOf("yoru", "asa"), drawn.last().map { (it as FitLine.Plain).text.text })
    }

    @Test
    fun linesHelpedAsShownReadAsTheWholeLearningDoes() {
        val full = shown.copy(
            readingScale = 0.6f, translationScale = 1.4f, wordsScale = 1.2f, romajiTyped = true, katakanaAsHiragana = true,
            explanation = LineExplanation(1, "morning"), artist = LineExplanation(0, "a band"), titleMeaning = "Night"
        )
        listOf(full, full.copy(wordsAs = WordsAs.KANA), full.copy(wordsAs = WordsAs.LATIN), full.copy(translation = false), full.copy(script = null), full.copy(readings = false, romanized = false)).forEach { learning ->
            val kept = learning.shownInLines()
            assertEquals(learning.wordsScale, kept.wordsScale)
            (0..2).forEach { index -> assertEquals(help(learning.helpFor(index)), help(kept.helpFor(index))) }
        }
        assertEquals(full.shownInLines(), full.copy(explanation = null, artist = null, titleMeaning = null).shownInLines())
    }

    /** What [help] shows, to compare. */
    private fun help(help: LineHelp?) = help?.let { listOf(it.reading, it.readings, it.romanized, it.translation, it.instead, it.readingScale, it.translationScale, it.latin) }
}

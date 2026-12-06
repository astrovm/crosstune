package com.astrovm.crosstune

import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import com.astrovm.crosstune.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Settings values from the phone try, at its font scale, width and density. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36], fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsWholeValuesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun violetFitsOnOneLineAt200dp() {
        settings("ja", 200, 5)
        assertEquals(listOf("バイオレット"), linesOf("バイオレット"))
    }

    @Test
    fun theVisualsCountKeepsBothCountersWithTheirNumbersAt240dp() {
        settings("ja", 240, 5)
        val lines = linesOf("150個中150個オン")
        assertEquals(lines.toString(), 2, Regex("150個").findAll(lines.joinToString("\n")).count())
    }

    @Test
    fun theLinkCountBreaksBetweenWordsAt200dp() {
        settings("ja", 200, 5)
        // Android 8 wraps at a different word from Android 16, which can break by phrase.
        val expected = if (Build.VERSION.SDK_INT == 26) listOf("6個中5個", "オン") else listOf("6個中", "5個オン")
        assertEquals(expected, linesOf("6個中5個オン"))
    }

    @Test
    fun aLineCannotEndBetweenANumberAndItsHanCounter() {
        val value = "150個中150個オン"
        assertEquals(false, endsAtWords(value, listOf(value.indexOf('個'))))
        assertEquals(false, endsAtWords(value, listOf(value.lastIndexOf('個'))))
    }

    @Test
    fun simplifiedChineseSlashCountsStayWhole() {
        assertWholeSlashCounts("zh-rCN", "已开启")
    }

    @Test
    fun traditionalChineseSlashCountsStayWhole() {
        assertWholeSlashCounts("zh-rTW", "已開啟")
    }

    private fun assertWholeSlashCounts(locale: String, on: String) {
        settings(locale, 200, 4, disabledVisuals = 10)
        for (count in listOf("4 / 6", "140 / 150")) {
            val value = "$on $count"
            val drawn = layoutOf(value)
            assertTrue(drawn.layoutInput.text.text, drawn.layoutInput.text.text.endsWith(count.replace(' ', '\u00A0')))
            val lines = linesOf(drawn)
            assertTrue(lines.toString(), lines.any { it.endsWith(count) })
        }
    }

    private fun settings(locale: String, width: Int, links: Int, disabledVisuals: Int = 0) {
        RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h2400dp-420dpi")
        RuntimeEnvironment.setFontScale(2f)
        val intercepted = MusicService.entries.filter { it.canBeSource && it.opensTappedLinks }.take(links).toSet()
        val off = milkdropPresets(RuntimeEnvironment.getApplication().assets).take(disabledVisuals).toSet()
        val state = UiState(palette = Palette.VIOLET, intercepted = intercepted, visualsSettings = VisualsSettings(off = off))
        compose.setContent {
            CrosstuneTheme { SettingsScreen(state, ScreenActions(), onBack = {}) }
        }
    }

    private fun layoutOf(value: String): TextLayoutResult =
        compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                SemanticsMatcher("is the value $value") { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.replace('\u00A0', ' ') == value } == true
                },
            useUnmergedTree = true
        )
            .fetchSemanticsNode().let { node ->
                mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
            }
    private fun linesOf(value: String): List<String> = linesOf(layoutOf(value))

    private fun linesOf(drawn: TextLayoutResult): List<String> = (0 until drawn.lineCount).map {
        drawn.layoutInput.text.text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true))
            .replace("\u2060", "").replace('\u00A0', ' ')
    }
}

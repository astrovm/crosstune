package com.astrovm.crosstune

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import com.astrovm.crosstune.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun aNarrowSettingsPageKeepsChatGptAndJapaneseTitlesWhole() {
        settings("ja", 200, 5)
        assertEquals(listOf("ChatGPT"), linesOf("ChatGPT"))
        assertEquals(listOf("カラー"), linesOf("カラー"))
        checkBreaks("アプリ情報")
    }

    @Test
    fun aPageWithAnAddressKeepsItsTitleAndLeavesRoomForTheArrow() {
        val email = "a.long.email.address@example.com"
        settings("ja", 200, 5, email = email)
        val title = layoutOf("ChatGPT")
        val address = layoutOf(email)
        assertEquals(listOf("ChatGPT"), linesOf(title))
        assertTrue(address.getLineEnd(0, visibleEnd = true) > 0)
        // The row keeps the arrow and both insets even with a long address.
        val room = with(title.layoutInput.density) { (200 - 2 * 20 - 20).dp.roundToPx() }
        assertTrue(address.size.width > room / 2)
        assertTrue(address.size.width <= room)
        assertTrue(title.size.width <= room)
    }

    @Test
    @Config(sdk = [26, 33, 34, 36])
    fun theSpotifySwitchKeepsItsKoreanWordsAndParticlesWhole() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(2f)
        val label = testApp.getString(R.string.setting_wakes_for_next_song)
        val hint = testApp.getString(R.string.setting_wakes_for_next_song_description)
        assertTrue("Spotify가" in hint)
        compose.setContent {
            CrosstuneTheme { SettingSwitch(label, hint, true, {}) }
        }
        checkBreaks(label)
        checkBreaks(hint)
    }

    @Test
    @Config(sdk = [26, 32, 33, 34])
    fun aMixedLanguageListKeepsEachNameWholeAtTheUsualSize() {
        RuntimeEnvironment.setQualifiers("ja-w200dp-h800dp-864dpi")
        RuntimeEnvironment.setFontScale(1f)
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.padding(12.dp)) {
                    UntranslatedRow(setOf("nl", "ja", "ko")) {}
                }
            }
        }
        val value = "Nederlands, 日本語, 한국어"
        checkBreaks(value)
        val drawn = layoutOf(value)
        for (name in value.split(", ")) assertTrue(linesOf(drawn).toString(), linesOf(drawn).any { name in it })
        for (i in value.indices) if (value[i].isLetter()) assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
    }

    private fun checkBreaks(text: String) {
        val layout = layoutOf(text)
        assertEquals(text, layout.layoutInput.text.text)
        val ends = (0 until layout.lineCount - 1).map { layout.getLineEnd(it, visibleEnd = true) }
        val input = layout.layoutInput
        assertTrue("${linesOf(layout)} in ${input.constraints.maxWidth} px at ${input.style.fontSize}", endsAtWords(text, ends))
        assertFalse(layout.hasVisualOverflow)
    }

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
    fun theLinkCountKeepsWordsAndCountersWholeAt200dp() {
        settings("ja", 200, 5)
        val value = "6個中5個オン"
        val drawn = layoutOf(value)
        val lines = linesOf(drawn)
        // Fonts and phrase breaking can move the line end. Either place is fine if the words stay whole.
        assertFalse("The value was clipped: $lines", drawn.hasVisualOverflow)
        assertEquals(value, lines.joinToString(""))
        for (word in listOf("6個", "5個", "オン")) {
            assertTrue("$word was split across lines: $lines", lines.any { word in it })
        }
        val ends = (0 until drawn.lineCount - 1).map { drawn.getLineEnd(it, visibleEnd = true) }
        assertTrue("A line ends inside a word: $lines", endsAtWords(drawn.layoutInput.text.text, ends))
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

    @Test
    @Config(sdk = [26, 32, 33, 34, 36])
    fun aMixedDirectionValueKeepsItsReadingOrderWhenWrapped() {
        val value = "한국어 שלום FM"
        RuntimeEnvironment.setQualifiers("en-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
                val widthOf = rememberTextWidth()
                val room = maxOf(widthOf("한국어", style), widthOf("שלום FM", style)) + 8
                Box(Modifier.width(with(LocalDensity.current) { room.toDp() })) {
                    FittedValueText(value, style, room)
                }
            }
        }
        checkBreaks(value)
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        val lines = linesOf(drawn)
        assertEquals("expected two lines [한국어, שלום FM]: $lines", 2, lines.size)
        assertEquals("한국어", lines[0].trim())
        assertEquals("שלום FM", lines[1].trim())
        val hebrewStart = value.indexOf('ש')
        val latinStart = value.indexOf('F')
        assertEquals(
            "wrapped line changed paragraph direction: $lines",
            ResolvedTextDirection.Ltr,
            drawn.getParagraphDirection(hebrewStart)
        )
        assertTrue(
            "FM moved left of Hebrew word: shalom=${drawn.getBoundingBox(hebrewStart)}, fm=${drawn.getBoundingBox(latinStart)}",
            drawn.getBoundingBox(hebrewStart).right <= drawn.getBoundingBox(latinStart).left
        )
        for (i in value.indices) {
            if (value[i] != ' ') assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
        }
    }

    @Test
    @Config(sdk = [32, 33, 34, 36])
    fun anRtlFirstMixedDirectionValueKeepsItsReadingOrderWhenWrapped() {
        val value = "מנגינות 한국어 שלום"
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
                val widthOf = rememberTextWidth()
                val room = maxOf(widthOf("מנגינות", style), widthOf("한국어 שלום", style)) + 8
                Box(Modifier.width(with(LocalDensity.current) { room.toDp() })) {
                    FittedValueText(value, style, room)
                }
            }
        }
        checkBreaks(value)
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        val lines = linesOf(drawn)
        assertEquals("expected two lines [מנגינות, 한국어 שלום]: $lines", 2, lines.size)
        assertEquals("מנגינות", lines[0].trim())
        assertEquals("한국어 שלום", lines[1].trim())
        val koreanStart = value.indexOf('한')
        val secondHebrewStart = value.indexOf('ש')
        assertEquals(
            "wrapped line changed paragraph direction: $lines",
            ResolvedTextDirection.Rtl,
            drawn.getParagraphDirection(koreanStart)
        )
        assertTrue(
            "Hebrew word moved right of Korean word: hebrew=${drawn.getBoundingBox(secondHebrewStart)}, korean=${drawn.getBoundingBox(koreanStart)}",
            drawn.getBoundingBox(secondHebrewStart).right <= drawn.getBoundingBox(koreanStart).left
        )
        for (i in value.indices) {
            if (value[i] != ' ') assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
        }
    }

    @Test
    @Config(sdk = [32, 33, 34, 36])
    fun anExplicitNewlineBeforeWrappedRtlParagraphKeepsEachParagraphDirection() {
        val value = "한국어\nמנגינות 한국어 שלום"
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
                val widthOf = rememberTextWidth()
                val room = maxOf(widthOf("מנגינות", style), widthOf("한국어 שלום", style)) + 8
                Box(Modifier.width(with(LocalDensity.current) { room.toDp() })) {
                    FittedValueText(value, style, room)
                }
            }
        }
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        val lines = linesOf(drawn)
        assertEquals("expected three lines: $lines", 3, lines.size)
        assertEquals("한국어", lines[0].trim())
        assertEquals("מנגינות", lines[1].trim())
        assertEquals("한국어 שלום", lines[2].trim())
        val rtlLineStart = value.indexOf('מ')
        val wrappedKoreanStart = value.lastIndexOf('한')
        val wrappedHebrewStart = value.indexOf('ש')
        assertEquals(ResolvedTextDirection.Ltr, drawn.getParagraphDirection(0))
        assertEquals(ResolvedTextDirection.Rtl, drawn.getParagraphDirection(rtlLineStart))
        assertEquals(ResolvedTextDirection.Rtl, drawn.getParagraphDirection(wrappedKoreanStart))
        assertTrue(drawn.getBoundingBox(wrappedHebrewStart).right <= drawn.getBoundingBox(wrappedKoreanStart).left)
    }

    @Test
    @Config(sdk = [26, 33, 34, 36])
    fun aCustomMixedDirectionDefaultAppWrapsWholeOnSettings() {
        val value = "한국어 שלום FM"
        val custom = Destination.Custom("mix", value, "https://example.com/?q={query}")
        settings("ko", 240, 5, defaultDestination = custom)
        checkBreaks(value)
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        val lines = linesOf(drawn)
        assertEquals("expected two lines [한국어, שלום FM]: $lines", 2, lines.size)
        assertEquals("한국어", lines[0].trim())
        assertEquals("שלום FM", lines[1].trim())
        val hebrewStart = value.indexOf('ש')
        val latinStart = value.indexOf('F')
        assertEquals(ResolvedTextDirection.Ltr, drawn.getParagraphDirection(hebrewStart))
        assertTrue(drawn.getBoundingBox(hebrewStart).right <= drawn.getBoundingBox(latinStart).left)
        for (i in value.indices) {
            if (value[i] != ' ') assertTrue("no ink at $i", drawn.getBoundingBox(i).width > 0)
        }
    }

    @Test
    @Config(sdk = [26, 33])
    fun aKoreanSettingLabelAnswersItsIntrinsicHeightsAndUpdatesWhenInputsChange() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var text by mutableStateOf("한국어")
        var size by mutableStateOf(16.sp)
        var densityScale by mutableStateOf(1f)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density * densityScale, base.fontScale)) {
                CrosstuneTheme {
                    Box(Modifier.width(IntrinsicSize.Max).height(IntrinsicSize.Min).testTag("min-h")) {
                        SettingLabel(text, MaterialTheme.typography.bodyLarge.copy(fontSize = size))
                    }
                    Box(Modifier.height(IntrinsicSize.Max).testTag("max-h")) {
                        SettingLabel(text, MaterialTheme.typography.bodyLarge.copy(fontSize = size))
                    }
                }
            }
        }
        fun width() = compose.onNodeWithTag("min-h").fetchSemanticsNode().size.width
        assertTrue(compose.onNodeWithTag("min-h").fetchSemanticsNode().size.height > 0)
        assertTrue(compose.onNodeWithTag("max-h").fetchSemanticsNode().size.height > 0)
        val initialWidth = width()
        text = "한국어 설정 라벨"
        compose.waitForIdle()
        val longerWidth = width()
        assertTrue("$longerWidth <= $initialWidth", longerWidth > initialWidth)
        size = 24.sp
        compose.waitForIdle()
        val biggerWidth = width()
        assertTrue("$biggerWidth <= $longerWidth", biggerWidth > longerWidth)
        densityScale = 2f
        compose.waitForIdle()
        val denserWidth = width()
        assertTrue("$denserWidth <= $biggerWidth", denserWidth > biggerWidth)
    }

    private fun settings(
        locale: String,
        width: Int,
        links: Int,
        disabledVisuals: Int = 0,
        email: String? = null,
        defaultDestination: Destination = Destination.Service(MusicService.YOUTUBE_MUSIC)
    ) {
        RuntimeEnvironment.setQualifiers("$locale-w${width}dp-h2400dp-420dpi")
        RuntimeEnvironment.setFontScale(2f)
        val intercepted = MusicService.entries.filter { it.canBeSource && it.opensTappedLinks }.take(links).toSet()
        val off = milkdropPresets(RuntimeEnvironment.getApplication().assets).take(disabledVisuals).toSet()
        val destinations = MusicService.entries.map(Destination::Service) + listOfNotNull(defaultDestination as? Destination.Custom)
        val state = UiState(
            palette = Palette.VIOLET,
            intercepted = intercepted,
            visualsSettings = VisualsSettings(off = off),
            chatGpt = ChatGptState(email = email),
            defaultDestination = defaultDestination,
            destinations = destinations
        )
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
                mutableListOf<TextLayoutResult>().also { check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
            }
    private fun linesOf(value: String): List<String> = linesOf(layoutOf(value))

    private fun linesOf(drawn: TextLayoutResult): List<String> = (0 until drawn.lineCount).map {
        drawn.layoutInput.text.text.substring(drawn.getLineStart(it), drawn.getLineEnd(it, visibleEnd = true))
            .replace("\u2060", "").replace('\u00A0', ' ')
    }
}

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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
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
    @Config(sdk = [26, 32, 33, 34, 36])
    fun aWrappedLtrParagraphBeforeAnExplicitNewlineKeepsItsDirection() {
        RuntimeEnvironment.setQualifiers("en-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var value by mutableStateOf("한국어 שלום FM\n다음")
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
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        val lines = linesOf(drawn)
        assertEquals("expected three lines [한국어, שלום FM, 다음]: $lines", 3, lines.size)
        assertEquals("한국어", lines[0].trim())
        assertEquals("שלום FM", lines[1].trim())
        assertEquals("다음", lines[2].trim())
        val hebrewStart = value.indexOf('ש')
        val latinStart = value.indexOf('F')
        val nextStart = value.indexOf('다')
        assertEquals(ResolvedTextDirection.Ltr, drawn.getParagraphDirection(hebrewStart))
        assertEquals(ResolvedTextDirection.Ltr, drawn.getParagraphDirection(nextStart))
        assertTrue(drawn.getBoundingBox(hebrewStart).right <= drawn.getBoundingBox(latinStart).left)

        value = "한국어 שלום FM\n"
        compose.waitForIdle()
        val trailing = layoutOf(value)
        assertEquals(ResolvedTextDirection.Ltr, trailing.getParagraphDirection(value.indexOf('ש')))
        assertTrue(trailing.getBoundingBox(value.indexOf('ש')).right <= trailing.getBoundingBox(value.indexOf('F')).left)
    }

    @Test
    @Config(sdk = [32, 33, 34, 36])
    fun aWrappedRtlParagraphBeforeAnExplicitNewlineKeepsItsDirection() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var value by mutableStateOf("מנגינות 한국어 שלום\nשלום")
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
        assertEquals("expected three lines [מנגינות, 한국어 שלום, שלום]: $lines", 3, lines.size)
        assertEquals("מנגינות", lines[0].trim())
        assertEquals("한국어 שלום", lines[1].trim())
        assertEquals("שלום", lines[2].trim())
        val koreanStart = value.indexOf('한')
        val secondHebrewStart = value.indexOf('ש')
        val thirdLineStart = value.lastIndexOf('ש')
        assertEquals(ResolvedTextDirection.Rtl, drawn.getParagraphDirection(koreanStart))
        assertEquals(ResolvedTextDirection.Rtl, drawn.getParagraphDirection(thirdLineStart))
        assertTrue(drawn.getBoundingBox(secondHebrewStart).right <= drawn.getBoundingBox(koreanStart).left)

        for (next in listOf("מנגינות 한국어 שלום\n", "מנגינות 한국어 שלום\n\nשלום")) {
            value = next
            compose.waitForIdle()
            val updated = layoutOf(value)
            val ko = value.indexOf('한')
            val he = value.indexOf('ש')
            assertEquals("direction for $value", ResolvedTextDirection.Rtl, updated.getParagraphDirection(ko))
            assertTrue("order for $value", updated.getBoundingBox(he).right <= updated.getBoundingBox(ko).left)
        }
    }

    @Test
    @Config(sdk = [32, 33, 34, 36])
    fun mixedDirectionExplicitNewlineParagraphsKeepEachDirectionWithoutBlankLines() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var value by mutableStateOf("한국어\nשלום")
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)
                Box(Modifier.width(200.dp)) {
                    FittedValueText(value, style, with(LocalDensity.current) { 200.dp.roundToPx() })
                }
            }
        }
        for (sample in listOf("한국어\nשלום", "한국어\nש")) {
            value = sample
            compose.waitForIdle()
            val drawn = layoutOf(value)
            assertEquals(value, drawn.layoutInput.text.text)
            val lines = linesOf(drawn)
            assertEquals("expected two lines for $value: $lines", 2, lines.size)
            assertEquals("한국어", lines[0])
            assertEquals(value.substringAfter('\n'), lines[1])
            assertEquals(ResolvedTextDirection.Ltr, drawn.getParagraphDirection(0))
            assertEquals(ResolvedTextDirection.Rtl, drawn.getParagraphDirection(value.indexOf('ש')))
        }
    }

    @Test
    @Config(sdk = [26, 32, 33])
    fun aValueEndingWithWordJoinerEmitsNoEmptyParagraphStyleAtNarrowWidth() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        val value = "한\u2060"
        var broken: AnnotatedString? = null
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyMedium
                val measurer = rememberTextMeasurer()
                // Force line breaks after the trailing word joiner so both guards in valueAtBreaks are exercised.
                val extraJoiner = "한\u2060\n\u2060\n\u2060"
                broken = valueAtBreaks(value, extraJoiner, measurer.measure(extraJoiner, style))
                Box(Modifier.width(with(LocalDensity.current) { 1.toDp() })) {
                    FittedValueText(value, style, room = 1)
                }
            }
        }
        val drawn = layoutOf(value)
        assertEquals(value, drawn.layoutInput.text.text)
        assertTrue(
            "empty paragraph style: ${drawn.layoutInput.text.paragraphStyles}",
            drawn.layoutInput.text.paragraphStyles.all { it.start < it.end }
        )
        val styles = requireNotNull(broken).paragraphStyles
        assertEquals(1, styles.size)
        assertEquals(0, styles[0].start)
        assertEquals(value.length, styles[0].end)
    }

    @Test
    @Config(sdk = [26, 33])
    fun fittedValueTextRecomputesWhenAnyInputChanges() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var value by mutableStateOf("한국어")
        var size by mutableStateOf(16.sp)
        var room by mutableStateOf(600)
        var densityScale by mutableStateOf(1f)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density * densityScale, base.fontScale)) {
                CrosstuneTheme {
                    Box(Modifier.width(with(LocalDensity.current) { room.toDp() })) {
                        FittedValueText(value, MaterialTheme.typography.bodyMedium.copy(fontSize = size), room)
                    }
                }
            }
        }
        assertEquals(1, layoutOf(value).lineCount)

        value = "한국어 설정 라벨"
        compose.waitForIdle()
        val wide = layoutOf(value)
        assertEquals(1, wide.lineCount)
        assertEquals(1, wide.layoutInput.text.paragraphStyles.size)

        size = 24.sp
        compose.waitForIdle()
        val bigger = layoutOf(value)
        assertEquals(24.sp, bigger.layoutInput.style.fontSize)

        val singleLineRoom = bigger.size.width + 16
        room = singleLineRoom / 2
        compose.waitForIdle()
        val wrapped = layoutOf(value)
        assertTrue("expected wrapped paragraphs: ${wrapped.layoutInput.text.paragraphStyles}", wrapped.layoutInput.text.paragraphStyles.size > 1)

        room = singleLineRoom
        compose.waitForIdle()
        assertEquals(1, layoutOf(value).layoutInput.text.paragraphStyles.size)

        densityScale = 2f
        compose.waitForIdle()
        val denser = layoutOf(value)
        assertTrue("expected wrapped paragraphs at 2x density: ${denser.layoutInput.text.paragraphStyles}", denser.layoutInput.text.paragraphStyles.size > 1)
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

    @Test
    @Config(sdk = [26, 33])
    fun aWrappedKoreanSettingLabelIntrinsicHeightMatchesItsRenderedHeight() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        val text = "가나다라마 바사아자차 카타파하"
        var rawLines = 0
        var roomPx = 0
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyLarge
                val measurer = rememberTextMeasurer()
                // Wide enough for one word per line (3 whole-word lines), but raw Android packs it into 2 lines.
                roomPx = measurer.measure("가나다라마 바사", style).size.width
                rawLines = measurer.measure(text, style, constraints = Constraints(maxWidth = roomPx)).lineCount
                val roomDp = with(LocalDensity.current) { roomPx.toDp() }
                Box(Modifier.width(roomDp).height(IntrinsicSize.Min).testTag("min-h")) {
                    SettingLabel(text, style)
                }
                Box(Modifier.width(roomDp).height(IntrinsicSize.Max).testTag("max-h")) {
                    SettingLabel(text, style)
                }
            }
        }
        assertEquals("expected raw Android to wrap into 2 lines at $roomPx px", 2, rawLines)
        val rendered = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                SemanticsMatcher("is $text") { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                },
            useUnmergedTree = true
        )[0].fetchSemanticsNode().let { node ->
            mutableListOf<TextLayoutResult>().also { check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
        }
        assertEquals("expected 3 whole-word lines: ${linesOf(rendered)}", 3, rendered.lineCount)
        assertFalse(rendered.hasVisualOverflow)
        assertEquals(rendered.size.height, compose.onNodeWithTag("min-h").fetchSemanticsNode().size.height)
        assertEquals(rendered.size.height, compose.onNodeWithTag("max-h").fetchSemanticsNode().size.height)
    }

    @Test
    @Config(sdk = [26, 33], fontScale = 2f)
    fun aShrunkKoreanSettingLabelReportsItsShrunkSingleLineIntrinsicHeight() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(2f)
        val text = "개인정보처리방침"
        var unshrunkHeight = 0
        var baseFontSize = 0f
        compose.setContent {
            CrosstuneTheme {
                val style = MaterialTheme.typography.bodyLarge
                baseFontSize = style.fontSize.value
                val measurer = rememberTextMeasurer()
                // Narrower than the 2x word, but wide enough once shrunk toward 1x.
                val roomPx = (measurer.measure(text, style).size.width * 0.75f).toInt()
                unshrunkHeight = measurer.measure(text, style, constraints = Constraints(maxWidth = roomPx)).size.height
                val roomDp = with(LocalDensity.current) { roomPx.toDp() }
                Box(Modifier.width(roomDp).height(IntrinsicSize.Min).testTag("min-h")) {
                    SettingLabel(text, style)
                }
                Box(Modifier.width(roomDp).height(IntrinsicSize.Max).testTag("max-h")) {
                    SettingLabel(text, style)
                }
            }
        }
        val rendered = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                SemanticsMatcher("is $text") { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                },
            useUnmergedTree = true
        )[0].fetchSemanticsNode().let { node ->
            mutableListOf<TextLayoutResult>().also { check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) == true) }.single()
        }
        assertEquals("expected single shrunk line: ${linesOf(rendered)}", 1, rendered.lineCount)
        assertTrue("${rendered.layoutInput.style.fontSize.value} >= $baseFontSize", rendered.layoutInput.style.fontSize.value < baseFontSize)
        assertEquals(rendered.size.height, compose.onNodeWithTag("min-h").fetchSemanticsNode().size.height)
        assertEquals(rendered.size.height, compose.onNodeWithTag("max-h").fetchSemanticsNode().size.height)
        assertTrue("${rendered.size.height} >= $unshrunkHeight", rendered.size.height < unshrunkHeight)
    }

    @Test
    @Config(sdk = [26, 33])
    fun aKoreanSettingLabelHandlesNegativeIntrinsicWidthWithoutThrowing() {
        RuntimeEnvironment.setQualifiers("ko-w240dp-h800dp-420dpi")
        RuntimeEnvironment.setFontScale(1f)
        var minNeg = -1
        var maxNeg = -1
        var minZero = -1
        var maxZero = -1
        compose.setContent {
            CrosstuneTheme {
                Layout(
                    content = { SettingLabel("한국어 설정", MaterialTheme.typography.bodyLarge) }
                ) { measurables, constraints ->
                    val child = measurables.single()
                    minNeg = child.minIntrinsicHeight(-1)
                    maxNeg = child.maxIntrinsicHeight(-1)
                    minZero = child.minIntrinsicHeight(0)
                    maxZero = child.maxIntrinsicHeight(0)
                    val placeable = child.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
                }
            }
        }
        assertTrue("$minNeg <= 0", minNeg > 0)
        assertTrue("$maxNeg <= 0", maxNeg > 0)
        assertEquals(minZero, minNeg)
        assertEquals(maxZero, maxNeg)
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

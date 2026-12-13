package com.astrovm.crosstune

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.content.Context
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The lines of a song at the largest font in a narrow window: a word wider than a line's room makes only that line
 * smaller, so none is broken inside a word or cut at the edge, and lines with words that fit keep their size.
 * Every line here is made up.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w200dp-h640dp-xxhdpi", fontScale = 2f)
class LyricsLineBreaksTest {

    @get:Rule
    val compose = createComposeRule()

    private val song = MusicMetadata("Paper Lanterns", "The Made Up Band")

    // Fits are kept for the whole app, so one test's would hide whether another's lines are fitted.
    @Before
    fun forget() = forgetFits()

    // Laid out beside the lyrics once a test asks: a line of the study sheet a step bigger than the sheet draws it.
    private var aside by mutableStateOf<(@Composable () -> Unit)?>(null)

    private fun show(lines: List<String>, timed: Boolean = true, learning: Learning = Learning(), actions: ScreenActions = ScreenActions()) {
        val state = UiState(
            lyricsFor = song,
            lyrics = lines.joinToString("\n"),
            lyricLines = if (timed) lines.mapIndexed { index, text -> LyricLine(1_000L + index * 4_000L, text) } else emptyList(),
            learning = learning
        )
        compose.setContent {
            CrosstuneTheme {
                Box {
                    LyricsScreen(state, actions)
                    aside?.invoke()
                }
            }
        }
        compose.waitForIdle()
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check(checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action) { "no text layout" }(results))
        return results.single()
    }

    private fun layoutOf(text: String): TextLayoutResult = layoutOf(compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first())

    /** Where a row may end in [text], as ICU finds it, loosely, as Android breaks the lyrics' rows: between words, never inside one. */
    private fun breaks(text: String): List<Int> {
        val breaks = BreakIterator.getLineInstance(ULocale.ROOT.setKeywordValue("lb", "loose"))
        breaks.setText(text)
        return generateSequence(breaks.first()) { breaks.next().takeIf { it != BreakIterator.DONE } }.toList()
    }

    /**
     * What's wrong with how a [layout] draws its words, or null: a row ending inside a run of letters that can't be broken, but where the run is
     * wider than the row when it [wideMayBreak], as a word too long for any size is; an empty row; a letter past the row, by any part of a pixel, or a text wider than the screen.
     */
    private fun problem(layout: TextLayoutResult, wideMayBreak: Boolean = false): String? {
        val input = layout.layoutInput
        val text = input.text.text
        val room = input.constraints.maxWidth
        val breaks = breaks(text)
        val rows = (0 until layout.lineCount).joinToString(" / ") { "\"${text.substring(layout.getLineStart(it), layout.getLineEnd(it))}\" ${layout.getLineLeft(it)}..${layout.getLineRight(it)}" }
        val said = "\"$text\" at ${input.style.fontSize} ${input.style.fontWeight} ${input.style.hyphens} in $room px, rows $rows"
        for (row in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(row)
            if (text.substring(layout.getLineStart(row), end).isBlank()) return "$said: row $row is empty"
            if (end in breaks) continue
            val start = breaks.last { it < end }
            val run = text.substring(start, breaks.first { it > end }).trimEnd()
            // In its own bold or not, and spaced out as it's drawn.
            val wide = Paragraph(run, input.style, Constraints(), input.density, input.fontFamilyResolver, input.defaultLocaleList, spanStyles = input.text.subSequence(start, start + run.length).spanStyles).maxIntrinsicWidth
            if (!wideMayBreak || wide <= room) return "$said: breaks inside \"$run\", ${wide} px"
        }
        for (index in text.indices.filterNot { text[it].isWhitespace() }) {
            val glyph = layout.getBoundingBox(index)
            if (glyph.right > room || glyph.left < 0f) return "$said: '${text[index]}' at $glyph is past the row"
        }
        // The sheet a line opens to study is a window of its own, as wide as the screen.
        val screen = compose.onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.size.width }
        return "$said: ${layout.size.width} px on a screen of $screen".takeIf { layout.size.width > screen }
    }

    /**
     * Each row of [text], drawn as [node] or else its first, ends between words, or, where it has a word too long for any size, the [hopeless]
     * one, inside a word wider than the row, and stays in its row.
     */
    private fun assertWhole(text: String, node: SemanticsNode? = null, hopeless: Boolean = false) =
        assertNull(problem(layoutOf(node ?: compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first()), wideMayBreak = hopeless))

    /** [text] is drawn at the largest size its words are whole at, a quarter sp a step: a step bigger, one would be broken or past the edge. */
    private fun assertLargest(text: String) {
        val layout = layoutOf(text)
        val input = layout.layoutInput
        val bigger = input.style.copy(fontSize = (input.style.fontSize.value + 0.25f).sp)
        val measured = TextMeasurer(input.fontFamilyResolver, input.defaultLocaleList, input.density, input.layoutDirection, 0).measure(input.text, bigger, constraints = input.constraints)
        assertNull(problem(layout))
        assertNotNull("\"$text\" fits at ${bigger.fontSize} too", problem(measured))
    }

    private fun sizeOf(text: String) = layoutOf(text).layoutInput.style.fontSize

    private fun linesKeepTheirWordsWhole(long: String, short: String) {
        show(listOf(short, long, "♪"))
        assertWhole(long)
        assertWhole(short)
        // Only the line with a word too wide gets smaller: the others keep the size they have, a page's while the song isn't followed.
        assertEquals(22.sp, sizeOf(short))
        assertTrue("${sizeOf(long)} is not smaller than 22.sp", sizeOf(long) < 22.sp)
        assertLargest(long)
        // Made smaller, it's drawn in the same weight as the page around it.
        assertEquals(FontWeight.SemiBold, layoutOf(long).layoutInput.style.fontWeight)
    }

    @Test
    fun anEnglishLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("We sail on, Moonlitwanderers tonight", "We sail on tonight")

    @Test
    @Config(qualifiers = "de-w200dp-h640dp-xxhdpi")
    fun aGermanLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("Wir tanzen durch die Mondscheinträume", "Wir tanzen leise")

    @Test
    @Config(qualifiers = "es-w200dp-h640dp-xxhdpi")
    fun aSpanishLineWithALongWordIsMadeSmallerNotBroken() =
        linesKeepTheirWordsWhole("Bailamos inolvidablemente juntos", "Bailamos juntos")

    @Test
    fun anUntimedPageKeepsItsWordsWholeAndItsSmallerSize() {
        val long = "We sail on, Moonlitwanderers tonight"
        // With nothing under them to help read them, the words are a page, each line on it fitted on its own.
        show(listOf("We sail on tonight", long), timed = false)
        assertWhole(long)
        assertEquals(22.sp, sizeOf("We sail on tonight"))
        assertTrue(sizeOf(long) < 22.sp)
        assertLargest(long)
    }

    @Test
    fun aTranslationWithALongWordIsMadeSmallerNotBrokenAndOneThatFitsKeepsItsSize() {
        val long = "Wir segeln durch Unvergesslichkeiten"
        show(listOf("Into the night", "We sail on tonight"), learning = Learning(translation = true, translations = listOf("In die Nacht", long)))
        assertWhole(long)
        assertTrue(sizeOf(long) < 14.sp)
        assertEquals(14.sp, sizeOf("In die Nacht"))
        assertEquals(22.sp, sizeOf("We sail on tonight"))
    }

    @Test
    fun japaneseInLatinLettersIsFittedAsTheLettersItShows() {
        val latin = "yozoranohoshiwatarimono wa"
        show(listOf("夜空の星渡り者は"), learning = Learning(script = Script.JAPANESE, wordsAs = WordsAs.LATIN, lines = listOf(LineReading(emptyList(), "よぞらのほしわたりものは", latin))))
        assertWhole(latin)
        assertTrue(sizeOf(latin) < 22.sp)
    }

    @Test
    fun japaneseKeepsItsSizeAndItsLatinLettersUnderItAreFitted() {
        val written = "夜空の星渡り者は"
        val latin = "yozoranohoshiwatarimonotachi wa"
        show(listOf(written), learning = Learning(script = Script.JAPANESE, romanized = true, lines = listOf(LineReading(emptyList(), "よぞら", latin))))
        assertEquals(22.sp, sizeOf(written))
        assertWhole(latin)
        assertTrue(sizeOf(latin) < 22.sp * 0.62f)
    }

    @Test
    fun aWordTooLongForAnySizeIsHyphenatedAtHalfItsUsualSize() {
        val endless = "Moonlitwanderersofthenightthatneverends"
        show(listOf(endless))
        assertWhole(endless, hopeless = true)
        val input = layoutOf(endless).layoutInput
        assertEquals(Hyphens.Auto, input.style.hyphens)
        // Half the 22 sp a page's lines have at the usual font, as drawn at this one.
        assertEquals(11f, with(input.density) { input.style.fontSize.toDp().value }, 0.3f)
    }

    @Test
    fun aLineKeepsItsSizeAsItIsLit() {
        val long = "We sail on, Moonlitwanderers tonight"
        val lines = listOf(LyricLine(1_000, "We sail on tonight"), LyricLine(5_000, long))
        var position by mutableLongStateOf(1_500L)
        compose.setContent {
            CrosstuneTheme {
                LyricsScreen(
                    UiState(
                        lyricsFor = song, lyrics = lines.joinToString("\n") { it.text }, lyricLines = lines, canFollowApps = true, linesEarlyMs = 0,
                        following = Following(PlaybackClock(position, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
                    ),
                    ScreenActions()
                )
            }
        }
        compose.waitForIdle()
        val unlit = sizeOf(long)
        position = 5_500L
        compose.waitForIdle()
        compose.onAllNodesWithTag(LYRIC_LINE_TAG).filterToOne(isSelected()).assertTextContains(long, substring = true)
        assertEquals(unlit, sizeOf(long))
        assertEquals(FontWeight.Bold, layoutOf(long).layoutInput.style.fontWeight)
        assertWhole(long)
    }

    @Test
    fun linesOutsideAListHaveNoRoomToFit() {
        var room = 0
        compose.setContent { room = lineRoom }
        compose.waitForIdle()
        assertEquals(Int.MAX_VALUE, room)
    }

    @Test
    fun linesAreFittedAwayFromTheScreenOffTheMainThread() {
        var away: CoroutineContext? = null
        compose.setContent { away = awayFromScreen }
        compose.waitForIdle()
        val screen = Thread.currentThread()
        // What's handed there runs on another thread than the screen's; the tests below show the lines ahead are handed there.
        runBlocking(checkNotNull(away)) { assertNotSame(screen, Thread.currentThread()) }
    }

    @Test
    fun aPageLineWithAWordTooLongForAnySizeIsHyphenatedAndOnlyThatLine() {
        // 25 made-up letters, wider than the line even at half its size; the word under it fits once made smaller.
        val endless = "Wanderwomenmoonmemorywall"
        val page = listOf("We sail on tonight", "$endless far", "Moonlitwanderers tonight")
        show(page, timed = false)
        page.forEach { assertWhole(it, hopeless = it == page[1]) }
        val laid = layoutOf(page[1])
        assertEquals(Hyphens.Auto, laid.layoutInput.style.hyphens)
        val row = (0 until laid.lineCount - 1).first { laid.getLineEnd(it) < endless.length }
        assertTrue("no hyphen where \"$endless\" is broken", laid.getLineRight(row) - laid.getLineLeft(row) > laid.lettersWide(row) + 0.5f)
        for (whole in listOf(page[0], page[2])) assertNotEquals(whole, Hyphens.Auto, layoutOf(whole).layoutInput.style.hyphens)
    }

    @Test
    fun theFloatingWordsKeepTheirWordsWhole() {
        val long = "We sail on, Moonlitwanderers tonight"
        val next = "Starlitdreamers sing"
        val lines = listOf(LyricLine(0, long), LyricLine(4_000, next))
        // As wide as the floating window is on a screen this narrow: its sides 32 dp short of the screen's.
        compose.setContent {
            CrosstuneTheme {
                Box(Modifier.padding(horizontal = 32.dp)) {
                    FloatingLyrics(UiState(lyricsFor = song, lyricLines = lines, following = Following(PlaybackClock(500, 0, playing = false), null, false)), Modifier.fillMaxWidth())
                }
            }
        }
        compose.waitForIdle()
        assertWhole(long)
        assertWhole(next)
        assertTrue(sizeOf(long) < 18.sp)
        assertTrue(sizeOf(next) < 14.sp)
    }

    @Test
    fun theLineOpenToStudyKeepsItsWordsWholeWithItsLatinLettersAndTranslation() {
        val long = "We sail on, Moonlitwanderers tonight"
        val translated = "Wir segeln durch Unvergesslichkeiten"
        show(listOf(long), learning = Learning(translations = listOf(translated)))
        openToStudy(long, null, compose.onAllNodesWithText(long, useUnmergedTree = true).onFirst())
        val studied = compose.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode()
        assertWhole(long, studied)
        assertTrue(layoutOf(studied).layoutInput.style.fontSize < 24.sp)
        assertEquals(FontWeight.Bold, layoutOf(studied).layoutInput.style.fontWeight)
        assertWhole(translated)
        assertTrue(sizeOf(translated) < 16.sp)
    }

    @Test
    fun theLatinLettersOfALineOpenToStudyKeepTheirWordsWhole() {
        val latin = "yozoranohoshiwatarimonotachi wa"
        show(listOf("夜空の星渡り者は"), learning = Learning(script = Script.JAPANESE, lines = listOf(LineReading(emptyList(), "よぞら", latin))))
        openToStudy("夜空の星渡り者は", Script.JAPANESE, compose.onAllNodesWithTag(LYRIC_LINE_TAG).onFirst())
        assertWhole(latin)
        assertTrue(sizeOf(latin) < 16.sp)
    }

    @Test
    fun aRunTooWideForAnySizeIsTheOnlyThingBrokenOnItsLine() {
        // Digits Android finds no hyphen in, and a made-up word too long for any size beside words that fit once made smaller.
        val digits = "1234567890123456789012345678901234567890 we sail"
        val word = "Wanderwomenmoonmemorywallsofthenight remembering wanderers"
        show(listOf(digits, word))
        assertWhole(digits, hopeless = true)
        assertWhole(word, hopeless = true)
        for (line in listOf(digits, word)) {
            val input = layoutOf(line).layoutInput
            assertEquals(line, 11f, with(input.density) { input.style.fontSize.toDp().value }, 0.3f)
        }
    }

    @Test
    fun aPageLineWithARunTooWideForAnySizeBreaksOnlyThatRun() {
        val digits = "1234567890123456789012345678901234567890 we sail"
        val word = "Wanderwomenmoonmemorywallsofthenight remembering wanderers"
        show(listOf(digits, word), timed = false)
        assertWhole(digits, hopeless = true)
        assertWhole(word, hopeless = true)
    }

    @Test
    @Config(qualifiers = "w200dp-h640dp-390dpi")
    fun aLineIsFittedToTheRowItIsDrawnInToThePixel() {
        // At this density a row is 369 px, worked out from the screen's width in dp 370, and the word 369.5 px at the size the words are set to.
        show(listOf("Wanderers", "We sail"), learning = Learning(wordsScale = 0.8731f))
        assertEquals(369, layoutOf("Wanderers").layoutInput.constraints.maxWidth)
        assertWhole("Wanderers")
        assertTrue(sizeOf("Wanderers") < sizeOf("We sail"))
        assertLargest("Wanderers")
    }

    @Test
    fun aPageLineJustNarrowerThanItsRowKeepsItsSize() {
        // 97.7% of the row: drawn as part of a larger text, Android set it a few percent wider.
        show(listOf("Wanderers", "We sail"), timed = false, learning = Learning(wordsScale = 0.852f))
        assertWhole("Wanderers")
        assertEquals(sizeOf("We sail"), sizeOf("Wanderers"))
    }

    @Test
    fun aLineOfKanjiAndLatinLettersKeepsItsLatinWordsWhole() {
        val mixed = "夜 Moonlitwanderers tonight"
        show(listOf(mixed, "夜空の星渡り者は夜空の星渡り者は"))
        assertWhole(mixed)
        assertTrue(sizeOf(mixed) < 22.sp)
        assertLargest(mixed)
        // Kanji alone are broken between, as they're written, and keep their size.
        assertEquals(22.sp, sizeOf("夜空の星渡り者は夜空の星渡り者は"))
    }

    @Test
    fun aLineOfKanjiAndLatinLettersWithReadingsOverItIsFittedAsDrawn() {
        val mixed = "夜 Moonlitwanderers tonight"
        val reading = LineReading(listOf(Ruby("夜", "よる"), Ruby(" Moonlitwanderers tonight")), "よる Moonlitwanderers tonight", "yoru Moonlitwanderers tonight")
        show(listOf(mixed), learning = Learning(script = Script.JAPANESE, readings = true, lines = listOf(reading)))
        compose.onAllNodesWithText(mixed, useUnmergedTree = true).onFirst().assert(SemanticsMatcher.expectValue(ReadingsShown, listOf("よる")))
        assertWhole(mixed)
        assertTrue(sizeOf(mixed) < 22.sp)
        assertLargest(mixed)
    }

    @Test
    fun wordsKeptApartByAZeroWidthSpaceKeepTheirSize() = keepsItsSize("Moon\u200Blit\u200Bwan\u200Bder\u200Bers\u200Bto\u200Bnight")

    @Test
    fun thaiBrokenBetweenItsWordsKeepsItsSize() = keepsItsSize("ฉันรักเธอมากมายเหลือเกินทุกวันทุกคืน")

    @Test
    fun emojiBrokenBetweenEachOtherKeepTheirSize() = keepsItsSize("🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙🌙")

    private fun keepsItsSize(line: String) {
        show(listOf(line))
        assertWhole(line)
        assertEquals(22.sp, sizeOf(line))
    }

    @Test
    fun wordsJoinedByANoBreakSpaceStayTogether() {
        val joined = "We sail on Moonlit\u00A0wanderers"
        show(listOf(joined))
        assertWhole(joined)
        assertLargest(joined)
    }

    @Test
    fun aHebrewLineWithALongWordIsMadeSmallerNotBroken() {
        val long = "אנחנו שטים התאהבויותיהםשלנו"
        show(listOf(long, "אנחנו שטים"))
        assertWhole(long)
        assertTrue(sizeOf(long) < 22.sp)
        assertEquals(22.sp, sizeOf("אנחנו שטים"))
        assertLargest(long)
    }

    @Test
    fun linesBelowTheScreenAreFittedAheadAwayFromIt() {
        val away = QueuedAway()
        val far = "Paper lanterns, Starlitdreamersahead tonight"
        val lines = List(40) { "We sail on tonight $it" } + far
        lateinit var headline: TextStyle
        lateinit var fitter: LineFitter
        compose.setContent {
            CrosstuneTheme {
                headline = MaterialTheme.typography.headlineSmall
                fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current)
                CompositionLocalProvider(LocalFitAway provides away) {
                    LyricsScreen(UiState(lyricsFor = song, lyrics = lines.joinToString("\n"), lyricLines = lines.mapIndexed { index, text -> LyricLine(1_000L + index * 4_000L, text) }), ScreenActions())
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(far, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val room = layoutOf("We sail on tonight 0").layoutInput.constraints.maxWidth
        val style = lineStyle(headline, WordsLook.on(UiState().phone), page = true, scale = 1f, centered = UiState().wordsCentered, text = far)
        // Handed away from the screen, and not fitted until that runs.
        assertTrue(away.waiting > 0)
        assertNull(fitter.fitted(AnnotatedString(far), style, room))
        away.runAll()
        assertTrue(checkNotNull(fitter.fitted(AnnotatedString(far), style, room)).fontSize < 22.sp)
    }

    @Test
    fun linesFittedAheadFollowTheWordsSizeAndTheWordsThemselves() {
        val away = QueuedAway()
        fun timed(texts: List<String>) = texts.mapIndexed { index, text -> LyricLine(1_000L + index * 4_000L, text) }
        val far = "Paper lanterns, Starlitdreamersahead tonight"
        val farNext = "Paper lanterns, Moonlitwanderersahead tonight"
        val lines = List(40) { "We sail on tonight $it" } + far
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = lines.joinToString("\n"), lyricLines = timed(lines)))
        lateinit var headline: TextStyle
        lateinit var fitter: LineFitter
        compose.setContent {
            CrosstuneTheme {
                headline = MaterialTheme.typography.headlineSmall
                fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current)
                CompositionLocalProvider(LocalFitAway provides away) { LyricsScreen(state, ScreenActions()) }
            }
        }
        compose.waitForIdle()
        val room = layoutOf("We sail on tonight 0").layoutInput.constraints.maxWidth
        fun fitted(text: String, scale: Float) =
            fitter.fitted(AnnotatedString(text), lineStyle(headline, WordsLook.on(UiState().phone), page = true, scale = scale, centered = UiState().wordsCentered, text = text), room)
        away.runAll()
        assertNotNull(fitted(far, 1f))
        // The words made bigger, and nothing else: what's ahead is fitted again at their new size.
        state = state.copy(learning = state.learning.copy(wordsScale = 1.2f))
        compose.waitForIdle()
        assertNull(fitted(far, 1.2f))
        away.runAll()
        assertNotNull(fitted(far, 1.2f))
        // Other words, and nothing else: those ahead now are fitted.
        val next = lines.dropLast(1) + farNext
        state = state.copy(lyrics = next.joinToString("\n"), lyricLines = timed(next))
        compose.waitForIdle()
        away.runAll()
        assertNotNull(fitted(farNext, 1.2f))
    }

    /** A plain page of [page] fitted away in [away], and the fitter and room to look up how its lines were fitted. */
    private class Page(val fitter: LineFitter, val style: TextStyle, val room: Int)

    private fun showPage(page: List<String>, away: QueuedAway, state: () -> UiState): Page {
        lateinit var fitter: LineFitter
        lateinit var style: TextStyle
        compose.setContent {
            CrosstuneTheme {
                fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current)
                val shown = state()
                style = pageStyle(MaterialTheme.typography, shown.learning.wordsScale, shown.wordsCentered)
                CompositionLocalProvider(LocalFitAway provides away) { LyricsScreen(shown, ScreenActions()) }
            }
        }
        compose.waitForIdle()
        return Page(fitter, style, layoutOf(page.first()).layoutInput.constraints.maxWidth)
    }

    private fun Page.fitted(line: String) = fitter.fitted(AnnotatedString(line), style, room)

    @Test
    fun aLongPageFitsTheLinesOnScreenAtOnceAndTheRestAwayFromThem() {
        val away = QueuedAway()
        val near = "Moonlitwanderers nearby"
        val far = "Starlitdreamersafar tonight"
        val page = listOf("We sail", near) + List(40) { "We sail $it" } + far
        val shown = showPage(page, away) { UiState(lyricsFor = song, lyrics = page.joinToString("\n")) }
        // On the screen, fitted before it's drawn.
        assertTrue(sizeOf(near) < 22.sp)
        assertWhole(near)
        // Off it, not fitted until what's away from the screen runs.
        assertTrue(compose.onAllNodesWithText(far, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertNull(shown.fitted(far))
        assertNull(shown.fitted("We sail 39"))
        away.runAll()
        assertTrue(checkNotNull(shown.fitted(far)).fontSize < 22.sp)
        assertEquals(22.sp, checkNotNull(shown.fitted("We sail 39")).fontSize)
    }

    @Test
    fun aPageFittedAwayStopsOnceTheSongChanges() {
        val away = QueuedAway()
        val farFirst = "Starlitdreamersafar first"
        val farNext = "Starlitdreamersafar next"
        val first = List(40) { "We sail $it" } + farFirst
        val next = List(40) { "We sail $it" } + farNext
        var state by mutableStateOf(UiState(lyricsFor = song, lyrics = first.joinToString("\n")))
        val shown = showPage(first, away) { state }
        assertTrue(away.waiting > 0)
        // The song changes before the first song's lines were fitted away.
        state = state.copy(lyrics = next.joinToString("\n"))
        compose.waitForIdle()
        away.runAll()
        assertNull(shown.fitted(farFirst))
        assertTrue(checkNotNull(shown.fitted(farNext)).fontSize < 22.sp)
    }

    @Test
    fun linesFittedAwayStopOnceTheSongChanges() {
        lateinit var fitter: LineFitter
        compose.setContent { CrosstuneTheme { fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current) } }
        compose.waitForIdle()
        val style = TextStyle(fontSize = 22.sp, lineHeight = 28.sp)
        val first = AnnotatedString("Moonlitwanderers first")
        val second = AnnotatedString("Moonlitwanderers second")
        runBlocking {
            lateinit var fitting: Job
            // The song changes as the second line is reached.
            val lines = object : AbstractList<FitLine>() {
                override val size = 2
                override fun get(index: Int): FitLine {
                    if (index == 1) fitting.cancel()
                    return FitLine.Plain(if (index == 0) first else second, style)
                }
            }
            fitting = launch { fitAway(EmptyCoroutineContext, fitter, lines, 300) }
            fitting.join()
        }
        assertNotNull(fitter.fitted(first, style, 300))
        assertNull(fitter.fitted(second, style, 300))
    }

    @Test
    fun aLineWithReadingsOpenToStudyKeepsItsLatinWordsWhole() {
        val mixed = "夜 Moonlitwanderers tonight"
        val reading = LineReading(listOf(Ruby("夜", "よる"), Ruby(" Moonlitwanderers tonight")), "よる Moonlitwanderers tonight", "yoru Moonlitwanderers tonight")
        show(listOf(mixed), learning = Learning(script = Script.JAPANESE, readings = true, lines = listOf(reading)))
        openToStudy(mixed, Script.JAPANESE, compose.onAllNodesWithText(mixed, useUnmergedTree = true).onFirst())
        fun studied(text: String) = compose.onAllNodes(hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().single()
        val word = layoutOf(studied("Moonlitwanderers"))
        assertNull(problem(word))
        val size = word.layoutInput.style.fontSize
        assertTrue("$size", size < 24.sp)
        // The rest of the line in the same size, and its reading in step with it.
        assertEquals(size, layoutOf(studied("夜")).layoutInput.style.fontSize)
        assertEquals(size.value * READING_SCALE, layoutOf(studied("よる")).layoutInput.style.fontSize.value, 0.01f)
    }

    /**
     * Opens [line], read in [script], to study by holding [held], once its words are in. The sheet reads them away from the screen and then draws
     * the line again with a link on each word, in nodes of its own. Looked at before that, a node could be gone by the next look, which lets the
     * words in: its bounds then read as nowhere (Issue #1676).
     */
    private fun openToStudy(line: String, script: Script?, held: SemanticsNodeInteraction) {
        held.performTouchInput { longClick() }
        compose.waitForIdle()
        if (Readings.words(line, script).isEmpty()) return
        val study = hasTestTag(STUDY_LINE_TAG) or hasAnyAncestor(hasTestTag(STUDY_LINE_TAG))
        compose.waitUntilRunningMain {
            compose.onAllNodes(study and hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .any { node -> node.config[SemanticsProperties.Text].any { text -> text.getLinkAnnotations(0, text.length).isNotEmpty() } }
        }
    }

    /** The line of [parts] opened to study, with readings over it: the words under its readings, each as the sheet draws it, in order. */
    private fun studyPieces(parts: List<Ruby>, actions: ScreenActions = ScreenActions()): List<SemanticsNode> {
        val line = parts.joinToString("") { it.text }
        val reading = LineReading(parts, parts.joinToString("") { it.reading ?: it.text }, line)
        show(listOf(line), learning = Learning(script = Script.JAPANESE, readings = true, lines = listOf(reading)), actions = actions)
        openToStudy(line, Script.JAPANESE, compose.onAllNodesWithText(line, useUnmergedTree = true).onFirst())
        val readings = parts.mapNotNull { it.reading }.toSet()
        return compose.onAllNodes(hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { node -> node.config[SemanticsProperties.Text].joinToString("") !in readings }
    }

    private val SemanticsNode.shown get() = config[SemanticsProperties.Text].joinToString("")

    private companion object {
        const val BIGGER = "bigger"

        /** What a fit may cost, in texts measured: 5 and 8 for the lines measured, against about 40 walked to size by size. Never none. */
        const val FEW_MEASURES = 10
    }

    /** That [word] of a line opened to study is one piece, on one row, as wide as the sheet allows. */
    private fun keptWholeInStudy(word: String) {
        val pieces = studyPieces(listOf(Ruby("夜", "よる"), Ruby(" $word ok")))
        assertEquals(listOf("夜", " ", "$word ", "ok"), pieces.map { it.shown })
        val layout = layoutOf(pieces[2])
        assertEquals(1, layout.lineCount)
        assertNull(problem(layout))
    }

    /** Each word linked in [piece] of the study sheet, with the letters its link is over. */
    private fun linksIn(piece: SemanticsMatcher): List<Pair<String, String>> {
        val text = compose.onNode(piece, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        return text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Clickable).tag to text.substring(it.start, it.end) }
    }

    @Test
    fun eachWordInAPieceOfALineOpenToStudyIsALinkOverItsOwnLetters() {
        val looked = mutableListOf<String>()
        // Quotes and a bracket keep a word with what's around it in one piece, which starts at the quote, or holds two words.
        studyPieces(listOf(Ruby("\"Hello\" Yeah(yeah) "), Ruby("君", "きみ"), Ruby("に")), ScreenActions(onLookUpWord = { word, _ -> looked += word.text }))
        fun piece(text: String) = hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and hasText(text)
        compose.waitUntilRunningMain(5_000L) { linksIn(piece("君")).isNotEmpty() }
        assertEquals(listOf("Hello" to "Hello"), linksIn(piece("\"Hello\" ")))
        assertEquals(listOf("Yeah" to "Yeah", "yeah" to "yeah"), linksIn(piece("Yeah(yeah) ")))
        // A word that ends where a piece starts, or starts where one ends, is no link in it.
        assertEquals(listOf("君" to "君"), linksIn(piece("君")))
        assertEquals(listOf("に" to "に"), linksIn(piece("に")))
        // A word that starts inside its piece looks itself up.
        compose.onNode(piece("Yeah(yeah) "), useUnmergedTree = true).performFirstLinkClick { (it.item as LinkAnnotation.Clickable).tag == "yeah" }
        assertEquals(listOf("yeah"), looked)
    }

    /** The texts of the line opened to study, its words and the readings over them, as the sheet draws them, in order. */
    private fun studyTexts() =
        compose.onAllNodes(hasAnyAncestor(hasTestTag(STUDY_LINE_TAG)) and hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()

    /** What's wrong with how [nodes] are drawn in a [line], or null: one broken inside a word or past its row, on two rows, squeezed out, or outside the line. */
    private fun drawnWrong(nodes: List<SemanticsNode>, line: Rect): String? = nodes.firstNotNullOfOrNull { node ->
        val layout = layoutOf(node)
        val bounds = node.boundsInRoot
        problem(layout) ?: "\"${node.shown}\" on ${layout.lineCount} rows".takeIf { layout.lineCount > 1 }
            ?: "\"${node.shown}\" at $bounds, outside $line".takeIf { bounds.width <= 0f || bounds.left < line.left || bounds.right > line.right }
    }

    /**
     * Each word and reading of the line of [parts] opened to study is drawn whole, on one row, inside the line: none squeezed beside a wide one. And
     * the line is as large as that allows, a quarter sp a step: laid out as the sheet lays it out a step bigger, something isn't.
     */
    private fun eachDrawnWholeInStudy(parts: List<Ruby>) {
        val pieces = studyPieces(parts)
        assertNull(drawnWrong(studyTexts(), compose.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        val drawn = layoutOf(pieces.first()).layoutInput
        val bigger = drawn.style.copy(fontSize = (drawn.style.fontSize.value + 0.25f).sp)
        // The sheet's row: the screen, but for the sheet's sides.
        val room = with(drawn.density) { (compose.onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.size.width } - 48.dp.roundToPx()).toDp() }
        aside = {
            Box(Modifier.width(room).testTag(BIGGER)) { StudyRows(studyItems(parts), bigger, READING_SCALE, Modifier) { _, piece -> AnnotatedString(piece.text) } }
        }
        compose.waitForIdle()
        val laid = compose.onAllNodes(hasAnyAncestor(hasTestTag(BIGGER)) and hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(studyTexts().size, laid.size)
        assertNotNull("fits at ${bigger.fontSize} too", drawnWrong(laid, compose.onNode(hasTestTag(BIGGER)).fetchSemanticsNode().boundsInRoot))
    }

    @Test
    fun aWordWithALongReadingAndTheFullStopAfterItFitOneRowOfTheStudySheet() =
        eachDrawnWholeInStudy(listOf(Ruby("一生懸命", "いっしょうけんめい"), Ruby("。")))

    @Test
    fun bracketsAroundAWordWithALongReadingFitOneRowOfTheStudySheet() =
        eachDrawnWholeInStudy(listOf(Ruby("「"), Ruby("一生懸命", "いっしょうけんめい"), Ruby("」")))

    @Test
    fun aLongRunOfLongMarksInTheStudySheetWrapsRatherThanMakingTheLineSmaller() {
        val pieces = studyPieces(listOf(Ruby("夜", "よる"), Ruby("に"), Ruby("響", "ひび"), Ruby("けーーーーーーーー")))
        // The sheet's line at its own size, as its first long mark stays with the kana before it and the rest wrap.
        pieces.forEach { assertEquals(it.shown, 24f, layoutOf(it).layoutInput.style.fontSize.value, 0.01f) }
        assertTrue(pieces.any { it.shown == "けー" })
    }

    @Test
    fun aLineOpenToStudyIsFittedOnceForItsItemsStyleReadingSizeAndRoom() {
        lateinit var fitter: LineFitter
        compose.setContent { CrosstuneTheme { fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current) } }
        compose.waitForIdle()
        val style = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
        val items = studyItems(listOf(Ruby("一生懸命", "いっしょうけんめい"), Ruby("。")))
        val fitted = fitter.fit(items, style, READING_SCALE, 456)
        assertTrue("${fitted.style.fontSize}", fitted.style.fontSize < style.fontSize)
        assertSame(fitted, fitter.fit(items, style, READING_SCALE, 456))
        // A bigger reading takes more room, so the line is smaller; with room to spare, it keeps its size.
        assertTrue(fitter.fit(items, style, MAX_READING_SCALE, 456).style.fontSize < fitted.style.fontSize)
        assertEquals(StudyFit(style, items), fitter.fit(items, style, MAX_READING_SCALE, Constraints.Infinity))
    }

    @Test
    fun aForgottenFitIsWorkedOutAgain() {
        lateinit var fitter: LineFitter
        compose.setContent { CrosstuneTheme { fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current) } }
        compose.waitForIdle()
        val style = TextStyle(fontSize = 24.sp, lineHeight = 32.sp)
        val line = AnnotatedString("Moonlitwanderers tonight")
        val items = studyItems(listOf(Ruby("夜", "よる"), Ruby("に")))
        fitter.fit(line, style, 300)
        val studied = fitter.fit(items, style, READING_SCALE, 300)
        assertNotNull(fitter.fitted(line, style, 300))
        assertSame(studied, fitter.fit(items, style, READING_SCALE, 300))
        forgetFits()
        assertNull(fitter.fitted(line, style, 300))
        assertNotSame(studied, fitter.fit(items, style, READING_SCALE, 300))
    }

    @Test
    fun aLineOpenToStudyIsMeasuredAsWideAsItsWordsAreDrawnToThePixel() {
        lateinit var fitter: LineFitter
        lateinit var measurer: TextMeasurer
        lateinit var style: TextStyle
        compose.setContent {
            CrosstuneTheme {
                fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current)
                measurer = TextMeasurer(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current, 0)
                // The sheet's style, spaced so its letters aren't a whole number of pixels wide.
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = 0.1.sp)
            }
        }
        compose.waitForIdle()
        val drawn = measurer.measure("Moonlit ", style)
        assertNotEquals(0f, drawn.multiParagraph.maxIntrinsicWidth % 1f)
        // As wide as a text drawn on its own lays it out, to the pixel: in a row that wide it keeps its size, and a pixel narrower it doesn't.
        val items = listOf(listOf(Ruby("Moonlit ")))
        assertEquals(style, fitter.fit(items, style, READING_SCALE, drawn.size.width).style)
        assertTrue(fitter.fit(items, style, READING_SCALE, drawn.size.width - 1).style.fontSize < style.fontSize)
    }

    @Test
    fun anItemTooWideForARowAtAnySizeIsLaidOutAPieceAtATimeWithItsReadings() {
        // Korean with no spaces is one item, too wide for a row even at half size: its pieces wrap, each whole, with its reading over it.
        studyPieces(List(7) { Ruby("사랑해", "saranghae") })
        val texts = studyTexts()
        assertEquals(14, texts.size)
        assertNull(drawnWrong(texts, compose.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        // Laid out a piece at a time, the line needn't be any smaller.
        assertEquals(24f, layoutOf(texts[1]).layoutInput.style.fontSize.value, 0.01f)
    }

    @Test
    fun aFullStopAfterKoreanTooWideForARowEndsTheRowOfItsLastWord() {
        // Each word is too wide for a row at full size, so the line is made as small as one word fills a row: laid out on its own, the full stop
        // would start the next row.
        val pieces = studyPieces(List(7) { Ruby("사랑합니다", "saranghamnida") } + Ruby("."))
        val (word, stop) = pieces.takeLast(2).map { it.boundsInRoot }
        assertEquals(listOf("사랑합니다", "."), pieces.takeLast(2).map { it.shown })
        // On its row, after it, though the word sits lower under its reading.
        assertTrue("$stop after $word", stop.top < word.bottom && stop.bottom > word.top && stop.left >= word.right - 0.5f)
        assertNull(drawnWrong(studyTexts(), compose.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
    }

    @Test
    fun aPieceTooWideForARowAtAnySizeIsTheOnlyOneBrokenWithHyphensAtHalfItsUsualSize() {
        // The bracket closing a word read over it stays with it, but the word is too long for a row at any size: the bracket goes to the next row.
        studyPieces(listOf(Ruby("Moonlitwanderersforevermoreandeveragain", "えいご"), Ruby("」")))
        val texts = studyTexts()
        val (long, rest) = texts.partition { "Moonlit" in it.shown }
        val word = layoutOf(long.single())
        assertNull(problem(word, wideMayBreak = true))
        assertTrue(word.lineCount > 1)
        assertEquals(Hyphens.Auto, word.layoutInput.style.hyphens)
        // Half the 24 sp the sheet's line has at the usual font, as drawn at this one.
        val input = word.layoutInput
        assertEquals(12f, with(input.density) { input.style.fontSize.toDp().value }, 0.3f)
        assertNull(drawnWrong(rest, compose.onNode(hasTestTag(STUDY_LINE_TAG), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
    }

    @Test
    fun anArabicWordInALineOpenToStudyIsOnePieceNeverWrappedInside() = keptWholeInStudy("المسافرونتحتضوءالقمر")

    @Test
    fun aCyrillicWordInALineOpenToStudyIsOnePieceNeverWrappedInside() = keptWholeInStudy("Лунныестранникисегодня")

    @Test
    fun aLineIsCutIntoWholeWordsAndSingleChineseOrJapaneseCharacters() {
        // Latin with its punctuation and digits, each word with the spaces after it; spaces before any word on their own.
        assertEquals(listOf("Don't, ", "stop!  ", "42 "), wrapPieces("Don't, stop!  42 "))
        assertEquals(listOf("  ", "夜"), wrapPieces("  夜"))
        // Words of other scripts whole, with their marks.
        assertEquals(listOf("नमस्ते ", "Ελλάδα ", "שלום"), wrapPieces("नमस्ते Ελλάδα שלום"))
        // Japanese and Chinese a character at a time, each with what can't start a row: a sound mark, small kana, 、. One past the basic plane too.
        assertEquals(listOf("か\u3099", "きょ", "う、", "𠮷", "野"), wrapPieces("か\u3099きょう、𠮷野"))
        // Anything else, as emoji, on its own.
        assertEquals(listOf("🌙", "🌙 ", "moon"), wrapPieces("🌙🌙 moon"))
    }

    @Test
    fun wordsJoinedOrMarkedInsideStayOnePiece() {
        // Persian with a zero-width non-joiner, Sinhala with a zero-width joiner making its conjunct, Hebrew with a gershayim and a geresh.
        assertEquals(listOf("می\u200Cخواهم ", "ශ්\u200Dරී ", "צה״ל ", "ז׳"), wrapPieces("می\u200Cخواهم ශ්\u200Dරී צה״ל ז׳"))
        // Thai, written without spaces, between its words as the line breaker finds them, each word whole; a Latin letter with an accent made
        // of a mark; a mark that starts the line.
        assertEquals(listOf("ฉัน", "รัก", "เธอ ", "มาก"), wrapPieces("ฉันรักเธอ มาก"))
        assertEquals(listOf("Que\u0301 ", "bien"), wrapPieces("Que\u0301 bien"))
        assertEquals(listOf("\u0301abc"), wrapPieces("\u0301abc"))
    }

    @Test
    fun anEmojiMadeOfSeveralIsNeverCut() {
        // A skin tone, a family joined by zero-width joiners, flags, and hearts drawn as emoji.
        assertEquals(listOf("👍🏽", "👨\u200D👩\u200D👧\u200D👦", "🇦🇷", "🇺🇾 ", "❤\uFE0F", "❤\uFE0F"), wrapPieces("👍🏽👨\u200D👩\u200D👧\u200D👦🇦🇷🇺🇾 ❤\uFE0F❤\uFE0F"))
    }

    @Test
    fun aClosingMarkStaysWithWhatItClosesAndAnOpeningOneWithWhatItOpens() {
        assertEquals(listOf("行", "く", "よ!"), wrapPieces("行くよ!"))
        assertEquals(listOf("「夜」", "の", "（空）"), wrapPieces("「夜」の（空）"))
        assertEquals(listOf("¿Qué? ", "¡Sí! ", "« Bonjour » ", "foo ", "( bar )"), wrapPieces("¿Qué? ¡Sí! « Bonjour » foo ( bar )"))
        assertEquals(listOf("¿ Qué", "夜."), wrapPieces("¿ Qué夜."))
        // One with nothing to stay with stands alone.
        assertEquals(listOf("」", "夜", "「"), wrapPieces("」夜「"))
    }

    /** [line] as the study sheet cuts it when nothing is read over it: the text of each item, which put together give the line back. */
    private fun wrapPieces(line: String) = studyItemsOf(listOf(Ruby(line))).map { item -> item.joinToString("") { it.text } }

    /** [parts] as the study sheet lays them out, which put together give the parts back, each with its reading. */
    private fun studyItemsOf(parts: List<Ruby>) = studyItems(parts).also { items ->
        assertEquals(parts.joinToString("") { it.text }, items.flatten().joinToString("") { it.text })
        assertEquals(parts.mapNotNull { it.reading }, items.flatten().mapNotNull { it.reading })
    }

    private fun assertPieces(pieces: List<String>, line: String) = assertEquals(pieces, wrapPieces(line))

    @Test
    fun aLineIsCutOnlyWhereTheLineBreakerMayEndARow() {
        // No row ends before an opening bracket inside a word, nor inside quotes, whichever way they face.
        assertPieces(listOf("Yeah(yeah)"), "Yeah(yeah)")
        assertPieces(listOf("foo(bar) ", "baz"), "foo(bar) baz")
        assertPieces(listOf("\"Hello\" ", "君", "に"), "\"Hello\" 君に")
        assertPieces(listOf("»Hallo« ", "sagte"), "»Hallo« sagte")
        assertPieces(listOf("„Hallo“ ", "sagte"), "„Hallo“ sagte")
        assertPieces(listOf("”Hej” ", "sa"), "”Hej” sa")
        // Commas and question marks of other scripts, and what joins to a word or a number.
        assertPieces(listOf("مرحبا، ", "كيف"), "مرحبا، كيف")
        assertPieces(listOf("नमस्ते। ", "क्षत्रिय"), "नमस्ते। क्षत्रिय")
        assertPieces(listOf("Τι\u037E ", "Ναι"), "Τι\u037E Ναι")
        assertPieces(listOf("100% ", "\$5 ", "#1 ", "@you"), "100% \$5 #1 @you")

        // The same where they're beside a word read over it.
        assertEquals(listOf(listOf(Ruby("\"Hello\" ")), listOf(Ruby("君", "きみ")), listOf(Ruby("に"))), studyItemsOf(listOf(Ruby("\"Hello\" "), Ruby("君", "きみ"), Ruby("に"))))
        assertEquals(listOf(listOf(Ruby("「"), Ruby("夜", "よる"), Ruby("」!"))), studyItemsOf(listOf(Ruby("「"), Ruby("夜", "よる"), Ruby("」!"))))
    }

    @Test
    fun aRunOfOneMarkWrapsAfterTheFirstOrTheFirstTwoEllipses() {
        // A long mark sung long, or a trailing ellipsis, keeps only its first with the letter before it, and the ellipsis its first two, as it's
        // written in pairs; the rest may start a row, so a long run wraps rather than making the line smaller.
        assertPieces(listOf("けー", "ー", "ー", "ー"), "けーーーー")
        assertPieces(listOf("ー", "ー", "ー"), "ーーー")
        assertPieces(listOf("夜", "に……", "…", "…"), "夜に…………")
        assertEquals(listOf(listOf(Ruby("夜", "よる"), Ruby("ー")), listOf(Ruby("ー")), listOf(Ruby("ー"))), studyItemsOf(listOf(Ruby("夜", "よる"), Ruby("ーーー"))))
    }

    @Test
    fun whatNoJapaneseRowStartsWithStaysWithWhatsBeforeIt() {
        // Small kana and the long mark of every width and block, and the repeat mark, the middle dot, the wave dash and the ellipsis.
        assertPieces(listOf("ｶｯ", "ﾌﾟｰ"), "ｶｯﾌﾟｰ")
        assertPieces(listOf("かゕゖ", "クㇰㇱ"), "かゕゖクㇰㇱ")
        assertPieces(listOf("時々", "夜……", "ア・", "イ〜"), "時々夜……ア・イ〜")
        // Beside words read over them, too.
        assertEquals(listOf(listOf(Ruby("時", "とき"), Ruby("々", "どき"))), studyItemsOf(listOf(Ruby("時", "とき"), Ruby("々", "どき"))))
        assertEquals(listOf(listOf(Ruby("夜", "よる"), Ruby("ー…")), listOf(Ruby("空", "そら"), Ruby("ぁ"))), studyItemsOf(listOf(Ruby("夜", "よる"), Ruby("ー…"), Ruby("空", "そら"), Ruby("ぁ"))))
    }

    @Test
    fun aGraphemeIsNeverCutNorAKoreanWord() {
        // A keycap, a syllable of conjoining jamo, a Devanagari conjunct, and Korean words, kept whole as Korean wraps them, by word.
        assertPieces(listOf("a ", "1\uFE0F\u20E3 ", "b"), "a 1\uFE0F\u20E3 b")
        assertPieces(listOf("\u1100\u1161\u11A8\u1100\u1161 ", "x"), "\u1100\u1161\u11A8\u1100\u1161 x")
        assertPieces(listOf("क्षत्रिय ", "x"), "क्षत्रिय x")
        assertPieces(listOf("안녕하세요 ", "세계"), "안녕하세요 세계")
        // A Korean word read over in parts, and a Devanagari conjunct beside a word read over it.
        assertEquals(listOf(listOf(Ruby("사랑", "sarang"), Ruby("해 ", "hae")), listOf(Ruby("세계", "segye"))), studyItemsOf(listOf(Ruby("사랑", "sarang"), Ruby("해 ", "hae"), Ruby("세계", "segye"))))
        assertEquals(listOf(listOf(Ruby("夜", "よる")), listOf(Ruby("क्षत्रिय"))), studyItemsOf(listOf(Ruby("夜", "よる"), Ruby("क्षत्रिय"))))
    }

    @Test
    fun partsWithReadingsAreKeptWithTheMarksNoRowMayEndOrStartBetween() {
        // Japanese: brackets and a full stop beside a word read over it.
        val japanese = listOf(Ruby("「"), Ruby("夜", "よる"), Ruby("」の"), Ruby("空", "そら"), Ruby("。"))
        assertEquals(listOf(listOf(Ruby("「"), Ruby("夜", "よる"), Ruby("」")), listOf(Ruby("の")), listOf(Ruby("空", "そら"), Ruby("。"))), studyItemsOf(japanese))
        // Chinese, each character read on its own, and a comma after one.
        val chinese = listOf(Ruby("你", "nǐ"), Ruby("好", "hǎo"), Ruby("，"), Ruby("世", "shì"), Ruby("界", "jiè"))
        assertEquals(listOf(listOf(Ruby("你", "nǐ")), listOf(Ruby("好", "hǎo"), Ruby("，")), listOf(Ruby("世", "shì")), listOf(Ruby("界", "jiè"))), studyItemsOf(chinese))
    }

    @Test
    fun kanaAndKanjiInALineOpenToStudyStillWrapACharacterAtATime() {
        val pieces = studyPieces(listOf(Ruby("夜空", "よぞら"), Ruby("のちょっと光る、ラーメン")))
        // A mark that can't start a row stays with the character before it.
        assertEquals(listOf("夜空", "の", "ちょっ", "と", "光", "る、", "ラー", "メ", "ン"), pieces.map { it.shown })
    }

    @Test
    fun aPageLineScrolledToBeforeItsFittedAwayIsFittedAsItShows() {
        val away = QueuedAway()
        val far = "Starlitdreamersafar tonight"
        val page = List(60) { "We sail $it" } + far
        compose.setContent { CrosstuneTheme { CompositionLocalProvider(LocalFitAway provides away) { LyricsScreen(UiState(lyricsFor = song, lyrics = page.joinToString("\n")), ScreenActions()) } } }
        compose.waitForIdle()
        // Scrolled to before anything away from the screen has run.
        scrollTo(far)
        assertTrue(sizeOf(far) < 22.sp)
        assertWhole(far)
    }

    /** [state] shown in a headline font that loads once [loaded] completes, wider than the one drawn until then. */
    private fun showInALateFont(state: UiState, loaded: CompletableDeferred<Unit>) {
        val loader = object : AndroidFont.TypefaceLoader {
            override fun loadBlocking(context: Context, font: AndroidFont): Typeface = error("loaded as it's asked to be, later")
            override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface {
                loaded.await()
                return Typeface.MONOSPACE
            }
        }
        val late = FontFamily(object : AndroidFont(FontLoadingStrategy.Async, loader, FontVariation.Settings()) {
            override val weight = FontWeight.Normal
            override val style = FontStyle.Normal
        })
        compose.setContent {
            CrosstuneTheme {
                val type = MaterialTheme.typography
                MaterialTheme(MaterialTheme.colorScheme, typography = type.copy(headlineSmall = type.headlineSmall.copy(fontFamily = late))) { LyricsScreen(state, ScreenActions()) }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aLineIsFittedAgainOnceItsFontLoads() {
        val loaded = CompletableDeferred<Unit>()
        val long = "We sail on, Moonlitwanderers tonight"
        showInALateFont(UiState(lyricsFor = song, lyrics = long, lyricLines = listOf(LyricLine(1_000, long))), loaded)
        assertWhole(long)
        val before = sizeOf(long)
        loaded.complete(Unit)
        compose.waitForIdle()
        assertWhole(long)
        assertTrue("${sizeOf(long)} after $before", sizeOf(long) < before)
    }

    @Test
    fun aLineOpenToStudyIsFittedAgainOnceItsFontLoads() = studiedAgainOnceTheFontLoads(readings = false)

    @Test
    fun aLineOpenToStudyWithReadingsIsFittedAgainOnceItsFontLoads() = studiedAgainOnceTheFontLoads(readings = true)

    /** A line opened to study, with its [readings] over it or not, is made smaller once its font loads, as that's wider. */
    private fun studiedAgainOnceTheFontLoads(readings: Boolean) {
        val loaded = CompletableDeferred<Unit>()
        val parts = listOf(Ruby("夜", "よる"), Ruby(" Moonlitwanderers tonight"))
        val line = parts.joinToString("") { it.text }
        val learning = Learning(script = Script.JAPANESE, readings = readings, lines = listOf(LineReading(parts, "よる Moonlitwanderers tonight", line)))
        showInALateFont(UiState(lyricsFor = song, lyrics = line, lyricLines = listOf(LyricLine(1_000, line)), learning = learning), loaded)
        openToStudy(line, Script.JAPANESE, compose.onAllNodesWithTag(LYRIC_LINE_TAG).onFirst())
        // With readings, the line is pieces under the line's tag; without, one text with it.
        val study = hasTestTag(STUDY_LINE_TAG) or hasAnyAncestor(hasTestTag(STUDY_LINE_TAG))
        fun size() = layoutOf(compose.onAllNodes(study and hasText("Moonlitwanderers", substring = true), useUnmergedTree = true).fetchSemanticsNodes().single()).layoutInput.style.fontSize
        val before = size()
        loaded.complete(Unit)
        compose.waitForIdle()
        assertTrue("${size()} after $before", size() < before)
    }

    @Test
    fun aLineFittedInAnotherWindowIsKeptWhereItsLettersAreDrawnTheSame() {
        lateinit var fitter: LineFitter
        lateinit var other: LineFitter
        compose.setContent {
            CrosstuneTheme {
                val locales = LocalLocaleList.current
                val density = LocalDensity.current
                val direction = LocalLayoutDirection.current
                fitter = LineFitter(LocalFontFamilyResolver.current, locales, density, direction)
                // Another window's fonts, as when the phone turns: they draw the same typeface.
                other = LineFitter(createFontFamilyResolver(LocalContext.current), locales, density, direction)
            }
        }
        compose.waitForIdle()
        val text = AnnotatedString("Moonlitwanderers tonight")
        val style = TextStyle(fontSize = 22.sp, lineHeight = 28.sp)
        assertNull(other.fitted(text, style, 300))
        val fitted = fitter.fit(text, style, 300)
        assertEquals(fitted, other.fitted(text, style, 300))
    }

    /** A fitter for the screen as the theme draws it. */
    private fun themedFitter(): LineFitter {
        lateinit var fitter: LineFitter
        compose.setContent { CrosstuneTheme { fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current) } }
        compose.waitForIdle()
        return fitter
    }

    @Test
    fun hyphensBreakNoWordThatFitsARowInTheseTests() {
        // Robolectric loads Android's hyphenation patterns, but a hyphen never breaks a word that fits a row here. So the rule that a line with a word
        // too wide for any size leaves hyphens off where they'd break such a word is checked with a fake in LineFitTest, and through the fitter with
        // a layout standing in for Android's hyphens below, as no line here can show it. Once this fails, check that rule on real lines too.
        lateinit var measurer: TextMeasurer
        compose.setContent { CrosstuneTheme { measurer = rememberTextMeasurer() } }
        compose.waitForIdle()
        val lines = mapOf(
            "en" to "Unforgettable wanderers remembering extraordinary international celebrations tonight",
            "de" to "Unvergessliche Mondscheinträume verschwinden langsam hinter Sternenhimmelsbergen",
            "es" to "Inolvidablemente caminamos maravillosamente bajo constelaciones extraordinarias"
        )
        for ((language, line) in lines) {
            val style = TextStyle(fontSize = 20.sp, lineHeight = 24.sp, localeList = LocaleList(language))
            val widest = line.split(" ").maxOf { word -> measurer.measure(word, style).size.width }
            for (room in widest..900 step 5) {
                val laid = measurer.measure(line, style.copy(hyphens = Hyphens.Auto), constraints = Constraints(maxWidth = room))
                assertEquals("$language at $room px", emptyList<Int>(), brokenRuns((0 until laid.lineCount - 1).map { laid.getLineEnd(it) }, lineBreaks(line)))
            }
        }
    }

    @Test
    fun aLineWithAWordTooWideForAnySizeHasNoHyphensWhereTheyWouldBreakAWordThatFits() {
        val fitter = themedFitter()
        val text = AnnotatedString("Supercalifragilisticexpialidociousness tonight")
        val style = TextStyle(fontSize = 22.sp, lineHeight = 28.sp)
        // Only the word too wide for any size breaks, so it may break with a hyphen.
        val hyphened = fitter.fit(text, style, 300)
        assertEquals(Hyphens.Auto, hyphened.hyphens)
        forgetFits()
        // On a phone, hyphens can break a word that fits, to even the rows out: here they break "tonight" too, as a far narrower row would.
        val drawn = fitter.layOut
        fitter.layOut = { line, tried, room -> drawn(line, tried, if (tried.hyphens == Hyphens.Auto) room / 10 else room) }
        assertEquals(hyphened.copy(hyphens = Hyphens.None), fitter.fit(text, style, 300))
    }

    @Test
    fun aLineTooWideIsMeasuredAFewTimesToFindItsSize() {
        val fitter = themedFitter()
        val fitted = fitter.fit(AnnotatedString("We sail on, Moonlitwanderers tonight"), TextStyle(fontSize = 22.sp, lineHeight = 28.sp), 600)
        assertEquals(12.75.sp, fitted.fontSize)
        // Measured where its widest word would fit, guessed by how big its letters are drawn, and a step or two around it: not size by size, about
        // 40 measures from its full size. How many steps it takes about the guess hangs on the font's letters, so this allows a few.
        assertTrue("${fitter.measures} measures", fitter.measures in 1..FEW_MEASURES)
    }

    @Test
    fun aLineOpenToStudyIsMeasuredAFewTimesToFindItsSize() {
        val fitter = themedFitter()
        val items = listOf(listOf(Ruby("夜", "よる")), listOf(Ruby(" Moonlitwanderers ")), listOf(Ruby("tonight")))
        val fit = fitter.fit(items, TextStyle(fontSize = 22.sp, lineHeight = 28.sp), READING_SCALE, 600)
        assertEquals(11.75.sp, fit.style.fontSize)
        // Each text once at its full size, the one too wide at its full size again at the smallest, and it at a few sizes about where it's guessed to
        // fit: not about 46 measures, size by size.
        assertTrue("${fitter.measures} measures", fitter.measures in 1..FEW_MEASURES)
    }

    @Test
    fun aRightToLeftWordTooLongForAnySizeIsMeasuredAsWideAsItIsDrawn() {
        lateinit var fitter: LineFitter
        compose.setContent { CrosstuneTheme { fitter = LineFitter(LocalFontFamilyResolver.current, LocalLocaleList.current, LocalDensity.current, LocalLayoutDirection.current) } }
        compose.waitForIdle()
        // A Hebrew run wider than the room even at half size, read from right to left: only it breaks, so it may break with a hyphen.
        val fitted = fitter.fit(AnnotatedString("ירחירחירחירחירחירחירחירחירחירחירחירחירח שלום"), TextStyle(fontSize = 22.sp, lineHeight = 28.sp), 300)
        assertEquals(Hyphens.Auto, fitted.hyphens)
    }

    /** Scrolls the words down until [text] is all on the screen. */
    private fun scrollTo(text: String) {
        val screen = compose.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot
        repeat(80) {
            val node = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            if (node != null && node.boundsInRoot.top >= screen.top && node.boundsInRoot.bottom <= screen.bottom) return
            val words = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().maxBy { it.size.height }
            compose.runOnIdle { checkNotNull(words.config[SemanticsActions.ScrollBy].action)(0f, 300f) }
            compose.waitForIdle()
        }
        error("\"$text\" never came on the screen")
    }

    @Test
    fun theFloatingLineSungIsLitTheNextBrightensAsItComesAndTheOneBeforeIsDim() {
        val lines = listOf(LyricLine(0, "We sail on"), LyricLine(4_000, "Under paper lanterns"), LyricLine(8_000, "Hold the light"))
        var state by mutableStateOf(
            UiState(
                lyricsFor = song,
                lyricLines = lines,
                following = Following(PlaybackClock(5_000, 0, playing = false), null, false),
                linesEarlyMs = 0,
                nextLineAheadMs = 4_000,
                floating = FloatingOptions(previousLine = true)
            )
        )
        compose.setContent { CrosstuneTheme { FloatingLyrics(state, Modifier.fillMaxWidth()) } }
        compose.waitForIdle()
        fun alphaOf(text: String) = layoutOf(text).layoutInput.style.color.alpha
        assertEquals(0.7f, alphaOf("We sail on"), 0.01f)
        assertEquals(1f, alphaOf("Under paper lanterns"), 0.01f)
        assertEquals(0.9f, alphaOf("Hold the light"), 0.01f)
        // Not yet coming, it's as dim as the one before.
        state = state.copy(nextLineAheadMs = 0)
        compose.waitForIdle()
        assertEquals(0.7f, alphaOf("Hold the light"), 0.01f)
    }
}

/**
 * Where lines are fitted away from the screen in a test: nothing runs until [runAll], which runs all that was handed to it, on the test's
 * thread, so a test sees lines before they're fitted away and right after.
 */
internal class QueuedAway : CoroutineDispatcher() {
    private val queued = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(queued) { queued.addLast(block) }
    }

    /** How many runs are waiting. */
    val waiting get() = synchronized(queued) { queued.size }

    fun runAll() {
        while (true) (synchronized(queued) { queued.removeFirstOrNull() } ?: return).run()
    }
}

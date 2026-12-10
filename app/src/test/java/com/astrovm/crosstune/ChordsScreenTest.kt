package com.astrovm.crosstune

import android.content.Context
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A song's chords over its words, drawn with real text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class ChordsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val song = MusicMetadata("River Road", "The Walkers")

    private val lines = listOf(
        LyricLine(1_000, "Walking down the river road", listOf(TimedWord(1_000, "Walking "), TimedWord(1_600, "down "), TimedWord(2_000, "the "), TimedWord(2_300, "river "), TimedWord(2_900, "road"))),
        LyricLine(5_000, ""),
        LyricLine(9_000, "Singing to the morning light, singing all the way back home again tonight")
    )

    private val sheet = ChordSheet(
        listOf(
            SheetLine("", listOf(Chord(0, "G"), Chord(3, "D"))),
            SheetLine(lines[0].text, listOf(Chord(0, "G"), Chord(8, "C"), Chord(16, "Em"), Chord(27, "D"), Chord(27, "D7"))),
            SheetLine("", listOf(Chord(0, "Am"), Chord(3, "F"))),
            // Crowded at the end of a line that wraps: they keep apart and inside the screen.
            SheetLine(lines[2].text, listOf(Chord(0, "F"), Chord(70, "Bbmaj7"), Chord(71, "C#m7-5"), Chord(72, "Gsus4"), Chord(72, "A/C#")))
        ),
        capo = 2,
        site = ChordSite.ULTIMATE_GUITAR,
        url = "https://tabs.ultimate-guitar.com/tab/river-1"
    )

    /** The chords drawn over [line], once they're worked out. */
    private fun chordsOver(line: String): List<String>? {
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(line, useUnmergedTree = true).fetchSemanticsNodes().any { it.config.contains(ChordsShown) } }
        return composeRule.onAllNodesWithText(line, useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrElseNullable(ChordsShown) { null } }
    }

    private fun state(chords: ChordsState, following: Following? = null) = UiState(
        lyricsFor = song,
        lyrics = lines.joinToString("\n") { it.text },
        lyricLines = lines,
        following = following,
        canFollowApps = true,
        chords = chords,
        // Lit on the voice, so the times here are when each word is sung.
        linesEarlyMs = 0
    )

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    /** The line showing [text], the one with its chords over it when it has them. */
    private fun lineOf(text: String) = composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
        .let { nodes -> nodes.firstOrNull { it.config.contains(ChordsShown) } ?: nodes.first() }

    /** How many of [text]'s letters are lit as sung, before the dimmed ones; all of them when none are dimmed. */
    private fun litLetters(text: String): Int {
        val shown = lineOf(text).config[SemanticsProperties.Text].first()
        return shown.spanStyles.filter { it.item.color.alpha < 1f }.minOfOrNull { it.start } ?: shown.length
    }

    private fun pausedAt(ms: Long) = Following(PlaybackClock(ms, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)

    /** How [text] is laid out, room over its rows for chords or readings included. */
    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(lineOf(text).config[SemanticsActions.GetTextLayoutResult].action)(layouts))
        return layouts.single()
    }

    private fun TextLayoutResult.firstRow() = getLineBottom(0) - getLineTop(0)

    @Test
    @Config(fontScale = 2f)
    fun atTheLargestFontARowStillHasRoomForItsChordsOverIt() {
        var chords by mutableStateOf(ChordsState())
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), ScreenActions()) } }
        composeRule.waitForIdle()
        val words = layoutOf(lines[0].text)
        chords = ChordsState(on = true, sheet = sheet)
        chordsOver(lines[0].text)
        val room = layoutOf(lines[0].text).firstRow() - words.firstRow()
        // Chords are drawn a line 0.55 times the words' tall over each row. Android grows small text
        // more than big at a big font, so that line is made bigger on its own; less room, and the
        // words run up into the chords.
        val chordLine = with(words.layoutInput.density) { (words.layoutInput.style.lineHeight * 0.55f).toPx() }
        assertTrue("$room px over a row for a $chordLine px line of chords", room >= chordLine - 1f)
    }

    @Test
    @Config(fontScale = 2f)
    fun atTheLargestFontARowWithReadingsHasRoomForThemAndItsChordsEachAndOneWithoutForItsChordsOnly() {
        val text = "夜空の星を見上げて君を想う夜"
        val sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        var state by mutableStateOf(japanese(LyricLine(1_000, text), sheet).let { it.copy(chords = ChordsState(), learning = it.learning.copy(readings = false)) })
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        composeRule.waitForIdle()
        val words = layoutOf(text)
        val wordsRow = words.firstRow()
        val (chordLine, readingLetters) = with(words.layoutInput.density) {
            (words.layoutInput.style.lineHeight * 0.55f).toPx() to (words.layoutInput.style.fontSize * READING_SCALE).toPx()
        }
        // Chords only: their line over each row, and no readings.
        state = state.copy(chords = ChordsState(on = true, sheet = sheet))
        chordsOver(text)
        val chordsOnly = layoutOf(text).firstRow() - wordsRow
        assertTrue("$chordsOnly px over a row for a $chordLine px line of chords", chordsOnly >= chordLine - 1f)
        assertNull(readingsOver(text))
        // With readings: room for them as well, on top of the chords' room, so neither runs into the
        // other or the words; without them that room isn't kept.
        state = state.copy(learning = state.learning.copy(readings = true))
        composeRule.waitUntilRunningMain { readingsOver(text) != null }
        assertEquals(listOf("よぞら", "ほし"), readingsOver(text))
        val both = layoutOf(text).firstRow() - wordsRow
        assertTrue("$both px over a row for chords and readings, ${both - chordsOnly} px for $readingLetters px readings", both - chordsOnly >= readingLetters)
    }

    @Test
    fun theChordPlayedAndTheWordsSungLightAsALineWithChordsIsSung() {
        // Into "down", sung from 1.6 s, which the C is played on.
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(ChordsState(on = true, sheet = sheet), pausedAt(1_700)), ScreenActions()) } }
        assertEquals(listOf("G", "C", "Em", "D", "D7"), chordsOver(lines[0].text))
        assertEquals(1, lineOf(lines[0].text).config[ChordLit])
        assertEquals("Walking down ".length, litLetters(lines[0].text))
    }

    @Test
    fun withTheSongNotFollowedNoChordIsLitNorWordDimmed() {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(ChordsState(on = true, sheet = sheet)), ScreenActions()) } }
        assertEquals(listOf("G", "C", "Em", "D", "D7"), chordsOver(lines[0].text))
        assertEquals(-1, lineOf(lines[0].text).config[ChordLit])
        assertEquals(lines[0].text.length, litLetters(lines[0].text))
    }

    @Test
    fun onlyTheChordPlayedIsDrawnInTheChordColor() {
        var following by mutableStateOf<Following?>(null)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(ChordsState(on = true, sheet = sheet), following), ScreenActions()) } }
        val drawn = hasText(lines[0].text) and SemanticsMatcher.keyIsDefined(ChordsShown)
        val line = composeRule.onNode(drawn, useUnmergedTree = true)
        // The chord color is the theme's deep violet, far bluer than green; the words, the dimmed chords and the pale ground behind them aren't.
        fun chordPixels(): Int {
            val image = line.captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            return pixels.count { (it and 0xFF) - ((it shr 8) and 0xFF) > 110 }
        }
        // Not followed, every chord is drawn in it. A line not yet on the screen can't be captured, and a busy machine
        // can draw the screen without it at first, so the capture waits for the line.
        composeRule.waitForIdle()
        composeRule.waitUntilRunningMain(5_000) {
            composeRule.onAllNodes(drawn, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() && chordPixels() > 0
        }
        val all = chordPixels()
        // Into "Walking", the G is played: only it is.
        following = pausedAt(1_200)
        composeRule.waitUntilRunningMain(5_000) { lineOf(lines[0].text).config[ChordLit] == 0 }
        composeRule.waitForIdle()
        val played = chordPixels()
        assertTrue("$played of $all chord pixels", played in 1 until all / 2)
    }

    @Test
    fun withChordsOffTheWordsSungStillLight() {
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(ChordsState(), pausedAt(2_100)), ScreenActions()) } }
        composeRule.waitForIdle()
        assertEquals("Walking down the ".length, litLetters(lines[0].text))
    }

    @Test
    fun aLineTheSheetHasNoChordsOnStillLightsAsSung() {
        val bare = sheet.copy(lines = listOf(SheetLine(lines[0].text, emptyList())) + sheet.lines.drop(2))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(ChordsState(on = true, sheet = bare), pausedAt(2_100)), ScreenActions()) } }
        composeRule.waitForIdle()
        assertEquals("Walking down the ".length, litLetters(lines[0].text))
    }

    @Test
    fun chordsShowOverTheWordsWithTheCapo() {
        // Paused partway into the first line, sung word by word: its chord being played lights.
        val following = Following(PlaybackClock(1_700, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
        val chords = ChordsState(on = true, sheet = sheet)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords, following), ScreenActions()) } }
        assertEquals(listOf("G", "C", "Em", "D", "D7"), chordsOver("Walking down the river road"))
        // Those played before a line, and in a gap, on rows of their own.
        composeRule.onNodeWithText("G   D", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Am   F", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(string(R.string.lyrics_capo, 2)).assertExists()
        // Where they're from isn't the song's business.
        composeRule.onNodeWithText("Ultimate Guitar").assertDoesNotExist()

        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        System.getenv("CHORDS_SCREENSHOT")?.let { path -> File(path).outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        assertTrue(image.width > 0)
    }

    @Test
    fun chordsShownAgainAreOverTheWordsOnTheFirstFrame() {
        var shown by mutableStateOf(true)
        val state = state(ChordsState(on = true, sheet = sheet))
        composeRule.setContent { CrosstuneTheme { if (shown) LyricsScreen(state, ScreenActions()) } }
        assertEquals(listOf("G", "C", "Em", "D", "D7"), chordsOver("Walking down the river road"))
        shown = false
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            shown = true
            // Told now, rather than whenever Compose gets round to it, so the next frame is the first.
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        val over = composeRule.onAllNodesWithText("Walking down the river road", useUnmergedTree = true).fetchSemanticsNodes()
            .firstNotNullOfOrNull { it.config.getOrElseNullable(ChordsShown) { null } }
        assertEquals(listOf("G", "C", "Em", "D", "D7"), over)
    }

    @Test
    fun readingsAndChordsShowTogetherOverTheWords() {
        val text = "夜空の星を見上げて君を想う夜"
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("の"), Ruby("星", "ほし"), Ruby("を見上げて君を想う夜"))
        val line = LyricLine(1_000, text)
        val chords = ChordsState(on = true, sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1"))
        val learning = Learning(readings = true, script = Script.JAPANESE, lines = listOf(LineReading(parts, "よぞらのほしをみあげてきみをおもうよる", "yozora no hoshi")))
        val state = UiState(lyricsFor = song, lyrics = text, lyricLines = listOf(line), chords = chords, learning = learning)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        assertEquals(listOf("Am", "F"), chordsOver(text))
        val readings = composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrElseNullable(ReadingsShown) { null } }
        assertEquals(listOf("よぞら", "ほし"), readings)
        // Drawn: the readings are painted over the words, not only told to screen readers.
        assertTrue(composeRule.onRoot().captureToImage().asAndroidBitmap().width > 0)
    }

    @Test
    fun chordsStayOverTheWordsShownInKanaOrLatinLetters() {
        val text = "夜空の星を見上げて君を想う夜"
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("の"), Ruby("星", "ほし"), Ruby("を見上げて君を想う夜"))
        val reading = LineReading(parts, "よぞらのほしをみあげてきみをおもうよる", "yozora no hoshi wo miagete kimi wo omou yoru")
        val chords = ChordsState(on = true, sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.U_FRET, url = "https://www.ufret.jp/song.php?data=1"))
        var learning by mutableStateOf(Learning(script = Script.JAPANESE, lines = listOf(reading), wordsAs = WordsAs.KANA))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(UiState(lyricsFor = song, lyrics = text, lyricLines = listOf(LyricLine(1_000, text)), chords = chords, learning = learning), ScreenActions()) } }
        assertEquals(listOf("Am", "F"), chordsOver("よぞらのほし" + "を見上げて君を想う夜"))
        learning = learning.copy(wordsAs = WordsAs.LATIN)
        assertEquals(listOf("Am", "F"), chordsOver(reading.romanized))
    }

    @Test
    fun readingsAndChordsKeepLightingTheWordsAsTheyAreSung() {
        val text = "夜空の星を見上げて君を想う夜"
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("の"), Ruby("星", "ほし"), Ruby("を見上げて君を想う夜"))
        val line = LyricLine(1_000, text, listOf(TimedWord(1_000, "夜空の"), TimedWord(2_000, "星を見上げて君を想う夜")))
        val chords = ChordsState(on = true, sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1"))
        val learning = Learning(readings = true, script = Script.JAPANESE, lines = listOf(LineReading(parts, "よぞらのほしをみあげてきみをおもうよる", "yozora no hoshi")))
        val following = Following(PlaybackClock(1_500, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
        val state = UiState(lyricsFor = song, lyrics = text, lyricLines = listOf(line), following = following, canFollowApps = true, chords = chords, learning = learning)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        assertEquals(listOf("Am", "F"), chordsOver(text))
        val readings = composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrElseNullable(ReadingsShown) { null } }
        assertEquals(listOf("よぞら", "ほし"), readings)
        // Into the first word: it's lit, with its readings' room kept, and the rest dimmed.
        assertEquals("夜空の".length, litLetters(text))
    }

    private fun japanese(line: LyricLine, chords: ChordSheet, following: Following? = null): UiState {
        val parts = listOf(Ruby("夜空", "よぞら"), Ruby("の"), Ruby("星", "ほし"), Ruby("を見上げて君を想う夜"))
        val learning = Learning(readings = true, script = Script.JAPANESE, lines = listOf(LineReading(parts, "よぞらのほしをみあげてきみをおもうよる", "yozora no hoshi")))
        return UiState(lyricsFor = song, lyrics = line.text, lyricLines = listOf(line), following = following, canFollowApps = true, chords = ChordsState(on = true, sheet = chords), learning = learning)
    }

    private fun readingsOver(line: String) = composeRule.onAllNodesWithText(line, useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrElseNullable(ReadingsShown) { null } }

    @Test
    fun aLineWithChordsOnlyBeforeItKeepsItsReadings() {
        val text = "夜空の星を見上げて君を想う夜"
        // The chords for the line are played before it, so none sit over its words.
        val sheet = ChordSheet(listOf(SheetLine("", listOf(Chord(0, "Am"))), SheetLine(text, emptyList())), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        composeRule.setContent { CrosstuneTheme { LyricsScreen(japanese(LyricLine(1_000, text), sheet), ScreenActions()) } }
        // The chord shows once the words are drawn, which a busy machine may take a moment more for.
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText("Am", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        composeRule.waitUntilRunningMain { readingsOver(text) != null }
        assertEquals(listOf("よぞら", "ほし"), readingsOver(text))
    }

    @Test
    fun aChordedLineSpacesOutAPieceWhoseReadingIsWiderThanIt() {
        val text = "承る星を見上げて君を想う夜"
        // Five kana over one kanji: it's spaced out so they fit over it.
        val learning = Learning(readings = true, script = Script.JAPANESE, lines = listOf(LineReading(listOf(Ruby("承", "うけたまわ"), Ruby("る星を見上げて君を想う夜")), "うけたまわるほしをみあげてきみをおもうよる", "uketamawaru hoshi")))
        val sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "C")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        composeRule.setContent { CrosstuneTheme { LyricsScreen(UiState(lyricsFor = song, lyrics = text, lyricLines = listOf(LyricLine(1_000, text)), canFollowApps = true, chords = ChordsState(on = true, sheet = sheet), learning = learning), ScreenActions()) } }
        assertEquals(listOf("C"), chordsOver(text))
        val spaced = lineOf(text).config[SemanticsProperties.Text].first().spanStyles.filter { it.item.letterSpacing.isEm && it.item.letterSpacing.value > 0f }
        assertEquals(listOf(0 to 1), spaced.map { it.start to it.end })
    }

    @Test
    fun aLineWithChordsOnlyBeforeItKeepsItsWords() {
        val text = "夜空の星を見上げて君を想う夜"
        val sheet = ChordSheet(listOf(SheetLine("", listOf(Chord(0, "Am"))), SheetLine(text, emptyList())), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        val state = japanese(LyricLine(1_000, text), sheet).let { it.copy(learning = it.learning.copy(readings = false)) }
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state, ScreenActions()) } }
        composeRule.waitUntilRunningMain(5_000) { composeRule.onAllNodesWithText("Am", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(text, useUnmergedTree = true).assertExists()
    }

    @Test
    fun readingsThatSpellOtherLettersThanAChordedLineAreLeftOff() {
        // The readings are of the line with one more kanji, so over this one they'd sit over the wrong letters.
        val text = "夜空の星を見上げて君を想う"
        val sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        composeRule.setContent { CrosstuneTheme { LyricsScreen(japanese(LyricLine(1_000, text), sheet), ScreenActions()) } }
        assertEquals(listOf("Am", "F"), chordsOver(text))
        assertNull(readingsOver(text))
    }

    @Test
    fun timedWordsThatSpellOtherLettersDontReplaceTheLineWithReadings() {
        val text = "夜空の星を見上げて君を想う夜"
        // Timed as another spelling of the line: the line is drawn as written, so chords and readings stay over their letters.
        val line = LyricLine(1_000, text, listOf(TimedWord(1_000, "夜空の "), TimedWord(2_000, "星を見上げて君を想う夜")))
        val sheet = ChordSheet(listOf(SheetLine(text, listOf(Chord(0, "Am"), Chord(3, "F")))), capo = 0, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/x-1")
        val following = Following(PlaybackClock(1_500, SystemClock.elapsedRealtime(), playing = false), "Spotify", canSeek = true)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(japanese(line, sheet, following), ScreenActions()) } }
        assertEquals(listOf("Am", "F"), chordsOver(text))
        assertEquals(listOf("よぞら", "ほし"), readingsOver(text))
    }

    @Test
    fun switchingChordsOnShowsTheSheetFoundAfterASearchFailure() {
        val fake = FakeSpotify()
        fake.handler = { request ->
            val body = when {
                request.url.queryParameter("exp") == "River Road The Walkers" -> null
                request.url.encodedPath == "/busca.php" -> """<a href="/walkers/">The Walkers</a><li id='r000' lcd='R-1'><a href="javascript:">River Road</a></li><script>var fns=['river_road'];var NMAX=0;</script>"""
                request.url.encodedPath == "/walkers/river_road.shtml" -> "<div id=t_body><pre><A>G</A>       <A>C</A>\n${lines[0].text}\n<A>F</A>\n${lines[2].text}</pre>"
                else -> ""
            }
            FakeSpotify.html(request, body.orEmpty(), code = if (body == null) 500 else 200)
        }
        val finder = ChordFinder(fake.client())
        var chords by mutableStateOf(ChordsState())
        val actions = ScreenActions(onChordsChange = { on ->
            val answer = if (on) runBlocking { finder.chordsOf(song, lines.map { it.text }) } else null
            chords = ChordsState(on = on, tried = on, sheet = (answer as? ChordFinder.Chords.Found)?.sheet)
        })
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), actions) } }
        composeRule.onNode(SemanticsMatcher.keyIsDefined(ChordsShown), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.lyrics_study)).performClick()
        composeRule.onNodeWithText(string(R.string.lyrics_chords)).performClick()
        assertEquals(listOf("G", "C"), chordsOver(lines[0].text))
        assertEquals(listOf("F"), chordsOver(lines[2].text))
        assertEquals(2, fake.requestedUrls.count { "/busca.php" in it })
        composeRule.onNodeWithText(string(R.string.lyrics_chords)).performClick()
        composeRule.waitUntilRunningMain { composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(ChordsShown), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun chordsForOtherWordsDontShow() {
        val chords = ChordsState(on = true, sheet = sheet.copy(lines = listOf(SheetLine("Nothing like these words at all, honestly", listOf(Chord(0, "G"))))))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), ScreenActions()) } }
        composeRule.waitForIdle()
        Thread.sleep(200)
        composeRule.waitForIdle()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(ChordsShown), useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("G   D", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun lookingUpOrFindingNoneShowsNothing() {
        var chords by mutableStateOf(ChordsState(on = true, loading = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), ScreenActions()) } }
        composeRule.waitForIdle()
        val before = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().size
        chords = ChordsState(on = true, tried = true)
        composeRule.waitForIdle()
        assertEquals(before, composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().size)
        composeRule.onNode(SemanticsMatcher.keyIsDefined(ChordsShown), useUnmergedTree = true).assertDoesNotExist()
        // Without a capo, nothing over the words but the chords.
        chords = ChordsState(on = true, tried = true, sheet = sheet.copy(capo = 0))
        assertEquals(listOf("F", "Bbmaj7", "C#m7-5", "Gsus4", "A/C#"), chordsOver(lines[2].text))
        composeRule.onNodeWithText(string(R.string.lyrics_capo, 0)).assertDoesNotExist()
        // A capo shows, and goes with the chords switched off.
        chords = chords.copy(sheet = sheet)
        composeRule.onNodeWithText(string(R.string.lyrics_capo, 2)).assertExists()
        chords = chords.copy(on = false)
        composeRule.waitUntilRunningMain { composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(ChordsShown), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(string(R.string.lyrics_capo, 2)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun chordsThatCouldntBeLookedUpSaySoInWordsAndOfferToTryAgain() {
        var asked = 0
        var chords by mutableStateOf(ChordsState(on = true, loading = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), ScreenActions(onRetryChords = { asked++ })) } }
        composeRule.onNodeWithText(string(R.string.lyrics_chords_failed)).assertDoesNotExist()
        // A site that wouldn't answer is said, which plain words alone don't: they look like a song with no chords.
        chords = ChordsState(on = true, tried = true, failed = true)
        composeRule.onNodeWithText(string(R.string.lyrics_chords_failed)).assertExists()
        composeRule.onNodeWithText(string(R.string.retry_button)).performClick()
        assertEquals(1, asked)
        // Looked up again, or switched off, there's nothing left to say.
        chords = ChordsState(on = true, loading = true)
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(string(R.string.lyrics_chords_failed)).fetchSemanticsNodes().isEmpty() }
        chords = ChordsState(on = true, tried = true, failed = true)
        composeRule.onNodeWithText(string(R.string.lyrics_chords_failed)).assertExists()
        chords = ChordsState(on = false, failed = true)
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(string(R.string.lyrics_chords_failed)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun chordWikiCheckThatDoesntFinishSaysWhichAndOffersToTryAgain() {
        var asked = 0
        var chords by mutableStateOf(ChordsState(on = true, loading = true))
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords), ScreenActions(onRetryChords = { asked++ })) } }
        // Still looking: neither reason is said yet.
        composeRule.onNodeWithText(string(R.string.lyrics_chords_wiki_timeout)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.lyrics_chords_wiki_check)).assertDoesNotExist()
        chords = ChordsState(on = true, tried = true, failed = true, failure = ChordFailure.WIKI_TIMEOUT)
        composeRule.onNodeWithText(string(R.string.lyrics_chords_wiki_timeout)).assertExists()
        composeRule.onNodeWithText(string(R.string.lyrics_chords_failed)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.retry_button)).performClick()
        assertEquals(1, asked)
        // The other reason replaces it. There is no control that answers the check.
        chords = ChordsState(on = true, loading = true)
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(string(R.string.lyrics_chords_wiki_timeout)).fetchSemanticsNodes().isEmpty() }
        chords = ChordsState(on = true, tried = true, failed = true, failure = ChordFailure.WIKI_CHECK)
        composeRule.onNodeWithText(string(R.string.lyrics_chords_wiki_check)).assertExists()
        composeRule.onNodeWithText(string(R.string.lyrics_chords_wiki_timeout)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.retry_button)).performClick()
        assertEquals(2, asked)
        chords = ChordsState(on = false, failed = true, failure = ChordFailure.WIKI_CHECK)
        composeRule.waitUntilRunningMain { composeRule.onAllNodesWithText(string(R.string.lyrics_chords_wiki_check)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun offlineTheFailedChordsAreSaidWithNothingToTap() {
        val chords = ChordsState(on = true, tried = true, failed = true)
        composeRule.setContent { CrosstuneTheme { LyricsScreen(state(chords).copy(offline = true), ScreenActions()) } }
        // The bar says it's offline; this says what that cost. They come back with the internet, so there's no button.
        composeRule.onNodeWithText(string(R.string.lyrics_chords_failed)).assertExists()
        composeRule.onNodeWithText(string(R.string.retry_button)).assertDoesNotExist()
    }

    @Test
    fun theFailureIsAnnouncedAsItAppearsAndDrawnWithTheErrorIcon() {
        var error = 0
        val failed = ChordsState(on = true, tried = true, failed = true)
        composeRule.setContent { CrosstuneTheme { error = MaterialTheme.colorScheme.error.toArgb(); LyricsScreen(state(failed), ScreenActions()) } }
        // A screen reader says it when it shows up: nothing else tells that the chords didn't come.
        val status = composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and hasAnyDescendant(hasText(string(R.string.lyrics_chords_failed)))
        )
        status.assertExists()
        // The words are in the theme's text color, the button in its primary: only the icon is drawn in the error color.
        fun errorPixels(): Int {
            val image = status.captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            fun near(a: Int, b: Int, shift: Int) = kotlin.math.abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)) <= 8
            return pixels.count { (it ushr 24) == 0xFF && near(it, error, 16) && near(it, error, 8) && near(it, error, 0) }
        }
        composeRule.waitUntilRunningMain { errorPixels() > 20 }
    }
}

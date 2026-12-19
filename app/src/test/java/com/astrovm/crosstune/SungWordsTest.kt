package com.astrovm.crosstune

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

/** Hearing the words sung, and how far they are from the timed words. Robolectric for SharedPreferences. */
@RunWith(RobolectricTestRunner::class)
class SungWordsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("sung-test", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
    }

    @Test
    fun theSoundTheModelTellsOfIsntAVoice() {
        fun sung(vararg words: String) = Sung(0, words.mapIndexed { at, text -> HeardWord(text, at * 100L) })
        assertNull(sung("[MUSIC]").voiceAtMs)
        assertNull(sung("(upbeat", "music)", "♪").voiceAtMs)
        assertNull(sung("[BLANK_AUDIO]", "(rock").voiceAtMs)
        assertEquals(100L, sung("♪", "Every", "time", "♪").voiceAtMs)
        assertEquals(200L, sung("(rock", "music)", "Every").voiceAtMs)
        assertEquals(0L, sung("[Music]Every", "time").voiceAtMs)
        assertEquals(100L, sung("(rock", "music)Every", "time").voiceAtMs)
        assertNull(sung("[Music](applause)", "♪").voiceAtMs)
        assertEquals(100L, sung("[Music][slow", "drums]Every").voiceAtMs)
        assertEquals(100L, sung("[Music", "]Every", "time").voiceAtMs)
    }

    @Test
    fun wordsHeardAreReadFromWhatWhisperGives() {
        val bytes = "0\tFirst\n320\t Oh,\n820\tshow\n-1\tlost\nnot a time\tskipped\n900\t \n1200\tcorazón\n".toByteArray()
        assertEquals(listOf(HeardWord("First", 0), HeardWord("Oh,", 320), HeardWord("show", 820), HeardWord("corazón", 1200)), HeardWords.parse(bytes))
        assertEquals(emptyList<HeardWord>(), HeardWords.parse(ByteArray(0)))
    }

    /** [lines] timed a line at a time, from [startMs], [gapMs] apart. */
    private fun timed(vararg lines: String, startMs: Long = 0, gapMs: Long = 3_000) =
        lines.mapIndexed { index, text -> LyricLine(startMs + index * gapMs, text) }

    /** Each line's words heard sung, from the song's start, [shiftMs] later than [lines] have them, a little late as whisper.cpp hears them. */
    private fun heard(lines: List<LyricLine>, shiftMs: Long, wordMs: Long = 250) = Sung(0, lines.flatMap { line ->
        line.text.split(' ').mapIndexed { index, word -> HeardWord(word, line.timeMs + shiftMs + SungAlignment.HEARD_LATE_MS + index * wordMs) }
    })

    private val song = timed("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "Hold the morning light", "Dancing on the water", "Never let it go")

    /** Where the song is a moment into what was heard: here, the same, heard from its start. */
    private val fromTheStart: (Long) -> Long = { it }

    @Test
    fun wordsSungEarlierOrLaterThanTimedSayByHowMuch() {
        assertEquals(-1_300L, SungAlignment.shiftMs(heard(song, -1_300), fromTheStart, song))
        assertEquals(800L, SungAlignment.shiftMs(heard(song, 800), fromTheStart, song))
        assertEquals(0L, SungAlignment.shiftMs(heard(song, 0), fromTheStart, song))
        // Heard while the song was elsewhere, where it was is what counts.
        val later = Sung(5_000, heard(song, 800).words)
        assertEquals(800L, SungAlignment.shiftMs(later, { it - 5_000 }, song))
    }

    @Test
    fun linesNotTimedYetDontSayHowFarOffTheWordsAre() {
        // A timing sheet placed only the last four lines; the others, heard all the same, have no time to be off from.
        val untimed = song.mapIndexed { i, line -> if (i < 2) line.copy(timeMs = LyricLine.UNMATCHED_CUE) else line }
        assertEquals(800L, SungAlignment.shiftMs(heard(song, 800), fromTheStart, untimed))
        // Heard singing only lines it couldn't place, there's nothing to tell by, near or far.
        val placedLast = song.mapIndexed { i, line -> if (i < 4) line.copy(timeMs = LyricLine.UNMATCHED_CUE) else line }
        assertNull(SungAlignment.shiftMs(heard(song.take(4), 800), fromTheStart, placedLast))
    }

    @Test
    fun singingHeardWithNoLineToldWhereStartsAtATimedLine() {
        // A timing sheet couldn't place the first line or the last.
        val lines = listOf(LyricLine(LyricLine.UNMATCHED_CUE, ""), LyricLine(3_000, "Blue"), LyricLine(6_000, "Green"), LyricLine(LyricLine.UNMATCHED_CUE, "Red"))
        assertEquals(1, SungAlignment.firstSungFrom(lines, 500, 0))
        assertEquals(2, SungAlignment.firstSungFrom(lines, 500, 4_000))
        // A line sung just as it's picked up is the first.
        assertEquals(1, SungAlignment.firstSungFrom(lines, 500, 3_500))
        // Picked up as the last timed line is sung, it's that line: none timed starts after, and the first has no time.
        assertEquals(2, SungAlignment.firstSungFrom(lines, 500, 7_000))
        assertEquals(-1, SungAlignment.firstSungFrom(listOf(lines[0], lines[3]), 500, 0))
        // With every line timed, the very first can be the one sung.
        assertEquals(0, SungAlignment.firstSungFrom(lines.subList(1, 3), 500, 0))
    }

    @Test
    fun aLineAsFarFromTheWordsHeardAsALineMayBeIsStillPlaced() {
        val line = listOf(LyricLine(10_000, "Under moon", words = listOf(TimedWord(10_000, "Under"), TimedWord(10_300, "moon"))))
        // Both words heard at 12 s: a second off is as far as a line goes, before them or after.
        val late = SungAlignment.HEARD_LATE_MS
        val sung = Sung(0, listOf(HeardWord("Under", 12_000 + late), HeardWord("moon", 12_000 + late)))
        assertEquals(mapOf(0 to 12_000L), SungAlignment.linesMs(sung, fromTheStart, line, 1_000))
        assertEquals(mapOf(0 to 12_000L), SungAlignment.linesMs(sung, fromTheStart, line, 3_000))
    }

    @Test
    fun wordsAreMatchedHoweverTheyreWrittenOrHeard() {
        val written = timed("¡Corazón, sí!", "Él no sabe", "Dímelo ya", "Qué será", "Mañana es hoy", "Ven aquí")
        val heardAs = listOf("corazon", "Si.", "el", "No", "SABE", "dimelo", "ya", "que", "sera", "manana", "es", "hoy", "ven", "aqui")
        val sung = Sung(0, heard(written, 1_000).words.zip(heardAs) { word, text -> word.copy(text = text) })
        assertEquals(1_000L, SungAlignment.shiftMs(sung, fromTheStart, written))
    }

    @Test
    fun differentSyllablesAreNotMatchedByTheirSharedLetters() {
        val written = timed("가나마바사자차카타파하", "고노모보소조초코토포호", "구누무부수주추쿠투푸후")
        val sung = heard(timed("거너머버서저처커터퍼허", "기니미비시지치키티피히", "그느므브스즈츠크트프흐"), 1_000)
        assertNull(SungAlignment.shiftMs(sung, fromTheStart, written))
    }

    @Test
    fun aDistinctLongPhraseCanPlaceASparseLineWithoutWaitingForThreeLines() {
        val written = timed("夜空の星を数える", "明るい朝が来た", "静かな川を渡る", gapMs = 10_000)
        val sung = Sung(0, listOf(HeardWord("夜空の", 1_000 + SungAlignment.HEARD_LATE_MS), HeardWord("星を数える", 1_400 + SungAlignment.HEARD_LATE_MS)))
        assertEquals(1_000L, SungAlignment.shiftMs(sung, fromTheStart, written))
        val misheard = sung.copy(words = sung.words.mapIndexed { index, word -> if (index == 0) word.copy(text = "朝空の") else word })
        assertEquals(1_000L, SungAlignment.shiftMs(misheard, fromTheStart, written))
        val clipped = sung.copy(words = sung.words.mapIndexed { index, word -> if (index == 0) word.copy(text = "空の") else word })
        assertNull(SungAlignment.shiftMs(clipped, fromTheStart, written))
    }

    private val SPARSE_SHIFT_MS = 1_000L

    /** Three lines no word of which is in another, ten seconds apart, the second with the [second] words given. */
    private fun sparse(second: List<TimedWord> = emptyList()) = listOf(
        LyricLine(20_000, "november oscar papa quebec romeo"),
        LyricLine(30_000, "alpha bravo charlie delta echo foxtrot golf".takeIf { second.isEmpty() } ?: second.joinToString(" ") { it.text }, second),
        LyricLine(40_000, "hotel india juliet kilo lima"),
    )

    private fun sparseHeard(vararg words: Pair<String, Long>) = Sung(0, words.map { (text, at) -> HeardWord(text, at) })

    /** When a word's heard if the line at 30 seconds is sung [SPARSE_SHIFT_MS] late, as it's heard a little late. */
    private fun sparseAt(ms: Long) = ms + SPARSE_SHIFT_MS + SungAlignment.HEARD_LATE_MS

    @Test
    fun aDistinctLineWellIntoTheSongIsPlacedByTheWordsHeardInPlaceOfItsFirst() {
        // Two words misheard, as many as may be: where they're heard is where the line starts.
        val misheard = sparseHeard("xray yankee" to sparseAt(30_000), "charlie delta echo foxtrot golf" to sparseAt(30_400))
        assertEquals(SPARSE_SHIFT_MS, SungAlignment.shiftMs(misheard, fromTheStart, sparse()))
    }

    @Test
    fun aDistinctLinesFirstWordsHeardASecondApartArentOneAfterTheOther() {
        fun heardApart(ms: Long) = sparseHeard("xray" to sparseAt(30_000), "bravo" to sparseAt(30_100), "charlie delta echo foxtrot golf" to sparseAt(30_100 + ms))
        assertEquals(SPARSE_SHIFT_MS, SungAlignment.shiftMs(heardApart(999), fromTheStart, sparse()))
        assertNull(SungAlignment.shiftMs(heardApart(1_000), fromTheStart, sparse()))
    }

    @Test
    fun aDistinctLineTimedWordByWordIsPlacedByTheWordsThatAgree() {
        val words = sparse(listOf(TimedWord(30_000, "alpha bravo charlie"), TimedWord(31_500, "delta echo")))
        // Its words too far apart for the first two to say where it starts, so the times of its words are all there is.
        fun heardWith(lastLateMs: Long) = sparseHeard("alpha" to sparseAt(30_000), "bravo charlie" to sparseAt(31_100), "delta echo" to sparseAt(31_500 + lastLateMs))
        assertEquals(SPARSE_SHIFT_MS, SungAlignment.shiftMs(heardWith(0), fromTheStart, words))
        // One word says one thing and the other another: no most of them agree.
        assertNull(SungAlignment.shiftMs(heardWith(1_500), fromTheStart, words))
    }

    @Test
    fun twoDistinctLinesPlaceTheSongOnlyWhenTheyAgree() {
        val two = listOf(LyricLine(30_000, "alpha bravo charlie delta echo"), LyricLine(40_000, "foxtrot golf hotel india juliet"))
        fun heardWith(secondLateMs: Long) = sparseHeard("alpha bravo charlie delta echo" to sparseAt(30_000), "foxtrot golf hotel india juliet" to sparseAt(40_000 + secondLateMs))
        assertEquals(SPARSE_SHIFT_MS, SungAlignment.shiftMs(heardWith(0), fromTheStart, two))
        assertNull(SungAlignment.shiftMs(heardWith(1_600), fromTheStart, two))
    }

    @Test
    fun aLineCanBePlacedAloneWithEnoughWordsThatArentMostlyInAnother() {
        fun alone(line: String, other: String) = LyricLine(0, line).let { SungAlignment.canPlaceAlone(it, listOf(it, LyricLine(9_000, other))) }
        assertTrue(alone("alpha bravo charlie delta echo", "foxtrot golf"))
        assertFalse(alone("alpha bravo charlie delta", "foxtrot golf"))
        assertFalse(alone("alpha bravo charlie delta echo", "alpha bravo charlie delta echo"))
        assertTrue(alone("go go go go go", "stay"))
        // Half of its words in another line is too many, and less isn't.
        assertFalse(alone("alpha bravo charlie delta echo foxtrot", "alpha bravo charlie golf"))
        assertTrue(alone("alpha bravo charlie delta echo foxtrot", "alpha bravo golf hotel"))
    }

    @Test
    fun unspacedLyricsMatchSingingSplitElsewhere() {
        val lines = timed("夜の海を歩く", "朝の光が見える", "君の声を探す")
        val sung = Sung(0, listOf(
            HeardWord("夜の", 1_000 + SungAlignment.HEARD_LATE_MS),
            HeardWord("海を歩く", 1_600 + SungAlignment.HEARD_LATE_MS),
            HeardWord("朝の光が", 4_000 + SungAlignment.HEARD_LATE_MS),
            HeardWord("見える", 4_800 + SungAlignment.HEARD_LATE_MS),
            HeardWord("君の声", 7_000 + SungAlignment.HEARD_LATE_MS),
            HeardWord("を探す", 7_600 + SungAlignment.HEARD_LATE_MS)
        ))
        assertEquals(1_000L, SungAlignment.shiftMs(sung, fromTheStart, lines))
        assertEquals(mapOf(0 to 1_000L, 1 to 4_000L, 2 to 7_000L), SungAlignment.linesMs(sung, fromTheStart, lines, 1_000))
    }

    @Test
    fun aPhraseHeardAcrossLinesCanPlaceThemEvenWithTheirFirstSyllablesMissing() {
        // Only four syllables of each line match. The first, the only one with a written time, is misheard each time.
        val lines = timed("春あいうえ", "夏かきくけ", "秋さしすせ", "冬", startMs = 1_000, gapMs = 1_400)
        val phrase = HeardWord("らあいうえりかきくけるさしすせ", 1_000 + SungAlignment.HEARD_LATE_MS)
        // Sung at 280 ms a syllable, guessed at 224 ms. The middle guess is three syllables in.
        assertEquals(168L, SungAlignment.shiftMs(Sung(0, listOf(phrase)), fromTheStart, lines))
        val intro = listOf(HeardWord("声", 0), HeardWord("(upbeat", 400), HeardWord("music)", 800))
        assertEquals(168L, SungAlignment.shiftMs(Sung(0, intro + phrase), fromTheStart, lines))
        // The model sometimes puts the cue and the first phrase in the same word.
        val afterMusic = phrase.copy(text = "[音楽]" + phrase.text)
        assertEquals(168L, SungAlignment.shiftMs(Sung(0, listOf(afterMusic)), fromTheStart, lines))
        val afterIntro = listOf(HeardWord("[upbeat", 0), phrase.copy(text = "music]" + phrase.text))
        assertEquals(168L, SungAlignment.shiftMs(Sung(0, afterIntro), fromTheStart, lines))
        val echo = phrase.copy(text = "(らあいうえ)" + phrase.text.drop(5))
        assertEquals(168L, SungAlignment.shiftMs(Sung(0, listOf(echo)), fromTheStart, lines))
    }

    @Test
    fun aPhraseOnEitherSideOfTheMusicCannotSupplyHalfALineEach() {
        val lines = listOf(
            LyricLine(1_000, "春あいうえ"), LyricLine(2_400, "夏かきくけ"), LyricLine(3_800, "間"),
            LyricLine(8_800, "秋さしすせ"), LyricLine(10_200, "冬")
        )
        // The only matches for the second line are か before the rest and け after it.
        for (cue in listOf("[Music]", "♪", "(upbeat music)")) {
            val sung = Sung(0, listOf(HeardWord("らあいうえりかぬ", 2_400), HeardWord(cue, 4_640), HeardWord("ぬけるさしすせ", 9_640)))
            assertNull(cue, SungAlignment.shiftMs(sung, fromTheStart, lines))
            assertFalse(cue, 1 in SungAlignment.linesMs(sung, fromTheStart, lines, 1_112L))
        }
    }

    @Test
    fun aWholeLineShiftCannotBorrowTheWordBeforeABreak() {
        val lines = listOf(LyricLine(8_000, "Under the stars we go home"))
        val rest = listOf(
            HeardWord("the", 8_700), HeardWord("stars", 9_000), HeardWord("we", 9_300),
            HeardWord("go", 9_600), HeardWord("home", 9_900)
        )
        val afterMusic = Sung(0, listOf(HeardWord("Night", 2_400), HeardWord("[Music]", 2_900)) + rest)
        assertNull(SungAlignment.shiftMs(afterMusic, fromTheStart, lines))
        assertEquals(mapOf(0 to 8_000L), SungAlignment.linesMs(afterMusic, fromTheStart, lines, 0))
        val samePhrase = Sung(0, listOf(HeardWord("Other", 8_400)) + rest)
        assertEquals(0L, SungAlignment.shiftMs(samePhrase, fromTheStart, lines))
    }

    @Test
    fun theLastWordBeforeMusicCannotStandInForTheFirstOneAfterIt() {
        val lines = listOf(LyricLine(2_000, "Under the stars"))
        val sung = Sung(0, listOf(
            HeardWord("Night", 1_850), HeardWord("[Music]", 2_000),
            HeardWord("the", 2_800), HeardWord("stars", 3_100)
        ))
        // The pair confirms the line. Only the written time tells where it starts.
        assertEquals(mapOf(0 to 2_000L), SungAlignment.linesMs(sung, fromTheStart, lines, 0))
    }

    @Test
    fun thePhraseMustAgreeWithTheShiftWhereItReachesTheNextLine() {
        val first = HeardWord("らあいうえりかきくけ", SungAlignment.HEARD_LATE_MS)
        val sung = Sung(0, listOf(first, HeardWord("るさしすせ", first.atMs + 2_800)))
        fun shift(secondMs: Long): Long? {
            val lines = listOf(LyricLine(0, "春あいうえ"), LyricLine(secondMs, "夏かきくけ"), LyricLine(3_100, "秋さしすせ"), LyricLine(4_000, "冬"))
            return SungAlignment.shiftMs(sung, fromTheStart, lines)
        }
        // The first match on line two is 664 ms early, just within 500 ms of the 164 ms the others tell.
        assertEquals(-164L, shift(2_200))
        assertNull(shift(2_202))
    }

    @Test
    fun aRestBetweenPhrasesLeavesTheGuessedSyllablesAtTheirWordStarts() {
        // Each phrase ends with the last three syllables of a line. At 176 ms per written syllable, their middle
        // is 2,288 ms in. Spreading them till the next word would put them in the next line.
        val lead = "夜".repeat(12)
        val lines = timed(lead + "あいう", lead + "かきく", lead + "さしす", "冬", gapMs = 3_300)
        val words = listOf("ぬぬぬぬあいう", "ぬぬぬぬかきく", "ぬぬぬぬさしす").mapIndexed { i, text ->
            HeardWord(text, i * 3_300L + 2_288 + SungAlignment.HEARD_LATE_MS)
        }
        assertEquals(0L, SungAlignment.shiftMs(Sung(0, words), fromTheStart, lines))

        // Even the first syllable of the next line heard with the last phrase leaves the other starts in agreement.
        val across = words.dropLast(1) + words.last().copy(text = words.last().text + "冬")
        assertEquals(0L, SungAlignment.shiftMs(Sung(0, across), fromTheStart, lines))

        // Now the starts disagree. Separate words heard together and a short word with no
        // syllable times give no reason to spread the earlier phrases across their rests.
        val later = words.mapIndexed { i, word -> word.copy(atMs = word.atMs + i * 500L) }
        val after = later.last().atMs + 1_960
        val more = lines + LyricLine(13_200, "花")
        fun followedBy(vararg last: HeardWord) = SungAlignment.shiftMs(Sung(0, later + last), fromTheStart, more)
        assertNull(SungAlignment.shiftMs(Sung(0, later), fromTheStart, lines))
        assertNull(followedBy(HeardWord("冬", after), HeardWord("花", after)))
        assertNull(followedBy(HeardWord("冬花", after)))
        assertNull(followedBy(HeardWord("冬ぬぬぬ花", after)))
    }

    @Test
    fun aLineInsideAPhraseHeardAsOneWordStartsWhereItsFirstSyllableIsSung() {
        // The speech model hears both lines as one word. Sung 240 ms a syllable, the second starts 8 syllables in,
        // a little before it's written.
        val lines = listOf(LyricLine(1_000, "あおいそらのした"), LyricLine(3_500, "しろいくもがながれる"))
        val syllableMs = 240L
        val phrase = HeardWord(lines.joinToString("") { it.text }, 1_000 + SungAlignment.HEARD_LATE_MS)
        val sung = Sung(0, listOf(phrase, HeardWord("うみ", 1_000 + 18 * syllableMs + SungAlignment.HEARD_LATE_MS)))
        assertEquals(mapOf(0 to 1_000L, 1 to 1_000 + 8 * syllableMs), SungAlignment.linesMs(sung, fromTheStart, lines, 0))
        // Heard last, nothing says how long it went on: a syllable each takes as long as one heard alone.
        val last = Sung(0, listOf(phrase))
        val aloneMs = SpokenWords.sungLetters("さ") * SungTiming.LETTER_MS
        assertEquals(mapOf(0 to 1_000L, 1 to 1_000 + 8 * aloneMs), SungAlignment.linesMs(last, fromTheStart, lines, 0))
    }

    @Test
    fun aPhraseSpreadPastTheNextWordHeardStillFindsItsLastLine() {
        // Heard as one word, with the next word 200 ms on: as fast as anyone sings, 160 ms a syllable, the phrase's
        // second line is sung after the first line's 9 syllables, past that word.
        val lines = listOf(LyricLine(1_000, "あおいそらのしたで"), LyricLine(2_800, "しろいくもがながれる"))
        val late = SungAlignment.HEARD_LATE_MS
        val sung = Sung(0, listOf(HeardWord("あおいそらのしたでしろいくもがながれる", 1_000 + late), HeardWord("うみ", 1_200 + late)))
        val syllableMs = SpokenWords.sungLetters("さ") * SungTiming.SPREAD_LETTER_MS.first
        assertEquals(mapOf(0 to 1_000L, 1 to 1_000 + 9 * syllableMs), SungAlignment.linesMs(sung, fromTheStart, lines, 0))
    }

    @Test
    fun aPhraseSpreadPastTheNextWordHeardIsMatchedToTheLinesItReaches() {
        // 70 syllables the words don't have, then a line's 9, heard as one word with the next word 200 ms on: at
        // 160 ms a syllable, the line is sung over 11 s after that word, more than the shift looked for.
        val text = "あおいそらのしたで"
        val syllableMs = SpokenWords.sungLetters("さ") * SungTiming.SPREAD_LETTER_MS.first
        fun timedAt(ms: Long) = LyricLine(ms, text, words = text.mapIndexed { at, kana -> TimedWord(ms + at * syllableMs, kana.toString()) })
        val lineMs = 1_000 + 70 * syllableMs
        val late = SungAlignment.HEARD_LATE_MS
        val sung = Sung(0, listOf(HeardWord("ぬ".repeat(70) + text, 1_000 + late), HeardWord("ゑ", 1_200 + late)))
        assertEquals(0L, SungAlignment.shiftMs(sung, fromTheStart, listOf(timedAt(lineMs))))
        // Timed a line at a time where it's sung, and word by word 30 s on: its words heard where it's timed keep it there.
        assertNull(SungAlignment.shiftMs(sung, fromTheStart, listOf(LyricLine(lineMs, text), timedAt(lineMs + 30_000))))
    }

    @Test
    fun aLineOpeningWithSomethingNotSungIsTimedByItsFirstWordSung() {
        val written = song.map { it.copy(text = "♪ - " + it.text) }
        assertEquals(-400L, SungAlignment.shiftMs(heard(song, -400), fromTheStart, written))
    }

    @Test
    fun wordsSungBeyondTheTimedOnesAreLeftOut() {
        // Ad-libs after the last line, and before the first.
        val sung = heard(song, 700).words
        val extra = Sung(0, listOf(HeardWord("yeah", 0)) + sung + listOf(HeardWord("yeah", 19_000), HeardWord("oh", 19_500)))
        assertEquals(700L, SungAlignment.shiftMs(extra, fromTheStart, song))
    }

    @Test
    fun linesTimedWordByWordTellByEachWord() {
        // Two lines only, but every word timed: enough words to tell.
        val words = listOf(
            LyricLine(1_000, "Take me now", listOf(TimedWord(1_000, "Take "), TimedWord(1_400, "me "), TimedWord(1_800, "now"))),
            LyricLine(3_000, "Never let me go", listOf(TimedWord(3_000, "Never "), TimedWord(3_300, "let me "), TimedWord(3_900, "go")))
        )
        val sung = Sung(0, listOf("Take" to 1_000L, "me" to 1_400L, "now" to 1_800L, "Never" to 3_000L, "let" to 3_300L, "me" to 3_600L, "go" to 3_900L).map { (word, at) ->
            HeardWord(word, at - 700 + SungAlignment.HEARD_LATE_MS)
        })
        // "me" in "let me" has no time of its own, so six words tell; five still do, four don't.
        assertEquals(-700L, SungAlignment.shiftMs(sung, fromTheStart, words))
        assertEquals(-700L, SungAlignment.shiftMs(Sung(0, sung.words.take(5)), fromTheStart, words))
        assertNull(SungAlignment.shiftMs(Sung(0, sung.words.take(4)), fromTheStart, words))
    }

    @Test
    fun linesTimedAsFarOffAsCanBeStillTell() {
        // Sung 9.6 s after it's timed, heard 0.4 s late: the first line is 10 s before the first word heard.
        assertEquals(9_600L, SungAlignment.shiftMs(heard(song.take(3), 9_600), fromTheStart, song))
        // Exactly ten seconds off, with too few words heard to look for them further off.
        assertEquals(10_000L, SungAlignment.shiftMs(Sung(0, sparseLines.map { HeardWord(it.text, it.timeMs + 10_400) }), fromTheStart, sparseLines))
    }

    /** Six lines of a word each, a second apart from 11 s. */
    private val sparseLines = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot").mapIndexed { index, word -> LyricLine(11_000L + index * 1_000, word) }

    /** The [sparseLines] heard: the first three 400 ms late, the other three each much further off, so as many agree as don't. */
    private val halfAgree = listOf(HeardWord("alpha", 11_400), HeardWord("bravo", 12_400), HeardWord("charlie", 13_400), HeardWord("delta", 15_400), HeardWord("echo", 17_400), HeardWord("foxtrot", 19_400))

    @Test
    fun linesTimedTenSecondsFromWhatsHeardAreWeighedToo() {
        assertEquals(0L, SungAlignment.shiftMs(Sung(0, halfAgree), fromTheStart, sparseLines))
        // One more word, of a line timed 10 s after the last word heard, or 10 s before the first, is one more that doesn't agree.
        assertNull(SungAlignment.shiftMs(Sung(0, halfAgree + HeardWord("golf", 29_400)), fromTheStart, sparseLines + LyricLine(39_400, "golf")))
        assertNull(SungAlignment.shiftMs(Sung(0, listOf(HeardWord("golf", 11_000)) + halfAgree), fromTheStart, listOf(LyricLine(1_000, "golf")) + sparseLines))
    }

    @Test
    fun eachLineHeardIsPlacedWhereItsSung() {
        // Two seconds later as a whole, and some lines further off by themselves: the third 600 ms later, the fifth 300 ms earlier.
        // The second, 100 ms later, is as near as a word is heard, so it's taken as the rest.
        fun sung(off: List<Long>) = Sung(0, song.flatMapIndexed { index, line -> heard(listOf(line), 2_000 + off[index]).words })
        assertEquals(mapOf(0 to 2_000L, 1 to 5_000L, 2 to 8_600L, 3 to 11_000L, 4 to 13_700L, 5 to 17_000L), SungAlignment.linesMs(sung(listOf(0, 100, 600, 0, -300, 0)), fromTheStart, song, 2_000))
        // 150 ms off is enough to be its own.
        assertEquals(8_150L, SungAlignment.linesMs(sung(listOf(0, 0, 150, 0, 0, 0)), fromTheStart, song, 2_000)[2])
        // One heard much further off than the rest is another line, sung where this one isn't.
        assertFalse(2 in SungAlignment.linesMs(sung(listOf(0, 0, 1_500, 0, 0, 0)), fromTheStart, song, 2_000))
        // Nor is one with a word heard alone, which could be the same word in another line.
        val alone = Sung(0, song.flatMapIndexed { index, line -> heard(listOf(line), 2_000).words.take(if (index == 2) 1 else 9) })
        assertEquals(setOf(0, 1, 3, 4, 5), SungAlignment.linesMs(alone, fromTheStart, song, 2_000).keys)
        // A first word misheard, the word heard just before the rest of the line is where it starts.
        val misheard = Sung(0, sung(listOf(0, 0, 0, 400, 0, 0)).words.map { if (it.text == "Hold") it.copy(text = "Old") else it })
        assertEquals(11_400L, SungAlignment.linesMs(misheard, fromTheStart, song, 2_000)[3])
        // Nor when more of its first words are misheard than a few, as the model may hear fewer words than are sung.
        val tooMany = timed("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "You say the words that I can't say", "Dancing on the water", "Never let it go")
        val heardAs = Sung(0, tooMany.flatMapIndexed { index, line -> heard(listOf(line), 2_000L + if (index == 3) 400 else 0).words.mapIndexed { word, it -> if (index == 3 && word < 4) it.copy(text = "who") else it } })
        assertEquals(11_000L, SungAlignment.linesMs(heardAs, fromTheStart, tooMany, 2_000)[3])
        // Not heard at all, the word before is the line before's, so it keeps to the rest.
        val missed = Sung(0, sung(listOf(0, 0, 0, 400, 0, 0)).words.filterNot { it.text == "Hold" })
        assertEquals(11_000L, SungAlignment.linesMs(missed, fromTheStart, song, 2_000)[3])
        // So does one whose words are heard too far apart to be sung one after the other.
        val apart = Sung(0, song.flatMapIndexed { index, line ->
            heard(listOf(line), 2_000).words.mapIndexed { word, it -> if (index == 3 && word > 0) it.copy(atMs = it.atMs + 1_000) else it }
        })
        assertEquals(11_000L, SungAlignment.linesMs(apart, fromTheStart, song, 2_000)[3])
        // Heard elsewhere in the song, none are.
        assertEquals(emptyMap<Int, Long>(), SungAlignment.linesMs(Sung(0, heard(song, 2_000).words.map { it.copy(atMs = it.atMs + 60_000) }), fromTheStart, song, 2_000))
        assertEquals(emptyMap<Int, Long>(), SungAlignment.linesMs(Sung(0, listOf(HeardWord("♪", 0))), fromTheStart, song, 0))
    }

    @Test
    fun aLineHeardASecondOffIsStillPlaced() {
        // Each line's first word heard a second after the rest says, as far off as a line may be.
        assertEquals(mapOf(0 to 2_000L, 1 to 5_000L), SungAlignment.linesMs(heard(song.take(2), 2_000), fromTheStart, song, 1_000))
        // A line timed to start a second after the last word heard may still be the one sung.
        val early = Sung(0, listOf(HeardWord("Under", 2_000 + SungAlignment.HEARD_LATE_MS), HeardWord("the", 2_000 + SungAlignment.HEARD_LATE_MS)))
        assertEquals(mapOf(1 to 2_000L), SungAlignment.linesMs(early, fromTheStart, song, 0))
    }

    @Test
    fun aLineTimedWordByWordIsPlacedByMostOfItsWords() {
        val words = listOf(
            LyricLine(1_000, "Take me now", listOf(TimedWord(1_000, "Take "), TimedWord(1_400, "me "), TimedWord(1_800, "now"))),
            LyricLine(3_000, "Never let me go", listOf(TimedWord(3_000, "Never "), TimedWord(3_300, "let me "), TimedWord(3_900, "go")))
        )
        fun sung(vararg words: Pair<String, Long>) = Sung(0, words.map { (word, at) -> HeardWord(word, at + SungAlignment.HEARD_LATE_MS) })
        // The second line sung 400 ms later than the first, by its words "let" and "go", whatever "Never" says.
        val heard = sung("Take" to 300L, "me" to 700L, "now" to 1_100L, "Never" to 2_300L, "let" to 3_000L, "me" to 3_300L, "go" to 3_600L)
        assertEquals(mapOf(0 to 300L, 1 to 2_700L), SungAlignment.linesMs(heard, fromTheStart, words, -700))
        // Heard by one of its timed words only, it keeps to the rest.
        assertEquals(mapOf(0 to 300L, 1 to 2_300L), SungAlignment.linesMs(sung("Take" to 300L, "me" to 700L, "now" to 1_100L, "Never" to 2_700L, "me" to 3_300L), fromTheStart, words, -700))
        // Two of them are enough.
        assertEquals(mapOf(0 to 300L, 1 to 2_700L), SungAlignment.linesMs(sung("Take" to 300L, "me" to 700L, "now" to 1_100L, "let" to 3_000L, "go" to 3_600L), fromTheStart, words, -700))
        // Two words heard the other way round: the one the line starts with is matched, and the one heard before it left out.
        val line = listOf(LyricLine(1_000, "alpha bravo charlie delta", listOf(TimedWord(1_000, "alpha "), TimedWord(1_250, "bravo "), TimedWord(1_500, "charlie "), TimedWord(1_750, "delta"))))
        assertEquals(mapOf(0 to 1_200L), SungAlignment.linesMs(sung("bravo" to 250L, "alpha" to 1_200L, "charlie" to 1_500L, "delta" to 2_150L), fromTheStart, line, 0))
    }

    /** A verse of eight lines, then a chorus of three sung twice, three seconds a line. */
    private val verseAndChorus = timed(
        "Every time I think of you", "I feel shot right through with a bolt of blue", "It is no problem of mine",
        "But it is a problem I find", "Living a life that I cannot leave behind", "There is no sense in telling me",
        "The wisdom of a fool will not set you free", "But that is the way that it goes",
        "Every time I see you falling", "I get down on my knees and pray", "I am waiting for that final moment",
        "Every time I see you falling", "I get down on my knees and pray", "I am waiting for that final moment"
    )

    @Test
    fun linesTimedMuchFurtherOffAreFoundWhereByFarTheMostWordsAgree() {
        // The verse sung 23.6 s later than timed, as YouTube Music's own words for a release with a longer intro.
        assertEquals(23_600L, SungAlignment.shiftMs(heard(verseAndChorus.take(5), 23_600), fromTheStart, verseAndChorus))
        // Or earlier.
        assertEquals(-15_000L, SungAlignment.shiftMs(heard(verseAndChorus.subList(5, 8), -15_000), fromTheStart, verseAndChorus))
        // A chorus sung as much in two places tells nothing that far off.
        assertNull(SungAlignment.shiftMs(heard(verseAndChorus.subList(8, 11), 20_000), fromTheStart, verseAndChorus))
        // Nor do too few words.
        assertNull(SungAlignment.shiftMs(heard(verseAndChorus.take(1), 23_600), fromTheStart, verseAndChorus))
    }

    @Test
    fun theLastLineFarOffIsFoundByItsWordsSungAsLongAsLastLinesAre() {
        // Its first word misheard, the rest sung a word every 250 ms, 50 s before it's timed; the line before is 100 s earlier.
        val lines = listOf(LyricLine(0, "Quiet opening words here"), LyricLine(100_000, "Somewhere alpha bravo charlie delta echo foxtrot golf hotel"))
        val sung = Sung(0, heard(lines.drop(1), -50_000).words.mapIndexed { index, it -> if (index == 0) it.copy(text = "Nowhere") else it })
        assertEquals(-50_000L, SungAlignment.shiftMs(sung, fromTheStart, lines))
    }

    @Test
    fun tooFewWordsHeardToTell() {
        // Three lines' first words tell, as lines timed a line at a time have few words with a time; two don't.
        assertEquals(500L, SungAlignment.shiftMs(heard(song.take(3), 500), fromTheStart, song))
        assertNull(SungAlignment.shiftMs(heard(song.take(2), 500), fromTheStart, song))
        // Nor do four words of one line, timed word by word.
        val oneLine = listOf(LyricLine(1_000, "Take me home now", listOf(TimedWord(1_000, "Take "), TimedWord(1_400, "me "), TimedWord(1_800, "home "), TimedWord(2_200, "now"))))
        assertNull(SungAlignment.shiftMs(Sung(0, oneLine.single().words.map { HeardWord(it.text.trim(), it.timeMs + 300 + SungAlignment.HEARD_LATE_MS) }), fromTheStart, oneLine))
        // Heard words that aren't the song's, or nothing but sounds, tell nothing.
        assertNull(SungAlignment.shiftMs(Sung(0, listOf(HeardWord("♪", 600), HeardWord("...", 900))), fromTheStart, song))
        assertNull(SungAlignment.shiftMs(Sung(0, emptyList()), fromTheStart, song))
        assertNull(SungAlignment.shiftMs(Sung(0, listOf("la", "la", "la", "la", "la", "la").mapIndexed { index, word -> HeardWord(word, index * 500L) }), fromTheStart, song))
    }

    /** The words of [lines] after their first, sung evenly over the first 2.4 s of the 3 s each line has. */
    @Test
    fun wordsHeardAboutAsWellWhereTheLinesAreDontMoveThemFarOff() {
        // The same words sung twice, 48 s apart, spaced differently, and heard without their lines'
        // first words: spaced as the later ones, they agree there, and they don't agree here.
        val sung = listOf(
            "Skip the signs of my body" to Pair(25_000L, 72_000L),
            "Wait im on tonight" to Pair(31_000L, 76_000L),
            "Here im starting to" to Pair(33_500L, 78_000L),
            "Far away and gone" to Pair(36_000L, 80_000L)
        )
        val lines = sung.map { (text, at) -> LyricLine(at.first, text) } + sung.map { (text, at) -> LyricLine(at.second, text) }
        val heard = listOf(
            "the" to 24_640L, "signs" to 25_120L, "of" to 25_920L, "my" to 26_240L, "body" to 26_560L,
            "im" to 28_426L, "on" to 28_640L, "tonight" to 28_853L,
            "im" to 30_400L, "starting" to 30_600L, "to" to 31_400L
        ).map { (text, at) -> HeardWord(text, at + SungAlignment.HEARD_LATE_MS) }
        assertNull(SungAlignment.shiftMs(Sung(0, heard), { it }, lines))
    }

    private fun heardMidLine(lines: List<LyricLine>, shiftMs: Long) = Sung(0, lines.flatMap { line ->
        val words = line.text.split(' ')
        val letters = words.sumOf { it.length }
        words.indices.drop(1).map { at -> HeardWord(words[at], line.timeMs + shiftMs + SungAlignment.HEARD_LATE_MS + 2_400L * words.take(at).sumOf { it.length } / letters) }
    })

    @Test
    fun wordsHeardOnlyMidLineTellByWhereTheyAreInIt() {
        // Lines timed a line at a time say nothing of their other words, but when they're sung says about where.
        assertEquals(1_500L, SungAlignment.shiftMs(heardMidLine(song.take(3), 1_500), fromTheStart, song))
        // The last line has no next one to say how long it's sung: about 3 s.
        assertEquals(-800L, SungAlignment.shiftMs(heardMidLine(song.takeLast(3), -800), fromTheStart, song))
        // A guess takes eight words, from three lines.
        assertNull(SungAlignment.shiftMs(heardMidLine(song.take(3), 1_500).let { it.copy(words = it.words.drop(2).dropLast(1)) }, fromTheStart, song))
        val long = timed("We will sing and dance all night long", "We will run and hide under the moon", "Far away")
        assertNull(SungAlignment.shiftMs(heardMidLine(long.take(2), 1_500), fromTheStart, long))
    }

    @Test
    fun wordsThatDontAgreeTellNothing() {
        val lines = timed("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten", "Eleven")
        // Five agree on half a second, six are each off their own way: no most.
        val offs = listOf(500L, 500, 500, 500, 500, 2_000, -1_500, 3_500, -3_000, 5_000, -4_500)
        val sung = Sung(0, lines.zip(offs) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertNull(SungAlignment.shiftMs(sung, fromTheStart, lines))
        // Half of them agreeing is enough.
        val half = Sung(0, lines.dropLast(1).zip(offs.take(5) + offs.drop(6)) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertEquals(500L, SungAlignment.shiftMs(half, fromTheStart, lines))
        // With one more agreeing, most do.
        val most = Sung(0, lines.zip(offs.take(6).map { 500L } + offs.drop(6)) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertEquals(500L, SungAlignment.shiftMs(most, fromTheStart, lines))
    }

    @Test
    fun whereMostAgreeTheMiddleOneCounts() {
        val lines = timed("One", "Two", "Three", "Four", "Five", "Six")
        // Within 400 ms of each other they agree; the one far off has no say.
        val offs = listOf(1_000L, 1_100, 1_200, 1_300, 1_400, 3_000)
        val sung = Sung(0, lines.zip(offs) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertEquals(1_200L, SungAlignment.shiftMs(sung, fromTheStart, lines))
        // 400 ms apart still agree: three lines, each 400 ms from the middle one.
        val edge = Sung(0, lines.take(3).zip(listOf(0L, 400, 800)) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertEquals(400L, SungAlignment.shiftMs(edge, fromTheStart, lines))
        // 401 ms apart, none agree with another.
        val apart = Sung(0, lines.zip(listOf(0L, 401, 802, 1_203, 1_604, 2_005)) { line, off -> HeardWord(line.text, line.timeMs + off + SungAlignment.HEARD_LATE_MS) })
        assertNull(SungAlignment.shiftMs(apart, fromTheStart, lines))
    }

    @Test
    fun aChorusSungAgainElsewhereIsntMatchedToWhatWasHeard() {
        val chorus = listOf("Hold me close", "Never let me go", "Stay tonight", "Under the stars", "Dance with me")
        // The chorus at the start and again a minute later, where it's heard.
        val lines = timed(*chorus.toTypedArray()) + timed(*chorus.toTypedArray(), startMs = 60_000)
        assertEquals(-900L, SungAlignment.shiftMs(heard(lines.drop(5), -900), fromTheStart, lines))
        assertEquals(-900L, SungAlignment.shiftMs(heard(lines.take(5), -900), fromTheStart, lines))
        // Nor is it when something not a word was heard near the first.
        val withNoise = Sung(0, listOf(HeardWord("♪", 5_000)) + heard(lines.drop(5), -900).words)
        assertEquals(-900L, SungAlignment.shiftMs(withNoise, fromTheStart, lines))
    }

    @Test
    fun wordsTimedOverTenSecondsOffTakeManyWordsToPlace() {
        val lines = timed("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "Hold the morning light", "Dancing on the water", startMs = 20_000)
        assertEquals(9_400L, SungAlignment.shiftMs(heard(lines, 9_400), fromTheStart, lines))
        assertEquals(-9_000L, SungAlignment.shiftMs(heard(lines, -9_000), fromTheStart, lines))
        assertEquals(-10_000L, SungAlignment.shiftMs(heard(lines, -10_000), fromTheStart, lines))
        // Further off, every line heard places them.
        assertEquals(-10_600L, SungAlignment.shiftMs(heard(lines, -10_600), fromTheStart, lines))
        assertEquals(10_800L, SungAlignment.shiftMs(heard(lines, 10_800), fromTheStart, lines))
        // Three lines still do; two, as near, don't.
        assertEquals(10_800L, SungAlignment.shiftMs(heard(lines.take(3), 10_800), fromTheStart, lines))
        assertNull(SungAlignment.shiftMs(heard(lines.take(2), 10_800), fromTheStart, lines))
    }

    /** Three lines timed a line at a time from [startMs], twelve words in all, none of them in the song twice. */
    private fun verse(startMs: Long) = timed("Sing to me tonight", "Under yellow moon above", "Morning light dancing water", startMs = startMs)

    /** The [verse] heard sung [shiftMs] later than timed, in a song that has [others] too. */
    private fun farShift(startMs: Long, shiftMs: Long, vararg others: LyricLine): Long? {
        val lines = (verse(startMs) + others).sortedBy { it.timeMs }
        return SungAlignment.shiftMs(heard(verse(startMs), shiftMs), fromTheStart, lines)
    }

    /** A line of the verse's words, as many as [count], timed to be sung at [atMs]. */
    private fun echo(atMs: Long, count: Int, from: Int = 0) =
        LyricLine(atMs, "Sing to me tonight under yellow moon above morning light dancing water".split(' ').drop(from).take(count).joinToString(" "))

    // Heard 23.6 s late, from 24.0 s to 30.75 s, the words of the verse timed 0 to 6 s. Filler at 9 s keeps the verse's last line out of what's sung while it's heard.
    private val filler = LyricLine(9_000, "Ooh ooh")

    @Test
    fun linesFarOffStayWhereTheyAreOnlyWhenHalfTheWordsHeardAreSungThereToo() {
        // Five of the twelve words heard match where lines are timed at the time: less than half.
        assertEquals(23_600L, farShift(0, 23_600, filler, echo(25_000, 5)))
        // Six are exactly half: as sung there as anywhere.
        assertNull(farShift(0, 23_600, filler, echo(25_000, 6)))
    }

    @Test
    fun farLinesWhoseOwnTimingOverlapsTheHearingWindowAreStillFound() {
        // Three lines 8 s apart, sung 11 s late: the matched lines themselves overlap the 11..28 s hearing window,
        // so excluding them from where-timed prevents them from blocking their own match.
        val sparse = timed("Sing to me tonight", "Under yellow moon above", "Morning light dancing water", startMs = 0, gapMs = 8_000)
        assertEquals(11_000L, SungAlignment.shiftMs(heard(sparse, 11_000), fromTheStart, sparse))
    }

    @Test
    fun aCompetingLineMatchedByUntimedLcsAtADisagreeingOffsetStillBlocksFarShift() {
        // Lines 0-2 at 0..6 s heard 12 s late (12.4..19.15 s) plus "echoes" at 19.5 s. Competing line 3 at 15 s
        // sits in the hearing window with 7 verse words + "echoes": shifted +12 s to 27 s it falls inside near's
        // +10 s range, so untimed LCS pairs "echoes" to line 3 ~8 s off told. Line 3 must stay in matchingWhereTimed.
        val competing = LyricLine(15_000, "Sing to me tonight under yellow moon echoes")
        val lines = verse(0) + competing
        val heard = Sung(0, heard(verse(0), 12_000).words + HeardWord("echoes", 19_500))
        assertNull(SungAlignment.shiftMs(heard, fromTheStart, lines))

        // Same check when the untimed LCS match lands on a timed word (word 0, word.ms != null) at a disagreeing
        // negative offset (-7_900 ms) or just outside AGREE_MS (-401 ms and +401 ms, still inside GUESSED_AGREE_MS).
        val competingTimedFar = LyricLine(15_000, "echoes Sing to me tonight under yellow moon")
        assertNull(SungAlignment.shiftMs(heard, fromTheStart, verse(0) + competingTimedFar))
        val competingTimedEdge = LyricLine(7_500, "echoes Sing to me tonight under yellow moon")
        val timedMinus401 = Sung(0, heard(verse(0), 12_000).words + HeardWord("echoes", 19_499))
        val timedPlus401 = Sung(0, heard(verse(0), 12_000).words + HeardWord("echoes", 20_301))
        assertNull(SungAlignment.shiftMs(timedMinus401, fromTheStart, verse(0) + competingTimedEdge))
        assertNull(SungAlignment.shiftMs(timedPlus401, fromTheStart, verse(0) + competingTimedEdge))
    }

    @Test
    fun overlappingFarLinesKeepAgreeingTimedAndGuessedWordsUpToTheirLimits() {
        // Word-by-word timed sparse lines (every word has word.ms != null), sung 11 s late: lines 1 and 2 overlap
        // the hearing window, so excluding them relies solely on timed-word agreement within AGREE_MS (400 ms).
        val sparse = timed("Sing to me tonight", "Under yellow moon above", "Morning light dancing water", startMs = 0, gapMs = 8_000)
        val byWord = sparse.map { line -> line.copy(words = line.text.split(' ').mapIndexed { at, word -> TimedWord(line.timeMs + at * 250L, "$word ") }) }
        assertEquals(11_000L, SungAlignment.shiftMs(heard(byWord, 11_000), fromTheStart, byWord))
        // Line 1 at +400 ms and line 2 at -400 ms from told = 400 ms sit right on the AGREE_MS boundary.
        val boundaryTimed = Sung(
            0,
            heard(listOf(byWord[0]), 11_000).words +
                heard(listOf(byWord[1]), 11_400).words +
                heard(listOf(byWord[2]), 10_600).words,
        )
        assertEquals(11_000L, SungAlignment.shiftMs(boundaryTimed, fromTheStart, byWord))

        // Line-timed sparse lines where the first 3 words are skipped so every matched word has word.ms == null:
        // 8 five-letter words per 8 s line put word i's guessMs at line.timeMs + i * 800 ms, relying solely on GUESSED_AGREE_MS (500 ms).
        val guessedLines = listOf(
            LyricLine(0, "qaaaa qbbbb qcccc alpha bravo delta gamma qdddd"),
            LyricLine(8_000, "qeeee qffff qgggg hotel india kappa lamda qhhhh"),
            LyricLine(16_000, "qiiii qjjjj qkkkk mango olive pearl quart qllll"),
            LyricLine(24_000, "zzzzz"),
        )
        fun guessedHeard(line: LyricLine, shiftMs: Long) = line.text.split(' ').drop(3).take(4).mapIndexed { i, word ->
            HeardWord(word, line.timeMs + (i + 3) * 800L + shiftMs + SungAlignment.HEARD_LATE_MS)
        }
        val exactGuessed = Sung(0, guessedLines.take(3).flatMap { guessedHeard(it, 11_000) })
        assertEquals(11_000L, SungAlignment.shiftMs(exactGuessed, fromTheStart, guessedLines))
        // Line 1 at +500 ms and line 2 at -500 ms from told = 400 ms sit right on the GUESSED_AGREE_MS boundary.
        val boundaryGuessed = Sung(
            0,
            guessedHeard(guessedLines[0], 11_000) +
                guessedHeard(guessedLines[1], 11_500) +
                guessedHeard(guessedLines[2], 10_500),
        )
        assertEquals(11_000L, SungAlignment.shiftMs(boundaryGuessed, fromTheStart, guessedLines))
    }

    @Test
    fun linesTimedExactlyTenSecondsOffAreToldEvenWhenSungAsWellWhereTheyAre() {
        // Not further off than near looks; heard from 30.4 s, the verse timed 20 s on, a line of it too early for near to see.
        assertEquals(10_000L, farShift(20_000, 10_000, LyricLine(28_000, "Ooh ooh"), echo(31_000, 6)))
        // A little further off, they are not.
        assertNull(farShift(20_000, 10_800, LyricLine(28_000, "Ooh ooh"), echo(31_000, 6)))
    }

    @Test
    fun aLineTimedWhenTheLastWordIsHeardIsSungThenButOneTimedAfterIsNot() {
        assertEquals(23_600L, farShift(0, 23_600, filler, echo(25_000, 5)))
        // One more word of the verse, timed as the last word heard is: six words of twelve are sung where the lines are.
        assertNull(farShift(0, 23_600, filler, echo(25_000, 5), echo(30_750, 1, from = 5)))
        // A moment after the last word, it's not.
        assertEquals(23_600L, farShift(0, 23_600, filler, echo(25_000, 5), echo(30_751, 1, from = 5)))
    }

    @Test
    fun aLineEndingAsTheFirstWordIsHeardWasNotSungThen() {
        // The line before is over by then, though it has a word of the verse.
        assertEquals(23_600L, farShift(0, 23_600, echo(9_000, 1), echo(24_000, 5, from = 1)))
        // A moment later it's still going, and six of twelve are sung there.
        assertNull(farShift(0, 23_600, echo(9_000, 1), echo(24_001, 5, from = 1)))
    }

    @Test
    fun linesTimedFarOffAreOnlyToldWhenSungByFarMoreThanAnywhereElse() {
        fun elsewhere(lastLine: String) = listOf(LyricLine(100_000, "Sing to him later"), LyricLine(103_000, "Under yellow rain again"), LyricLine(106_000, lastLine))
        // Another place in the song with five of the twelve words heard, over three lines: less than half.
        assertEquals(23_600L, farShift(0, 23_600, filler, *elsewhere("Morning song for you").toTypedArray()))
        // Six are exactly half, and not by far.
        assertNull(farShift(0, 23_600, filler, *elsewhere("Morning light again today").toTypedArray()))
    }

    @Test
    fun placesFarOffFoundCloseTogetherAreOnePlaceWhateverTheirWords() {
        fun timed(at: Long, vararg words: String) = words.mapIndexed { index, word -> TimedWord(at + index * 250L, if (index < words.lastIndex) "$word " else word) }
        val lines = listOf(
            LyricLine(1_000, "alpha bravo charlie delta", timed(11_000, "alpha", "bravo", "charlie", "delta")),
            LyricLine(12_000, "echo foxtrot golf hotel india", timed(12_000, "echo", "foxtrot", "golf", "hotel", "india")),
            LyricLine(20_000, "Ooh ooh"),
        )
        val heard = listOf("alpha" to 40_700L, "bravo" to 40_950L, "charlie" to 41_200L, "delta" to 41_450L, "echo" to 42_100L, "foxtrot" to 42_750L, "golf" to 43_000L, "hotel" to 43_250L, "india" to 43_500L)
        // Tried a second apart, one finds five of the words and the other all nine, 400 ms from each other: the same place.
        assertEquals(29_700L, SungAlignment.shiftMs(Sung(0, heard.map { (word, at) -> HeardWord(word, at) }), fromTheStart, lines))
    }

    @Test
    fun linesTimedWordByWordFarOffAreToldByTheirWords() {
        // Each word's own time moves with its line, or the words say the lines are twice as far off.
        val byWord = verse(0).map { line -> line.copy(words = line.text.split(' ').mapIndexed { at, word -> TimedWord(line.timeMs + at * 250, "$word ") }) }
        assertEquals(23_600L, SungAlignment.shiftMs(heard(byWord, 23_600), fromTheStart, byWord))
    }

    @Test
    fun aSongsWordsAreHeardOnceForTheSameWordsOnly() {
        val store = SungStore(prefs)
        val demo = MusicMetadata("Demo", "Band", recordingId = "player:one", lengthMs = 200_000)
        assertFalse(store.heard(demo, song))
        store.save(demo, song)
        assertTrue(SungStore(prefs).heard(demo, song))
        assertTrue(store.heard(demo.copy(title = "DEMO"), song))
        // Other words, timed or written another way, another recording or another song are heard again.
        assertFalse(store.heard(demo, song.dropLast(1)))
        assertFalse(store.heard(demo, song.map { it.copy(timeMs = it.timeMs + 1) }))
        assertFalse(store.heard(demo, song.map { it.copy(text = it.text + "!") }))
        assertFalse(store.heard(demo.copy(recordingId = "player:two"), song))
        assertFalse(store.heard(MusicMetadata("Other", "Band"), song))
        // Saved again, it's still one.
        store.save(demo, song)
        assertEquals(1, checkNotNull(prefs.getString("sung_heard", null)) { "Expected prefs.getString(\"sung_heard\", null) to be non-null" }.split('\n').size)
    }

    @Test
    fun correctingTheSpellingCarriesTheTimingButNotTheOldReadingPass() {
        val store = SungStore(prefs)
        val demo = MusicMetadata("Demo", "Band", recordingId = "player:one", lengthMs = 200_000)
        val found = listOf(LyricLine(2_000, "Estoy aqu"))
        val fixed = listOf(LyricLine(2_000, "Estoy aquí"))
        store.saveScores(demo, found)
        store.carry(demo, wordsFingerprint(found), fixed)
        assertFalse(store.heard(demo, fixed))
        store.save(demo, found)
        store.carry(demo, wordsFingerprint(found), fixed)
        assertTrue(store.heard(demo, fixed))
        assertTrue(store.scored(demo, found))
        assertFalse(store.scored(demo, fixed))
    }

    @Test
    fun onlyTheLatestSongsHeardAreKept() {
        val store = SungStore(prefs)
        repeat(301) { store.save(MusicMetadata("Song $it", "Band"), song) }
        assertFalse(store.heard(MusicMetadata("Song 0", "Band"), song))
        assertTrue(store.heard(MusicMetadata("Song 1", "Band"), song))
        assertTrue(store.heard(MusicMetadata("Song 300", "Band"), song))
        // Saved again, the oldest is the newest.
        store.save(MusicMetadata("Song 1", "Band"), song)
        store.save(MusicMetadata("Song 301", "Band"), song)
        assertTrue(store.heard(MusicMetadata("Song 1", "Band"), song))
        assertFalse(store.heard(MusicMetadata("Song 2", "Band"), song))
    }

    /** A model that hears [words], and what it was given. */
    private class FakeWords(private val words: List<HeardWord>) : WordHearing, Closeable {
        var samples: FloatArray? = null
        var language: String? = null
        var closed = false

        override fun words(samples: FloatArray, language: String?): List<HeardWord> {
            this.samples = samples
            this.language = language
            return words
        }

        override fun close() {
            closed = true
        }
    }

    private fun listener(microphone: Microphone, model: File? = File("model"), hearing: WordHearing? = FakeWords(listOf(HeardWord("Oh", 320))), modelAsked: () -> Unit = {}) =
        SingingListener(microphone, { modelAsked(); model }, { hearing }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })

    @Test
    fun twentySecondsOfWhatsPlayedAreHeardWithTheModel() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val words = FakeWords(listOf(HeardWord("Oh", 320), HeardWord("show", 820)))
        val models = mutableListOf<File>()
        val listener = SingingListener(microphone, { File("model") }, { models += it; words }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })
        assertEquals(Sung(1_234, listOf(HeardWord("Oh", 320), HeardWord("show", 820))), listener.hear("es", null))
        assertEquals(listOf(File("model")), models)
        assertEquals("es", words.language)
        // 16 kHz, as whisper.cpp hears, from -1 to 1.
        val samples = checkNotNull(words.samples) { "Expected words.samples to be non-null" }
        assertEquals(16_000 * SingingListener.SECONDS, samples.size)
        assertEquals(99 / 32768f, samples[99])
        assertEquals(0f, samples[100])
        assertTrue(microphone.closed)
        assertTrue(words.closed)
    }

    @Test
    fun captureClosesTheRecorderBeforeDecodingSoTheNextCaptureCanOverlap() = runBlocking {
        val microphone = FakeMicrophone().apply {
            play(SingingListener.SECONDS.toDouble())
            play(SingingListener.SECONDS.toDouble())
        }
        val words = FakeWords(listOf(HeardWord("Oh", 320)))
        val listener = SingingListener(microphone, { File("model") }, { words }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })
        val first = checkNotNull(listener.capture("es"))
        assertEquals(1_234L, first.startedAtMs)
        // Recorder is closed before decode runs, and the decoder has not been invoked yet.
        assertTrue(microphone.closed)
        assertNull(words.samples)
        val second = checkNotNull(listener.capture("es"))
        assertEquals(1_234L, second.startedAtMs)
        assertEquals(Sung(1_234, listOf(HeardWord("Oh", 320))), first.decode("es"))
        assertEquals(Sung(1_234, listOf(HeardWord("Oh", 320))), second.decode("es"))
    }

    @Test
    fun whatsHeardStartedWhenThePhonesClockSays() = runBlocking {
        val listener = SingingListener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, { File("model") }, { FakeWords(listOf(HeardWord("Oh", 320))) }, Dispatchers.Unconfined, Dispatchers.Unconfined)
        assertEquals(SystemClock.elapsedRealtime(), listener.hear(null)?.startedAtMs)
    }

    @Test
    fun readingsUseThatSameModelsFullWindowThenItsSilenceReference() = runBlocking {
        val calls = mutableListOf<String>()
        val decoder = object : WordHearing, ReadingScorer, Closeable {
            override fun words(samples: FloatArray, language: String?): List<HeardWord> {
                calls += "${samples.size}:$language"
                return listOf(HeardWord("First", 700), HeardWord("明日", 1100), HeardWord("last", 1600))
            }

            override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean {
                calls += "${lines.joinToString()}:$silence"
                received(lines[0], -17f)
                received(lines[1], -24f)
                return true
            }

            override fun close() { calls += "close" }
        }
        val alternatives = AmbiguousReadings.Word(0, "明日", "あした", listOf("あした", "あす"))
        val texts = alternatives.prompts("明日を")
        val result = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = decoder)
            .hear("en", readings = { sung ->
                assertEquals(1_234L, sung.startedAtMs)
                assertEquals(listOf("First", "明日", "last"), sung.words.map(HeardWord::text))
                calls += "timed"
                ReadingWindow(listOf(ReadingQuery(0, alternatives, texts)), texts)
            })
        assertEquals(listOf("320000:en", "timed", "あしたを, あすを:false", "あしたを, あすを:true", "close"), calls)
        assertEquals(mapOf("あしたを" to -17f, "あすを" to -24f), result?.readings?.audio)
    }

    @Test
    fun hybridAlignmentUsesTheSameEncodedWindowAndPersistsInHeardSongs() = runBlocking {
        val calls = mutableListOf<String>()
        val decoder = object : WordHearing, LineAligner, Closeable {
            override fun words(samples: FloatArray, language: String?): List<HeardWord> {
                calls += "words:$language"
                return listOf(HeardWord("さくらのはなびら", 5_000))
            }

            override fun align(language: String?, lines: List<String>, durationMs: Long): List<LongRange> {
                calls += "align:$language:${lines.size}:$durationMs"
                return List(lines.size) { 4_000L..8_000L }
            }

            override fun close() { calls += "close" }
        }
        val lines = listOf("さくらのはなびら")
        val aligned = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = decoder)
            .hear("ja", align = { sung ->
                calls += "plan:${sung.startedAtMs}"
                AlignmentWindow("ja", lines, mapOf(0 to 15_000L), 10_000L, 30_000L)
            })
        assertEquals(listOf("words:ja", "plan:1234", "align:ja:1:20000", "close"), calls)
        assertEquals(mapOf(0 to 13_700L), aligned?.aligned)

        // Null alignment window, non-aligner decoder, or empty alignment leave aligned empty.
        val noPlan = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = decoder)
            .hear("ja", align = { null })
        assertEquals(emptyMap<Int, Long>(), noPlan?.aligned)
        val plain = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = FakeWords(listOf(HeardWord("桜", 5_000))))
            .hear("ja", align = { AlignmentWindow("ja", lines, mapOf(0 to 15_000L), 10_000L, 30_000L) })
        assertEquals(emptyMap<Int, Long>(), plain?.aligned)

        // HeardSongs round-trips aligned starts and ignores non-numeric keys or legacy JSON without aligned.
        val cache = LookupCache(File(folder.root, "heard-cache.json"))
        val store = HeardSongs(cache)
        val song = MusicMetadata("Song", "Artist")
        val saved = listOf(
            HeardStretch(10_000L, 30_000L, listOf("桜" to 15_000L), mapOf(0 to 13_700L)),
            HeardStretch(30_000L, 50_000L, listOf("風" to 35_000L)),
        )
        store.save(song, "さくらのはなびら", saved)
        assertEquals(saved, store.load(song, "さくらのはなびら"))
        cache.keep(HeardSongs.keyOf(song, "legacy"), """[{"from":10000,"to":30000,"words":[["桜",15000]],"aligned":{"bad":1,"0":13700}}]""")
        assertEquals(listOf(HeardStretch(10_000L, 30_000L, listOf("桜" to 15_000L), mapOf(0 to 13_700L))), store.load(song, "legacy"))
    }

    @Test
    fun aSeparateReadingJobOwnsTheDecoderOnlyIfItAcceptsTheWork() = runBlocking {
        for (accepted in listOf(true, false)) {
            var closed = 0
            var score: (suspend () -> ReadingScores?)? = null
            var release: (() -> Unit)? = null
            val decoder = object : WordHearing, ReadingScorer, Closeable {
                override fun words(samples: FloatArray, language: String?) = listOf(HeardWord("明日", 700))

                override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean {
                    assertEquals(0, closed)
                    for (line in lines) received(line, if (silence) -30f else -10f)
                    return true
                }

                override fun close() { closed++ }
            }
            val alternatives = AmbiguousReadings.Word(0, "明日", "あした", listOf("あした", "あす"))
            val texts = alternatives.prompts("明日を")
            val delivery = ReadingDelivery { decode, close, _ ->
                if (accepted) {
                    score = { decode(ReadingWindow(listOf(ReadingQuery(0, alternatives, texts)), texts)) }
                    release = close
                }
                if (accepted) ReadingOffer.STARTED else ReadingOffer.DROPPED
            }
            val result = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = decoder)
                .hear("ja", readings = { ReadingWindow(listOf(ReadingQuery(0, alternatives, texts)), texts, delivery = delivery) })
            assertEquals(Sung(1_234, listOf(HeardWord("明日", 700))), result)
            if (accepted) {
                assertEquals(0, closed)
                assertEquals(-10f, checkNotNull(score).invoke()?.audio?.get("あすを"))
                checkNotNull(release).invoke()
            }
            assertEquals(1, closed)
        }
    }

    @Test
    fun aQueuedReadingClosesTheOriginalDecoderAndEncodesTheSameSoundInAFreshOne() = runBlocking {
        val alternatives = AmbiguousReadings.Word(0, "明日", "あした", listOf("あした", "あす"))
        val texts = alternatives.prompts("明日を")
        val window = ReadingWindow(listOf(ReadingQuery(0, alternatives, texts)), texts)
        for (mode in listOf("encodes", "bad audio", "no model", "no encoder", "score fails")) {
            val calls = mutableListOf<String>()
            var recorded = floatArrayOf()
            val original = object : WordHearing, ReadingScorer, Closeable {
                override fun words(samples: FloatArray, language: String?): List<HeardWord> {
                    calls += "words"
                    recorded = samples
                    assertEquals(320_000, samples.size)
                    return listOf(HeardWord("明日", 700))
                }

                override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean =
                    error("The original decoder is closed before queued scoring")

                override fun close() { calls += "close original" }
            }
            val fresh = object : WordHearing, ReadingEncoder, Closeable {
                override fun words(samples: FloatArray, language: String?): List<HeardWord> =
                    error("A queued reading must not transcribe again")

                override fun encode(samples: FloatArray): Boolean {
                    assertTrue(samples.contentEquals(recorded))
                    calls += "encode"
                    return mode != "bad audio"
                }

                override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean {
                    calls += if (silence) "silence" else "score"
                    check(mode != "score fails") { "The next decoder failed" }
                    lines.forEach { received(it, if (silence) -30f else -10f) }
                    return true
                }

                override fun close() { calls += "close fresh" }
            }
            val next = when (mode) {
                "no model" -> null
                "no encoder" -> object : WordHearing, Closeable {
                    override fun words(samples: FloatArray, language: String?): List<HeardWord> = error("Do not transcribe queued audio")
                    override fun close() { calls += "close fresh" }
                }
                else -> fresh
            }
            var queued: (suspend (ReadingWindow) -> ReadingScores?)? = null
            val delivery = ReadingDelivery { _, _, later ->
                queued = later
                ReadingOffer.QUEUED
            }
            val hearing = listOf(original, next).iterator()
            val recorder = SingingListener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) },
                { File("model") }, { hearing.next() }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })
            assertEquals(Sung(1_234, listOf(HeardWord("明日", 700))), recorder.hear("en", readings = { window.copy(delivery = delivery) }))
            assertEquals(listOf("words", "close original"), calls)
            val result = runCatching { checkNotNull(queued).invoke(window.copy(reference = ReadingSilence())) }
            when (mode) {
                "encodes" -> {
                    assertEquals(-10f, result.getOrThrow()?.audio?.get("あすを"))
                    assertEquals(listOf("words", "close original", "encode", "score", "silence", "close fresh"), calls)
                }
                "bad audio" -> {
                    assertNull(result.getOrThrow())
                    assertEquals(listOf("words", "close original", "encode", "close fresh"), calls)
                }
                "score fails" -> {
                    assertEquals("The next decoder failed", result.exceptionOrNull()?.message)
                    assertEquals(listOf("words", "close original", "encode", "score", "close fresh"), calls)
                }
                "no encoder" -> {
                    assertNull(result.getOrThrow())
                    assertEquals(listOf("words", "close original", "close fresh"), calls)
                }
                else -> {
                    assertNull(result.getOrThrow())
                    assertEquals(listOf("words", "close original"), calls)
                }
            }
        }
    }

    @Test
    fun scoringEncodesSilenceOnlyForTheFirstOfItsUtf8Prompts() = runBlocking {
        val prompts = listOf("あした", "あす", "みょうにち")
        for (silence in listOf(false, true)) {
            val encoded = mutableListOf<Pair<String, Boolean>>()
            val received = mutableListOf<Pair<String, Float>>()
            assertTrue(scoreReadings(prompts, silence, { text, score -> received += text to score }) { bytes, quiet ->
                encoded += bytes.decodeToString() to quiet
                floatArrayOf(-encoded.size.toFloat())
            })
            assertEquals(prompts.mapIndexed { i, text -> text to (silence && i == 0) }, encoded)
            assertEquals(prompts.mapIndexed { i, text -> text to -(i + 1).toFloat() }, received)
        }
    }

    @Test
    fun scoringTimeIsReportedOnlyForACompletedBatchWhenEnabled() = runBlocking {
        val prompts = listOf("one", "two")
        for (completed in listOf(false, true)) {
            for (enabled in listOf(false, true)) {
                val received = mutableListOf<String>()
                val toSilence = mutableListOf<Boolean>()
                val times = mutableListOf<Triple<Int, Boolean, Long>>()
                var elapsed = 100L
                var checks = 0
                val scorer = TimedReadingScorer(
                    clock = { elapsed },
                    logging = { checks++; enabled },
                    report = { count, silence, ms -> times += Triple(count, silence, ms) },
                ) { bytes, encodeSilence ->
                    toSilence += encodeSilence
                    elapsed += 20
                    if (completed || bytes.decodeToString() == "one") floatArrayOf(-5f) else null
                }
                assertEquals(completed, scorer.score(prompts, true) { text, _ -> received += text })
                assertEquals(if (completed) prompts else prompts.take(1), received)
                assertEquals(listOf(true, false), toSilence)
                assertEquals(if (completed) 1 else 0, checks)
                assertEquals(if (completed && enabled) listOf(Triple(2, true, 40L)) else emptyList(), times)
            }
        }
    }

    @Test
    fun aFailedPromptKeepsOnlyTheScoresAlreadyReceived() = runBlocking {
        for (failed in listOf(null, floatArrayOf(), floatArrayOf(-5f, -10f))) {
            val received = mutableListOf<String>()
            val asked = mutableListOf<String>()
            assertFalse(scoreReadings(listOf("one", "two", "three"), false, { text, _ -> received += text }) { bytes, _ ->
                val text = bytes.decodeToString()
                asked += text
                if (text == "one") floatArrayOf(-5f) else failed
            })
            assertEquals(listOf("one", "two"), asked)
            assertEquals(listOf("one"), received)
        }
    }

    @Test
    fun cancelingAfterOnePromptDoesNotDecodeTheNext() = runBlocking {
        val asked = mutableListOf<String>()
        val job = launch {
            scoreReadings(listOf("one", "two"), false, { _, _ -> cancel() }) { bytes, _ ->
                asked += bytes.decodeToString()
                floatArrayOf(-5f)
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("one"), asked)
    }

    @Test
    fun theFirstSecondsAreToldAsSoonAsTheyreHeardWhileTheRestIs() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val lengths = mutableListOf<Int>()
        val listener = listener(microphone, hearing = { samples, _ -> lengths += samples.size; listOf(HeardWord("Oh", 320)) })
        val told = mutableListOf<Sung>()
        assertEquals(Sung(1_234, listOf(HeardWord("Oh", 320))), listener.hear(null) { told += it; false })
        assertEquals(listOf(Sung(1_234, listOf(HeardWord("Oh", 320)))), told)
        assertEquals(listOf(16_000 * SingingListener.FIRST_SECONDS, 16_000 * SingingListener.SECONDS), lengths)
        // Nothing heard in them, or sound that ends before they're in, tells nothing.
        val none = mutableListOf<Sung>()
        listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = FakeWords(emptyList())).hear(null) { none += it; true }
        listener(FakeMicrophone().apply { play(SingingListener.FIRST_SECONDS - 1.0); end() }).hear(null) { none += it; true }
        assertEquals(emptyList<Sung>(), none)
    }

    @Test
    fun theFirstSecondsAreHeardAgainFromAFewSecondsInWhenAsked() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val lengths = mutableListOf<Int>()
        val listener = listener(microphone, hearing = { samples, _ -> lengths += samples.size; listOf(HeardWord("[MUSIC]", 320)) })
        val told = mutableListOf<Sung>()
        // Asked to after the first seconds only, as the second time's answer is let be.
        assertEquals(Sung(1_234, listOf(HeardWord("[MUSIC]", 320))), listener.hear(null) { told += it; told.size == 1 })
        val again = 1_234L + SingingListener.AGAIN_SECONDS * 1000
        assertEquals(listOf(Sung(1_234, listOf(HeardWord("[MUSIC]", 320))), Sung(again, listOf(HeardWord("[MUSIC]", 320)))), told)
        assertEquals(listOf(16_000 * SingingListener.FIRST_SECONDS, 16_000 * SingingListener.FIRST_SECONDS, 16_000 * SingingListener.SECONDS), lengths)
    }

    @Test
    fun askedEachTimeTheFirstSecondsAreStillHeardAgainOnlyOnce() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val lengths = mutableListOf<Int>()
        val listener = listener(microphone, hearing = { samples, _ -> lengths += samples.size; listOf(HeardWord("[MUSIC]", 320)) })
        val told = mutableListOf<Sung>()
        listener.hear(null) { told += it; true }
        val again = 1_234L + SingingListener.AGAIN_SECONDS * 1000
        assertEquals(listOf(1_234L, again), told.map { it.startedAtMs })
        assertEquals(listOf(16_000 * SingingListener.FIRST_SECONDS, 16_000 * SingingListener.FIRST_SECONDS, 16_000 * SingingListener.SECONDS), lengths)
    }

    @Test
    fun theSecondsHeardAgainAreThoseFromAFewSecondsIn() = runBlocking {
        // Each second of sound says which second it is.
        val microphone = FakeMicrophone().apply { repeat(SingingListener.SECONDS) { second -> playSecond(second) } }
        val starts = mutableListOf<Float>()
        val listener = listener(microphone, hearing = { samples, _ -> starts += samples[0]; listOf(HeardWord("[MUSIC]", 320)) })
        listener.hear(null) { true }
        assertEquals(listOf(0f, SingingListener.AGAIN_SECONDS / 32768f, 0f), starts)
    }

    @Test
    fun soundEndingJustAsTheSecondsToHearAgainAreInStillHearsThem() = runBlocking {
        val told = mutableListOf<Sung>()
        val microphone = FakeMicrophone().apply { play((SingingListener.AGAIN_SECONDS + SingingListener.FIRST_SECONDS).toDouble()); end() }
        assertNull(listener(microphone).hear(null) { told += it; true })
        assertEquals(2, told.size)
    }

    @Test
    fun soundEndingBeforeTheSecondsToHearAgainAreInEndsTheHearing() = runBlocking {
        val told = mutableListOf<Sung>()
        // Without waiting for them: it ends at all.
        assertNull(withTimeout(5_000) { listener(FakeMicrophone().apply { play(SingingListener.FIRST_SECONDS + 1.0); end() }).hear(null) { told += it; true } })
        assertEquals(1, told.size)
    }

    @Test
    fun aPhoneThatWontShareItsSoundFetchesNoModel() = runBlocking {
        var asked = 0
        assertNull(listener(FakeMicrophone(works = false), modelAsked = { asked++ }).hear(null, null))
        assertEquals(0, asked)
    }

    @Test
    fun withoutTheModelNothingsHeard() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val words = FakeWords(listOf(HeardWord("Oh", 320)))
        val listener = listener(microphone, model = null, hearing = words)
        assertNull(listener.hear(null, null))
        assertTrue(microphone.closed)
        assertNull(words.samples)
        // It's the model that was missed, so it can be offered.
        assertTrue(listener.missesModel)
    }

    @Test
    fun noSoundAtAllIsNotListenedTo() = runBlocking {
        // A phone turned all the way down gives only zeros.
        val microphone = FakeMicrophone().apply { repeat(SingingListener.SECONDS) { playSecond(0) }; play(SingingListener.SECONDS.toDouble()) }
        val words = FakeWords(listOf(HeardWord("Oh", 320)))
        val listener = listener(microphone, hearing = words)
        assertNull(listener.hear(null, null))
        assertTrue(listener.heardNoSound)
        assertFalse(listener.missesModel)
        // The speech model wasn't run on it.
        assertNull(words.samples)
        // Sound again, it's heard as ever.
        assertNotNull(listener.hear(null, null))
        assertFalse(listener.heardNoSound)
    }

    @Test
    fun aPhoneThatGivesNoRecordingHasNoSoundToHearEither() = runBlocking {
        // It won't share its sound at all.
        val unshared = listener(FakeMicrophone(works = false))
        assertNull(unshared.hear(null, null))
        assertTrue(unshared.heardNoSound)
        // Or its sound ends before a while is in, as silence that isn't taken for sound does.
        val short = listener(FakeMicrophone().apply { play(1.0); end(); play(SingingListener.SECONDS.toDouble()) })
        assertNull(short.hear(null, null))
        assertTrue(short.heardNoSound)
        assertNotNull(short.hear(null, null))
        assertFalse(short.heardNoSound)
    }

    @Test
    fun theModelIsMissedOnlyWhenItWasWantedAndWasntThere() = runBlocking {
        // A phone that won't share its sound never got as far as wanting it.
        val silent = listener(FakeMicrophone(works = false), model = null)
        silent.hear(null, null)
        assertFalse(silent.missesModel)
        // Missed once, then there: it's no longer missed.
        var model: File? = null
        val listener = SingingListener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()); play(SingingListener.SECONDS.toDouble()) }, { model }, { FakeWords(listOf(HeardWord("Oh", 320))) }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })
        listener.hear(null, null)
        assertTrue(listener.missesModel)
        model = File("model")
        listener.hear(null, null)
        assertFalse(listener.missesModel)
    }

    @Test
    fun missingTheModelIsClearedWhenTheNextTryGetsNoSound() = runBlocking {
        var open = true
        val recording = FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }
        val microphone = Microphone { if (open) recording.open() else null }
        val listener = SingingListener(microphone, { null }, { null }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L })
        assertNull(listener.hear(null, null))
        assertTrue(listener.missesModel)
        assertFalse(listener.heardNoSound)
        // Sound stops opening on the next try: no sound, not a missing model.
        open = false
        assertNull(listener.hear(null, null))
        assertFalse(listener.missesModel)
        assertTrue(listener.heardNoSound)
    }

    @Test
    fun whatsHeardIsKeptWhereTheTimingCheckAsks() = runBlocking<Unit> {
        val dir = createTempDirectory().toFile()
        val listener = SingingListener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, { File("model") }, { FakeWords(listOf(HeardWord("Oh", 320))) }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { 1_234L }, keepTo = dir)
        listener.hear(null, null)
        // As heard, from when it started: 16 kHz, 16 bits, little-endian.
        val kept = File(dir, "heard-1234.pcm").readBytes()
        assertEquals(16_000 * 2 * SingingListener.SECONDS, kept.size)
        assertEquals(99, kept[198].toInt())
        assertEquals(0, kept[199].toInt())
        dir.deleteRecursively()
    }

    @Test
    fun theModelIsFetchedByHandThroughTheListener() = runBlocking {
        val fetched = SingingListener(FakeMicrophone(), { null }, { null }, Dispatchers.Unconfined, Dispatchers.Unconfined, fetch = { File("model") }, fetchIfAllowed = { File("model") })
        assertTrue(fetched.fetchModel())
        assertTrue(fetched.fetchModelIfAllowed())
        val failed = SingingListener(FakeMicrophone(), { null }, { null }, Dispatchers.Unconfined, Dispatchers.Unconfined, fetch = { null }, fetchIfAllowed = { null })
        assertFalse(failed.fetchModel())
        assertFalse(failed.fetchModelIfAllowed())
        // Without a way to fetch it, nothing is.
        val none = SingingListener(FakeMicrophone(), { null }, { null })
        assertFalse(none.fetchModel())
        assertFalse(none.fetchModelIfAllowed())
    }

    @Test
    fun soundThatEndsTooSoonIsntHeard() = runBlocking {
        val microphone = FakeMicrophone().apply { play(SingingListener.SECONDS - 1.0); end() }
        val words = FakeWords(listOf(HeardWord("Oh", 320)))
        assertNull(listener(microphone, hearing = words).hear(null, null))
        assertTrue(microphone.closed)
        assertNull(words.samples)
    }

    @Test
    fun soundGivenInPiecesIsHeardWhole() = runBlocking {
        // Pieces that don't fill the reads evenly: the last read takes only what's left.
        val microphone = FakeMicrophone().apply { play(7.0001); play(13.0) }
        val words = FakeWords(listOf(HeardWord("Oh", 320)))
        assertEquals(1, checkNotNull(listener(microphone, hearing = words).hear(null, null)) { "Expected listener(microphone, hearing = words).hear(null, null) to be non-null" }.words.size)
        assertEquals(16_000 * SingingListener.SECONDS, checkNotNull(words.samples) { "Expected words.samples to be non-null" }.size)
    }

    @Test
    fun soundThatStopsComingIsntHeard() = runBlocking(Dispatchers.Default) {
        val silent = Microphone {
            object : Recording {
                override fun read(buffer: ShortArray, offset: Int, count: Int) = 0
                override fun close() = Unit
            }
        }
        // Off the test's own thread and bounded, so a recording that only ever gives nothing ends at all.
        assertNull(withTimeout(5_000) { listener(silent).hear(null, null) })
    }

    @Test
    fun aWhileWithNoWordsInItIsHeardAsNoneSung() = runBlocking {
        // whisper.cpp gives nothing for music with no voice, as an intro: heard, with nothing sung, which isn't a while that couldn't be heard.
        val words = FakeWords(emptyList())
        val listener = listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = words)
        assertEquals(Sung(1_234, emptyList()), listener.hear(null, null))
        assertFalse(listener.missesModel)
        assertFalse(listener.heardNoSound)
        assertTrue(words.closed)
    }

    @Test
    fun aWhileTheModelFailsToMakeOutIsntHeard() = runBlocking {
        // whisper.cpp failing on it, as out of memory, isn't music with no voice: nothing's heard, not nothing sung.
        val failing = object : WordHearing, Closeable {
            var closed = false
            override fun words(samples: FloatArray, language: String?): List<HeardWord>? = null
            override fun close() {
                closed = true
            }
        }
        val told = mutableListOf<Sung>()
        assertNull(listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = failing).hear(null) { told += it; false })
        // Its first seconds failed too, so they tell nothing either.
        assertTrue(told.isEmpty())
        assertTrue(failing.closed)
    }

    @Test
    fun aModelThatWontLoadHearsNothing() = runBlocking {
        assertNull(listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = null).hear(null, null))
        // One that isn't closed needn't be.
        val open = WordHearing { _, _ -> listOf(HeardWord("Oh", 320)) }
        assertEquals(1, checkNotNull(listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = open).hear(null, null)) { "Expected listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = open).hea... to be non-null" }.words.size)
    }

    @Test
    fun aModelThatFailsWhileHearingIsStillClosedIfItNeedsToBe() = runBlocking {
        val closing = object : WordHearing, Closeable {
            var closed = false
            override fun words(samples: FloatArray, language: String?): List<HeardWord> = error("no ears")
            override fun close() {
                closed = true
            }
        }
        val failed = runCatching { listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = closing).hear(null, null) }
        assertEquals("no ears", failed.exceptionOrNull()?.message)
        assertTrue(closing.closed)
        // One that isn't closed needn't be, and fails the same.
        val open = WordHearing { _, _ -> error("no ears either") }
        val failedOpen = runCatching { listener(FakeMicrophone().apply { play(SingingListener.SECONDS.toDouble()) }, hearing = open).hear(null, null) }
        assertEquals("no ears either", failedOpen.exceptionOrNull()?.message)
    }

    @Test
    fun linesFarOffAreFoundWhateverHowTheyAreTimedAndAFewWordsElsewhereDontSplitThem() {
        // Lines that end as well as start are found the same.
        val ending = verseAndChorus.map { it.copy(endMs = it.timeMs + 2_500) }
        assertEquals(23_600L, SungAlignment.shiftMs(heard(ending.take(5), 23_600), fromTheStart, ending))
        // Lines timed word by word are found by their words.
        val wordByWord = verse(0).map { line -> line.copy(words = line.text.split(' ').mapIndexed { index, word -> TimedWord(line.timeMs + index * 400, "$word ") }) } + filler
        val heardLate = Sung(0, wordByWord.dropLast(1).flatMap { line -> line.words.map { HeardWord(it.text.trim(), it.timeMs + 30_400) } })
        assertEquals(30_000L, SungAlignment.shiftMs(heardLate, fromTheStart, wordByWord))
        // A chorus sung twice, with the line before it only once: the second time is a lesser place for the words to be.
        assertEquals(20_000L, SungAlignment.shiftMs(heard(verseAndChorus.subList(2, 11), 20_000), fromTheStart, verseAndChorus))
    }

    @Test
    fun wordsHeardWhereNoLineIsTimedPlaceNoLine() {
        val sung = heard(song.take(2), 100_000)
        assertEquals(emptyMap<Int, Long>(), SungAlignment.linesMs(sung, fromTheStart, song, 0))
    }

    @Test
    fun aSingleWordHeardOfTheSongIsntEnoughToFindLinesFarOff() {
        assertNull(SungAlignment.shiftMs(Sung(0, listOf(HeardWord("Every", 500))), fromTheStart, verseAndChorus))
    }

    /** Twelve lines five seconds apart, no word in two of them. */
    private val takeLines = timed(
        "amber lanterns drift slowly home", "brave sailors whistle under clouds", "crimson rivers carry fallen leaves",
        "dusty roads remember quiet footsteps", "eager sparrows gather near windows", "frozen meadows sparkle beneath moonlight",
        "gentle thunder rolls across valleys", "hollow bells echo through canyons", "ivory towers lean toward oceans",
        "jagged cliffs guard sleeping harbors", "kindred spirits wander lonely streets", "lucky stars shine above deserts",
        gapMs = 5_000,
    )

    /**
     * The [at]th word of the [index]th of [all], heard [shiftMs] later than it's timed, about where it is in its line,
     * as a line timed as a whole is guessed: its words spread by their letters over most of its time.
     */
    private fun wordOf(all: List<LyricLine>, index: Int, at: Int, shiftMs: Long): HeardWord {
        val line = all[index]
        val words = line.text.split(' ')
        val sungFor = all[index + 1].timeMs - line.timeMs
        return HeardWord(words[at], line.timeMs + shiftMs + SungAlignment.HEARD_LATE_MS + sungFor * words.take(at).sumOf { it.length } * 4 / 5 / words.sumOf { it.length })
    }

    /** The middle three words of each of [lines] in [all], heard [shiftMs] later than they're timed. */
    private fun middles(all: List<LyricLine>, lines: List<Int>, shiftMs: Long) = Sung(0, lines.flatMap { index -> (1..3).map { wordOf(all, index, it, shiftMs) } })

    private fun corroborated(earlier: Sung, sung: Sung, lines: List<LyricLine> = takeLines) =
        SungAlignment.corroboratedMs(earlier, fromTheStart, sung, fromTheStart, lines)

    @Test
    fun twoWhilesThatEachHeardTooLittleAgreeHowFarOffTheLinesAre() {
        val earlier = middles(takeLines, listOf(2, 3), 23_600)
        val later = middles(takeLines, listOf(6, 7), 23_600)
        // Neither tells alone.
        assertNull(SungAlignment.shiftMs(earlier, fromTheStart, takeLines))
        assertNull(SungAlignment.shiftMs(later, fromTheStart, takeLines))
        assertEquals(23_600L, corroborated(earlier, later))
        // Earlier too.
        assertEquals(-17_300L, corroborated(middles(takeLines, listOf(4, 5), -17_300), middles(takeLines, listOf(9, 10), -17_300)))
        // Heard while the song was elsewhere, where it was is what counts.
        assertEquals(23_600L, SungAlignment.corroboratedMs(Sung(5_000, earlier.words), { it - 5_000 }, Sung(9_000, later.words), { it - 9_000 }, takeLines))
    }

    @Test
    fun twoWhilesDontAgreeOnAChorusSungAsMuchElsewhere() {
        // Lines 2 and 3 sung again a minute later: the earlier while could be either.
        val lines = (takeLines + timed(takeLines[2].text, takeLines[3].text, "ooh ooh", startMs = 70_000, gapMs = 5_000)).sortedBy { it.timeMs }
        assertNull(corroborated(middles(lines, listOf(2, 3), 23_600), middles(lines, listOf(6, 7), 23_600), lines))
    }

    @Test
    fun twoWhilesHearingDifferentLinesOfAChorusSungTwiceDontAgree() {
        val earlier = middles(takeLines, listOf(2, 3), 23_600)
        val later = middles(takeLines, listOf(4, 5), 23_600)
        assertEquals(23_600L, corroborated(earlier, later))
        // Lines 2 to 5 sung again a minute later: each while hears lines of its own, but both could be either chorus.
        val lines = (takeLines + timed(*takeLines.subList(2, 6).map { it.text }.toTypedArray(), "ooh ooh", startMs = 70_000, gapMs = 5_000)).sortedBy { it.timeMs }
        assertNull(corroborated(middles(lines, listOf(2, 3), 23_600), middles(lines, listOf(4, 5), 23_600), lines))
    }

    @Test
    fun twoWhilesAgreeOnlyOnLinesOfTheirOwn() {
        // The later while hears the rest of a line the earlier one did.
        val earlier = Sung(0, middles(takeLines, listOf(2), 23_600).words + (1..2).map { wordOf(takeLines, 3, it, 23_600) })
        val later = Sung(0, (3..4).map { wordOf(takeLines, 3, it, 23_600) } + middles(takeLines, listOf(6, 7), 23_600).words)
        assertNull(corroborated(earlier, later))
        assertEquals(23_600L, corroborated(earlier, Sung(0, later.words.drop(2))))
        // Nor when one heard nothing of the lines, or neither did.
        assertNull(corroborated(Sung(0, listOf(HeardWord("nothing", 20_000), HeardWord("here", 20_300))), middles(takeLines, listOf(6, 7), 23_600)))
        assertNull(corroborated(Sung(0, listOf(HeardWord("nothing", 1_000))), Sung(0, listOf(HeardWord("here", 2_000)))))
        assertNull(corroborated(Sung(0, emptyList()), middles(takeLines, listOf(6, 7), 23_600)))
    }

    @Test
    fun twoWhilesMustBeHeardOneAfterTheOther() {
        // The later while starts before the earlier one ends.
        assertNull(corroborated(middles(takeLines, listOf(2, 7), 23_600), middles(takeLines, listOf(4, 5), 23_600)))
        // Starting the exact millisecond the earlier while ends is still one after the other; one ms sooner is not.
        val earlier = middles(takeLines, listOf(2, 3), 23_600)
        val later = middles(takeLines, listOf(6, 7), 23_600)
        val end = earlier.words.maxOf { it.atMs }
        assertEquals(23_600L, corroborated(earlier, Sung(0, listOf(HeardWord("gap", end)) + later.words)))
        assertNull(corroborated(earlier, Sung(0, listOf(HeardWord("gap", end - 1)) + later.words)))
    }

    @Test
    fun wordsHeardOneHereAndOneThereDontAgree() {
        // Only one word of each line, so none heard one after the other matches.
        fun single(lines: List<Int>) = Sung(0, lines.map { wordOf(takeLines, it, 1, 23_600) })
        assertNull(corroborated(single(listOf(2, 3, 4, 5)), single(listOf(7, 8, 9, 10))))
    }

    @Test
    fun fourWordsInEachWhileOverThreeLinesAreEnough() {
        // Two words of each of two lines, then four of a third.
        val earlier = Sung(0, (1..2).map { wordOf(takeLines, 2, it, 23_600) } + (1..2).map { wordOf(takeLines, 3, it, 23_600) })
        val later = (0..3).map { wordOf(takeLines, 6, it, 23_600) }
        assertEquals(23_600L, corroborated(earlier, Sung(0, later)))
        // Over two lines, they aren't.
        assertNull(corroborated(Sung(0, (0..3).map { wordOf(takeLines, 2, it, 23_600) }), Sung(0, later)))
    }

    @Test
    fun aWhileThatMakesOutTooFewWordsDoesntAgreeHoweverManyTheOtherDoes() {
        val later = (0..3).map { wordOf(takeLines, 6, it, 23_600) }
        // Three words in one while aren't enough, though the other made out four.
        val earlier = Sung(0, (1..2).map { wordOf(takeLines, 2, it, 23_600) } + (1..2).map { wordOf(takeLines, 3, it, 23_600) })
        assertNull(corroborated(earlier, Sung(0, later.dropLast(1))))
        // Nor two, as a couple of letters of a Japanese word are, though the other made out nine over three lines.
        assertNull(corroborated(middles(takeLines, listOf(2, 3, 4), 23_600), Sung(0, later.take(2))))
        assertNull(corroborated(Sung(0, (1..2).map { wordOf(takeLines, 2, it, 23_600) }), middles(takeLines, listOf(6, 7, 8), 23_600)))
    }

    @Test
    fun aWhileHeardBetterElsewhereDoesntAgree() {
        val earlier = middles(takeLines, listOf(2, 3, 4), 23_600)
        val later = (0..3).map { wordOf(takeLines, 6, it, 23_600) }
        assertEquals(23_600L, corroborated(earlier, Sung(0, later)))
        // Five words of a line sung later, heard as if it were 8 s off, are more than the later while heard here.
        assertNull(corroborated(earlier, Sung(0, later + (0..4).map { wordOf(takeLines, 10, it, 8_000) })))
        // Another offset exactly two seconds away is still the same place, not a rival one.
        val nearEarlier = Sung(
            0,
            listOf(wordOf(takeLines, 0, 0, 21_600)) +
                (1..3).map { wordOf(takeLines, 2, it, 22_600) } +
                (1..2).map { wordOf(takeLines, 3, it, 22_600) }
        )
        val nearLater = Sung(0, (0..3).map { wordOf(takeLines, 6, it, 23_600) } + wordOf(takeLines, 6, 4, 24_100))
        assertEquals(23_600L, corroborated(nearEarlier, nearLater))
    }

    @Test
    fun aWhileThatMatchesTheLinesTimedWhereItWasHeardStays() {
        // The words the earlier while makes out are sung one after the other in the line timed where it was heard too,
        // timed word by word further apart than heard, as a chorus sung again more slowly would be: they may be that
        // one, so the lines aren't moved.
        fun withEchoAt(slot: Int, words: List<String>) = takeLines.mapIndexed { index, line ->
            if (index != slot) line else LyricLine(line.timeMs, words.joinToString(" "), words.mapIndexed { at, word -> TimedWord(line.timeMs + at * 2_000L, word) })
        }
        val again = "rivers carry fallen roads remember quiet".split(' ')
        val lines = withEchoAt(7, again)
        val later = middles(lines, listOf(8, 9), 23_600)
        assertNull(corroborated(middles(lines, listOf(2, 3), 23_600), later, lines))
        // Exactly half the earlier while's words matching in a run where timed still stays; fewer than half agrees.
        val halfLines = withEchoAt(7, again.take(3))
        assertNull(corroborated(middles(halfLines, listOf(2, 3), 23_600), middles(halfLines, listOf(8, 9), 23_600), halfLines))
        val lessLines = withEchoAt(7, again.take(2))
        assertEquals(23_600L, corroborated(middles(lessLines, listOf(2, 3), 23_600), middles(lessLines, listOf(8, 9), 23_600), lessLines))
        // Matching there less than half as well as far off, they agree.
        assertEquals(23_600L, corroborated(middles(lines, listOf(2, 3, 4, 5, 6), 23_600), later, lines))
        // Up to ten seconds off (MAX_SHIFT_MS), matching where timed does not hold the lines back; beyond ten seconds it does.
        val nearEcho = withEchoAt(4, again)
        assertEquals(9_600L, corroborated(middles(nearEcho, listOf(2, 3), 9_600), middles(nearEcho, listOf(8, 9), 9_600), nearEcho))
        assertNull(corroborated(middles(nearEcho, listOf(2, 3), 10_600), middles(nearEcho, listOf(8, 9), 10_600), nearEcho))
    }

    @Test
    fun corroboratedWhilesWhoseOwnLinesOverlapTheirWindowsStillAgree() {
        // Lines 8 s apart, sung 11 s late: each while's matched lines overlap its own hearing window,
        // as on Plastic Love, and must not count as a competing chorus timed at offset 0.
        val wide = takeLines.mapIndexed { index, line -> line.copy(timeMs = 4_000L + index * 8_000L) }
        assertEquals(11_000L, corroborated(middles(wide, listOf(2, 3), 11_000), middles(wide, listOf(7, 8), 11_000), wide))
    }

    @Test
    fun twoWhilesDontAgreeOnLinesSungOverAndOver() {
        // The same line sung four times in a row: the earlier while could be hearing any two of them.
        val lines = takeLines.mapIndexed { index, line -> if (index in 2..5) line.copy(text = takeLines[2].text) else line }
        assertNull(corroborated(middles(lines, listOf(2, 3), 23_600), middles(lines, listOf(8, 9), 23_600), lines))
    }

    /** The first three words of each of [lines] in [all], heard [shiftMs] later than they're timed: where each starts. */
    private fun firsts(all: List<LyricLine>, lines: List<Int>, shiftMs: Long) = lines.flatMap { index -> (0..2).map { wordOf(all, index, it, shiftMs) } }

    @Test
    fun linesHeardStartingAgreeHowFarOffMoreCloselyThanWordsGuessedInsideThem() {
        // Words inside the later while's lines are heard 1.2 s later than their letters guess, as a phrase sung with a rest can be.
        val later = middles(takeLines, listOf(6, 7, 8), 24_800)
        assertEquals(24_800L, corroborated(middles(takeLines, listOf(2, 3), 23_600), later))
        // Two lines heard from their starts say where they are.
        assertEquals(23_600L, corroborated(Sung(0, firsts(takeLines, listOf(2, 3), 23_600)), later))
        // So do lines heard starting near where the rest are, up to two seconds off, but not those heard further off.
        assertEquals(23_600L, corroborated(Sung(0, firsts(takeLines, listOf(0, 1), 21_600) + firsts(takeLines, listOf(2, 3), 23_600)), later))
        val anchor = (1..2).map { wordOf(takeLines, 4, it, 24_800) } + (1..2).map { wordOf(takeLines, 5, it, 24_800) }
        assertEquals(22_800L, corroborated(Sung(0, firsts(takeLines, listOf(2, 3), 22_800) + anchor), later))
        assertEquals(24_800L, corroborated(Sung(0, firsts(takeLines, listOf(2, 3), 22_799) + anchor), later))
    }

    @Test
    fun wordsAtTheEdgeOfTheOneSecondWindowStillCountInARun() {
        val wide = takeLines.mapIndexed { index, line ->
            if (index != 6) line else LyricLine(line.timeMs, line.text, line.text.split(' ').mapIndexed { at, word -> TimedWord(line.timeMs + at * 2_000L, word) })
        }
        val words = wide[6].text.split(' ')
        val base = wide[6].timeMs + 24_000L
        val atEdges = Sung(
            0,
            listOf(
                HeardWord(words[0], base + 1_000L),
                HeardWord(words[1], base + 2_000L),
                HeardWord(words[2], base + 4_000L),
                HeardWord(words[3], base + 6_000L - 1_000L),
            )
        )
        assertEquals(23_600L, corroborated(middles(wide, listOf(2, 3), 23_600), atEdges, wide))
    }

    @Test
    fun oneLineHeardFromItsStartAloneDoesntSayHowFarOff() {
        val earlier = firsts(takeLines, listOf(2), 23_600) + (1..3).map { wordOf(takeLines, 3, it, 23_600) }
        assertEquals(24_800L, corroborated(Sung(0, earlier), middles(takeLines, listOf(6, 7, 8), 24_800)))
    }

    private val modelBytes = "a model, as far as a test knows".toByteArray()
    private val modelSha = MessageDigest.getInstance("SHA-256").digest(modelBytes).joinToString("") { "%02x".format(it) }

    private fun whisper(fake: FakeSpotify, mayFetch: Boolean = true, sha256: String = modelSha) =
        WhisperModel(fake.client(), File(folder.root, "whisper"), { mayFetch }, Dispatchers.Unconfined, "https://models.test/tiny.bin", sha256)

    private fun serving(code: Int = 200) = FakeSpotify().apply {
        handler = { request -> FakeSpotify.html(request, String(modelBytes), code = code) }
    }

    @Test
    fun theModelIsFetchedOnceAndKept() = runBlocking {
        val fake = serving()
        assertNull(whisper(fake).ready())
        assertEquals(emptyList<String>(), fake.requestedUrls)
        val file = checkNotNull(whisper(fake).file()) { "Expected whisper(fake).file() to be non-null" }
        assertEquals(file, whisper(fake, mayFetch = false).ready())
        assertEquals(String(modelBytes), file.readText())
        assertEquals(listOf("https://models.test/tiny.bin"), fake.requestedUrls)
        assertEquals(listOf("ggml-tiny-q5_1.bin"), checkNotNull(checkNotNull(file.parentFile) { "Expected file.parentFile to be non-null" }.list()) { "Expected file.parentFile.list() to be non-null" }.toList())
        // Kept, it isn't fetched again, even where it couldn't be.
        assertEquals(file, whisper(fake, mayFetch = false).file())
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun theModelIsOnlyFetchedWhereItMayBe() = runBlocking {
        val fake = serving()
        assertNull(whisper(fake, mayFetch = false).file())
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun askedForByHandTheModelIsFetchedOnAnyNetworkAndKept() = runBlocking {
        val fake = serving()
        val file = checkNotNull(whisper(fake, mayFetch = false).fetchAnyway()) { "Expected whisper(fake, mayFetch = false).fetchAnyway() to be non-null" }
        assertEquals(String(modelBytes), file.readText())
        // There now, it's used without fetching it again.
        assertEquals(file, whisper(fake, mayFetch = false).fetchAnyway())
        assertEquals(file, whisper(fake, mayFetch = false).file())
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun oneNotAsTriedIsntKeptWhenFetchedByHandEither() = runBlocking {
        assertNull(whisper(serving(), mayFetch = false, sha256 = "0".repeat(64)).fetchAnyway())
        assertEquals(emptyList<String>(), checkNotNull(File(folder.root, "whisper").list()) { "Expected File(folder.root, \"whisper\").list() to be non-null" }.toList())
    }

    @Test
    fun aModelNotAsTriedOrNotThereIsntKept() = runBlocking {
        assertNull(whisper(serving(), sha256 = "0".repeat(64)).file())
        assertNull(whisper(serving(code = 404)).file())
        assertNull(whisper(FakeSpotify().apply { handler = { FakeSpotify.brokenBody(it) } }).file())
        assertEquals(emptyList<String>(), checkNotNull(File(folder.root, "whisper").list()) { "Expected File(folder.root, \"whisper\").list() to be non-null" }.toList())
    }

    @Test
    fun theModelIsWhisperCppsTinyOne() {
        assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin", WhisperModel.URL)
        assertEquals("818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7", WhisperModel.SHA256)
        assertEquals(32_152_673L, WhisperModel.SIZE)
    }

    @Test
    fun aVoiceIsHeardSingingUnlessTheModelGoesRoundOnOneWord() {
        fun sung(vararg words: String) = Sung(0, words.mapIndexed { at, text -> HeardWord(text, at * 500L) })
        assertTrue(sung("(upbeat music)", "Hold", "the", "light").sings)
        // Two of one word is a little singing.
        assertTrue(sung("Oh,", "oh,").sings)
        // Music alone, or rain heard as one word over and over, is no one singing.
        assertFalse(sung("[Music]").sings)
        assertFalse(sung("(rain)", "H3B", "H3B", "H3B", "H3B").sings)
        // Three of one word is the model going round. A mark between them is not another word.
        assertFalse(sung("H3B", "H3B", "H3B").sings)
        assertFalse(sung("H3B", "...", "H3B", "H3B").sings)
        assertFalse(sung("[Music]H3B", "H3B", "(rain)", "H3B").sings)
        assertFalse(sung().sings)
    }
}

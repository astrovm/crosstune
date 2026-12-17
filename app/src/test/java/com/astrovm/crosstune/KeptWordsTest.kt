package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class KeptWordsTest {

    private val lines = listOf(
        LyricLine(1_000, "晴れた日に", words = listOf(TimedWord(1_000, "晴れた"), TimedWord(1_600, "日に")), endMs = 2_400),
        LyricLine(3_000, "Walking down the river road")
    )

    private val all = KeptWords(
        lyrics = "晴れた日に\nWalking down the river road",
        lines = lines,
        synced = true,
        found = LyricsFinder.Lyrics.Found("晴れた日に\nWalking down the river road", lines, lengthMs = 200_000, source = "netease, timed by lrclib", timesBorrowed = true),
        foundLines = lines.take(1),
        japanese = listOf("晴れた日に"),
        syncPoints = listOf(SyncPoint(1_000, 1_250)),
        learning = Learning(
            script = Script.JAPANESE,
            // A reading UtaTen put right says so again.
            lines = listOf(LineReading(listOf(Ruby("晴", "は"), Ruby("れた"), Ruby("日", "ひ", Reader.SUNG), Ruby("に")), "はれたひに", "hareta hi ni", typed = "hareta hi ni")),
            translations = listOf("On a sunny day", null),
            fromRomaji = true
        ),
        madeWith = "[en, [], true]",
        chords = ChordsState(tried = true, sheet = ChordSheet(listOf(SheetLine("Walking down", listOf(Chord(0, "G"), Chord(8, "C")))), capo = 2, site = ChordSite.ULTIMATE_GUITAR, url = "https://tabs.ultimate-guitar.com/tab/demo-1")),
        pace = 0.97
    )

    @Test
    fun wordsKeptOnDiskWithALengthOfNothingHaveNoLength() {
        fun keptLasting(ms: Long) = KeptWords.from(JSONObject(all.json()).apply { getJSONObject("found").put("lengthMs", ms) }.toString())?.found
        assertNull(keptLasting(0)?.lengthMs)
        assertEquals(true, keptLasting(0)?.timedFor(200_000))
        assertEquals(1L, keptLasting(1)?.lengthMs)
    }

    @Test
    fun wordsKeptOnDiskSayWhetherTheirTimesWereBorrowed() {
        // Put back by another sheet's lines, with nothing in the source to say so.
        val rushed = all.copy(found = all.found?.copy(source = LyricsFinder.NETEASE, timesBorrowed = true))
        assertEquals(true, KeptWords.from(rushed.json())?.found?.timesBorrowed)
        val own = all.copy(found = all.found?.copy(source = LyricsFinder.NETEASE, timesBorrowed = false))
        assertEquals(false, KeptWords.from(own.json())?.found?.timesBorrowed)
        // Kept before that was said, words timed by LRCLIB say so in their source.
        val older = JSONObject(all.json()).apply { getJSONObject("found").remove("borrowed") }
        assertEquals(true, KeptWords.from(older.toString())?.found?.timesBorrowed)
    }

    @Test
    fun aSheetThatKeptTwoRowsInOneRestoredVerseIsLookedUpAgain() {
        for (broken in listOf("晴れ\nた日に", "晴れ\rた日に")) {
            assertEquals(null, KeptWords.from(all.copy(japanese = listOf(broken)).json()))
        }
    }

    @Test
    fun wordsKeptOnDiskReadBackAsTheyWereLeft() {
        for (canPreview in listOf(null, false, true)) {
            val words = all.copy(canPreview = canPreview)
            val back = checkNotNull(KeptWords.from(words.json()))
            assertEquals(words, back)
            // The lyrics screen reads this list when it puts the restored Japanese back in time.
            assertEquals(listOf("晴れた日に"), back.japanese)
        }
    }

    @Test
    fun humanRubyThatAgreedWithTheDictionaryStillProtectsTheWordAfterReopening() {
        val line = all.learning.lines.single()
        val base = line.copy(parts = line.parts.map { it.copy(by = null) })
        val kept = all.copy(
            learning = all.learning.copy(lines = listOf(base)),
            humanReadings = listOf(ReadingFix(0, "日", "ひ", Reader.SUNG)),
        )
        val restored = checkNotNull(KeptWords.from(kept.json()))
        assertEquals(kept, restored)
        val heard = HeardReading(0, "晴れた".length, "日", "ひ", "にち")
        assertEquals(listOf(base), withHeardReadings(restored.learning.lines, listOf(heard), restored.humanReadings))
    }

    @Test
    fun aSheetKeptBeforeSheetsWereReadAsTheyAreNowIsLookedUpAgain() {
        // Kept by a version that read sheets otherwise, or before the version was kept: the words stay, the chords go.
        for (older in listOf<Int?>(ChordFinder.CACHE_VERSION - 1, null)) {
            val json = JSONObject(all.json()).apply { if (older == null) remove("chordsVersion") else put("chordsVersion", older) }
            assertEquals(all.copy(chords = ChordsState()), KeptWords.from(json.toString()))
        }
    }

    @Test
    fun wordsWithNothingWorkedOutForThemReadBackSo() {
        val bare = KeptWords("Hello", listOf(LyricLine(0, "Hello")), false, null, emptyList(), null, emptyList(), Learning(), "[]", ChordsState())
        assertEquals(bare, KeptWords.from(bare.json()))
    }

    @Test
    fun sourceWordsKeepTheOriginalTextBeforeRestoration() {
        val restored = all.copy(found = all.found?.copy(words = "Hareta hi ni\nWalking down the river road"))
        assertEquals("Hareta hi ni\nWalking down the river road", restored.sourceWords)
        val bare = KeptWords("Hello", listOf(LyricLine(0, "Hello")), false, null, emptyList(), null, emptyList(), Learning(), "[]", ChordsState())
        assertEquals("Hello", bare.sourceWords)
    }

    @Test
    fun readingsKeptOverKanaAmongKanjiReadBackOverTheKanjiOnly() {
        val flying = all.copy(learning = all.learning.copy(lines = listOf(LineReading(listOf(Ruby("飛び立", "とびた"), Ruby("つ")), "とびたつ", "tobitatsu"))))
        val back = checkNotNull(KeptWords.from(flying.json())) { "Expected flying words to be restored" }
        assertEquals(listOf(Ruby("飛", "と"), Ruby("び"), Ruby("立", "た"), Ruby("つ")), back.learning.lines.single().parts)
    }

    @Test
    fun readingsKeptOverKanaTheySpellAnotherWayReadBackOverTheKanjiOnly() {
        val today = all.copy(learning = all.learning.copy(lines = listOf(LineReading(listOf(Ruby("今日は", "こんにちわ")), "こんにちわ", "konnichiwa"))))
        val back = checkNotNull(KeptWords.from(today.json())) { "Expected today's words to be restored" }
        assertEquals(listOf(Ruby("今日", "こんにち"), Ruby("は", "わ")), back.learning.lines.single().parts)
    }

    @Test
    fun aReadingPutRightByWhatThisVersionDoesntKnowReadsBackAsTheDictionarys() {
        val back = checkNotNull(KeptWords.from(all.json().replace("\"utaten\"", "\"klingon\""))) { "Expected words with an unknown source to be restored" }
        assertEquals(Ruby("日", "ひ"), back.learning.lines.single().parts[2])
    }

    @Test
    fun wordsKeptBeforeTheirPaceWasGoOnAsTimed() {
        val before = org.json.JSONObject(all.json()).apply { remove("pace") }.toString()
        assertEquals(all.copy(pace = 1.0), KeptWords.from(before))
    }

    @Test
    fun readingsKeptBeforeTheyCouldBeUnfinishedAreReadAgainOnce() {
        val before = org.json.JSONObject(all.json()).apply { remove("readingsUnfinished") }.toString()
        assertEquals(true, KeptWords.from(before)?.learning?.readingsUnfinished)
        // Kept since, they're as they were left.
        assertEquals(false, KeptWords.from(all.json())?.learning?.readingsUnfinished)
    }

    @Test
    fun onlyFinishedJapaneseReadingsOfTheSameKindOfSheetCanBeReusedWithoutChatGpt() {
        val song = MusicMetadata("Demo", "Band")
        val finished = all.learning.copy(fromRomaji = false)
        for (notReusable in listOf(all.learning, finished.copy(script = null), finished.copy(readingsUnfinished = true), finished.copy(lines = emptyList()))) {
            assertNull(keptReadingsWithoutChatGpt(song, notReusable))
        }
        assertEquals(listOf(LyricsFinder.cacheVersion(song), Readings.VERSION).toString(), keptReadingsWithoutChatGpt(song, finished))
        val instrumental = song.copy(album = "Demo (Instrumentals)")
        assertEquals(listOf(LyricsFinder.cacheVersion(instrumental), Readings.VERSION).toString(), keptReadingsWithoutChatGpt(instrumental, finished))
    }

    @Test
    fun wordsThatCantBeReadAreWorkedOutAgain() {
        assertNull(KeptWords.from("not json"))
        assertNull(KeptWords.from("{}"))
        // A script this version doesn't know.
        assertNull(KeptWords.from(all.json().replace("\"JAPANESE\"", "\"KLINGON\"")))
    }
}

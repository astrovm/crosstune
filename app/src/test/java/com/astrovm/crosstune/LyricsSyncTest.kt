package com.astrovm.crosstune

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Runs under Robolectric for SharedPreferences and the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class LyricsSyncTest {

    private val lines = listOf(LyricLine(10_000, "One"), LyricLine(20_000, "Two"), LyricLine(30_000, "Three"), LyricLine(40_000, "Four"))
    private val song = MusicMetadata("Asphalt Lady (2018 Remix)", "S.Kiyotaka & Omega Tribe")
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("sync-test", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
    }

    @Test
    fun noLinePutInTimeLeavesTheWordsAsFound() {
        assertEquals(lines, LyricsSync.adjust(lines, emptyList()))
    }

    @Test
    fun withNoLinePutInTimeATimeIsWhereTheWordsSay() {
        assertEquals(12_345L, LyricsSync.timeOf(12_345L, emptyList()))
    }

    @Test
    fun oneLinePutInTimeMovesThemAll() {
        // "Two" was heard 3 seconds later than the words had it.
        val later = LyricsSync.adjust(lines, listOf(SyncPoint(20_000, 23_000)))
        assertEquals(listOf(13_000L, 23_000L, 33_000L, 43_000L), later.map { it.timeMs })
        // And sooner.
        assertEquals(listOf(8_000L, 18_000L, 28_000L, 38_000L), LyricsSync.adjust(lines, listOf(SyncPoint(20_000, 18_000))).map { it.timeMs })
        assertEquals(lines.map { it.text }, later.map { it.text })
    }

    @Test
    fun aLineTimedWordByWordMovesWithItsWords() {
        val line = LyricLine(20_000, "Two words", listOf(TimedWord(20_000, "Two "), TimedWord(20_500, "words")), endMs = 21_000)
        val moved = LyricsSync.adjust(listOf(line), listOf(SyncPoint(20_000, 23_000))).single()
        assertEquals(listOf(23_000L, 23_500L), moved.words.map { it.timeMs })
        // Where it ends moves too; one with no end of its own stays so.
        assertEquals(24_000L, moved.endMs)
        assertEquals(null, LyricsSync.adjust(listOf(line.copy(endMs = null)), listOf(SyncPoint(20_000, 23_000))).single().endMs)
        assertEquals(line.words.map { it.text }, moved.words.map { it.text })
    }

    @Test
    fun anAutomaticCorrectionCannotExtrapolateTheLongerTakesEndingIntoTheRecording() {
        val ending = LyricLine(40_000, "Last words", listOf(TimedWord(40_000, "Last "), TimedWord(40_500, "words")), 41_000)
        val sheet = lines.take(3) + ending
        val points = listOf(SyncPoint(20_000, 10_000))
        // The words' take is 60 s: moved 10 s earlier it still ends 20 s past this 30 s recording.
        val limited = LyricsSync.adjust(sheet, points, durationMs = 30_000, takeMs = 60_000)
        assertEquals(listOf(0L, 10_000L, 30_000L, 40_000L), limited.map { it.timeMs })
        assertEquals(ending, limited.last())
        assertEquals(sheet, LyricsSync.adjust(sheet, emptyList(), durationMs = 30_000, takeMs = 60_000))
        // A known faster recording can place the ending before its own end without an offset's guess.
        assertEquals(20_000L, LyricsSync.adjust(sheet, points, pace = 0.5, durationMs = 30_000, takeMs = 60_000).last().timeMs)
        // Moving later never brings an impossible timestamp into the recording.
        assertEquals(50_000L, LyricsSync.adjust(sheet, listOf(SyncPoint(20_000, 30_000)), durationMs = 30_000, takeMs = 60_000).last().timeMs)
    }

    @Test
    fun aTakeLongerOnlyByWhereItsWordsStartBringsItsEndingIn() {
        val ending = LyricLine(40_000, "Last words", listOf(TimedWord(40_000, "Last "), TimedWord(40_500, "words")), 41_000)
        val sheet = lines.take(3) + ending
        val points = listOf(SyncPoint(20_000, 10_000))
        // A 41 s take heard 10 s earlier ends with this 30 s recording, give or take a copy's rounding: its last line is in it.
        assertEquals(30_000L, LyricsSync.adjust(sheet, points, durationMs = 30_000, takeMs = 41_000).last().timeMs)
        assertEquals(30_000L, LyricsSync.adjust(sheet, points, durationMs = 30_000, takeMs = 43_000).last().timeMs)
        assertEquals(40_000L, LyricsSync.adjust(sheet, points, durationMs = 30_000, takeMs = 43_001).last().timeMs)
        // Not knowing the take's length, there's no telling it has a stretch this recording doesn't.
        assertEquals(30_000L, LyricsSync.adjust(sheet, points, durationMs = 30_000).last().timeMs)
    }

    @Test
    fun aLineKeptPastASlowerRecordingsEndStaysPastIt() {
        // At 1.05 the line at 300 s is sung at 315 s, past this 309 s recording; heard 10 s earlier, it'd land at 300 s, inside it.
        val line = LyricLine(300_000, "Last words", listOf(TimedWord(300_000, "Last "), TimedWord(302_000, "words")), 304_000)
        val kept = LyricsSync.adjust(listOf(line), listOf(SyncPoint(100_000, 90_000)), pace = 1.05, durationMs = 309_000, takeMs = 477_000).single()
        assertEquals(315_000L, kept.timeMs)
        assertEquals(listOf(315_000L, 317_100L), kept.words.map { it.timeMs })
        assertEquals(319_200L, kept.endMs)
    }

    @Test
    fun aCorrectionThatLeavesTheLineInPlaceStillMovesItsWords() {
        val line = LyricLine(250_000, "Last words", listOf(TimedWord(251_000, "Last words")), 252_000)
        val points = listOf(SyncPoint(0, 5_000), SyncPoint(100_000, 103_000))
        val corrected = LyricsSync.adjust(listOf(line), points, durationMs = 240_000, takeMs = 300_000).single()
        assertEquals(250_000L, corrected.timeMs)
        assertEquals(250_980L, corrected.words.single().timeMs)
        assertEquals(251_960L, corrected.endMs)
    }

    @Test
    fun linesBeyondTheRecordingCanStillBePlacedByEvidenceThere() {
        val points = listOf(SyncPoint(20_000, 10_000), SyncPoint(40_000, 20_000))
        val moved = LyricsSync.adjust(lines, points, durationMs = 30_000, takeMs = 60_000)
        assertEquals(listOf(0L, 10_000L, 15_000L, 20_000L), moved.map { it.timeMs })
        // Before the recording's end, an unheard line still follows the correction.
        assertEquals(29_999L - 10_000, LyricsSync.adjust(listOf(LyricLine(29_999, "Before the end")), points.take(1), durationMs = 30_000, takeMs = 60_000).single().timeMs)
    }

    @Test
    fun betweenTwoLinesPutInTimeTheOthersStretchToFit() {
        // "One" is right, "Three" came 10 seconds later: "Two" falls halfway, past "Three" all move by 10.
        val points = listOf(SyncPoint(10_000, 10_000), SyncPoint(30_000, 40_000))
        assertEquals(listOf(10_000L, 25_000L, 40_000L, 50_000L), LyricsSync.adjust(lines, points).map { it.timeMs })
        // Before the first line put in time, the lines move with it.
        assertEquals(2_000L, LyricsSync.timeOf(5_000, listOf(SyncPoint(10_000, 7_000), SyncPoint(30_000, 40_000))))
    }

    @Test
    fun theFirstLinePutInTimeIsNotMovedByTheFittedPace() {
        val points = listOf(SyncPoint(0, 1_000), SyncPoint(100_000, 101_000), SyncPoint(200_000, 207_000))
        assertEquals(1_000L, LyricsSync.timeOf(0, points))
    }

    @Test
    fun pastTheLinesPutInTimeTheOthersGoOnAtTheirPace() {
        // Timed for a take sung 5% slower: each line heard a little off, but along one pace.
        val points = listOf(SyncPoint(10_000, 13_100), SyncPoint(20_000, 22_400), SyncPoint(40_000, 41_600))
        assertEquals(22_400L, LyricsSync.timeOf(20_000, points))
        assertEquals(60_585L, LyricsSync.timeOf(60_000, points))
        assertEquals(3_500L, LyricsSync.timeOf(0, points))
        // Just past the last, where the pace would put it before that one, it stays after it.
        assertEquals(41_000L, LyricsSync.timeOf(40_100, listOf(SyncPoint(10_000, 10_000), SyncPoint(20_000, 19_000), SyncPoint(40_000, 41_000))))
        // So far off a pace it's lines timed out of place: past the last, they keep to it.
        assertEquals(41_700L, LyricsSync.timeOf(40_100, listOf(SyncPoint(10_000, 10_000), SyncPoint(20_000, 20_000), SyncPoint(40_000, 41_600))))
        // Too close together to tell a pace, they keep to the nearest.
        assertEquals(51_600L, LyricsSync.timeOf(50_000, listOf(SyncPoint(30_000, 30_000), SyncPoint(40_000, 41_600))))
    }

    @Test
    fun linesDriftingExactlyAsFarAsTheyNeedToTellAPace() {
        // A second further off across them, 4% slower: past the last, it goes on at that pace.
        assertEquals(56_800L, LyricsSync.timeOf(55_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(35_000, 36_000))))
        // Just a second, to the ms: it's a pace all the same.
        assertEquals(53_312L, LyricsSync.timeOf(52_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(42_000, 43_000))))
        // Less, it's as far as two lines heard can be off from each other, not a pace: past the last, they keep to it.
        assertEquals(55_900L, LyricsSync.timeOf(55_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(35_000, 35_900))))
    }

    @Test
    fun linesAsFarFromTheKnownPaceAsATakeIsSungStillGoOnAtTheirOwn() {
        // Only a pace of 0 lets the lines lie along exactly 0.05 of it to the last bit; any other is off by one.
        assertEquals(4_000L, LyricsSync.timeOf(80_000, listOf(SyncPoint(0, 0), SyncPoint(40_000, 2_000)), 0.0))
        // A hair further off, it's lines timed out of place, and they go on at the known pace.
        assertEquals(2_002L, LyricsSync.timeOf(80_000, listOf(SyncPoint(0, 0), SyncPoint(40_000, 2_002)), 0.0))
    }

    @Test
    fun aRecordingKnownToPlayFasterGoesOnAtItsPacePastTheLinesPutInTime() {
        // Bizarre Love Triangle's upload plays 3.5% faster than the release its words are timed for.
        val pace = 1 / 1.035
        // One line heard: those after come sooner and sooner, those before later and later.
        assertEquals(50_000L + (100_000 * pace).toLong(), LyricsSync.timeOf(130_000, listOf(SyncPoint(30_000, 50_000)), pace))
        assertEquals(50_000L - (20_000 * pace).toLong(), LyricsSync.timeOf(10_000, listOf(SyncPoint(30_000, 50_000)), pace))
        // As it is with lines too close together to tell a pace of their own.
        assertEquals(41_600L + (10_000 * pace).toLong(), LyricsSync.timeOf(50_000, listOf(SyncPoint(30_000, 30_000), SyncPoint(40_000, 41_600)), pace))
        // Lines drifting from it far enough to tell, at a pace near it, go on at their own: they were heard.
        assertEquals(70_000L, LyricsSync.timeOf(70_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(60_000, 60_000)), pace))
        // Further from it than a take is sung, they were heard a little off, and it goes on at the known pace.
        assertEquals(36_000L + (20_000 * pace).toLong(), LyricsSync.timeOf(55_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(35_000, 36_000)), pace))
        // Between two lines put in time they still stretch to fit, and with none they're as timed.
        assertEquals(25_000L, LyricsSync.timeOf(20_000, listOf(SyncPoint(10_000, 10_000), SyncPoint(30_000, 40_000)), pace))
        assertEquals(lines, LyricsSync.adjust(lines, emptyList(), pace))
        assertEquals(listOf(10_000L, 10_000L + (10_000 * pace).toLong()), LyricsSync.adjust(lines.take(2), listOf(SyncPoint(10_000, 10_000)), pace).map { it.timeMs })
    }

    @Test
    fun linesHeardALittleOffDontStretchTheRestOfTheSong() {
        // Tell It to My Heart's first minute, heard: each line where it was heard, a few tenths apart.
        val points = listOf(SyncPoint(18_550, 18_530), SyncPoint(26_680, 26_450), SyncPoint(49_450, 48_940), SyncPoint(59_470, 58_870))
        // Its last line, two and a half minutes on, is as far off as the last heard, not 3 seconds early.
        assertEquals(213_550L, LyricsSync.timeOf(214_150, points))
    }

    @Test
    fun aLinePutInTimeAgainOrOutOfOrderReplacesWhatItContradicts() {
        var points = LyricsSync.with(emptyList(), SyncPoint(20_000, 23_000))
        points = LyricsSync.with(points, SyncPoint(40_000, 45_000))
        assertEquals(listOf(SyncPoint(20_000, 23_000), SyncPoint(40_000, 45_000)), points)
        // The same line again: the newer one counts.
        points = LyricsSync.with(points, SyncPoint(20_000, 21_000))
        assertEquals(listOf(SyncPoint(20_000, 21_000), SyncPoint(40_000, 45_000)), points)
        // "Three" heard after where "Four" was put: "Four" goes, so the words keep their order.
        points = LyricsSync.with(points, SyncPoint(30_000, 46_000))
        assertEquals(listOf(SyncPoint(20_000, 21_000), SyncPoint(30_000, 46_000)), points)
        // "One" heard after "Two" was: "Two" goes.
        points = LyricsSync.with(points, SyncPoint(10_000, 22_000))
        assertEquals(listOf(SyncPoint(10_000, 22_000), SyncPoint(30_000, 46_000)), points)
        // An earlier or later line heard at the same moment is no order at all.
        assertEquals(listOf(SyncPoint(20_000, 22_000), SyncPoint(30_000, 46_000)), LyricsSync.with(points, SyncPoint(20_000, 22_000)))
        assertEquals(listOf(SyncPoint(5_000, 22_000), SyncPoint(30_000, 46_000)), LyricsSync.with(points, SyncPoint(5_000, 22_000)))
        assertEquals(listOf(SyncPoint(10_000, 22_000), SyncPoint(30_000, 46_000)), LyricsSync.with(points, SyncPoint(10_000, 22_000)))
    }

    @Test
    fun twoLinesAtTheSameInstantKeepTheNewerMarkInEitherOrder() {
        val earlierLine = SyncPoint(10_000, 22_000)
        val laterLine = SyncPoint(20_000, 22_000)
        // With only two marks there is no third mark to expose a slip and hide the collision.
        assertEquals(listOf(laterLine), LyricsSync.with(listOf(earlierLine), laterLine))
        assertEquals(listOf(earlierLine), LyricsSync.with(listOf(laterLine), earlierLine))
    }

    @Test
    fun linesPutInTimeAreKeptForTheSameWordsOnly() {
        val store = LyricsSyncStore(prefs)
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
        val points = listOf(SyncPoint(10_000, 12_000), SyncPoint(30_000, 33_000))
        store.save(song, lines, points)
        assertEquals(points, LyricsSyncStore(prefs).load(song, lines))
        // The same song however its name is written.
        assertEquals(points, store.load(song.copy(title = "ASPHALT LADY (2018 REMIX)"), lines))
        // Other words for it, or another song, start over.
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines.dropLast(1)))
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines.map { it.copy(timeMs = it.timeMs + 1) }))
        assertEquals(emptyList<SyncPoint>(), store.load(MusicMetadata("Joanna", "S.Kiyotaka & Omega Tribe"), lines))
        // None left: nothing is kept.
        store.save(song, lines, emptyList())
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
        assertEquals("{}", prefs.getString("lyrics_sync", null))
    }

    @Test
    fun anUnconfirmedHearingIsKeptApartFromConfirmedTiming() {
        val store = LyricsSyncStore(prefs)
        val song = song.copy(recordingId = "player:one")
        assertNull(store.pending(song, lines))
        assertFalse(RecordingKey.identifiesRecording(song.copy(recordingId = "player:duration:180000")))
        store.rememberPending(song, lines, PendingShift(22_000, 40_000, 60_000))
        assertEquals(PendingShift(22_000, 40_000, 60_000), LyricsSyncStore(prefs).pending(song, lines))
        assertNull(store.pending(song, lines.dropLast(1)))
        assertNull(store.pending(song, lines.map { it.copy(timeMs = it.timeMs + 1) }))
        assertNull(store.pending(song.copy(recordingId = "player:another"), lines))
        assertNull(store.pending(song.copy(recordingId = null), lines))
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
        store.rememberPending(song, lines, PendingShift(23_000, 80_000, 100_000))
        assertEquals(PendingShift(23_000, 80_000, 100_000), store.pending(song, lines))
        store.clearPending(song)
        assertNull(store.pending(song, lines))
        store.clearPending(song)
        prefs.edit().putString("lyrics_sync_pending", "not json").commit()
        assertNull(store.pending(song, lines))
    }

    @Test
    fun timingSavedWithABlankPlayerIdSurvivesAnUpdateWithOrWithoutALink() {
        val store = LyricsSyncStore(prefs)
        val points = listOf(SyncPoint(10_000, 12_000))
        for (id in listOf("", "  ")) {
            val blank = song.copy(recordingId = id)
            val temporary = blank.copy(recordingId = "temporary")
            store.save(temporary, lines, points)
            val all = JSONObject(checkNotNull(prefs.getString("lyrics_sync", null)))
            val saved = all.remove(RecordingKey.of(temporary))
            val mainKey = "${SongNames.normalize(blank.title)}\u0000${SongNames.normalize(blank.artist)}\u0000$id"
            all.put(mainKey, saved)
            prefs.edit().putString("lyrics_sync", all.toString()).commit()
            assertEquals(points, store.load(blank, lines))
            assertEquals(points, store.load(blank.copy(url = "https://music.youtube.com/watch?v=abcdefghijk"), lines))
        }
    }

    @Test
    fun changingSheetsDiscardsPendingEvidenceEvenIfTheOldSheetReturns() {
        val store = LyricsSyncStore(prefs)
        val recording = song.copy(recordingId = "player:one")
        store.rememberPending(recording, lines, PendingShift(22_000, 40_000, 60_000))
        assertNull(store.pending(recording, lines.dropLast(1)))
        assertNull(store.pending(recording, lines))
    }

    @Test
    fun blankPlayerIdsUseTheLinkOnlyForPendingEvidence() {
        val store = LyricsSyncStore(prefs)
        val first = song.copy(recordingId = "", url = "https://music.youtube.com/watch?v=abcdefghijk")
        val second = first.copy(url = "https://music.youtube.com/watch?v=lmnopqrstuv")
        store.rememberPending(first, lines, PendingShift(22_000, 40_000, 60_000))
        assertNull(store.pending(second, lines))
        assertEquals(PendingShift(22_000, 40_000, 60_000), store.pending(first, lines))
    }

    @Test
    fun malformedPendingEvidenceCannotConfirmTiming() {
        val store = LyricsSyncStore(prefs)
        val song = song.copy(recordingId = "player:one")
        store.rememberPending(song, lines, PendingShift(22_000, 40_000, 60_000))
        val all = JSONObject(checkNotNull(prefs.getString("lyrics_sync_pending", "{}")))
        val saved = all.getJSONObject(RecordingKey.of(song))
        saved.put("offset", "invalid")
        prefs.edit().putString("lyrics_sync_pending", all.toString()).commit()
        assertNull(store.pending(song, lines))
        saved.put("offset", 22_000).remove("from")
        prefs.edit().putString("lyrics_sync_pending", all.toString()).commit()
        assertNull(store.pending(song, lines))
        saved.put("from", 40_000).remove("to")
        prefs.edit().putString("lyrics_sync_pending", all.toString()).commit()
        assertNull(store.pending(song, lines))
        saved.put("to", 40_000)
        prefs.edit().putString("lyrics_sync_pending", all.toString()).commit()
        assertNull(store.pending(song, lines))
    }

    @Test
    fun separateHearingsCanOccurInEitherOrder() {
        val first = PendingShift(1_000, 20_000, 60_000)
        val after = PendingShift(1_000, 60_000, 100_000)
        val overlap = PendingShift(1_000, 50_000, 90_000)
        assertTrue(first.separateFrom(after))
        assertTrue(after.separateFrom(first))
        assertFalse(first.separateFrom(overlap))
    }

    @Test
    fun oldestPendingEvidenceGoesFirst() {
        val store = LyricsSyncStore(prefs)
        repeat(200) { store.rememberPending(MusicMetadata("Song $it", "Artist", recordingId = "player:$it"), lines, PendingShift(22_000, 40_000, 60_000)) }
        assertEquals(PendingShift(22_000, 40_000, 60_000), store.pending(MusicMetadata("Song 0", "Artist", recordingId = "player:0"), lines))
        store.rememberPending(MusicMetadata("Song 200", "Artist", recordingId = "player:200"), lines, PendingShift(22_000, 40_000, 60_000))
        assertNull(store.pending(MusicMetadata("Song 0", "Artist", recordingId = "player:0"), lines))
        assertEquals(PendingShift(22_000, 40_000, 60_000), store.pending(MusicMetadata("Song 200", "Artist", recordingId = "player:200"), lines))
    }

    @Test
    fun unnamedRecordingsCannotSharePendingEvidence() {
        val store = LyricsSyncStore(prefs)
        store.rememberPending(song, lines, PendingShift(22_000, 40_000, 60_000))
        assertNull(store.pending(song, lines))
        assertFalse(prefs.contains("lyrics_sync_pending"))
        val linked = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        store.rememberPending(linked, lines, PendingShift(22_000, 40_000, 60_000))
        assertEquals(PendingShift(22_000, 40_000, 60_000), store.pending(linked, lines))
        val blankId = linked.copy(recordingId = "")
        val otherLink = blankId.copy(url = "https://music.youtube.com/watch?v=lmnopqrstuv")
        store.rememberPending(blankId, lines, PendingShift(24_000, 60_000, 80_000))
        assertEquals(PendingShift(24_000, 60_000, 80_000), store.pending(blankId, lines))
        assertNull(store.pending(otherLink, lines))
    }

    @Test
    fun aRecordingsPaceIsKeptWithItsLinesForTheSameWords() {
        val store = LyricsSyncStore(prefs)
        assertEquals(1.0, store.pace(song, lines), 0.0)
        // Known before any line is put in time, it's kept on its own.
        store.save(song, lines, emptyList(), 0.97)
        assertEquals(0.97, LyricsSyncStore(prefs).pace(song, lines), 0.0)
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
        // And with them, both.
        val points = listOf(SyncPoint(10_000, 12_000))
        store.save(song, lines, points, 0.97)
        assertEquals(points, store.load(song, lines))
        assertEquals(0.97, store.pace(song, lines), 0.0)
        // Other words for it go on as timed.
        assertEquals(1.0, store.pace(song, lines.dropLast(1)), 0.0)
        // Lines kept before the pace was go on as timed too.
        store.save(song, lines, points)
        assertEquals(1.0, store.pace(song, lines), 0.0)
        assertEquals(points, store.load(song, lines))
    }

    @Test
    fun whetherTheLinesWerePutInTimeByHandIsKeptWithThem() {
        val points = listOf(SyncPoint(10_000, 12_000))
        // Kept as an older Crosstune kept them, with nothing said of hands: not by hand.
        LyricsSyncStore(prefs).save(song, lines, points)
        assertFalse(checkNotNull(prefs.getString("lyrics_sync", null)).contains("hand"))
        assertFalse(LyricsSyncStore(prefs).byHand(song, lines))
        // By hand, read back on the next play, for these words only.
        LyricsSyncStore(prefs).save(song, lines, points, byHand = true)
        assertTrue(LyricsSyncStore(prefs).byHand(song, lines))
        assertFalse(LyricsSyncStore(prefs).byHand(song, lines.dropLast(1)))
        // Shazam's gap moved by hand leaves no point to keep, but that it was by hand is kept on its own.
        LyricsSyncStore(prefs).save(song, lines, emptyList(), byHand = true)
        assertTrue(LyricsSyncStore(prefs).byHand(song, lines))
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs).load(song, lines))
        // Put back as found, it's gone.
        LyricsSyncStore(prefs).save(song, lines, emptyList())
        assertFalse(LyricsSyncStore(prefs).byHand(song, lines))
    }

    /** Lines at [lines]' times, with the words of [texts]. */
    private fun worded(vararg texts: String) = lines.zip(texts) { line, text -> line.copy(text = text) }

    /** A NetEase sheet as found, and the same lines spelled as a fix gives them back, each pair a way a spelling can change. */
    private val respellings = listOf(
        // NetEase leaves an accented letter out, or writes it plain; one sheet can have both.
        worded("Estoy aqu", "La cancion, MAMA", "El ano", "Four") to worded("Estoy aquí", "La canción, MAMÁ", "El año", "Four"),
        // Commas kept as apostrophes, spaces and capitals.
        worded("Dont go", "dont  stop", "One", "Four") to worded("Don't go", "Don't stop", "ONE", "Four"),
        // Letters written another way: ß as ss, full width, a ligature, an accent as one letter or as a letter and its mark.
        worded("Straße", "ＡＢＣ", "ﬁre", "Café") to worded("Strasse", "ABC", "fire", "Cafe\u0301"),
        // A Turkish capital İ, whose small letter differs by language.
        worded("İstanbul", "Two", "Three", "Four") to worded("istanbul", "Two", "Three", "Four")
    )

    @Test
    fun linesPutInTimeByHandHoldWhenAFixRespellsTheirWords() {
        val points = listOf(SyncPoint(10_000, 12_000), SyncPoint(30_000, 33_000))
        respellings.forEach { (found, fixed) ->
            prefs.edit().clear().commit()
            LyricsSyncStore(prefs).save(song, found, points, 0.97, byHand = true, ownTimes = true)
            val later = LyricsSyncStore(prefs)
            assertEquals(fixed.toString(), points, later.load(song, fixed, ownTimes = true))
            assertEquals(0.97, later.pace(song, fixed, ownTimes = true), 0.0)
            assertTrue(later.byHand(song, fixed, ownTimes = true))
            assertFalse(SungStore(prefs).heard(song, fixed))
            // On first use it moves to the words as they're spelled now: kept just as if set on them.
            val moved = prefs.getString("lyrics_sync", null)
            LyricsSyncStore(prefs).save(song, fixed, points, 0.97, byHand = true, ownTimes = true)
            assertEquals(prefs.getString("lyrics_sync", null), moved)
            // So the words as found, should they come back, are other words now, and take it back the same way.
            assertEquals(points, LyricsSyncStore(prefs).load(song, found, ownTimes = true))
        }
    }

    @Test
    fun otherWordsTakeOnlyTimingSetByHandOnLinesAtTheSameTimes() {
        val (found, fixed) = respellings.first()
        val points = listOf(SyncPoint(10_000, 12_000))
        fun loads(lines: List<LyricLine>, ownTimes: Boolean = true, of: MusicMetadata = song) = LyricsSyncStore(prefs).load(of, lines, ownTimes)
        // Timed by itself, or by hand on times borrowed for other words: the new words are timed their own way.
        LyricsSyncStore(prefs).save(song, found, points, ownTimes = true)
        assertEquals(emptyList<SyncPoint>(), loads(fixed))
        LyricsSyncStore(prefs).save(song, found, points, byHand = true)
        assertEquals(emptyList<SyncPoint>(), loads(fixed))
        // By hand on its place's own times, for words that have their own times too.
        LyricsSyncStore(prefs).save(song, found, points, byHand = true, ownTimes = true)
        val before = prefs.getString("lyrics_sync", null)
        assertEquals(emptyList<SyncPoint>(), loads(fixed, ownTimes = false))
        assertFalse(LyricsSyncStore(prefs).byHand(song, fixed))
        assertEquals(1.0, LyricsSyncStore(prefs).pace(song, fixed), 0.0)
        // Any line at another time, a line more or less, or another song: not the same lines.
        assertEquals(emptyList<SyncPoint>(), loads(fixed.map { it.copy(timeMs = it.timeMs + 1) }))
        assertEquals(emptyList<SyncPoint>(), loads(fixed.mapIndexed { index, line -> if (index == 1) line.copy(timeMs = 20_001) else line }))
        assertEquals(emptyList<SyncPoint>(), loads(fixed.dropLast(1)))
        assertEquals(emptyList<SyncPoint>(), loads(fixed + LyricLine(50_000, "Five")))
        assertEquals(emptyList<SyncPoint>(), loads(fixed, of = MusicMetadata("Joanna", "S.Kiyotaka & Omega Tribe")))
        // None of those took it, and the words it was set on still have it.
        assertEquals(before, prefs.getString("lyrics_sync", null))
        assertEquals(points, loads(found, ownTimes = false))
        // Kept by hand before the times were kept on their own, it holds for its own words only.
        val old = JSONObject(checkNotNull(before))
        old.getJSONObject(old.keys().next()).remove("times")
        prefs.edit().putString("lyrics_sync", old.toString()).commit()
        assertEquals(points, loads(found))
        assertEquals(emptyList<SyncPoint>(), loads(fixed))
    }

    @Test
    fun legacyTimingRequiresTheOriginalNetEaseSheetAndOnlyAccentChanges() {
        val cache = LookupCache(File.createTempFile("lyrics", ".json").apply { deleteOnExit() }, Dispatchers.Unconfined)
        val finder = LyricsFinder(FakeSpotify().inlineClient(), "test", cache = cache, matching = Dispatchers.Unconfined)
        val store = LyricsSyncStore(prefs)
        val (old, fixed) = respellings.first()
        val answer = LyricsFinder.Lyrics.Found("Words", fixed, source = LyricsFinder.NETEASE)
        val points = listOf(SyncPoint(10_000, 12_000))
        val key = RecordingKey.of(song)
        val entry = JSONObject("""{"words":"${wordsFingerprint(old)}","points":[[10000,12000]],"hand":true}""")
        fun keep() = prefs.edit().putString("lyrics_sync", JSONObject().put(key, entry).toString()).commit()
        fun rejected(found: LyricsFinder.Lyrics.Found = answer) {
            val before = prefs.getString("lyrics_sync", null)
            runBlocking { store.recoverHandTiming(song, found, finder) }
            assertEquals(before, prefs.getString("lyrics_sync", null))
            assertEquals(emptyList<SyncPoint>(), store.load(song, found.lines, ownTimes = true))
        }
        val sheet = JSONObject().put("source", "netease").put("words", "Words")
            .put("lines", JSONArray().apply { old.forEach { put(JSONArray().put(it.timeMs).put(it.text)) } })
        fun cacheOld() = runBlocking { cache.put("18\u0000$key", sheet.toString()) }
        keep()
        rejected()
        sheet.put("borrowed", true)
        cacheOld()
        rejected()
        sheet.remove("borrowed")
        cacheOld()
        rejected(answer.copy(timesBorrowed = true))
        rejected(answer.copy(source = LyricsFinder.LRCLIB))
        rejected(answer.copy(lines = fixed.dropLast(1)))
        rejected(answer.copy(lines = fixed.dropLast(1) + LyricLine(40_001, "Four")))
        for (other in listOf("Other words", "Four five", "Four!", "é" + "\u0301".repeat(31))) {
            rejected(answer.copy(lines = fixed.dropLast(1) + LyricLine(40_000, other)))
        }
        // The cache isn't proof that those were the lines the person put in time.
        entry.put("words", wordsFingerprint(lines))
        keep()
        rejected()
        store.save(song, old, points, ownTimes = true)
        rejected()
        store.save(song, old, points, byHand = true, ownTimes = false)
        rejected()
        entry.put("words", wordsFingerprint(old))
        keep()
        runBlocking { store.recoverHandTiming(song, answer, finder) }
        assertEquals(points, store.load(song, fixed))
        assertTrue(store.byHand(song, fixed))
    }

    @Test
    fun linesAtOtherTimesWhoseTimesHashAlikeDontTakeTimingSetByHand() {
        // Both lists of times have the same String.hashCode, 616efd30, joined line by line.
        val set = listOf(LyricLine(21_810, "One"), LyricLine(59_860, "Two"), LyricLine(112_400, "Three"))
        val other = listOf(LyricLine(86_630, "One"), LyricLine(174_880, "Two"), LyricLine(179_660, "Three"))
        assertEquals(set.joinToString("\n") { "${it.timeMs}" }.hashCode(), other.joinToString("\n") { "${it.timeMs}" }.hashCode())
        val points = listOf(SyncPoint(21_810, 23_000))
        LyricsSyncStore(prefs).save(song, set, points, byHand = true, ownTimes = true)
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs).load(song, other, ownTimes = true))
        assertEquals(points, LyricsSyncStore(prefs).load(song, set.map { it.copy(text = it.text.uppercase()) }, ownTimes = true))
    }

    @Test
    fun wordsWithTimesBorrowedFromAnotherPlaceSayWhose() {
        assertTrue(LyricsFinder.Lyrics.Found("One", source = LyricsFinder.NETEASE).timesItsOwn)
        assertFalse(LyricsFinder.Lyrics.Found("One", source = LyricsFinder.NETEASE, timesBorrowed = true).timesItsOwn)
        // Kept before borrowed times were said so: only a source timed by LRCLIB tells.
        assertFalse(LyricsFinder.keptBorrowed(JSONObject(), LyricsFinder.NETEASE))
        assertFalse(LyricsFinder.keptBorrowed(JSONObject(), null))
        assertTrue(LyricsFinder.keptBorrowed(JSONObject(), "letras, timed by lrclib, the original's"))
        assertTrue(LyricsFinder.keptBorrowed(JSONObject().put("borrowed", true), LyricsFinder.NETEASE))
    }

    @Test
    fun aLaterPlayFindsTheLinesAndThePaceKeptBeforeIt() {
        val points = listOf(SyncPoint(10_000, 12_000), SyncPoint(30_000, 33_000))
        LyricsSyncStore(prefs).save(song, lines, points, 0.966)
        // Another store, as on the next play, reads both back from the phone's preferences.
        val later = LyricsSyncStore(prefs)
        assertEquals(points, later.load(song, lines))
        assertEquals(0.966, later.pace(song, lines), 0.0)
        // And a pace kept with no line at all has no lines to give back.
        LyricsSyncStore(prefs).save(song, lines, emptyList(), 0.966)
        assertEquals(emptyList<SyncPoint>(), LyricsSyncStore(prefs).load(song, lines))
    }

    @Test
    fun correctionsBelongToOneRecordingOnly() {
        val store = LyricsSyncStore(prefs)
        val one = song.copy(recordingId = "player:one", lengthMs = 200_000)
        val points = listOf(SyncPoint(10_000, 12_000))
        store.save(one, lines, points)
        assertEquals(points, store.load(one, lines))
        assertEquals(emptyList<SyncPoint>(), store.load(one.copy(recordingId = "player:two"), lines))
        assertEquals(emptyList<SyncPoint>(), store.load(one.copy(lengthMs = 250_000), lines))
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
    }

    @Test
    fun onlyTheLatestSongsAreKept() {
        val store = LyricsSyncStore(prefs)
        repeat(201) { store.save(MusicMetadata("Song $it", "Band"), lines, listOf(SyncPoint(10_000, 11_000 + it.toLong()))) }
        assertEquals(emptyList<SyncPoint>(), store.load(MusicMetadata("Song 0", "Band"), lines))
        assertEquals(listOf(SyncPoint(10_000, 11_001)), store.load(MusicMetadata("Song 1", "Band"), lines))
        assertEquals(listOf(SyncPoint(10_000, 11_200)), store.load(MusicMetadata("Song 200", "Band"), lines))
    }

    @Test
    fun keptLinesThatCantBeReadStartOver() {
        prefs.edit().putString("lyrics_sync", "not json").commit()
        val store = LyricsSyncStore(prefs)
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
        store.save(song, lines, listOf(SyncPoint(10_000, 9_000)))
        assertEquals(listOf(SyncPoint(10_000, 9_000)), store.load(song, lines))
    }

    /** A line the words have at [lineMs], heard [shiftMs] later. */
    private fun heardLater(lineMs: Long, shiftMs: Long) = SyncPoint(lineMs, lineMs + shiftMs)

    @Test
    fun aLineHeardFarFromWhereTheOnesAroundItAgreeIsASlipOfTheFinger() {
        val steady = listOf(heardLater(10_000, 10_400), heardLater(20_000, 10_500), heardLater(30_000, 10_300), heardLater(40_000, 10_450))
        assertEquals(steady, LyricsSync.withoutSlips(steady))
        // Two can't outvote one, and no lines is no slip.
        assertEquals(steady.take(2), LyricsSync.withoutSlips(steady.take(2)))
        assertEquals(emptyList<SyncPoint>(), LyricsSync.withoutSlips(emptyList()))
        // In the middle, first and last: the others agree it's far off.
        assertEquals(listOf(steady[0], steady[2], steady[3]), LyricsSync.withoutSlips(listOf(steady[0], heardLater(20_000, 4_900), steady[2], steady[3])))
        assertEquals(steady.drop(1), LyricsSync.withoutSlips(listOf(heardLater(10_000, 3_000)) + steady.drop(1)))
        assertEquals(steady.dropLast(1), LyricsSync.withoutSlips(steady.dropLast(1) + heardLater(40_000, 20_000)))
        // A little off is only a little off, and the lines around one that disagree have no say.
        val little = listOf(steady[0], heardLater(20_000, 12_000), steady[2], steady[3])
        assertEquals(little, LyricsSync.withoutSlips(little))
        val unsure = listOf(heardLater(10_000, 10_400), heardLater(20_000, 4_900), heardLater(30_000, 15_000), heardLater(40_000, 10_450))
        assertEquals(unsure, LyricsSync.withoutSlips(unsure))
    }

    @Test
    fun slipAndAgreementCutoffsIncludeTheirExactBoundaries() {
        val slip = heardLater(20_000, 4_000)
        val around = listOf(heardLater(10_000, 0), slip, heardLater(30_000, 1_500))
        assertFalse(slip in LyricsSync.withoutSlips(around))

        val near = listOf(heardLater(10_000, 10_000), heardLater(20_000, 12_500), heardLater(30_000, 10_000))
        assertEquals(near, LyricsSync.withoutSlips(near))
    }

    @Test
    fun aSlipIsLeftOutWhenALineIsPutInTimeAndWhenTheLinesAreKept() {
        val points = listOf(heardLater(10_000, 10_400), heardLater(30_000, 10_300), heardLater(40_000, 10_500))
        assertEquals(points, LyricsSync.with(points, heardLater(20_000, 4_900)))
        // A slip doesn't take a line it contradicts with it, here the last, which it puts after itself.
        val stretched = listOf(heardLater(10_000, 0), heardLater(20_000, 0), heardLater(30_000, 2_000))
        assertEquals(stretched, LyricsSync.with(stretched, heardLater(25_000, 25_000)))
        assertEquals(listOf(points[0], heardLater(20_000, 10_350), points[1], points[2]), LyricsSync.with(points, heardLater(20_000, 10_350)))
        val store = LyricsSyncStore(prefs)
        store.save(song, lines, listOf(heardLater(10_000, 10_400), heardLater(20_000, 4_900), heardLater(30_000, 10_300), heardLater(40_000, 10_500)))
        assertEquals(points, store.load(song, lines))
    }

    @Test
    fun keptLinesMissingTheirPointsOrWithBrokenOnesKeepWhatIsLeft() {
        val store = LyricsSyncStore(prefs)
        store.save(song, lines, listOf(SyncPoint(10_000, 12_000)))
        val all = JSONObject(checkNotNull(prefs.getString("lyrics_sync", null)) { "Expected saved lyrics sync" })
        val key = all.keys().next()
        val kept = all.getJSONObject(key)
        kept.put("points", JSONArray("""[3, [30000, 33000]]"""))
        prefs.edit().putString("lyrics_sync", all.toString()).commit()
        assertEquals(listOf(SyncPoint(30_000, 33_000)), store.load(song, lines))
        kept.remove("points")
        prefs.edit().putString("lyrics_sync", all.toString()).commit()
        assertEquals(emptyList<SyncPoint>(), store.load(song, lines))
    }
}

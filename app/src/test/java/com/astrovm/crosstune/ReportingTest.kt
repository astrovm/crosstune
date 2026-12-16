package com.astrovm.crosstune

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Reporting as the words, their timing and the player's answers change underneath a dialog or offer. */
@RunWith(RobolectricTestRunner::class)
class ReportingTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("reporting", Context.MODE_PRIVATE)
    private val auto = AutoReports(preferences.also { it.edit().clear().commit() }, session = 1)
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val song = MusicMetadata("Demo", "Band")
    private val screen = mutableStateOf(UiState(lyricsFor = song, lyrics = "日", learning = Learning(script = Script.JAPANESE)))
    private val fake = FakeSpotify().apply { handler = { FakeSpotify.html(it, "", code = 204) } }
    private val sender = ReportSender(fake.client(), "1", Dispatchers.Unconfined)
    private var found: LyricsFinder.Lyrics.Found? = null
    private var app: String? = null
    private var player = PlayerTiming(null, null, null, 0, "first")
    private var hand = emptyList<HandTiming>()
    private var timedByHand = false
    private val points = listOf(SyncPoint(100, 200))

    private fun reporting(box: ReportSender? = sender, playback: PlaybackSource? = null) = Reporting(
        screen, scope, box, auto, 0, playback, Dispatchers.Unconfined,
        { found }, { it == song }, { app }, { player }, { hand }, { timedByHand }
    )

    private fun last() = JSONObject(fake.requestBodies.last())

    @After
    fun stop() = scope.cancel()

    @Test
    fun aScreenWithoutASenderNeitherStartsADraftNorKeepsAReport() {
        val reports = reporting(box = null)
        reports.start()
        reports.sendReport("wrong")
        reports.reportReading(Word("日"), 0, "ひ")
        assertNull(screen.value.report)
        reports.problemFound(SongProblem.SUNG_OFF)
        assertTrue(screen.value.reportOffer)
        reports.allowAutoReports(true)
        timedByHand = true
        reports.keepOwed()
        assertTrue(auto.owed().isEmpty())
    }

    @Test
    fun aDraftIsForOneRecordingEvenWhenTheCommentStaysTheSame() {
        val reports = reporting()
        screen.value = screen.value.copy(lyricsFor = null)
        reports.reportReading(Word("日"), 0, "ひ")
        reports.problemFound(SongProblem.NO_LYRICS)
        reports.keepOwed()
        assertFalse(screen.value.reportOffer)
        assertTrue(fake.requestBodies.isEmpty())
        reports.sendReport("wrong")
        val general = last()
        assertFalse(general.has("song"))
        screen.value = screen.value.copy(lyricsFor = song, lyricLines = listOf(LyricLine(0, "日")), lyricsTimedByEar = true)
        reports.sendReport("wrong")
        val first = last()
        assertNotEquals(general.getString("id"), first.getString("id"))
        assertFalse(first.getJSONObject("song").getBoolean("timed"))
        assertTrue(first.getJSONObject("song").getBoolean("sung"))
        reports.sendReport("wrong")
        assertEquals(first.toString(), last().toString())
        screen.value = screen.value.copy(lyricsFor = song.copy(title = "Other"), lyricsTimedByEar = false)
        reports.sendReport("wrong")
        assertNotEquals(first.getString("id"), last().getString("id"))
        assertTrue(last().getJSONObject("song").getBoolean("timed"))
        assertFalse(last().getJSONObject("song").getBoolean("sung"))
    }

    @Test
    fun readingsWaitForASongAndUseTheSourceOnlyWhenKnown() {
        val reports = reporting()
        val word = Word("日", "にち")
        screen.value = screen.value.copy(report = ReportStatus.SENDING)
        reports.reportReading(word, 0, "ひ")
        reports.sendReport("wrong")
        assertTrue(fake.requestBodies.isEmpty())
        reports.closeReport()
        reports.reportReading(word, 0, "ひ")
        val first = last()
        assertFalse(first.getJSONObject("song").has("source"))
        reports.reportReading(word, 0, "ひ")
        assertEquals(first.toString(), last().toString())
        found = LyricsFinder.Lyrics.Found("日", source = "sheet")
        reports.reportReading(word, 0, "ひ")
        assertEquals("sheet", last().getJSONObject("song").getString("source"))
        assertNotEquals(first.getString("id"), last().getString("id"))
    }

    @Test
    fun onlyAnUncorrectedFarMoveStillInEffectIsOffered() {
        val reports = reporting()
        reports.reportFarIfLeftMoved(points)
        reports.reportFarIfStillMoved(true, emptyList())
        assertFalse(screen.value.reportOffer)
        reports.reportFarIfLeftMoved(emptyList())
        reports.reportFarIfStillMoved(false, emptyList())
        reports.reportFarIfStillMoved(true, emptyList())
        assertFalse(screen.value.reportOffer)
        reports.reportFarIfLeftMoved(emptyList())
        reports.reportFarIfStillMoved(true, points)
        assertFalse(screen.value.reportOffer)
        reports.reportFarIfLeftMoved(emptyList())
        reports.clearFarReport()
        reports.reportFarIfStillMoved(true, emptyList())
        assertFalse(screen.value.reportOffer)
        reports.reportFarIfLeftMoved(emptyList())
        reports.reportFarIfStillMoved(true, emptyList())
        assertEquals(setOf(SongProblem.SUNG_OFF), screen.value.reportOfferFor)
        assertTrue(auto.owes(song, SongProblem.SUNG_OFF))
    }

    @Test
    fun closingTheWordsEndsTheDraftAndSavesTheOriginalOfferForLater() {
        val reports = reporting()
        reports.sendReport("wrong")
        assertEquals(ReportStatus.SENT, screen.value.report)
        reports.reportFarIfLeftMoved(emptyList())
        assertFalse(reports.leaveWords(true, emptyList(), false))
        assertNull(screen.value.report)
        assertTrue(auto.mayAsk())
        val kept = auto.owed().single()
        screen.value = UiState(lyricsFor = song)
        reports.offerOwed(song)
        assertEquals(setOf(SongProblem.SUNG_OFF), screen.value.reportOfferFor)
        assertFalse(auto.mayAsk())
        reports.allowAutoReports(true)
        assertEquals(kept.json, last().toString())
        assertEquals(2, fake.requestBodies.size)
        assertTrue(reports.leaveWords(false, emptyList(), false))
        screen.value = UiState()
        assertFalse(reports.leaveWords(false, emptyList(), false))
    }

    @Test
    fun aFarReportWithoutItsSongOrWithNothingOwedDoesNotRenewTheOffer() {
        val reports = reporting()
        auto.remember(song, SongProblem.SUNG_OFF)
        reports.problemFound(SongProblem.SUNG_OFF)
        assertTrue(screen.value.reportOffer)
        assertFalse(auto.owes(song, SongProblem.SUNG_OFF))
        reports.leaveWords(false, emptyList(), false)
        assertFalse(auto.mayAsk())
        screen.value = screen.value.copy(lyricsFor = null)
        reports.leaveWords(false, emptyList(), false)
        assertFalse(auto.mayAsk())
        reports.allowAutoReports(true)
        assertTrue(fake.requestBodies.isEmpty())
    }

    @Test
    fun aCorrectionUsesThePlayerAtTheTimeAndDoesNotLeakIntoTheNextSong() {
        val reports = reporting()
        app = "First"
        hand = listOf(HandTiming("日", 100, 200))
        timedByHand = true
        reports.noteCorrection()
        app = "Next"
        player = player.copy(log = "next")
        reports.keepOwed()
        val kept = JSONObject(auto.owed().single().json).getJSONObject("song")
        assertEquals("First", kept.getString("app"))
        assertEquals("first", kept.getString("log"))
        assertEquals("日", kept.getJSONArray("timing").getJSONObject(0).getString("line"))
        reports.resetSync(song)
        assertTrue(auto.owed().isEmpty())
        timedByHand = false
        screen.value = screen.value.copy(lyricsFor = song.copy(title = "Next"))
        reports.sendReport("check")
        val next = last().getJSONObject("song")
        assertEquals("Next", next.getString("app"))
        assertEquals("next", next.getString("log"))
    }

    @Test
    fun timingIsOnlySentWhenThereIsSomethingLeftToReport() {
        val reports = reporting()
        auto.allowed = true
        timedByHand = true
        assertFalse(reports.leaveWords(false, emptyList(), false))
        screen.value = screen.value.copy(lyricsFor = null)
        assertFalse(reports.leaveWords(false, points, false))
        assertTrue(fake.requestBodies.isEmpty())
        screen.value = screen.value.copy(lyricsFor = song)
        assertFalse(reports.leaveWords(false, emptyList(), true))
        assertEquals(SongProblem.TIMED_BY_HAND.key, last().getString("problem"))
        assertTrue(auto.reported(song, SongProblem.TIMED_BY_HAND))
    }

    @Test
    fun onlyTheMissingDetailsAreFilledInWhenThePlayerAnswers() {
        val playback = FakePlayback().apply {
            access = true
            playing.value = Following(PlaybackClock(0, 0, speed = 1.5f), "Player", canSeek = false, appPackage = "new")
        }
        auto.allowed = true
        val reports = reporting(playback = playback)
        player = player.copy(appPackage = "old")
        hand = listOf(HandTiming("日", 100, 200))
        reports.problemFound(SongProblem.SUNG_OFF)
        val sent = last().getJSONObject("song")
        assertEquals("Player", sent.getString("app"))
        assertEquals("old", sent.getString("appPackage"))
        assertEquals(1.5, sent.getDouble("speed"), 0.0)
        assertFalse(sent.has("timing"))
        reports.problemFound(SongProblem.SUNG_OFF)
        assertEquals(listOf(song), playback.followed)
        screen.value = screen.value.copy(lyricsFor = song.copy(title = "Other"))
        player = player.copy(appPackage = null, speed = 0.5f)
        reports.problemFound(SongProblem.SUNG_OFF)
        val other = last().getJSONObject("song")
        assertEquals("new", other.getString("appPackage"))
        assertEquals(0.5, other.getDouble("speed"), 0.0)
    }

    @Test
    fun theOfferWaitsForUntimedWordsOfThisSong() {
        val reports = reporting()
        reports.reportUntimed()
        found = LyricsFinder.Lyrics.Found("日", listOf(LyricLine(0, "日")))
        reports.reportUntimed()
        found = LyricsFinder.Lyrics.Found("日", source = "sheet" + LyricsFinder.OF_THE_ORIGINAL)
        reports.reportUntimed()
        assertFalse(screen.value.reportOffer)
        found = LyricsFinder.Lyrics.Found("日", source = "sheet")
        reports.reportUntimed()
        assertEquals(setOf(SongProblem.NO_TIMING), screen.value.reportOfferFor)
        reports.allowAutoReports(false)
        reports.reportUntimed()
        assertTrue(fake.requestBodies.isEmpty())
        assertFalse(screen.value.reportOffer)
    }
}

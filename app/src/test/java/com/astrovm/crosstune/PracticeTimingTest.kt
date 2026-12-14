package com.astrovm.crosstune

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/** The music app and the cards use the same clock, including while the card waits for a session. */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PracticeTimingTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("practice-timing", Context.MODE_PRIVATE)
    private val app = MusicService.TIDAL.packageName
    private val line = SavedLine("Night sky", title = "Demo", artist = "Band", startMs = 10_000, endMs = 15_000)
    private val screen = mutableStateOf(UiState(savedLines = listOf(line)))
    private val sound get() = screen.value.practice?.sound
    private val playback = FakePlayback().apply { access = true; obeys = true }
    private val ready = Following(PlaybackClock(0, 0, playing = false), "TIDAL", canSeek = true, appPackage = app)

    private fun TestScope.cards(
        source: PlaybackSource = playback, hear: Boolean = false, newPlayer: (() -> LinePlayer)? = null
    ): PracticeCards {
        if (hear) screen.value = screen.value.copy(cardTypes = listOf(HEAR_IT.copy(on = true)))
        playback.clock = { currentTime }
        return PracticeCards(
            screen, this, source, ExactMatcher(FakeSpotify().inlineClient(), "AR"), SavedLinesStore(prefs),
            AppTraitsStore(prefs, playback.clock), playback.clock, playback.clock, newPlayer = newPlayer, clockLog = PracticeClockLog(true)
        )
    }

    @Test
    fun aSongThatAppearsWhileTheCardLooksForItIsPreparedInItsApp() = runTest {
        val cards = cards()
        cards.start(null, null)
        delay(300)
        assertEquals(LineSound.LOADING, sound)
        assertTrue(playback.followed.isEmpty())
        playback.playing.value = ready
        advanceUntilIdle()
        assertEquals(listOf(10_000L), playback.seeks)
        assertEquals(listOf(false), playback.plays)
        assertEquals(LineSound.PLAYED, sound)
        cards.turn()
        advanceUntilIdle()
        assertEquals(listOf(false, true, false), playback.plays)
        assertEquals(LineSound.PLAYED, sound)
    }

    @Test
    fun restoringTheSongGivesTheAppTimeToSeekAfterItAnswers() = runTest {
        val cards = cards()
        cards.start(null, Before(MusicMetadata("Before", "Band"), 4_000, app))
        cards.backToBefore()
        // The app has 400 ms to answer, then another 400 ms to offer seeking.
        delay(300)
        playback.playing.value = ready.copy(canSeek = false)
        delay(300)
        assertTrue(playback.seeks.isEmpty())
        assertTrue(playback.plays.isEmpty())
        playback.playing.value = ready
        advanceUntilIdle()
        assertTrue(playback.songsAsked.isEmpty())
        assertEquals(listOf(4_000L), playback.seeks)
        assertEquals(listOf(true), playback.plays)
        assertEquals(0, playback.playing.subscriptionCount.value)
    }

    @Test
    fun theClockDistinguishesAnAppThatNeverAnsweredFromOneThatCouldNotSeek() = runTest {
        ShadowLog.setLoggable(PracticeClockLog.TAG, Log.DEBUG)
        val source = object : PlaybackSource by playback {
            override fun matching(song: MusicMetadata) = listOf(PlaybackMatch(null, playback, app))
        }
        val cards = cards(source)
        cards.start(null, null)
        delay(450)
        assertEquals(LineSound.NONE, sound)
        assertTrue(app in playback.pausedApps)
        cards.stop()
        playback.pausedApps.clear()
        playback.playing.value = ready.copy(canSeek = false, clock = PlaybackClock(0, currentTime))
        cards.start(null, null)
        advanceUntilIdle()
        assertEquals(LineSound.NONE, sound)
        assertTrue(playback.pausedApps.isEmpty())
        assertEquals(listOf(false), playback.plays)
        val results = ShadowLog.getLogsForTag(PracticeClockLog.TAG).map { JSONObject(it.msg) }
            .filter { it.getString("event") == "native_result" }
        assertEquals(listOf("no_state", "not_ready"), results.map { it.getString("reason") })
    }

    @Test
    fun anAppIdentifiedOnlyWhenItAnswersIsStillLeftOutIfItCannotPlayThisCard() = runTest {
        ShadowLog.setLoggable("CrosstuneChain", Log.DEBUG)
        val youtube = MusicService.YOUTUBE.packageName
        val source = object : PlaybackSource by playback {
            override fun matching(song: MusicMetadata) = listOf(PlaybackMatch(null, playback))
        }
        val cards = cards(source)
        for (seekable in listOf(false, true)) {
            playback.playing.value = Following(PlaybackClock(0, currentTime), "YouTube", seekable, youtube)
            cards.start(null, null)
            advanceUntilIdle()
            assertEquals(LineSound.NONE, sound)
            assertFalse(checkNotNull(playback.playing.value).clock.playing)
        }
        assertTrue(playback.seeks.isEmpty())
        assertEquals(listOf(youtube, youtube), playback.playedApps)
        assertEquals(2, ShadowLog.getLogsForTag("CrosstuneChain").count { it.msg == "$youtube is left out" })
    }

    @Test
    fun closingPracticeDuringASeekStopsTheAppBeforeItCanPlay() = runTest {
        playback.playing.value = ready
        lateinit var cards: PracticeCards
        val source = object : PlaybackSource by playback {
            override fun matching(song: MusicMetadata) = listOf(PlaybackMatch(ready, this))
            override fun seekTo(song: MusicMetadata, positionMs: Long, app: String?, session: Int?) {
                playback.seekTo(song, positionMs, app, session)
                cards.stop()
            }
        }
        cards = cards(source, hear = true)
        cards.start(null, null)
        advanceUntilIdle()
        assertEquals(listOf(10_000L), playback.seeks)
        assertEquals(listOf(false), playback.plays)
        assertFalse(checkNotNull(playback.playing.value).clock.playing)
    }

    @Test
    fun repeatedStopsForShortPreviewsEndWhenTheSameSessionCanPlayTheLine() = runTest {
        playback.playing.value = ready.copy(durationMs = 8_000)
        val cards = cards(hear = true)
        repeat(2) {
            cards.start(null, null)
            delay(120)
            assertEquals(LineSound.NONE, sound)
            assertTrue(playback.pausedApps.size > 1)
            playback.pausedApps.clear()
        }
        playback.playing.value = ready
        cards.start(null, null)
        delay(300)
        assertEquals(LineSound.PLAYING, sound)
        assertTrue(checkNotNull(playback.playing.value).clock.playing)
        advanceUntilIdle()
        assertEquals(LineSound.PLAYED, sound)
        assertEquals(listOf(true, false), playback.plays)
    }

    @Test
    fun aLineMustEndByThePreviewStopAndStartMoreThan1500MsBeforeIt() = runTest {
        val stop = 29_952L
        val cards = cards()
        playback.playing.value = ready
        screen.value = screen.value.copy(savedLines = listOf(line.copy(startMs = 43_270, endMs = 48_270)))
        playback.onPlay = { _, _ -> playback.playing.value = ready.copy(clock = PlaybackClock(stop, currentTime, playing = false)) }
        cards.start(null, null)
        delay(300)
        assertEquals(LineSound.NONE, sound)
        assertEquals(listOf(43_270L), playback.seeks)
        cards.stop()
        playback.onPlay = { _, _ -> }
        fun tryLine(start: Long, end: Long, expected: LineSound) {
            screen.value = screen.value.copy(savedLines = listOf(line.copy(startMs = start, endMs = end, nextMs = end)))
            cards.start(null, null)
            advanceUntilIdle()
            assertEquals("from $start to $end", expected, sound)
        }
        tryLine(stop - 1_500, stop, LineSound.NONE)
        tryLine(stop - 1_501, stop + 1, LineSound.NONE)
        tryLine(stop - 1_501, stop, LineSound.PLAYED)
        assertEquals(listOf(43_270L, stop - 1_501), playback.seeks)
    }

    @Test
    fun anAppThatKeepsLosingItsSeekControlGetsOnlyOneRetry() = runTest {
        ShadowLog.setLoggable("CrosstuneChain", Log.DEBUG)
        playback.playing.value = ready
        playback.ignoredSeeks += 0
        val cards = cards()
        cards.start(null, null)
        repeat(2) {
            delay(150)
            playback.playing.value = ready.copy(canSeek = false)
            delay(150)
            playback.playing.value = ready
        }
        advanceUntilIdle()
        assertEquals(listOf(10_000L, 10_000L), playback.seeks)
        assertEquals(LineSound.NONE, sound)
        assertTrue(app in playback.pausedApps)
        assertTrue(ShadowLog.getLogsForTag("CrosstuneChain").any { it.msg == "$app did not get to the line" })
    }

    @Test
    fun turningToASilentBackWhileLookingForTheSongStillPreparesIt() = runTest {
        val cards = cards(hear = true)
        cards.start(null, null)
        delay(100)
        assertEquals(LineSound.LOADING, sound)
        cards.turn()
        playback.playing.value = ready
        advanceUntilIdle()
        assertEquals(listOf(10_000L), playback.seeks)
        assertEquals(listOf(false), playback.plays)
        assertEquals(LineSound.PLAYED, sound)
    }

    @Test
    fun turningDuringTheFirstSeekPlaysTheLineAndReportsItBeforeSavingTheSeek() = runTest {
        playback.playing.value = ready
        val cards = cards()
        val traits = AppTraitsStore(prefs, playback.clock)
        val seen = mutableListOf<LineSound?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (traits.of(app).seeks == true) seen += sound
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            cards.start(null, null)
            delay(75)
            assertEquals(listOf(false), playback.plays)
            assertEquals(LineSound.LOADING, sound)
            cards.turn()
            advanceUntilIdle()
            // Recording the successful seek can take time. The card must already say the line is playing.
            assertEquals(LineSound.PLAYING, seen.firstOrNull())
            assertEquals(listOf(false, true, false), playback.plays)
            assertEquals(LineSound.PLAYED, sound)
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    @Test
    fun aBriefPauseCanResumeButPlayingElsewhereStopsTheAppAtOnce() = runTest {
        val cards = cards(hear = true)
        playback.playing.value = ready
        cards.start(null, null)
        delay(300)
        assertEquals(LineSound.PLAYING, sound)
        playback.playing.value = ready.copy(clock = PlaybackClock(10_300, currentTime, playing = false))
        delay(1_400)
        playback.playing.value = ready.copy(clock = PlaybackClock(10_300, currentTime))
        delay(300)
        assertEquals(LineSound.PLAYING, sound)
        assertTrue(playback.pausedApps.isEmpty())
        playback.playing.value = ready.copy(clock = PlaybackClock(0, currentTime))
        delay(100)
        assertEquals(LineSound.NONE, sound)
        assertTrue(app in playback.pausedApps)
        assertFalse(checkNotNull(playback.playing.value).clock.playing)
        cards.stop()
    }

    @Test
    fun leavingDuringPlayerSetupKeepsTheCardReadyEvenIfWebViewIsMissing() = runTest {
        lateinit var cards: PracticeCards
        cards = cards(hear = true, newPlayer = {
            cards.background()
            throw UnsupportedOperationException("WebView unavailable")
        })
        cards.start(null, null)
        advanceUntilIdle()
        assertEquals(LineSound.PLAYED, sound)
        playback.playing.value = ready
        cards.replay()
        advanceUntilIdle()
        assertEquals(listOf(true, false), playback.plays)
        assertEquals(LineSound.PLAYED, sound)
    }

    @Test
    fun theLogKeepsEarlyExactAndLateStartsDistinct() = runTest {
        ShadowLog.setLoggable("CrosstuneChain", Log.DEBUG)
        val cards = cards(hear = true)
        for ((offset, shown) in listOf(-100L to "-100", 0L to "0", 100L to "+100")) {
            playback.playing.value = ready
            playback.onPlay = { _, play ->
                if (play) playback.playing.value = ready.copy(clock = PlaybackClock(10_000 + offset, currentTime))
            }
            cards.start(null, null)
            advanceUntilIdle()
            assertEquals(LineSound.PLAYED, sound)
            assertEquals("$app played the line from $shown ms", ShadowLog.getLogsForTag("CrosstuneChain").last().msg)
        }
        assertEquals(List(3) { 10_000L }, playback.seeks)
    }
}

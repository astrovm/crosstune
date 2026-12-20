package com.astrovm.crosstune

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.activity.compose.setContent
import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** The timed words lined up to the singing heard in what the phone plays. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h900dp")
class SingingTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private val playback = FakePlayback().apply { access = true }
    private val singing = FakeSinging()
    private val realSoundTap = MainActivity.soundTapFactory
    private val link = "https://music.youtube.com/watch?v=sPmul8b17AU"

    /** Put back after, so other tests hear as the app does. */
    private val realSinging = MainActivity.singingFactory
    private val realUniDic = MainActivity.uniDicFactory

    /** Six lines, three seconds apart, each sung [SHIFT_MS] later than they're timed; a test may give more. */
    private var lines = listOf("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "Hold the morning light", "Dancing on the water", "Never let it go")

    /** Lyrics answers matched in step with the screen, as Unconfined does, counting each match it's asked for. */
    private val matched = AtomicInteger()
    private val matching = object : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = false.also { matched.incrementAndGet() }
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    /** When the music app's clock started, which is when the singing was heard from too, and where in the song. */
    private var startedAt = 0L
    private var startedFromMs = 0L

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.lyricsMatchingDispatcher = matching
        MainActivity.shellFactory = { emptyList() }
        MainActivity.checksForUpdates = { false }
        MainActivity.playbackFactory = { playback }
        MainActivity.milkdropFactory = { NoMilkdrop }
        MainActivity.soundTapFactory = { null }
        MainActivity.lyricsBusyPauseMs = 0
        MainActivity.lookAheadLyrics = false
        MainActivity.listenAlongPauseMs = 0
        MainActivity.quietPauseMs = 0
        MainActivity.singingFactory = { _, _ -> singing }
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "es-AR" } }
        prefs().edit().clear().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).putBoolean("play_right_away", false).putBoolean("visuals", false).commit()
        File(app.cacheDir, "lookups.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "heard_readings.json").delete()
        lyricsTimedFor(null)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.lyricsMatchingDispatcher = null
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.checksForUpdates = ::looksForUpdates
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.milkdropFactory = ::NativeMilkdrop
        MainActivity.soundTapFactory = realSoundTap
        MainActivity.lyricsBusyPauseMs = LYRICS_BUSY_PAUSE_MS
        MainActivity.lookAheadLyrics = true
        MainActivity.listenAlongPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.quietPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.hearingFactory = null
        MainActivity.singingFactory = realSinging
        MainActivity.lyricsLanguageFactory = null
        MainActivity.uniDicFactory = realUniDic
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun model() = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(TIMEOUT_MS, condition)

    /** LRCLIB has the six lines, three seconds apart or at [times] seconds, timed for a recording [seconds] long, when it says. */
    private fun lyricsTimedFor(
        seconds: Int?,
        times: List<Int> = lines.indices.map { it * 3 },
        noSungReadings: Boolean = false,
        lrcLines: List<String> = lines,
        song: MusicMetadata = MusicMetadata("Demo", "Band"),
        timesMs: List<Long> = times.map { it * 1_000L },
    ) {
        val synced = lrcLines.zip(timesMs) { line, at -> "[%02d:%02d.%02d] %s".format(at / 60_000, at / 1_000 % 60, at % 1_000 / 10, line) }.joinToString("\n")
        val duration = seconds?.let { "\"duration\":$it," }.orEmpty()
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                when {
                    request.url.host == "lrclib.net" -> """[{"trackName":"${song.title}","artistName":"${song.artist}",$duration"syncedLyrics":"$synced"}]"""
                    noSungReadings && request.url.host == "utaten.com" -> "<p>歌詞が見つかりませんでした</p>"
                    else -> """{"title":"Demo","author_name":"Band"}"""
                }
            )
        }
    }

    /** The song's words open, nothing playing yet. */
    private fun openLyrics() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_SONG, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        composeRule.waitForIdle()
        val button = hasText(app.getString(R.string.lyrics_button)) or hasContentDescription(app.getString(R.string.lyrics_button))
        waitUntil { composeRule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(button)[0].performScrollTo().performClick()
        waitUntil { model().uiState.lyricLines.size == lines.size }
    }

    /** The music app plays the song from [positionMs], or pauses there; each call is news to Crosstune. */
    private fun plays(
        positionMs: Long = 0, playing: Boolean = true, durationMs: Long? = null, speed: Float = 1f, video: Boolean = false,
        appPackage: String? = null, session: Int = 0, recordingId: String? = null,
    ) {
        startedAt = SystemClock.elapsedRealtime()
        startedFromMs = positionMs
        playback.playing.value = Following(
            PlaybackClock(positionMs, startedAt, speed, playing), "YouTube Music", canSeek = true,
            video = video, durationMs = durationMs, appPackage = appPackage, session = session, recording = recordingId,
        )
        composeRule.waitForIdle()
    }

    /**
     * Each line heard sung [shiftMs] later than timed, word by word, as whisper.cpp hears them: a
     * little late. Heard from where the app last played from, so nothing sung before it.
     */
    private fun sung(shiftMs: Long) = Sung(startedAt, lines.flatMapIndexed { index, line ->
        line.split(' ').mapIndexed { word, text -> HeardWord("$text,", index * 3_000L + shiftMs + SungAlignment.HEARD_LATE_MS + word * 300L - startedFromMs) }
    }.filter { it.atMs >= 0 })

    /** Time passes, [ms] of it. */
    private fun passes(ms: Long) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        composeRule.waitForIdle()
    }

    private fun firstLineMs() = model().uiState.lyricLines.first().timeMs

    @Test
    fun theWordsMoveToTheSingingHeardOnceForTheSong() {
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        // Heard in the words' language, as whisper.cpp names it.
        assertEquals(listOf<String?>("es"), singing.languages)
        // A report on them says they were lined up to the singing.
        composeRule.runOnIdle { model().sendReport("") }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOfLast { it == ReportSender.URL }])
        assertTrue(sent.getJSONObject("song").getBoolean("sung"))
        // As a nudge by hand would: Reset puts them back, and they aren't heard again.
        composeRule.runOnIdle { model().resetSync() }
        plays(positionMs = 100)
        composeRule.waitForIdle()
        assertEquals(0L, firstLineMs())
        assertEquals(1, singing.hears)
        // Opened again, the song's words were heard already.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        openLyrics()
        plays(positionMs = 200)
        composeRule.waitForIdle()
        assertEquals(1, singing.hears)
    }

    /** Shazam's answers: each one [songMs] into the song, for audio heard just now, then no more. */
    private fun shazamAnswers(vararg songMs: Long) {
        val answers = songMs.iterator()
        MainActivity.hearingFactory = {
            SongHearing {
                if (!answers.hasNext()) awaitCancellation()
                Heard.Song(MusicMetadata("Demo", "Band"), null, answers.next(), SystemClock.elapsedRealtime(), "reference")
            }
        }
    }

    /** Where the music app's clock is when the first line is lit, whatever part of that is how far ahead it's taken to be. */
    private fun firstLineOnAppsClock() = SystemClock.elapsedRealtime().let { now -> firstLineMs() + checkNotNull(playback.playing.value) { "Expected playback.playing.value to be non-null" }.clock.positionAt(now) - followedAt() }

    @Test
    fun aVideoNoAnswerFitsIsLinedUpByTheSingingAlone() {
        // Heard as a part played again, the answer is minutes from what the video could be.
        shazamAnswers(180_000)
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(positionMs = 1_000, video = true)
        waitUntil { singing.hears >= 1 && model().uiState.following?.timingKnown == true }
        assertEquals(SHIFT_MS, firstLineMs())
    }

    @Test
    fun aVideoFarFromItsWordsNoAnswerFitsIsLinedUpByTheSingingAlone() {
        shazamAnswers(180_000)
        singing.answer = { sung(FAR_MS) }
        openLyrics()
        plays(positionMs = 1_000, video = true)
        waitUntil { singing.hears >= 1 && model().uiState.following?.timingKnown == true }
        assertEquals(FAR_MS, firstLineMs())
    }

    @Test
    fun aVideoWhoseSongMayNotHaveStartedIsntHeardForItsSingingYet() {
        // Sixty seconds longer than its words, it may still be in what opens it.
        lyricsTimedFor(30)
        shazamAnswers(180_000)
        openLyrics()
        plays(positionMs = 1_000, video = true, durationMs = 90_000)
        passes(5_000)
        assertEquals(0, singing.hears)
    }

    @Test
    fun anAnswerHeardAfterTheSingingPlacedTheLinesDoesntMoveThem() {
        shazamAnswers(180_000, 4_000)
        singing.answer = { sung(FAR_MS) }
        openLyrics()
        plays(positionMs = 1_000, video = true)
        waitUntil { model().uiState.following?.timingKnown == true }
        val off = firstLineOnAppsClock()
        composeRule.runOnIdle { model().listenAlong() }
        passes(1_000)
        assertEquals(off.toDouble(), firstLineOnAppsClock().toDouble(), 500.0)
    }

    @Test
    fun aVideoPlacedFromOneAnswerIsWhereItWasOpenedAgain() {
        // The video 2 seconds ahead of the words, as one answer says, and the singing another 4 off from there.
        shazamAnswers(0)
        singing.answer = { sung(FAR_MS + 2_000L) }
        openLyrics()
        plays(positionMs = 2_000, video = true)
        waitUntil { model().uiState.lyricsSynced }
        val off = firstLineOnAppsClock()
        // Next time nothing's heard yet, so what's kept has to say it without that answer.
        shazamAnswers()
        singing.answer = { CompletableDeferred<Sung?>().await() }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 2_000, video = true)
        waitUntil { model().uiState.following?.timingKnown == true }
        assertEquals(off.toDouble(), firstLineOnAppsClock().toDouble(), 500.0)
    }

    private fun shown(id: Int) = composeRule.onAllNodesWithText(app.getString(id)).fetchSemanticsNodes().isNotEmpty()

    /** Where the words follow the song to be now. */
    private fun followedAt() = checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.clock.positionAt(SystemClock.elapsedRealtime())

    @Test
    fun pickedUpPartwayTheSingingPutsItRightThisTimeOnly() {
        // The app was already playing, so where it says it is may be behind, as YouTube Music's often is.
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(positionMs = 3_000)
        // The lines heard move to where they're sung by the app's clock, and nothing's kept for next time.
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 6_000 + SHIFT_MS }
        assertEquals(3_000 + SystemClock.elapsedRealtime() - startedAt, followedAt())
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("sung_heard"))
        assertFalse(prefs().contains("lyrics_sync"))
        // A line tapped moves the app to where it's sung by its clock.
        composeRule.runOnIdle { model().seekLyrics(model().uiState.lyricLines[2].timeMs) }
        assertEquals(6_000 + SHIFT_MS, playback.seeks.last())
        // Played on from where it was, it isn't heard again.
        plays(positionMs = 3_000 + SystemClock.elapsedRealtime() - startedAt)
        composeRule.waitForIdle()
        assertEquals(1, singing.hears)
        // Moved elsewhere in the app, it's heard again.
        plays(positionMs = 4_000)
        waitUntil { singing.hears == 2 }
        // Started again, where the app says is sure: the words are lined up for good.
        plays(positionMs = 100)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        assertEquals(100L, followedAt() - (SystemClock.elapsedRealtime() - startedAt))
        assertEquals(3, singing.hears)
    }

    @Test
    fun pickedUpPartwayALineTheTimingSheetCouldNotPlaceIsntWhereTheSingingStartsWhenSungLate() = pickedUpPartwayPastALineNotPlaced(500)

    @Test
    fun pickedUpPartwayALineTheTimingSheetCouldNotPlaceIsntWhereTheSingingStartsWhenSungEarly() = pickedUpPartwayPastALineNotPlaced(-700)

    /** Picked up at 3 s, the lines [shiftMs] off and the second with no time, one word heard of each line after it. */
    private fun pickedUpPartwayPastALineNotPlaced(shiftMs: Long) {
        lines = lines + "Over the hills"
        val times = listOf(0, 3, 6, 9, 12, 15, 18)
        lyricsTimedFor(null, times)
        openLyrics()
        // Kept as a sheet timed by another one that couldn't place the second line, as the initials lookup keeps them.
        val cache = LookupCache(File(app.cacheDir, "lyrics.json"), Dispatchers.Unconfined)
        runBlocking {
            val (key, kept) = cache.entries().single { (_, json) -> "syncedLyrics" !in json && "\"lines\"" in json }
            val sheet = org.json.JSONObject(kept)
            sheet.getJSONArray("lines").getJSONArray(1).put(0, LyricLine.UNMATCHED_CUE)
            cache.put(key, sheet.put("borrowed", true).toString())
        }
        cache.save()
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "kept_words.json").delete()
        // Heard from 3 s, one word of each line after it: how far off is told, though no one line is placed.
        singing.answer = {
            Sung(startedAt, (2 until lines.size).map { index -> HeardWord(lines[index].substringBefore(' '), times[index] * 1_000L + shiftMs + SungAlignment.HEARD_LATE_MS - 3_000) })
        }
        openLyrics()
        assertEquals(LyricLine.UNMATCHED_CUE, model().uiState.lyricLines[1].timeMs)
        plays(positionMs = 3_000)
        // Heard once the next line placed is sung.
        passes(3_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        // The singing starts at the first line placed after it, so the lines after the one with no time move to where they're sung.
        assertEquals(listOf(shiftMs, LyricLine.UNMATCHED_CUE) + times.drop(2).map { it * 1_000L + shiftMs }, model().uiState.lyricLines.map { it.timeMs })
    }

    /** Picked up partway, words timed for another take heard [offMs] off in each while: the first, then the next once the song plays on to it. */
    private fun heardFarOffTwice(offMs: Long) {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { offMs }) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        passes(30_000)
    }

    @Test
    fun confirmedFarHearingKeepsItsReportUntilTheLyricsReopen() {
        TimingLog.clear()
        heardFarOffTwice(FAR_MS)
        waitUntil { model().uiState.lyricsSynced && model().uiState.reportOffer }
        assertTrue(TimingLog.lastMinute(), TimingLog.lastMinute().contains("clock sure false"))
        val song = checkNotNull(model().uiState.lyricsFor)
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
    }

    @Test
    fun farHearingWithASureClockKeepsItsReportUntilTheLyricsReopen() {
        TimingLog.clear()
        singing.answer = { sung(FAR_MS) }
        openLyrics()
        plays(positionMs = 0)
        passes(500)
        waitUntil { model().uiState.lyricsSynced && model().uiState.reportOffer }
        assertTrue(TimingLog.lastMinute(), TimingLog.lastMinute().contains("clock sure true"))
        val song = checkNotNull(model().uiState.lyricsFor)
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
    }

    @Test
    fun pickedUpPartwayWordsHeardFarOffAreKeptForNextTime() {
        // Timed for another take, the words are seconds off: far more than the app's clock can be behind.
        heardFarOffTwice(FAR_MS)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[2].timeMs == 8_000 + FAR_MS }
        // So it's the words that are off, and the lines heard are kept: played again, they start where they're sung.
        assertTrue(model().uiState.lyricsSynced)
        assertTrue(prefs().contains("lyrics_sync"))
        // The app's clock may still be a little behind, so the singing is heard again next time.
        assertFalse(prefs().contains("sung_heard"))
    }

    @Test
    fun twoDifferentOffsetsInOnePlayDoNotUseCrossPlayTolerance() {
        TimingLog.clear()
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A distant star is shining", "The morning comes again", "We walk into the daylight")
        val times = listOf(4, 7, 10, 32, 35, 38, 41, 44, 47)
        lyricsTimedFor(null, times)
        singing.answer = {
            when (singing.hears) {
                1 -> sungAt(times, times.map { -3_540L })
                2 -> sungAt(times, times.map { -2_170L })
                else -> awaitCancellation()
            }
        }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        assertEquals(-3_540L, LyricsSyncStore(prefs()).pending(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines)?.offsetMs)
        passes(30_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertTrue(TimingLog.lastMinute(), TimingLog.lastMinute().contains("sung -2170 off"))
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    /** Lines at [times] seconds, each heard sung [offMs] later, from where the song is as it's heard, for as long as it is, or its first [seconds]. */
    private fun sungAt(times: List<Int>, offMs: List<Long>, seconds: Int = SingingListener.SECONDS, speed: Float = 1f) = SystemClock.elapsedRealtime().let { now ->
        // Played at [speed], a while hears that much of the song, and each word comes that much later or sooner.
        val at = ((now - startedAt) * speed).toLong() + startedFromMs
        Sung(now, lines.indices.filter { times[it] * 1_000L + offMs[it] in at until at + (seconds * 1_000L * speed).toLong() }.flatMap { index ->
            lines[index].split(' ').mapIndexed { word, text -> HeardWord(text, ((times[index] * 1_000L + offMs[index] + SungAlignment.HEARD_LATE_MS + word * 300L - at) / speed).toLong()) }
        })
    }

    @Test
    fun aSongLongerThanWhatsHeardAtOnceIsHeardThroughEachLineWhereItsSung() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        // A second later as a whole, and some lines more or less, as the words' own timing is off by a little here and there.
        singing.answer = { sungAt(times, listOf(1_000, 1_000, 1_300, 1_300, 900, 1_300)) }
        openLyrics()
        plays()
        // Heard from just before the first line.
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        // The lines heard are where they're sung, and those after keep to how far off the last of them was.
        assertEquals(listOf(3_000L, 6_000L, 9_300L, 31_300L, 34_300L, 37_300L), model().uiState.lyricLines.map { it.timeMs })
        assertFalse(prefs().contains("sung_heard"))
        // Where the next lines are sung, they're heard too, and that's the song.
        passes(32_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[4].timeMs == 33_900L }
        assertEquals(listOf(3_000L, 6_000L, 9_300L, 31_300L, 33_900L, 37_300L), model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("sung_heard"))
        passes(30_000)
        assertEquals(2, singing.hears)
    }

    @Test
    fun atHalfSpeedAWhileHearsHalfAsMuchOfTheSongSoTheLinesAfterItAreHeardNext() {
        // A while's 20 seconds hear 10 of the song: lines 2 to 8 in the first, 13 to 19 in the next, a little further off.
        val times = listOf(2, 5, 8, 13, 16, 19)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, listOf(1_000L, 1_000L, 1_000L, 1_300L, 1_300L, 1_300L), speed = 0.5f) }
        openLyrics()
        plays(speed = 0.5f)
        // Heard from just before the first line, which half speed takes twice as long to reach.
        passes(1_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        assertFalse(prefs().contains("sung_heard"))
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 14_300L }
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 14_300L, 17_300L, 20_300L), model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("sung_heard"))
    }

    @Test
    fun aWhileStartsALittleLessBeforeALineWhenThatLetsItsThirdLineBeHeard() {
        // Heard from a second and a half before the first line, the third would start in the while's last seconds, only half heard.
        val times = listOf(2, 10, 18, 24, 28, 32)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 1_000L }) }
        openLyrics()
        plays()
        // So it's heard from a little later, still before the first line, not from the second.
        passes(1_500)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[0].timeMs == 3_000L }
    }

    /** The opening is timed 3.55 s late. Only [clear] lines can be made out in the recording. */
    private fun delayedOpening(clear: IntRange): List<Long> {
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        val times = listOf(19_500L, 27_500, 32_500, 38_500, 43_450, 49_450)
        lyricsTimedFor(null, timesMs = times)
        val starts = mutableListOf<Long>()
        val window = SingingListener.SECONDS * 1_000L
        // Words outside the recording cannot help place a line.
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            val from = now - startedAt
            starts += from
            val words = clear.flatMap { line ->
                lines[line].split(' ').mapIndexedNotNull { i, word ->
                    val at = times[line] - 3_550 + i * 600 - from
                    if (at in 0 until window) HeardWord(word, at + SungAlignment.HEARD_LATE_MS) else null
                }
            }
            kotlinx.coroutines.delay(window + 5_801)
            Sung(now, words)
        }
        openLyrics()
        plays()
        return starts
    }

    @Test
    fun aClearOpeningPutsTheNextLineInTimeBeforeItIsSung() {
        val starts = delayedOpening(0..2)
        passes(39_800)
        assertEquals("Capture starts $starts", 39_900L, model().uiState.lyricLines[4].timeMs)
        assertEquals(2, starts.size)
        assertTrue(starts[1] + READING_TIMING_MS <= 39_900)
    }

    @Test
    fun aLineTimedLateIsHeardWholeWhileTheFirstCaptureTakesSecondsToDecode() {
        val starts = delayedOpening(4..4)
        val window = SingingListener.SECONDS * 1_000L
        passes(70_000)
        assertEquals("Capture starts $starts", 39_900L, model().uiState.lyricLines[4].timeMs)
        assertEquals(2, starts.size)
        assertEquals(window + 5_801, starts[1] - starts[0])
        assertTrue("Capture starts $starts", starts[1] + READING_TIMING_MS <= 39_900 && starts[1] + window - READING_TIMING_MS >= 45_900)
    }

    /** Overlapping capture helper that separates 20 s recording from [decodeMs] decoding. */
    private fun overlappingOpening(
        times: List<Long>,
        clear: IntRange,
        cueShiftMs: Long = 3_550L,
        decodeMs: Long = 5_801L,
        onCapture: (Long) -> Unit = {},
    ): Pair<List<Long>, List<Long>> {
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        lyricsTimedFor(null, timesMs = times)
        val starts = mutableListOf<Long>()
        val decodedStarts = mutableListOf<Long>()
        val window = SingingListener.SECONDS * 1_000L
        val overlapping = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false

            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                val from = now - startedAt
                starts += from
                onCapture(from)
                val words = clear.flatMap { line ->
                    lines[line].split(' ').mapIndexedNotNull { i, word ->
                        val at = times[line] - cueShiftMs + i * 600 - from
                        if (at in 0 until window) HeardWord(word, at + SungAlignment.HEARD_LATE_MS) else null
                    }
                }
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(decodeMs)
                        decodedStarts += from
                        return Sung(now, words).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> overlapping }
        openLyrics()
        plays()
        return starts to decodedStarts
    }

    @Test
    fun overlappingCaptureCoversSixSecondSpacingWithoutHurtingOpeningVoiceCheck() {
        // Reconstructed Case 2 (6 s spacing): opening keeps its 18 s start (preserving the 8 s voice check),
        // and capture 2 begins at 38 s while capture 1 decodes so the 39.9 s line is heard whole.
        val times = listOf(19_500L, 25_500, 32_500, 38_500, 43_450, 49_450)
        val (starts, decoded) = overlappingOpening(times, clear = 4..4, cueShiftMs = 3_550L)
        passes(70_000)
        assertEquals("Capture starts $starts", 18_000L, starts[0])
        assertEquals("Capture starts $starts", 38_000L, starts[1])
        assertEquals("Decoded starts $decoded", listOf(18_000L, 38_000L), decoded)
        assertEquals("Capture starts $starts", 39_900L, model().uiState.lyricLines[4].timeMs)
    }

    @Test
    fun overlappingCaptureCoversShiftedOpeningCuesDuringDecode() {
        // Reconstructed Case 3 (+3.55 s shifted cues): line 4 timed at 47.0 s (sung at 43.45 s) falls inside
        // the 38-43.8 s decode pause sequentially, but overlapping pre-capture starts at 39.5 s and places it.
        val times = listOf(19_500L, 27_500, 32_500, 36_000, 47_000, 53_000)
        val (starts, decoded) = overlappingOpening(times, clear = 4..4, cueShiftMs = 3_550L)
        passes(75_000)
        assertEquals("Capture starts $starts", 18_000L, starts[0])
        assertEquals("Capture starts $starts", 39_500L, starts[1])
        assertEquals("Decoded starts $decoded", listOf(18_000L, 39_500L), decoded)
        assertEquals("Capture starts $starts", 43_450L, model().uiState.lyricLines[4].timeMs)
    }

    @Test
    fun fastDecodeCancelsUnstartedPreCaptureAndSchedulesFreshly() {
        // Line 4 at 47.0 s gives preDelay = 1_500 ms at end = 38.0 s, but decode finishes in 500 ms
        // (before pre-capture starts recording), so the unstarted pre-capture is cancelled and capture 2
        // waits normally until 45.5 s (47.0 s - 1.5 s).
        val times = listOf(19_500L, 27_500, 32_500, 36_000, 47_000, 53_000)
        val (starts, decoded) = overlappingOpening(times, clear = 0..4, cueShiftMs = 0L, decodeMs = 500L)
        passes(75_000)
        assertEquals("Capture starts $starts", listOf(18_000L, 45_500L), starts.take(2))
        assertEquals("Decoded starts $decoded", listOf(18_000L, 45_500L), decoded)
    }

    @Test
    fun overlappingCaptureDoesNotPreCaptureForLinesAlreadyInsideWindowOne() {
        // A solo line already inside window 1 (34 s) with the next line far away (90 s) must NOT start a pre-capture
        // during decode.
        val sparseTimes = listOf(19_500L, 25_000, 28_000, 31_000, 34_000, 90_000)
        val (sparseStarts, _) = overlappingOpening(sparseTimes, clear = 0..4, cueShiftMs = 0L, decodeMs = 5_801L)
        passes(50_000)
        assertEquals("Sparse starts $sparseStarts", listOf(18_000L), sparseStarts)
    }

    @Test
    fun overlappingCaptureReusesPreCaptureAfterAlignedFirstWindowUsingRealStartTime() {
        // Window 1 aligns cleanly (clear = 0..4, cueShiftMs = 0L -> straightOn = false) so takeUsablePreCapture
        // checks preCaptureCovers against PreCapture.startedAtWallMs (38 s). Kills returning 0L from startedAtWallMs.
        val times = listOf(19_500L, 25_500, 32_500, 38_500, 43_450, 49_450)
        val (starts, decoded) = overlappingOpening(times, clear = 0..4, cueShiftMs = 0L, decodeMs = 5_801L)
        passes(70_000)
        assertEquals("Starts $starts", listOf(18_000L, 38_000L), starts.take(2))
        assertEquals("Decoded $decoded", listOf(18_000L, 38_000L), decoded)
    }

    @Test
    fun overlappingCaptureCancelsUnusedPreCaptureWhenSongEnds() {
        // After 2 unmatched windows, pausing and resuming starts a fresh SingingPass (straightOn = false, singingTries = 2).
        // Window 3 (line at 55 s) starts a pre-capture during decode for line at 79 s, then decode #3 returns unmatched
        // (singingTries == 3 -> done = true), so normal exit of while (!done) cancels the active pre-capture.
        lines = listOf(
            "The lantern by the gate", "Every river winds through the valley to the sea",
            "Under the yellow moon tonight", "Hold the morning light ahead",
            "Down the narrow road we go", "Morning comes again soon",
        )
        val times = listOf(2_000L, 35_000, 58_000, 90_000, 120_000, 150_000)
        lyricsTimedFor(null, timesMs = times)
        var preCaptureStarted = false
        var preCaptureCancelled = false
        var preCaptureCompleted = false
        val decoded = mutableListOf<Long>()
        val window = SingingListener.SECONDS * 1_000L
        var captures = 0
        val overlapping = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val index = captures++
                val now = SystemClock.elapsedRealtime()
                val from = now - startedAt
                if (index == 3) {
                    preCaptureStarted = true
                    try {
                        kotlinx.coroutines.delay(window)
                        preCaptureCompleted = true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        preCaptureCancelled = true
                        throw e
                    }
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(2_000L)
                        decoded += from
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> overlapping }
        openLyrics()
        plays()
        // Window 1 (0.5..22.5 s) finishes unmatched (singingTries == 1), then Window 2 starts at 22.5 s (singingTries == 2).
        // Pause during Window 2 at 25 s so singingTries stays 2 while SingingPass aborts.
        passes(25_000)
        assertEquals(2, captures)
        val posNow = checkNotNull(playback.playing.value).clock.positionAt(SystemClock.elapsedRealtime())
        plays(positionMs = posNow, playing = false)
        passes(20_000)
        // Resume without jumping: fresh SingingPass starts with straightOn = false and singingTries = 2.
        // Window 3 starts at 53.5 s (line at 55 s), finishes at 73.5 s, launches pre-capture #4 during decode (for line at 79 s),
        // and decode #3 returns unmatched (singingTries == 3 -> done = true) so normal exit cancels pre-capture #4.
        plays(positionMs = posNow, playing = true)
        passes(75_000)
        assertTrue("Expected pre-capture #4 to start during decode #3", preCaptureStarted)
        assertTrue("Expected pre-capture #4 to be cancelled when done = true", preCaptureCancelled)
        assertFalse("Cancelled pre-capture #4 must not run to completion", preCaptureCompleted)
        // Kills singingTries++ -> singingTries-- (which would keep decoding past 3 tries).
        assertEquals(2, decoded.size)
    }

    @Test
    fun overlappingCaptureFetchesMissingSpeechModelAutomatically() {
        var autoFetched = 0
        val missing = object : OverlappingSingingHearing {
            override val missesModel = true
            override val heardNoSound = false
            override suspend fun fetchModel() = false
            override suspend fun fetchModelIfAllowed(): Boolean {
                autoFetched++
                return false
            }

            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null
            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging? = null
        }
        MainActivity.singingFactory = { _, _ -> missing }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { autoFetched == 1 }
    }

    @Test
    fun overlappingCaptureDiscardsStalePreCaptureWhenFirstWindowShiftsLinesPastItsWindow() {
        // Window 1 starts at 500 ms (ends 20.5 s). Line 4 is timed at 29.5 s so pre-capture starts at 22.0 s
        // (usable tail 39.0 s), then window 1 shifts lines +11.0 s later (putting line 4 at 40.5 s -> start 39.0 s,
        // past the usable tail), so the stale pre-capture is cancelled and a fresh capture runs at 39.0 s instead.
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        val times = listOf(2_000L, 4_500, 7_000, 10_000, 29_500, 65_000)
        lyricsTimedFor(null, timesMs = times)
        val starts = mutableListOf<Long>()
        val decoded = mutableListOf<Long>()
        val window = SingingListener.SECONDS * 1_000L
        val overlapping = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                val from = now - startedAt
                starts += from
                val words = (0..4).flatMap { line ->
                    lines[line].split(' ').mapIndexedNotNull { i, word ->
                        val at = times[line] + 11_000 + i * 200 - from
                        if (at in 0 until window) HeardWord(word, at + SungAlignment.HEARD_LATE_MS) else null
                    }
                }
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(5_801L)
                        decoded += from
                        return Sung(now, words).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> overlapping }
        openLyrics()
        plays()
        passes(70_000)
        // Capture 0 (500 ms) decoded; pre-capture 1 (22.0 s) was discarded without decoding; fresh capture 2 (39.0 s) decoded.
        assertEquals("Starts $starts", listOf(500L, 22_000L, 39_000L), starts.take(3))
        assertEquals("Decoded $decoded", listOf(500L, 39_000L), decoded.take(2))
    }

    @Test
    fun preCapturedUnmatchedWindowStillCountsTowardMaxSingingTries() {
        // When Window 2 consumes a pre-capture (pre != null path) and all windows go unmatched, singingTries must
        // still increment on Window 2 so decoding stops after 3 total unmatched windows (kills singingTries++ -> -- on pre != null).
        lines = listOf(
            "The lantern by the gate", "Two bells ring", "Almost home now",
            "Every river winds through the valley to the sea",
            "Under the yellow moon tonight we sing aloud",
            "Hold the morning light across the ridge ahead",
            "Down the narrow road we go together again",
            "Morning comes again across the quiet valley",
        )
        val preTimes = listOf(2_000L, 5_000, 8_000, 23_000, 46_000, 70_000, 95_000, 120_000)
        lyricsTimedFor(null, timesMs = preTimes)
        val window = SingingListener.SECONDS * 1_000L
        var preDecoded = 0
        val preFirstFlags = mutableListOf<Boolean>()
        val preUnmatched = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                preFirstFlags += (first != null)
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(2_000L)
                        preDecoded++
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> preUnmatched }
        openLyrics()
        plays()
        passes(150_000)
        assertEquals(listOf(true, false, true), preFirstFlags)
        assertEquals(3, preDecoded)
    }

    @Test
    fun overlappingCaptureStopsAfterMaxUnmatchedTriesAndHandlesNullCapture() {
        // 3 consecutive unmatched windows hit SINGING_TRIES = 3 and stop decoding (kills singingTries++ -> --).
        lines = listOf(
            "The lantern by the gate", "Every river winds through the valley to the sea",
            "Under the yellow moon tonight", "Hold the morning light ahead",
            "Down the narrow road we go", "Morning comes again soon",
        )
        val times = listOf(2_000L, 45_000, 90_000, 135_000, 180_000, 225_000)
        lyricsTimedFor(null, timesMs = times)
        var decoded = 0
        val starts = mutableListOf<Long>()
        val firstCallbacks = mutableListOf<Boolean>()
        val window = SingingListener.SECONDS * 1_000L
        val unmatched = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                starts += now
                firstCallbacks += (first != null)
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(500L)
                        decoded++
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> unmatched }
        openLyrics()
        plays()
        passes(200_000)
        assertEquals(3, decoded)
        assertEquals(3, starts.size)
        // Window 2 enters with straightOn == true, so stepOverlapping must NOT launch a blind pre-capture for Window 3
        // during Window 2's decode; Window 3 starts only after Window 2's 500 ms decode ends and keeps first != null.
        assertTrue(
            "Expected Window 3 to start after Window 2 decode finished (starts=$starts)",
            starts[2] >= starts[1] + window + 500L,
        )
        assertEquals(listOf(true, true, true), firstCallbacks)

        // When capture returns null with missesModel == false (e.g. heardNoSound), captureOnce aborts without auto-fetching.
        controller?.destroyAndSettle()
        var autoFetched = 0
        var nullCaptures = 0
        val silent = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = true
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed(): Boolean {
                autoFetched++
                return false
            }

            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null
            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging? {
                nullCaptures++
                return null
            }
        }
        MainActivity.singingFactory = { _, _ -> silent }
        openLyrics()
        plays(positionMs = 1_000)
        passes(5_000)
        assertEquals(1, nullCaptures)
        assertEquals(0, autoFetched)
    }

    @Test
    fun overlappingCaptureDoubtsTimingOnQuietFirstCheckAndSkipsPreCaptureWhileDoubted() {
        // Kills putInTime and heardTo == null conditionals in nextRecordedWindow and verifies F7 (!unheard skips pre-capture).
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        val times = listOf(2_000L, 5_000, 8_000, 11_000, 25_000, 60_000)
        lyricsTimedFor(null, timesMs = times)
        val starts = mutableListOf<Long>()
        val firstPassed = mutableListOf<Boolean>()
        val window = SingingListener.SECONDS * 1_000L
        val overlapping = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                val from = now - startedAt
                starts += from
                firstPassed += (first != null)
                kotlinx.coroutines.delay(SingingListener.FIRST_SECONDS * 1_000L)
                // QUIET_HEARINGS (2) quiet early checks on Window 1 trigger doubtTiming(true) (unheard = true).
                if (first?.invoke(Sung(now, emptyList())) == true) {
                    first.invoke(Sung(now, emptyList()))
                }
                kotlinx.coroutines.delay(window - SingingListener.FIRST_SECONDS * 1_000L)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(5_801L)
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> overlapping }
        openLyrics()
        plays()
        passes(35_000)
        // Window 1 doubted timing via first check, so pre-capture was skipped during decode (Window 2 waited until after decode at 26.3 s).
        assertFalse(model().uiState.following?.timingKnown ?: true)
        assertTrue("Expected capture 2 to run after decode, starts=$starts", starts.size >= 2 && starts[1] >= 26_000L)
        assertEquals(listOf(true, true), firstPassed.take(2))
    }

    @Test
    fun overlappingCaptureAbortsAndCancelsPreCaptureOnNullDecodePauseOrNullPreCapture() {
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        val times = listOf(2_000L, 5_000, 8_000, 11_000, 25_000, 60_000)
        lyricsTimedFor(null, timesMs = times)
        val window = SingingListener.SECONDS * 1_000L

        // Case A: decode returns null while pre-capture is active -> ABORTED cancels pre-capture (kills Mutant #8/#10).
        var preCancelledA = false
        var preCompletedA = false
        var callsA = 0
        val nullDecode = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = callsA++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    try {
                        kotlinx.coroutines.delay(window)
                        preCompletedA = true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        preCancelledA = true
                        throw e
                    }
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung? {
                        kotlinx.coroutines.delay(2_000L)
                        return null
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> nullDecode }
        openLyrics()
        plays()
        passes(45_000)
        assertTrue("Expected pre-capture cancelled on null decode", preCancelledA)
        assertFalse(preCompletedA)

        // Case B: playback pauses during decode (stillPlays false inside recordSung and after decode) -> ABORTED cancels pre-capture.
        controller?.destroyAndSettle()
        var preCancelledB = false
        var callsB = 0
        val pauseInDecode = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = callsB++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    try {
                        kotlinx.coroutines.delay(window)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        preCancelledB = true
                        throw e
                    }
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(1_000L)
                        // Pause playback mid-decode without cancelling singingJob (same song, paused clock).
                        playback.playing.value = checkNotNull(playback.playing.value).let {
                            it.copy(clock = it.clock.copy(playing = false))
                        }
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> pauseInDecode }
        openLyrics()
        plays()
        passes(45_000)
        assertTrue("Expected pre-capture cancelled when playback paused during decode", preCancelledB)

        // Case C: pre-capture returns null -> nextRecordedWindow returns null cleanly (Uncovered #9).
        controller?.destroyAndSettle()
        var callsC = 0
        val nullPre = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging? {
                val idx = callsC++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    kotlinx.coroutines.delay(3_000L)
                    return null
                }
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(1_000L)
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> nullPre }
        openLyrics()
        plays()
        passes(45_000)
        assertEquals(2, callsC)

        // Case D: playback pauses while awaiting a usable pre-capture -> nextRecordedWindow sees !stillPlays and returns null.
        controller?.destroyAndSettle()
        var decodedD = 0
        var callsD = 0
        val pauseDuringPreAwait = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = callsD++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    kotlinx.coroutines.delay(5_000L)
                    // Window 1 decode (1 s) has already finished and step 2 is suspended in pre.await(); pause now!
                    playback.playing.value = checkNotNull(playback.playing.value).let {
                        it.copy(clock = it.clock.copy(playing = false))
                    }
                    kotlinx.coroutines.delay(1_000L)
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(1_000L)
                        decodedD++
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> pauseDuringPreAwait }
        openLyrics()
        plays()
        passes(45_000)
        assertEquals(2, callsD)
        assertEquals(1, decodedD)

        // Case E: playback stops completely (uiState.following becomes null) while awaiting a usable pre-capture.
        controller?.destroyAndSettle()
        var decodedE = 0
        var callsE = 0
        val stopDuringPreAwait = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = callsE++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    kotlinx.coroutines.delay(5_000L)
                    playback.playing.value = null
                    kotlinx.coroutines.delay(1_000L)
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(1_000L)
                        decodedE++
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> stopDuringPreAwait }
        openLyrics()
        plays()
        passes(45_000)
        assertEquals(2, callsE)
        assertEquals(1, decodedE)

        // Case F: playback seeks +10 s (linedUpFollowing stays non-null, stillPlays becomes false) while awaiting a usable pre-capture.
        controller?.destroyAndSettle()
        var decodedF = 0
        var callsF = 0
        val seekDuringPreAwait = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = callsF++
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    kotlinx.coroutines.delay(5_000L)
                    val cur = checkNotNull(playback.playing.value)
                    val at = SystemClock.elapsedRealtime()
                    playback.playing.value = cur.copy(
                        clock = PlaybackClock(positionMs = cur.clock.positionAt(at) + 10_000L, atMs = at, playing = true),
                    )
                    kotlinx.coroutines.delay(1_000L)
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(1_000L)
                        decodedF++
                        return Sung(now, emptyList()).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> seekDuringPreAwait }
        openLyrics()
        plays()
        passes(45_000)
        assertEquals(2, callsF)
        assertEquals(1, decodedF)
    }

    @Test
    fun chainedPreCapturesRefreshPlayingClockAcrossSmallDriftsAndDiscardPreCaptureWhenDecodeDoubtsTiming() {
        // Finding 1: 3 chained pre-captures each receive a +180 ms MediaSession clock nudge (< STEADY_CLOCK_MS = 300 ms
        // per step, +360 ms total > 300 ms vs Window 1). Because nextRecordedWindow returns fresh uiState.following,
        // Window 3 does NOT abort with !stillPlays against Window 1's frozen clock.
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea",
            "Under the yellow moon tonight we sing",
            "Hold the morning light across the ridge",
            "Morning comes again",
        )
        val times = listOf(2_000L, 5_000, 8_000, 11_000, 23_000, 44_000, 65_000, 85_000)
        lyricsTimedFor(null, timesMs = times)
        val window = SingingListener.SECONDS * 1_000L
        var decoded = 0
        var captures = 0
        val chained = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = captures++
                val now = SystemClock.elapsedRealtime()
                kotlinx.coroutines.delay(window)
                // Small +180 ms MediaSession clock update at the end of pre-captures 1 and 2 (+360 ms cumulative > 300 ms
                // vs Window 0, while each step is 180 ms < STEADY_CLOCK_MS = 300 ms against the refreshed previous window).
                if (idx == 1 || idx == 2) {
                    val cur = checkNotNull(playback.playing.value)
                    val at = SystemClock.elapsedRealtime()
                    playback.playing.value = cur.copy(clock = cur.clock.copy(positionMs = cur.clock.positionAt(at) + 180L, atMs = at))
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(2_000L)
                        decoded++
                        // Match one solo line cleanly on each window so singingTries resets and windows chain via pre-capture.
                        val lineIdx = when (idx) {
                            0 -> 0
                            1 -> 4
                            else -> 5
                        }
                        val posAtStart = checkNotNull(playback.playing.value).clock.positionAt(now)
                        val words = lines[lineIdx].split(' ').mapIndexed { i, w ->
                            HeardWord(w, times[lineIdx] + i * 200L + SungAlignment.HEARD_LATE_MS - posAtStart)
                        }
                        return Sung(now, words).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> chained }
        openLyrics()
        plays()
        passes(85_000)
        assertTrue("Expected at least 3 chained windows decoded despite +360 ms cumulative small nudges, got $decoded", decoded >= 3)

        // Finding 3: When Window 1's decode doubts timing (foundSinging -> doubtTiming(true), unheard = true) while
        // a first = null pre-capture is already running, takeUsablePreCapture must cancel that pre-capture and run a
        // fresh capture with first != null so the 8 s heardFirst recovery is preserved.
        controller?.destroyAndSettle()
        prefs().edit().clear().commit()
        var preCancelled = false
        val firstCallbacks = mutableListOf<Boolean>()
        var calls = 0
        val doubtInDecode = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val idx = calls++
                firstCallbacks += (first != null)
                val now = SystemClock.elapsedRealtime()
                if (idx == 1) {
                    try {
                        kotlinx.coroutines.delay(window)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        preCancelled = true
                        throw e
                    }
                } else {
                    kotlinx.coroutines.delay(window)
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        kotlinx.coroutines.delay(2_000L)
                        // Unmatched voice heard at 15 s (past the 3rd line at 8 s) with voiced == false -> foundSinging calls doubtTiming(true).
                        return Sung(now, listOf(HeardWord("unrelated", 15_000L))).also { readings?.invoke(it).let {} }
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> doubtInDecode }
        openLyrics()
        plays()
        passes(50_000)
        assertTrue("Expected first=null pre-capture to be cancelled once decode doubted timing", preCancelled)
        // Call 0 (initial, first!=null), Call 1 (cancelled pre-capture, first==null), Call 2 (fresh recovery, first!=null).
        assertEquals(listOf(true, false, true), firstCallbacks.take(3))
    }

    @Test
    fun overlappingCaptureAbortsWhenPlaybackChangesDuringCaptureOrPreCaptureDelay() {
        lines = listOf(
            "The lantern by the gate", "Two bells", "Almost home", "Down the hill",
            "Every river winds through the valley to the sea", "Morning comes",
        )
        val times = listOf(19_500L, 27_500, 32_500, 36_000, 47_000, 53_000)
        lyricsTimedFor(null, timesMs = times)
        val window = SingingListener.SECONDS * 1_000L

        // Case A: playback pauses during captureOnce -> nextRecordedWindow returns null without decoding.
        var decodedA = 0
        val pauseInCapture = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                val now = SystemClock.elapsedRealtime()
                kotlinx.coroutines.delay(1_000L)
                playback.playing.value = checkNotNull(playback.playing.value).let {
                    it.copy(clock = it.clock.copy(playing = false))
                }
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        decodedA++
                        return Sung(now, emptyList())
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> pauseInCapture }
        openLyrics()
        plays()
        passes(25_000)
        assertEquals(0, decodedA)

        // Case B: playback pauses during pre-capture's delay(delayMs) -> startPreCapture skips captureOnce (Uncovered #13).
        controller?.destroyAndSettle()
        var capturesB = 0
        val pauseInPreDelay = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                capturesB++
                val now = SystemClock.elapsedRealtime()
                kotlinx.coroutines.delay(window)
                return object : RecordedSinging {
                    override val startedAtMs = now
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        // preDelay is 1_500 ms; pause at 500 ms so startPreCapture wakes at 1_500 ms with !stillPlays.
                        kotlinx.coroutines.delay(500L)
                        playback.playing.value = checkNotNull(playback.playing.value).let {
                            it.copy(clock = it.clock.copy(playing = false))
                        }
                        kotlinx.coroutines.delay(2_000L)
                        return Sung(now, emptyList())
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> pauseInPreDelay }
        openLyrics()
        plays()
        passes(50_000)
        assertEquals(1, capturesB)

        // Case C: playback pauses during initial untilSung delay on overlapping path -> linedUpFollowing() returns null.
        controller?.destroyAndSettle()
        var capturesC = 0
        val neverCalled = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = null

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging? {
                capturesC++
                return null
            }
        }
        MainActivity.singingFactory = { _, _ -> neverCalled }
        openLyrics()
        plays()
        passes(5_000)
        playback.playing.value = checkNotNull(playback.playing.value).let {
            it.copy(clock = it.clock.copy(playing = false))
        }
        passes(20_000)
        assertEquals(0, capturesC)

        // Case D: playback pauses during initial untilSung delay on sequential path -> stepSequential aborts cleanly.
        controller?.destroyAndSettle()
        var hearsD = 0
        val seqNeverCalled = object : SingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? {
                hearsD++
                return null
            }
        }
        MainActivity.singingFactory = { _, _ -> seqNeverCalled }
        openLyrics()
        plays()
        passes(5_000)
        playback.playing.value = checkNotNull(playback.playing.value).let {
            it.copy(clock = it.clock.copy(playing = false))
        }
        passes(20_000)
        assertEquals(0, hearsD)
    }

    @Test
    fun overlappingReadingOnlyPassFinishesAndScoresReadingsWithoutEarlyCheck() {
        // Kills Mutant #12 (stepOverlapping return FINISHED vs ABORTED), Mutant #13 (recordSung returns ReadingWindow),
        // and covers putInTime == false (first == null) in nextRecordedWindow.
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "身体を休める", "机の上の時計", "乾いた紙を折る", "またあした")
        val times = listOf(3, 6, 9, 12, 15)
        lyricsTimedFor(seconds = 40, times = times, noSungReadings = true)
        val firstCallbacks = mutableListOf<Boolean>()
        val scorer = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -10f else -30f }.toFloatArray()
        }
        val overlapping = object : OverlappingSingingHearing {
            override val missesModel = false
            override val heardNoSound = false
            override suspend fun fetchModel() = true
            override suspend fun fetchModelIfAllowed() = false
            override suspend fun hear(
                language: String?,
                readings: (suspend (Sung) -> ReadingWindow?)?,
                align: (suspend (Sung) -> AlignmentWindow?)?,
                first: (suspend (Sung) -> Boolean)?,
            ): Sung? = capture(language, first).decode(language, readings, align)

            override suspend fun capture(language: String?, first: (suspend (Sung) -> Boolean)?): RecordedSinging {
                firstCallbacks += (first != null)
                val heard = sungAt(times, List(times.size) { 0L })
                kotlinx.coroutines.delay(SingingListener.SECONDS * 1_000L)
                return object : RecordedSinging {
                    override val startedAtMs = heard.startedAtMs
                    override suspend fun decode(
                        language: String?,
                        readings: (suspend (Sung) -> ReadingWindow?)?,
                        align: (suspend (Sung) -> AlignmentWindow?)?,
                    ): Sung {
                        val wanted = readings?.invoke(heard)
                        if (wanted != null) {
                            val delivery = wanted.delivery
                            if (delivery != null) {
                                delivery.start({ it.decode(scorer) }, {}, { it.decode(scorer) })
                            } else {
                                return heard.copy(readings = wanted.decode(scorer))
                            }
                        }
                        return heard
                    }
                }
            }
        }
        MainActivity.singingFactory = { _, _ -> overlapping }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        // Mark the song already timed so hearSinging runs a reading-only pass (putInTime == false).
        SungStore(prefs()).save(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines)
        plays(positionMs = 500, durationMs = 40_000)
        passes(30_000)
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.by == Reader.HEARD }
        assertEquals(listOf(false), firstCallbacks)
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
        waitUntil { prefs().contains("sung_readings_scored") }
    }

    @Test
    fun heardNoSingingWhereTheWordsAreTimedItHearsOnWithNothingElseHappening() {
        // Timed into an intro, as YouTube Music's words for an edit can be: the first while hears only music.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { if (singing.hears == 1) Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("[MUSIC]", 380))) else sungAt(times, times.map { 1_000L }) }
        openLyrics()
        plays()
        // Heard from just before the first line.
        passes(500)
        waitUntil { singing.hears == 1 }
        assertFalse(model().uiState.lyricsSynced)
        // The song just plays on, and where the words are sung next, they're heard.
        passes(32_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(31_000L, model().uiState.lyricLines[3].timeMs)
    }

    @Test
    fun noVoiceInTheFirstSecondsHeardNoLineIsShownSungWhileTheRestIsHeard() {
        // Timed into an intro: the first seconds heard are music alone.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("[MUSIC]", 380))) }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        // Heard again a little later, as music alone too, before it was believed.
        assertEquals(1, singing.agains)
        // Only the first while is told so early.
        singing.early = null
        rest.complete(sungAt(times, times.map { 1_000L }))
        waitUntil { model().uiState.following?.timingKnown == true }
    }

    @Test
    fun musicAloneInTheFirstSecondsHeardAgainIsBelievedRatherThanHeardAThirdTime() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { musicAlone() }
        singing.again = { musicAlone() }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        passes(500)
        // Heard again once, as music alone too, the lines are doubted, and the listener isn't asked again.
        waitUntil { singing.answers.size == 2 }
        assertEquals(listOf(true, false), singing.answers.toList())
        waitUntil { model().uiState.following?.timingKnown == false }
        assertEquals(1, singing.agains)
        rest.complete(null)
    }

    @Test
    fun musicAloneInTheFirstSecondsIsHeardAgainALittleLaterBeforeTheLinesAreDoubted() {
        // Sung where the words are timed, but the speech model hears the first seconds as music alone.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { musicAlone() }
        singing.again = { Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.agains == 1 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        // Nor does the whole while heard as music alone doubt them, as a voice was heard in it.
        rest.complete(musicAlone())
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun aVoiceInTheFirstSecondsLeavesTheLinesShownSung() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { sungAt(times, times.map { 0L }) }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        // A voice heard, they're not heard again.
        assertEquals(0, singing.agains)
        rest.complete(null)
    }

    @Test
    fun aLineInTheFirstSecondsHeardALittleLessOffThanTheRestGoesWithThem() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        // The lines heard are a nudge off as a whole, and the third 50 ms less: too little to be off by itself.
        singing.early = { sungAt(times, listOf(150L, 150L, 100L, 150L, 150L, 150L), SingingListener.FIRST_SECONDS) }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[0].timeMs != 2_000L }
        assertEquals(TimingLog.lastMinute(), listOf(2_150L, 5_150L, 8_150L), model().uiState.lyricLines.take(3).map { it.timeMs })
        rest.complete(null)
    }

    @Test
    fun movedWhileTheFirstSecondsAreHeardTheyTellNothing() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val early = CompletableDeferred<Unit>()
        singing.early = { early.await(); Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("[MUSIC]", 380))) }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 }
        plays(positionMs = 60_000)
        early.complete(Unit)
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun wordsTimedFarEarlierThanSungAreHeardStraightOnNotWhereTheyreTimed() {
        // Timed for a take with a shorter intro: where the words are timed next, the singing's long gone.
        val times = listOf(2, 5, 8, 11, 44, 47)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 17_000L }) }
        openLyrics()
        plays()
        // Heard from just before the first line.
        passes(500)
        // The first while has a line at most, too little to tell, so no line is shown sung till the singing's found.
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        assertFalse(model().uiState.lyricsSynced)
        passes(20_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(22_000L, model().uiState.lyricLines[1].timeMs)
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun linesHeardInAWhilesFirstSecondsArePutInTimeBeforeTheRestIsIn() {
        // Timed for a take with a shorter intro: the singing's found straight on, on the next while.
        val times = listOf(2, 5, 8, 11, 44, 47)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { sungAt(times, times.map { 17_000L }, SingingListener.FIRST_SECONDS) }
        singing.answer = { if (singing.hears == 1) sungAt(times, times.map { 17_000L }) else rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        // Its first seconds hold lines enough to tell, so they're put where they're sung without waiting on the rest.
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(22_000L, model().uiState.lyricLines[1].timeMs)
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        rest.complete(null)
    }

    @Test
    fun resetPartwayThroughTheSongTheSingingIsntHeardOn() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 1_000L }) }
        openLyrics()
        plays()
        // Heard from just before the first line.
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        composeRule.runOnIdle { model().resetSync() }
        passes(40_000)
        assertEquals(1, singing.hears)
        assertEquals(2_000L, firstLineMs())
        assertTrue(prefs().contains("sung_heard"))
    }

    @Test
    fun putInTimeByHandPartwayTheSingingIsntHeardOn() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 1_000L }) }
        openLyrics()
        plays()
        // Heard from just before the first line.
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        composeRule.runOnIdle { model().nudgeSync(200) }
        passes(40_000)
        assertEquals(1, singing.hears)
        assertEquals(3_200L, firstLineMs())
    }

    @Test
    fun aStartSaidLateIsntSure() {
        // The app says it started from the start, but said so a while ago: Crosstune didn't see it start.
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        startedAt = SystemClock.elapsedRealtime() - 2_000
        startedFromMs = 0
        playback.playing.value = Following(PlaybackClock(0, startedAt), "YouTube Music", canSeek = true)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
    }

    @Test
    fun aStartSaidJustLateEnoughIsStillSure() {
        // The app says it started from the start, as late as Crosstune can still take it for the start.
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        startedAt = SystemClock.elapsedRealtime() - MainViewModel.SURE_START_MS
        startedFromMs = 0
        playback.playing.value = Following(PlaybackClock(0, startedAt), "YouTube Music", canSeek = true)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertTrue(model().uiState.lyricsSynced)
    }

    @Test
    fun aStartSaidJustFarEnoughInIsStillSure() {
        // The app says it starts as far into the song as Crosstune still takes for the start.
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(positionMs = MainViewModel.SURE_START_MS)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertTrue(model().uiState.lyricsSynced)
    }

    @Test
    fun aClockSaidJustCloseEnoughToWhereItPlayedOnToHasntJumped() {
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.lyricsSynced }
        passes(5_000)
        // Said again, as far ahead of where it played on to as can still be the same clock: the singing isn't heard again.
        plays(positionMs = startedFromMs + (SystemClock.elapsedRealtime() - startedAt) + MainViewModel.SAME_CLOCK_MS)
        passes(1_000)
        assertEquals(1, singing.hears)
    }

    @Test
    fun withoutTheSpeechModelItsOfferedByHandThenTheSingingIsHeard() {
        singing.missing = true
        singing.answer = { sung(SHIFT_MS) }
        val gate = kotlinx.coroutines.CompletableDeferred<Boolean>()
        singing.fetched = { singing.missing = !gate.await(); !singing.missing }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        assertFalse(model().uiState.lyricsSynced)
        // Missed on every try there is, it's still heard once the model's here.
        repeat(MainViewModel.SINGING_TRIES - 1) {
            val heard = singing.hears
            plays(positionMs = 100)
            waitUntil { singing.hears > heard }
        }
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        // While it comes, it spins and can't be asked for again.
        waitUntil { !shown(R.string.singing_model_download) }
        assertTrue(shown(R.string.singing_model_offer))
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        gate.complete(true)
        // Here now, the singing is heard with it and the words move.
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        assertFalse(shown(R.string.singing_model_offer))
        assertEquals(1, singing.fetches)
    }

    @Test
    fun decliningTheModelBeforeAnyManualDownloadLeavesTheOfferClosed() {
        singing.missing = true
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        composeRule.waitForIdle()
        assertFalse(shown(R.string.singing_model_offer))
        val heard = singing.hears
        plays(positionMs = 100)
        waitUntil { singing.hears > heard }
        assertEquals(0, singing.fetches)
        assertFalse(shown(R.string.singing_model_offer))
    }

    @Test
    fun aFetchThatFailsSaysSoAndClosedTheModelIsntOfferedAgain() {
        singing.missing = true
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        waitUntil { shown(R.string.singing_model_failed) }
        // Tried again from there.
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        waitUntil { singing.fetches == 2 && shown(R.string.singing_model_failed) }
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        composeRule.waitForIdle()
        assertFalse(shown(R.string.singing_model_failed))
        // Missed again while Crosstune stays open, it isn't offered again.
        val heard = singing.hears
        plays(positionMs = 100)
        waitUntil { singing.hears > heard }
        composeRule.waitForIdle()
        assertFalse(shown(R.string.singing_model_offer))
    }

    private class ModelDownload {
        val result = CompletableDeferred<Boolean>()
        val finished = CompletableDeferred<Unit>()
        @Volatile
        var cancelled = false
    }

    private fun withPendingSpeechModelDownload(check: (ModelDownload) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // The singing tests normally start in touch mode, where a button can't hold keyboard focus.
        instrumentation.setInTouchMode(false)
        try {
            val download = ModelDownload()
            singing.missing = true
            singing.answer = { if (singing.missing) null else sung(SHIFT_MS) }
            singing.fetched = {
                try {
                    download.result.await().also { succeeded ->
                        singing.missing = !succeeded
                        download.finished.complete(Unit)
                    }
                } catch (e: CancellationException) {
                    download.cancelled = true
                    throw e
                }
            }
            openLyrics()
            plays(positionMs = 1_000)
            waitUntil { shown(R.string.singing_model_offer) }
            composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
            waitUntil { singing.fetches == 1 && model().uiState.singingModel == ModelOffer.FETCHING }
            check(download)
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }

    private fun assertLateDownloadLeavesTheScreenAlone(download: ModelDownload, succeeded: Boolean, stays: SemanticsNodeInteraction) {
        stays.requestFocus()
        stays.assertIsFocused()
        val hears = singing.hears
        composeRule.runOnIdle { download.result.complete(succeeded) }
        waitUntil { download.finished.isCompleted }
        composeRule.waitForIdle()
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_failed))
        stays.assertIsFocused()
        if (succeeded) {
            // A restart can wait until the next lyric line before opening the microphone.
            passes(3_500)
            assertEquals(hears, singing.hears)
        }
    }

    @Test
    fun dismissingTheSpeechModelOfferCancelsTheDownloadAndLeavesFocusAlone() = withPendingSpeechModelDownload { download ->
        val stays = composeRule.onNodeWithContentDescription(app.getString(R.string.dismiss_button))
        stays.requestFocus()
        stays.assertIsFocused()
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        waitUntil { download.cancelled }
        composeRule.runOnIdle { download.result.complete(false) }
        composeRule.waitForIdle()
        assertTrue(singing.missing)
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_failed))
        assertFalse(shown(R.string.singing_model_offer))
        stays.assertIsFocused()
    }

    // A late success after leaving the words, or changing songs, clears nothing that's there and starts no hearing:
    // the words are closed, or the next song hasn't missed the model yet, so its own play is what hears it. Only a late
    // failure could show.
    @Test
    fun leavingLyricsWinsOverALateSpeechModelFailure() = withPendingSpeechModelDownload { download ->
        assertLateDownloadLeavesTheScreenAlone(download, false, leaveLyricsForSpeechModelDownload())
        assertNull(model().uiState.lyricsFor)
    }

    private fun leaveLyricsForSpeechModelDownload(): SemanticsNodeInteraction {
        composeRule.runOnIdle { model().dismissLyrics() }
        val label = app.getString(R.string.lyrics_button)
        val lyrics = hasText(label) or hasContentDescription(label)
        return composeRule.onAllNodes(lyrics)[0]
    }

    @Test
    fun changingSongsWinsOverALateSpeechModelFailure() = withPendingSpeechModelDownload { download ->
        val next = changeSongWhileTheSpeechModelDownloads()
        assertLateDownloadLeavesTheScreenAlone(download, false, composeRule.onNodeWithContentDescription(app.getString(R.string.dismiss_button)))
        assertEquals(next, model().uiState.lyricsFor)
    }

    @Test
    fun notNowCancelsTheDownloadAndKeepsTheNextSongFromOfferingIt() = withPendingSpeechModelDownload { download ->
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        waitUntil { download.cancelled }
        // The next song misses the model too, but it was turned down, so it gets no offer.
        val next = hearTheNextSongBeforeTheSpeechModelFinishes(download)
        val stays = composeRule.onNodeWithContentDescription(app.getString(R.string.dismiss_button))
        stays.requestFocus()
        stays.assertIsFocused()
        composeRule.waitForIdle()
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_offer))
        assertEquals(next, model().uiState.lyricsFor)
        stays.assertIsFocused()
    }

    @Test
    fun notNowCancelsTheDownloadAndKeepsTheWordsOpenedAgainFromOfferingIt() = withPendingSpeechModelDownload { download ->
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        waitUntil { download.cancelled }
        leaveLyricsForSpeechModelDownload().performClick()
        waitUntil { model().uiState.lyricLines.size == lines.size }
        val heard = singing.hears
        plays()
        waitUntil { singing.hears > heard }
        composeRule.waitForIdle()
        val stays = composeRule.onNodeWithContentDescription(app.getString(R.string.dismiss_button))
        stays.requestFocus()
        stays.assertIsFocused()
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_offer))
        assertNotNull(model().uiState.lyricsFor)
        stays.assertIsFocused()
    }

    private fun changeSongWhileTheSpeechModelDownloads(): MusicMetadata {
        val next = MusicMetadata("Next", "Other band")
        composeRule.runOnIdle {
            lyricsTimedFor(null, song = next)
            playback.onThePhone = Heard.Song(next, null)
            playback.playing.value = null
        }
        waitUntil { model().uiState.lyricsFor == next && model().uiState.lyricLines.size == lines.size }
        return next
    }

    private fun hearTheNextSongBeforeTheSpeechModelFinishes(download: ModelDownload): MusicMetadata {
        val next = changeSongWhileTheSpeechModelDownloads()
        val heard = singing.hears
        plays()
        // The fake returns null directly when it misses the model, without calling its answer.
        waitUntil { singing.hears > heard }
        composeRule.waitForIdle()
        assertFalse(download.finished.isCompleted)
        assertNull(model().uiState.singingModel)
        return next
    }

    @Test
    fun aNewSongCanOfferTheSpeechModelAfterTheOldDownloadFails() = withPendingSpeechModelDownload { download ->
        val next = hearTheNextSongBeforeTheSpeechModelFinishes(download)
        composeRule.runOnIdle { download.result.complete(false) }
        waitUntil { download.finished.isCompleted }
        composeRule.waitForIdle()
        assertEquals(next, model().uiState.lyricsFor)
        assertEquals(ModelOffer.MISSING, model().uiState.singingModel)
        assertTrue(shown(R.string.singing_model_download))
        assertFalse(shown(R.string.singing_model_failed))
    }

    @Test
    fun aNewSongThatMissedTheSpeechModelIsHeardWithItOnceTheOldDownloadSucceeds() = withPendingSpeechModelDownload { download ->
        val next = hearTheNextSongBeforeTheSpeechModelFinishes(download)
        val stays = composeRule.onNodeWithContentDescription(app.getString(R.string.dismiss_button))
        stays.requestFocus()
        val hears = singing.hears
        composeRule.runOnIdle { download.result.complete(true) }
        waitUntil { download.finished.isCompleted }
        // The song plays on steadily, with nothing else to start a hearing: it's heard because the model came.
        // A hearing can wait until the next lyric line before opening the microphone.
        passes(3_500)
        waitUntil { singing.hears > hears }
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        assertEquals(next, model().uiState.lyricsFor)
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_offer))
        stays.assertIsFocused()
    }

    @Test
    fun leavingTheNewSongClearsItsWaitingSpeechModelOffer() = withPendingSpeechModelDownload { download ->
        hearTheNextSongBeforeTheSpeechModelFinishes(download)
        assertLateDownloadLeavesTheScreenAlone(download, false, leaveLyricsForSpeechModelDownload())
        assertNull(model().uiState.lyricsFor)
    }

    @Test
    fun recreatingLyricsKeepsTheRunningSpeechModelDownload() = withPendingSpeechModelDownload { download ->
        val before = model()
        val song = before.uiState.lyricsFor
        controller = checkNotNull(controller).recreate()
        composeRule.waitForIdle()
        assertEquals(before, model())
        assertEquals(song, model().uiState.lyricsFor)
        assertEquals(ModelOffer.FETCHING, model().uiState.singingModel)
        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        assertFalse(shown(R.string.singing_model_download))
        // Asking again while it's already running starts no second download.
        composeRule.runOnIdle { model().fetchSingingModel() }
        assertEquals(1, singing.fetches)
        composeRule.runOnIdle { download.result.complete(false) }
        waitUntil { shown(R.string.singing_model_failed) }
        assertTrue(shown(R.string.singing_model_download))
        assertEquals(1, singing.fetches)
    }

    @Test
    fun aVoiceCheckDuringADownloadByHandDoesNotOfferTheModelIfItFails() = withPendingSpeechModelDownload { download ->
        prefs().edit().putBoolean("auto_reports", true).commit()
        val next = MusicMetadata("Next", "Other band")
        val words = fake.handler
        fake.handler = { request -> if (request.url.host == "lrclib.net" && "Next" in request.url.toString()) FakeSpotify.html(request, "[]") else words(request) }
        composeRule.runOnIdle {
            playback.onThePhone = Heard.Song(next, null)
            playback.playing.value = null
        }
        waitUntil { model().uiState.lyricsFor == next && !model().findingWords }
        val heard = singing.hears
        plays()
        waitUntil { singing.hears > heard }
        composeRule.runOnIdle { download.result.complete(false) }
        waitUntil { download.finished.isCompleted }
        composeRule.waitForIdle()
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_offer))
    }

    @Test
    fun leavingLyricsWinsOverALateAutomaticSpeechModelFailure() {
        singing.missing = true
        val gate = CompletableDeferred<Boolean>()
        val finished = CompletableDeferred<Unit>()
        singing.autoFetched = { gate.await().also { finished.complete(Unit) } }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { singing.autoFetches == 1 }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { gate.complete(false) }
        waitUntil { finished.isCompleted }
        composeRule.waitForIdle()
        assertNull(model().uiState.singingModel)
    }

    @Test
    fun aNewSongCanOfferTheSpeechModelAfterAnAutomaticDownloadFails() {
        singing.missing = true
        val gate = CompletableDeferred<Boolean>()
        val finished = CompletableDeferred<Unit>()
        singing.autoFetched = { gate.await().also { finished.complete(Unit) } }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { singing.autoFetches == 1 }
        val next = changeSongWhileTheSpeechModelDownloads()
        val heard = singing.hears
        plays()
        waitUntil { singing.hears > heard }
        assertEquals(1, singing.autoFetches)
        composeRule.runOnIdle { gate.complete(false) }
        waitUntil { finished.isCompleted }
        composeRule.waitForIdle()
        assertEquals(next, model().uiState.lyricsFor)
        assertEquals(ModelOffer.MISSING, model().uiState.singingModel)
        assertTrue(shown(R.string.singing_model_download))
    }

    @Test
    fun closingTheModelOfferWhileDownloadingCancelsTheDownload() {
        singing.missing = true
        var cancelled = false
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Boolean>()
        singing.fetched = {
            started.complete(Unit)
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelled = e is ModelDownloadDismissed
                throw e
            }
        }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        waitUntil { started.isCompleted }
        composeRule.onNodeWithContentDescription(app.getString(R.string.singing_model_close)).performClick()
        gate.complete(false)
        composeRule.waitForIdle()
        assertTrue("Expected closing the offer to cancel the in-flight download", cancelled)
        assertFalse(shown(R.string.singing_model_failed))
        assertFalse(shown(R.string.singing_model_offer))
    }

    @Test
    fun anAutomaticSpeechModelDownloadSurvivesASongChangeWithoutHoldingTheMic() {
        val whisperDir = File(app.noBackupFilesDir, "whisper").apply { deleteRecursively() }
        val tapClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val downloadStarted = CountDownLatch(1)
        val releaseDownload = CountDownLatch(1)
        val downloadCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val downloadDone = CountDownLatch(1)
        val modelFake = FakeSpotify().apply {
            handler = { request ->
                downloadStarted.countDown()
                val source = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        try {
                            releaseDownload.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            downloadCancelled.set(true)
                        }
                        downloadDone.countDown()
                        return -1L
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() {
                        if (releaseDownload.count > 0) downloadCancelled.set(true)
                    }
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(source.buffer().asResponseBody("application/octet-stream".toMediaType(), -1L))
                    .build()
            }
        }
        val tap = object : SoundTap {
            override val rateHz = 44_100
            override fun read(into: ByteArray) = 0
            override fun close() {
                tapClosed.set(true)
            }
        }
        app.useNetwork(NETWORK_WIFI)
        assertTrue("Expected test network to be unmetered", app.onUnmeteredNetwork())
        MainActivity.soundTapFactory = { tap }
        // Hearing opens its sound off the main thread, slowly here as on a busy machine, and comes back to it before the
        // download starts: the wait below has to keep the main looper going, never block it.
        val cleanSound = MainActivity.cleanSoundFactory
        MainActivity.cleanSoundFactory = {
            Microphone {
                Thread.sleep(500)
                null
            }
        }
        val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = 4L * 1024 * 1024 * 1024 }
        shadowOf(app.getSystemService(android.app.ActivityManager::class.java)).setMemoryInfo(memory)
        MainActivity.singingFactory = { context, _ -> realSinging(context, modelFake.client()) }
        try {
            openLyrics()
            plays(positionMs = 1_000)
            waitUntil { downloadStarted.count == 0L }
            assertTrue("Expected sound tap to be closed while model downloads", tapClosed.get())
            // Changing songs or pausing following must not cancel the automatic download: it runs to its end,
            // and leaving lyrics keeps a failed download from showing an offer after the words closed.
            composeRule.runOnIdle { model().pauseFollowingNext() }
            composeRule.runOnIdle { model().dismissLyrics() }
            assertNull(model().uiState.singingModel)
            releaseDownload.countDown()
            assertTrue(downloadDone.await(5, TimeUnit.SECONDS))
            waitUntil { whisperDir.listFiles().orEmpty().isEmpty() }
            composeRule.waitForIdle()
            assertNull(model().uiState.singingModel)
            assertFalse("Expected automatic model download to survive song change", downloadCancelled.get())
        } finally {
            MainActivity.cleanSoundFactory = cleanSound
            releaseDownload.countDown()
            downloadDone.await(5, TimeUnit.SECONDS)
            whisperDir.deleteRecursively()
        }
    }

    @Test
    fun afterAnAutomaticSpeechModelDownloadLandsTheNextSongUsesIt() {
        singing.missing = true
        singing.answer = { sung(SHIFT_MS) }
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Boolean>()
        var cancelled = false
        singing.autoFetched = {
            started.complete(Unit)
            try {
                val ok = gate.await()
                if (ok) singing.missing = false
                ok
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { started.isCompleted }
        assertEquals(1, singing.autoFetches)
        // Switching songs and leaving sight while the automatic download runs neither cancels nor duplicates it.
        composeRule.runOnIdle { model().pauseFollowingNext() }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().resumeFollowingNext() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 1_000)
        assertFalse("Expected automatic model download not to be cancelled across song changes", cancelled)
        assertEquals(1, singing.autoFetches)
        assertFalse(shown(R.string.singing_model_offer))
        // Once the automatic download finishes, the currently playing song aligns with the model.
        gate.complete(true)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        assertFalse(shown(R.string.singing_model_offer))
    }

    @Test
    fun anAutomaticDownloadThatLandsAfterEveryTryTakesTheOfferAwayAndHearsTheSong() {
        singing.missing = true
        singing.answer = { sung(SHIFT_MS) }
        val gate = CompletableDeferred<Boolean>()
        // The first fetch finds the network metered, so the model's offered; the next gets through once it isn't.
        singing.autoFetched = { if (singing.autoFetches == 1) false else gate.await().also { if (it) singing.missing = false } }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        // Missed on every try there is while the second fetch runs: each waits on it, none starts another.
        repeat(MainViewModel.SINGING_TRIES - 1) {
            val heard = singing.hears
            plays(positionMs = 100)
            waitUntil { singing.hears > heard }
        }
        assertEquals(2, singing.autoFetches)
        assertTrue(shown(R.string.singing_model_offer))
        assertFalse(model().uiState.lyricsSynced)
        gate.complete(true)
        // Here now, the offer goes and the song's heard again, its tries counted afresh.
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
        assertNull(model().uiState.singingModel)
        assertFalse(shown(R.string.singing_model_offer))
        assertEquals(2, singing.autoFetches)
    }

    @Test
    fun aDownloadByHandTakesOverFromAnAutomaticOne() {
        singing.missing = true
        singing.answer = { sung(SHIFT_MS) }
        var autoCancelled = false
        singing.autoFetched = {
            if (singing.autoFetches == 1) {
                false
            } else {
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    autoCancelled = true
                    throw e
                }
            }
        }
        val gate = CompletableDeferred<Boolean>()
        singing.fetched = { gate.await().also { if (it) singing.missing = false } }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        val heard = singing.hears
        plays(positionMs = 100)
        waitUntil { singing.hears > heard && singing.autoFetches == 2 }
        // Asked for by hand, the automatic fetch stops: one download at a time.
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        waitUntil { autoCancelled }
        assertEquals(1, singing.fetches)
        // Missed again while it comes by hand, no automatic fetch starts beside it.
        val again = singing.hears
        plays(positionMs = 100)
        waitUntil { singing.hears > again }
        assertEquals(2, singing.autoFetches)
        assertEquals(ModelOffer.FETCHING, model().uiState.singingModel)
        gate.complete(true)
        waitUntil { model().uiState.lyricsSynced }
        assertNull(model().uiState.singingModel)
        assertEquals(1, singing.fetches)
        assertEquals(2, singing.autoFetches)
    }

    @Test
    fun losingSoundAfterFetchingTheSpeechModelDoesNotLoopRetrying() {
        var opens = 0
        var fetches = 0
        var model: File? = null
        val sound = Microphone {
            opens++
            if (opens == 1) object : Recording {
                override fun read(buffer: ShortArray, offset: Int, count: Int) = 0
                override fun close() = Unit
            } else {
                null
            }
        }
        val listener = SingingListener(
            sound = sound,
            model = { model },
            hearing = { null },
            recordDispatcher = Dispatchers.Unconfined,
            computeDispatcher = Dispatchers.Unconfined,
            clock = SystemClock::elapsedRealtime,
            fetchIfAllowed = {
                fetches++
                // Cap retries so a stale missesModel bug fails fast instead of looping forever.
                if (fetches > 3) null else File("model").also { model = it }
            }
        )
        MainActivity.singingFactory = { _, _ -> listener }
        openLyrics()
        plays(positionMs = 1_000)
        composeRule.waitForIdle()
        assertEquals("Expected the model to be fetched only once, not retried in a loop", 1, fetches)
        assertEquals(2, opens)
        assertFalse(listener.missesModel)
        assertTrue(listener.heardNoSound)
    }

    @Test
    fun aCancelledAutomaticDownloadFinishingLateDoesNotClearTheNextDownloadsOfferState() {
        singing.missing = true
        val finishOldCleanup = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Boolean>()
        val secondFinished = CompletableDeferred<Unit>()
        singing.autoFetched = {
            if (singing.autoFetches == 1) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { finishOldCleanup.await() }
                }
            } else {
                secondStarted.complete(Unit)
                secondGate.await().also { secondFinished.complete(Unit) }
            }
        }
        singing.fetched = { false }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { singing.autoFetches == 1 }
        // Take over by hand so the first automatic download is cancelled while still cleaning up,
        // and let the manual attempt fail so a new automatic download can start.
        composeRule.runOnIdle { model().fetchSingingModel() }
        waitUntil { singing.fetches == 1 && shown(R.string.singing_model_failed) }
        plays(positionMs = 100)
        waitUntil { secondStarted.isCompleted }
        assertEquals(2, singing.autoFetches)
        // Old cancelled download finishes unwinding after the second download owns autoModelFetch.
        composeRule.runOnIdle { finishOldCleanup.complete(Unit) }
        composeRule.waitForIdle()
        // Leaving lyrics clears the second download's offer; failing later must not re-show it.
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { secondGate.complete(false) }
        waitUntil { secondFinished.isCompleted }
        composeRule.waitForIdle()
        assertNull(model().uiState.singingModel)
    }

    @Test
    fun aDownloadByHandThatFailedIsOfferedAgainOnTheNextMiss() {
        singing.missing = true
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { shown(R.string.singing_model_offer) }
        composeRule.onNodeWithText(app.getString(R.string.singing_model_download)).performClick()
        waitUntil { model().uiState.singingModel == ModelOffer.FAILED }
        // Done failing, the try by hand doesn't stand in the way: missed again, the model's offered again.
        val fetched = singing.autoFetches
        plays(positionMs = 100)
        waitUntil { singing.autoFetches > fetched && model().uiState.singingModel == ModelOffer.MISSING }
        assertEquals(1, singing.fetches)
    }

    @Test
    fun aVoiceCheckThatCantGetTheModelDoesntOfferItAgain() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        singing.missing = true
        openLyrics()
        plays(positionMs = 1_000)
        // Metered: the words' hearing offers the model.
        waitUntil { shown(R.string.singing_model_offer) }
        // On to a song no words are found for, where a try by hand fails.
        val next = MusicMetadata("Next", "Other band")
        val words = fake.handler
        fake.handler = { request -> if (request.url.host == "lrclib.net" && "Next" in request.url.toString()) FakeSpotify.html(request, "[]") else words(request) }
        composeRule.runOnIdle {
            playback.onThePhone = Heard.Song(next, null)
            playback.playing.value = null
        }
        waitUntil { model().uiState.lyricsFor == next && !model().findingWords }
        composeRule.runOnIdle { model().fetchSingingModel() }
        waitUntil { model().uiState.singingModel == ModelOffer.FAILED }
        // Its check for a voice can't get the model either, and asked for no offer: the failure still shows.
        val fetched = singing.autoFetches
        plays(positionMs = 1_000)
        waitUntil { singing.autoFetches > fetched }
        composeRule.waitForIdle()
        assertEquals(ModelOffer.FAILED, model().uiState.singingModel)
    }

    @Test
    fun staleDownloadTempsAreSweptAtAppStartWithoutOpeningLyrics() {
        val unidicDir = File(app.noBackupFilesDir, "unidic").apply { deleteRecursively(); mkdirs() }
        val whisperDir = File(app.noBackupFilesDir, "whisper").apply { deleteRecursively(); mkdirs() }
        val publishedUniDic = File(unidicDir, "files").apply { mkdirs() }
        val publishedUniDicFile = File(publishedUniDic, "ok.bin").apply { writeText("keep") }
        val staleUniDicLegacy = File(unidicDir, "unidic.jar.part").apply { writeText("stale") }
        val staleUniDicJar = File(unidicDir, "unidic.crashed.jar").apply { writeText("stale") }
        val staleUniDicUnpack = File(unidicDir, "files.crashed").apply { mkdirs(); File(this, "x").writeText("stale") }
        val publishedWhisper = File(whisperDir, "ggml-tiny-q5_1.bin").apply { writeText("keep") }
        val staleWhisperLegacy = File(whisperDir, "ggml-tiny-q5_1.bin.part").apply { writeText("stale") }
        val staleWhisperPart = File(whisperDir, "part-ggml-tiny-q5_1.bin.1.part").apply { writeText("stale") }
        try {
            controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            composeRule.waitForIdle()
            assertFalse("Expected stale unidic.jar.part to be swept at app start", staleUniDicLegacy.exists())
            assertFalse("Expected stale unidic jar to be swept at app start", staleUniDicJar.exists())
            assertFalse("Expected stale unidic unpack dir to be swept at app start", staleUniDicUnpack.exists())
            assertFalse("Expected stale whisper legacy .part to be swept at app start", staleWhisperLegacy.exists())
            assertFalse("Expected stale whisper .part to be swept at app start", staleWhisperPart.exists())
            assertTrue(publishedUniDicFile.isFile)
            assertTrue(publishedWhisper.isFile)
        } finally {
            unidicDir.deleteRecursively()
            whisperDir.deleteRecursively()
        }
    }

    @Test
    fun nothingHeardWithTheModelThereOffersNoModel() {
        singing.answer = { null }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertFalse(shown(R.string.singing_model_offer))
    }

    @Test
    fun wordsHeardOffAreReportedWhenProblemsAreAllowedWithoutAsking() {
        TimingLog.clear()
        prefs().edit().putBoolean("auto_reports", true).commit()
        // A second off is already off.
        singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        assertFalse(offerShown())
        // Moved by what was sung, not put in time by hand, so nothing is owed to be sent later.
        assertEquals(0, owed())
        // Words heard off are a problem with their timing, so it says how it went, though nothing was put in time by hand.
        val song = sent.getJSONObject("song")
        assertTrue(song.has("earlyMs"))
        assertFalse(song.has("timing"))
        assertTrue(song.getString("log"), song.getString("log").contains("lines in time"))
        // Moved by the singing, not by hand, so leaving them sends nothing more.
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    /** How many timing reports are owed, kept to be sent once the words are left, or at the next start. */
    private fun owed() = org.json.JSONArray(prefs().getString("auto_reports_owed", "[]")).length()

    private fun offerShown() = listOf(R.string.auto_report_offer, R.string.auto_report_offer_words_off).any { composeRule.onAllNodes(hasText(app.getString(it))).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun wordsHeardOffOfferToReportWhenTheUserHasntSaidAndYesSendsThisOne() {
        singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.reportOffer }
        composeRule.waitForIdle()
        assertTrue(offerShown())
        // Nothing goes before the user says so.
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        composeRule.mainClock.advanceTimeBy(OFFER_ARMED_MS)
        composeRule.onNodeWithText(app.getString(R.string.auto_report_yes)).performClick()
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        assertEquals("sung_off", org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)]).getString("problem"))
        assertFalse(offerShown())
        assertEquals(true, prefs().getBoolean("auto_reports", false))
        // Once a song: heard again, it doesn't go again.
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun wordsHeardOffAndTheOfferClosedSendNothingNorAskAgainThisSession() {
        singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.reportOffer }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(OFFER_ARMED_MS)
        composeRule.onNodeWithContentDescription(app.getString(R.string.auto_report_not_now)).performClick()
        composeRule.waitForIdle()
        assertFalse(offerShown())
        // Not now isn't a no: nothing is saved as the answer, and nothing is sent.
        assertFalse(prefs().contains("auto_reports"))
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        // Heard off again, not asked again until the app starts anew.
        plays(positionMs = 20_000)
        composeRule.waitForIdle()
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun theOfferForWordsHeardOffOverTheBiggestFontInGermanFitsAboveTheBar() {
        org.robolectric.RuntimeEnvironment.setQualifiers("+de")
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        try {
            singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
            openLyrics()
            plays(positionMs = 1_000)
            waitUntil { model().uiState.reportOffer }
            composeRule.mainClock.advanceTimeBy(OFFER_ARMED_MS)
            composeRule.waitForIdle()
            val words = app.getString(R.string.auto_report_offer_words_off)
            assertTrue(words, words.startsWith("Der Text"))
            val box = composeRule.onNodeWithText(words)
            box.assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.auto_report_yes)).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(app.getString(R.string.auto_report_not_now)).assertIsDisplayed()
            val bounds = box.getUnclippedBoundsInRoot()
            val root = composeRule.onRoot().getUnclippedBoundsInRoot()
            assertTrue("$bounds is wider than the screen $root", bounds.left >= 0.dp && bounds.right <= root.right)
            assertTrue("$bounds takes too much of $root", bounds.bottom - bounds.top <= (root.bottom - root.top) / 4)
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun theOfferForWordsHeardOffStaysOnScreenWhileTheBarIsAway() {
        singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.reportOffer }
        // The words glide, and the bar leaves them to it; the offer isn't something to find by touching the screen.
        composeRule.mainClock.advanceTimeBy(6_000)
        composeRule.waitForIdle()
        assertFalse(composeRule.onAllNodes(hasContentDescription(app.getString(R.string.lyrics_learn))).fetchSemanticsNodes().isNotEmpty())
        assertTrue(offerShown())
    }

    @Test
    fun wordsPutInTimeByHandWhileTheOfferForWordsHeardOffIsUpJoinIt() {
        singing.answer = { sung(-MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.reportOffer }
        composeRule.onNodeWithContentDescription(app.getString(R.string.lyrics_sync)).performClick()
        composeRule.onNodeWithText(lines[2]).performClick()
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF, SongProblem.TIMED_BY_HAND) }
        // No longer only words heard off: the offer says what it says for any problem.
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodes(hasText(app.getString(R.string.auto_report_offer))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun pickedUpPartwayOneWhileHeardFarOffAloneLeavesTheLinesWhereTheyreTimed() {
        // As Never Gonna Give You Up went, picked up partway on Spotify: one while matched a verse seven
        // seconds from where it's sung, though the next is heard where the app's clock says, a second late.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, times.map { if (whiles == 0) 7_000L else 1_000L }).also { whiles++ } }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        // Nothing else says the words are that far off, so the lines lit stay where they're timed.
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertFalse(model().uiState.lyricsSynced)
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 31_000L }
        // Heard about a second late, it's the clock: put right this time only, and nothing's kept.
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun pickedUpPartwayOneWhileHeardFarOffAfterLinesHeardNearDoesntMoveThem() {
        // As the replay of Never Gonna Give You Up went: the first lines heard a second late, then a while
        // the speech model heard as one line over and over put the lines seconds later.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, times.map { if (whiles == 1) 7_000L else 1_000L }).also { whiles++ } }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[0].timeMs == 3_000L }
        val heardNear = model().uiState.lyricLines.map { it.timeMs }
        passes(30_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        // One while alone says that far off: the lines stay where the first while put them.
        assertEquals(heardNear, model().uiState.lyricLines.map { it.timeMs })
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun pickedUpPartwayOneWhileHeardFurtherOffThanNearLinesAreLookedAtMovesThemThisTimeOnly() {
        // As Bizarre Love Triangle went, YouTube Music's words timed for another take: one while heard 22.8 s
        // off. That far off, the lines heard are found only where by far the most words agree across the
        // whole song, so they move at once, but for this time only: a chorus may be timed otherwise there.
        prefs().edit().putBoolean("auto_reports", true).commit()
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 12_000L }) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[1].timeMs == 17_000L }
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        // The next while hears the words as far off, where they're shown now: they're kept so, a problem found.
        passes(40_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(times.map { it * 1_000L + 12_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("lyrics_sync"))
        waitUntil { fake.requestedUrls.count { it == ReportSender.URL } == 1 }
        composeRule.runOnIdle { model().dismissLyrics() }
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    /**
     * Lines sung [keptMs] after they're timed, and kept so, picked up 3 s in, the first while hearing the
     * chorus, lines 3 to 5, 25 s before it's sung, where lines 1 and 2 are: then where it's sung, or [laterMs] after they're timed.
     */
    private fun chorusHeardFarFromWhereItsSung(keptMs: Long = 0, laterMs: Long = keptMs): List<Int> {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, if (whiles == 0) listOf(100_000L, 100_000L, 100_000L, keptMs - 25_000L, keptMs - 25_000L, keptMs - 25_000L) else times.map { laterMs }).also { whiles++ } }
        if (keptMs == 0L) openLyrics() else keptOff(times, keptMs)
        plays(positionMs = 3_000)
        // Kept later, the first line shown is later too, and it's heard from just before it.
        if (keptMs > 0) passes(2_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 5_000L + keptMs }
        return times
    }

    @Test
    fun pickedUpPartwayOneChorusHeardFarFromWhereItsSungIsntKept() {
        // Found where by far the most words agree, but the chorus is sung again where the words time it.
        chorusHeardFarFromWhereItsSung()
        composeRule.waitForIdle()
        // A later while still has a chance to put the words back.
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun closingAfterOneWrongChorusDoesNotKeepItsMove() {
        val times = chorusHeardFarFromWhereItsSung()
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun oneWrongChorusNineSecondsEarlyDoesNotMoveOrKeepTheSheet() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = {
            Sung(startedAt, lines.drop(3).flatMapIndexed { line, text ->
                text.split(' ').mapIndexed { word, piece -> HeardWord(piece, 1_000L + line * 3_000L + SungAlignment.HEARD_LATE_MS + word * 300L) }
            })
        }
        openLyrics()
        plays(positionMs = 20_000)
        passes(10_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun oneWrongChorusNineSecondsLateDoesNotMoveOrKeepTheSheet() {
        val times = listOf(2, 5, 8, 11, 14, 17)
        lyricsTimedFor(null, times)
        singing.answer = {
            Sung(startedAt, lines.take(3).flatMapIndexed { line, text ->
                text.split(' ').mapIndexed { word, piece -> HeardWord(piece, 1_000L + line * 3_000L + SungAlignment.HEARD_LATE_MS + word * 300L) }
            })
        }
        openLyrics()
        plays(positionMs = 10_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun twoDistinctPhrasesOfARepeatedChorusDoNotMoveTheSheet() {
        lines = listOf(
            "scarlet rivers carry lanterns under starlight", "silver mountains gather thunder beyond morning",
            "quiet meadows shelter sparrows beside water", "distant clocks turn endlessly around noon",
            "broken windows shine across empty streets", "golden leaves drift silently over hills"
        )
        val times = listOf(2, 5, 8, 11, 14, 17)
        lyricsTimedFor(null, times)
        singing.answer = {
            Sung(startedAt, lines.take(2).flatMapIndexed { line, text ->
                listOf(HeardWord("noise", 1_000L + line * 3_000L + SungAlignment.HEARD_LATE_MS)) +
                    text.split(' ').drop(1).mapIndexed { word, piece ->
                        HeardWord(piece, 1_300L + line * 3_000L + SungAlignment.HEARD_LATE_MS + word * 300L)
                    }
            })
        }
        openLyrics()
        plays(positionMs = 10_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(prefs().contains("lyrics_sync"))
    }

    /** Twelve lines five seconds apart from 4 s, no word in two of them, as for [twoWeakWhiles]. */
    private val takeLines = listOf(
        "amber lanterns drift slowly home", "brave sailors whistle under clouds", "crimson rivers carry fallen leaves",
        "dusty roads remember quiet footsteps", "eager sparrows gather near windows", "frozen meadows sparkle beneath moonlight",
        "gentle thunder rolls across valleys", "hollow bells echo through canyons", "ivory towers lean toward oceans",
        "jagged cliffs guard sleeping harbors", "kindred spirits wander lonely streets", "lucky stars shine above deserts",
    )
    private val takeTimes = takeLines.indices.map { 4 + it * 5 }

    /**
     * The [words] of the [index]th of [takeLines], heard [shiftMs] later than they're timed, each about where it is in its
     * line by its letters, as a line timed as a whole is guessed to be sung: told from where the song is [now].
     */
    private fun takeWords(index: Int, words: IntRange, shiftMs: Long, now: Long): List<HeardWord> {
        val text = takeLines[index].split(' ')
        val letters = text.sumOf { it.length }
        val position = startedFromMs + now - startedAt
        return words.map { at ->
            HeardWord(text[at], takeTimes[index] * 1_000L + shiftMs + SungAlignment.HEARD_LATE_MS + 4_000L * text.take(at).sumOf { it.length } / letters - position)
        }
    }

    /**
     * Words timed for another take, 23.6 s later than they're timed, picked up 3 s in: the first while makes out only the
     * first words of two lines, the next only words inside two more, heard 1.2 s later than their letters guess.
     * Neither tells how far off alone. Then nothing more.
     */
    private fun twoWeakWhiles() {
        lines = takeLines
        lyricsTimedFor(null, takeTimes)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            when (singing.hears) {
                1 -> Sung(now, listOf(2, 3).flatMap { takeWords(it, 0..2, 23_600, now) })
                2 -> Sung(now, listOf(6, 7).flatMap { takeWords(it, 1..3, 24_800, now) })
                else -> awaitCancellation()
            }
        }
    }

    @Test
    fun twoWhilesThatEachHeardTooLittleKeepTheWordsWhereTheLinesHeardStart() {
        // As a city pop song went on YouTube Music, its words timed for another take (issue 1184).
        twoWeakWhiles()
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        // The first while heard nothing to place, so the next is heard straight on, once the first is over.
        assertFalse(model().uiState.lyricsSynced)
        passes(20_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        // Where the two lines heard from their starts say, not where the words guessed inside the others do.
        assertEquals(takeTimes.map { it * 1_000L + 23_600L }, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("lyrics_sync"))
        // Opened again, they start where they're sung.
        plays(positionMs = 30_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size && model().uiState.lyricsSynced }
        assertEquals(takeTimes.map { it * 1_000L + 23_600L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun twoWhilesAcrossAnInterveningNoisyWhileStillCorroborateAndKeepTheWords() {
        // As on Plastic Love, an unaligned noisy stretch between two agreeing whiles must not prevent corroboration.
        lines = takeLines
        lyricsTimedFor(null, takeTimes)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            when (singing.hears) {
                1 -> Sung(now, listOf(2, 3).flatMap { takeWords(it, 0..2, 23_600, now) })
                2 -> Sung(now, listOf(HeardWord("unrelated", 1_000), HeardWord("noise", 2_000)))
                3 -> Sung(now, listOf(6, 7).flatMap { takeWords(it, 1..3, 24_800, now) })
                else -> awaitCancellation()
            }
        }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        assertFalse(model().uiState.lyricsSynced)
        passes(20_000)
        waitUntil { singing.hears == 2 }
        assertFalse(model().uiState.lyricsSynced)
        passes(20_000)
        waitUntil { singing.hears == 3 && model().uiState.lyricsSynced }
        assertEquals(takeTimes.map { it * 1_000L + 23_600L }, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("lyrics_sync"))
    }

    @Test
    fun aWhileEvictedPastTheCorroborationWindowDoesNotCorroborate() {
        // While 1 hears weak words 23.6 s off; While 2 aligns at 0 ms (resetting singingTries without keeping syncPoints)
        // and While 3 is noisy, evicting While 1 from the 2-while window before While 4 arrives at the same far shift.
        lines = takeLines
        lyricsTimedFor(null, takeTimes)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            when (singing.hears) {
                1 -> Sung(now, listOf(2, 3).flatMap { takeWords(it, 0..2, 23_600, now) })
                2 -> Sung(now, listOf(4, 5, 6).flatMap { takeWords(it, 0..2, 0, now) })
                3 -> Sung(now, listOf(HeardWord("unrelated", 1_000), HeardWord("noise", 2_000)))
                4 -> Sung(now, listOf(8, 9).flatMap { takeWords(it, 1..3, 24_800, now) })
                else -> awaitCancellation()
            }
        }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        passes(20_000)
        waitUntil { singing.hears == 3 }
        passes(20_000)
        waitUntil { singing.hears == 4 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun twoWhilesThatEachHeardTooLittleDontMoveWordsPutInTimeByHand() {
        twoWeakWhiles()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        val byHand = prefs().getString("lyrics_sync", null)
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertEquals(takeTimes.map { it * 1_000L + 500L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(byHand, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun twoWhilesThatEachHeardTooLittleDontMoveWordsKeptFromBefore() {
        // A play before kept them 1.5 s later than timed. Two whiles that each heard little don't undo that.
        twoWeakWhiles()
        LyricsSyncStore(prefs()).save(MusicMetadata("Demo", "Band"), takeLines.zip(takeTimes) { line, at -> LyricLine(at * 1_000L, line) }, listOf(SyncPoint(takeTimes.first() * 1_000L, takeTimes.first() * 1_000L + 1_500L)))
        openLyrics()
        waitUntil { model().uiState.lyricsSynced }
        val kept = prefs().getString("lyrics_sync", null)
        plays(positionMs = 3_000)
        passes(3_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertEquals(takeTimes.map { it * 1_000L + 1_500L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(kept, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun twoWhilesThatEachHeardTooLittleAgreeOnNothingOnceTheSongMovesWhileItsWorkedOut() {
        // The second while is worked out off the main thread, held there till the song's moved on.
        val holding = AtomicBoolean(false)
        val held = CopyOnWriteArrayList<Runnable>()
        MainActivity.systemDispatcher = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext) = holding.get()
            override fun dispatch(context: CoroutineContext, block: Runnable) = if (holding.get()) held.add(block).let {} else block.run()
        }
        twoWeakWhiles()
        val answer = singing.answer
        singing.answer = { answer().also { if (singing.hears == 2) holding.set(true) } }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { held.isNotEmpty() }
        holding.set(false)
        plays(positionMs = 90_000)
        held.forEach { it.run() }
        passes(1_000)
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertEquals(takeTimes.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun twoWhilesAgreeingExactlyTwoSecondsOffStillKeepTheWordsInTime() {
        lines = takeLines
        lyricsTimedFor(null, takeTimes)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            when (singing.hears) {
                1 -> Sung(now, listOf(2, 3).flatMap { takeWords(it, 1..3, MainViewModel.WORDS_OFF_MS, now) })
                2 -> Sung(now, listOf(6, 7).flatMap { takeWords(it, 1..3, MainViewModel.WORDS_OFF_MS, now) })
                else -> awaitCancellation()
            }
        }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        assertFalse(model().uiState.lyricsSynced)
        passes(20_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(takeTimes.map { it * 1_000L + MainViewModel.WORDS_OFF_MS }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun twoWhilesAgreeingLessThanTwoSecondsOffAreNotKept() {
        // Under WORDS_OFF_MS: two weak whiles agreeing 1.5 s off do not trigger corroborated sync.
        lines = takeLines
        lyricsTimedFor(null, takeTimes)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            when (singing.hears) {
                1 -> Sung(now, listOf(2, 3).flatMap { takeWords(it, 1..3, MainViewModel.WORDS_OFF_MS - 500L, now) })
                2 -> Sung(now, listOf(6, 7).flatMap { takeWords(it, 1..3, MainViewModel.WORDS_OFF_MS - 500L, now) })
                else -> awaitCancellation()
            }
        }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun twoWhilesAgreeingAfterAManualNudgeWhileWorkedOutAreNotKept() {
        // If the user nudges sync while the off-thread corroboration is in flight, mayKeepPending() rejects it on return.
        val holding = AtomicBoolean(false)
        val held = CopyOnWriteArrayList<Runnable>()
        MainActivity.systemDispatcher = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext) = holding.get()
            override fun dispatch(context: CoroutineContext, block: Runnable) = if (holding.get()) held.add(block).let {} else block.run()
        }
        twoWeakWhiles()
        val answer = singing.answer
        singing.answer = { answer().also { if (singing.hears == 2) holding.set(true) } }
        openLyrics()
        plays(positionMs = 3_000)
        passes(1_000)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { held.isNotEmpty() }
        holding.set(false)
        composeRule.runOnIdle { model().nudgeSync(500) }
        held.forEach { it.run() }
        passes(1_000)
        assertEquals(takeTimes.map { it * 1_000L + 500L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun pickedUpLateOneWhileHeardFarEarlierIsReportedWithoutKeepingIt() {
        val times = listOf(60, 63, 66, 90, 93, 96)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        openLyrics()
        plays(positionMs = 61_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 62_600L }
        assertFalse(model().uiState.reportOffer)
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertEquals(setOf(SongProblem.SUNG_OFF), model().uiState.reportOfferFor)
        assertTrue(offerShown())
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
    }

    @Test
    fun changingTheSheetWithoutListeningDiscardsItsOldPendingHearing() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        openLyrics()
        plays(playing = false)
        val song = checkNotNull(model().uiState.lyricsFor)
        val sheet = model().uiState.lyricLines
        val oldSheet = sheet.dropLast(1)
        val store = LyricsSyncStore(prefs())
        store.rememberPending(song, oldSheet, PendingShift(22_000, 40_000, 60_000))
        assertTrue(store.pending(song, oldSheet) != null)
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == sheet.size }
        assertNull(store.pending(song, oldSheet))
    }

    @Test
    fun aFarHearingIsConfirmedByAnotherPartAfterReopening() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        openLyrics()
        plays(positionMs = 61_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 62_600L }
        assertTrue("The song must identify its recording: ${model().uiState.lyricsFor}", RecordingKey.identifiesRecording(checkNotNull(model().uiState.lyricsFor)))
        assertTrue("The first hearing must be retained", prefs().contains("lyrics_sync_pending"))
        plays(positionMs = 61_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(prefs().contains("lyrics_sync"))
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        assertEquals(90_000L, model().uiState.lyricLines[3].timeMs)
        val original = model().uiState.lyricLines
        val song = checkNotNull(model().uiState.lyricsFor)
        assertEquals(-27_400L, LyricsSyncStore(prefs()).pending(song, original)?.offsetMs)
        val pending = checkNotNull(LyricsSyncStore(prefs()).pending(song, original))
        assertTrue("A hearing starts at or after the player position", pending.fromMs >= 61_000L)
        assertEquals(SingingListener.SECONDS * 1_000L, pending.toMs - pending.fromMs)
        plays(positionMs = 101_000)
        passes(1_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertTrue(model().uiState.lyricsSynced)
        assertTrue(prefs().contains("lyrics_sync"))
        assertEquals(102_600L, model().uiState.lyricLines[9].timeMs)
        assertNull(LyricsSyncStore(prefs()).pending(song, original))
    }

    @Test
    fun hearingTheSameFarWindowAfterReopeningDoesNotConfirmIt() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        val times = listOf(60, 63, 66, 90, 93, 96)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        openLyrics()
        plays(positionMs = 61_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 62_600L }
        plays(positionMs = 61_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 61_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun overlappingHearingsAtDoubleSpeedDoNotConfirm() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        LyricsSyncStore(prefs()).rememberPending(song, model().uiState.lyricLines, PendingShift(-27_400, 61_000, 101_000))
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = {
            val words = (9..11).flatMap { index ->
                lines[index].split(' ').mapIndexed { word, text ->
                    val at = (times[index] * 1_000L - 27_400 - 91_000) / 2 + SungAlignment.HEARD_LATE_MS / 2 + word * 150L
                    HeardWord(text, at)
                }
            }
            Sung(startedAt, words)
        }
        plays(positionMs = 91_000, speed = 2f)
        passes(1_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun consecutiveHearingsAtDoubleSpeedDoNotOverlap() {
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here")
        lyricsTimedFor(null, listOf(4, 7, 10, 32, 35, 38, 52, 55, 58))
        singing.answer = { Sung(SystemClock.elapsedRealtime(), emptyList()) }
        openLyrics()
        plays(positionMs = 3_000, speed = 2f)
        waitUntil { singing.hears == 1 }
        passes(11_000)
        assertEquals(1, singing.hears)
        passes(10_000)
        waitUntil { singing.hears >= 2 }
    }

    @Test
    fun farHearingsThatDifferByMoreThanTheirUncertaintyDoNotConfirm() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        openLyrics()
        plays(positionMs = 61_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 62_600L }
        plays(positionMs = 61_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { sungAt(times, times.map { -24_000L }) }
        plays(positionMs = 101_000)
        passes(1_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun farHearingsAtTheUncertaintyBoundaryDoNotConfirm() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        LyricsSyncStore(prefs()).rememberPending(song, model().uiState.lyricLines, PendingShift(-30_825, 61_000, 81_000))
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        plays(positionMs = 101_000)
        passes(3_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun aHearingWithNoSongTimeCannotConfirmAStoredShift() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = listOf("filler first", "filler second", "filler third", "bright lanterns follow rivers over quiet golden mountains", "filler fifth", "filler sixth")
        val times = listOf(101, 104, 107, 130, 133, 136)
        lyricsTimedFor(null, times)
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        val words = lines[3].split(' ').mapIndexed { index, text -> HeardWord(text, index * 300L) }
        val hearing = Sung(0L, words)
        val off = checkNotNull(SungAlignment.shiftMs(hearing, { 101_000L }, model().uiState.lyricLines))
        LyricsSyncStore(prefs()).rememberPending(song, model().uiState.lyricLines, PendingShift(off, 61_000, 81_000))
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { if (singing.hears > 1) awaitCancellation() else Sung(startedAt, words) }
        plays(positionMs = 101_000, speed = 0f)
        passes(1_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun oldPendingEvidenceCannotOverrideWordsTimedByHand() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        val original = model().uiState.lyricLines
        composeRule.runOnIdle { model().nudgeSync(1_000) }
        LyricsSyncStore(prefs()).rememberPending(song, original, PendingShift(-27_400, 61_000, 81_000))
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        plays(positionMs = 101_000)
        passes(3_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertTrue(model().uiState.lyricsSynced)
        assertTrue(LyricsSyncStore(prefs()).byHand(song, original))
        plays(positionMs = 101_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        assertEquals(131_000L, model().uiState.lyricLines[9].timeMs)
    }

    @Test
    fun aLaterNearHearingDiscardsUnconfirmedFarEvidence() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        lines = lines + listOf("A different verse begins", "Its words are elsewhere", "Another line is here", "Over hills we wander", "All the stars are shining", "Home is where we go")
        val times = listOf(60, 63, 66, 90, 93, 96, 103, 106, 109, 130, 133, 136)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        openLyrics()
        plays(positionMs = 61_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 62_600L }
        plays(positionMs = 61_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { sungAt(times, times.map { 0L }) }
        plays(positionMs = 130_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        plays(positionMs = 130_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        singing.answer = { sungAt(times, times.map { -27_400L }) }
        plays(positionMs = 101_000)
        passes(1_000)
        waitUntil { singing.hears >= 3 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun recordedJapaneseHearingLeavesTheCurrentPlayUnchangedAndDoesNotSave() {
        // Plastic Love, heard from 53.505 s: the phone model's saved 54 s window and the sheet
        // selected with the recording's length. Unrelated lines keep their times but use filler words.
        val times = listOf(30490, 39910, 47620, 57100, 67930, 77360, 85200, 94520, 105320, 114750, 123720, 133360, 139560, 159210, 168690, 177550, 187480, 194590, 204250, 212140, 221540, 232040, 241540, 250980, 260140, 269710, 278970)
        val nearby = mapOf(1 to "恋のプログラムを 狂わせないでね", 2 to "出逢いと別れ 上手に打ち込んで", 3 to "時間がくれば終わる don't hurry", 4 to "愛に傷ついた あの日からずっと")
        lines = times.indices.map { nearby[it] ?: "filler$it" }
        val synced = lines.zip(times) { line, at -> "[%02d:%02d.%02d] %s".format(at / 60_000, at / 1000 % 60, at % 1000 / 10, line) }.joinToString("\n")
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":309,"syncedLyrics":"$synced"}]""" else """{"title":"Demo","author_name":"Band"}""")
        }
        singing.answer = {
            val heard = listOf(1120L to "僕は背ないでね", 4360L to "目会いとは", 6240L to "ファレッツ", 8000L to "衝突にく", 10780L to "自動で", 13660L to "時間が来るレッファ", 16500L to "オーブーの光り")
            Sung(startedAt, heard.map { (at, text) -> HeardWord(text, at + 495) })
        }
        openLyrics()
        plays(positionMs = 53_505)
        passes(2_500)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(47_620L, model().uiState.lyricLines[2].timeMs)
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun twoRecordedJapaneseHearingsConfirmTheSameShiftAfterReopening() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        val times = listOf(30490, 39910, 47620, 57100, 67930, 77360, 85200, 94520, 105320, 114750, 123720, 133360, 139560, 159210, 168690, 177550, 187480, 194590, 204250, 212140, 221540, 232040, 241540, 250980, 260140, 269710, 278970)
        val nearby = mapOf(
            1 to "恋のプログラムを 狂わせないでね", 2 to "出逢いと別れ 上手に打ち込んで", 3 to "時間がくれば終わる don't hurry", 4 to "愛に傷ついた あの日からずっと",
            14 to "彼に似てるわなぜか 思い出と重なり合う", 15 to "グラスを落として急に 涙ぐんでもわけは", 16 to "尋ねないでね", 17 to "夜更けの高速で 眠りにつくころ"
        )
        lines = times.indices.map { nearby[it] ?: "filler$it" }
        val synced = lines.zip(times) { line, at -> "[%02d:%02d.%02d] %s".format(at / 60_000, at / 1000 % 60, at % 1000 / 10, line) }.joinToString("\n")
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band","duration":309,"syncedLyrics":"$synced"}]""" else """{"title":"Demo","author_name":"Band"}""")
        }
        singing.answer = {
            val heard = if (singing.hears == 1) {
                listOf(1120L to "僕は背ないでね", 4360L to "目会いとは", 6240L to "ファレッツ", 8000L to "衝突にく", 10780L to "自動で", 13660L to "時間が来るレッファ", 16500L to "オーブーの光り")
            } else {
                listOf(1540L to "ドラスを教えて", 5220L to "切るに", 6680L to "何だっても", 9780L to "貯けは", 12040L to "数えないでね")
            }
            val heardAt = if (singing.hears == 1) startedAt else startedAt + 7_000
            Sung(heardAt, heard.map { (at, text) -> HeardWord(text, at + if (singing.hears == 1) 495 else 0) })
        }
        openLyrics()
        plays(positionMs = 53_505)
        passes(2_500)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertFalse(prefs().contains("lyrics_sync"))
        assertEquals(9_647L, LyricsSyncStore(prefs()).pending(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines)?.offsetMs)
        plays(positionMs = 53_505, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 180_000)
        passes(1_000)
        assertEquals(1, singing.hears)
        passes(7_000)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertTrue(model().uiState.lyricsSynced)
    }

    @Test
    fun recordedFarHearingWaitsForConfirmationAfterClosing() {
        // The saved 39 s hearing of Bizarre Love Triangle, with unrelated lines replaced by filler.
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        val times = listOf(0, 10, 13, 17, 19, 21, 26, 29, 33, 35, 37, 42, 58, 61, 66, 69, 74, 91, 94, 98, 100, 102, 106, 110, 114, 116, 118, 123, 139, 142, 147, 151, 155, 159, 163, 167)
        val nearby = mapOf(1 to "Every time I think of you", 2 to "I feel shot right through with a bolt of blue", 3 to "It's no problem of mine", 4 to "But it's a problem I find", 5 to "Living a life that I can't leave behind", 6 to "But there's no sense in telling me", 7 to "The wisdom of the fool won't set you free", 8 to "But that's the way that it goes")
        lines = times.indices.map { nearby[it] ?: "filler$it" }
        lyricsTimedFor(null, times)
        singing.answer = {
            if (singing.hears > 1) awaitCancellation()
            val heard = listOf(1580L to "It's", 2220L to "no", 2660L to "problem,", 3300L to "it's", 3760L to "no", 3760L to "problem,", 3780L to "it's", 4160L to "a", 4540L to "problem,", 5080L to "it's", 5780L to "fine", 6360L to "Live", 6600L to "in", 6820L to "a", 7240L to "life", 7600L to "that", 7900L to "I", 8280L to "can't", 8720L to "leave", 9020L to "you", 10220L to "head", 10780L to "There's", 11080L to "no", 11660L to "steps", 12240L to "in", 12980L to "standing", 14060L to "There's", 14600L to "no")
            Sung(startedAt, heard.map { (at, text) -> HeardWord(text, at + 485) })
        }
        openLyrics()
        plays(positionMs = 38_515)
        passes(20_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertTrue("Expected the far hearing to move the line, got ${model().uiState.lyricLines[3].timeMs} ms", model().uiState.lyricLines[3].timeMs > 30_000L)
        assertTrue("The recorded far hearing must be retained", prefs().contains("lyrics_sync_pending"))
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(prefs().contains("lyrics_sync"))
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        assertEquals(17_000L, model().uiState.lyricLines[3].timeMs)
        assertTrue(LyricsSyncStore(prefs()).pending(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines) != null)
    }

    @Test
    fun aLoneFarWhileIsReportedOnLeavingOnlyOnceItsWholeAnswerIsIn() {
        val times = listOf(2, 4, 6, 30, 32, 34)
        lyricsTimedFor(null, times)
        val whole = CompletableDeferred<Sung?>()
        singing.early = { sungAt(times, times.map { -25_000L }, SingingListener.FIRST_SECONDS) }
        singing.answer = { whole.await() }
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        plays(positionMs = 4_000)
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 5_000L }
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        whole.complete(sungAt(times, times.map { -25_000L }))
        composeRule.waitForIdle()
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        assertTrue(sent.getJSONObject("song").getString("log").contains("sung -25000 off, clock sure false"))
        assertFalse(prefs().contains("lyrics_sync"))
        passes(40_000)
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun resetBeforeAnotherEarlyMatchDropsTheEarlierFarReport() = earlyFarMatchInAnotherPlayer(reset = true)

    @Test
    fun anotherPlayerDoesNotInheritTheEarlierFarReport() = earlyFarMatchInAnotherPlayer(reset = false)

    private fun earlyFarMatchInAnotherPlayer(reset: Boolean) {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        val times = listOf(2, 4, 6, 30, 32, 34)
        lyricsTimedFor(null, times)
        singing.early = { sungAt(times, times.map { -25_000L }, SingingListener.FIRST_SECONDS) }
        singing.answer = { sungAt(times, times.map { -25_000L }) }
        openLyrics()
        plays(positionMs = 4_000)
        passes(500)
        assertEquals(TimingLog.lastMinute(), 1, singing.hears)
        assertEquals(5_000L, model().uiState.lyricLines[3].timeMs)
        assertTrue(prefs().contains("lyrics_sync_pending"))
        // The second player has only given the first seconds. The whole answer belonged to the first player.
        if (reset) composeRule.runOnIdle { model().resetSync() }
        singing.answer = { awaitCancellation() }
        plays(positionMs = 4_000, appPackage = "org.schabi.newpipe")
        passes(500)
        assertEquals(TimingLog.lastMinute(), 2, singing.hears)
        assertEquals(TimingLog.lastMinute(), 5_000L, model().uiState.lyricLines[3].timeMs)
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertFalse(model().uiState.reportOffer)
        assertTrue(AutoReports(prefs()).owed().isEmpty())
    }

    @Test
    fun aFarWhilesFirstSecondsAloneArentReportedWhenTheAppStops() {
        val times = listOf(2, 4, 6, 30, 32, 34)
        lyricsTimedFor(null, times)
        singing.early = { sungAt(times, times.map { -25_000L }, SingingListener.FIRST_SECONDS) }
        singing.answer = { awaitCancellation() }
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        plays(positionMs = 4_000)
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 5_000L }
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        composeRule.settle(checkNotNull(controller) { "Expected controller to be non-null" }.get())
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        assertFalse(prefs().contains("lyrics_sync"))
    }

    @Test
    fun closingUnconfirmedFarWordsDoesntUseUpTheReportOffer() {
        chorusHeardFarFromWhereItsSung()
        composeRule.runOnIdle { model().dismissLyrics() }
        // Opening the same words again can still offer once their far match survives the play.
        val times = listOf(2, 5, 8, 30, 33, 36)
        singing.answer = { sungAt(times, times.map { -25_000L }) }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 5_000L }
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertEquals(setOf(SongProblem.SUNG_OFF), model().uiState.reportOfferFor)
    }

    @Test
    fun farReportDueWhenTheAppGoesOutOfSightIsKeptBeforeClosing() {
        chorusHeardFarFromWhereItsSung()
        val song = checkNotNull(model().uiState.lyricsFor)
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().dismissLyrics() }
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(offerShown())
    }

    @Test
    fun farReportDueWhenPlaybackRestartsIsKeptBeforeClosing() {
        chorusHeardFarFromWhereItsSung()
        val song = checkNotNull(model().uiState.lyricsFor)
        plays(positionMs = 0)
        composeRule.waitForIdle()
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().dismissLyrics() }
        assertTrue(AutoReports(prefs()).owes(song, SongProblem.SUNG_OFF))
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(offerShown())
    }

    @Test
    fun closingFarWordsOffersTheirReportWhenTheyOpenAgain() {
        chorusHeardFarFromWhereItsSung()
        composeRule.runOnIdle { model().dismissLyrics() }
        assertFalse(offerShown())
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(offerShown())
        // The report kept when the lyrics closed must survive a later, different timing log.
        TimingLog.clear()
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        assertTrue(sent.getJSONObject("song").getString("log").contains("sung -25000 off"))
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        composeRule.waitForIdle()
        assertFalse(offerShown())
    }

    @Test
    fun decliningADeferredFarReportDeletesIt() {
        chorusHeardFarFromWhereItsSung()
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        composeRule.runOnIdle { model().allowAutoReports(false) }
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        composeRule.waitForIdle()
        assertFalse(offerShown())
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        assertFalse(AutoReports(prefs()).owes(checkNotNull(model().uiState.lyricsFor), SongProblem.SUNG_OFF))
    }

    @Test
    fun deferredFarReportSurvivesTheActivityClosing() {
        chorusHeardFarFromWhereItsSung()
        composeRule.runOnIdle { model().dismissLyrics() }
        controller?.destroyAndSettle()
        controller = null
        openLyrics()
        waitUntil { model().uiState.reportOfferFor == setOf(SongProblem.SUNG_OFF) }
        assertTrue(offerShown())
    }

    @Test
    fun pickedUpPartwayLinesMovedByOneWrongWhileGoBackByOneRightOne() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        val times = chorusHeardFarFromWhereItsSung()
        assertTrue(prefs().contains("lyrics_sync_pending"))
        // Moved back in the app a little later, the next while hears the first lines where they're timed: one while undoes it.
        passes(5_000)
        plays(positionMs = 3_000)
        // Heard from just before the next line shown.
        passes(5_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 30_000L }
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertNull(LyricsSyncStore(prefs()).pending(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines))
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(model().uiState.reportOffer)
        assertFalse(offerShown())
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertFalse(model().uiState.reportOffer)
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
    }

    @Test
    fun pickedUpPartwayLinesMovedByOneWrongWhileDontGoBackByOneHeardJustFarEnoughFromWhereTheyreKept() {
        // Heard 2 s from where the words are kept is off, as anywhere here: that while doesn't say the move was wrong.
        chorusHeardFarFromWhereItsSung(laterMs = MainViewModel.WORDS_OFF_MS)
        passes(5_000)
        plays(positionMs = 3_000)
        passes(5_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[1].timeMs == 5_000L + MainViewModel.WORDS_OFF_MS }
        // Found far off itself, it moves the lines it heard this time only: the rest aren't put back where they're kept.
        assertTrue(model().uiState.lyricLines[3].timeMs < 30_000L)
        assertFalse(model().uiState.lyricsSynced)
    }

    @Test
    fun farWhilesThatDriftWithoutPuttingTheWordsBackReportOnceOnLeaving() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, times.map { if (whiles == 0) 12_000L else 18_600L }).also { whiles++ } }
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[1].timeMs == 17_000L }
        passes(40_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        // The later while is 6.6 s further off: it neither keeps nor puts back the first move.
        assertEquals(42_000L, model().uiState.lyricLines[3].timeMs)
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        assertFalse(prefs().contains("lyrics_sync"))
        val next = MusicMetadata("Next", "Other band")
        composeRule.runOnIdle {
            playback.onThePhone = Heard.Song(next, null)
            playback.playing.value = null
        }
        waitUntil { model().uiState.lyricsFor == next }
        waitUntil { fake.requestedUrls.count { it == ReportSender.URL } == 1 }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        assertEquals("Demo", sent.getJSONObject("song").getString("title"))
        composeRule.runOnIdle { model().pauseFollowingNext(); model().dismissLyrics() }
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun aLoneFarWhileIsReportedWhenTheSongPlaysAgainFromTheStart() {
        val times = listOf(2, 4, 6, 30, 32, 34)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.early = { if (whiles == 0) sungAt(times, times.map { -25_000L }, SingingListener.FIRST_SECONDS) else null }
        singing.answer = { if (whiles++ == 0) sungAt(times, times.map { -25_000L }) else awaitCancellation() }
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        plays(positionMs = 4_000)
        passes(500)
        waitUntil { singing.hears == 1 && whiles == 1 && model().uiState.lyricLines[3].timeMs == 5_000L }
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        // Played again from the start, nothing put the words back in the play that ended.
        plays(positionMs = 0)
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        assertFalse(prefs().contains("lyrics_sync"))
        assertEquals(30_000L, model().uiState.lyricLines[3].timeMs)
        composeRule.runOnIdle { model().dismissLyrics() }
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun firstSecondsThatPutTheWordsBackCancelThePendingReport() {
        putBackInFirstSeconds()
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertTrue(AutoReports(prefs()).owed().isEmpty())
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
    }

    private fun putBackInFirstSeconds(): Pair<List<Int>, CompletableDeferred<Sung?>> {
        // Lines every 3 s, each with words of its own. The first while hears every line 25 s early, so they move
        // there. The next while's first seconds hear lines where they're kept, which puts them back for now, but the
        // whole while hears them 25 s early again, where they were shown: the same far move, so it's still reported.
        lines = List(40) { line -> "aeiou".map { vowel -> "b$vowel${'a' + line % 26}${if (line >= 26) "z" else ""}" }.joinToString(" ") }
        val times = List(40) { line -> 2 + line * 3 }
        lyricsTimedFor(null, times)
        var whiles = 0
        val second = CompletableDeferred<Sung?>()
        singing.early = { sungAt(times, times.map { if (whiles == 0) -25_000L else 0L }, SingingListener.FIRST_SECONDS) }
        singing.answer = { if (whiles++ == 0) sungAt(times, times.map { -25_000L }) else second.await() }
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        plays(positionMs = 4_000)
        passes(500)
        waitUntil { singing.hears == 1 && whiles == 1 && model().uiState.lyricLines[10].timeMs == 7_000L }
        while (whiles < 2) passes(1_000)
        // Its first seconds heard where the words are timed: back there for now.
        waitUntil { model().uiState.lyricLines[10].timeMs == 32_000L }
        return times to second
    }

    @Test
    fun aFarWhileHeardAgainPastFirstSecondsThatPutTheWordsBackIsReportedOnLeaving() {
        val (times, second) = putBackInFirstSeconds()
        second.complete(sungAt(times, times.map { -25_000L }))
        waitUntil { model().uiState.lyricLines[10].timeMs == 7_000L }
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
        composeRule.runOnIdle { model().pauseFollowingNext() }
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
    }

    @Test
    fun pickedUpPartwayLinesKeptOffMovedByOneWrongWhileGoBackToWhereTheyreKept() {
        val times = chorusHeardFarFromWhereItsSung(keptMs = 3_000)
        assertFalse(model().uiState.reportOffer)
        // Moved back in the app, the next while hears the first lines where they're kept, 3 s after they're timed.
        passes(5_000)
        plays(positionMs = 3_000)
        passes(5_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 33_000L }
        assertEquals(times.map { it * 1_000L + 3_000L }, model().uiState.lyricLines.map { it.timeMs })
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun pickedUpPartwayOneWhileHeardJustAsFarOffAsNearLinesAreLookedAtLeavesThem() {
        // Heard ten seconds off, it's found near where they're timed, where words can match by chance too: one while doesn't move them.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { SungAlignment.MAX_SHIFT_MS }) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun pickedUpPartwayTwoWhilesHeardFarOffASecondApartDontAgreeThatNear() {
        // Eight seconds off, words drift no more than a second through the song, and these two are a second apart.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, times.map { if (whiles == 0) 9_000L else 8_000L }).also { whiles++ } }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        passes(30_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertFalse(model().uiState.lyricsSynced)
    }

    @Test
    fun pickedUpPartwayAWhilesFirstSecondsDontAgreeWithTheRestOfItButTheNextWhileDoes() {
        // Moved 12 s by one while found far off, then heard 1.9 s further still, lines close enough
        // together for its first seconds to tell where they are before the rest of it is in.
        lines = lines + listOf("Bright stars above us", "Carry me home again", "Whisper softly forever")
        val times = listOf(2, 5, 8, 30, 32, 34, 60, 62, 64)
        lyricsTimedFor(null, times)
        val offMs = { if (singing.hears == 1) 12_000L else 13_900L }
        singing.answer = { sungAt(times, times.map { offMs() }) }
        singing.early = { if (singing.hears == 1) null else sungAt(times, times.map { offMs() }, SingingListener.FIRST_SECONDS) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[1].timeMs == 17_000L }
        passes(40_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 43_900L }
        composeRule.waitForIdle()
        // Those first seconds are the same while as the rest of it, so they don't agree with it.
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        // The next while hears them as far off: two whiles agree, and they're kept so.
        passes(33_000)
        waitUntil { singing.hears == 3 && model().uiState.lyricsSynced }
        assertEquals(times.mapIndexed { line, at -> at * 1_000L + if (line < 3) 12_000L else 13_900L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun pickedUpPartwayTwoWhilesHeardFarOffAgreeTheFurtherTheMoreTheyDrift() {
        // Words timed for another take drift through the song: a second apart, nearly ten seconds off, they agree.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, times.map { if (whiles == 0) 9_800L else 8_800L }).also { whiles++ } }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 38_800L }
        assertTrue(model().uiState.lyricsSynced)
    }

    /** The words at [times] seconds kept [offMs] later than timed, as a play before heard them, then open. */
    private fun keptOff(times: List<Int>, offMs: Long) {
        LyricsSyncStore(prefs()).save(MusicMetadata("Demo", "Band"), lines.zip(times) { line, at -> LyricLine(at * 1_000L, line) }, listOf(SyncPoint(times.first() * 1_000L, times.first() * 1_000L + offMs)))
        openLyrics()
        waitUntil { model().uiState.lyricsSynced }
    }

    @Test
    fun twoHearingsThatMoveAlreadyKeptLinesDoNotOfferAnotherReport() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        keptOff(times, 1_000)
        val reports = AutoReports(prefs())
        val earlier = reports.owed()
        singing.answer = { sungAt(times, times.map { 1_000 + FAR_MS }) }
        plays(positionMs = 4_000)
        passes(2_000)
        assertEquals(1, singing.hears)
        assertEquals(31_000L, model().uiState.lyricLines[3].timeMs)
        passes(30_000)
        assertEquals(2, singing.hears)
        assertEquals(31_000L + FAR_MS, model().uiState.lyricLines[3].timeMs)
        assertFalse(model().uiState.reportOffer)
        assertEquals(earlier, reports.owed())
    }

    @Test
    fun pickedUpPartwayOneWhileHeardFarFromWordsKeptFarOffDoesntMoveThem() {
        // Kept 40 s off, one while hears them 5.7 s further: no more than an eighth of how far off they are,
        // but still one while alone, as the one Never Gonna Give You Up was wrongly heard by, 5.35 s off.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        keptOff(times, 40_000)
        val kept = prefs().getString("lyrics_sync", null)
        singing.answer = { sungAt(times, times.map { 45_700L }) }
        plays(positionMs = 43_000)
        // Heard from just before the next line shown.
        passes(2_000)
        waitUntil { singing.hears >= 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L + 40_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(kept, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun pickedUpPartwayLinesKeptFarOffArentMovedByOneWhileHeardALittleFurther() {
        // Kept 20 s later, here by hand, then picked up there: one while hears them 2.5 s further still.
        // No more than an eighth of how far off they're kept, but one while alone never moves them, however
        // they were kept: a while once did, about as far off as words kept far off drift.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 22_500L }) }
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(20_000) }
        val byHand = prefs().getString("lyrics_sync", null)
        plays(positionMs = 23_000)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L + 20_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(byHand, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun aVideoPickedUpPartwayPutInTimeByHandIsntMovedByOneWhile() {
        // A video's one while far off is enough to move words found as they are, but not words put in time by hand.
        shazamAnswers(180_000)
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 3_000L }) }
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        val byHand = prefs().getString("lyrics_sync", null)
        plays(positionMs = 3_000, video = true)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L + 500L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(byHand, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun aVideoPutInTimeByHandIsntMovedByOneWhileOnceItsWordsAreOpenedAgain() {
        // Put in time by hand, then left: opened again another time, they're still the person's timing.
        shazamAnswers(180_000, 180_000)
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 3_000L }) }
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        controller?.destroyAndSettle()
        openLyrics()
        val byHand = prefs().getString("lyrics_sync", null)
        plays(positionMs = 3_000, video = true)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L + 500L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(byHand, prefs().getString("lyrics_sync", null))
    }

    @Test
    fun aVideoAsLongAsTheWordsRecordingIsntMovedByOneWhileFarOff() = aVideoAsLongAsTheWordsRecordingHeardOff(3_000)

    @Test
    fun aSecondWhileAgreeingMovesEveryLineOfAVideoAsLongAsTheWordsRecording() = aVideoAsLongAsTheWordsRecordingHeardOff(2_300)

    /**
     * As reports 161 and 162 went: the video is as long as the recording the words are timed for, so it has no intro
     * they lack, and one while heard [offMs] off is more likely a chorus taken for another one. A second that agrees
     * moves every line, those before the first while's too, as near as 2.3 s is to where they're timed.
     */
    private fun aVideoAsLongAsTheWordsRecordingHeardOff(offMs: Long) {
        shazamAnswers(180_000)
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(180, times)
        singing.answer = { sungAt(times, times.map { offMs }) }
        openLyrics()
        plays(positionMs = 3_000, video = true, durationMs = 180_400)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        // Singing was heard, so they're shown sung where they're timed, not dark.
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        // A second while that agrees says it's the words that are off: they're kept so.
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricsSynced }
        assertEquals(times.map { it * 1_000L + offMs }, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("lyrics_sync"))
    }

    /**
     * A video as long as the recording the words are timed for, one while heard 3 s off, where it isn't believed: the
     * lines are shown sung where they're timed. Then the test goes on [after], every while after it still being heard.
     */
    private fun sungWhereTimedInAVideoAsLongAsTheWords(times: List<Int>, words: () -> Unit = { lyricsTimedFor(180, times) }, after: () -> Unit) {
        shazamAnswers(180_000)
        words()
        var whiles = 0
        singing.answer = { if (whiles++ == 0) sungAt(times, times.map { 3_000L }) else awaitCancellation() }
        openLyrics()
        plays(positionMs = 3_000, video = true, durationMs = 180_400)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertEquals(true, model().uiState.following?.timingKnown)
        after()
    }

    @Test
    fun aVideoAsLongAsTheWordsRecordingStaysShownSungWhereTheyreTimedWhenPlayedAgainFromTheStart() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        sungWhereTimedInAVideoAsLongAsTheWords(times) {
            // Played again from the start, it's still as long as the recording the words are timed for, and the singing
            // heard there before still says they're where they're timed: they don't go dark.
            plays(positionMs = 0, video = true, durationMs = 180_400)
            passes(1_000)
            assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
            assertEquals(model().uiState.following.toString(), true, model().uiState.following?.timingKnown)
        }
    }

    @Test
    fun linesShownSungWhereTheyreTimedInOneVideoArentInTheNextSongs() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        val synced = lines.zip(times) { line, at -> "[%02d:%02d.00] %s".format(at / 60, at % 60, line) }.joinToString("\n")
        // Every song's words, as long as both videos.
        val words = {
            fake.handler = { request ->
                val title = request.url.queryParameter("track_name") ?: "Demo"
                val artist = request.url.queryParameter("artist_name") ?: "Band"
                FakeSpotify.html(
                    request,
                    if (request.url.host == "lrclib.net") """[{"trackName":"$title","artistName":"$artist","duration":180,"syncedLyrics":"$synced"}]"""
                    else """{"title":"Demo","author_name":"Band"}"""
                )
            }
        }
        sungWhereTimedInAVideoAsLongAsTheWords(times, words) {
            // The next song's video is as long as its words' recording too, but nothing was heard sung in it yet.
            val next = MusicMetadata("Next", "Other band")
            composeRule.runOnIdle {
                playback.onThePhone = Heard.Song(next, null)
                playback.playing.value = null
            }
            waitUntil { model().uiState.lyricsFor == next }
            plays(positionMs = 3_000, video = true, durationMs = 180_400)
            waitUntil { model().uiState.lyricLines.isNotEmpty() && model().uiState.following != null }
            assertEquals(model().uiState.following.toString(), false, model().uiState.following?.timingKnown)
        }
    }

    @Test
    fun linesShownSungWhereTheyreTimedInOneVideoArentInAnotherVideoOfTheSong() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        sungWhereTimedInAVideoAsLongAsTheWords(times) {
            // Issue #1392: a live video of the same song, longer, may have more before the song than the first, and
            // nothing was heard sung in it yet. Naming what it plays only now, the first still plays the one it did.
            composeRule.runOnIdle { playback.playing.value = checkNotNull(playback.playing.value).copy(recording = "video:demo") }
            composeRule.waitForIdle()
            assertEquals(true, model().uiState.following?.timingKnown)
            composeRule.runOnIdle {
                playback.playing.value = Following(PlaybackClock(3_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, video = true, durationMs = 240_000, recording = "video:live")
            }
            composeRule.waitForIdle()
            assertEquals(model().uiState.following.toString(), false, model().uiState.following?.timingKnown)
        }
    }

    @Test
    fun theLinesHeardThisTimeArentShownWhereAnotherAppPlayingTheSongHasThem() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { if (singing.hears == 1) sung(SHIFT_MS) else heard.await() }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 6_000 + SHIFT_MS }
        // Issue #1392: another app plays the song on from the same place. Where the first had its lines sung, by its
        // clock, says nothing of this one's: they're as timed till they're heard there.
        composeRule.runOnIdle { playback.playing.value = checkNotNull(playback.playing.value).copy(app = "NewPipe", appPackage = "org.schabi.newpipe") }
        waitUntil { singing.hears == 2 }
        assertEquals(6_000L, model().uiState.lyricLines[2].timeMs)
        heard.complete(null)
    }

    @Test
    fun aWhileOfSingingBegunInTheLastAppIsntPlacedInTheNext() {
        val heard = CompletableDeferred<Sung?>()
        // Only the first while, begun in the first app, is answered: the next one, in the other app, never is.
        singing.answer = { if (singing.hears == 1) heard.await() else awaitCancellation() }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        // Another app plays the song on from there, and is heard afresh.
        composeRule.runOnIdle { playback.playing.value = checkNotNull(playback.playing.value).copy(app = "NewPipe", appPackage = "org.schabi.newpipe") }
        waitUntil { singing.hears == 2 }
        assertEquals(6_000L, model().uiState.lyricLines[2].timeMs)
        // The first while answers late, heard 1.3 s off: that was in the first app, so it moves nothing here.
        composeRule.runOnIdle { heard.complete(sung(SHIFT_MS)) }
        composeRule.waitForIdle()
        assertEquals("a while heard in the first app was placed in the next", 6_000L, model().uiState.lyricLines[2].timeMs)
    }

    @Test
    fun aDoubtFromMusicAloneInOnePlayDoesntStartHearingSingingInAnotherVideosIntro() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(180, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { musicAlone() }
        // Suspended off the main thread, as real audio capture is, so cancelling the first while doesn't clear the doubt before the next play is checked.
        singing.answer = { withContext(Dispatchers.Default) { rest.await() } }
        openLyrics()
        plays(durationMs = 180_000)
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        // Another video, longer, in its intro where the song may not have started yet: singing isn't heard there.
        composeRule.runOnIdle {
            playback.playing.value = Following(PlaybackClock(3_000, SystemClock.elapsedRealtime()), "YouTube", canSeek = true, appPackage = "com.google.android.youtube", video = true, durationMs = 240_000, recording = "video:live")
        }
        composeRule.waitForIdle()
        assertEquals("started hearing singing in the next video's intro", 1, singing.hears)
        rest.complete(null)
    }

    @Test
    fun linesShownSungWhereTheyreTimedArentOncePutInTimeByHandAndReset() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        sungWhereTimedInAVideoAsLongAsTheWords(times) {
            // Put in time by hand, the singing heard before gives way: reset, nothing heard says where they are.
            composeRule.runOnIdle { model().nudgeSync(500) }
            assertEquals(times.map { it * 1_000L + 500L }, model().uiState.lyricLines.map { it.timeMs })
            assertEquals(true, model().uiState.following?.timingKnown)
            composeRule.runOnIdle { model().resetSync() }
            composeRule.waitForIdle()
            assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
            assertEquals(model().uiState.following.toString(), false, model().uiState.following?.timingKnown)
        }
    }

    @Test
    fun aVideoLongerThanTheWordsRecordingIsMovedForGoodByOneWhileFarOff() {
        // Six seconds longer, it may have an intro the release the words are timed for doesn't: one while says so.
        shazamAnswers(180_000)
        val times = listOf(10, 13, 16, 40, 43, 46)
        lyricsTimedFor(180, times)
        singing.answer = { sungAt(times, times.map { 3_000L }) }
        openLyrics()
        plays(positionMs = 9_000, video = true, durationMs = 186_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        assertEquals(times.map { it * 1_000L + 3_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(prefs().contains("lyrics_sync"))
    }

    /**
     * The remix's own words, three seconds apart; under the song's bare name, two copies that agree with each other, ten
     * seconds later, once [copies] says they answer, each answered once [held] lets it.
     */
    private fun remixWithCopies(copies: () -> Boolean, held: () -> Unit = {}) {
        fun answer(title: String, shiftMs: Int, seconds: Int?): String {
            val synced = lines.mapIndexed { index, line -> "[00:%05.2f] %s".format(Locale.ROOT, (index * 3_000 + shiftMs) / 1000.0, line) }.joinToString("\\n")
            return """{"trackName":"$title","artistName":"Band",${seconds?.let { "\"duration\":$it," }.orEmpty()}"syncedLyrics":"$synced"}"""
        }
        fake.handler = { request ->
            val url = request.url
            FakeSpotify.html(
                request,
                when {
                    url.host == "lrclib.net" && url.queryParameter("track_name") == "Demo (2018 Remix)" -> "[${answer("Demo (2018 Remix)", 0, null)}]"
                    url.host == "lrclib.net" && url.queryParameter("track_name") == "Demo" && copies() ->
                        held().let { "[${answer("Demo", 10_000, 200)},${answer("Demo", 10_600, 201)}]" }
                    url.host == "lrclib.net" -> "[]"
                    url.host == "music.163.com" -> """{"result":{"songs":[]}}"""
                    url.host.endsWith("youtube.com") -> """{"title":"Demo (2018 Remix)","author_name":"Band"}"""
                    else -> """{"results":[]}"""
                }
            )
        }
    }

    /** The words kept by the lookups for good, as they are once they're timed anew or kept as they were. */
    private fun keptForGood() = File(app.cacheDir, "lyrics.json").let { it.isFile && "Sing to me tonight" in it.readText() && "provisional" !in it.readText() }

    @Test
    fun wordsPutInTimeByHandArentTimedAnewByCopiesFoundWhenLookedUpAgain() {
        var copies = false
        remixWithCopies({ copies })
        val times = lines.indices.map { it * 3_000L }
        openLyrics()
        waitUntil { !model().findingWords }
        val song = checkNotNull(model().uiState.lyricsFor) { "Expected the words' song" }
        val found = model().uiState.lyricLines
        assertEquals(times, found.map { it.timeMs })
        // Put in time by hand with Shazam's gap alone, which saves no points, only that they were (Issue #1164).
        LyricsSyncStore(prefs()).save(song, found, emptyList(), byHand = true)
        controller?.destroyAndSettle()
        // Looked up again, as after the lookups change, and now the copies answer; they're not even asked.
        // Once the first lookup finishes, closing the screen keeps its words too. Clear both to force another lookup.
        assertTrue(File(app.cacheDir, "kept_words.json").isFile)
        File(app.cacheDir, "kept_words.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        copies = true
        val asked = fake.requestedUrls.size
        matched.set(0)
        openLyrics()
        waitUntil(::keptForGood)
        // Matched where the test set, in step with the screen, not on the shared pool a busy machine fills.
        assertTrue(matched.get() > 0)
        assertEquals(times, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(fake.requestedUrls.drop(asked).none { "track_name=Demo&" in it })
        // And kept so: opened again once the words as shown aren't kept any more, as after the readings change, they're the
        // same lines, so the mark that they were timed by hand still holds.
        controller?.destroyAndSettle()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics()
        assertEquals(times, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(LyricsSyncStore(prefs()).byHand(song, model().uiState.lyricLines))
    }

    @Test
    fun wordsPutInTimeByTheSingingArentTimedAnewByCopiesFoundWhenLookedUpAgain() {
        var copies = false
        remixWithCopies({ copies })
        val times = lines.indices.map { it * 3_000L }
        openLyrics()
        waitUntil { !model().findingWords }
        val song = checkNotNull(model().uiState.lyricsFor) { "Expected the words' song" }
        val found = model().uiState.lyricLines
        // The singing put the first line a second later, which keeps a point and no hand mark.
        LyricsSyncStore(prefs()).save(song, found, listOf(SyncPoint(0, 1_000)))
        controller?.destroyAndSettle()
        // Once the first lookup finishes, closing the screen keeps its words too. Clear both to force another lookup.
        assertTrue(File(app.cacheDir, "kept_words.json").isFile)
        File(app.cacheDir, "kept_words.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        copies = true
        // Only what's asked once the words are opened again counts: the first lookup asked for the bare title too.
        val asked = fake.requestedUrls.size
        matched.set(0)
        openLyrics()
        waitUntil { fake.requestedUrls.drop(asked).any { "track_name=Demo&" in it } && keptForGood() }
        composeRule.waitForIdle()
        assertTrue(matched.get() > 0)
        // The copies are looked for, as these lines aren't timed by hand, but the shown ones keep where the singing put them.
        assertEquals(times.map { it + 1_000 }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun aLookupRefreshRestoresHandTimingWhenItFindsTheSameTimestampsAgain() {
        remixWithCopies({ true })
        openLyrics()
        waitUntil { !model().findingWords && keptForGood() }
        val song = checkNotNull(model().uiState.lyricsFor)
        val retimed = model().uiState.lyricLines
        assertEquals(10_000L, retimed.first().timeMs)
        val corrected = retimed.map { it.timeMs + 1_500 }
        LyricsSyncStore(prefs()).save(song, retimed, listOf(SyncPoint(10_000, corrected.first())), byHand = true)
        checkNotNull(controller).destroyAndSettle()
        controller = null

        // A refresh asks for the original timestamps first. The copies then give back the sheet we corrected.
        File(app.cacheDir, "kept_words.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        openLyrics()
        waitUntil { !model().findingWords && keptForGood() }
        assertEquals(corrected, model().uiState.lyricLines.map { it.timeMs })
        assertTrue(model().uiState.lyricsSynced)
    }

    @Test
    fun aLineKeptFromOtherWordsMovesToWhereItsSungOnceCopiesTimeTheWordsAnew() {
        remixWithCopies({ true })
        // Kept from words since changed: only where it was sung says which line it is, and no line is there till they're timed anew.
        SavedLinesStore(prefs()).addAll(listOf(SavedLine("Far from any words", title = "Demo (2018 Remix)", artist = "Band", startMs = 13_000)))
        openLyrics()
        assertEquals("Demo (2018 Remix)", model().uiState.lyricsFor?.title)
        waitUntil { !model().findingWords && keptForGood() }
        assertEquals(10_000L, model().uiState.lyricLines.first().timeMs)
        waitUntil { model().uiState.savedLines.singleOrNull()?.text == "Under the yellow moon" }
    }

    @Test
    fun wordsPutInTimeByHandWhileCopiesAreLookedForStayAsTheyAre() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        remixWithCopies({ true }) {
            asked.countDown()
            answer.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        val times = lines.indices.map { it * 3_000L }
        openLyrics()
        // The copies are asked for once the words show; they're put in time by hand before they answer.
        waitUntil { asked.count == 0L }
        composeRule.runOnIdle { model().nudgeSync(500) }
        answer.countDown()
        waitUntil(::keptForGood)
        composeRule.waitForIdle()
        assertEquals(times.map { it + 500 }, model().uiState.lyricLines.map { it.timeMs })
        // Kept so, with the lines that timing is kept for.
        controller?.destroyAndSettle()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics()
        assertEquals(times.map { it + 500 }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun pickedUpPartwayOneChorusHeardAsTheNextIsntKeptByTheNextHeardNearTheOneAfter() {
        // Three choruses, 30 s apart, timed right, each sung a little differently. The first is heard as the
        // second's words, so the lines move 30 s early; where the second is sung, the third is shown now,
        // and their first words are the same, so it would agree. It's heard where the words are kept first.
        lines = listOf(
            "Bright stars above us", "Carry me home again", "Whisper softly forever",
            "Rivers run through valleys", "Mountains stand so tall", "Oceans meet the shore",
            "Rivers fade into dust", "Mountains fall like rain", "Oceans dry and gone",
        )
        val times = listOf(10, 12, 14, 40, 42, 44, 70, 72, 74)
        lyricsTimedFor(null, times)
        var whiles = 0
        singing.answer = { sungAt(times, if (whiles == 0) times.mapIndexed { line, _ -> if (line in 3..5) -30_000L else 100_000L } else times.map { 0L }).also { whiles++ } }
        // The second while's first seconds hear the second chorus too.
        singing.early = { if (whiles == 1) sungAt(times, times.map { 0L }, SingingListener.FIRST_SECONDS) else null }
        openLyrics()
        plays(positionMs = 8_000)
        // Heard from just before the first chorus.
        passes(1_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[6].timeMs == 40_000L }
        passes(40_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("lyrics_sync"))
        assertFalse(model().uiState.reportOffer)
        assertFalse(offerShown())
        composeRule.runOnIdle { model().pauseFollowingNext() }
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun linesHeardALittleLaterDontTakeTheLitLineBack() {
        // As on the Samsung: a line just lit, then the singing heard puts the lines a second and a half later.
        // The line lit stays lit till its new time, not the one before it again for a moment.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        TimingLog.clear()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 }
        passes(2_300)
        // The line now sung is lit: the wait for it runs on the real clock.
        waitUntil { "lit 1 " in TimingLog.lastMinute() }
        TimingLog.clear()
        heard.complete(sungAt(times, times.map { 1_500L }))
        waitUntil { model().uiState.lyricLines[1].timeMs == 6_500L }
        composeRule.waitForIdle()
        passes(1_000)
        assertFalse(TimingLog.lastMinute(), Regex("lit 0 ").containsMatchIn(TimingLog.lastMinute()))
    }

    @Test
    fun theFirstHeardLineGoesDarkAfterItEnds() {
        openLyrics()
        val following = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), 1f, true), "YouTube Music", canSeek = true)
        val lines = listOf(LyricLine(0, "A line", endMs = 2_000))
        composeRule.runOnIdle { checkNotNull(controller).get().setContent { Text(rememberSungLine(lines, following, byEar = true).toString()) } }
        composeRule.onNodeWithText("0").assertExists()
        waitUntil { composeRule.onAllNodesWithText("-1").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aLineMovedExactlyTwoSecondsAheadReturnsToThePreviousLine() {
        openLyrics()
        val following = Following(PlaybackClock(6_000, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true)
        val lines = mutableStateOf(listOf(LyricLine(2_000, "First"), LyricLine(5_000, "Second")))
        composeRule.runOnIdle { checkNotNull(controller).get().setContent { Text(rememberSungLine(lines.value, following, byEar = false).toString()) } }
        composeRule.onNodeWithText("1").assertExists()
        composeRule.runOnIdle { lines.value = listOf(LyricLine(2_000, "First"), LyricLine(8_000, "Second")) }
        composeRule.onNodeWithText("0").assertExists()
    }

    @Test
    fun pickedUpPartwayWordsHeardFarOffOfferToReportOnce() {
        heardFarOffTwice(FAR_MS)
        waitUntil { model().uiState.reportOffer }
        composeRule.waitForIdle()
        assertEquals(setOf(SongProblem.SUNG_OFF), model().uiState.reportOfferFor)
        assertTrue(offerShown())
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
    }

    @Test
    fun pickedUpPartwayWordsHeardFarOffAreReportedOnceWhenAllowed() {
        TimingLog.clear()
        prefs().edit().putBoolean("auto_reports", true).commit()
        heardFarOffTwice(FAR_MS)
        waitUntil { fake.requestedUrls.contains(ReportSender.URL) }
        val sent = org.json.JSONObject(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)])
        assertEquals("sung_off", sent.getString("problem"))
        val song = sent.getJSONObject("song")
        assertFalse(song.has("timing"))
        val log = song.getString("log")
        assertTrue(log, log.contains("lines in time"))
        // Kept by then, so placing them again from the same while sends nothing more.
        waitUntil { prefs().contains("lyrics_sync") }
        composeRule.waitForIdle()
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun pickedUpPartwayWordsHeardJustFarEnoughOffAreKeptAndOffered() {
        heardFarOffTwice(MainViewModel.WORDS_OFF_MS)
        waitUntil { model().uiState.reportOffer }
        assertTrue(prefs().contains("lyrics_sync"))
    }

    @Test
    fun theTimingNotesSayHowFarOffTheSingingWasHeardAndHowSureTheClockWas() {
        TimingLog.clear()
        heardFarOffTwice(FAR_MS)
        waitUntil { prefs().contains("lyrics_sync") }
        assertTrue(TimingLog.lastMinute(), TimingLog.lastMinute().contains("sung $FAR_MS off, clock sure false, first true"))
    }

    @Test
    fun theTimingNotesSayWhenNothingHeardCouldBePlaced() {
        TimingLog.clear()
        singing.answer = { Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears >= 1 && TimingLog.lastMinute().contains("sung nothing to place, clock sure false") }
        assertFalse(TimingLog.lastMinute().contains(" off, clock sure"))
    }

    @Test
    fun pickedUpPartwayWordsHeardALittleOffDontOfferToReport() {
        singing.answer = { sung(MainViewModel.SUNG_OFF_MS) }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 6_000 + MainViewModel.SUNG_OFF_MS }
        composeRule.waitForIdle()
        assertFalse(model().uiState.reportOffer)
    }

    @Test
    fun wordsHeardALittleOffDontOfferToReport() {
        singing.answer = { sung(-600) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.lyricsSynced }
        composeRule.waitForIdle()
        assertFalse(model().uiState.reportOffer)
        assertFalse(offerShown())
    }

    @Test
    fun wordsHeardALittleOffArentReported() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        singing.answer = { sung(-600) }
        openLyrics()
        plays(positionMs = 1_000)
        waitUntil { model().uiState.lyricsSynced }
        assertFalse(fake.requestedUrls.contains(ReportSender.URL))
    }

    @Test
    fun wordsSungAboutWhenTheyreTimedStayPut() {
        singing.answer = { sung(SungAlignment.HEARD_LATE_MS / 3) }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        // And they're not heard again either.
        plays(positionMs = 100)
        assertEquals(1, singing.hears)
    }

    @Test
    fun wordsAQuarterOfASecondOffMove() {
        singing.answer = { sung(250) }
        openLyrics()
        plays()
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(250L, firstLineMs())
    }

    @Test
    fun wherePastTheStartTheyWaitForLinesToBeSung() {
        // A long break after the third line: at 7 seconds, the next lines sung are 23 seconds on, heard
        // from a second and a half before, which at double speed is 10.75 seconds away.
        lyricsTimedFor(null, times = listOf(0, 3, 6, 30, 33, 36))
        openLyrics()
        plays(positionMs = 7_000, speed = 2f)
        assertEquals(0, singing.hears)
        passes(10_650)
        assertEquals(0, singing.hears)
        passes(200)
        assertEquals(1, singing.hears)
    }

    @Test
    fun notWhereTooFewLinesAreLeftToHear() {
        // After the break only two lines are sung within what's heard, less its last 3 seconds.
        lyricsTimedFor(null, times = listOf(0, 3, 6, 30, 33, 47))
        openLyrics()
        plays(positionMs = 7_000, speed = 2f)
        passes(15_000)
        assertEquals(0, singing.hears)
    }

    @Test
    fun aLineThatSaysWhichItIsIsHeardAloneWithNoLinesNearIt() {
        // Every line is too far from the next to hear three, but the third has five words no other line shares:
        // heard from a second and a half before its 40 seconds, which at double speed is 15.75 seconds away.
        lyricsTimedFor(null, times = listOf(0, 3, 40, 60, 80, 99))
        openLyrics()
        plays(positionMs = 7_000, speed = 2f)
        passes(15_650)
        assertEquals(0, singing.hears)
        passes(200)
        assertEquals(1, singing.hears)
    }

    @Test
    fun aLineThatSaysWhichItIsIsHeardAloneJustBeforeItStarts() {
        // Not right at its 40 seconds: the first change to the screen can ask for a frame, and Robolectric moves the clock 15 ms for that.
        lyricsTimedFor(null, times = listOf(0, 3, 40, 60, 80, 99))
        openLyrics()
        plays(positionMs = 39_900)
        passes(1)
        assertEquals(1, singing.hears)
    }

    @Test
    fun aLineAlreadyBegunIsntHeardAlone() {
        // Only this line says which it is, and its first words are gone, so nothing's left to hear.
        lyricsTimedFor(null, times = listOf(0, 3, 40, 60, 80, 99))
        openLyrics()
        plays(positionMs = 40_100)
        passes(60_000)
        assertEquals(0, singing.hears)
    }

    @Test
    fun aSongMovedALittleWhileHeardIsStillPlaced() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        val words = sung(SHIFT_MS)
        // 0.3 seconds on from where it was: the app's clock catching up, not the song moved.
        plays(positionMs = 300 + SystemClock.elapsedRealtime() - startedAt)
        heard.complete(words)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(SHIFT_MS, firstLineMs())
    }

    @Test
    fun closingTheWordsStopsHearingThem() {
        singing.answer = { CompletableDeferred<Sung?>().await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { singing.stopped == 1 }
    }

    @Test
    fun onlyWhileTheAppPlaysTheSongWithTheMicrophoneAllowed() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays()
        assertEquals(0, singing.hears)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        plays(playing = false)
        assertEquals(0, singing.hears)
        plays(positionMs = 100)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(1, singing.hears)
    }

    @Test
    fun notPastTheLastLinesWhereNothingsLeftToHear() {
        openLyrics()
        plays(positionMs = 14_000)
        assertEquals(0, singing.hears)
    }

    @Test
    fun wordsPutInTimeByHandAreLeftAlone() {
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        plays()
        assertEquals(0, singing.hears)
        assertEquals(500L, firstLineMs())
    }

    @Test
    fun wordsPutInTimeByHandWhileHearingAreLeftAlone() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        composeRule.runOnIdle { model().nudgeSync(500) }
        heard.complete(sung(SHIFT_MS))
        composeRule.waitForIdle()
        assertEquals(500L, firstLineMs())
    }

    @Test
    fun aSongMovedWhileHeardIsHeardAgain() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        // Moved back to its start: what was heard can't be placed any more.
        plays(positionMs = 2_000)
        heard.complete(sung(SHIFT_MS))
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
        singing.answer = { sung(SHIFT_MS) }
        plays(positionMs = 100)
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(2, singing.hears)
    }

    @Test
    fun aSongPausedWhileHeardIsntPlaced() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        plays(playing = false)
        heard.complete(sung(SHIFT_MS))
        composeRule.waitForIdle()
        assertFalse(model().uiState.lyricsSynced)
    }

    @Test
    fun nothingHeardIsTriedThreeTimes() {
        openLyrics()
        repeat(5) { plays(positionMs = it.toLong()) }
        waitUntil { singing.hears == 3 }
        composeRule.waitForIdle()
        assertEquals(3, singing.hears)
        assertFalse(model().uiState.lyricsSynced)
        // Moved elsewhere, it's tried three more times from there.
        repeat(5) { plays(positionMs = 5_000L + it) }
        waitUntil { singing.hears == 6 }
        composeRule.waitForIdle()
        assertEquals(6, singing.hears)
    }

    @Test
    fun pickedUpPartwayItHearsOnAsTheWordsDriftFurtherOff() {
        // Timed for another take: a second off at first, and two and a half further on.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, listOf(1_000L, 1_000L, 1_000L, 2_500L, 2_500L, 2_500L)) }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 31_000L }
        // The song just plays on, and where the words are sung next, they're heard again, for this time only too.
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 32_500L }
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 32_500L, 35_500L, 38_500L), model().uiState.lyricLines.map { it.timeMs })
        assertFalse(model().uiState.lyricsSynced)
        assertFalse(prefs().contains("sung_heard"))
    }

    @Test
    fun noSingingHeardIsTriedThreeTimesToo() {
        // Words of another song, or a song whisper.cpp can't make out: what's heard never matches.
        singing.answer = { Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("[MUSIC]", 380))) }
        openLyrics()
        repeat(5) { plays(positionMs = it.toLong()) }
        // Heard straight on, a while at a time.
        waitUntil { singing.hears == 1 }
        // Music alone where the words are timed says they may be timed into an intro.
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        passes(20_000)
        waitUntil { singing.hears == 2 }
        passes(20_000)
        waitUntil { singing.hears == 3 }
        passes(60_000)
        assertEquals(3, singing.hears)
        assertFalse(model().uiState.lyricsSynced)
        // Given up on, the lines are shown sung as they're timed again, as nothing says they're wrong.
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun nothingMadeOutAtAllLeavesTheTimingBe() {
        // whisper.cpp makes out nothing in a while, not even music: that says nothing of where the words are timed.
        singing.answer = { Sung(SystemClock.elapsedRealtime(), emptyList()) }
        openLyrics()
        repeat(5) { plays(positionMs = it.toLong()) }
        // Heard on a few times, the lines are shown sung as they're timed all the while.
        waitUntil { singing.hears == 1 }
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        passes(20_000)
        waitUntil { singing.hears == 2 }
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        passes(20_000)
        waitUntil { singing.hears == 3 }
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        passes(60_000)
        assertEquals(3, singing.hears)
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
    }

    @Test
    fun outOfSightItStopsAndBackInSightItHearsAgain() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { heard.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        checkNotNull(controller) { "Expected controller to be non-null" }.pause().stop()
        heard.complete(sung(SHIFT_MS))
        composeRule.settle(checkNotNull(controller) { "Expected controller to be non-null" }.get())
        assertFalse(model().uiState.lyricsSynced)
        singing.answer = { sung(SHIFT_MS) }
        checkNotNull(controller) { "Expected controller to be non-null" }.start().resume()
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(2, singing.hears)
    }

    @Test
    fun heardWhileShazamLearnsItsGap() {
        // Timed for the recording playing, with Shazam's gap not known yet: Shazam's place says nothing
        // of where the words are sung, so the singing is heard meanwhile, as the same sound is shared.
        lyricsTimedFor(60)
        val shazam = FakeHearing()
        MainActivity.hearingFactory = { shazam }
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(durationMs = 60_000)
        waitUntil { shazam.listens == 1 }
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(1, singing.hears)
        shazam.next.trySend(Heard.Failed(AppError.MICROPHONE))
    }

    @Test
    fun notWhileShazamFindsTheLead() {
        // Timed for another release of the song: Shazam tells how far off it is first.
        lyricsTimedFor(90)
        val shazam = FakeHearing()
        MainActivity.hearingFactory = { shazam }
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(durationMs = 60_000)
        waitUntil { shazam.listens == 1 }
        passes(5_000)
        composeRule.waitForIdle()
        assertEquals(0, singing.hears)
        shazam.next.trySend(Heard.Failed(AppError.MICROPHONE))
    }

    @Test
    fun listenedAlongByHandTheSingingIsHeardOnceShazamFindsTheLead() {
        // Timed for another release of the song: Shazam tells how far off it is first, and listens on after, as asked.
        val times = listOf(20, 23, 26, 29, 32, 35)
        lyricsTimedFor(90, times)
        val shazam = FakeHearing()
        MainActivity.hearingFactory = { shazam }
        singing.answer = { sungAt(times, times.map { 1_000L }) }
        openLyrics()
        composeRule.runOnIdle { model().listenAlong() }
        plays(durationMs = 60_000)
        // Three hearings five seconds apart, each with the words two seconds ahead of the app.
        for (index in 1..3) {
            waitUntil { shazam.listens == index }
            val now = SystemClock.elapsedRealtime()
            shazam.next.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, checkNotNull(playback.playing.value) { "Expected playback.playing.value to be non-null" }.clock.positionAt(now) + 2_000, now, "reference"))
            passes(5_000)
        }
        // On to where the words are sung.
        passes(5_000)
        waitUntil { singing.hears == 1 }
        assertTrue(model().uiState.listeningAlong)
        shazam.next.trySend(Heard.Failed(AppError.MICROPHONE))
    }

    @Test
    fun aVideoShazamCantLineUpIsHeardSoItsLinesLight() {
        val shazam = FakeHearing()
        MainActivity.hearingFactory = { shazam }
        singing.answer = { sung(SHIFT_MS) }
        openLyrics()
        plays(video = true)
        // As a sped-up upload of a longer release is: Shazam never hears it anywhere a video could be.
        repeat(6) { shazam.next.trySend(Heard.Nothing) }
        waitUntil { singing.hears > 0 }
        waitUntil { model().uiState.following?.timingKnown == true }
        assertEquals(SHIFT_MS, firstLineMs())
    }

    @Test
    fun onlyAPhoneWithMemoryToSpareHearsTheSinging() {
        fun withMemory(bytes: Long): SingingHearing? {
            val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = bytes }
            shadowOf(app.getSystemService(android.app.ActivityManager::class.java)).setMemoryInfo(memory)
            return realSinging(app, fake.client())
        }
        // A TV's 2 GB would push the music app out.
        assertEquals(null, withMemory(2L * 1024 * 1024 * 1024))
        assertTrue(withMemory(3L * 1024 * 1024 * 1024) is SingingListener)
    }

    @Test
    fun whatsHeardIsKeptOnlyWhileTimingIsLogged() {
        val memory = android.app.ActivityManager.MemoryInfo().apply { totalMem = 4L * 1024 * 1024 * 1024 }
        shadowOf(app.getSystemService(android.app.ActivityManager::class.java)).setMemoryInfo(memory)
        // A model on the phone, though not one that loads here, and a song that's loud enough to hear.
        val whisperDir = File(app.noBackupFilesDir, "whisper").apply { mkdirs() }
        File(whisperDir, WhisperModel.URL.substringAfterLast('/')).writeBytes(byteArrayOf(1))
        val cleanSound = MainActivity.cleanSoundFactory
        MainActivity.cleanSoundFactory = {
            Microphone {
                object : Recording {
                    override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
                        buffer.fill(1_000, offset, offset + count)
                        return count
                    }
                    override fun close() = Unit
                }
            }
        }
        fun kept() = app.cacheDir.listFiles { file -> file.name.startsWith("heard-") }.orEmpty().onEach { it.delete() }.size
        fun hears() = kotlinx.coroutines.runBlocking { realSinging(app, fake.client())?.hear(null, null) }
        try {
            kept()
            hears()
            assertEquals(0, kept())
            ShadowLog.setLoggable(TIMING_LOG, Log.DEBUG)
            hears()
            assertEquals(1, kept())
        } finally {
            MainActivity.cleanSoundFactory = cleanSound
            whisperDir.deleteRecursively()
        }
    }

    /** Words heard, none of them sung: the sound the model tells of, as it does for music alone. */
    private fun musicAlone() = Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("[MUSIC]", 380)))

    /**
     * What's heard from [songMs] on in the song: the first word of each line, the lines [sungAtMs]
     * (by index, where in the song) as whisper.cpp hears them, a little late. Too few words for a
     * line to be placed by them, but enough lines to tell how far off the words are as a whole.
     */
    private fun heardFirstWords(songMs: Long, sungAtMs: Map<Int, Long>) =
        Sung(startedAt + songMs - startedFromMs, sungAtMs.map { (line, at) -> HeardWord(lines[line].substringBefore(' '), at + SungAlignment.HEARD_LATE_MS - songMs) })

    @Test
    fun singingFoundBeforeIsntDoubtedByWhatsHeardAfter() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.answer = { if (singing.hears == 1) sungAt(times, times.map { 1_000L }) else if (singing.hears < 4) musicAlone() else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        // Music alone for a while, as in a break: the words were sung where they're timed, as were found.
        passes(30_000)
        waitUntil { singing.hears == 2 }
        passes(20_000)
        waitUntil { singing.hears == 3 }
        passes(20_000)
        waitUntil { singing.hears == 4 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceThatMatchesNothingIsntSingingFoundSoMusicAloneAfterDoubtsTheTiming() {
        // Not the words of the song, or not made out, but sung where they should be: nothing's doubted yet.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.answer = { if (singing.hears == 1) Sung(startedAt, listOf(HeardWord("la", 1_000))) else if (singing.hears == 2) musicAlone() else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        // Then none's heard where the words are timed, and the singing has still not been found.
        passes(20_000)
        waitUntil { singing.hears == 2 }
        passes(20_000)
        waitUntil { singing.hears == 3 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceHeardLaterWhereTheWordsAreTimedLightsThemAgainThoughNoneOfItsWordsAreMadeOut() {
        // The first while heard as music alone though it's sung, as the speech model sometimes hears it:
        // the timing's doubted. Then a voice where the words are timed says they're not timed into an intro.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceInTheFirstSecondsOfALaterWhileLightsTheLinesAgainBeforeTheRestOfItIsHeard() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        // Only the first while's first seconds are heard again, as only they doubt the words.
        assertEquals(1, singing.agains)
        rest.complete(null)
    }

    @Test
    fun aVoiceDeepInsideAnInstrumentalBreakDoesNotLiftTimingDoubt() {
        // As on Bizarre Love Triangle (Issues #581, #725): once timing is doubted, an unmatched voice heard more than
        // MAX_SHIFT_MS before the next timed line must not re-enable the unshifted sheet.
        val times = listOf(2, 5, 8, 50, 53, 56)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceAfterAllTimedLinesDoesNotLiftTimingDoubt() {
        val times = listOf(2, 5, 8, 11, 14, 17)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceExactlyMaxShiftBeforeTheNextLineStillLiftsTimingDoubt() {
        // Boundary check: next.timeMs - voiceAt == MAX_SHIFT_MS lifts doubt; MAX_SHIFT_MS + 1 does not.
        val times = listOf(2, 5, 8, 32, 35, 38)
        lyricsTimedFor(null, times)
        val rest = CompletableDeferred<Sung?>()
        // At voiceAt = 22_000 ms (startedAt + 20_500 + 1_500), next line 32_000 ms is exactly MAX_SHIFT_MS (10_000 ms) ahead.
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(startedAt + 20_500, listOf(HeardWord("la", 1_500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        rest.complete(null)
    }

    @Test
    fun aVoiceAtAWhileStartingExactlyOnATimedLineLiftsTimingDoubt() {
        // Boundary check: a line starting at exact `start` (timeMs == start) counts as the next line in voiceNearLine.
        lyricsTimedFor(null, timesMs = listOf(2_000L, 5_000L, 8_000L, 20_500L, 50_000L, 53_000L))
        val rest = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(startedAt + 20_500, listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else rest.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        rest.complete(null)
    }

    @Test
    fun aWholeWhileWithMusicAloneAfterEarlyInstrumentalVoiceKeepsTimingDoubted() {
        // Early 8 s hears an unmatched voice inside a long break (voiced = true, doubt stays), then whole 20 s hears music alone (voiceAtMs == null).
        val times = listOf(2, 5, 8, 50, 53, 56)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(SystemClock.elapsedRealtime(), listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) musicAlone() else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aBlankPauseLineInsideAnInstrumentalBreakDoesNotLiftTimingDoubt() {
        // A blank pause line timed during a break (25 s) ahead of the next sung line (50 s) must be skipped by voiceNearLine.
        lines = lines.take(3) + "" + lines.drop(3)
        lyricsTimedFor(null, listOf(2, 5, 8, 25, 50, 53, 56))
        val last = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) musicAlone() else Sung(startedAt + 20_500, listOf(HeardWord("la", 500))) }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(startedAt + 20_500, listOf(HeardWord("la", 500))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceLongAfterALineAtWhileStartDoesNotLiftTimingDoubt() {
        // Music alone in early 8 s of While 2, then an unmatched voice 19 s after the line at 20.5 s
        // (voiceAt = 39.5 s, far past 20.5 s and 41 s before 80.5 s) must not lift timing doubt.
        lyricsTimedFor(null, timesMs = listOf(2_000L, 5_000L, 8_000L, 20_500L, 80_500L, 83_500L))
        val last = CompletableDeferred<Sung?>()
        singing.early = { musicAlone() }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(startedAt + 20_500, listOf(HeardWord("la", 19_000))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun aVoiceFarAfterTheFirstLineOfAWhileStillLiftsTimingDoubtNearALaterLine() {
        // Same 19 s voice after the 20.5 s line, but with a later line at 35 s (4.5 s away): within MAX_SHIFT_MS, so doubt lifts.
        lyricsTimedFor(null, timesMs = listOf(2_000L, 5_000L, 8_000L, 20_500L, 35_000L, 80_500L))
        val last = CompletableDeferred<Sung?>()
        singing.early = { musicAlone() }
        singing.answer = { if (singing.hears == 1) musicAlone() else if (singing.hears == 2) Sung(startedAt + 20_500, listOf(HeardWord("la", 19_000))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 && model().uiState.following?.timingKnown == false }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    @Test
    fun laterWhilesFirstSecondsHeardAsMusicAloneArentHeardAgain() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        val last = CompletableDeferred<Sung?>()
        singing.early = { if (singing.hears == 1) sungAt(times, times.map { 1_000L }, SingingListener.FIRST_SECONDS) else musicAlone() }
        singing.answer = { if (singing.hears == 1) Sung(startedAt, listOf(HeardWord("la", 1_000))) else last.await() }
        openLyrics()
        plays()
        passes(500)
        waitUntil { singing.hears == 1 }
        passes(20_000)
        waitUntil { singing.hears == 2 }
        composeRule.waitForIdle()
        assertEquals(0, singing.agains)
        assertTrue(checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown)
        last.complete(null)
    }

    /** Sung the first seconds of lines timed at 0, 3, 6, ... seconds, with a voice [voiceMs] into them, told as soon as it's heard. */
    private fun voiceHeardAt(voiceMs: Long): Boolean {
        val rest = CompletableDeferred<Sung?>()
        singing.early = { Sung(startedAt, listOf(HeardWord("la", voiceMs))) }
        singing.answer = { rest.await() }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        composeRule.waitForIdle()
        return checkNotNull(model().uiState.following) { "Expected model().uiState.following to be non-null" }.timingKnown.also { rest.complete(null) }
    }

    @Test
    fun aVoiceBeforeTheThirdLineIsSungIsInTime() {
        // As the third line, at 6 seconds, starts: the voice is there.
        assertTrue(voiceHeardAt(6_000))
    }

    @Test
    fun aVoiceAfterTheThirdLineIsSungDoubtsTheTimingCountingTheLineSungAsHeardStarts() {
        // The line timed where it's heard from counts, so the third is the one at 6 seconds, not 9.
        assertFalse(voiceHeardAt(7_000))
    }

    @Test
    fun wordsOneHundredAndFiftyMillisecondsOffMoveEvenWhenNoLineIsHeardWordAfterWord() {
        // The second word of each line isn't heard: no line is told by a pair of words, so each is as far off as the whole.
        singing.answer = {
            Sung(startedAt, lines.flatMapIndexed { index, line ->
                line.split(' ').mapIndexed { word, text -> HeardWord(text, index * 3_000L + 150 + SungAlignment.HEARD_LATE_MS + word * 300L) }.filterIndexed { word, _ -> word != 1 }
            })
        }
        openLyrics()
        plays()
        waitUntil { model().uiState.lyricsSynced }
        assertEquals(150L, firstLineMs())
    }

    @Test
    fun linesHeardOnTheirOwnAreShownThereThisTimeOnly() {
        // A second off as a whole, one line a little later, one a little sooner.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, listOf(1_000L, 1_300L, 700L, 1_000L, 1_000L, 1_000L)) }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 8_700L }
        assertEquals(listOf(3_000L, 6_300L, 8_700L), model().uiState.lyricLines.take(3).map { it.timeMs })
    }

    /** The lines shown once a second hearing tells the first words of the last three, sung [offMs] later than timed; the first three were heard a second late. */
    private fun linesAfterOnlyFirstWordsAreHeard(offMs: Long): List<Long> {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        // Heard from a second and a half before the fourth, which the first hearing says is at 31 seconds.
        singing.answer = {
            if (singing.hears == 1) sungAt(times, listOf(1_000L, 1_000L, 1_000L, 0L, 0L, 0L))
            else heardFirstWords(29_500, (3..5).associateWith { times[it] * 1_000L + offMs })
        }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 9_000L }
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs != 31_000L }
        return model().uiState.lyricLines.map { it.timeMs }
    }

    @Test
    fun linesHeardOnlyByTheirFirstWordsAreAsFarOffAsTheFirstOfThem() {
        // Two and a half seconds late, a second and a half more than where they were put: the fourth line is the first to be heard.
        // Two seconds more would be words off, which one while alone doesn't move (pickedUpPartwayOneWhileHeardFarOffAfterLinesHeardNearDoesntMoveThem).
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 32_500L, 35_500L, 38_500L), linesAfterOnlyFirstWordsAreHeard(2_500))
    }

    @Test
    fun aLineSungAsTheHearingStartsIsTheFirstHeardOnlyByItsFirstWord() {
        // Sung as it starts, a second and a half before where the fourth was put, so it's the first heard.
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 29_500L, 32_500L, 35_500L), linesAfterOnlyFirstWordsAreHeard(-500))
    }

    @Test
    fun linesHeardOnlyByTheirFirstWordsMoveFromTheFirstLineSungSinceHearingStarted() {
        // A seventh line, so three are heard after one sung just before the second hearing starts.
        lines = lines + "Shadows fall away"
        val times = listOf(2, 5, 8, 30, 33, 36, 39)
        lyricsTimedFor(null, times)
        // The first three heard a second late; the second hearing, from 29.5 s, tells only the first words of the last three,
        // 1.8 s sooner than they're shown. The fourth, shown at 31 s, was sung at 29.2 s, before it: the fifth is the first heard.
        singing.answer = {
            if (singing.hears == 1) sungAt(times, times.map { 1_000L })
            else heardFirstWords(29_500, (4..6).associateWith { times[it] * 1_000L - 800 })
        }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 9_000L }
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[4].timeMs != 34_000L }
        // The fifth is where it's sung, and those between it and the third stretch to meet it.
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 29_416L, 32_200L, 35_200L, 38_200L), model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun hearingStartsNowWhereALineJustPastIsTheFirstOfThoseLeftToHear() {
        // At 1.5 seconds in, the line at 0 is just as far past as hearing starts before a line, so the first words are heard now,
        // not from before the line at 4. A clock that barely moves, so where it is stays put.
        lyricsTimedFor(null, listOf(0, 4, 5, 6, 7, 30))
        openLyrics()
        plays(positionMs = 1_500, speed = 0.001f)
        waitUntil { singing.hears == 1 }
    }

    @Test
    fun startedAgainTheLinesHeardThisTimeAreShownAsTimedAtOnce() {
        val heard = CompletableDeferred<Sung?>()
        singing.answer = { if (singing.hears == 1) sung(SHIFT_MS) else heard.await() }
        openLyrics()
        plays(positionMs = 3_000)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[2].timeMs == 6_000 + SHIFT_MS }
        // The app says it's at the start, which is sure, so what was heard this time is gone while it's heard for good.
        plays(positionMs = 100)
        waitUntil { singing.hears == 2 }
        assertEquals(6_000L, model().uiState.lyricLines[2].timeMs)
        heard.complete(null)
    }

    @Test
    fun theLinesHeardThisTimeAreNotKeptWithTheWords() {
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, times.map { 1_000L }) }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[0].timeMs == 3_000L }
        // Closed and opened again, they're as timed till they're heard again.
        singing.answer = { CompletableDeferred<Sung?>().await() }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        assertEquals(times.map { it * 1_000L }, model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun theLinesHeardThisTimeAreForgottenWhenTheWordsAreLeft() {
        // Two hearings of a song in another take: lines at a second off, and then at two and a half.
        val times = listOf(2, 5, 8, 30, 33, 36)
        lyricsTimedFor(null, times)
        singing.answer = { sungAt(times, listOf(1_000L, 1_000L, 1_000L, 2_500L, 2_500L, 2_500L)) }
        openLyrics()
        plays(positionMs = 1_800)
        waitUntil { singing.hears == 1 && model().uiState.lyricLines[3].timeMs == 31_000L }
        passes(30_000)
        waitUntil { singing.hears == 2 && model().uiState.lyricLines[3].timeMs == 32_500L }
        // Opened again and heard on its first lines only, the rest is no longer where it was heard the other time.
        composeRule.runOnIdle { model().dismissLyrics() }
        val heard = singing.hears
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricLines.size == lines.size }
        plays(positionMs = 1_800)
        waitUntil { singing.hears > heard && model().uiState.lyricLines[3].timeMs == 31_000L }
        assertEquals(listOf(3_000L, 6_000L, 9_000L, 31_000L, 34_000L, 37_000L), model().uiState.lyricLines.map { it.timeMs })
    }

    @Test
    fun theReadingsOnOpenLyricsChangeWhenTheSameWindowHearsAnotherReading() {
        lines = listOf("明日を待つ", "夜空の星を数える", "明るい朝が来た", "静かな川を渡る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = 40, times = times)
        singing.answer = { sungAt(times, List(times.size) { 700L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (silence || "あすを待つ" !in it) -35f else -10f }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        composeRule.waitForIdle()
        plays(positionMs = 2_000, durationMs = 40_000)
        waitUntil {
            model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD)
        }
        composeRule.onNodeWithText("明日を待つ", substring = true).assertExists()
        singing.score = null
        composeRule.runOnIdle { model().dismissLyrics() }
        // The finished sheet keeps the dictionary reading. Its separate hearing can be withdrawn later.
        val disk = File(app.cacheDir, "kept_words.json")
        val entries = org.json.JSONArray(disk.readText())
        val kept = (0 until entries.length()).mapNotNull { KeptWords.from(entries.getJSONArray(it).getString(1)) }
            .single { it.learning.lines.firstOrNull()?.parts?.firstOrNull()?.text == "明日" }
        assertEquals(Ruby("明日", "あした"), kept.learning.lines.first().parts.first())
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil {
            model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD)
        }
    }

    @Test
    fun theWindowThatMovesALineInsideTheRecordingCanAlsoCorrectItsReading() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("古い箱を開ける", "机の上の時計", "乾いた紙を折る", "明日の予定", "白い窓を閉める", "新しい鍵を作る")
        val times = listOf(3, 6, 9, 18, 22, 27)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { -1_511L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -10f else -30f }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.getOrNull(3)?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { model().uiState.lyricLines[3].timeMs == 16_489L }
        composeRule.waitForIdle()
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines[3].parts.first())
    }

    @Test
    fun aMatchTwoSecondsAwayDoesNotScoreReadings() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = 40, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 2_000L }) }
        var batches = 0
        singing.score = ReadingScorer { _, _, _ -> batches++; false }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000, durationMs = 40_000)
        waitUntil { "sung 2000 off" in TimingLog.lastMinute() }
        assertEquals(0, batches)
    }

    @Test
    fun atHalfSpeedASecondWindowHearsTheLinesThatDidNotFitInTheFirst() {
        val times = listOf(2, 5, 8, 14, 17, 20)
        val heard = mutableListOf<Pair<Long, List<Int>>>()
        lyricsTimedFor(seconds = null, times = times)
        singing.answer = {
            val started = SystemClock.elapsedRealtime()
            val from = checkNotNull(playback.playing.value).clock.positionAt(started)
            val inside = times.indices.filter { times[it] * 1_000L in from until from + 10_000L }
            heard += from to inside
            Sung(started, inside.flatMap { line ->
                lines[line].split(' ').mapIndexed { word, text ->
                    HeardWord(text, 2 * (times[line] * 1_000L + SungAlignment.HEARD_LATE_MS - from) + word * 600L)
                }
            })
        }
        openLyrics()
        plays(speed = 0.5f)
        passes(2_000)
        waitUntil { "clock sure true" in TimingLog.lastMinute() && singing.hears == 1 }
        passes(30_000)
        val (from, ending) = heard.drop(1).firstOrNull { it.second.contains(5) } ?: error("No recording reached the ending at half speed: $heard")
        assertTrue("The ending was not heard together at half speed: $heard", ending.containsAll(listOf(4, 5)))
        assertTrue(from in 10_001L..17_000L)
    }

    @Test
    fun correctedEndOutsideTheCaptureDoesNotScoreTheLine() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("古い箱を開ける", "机の上の時計", "乾いた紙を折る", "白い窓を閉める", "新しい鍵を作る", "明日の予定", "花を持って帰る")
        val times = listOf(2, 4, 6, 8, 10, 15, 19)
        val split = lines.map { listOf(it.take(2), it.drop(2)) }
        val stamped = split.zip(times) { parts, at -> "<00:%02d.00>%s<00:%02d.30>%s".format(at, parts[0], at, parts[1]) }
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true, lrcLines = stamped)
        singing.answer = {
            val now = SystemClock.elapsedRealtime()
            val from = now - startedAt + startedFromMs
            Sung(now, split.flatMapIndexed { i, parts ->
                val at = times[i] * 1_000L + (if (i >= 5) 900 else 0) - from
                parts.mapIndexed { j, text -> HeardWord(text, at + SungAlignment.HEARD_LATE_MS + j * 300L) }
            })
        }
        val audio = mutableListOf<String>()
        singing.score = readingScorer { texts, silence ->
            if (!silence) audio += texts
            texts.map { if (!silence && "あすの予定" in it) -5f else -30f }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.getOrNull(5)?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 500)
        passes(500)
        waitUntil { model().uiState.lyricLines[5].timeMs == 15_900L && model().uiState.lyricLines[6].timeMs == 19_900L }
        composeRule.waitForIdle()
        assertTrue("The corrected end must not be scored", audio.none { "あすの予定" in it })
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines[5].parts.first())
    }

    @Test
    fun anotherPlaybackSessionAtTheSamePositionCannotPublishTheReading() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val decoding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var audio = 0
        singing.score = ReadingScorer { texts, silence, received ->
            if (!silence) { audio++; decoding.complete(Unit); release.await() }
            for (text in texts) received(text, if (!silence && "あすの予定" in text) -5f else -30f)
            true
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000, appPackage = "com.google.android.apps.youtube.music", session = 10)
        waitUntil { decoding.isCompleted }
        val before = singing.hears
        val position = checkNotNull(playback.playing.value).clock.positionAt(SystemClock.elapsedRealtime())
        plays(positionMs = position, appPackage = "com.spotify.music", session = 11)
        release.complete(Unit)
        composeRule.waitForIdle()
        assertTrue(singing.hears > before)
        assertEquals(1, audio)
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun aDifferentTakeCannotGiveTheSheetItsFirstReading() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        val firstApp = "com.google.android.apps.youtube.music"
        val nextApp = "com.spotify.music"
        val first = MusicMetadata("Demo", "Band", lengthMs = 40_000, recordingId = "$firstApp:take-a")
        val next = first.copy(recordingId = "$nextApp:take-b")
        playback.onThePhone = Heard.Song(first, appleMusicId = null, app = firstApp)
        playback.playing.value = Following(
            PlaybackClock(2_000, SystemClock.elapsedRealtime()), firstApp, canSeek = true,
            appPackage = firstApp, session = 10, recording = first.recordingId,
        )
        val firstWindow = CompletableDeferred<Unit>()
        var beforeHandoff = true
        singing.answer = {
            if (beforeHandoff) {
                firstWindow.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            sungAt(times, List(times.size) { 0L })
        }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -5f else -30f }.toFloatArray()
        }
        openLyrics()
        waitUntil { firstWindow.isCompleted && model().uiState.learning.lines.isNotEmpty() }
        assertEquals(first.recordingId, model().uiState.lyricsFor?.recordingId)
        beforeHandoff = false
        playback.onThePhone = Heard.Song(next, appleMusicId = null, app = nextApp)
        plays(positionMs = 2_000, appPackage = nextApp, session = 11, recordingId = next.recordingId)
        waitUntil { singing.hears >= 2 }
        composeRule.waitForIdle()
        assertEquals(first.recordingId, model().uiState.lyricsFor?.recordingId)
        assertEquals(emptyList<Boolean>(), singing.scoreOffers)
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
        playback.onThePhone = Heard.Song(first, appleMusicId = null, app = firstApp)
        plays(positionMs = 2_000, appPackage = firstApp, session = 10, recordingId = first.recordingId)
        waitUntil { model().uiState.learning.lines.first().parts.first().by == Reader.HEARD }
        assertEquals(listOf(true), singing.scoreOffers)
    }

    @Test
    fun aSavedRepeatTakesItsOwnReadingAndTiming() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "明日の予定", "乾いた紙を折る", "白い窓を閉める")
        val times = listOf(3, 6, 9, 30, 33, 36)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -5f else -30f }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        composeRule.runOnIdle { model().toggleSavedLine(3) }
        assertEquals(30_000L, model().uiState.savedLines.single().startMs)
        plays(positionMs = 28_800)
        waitUntil { model().uiState.learning.lines[3].parts.first().by == Reader.HEARD }
        composeRule.waitForIdle()
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines[0].parts.first())
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.savedLines.single().ruby?.first())
        composeRule.runOnIdle { model().nudgeSync(500) }
        assertEquals(30_500L, model().uiState.savedLines.single().startMs)
    }

    @Test
    fun retimingKeepsTheSavedOccurrenceOfARepeatedLine() {
        lines = listOf("The first morning", "Set a new clock", "Walk by the river", "The first morning")
        lyricsTimedFor(seconds = null, times = listOf(3, 6, 9, 30))
        openLyrics()
        composeRule.runOnIdle { model().toggleSavedLine(3); model().nudgeSync(20_000) }
        // The saved start is now closer to the first shifted repeat. The card still belongs to the second.
        assertEquals(50_000L, model().uiState.savedLines.single().startMs)
    }

    @Test
    fun aCardFromTheFirstRepeatKeepsItsZeroBasedPosition() {
        lines = listOf("The first morning", "Set a new clock", "Walk by the river", "The first morning")
        lyricsTimedFor(seconds = null, times = listOf(3, 6, 9, 30))
        openLyrics()
        composeRule.runOnIdle { model().toggleSavedLine(0) }
        val card = SavedLinesStore(prefs()).load().single()
        assertEquals(0, card.repeat?.index)
        assertEquals(2, card.repeat?.count)
        assertEquals(3_000L, card.startMs)
    }

    @Test
    fun aLegacyCardUsesDistanceFromItsOriginalTimeWhenRetimed() {
        lines = listOf("The first morning", "Set a new clock", "Walk by the river", "The first morning")
        lyricsTimedFor(seconds = null, times = listOf(3, 5, 7, 9))
        openLyrics()
        val legacy = SavedLine(lines.first(), title = "Demo", artist = "Band", startMs = 4_000, endMs = 5_000)
        composeRule.runOnIdle {
            model().keepAgain(listOf(legacy))
            assertNull(model().uiState.savedLines.single().repeat)
            model().nudgeSync(500)
        }
        val card = SavedLinesStore(prefs()).load().single()
        assertEquals(3_500L, card.startMs)
        assertEquals(0, card.repeat?.index)
    }

    @Test
    fun pausingDuringTheLastBatchLetsTheReadingRetryOnReplay() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val started = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { _, _, _ -> started.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 500)
        passes(2_000)
        waitUntil { started.isCompleted && prefs().contains("sung_heard") }
        plays(positionMs = 10_000, playing = false)
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -5f else -30f }.toFloatArray()
        }
        plays(positionMs = 500)
        passes(2_000)
        waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あす", Reader.HEARD) }
    }

    @Test
    fun aWindowWithAnUnusableCandidateCanRetryAfterTimingIsKept() = unusableScoresCanRetry(allUnusable = false)

    @Test
    fun aWindowWithOnlyUnusableScoresLeavesTheDictionaryAndRetries() = unusableScoresCanRetry(allUnusable = true)

    private fun unusableScoresCanRetry(allUnusable: Boolean) {
        MainActivity.uniDicFactory = { _, _ -> null }
        // End the last kanji line inside the recording so a finite replay can finish the whole sheet.
        lines = listOf("明日の予定", "身体を休める", "机の上の時計", "乾いた紙を折る", "またあした")
        val times = listOf(3, 6, 9, 12, 15)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val badScore = CompletableDeferred<Unit>()
        val referenceScored = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { texts, silence, received ->
            for (text in texts) {
                val unusable = !silence && (allUnusable || "あすの予定" in text || "あしたの予定" in text)
                received(text, if (unusable) Float.NaN else -30f)
                if (unusable && "あすの予定" in text) badScore.complete(Unit)
            }
            if (silence) referenceScored.complete(Unit)
            true
        }
        openLyrics()
        // Even an empty UtaTen answer shows the readings again and can start another hearing.
        waitUntil { model().wordsReadyToKeep() }
        assertTrue(fake.requestedUrls.any { it.startsWith(SungReadings.SEARCH_URL) })
        val dictionary = Ruby("明日", "あした")
        assertEquals(dictionary, model().uiState.learning.lines.first().parts.first())

        fun report(positionMs: Long, playing: Boolean = true) {
            plays(positionMs, playing)
            // The app must receive the start within 1.5 s and the pause before the replay.
            val clock = checkNotNull(playback.playing.value).clock
            waitUntil { model().uiState.following?.clock == clock }
        }

        report(500)
        passes(2_000)
        // The decoder is released after the app has processed both batches.
        waitUntil { singing.readingOffers.firstOrNull()?.closes == 1 }
        assertTrue(badScore.isCompleted)
        assertTrue(referenceScored.isCompleted)
        assertEquals(listOf(true), singing.scoreOffers)
        assertTrue(prefs().contains("sung_heard"))
        assertFalse(prefs().contains("sung_readings_scored"))
        assertEquals(dictionary, model().uiState.learning.lines.first().parts.first())
        report(10_000, playing = false)
        val retry = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { texts, silence, received ->
            if (!silence && texts.any { "あすの予定" in it }) {
                retry.complete(Unit)
                release.await()
            }
            for (text in texts) received(text, if (!silence && "あすの予定" in text) -5f else -30f)
            true
        }
        try {
            report(500)
            passes(2_000)
            waitUntil { retry.isCompleted }
            assertEquals(dictionary, model().uiState.learning.lines.first().parts.first())
            assertFalse(prefs().contains("sung_readings_scored"))
        } finally {
            release.complete(Unit)
        }
        waitUntil { prefs().contains("sung_readings_scored") }
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
        assertEquals(2, singing.hears)
        assertEquals(listOf(true, true), singing.scoreOffers)
        assertEquals(listOf(1, 1), singing.readingOffers.map { it.closes })
        assertEquals(0, singing.stopped)
    }

    @Test
    fun newHumanRubyLetsTheNextWindowUseTheDecoder() = humanRubyLetsTheNextWindowUseTheDecoder(beforeDecoding = false)

    @Test
    fun newHumanRubyDiscardsAWindowWaitingToDecode() = humanRubyLetsTheNextWindowUseTheDecoder(beforeDecoding = true)

    @Test
    fun newHumanRubyKeepsTheNextWindowWhileTheOldNativeCallReturns() =
        humanRubyLetsTheNextWindowUseTheDecoder(beforeDecoding = false, slowCancel = true)

    @Test
    fun leavingTheScreenBeforeDeliveryClosesTheTransferredDecoder() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        singing.beforeScore = { model().pauseFollowingNext() }
        singing.score = ReadingScorer { _, _, _ -> error("A canceled reading pass must not score") }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { singing.readingOffers.size == 1 }
        val offer = singing.readingOffers.single()
        assertEquals(ReadingOffer.STARTED, offer.outcome)
        assertEquals(0, offer.originalCalls)
        assertEquals(1, offer.closes)
    }

    private fun humanRubyLetsTheNextWindowUseTheDecoder(beforeDecoding: Boolean, slowCancel: Boolean = false) {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日を描こう", "夜空の色", "川からの声", "明日の予定", "乾いた紙を折る", "新しい鍵を作る")
        val times = listOf(3, 6, 9, 25, 28, 31)
        lyricsTimedFor(seconds = null, times = times)
        val original = fake.handler
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            when {
                request.url.host != "utaten.com" -> original(request)
                request.url.encodedPath == "/search" -> FakeSpotify.html(request,
                    """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                else -> {
                    requested.countDown()
                    release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    val day = """<span class="ruby"><span class="rb">明日</span><span class="rt">みょうにち</span></span>"""
                    val sky = """<span class="ruby"><span class="rb">夜空</span><span class="rt">よぞら</span></span>"""
                    FakeSpotify.html(request, """<div class="hiragana">${day}を描こう<br />${sky}の色<br /></div>""")
                }
            }
        }
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val decoding = CompletableDeferred<Unit>()
        val oldDecoder = CompletableDeferred<Unit>()
        val offerOldWindow = CompletableDeferred<Unit>()
        val nextDecoding = CompletableDeferred<Unit>()
        if (beforeDecoding) {
            singing.beforeScore = {
                if (decoding.complete(Unit)) offerOldWindow.await()
            }
        }
        singing.score = ReadingScorer { texts, silence, received ->
            if (texts.any { "を描こう" in it }) {
                decoding.complete(Unit)
                if (slowCancel) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { oldDecoder.await() }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                } else oldDecoder.await()
            }
            if (!silence && texts.any { "の予定" in it }) nextDecoding.complete(Unit)
            for (text in texts) received(text, if (!silence && "あすの予定" in text) -5f else -30f)
            true
        }
        try {
            openLyrics()
            waitUntil { requested.count == 0L && model().uiState.learning.lines.isNotEmpty() }
            plays(positionMs = 2_000)
            waitUntil { decoding.isCompleted }
            release.countDown()
            waitUntil { model().uiState.learning.lines.first().parts.first().reading == "みょうにち" }
            offerOldWindow.complete(Unit)
            passes(22_100)
            waitUntil { singing.scoreOffers.size == 2 }
            assertEquals(listOf(!beforeDecoding, true), singing.scoreOffers)
            val offers = singing.readingOffers
            assertEquals(if (beforeDecoding) ReadingOffer.DROPPED else ReadingOffer.STARTED, offers[0].outcome)
            assertEquals(if (slowCancel) ReadingOffer.QUEUED else ReadingOffer.STARTED, offers[1].outcome)
            if (slowCancel) {
                assertFalse(nextDecoding.isCompleted)
                assertEquals(1, offers[1].closes)
                oldDecoder.complete(Unit)
            }
            waitUntil { model().uiState.learning.lines[3].parts.first() == Ruby("明日", "あす", Reader.HEARD) }
            assertEquals(if (beforeDecoding) 0 else 1, singing.stopped)
            assertEquals(if (slowCancel) 0 else 1, offers[1].originalCalls)
            assertEquals(if (slowCancel) 1 else 0, offers[1].queuedCalls)
            waitUntil { offers.all { it.closes == 1 } }
        } finally {
            release.countDown()
            offerOldWindow.complete(Unit)
            oldDecoder.complete(Unit)
        }
    }

    @Test
    fun wordsLinedUpBeforeReadingsWereOnCanStillHearTheirReading() {
        MainActivity.uniDicFactory = { _, _ -> null }
        prefs().edit().putBoolean("lyrics_readings", false).commit()
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "身体を休める", "花を持って帰る", "白い窓を閉める")
        val times = listOf(1, 4, 7, 23, 26, 28)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        openLyrics()
        plays(positionMs = 0)
        passes(2_000)
        passes(22_100)
        waitUntil { prefs().contains("sung_heard") }
        val placed = model().uiState.lyricLines
        singing.answer = { sungAt(times, List(times.size) { 300L }) }
        val decoding = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { texts, silence, received ->
            if (!silence && texts.any { "あすの予定" in it }) {
                decoding.complete(Unit)
                held.await()
            }
            for (text in texts) received(text, if (!silence && "あすの予定" in text) -5f else -30f)
            true
        }
        plays(positionMs = 10_000, playing = false)
        // The existing start is 500 ms inside the audio, the heard start 800 ms. No new player
        // update arrives after the first local reading plan is ready.
        plays(positionMs = 500)
        composeRule.runOnIdle { model().setReadings(true) }
        passes(2_000)
        try {
            waitUntil { decoding.isCompleted }
            passes(22_100)
            waitUntil { singing.scoreOffers.size == 2 }
        } finally {
            held.complete(Unit)
        }
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) }
        assertEquals(placed, model().uiState.lyricLines)
        waitUntil { prefs().contains("sung_readings_scored") }
        plays(positionMs = 9_000, playing = false)
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) }
        val finished = singing.hears
        plays(positionMs = 500)
        passes(2_000)
        assertEquals(finished, singing.hears)
    }

    @Test
    fun aReadingOnlyPassStillStartsJustBeforeTheFirstLine() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る", "花を持って帰る")
        lyricsTimedFor(null, times = listOf(20, 28, 32, 44, 50), noSungReadings = true)
        singing.answer = { Sung(SystemClock.elapsedRealtime(), emptyList()) }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        val sheet = model().uiState.lyricLines
        assertTrue(SungAlignment.canPlaceAlone(sheet.first(), sheet))
        SungStore(prefs()).save(checkNotNull(model().uiState.lyricsFor), sheet)
        plays()
        passes(18_400)
        assertEquals(0, singing.hears)
        passes(200)
        assertEquals(1, singing.hears)
        assertEquals(sheet, model().uiState.lyricLines)
    }

    @Test
    fun aReadingOnlyPassStopsAfterThreeWindowsWithNoMatch() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        lyricsTimedFor(seconds = null, times = listOf(1, 4, 7, 10), noSungReadings = true)
        singing.answer = { Sung(SystemClock.elapsedRealtime(), emptyList()) }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        val sheet = model().uiState.lyricLines
        SungStore(prefs()).save(checkNotNull(model().uiState.lyricsFor), sheet)
        plays(positionMs = 500)
        repeat(4) { passes(20_000) }
        assertEquals(3, singing.hears)
        assertEquals(sheet, model().uiState.lyricLines)
    }

    @Test
    fun replayFinishesLiningUpTheSongEvenWithReadingsOff() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る", "花を持って帰る", "白い窓を閉める")
        val times = listOf(3, 6, 9, 30, 33, 36)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 300L }) }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        composeRule.runOnIdle { model().setReadings(false) }
        plays(positionMs = 500)
        passes(1_100)
        waitUntil { singing.hears == 1 && model().uiState.lyricsSynced }
        assertFalse(prefs().contains("sung_heard"))
        plays(positionMs = 9_000, playing = false)
        plays(positionMs = 500)
        passes(1_500)
        assertEquals(2, singing.hears)
        passes(28_000)
        waitUntil { prefs().contains("sung_heard") && model().uiState.lyricsSynced }
    }

    @Test
    fun turningOffTheLastReadingLayerDuringTheIntroCancelsReadingOnlyCapture() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(10, 13, 16, 19)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        SungStore(prefs()).save(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines)
        plays(positionMs = 500)
        passes(1_000)
        composeRule.runOnIdle { model().setReadings(false) }
        passes(10_000)
        assertEquals(0, singing.hears)
        composeRule.runOnIdle { model().setReadings(true) }
        waitUntil { singing.hears > 0 }
    }

    @Test
    fun turningOffReadingsCancelsScoringWhileTheNextTimingWindowStillRuns() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "身体を休める", "花を持って帰る", "白い窓を閉める")
        val times = listOf(3, 6, 9, 25, 28, 31)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val scoring = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { _, _, _ -> scoring.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { scoring.isCompleted }
        composeRule.runOnIdle { model().setReadings(false) }
        waitUntil { singing.stopped == 1 }
        passes(22_100)
        waitUntil { singing.hears == 2 }
        assertEquals(1, singing.stopped)
    }

    @Test
    fun turningOffReadingsStopsTheDecoderAndTurningOnStartsItAgainWithoutAnotherClock() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val scoring = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { _, _, _ -> scoring.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        SungStore(prefs()).save(checkNotNull(model().uiState.lyricsFor), model().uiState.lyricLines)
        plays(positionMs = 500)
        passes(1_000)
        waitUntil { scoring.isCompleted }
        composeRule.runOnIdle { model().setReadings(false) }
        waitUntil { singing.stopped == 1 }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -5f else -30f }.toFloatArray()
        }
        composeRule.runOnIdle { model().setReadings(true) }
        waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あす", Reader.HEARD) }
        assertEquals(listOf(true, true), singing.scoreOffers)
    }

    @Test
    fun losingThePlayerCancelsItsPendingScores() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val scoring = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { _, _, _ -> scoring.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { scoring.isCompleted }
        playback.playing.value = null
        waitUntil { singing.stopped == 1 }
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun aReadingStillBeingScoredDoesNotHoldTheNextCaptureOrLoseItsReading() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "身体を休める", "花を持って帰る", "白い窓を閉める")
        val times = listOf(3, 6, 9, 25, 28, 31)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        val held = CompletableDeferred<Unit>()
        val decoding = CompletableDeferred<Unit>()
        val nextDecoding = CompletableDeferred<Unit>()
        val finishNext = CompletableDeferred<Unit>()
        var next: Sung? = null
        singing.answer = { sungAt(times, List(times.size) { 0L }).also { if (singing.hears > 1) next = it } }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        val body = model().uiState.learning.lines[3].parts.first()
        val other = if (body.reading == "からだ") "しんたい" else "からだ"
        singing.score = ReadingScorer { texts, silence, received ->
            if (!silence && texts.any { "明日の予定" in it || "あすの予定" in it }) {
                decoding.complete(Unit)
                held.await()
            }
            if (!silence && texts.any { "を休める" in it }) {
                nextDecoding.complete(Unit)
                finishNext.await()
            }
            for (text in texts) received(text, if (!silence && ("あすの予定" in text || "${other}を休める" in text)) -5f else -30f)
            true
        }
        try {
            plays(positionMs = 2_000)
            waitUntil { decoding.isCompleted }
            passes(22_100)
            waitUntil { singing.readingOffers.size == 2 }
            val heard = checkNotNull(next) { "The next capture must not wait for the reading scores" }
            assertTrue(heard.words.any { it.text == lines[3] })
            assertEquals(body, model().uiState.learning.lines[3].parts.first())
            val offers = singing.readingOffers
            assertEquals(listOf(ReadingOffer.STARTED, ReadingOffer.QUEUED), offers.map { it.outcome })
            assertEquals(listOf(0, 1), offers.map { it.closes })
            held.complete(Unit)
            waitUntil { nextDecoding.isCompleted }
            assertEquals(listOf(1, 1), offers.map { it.closes })
            assertEquals(listOf(1, 0), offers.map { it.originalCalls })
            assertEquals(listOf(0, 1), offers.map { it.queuedCalls })
            finishNext.complete(Unit)
            waitUntil { model().uiState.learning.lines[3].parts.first() == Ruby("身体", other, Reader.HEARD) }
            assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines[0].parts.first())
        } finally {
            held.complete(Unit)
            finishNext.complete(Unit)
        }
    }

    @Test
    fun aClockCorrectionKeepsTheCurrentReadingButASeekStopsIt() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        val decoding = CompletableDeferred<Unit>()
        singing.score = ReadingScorer { _, _, _ ->
            decoding.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        fun position() = checkNotNull(playback.playing.value).clock.positionAt(SystemClock.elapsedRealtime())
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { decoding.isCompleted }
        plays(positionMs = position() + MainViewModel.STEADY_CLOCK_MS)
        assertEquals(0, singing.stopped)
        plays(positionMs = position() + MainViewModel.STEADY_CLOCK_MS + 1)
        waitUntil { singing.stopped == 1 }
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun aNewReadingOfAnOfflineSongIsSavedWithItsOfflineFile() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = 40, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (!silence && "あすの予定" in it) -10f else -30f }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        composeRule.runOnIdle { model().offlineKeeping.keep() }
        waitUntil { model().uiState.keptOffline.isNotEmpty() }
        val pin = model().uiState.keptOffline.single().id
        val offline = File(app.noBackupFilesDir, "$KEPT_OFFLINE_DIR/heard_readings.json")
        plays(positionMs = 2_000, durationMs = 40_000)
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.by == Reader.HEARD }
        waitUntil {
            if (!offline.isFile) false else {
                val entries = org.json.JSONArray(offline.readText())
                (0 until entries.length()).any { i ->
                    val pins = entries.getJSONArray(i).getJSONArray(4)
                    (0 until pins.length()).any { pins.getString(it) == pin }
                }
            }
        }
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun anUnchangedHumanAnswerDoesNotThrowAwayEvidenceAlreadyHeard() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "明日の予定", "乾いた紙を折る", "新しい鍵を作る")
        val times = listOf(3, 6, 9, 30, 33, 36)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "utaten.com") {
                requested.countDown()
                release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            answer(request)
        }
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        var audio = 0
        singing.score = readingScorer { texts, silence ->
            if (!silence) audio++
            texts.map { if (!silence && "あすの予定" in it) -5f else -20f }.toFloatArray()
        }
        openLyrics()
        try {
            waitUntil { requested.count == 0L && model().uiState.learning.lines.isNotEmpty() }
            plays(positionMs = 2_000)
            waitUntil { audio == 1 }
            composeRule.waitForIdle()
            assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
        } finally {
            release.countDown()
        }
        // The save waits for the human answer. It did not add ruby or change the dictionary.
        composeRule.runOnIdle { model().keep() }
        waitUntil { File(app.cacheDir, "kept_words.json").isFile }
        plays(positionMs = 13_000, playing = false)
        val earlier = singing.hears
        plays(positionMs = 2_000)
        waitUntil { singing.hears > earlier }
        composeRule.waitForIdle()
        assertEquals(1, audio)
        assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun lyricsKeptBeforePlaybackCanHearAnotherReadingWhenReopened() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日を待つ", "夜空の星を数える", "明るい朝が来た", "静かな川を渡る")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = 40, times = times, noSungReadings = true)
        openLyrics()
        waitUntil {
            with(model().uiState) { !isLoadingLyrics && !learning.readingsUnfinished && learning.lines.isNotEmpty() }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().dismissLyrics() }
        // A reopened sheet must not need the lyrics service to make its local hearing plan.
        val asked = fake.requestedUrls.count { "lrclib.net" in it }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        assertEquals(asked, fake.requestedUrls.count { "lrclib.net" in it })
        singing.answer = { sungAt(times, List(times.size) { 700L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (silence || "あすを待つ" !in it) -35f else -10f }.toFloatArray()
        }
        plays(positionMs = 2_000, durationMs = 40_000)
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) }
    }

    @Test
    fun anUnfinishedSheetKeepsItsSavedHumanRubyBeforeTheSiteAnswersAgain() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日の予定", "古い箱を開ける", "机の上の時計", "乾いた紙を折る")
        lyricsTimedFor(seconds = 40, noSungReadings = true)
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        val song = checkNotNull(model().uiState.lyricsFor)
        val file = File(app.cacheDir, "kept_words.json")
        composeRule.runOnIdle { model().keep() }
        waitUntil { file.isFile && !model().uiState.learning.readingsUnfinished }
        checkNotNull(controller).destroyAndSettle()
        controller = null
        // These are the saved states after the site agreed with the dictionary, but another source did not finish.
        val rows = org.json.JSONArray(file.readText())
        val entry = (0 until rows.length()).map(rows::getJSONArray).single { it.getString(0) == RecordingKey.of(song) }
        val old = checkNotNull(KeptWords.from(entry.getString(1)))
        entry.put(1, old.copy(
            learning = old.learning.copy(readingsUnfinished = true),
            humanReadings = listOf(ReadingFix(0, "明日", "あした", Reader.SUNG)),
        ).json())
        file.writeText(rows.toString())
        kotlinx.coroutines.runBlocking {
            val cache = LookupCache(File(app.cacheDir, "heard_readings.json"), Dispatchers.Unconfined)
            HeardReadingStore(cache).save(song, lines, listOf(HeardReading(0, 0, "明日", "あした", "あす")))
        }
        File(app.cacheDir, "sung_readings.json").delete()
        val reply = fake.handler
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            if (request.url.host == "utaten.com") {
                asked.countDown()
                release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            reply(request)
        }
        try {
            openLyrics()
            waitUntil { asked.count == 0L && model().uiState.learning.lines.isNotEmpty() }
            assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
        } finally {
            release.countDown()
        }
        composeRule.runOnIdle { model().keep() }
        waitUntil {
            val saved = org.json.JSONArray(file.readText())
            val current = (0 until saved.length()).map(saved::getJSONArray).single { it.getString(0) == RecordingKey.of(song) }
            KeptWords.from(current.getString(1))?.learning?.readingsUnfinished == false
        }
        // The fresh search returned no page. It must not undo the human reading we already have.
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
    }

    @Test
    fun aLaterHearingWithdrawsTheReadingAndReusesSilenceForTheSamePrompt() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日を描こう", "夜空の色", "川からの声", "白い紙")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times, noSungReadings = true)
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        var later = false
        val quiet = mutableListOf<String>()
        singing.score = readingScorer { texts, silence ->
            if (silence) quiet += texts
            texts.map { text ->
                when {
                    silence -> -20f
                    !later && "あすを描こう" in text -> -5f
                    else -> -20f
                }
            }.toFloatArray()
        }
        openLyrics()
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull()?.reading == "あした" }
        plays(positionMs = 2_000)
        waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あす", Reader.HEARD) }
        plays(positionMs = 10_000, playing = false)
        later = true
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        waitUntil { model().uiState.learning.lines.firstOrNull()?.parts?.firstOrNull() == Ruby("明日", "あす", Reader.HEARD) }
        plays(positionMs = 2_000)
        waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あした") }
        assertTrue(quiet.any { "あすを描こう" in it })
        assertEquals(quiet.distinct(), quiet)
    }

    @Test
    fun laterHumanRubyReplacesAHeardReadingEvenWhenItAgreesWithTheDictionary() {
        MainActivity.uniDicFactory = { _, _ -> null }
        lines = listOf("明日を描こう", "夜空の色", "川からの声", "白い紙")
        val times = listOf(3, 6, 9, 12)
        lyricsTimedFor(seconds = null, times = times)
        val original = fake.handler
        val requested = CountDownLatch(2)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            when {
                request.url.host != "utaten.com" -> original(request)
                request.url.encodedPath == "/search" -> FakeSpotify.html(request,
                    """<p class="searchResult__title"><a href="/lyric/ab0001/">Demo</a></p></td><td class="searchResult__artist"><p><a href="/artist/1/">Band</a>""")
                else -> {
                    requested.countDown()
                    release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    val tomorrow = """<span class="ruby"><span class="rb">明日</span><span class="rt">あした</span></span>"""
                    val sky = """<span class="ruby"><span class="rb">夜空</span><span class="rt">よぞら</span></span>"""
                    FakeSpotify.html(request, """<div class="hiragana">${tomorrow}を描こう<br />${sky}の色<br /></div>""")
                }
            }
        }
        singing.answer = { sungAt(times, List(times.size) { 0L }) }
        singing.score = readingScorer { texts, silence ->
            texts.map { if (silence || "あすを描こう" !in it) -20f else -5f }.toFloatArray()
        }
        openLyrics()
        try {
            waitUntil { requested.count == 1L }
            plays(positionMs = 2_000)
            waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あす", Reader.HEARD) }
            plays(positionMs = 8_000, playing = false)
            composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
            waitUntil { requested.count == 0L }
            assertEquals(Ruby("明日", "あす", Reader.HEARD), model().uiState.learning.lines.first().parts.first())
        } finally {
            release.countDown()
        }
        waitUntil { model().uiState.learning.lines.first().parts.first() == Ruby("明日", "あした") }
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
        composeRule.waitForIdle()
        // The stored hearing still disagrees. A finished sheet keeps the human ruby that prevents it from coming back.
        assertEquals(Ruby("明日", "あした"), model().uiState.learning.lines.first().parts.first())
    }

    /** Hears what a test gives it. */
    private class FakeSinging : SingingHearing {
        val languages: MutableList<String?> = CopyOnWriteArrayList()

        @Volatile
        var answer: suspend () -> Sung? = { null }

        val hears get() = languages.size

        /** How many hearings were stopped before they were done. */
        @Volatile
        var stopped = 0

        /** Whether the speech model is missing, so nothing's heard and it's said to be missed. */
        @Volatile
        var missing = false

        /** How a fetch by hand goes: whether the model's there after. */
        @Volatile
        var fetched: suspend () -> Boolean = { false }

        @Volatile
        var fetches = 0

        /** How an automatic fetch on an unmetered network goes: whether the model's there after. */
        @Volatile
        var autoFetched: suspend () -> Boolean = { false }

        @Volatile
        var autoFetches = 0

        override val missesModel get() = missing

        @Volatile
        var noSound = false

        override val heardNoSound get() = noSound

        override suspend fun fetchModel(): Boolean {
            fetches++
            return fetched()
        }

        override suspend fun fetchModelIfAllowed(): Boolean {
            autoFetches++
            return autoFetched()
        }

        /** What the first few seconds of each hearing are told to have, when they're told. */
        @Volatile
        var early: (suspend () -> Sung?)? = null

        /** What those seconds heard again a little later have, when asked for; as the first, unless a test says. */
        @Volatile
        var again: (suspend () -> Sung?)? = null

        /** How many times the first seconds were asked to be heard again. */
        @Volatile
        var agains = 0

        /** What the view model said to each telling of the first seconds, and of them heard again: whether to hear them again. */
        val answers: MutableList<Boolean> = CopyOnWriteArrayList()

        var score: ReadingScorer? = null
        var beforeScore: (suspend () -> Unit)? = null
        val scoreOffers: MutableList<Boolean> = CopyOnWriteArrayList()
        val readingOffers: MutableList<ReadingUse> = CopyOnWriteArrayList()

        class ReadingUse {
            var outcome: ReadingOffer? = null
            var closes = 0
            var originalCalls = 0
            var queuedCalls = 0
        }

        private var hearingAt = Long.MIN_VALUE
        private var hearingsThen = 0

        override suspend fun hear(language: String?, readings: (suspend (Sung) -> ReadingWindow?)?, align: (suspend (Sung) -> AlignmentWindow?)?, first: (suspend (Sung) -> Boolean)?): Sung? {
            // The real recorder waits for sound. Catch a loop in the fake before it can run out of memory.
            val now = SystemClock.elapsedRealtime()
            if (now != hearingAt) {
                hearingAt = now
                hearingsThen = 0
            }
            check(hearingsThen++ < 32) { "Singing kept asking for the same time" }
            languages += language
            val told: (suspend (Sung) -> Boolean)? = first?.let { { sung -> it(sung).also { said -> answers += said } } }
            if (told != null && early?.invoke()?.let { told(it) } == true) {
                agains++
                // Asked to hear them yet again is asked too, which the real listener never does.
                if ((again ?: early)?.invoke()?.let { told(it) } == true) agains++
            }
            if (missing) return null
            return try {
                val sung = answer()
                val decoder = score
                val window = sung?.let { readings?.invoke(it) }
                if (sung == null || decoder == null || window == null) return sung
                val delivery = window.delivery ?: return sung.copy(readings = window.decode(decoder))
                beforeScore?.invoke()
                val decode: suspend (ReadingWindow) -> ReadingScores? = { wanted ->
                    try {
                        wanted.decode(decoder)
                    } catch (stop: kotlinx.coroutines.CancellationException) {
                        stopped++
                        throw stop
                    }
                }
                val use = ReadingUse()
                try {
                    use.outcome = delivery.start(
                        { wanted -> use.originalCalls++; decode(wanted) },
                        { use.closes++ },
                        { wanted -> use.queuedCalls++; decode(wanted) },
                    )
                } finally {
                    if (use.outcome != ReadingOffer.STARTED) use.closes++
                }
                readingOffers += use
                scoreOffers += use.outcome != ReadingOffer.DROPPED
                sung
            } catch (stop: kotlinx.coroutines.CancellationException) {
                stopped++
                throw stop
            }
        }
    }

    /** Shazam, answering what a test sends it. */
    private class FakeHearing : SongHearing {
        val next = Channel<Heard>(Channel.UNLIMITED)

        @Volatile
        var listens = 0

        override suspend fun listen(): Heard {
            listens++
            return next.receive()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SHIFT_MS = -1_300L
        const val FAR_MS = 4_000L
        /** The offer takes no tap for 500 ms from the frame it first shows, so a frame more. */
        const val OFFER_ARMED_MS = 600L
    }
}

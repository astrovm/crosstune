package com.astrovm.crosstune

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Words found with no timing, timed by the singing heard in what the phone plays. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h900dp")
class UntimedSingingTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private val playback = FakePlayback().apply { access = true }
    private val singing = FakeSinging()
    private val realSoundTap = MainActivity.soundTapFactory
    private val link = "https://music.youtube.com/watch?v=sPmul8b17AU"
    private val realSinging = MainActivity.singingFactory

    /** Six lines with no timing, sung three seconds apart from two seconds in. */
    private var lines = listOf("Sing to me tonight", "Under the yellow moon", "Every river finds the sea", "Hold the morning light", "Dancing on the water", "Never let it go")

    private var startedAt = 0L
    private var startedFromMs = 0L

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.shellFactory = { emptyList() }
        MainActivity.checksForUpdates = { false }
        MainActivity.playbackFactory = { playback }
        MainActivity.soundTapFactory = { null }
        MainActivity.lyricsBusyPauseMs = 0
        MainActivity.lookAheadLyrics = false
        MainActivity.listenAlongPauseMs = 0
        MainActivity.quietPauseMs = 0
        MainActivity.singingFactory = { _, _ -> singing }
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "en" } }
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().putBoolean("setup_complete", true)
            .putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).putBoolean("play_right_away", false).putBoolean("visuals", false).commit()
        listOf("lookups.json", "lyrics.json", "kept_words.json", "heard_untimed.json").forEach { File(app.cacheDir, it).delete() }
        untimedWords()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        // The log is one for all the tests run together: what another test noted isn't this one's.
        TimingLog.clear()
    }

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        MainActivity.httpClientFactory = ::httpClient
        MainActivity.systemDispatcher = Dispatchers.Default
        MainActivity.lookupDispatcher = Dispatchers.IO
        MainActivity.shellFactory = { listOf(ShizukuShell(), RootShell()) }
        MainActivity.checksForUpdates = ::looksForUpdates
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.soundTapFactory = realSoundTap
        MainActivity.lyricsBusyPauseMs = LYRICS_BUSY_PAUSE_MS
        MainActivity.lookAheadLyrics = true
        MainActivity.listenAlongPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.quietPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.singingFactory = realSinging
        MainActivity.lyricsLanguageFactory = null
    }

    private fun model() = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]

    private fun state() = model().uiState

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(TIMEOUT_MS, condition)

    /** LRCLIB has the six lines with no timing, for a recording [seconds] long when it says; the song's cover is [artworkUrl]. */
    private fun untimedWords(seconds: Int? = null, artworkUrl: String? = null) {
        val duration = seconds?.let { "\"duration\":$it," }.orEmpty()
        val cover = artworkUrl?.let { ",\"thumbnail_url\":\"$it\"" }.orEmpty()
        fake.handler = { request ->
            FakeSpotify.html(
                request,
                if (request.url.host == "lrclib.net") """[{"trackName":"Demo","artistName":"Band",$duration"plainLyrics":"${lines.joinToString("\\n")}"}]"""
                else """{"title":"Demo","author_name":"Band"$cover}"""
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
        waitUntil { state().lyrics.isNotEmpty() && !state().isLoadingLyrics }
    }

    /** The music app plays the song from [positionMs], or pauses there; each call is news to Crosstune. */
    private fun plays(positionMs: Long = 0, playing: Boolean = true, durationMs: Long? = SONG_MS, video: Boolean = false, speed: Float = 1f) {
        startedAt = SystemClock.elapsedRealtime()
        startedFromMs = positionMs
        playback.playing.value = Following(PlaybackClock(positionMs, startedAt, speed, playing), "YouTube Music", canSeek = true, video = video, durationMs = durationMs)
        composeRule.waitForIdle()
    }

    /** The first [count] lines heard sung, each at [lineMs], word by word as whisper.cpp hears them: a little late. */
    private fun sung(count: Int = lines.size) =
        Sung(startedAt, (0 until count).flatMap { wordsSung(it, lineMs(it)) }.map { (word, ms) -> HeardWord(word, ms - startedFromMs) }.filter { it.atMs >= 0 })

    private fun lineMs(index: Int) = 2_000L + index * 3_000L

    /** The words of line [index], sung from [startMs], each with where in the song whisper.cpp hears it: a little late. */
    private fun wordsSung(index: Int, startMs: Long): List<Pair<String, Long>> {
        var before = 0
        return lines[index].split(' ').map { word -> (word to startMs + SungTiming.HEARD_LATE_MS + before * SungTiming.LETTER_MS).also { before += word.length } }
    }

    /**
     * The song plays on as it's heard, from where [plays] put it: each while is heard from where the
     * last ended, or from when the app started playing, and the phone's clock moves on to its end.
     * What's heard is the first [words] words of each line sung in it, the lines sung where [singsAt] says.
     */
    private fun playsOn(singsAt: Map<Int, Long>, words: Int = Int.MAX_VALUE) = playsOn(singsAt.toList(), words)

    /** As [playsOn], with a line sung more than once. */
    private fun playsOn(singsAt: List<Pair<Int, Long>>, words: Int = Int.MAX_VALUE) {
        var heardTo = 0L
        singing.answer = {
            val whileMs = SingingListener.SECONDS * 1000L
            val heardAt = maxOf(startedAt, heardTo)
            heardTo = heardAt + whileMs
            val fromMs = startedFromMs + heardAt - startedAt
            ShadowSystemClock.advanceBy(Duration.ofMillis(maxOf(0L, heardTo - SystemClock.elapsedRealtime())))
            val heard = singsAt.flatMap { (index, ms) -> wordsSung(index, ms).take(words) }.filter { it.second in fromMs until fromMs + whileMs }
            Sung(heardAt, heard.map { (word, ms) -> HeardWord(word, ms - fromMs) })
        }
    }

    private fun lineStarts() = state().lyricLines.map { it.timeMs }

    private fun shows(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun keepRecordedChorus(durationMs: Long?, fresh: Boolean = false, save: Int? = null) {
        val stretches = mutableListOf<HeardStretch>()
        val recorded = mutableListOf<String>()
        checkNotNull(javaClass.getResourceAsStream("/syncreplay/wrong-chorus.tsv")).bufferedReader().useLines { rows ->
            rows.forEach { row ->
                val cells = row.split('\t')
                when (cells[0]) {
                    "L" -> recorded += cells[1]
                    "S" -> stretches += HeardStretch(cells[1].toLong(), cells[2].toLong(), emptyList())
                    "W" -> stretches[stretches.lastIndex] = stretches.last().let { it.copy(words = it.words + (cells[2] to cells[1].toLong())) }
                }
            }
        }
        lines = recorded
        untimedWords(seconds = 283)
        openLyrics()
        save?.let { composeRule.runOnIdle { model().toggleSavedLine(it) } }
        plays(durationMs = durationMs)
        val song = checkNotNull(state().lyricsFor)
        val words = state().lyrics
        waitUntil { model().wordsReadyToKeep() }
        checkNotNull(controller).destroyAndSettle()
        kotlinx.coroutines.runBlocking {
            val cache = LookupCache(File(app.cacheDir, "heard_untimed.json"), Dispatchers.Unconfined)
            HeardSongs(cache).save(song, words, stretches)
        }
        // A fresh lookup can time the saved singing before the player reports its length.
        val sheet = File(app.cacheDir, "kept_words.json")
        assertTrue(if (fresh) sheet.delete() else sheet.isFile)
    }

    private fun recordedChorusWithPlayerDuration(durationMs: Long?, fresh: Boolean = false) {
        keepRecordedChorus(durationMs, fresh)
        reopenAndHear()
    }

    private val cards get() = SavedLinesStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))

    // The next hearing starts only once the player is followed and the saved singing has been timed.
    private fun reopenAndHear() {
        val before = singing.hears
        openLyrics()
        waitUntil { state().lyricsTimedByEar && singing.hears > before }
    }

    private fun reportDuration(durationMs: Long?) {
        playback.playing.value = checkNotNull(playback.playing.value).copy(durationMs = durationMs)
        waitUntil { state().following?.durationMs == durationMs }
    }

    @Test
    fun aDurationDuringAHearingCorrectsTheRecordedChorusEvenWhenNothingMoreIsHeard() {
        keepRecordedChorus(null)
        val answer = CompletableDeferred<Sung?>()
        singing.answer = { answer.await() }
        reopenAndHear()
        val hearings = singing.hears
        assertEquals(176_490L, lineStarts()[27])
        reportDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        answer.complete(null)
        composeRule.waitForIdle()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        assertEquals(hearings, singing.hears)
    }

    @Test
    fun aDurationWithoutMicAccessCorrectsTheRecordedChorus() {
        keepRecordedChorus(null, fresh = true, save = 27)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val before = singing.hears
        openLyrics()
        assertEquals(176_490L, lineStarts()[27])
        // Alternate a complete play with one just beyond the end margin. Each answer must stand alone.
        repeat(5) {
            reportDuration(283_000)
            assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
            assertEquals(null, cards.load().single().startMs)
            reportDuration(284_001)
            assertEquals(176_490L, lineStarts()[27])
            assertEquals(176_490L, cards.load().single().startMs)
        }
        assertEquals(before, singing.hears)
    }

    @Test
    fun aMissingLengthInTheSamePlayDoesNotBringTheRejectedChorusBack() {
        keepRecordedChorus(null, fresh = true, save = 27)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        openLyrics()
        assertEquals(176_490L, lineStarts()[27])
        for (ms in listOf(283_000L, 0L, null)) {
            reportDuration(ms)
            assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
            assertNull(cards.load().single().startMs)
        }
        // A new recording with no duration can use the saved hearing on its own.
        playback.playing.value = checkNotNull(playback.playing.value).copy(appPackage = "other.music", recording = "new")
        waitUntil { state().following?.recording == "new" }
        assertEquals(176_490L, lineStarts()[27])
    }

    @Test
    fun aDurationDuringTimingSupersedesTheEarlierLength() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        recordedChorusWithPlayerDuration(null)
        gate.held = true
        reportDuration(284_001)
        waitUntil { gate.queued.isNotEmpty() }
        reportDuration(283_000)
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
    }

    @Test
    fun aRestartHeardDuringTheCorrectionSupersedesTheFirstPlay() {
        restartDuringCorrection()
        assertEquals(176_490L, cards.load().single().startMs)
    }

    @Test
    fun aRestartLeavesAnIndependentTimeForTheSameLineAlone() {
        restartDuringCorrection {
            val kept = cards.load().single()
            cards.timed(kept.copy(startMs = 170_000, endMs = 172_000, heardFor = null), again = true)
        }
        assertEquals(170_000L, cards.load().single().startMs)
        assertEquals(cards.load(), state().savedLines)
    }

    private fun restartDuringCorrection(whileHeld: () -> Unit = {}) {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        keepRecordedChorus(null, save = 27)
        val answer = CompletableDeferred<Sung>()
        singing.answer = { answer.await() }
        singing.most = singing.hears + 1
        reopenAndHear()
        gate.held = true
        reportDuration(283_000)
        waitUntil { gate.queued.isNotEmpty() }
        whileHeld()
        // The old calculation sees a single play. The next hearing starts the song again.
        answer.complete(Sung(startedAt, emptyList()))
        waitUntil { gate.queued.size >= 2 }
        val latest = gate.queued.last()
        assertTrue(gate.queued.remove(latest))
        latest.run()
        waitUntil { singing.hears > singing.most }
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(176_490L, lineStarts()[27])
    }

    @Test
    fun aDurationWithdrawsTheChorusFromPracticeAlreadyOpen() {
        keepRecordedChorus(null, save = 27)
        reopenAndHear()
        composeRule.runOnIdle { model().practiseSong() }
        val practice = checkNotNull(state().practice)
        assertEquals(176_490L, practice.line?.startMs)
        reportDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        val corrected = checkNotNull(state().practice)
        assertEquals(null, checkNotNull(corrected.line).startMs)
        assertEquals(LineSound.NONE, corrected.sound)
        val seeks = playback.seeks.toList()
        composeRule.runOnIdle { model().replayLine() }
        composeRule.waitForIdle()
        assertEquals(seeks, playback.seeks.toList())
        // Once the hearing supports the line again, the same card can play it.
        reportDuration(284_001)
        val restored = checkNotNull(state().practice)
        assertEquals(176_490L, restored.line?.startMs)
        assertEquals(practice.line?.cardType, restored.line?.cardType)
        assertEquals(LineSound.PLAYED, restored.sound)
        composeRule.runOnIdle { model().stopPractice() }
    }

    @Test
    fun aDurationStopsRepeatingOnlyWhenTheChorusLosesItsTiming() {
        recordedChorusWithPlayerDuration(null)
        composeRule.runOnIdle { model().repeatLine(27) }
        assertEquals(176_490L, playback.seeks.last())
        reportDuration(284_001)
        assertEquals(27, state().repeating)
        assertEquals(listOf(176_490L), playback.seeks.toList())
        reportDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        assertEquals(null, state().repeating)
        plays(positionMs = 200_000, durationMs = 283_000)
        composeRule.mainClock.advanceTimeBy(2_000L)
        assertEquals(listOf(176_490L), playback.seeks.toList())
    }

    @Test
    fun aLineRepeatedAsItsTimedAgainRepeatsOnlyTillTheNextLineHeard() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        // The second line is sung just before the first while heard ends, and the third just after it.
        playsOn(mapOf(0 to 2_000L, 1 to 17_000L, 2 to 19_600L))
        val heardSo = singing.answer
        val second = CompletableDeferred<Unit>()
        singing.answer = {
            if (singing.hears == 2) second.await()
            heardSo()
        }
        singing.most = 2
        openLyrics()
        plays(durationMs = 200_000)
        waitUntil { state().lyricsTimedByEar && singing.hears == 2 }
        assertEquals(listOf(2_000L, 17_000L) + List(4) { LyricLine.NOT_HEARD }, lineStarts())
        // The second while is worked out as the second line is repeated: till then, it's repeated till it's sung through.
        gate.held = true
        second.complete(Unit)
        waitUntil { gate.queued.isNotEmpty() }
        composeRule.runOnIdle { model().repeatLine(1) }
        assertEquals(listOf(17_000L), playback.seeks.toList())
        gate.letGo()
        waitUntil { lineStarts()[2] == 19_600L }
        // Timed again, it's repeated still, from its start.
        assertEquals(1, state().repeating)
        assertEquals(listOf(17_000L, 17_000L), playback.seeks.toList())
        // In the line, the app plays on.
        plays(positionMs = 18_000, durationMs = 200_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        assertEquals(listOf(17_000L, 17_000L), playback.seeks.toList())
        // Where the third line is heard to start, short of where the second was sung through, it goes back to the second's start.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        assertEquals(listOf(17_000L, 17_000L, 17_000L), playback.seeks.toList())
        assertEquals(1, state().repeating)
    }

    @Test
    fun aSupersededDurationNeverReachesPractice() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        keepRecordedChorus(283_000, save = 27)
        reopenAndHear()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        gate.held = true
        reportDuration(284_001)
        waitUntil { gate.queued.isNotEmpty() }
        reportDuration(282_999)
        // Run just the obsolete calculation. The new one is still waiting.
        gate.queued.remove().run()
        waitUntil { gate.queued.isNotEmpty() }
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        assertEquals(null, state().savedLines.single().startMs)
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
    }

    private fun holdDurationCorrection(paused: Boolean = false): Gate {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        recordedChorusWithPlayerDuration(null)
        if (paused) plays(playing = false, durationMs = null)
        gate.held = true
        reportDuration(283_000)
        waitUntil { gate.queued.isNotEmpty() }
        return gate
    }

    @Test
    fun resumingPlaybackWaitsForTheCorrectionStartedWhilePaused() {
        val gate = holdDurationCorrection(paused = true)
        val before = singing.hears
        plays(durationMs = 283_000)
        assertEquals(before, singing.hears)
        gate.letGo()
        waitUntil { singing.hears > before }
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
    }

    @Test
    fun aCorrectionStoppedOutOfSightRunsWhenTheWordsReturn() {
        val gate = holdDurationCorrection()
        composeRule.runOnIdle { model().pauseFollowingNext() }
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(176_490L, lineStarts()[27])
        composeRule.runOnIdle { model().resumeFollowingNext() }
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
    }

    @Test
    fun anotherPlayerDoesNotWaitForTheFirstPlayersCorrection() {
        val gate = holdDurationCorrection()
        // Leave the previous calculation queued. Only the new player's work can finish.
        gate.held = false
        playback.playing.value = checkNotNull(playback.playing.value).copy(appPackage = "other.player")
        waitUntil { state().following?.appPackage == "other.player" }
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
    }

    @Test
    fun aCardKeptFromRestoredLinesBeforePlaybackStillBelongsToTheHearing() {
        recordedChorusWithPlayerDuration(null)
        waitUntil { model().wordsReadyToKeep() }
        checkNotNull(controller).destroyAndSettle()
        playback.playing.value = null
        openLyrics()
        composeRule.runOnIdle { model().toggleSavedLine(27) }
        assertEquals(176_490L, cards.load().single().startMs)
        plays(durationMs = 283_000)
        waitUntil { lineStarts()[27] == LyricLine.NOT_HEARD }
        assertEquals(null, cards.load().single().startMs)
    }

    @Test
    fun closingTheLyricsRefreshesThePlayersPreviewAfterTheChorusLostItsTiming() {
        recordedChorusWithPlayerDuration(null)
        waitUntil { model().wordsReadyToKeep() }
        composeRule.runOnIdle { model().lyricsToPlayer() }
        waitUntil { state().player?.lines?.getOrNull(27)?.timeMs == 176_490L }
        composeRule.runOnIdle { model().playerLyrics() }
        waitUntil { state().lyricsTimedByEar && state().following != null }
        reportDuration(283_000)
        waitUntil { lineStarts()[27] == LyricLine.NOT_HEARD }
        composeRule.runOnIdle { model().dismissLyrics() }
        assertEquals(LyricLine.NOT_HEARD, state().player?.lines?.get(27)?.timeMs)
    }

    @Test
    fun writingTheWordsInJapaneseKeepsTheOriginalHearingForPractice() {
        recordedChorusWithPlayerDuration(null)
        waitUntil { model().wordsReadyToKeep() }
        val source = checkNotNull(state().lyricsFor)
        val key = HeardSongs.keyOf(source, state().lyrics)
        checkNotNull(controller).destroyAndSettle()
        playback.playing.value = null
        // The stored sheet retains the source text and a separately restored display.
        val disk = LookupCache(File(app.cacheDir, "kept_words.json"), Dispatchers.Unconfined)
        val verse = "明日の空は青いから"
        kotlinx.coroutines.runBlocking {
            val (id, json) = disk.entries().single()
            val sheet = checkNotNull(KeptWords.from(json))
            val written = sheet.wordLines.toMutableList().apply { set(27, verse) }
            val shown = sheet.lines.mapIndexed { index, cue -> cue.copy(text = written[index]) }
            disk.keep(id, sheet.copy(lyrics = written.joinToString("\n"), lines = shown, japanese = written).json())
            disk.flush()
        }
        openLyrics()
        assertEquals(verse, state().lyricLines[27].text)
        composeRule.runOnIdle { model().toggleSavedLine(27) }
        assertEquals(key, cards.load().single().heardFor)
        plays(durationMs = 283_000)
        waitUntil { lineStarts()[27] == LyricLine.NOT_HEARD }
        assertNull(cards.load().single().startMs)
    }

    @Test
    fun aFirstLookupWithSynchronizedWordsReplacesTheTimeSavedByEar() {
        singing.answer = { sung() }
        openLyrics()
        plays()
        waitUntil { state().lyricsTimedByEar && model().wordsReadyToKeep() }
        composeRule.runOnIdle { model().toggleSavedLine(0) }
        assertEquals(2_000L, cards.load().single().startMs)
        checkNotNull(controller).destroyAndSettle()
        playback.playing.value = null
        listOf("lyrics.json", "kept_words.json").forEach { File(app.cacheDir, it).delete() }
        val synced = lines.mapIndexed { index, line -> "[00:${index * 3 + 10}.00] $line" }.joinToString("\n")
        val sheet = JSONObject().put("trackName", "Demo").put("artistName", "Band").put("syncedLyrics", synced)
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$sheet]" else """{"title":"Demo","author_name":"Band"}""")
        }
        openLyrics()
        assertEquals(10_000L, lineStarts().first())
        assertEquals(10_000L, cards.load().single().startMs)
        assertNull(cards.load().single().heardFor)
    }

    @Test
    fun reopeningUntimedWordsWithoutSavedHearingKeepsTheCardsTime() {
        singing.answer = { sung() }
        openLyrics()
        plays()
        waitUntil { state().lyricsTimedByEar && model().wordsReadyToKeep() }
        composeRule.runOnIdle { model().toggleSavedLine(0) }
        assertEquals(2_000L, cards.load().single().startMs)
        checkNotNull(controller).destroyAndSettle()
        playback.playing.value = null
        listOf("lyrics.json", "kept_words.json", "heard_untimed.json").forEach { File(app.cacheDir, it).delete() }
        openLyrics()
        assertEquals(2_000L, cards.load().single().startMs)
    }

    @Test
    fun returningToThePlayerStopsAnInFlightPreviewLookupFromOverwritingByEarTiming() {
        recordedChorusWithPlayerDuration(null)
        waitUntil { model().wordsReadyToKeep() }
        val song = checkNotNull(state().lyricsFor)
        checkNotNull(controller).destroyAndSettle()
        controller = null
        playback.playing.value = null
        File(app.cacheDir, "lyrics.json").delete()

        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val previous = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") {
                arrived.countDown()
                release.await()
            }
            previous(request)
        }
        val gate = Gate().apply { held = true }
        MainActivity.systemDispatcher = gate
        MainActivity.lookAheadLyrics = true
        try {
            playback.onThePhone = Heard.Song(song, null, app = "com.spotify")
            controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
            waitUntil { state().playingNow != null }
            composeRule.runOnIdle { model().openPlayingNow() }
            assertTrue(arrived.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            val session = MainViewModel::class.java.getDeclaredField("playerSession").apply { isAccessible = true }.get(model())
            val peek = PlayerSession::class.java.getDeclaredField("peekJob").apply { isAccessible = true }.get(session) as Job
            gate.letGo()
            waitUntil { state().player != null }
            composeRule.runOnIdle { model().playerLyrics() }
            waitUntil { state().lyricsTimedByEar }
            composeRule.runOnIdle { model().dismissLyrics() }
            release.countDown()
            waitUntil { peek.isCompleted }
            composeRule.waitForIdle()
            assertEquals(176_490L, state().player?.lines?.getOrNull(27)?.timeMs)
            assertTrue(state().player?.linesByEar == true)
        } finally {
            gate.letGo()
            release.countDown()
        }
    }

    @Test
    fun aDurationOnReopenClearsTheRejectedChorusFromPractice() {
        keepRecordedChorus(283_000, fresh = true, save = 27)
        val card = cards.load().single()
        assertEquals(null, card.startMs)
        assertEquals(SavedRepeat.of(lines, 27, 1, 3), card.repeat)
        reopenAndHear()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        val saved = cards.load().single()
        assertEquals(saved, state().savedLines.single())
        assertEquals(null, saved.startMs)
        assertEquals(null, saved.endMs)
        assertEquals(null, saved.nextMs)
        assertEquals(card.repeat, saved.repeat)
    }

    @Test
    fun aDurationCorrectsACardTimedOnAnEarlierOpeningWithoutACaptureSource() {
        keepRecordedChorus(null, save = 27)
        reopenAndHear()
        assertEquals(176_490L, cards.load().single().startMs)
        waitUntil { model().wordsReadyToKeep() }
        checkNotNull(controller).destroyAndSettle()

        MainActivity.singingFactory = { _, _ -> null }
        openLyrics()
        reportDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        val kept = cards.load().single()
        assertEquals(null, kept.startMs)
        assertEquals(null, kept.endMs)
        assertEquals(null, kept.nextMs)
        assertEquals(SavedRepeat.of(lines, 27, 1, 3), kept.repeat)
    }

    @Test
    fun aDurationLeavesAnIndependentTimeForTheSameRepeatAlone() {
        keepRecordedChorus(null, fresh = true, save = 27)
        // Even a start that agrees with the provisional guess need not have come from this hearing.
        val independent = cards.timed(cards.load().single().copy(startMs = 176_490, endMs = 180_000)).single()
        openLyrics()
        assertEquals(176_490L, lineStarts()[27])
        reportDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        assertEquals(independent, cards.load().single())
    }

    @Test
    fun anIndependentTimeWrittenDuringTheCorrectionWins() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        recordedChorusWithPlayerDuration(null)
        composeRule.runOnIdle { model().toggleSavedLine(27) }
        val provisional = cards.load().single()
        assertEquals(176_490L, provisional.startMs)
        gate.held = true
        reportDuration(283_000)
        waitUntil { gate.queued.isNotEmpty() }
        val other = SavedLine(provisional.text, title = "Demo", artist = "Band", startMs = 170_000, endMs = 172_000, repeat = provisional.repeat)
        val independent = cards.timed(other, again = true).single()
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(LyricLine.NOT_HEARD, lineStarts()[27])
        assertEquals(independent, cards.load().single())
        assertEquals(independent, state().savedLines.single())
    }

    @Test
    fun aFreshLookupUsesThePlayerLengthForTheRecordedFirstPlay() {
        recordedChorusWithPlayerDuration(283_000, fresh = true)
        assertEquals(LyricLine.NOT_HEARD, state().lyricLines[27].timeMs)
    }

    @Test
    fun aPlayerLengthMarksTheRecordedFirstPlayComplete() {
        recordedChorusWithPlayerDuration(283_000)
        assertEquals(LyricLine.NOT_HEARD, state().lyricLines[27].timeMs)
    }

    @Test
    fun noPlayerLengthDoesNotMarkTheRecordedFirstPlayComplete() {
        recordedChorusWithPlayerDuration(null)
        assertEquals(176_490L, state().lyricLines[27].timeMs)
    }

    @Test
    fun aStreamsDurationCannotMarkTheRecordedFirstPlayComplete() {
        keepRecordedChorus(null, fresh = true, save = 27)
        val started = SystemClock.elapsedRealtime()
        playback.playing.value = Following(PlaybackClock(130_000, started), "VRadio", canSeek = false,
            appPackage = "com.ilv.vradio", durationMs = 283_000)
        val shazam = Channel<Heard>(Channel.UNLIMITED)
        MainActivity.hearingFactory = { SongHearing { shazam.receive() } }
        try {
            val before = singing.hears
            openLyrics()
            waitUntil { state().following?.timingKnown == false }
            shazam.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, 0, started))
            waitUntil { state().following?.timingKnown == true && singing.hears > before }
            assertEquals(176_490L, lineStarts()[27])
            assertEquals(176_490L, state().savedLines.single().startMs)
        } finally {
            MainActivity.hearingFactory = null
        }
    }

    @Test
    fun aZeroPlayerLengthDoesNotMarkTheRecordedFirstPlayComplete() {
        recordedChorusWithPlayerDuration(0)
        assertEquals(176_490L, state().lyricLines[27].timeMs)
    }

    @Test
    fun linesHeardAreTimedWhereTheyreSungAndTheRestStayUnlit() {
        singing.answer = { sung(count = 4) }
        openLyrics()
        // Nothing heard yet, nothing's timed.
        assertTrue(state().lyricLines.isEmpty())
        assertFalse(state().lyricsTimedByEar)
        plays()
        waitUntil { state().lyricsTimedByEar }
        assertEquals((0..3).map(::lineMs) + List(2) { LyricLine.NOT_HEARD }, lineStarts())
        // The timing log says where each line heard went, by its number.
        assertTrue(TimingLog.lastMinute(), "by ear 0 heard 17 words, 4 lines timed, here 0>2000 1>5000 2>8000 3>11000" in TimingLog.lastMinute())
        // Heard through twice, about, it's heard no more.
        waitUntil { singing.hears == (SONG_MS * MainViewModel.UNTIMED_HEARINGS / (SingingListener.SECONDS * 1000)).toInt() }
        composeRule.waitForIdle()
        assertEquals(4, singing.hears)
        // The words go by the app's clock as it is, with no lead taken off.
        assertEquals(playback.playing.value?.clock, state().following?.clock)
        assertEquals(3, SyncedLyrics.indexAt(state().lyricLines, lineMs(3) + 100, byEar = true))
        // Past the last line heard, sung through, nothing is lit.
        assertEquals(-1, SyncedLyrics.indexAt(state().lyricLines, lineMs(4) + 1_000, byEar = true))
        // Timed by ear, they time themselves: there's nothing to put in time by hand.
        assertTrue(composeRule.onAllNodesWithContentDescription(app.getString(R.string.lyrics_sync)).fetchSemanticsNodes().isEmpty())
        // A line not heard can't be played again.
        composeRule.runOnIdle { model().repeatLine(5) }
        assertEquals(null, state().repeating)
        // A report says the words found weren't timed.
        composeRule.runOnIdle { model().sendReport("") }
        val sent = JSONObject(fake.requestBodies[fake.requestedUrls.indexOfLast { it == ReportSender.URL }])
        assertFalse(sent.getJSONObject("song").getBoolean("timed"))
    }

    @Test
    fun linesLitGoDarkWhenWhatsHeardSinceSaysTheyCouldBeElsewhere() {
        // The first line sung in the first while heard, and again in the second: as sure at both, nothing says which is right.
        playsOn(listOf(0 to 2_000L, 0 to 22_000L))
        val heardSo = singing.answer
        val second = CompletableDeferred<Unit>()
        singing.answer = {
            if (singing.hears == 2) second.await()
            heardSo()
        }
        singing.most = 2
        openLyrics()
        plays(durationMs = 200_000)
        waitUntil { state().lyricsTimedByEar }
        assertEquals(listOf(2_000L) + List(5) { LyricLine.NOT_HEARD }, lineStarts())
        composeRule.runOnIdle { model().toggleSavedLine(0) }
        assertEquals(2_000L, state().savedLines.single().startMs)
        second.complete(Unit)
        waitUntil { !state().lyricsTimedByEar }
        assertEquals(emptyList<Long>(), lineStarts())
        assertEquals(null, state().savedLines.single().startMs)
    }

    @Test
    fun wordsFoundWithTimesStillListenForTheSinging() {
        val synced = lines.mapIndexed { index, line -> "[00:${index * 3 + 10}.00] $line" }.joinToString("\n")
        val sheet = JSONObject().put("trackName", "Demo").put("artistName", "Band").put("syncedLyrics", synced)
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$sheet]" else """{"title":"Demo","author_name":"Band"}""")
        }
        openLyrics()
        assertFalse(state().lyricsTimedByEar)
        assertEquals(10_000L, lineStarts().first())
        plays(positionMs = lineStarts().first(), durationMs = null)
        waitUntil { singing.hears > 0 }
        assertEquals(10_000L, lineStarts().first())
    }

    @Test
    fun aTimingWorkedOutAsTimedWordsAreFoundIsntShownOverThem() = timedCopy(heardFirst = false)

    @Test
    fun aTimedCopyReplacesTheTimeHeardForASavedLineInPractice() = timedCopy(heardFirst = true)

    private fun timedCopy(heardFirst: Boolean) {
        // LRCLIB has the words with no timing when they're first looked up. Looked up again to time them
        // better, it has a copy timed line by line, from 10 s in, held till the test says.
        val timedMs = lines.indices.map { 10_000L + it * 4_000L }
        val synced = lines.indices.joinToString("\\n") { "[00:${timedMs[it] / 1_000}.00] ${lines[it]}" }
        val lookedUp = AtomicInteger()
        val again = CountDownLatch(1)
        fake.handler = { request ->
            val body = when {
                request.url.host != "lrclib.net" -> """{"title":"Demo","author_name":"Band"}"""
                request.url.queryParameter("track_name") == null || lookedUp.incrementAndGet() == 1 -> """[{"trackName":"Demo","artistName":"Band","plainLyrics":"${lines.joinToString("\\n")}"}]"""
                else -> again.await().let { """[{"trackName":"Demo","artistName":"Band","syncedLyrics":"$synced"}]""" }
            }
            FakeSpotify.html(request, body)
        }
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        singing.answer = { sung() }
        singing.most = 1
        openLyrics()
        waitUntil { lookedUp.get() == 2 }
        // The singing heard meanwhile is timed away from the screen, and held there.
        gate.held = !heardFirst
        try {
            plays()
            if (heardFirst) {
                waitUntil { state().lyricsTimedByEar }
                composeRule.runOnIdle {
                    model().toggleSavedLine(0)
                    model().startPractice()
                }
                assertEquals(2_000L, cards.load().single().startMs)
                assertEquals(2_000L, state().practice?.line?.startMs)
            } else {
                waitUntil { gate.queued.isNotEmpty() }
            }
        } finally {
            again.countDown()
        }
        waitUntil { lineStarts() == timedMs }
        if (heardFirst) {
            assertEquals(10_000L, cards.load().single().startMs)
            assertNull(cards.load().single().heardFor)
            assertEquals(10_000L, state().practice?.line?.startMs)
            composeRule.runOnIdle { model().stopPractice() }
        }
        // What was heard then comes too late: the timed words stay.
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(timedMs, lineStarts())
        assertFalse(state().lyricsTimedByEar)
    }

    @Test
    fun aSpeedShazamHearsLeavesLinesTimedByEarWhereTheyreHeard() {
        // A video: Shazam listens along as the singing's heard, and hears it played 1.25 times as fast.
        val shazam = Channel<Heard>(Channel.UNLIMITED)
        var listens = 0
        MainActivity.hearingFactory = { SongHearing { listens++; shazam.receive() } }
        try {
            singing.answer = { sung(count = 4) }
            openLyrics()
            plays(video = true)
            waitUntil { state().lyricsTimedByEar && state().lyricLines.isNotEmpty() && listens >= 1 }
            val heard = lineStarts()
            composeRule.runOnIdle { shazam.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, 12_000, SystemClock.elapsedRealtime(), "sped", speed = 1.25f)) }
            waitUntil { listens >= 2 || !state().listeningAlong }
            composeRule.waitForIdle()
            // Timed by the clock of what plays, the lines are already where it sings them, at any speed.
            assertEquals(heard, lineStarts())
            assertTrue(state().lyricsTimedByEar)
        } finally {
            MainActivity.hearingFactory = null
        }
    }

    @Test
    fun aPaceKeptFromBeforeLeavesLinesTimedByEarWhereTheyreHeardAsTheVideosSpeedIsLearnt() {
        openLyrics()
        val song = checkNotNull(state().lyricsFor) { "Expected state().lyricsFor to be non-null" }
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        // An earlier Crosstune kept a pace for these words, though they have no timing to pace.
        LyricsSyncStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).save(song, emptyList(), emptyList(), 0.8)
        File(app.cacheDir, "kept_words.json").delete()
        // A video: Shazam listens along as the singing's heard.
        val shazam = Channel<Heard>(Channel.UNLIMITED)
        var listens = 0
        MainActivity.hearingFactory = { SongHearing { listens++; shazam.receive() } }
        try {
            singing.answer = { sung(count = 4) }
            openLyrics()
            plays(video = true)
            waitUntil { state().lyricsTimedByEar && listens >= 1 }
            val heard = lineStarts()
            assertEquals((0..3).map(::lineMs) + List(2) { LyricLine.NOT_HEARD }, heard)
            // Then it hears the song a few seconds apart, where the video has it, a little fast each time:
            // enough to take the video's speed off its clock, which changes the words' pace.
            repeat(MainViewModel.LEAD_SPEED_HEARINGS) { heardSo ->
                composeRule.runOnIdle {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(4_000))
                    val at = SystemClock.elapsedRealtime()
                    shazam.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, startedFromMs + at - startedAt, at, "sped", speed = 1.05f))
                }
                waitUntil { listens >= heardSo + 2 || !state().listeningAlong }
            }
            composeRule.waitForIdle()
            // Timed by the clock of what plays, the lines heard stay where they're sung.
            assertEquals(heard, lineStarts())
            assertTrue(state().lyricsTimedByEar)
        } finally {
            MainActivity.hearingFactory = null
        }
    }

    @Test
    fun whatsHeardIsKeptForNextTime() {
        singing.answer = { sung() }
        openLyrics()
        plays()
        waitUntil { state().lyricsTimedByEar && singing.hears == 4 }
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        // Opened again, the words are timed from the start, before anything's heard.
        singing.answer = { null }
        openLyrics()
        assertTrue(state().lyricsTimedByEar)
        assertEquals(lines.indices.map(::lineMs), lineStarts())
        // Heard through already, they aren't heard again.
        plays()
        composeRule.waitForIdle()
        assertEquals(4, singing.hears)
        // Worked out again, as after an update, they're timed from what was heard, before anything's heard.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics()
        assertTrue(state().lyricsTimedByEar)
        assertEquals(lines.indices.map(::lineMs), lineStarts())
        assertEquals(4, singing.hears)
    }

    @Test
    fun thePlayersPeekGoesDarkWhereTheWordsDoAfterTheyreOpenedAgain() {
        singing.answer = { sung(count = 4) }
        openLyrics()
        plays()
        waitUntil { state().lyricsTimedByEar && singing.hears == 4 }
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        // Opened again, as after a restart, and on to the player: its peek has the lines kept, timed by ear.
        singing.answer = { null }
        openLyrics()
        composeRule.runOnIdle { model().lyricsToPlayer() }
        waitUntil { state().player?.lines?.isNotEmpty() == true }
        // Past the last line heard, sung through, that line isn't up as if still sung: the next in the words is.
        plays(positionMs = lineMs(4) + 1_000)
        assertFalse(shows(lines[3]))
        assertTrue(shows(lines[4]))
    }

    @Test
    fun aWhileTheModelFailsToMakeOutIsntKept() {
        val microphone = FakeMicrophone().apply {
            play(SingingListener.SECONDS.toDouble())
            end()
        }
        // whisper.cpp fails on it, as when the phone runs out of memory: that's not a while with nothing sung.
        MainActivity.singingFactory = { _, _ ->
            SingingListener(microphone, { File("model") }, { WordHearing { _, _ -> null } }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { startedAt })
        }
        openLyrics()
        plays()
        composeRule.waitForIdle()
        assertEquals(1, microphone.opened)
        // Nothing of it is kept, so it counts for nothing towards the song heard enough.
        assertFalse(TimingLog.lastMinute(), "by ear" in TimingLog.lastMinute())
        assertTrue(state().lyricLines.isEmpty())
    }

    @Test
    fun aLongSongHeardEnoughIsLeftAloneAfterARestart() {
        singing.answer = { sung() }
        openLyrics()
        // Fifteen minutes long: heard through twice is half an hour of whiles.
        plays(durationMs = FIFTEEN_MINUTES_MS)
        waitUntil { singing.hears >= 90 }
        composeRule.waitForIdle()
        assertEquals(90, singing.hears)
        // Opened again, as after a restart, it's heard enough already.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        openLyrics()
        plays(durationMs = FIFTEEN_MINUTES_MS)
        composeRule.waitForIdle()
        assertEquals(90, singing.hears)
    }

    @Test
    fun doubleSpeedHearingsCoverTheirFullSongTime() {
        assertHearingsAtSpeed(2f, 2)
    }

    @Test
    fun halfSpeedHearingsCoverTheirFullSongTime() {
        assertHearingsAtSpeed(0.5f, 8)
    }

    private fun assertHearingsAtSpeed(speed: Float, expected: Int) {
        singing.answer = {
            val at = SystemClock.elapsedRealtime()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(SingingListener.SECONDS.toLong()))
            Sung(at, listOf(HeardWord("Sing", 1_000)))
        }
        openLyrics()
        plays(durationMs = 40_000, speed = speed)
        waitUntil { singing.hears >= expected }
        composeRule.waitForIdle()
        // The hearings cover 80 seconds of song, or two plays, at either speed.
        assertEquals(expected, singing.hears)
    }

    @Test
    fun aSongLongerThanWhatsKeptIsHeardAsLongAsWhatsKept() {
        singing.answer = { sung() }
        openLyrics()
        // An hour long, it's heard as long as what's kept, and no longer, now or after a restart.
        plays(durationMs = 4 * FIFTEEN_MINUTES_MS)
        waitUntil { singing.hears >= HeardSongs.MAX_STRETCHES }
        composeRule.waitForIdle()
        assertEquals(HeardSongs.MAX_STRETCHES, singing.hears)
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        openLyrics()
        plays(durationMs = 4 * FIFTEEN_MINUTES_MS)
        composeRule.waitForIdle()
        assertEquals(HeardSongs.MAX_STRETCHES, singing.hears)
    }

    @Test
    fun whatsHeardAsTheAppMovesIsntPlaced() {
        val moved = CompletableDeferred<Unit>()
        singing.answer = {
            val heard = sung()
            moved.await()
            heard
        }
        openLyrics()
        plays()
        waitUntil { singing.hears == 1 }
        // Moved on meanwhile, the words heard can't be placed.
        plays(positionMs = 30_000)
        moved.complete(Unit)
        composeRule.waitForIdle()
        assertTrue(state().lyricLines.isEmpty())
        // Moved while a while is heard, it's not heard twice at once.
        assertEquals(1, singing.hears)
        assertFalse(state().lyricsTimedByEar)
    }

    @Test
    fun withNoSpeechModelItsOffered() {
        singing.missing = true
        openLyrics()
        plays()
        waitUntil { state().singingModel == ModelOffer.MISSING }
        assertTrue(state().lyricLines.isEmpty())
    }

    @Test
    fun nothingHeardSungIsHeardAFewTimes() {
        singing.answer = { Sung(startedAt, emptyList()) }
        openLyrics()
        plays()
        waitUntil { singing.hears >= MainViewModel.SINGING_TRIES }
        composeRule.waitForIdle()
        assertEquals(MainViewModel.SINGING_TRIES, singing.hears)
        assertTrue(state().lyricLines.isEmpty())
    }

    @Test
    fun anIntroWithNoWordsHeardIsOneTryNotTheEnd() {
        // The phone's own listener, as on a phone: the first while is the intro, with no words for whisper.cpp to hear.
        // Two whiles of sound, and then none: a phone that stops sharing it.
        val microphone = FakeMicrophone().apply {
            repeat(2) { play(SingingListener.SECONDS.toDouble()) }
            end()
        }
        val answers = ArrayDeque(listOf(emptyList(), sung(count = 1).words))
        // Each while heard from where the song starts, so the words heard are where they're sung.
        MainActivity.singingFactory = { _, _ ->
            SingingListener(microphone, { File("model") }, { WordHearing { _, _ -> answers.removeFirst() } }, Dispatchers.Unconfined, Dispatchers.Unconfined, clock = { startedAt })
        }
        openLyrics()
        plays()
        // Heard on after it, the first line sung is timed.
        waitUntil { state().lyricsTimedByEar }
        assertEquals(listOf(lineMs(0)) + List(5) { LyricLine.NOT_HEARD }, lineStarts())
        // With no sound left to hear, it's let be.
        composeRule.waitForIdle()
        assertEquals(3, microphone.opened)
        assertTrue(answers.isEmpty())
    }

    @Test
    fun withNoLengthSaidItsHeardAsLongAsWhatsKept() {
        singing.answer = { sung() }
        openLyrics()
        plays(durationMs = null)
        waitUntil { singing.hears >= HeardSongs.MAX_STRETCHES }
        composeRule.waitForIdle()
        assertEquals(HeardSongs.MAX_STRETCHES, singing.hears)
        // Timed by how far was heard, without a length.
        assertEquals(lines.indices.map(::lineMs), lineStarts())
    }

    @Test
    fun aPausedSongIsntHeard() {
        singing.answer = { sung() }
        openLyrics()
        plays(playing = false)
        composeRule.waitForIdle()
        assertEquals(0, singing.hears)
    }

    @Test
    fun eachWhileHeardSaysWhereItsLinesWent() {
        // The second line is sung where the first while heard ends, and heard first.
        playsOn(mapOf(0 to 20_000L, 1 to 40_000L))
        openLyrics()
        plays(positionMs = 40_000, durationMs = 200_000)
        waitUntil { singing.hears == 1 + MainViewModel.SINGING_TRIES }
        assertEquals(listOf(LyricLine.NOT_HEARD, 40_000L) + List(4) { LyricLine.NOT_HEARD }, lineStarts())
        // Moved back to the first line, both are where the while heard starts and ends, and the note says so.
        singing.most = singing.hears + 1
        plays(positionMs = 20_000, durationMs = 200_000)
        waitUntil { singing.hears == singing.most + 1 }
        assertEquals(listOf(20_000L, 40_000L) + List(4) { LyricLine.NOT_HEARD }, lineStarts())
        val note = TimingLog.lastMinute().lines().last { "by ear" in it }
        assertTrue(note, note.endsWith("by ear 20000 heard 4 words, 2 lines timed, here 0>20000 1>40000"))
    }

    @Test
    fun aWordHeardAsTheWhileStartsIsHeard() {
        singing.answer = { sung(count = 1) }
        openLyrics()
        // The first word is sung just as the while heard starts.
        plays(positionMs = lineMs(0) + SungTiming.HEARD_LATE_MS)
        waitUntil { state().lyricsTimedByEar }
        assertTrue(TimingLog.lastMinute(), "by ear 2550 heard 4 words, 1 lines timed" in TimingLog.lastMinute())
    }

    @Test
    fun aClockOffByLessThanAJumpIsStillPlaced() {
        val moved = CompletableDeferred<Unit>()
        singing.answer = {
            val heard = sung()
            moved.await()
            heard
        }
        openLyrics()
        plays(positionMs = 10_000)
        waitUntil { singing.hears == 1 }
        // The app says it's a little further than its clock said, not far enough to have moved.
        plays(positionMs = 10_000 + SystemClock.elapsedRealtime() - startedAt + MainViewModel.STEADY_CLOCK_MS)
        moved.complete(Unit)
        waitUntil { state().lyricsTimedByEar }
        assertEquals(List(3) { LyricLine.NOT_HEARD } + (3..5).map(::lineMs), lineStarts())
    }

    @Test
    fun aSongHeardThroughTwiceIsHeardNoMore() {
        playsOn(mapOf(0 to 2_000L, 3 to 25_000L))
        openLyrics()
        plays()
        waitUntil { singing.hears >= 4 }
        composeRule.waitForIdle()
        // Forty seconds long, it's heard through twice in four whiles, though the last two hear nothing.
        assertEquals(4, singing.hears)
        assertEquals(listOf(2_000L, LyricLine.NOT_HEARD, LyricLine.NOT_HEARD, 25_000L, LyricLine.NOT_HEARD, LyricLine.NOT_HEARD), lineStarts())
    }

    @Test
    fun theLengthTheAppSaysGoesFirst() {
        // The words say the song is half a minute long, and the app forty seconds.
        untimedWords(seconds = 30)
        singing.answer = { sung() }
        openLyrics()
        plays()
        waitUntil { singing.hears >= 4 }
        composeRule.waitForIdle()
        assertEquals(4, singing.hears)
    }

    @Test
    fun withNoHearingCacheTheSongLengthStillLimitsTheHearingUntilThePlayerAnswers() {
        // The song says thirty seconds, the words forty. Neither is evidence of a complete play.
        untimedWords(seconds = 40)
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", lengthMs = 30_000), null, app = "com.spotify")
        singing.answer = { sung() }
        val client = fake.inlineClient()
        val store = ViewModelStore()
        val model = ViewModelProvider.create(store, viewModelFactory {
            initializer {
                MainViewModel(
                    LinkResolver(client, Dispatchers.Unconfined), ExactMatcher(client, ioDispatcher = Dispatchers.Unconfined),
                    lyricsFinder = LyricsFinder(client, "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined),
                    playback = playback, preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE),
                    interception = LinkInterception(app), artwork = ArtworkLoader(client, Dispatchers.Unconfined),
                    listener = SongHearing { Heard.Nothing }, singing = singing, systemDispatcher = Dispatchers.Unconfined,
                    translationLanguage = { "en" }, mayCalibrate = { true }, mayCapture = { false }, phone = Phone.OTHER, newLinePlayer = null
                )
            }
        })[MainViewModel::class]
        try {
            model.viewModelScope.launch { model.watchPlayingNow() }
            waitUntil { model.uiState.playingNow != null }
            model.peekPlayingNow()
            model.playerLyrics()
            waitUntil { model.uiState.lyrics.isNotEmpty() }
            startedAt = SystemClock.elapsedRealtime()
            val playing = Following(PlaybackClock(0, startedAt, 1f, true), "Spotify", canSeek = true)
            playback.playing.value = playing
            waitUntil { singing.hears >= 3 }
            assertEquals(3, singing.hears)
            assertEquals(lines.indices.map(::lineMs), model.uiState.lyricLines.map { it.timeMs })
            playback.playing.value = playing.copy(durationMs = 40_000)
            waitUntil { singing.hears >= 4 }
            assertEquals(4, singing.hears)
        } finally {
            store.clear()
        }
    }

    @Test
    fun withNoLengthFromTheAppTheWordsSayIt() {
        untimedWords(seconds = 30)
        singing.answer = { sung() }
        openLyrics()
        plays(durationMs = null)
        waitUntil { singing.hears >= 3 }
        composeRule.waitForIdle()
        assertEquals(3, singing.hears)
    }

    @Test
    fun withNoLengthSaidTheWhileHeardLastSaysHowLongItIs() {
        // Three words of the second line, sung late in the second while: placed only in a song at least that long.
        playsOn(mapOf(1 to 34_000L), words = 3)
        singing.most = 2
        openLyrics()
        plays(durationMs = null)
        waitUntil { singing.hears == 3 }
        assertEquals(listOf(LyricLine.NOT_HEARD, 34_000L) + List(4) { LyricLine.NOT_HEARD }, lineStarts())
    }

    @Test
    fun aLineKeptIsTimedOnceItsHeard() {
        untimedWords(artworkUrl = COVER)
        singing.answer = { sung(count = 4) }
        openLyrics()
        composeRule.runOnIdle { model().toggleSavedLine(1) }
        assertEquals(null, state().savedLines.single().startMs)
        plays()
        waitUntil { state().lyricsTimedByEar }
        assertEquals(lineMs(1), state().savedLines.single().startMs)
        // Kept once timed, a line heard is timed, and one not heard isn't.
        composeRule.runOnIdle { model().toggleSavedLine(2) }
        composeRule.runOnIdle { model().toggleSavedLine(4) }
        assertEquals(mapOf(lines[1] to lineMs(1), lines[2] to lineMs(2), lines[4] to null), state().savedLines.associate { it.text to it.startMs })
        // Timed or not, each has the song's cover.
        assertEquals(listOf(COVER, COVER, COVER), state().savedLines.map { it.artworkUrl })
    }

    @Test
    fun aSavedRepeatStaysPutWhileOnlyTheEarlierOneHasBeenHeard() {
        lines = lines.dropLast(1) + lines.first()
        untimedWords()
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        SavedLinesStore(preferences).addAll(listOf(
            SavedLine(lines.last(), title = "Demo", artist = "Band", startMs = 30_000, endMs = 33_000)
        ))
        playsOn(mapOf(0 to 2_000L, 1 to 5_000L, 2 to 8_000L, 3 to 23_000L, 4 to 26_000L))
        singing.most = 2
        openLyrics()
        assertEquals(30_000L, state().savedLines.single().startMs)
        plays()
        waitUntil { singing.hears == 3 }
        assertEquals(2_000L, lineStarts().first())
        assertEquals(LyricLine.NOT_HEARD, lineStarts().last())
        assertEquals(30_000L, state().savedLines.single().startMs)
    }

    @Test
    fun aRepeatSavedWithoutTimesIsTimedOnlyWhenItsOwnOccurrenceIsHeard() = timesTheSavedRepeat(legacy = false)

    @Test
    fun aLegacyRepeatIsRetimedOnceBothStartsCanBeCompared() = timesTheSavedRepeat(legacy = true)

    @Test
    fun aRepeatKeptWithoutTimesFollowsItsNeighboursWhenAnotherSourceAddsARepeat() = repeatAcrossSources(addRepeat = true)

    @Test
    fun replacingAnEarlierRepeatDoesNotMoveTheCardToAnotherOccurrence() = repeatAcrossSources(addRepeat = false)

    private fun repeatAcrossSources(addRepeat: Boolean) {
        val repeat = "Sing to me tonight"
        val before = "I hear a distant bell"
        val after = "Still waiting by the window"
        lines = listOf("Open your eyes", repeat, "The lantern in the window", "Walk into the daylight", before, repeat, after, "The final train")
        untimedWords()
        openLyrics()
        composeRule.runOnIdle { model().toggleSavedLine(5) }
        val kept = state().savedLines.single()
        assertEquals(repeat, kept.text)
        assertEquals(null, kept.startMs)
        checkNotNull(controller).destroyAndSettle()
        listOf("lookups.json", "lyrics.json", "kept_words.json", "heard_untimed.json").forEach { File(app.cacheDir, it).delete() }

        val extra = listOf("Sail the wide ocean", repeat, "Lift your flag to the sky")
        lines = if (addRepeat) extra + lines else lines.mapIndexed { index, line ->
            if (index == 1) "Do not close the door" else line
        } + extra
        val lrc = lines.mapIndexed { index, line -> "[00:%02d.00] %s".format((index + 1) * 3, line) }.joinToString("\n")
        val synced = JSONObject().put("trackName", "Demo").put("artistName", "Band").put("syncedLyrics", lrc)
        fake.handler = { request ->
            FakeSpotify.html(request, if (request.url.host == "lrclib.net") "[$synced]" else """{"title":"Demo","author_name":"Band"}""")
        }
        openLyrics()
        assertEquals(lines.indices.map { (it + 1) * 3_000L }, lineStarts())
        val occurrence = lines.windowed(3).indexOf(listOf(before, repeat, after)) + 1
        assertEquals((occurrence + 1) * 3_000L, state().savedLines.single().startMs)
    }

    private fun timesTheSavedRepeat(legacy: Boolean) {
        lines = lines.dropLast(1) + lines.first()
        untimedWords()
        playsOn(mapOf(0 to 2_000L, 1 to 5_000L, 2 to 8_000L, 3 to 23_000L, 4 to 26_000L, 5 to 31_000L))
        val beforeSecondWindow = CompletableDeferred<Unit>()
        val answer = singing.answer
        singing.answer = {
            if (singing.hears == 2) beforeSecondWindow.await()
            answer()
        }
        singing.most = 2
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val store = SavedLinesStore(preferences)
        val keptAt = 30_000L.takeIf { legacy }
        if (legacy) store.addAll(listOf(SavedLine(lines.last(), title = "Demo", artist = "Band", startMs = keptAt, endMs = 33_000L)))
        openLyrics()
        if (!legacy) composeRule.runOnIdle { model().toggleSavedLine(lines.lastIndex) }
        val second = SavedRepeat.of(lines, lines.lastIndex, 1, 2)
        assertEquals(second.takeUnless { legacy }, store.load().single().repeat)
        assertEquals(keptAt, store.load().single().startMs)
        plays()
        waitUntil { singing.hears == 2 }
        assertEquals(2_000L, lineStarts().first())
        assertEquals(LyricLine.NOT_HEARD, lineStarts().last())
        assertEquals(keptAt, store.load().single().startMs)
        beforeSecondWindow.complete(Unit)
        waitUntil { lineStarts().lastOrNull() != LyricLine.NOT_HEARD }
        assertEquals(31_000L, lineStarts().last())
        assertEquals(31_000L, store.load().single().startMs)
        assertEquals(second, store.load().single().repeat)
    }

    @Test
    fun pausingWhileTheFirstLinesAreTimedDoesNotStartAnotherHearing() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        singing.answer = {
            if (singing.hears == 1) gate.held = true
            sung(count = 4)
        }
        openLyrics()
        plays()
        waitUntil { gate.queued.isNotEmpty() }
        plays(playing = false)
        gate.letGo()
        waitUntil { state().lyricsTimedByEar }
        assertEquals(1, singing.hears)
        assertEquals((0..3).map(::lineMs), lineStarts().take(4))
    }

    @Test
    fun aStreamThatStopsDuringAHearingLeavesNoTimesForTheNextSong() {
        MainActivity.hearingFactory = { SongHearing { Heard.Song(MusicMetadata("Demo", "Band"), null, 0, startedAt) } }
        try {
            val answer = CompletableDeferred<Sung>()
            singing.answer = { answer.await() }
            openLyrics()
            startedAt = SystemClock.elapsedRealtime()
            playback.playing.value = Following(PlaybackClock(364_000, startedAt), "VRadio", canSeek = false, appPackage = "com.ilv.vradio")
            waitUntil { singing.hears == 1 }
            playback.playing.value = null
            composeRule.waitForIdle()
            answer.complete(sung())
            composeRule.waitForIdle()
            assertTrue(state().lyricLines.isEmpty())
        } finally {
            MainActivity.hearingFactory = null
        }
    }

    @Test
    fun aStreamPlacesUntimedWordsFromTheSongHeardInIt() {
        val shazam = Channel<Heard>(Channel.UNLIMITED)
        MainActivity.hearingFactory = { SongHearing { shazam.receive() } }
        try {
            singing.answer = { sung(count = 4) }
            openLyrics()
            startedAt = SystemClock.elapsedRealtime()
            playback.playing.value = Following(PlaybackClock(364_000, startedAt), "VRadio", canSeek = false,
                appPackage = "com.ilv.vradio", durationMs = 540_000)
            waitUntil { state().following?.timingKnown == false }
            assertEquals(0, singing.hears)
            shazam.trySend(Heard.Song(MusicMetadata("Demo", "Band"), null, 0, startedAt))
            waitUntil { state().lyricsTimedByEar }
            assertEquals((0..3).map(::lineMs), lineStarts().take(4))
            playback.playing.value = playback.playing.value?.copy(durationMs = 600_000)
            composeRule.waitForIdle()
            assertEquals(0L, state().following?.clock?.positionAt(startedAt))
            composeRule.runOnIdle { model().toggleSavedLine(1) }
            assertEquals(lineMs(1), state().savedLines.single().startMs)
            assertNull(state().savedLines.single().lengthMs)
        } finally {
            MainActivity.hearingFactory = null
        }
    }

    @Test
    fun aVideoTimedByEarGoesByItsClock() {
        singing.answer = { sung(count = 4) }
        openLyrics()
        plays(video = true)
        waitUntil { state().lyricsTimedByEar }
        // Heard where the app has the song, nothing's taken off its clock, and the lines heard are sure.
        assertEquals(playback.playing.value, state().following)
    }

    @Test
    fun outOfSightItsNotHeard() {
        singing.answer = { sung() }
        openLyrics()
        composeRule.runOnIdle { model().pauseFollowingNext() }
        plays()
        assertEquals(0, singing.hears)
        composeRule.runOnIdle { model().resumeFollowingNext() }
        waitUntil { state().lyricsTimedByEar }
    }

    @Test
    fun theLastWhileHeardIsTimedThoughCrosstuneWentOutOfSightAsItWas() {
        val gate = Gate()
        MainActivity.systemDispatcher = gate
        // The first three whiles hear the first line, and the last, which hears the song enough, four.
        singing.answer = {
            if (singing.hears == 4) gate.held = true
            sung(count = if (singing.hears < 4) 1 else 4)
        }
        openLyrics()
        plays()
        // The last while heard is kept, and timed away from the screen, held there.
        waitUntil { gate.queued.isNotEmpty() }
        assertEquals(listOf(lineMs(0)) + List(5) { LyricLine.NOT_HEARD }, lineStarts())
        // A duration change during the last calculation must not launch another one alongside it.
        val pending = gate.queued.size
        reportDuration(SONG_MS - 1)
        assertEquals(pending, gate.queued.size)
        // Out of sight meanwhile, the timing is stopped.
        composeRule.runOnIdle { model().pauseFollowingNext() }
        gate.letGo()
        composeRule.waitForIdle()
        assertEquals(listOf(lineMs(0)) + List(5) { LyricLine.NOT_HEARD }, lineStarts())
        // Back, it's heard enough, so it's not heard again, but what was heard is timed.
        composeRule.runOnIdle { model().resumeFollowingNext() }
        waitUntil { lineStarts().count { it != LyricLine.NOT_HEARD } == 4 }
        assertEquals((0..3).map(::lineMs) + List(2) { LyricLine.NOT_HEARD }, lineStarts())
        assertEquals(4, singing.hears)
    }

    @Test
    fun withNoMicItsNotHeard() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        singing.answer = { sung() }
        openLyrics()
        plays()
        assertEquals(0, singing.hears)
    }

    @Test
    fun untimedJapaneseHearingRequestsHybridAlignmentAndAppliesRefinedStart() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        untimedWords()
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "ja-JP" } }
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window ->
            windows += window
            if (window == null) emptyMap() else SungTiming.alignWindow(window, LineAligner { lang, req, _ ->
                assertEquals("ja", lang)
                List(req.size) { index ->
                    val start = 5_000L + index * 6_000L
                    start..(start + 3_000L)
                }
            })
        }
        singing.most = 1
        singing.answer = {
            Sung(startedAt, listOf(HeardWord(jp[0], 6_000L + SungTiming.HEARD_LATE_MS), HeardWord(jp[1], 12_000L + SungTiming.HEARD_LATE_MS)))
        }
        openLyrics()
        plays(durationMs = null)
        waitUntil { lineStarts().any { it != LyricLine.NOT_HEARD } }
        assertTrue("expected an AlignmentWindow for Japanese lines", windows.any { it != null })
        assertEquals(4_700L, lineStarts()[0])
        assertEquals(10_700L, lineStarts()[1])
    }

    @Test
    fun untimedAlignmentSkipsSpacedLyrics() {
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window -> windows += window; emptyMap() }
        singing.most = 1
        singing.answer = { sung() }
        openLyrics()
        plays()
        waitUntil { lineStarts().any { it != LyricLine.NOT_HEARD } }
        assertTrue("spaced lines should not build an AlignmentWindow", windows.all { it == null })
    }

    @Test
    fun untimedJapaneseHearingWithKnownDurationRefinesStarts() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        untimedWords(seconds = 20)
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "ja" } }
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window ->
            windows += window
            emptyMap()
        }
        singing.most = 1
        // Heard 200 ms before the end of a 20 s song: with known player duration, oneCompletePlay drops it as too late.
        singing.answer = {
            Sung(startedAt, listOf(HeardWord(jp[0], 19_800L + SungTiming.HEARD_LATE_MS)))
        }
        openLyrics()
        plays(durationMs = 20_000L)
        waitUntil { windows.isNotEmpty() }
        val known = checkNotNull(windows.single())
        assertTrue("known player duration should apply oneCompletePlay end bound", known.placed.isEmpty())
    }

    @Test
    fun untimedAlignmentSkipsMovedClock() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        untimedWords(seconds = 60)
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window -> windows += window; emptyMap() }
        val answer = CompletableDeferred<Sung?>()
        singing.most = 1
        singing.answer = { answer.await() }
        openLyrics()
        plays(positionMs = 0L, durationMs = 60_000L)
        waitUntil { singing.hears == 1 }
        val atStart = startedAt
        plays(positionMs = 25_000L, durationMs = 60_000L)
        answer.complete(Sung(atStart, listOf(HeardWord(jp[0], 6_000L + SungTiming.HEARD_LATE_MS))))
        waitUntil { windows.isNotEmpty() }
        assertTrue("a moved clock should skip hybrid alignment", windows.all { it == null })
    }

    @Test
    fun untimedJapaneseHearingAtVariableSpeedPassesWallClockDurationAndScalesStarts() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        untimedWords(seconds = 80)
        MainActivity.lyricsLanguageFactory = { LyricsLanguage { "ja" } }
        val windows = mutableListOf<AlignmentWindow>()
        singing.onAlign = { window ->
            if (window != null) {
                windows += window
                SungTiming.alignWindow(window, LineAligner { _, req, durationMs ->
                    assertEquals(SingingListener.SECONDS * 1_000L, durationMs)
                    List(req.size) { index ->
                        val start = 5_000L + index * 5_000L
                        start..(start + 2_000L)
                    }
                })
            } else {
                emptyMap()
            }
        }
        singing.most = 1
        singing.answer = {
            // Heard at 5 s and 10 s of wall-clock audio at 2x speed -> 10 s and 20 s in song time.
            Sung(
                startedAt,
                listOf(
                    HeardWord("ignored", -1L),
                    HeardWord(jp[0], 5_000L + SungTiming.HEARD_LATE_MS / 2),
                    HeardWord(jp[1], 10_000L + SungTiming.HEARD_LATE_MS / 2),
                ),
            )
        }
        openLyrics()
        plays(positionMs = 0L, durationMs = 80_000L, speed = 2f)
        waitUntil { lineStarts().any { it != LyricLine.NOT_HEARD } }
        val window = windows.single()
        assertEquals(SingingListener.SECONDS * 1_000L, window.audioDurationMs)
        assertEquals(2f, window.speed, 0f)
        // Wall-clock 5_000 ms minus 300 ms late offset, scaled by 2x = 9_400 ms; 10_000 -> 19_400 ms.
        assertEquals(9_400L, lineStarts()[0])
        assertEquals(19_400L, lineStarts()[1])
    }

    @Test
    fun untimedAlignmentSkipsWhenTimedCopyArrivesDuringHearing() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        val synced = jp.indices.joinToString("\\n") { "[00:${10 + it * 4}.00] ${jp[it]}" }
        val lookedUp = AtomicInteger()
        val again = CountDownLatch(1)
        fake.handler = { request ->
            val body = when {
                request.url.host != "lrclib.net" -> """{"title":"Demo","author_name":"Band"}"""
                request.url.queryParameter("track_name") == null || lookedUp.incrementAndGet() == 1 ->
                    """[{"trackName":"Demo","artistName":"Band","plainLyrics":"${jp.joinToString("\\n")}"}]"""
                else -> again.await().let { """[{"trackName":"Demo","artistName":"Band","syncedLyrics":"$synced"}]""" }
            }
            FakeSpotify.html(request, body)
        }
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window -> windows += window; emptyMap() }
        val answer = CompletableDeferred<Sung?>()
        singing.most = 1
        singing.answer = { answer.await() }
        openLyrics()
        waitUntil { lookedUp.get() == 2 }
        plays(positionMs = 0L, durationMs = 60_000L)
        waitUntil { singing.hears == 1 }
        val atStart = startedAt
        again.countDown()
        waitUntil { lineStarts().firstOrNull() == 10_000L }
        answer.complete(Sung(atStart, listOf(HeardWord(jp[0], 6_000L + SungTiming.HEARD_LATE_MS))))
        waitUntil { windows.isNotEmpty() }
        assertTrue("retimed lyrics should skip hybrid alignment", windows.all { it == null })
    }

    @Test
    fun untimedAlignmentSkipsWhenLyricsDismissedBeforeAlignmentCheck() {
        val jp = listOf("さくらのはなびらまいおちて", "青空に光る星を見上げて")
        lines = jp
        untimedWords(seconds = 60)
        val windows = mutableListOf<AlignmentWindow?>()
        singing.onAlign = { window -> windows += window; emptyMap() }
        singing.most = 1
        singing.answer = {
            val atStart = startedAt
            model().dismissLyrics()
            Sung(atStart, listOf(HeardWord(jp[0], 6_000L + SungTiming.HEARD_LATE_MS)))
        }
        openLyrics()
        plays(positionMs = 0L, durationMs = 60_000L)
        waitUntil { windows.isNotEmpty() }
        assertTrue("dismissed lyrics should skip hybrid alignment", windows.all { it == null })
    }

    /** whisper.cpp, answering what a test says. */
    private class FakeSinging : SingingHearing {
        val languages: MutableList<String?> = CopyOnWriteArrayList()

        @Volatile
        var answer: suspend () -> Sung? = { null }

        @Volatile
        var onAlign: (suspend (AlignmentWindow?) -> Map<Int, Long>)? = null

        @Volatile
        var missing = false

        /** The most whiles heard: past them, it hears on till it's stopped, so a test can look at what the first gave. */
        @Volatile
        var most = MOST_HEARS

        val hears get() = languages.size

        override val missesModel get() = missing
        override val heardNoSound = false

        override suspend fun fetchModel() = false
        override suspend fun fetchModelIfAllowed() = false

        override suspend fun hear(
            language: String?,
            readings: (suspend (Sung) -> ReadingWindow?)?,
            align: (suspend (Sung) -> AlignmentWindow?)?,
            first: (suspend (Sung) -> Boolean)?,
        ): Sung? {
            languages += language
            if (hears > most) awaitCancellation()
            val base = (if (missing) null else answer()) ?: return null
            val aligned = align?.let { cb -> onAlign?.invoke(cb(base)) }.orEmpty()
            val sung = if (aligned.isEmpty()) base else base.copy(aligned = aligned)
            readings?.invoke(sung)
            return sung
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val SONG_MS = 40_000L
        const val COVER = "https://example.com/demo.jpg"
        const val FIFTEEN_MINUTES_MS = 15 * 60_000L

        /** More whiles than any test hears, past which a hearing that never ends would stop. */
        const val MOST_HEARS = 100
    }
}

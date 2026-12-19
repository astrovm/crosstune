package com.astrovm.crosstune

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A song with no words found, heard for a voice before it's reported: only a song someone sings has
 * words to miss, and one taken for an instrumental by its genre alone is sung after all when one's heard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h900dp")
class UnsungTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private val playback = FakePlayback().apply { access = true }
    private val singing = Hearing()
    private val realSinging = MainActivity.singingFactory
    private val realSoundTap = MainActivity.soundTapFactory
    private val realPhone = MainActivity.phoneFactory

    /** What the phone is: a TV, or else what Android says. */
    @Volatile
    private var phone: Phone? = null
    private var link = "https://music.youtube.com/watch?v=sPmul8b17AU"

    /** The genre the store files the song under, or null when it doesn't list it. */
    @Volatile
    private var genre: String? = null

    /** The song's name, as the link names it. */
    @Volatile
    private var title = "Demo"

    /** What LRCLIB answers for it. */
    @Volatile
    private var lrclib = "[]"

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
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
        MainActivity.phoneFactory = { phone ?: realPhone(it) }
        freshSettings()
        File(app.cacheDir, "lookups.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        // The log is one for all the tests run together: what another test noted isn't this one's.
        TimingLog.clear()
        fake.handler = { request ->
            when (request.url.host) {
                "report.crosstune.cc" -> FakeSpotify.html(request, "", code = 204)
                "lrclib.net" -> if (offline) throw java.io.IOException("offline") else FakeSpotify.html(request, lrclib)
                "itunes.apple.com" -> FakeSpotify.html(request, genre?.let { """{"results":[{"trackId":7,"trackName":"$title","artistName":"Band","primaryGenreName":"$it","trackTimeMillis":200000}]}""" } ?: """{"results":[]}""")
                else -> FakeSpotify.html(request, """{"title":"$title","author_name":"Band"}""")
            }
        }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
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
        MainActivity.milkdropFactory = ::NativeMilkdrop
        MainActivity.soundTapFactory = realSoundTap
        MainActivity.lyricsBusyPauseMs = LYRICS_BUSY_PAUSE_MS
        MainActivity.lookAheadLyrics = true
        MainActivity.listenAlongPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.quietPauseMs = MainViewModel.LISTEN_ALONG_PAUSE_MS
        MainActivity.singingFactory = realSinging
        MainActivity.phoneFactory = realPhone
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Set up, with nothing opened before. */
    private fun freshSettings() {
        prefs().edit().clear().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false)
            .putBoolean("play_right_away", false).putBoolean("visuals", false).putBoolean("auto_reports", true).commit()
    }

    private fun model() = ViewModelProvider(checkNotNull(controller) { "Expected controller to be non-null" }.get())[MainViewModel::class.java]

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(TIMEOUT_MS, condition)

    private fun problems() = fake.requestedUrls.indices.filter { fake.requestedUrls[it] == ReportSender.URL }.map { JSONObject(fake.requestBodies[it]).optString("problem") }

    private fun shows(description: Int) = composeRule.onAllNodes(hasContentDescription(app.getString(description))).fetchSemanticsNodes().isNotEmpty()

    /** The music app plays the song, or pauses it. */
    private fun plays(playing: Boolean = true) {
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = playing), "YouTube Music", canSeek = true)
        // Often before the screen opens.
        composeRule.settle(controller?.get())
    }

    /** The song's words looked for while it plays, till it's said to have none, as [shown] says. */
    private fun openLyrics(shown: Int = R.string.lyrics_none) = openLyrics { shows(shown) }

    /** The song's words looked for while it plays, till [done]. */
    private fun openLyrics(done: () -> Boolean) {
        plays()
        openAnywhere(done)
    }

    /** Time passes, [ms] of it. */
    private fun passes(ms: Long) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        composeRule.waitForIdle()
    }

    private val voice = Sung(0, listOf(HeardWord("Hold", 100), HeardWord("the", 400), HeardWord("light", 700)))
    private val music = Sung(0, listOf(HeardWord("[Music]", 0)))

    @Test
    fun aSongWithNoWordsFoundIsReportedOnceSomeoneIsHeardSingingIt() {
        singing.answers = listOf(music, null, voice)
        openLyrics()
        waitUntil { singing.hears == 1 }
        assertTrue(TimingLog.lastMinute().contains("no words, likely instrumental false, a voice is listened for"))
        // Nothing goes while it may be music alone.
        assertEquals(emptyList<String>(), problems())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { singing.hears == 2 }
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(3, singing.hears)
        assertTrue(shows(R.string.lyrics_none))
        // Heard, it isn't heard again.
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(3, singing.hears)
    }

    @Test
    fun aSongTheAppPlaysIsHeardForAVoiceThoughWhatsOnThePhoneIsYetToBeSaid() {
        // Words looked up quicker than the phone says what it plays: the app's asked whether it plays the song, as it is for held words.
        playback.nowPlayingLate.value = true
        singing.answers = listOf(voice)
        openLyrics()
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(1, singing.hears)
    }

    @Test
    fun aSongNoOneIsHeardSingingHasNoWordsToReport() {
        singing.answers = listOf(music)
        openLyrics()
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == MainViewModel.VOICE_TRIES }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aWhileHeardAsItStopsIsHeardAgainOnceItPlays() {
        singing.answers = listOf(music)
        // Paused as it's heard: the music app says so before the while is in.
        singing.before = { playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true) }
        openLyrics()
        waitUntil { singing.hears == 1 }
        singing.before = {}
        singing.answers = listOf(voice)
        assertEquals(emptyList<String>(), problems())
        plays()
        waitUntil { problems() == listOf("no_lyrics") }
        // The first while didn't count: it's heard again from the start.
        assertEquals(2, singing.hears)
    }

    @Test
    fun withoutTheSpeechModelItIsReportedAsItAlwaysWas() {
        singing.missing = true
        openLyrics()
        waitUntil { problems() == listOf("no_lyrics") }
        // Failed once on GitHub with nothing heard (Issue #886), so what the app noted on the way says why.
        assertEquals(TimingLog.lastMinute(), 1, singing.hears)
        assertTrue(TimingLog.lastMinute(), "voice while 1: nothing heard, model missing true" in TimingLog.lastMinute())
    }

    @Test
    fun theSpeechModelDownloadingIsWaitedForBeforeTheSongIsTakenForOneItCantHear() {
        // On an unmetered network the model downloads by itself: the song may be an instrumental, so nothing goes till it's heard with it.
        singing.missing = true
        val landed = CompletableDeferred<Boolean>()
        singing.fetchedIfAllowed = { landed.await().also { if (it) singing.missing = false } }
        singing.answers = listOf(null, music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, singing.hears)
        landed.complete(true)
        // Heard again at once with it, then as often as any song.
        waitUntil { singing.hears == 2 }
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == 1 + MainViewModel.VOICE_TRIES }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(1 + MainViewModel.VOICE_TRIES, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aVoiceCheckStartedAgainWaitsOnTheSpeechModelDownloadAlreadyRunning() {
        singing.missing = true
        val landed = CompletableDeferred<Boolean>()
        var fetches = 0
        singing.fetchedIfAllowed = {
            fetches++
            landed.await().also { if (it) singing.missing = false }
        }
        singing.answers = listOf(null, null, music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        // Out of sight and back while it downloads: the check starts again, and waits on the same download.
        composeRule.runOnIdle {
            model().pauseFollowingNext()
            model().resumeFollowingNext()
        }
        waitUntil { singing.hears == 2 }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, fetches)
        landed.complete(true)
        waitUntil { singing.hears == 3 }
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == 2 + MainViewModel.VOICE_TRIES }
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, fetches)
    }

    @Test
    fun aSpeechModelDownloadTakenOverByHandIsWaitedForInstead() {
        singing.missing = true
        var autoCancelled = false
        singing.fetchedIfAllowed = {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                autoCancelled = true
                throw e
            }
        }
        val landed = CompletableDeferred<Boolean>()
        singing.fetched = { landed.await().also { if (it) singing.missing = false } }
        singing.answers = listOf(null, music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        // Pressed while it waits, as the offer can still show from a song on mobile data: the download it waited on
        // stops, and the one by hand is waited on instead.
        composeRule.runOnIdle { model().fetchSingingModel() }
        waitUntil { autoCancelled }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, singing.hears)
        landed.complete(true)
        waitUntil { singing.hears == 2 }
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == 1 + MainViewModel.VOICE_TRIES }
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aSpeechModelDownloadByHandThatFinishesBeforeTheVoiceCheckResumesStillHearsTheSong() {
        singing.missing = true
        var modelReady = false
        singing.fetchedIfAllowed = { awaitCancellation() }
        // Completes eagerly inside fetchSingingModel() before automatic.cancel() wakes voiceJob;
        // real SingingListener only clears missesModel on the next hear().
        singing.fetched = {
            modelReady = true
            true
        }
        singing.before = { if (modelReady) singing.missing = false }
        singing.answers = listOf(null, music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        composeRule.runOnIdle { model().fetchSingingModel() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        waitUntil { singing.hears == 2 }
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == 1 + MainViewModel.VOICE_TRIES }
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aVoiceCheckWhileTheSpeechModelComesByHandWaitsForIt() {
        singing.answers = listOf(music, null, music)
        var autoFetches = 0
        singing.fetchedIfAllowed = {
            autoFetches++
            false
        }
        val landed = CompletableDeferred<Boolean>()
        singing.fetched = { landed.await().also { if (it) singing.missing = false } }
        openLyrics()
        waitUntil { singing.hears == 1 }
        // Between whiles, the model goes missing and is asked for by hand.
        singing.missing = true
        composeRule.runOnIdle { model().fetchSingingModel() }
        passes(MainViewModel.VOICE_PAUSE_MS)
        // The next while misses it: none is fetched beside the one by hand, which is waited for.
        waitUntil { singing.hears == 2 }
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(emptyList<String>(), problems())
        assertEquals(0, autoFetches)
        landed.complete(true)
        waitUntil { singing.hears == 3 }
        assertEquals(emptyList<String>(), problems())
        assertEquals(0, autoFetches)
    }

    @Test
    fun aSpeechModelDownloadClosedWhileWaitedForLeavesTheSongTakenForOneItCantHear() {
        singing.missing = true
        singing.fetchedIfAllowed = { awaitCancellation() }
        singing.fetched = { awaitCancellation() }
        openLyrics()
        waitUntil { singing.hears == 1 }
        composeRule.runOnIdle { model().fetchSingingModel() }
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(emptyList<String>(), problems())
        // Not wanted after all: without it, it's reported as it always was.
        composeRule.runOnIdle { model().closeSingingModel() }
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(1, singing.hears)
    }

    @Test
    fun aSongPausedWhileTheSpeechModelDownloadsIsHeardOnceItPlaysAgain() {
        singing.missing = true
        val landed = CompletableDeferred<Boolean>()
        singing.fetchedIfAllowed = { landed.await().also { if (it) singing.missing = false } }
        singing.answers = listOf(null, music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        plays(playing = false)
        landed.complete(true)
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        // Paused when the model lands, the mic stays shut.
        assertEquals(1, singing.hears)
        plays()
        waitUntil { singing.hears == 2 }
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun withNoSoundToHearItIsReportedAsItAlwaysWas() {
        // The phone turned all the way down gives no sound: neither a voice nor music without one.
        singing.noSound = true
        openLyrics()
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(1, singing.hears)
    }

    @Test
    fun withoutTheMicrophoneItIsReportedAsItAlwaysWas() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        openLyrics()
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(0, singing.hears)
        assertTrue(TimingLog.lastMinute().contains("no words, likely instrumental false, a voice can't be heard"))
    }

    @Test
    fun withReportsOffOnlyASongTakenForAnInstrumentalIsHeard() {
        prefs().edit().putBoolean("auto_reports", false).commit()
        singing.answers = listOf(voice)
        openLyrics()
        passes(MainViewModel.VOICE_PAUSE_MS)
        // A voice heard would change nothing, so none is listened for.
        assertEquals(0, singing.hears)
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        genre = "Jazz"
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        passes(MainViewModel.VOICE_PAUSE_MS)
        // Heard sung, it shows no words found, and still nothing goes.
        waitUntil { shows(R.string.lyrics_none) }
        assertEquals(2, singing.hears)
        assertEquals(emptyList<String>(), problems())
        // So is one LRCLIB marks instrumental.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        genre = null
        markedOnLrclib()
        // The fake answers by how many times it was heard in all: this third open hears music first.
        singing.answers = listOf(music, voice, music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { shows(R.string.lyrics_none) }
        assertEquals(4, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun outOfSightTheListenStopsAndGoesOnOnceTheWordsAreBack() {
        singing.answers = listOf(music)
        openLyrics()
        waitUntil { singing.hears == 1 }
        model().pauseFollowingNext()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        // Out of sight, a while already started is not heard out.
        assertEquals(1, singing.hears)
        assertEquals(emptyList<String>(), problems())
        model().resumeFollowingNext()
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == MainViewModel.VOICE_TRIES }
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun leavingTheWordsStopsTheListen() {
        singing.answers = listOf(music, voice)
        openLyrics()
        waitUntil { singing.hears == 1 }
        model().dismissLyrics()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(1, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun withoutTheMicrophoneAListenThatWasWaitingDoesNotGoOn() {
        singing.answers = listOf(music, voice)
        // Paused as it's heard, so that while ends and the next one has to be allowed again.
        singing.before = { playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true) }
        openLyrics()
        waitUntil { singing.hears == 1 }
        passes(1)
        singing.before = {}
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        plays()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(1, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aMedleyOrAWholeConcertHasNoOneSongsWordsToMiss() {
        title = "Live 2007 (Recital Completo)"
        openLyrics()
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(0, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    /** LRCLIB's copies of the song, both marked instrumental. */
    private fun markedOnLrclib() {
        val copy = """{"trackName":"$title","artistName":"Band","instrumental":true}"""
        lrclib = "[$copy,$copy]"
    }

    @Test
    fun aSongLrclibMarksInstrumentalIsSungAfterAllWhenSomeoneIsHeard() {
        // Its copies may be marked wrongly, so it's heard as one taken for an instrumental by its genre is.
        markedOnLrclib()
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        assertEquals(emptyList<String>(), problems())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { problems() == listOf("no_lyrics") }
        assertTrue(shows(R.string.lyrics_none))
        assertFalse(shows(R.string.lyrics_instrumental))
    }

    /** LRCLIB's copies of the song: two marked instrumental, and one with its words, timed. */
    private fun markedOnLrclibWithWords() {
        val copy = """{"trackName":"$title","artistName":"Band","instrumental":true}"""
        lrclib = """[$copy,$copy,{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:01.00] Hold the light\n[00:10.00] Out in the rain"}]"""
    }

    private fun showsWords() = composeRule.onAllNodes(hasText("Hold the light", substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun useAccordian() {
        link = "https://music.apple.com/us/album/accordian/41655332?i=41655288"
        lrclib = accordianLyrics()
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/lookup") {
                FakeSpotify.html(request, ACCORDIAN_INSTRUMENTAL_LOOKUP)
            } else {
                answer(request)
            }
        }
        singing.answers = listOf(music)
    }

    @Test
    fun anInstrumentalOnAnInstrumentalsAlbumKeepsTheSungTwinsWordsOffScreen() {
        useAccordian()
        openLyrics { showsWords() || shows(R.string.lyrics_instrumental) }
        assertTrue("The instrumental screen should replace the sung recording's words", shows(R.string.lyrics_instrumental))
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        assertTrue(shows(R.string.lyrics_instrumental))
        assertFalse(showsWords())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun reopeningAnInstrumentalAlbumChecksLyricsTheOldAppShowed() {
        useAccordian()
        lrclib = JSONArray(lrclib).apply { remove(1); remove(0) }.toString()
        openLyrics(::showsWords)
        checkNotNull(controller).destroyAndSettle()
        controller = null
        assertEquals("Madvillainy Instrumentals", HistoryStore(prefs()).load().single().metadata.instrumentalAlbum)

        // The last app saved what it showed with the lyrics cache version before the title check.
        val disk = LookupCache(File(app.cacheDir, "kept_words.json"), Dispatchers.Unconfined)
        runBlocking {
            val (key, json) = disk.entries().single()
            val words = requireNotNull(KeptWords.from(json))
            disk.keep(key, words.copy(madeWith = words.madeWith.replaceBefore(',', "[18")).json())
        }
        File(app.cacheDir, "lyrics.json").delete()
        lrclib = accordianLyrics()
        val requests = fake.requestedUrls.size
        TimingLog.clear()
        openLyrics { showsWords() || shows(R.string.lyrics_instrumental) }
        assertTrue("${model().uiState.lyricsFor} ${fake.requestedUrls.drop(requests)} ${TimingLog.lastMinute()}", shows(R.string.lyrics_instrumental))
        assertFalse(showsWords())
    }

    @Test
    fun closingAnOfflineFallbackStillLetsTheNextOpenRefreshTheSheet() {
        useAccordian()
        plays()
        openCard()
        val song = checkNotNull(model().uiState.result)
        val cache = LookupCache(File(app.cacheDir, "lyrics.json"), Dispatchers.Unconfined)
        runBlocking { cache.keep("18\u0000${RecordingKey.of(song)}", """{"words":"Older sheet","lines":[]}""") }
        controller?.destroyAndSettle()
        controller = null

        val answer = fake.handler
        fake.handler = { request -> throw IOException("Offline: ${request.url.host}") }
        tapLyrics()
        waitUntil { model().uiState.lyrics == "Older sheet" && !model().findingWords }
        composeRule.runOnIdle { model().dismissLyrics() }
        fake.handler = answer
        val before = fake.requestedUrls.count { "lrclib.net" in it }
        tapLyricsButton()
        waitUntil { model().uiState.lyricsInstrumental || model().uiState.lyrics.isNotBlank() }
        assertTrue(model().uiState.lyricsInstrumental)
        assertTrue(fake.requestedUrls.count { "lrclib.net" in it } > before)
    }

    @Test
    fun aRecentRowFromBeforeAlbumMetadataRecoversTheAlbum() {
        reopenOldAccordian { composeRule.onNode(hasText("Accordian") and hasClickAction() and !hasTestTag(NOW_PLAYING_TAG)).performClick() }
    }

    @Test
    fun pastingALinkKeptBeforeAlbumMetadataRecoversTheAlbum() {
        reopenOldAccordian { composeRule.runOnIdle { model().pasteLink(link) } }
    }

    @Test
    fun aSparseAlbumLookupKeepsTheSavedTrackDetails() {
        useAccordian()
        val cover = "https://example.com/accordian.jpg"
        prefs().edit().putString(
            HistoryStore.KEY_HISTORY,
            """[{"service":"APPLE_MUSIC","type":"TRACK","id":"41655288","url":"$link","region":"us",
              "title":"Accordian","artist":"Madlib & Madvillain","artwork":"$cover","length":113867}]"""
        ).commit()
        val ordinaryAnswer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/lookup") {
                FakeSpotify.html(request, """{"results":[{"trackName":"Accordian (store title)","collectionName":"Madvillainy Instrumentals"}]}""")
            } else {
                ordinaryAnswer(request)
            }
        }
        plays()
        openCard()
        waitUntil { !model().lookingUp }
        val expected = MusicMetadata("Accordian", "Madlib & Madvillain", artworkUrl = cover, lengthMs = 113_867, album = "Madvillainy Instrumentals")
        assertEquals(expected, model().uiState.result)
        assertEquals(expected, HistoryStore(prefs()).load().single().metadata)
        openCachedAccordianLyrics()
        assertTrue(model().uiState.lyricsInstrumental)
    }

    @Test
    fun anOldDeezerPlaylistFindsItsTracksAlbumsBeforeTheyPlay() {
        val playlist = "https://www.deezer.com/playlist/123"
        val track = "https://www.deezer.com/track/456"
        val deezer = MusicService.DEEZER
        shadowOf(app.packageManager).installPackage(installedApp(deezer.packageName, "Deezer"))
        val cover = "https://example.com/old-cover.jpg"
        lrclib = accordianLyrics()
        singing.answers = listOf(music)
        prefs().edit().putString("default_target", deezer.name).putString(
            HistoryStore.KEY_HISTORY,
            """[{"service":"DEEZER","type":"PLAYLIST","id":"123","url":"$playlist","title":"Old Mix",
              "tracks":[["Accordian","Madlib & Madvillain","$cover",""],["An older track","Band","$cover",""]]}]"""
        ).commit()
        val ordinaryAnswer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/playlist/123") {
                FakeSpotify.html(request, """{"title":"Old Mix","tracks":{"data":[
                  {"id":456,"title":"Accordian","duration":114,"artist":{"name":"Madlib & Madvillain"},"album":{"title":"Madvillainy Instrumentals"}},
                  {"id":789,"title":"Accordian","artist":{"name":"Another Artist"},"album":{"title":"Other Album"}}
                ]}}""")
            } else {
                ordinaryAnswer(request)
            }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        waitUntil { model().uiState.history.isNotEmpty() }
        composeRule.onNode(hasText("Old Mix") and hasClickAction()).performClick()
        waitUntil { model().uiState.result != null && !model().lookingUp }
        composeRule.onNode(hasText("Accordian") and hasClickAction()).performScrollTo().performClick()
        waitUntil { shadowOf(app).peekNextStartedActivity() != null }
        val opened = shadowOf(app).nextStartedActivity.dataString

        val played = MusicMetadata("Accordian", "Madlib & Madvillain", url = track, lengthMs = 114_000, recordingId = "${deezer.packageName}:456")
        val otherTrack = played.copy(url = "https://www.deezer.com/track/789", recordingId = "${deezer.packageName}:789")
        playback.onThePhone = Heard.Song(otherTrack, null, app = deezer.packageName)
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "Deezer", canSeek = true, appPackage = deezer.packageName)
        waitUntil { model().uiState.playingNow?.song?.url == otherTrack.url }
        composeRule.runOnIdle { model().peekPlayingNow() }
        waitUntil { model().uiState.player?.song?.url == otherTrack.url }
        assertNull(model().uiState.player?.song?.album)
        composeRule.runOnIdle { model().closePlayer() }

        playback.onThePhone = Heard.Song(played, null, app = deezer.packageName)
        waitUntil { model().uiState.playingNow?.song?.url == track }
        composeRule.runOnIdle { model().openPlayingNow() }
        val words = hasContentDescription(app.getString(R.string.lyrics_button)) and hasClickAction()
        waitUntil { model().uiState.player != null && composeRule.onAllNodes(words).fetchSemanticsNodes().size == 1 }
        composeRule.onNode(words).performClick()
        waitUntil { model().uiState.lyricsInstrumental || model().uiState.lyrics.isNotBlank() }
        assertTrue("Expected the instrumental to hold the sung sheet. ${model().uiState.lyricsFor}", model().uiState.lyricsInstrumental)
        assertFalse(showsWords())
        assertEquals(track, opened)

        val saved = HistoryStore(prefs()).load().first { it.link.url == playlist }
        assertEquals(listOf("Accordian", "An older track"), saved.metadata.tracks.map { it.title })
        assertEquals(cover, saved.metadata.tracks.first().artworkUrl)
        assertEquals(track, saved.metadata.tracks.first().url)
        assertEquals(114_000L, saved.metadata.tracks.first().lengthMs)
        assertEquals("Madvillainy Instrumentals", saved.metadata.tracks.first().album)
        assertTrue(saved.albumChecked)
        composeRule.runOnIdle { model().showHistoryEntry(saved) }
        waitUntil { !model().lookingUp }
        composeRule.runOnIdle { model().pasteLink(playlist) }
        waitUntil { !model().lookingUp }
        assertEquals(1, fake.requestedUrls.count { "api.deezer.com/playlist/123" in it })
    }

    private fun openCachedAccordianLyrics() {
        tapLyricsButton()
        waitUntil { model().uiState.lyricsInstrumental || model().uiState.lyrics.isNotBlank() }
    }

    private fun saveOldAccordian() {
        prefs().edit().putString(
            HistoryStore.KEY_HISTORY,
            """[{"service":"APPLE_MUSIC","type":"TRACK","id":"41655288","url":"$link","region":"us",
                "title":"Accordian","artist":"Madlib & Madvillain","length":113867,"tracks":[],"destinations":{}}]"""
        ).commit()
    }

    @Test
    fun aRecentTrackRetriesTheAlbumAfterFailureThenKeepsAnAnswerWithNoAlbum() {
        useAccordian()
        saveOldAccordian()
        var lookups = 0
        val otherAnswer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "itunes.apple.com" && request.url.encodedPath == "/lookup") {
                lookups++
                if (lookups < 3) throw IOException("Lookup unavailable")
                FakeSpotify.html(request, """{"results":[{"trackName":"Accordian","artistName":"Madlib & Madvillain"}]}""")
            } else {
                otherAnswer(request)
            }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        waitUntil { model().uiState.history.isNotEmpty() }
        fun recent() {
            composeRule.runOnIdle { model().showHistoryEntry(model().uiState.history.single()) }
            waitUntil { model().uiState.result?.title == "Accordian" && !model().lookingUp }
        }
        fun paste() {
            composeRule.runOnIdle { model().pasteLink(link) }
            waitUntil { model().uiState.result?.title == "Accordian" && !model().lookingUp }
        }

        composeRule.runOnIdle { model().connectionChanged(online = false) }
        recent()
        paste()
        assertEquals(0, lookups)
        assertFalse(HistoryStore(prefs()).load().single().albumChecked)
        composeRule.runOnIdle { model().connectionChanged(online = true) }
        recent()
        paste()
        assertEquals(2, lookups)
        assertFalse(HistoryStore(prefs()).load().single().albumChecked)
        recent()
        assertEquals(3, lookups)
        val checked = HistoryStore(prefs()).load().single()
        assertTrue(checked.albumChecked)
        assertEquals(null, checked.metadata.album)
        paste()
        assertEquals(3, lookups)
    }

    @Test
    fun anOldSavedAlbumCanRetryItsLookupAfterAnOfflineOpenAndAFailure() {
        val url = "https://www.deezer.com/album/123"
        val album = "Madvillainy Instrumentals"
        prefs().edit().putString(
            HistoryStore.KEY_HISTORY,
            """[{"service":"DEEZER","type":"ALBUM","id":"123","url":"$url","title":"$album",
              "tracks":[["Accordian","Madlib & Madvillain","https://example.com/cover.jpg",""]]}]"""
        ).commit()
        var lookups = 0
        val ordinaryAnswer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com" && request.url.encodedPath == "/album/123") {
                lookups++
                if (lookups == 1) throw IOException("Lookup unavailable")
                FakeSpotify.html(request, """{"title":"$album","tracks":{"data":[
                  {"id":456,"title":"Accordian","duration":114,"artist":{"name":"Madlib & Madvillain"}}
                ]}}""")
            } else {
                ordinaryAnswer(request)
            }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        waitUntil { model().uiState.history.isNotEmpty() }
        fun saved() = HistoryStore(prefs()).load().single()
        fun reopen() {
            composeRule.runOnIdle { model().pasteLink(url) }
            waitUntil { model().uiState.result?.title == album && !model().lookingUp }
        }

        val old = saved()
        fun assertStillUnchecked() {
            val entry = saved()
            assertEquals(old.metadata, entry.metadata)
            assertFalse(entry.albumChecked)
            val stored = JSONArray(prefs().getString(HistoryStore.KEY_HISTORY, null))
            assertFalse(stored.getJSONObject(0).has("album"))
        }
        assertFalse(old.albumChecked)
        composeRule.runOnIdle { model().connectionChanged(online = false) }
        reopen()
        assertEquals(0, lookups)
        assertStillUnchecked()

        composeRule.runOnIdle { model().connectionChanged(online = true) }
        reopen()
        assertEquals(1, lookups)
        assertStillUnchecked()

        reopen()
        assertEquals(2, lookups)
        assertEquals(album, model().uiState.result?.tracks?.single()?.album)
        assertEquals(album, saved().metadata.tracks.single().album)
        assertTrue(saved().albumChecked)
        reopen()
        assertEquals(2, lookups)
    }

    private fun reopenOldAccordian(select: () -> Unit) {
        useAccordian()
        saveOldAccordian()
        playback.onThePhone = Heard.Song(
            MusicMetadata("Accordian", "Madlib & Madvillain", url = link, lengthMs = 113_867, recordingId = "player:41655288"),
            appleMusicId = null
        )
        plays()
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        waitUntil { model().uiState.history.isNotEmpty() }
        select()
        waitUntil { model().uiState.result?.title == "Accordian" && !model().lookingUp }
        assertEquals("Madvillainy Instrumentals", HistoryStore(prefs()).load().single().metadata.instrumentalAlbum)
        tapLyricsButton()
        waitUntil { model().uiState.lyricsInstrumental || model().uiState.lyrics.isNotBlank() }
        assertTrue(model().uiState.lyricsInstrumental)
        composeRule.runOnIdle { model().dismissLyrics() }
        val asked = fake.requestedUrls.count { "itunes.apple.com/lookup" in it }
        composeRule.runOnIdle { model().pasteLink(link) }
        waitUntil { !model().lookingUp }
        assertEquals(asked, fake.requestedUrls.count { "itunes.apple.com/lookup" in it })
    }

    @Test
    fun wordsFoundForASongLrclibMarksInstrumentalShowOnceSomeoneIsHeardSingingIt() {
        // Marks can be wrong, and a sung song mustn't lose its words over them.
        markedOnLrclibWithWords()
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        assertFalse(showsWords())
        assertTrue(TimingLog.lastMinute().contains("LRCLIB or the title says no one sings in it: a voice is listened for before its words show"))
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { showsWords() }
        assertFalse(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun wordsFoundForASongLrclibMarksInstrumentalStayHiddenWhenNoOneIsHeard() {
        markedOnLrclibWithWords()
        singing.answers = listOf(music)
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES - 1) { passes(MainViewModel.VOICE_PAUSE_MS) }
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
        assertTrue(shows(R.string.lyrics_instrumental))
        assertFalse(showsWords())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun wordsHeldWithoutTheSpeechModelShowAtOnceAndTheModelIsFetchedForNextTime() {
        markedOnLrclibWithWords()
        singing.missing = true
        var autoFetches = 0
        singing.fetchedIfAllowed = {
            autoFetches++
            awaitCancellation()
        }
        openLyrics(::showsWords)
        waitUntil { autoFetches == 1 }
        assertEquals(1, singing.hears)
        assertFalse(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun wordsFoundForASongLrclibMarksInstrumentalShowWhereNoVoiceCanBeHeard() {
        // Without the microphone, a mark alone can't say no one sings: the words show at once.
        markedOnLrclibWithWords()
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        openLyrics(::showsWords)
        assertEquals(0, singing.hears)
        assertFalse(shows(R.string.lyrics_instrumental))
        // Nor without the speech model, once that's known.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        singing.missing = true
        openLyrics(::showsWords)
        assertEquals(1, singing.hears)
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aSongWhoseTitleSaysNoOneSingsInItShowsItsWordsOnceSomeoneIsHeardSingingIt() {
        // A title can say so wrongly too, "Song - Live at the Instrumental Hall".
        title = "Demo (Instrumental)"
        lrclib = """[{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:01.00] Hold the light\n[00:10.00] Out in the rain"}]"""
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        assertFalse(showsWords())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { showsWords() }
        assertFalse(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun aSongWhoseTitleSaysNoOneSingsInItWithNoWordsAnywhereIsReportedOnceSomeoneIsHeard() {
        title = "Demo (Instrumental)"
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { problems() == listOf("no_lyrics") }
        assertTrue(shows(R.string.lyrics_none))
    }

    @Test
    fun aSongWhoseTitleSaysNoOneSingsInItShowsItsWordsWhereNoVoiceCanBeHeard() {
        title = "Demo (Instrumental)"
        lrclib = """[{"trackName":"$title","artistName":"Band","plainLyrics":"Hold the light"}]"""
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        openLyrics(::showsWords)
        assertEquals(0, singing.hears)
        // Nor without the speech model.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        singing.missing = true
        openLyrics(::showsWords)
        assertEquals(1, singing.hears)
        assertFalse(shows(R.string.lyrics_instrumental))
        // Shown untimed, they're reported so, as on main, and not as missing.
        assertFalse("no_lyrics" in problems())
    }

    @Test
    fun wordsHeldForAMarkShowWhenTheListenHearsNothing() {
        // Review of PR #919: the model hears nothing, four times, with a model and sound. On main the words show at once.
        markedOnLrclibWithWords()
        singing.answers = listOf(null)
        openLyrics(::showsWords)
        assertEquals(1, singing.hears)
        assertFalse(shows(R.string.lyrics_instrumental))
        passes(MainViewModel.HELD_MS)
        assertTrue(showsWords())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun untimedWordsShownAfterALateVoiceAreReportedOnlyWhenTheyShow() {
        title = "Demo (Instrumental)"
        lrclib = """[{"trackName":"$title","artistName":"Band","plainLyrics":"Hold the light"}]"""
        singing.answers = List(MainViewModel.VOICE_TRIES) { music } + voice
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES - 1) { passes(MainViewModel.VOICE_PAUSE_MS) }
        assertFalse(showsWords())
        assertTrue(problems().isEmpty())
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        waitUntil { showsWords() && problems() == listOf("no_timing") }
    }

    @Test
    fun aVoiceAfterTheFirstFourWindowsBringsBackTheWords() {
        hiddenAfterFourWindows()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertTrue("A later window should hear the voice", showsWords())
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
    }

    @Test
    fun aPauseWhileHeldWordsAreHeardLaterGoesOnWhereItWas() {
        hiddenAfterFourWindows()
        plays(playing = false)
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        // Played again, it's heard later as before: the four whiles already said no one sings, and it isn't said again.
        fun saidNoOneSings() = Regex("held words, the listen: NO_VOICE").findAll(TimingLog.lastMinute()).count()
        val said = saidNoOneSings()
        plays()
        assertEquals(TimingLog.lastMinute(), said, saidNoOneSings())
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertTrue("A later window should hear the voice", showsWords())
    }

    @Test
    fun aLaterVoiceIsHeardAfterAnEmptyAndATimedOutWindow() {
        hiddenAfterFourWindows()
        singing.answers = List(MainViewModel.VOICE_TRIES) { music } + listOf(null, music, voice)
        singing.before = {
            if (singing.hears == MainViewModel.VOICE_TRIES + 2) awaitCancellation()
        }
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
        assertFalse(showsWords())
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 2, singing.hears)
        passes(MainViewModel.HELD_MS)
        assertFalse(showsWords())
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 3, singing.hears)
        assertTrue(showsWords())
    }

    @Test
    fun aLaterVoiceIsHeardWhenTheSongsCoverArrives() {
        hiddenAfterFourWindows()
        val shown = requireNotNull(model().uiState.lyricsFor)
        val cover = "https://example.com/demo.jpg"
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "api.deezer.com") {
                FakeSpotify.html(request, """{"data":[{"title":"Demo","artist":{"name":"Band"},"album":{"cover_big":"$cover"}}]}""")
            } else answer(request)
        }
        // Deliver the same cover lookup that runs when playback first names the song.
        composeRule.runOnIdle {
            val session = MainViewModel::class.java.getDeclaredField("lyricsSession").apply { isAccessible = true }.get(model())
            LyricsSession::class.java.getDeclaredMethod("remember", Heard.Song::class.java)
                .apply { isAccessible = true }.invoke(session, Heard.Song(shown, null))
        }
        waitUntil { model().uiState.lyricsFor?.artworkUrl == cover }
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
        assertTrue(showsWords())
        assertEquals(cover, model().uiState.lyricsFor?.artworkUrl)
    }

    @Test
    fun aLaterVoiceIsNotListenedForWithTheLyricsClosed() {
        hiddenAfterFourWindows()
        model().dismissLyrics()
        composeRule.waitForIdle()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        assertFalse(showsWords())
    }

    @Test
    fun aLaterVoiceWaitsUntilCrosstuneIsInSightAgain() {
        hiddenAfterFourWindows()
        model().pauseFollowingNext()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
        assertFalse(showsWords())
        model().resumeFollowingNext()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertTrue(showsWords())
    }

    @Test
    fun pausingPlaybackStopsAnActiveCheckForALaterVoice() {
        hiddenAfterFourWindows()
        val stopped = CompletableDeferred<Unit>()
        singing.before = {
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        passes(MainViewModel.VOICE_PAUSE_MS)
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
        plays(playing = false)
        assertTrue(stopped.isCompleted)
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertFalse(showsWords())
        assertEquals(MainViewModel.VOICE_TRIES + 1, singing.hears)
        singing.before = {}
        plays()
        passes(MainViewModel.VOICE_PAUSE_MS * 2)
        assertTrue(showsWords())
    }

    private fun hiddenAfterFourWindows() {
        markedOnLrclibWithWords()
        singing.answers = List(MainViewModel.VOICE_TRIES) { music } + voice
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES - 1) { passes(MainViewModel.VOICE_PAUSE_MS) }
        assertFalse(showsWords())
        assertEquals(MainViewModel.VOICE_TRIES, singing.hears)
    }

    @Test
    fun heldWordsGiveTheFourthVoiceWindowTimeToFinish() {
        markedOnLrclibWithWords()
        val window = SingingListener.SECONDS * 1_000L + 6_000
        singing.answers = listOf(music)
        singing.before = { kotlinx.coroutines.delay(window) }
        val beforeFour = openFourthVoiceWindow(window)
        passes(MainViewModel.HELD_MS - beforeFour + 1_000)
        assertFalse("The fourth window is still decoding", showsWords())
        passes(window)
        assertTrue(TimingLog.lastMinute().contains("held words, the listen: NO_VOICE"))
        assertFalse(showsWords())
    }

    @Test
    fun aVoiceWindowThatNeverFinishesStillLetsTheHeldWordsShow() {
        markedOnLrclibWithWords()
        val extra = 6_000L
        val window = SingingListener.SECONDS * 1_000L + extra
        singing.answers = listOf(music)
        singing.before = {
            if (singing.hears == MainViewModel.VOICE_TRIES) awaitCancellation()
            kotlinx.coroutines.delay(window)
        }
        val beforeFour = openFourthVoiceWindow(window)
        passes(MainViewModel.HELD_MS - beforeFour + 1_000)
        assertFalse(showsWords())
        passes(extra * (MainViewModel.VOICE_TRIES - 1))
        assertTrue(showsWords())
        assertTrue(TimingLog.lastMinute().contains("held words, the listen: TIMED_OUT"))
    }

    private fun openFourthVoiceWindow(window: Long): Long {
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES - 1) {
            passes(window)
            passes(MainViewModel.VOICE_PAUSE_MS)
        }
        waitUntil { singing.hears == MainViewModel.VOICE_TRIES }
        return (MainViewModel.VOICE_TRIES - 1) * (window + MainViewModel.VOICE_PAUSE_MS)
    }

    @Test
    fun wordsHeldForAMarkShowOnceAListenTakesLongerThanOneDoes() {
        // Paused as it's heard, and not played again: no listen settles it, so the words show once one would have.
        markedOnLrclibWithWords()
        singing.answers = listOf(music)
        singing.before = { playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true) }
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        passes(MainViewModel.HELD_MS - 1_000)
        assertFalse(showsWords())
        passes(1_000)
        waitUntil { showsWords() }
        assertEquals(1, singing.hears)
        // Nor does a listen that never ends hide them.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        singing.reset()
        singing.hang = true
        openLyrics(shown = R.string.lyrics_instrumental)
        passes(MainViewModel.HELD_MS)
        waitUntil { showsWords() }
        assertFalse(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun wordsAMarkHoldsStayClosedOnceTheLyricsAreClosed() {
        // Review of PR #919: closed while a listen holds them, by back, down to the player, or a new link, nothing more is
        // looked up for them, and they don't come back, as on main.
        val closes = mapOf<String, (MainViewModel) -> Unit>("back" to { it.dismissLyrics() }, "player" to { it.lyricsToPlayer() }, "new link" to { it.clear() })
        for ((way, close) in closes) {
            controller?.destroyAndSettle()
            freshSettings()
            prefs().edit().putBoolean("lyrics_translation", true).commit()
            for (kept in listOf("kept_words.json", "lyrics.json", "lookups.json")) File(app.cacheDir, kept).delete()
            singing.reset()
            singing.hang = true
            markedOnLrclibWithWords()
            openLyrics(shown = R.string.lyrics_instrumental)
            close(model())
            composeRule.waitForIdle()
            val asked = fake.requestedUrls.size
            passes(MainViewModel.HELD_MS)
            assertEquals(way, emptyList<String>(), fake.requestedUrls.drop(asked))
            assertEquals(way, "", model().uiState.lyrics)
            assertEquals(way, null, model().uiState.lyricsFor)
            assertFalse(way, showsWords())
        }
    }

    @Test
    fun aSongWithNoWordsOpenedFromItsPlayerWhilePausedIsHeardOnceItPlays() {
        // Review of PR #919: a song that played, its words opened from its player while it's paused, has no words. It's
        // listened to once it plays again, and not reported before, as on main.
        singing.answers = listOf(music)
        openLyrics()
        model().lyricsToPlayer()
        plays(false)
        singing.reset()
        singing.answers = listOf(voice)
        model().playerLyrics()
        waitUntil { shows(R.string.lyrics_none) && !model().findingWords }
        assertEquals(emptyList<String>(), problems())
        assertEquals(0, singing.hears)
        plays()
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(1, singing.hears)
    }

    @Test
    fun aPhonePlayerWaitsForSingingBeforeItPreviewsMarkedWords() = playerPreviewWaitsForSinging()

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun aTvPlayerWaitsForSingingBeforeItPreviewsMarkedWords() {
        phone = Phone.TV
        playerPreviewWaitsForSinging()
    }

    @Test
    fun anOldSavedSheetIsCheckedBeforeThePlayerPreviewsIt() {
        useAccordian()
        playsAccordian()
        lrclib = JSONArray(lrclib).apply { remove(1); remove(0) }.toString()
        openAnywhere(::showsWords)
        checkNotNull(controller).destroyAndSettle()
        controller = null

        // The old display cache did not say whether a sheet was safe to preview.
        val disk = LookupCache(File(app.cacheDir, "kept_words.json"), Dispatchers.Unconfined)
        val keptKey = runBlocking {
            val (key, json) = disk.entries().single()
            disk.keep(key, JSONObject(json).apply { remove("canPreview") }.toString())
            key
        }
        val lookupCache = File(app.cacheDir, "lyrics.json")
        assertTrue(lookupCache.delete())
        val newFirst = "The newer line"
        val newSecond = "Another newer line"
        lrclib = lrclib.replace("Hold the light", newFirst).replace("Out in the rain", newSecond)
        MainActivity.lookAheadLyrics = true

        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        waitUntil { model().uiState.playingNow != null }
        assertEquals(keptKey, RecordingKey.of(checkNotNull(model().uiState.playingNow).song))
        composeRule.runOnIdle { model().peekPlayingNow() }
        val updatedPreview = hasText(newFirst) or hasText(newSecond)
        fun previewsNewWords() = composeRule.onAllNodes(updatedPreview).fetchSemanticsNodes().isNotEmpty()
        waitUntil { previewsNewWords() || previewsAccordian() }
        assertTrue(previewsNewWords())
        assertFalse(previewsAccordian())
    }

    private fun playsAccordian() {
        playback.onThePhone = Heard.Song(
            checkNotNull(MetadataParsers.appleMusic(JSONObject(ACCORDIAN_INSTRUMENTAL_LOOKUP), ItemType.TRACK)),
            null, app = MusicService.YOUTUBE_MUSIC.packageName
        )
        plays()
    }

    // The clock advances during the voice check, so the preview may show either line.
    private fun previewsAccordian() =
        composeRule.onAllNodes(hasText("Hold the light") or hasText("Out in the rain")).fetchSemanticsNodes().isNotEmpty()

    private fun playerPreviewWaitsForSinging() {
        MainActivity.lookAheadLyrics = true
        useAccordian()
        singing.answers = listOf(music, voice)
        playsAccordian()
        openCard()
        waitUntil { model().uiState.playingNow != null }
        composeRule.runOnIdle { model().openPlayingNow() }
        waitUntil { model().uiState.player != null && File(app.cacheDir, "lyrics.json").isFile }
        composeRule.waitForIdle()

        fun openWords() = composeRule.onNode(hasContentDescription(app.getString(R.string.lyrics_button)) and hasClickAction()).performClick()
        fun backToPlayer() = composeRule.runOnIdle { model().dismissLyrics() }
        fun reopenPlayer() = composeRule.runOnIdle {
            model().closePlayer()
            model().openPlayingNow()
        }

        assertFalse(previewsAccordian())

        singing.missing = true
        openWords()
        waitUntil { showsWords() && !model().findingWords }
        backToPlayer()
        assertFalse(previewsAccordian())
        reopenPlayer()
        assertFalse(previewsAccordian())

        singing.reset()
        singing.answers = listOf(music, voice)
        openWords()
        waitUntil { shows(R.string.lyrics_instrumental) && singing.hears == 1 }
        assertFalse(showsWords())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil(::showsWords)
        backToPlayer()
        waitUntil { model().uiState.lyricsFor == null && previewsAccordian() }
        reopenPlayer()
        waitUntil(::previewsAccordian)
    }

    /** How a listen for a voice ends, set up on the fake before the words open. */
    private enum class Outcome(val setUp: UnsungTest.() -> Unit) {
        VOICE({ singing.answers = listOf(music, voice) }),
        NO_VOICE({ singing.answers = listOf(music) }),
        NOTHING_HEARD({ singing.answers = listOf(null) }),
        NO_MODEL({ singing.missing = true }),
        NO_SOUND({ singing.noSound = true }),
        NO_MICROPHONE({ shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO) }),
        STOPPED({ singing.before = { playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true) } }),
        NEVER_ENDS({ singing.hang = true })
    }

    /** Where the song plays, set up before the words open. */
    private enum class Place(val setUp: UnsungTest.() -> Unit) {
        THIS_PHONE({ plays() }),
        ANOTHER_DEVICE({ playback.playing.value = null }),
        APP_NOT_SEEN({
            plays()
            playback.access = false
        }),
        OFFLINE({
            plays()
            offline = true
        }),
        TV({
            plays()
            phone = Phone.TV
        })
    }

    /** Lyric services can't be reached, as offline, and the words come from what's kept. */
    @Volatile
    private var offline = false

    @Test
    fun onlyAListenThatHearsMusicAndNoVoiceHidesWordsAMarkHolds() {
        // Review of PR #919: every way a listen ends, for both kinds of mark, wherever the song plays.
        val marks = mapOf("lrclib" to { title = "Demo"; markedOnLrclibWithWords() }, "title" to { title = "Demo (Instrumental)"; lrclib = """[{"trackName":"$title","artistName":"Band","syncedLyrics":"[00:01.00] Hold the light\n[00:10.00] Out in the rain"}]""" })
        for ((mark, marked) in marks) for (place in Place.entries) for (outcome in Outcome.entries) {
            val case = "$mark $place $outcome"
            controller?.destroyAndSettle()
            // Nothing kept from the case before: the song's name, its words, what was shown.
            freshSettings()
            for (kept in listOf("kept_words.json", "lyrics.json", "lookups.json")) File(app.cacheDir, kept).delete()
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            singing.reset()
            playback.access = true
            phone = null
            offline = false
            marked()
            // Offline, the words are the ones kept when they were found: found first, then the services go.
            if (place == Place.OFFLINE) {
                plays()
                openAnywhere { showsWords() || shows(R.string.lyrics_instrumental) }
                passes(MainViewModel.HELD_MS)
                checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
                File(app.cacheDir, "kept_words.json").delete()
                singing.reset()
            }
            place.setUp(this)
            outcome.setUp(this)
            try {
                openAnywhere { showsWords() || shows(R.string.lyrics_instrumental) }
            } catch (e: Throwable) {
                throw AssertionError("$case ${model().uiState} ${TimingLog.lastMinute()}", e)
            }
            repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
            passes(MainViewModel.HELD_MS)
            val listened = place in setOf(Place.THIS_PHONE, Place.OFFLINE, Place.TV) && outcome != Outcome.NO_MICROPHONE
            val hidden = listened && outcome == Outcome.NO_VOICE
            assertEquals("$case ${TimingLog.lastMinute()}", !hidden, showsWords())
            assertEquals(case, hidden, shows(R.string.lyrics_instrumental))
            if (hidden) assertTrue(case, singing.hears > MainViewModel.VOICE_TRIES)
            if (!listened) assertEquals(case, 0, singing.hears)
        }
    }

    /** The song's words opened, wherever it plays, till [done]. */
    private fun openAnywhere(done: () -> Boolean) {
        tapLyrics()
        waitUntil { done() && !model().findingWords }
    }

    /** The song's card opened from its link, and its words asked for. */
    private fun tapLyrics() {
        openCard()
        tapLyricsButton()
    }

    private fun openCard() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_SONG, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        waitUntil { model().uiState.result != null }
    }

    private fun tapLyricsButton() {
        val lyrics = hasText(app.getString(R.string.lyrics_button)) or hasContentDescription(app.getString(R.string.lyrics_button))
        waitUntil { composeRule.onAllNodes(lyrics).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(lyrics)[0].performScrollTo().performClick()
    }

    @Test
    fun aSongWithNoWordsFoundBeforeItsAppSaysItPlaysItIsStillHeardFirst() {
        // Failed now and then on GitHub (Issue #886): the lookup came back before following the app had said a thing.
        val said = CompletableDeferred<Unit>()
        playback.said = said
        singing.answers = listOf(voice)
        plays()
        tapLyrics()
        waitUntil { fake.requestedUrls.any { "lrclib.net" in it } }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        said.complete(Unit)
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(TimingLog.lastMinute(), 1, singing.hears)
    }

    @Test
    fun aSongWithNoWordsFoundSaysSoWhileItsAppIsStillAskedWhetherItPlaysIt() {
        // The app is asked only once no words are found, and may take a second to answer: what was found shows meanwhile.
        val said = CompletableDeferred<Unit>()
        playback.said = said
        singing.answers = listOf(voice)
        plays()
        val opened = SystemClock.uptimeMillis()
        tapLyrics()
        waitUntil { shows(R.string.lyrics_none) && !shows(R.string.lyrics_loading) }
        // Before the app answered, and before the wait for it ran out, which ends with this note.
        assertTrue(SystemClock.uptimeMillis() - opened < MainViewModel.APP_ASKED_MS)
        assertFalse(TimingLog.lastMinute(), "no words, likely" in TimingLog.lastMinute())
        assertFalse(said.isCompleted)
        assertEquals(0, singing.hears)
        // Once it says it plays the song, the song is still heard for a voice.
        said.complete(Unit)
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals(TimingLog.lastMinute(), 1, singing.hears)
    }

    @Test
    fun aSongTakenForAnInstrumentalByItsGenreIsSungAfterAllWhenSomeoneIsHeard() {
        genre = "Jazz"
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        assertEquals(emptyList<String>(), problems())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { problems() == listOf("no_lyrics") }
        assertTrue(shows(R.string.lyrics_none))
        assertFalse(shows(R.string.lyrics_instrumental))
    }

    @Test
    fun aSongTakenForAnInstrumentalStaysOneWhenNoOneIsHeardOrNothingCanBe() {
        genre = "Classical"
        singing.answers = listOf(music)
        openLyrics(shown = R.string.lyrics_instrumental)
        repeat(MainViewModel.VOICE_TRIES) { passes(MainViewModel.VOICE_PAUSE_MS) }
        waitUntil { singing.hears == MainViewModel.VOICE_TRIES }
        assertTrue(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
        // Without the speech model, it's taken for one as it always was.
        checkNotNull(controller) { "Expected controller to be non-null" }.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        singing.missing = true
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == MainViewModel.VOICE_TRIES + 1 }
        composeRule.waitForIdle()
        assertTrue(shows(R.string.lyrics_instrumental))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun untimedWordsInAWordlessGenreStayHiddenWithoutAVoice() {
        genre = "Jazz"
        lrclib = """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Hold the light\nOut in the rain"}]"""
        singing.answers = listOf(music)
        openLyrics(shown = R.string.lyrics_instrumental)
        waitUntil { singing.hears == 1 }
        repeat(MainViewModel.VOICE_TRIES - 1) { passes(MainViewModel.VOICE_PAUSE_MS) }
        assertTrue(shows(R.string.lyrics_instrumental))
        assertFalse(showsWords())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun untimedWordsInAWordlessGenreShowOnceAVoiceIsHeard() {
        genre = "Jazz"
        lrclib = """[{"trackName":"Demo","artistName":"Band","plainLyrics":"Hold the light\nOut in the rain"}]"""
        singing.answers = listOf(music, voice)
        openLyrics(shown = R.string.lyrics_instrumental)
        assertFalse(showsWords())
        passes(MainViewModel.VOICE_PAUSE_MS)
        waitUntil { showsWords() }
        assertFalse(shows(R.string.lyrics_instrumental))
    }

    /** Hears [answers] in turn, the last for good, after doing [before]. */
    private class Hearing : SingingHearing {
        val languages: MutableList<String?> = CopyOnWriteArrayList()
        val hears get() = languages.size

        @Volatile
        var answers: List<Sung?> = listOf(null)

        @Volatile
        var before: suspend () -> Unit = {}

        @Volatile
        var missing = false

        override val missesModel get() = missing

        @Volatile
        var noSound = false

        override val heardNoSound get() = noSound

        /** Whether a while heard never ends. */
        @Volatile
        var hang = false

        /** As it was before the words were first opened. */
        fun reset() {
            languages.clear()
            answers = listOf(null)
            before = {}
            missing = false
            noSound = false
            hang = false
            fetchedIfAllowed = { false }
            fetched = { false }
        }

        /** How a download of the speech model asked for by hand goes: whether the model's there after. */
        @Volatile
        var fetched: suspend () -> Boolean = { false }

        override suspend fun fetchModel() = fetched()
        /** How a download of the speech model while the network allows it goes: whether the model's there after. */
        @Volatile
        var fetchedIfAllowed: suspend () -> Boolean = { false }

        override suspend fun fetchModelIfAllowed() = fetchedIfAllowed()

        override suspend fun hear(language: String?, readings: (suspend (Sung) -> ReadingWindow?)?, align: (suspend (Sung) -> AlignmentWindow?)?, first: (suspend (Sung) -> Boolean)?): Sung? {
            val heard = answers.getOrElse(languages.size) { answers.last() }
            languages += language
            if (hang) awaitCancellation()
            before()
            // A while takes time to hear, in which what the music app says gets through.
            yield()
            return if (missing || noSound) null else heard?.also { readings?.invoke(it).let {} }
        }
    }

    companion object {
        const val TIMEOUT_MS = 10_000L
    }
}

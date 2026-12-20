package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Reporting a problem with a song's words, in one tap, to Crosstune's own box for reports. At
 * Robolectric's own screen size: on a tall one it never settles a dialog holding a text field.
 */
@RunWith(RobolectricTestRunner::class)
class LyricsReportTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private var controller: ActivityController<MainActivity>? = null
    private val realSoundTap = MainActivity.soundTapFactory

    /** The app the test opened: a test that reaches for it before opening it is wrong. */
    private val opened get() = checkNotNull(controller) { "The test hasn't opened the app yet" }
    private val playback = FakePlayback().apply { access = true }
    private val link = "https://music.youtube.com/watch?v=sPmul8b17AU"

    /** Whether the box for reports turns them away, as when it can't be reached. */
    @Volatile
    private var reportsDown = false

    /** The box's answer to a report, by what it says, when it's another than [reportsDown]'s. */
    @Volatile
    private var answerTo: (String) -> Int? = { null }

    /** Holds a report on its way until it's let through. */
    @Volatile
    private var reportsHeld: CountDownLatch? = null

    @Before
    fun setUp() {
        FakeDomainVerification.absent(app)
        TimingLog.clear()
        MainActivity.httpClientFactory = { fake.client() }
        MainActivity.systemDispatcher = Dispatchers.Unconfined
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        MainActivity.shellFactory = { emptyList() }
        MainActivity.checksForUpdates = { false }
        MainActivity.playbackFactory = { playback }
        MainActivity.milkdropFactory = { NoMilkdrop }
        MainActivity.soundTapFactory = { null }
        MainActivity.lyricsBusyPauseMs = 0
        MainActivity.reportPaceMs = 0
        MainActivity.lookAheadLyrics = false
        prefs().edit().clear().putBoolean("setup_complete", true).putString("default_target", "YOUTUBE_MUSIC").putBoolean("links_in_crosstune", false).putBoolean("play_right_away", false).putBoolean("visuals", false).commit()
        File(app.cacheDir, "lookups.json").delete()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        fake.handler = { request ->
            when (request.url.host) {
                "report.crosstune.cc" -> {
                    reportsHeld?.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    FakeSpotify.html(request, "", code = answerTo(FakeSpotify.bodyOf(request)) ?: if (reportsDown) 503 else 204)
                }
                "lrclib.net" -> FakeSpotify.html(request, """[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two"}]""")
                else -> FakeSpotify.html(request, """{"title":"Demo","author_name":"Band"}""")
            }
        }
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
        MainActivity.reportPaceMs = MainViewModel.REPORT_PACE_MS
        MainActivity.lookAheadLyrics = true
    }

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun string(id: Int): String = app.getString(id)

    private fun model() = ViewModelProvider(opened.get())[MainViewModel::class.java]

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntilRunningMain(TIMEOUT_MS, condition)

    /** Waits for the words' lookup to end: the problems with them are found in it, so one not sent by then never is. */
    private fun settled() = waitUntil { !model().findingWords }

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun click(label: String) {
        composeRule.onAllNodes(hasText(label) or hasContentDescription(label))[0].performClick()
        composeRule.waitForIdle()
    }

    /** The song's words open, YouTube Music paused on them; then its sheet, and the report from its corner. */
    private fun report() {
        openLyrics()
        click(string(R.string.lyrics_about_song))
        click(string(R.string.report_problem))
    }

    /** The song's words open, YouTube Music paused on them, once they're [shown]. */
    private fun openLyrics(shown: () -> Boolean = { shown("Demo one") }) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setClass(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_SONG, true)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        composeRule.waitForIdle()
        val lyrics = hasText(string(R.string.lyrics_button)) or hasContentDescription(string(R.string.lyrics_button))
        waitUntil { composeRule.onAllNodes(lyrics).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onAllNodes(lyrics)[0].performScrollTo().performClick()
        waitUntil(shown)
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "YouTube Music", canSeek = true)
        composeRule.waitForIdle()
    }

    /** LRCLIB answers with [answer] for the song's words. */
    private fun lyricsAre(answer: String) {
        val others = fake.handler
        fake.handler = { request -> if (request.url.host == "lrclib.net") FakeSpotify.html(request, answer) else others(request) }
    }

    /** What each report sent said. */
    private fun sentReports() = fake.requestedUrls.indices.filter { fake.requestedUrls[it] == ReportSender.URL }.map { JSONObject(fake.requestBodies[it]) }

    private fun problems() = sentReports().map { it.optString("problem") }

    private val offer get() = string(R.string.auto_report_offer)

    /** How many timing reports are owed, kept to be sent once the words are left, or at the next start. */
    private fun owed() = org.json.JSONArray(prefs().getString("auto_reports_owed", "[]")).length()

    /** How many of today's places reports the box has took, as kept: see [AutoReports.take]. */
    private fun foundToday() = prefs().getString("auto_reports_found_today", null)?.substringAfter(':')?.toInt() ?: 0

    /** The offer's Yes, once it takes taps, as it takes none as it comes in. */
    private fun yes() {
        composeRule.mainClock.advanceTimeBy(OFFER_ARMED_MS)
        click(string(R.string.auto_report_yes))
    }

    /** The offer's close, once it takes taps. */
    private fun notNow() {
        composeRule.mainClock.advanceTimeBy(OFFER_ARMED_MS)
        click(string(R.string.auto_report_not_now))
    }

    /** What the box for reports was sent, as the app that is started anew finds it. */
    private fun startedAnew() {
        opened.destroyAndSettle()
        AutoReports.processEnded()
        // Another process, which isn't the one that asked.
        prefs().edit().putLong("auto_reports_asked_in", -7L).commit()
    }

    /** What the last report sent said. */
    private val LOCAL_BOX = "http://127.0.0.1:8787/reports"

    private fun sentReport() = JSONObject(fake.requestBodies[fake.requestedUrls.indexOfLast { it == ReportSender.URL }])

    private fun givenVersion(version: String?): List<String> {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).versionName = version
        val agents = java.util.concurrent.CopyOnWriteArrayList<String>()
        val answer = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net") agents += request.header("User-Agent").orEmpty()
            answer(request)
        }
        return agents
    }

    @Test
    fun aProblemWithTheWordsIsSentInOneTap() {
        val version = "v9.8.7"
        val agents = givenVersion(version)
        report()
        // What goes is said where it's sent.
        assertTrue(shown(string(R.string.report_what_goes)))
        click(string(R.string.report_send))
        waitUntil { !shown(string(R.string.report_what_goes)) }
        assertEquals(string(R.string.report_sent), ShadowToast.getTextOfLatestToast())
        val sent = sentReport()
        assertFalse(sent.has("comment"))
        assertEquals(version, sent.getString("version"))
        assertEquals(setOf("Crosstune/$version (https://github.com/astrovm/crosstune)"), agents.toSet())
        val song = sent.getJSONObject("song")
        assertEquals("Demo", song.getString("title"))
        assertEquals("YouTube Music", song.getString("app"))
        assertTrue(song.getBoolean("timed"))
        assertFalse(song.getBoolean("synced"))
        assertEquals(60_000L, song.getLong("lengthMs"))
        assertEquals("lrclib", song.getString("source"))
        assertFalse(song.getBoolean("sung"))
        assertFalse(song.has("timing"))
        // Nothing else opened: no email app or GitHub.
        val opened = generateSequence { shadowOf(app).nextStartedActivity }.map { it.action }.toList()
        assertFalse(opened.any { it == Intent.ACTION_SENDTO || it == Intent.ACTION_VIEW })
        assertNull(model().uiState.report)
    }

    @Test
    fun theAppStillFindsWordsAndReportsThemWithoutAVersionName() {
        val agents = givenVersion(null)
        report()
        click(string(R.string.report_send))
        waitUntil { !shown(string(R.string.report_what_goes)) }
        assertEquals("", sentReport().getString("version"))
        assertEquals(setOf("Crosstune/ (https://github.com/astrovm/crosstune)"), agents.toSet())
        assertEquals(string(R.string.report_sent), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aTestBuildSendsToTheLocalAddressItsToldAndTheAppPeopleInstallNever() {
        val flags = app.applicationInfo.flags
        org.robolectric.shadows.ShadowSystemProperties.override("debug.crosstune.report_url", LOCAL_BOX)
        try {
            app.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
            report()
            click(string(R.string.report_send))
            waitUntil { !shown(string(R.string.report_what_goes)) }
            assertEquals(listOf(LOCAL_BOX), fake.requestedUrls.filter { "/reports" in it })
            controller?.destroyAndSettle()
            controller = null
            app.applicationInfo.flags = flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE.inv()
            report()
            click(string(R.string.report_send))
            waitUntil { !shown(string(R.string.report_what_goes)) }
            assertEquals(listOf(LOCAL_BOX, ReportSender.URL), fake.requestedUrls.filter { "/reports" in it })
        } finally {
            app.applicationInfo.flags = flags
            org.robolectric.shadows.ShadowSystemProperties.override("debug.crosstune.report_url", "")
        }
    }

    @Test
    fun aReportThatDoesntGetThereSaysSoAndGoesOnceItCan() {
        reportsDown = true
        report()
        click(string(R.string.report_send))
        waitUntil { shown(string(R.string.report_failed)) }
        reportsDown = false
        click(string(R.string.report_send))
        waitUntil { !shown(string(R.string.report_what_goes)) }
        assertEquals(2, fake.requestedUrls.count { it == ReportSender.URL })
        assertEquals(sentReports()[0].getString("id"), sentReports()[1].getString("id"))
        // Opened again, it starts fresh, and closed unsent, nothing goes.
        click(string(R.string.report_problem))
        assertFalse(shown(string(R.string.report_failed)))
        click(string(R.string.cancel_button))
        assertFalse(shown(string(R.string.report_what_goes)))
        assertEquals(2, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun aReportTurnedAwayByALimitKeepsItOpenAndSaysSo() {
        answerTo = { 429 }
        report()
        click(string(R.string.report_send))
        waitUntil { model().uiState.report?.let { it != ReportStatus.SENDING } == true }
        assertTrue(shown("Too many reports right now. Try again later."))
        assertFalse(shown(string(R.string.report_failed)))
        val first = sentReport().toString()
        answerTo = { null }
        click(string(R.string.report_send))
        waitUntil { !shown(string(R.string.report_what_goes)) }
        assertEquals(listOf(first, first), sentReports().map { it.toString() })
    }

    @Test
    fun aManualSongReportKeepsItsPayloadOnRetryAndEditsOrAnotherDialogStartANewOne() {
        reportsDown = true
        openLyrics()
        composeRule.runOnIdle { model().sendReport("The chorus is late") }
        waitUntil { model().uiState.report == ReportStatus.FAILED }
        val first = sentReport()
        assertTrue(java.util.UUID.fromString(first.getString("id")).toString().isNotEmpty())
        // The timing can change while the answer is lost. A retry still sends the same report.
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().sendReport("The chorus is late") }
        waitUntil { sentReports().size == 2 && model().uiState.report == ReportStatus.FAILED }
        assertEquals(first.toString(), sentReport().toString())
        composeRule.runOnIdle { model().sendReport("The verse is early") }
        waitUntil { sentReports().size == 3 && model().uiState.report == ReportStatus.FAILED }
        val edited = sentReport()
        assertFalse(first.getString("id") == edited.getString("id"))
        assertEquals("The verse is early", edited.getString("comment"))
        composeRule.runOnIdle { model().closeReport() }
        composeRule.runOnIdle { model().sendReport("The verse is early") }
        waitUntil { sentReports().size == 4 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(edited.getString("id") == sentReport().getString("id"))
    }

    @Test
    fun aManualReadingReportKeepsItsIdOnRetryAndAnEditOrAnotherKindStartsANewOne() {
        reportsDown = true
        answerTo = { 429 }
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 花の空"}]""")
        openLyrics { model().uiState.learning.lines.isNotEmpty() }
        val word = Word("花", "か", "ka")
        composeRule.runOnIdle { model().reportReading(word, 0, "はな") }
        waitUntil { model().uiState.report == ReportStatus.RATE_LIMITED }
        val first = sentReport()
        answerTo = { null }
        composeRule.runOnIdle { model().reportReading(word, 0, "はな") }
        waitUntil { sentReports().size == 2 && model().uiState.report == ReportStatus.FAILED }
        assertEquals(first.toString(), sentReport().toString())
        composeRule.runOnIdle { model().reportReading(word, 0, "ハナ") }
        waitUntil { sentReports().size == 3 && model().uiState.report == ReportStatus.FAILED }
        val edited = sentReport()
        assertFalse(first.getString("id") == edited.getString("id"))
        assertEquals("ハナ", edited.getJSONObject("reading").getString("right"))
        composeRule.runOnIdle { model().sendReport("") }
        waitUntil { sentReports().size == 4 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(edited.getString("id") == sentReport().getString("id"))
        composeRule.runOnIdle { model().reportReading(word, 0, "ハナ") }
        waitUntil { sentReports().size == 5 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(edited.getString("id") == sentReport().getString("id"))
        val reopened = sentReport()
        composeRule.runOnIdle { model().closeReport() }
        composeRule.runOnIdle { model().reportReading(word, 0, "ハナ") }
        waitUntil { sentReports().size == 6 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(reopened.getString("id") == sentReport().getString("id"))
    }

    @Test
    fun changingTheWordStartsAnotherReadingReport() {
        reportsDown = true
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 花の空"}]""")
        openLyrics { model().uiState.learning.lines.isNotEmpty() }
        composeRule.runOnIdle { model().reportReading(Word("花", "か", "ka"), 0, "") }
        waitUntil { model().uiState.report == ReportStatus.FAILED }
        val first = sentReport()
        composeRule.runOnIdle { model().reportReading(Word("空", "そら", "sora"), 0, "") }
        waitUntil { sentReports().size == 2 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(first.getString("id") == sentReport().getString("id"))
        assertEquals("空", sentReport().getJSONObject("reading").getString("word"))
    }

    @Test
    fun leavingTheWordsEndsTheDraftEvenWhenTheSameSongOpensAgain() {
        reportsDown = true
        openLyrics()
        composeRule.runOnIdle { model().sendReport("same") }
        waitUntil { model().uiState.report == ReportStatus.FAILED }
        val first = sentReport()
        composeRule.runOnIdle { model().showLyrics(); model().sendReport("same") }
        waitUntil { sentReports().size == 2 && model().uiState.report == ReportStatus.FAILED }
        assertEquals(first.toString(), sentReport().toString())
        composeRule.runOnIdle { model().dismissLyrics() }
        assertNull(model().uiState.report)
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricsFor != null && !model().uiState.isLoadingLyrics }
        composeRule.runOnIdle { model().sendReport("same") }
        waitUntil { sentReports().size == 3 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(first.getString("id") == sentReport().getString("id"))
        composeRule.runOnIdle { model().dismissLyrics(); model().sendReport("same") }
        waitUntil { sentReports().size == 4 && model().uiState.report == ReportStatus.FAILED }
        val noSong = sentReport()
        assertFalse(first.getString("id") == noSong.getString("id"))
        assertFalse(noSong.has("song"))
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricsFor != null && !model().uiState.isLoadingLyrics }
        composeRule.runOnIdle { model().sendReport("same") }
        waitUntil { sentReports().size == 5 && model().uiState.report == ReportStatus.FAILED }
        assertFalse(noSong.getString("id") == sentReport().getString("id"))
        assertFalse(first.getString("id") == sentReport().getString("id"))
    }

    @Test
    fun aReportOnItsWayShowsItAndCantBeSentTwice() {
        // Off the main thread, as on a phone, so it can be caught on its way.
        MainActivity.lookupDispatcher = Dispatchers.IO
        reportsHeld = CountDownLatch(1)
        report()
        click(string(R.string.report_send))
        val send = composeRule.onNode(hasText(string(R.string.report_send)) and hasClickAction())
        send.assertIsNotEnabled()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
        checkNotNull(reportsHeld) { "No report is held" }.countDown()
        waitUntil { !shown(string(R.string.report_what_goes)) }
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
    }

    @Test
    fun aDismissedReportCannotSetTheNextDialogsStatusOrSendTwice() {
        MainActivity.lookupDispatcher = Dispatchers.IO
        val firstHeld = CountDownLatch(1)
        val secondHeld = CountDownLatch(1)
        report()
        val otherRequests = fake.handler
        fake.handler = { request ->
            if (request.url.host == "report.crosstune.cc") {
                val first = JSONObject(FakeSpotify.bodyOf(request)).getString("comment") == "first"
                (if (first) firstHeld else secondHeld).await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                FakeSpotify.html(request, "", code = if (first) 503 else 204)
            } else {
                otherRequests(request)
            }
        }
        try {
            composeRule.onNode(hasSetTextAction()).performTextInput("first")
            click(string(R.string.report_send))
            waitUntil { ReportSender.URL in fake.requestedUrls }
            composeRule.runOnIdle {
                model().sendReport("first")
                model().reportReading(Word("花", "か", "ka"), 0, "")
            }
            click(string(R.string.cancel_button))
            click(string(R.string.report_problem))
            composeRule.onNode(hasSetTextAction()).performTextInput("second")
            click(string(R.string.report_send))
            assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
            assertEquals(ReportStatus.SENDING, model().uiState.report)
            firstHeld.countDown()
            waitUntil { sentReports().size == 2 }
            assertEquals(ReportStatus.SENDING, model().uiState.report)
            secondHeld.countDown()
            waitUntil { !shown(string(R.string.report_what_goes)) }
            assertFalse(sentReports()[0].getString("id") == sentReports()[1].getString("id"))
        } finally {
            firstHeld.countDown()
            secondHeld.countDown()
        }
    }

    @Test
    fun aSongWithNoWordsOffersToReportProblemsLikeItAndYesSendsThisOne() {
        lyricsAre("[]")
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { shown(offer) }
        // Nothing goes before the user says so.
        assertEquals(emptyList<String>(), problems())
        yes()
        waitUntil { problems() == listOf("no_lyrics") }
        assertFalse(shown(offer))
        val song = sentReports().single()
        assertEquals("Demo", song.getJSONObject("song").getString("title"))
        assertFalse(song.has("comment"))
        assertEquals(true, model().uiState.autoReports)
        assertTrue(prefs().getBoolean("auto_reports", false))
    }

    @Test
    fun aSongWithNoWordsSaysWhichAppPlaysIt() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("[]")
        // Playing from the start: it's found to have no words before it's followed.
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true)
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { problems() == listOf("no_lyrics") }
        assertEquals("YouTube Music", sentReport().getJSONObject("song").getString("app"))
    }

    @Test
    fun aSongNoAppPlaysNamesNone() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("[]")
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { problems() == listOf("no_lyrics") }
        assertFalse(sentReport().getJSONObject("song").has("app"))
    }

    @Test
    fun withoutNotificationAccessNoAppIsAskedAfter() {
        playback.access = false
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("[]")
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true)
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { problems() == listOf("no_lyrics") }
        assertFalse(sentReport().getJSONObject("song").has("app"))
    }

    @Test
    fun wordsLeftAfterTheAppWentOnStillSayWhichItWas() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        // On to the next song, which is why the words are left: it no longer plays this one.
        playback.playing.value = null
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        assertEquals("YouTube Music", sentReport().getJSONObject("song").getString("app"))
    }

    @Test
    fun wordsTimedBeforeAnyAppWasFollowedAskForItWhenReportedAndSayHowItPlays() {
        // Without access nothing was followed while the words were put in time, so the report finds the app itself.
        playback.access = false
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        playback.access = true
        playback.playing.value = Following(
            PlaybackClock(0, SystemClock.elapsedRealtime(), speed = 1.25f, playing = false), "KDE Connect", canSeek = true, appPackage = "org.kde.kdeconnect_tp"
        )
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        val song = sentReport().getJSONObject("song")
        assertEquals("KDE Connect", song.getString("app"))
        assertEquals("org.kde.kdeconnect_tp", song.getString("appPackage"))
        assertEquals(1.25, song.getDouble("speed"), 0.0)
        assertTrue(song.getString("log").contains("lead unavailable: no player followed"))
    }

    @Test
    fun uncalibratedVideoSaysWhyNoLeadWasUsed() {
        openLyrics()
        playback.playing.value = Following(
            PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "Video", canSeek = true, video = true
        )
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().sendReport("") }
        waitUntil { sentReports().isNotEmpty() }
        val song = sentReport().getJSONObject("song")
        assertFalse(song.has("leadMs"))
        assertTrue(song.getString("log").contains("lead unavailable: video not calibrated"))
    }

    @Test
    fun timingReportKeepsThePlayerAndLeadFromTheLastCorrection() {
        openLyrics()
        followedInKdeConnect(1.25f)
        composeRule.runOnIdle { model().nudgeSync(500) }
        playback.playing.value = Following(
            PlaybackClock(0, SystemClock.elapsedRealtime(), playing = false), "Video", canSeek = true, appPackage = "example.video", video = true
        )
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().sendReport("") }
        waitUntil { sentReports().isNotEmpty() }
        val song = sentReport().getJSONObject("song")
        assertEquals("KDE Connect", song.getString("app"))
        assertEquals("org.kde.kdeconnect_tp", song.getString("appPackage"))
        assertEquals(1.25, song.getDouble("speed"), 0.0)
        assertEquals(0L, song.getLong("leadMs"))
    }

    @Test
    fun aLearnedLeadIsReportedForAudioAndVideoPlayers() {
        openLyrics()
        val song = model().uiState.lyricsFor ?: error("No song")
        prefs().edit().putString("video_timing", JSONObject().put(RecordingKey.of(song), 2_000).toString()).commit()
        listOf(false, true).forEach { video ->
            playback.playing.value = Following(
                PlaybackClock(10_000, SystemClock.elapsedRealtime(), playing = false), "Player", canSeek = true,
                video = video, durationMs = 70_000
            )
            composeRule.waitForIdle()
            composeRule.runOnIdle { model().nudgeSync(500) }
            composeRule.runOnIdle { model().sendReport("") }
            waitUntil { sentReports().size == if (video) 2 else 1 }
            assertEquals(2_000L, sentReport().getJSONObject("song").getLong("leadMs"))
        }
    }

    /** Followed in KDE Connect, which says the song plays at [speed], the words open. */
    private fun followedInKdeConnect(speed: Float) {
        playback.playing.value = Following(
            PlaybackClock(0, SystemClock.elapsedRealtime(), speed = speed, playing = false), "KDE Connect", canSeek = true, appPackage = "org.kde.kdeconnect_tp"
        )
        composeRule.waitForIdle()
    }

    @Test
    fun wordsPutInTimeByHandSayTheAppFollowedItsSpeedTheLeadAndTheTimingLog() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        followedInKdeConnect(1.25f)
        composeRule.runOnIdle { model().nudgeSync(500) }
        // What happens after the last line moved isn't what the report is about.
        composeRule.runOnIdle { TimingLog.note("a moment later") }
        // On to the next song, which is why the words are left: it no longer plays this one.
        playback.playing.value = null
        composeRule.waitForIdle()
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        val song = sentReport().getJSONObject("song")
        assertEquals("KDE Connect", song.getString("app"))
        assertEquals("org.kde.kdeconnect_tp", song.getString("appPackage"))
        assertEquals(1.25, song.getDouble("speed"), 0.0)
        assertEquals(LINES_EARLY_MS, song.getLong("earlyMs"))
        // An audio player without a learned lead is followed on its own clock.
        assertEquals(0L, song.getLong("leadMs"))
        val log = song.getString("log")
        // Stamped with the phone's clock, which isn't at nothing.
        assertTrue(log, Regex("""(?m)^[1-9]\d* lines in time 0>500""").containsMatchIn(log))
        // Which line was lit, when, and where the player's clock had the song then.
        assertTrue(log, Regex("""lit -?\d+ at \d+ pos \d+""").containsMatchIn(log))
        assertFalse(log, "a moment later" in log)
        // Only positions, times and speeds: nothing of the song or the user.
        assertFalse(log, listOf("Demo", "Band", "KDE", "kdeconnect").any { it in log })
    }

    @Test
    fun wordsMovedByHandAreLoggedAtTheLastLineMovedEvenWhenTheUserAsksToReportLater() {
        openLyrics()
        followedInKdeConnect(1f)
        composeRule.runOnIdle { model().nudgeSync(300) }
        composeRule.runOnIdle { TimingLog.note("a moment later") }
        composeRule.runOnIdle { model().sendReport("Still late") }
        waitUntil { sentReports().isNotEmpty() }
        val song = sentReport().getJSONObject("song")
        assertEquals("org.kde.kdeconnect_tp", song.getString("appPackage"))
        assertFalse(song.getString("log").contains("a moment later"))
        assertTrue(song.getString("log").contains("lines in time 0>300"))
    }

    @Test
    fun aProblemThatIsNotAboutTimingSaysNothingOfIt() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("[]")
        playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "KDE Connect", canSeek = true, appPackage = "org.kde.kdeconnect_tp")
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { problems() == listOf("no_lyrics") }
        val song = sentReport().getJSONObject("song")
        assertEquals("KDE Connect", song.getString("app"))
        listOf("appPackage", "speed", "leadMs", "earlyMs", "log").forEach { assertFalse(it, song.has(it)) }
    }

    @Test
    fun aReportOnWordsNobodyTimedByHandSaysNothingOfTiming() {
        report()
        click(string(R.string.report_send))
        waitUntil { sentReports().isNotEmpty() }
        val song = sentReport().getJSONObject("song")
        listOf("appPackage", "speed", "leadMs", "earlyMs", "log").forEach { assertFalse(it, song.has(it)) }
    }

    @Test
    fun theAppOfTheWordsLeftIsNotNamedForTheNextOnes() {
        openLyrics()
        playback.playing.value = null
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText(string(R.string.lyrics_button)) or hasContentDescription(string(R.string.lyrics_button)))[0].performScrollTo().performClick()
        waitUntil { shown("Demo one") }
        composeRule.runOnIdle { model().sendReport("") }
        waitUntil { sentReports().isNotEmpty() }
        assertFalse(sentReport().getJSONObject("song").has("app"))
    }

    @Test
    fun anInstrumentalHasNoWordsToReport() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","instrumental":true}]""")
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_instrumental))).fetchSemanticsNodes().isNotEmpty() }
        settled()
        assertEquals(emptyList<String>(), problems())
        // Nor is it offered, while the user hasn't said.
        opened.destroyAndSettle()
        prefs().edit().remove("auto_reports").commit()
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_instrumental))).fetchSemanticsNodes().isNotEmpty() }
        settled()
        assertFalse(shown(offer))
    }

    @Test
    fun saidNoInSettingsItNeverAsksAgainNorSends() {
        prefs().edit().putBoolean("auto_reports", false).commit()
        lyricsAre("[]")
        openLyrics { composeRule.onAllNodes(hasContentDescription(string(R.string.lyrics_none))).fetchSemanticsNodes().isNotEmpty() }
        settled()
        assertFalse(shown(offer))
        assertEquals(false, model().uiState.autoReports)
        // Another song with a problem, words with no timing this time.
        opened.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"plainLyrics":"Plain one\nPlain two"}]""")
        openLyrics { shown("Plain one") }
        settled()
        assertFalse(shown(offer))
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun allowedItReportsWordsWithNoTimingWithoutAsking() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"plainLyrics":"Plain one\nPlain two"}]""")
        openLyrics { shown("Plain one") }
        waitUntil { problems() == listOf("no_timing") }
        assertFalse(shown(offer))
        assertFalse(sentReports().single().getJSONObject("song").getBoolean("timed"))
        // Once a song: shown again, it doesn't go again.
        opened.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics { shown("Plain one") }
        settled()
        assertEquals(listOf("no_timing"), problems())
    }

    @Test
    fun aCoversUntimedWordsTakenFromTheOriginalArentReportedAsUntimed() {
        // Auto report #23: a karaoke track with no words of its own shows its original's, untimed, as a cover's are sung in its own time.
        prefs().edit().putBoolean("auto_reports", true).commit()
        val original = """[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two"}]"""
        val others = fake.handler
        fake.handler = { request ->
            when {
                request.url.host == "lrclib.net" -> FakeSpotify.html(request, if ("Karaoke" in request.url.toString()) "[]" else original)
                request.url.host == "report.crosstune.cc" -> others(request)
                else -> FakeSpotify.html(request, """{"title":"Demo (In the Style of Band) [Karaoke Version]","author_name":"Karaoke Hits"}""")
            }
        }
        openLyrics { shown("Demo one") }
        settled()
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun wordsPutInTimeByHandAreOfferedThenSentAsTheyreLeft() {
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        yes()
        // Not yet: they may be put in time some more.
        assertEquals(emptyList<String>(), problems())
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        val timing = sentReports().single().getJSONObject("song").getJSONArray("timing").getJSONObject(0)
        assertEquals(1_000L, timing.getLong("heardMs") - timing.getLong("timedMs"))
    }

    /** Words with no timing, which Crosstune finds is a problem. */
    private val plain = """[{"trackName":"Demo","artistName":"Band","duration":60,"plainLyrics":"Plain one\nPlain two"}]"""

    /** The song's words opened again in an app started anew, found again rather than read from what was kept. */
    private fun openedAgain() {
        opened.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics { shown("Plain one") }
        settled()
    }

    @Test
    fun aProblemFoundThatDidntGetThereIsKeptAndGoesAtTheNextStartOnce() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        reportsDown = true
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        waitUntil { problems() == listOf("no_timing") }
        assertEquals(1, owed())
        // It didn't go, so it gave its place for the day back.
        assertEquals(0, foundToday())
        reportsDown = false
        // A song played once still goes: at the next start, with nothing opened.
        opened.destroyAndSettle()
        started()
        waitUntil { owed() == 0 }
        assertEquals(listOf("no_timing", "no_timing"), problems())
        assertEquals(1, foundToday())
        assertEquals(fake.requestBodies[fake.requestedUrls.indexOf(ReportSender.URL)], fake.requestBodies[fake.requestedUrls.lastIndexOf(ReportSender.URL)])
        // Gone, it isn't sent again when it's found again.
        openedAgain()
        assertEquals(listOf("no_timing", "no_timing"), problems())
    }

    @Test
    fun aProblemFoundKeptOnThePhoneThatTheBoxTurnsAwayAtTheNextStartIsntSentAgainWhenFoundAgain() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        reportsDown = true
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        waitUntil { problems() == listOf("no_timing") }
        reportsDown = false
        answerTo = { 400 }
        opened.destroyAndSettle()
        started()
        waitUntil { owed() == 0 }
        assertEquals(listOf("no_timing", "no_timing"), problems())
        assertTrue(AutoReports(prefs()).reported(MusicMetadata("Demo", "Band"), SongProblem.NO_TIMING))
        // Turned away, it went nowhere, so it gave its place for the day back.
        assertEquals(0, foundToday())
        // The box turns it away as it always will, so finding it again sends nothing.
        answerTo = { null }
        openedAgain()
        assertEquals(listOf("no_timing", "no_timing"), problems())
    }

    @Test
    fun aProblemFoundThatTheBoxHasNoRoomForTodayOrThatAnotherAnswersIsKeptToo() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        lyricsAre(plain)
        // Full for the day, or a network's own answer, as a 403 from a proxy or a 404 while the box moves. Each start
        // after the first sends the one kept, then the one found again.
        for ((tries, code) in listOf(429, 403, 404).withIndex()) {
            answerTo = { code }
            if (controller == null) openLyrics { shown("Plain one") } else openedAgain()
            waitUntil { problems().size == 2 * tries + 1 }
            assertEquals(code.toString(), 1, owed())
            assertFalse(AutoReports(prefs()).reported(MusicMetadata("Demo", "Band"), SongProblem.NO_TIMING))
        }
    }

    @Test
    fun aProblemFoundPastTheDaysShareWaitsOnThePhoneForALaterDay() {
        val today = System.currentTimeMillis() / ReportBox.DAY_MS
        prefs().edit().putBoolean("auto_reports", true).putString("auto_reports_found_today", "$today:${AutoReports.FOUND_A_DAY}").commit()
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        settled()
        waitUntil { owed() == 1 }
        assertEquals(emptyList<String>(), problems())
        // Started again the same day, it still waits; the next day, it goes.
        opened.destroyAndSettle()
        started()
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        prefs().edit().putString("auto_reports_found_today", "${today - 1}:${AutoReports.FOUND_A_DAY}").commit()
        opened.destroyAndSettle()
        started()
        waitUntil { owed() == 0 }
        assertEquals(listOf("no_timing"), problems())
    }

    @Test
    fun twoProblemsFoundWhileTheFirstIsOnItsWayCantBothTakeTheDaysLastPlace() {
        val today = System.currentTimeMillis() / ReportBox.DAY_MS
        prefs().edit().putBoolean("auto_reports", true).putString("auto_reports_found_today", "$today:${AutoReports.FOUND_A_DAY - 1}").commit()
        // One found before, kept on the phone, goes at the start, and is held on its way while the song's own is found.
        AutoReports(prefs()).owe(MusicMetadata("Old one", "Band"), SongProblem.NO_LYRICS, """{"problem":"no_lyrics"}""")
        MainActivity.lookupDispatcher = Dispatchers.IO
        reportsHeld = CountDownLatch(1)
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        // The last place is the first's, so the one found now waits on the phone for a later day.
        waitUntil { owed() == 2 }
        checkNotNull(reportsHeld) { "No report is held" }.countDown()
        waitUntil { owed() == 1 }
        assertEquals(listOf("no_lyrics"), problems())
        assertEquals(AutoReports.FOUND_A_DAY, foundToday())
    }

    @Test
    fun aProblemFoundIsOnThePhoneWhileOnItsWaySoAnAppEndedThenSendsItAtTheNextStartWithNoPlaceTaken() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        MainActivity.lookupDispatcher = Dispatchers.IO
        val held = CountDownLatch(1).also { reportsHeld = it }
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        waitUntil { ReportSender.URL in fake.requestedUrls }
        // On its way: what's on the phone now is what an app ended now starts with. The report is there, and the day's
        // places are all left, as one on its way holds its place only in the app sending it. Another screen of the
        // app, in the same process, doesn't take it again meanwhile.
        val kept = AutoReports(prefs()).owed()
        assertEquals(listOf("no_timing"), kept.map { JSONObject(it.json).optString("problem") })
        assertEquals(0, foundToday())
        assertNull(AutoReports(prefs()).take(kept.single()))
        // The one held ends as if the app was ended: it never gets there. Closing waits for it to end.
        val sends = AtomicInteger()
        answerTo = { if (sends.getAndIncrement() == 0) 503 else null }
        held.countDown()
        opened.destroyAndSettle()
        assertEquals(1, owed())
        started()
        waitUntil { owed() == 0 }
        assertEquals(listOf("no_timing", "no_timing"), problems())
        assertEquals(1, foundToday())
        // Sent again as the same report, so a box that got it the first time keeps it once.
        assertEquals(1, sentReports().map { it.getString("id") }.toSet().size)
    }

    @Test
    fun aProblemFoundIsOnThePhoneBeforeItsReportIsMadeSoClosingTheAppMeanwhileStillSendsItAtTheNextStart() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        MainActivity.lookupDispatcher = Dispatchers.IO
        // What's playing isn't said yet, so the report waits to say which app played it.
        playback.said = CompletableDeferred()
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        waitUntil { owed() == 1 }
        assertFalse(ReportSender.URL in fake.requestedUrls)
        opened.destroyAndSettle()
        assertEquals(1, owed())
        playback.said = null
        started()
        waitUntil { owed() == 0 }
        assertEquals(listOf("no_timing"), problems())
    }

    @Test
    fun aProblemFoundWhoseReportWaitsOnTheAppIsNeitherSentNorKeptOnceReportsAreTurnedOff() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        MainActivity.lookupDispatcher = Dispatchers.IO
        // What's playing isn't said yet, so the report waits to say which app played it.
        val said = CompletableDeferred<Unit>().also { playback.said = it }
        // A report that goes is held on its way, so it's seen whether it went or not.
        val held = CountDownLatch(1).also { reportsHeld = it }
        try {
            lyricsAre(plain)
            openLyrics { shown("Plain one") }
            waitUntil { owed() == 1 }
            composeRule.runOnIdle { model().allowAutoReports(false) }
            assertEquals(0, owed())
            said.complete(Unit)
            composeRule.waitForIdle()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(0, owed())
            assertFalse(ReportSender.URL in fake.requestedUrls)
        } finally {
            held.countDown()
        }
    }

    @Test
    fun twoScreensOfTheAppStartedTogetherSendEachReportOwedOnce() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        listOf("One", "Two", "Three").forEach { owe(MusicMetadata(it, "Band"), SongProblem.NO_LYRICS, JSONObject().put("version", "1").put("problem", "no_lyrics")) }
        val held = CountDownLatch(1).also { reportsHeld = it }
        started()
        val first = opened
        try {
            waitUntil { ReportSender.URL in fake.requestedUrls }
            // One opened from a share starts beside it, in the same process, while the first report is on its way.
            started()
            held.countDown()
            waitUntil { owed() == 0 }
        } finally {
            first.destroyAndSettle()
        }
        opened.destroyAndSettle()
        assertEquals(listOf("no_lyrics", "no_lyrics", "no_lyrics"), problems())
        assertEquals(3, sentReports().map { it.getString("id") }.toSet().size)
    }

    @Test
    fun aReportOnItsWayAsTheAppIsClosedIsSeenThroughAndNeverSentAgain() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        MainActivity.lookupDispatcher = Dispatchers.IO
        val held = CountDownLatch(1).also { reportsHeld = it }
        lyricsAre(plain)
        openLyrics { shown("Plain one") }
        waitUntil { ReportSender.URL in fake.requestedUrls }
        // Closed, which ends all the app was doing, while the box is still taking it. The box takes it only once
        // closing has called the screen's work off, so the send has to see itself through to be let go.
        val work = checkNotNull(model().viewModelScope.coroutineContext[Job])
        // A daemon with a deadline, so a test that fails leaves nothing behind.
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        thread(isDaemon = true) {
            while (!work.isCancelled && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
            held.countDown()
        }
        opened.destroyAndSettle()
        waitUntil { owed() == 0 && foundToday() == 1 }
        assertTrue(AutoReports(prefs()).reported(MusicMetadata("Demo", "Band"), SongProblem.NO_TIMING))
        // The box has it, so the next start doesn't send it again.
        started()
        composeRule.waitForIdle()
        assertEquals(listOf("no_timing"), problems())
    }

    @Test
    fun wordsPutInTimeByHandAreOnThePhoneInTheSameStepAsTheMove() {
        // Making the report on another thread would leave the move unkept, for a moment, if the app was ended.
        MainActivity.systemDispatcher = Dispatchers.IO
        openLyrics()
        composeRule.runOnIdle {
            model().nudgeSync(500)
            assertEquals(1, owed())
        }
    }

    @Test
    fun wordsPutInTimeByHandThatTheBoxTurnsAwayAsTheyreLeftArentTakenAsSent() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        answerTo = { 400 }
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        waitUntil { owed() == 0 }
        assertFalse(AutoReports(prefs()).reported(MusicMetadata("Demo", "Band"), SongProblem.TIMED_BY_HAND))
        // Put in time again, that report goes.
        answerTo = { null }
        opened.destroyAndSettle()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand", "timed_by_hand") }
        assertTrue(AutoReports(prefs()).reported(MusicMetadata("Demo", "Band"), SongProblem.TIMED_BY_HAND))
    }

    @Test
    fun anAutomaticReportTheBoxTurnedAwayIsNotSentAgain() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        answerTo = { 400 }
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"plainLyrics":"Plain one\nPlain two"}]""")
        openLyrics { shown("Plain one") }
        waitUntil { problems() == listOf("no_timing") }
        assertEquals(0, foundToday())
        answerTo = { null }
        opened.destroyAndSettle()
        File(app.cacheDir, "lyrics.json").delete()
        File(app.cacheDir, "kept_words.json").delete()
        openLyrics { shown("Plain one") }
        settled()
        assertEquals(listOf("no_timing"), problems())
    }

    @Test
    fun aLineTappedIntoTimeOffersTooAndLeftUnansweredNothingGoes() {
        openLyrics()
        composeRule.runOnIdle { model().syncLine(1) }
        waitUntil { shown(offer) }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertEquals(false, model().uiState.reportOffer)
    }

    @Test
    fun severalProblemsInOneSongAreOfferedOnceAndYesSendsEveryOneFound() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        openLyrics()
        waitUntil { shown(offer) }
        settled()
        // Chords weren't found; then the words are put in time by hand, which is another problem with the same song.
        waitUntil { model().uiState.chords.loading.not() }
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodes(hasText(offer)).fetchSemanticsNodes().size)
        yes()
        // The chords' one goes now; the timing one once the words are left, so the user can go on with them.
        waitUntil { problems() == listOf("no_chords") }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("no_chords", "timed_by_hand") }
    }

    @Test
    fun theOfferClosedIsNotANoAndIsNotMadeAgainInTheSameSessionButIsInTheNext() {
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        notNow()
        assertFalse(shown(offer))
        // Not a no: nothing saved as the answer, nothing sent, the switch in Settings as it was.
        assertFalse(prefs().contains("auto_reports"))
        assertNull(model().uiState.autoReports)
        assertEquals(1, prefs().getInt("auto_reports_closes", 0))
        assertEquals(emptyList<String>(), problems())
        // Another problem with the same song, in the same session: not asked again.
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.waitForIdle()
        assertFalse(shown(offer))
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        // The app started anew asks again.
        startedAnew()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
    }

    @Test
    fun theThirdCloseOfTheOfferIsANoForGoodAndSettingsStillWins() {
        repeat(3) {
            openLyrics()
            composeRule.runOnIdle { model().nudgeSync(500) }
            waitUntil { shown(offer) }
            notNow()
            startedAnew()
        }
        assertEquals(false, prefs().getBoolean("auto_reports", true))
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.waitForIdle()
        assertFalse(shown(offer))
        assertEquals(false, model().uiState.autoReports)
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        // Turned on in Settings, it's on.
        composeRule.runOnIdle { model().allowAutoReports(true) }
        assertEquals(true, model().uiState.autoReports)
        assertEquals(true, prefs().getBoolean("auto_reports", false))
    }

    @Test
    fun theThirdCloseOfTheOfferStillLeavesTheTimingReportOwedForSettings() {
        // The third close is a no, but what was put in time stays on the phone, owed.
        prefs().edit().putInt("auto_reports_closes", 2).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        notNow()
        assertEquals(false, model().uiState.autoReports)
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, owed())
        // Turned on in Settings, it goes, though the words are no longer there.
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { problems() == listOf("timed_by_hand") }
        waitUntil { owed() == 0 }
    }

    @Test
    fun aTimingReportOwedSurvivesTheAppBeingKilledAndGoesAtTheNextStartOnce() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.waitForIdle()
        // Not sent while the words are still in front of the user, who may put them in time some more; but owed.
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, owed())
        // Killed before they were left.
        opened.destroyAndSettle()
        assertEquals(emptyList<String>(), problems())
        openLyrics()
        waitUntil { problems() == listOf("timed_by_hand") }
        val sent = sentReports().single()
        assertEquals("Demo", sent.getJSONObject("song").getString("title"))
        val timing = sent.getJSONObject("song").getJSONArray("timing").getJSONObject(0)
        assertEquals(500L, timing.getLong("heardMs") - timing.getLong("timedMs"))
        waitUntil { owed() == 0 }
        // Once a song: put in time again and left, it doesn't go again.
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(listOf("timed_by_hand"), problems())
    }

    @Test
    fun aYesAfterTheWordsWerePutInTimeByHandOwesTheReportToo() {
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        // Owed from the moment they were put in time, whatever the answer.
        assertEquals(1, owed())
        yes()
        assertEquals(1, owed())
        opened.destroyAndSettle()
        openLyrics()
        waitUntil { problems() == listOf("timed_by_hand") }
    }

    @Test
    fun aTimingReportOwedThatDidntGetThereGoesAtALaterStart() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        opened.destroyAndSettle()
        reportsDown = true
        openLyrics()
        waitUntil { problems() == listOf("timed_by_hand") }
        assertEquals(1, owed())
        opened.destroyAndSettle()
        reportsDown = false
        openLyrics()
        waitUntil { problems() == listOf("timed_by_hand", "timed_by_hand") }
        waitUntil { owed() == 0 }
    }

    /** [songs] put in time before, whose reports wait on the phone: made up, as what they say doesn't matter. */
    private fun owedFor(vararg songs: String) = songs.forEach { owe(MusicMetadata(it, "Band"), SongProblem.TIMED_BY_HAND, JSONObject().put("fake", it)) }

    /** [json] kept to go on [song]'s [problem], made with its id, as the app makes it. */
    private fun owe(song: MusicMetadata, problem: SongProblem, json: JSONObject) = AutoReports(prefs()).run {
        owe(song, problem, json.put(AutoReports.ID, idFor(song, problem)).toString())
    }

    private fun sentFakes() = fake.requestedUrls.indices.filter { fake.requestedUrls[it] == ReportSender.URL }.map { at ->
        // Each goes with the id it was kept with, which says nothing else.
        JSONObject(fake.requestBodies[at]).also { assertTrue(it.has(AutoReports.ID)) }.apply { remove(AutoReports.ID) }.toString()
    }

    @Test
    fun timingReportedBeforeTheUpdateIsNotSentAgainForAnIdentifiedRecording() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        prefs().edit().putBoolean("auto_reports", true)
            .putString("auto_reports_sent", org.json.JSONArray().put("timed_by_hand\u0000demo\u0000band").toString()).commit()
        openLyrics()
        assertTrue(RecordingKey.of(checkNotNull(model().uiState.lyricsFor)).split('\u0000').size > 2)
        composeRule.runOnIdle { model().nudgeSync(500); model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertEquals(0, owed())
    }

    @Test
    fun legacyTimingReportGoesAfterTheUnchangedWordsAreClosed() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        openLyrics()
        owe(checkNotNull(model().uiState.lyricsFor), SongProblem.TIMED_BY_HAND, JSONObject().put("problem", "timed_by_hand"))
        val saved = org.json.JSONArray(prefs().getString("auto_reports_owed", "[]"))
        saved.getJSONObject(0).put("key", "timed_by_hand\u0000demo\u0000band")
        prefs().edit().putString("auto_reports_owed", saved.toString()).commit()
        composeRule.runOnIdle { model().allowAutoReports(true) }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems() == listOf("timed_by_hand") }
        waitUntil { owed() == 0 }
    }

    @Test
    fun timingReportGoesWhenLyricsFollowThePlayerToAnotherSong() {
        val otherRequests = fake.handler
        fake.handler = { request ->
            if (request.url.host == "lrclib.net" && request.url.queryParameter("track_name") == "Other") {
                FakeSpotify.html(request, """[{"trackName":"Other","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Other one\n[00:10.00] Other two"}]""")
            } else otherRequests(request)
        }
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band"), null, 2_000, SystemClock.elapsedRealtime())
        openLyrics()
        composeRule.runOnIdle { playback.playing.value = Following(PlaybackClock(0, SystemClock.elapsedRealtime(), playing = true), "YouTube Music", canSeek = true) }
        waitUntil { model().uiState.following?.clock?.playing == true }
        owe(checkNotNull(model().uiState.lyricsFor), SongProblem.TIMED_BY_HAND, JSONObject().put("fake", "Demo"))
        composeRule.runOnIdle { model().allowAutoReports(true) }
        composeRule.waitForIdle()
        assertEquals(1, owed())
        assertEquals(emptyList<String>(), sentFakes())

        composeRule.runOnIdle {
            playback.playing.value = null
            playback.onThePhone = Heard.Song(MusicMetadata("Other", "Band"), null, 0, SystemClock.elapsedRealtime())
        }
        waitUntil { model().uiState.lyricsFor?.title == "Other" }
        waitUntil { sentFakes().size == 1 }
        assertEquals(listOf("Demo"), sentFakes().map { JSONObject(it).getString("fake") })
        assertEquals(0, owed())
        composeRule.waitForIdle()
        assertEquals(1, sentFakes().size)
    }

    @Test
    fun legacyTimingReportWaitsWhileItsWordsAreOpenAndGoesAwayWhenPutBack() {
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        openLyrics()
        owe(checkNotNull(model().uiState.lyricsFor), SongProblem.TIMED_BY_HAND, JSONObject().put("problem", "timed_by_hand"))
        val saved = org.json.JSONArray(prefs().getString("auto_reports_owed", "[]"))
        saved.getJSONObject(0).put("key", "timed_by_hand\u0000demo\u0000band")
        prefs().edit().putString("auto_reports_owed", saved.toString()).commit()
        composeRule.runOnIdle { model().allowAutoReports(true) }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, owed())
        composeRule.runOnIdle { model().nudgeSync(500); model().resetSync() }
        assertEquals(0, owed())
        assertEquals(emptyList<String>(), problems())
    }

    @Test
    fun noTimingReportIsOwedForWordsPutBackAsTheyWere() {
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        assertEquals(1, owed())
        composeRule.runOnIdle { model().resetSync() }
        assertEquals(0, owed())
        composeRule.runOnIdle { model().nudgeSync(500) }
        assertEquals(1, owed())
        // Said no in Settings, it still waits, on the phone, for a yes.
        composeRule.runOnIdle { model().allowAutoReports(false) }
        assertEquals(1, owed())
        opened.destroyAndSettle()
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertEquals(1, owed())
    }

    @Test
    fun aYesFromTheOfferSendsEveryTimingReportOwedForOtherSongsOnce() {
        owedFor("Old one", "Old two")
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        yes()
        waitUntil { sentFakes().size == 2 }
        assertEquals(setOf("""{"fake":"Old one"}""", """{"fake":"Old two"}"""), sentFakes().toSet())
        // The song in front of the user waits to be left, as it may be put in time some more; the others are dropped.
        waitUntil { owed() == 1 }
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { problems().count { it == "timed_by_hand" } == 1 }
        waitUntil { owed() == 0 }
        // Said again, nothing goes twice.
        composeRule.runOnIdle { model().allowAutoReports(true) }
        composeRule.waitForIdle()
        assertEquals(3, sentFakes().size)
    }

    @Test
    fun turningReportsOnInSettingsSendsEveryTimingReportOwed() {
        owedFor("Old one", "Old two")
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { sentFakes().size == 2 }
        waitUntil { owed() == 0 }
        assertEquals(setOf("""{"fake":"Old one"}""", """{"fake":"Old two"}"""), sentFakes().toSet())
        assertTrue(AutoReports(prefs()).reported(MusicMetadata("Old one", "Band"), SongProblem.TIMED_BY_HAND))
    }

    @Test
    fun timingReportsOwedThatDidntGetThereWaitAndGoOnceTheUserIsOnline() {
        owedFor("Old one", "Old two")
        reportsDown = true
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().allowAutoReports(true) }
        // The first didn't get there, so the second isn't tried, as it wouldn't either; both stay.
        waitUntil { sentFakes().size == 1 }
        composeRule.waitForIdle()
        assertEquals(1, sentFakes().size)
        assertEquals(2, owed())
        reportsDown = false
        // The app started anew: they go at the start.
        opened.destroyAndSettle()
        openLyrics()
        waitUntil { owed() == 0 }
        assertEquals(3, sentFakes().size)
    }

    @Test
    fun aTimingReportOwedThatTheBoxTurnsAwayIsDroppedAndTheNextGoes() {
        owedFor("Old one", "Old two")
        // Made by a version that put more lines in it than the box takes, which it never will.
        answerTo = { body -> 400.takeIf { "Old one" in body } }
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { sentFakes().size == 2 }
        waitUntil { owed() == 0 }
        assertEquals(listOf("""{"fake":"Old one"}""", """{"fake":"Old two"}"""), sentFakes())
        // Turned away, it isn't taken as sent, so the song's words put in time again still go.
        assertFalse(AutoReports(prefs()).reported(MusicMetadata("Old one", "Band"), SongProblem.TIMED_BY_HAND))
        assertTrue(AutoReports(prefs()).reported(MusicMetadata("Old two", "Band"), SongProblem.TIMED_BY_HAND))
        // Started again, nothing is left to go.
        opened.destroyAndSettle()
        openLyrics()
        composeRule.waitForIdle()
        assertEquals(2, sentFakes().size)
    }

    @Test
    fun timingReportsOwedThatAnAnswerNotTheBoxsOnThemStopsWaitForTheNextStart() {
        owedFor("Old one", "Old two")
        answerTo = { 403 }
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { sentFakes().size == 1 }
        composeRule.waitForIdle()
        assertEquals(2, owed())
        assertEquals(0, foundToday())
    }

    @Test
    fun timingReportsOwedThatTheBoxHasNoRoomForNowWaitForTheNextStart() {
        owedFor("Old one", "Old two")
        answerTo = { 429 }
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { sentFakes().size == 1 }
        composeRule.waitForIdle()
        assertEquals(1, sentFakes().size)
        assertEquals(2, owed())
        answerTo = { null }
        opened.destroyAndSettle()
        openLyrics()
        waitUntil { owed() == 0 }
        assertEquals(3, sentFakes().size)
    }

    @Test
    fun onlyTheLatestTwentyTimingReportsAreOwed() {
        owedFor(*(1..21).map { "Song $it" }.toTypedArray())
        assertEquals(20, owed())
        openLyrics()
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { owed() == 0 }
        assertEquals(20, sentFakes().size)
        assertFalse(sentFakes().contains("""{"fake":"Song 1"}"""))
    }

    @Test
    fun aTimingReportOwedGoesAtEachStartWhileReportsAreAllowedAndNeverWhenTheyAreNot() {
        owedFor("Old one")
        prefs().edit().putBoolean("auto_reports", false).commit()
        openLyrics()
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), sentFakes())
        assertEquals(1, owed())
        opened.destroyAndSettle()
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        waitUntil { sentFakes().size == 1 }
        waitUntil { owed() == 0 }
    }

    /** Two lines, as an earlier version found them for a song. */
    private val oldLines = listOf(LyricLine(0, "Old one"), LyricLine(10_000, "Old two"))

    /** A song an earlier version kept in time, [n]th of many: from a player that names its recording, and how long it is. */
    private fun oldSong(n: Int) = MusicMetadata("Song $n", "Band", recordingId = "com.fake.player:$n", lengthMs = 200_000L)

    /**
     * What an earlier version kept for [count] songs, written by the stores it wrote them with: a line put
     * 1.5 s later in each, and the singing heard through the first when [sungFirst].
     */
    private fun keptBefore(count: Int = 1, sungFirst: Boolean = false) {
        (1..count).forEach { LyricsSyncStore(prefs()).save(oldSong(it), oldLines, listOf(SyncPoint(10_000, 11_500))) }
        if (sungFirst) SungStore(prefs()).save(oldSong(1), oldLines)
    }

    /** The reports sent on timing kept from an earlier version. */
    private fun keptSent() = sentReports().filter { it.optString("problem") == AutoReports.EARLIER }

    /** The app started, without opening anything. */
    private fun started() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.waitForIdle()
    }

    @Test
    fun timingKeptBeforeTheUpdateGoesAtTheFirstStartWhenReportsWereAllowedSayingOnlyWhatWasKept() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        keptBefore(sungFirst = true)
        LyricsSyncStore(prefs()).save(MusicMetadata("Only named", "Band"), oldLines, listOf(SyncPoint(0, 300)))
        started()
        waitUntil { keptSent().size == 2 }
        waitUntil { owed() == 0 }
        val sent = keptSent().first()
        assertTrue(sent.getString("version").isNotEmpty())
        assertTrue(sent.getString("android").isNotEmpty())
        val song = sent.getJSONObject("song")
        // As the key kept them: names as matched, with no case or spaces.
        assertEquals("song1", song.getString("title"))
        assertEquals("band", song.getString("artist"))
        assertEquals("com.fake.player:1", song.getString("recording"))
        assertEquals(200_000L, song.getLong("lengthMs"))
        assertTrue(song.getBoolean("sung"))
        val point = song.getJSONArray("timing").getJSONObject(0)
        assertEquals(10_000L, point.getLong("timedMs"))
        assertEquals(11_500L, point.getLong("heardMs"))
        // Nothing it didn't keep is made up.
        assertEquals(setOf("timedMs", "heardMs"), point.keys().asSequence().toSet())
        assertEquals(setOf("title", "artist", "recording", "lengthMs", "sung", "timing"), song.keys().asSequence().toSet())
        assertEquals(setOf("version", "android", "problem", "song", AutoReports.ID), sent.keys().asSequence().toSet())
        // A song kept with no recording or length says neither, and wasn't heard sung.
        val named = keptSent()[1].getJSONObject("song")
        assertEquals(setOf("title", "artist", "sung", "timing"), named.keys().asSequence().toSet())
        assertFalse(named.getBoolean("sung"))
        // Timing kept from an earlier version is a share of its own, so it takes no place of the day's.
        assertEquals(0, foundToday())
        // Started again, nothing goes twice, and what this version times isn't taken for it.
        opened.destroyAndSettle()
        LyricsSyncStore(prefs()).save(oldSong(9), oldLines, listOf(SyncPoint(0, 300)))
        started()
        assertEquals(2, keptSent().size)
        assertEquals(0, owed())
    }

    @Test
    fun timingKeptBeforeTheUpdateWaitsForSettingsAndGoesWhenTurnedOn() {
        keptBefore(count = 2)
        started()
        // Not said yet: nothing goes, and it's kept.
        assertEquals(emptyList<JSONObject>(), keptSent())
        assertEquals(2, owed())
        opened.destroyAndSettle()
        started()
        assertEquals(2, owed())
        composeRule.runOnIdle { model().allowAutoReports(true) }
        waitUntil { keptSent().size == 2 }
        waitUntil { owed() == 0 }
        assertEquals(setOf("song1", "song2"), keptSent().map { it.getJSONObject("song").getString("title") }.toSet())
    }

    @Test
    fun timingKeptBeforeTheUpdateGoesOnAYesFromTheOffer() {
        keptBefore()
        openLyrics()
        assertEquals(1, owed())
        composeRule.runOnIdle { model().nudgeSync(500) }
        waitUntil { shown(offer) }
        yes()
        waitUntil { keptSent().size == 1 }
        // The song in front of the user still waits to be left.
        assertEquals(1, owed())
    }

    @Test
    fun timingKeptBeforeTheUpdateNeverGoesWhenReportsAreOffButIsKeptForSettings() {
        prefs().edit().putBoolean("auto_reports", false).commit()
        keptBefore()
        started()
        composeRule.waitForIdle()
        assertEquals(emptyList<JSONObject>(), sentReports())
        assertEquals(1, owed())
    }

    @Test
    fun timingKeptBeforeThatWentAlreadyIsntSentAgain() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        keptBefore(count = 2)
        // The first went as put in time by hand in the version before; the second as kept, before a kill.
        AutoReports(prefs()).remember(oldSong(1), SongProblem.TIMED_BY_HAND)
        val second = org.json.JSONArray(prefs().getString("auto_reports_sent", "[]")).put("${AutoReports.EARLIER}\u0000song2\u0000band\u0000com.fake.player:2\u0000200000")
        prefs().edit().putString("auto_reports_sent", second.toString()).commit()
        keptBefore(count = 3)
        started()
        waitUntil { keptSent().size == 1 }
        composeRule.waitForIdle()
        assertEquals(listOf("song3"), keptSent().map { it.getJSONObject("song").getString("title") })
    }

    @Test
    fun brokenTimingFromBeforeIsSkippedAndTheAppStarts() {
        prefs().edit().putBoolean("auto_reports", true).putString("lyrics_sync", "{not json").putString("sung_heard", "\u0000").commit()
        started()
        assertEquals(0, owed())
        opened.destroyAndSettle()
        // Songs with no points, or no name, or points that aren't two numbers each, are no timing to send.
        val odd = JSONObject()
            .put("\u0000band", JSONObject().put("points", org.json.JSONArray().put(org.json.JSONArray().put(1).put(2))))
            .put("a\u0000b", JSONObject().put("points", org.json.JSONArray()))
            .put("c\u0000d", JSONObject().put("points", org.json.JSONArray().put(org.json.JSONArray().put(1))))
            .put("e\u0000f", JSONObject())
            .put("g\u0000h", "not an object")
        prefs().edit().remove("auto_reports_earlier_read").putString("lyrics_sync", odd.toString()).commit()
        started()
        composeRule.waitForIdle()
        assertEquals(0, owed())
        assertEquals(emptyList<JSONObject>(), sentReports())
    }

    @Test
    fun twoHundredSongsKeptBeforeGoEachOnceAndWhatDidntGetThereWaitsForTheNextStart() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        keptBefore(count = 200)
        // The box takes a few, then turns the rest away, as past its limit.
        var taken = 0
        val others = fake.handler
        fake.handler = { request ->
            if (request.url.host == "report.crosstune.cc") FakeSpotify.html(request, "", code = if (++taken <= 5) 204 else 429) else others(request)
        }
        started()
        waitUntil { owed() == 195 }
        composeRule.waitForIdle()
        // One turned away stops the rest.
        assertEquals(6, keptSent().size)
        opened.destroyAndSettle()
        fake.handler = others
        started()
        waitUntil { owed() == 0 }
        val titles = keptSent().map { it.getJSONObject("song").getString("title") }
        assertEquals(201, titles.size)
        // The one turned away went again; every other went once.
        assertEquals(200, titles.toSet().size)
    }

    @Test
    fun timingReportWaitsIfItsLyricsOpenDuringThePacingDelay() {
        timingReportWaitsForLyricsDuringPacing(legacy = false, reopen = false)
    }

    @Test
    fun legacyTimingReportWaitsIfItsLyricsCloseAndReopenDuringThePacingDelay() {
        timingReportWaitsForLyricsDuringPacing(legacy = true, reopen = true)
    }

    private fun timingReportWaitsForLyricsDuringPacing(legacy: Boolean, reopen: Boolean) {
        MainActivity.reportPaceMs = MainViewModel.REPORT_PACE_MS
        playback.onThePhone = Heard.Song(MusicMetadata("Demo", "Band", recordingId = "player:recording"), null)
        openLyrics()
        val song = checkNotNull(model().uiState.lyricsFor)
        assertTrue(RecordingKey.of(song).split('\u0000').size > 2)
        owedFor("Old one")
        owe(song, SongProblem.TIMED_BY_HAND, JSONObject().put("fake", "Demo"))
        if (legacy) {
            val saved = org.json.JSONArray(prefs().getString("auto_reports_owed", "[]"))
            saved.getJSONObject(1).put("key", "timed_by_hand\u0000demo\u0000band")
            prefs().edit().putString("auto_reports_owed", saved.toString()).commit()
        }
        composeRule.runOnIdle { model().dismissLyrics(); model().allowAutoReports(true) }
        waitUntil { sentFakes().size == 1 }
        composeRule.runOnIdle { model().showLyrics() }
        waitUntil { model().uiState.lyricsFor != null && shown("Demo one") }
        if (reopen) {
            composeRule.runOnIdle { model().dismissLyrics(); model().showLyrics() }
            waitUntil { model().uiState.lyricsFor != null && shown("Demo one") }
        }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.REPORT_PACE_MS))
        composeRule.waitForIdle()
        assertEquals(listOf("Old one"), sentFakes().map { JSONObject(it).getString("fake") })
        assertEquals(1, owed())
        composeRule.runOnIdle { model().dismissLyrics() }
        waitUntil { sentFakes().size == 2 }
        assertEquals(listOf("Old one", "Demo"), sentFakes().map { JSONObject(it).getString("fake") })
    }

    @Test
    fun reportsOwedArePacedUnderTheBoxsLimit() {
        MainActivity.reportPaceMs = MainViewModel.REPORT_PACE_MS
        prefs().edit().putBoolean("auto_reports", true).commit()
        keptBefore(count = 3)
        started()
        waitUntil { keptSent().size == 1 }
        composeRule.waitForIdle()
        assertEquals(1, keptSent().size)
        // The next waits its turn.
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.REPORT_PACE_MS))
        waitUntil { keptSent().size == 2 }
        assertEquals(1, owed())
    }

    @Test
    fun reportsTurnedOffWhileTheOwedOnesWaitTheirTurnStopTheRest() {
        MainActivity.reportPaceMs = MainViewModel.REPORT_PACE_MS
        // One put in time by hand, and two timings an earlier version kept.
        owedFor("Old one")
        keptBefore(count = 2)
        prefs().edit().putBoolean("auto_reports", true).commit()
        started()
        waitUntil { sentReports().size == 1 }
        composeRule.runOnIdle { model().allowAutoReports(false) }
        repeat(3) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.REPORT_PACE_MS))
            composeRule.waitForIdle()
        }
        assertEquals(1, sentReports().size)
        // They wait on the phone, for reports turned on again.
        assertEquals(2, owed())
    }

    @Test
    fun aReportOwedThatWasPutBackWhileWaitingItsTurnIsntSent() {
        MainActivity.reportPaceMs = MainViewModel.REPORT_PACE_MS
        owedFor("Old one", "Old two")
        prefs().edit().putBoolean("auto_reports", true).commit()
        started()
        waitUntil { sentFakes().size == 1 }
        // The words of the second were put back as they were meanwhile.
        AutoReports(prefs()).owedNothing(MusicMetadata("Old two", "Band"))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MainViewModel.REPORT_PACE_MS))
        composeRule.waitForIdle()
        assertEquals(listOf("""{"fake":"Old one"}"""), sentFakes())
    }

    @Test
    fun wordsPutBackAsTheyWereArentSent() {
        prefs().edit().putBoolean("auto_reports", true).commit()
        openLyrics()
        composeRule.runOnIdle { model().nudgeSync(500) }
        composeRule.runOnIdle { model().resetSync() }
        composeRule.runOnIdle { model().dismissLyrics() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), problems())
        assertFalse(shown(offer))
    }

    @Test
    fun missingChordsForAMedleyAreNotOfferedAsAProblem() {
        prefs().edit().putBoolean("lyrics_chords", true).commit()
        fake.handler = { request ->
            val answer = if (request.url.host == "lrclib.net") {
                """[{"trackName":"Demo Medley","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] Demo one\n[00:10.00] Demo two"}]"""
            } else """{"title":"Demo Medley","author_name":"Band"}"""
            FakeSpotify.html(request, answer)
        }
        openLyrics()
        waitUntil { model().uiState.chords.tried }
        val state = model().uiState
        assertEquals("Demo Medley", state.lyricsFor?.title)
        assertNull(state.chords.sheet)
        assertFalse(state.chords.failed)
        assertFalse(state.reportOffer)
        assertTrue(problems().isEmpty())
    }

    @Test
    fun noChordsForTheWordsAreReportedWhenAllowed() {
        prefs().edit().putBoolean("auto_reports", true).putBoolean("lyrics_chords", true).commit()
        openLyrics()
        waitUntil { problems() == listOf("no_chords") }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 5L
        /** The offer takes no tap for 500 ms from the frame it first shows, so a frame more. */
        const val OFFER_ARMED_MS = 600L
    }

    @Test
    fun aWrongReadingIsSentWithOnlyTheSongTheLineTheWordAndHowItRead() {
        // Sent only when the user taps Send: whatever they said about reports sent by themselves.
        prefs().edit().putBoolean("auto_reports", false).commit()
        // Off the main thread, as on a phone, so it can be caught on its way.
        MainActivity.lookupDispatcher = Dispatchers.IO
        reportsHeld = CountDownLatch(1)
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 花の空\n[00:10.00] 星の海"}]""")
        openLyrics { model().uiState.learning.lines.isNotEmpty() && shown("星の海") }
        // The line held, its first word tapped, and the flag on it.
        composeRule.onAllNodes(hasText("星の海", substring = true))[0].performSemanticsAction(SemanticsActions.OnLongClick)
        waitUntil { runCatching { composeRule.onAllNodes(hasText("星")).onLast().performFirstLinkClick() }.isSuccess }
        val flag = hasContentDescription(string(R.string.reading_wrong)) and hasClickAction()
        waitUntil { composeRule.onAllNodes(flag).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(flag).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput(" ほし ")
        val send = composeRule.onNode(hasText(string(R.string.report_send)) and hasClickAction())
        send.performClick()
        // On its way, it can't be sent twice.
        waitUntil { model().uiState.report == ReportStatus.SENDING }
        send.assertIsNotEnabled()
        checkNotNull(reportsHeld) { "No report is held" }.countDown()
        waitUntil { model().uiState.report == null && !shown(string(R.string.reading_what_goes)) }
        assertEquals(1, fake.requestedUrls.count { it == ReportSender.URL })
        val sent = sentReport()
        assertEquals(listOf("android", "id", "problem", "reading", "song", "version"), sent.keys().asSequence().sorted().toList())
        assertEquals("wrong_reading", sent.getString("problem"))
        assertEquals("""{"title":"Demo","artist":"Band","source":"lrclib"}""", sent.getJSONObject("song").toString())
        val reading = sent.getJSONObject("reading")
        assertEquals("星の海", reading.getString("line"))
        assertEquals("星", reading.getString("word"))
        assertEquals("ほし / hoshi", reading.getString("shown"))
        assertEquals("ipadic", reading.getString("reader"))
        assertEquals("japanese", reading.getString("language"))
        assertEquals("ほし", reading.getString("right"))
    }

    @Test
    fun aWrongReadingThatDoesntGetThereSaysSo() {
        reportsDown = true
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 花の空"}]""")
        openLyrics { model().uiState.learning.lines.isNotEmpty() }
        composeRule.runOnIdle { model().reportReading(Word("花", "か", "ka"), 0, "") }
        waitUntil { model().uiState.report != ReportStatus.SENDING }
        assertEquals(ReportStatus.FAILED, model().uiState.report)
        assertFalse(sentReport().getJSONObject("reading").has("right"))
    }

    @Test
    fun wordsInLatinLettersHaveNoReadingToSend() {
        openLyrics()
        composeRule.runOnIdle { model().reportReading(Word("Demo", "demo"), 0, "") }
        composeRule.waitForIdle()
        assertTrue(sentReports().isEmpty())
        assertNull(model().uiState.report)
    }

    @Test
    fun aLineThatIsntThereHasNoReadingToSend() {
        lyricsAre("""[{"trackName":"Demo","artistName":"Band","duration":60,"syncedLyrics":"[00:00.00] 花の空"}]""")
        openLyrics { model().uiState.learning.lines.isNotEmpty() }
        composeRule.runOnIdle { model().reportReading(Word("花", "か", "ka"), 5, "") }
        composeRule.waitForIdle()
        assertTrue(sentReports().isEmpty())
        assertNull(model().uiState.report)
    }
}

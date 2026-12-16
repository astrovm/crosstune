package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Reports on the words shown, sent by hand or as problems are found, and those still owed from before. */
internal class Reporting(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val reports: ReportSender?,
    private val autoReports: AutoReports,
    private val reportPaceMs: Long,
    private val playback: PlaybackSource?,
    private val systemDispatcher: CoroutineDispatcher,
    private val found: () -> LyricsFinder.Lyrics.Found?,
    private val sung: (MusicMetadata) -> Boolean,
    private val playedIn: () -> String?,
    private val currentPlayerTiming: () -> PlayerTiming,
    private val handTiming: () -> List<HandTiming>,
    private val timedByHand: () -> Boolean
) {
    private var uiState by screen

    fun start() {
        reports?.let { autoReports.keepEarlier(it.version, Report(it.version).android) }
        sendOwed()
    }

    /** The timing log as it was when the words were last put in time by hand. */
    private var timingAtCorrection: Pair<String?, PlayerTiming>? = null

    fun noteCorrection() {
        timingAtCorrection = playedIn() to currentPlayerTiming()
    }

    /** A report on the words shown, [song]'s: how they're timed, and each line put in time by hand. */
    private fun reportOn(sender: ReportSender, song: MusicMetadata?, comment: String = "", problem: SongProblem? = null): Report {
        // Corrections heard by ear belong in the timing log, without the text of the lines.
        val byHand = if (problem == SongProblem.SUNG_OFF) emptyList() else handTiming()
        val lyrics = found()
        // Words may be left a song later. Use the player and timing log from the last hand correction together.
        val correction = timingAtCorrection?.takeIf { timedByHand() }
        val player = if (byHand.isNotEmpty() || problem?.aboutTiming == true) {
            if (correction == null) currentPlayerTiming() else correction.second
        } else null
        return Report(
            sender.version, song, timed = uiState.lyricLines.isNotEmpty() && !uiState.lyricsTimedByEar, synced = uiState.lyricsSynced,
            app = correction?.first ?: playedIn(), comment = comment, sung = song != null && sung(song), lengthMs = lyrics?.lengthMs,
            timing = byHand, problem = problem, source = lyrics?.source, player = player
        )
    }

    private sealed interface ManualReportDraft {
        data class Song(val target: String?, val comment: String, val report: Report) : ManualReportDraft
        data class Reading(val input: ReadingReport, val report: ReadingReport) : ManualReportDraft
    }

    private var manualReport: ManualReportDraft? = null
    private var manualReportJob: Job? = null

    /** Sends a report on the words shown, with what the user says is wrong. [UiState.report] says how it goes. */
    fun sendReport(comment: String) {
        val sender = reports ?: return
        if (uiState.report == ReportStatus.SENDING) return
        val target = uiState.lyricsFor?.let(RecordingKey::of)
        val draft = (manualReport as? ManualReportDraft.Song)?.takeIf { it.target == target && it.comment == comment }
            ?: ManualReportDraft.Song(target, comment, reportOn(sender, uiState.lyricsFor, comment).copy(id = java.util.UUID.randomUUID().toString()))
        sendManual(draft) { sender.send(draft.report) }
    }

    /** Sends [draft] with [send], after the one sent before it. Only the last one sent says how it went. */
    private fun sendManual(draft: ManualReportDraft, send: suspend () -> Delivery) {
        manualReport = draft
        uiState = uiState.copy(report = ReportStatus.SENDING)
        val previous = manualReportJob
        scope.launchKept({ manualReportJob = it }) {
            previous?.join()
            val delivery = send()
            if (manualReport === draft) uiState = uiState.copy(report = delivery.manualStatus)
        }
    }

    /**
     * Sends that the reading shown for [word], in line [index], is wrong, with the [right] one when the
     * user says it: only that, the line and the song. [UiState.report] says how it goes.
     */
    fun reportReading(word: Word, index: Int, right: String) {
        val sender = reports ?: return
        if (uiState.report == ReportStatus.SENDING) return
        val song = uiState.lyricsFor ?: return
        val script = uiState.learning.script ?: return
        val line = uiState.wordLines.getOrNull(index) ?: return
        val input = ReadingReport(sender.version, song, found()?.source, line, word, word.shown(uiState.learning.romajiTyped), script, right)
        val draft = (manualReport as? ManualReportDraft.Reading)?.takeIf { it.input == input }
            ?: ManualReportDraft.Reading(input, input.copy(id = java.util.UUID.randomUUID().toString()))
        sendManual(draft) { sender.send(draft.report) }
    }

    fun closeReport() {
        manualReport = null
        uiState = uiState.copy(report = null)
    }

    fun offerOwed(song: MusicMetadata) {
        if (autoReports.allowed == null && autoReports.owes(song, SongProblem.SUNG_OFF)) offerToReport(SongProblem.SUNG_OFF)
    }

    fun offerHandTiming() {
        if (autoReports.allowed == null) problemFound(SongProblem.TIMED_BY_HAND)
    }

    /**
     * The words shown not timed even after looking further. A cover's words taken from the original are untimed as
     * they should be, as it's sung in its own time.
     */
    fun reportUntimed() {
        val lyrics = found() ?: return
        if (lyrics.lines.isEmpty() && !lyrics.ofTheOriginal) problemFound(SongProblem.NO_TIMING)
    }

    /**
     * [problem] found with the words shown: reported by itself, once a song, when the user lets it;
     * offered to be from now on, while they haven't said.
     */
    fun problemFound(problem: SongProblem) {
        val song = uiState.lyricsFor ?: return
        when (autoReports.allowed) {
            true -> reportProblem(song, problem)
            null -> {
                if (problem == SongProblem.SUNG_OFF && !autoReports.reported(song, problem)) keepFarReport(song)
                offerToReport(problem)
            }
            false -> Unit
        }
    }

    /**
     * The user is asked once an app session, so a problem found when it was asked already waits for the
     * next. Another found while the offer is on screen goes with it, and Yes sends every one it's for.
     */
    private fun offerToReport(problem: SongProblem) {
        if (uiState.reportOffer) {
            uiState = uiState.copy(reportOfferFor = uiState.reportOfferFor + problem)
            return
        }
        if (!autoReports.mayAsk()) return
        autoReports.asked()
        uiState = uiState.copy(reportOfferFor = setOf(problem))
    }

    fun resetSync(song: MusicMetadata) {
        autoReports.owedNothing(song)
    }

    private fun reportProblem(song: MusicMetadata, problem: SongProblem) {
        val sender = reports ?: return
        if (autoReports.reported(song, problem)) return
        val report = reportOn(sender, song, problem = problem).copy(id = autoReports.idFor(song, problem))
        // On the phone at once, as it is so far, so nothing that ends the work below loses it: it goes at the next start.
        autoReports.owe(song, problem, report.json())
        scope.launch {
            // Found before it's followed, or before following it said anything, as a song with no words always is.
            val playing = if (report.app == null && playback != null && playback.hasAccess()) playback.follow(song).first() else null
            val player = report.player?.let { timing ->
                timing.copy(appPackage = timing.appPackage ?: playing?.appPackage, speed = timing.speed ?: playing?.let { it.clock.speed })
            }
            val json = withContext(systemDispatcher) { report.copy(app = report.app ?: playing?.app, player = player).json() }
            // In place of the one kept above, with its id, then sent from there.
            deliver(sender, autoReports.owe(song, problem, json))
        }
    }

    /**
     * [owed], kept on the phone, goes now, and how it went is null where it didn't go: past the day's share, it waits
     * for a later day, and one gone another way, or on its way already, isn't sent twice. Once on its way, it's seen
     * through, whatever cancels the rest: a report the box got is never kept to go again, and one that didn't go
     * takes no place of the day.
     */
    private suspend fun deliver(sender: ReportSender, owed: AutoReports.Owed): Delivery? {
        val going = autoReports.take(owed) ?: return null
        return withContext(NonCancellable) {
            var delivery: Delivery? = null
            try {
                sender.send(owed.json).also { delivery = it }
            } finally {
                autoReports.went(going, delivery)
            }
        }
    }

    /**
     * The words shown are left: put in time by hand, they're reported, so with the timing settled;
     * an offer made for them goes. Returns whether to check owed reports after the screen changes.
     */
    fun leaveWords(movedFar: Boolean, syncPoints: List<SyncPoint>, hasGap: Boolean): Boolean {
        val sendAfterLeaving = !timedByHand() && autoReports.allowed == true && uiState.lyricsFor != null
        // An offer for words being closed would vanish unseen, using up this session's one offer.
        reportFarIfStillMoved(movedFar, syncPoints)
        if (autoReports.allowed == null && SongProblem.SUNG_OFF in uiState.reportOfferFor &&
            uiState.lyricsFor?.let { autoReports.owes(it, SongProblem.SUNG_OFF) } == true
        ) autoReports.offerInterrupted()
        closeReport()
        val hasTiming = syncPoints.isNotEmpty() || hasGap
        if (timedByHand() && hasTiming && autoReports.allowed == true) {
            uiState.lyricsFor?.let { reportProblem(it, SongProblem.TIMED_BY_HAND) }
        }
        return sendAfterLeaving
    }

    /** A whole while moved the words far this time; report only once later whiles can no longer put them back. */
    private var farReportPending = false

    fun clearFarReport() {
        farReportPending = false
    }

    /** A whole while found the words far off: with no correction saved, it's a problem if they're left moved. */
    fun reportFarIfLeftMoved(syncPoints: List<SyncPoint>) {
        if (syncPoints.isEmpty()) farReportPending = true
    }

    /** No more of this play will be heard: a lone far match is reported only if nothing put the words back. */
    fun reportFarIfStillMoved(movedFar: Boolean, syncPoints: List<SyncPoint>) {
        if (farReportPending && movedFar && syncPoints.isEmpty()) problemFound(SongProblem.SUNG_OFF)
        farReportPending = false
    }

    /** Keep the original report until consent is decided, even if the screen later closes. */
    private fun keepFarReport(song: MusicMetadata) {
        val sender = reports ?: return
        val report = reportOn(sender, song, problem = SongProblem.SUNG_OFF).copy(id = autoReports.idFor(song, SongProblem.SUNG_OFF))
        autoReports.owe(song, SongProblem.SUNG_OFF, report.json())
    }

    /**
     * Words put in time by hand are reported once they're left, so a report on them is kept owed, whatever the
     * user said about reports: it stays on the phone. Android may end the app before the words are left, and
     * the yes may come after.
     */
    fun keepOwed() {
        val song = uiState.lyricsFor ?: return
        val sender = reports ?: return
        if (!timedByHand()) return
        val report = reportOn(sender, song, problem = SongProblem.TIMED_BY_HAND).copy(id = autoReports.idFor(song, SongProblem.TIMED_BY_HAND))
        autoReports.owe(song, SongProblem.TIMED_BY_HAND, report.json())
    }

    /**
     * Each report owed goes, once a song, and is dropped when it got there or the box turned it away; one that
     * didn't get there waits for the next time, and a problem found past the day's share for a later day.
     * Words still in front of the user are left out: they may be put in time some more, and go once they're left.
     */
    fun sendOwed() {
        val sender = reports ?: return
        if (autoReports.allowed != true) return
        scope.launch {
            autoReports.sending.withLock {
                for (owed in autoReports.owed()) {
                    // Lyrics can open or reopen while another report is sent or paced.
                    val inFront = uiState.lyricsFor?.let(autoReports::owedKeys).orEmpty()
                    if (owed.key in inFront) continue
                    // Past the day's share, or gone another way meanwhile, as the words it's for were left: it's skipped.
                    val delivery = deliver(sender, owed) ?: continue
                    // One that doesn't get there stops the rest, which wait for the next time, as they would fail too.
                    if (delivery == Delivery.FAILED || delivery == Delivery.RATE_LIMITED) break
                    // Paced under the box's 5 a minute from one phone, with room left for what's found meanwhile.
                    delay(reportPaceMs)
                }
            }
        }
    }

    /** Problems found from now on are reported by itself, or never, and those offered for go too. */
    fun allowAutoReports(allowed: Boolean) {
        autoReports.allowed = allowed
        val offered = uiState.reportOfferFor
        uiState = uiState.copy(autoReports = allowed, reportOfferFor = emptySet())
        if (!allowed) return
        // The words put in time by hand go once they're left; those of other songs, put in time before, go now.
        (offered - SongProblem.TIMED_BY_HAND).filterNot { problem ->
            uiState.lyricsFor?.let { autoReports.owes(it, problem) } == true
        }.forEach(::problemFound)
        sendOwed()
    }

    /**
     * The offer closed for now, not as a no: it isn't made again this app session, and the third close
     * is a no for good. Settings still has the switch.
     */
    fun closeAutoReportOffer() {
        autoReports.closed()
        uiState = uiState.copy(autoReports = autoReports.allowed, reportOfferFor = emptySet())
    }
}

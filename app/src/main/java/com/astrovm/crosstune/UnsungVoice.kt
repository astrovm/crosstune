package com.astrovm.crosstune

import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Detects singing in songs with no found lyrics or held instrumental-marked lyrics. */
internal class UnsungVoice(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val playback: PlaybackSource?,
    private val singing: SingingHearing?,
    private val singingModel: SingingModelFetcher,
    private val mayCalibrate: () -> Boolean,
    private val autoReports: AutoReports,
    private val reporting: Reporting,
    private val playingNow: PlayingNow,
    private val shazamLeads: () -> Boolean,
    private val nextPaused: () -> Boolean,
    private val shownPlayed: () -> Boolean,
    private val showWords: suspend (MusicMetadata, LyricsFinder.Lyrics.Found, Boolean) -> Unit,
    private val retime: suspend (MusicMetadata, LyricsFinder.Lyrics) -> Unit
) {
    private var uiState by screen

    /**
     * A song with no words shown, still to be heard for a voice: whether it's taken for an instrumental, and the whiles heard
     * so far. Words found for it that LRCLIB's marks or its title say no one sings are [held], [final] or still to be timed better.
     */
    private data class Unsung(
        val song: MusicMetadata,
        val likelyInstrumental: Boolean,
        val tries: Int = 0,
        val held: LyricsFinder.Lyrics.Found? = null,
        val final: Boolean = true,
        val heldUntilMs: Long? = null
    )

    private var unsung: Unsung? = null
    private var voiceJob: Job? = null

    /** Shows held words if no listen settles them in the time one takes: see [MainViewModel.HELD_MS]. */
    private var heldJob: Job? = null

    val activeVoiceJob: Job? get() = voiceJob

    fun reset() {
        unsung = null
        voiceJob?.cancel()
        heldJob?.cancel()
    }

    fun cancelVoice() {
        voiceJob?.cancel()
    }

    fun cancelHeld() {
        heldJob?.cancel()
        unsung = null
    }

    /**
     * No words found for [song]. Many songs in one, a medley or a whole concert, have no one song's words
     * to miss. Only a song someone sings has words to miss, so one the phone plays is heard first, while
     * Crosstune can hear it: rain, or a piece no store lists, has none. Taken for an instrumental
     * [likelyInstrumental] by its genre alone, a voice heard says it's sung after all. Not heard, as when
     * it plays elsewhere, it's reported as it always was.
     */
    suspend fun noWordsFound(song: MusicMetadata, likelyInstrumental: Boolean) {
        if (SongNames.manySongs(song)) return
        // With reports turned off, a voice heard changes nothing, but for a song taken for an instrumental.
        if (!likelyInstrumental && autoReports.allowed == false) return
        // The app is asked, as no words may come back before following it has said it plays the song.
        val canHear = singing != null && mayCalibrate() && (shownPlayed() || appPlays(song))
        // Noted, as a report of no words then says how it came to be one.
        TimingLog.note("no words, likely instrumental $likelyInstrumental, a voice ${if (canHear) "is listened for" else "can't be heard"}")
        if (canHear) {
            unsung = Unsung(song, likelyInstrumental)
            hearVoice()
        } else if (!likelyInstrumental) {
            reporting.problemFound(SongProblem.NO_LYRICS)
        }
    }

    /**
     * Whether a listen for a voice in [song] can start: the microphone's allowed, Crosstune is in sight and not naming a
     * song, and a music app on this phone plays it now. Asked of the apps, as the words come before the song's followed,
     * while what's followed is still the song before. A song heard from another device, or in an app Crosstune can't
     * see, can't be listened to.
     */
    private suspend fun listenCanStart(song: MusicMetadata): Boolean {
        if (singing == null || !mayCalibrate()) return false
        // Naming a song has the microphone, and out of sight, nothing's heard.
        if (shazamLeads() || nextPaused()) return false
        return appPlays(song)
    }

    /**
     * Whether a music app on this phone plays [song] now, as the apps say when asked: one that doesn't say in
     * [MainViewModel.APP_ASKED_MS], or a song heard from another device, isn't.
     */
    private suspend fun appPlays(song: MusicMetadata): Boolean {
        val source = playback?.takeIf { it.hasAccess() } ?: return false
        val following = withTimeoutOrNull(MainViewModel.APP_ASKED_MS) { source.follow(song).first() }
        return following?.let { it.app != null && it.clock.playing } == true
    }

    /**
     * [words] found for [song], [final] or still to be timed better, that LRCLIB's marks or its title say no one sings
     * (Issue #861): hidden while a voice is listened for, and kept hidden only as [hidesHeldWords] says. Where no listen can
     * start they show at once, and with nothing settled in the time a listen takes, they show then.
     */
    suspend fun held(song: MusicMetadata, words: LyricsFinder.Lyrics.Found, final: Boolean) {
        val waiting = Unsung(song, likelyInstrumental = true, held = words, final = final)
        if (!listenCanStart(song)) {
            settle(waiting, Listen.NOT_STARTED)
            return
        }
        TimingLog.note("LRCLIB or the title says no one sings in it: a voice is listened for before its words show")
        uiState = uiState.copy(lyricsInstrumental = true)
        val listening = waiting.copy(heldUntilMs = SystemClock.elapsedRealtime() + MainViewModel.HELD_MS)
        unsung = listening
        holdUntil(listening)
        hearVoice()
    }

    private fun holdUntil(waiting: Unsung) {
        val deadline = waiting.heldUntilMs ?: return
        heldJob?.cancel()
        scope.launchKept({ heldJob = it }) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            unsung?.takeIf { it.held === waiting.held }?.let {
                voiceJob?.cancel()
                settleLate(it, Listen.TIMED_OUT)
            }
        }
    }

    /** [heard]'s held words, by what the listen came to, [listen]: shown unless [hidesHeldWords] says. Whether they show. */
    private suspend fun settle(heard: Unsung, listen: Listen): Boolean {
        val words = heard.held ?: return false
        TimingLog.note("held words, the listen: $listen")
        if (hidesHeldWords(listen)) {
            unsung = heard
            uiState = uiState.copy(lyricsInstrumental = true)
            return false
        }
        unsung = null
        showWords(heard.song, words, listen == Listen.VOICE)
        return true
    }

    /** [settle], once the lookup's done: the words shown are timed better too, or said to be untimed. */
    private suspend fun settleLate(heard: Unsung, listen: Listen) {
        val words = heard.held ?: return
        if (!settle(heard, listen)) return
        if (!heard.final) retime(heard.song, words)
        reporting.reportUntimed()
    }

    /**
     * Hears the song with no words found for a voice, a while at a time, [MainViewModel.VOICE_TRIES] whiles apart
     * through it, as the speech model misses one in four. Heard sung, it has words no one has, which is
     * a problem found; heard nothing sung all along, it has none to find. Only while the music app on the
     * phone plays it and Crosstune is in sight; a while heard as it stops is heard again once it plays.
     */
    fun hearVoice() {
        val hearing = singing ?: return
        val waiting = unsung ?: return
        if (!mayHearVoice(waiting.song)) {
            // An active recheck for hidden words stops as soon as it cannot hear their song.
            if (waiting.tries == MainViewModel.VOICE_TRIES) voiceJob?.cancel()
            return
        }
        if (voiceJob?.isActive == true) return
        scope.launchKept({ voiceJob = it }) { listenForVoice(hearing, waiting) }
    }

    /** [hearVoice]'s listen: [waiting] heard a while at a time till it's settled, or it can't be heard for now. */
    private suspend fun listenForVoice(hearing: SingingHearing, waiting: Unsung) {
        playingNow.byEarLetsGo()
        var heard = waiting
        while (heard.tries < MainViewModel.VOICE_TRIES) {
            if (heard.tries > 0) delay(MainViewModel.VOICE_PAUSE_MS)
            val (started, sung) = hearForVoice(hearing, heard) ?: return
            TimingLog.note("voice while ${heard.tries + 1}: ${if (sung == null) "nothing heard, model missing ${hearing.missesModel}, no sound ${hearing.heardNoSound}" else "sings ${sung.sings}"}")
            // Stopped: heard again once it plays, or, for held words, shown if it isn't in time.
            if (unsung !== heard || uiState.following?.clock?.playing != true) return
            voiceIn(hearing, sung, held = heard.held != null)?.let { return heardOut(heard, it) }
            heard = voiceWindowFinished(heard, started)
        }
        if (waiting.tries < MainViewModel.VOICE_TRIES) heardOut(heard, Listen.NO_VOICE)
        if (heard.held != null) hearLater(hearing, heard)
    }

    /**
     * A while heard for a voice in [heard], and when it started. Without the speech model it can't tell an instrumental,
     * so it waits while the model downloads, the mic let go, then hears again; null when the song can't be heard by then,
     * as once it's paused, and it's heard again once it may be. Held words aren't kept hidden that long: they show, as for
     * any while not heard, and the model still comes for the next song.
     */
    private suspend fun hearForVoice(hearing: SingingHearing, heard: Unsung): Pair<Long, Sung?>? {
        val started = SystemClock.elapsedRealtime()
        val sung = hearing.hear(null, null)
        if (sung != null || !hearing.missesModel) return started to sung
        if (heard.held != null) {
            singingModel.fetchIfAllowed(hearing, offer = false)
            return started to null
        }
        if (!singingModel.fetched(singingModel.fetchIfAllowed(hearing, offer = false))) return started to null
        if (!mayHearVoice(heard.song)) return null
        return SystemClock.elapsedRealtime() to hearing.hear(null, null)
    }

    /** Count a completed window and give the next window the time the phone spent decoding this one. */
    private fun voiceWindowFinished(heard: Unsung, startedAtMs: Long): Unsung {
        val extra = (SystemClock.elapsedRealtime() - startedAtMs - VOICE_CAPTURE_MS).coerceAtLeast(0)
        val next = heard.copy(tries = heard.tries + 1, heldUntilMs = heard.heldUntilMs?.plus(extra))
        unsung = next
        if (next.heldUntilMs != heard.heldUntilMs && next.tries < MainViewModel.VOICE_TRIES) holdUntil(next)
        return next
    }

    /** Hidden words can still belong to a song that starts singing later, e.g. after a long intro. */
    private suspend fun hearLater(hearing: SingingHearing, heard: Unsung) {
        while (true) {
            delay(MainViewModel.VOICE_PAUSE_MS)
            if (unsung !== heard || !mayHearVoice(heard.song)) return
            val sung = withTimeoutOrNull(MainViewModel.HELD_MS) { hearing.hear(null, null) }
            if (unsung !== heard || !mayHearVoice(heard.song)) return
            if (sung?.sings == true) return heardOut(heard, Listen.VOICE)
        }
    }

    /**
     * What a while heard, [sung], says of a voice in the song: null while it may still be music alone. Without the speech
     * model, or with no sound to hear, as from a phone turned all the way down, nothing can be heard, so it's as if it
     * couldn't be; for [held] words, so is any while heard with nothing in it, as only sound heard can say no one sings.
     */
    private fun voiceIn(hearing: SingingHearing, sung: Sung?, held: Boolean): Listen? = when {
        sung?.sings == true -> Listen.VOICE
        sung != null -> null
        held || hearing.missesModel || hearing.heardNoSound -> Listen.FAILED
        else -> null
    }

    /** The listen for a voice in [heard] came to [listen]: its held words settled, or its missing words a problem, as they always were. */
    private suspend fun heardOut(heard: Unsung, listen: Listen) {
        if (heard.held != null) {
            heldJob?.cancel()
            return settleLate(heard, listen)
        }
        unsung = null
        if (listen != Listen.NO_VOICE) voiceHeard(heard, sung = listen == Listen.VOICE)
    }

    /** Whether [song], with no words found, may be heard for a voice now: shown, played by a music app on the phone, Crosstune in sight. */
    private fun mayHearVoice(song: MusicMetadata): Boolean {
        if (shazamLeads() || nextPaused()) return false
        // An artwork lookup can finish while the same song's words stay open.
        if (!mayCalibrate() || uiState.lyricsFor?.copy(artworkUrl = song.artworkUrl) != song) return false
        return uiState.following?.let { it.app != null && it.clock.playing } == true
    }

    /** [heard] was heard sung, or [sung] false, couldn't be heard at all: its missing words are a problem, as they always were. */
    private fun voiceHeard(heard: Unsung, sung: Boolean) {
        if (sung && heard.likelyInstrumental) uiState = uiState.copy(lyricsInstrumental = false)
        if (sung || !heard.likelyInstrumental) reporting.problemFound(SongProblem.NO_LYRICS)
    }

    companion object {
        private const val VOICE_CAPTURE_MS = SingingListener.SECONDS * 1_000L
    }
}

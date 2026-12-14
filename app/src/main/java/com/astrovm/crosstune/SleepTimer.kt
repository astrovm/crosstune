package com.astrovm.crosstune

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

/** When the sleep timer pauses the music: at [atMs], on the clock that counts since the phone started, or once the song ends, without one. */
internal data class Sleep(val atMs: Long? = null)

/**
 * Pauses the music app after a while, or once its song ends, to fall asleep to. Kept by the app
 * rather than a screen, so it pauses with Crosstune closed too.
 */
internal class SleepTimer(
    private val playback: PlaybackSource,
    private val scope: CoroutineScope,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private val sleep = MutableStateFlow<Sleep?>(null)
    private var job: Job? = null

    /** When it pauses, while it's set. */
    val set: StateFlow<Sleep?> = sleep.asStateFlow()

    /** Pauses what plays in [minutes]. */
    fun after(minutes: Int) {
        val at = now() + minutes * MINUTE_MS
        start(Sleep(at)) {
            delay(at - now())
            pauseWhatPlays()
            off()
        }
    }

    /**
     * Pauses [song] as it ends, or what plays once it's no longer playing, e.g. skipped. [app] has it when it names
     * no song, e.g. a file with no tags, as it's followed and paused there; see [PlaybackSource.follow].
     */
    fun afterSong(song: MusicMetadata, app: String? = null, session: Int? = null) = start(Sleep()) {
        playback.follow(song, app, session).collectLatest { following ->
            if (following == null) {
                pauseWhatPlays()
                return@collectLatest off()
            }
            // A stream clock runs across songs. Wait for the title to change there, and for
            // a song's own position when its title and clock are still arriving separately.
            if (following.streamClock || !following.timingKnown) return@collectLatest
            val clock = following.clock.takeIf { it.playing } ?: return@collectLatest
            val duration = following.durationMs ?: return@collectLatest
            // With no earlier observer, the first position can still belong to a longer song.
            val position = clock.positionAt(now())
            if (position > duration) return@collectLatest
            // A moment before its end, as the app may already be on to the next one at it.
            delay(((duration - position) / clock.speed).toLong() - SONG_END_EARLY_MS)
            playback.playPause(song, false, app, following.session)
            off()
        }
    }

    /** Pauses what plays first, a song or what names none, e.g. a radio station, even cast to a speaker: music to sleep to. */
    private fun pauseWhatPlays() {
        when (val first = playback.whatPlays()) {
            is WhatPlays.Named -> playback.playPause(first.song.metadata, false, first.song.app, first.song.session)
            is WhatPlays.Nameless -> if (first.playing.reportsState) playback.playPause(first.playing.played, false, first.playing.app, first.playing.session)
            // An ad names no song to pause by: its app is paused, which stops what plays after it too.
            is WhatPlays.Ad -> playback.pauseApp(first.app)
            null -> Unit
        }
    }

    fun off() {
        sleep.value = null
        job?.cancel()
        job = null
    }

    private fun start(set: Sleep, waits: suspend () -> Unit) {
        off()
        sleep.value = set
        scope.launchKept({ job = it }) { waits() }
    }

    companion object {
        const val MINUTE_MS = 60_000L

        /** How long before a song's end it's paused at. */
        const val SONG_END_EARLY_MS = 500L
    }
}

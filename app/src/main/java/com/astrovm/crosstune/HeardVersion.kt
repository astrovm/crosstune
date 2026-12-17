package com.astrovm.crosstune

import kotlin.math.abs

/**
 * One run of hearings of another version, well away from the song shown (Issue #1574). Compare their places
 * at the same instant. Retain only the last one, and only while listening to this song without a break.
 */
internal class HeardVersion(private val heard: Heard.Song, private val clock: PlaybackClock, previous: HeardVersion?) {
    private val count: Int = if (previous != null && previous.agrees(heard, clock)) previous.count + 1 else 1

    // A guest can be just a difference in spelling. Give the original one more chance to be heard.
    fun confirmed(guest: Boolean): Boolean = count >= if (guest) 3 else 2

    private fun agrees(next: Heard.Song, at: PlaybackClock): Boolean {
        if (heard.matchId != next.matchId || heard.appleMusicId != next.appleMusicId) return false
        val song = heard.metadata
        val other = next.metadata
        if (song.title != other.title || song.artist != other.artist || song.recordingId != other.recordingId) return false
        if (song.lengthMs != null && other.lengthMs != null && abs(song.lengthMs - other.lengthMs) > ExactMatcher.SAME_LENGTH_MS) return false
        return abs(clock.positionAt(at.atMs) - at.positionMs) <= MainViewModel.STEADY_MS
    }
}

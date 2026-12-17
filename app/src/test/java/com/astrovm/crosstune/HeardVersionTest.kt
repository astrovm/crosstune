package com.astrovm.crosstune

import org.junit.Assert.*
import org.junit.Test

class HeardVersionTest {
    private val song = MusicMetadata("Song (Live)", "Band", lengthMs = 200_000, recordingId = "stage")
    private val first = Heard.Song(song, "1", 80_000L, 1_000L, "show", speed = 1.5f)
    private val next = first.copy(offsetMs = 89_000L, startedAtMs = 7_000L)

    private fun Heard.Song.after(previous: HeardVersion? = null) = HeardVersion(this, requireNotNull(clock), previous)

    @Test
    fun bothClocksPutTheSongInTheSamePlaceAfterSixSecondsAtOneAndAHalfTimesSpeed() {
        val once = first.after()
        assertFalse(once.confirmed(guest = false))
        val twice = next.after(once)
        assertTrue(twice.confirmed(guest = false))
        assertFalse(twice.confirmed(guest = true))
        assertTrue(next.copy(offsetMs = 98_000L, startedAtMs = 13_000L).after(twice).confirmed(guest = true))
        assertFalse(next.copy(offsetMs = 80_000L).after(once).confirmed(guest = false))
    }

    @Test
    fun twoSecondsBetweenPlacesAndEightSecondsBetweenLengthsAreTheLimits() {
        val once = first.after()
        fun confirms(length: Long?, offset: Long) =
            next.copy(metadata = song.copy(lengthMs = length), offsetMs = offset).after(once).confirmed(guest = false)
        assertTrue(confirms(208_000L, 91_000L))
        assertTrue(confirms(192_000L, 87_000L))
        assertFalse(confirms(191_999L, 89_000L))
        assertFalse(confirms(208_001L, 89_000L))
        assertFalse(confirms(200_000L, 86_999L))
        assertFalse(confirms(200_000L, 91_001L))
        assertTrue(confirms(null, 89_000L))
        assertTrue(next.after(first.copy(metadata = song.copy(lengthMs = null)).after()).confirmed(guest = false))
    }

    @Test
    fun aDifferentSongOrRecordingStartsOverEvenAtTheSamePlace() {
        listOf(
            next.copy(matchId = "other"),
            next.copy(appleMusicId = "2"),
            next.copy(metadata = song.copy(title = "Song (Remix)")),
            next.copy(metadata = song.copy(artist = "Other")),
            next.copy(metadata = song.copy(recordingId = "session"))
        ).forEach { other ->
            val changed = other.after(first.after())
            assertFalse(changed.confirmed(guest = false))
            assertTrue(other.after(changed).confirmed(guest = false))
        }
    }
}

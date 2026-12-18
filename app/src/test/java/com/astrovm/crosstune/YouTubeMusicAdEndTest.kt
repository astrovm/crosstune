package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeMusicAdEndTest {
    @Test
    fun sixCapturedEndsConfirmTheLaterOriginEvenWhenTheGetterHasAlreadyPassedBuffering() {
        // Samsung session + 16 kHz playback capture, Nov 26, 2026. Keep the reported positions,
        // not the audio positions: the later start was closer to the audio in all six transitions.
        val ends = listOf(
            Capture(426, 18_436, 22_778, 1_675_199_163, 1_675_217_524, 55, 1_675_218_181, 47),
            Capture(426, 22_778, 227_601, 1_675_218_181, 1_675_241_052, 46, 1_675_241_266, 9),
            Capture(451, 37_848, 224_235, 1_675_509_528, 1_675_547_302, 65, 1_675_547_881, 16),
            Capture(451, 224_235, 12_074_051, 1_675_547_881, 1_675_772_235, 81, 1_675_772_638, 15),
            Capture(502, 13_056, 30_069, 1_676_079_391, 1_676_092_357, 72, 1_676_092_865, 6),
            Capture(502, 30_069, 366_898, 1_676_092_865, 1_676_123_117, 44, 1_676_123_353, 22),
        )
        for ((id, oldLength, newLength, oldStart, first, metadataAfter, later, position) in ends) {
            val history = YouTubeMusicAdEnd()
            val old = item(oldLength, id)
            val next = item(newLength, id)
            assertNull(history.heard(old, PlaybackClock(0, oldStart), oldStart, oldStart))
            assertNull(history.heard(old, PlaybackClock(0, first), first, first))
            val metadataAt = first + metadataAfter
            assertNull(history.heard(next, PlaybackClock(metadataAfter, metadataAt), metadataAt, metadataAt))
            assertTrue(history.waitsFor(next))
            // A redelivery of the first origin with a projected getter is still the same start.
            assertNull(history.heard(next, PlaybackClock(metadataAfter + 1, metadataAt + 1), metadataAt + 1, metadataAt + 1))
            val readAt = later + position
            assertEquals(old, history.heard(next, PlaybackClock(position, readAt), readAt, readAt))
            assertFalse(history.waitsFor(next))
            assertNull(history.heard(next, PlaybackClock(position + 1, readAt + 1), readAt + 1, readAt + 1))
        }
    }

    @Test
    fun aLateObserverWithOnlyTheFirstOriginCannotDistinguishACorrectionFromAnAd() {
        val history = YouTubeMusicAdEnd()
        val old = item(224_235)
        val next = item(12_074_051)
        // Without the earlier 224 s of play, a correction and an ad's end give this exact same prefix.
        val start = 1_675_772_235L
        assertNull(history.heard(old, PlaybackClock(0, start), start, start))
        assertNull(history.heard(next, PlaybackClock(81, start + 81), start + 81, start + 81))
        assertNull(history.heard(next, PlaybackClock(130, start + 130), start + 130, start + 130))
        assertFalse(history.waitsFor(next))
        assertNull(history.heard(next, null, start + 400, start + 400))
        assertNull(history.heard(next, PlaybackClock(0, start + 403), start + 403, start + 403))
    }

    @Test
    fun theResetCanComeBeforeOrAfterTheLength() {
        val old = item(20_000)
        val next = item(240_000)
        val start = 50_000L
        val oldClock = PlaybackClock(0, start)
        val end = start + old.length
        val load = PlaybackClock(0, end, playing = false)
        for (lengthFirst in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            assertNull(history.heard(old, oldClock, start, start))
            if (lengthFirst) {
                assertNull(history.heard(next, oldClock, end, end))
                assertFalse(history.waitsFor(next))
            } else {
                assertNull(history.heard(old, load, end, end))
            }
            assertNull(history.heard(next, load, end, end))
            assertTrue(history.waitsFor(next))
            // This start can have the same update time as BUFFERING.
            assertEquals(old, history.heard(next, PlaybackClock(0, end), end, end))
        }
    }

    @Test
    fun timeSpentPausedDoesNotCountAsPlaybackReachingTheOldEnd() {
        val old = item(20_000)
        val next = item(240_000)
        val start = 50_000L
        val end = start + old.length
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(old, PlaybackClock(0, start), start, start))
        assertNull(history.heard(old, null, start + 500, start + 500))
        assertNull(history.heard(old, PlaybackClock(500, end), end, end))
        assertNull(history.heard(next, PlaybackClock(501, end + 1), end + 1, end + 1))
        assertFalse(history.waitsFor(next))
    }

    @Test
    fun lateMetadataCanConfirmAStartAlreadyReadFromTheGetter() {
        val old = item(30_069)
        val next = item(366_898)
        val start = 50_000L
        val end = start + old.length
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(old, PlaybackClock(0, start), start, start))
        assertNull(history.heard(old, PlaybackClock(0, end), end, end))
        assertNull(history.heard(old, PlaybackClock(0, end + 236), end + 236, end + 236))
        assertEquals(old, history.heard(next, PlaybackClock(0, end + 236), end + 240, end + 240))
        assertFalse(history.waitsFor(next))
    }

    @Test
    fun aCandidateThatNeverStartsDoesNotRemoveAnOldLength() {
        val old = item(20_000)
        val next = item(240_000)
        val start = 50_000L
        val end = start + old.length
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(old, PlaybackClock(0, start), start, start))
        assertNull(history.heard(old, PlaybackClock(0, end), end, end))
        assertNull(history.heard(next, PlaybackClock(0, end), end, end))
        assertTrue(history.waitsFor(next))
        history.expire(end + AD_END_MS - 1)
        assertTrue(history.waitsFor(next))
        history.expire(end + AD_END_MS)
        assertFalse(history.waitsFor(next))
        assertNull(history.heard(next, PlaybackClock(0, end + AD_END_MS), end + AD_END_MS, end + AD_END_MS))
    }

    @Test
    fun anAdWaitDoesNotMoveFromAnUnknownQueueItemToAClaimedOne() {
        val old = item(20_000).copy(queueId = null)
        val next = old.copy(length = 240_000)
        val start = 50_000L
        val end = start + old.length
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(old, PlaybackClock(0, start), start, start))
        assertNull(history.heard(old, PlaybackClock(0, end), end, end))
        assertNull(history.heard(next, PlaybackClock(0, end), end, end))
        assertTrue(history.waitsFor(next))
        assertNull(history.heard(next.copy(queueId = 451), PlaybackClock(0, end + 236), end + 236, end + 236))
        assertFalse(history.waitsFor(next))
    }

    @Test
    fun aResetCannotCrossQueueItemsThroughAnUnknownId() {
        val history = YouTubeMusicAdEnd()
        val old = item(20_000, 26)
        val next = item(40_000, 27)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old.copy(queueId = null), PlaybackClock(0, 30_000), 30_000, 30_000)
        history.heard(next, PlaybackClock(0, 30_000), 30_020, 30_020)
        assertNull(history.heard(next, PlaybackClock(0, 30_500), 30_500, 30_500))
    }

    @Test
    fun aRateChangeAtTheCurrentPositionCannotConfirmARestart() {
        val pending = pendingRestart()
        assertNull(pending.heard(item(40_000), PlaybackClock(400, 30_400, speed = 2f), 30_400, 30_400))
    }

    @Test
    fun aLateRefreshMayOnlyConfirmAStartWithinTheWindow() {
        val late = pendingRestart()
        assertNull(late.heard(item(40_000), PlaybackClock(100, 31_900), 31_900, 31_900))
        val onTime = pendingRestart()
        assertEquals(item(20_000), onTime.heard(item(40_000), PlaybackClock(500, 31_900), 31_900, 31_900))
    }

    @Test
    fun aResetWithAnUnknownQueueIdStillEndsTheSameItemsAd() {
        // Issue #1291: item 26 plays to its 20 s end; its reset says no queue ID, then its length changes, still on 26.
        val history = YouTubeMusicAdEnd()
        val old = item(20_000, 26)
        val next = item(40_000, 26)
        assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(history.heard(old.copy(queueId = null), PlaybackClock(0, 30_000), 30_000, 30_000))
        assertNull(history.heard(next, PlaybackClock(0, 30_000), 30_020, 30_020))
        assertTrue(history.waitsFor(next))
        // The second start, half a second after the reset, confirms it, as the one with the same ID throughout would.
        assertEquals(old, history.heard(next, PlaybackClock(0, 30_500), 30_500, 30_500))
    }

    @Test
    fun aLengthChangeExactlyAClockStepAheadStillContinuesThePlay() {
        // Issue #1291: the new length comes at the old end, said exactly SAME_CLOCK_MS ahead of where the old play got to.
        val history = YouTubeMusicAdEnd()
        val old = item(20_000)
        val next = item(40_000)
        assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(history.heard(next, PlaybackClock(20_000 + SAME_CLOCK_MS, 30_000), 30_000, 30_000))
        assertNull(history.heard(next, PlaybackClock(0, 30_100), 30_100, 30_100))
        assertTrue(history.waitsFor(next))
        assertEquals(old, history.heard(next, PlaybackClock(0, 30_500), 30_500, 30_500))
    }

    @Test
    fun aPositionAnAdsLengthIntoTheNewItemIsNoReset() {
        // Issue #1291: said 1.5 s in, its start projected back to the old end, it's past where a reset could be.
        val history = YouTubeMusicAdEnd()
        val old = item(20_000)
        val next = item(40_000)
        assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(history.heard(next, PlaybackClock(AD_END_MS, 30_000 + AD_END_MS), 30_000 + AD_END_MS, 30_000 + AD_END_MS))
        assertFalse(history.waitsFor(next))
    }

    @Test
    fun aResetCountsForTheNextLengthOnlyUntilAnAdsLengthHasPassed() {
        // The reset at 30 s, after item 20 s long played to its end, is said again AD_END_MS later only as a new length.
        for ((after, waits) in listOf(AD_END_MS - 1 to true, AD_END_MS to false)) {
            val history = YouTubeMusicAdEnd()
            val old = item(20_000)
            val next = item(240_000)
            assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
            assertNull(history.heard(old, PlaybackClock(0, 30_000), 30_000, 30_000))
            val at = 30_000 + after
            assertNull(history.heard(next, PlaybackClock(after, at), at, at))
            assertEquals("$after ms after the reset", waits, history.waitsFor(next))
        }
    }

    @Test
    fun aStartAtTheDeadlineIsLateAndOneJustBeforeStillConfirmsTheEnd() {
        // pendingRestart's end began at 30 s, so its deadline is AD_END_MS later.
        val deadline = 30_000 + AD_END_MS
        assertNull(pendingRestart().heard(item(40_000), PlaybackClock(0, deadline), deadline, deadline))
        assertEquals(item(20_000), pendingRestart().heard(item(40_000), PlaybackClock(0, deadline - 1), deadline - 1, deadline - 1))
    }

    @Test
    fun aStartSaidAtDoubleSpeedIsProjectedBackByHalfItsPosition() {
        // 1 s into the new item at double speed, said at 32 s, it started at 31.5 s: the deadline, so late.
        assertNull(pendingRestart().heard(item(40_000), PlaybackClock(1_000, 32_000, speed = 2f), 32_000, 32_000))
        // Said at 31.9 s, it started at 31.4 s, in time.
        assertEquals(item(20_000), pendingRestart().heard(item(40_000), PlaybackClock(1_000, 31_900, speed = 2f), 31_900, 31_900))
    }

    @Test
    fun anItemWithNoLengthYetBeginsNoAdEndAndNoneEndsIn() {
        // Played on without a break, as an ad's end would, but a length of 0 is no length: there is nothing to keep or wait for.
        for ((old, next) in listOf(item(0) to item(240_000), item(20_000) to item(0))) {
            val history = YouTubeMusicAdEnd()
            assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
            val position = maxOf(old.length, AD_END_MS)
            assertNull(history.heard(next, PlaybackClock(position, 10_000 + position), 10_000 + position, 10_000 + position))
            assertNull("${old.length} to ${next.length}", history.waitingSince)
        }
        // A length said with it is waited on, from when it came.
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(item(20_000), PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(history.heard(item(240_000), PlaybackClock(20_000, 30_000), 30_000, 30_000))
        assertEquals(30_000L, history.waitingSince)
    }

    @Test
    fun playbackReachesAnEndFromAnAdsLengthInAndWithinTheSameLengthOfIt() {
        // Each played on at once into a new length: the old play reaches its end, so the end is waited on, or not.
        for ((length, position, reaches) in listOf(
            Triple(2_000L, AD_END_MS, true),
            Triple(2_000L, AD_END_MS - 1, false),
            Triple(20_000L, 20_000 - SteadyLengths.SAME_MS, true),
            Triple(20_000L, 20_000 - SteadyLengths.SAME_MS - 1, false),
        )) {
            val history = YouTubeMusicAdEnd()
            assertNull(history.heard(item(length), PlaybackClock(0, 10_000), 10_000, 10_000))
            val at = 10_000 + position
            assertNull(history.heard(item(240_000), PlaybackClock(position, at), at, at))
            assertEquals("$length long, at $position", if (reaches) at else null, history.waitingSince)
        }
    }

    @Test
    fun aNewStartMustBeAClockStepBehindTheFirstAtTheFirstsOwnSpeed() {
        // The first start is said at double speed, so a clock step is twice as far along it: 100 ms, not 50.
        for ((behind, confirms) in listOf(SAME_CLOCK_MS * 2 + 10 to true, SAME_CLOCK_MS * 2 to false, SAME_CLOCK_MS + 10 to false)) {
            val history = YouTubeMusicAdEnd()
            assertNull(history.heard(item(20_000), PlaybackClock(0, 10_000), 10_000, 10_000))
            val first = PlaybackClock(0, 30_000, speed = 2f)
            assertNull(history.heard(item(20_000), first, 30_000, 30_000))
            assertNull(history.heard(item(40_000), first, 30_000, 30_000))
            assertTrue(history.waitsFor(item(40_000)))
            // At 30.1 s the first start has played 200 ms.
            val heard = history.heard(item(40_000), PlaybackClock(200 - behind, 30_100), 30_100, 30_100)
            assertEquals("$behind ms behind", if (confirms) item(20_000) else null, heard)
        }
        // At its own speed, one exactly a clock step behind isn't yet a new start.
        val atOne = pendingRestart()
        assertNull(atOne.heard(item(40_000), PlaybackClock(100 - SAME_CLOCK_MS, 30_100), 30_100, 30_100))
        assertEquals(item(20_000), pendingRestart().heard(item(40_000), PlaybackClock(100 - SAME_CLOCK_MS - 1, 30_100), 30_100, 30_100))
    }

    @Test
    fun aSkippedAdConfirmsTheSongsLaterOriginAndRejectsInvalidSkips() {
        // Issue #1289: tapping Skip ad 5 s into a 30 s ad resets playback near 0 before the song's length arrives.
        val old = item(30_000, 426)
        val next = item(240_000, 426)
        val history = YouTubeMusicAdEnd()
        assertNull(history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(history.heard(old, PlaybackClock(0, 15_000), 15_000, 15_000))
        assertNull(history.heard(next, PlaybackClock(60, 15_060), 15_060, 15_060))
        assertTrue(history.waitsFor(next))
        assertEquals(old, history.heard(next, PlaybackClock(10, 15_310), 15_310, 15_310))
        assertFalse(history.waitsFor(next))

        // Simultaneous buffering reset and longer length on skip also waits for the song's playing start.
        val together = YouTubeMusicAdEnd()
        assertNull(together.heard(item(15_000), PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(together.heard(item(240_000), PlaybackClock(0, 15_000, playing = false), 15_000, 15_000))
        assertTrue(together.waitsFor(item(240_000)))
        assertEquals(item(15_000), together.heard(item(240_000), PlaybackClock(0, 15_250), 15_250, 15_250))

        // Only a short ad (< LONGEST_AD_MS) can skip partway through; a full song seeking back cannot.
        for ((length, waits) in listOf(LONGEST_AD_MS - 1 to true, LONGEST_AD_MS to false)) {
            val check = YouTubeMusicAdEnd()
            assertNull(check.heard(item(length), PlaybackClock(0, 10_000), 10_000, 10_000))
            assertNull(check.heard(item(240_000), PlaybackClock(0, 15_000, playing = false), 15_000, 15_000))
            assertEquals("old length $length", waits, check.waitsFor(item(240_000)))
        }

        // The backward jump must be at least AD_END_MS; a buffering stall near the current position is not a skip.
        val jumpAt = 10_000 + 500 + AD_END_MS
        for ((resetPos, waits) in listOf(500L to true, 501L to false)) {
            val check = YouTubeMusicAdEnd()
            assertNull(check.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000))
            assertNull(check.heard(item(240_000), PlaybackClock(resetPos, jumpAt, playing = false), jumpAt, jumpAt))
            assertEquals("resetPos $resetPos", waits, check.waitsFor(item(240_000)))
        }

        // A buffering item (not playing) resetting to 0 cannot be a skipped ad.
        val buffering = YouTubeMusicAdEnd()
        assertNull(buffering.heard(item(30_000), PlaybackClock(5_000, 10_000, playing = false), 10_000, 10_000))
        assertNull(buffering.heard(item(240_000), PlaybackClock(0, 15_000, playing = false), 15_000, 15_000))
        assertFalse(buffering.waitsFor(item(240_000)))

        // A skipped ad must move to a longer item (past SAME_MS), while a natural end still allows a shorter next ad.
        for ((nextLength, waits) in listOf(
            15_000L to false,
            30_000L + SteadyLengths.SAME_MS to false,
            30_000L + SteadyLengths.SAME_MS + 1 to true,
        )) {
            val check = YouTubeMusicAdEnd()
            assertNull(check.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000))
            assertNull(check.heard(item(nextLength), PlaybackClock(0, 15_000, playing = false), 15_000, 15_000))
            assertEquals("skipped to $nextLength", waits, check.waitsFor(item(nextLength)))
        }
        val shorterAfterEnd = YouTubeMusicAdEnd()
        assertNull(shorterAfterEnd.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000))
        assertNull(shorterAfterEnd.heard(item(15_000), PlaybackClock(0, 40_000, playing = false), 40_000, 40_000))
        assertTrue(shorterAfterEnd.waitsFor(item(15_000)))
        assertEquals(item(30_000), shorterAfterEnd.heard(item(15_000), PlaybackClock(0, 40_250), 40_250, 40_250))
    }

    private fun pendingRestart() = YouTubeMusicAdEnd().apply {
        heard(item(20_000), PlaybackClock(0, 10_000), 10_000, 10_000)
        heard(item(20_000), PlaybackClock(0, 30_000), 30_000, 30_000)
        heard(item(40_000), PlaybackClock(0, 30_000), 30_000, 30_000)
    }

    private fun item(length: Long, id: Long = 451) = YouTubeMusicAdEnd.Item("Same title", "Same artist", length, id)

    private data class Capture(
        val id: Long,
        val oldLength: Long,
        val newLength: Long,
        val oldStart: Long,
        val first: Long,
        val metadataAfter: Long,
        val later: Long,
        val position: Long,
    )
}

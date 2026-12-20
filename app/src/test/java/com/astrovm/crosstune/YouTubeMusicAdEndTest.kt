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

    @Test
    fun aPausedSkipRequiresAQuickRewindAndAChangedLengthOnTheSameItem() {
        val at = 100_000L
        fun skip(old: Long = 30_000, next: Long = 240_000, jump: Long = 5_000, delay: Long = 300,
                 position: Long = 0, changedId: Boolean = false, buffered: Boolean = false): YouTubeMusicAdEnd.Item? {
            val history = YouTubeMusicAdEnd()
            val before = item(old)
            val after = item(next, if (changedId) 452 else 451)
            val pause = PlaybackClock(jump, at, playing = false)
            history.heard(before, PlaybackClock(0, at - jump), at - jump, at - jump)
            assertNull(history.heard(before, null, at, at, pause))
            assertNull(history.heard(after, null, at, at, pause))
            val start = PlaybackClock(position, at + delay)
            if (buffered) assertNull(history.heard(after, start.copy(playing = false), at + delay, at + delay))
            return history.heard(after, start, at + delay, at + delay)
        }

        assertEquals(item(30_000), skip(buffered = true))
        assertNull(skip(changedId = true))
        assertNull(skip(old = 0))
        assertNull(skip(old = 4_999))
        assertEquals(item(5_000), skip(old = 5_000))
        assertNull(skip(old = LONGEST_AD_MS))
        assertEquals(item(LONGEST_AD_MS - 1), skip(old = LONGEST_AD_MS - 1))
        assertNull(skip(next = LONGEST_AD_MS - 1))
        assertEquals(item(30_000), skip(next = LONGEST_AD_MS))
        assertNull(skip(old = LONGEST_AD_MS - SteadyLengths.SAME_MS, next = LONGEST_AD_MS))
        assertEquals(item(30_000), skip(delay = AD_END_MS - 1))
        assertNull(skip(delay = AD_END_MS))
        assertNull(skip(delay = -1))
        assertEquals(item(30_000), skip(delay = 0))
        assertNull(skip(position = -1))
        assertNull(skip(position = AD_END_MS))
        assertNull(skip(delay = AD_END_MS, position = AD_END_MS))
        assertNull(skip(position = 1, jump = AD_END_MS))
        assertEquals(item(30_000), skip(position = 1, jump = AD_END_MS + 1))
    }

    @Test
    fun neitherAnOrdinaryResumeNorAStopCanCarryAPauseToANewSongLength() {
        val history = YouTubeMusicAdEnd()
        val pause = PlaybackClock(5_000, 15_000, playing = false)
        val old = item(30_000)
        val next = item(240_000)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old, null, 15_000, 15_000, pause)
        assertNull(history.heard(next, PlaybackClock(0, 15_020), 15_020, 15_020))
        assertNull(history.heard(next, PlaybackClock(0, 15_030), 15_030, 15_030))

        history.heard(old, null, 15_040, 15_040, pause)
        history.heard(next, null, 15_050, 15_050, pause)
        history.heard(next, null, 15_060, 15_060)
        assertNull(history.heard(next, PlaybackClock(0, 15_070), 15_070, 15_070))
    }

    @Test
    fun aMidrollSeekMustLeaveAShortAdAtItsEndAndRestartBeforeTheDeadline() {
        fun resume(duration: Long = 30_000, extra: Long = 10_000, before: Long = 0, delay: Long = 500,
                   length: Long = 500_000, moved: Long = 0): YouTubeMusicAdEnd.Item? {
            val old = item(duration)
            val episode = item(length)
            val history = YouTubeMusicAdEnd()
            val at = 10_000 + duration - before
            history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
            val first = PlaybackClock(duration + extra, at)
            assertNull(history.heard(old, first, at, at))
            assertNull(history.heard(episode, first, at, at))
            return history.heard(episode, first.copy(positionMs = first.positionMs + moved, atMs = at + delay), at + delay, at + delay)
        }
        assertNull(resume(length = 60_000))
        assertEquals(item(30_000), resume(length = LONGEST_AD_MS))
        assertNull(resume(extra = 470_000))
        assertEquals(item(30_000), resume(extra = 469_999))
        assertNull(resume(moved = -SAME_CLOCK_MS - 1))
        assertEquals(item(30_000), resume(moved = -SAME_CLOCK_MS))
        assertEquals(item(30_000), resume(moved = SAME_CLOCK_MS))
        assertNull(resume(duration = LONGEST_AD_MS))
        assertEquals(item(LONGEST_AD_MS - 1), resume(duration = LONGEST_AD_MS - 1))
        assertNull(resume(extra = SteadyLengths.SAME_MS))
        assertEquals(item(30_000), resume(extra = SteadyLengths.SAME_MS + 1))
        assertNull(resume(before = SteadyLengths.SAME_MS + 1))
        assertNull(resume(delay = AD_END_MS))
        assertEquals(item(30_000), resume(delay = AD_END_MS - 1))
    }

    @Test
    fun metadataAloneDoesNotMakeAnOutOfRangeSeekOrALateStartAnAdEnd() {
        val episode = item(500_000)
        val ad = PlaybackClock(0, 10_000)
        for (position in listOf(episode.length, AD_END_MS)) {
            val history = YouTubeMusicAdEnd()
            history.heard(item(30_000), ad, 10_000, 10_000)
            assertNull(history.heard(episode, ad, 40_000, 40_000))
            val load = PlaybackClock(position, 40_100, playing = false)
            assertNull(history.heard(episode, load, 40_100, 40_100))
            assertFalse(history.waitsFor(episode))
            assertNull(history.heard(episode, PlaybackClock(position, 40_500), 40_500, 40_500))
        }
    }

    @Test
    fun aPauseOnANewQueueItemCannotEraseThePreviousRecording() {
        val history = YouTubeMusicAdEnd()
        val old = item(120_000, 26)
        val next = item(240_000, 27)
        val pause = PlaybackClock(5_000, 15_000, playing = false)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old.copy(queueId = 27), null, 15_000, 15_000, pause)
        history.heard(old.copy(queueId = 27), null, 15_010, 15_010, pause)
        history.heard(next, null, 15_020, 15_020, pause)
        assertNull(history.heard(next, PlaybackClock(0, 15_100), 15_100, 15_100))
    }

    @Test
    fun aProjectedRestartCannotRunPastTheEpisodeEnd() {
        val history = YouTubeMusicAdEnd()
        val old = item(30_000)
        val episode = item(500_000)
        val first = PlaybackClock(499_999, 40_000)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old, first, 40_000, 40_000)
        history.heard(episode, first, 40_000, 40_000)
        assertNull(history.heard(episode, PlaybackClock(500_025, 40_500), 40_500, 40_500))
    }

    @Test
    fun playbackOnANewQueueItemBeforeMetadataCannotTurnThePreviousLengthIntoAnAd() {
        val history = YouTubeMusicAdEnd()
        val old = item(120_000, 26)
        val stale = old.copy(queueId = 27)
        val next = item(240_000, 27)
        val pause = PlaybackClock(5_000, 15_001, playing = false)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(stale, PlaybackClock(5_000, 15_000), 15_000, 15_000)
        history.heard(stale, null, 15_001, 15_001, pause)
        history.heard(next, null, 15_020, 15_020, pause)
        assertNull(history.heard(next, PlaybackClock(0, 15_101), 15_101, 15_101))
    }

    @Test
    fun aPendingStartCanOnlyFollowCorrectionsToTheSameRecording() {
        val history = pendingRestart()
        val next = item(40_000)
        assertFalse(history.waitsFor(next.copy(title = "Another title")))
        assertFalse(history.waitsFor(next.copy(artist = "Another artist")))
        assertFalse(history.waitsFor(next.copy(queueId = null)))
        assertFalse(history.waitsFor(next.copy(length = next.length + SteadyLengths.SAME_MS + 1)))
        val rounded = next.copy(length = next.length - SteadyLengths.SAME_MS)
        assertTrue(history.waitsFor(rounded))
        assertEquals(item(20_000), history.heard(rounded, PlaybackClock(0, 30_200), 30_200, 30_200))
    }

    @Test
    fun aFullAdCanStartAfterItsMetadataButBeforeTheQueueIdChanges() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 27)
        val episode = item(240_000, 27)
        val old = PlaybackClock(0, 1_000)
        history.heard(item(120_000, 26).copy(title = "Previous"), old, 1_000, 1_000)
        history.heard(ad.copy(queueId = 26), old, 9_990, 9_990)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(0, 40_000), 40_000, 40_000)
        history.heard(episode, PlaybackClock(0, 40_000), 40_010, 40_010)
        assertEquals(ad, history.heard(episode, PlaybackClock(0, 40_500), 40_500, 40_500))
    }

    @Test
    fun aLostMidrollCallbackCanBeReadAtTheDeadlineWhenTheRestartWasOnTime() {
        val ad = item(30_000)
        val episode = item(500_000)
        for (lag in listOf(1_000L, 1L, 0L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(40_000, 40_000), 40_000, 40_000)
            val read = PlaybackClock(40_000 + lag, 41_500)
            assertEquals("projected by $lag", if (lag > 0) ad else null, history.heard(episode, read, 41_500, 41_500))
        }
    }

    @Test
    fun aProjectedFirstMidrollPositionIsNotARewindAtTheActualTarget() {
        val ad = item(30_000)
        val episode = item(500_000)
        for (metadataFirst in listOf(true, false)) {
            val history = YouTubeMusicAdEnd()
            val playing = PlaybackClock(0, 10_000)
            history.heard(ad, playing, 10_000, 10_000)
            val projected = PlaybackClock(40_051, 40_051)
            if (metadataFirst) history.heard(episode, playing, 39_990, 39_990)
            else history.heard(ad, projected, 40_051, 40_051)
            history.heard(episode, projected, 40_061, 40_061)
            assertEquals("metadata first: $metadataFirst", ad, history.heard(episode, PlaybackClock(40_000, 40_500), 40_500, 40_500))
        }
    }

    @Test
    fun theSongLengthCanBeRoundedWhileTheAdIsPaused() {
        val history = YouTubeMusicAdEnd()
        val ad = item(42_730)
        val pause = PlaybackClock(11_728, 21_728, playing = false)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, null, 21_728, 21_728, pause)
        history.heard(item(265_000), null, 21_753, 21_753, pause)
        assertEquals(ad, history.heard(item(265_311), PlaybackClock(0, 21_830), 21_830, 21_830))
    }

    @Test
    fun roundingTheAdLengthDuringAMidrollResetKeepsTheOriginalAd() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_258)
        val episode = item(500_000)
        val target = PlaybackClock(40_000, 40_258)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, target, 40_258, 40_258)
        history.heard(item(30_000), target, 40_268, 40_268)
        history.heard(episode, target, 40_276, 40_276)
        assertEquals(ad, history.heard(episode, PlaybackClock(40_000, 40_758), 40_758, 40_758))
    }

    @Test
    fun aQueueChangePartwayThroughATrackCannotBorrowTheClockEvenAfterTheTransitionWindow() {
        val history = YouTubeMusicAdEnd()
        val old = item(120_000, 26)
        val stale = old.copy(queueId = 27)
        val pause = PlaybackClock(7_000, 17_000, playing = false)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(stale, PlaybackClock(5_000, 15_000), 15_000, 15_000)
        history.heard(stale, null, 17_000, 17_000, pause)
        history.heard(item(240_000, 27), null, 17_010, 17_010, pause)
        assertNull(history.heard(item(240_000, 27), PlaybackClock(0, 17_100), 17_100, 17_100))
    }

    @Test
    fun correctingAPausedLengthBackToTheOriginalIsNotASkip() {
        val history = YouTubeMusicAdEnd()
        val old = item(LONGEST_AD_MS - SteadyLengths.SAME_MS)
        val pause = PlaybackClock(10_000, 20_000, playing = false)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old, null, 20_000, 20_000, pause)
        history.heard(item(300_000), null, 20_010, 20_010, pause)
        history.heard(item(LONGEST_AD_MS), null, 20_020, 20_020, pause)
        assertNull(history.heard(item(LONGEST_AD_MS), PlaybackClock(0, 20_100), 20_100, 20_100))
    }

    @Test
    fun aProjectedTargetUsesTheRemainingAdTimeAtTheReportedRate() {
        // 20 seconds remain in the ad. At twice speed it ends in ten real seconds.
        val ad = item(30_000)
        val episode = item(500_000)
        for (target in listOf(40_000L, 39_950L, 39_949L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(10_000, 30_000, speed = 2f), 30_000, 30_000)
            history.heard(episode, PlaybackClock(40_200, 40_100, speed = 2f), 40_100, 40_100)
            val resume = PlaybackClock(target, 40_500, speed = 2f)
            assertEquals(if (target >= 39_950) ad else null, history.heard(episode, resume, 40_500, 40_500))
        }
    }

    @Test
    fun anEarlyAdEndCanAlreadyHaveAProjectedEpisodePosition() {
        val old = item(30_000)
        val next = item(500_000)
        val ad = PlaybackClock(0, 10_000)
        for (metadataFirst in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            history.heard(old, ad, 10_000, 10_000)
            val first = PlaybackClock(40_051, 39_976)
            if (metadataFirst) history.heard(next, ad, 39_925, 39_925)
            else history.heard(old, first, 39_976, 39_976)
            history.heard(next, first, 39_976, 39_976)
            assertEquals(old, history.heard(next, PlaybackClock(40_000, 40_425), 40_425, 40_425))
        }
    }

    @Test
    fun aLateAdEndDoesNotExtendTheDeadlineWhileTheEpisodeBuffers() {
        for (delay in listOf(AD_END_MS - 1, AD_END_MS, AD_END_MS + 80)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val episode = item(500_000)
            val first = PlaybackClock(40_000, 40_081)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, first, 40_081, 40_081)
            history.heard(episode, first.copy(playing = false), 40_082, 40_082)
            val at = first.atMs + delay
            val resumed = history.heard(episode, first.copy(atMs = at), at, at)
            assertEquals("delay $delay", if (delay < AD_END_MS) ad else null, resumed)
        }
    }

    @Test
    fun aQueueIdChangeNearZeroCannotInheritAContinuingClock() {
        for (projected in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            val old = item(120_000, 26)
            val stale = old.copy(queueId = 27)
            val next = item(240_000, 27)
            val first = PlaybackClock(0, 10_000)
            val pause = PlaybackClock(1_510, 11_510, playing = false)
            history.heard(old, first, 10_000, 10_000)
            val same = if (projected) PlaybackClock(1_499, 11_499) else first
            history.heard(stale, same, 11_499, 11_499)
            history.heard(stale, null, 11_510, 11_510, pause)
            history.heard(next, null, 11_530, 11_530, pause)
            assertNull(history.heard(next, PlaybackClock(0, 11_610), 11_610, 11_610))
        }
    }

    @Test
    fun aCorrectedLengthBeforeTheFirstClockSetsTheEpisodeBounds() {
        val ad = item(30_000)
        val playing = PlaybackClock(0, 10_000)
        for ((early, exact) in listOf(500_000L to 500_311L, 500_311L to 500_000L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, playing, 10_000, 10_000)
            history.heard(item(early), playing, 40_000, 40_000)
            history.heard(item(exact), playing, 40_010, 40_010)
            val target = PlaybackClock(500_010, 40_015)
            history.heard(item(exact), target, 40_015, 40_015)
            assertEquals(exact > target.positionMs, history.waitsFor(item(exact)))
            val resumed = history.heard(item(exact), target.copy(atMs = 40_215), 40_215, 40_215)
            assertEquals(if (exact > target.positionMs) ad else null, resumed)
        }
    }

    @Test
    fun aRepeatedPauseCanAdvanceItsTimestampWithoutRestartingTheSkipWindow() {
        val ad = item(42_730)
        val next = item(265_311)
        val pause = PlaybackClock(11_728, 21_728, playing = false)
        for (delay in listOf(102L, AD_END_MS)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, null, 21_728, 21_728, pause)
            val repeat = pause.copy(atMs = 21_729)
            history.heard(ad, null, 21_729, 21_729, repeat)
            history.heard(next, null, 21_753, 21_753, repeat)
            val at = pause.atMs + delay
            assertEquals(if (delay < AD_END_MS) ad else null, history.heard(next, PlaybackClock(0, at), at, at))
        }
    }

    @Test
    fun pausingAnInheritedClockDoesNotGiveTheOldLengthToTheNewQueueItem() {
        val history = YouTubeMusicAdEnd()
        val inherited = item(120_000, 27)
        history.heard(item(120_000, 26), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(inherited, PlaybackClock(990, 10_990), 10_990, 10_990)
        history.heard(inherited, null, 11_000, 11_000, PlaybackClock(1_000, 11_000, playing = false))
        history.heard(inherited, PlaybackClock(1_000, 11_010), 11_010, 11_010)
        val pause = PlaybackClock(1_510, 11_520, playing = false)
        history.heard(inherited, null, 11_520, 11_520, pause)
        val song = item(240_000, 27)
        history.heard(song, null, 11_530, 11_530, pause)
        assertNull(history.heard(song, PlaybackClock(0, 11_620), 11_620, 11_620))
    }

    @Test
    fun bothTheNewMetadataAndItsFreshClockCanArriveBeforeTheQueueId() {
        val history = YouTubeMusicAdEnd()
        val old = PlaybackClock(0, 1_000)
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        history.heard(item(120_000, 26).copy(title = "Previous"), old, 1_000, 1_000)
        history.heard(ad.copy(queueId = 26), old, 9_990, 9_990)
        history.heard(ad.copy(queueId = 26), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(10, 10_010), 10_010, 10_010)
        history.heard(ad, PlaybackClock(0, 40_000), 40_000, 40_000)
        history.heard(song, PlaybackClock(0, 40_000), 40_010, 40_010)
        assertEquals(ad, history.heard(song, PlaybackClock(0, 40_500), 40_500, 40_500))
    }

    @Test
    fun anEarlyMetadataChangeCanPrecedeTheFirstProjectedPosition() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val episode = item(500_000)
        val playing = PlaybackClock(0, 10_000)
        history.heard(ad, playing, 10_000, 10_000)
        history.heard(episode, playing, 39_925, 39_925)
        history.heard(episode, PlaybackClock(40_075, 40_000), 40_000, 40_000)
        assertEquals(ad, history.heard(episode, PlaybackClock(40_000, 40_425), 40_425, 40_425))
    }

    @Test
    fun timePlayedBeforeBufferingCannotMoveAResumeInsideTheWindow() {
        val ad = item(30_000)
        val episode = item(500_000)
        for (origin in listOf(41_499L, 41_500L, 41_501L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(40_000, 40_000), 40_000, 40_000)
            for (time in listOf(40_400L, 41_495L)) {
                history.heard(episode, PlaybackClock(40_400, time, playing = false), time, time)
            }
            val read = PlaybackClock(40_400, origin)
            assertEquals(if (origin < 41_500) ad else null, history.heard(episode, read, origin, origin))
        }
    }

    @Test
    fun theLatestAdLengthDeterminesEligibilityAndTheSavedOneDeterminesRemoval() {
        for ((saved, current) in listOf(149_000L to 150_311L, 150_311L to 149_000L)) {
            val history = YouTubeMusicAdEnd()
            val playing = PlaybackClock(0, 10_000)
            history.heard(item(saved), playing, 10_000, 10_000)
            history.heard(item(current), playing, 14_999, 14_999)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(item(current), null, 15_000, 15_000, pause)
            val song = item(240_000)
            history.heard(song, null, 15_020, 15_020, pause)
            val expected = if (current < LONGEST_AD_MS) item(saved) else null
            assertEquals(expected, history.heard(song, PlaybackClock(0, 15_100), 15_100, 15_100))

            val mid = YouTubeMusicAdEnd()
            mid.heard(item(saved), playing, 10_000, 10_000)
            mid.heard(item(current), playing, 15_000, 15_000)
            val at = 10_000 + current
            val first = PlaybackClock(170_000, at)
            mid.heard(song, first, at, at)
            assertEquals(expected, mid.heard(song, first.copy(atMs = at + 500), at + 500, at + 500))
        }
    }

    @Test
    fun theEpisodeCanCorrectItsLengthAfterTheFirstTargetArrives() {
        val ad = item(30_000)
        for (targetFirst in listOf(true, false)) {
            val history = YouTubeMusicAdEnd()
            val playing = PlaybackClock(0, 10_000)
            val first = PlaybackClock(500_010, 40_000)
            history.heard(ad, playing, 10_000, 10_000)
            if (targetFirst) history.heard(ad, first, 40_000, 40_000)
            else history.heard(item(500_000), playing, 39_990, 39_990)
            history.heard(item(500_000), first, 40_010, 40_010)
            assertFalse(history.waitsFor(item(500_000)))
            val exact = item(500_311)
            history.heard(exact, first, 40_020, 40_020)
            assertTrue(history.waitsFor(exact))
            assertEquals(ad, history.heard(exact, first.copy(atMs = 40_215), 40_215, 40_215))
        }
    }

    @Test
    fun aProjectedSkipUsesTheStartTimeEvenIfTheGetterRunsLate() {
        for (delay in listOf(1_400L, 1_499L, 1_500L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val song = item(240_000)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, null, 15_000, 15_000, pause)
            history.heard(song, null, 15_020, 15_020, pause)
            val read = PlaybackClock(2 * (1_500 - delay), 16_500, speed = 2f)
            assertEquals(if (delay < AD_END_MS) ad else null, history.heard(song, read, 16_500, 16_500))
        }
    }

    @Test
    fun aLateQueueIdNeedsBothNewMetadataAndANewClockWithinTheWindow() {
        val ad = item(30_000, 27)
        val next = item(240_000, 27)
        for ((origin, delay) in listOf(9_999L to 10L, 10_000L to 0L, 10_100L to 1_499L, 10_100L to 1_500L, 10_000L to -1L)) {
            val history = YouTubeMusicAdEnd()
            assertFalse(history.sawReset)
            val playing = PlaybackClock(0, origin)
            history.heard(item(120_000, 26).copy(title = "Previous"), playing, 9_990, 9_990)
            history.heard(ad.copy(queueId = 26), playing, 10_000, 10_000)
            val changed = 10_000 + delay
            history.heard(ad, playing, changed, changed)
            val at = origin + ad.length
            val reset = PlaybackClock(0, at)
            history.heard(ad, reset, at, at)
            history.heard(next, reset, at, at)
            val expected = if (origin >= 10_000 && delay in 0 until AD_END_MS) ad else null
            assertEquals("origin $origin, queue delay $delay", expected, history.heard(next, reset.copy(atMs = at + 500), at + 500, at + 500))
        }
    }

    @Test
    fun aCorrectionWhilePausedCanDisqualifyAnAdWithoutRenewingThePause() {
        val history = YouTubeMusicAdEnd()
        val old = item(149_000)
        val pause = PlaybackClock(5_000, 15_000, playing = false)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(old, null, 15_000, 15_000, pause)
        history.heard(item(150_000), null, 15_005, 15_005, pause)
        val next = item(240_000)
        history.heard(next, null, 15_020, 15_020, pause)
        assertNull(history.heard(next, PlaybackClock(0, 15_100), 15_100, 15_100))
    }

    @Test
    fun aRoundedAdKeepsItsSavedDurationAcrossTheQueueChange() {
        val history = YouTubeMusicAdEnd()
        val old = PlaybackClock(0, 1_000)
        val ad = item(30_258, 27)
        val rounded = item(30_000, 27)
        val song = item(240_000, 27)
        history.heard(item(120_000, 26).copy(title = "Previous"), old, 1_000, 1_000)
        history.heard(ad.copy(queueId = 26), old, 9_990, 9_990)
        history.heard(ad.copy(queueId = 26), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(rounded, PlaybackClock(10, 10_010), 10_010, 10_010)
        val first = PlaybackClock(0, 40_258)
        history.heard(rounded, first, 40_258, 40_258)
        history.heard(song, first, 40_268, 40_268)
        assertEquals(ad, history.heard(song, PlaybackClock(0, 40_758), 40_758, 40_758))
    }

    @Test
    fun bufferingAnInheritedClockCannotClaimThePreviousRecording() {
        val history = YouTubeMusicAdEnd()
        val inherited = item(120_000, 27)
        history.heard(item(120_000, 26), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(inherited, PlaybackClock(990, 10_990), 10_990, 10_990)
        history.heard(inherited, PlaybackClock(1_000, 11_000, playing = false), 11_000, 11_000)
        history.heard(inherited, PlaybackClock(1_010, 11_010), 11_010, 11_010)
        val pause = PlaybackClock(1_510, 11_510, playing = false)
        history.heard(inherited, null, 11_510, 11_510, pause)
        val song = item(240_000, 27)
        history.heard(song, null, 11_520, 11_520, pause)
        assertNull(history.heard(song, PlaybackClock(0, 11_610), 11_610, 11_610))
    }

    @Test
    fun aLengthCorrectionCanDisqualifyAnAlreadyObservedReset() {
        for ((at, target) in listOf(159_000L to 170_000L, 15_000L to 0L)) {
            for (corrected in listOf(149_999L, 150_000L, 150_001L)) {
                val history = YouTubeMusicAdEnd()
                val old = item(149_000)
                val first = PlaybackClock(target, at)
                val song = item(240_000)
                history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(old, first, at, at)
                history.heard(item(corrected), first, at + 10, at + 10)
                history.heard(song, first, at + 20, at + 20)
                val later = first.copy(atMs = at + 500)
                val expected = if (corrected < LONGEST_AD_MS) old else null
                assertEquals("target $target corrected $corrected", expected, history.heard(song, later, at + 500, at + 500))
            }
        }
    }

    @Test
    fun theBufferingPositionCanBeBehindTheProjectedFirstPosition() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (origin in listOf(41_500L, 41_574L, 41_575L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(40_075, 40_075), 40_075, 40_075)
            history.heard(episode, PlaybackClock(40_000, 40_500, playing = false), 40_500, 40_500)
            val read = PlaybackClock(40_000 + 41_575 - origin, 41_575)
            assertEquals(if (origin < 41_575) ad else null, history.heard(episode, read, read.atMs, read.atMs))
        }
    }

    @Test
    fun aContinuousSpeedChangeIsNotASecondStart() {
        val history = YouTubeMusicAdEnd()
        val episode = item(240_000)
        history.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(episode, PlaybackClock(40_000, 40_000, speed = 2f), 40_000, 40_000)
        assertNull(history.heard(episode, PlaybackClock(40_400, 40_200), 40_200, 40_200))
        assertNull(history.heard(episode, PlaybackClock(40_600, 40_400), 40_400, 40_400))
    }

    @Test
    fun twoOppositeCorrectionsToOneSavedLengthCannotConfirmASkip() {
        val history = YouTubeMusicAdEnd()
        val playing = PlaybackClock(0, 10_000)
        history.heard(item(149_000), playing, 10_000, 10_000)
        history.heard(item(148_000), playing, 14_999, 14_999)
        history.heard(item(148_000), null, 15_000, 15_000, PlaybackClock(5_000, 15_000, playing = false))
        assertNull(history.heard(item(150_000), PlaybackClock(0, 15_100), 15_100, 15_100))
    }

    @Test
    fun theMidrollLimitAlsoAppliesWhenTheEpisodeDurationArrivesFirst() {
        for (duration in listOf(LONGEST_AD_MS - 1, LONGEST_AD_MS)) {
            val history = YouTubeMusicAdEnd()
            val old = item(duration)
            val song = item(240_000)
            val playing = PlaybackClock(0, 10_000)
            val at = 10_000 + duration
            history.heard(old, playing, 10_000, 10_000)
            history.heard(song, playing, at - 10, at - 10)
            history.heard(song, PlaybackClock(170_000, at), at, at)
            val expected = if (duration < LONGEST_AD_MS) old else null
            assertEquals(expected, history.heard(song, PlaybackClock(170_000, at + 500), at + 500, at + 500))
        }
    }

    @Test
    fun aRateChangeBeforeTheDurationCannotUseUpTheRestart() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val song = item(240_000)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(0, 40_000, speed = 2f), 40_000, 40_000)
        history.heard(ad, PlaybackClock(400, 40_200), 40_200, 40_200)
        assertNull(history.heard(song, PlaybackClock(600, 40_400), 40_400, 40_400))
        assertEquals(ad, history.heard(song, PlaybackClock(0, 40_500), 40_500, 40_500))
    }

    @Test
    fun theNewQueueCanBufferBetweenTheMetadataAndTheFirstClock() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        val old = PlaybackClock(0, 1_000)
        history.heard(item(120_000, 26).copy(title = "Previous"), old, 1_000, 1_000)
        history.heard(ad.copy(queueId = 26), old, 9_990, 9_990)
        history.heard(ad, PlaybackClock(9_000, 10_000, playing = false), 10_000, 10_000)
        history.heard(ad, PlaybackClock(0, 10_020), 10_020, 10_020)
        val first = PlaybackClock(0, 40_020)
        history.heard(ad, first, 40_020, 40_020)
        history.heard(song, first, 40_030, 40_030)
        assertEquals(ad, history.heard(song, PlaybackClock(0, 40_520), 40_520, 40_520))
    }

    @Test
    fun timeSpentBufferingAfterAPauseCannotCountAsSongPlayback() {
        for (at in listOf(16_499L, 16_500L, 16_900L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val song = item(240_000)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, null, 15_000, 15_000, pause)
            history.heard(song, null, 15_020, 15_020, pause)
            history.heard(song, PlaybackClock(1_000, 15_100, playing = false), 15_100, 15_100)
            history.heard(song, PlaybackClock(1_000, at - 1, playing = false), at - 1, at - 1)
            assertEquals(if (at < 16_500) ad else null, history.heard(song, PlaybackClock(1_000, at), at, at))
        }
    }

    @Test
    fun bufferingCanPrecedeThePauseOfAnAdThatWasPlaying() {
        for (played in listOf(true, false)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(42_730)
            val song = item(265_311)
            if (played) history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val pause = PlaybackClock(11_728, 21_728, playing = false)
            history.heard(ad, pause, 21_728, 21_728)
            history.heard(ad, pause, 21_730, 21_730)
            history.heard(ad, null, 21_738, 21_738, pause.copy(atMs = 21_738))
            history.heard(song, null, 21_763, 21_763, pause.copy(atMs = 21_738))
            assertEquals(if (played) ad else null, history.heard(song, PlaybackClock(0, 21_830), 21_830, 21_830))
        }
    }

    @Test
    fun aRestartCanChangeSpeedBeforeTheLengthReportsTheNewSong() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val song = item(240_000)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(0, 40_000, speed = 2f), 40_000, 40_000)
        history.heard(ad, PlaybackClock(0, 40_500), 40_500, 40_500)
        assertEquals(ad, history.heard(song, PlaybackClock(10, 40_510), 40_510, 40_510))
    }

    @Test
    fun aBufferingClockIsNotFreshPlaybackOnTheNewQueue() {
        val history = YouTubeMusicAdEnd()
        val inherited = item(120_000, 27)
        val song = item(240_000, 27)
        history.heard(inherited.copy(queueId = 26), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(inherited, PlaybackClock(990, 10_990), 10_990, 10_990)
        history.heard(inherited, PlaybackClock(1_499, 11_600, playing = false), 11_600, 11_600)
        val pause = PlaybackClock(1_500, 11_610, playing = false)
        history.heard(inherited, null, 11_610, 11_610, pause)
        history.heard(song, null, 11_620, 11_620, pause)
        assertNull(history.heard(song, PlaybackClock(0, 11_710), 11_710, 11_710))
    }

    @Test
    fun bufferingAtTheAdPositionDoesNotChangeTheSongsPlaybackOrigin() {
        val history = YouTubeMusicAdEnd()
        val ad = item(42_730)
        val song = item(265_311)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        val pause = PlaybackClock(11_728, 21_668, playing = false)
        history.heard(ad, null, 21_668, 21_668, pause)
        val stall = pause.copy(atMs = 21_680)
        history.heard(ad, stall, 21_680, 21_680)
        history.heard(song, stall, 21_693, 21_693)
        assertEquals(ad, history.heard(song, PlaybackClock(1_398, 23_168), 23_168, 23_168))
    }

    @Test
    fun aRestartRemainsObservedEvenIfAFasterClockCatchesUpBeforeMetadata() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val song = item(240_000)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(0, 40_000, speed = 2f), 40_000, 40_000)
        history.heard(ad, PlaybackClock(400, 40_200), 40_200, 40_200)
        history.heard(ad, PlaybackClock(0, 40_400, speed = 2f), 40_400, 40_400)
        val caughtUp = PlaybackClock(1_200, 41_000, speed = 2f)
        history.heard(ad, caughtUp, 41_000, 41_000)
        assertEquals(ad, history.heard(song, caughtUp, 41_010, 41_010))
    }

    @Test
    fun bufferingAfterATimelyQueueChangeCanOutlastTheMetadataWindow() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        val old = PlaybackClock(0, 10_000)
        history.heard(item(120_000, 26), old, 10_000, 10_000)
        history.heard(ad.copy(queueId = 26), old, 18_990, 18_990)
        history.heard(ad, PlaybackClock(9_000, 19_000, playing = false), 19_000, 19_000)
        history.heard(ad, PlaybackClock(0, 20_490), 20_490, 20_490)
        val reset = PlaybackClock(0, 50_490)
        history.heard(ad, reset, 50_490, 50_490)
        history.heard(song, reset, 50_500, 50_500)
        assertEquals(ad, history.heard(song, PlaybackClock(0, 50_990), 50_990, 50_990))
    }

    @Test
    fun aDurationCorrectionDuringBufferingCountsTowardsThePausedAdLimit() {
        for ((first, corrected) in listOf(149_000L to 150_000L, 150_000L to 149_000L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(first)
            val song = item(240_000)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, null, 15_000, 15_000, pause)
            val stall = pause.copy(atMs = 15_005)
            history.heard(ad, stall, 15_005, 15_005)
            history.heard(item(corrected), stall, 15_010, 15_010)
            history.heard(song, stall, 15_020, 15_020)
            assertEquals(if (corrected < 150_000) ad else null, history.heard(song, PlaybackClock(0, 15_100), 15_100, 15_100))
        }
    }

    @Test
    fun aRepeatedPauseCannotTransferAnUnknownQueueToAClaimedItem() {
        val history = YouTubeMusicAdEnd()
        val old = item(120_000).copy(queueId = null)
        val next = item(240_000, 27)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        val pause = PlaybackClock(5_000, 15_000, playing = false)
        history.heard(old, null, 15_000, 15_000, pause)
        history.heard(next.copy(queueId = null), null, 15_010, 15_010, pause)
        history.heard(next, null, 15_020, 15_020, pause)
        assertNull(history.heard(next, PlaybackClock(0, 15_100), 15_100, 15_100))
    }

    @Test
    fun aStalledQueueNeedsADistinctRewindToEstablishFreshPlayback() {
        for (position in listOf(1_499L, 1_500L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000, 27)
            val song = item(240_000, 27)
            history.heard(ad.copy(queueId = 26), PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(position, 11_500, playing = false), 11_500, 11_500)
            history.heard(ad, PlaybackClock(0, 13_000), 13_000, 13_000)
            val reset = PlaybackClock(0, 43_000)
            history.heard(ad, reset, 43_000, 43_000)
            history.heard(song, reset, 43_010, 43_010)
            assertEquals(if (position >= AD_END_MS) ad else null, history.heard(song, PlaybackClock(0, 43_500), 43_500, 43_500))
        }
    }

    @Test
    fun aStallAtTheMinimumRewindCannotBackdateALateStart() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val song = item(240_000)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        val pause = PlaybackClock(2_500, 12_500, playing = false)
        history.heard(ad, null, 12_500, 12_500, pause)
        history.heard(song, null, 12_520, 12_520, pause)
        history.heard(song, PlaybackClock(1_000, 12_530, playing = false), 12_530, 12_530)
        assertNull(history.heard(song, PlaybackClock(1_000, 14_000), 14_000, 14_000))
    }

    @Test
    fun repeatedStallsKeepTheRewindUntilTheNewQueueStarts() = stalledQueueChange(27)

    @Test
    fun aDelayedQueueIdCanArriveAtTheSecondStall() = stalledQueueChange(26)

    private fun stalledQueueChange(firstId: Long) {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        val old = PlaybackClock(0, 10_000)
        history.heard(item(120_000, 26).copy(title = "Previous"), old, 10_000, 10_000)
        history.heard(ad.copy(queueId = 26), old, 18_990, 18_990)
        history.heard(ad.copy(queueId = firstId), PlaybackClock(9_000, 19_000, playing = false), 19_000, 19_000)
        history.heard(ad, PlaybackClock(0, 19_100, playing = false), 19_100, 19_100)
        history.heard(ad, PlaybackClock(0, 20_490), 20_490, 20_490)
        val reset = PlaybackClock(0, 50_490)
        history.heard(ad, reset, 50_490, 50_490)
        history.heard(song, reset, 50_500, 50_500)
        assertEquals(ad, history.heard(song, PlaybackClock(0, 50_990), 50_990, 50_990))
    }

    @Test
    fun aStalledAdAndItsPlayingClockMustBothReachTheEnd() {
        for (gap in listOf(SteadyLengths.SAME_MS, SteadyLengths.SAME_MS + 1)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val episode = item(240_000)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(ad.length - gap, 40_000, playing = false), 40_000, 40_000)
            history.heard(ad, PlaybackClock(40_000, 40_081), 40_081, 40_081)
            history.heard(episode, PlaybackClock(40_000, 40_081), 40_100, 40_100)
            assertEquals(if (gap == SteadyLengths.SAME_MS) ad else null, history.heard(episode, PlaybackClock(40_000, 40_581), 40_581, 40_581))
        }
    }

    @Test
    fun theFirstStallAfterAPauseCanEstablishThePositionBeforeAQueueRewind() {
        val history = YouTubeMusicAdEnd()
        val old = item(30_000, 26)
        val ad = item(30_000, 27)
        val next = item(240_000, 27)
        history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
        val pause = PlaybackClock(9_000, 19_000, playing = false)
        history.heard(old, null, 19_000, 19_000, pause)
        history.heard(old, pause, 19_100, 19_100)
        history.heard(ad, PlaybackClock(0, 20_000), 20_000, 20_000)
        val first = PlaybackClock(0, 50_000)
        history.heard(ad, first, 50_000, 50_000)
        history.heard(next, first, 50_010, 50_010)
        assertEquals(ad, history.heard(next, PlaybackClock(0, 50_500), 50_500, 50_500))
    }

    @Test
    fun onlyTheBufferingItemCanOmitItsPreviouslyReportedQueueId() {
        val history = pendingRestart()
        val next = item(40_000)
        val unnamed = next.copy(queueId = null)
        assertFalse(history.waitsFor(unnamed))
        val stall = PlaybackClock(0, 30_100, playing = false)
        history.heard(unnamed, stall, 30_100, 30_100)
        assertTrue(history.waitsFor(unnamed))
        assertTrue(history.waitsFor(next))
        assertFalse(history.waitsFor(next.copy(queueId = 999)))
        assertFalse(history.waitsFor(unnamed.copy(title = "Other")))
        assertFalse(history.waitsFor(unnamed.copy(length = 50_000)))
        assertEquals(item(20_000), history.heard(next, PlaybackClock(0, 30_200), 30_200, 30_200))
    }

    @Test
    fun anEpisodeCanReportItsLengthDuringTheFinalAdStall() {
        for ((delay, gap) in listOf(0L to SteadyLengths.SAME_MS, 0L to SteadyLengths.SAME_MS + 1, 3_000L to 0L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val episode = item(240_000)
            history.heard(ad, PlaybackClock(0, 10_000 + delay), 10_000 + delay, 10_000 + delay)
            val stall = PlaybackClock(ad.length - gap, 40_000, playing = false)
            history.heard(episode, stall, 40_018, 40_018)
            history.heard(episode, PlaybackClock(40_000, 40_081), 40_081, 40_081)
            val expected = if (delay == 0L && gap <= SteadyLengths.SAME_MS) ad else null
            assertEquals(expected, history.heard(episode, PlaybackClock(40_000, 40_581), 40_581, 40_581))
        }
    }

    @Test
    fun aProjectedNewClockAndMetadataCanArriveTogetherBeforeTheQueueId() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 27)
        val next = item(240_000, 27)
        history.heard(item(120_000, 26).copy(title = "Previous"), PlaybackClock(8_900, 9_900), 9_900, 9_900)
        history.heard(ad.copy(queueId = 26), PlaybackClock(20, 10_020), 10_020, 10_020)
        history.heard(ad, PlaybackClock(100, 10_100), 10_100, 10_100)
        val first = PlaybackClock(0, 40_000)
        history.heard(ad, first, 40_000, 40_000)
        history.heard(next, first, 40_010, 40_010)
        assertEquals(ad, history.heard(next, PlaybackClock(0, 40_500), 40_500, 40_500))
    }

    @Test
    fun aStallAtTheCompletedAdWaitsWithoutClaimingAnEpisodeStart() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (gap in listOf(0L, SteadyLengths.SAME_MS, SteadyLengths.SAME_MS + 1)) {
            val history = YouTubeMusicAdEnd()
            val playing = PlaybackClock(0, 10_000)
            history.heard(ad, playing, 10_000, 10_000)
            history.heard(episode, playing, 40_000, 40_000)
            assertFalse(history.waitsFor(episode))
            val stall = PlaybackClock(ad.length - gap, 40_010, playing = false)
            history.heard(episode, stall, 40_010, 40_010)
            assertEquals(gap <= SteadyLengths.SAME_MS, history.waitsFor(episode))
            assertFalse(history.waitsFor(episode.copy(queueId = 99)))
            assertFalse(history.sawReset)
            history.heard(episode, PlaybackClock(90_000, 40_030), 40_030, 40_030)
            assertTrue(history.sawReset)
        }
    }

    @Test
    fun aBatchedPauseCannotMoveAnUnidentifiedAdToANewQueueItem() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000).copy(queueId = null)
        val song = item(240_000, 27)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        val pause = PlaybackClock(5_000, 15_000, playing = false)
        history.heard(song, null, 15_010, 15_010, pause)
        assertNull(history.heard(song, PlaybackClock(0, 15_100), 15_100, 15_100))
    }

    @Test
    fun aBatchedPauseMustAgreeWithTheObservedPlaybackBeforeRemovingALength() {
        val ad = item(120_000)
        val next = item(240_000)
        for (stall in listOf(false, true)) {
            for (gap in listOf(-1_501L, -1_500L, 60L, 1_500L, 1_501L, 25_000L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                if (stall) history.heard(ad, PlaybackClock(5_000, 15_000, playing = false), 15_000, 15_000)
                val pause = PlaybackClock(5_000 + gap, 15_000, playing = false)
                history.heard(next, null, 15_010, 15_010, pause)
                history.heard(next, null, 15_020, 15_020, pause)
                val expected = if (gap in -1_500..1_500) ad else null
                assertEquals("gap $gap, stall $stall", expected, history.heard(next, PlaybackClock(0, 15_100), 15_100, 15_100))
            }
        }
    }

    @Test
    fun aMissingIdCannotConfirmAStartOnADifferentQueueItem() {
        for (buffer in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            val track = item(120_000, 26)
            val next = item(240_000, 26)
            val first = PlaybackClock(0, 130_000)
            history.heard(track, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(track, first, 130_000, 130_000)
            history.heard(next, first, 130_010, 130_010)
            if (buffer) history.heard(next, first.copy(playing = false), 130_020, 130_020)
            val restart = PlaybackClock(0, 130_250)
            assertNull(history.heard(next.copy(queueId = null), restart, 130_250, 130_250))
            assertNull(history.heard(next.copy(queueId = 27), restart, 130_260, 130_260))
        }
    }

    @Test
    fun aBatchedPauseUsesTheLatestStallEvenAfterAnEarlierSeek() {
        for (position in listOf(30_000L, 5_000L)) {
            val history = YouTubeMusicAdEnd()
            val track = item(120_000)
            val next = item(240_000)
            history.heard(track, PlaybackClock(4_990, 14_990), 14_990, 14_990)
            history.heard(track, PlaybackClock(30_000, 15_000, playing = false), 15_000, 15_000)
            val stall = PlaybackClock(5_000, 15_005, playing = false)
            history.heard(track, stall, 15_005, 15_005)
            history.heard(track, stall, 15_006, 15_006)
            val pause = PlaybackClock(position, 15_010, playing = false)
            history.heard(next, null, 15_010, 15_010, pause)
            val expected = if (position == 5_000L) track else null
            assertEquals(expected, history.heard(next, PlaybackClock(0, 15_112), 15_112, 15_112))
        }
    }

    @Test
    fun aProjectedAdCanReachANewQueueAtFractionalSpeed() {
        for (rate in listOf(1.5f, 1.25f, 0.75f, 0.25f, 1f, 2f)) {
            val history = YouTubeMusicAdEnd()
            val track = item(120_000, 26).copy(title = "Previous")
            val ad = item(30_000, 27)
            val song = item(240_000, 27)
            val playing = PlaybackClock(0, 10_000, speed = rate)
            fun read(at: Long) = playing.copy(atMs = at, positionMs = playing.positionAt(at))
            history.heard(track, PlaybackClock(8_900, 9_900), 9_900, 9_900)
            history.heard(ad.copy(queueId = 26), read(10_021), 10_021, 10_021)
            history.heard(ad, read(10_100), 10_100, 10_100)
            val at = 10_000 + (ad.length / rate).toLong()
            val reset = PlaybackClock(0, at)
            history.heard(ad, reset, at, at)
            history.heard(song, reset, at + 10, at + 10)
            assertEquals("speed $rate", ad, history.heard(song, reset.copy(atMs = at + 500), at + 500, at + 500))
        }
    }

    @Test
    fun aMissingQueueNumberCanDelayButCannotConfirmARestart() {
        val history = pendingRestart()
        val next = item(40_000)
        val restart = PlaybackClock(0, 30_250)
        assertNull(history.heard(next.copy(queueId = null), restart, 30_250, 30_250))
        assertEquals(item(20_000), history.heard(next, restart, 30_260, 30_260))
    }

    @Test
    fun aPausedSkipAlsoNeedsTheSameQueueToConfirmTheStart() {
        for (id in listOf(26L, 27L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(120_000, 26)
            val song = item(240_000, 26)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, null, 15_000, 15_000, pause)
            history.heard(song, null, 15_010, 15_010, pause)
            val start = PlaybackClock(0, 15_100)
            assertNull(history.heard(song.copy(queueId = null), start, 15_100, 15_100))
            val expected = if (id == 26L) ad else null
            assertEquals(expected, history.heard(song.copy(queueId = id), start, 15_110, 15_110))
        }
    }

    @Test
    fun aProjectedFractionalStartKeepsTheOriginalQueueDeadline() {
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        val start = PlaybackClock(0, 10_000, speed = 0.75f)
        for (delay in listOf(AD_END_MS - 1, AD_END_MS)) {
            val history = YouTubeMusicAdEnd()
            val previous = item(120_000, 26).copy(title = "Previous")
            history.heard(previous, PlaybackClock(8_900, 9_900), 9_900, 9_900)
            history.heard(ad.copy(queueId = 26), start.copy(positionMs = 15, atMs = 10_021), 10_021, 10_021)
            val at = start.atMs + delay
            history.heard(ad, start.copy(positionMs = start.positionAt(at), atMs = at), at, at)
            val first = PlaybackClock(0, 50_000)
            history.heard(ad, first, 50_000, 50_000)
            history.heard(song, first, 50_010, 50_010)
            val expected = if (delay < AD_END_MS) ad else null
            assertEquals("queue delay $delay", expected, history.heard(song, first.copy(atMs = 50_500), 50_500, 50_500))
        }
    }

    @Test
    fun aRateChangeDoesNotMoveTheObservedStartBeforeTheNewTitle() {
        val history = YouTubeMusicAdEnd()
        val previous = item(120_000, 26).copy(title = "Previous")
        val ad = item(30_000, 27)
        val song = item(240_000, 27)
        history.heard(previous, PlaybackClock(8_900, 9_900), 9_900, 9_900)
        history.heard(ad.copy(queueId = 26), PlaybackClock(0, 10_000, speed = 1.5f), 10_000, 10_000)
        history.heard(ad.copy(queueId = 26), PlaybackClock(150, 10_100), 10_100, 10_100)
        history.heard(ad, PlaybackClock(250, 10_200), 10_200, 10_200)
        val reset = PlaybackClock(0, 39_950)
        history.heard(ad, reset, 39_950, 39_950)
        history.heard(song, reset, 39_960, 39_960)
        assertEquals(ad, history.heard(song, reset.copy(atMs = 40_450), 40_450, 40_450))
    }

    @Test
    fun aPausedSkipUsesTheObservedStartWhenTheQueueReturnsAtAnotherRate() {
        for ((id, position) in listOf(26L to 450L, 26L to 449L, 26L to 451L, 26L to 452L, 27L to 450L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000, 26)
            val song = item(240_000, 26)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, null, 15_000, 15_000, pause)
            history.heard(song, null, 15_010, 15_010, pause)
            val start = PlaybackClock(0, 15_100, speed = 1.5f)
            assertNull(history.heard(song.copy(queueId = null), start, 15_100, 15_100))
            val expected = if (id == 26L && position in 449L..451L) ad else null
            assertEquals(expected, history.heard(song.copy(queueId = id), PlaybackClock(position, 15_400), 15_400, 15_400))
        }
    }

    @Test
    fun aStaleAdStallCannotCountAsTenSecondsOfEpisodePlayback() {
        val ad = item(30_000)
        val episode = item(500_000)
        for (origin in listOf(41_499L, 41_500L, 41_501L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(40_000, 40_000), 40_000, 40_000)
            for (at in listOf(40_100L, 41_499L)) {
                history.heard(episode, PlaybackClock(30_000, at, playing = false), at, at)
            }
            val expected = if (origin < 41_500) ad else null
            assertEquals("origin $origin", expected, history.heard(episode, PlaybackClock(40_000, origin), origin, origin))
        }
    }

    @Test
    fun aCompletedAdStopsAdvancingWhileTheEpisodeBuffers() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (withAdReport in listOf(true, false)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val stall = PlaybackClock(30_000, 40_500, playing = false)
            if (withAdReport) history.heard(ad, stall, 40_500, 40_500)
            history.heard(episode, stall, 40_510, 40_510)
            assertTrue(history.waitsFor(episode))
            history.heard(episode, PlaybackClock(40_000, 41_600), 41_600, 41_600)
            assertEquals(ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
        }
    }

    @Test
    fun aStaleAdStallCannotReplaceAnEpisodeBufferPosition() {
        val history = YouTubeMusicAdEnd()
        val episode = item(240_000)
        history.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(episode, PlaybackClock(40_000, 40_000), 40_000, 40_000)
        history.heard(episode, PlaybackClock(40_400, 40_400, playing = false), 40_400, 40_400)
        history.heard(episode, PlaybackClock(30_000, 41_499, playing = false), 41_499, 41_499)
        assertNull(history.heard(episode, PlaybackClock(40_400, 41_500), 41_500, 41_500))
    }

    @Test
    fun aStallWithinTheClockToleranceCanDateAProjectedEpisodeRestart() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (gap in listOf(20L, SAME_CLOCK_MS, SAME_CLOCK_MS + 1)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(40_000, 40_000), 40_000, 40_000)
            history.heard(episode, PlaybackClock(40_000 - gap, 40_100, playing = false), 40_100, 40_100)
            val expected = if (gap <= SAME_CLOCK_MS) ad else null
            assertEquals("gap $gap", expected, history.heard(episode, PlaybackClock(40_000, 41_500), 41_500, 41_500))
        }
    }

    @Test
    fun aNewQueueNumberAndDurationCannotClaimAnUnknownItemsReset() {
        val old = item(120_000).copy(queueId = null)
        val next = item(240_000, 27)
        for (target in listOf(140_000L, 0L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(old, PlaybackClock(0, 10_000), 10_000, 10_000)
            val first = PlaybackClock(target, 130_000)
            history.heard(old, first, 130_000, 130_000)
            history.heard(next, first, 130_010, 130_010)
            assertNull(history.heard(next, PlaybackClock(target, 130_500), 130_500, 130_500))
        }
    }

    @Test
    fun aSongCanStartFromZeroAfterTheAdHasStoppedForBuffering() {
        val ad = item(30_000)
        val song = item(240_000)
        for (delay in listOf(1_499L, 1_500L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(song, PlaybackClock(30_000, 40_500, playing = false), 40_510, 40_510)
            history.heard(song, PlaybackClock(0, 41_600), 41_600, 41_600)
            val at = 40_510 + delay
            val expected = if (delay < AD_END_MS) ad else null
            assertEquals(expected, history.heard(song, PlaybackClock(0, at), at, at))
        }
    }

    @Test
    fun aStalledAdCannotTurnARewindToAnEarlierEpisodePositionIntoARestart() {
        val history = YouTubeMusicAdEnd()
        val episode = item(240_000)
        history.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(episode, PlaybackClock(30_000, 40_500, playing = false), 40_510, 40_510)
        history.heard(episode, PlaybackClock(40_000, 41_600), 41_600, 41_600)
        assertNull(history.heard(episode, PlaybackClock(35_000, 41_900), 41_900, 41_900))
    }

    @Test
    fun aCompletedAdStaysAtItsEndWhileWaitingForTheEpisodeLength() {
        for (metadataAt in listOf(41_500L, 41_501L, 41_610L)) {
            val history = YouTubeMusicAdEnd()
            val ad = item(30_000)
            val episode = item(240_000)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val stall = PlaybackClock(30_000, 40_500, playing = false)
            history.heard(ad, stall, 40_500, 40_500)
            if (metadataAt < 41_600) history.heard(episode, stall, metadataAt, metadataAt)
            val target = PlaybackClock(40_000, 41_600)
            history.heard(if (metadataAt < 41_600) episode else ad, target, 41_600, 41_600)
            if (metadataAt > 41_600) history.heard(episode, target, metadataAt, metadataAt)
            assertEquals("metadata at $metadataAt", ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
        }
    }

    @Test
    fun bufferingAtZeroBeforeTheSeekDoesNotSetTheEpisodeTarget() {
        val ad = item(30_000)
        val episode = item(240_000)
        val history = YouTubeMusicAdEnd()
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        val stall = PlaybackClock(30_000, 40_500, playing = false)
        history.heard(ad, stall, 40_500, 40_500)
        history.heard(episode, stall, 40_510, 40_510)
        history.heard(episode, PlaybackClock(0, 40_600, playing = false), 40_600, 40_600)
        assertTrue(history.waitsFor(episode))
        assertNull(history.heard(episode, PlaybackClock(40_000, 41_600), 41_600, 41_600))
        assertEquals(ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
    }

    @Test
    fun repeatedStallsCanPrecedeTheTargetAndTheNewLengthInEitherOrder() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (metadataAt in listOf(41_520L, 41_550L, 41_610L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            for (at in listOf(40_500L, 41_501L)) {
                history.heard(ad, PlaybackClock(30_000, at, playing = false), at, at)
            }
            val zero = PlaybackClock(0, 41_540, playing = false)
            val target = PlaybackClock(40_000, 41_600)
            for (at in listOf(metadataAt, zero.atMs, target.atMs).sorted()) {
                val clock = when {
                    at >= target.atMs -> target
                    at >= zero.atMs -> zero
                    else -> PlaybackClock(30_000, at, playing = false)
                }
                assertNull(history.heard(if (at >= metadataAt) episode else ad, clock, at, at))
            }
            assertEquals("metadata at $metadataAt", ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
        }
    }

    @Test
    fun theFirstBufferingPositionAfterACompletedAdCanStillStartASong() {
        val ad = item(30_000)
        val song = item(240_000)
        val history = YouTubeMusicAdEnd()
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(ad, PlaybackClock(30_000, 40_500, playing = false), 40_500, 40_500)
        val zero = PlaybackClock(0, 41_600, playing = false)
        history.heard(ad, zero, 41_600, 41_600)
        history.heard(song, zero, 41_610, 41_610)
        assertTrue(history.waitsFor(song))
        assertEquals(ad, history.heard(song, PlaybackClock(0, 41_900), 41_900, 41_900))
    }

    @Test
    fun aDelayedBatchUsesTheFirstStallTimestampToCheckTheAdEnd() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (readAt in listOf(41_500L, 41_501L, 41_599L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(30_000, 40_500, playing = false), readAt, readAt)
            assertTrue("batched at $readAt", history.waitsFor(episode))
            assertNull(history.heard(episode, PlaybackClock(40_000, 41_600), 41_600, 41_600))
            assertEquals(ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
        }
    }

    @Test
    fun theFirstEpisodeClockAfterAStallCanAlreadyIncludePlayback() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (projection in listOf(20L, 75L, 150L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(30_000, 40_500, playing = false), 40_500, 40_500)
            val projected = PlaybackClock(40_000 + projection, 41_600)
            assertNull(history.heard(episode, projected, 41_600, 41_600))
            assertTrue(history.waitsFor(episode))
            assertEquals("projected by $projection", ad, history.heard(episode, PlaybackClock(40_000, 41_900), 41_900, 41_900))
        }
    }

    @Test
    fun anEpisodeStallAndAProvisionalZeroBothNeedTwoPlayingOrigins() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (initial in listOf(PlaybackClock(0, 41_500), PlaybackClock(40_000, 41_500, playing = false))) {
            for (continued in listOf(false, true)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val stall = PlaybackClock(30_000, 40_500, playing = false)
                history.heard(ad, stall, 40_500, 40_500)
                history.heard(episode, stall, 40_510, 40_510)
                assertNull(history.heard(episode, initial, 41_500, 41_500))
                val target = PlaybackClock(40_000, 41_600)
                assertNull(history.heard(episode, target, 41_600, 41_600))
                assertTrue(history.waitsFor(episode))
                val next = PlaybackClock(if (continued) 40_300 else 40_000, 41_900)
                assertEquals(if (continued) null else ad, history.heard(episode, next, 41_900, 41_900))
            }
        }
    }

    @Test
    fun aSeekDuringAnIncompleteAdCannotBecomeAnEpisodeTarget() {
        val history = YouTubeMusicAdEnd()
        val episode = item(240_000)
        history.heard(item(30_000), PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(episode, PlaybackClock(0, 20_000), 20_000, 20_000)
        assertNull(history.heard(episode, PlaybackClock(40_000, 20_100), 20_100, 20_100))
        assertNull(history.heard(episode, PlaybackClock(40_000, 20_400), 20_400, 20_400))
    }

    @Test
    fun theFirstPlayingTargetReplacesTheBufferedPositionInEitherMetadataOrder() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (metadataFirst in listOf(false, true)) {
            for (rewind in listOf(false, true)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val stall = PlaybackClock(30_000, 40_500, playing = false)
                history.heard(ad, stall, 40_500, 40_500)
                val before = if (metadataFirst) episode else ad
                if (metadataFirst) history.heard(episode, stall, 40_510, 40_510)
                val target = PlaybackClock(40_000, 41_400, playing = false)
                assertNull(history.heard(before, target, 41_400, 41_400))
                assertNull(history.heard(before, target.copy(atMs = 41_450), 41_450, 41_450))
                assertNull(history.heard(before, PlaybackClock(0, 41_500), 41_500, 41_500))
                val start = PlaybackClock(50_000, 41_600)
                assertNull(history.heard(before, start, 41_600, 41_600))
                if (!metadataFirst) assertNull(history.heard(episode, start, 41_610, 41_610))
                val resume = PlaybackClock(if (rewind) 45_000 else 50_000, 41_900)
                assertEquals(if (rewind) null else ad, history.heard(episode, resume, 41_900, 41_900))
            }
        }
    }

    @Test
    fun onlyPlaybackSinceTheLastEpisodeStallCanExplainARewind() {
        for (first in listOf(0L, 30_000L, 50_000L)) {
            for (last in listOf(0L, 30_000L, 50_000L)) checkStalledRewind(first, last)
        }
    }

    private fun checkStalledRewind(first: Long, last: Long) {
        val ad = item(30_000)
        val episode = item(240_000)
        for (metadataFirst in listOf(true, false)) {
            for (rewind in listOf(1_000L, 61L, 60L, 10L, 0L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val stall = PlaybackClock(30_000, 40_500, playing = false)
                history.heard(ad, stall, 40_500, 40_500)
                val before = if (metadataFirst) episode else ad
                if (metadataFirst) history.heard(episode, stall, 40_510, 40_510)
                // An older buffering callback can repeat after the newer one.
                for ((at, position) in listOf(40_550L to first, 41_590L to last, 40_550L to first)) {
                    assertNull(history.heard(before, PlaybackClock(position, at, playing = false), at, at))
                }
                val start = PlaybackClock(50_000, 41_600)
                assertNull(history.heard(before, start, 41_600, 41_600))
                if (!metadataFirst) assertNull(history.heard(episode, start, 41_610, 41_610))
                val next = PlaybackClock(50_000 - rewind, 41_900)
                // Ten milliseconds of projection plus the usual 50 ms clock tolerance.
                val trace = "stalls=$first,$last metadataFirst=$metadataFirst rewind=$rewind"
                assertEquals(trace, if (rewind <= 60) ad else null,
                    history.heard(episode, next, 41_900, 41_900))
            }
        }
    }

    @Test
    fun aPlayingTargetCanHaveTheSameTimestampAsTheLastStall() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000)
        val episode = item(240_000)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        val stall = PlaybackClock(30_000, 40_500, playing = false)
        history.heard(ad, stall, 40_500, 40_500)
        history.heard(episode, stall, 40_510, 40_510)
        val target = PlaybackClock(50_000, 41_600)
        history.heard(episode, target.copy(playing = false), 41_600, 41_600)
        assertNull(history.heard(episode, target, 41_600, 41_600))
        assertEquals(ad, history.heard(episode, target.copy(atMs = 41_900), 41_900, 41_900))
    }

    @Test
    fun delayedMetadataDoesNotMoveTheTimeOfTheLastStall() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (priorStall in listOf(false, true)) {
            for (rewind in listOf(100L, 150L, 151L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val last = PlaybackClock(30_000, 41_500, playing = false)
                // Both snapshots were read at 41,595. A repeated older
                // timestamp cannot move the last observed stall backwards.
                if (priorStall) history.heard(ad, last, 41_500, 41_500)
                val reported = if (priorStall) last.copy(atMs = 40_500) else last
                history.heard(episode, reported, 41_595, 41_595)
                history.heard(episode, PlaybackClock(50_000, 41_600), 41_600, 41_600)
                val resume = PlaybackClock(50_000 - rewind, 41_900)
                assertEquals("priorStall=$priorStall rewind=$rewind", if (rewind <= 150) ad else null,
                    history.heard(episode, resume, 41_900, 41_900))
            }
        }
    }

    @Test
    fun anOlderZeroCannotReopenTheWindowForARewind() {
        for (metadataAt in listOf(40_510L, 41_595L, 41_610L)) {
            checkLastStall(metadataAt, 41_590, 30_000, stale = 0)
        }
    }

    @Test
    fun aCompletedAdStaysCompleteWhenTheLastStallMovesAwayFromItsEnd() {
        for (at in listOf(41_490L, 41_590L)) {
            for (metadataAt in listOf(40_510L, at, 41_610L)) {
                for (position in listOf(28_000L, 28_499L, 28_500L)) {
                    checkLastStall(metadataAt, at, position)
                    checkLastStall(metadataAt, at, position, stale = 50_000)
                }
            }
        }
    }

    private fun checkLastStall(metadataAt: Long, at: Long, position: Long, stale: Long? = null, playing: Boolean = false) {
        val ad = item(30_000)
        val episode = item(240_000)
        for (rewind in listOf(0L, 60L, 61L, 1_000L)) {
            val history = YouTubeMusicAdEnd()
            fun read(clock: PlaybackClock, time: Long = clock.atMs) {
                assertNull(history.heard(if (time < metadataAt) ad else episode, clock, time, time))
            }
            read(PlaybackClock(0, 10_000))
            val complete = PlaybackClock(30_000, 40_500, playing = false)
            read(complete)
            if (metadataAt < at) read(complete, metadataAt)
            if (playing) read(PlaybackClock(50_000, 40_550, playing = false))
            val latest = PlaybackClock(position, at, playing = playing)
            read(latest)
            if (metadataAt in (at + 1) until (at + 10)) read(latest, metadataAt)
            if (stale != null) read(PlaybackClock(stale, 40_550, playing = false), at + 5)
            val start = PlaybackClock(50_000, at + 10)
            read(start)
            if (metadataAt > start.atMs) read(start, metadataAt)
            val resume = PlaybackClock(50_000 - rewind, 41_900)
            val trace = "metadata=$metadataAt stall=$position@$at stale=$stale rewind=$rewind"
            assertEquals(trace, if (rewind <= 60) ad else null, history.heard(episode, resume, 41_900, 41_900))
        }
    }

    @Test
    fun aRepeatedEarlierEpisodeStallCannotBackdateTheRestart() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (resume in listOf(41_499L, 41_500L, 41_501L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val first = PlaybackClock(50_100, 40_100, playing = false)
            history.heard(episode, first, 40_100, 40_100)
            history.heard(episode, PlaybackClock(50_400, 40_400, playing = false), 40_400, 40_400)
            history.heard(episode, first, 41_495, 41_495)
            assertEquals(if (resume < 41_500) ad else null, history.heard(episode, PlaybackClock(50_400, resume), resume, resume))
        }
    }

    @Test
    fun aRepeatedStallCannotIdentifyAPlayingRestartOnAnotherQueueItem() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (id in listOf(102L, 101L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val stall = PlaybackClock(50_000, 40_200, playing = false)
            history.heard(episode, stall, 40_200, 40_200)
            val restart = PlaybackClock(50_000, 40_400)
            assertNull(history.heard(episode.copy(queueId = null), restart, 40_400, 40_400))
            assertNull(history.heard(episode, stall, 40_410, 40_410))
            assertEquals(if (id == 101L) ad else null, history.heard(episode.copy(queueId = id), restart, 40_420, 40_420))
        }
    }

    @Test
    fun progressBeforeTheDurationArrivesCannotBackdateAResume() {
        val ad = item(30_000)
        val episode = item(240_000)
        for (resume in listOf(41_999L, 42_000L, 42_001L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            history.heard(ad, PlaybackClock(50_400, 40_400, playing = false), 40_400, 40_400)
            val stall = PlaybackClock(30_000, 40_490, playing = false)
            history.heard(ad, stall, 40_490, 40_490)
            history.heard(episode, stall, 40_500, 40_500)
            assertEquals(if (resume < 42_000) ad else null, history.heard(episode, PlaybackClock(50_400, resume), resume, resume))
        }
    }

    @Test
    fun aPlayingZeroAlsoLimitsProjectionOfTheFirstEpisodePosition() {
        for (metadataAt in listOf(40_510L, 41_595L, 41_610L)) {
            checkLastStall(metadataAt, 41_590, 0, playing = true)
        }
    }

    @Test
    fun episodeProjectionCannotCrossAnObservedPlayingAdPosition() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (first in listOf(true, false)) {
            for (rewind in listOf(0L, 50L, 51L, 60L, 61L, 1_000L)) {
                val history = YouTubeMusicAdEnd()
                val before = if (first) episode else ad
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(before, PlaybackClock(29_000, 39_000), 39_000, 39_000)
                history.heard(before, PlaybackClock(29_990, 39_990), 39_990, 39_990)
                val target = PlaybackClock(50_000, 40_000)
                assertNull(history.heard(before, target, 40_000, 40_000))
                if (!first) history.heard(episode, target, 40_010, 40_010)
                val resume = PlaybackClock(50_000 - rewind, 40_300)
                val result = history.heard(episode, resume, 40_300, 40_300)
                // Early metadata allows ten milliseconds of projection. If it
                // arrives later, the target was read at the exact ad end.
                val limit = if (first) 60 else 50
                assertEquals("metadata first=$first rewind=$rewind", if (rewind <= limit) ad else null, result)
            }
        }
    }

    @Test
    fun theSameTimestampCannotIdentifyARestartAtAnotherPosition() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (id in listOf(102L, 101L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val continued = PlaybackClock(50_400, 40_400)
            history.heard(episode, continued, 40_400, 40_400)
            val restart = PlaybackClock(50_000, 40_400)
            assertNull(history.heard(episode.copy(queueId = null), restart, 40_400, 40_400))
            assertNull(history.heard(episode, continued, 40_410, 40_410))
            val result = history.heard(episode.copy(queueId = id), restart, 40_420, 40_420)
            assertEquals(if (id == 101L) ad else null, result)
        }
    }

    @Test
    fun aRestartSeenBeforeTheDurationChangeWaitsForTheSameQueue() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (id in listOf(101L, 102L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val restart = PlaybackClock(50_000, 40_400)
            history.heard(ad, restart, 40_400, 40_400)
            assertNull(history.heard(episode.copy(queueId = null), restart, 40_410, 40_410))
            val result = history.heard(episode.copy(queueId = id), restart, 40_420, 40_420)
            assertEquals(if (id == 101L) ad else null, result)
        }
    }

    @Test
    fun aFasterRestartCanCatchUpWhileItsQueueNumberIsMissing() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        val reports = listOf(101L to 0, 102L to 0, 101L to 1, 101L to 2, 101L to -1, 101L to -2)
        for ((id, rounding) in reports) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val restart = PlaybackClock(50_000, 40_400, speed = 2f)
            assertNull(history.heard(episode.copy(queueId = null), restart, 40_400, 40_400))
            val continued = PlaybackClock(50_800L + rounding, 40_800, speed = 2f)
            val result = history.heard(episode.copy(queueId = id), continued, 40_800, 40_800)
            assertEquals("id=$id rounding=$rounding", if (id == 101L && rounding in -1..1) ad else null, result)
        }
    }

    @Test
    fun playingAfterAStallLimitsHowFarTheEpisodeCanHaveAdvanced() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (rewind in listOf(0L, 60L, 61L, 1_000L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(29_000, 39_000, playing = false), 39_000, 39_000)
            history.heard(episode, PlaybackClock(29_990, 39_990), 39_990, 39_990)
            assertNull(history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000))
            val result = history.heard(episode, PlaybackClock(50_000 - rewind, 40_300), 40_300, 40_300)
            assertEquals("rewind=$rewind", if (rewind <= 60) ad else null, result)
        }
    }

    @Test
    fun anUnnumberedRewindDoesNotBecomeARestartAsItPlays() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        val missing = episode.copy(queueId = null)
        for ((id, rate) in listOf(101L to 1f, 102L to 1f, 101L to 0.5f, 101L to 2f)) {
            for (rewind in listOf(0L, 50L, 51L, 1_000L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
                val start = 50_000 - rewind
                assertNull(history.heard(missing, PlaybackClock(start, 40_300), 40_300, 40_300))
                val later = PlaybackClock(start + 1_000, 41_300, speed = rate)
                assertNull(history.heard(missing, later, 41_300, 41_300))
                val resumed = PlaybackClock(later.positionAt(41_310), 41_310, speed = rate)
                val result = history.heard(episode.copy(queueId = id), resumed, 41_310, 41_310)
                assertEquals("id=$id speed=$rate rewind=$rewind", if (id == 101L && rewind <= 50) ad else null, result)
            }
        }
    }

    @Test
    fun changingRateAfterSeekingForwardCannotTurnARewindIntoAnAdEnd() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (speed in listOf(1f, 2f, 0.5f)) {
            for (metadataFirst in listOf(true, false)) {
                val history = YouTubeMusicAdEnd()
                val current = if (metadataFirst) episode else ad
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(current, PlaybackClock(50_000, 40_000), 40_000, 40_000)
                history.heard(current, PlaybackClock(60_000, 40_200), 40_200, 40_200)
                history.heard(current, PlaybackClock(60_100, 40_300, speed), 40_300, 40_300)
                val rewind = PlaybackClock(59_000, 40_500, speed)
                assertNull("speed=$speed metadataFirst=$metadataFirst", history.heard(episode, rewind, 40_500, 40_500))
            }
        }
    }

    @Test
    fun aQueueIdAtTheDeadlineCanIdentifyAnEarlierEpisodeRestart() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (id in listOf(101L, 102L)) {
            for (at in listOf(41_599L, 41_600L, 41_601L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(episode, PlaybackClock(50_100, 40_100), 40_100, 40_100)
                val restart = PlaybackClock(50_000, 41_520)
                assertNull(history.heard(episode.copy(queueId = null), restart, 41_520, 41_520))
                val read = PlaybackClock(restart.positionAt(at), at)
                val result = history.heard(episode.copy(queueId = id), read, at, at)
                assertEquals("id=$id at=$at", if (id == 101L) ad else null, result)
            }
        }
    }

    @Test
    fun theFirstSongPositionAfterAPauseStillCountsWhenTheQueueIdArrivesAtHigherSpeed() {
        val ad = item(30_000, 101)
        val song = item(240_000, 101)
        val missing = song.copy(queueId = null)
        for (id in listOf(101L, 102L)) {
            for (at in listOf(15_899L, 15_900L, 15_901L)) {
                val history = YouTubeMusicAdEnd()
                val pause = PlaybackClock(5_000, 15_000, playing = false)
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(ad, null, 15_000, 15_000, pause)
                history.heard(song, null, 15_010, 15_010, pause)
                assertNull(history.heard(missing, PlaybackClock(0, 15_100), 15_100, 15_100))
                val faster = PlaybackClock(100, 15_200, speed = 2f)
                assertNull(history.heard(missing, faster, 15_200, 15_200))
                val read = PlaybackClock(faster.positionAt(at), at, speed = 2f)
                val result = history.heard(song.copy(queueId = id), read, at, at)
                assertEquals("id=$id at=$at", if (id == 101L) ad else null, result)
            }
        }
    }

    @Test
    fun aStallWithTheMissingQueueNumberCannotProveThatAnEpisodeRestarted() {
        val history = YouTubeMusicAdEnd()
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
        history.heard(episode, PlaybackClock(50_100, 40_100), 40_100, 40_100)
        val restart = PlaybackClock(50_000, 41_520)
        assertNull(history.heard(episode.copy(queueId = null), restart, 41_520, 41_520))
        val stall = PlaybackClock(50_080, 41_600, playing = false)
        assertNull(history.heard(episode, stall, 41_600, 41_600))
        assertNull(history.waitingSince)
    }

    @Test
    fun delayedSpeedChangesKeepThePositionReachedAtTheNewRate() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for ((before, after) in listOf(2f to 1f, 1f to 2f, 2f to 0.5f, 0.75f to 1.25f)) {
            for (delay in listOf(0L, 60L, 75L, 200L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val target = PlaybackClock(50_000, 40_000, before)
                history.heard(episode, target, 40_000, 40_000)
                val change = PlaybackClock(target.positionAt(40_100), 40_100, after)
                val at = change.atMs + delay
                val read = PlaybackClock(change.positionAt(at), at, after)
                val trace = "$before to $after after $delay ms"
                assertNull(trace, history.heard(episode, read, at, at))
                val continued = PlaybackClock(change.positionAt(40_400), 40_400, after)
                assertNull(trace, history.heard(episode, continued, 40_400, 40_400))
                assertEquals(trace, ad, history.heard(episode, PlaybackClock(50_000, 40_500, after), 40_500, 40_500))
            }
        }
    }

    @Test
    fun aProjectedAccelerationCannotHideAGenuineRestart() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (at in listOf(40_020L, 40_080L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            val change = PlaybackClock(50_020, 40_020, speed = 2f)
            assertNull(history.heard(episode, PlaybackClock(change.positionAt(at), at, speed = 2f), at, at))
            assertEquals(ad, history.heard(episode, PlaybackClock(50_000, 40_090, speed = 2f), 40_090, 40_090))
        }
    }

    @Test
    fun theSongMustReplaceTheAdBeforePlaybackEvenWhenTheQueueNumberIsMissing() {
        val ad = item(30_000, 101)
        val song = item(240_000, 101)
        for (whilePaused in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            val pause = PlaybackClock(5_000, 15_000, playing = false)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, null, 15_000, 15_000, pause)
            if (whilePaused) history.heard(song, null, 15_010, 15_010, pause)
            val missing = song.copy(queueId = null)
            assertNull(history.heard(missing, PlaybackClock(0, 15_100), 15_100, 15_100))
            assertNull(history.heard(missing, PlaybackClock(100, 15_200, speed = 2f), 15_200, 15_200))
            val confirmed = history.heard(song, PlaybackClock(1_500, 15_900, speed = 2f), 15_900, 15_900)
            assertEquals(if (whilePaused) ad else null, confirmed)
            assertNull(history.heard(song, PlaybackClock(1_500, 15_900, speed = 2f), 15_910, 15_910))
        }
    }

    @Test
    fun anInterruptedUnidentifiedClockCannotBackdateAResumeAtTheDeadline() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (at in listOf(41_599L, 41_600L, 41_601L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_100, 40_100), 40_100, 40_100)
            assertNull(history.heard(episode.copy(queueId = null), PlaybackClock(50_000, 40_400), 40_400, 40_400))
            assertNull(history.heard(episode, PlaybackClock(51_000, 41_000), 41_000, 41_000))
            history.heard(episode, PlaybackClock(51_200, 41_200, playing = false), 41_200, 41_200)
            val resume = history.heard(episode, PlaybackClock(51_200, at), at, at)
            assertEquals("resume at $at", if (at < 41_600) ad else null, resume)
        }
    }

    @Test
    fun theFirstMetadataCanPrecedeTheFirstPlayingQueueItem() {
        val ad = item(30_000, 101)
        val song = item(240_000, 101)
        for (lead in listOf(10L, AD_END_MS - 1, AD_END_MS)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad.copy(queueId = null), null, 10_000 - lead, 10_000 - lead)
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(ad, PlaybackClock(29_000, 39_000), 39_000, 39_000)
            assertNull(history.heard(song, PlaybackClock(0, 40_000), 40_000, 40_000))
            val result = history.heard(song, PlaybackClock(0, 40_500), 40_500, 40_500)
            assertEquals("lead=$lead", if (lead < AD_END_MS) ad else null, result)
        }
    }

    @Test
    fun aSlowerRateCannotExplainPlaybackAcrossAStall() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (target in listOf(0L, 50_000L)) {
            for (metadataFirst in listOf(true, false)) {
                for (stalled in listOf(true, false)) {
                    val history = YouTubeMusicAdEnd()
                    history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                    val current = if (metadataFirst) episode else ad
                    history.heard(current, PlaybackClock(target, 40_000, speed = 2f), 40_000, 40_000)
                    if (stalled) {
                        for (at in listOf(40_250L, 40_390L)) {
                            history.heard(current, PlaybackClock(target + 500, at, playing = false), at, at)
                        }
                    }
                    val resume = PlaybackClock(target + 500, 40_400)
                    val result = history.heard(episode, resume, 40_400, 40_400)
                    val trace = "target=$target metadataFirst=$metadataFirst stalled=$stalled"
                    assertEquals(trace, if (stalled) ad else null, result)
                }
            }
        }
    }

    @Test
    fun aDelayedSlowdownCannotProveANewClockOnTheNextQueueItem() {
        val original = item(120_000, 101)
        val inherited = original.copy(queueId = 102)
        val song = item(240_000, 102)
        for (immediate in listOf(false, true)) {
            val history = YouTubeMusicAdEnd()
            history.heard(original, PlaybackClock(0, 10_000, speed = 2f), 10_000, 10_000)
            if (immediate) history.heard(original, PlaybackClock(200, 10_100), 10_100, 10_100)
            history.heard(inherited, PlaybackClock(500, 10_400), 10_400, 10_400)
            history.heard(inherited, PlaybackClock(2_000, 11_900), 11_900, 11_900)
            val pause = PlaybackClock(2_000, 11_900, playing = false)
            history.heard(inherited, null, 11_900, 11_900, pause)
            history.heard(song, null, 11_910, 11_910, pause)
            assertNull(history.heard(song, PlaybackClock(0, 12_000), 12_000, 12_000))
        }
    }

    @Test
    fun earlyMetadataCanIdentifyOnlyOneQueueItem() {
        val original = item(120_000, 101)
        for (rate in listOf(1f, 2f)) {
            for (buffered in listOf(false, true)) {
                val history = YouTubeMusicAdEnd()
                history.heard(original.copy(queueId = null), null, 90, 90)
                if (buffered) history.heard(original, PlaybackClock(0, 95, playing = false), 95, 95)
                history.checkInheritedClock(original, rate)
            }
        }
    }

    @Test
    fun aQueueNumberArrivingWithMetadataClaimsItImmediately() {
        val original = item(120_000, 101)
        val first = YouTubeMusicAdEnd()
        first.heard(original, null, 90, 90)
        first.checkInheritedClock(original, 1f)
        YouTubeMusicAdEnd().checkInheritedClock(original.copy(queueId = null), 1f)

        val changed = YouTubeMusicAdEnd()
        val previous = item(240_000, 100).copy(title = "Previous")
        changed.heard(previous, PlaybackClock(80, 90), 90, 90)
        changed.checkInheritedClock(original, 1f)
    }

    private fun YouTubeMusicAdEnd.checkInheritedClock(original: YouTubeMusicAdEnd.Item, rate: Float) {
        val next = original.copy(queueId = 102)
        val song = item(240_000, 102)
        val start = PlaybackClock(0, 100, rate)
        heard(original, start, 100, 100)
        val playing = PlaybackClock(start.positionAt(200), 200)
        heard(original, playing, 200, 200)
        heard(next, PlaybackClock(playing.positionAt(500), 500), 500, 500)
        val last = PlaybackClock(playing.positionAt(2_000), 2_000)
        heard(next, last, 2_000, 2_000)
        val pause = last.copy(playing = false)
        heard(next, null, 2_000, 2_000, pause)
        heard(song, null, 2_010, 2_010, pause)
        assertNull(heard(song, PlaybackClock(0, 2_100), 2_100, 2_100))
    }

    @Test
    fun aBriefStallDoesNotHideARestartAfterSpeedingUp() = afterBriefStall(accelerate = true)

    @Test
    fun aBriefStallDoesNotTurnASlowdownIntoARestart() = afterBriefStall(accelerate = false)

    private fun afterBriefStall(accelerate: Boolean) {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (target in listOf(0L, 50_000L)) {
            for (delay in listOf(0L, 10L, 50L)) {
                for (metadataAt in listOf(40_000L, 40_100L + delay, 41_010L)) {
                    val history = YouTubeMusicAdEnd()
                    val trace = "target=$target delay=$delay metadataAt=$metadataAt"
                    fun read(clock: PlaybackClock): YouTubeMusicAdEnd.Item? {
                        val current = if (clock.atMs >= metadataAt) episode else ad
                        return history.heard(current, clock, clock.atMs, clock.atMs)
                    }
                    read(PlaybackClock(0, 10_000))
                    val first = PlaybackClock(target, 40_000, if (accelerate) 1f else 2f)
                    read(first)
                    val position = first.positionAt(40_100)
                    read(PlaybackClock(position, 40_100, playing = false))
                    val resume = PlaybackClock(position, 40_100 + delay, 2f)
                    assertNull(trace, read(resume))
                    if (accelerate) {
                        val last = PlaybackClock(resume.positionAt(40_710), 40_710, 2f)
                        assertNull(trace, read(last))
                        assertEquals(trace, ad, read(last.copy(atMs = 41_010)))
                    } else {
                        val slower = PlaybackClock(resume.positionAt(40_200), 40_200)
                        assertNull(trace, read(slower))
                        assertNull(trace, read(PlaybackClock(slower.positionAt(40_400), 40_400)))
                        assertNull(trace, read(PlaybackClock(slower.positionAt(41_010), 41_010)))
                    }
                }
            }
        }
    }

    @Test
    fun aStaleAdPositionStillReportsAStallBeforeTheDurationArrives() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(current, PlaybackClock(50_000, 40_000, 2f), 40_000, 40_000)
            for (at in listOf(40_250L, 40_390L)) {
                history.heard(current, PlaybackClock(30_000, at, playing = false), at, at)
            }
            assertEquals(ad, history.heard(episode, PlaybackClock(50_500, 40_400), 40_400, 40_400))
        }
    }

    @Test
    fun aSlowdownAfterABriefStallCanArriveWithTheNextClockRead() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (target in listOf(0L, 50_000L)) {
            for (metadataFirst in listOf(true, false)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val current = if (metadataFirst) episode else ad
                history.heard(current, PlaybackClock(target, 40_000, 2f), 40_000, 40_000)
                history.heard(current, PlaybackClock(target + 200, 40_100, playing = false), 40_100, 40_100)
                // Resume at 2x after 10 ms and slow to 1x at 40,200. Only the later getter is delivered.
                val read = PlaybackClock(target + 580, 40_400)
                assertNull(history.heard(episode, read, 40_400, 40_400))
                assertNull(history.heard(episode, read.copy(positionMs = target + 780, atMs = 40_600), 40_600, 40_600))
                assertEquals(ad, history.heard(episode, PlaybackClock(target + 780, 40_900), 40_900, 40_900))
            }
        }
    }

    @Test
    fun aRepeatedStallDoesNotExtendTheClockToleranceOnASlowerResume() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (delay in listOf(0L, SAME_CLOCK_MS, SAME_CLOCK_MS + 1)) {
            for (lag in listOf(0L, 10L, 200L)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                history.heard(episode, PlaybackClock(50_000, 40_000, 2f), 40_000, 40_000)
                for (time in listOf(40_100L, 40_100 + delay)) {
                    history.heard(episode, PlaybackClock(50_200, time, playing = false), time, time)
                }
                val at = 40_100 + delay + lag
                val read = PlaybackClock(50_200 + lag, at)
                val expected = if (delay > SAME_CLOCK_MS) ad else null
                assertEquals("delay=$delay lag=$lag", expected, history.heard(episode, read, at, at))
            }
        }
    }

    @Test
    fun theStallPositionCanAlreadyBeRoundedDown() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (speed in listOf(0.25f, 0.5f, 1.25f, 1.5f)) {
            for (repeat in listOf(false, true)) {
                val history = YouTubeMusicAdEnd()
                history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                val start = PlaybackClock(50_000, 40_000, speed)
                history.heard(episode, start, 40_000, 40_000)
                // At 1.5x the first 99 ms give 148 ms, then 7 ms give 10 ms.
                val stall = PlaybackClock(start.positionAt(40_099), 40_099, playing = false)
                history.heard(episode, stall, 40_099, 40_099)
                if (repeat) history.heard(episode, stall.copy(atMs = 40_149), 40_149, 40_149)
                val resumed = PlaybackClock(stall.positionMs, 40_149, speed)
                val read = PlaybackClock(resumed.positionAt(40_156), 40_156, speed)
                assertNull("speed=$speed repeat=$repeat", history.heard(episode, read, 40_156, 40_156))
                assertEquals(ad, history.heard(episode, read.copy(atMs = 40_456), 40_456, 40_456))
            }
        }
    }

    @Test
    fun aRateChangeAfterBufferingCanDropTwoFractionsOfAMillisecond() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        fun resume(before: Float, after: Float, progress: Long): YouTubeMusicAdEnd.Item? {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            val start = PlaybackClock(50_000, 40_000, before)
            history.heard(episode, start, 40_000, 40_000)
            val stalled = start.positionAt(40_100)
            history.heard(episode, PlaybackClock(stalled, 40_100, playing = false), 40_100, 40_100)
            return history.heard(episode, PlaybackClock(stalled + progress, 40_154, after), 40_154, 40_154)
        }
        // After 50 ms of buffering, 3 ms at 1.25x and 1 ms at 1.5x give 3 + 1 ms.
        // Four uninterrupted milliseconds at 1.25x would give 5 ms.
        assertNull(resume(1.25f, 1.5f, 4))
        assertEquals(ad, resume(1.25f, 1.5f, 3))
        assertEquals(ad, resume(1.25f, 1.25f, 4))
        assertEquals(ad, resume(1f, 1.5f, 3))
        assertEquals(ad, resume(1.25f, 2f, 4))
        assertEquals(ad, resume(2f, 1f, 3))
    }

    @Test
    fun onlyProgressSinceBufferingCanSetTheFasterClock() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (extra in listOf(0L, 1L, 2L, 100L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            history.heard(episode, PlaybackClock(50_100, 40_100, playing = false), 40_100, 40_100)
            // At most 200 ms more at double speed, with one millisecond for rounding.
            val resumed = PlaybackClock(50_300 + extra, 40_200, 2f)
            assertNull(history.heard(episode, resumed, 40_200, 40_200))
            val result = history.heard(episode, resumed.copy(atMs = 40_300), 40_300, 40_300)
            assertEquals("extra=$extra", if (extra <= 1) ad else null, result)
        }
    }

    @Test
    fun aSlowdownBeforeBufferingCanArriveWithTheResume() = changedBeforeStall(2f, 1f, 190)

    @Test
    fun anAccelerationBeforeBufferingCanArriveWithTheResume() = changedBeforeStall(1f, 2f, 0)

    private fun changedBeforeStall(before: Float, after: Float, lag: Long) {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            for (target in listOf(0L, 50_000L)) {
                for (delay in listOf(0L, 10L, SAME_CLOCK_MS, SAME_CLOCK_MS + 1)) {
                    for (repeat in listOf(false, true)) {
                        val history = YouTubeMusicAdEnd()
                        history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                        history.heard(current, PlaybackClock(target, 40_000, before), 40_000, 40_000)
                        // The rate changed at 40,100. No callback until the stall.
                        val stall = PlaybackClock(target + 300, 40_200, playing = false)
                        history.heard(current, stall, 40_200, 40_200)
                        val start = stall.atMs + delay
                        if (repeat) history.heard(current, stall.copy(atMs = start), start, start)
                        val read = PlaybackClock(stall.positionMs, start, after)
                        val at = start + lag
                        val now = PlaybackClock(read.positionAt(at), at, after)
                        val result = history.heard(episode, now, at, at)
                        val trace = "target=$target delay=$delay repeat=$repeat lag=$lag"
                        if (delay > SAME_CLOCK_MS) {
                            assertEquals(trace, ad, result)
                        } else {
                            assertNull(trace, result)
                            assertEquals(trace, ad, history.heard(episode, now.copy(atMs = at + 100), at + 100, at + 100))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun aRepeatedStallCannotProvidePlaybackTimeForAFasterResume() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (extra in listOf(0L, 1L, 2L, 100L)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(episode, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            for (time in listOf(40_200L, 40_250L)) {
                history.heard(episode, PlaybackClock(50_300, time, playing = false), time, time)
            }
            val resumed = PlaybackClock(50_500 + extra, 40_350, 2f)
            assertNull(history.heard(episode, resumed, 40_350, 40_350))
            val result = history.heard(episode, resumed.copy(atMs = 40_450), 40_450, 40_450)
            assertEquals("extra=$extra", if (extra <= 1) ad else null, result)
        }
    }

    @Test
    fun aRateChangeCannotRoundAwayAStationaryRestart() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            for (repeat in listOf(false, true)) {
                for (delay in listOf(50L, 51L, 52L)) {
                    val history = YouTubeMusicAdEnd()
                    history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                    history.heard(current, PlaybackClock(50_000, 40_000, 1.25f), 40_000, 40_000)
                    val stall = PlaybackClock(50_125, 40_100, playing = false)
                    history.heard(current, stall, 40_100, 40_100)
                    val at = 40_100 + delay
                    if (repeat) history.heard(current, stall.copy(atMs = at), at, at)
                    val resumed = PlaybackClock(stall.positionMs, at, 1.5f)
                    assertEquals("delay=$delay repeat=$repeat", if (delay > 50) ad else null, history.heard(episode, resumed, at, at))
                }
            }
        }
    }

    @Test
    fun aRepeatedPositionWithinToleranceStillAllowsALaterRestart() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            val history = YouTubeMusicAdEnd()
            history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
            history.heard(current, PlaybackClock(50_000, 40_000), 40_000, 40_000)
            // The next read is too early to distinguish a restart from clock jitter.
            val early = PlaybackClock(50_000, 40_000 + SAME_CLOCK_MS)
            assertNull(history.heard(current, early, early.atMs, early.atMs))
            assertEquals(ad, history.heard(episode, PlaybackClock(50_000, 40_500), 40_500, 40_500))
        }
    }

    @Test
    fun aMeasuredStallCannotBeExplainedByASlowerRateAfterTheResume() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            for (target in listOf(0L, 50_000L)) {
                for (delay in listOf(SAME_CLOCK_MS, SAME_CLOCK_MS + 1, 100L)) {
                    val history = YouTubeMusicAdEnd()
                    history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                    history.heard(current, PlaybackClock(target, 40_000, 2f), 40_000, 40_000)
                    for (at in listOf(40_100L, 40_100 + delay)) {
                        history.heard(current, PlaybackClock(target + 200, at, playing = false), at, at)
                    }
                    // After resuming, 75 ms at double speed and 25 ms at normal speed.
                    val at = 40_200 + delay
                    val result = history.heard(episode, PlaybackClock(target + 375, at), at, at)
                    assertEquals("delay=$delay target=$target", if (delay > SAME_CLOCK_MS) ad else null, result)
                }
            }
        }
    }

    @Test
    fun aMeasuredStallOnlyConfirmsPositionsReachableSinceTheLastReport() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (metadataAt in listOf(40_000L, 40_300L, 40_310L)) {
            for (progress in listOf(-100L, 0L, 200L, 201L, 202L)) {
                val history = YouTubeMusicAdEnd()
                fun read(clock: PlaybackClock): YouTubeMusicAdEnd.Item? {
                    val current = if (clock.atMs < metadataAt) ad else episode
                    return history.heard(current, clock, clock.atMs, clock.atMs)
                }
                read(PlaybackClock(0, 10_000))
                read(PlaybackClock(50_000, 40_000))
                for (at in listOf(40_100L, 40_200L)) {
                    read(PlaybackClock(50_100, at, playing = false))
                }
                // At double speed the player can catch up with the original clock,
                // but it cannot rewind or gain more than 200 ms plus rounding.
                val now = PlaybackClock(50_100 + progress, 40_300, 2f)
                val expected = if (progress in 0L..201L) ad else null
                val trace = "metadata=$metadataAt progress=$progress"
                assertEquals(trace, if (metadataAt <= now.atMs) expected else null, read(now))
                // An ordinary getter on the same clock cannot turn a seek into a restart.
                val next = PlaybackClock(now.positionAt(40_310), 40_310, 2f)
                assertEquals(trace, if (metadataAt > now.atMs) expected else null, read(next))
            }
        }
    }

    @Test
    fun aRoundedReadBeforeBufferingCannotMoveALaterSpeedChange() {
        val ad = item(30_000, 101)
        val episode = item(240_000, 101)
        for (current in listOf(ad, episode)) {
            for (target in listOf(0L, 50_000L)) {
                for (sample in listOf(40_099L, 40_100L)) {
                    val history = YouTubeMusicAdEnd()
                    history.heard(ad, PlaybackClock(0, 10_000), 10_000, 10_000)
                    val playing = PlaybackClock(target, 40_000, 1.5f)
                    history.heard(current, playing, 40_000, 40_000)
                    history.heard(current, PlaybackClock(playing.positionAt(sample), sample, 1.5f), sample, sample)
                    val stall = PlaybackClock(playing.positionAt(40_200), 40_200, playing = false)
                    history.heard(current, stall, 40_200, 40_200)
                    // After a 10 ms stall, 300 ms at 1.5x and 50 ms at 2x.
                    val read = PlaybackClock(target + 850, 40_560, 2f)
                    assertNull("sample=$sample target=$target", history.heard(episode, read, read.atMs, read.atMs))
                    assertEquals(ad, history.heard(episode, read.copy(atMs = 40_860), 40_860, 40_860))
                }
            }
        }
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

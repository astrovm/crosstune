package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first two recordings have to share the opening lines with a pause to decode between them. */
class SingingScheduleTest {
    private val phrase = "The lantern by the gate"

    private fun waitForOpening(
        first: Long = 19_500,
        later: Long = 43_450,
        second: Long = first + 8_000,
        here: Long = 0,
        speed: Float = 1f,
        timing: Boolean = true,
    ): Long? {
        val lines = listOf(
            LyricLine(first, phrase), LyricLine(second, "Almost home"),
            LyricLine(later, "Down the hill"), LyricLine(first + 36_000, "Morning comes"),
        )
        return MainViewModel.untilSung(lines, here, speed, after = null, timing = timing)
    }

    @Test
    fun onlyTheFirstTimingPassFromTheStartCanUseTheIntro() {
        assertEquals(12_000L, waitForOpening())
        assertEquals(10_500L, waitForOpening(here = 1_500))
        assertEquals(16_499L, waitForOpening(here = 1_501))
        assertEquals(18_000L, waitForOpening(timing = false))
        assertEquals(36_000L, waitForOpening(speed = 0.5f))
        assertEquals(9_000L, waitForOpening(speed = 2f))
    }

    @Test
    fun anIntroTooShortToCoverTheDecodeKeepsTheUsualLead() {
        assertEquals(0L, waitForOpening(first = 7_500, later = 31_450))
        assertEquals(5_999L, waitForOpening(first = 7_499, later = 31_450))
        assertEquals(5_000L, waitForOpening(first = 7_500, later = 31_450, here = 1_000))
    }

    @Test
    fun keepBothLinesWhenTheFirstSecondsCanAlreadyHearThem() {
        assertEquals(18_000L, waitForOpening(second = 25_999))
        assertEquals(12_000L, waitForOpening(second = 26_000))
    }

    @Test
    fun onlyALineTimedNearTheEndOfTheDecodeNeedsTheEarlierStart() {
        assertEquals(18_000L, waitForOpening(later = 42_499))
        assertEquals(12_000L, waitForOpening(later = 42_500))
        assertEquals(12_000L, waitForOpening(later = 44_000))
        assertEquals(18_000L, waitForOpening(later = 44_001))
    }

    @Test
    fun theLastLineDoesNotCallForAnotherRecording() {
        val lines = listOf(LyricLine(19_500, phrase), LyricLine(43_450, "Almost home"))
        assertEquals(18_000L, MainViewModel.untilSung(lines.take(1), 0, 1f, null))
        assertEquals(18_000L, MainViewModel.untilSung(lines, 0, 1f, null))
        assertEquals(18_000L, MainViewModel.untilSung(lines + LyricLine(44_000, "Here"), 0, 1f, null))
        assertEquals(12_000L, MainViewModel.untilSung(lines + LyricLine(44_001, "Here"), 0, 1f, null))
    }

    @Test
    fun aRepeatedOpeningStillNeedsThreeLinesAndALaterSoloGetsItsUsualLead() {
        val repeated = listOf(
            LyricLine(19_500, phrase), LyricLine(27_500, "Two bells"), LyricLine(31_500, "Almost home"),
            LyricLine(43_450, phrase), LyricLine(50_000, "Morning comes"),
        )
        assertEquals(18_000L, MainViewModel.untilSung(repeated, 0, 1f, null))
        val later = listOf(LyricLine(19_500, "Hush"), LyricLine(43_450, phrase), LyricLine(67_000, "Almost home"), LyricLine(75_000, "Morning comes"))
        assertEquals(41_950L, MainViewModel.untilSung(later, 0, 1f, null))
        assertEquals(41_950L, MainViewModel.untilSung(later.drop(1), 0, 1f, after = 1_000))
    }

    @Test
    fun afterAnEarlierWhileASoloLineDefersToAThreeLineStretchStartingDuringItsDecodePause() {
        // Solo line at 10 s starts at 8.5 s; its 17 s usable window (20 s - SINGING_TAIL_MS) ends at 25.5 s and its 20 s + 6 s decode span ends at 34.5 s.
        fun schedule(chorusAt: Long, after: Long?): Long? {
            val lines = listOf(
                LyricLine(10_000, phrase),
                LyricLine(chorusAt, "One"),
                LyricLine(chorusAt + 3_000, "Two"),
                LyricLine(chorusAt + 6_000, "Three"),
            )
            return MainViewModel.untilSung(lines, here = 0, speed = 1f, after = after)
        }
        // Chorus at 27_001 starts its 3-line hearing at 25_501 (1 ms past solo + 17 s): wait for the 3-line stretch.
        assertEquals(25_501L, schedule(chorusAt = 27_001, after = 1_000))
        // Before any earlier while, the opening still uses the solo line right away.
        assertEquals(8_500L, schedule(chorusAt = 27_001, after = null))
        // Chorus hearing starting at exactly solo + 17 s (25_500) still overlaps the solo recording: keep solo.
        assertEquals(8_500L, schedule(chorusAt = 27_000, after = 1_000))
        // Chorus hearing starting 1 ms before the decode span ends (34_499) still collides: wait for the 3-line stretch.
        assertEquals(34_499L, schedule(chorusAt = 35_999, after = 1_000))
        // Chorus hearing starting at exactly solo + 26 s (34_500) clears the decode pause: keep solo.
        assertEquals(8_500L, schedule(chorusAt = 36_000, after = 1_000))
        // A 3-line stretch starting before the solo line always wins.
        val denseFirst = listOf(
            LyricLine(5_000, "One"), LyricLine(8_000, "Two"), LyricLine(11_000, "Three"),
            LyricLine(40_000, phrase),
        )
        assertEquals(3_500L, MainViewModel.untilSung(denseFirst, here = 0, speed = 1f, after = 1_000))
    }

    @Test
    fun preCaptureStartsDuringDecodeForSixSecondSpacingAndShiftedOpeningCues() {
        // Reconstructed Case 2 (6 s spacing): opening keeps 18 s start to preserve the 8 s voice check,
        // and the second capture starts immediately at 38 s while the first decodes so 39.9 s / 43.45 s is not missed.
        val case2 = listOf(
            LyricLine(19_500, phrase), LyricLine(25_500, "Almost home"),
            LyricLine(43_450, "Every river winds through the valley to the sea"), LyricLine(55_000, "Morning comes"),
        )
        assertEquals(18_000L, MainViewModel.untilSung(case2, 0, 1f, after = null))
        assertEquals(0L, MainViewModel.preCaptureDelayMs(case2, hereMs = 38_000, speed = 1f, aligned = false))
        assertEquals(3_950L, MainViewModel.preCaptureDelayMs(case2, hereMs = 38_000, speed = 1f, aligned = true))

        // Reconstructed Case 3 (+3.55 s shifted cues): line 2 is timed at 47.0 s (sung at 43.45 s) while window 1 decodes 38-44 s.
        val case3 = listOf(
            LyricLine(19_500, phrase), LyricLine(27_500, "Almost home"),
            LyricLine(47_000, "Every river winds through the valley to the sea"), LyricLine(59_050, "Morning comes"),
        )
        assertEquals(18_000L, MainViewModel.untilSung(case3, 0, 1f, after = null))
        assertEquals(1_500L, MainViewModel.preCaptureDelayMs(case3, hereMs = 38_000, speed = 1f, aligned = false))
        assertNull(MainViewModel.preCaptureDelayMs(case3, hereMs = 38_000, speed = 1f, aligned = true))
        // When scheduling starts 1 s past 38 s, delay shrinks by 1 s.
        assertEquals(500L, MainViewModel.preCaptureDelayMs(case3, hereMs = 39_000, speed = 1f, aligned = false))
    }

    @Test
    fun preCaptureDelayRespectsDecodeWindowBoundariesSpeedAndBreaks() {
        fun soloAt(timeMs: Long) = listOf(LyricLine(timeMs, phrase), LyricLine(timeMs + 8_000, "Morning comes"))
        // Unaligned: 6 s decode lead + 6 s decode window => wait < 12 s triggers pre-capture.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(51_499), hereMs = 38_000, speed = 1f, aligned = false))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(51_500), hereMs = 38_000, speed = 1f, aligned = false))
        // Aligned: wait < 6 s triggers pre-capture; wait >= 6 s waits until decode finishes.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(45_499), hereMs = 38_000, speed = 1f, aligned = true))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(45_500), hereMs = 38_000, speed = 1f, aligned = true))
        // No lines left returns null.
        assertNull(MainViewModel.preCaptureDelayMs(listOf(LyricLine(10_000, phrase)), hereMs = 38_000, speed = 1f))
        // Speed scales wall-clock delay before decode ends.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(51_498), hereMs = 38_000, speed = 2f, aligned = true))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(51_500), hereMs = 38_000, speed = 2f, aligned = true))
    }

    @Test
    fun preCaptureCoversOnlyLinesBeforeTheWindowTail() {
        fun soloAt(timeMs: Long) = listOf(LyricLine(timeMs, phrase), LyricLine(timeMs + 8_000, "Morning comes"))
        // Usable span is (20 s - 3 s tail) * speed: at 1x from 38 s, usableEndMs = 55_000.
        assertTrue(MainViewModel.preCaptureCovers(soloAt(38_000), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertTrue(MainViewModel.preCaptureCovers(soloAt(54_999), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(soloAt(55_000), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertTrue(MainViewModel.preCaptureCovers(soloAt(54_999), startPosMs = 38_000, speed = 1f, after = null))
        assertFalse(MainViewModel.preCaptureCovers(listOf(LyricLine(10_000, phrase)), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertTrue(MainViewModel.preCaptureCovers(soloAt(80_000), startPosMs = 38_000, speed = 1f, after = 38_000, straightOn = true))
        // Blank lines are ignored and a 3-line stretch must fit its 3rd line before usableEndMs.
        val stretch = listOf(
            LyricLine(39_000, ""),
            LyricLine(50_000, "One"),
            LyricLine(52_000, "Two"),
            LyricLine(54_999, "Three"),
        )
        assertTrue(MainViewModel.preCaptureCovers(stretch, startPosMs = 38_000, speed = 1f, after = 38_000))
        val stretchPastTail = listOf(
            LyricLine(50_000, "One"),
            LyricLine(52_000, "Two"),
            LyricLine(55_000, "Three"),
        )
        assertFalse(MainViewModel.preCaptureCovers(stretchPastTail, startPosMs = 38_000, speed = 1f, after = 38_000))
        // Speed scales usable song span: 0.5x covers 8.5 s (usableEndMs = 46_500); 2x covers 34 s (usableEndMs = 72_000).
        assertTrue(MainViewModel.preCaptureCovers(soloAt(46_499), startPosMs = 38_000, speed = 0.5f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(soloAt(46_500), startPosMs = 38_000, speed = 0.5f, after = 38_000))
        assertTrue(MainViewModel.preCaptureCovers(soloAt(71_999), startPosMs = 38_000, speed = 2f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(soloAt(72_000), startPosMs = 38_000, speed = 2f, after = 38_000))
        // When after > startPosMs, lines before after do not count as covered targets.
        assertFalse(MainViewModel.preCaptureCovers(soloAt(39_000), startPosMs = 38_000, speed = 1f, after = 40_000))
    }
}

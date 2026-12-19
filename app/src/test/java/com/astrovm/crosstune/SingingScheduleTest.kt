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
    fun preCaptureStartsDuringDecodeForSixSecondSpacingAndShiftedOpeningCues() {
        // Reconstructed Case 2 (6 s spacing): opening keeps 18 s start to preserve the 8 s voice check,
        // and the second capture starts immediately at 38 s while the first decodes so 39.9 s / 43.45 s is not missed.
        val case2 = listOf(
            LyricLine(19_500, phrase), LyricLine(25_500, "Almost home"),
            LyricLine(43_450, "Every river winds through the valley to the sea"), LyricLine(55_500, "Morning comes"),
        )
        assertEquals(18_000L, MainViewModel.untilSung(case2, 0, 1f, after = null))
        assertEquals(0L, MainViewModel.preCaptureDelayMs(case2, endMs = 38_000, speed = 1f, aligned = false))
        assertEquals(3_950L, MainViewModel.preCaptureDelayMs(case2, endMs = 38_000, speed = 1f, aligned = true))

        // Reconstructed Case 3 (+3.55 s shifted cues): line 2 is timed at 47.0 s (sung at 43.45 s) while window 1 decodes 38-44 s.
        val case3 = listOf(
            LyricLine(19_500, phrase), LyricLine(27_500, "Almost home"),
            LyricLine(47_000, "Every river winds through the valley to the sea"), LyricLine(59_050, "Morning comes"),
        )
        assertEquals(18_000L, MainViewModel.untilSung(case3, 0, 1f, after = null))
        assertEquals(1_500L, MainViewModel.preCaptureDelayMs(case3, endMs = 38_000, speed = 1f, aligned = false))
        assertNull(MainViewModel.preCaptureDelayMs(case3, endMs = 38_000, speed = 1f, aligned = true))
    }

    @Test
    fun preCaptureDelayRespectsDecodeWindowBoundariesSpeedAndBreaks() {
        fun soloAt(timeMs: Long) = listOf(LyricLine(timeMs, phrase), LyricLine(timeMs + 8_000, "Morning comes"))
        // Unaligned: 6 s decode lead + 6 s decode window => wait < 12 s triggers pre-capture.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(51_499), endMs = 38_000, speed = 1f, aligned = false))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(51_500), endMs = 38_000, speed = 1f, aligned = false))
        // Aligned: wait < 6 s triggers pre-capture; wait >= 6 s waits until decode finishes.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(45_499), endMs = 38_000, speed = 1f, aligned = true))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(45_500), endMs = 38_000, speed = 1f, aligned = true))
        // Straight-on starts right at endMs; no lines left returns null.
        assertEquals(0L, MainViewModel.preCaptureDelayMs(soloAt(80_000), endMs = 38_000, speed = 1f, straightOn = true, aligned = true))
        assertNull(MainViewModel.preCaptureDelayMs(listOf(LyricLine(10_000, phrase)), endMs = 38_000, speed = 1f))
        // Speed scales wall-clock delay before decode ends.
        assertEquals(5_999L, MainViewModel.preCaptureDelayMs(soloAt(51_498), endMs = 38_000, speed = 2f, aligned = true))
        assertNull(MainViewModel.preCaptureDelayMs(soloAt(51_500), endMs = 38_000, speed = 2f, aligned = true))
    }

    @Test
    fun preCaptureCoversOnlyLinesBeforeTheWindowTail() {
        fun soloAt(timeMs: Long) = listOf(LyricLine(timeMs, phrase), LyricLine(timeMs + 8_000, "Morning comes"))
        // Usable span is 20 s - 3 s tail = 17 s. From 38 s with 1.5 s lead, line at 56.499 s starts at 54.999 s (16.999 s in).
        assertTrue(MainViewModel.preCaptureCovers(soloAt(56_499), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(soloAt(56_500), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(listOf(LyricLine(10_000, phrase)), startPosMs = 38_000, speed = 1f, after = 38_000))
        assertTrue(MainViewModel.preCaptureCovers(soloAt(80_000), startPosMs = 38_000, speed = 1f, after = 38_000, straightOn = true))
        // Speed converts wall wait back to song offset inside the window.
        assertTrue(MainViewModel.preCaptureCovers(soloAt(56_498), startPosMs = 38_000, speed = 2f, after = 38_000))
        assertFalse(MainViewModel.preCaptureCovers(soloAt(56_500), startPosMs = 38_000, speed = 2f, after = 38_000))
    }
}

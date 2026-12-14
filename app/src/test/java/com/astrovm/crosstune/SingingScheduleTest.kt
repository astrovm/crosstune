package com.astrovm.crosstune

import org.junit.Assert.assertEquals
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
}

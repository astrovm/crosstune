package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BorrowedTimingsTest {

    private val words = listOf("one two three", "four five six", "seven eight nine", "ten eleven twelve")
    private val sounds = words.map(BorrowedTimings::sound)

    @Test
    fun linesTakeTheirTimesFromTheSameLinesElsewhere() {
        val other = listOf(LyricLine(10_000, "One two three"), LyricLine(20_000, "Four five six"), LyricLine(30_000, "Seven eight nine"), LyricLine(40_000, "Ten eleven twelve"))
        val timed = BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })
        assertEquals(listOf(10_000L, 20_000L, 30_000L, 40_000L), timed?.map { it.timeMs })
        assertEquals(words, timed?.map { it.text })
    }

    @Test
    fun twoLinesSungAsOneThereSplitItByWhereTheSecondStarts() {
        // Written otherwise there: "one two three four five six" is one line, with a slip.
        val other = listOf(LyricLine(10_000, "One-two three, four five sicks"), LyricLine(30_000, "Seven eight nine ten eleven twelve"))
        val timed = checkNotNull(BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })) { "Expected BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) }) to be non-null" }.map { it.timeMs }
        assertEquals(10_000L, timed[0])
        // "four" starts about halfway through "onetwothreefourfivesix".
        assertTrue(timed.toString(), timed[1] in 18_000L..22_000L)
        assertEquals(30_000L, timed[2])
        // Past the last line there, as far on as the letters before it took.
        assertTrue(timed.toString(), timed[3] in 40_000L..44_000L)
    }

    @Test
    fun aLineBeforeTheFirstThereIsAsFarBeforeIt() {
        val other = listOf(LyricLine(20_000, "Four five six"), LyricLine(30_000, "Seven eight nine"))
        val timed = checkNotNull(BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })) { "Expected BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) }) to be non-null" }.map { it.timeMs }
        assertTrue(timed.toString(), timed[0] in 8_000L..12_000L)
        // Never before the song starts.
        val early = listOf(LyricLine(1_000, "Four five six"), LyricLine(30_000, "Seven eight nine"))
        assertEquals(0L, checkNotNull(BorrowedTimings.retime(words, sounds, early, early.map { BorrowedTimings.sound(it.text) })) { "Expected BorrowedTimings.retime(words, sounds, early, early.map { BorrowedTimings.sound(it.text) }) to be non-null" }[0].timeMs)
        // Two lines before the first there: the second, 11 letters on, is as far before it as its letters say.
        val late = listOf(LyricLine(30_000, "Seven eight nine"), LyricLine(40_000, "Ten eleven twelve"))
        val fromLate = checkNotNull(BorrowedTimings.retime(words, sounds, late, late.map { BorrowedTimings.sound(it.text) })).map { it.timeMs }
        assertEquals(listOf(14_285L, 22_142L, 30_000L, 40_000L), fromLate)
    }

    @Test
    fun aLineThereCountsWithThreeFifthsOfItsLettersLinedUp() {
        // "fourfi" of "fourfizzzz" lines up: 6 of its 10 letters, just enough to lend its own time.
        val other = listOf(LyricLine(10_000, "One two three"), LyricLine(25_000, "Four fizzzz"), LyricLine(30_000, "Seven eight nine"), LyricLine(40_000, "Ten eleven twelve"))
        val timed = BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })
        assertEquals(listOf(10_000L, 25_000L, 30_000L, 40_000L), timed?.map { it.timeMs })
    }

    @Test
    fun theOtherCopyLendsTimesOnceThreeFifthsOfItsLinesLineUp() {
        fun retimed(vararg other: LyricLine) = BorrowedTimings.retime(words, sounds, other.toList(), other.map { BorrowedTimings.sound(it.text) })
        val junk = LyricLine(15_000, "Zzzz zzz")
        // Three of five lines are enough.
        val three = retimed(LyricLine(10_000, "One two three"), junk, LyricLine(20_000, "Four five six"), junk.copy(timeMs = 25_000), LyricLine(30_000, "Seven eight nine"))
        assertEquals(listOf(10_000L, 20_000L, 30_000L), three?.take(3)?.map { it.timeMs })
        // Two are not.
        assertNull(retimed(LyricLine(10_000, "One two three"), junk, junk.copy(timeMs = 20_000), junk.copy(timeMs = 30_000), LyricLine(40_000, "Ten eleven twelve")))
        // A blank line there is no line that fails to line up.
        val blank = LyricLine(15_000, "")
        assertEquals(listOf(10_000L, 20_000L), retimed(LyricLine(10_000, "One two three"), blank, blank, blank, LyricLine(20_000, "Four five six"))?.take(2)?.map { it.timeMs })
    }

    @Test
    fun anotherSongsWordsLendNoTimes() {
        val other = listOf(LyricLine(10_000, "Yesterday all my troubles"), LyricLine(20_000, "Seemed so far away"), LyricLine(30_000, "Now it looks as though"))
        assertNull(BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) }))
        // Nothing to line up, or a single line to time from.
        assertNull(BorrowedTimings.retime(words, sounds, emptyList(), emptyList()))
        assertNull(BorrowedTimings.retime(listOf("…"), listOf(""), listOf(LyricLine(1, "One")), listOf("one")))
        val one = listOf(LyricLine(10_000, "One two three four five six seven eight nine ten eleven twelve"))
        assertNull(BorrowedTimings.retime(words, sounds, one, one.map { BorrowedTimings.sound(it.text) }))
        // Lines there out of order in time count once.
        val backwards = listOf(LyricLine(30_000, "One two three"), LyricLine(20_000, "Four five six"), LyricLine(10_000, "Seven eight nine"))
        assertNull(BorrowedTimings.retime(words, sounds, backwards, backwards.map { BorrowedTimings.sound(it.text) }))
    }

    @Test
    fun twoLinesThereStartingTogetherCountOnceAndTheNextIsTimedBetween() {
        val other = listOf(LyricLine(10_000, "One two three"), LyricLine(20_000, "Four five six"), LyricLine(20_000, "Seven eight nine"), LyricLine(40_000, "Ten eleven twelve"))
        val timed = checkNotNull(BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })) { "Expected BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) }) to be non-null" }.map { it.timeMs }
        // The second at 20 s stands in for nothing, so the third is placed by the letters before it.
        assertTrue(timed.toString(), timed[2] in 21_000L..39_000L)
        assertEquals(40_000L, timed[3])
    }

    @Test
    fun wordsTooLongToLineUpAreLeftAsTheyAre() {
        val long = "la".repeat(2_500)
        val lines = listOf(long, long)
        val other = listOf(LyricLine(1_000, long), LyricLine(2_000, long))
        assertNull(BorrowedTimings.retime(lines, lines, other, other.map { it.text }))
    }

    @Test
    fun wordsJustShortEnoughAreLinedUp() {
        // 3,000 by 4,000 letters is as many as are lined up.
        assertEquals(4_000, BorrowedTimings.lineUp("a".repeat(3_000), "a".repeat(4_000))?.size)
        assertNull(BorrowedTimings.lineUp("a".repeat(3_000), "a".repeat(4_001)))
    }

    @Test
    fun ofWaysAsCloseTheLaterLetterThereLinesUp() {
        // A single letter on either side still lines up.
        assertEquals(listOf(0, -1), BorrowedTimings.lineUp("a", "ab")?.toList())
        assertEquals(listOf(0), BorrowedTimings.lineUp("ab", "a")?.toList())
        // Letters of [b] before any of [a] cost as much as any other left out.
        assertEquals(listOf(0, -1, -1), BorrowedTimings.lineUp("a", "abb")?.toList())
        // Where either letter could, the later one there takes its place.
        assertEquals(listOf(1), BorrowedTimings.lineUp("aa", "a")?.toList())
        assertEquals(listOf(-1, 0), BorrowedTimings.lineUp("a", "aa")?.toList())
        assertEquals(listOf(-1, 0), BorrowedTimings.lineUp("ab", "ba")?.toList())
    }

    @Test
    fun soundsAreTheLettersSaid() {
        assertEquals("kiniroburesuoshokku", BorrowedTimings.sound("Kin'iro búresu, ō-Shokku!"))
    }

    @Test
    fun borrowedTimesAgreeWithRoughOnesWhenMostAreClose() {
        val rough = listOf(LyricLine(10_000, "a"), LyricLine(20_000, "b"), LyricLine(30_000, "c"))
        assertTrue(BorrowedTimings.agrees(rough, rough.map { it.copy(timeMs = it.timeMs + 4_000) }))
        // One far off is a slip in the rough ones.
        assertTrue(BorrowedTimings.agrees(rough, listOf(LyricLine(14_000, "a"), LyricLine(80_000, "b"), LyricLine(31_000, "c"))))
        // All far off is another take of the song.
        assertFalse(BorrowedTimings.agrees(rough, rough.map { it.copy(timeMs = it.timeMs + 60_000) }))
        // Exactly as far apart as allowed still agrees.
        assertTrue(BorrowedTimings.agrees(rough, rough.map { it.copy(timeMs = it.timeMs + BorrowedTimings.AGREE_MS) }))
        assertFalse(BorrowedTimings.agrees(rough, rough.map { it.copy(timeMs = it.timeMs + BorrowedTimings.AGREE_MS + 1) }))
        assertFalse(BorrowedTimings.agrees(rough, rough.take(2)))
        assertFalse(BorrowedTimings.agrees(emptyList(), emptyList()))
    }

    @Test
    fun aLineThereWithNoLettersToSayLendsNoTime() {
        val other = listOf(LyricLine(5_000, "♪"), LyricLine(10_000, "One two three"), LyricLine(20_000, "Four five six"), LyricLine(30_000, "Seven eight nine"), LyricLine(40_000, "Ten eleven twelve"))
        val timed = BorrowedTimings.retime(words, sounds, other, other.map { BorrowedTimings.sound(it.text) })
        assertEquals(listOf(10_000L, 20_000L, 30_000L, 40_000L), timed?.map { it.timeMs })
    }

    @Test
    fun noLettersOnEitherSideLineUpWithNothing() {
        assertEquals(listOf(-1, -1), BorrowedTimings.lineUp("abc", "xy")?.toList())
        assertEquals(0, BorrowedTimings.lineUp("abc", "")?.size)
        assertEquals(listOf(-1, -1), BorrowedTimings.lineUp("", "ab")?.toList())
    }
}

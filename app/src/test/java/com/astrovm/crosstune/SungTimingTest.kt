package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** Words found with no timing put in time by what's heard sung, a while at a time. Made-up words throughout. */
class SungTimingTest {
    /** A change that loops for good fails a test here in seconds, not at the mutation run's far longer limit. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(10)

    private val lines = listOf(
        "Morning comes over the hill",
        "Coffee steaming by the window",
        "Paper boats along the gutter",
        "We sing the river home tonight",
        "Carry every lantern down",
        "Bicycles rattle past the bakery",
        "Pigeons argue on the station roof",
        "We sing the river home tonight",
        "Carry every lantern down"
    )

    /** [text] sung from [startMs], each word heard where the speech model has it: a little late, at an even pace. */
    private fun sungAt(startMs: Long, text: String, letterMs: Long = SungTiming.LETTER_MS): List<Pair<String, Long>> {
        var before = 0
        return text.split(' ').map { word ->
            (word to startMs + SungTiming.HEARD_LATE_MS + before * letterMs).also { before += SpokenWords.pieces(word).sumOf { SpokenWords.sungLetters(it) } }
        }
    }

    private fun heard(fromMs: Long, vararg sung: List<Pair<String, Long>>) = HeardStretch(fromMs, fromMs + 20_000, sung.toList().flatten())

    /** [text] sung from [startMs], heard as [heardAs], a word for each word. */
    private fun heardAs(startMs: Long, text: String, heardAs: String) = sungAt(startMs, text).zip(heardAs.split(' ')) { (_, ms), word -> word to ms }

    private fun matches(heard: String, written: String): List<SungTiming.Found> {
        val singing = heard.split(' ').mapIndexed { i, text ->
            val ms = 1_000L + i * 200L
            HeardPiece(text, ms, ms, 0, false, null, true)
        }
        val pieces = written.split(' ').mapIndexed { i, text -> SungTiming.Written(text, 0, i * 2, i * 2, i * 2) }
        return SungTiming.found(singing, pieces)
    }

    @Test
    fun fiveHalfMatchesReachExactlyTheMinimumSupport() {
        // Each substitution in a two-letter word leaves likeness 0.5 and scores 0.2.
        val exact = matches("ab cd ef gh ij", "aa cc ee gg ii").single()
        assertEquals(1.0, exact.score, 0.0)
        assertEquals(5, exact.words)
        assertTrue(matches("ab cd ef gh", "aa cc ee gg").isEmpty())
        assertTrue(matches("ab cd xy gh ij", "aa cc ee gg ii").isEmpty())

        // A mismatch can be on the best diagonal path without owning that word.
        val gap = matches("aa cc xx gg", "aa cc ee gg").first()
        assertEquals(3, gap.words)
        assertEquals(setOf(1_000L, 1_200L, 1_600L), gap.owned.map { it.ms }.toSet())
    }

    @Test
    fun equallyStrongEndingsKeepHeardOrderThenWrittenOrder() {
        // Both hearings match both halves. A gap prevents a longer match across the two hearings.
        val found = matches("aa cc xx xx xx xx xx xx xx xx xx xx aa cc", "aa cc aa cc")
        assertEquals(listOf(1_000L, 720L, 3_400L, 3_120L), found.map { it.ms })
    }

    @Test
    fun aLineHeardStartsWhereItsSung() {
        val placed = SungTiming.linesMs(lines, listOf(heard(20_000, sungAt(21_000, lines[1]), sungAt(25_000, lines[2]))), 120_000)
        assertEquals(mapOf(1 to 21_000L, 2 to 25_000L), placed)
    }

    @Test
    fun aChorusIsTimedWhereItsSungThisTime() {
        // The chorus is sung twice; heard after the verse between, it's the second time.
        val placed = SungTiming.linesMs(
            lines, listOf(heard(60_000, sungAt(61_000, lines[5]), sungAt(65_000, lines[6]), sungAt(70_000, lines[7]), sungAt(74_000, lines[8]))), 100_000
        )
        assertEquals(mapOf(5 to 61_000L, 6 to 65_000L, 7 to 70_000L, 8 to 74_000L), placed)
    }

    @Test
    fun soundsTheModelTellsOfArentWords() {
        val sounds = listOf("[Music]" to 20_500L, "(upbeat" to 20_700L, "music)" to 20_800L, "♪" to 20_900L)
        val placed = SungTiming.linesMs(lines, listOf(heard(20_000, sounds, sungAt(22_000, lines[1]))), 120_000)
        assertEquals(mapOf(1 to 22_000L), placed)
        // Right before a line, they take none of its words.
        val two = listOf("Amber lanterns glow", "Silver rivers bend")
        val soundsBefore = listOf(listOf("[Music]" to 10_400L), sungAt(10_000, two[0]), listOf("(Music)" to 20_200L), sungAt(20_000, two[1]))
        assertEquals(mapOf(0 to 10_000L, 1 to 20_000L), SungTiming.linesMs(two, listOf(heard(9_000, *soundsBefore.toTypedArray())), 60_000))
    }

    @Test
    fun aLineMisheardHereAndThereIsStillFound() {
        // "Morning" heard as "Mornin", "uh" heard that isn't sung, and "the" not heard at all.
        val at = SungTiming.HEARD_LATE_MS + 10_000
        val misheard = listOf("Mornin" to at, "comes" to at + 7 * SungTiming.LETTER_MS, "uh" to at + 10 * SungTiming.LETTER_MS, "over" to at + 12 * SungTiming.LETTER_MS, "hill" to at + 19 * SungTiming.LETTER_MS)
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(lines, listOf(heard(9_000, misheard)), 120_000))
        // Most words a letter or so off.
        val offByALetter = heardAs(30_000, lines[1], "Coffe steamin by da windo")
        assertEquals(mapOf(1 to 30_000L), SungTiming.linesMs(lines, listOf(heard(29_000, offByALetter)), 120_000))
        // Words as long but with no letter where the line's has it aren't the line's.
        val unlike = heardAs(30_000, lines[4], "bloom sugar pitched mist")
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(29_000, unlike)), 120_000))
    }

    @Test
    fun aLineFoundAsWellElsewhereIsPutWhenTwoWhilesFindItAtTheSameTime() {
        // The second line's words are heard at 21 s and again at 52 s: on their own, nothing says which is right.
        val here = sungAt(21_000, lines[1])
        val there = sungAt(52_000, lines[1])
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(50_000, there)), 120_000))
        // Heard twice from the same place, it's the same sound heard the same way: still nothing.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(20_000, here), heard(50_000, there)), 120_000))
        // A while heard from elsewhere in the song finds it at 21 s too: chance seldom matches twice at the same time.
        val again = heardAs(21_000, lines[1], "Coffe steaming by the window").map { (word, ms) -> word to ms + 300 }
        assertEquals(mapOf(1 to 21_000L), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(14_000, again), heard(50_000, there)), 120_000))
        // Found twice at 52 s too, it's as likely there.
        val thereAgain = there.map { (word, ms) -> word to ms + 200 }
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(14_000, again), heard(50_000, there), heard(44_000, thereAgain)), 120_000))
        // Found 500 ms apart, they still agree, as the speech model's word starts move about that much.
        val atTheEdge = here.map { (word, ms) -> word to ms + 500 }
        assertEquals(setOf(1), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(14_000, atTheEdge), heard(50_000, there)), 120_000).keys)
        // Found 600 ms apart, the two whiles don't agree.
        val apart = here.map { (word, ms) -> word to ms + 600 }
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(20_000, here), heard(14_000, apart), heard(50_000, there)), 120_000))
    }

    @Test
    fun aLineSungWhereOneWhileEndsAndTheNextStartsIsHeardOnce() {
        // One play: one while hears the line's first three words, the next the rest, and each finds it at 21 s.
        val text = listOf("Morning comes over the hill", "Coffee steaming by the window as the morning train goes by", "Paper boats along the gutter")
        val line = sungAt(21_000, text[1])
        val border = line[3].second - 100
        val first = HeardStretch(border - 20_000, border, line.filter { it.second < border })
        val next = HeardStretch(border, border + 20_000, line.filter { it.second >= border })
        // Its first three words are heard at 52 s as well.
        val there = HeardStretch(50_000, 70_000, sungAt(52_000, text[1]).take(3))
        // That's one singing heard once: as likely at 52 s.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(text, listOf(first, next, there), 120_000))
        // The next play's while, heard over some of the same time, finds it at 21 s again.
        val again = HeardStretch(border - 1_000, border + 19_000, line.filter { it.second >= border })
        assertEquals(mapOf(1 to 21_000L), SungTiming.linesMs(text, listOf(first, again, there), 120_000))
        // Most of it heard before the border, the first while's match is the one kept: still one singing heard once.
        val late = line[6].second - 100
        val most = HeardStretch(late - 20_000, late, line.filter { it.second < late })
        val rest = HeardStretch(late, late + 20_000, line.filter { it.second >= late })
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(text, listOf(most, rest, there), 120_000))
    }

    @Test
    fun aMatchTooFarFromWhereTheLineIsLikelySungDoesNotFindItAgain() {
        val words = listOf("Bicycles rattle along bakery", "Oh my we go on", "Lanterns glowing")
        val clearly = HeardStretch(19_000, 39_000, heardAs(20_000, words[1], "Oh my we go on"))
        val elsewhere = HeardStretch(79_000, 99_000, heardAs(80_000, words[1], "Oh my we go on"))
        // Heard clearly at 20 s and at 80 s, nothing says which is right.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(words, listOf(clearly, elsewhere), 100_000))
        // Half heard so far from where the line is likely sung, it's not found at 20 s at all.
        val halfHeard = HeardStretch(13_000, 33_000, heardAs(20_000, words[1], "ah me wo ga an"))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(words, listOf(halfHeard), 100_000))
        // So it doesn't say the line's heard there again either.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(words, listOf(clearly, halfHeard, elsewhere), 100_000))
        // Heard clearly there, it does.
        val again = HeardStretch(13_000, 33_000, heardAs(20_000, words[1], "Oh my we go on"))
        assertEquals(mapOf(1 to 20_000L), SungTiming.linesMs(words, listOf(clearly, again, elsewhere), 100_000))
    }

    @Test
    fun wordsHalfHeardAreJustEnoughNearWhereTheLineIsLikelySung() {
        // The letters before put the second line halfway through the song; within a quarter of the song of there is near.
        val words = listOf("Bicycles rattle along bakery", "Oh my we go on", "Lanterns glowing")
        fun timedAt(startMs: Long, heard: String) = SungTiming.linesMs(
            words,
            listOf(HeardStretch(startMs - 5_000, startMs + 15_000, sungAt(startMs - 4_000, words[0]) + heardAs(startMs, words[1], heard))),
            100_000,
        )
        // Each of five words heard half right is just enough beside a backed neighbor.
        assertEquals(mapOf(0 to 26_000L, 1 to 30_000L), timedAt(30_000, "ah me wo ga an"))
        // Four aren't.
        assertEquals(mapOf(0 to 26_000L), timedAt(30_000, "ah me wo ga"))
        // Nor are five further off.
        assertEquals(mapOf(0 to 16_000L), timedAt(20_000, "ah me wo ga an"))
    }

    @Test
    fun wordsInManyLinesOrOfOneLetterSayLess() {
        // Each line is first in its words, so it's likely sung near the start; halfway through the song is far off.
        fun timedAt(startMs: Long, words: List<String>, heard: String) =
            SungTiming.linesMs(words, listOf(HeardStretch(startMs - 1_000, startMs + 19_000, heardAs(startMs, words[0], heard))), 100_000)
        // Heard clearly, a line is sure enough even far off.
        assertEquals(mapOf(0 to 70_000L), timedAt(70_000, listOf("Amber lanterns glow", "Silver rivers bend"), "Amber lanterns glow"))
        // Four words half heard and one of two letters heard clearly are enough far off.
        assertEquals(mapOf(0 to 60_000L), timedAt(60_000, listOf("Go oh my it on", "Lanterns glowing"), "go ah me id an"))
        // With a word of one letter instead, they aren't, though near the start they are.
        val oneLetter = listOf("A oh my it on", "Lanterns glowing")
        assertEquals(emptyMap<Int, Long>(), timedAt(60_000, oneLetter, "a ah me id an"))
        assertEquals(mapOf(0 to 30_000L), timedAt(30_000, oneLetter, "a ah me id an"))
        // Nor with a word in four lines.
        val common = listOf("The oh my it on", "The lanterns", "The rivers", "The window")
        assertEquals(emptyMap<Int, Long>(), timedAt(60_000, common, "the ah me id an"))
        assertEquals(mapOf(0 to 30_000L), timedAt(30_000, common, "the ah me id an"))
    }

    @Test
    fun wordsHeardBeforeOnesUnlikeTheLineDontMoveIt() {
        // Half heard and then a word unlike the line's, the first words say where it starts apart from the last.
        val one = listOf("Oh my we go on silver carry every lantern")
        val first = heardAs(10_000, one[0], "ah me wo ga an plum")
        val last = sungAt(13_000, one[0]).drop(6)
        assertEquals(mapOf(0 to 13_000L), SungTiming.linesMs(one, listOf(heard(9_000, first, last)), 60_000))
    }

    @Test
    fun theEarliestWordSaysWhereALineStarts() {
        // Each word heard says where its line starts by the letters before it: here 10 s, 12 s, 12.2 s and 12.1 s.
        val one = listOf("Carry every lantern down")
        val late = SungTiming.HEARD_LATE_MS
        val heardSo = listOf(
            "Carry" to 10_000L + late, "every" to 12_000L + late + 5 * SungTiming.LETTER_MS,
            "lantern" to 12_200L + late + 10 * SungTiming.LETTER_MS, "down" to 12_100L + late + 17 * SungTiming.LETTER_MS
        )
        // The last three agree, but a line held or with a rest in it is sung slower than its letters say, so the first says it.
        val music = listOf("[Music]" to 9_000L)
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(one, listOf(heard(9_000, music, heardSo)), 60_000))
        // Without the first word, the second says it.
        assertEquals(mapOf(0 to 12_000L), SungTiming.linesMs(one, listOf(heard(9_000, music, heardSo.drop(1))), 60_000))
        // Any word can be the earliest: here "lantern" says 11.9 s, by its 10 letters before.
        val middleEarliest = listOf(heardSo[1], "lantern" to 11_900L + late + 10 * SungTiming.LETTER_MS, heardSo[3])
        assertEquals(mapOf(0 to 11_900L), SungTiming.linesMs(one, listOf(heard(9_000, music, middleEarliest)), 60_000))
        // Words closer together than their letters take are sung faster: here 12 letters in 640 ms, from "every" to
        // "down", so the 5 before "every" take 266 ms, not 350, and the line starts at 12.084 s.
        val fast = heardSo.drop(1).dropLast(1) + ("down" to 11_800L + late + 17 * SungTiming.LETTER_MS)
        assertEquals(mapOf(0 to 12_084L), SungTiming.linesMs(one, listOf(heard(9_000, music, fast)), 60_000))
    }

    @Test
    fun aLinesFirstWordHeardFirstInAWhileDoesntSayWhereItStarts() {
        // The speech model puts the first word of a while at the while's start, here 2 s before it's sung.
        val one = listOf("Carry every lantern down")
        val pinned = listOf("Carry" to 9_000L) + sungAt(11_000, one[0]).drop(1)
        assertEquals(mapOf(0 to 11_000L), SungTiming.linesMs(one, listOf(heard(9_000, pinned)), 60_000))
        // A word heard first that isn't the line's first still says where the line starts, as nothing is heard before it.
        val lastWords = sungAt(11_000, one[0]).drop(1)
        assertEquals(mapOf(0 to 11_000L), SungTiming.linesMs(one, listOf(heard(11_000, lastWords)), 60_000))
        // A line in unspaced writing heard as one word has nothing else to say where it starts.
        val japanese = listOf("君の名前を呼んだ")
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(japanese, listOf(heard(9_000, listOf(japanese[0] to 10_000L + SungTiming.HEARD_LATE_MS))), 60_000))
    }

    @Test
    fun aLineIsTimedByItsOwnWordsNotTheNextLines() {
        // A line that ends as the next starts: its first half misheard, its second half and the next line's start make it.
        val repeated = listOf("Morning comes over the hill", "No more to say, no more to say", "No more to say than that", "Paper boats along the gutter")
        val misheard = heardAs(20_000, repeated[1], "So me la say, no more to say")
        // Heard well before the while ends, then in a while that hears the next line too.
        val first = heard(1_500, sungAt(15_000, repeated[0]), sungAt(20_000, repeated[1]).filter { it.second < 21_500 })
        val second = heard(14_000, sungAt(15_000, repeated[0]), misheard, sungAt(24_000, repeated[2]), sungAt(28_000, repeated[3]))
        assertEquals(mapOf(0 to 15_000L, 1 to 20_000L, 2 to 24_000L, 3 to 28_000L), SungTiming.linesMs(repeated, listOf(first, second), 60_000))
    }

    @Test
    fun aWordHeardOnceCountsForOneLine() {
        // Sung twice with a rest between, the "home" before the rest heard once: the end of the first time or the start of the second, not both.
        val once = listOf("Home is where we go home")
        val again = 10_000 + 15 * SungTiming.LETTER_MS + 2_000
        val heardBoth = sungAt(10_000, once[0]) + sungAt(again, once[0]).drop(1)
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(once, listOf(heard(9_000, heardBoth)), 60_000))
        // With only "go" heard of the first time, the second has it, and starts where that "home" is sung.
        val onlyGo = heardBoth.drop(4)
        assertEquals(mapOf(0 to 10_000L + 15 * SungTiming.LETTER_MS), SungTiming.linesMs(once, listOf(heard(9_000, onlyGo)), 60_000))
    }

    @Test
    fun aLineSungTwiceHeardOnceWithNothingToSayWhichIsntTimed() {
        // The chorus heard alone could be either time it's sung.
        val chorus = SungTiming.linesMs(lines, listOf(heard(40_000, sungAt(41_000, lines[3]), sungAt(45_000, lines[4]))), 100_000)
        assertEquals(emptyMap<Int, Long>(), chorus)
        // With the verse before it heard, it's the second time.
        val withVerse = SungTiming.linesMs(lines, listOf(heard(40_000, sungAt(41_000, lines[6]), sungAt(45_000, lines[7]))), 100_000)
        assertEquals(mapOf(6 to 41_000L, 7 to 45_000L), withVerse)
    }

    @Test
    fun aChorusHeardWellAfterTheVerseCouldBeItsSecondTime() {
        // Lines 3 and 4 are sung again as 7 and 8. Heard 10 s after line 2, the chorus has time to be either,
        // so nothing says which; the verse line is sure.
        fun timedWithVerse(vararg verse: List<Pair<String, Long>>) =
            SungTiming.linesMs(lines, listOf(heard(20_000, *verse, sungAt(35_000, lines[3]), sungAt(39_000, lines[4]))), 100_000)
        assertEquals(mapOf(2 to 25_000L), timedWithVerse(sungAt(25_000, lines[2])))
        // With two verse lines before it, the same: the verse is no surer of the chorus for being longer.
        assertEquals(mapOf(1 to 21_000L, 2 to 25_000L), timedWithVerse(sungAt(21_000, lines[1]), sungAt(25_000, lines[2])))
    }

    @Test
    fun aLineHeardAtOneTimeWithTheNextAfterItCouldBeEither() {
        val two = listOf("Amber lanterns glow over town", "Silver rivers bend away")
        val clear = heard(39_000, sungAt(40_000, two[0]), sungAt(44_000, two[1]))
        // Heard clearly at 40 s, and three of its five words at 20 s: the next line, at 44 s, follows either as well.
        val threeWords = heard(19_000, sungAt(20_000, two[0]).take(3))
        assertEquals(mapOf(1 to 44_000L), SungTiming.linesMs(two, listOf(threeWords, clear), 100_000))
        // Two of them heard at 5 s too don't change it, as three at 20 s are enough.
        val twoWords = heard(4_000, sungAt(5_000, two[0]).take(2))
        assertEquals(mapOf(1 to 44_000L), SungTiming.linesMs(two, listOf(twoWords, threeWords, clear), 100_000))
        // Two alone aren't: half as sure as the line heard clearly is too little to doubt it.
        assertEquals(mapOf(0 to 40_000L, 1 to 44_000L), SungTiming.linesMs(two, listOf(twoWords, clear), 100_000))
    }

    @Test
    fun aLineHeardAtTwoTimesHalfAsSureElsewhereIsntTimed() {
        // Heard whole at 10 s and two of its words at 30 s: exactly half as sure there, so it could be either.
        fun timed(line: String) = SungTiming.linesMs(listOf(line), listOf(heard(9_000, sungAt(10_000, line)), heard(29_000, sungAt(30_000, line).take(2))), 100_000)
        assertEquals(emptyMap<Int, Long>(), timed("Amber lanterns glow over"))
        // Two of five words are less than half: it's where it's heard whole.
        assertEquals(mapOf(0 to 10_000L), timed("Amber lanterns glow over town"))
    }

    @Test
    fun aLineHeardAsSureInTwoPlaysUpTo6sApartIsTimedAtTheFirst() {
        val two = listOf("Amber lanterns glow over town", "Silver rivers bend away")
        fun timedAgainAt(againMs: Long) = SungTiming.linesMs(two, listOf(heard(20_000, sungAt(21_000, two[0])), heard(againMs - 1_000, sungAt(againMs, two[0]))), 100_000)
        // Two plays hear one singing a little apart: up to 6 s, it's one place.
        assertEquals(mapOf(0 to 21_000L), timedAgainAt(27_000))
        // Any further, it could be sung at either.
        assertEquals(emptyMap<Int, Long>(), timedAgainAt(27_001))
        // With the next line after both, the first is taken too.
        val withNext = listOf(heard(20_000, sungAt(21_000, two[0]), sungAt(30_000, two[1])), heard(23_000, sungAt(24_000, two[0])))
        assertEquals(mapOf(0 to 21_000L, 1 to 30_000L), SungTiming.linesMs(two, withNext, 100_000))
    }

    @Test
    fun aLineHeardAtThreeTimesIsWhereItsFarSurer() {
        // Two of five words heard at 40 s and at 60 s each say little against the line heard whole at 21 s.
        val halfHeard = { at: Long -> heard(at - 1_000, heardAs(at, lines[1], "Coffee steaming bah ugh wee")) }
        assertEquals(mapOf(1 to 21_000L), SungTiming.linesMs(lines, listOf(heard(20_000, sungAt(21_000, lines[1])), halfHeard(40_000), halfHeard(60_000)), 120_000))
    }

    @Test
    fun aShortLineNeedsALineBesideIt() {
        val short = listOf("Paper boats along the gutter", "Oh yeah", "Morning comes over the hill")
        // Two words alike can be chance.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(short, listOf(heard(10_000, sungAt(13_000, short[1]))), 60_000))
        // Right after a line found, they're that line's next.
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L), SungTiming.linesMs(short, listOf(heard(9_000, sungAt(10_000, short[0]), sungAt(13_000, short[1]))), 60_000))
        // Right before a line found, as long before as its 6 letters can be sung at the slowest, and 2 s more.
        assertEquals(mapOf(1 to 13_000L, 2 to 16_200L), SungTiming.linesMs(short, listOf(heard(12_000, sungAt(13_000, short[1]), sungAt(16_200, short[2]))), 60_000))
        // Longer after the line before than that, it's alone again.
        val late = listOf("Paper boats along the gutter", "Morning comes over the hill", "Oh yeah")
        assertEquals(mapOf(1 to 10_000L), SungTiming.linesMs(late, listOf(heard(9_000, sungAt(10_000, late[1]), sungAt(20_000, late[2]))), 60_000))
        // Three words alike are enough alone.
        val three = sungAt(13_000, short[2]).filter { it.first in setOf("comes", "over", "hill") }
        assertEquals(mapOf(2 to 13_000L), SungTiming.linesMs(short, listOf(heard(12_000, three)), 60_000))
    }

    @Test
    fun aLineNotMadeOutBetweenTwoHeardIsPutBetweenThem() {
        val four = listOf("Hey", "Paper boats along the gutter", "Shimmer shimmer", "Morning comes over the hill")
        // Where its letters put it between, 8 s apart at most.
        val between = 10_000L + 8_000L * 24 / (24 + 14)
        val la = listOf("la" to between + SungTiming.HEARD_LATE_MS + 300, "la" to between + SungTiming.HEARD_LATE_MS + 600)
        assertEquals(mapOf(1 to 10_000L, 2 to between, 3 to 18_000L), SungTiming.linesMs(four, listOf(heard(10_000, sungAt(10_000, four[1]), la, sungAt(18_000, four[3]))), 60_000))
        assertEquals(mapOf(1 to 10_000L, 3 to 18_001L), SungTiming.linesMs(four, listOf(heard(10_000, sungAt(10_000, four[1]), la, sungAt(18_001, four[3]))), 60_000))
        // Only lines between are put: a voice just before the first doesn't put the line before it there.
        val oh = listOf("oh" to 9_700L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(1 to 10_000L, 2 to between, 3 to 18_000L), SungTiming.linesMs(four, listOf(heard(9_000, oh, sungAt(10_000, four[1]), la, sungAt(18_000, four[3]))), 60_000))
        // The two found in two plays, it's put between them as long as one heard all from one to the other.
        val firstPlay = heard(17_500, sungAt(18_000, four[3]))
        val secondPlay = HeardStretch(10_000, 18_000, sungAt(10_000, four[1]) + la)
        assertEquals(mapOf(1 to 10_000L, 2 to between, 3 to 18_000L), SungTiming.linesMs(four, listOf(firstPlay, secondPlay), 60_000))
    }

    @Test
    fun aLineBetweenTwoHeardIsPutOnlyWithAVoiceHeardWhereItdBeSung() {
        val three = listOf("Amber lanterns glow", "Yo", "Silver rivers bend")
        // Its letters put it from 15.4 s to the next line at 16 s.
        val between = 10_000L + 6_000L * 17 / 19
        fun timedWithVoiceAt(vararg voiceMs: Long) = SungTiming.linesMs(
            three, listOf(heard(9_000, sungAt(10_000, three[0]), voiceMs.map { "mm" to it + SungTiming.HEARD_LATE_MS }, sungAt(16_000, three[2]))), 60_000
        )
        // Nothing heard between: no voice says it's sung there.
        assertEquals(mapOf(0 to 10_000L, 2 to 16_000L), timedWithVoiceAt())
        // A voice from where it starts on.
        assertEquals(mapOf(0 to 10_000L, 1 to between, 2 to 16_000L), timedWithVoiceAt(between))
        // Not before it starts, nor once the next line starts.
        assertEquals(mapOf(0 to 10_000L, 2 to 16_000L), timedWithVoiceAt(between - 1))
        // A word of unspaced writing heard just before is sung a letter after another: its third letter is the voice.
        val longWord = listOf("ああああ" to between - 2 * SpokenWords.sungLetters("あ") * SungTiming.LETTER_MS + SungTiming.HEARD_LATE_MS)
        assertEquals(
            mapOf(0 to 10_000L, 1 to between, 2 to 16_000L),
            SungTiming.linesMs(three, listOf(heard(9_000, sungAt(10_000, three[0]), longWord, sungAt(16_000, three[2]))), 60_000)
        )
        // Of two lines between, each needs its own voice.
        val four = listOf("Amber lanterns glow", "Yo", "Hey", "Silver rivers bend")
        val first = 10_000L + 6_000L * 17 / 22
        val second = 10_000L + 6_000L * 19 / 22
        val voiced = listOf("mm" to second + SungTiming.HEARD_LATE_MS)
        assertEquals(
            mapOf(0 to 10_000L, 2 to second, 3 to 16_000L),
            SungTiming.linesMs(four, listOf(heard(9_000, sungAt(10_000, four[0]), voiced, sungAt(16_000, four[3]))), 60_000)
        )
        val beforeSecond = listOf("mm" to second - 1 + SungTiming.HEARD_LATE_MS)
        assertEquals(
            mapOf(0 to 10_000L, 1 to first, 3 to 16_000L),
            SungTiming.linesMs(four, listOf(heard(9_000, sungAt(10_000, four[0]), beforeSecond, sungAt(16_000, four[3]))), 60_000)
        )
    }

    @Test
    fun onlyLinesWithWordsArePutBetweenTwoHeard() {
        // Next to each other, or with only a break or a sound between, there's no line to put, whatever's heard between.
        val mm = listOf("mm" to 13_000L + SungTiming.HEARD_LATE_MS)
        for (between in listOf(emptyList(), listOf(""), listOf("♪", ""))) {
            val lines = listOf("Amber lanterns glow") + between + "Silver rivers bend"
            assertEquals(mapOf(0 to 10_000L, lines.lastIndex to 16_000L), SungTiming.linesMs(lines, listOf(heard(9_000, sungAt(10_000, lines[0]), mm, sungAt(16_000, lines.last()))), 60_000))
        }
    }

    @Test
    fun aLineSungBeforeTheWhileHeardIsntTimedByItsLastWords() {
        fun timedSungAt(startMs: Long, vararg before: HeardStretch) =
            SungTiming.linesMs(lines, listOf(*before, heard(30_000, sungAt(startMs, lines[1]).filter { it.second >= 30_000 })), 120_000)
        // Only "by the window" falls in what was heard; the line started well before.
        assertEquals(emptyMap<Int, Long>(), timedSungAt(28_500))
        // A second before, as its first words may be, it's taken.
        assertEquals(mapOf(1 to 29_000L), timedSungAt(29_000))
        // As it is with the while before heard up to where it starts.
        assertEquals(mapOf(1 to 28_500L), timedSungAt(28_500, HeardStretch(8_500, 28_500, emptyList())))
    }

    @Test
    fun aLineHeardInTwoPlaysIsTimedOnce() {
        val placed = SungTiming.linesMs(lines, listOf(heard(20_000, sungAt(21_000, lines[1])), heard(12_000, sungAt(21_000, lines[1]))), 120_000)
        assertEquals(mapOf(1 to 21_000L), placed)
        // Heard at two times, it's where it's heard far surer.
        val halfHeardLater = heardAs(40_000, lines[1], "Coffee steaming bah ugh wee")
        assertEquals(mapOf(1 to 21_000L), SungTiming.linesMs(lines, listOf(heard(20_000, sungAt(21_000, lines[1])), heard(39_000, halfHeardLater)), 120_000))
        // As sure at both, nothing says which is right.
        val misheardLater = heardAs(40_000, lines[1], "Coffee steaming my the window")
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(lines, listOf(heard(20_000, sungAt(21_000, lines[1])), heard(39_000, misheardLater)), 120_000))
    }

    @Test
    fun twoLinesAreNeverCloserThanAnyoneSings() {
        // The first line's 23 letters take at least 1.38 s.
        fun timedSecondAt(startMs: Long) = SungTiming.linesMs(lines, listOf(heard(9_000, sungAt(10_000, lines[0]), sungAt(startMs, lines[1]))), 120_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 11_380L), timedSecondAt(11_380))
        // Any closer, only one of them is right, and nothing says which.
        assertEquals(emptyMap<Int, Long>(), timedSecondAt(11_379))
    }

    @Test
    fun ofTwoLinesHeardOutOfOrderNeitherIsTimed() {
        // Either could come before the third, and each is as sure.
        val three = listOf("Amber lanterns glow", "Silver rivers bend", "Morning comes over the hill")
        val heardSo = heard(9_000, sungAt(10_000, three[1]), sungAt(12_000, three[0]), sungAt(20_000, three[2]))
        assertEquals(mapOf(2 to 20_000L), SungTiming.linesMs(three, listOf(heardSo), 100_000))
        // Heard with no line after them, the same.
        val alone = heard(9_000, sungAt(10_000, three[1]), sungAt(12_000, three[0]))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(three, listOf(alone), 100_000))
        // And with no line before them.
        val first = listOf("Morning comes over the hill", "Amber lanterns glow", "Silver rivers bend")
        val after = heard(9_000, sungAt(10_000, first[0]), sungAt(20_000, first[2]), sungAt(22_000, first[1]))
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(first, listOf(after), 100_000))
    }

    @Test
    fun wordsInJapaneseAreMatchedALetterAtATime() {
        val japanese = listOf("君の名前を呼んだ", "夜明けの空に")
        val letterMs = SpokenWords.sungLetters("君") * SungTiming.LETTER_MS
        val heardSo = listOf("君の" to 10_550L, "名前を" to 10_550L + 2 * letterMs, "呼んだ" to 10_550L + 5 * letterMs)
        val placed = SungTiming.linesMs(japanese, listOf(heard(9_000, heardSo)), 60_000)
        // Each letter of a word heard is sung a little after the one before, so each says the line starts where it's sung.
        assertEquals(mapOf(0 to 10_000L), placed)
    }

    @Test
    fun unspacedLinesSungFastOneAfterTheOtherAreBothPlaced() {
        val japanese = listOf("君の名前を呼んだ", "夜明けの空に")
        val korean = listOf("너를 만나러 가는 길", "바람이 불어와")
        for ((lyrics, letterMs) in listOf(japanese to 120L, japanese to 150L, japanese to 180L, korean to 150L, korean to 200L)) {
            for (gapMs in listOf(0L, 300L)) {
                // Each line heard clearly, as one phrase, the next sung right after the first.
                val second = 10_000L + SpokenWords.pieces(lyrics[0]).size * letterMs + gapMs
                val heardSo = listOf(lyrics[0] to 10_000L + SungTiming.HEARD_LATE_MS, lyrics[1] to second + SungTiming.HEARD_LATE_MS)
                val placed = SungTiming.linesMs(lyrics, listOf(heard(9_000, heardSo)), 60_000)
                assertEquals("$lyrics at $letterMs ms a letter, $gapMs ms apart", setOf(0, 1), placed.keys)
                assertTrue(placed.getValue(0) in 9_700L..10_300L)
                assertTrue(placed.getValue(1) in second - 300..second + 300)
            }
        }
    }

    @Test
    fun unspacedLinesHeardAWordAtATimeStartWhereTheyreSungAtAnyPace() {
        // Made-up words of four syllables, three to a line, heard a word at a time, as the speech model hears Korean and Japanese.
        val korean = listOf(listOf("바람소리", "하늘나라", "구름사이"), listOf("별빛가득", "노래하며", "꿈을꾸네"))
        val japanese = listOf(listOf("さくらの", "はなびら", "まいおち"), listOf("ゆめのな", "かであう", "ひかりよ"))
        for ((words, space) in listOf(korean to " ", japanese to "")) {
            for (syllableMs in listOf(120L, 150L, 200L, 280L, 400L)) {
                val lines = words.map { it.joinToString(space) }
                val starts = mutableListOf<Long>()
                // Music first, so the first word is heard where it's sung, not at the while's start.
                val heardSo = mutableListOf("[Music]" to 9_000L)
                var ms = 10_000L
                for (line in words) {
                    starts += ms
                    for (word in line) {
                        heardSo += word to ms + SungTiming.HEARD_LATE_MS
                        ms += word.length * syllableMs
                    }
                    ms += 300
                }
                val placed = SungTiming.linesMs(lines, listOf(heard(9_000, heardSo)), 60_000)
                // However fast the syllables before the last word go by, each line starts where its first is sung.
                starts.forEachIndexed { line, start ->
                    assertEquals("line $line at $syllableMs ms a syllable", start.toDouble(), (placed[line] ?: 0L).toDouble(), 300.0)
                }
            }
        }
    }

    @Test
    fun aJapaneseLineIsntLitByTwoLettersThatStartTheNext() {
        // The second line, sung at 12 s, goes unheard; its last two letters start the third, heard at 20 s.
        val japanese = listOf("君の名前を呼んだ", "あの日の約束", "約束の空へ帰ろう")
        val first = japanese[0] to 10_000L + SungTiming.HEARD_LATE_MS
        val heardSo = listOf(first, japanese[2] to 20_000L + SungTiming.HEARD_LATE_MS)
        // Found by those two just before the third, closer than its syllables can be sung, they're the third's own.
        assertEquals(mapOf(0 to 10_000L, 2 to 20_000L), SungTiming.linesMs(japanese, listOf(heard(9_000, heardSo)), 60_000))
        // Two letters heard right after a line, as long after as its 8 syllables take sung quick, are the next line's.
        val short = listOf("君の名前を呼んだ", "夜明け")
        fun timedSecondAt(startMs: Long) = SungTiming.linesMs(short, listOf(heard(9_000, listOf(first, "夜明" to startMs + SungTiming.HEARD_LATE_MS))), 60_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 11_920L), timedSecondAt(11_920))
        // Any closer, they could be the first line's.
        assertEquals(mapOf(0 to 10_000L), timedSecondAt(11_919))
    }

    @Test
    fun theLastLineHeardInJapaneseIsLitTillItsSung() {
        val japanese = listOf("君の名前を呼んだ", "夜明けの空に")
        val timed = SungTiming.timed(japanese, listOf(heard(9_000, listOf(japanese[0] to 10_000L + SungTiming.HEARD_LATE_MS))), 60_000)
        // Eight letters, each a syllable: sung through in about a second, then a little longer.
        assertEquals(10_000L + 8 * 120 + 1_000, timed[0].endMs)
    }

    @Test
    fun onlyAPhraseHeardAsOneWordIsSpreadTillTheNextWord() {
        val syllableMs = SpokenWords.sungLetters("さ") * SungTiming.LETTER_MS
        // A word of four syllables heard alone takes its own time, however long till the next word: a rest, or a word missed.
        assertEquals(listOf(0L, 1, 2, 3).map { it * syllableMs }, SpokenWords.heardFrom("さくらの", 0, opening = false, untilMs = 10_000, followed = true).map { it.ms })
        // Five are a phrase: its syllables take the time till the next word heard, at most as slow as a syllable is sung.
        val slowest = SpokenWords.sungLetters("さ") * SungTiming.SPREAD_LETTER_MS.last
        assertEquals(listOf(0L, 1, 2, 3, 4).map { it * slowest }, SpokenWords.heardFrom("さくらのは", 0, opening = false, untilMs = 10_000, followed = true).map { it.ms })
        assertEquals(listOf(0L, 1, 2, 3, 4).map { it * 400 }, SpokenWords.heardFrom("さくらのは", 0, opening = false, untilMs = 2_000, followed = true).map { it.ms })
        // Latin letters are never spread, whatever is heard after them.
        assertEquals(listOf(0L, 7 * SungTiming.LETTER_MS), SpokenWords.heardFrom("lantern river", 0, opening = false, untilMs = 10_000, followed = true).map { it.ms })
        // Nor is Korean: it's written with spaces, so five syllables heard as one are a long word, not a line.
        assertEquals(listOf(0L, 1, 2, 3, 4).map { it * syllableMs }, SpokenWords.heardFrom("바다위하늘", 0, opening = false, untilMs = 10_000, followed = true).map { it.ms })
        assertNull(SpokenWords.phraseLetterMs(SpokenWords.pieces("바다위하늘"), 0, 10_000))
    }

    @Test
    fun aPauseAtTheEndOfTheHearingDoesNotStretchTheLastPhraseIntoIt() {
        val lines = listOf("あいうえおかきくけこ", "さしすせそ", "たちつてと")
        fun lastStart(syllableMs: Long, leftMs: Long, followed: Boolean = false): Long {
            val first = 1_000 + SungTiming.HEARD_LATE_MS
            val next = first + syllableMs * lines.first().length
            val words = listOf(lines[0] to first, lines[1] + lines[2] to next) +
                if (followed) listOf("[Music]" to next + leftMs) else emptyList()
            val stretch = HeardStretch(0, next + leftMs, words)
            return SungTiming.linesMs(lines, listOf(stretch), 60_000).getValue(2)
        }
        // Enough time to sing the phrase more than twice at the pace just heard. A sound after it tells where it ends.
        assertEquals(5_500L, lastStart(300, 6_001))
        assertEquals(6_500L, lastStart(300, 6_000))
        assertEquals(6_500L, lastStart(300, 6_001, followed = true))
        // A slow phrase can still fill the time left, right through 500 ms per syllable.
        assertEquals(5_900L, lastStart(240, 5_000))
        assertEquals(4_600L, lastStart(240, 5_001))
    }

    @Test
    fun aLetterOfUnspacedWritingIsSungAsLongAsASyllable() {
        assertEquals(5, SpokenWords.sungLetters("every"))
        // The speech model hears a Japanese letter about 300 ms after the one before, not a Latin letter's 70 ms.
        assertTrue(SpokenWords.sungLetters("夜") * SungTiming.LETTER_MS in 250L..450L)
    }

    @Test
    fun linesTimedByEarAreNeverLitTillTheyreHeard() {
        val withBreak = listOf(lines[0], lines[1], "", lines[2], lines[3])
        val timed = SungTiming.timed(withBreak, listOf(heard(9_000, sungAt(10_000, lines[0]), sungAt(14_000, lines[1]))), 120_000)
        assertEquals(withBreak, timed.map { it.text })
        assertEquals(10_000L, timed[0].timeMs)
        // The next line heard, it's lit till then.
        assertNull(timed[0].endMs)
        // The next not heard, it's lit till it's sung through.
        assertEquals(14_000L + SpokenWords.pieces(lines[1]).sumOf { it.length } * 120 + 1_000, timed[1].endMs)
        assertTrue(timed.drop(2).none { it.heard })
        assertEquals(LyricLine.NOT_HEARD, timed[3].timeMs)
    }

    @Test
    fun aFirstWordWellInsideAWhileStillSaysWhereASlowLineStarts() {
        val text = listOf("Morning lantern river")
        val late = SungTiming.HEARD_LATE_MS
        val words = listOf("Morning" to 5_000L + late, "lantern" to 8_000L + late, "river" to 11_000L + late)
        assertEquals(mapOf(0 to 5_000L), SungTiming.linesMs(text, listOf(heard(0, words)), 30_000))
    }

    @Test
    fun adjacentLinesKeepTheirOwnRepeatedWordsThoughOneWordWasMissed() {
        val text = listOf("Carry every lantern toward our home", "Our home rests beside the river", "Silver birds cross the meadow")
        val words = sungAt(10_000, text[0]).dropLast(2) + sungAt(13_000, text[1]) + sungAt(16_000, text[2])
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L, 2 to 16_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun anExactDistinctWordCanPlaceALineBetweenAnchorsTooFarApartToInterpolate() {
        val text = listOf("Amber lanterns glow", "A wandering river rolls", "Silver rivers bend")
        val words = sungAt(10_000, text[0]) + listOf("wandering" to 16_000L + SungTiming.HEARD_LATE_MS) + sungAt(20_000, text[2])
        assertEquals(mapOf(0 to 10_000L, 1 to 15_930L, 2 to 20_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun oneWordAndALatinLetterDoNotPlacePartOfALongerLine() {
        val text = listOf("Bright lanterns rise over rooftops", "Maybe a river carries the lantern down")
        val words = sungAt(10_000, text[0]) + listOf("a" to 16_000L + SungTiming.HEARD_LATE_MS, "river" to 16_070L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aPhraseHeardAsOneWordAtSeparatePlacesDoesNotChooseTheFirst() {
        val text = listOf("君の名前を呼んだ")
        fun withSecondAt(ms: Long) = SungTiming.linesMs(text, listOf(
            heard(0, listOf(text[0] to 10_000L + SungTiming.HEARD_LATE_MS)),
            heard(5_000, listOf(text[0] to ms + SungTiming.HEARD_LATE_MS))
        ), 40_000)
        assertEquals(mapOf(0 to 10_000L), withSecondAt(12_000))
        assertEquals(emptyMap<Int, Long>(), withSecondAt(13_000))
    }

    @Test
    fun aCompleteShortPhraseCanContainALatinLetter() {
        val text = listOf("Bright lamps guide us", "I know", "Silver birds cross the meadow")
        val words = sungAt(10_000, text[0]) + sungAt(13_000, text[1]) + sungAt(16_000, text[2])
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L, 2 to 16_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aOneWordLineUsesItsOwnVoiceWhenInterpolationStartsTooSoon() {
        val text = listOf("Amber lanterns glow", "Lantern", "Silver rivers bend")
        val words = sungAt(10_000, text[0]) + listOf("Lantern" to 15_000L + SungTiming.HEARD_LATE_MS) + sungAt(16_000, text[2])
        assertEquals(mapOf(0 to 10_000L, 1 to 15_000L, 2 to 16_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aLineFilledBetweenTwoCannotPrecedeThePreviousLinesLastWord() {
        val text = listOf("Carry every lantern down", "Quiet river", "Silver rivers bend")
        val words = sungAt(10_000, text[0]).dropLast(1) + listOf(
            "down" to 17_000L + SungTiming.HEARD_LATE_MS, "mm" to 17_500L + SungTiming.HEARD_LATE_MS
        ) + sungAt(18_000, text[2])
        assertEquals(mapOf(0 to 10_000L, 1 to 17_000L, 2 to 18_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aLaterWordCanConfirmAFirstWordInsideTheOpeningMargin() {
        val text = listOf("Carry every lantern down")
        assertEquals(mapOf(0 to 9_500L), SungTiming.linesMs(text, listOf(heard(9_000, sungAt(9_500, text[0]))), 40_000))
    }

    @Test
    fun twoUnspacedLinesCanOwnSeparatePartsOfOneHeardWord() {
        val text = listOf("君の名前を呼んだ", "夜明け空光星夢")
        val word = text.joinToString("") to 10_000L + SungTiming.HEARD_LATE_MS
        // Fifteen syllables, the music heard right after them: each takes 280 ms, and the second line starts at the ninth.
        val music = "[Music]" to 10_000L + 15 * SpokenWords.sungLetters("夢") * SungTiming.LETTER_MS + SungTiming.HEARD_LATE_MS
        assertEquals(mapOf(0 to 10_000L, 1 to 12_240L), SungTiming.linesMs(text, listOf(heard(9_000, listOf(word, music))), 40_000))
        // With nothing heard after them, they take the rest of the while, as slow as a syllable is sung.
        val slowest = 10_000L + 8 * SpokenWords.sungLetters("夢") * SungTiming.SPREAD_LETTER_MS.last
        assertEquals(mapOf(0 to 10_000L, 1 to slowest), SungTiming.linesMs(text, listOf(heard(9_000, listOf(word))), 40_000))
    }

    @Test
    fun linesHeardAsOnePhraseStartWhereTheyreSungAtAnyPace() {
        // Made-up lines the speech model hears as one word, as it hears Japanese, then the music after them.
        val text = listOf("さくらのはなびらまいおちて", "ゆめのなかであうひかりよ")
        val syllables = text.map { it.length }
        for (syllableMs in listOf(160L, 280L, 400L, 480L)) {
            val second = 10_000L + syllables[0] * syllableMs
            val heardSo = listOf("[Music]" to 9_000L, text.joinToString("") to 10_000L + SungTiming.HEARD_LATE_MS,
                "[Music]" to second + syllables[1] * syllableMs + SungTiming.HEARD_LATE_MS)
            val placed = SungTiming.linesMs(text, listOf(heard(9_000, heardSo)), 60_000)
            assertEquals("$syllableMs ms a syllable", setOf(0, 1), placed.keys)
            assertEquals("$syllableMs ms a syllable", 10_000.0, placed.getValue(0).toDouble(), 300.0)
            // Its letters are spread over the phrase, so the second line starts where its first syllable is sung.
            assertEquals("$syllableMs ms a syllable", second.toDouble(), placed.getValue(1).toDouble(), 300.0)
        }
    }

    @Test
    fun aCompletePlayMustLeaveRoomToSingTheRemainingLines() {
        val text = listOf("Blue bird flies", "Copper bells ring", "Silver clouds pass")
        // 13 + 15 + 16 letters at the chain's minimum of 60 ms each.
        val latest = 20_000L - 44 * 60
        fun placed(at: Long, known: Boolean = true) = SungTiming.linesMs(text, listOf(heard(0, sungAt(at, text[0]))), 20_000, known)
        assertEquals(mapOf(0 to latest), placed(latest))
        assertEquals(emptyMap<Int, Long>(), placed(latest + 1))
        assertEquals(mapOf(0 to latest + 1), placed(latest + 1, known = false))
    }

    @Test
    fun aSyllableRepeatedInsideOneWordCannotBackAnotherFragment() {
        val text = listOf("あいうえらら", "かきくけこさしす鳥影")
        fun repeated(word: String) = SungTiming.linesMs(
            text, listOf(heard(5_000, listOf(word to 12_670L, "山野森川鳥影" to 16_670L))), 40_000,
        )
        // Two copies of the same sound tell us less than two different syllables.
        assertEquals(emptyMap<Int, Long>(), repeated("らら海"))
        assertEquals(mapOf(0 to 11_280L, 1 to 15_000L), repeated("えら海"))
    }

    @Test
    fun aBreakInTheSingingKeepsTwoWeakPhrasesApart() {
        val text = listOf("さくらのはなびらまう青空に光る星")
        for (gap in listOf("[Music]", "(Music)", "♪")) {
            val song = heard(6_000, listOf("さくネヌメヨワ" to 11_550L, gap to 13_550L, "青空ネヌメヨワ" to 23_550L))
            assertEquals(gap, emptyMap<Int, Long>(), SungTiming.linesMs(text, listOf(song), 40_000))
        }
    }

    @Test
    fun wordsHeardSeparatelyCanContinueAcrossAShortMusicCue() {
        val line = listOf("Blue lanterns shine tonight")
        val first = listOf("Blue" to 10_550L, "lanterns" to 10_830L)
        fun placed(cue: List<Pair<String, Long>>, next: Long) =
            SungTiming.linesMs(line, listOf(heard(6_000, first, cue, listOf("shine" to next, "tonight" to next + 420))), 40_000)
        val start = mapOf(0 to 10_000L)
        // The model puts paired notes around sung words, and sometimes hears the accompaniment between them.
        assertEquals(start, placed(listOf("♪" to 11_550L, "♪" to 11_550L), 13_910L))
        assertEquals(start, placed(listOf("[MÚSICA]" to 11_550L), 15_070L))
        // A second marker doesn't start a new rest.
        val rest = listOf("(soft" to 11_550L, "music)" to 13_550L, "♪" to 14_550L, "..." to 14_880L)
        assertEquals(start, placed(rest, 15_549L))
        assertEquals(emptyMap<Int, Long>(), placed(rest, 15_550L))
    }

    @Test
    fun anUnrelatedPhraseDoesNotStopTimedWordsContinuingAcrossAShortCue() {
        val phrase = listOf("さくらのはな" to 8_000L)
        val first = listOf("Blue" to 10_550L, "lanterns" to 10_830L)
        val rest = listOf("[Music]" to 11_550L)
        val last = listOf("shine" to 13_910L, "tonight" to 14_330L)
        val after = listOf("さくらのはな" to 16_000L)
        fun placed(vararg words: List<Pair<String, Long>>) =
            SungTiming.linesMs(listOf("Blue lanterns shine tonight"), listOf(heard(6_000, *words)), 40_000)
        val start = mapOf(0 to 10_000L)
        assertEquals(start, placed(phrase, first, rest, last))
        assertEquals(start, placed(first, rest, last, after))
        assertEquals(start, placed(phrase, first, rest, last, after))
        assertEquals(start, placed(phrase, first, listOf("um" to 11_200L), rest, listOf("uh" to 12_300L), last))
    }

    @Test
    fun joiningTimedWordsAcrossAShortCueKeepsThePhrasesOnBothSides() {
        val first = "さくらのはなびら"
        val last = "青空に光る星"
        val before = listOf(first to 8_000L)
        val song = listOf("Blue" to 10_550L, "lanterns" to 10_830L, "[Music]" to 11_550L, "shine" to 13_910L, "tonight" to 14_330L)
        val after = listOf(last to 16_000L)
        fun at(line: String, vararg words: List<Pair<String, Long>>) =
            SungTiming.linesMs(listOf(line), listOf(heard(6_000, *words)), 40_000)[0]
        assertEquals(7_450L, at(first, before, song))
        assertEquals(15_450L, at(last, song, after))
        // No timed word follows the cue. The phrase still belongs to its own section.
        assertEquals(14_990L, at(last, song.take(3), listOf(last to 15_540L)))
    }

    @Test
    fun aCueRunsRightIntoTheNextSungPhrase() {
        val first = "ネヌメヨワ青空" to 11_550L
        val next = "[Music]白星ネヌメヨワ" to 13_550L
        val interrupted = heard(6_000, listOf(first, next))
        val line = listOf("見上げる青空白星に光る")
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(line, listOf(interrupted), 40_000))
        val resumed = heard(6_000, listOf("[Music]青空に光る星" to 13_550L))
        assertEquals(mapOf(0 to 13_000L), SungTiming.linesMs(listOf("青空に光る星"), listOf(resumed), 40_000))
    }

    @Test
    fun theStartOfAnOpeningSoundIsNotTheStartOfTheWordsAfterIt() {
        val line = "青空に光る星"
        fun placed(offset: Long) = SungTiming.linesMs(listOf(line), listOf(
            heard(6_000, listOf("(音楽)$line" to 6_000L + offset))
        ), 40_000)
        assertEquals(emptyMap<Int, Long>(), placed(0))
        assertEquals(emptyMap<Int, Long>(), placed(SungTiming.HEARD_LATE_MS + 1_000))
        assertEquals(mapOf(0 to 7_001L), placed(SungTiming.HEARD_LATE_MS + 1_001))
        val resumed = heard(6_000, listOf("(音楽)ああ" to 6_000L, line to 15_550L))
        assertEquals(mapOf(0 to 15_000L), SungTiming.linesMs(listOf(line), listOf(resumed), 40_000))
    }

    @Test
    fun unmatchedWordsAroundMusicDoNotJoinGuessedSyllables() {
        val interrupted = heard(6_000, listOf(
            "ネヌメヨワ青空" to 11_550L, "um" to 12_450L, "[Music]" to 12_550L,
            "uh" to 13_400L, "白星ネヌメヨワ" to 13_550L
        ))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(listOf("見上げる青空白星に光る"), listOf(interrupted), 40_000))
    }

    @Test
    fun aPhraseWithGuessedSyllableTimesCannotBridgeEvenAShortMusicCue() {
        val cue = listOf("[Music]" to 12_550L)
        val start = listOf("Blue" to 11_550L, "lanterns" to 11_830L)
        val end = listOf("shine" to 13_550L, "tonight" to 13_970L)
        val before = heard(6_000, listOf("ネヌメヨワ青空" to 11_550L), cue, end)
        val after = heard(6_000, start, cue, listOf("青空ネヌメヨワ" to 13_550L))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(listOf("見上げる青空 shine tonight"), listOf(before), 40_000))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(listOf("Blue lanterns 青空に光る星"), listOf(after), 40_000))
    }

    @Test
    fun twoDifferentSyllablesInAFragmentStillNeedANeighborWhenOneIsRepeated() {
        val line = listOf("あいうえららる")
        val fragment = heard(5_000, listOf("ららる海" to 12_670L))
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(line, listOf(fragment), 40_000))
    }

    @Test
    fun twoPhrasesOfOneLineStartAtTheOpeningEvenWhenTheMiddleIsLost() {
        val text = listOf("さくらのはなびらまう青空に光る星")
        val second = "青空に光る星" to 18_550L
        fun first(opening: String) = heard(6_000, listOf(opening to 11_550L, second))
        val again = heard(16_000, listOf(second, "[Music]" to 21_550L))
        // Only the first two syllables survive in the first phrase. The second play misses it altogether.
        val both = first("さくネヌメヨワ")
        // The next phrase can start immediately after the two opening syllables.
        val next = heard(6_000, listOf("さくネヌメヨワ" to 13_550L, second))
        assertEquals(mapOf(0 to 13_000L), SungTiming.linesMs(listOf("さく青空に光る星"), listOf(next), 40_000))
        assertEquals(mapOf(0 to 11_000L), SungTiming.linesMs(text, listOf(both), 40_000))
        assertEquals(mapOf(0 to 11_000L), SungTiming.linesMs(text, listOf(both, again), 40_000))
        // Without the opening, the earlier sound gives no start for this line.
        val suffixOnly = mapOf(0 to 15_200L)
        assertEquals(suffixOnly, SungTiming.linesMs(text, listOf(first("さネヌメヨワ")), 40_000))
        assertEquals(suffixOnly, SungTiming.linesMs(text, listOf(first("ネくヌメヨワ")), 40_000))
        // The opening can belong to another line, or its time can be the start of the recording.
        assertEquals(suffixOnly, SungTiming.linesMs(text + "さく風", listOf(both), 40_000))
        assertEquals(suffixOnly, SungTiming.linesMs(text, listOf(both.copy(fromMs = 11_000)), 40_000))
    }

    @Test
    fun aPhraseHeardUpToTheNextWordSaysHowFastTheLettersBeforeItWent() {
        // A made-up line sung slowly, 480 ms a syllable; its first three syllables go unheard, the rest heard as one word.
        val text = listOf("さくらのはなびらまいおちて")
        val syllableMs = 480L
        val heardFrom = 10_000L + 3 * syllableMs
        val heardSo = listOf("[Music]" to 9_000L, text[0].drop(3) to heardFrom + SungTiming.HEARD_LATE_MS,
            "[Music]" to heardFrom + (text[0].length - 3) * syllableMs + SungTiming.HEARD_LATE_MS)
        val placed = SungTiming.linesMs(text, listOf(heard(9_000, heardSo)), 60_000)
        // The syllables before it went by as slowly as its own, so the line starts where its first is sung.
        assertEquals(10_000.0, placed.getValue(0).toDouble(), 300.0)
    }

    @Test
    fun aPhraseHeardLastInItsWhileSaysNothingOfHowFastTheLettersBeforeItWent() {
        // The same, with nothing heard after it: it's spread over the rest of the while, but a rest there would be as long.
        val text = listOf("さくらのはなびらまいおちて")
        val heardFrom = 11_440L
        val heardSo = listOf("[Music]" to 9_000L, text[0].drop(3) to heardFrom + SungTiming.HEARD_LATE_MS)
        val placed = SungTiming.linesMs(text, listOf(heard(9_000, heardSo)), 60_000)
        // So the three syllables before it go by a letter each LETTER_MS, as any word heard alone says.
        assertEquals(mapOf(0 to heardFrom - 3 * SpokenWords.sungLetters("さ") * SungTiming.LETTER_MS), placed)
    }

    @Test
    fun aLineWhoseFirstSyllableWasMisheardInAPhraseStartsWhereThatSyllableIsSung() {
        // A made-up line at 400 ms a syllable, heard in one word after five syllables of another; its first is heard wrong.
        val text = listOf("さくらのはなびらまいおちて")
        val syllableMs = 400L
        val phrase = "あえかけそ" + "ぬ" + text[0].drop(1)
        val heardSo = listOf("[Music]" to 9_000L, phrase to 10_000L + SungTiming.HEARD_LATE_MS,
            "[Music]" to 10_000L + phrase.length * syllableMs + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L + 5 * syllableMs), SungTiming.linesMs(text, listOf(heard(9_000, heardSo)), 60_000))
    }

    @Test
    fun aWordHeardFromALetterOfAnotherStillSaysHowFastTheLineWent() {
        // A made-up line, its first two syllables unheard; the second word heard starts with a syllable the line hasn't.
        val text = listOf("かきくけこさくらのはな")
        val unit = SpokenWords.sungLetters("か")
        // 50 ms a letter: the second word starts 20 letters after the first, counting the syllable the line hasn't.
        val first = "くけこ" to 10_000L + SungTiming.HEARD_LATE_MS
        val second = "ぬのはな" to 10_000L + 20 * 50 + SungTiming.HEARD_LATE_MS
        val placed = SungTiming.linesMs(text, listOf(heard(9_000, listOf("[Music]" to 9_000L, first, second))), 60_000)
        // So the line's first two syllables, 8 letters, went by in 400 ms.
        assertEquals(mapOf(0 to 10_000L - 2 * unit * 50), placed)
    }

    @Test
    fun repeatingTheSameHearingDoesNotChangeAnyLinePlacement() {
        val random = kotlin.random.Random(917)
        repeat(50) { song ->
            val text = List(6) { line -> "Amber${song}r$line lantern${song}r$line river${song}r$line" }
            val words = text.flatMapIndexed { line, value ->
                sungAt(10_000L + line * 4_000L, value).map { (word, ms) -> word to ms + random.nextLong(-40, 41) }
            }
            val whiles = listOf(HeardStretch(9_000, 29_000, words.filter { it.second < 29_000 }), HeardStretch(29_000, 49_000, words.filter { it.second >= 29_000 }))
            val once = SungTiming.linesMs(text, whiles, 50_000)
            assertEquals(6, once.size)
            assertEquals(once, SungTiming.linesMs(text, whiles + whiles.reversed(), 50_000))
        }
    }

    @Test
    fun aOneWordFillCannotUseWordsFromTheNextFilledLine() {
        val text = listOf("Amber lanterns glow", "Hey", "Quiet river runs", "They ride slow", "Copper bells chime")
        val middle = listOf("mm" to 11_800L + SungTiming.HEARD_LATE_MS,
            "river" to 12_720L + SungTiming.HEARD_LATE_MS, "They" to 14_500L + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), middle, sungAt(17_000, text[4]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 12_586L, 2 to 13_043L, 4 to 17_000L), got)
    }

    @Test
    fun oneWordCannotIdentifyEitherOfTwoLinesAcrossALongGap() {
        for (middle in listOf(listOf("Wandering through dark woods", "Still wandering home"), listOf("Wandering home", "Wandering home"))) {
            val text = listOf("Amber lanterns glow") + middle + "Copper bells chime"
            val at = if (middle[0] == middle[1]) 16_000L else 16_350L
            val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]),
                listOf("Wandering" to at + SungTiming.HEARD_LATE_MS), sungAt(20_000, text[3]))), 40_000)
            assertEquals(mapOf(0 to 10_000L, 3 to 20_000L), got)
        }
    }

    @Test
    fun aDistinctWordCanPutALineBeforeItsLongGapGuess() {
        val text = listOf("Amber lanterns glow", "Wandering through dark woods", "Glittering river returns", "Copper bells chime")
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]),
            listOf("Glittering" to 14_000L + SungTiming.HEARD_LATE_MS), sungAt(20_000, text[3]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 14_000L, 3 to 20_000L), got)
    }

    @Test
    fun aWordInsideOneHeardPhraseUsesItsLetterOffsetOnce() {
        val text = listOf("Amber lanterns glow", "Wandering home", "Copper bells chime")
        val prefix = "unrecognizedprefix"
        val raw = "$prefix wandering" to 22_000L - prefix.length * SungTiming.LETTER_MS + SungTiming.HEARD_LATE_MS
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), listOf(raw), sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 22_000L, 2 to 25_000L), got)
    }

    @Test
    fun conflictingDistinctWordsDoNotPutLongGapLinesOutOfOrder() {
        val text = listOf("Amber lanterns glow", "Wandering home", "Glittering river", "Copper bells chime")
        val words = listOf("Glittering" to 14_000L + SungTiming.HEARD_LATE_MS, "Wandering" to 18_000L + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[3]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 3 to 25_000L), got)
    }

    @Test
    fun aLongGapCannotUseAWordAlreadyOwnedByItsAnchor() {
        val text = listOf("Amber bells lanterns", "Lanterns glow", "Copper rivers bend")
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), got)
    }

    @Test
    fun aLaterDistinctWordGivesTheLongGapLinesStart() {
        val text = listOf("Amber lanterns glow", "The wandering home", "Copper rivers bend")
        val words = listOf("wandering" to 17_210L + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 17_000L, 2 to 25_000L), got)
    }

    @Test
    fun partialMatchesKeepTheFollowingHeardLines() {
        val text = listOf("Light sky river", "River wandering quiet home", "Amber lantern home", "River glitter", "Wandering sky glitter glitter copper")
        val words = listOf("light" to 10_000L, "river" to 14_000L, "wandering" to 14_350L, "quiet" to 14_980L,
            "home" to 15_330L, "amber" to 18_000L, "home" to 18_840L, "river" to 22_000L,
            "wandering" to 26_000L, "glitter" to 26_840L, "glitter" to 27_330L).map { (word, ms) -> word to ms + SungTiming.HEARD_LATE_MS }
        val got = SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000)
        assertEquals(mapOf(1 to 14_000L, 2 to 18_000L, 3 to 22_000L, 4 to 26_000L), got)
    }

    @Test
    fun aSecondHearingCannotGiveAnAnchorsWordToAnotherLine() {
        val text = listOf("Amber bells lanterns", "Lanterns glow", "Copper rivers bend")
        val first = sungAt(10_000, text[0]) + sungAt(25_000, text[2])
        val second = first.map { (word, ms) -> word to ms + 50 }
        val got = SungTiming.linesMs(text, listOf(heard(9_000, first), heard(9_050, second)), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), got)
    }

    @Test
    fun anEarlyCopyOfTheNextAnchorCannotIdentifyAMissingLine() {
        val text = listOf("Amber lanterns glow", "Glittering home", "Glittering river returns")
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), sungAt(25_000, text[2])),
            heard(9_050, listOf("Glittering" to 24_950L + SungTiming.HEARD_LATE_MS))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), got)
    }

    @Test
    fun filledLinesNeedEnoughTimeForTheirWordsToo() {
        val text = listOf("Amber lanterns glow", "Wandering through the darkest woods tonight", "Glittering river", "Copper bells chime")
        val words = listOf("Wandering" to 14_000L + SungTiming.HEARD_LATE_MS, "Glittering" to 14_100L + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[3]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 3 to 25_000L), got)
    }

    /**
     * A wrong best can make a chain point back to itself, and walking it then fills memory faster than any time limit
     * runs out. This quick case fails such a change first.
     */
    @Test
    fun aChainScoreFindsNoneBeforeAnyCandidateIsInAndThenTheHeaviestBefore() {
        fun placed(ms: Long, support: Double) =
            SungTiming.Placed(0, ms, support, 2, SungTiming.HeardAt(ms, 0)..SungTiming.HeardAt(ms, 0), 0)
        val candidates = listOf(placed(0, 1.0), placed(10, 3.0), placed(20, 1.0))
        val scores = SungTiming.ChainScores(candidates, DoubleArray(candidates.size) { candidates[it].support }, reverse = false)
        assertEquals(-1, scores.best(2))
        scores.add(0)
        scores.add(1)
        assertEquals(1, scores.best(2))
    }

    @Test
    fun indexedChainBoundsAndTiesMatchAPairwiseSearch() {
        val random = kotlin.random.Random(21882)
        repeat(200) { case ->
            val candidates = List(random.nextInt(0, 40)) {
                val places = List(2) { SungTiming.HeardAt(random.nextLong(0, 6), random.nextInt(0, 4)) }.sorted()
                SungTiming.Placed(random.nextInt(0, 6), random.nextLong(-10, 11), random.nextInt(1, 5).toDouble(),
                    2, places.first()..places.last(), 0)
            }.sortedBy { it.ms }
            for (reverse in listOf(false, true)) {
                val weights = DoubleArray(candidates.size) { candidates[it].support }
                val scores = SungTiming.ChainScores(candidates, weights, reverse)
                val active = mutableListOf<Int>()
                fun checkBest(k: Int): Int {
                    val query = candidates[k]
                    val expected = active.filter { i ->
                        val point = candidates[i]
                        if (reverse) point.orderMs >= query.orderMs && point.heardMs.start >= query.heardMs.endInclusive
                        else point.orderMs <= query.orderMs && point.heardMs.endInclusive <= query.heardMs.start
                    }.maxWithOrNull(compareBy<Int> { weights[it] }.thenBy { -it }) ?: -1
                    assertEquals("case $case, reverse=$reverse, query=$k", expected, scores.best(k))
                    assertEquals(if (expected >= 0) weights[expected] else 0.0, scores.weight(k), 0.0)
                    return expected
                }
                val groups = candidates.indices.groupBy { candidates[it].line }.toSortedMap().values.toList()
                for (group in if (reverse) groups.reversed() else groups) {
                    for (k in group) {
                        val best = checkBest(k)
                        if (best >= 0) weights[k] += weights[best]
                    }
                    for (k in group) {
                        scores.add(k)
                        active += k
                    }
                }
                candidates.indices.forEach { checkBest(it) }
            }
        }
    }

    @Test
    fun aMixedScriptNearFillStaysWithinItsPaceWindow() {
        val text = listOf("Wandering through the darkest woods tonight", "夜空に光る星", "Copper rivers bend home")
        val words = sungAt(10_000, text[0]) + listOf("la" to 12_660L + SungTiming.HEARD_LATE_MS) + sungAt(13_600, text[2])
        val got = SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 12_280L, 2 to 13_600L), got)
    }

    @Test
    fun aNearFillAfterUnspacedWordsStaysWithinTheNextAnchorsPace() {
        val text = listOf("夜空に光る星", "Wandering through the darkest woods tonight", "Copper rivers bend home")
        val words = sungAt(10_000, text[0]) + listOf("la" to 11_600L + SungTiming.HEARD_LATE_MS) + sungAt(13_600, text[2])
        val got = SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 11_320L, 2 to 13_600L), got)
    }

    @Test
    fun adjacentMixedScriptNearFillsKeepTheirMinimumPaceTogether() {
        val text = listOf("夜空に光る星を見た夜", "Wandering through the darkest woods tonight", "風が歌う朝の", "Copper rivers bend home")
        val words = sungAt(10_000, text[0]) + listOf("la" to 12_402L + SungTiming.HEARD_LATE_MS,
            "la" to 14_638L + SungTiming.HEARD_LATE_MS) + sungAt(16_000, text[3])
        assertEquals(mapOf(0 to 10_000L, 1 to 12_352L, 2 to 14_632L, 3 to 16_000L),
            SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun mixedScriptNearFillsKeepTheirPaceAcrossAnchorGaps() {
        val text = listOf("夜空に光る星を見た夜", "Wandering through the darkest woods tonight", "風が歌う朝の", "Copper rivers bend home")
        for (gap in listOf(3_400L, 3_880L, 4_200L, 5_000L, 6_000L, 7_000L)) {
            val firstVoice = 10_000 + gap * 40 / 102 + 50
            val secondVoice = 10_000 + gap * 78 / 102 + 50
            val words = sungAt(10_000, text[0]) + listOf("la" to firstVoice + SungTiming.HEARD_LATE_MS,
                "la" to secondVoice + SungTiming.HEARD_LATE_MS) + sungAt(10_000 + gap, text[3])
            val got = SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000)
            assertEquals("gap=$gap", text.indices.toSet(), got.keys)
            assertTrue(got.getValue(1) in firstVoice - 1_000..firstVoice + 1_000)
            assertTrue(got.getValue(2) in secondVoice - 1_000..secondVoice + 1_000)
            for ((line, letters) in listOf(10, 38, 6).withIndex()) {
                assertTrue("gap=$gap, line=$line: $got", got.getValue(line + 1) - got.getValue(line) >= letters * 60L)
            }
        }
    }

    @Test
    fun nearFillsKeepTheirVoiceSlotsWhenPaceMovesTheNextGuess() {
        for (middle in listOf("夜".repeat(29), "밤".repeat(29))) {
            val text = listOf("Amber lanterns brighten the night", "Quiet rivers wander through woods", middle, "Copper rivers bend home")
            val words = sungAt(10_000, text[0]) + listOf("la" to 11_000L + SungTiming.HEARD_LATE_MS,
                "la" to 13_000L + SungTiming.HEARD_LATE_MS) + sungAt(15_220, text[3])
            assertEquals(mapOf(0 to 10_000L, 1 to 11_740L, 2 to 13_480L, 3 to 15_220L),
                SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
        }
    }

    @Test
    fun aLateOneWordFillLeavesTheNextFillRoomToBeSung() {
        val text = listOf("Amber lanterns brighten the night", "Yeah", "Quiet rivers wander through woods", "Copper rivers bend home")
        for (at in listOf(12_350L, 12_400L, 12_450L, 12_500L, 12_600L)) {
            val words = sungAt(10_000, text[0]) + listOf("yeah" to at + SungTiming.HEARD_LATE_MS,
                "la" to 13_000L + SungTiming.HEARD_LATE_MS) + sungAt(15_000, text[3])
            assertEquals("yeah=$at", mapOf(0 to 10_000L, 1 to at, 2 to maxOf(12_661L, at + 240), 3 to 15_000L),
                SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
        }
    }

    @Test
    fun aSlowAnchorsLastWordLeavesTheLaterFillsRoomToBeSung() {
        val text = listOf("Amber lanterns brighten the night", "Quiet rivers wander through woods", "Silver morning carries song", "Copper rivers bend home")
        for (pace in listOf(155L, 170L)) {
            val words = sungAt(10_000, text[0], pace) + listOf("la" to 10_080L + 24 * pace + SungTiming.HEARD_LATE_MS,
                "la" to 16_000L + SungTiming.HEARD_LATE_MS) + sungAt(17_500, text[3])
            val firstFill = 10_000 + 24 * pace
            assertEquals("pace=$pace", mapOf(0 to 10_000 + 5 * (pace - 70), 1 to firstFill, 2 to firstFill + 1_740, 3 to 17_500L),
                SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
        }
    }

    @Test
    fun aSlowAnchorsWordsCannotStandInForAnUnheardMiddleLine() {
        val text = listOf("Amber lanterns brighten the night", "Quiet rivers wander through woods", "Silver morning carries song", "Copper rivers bend home")
        for ((pace, second) in listOf(155L to 15_429L, 170L to 15_451L)) {
            val words = sungAt(10_000, text[0], pace) + listOf("la" to 16_000L + SungTiming.HEARD_LATE_MS) + sungAt(17_500, text[3])
            assertEquals(mapOf(0 to 10_000 + 5 * (pace - 70), 2 to second, 3 to 17_500L),
                SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
        }
    }

    @Test
    fun aNearFillCannotMoveItsNextAnchorToMakeRoom() {
        val text = listOf("Amber lanterns brighten the night", "Quiet rivers wander through woods", "Silver morning carries song", "Copper rivers bend home")
        val words = sungAt(10_000, text[0], 200) + listOf("la" to 14_880L + SungTiming.HEARD_LATE_MS,
            "la" to 16_000L + SungTiming.HEARD_LATE_MS) + sungAt(17_500, text[3])
        assertEquals(mapOf(0 to 10_650L, 2 to 15_495L, 3 to 17_500L),
            SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aFarFillCannotUseOneLetterAsItsOnlyEvidence() {
        for (middle in listOf("I", "我")) {
            val text = listOf("Amber lanterns glow", middle, "Copper rivers bend")
            val words = listOf(middle to 17_000L + SungTiming.HEARD_LATE_MS)
            assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), SungTiming.linesMs(text,
                listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[2]))), 40_000))
        }
    }

    @Test
    fun aOneWordFillChoosesTheNearestOfTwoWordsInItsSlot() {
        val text = listOf("Amber lanterns glow", "Lantern", "Silver rivers bend")
        val words = listOf("Lantern" to 14_250L + SungTiming.HEARD_LATE_MS, "Lantern" to 15_000L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L, 1 to 14_250L, 2 to 16_000L), SungTiming.linesMs(text,
            listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(16_000, text[2]))), 40_000))
    }

    @Test
    fun aOneWordFillAcceptsTheLikenessBoundary() {
        val text = listOf("Amber lanterns glow", "Home", "Silver rivers bend")
        val words = listOf("rose" to 15_500L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L, 1 to 15_500L, 2 to 16_000L), SungTiming.linesMs(text,
            listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(16_000, text[2]))), 40_000))
    }

    @Test
    fun aOneWordFillCannotBorrowAtTheNextSlotsStart() {
        val text = listOf("Amber lanterns glow", "Home", "River", "Copper bells chime")
        val words = listOf("mm" to 15_300L + SungTiming.HEARD_LATE_MS, "rose" to 16_461L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L, 1 to 15_230L, 2 to 16_461L, 3 to 18_000L), SungTiming.linesMs(text,
            listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(18_000, text[3]))), 40_000))
    }

    @Test
    fun aLongUnspacedOpeningPhraseDoesNotSetTheLinesStart() {
        val first = "夜明けの空に光る星を探して歩く道の先"
        val last = "風が歌う"
        val words = listOf(first to 9_000L + SungTiming.HEARD_LATE_MS,
            last to 12_000L + SpokenWords.pieces(first).sumOf { SpokenWords.sungLetters(it) } * SungTiming.LETTER_MS + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 12_000L), SungTiming.linesMs(listOf(first + last), listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aLaterWordAtThePaceBoundaryCanConfirmAnOpeningPhrase() {
        val first = "夜明けの空に光る星を探して歩く道の先"
        val heardFirst = "山川花月" + first.drop(4)
        val words = listOf(heardFirst to 10_000L + SungTiming.HEARD_LATE_MS, "lantern" to 13_920L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(listOf("$first lantern"), listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aPinnedPhraseCannotUseItsOwnTimestampAsLaterEvidence() {
        val first = "夜明けの空に光る星を探して歩く道の先"
        val heardFirst = "山川花月" + first.drop(4)
        val words = listOf(heardFirst to 10_000L + SungTiming.HEARD_LATE_MS, "lantern" to 10_000L + SungTiming.HEARD_LATE_MS)
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(listOf("$first lantern"), listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aNonchronologicalWordCannotHideALineOverlap() {
        val text = listOf("Amber lanterns glow", "Copper rivers bend")
        val words = listOf("Amber" to 10_000L, "lanterns" to 25_000L, "glow" to 11_000L).map { (word, ms) -> word to ms + SungTiming.HEARD_LATE_MS }
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(text, listOf(heard(9_000, words, sungAt(20_000, text[1]))), 40_000))
    }

    @Test
    fun aSkippedLineCanStillHaveStrongMatchesBeforeAndAfterIt() {
        fun point(line: Int, ms: Long, support: Double) = SungTiming.Placed(line, ms, support, 3,
            SungTiming.HeardAt(ms, 0)..SungTiming.HeardAt(ms + 500, 0), line * 10)
        val candidates = listOf(point(0, 10_000, 5.0), point(2, 14_000, 6.0), point(1, 15_000, 3.0), point(2, 20_000, 4.0))
        // The best chain weighs 12. Skipping line 1 still weighs 11, above its confidence cutoff of 10.5.
        val sure = SungTiming.sure(candidates, 4, mapOf(0 to 1_000L, 1 to 1_000L, 2 to 1_000L), List(4) { listOf("line$it") })
        assertEquals(mapOf(0 to 10_000L, 2 to 20_000L), sure.associate { it.line to it.ms })
    }

    @Test
    fun aLineTwoWhilesAgreeOnIsUnsureOnlyWhereTwoWhilesAgreeElsewhereAsWell() {
        fun point(line: Int, ms: Long, support: Double, again: Boolean = true, words: Int = 3) = SungTiming.Placed(line, ms, support, words,
            SungTiming.HeardAt(ms, 0)..SungTiming.HeardAt(ms + 500, 0), line * 10, heardAgain = again)
        val durations = mapOf(0 to 1_000L, 1 to 1_000L, 2 to 1_000L)
        val lineWords = listOf(listOf("amber", "lanterns"), listOf("copper", "rivers", "bend"), listOf("copper", "rivers", "end"), listOf("rain"))
        fun sure(vararg elsewhere: SungTiming.Placed, words: List<List<String>> = lineWords) =
            SungTiming.sure(listOf(point(0, 10_000, 5.0), point(1, 14_000, 6.0), *elsewhere), 4, durations, words).map { it.line }
        // The best chain weighs 11, so line 1 is sure while no chain with it elsewhere weighs 8 or more.
        assertEquals(listOf(0, 1), sure(point(1, 30_000, 2.0)))
        assertEquals(listOf(0), sure(point(1, 30_000, 4.0)))
        // However many places two whiles agree on, the best of them counts.
        assertEquals(listOf(0, 1), sure(point(1, 25_000, 0.5), point(1, 30_000, 2.0)))
        assertEquals(listOf(0), sure(point(1, 25_000, 0.5), point(1, 30_000, 4.0)))
        // A place only one while found doesn't count against it.
        assertEquals(listOf(0, 1), sure(point(1, 30_000, 4.0, again = false)))
        // Another line two whiles found at its place, as a line sung with about the same words, is as likely.
        assertEquals(listOf(0), sure(point(2, 14_000, 6.0)))
        assertEquals(listOf(0), sure(point(2, 14_500, 6.0)))
        // Further than two whiles agree, it's another singing; one while finding it there says nothing either.
        assertEquals(listOf(0, 1), sure(point(2, 13_400, 5.9)))
        assertEquals(listOf(0, 1), sure(point(2, 14_501, 6.0)))
        assertEquals(listOf(0, 1), sure(point(2, 14_000, 6.0, again = false)))
        // A line written after it and heard by fewer words doesn't count: it would skip more lines.
        assertEquals(listOf(0, 1), sure(point(2, 14_000, 6.0, words = 2)))
        // An earlier skipped line counts when too little time has passed since the previous placed line to sing the
        // lines before this one at an everyday pace (Issue #1396). With an empty line (no duration entry) between them:
        // (700 + 1_400) * 120 / 70 = 3_600 ms.
        val paced = mapOf(0 to 700L, 1 to 1_400L, 3 to 1_400L)
        val spacedWords = listOf(lineWords[0], lineWords[1], emptyList(), lineWords[2], lineWords[3])
        fun afterGap(atMs: Long) = SungTiming.sure(
            listOf(point(0, 10_000, 5.0), point(3, atMs, 6.0), point(1, atMs, 5.9, words = 2)), 5, paced, spacedWords,
        ).map { it.line }
        assertEquals(listOf(0), afterGap(13_599))
        assertEquals(listOf(0, 3), afterGap(13_600))
        // Without a previous placed line, no elapsed time rules out the earlier line.
        val withoutPrevious = SungTiming.sure(
            listOf(point(3, 14_000, 6.0), point(1, 14_000, 5.9, words = 2)), 5, paced, spacedWords,
        ).map { it.line }
        assertEquals(emptyList<Int>(), withoutPrevious)
        // A line at or before the previous placed line was not skipped, so fewer words cannot doubt this one even soon after.
        val notSkipped = SungTiming.sure(
            listOf(point(1, 10_000, 5.0), point(3, 12_000, 6.0), point(1, 12_000, 9.0, words = 2)), 5, paced, spacedWords,
        ).map { it.line }
        assertEquals(listOf(1, 3), notSkipped)
        // A copy with the same words is the line sung again, not another line.
        assertEquals(listOf(0, 1), sure(point(2, 14_000, 6.0), words = lineWords.take(2) + listOf(lineWords[1], listOf("rain"))))
    }

    @Test
    fun aLineMisheardAsALaterOneIsNotPutTooSoonAndAGenuineLaterLineIsPutAfterEnoughTime() {
        val text = listOf(
            "Lanterns rise above the harbor", "Carry me home along the river road", "Pebbles tumble down the hill",
            "Carry me home along the mountain road", "Bells ring out across the bay",
        )
        // Both plays hear the second line, sung at 30 s, with the fourth line's word: the same sound misheard the same way.
        fun twice(vararg sung: List<Pair<String, Long>>) =
            listOf(HeardStretch(20_000, 40_000, sung.toList().flatten()), HeardStretch(21_000, 41_000, sung.toList().flatten()))
        val misheard = heardAs(30_000, text[1], "Carry me home along the mountain road")
        assertEquals(mapOf(0 to 24_000L), SungTiming.linesMs(text, twice(sungAt(24_000, text[0]), misheard), 120_000))
        // Heard as sung, the second line is put, though the fourth has all its words but one: written after it, the
        // fourth would skip a line.
        assertEquals(mapOf(0 to 24_000L, 1 to 30_000L), SungTiming.linesMs(text, twice(sungAt(24_000, text[0]), sungAt(30_000, text[1])), 120_000))
        // Cost case (Issue #1396): the second and third lines go unheard, and the fourth is sung once enough time has
        // passed since the first line (78 letters * 120 ms = 9.36 s <= 11 s).
        assertEquals(mapOf(0 to 24_000L, 3 to 35_000L), SungTiming.linesMs(text, twice(sungAt(24_000, text[0]), sungAt(35_000, text[3])), 120_000))
        // Two words changed (enough shared words to reach half the later line's weight): misheard too soon stays dark.
        val twoChanged = listOf(
            "Lanterns rise above the harbor", "Carry me home along the quiet river road", "Pebbles tumble down the hill",
            "Carry me home across the quiet mountain road", "Bells ring out across the bay",
        )
        val misheardTwo = heardAs(30_000, twoChanged[1], twoChanged[3])
        assertEquals(mapOf(0 to 24_000L), SungTiming.linesMs(twoChanged, twice(sungAt(24_000, twoChanged[0]), misheardTwo), 120_000))
        // One word added: misheard too soon after the first line stays dark.
        val wordAdded = text.toMutableList().apply { this[1] = "Carry me home along river road"; this[3] = "Carry me home along the river road" }
        assertEquals(mapOf(0 to 24_000L), SungTiming.linesMs(wordAdded, twice(sungAt(24_000, wordAdded[0]), sungAt(30_000, wordAdded[3])), 120_000))
        // Japanese two-character word changed: misheard too soon stays dark; sung after enough time is put.
        val japanese = listOf("夜明けの空に光る", "君の名前を呼んだ風よ", "静かな波が寄せる", "君の笑顔を呼んだ風よ", "遠い鐘が鳴り響く")
        val jaFirst = japanese[0] to 24_000L + SungTiming.HEARD_LATE_MS
        val jaMisheard = japanese[3] to 30_000L + SungTiming.HEARD_LATE_MS
        val jaLate = japanese[3] to 37_000L + SungTiming.HEARD_LATE_MS
        assertEquals(mapOf(0 to 24_000L), SungTiming.linesMs(japanese, twice(listOf(jaFirst, jaMisheard)), 120_000))
        assertEquals(mapOf(0 to 24_000L, 3 to 37_000L), SungTiming.linesMs(japanese, twice(listOf(jaFirst, jaLate)), 120_000))
        // Sung after the third line, the fourth is put where it's sung, though the second has all its words but one.
        val inOrder = twice(sungAt(24_000, text[0]), sungAt(28_000, text[1]), sungAt(32_000, text[2]), sungAt(35_000, text[3]))
        assertEquals(mapOf(0 to 24_000L, 1 to 28_000L, 2 to 32_000L, 3 to 35_000L), SungTiming.linesMs(text, inOrder, 120_000))
    }

    @Test
    fun aNearFillCannotPassItsSlotWhenTheAnchorEndsLate() {
        val text = listOf("Carry every lantern down", "Yo", "Lantern", "Copper bells chime")
        for (end in listOf(16_133L, 17_000L)) {
            val first = listOf("Carry" to 10_000L, "every" to 15_800L, "lantern" to 16_000L, "down" to end)
                .map { (word, ms) -> word to ms + SungTiming.HEARD_LATE_MS }
            val voice = listOf("Lantern" to 17_500L + SungTiming.HEARD_LATE_MS)
            assertEquals(mapOf(0 to 10_000L, 2 to 17_500L, 3 to 18_000L), SungTiming.linesMs(text,
                listOf(heard(9_000, listOf("[Music]" to 9_000L), first, voice, sungAt(18_000, text[3]))), 40_000))
        }
    }

    @Test
    fun anAnchorsTimestampCannotDoubleAsDistinctFillEvidence() {
        val text = listOf("Amber bells lanterns", "Wandering home", "Copper rivers bend")
        val first = sungAt(10_000, text[0]).dropLast(1) + listOf("lanterns" to 12_000L + SungTiming.HEARD_LATE_MS)
        val voice = listOf("Wandering" to 12_000L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), SungTiming.linesMs(text,
            listOf(heard(9_000, first, voice, sungAt(25_000, text[2]))), 40_000))
    }

    @Test
    fun aSecondPhraseCannotUseTheNextAnchorsOwnedPiece() {
        val text = listOf("Amber bells lanterns", "Wandering home", "Copper rivers bend")
        val words = listOf("Amber bells lanterns Copper" to 9_000L + SungTiming.HEARD_LATE_MS,
            "mmmmmmmmmmmmmmmmmm Wandering" to 9_000L + SungTiming.HEARD_LATE_MS,
            "rivers" to 20_420L + SungTiming.HEARD_LATE_MS, "bend" to 20_840L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 9_000L, 2 to 20_000L), SungTiming.linesMs(text, listOf(heard(9_000, words)), 40_000))
    }

    @Test
    fun aFillOutsideTheHearingStaysUntimed() {
        val text = listOf("a b c", "Yo", "Sun moon stars")
        for ((start, end, first, second) in listOf(listOf(-500L, 0L, -200L, -100L), listOf(-550L, 100L, -50L, 90L))) {
            val voice = listOf("Yo" to first + SungTiming.HEARD_LATE_MS, "Yo" to second + SungTiming.HEARD_LATE_MS)
            assertEquals(mapOf(0 to start, 2 to end), SungTiming.linesMs(text,
                listOf(heard(0, sungAt(start, text[0]), voice, sungAt(end, text[2]))), 4_000))
        }
    }

    @Test
    fun nothingSungHeardTimesNothing() {
        assertEquals(emptyList<LyricLine>(), SungTiming.timed(lines, listOf(heard(0, listOf("[Music]" to 1_000L))), 120_000))
        assertEquals(emptyList<LyricLine>(), SungTiming.timed(lines, emptyList(), 120_000))
        // No words to time.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(listOf("", "♪"), listOf(heard(9_000, sungAt(10_000, lines[0]))), 120_000))
    }

    @Test
    fun aMissingLinesWordHeardAgainRightBeforeTheNextLinePutsItNowhere() {
        // Its one word heard twice, the second a millisecond before the next line starts: it can't say where the line is.
        val text = listOf("Amber lanterns glow", "Glittering lights", "Copper bells chime")
        val words = listOf("Glittering" to 15_000L + SungTiming.HEARD_LATE_MS, "Glittering" to 24_999L + SungTiming.HEARD_LATE_MS)
        val twice = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 25_000L), twice)
        // Heard once, it's where that line starts.
        val once = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words.take(1), sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to 15_000L, 2 to 25_000L), once)
    }

    @Test
    fun aMissingLineCanStartRightAsTheLastWordBeforeItIsHeard() {
        // "Go" is short, so the line before it is all sung by then, and the next line can start there.
        val text = listOf("Wonderful lanterns go", "On glittering", "Copper bells chime")
        val sung = sungAt(10_000, text[0])
        val lastWordMs = sung.last().second - SungTiming.HEARD_LATE_MS
        val word = listOf("glittering" to lastWordMs + 2 * SungTiming.LETTER_MS + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sung, word, sungAt(25_000, text[2]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 1 to lastWordMs, 2 to 25_000L), got)
    }

    @Test
    fun aMissingLinesWordCountsFromTheFirstMillisecondOfTheGapToTheLast() {
        val pieces = listOf(SungTiming.Written("glittering", 1, 0, 0, 0))
        val heard = listOf(10_999L, 11_000L, 24_999L, 25_000L).map { HeardPiece("glittering", it, it, 0, false, null, false) }
        assertEquals(listOf(11_000L, 24_999L), SungTiming.distinctWordStarts(pieces, heard, 11_000L until 25_000L, mapOf("glittering" to 1)))
    }

    @Test
    fun aMissingLineHeardInTheGapsLastMillisecondStillDisagreesWithALaterLineHeardBeforeIt() {
        // The first missing line's word is heard a millisecond before the next line, after the second missing line's:
        // the two disagree on the order, so neither is put.
        val text = listOf("Amber lanterns glow", "Glittering lights", "Shimmering rivers", "Copper bells chime")
        val words = listOf("Shimmering" to 20_000L + SungTiming.HEARD_LATE_MS, "Glittering" to 24_999L + SungTiming.HEARD_LATE_MS)
        val got = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words, sungAt(25_000, text[3]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 3 to 25_000L), got)
        // Heard alone, the second missing line is put where its word is.
        val alone = SungTiming.linesMs(text, listOf(heard(9_000, sungAt(10_000, text[0]), words.take(1), sungAt(25_000, text[3]))), 40_000)
        assertEquals(mapOf(0 to 10_000L, 2 to 20_000L, 3 to 25_000L), alone)
    }

    @Test
    fun aSpacedLineNeedsEnoughSupportToStandAlone() {
        val fillers = listOf(
            "River maple", "River cedar", "River birch",
            "House quartz", "House velvet", "House cobalt",
            "Stone linen", "Stone coral", "Stone amber",
        )
        // Three words reaching exact SURE_SUPPORT (0.4 + 0.8 + 0.8 = 2.0) stand alone.
        val atBoundary = listOf("River house stone") + fillers
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(atBoundary, listOf(heard(8_000, heardAs(10_000, atBoundary[0], "rivar housa stoxx"))), 100_000))
        // Three words just below SURE_SUPPORT (0.2 + 0.8 + 0.8 = 1.8) cannot stand alone.
        val belowBoundary = listOf("River house oh") + fillers.take(6)
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(belowBoundary, listOf(heard(8_000, heardAs(10_000, belowBoundary[0], "rivar housa ah"))), 100_000))
        // Four weak spaced words (0.2 + 0.2 + 0.2 + 0.8 = 1.4 < 2.0) cannot stand alone either.
        val weakFour = listOf("River oh my it") + fillers.take(3)
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(weakFour, listOf(heard(8_000, heardAs(10_000, weakFour[0], "rivar ah me id"))), 100_000))
    }

    @Test
    fun weakSpacedNeighborsNeedEnoughCombinedSupportUnlessHeardAgain() {
        val riverFillers = listOf("River maple", "River cedar", "River birch")
        val goldFillers = listOf("Gold quartz", "Gold velvet", "Gold cobalt")
        // A four-word weak match (1.4) beside a weak neighbor (1.3, sum 2.7 < 2.8) is dropped on one play.
        val weakPair = listOf("River oh my it", "Gold by on up") + riverFillers + goldFillers
        val firstLine = heardAs(10_000, weakPair[0], "rivar ah me id")
        val secondLine = heardAs(13_000, weakPair[1], "gola ba an ep")
        val onePlay = HeardStretch(9_000, 29_000, firstLine + secondLine)
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(weakPair, listOf(onePlay), 100_000))
        // Reaching exact PAIR_SUPPORT (1.4 + 1.4 = 2.8) keeps both spaced lines.
        val backedPair = listOf("River oh my it", "Gold on") + riverFillers
        val backedPlay = HeardStretch(9_000, 29_000, firstLine + heardAs(13_000, backedPair[1], "gola an"))
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L), SungTiming.linesMs(backedPair, listOf(backedPlay), 100_000))
        // Hearing either line in a second overlapping play (heardAgain) exempts the weak spaced pair.
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L), SungTiming.linesMs(weakPair, listOf(onePlay, HeardStretch(8_000, 28_000, firstLine)), 100_000))
        assertEquals(mapOf(0 to 10_000L, 1 to 13_000L), SungTiming.linesMs(weakPair, listOf(onePlay, HeardStretch(8_000, 28_000, secondLine)), 100_000))
    }

    @Test
    fun unspacedLinesWithLowPerPieceSupportAreStillKeptAloneAndInPairs() {
        val tags = listOf("maple", "cedar", "birch", "quartz", "velvet", "cobalt", "linen", "coral")
        val jaFillers = listOf("あ", "い", "う", "え", "お").flatMap { ch -> tags.map { "$ch $it" } }
        val riverFillers = listOf("River maple", "River cedar", "River birch")
        // Each character appears in 9 distinct lines (weight 0.5 / 3, score ~0.533): 3 chars give ~1.6 < 2.0, kept alone.
        val standalone = listOf("あいう", "えお") + jaFillers
        assertEquals(mapOf(0 to 10_000L), SungTiming.linesMs(standalone, listOf(heard(8_000, listOf("あいう" to 10_000L + SungTiming.HEARD_LATE_MS))), 100_000))
        // Two characters (~1.067) still need a neighbor to be kept.
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(standalone, listOf(heard(8_000, listOf("えお" to 12_000L + SungTiming.HEARD_LATE_MS))), 100_000))
        // Two unspaced neighbors (~1.067 + ~1.067 = ~2.133 < 2.8) still back each other.
        val unspacedPair = listOf("あい", "えお") + jaFillers
        val heardPair = listOf("あい" to 10_000L + SungTiming.HEARD_LATE_MS, "えお" to 12_000L + SungTiming.HEARD_LATE_MS)
        assertEquals(mapOf(0 to 10_000L, 1 to 12_000L), SungTiming.linesMs(unspacedPair, listOf(heard(8_000, heardPair)), 100_000))
        // A weak spaced line (1.4) and a weak unspaced line (~1.067, sum ~2.467 < 2.8) do not exempt each other in either order.
        val spacedFirst = listOf("River oh my it", "えお") + riverFillers + jaFillers
        val heardSpacedFirst = heardAs(10_000, spacedFirst[0], "rivar ah me id") + listOf("えお" to 12_000L + SungTiming.HEARD_LATE_MS)
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(spacedFirst, listOf(heard(8_000, heardSpacedFirst)), 100_000))
        val unspacedFirst = listOf("えお", "River oh my it") + riverFillers + jaFillers
        val heardUnspacedFirst = listOf("えお" to 10_000L + SungTiming.HEARD_LATE_MS) + heardAs(12_000, unspacedFirst[1], "rivar ah me id")
        assertEquals(emptyMap<Int, Long>(), SungTiming.linesMs(unspacedFirst, listOf(heard(8_000, heardUnspacedFirst)), 100_000))
    }

    @Test
    fun hybridAlignmentRefinesAgreedUnspacedLinesAndGuardsBoundaries() {
        val jp = listOf("朝の光", "さくらのはなびら", "青空に光る星", "夕暮れの風")
        val calls = mutableListOf<Triple<String?, List<String>, Long>>()
        val aligner = LineAligner { language, requested, durationMs ->
            calls += Triple(language, requested, durationMs)
            when (requested.size) {
                2 -> listOf(4_000L..8_000L, 10_000L..14_000L)
                4 -> listOf(500L..3_000L, 4_400L..8_200L, 10_800L..14_200L, 16_000L..19_000L)
                else -> error("unexpected span $requested")
            }
        }
        val window = AlignmentWindow("ja", jp, mapOf(1 to 14_000L, 2 to 20_000L), 10_000L, 30_000L)
        // Average of (4000, 4400) minus 300 = 3900 -> 13900; average of (10000, 10800) minus 300 = 10100 -> 20100.
        assertEquals(mapOf(1 to 13_900L, 2 to 20_100L), SungTiming.alignWindow(window, aligner))
        assertEquals(listOf(Triple("ja", jp.subList(1, 3), 20_000L), Triple("ja", jp, 20_000L)), calls)

        // When the window already spans all lines, padding adds nothing and aligner runs once.
        calls.clear()
        val full = AlignmentWindow("ja", jp.take(2), mapOf(0 to 14_000L, 1 to 20_000L), 10_000L, 30_000L)
        assertEquals(mapOf(0 to 13_700L, 1 to 19_700L), SungTiming.alignWindow(full, aligner))
        assertEquals(1, calls.size)

        // Exact boundary checks: edge 1000..19000, end <= 19500, agreement <= 1000, duration >= 200,
        // and placed lines right on window boundaries (line 0 at fromMs - 1000, lastIndex at toMs).
        val exactEdge = LineAligner { _, requested, _ ->
            if (requested.size == 1) listOf(1_000L..1_200L) else listOf(2_000L..19_500L, 2_000L..2_200L, 19_000L..19_500L).take(requested.size)
        }
        val oneLine = AlignmentWindow("ja", listOf("朝の光", "さくら", "夕暮れ"), mapOf(1 to 12_000L), 10_000L, 30_000L)
        // span0=[1] gives 1000..1200, span1=[0,1,2] gives index 1 = 2000..2200 -> diff 1000 (allowed), avg start 1500, avg end 1700 (dur 200 allowed).
        assertEquals(mapOf(1 to 11_200L), SungTiming.alignWindow(oneLine, exactEdge))
        val upperEdge = LineAligner { _, requested, _ -> List(requested.size) { 19_000L..19_500L } }
        assertEquals(mapOf(1 to 28_700L), SungTiming.alignWindow(oneLine, upperEdge))
        // Zero-duration span (span.first == span.last) in one pass is accepted when the paired pass brings mean duration >= 200 ms.
        val zeroSpan = LineAligner { _, requested, _ ->
            if (requested.size == 1) listOf(5_000L..5_000L) else listOf(1_000L..2_000L, 5_000L..5_400L, 18_000L..19_000L)
        }
        assertEquals(mapOf(1 to 14_700L), SungTiming.alignWindow(oneLine, zeroSpan))
        val edgePlaced = AlignmentWindow("ja", jp, mapOf(0 to 9_000L, 3 to 30_000L), 10_000L, 30_000L)
        val edgeCalls = mutableListOf<List<String>>()
        val edgeResult = SungTiming.alignWindow(edgePlaced, LineAligner { _, req, _ -> edgeCalls += req; List(req.size) { 5_000L..6_000L } })
        assertEquals(mapOf(0 to 14_700L, 3 to 14_700L), edgeResult)
        assertEquals(listOf(jp), edgeCalls)

        // Reject: non-positive duration (without calling aligner), spaced-only lines, out-of-window placements, null/mismatched aligner results (short-circuiting span1).
        calls.clear()
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window.copy(placed = mapOf(1 to 10_000L), toMs = window.fromMs, audioDurationMs = 0L), aligner))
        assertEquals(emptyList<Triple<String?, List<String>, Long>>(), calls)
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window.copy(lines = listOf("Hello", "World", "Again", "Now")), aligner))
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window.copy(placed = mapOf(-1 to 15_000L, 1 to 8_999L, 2 to 30_001L, 4 to 15_000L)), aligner))
        var failCalls = 0
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window, LineAligner { _, _, _ -> failCalls++; null }))
        assertEquals(1, failCalls)
        failCalls = 0
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window, LineAligner { _, _, _ -> failCalls++; emptyList() }))
        assertEquals(1, failCalls)
        var secondFail = 0
        assertEquals(emptyMap<Int, Long>(), SungTiming.alignWindow(window, LineAligner { _, req, _ -> if (secondFail++ == 0) List(req.size) { 5_000L..6_000L } else null }))

        // Reject: start < 1000, start > 19000, end < start (e.g. failed -1), end > 19500, disagreement > 1000, duration < 200, or line past MAX_LINES=14 cap.
        val badCases = listOf(
            (999L..5_000L) to (1_000L..5_000L),
            (1_000L..5_000L) to (999L..5_000L),
            (19_001L..19_400L) to (19_000L..19_400L),
            (5_000L..-1L) to (5_000L..12_000L),
            (5_000L..12_000L) to (5_000L..-1L),
            (5_000L..19_501L) to (5_000L..19_000L),
            (5_000L..19_000L) to (5_000L..19_501L),
            (5_000L..6_000L) to (6_001L..7_000L),
            (5_000L..5_199L) to (5_000L..5_199L),
        )
        for ((firstSpan, secondSpan) in badCases) {
            val bad = LineAligner { _, req, _ ->
                if (req.size == 1) listOf(firstSpan) else listOf(1_000L..2_000L, secondSpan, 18_000L..19_000L)
            }
            assertEquals("$firstSpan vs $secondSpan", emptyMap<Int, Long>(), SungTiming.alignWindow(oneLine, bad))
        }

        // Variable playback speed passes wall-clock audio duration to DTW and scales audio offsets to song time.
        val speedCalls = mutableListOf<Long>()
        val speedAligner = LineAligner { _, req, durationMs ->
            speedCalls += durationMs
            List(req.size) { 10_000L..12_000L }
        }
        val fast = AlignmentWindow("ja", jp.take(2), mapOf(0 to 25_000L), fromMs = 10_000L, toMs = 50_000L, audioDurationMs = 20_000L, speed = 2f)
        assertEquals(mapOf(0 to 29_400L), SungTiming.alignWindow(fast, speedAligner))
        val slow = AlignmentWindow("ja", jp.take(2), mapOf(0 to 15_000L), fromMs = 10_000L, toMs = 20_000L, audioDurationMs = 20_000L, speed = 0.5f)
        assertEquals(mapOf(0 to 14_850L), SungTiming.alignWindow(slow, speedAligner))
        assertEquals(listOf(20_000L, 20_000L, 20_000L, 20_000L), speedCalls)
        // Span cap at 14 lines: line 15 is outside span0 (0..13), and line 14 is in span0 (1..14) but outside padded span1 (0..13).
        val many = List(16) { "さくら${'あ' + it}" }
        val capped = AlignmentWindow("ja", many, mapOf(0 to 12_000L, 15 to 25_000L), 10_000L, 30_000L)
        val capCalls = mutableListOf<Int>()
        val capAligner = LineAligner { _, req, _ -> capCalls += req.size; List(req.size) { 5_000L..6_000L } }
        assertEquals(mapOf(0 to 14_700L), SungTiming.alignWindow(capped, capAligner))
        assertEquals(listOf(14), capCalls)
        val shiftedCap = AlignmentWindow("ja", many, mapOf(1 to 12_000L, 14 to 25_000L), 10_000L, 30_000L)
        capCalls.clear()
        assertEquals(mapOf(1 to 14_700L), SungTiming.alignWindow(shiftedCap, capAligner))
        assertEquals(listOf(14, 14), capCalls)
    }

    @Test
    fun alignedStretchStartsRefineLinesPreferringCenteredObservationsAndPreservingOrder() {
        val jp = listOf("さくらのはなびら", "青空に光る星", "夕暮れの風吹く")
        val w0 = jp[0] to 14_000L + SungTiming.HEARD_LATE_MS
        val w1 = jp[1] to 18_000L + SungTiming.HEARD_LATE_MS
        val w2 = jp[2] to 22_000L + SungTiming.HEARD_LATE_MS
        // Stretch 1 puts line 1 near start edge (margin 7.2s), stretch 2 near end edge (margin 2s), stretch 3 centered (margin 9.8s) -> picks stretch 3.
        val edge = HeardStretch(10_000L, 30_000L, listOf(w0, w1, w2), aligned = mapOf(1 to 17_200L))
        val endEdge = HeardStretch(0L, 20_000L, listOf(w0, w1), aligned = mapOf(1 to 18_000L))
        val centered = HeardStretch(8_000L, 28_000L, listOf(w0, w1, w2), aligned = mapOf(1 to 17_800L))
        assertEquals(mapOf(0 to 14_000L, 1 to 17_800L, 2 to 22_000L), SungTiming.linesMs(jp, listOf(edge, endEdge, centered), 60_000L))

        // Shifts over 4000 ms are rejected; shifts of exactly 4000 ms are kept if ordered.
        val tooFar = HeardStretch(10_000L, 30_000L, listOf(w0, w1, w2), aligned = mapOf(0 to 9_999L, 2 to 26_001L))
        assertEquals(mapOf(0 to 14_000L, 1 to 18_000L, 2 to 22_000L), SungTiming.linesMs(jp, listOf(tooFar), 60_000L))
        val exactMax = HeardStretch(10_000L, 30_000L, listOf(w0, w1, w2), aligned = mapOf(0 to 10_000L, 2 to 26_000L))
        assertEquals(mapOf(0 to 10_000L, 1 to 18_000L, 2 to 26_000L), SungTiming.linesMs(jp, listOf(exactMax), 60_000L))

        // Monotone guard: crossing the previous or next line (within max shift) reverts to base; matching a neighbor is allowed.
        val close = listOf(jp[0] to 15_000L + SungTiming.HEARD_LATE_MS, w1, jp[2] to 21_000L + SungTiming.HEARD_LATE_MS)
        val crossPrev = HeardStretch(10_000L, 30_000L, close, aligned = mapOf(1 to 14_999L))
        assertEquals(mapOf(0 to 15_000L, 1 to 18_000L, 2 to 21_000L), SungTiming.linesMs(jp, listOf(crossPrev), 60_000L))
        val touchPrev = HeardStretch(10_000L, 30_000L, close, aligned = mapOf(1 to 15_000L))
        assertEquals(mapOf(0 to 15_000L, 1 to 15_000L, 2 to 21_000L), SungTiming.linesMs(jp, listOf(touchPrev), 60_000L))
        val crossNext = HeardStretch(10_000L, 30_000L, close, aligned = mapOf(1 to 21_001L))
        assertEquals(mapOf(0 to 15_000L, 1 to 18_000L, 2 to 21_000L), SungTiming.linesMs(jp, listOf(crossNext), 60_000L))
        val touchNext = HeardStretch(10_000L, 30_000L, close, aligned = mapOf(1 to 21_000L))
        assertEquals(mapOf(0 to 15_000L, 1 to 21_000L, 2 to 21_000L), SungTiming.linesMs(jp, listOf(touchNext), 60_000L))

        // Cascading monotone revert: reverting line 1 to base (12_000) exposes line 0 (13_500 > 12_000), so a second pass reverts line 0 too.
        val cascadeBase = listOf(
            jp[0] to 10_000L + SungTiming.HEARD_LATE_MS,
            jp[1] to 12_000L + SungTiming.HEARD_LATE_MS,
            jp[2] to 14_000L + SungTiming.HEARD_LATE_MS,
        )
        val cascade = HeardStretch(8_000L, 28_000L, cascadeBase, aligned = mapOf(0 to 13_500L, 1 to 15_000L, 2 to 14_000L))
        assertEquals(mapOf(0 to 10_000L, 1 to 12_000L, 2 to 14_000L), SungTiming.linesMs(jp, listOf(cascade), 60_000L))
    }
}

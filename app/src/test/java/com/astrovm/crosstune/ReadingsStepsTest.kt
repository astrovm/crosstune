package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Readings that walk a line, its words or its kana a step at a time. A step that stops moving on reads the same place
 * again forever, so each case here has a time limit and fails rather than hangs.
 */
@RunWith(RobolectricTestRunner::class)
class ReadingsStepsTest {
    @Test(timeout = 10_000)
    fun aSmallTsuDoublesTheSoundAfterItButNotALongMark() {
        assertEquals("kitte", Readings.romaji("きって"))
        assertEquals("matcha", Readings.romaji("まっちゃ"))
        assertEquals("ata", Readings.romaji("あっーーた"))
    }

    @Test(timeout = 10_000)
    fun aFixReachesEachPlaceItsKanjiStandAndAreReadAlike() {
        val read = Readings.of(listOf("本当に本当"), Script.JAPANESE)
        val fixed = Readings.corrected(read, listOf(ReadingFix(0, "本当", "ほんと", Reader.SUNG))).single()
        assertEquals(listOf("ほんと", "ほんと"), fixed.parts.filter { it.text == "本当" }.map { it.reading })
    }

    @Test(timeout = 10_000)
    fun aDrawnOutAdjectiveTakesTheParticlesAfterIt() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" }
        assertEquals("すげえ=すごい|んだ=ん", words("すげえんだ"))
        assertEquals("まじ=まじ|うざい=うざい|よ=よ", words("まじうざいよ"))
        assertEquals("ボタン=ボタン|を=を|おせえよ=おせる|な=な", words("ボタンをおせえよな"))
    }

    @Test(timeout = 10_000)
    fun aVerbsVoicedTariInKanaIsFoundHoweverManyPiecesItIsSplitInto() {
        val lookups = listOf("とんだり", "すんだり", "しんだり", "かんだり", "のんだり", "えらんだり", "ころんだり")
            .map { Readings.words(it, Script.JAPANESE).first().lookup }
        assertEquals(listOf("とぶ", "すむ", "しぬ", "かむ", "のむ", "えらぶ", "ころぶ"), lookups)
        assertEquals(listOf("とぶ", "はねる"), Readings.words("とんだりはねたり", Script.JAPANESE).map { it.lookup })
    }
}

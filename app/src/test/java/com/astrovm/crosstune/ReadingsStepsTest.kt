package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * Readings that walk a line, its words or its kana a step at a time. A step that stops moving on reads the same place
 * again forever. These run with no Robolectric runner, whose time limit only interrupts a test, so the limit here
 * fails a case that loops in seconds rather than at the mutation run's far longer one.
 */
class ReadingsStepsTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(10)

    @Test
    fun aSmallTsuDoublesTheSoundAfterItButNotALongMark() {
        assertEquals("kitte", Readings.romaji("きって"))
        assertEquals("matcha", Readings.romaji("まっちゃ"))
        assertEquals("ata", Readings.romaji("あっーーた"))
    }

    @Test
    fun aFixReachesEachPlaceItsKanjiStandAndAreReadAlike() {
        val read = Readings.of(listOf("本当に本当"), Script.JAPANESE)
        val fixed = Readings.corrected(read, listOf(ReadingFix(0, "本当", "ほんと", Reader.SUNG))).single()
        assertEquals(listOf("ほんと", "ほんと"), fixed.parts.filter { it.text == "本当" }.map { it.reading })
    }

    @Test
    fun aDrawnOutAdjectiveTakesTheParticlesAfterIt() {
        fun words(line: String) = Readings.words(line, Script.JAPANESE).joinToString("|") { "${it.text}=${it.lookup}" }
        assertEquals("すげえ=すごい|んだ=ん", words("すげえんだ"))
        assertEquals("まじ=まじ|うざい=うざい|よ=よ", words("まじうざいよ"))
        assertEquals("ボタン=ボタン|を=を|おせえよ=おせる|な=な", words("ボタンをおせえよな"))
    }

    @Test
    fun aVerbsVoicedTariInKanaIsFoundHoweverManyPiecesItIsSplitInto() {
        val lookups = listOf("とんだり", "すんだり", "しんだり", "かんだり", "のんだり", "えらんだり", "ころんだり")
            .map { Readings.words(it, Script.JAPANESE).first().lookup }
        assertEquals(listOf("とぶ", "すむ", "しぬ", "かむ", "のむ", "えらぶ", "ころぶ"), lookups)
        assertEquals(listOf("とぶ", "はねる"), Readings.words("とんだりはねたり", Script.JAPANESE).map { it.lookup })
        // The first stem tried takes in the kana を before the verb too, so the stem has to shrink to find のむ.
        assertEquals(listOf("水", "を", "のむ"), Readings.words("水をのんだり", Script.JAPANESE).map { it.lookup })
    }
}

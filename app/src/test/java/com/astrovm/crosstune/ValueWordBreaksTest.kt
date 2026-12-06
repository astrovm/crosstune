package com.astrovm.crosstune

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Custom Settings values on the oldest and newest Android versions that need word joiners. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 32])
class ValueWordBreaksTest {
    @Test
    fun aJoinerDoesNotSplitKanaFromItsCombiningDakuten() {
        val cluster = "カ\u3099"
        val drawn = joinValueWords("${cluster}ナ")
        assertTrue(drawn, drawn.startsWith(cluster))
    }

    @Test
    fun aJoinerDoesNotSplitHanFromItsVariationSelector() {
        val cluster = "葛\uDB40\uDD00"
        val drawn = joinValueWords("${cluster}飾")
        assertTrue(drawn, drawn.startsWith(cluster))
    }

    @Test
    @Config(sdk = [26, 32, 36])
    fun theSizeSearchAllowsABreakBetweenADateAndAName() {
        for (value in listOf("202412東京ラジオ", "202412新年歌单")) {
            assertTrue(value, endsAtWords(value, listOf(6)))
        }
    }

    @Test
    fun theLayoutLeavesTheBreakBetweenADateAndAName() {
        for (name in listOf("東京ラジオ", "新年歌单")) {
            val layout = joinValueWords("202412$name")
            assertNotEquals(layout, WORD_JOINER, layout[6])
        }
    }

    @Test
    @Config(sdk = [26, 32, 36])
    fun genuineCountersStayWithTheirNumbers() {
        for ((number, counter) in listOf("150" to "個", "4" to "张", "4" to "張", "3" to "本", "2026" to "年", "2" to "首")) {
            val value = number + counter
            assertFalse(value, endsAtWords(value, listOf(number.length)))
            val layout = joinValueWords(value)
            assertTrue(layout, layout.startsWith("$number${WORD_JOINER}$counter"))
        }
    }

    @Test
    fun theSizeSearchAllowsBreaksAfterSeparators() {
        for ((prefix, suffix) in separators) {
            assertTrue(prefix + suffix, endsAtWords(prefix + suffix, listOf(prefix.length)))
        }
    }

    @Test
    fun theLayoutLeavesBreaksAfterSeparators() {
        for ((prefix, suffix) in separators) {
            val layout = joinValueWords(prefix + suffix)
            assertNotEquals(layout, WORD_JOINER, layout[layout.indexOf(suffix.first()) - 1])
        }
    }

    @Test
    fun aParticleStillStaysWithTheLetterOrDigitBeforeIt() {
        for (prefix in listOf("東京", "4")) {
            val value = "${prefix}かな"
            assertFalse(value, endsAtWords(value, listOf(prefix.length)))
            val layout = joinValueWords(value)
            assertTrue(layout, layout.contains("${WORD_JOINER}か"))
        }
    }

    @Test
    fun theSizeSearchKeepsAParticleWithTheMarkedLetterBeforeIt() {
        val allowed = markedLetters.filter { endsAtWords("${it}かな", listOf(it.length)) }
        assertTrue("A line can end before かな after $allowed", allowed.isEmpty())
    }

    @Test
    fun theLayoutKeepsAParticleWithTheMarkedLetterBeforeIt() {
        val unjoined = markedLetters.filter {
            val drawn = joinValueWords("${it}かな")
            "${WORD_JOINER}か" !in drawn
        }
        assertTrue("かな is not joined to $unjoined", unjoined.isEmpty())
    }

    private val markedLetters = listOf("カ\u3099", "葛\uDB40\uDD00", "東京\uFE00")

    private val separators = listOf(
        "東京、" to "かな",
        "音楽🎵" to "かな",
        "東京/" to "かな",
        "東京/" to "ッ",
        "東京/" to "ー",
        "東京 " to "かな"
    )
}

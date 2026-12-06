package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The oldest Android Crosstune runs on and the one the other tests run on, as each has its own ICU.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class IconLetterTest {

    @Test
    fun aLetterKeepsTheMarksWrittenAfterIt() {
        assertEquals("ガ", iconLetter("ガかな"))
        // In capitals, the mark stays on the letter: É, not E.
        assertEquals("É", iconLetter("école"))
    }

    @Test
    fun anEmojiMadeOfSeveralStaysWhole() {
        val argentina = "🇦🇷"
        assertEquals(argentina, iconLetter("$argentina radio"))
        val family = "👨‍👩‍👧"
        assertEquals(family, iconLetter("${family}tunes"))
        val wave = "👋🏽"
        assertEquals(wave, iconLetter("${wave}hi"))
    }

    @Test
    fun aPlainNameGivesItsFirstLetterInCapitals() {
        assertEquals("M", iconLetter("my player"))
        assertEquals("", iconLetter(""))
    }
}

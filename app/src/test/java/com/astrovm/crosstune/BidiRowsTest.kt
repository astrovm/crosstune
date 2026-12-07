package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Test

/** A line's pieces put in rows, and each row in the order the bidi algorithm reads it, as one Text of the line would show them. */
class BidiRowsTest {

    @Test
    fun aWordInArabicOrHebrewCutLetterByLetterIsPutBackTogether() {
        assertEquals(listOf("تحت ", "夜"), wordsWhole(listOf("ت", "ح", "ت ", "夜")))
        assertEquals(listOf("שלום ", "עולם"), wordsWhole(listOf("ש", "ל", "ו", "ם ", "ע", "ו", "ל", "ם")))
        // Not across a space, nor onto or from a letter that reads left to right.
        assertEquals(listOf("夜", "ت", "a"), wordsWhole(listOf("夜", "ت", "a")))
        // A vowel sign stays with its letter, and the next letter with it.
        assertEquals(listOf("بَت"), wordsWhole(listOf("ب", "َ", "ت")))
        // An accent too, with any letter, but not on its own after a space.
        assertEquals(listOf("é", " ", "́"), wordsWhole(listOf("e", "́", " ", "́")))
        assertEquals(emptyList<String>(), wordsWhole(emptyList()))
    }
}

package com.astrovm.crosstune

import androidx.annotation.VisibleForTesting
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import kotlin.concurrent.getOrSet

/**
 * [text] read as NFKC reads each of its characters alone, where that is one letter: a wide "ｆｅａｔ．" as "feat.", "（" as
 * "(", a wide space as a space, and a styled "𝐟𝐞𝐚𝐭", two letters in [text] each, as "feat" (Issues #1430 and #1472). A
 * character NFKC reads as more, as "™", stays as it is. A guest or a name found in [read] is cut or split from [text] as
 * written, through where each of [read]'s letters came from, so never inside one of [text]'s characters.
 */
internal class NarrowText(val text: String) {
    /** The reading: [text] itself, when NFKC leaves it as it is. */
    val read: String

    /** Where in [text] the letter at each place of [read] was read from, then [text]'s length; none where [read] is [text]. */
    private val starts: IntArray?

    init {
        if (Normalizer.isNormalized(text, Normalizer.Form.NFKC)) {
            read = text
            starts = null
        } else {
            val letters = StringBuilder(text.length)
            val from = IntArray(text.length + 1)
            var at = 0
            while (at < text.length) {
                val end = at + Character.charCount(text.codePointAt(at))
                val narrow = Normalizer.normalize(text.substring(at, end), Normalizer.Form.NFKC)
                // One letter, "f" for "𝐟", or else the character's own, each from where it is.
                val reading = if (narrow.length == 1) narrow else text.substring(at, end)
                reading.forEachIndexed { index, letter ->
                    from[letters.length] = at + index
                    letters.append(letter)
                }
                at = end
            }
            from[letters.length] = text.length
            read = letters.toString()
            starts = from
        }
    }

    /** Where in [text] the letter at [place] in [read] starts: [text]'s length for [read]'s. */
    fun start(place: Int) = starts?.get(place) ?: place

    /**
     * Whether the place [place] in [read] is between two of [text]'s characters as a person sees them, so a cut or a
     * split there leaves no mark apart from its letter: an "&" with an accent on it is no "&", and a guest's ")" with one
     * closes no guest. A line break is no mark: between "\r" and "\n", which go as one, a title is cut as main cut it.
     */
    fun breaksAt(place: Int): Boolean {
        val at = start(place)
        if (at == 0 || at == text.length) return true
        val before = text[at - 1]
        // Most names are letters and spaces that never join: nothing below U+0300 joins the character before it, and
        // nothing below U+0600 joins the one after it, so there the answer needs no BreakIterator.
        if (text[at] < FIRST_JOINING_AFTER && before < FIRST_JOINING_BEFORE) return true
        return CLUSTERS.getOrSet(::Clusters).of(text).isBoundary(at) || before == '\r'
    }

    /** Where a name's characters as a person sees them start: a letter with its marks, "é", or emoji joined as one. */
    private class Clusters {
        private val breaks = newClusters()
        private var told: String? = null

        /** Those of [text], told only when another was read since: the JDK reads all of it each time, so a long list took time squared. */
        fun of(text: String): BreakIterator {
            if (text != told) breaks.setText(text)
            told = text
            return breaks
        }
    }

    private companion object {
        /** A thread's one BreakIterator, as Android makes each by copying ICU's rules for it. */
        @JvmField val CLUSTERS = ThreadLocal<Clusters>()

        /** U+0300, the first combining mark: no character before it joins the one before it. */
        const val FIRST_JOINING_AFTER = '\u0300'

        /** U+0600, the first character that joins the one after it, an Arabic number sign. */
        const val FIRST_JOINING_BEFORE = '\u0600'
    }

    /** What [cut], made on [read] or a copy as long, kept, as [text] writes it. */
    fun kept(cut: CutTitle): String = buildString { for (place in 0 until cut.end) if (cut.isKept(place)) append(text, start(place), start(place + 1)) }
}

/** Makes a thread's one BreakIterator for [NarrowText]: tests count how many are made. */
@VisibleForTesting
internal var newClusters: () -> BreakIterator = { BreakIterator.getCharacterInstance(Locale.ROOT) }

package com.astrovm.crosstune

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What counts as something to read before a title's "…", by the phone's own ICU (Issue #1491). */
@RunWith(RobolectricTestRunner::class)
class ReadableTest {

    @Test
    fun lettersDigitsSymbolsEmojiAndPunctuationAreSomethingToRead() {
        for (text in listOf("I", "é", "é", "7", "♪", "🎵", "👍🏽", "(", "﷽", "아", "́I")) {
            assertTrue("$text is something to read", text.readable())
        }
    }

    /** One of each kind that isn't, so none of them is let through on its own. */
    @Test
    fun marksSpacesAndFormatOrControlCharactersAloneAreNot() {
        val nothing = mapOf(
            "a combining accent" to "́",
            "an enclosing circle" to "⃝",
            "a spacing mark" to "ः",
            "a space" to " ",
            "a no-break space" to " ",
            "a line separator" to " ",
            "a paragraph separator" to " ",
            "a zero-width joiner" to "‍",
            "a tab" to "\t",
            "nothing" to "",
            "marks and spaces together" to "́ ‍"
        )
        for ((name, text) in nothing) assertFalse("$name is nothing to read", text.readable())
    }
}

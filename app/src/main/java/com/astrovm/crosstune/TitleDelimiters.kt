package com.astrovm.crosstune

/** Delimiters used to read titles. The positions of opens and closes correspond. */
internal object TitleDelimiters {
    const val OPENS = "([【「〔（［"
    const val CLOSES = ")]】」〕）］"
    const val DASHES = "-–—"

    // These older readers intentionally recognize only the ASCII brackets and first two dashes.
    internal val tagOpens = OPENS.take(2)
    internal val tagCloses = CLOSES.take(2)
    internal val tagDashes = DASHES.take(2)

    // The guest reader has already narrowed （） and ［］ where they open and close a guest.
    internal val guestOpens = tagOpens + "【〔"
    internal val guestCloses = tagCloses + "】〕"

    /**
     * The brackets a version, an edition or a guest is written in after a song's name: "Song (Live)", "Song（Live）",
     * "Song【Remix】", "Song〔Live〕". Not 「」, which Japanese quotes a name in, inside a name: "曲「カバー」" is no cover.
     */
    internal val versionOpens = OPENS.filterIndexed { at, _ -> at != QUOTE }
    internal val versionCloses = CLOSES.filterIndexed { at, _ -> at != QUOTE }
    internal val versionBrackets = versionOpens + versionCloses
    private const val QUOTE = 3

    /** A dash that sets a tag apart however it's spaced, "Song—Live": an em dash never joins two words, as a hyphen does. */
    const val EM_DASH = '—'

    /** What each version bracket is written as for a pattern that reads ASCII ones: "（" as "(", "【" as "[". */
    private const val ASCII_OPENS = "([[((["
    private const val ASCII_CLOSES = ")]]))]"

    /** [text] with each version bracket written as an ASCII one, letter for letter, so a pattern of ASCII ones reads them. */
    fun asciiBrackets(text: CharSequence): String = buildString(text.length) { for (letter in text) append(asciiBracket(letter)) }

    /** [letter], or the ASCII bracket it's written as, if it's a version bracket. */
    fun asciiBracket(letter: Char): Char {
        val open = versionOpens.indexOf(letter)
        if (open >= 0) return ASCII_OPENS[open]
        val close = versionCloses.indexOf(letter)
        return if (close >= 0) ASCII_CLOSES[close] else letter
    }

    // NFKC folds the last two pairs into the first two before recording marks are read.
    internal val normalizedOpens = OPENS.take(5)
    internal val normalizedCloses = CLOSES.take(5)

    /** In "Thunderstruck (Live - 1991)" the dash is part of the tag. "1991)" is not another song name. */
    fun insideVersionBrackets(left: String, right: String): Boolean = versionOpens.indices.any { index ->
        val open = versionOpens[index]
        val close = versionCloses[index]
        open in left && close in right && left.count { it == open } > left.count { it == close }
    }

    fun regexClass(chars: String) = chars.map { if (it in "[]-\\") "\\$it" else it.toString() }.joinToString("")
}

package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * No title reads worse than on main: each of [TitleFuzz]'s titles is read here and compared with main's readings,
 * made by `scripts/titlefuzz/baseline.py`. A reading that differs is one of [BETTER], with why it's better, or the
 * test fails. Every difference is written to `build/titles-differences.tsv` to look at. The unit tests read one title
 * in [Fuzz.SAMPLED], as all of them take a minute: all of them with `-PfuzzFull`, as CI's growth-fuzz job runs it.
 */
class TitlesAgainstMainTest {
    @Test
    fun noTitleReadsWorseThanOnMain() {
        val count = Fuzz.count(TitleFuzz.COUNT, FEW)
        // The heading, the titles read, and one more while some are left out.
        val lines = GZIPInputStream(File(BASELINE).inputStream()).bufferedReader().useLines { it.take(count + 2).toList() }
        // Main read them on a phone's engine, ICU, as the app reads titles: the JVM reads spaces and case otherwise.
        assertEquals(lines.first(), true, lines.first().startsWith("# ") && ", Android " in lines.first())
        assertEquals(if (count < TitleFuzz.COUNT) count + 2 else count + 1, lines.size)
        val worse = mutableListOf<String>()
        val better = sortedMapOf<String, Int>()
        val differences = StringBuilder()
        // Under mutation testing's [FEW], each of them.
        val every = if (count < TitleFuzz.COUNT) 1 else Fuzz.every
        var read = 0
        TitleFuzz.titles().take(count).zip(lines.drop(1).asSequence()).filterIndexed { at, _ -> at % every == 0 }.forEach { (title, line) ->
            read++
            val parts = line.split(TitleFuzz.VARIANT)
            val variants = TitleFuzz.variants(title)
            assertEquals(title.text, variants.map { it.first }, parts.drop(1).chunked(2).map { it.first() })
            val main = read(title, parts.first())
            val mainVariants = variants.zip(parts.drop(1).chunked(2)) { (name, variant), (_, readings) -> name to read(variant, readings) }.toMap()
            val here = TitleFuzz.readings(title)
            TitleFuzz.FIELDS.forEachIndexed { at, field ->
                if (here[at] == main.whole[at]) return@forEachIndexed
                val reading = Reading(title, field, here, main, mainVariants)
                val why = BETTER.firstOrNull { field in it.fields && it.applies(reading) }
                val shown = listOf(field, why?.name ?: "WORSE", title.text, title.channel, title.artist, "${here[at]}", "${main.whole[at]}")
                differences.append(shown.joinToString("\t") { it.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") }).append('\n')
                if (why == null) worse += shown.joinToString(" | ") { it.replace("\n", "\\n").replace("\r", "\\r") } else better.merge(why.name, 1, Int::plus)
            }
        }
        assertEquals((count + every - 1) / every, read)
        File("build/titles-differences.tsv").writeText(differences.toString())
        println("Better than main: $better")
        assertEquals("${worse.size} titles read worse than on main", emptyList<String>(), worse.take(SHOWN))
    }

    /** Main's readings of [title] and of its cuts, from its part of a baseline line. */
    private fun read(title: TitleFuzz.Title, part: String): Readings {
        val cuts = TitleFuzz.cuts(title)
        val readings = part.split(TitleFuzz.CUT)
        assertEquals(title.text, cuts.size, readings.size - 1)
        return Readings(TitleFuzz.readingsIn(title, readings.first()), cuts.zip(readings.drop(1)) { cut, line -> TitleFuzz.readingsIn(cut, line) })
    }

    @Test
    fun aTitleIsCutAtEachLineAfterItsSong() {
        fun cuts(text: String) = TitleFuzz.cuts(TitleFuzz.Title(text, "", "")).map { it.text }
        assertEquals(listOf("YOASOBI「アイドル」 MV", "YOASOBI「アイドル」 MV\nOfficial"), cuts("YOASOBI「アイドル」 MV\nOfficial\nVideo"))
        // After the first one with something in it, on any line, and at the first of the line breaks between two lines.
        assertEquals(listOf("A 「」 \n 『x』"), cuts("A 「」 \n 『x』\r\n\nB"))
        // None for one that doesn't close, nor for one with no line after it.
        listOf("A「x\nB", "A「x」 B").forEach { assertEquals(emptyList<String>(), cuts(it)) }
    }

    @Test
    fun nestedTagsAreTagsInTagsEachClosedByItsOwnKind() {
        assertEquals(true, nested("Song (Live [2019])", "(["))
        listOf("Song (Live) [2019]", "Song (Live [2019)]", "Song ((Live)", "Song (Live))").forEach { assertEquals(false, nested(it, "([")) }
    }

    @Test
    fun aTitleIsWrittenWithAMarkForItsTagsInTagsAndWithoutABlankSong() {
        fun variants(text: String) = TitleFuzz.variants(TitleFuzz.Title(text, "", "")).map { (name, title) -> name to title.text }
        assertEquals(
            listOf(
                "flat ([" to "Song (Live ¦2019 ¦x¦¦)", "flat ([【" to "Song (Live ¦2019 ¦x¦¦)", "flat （(" to "Song (Live [2019 ¦x¦])",
                "flat ([（【「『［" to "Song (Live ¦2019 ¦x¦¦)",
            ),
            variants("Song (Live [2019 (x)])"),
        )
        // Only by the brackets that hold one another, and one that doesn't close in order makes none.
        assertEquals(listOf("flat （(" to "Song（歌：A¦B¦）", "flat ([（【「『［" to "Song（歌：A¦B¦）"), variants("Song（歌：A（B））"))
        assertEquals(emptyList<Pair<String, String>>(), variants("Song (Live [2019)]"))
        // The song main read, again while it has only spaces: past an empty one, and on a line only spaces start.
        assertEquals(listOf("blank" to "A『x』"), variants("A「 \u3000」『 』『x』"))
        assertEquals(listOf("blank" to "A「」『x』"), variants("A「」「 」『x』"))
        assertEquals(listOf("blank" to "A\n 『x』"), variants("A\n「 」 『x』"))
        assertEquals(listOf("blank" to "A\u0085"), variants("A\u0085「 」"))
        // Main cut a video's tags first, so it may have reached the first on any line, after them.
        assertEquals(listOf("blank past tags" to "（,）\u0085[Letra]   - 「?」"), variants("（,）\u0085[Letra]  「\u00A0」 - 「?」"))
        assertEquals(listOf("blank past tags" to "A\nB"), variants("A\nB「 」"))
        // Then on as main's pattern reads: none where it's that already, nor a later one main's pattern didn't reach.
        assertEquals(listOf("blank" to "A\n\n"), variants("A「 」\n\n「 」"))
        assertEquals(listOf("blank past tags" to "A\nB\nC『 』"), variants("A\nB「 」\nC『 』"))
        // Not a song with something in it.
        listOf("「『」」", "『 「』」", "「x『 」", "A「」『x』").forEach { assertEquals(emptyList<Pair<String, String>>(), variants(it)) }
    }

    /** Main's readings of a title, [whole], and of the title cut at each of its lines, as [TitleFuzz.cuts] makes them. */
    @Test
    fun keepingARecordingAfterAGuestLeavesTheOriginalBracketAlone() {
        val rule = BETTER.single { it.name == "a recording after a guest stays" }
        val prefix = "👍🏽\u2007［"
        val suffix = "\u1680 – \n\nArtistの曲、歌詞、ミュージックビデオ \u000B in the style of Q :  \u3000\u0085Original\u000BAcoustic Cover"
        val title = "$prefix\u0085feat. X\u00A0〈2〉$suffix"
        assertEquals(prefix + suffix, SongNames.withoutFeaturing(title))
        assertTrue(rule.applies(reading(title, here = prefix + suffix, main = prefix)))
        assertFalse(rule.applies(reading(title, here = prefix, main = prefix)))
        assertFalse(rule.applies(reading(title, here = prefix.dropLast(1) + suffix, main = prefix)))
    }

    @Test
    fun anEditionIsToldByAllOfItsWords() {
        val rule = BETTER.single { it.name == "an edition after a dash is told by all of its words" }
        fun applies(title: String, here: String, main: String) = rule.applies(reading(title, here = here, main = main, field = "youtubeVideo"))
        fun name(song: String, artist: String) = "$song${TitleFuzz.PART}$artist"
        for (edition in listOf("Remaster2 HQ", "Mono (Lyrics)", "Stereo ft. X", "Original [ft. X] Stereo", "2011 Remaster - Demo")) {
            assertTrue(edition, applies("Song - $edition", name("Song - $edition", "Band"), name(edition, "Song")))
            assertFalse(edition, applies("Song - $edition", name(edition, "Song"), name("Song - $edition", "Band")))
        }
        for (song in listOf("Stereo Love", "Mono No Aware (Remaster)")) {
            assertTrue(song, applies("Band - $song", name(song, "Band"), name("Band - $song", "Label")))
            assertFalse(song, applies("Band - $song", name("Band - $song", "Label"), name(song, "Band")))
        }
        // Nor does it say anything of a dash before other words.
        assertFalse(applies("Band - Song", name("Song", "Band"), name("Band - Song", "Label")))
        assertFalse(applies("Song - HQ", name("Song - HQ", "Band"), name("HQ", "Song")))
    }

    @Test
    fun aSongNamedForItsSoundIsItsOwnChannels() {
        val rule = BETTER.single { it.name == "a song named for its sound is its own channel's" }
        fun applies(title: String, here: String, main: String) = rule.applies(reading(title, here = here, main = main, field = "youtubeVideo"))
        fun name(song: String, artist: String) = "$song${TitleFuzz.PART}$artist"
        for (song in listOf("Stereo", "Mono", "MONO")) {
            assertTrue(song, applies("Band - $song", name(song, "Band"), name("Band - $song", "Band")))
            assertFalse(song, applies("Band - $song", name("Band - $song", "Band"), name(song, "Band")))
            assertFalse(song, applies("Song - $song", name(song, "Song"), name("Song - $song", "Band")))
        }
        assertFalse(applies("Band - Demo", name("Demo", "Band"), name("Band - Demo", "Band")))
    }

    @Test
    fun aRareKanjiIsReadAsTheCommonOne() {
        val rule = BETTER.single { it.name == "a rare kanji is read as any other" }
        fun applies(title: String, here: String) = rule.applies(reading(title, here = here, main = title, field = "youtubeVideo"))
        val song = "Song${TitleFuzz.PART}Band"
        assertTrue(applies("Band - Song 𠮷田 - 曲", song))
        assertFalse(applies("Band - Song 𠮷田 - 曲", "Song 𠮷田 - 曲${TitleFuzz.PART}Band"))
        assertFalse(applies("Band - Song 吉田 - 曲", song))
    }

    @Test
    fun aTakeInWideBracketsEndsAGuestOnlyWhereItsOwnReadingSaysSo() {
        val rule = BETTER.single { it.name == TAKE_ENDS_GUEST }
        assertTrue(rule.applies(reading("Song ft. X（Remix）", here = "Song（Remix）", main = "Song")))
        assertTrue(rule.applies(reading("Song ft. X［Remastered 2011］ - Live", here = "Song［Remastered 2011］ - Live", main = "Song")))
        // The bracket stays as it was written, and main's reading is main's loop's.
        assertFalse(rule.applies(reading("Song ft. X（Remix）", here = "Song(Remix)", main = "Song")))
        assertFalse(rule.applies(reading("Song ft. X（Remix）", here = "Song（Remix）", main = "Other")))
        // Another name is the guest's, and so is one in a bracket.
        assertFalse(rule.applies(reading("Fake Song feat. 나비（NAVi）", here = "Fake Song（NAVi）", main = "Fake Song")))
        assertFalse(rule.applies(reading("Song (feat. X（Remix）)", here = "Song (（Remix）)", main = "Song")))
        assertFalse(rule.applies(reading("Song ft. X（Remix", here = "Song（Remix", main = "Song")))
    }

    @Test
    fun theGuestRuleChecksBothEndsOfTheChange() {
        val rule = BETTER.single { it.name == "a guest ends at a subtitle or a bracket" }
        val title = "Song ft. Guest - Part 1"
        assertTrue(rule.applies(reading(title, here = "Song - Part 1", main = "Song")))
        assertFalse(rule.applies(reading(title, here = "Song - Part 2", main = "Song")))
        assertFalse(rule.applies(reading(title, here = "Song - Part 1", main = "Other")))
        assertTrue(rule.applies(reading("Song【ft. X】", here = "Song", main = "Song【ft. X】")))
        assertTrue(rule.applies(reading("Song ft. X【Live】", here = "Song【Live】", main = "Song")))
        assertFalse(rule.applies(reading("Song ft. X【Live】", here = "Song", main = "Song")))
        assertFalse(rule.applies(reading("Song【Live】", here = "Song【Live】", main = "Song【Live】")))
    }

    @Test
    fun aWideGuestIsBetterOnlyWhereMainCutItsPlainForm() {
        val rule = BETTER.single { it.name == "a guest marked in wide letters is cut" }
        // "ｆｅａｔｈｅｒ" is no marker, wide or plain: a cut of it is no cut main made, so it reads worse.
        assertFalse(rule.applies(reading("Song ｆｅａｔｈｅｒ", here = "Song", main = "Song ｆｅａｔｈｅｒ")))
        // Main cut the plain guest, so cutting the wide one is better, while a wide word main kept after it stays.
        val title = "Song （ｆｅａｔ． X） ｆｅａｔｈｅｒ"
        assertTrue(rule.applies(reading(title, here = "Song ｆｅａｔｈｅｒ", main = title, plain = "Song ｆｅａｔｈｅｒ")))
        assertFalse(rule.applies(reading(title, here = "Song", main = title, plain = "Song ｆｅａｔｈｅｒ")))
        // A wide guest main didn't cut in its plain form either is no better cut.
        assertFalse(rule.applies(reading("6 ｆｔ． Under", here = "6", main = "6 ｆｔ． Under", plain = "6 ft. Under")))
        assertTrue(rule.applies(reading("6 ｆｔ． Under", here = "6 ｆｔ． Under", main = "6 ｆｔ． Under", plain = "6 ft. Under")))
        // The variant: the wide guest written plain, whole words only, and the wide brackets that wrap one.
        assertEquals("Song (feat. X) ｆｅａｔｈｅｒ", TitleFuzz.plainGuests(title))
        assertEquals("Ｓｏｎｇ ft. X （Live）", TitleFuzz.plainGuests("Ｓｏｎｇ ｆｔ． X （Live）"))
        assertEquals("A ［ (featuring X) ］", TitleFuzz.plainGuests("A ［ （ｆｅａｔｕｒｉｎｇ X） ］"))
        assertEquals(null, TitleFuzz.plainGuests("Song ｆｅａｔｈｅｒ （Live）"))
    }

    @Test
    fun plainGuestVariantsReadMarkersAsAndroidDoes() {
        assertEquals(null, TitleFuzz.plainGuests("Song （featurıng X）"))
        assertEquals(null, TitleFuzz.plainGuests("Song （featurİng X）"))
        assertEquals("Song (\u00A0FEAT. X)", TitleFuzz.plainGuests("Song （\u00A0FEAT. X）"))
    }

    @Test
    fun skippingADashInsideWideBracketsMovesOnlyToALaterUnbracketedDash() {
        val rule = BETTER.single { it.name == "a dash inside wide brackets does not split artist and song" }
        fun songReading(here: String, main: String) = Reading(
            TitleFuzz.Title("A ［ – ］ B - C", "", ""),
            "youtubeVideo",
            TitleFuzz.FIELDS.map { if (it == "youtubeVideo") here else null },
            Readings(TitleFuzz.FIELDS.map { if (it == "youtubeVideo") main else null }, emptyList()),
            emptyMap(),
        )
        assertTrue(rule.applies(songReading("C${TitleFuzz.PART}A ［ – ］ B", "］ B - C${TitleFuzz.PART}A ［")))
        assertFalse(rule.applies(songReading("D${TitleFuzz.PART}A ［ – ］ B", "］ B - C${TitleFuzz.PART}A ［")))
        assertFalse(rule.applies(songReading("C${TitleFuzz.PART}A ［ – ］ B", "B - C${TitleFuzz.PART}A")))
    }

    /** A reading of [title]'s featuring field: [here], [main]'s, and main's of the title with its wide guest written [plain]. */
    private fun reading(title: String, here: String, main: String, plain: String? = null, field: String = "featuring"): Reading {
        fun readings(text: String) = Readings(TitleFuzz.FIELDS.map { if (it == field) text else null }, emptyList())
        val variants = listOfNotNull(plain?.let { TitleFuzz.PLAIN_GUEST to readings(it) }).toMap()
        return Reading(TitleFuzz.Title(title, "", ""), field, readings(here).whole, readings(main), variants)
    }

    private class Readings(val whole: List<String?>, val cuts: List<List<String?>>) {
        fun whole(field: String) = whole[TitleFuzz.FIELDS.indexOf(field)]
        fun cut(field: String) = cuts.map { it[TitleFuzz.SONG_FIELDS.indexOf(field)] }
    }

    /** One field's reading of a title here and on main, with the others, and main's of the title's [TitleFuzz.variants]. */
    private class Reading(private val source: TitleFuzz.Title, val field: String, val here: List<String?>, val main: Readings, val variants: Map<String, Readings>) {
        val title = source.text
        fun here(field: String = this.field) = here[TitleFuzz.FIELDS.indexOf(field)]
        fun main(field: String = this.field) = main.whole(field)
        fun variant(name: String) = variants[name]

        /** The readings here of the title in its [asciiForm]. */
        val asciiForm: List<String?> by lazy { TitleFuzz.readings(source.copy(text = asciiForm(title))) }

        /** The readings here of the title in its [mainBracketsForm]. */
        val mainBracketsForm: List<String?> by lazy { TitleFuzz.readings(source.copy(text = mainBracketsForm(title))) }

        /** The readings here of the title [withCommonKanji]. */
        val commonKanji: List<String?> by lazy { TitleFuzz.readings(source.copy(text = withCommonKanji(title))) }
    }

    /** A way a reading of one of [fields] differs from main's that is better: when it [applies]. */
    private class Better(val name: String, val fields: Set<String>, val applies: (Reading) -> Boolean)

    private companion object {
        const val BASELINE = "src/test/titlefuzz/main.tsv.gz"
        const val SHOWN = 40
        const val FEW = 1_000
        val SONGS = setOf("musicVideo", "youtubeVideo", "playerSong")

        /** Whether [text] has a tag in a tag, by the brackets [opens] starts, and each of those brackets closes in order, with its own kind. */
        fun nested(text: String, opens: String) = TitleFuzz.depth(text, opens) >= 2

        /** [text] with 𠮷, a kanji that's two of Kotlin's characters, as 吉, which it's another way to write. */
        fun withCommonKanji(text: String) = text.replace("𠮷", "吉")

        /** The song a reading names, before its artist. */
        fun song(reading: String?) = reading?.substringBefore(TitleFuzz.PART)

        /**
         * Whether [reading] reads [field] as main read the song of the title, or of the title cut at one of its lines, in
         * [main]: "YOASOBI「アイドル」\nOfficial Video" names its song as "YOASOBI「アイドル」" does, where main named none.
         * As music, it's the video's song as main read it so, while main said it's music, on the title or a cut one.
         */
        fun readAsOn(reading: Reading, main: Readings, field: String = reading.field): Boolean {
            val here = reading.here(field)
            // The older title fixes can expose a player's empty last field too.
            fun expected(value: String?) = if (field == "playerSong") withoutEmptyPlayerField(value) else value
            if (here == expected(main.whole(field))) return true
            if (field in TitleFuzz.SONG_FIELDS && here in main.cut(field).map(::expected)) return onACut(field, here)
            // As music only where a line follows the song, which main read as music on the title or a cut one.
            if (field != "musicVideo" || main.cuts.isEmpty()) return false
            val song = reading.here("youtubeVideo")
            return here == song && (song == main.whole("youtubeVideo") || song in main.cut("youtubeVideo") && onACut("youtubeVideo", song)) &&
                (main.whole(field) != null || main.cut(field).any { it != null } || main.cut("bracketedSong").any { it != null })
        }

        /**
         * Whether [reading] of [field], as main read the title cut at a line, is read so here: none, or a song that
         * [names] one. Main named none in "「|」\nQ", and its "|" alone on a line says nothing.
         */
        private fun onACut(field: String, reading: String?): Boolean {
            val song = if (field == "bracketedSong") reading?.substringAfter(TitleFuzz.PART) else song(reading)
            return reading == null || names(song.orEmpty())
        }

        /** Whether a song in 「」 or 『』 names one: anything but spaces and bars. "？", "♡" and "𠮷" do, as main named them. */
        fun names(song: String) = song.any { it != '|' && !it.isWhitespace() }

        /** [text] without each 「」 or 『』 that has only spaces in it, as a reading keeps none, trimmed. */
        fun withoutBlankPairs(text: String): String {
            var kept = text
            while (true) {
                val blank = BLANK_PAIR.find(kept) ?: return kept.trim()
                kept = kept.removeRange(blank.range)
            }
        }

        /** A 「」 or 『』 with only spaces in it, as `isBlank` reads them. */
        private val BLANK_PAIR = Regex("""[「『][\s\p{Zs}\x{1C}-\x{1F}\x{2028}\x{2029}]*[」』]""")

        private val guestAndRecording = phoneRegex(
            """(?<!\d)\s+((?:ft\.?|feat\.?|featuring)\s+[^()\[\]]*?)(\s+[-–—]\s+[^()\[\]]*)""", RegexOption.IGNORE_CASE
        )

        const val TAKE_ENDS_GUEST = "a take or an edition in wide brackets ends a guest"

        /**
         * [read] with each wide bracket outside every other, up to its own close with none between, read as an ASCII one where
         * it holds a take, "（Remix）", or an edition, "（Remastered 2011）". Another name in one, "（NAVi）", stays wide.
         */
        private fun takesAsBrackets(read: String): String {
            val letters = read.toCharArray()
            var depth = 0
            for (at in letters.indices) {
                val kind = WIDE_OPENS.indexOf(letters[at])
                val close = if (kind >= 0 && depth == 0) read.indexOfAny(ALL_BRACKETS, at + 1) else -1
                if (close > at && read[close] == WIDE_CLOSES[kind] && namesRecording(read.substring(at + 1, close))) {
                    letters[at] = ASCII_OPENS[kind]
                    letters[close] = ASCII_CLOSES[kind]
                }
                when (letters[at]) {
                    in ASCII_OPENS -> depth++
                    in ASCII_CLOSES -> if (depth > 0) depth--
                }
            }
            return String(letters)
        }

        private fun namesRecording(tag: String) = Takes.takesInTags(SongNames.narrow("($tag)"), includeUnclearLive = false).isNotEmpty() ||
            SongNames.withoutEditionTag("Song ($tag)") == "Song"

        private const val WIDE_OPENS = "（［"
        private const val WIDE_CLOSES = "）］"
        private const val ASCII_OPENS = "(["
        private const val ASCII_CLOSES = ")]"
        private val ALL_BRACKETS = (WIDE_OPENS + WIDE_CLOSES + ASCII_OPENS + ASCII_CLOSES).toCharArray()

        /** "Song feat. A - Live" keeps exactly what "Song - Live" keeps. */
        private fun keepsRecording(reading: Reading): Boolean {
            // The plain variant has the same offsets but also narrows brackets before a guest.
            // Cut only the credit from the original so a surviving bracket must still have its original width.
            val title = TitleFuzz.plainGuests(reading.title) ?: reading.title
            val cut = StringBuilder(reading.title)
            for (match in guestAndRecording.findAll(title).toList().asReversed()) {
                val suffix = match.groupValues[2]
                if (Takes.takesInTags(SongNames.narrow("Song$suffix")).isNotEmpty()) {
                    cut.delete(match.range.first, match.range.last + 1 - suffix.length)
                }
            }
            if (cut.length == title.length) return false
            val expected = if (reading.field == "featuring") SongNames.withoutFeaturing(cut.toString()) else SongNames.withoutEditionTag(cut.toString())
            return expected == reading.here()
        }

        val BETTER = listOf(
            // Require the old pattern to reproduce main and the new pattern to reproduce the entire new title.
            Better("a guest ends at a subtitle or a bracket", setOf("featuring", "withoutEditionTag")) { reading ->
                fun expected(original: Boolean) = if (reading.field == "featuring") CutTitleTest.MainLoop.withoutFeaturing(reading.title, original)
                    else CutTitleTest.MainLoop.withoutEditionTag(reading.title, original)
                reading.here() != reading.main() && reading.main() == expected(true) && reading.here() == expected(false)
            },
            Better("a recording after a guest stays", setOf("featuring", "withoutEditionTag"), ::keepsRecording),
            // "Song ft. X（Remix）" is "Song（Remix）", as "Song ft. X (Remix)" is: a wide bracket outside every other that holds a
            // take or an edition ends a guest written out before it, where main read it as part of the guest's name. Main's loop
            // reproduces main, and with only those brackets read as ASCII ones, the whole new reading.
            Better(TAKE_ENDS_GUEST, setOf("featuring")) { reading ->
                reading.here() != reading.main() && reading.main() == CutTitleTest.MainLoop.withoutFeaturing(reading.title, original = true) &&
                    reading.here() == CutTitleTest.MainLoop.withoutFeaturing(reading.title, asBrackets = ::takesAsBrackets)
            },
            Better("a player's empty trailing field", setOf("playerSong")) { reading ->
                reading.here() == withoutEmptyPlayerField(reading.main.whole("playerSong"))
            },
            Better("lines after the song's 」", setOf("musicVideo", "youtubeVideo", "playerSong", "bracketedSong")) { readAsOn(it, it.main) },
            // "A「 」『x』" names "x", as main named it with no blank 「 」; main named a song with no name.
            // Main may have reached it past the tags it cut first, as in "（,）\u0085[Letra] 「 」 - 「？」".
            Better("a blank 「 」 names no song", SONGS + "bracketedSong") { reading ->
                listOf(TitleFuzz.BLANK, TitleFuzz.BLANK_PAST_TAGS).any { name -> reading.variant(name)?.let { readAsOn(reading, it) } == true }
            },
            // "「|」 Q" is no song in 「」, and "Band - Song 『[HD] 』" is "Song" by "Band": main named a song of only a bar,
            // "|", or one with no name once it cut "[HD]", where the brackets left blank go wherever the title is cut
            // down. Here no song is read in those brackets: the title is read as one with no song in them. Where main's
            // player read none, it was for that song. A song of marks, "？" or "♡", is a song, as main read it.
            Better("a bar alone names no song", SONGS + "bracketedSong") { reading ->
                val main = reading.main()?.let { if (reading.field == "bracketedSong") it.substringAfter(TitleFuzz.PART) else song(it) }
                val bracketed = reading.main("bracketedSong")?.substringAfter(TitleFuzz.PART)
                val here = reading.here()
                (main ?: bracketed)?.let(::names) == false && if (reading.field == "bracketedSong") here == null else song(here) != main
            },
            // "「 」\rLove\n「 」" is "Love": main kept a blank 「 」 that only a trim or a cut brought to the song's line.
            Better("a blank 「 」 after a cut goes", SONGS) { reading ->
                val here = reading.here()?.split(TitleFuzz.PART)
                val main = reading.main()?.split(TitleFuzz.PART)
                here != null && main != null && here != main && here.map(String::trim) == main.map(::withoutBlankPairs)
            },
            // "Song (Live [2019])" is one tag, read as main read "Song (Live 2019)"; main read "(Live [2019]" as one and ")" as part of the name.
            Better("nested tags read whole", SONGS + "bracketedSong") { it.flatAsMain("([") },
            Better("nested tags read whole", setOf("coverOf")) { it.flatAsMain("([【") },
            Better("nested tags read whole", setOf("chordWikiTitles")) { it.flatAsMain("（(") },
            Better("nested tags read whole", setOf("outsideWords")) { it.flatAsMain("([（【「『［") },
            // "Song - Cover by Q (Live)" is by "Q"; main had "Q (Live". In a tag that holds it, "Song (Live (Cover by Q))",
            // it's main's reading with no tag in another, as "nested tags read whole", to the mark for the inner bracket.
            Better("a cover's artist ends before a bracket", setOf("coverOf")) {
                val flat = if (nested(it.title, "([【")) it.variant("${TitleFuzz.FLAT}([【")?.whole("coverOf") else null
                TitleFuzz.depth(it.title, "([【") >= 0 && listOf(it.main(), flat).any { main -> main != null && it.here() == byToABracket(main) }
            },
            // Issue #1575: "Song（Live）" is "Song", as "Song (Live)" is: a title reads as its ASCII form does. Here each title's
            // ASCII form reads as main's code read it, measured on the JVM for every one of them, so main read that form so too.
            Better("read as its ASCII form", TitleFuzz.FIELDS.toSet() - "featuring") { reading ->
                asciiForm(reading.title) != reading.title && reading.asciiForm[TitleFuzz.FIELDS.indexOf(reading.field)] == reading.here()?.let(::asciiForm)
            },
            // A video's title is split at its dash, artist then song, unless all after the dash is an edition tag, "Song -
            // Remastered 2011". That tag is now read in wide brackets and after an em dash too, while what a wide bracket
            // says of the video stays, so where a title has those, one reading is the other's two halves at a dash:
            // "Band - OST【Audio】" is "OST【Audio】" by "Band", and "Band （4K） - （Album Version）" is whole, as "Band (4K) -
            // (Album Version)" is. And a spaced en dash left once the tag is cut is the artist's, as a hyphen is: "Band –
            // Song – Remastered 2011" is "Song – Remastered 2011" by "Band", where main kept it whole.
            Better("split at a dash as its edition tag says", SONGS) { reading ->
                (asciiForm(reading.title) != reading.title || TitleDelimiters.EM_DASH in reading.title || " – " in reading.title) &&
                    (halves(reading.main(), reading.here()) || halves(reading.here(), reading.main()))
            },
            // "Song - 2009 Stereo Mix HQ" is that song's edition, as each word after the dash is one of an edition, and "Band -
            // Stereo Love" is "Stereo Love" by "Band", as one isn't. Main went by the end of the title alone.
            Better("an edition after a dash is told by all of its words", SONGS) { reading ->
                val here = song(reading.here()).orEmpty()
                halves(reading.here(), reading.main()) && isAnEdition(song(reading.main()).orEmpty()) ||
                    halves(reading.main(), reading.here()) && SOUND.containsMatchIn(here) && !isAnEdition(here)
            },
            // On its artist's own channel "Pavement - Stereo" is their song "Stereo". Main took it for a song's edition.
            Better("a song named for its sound is its own channel's", SONGS) { reading ->
                val (here, main) = listOf(reading.here(), reading.main()).map { it.orEmpty().split(TitleFuzz.PART) }
                halves(reading.main(), reading.here()) && here.first().trim().lowercase() in setOf("mono", "stereo") &&
                    SongNames.same(here.last(), main.last())
            },
            Better("a dash inside wide brackets does not split artist and song", SONGS) { reading ->
                val main = reading.main()?.split(TitleFuzz.PART)?.takeIf { it.size == 2 } ?: return@Better false
                val here = reading.here()?.split(TitleFuzz.PART)?.takeIf { it.size == 2 }
                if (here != null) splitsAfterBracketedDash(main, here)
                else reading.field == "musicVideo" && reading.here() == null && TitleDelimiters.insideVersionBrackets(main[1], main[0])
            },
            // Issue #1353: a multi-part label upload ("Song - Film | Actors | Singers") keeps its full title by the
            // channel instead of taking the song before the dash for the artist.
            Better("a multi-part label upload stays whole at its dash", SONGS) { reading ->
                song(reading.here())?.let(LabelTitles::isMultiPart) == true && halves(reading.here(), reading.main())
            },
            // "Song[（Acoustic）…Cover】" pairs no bracket with its own kind, so its tag ends at the first that closes, "）",
            // and holds no cover, as main read "Song[(Acoustic)…Cover】": main saw no bracket in "（）". Where this reads no
            // cover in a title's [mainBracketsForm], main read none in it either, measured for every one of them.
            Better("a tag ends at its first close", setOf("coverOf")) { reading ->
                reading.here() == null && mainBracketsForm(reading.title) != reading.title &&
                    reading.mainBracketsForm[TitleFuzz.FIELDS.indexOf("coverOf")] == null
            },
            // "Song 𠮷田 - 曲" is "Song", as "Song 吉田 - 曲" is: the title says it all again in Japanese, artist and all. Main
            // read a kanji of two of Kotlin's characters as none, so it kept the whole title.
            Better("a rare kanji is read as any other", SONGS) { reading ->
                withCommonKanji(reading.title) != reading.title &&
                    reading.commonKanji[TitleFuzz.FIELDS.indexOf(reading.field)] == reading.here()?.let(::withCommonKanji)
            },
            // "Band（feat. X）" is "Band", as main read "Band (feat. X)": a guest opened by a wide bracket, or marked in wide
            // letters, is cut as the plain one is (Issue #1471). Held to main's reading of the title with its wide guest
            // written plain, the same where it's read here: a word main didn't read as a marker, "ｆｅａｔｈｅｒ", stays.
            Better("a guest marked in wide letters is cut", setOf("featuring", "withoutEditionTag")) { reading ->
                val here = reading.here()
                reading.variant(TitleFuzz.PLAIN_GUEST)?.whole(reading.field)?.let { main -> main == (here?.let(TitleFuzz::plainGuests) ?: here) } == true
            },
        )

        /** Whether [split] names [whole]'s song in two halves apart at a dash, artist first: "OST" by "Band" of "Band - OST". */
        private fun halves(whole: String?, split: String?): Boolean {
            val song = song(whole) ?: return false
            val (name, artist) = split?.split(TitleFuzz.PART) ?: return false
            return artist.isNotEmpty() && Regex("${Regex.escape(artist)}$DASH_BETWEEN${Regex.escape(name)}").matches(song)
        }

        /**
         * Whether [main] split artist and song inside wide brackets, while [here] moved past that dash to a later dash
         * outside them on the exact same title: `mainArtist <dash> rest` is `hereArtist`, and `rest <dash> hereSong` is `mainSong`.
         */
        private fun splitsAfterBracketedDash(main: List<String>, here: List<String>): Boolean {
            val (mainSong, mainArtist) = main
            val (hereSong, hereArtist) = here
            if (!TitleDelimiters.insideVersionBrackets(mainArtist, mainSong) || TitleDelimiters.insideVersionBrackets(hereArtist, hereSong)) return false
            if (!hereArtist.startsWith(mainArtist) || !mainSong.endsWith(hereSong)) return false
            val afterMainArtist = hereArtist.substring(mainArtist.length)
            val firstDash = Regex("^$DASH_BETWEEN").find(afterMainArtist) ?: return false
            val rest = afterMainArtist.substring(firstDash.range.last + 1)
            val beforeHereSong = mainSong.substring(0, mainSong.length - hereSong.length)
            return beforeHereSong.startsWith(rest) && Regex("^$DASH_BETWEEN$").matches(beforeHereSong.substring(rest.length))
        }

        /** Whether what's [said] after a dash, up to a bracket, a guest or another dash, is an edition's words, one for its sound among them. */
        private fun isAnEdition(said: String): Boolean {
            val words = said.replace(GUEST_BETWEEN, " ").split(AFTER_THE_NOTE, 2).first().lowercase().split(NO_WORD).filter(String::isNotEmpty)
            return words.any(SOUND::containsMatchIn) && words.all { word -> word in EDITION_WORDS || word.startsWith("remaster") || word.all(Char::isDigit) }
        }

        private val GUEST_BETWEEN = Regex("""[(\[]\s*(?:ft|feat|featuring)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
        private val AFTER_THE_NOTE = Regex("""[(\[]|\s[-–—]\s|\s(?:ft|feat|featuring)\b""", RegexOption.IGNORE_CASE)
        private val NO_WORD = Regex("""[^\p{L}\p{N}]+""")
        private val SOUND = Regex("""\b(?:mono|stereo|remaster)""", RegexOption.IGNORE_CASE)
        private val EDITION_WORDS = setOf("mono", "stereo", "mix", "version", "original", "album", "single", "edit", "audio", "live", "acoustic", "demo", "hq", "hd")

        private const val DASH_BETWEEN = """[\s\p{Z}]*[-–—][\s\p{Z}]*"""

        /** [text] with ASCII brackets for （）［］〔〕, the brackets main didn't read as a cover's: 【】 stay, which it read. */
        fun mainBracketsForm(text: String) = text.map { letter -> WIDE.indexOf(letter).let { if (it < 0) letter else ASCII_OF_WIDE[it] } }.joinToString("")

        private const val WIDE = "（）［］〔〕"
        private const val ASCII_OF_WIDE = "()[]()"

        /** [text] with ASCII brackets for its full-width ones, 【】 and 〔〕: the brackets Issue #1575 reads as those, which main read as part of the name. */
        fun asciiForm(text: String) = TitleDelimiters.asciiBrackets(text)

        private val EMPTY_PLAYER_FIELD = phoneRegex("""(?:\s+[-–—])+\s*$""")

        private fun withoutEmptyPlayerField(was: String?): String? = was?.let {
            val title = it.substringBefore(TitleFuzz.PART).replace(EMPTY_PLAYER_FIELD, "")
            title.takeIf(String::isNotBlank)?.let { clean -> "$clean${TitleFuzz.PART}${it.substringAfter(TitleFuzz.PART)}" }
        }

        /** [main]'s reading of a cover, its artist to the first bracket or [TitleFuzz.MARK]. */
        private fun byToABracket(main: String): String {
            val by = main.substringAfter(TitleFuzz.PART)
            val artist = by.substring(0, by.indexOfAny(charArrayOf('(', '[', '【', TitleFuzz.MARK)).takeIf { it >= 0 } ?: by.length).trim()
            return "${song(main)}${TitleFuzz.PART}${artist.ifEmpty { null }}"
        }

        /** Whether this reading of a title with tags in tags, by [opens], is main's of it with the inner tags' brackets taken out. */
        private fun Reading.flatAsMain(opens: String) = nested(title, opens) && variant("${TitleFuzz.FLAT}$opens")?.let { readAsOn(this, it) } == true
    }
}

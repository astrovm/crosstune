package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The edges of comparing names: Android versions that can't write kanji as China does, names with no letters, and credits that hold each other. Runs under Robolectric for the Android version. */
@RunWith(RobolectricTestRunner::class)
class SongNamesEdgesTest {

    /** A sign that normalize drops and NFKC would read as letters is a space, and nothing else is: wide letters are narrow ones. */
    @Test
    fun aNameReadsASignNormalizeDropsAsASpace() {
        assertEquals("Song Title", SongNames.narrowName("Song™Title"))
        assertEquals(" -ute 5 ", SongNames.narrowName("℃-ute 5㎏"))
        // A currency sign NFKC writes in letters is one too, though it isn't a symbol as "™" is.
        assertEquals("Band ", SongNames.narrowName("Band₨"))
        // A sign that has no letters in it is left as it is, and so is a mark, a space or a sign between names.
        assertEquals("A❤B & C", SongNames.narrowName("A❤B & C"))
        assertEquals("Café", SongNames.narrowName("Café"))
        // Letters and digits written another way are read as the plain ones, even past the first 65,536.
        assertEquals("112 fi A", SongNames.narrowName("１１２ ﬁ 𝐀"))
        // So is a letter in a circle or a box, though normalize drops it as it does a sign.
        assertEquals("Song (inst) A", SongNames.narrowName("Song (ⓘⓝⓢⓣ) 🄰"))
    }

    /** A title's "6 ft. Under" is a height, but a credit has none: its guest is cut after a number too. */
    @Test
    fun aCreditsGuestIsCutAfterANumber() {
        assertEquals("112", SongNames.withoutGuests("112 feat. Guest"))
        assertEquals("Blink-182", SongNames.withoutGuests("Blink-182 ft. Guest"))
        assertEquals("Band", SongNames.withoutGuests("Band (feat. Guest)"))
    }

    @Test
    fun recordingNotesUseEveryTitleDelimiterWithoutLosingTheName() {
        val tags = listOf("(Live)", "[Live]", "【Live】", "「Live」", "〔Live〕", "（Live）", "［Live］", " - Live", " – Live", " — Live")
        for (tag in tags) {
            val short = "Hello$tag"
            val long = "Hello World$tag"
            assertFalse(tag, SongNames.wordsMatch(short, long))
            assertFalse(tag, SongNames.wordsMatch(long, short))
            assertTrue(tag, SongNames.wordsMatch(long, long))
            assertTrue(tag, SongNames.wordsMatch("Fake Song$tag", "Fake Song"))
        }
    }

    @Test
    fun recordingWordsKeepCaseAndAccentNormalization() {
        for (note in listOf("live", "LIVE", "LÍVE", "2012 LIVE", "ENGLISH VERSION", "ÉNGLISH VERSION")) {
            assertFalse(note, SongNames.wordsMatch("Hello ($note)", "Hello World ($note)"))
            assertFalse(note, SongNames.wordsMatch("Hello World ($note)", "Hello ($note)"))
        }
    }

    @Test
    fun numericUnicodeTitleCharactersKeepTheTwoWordPartialRule() {
        for (number in listOf("Ⅻ", "½")) {
            val one = "Fake Song $number (Live)"
            val other = "Fake Song $number Two (Live)"
            assertTrue(number, SongNames.wordsMatch(one, other))
            assertTrue(number, SongNames.wordsMatch(other, one))
            assertTrue(number, SongNames.names(one, "Fake Band", MusicMetadata(other, "Fake Band")))
        }
    }

    @Test
    fun nestedNotesStillRequireTheOriginalRecordingToMatch() {
        val one = "Hello World (Part One [Remix])"
        val other = "Hello World (Part Two [Remix])"
        for ((title, asked) in listOf(one to other, other to one)) {
            assertFalse(SongNames.wordsMatch(title, asked))
            for (artist in listOf("", "Fake Band")) for (requestedArtist in listOf("", "Fake Band")) {
                assertFalse(SongNames.names(title, artist, MusicMetadata(asked, requestedArtist)))
            }
            assertTrue(SongNames.wordsMatch(title, title))
        }
    }

    @Test
    fun namedRecordingsAndCaptionsCannotSubstituteForTheTitle() {
        val wrong = mutableListOf<String>()
        for (note in listOf("Cyberpunk Shamisen Cover", "Tiësto Remix", "English Version2024")) {
            if (SongNames.wordsMatch("Hello ($note)", "Hello World ($note)")) wrong += note
        }
        for (caption in listOf("Video Oficial", "Video Clip")) {
            if (!SongNames.names("Hello ($caption)", "", MusicMetadata("Hello", ""))) wrong += caption
        }
        for (title in listOf("Fake Band - Live", "Fake Band「Live」")) {
            if (!SongNames.names(title, "", MusicMetadata("Live", "Fake Band"))) wrong += title
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun captionsCannotHideTitleWordsOrBlockTranslatedSubtitles() {
        val wrong = mutableListOf<String>()
        if (SongNames.names("Hello (Video Games)", "Fake Band", MusicMetadata("Hello", "Fake Band"))) wrong += "Video Games lost"
        if (!SongNames.names("Hello // Sub Español + Lyrics // Video Oficial", "", MusicMetadata("Hello", ""))) wrong += "subtitles blocked"
        val caption = " // Sub Español + Lyrics // Video Oficial"
        for ((title, asked, wanted) in listOf(
            Triple("Hello$caption", "Hello Sub", false),
            Triple("Fake Song$caption", "Fake Song", true)
        )) for ((one, other) in listOf(title to asked, asked to title)) {
            if (SongNames.wordsMatch(one, other) != wanted) wrong += "caption: $one / $other"
        }
        for (tag in listOf("Akustik Version", "Taylor's Version", "Alternate Take", "Club Mix")) {
            if (!SongNames.wordsMatch("Hello ($tag) [Explicit]", "Hello [Explicit]")) wrong += tag
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun editionWordsStillReachTheCompletePattern() {
        for (note in listOf(
            "Original", "Album Version", "Single Version", "Short Version", "Original Version", "Radio Version",
            "Remaster", "Remastered 2012", "Remasterizado 2012", "Mono", "Stereo", "OST", "Theme Song", "主題曲"
        )) for (suffix in listOf(" ($note)", " - $note")) {
            assertEquals(note, "Fake Song", SongNames.withoutEditionTag("Fake Song$suffix"))
        }
        for (note in listOf("English Version", "Great Unknown", "Verson", "_mono", "monophonic")) {
            val title = "Fake Song ($note)"
            assertEquals(title, title, SongNames.withoutEditionTag(title))
        }
    }

    @Test
    fun descriptorYearsAndNaturalCaptionWordsKeepTheirMeaning() {
        val wrong = mutableListOf<String>()
        for ((one, other, expected) in listOf(
            Triple("Hello (English Version 2024)", "Hello World (English Version 2024)", false),
            Triple("Sweet (Video Games) Tonight", "Sweet Video Games", true),
            Triple("Pop Music", "The Pop Music", true)
        )) for ((title, asked) in listOf(one to other, other to one)) {
            if (SongNames.wordsMatch(title, asked) != expected) wrong += "words: $title / $asked"
            if (SongNames.names(title, "Fake Band", MusicMetadata(asked, "Fake Band")) != expected) wrong += "names: $title / $asked"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun descriptorNotesCannotSupplyNameWords() {
        val tags = listOf("- English Version", "– English Version", "— English Version", "(English Version", "[English Version]", "English Version", "Español Version", "Русский Version", "(EnglishVersion)", "(EnglishVersion2024)")
        for (tag in tags) {
            assertFalse(tag, SongNames.wordsMatch("Hello $tag", "Hello World $tag"))
            assertFalse(tag, SongNames.wordsMatch("Hello World $tag", "Hello $tag"))
            assertFalse(tag, SongNames.names("Hello $tag", "Fake Band", MusicMetadata("Hello World $tag", "Fake Band")))
        }
        assertFalse(SongNames.wordsMatch("愛【カバーLive】", "恋【カバーLive】"))
        assertFalse(SongNames.wordsMatch("Hello (Live2024)", "Hello World (Live2024)"))
        // Notes alone name no song, in whatever order.
        assertFalse(SongNames.wordsMatch("(Live) (Acoustic)", "(Acoustic) (Live)"))
    }

    @Test
    fun naturalRecordingWordsRemainPartOfTheTitle() {
        for ((one, other) in listOf("Piano Man" to "The Piano Man", "Guitar Girl" to "The Guitar Girl", "Cover Me" to "Cover Me Up", "Cafe\u0301 Man" to "The Café Man")) {
            assertTrue(one, SongNames.wordsMatch(one, other))
            assertTrue(one, SongNames.wordsMatch(other, one))
            assertTrue(one, SongNames.names(one, "Fake Band", MusicMetadata(other, "Fake Band")))
        }
    }

    @Test
    fun titleWordsAndIncompleteRecordingNotesKeepTheirMeaning() {
        val rows = listOf(
            Triple("01 Live Forever.mp3", "Live Forever", true),
            Triple("01 Live Forever", "Live Forever", true),
            Triple("01. Live Forever.mp3", "Live Forever", true),
            Triple("01. Live Forever", "Live Forever", true),
            Triple("01 The Live Forever.mp3", "The Live Forever", true),
            Triple("Sweet (Dreams) Tonight", "Sweet Dreams", true),
            Triple("Sweet (Dreams) Tonight (Live)", "Sweet Dreams", true),
            Triple("Sweet (Dreams (Live)) Tonight", "Sweet Dreams", true),
            Triple("Hello (Live", "Hello World (Live", false),
            Triple("Hello (Live]", "Hello World (Live]", false),
            Triple("Hello (Live [Cover])", "Hello World (Live [Cover])", false),
            Triple("Hello () (Live)", "Hello World () (Live)", false),
            Triple("Hello (2024 Live)", "Hello World (2024 Live)", false),
            Triple("Hello 2024 Live", "Hello World 2024 Live", false),
            Triple("01 Hello (Live).mp3", "01 Hello World (Live).mp3", false),
            Triple("Hello\u0085Live", "Hello World\u0085Live", false)
        )
        val wrong = mutableListOf<String>()
        for ((one, other, wanted) in rows) for ((title, asked) in listOf(one to other, other to one)) {
            if (SongNames.wordsMatch(title, asked) != wanted) wrong += "words: $title / $asked, wanted $wanted"
            if (SongNames.names(title, "Fake Band", MusicMetadata(asked, "Fake Band")) != wanted) wrong += "names: $title / $asked, wanted $wanted"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun anArtistPrefixCannotBecomeARecordingDescriptor() {
        for (tag in listOf("- Explicit", "- Live", "– Live", "— Live", "Live", "カバー", "커버", "Taylor's Version", "Club Mix")) {
            val title = "Fake Band - Fake Song $tag"
            assertTrue(title, SongNames.wordsMatch(title, "Fake Song"))
            assertTrue(title, SongNames.wordsMatch("Fake Song", title))
            assertTrue(title, SongNames.names(title, "", MusicMetadata("Fake Song", "Fake Band")))
        }
    }

    @Test
    fun aRecordingTagCannotBecomeTheSongThroughAGuessedArtistSplit() {
        for (artist in listOf("", "<unknown>", "Fake Band")) for (askedArtist in listOf("", "Fake Band")) {
            assertFalse(SongNames.names("Live Forever - Live", artist, MusicMetadata("Live", askedArtist)))
            assertFalse(SongNames.names("Live Forever 「Live」", artist, MusicMetadata("Live", askedArtist)))
        }
        // A real artist/title credit still names a one-word song when the artist is known.
        assertTrue(SongNames.names("Fake Band - Hello", "", MusicMetadata("Hello", "Fake Band")))
        assertTrue(SongNames.names("Fake Band - Hello", "Fake Band", MusicMetadata("Hello", "Fake Band")))
        assertTrue(SongNames.names("Fake Band - Hello", "Fake Band", MusicMetadata("Hello", "")))
        assertFalse(SongNames.names("Other Band - Hello", "Fake Band", MusicMetadata("Hello", "Fake Band")))
    }

    @Test
    fun aVideoCaptionStillNamesTheSameSingleWordSong() {
        val wrong = mutableListOf<String>()
        for (tag in listOf("(Official Audio)", "(Official Video)", "(Lyric Video)", "(Lyrics)", "(Audio)", "(Visualizer)", "(Visualiser)", "Music Video")) for (name in listOf("Hello", "99", "1999", "01")) {
            if (!SongNames.names("$name $tag", "", MusicMetadata(name, ""))) wrong += "$name $tag: both unnamed"
            if (!SongNames.names("$name $tag", "", MusicMetadata(name, "Fake Band"))) wrong += "$name $tag: requested artist known"
            if (!SongNames.names("$name $tag", "<unknown>", MusicMetadata(name, ""))) wrong += "$name $tag: unknown player artist"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun aRecordingNoteStartsAtItsOwnWordNotAtALaterLatinWord() {
        val names = listOf("Любовь" to "Любовь моя", "Αγάπη" to "Αγάπη μου", "愛" to "愛 の歌", "사랑" to "사랑 노래")
        for ((one, other) in names) for (tag in listOf("Live", "- Live", "– Live", "— Live", "- Part 2")) {
            assertFalse("$one / $other / $tag", SongNames.wordsMatch("$one $tag", "$other $tag"))
            assertFalse("$other / $one / $tag", SongNames.wordsMatch("$other $tag", "$one $tag"))
        }
    }

    @Test
    fun recordingMarksNeverMakeDifferentSingleWordTitlesSpecificEnough() {
        val brackets = listOf("(" to ")", "[" to "]", "【" to "】", "「" to "」", "〔" to "〕", "（" to "）", "［" to "］")
        val notes = listOf("Live", "Cover", "Part 2", "カバー", "커버")
        val suffixes = brackets.flatMap { (open, close) -> notes.flatMap { listOf("$open$it$close", "$open$it", "$open$it]") } } +
            listOf("-", "–", "—").flatMap { dash -> notes.map { "$dash $it" } } + notes
        for (tag in suffixes) {
            assertFalse(tag, SongNames.wordsMatch("Hello $tag", "Hello World $tag"))
            assertFalse(tag, SongNames.wordsMatch("Hello World $tag", "Hello $tag"))
            assertFalse(tag, SongNames.wordsMatch("愛 $tag", "恋 $tag"))
            assertTrue(tag, SongNames.wordsMatch("Hello $tag", "Hello $tag"))
            // Two words in the title itself still permit the established partial-title rule.
            assertTrue(tag, SongNames.wordsMatch("Fake Song $tag", "Fake Song Two $tag"))
        }
    }

    @Test
    fun recordingTagsCannotSupplyTheNamesMissingWords() {
        val rows = listOf(
            Triple("愛 カバー", "恋 カバー", false), Triple("愛【カバー】", "恋【カバー】", false),
            Triple("愛（カバー）", "恋（カバー）", false), Triple("愛【歌ってみた】", "恋【歌ってみた】", false),
            Triple("愛 (歌ってみた)", "恋 (歌ってみた)", false), Triple("사랑 커버", "이별 커버", false),
            Triple("사랑 (커버)", "이별 (커버)", false), Triple("愛 ライブ", "恋 ライブ", false),
            Triple("愛【Cover】", "恋【Cover】", false), Triple("Hello【Live】", "Hello World【Live】", false),
            Triple("Hello（Live）", "Hello World（Live）", false), Triple("Hello (Live)", "Hello World (Live)", false),
            Triple("Hello World (Part 2)", "Hello (Part 2)", false), Triple("愛 (カバー)", "恋 (カバー)", false),
            Triple("ライブ", "Live", false), Triple("アイドル", "アイドル (ライブ)", true),
            Triple("Fake Song", "Fake Song (Live)", true), Triple("Fake Song", "Fake Song【Live】", true),
            Triple("愛「カバー」", "恋「カバー」", false), Triple("愛〔カバー〕", "恋〔カバー〕", false),
            Triple("愛［カバー］", "恋［カバー］", false), Triple("愛 - カバー", "恋 - カバー", false),
            Triple("Hello – Live", "Hello World – Live", false), Triple("Hello — Live", "Hello World — Live", false),
            Triple("Hello (Live)", "Hello", false), Triple("Fake Song (Live)", "Fake Song Two (Live)", true)
        )
        val wrong = mutableListOf<String>()
        for ((one, other, wanted) in rows) for ((title, asked) in listOf(one to other, other to one)) {
            val answers = listOf(
                "words" to SongNames.wordsMatch(title, asked),
                "named" to SongNames.names(title, "Fake Utaite", MusicMetadata(asked, "Fake Utaite")),
                "unnamed" to SongNames.names(title, "", MusicMetadata(asked, "Fake Utaite")),
                "both unnamed" to SongNames.names(title, "", MusicMetadata(asked, ""))
            )
            answers.filter { (_, actual) -> actual != wanted }.forEach { (way, actual) -> wrong += "$way: $title / $asked: $actual, wanted $wanted" }
        }
        assertEquals("${wrong.size} wrong title comparisons", emptyList<String>(), wrong)
    }

    @Test
    fun aNameWrittenBothWaysApartByAWideSpaceGoesByEachWay() {
        // As YouTube Music names Anri's song: both ways, then its romaji and English.
        val anri = "悲しみがとまらない　I CAN'T STOP THE LONELINESS - Kanashimi ga Tomaranai I CAN'T STOP THE LONELINESS"
        assertTrue("I CAN'T STOP THE LONELINESS" in SongNames.titleNames(anri))
        assertTrue("悲しみがとまらない" in SongNames.titleNames(anri))
        assertEquals(listOf("夜に駆ける　Racing into the Night", "夜に駆ける", "Racing into the Night"), SongNames.titleNames("夜に駆ける　Racing into the Night"))
        // Only Japanese on both sides, or the other side with no letters, or Latin letters first, it's one name.
        assertEquals(listOf("君の　名は"), SongNames.titleNames("君の　名は"))
        assertEquals(listOf("夜に駆ける　2020"), SongNames.titleNames("夜に駆ける　2020"))
        assertEquals(listOf("Racing into the Night　夜に駆ける"), SongNames.titleNames("Racing into the Night　夜に駆ける"))
        assertEquals(listOf("夜に　駆ける　Racing"), SongNames.titleNames("夜に　駆ける　Racing"))
        // Nothing between two marks is no way of its own.
        assertEquals(listOf("夜に駆ける　　Racing", "夜に駆ける", "Racing"), SongNames.titleNames("夜に駆ける　　Racing"))
        assertEquals(listOf("Racing - "), SongNames.titleNames("Racing - "))
    }

    @Test
    @Config(sdk = [29])
    fun kanjiAreWrittenAsChinaDoesOnlyInNamesThatHaveSome() {
        assertEquals("终わり", SongNames.asChinaWrites("終わり"))
        assertEquals("Ending", SongNames.asChinaWrites("Ending"))
    }

    @Test
    @Config(sdk = [28])
    fun beforeAndroid10KanjiStayAsTheyAre() {
        assertEquals("終わり", SongNames.asChinaWrites("終わり"))
    }

    @Test
    fun aVersionNamedOnlyInAnotherScriptSaysNothingToMatchOn() {
        // The tag has no letters or digits to find in the other name, so it can't be said to be the same.
        assertFalse(SongNames.sameVersion("Song (リミックス)", "Song (Live)"))
    }

    @Test
    fun aNameOfMarksOnlyIsTheSameOnlyAsTheSameMarks() {
        assertTrue(SongNames.same("♪♪♪", "♪♪♪ "))
        assertTrue(SongNames.same("♪♪♪", "♪♪♪ - Remastered"))
        assertFalse(SongNames.same("♪♪♪", "♪"))
        assertFalse(SongNames.same("♪♪♪", "♪ - Remastered"))
        assertFalse(SongNames.same("♪", "★"))
        assertFalse(SongNames.same("♪♪♪", ""))
        // Its version too: a remix of ♪ is not one of ★.
        assertTrue(SongNames.sameVersion("♪ (Remix)", "♪ (2022 Remix)"))
        assertFalse(SongNames.sameVersion("♪ (Remix)", "★ (2022 Remix)"))
    }

    @Test
    fun aCreditHoldingAnotherIsTheSameArtistFromEitherSide() {
        assertTrue(SongNames.sameArtist("Randy Nota Loca", "Randy"))
        assertTrue(SongNames.sameArtist("Randy", "Randy Nota Loca"))
        // Too short a name inside another says nothing.
        assertFalse(SongNames.sameArtist("Ana Gabriel", "Ana"))
        assertFalse(SongNames.sameArtist("Ana", "Ana Gabriel"))
        assertFalse(SongNames.sameArtist("Bad Bunny", "Anuel"))
        // Nothing to compare with.
        assertTrue(SongNames.sameArtist("Bad Bunny", ""))
    }

    @Test
    fun anArtistIsInsideACreditWhenOneHoldsTheOther() {
        assertTrue(SongNames.artistInside("Randy", "Randy Nota Loca"))
        assertTrue(SongNames.artistInside("Randy Nota Loca", "Randy"))
        assertFalse(SongNames.artistInside("Ana", "Ana Gabriel"))
        assertFalse(SongNames.artistInside("Anuel", "Bad Bunny"))
        // No name to look for is in nothing; nothing to look in has everything.
        assertFalse(SongNames.artistInside("", "Bad Bunny"))
        assertTrue(SongNames.artistInside("Bad Bunny", ""))
    }

    @Test
    fun aSignBetweenNamesSplitsHoweverItIsSpaced() {
        // Issue #1474: services write two different artists as "X/Y" with no spaces, Japanese credits most of all, so a
        // sign splits a credit with or without spaces around it, and a row by either name is theirs.
        assertEquals(listOf("川村ミナ", "Blue Sky Band"), SongNames.artistNames("川村ミナ/Blue Sky Band"))
        assertTrue(SongNames.sameArtist("川村ミナ/Blue Sky Band", "川村ミナ"))
        for (credit in listOf("Fake Duo & Corvo", "Fake Duo / Corvo", "Fake Duo&Corvo", "Fake Duo/Corvo")) {
            assertEquals(credit, listOf("Fake Duo", "Corvo"), SongNames.artistNames(credit))
            assertTrue(credit, SongNames.sameArtist(credit, "Corvo"))
        }
        // A name written with the sign matches itself whole, and a row by half of it, as an act may be credited so.
        assertTrue(SongNames.artists("Lena&Linus").containsAll(setOf("lena", "linus", "lenalinus")))
        assertTrue(SongNames.sameArtist("Lena&Linus", "Lena&Linus"))
        assertTrue(SongNames.sameArtist("Lena&Linus", "Linus"))
        assertTrue(SongNames.sameArtist("AC/DC", "AC/DC"))
    }

    @Test
    fun aNameKnownWholeIsOneNameWhereACreditHoldsIt() {
        // Issue #1474: once "AC/DC" is known as one band, a credit holding it reads it whole, whatever its case.
        assertEquals(setOf("acdc"), SongNames.artists("AC/DC", "AC/DC"))
        assertEquals(setOf("acdc", "guest", "acdcguest"), SongNames.artists("ac/dc & Guest", "AC/DC"))
        assertEquals(setOf("dc"), SongNames.artists("DC", "AC/DC"))
        assertEquals(setOf("acdc", "acdcacdc"), SongNames.artists("AC/DC, AC/DC", "AC/DC"))
        // A name it holds that a conjunction joins is whole too; other names are split as ever.
        assertEquals(setOf("zionylennox", "q", "zionylennoxq"), SongNames.artists("Zion y Lennox & Q", "Zion y Lennox"))
        assertEquals(setOf("simon", "garfunkel", "simongarfunkel"), SongNames.artists("Simon & Garfunkel", "Other"))
        assertEquals(SongNames.artists("A & B"), SongNames.artists("A & B", null))
        assertEquals(SongNames.artists("A & B"), SongNames.artists("A & B", " "))
        assertEquals("acdc", SongNames.wholeArtist("The AC/DC"))
    }

    @Test
    fun aNameKnownWholeIsFoundAsTheRuleComparesNames() {
        // As [SongNames.wholeArtist] compares them, whatever the accents, case and spaces: the rule's switch and its reading
        // agree on what all of the credit is.
        assertEquals(setOf("acdc", "guest", "acdcguest"), SongNames.artists("AC/DC & Guest", "ÁC/DC"))
        assertEquals(setOf("acdc", "guest", "acdcguest"), SongNames.artists("AC / DC & Guest", "AC/DC"))
        assertEquals(setOf("acdc", "guest", "acdcguest"), SongNames.artists("The AC/DC & Guest", "AC/DC"))
        assertEquals(setOf("guest", "acdc", "guesttheacdc"), SongNames.artists("Guest, The AC/DC", "AC/DC"))
        // Only on a name's bounds: "MAC/DC" holds "AC/DC" in its letters, but is another name.
        assertEquals(SongNames.artists("MAC/DC & Guest"), SongNames.artists("MAC/DC & Guest", "AC/DC"))
        assertEquals(SongNames.artists("AC/DCX & Guest"), SongNames.artists("AC/DCX & Guest", "AC/DC"))
        // A name of no letters is no name.
        assertEquals(setOf("acdc"), SongNames.artists("AC/DC & ???", "AC/DC"))
    }

    @Test
    fun aNameKnownWholeIsFoundInACreditWrittenWide() {
        // Read narrowName, as artists(credit) reads a credit: a wide "／" and "＆" are separators, and wide letters are letters.
        val acDcAndGuest = setOf("acdc", "guest", "acdcguest")
        assertEquals(acDcAndGuest, SongNames.artists("ＡＣ／ＤＣ ＆ Guest", "AC/DC"))
        assertEquals(acDcAndGuest, SongNames.artists("AC／DC & Guest", "AC/DC"))
        assertEquals(acDcAndGuest, SongNames.artists("AC/DC & Guest", "ＡＣ／ＤＣ"))
        assertEquals(SongNames.wholeArtist("AC/DC"), SongNames.wholeArtist("ＡＣ／ＤＣ"))
        // Where it holds none of it, it's as artists(credit), wide or not.
        assertEquals(SongNames.artists("Ａ ＆ Ｂ"), SongNames.artists("Ａ ＆ Ｂ", "AC/DC"))
        assertEquals(setOf("a", "b", "ab"), SongNames.artists("Ａ ＆ Ｂ", "AC/DC"))
    }

    @Test
    fun aCreditsGuestIsCutAfterANumberToo() {
        assertEquals("Fake Band 9", SongNames.withoutGuests("Fake Band 9 feat. Corvo"))
        assertEquals("Fake Band 9", SongNames.withoutGuests("Fake Band 9 ft. Corvo"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band (feat. Corvo)"))
        // A title still keeps what follows a number, as main reads it, for "6 ft. Under" (TitlesAgainstMainTest).
        assertEquals("Song 2 feat. Corvo", SongNames.withoutFeaturing("Song 2 feat. Corvo"))
    }

    @Test
    fun aGuestInsideALongerNameIsNoLeadInsideIt() {
        // Leads, each written inside the other's, as artistInside takes them.
        assertTrue(SongNames.leadInside("Corvo", "Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo Lantern", "Corvo"))
        // A later name of a list counts only by its whole name, as it may be a guest: the shorter name or the longer.
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Duo, Corvo"))
        assertFalse(SongNames.leadInside("Fake Duo, Corvo", "Corvo Lantern"))
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Duo & Corvo"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Duo, Corvo"))
        assertFalse(SongNames.leadInside("Randy", "Alex Gargolas, Randy Nota Loca"))
        for (join in listOf(", ", " & ", " x ", " and ")) {
            assertFalse(join, SongNames.leadInside("Corvo", "Fake Duo${join}Corvo Lantern"))
            assertFalse(join, SongNames.leadInside("Fake Duo${join}Corvo Lantern", "Corvo"))
            assertTrue(join, SongNames.leadInside("Corvo", "Corvo Lantern${join}Fake Duo"))
            assertTrue(join, SongNames.leadInside("Corvo Lantern${join}Fake Duo", "Corvo"))
            assertTrue(join, SongNames.leadInside("Corvo Lantern", "Fake Duo${join}Corvo Lantern"))
            assertTrue(join, SongNames.leadInside("Fake Duo${join}Corvo Lantern", "Corvo Lantern"))
        }
        // A list joined by a word, on the shorter side: its later name is a later name there too.
        assertFalse(SongNames.leadInside("Fake Duo and Corvo", "Corvo Lantern"))
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Duo and Corvo"))
        // A first name too short to say anything leaves the whole credit, written inside the longer name as one.
        assertTrue(SongNames.leadInside("Al & Bobby", "Al-Bobby Band"))
        assertTrue(SongNames.leadInside("Al-Bobby Band", "Al & Bobby"))
        // A first name that reads as nothing, as an emoji or "!!!", leaves the later name a later name.
        assertFalse(SongNames.leadInside("Corvo Lantern", "🎸, Corvo"))
        assertFalse(SongNames.leadInside("🎸 & Corvo", "Corvo Lantern"))
        assertFalse(SongNames.leadInside("Corvo Lantern", "!!!, Corvo"))
        assertFalse(SongNames.leadInside("!!!, Corvo", "Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "!!!, Corvo"))
        // So does a first name of signs that read as letters only when narrowed, as "™", on either side.
        assertFalse(SongNames.leadInside("Corvo", "™, Corvo Lantern"))
        assertFalse(SongNames.leadInside("™ & Corvo Lantern", "Corvo"))
        assertFalse(SongNames.leadInside("Corvo", "™ ℃, Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Corvo™ Lantern"))
        // A sign anywhere else reads as a space, as in the credit's names: it still splits off an "and" or an article.
        assertTrue(SongNames.leadInside("Corvo Star", "Corvo™and Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "™The Corvo Lantern"))
        // A sign beside a word is no name of signs alone: "The ™" is a first name, as "The" is.
        assertTrue(SongNames.leadInside("The ™, Corvo Lantern", "Corvo Lantern Star"))
        // A guest counts by its whole name only (Issue #1355).
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Band feat. Corvo"))
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Band (feat. Corvo)"))
        assertFalse(SongNames.leadInside("Other Band ft. Corvo Lantern", "Corvo"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Band feat. Corvo"))
        assertTrue(SongNames.leadInside("Fake Band feat. Corvo Lantern", "Fake Bandits feat. Corvo"))
        // So does a guest joined by "with", "vs.", "versus", "con" or "×", which no service splits a credit at (Issue #1390).
        for (join in listOf(" with ", " WITH ", " vs. ", " Vs. ", " vs ", " versus ", " Versus ", " con ", " Con ", " × ")) {
            assertFalse(join, SongNames.leadInside("Corvo", "Fake Duo${join}Corvo Lantern"))
            assertFalse(join, SongNames.leadInside("Fake Duo${join}Corvo Lantern", "Corvo"))
            assertFalse(join, SongNames.leadInside("Corvo Lantern", "Fake Duo${join}Corvo"))
            assertFalse(join, SongNames.leadInside("Other Band", "Fake Duo${join}Corvo Lantern"))
            // The lead and the guest's whole name still count, as for "and".
            assertTrue(join, SongNames.leadInside("Fake Duo", "Fake Duo${join}Corvo Lantern"))
            assertTrue(join, SongNames.leadInside("Corvo Lantern", "Fake Duo${join}Corvo Lantern"))
            assertTrue(join, SongNames.leadInside("Corvo Lantern Band", "Corvo Lantern${join}Fake Duo"))
            // A band named with the word is still itself, written the same or as a list joined otherwise.
            assertTrue(join, SongNames.leadInside("Corvo${join}Lantern", "Corvo${join}Lantern"))
            assertTrue(join, SongNames.leadInside("Corvo${join}Lantern", "Corvo & Lantern"))
            assertTrue(join, SongNames.leadInside("Corvo", "Corvo${join}Lantern"))
        }
        assertTrue(SongNames.leadInside("Fake Duo with Strings", "Fake Duo With Strings"))
        assertTrue(SongNames.leadInside("Fake Duo with Strings", "Fake Duo with Strings feat. Corvo"))
        assertFalse(SongNames.leadInside("Strings Quartet", "Fake Duo with Strings"))
        // Only a word on its own joins: "Convoy", "Withers" and "Vsevolod" hold no join.
        assertTrue(SongNames.leadInside("Corvo", "Corvo Withers"))
        assertTrue(SongNames.leadInside("Corvo", "Corvo Convoy"))
        assertTrue(SongNames.leadInside("Corvo", "Corvo Vsevolod"))
        assertTrue(SongNames.leadInside("Corvo", "Corvo-with-Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Duo-with Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Duo with-Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Duo vs.Corvo Lantern"))
        // Nor is one that ends the credit, with no name after it.
        assertTrue(SongNames.leadInside("Corvo", "Corvo Lantern with"))
        // Written at the start, it's the name's own word, though spaces come before it.
        assertTrue(SongNames.leadInside("With Corvo", "With Corvo Lantern"))
        assertTrue(SongNames.leadInside("With Corvo", " With Corvo Lantern"))
        assertTrue(SongNames.leadInside("With Corvo", "\u3000 With Corvo Lantern"))
        assertFalse(SongNames.leadInside("Corvo", " Fake Duo with Corvo Lantern"))
        // One with spaces after it and no name joins nothing to the credit.
        assertTrue(SongNames.leadInside("Corvo Lantern", "Corvo Lantern with "))
        // Read as a list, the credit is no one name without its joining word: two artists, not "DJ Ozo" (review of PR #1595).
        assertFalse(SongNames.leadInside("DJ Ozo", "DJ vs. Ozo"))
        assertFalse(SongNames.leadInside("DJ vs. Ozo", "DJ Ozo"))
        // While its names count as a list's do, as with a comma: a lead or a later name by its whole name, and a lead inside
        // a lead, however short the lead.
        assertTrue(SongNames.leadInside("Mo", "Mo with Lantern"))
        assertTrue(SongNames.leadInside("Lan", "Corvo vs. Lan"))
        assertTrue(SongNames.leadInside("Lantern", "Fake Duo feat. Corvo with Lantern"))
        assertTrue(SongNames.leadInside("Corvo Lantern", "Corvo with Lantern"))
        assertTrue(SongNames.leadInside("Corvo with Lantern", "Corvo Lantern"))
        assertTrue(SongNames.leadInside("Fake Duo Orchestra", "Fake Duo with Corvo"))
        // A later name of signs alone is no name: two of them name no one alike.
        assertFalse(SongNames.leadInside("Fake Duo with !!!", "Other Band with ★"))
        // A lead that ends in a number has its guest too: a credit has no feet.
        assertFalse(SongNames.leadInside("Corvo Lantern", "Fake Band 9 feat. Corvo"))
        assertFalse(SongNames.leadInside("Corvo", "Fake Band 9 feat. Corvo Lantern"))
        assertFalse(SongNames.leadInside("Corvo", "Fake Band 9 ft. Corvo Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Fake Band 9 feat. Corvo"))
        // A duo with a guest is the duo written as one name: the same name once the guest is cut, however short.
        assertTrue(SongNames.leadInside("Al & Bo feat. Corvo", "Al-Bo"))
        assertTrue(SongNames.leadInside("Al-Bo", "Al & Bo feat. Corvo"))
        // As sameArtist, a credit of signs alone has everyone, signs alone too, while signs alone are in nothing else.
        assertTrue(SongNames.sameLead("!!!", "!!!"))
        assertTrue(SongNames.sameLead("Corvo", "★★★"))
        assertFalse(SongNames.sameLead("!!!", "Corvo"))
        assertFalse(SongNames.sameLead("Corvo", "Fake Duo with Corvo Lantern"))
        assertTrue(SongNames.sameLead("Corvo", "Corvo Lantern"))
        // As artistInside: no name to look for is in nothing; nothing to look in has everything.
        assertFalse(SongNames.leadInside("", "Corvo"))
        assertTrue(SongNames.leadInside("Corvo", ""))
        assertFalse(SongNames.leadInside("Ana", "Ana Lantern"))
    }

    @Test
    fun titlesWithoutLettersAreTheSameByTheirNotesAlone() {
        assertTrue(SongNames.wordsMatch("小幸运 (电影《我的少女时代》主题曲)", "小幸运"))
        // Said in a note this doesn't know the words of, it's still a note.
        assertTrue(SongNames.wordsMatch("小幸运 (我的少女时代)", "小幸运"))
        assertFalse(SongNames.wordsMatch("小幸运", "別の歌"))
        // Nothing but marks has no letters to be the same by.
        assertFalse(SongNames.wordsMatch("♪", "♪"))
        assertFalse(SongNames.wordsMatch("♪ (Live)", "♪♪"))
    }

    @Test
    fun manySongsInOneAreToldByTheirNames() {
        fun many(title: String, artist: String = "Fake Band") = SongNames.manySongs(MusicMetadata(title, artist))
        assertTrue(many("Summer Medley 2024"))
        assertTrue(many("Song One", "[Fan Collab] Fake Mashup 2023"))
        assertTrue(many("Enganchados de Verano"))
        assertTrue(many("夏のメドレー"))
        assertTrue(many("Live in Town 2010 (Recital Completo)"))
        assertTrue(many("Fake Band Full Concert"))
        assertTrue(many("Álbum Completo"))
        assertTrue(many("First Song / Second Song / Third Song"))
        assertTrue(many("Summer_Vibes_Playlist_🎧", "<unknown>"))
        assertTrue(many("Top 20 Hits of the Year"))
        // Ten is many. Nine is a song's own name, as "99 Red Balloons" is.
        assertTrue(many("Top 10 Hits"))
        assertFalse(many("Top 9 Hits"))
        assertTrue(many("✿_30__Fake_Party_Audios_✿"))
        assertTrue(many("Grandes Éxitos: 15 Canciones de Fake Band"))
        // A number that counts something else, or few songs, is one song's name.
        assertFalse(many("99 Red Balloons"))
        assertFalse(many("3 Songs About You"))
        assertFalse(many("Hits Different", "Fake 21"))
        // One song, or two, as a single's two sides, is no medley.
        assertFalse(many("Full Moon"))
        assertFalse(many("A Song About a Concert"))
        assertFalse(many("Side A / Side B"))
        assertFalse(many("AC/DC Song"))
    }
}

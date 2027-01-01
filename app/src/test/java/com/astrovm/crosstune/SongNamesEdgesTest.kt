package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.management.ManagementFactory
import java.text.BreakIterator
import java.text.CharacterIterator
import java.util.zip.GZIPInputStream

/** The edges of comparing names: Android versions that can't write kanji as China does, names with no letters, and credits that hold each other. Runs under Robolectric for the Android version. */
@RunWith(RobolectricTestRunner::class)
class SongNamesEdgesTest {

    @Test
    fun guestCreditJoinsKeepInitialsAndBandNames() {
        for (credit in listOf("Fake Duo (with Corvo Lantern)", "Fake Duo [con Corvo Lantern]", "Fake Duo (vs. Corvo Lantern)", "Fake Duo（ｗｉｔｈ Corvo Lantern）")) {
            assertFalse(credit, SongNames.leadInside("Corvo", credit))
            assertFalse(credit, SongNames.leadInside(credit, "Corvo"))
            assertTrue(credit, SongNames.leadInside("Corvo Lantern", credit))
            assertTrue(credit, SongNames.leadInside("Fake Duo", credit))
            assertEquals("Fake Duo", SongNames.leadArtist(credit))
        }
        assertTrue(SongNames.leadInside("Fake Duo (with Strings)", "Fake Duo (with Strings)"))
        assertTrue(SongNames.leadInside("Corvo V. Lantern", "Corvo V. Lantern"))
        assertTrue(SongNames.leadInside("Corvo", "Corvo V. Lantern"))
        assertTrue(SongNames.leadInside("Lantern", "Corvo V. Lantern"))
    }

    @Test
    fun aKnownBandKeepsItsNameAnywhereInACredit() {
        for ((band, piece) in listOf("AC/DC" to "DC", "Simon & Garfunkel" to "Simon")) {
            for (credit in listOf("$band [with Guest]", "Fake Duo feat. $band", "Guest & $band", "$band / Guest", "Guest (feat. $band)")) {
                assertFalse(credit, SongNames.sameArtist(piece, credit))
                assertFalse(credit, SongNames.sameArtist(credit, piece))
                assertTrue(credit, SongNames.sameArtist(band, credit))
                assertFalse(credit, SongNames.artists(credit).contains(SongNames.normalize(piece)))
            }
            assertEquals(band, SongNames.leadArtist("$band [with Guest]"))
            assertEquals(band, SongNames.firstArtist("$band [with Guest]"))
            assertEquals(band, SongNames.firstArtist("$band / Guest"))
            assertEquals("Fake Duo", SongNames.leadArtist("Fake Duo feat. $band"))
        }
        assertEquals(listOf("AC/DC", "Simon & Garfunkel"), SongNames.artistNames("AC/DC & Simon & Garfunkel"))
        assertEquals(listOf("A", "CDC"), SongNames.artistNames("A/CDC"))
        assertTrue(SongNames.sameArtist("Guest", "AC/DC [with Guest]"))
        assertEquals(setOf("acdc", "guest", "acdcwithguest"), SongNames.artists("AC/DC [with Guest]", "AC/DC"))
        assertTrue(SongNames.sameArtist("Y", "X/Y"))
    }

    @Test
    fun aGuestNamedInAnUploadTitleMustBeTheArtistItNames() {
        val song = MusicMetadata("Fake Song", "Corvo feat. Lantern")
        assertFalse(SongNames.names("Lantern Band - Fake Song", "Fan", song))
        assertFalse(SongNames.names("Fake Song - Lantern Band", "Fan", song))
        assertTrue(SongNames.names("Lantern - Fake Song", "Fan", song))
        assertTrue(SongNames.names("Fake Song - Lantern", "Fan", song))
        assertTrue(SongNames.names("Corvo - Fake Song", "Fan", song))
    }

    @Test
    fun anEmptyCreditOrAnEmptyBracketCannotNameTheArtistOfAnUpload() {
        val empty = " 『\u3000 』"
        assertFalse(SongNames.names(empty, "Fan", MusicMetadata(empty, "Corvo")))
        assertFalse(SongNames.names("Fake Song", "Fan", MusicMetadata("Fake Song", "feat.")))
    }

    @Test
    fun twoReleasesCanNameTheSameGuestButMustStillNameTheSameSong() {
        val song = MusicMetadata("Fake Song", "Corvo feat. Lantern")
        assertTrue(SongNames.releasesOfOneSong(song, song.copy(artist = "Lantern")))
        assertFalse(SongNames.releasesOfOneSong(song, song.copy(artist = "Lantern Band")))
        assertFalse(SongNames.releasesOfOneSong(song, song.copy(title = "Another")))
    }

    @Test
    fun aKnownBandIsOneArtistEvenWhenItNamesAGuest() {
        assertFalse(SongNames.sameArtist("Simon", "Simon & Garfunkel"))
        assertFalse(SongNames.sameArtist("Ｇａｒｆｕｎｋｅｌ", "Simon ＆ Garfunkel"))
        assertFalse(SongNames.sameArtist("DC", "ＡＣ／ＤＣ feat. Guest"))
        assertTrue(SongNames.sameArtist("Guest", "AC/DC feat. Guest"))
        assertTrue(SongNames.sameArtist("ＡＣ／ＤＣ", "AC/DC"))
        assertEquals(null, SongNames.leadArtist("Simon & Garfunkel"))
        assertEquals("AC/DC", SongNames.leadArtist("AC/DC feat. Guest"))
        assertEquals("A", SongNames.firstArtist("A/CDC"))
    }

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
    fun thePlayingTitleCanNameABandButNotOnePieceOfIt() {
        val song = MusicMetadata("Fake Song", "AC/DC")
        assertFalse(SongNames.names("DC - Fake Song", "Fan", song))
        assertTrue(SongNames.names("AC/DC - Fake Song", "Fan", song))
        assertTrue(SongNames.names("Fake Song", "AC/DC", song))
        assertTrue(SongNames.names("Fake Song", "!!!", song))
        assertFalse(SongNames.names("Fake Song", "Fan", song.copy(artist = "!!!, Band")))
        assertTrue(SongNames.names("Band - Fake Song", "Fan", song.copy(artist = "Band")))
        assertFalse(SongNames.names("Fake Song", "Fan", song.copy(artist = "Band")))
    }

    @Test
    fun joiningDoesNotSplitACharacterFromItsMark() {
        assertEquals(null, SongNames.leadArtist("Corvo×\u0301Lantern"))
        assertEquals(null, SongNames.leadArtist("Corvo\u0600×Lantern"))
        assertEquals("Corvo", SongNames.leadArtist("Corvo×Lantern"))
        assertEquals("Corvo", SongNames.leadArtist("Corvo v. Lantern"))
        assertEquals(null, SongNames.leadArtist("Corvo V. Lantern"))
        assertFalse(SongNames.couldMatchPart("Band"))
        assertTrue(SongNames.couldMatchPart("Corvo"))
    }

    @Test
    fun aRecordingTagCannotBecomeTheSongThroughAGuessedArtistSplit() {
        for (artist in listOf("", "<unknown>", "Fake Band")) for (askedArtist in listOf("", "Fake Band")) {
            assertFalse(SongNames.names("Live Forever - Live", artist, MusicMetadata("Live", askedArtist)))
            assertFalse(SongNames.names("Live Forever 「Live」", artist, MusicMetadata("Live", askedArtist)))
        }
        // A video label can leave a song with no artist at all.
        assertFalse(SongNames.names("Hello [bonus HD]", "", MusicMetadata("Hello", "Band")))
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
    fun theYearInsideALiveTagIsNotASecondTitle() {
        for (title in listOf("Thunderstruck (Live - 1991)", "Highway to Hell [Live - 1991]", "Song（Live - 1991）", "Song (Live (Tour) - 1991)")) {
            assertEquals(listOf(title), SongNames.titleNames(title))
        }
        for ((left, right) in listOf("曲 (Live)" to "Song (Live)", "曲" to "Song", "Song (Part" to "Another")) {
            val title = "$left - $right"
            assertEquals(listOf(title, left, right), SongNames.titleNames(title))
        }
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
        assertTrue(SongNames.leadInside("Randy", "Randy Nota Loca"))
        assertTrue(SongNames.leadInside("Randy Nota Loca", "Randy"))
        assertFalse(SongNames.leadInside("Ana", "Ana Gabriel"))
        assertFalse(SongNames.leadInside("Anuel", "Bad Bunny"))
        // No name to look for is in nothing; nothing to look in has everything.
        assertFalse(SongNames.leadInside("", "Bad Bunny"))
        assertTrue(SongNames.leadInside("Bad Bunny", ""))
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
        assertEquals(setOf("zionylennox"), SongNames.artists("Zion y Lennox", "Zion y Lennox"))
        assertEquals(setOf("simongarfunkel"), SongNames.artists("Simon & Garfunkel", "Other"))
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
        assertEquals(setOf("saltpepper", "guest", "saltpepperguest"), SongNames.artists("The Salt & Pepper & Guest", "Salt & Pepper"))
        assertEquals(setOf("guest", "saltpepper", "guestthesaltpepper"), SongNames.artists("Guest, The Salt & Pepper", "Salt & Pepper"))
        // Only on a name's bounds: "MAC/DC" holds "AC/DC" in its letters, but is another name.
        assertEquals(SongNames.artists("MAC/DC & Guest"), SongNames.artists("MAC/DC & Guest", "AC/DC"))
        assertEquals(SongNames.artists("AC/DCX & Guest"), SongNames.artists("AC/DCX & Guest", "AC/DC"))
        // A name of no letters is no name.
        assertEquals(setOf("acdc"), SongNames.artists("AC/DC & ???", "AC/DC"))
        assertEquals(setOf("acdc", "acdcacdc"), SongNames.artists("AC/DC, ?, AC/DC", "AC/DC"))
        // An article is a word of its own, and may be all of a name.
        assertEquals(setOf("the", "acdc", "theacdc"), SongNames.artists("The, AC/DC", "AC/DC"))
        assertEquals(setOf("theac", "dc", "theacdc"), SongNames.artists("TheAC/DC", "AC/DC"))
        assertEquals(setOf("the", "guest", "theguest"), SongNames.artists("The The & Guest", "The The"))
        assertEquals(setOf("the", "guest"), SongNames.artists("The & Guest", "The"))
        // It ends where a name does, wherever its own separators are.
        assertEquals(setOf("acdc", "d", "acdcd"), SongNames.artists("ACD/C & D", "AC/DC"))
        assertEquals(setOf("earth", "wind", "earthwind"), SongNames.artists("Earth, Wind", "Earth, Wind & Fire"))
    }

    /** A credit made to be long is read in one go: each of its names with all after it would take minutes. */
    @Test(timeout = 60_000)
    fun aCreditOfThousandsIsReadInTime() {
        val guests = "AC/DC feat. " + List(100_000) { "Z" }.joinToString()
        assertEquals(3, SongNames.artists(guests, "AC/DC").size)
        assertEquals(3, SongNames.artists(guests, "Z, ".repeat(50_000) + "Y").size)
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
    fun aGuestMarkedInWideLettersIsCutAsInPlainOnes() {
        // Issue #1430: wide letters, wide brackets and a wide space read as the plain ones, and the name keeps how it's written.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band ｆｅａｔ． Corvo"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band　ＦＴ．　Corvo"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band （ｆｅａｔ． Corvo）"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band （feat. Corvo）"))
        assertEquals("Ｆａｋｅ Ｂａｎｄ", SongNames.withoutGuests("Ｆａｋｅ Ｂａｎｄ ｆｅａｔ． Corvo"))
        assertEquals("Fake Band™ １１２", SongNames.withoutGuests("Fake Band™ １１２ ｆｅａｔ． Corvo"))
        assertEquals("ﬀ Band", SongNames.withoutGuests("ﬀ Band ｆｅａｔ． Corvo"))
        assertEquals("🎸 Band", SongNames.withoutGuests("🎸 Band ｆｅａｔ． Corvo"))
        // A word that only starts as the marker does is a name, wide or not.
        assertEquals("Fake Band ｆｅａｔｈｅｒ Corvo", SongNames.withoutGuests("Fake Band ｆｅａｔｈｅｒ Corvo"))
        // The two names are read apart, as the plain marker's are, whatever the whole credit reads as.
        assertTrue(SongNames.artists("Fake Band ｆｅａｔ． Corvo").containsAll(setOf("fakeband", "corvo")))
        assertEquals(listOf("Ｆａｋｅ Ｂａｎｄ", "Ｃｏｒｖｏ"), SongNames.artistNames("Ｆａｋｅ Ｂａｎｄ ＆ Ｃｏｒｖｏ"))
        assertEquals(listOf("Fake Band (Corvo)"), SongNames.artistNames("Fake Band (Corvo)"))
        // Each wide separator splits as the plain one does.
        assertEquals(listOf("A", "B", "C", "D", "E", "F"), SongNames.artistNames("A＆B＋C，D／E　ｘ　F"))
        assertEquals(listOf("A", "B", "C", "D", "E", "F"), SongNames.artistNames("A&B+C,D/E x F"))
        // What follows a cut guest stays.
        assertEquals("Fake Band & Real Duo", SongNames.withoutGuests("Fake Band （feat. Corvo） & Real Duo"))
        assertEquals("Fake Band & Real Duo", SongNames.withoutGuests("Fake Band (feat. Corvo) & Real Duo"))
    }

    @Test
    fun aTitlesGuestMarkedInWideLettersIsCutAsInPlainOnes() {
        // Issue #1471: a title reads wide markers and brackets as a credit does, and keeps what's left as written.
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song（feat. Corvo）"))
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song （ｆｅａｔ． Corvo）"))
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song ｆｔ． Corvo"))
        assertEquals("Fake Song (Live)", SongNames.withoutFeaturing("Fake Song （ｆｅａｔ． Corvo） (Live)"))
        assertEquals("Ｆａｋｅ Ｓｏｎｇ（Live）", SongNames.withoutFeaturing("Ｆａｋｅ Ｓｏｎｇ（Live） ｆｅａｔ． Corvo"))
        // A wide bracket that opens no guest stays, and one after the marker is the guest's.
        assertEquals("Fake Song（Live）", SongNames.withoutFeaturing("Fake Song（Live）"))
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song feat. 나비（NAVi）"))
        // A title still has feet, in wide digits too.
        assertEquals("Song ２ ｆｔ． Under", SongNames.withoutFeaturing("Song ２ ｆｔ． Under"))
        assertEquals("Song 2 ft. Under", SongNames.withoutFeaturing("Song 2 ft. Under"))
    }

    @Test
    fun theWideGuestYouTubeMusicListedIsCut() {
        // The one real wide-bracketed guest in the committed matcher data.
        val page = GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/matcher/lemon-ja.json.gz"))).bufferedReader().readText()
        val title = "LEMON（feat. 重音テト）"
        assertTrue(page.contains("\"text\":\"$title\""))
        assertEquals("LEMON", SongNames.withoutFeaturing(title))
    }

    @Test
    fun aGuestMarkedInStyledLettersIsCutAsInPlainOnes() {
        // Issue #1472: a styled letter takes two UTF-16 letters, and reads as its plain one, in credits and titles.
        for (marker in listOf("𝐟𝐞𝐚𝐭.", "𝑓𝑒𝑎𝑡.", "𝖿𝖾𝖺𝗍.", "𝐟𝐭.", "𝘧𝘵.", "𝗳𝗲𝗮𝘁𝘂𝗿𝗶𝗻𝗴")) {
            assertEquals(marker, "Fake Band", SongNames.withoutGuests("Fake Band $marker Corvo"))
            assertEquals(marker, "Fake Song", SongNames.withoutFeaturing("Fake Song ($marker Corvo)"))
            assertEquals(marker, "Fake Song", SongNames.withoutFeaturing("Fake Song $marker Corvo"))
            assertEquals(marker, listOf("Fake Band", "Corvo"), SongNames.artistNames("Fake Band $marker Corvo"))
        }
        // "with" is no marker, styled or plain.
        for (with in listOf("with", "𝐰𝐢𝐭𝐡", "𝑤𝑖𝑡ℎ", "𝗐𝗂𝗍𝗁")) {
            assertEquals(with, "Fake Band $with Corvo", SongNames.withoutGuests("Fake Band $with Corvo"))
            assertEquals(with, "Fake Song $with Corvo", SongNames.withoutFeaturing("Fake Song $with Corvo"))
            assertEquals(with, listOf("Fake Band $with Corvo"), SongNames.artistNames("Fake Band $with Corvo"))
        }
        // Styled and plain letters mixed, in the names and in the marker; what's left is as written.
        assertEquals("𝐅𝐚𝐤𝐞 Band", SongNames.withoutGuests("𝐅𝐚𝐤𝐞 Band f𝐞a𝐭. 𝐂𝐨𝐫𝐯𝐨"))
        assertEquals(listOf("𝐅𝐚𝐤𝐞 Band", "𝐂𝐨𝐫𝐯𝐨"), SongNames.artistNames("𝐅𝐚𝐤𝐞 Band f𝐞a𝐭. 𝐂𝐨𝐫𝐯𝐨"))
        assertEquals("𝐅𝐚𝐤𝐞 Song𝟗", SongNames.withoutFeaturing("𝐅𝐚𝐤𝐞 Song （𝐟𝐭. 𝐂𝐨𝐫𝐯𝐨）𝟗"))
        // A styled word that only starts as the marker does is a name.
        assertEquals(listOf("𝐅𝐓𝐈𝐒𝐋𝐀𝐍𝐃"), SongNames.artistNames("𝐅𝐓𝐈𝐒𝐋𝐀𝐍𝐃"))
        // Every cut and split lands between [text]'s characters: no half of a pair is left.
        val written = listOf(
            SongNames.withoutGuests("🎸 𝐁𝐚𝐧𝐝 𝐟𝐞𝐚𝐭. 🎸"), SongNames.withoutFeaturing("🎸𝐒𝐨𝐧𝐠 (𝐟𝐭. 🎸)🎸"), SongNames.withoutGuests("𝐁𝐚𝐧𝐝 ™ 𝐟𝐭. ﬀ"),
        ) + SongNames.artistNames("🎸𝐁＆🎸 𝐟𝐭. 𝐂")
        assertEquals(listOf("🎸 𝐁𝐚𝐧𝐝", "🎸𝐒𝐨𝐧𝐠🎸", "𝐁𝐚𝐧𝐝 ™", "🎸𝐁", "🎸", "𝐂"), written)
        for (text in written) assertTrue(text, text.indices.all { at -> wholeLetter(text, at) })
    }

    /** Whether the letter at [at] in [text] is no half of a pair whose other half isn't there. */
    private fun wholeLetter(text: String, at: Int) = when {
        text[at].isHighSurrogate() -> text.getOrNull(at + 1)?.isLowSurrogate() == true
        text[at].isLowSurrogate() -> text.getOrNull(at - 1)?.isHighSurrogate() == true
        else -> true
    }

    /**
     * PR #1473's review: each matcher row reads its credit and title, so a reading costs about what main's did. Before,
     * each split or guest cut made a BreakIterator and copied the text twice more. Now each thread keeps one iterator, and
     * none is asked of letters that never join. Counted, not timed or weighed: coverage tools add their own bytes to each
     * call, and a JDK's iterator weighs a few dozen bytes, where Android's copies ICU's rules. Only this test's own threads
     * are counted, so another test's thread still reading names changes nothing.
     */
    @Test
    fun eachThreadMakesOneBreakIteratorForEveryNameItReads() {
        val made = java.util.concurrent.ConcurrentHashMap<Thread, Int>()
        val readers = List(2) {
            Thread {
                repeat(THREAD_READS) {
                    assertEquals(listOf("米津玄師", "Fake Band"), SongNames.artistNames("米津玄師 & Fake Band"))
                    assertEquals("米津玄師", SongNames.withoutGuests("米津玄師 ｆｅａｔ． Corvo"))
                }
            }
        }
        // Letters that never join make none.
        val plain = Thread { repeat(THREAD_READS) { SongNames.artistNames("Fake Band feat. Corvo") } }
        val ours = readers + plain
        val make = newClusters
        newClusters = { Thread.currentThread().takeIf { it in ours }?.let { made.merge(it, 1, Int::plus) }; make() }
        try {
            var failed: Throwable? = null
            for (thread in ours) thread.setUncaughtExceptionHandler { _, problem -> failed = problem }
            for (thread in ours) thread.start()
            for (thread in ours) thread.join()
            failed?.let { throw it }
        } finally {
            newClusters = make
        }
        assertEquals(readers.associateWith { 1 }, made.toMap())
    }

    /** The JDK's iterator reads all of a name each time it's told it, so it's told once however many places are asked of. */
    @Test
    fun aBreakIteratorIsToldANameOnce() {
        val told = mutableListOf<String>()
        val breaks = mutableListOf<Boolean>()
        val reader = Thread {
            val (one, other) = listOf("가 & 나", "다\u0301 & 라").map(::NarrowText)
            breaks += listOf(one.breaksAt(1), one.breaksAt(4), other.breaksAt(1), one.breaksAt(1))
        }
        val make = newClusters
        newClusters = { if (Thread.currentThread() === reader) Told(make(), told) else make() }
        try {
            reader.start()
            reader.join()
        } finally {
            newClusters = make
        }
        assertEquals(listOf(true, true, false, true), breaks)
        assertEquals(listOf("가 & 나", "다\u0301 & 라", "가 & 나"), told)
    }

    /** The iterator [own], with each text it's [told]. */
    private class Told(private val own: BreakIterator, private val told: MutableList<String>) : BreakIterator() {
        override fun setText(text: CharacterIterator) {
            told += (text.beginIndex until text.endIndex).map(text::setIndex).joinToString("")
            own.text = text
        }

        override fun getText(): CharacterIterator = own.text
        override fun first() = own.first()
        override fun last() = own.last()
        override fun next(count: Int) = own.next(count)
        override fun next() = own.next()
        override fun previous() = own.previous()
        override fun following(offset: Int) = own.following(offset)
        override fun current() = own.current()
    }

    /**
     * A name is read with no copy of it it never needs. Weighed as the bytes a read takes for each letter of a longer
     * name, so what a coverage tool adds to each call drops out, with both names written before any is weighed. A plain
     * name's read takes a byte a letter, for the names cut from it; one more copy of it would take one more.
     */
    @Test
    fun aNameIsReadWithoutCopiesItNeverNeeds() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val short = "Fake ${"a".repeat(SHORT)} & A & B feat. Corvo"
        val long = "Fake ${"a".repeat(LONG)} & A & B feat. Corvo"
        repeat(WARM_UP) {
            SongNames.artistNames(short)
            SongNames.artistNames(long)
        }
        fun bytesEach(credit: String): Long {
            val before = threads.currentThreadAllocatedBytes
            repeat(READS) { SongNames.artistNames(credit) }
            return (threads.currentThreadAllocatedBytes - before) / READS
        }
        val shortBytes = bytesEach(short)
        val longBytes = bytesEach(long)
        val each = (longBytes - shortBytes).toDouble() / (LONG - SHORT)
        assertTrue("$shortBytes B, $longBytes B: $each B a letter", each < MOST_BYTES_A_LETTER)
    }

    /**
     * Names read one after another on one thread, each with characters that join, are each read by their own text: read
     * as the name before, a place inside "&\u0301" or "👍🏽" would be where two characters meet, and split.
     */
    @Test
    fun namesReadOneAfterAnotherAreEachReadAsWritten() {
        val names = listOf(
            "米津玄師 & Fake Band" to listOf("米津玄師", "Fake Band"),
            "師&\u0301B" to listOf("師&\u0301B"),
            "عمرو & Band" to listOf("عمرو", "Band"),
            "👍&\u0301 Band" to listOf("👍&\u0301 Band"),
            "Ba\u0301nd & Gue\u0301st" to listOf("Ba\u0301nd", "Gue\u0301st"),
            "\u0928\u093F&\u0301\u0928" to listOf("\u0928\u093F&\u0301\u0928"),
        )
        repeat(2) { for ((credit, split) in names + names.reversed()) assertEquals(credit, split, SongNames.artistNames(credit)) }
    }

    /**
     * PR #1473's review: an "x" or a sign with no name before it is part of the first name, so a band named for one keeps
     * its whole name, in every width. Main split "X JAPAN" to "JAPAN" and "&TEAM" to "TEAM". A guest's "feat", "ft" or
     * "featuring" there says a guest, dotted or not, as on main.
     */
    @Test
    fun aSeparatorWithNoNameBeforeItIsPartOfTheFirstName() {
        val whole = listOf(
            "X JAPAN", "x japan", "  X JAPAN", "& Band", "&Band", "& B", "X Y", "+ Band", "/ Band", ", Band",
            "Ｘ ＪＡＰＡＮ", "\uD835\uDC17 \uD835\uDC09\uD835\uDC00\uD835\uDC0F\uD835\uDC00\uD835\uDC0D", "Ⅹ JAPAN", "Ⓧ JAPAN",
            "\u3000Ｘ ＪＡＰＡＮ", "＆ Band",
            // A control character before it is no name, as trimming reads it, though the pattern reads it as no space.
            "\u001CX JAPAN",
        )
        for (credit in whole) assertEquals(credit, listOf(credit.trim()), SongNames.artistNames(credit))
        // A guest's marker says a guest, not a name: a credit of only a guest is the guest, as on main, and "featuring" is
        // one marker, where main read "uring Corvo". And a credit of only separators names no one, so nothing searches for "&".
        for (credit in listOf(
            "feat. Corvo", "Ft. Corvo", "ft.Corvo", "  feat. Corvo", "ｆｅａｔ． Corvo", "Featuring. Corvo", "feat Corvo", "ft Corvo",
            "featuring Corvo", "ＦＴ Corvo", "\u001Cft Corvo",
        )) {
            assertEquals(credit, listOf("Corvo"), SongNames.artistNames(credit))
        }
        assertEquals(listOf("Island"), SongNames.artistNames("FT Island"))
        assertEquals(listOf("FTISLAND"), SongNames.artistNames("FTISLAND"))
        for (credit in listOf("&", " & ", "ft", "FEAT.", "＆", ",", "\u001C&")) assertEquals(credit, emptyList<String>(), SongNames.artistNames(credit))
        assertEquals(setOf("corvo", "featcorvo"), SongNames.artists("feat. Corvo"))
        assertEquals(setOf("corvo", "featcorvo"), SongNames.artists("feat Corvo"))
        assertEquals(setOf("corvo", "ftcorvo"), SongNames.artists("ft Corvo"))
        // Names after it are split as before, the first with the separator in it.
        assertEquals(listOf("X JAPAN", "Guest"), SongNames.artistNames("X JAPAN & Guest"))
        assertEquals(listOf("Ｘ ＪＡＰＡＮ", "Guest"), SongNames.artistNames("Ｘ ＪＡＰＡＮ ｆｅａｔ． Guest"))
        assertEquals(listOf("& Band", "Guest"), SongNames.artistNames("& Band & Guest"))
        assertEquals(listOf("Band", "Guest"), SongNames.artistNames("Band x Guest"))
    }

    @Test
    fun noCutOrSplitLeavesACombiningMarkAlone() {
        // A sign or a marker with a mark on it, "&\u0301" or "feat.\u0301", is another letter: no separator, and no guest.
        for (credit in listOf("Band &\u0301 Guest", "Band &\u0300 Guest", "Band ＆\u0301 Guest", "Band ,\u0301 Guest", "Band ，\u0301 Guest", "Band feat.\u0301 Guest", "Band ｆｅａｔ．\u0301 Guest", "Band ft\u0301 Guest")) {
            assertEquals(credit, listOf(credit), SongNames.artistNames(credit))
            assertEquals(credit, credit, SongNames.withoutGuests(credit))
            assertEquals(credit, credit, SongNames.withoutFeaturing(credit))
        }
        // A guest's bracket with a mark on it closes no guest: the mark would land on the letter before the cut.
        for (title in listOf("Band (feat. Guest)\u0301 Live", "Band （feat. Guest）\u0301 Live", "Band (\u0301feat. Guest) Live")) {
            assertEquals(title, title, SongNames.withoutGuests(title))
            assertEquals(title, title, SongNames.withoutFeaturing(title))
        }
        // A mark on a letter of a name, wide or plain, stays with its letter.
        assertEquals(listOf("Ｂａ\u0301ｎｄ", "Gue\u0301st"), SongNames.artistNames("Ｂａ\u0301ｎｄ ＆ Gue\u0301st"))
        assertEquals("Ｂａ\u0301ｎｄ", SongNames.withoutGuests("Ｂａ\u0301ｎｄ ｆｅａｔ． Gue\u0301st"))
        assertEquals("Ba\u0301nd", SongNames.withoutFeaturing("Ba\u0301nd （feat. Gue\u0301st）"))
        // An emoji of several, joined, stays whole by a separator.
        assertEquals(listOf("\uD83E\uDDD1\u200D\uD83C\uDFA4", "Guest"), SongNames.artistNames("\uD83E\uDDD1\u200D\uD83C\uDFA4 ＆ Guest"))
        // No name or cut starts or ends inside a cluster.
        val written = SongNames.artistNames("Ｂａ\u0301ｎｄ ＆\u0301 Q, Y\u0301 ｆｔ． Z") + SongNames.withoutGuests("Band ｆｅａｔ．\u0301 Z （feat. Y）")
        assertEquals(listOf("Ｂａ\u0301ｎｄ ＆\u0301 Q", "Y\u0301", "Z", "Band ｆｅａｔ．\u0301 Z"), written)
        // "\r\n" go as one character, but a line break is no mark: a title is cut between them, as main cut it.
        assertEquals("Song 2\r", SongNames.withoutFeaturing("Song 2\r\nFeat X"))
        assertEquals("Song 2\r", SongNames.withoutFeaturing("Song 2\r\nｆｅａｔ． X"))
        assertEquals(listOf("Band", "Guest"), SongNames.artistNames("Band\r\n＆ Guest"))
        assertEquals(listOf("Band\r\n＆\u0301 Guest"), SongNames.artistNames("Band\r\n＆\u0301 Guest"))
        for (text in written) assertTrue(text, Character.getType(text.first()) != Character.NON_SPACING_MARK.toInt())
        // A sign that goes with the letter after it, as U+0600 does, keeps a separator or a guest's space from being one.
        assertEquals(listOf("Band؀ & Guest"), SongNames.artistNames("Band؀ & Guest"))
        assertEquals("Band؀ (feat. Guest)", SongNames.withoutGuests("Band؀ (feat. Guest)"))
        assertEquals("Band؀ ｆｅａｔ． Guest", SongNames.withoutGuests("Band؀ ｆｅａｔ． Guest"))
        // A guest cut from the very start, or a separator that ends the credit, is at a character's edge: the text's own.
        assertEquals("Song", SongNames.withoutFeaturing("(feat. Guest) Song").trim())
        assertEquals("Song", SongNames.withoutFeaturing("（ｆｅａｔ． Guest） Song").trim())
        assertEquals(listOf("Band"), SongNames.artistNames("Band &"))
        assertEquals(listOf("Ｂａｎｄ"), SongNames.artistNames("Ｂａｎｄ ＆"))
    }

    @Test
    fun aGuestMarkerSetOffByANoBreakSpaceIsCutAsByASpace() {
        // U+00A0, a no-break space, reads as a space whether it's read as itself or as NFKC reads it.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band\u00A0feat.\u00A0Corvo"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band\u00A0ｆｅａｔ．\u00A0Corvo"))
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song\u00A0feat.\u00A0Corvo"))
        assertEquals("Fake Song", SongNames.withoutFeaturing("Fake Song\u00A0（feat.\u00A0Corvo）"))
        assertEquals(listOf("Fake Band", "Corvo"), SongNames.artistNames("Fake Band\u00A0ft.\u00A0Corvo"))
    }

    @Test
    fun aWideBracketThatEndsTheTextOpensNoGuest() {
        // Nothing, or only spaces, after a wide bracket: there's no marker to read, and the text stays.
        for (text in listOf("Fake Band （", "Fake Band ［", "Fake Band （\u3000", "Fake Band （ ", "ｆｅａｔ． （")) {
            assertEquals(text, text, SongNames.withoutGuests(text))
            assertEquals(text, text, SongNames.withoutFeaturing(text))
        }
        // A guest's bracket that never closes is no guest's, as "Fake Band (feat" isn't.
        assertEquals("Fake Band (feat", SongNames.withoutGuests("Fake Band (feat"))
        assertEquals("Fake Band （feat", SongNames.withoutGuests("Fake Band （feat"))
    }

    @Test
    fun aWideBracketInAGuestsNameIsPartOfTheGuest() {
        // A wide bracket wraps a guest only when the marker opens it; after the marker it's the guest's own.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band feat. 나비（NAVi）"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band (feat. 나비（NAVi）)"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band （feat. 나비（NAVi））"))
        assertEquals("Other Band", SongNames.withoutGuests("Other Band feat. Corvo［Alias／Guest］"))
        assertEquals("Other Band", SongNames.withoutGuests("Other Band ｆｅａｔ． Corvo［Alias／Guest］"))
        // A wide bracket that closes none, or wraps no guest, stays as it was.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band feat. Corvo）"))
        assertEquals("Fake Band（Live） & Duo", SongNames.withoutGuests("Fake Band（Live） & Duo"))
        assertEquals("Fake Band（Live）", SongNames.withoutGuests("Fake Band（Live） （feat. Corvo）"))
        assertEquals("Fake Band （ Real）", SongNames.withoutGuests("Fake Band （ Real） （　feat. Corvo）"))
        // A wide bracket that opens a word that only starts as the marker does is the guest's: "（feather）" is no guest.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band feat. Corvo （feather）"))
    }

    @Test
    fun aGuestMarkerIsAWholeWordInEveryWidth() {
        // "feat", "ft" and "featuring" are markers only before a dot, a space, a bracket or the end.
        for (credit in listOf("FTISLAND", "ＦＴＩＳＬＡＮＤ", "FT아일랜드", "ＦＴ아일랜드", "ＦＴIsland", "Feather Band", "ｆｅａｔｈｅｒ Band")) {
            assertEquals(credit, listOf(credit), SongNames.artistNames(credit))
            assertEquals(credit, credit, SongNames.withoutGuests(credit))
            assertEquals(credit, credit, SongNames.withoutGuests("($credit)").removeSurrounding("(", ")"))
        }
        for (marker in listOf("feat.", "feat", "ft.", "ft", "featuring", "ｆｅａｔ．", "ＦＴ", "ｆｅａｔｕｒｉｎｇ", "(feat.", "（featuring")) {
            val credit = "Fake Band $marker Corvo"
            assertEquals(credit, listOf("Fake Band", "Corvo"), SongNames.artistNames(credit).map { it.trim('(', '（', ' ') })
            assertEquals(credit, "Fake Band", SongNames.withoutGuests(if ('(' in marker || '（' in marker) "$credit)" else credit))
        }
        assertEquals(listOf("Fake Band", "Corvo"), SongNames.artistNames("Fake Band featuring Corvo"))
        assertEquals(listOf("Fake Band", "Corvo"), SongNames.artistNames("Fake Band ft.Corvo"))
        assertEquals(listOf("Fake Band", "(Corvo)"), SongNames.artistNames("Fake Band ft(Corvo)"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band (feat)"))
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band [ft]"))
        assertEquals(listOf("Fake Band"), SongNames.artistNames("Fake Band ft"))
    }

    @Test
    fun aCreditWithAWideGuestMarkerLeadsAsThePlainOneDoes() {
        val pairs = listOf(
            "Other Band feat. Corvo" to "Fake Band feat. Corvo",
            "Other Band (feat. Corvo)" to "Fake Band (feat. Corvo)",
            "Corvo" to "Fake Band feat. Corvo",
            "Corvo Lantern" to "Fake Band feat. Corvo",
            "Corvo Lantern" to "Fake Band (feat. Corvo)",
            "Fake Band feat. Corvo" to "Fake Band",
            "Fake Band feat. Corvo" to "Fake Band feat. Other",
            "Fake Band (feat. Corvo)" to "Fake",
            "Fake Band & Corvo" to "Corvo Lantern",
        )
        for ((name, credit) in pairs) {
            val plain = SongNames.leadInside(name, credit)
            val wideName = wide(name)
            val wideCredit = wide(credit)
            assertEquals("$name / $credit", plain, SongNames.leadInside(wideName, wideCredit))
            assertEquals("$name / $credit", plain, SongNames.leadInside(name, wideCredit))
            assertEquals("$name / $credit", plain, SongNames.leadInside(wideName, credit))
        }
    }

    /** [credit] with its guest marker, brackets and "&" written in wide letters. */
    private fun wide(credit: String) = credit.replace("feat.", "ｆｅａｔ．").replace("(", "（").replace(")", "）").replace("&", "＆")

    @Test
    fun aGuestInsideALongerNameIsNoLeadInsideIt() {
        // A lead written inside the other lead counts in either direction.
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
        for (join in listOf(" with ", " WITH ", " vs. ", " Vs. ", " vs ", " versus ", " Versus ", " con ", " Con ", " × ", "×", " ｗｉｔｈ ", " ｖｓ． ", " v. ")) {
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
        assertTrue(SongNames.sameArtist("!!!", "!!!"))
        assertTrue(SongNames.sameArtist("Corvo", "★★★"))
        assertFalse(SongNames.sameArtist("!!!", "Corvo"))
        assertFalse(SongNames.sameArtist("Corvo", "Fake Duo with Corvo Lantern"))
        assertTrue(SongNames.sameArtist("Corvo", "Corvo Lantern"))
        // An empty name proves nothing. An empty credit fits any artist.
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
        // Nor does the note after them make two of them one.
        assertTrue(SongNames.wordsMatch("÷ (Live)", "÷ - Live"))
        assertFalse(SongNames.wordsMatch("÷ (Live)", "+ (Live)"))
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

    @Test
    fun asciiGuestMarkersWithAFullWidthDotMatchWithoutFeaturing() {
        for (title in listOf("Song feat． A", "Song ft． A")) {
            assertEquals(title, "Song", SongNames.withoutFeaturing(title))
            assertEquals(title, "Song", SongNames.withoutEditionTag(title))
        }
    }

    @Test
    fun aWideRecordingBracketAfterAClosedAsciiBracketStillNormalizes() {
        assertEquals("Song (Part 1)（Remix）", SongNames.withoutFeaturing("Song (Part 1) ft. X（Remix）"))
        assertEquals("Song", SongNames.withoutFeaturing("Song (feat. X（Remix）)"))
    }

    private companion object {
        const val WARM_UP = 5_000
        const val READS = 1_000
        const val THREAD_READS = 100

        const val SHORT = 100
        const val LONG = 1_100

        /** Bytes a read takes for each letter of a plain name, at most: 1 now, for the names cut from it, and 2 with a copy. */
        const val MOST_BYTES_A_LETTER = 1.5
    }
}

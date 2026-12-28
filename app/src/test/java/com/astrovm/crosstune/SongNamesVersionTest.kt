package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class SongNamesVersionTest {
    /** A change that loops for good fails a test here in seconds, not at the mutation run's far longer limit. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(10)

    @Test
    fun aNameThatIsOnlyAVersionNamesNoSong() {
        for (name in listOf("Live", "En Vivo", "ao vivo", "Acoustic Version", "ライブ", "커버")) {
            assertTrue(name, SongNames.isOnlyAVersion(name))
        }
        for (name in listOf("", "凧", "En", "Version", "Live Forever", "Piano Man", "ライブハウス", "Mystery Girl")) {
            assertFalse(name, SongNames.isOnlyAVersion(name))
        }
    }

    @Test
    fun aWrittenGuestStopsBeforeASpacedDash() {
        for (tag in listOf(" - Live", " - Remix", "  – Ｌｉｖｅ", "　－　Ｒｅｍｉｘ", " — Live (2019 Remaster)")) {
            for (guest in listOf("feat. A", "ｆｔ． A-B", "𝐟𝐞𝐚𝐭. 𝐀")) {
                assertEquals("𝐒ｏｎｇ$tag", SongNames.withoutFeaturing("𝐒ｏｎｇ $guest$tag"))
            }
        }
        assertEquals("𝐒ｏｎｇ　－　Ｒｅｍｉｘ", SongNames.withoutEditionTag("𝐒ｏｎｇ feat. 𝐀　－　Ｒｅｍｉｘ"))
        assertEquals("Song - Remix", SongNames.withoutEditionTag("Song feat. A - Remix"))
        assertEquals("Song - Live", SongNames.withoutEditionTag("Song feat. A - Live"))
        assertEquals("Song", SongNames.withoutFeaturing("Song ft. A -B"))
        assertEquals("Song", SongNames.withoutFeaturing("Song ft. A- B"))
        assertEquals("Song - Side B", SongNames.withoutFeaturing("Song ft. A - Side B"))
        assertEquals("Song【Live】 - Remaster", SongNames.withoutFeaturing("Song ft. A【Live】 - Remaster"))
        assertEquals("Song〔Live〕", SongNames.withoutFeaturing("Song ft. A〔Live〕"))
        assertEquals("Song", SongNames.withoutEditionTag("Song ft. A【2019 Remaster】"))
        assertEquals("Band", SongNames.withoutGuests("Band feat. A【B】"))
        assertEquals("Song【Live】", SongNames.withoutEditionTag("Song ft. A【Live】 - Remaster"))
        assertFalse(SongNames.sameVersion("Song ft. A【Live】 - Remaster", "Song"))
        assertTrue(SongNames.sameVersion("Song ft. A【Live】 - Remaster", "Song (Live)"))
        assertEquals("Song - Part 1", SongNames.withoutEditionTag("Song feat. A - Part 1 - 2019 Remaster"))
        assertEquals("Song (Live)", SongNames.withoutEditionTag("Song ft. X — Remastered (Live)"))
        assertEquals("Song - Part 1 (Live)", SongNames.withoutEditionTag("Song ft. X - Part 1 (Live)"))
        assertEquals("Song - Live Remaster (Mono)", SongNames.withoutFeaturing("Song ft. X - Live Remaster (Mono)"))
        assertEquals("Band", SongNames.withoutGuests("Band ft. A - B"))
    }

    @Test
    fun anyDashAfterAGuestReadsAsAHyphenForTheEditionBeforeABracket() {
        assertEquals("Song - Remastered", SongNames.withoutFeaturing("Song ft. X - Remastered"))
        assertEquals("Song (Live)", SongNames.withoutFeaturing("Song ft. X - — Remastered (Live)"))

        // A second dash starts another tag, and what's left at the dash is read for guests again. The browser extension
        // reads these alike.
        val read = listOf(
            "Song ft. X － Album Version (Live)", "Love ft. 后来 － Album Version【Instrumental】", "Song ft. X — Remastered—2011 (Live)",
            "Song ft. X - Remastered — Live (Mono)", "Song ft. X - Remastered － Live (Mono)", "Song ft. A - Hate ［Official Video］ ft. B",
        ).associateWith(SongNames::withoutFeaturing)
        assertEquals(
            mapOf(
                "Song ft. X － Album Version (Live)" to "Song (Live)", "Love ft. 后来 － Album Version【Instrumental】" to "Love【Instrumental】",
                "Song ft. X — Remastered—2011 (Live)" to "Song (Live)", "Song ft. X - Remastered — Live (Mono)" to "Song - Remastered — Live (Mono)",
                "Song ft. X - Remastered － Live (Mono)" to "Song - Remastered － Live (Mono)",
                "Song ft. A - Hate ［Official Video］ ft. B" to "Song - Hate ［Official Video］",
            ),
            read,
        )
        // An em dash right after the spaces that start a tag is a letter of it; within the tag, it ends it however it's spaced.
        assertEquals("Song", SongNames.withoutEditionTag("Song ( — 2011 Remaster)"))
        assertEquals("Song (Remastered —2011)", SongNames.withoutEditionTag("Song (Remastered —2011)"))
    }

    @Test
    fun aTakeOrAnEditionInWideBracketsEndsAGuestWrittenOutAndAnotherNameIsTheGuests() {
        // As "(Remix)" does, a wide bracket that says which recording it is ends a guest written out before it, whatever
        // letters mark the guest. One that names no recording is the guest's other name, and goes with the guest.
        val read = listOf(
            "Song ft. X（Remix）", "Song feat. X （Live）", "Song ft. X［Remix］", "Song ft. X（ライブ）", "Song ft. X（Remastered 2011）",
            "Song ｆｔ． X（Remix）", "Song 𝐟𝐞𝐚𝐭. X（Live）", "Song ft. X（Remix） - Remastered 2011", "Song ft. X - Remastered（Live）",
            "Song ft. 나비（NAVi）（Remix）", "Song) ft. X（Remix）",
            "Song ft. X（Live ﹙2011﹚）", "Song ft. X（Live ⑴）",
            "Fake Song feat. 나비（NAVi）", "Song ｆｔ． 나비（NAVi）", "Song ft. X［Alias］", "Song ft. X（Live Forever）",
            // Only a bracket of its own kind closes it, with no other between, and only a wide one of those shapes.
            "Song ft. X（Remix", "Song ft. X［Remix）", "Song ft. X（Re(mix）", "Song ft. X﹙Remix﹚", "Song ft. X（Remastered—2011）",
            // Inside a bracket, a wide one is the guest's, whatever it holds.
            "Song【feat. 나비（NAVi）】", "Song（feat. 나비（NAVi））", "Song (feat. X（Remix）)", "Song ft. A (Live ft. B（Remix）)",
        ).associateWith(SongNames::withoutFeaturing)
        assertEquals(
            mapOf(
                "Song ft. X（Remix）" to "Song（Remix）", "Song feat. X （Live）" to "Song （Live）", "Song ft. X［Remix］" to "Song［Remix］",
                "Song ft. X（ライブ）" to "Song（ライブ）", "Song ft. X（Remastered 2011）" to "Song（Remastered 2011）",
                "Song ｆｔ． X（Remix）" to "Song（Remix）", "Song 𝐟𝐞𝐚𝐭. X（Live）" to "Song（Live）",
                "Song ft. X（Remix） - Remastered 2011" to "Song（Remix） - Remastered 2011", "Song ft. X - Remastered（Live）" to "Song（Live）",
                "Song ft. 나비（NAVi）（Remix）" to "Song（Remix）", "Song) ft. X（Remix）" to "Song)（Remix）",
                "Song ft. X（Live ﹙2011﹚）" to "Song", "Song ft. X（Live ⑴）" to "Song（Live ⑴）",
                "Fake Song feat. 나비（NAVi）" to "Fake Song", "Song ｆｔ． 나비（NAVi）" to "Song", "Song ft. X［Alias］" to "Song",
                "Song ft. X（Live Forever）" to "Song",
                "Song ft. X（Remix" to "Song", "Song ft. X［Remix）" to "Song", "Song ft. X（Re(mix）" to "Song(mix）",
                "Song ft. X﹙Remix﹚" to "Song", "Song ft. X（Remastered—2011）" to "Song",
                "Song【feat. 나비（NAVi）】" to "Song", "Song（feat. 나비（NAVi））" to "Song", "Song (feat. X（Remix）)" to "Song",
                "Song ft. A (Live ft. B（Remix）)" to "Song (Live ft. B（Remix）)",
            ),
            read,
        )
        // The edition cut reads a wide bracket as the ASCII one, as before: there a guest ends at any.
        assertEquals("Song（Remix）", SongNames.withoutEditionTag("Song ft. X（Remix）"))
        assertEquals("Fake Song（NAVi）", SongNames.withoutEditionTag("Fake Song feat. 나비（NAVi）"))
        assertEquals("Song", SongNames.withoutEditionTag("Song ft. X（Remastered 2011）"))
        // A credit's guest keeps what follows it in a wide bracket, a take's name or not: "（Remix）" may be another name.
        assertEquals("Fake Band", SongNames.withoutGuests("Fake Band feat. Corvo（Remix）"))
    }

    @Test
    fun editionTagsReadWideAndStyledGuestsAndKeepTheSongsOwnLetters() {
        for (guest in listOf("（ｆｅａｔ． Guest）", "(𝐟𝐞𝐚𝐭. Guest)", "［ＦＴ． Guest］", "𝐟𝐞𝐚𝐭. Guest")) {
            assertEquals(guest, "Ｓｏｎｇ", SongNames.withoutEditionTag("Ｓｏｎｇ $guest (2019 Remaster)"))
            assertEquals(guest, "Song (Live)", SongNames.withoutEditionTag("Song (Live) $guest"))
        }
        assertEquals("Song", SongNames.withoutEditionTag("Song （ｆｅａｔ． Guest (𝐟𝐭. B)）"))
        assertEquals("Song", SongNames.withoutEditionTag("Song (fｅat. Guest)"))
        for (title in listOf("6 ｆｔ． Under", "Song （ｆｅａｔｈｅｒ）", "（ｆｅａｔ． Guest）", "Song （ｆｅａｔ． Guest）́")) {
            assertEquals(title, title, SongNames.withoutEditionTag(title))
        }
    }

    @Test
    fun aTitleThatSaysItsACoverNamesItsSong() {
        assertEquals(SongNames.Covered("Bring Me to Life", null), SongNames.coverOf("Bring Me to Life (Cyberpunk Shamisen Cover)"))
        assertEquals(SongNames.Covered("Creep", null), SongNames.coverOf("Creep - Acoustic Cover"))
        assertEquals(SongNames.Covered("アイドル", null), SongNames.coverOf("アイドル【歌ってみた】"))
        assertEquals(SongNames.Covered("Zombie", "The Cranberries"), SongNames.coverOf("Zombie (Originally Performed by The Cranberries) [Karaoke]"))
        assertEquals(SongNames.Covered("Halo", "Beyoncé"), SongNames.coverOf("Halo (Made Famous by Beyoncé)"))
        // A karaoke label's "Made Popular By" is left as it was: whether its tracks show the song's words is still to be decided (Issue #922).
        assertNull(SongNames.coverOf("Song (Made Popular By Singer) [Instrumental Version]"))
        // A song named with the word is the artist's own, as is a tag that's all there is.
        for (own in listOf("Cover Me", "Undercover (Remix)", "Cover Girl - Live", "(Cover)")) assertNull(own, SongNames.coverOf(own))
    }

    @Test
    fun aCoverTagMayHoldATagOfItsOwn() {
        for (title in listOf("Song (Acoustic Cover (Live))", "Song (Cover [Acoustic])", "Song [Cover (Piano)]")) {
            assertEquals(title, SongNames.Covered("Song", null), SongNames.coverOf(title))
        }
        // A bracket that never closes is read from the first one to the first close, as it always was.
        for (title in listOf("Song (Acoustic Cover (Live)", "Song (Cover()")) assertEquals(title, SongNames.Covered("Song", null), SongNames.coverOf(title))
        // Whose song it is ends where that tag starts.
        assertEquals(SongNames.Covered("Song", "Artist"), SongNames.coverOf("Song (In the Style of Artist (Live))"))
    }

    @Test
    fun aTitleThatSaysNoOneSingsInItSaysItsInstrumental() {
        // The list scripts/songcheck/instrumental_rules.py is tested against too, so both read titles alike.
        val titles = checkNotNull(javaClass.getResource("/instrumental-titles.tsv")) { "Expected javaClass.getResource(\"/instrumental-titles.tsv\") to be non-null" }.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        for (line in titles) {
            val (says, title) = line.split("\t")
            val artist = line.split("\t").getOrElse(2) { "" }
            assertEquals(line, says == "yes", SongNames.saysInstrumental(title, artist))
        }
    }

    @Test
    fun anAlbumOfInstrumentalsSaysSo() {
        for (album in listOf("Album (Instrumentals)", "Album (Instrumental Version)", "Album - Instrumental", "Album (Off Vocal Ver.)", "专辑 (伴奏版)", "Ａｌｂｕｍ （Ｉｎｓｔｒｕｍｅｎｔａｌｓ）",
            // Review of PR #919: short forms as a whole tag, and tracks to sing over.
            "Album (Inst.)", "Album (MR)", "Album (Karaoke Version)", "Album (Backing Tracks)")) {
            assertTrue(album, SongNames.albumOfInstrumentals(album))
        }
        // "Inst." and "MR" are short for other words too, and a word holding "instrumental" is another word.
        for (album in listOf("Album", "", "Live at MIT Inst.", "Mr. Album", "Instrumentalists")) assertFalse(album, SongNames.albumOfInstrumentals(album))
        // With other words in its tag, a short form says something else; with "Ver." alone it still says so.
        assertFalse(SongNames.albumOfInstrumentals("Album (Inst. Tokyo)"))
        assertTrue(SongNames.albumOfInstrumentals("Album (Inst. Ver.)"))
    }

    @Test
    fun anAlbumNumberCannotSupplyTheSongsPart() {
        val requested = "Song feat. Rae - Part 1"
        assertFalse(SongNames.sameVersion(requested, "Song feat. Rae - Part 2", "Hits 1"))
        assertFalse(SongNames.sameVersion("Song (Pt. 1)", "Song", "Hits Pt. 1"))
        assertFalse(SongNames.sameVersion(requested, "Song (Part 2)", "Song (Part 1)"))
        assertTrue(SongNames.sameVersion(requested, "Song", "Song (Part 1)"))
        assertTrue(SongNames.sameVersion("Song (Pt. 1)", "Song (Remastered)", "Song - Pt. 1"))
        assertFalse(SongNames.sameVersion(requested, "Song - Part 2 (Remix 1)", "Hits"))
        assertTrue(SongNames.sameVersion(requested, "Song (Part 1) (Remastered)", "Hits"))
        assertTrue(SongNames.sameVersion("Song (Pt. 1) (Live)", "Song - Pt. 1", "Live"))
    }

    @Test
    fun aVersionSaidOtherwiseIsTheSameVersion() {
        val remix = "Twilight Bay City (Remix)"
        assertTrue(SongNames.sameVersion(remix, "Twilight Bay City (Remix)"))
        // In a tag of its own, or its album.
        assertTrue(SongNames.sameVersion(remix, "Twilight Bay City (2022 Remix)"))
        assertTrue(SongNames.sameVersion(remix, "Twilight Bay City", "NEVER ENDING SUMMER REMIX"))
        assertTrue(SongNames.sameVersion(remix, "Twilight Bay City - Remix"))
        // "Ver." is short for "Version".
        assertTrue(SongNames.sameVersion("Cupid - Twin Ver.", "Cupid (Twin Version)"))
        assertTrue(SongNames.sameVersion("Cupid (Twin Version)", "Cupid", "Twin Ver."))
        assertFalse(SongNames.sameVersion("Cupid - Twin Ver.", "Cupid (Twin)"))
        // A remaster isn't another version, either way round.
        assertTrue(SongNames.sameVersion("Asphalt Lady (2018 Remix) (2024 Remaster)", "Asphalt Lady", "Never Ending Summer Remix 2018"))
        // The original, or another song, isn't it.
        assertFalse(SongNames.sameVersion(remix, "Twilight Bay City", "NEVER ENDING SUMMER"))
        assertFalse(SongNames.sameVersion(remix, "Twilight Bay City"))
        assertFalse(SongNames.sameVersion(remix, "Midnight Bay City (Remix)"))
        assertFalse(SongNames.sameVersion("Song (Live)", "Song (Remix)", "Remixes"))
        // Without a version in the name, only the same name is.
        assertFalse(SongNames.sameVersion("Song", "Song (Remix)"))
    }

    @Test
    fun theGuestsATitleCreditsAreTheSongsArtistsToo() {
        assertEquals("The Walkers feat. A Singer", SongNames.withGuests("The Walkers", "River Road (feat. A Singer)"))
        assertEquals("The Walkers feat. A Singer & Another feat. Third", SongNames.withGuests("The Walkers", "River Road [ft A Singer & Another] (Featuring Third)"))
        assertTrue(SongNames.leadInside("A Singer", SongNames.withGuests("The Walkers", "River Road (feat. A Singer)")))
        // No guests, or a word that only starts like one.
        assertEquals("The Walkers", SongNames.withGuests("The Walkers", "River Road (Live)"))
        assertEquals("The Walkers", SongNames.withGuests("The Walkers", "River Road (Feathers)"))
    }

    @Test
    fun aNameWithSomeKanjiAsChinaWritesThemIsTheSameButForThem() {
        assertTrue(SongNames.sameButKanji("終わらない歌", "终わらない歌"))
        assertTrue(SongNames.sameButKanji("僕の右手", "仆の右手 (Remastered 2018)"))
        // Kana, or a letter, for a kanji isn't a way to write it.
        assertFalse(SongNames.sameButKanji("終わらない歌", "おわらない歌"))
        assertFalse(SongNames.sameButKanji("Song", "Sung"))
        // Nor is a name mostly other kanji, or longer.
        assertTrue(SongNames.sameButKanji("黄金時代", "黄金时代"))
        assertFalse(SongNames.sameButKanji("東京物語", "南京文語"))
        assertFalse(SongNames.sameButKanji("東京物語", "南京故事"))
        assertFalse(SongNames.sameButKanji("終わらない歌", "终わらない歌声"))
        // "𠮷" is a kanji too, of two characters.
        assertTrue(SongNames.sameButKanji("𠮷原ラメント", "吉原ラメント"))
        assertTrue(SongNames.sameButKanji("吉原ラメント", "𠮷原ラメント"))
        assertFalse(SongNames.sameButKanji("𠮷原", "吉原"))
    }

    @Test
    fun aGuestWrittenOutInTheTitleIsLeftOutLikeOneInBrackets() {
        // Searched with its guest, Qobuz lists only tribute albums for Despacito, and says it hasn't the song.
        assertEquals("Despacito", SongNames.withoutEditionTag("Despacito ft. Daddy Yankee"))
        assertEquals("Song", SongNames.withoutEditionTag("Song feat Someone"))
        assertEquals("Song", SongNames.withoutEditionTag("Song FEATURING Someone & Other"))
        assertEquals("Song", SongNames.withoutEditionTag("Song (feat. Someone)"))
        // The recording's other marks stay, and a length isn't a guest, nor is a word that starts the same.
        assertEquals("Song (Live)", SongNames.withoutEditionTag("Song ft. Someone (Live)"))
        assertEquals("6 ft. Under", SongNames.withoutEditionTag("6 ft. Under"))
        assertEquals("Feats of Strength", SongNames.withoutEditionTag("Feats of Strength"))
        assertEquals("Despacito Luis Fonsi", searchQuery(MusicMetadata("Despacito ft. Daddy Yankee", "Luis Fonsi")))
        // Only an album says a remaster by words alone.
        assertEquals("Hits Band", searchQuery(MusicMetadata("Hits Remastered 2007", "Band", type = ItemType.ALBUM)))
        assertEquals("Hits Remastered 2007 Band", searchQuery(MusicMetadata("Hits Remastered 2007", "Band")))
    }

    /** Deezer writes a remaster after an album's name with nothing between them. */
    @Test
    fun anAlbumsRemasterIsSaidInBrackets() {
        for ((album, name) in listOf(
            "Canción Animal Remastered" to "Canción Animal (Remastered)",
            " El Rito  remasterizado 2007 " to "El Rito (remasterizado 2007)",
            "Remastered" to "Remastered",
            "Hits - Remastered" to "Hits - Remastered",
            "Hits (2007 Remaster)" to "Hits (2007 Remaster)",
            "Hits Remastered Again" to "Hits Remastered Again",
            "Hits Remaster2007" to "Hits Remaster2007",
        )) {
            assertEquals(album, name, SongNames.albumWithItsEdition(album))
        }
    }

    @Test
    fun aVideosMarkIsLeftOutSoASearchFindsTheSong() {
        // With it, Qobuz's store lists nothing at all for Gangnam Style, and 60 without.
        assertEquals("GANGNAM STYLE(강남스타일)", SongNames.withoutEditionTag("GANGNAM STYLE(강남스타일) M/V"))
        assertEquals("Song", SongNames.withoutEditionTag("Song (M/V)"))
        assertEquals("Song", SongNames.withoutEditionTag("Song [m/v]"))
        assertEquals("M/V", SongNames.withoutEditionTag("M/V"))
    }

    @Test
    fun whatFilmOrShowASongIsOfNamesNoOtherRecording() {
        assertEquals("小幸運", SongNames.withoutEditionTag("小幸運 (電影《我的少女時代》主題曲)"))
        assertEquals("光年之外", SongNames.withoutEditionTag("光年之外 (电影《Passengers》中国区主题曲)"))
        assertEquals("Lemon", SongNames.withoutEditionTag("Lemon (ドラマ『アンナチュラル』主題歌)"))
        assertEquals("Stay With Me", SongNames.withoutEditionTag("Stay With Me (From \"Goblin\" OST)"))
        assertEquals("Song", SongNames.withoutEditionTag("Song - Theme Song from Show"))
        assertTrue(SongNames.same("小幸運 (電影《我的少女時代》主題曲)", "小幸運(我的少女時代電影主題曲)"))
        // Words in a title aren't such a note: "Lost" isn't "OST", and a remix of the film's song is another recording.
        assertEquals("Song (Lost Love)", SongNames.withoutEditionTag("Song (Lost Love)"))
        assertEquals("Song (OST Remix)", SongNames.withoutEditionTag("Song (OST Remix)"))
    }

    @Test
    fun aTagThatAlsoNamesAnotherRecordingIsntJustAnEdition() {
        assertEquals("Hotel California", SongNames.withoutEditionTag("Hotel California (2013 Remaster)"))
        assertEquals("Hotel California (Live; 2013 Remaster)", SongNames.withoutEditionTag("Hotel California (Live; 2013 Remaster)"))
        for (album in listOf("Hits (Instrumentals, Remastered)", "Hits (Demos 2024 Remaster)", "Hits (Remastered Acapellas)")) {
            assertEquals(album, SongNames.withoutEditionTag(album))
        }
        assertEquals("Song - Stereo MC's Remix", SongNames.withoutEditionTag("Song - Stereo MC's Remix"))
        assertEquals("Song - Acoustic Mono Demo", SongNames.withoutEditionTag("Song - Acoustic Mono Demo (feat. A)"))
        // Only the last part after a dash is a tag: the name before it stays.
        assertEquals("Band - Song", SongNames.withoutEditionTag("Band - Song - Remastered 2011"))
        assertFalse(SongNames.same("Hotel California (Live; 2013 Remaster)", "Hotel California"))
        assertFalse(SongNames.sameVersion("Hotel California", "Hotel California (Live; 2013 Remaster)"))
        // A remaster of the live take is still that live take.
        assertTrue(SongNames.sameVersion("Hotel California (Live)", "Hotel California (Live; 2013 Remaster)"))
    }

    @Test
    fun aRemasterIsLeftOffInSpanishToo() {
        assertEquals("Ji Ji Ji", SongNames.withoutEditionTag("Ji Ji Ji - Remasterizado"))
        assertEquals("Ji Ji Ji", SongNames.withoutEditionTag("Ji Ji Ji (Remasterizada 2012)"))
        assertEquals("Ji Ji Ji (Live)", SongNames.withoutEditionTag("Ji Ji Ji (Live) - Remasterizado"))
        assertEquals("Ji Ji Ji (En Concierto)", SongNames.withoutEditionTag("Ji Ji Ji (En Concierto) [Mono]"))
        // A remaster of another recording is still that one.
        for (tag in listOf(
            "(En Vivo; 2020 Remasterizado)", "(Ao Vivo Remasterizado)", "(En Directo / Remastered 2003)", "- In Concert Remastered",
            "(En Concierto, Mono)", "(Acústico, Remasterizado)", "(Versión Acústica Remasterizada)", "(Acoustique, Remastered)"
        )) assertEquals("Ji Ji Ji $tag", SongNames.withoutEditionTag("Ji Ji Ji $tag"))
    }

    @Test
    fun theBareNameLeavesOffWhatItAdds() {
        assertEquals("Song", SongNames.bareTitle("Song (2018 Remix) (2024 Remaster)"))
        assertEquals("Song", SongNames.bareTitle("Song [Live] - Remastered"))
        assertEquals("(Intro)", SongNames.bareTitle("(Intro)"))
        assertEquals("Song", SongNames.bareTitle("  Song  "))
    }

    @Test
    fun aVersionInWideBracketsOrAfterALongDashIsReadAsInPlainOnes() {
        // Issue #1575: full-width brackets, 【】 and 〔〕, and an em dash with or without spaces, as Chinese, Japanese and
        // typeset titles write them. Each one read otherwise is listed, so a failure names every shape at once.
        val titles = listOf("Song（Live）", "Song【Remix】", "Song［Acoustic］", "Song〔Live〕", "Song — Acoustic", "Song—Acoustic", "Song —Acoustic",
            "Song – Acoustic", "Song — Part 2", "Song (Live)【Remix】", "Song【Live】 — Remastered", "Song（Live)")
        assertEquals(emptyMap<String, String>(), titles.associateWith(SongNames::bareTitle).filterValues { it != "Song" })
        val versions = mapOf(
            "Song（Live at Home） of Song" to SongNames.releasesOfOneSong(MusicMetadata("Song（Live at Home）", "Band"), MusicMetadata("Song", "Band")),
            "Song — Live at Home of Song【Remix】" to SongNames.releasesOfOneSong(MusicMetadata("Song — Live at Home", "Band"), MusicMetadata("Song【Remix】", "Band")),
            "Song【Remix】 is Song (2022 Remix)" to SongNames.sameVersion("Song【Remix】", "Song (2022 Remix)"),
            "Song — Remix is Song on Summer Remix" to SongNames.sameVersion("Song — Remix", "Song", "Summer Remix"),
            "Song【Remix】 isn't Song" to !SongNames.sameVersion("Song【Remix】", "Song"),
            // A note after an em dash gives a name no word of its own, spaced or not.
            "愛 —Live isn't 恋 —Live" to !SongNames.wordsMatch("愛 —Live", "恋 —Live"),
            "愛 — Live isn't 恋 — Live" to !SongNames.wordsMatch("愛 — Live", "恋 — Live"),
            "Hello World—Live is Hello World" to SongNames.wordsMatch("Hello World—Live", "Hello World")
        )
        assertEquals(emptySet<String>(), versions.filterValues { !it }.keys)
    }

    @Test
    fun eachVersionBracketIsWrittenAsTheAsciiOneOfItsShape() {
        assertEquals("Song(Live)[2011][A](B) 「C」『D』", TitleDelimiters.asciiBrackets("Song（Live）［2011］【A】〔B〕 「C」『D』"))
    }

    @Test
    fun aNameWithWideBracketsOrADashOfItsOwnStaysWhole() {
        // As with plain ones: a bracket that doesn't end the name, a dash that joins two words, and a title that's only a tag.
        for (title in listOf("（I Can't Get No）Satisfaction", "【Live】", "—Intro", "——Live", "—Remastered 2011", "Song—", "Song —", "Rock–Paper", "1984–85", "Song –Live", "Song– Live",
            // Japanese quotes a name inside a name in 「」 and 『』: no tag, unlike a bracket.
            "曲「カバー」", "曲『タイトル』", "YOASOBI「アイドル」")) {
            assertEquals(title, title, SongNames.bareTitle(title))
            assertEquals(title, title, SongNames.withoutEditionTag(title))
        }
        assertFalse(SongNames.releasesOfOneSong(MusicMetadata("曲「カバー」", "Band"), MusicMetadata("曲", "Band")))
    }

    @Test
    fun anEmDashJoinsTwoWordsUnlessWhatFollowsSaysWhichRecordingItIs() {
        // Unspaced on a side, an em dash joins words, as "Love—Hate", as an unspaced hyphen does. It sets a tag apart
        // only when what follows it is a recording note or an edition: "Song—Live", "Song—Remastered 2011".
        val read = listOf(
            "Love—Hate", "Rock—Paper—Scissors", "Live—Evil", "Love —Hate", "Love— Hate", "Love—Hate (Live)", "Love—Hate—Live",
            "Song—Live (Remix)", "Song—Live at Wembley", "Song—Album Version", "Song—主題歌",
            // An em dash that joins words is a letter of the name, so the tag before it is read as main read it, and a
            // trailing one hides none.
            "Song - Live—", "Song - Love—Hate",
            // A note is marks and the words that go with them, "Part 2" or "Official Video", not every take the takes reader
            // finds: the browser extension reads these alike.
            "Song—Part 2", "Song—Extended Mix", "Song—Official Video", "Song—ライブ", "Song—Off Vocal", "Song—TV Size",
            "Song—Club Mix", "Song—originally by Q", "Song—Taylor's Version", "Song—Hate Mix",
            // Chinese writes a dash as two em dashes: the tag starts at the first.
            "后来——Live", "Song——Live", "Song —— Live", "Song——Remastered 2011",
        ).associateWith(SongNames::bareTitle)
        assertEquals(
            mapOf(
                "Love—Hate" to "Love—Hate", "Rock—Paper—Scissors" to "Rock—Paper—Scissors", "Live—Evil" to "Live—Evil", "Love —Hate" to "Love —Hate",
                "Love— Hate" to "Love— Hate", "Love—Hate (Live)" to "Love—Hate", "Love—Hate—Live" to "Love—Hate",
                "Song—Live (Remix)" to "Song", "Song—Live at Wembley" to "Song", "Song—Album Version" to "Song", "Song—主題歌" to "Song",
                "Song - Live—" to "Song", "Song - Love—Hate" to "Song",
                "Song—Part 2" to "Song", "Song—Extended Mix" to "Song", "Song—Official Video" to "Song", "Song—ライブ" to "Song",
                "Song—Off Vocal" to "Song—Off Vocal", "Song—TV Size" to "Song—TV Size",
                "Song—Club Mix" to "Song", "Song—originally by Q" to "Song", "Song—Taylor's Version" to "Song", "Song—Hate Mix" to "Song—Hate Mix",
                "后来——Live" to "后来", "Song——Live" to "Song", "Song —— Live" to "Song", "Song——Remastered 2011" to "Song",
            ),
            read,
        )
        // The edition cut reads the double dash the same way.
        assertEquals("Song", SongNames.withoutEditionTag("Song——Remastered 2011"))
        // With spaces before the run, they go with the tag too, and what's before it is read for another.
        assertEquals("Song", SongNames.withoutEditionTag("Song —— Remastered 2011"))
        assertEquals("Live", SongNames.withoutEditionTag("Live —— Album Version"))
        assertEquals("Hate ~ Remastered 2011", SongNames.withoutEditionTag("Hate ~ Remastered 2011 [Radio Edit] —— Original"))
        assertEquals("X —— Radio Edit — Live", SongNames.withoutEditionTag("X —— Radio Edit — Live —— Original"))
        val releases = mapOf(
            "Love—Hate isn't Love" to !SongNames.releasesOfOneSong(MusicMetadata("Love—Hate", "Band"), MusicMetadata("Love", "Band")),
            "Love—Hate is Love-Hate" to SongNames.releasesOfOneSong(MusicMetadata("Love—Hate", "Band"), MusicMetadata("Love-Hate", "Band")),
            "Love—Hate is Love Hate" to SongNames.releasesOfOneSong(MusicMetadata("Love—Hate", "Band"), MusicMetadata("Love Hate", "Band")),
            "Song - Live— is Song" to SongNames.releasesOfOneSong(MusicMetadata("Song - Live—", "Band"), MusicMetadata("Song", "Band")),
        )
        assertEquals(emptySet<String>(), releases.filterValues { !it }.keys)
    }

    @Test
    fun anEditionGuestOrMarkInWideBracketsOrAfterALongDashIsLeftOut() {
        val titles = listOf("Song（2011 Remaster）", "Song【Remastered 2011】", "Song〔Mono〕", "Song — Remastered 2011", "Song—Remastered 2011",
            "Song —Remastered", "Song（feat. A）", "Song【ft. A】", "Song［M/V］", "Song【M/V】")
        assertEquals(emptyMap<String, String>(), titles.associateWith(SongNames::withoutEditionTag).filterValues { it != "Song" })
        val read = listOf(
            "Song (Live)" to SongNames.withoutEditionTag("Song (Live)（2011 Remaster）"),
            // A guest written out ends at a wide bracket too, and a tag that names another recording stays.
            "Song【Live】" to SongNames.withoutEditionTag("Song ft. A【Live】"),
            "Song〔Live; 2013 Remaster〕" to SongNames.withoutEditionTag("Song〔Live; 2013 Remaster〕"),
            "Song — Live, Remastered" to SongNames.withoutEditionTag("Song — Live, Remastered"),
            // The tag after an em dash holds no other one, as after a plain dash.
            "Song — Mono — Live" to SongNames.withoutEditionTag("Song — Mono — Live"),
            "Song—Live" to SongNames.withoutEditionTag("Song—Live—Remastered"),
            "Song (Live)" to SongNames.withoutEditionTag("Song (Live)—Remastered"),
            // A guest in a guest is cut a pass at a time, and the outer bracket, more than ten letters before the inner
            // one, is read again once the inner guest goes, as with plain brackets.
            "Song" to SongNames.withoutEditionTag("Song（feat. Somebody Longname（feat. Other））"),
            "Song" to SongNames.withoutEditionTag("Song (feat. Somebody Longname (feat. Other))"),
            "Band feat. A" to SongNames.withGuests("Band", "Song（feat. A）"),
            "Band feat. B" to SongNames.withGuests("Band", "Song【feat. B】"),
            "true" to SongNames.same("Song（2011 Remaster）", "Song — Remastered").toString()
        )
        assertEquals(emptyList<Pair<String, String>>(), read.filter { (wanted, got) -> wanted != got })
    }

    @Test
    fun aCoverInWideBracketsOrAfterALongDashNamesItsSong() {
        val covers = listOf("Song（Piano Cover）", "Song〔歌ってみた〕", "Song［Cover］", "Song — Acoustic Cover", "Song—Acoustic Cover", "Song —Cover", "Song— Cover")
        assertEquals(emptyMap<String, SongNames.Covered?>(), covers.associateWith(SongNames::coverOf).filterValues { it != SongNames.Covered("Song", null) })
        assertEquals(SongNames.Covered("Song", "Artist"), SongNames.coverOf("Song（In the Style of Artist）"))
        assertEquals(SongNames.Covered("Song", "Artist"), SongNames.coverOf("Song〔Originally Performed by Artist〕［Karaoke］"))
        // A name quoted in 「」 is no cover's tag, and a cover's song is the name before the dash, not one that's only the tag.
        for (own in listOf("曲「カバー」", "—Cover", "——Cover", "Cover—", "Song–Cover")) assertNull(own, SongNames.coverOf(own))
        // Chinese writes a dash as two em dashes, and the cover's tag starts at the first.
        assertEquals(SongNames.Covered("Song", null), SongNames.coverOf("Song——Cover"))
        assertEquals(SongNames.Covered("Song", null), SongNames.coverOf("Song ——Cover"))
        // A leading em dash names no song before it, so the tag after a later dash still reads as the cover's.
        assertEquals(SongNames.Covered("—Cover", null), SongNames.coverOf("—Cover - Acoustic Cover"))
    }

    @Test
    fun aNoteAfterADashNamesItsRecordingByWhatItSays() {
        // A word that says how it was recorded, and the recording's own word, both known: the studio's take, not the title's words.
        assertTrue(SongNames.wholeTitle("Song - Studio Version", "Song"))
        assertTrue(SongNames.wholeTitle("Song - Club Mix", "Song"))
        // A word notes don't know between them is part of the title.
        assertFalse(SongNames.wholeTitle("Song - Studio Love Version", "Song"))
        // A version its first word owns. The owner is in the note, not before the dash, and only known words follow it.
        assertTrue(SongNames.wholeTitle("Love Story - Taylor's Version", "Love Story"))
        assertTrue(SongNames.wholeTitle("Song - Bob's Vocal Edit", "Song"))
        assertFalse(SongNames.wholeTitle("Bob's - Vocal Edit", "Bob's"))
        assertFalse(SongNames.wholeTitle("Song - Taylor's Love Version", "Song"))
        // An s that starts the title has nothing before it to own.
        assertTrue(SongNames.wholeTitle("S Is For Song - Live", "S Is For Song"))
        // A credit names who or what it's from: a film in quotes, or someone after its words.
        assertTrue(SongNames.wholeTitle("Song - From \"Frozen\"", "Song"))
        assertFalse(SongNames.wholeTitle("Song - From Paris", "Song"))
        assertTrue(SongNames.wholeTitle("Song - Made Famous By Elvis", "Song"))
        assertFalse(SongNames.wholeTitle("Song - Made Famous By", "Song"))
        // A language's version, with no word notes don't know between the language and "Version".
        assertTrue(SongNames.wholeTitle("Song - Spanish Version", "Song"))
        assertFalse(SongNames.wholeTitle("Song - Spanish Love Version", "Song"))
    }

    @Test
    fun aTitleIsComparedByTheWordsLeftOfIt() {
        // A word with a number in it is still read in Latin letters, so its accent doesn't count.
        assertTrue(SongNames.wholeTitle("Café2", "Cafe2"))
        // A file's number and a dash with nothing after them leave no title, not one named "01".
        assertFalse(SongNames.wholeTitle("01 -", "01"))
        // A bracket that opens the title and never closes holds a note, so no word of a title is left either.
        assertFalse(SongNames.wholeTitle("(Live", "Live"))
    }

    @Test
    fun aLabelOfOnlyRecordingWordsIsOneHoweverItsWordsAreJoined() {
        // "Re" says the recording only before "Recorded".
        assertTrue(SongNames.isRecordingLabel("Re Recorded"))
        assertTrue(SongNames.isRecordingLabel("Re-Recorded"))
        assertFalse(SongNames.isRecordingLabel("Re Mastered"))
        // A language's version with no space before "Version".
        assertTrue(SongNames.isRecordingLabel("JapaneseVersion"))
        assertFalse(SongNames.isRecordingLabel("JapaneseEdition"))
    }

    @Test
    fun anEditionTagIsFoundHoweverItsWordsAreSetApart() {
        // A wide bracket right after the title, with no letter of the Latin alphabet in the tag.
        assertEquals("小幸运", SongNames.withoutEditionTag("小幸运（电影《我的少女时代》主题曲）"))
        // A single's mix, and mono after a mark that's no letter.
        assertEquals("Song", SongNames.withoutEditionTag("Song (Single Mix)"))
        assertEquals("Song", SongNames.withoutEditionTag("Song [2009|MONO]"))
        assertEquals("Song", SongNames.withoutEditionTag("Song (Bonus:Mono)"))
        // A tag's word right after its square bracket, or after a brace inside it.
        assertEquals("Song", SongNames.withoutEditionTag("Song [Mono]"))
        assertEquals("Song", SongNames.withoutEditionTag("Song (Bonus{Mono})"))
    }
}

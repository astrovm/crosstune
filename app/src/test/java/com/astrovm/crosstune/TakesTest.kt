package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TakesTest {

    @Test
    fun discoNotesUseCompatibilitySpellingWithoutTreatingSongNamesAsNotes() {
        val notes = listOf(
            "Song (Disco Version)", "Song - Disco Ver.", "Song （Ｄｉｓｃｏ　Ｍｉｘ）", "Song (DISCOバージョン)",
            "Song (ディスコ版)", "Song (ﾃﾞｨｽｺ･ﾊﾞｰｼﾞｮﾝ)", "Song (テ\u3099ィスコ・ハ\u3099ーシ\u3099ョン)",
            "Song (ディスコ・ヴァージョン)", "Song (プロモーション用ディスコバージョン)", "Song (プロモーション用DISCOバージョン)",
            "Song - Disco Version (2024 Remaster)", "Song (Disco Version [2024 Remaster])"
        )
        for (name in notes) {
            assertTrue(name, Takes.namesDisco(name))
            assertTrue(name, Takes.requestsDisco(name))
        }
        val names = listOf(
            "Disco", "Disco Nights", "Disco Inferno", "ディスコ・クイーン", "Disco Mix", "Disco Version", "ディスコ版",
            "Song (Deluxe Edition)", "Song (Disco)", "Song (Extended Remix)", "Song (Mix Tape)", "Song (Mixed Emotions)",
            "Song (ミックス)", "Song (Disco Queen)", "Song - Club Mix", "Song (feat. DJ Mix)", "Song (prod. DJ Mix)"
        )
        for (name in names) assertFalse(name, Takes.namesDisco(name))
    }

    @Test
    fun theSourceCanNameDiscoAnywhereButTheCandidateStillNeedsANote() {
        for (name in listOf("Disco Mix", "Song: Disco Version", "Song—ＤＩＳＣＯ・Ｖｅｒ．", "曲名：ﾃﾞｨｽｺ･ｳﾞｧｰｼﾞｮﾝ", "DiscoVersion", "DiscoMix")) {
            assertTrue(name, Takes.requestsDisco(name))
            assertFalse(name, Takes.namesDisco(name))
        }
        val other = listOf(
            "Disco", "Disco Nights", "Discover", "Disco Vertical", "Disco Mixer", "Undisco Version", "Disco 別 Version", "Song (2024 Stereo Mix)"
        )
        for (name in other) assertFalse(name, Takes.requestsDisco(name))
    }

    @Test
    fun aTagThatStartsAsAnotherTakeSaysSo() {
        val live = listOf(
            "偽の歌 (ライブ)", "偽の歌 (ライヴ)", "偽の歌 (2019 ライブ)", "偽の歌 (Live from Budokan)", "偽の歌 - Live", "偽の歌 [Live]",
            "偽の歌 (现场版)", "偽の歌 (라이브)", "偽の歌 (En Vivo)", "偽の歌 （ライブ）", "偽の歌 【ライブ】", "偽の歌 (1999 Live)"
        )
        for (name in live) assertEquals(name, Takes.Take.LIVE, Takes.saysAnotherTake(name))
        val other = listOf(
            "偽の歌 (オフ・ヴォーカル)", "偽の歌 (オフボーカル)", "偽の歌 (Off Vocal)", "偽の歌 (TV Size)", "偽の歌 (TV Edit)", "偽の歌 (OP Size)", "偽の歌 (ED Size)",
            "偽の歌 (ショートバージョン)", "偽の歌 (Short)", "偽の歌 (カラオケ)", "偽の歌 (Instrumental)", "偽の歌 (インスト)", "偽の歌 (リミックス)", "偽の歌 (Extended Remix)",
            "偽の歌 (カヴァー)", "偽の歌 (Piano)", "偽の歌 (Acoustic)", "偽の歌 (인스트)", "偽の歌 - Karaoke", "偽の歌 (Demo)"
        )
        for (name in other) assertEquals(name, Takes.Take.OTHER, Takes.saysAnotherTake(name))
        // Calling it live must not hide a different take, whether it is in the same tag or another one.
        for (name in listOf("偽の歌 (Remix) (Live)", "偽の歌 (Live) [Karaoke]", "偽の歌 (Live Karaoke)", "偽の歌 (Live Remix)", "偽の歌 (ライブカラオケ)")) {
            assertEquals(name, Takes.Take.OTHER, Takes.saysAnotherTake(name))
        }
    }

    @Test
    fun aTagThatOnlyHoldsAWordOfATakeSaysNothing() {
        val none = listOf(
            // A show's name in quotes, a credit, a guest, a producer, another song's name and a version no list holds.
            "偽の歌", "偽の歌 (TVアニメ「ライブ」オープニングテーマ)", "偽の歌 - TVアニメ「ライブ」エンディングテーマ", "偽の歌 (with Live Crew)", "偽の歌 (prod. Live Crew)",
            "偽の歌 (Theme from Live Forever)", "偽の歌 (feat. Live Crew)", "偽の歌 (Japanese Version)", "偽の歌 (Single Version)", "偽の歌 (シングル・バージョン)",
            "Alive", "アライヴ", "ライブラリ", "Live Forever", "偽の歌 (2012 Remaster)", "偽の歌 [English Subtitles]", "偽の歌 (", "", "偽の歌 (2019)"
        )
        for (name in none) assertNull(name, Takes.saysAnotherTake(name))
        // The artist's own name is no take either: "(Live Crew)" credited on the row.
        assertNull(Takes.saysAnotherTake("偽の歌 (Live Crew)", listOf("Fake Band & Live Crew")))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 (Live Crew)"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 (Live)", listOf("Fake Band & Live Crew")))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 (Live Crew Live)", listOf("Fake Band & Live Crew")))
    }

    @Test
    fun thePickerCanInvestigateCreditsButNotExplicitLiveNotes() {
        assertNull(Takes.saysAnotherTake("Song (Live Crew)", includeUnclearLive = false))
        for (name in listOf("Song (Live)", "Song (Live from Budokan)", "Song (Live 2023)", "Song (ライブ)")) {
            assertEquals(name, Takes.Take.LIVE, Takes.saysAnotherTake(name, includeUnclearLive = false))
        }
    }

    @Test
    fun videoNotesDistinguishEditionsFromSubtitlesAndRemasters() {
        assertEquals(setOf("englishversion", "reprise"), Takes.videoRecordingNotes("Song (English Version) - Reprise (Remastered)"))
        assertEquals(emptySet<String>(), Takes.videoRecordingNotes("Song (English Subtitles) (Remastered)"))
        assertEquals(setOf("thefirsttake"), Takes.videoRecordingNotes("Song (THE FIRST TAKE) - From THE FIRST TAKE"))
        for ((english, japanese) in listOf("Christmas Version" to "クリスマス・バージョン", "Ballad Version" to "バラードバージョン")) {
            assertEquals(setOf(SongNames.normalize(english), SongNames.normalize(japanese)), Takes.videoRecordingNotes("Song ($english) - $japanese"))
        }
    }

    @Test
    fun aSongsOwnNameMayHoldTheWordLiveButNoOtherVersionWord() {
        assertFalse(Takes.saysAnotherVersionBesidesLive("Live Forever"))
        assertFalse(Takes.saysAnotherVersionBesidesLive("Fake Song"))
        assertTrue(Takes.saysAnotherVersionBesidesLive("Fake Song Acoustic"))
        assertTrue(Takes.saysAnotherVersionBesidesLive("偽の歌 (カラオケ)"))
        for (live in listOf("Live Ver.", "En Vivo", "Ao Vivo", "En Directo", "ライブ", "ライヴ", "现场版", "現場版", "演唱会", "演唱會", "라이브")) {
            assertTrue(live, Takes.saysLive("Song ($live)"))
            assertFalse(live, Takes.saysAnotherVersionBesidesLive("Song ($live)"))
            assertTrue(live, Takes.saysAnotherVersionBesidesLive("Song ($live) (Karaoke)"))
        }
        // A live word alone names a song or an album; after a colon, in a tag or in guillemets it's a note.
        for (word in listOf("Live", "Vivo", "Directo", "En Vivo")) {
            assertFalse(word, Takes.saysLive(word))
            for (noted in listOf("Song: $word", "Song ($word)", "Song «$word»")) assertTrue(noted, Takes.saysLive(noted))
        }
        // An album named only a live word is a live album for main's words alone; "Vivo" or "Directo" alone is a name.
        for (album in listOf("Live", "Live Ver.", "Live Version", "En Vivo", "Ao Vivo", "ライブ", "ライヴ", "ライブバージョン", "ライヴバージョン",
            "现场版", "現場版", "라이브", "라이브버전")) assertTrue(album, Takes.namesOnlyLive(album))
        for (album in listOf("Vivo", "Directo", "En Directo", "现场", "現場", "演唱会", "演唱會", "ライブ版", "라이브 버전 2", "Live Forever")) {
            assertFalse(album, Takes.namesOnlyLive(album))
        }
        // Whether the album says how a live take was played, as "(Unplugged)" does.
        // A word of a place's or a session's name after "Unplugged" is no take, and the word reads in any script or width.
        for (album in listOf("Album (Live)", "Album (Unplugged)", "Album (2019 Unplugged)", "Album [Unplugged]", "Album - Unplugged",
            "Album - Live at Home", "Album (MTV Unplugged) (Live)", "Album (Unplugged at the Bass Concert Hall)", "Album (Unplugged at the Mix Lounge)",
            "Album (Unplugged Piano Session)", "Album (アンプラグド)", "Album (언플러그드)", "Album (Ｕｎｐｌｕｇｇｅｄ)", "Album (Unplugged) (Remix)",
            "Album（Unplugged）", "Album【Unplugged】", "Album (UNPLUGGED)", "Album (Unplugged Version)", "Album (Unplugged Ver.)",
            "Album (Unplugged Session)", "Album (Unplugged Live)", "Album (Unplugged 2019)", "Album (Unplugged in New York)",
            "Album (Unplugged Remastered)", "Album (Unplugged) (Deluxe Edition)", "Album (Unplugged Edit)", "Album (Unplugged Acoustic)",
            // A session's or a place's name reads the same in any script: only a take at the end makes the tag that take.
            "Album (アンプラグド・ピアノ・セッション)", "Album (Unplugged at ギター Hall)", "Album (언플러그드 Piano Session)", "Album (2019 アンプラグド)",
            "Album (2019アンプラグド)", "Album (Unplugged Remix Hall)", "Album (Unplugged Piano)", "Album (アンプラグド・ピアノ)")) {
            assertTrue(album, Takes.saysLiveOnAlbum(album))
        }
        // A tag that starts with how a live take was played but says another take too is that other take: "(Session Remix)".
        for (album in listOf("Album", "Album (Remix)", "Album (Karaoke)", "Album (Acoustic)", "Album (MTV Unplugged)", "Unplugged",
            "Album (Session Remix)", "Album (Tour Remix)", "Album (Concert Cover)", "Album (MTV Remix)", "Album (Ver. Remix)", "Album (Unplugged Remix)",
            "Album (Unplugged Karaoke)", "Album (アンプラグド カラオケ)", "Album (Ｕｎｐｌｕｇｇｅｄ Ｒｅｍｉｘ)", "Album (Unpluggedness)", "Album (Unplugged2019)",
            // A Latin take after "Unplugged" in another script, and a take before a version word or a year, plural or in two words.
            "Album (アンプラグド Remix)", "Album (언플러그드 Remix)", "Album (アンプラグドRemix)", "Album (2019 アンプラグド Remix)",
            "Album (アンプラグド Instrumental)", "Album (アンプラグド・Cover)", "Album (Unplugged Remix Version)", "Album (Unplugged Remix Ver.)",
            "Album (Unplugged Remix 2019)", "Album (Unplugged Instrumental Ver.)", "Album (Unplugged Karaoke Version)", "Album (Unplugged Remixes)",
            "Album (Unplugged Covers)", "Album (Unplugged Off Vocal)", "Album (Unplugged Inst.)", "Album (Unplugged Remix Edit)",
            "Album (アンプラグド・リミックス)", "Album (アンプラグドリミックス)", "Album (アンプラグド リミックス バージョン)", "Album (언플러그드 리믹스)",
            "Album (Unplugged at ギター Hall カラオケ)", "Album (アンプラグド ピアノリミックス)", "Album (アンプラグド ピアノRemix)")) {
            assertFalse(album, Takes.saysLiveOnAlbum(album))
        }
        assertFalse(Takes.saysAnotherVersionThanLive("偽の歌 (ライブ)"))
        assertFalse(Takes.saysAnotherVersionThanLive("Fake Song (Live)"))
        assertTrue(Takes.saysAnotherVersionThanLive("Fake Song (Live Remix)"))
        assertTrue(Takes.saysAnotherVersionThanLive("偽の歌 (ライブ・カラオケ)"))
        // How or where the live take was played is no other version (PR #1335's review); another arrangement is.
        for (take in listOf("(Live ver.)", "(En Vivo)", "(Ao Vivo)", "(En Directo)", "(Live) [MTV Unplugged]", "(Live Session)",
            "(Live in Concert)", "(Live Concert)", "(Live Sessions)", "(Live Tour)", "(Live at Wembley, World Tour 2019)")) {
            assertFalse(take, Takes.saysAnotherVersionThanLive("Fake Song $take"))
            assertFalse(take, Takes.saysAnotherVersionBesidesLive("Fake Song $take"))
        }
        for (take in listOf("(Live Acoustic)", "(Live Cover)", "(Live Karaoke)", "(Live Instrumental)")) {
            assertTrue(take, Takes.saysAnotherVersionThanLive("Fake Song $take"))
        }
    }

    @Test
    fun anAlbumTagNamingAnUnpluggedShowSaysLiveWhateverComesBeforeTheWord() {
        // Issue #1582: "(MTV Unplugged)" is the concert, as "(Unplugged)" is, and so is a place after the word.
        val shows = listOf(
            "Quiet Rooms (MTV Unplugged)", "Quiet Rooms (Unplugged in New York)", "Quiet Rooms (Live & Unplugged)", "Quiet Rooms (Unplugged)",
            "Quiet Rooms - Unplugged (Deluxe)", "Quiet Rooms (Unplugged) [Deluxe]", "Quiet Rooms [MTV Unplugged (Deluxe Edition)]",
            "Quiet Rooms （ＭＴＶ　Ｕｎｐｌｕｇｇｅｄ）", "(MTV Unplugged) Quiet Rooms", "Quiet Rooms (Unplugged at the Roundhouse)",
            "Quiet Rooms (Unplugged from Studio 8H)", "Quiet Rooms (Unplugged Live)"
        )
        for (album in shows) assertTrue(album, Takes.namesUnpluggedShow(album, "Band"))
        // With more of a name after it the word is a name, and a tag without the word says no show.
        val names = listOf(
            "Unplugged Hearts", "Unplugged Hearts (Deluxe)", "Songs - Unplugged Hearts", "Quiet Rooms (Unplugged Hearts Edition)",
            "Quiet Rooms (Unplugged Version)", "Quiet Rooms (MTV)", "Quiet Rooms (Unpluggedness)", "Quiet Rooms -Unplugged", "Quiet Rooms"
        )
        for (album in names) assertFalse(album, Takes.namesUnpluggedShow(album, "Band"))
    }

    @Test
    fun anAlbumNamedOnlyForAnUnpluggedShowSaysLiveOnceItsArtistIsOff() {
        // Issue #1609: one store tags the concert's album, "Quiet Rooms (MTV Unplugged)", where another names it "MTV Unplugged".
        val shows = listOf(
            "Unplugged", "MTV Unplugged", "MTV Unplugged in New York", "MTV Unplugged (Deluxe Edition)", "MTV Unplugged in New York (25th Anniversary)", "Band: MTV Unplugged",
            "MTV Unplugged - Band", "Band Unplugged", "A & B: MTV Unplugged", "A - MTV Unplugged", "ＭＴＶ　Ｕｎｐｌｕｇｇｅｄ",
            "MTV Unplugged: Live in Tokyo", "Band MTV Unplugged Sessions", "Unplugged in Tokyo", "Band - Unplugged in New York"
        )
        for (album in shows) assertTrue(album, Takes.namesUnpluggedShow(album, if (album.startsWith("A ")) "A & B" else "Band"))
        // Another name, or another artist's, isn't the show; nor is an artist called "Unplugged"'s own album.
        val names = listOf("Unplugged in", "Unplugged Hearts", "Unplugged at Home", "In Unplugged", "MTV", "Other: MTV Unplugged", "Other Unplugged in Tokyo")
        for (album in names) assertFalse(album, Takes.namesUnpluggedShow(album, "Band"))
        assertFalse(Takes.namesUnpluggedShow("Unplugged", "Unplugged"))
    }

    @Test
    fun anAlbumWithATagOfAnotherTakeIsThatTakesNotTheShows() {
        // The concert's karaoke, remix or instrumental is that take, whichever tag says so (PR #1590's review).
        val others = listOf(
            "Quiet Rooms (Karaoke Unplugged)", "Quiet Rooms (Unplugged Remix)", "Quiet Rooms (MTV Unplugged) [Remix]",
            "Quiet Rooms [MTV Unplugged] (Karaoke Version)", "Quiet Rooms (MTV Unplugged) (Instrumental)", "MTV Unplugged (Instrumental)"
        )
        for (album in others) assertFalse(album, Takes.namesUnpluggedShow(album, "Band"))
        // Other scripts aren't read yet: PR #1475 reads "(アンプラグド)".
        assertFalse(Takes.namesUnpluggedShow("Quiet Rooms (MTV アンプラグド)", "Band"))
    }

    @Test
    fun aTagIsReadWhereverItsBracketsAndDashesAre() {
        // A bracket may open the name, close without opening, or hold another.
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("(Live) 偽の歌"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌) (Live)"))
        assertEquals(Takes.Take.OTHER, Takes.saysAnotherTake("偽の歌 (Live (Remix))"))
        assertNull(Takes.saysAnotherTake("偽の歌 (2019 (Single) Version)"))
        // A dash sets a tag apart only with a space on each side; each tag ends where the next dash does.
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 - Live"))
        assertNull(Takes.saysAnotherTake("偽の歌 -Live"))
        assertNull(Takes.saysAnotherTake("偽の歌- Live"))
        assertNull(Takes.saysAnotherTake("偽の歌 Live - "))
        assertNull(Takes.saysAnotherTake("- Live"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 -  - Live"))
        assertEquals(Takes.Take.OTHER, Takes.saysAnotherTake("偽の歌 - Hello Remix - Z"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 - Z - Live"))
        assertEquals(Takes.Take.OTHER, Takes.saysAnotherTake("偽の歌 - Short"))
    }

    @Test
    fun eachWayOfWritingADiscoNoteLeavesTheSameAlbum() {
        for (album in listOf("Album (ディスコ版)", "Album - Ｄｉｓｃｏ　Ｖｅｒ．", "Album [Disco Mix]", "Album (プロモーション用ディスコ版)")) {
            assertEquals(album, "album", Takes.withoutDiscoNote(album))
        }
        assertEquals("discoalbum", Takes.withoutDiscoNote("Disco Album"))
    }
}

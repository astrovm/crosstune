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
        // Each other take is its own, however its tag writes it (Issue #1552).
        val other = mapOf(
            Takes.Take.KARAOKE to listOf(
                "(カラオケ)", "- Karaoke", "(KTV)", "(伴唱)", "(卡拉OK)", "(노래방)", "(Piano Karaoke)",
                "(Piano Karaoke Version)", "(Piano Karaoke Edit)", "(Piano Karaoke - 2024 Remaster)",
                "(カラオケ - Piano)", "(カラオケ Piano)"
            ),
            Takes.Take.INSTRUMENTAL to listOf(
                "(オフ・ヴォーカル)", "(オフボーカル)", "(Off Vocal)", "(Off Voice)", "(Instrumental)", "(Inst.)", "(インスト)", "(인스트)", "(伴奏)", "(伴奏版)",
                "(纯音乐)", "(Original Instrumental)", "(Original Instrumental Version)"
            ),
            Takes.Take.ACOUSTIC to listOf("(Acoustic)", "(Unplugged)", "(弾き語り)", "(アコースティック)", "(アンプラグド)", "(어쿠스틱)"),
            Takes.Take.COVER to listOf(
                "(カヴァー)", "(カバー)", "(Cover)", "(Acoustic Shamisen Cover)", "(Karaoke Cover)", "(歌ってみた)", "(弾いてみた)", "(翻唱)", "(커버)",
                "(Acoustic Cover Version)", "(Acoustic Cover 2024)", "(Acoustic Cover by Artist)", "(Acoustic Cover Version by Artist)",
                "(Karaoke Cover Version)", "(Shamisen Cover by Artist)"
            ),
            Takes.Take.REMIX to listOf(
                "(リミックス)", "(Extended Remix)", "(Remix)", "(Piano Remix)", "(리믹스)", "(混音)",
                "(Piano Remix Ver.)", "(Extended Remix Version)", "(Extended Remix Ver.)", "(Extended Remix Edit)",
                "(Extended Remix Edition)", "(Extended Remix 2024)", "(Extended Remix by Artist)",
                "(Step by Step Remix)", "(カラオケ - Remix)"
            ),
            Takes.Take.DEMO to listOf("(Demo)"),
            Takes.Take.PIANO to listOf("(Piano)", "(ピアノ)", "(Piano Version)", "(Piano Version by Cover Band)"),
            Takes.Take.GUITAR to listOf("(Guitar)", "(ギター)"),
            Takes.Take.MUSIC_BOX to listOf("(Orgel)", "(オルゴール)"),
            Takes.Take.A_CAPPELLA to listOf("(Acapella)", "(Acappella)", "(アカペラ)"),
            Takes.Take.SHORT to listOf(
                "(TV Size)", "(TV Edit)", "(TV Ver.)", "(OP Size)", "(ED Size)", "(ショートバージョン)", "(ショートサイズ)", "(Short)", "(TVサイズ)"
            ),
            Takes.Take.MEDLEY to listOf("(メドレー)"),
            Takes.Take.PRACTICE to listOf("(練習)")
        )
        for ((take, tags) in other) for (tag in tags) assertEquals(tag, take, Takes.saysAnotherTake("偽の歌 $tag"))
        assertEquals(Takes.Take.LIVE, Takes.Take.entries.first())
        assertEquals(other.keys, Takes.Take.entries.drop(1).toSet())
        // A live take that is also a remix is the live one, whichever tag comes first.
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 (Remix) (Live)"))
    }

    @Test
    fun aTagThatOnlyHoldsAWordOfATakeSaysNothing() {
        val none = listOf(
            // A show's name in quotes, a credit, a guest, a producer, another song's name and a version no list holds.
            "偽の歌", "偽の歌 (TVアニメ「ライブ」オープニングテーマ)", "偽の歌 - TVアニメ「ライブ」エンディングテーマ", "偽の歌 (with Live Crew)", "偽の歌 (prod. Live Crew)",
            "偽の歌 (Theme from Live Forever)", "偽の歌 (feat. Live Crew)", "偽の歌 (Japanese Version)", "偽の歌 (Single Version)", "偽の歌 (シングル・バージョン)",
            "偽の歌 (with Cover Band)", "偽の歌 (feat. Remix Artist)", "偽の歌 (Song by Cover Band)", "偽の歌 (by Artist)", "偽の歌 (Theme from Karaoke King)",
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
        assertFalse(Takes.saysAnotherVersionThanLive("偽の歌 (ライブ)"))
        assertFalse(Takes.saysAnotherVersionThanLive("Fake Song (Live)"))
        assertTrue(Takes.saysAnotherVersionThanLive("Fake Song (Live Remix)"))
        assertTrue(Takes.saysAnotherVersionThanLive("偽の歌 (ライブ・カラオケ)"))
        // How or where the live take was played is no other version (PR #1335's review); another arrangement is.
        for (take in listOf("(Live ver.)", "(En Vivo)", "(Ao Vivo)", "(En Directo)", "(Live) [MTV Unplugged]", "(Live Session)",
            "(Live in Concert)", "(Live at Wembley, World Tour 2019)")) assertFalse(take, Takes.saysAnotherVersionThanLive("Fake Song $take"))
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
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 (Live (Remix))"))
        assertNull(Takes.saysAnotherTake("偽の歌 (2019 (Single) Version)"))
        // A dash sets a tag apart only with a space on each side; each tag ends where the next dash does.
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 - Live"))
        assertNull(Takes.saysAnotherTake("偽の歌 -Live"))
        assertNull(Takes.saysAnotherTake("偽の歌- Live"))
        assertNull(Takes.saysAnotherTake("偽の歌 Live - "))
        assertNull(Takes.saysAnotherTake("- Live"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 -  - Live"))
        assertEquals(Takes.Take.REMIX, Takes.saysAnotherTake("偽の歌 - Hello Remix - Z"))
        assertEquals(Takes.Take.LIVE, Takes.saysAnotherTake("偽の歌 - Z - Live"))
        assertEquals(Takes.Take.SHORT, Takes.saysAnotherTake("偽の歌 - Short"))
    }

    @Test
    fun eachWayOfWritingADiscoNoteLeavesTheSameAlbum() {
        for (album in listOf("Album (ディスコ版)", "Album - Ｄｉｓｃｏ　Ｖｅｒ．", "Album [Disco Mix]", "Album (プロモーション用ディスコ版)")) {
            assertEquals(album, "album", Takes.withoutDiscoNote(album))
        }
        assertEquals("discoalbum", Takes.withoutDiscoNote("Disco Album"))
    }
}

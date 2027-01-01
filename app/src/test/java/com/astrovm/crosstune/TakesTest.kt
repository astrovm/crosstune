package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TakesTest {
    @Test
    fun aTitleNotesAConcertWhereverInItsTagItSaysSo() {
        for (title in listOf("Song (MTV Unplugged)", "Song - MTV Unplugged", "Song (Acústico MTV)", "Song (BBC Sessions)", "Song (In Concert)",
            "Song (In Concerto)", "Song (Grabado En Vivo)", "ソング (武道館ライブ)", "ソング (MTVアンプラグド)")) assertTrue(title, Takes.notesAConcert(title))
        for (title in listOf("Song", "Live Forever", "Song (Violin Concerto)", "Song (feat. Live Crew)", "Song (Radio Edit)")) {
            assertFalse(title, Takes.notesAConcert(title))
        }
    }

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
                "(カラオケ - Piano)", "(カラオケ Piano)", "(カラオケ by Cover Band)"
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
            Takes.Take.PIANO to listOf("(Piano)", "(ピアノ)", "(Piano Version)", "(Piano Version by Cover Band)", "(ピアノ by Cover Band)"),
            Takes.Take.GUITAR to listOf("(Guitar)", "(ギター)"),
            Takes.Take.MUSIC_BOX to listOf("(Orgel)", "(オルゴール)"),
            Takes.Take.A_CAPPELLA to listOf("(Acapella)", "(Acappella)", "(アカペラ)"),
            Takes.Take.SHORT to listOf(
                "(TV Size)", "(TV Edit)", "(TV Ver.)", "(OP Size)", "(ED Size)", "(ショートバージョン)", "(ショートサイズ)", "(Short)", "(TVサイズ)",
                "(TVバージョン)", "(TV・バージョン)", "(ＴＶバージョン)", "(TVﾊﾞｰｼﾞｮﾝ)", "(TVヴァージョン)"
            ),
            Takes.Take.MEDLEY to listOf("(メドレー)"),
            Takes.Take.PRACTICE to listOf("(練習)")
        )
        for ((take, tags) in other) for (tag in tags) assertEquals(tag, take, Takes.saysAnotherTake("偽の歌 $tag"))
        assertEquals(Takes.Take.LIVE, Takes.Take.entries.first())
        assertEquals(other.keys, Takes.Take.entries.drop(1).toSet())
        // Calling it live must not hide a different take, whether it is in the same tag or another one.
        for ((name, take) in listOf(
            "偽の歌 (Remix) (Live)" to Takes.Take.REMIX,
            "偽の歌 (Live) [Karaoke]" to Takes.Take.KARAOKE,
            "偽の歌 (Live Karaoke)" to Takes.Take.KARAOKE,
            "偽の歌 (Live Remix)" to Takes.Take.REMIX,
            "偽の歌 (ライブカラオケ)" to Takes.Take.KARAOKE,
            "偽の歌 (En Vivo Karaoke)" to Takes.Take.KARAOKE,
            "偽の歌 (Live at Budokan (Piano))" to Takes.Take.PIANO
        )) {
            assertEquals(name, take, Takes.saysAnotherTake(name))
            assertEquals(name, setOf(take, Takes.Take.LIVE), Takes.takesInTags(name))
        }
    }

    /** Nobody sings on "(Instrumental Remix)", and "(Instrumental & Remix)" is one of the two. */
    @Test
    fun aRemixOrACoverCanBeAnInstrumentalToo() {
        val (remix, cover, instrumental) = listOf(Takes.Take.REMIX, Takes.Take.COVER, Takes.Take.INSTRUMENTAL)
        for ((tag, takes) in listOf(
            "(Instrumental Remix)" to setOf(remix, instrumental),
            "(Club Inst. Remix) [HD]" to setOf(remix, instrumental),
            "(Instrumental Cover by Artist)" to setOf(cover, instrumental),
            "(Remix by Artist) (Instrumental)" to setOf(remix, instrumental),
            "(Instrumental & Remix)" to setOf(remix),
            "(Instrumental and Remix)" to setOf(remix),
            "(Remix by The Instrumental Band)" to setOf(remix),
            "(Instrumental Karaoke)" to setOf(Takes.Take.KARAOKE)
        )) assertEquals(tag, takes, Takes.takesInTags("Song $tag"))
        assertEquals(remix, Takes.saysAnotherTake("Song (Instrumental Remix)"))
    }

    @Test
    fun aTagTooDeepInsideOthersSaysNothing() {
        fun demo(depth: Int) = Takes.takesInTags("Song " + "(a ".repeat(depth) + "(Demo)" + " b)".repeat(depth))
        assertEquals(setOf(Takes.Take.DEMO), demo(16))
        for (depth in listOf(17, 10_000)) assertEquals("$depth", emptySet<Takes.Take>(), demo(depth))
    }

    @Test
    fun anAlbumKeepsArrangementsApartFromLiveShowsAndEditions() {
        assertEquals(setOf(Takes.Take.KARAOKE, Takes.Take.REMIX), Takes.albumVersions("Hits (Live) (Karaoke) [Remix]"))
        assertEquals(setOf(Takes.Take.REMIX), Takes.albumVersions("Hits (Unplugged) (Remix)"))
        assertEquals(setOf(Takes.Take.ACOUSTIC), Takes.albumVersions("Hits (Acústico)"))
        // What an album says of every song on it, which a song's own title doesn't, nor an album that may start with the song itself.
        assertEquals(setOf(Takes.Take.INSTRUMENTAL), Takes.albumVersions("Hits (Instrumentals)"))
        assertEquals(setOf(Takes.Take.DEMO), Takes.albumVersions("Hits [Demos]"))
        assertEquals(setOf(Takes.Take.A_CAPPELLA), Takes.albumVersions("Hits (Acapellas)"))
        // As its last word says of all its songs.
        for ((album, take) in listOf("Hits Instrumentals" to Takes.Take.INSTRUMENTAL, "The Demos (Deluxe Edition)" to Takes.Take.DEMO,
            "Hits\u00a0Acapellas " to Takes.Take.A_CAPPELLA, "Hits Instrumentals (Live)" to Takes.Take.INSTRUMENTAL)) {
            assertEquals(album, setOf(take), Takes.albumVersions(album))
        }
        // It can be its name, or be told of some of its songs, or of songs that never had words.
        for (album in listOf("Instrumentals", "Songs and Instrumentals", "Songs & Instrumentals", "Best Instrumental Hits", "Hits Instrumental")) {
            assertEquals(album, emptySet<Takes.Take>(), Takes.albumVersions(album))
        }
        // An instrumental can be played some way besides, where karaoke, a cover or a remix is told by that alone.
        for ((tag, take) in listOf("Acoustic Instrumental" to Takes.Take.ACOUSTIC, "Instrumental Acoustic" to Takes.Take.ACOUSTIC,
            "Acoustic Instrumentals by Artist" to Takes.Take.ACOUSTIC, "Piano Instrumental Version" to Takes.Take.PIANO, "Instrumental Guitar" to Takes.Take.GUITAR,
            "Orgel Instrumental" to Takes.Take.MUSIC_BOX, "Demo Instrumentals" to Takes.Take.DEMO)) {
            assertEquals(tag, setOf(Takes.Take.INSTRUMENTAL, take), Takes.albumVersions("Hits ($tag)"))
        }
        for ((tag, take) in listOf("Piano Karaoke Version" to Takes.Take.KARAOKE, "Acoustic Instrumental Karaoke" to Takes.Take.KARAOKE,
            "Acoustic Instrumental Cover by Artist" to Takes.Take.COVER, "Acoustic Instrumental Remix" to Takes.Take.REMIX, "Piano Acoustic" to Takes.Take.PIANO,
            "Unplugged Instrumental" to Takes.Take.INSTRUMENTAL, "Instrumental by The Piano Band" to Takes.Take.INSTRUMENTAL)) {
            assertEquals(tag, setOf(take), Takes.albumVersions("Hits ($tag)"))
        }
        // With songs of each kind, only the last or the first is told, as ever.
        for (join in listOf(" & ", " / ", " + ", ", ", " and ")) {
            assertEquals(join, setOf(Takes.Take.INSTRUMENTAL), Takes.albumVersions("Hits (Acoustic${join}Instrumental)"))
        }
        assertTrue(Takes.albumVersions("Hits (Remixes)").isEmpty() && Takes.looseTakes("Hits Instrumentals Demos").isEmpty())
        assertEquals(setOf(Takes.Take.ACOUSTIC), Takes.albumVersions("Hits (Live (Acústica))"))
        // What an edition adds says nothing of the songs the album had.
        for (album in listOf("Hits (Acoustic Bonus Tracks Edition)", "Hits (Acoustic Bonus)", "Hits (アコースティック・ボーナストラック)", "Hits (Deluxe (Acoustic Bonus Tracks))")) assertTrue(album, Takes.albumVersions(album).isEmpty())
        for (album in listOf("Hits (Acoustic) [Bonus Tracks]", "Hits (Acoustic at Bonus Arena)")) assertEquals(album, setOf(Takes.Take.ACOUSTIC), Takes.albumVersions(album))
        for (album in listOf("Hits (Live)", "Hits (Live) [Bonus Track Version]", "Hits (Live at Bonus Arena)", "Hits (Unplugged) [Bonus Tracks]",
            "Hits (Live (Bonus Tracks))", "Hits - Live at Wembley (Bonus Tracks)")) assertTrue(album, Takes.saysLiveOnAlbum(album))
        for (album in listOf("Hits (Live EP Bonus Edition)", "Hits [Live Bonus]", "Hits (ライブ・ボーナストラック)", "Hits (Unplugged Bonus Disc)",
            "Hits - Live Bonus Tracks", "Hits (Deluxe (Live Bonus Tracks))")) assertFalse(album, Takes.saysLiveOnAlbum(album))
        assertTrue(Takes.namesUnpluggedShow("Hits (MTV Unplugged) [Bonus Tracks]", ""))
        assertFalse(Takes.namesUnpluggedShow("Hits (Bonus Disc: MTV Unplugged)", ""))
        for (name in listOf("Live Forever", "Hits (Live & Unplugged)", "Hits - Radio Edit", "Hits (Short Version)", "Hits (Album Version)",
            "Hits (Acústico MTV)", "Hits (MTV Acústico)")) {
            assertTrue(name, Takes.albumVersions(name).isEmpty())
        }
    }

    @Test
    fun aPlaceCanComeFirstInALiveTag() {
        for (title in listOf("Song (BBC Radio 1 Live Version)", "Song - Acoustic Live Version", "Song [MTV Unplugged Live Ver.]", "Song (Radio 1: Live)")) {
            assertTrue(title, Takes.saysLive(title))
        }
        for (title in listOf("Song (Long Live)", "Song (BBC Radio 1 Version)", "Song (Alive Version)", "Song (Live Forever Version)")) assertFalse(title, Takes.saysLive(title))
    }

    /** Whichever songs a tag names, the song as it is can be one: then it says nothing of each. */
    @Test
    fun anAlbumWithTheSongAndAnotherTakeOfItSaysNeither() {
        for (tag in listOf("Main + Instrumental", "Main & Instrumental", "Vocal & Instrumental", "Original Vocals & Karaoke", "Original & Karaoke",
            "Karaoke + Vocal Version", "Radio Edit & Instrumental", "Extended & Instrumental", "Album and Instrumental", "Clean, Dirty and Instrumental",
            "Main, Instrumental & Acapella", "Karaoke / Remix / Single Mix + Instrumental", "Original und Karaoke", "Single plus Instrumental",
            "Remix + Original", "Original Mix & Remix", "Live & Original", "+ Original Karaoke", "+4 Karaoke", "& Instrumental", "Incl. Instrumental",
            "Including Karaoke Version", "Including Original Karaoke Tracks; 2022 Lacquer Master Sound", "inkl. Karaoke-Version", "Incl. Remix",
            "2 Track mit Instrumental Version", "Extended with Instrumental", "With Original Karaoke", "オリジナル・カラオケ付")) {
            for ((album, own) in mapOf("Hits ($tag)" to "Hits ", "Hits - $tag" to "Hits ", "Hits (Deluxe) [$tag]" to "Hits (Deluxe) ")) {
                assertEquals(album, own, Takes.withoutAddedSongs(album))
                assertTrue(album, Takes.albumVersions(album).isEmpty() && !Takes.saysLiveOnAlbum(album))
            }
        }
        for ((tag, take) in listOf("Karaoke Version with Backing Vocals" to Takes.Take.KARAOKE, "Instrumental + Backing Vocals" to Takes.Take.INSTRUMENTAL,
            "Karaoke + Instrumental Version" to Takes.Take.INSTRUMENTAL, "Karaoke Version by Main & Band" to Takes.Take.KARAOKE,
            "Instrumental + Slowed" to Takes.Take.INSTRUMENTAL, "Instrumental, Radio Edit" to Takes.Take.INSTRUMENTAL,
            "Instrumental / Radio Edit" to Takes.Take.INSTRUMENTAL, "Instrumental Version & Remix Version" to Takes.Take.REMIX,
            "Piano & Strings Instrumental" to Takes.Take.INSTRUMENTAL, "Piano & Vocal" to Takes.Take.PIANO, "Remix & Radio Edit" to Takes.Take.REMIX,
            "Original Karaoke" to Takes.Take.KARAOKE, "Acoustic, Including Karaoke" to Takes.Take.KARAOKE, "Cover with Piano" to Takes.Take.COVER,
            "With Original Demo" to null)) {
            assertEquals(tag, "Hits ($tag)", Takes.withoutAddedSongs("Hits ($tag)"))
            assertEquals(tag, setOfNotNull(take), Takes.albumVersions("Hits ($tag)"))
        }
        for (tag in listOf("Live with Acoustic Guitar", "Live, Including Acoustic Songs", "Live with Instrumental Songs")) assertTrue(tag, Takes.saysLiveOnAlbum("Hits ($tag)"))
        assertEquals("Main & Karaoke", Takes.withoutAddedSongs("Main & Karaoke"))
    }

    @Test
    fun anAlbumsNameLosesTheTagsOfTheSongsAnEditionAdds() {
        fun nested(tag: String, depth: Int) = "Hits ${"(".repeat(depth)}$tag Hall${")".repeat(depth)}"
        for ((album, own) in mapOf(
            "Hits (Live Sessions Bonus Disc)" to "Hits ",
            "Hits [ライブ・ボーナストラック] (Live)" to "Hits  (Live)",
            "Hits （Ｌｉｖｅ　Ｂｏｎｕｓ　Ｔｒａｃｋｓ）" to "Hits ",
            "Hits - Live Bonus Tracks - Remastered" to "Hits - Remastered",
            "Hits (Bonus Disc (Live)) (Live)" to "Hits  (Live)",
            "Bonus Tracks" to "Bonus Tracks",
            "Hits) (Live" to "Hits) (Live",
            "Hits (Live)" to "Hits (Live)",
            // As deep as any tag is read.
            nested("(Bonus)", 15) to nested("", 15),
            nested("(Bonus)", 16) to nested("(Bonus)", 16),
        )) assertEquals(album, own, Takes.withoutAddedSongs(album))
    }

    @Test
    fun looseVersionWordsSayWhichTakeInAnyScript() {
        for ((take, words) in mapOf(
            Takes.Take.REMIX to listOf("Remix", "ＲＥＭＩＸ", "リミックス", "리믹스", "混音"),
            Takes.Take.ACOUSTIC to listOf("Acoustic", "Acústico", "アコースティック"),
            Takes.Take.KARAOKE to listOf("Karaoke", "カラオケ", "노래방"),
            Takes.Take.INSTRUMENTAL to listOf("Off Vocal", "Instrumental", "伴奏"),
            Takes.Take.SHORT to listOf("TVサイズ", "TVバージョン", "TVヴァージョン")
        )) for (word in words) {
            assertEquals(word, setOf(take), Takes.looseTakes("Song $word Version"))
        }
        for (name in listOf("Song Mix", "Song Ver", "Song Session", "Live Forever", "Song (feat. Cover Band)")) {
            assertTrue(name, Takes.looseTakes(name).isEmpty())
        }
    }

    @Test
    fun aTagThatOnlyHoldsAWordOfATakeSaysNothing() {
        val none = listOf(
            // A show's name in quotes, a credit, a guest, a producer, another song's name and a version no list holds.
            "偽の歌", "偽の歌 (TVアニメ「ライブ」オープニングテーマ)", "偽の歌 - TVアニメ「ライブ」エンディングテーマ", "偽の歌 (TV主題歌)", "偽の歌 (with Live Crew)", "偽の歌 (prod. Live Crew)",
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
        for ((name, take) in listOf("Song (Live Karaoke)" to Takes.Take.KARAOKE, "Song (Live Demo)" to Takes.Take.DEMO)) {
            assertEquals(name, setOf(Takes.Take.LIVE, take), Takes.takesInTags(name, includeUnclearLive = false))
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
            "Album (Unplugged Piano Session)", "Album (アンプラグド)", "Album (언플러그드)", "Album (Ｕｎｐｌｕｇｇｅｄ)",
            "Album（Unplugged）", "Album【Unplugged】", "Album (UNPLUGGED)", "Album (Unplugged Version)", "Album (Unplugged Ver.)",
            "Album (Unplugged Session)", "Album (Unplugged Live)", "Album (Unplugged 2019)", "Album (Unplugged in New York)",
            "Album (Unplugged Remastered)", "Album (Unplugged) (Deluxe Edition)", "Album (Unplugged Edit)", "Album (Unplugged Acoustic)",
            // A session's or a place's name reads the same in any script: only a take at the end makes the tag that take.
            "Album (アンプラグド・ピアノ・セッション)", "Album (Unplugged at ギター Hall)", "Album (언플러그드 Piano Session)", "Album (2019 アンプラグド)",
            "Album (2019アンプラグド)", "Album (Unplugged Remix Hall)", "Album (Unplugged Piano)", "Album (アンプラグド・ピアノ)")) {
            assertTrue(album, Takes.saysLiveOnAlbum(album))
        }
        // A tag that starts with how a live take was played but says another take too is that other take: "(Session Remix)".
        for (album in listOf("Album (Unplugged) (Remix)", "Album (Live Remix)", "Album (ライブ カバー)", "Album (Live) (Karaoke)",
            "Album", "Album (Remix)", "Album (Karaoke)", "Album (Acoustic)", "Album (MTV Unplugged)", "Unplugged",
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
        for (take in listOf("(Live ver.)", "(En Vivo)", "(En Vivo ver.)", "(Ao Vivo)", "(En Directo)", "(Live) [MTV Unplugged]",
            "(Acústico MTV) (Ao Vivo)", "(MTV Acústico) (En Vivo)", "(Live) - 2023 Mix", "(Live) - 1999 Mix", "(Live) (2009 Stereo Mix)",
            "(Live) (Mono Mix)", "(ライブver.)", "(ライブ ver.)", "(Live) (Unplugged ver.)", "(Live Session)",
            "(Live in Concert)", "(Live Concert)", "(Live Sessions)", "(Live Tour)", "(Live at Wembley, World Tour 2019)")) {
            assertFalse(take, Takes.saysAnotherVersionThanLive("Fake Song $take"))
            assertFalse(take, Takes.saysAnotherVersionBesidesLive("Fake Song $take"))
        }
        assertFalse(Takes.saysAnotherVersionThanLive("Fake Song (Unplugged ver.)"))
        for (take in listOf("(Live Acoustic)", "(Live Cover)", "(Live Karaoke)", "(Live Instrumental)", "(Live Piano Session)",
            "(Live) (Short ver.)", "(Live) (TV ver.)", "(Live) (Movie ver.)", "(Live) (Short Version)", "(Live) (TV Size)",
            "(Live) (TVバージョン)", "(Live) (ＴＶバージョン)", "(Live) (TVヴァージョン)",
            "(Live ver.) (Short ver.)", "(Acústico) (Ao Vivo)", "(Live) (Club Mix)", "(Live) (Disco Mix)", "(Live Mix)",
            "(Live) - 1899 Mix", "(Live) - 2100 Mix", "(Live) - 202 Mix", "(Live) - 2023 Mix (Club Mix)")) {
            assertTrue(take, Takes.saysAnotherVersionThanLive("Fake Song $take"))
        }
        for (album in listOf("Hits- Ao Vivo Em Salvador", "En Vivo", "Lo Mejor En Directo 2019")) assertTrue(album, Takes.saysInConcert(album))
        for (album in listOf("Vivo En Madrid", "Vivo", "Live in Paris", "Directo al Corazón", "")) assertFalse(album, Takes.saysInConcert(album))
    }

    @Test
    fun anAlbumTagNamingAnUnpluggedShowSaysLiveWhateverComesBeforeTheWord() {
        // Issue #1582: "(MTV Unplugged)" is the concert, as "(Unplugged)" is, and so is a place after the word.
        val shows = listOf(
            "Quiet Rooms (MTV Unplugged)", "Quiet Rooms (Unplugged in New York)", "Quiet Rooms (Live & Unplugged)", "Quiet Rooms (Unplugged)",
            "Quiet Rooms - Unplugged (Deluxe)", "Quiet Rooms (Unplugged) [Deluxe]", "Quiet Rooms [MTV Unplugged (Deluxe Edition)]",
            "Quiet Rooms （ＭＴＶ　Ｕｎｐｌｕｇｇｅｄ）", "(MTV Unplugged) Quiet Rooms", "Quiet Rooms (Unplugged at the Roundhouse)",
            "Quiet Rooms (Unplugged from Studio 8H)", "Quiet Rooms (Unplugged Live)",
            "Quiet Rooms (Acústico MTV)", "Quiet Rooms (MTV Acústico)"
        )
        for (album in shows) assertTrue(album, Takes.namesUnpluggedShow(album, "Band"))
        assertFalse(Takes.namesUnpluggedShow("Quiet Rooms (Acústico MTV) (Remix)", "Band"))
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
        assertEquals(Takes.Take.REMIX, Takes.saysAnotherTake("偽の歌 (Live (Remix))"))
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
    fun notesInNoTagAreOneNoteAndNoneIsNone() {
        assertEquals(setOf("live", "remastered"), Takes.notesApart("(Live) [Remastered]"))
        assertEquals(setOf("studio"), Takes.notesApart("—Studio"))
        assertEquals(emptySet<String>(), Takes.notesApart(""))
    }

    @Test
    fun eachWayOfWritingADiscoNoteLeavesTheSameAlbum() {
        for (album in listOf("Album (ディスコ版)", "Album - Ｄｉｓｃｏ　Ｖｅｒ．", "Album [Disco Mix]", "Album (プロモーション用ディスコ版)")) {
            assertEquals(album, "album", Takes.withoutDiscoNote(album))
        }
        assertEquals("discoalbum", Takes.withoutDiscoNote("Disco Album"))
    }
}

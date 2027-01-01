package com.astrovm.crosstune

import org.junit.Assert.*
import org.junit.Test

class RecordingKeyTest {
    private val song = MusicMetadata("Demo", "Band")

    @Test fun tidalCanRuleOutARecordingOnlyWithTwoTrackIds() {
        val app = MusicService.TIDAL.packageName
        val recording = RecordingKey.playing(app, "TRACK::35986331", 186_000)
        val link = "https://tidal.com/browse/track/35986332"
        assertTrue(RecordingKey.anotherTidalTrack(recording, link))
        assertFalse(RecordingKey.anotherTidalTrack(recording, "https://tidal.com/track/35986331"))
        assertFalse(RecordingKey.anotherTidalTrack(recording, "https://www.deezer.com/track/35986332"))
        assertFalse(RecordingKey.anotherTidalTrack(recording, MusicService.TIDAL.searchUrl("Song Band")))
        assertFalse(RecordingKey.anotherTidalTrack(RecordingKey.playing("other", "TRACK::35986331", null), link))
        assertFalse(RecordingKey.anotherTidalTrack(RecordingKey.playing(app, null, 186_000), link))
        assertFalse(RecordingKey.anotherTidalTrack(null, link))
    }

    @Test fun anExactPlayingLinkCanKeepItsInstrumentalAlbumWhenTheSessionOmitsIt() {
        val album = "Album (Instrumentals)"
        val opened = song.copy(url = "https://www.deezer.com/us/track/123", album = album)
        val played = song.copy(url = "https://www.deezer.com/track/123", recordingId = "deezer:123")
        assertEquals(album, RecordingKey.asPlayed(opened, played).instrumentalAlbum)
        assertNull(RecordingKey.asPlayed(opened, played.copy(url = "https://www.deezer.com/track/456")).instrumentalAlbum)
        assertEquals(album, RecordingKey.asPlayed(opened.copy(recordingId = played.recordingId), played.copy(url = null)).instrumentalAlbum)
        val opaque = played.copy(url = null, recordingId = "deezer:catalog:duration:200000")
        assertEquals(album, RecordingKey.asPlayed(opened.copy(recordingId = opaque.recordingId), opaque).instrumentalAlbum)
        val approximate = song.copy(recordingId = "deezer:duration:200000")
        assertNull(RecordingKey.asPlayed(opened.copy(recordingId = approximate.recordingId), approximate).instrumentalAlbum)
        // A player that names no recording says nothing of the one opened, whatever the opened one names.
        assertNull(RecordingKey.asPlayed(opened.copy(recordingId = "deezer:123"), song.copy(lengthMs = 200_000)).instrumentalAlbum)
        assertNull(RecordingKey.asPlayed(opened, song.copy(recordingId = "player:other")).instrumentalAlbum)
    }

    @Test fun filesAndKnownLocalLibrariesNotStreamingLinksGetTheFileFallback() {
        assertTrue(RecordingKey.localFile(song.copy(url = "/storage/music/fake.flac")))
        assertTrue(RecordingKey.localFile(song.copy(url = "content://media/external/audio/media/1")))
        assertTrue(RecordingKey.localFile(song.copy(recordingId = "unknown:file:///music/fake.flac")))
        assertTrue(RecordingKey.localFile(song.copy(recordingId = "com.rhmsoft.pulsar:42")))
        assertTrue(RecordingKey.localFile(song.copy(recordingId = "org.fossify.musicplayer:105", lengthMs = 358_999)))
        assertTrue(RecordingKey.localFile(song.copy(url = " ", recordingId = "org.fossify.musicplayer:105")))
        assertTrue(RecordingKey.localFile(song.copy(playedBy = "org.fossify.musicplayer")))
        for (player in listOf(
            "com.simplemobiletools.musicplayer", "com.maxmpz.audioplayer", "com.piyush.music", "org.oxycblt.auxio",
            "code.name.monkey.retromusic", "com.sec.android.app.music", "org.akanework.gramophone",
            "ch.blinkenlights.android.vanilla", "com.foobar2000.foobar2000", "com.aimp.player", "org.lineageos.twelve"
        )) {
            assertTrue(player, RecordingKey.localFile(song.copy(recordingId = "$player:1")))
        }
        assertFalse(RecordingKey.localFile(song))
        assertFalse(RecordingKey.localFile(song.copy(url = "//example.com/music/fake.flac")))
        assertFalse(RecordingKey.localFile(song.copy(recordingId = "com.spotify.music:42")))
        assertFalse(RecordingKey.localFile(song.copy(playedBy = "com.spotify.music")))
        assertFalse(RecordingKey.localFile(song.copy(recordingId = "com.spotify.music:42", playedBy = "org.fossify.musicplayer")))
        assertFalse(RecordingKey.localFile(song.copy(recordingId = "in.krosbits.musicolet:42", url = "https://youtu.be/abcdefghijk")))
        assertFalse(RecordingKey.localFile(song.copy(playedBy = "org.fossify.musicplayer", url = "https://youtu.be/abcdefghijk")))
        val nonLocal = MusicService.entries.flatMap { it.appPackages } +
            Frontend.entries.mapNotNull { it.packageName } +
            listOf(
                RadioGarden.PACKAGE, "com.android.chrome", "org.mozilla.firefox", "com.brave.browser",
                "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.hiby.music", "com.extreamsd.usbaudioplayerpro"
            )
        for (app in nonLocal) {
            assertFalse(app, RecordingKey.localFile(song.copy(recordingId = "$app:42")))
        }
    }

    @Test fun anAppThatGivesNoLinkLeavesTheOneTheSongWasOpenedBy() {
        val opened = song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")
        val played = RecordingKey.asPlayed(opened, song.copy(lengthMs = 200_000, recordingId = "music:duration:200000"))
        assertEquals("abcdefghijk", RecordingKey.youTubeId(played))
        assertEquals(200_000L, played.lengthMs)
        assertEquals("music:duration:200000", played.recordingId)
        // One the app gives is the one it plays.
        assertEquals("https://example.com/other", RecordingKey.asPlayed(opened, song.copy(url = "https://example.com/other", recordingId = "music:other")).url)
    }

    @Test fun theLengthItWasHeardOrOpenedAtStaysAHintToItsTakes() {
        val silent = song.copy(recordingId = "music:one")
        val played = RecordingKey.asPlayed(song.copy(lengthMs = 200_000), silent)
        assertNull(played.lengthMs)
        assertEquals(200_000L, played.heardLengthMs)
        // Played again by what says nothing either, it's still what was heard.
        assertEquals(200_000L, RecordingKey.asPlayed(played, silent).heardLengthMs)
    }

    @Test fun recordingsAndLengthsKeepTheirOwnWords() {
        val keys = listOf(song, song.copy(lengthMs = 100_000), song.copy(lengthMs = 101_000),
            song.copy(recordingId = "player:one"), song.copy(recordingId = "player:two"),
            song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk"),
            song.copy(url = "https://music.youtube.com/watch?v=lmnopqrstuv"))
            .map(RecordingKey::of)
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(RecordingKey.of(song), RecordingKey.of(song.copy(title = "DEMO", artist = "BAND")))
        assertEquals(RecordingKey.of(song), RecordingKey.of(song.copy(lengthMs = 0, url = "https://example.com")))
        assertEquals(RecordingKey.of(song), RecordingKey.of(song.copy(url = "https://open.spotify.com/artist/4Z8W4fKeB5YxbusRsdQVPb")))
        assertEquals(RecordingKey.of(song.copy(url = "https://youtu.be/abcdefghijk")), RecordingKey.of(song.copy(url = "https://www.youtube.com/watch?v=abcdefghijk&t=4")))
        assertEquals(RecordingKey.of(song.copy(recordingId = "player:one")), RecordingKey.of(song.copy(recordingId = "player:one", url = "https://youtu.be/abcdefghijk")))
    }

    @Test fun takesNothingTellsApartShareOneKey() {
        // The same title, artist and length, and a player that names neither an album nor its own recording: nothing
        // better can be known, so they share one cache entry. A named album or recording would part them.
        val one = song.copy(lengthMs = 200_000)
        val other = song.copy(lengthMs = 200_000, artworkUrl = "https://example.com/other.jpg")
        assertEquals(RecordingKey.of(one), RecordingKey.of(other))
        assertNotEquals(RecordingKey.of(one), RecordingKey.of(other.copy(album = "Album (Instrumentals)")))
        assertNotEquals(RecordingKey.of(one), RecordingKey.of(other.copy(recordingId = "player:other")))
    }

    @Test fun anAlbumOfInstrumentalsIsTheSameAlbumWhateverItsPlural() {
        val plural = song.copy(lengthMs = 200_000, album = "Album (Instrumentals)")
        val singular = plural.copy(album = "Album (Instrumental)")
        assertEquals(RecordingKey.of(plural), RecordingKey.of(singular))
        assertNotEquals(RecordingKey.of(plural), RecordingKey.of(plural.copy(album = "Other Album (Instrumentals)")))
    }

    @Test fun theLengthAKeyHoldsComesAheadOfItsAlbum() {
        val album = "Album (Instrumentals)"
        assertEquals(200_000L, RecordingKey.lengthIn("17\u0000demo\u0000band\u0000200000"))
        assertEquals(200_000L, RecordingKey.lengthIn(RecordingKey.of(song.copy(lengthMs = 200_000, album = album)).let { "17\u0000$it" }))
        assertEquals(200_000L, RecordingKey.lengthIn(RecordingKey.of(song.copy(recordingId = "a:1", lengthMs = 200_000, album = album)).let { "17\u0000$it" }))
        assertNull(RecordingKey.lengthIn("17\u0000demo\u0000band"))
        assertNull(RecordingKey.lengthIn("17\u0000" + RecordingKey.of(song.copy(album = album))))
        assertNull(RecordingKey.lengthIn("17\u0000demo\u0000band\u0000player:one"))
    }

    @Test fun onlyAnActualYouTubeLinkIdentifiesTheVideo() {
        assertEquals("abcdefghijk", RecordingKey.youTubeId(song.copy(url = "https://youtu.be/abcdefghijk")))
        assertEquals("abcdefghijk", RecordingKey.youTubeId(song.copy(url = "https://music.youtube.com/watch?v=abcdefghijk")))
        assertNull(RecordingKey.youTubeId(song))
        assertNull(RecordingKey.youTubeId(song.copy(url = "invalid")))
        assertNull(RecordingKey.youTubeId(song.copy(url = "https://open.spotify.com/track/4Z8W4fKeB5YxbusRsdQVPb")))
        assertNull(RecordingKey.youTubeId(song.copy(url = "https://www.youtube.com/playlist?list=PLabcdefghijklmn")))
    }

    @Test fun aPlayerWithoutIdsCanStillSeparateVideoEdits() {
        assertEquals("app:one", RecordingKey.playing("app", "one", 10_000))
        assertEquals("app:duration:10000", RecordingKey.playing("app", "", 10_000))
        assertEquals("app:duration:10000", RecordingKey.playing("app", null, 10_000))
        assertNull(RecordingKey.playing("app", " ", 0))
        assertNull(RecordingKey.playing("app", null, null))
    }

    @Test fun wordsAreKeptByTheSignsOfANameThatIsNothingElseAndReadAsTheyWereKeptBefore() {
        val note = song.copy(title = "♪", recordingId = "app:one", lengthMs = 200_000)
        val named = song.copy(recordingId = "app:one", lengthMs = 200_000)
        assertEquals(listOf(RecordingKey.ofWords(note), RecordingKey.of(note)), RecordingKey.everyOfWords(note))
        assertNotEquals(RecordingKey.ofWords(note), RecordingKey.of(note))
        // A name in letters has one key, and one that says no recording might be any song named by signs.
        assertEquals(listOf(RecordingKey.of(named)), RecordingKey.everyOfWords(named))
        val any = note.copy(recordingId = null, lengthMs = null)
        assertEquals(listOf(RecordingKey.ofWords(any)), RecordingKey.everyOfWords(any))
        // A blank ID is any song's, so only its link says which this is.
        val linked = note.copy(recordingId = " ", url = "https://www.deezer.com/track/123")
        assertEquals(listOf(RecordingKey.ofWords(linked), RecordingKey.of(linked.copy(recordingId = null))), RecordingKey.everyOfWords(linked))
    }
}

package com.astrovm.crosstune

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HistoryStoreTest {

    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("history_test", Context.MODE_PRIVATE)
    private val store = HistoryStore(preferences)

    /** A matcher's version from before albums' answers were kept by the link they came from: older than an album's now. */
    private val beforeLinksCounted = HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION - 1
    // What an album and a TIDAL album are kept at now: the matcher's version for them, or their floor where that's higher.
    private val albumsVersion = maxOf(matchVersion(MusicService.DEEZER, ItemType.ALBUM), HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION)
    private val tidalAlbumsVersion = maxOf(matchVersion(MusicService.TIDAL, ItemType.ALBUM), HistoryStore.FIRST_TIDAL_EDITION_MATCH_VERSION)
    private val tidalArtistsVersion = matchVersion(MusicService.TIDAL, ItemType.ARTIST)

    private fun entry(n: Int, type: ItemType = ItemType.TRACK, service: MusicService = MusicService.DEEZER) =
        HistoryEntry(
            MusicLink(service, type, "$n", "https://example.com/${service.name}/$type/$n"),
            MusicMetadata("Title $n", "Artist $n", type)
        )

    @Test
    fun aPlaylistInRecentStillNamesTheRecordingAndItsEdition() {
        val live = MusicMetadata("Thunderstruck (Live - 1991)", "AC/DC", lengthMs = 394_000, isrc = "AUAP09200021", explicit = false)
        val playlist = entry(1, ItemType.PLAYLIST)
        val tracks = listOf(live, live.copy(isrc = null, explicit = true), live.copy(lengthMs = null, explicit = null))
        store.add(playlist.copy(metadata = playlist.metadata.copy(tracks = tracks)))
        assertEquals(tracks, HistoryStore(preferences).load().single().metadata.tracks)
    }

    @Test
    fun recognizedSongsRoundTripWithPreparedDestinations() {
        val url = "https://www.google.com/search?q=A%20Song%20by%20Example%20Band"
        val song = HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), MusicMetadata("A Song", "Example Band"))
        store.add(song)
        val prepared = PreparedLink("https://music.youtube.com/watch?v=abcdefghijk", true, true)
        store.remember(url, "YOUTUBE_MUSIC", prepared)
        assertEquals(song.copy(destinationLinks = mapOf("YOUTUBE_MUSIC" to prepared)), HistoryStore(preferences).load().first())
    }

    @Test
    fun linksFoundBeforeTheMatchingChangedAreFoundAgain() {
        store.add(entry(1))
        val url = entry(1).link.url
        store.remember(url, "YOUTUBE_MUSIC", PreparedLink("https://music.youtube.com/watch?v=upload00000", exact = true, matchingEnabled = true))
        store.remember(url, "DEEZER", PreparedLink("https://www.deezer.com/search/Title", exact = false, matchingEnabled = true))
        // The old exact link is looked for again, and kept until that's answered. The destination's ordinary search stays.
        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        old.getJSONObject(0).getJSONObject("destinations").getJSONObject("YOUTUBE_MUSIC").put("matcher", 11)
        preferences.edit().putString(HistoryStore.KEY_HISTORY, old.toString()).commit()
        val links = HistoryStore(preferences).load().first().destinationLinks
        assertEquals(mapOf("YOUTUBE_MUSIC" to 11, "DEEZER" to null), links.mapValues { it.value.olderMatcher })
        assertEquals(listOf(false, true), listOf("YOUTUBE_MUSIC", "DEEZER").map { links.getValue(it).lasting })
    }

    @Test
    fun eachDestinationKeepsTheHighestVersionThatApplies() {
        // TIDAL songs and albums and the songs YouTube Music finds have their own versions.
        val kinds = listOf(ItemType.ALBUM, ItemType.PLAYLIST, ItemType.TRACK, ItemType.ARTIST)
        val services = listOf(
            MusicService.TIDAL, MusicService.DEEZER, MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE, MusicService.APPLE_MUSIC, MusicService.QOBUZ, MusicService.SPOTIFY
        )
        val targets = services.map { Destination.Service(it) } + listOf(
            Destination.Service(MusicService.YOUTUBE_MUSIC, "app.morphe.android.apps.youtube.music"),
            Destination.Alternative(Frontend.METROLIST), Destination.Alternative(Frontend.NEWPIPE)
        )
        val found = PreparedLink("https://example.com/found", exact = true, matchingEnabled = true)
        val answers = targets.associate { it.key to found }
        val entries = kinds.mapIndexed { n, type -> entry(n, type, MusicService.SPOTIFY).copy(destinationLinks = answers) }
        val versions = kinds.map { type ->
            targets.associate { target ->
                target.key to when (type) {
                    ItemType.ALBUM, ItemType.PLAYLIST -> if (target.matchService == MusicService.TIDAL) tidalAlbumsVersion else albumsVersion
                    ItemType.TRACK -> SONG_MATCH_VERSION
                    ItemType.ARTIST -> if (target.matchService == MusicService.TIDAL) tidalArtistsVersion else BASE_MATCH_VERSION
                }
            }
        }
        // The artist rules apply to every destination, past every kind's own floor.
        assertEquals(listOf(40, 32, 32), listOf(SONG_MATCH_VERSION, BASE_MATCH_VERSION, albumsVersion))
        store.replace(entries)
        // Kept now, each stays.
        assertEquals(entries, HistoryStore(preferences).load())
        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        // Albums and playlists before answers were kept by their link, songs and artists before wide guest markers.
        val kept = kinds.map { if (it == ItemType.ALBUM || it == ItemType.PLAYLIST) beforeLinksCounted else BASE_MATCH_VERSION - 1 }
        for (index in 0 until old.length()) {
            val destinations = old.getJSONObject(index).getJSONObject("destinations")
            for ((service, current) in versions[index]) {
                val answer = destinations.getJSONObject(service)
                assertEquals("${kinds[index]} on $service", current, answer.getInt("matcher"))
                answer.put("matcher", kept[index])
            }
        }
        preferences.edit { putString(HistoryStore.KEY_HISTORY, old.toString()) }
        val again = HistoryStore(preferences).load()
        assertEquals(kinds, again.map { it.link.type })
        // All those answers need another lookup.
        assertEquals(
            versions.mapIndexed { index, current -> current.mapValues { (_, version) -> kept[index].takeIf { it != version } } },
            again.map { entry -> entry.destinationLinks.mapValues { it.value.olderMatcher } }
        )
    }

    @Test
    fun recentChecksAppleAlbumLinksAgainOnlyForDeezerAndTidal() {
        val found = PreparedLink("https://example.com/found", exact = true, matchingEnabled = true)
        val answers = listOf("DEEZER", "TIDAL", "YOUTUBE_MUSIC").associateWith { found }
        val album = entry(1, ItemType.ALBUM, MusicService.APPLE_MUSIC).copy(destinationLinks = answers)
        val song = entry(2, ItemType.TRACK, MusicService.APPLE_MUSIC).copy(destinationLinks = answers)
        store.replace(listOf(album, song))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val kept = stored.getJSONObject(0).getJSONObject("destinations")
        assertEquals(listOf(36, 36, 32), answers.keys.map { kept.getJSONObject(it).getInt("matcher") })
        assertEquals(SONG_MATCH_VERSION, stored.getJSONObject(1).getJSONObject("destinations").getJSONObject("TIDAL").getInt("matcher"))
        for (version in listOf(32, 35)) {
            listOf("DEEZER", "TIDAL").forEach { kept.getJSONObject(it).put("matcher", version) }
            preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
            val loaded = HistoryStore(preferences).load()
            val expected = mapOf("DEEZER" to version, "TIDAL" to version, "YOUTUBE_MUSIC" to null)
            assertEquals(expected, loaded.first().destinationLinks.mapValues { it.value.olderMatcher })
            assertEquals(answers, loaded.last().destinationLinks)
        }
    }

    @Test
    fun aDeezerSongsTidalLinkIsKeptOnlyFromWhenItsOwnEditionCounted() {
        val tidal = MusicService.TIDAL.name
        val song = entry(1).copy(destinationLinks = mapOf(tidal to PreparedLink("https://tidal.com/browse/track/1", exact = true, matchingEnabled = true)))
        store.add(song)
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        fun kept(version: Int): PreparedLink? {
            stored.getJSONObject(0).getJSONObject("destinations").getJSONObject(tidal).put("matcher", version)
            preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
            return HistoryStore(preferences).load().single().destinationLinks[tidal]
        }
        // Before, it could be the opposite edition's.
        assertNull(kept(31))
        // It opens while its new lookup can't answer.
        assertEquals(song.destinationLinks.getValue(tidal).copy(olderMatcher = 32), kept(32))
        assertEquals(song.destinationLinks.getValue(tidal), kept(SONG_MATCH_VERSION))
    }

    @Test
    fun recentRetriesOldSpotifySearchesOnlyWhenMatchingWasOn() {
        val search = PreparedLink("https://open.spotify.com/search/demo", exact = false, matchingEnabled = true)
        val key = MusicService.SPOTIFY.name
        for (n in 1..2) store.add(entry(n).copy(destinationLinks = mapOf(key to search.copy(matchingEnabled = n == 1))))
        val saved = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        for (i in 0..1) saved.getJSONObject(i).getJSONObject("destinations").getJSONObject(key).put("matcher", 29)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, saved.toString()) }
        val again = HistoryStore(preferences).load().map { it.destinationLinks.getValue(key) }
        assertEquals(listOf(search.copy(matchingEnabled = false), search.copy(olderMatcher = 29)), again)
    }

    @Test
    fun aSongMissedAnywhereIsLookedUpAgain() {
        // A song of a live album may be found now on every service, and in the apps that play a service's music.
        val keys = MusicService.entries.map { it.name } +
            listOf(Frontend.METROLIST, Frontend.NEWPIPE, Frontend.NEWPIPE_SOUNDCLOUD).map { Destination.Alternative(it).key }
        val miss = PreparedLink("https://example.com/search", exact = false, matchingEnabled = true)
        // One that wasn't looked for, and one of no service Crosstune knows, stay as they are.
        val off = miss.copy(matchingEnabled = false)
        val original = entry(1).copy(destinationLinks = keys.associateWith { miss } + ("NO_SERVICE" to miss))
        val unlooked = entry(2).copy(destinationLinks = mapOf(MusicService.APPLE_MUSIC.name to off))
        val artist = entry(3, type = ItemType.ARTIST).copy(destinationLinks = mapOf(MusicService.APPLE_MUSIC.name to miss))
        store.replace(listOf(original, unlooked, artist))
        val saved = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val previous = SONG_MATCH_VERSION - 1
        for (at in 0 until saved.length()) {
            val destinations = saved.getJSONObject(at).getJSONObject("destinations")
            destinations.keys().forEach { destinations.getJSONObject(it).put("matcher", previous) }
        }
        preferences.edit { putString(HistoryStore.KEY_HISTORY, saved.toString()) }

        val older = keys.associateWith { miss.copy(olderMatcher = previous) } + ("NO_SERVICE" to miss)
        assertEquals(listOf(original.copy(destinationLinks = older), unlooked, artist), HistoryStore(preferences).load())
    }

    @Test
    fun anotherWriteKeepsWhatAnOlderMatcherFound() {
        // An answer kept by an older matcher is to be looked up again, not lost: writing anything else to Recent, as another
        // link opened, keeps it, still by the version it was found by.
        val album = entry(1, type = ItemType.ALBUM).copy(
            destinationLinks = mapOf(
                "TIDAL" to PreparedLink("https://tidal.com/browse/album/7", exact = true, matchingEnabled = true),
                "DEEZER" to PreparedLink("https://www.deezer.com/search/Title%201", exact = false, matchingEnabled = true)
            )
        )
        store.add(album)
        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val destinations = old.getJSONObject(0).getJSONObject("destinations")
        destinations.keys().forEach { destinations.getJSONObject(it).put("matcher", beforeLinksCounted) }
        preferences.edit { putString(HistoryStore.KEY_HISTORY, old.toString()) }
        HistoryStore(preferences).add(entry(2))
        val kept = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null)).getJSONObject(1).getJSONObject("destinations")
        assertEquals(setOf("TIDAL", "DEEZER"), kept.keys().asSequence().toSet())
        assertEquals(listOf(beforeLinksCounted, beforeLinksCounted), listOf("TIDAL", "DEEZER").map { kept.getJSONObject(it).getInt("matcher") })
        assertEquals("https://tidal.com/browse/album/7", kept.getJSONObject("TIDAL").getString("url"))
    }

    @Test
    fun oldPrestoSearchesForAlbumsAreReplacedButSongSearchesStay() {
        val service = MusicService.PRESTO_MUSIC.name
        val search = PreparedLink("https://streaming.prestomusic.com/explore/results/albums?search=Title", false, true)
        val album = entry(1, type = ItemType.ALBUM).copy(destinationLinks = mapOf(service to search))
        val song = entry(2).copy(destinationLinks = mapOf(service to search))
        store.replace(listOf(album, song))
        assertEquals(listOf(album, song), HistoryStore(preferences).load())

        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val storedAlbum = old.getJSONObject(0).getJSONObject("destinations").getJSONObject(service)
        assertEquals(albumsVersion, storedAlbum.getInt("matcher"))
        storedAlbum.put("matcher", 11)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, old.toString()) }
        assertEquals(listOf(album.copy(destinationLinks = mapOf(service to search.copy(olderMatcher = 11))), song), HistoryStore(preferences).load())
    }

    @Test
    fun tidalArtistsFoundBeforeTheFansRuleRanOnTheSongSearchAreFoundAgain() {
        // An earlier matcher could open another Low for the band (Issue #1381), so its TIDAL artists are looked up again.
        val service = MusicService.TIDAL.name
        val artist = entry(1, type = ItemType.ARTIST).copy(destinationLinks = mapOf(service to PreparedLink("https://tidal.com/browse/artist/40977172", true, true)))
        val song = entry(2).copy(destinationLinks = mapOf(service to PreparedLink("https://tidal.com/browse/track/1", true, true)))
        store.replace(listOf(artist, song))
        assertEquals(listOf(artist, song), HistoryStore(preferences).load())

        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val storedArtist = old.getJSONObject(0).getJSONObject("destinations").getJSONObject(service)
        assertEquals(tidalArtistsVersion, storedArtist.getInt("matcher"))
        // Versions go up in one line: each kind's past the ones before it, and the matcher's below them all or past them all,
        // never between, or what's kept at one would be taken as found by the other.
        val floors = listOf(HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION, HistoryStore.FIRST_TIDAL_EDITION_MATCH_VERSION, FIRST_TIDAL_ARTIST_MATCH_VERSION)
        assertEquals(floors.sorted().distinct(), floors)
        assertTrue(BASE_MATCH_VERSION < floors.first() || BASE_MATCH_VERSION > floors.last())
        assertTrue(SONG_MATCH_VERSION >= BASE_MATCH_VERSION)
        assertEquals(SONG_MATCH_VERSION, old.getJSONObject(1).getJSONObject("destinations").getJSONObject(service).getInt("matcher"))
        storedArtist.put("matcher", 18)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, old.toString()) }
        // Kept, marked as the older matcher's, so it opens only while its new lookup can't answer.
        val older = artist.destinationLinks.mapValues { (_, prepared) -> prepared.copy(olderMatcher = 18) }
        assertEquals(listOf(artist.copy(destinationLinks = older), song), HistoryStore(preferences).load())
    }

    @Test
    fun tidalArtistsKeptAtTheirOwnVersionAreLookedUpAgainByALaterMatcher() {
        // Kept at TIDAL artists' own version, before a credit was read as one name where a service credits all of it
        // (Issue #1474): a later matcher looks them up again, as it does every other kind.
        val service = MusicService.TIDAL.name
        val artist = entry(1, type = ItemType.ARTIST).copy(destinationLinks = mapOf(service to PreparedLink("https://tidal.com/browse/artist/1", true, true)))
        store.replace(listOf(artist))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        stored.getJSONObject(0).getJSONObject("destinations").getJSONObject(service).put("matcher", FIRST_TIDAL_ARTIST_MATCH_VERSION)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        assertEquals(FIRST_TIDAL_ARTIST_MATCH_VERSION, HistoryStore(preferences).load().single().destinationLinks.getValue(service).olderMatcher)
    }

    @Test
    fun tidalArtistSearchesFromBeforeMusicBrainzCouldFindTheArtistAreLookedUpAgain() {
        // Love, saved when TIDAL's search was all a matcher could open for them (Issue #1369).
        val service = MusicService.TIDAL.name
        val search = PreparedLink("https://listen.tidal.com/search?q=Love", false, true)
        val artist = entry(1, type = ItemType.ARTIST).copy(destinationLinks = mapOf(service to search))
        val song = entry(2).copy(destinationLinks = mapOf(service to PreparedLink("https://listen.tidal.com/search?q=Song", false, true)))
        store.replace(listOf(artist, song))
        assertEquals(listOf(artist, song), HistoryStore(preferences).load())

        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        old.getJSONObject(0).getJSONObject("destinations").getJSONObject(service).put("matcher", 18)
        old.getJSONObject(1).getJSONObject("destinations").getJSONObject(service).put("matcher", 18)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, old.toString()) }
        // Both are looked up again. The Deezer song's old answer predates its recording code.
        assertEquals(listOf(artist.copy(destinationLinks = mapOf(service to search.copy(olderMatcher = 18))), song.copy(destinationLinks = emptyMap())), HistoryStore(preferences).load())
    }

    @Test
    fun albumsKeptBeforeEditionsCountedAreAskedTheirsAndFoundOnTidalAgain() {
        val tidal = MusicService.TIDAL.name
        val album = entry(1, ItemType.ALBUM).copy(destinationLinks = mapOf(tidal to PreparedLink("https://tidal.com/browse/album/1", true, true)))
        val song = entry(2).copy(destinationLinks = mapOf(tidal to PreparedLink("https://tidal.com/browse/track/2", true, true)))
        // An album whose service doesn't say its edition, as YouTube Music's.
        val unsaid = entry(3, ItemType.ALBUM, MusicService.YOUTUBE_MUSIC)
        store.replace(listOf(album, song, unsaid))
        assertEquals(listOf(album, song, unsaid), HistoryStore(preferences).load())
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        fun matcher(index: Int) = stored.getJSONObject(index).getJSONObject("destinations").getJSONObject(tidal).getInt("matcher")
        assertEquals(tidalAlbumsVersion to SONG_MATCH_VERSION, matcher(0) to matcher(1))
        // Past the version albums were first kept at, as one kept there, by its link, didn't count its edition yet.
        assertTrue(HistoryStore.FIRST_TIDAL_EDITION_MATCH_VERSION > HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION)

        // As the version before kept them: no edition, and TIDAL's album found by its older matching.
        stored.getJSONObject(0).apply { remove("explicit") }.getJSONObject("destinations").getJSONObject(tidal).put("matcher", 18)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        // The album is asked its edition and looked for on TIDAL again, its old answer kept as an older matcher's; the song stays.
        val older = album.destinationLinks.mapValues { it.value.copy(olderMatcher = 18) }
        assertEquals(
            listOf(album.copy(metadata = album.metadata.copy(editionUnread = true), destinationLinks = older, albumChecked = false), song, unsaid),
            HistoryStore(preferences).load()
        )
        // Kept again before it was asked, it's still to be asked.
        store.replace(HistoryStore(preferences).load())
        assertEquals(false, HistoryStore(preferences).load().first().albumChecked)
    }

    @Test
    fun tidalAlbumsKeptByTheirLinkBeforeEditionsCountedAreFoundAgain() {
        // Kept by the link, at an album's version, but before TIDAL looked for its edition: looked up again there, and on
        // Deezer too while the matcher's own version is past the albums'.
        val found = PreparedLink("https://example.com/album/1", true, true)
        val album = entry(1, ItemType.ALBUM).copy(destinationLinks = mapOf("TIDAL" to found, "DEEZER" to found))
        store.replace(listOf(album))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val destinations = stored.getJSONObject(0).getJSONObject("destinations")
        destinations.keys().forEach { destinations.getJSONObject(it).put("matcher", HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION) }
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        // Elsewhere it's looked up again only once the matcher itself moved past it.
        val elsewhere = HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION.takeIf { it < albumsVersion }
        assertEquals(
            mapOf("TIDAL" to HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION, "DEEZER" to elsewhere),
            HistoryStore(preferences).load().single().destinationLinks.mapValues { it.value.olderMatcher }
        )
    }

    @Test
    fun aTidalAlbumFoundBeforeBarcodesWereComparedIsCheckedAgainEvenFromDeezer() {
        val wrong = PreparedLink("https://tidal.com/browse/album/1442815", true, true)
        val album = entry(303446, ItemType.ALBUM).copy(destinationLinks = mapOf("TIDAL" to wrong))
        store.replace(listOf(album))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        stored.getJSONObject(0).getJSONObject("destinations").getJSONObject("TIDAL").put("matcher", 32)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        val kept = HistoryStore(preferences).load().single().destinationLinks.getValue("TIDAL")
        assertEquals(32, kept.olderMatcher)
        assertEquals(wrong.url, kept.url)
    }

    @Test
    fun aTidalBuildsAlbumsKeptBeforeEditionsCountedAreFoundAgain() {
        // A TIDAL build found by the links it opens is kept as TIDAL@ its package, and finds an album's edition as TIDAL does.
        val build = "${MusicService.TIDAL.name}${Destination.BUILD_SEPARATOR}com.example.tidal"
        val found = PreparedLink("https://tidal.com/browse/album/1", true, true)
        val album = entry(1, ItemType.ALBUM).copy(destinationLinks = mapOf(build to found))
        store.replace(listOf(album))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        stored.getJSONObject(0).getJSONObject("destinations").getJSONObject(build).put("matcher", HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        // Kept at an album's version, before editions counted: old, so it's looked up again.
        val old = HistoryStore(preferences).load().single().destinationLinks.getValue(build)
        assertEquals(HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION, old.olderMatcher)
        // What that lookup finds is kept at a TIDAL album's version, and is current from then on.
        val again = PreparedLink("https://tidal.com/browse/album/2", true, true)
        HistoryStore(preferences).remember(album.link.url, build, again)
        val kept = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null)).getJSONObject(0).getJSONObject("destinations").getJSONObject(build)
        assertEquals(tidalAlbumsVersion, kept.getInt("matcher"))
        assertEquals(again, HistoryStore(preferences).load().single().destinationLinks.getValue(build))
    }

    @Test
    fun tidalPlaylistsFoundAsAlbumsAreCheckedAgainForTheirBarcode() {
        val found = PreparedLink("https://tidal.com/browse/album/1", true, true)
        val playlist = entry(1, ItemType.PLAYLIST, MusicService.SOUNDCLOUD).copy(destinationLinks = mapOf(MusicService.TIDAL.name to found))
        store.replace(listOf(playlist))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val destination = stored.getJSONObject(0).getJSONObject("destinations").getJSONObject(MusicService.TIDAL.name)
        assertEquals(tidalAlbumsVersion, destination.getInt("matcher"))
        assertEquals(playlist, HistoryStore(preferences).load().single())
        destination.put("matcher", 32)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, stored.toString()) }
        val older = HistoryStore(preferences).load().single().destinationLinks.getValue(MusicService.TIDAL.name)
        assertEquals(32, older.olderMatcher)
        assertEquals(found.url, older.url)
    }

    @Test
    fun whatsReadIsKeptUntilAnotherWritesInstead() {
        store.add(entry(1))
        val first = store.load()
        // Read again unchanged, it's the same list, not read anew.
        assertTrue(first === store.load())
        // Written elsewhere, e.g. undone from another screen, it's read anew.
        HistoryStore(preferences).add(entry(2))
        assertEquals(listOf(entry(2), entry(1)), store.load())
        preferences.edit().clear().commit()
        assertEquals(emptyList<HistoryEntry>(), store.load())
    }

    @Test
    fun theSameSongLinkedAnotherWayIsOneEntry() {
        val fromAlbum = HistoryEntry(
            MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, "1060484510", "https://music.apple.com/us/album/dreams-come-true/1060484503?i=1060484510"),
            MusicMetadata("Dreams Come True", "S.E.S.")
        )
        val onItsOwn = fromAlbum.copy(link = fromAlbum.link.copy(url = "https://music.apple.com/us/song/1060484510"))
        store.add(fromAlbum)
        store.add(entry(1))
        store.add(onItsOwn)
        assertEquals(listOf(onItsOwn, entry(1)), HistoryStore(preferences).load())

        // The same id on another service, or of another kind, is something else.
        store.add(entry(1, service = MusicService.SPOTIFY).let { it.copy(metadata = it.metadata.copy(title = "Another Song")) })
        store.add(entry(1, type = ItemType.ALBUM))
        assertEquals(4, HistoryStore(preferences).load().size)
    }

    @Test
    fun oneSongFromTwoAppsOrSearchedForIsOneEntry() {
        val searched = "https://www.google.com/search?q=Plastic%20Love"
        val deezer = HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "1", "https://www.deezer.com/track/1"), MusicMetadata("Plastic Love", "Mariya Takeuchi"))
        val apple = HistoryEntry(MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, "2", "https://music.apple.com/song/2"), MusicMetadata("Plastic love", "Mariya Takeuchi"))
        val found = HistoryEntry(MusicLink(null, ItemType.TRACK, searched, searched), MusicMetadata("Plastic Love", "Mariya Takeuchi"))
        store.add(deezer)
        store.add(entry(1))
        store.add(apple)
        store.add(found)
        assertEquals(listOf(found, entry(1)), HistoryStore(preferences).load())
        // Another artist's song of that name, an album of it, or a name with no letters to tell, are others.
        val cover = found.copy(link = found.link.copy(url = "$searched%20cover", id = "cover"), metadata = found.metadata.copy(artist = "Someone"))
        val album = HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.ALBUM, "3", "https://www.deezer.com/album/3"), MusicMetadata("Plastic Love", "Mariya Takeuchi", ItemType.ALBUM))
        val noLetters = HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "4", "https://www.deezer.com/track/4"), MusicMetadata("!\u0021!", "Mariya Takeuchi"))
        val noLettersEither = HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "5", "https://www.deezer.com/track/5"), MusicMetadata("???", "Mariya Takeuchi"))
        listOf(cover, album, noLetters, noLettersEither).forEach(store::add)
        assertEquals(6, HistoryStore(preferences).load().size)

        // Kept twice by an older version, it's listed once, the latest.
        val older = org.json.JSONArray(preferences.getString("history", null))
        preferences.edit { putString("history", org.json.JSONArray().put(older.get(0)).put(older.get(0)).put(older.get(4)).toString()) }
        assertEquals(listOf(noLettersEither, found), HistoryStore(preferences).load())
    }

    @Test
    fun twoVersionsOfASongOnOneServiceAreTwoEntries() {
        // Another upload or release of it, timed and sounding its own way, as YouTube Music has.
        val one = HistoryEntry(MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.TRACK, "aaaaaaaaaaa", "https://music.youtube.com/watch?v=aaaaaaaaaaa"), MusicMetadata("Plastic Love", "Mariya Takeuchi"))
        val other = HistoryEntry(MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.TRACK, "bbbbbbbbbbb", "https://music.youtube.com/watch?v=bbbbbbbbbbb"), MusicMetadata("Plastic Love", "Mariya Takeuchi"))
        store.add(one)
        store.add(other)
        assertEquals(listOf(other, one), HistoryStore(preferences).load())
    }

    @Test
    fun similarLengthsDoNotMergeDifferentAlbumReleases() {
        val apple = entry(1, service = MusicService.APPLE_MUSIC).copy(metadata = MusicMetadata("Song", "Band", lengthMs = 114_000))
        val deezer = entry(2).copy(metadata = MusicMetadata("Song", "Band", lengthMs = 116_000))
        for ((a, b) in listOf(
            "Album (Instrumentals)" to null,
            "Album (Instrumentals)" to "Album",
            "Album (Instrumentals)" to "Other Album (Instrumentals)",
            "Album" to "Other Album"
        )) {
            store.clear()
            val first = apple.copy(metadata = apple.metadata.copy(album = a))
            val second = deezer.copy(metadata = deezer.metadata.copy(album = b))
            store.add(first)
            assertEquals(listOf(second, first), store.add(second))
            assertEquals(listOf(second, first), HistoryStore(preferences).load())
        }
        store.clear()
        store.add(apple.copy(metadata = apple.metadata.copy(album = "Album (Instrumentals)")))
        val same = deezer.copy(metadata = deezer.metadata.copy(album = "Album (Instrumental)"))
        assertEquals(listOf(same), store.add(same))
    }

    @Test
    fun readsInstrumentalAlbumNamesKeptByAnOlderApp() {
        preferences.edit {
            putString(HistoryStore.KEY_HISTORY, """[{"service":"APPLE_MUSIC","type":"TRACK","id":"1","title":"Song","instrumentalAlbum":"Album (Instrumentals)"}]""")
        }
        val old = store.load().single()
        assertEquals("Album (Instrumentals)", old.metadata.instrumentalAlbum)
        assertTrue(old.albumChecked)
    }

    @Test
    fun twoVersionsOfASongKnownByNameAreTwoEntries() {
        // A 2:54 single and a 4:22 album take of one name, each heard as an app played it.
        fun named(lengthMs: Long?) = MusicMetadata("Plastic Love", "Mariya Takeuchi", lengthMs = lengthMs).let { song ->
            MusicLinks.recognizedSong(song).let { HistoryEntry(MusicLink(null, ItemType.TRACK, it.url, it.url), song) }
        }
        val single = named(174_000)
        val album = named(262_000)
        store.add(named(null))
        store.add(single)
        store.add(album)
        assertEquals(listOf(album, single), HistoryStore(preferences).load())
        // Each keeps the link it opened in, as each is another recording there.
        val opened = PreparedLink("https://music.youtube.com/watch?v=aaaaaaaaaaa", true, true)
        store.remember(single.link.url, "YOUTUBE_MUSIC", opened)
        assertEquals(listOf(album, single.copy(destinationLinks = mapOf("YOUTUBE_MUSIC" to opened))), HistoryStore(preferences).load())
        // Said a second longer by another app, it's still the single.
        val again = named(175_000)
        store.add(again)
        assertEquals(listOf(again, album), HistoryStore(preferences).load())
    }

    @Test
    fun punctuationAloneDoesNotNameARecording() {
        val first = entry(1).let { it.copy(metadata = MusicMetadata("...", "Band")) }
        val second = entry(2, service = MusicService.SPOTIFY).let { it.copy(metadata = MusicMetadata("!!!", "Band")) }
        store.add(first)
        store.add(second)
        assertEquals(listOf(second, first), HistoryStore(preferences).load())
    }

    @Test
    fun aRecordingStillMatchesWhenOnlyOneLinkSaysItsLength() {
        val first = entry(1).let { it.copy(metadata = MusicMetadata("Night Sky", "Band")) }
        val second = entry(2, service = MusicService.SPOTIFY).let { it.copy(metadata = first.metadata.copy(lengthMs = 180_000)) }
        for ((older, newer) in listOf(first to second, second to first)) {
            store.clear()
            store.add(older)
            // The in-memory list reaches the screen before a reload can remove a duplicate.
            assertEquals(listOf(newer), store.add(newer))
            assertEquals(listOf(newer), HistoryStore(preferences).load())
        }
    }

    @Test
    fun keepsNewestFirstWithoutDuplicatesAndCapsAtTwenty() {
        (1..25).forEach { store.add(entry(it)) }
        store.add(entry(10))

        val loaded = HistoryStore(preferences).load()
        assertEquals(20, loaded.size)
        assertEquals(entry(10), loaded.first())
        assertEquals(entry(25), loaded[1])
        assertEquals(1, loaded.count { it == entry(10) })
    }

    @Test
    fun roundTripsEveryItemTypeServiceAndRegion() {
        ItemType.entries.forEachIndexed { index, type -> store.add(entry(index, type)) }
        val apple = HistoryEntry(
            MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, "1", "https://music.apple.com/ar/song/x/1", "ar"),
            MusicMetadata("Song", "Artist", artworkUrl = "https://is1-ssl.mzstatic.com/image/thumb/a/600x600bb.jpg")
        )
        store.add(apple)

        val loaded = store.load()
        assertEquals(apple, loaded.first())
        assertEquals(ItemType.entries.reversed(), loaded.drop(1).map { it.link.type })
    }

    @Test
    fun cachedDestinationsRoundTripWithoutReorderingOrRestoringClearedHistory() {
        preferences.edit { remove("history") }
        val first = entry(1)
        val second = entry(2)
        store.add(first)
        store.add(second)
        val exact = PreparedLink("https://music.youtube.com/watch?v=remembered", exact = true, matchingEnabled = true)
        val search = PreparedLink("player://search/Title%201", exact = false, matchingEnabled = false)
        store.remember(first.link.url, "YOUTUBE_MUSIC", exact)
        store.remember(first.link.url, "custom:player", search)
        assertEquals(listOf(second, first.copy(destinationLinks = mapOf("YOUTUBE_MUSIC" to exact, "custom:player" to search))), HistoryStore(preferences).load())
        store.clear()
        assertTrue(store.remember(first.link.url, "YOUTUBE_MUSIC", exact).isEmpty())
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun forgettingADestinationDropsOnlyItsLinksFromEveryEntry() {
        preferences.edit { remove("history") }
        val site = PreparedLink("https://yewtu.be/search?q=Title", exact = false, matchingEnabled = false)
        val app = PreparedLink("https://music.youtube.com/watch?v=kept", exact = true, matchingEnabled = true)
        store.add(entry(1))
        store.add(entry(2))
        listOf(entry(1), entry(2)).forEach { store.remember(it.link.url, "frontend:INVIDIOUS", site) }
        store.remember(entry(1).link.url, "YOUTUBE_MUSIC", app)

        val forgotten = store.forget("frontend:INVIDIOUS")
        assertEquals(listOf(entry(2), entry(1).copy(destinationLinks = mapOf("YOUTUBE_MUSIC" to app))), forgotten)
        assertEquals(forgotten, HistoryStore(preferences).load())
    }

    @Test
    fun recentKeepsTheHoldTimestampWithTheProvisionalLink() {
        val song = entry(1)
        val key = "YOUTUBE_MUSIC"
        val heldAt = 4_000L
        val waiting = PreparedLink("https://music.youtube.com/search?q=Title", false, false, ExactMatcher.Retry(heldAt))
        val fan = PreparedLink("https://music.youtube.com/watch?v=fan00000000", true, true, ExactMatcher.Retry(heldAt))
        store.add(song.copy(destinationLinks = mapOf(key to waiting)))
        assertEquals(waiting, HistoryStore(preferences).load().single().destinationLinks[key])
        store.remember(song.link.url, key, fan)
        assertEquals(fan, HistoryStore(preferences).load().single().destinationLinks[key])
        val own = fan.copy(url = "https://music.youtube.com/watch?v=own00000000", retry = null)
        store.remember(song.link.url, key, own)
        assertEquals(own, HistoryStore(preferences).load().single().destinationLinks[key])
    }

    @Test
    fun corruptCachedDestinationsDoNotLoseTheHistoryEntry() {
        preferences.edit {
            putString("history", """[{"type":"TRACK","id":"1","title":"Kept","destinations":{"bad":"text","blank":{"url":""},"good":{"url":"https://example.com/search","exact":false,"matchingEnabled":true}}}]""")
        }
        assertEquals(mapOf("good" to PreparedLink("https://example.com/search", false, true)), store.load().single().destinationLinks)
    }

    @Test
    fun clearRemovesEverything() {
        store.add(entry(1))
        store.clear()
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun readsEntriesSavedBeforeMultiServiceSupportAsSpotify() {
        preferences.edit {
            putString("history", """[{"type":"ALBUM","id":"4yP0hdKOZPNshxUOjY0cZj","title":"After Hours","artist":"The Weeknd"}]""")
        }
        val link = MusicLink(
            MusicService.SPOTIFY, ItemType.ALBUM, "4yP0hdKOZPNshxUOjY0cZj",
            "https://open.spotify.com/album/4yP0hdKOZPNshxUOjY0cZj"
        )
        // Kept before editions counted, it's asked its edition once.
        assertEquals(listOf(HistoryEntry(link, MusicMetadata("After Hours", "The Weeknd", ItemType.ALBUM, editionUnread = true), albumChecked = false)), store.load())
    }

    @Test
    fun corruptOrPartialDataIsIgnored() {
        preferences.edit { putString("history", "{not an array") }
        assertTrue(store.load().isEmpty())

        preferences.edit {
            putString(
                "history",
                """[{"type":"PODCAST","id":"x","title":"t"},{"type":"TRACK","id":"","title":"t"},
                   {"type":"TRACK","id":"x","title":""},{"service":"NAPSTER","type":"TRACK","id":"x","title":"t"},"text",
                   {"service":"TIDAL","type":"TRACK","id":"x","url":"https://tidal.com/track/x","title":"Kept","artist":"A"}]"""
            )
        }
        assertEquals(
            listOf(HistoryEntry(MusicLink(MusicService.TIDAL, ItemType.TRACK, "x", "https://tidal.com/track/x"), MusicMetadata("Kept", "A"))),
            store.load()
        )
    }

    @Test
    fun keepsAPlaylistsSongs() {
        val song = MusicMetadata("One", "Band", album = "An Album (Instrumentals)")
        val playlist = HistoryEntry(
            MusicLink(MusicService.DEEZER, ItemType.PLAYLIST, "1", "https://www.deezer.com/playlist/1"),
            MusicMetadata("Top", "", ItemType.PLAYLIST, tracks = listOf(song, MusicMetadata("Two", "")))
        )
        store.add(playlist)
        assertEquals(playlist, HistoryStore(preferences).load().single())

        // Songs saved without a title, or not as a pair, are skipped.
        preferences.edit().putString(
            "history",
            """[{"type":"PLAYLIST","id":"1","title":"Top","service":"DEEZER","url":"https://www.deezer.com/playlist/1","tracks":[["One","Band"],["",""],"x"]}]"""
        ).commit()
        assertEquals(listOf(MusicMetadata("One", "Band")), HistoryStore(preferences).load().single().metadata.tracks)
    }

    @Test
    fun anOldSpotifyTrackIsCheckedOnceEvenWhenItHasNoAlbum() {
        val id = "05CjWFAcAlY6O9po6Qwakk"
        val url = "https://open.spotify.com/track/$id"
        // The first versions of Recent saved Spotify alone, without the service or URL.
        for (source in listOf("", """"service":"SPOTIFY","url":"$url",""")) {
            preferences.edit {
                putString(HistoryStore.KEY_HISTORY, """[{${source}"type":"TRACK","id":"$id","title":"Be Her","artist":"Ella Langley"}]""")
            }
            val old = store.load().single()
            assertEquals(MusicLinks.linkFor(url), old.link)
            assertFalse(old.albumChecked)
            store.update(url, old.metadata)
            assertFalse(HistoryStore(preferences).load().single().albumChecked)
            store.update(url, old.metadata, albumChecked = true)
            assertEquals(old.copy(albumChecked = true), HistoryStore(preferences).load().single())
        }
    }

    @Test
    fun aSpotifyCollectionDoesNotNeedAnAlbumLookupForItsSongs() {
        for (type in listOf("ALBUM", "PLAYLIST")) {
            preferences.edit {
                putString(HistoryStore.KEY_HISTORY, """[{"service":"SPOTIFY","type":"$type","id":"1","title":"List","explicit":null,"tracks":[["One","Band"]]}]""")
            }
            assertTrue(store.load().single().albumChecked)
        }
    }

    @Test
    fun oldCollectionsAreCheckedOnceWhenAnyTrackLacksAnAlbum() {
        for ((service, type) in listOf("DEEZER" to "PLAYLIST", "DEEZER" to "ALBUM", "APPLE_MUSIC" to "ALBUM", "APPLE_MUSIC" to "PLAYLIST")) {
            preferences.edit {
                putString(HistoryStore.KEY_HISTORY, """[{"service":"$service","type":"$type","id":"1","title":"List","tracks":[["One","Band"],["Two","Band","","","Album"]]}]""")
            }
            val old = store.load().single()
            assertEquals(false, old.albumChecked)
            val refreshed = old.afterAlbumLookup(old.metadata.copy(tracks = listOf(MusicMetadata("One", "Band", lengthMs = 100_000))))
            store.add(refreshed)
            assertEquals(refreshed, HistoryStore(preferences).load().single())
        }
    }

    @Test
    fun learningTheAlbumKeepsANameHoldButDropsMatchesForAnUnknownAlbum() {
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/123"))
        val song = MusicMetadata("Remember", "Band")
        val hold = PreparedLink("https://music.youtube.com/search?q=Remember%20Band", false, false, ExactMatcher.Retry(1_000L))
        val provisional = PreparedLink("https://www.youtube.com/watch?v=old00000000", true, true, hold.retry)
        val lasting = PreparedLink("https://music.apple.com/us/song/321", true, true)
        val retry = PreparedLink("https://open.spotify.com/search/Remember%20Band", false, false, ExactMatcher.Retry())
        val entry = HistoryEntry(link, song, mapOf(
            "YOUTUBE_MUSIC" to hold, "YOUTUBE" to provisional, "APPLE_MUSIC" to lasting, "SPOTIFY" to retry
        ), albumChecked = false)

        val updated = entry.afterAlbumLookup(song.copy(album = "The Album"))

        assertEquals(mapOf("YOUTUBE_MUSIC" to hold), updated.destinationLinks)
    }

    @Test
    fun aCatalogueRefreshMatchesIdsAndSkipsAmbiguousOrDifferentTracks() {
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/playlist/123"))
        val track = MusicMetadata("Saved title", "Band", url = "https://www.deezer.com/track/1")
        val differentTrack = MusicMetadata("Same name", "Band", url = "https://www.deezer.com/track/2")
        val unnamedRelease = MusicMetadata("Duplicate", "Band")
        val saved = MusicMetadata("List", "", ItemType.PLAYLIST, tracks = listOf(track, differentTrack, unnamedRelease, unnamedRelease))
        val fresh = saved.copy(tracks = listOf(
            track.copy(title = "Catalogue title", lengthMs = 114_000, album = "Album (Instrumentals)"),
            differentTrack.copy(url = "https://www.deezer.com/track/3", album = "Unrelated Album"),
            unnamedRelease.copy(album = "Another Album")
        ))
        val entry = HistoryEntry(link, saved, albumChecked = false)
        val checked = entry.afterAlbumLookup(fresh)
        val recovered = track.copy(lengthMs = 114_000, album = "Album (Instrumentals)")
        assertEquals(listOf(recovered, differentTrack, unnamedRelease, unnamedRelease), checked.metadata.tracks)
        assertEquals(saved.tracks, entry.afterAlbumLookup(fresh.copy(tracks = emptyList())).metadata.tracks)

        // A cover fetch started before the catalogue answered must keep the recovered details.
        store.add(checked)
        val cover = "https://example.com/track.jpg"
        store.update(link.url, saved.copy(tracks = listOf(track.copy(artworkUrl = cover), differentTrack, unnamedRelease, unnamedRelease)))
        val reopened = HistoryStore(preferences).load().single()
        assertTrue(reopened.albumChecked)
        assertEquals(recovered.copy(artworkUrl = cover), reopened.metadata.tracks.first())
    }

    /** Picked from it, a song of a live album isn't the studio's, also when it was kept before its songs said so. */
    @Test
    fun theSongsOfAnAlbumKeptBeforeTheySaidTheirsAreOnIt() {
        val songs = listOf(MusicMetadata("Song", "Band"), MusicMetadata("Guest song", "Guest", album = "Their Own"))
        fun albums(link: String, type: ItemType, checked: Boolean = true): List<String?> {
            store.replace(listOf(HistoryEntry(checkNotNull(MusicLinks.linkFor(link)), MusicMetadata("Hits (Live)", "Band", type, tracks = songs), albumChecked = checked)))
            return HistoryStore(preferences).load().single().metadata.tracks.map { it.album }
        }
        assertEquals(listOf("Hits (Live)", "Their Own"), albums("https://band.bandcamp.com/album/hits-live", ItemType.ALBUM))
        assertEquals(listOf(null, "Their Own"), albums("https://soundcloud.com/band/sets/hits-live", ItemType.PLAYLIST))
        // This one's songs are still asked for, each with its own.
        assertEquals(listOf(null, "Their Own"), albums("https://music.apple.com/us/album/hits-live/1440806041", ItemType.ALBUM, checked = false))
    }

    @Test
    fun anOldEntrysAlbumIsCheckedOnlyOnceTheCatalogueAnswers() {
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/track/2"))
        val saved = MusicMetadata("Song", "Band", url = link.url)
        store.add(HistoryEntry(link, saved, albumChecked = false))
        // A cover found meanwhile doesn't say the album was asked for.
        assertFalse(store.update(link.url, saved.copy(artworkUrl = "https://example.com/song.jpg")).single().albumChecked)
        assertTrue(store.update(link.url, saved.copy(album = "Album"), albumChecked = true).single().albumChecked)
        assertTrue(HistoryStore(preferences).load().single().albumChecked)
    }

    @Test
    fun anAlbumKeepsItsEditionSoRecentOpensTheSameOne() {
        val damn = MusicMetadata("DAMN.", "Kendrick Lamar", ItemType.ALBUM)
        val clean = HistoryEntry(checkNotNull(MusicLinks.linkFor("https://www.deezer.com/album/39941941")), damn.copy(explicit = false, upc = "602557608724", releaseType = "album"))
        val explicit = HistoryEntry(checkNotNull(MusicLinks.linkFor("https://music.apple.com/us/album/damn/1440881047")), damn.copy(explicit = true))
        val unsaid = entry(3, ItemType.ALBUM)
        listOf(clean, explicit, unsaid).forEach(store::add)
        assertEquals(listOf(unsaid, explicit, clean).map { it.metadata }, HistoryStore(preferences).load().map { it.metadata })
        // One kept while an album's stated song count was saved too still reads as it was.
        val saved = checkNotNull(preferences.getString("history", null))
        assertTrue("\"releaseType\":\"album\"" in saved)
        preferences.edit { putString("history", saved.replace("\"releaseType\":\"album\"", "\"releaseType\":\"album\",\"statedSongs\":14")) }
        assertEquals(listOf(unsaid, explicit, clean).map { it.metadata }, HistoryStore(preferences).load().map { it.metadata })

        // A cover found with what was read before the edition was known keeps the edition.
        val cover = "https://example.com/damn.jpg"
        store.update(clean.link.url, damn.copy(artworkUrl = cover))
        assertEquals(clean.metadata.copy(artworkUrl = cover), HistoryStore(preferences).load().last().metadata)
        // And one read before the edition was saved takes it from the catalogue.
        assertEquals(explicit.metadata, HistoryEntry(explicit.link, damn, albumChecked = false).afterAlbumLookup(explicit.metadata).metadata)

        // An edition its service failed to give, as Spotify's embed page failing, is asked again, here and once kept.
        val spotify = checkNotNull(MusicLinks.linkFor("https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY"))
        val failed = HistoryEntry(spotify, damn.copy(editionUnread = true), albumChecked = false).afterAlbumLookup(damn.copy(editionUnread = true))
        assertEquals(false, failed.albumChecked)
        store.add(failed.copy(albumChecked = true))
        assertEquals(false, HistoryStore(preferences).load().first().albumChecked)
        // Read at last, it's read, here and once kept, though it says no edition.
        val read = failed.afterAlbumLookup(damn)
        assertEquals(true to false, read.albumChecked to read.metadata.editionUnread)
        store.add(read)
        assertEquals(true, HistoryStore(preferences).load().first().albumChecked)
    }

    @Test
    fun aCatalogueRefreshKeepsAnIdentifiedTrackWhenItsIdIsMissing() {
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/playlist/123"))
        val track = MusicMetadata("Same name", "Band", url = "https://www.deezer.com/track/2", lengthMs = 100_000)
        val saved = MusicMetadata("Mix", "", ItemType.PLAYLIST, tracks = listOf(track))
        val entry = HistoryEntry(link, saved, albumChecked = false)
        val latest = saved.copy(tracks = listOf(track.copy(url = null, album = "Unrelated Album")))

        assertEquals(track, entry.afterAlbumLookup(latest).metadata.tracks.single())
    }

    @Test
    fun aCatalogueRefreshFillsAnEmptyListAndKeepsTheKnownTotal() {
        val entry = entry(1, type = ItemType.PLAYLIST).let { it.copy(metadata = it.metadata.copy(trackCount = 150)) }
        val shownTracks = listOf(MusicMetadata("Night Sky", "Band"))
        val refreshed = entry.afterAlbumLookup(entry.metadata.copy(tracks = shownTracks, trackCount = null))
        assertEquals(shownTracks, refreshed.metadata.tracks)
        assertEquals(150, refreshed.metadata.trackCount)
        val unknownTotal = entry.copy(metadata = entry.metadata.copy(trackCount = null))
        assertEquals(150, unknownTotal.afterAlbumLookup(entry.metadata).metadata.trackCount)
    }

    @Test
    fun aCatalogueRefreshKeepsUnlinkedTracksWithDifferentVersionsOrLengths() {
        val version = MusicMetadata("Song (Take 1-2)", "Band", lengthMs = 100_000)
        val longer = MusicMetadata("Another Song", "Band", lengthMs = 100_000)
        val same = MusicMetadata("  Third Song ", " BAND ", lengthMs = 100_000)
        val close = MusicMetadata("Fourth Song", "Band", lengthMs = 100_000)
        val unmeasured = MusicMetadata("Fifth Song", "Band", lengthMs = 100_000)
        val metadata = MusicMetadata("Mix", "", ItemType.PLAYLIST, tracks = listOf(version, longer, same, close, unmeasured))
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/playlist/123"))
        val entry = HistoryEntry(link, metadata, albumChecked = false)
        val album = "Album (Instrumentals)"
        val sameUrl = "https://www.deezer.com/track/3"
        val closeUrl = "https://www.deezer.com/track/4"
        val unmeasuredUrl = "https://www.deezer.com/track/5"
        val latest = metadata.copy(tracks = listOf(
            version.copy(title = "Song (Take 12)", url = "https://www.deezer.com/track/1", album = album),
            longer.copy(lengthMs = 102_001, url = "https://www.deezer.com/track/2", album = album),
            same.copy(title = "Third Song", artist = "Band", url = sameUrl, album = album),
            close.copy(lengthMs = 102_000, url = closeUrl, album = album),
            unmeasured.copy(lengthMs = null, url = unmeasuredUrl, album = album)
        ))

        assertEquals(
            listOf(
                version, longer, same.copy(url = sameUrl, album = album),
                close.copy(url = closeUrl, album = album), unmeasured.copy(url = unmeasuredUrl, album = album)
            ),
            entry.afterAlbumLookup(latest).metadata.tracks
        )
    }

    @Test
    fun aPlaylistKeepsItsSongsCoversAndLinksAndCanBeUpdatedInPlace() {
        val store = HistoryStore(preferences)
        val link = MusicLink(MusicService.SPOTIFY, ItemType.PLAYLIST, "1", "https://open.spotify.com/playlist/1")
        val song = MusicMetadata("One", "Band", url = "https://open.spotify.com/track/1")
        store.add(HistoryEntry(link, MusicMetadata("Top", "", ItemType.PLAYLIST, tracks = listOf(song), trackCount = 150)))
        store.add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "2", "https://www.deezer.com/track/2"), MusicMetadata("Newer", "Band")))
        val covered = MusicMetadata("Top", "", ItemType.PLAYLIST, tracks = listOf(song.copy(artworkUrl = "https://i.scdn.co/image/1")), trackCount = 150)

        // Found covers don't move it up.
        val updated = store.update(link.url, covered)
        assertEquals(listOf("Newer", "Top"), updated.map { it.metadata.title })
        assertEquals(covered, HistoryStore(preferences).load()[1].metadata)
    }

    /**
     * What a build before PR #1406 saved of a song Spotify picked by itself, as Spotify 9.2.4 named it on the Samsung
     * (Issue #1415): the words after the artist, a link to the song by that name, and a link found with them.
     */
    private fun savedWithSpotifysWords(artist: String = "Daft Punk • Recommended for you", title: String = "Technologic") =
        """{"service":"RECOGNIZED_SONG","type":"TRACK","id":"${searchFor(title, artist)}","url":"${searchFor(title, artist)}",
          "title":"$title","artist":"$artist","tracks":[],"length":284000,"destinations":{"YOUTUBE_MUSIC":
          {"url":"https://music.youtube.com/watch?v=wrongsong00","exact":true,"matchingEnabled":true,"matcher":$SONG_MATCH_VERSION}}}"""

    private fun searchFor(title: String, artist: String) =
        "https://www.google.com/search?q=$title%20by%20${artist.replace(" ", "%20").replace("•", "%E2%80%A2")}#length=284000"

    private fun stored(vararg entries: String) = preferences.edit { putString(HistoryStore.KEY_HISTORY, entries.joinToString(",", "[", "]")) }

    private fun storedArtists() = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null)).objects().map { it.getString("artist") }

    private val words = RecommendedWords(preferences)

    /** Spotify said [said] after two artists' songs it picked, so they're believed to be its words. */
    private fun believe(said: String) {
        words.seen(said, "Daft Punk")
        words.seen(said, "Justice")
    }

    @Test
    fun aRecommendationMustHaveACreditAndTheAlbumMustNameTheWholeLeadToTeachRecent() {
        val label = "Recommended for you"
        for ((artist, album) in listOf(" • $label" to " ", "Daft Punk • $label" to "Daft", "Solo • $label" to " ")) {
            assertEquals(artist, words.credit(artist, album, label))
        }
        assertEquals(emptySet<String>(), words.known())
        assertEquals("Justice", words.credit("Justice • $label", "Justice", label))
        assertEquals(emptySet<String>(), words.known())
        assertEquals("Daft Punk", words.credit("Daft Punk • $label", "Daft Punk", label))
        assertEquals(setOf(label), words.known())
        stored(savedWithSpotifysWords("Kira • Lumen"), savedWithSpotifysWords("Nova • Lumen", "Another Song"))
        assertEquals(listOf("Kira • Lumen", "Nova • Lumen"), store.load().map { it.metadata.artist })
    }

    @Test
    fun aSongSpotifyPickedSavedWithItsWordsReadsAsItsArtistAloneOnceTheWordsAreBelieved() {
        stored(savedWithSpotifysWords())
        // Nothing saved tells the words from the artist until Spotify says them again on songs it marks.
        assertEquals("Daft Punk • Recommended for you", store.load().single().metadata.artist)
        // After one artist, they could be a name's second half.
        words.seen("Recommended for you", "Daft Punk")
        words.seen("Recommended for you", "daft punk")
        assertEquals("Daft Punk • Recommended for you", store.load().single().metadata.artist)
        words.seen("Recommended for you", "Justice")
        val song = store.load().single()
        assertEquals(MusicMetadata("Technologic", "Daft Punk", lengthMs = 284_000), song.metadata)
        assertEquals(PLAYED_BY_UNKNOWN, song.playedBy)
        // The link found by the name with the words is found again; the song's own link stays, as Recent knows it by it.
        assertEquals(emptyMap<String, PreparedLink>(), song.destinationLinks)
        assertEquals(searchFor("Technologic", "Daft Punk • Recommended for you"), song.link.url)
        // Saved again as it reads now, the next song added keeps it so.
        store.add(entry(1))
        assertEquals(listOf("Artist 1", "Daft Punk"), storedArtists())
    }

    @Test
    fun recentIsSavedAsItReadsOnceTheWordsAreKnown() {
        // Cleared, Recent stays so.
        believe("Recommended for you")
        assertEquals(emptyList<HistoryEntry>(), store.tidied())
        assertFalse(preferences.contains(HistoryStore.KEY_HISTORY))
        stored(savedWithSpotifysWords(), savedWithSpotifysWords("Daft Punk • Te recomendamos esto", "Robot Rock"))
        assertEquals(listOf("Daft Punk", "Daft Punk • Te recomendamos esto"), store.tidied().map { it.metadata.artist })
        assertEquals(listOf("Daft Punk", "Daft Punk • Te recomendamos esto"), storedArtists())
        // The phone's language changed: the words before it are still known, and those saved are still saved so.
        believe("Te recomendamos esto")
        assertEquals(listOf("Daft Punk", "Daft Punk"), store.tidied().map { it.metadata.artist })
        // Nothing more to take off, nothing is written.
        val writes = mutableListOf<String?>()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key -> writes += key }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        assertEquals(listOf("Daft Punk", "Daft Punk"), HistoryStore(preferences).tidied().map { it.metadata.artist })
        assertEquals(emptyList<String?>(), writes)
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    @Test
    fun recentSavedFromAListReadBeforeTheWordsWereKnownIsSavedWithoutThem() {
        // Read before the words were believed, a list swiped down to one song and saved again.
        stored(savedWithSpotifysWords(), savedWithSpotifysWords("Daft Punk", "Robot Rock"))
        val before = store.load()
        believe("Recommended for you")
        assertEquals("Daft Punk", store.replace(before.take(1)).single().metadata.artist)
        assertEquals(listOf("Daft Punk"), storedArtists())
        assertEquals("Daft Punk", store.load().single().metadata.artist)
        assertEquals(listOf("Artist 2", "Daft Punk"), store.add(entry(2)).map { it.metadata.artist })
    }

    @Test
    fun onlyTheWordsSpotifySaidAreTakenOff() {
        // Spotify says them in the phone's language: other words after a "•" are part of the name.
        stored(savedWithSpotifysWords())
        believe("Te recomendamos esto")
        assertEquals("Daft Punk • Recommended for you", store.load().single().metadata.artist)
    }

    @Test
    fun anArtistWithADotInTheNameStaysWhole() {
        believe("Recommended for you")
        stored(savedWithSpotifysWords("Kira • Lumen"))
        assertEquals("Kira • Lumen", store.load().single().metadata.artist)
        assertEquals(setOf("YOUTUBE_MUSIC"), store.load().single().destinationLinks.keys)
        // Words with no artist before them are all there is to name it by.
        stored(savedWithSpotifysWords(" • Recommended for you"))
        assertEquals(" • Recommended for you", store.load().single().metadata.artist)
    }

    @Test
    fun aMarkLeftOnFromTheSongBeforeTeachesNoName() {
        // Spotify's mark left on from the song before cut a name's second half once (Issue #1410).
        believe("Recommended for you")
        words.seen("Lumen", "Kira")
        stored(savedWithSpotifysWords("Kira • Lumen"), savedWithSpotifysWords(title = "Robot Rock"))
        assertEquals(listOf("Kira • Lumen", "Daft Punk"), store.load().map { it.metadata.artist })
        assertEquals(setOf("Recommended for you"), words.known())
    }

    @Test
    fun onlySongsSavedFromWhatAnAppPlayedLoseTheWords() {
        believe("Recommended for you")
        val artist = "Daft Punk • Recommended for you"
        val spotify = HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Technologic", artist))
        val search = "https://www.google.com/search?q=Human%20After%20All"
        val album = HistoryEntry(MusicLink(null, ItemType.ALBUM, search, search), MusicMetadata("Human After All", artist, ItemType.ALBUM))
        assertEquals(listOf(artist, artist), store.replace(listOf(spotify, album)).map { it.metadata.artist })
        assertEquals(listOf(artist, artist), store.load().map { it.metadata.artist })
    }

    @Test
    fun aCatalogueLinkToASongSpotifyPlayedKeepsItsArtistAsTheCatalogueNamesIt() {
        // Its link names it, so the app that played it says nothing of its artist.
        believe("Recommended for you")
        val artist = "Daft Punk • Recommended for you"
        val link = MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1")
        val added = store.add(HistoryEntry(link, MusicMetadata("Technologic", artist, playedBy = MusicService.SPOTIFY.packageName))).single()
        assertEquals(artist to null, added.metadata.artist to added.playedBy)
    }

    @Test
    fun aCatalogueAnswerForASongSpotifyPlayedKeepsWhoPlayedIt() {
        val song = played("Technologic", "Daft Punk • Recommended for you", MusicService.SPOTIFY.packageName)
        store.add(song)
        // The album's found later; the catalogue doesn't say who played the song.
        store.update(song.link.url, MusicMetadata("Technologic", "Daft Punk • Recommended for you", album = "Human After All"), albumChecked = true)
        assertEquals(MusicService.SPOTIFY.packageName, HistoryStore(preferences).load().single().playedBy)
        believe("Recommended for you")
        assertEquals("Daft Punk", HistoryStore(preferences).tidied().single().metadata.artist)
    }

    @Test
    fun notKnowingWhoPlayedASongStaysWithItsEntry() {
        // Saved before Crosstune kept which app played it, then saved again, so kept with the mark for that.
        stored(savedWithSpotifysWords())
        store.add(played("Genesis", "Justice • Recommended for you", null))
        assertEquals(listOf("", PLAYED_BY_UNKNOWN), org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null)).objects().map { it.getString("playedBy") })
        // Read back, the mark is the entry's: the song itself names no app.
        val old = HistoryStore(preferences).load().last()
        assertEquals(PLAYED_BY_UNKNOWN to null, old.playedBy to old.metadata.playedBy)
        // Played again by an app, it's that app's.
        store.add(played("Technologic", "Daft Punk • Recommended for you", MusicService.YOUTUBE_MUSIC.packageName))
        believe("Recommended for you")
        assertEquals(listOf("Daft Punk • Recommended for you", "Justice • Recommended for you"), HistoryStore(preferences).load().map { it.metadata.artist })
        // A link to a song in a catalogue is no song an app played, whatever it was kept with.
        stored(org.json.JSONObject(savedWithSpotifysWords()).put("service", "SPOTIFY").put("playedBy", MusicService.SPOTIFY.packageName).toString())
        assertEquals(null to null, HistoryStore(preferences).load().single().let { it.playedBy to it.metadata.playedBy })
    }

    @Test
    fun aGuestTwoSavedSongsShareStaysTheirs() {
        // Saved by name with no service, as a song an app played is, and as Shazam's and typed ones are too: the same
        // words after two artists there are no proof of Spotify's.
        stored(savedWithSpotifysWords("Artist A • Guest"), savedWithSpotifysWords("Artist B • Guest", "Genesis"))
        val text = preferences.getString(HistoryStore.KEY_HISTORY, null)
        assertEquals(listOf("Artist A • Guest", "Artist B • Guest"), store.load().map { it.metadata.artist })
        assertEquals(setOf("YOUTUBE_MUSIC"), store.load().first().destinationLinks.keys)
        believe("Recommended for you")
        assertEquals(listOf("Artist A • Guest", "Artist B • Guest"), store.tidied().map { it.metadata.artist })
        assertEquals(text, preferences.getString(HistoryStore.KEY_HISTORY, null))
    }

    @Test
    fun spotifysWordsComeOffOnceWhateverIsBelievedLater() {
        believe("Recommended for you")
        believe("Guest")
        stored(
            savedWithSpotifysWords("A • Guest • Recommended for you"),
            savedWithSpotifysWords("B • Guest • Recommended for you", "Genesis")
        )
        assertEquals(listOf("A • Guest", "B • Guest"), store.load().map { it.metadata.artist })
        assertEquals(listOf("A • Guest", "B • Guest"), store.tidied().map { it.metadata.artist })
        assertEquals(listOf("A • Guest", "B • Guest"), storedArtists())
        assertEquals(listOf("Artist 1", "A • Guest", "B • Guest"), store.add(entry(1)).map { it.metadata.artist })
        assertEquals(listOf("Artist 1", "A • Guest", "B • Guest"), HistoryStore(preferences).load().map { it.metadata.artist })
        assertEquals(listOf("Artist 1", "A • Guest", "B • Guest"), storedArtists())
    }

    /** A song saved by its name, as Crosstune saves one [app] played, or one Shazam heard or one typed when null. */
    private fun played(title: String, artist: String, app: String?): HistoryEntry {
        val url = searchFor(title.replace(" ", "%20"), artist)
        return HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), MusicMetadata(title, artist, playedBy = app))
    }

    @Test
    fun onlySongsSpotifyPlayedLoseItsWords() {
        // Two marks Spotify left on from the song before taught a name's second half (Issue #1449).
        words.seen("Guest", "Artist A")
        words.seen("Guest", "Artist B")
        store.add(played("Heard", "Artist C • Guest", null))
        store.add(played("Played", "Artist D • Guest", MusicService.YOUTUBE_MUSIC.packageName))
        store.add(played("Picked", "Artist E • Guest", MusicService.SPOTIFY.packageName))
        val expected = listOf("Artist E", "Artist D • Guest", "Artist C • Guest")
        assertEquals(expected, store.load().map { it.metadata.artist })
        assertEquals(expected, HistoryStore(preferences).tidied().map { it.metadata.artist })
        assertEquals(expected, storedArtists())
        assertEquals(listOf(MusicService.SPOTIFY.packageName, MusicService.YOUTUBE_MUSIC.packageName, null), store.load().map { it.playedBy })
    }

    /** Saved as Spotify played it, with its words, still looking for its cover when they're believed and come off. */
    private fun cutBeforeItsCover(): HistoryEntry {
        val song = played("Technologic", "Daft Punk • Recommended for you", MusicService.SPOTIFY.packageName)
        store.add(song)
        believe("Recommended for you")
        assertEquals("Daft Punk", store.tidied().single().metadata.artist)
        return song
    }

    @Test
    fun aCoverFoundLateKeepsTheArtistAloneAndTheLinksFoundByIt() {
        val song = cutBeforeItsCover()
        // A link found by the artist alone meanwhile, then the cover, with the artist as it was before.
        val found = PreparedLink("https://music.youtube.com/watch?v=technologic", exact = true, matchingEnabled = true)
        store.remember(song.link.url, "YOUTUBE_MUSIC", found)
        val cover = "https://example.com/human-after-all.jpg"
        val updated = store.update(song.link.url, song.metadata.copy(artworkUrl = cover)).single()
        assertEquals("Daft Punk" to cover, updated.metadata.artist to updated.metadata.artworkUrl)
        assertEquals(mapOf("YOUTUBE_MUSIC" to found), updated.destinationLinks)
        assertTrue(updated.spotifyWordsOff)
        assertEquals(listOf("Daft Punk"), storedArtists())
        val read = HistoryStore(preferences).load().single()
        assertEquals(Triple("Daft Punk", mapOf("YOUTUBE_MUSIC" to found), true), Triple(read.metadata.artist, read.destinationLinks, read.spotifyWordsOff))
    }

    @Test
    fun aLateUpdateNamingAnotherArtistWithTheWordsKeepsTheArtistAlone() {
        val song = cutBeforeItsCover()
        val updated = store.update(song.link.url, song.metadata.copy(artist = "Justice • Recommended for you", album = "Cross")).single()
        assertEquals("Daft Punk" to "Cross", updated.metadata.artist to updated.metadata.album)
        assertTrue(updated.spotifyWordsOff)
        assertEquals(listOf("Daft Punk"), storedArtists())
    }

    @Test
    fun aCoverFoundOnceTheWordsAreForgottenKeepsTheArtistAlone() {
        val song = cutBeforeItsCover()
        // Words of more languages than are kept are believed since, so these are forgotten.
        (1..8).forEach { believe("Words $it") }
        assertFalse("Recommended for you" in words.known())
        val cover = "https://example.com/human-after-all.jpg"
        assertEquals("Daft Punk", store.update(song.link.url, song.metadata.copy(artworkUrl = cover)).single().metadata.artist)
        assertEquals(listOf("Daft Punk"), storedArtists())
    }

    @Test
    fun aCoverFoundForASongWithItsWordsOffTakesNoMoreOff() {
        believe("Recommended for you")
        believe("Guest")
        val song = played("Technologic", "A • Guest • Recommended for you", MusicService.SPOTIFY.packageName)
        assertEquals("A • Guest", store.add(song).single().metadata.artist)
        val cover = "https://example.com/cover.jpg"
        assertEquals("A • Guest", store.update(song.link.url, MusicMetadata("Technologic", "A • Guest", artworkUrl = cover)).single().metadata.artist)
        assertEquals(listOf("A • Guest"), storedArtists())
    }

    @Test
    fun tidyingChangesOnlyTheArtistAndTheMark() {
        // What a newer version keeps with a song, which this one doesn't read, stays as it kept it.
        val song = org.json.JSONObject(savedWithSpotifysWords())
            .put("futureField", org.json.JSONObject().put("kept", org.json.JSONArray().put(1).put("two")))
            .put("tracks", org.json.JSONArray().put(org.json.JSONArray().put("")).put(5))
        preferences.edit { putString(HistoryStore.KEY_HISTORY, org.json.JSONArray().put(song).toString()) }
        believe("Recommended for you")
        assertEquals("Daft Punk", store.tidied().single().metadata.artist)
        val written = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null)).getJSONObject(0)
        // The links found by the name with the words go too: they were found for another artist.
        val expected = org.json.JSONObject(song.toString()).put("artist", "Daft Punk").put("spotifyWordsOff", true)
        expected.remove("destinations")
        assertEquals(expected.toString(), written.toString())
    }

    @Test
    fun recentThisVersionCantReadAllOfIsLeftAsItIs() {
        believe("Recommended for you")
        preferences.edit { putString(HistoryStore.KEY_HISTORY, "not a list") }
        assertEquals(emptyList<HistoryEntry>(), store.tidied())
        assertEquals("not a list", preferences.getString(HistoryStore.KEY_HISTORY, null))
        // One song kept in a shape this version doesn't know, as a newer one may keep it, and one it does.
        val unknown = """{"service":"RECOGNIZED_SONG","type":"SOMETHING_NEW","id":"x","title":"New","artist":"Who • Recommended for you"}"""
        listOf(unknown, "1").forEach { other ->
            stored(other, savedWithSpotifysWords())
            val text = preferences.getString(HistoryStore.KEY_HISTORY, null)
            assertEquals(listOf("Daft Punk"), store.tidied().map { it.metadata.artist })
            assertEquals(text, preferences.getString(HistoryStore.KEY_HISTORY, null))
        }
    }

    @Test
    fun spotifysWordsAreKeptOnlyWhenSomethingIsLearned() {
        val changes = mutableListOf<String?>()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key -> changes += key }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        words.seen(" ", "Daft Punk")
        assertEquals(emptyList<String?>(), changes)
        words.seen("Recommended for you", "Daft Punk")
        words.seen("Recommended for you", "Daft Punk")
        assertEquals(1, changes.size)
        words.seen("Recommended for you", "Justice")
        words.seen("Recommended for you", "Kavinsky")
        assertEquals(2, changes.size)
        assertEquals(setOf("Recommended for you"), RecommendedWords(preferences).known())
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    @Test
    fun aFewSetsOfWordsAreKept() {
        // Each believed, and one more heard once, for each of more languages than are kept.
        (1..9).forEach { n ->
            believe("Words $n")
            words.seen("Name $n", "Kira")
        }
        assertEquals((2..9).map { "Words $it" }.toSet(), RecommendedWords(preferences).known())
        // The oldest heard once is gone: heard again after another artist, it's only heard once again.
        words.seen("Name 1", "Nova")
        assertFalse("Name 1" in words.known())
        words.seen("Name 9", "Nova")
        assertTrue("Name 9" in words.known())
    }

    @Test
    fun wordsKeptInAnotherShapeAreNoneKnown() {
        preferences.edit { putString(RecommendedWords.KEY, "Recommended for you") }
        assertEquals(emptySet<String>(), words.known())
        preferences.edit { putString(RecommendedWords.KEY, """{"believed":["", "Recommended for you"]}""") }
        assertEquals(setOf("Recommended for you"), words.known())
    }

    /** Recent as [HistoryStore.tidy] leaves it. */
    private fun HistoryStore.tidied(): List<HistoryEntry> {
        tidy()
        return load()
    }
}

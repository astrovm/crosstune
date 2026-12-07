package com.astrovm.crosstune

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
        // Older albums and playlists are refreshed. Of songs and artists, only the songs the YouTube Music search finds, on
        // YouTube Music, YouTube and the apps that open them, and TIDAL artists are.
        val kinds = listOf(ItemType.ALBUM, ItemType.PLAYLIST, ItemType.TRACK, ItemType.ARTIST)
        val services = listOf(
            MusicService.TIDAL, MusicService.DEEZER, MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE, MusicService.APPLE_MUSIC, MusicService.QOBUZ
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
                    ItemType.ALBUM -> if (target.matchService == MusicService.TIDAL) MATCH_VERSION else albumsVersion
                    ItemType.PLAYLIST -> albumsVersion
                    ItemType.TRACK -> if (target.matchService in setOf(MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE)) MATCH_VERSION else BASE_MATCH_VERSION
                    ItemType.ARTIST -> if (target.matchService == MusicService.TIDAL) tidalArtistsVersion else BASE_MATCH_VERSION
                }
            }
        }
        // This PR's version is past the one every kind has, which is past every kind's own floor.
        assertEquals(listOf(25, 24, 24), listOf(MATCH_VERSION, BASE_MATCH_VERSION, albumsVersion))
        store.replace(entries)
        // Kept now, each stays.
        assertEquals(entries, HistoryStore(preferences).load())
        val old = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        // Albums and playlists as kept before answers were kept by their link; songs and artists at the version every kind has.
        val kept = kinds.map { if (it == ItemType.ALBUM || it == ItemType.PLAYLIST) beforeLinksCounted else BASE_MATCH_VERSION }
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
        // Each is old where it's kept below its version now: every album and playlist, and the songs the YouTube Music search finds.
        assertEquals(
            versions.mapIndexed { index, current -> current.mapValues { (_, version) -> kept[index].takeIf { it != version } } },
            again.map { entry -> entry.destinationLinks.mapValues { it.value.olderMatcher } }
        )
    }

    @Test
    fun aYouTubeSearchMissOnAFrontendIsLookedUpAgain() {
        // Metrolist opens YouTube Music and NewPipe YouTube: the YouTube Music search found both. NewPipe's SoundCloud didn't.
        val music = Destination.Alternative(Frontend.METROLIST).key
        val video = Destination.Alternative(Frontend.NEWPIPE).key
        val other = Destination.Alternative(Frontend.NEWPIPE_SOUNDCLOUD).key
        val miss = PreparedLink("https://example.com/search", exact = false, matchingEnabled = true)
        val original = entry(1).copy(destinationLinks = mapOf(music to miss, video to miss, other to miss))
        store.add(original)
        val saved = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        val destinations = saved.getJSONObject(0).getJSONObject("destinations")
        for (key in listOf(music, video, other)) destinations.getJSONObject(key).put("matcher", BASE_MATCH_VERSION)
        preferences.edit { putString(HistoryStore.KEY_HISTORY, saved.toString()) }

        val older = miss.copy(olderMatcher = BASE_MATCH_VERSION)
        assertEquals(
            original.copy(destinationLinks = mapOf(music to older, video to older, other to miss)),
            HistoryStore(preferences).load().single()
        )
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
        // never between, or what's kept at one would be taken as found by the other. This PR's is past the one every kind has.
        val floors = listOf(HistoryStore.FIRST_LINK_ALBUM_MATCH_VERSION, HistoryStore.FIRST_TIDAL_EDITION_MATCH_VERSION, FIRST_TIDAL_ARTIST_MATCH_VERSION)
        assertEquals(floors.sorted().distinct(), floors)
        assertTrue(BASE_MATCH_VERSION < floors.first() || BASE_MATCH_VERSION > floors.last())
        assertTrue(MATCH_VERSION > BASE_MATCH_VERSION)
        assertEquals(BASE_MATCH_VERSION, old.getJSONObject(1).getJSONObject("destinations").getJSONObject(service).getInt("matcher"))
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
        // The artist's search is marked as the older matcher's, so it's looked up again; a song's stays as it was, as only
        // the artist's could be found since.
        assertEquals(listOf(artist.copy(destinationLinks = mapOf(service to search.copy(olderMatcher = 18))), song), HistoryStore(preferences).load())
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
        assertEquals(tidalAlbumsVersion to BASE_MATCH_VERSION, matcher(0) to matcher(1))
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
        // Kept by the link, at an album's version, but before TIDAL looked for its edition: looked up again there only.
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
    fun tidalPlaylistsKeptAtAnAlbumsVersionStay() {
        // A playlist is looked up as an album, by name, but TIDAL looks for no edition of it: an album's version is current.
        val found = PreparedLink("https://tidal.com/browse/album/1", true, true)
        val playlist = entry(1, ItemType.PLAYLIST, MusicService.SOUNDCLOUD).copy(destinationLinks = mapOf(MusicService.TIDAL.name to found))
        store.replace(listOf(playlist))
        val stored = org.json.JSONArray(preferences.getString(HistoryStore.KEY_HISTORY, null))
        assertEquals(albumsVersion, stored.getJSONObject(0).getJSONObject("destinations").getJSONObject(MusicService.TIDAL.name).getInt("matcher"))
        assertEquals(playlist, HistoryStore(preferences).load().single())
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
    fun aCatalogueRefreshKeepsUnlinkedTracksWithDifferentVersionsOrLengths() {
        val version = MusicMetadata("Song (Take 1-2)", "Band", lengthMs = 100_000)
        val longer = MusicMetadata("Another Song", "Band", lengthMs = 100_000)
        val same = MusicMetadata("  Third Song ", " BAND ", lengthMs = 100_000)
        val close = MusicMetadata("Fourth Song", "Band", lengthMs = 100_000)
        val metadata = MusicMetadata("Mix", "", ItemType.PLAYLIST, tracks = listOf(version, longer, same, close))
        val link = checkNotNull(MusicLinks.linkFor("https://www.deezer.com/playlist/123"))
        val entry = HistoryEntry(link, metadata, albumChecked = false)
        val album = "Album (Instrumentals)"
        val sameUrl = "https://www.deezer.com/track/3"
        val closeUrl = "https://www.deezer.com/track/4"
        val latest = metadata.copy(tracks = listOf(
            version.copy(title = "Song (Take 12)", url = "https://www.deezer.com/track/1", album = album),
            longer.copy(lengthMs = 102_001, url = "https://www.deezer.com/track/2", album = album),
            same.copy(title = "Third Song", artist = "Band", url = sameUrl, album = album),
            close.copy(lengthMs = 102_000, url = closeUrl, album = album)
        ))

        assertEquals(
            listOf(version, longer, same.copy(url = sameUrl, album = album), close.copy(url = closeUrl, album = album)),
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
}

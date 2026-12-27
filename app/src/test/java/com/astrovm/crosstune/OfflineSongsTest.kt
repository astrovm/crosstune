package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

/** Runs under Robolectric for the real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
class OfflineSongsTest {
    private val dir = createTempDirectory("kept").toFile()
    private val file = File(dir, "songs.json")
    private val words = LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined, maxEntries = 1)
    private val fake = FakeSpotify().apply { handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) } }
    private val covers = ArtworkLoader(fake.client(), Dispatchers.Unconfined, keptDir = File(dir, "covers"))

    private fun songs() = OfflineSongs(file, listOf(words), covers, Dispatchers.Unconfined)

    private val song = MusicMetadata("Song", "Band", artworkUrl = "https://img.example/song.jpg", url = "https://open.spotify.com/track/1", lengthMs = 200_000, recordingId = "spotify:1")
    private val other = MusicMetadata("Other", "Band", artworkUrl = "https://img.example/other.jpg")
    private val list = MusicMetadata("Mix", "", ItemType.PLAYLIST, url = "https://open.spotify.com/playlist/9", tracks = listOf(song, other))

    @Test
    fun anInstrumentalAlbumAndTheSungRecordingStaySeparateAcrossRestart() = runBlocking {
        val sung = song.copy(album = "Album")
        val instrumental = song.copy(album = "Album (Instrumentals)")
        val kept = songs()
        assertTrue(kept.keep(sung).id != kept.keep(instrumental).id)
        // The instrumental was also readable under the field name an older version wrote.
        file.writeText(file.readText().replace("\"album\":\"Album (Instrumentals)\"", "\"instrumentalAlbum\":\"Album (Instrumentals)\""))
        val reopened = songs()
        assertEquals(listOf(sung), reopened.has(sung)?.songs)
        assertEquals(listOf(instrumental), reopened.has(instrumental)?.songs)
    }

    @Test
    fun aSongKeptWithoutItsSungReadingsStaysSoAcrossRestartsUntilItHasThem() = runBlocking {
        val mix = songs().keep(list)
        songs().saved(mix.id, song, unread = true)
        songs().saved(mix.id, other)
        // Kept all the same: done, with one still to be read.
        val restarted = checkNotNull(songs().has(list))
        assertTrue(restarted.done)
        assertEquals(setOf(OfflineSongs.keyOf(song)), restarted.unread)
        songs().saved(mix.id, song)
        assertEquals(emptySet<String>(), checkNotNull(songs().has(list)).unread)
    }

    @Test
    fun aSongOrAListIsKeptWithItsSongsUntilLetGo() = runBlocking {
        val songs = songs()
        val kept = songs.keep(song)
        assertEquals(listOf(song), kept.songs)
        assertFalse(kept.done)
        // Kept again, it's the same one.
        assertEquals(kept, songs.keep(song))
        val mix = songs.keep(list)
        assertEquals(listOf(song, other), mix.songs)
        assertEquals(mix, songs.has(list))
        assertNull(songs.has(other))

        // What a song needs is kept for each one that keeps it, and so is its cover.
        withContext(Pinning(kept.id)) { words.put("song", "words") }
        withContext(Pinning(mix.id)) { words.get("song"); words.put("other", "more words") }
        covers.keep(checkNotNull(song.artworkUrl) { "Expected song.artworkUrl to be non-null" })
        covers.keep(checkNotNull(other.artworkUrl) { "Expected other.artworkUrl to be non-null" })
        songs.saved(mix.id, song)
        songs.saved(mix.id, other)
        assertTrue(checkNotNull(songs.has(list)) { "Expected songs.has(list) to be non-null" }.done)
        assertEquals(("song" + "words" + "other" + "more words").length + covers.keptSize(), songs.size())

        // Across restarts, songs and all.
        val restarted = songs()
        assertEquals(listOf(kept.copy(), mix.copy(saved = setOf(OfflineSongs.keyOf(song), OfflineSongs.keyOf(other)))), restarted.all())

        // Let go, the list's song the other still keeps stays, with its cover.
        restarted.letGo(mix.id)
        assertEquals(listOf(kept), restarted.all())
        assertEquals(("song" + "words").length.toLong() + checkNotNull(File(dir, "covers").listFiles()) { "Expected File(dir, \"covers\").listFiles() to be non-null" }.sumOf { it.length() }, restarted.size())
        assertEquals(1, checkNotNull(File(dir, "covers").listFiles()) { "Expected File(dir, \"covers\").listFiles() to be non-null" }.size)
        restarted.letGo(kept.id)
        assertEquals(0L, restarted.size())
        assertEquals(emptyList<KeptOffline>(), songs().all())
    }

    @Test
    fun songsKeptAreLikedInTheirAppOnceAndThatsRemembered() = runBlocking {
        val songs = songs()
        songs.keep(song)
        songs.keep(list)
        // A song kept twice, alone and in a list, is liked once.
        assertFalse(songs.likeOnce { it.title == "Elsewhere" })
        assertTrue(songs.likeOnce { it.title == song.title })
        // Taken, it isn't taken again.
        assertFalse(songs.likeOnce { it.title == song.title })
        assertEquals(setOf(OfflineSongs.keyOf(song)), songs.has(list)?.liked)
        // Remembered once the app's closed, so it isn't liked again after it's unliked there.
        assertFalse(songs().likeOnce { it.title == song.title })
    }

    @Test
    fun songsNamedBySignsAreKeptApart() = runBlocking {
        val songs = songs()
        val note = MusicMetadata("♪", "Band")
        songs.keep(note)
        assertEquals(note, songs.has(note)?.item)
        assertNull(songs.has(note.copy(title = "★")))
        // One known by its recording is kept as it always was.
        val recorded = note.copy(recordingId = "app:one", lengthMs = 200_000)
        assertEquals(RecordingKey.of(recorded), OfflineSongs.keyOf(recorded))
        assertEquals(RecordingKey.of(song), OfflineSongs.keyOf(song))
    }

    @Test
    fun aSongNamedBySignsAnOlderVersionKeptIsStillKept() = runBlocking {
        val note = MusicMetadata("♪", "Band")
        val old = RecordingKey.of(note)
        val written = old.replace("\u0000", "\\u0000")
        file.writeText(
            """[{"id":"song:$written","item":{"title":"♪","artist":"Band","type":"TRACK"},"songs":[{"title":"♪","artist":"Band","type":"TRACK"}],"saved":["$written"],"liked":["$written"]}]"""
        )
        val songs = songs()
        val kept = checkNotNull(songs.has(note))
        assertEquals(kept, songs.keep(note))
        // What its words are kept under stays, so letting it go drops them.
        assertEquals("song:$old", kept.id)
        assertNull(songs.has(note.copy(title = "★")))
        // It was liked, and isn't again. Its words could be another's, so they're asked for again.
        assertFalse(songs.likeOnce { true })
        assertFalse(kept.done)
        songs.saved(kept.id, note)
        assertTrue(checkNotNull(songs.has(note)).done)
        songs.letGo(kept.id)
        assertNull(songs.has(note))
    }

    @Test
    fun whatALetGoSongNeededIsDroppedOnDiskToo() = runBlocking {
        val songs = songs()
        val kept = songs.keep(song)
        withContext(Pinning(kept.id)) { words.put("song", "words") }
        words.save()
        assertEquals("songwords".length.toLong(), LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined).pinnedSize())
        songs.letGo(kept.id)
        // Written when let go, not left for later: the app may close first.
        assertEquals(0L, LookupCache(File(dir, "lyrics.json"), Dispatchers.Unconfined).pinnedSize())
    }

    @Test
    fun whatsKeptIsWrittenWhereNothingMadeTheFoldersYet() = runBlocking {
        val later = File(File(dir, "not/yet"), "songs.json")
        OfflineSongs(later, emptyList(), null, Dispatchers.Unconfined).keep(song)
        assertEquals(listOf(song), OfflineSongs(later, emptyList(), null, Dispatchers.Unconfined).all().flatMap { it.songs })
    }

    @Test
    fun aBrokenOrUnwritableFileKeepsNothingForLater() = runBlocking {
        file.writeText("not json")
        assertEquals(emptyList<KeptOffline>(), songs().all())
        // A file can disappear after isFile. Unlike permission bits, this fails even in a root container.
        val vanished = object : File(dir, "gone.json") {
            override fun isFile() = true
        }
        assertEquals(emptyList<KeptOffline>(), OfflineSongs(vanished, emptyList(), null, Dispatchers.Unconfined).all())
        // A list with no link is known by its name; one kept by a version that left out its id, too.
        file.writeText("""[{"item":{"title":"Mix","artist":"","type":"ALBUM"}},{"item":{}}]""")
        assertEquals(listOf("album:Mix\u0000"), songs().all().map { it.id })
        val unwritable = OfflineSongs(File(File(dir, "file").apply { writeText("x") }, "songs.json"), emptyList(), null, Dispatchers.Unconfined)
        unwritable.keep(song)
        assertEquals(1, unwritable.all().size)
        assertEquals(0L, unwritable.size())
    }
}

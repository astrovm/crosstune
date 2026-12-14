package com.astrovm.crosstune

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PlayQueueTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val music = MusicService.YOUTUBE_MUSIC.packageName
    private val phone = FakePlayback()
    private val file = File(app.noBackupFilesDir, "play_queue.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /** Time as the queue's waits count it, moved on by the test. */
    private val time = TestCoroutineScheduler()

    /** A scope whose waits count [time]. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun timed() = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(time))

    /** As long as a song plays on before Crosstune comes back to it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun playsOn() = time.advanceTimeBy(SONG_HELD_MS + 1)
    private val tracks = (1..120).map { MusicMetadata("Song $it", "Band", url = "https://open.spotify.com/track/$it".takeIf { _ -> it % 2 == 0 }) }

    /** Each part looked up, as the songs asked for. */
    private val looked = mutableListOf<List<MusicMetadata>>()

    /** Whether a part's songs are found; each part is found whole, linked by its first song. */
    private var finds = true

    /** Each song's own link in the app, where the list's songs are found but [missing]. */
    private fun linkOf(song: MusicMetadata) = "https://open.spotify.com/track/${song.title}".takeUnless { song in missing }

    private val missing = mutableSetOf<MusicMetadata>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun queue(file: File = this.file, scope: CoroutineScope = this.scope, wakes: Boolean = false, source: PlaybackSource = phone) = PlayQueue(
        source,
        { _, songs -> looked += songs; if (finds) YouTubeQueue("https://music.youtube.com/watch?v=${songs.first().title}&list=TL", songs) else null },
        { _, song -> linkOf(song) },
        file,
        scope,
        Dispatchers.Unconfined,
        wakes = { wakes },
        now = { time.currentTime }
    )

    @After
    fun tearDown() {
        scope.cancel()
        MainActivity.playbackFactory = MainActivity.sessionPlayback
        MainActivity.lookupDispatcher = Dispatchers.IO
    }

    /** YouTube Music plays [number] of the songs, numbered [id] in its queue, or something else by its name; or stopped at its end, once [ended]. */
    private fun plays(song: String, id: Long? = null, ended: Boolean = false) {
        phone.inApp(music).value = AppPlays(MusicMetadata(song, "Band"), id, ended)
    }

    private fun plays(number: Int, id: Long? = null, ended: Boolean = false) = plays("Song $number", id, ended)

    private fun PlayQueue.playing(to: Int = 50) = runBlocking { play(tracks, MusicService.YOUTUBE_MUSIC, music, to, tracks.subList(to - 50, to)) }

    @Test
    fun guestCreditDoesNotPutAnotherBandInTheQueue() {
        val queue = queue()
        val list = tracks.map { it.copy(artist = "Corvo feat. Lantern") }
        runBlocking { queue.play(list, MusicService.YOUTUBE_MUSIC, music, 50, list.take(50), "Road Trip") }
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        fun from(artist: String) = runBlocking { queue.skipping(phone).follow(list.first().copy(artist = artist)).first() }?.from
        assertEquals("Road Trip", from("Corvo"))
        assertNull(from("Lantern Band"))
    }

    @Test
    fun aLongListPlaysOnPartByPartByTheNumbersYouTubeMusicGivesItsSongs() {
        queue().playing()
        // What played before the first part isn't any of it.
        plays("Before", 7)
        assertTrue(looked.isEmpty())
        // Once it plays, the next part's looked up, so it's there as this one ends.
        plays(1, 100)
        assertEquals(listOf(tracks.subList(50, 100)), looked)
        plays(50, 149)
        assertTrue(phone.listsAsked.isEmpty())
        // On from the last song to what YouTube Music plays after it, the next part plays.
        plays("Radio", 150)
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 51&list=TL"), phone.listsAsked)
        // Until it does, what's still playing is no part of it.
        plays("Radio", 150)
        plays(51, 300)
        assertEquals(tracks.subList(100, 120), looked.last())
        plays(100, 349)
        plays("Radio", 350)
        assertEquals("https://music.youtube.com/watch?v=Song 101&list=TL", phone.listsAsked.last().second)
        // The last part has nothing after it: done, and nothing kept.
        plays(101, 500)
        plays(120, 519)
        plays("Radio", 520)
        assertEquals(2, phone.listsAsked.size)
        assertEquals(2, looked.size)
        assertFalse(file.exists())
    }

    @Test
    fun songsNamedOtherwiseByTheAppAreFollowedByItsNumbers() {
        queue().playing()
        plays(1, 100)
        // Named another way, it's still the 26th of the part.
        plays("Canción 26", 125)
        plays("Last One", 149)
        plays("Radio", 150)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun withoutNumbersTheLastSongEndsThePartByItsName() {
        // As YouTube, which shows no queue.
        queue().playing()
        plays(1)
        plays(49)
        plays(50)
        assertTrue(phone.listsAsked.isEmpty())
        plays("Radio")
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun stoppedAtTheEndOfThePartsLastSongTheNextPartPlays() {
        // As YouTube, which plays nothing after a list's last song.
        queue().playing()
        plays(1)
        // Stopped at another song's end, it only waits.
        plays(10, ended = true)
        assertTrue(phone.listsAsked.isEmpty())
        assertTrue(file.exists())
        plays(50)
        plays(50, ended = true)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun whatPlayedAsThePartWasAskedForIsFromBefore() {
        // One of its songs, played on its own just before, by the number YouTube Music gave it then.
        plays(1, 5)
        val queue = queue()
        queue.playing()
        plays(1, 100)
        // All YouTube Music queued then is from before too, that song's number included.
        plays(3, 4)
        plays("Another Name", 5)
        plays(50, 149)
        plays("Radio", 150)
        assertEquals(1, phone.listsAsked.size)
        // Stopped at the end of the part's last song, played through before; the part plays first.
        plays(50, ended = true)
        queue.playing()
        assertEquals(1, phone.listsAsked.size)
        plays(1)
        plays(50)
        plays(50, ended = true)
        assertEquals(2, phone.listsAsked.size)
    }

    @Test
    fun stoppedItLetsGoOfTheAppAndOfALookupStillGoing() {
        val lookup = CompletableDeferred<YouTubeQueue?>()
        var cancelled = false
        val queue = PlayQueue(phone, { _, _ -> try { lookup.await() } catch (stop: CancellationException) { cancelled = true; throw stop } }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        queue.playing()
        plays(1, 100)
        assertEquals(1, phone.inApp(music).subscriptionCount.value)
        queue.stop()
        assertEquals(0, phone.inApp(music).subscriptionCount.value)
        assertTrue(cancelled)
    }

    @Test
    fun aPartShuffledInTheAppPlaysOnOnceItsSongsAllPlayed() {
        val queue = queue()
        queue.playing()
        plays(1, 100)
        // Shuffled, YouTube Music plays the part's songs out of order, each by its number.
        plays(50, 149)
        (2..49).forEach { plays(it, 99L + it) }
        assertTrue(phone.listsAsked.isEmpty())
        // Then on to what it plays after them all.
        plays("Radio", 150)
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 51&list=TL"), phone.listsAsked)

        // Something picked before they all played is something else to play, as without shuffle.
        queue.playing()
        plays(1, 1000)
        plays(50, 1049)
        plays(2, 1001)
        plays("Other", 1050)
        assertFalse(file.exists())
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun somethingElsePickedToPlayStopsIt() {
        val queue = queue()
        queue.playing()
        plays(1, 100)
        // Another list, numbered on after what YouTube Music had queued.
        plays("Other", 900)
        assertFalse(file.exists())
        plays(50, 149)
        plays("Radio", 150)
        assertTrue(phone.listsAsked.isEmpty())
        // Picked as the last song played, YouTube Music numbers it past what it played after.
        queue.playing()
        plays(1, 1000)
        plays(50, 1049)
        plays("Other", 1080)
        plays("Radio", 1050)
        assertTrue(phone.listsAsked.isEmpty())
    }

    @Test
    fun numbersFromANewQueueOfTheAppStopIt() {
        // YouTube Music numbers from 1 again once it was stopped, so a new queue's songs get the part's numbers.
        queue().playing()
        plays(1, 100)
        plays(2, 101)
        // One of the list's songs, by a number that's another's.
        plays(5, 102)
        assertFalse(file.exists())
        plays("Radio", 150)
        assertTrue(phone.listsAsked.isEmpty())
        // Its first song, or by the first's number, as well.
        queue().playing()
        plays(1, 160)
        plays(2, 161)
        plays(1, 162)
        assertFalse(file.exists())
        queue().playing()
        plays(1, 170)
        plays(3, 170)
        assertFalse(file.exists())
        assertTrue(phone.listsAsked.isEmpty())
        // Past the part, it's what the app plays on with, which may be one of the part's songs again.
        queue().playing()
        plays(1, 200)
        plays(50, 249)
        plays(3, 250)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun theSongItWasOnNumberedAnewIsCountedFrom() {
        // Asked for the list while stopped on another, YouTube Music first says the song by its old number.
        queue().playing()
        plays(1, 180)
        plays(1, 230)
        plays(2, 231)
        assertTrue(file.exists())
        // Then on from the part's last song, by the new numbers.
        plays(50, 279)
        plays(51, 280)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun theSecondSongCanBeRenumberedBelowTheOldFirstNumber() {
        queue().playing()
        plays(2, 101)
        plays(2, 99)
        plays(3, 100)
        assertTrue(file.exists())

        plays(50, 147)
        plays(51, 148)
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 51&list=TL"), phone.listsAsked)
    }

    @Test
    fun aSongWithoutANumberOnlyAdvancesWhenItIsNotAmongThePartsSongs() {
        val queue = queue()
        runBlocking { queue.play(tracks.take(3), MusicService.YOUTUBE_MUSIC, music, 1, tracks.take(1)) }
        plays(1, 100)
        // The app can stop reporting a number. A named match at index zero is still the same song.
        plays(1)
        assertTrue(phone.listsAsked.isEmpty())
        plays("Radio")
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 2&list=TL"), phone.listsAsked)
    }

    @Test
    fun aSongTheAppGivesNoNumberIsFollowedByItsNameOnceNumbersWereSeen() {
        queue().playing()
        plays(1, 100)
        plays(2)
        assertTrue(file.exists())
        plays(50, ended = true)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun withoutNumbersTheAppsOwnNamesForTheSongsAreFollowed() {
        // As YouTube names what it found: another version of the song, its video, or something else.
        queue().playing()
        plays(1)
        plays("Something Else")
        assertTrue(file.exists())
        // Another's song by the same name isn't the list's.
        phone.inApp(music).value = AppPlays(MusicMetadata("Song 50", "Someone Else"), null, ended = true)
        assertTrue(phone.listsAsked.isEmpty())
        plays("Song 50 (Live at Home) [2019 Remaster]")
        plays("Radio")
        assertEquals(1, phone.listsAsked.size)
        plays("Band - Song 51 (Official Video)")
        plays("Band - Song 100 (Official Video)", ended = true)
        assertEquals(2, phone.listsAsked.size)
    }

    @Test
    fun itCarriesOnAfterCrosstuneIsStopped() {
        val stopped = CoroutineScope(Dispatchers.Unconfined)
        queue(scope = stopped).playing()
        plays(1, 100)
        // Android stops Crosstune, and starts it again to show it what plays.
        stopped.cancel()
        val again = queue()
        again.resume()
        // Already playing through, it carries on as it was: by YouTube Music's numbers, and the songs' links.
        again.resume()
        plays("Last One", 149)
        assertEquals(tracks.subList(50, 100), looked.last())
        plays("Radio", 150)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun aShuffledPartCarriesOnAfterCrosstuneIsStopped() {
        val stopped = CoroutineScope(Dispatchers.Unconfined)
        queue(scope = stopped).playing()
        plays(1, 100)
        plays(50, 149)
        (2..49).forEach { plays(it, 99L + it) }
        stopped.cancel()
        // Started again, it still knows they all played, so it plays on.
        queue().resume()
        plays("Radio", 150)
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun theListenerAndroidConnectsCarriesItOn() {
        val stopped = CoroutineScope(Dispatchers.Unconfined)
        val sixty = tracks.take(60)
        runBlocking { queue(scope = stopped).play(sixty, MusicService.YOUTUBE_MUSIC, music, 50, sixty.take(50)) }
        plays(1, 100)
        plays(50, 149)
        plays("Radio", 150)
        stopped.cancel()
        // Started again to show Crosstune what plays, it carries the last part on to its end.
        MainActivity.playbackFactory = { phone }
        MainActivity.lookupDispatcher = Dispatchers.Unconfined
        Robolectric.buildService(NowPlayingListener::class.java).create().get().onListenerConnected()
        plays(51, 300)
        plays(60, 309)
        assertTrue(file.exists())
        plays("Radio", 310)
        assertFalse(file.exists())
        assertEquals(1, phone.listsAsked.size)
    }

    @Test
    fun nothingKeptOrNothingReadableResumesNothing() {
        queue().resume()
        for (kept in listOf("not json", "{}", """{"tracks":[],"service":"NOWHERE","app":"x","to":0,"part":[]}""")) {
            file.writeText(kept)
            queue().resume()
            plays(1, 100)
            assertTrue(looked.isEmpty())
        }
    }

    @Test
    fun aListNoLongerThanThePartPlaysNothingOnButShowsUntilItEnds() {
        val queue = queue()
        val thirty = tracks.take(30)
        // Asked for from past its end, as a list shorter than a part is, nothing's left to ask for.
        runBlocking { queue.play(thirty, MusicService.YOUTUBE_MUSIC, music, 50, thirty, "Short") }
        assertTrue(file.exists())
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        assertEquals("Short", runBlocking { queue.skipping(phone).follow(MusicMetadata("Song 1", "Band")).first() }?.from)
        plays(1, 100)
        plays(30, 129)
        // On from its last song, it's done, with nothing asked for.
        plays("Radio", 130)
        assertFalse(file.exists())
        assertTrue(looked.isEmpty())
        assertTrue(phone.listsAsked.isEmpty())
    }

    @Test
    fun aSongOfTheListShowsItsFromItWithTheSongsStillToComeNext() {
        val queue = queue()
        runBlocking { queue.play(tracks, MusicService.YOUTUBE_MUSIC, music, 50, tracks.take(50), "Road Trip") }
        val followed = queue.skipping(phone)
        // What the app has next: the part's next song, then its radio after it.
        phone.playing.value = Following(
            PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music,
            upNext = listOf(Queued("Song 2", "Band", 2), Queued("Radio", "Someone", 99), Queued("Song 3", "Band", 3))
        )
        val seen = checkNotNull(runBlocking { followed.follow(MusicMetadata("Song 1", "Band")).first() }) { "Expected runBlocking { followed.follow(MusicMetadata(\"Song 1\", \"Band\")).first() } to be non-null" }
        assertEquals("Road Trip", seen.from)
        assertEquals(listOf(Queued("Song 2", "Band", 2)) + tracks.drop(50).map { Queued(it.title, it.artist) }, seen.upNext)
        // A song not of the list is as the app has it.
        val other = checkNotNull(runBlocking { followed.follow(MusicMetadata("Other", "Someone")).first() }) { "Expected runBlocking { followed.follow(MusicMetadata(\"Other\", \"Someone\")).first() } to be non-null" }
        assertNull(other.from)
        assertEquals(3, other.upNext.size)
        // Nor is one of its songs in another app.
        phone.playing.value = checkNotNull(phone.playing.value) { "Expected phone.playing.value to be non-null" }.copy(appPackage = MusicService.TIDAL.packageName)
        assertNull(checkNotNull(runBlocking { followed.follow(MusicMetadata("Song 1", "Band")).first() }) { "Expected runBlocking { followed.follow(MusicMetadata(\"Song 1\", \"Band\")).first() } to be non-null" }.from)
        // Nothing playing, nothing shown.
        phone.playing.value = null
        assertNull(runBlocking { followed.follow(MusicMetadata("Song 1", "Band")).first() })
        // Stopped, it's from nothing.
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.stop()
        assertNull(checkNotNull(runBlocking { followed.follow(MusicMetadata("Song 1", "Band")).first() }) { "Expected runBlocking { followed.follow(MusicMetadata(\"Song 1\", \"Band\")).first() } to be non-null" }.from)
    }

    @Test
    fun aSongStillToAskForMovesAmongThoseAndPlaysTheListOnFromWhereItsTapped() {
        val queue = queue()
        val songs = tracks.take(4).mapIndexed { index, song -> song.copy(artworkUrl = "https://covers.example/${index + 1}.jpg".takeIf { index != 2 }) }
        runBlocking { queue.play(songs, MusicService.TIDAL, tidal, 1, songs.take(1), "Road Trip") }
        phone.playing.value = Following(PlaybackClock(0, 0), "TIDAL", canSeek = true, appPackage = tidal)
        fun next(playing: Int = 1, queue: PlayQueue = this.queue()) = checkNotNull(runBlocking { queue.skipping(phone).follow(MusicMetadata("Song $playing", "Band")).first() }) { "Expected runBlocking { queue.skipping(phone).follow(MusicMetadata(\"Song \$playing\", \"Band\")).first() } to be non-null" }.upNext
        // Each with its cover, when it has one.
        assertEquals(listOf(Queued("Song 2", "Band", art = "https://covers.example/2.jpg"), Queued("Song 3", "Band"), Queued("Song 4", "Band", art = "https://covers.example/4.jpg")), next(queue = queue))
        runBlocking { queue.move(2, 0) }
        assertEquals(listOf("Song 4", "Song 2", "Song 3"), next(queue = queue).map { it.title })
        // Nowhere in what's still to ask for, nothing moves.
        runBlocking { queue.move(3, 0); queue.move(0, 3); queue.move(-1, 0); queue.move(0, -1) }
        assertEquals(listOf("Song 4", "Song 2", "Song 3"), next(queue = queue).map { it.title })
        // Kept so, covers too, it's so after Crosstune is stopped.
        val again = queue().also { it.resume() }
        assertEquals(listOf(Queued("Song 4", "Band", art = "https://covers.example/4.jpg"), Queued("Song 2", "Band", art = "https://covers.example/2.jpg"), Queued("Song 3", "Band")), next(queue = again))
        // Tapped, the list plays on from there, past the ones before it.
        runBlocking { queue.playFrom(4); queue.playFrom(-1) }
        assertTrue(phone.songsAsked.isEmpty())
        runBlocking { queue.playFrom(1) }
        assertEquals(listOf("Song 2"), phone.songsAsked.map { it.first.title })
        assertEquals(listOf("Song 3"), next(playing = 2, queue = queue).map { it.title })
        // Stopped, there's nothing to move or play on.
        queue.stop()
        runBlocking { queue.move(0, 0); queue.playFrom(0) }
        assertEquals(1, phone.songsAsked.size)
        assertFalse(file.exists())
    }

    @Test
    fun aListPlaysOnFromItsFirstAndLastSongStillToAskForButNotFromPastIt() {
        val queue = queue()
        val songs = tracks.take(4)
        runBlocking { queue.play(songs, MusicService.TIDAL, tidal, 1, songs.take(1)) }
        runBlocking { queue.playFrom(-1) }
        assertTrue(phone.songsAsked.isEmpty())
        assertTrue(file.exists())
        // Three are still to ask for: one past the last is nowhere, and leaves the list as it was.
        runBlocking { queue.playFrom(3) }
        assertTrue(phone.songsAsked.isEmpty())
        assertTrue(file.exists())
        // The first plays, and the list goes on from it.
        runBlocking { queue.playFrom(0) }
        assertEquals(listOf("Song 2"), phone.songsAsked.map { it.first.title })
        // The last of the two left plays too, and nothing is left to play on from.
        runBlocking { queue.playFrom(1) }
        assertEquals(listOf("Song 2", "Song 4"), phone.songsAsked.map { it.first.title })
        runBlocking { queue.playFrom(0) }
        assertEquals(2, phone.songsAsked.size)
        assertTrue(file.exists())
    }

    @Test
    fun aListsSongsMovedOrPlayedFromAreLookedUpSoAnew() {
        val queue = queue()
        queue.playing()
        plays(1, 100)
        assertEquals(tracks.subList(50, 100), looked.single())
        // The next part was looked up in the order before.
        runBlocking { queue.move(0, 1) }
        plays(50, 149)
        plays("Radio", 150)
        assertEquals(listOf(tracks[51], tracks[50]) + tracks.subList(52, 100), looked.last())
        assertEquals("https://music.youtube.com/watch?v=Song 52&list=TL", phone.listsAsked.last().second)
        // Played on from a song further on, it's from there.
        plays(52, 300)
        runBlocking { queue.playFrom(10) }
        assertEquals(tracks.subList(110, 120), looked.last())
        assertEquals("https://music.youtube.com/watch?v=Song 111&list=TL", phone.listsAsked.last().second)
    }

    @Test
    fun aSongKeptBeforeCoversWereHasNone() {
        file.writeText("""{"tracks":[["Song 1","Band",""],["Song 2","Band",""]],"service":"TIDAL","app":"$tidal","to":1,"part":[["Song 1","Band",""]],"heard":[]}""")
        val queue = queue().also { it.resume() }
        phone.playing.value = Following(PlaybackClock(0, 0), "TIDAL", canSeek = true, appPackage = tidal)
        assertEquals(listOf(Queued("Song 2", "Band")), checkNotNull(runBlocking { queue.skipping(phone).follow(MusicMetadata("Song 1", "Band")).first() }) { "Expected runBlocking { queue.skipping(phone).follow(MusicMetadata(\"Song 1\", \"Band\")).first() } to be non-null" }.upNext)
    }

    @Test
    fun theListsNameCarriesOnAfterCrosstuneIsStopped() {
        val stopped = CoroutineScope(Dispatchers.Unconfined)
        runBlocking { queue(scope = stopped).play(tracks, MusicService.YOUTUBE_MUSIC, music, 50, tracks.take(50), "Road Trip") }
        stopped.cancel()
        val again = queue()
        again.resume()
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        assertEquals("Road Trip", runBlocking { again.skipping(phone).follow(MusicMetadata("Song 2", "Band")).first() }?.from)
    }

    @Test
    fun anotherListPlayedThroughTakesItsPlace() {
        val queue = queue()
        queue.playing()
        plays(1, 100)
        val others = (1..60).map { MusicMetadata("Other $it", "Band") }
        runBlocking { queue.play(others, MusicService.YOUTUBE_MUSIC, music, 50, others.take(50)) }
        plays(50, 149)
        plays("Radio", 150)
        assertTrue(phone.listsAsked.isEmpty())
        plays("Other 1", 200)
        plays("Other 50", 249)
        plays("Radio", 250)
        assertEquals("https://music.youtube.com/watch?v=Other 51&list=TL", phone.listsAsked.single().second)
    }

    @Test
    fun nothingFoundOrNoAppToAskStopsIt() {
        finds = false
        queue().playing()
        plays(1, 100)
        plays(50, 149)
        plays("Radio", 150)
        assertTrue(phone.listsAsked.isEmpty())
        assertFalse(file.exists())
        finds = true
        phone.canPlaySongs = false
        queue().playing()
        plays(1, 300)
        plays(50, 349)
        plays("Radio", 350)
        assertFalse(file.exists())
    }

    @Test
    fun aRestoredTidalListKeepsTheRecordingForTheNextLookup() {
        val live = MusicMetadata("Highway to Hell (Live - 1991)", "AC/DC", lengthMs = 233_000, isrc = "AUAP09200018", explicit = false)
        val list = listOf(tracks.first(), live)
        runBlocking { queue().play(list, MusicService.TIDAL, tidal, 1, list.take(1)) }
        val restored = PlayQueue(phone, { _, _ -> null }, { _, song ->
            assertEquals(live, song)
            "https://tidal.com/browse/track/35986351"
        }, file, scope, Dispatchers.Unconfined)
        restored.resume()
        runBlocking { restored.playFrom(0) }
        assertEquals("https://tidal.com/browse/track/35986351", phone.linksAsked.single())
    }

    private val tidal = MusicService.TIDAL.packageName

    /** TIDAL plays [song], numbered by what it is, after the song numbered [after] in its queue; or stopped at its end, once [ended]. */
    private fun tidalPlays(song: String, id: Long?, after: Long? = null, ended: Boolean = false) {
        phone.inApp(tidal).value = AppPlays(MusicMetadata(song, "Band"), id, ended, after)
    }

    /** The first [songs] of the list played in TIDAL, which takes no list, from the first, just asked for. */
    private fun PlayQueue.playingInTidal(songs: Int = 3) = runBlocking { play(tracks.take(songs), MusicService.TIDAL, tidal, 1, tracks.take(1)) }

    @Test
    fun anAppThatTakesNoListIsAskedForTheSongsOneByOne() {
        // What TIDAL played before, numbered higher than the list's songs, as it numbers them by what they are.
        tidalPlays("Before", 9_000)
        queue().playingInTidal()
        tidalPlays("Song 1", 155)
        assertTrue(phone.songsAsked.isEmpty())
        // On to its radio, a moment before TIDAL puts it in its queue, then right after the song
        // there: the next is asked for by name, with nothing looked up.
        tidalPlays("Radio", 143)
        assertTrue(phone.songsAsked.isEmpty())
        tidalPlays("Radio", 143, after = 155)
        assertEquals(listOf("Song 2" to tidal), phone.songsAsked.map { it.first.title to it.second })
        // Until it plays, the radio playing on is no part of it.
        tidalPlays("More Radio", 144, after = 143)
        tidalPlays("Song 2", 20)
        // Played to its end with nothing after it, as with TIDAL's radio off, the next plays too.
        tidalPlays("Song 2", 20, ended = true)
        assertEquals(listOf("Song 2", "Song 3"), phone.songsAsked.map { it.first.title })
        assertTrue(file.exists())
        // The last has nothing after it: done, and nothing kept.
        tidalPlays("Song 3", 7)
        tidalPlays("Radio", 8, after = 7)
        assertEquals(2, phone.songsAsked.size)
        assertFalse(file.exists())
        assertTrue(looked.isEmpty())
    }

    @Test
    fun inAnAppThatTakesNoListTheListsSongsAreNextRatherThanItsRadio() {
        val queue = queue()
        runBlocking { queue.play(tracks.take(3), MusicService.TIDAL, tidal, 1, tracks.take(1), "Road Trip") }
        phone.playing.value = Following(PlaybackClock(0, 0), "TIDAL", canSeek = true, appPackage = tidal, upNext = listOf(Queued("Radio", "Someone", 99)))
        val seen = checkNotNull(runBlocking { queue.skipping(phone).follow(MusicMetadata("Song 1", "Band")).first() }) { "Expected runBlocking { queue.skipping(phone).follow(MusicMetadata(\"Song 1\", \"Band\")).first() } to be non-null" }
        assertEquals(listOf(Queued("Song 2", "Band"), Queued("Song 3", "Band")), seen.upNext)
    }

    @Test
    fun somethingElsePickedInAnAppThatTakesNoListStopsIt() {
        queue().playingInTidal()
        tidalPlays("Song 1", 155)
        // Another album, which takes the place of TIDAL's queue: from its first song, it's only seen
        // once the next plays after it.
        tidalPlays("Other", 299)
        assertTrue(file.exists())
        tidalPlays("Other", 300, after = 299)
        assertFalse(file.exists())
        tidalPlays("Radio", 143, after = 155)
        assertTrue(phone.songsAsked.isEmpty())
        // With no app to ask for the next, it stops too.
        queue().playingInTidal()
        tidalPlays("Song 1", 156)
        phone.canPlaySongs = false
        tidalPlays("Radio", 143, after = 156)
        assertFalse(file.exists())
    }

    @Test
    fun tidalAlreadyPlayingTheFirstRecordingStillAdvancesToTheSecond() {
        // On the Samsung, TIDAL answered playFromMediaId before the queue started listening.
        tidalPlays("Song 1", 155)
        queue().playingInTidal()
        tidalPlays("Radio", 143, after = 155)
        assertEquals("Song 2", phone.songsAsked.single().first.title)
    }

    @Test
    fun pausingOrPickingAnotherTrackWhileTidalLooksUpASkipCancelsIt() {
        val first = AppPlays(tracks.first(), 155)
        for (changed in listOf(first.copy(playing = false, paused = true), first.copy(queueId = 200), first.copy(song = tracks.last()), null)) {
            val lookup = CompletableDeferred<String?>()
            val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
            phone.inApp(tidal).value = null
            queue.playingInTidal()
            phone.inApp(tidal).value = first
            queue.skipping(phone).skipFrom(1)
            phone.inApp(tidal).value = changed
            lookup.complete("https://tidal.com/browse/track/2")
            assertTrue(phone.songsAsked.isEmpty())
            assertFalse(file.exists())
        }
    }

    @Test
    fun pickingALaterTidalSongTakesPriorityOverAnUnfinishedSkip() {
        val lookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, song ->
            if (song == tracks[1]) lookup.await() else "https://tidal.com/browse/track/4"
        }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal(4)
        tidalPlays("Song 1", 155)
        queue.skipping(phone).skipFrom(1)
        // If a bad queue position asks for song two again, let the test release it and see what played.
        scope.launch { queue.playFrom(1) }
        lookup.complete("https://tidal.com/browse/track/2")
        assertEquals(listOf(tracks[3] to tidal), phone.songsAsked)
        assertEquals(listOf("https://tidal.com/browse/track/4"), phone.linksAsked)
    }

    @Test
    fun aPauseWhileTheSkipIsSavedPreventsTidalStartingAgain() {
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> null }, file, scope, StandardTestDispatcher(time))
        scope.launch { queue.play(tracks, MusicService.TIDAL, tidal, 1, tracks.take(1)) }
        time.runCurrent()
        tidalPlays("Song 1", 155)
        time.runCurrent()
        queue.skipping(phone).skipFrom(1)
        phone.inApp(tidal).value = AppPlays(tracks.first(), 155, playing = false)
        time.runCurrent()
        assertTrue(phone.songsAsked.isEmpty())
    }

    @Test
    fun tidalGoingOnToRadioWhileASkipIsLookedUpStillPlaysTheNextSong() {
        val lookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal()
        tidalPlays("Song 1", 155)
        queue.skipping(phone).skipFrom(1)
        tidalPlays("Radio", 143, after = 155)
        lookup.complete("https://tidal.com/browse/track/2")
        assertEquals(listOf(tracks[1] to tidal), phone.songsAsked)
    }

    @Test
    fun aDifferentTidalRecordingWithoutAQueueNumberOverridesTheSkip() {
        finishSkipWithRecording("$tidal:TRACK::166")
        assertTrue(phone.songsAsked.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun losingTheQueueNumberForTheSameTidalRecordingStillLetsTheSkipFinish() {
        finishSkipWithRecording("$tidal:TRACK::155")
        assertEquals(listOf(tracks[1] to tidal), phone.songsAsked)
    }

    @Test
    fun losingBothTidalNumbersDuringTheLookupStillLetsTheSkipFinish() {
        finishSkipWithRecording(null)
        assertEquals(listOf(tracks[1] to tidal), phone.songsAsked)
    }

    private fun finishSkipWithRecording(recordingId: String?) {
        val lookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal()
        val first = tracks.first().copy(recordingId = "$tidal:TRACK::155")
        phone.inApp(tidal).value = AppPlays(first, 155)
        queue.skipping(phone).skipFrom(1)
        phone.inApp(tidal).value = AppPlays(first.copy(recordingId = recordingId), null)
        lookup.complete("https://tidal.com/browse/track/2")
    }

    @Test
    fun aRadioSongGettingItsNumberDuringTheLookupStillGivesWayToTheList() {
        val lookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal()
        tidalPlays("Song 1", 155)
        tidalPlays("Radio", null)
        phone.inApp(tidal).value = AppPlays(MusicMetadata("Radio", "Band"), 143, previousId = 155, playing = false, paused = false)
        lookup.complete("https://tidal.com/browse/track/2")
        assertEquals(listOf(tracks[1] to tidal), phone.songsAsked)
    }

    @Test
    fun aNewSelectionCancelsTheSkippedSongBeforeDispatch() {
        val delivery = CompletableDeferred<Unit>()
        val later = CompletableDeferred<String?>()
        var waiting = false
        val source = object : PlaybackSource by phone {
            override suspend fun playSong(song: MusicMetadata, app: String?, link: String?, mustStart: Boolean, orLastPlayed: Boolean): Boolean {
                if (song == tracks[1]) {
                    waiting = true
                    delivery.await()
                }
                return phone.playSong(song, app, link, mustStart, orLastPlayed)
            }
        }
        val queue = PlayQueue(source, { _, _ -> null }, { _, song ->
            if (song == tracks[3]) later.await() else null
        }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal(4)
        tidalPlays("Song 1", 155)
        queue.skipping(phone).skipFrom(1)
        assertTrue(waiting)
        scope.launch { queue.playFrom(1) }
        delivery.complete(Unit)
        later.complete("https://tidal.com/browse/track/4")
        assertEquals(listOf(tracks[3] to tidal), phone.songsAsked)
    }

    @Test
    fun aSkippedTidalSongFoundAfterTheListStopsDoesNotStart() {
        val lookup = CompletableDeferred<String?>()
        var looking = false
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> looking = true; lookup.await() }, file, scope, Dispatchers.Unconfined)
        val playback = queue.skipping(phone)
        queue.playingInTidal()
        tidalPlays("Song 1", 155)
        playback.skipFrom(1)
        assertTrue(looking)
        queue.stop()
        lookup.complete("https://tidal.com/browse/track/35986351")
        assertTrue(phone.songsAsked.isEmpty())
    }

    @Test
    fun skippingOnInAnAppThatTakesNoListAsksForTheNextSong() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "TIDAL", canSeek = true)
        queue.playingInTidal()
        tidalPlays("Song 1", 155)
        assertEquals(true, playback.canSkipOn(1))
        playback.skipFrom(1)
        assertEquals(listOf("Song 2"), phone.songsAsked.map { it.first.title })
        assertTrue(phone.skips.isEmpty())
    }

    private val spotify = MusicService.SPOTIFY.packageName

    /** Spotify plays [song], numbered [id] in its queue, which keeps nothing before the song playing. */
    private fun spotifyPlays(song: String, id: Long) {
        phone.inApp(spotify).value = AppPlays(MusicMetadata(song, "Band"), id, ended = false)
    }

    private fun spotifyPlayer() = Following(PlaybackClock(0, 0), "Spotify", canSeek = true, appPackage = spotify)

    @Test
    fun nextWhileSavingSpotifysNumberForTheFirstSongOpensOnlyTheSecond() {
        val queue = PlayQueue(phone, { _, _ -> null }, { _, song -> linkOf(song) }, file, scope, StandardTestDispatcher(time))
        scope.launch { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        time.runCurrent()
        phone.playing.value = spotifyPlayer().copy(canSkipNext = true)
        phone.sessionSongs[0] = tracks.first()
        spotifyPlays("Song 1", 3)
        // Let the player skip before the queue's write comes back.
        queue.skipping(phone).skip(tracks.first(), true, session = 0)
        time.runCurrent()
        assertEquals(emptyList<Boolean>(), phone.skips)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        // A late update for the first song mustn't count as hearing the second.
        spotifyPlays("Album", 4)
        time.runCurrent()
        assertEquals(1, phone.opened.size)
        spotifyPlays("Song 2", 5)
        time.runCurrent()
        spotifyPlays("Album", 6)
        time.runCurrent()
        assertEquals(spotify to linkOf(tracks[2]), phone.opened.last())
    }

    @Test
    fun onlyTheLiveSpotifyPlayerCanSkipTheListBeforeTheQueueHearsIt() {
        val queue = queue()
        val playback = queue.skipping(phone)
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks.first()
        playback.skip(tracks.first(), true, session = 99)
        playback.skip(tracks.first(), true, music, 0)
        phone.playsAd = spotify
        playback.skip(tracks.first(), true, session = 0)
        phone.playsAd = null
        phone.sessionSongs[0] = tracks[1]
        playback.skip(tracks.first(), true, session = 0)
        assertTrue(phone.skips.isEmpty())
        assertTrue(phone.opened.isEmpty())

        // The same song in another app, and a different song in Spotify, have their own controls.
        phone.playing.value = spotifyPlayer().copy(appPackage = music)
        assertEquals(false, playback.canSkipOn(1))
        phone.sessionSongs[0] = tracks.first()
        playback.skip(tracks.first(), true, session = 0)
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks[1]
        assertEquals(false, playback.canSkipOn(2))
        playback.skip(tracks[1], true, session = 0)
        assertEquals(listOf(true, true), phone.skips)
        assertTrue(phone.opened.isEmpty())

        phone.sessionSongs[0] = tracks.first()
        playback.skip(tracks.first(), true, session = 0)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertEquals(listOf(true, true), phone.skips)
    }

    @Test
    fun spotifysOwnControlsStillWorkOutsideTheListsNextSong() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks.first()
        playback.skip(tracks.first(), true, spotify, 0)
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        playback.skip(tracks.first(), false, spotify, 0)
        assertEquals(listOf(true, false), phone.skips)
        assertTrue(phone.opened.isEmpty())

        // Spotify itself offers no Next. Crosstune still has the second song.
        assertEquals(true, playback.canSkipOn(1))
        playback.skip(tracks.first(), true, spotify, 0)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        phone.sessionSongs[0] = tracks[1]
        assertEquals(false, playback.canSkipOn(2))
        playback.skip(tracks[1], true, spotify, 0)
        assertEquals(listOf(true, false, true), phone.skips)
    }

    @Test
    fun aPendingSpotifySkipCannotAdvanceAReplacementListOrRestartAStoppedOne() {
        val delayed = CoroutineScope(SupervisorJob() + StandardTestDispatcher(time))
        try {
            val queue = queue(scope = delayed)
            val playback = queue.skipping(phone)
            phone.playing.value = spotifyPlayer()
            phone.sessionSongs[0] = tracks.first()
            fun start() = runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
            start()
            playback.skip(tracks.first(), true, session = 0)
            start()
            time.runCurrent()
            assertTrue(phone.opened.isEmpty())
            playback.skip(tracks.first(), true, session = 0)
            queue.stop()
            time.runCurrent()
            assertTrue(phone.opened.isEmpty())
            assertTrue(phone.skips.isEmpty())
        } finally {
            delayed.cancel()
        }
    }

    @Test
    fun aLaterSpotifySongUsesTheSameSessionCheckEvenWhenTheNextLinkIsMissing() {
        val queue = queue()
        val playback = queue.skipping(phone)
        runBlocking { queue.play(tracks.take(4), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks.first()
        spotifyPlays("Song 1", 3)
        playback.skip(tracks.first(), true, session = 0)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertEquals(false, playback.canSkipOn(1))
        phone.sessionSongs[0] = tracks[1]
        spotifyPlays("Song 2", 4)
        missing += tracks[2]
        playback.skip(tracks[1], true, session = 0)
        assertEquals(listOf(spotify to linkOf(tracks[1]), spotify to linkOf(tracks[3])), phone.opened)
        assertTrue(phone.skips.isEmpty())
    }

    @Test
    fun aConsumedSpotifySkipCannotAdvanceAgainFromTheOldSong() {
        val queue = queue()
        val playback = queue.skipping(phone)
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks.first()
        spotifyPlays("Song 1", 3)
        playback.skip(tracks.first(), true, session = 0)
        // The lyrics' unbound control on the old song cannot take the list past song two.
        playback.skipFrom(1)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
    }

    @Test
    fun aMissingLinkReturnedAsTheSpotifyListStopsOrALateLinkAfterItsReplacedIsIgnored() {
        val errors = mutableListOf<Throwable>()
        val watched = CoroutineScope(scope.coroutineContext + CoroutineExceptionHandler { _, error -> errors += error })
        for (replace in listOf(false, true)) {
            lateinit var queue: PlayQueue
            val requested = mutableListOf<MusicMetadata>()
            queue = PlayQueue(phone, { _, _ -> null }, { _, song ->
                requested += song
                if (replace) {
                    val other = listOf(song, tracks.last())
                    runBlocking { queue.play(other, MusicService.SPOTIFY, spotify, 1, other.take(1)) }
                    linkOf(song)
                } else {
                    queue.stop()
                    null
                }
            }, file, watched, Dispatchers.Unconfined)
            runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
            phone.playing.value = spotifyPlayer()
            phone.sessionSongs[0] = tracks.first()
            queue.skipping(phone).skip(tracks.first(), true, session = 0)
            assertEquals(listOf(tracks[1]), requested)
            assertEquals(emptyList<Throwable>(), errors)
            assertTrue(phone.opened.isEmpty())
            assertEquals(replace, file.exists())
            queue.stop()
        }
    }

    @Test
    fun aNewSongDuringTheSpotifySkipLookupIsLeftAlone() {
        val first = AppPlays(tracks.first(), 3, session = 0)
        for (changed in listOf(
            first.copy(song = MusicMetadata("My pick", "Band"), queueId = 27),
            first.copy(song = MusicMetadata("Other radio", "Band"), queueId = 200, previousId = 199),
            first.copy(song = MusicMetadata("Earlier", "Band"), queueId = 2),
            first.copy(playing = false, paused = true),
            first.copy(session = 1),
            null
        )) {
            val lookup = CompletableDeferred<String?>()
            val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
            phone.inApp(spotify).value = null
            runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
            phone.playing.value = spotifyPlayer()
            phone.sessionSongs[0] = tracks.first()
            phone.inApp(spotify).value = first
            queue.skipping(phone).skip(tracks.first(), true, session = 0)
            changed?.song?.let { phone.sessionSongs[0] = it }
            phone.inApp(spotify).value = changed
            lookup.complete(linkOf(tracks[1]))
            assertTrue(phone.opened.isEmpty())
            assertFalse(file.exists())
            assertTrue(phone.skips.isEmpty())
        }
    }

    @Test
    fun aDoubleTapDuringSpotifysSkipLookupDoesNotSkipSpotifyOrJumpPastADuplicate() {
        val lookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> lookup.await() }, file, scope, Dispatchers.Unconfined)
        val playback = queue.skipping(phone)
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks.first()
        spotifyPlays("Song 1", 3)
        playback.skip(tracks.first(), true, session = 0)
        playback.skip(tracks.first(), true, session = 0)
        playback.skip(tracks.first(), true)
        assertTrue(phone.skips.isEmpty())
        lookup.complete(linkOf(tracks[1]))
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertTrue(phone.skips.isEmpty())

        // Consecutive duplicates: a second tap during the lookup must not skip past the duplicate.
        phone.opened.clear()
        val duplicateLookup = CompletableDeferred<String?>()
        var lookups = 0
        val duplicates = listOf(tracks[0], tracks[0], tracks[1])
        val duplicateQueue = PlayQueue(phone, { _, _ -> null }, { _, song ->
            if (++lookups == 1) duplicateLookup.await() else linkOf(song)
        }, file, scope, Dispatchers.Unconfined)
        val duplicatePlayback = duplicateQueue.skipping(phone)
        runBlocking { duplicateQueue.play(duplicates, MusicService.SPOTIFY, spotify, 1, duplicates.take(1)) }
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 3)
        duplicatePlayback.skip(tracks[0], true, session = 0)
        duplicatePlayback.skip(tracks[0], true, session = 0)
        duplicateLookup.complete(linkOf(tracks[0]))
        assertEquals(listOf(spotify to linkOf(tracks[0])), phone.opened)
        assertTrue(phone.skips.isEmpty())
    }

    @Test
    fun spotifyAdvancingToItsAlbumOrAnAdDuringASkipLookupStillOpensTheNextSong() {
        val albumLookup = CompletableDeferred<String?>()
        val queue = PlayQueue(phone, { _, _ -> null }, { _, _ -> albumLookup.await() }, file, scope, Dispatchers.Unconfined)
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 3)
        queue.skipping(phone).skip(tracks[0], true, session = 0)
        phone.sessionSongs[0] = MusicMetadata("Album", "Band")
        spotifyPlays("Album", 4)
        albumLookup.complete(linkOf(tracks[1]))
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertTrue(file.exists())

        // Entering an ad while a missing track is skipped still opens the track after it.
        phone.opened.clear()
        val missingLookup = CompletableDeferred<String?>()
        val nextLookup = CompletableDeferred<String?>()
        val adQueue = PlayQueue(phone, { _, _ -> null }, { _, song ->
            if (song == tracks[1]) missingLookup.await() else nextLookup.await()
        }, file, scope, Dispatchers.Unconfined)
        runBlocking { adQueue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 3)
        adQueue.skipping(phone).skip(tracks[0], true, session = 0)
        phone.playsAd = spotify
        missingLookup.complete(null)
        nextLookup.complete(linkOf(tracks[2]))
        phone.playsAd = null
        assertEquals(listOf(spotify to linkOf(tracks[2])), phone.opened)
        assertTrue(file.exists())
    }

    @Test
    fun spotifysPlaysStreamKeepsDrainingDuringASkipLookupWithoutCorruptingDuplicates() {
        val collected = mutableListOf<AppPlays?>()
        val observed = object : PlaybackSource by phone {
            override fun plays(app: String) = phone.plays(app).onEach { collected += it }
        }
        val lookup = CompletableDeferred<String?>()
        val duplicates = listOf(tracks[0], tracks[0], tracks[1])
        val queue = PlayQueue(observed, { _, _ -> null }, { _, song ->
            if (song == tracks[0]) lookup.await() else linkOf(song)
        }, file, scope, Dispatchers.Unconfined)
        runBlocking { queue.play(duplicates, MusicService.SPOTIFY, spotify, 1, duplicates.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 3)
        queue.skipping(observed).skip(tracks[0], true, session = 0)
        val before = collected.size
        // A stale update for the first copy must drain while linkOf waits, without marking the duplicate heard.
        phone.inApp(spotify).value = AppPlays(tracks[0], 3, playing = false, paused = false)
        assertTrue(collected.size > before)
        lookup.complete(linkOf(tracks[0]))
        assertEquals(listOf(spotify to linkOf(tracks[0])), phone.opened)
        spotifyPlays("Album", 4)
        assertEquals(1, phone.opened.size)
        spotifyPlays("Song 1", 5)
        spotifyPlays("Album", 6)
        assertEquals(listOf(spotify to linkOf(tracks[0]), spotify to linkOf(tracks[1])), phone.opened)

        // A replacement list started while linkOf is still suspended hears Spotify right away.
        phone.opened.clear()
        val blockedLookup = CompletableDeferred<String?>()
        val unblocked = PlayQueue(phone, { _, _ -> null }, { _, song ->
            if (song == tracks[1]) blockedLookup.await() else linkOf(song)
        }, file, scope, Dispatchers.Unconfined)
        runBlocking { unblocked.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 7)
        unblocked.skipping(phone).skip(tracks[0], true, session = 0)
        runBlocking { unblocked.play(tracks.subList(2, 4), MusicService.SPOTIFY, spotify, 1, tracks.subList(2, 3)) }
        spotifyPlays("Song 3", 8)
        spotifyPlays("Album", 9)
        assertEquals(listOf(spotify to linkOf(tracks[3])), phone.opened)
        blockedLookup.complete(linkOf(tracks[1]))
        assertEquals(listOf(spotify to linkOf(tracks[3])), phone.opened)
    }

    @Test
    fun anUnboundLyricsSkipAdvancesSpotifysListWhenSpotifyPlaysTheSong() {
        val queue = queue()
        val playback = queue.skipping(phone)
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks[0]
        assertEquals(true, playback.canSkipOn(1))
        playback.skip(tracks[0], true)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertTrue(phone.skips.isEmpty())

        // If another app is actively playing the song while Spotify is paused on it, an unbound skip goes to that app.
        phone.opened.clear()
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer().copy(clock = PlaybackClock(0, 0, playing = false))
        phone.appPlaying[music] = MutableStateFlow(Following(PlaybackClock(0, 0, playing = true), "YouTube Music", canSeek = true, appPackage = music))
        phone.sessionSongs[0] = tracks[0]
        phone.sessionSongs[1] = tracks[0]
        playback.skip(tracks[0], true)
        assertEquals(listOf(true), phone.skips)
        assertTrue(phone.opened.isEmpty())

        // Once only paused Spotify holds the song, an unbound skip advances the Spotify list.
        phone.appPlaying.clear()
        playback.skip(tracks[0], true)
        assertEquals(listOf(spotify to linkOf(tracks[1])), phone.opened)
        assertEquals(listOf(true), phone.skips)
    }

    @Test
    fun nextOnAnUnnamedSessionForwardsWhileASpotifyListIsActive() {
        val queue = queue()
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer().copy(clock = PlaybackClock(0, 0, playing = false))
        val radio = MusicMetadata("", "", unnamed = true)
        queue.skipping(phone).skip(radio, true, app = "com.radio.app", session = 9)
        assertEquals(listOf(true), phone.skips)
        assertTrue(phone.opened.isEmpty())
    }

    @Test
    fun aSpotifySongReportedBeforeOpenSongReturnsStillAdvancesToTheFollowingSong() {
        val source = object : PlaybackSource by phone {
            override fun openSong(app: String, link: String): Boolean {
                val ok = phone.openSong(app, link)
                if (link == linkOf(tracks[1])) spotifyPlays("Song 2", 4)
                return ok
            }
        }
        val queue = PlayQueue(source, { _, _ -> null }, { _, song -> linkOf(song) }, file, scope, Dispatchers.Unconfined)
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        phone.playing.value = spotifyPlayer()
        phone.sessionSongs[0] = tracks[0]
        spotifyPlays("Song 1", 3)
        queue.skipping(source).skip(tracks[0], true, session = 0)
        spotifyPlays("Album", 5)
        assertEquals(listOf(spotify to linkOf(tracks[1]), spotify to linkOf(tracks[2])), phone.opened)
    }

    @Test
    fun aTidalSongReportedBeforePlaySongReturnsStillAdvancesToTheFollowingSong() {
        val source = object : PlaybackSource by phone {
            override suspend fun playSong(song: MusicMetadata, app: String?, link: String?, mustStart: Boolean, orLastPlayed: Boolean): Boolean {
                val ok = phone.playSong(song, app, link, mustStart, orLastPlayed)
                if (song == tracks[1]) tidalPlays("Song 2", 156)
                return ok
            }
        }
        val queue = PlayQueue(source, { _, _ -> null }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        queue.playingInTidal(3)
        tidalPlays("Song 1", 155)
        queue.skipping(source).skipFrom(1)
        tidalPlays("Radio", 143, after = 156)
        assertEquals(listOf(tracks[1] to tidal, tracks[2] to tidal), phone.songsAsked)
    }

    @Test
    fun anAppThatPlaysNoSongAskedForIsOpenedOnEachSongsOwnLink() {
        missing += tracks[1]
        spotifyPlays("Before", 2)
        val queue = queue(scope = timed())
        runBlocking { queue.play(tracks.take(4), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        assertTrue(phone.opened.isEmpty())
        // On to what Spotify numbers next, the album's next song: the list's next found there opens
        // on its own link, one not found left out, and Crosstune's back over it once it plays it.
        spotifyPlays("Album", 4)
        assertEquals(listOf(spotify to "https://open.spotify.com/track/Song 3"), phone.opened)
        assertEquals(0, phone.cameBack)
        spotifyPlays("Song 3", 5)
        playsOn()
        assertEquals(1, phone.cameBack)
        spotifyPlays("Album", 6)
        spotifyPlays("Song 4", 7)
        assertTrue(phone.songsAsked.isEmpty())
        // The last has nothing after it: done, and nothing kept.
        spotifyPlays("Album", 8)
        assertEquals(2, phone.opened.size)
        assertFalse(file.exists())
        // Where it can't be opened, it stops.
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 9)
        phone.opens = false
        missing.clear()
        spotifyPlays("Album", 10)
        assertFalse(file.exists())
    }

    @Test
    fun withThePhoneLockedSpotifyIsPausedAtAListSongsEndAndPlaysTheNextOnceUnlocked() {
        spotifyPlays("Before", 2)
        val queue = queue(scope = timed())
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        phone.unlocked = false
        // Locked, Spotify keeps the next song's link until it's unlocked, so the album it goes on to is paused.
        spotifyPlays("Album", 4)
        assertEquals(listOf(spotify to "https://open.spotify.com/track/Song 2"), phone.opened)
        assertEquals(listOf(false), phone.plays)
        // Unlocked, it plays the link, and the list goes on as with the phone in use, nothing paused.
        phone.unlocked = true
        spotifyPlays("Song 2", 5)
        spotifyPlays("Album", 6)
        assertEquals("https://open.spotify.com/track/Song 3", phone.opened.last().second)
        assertEquals(listOf(false), phone.plays)
        assertEquals(0, phone.cameBack)
        spotifyPlays("Song 3", 7)
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    fun setToWithNothingToUnlockTheScreenWakesForSpotifyToPlayTheNextSongAtOnce() {
        spotifyPlays("Before", 2)
        val queue = queue(wakes = true)
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        phone.unlocked = false
        phone.lockless = true
        // The screen's woken as the link opens, so Spotify plays it: nothing paused, nothing waits.
        spotifyPlays("Album", 4)
        assertEquals(1, phone.woken)
        assertEquals(listOf(spotify to "https://open.spotify.com/track/Song 2"), phone.opened)
        assertEquals(emptyList<Boolean>(), phone.plays)
        // Nobody's using the phone, so Crosstune doesn't come back over Spotify.
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
        // With a PIN, the screen on would only show the lock, so the list waits paused as without the setting.
        phone.lockless = false
        spotifyPlays("Album", 6)
        assertEquals(1, phone.woken)
        assertEquals(listOf(false), phone.plays)
    }

    @Test
    fun theDefaultQueueDoesNotWakeTheScreenForSpotify() {
        val queue = PlayQueue(phone, { _, _ -> null }, { _, song -> linkOf(song) }, file, scope, Dispatchers.Unconfined)
        runBlocking { queue.play(tracks.take(2), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        phone.unlocked = false
        phone.lockless = true
        spotifyPlays("Album", 4)
        assertEquals(0, phone.woken)
        assertEquals(listOf(spotify to "https://open.spotify.com/track/Song 2"), phone.opened)
        assertEquals(listOf(false), phone.plays)
    }

    @Test
    fun theDefaultQueueLetsTheTvAppStandInForYouTubeMusic() {
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube", canSeek = true, appPackage = "com.google.android.youtube.tv")
        val queue = queue()
        runBlocking { queue.play(tracks.take(3), MusicService.YOUTUBE_MUSIC, music, 1, tracks.take(1), "Live set") }
        val followed = runBlocking { queue.skipping(phone).follow(tracks.first()).first() }
        assertEquals("Live set", followed?.from)
        assertEquals(listOf("Song 2", "Song 3"), followed?.upNext?.map(Queued::title))
    }

    @Test
    fun aSongSpotifyNamesBeforeItNumbersItIsKnownByItsOwnNumber() {
        spotifyPlays("Before", 2)
        val queue = queue()
        runBlocking { queue.play(tracks.take(3), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        spotifyPlays("Album", 4)
        // As it loads the song opened, Spotify names it a moment before it numbers it, by the number
        // of the one before.
        spotifyPlays("Song 2", 4)
        spotifyPlays("Song 2", 5)
        spotifyPlays("Album", 6)
        assertEquals("https://open.spotify.com/track/Song 3", phone.opened.last().second)
    }

    /** A list in Spotify of [count] songs, on its second, which Spotify was just opened on: its first played, then its album. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun spotifyOnSecond(count: Int = 4, source: PlaybackSource = phone): PlayQueue {
        spotifyPlays("Before", 2)
        val queue = queue(scope = timed(), source = source)
        runBlocking { queue.play(tracks.take(count), MusicService.SPOTIFY, spotify, 1, tracks.take(1)) }
        spotifyPlays("Song 1", 3)
        spotifyPlays("Album", 4)
        assertEquals(listOf(spotify to "https://open.spotify.com/track/Song 2"), phone.opened)
        return queue
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun theHoldForALaterSongCountsPlaybackOnBothSidesOfTheAdWait() {
        spotifyOnSecond()
        time.advanceTimeBy(11_900)
        phone.playsAd = spotify
        time.advanceTimeBy(300)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        // At 13 s, 800 ms of the song have already played. It needs just 200 ms more.
        time.advanceTimeBy(1_000)
        assertEquals(0, phone.cameBack)
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aPauseAfterResumingALaterSongCountsFromWhenItResumedBeforeTheAdWait() {
        spotifyOnSecond()
        time.advanceTimeBy(11_900)
        phone.playsAd = spotify
        time.advanceTimeBy(300)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        val paused = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        time.advanceTimeBy(550)
        phone.inApp(spotify).value = paused
        time.advanceTimeBy(50)
        spotifyPlays("Song 2", 5)
        // At 13.35 s the song has played for 550 ms since the pause, though only 350 ms in this wait.
        time.advanceTimeBy(550)
        phone.inApp(spotify).value = paused
        time.advanceTimeBy(450)
        assertEquals(0, phone.cameBack)
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSongOfAListInSpotifyIsWaitedForThroughTheAdsBeforeIt() {
        spotifyOnSecond()
        // The free plan plays two ads first, marked as such, with a moment between them that says
        // nothing: together far longer than a song takes to start, as the phone logged.
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        phone.playsAd = null
        time.advanceTimeBy(1_000)
        phone.playsAd = spotify
        time.advanceTimeBy(27_000)
        assertEquals(0, phone.cameBack)
        // Then the song: Crosstune's back over it, and the ads were nothing in the list, which goes on in order.
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(1, phone.cameBack)
        spotifyPlays("Album", 6)
        assertEquals(listOf("Song 2", "Song 3"), phone.opened.map { it.second.substringAfterLast('/') })
        spotifyPlays("Song 3", 7)
        playsOn()
        assertEquals(2, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSongSpotifyNamesBeforeTheAdsItPlaysFirstIsWaitedForUntilItPlays() {
        spotifyOnSecond()
        // As it loads the song, Spotify names it before the ad comes, as the phone logged: named, not playing. A slow load
        // keeps it so for longer than a song has to play on to be taken.
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, ended = false, playing = false)
        time.advanceTimeBy(SONG_HELD_MS + 1)
        assertEquals(0, phone.cameBack)
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        phone.playsAd = null
        assertEquals(0, phone.cameBack)
        // Crosstune's back once it plays it.
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSongStartedAsItsLoadTimeEndsIsStillPlayedOnToBeComeBackTo() {
        spotifyOnSecond()
        // No ad, a slow start: Spotify plays the song half a second before a song should have started, and Crosstune's back
        // once it's played on, after that time.
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS - 500)
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(SONG_HELD_MS - 1)
        assertEquals(0, phone.cameBack)
        time.advanceTimeBy(1)
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSongPausedJustAfterItStartsIsStillComeBackTo() {
        spotifyOnSecond()
        // It plays, and half a second on it's paused, by the user or a call: still the song, with no ad.
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(500)
        time.runCurrent()
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, ended = false, playing = false)
        time.advanceTimeBy(SONG_HELD_MS - 501)
        assertEquals(0, phone.cameBack)
        time.advanceTimeBy(1)
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun anAdsPlayingStateSaidUnderTheSongsNameBeforeItsMarkIsntTheSong() {
        spotifyOnSecond()
        // As the phone logged: Spotify names the song as it loads it, says the ad's playing under that name, and marks
        // the ad 0.27 s later.
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, ended = false, playing = false)
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(270)
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        assertEquals(0, phone.cameBack)
        // Crosstune's back once the song plays on after the ad.
        phone.playsAd = null
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aSpotifyAdBeforeALaterSongPausedBeforeItsMarkCannotFinishTheHold() {
        spotifyOnSecond()
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(200)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        playsOn()
        assertEquals(0, phone.cameBack)

        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(270)
        phone.playsAd = spotify
        playsOn()
        assertEquals(0, phone.cameBack)
        phone.playsAd = null
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSpotifySongPausedInItsFirstHalfSecondAfterAnAdIsLeftOnceTheFirstWindowEnds() {
        spotifyOnSecond()
        phone.playsAd = spotify
        time.advanceTimeBy(3_000)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(200)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        time.advanceTimeBy(START_SONG_MS)
        // The ad's over and the song was paused by the user: the wait ended with its first window, as with no ad.
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun anAdMarkedAfterALaterSpotifySongsEarlyPauseIsStillWaitedOut() {
        spotifyOnSecond()
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(200)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        time.advanceTimeBy(500)
        // Played again, Spotify marks the ad first, and the ad runs 30 s.
        phone.playsAd = spotify
        time.advanceTimeBy(30_000)
        assertEquals(0, phone.cameBack)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSpotifySongPausedAfterHalfASecondAcrossTheFirstWindowIsStillComeBackTo() {
        spotifyOnSecond()
        phone.playsAd = spotify
        time.advanceTimeBy(12_500)
        phone.playsAd = null
        time.advanceTimeBy(100)
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(600)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        playsOn()
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSpotifySongPausedAcrossTheFirstWindowStillNeedsHalfASecondWhenItPlaysAgain() {
        spotifyOnSecond()
        phone.playsAd = spotify
        time.advanceTimeBy(12_200)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(600)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        // Crosses the 13 s first window while paused, then plays only 200 ms before pausing again.
        time.advanceTimeBy(12_200)
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(200)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        playsOn()
        time.runCurrent()
        assertEquals(0, phone.cameBack)
        spotifyPlays("Song 2", 5)
        playsOn()
        time.runCurrent()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLaterSpotifySongPausedInItsFirstHalfSecondWithNoAdIsLeftOnceTheFirstWindowEnds() {
        spotifyOnSecond()
        spotifyPlays("Song 2", 5)
        time.advanceTimeBy(200)
        phone.inApp(spotify).value = AppPlays(MusicMetadata("Song 2", "Band"), 5, playing = false)
        time.advanceTimeBy(14_000)
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun openingRecentAppsDuringAdsSkipsThatReturnAndTheListStillPlaysOn() {
        val media = MediaSessionPlayback(app)
        spotifyOnSecond(source = object : PlaybackSource by phone {
            override fun lockCount() = media.lockCount()
        })
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        app.sendBroadcast(Intent(FloatingLyricsService.CLOSE_SYSTEM_DIALOGS).putExtra("reason", "recentapps"))
        shadowOf(Looper.getMainLooper()).idle()
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
        spotifyPlays("Album", 6)
        assertEquals(listOf("Song 2", "Song 3"), phone.opened.map { it.second.substringAfterLast('/') })
        spotifyPlays("Song 3", 7)
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aPhoneLockedDuringTheAdsBeforeALaterSongIsntComeBackTo() {
        spotifyOnSecond()
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        phone.unlocked = false
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aLockAndUnlockDuringTheAdsBeforeALaterSongBringsNothingBack() {
        spotifyOnSecond()
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        phone.unlocked = false
        phone.unlocked = true
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aSongThatNeverComesEndsTheWaitForItWithOrWithoutAds() {
        spotifyOnSecond()
        // Nothing played meanwhile: given up on 13 s after the open, so a song that starts just after 12 s can't play on in
        // time to be taken for it.
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1)
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
        // After ads, given up on 313 s after the open, once even two of the longest would be over.
        spotifyPlays("Album", 6)
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + MainViewModel.ADS_MS + 1)
        phone.playsAd = null
        spotifyPlays("Song 3", 7)
        playsOn()
        assertEquals(0, phone.cameBack)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aWaitForASongTheListNoLongerPlaysEndsWithIt() {
        val queue = spotifyOnSecond(count = 5)
        phone.playsAd = spotify
        time.advanceTimeBy(MainViewModel.LOAD_SONG_MS + 1_000)
        // A later song picked during the ad opens at once, and only that one is come back for.
        runBlocking { queue.playFrom(1) }
        assertEquals("https://open.spotify.com/track/Song 4", phone.opened.last().second)
        phone.playsAd = null
        spotifyPlays("Song 2", 5)
        playsOn()
        assertEquals(0, phone.cameBack)
        spotifyPlays("Song 4", 6)
        playsOn()
        assertEquals(1, phone.cameBack)
        // Stopped during an ad, nothing's come back for.
        spotifyPlays("Album", 7)
        phone.playsAd = spotify
        queue.stop()
        phone.playsAd = null
        spotifyPlays("Song 5", 8)
        playsOn()
        assertEquals(1, phone.cameBack)
    }

    /** Whether the app playing [number] can skip on from it, as Crosstune shows. */
    private fun PlaybackSource.canSkipOn(number: Int) = runBlocking { follow(MusicMetadata("Song $number", "Band")).first() }?.canSkipNext

    private fun PlaybackSource.skipFrom(number: Int, next: Boolean = true) = skip(MusicMetadata("Song $number", "Band"), next)

    @Test
    fun afterStoppingTheLastSongUsesTheAppsOwnSkipAgain() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        runBlocking { queue.play(tracks.take(3), MusicService.YOUTUBE_MUSIC, music, 1, tracks.take(1)) }
        plays(1, 100)
        assertEquals(true, playback.canSkipOn(1))

        queue.stop()

        assertEquals(false, playback.canSkipOn(1))
        playback.skipFrom(1)
        assertEquals(listOf(true), phone.skips)
        assertTrue(phone.listsAsked.isEmpty())
    }

    @Test
    fun skippingOnFromAPartsLastSongPlaysTheNextPartAtOnce() {
        val queue = queue()
        val playback = queue.skipping(phone)
        // As YouTube at a list's last video, which it can't skip on from.
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.playing()
        for (number in 1..49) plays(number, 99L + number)
        assertEquals(false, playback.canSkipOn(49))
        playback.skipFrom(49)
        assertEquals(listOf(true), phone.skips)
        plays(50, 149)
        assertEquals(true, playback.canSkipOn(50))
        // Another song isn't the one ending the part.
        assertEquals(false, playback.canSkipOn(12))
        // Back stays the app's.
        playback.skipFrom(50, next = false)
        assertEquals(listOf(true, false), phone.skips)
        playback.skipFrom(50)
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 51&list=TL"), phone.listsAsked)
        assertEquals(listOf(true, false), phone.skips)
        // Asked again before the next part plays, the app skips on as it would.
        playback.skipFrom(50)
        assertEquals(listOf(true, false, true), phone.skips)
        assertEquals(1, phone.listsAsked.size)
        // With nothing playing, there's nothing to show.
        phone.playing.value = null
        assertNull(playback.canSkipOn(50))
    }

    @Test
    fun aStaleSessionCannotAdvanceTheNextPart() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.playing()
        for (number in 1..50) plays(number, 99L + number)
        val last = MusicMetadata("Song 50", "Band")
        phone.sessionSongs[0] = last
        playback.skip(last, true, music, 99)
        assertTrue(phone.listsAsked.isEmpty())
        playback.skip(last, true, music, 0)
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=Song 51&list=TL"), phone.listsAsked)
    }

    @Test
    fun aPartPlayedBackAndOnAgainEndsOnItsLastSong() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.playing()
        for (number in 1..50) plays(number, 99L + number)
        plays(49, 148)
        assertEquals(false, playback.canSkipOn(49))
        plays(50, 149)
        assertEquals(true, playback.canSkipOn(50))
    }

    @Test
    fun shuffledThePartEndsOnTheLastOfItsSongsToPlay() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.playing()
        // YouTube Music keeps its numbers for the songs, and plays them out of order.
        plays(50, 149)
        assertEquals(false, playback.canSkipOn(50))
        for (number in 1..48) plays(number, 99L + number)
        plays(49, 148)
        assertEquals(true, playback.canSkipOn(49))
        playback.skipFrom(49)
        assertEquals(1, phone.listsAsked.size)
        assertTrue(phone.skips.isEmpty())
    }

    @Test
    fun theLastPartOrOneJumpedToTheEndOfSkipsOnAsTheAppWould() {
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        // Jumped to its last song, the rest of the part wasn't played, and may still be.
        queue.playing()
        plays(1, 100)
        plays(50, 149)
        assertEquals(false, playback.canSkipOn(50))
        playback.skipFrom(50)
        assertEquals(listOf(true), phone.skips)
        // The list's last part has nothing after it.
        val sixty = tracks.take(60)
        runBlocking { queue.play(sixty, MusicService.YOUTUBE_MUSIC, music, 50, sixty.take(50)) }
        for (number in 1..50) plays(number, 199L + number)
        plays("Radio", 250)
        assertEquals(1, phone.listsAsked.size)
        for (number in 51..60) plays(number, 249L + number)
        assertEquals(false, playback.canSkipOn(60))
        playback.skipFrom(60)
        assertEquals(listOf(true, true), phone.skips)
        // Stopped, it's the app's alone.
        queue.stop()
        assertEquals(false, playback.canSkipOn(60))
    }

    @Test
    fun aSongTheListHoldsTwiceEndsOnlyThePartItEnds() {
        // The song ending the first part comes again in the middle of the next.
        val twice = tracks.take(100).mapIndexed { index, song -> if (index == 74) tracks[49] else song }
        val queue = queue()
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        runBlocking { queue.play(twice, MusicService.YOUTUBE_MUSIC, music, 50, twice.take(50)) }
        for (number in 1..50) plays(number, 99L + number)
        assertEquals(true, playback.canSkipOn(50))
        // YouTube Music plays it to its end, and the next part plays.
        plays(50, 149, ended = true)
        assertEquals(1, phone.listsAsked.size)
        for (number in 51..74) plays(number, 149L + number)
        plays(50, 224)
        assertEquals(false, playback.canSkipOn(50))
    }

    @Test
    fun skippedOnWhileTheAppMovesOnTooTheNextPartPlaysOnce() {
        val lookup = CompletableDeferred<YouTubeQueue?>()
        val queue = PlayQueue(phone, { _, _ -> lookup.await() }, { _, _ -> null }, file, scope, Dispatchers.Unconfined)
        val playback = queue.skipping(phone)
        phone.playing.value = Following(PlaybackClock(0, 0), "YouTube Music", canSeek = true, appPackage = music)
        queue.playing()
        for (number in 1..50) plays(number, 99L + number)
        playback.skipFrom(50)
        // The next part, still being looked up, as YouTube Music plays on from the last song.
        plays("Radio", 150)
        lookup.complete(YouTubeQueue("https://music.youtube.com/watch?v=next&list=TL", tracks.subList(50, 100)))
        assertEquals(listOf(music to "https://music.youtube.com/watch?v=next&list=TL"), phone.listsAsked)
    }

    @Test
    fun keptNowhereItStillPlaysOn() {
        // Where it's kept can't be written, as its folder is a file.
        val folder = File(app.cacheDir, "not a folder").apply { writeText("") }
        queue(File(folder, "play_queue.json")).playing()
        plays(1, 100)
        plays(50, 149)
        plays("Radio", 150)
        assertEquals(1, phone.listsAsked.size)
    }
}

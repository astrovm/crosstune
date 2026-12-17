package com.astrovm.crosstune

import android.app.Application
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.PlaybackInfoBuilder

/**
 * What a session update costs: the calls into Android's session service that reading it takes, with the followers of
 * what plays the app has at once. Spotify says about 6 updates in 30 s while a song plays on, and dozens at once as it
 * skips, which the followers read once, on the main thread's next turn (Issue #1370).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [CountedReads.Controller::class, CountedReads.Sessions::class, CountedReads.Metadata::class, CountedReads.Audio::class, CoverBitmap::class])
class SessionReadsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    private val collecting = mutableListOf<Job>()
    private val song = MusicMetadata("Blinding Lights", "The Weeknd")

    /** The screen's, the play queue's and the sleep timer's, as the app makes one for each. */
    private val playbacks = List(3) { MediaSessionPlayback(app, now = { NOW }) }

    @Before
    fun allowed() {
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", ComponentName(app, NowPlayingListener::class.java).flattenToString())
        shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(true)
    }

    @After
    fun tearDown() {
        CoverBitmap.before = Runnable { }
        CountedReads.beforeCallback = java.util.function.Consumer { }
        collecting.forEach(Job::cancel)
        playbacks.forEach(MediaSessionPlayback::close)
        idle()
        CountedReads.Sessions.reset()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        NotificationManagerCompat.getEnabledListenerPackages(app)
    }

    private fun player(packageName: String, label: String, title: String, state: Int, cover: Int? = null): MediaController {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                this.packageName = packageName
                applicationInfo = ApplicationInfo().apply { this.packageName = packageName; nonLocalizedLabel = label }
            }
        )
        val controller = MediaController(app, MediaSession(app, packageName).sessionToken)
        shadowOf(controller).setPackageName(packageName)
        shadowOf(controller).setMetadata(metadata(title, cover))
        shadowOf(controller).setPlaybackState(state(state, 42_000))
        return controller
    }

    private fun metadata(title: String, cover: Int?) = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Weeknd")
        .putString(MediaMetadata.METADATA_KEY_ALBUM, "After Hours")
        .apply { if (cover != null) putBitmap(MediaMetadata.METADATA_KEY_ART, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(cover) }) }
        .build()

    private fun state(state: Int, position: Long, at: Long = PLAYED_AT) =
        PlaybackState.Builder().setState(state, position, 1f, at).setActions(PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT).build()

    private fun <T> collect(flow: kotlinx.coroutines.flow.Flow<T>): MutableList<T> {
        val seen = java.util.concurrent.CopyOnWriteArrayList<T>()
        collecting += CoroutineScope(Dispatchers.Unconfined).launch { flow.collect { seen += it } }
        return seen
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * Spotify playing with its own cover, YouTube Music paused, and the app's followers of them all at once, after
     * [first], which is told of Spotify before them.
     */
    private fun followingSpotify(first: MediaController.Callback? = null): Followers {
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING, cover = Color.RED)
        val youtube = player("com.google.android.apps.youtube.music", "YouTube Music", "Save Your Tears", PlaybackState.STATE_PAUSED)
        shadowOf(sessions).addController(spotify)
        first?.let { SharedSessions.of(app).listen(spotify, it) }
        shadowOf(sessions).addController(youtube)
        val (screen, queue, timer) = playbacks
        val followers = Followers(
            spotify,
            home = collect(screen.nowPlayingUpdates()),
            unnamed = collect(screen.unnamedUpdates()),
            followed = collect(screen.follow(song)),
            plays = collect(screen.plays(SPOTIFY)),
        )
        collect(queue.plays(SPOTIFY))
        collect(queue.follow(song))
        collect(timer.follow(song))
        idle()
        // Its cover saved, as it's soon after it starts.
        val end = System.nanoTime() + 5_000_000_000L
        while (followers.home.lastOrNull()?.metadata?.artworkUrl == null && System.nanoTime() < end) {
            Thread.sleep(5)
            idle()
        }
        assertTrue("Spotify's cover wasn't saved: ${followers.home.lastOrNull()}", followers.home.lastOrNull()?.metadata?.artworkUrl != null)
        return followers
    }

    private class Followers(
        val spotify: MediaController,
        val home: List<Heard.Song?>,
        val unnamed: List<Unnamed?>,
        val followed: List<Following?>,
        val plays: List<AppPlays?>,
    )

    @Test
    fun whereSpotifyIsIsReadOnceForAllTheFollowersAndItsCoverNotAtAll() {
        val followers = followingSpotify()
        CountedReads.reset()
        val moved = state(PlaybackState.STATE_PLAYING, 42_250)
        shadowOf(followers.spotify).setPlaybackState(moved)
        shadowOf(followers.spotify).executeOnPlaybackStateChanged(moved)
        idle()
        val counts = CountedReads.counts()
        println("A state update: $counts")
        // The followers still see where it is now.
        assertEquals(42_250L, followers.followed.last()?.clock?.positionMs)
        assertTrue(counts, CountedReads.active.get() <= 1)
        assertTrue(counts, CountedReads.metadata.get() <= 2)
        assertTrue(counts, CountedReads.states.get() <= 2)
        assertTrue(counts, CountedReads.routes.get() <= 2)
        assertEquals(counts, 0, CountedReads.pictures.get())
    }

    @Test
    fun atTheQueueDeadlineAllSevenFollowersReadTheSessionsOnce() {
        val followers = followingSpotify()
        fun report(id: Long, position: Long) {
            val now = PlaybackState.Builder(state(PlaybackState.STATE_PLAYING, position, NOW)).setActiveQueueItemId(id).build()
            shadowOf(followers.spotify).setPlaybackState(now)
            shadowOf(followers.spotify).executeOnPlaybackStateChanged(now)
            idle()
        }
        report(10, 42_250)
        report(11, 1_200)
        // Wait for a title that never arrives. Until the deadline, the old title keeps its old clock.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499))
        assertEquals(42_250L, followers.followed.last()?.clock?.positionMs)
        CountedReads.reset()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(1_200L, followers.followed.last()?.clock?.positionMs)
        val counts = CountedReads.counts()
        println("A queue deadline: $counts")
        assertTrue(counts, CountedReads.active.get() <= 1)
        assertTrue(counts, CountedReads.metadata.get() <= 2)
        assertTrue(counts, CountedReads.states.get() <= 2)
        assertTrue(counts, CountedReads.routes.get() <= 2)
    }

    @Test
    fun aBurstOfWhatAnAppSaysIsReadOnceForAllTheFollowers() {
        val followers = followingSpotify()
        val audio = app.getSystemService(AudioManager::class.java)
        val heard = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        CountedReads.reset()
        // As Spotify skips a song: what it says, many times at once, each waiting on the main thread to be told, as
        // Android's threads put it there. Robolectric does too: a session tells its callbacks through their handler.
        val main = Handler(Looper.getMainLooper())
        val next = metadata("Save Your Tears", cover = null)
        repeat(BURST) { at ->
            val said = state(if (at == BURST - 1) PlaybackState.STATE_PLAYING else PlaybackState.STATE_BUFFERING, 1_000L * at)
            shadowOf(followers.spotify).setPlaybackState(said)
            shadowOf(followers.spotify).executeOnPlaybackStateChanged(said)
            shadowOf(followers.spotify).setMetadata(next)
            shadowOf(followers.spotify).executeOnMetadataChanged(next)
            main.post { shadowOf(audio).setActivePlaybackConfigurationsFor(listOf(heard), true) }
        }
        idle()
        val counts = CountedReads.counts()
        println("A burst of $BURST: $counts")
        // What the last of it said, as the followers see it.
        assertEquals("Save Your Tears", followers.home.last()?.metadata?.title)
        assertEquals("Save Your Tears" to true, followers.plays.last()?.let { it.song.title to it.playing })
        assertEquals(null, followers.followed.last())
        // Each session read once for all the followers, as one update is.
        assertTrue(counts, CountedReads.active.get() <= 1)
        assertTrue(counts, CountedReads.metadata.get() <= 2)
        assertTrue(counts, CountedReads.states.get() <= 2)
        assertTrue(counts, CountedReads.routes.get() <= 2)
        assertTrue(counts, CountedReads.sounding.get() <= 1)
    }

    @Test
    fun aNewSongIsReadOnceForAllTheFollowersWithItsCover() {
        val followers = followingSpotify()
        val before = followers.home.last()?.metadata?.artworkUrl
        // Its cover saved only once it's counted: each follower showing what plays reads it again for a cover saved.
        val saving = java.util.concurrent.CountDownLatch(1)
        CoverBitmap.before = Runnable { saving.await() }
        CountedReads.reset()
        val next = metadata("Save Your Tears", Color.BLUE)
        shadowOf(followers.spotify).setMetadata(next)
        shadowOf(followers.spotify).executeOnMetadataChanged(next)
        idle()
        val counts = CountedReads.counts()
        saving.countDown()
        println("A new song: $counts")
        assertEquals("Save Your Tears", followers.home.last()?.metadata?.title)
        assertTrue(counts, CountedReads.active.get() <= 1)
        assertTrue(counts, CountedReads.metadata.get() <= 2)
        assertTrue(counts, CountedReads.states.get() <= 2)
        assertTrue(counts, CountedReads.pictures.get() <= 1)
        // Its own cover, once saved, not the last song's.
        val end = System.nanoTime() + 5_000_000_000L
        while (followers.home.last()?.metadata?.artworkUrl.let { it == null || it == before } && System.nanoTime() < end) {
            Thread.sleep(5)
            idle()
        }
        assertTrue(followers.home.last()?.metadata?.artworkUrl.let { it != null && it != before })
        // One read for the change and one once the new cover is ready, regardless of the number of followers.
        val saved = CountedReads.counts()
        println("A new song and its saved cover: $saved")
        assertTrue(saved, CountedReads.active.get() <= 2)
        assertTrue(saved, CountedReads.metadata.get() <= 4)
        assertTrue(saved, CountedReads.states.get() <= 4)
        // Saying where it is doesn't read the cover again.
        val moved = state(PlaybackState.STATE_PLAYING, 42_250)
        shadowOf(followers.spotify).setPlaybackState(moved)
        shadowOf(followers.spotify).executeOnPlaybackStateChanged(moved)
        idle()
        assertEquals(CountedReads.counts(), 1, CountedReads.pictures.get())
    }

    @Test
    fun aCoverReadAsItsAppSaysANewOneIsntTakenForTheNewOne() {
        // Another thread's read of what plays, late to return Spotify's metadata, as Binder can be.
        val read = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        fun java.util.concurrent.CountDownLatch.waited() = assertTrue("Waited 10 s for the other read", await(10, java.util.concurrent.TimeUnit.SECONDS))
        // Told first, it lets that read finish once Spotify said its new metadata, before the followers read it.
        val first = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                go.countDown()
                done.waited()
            }
        }
        val followers = followingSpotify(first)
        Thread {
            CountedReads.afterMetadata.set { app -> if (app == SPOTIFY && read.count > 0) { read.countDown(); go.waited() } }
            try {
                SessionReads.together { playbacks[1].nowPlaying() }
            } catch (error: Throwable) {
                failed.set(error)
            } finally {
                read.countDown()
                done.countDown()
            }
        }.start()
        read.waited()
        failed.get()?.let { throw it }
        // The same song, with another picture: only the new metadata says so.
        val next = metadata("Blinding Lights", Color.BLUE)
        shadowOf(followers.spotify).setMetadata(next)
        shadowOf(followers.spotify).executeOnMetadataChanged(next)
        idle()
        done.waited()
        failed.get()?.let { throw it }
        assertEquals("blue", shownColor(followers.home))
        SharedSessions.of(app).stopListening(followers.spotify, first)
    }

    @Test
    fun aCoverReadAsASessionIsFirstListenedToIsntTakenForWhatItSaysBeforeItsHeard() {
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING, cover = Color.RED)
        shadowOf(sessions).addController(spotify)
        // As the first follower starts listening to Spotify, before Android has its callback, another thread reads it,
        // and Spotify says the same song again with another picture, which no one is told.
        val failed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        CountedReads.beforeCallback = java.util.function.Consumer { app ->
            if (app == SPOTIFY) {
                CountedReads.beforeCallback = java.util.function.Consumer { }
                val other = Thread { runCatching { SessionReads.together { playbacks[1].nowPlaying() } }.onFailure(failed::set) }
                other.start()
                other.join(10_000)
                // Kept for the test to throw: thrown here, it would end the follower's flow, not the test.
                if (other.isAlive) failed.compareAndSet(null, AssertionError("Waited 10 s for the other read"))
                shadowOf(spotify).setMetadata(metadata("Blinding Lights", Color.BLUE))
            }
        }
        val home = collect(playbacks[0].nowPlayingUpdates())
        idle()
        failed.get()?.let { throw it }
        assertEquals("blue", shownColor(home))
    }

    /**
     * Whether the cover [seen] shows last is blue or red, once it's blue or 5 s went by, as covers are saved away from
     * the main thread, and the one from before shows meanwhile; saved, the pixels aren't quite those read.
     */
    private fun shownColor(seen: List<Heard.Song?>): String? {
        fun shown(): String? {
            val url = seen.lastOrNull()?.metadata?.artworkUrl ?: return null
            val pixel = android.graphics.BitmapFactory.decodeFile(java.net.URI(url).path)?.getPixel(0, 0) ?: return null
            return if (Color.blue(pixel) > Color.red(pixel)) "blue" else "red"
        }
        val end = System.nanoTime() + 5_000_000_000L
        while (shown() != "blue" && System.nanoTime() < end) {
            Thread.sleep(5)
            idle()
        }
        return shown()
    }

    @Test
    fun aSessionNoFollowerListensToHasNoNumberSoWhatItSaysUnheardIsntTakenForWhatWasRead() {
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING, cover = Color.RED)
        shadowOf(sessions).addController(spotify)
        val shared = SharedSessions.of(app)
        val follower = object : MediaController.Callback() {}
        shared.listen(spotify, follower)
        val heard = SessionReads.said(spotify).number ?: error("Spotify has no number while it's heard")
        shared.stopListening(spotify, follower)
        // Unheard, Spotify can say another song, or the same with another picture: a number kept would say it said
        // nothing new, and every session the app ever heard would keep one.
        assertEquals(null, SessionReads.said(spotify).number)
        // Heard again, it's numbered again, newer than any before.
        shared.listen(spotify, follower)
        assertTrue((SessionReads.said(spotify).number ?: 0L) > heard)
        shared.stopListening(spotify, follower)
    }

    /** A follower's callback that notes what it's told, by [name]. */
    private class Noting(val name: String, val told: MutableList<String>, val then: () -> Unit = {}) : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { told += "$name state"; then() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { told += "$name metadata" }
        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) { told += "$name route" }
        override fun onSessionDestroyed() { told += "$name gone" }
        override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) { told += "$name queue" }
    }

    @Test
    fun eachSessionHasOneCallbackWithAndroidOnTheControllerLastListenedThrough() {
        val shared = SharedSessions(sessions)
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING)
        // Another list of the sessions has controllers of its own for the same ones.
        val again = MediaController(app, spotify.sessionToken)
        val told = mutableListOf<String>()
        val first = Noting("first", told)
        val second = Noting("second", told)
        shared.listen(spotify, first)
        shared.listen(again, second)
        shared.listen(again, second)
        assertEquals(0, shadowOf(spotify).callbacks.size)
        assertEquals(1, shadowOf(again).callbacks.size)
        assertEquals(listOf(first, second), shared.listening(spotify))
        val callback = shadowOf(again).callbacks.single()
        callback.onPlaybackStateChanged(null)
        callback.onMetadataChanged(null)
        callback.onAudioInfoChanged(PlaybackInfoBuilder.newBuilder().setVolumeType(MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL).build())
        callback.onQueueChanged(null)
        callback.onSessionDestroyed()
        assertEquals(
            listOf("first state", "second state", "first metadata", "second metadata", "first route", "second route",
                "first queue", "second queue", "first gone", "second gone"),
            told,
        )
        // Listening through the first controller again moves the same callback back to it.
        shared.listen(spotify, second)
        assertEquals(0, shadowOf(again).callbacks.size)
        assertEquals(listOf(callback), shadowOf(spotify).callbacks.toList())
        assertEquals(listOf(first, second), shared.listening(spotify))
        // Stopped through either controller, the last one takes the callback away from Android.
        shared.stopListening(again, first)
        assertEquals(1, shadowOf(spotify).callbacks.size)
        shared.stopListening(spotify, second)
        assertEquals(0, shadowOf(spotify).callbacks.size)
        shared.stopListening(spotify, second)
        assertEquals(emptyList<MediaController.Callback>(), shared.listening(spotify))
        // With no session to follow, there's nothing to listen to.
        shared.listen(null, first)
        shared.stopListening(null, first)
        assertEquals(0, shadowOf(again).callbacks.size + shadowOf(spotify).callbacks.size)
    }

    @Test
    fun aFollowerThatStopsWhileAnotherIsToldIsntToldAndOneThatStartsIsToldNextTime() {
        val shared = SharedSessions(sessions)
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING)
        val told = mutableListOf<String>()
        val third = Noting("third", told)
        lateinit var second: Noting
        val first = Noting("first", told) { shared.stopListening(spotify, second); shared.listen(spotify, third) }
        second = Noting("second", told)
        shared.listen(spotify, first)
        shared.listen(spotify, second)
        shadowOf(spotify).callbacks.single().onPlaybackStateChanged(null)
        assertEquals(listOf("first state"), told)
        told.clear()
        shadowOf(spotify).callbacks.single().onPlaybackStateChanged(null)
        assertEquals(listOf("first state", "third state"), told)
    }

    @Test
    fun whichSessionsThereAreIsToldToEachFollowerStillListening() {
        val shared = SharedSessions(sessions)
        val told = mutableListOf<String>()
        lateinit var second: MediaSessionManager.OnActiveSessionsChangedListener
        val first = MediaSessionManager.OnActiveSessionsChangedListener { told += "first ${it.orEmpty().size}"; shared.stopListeningForSessions(second) }
        second = MediaSessionManager.OnActiveSessionsChangedListener { told += "second ${it.orEmpty().size}" }
        val component = ComponentName(app, NowPlayingListener::class.java)
        shared.listenForSessions(first, component)
        shared.listenForSessions(second, component)
        // One listener with Android, for both.
        assertEquals(1, CountedReads.Sessions.listening.size)
        shadowOf(sessions).addController(player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING))
        idle()
        assertEquals(listOf("first 1"), told)
        shared.stopListeningForSessions(first)
        shared.stopListeningForSessions(first)
        // None, once no follower listens.
        assertEquals(0, CountedReads.Sessions.listening.size)
        told.clear()
        shadowOf(sessions).addController(player("com.google.android.apps.youtube.music", "YouTube Music", "Save Your Tears", PlaybackState.STATE_PAUSED))
        idle()
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun aSessionIsAskedOnceTogetherAndEachTimeApart() {
        val spotify = player(SPOTIFY, "Spotify", "Blinding Lights", PlaybackState.STATE_PLAYING, cover = Color.RED)
        shadowOf(sessions).addController(spotify)
        val component = ComponentName(app, NowPlayingListener::class.java)
        var labels = 0
        var queues = 0
        var covers = 0
        val queue = { _: MediaController -> queues++; emptyList<MediaSession.QueueItem>() }
        fun readAll() {
            SessionReads.active { sessions.getActiveSessions(component) }
            spotify.metadataNow
            spotify.playbackStateNow
            SessionReads.route(spotify)
            SessionReads.label(SPOTIFY) { labels++; "Spotify" }
            SessionReads.queue(spotify, queue)
            SessionReads.cover(checkNotNull(spotify.metadataNow)) { covers++; null }
        }
        CountedReads.reset()
        readAll()
        readAll()
        assertEquals("sessions 2, metadata 4, states 2, routes 2, pictures 0, sounding 0", CountedReads.counts())
        assertEquals(listOf(2, 2, 2), listOf(labels, queues, covers))
        CountedReads.reset()
        SessionReads.together { SessionReads.together { readAll() }; readAll() }
        assertEquals("sessions 1, metadata 1, states 1, routes 1, pictures 0, sounding 0", CountedReads.counts())
        assertEquals(listOf(3, 3, 3), listOf(labels, queues, covers))
        // Done, it's asked again.
        CountedReads.reset()
        SessionReads.together { spotify.metadataNow }
        assertEquals(1, CountedReads.metadata.get())
    }

    private companion object {
        const val SPOTIFY = "com.spotify.music"
        const val NOW = 500_000L
        const val PLAYED_AT = 400_000L
        const val BURST = 20
    }
}

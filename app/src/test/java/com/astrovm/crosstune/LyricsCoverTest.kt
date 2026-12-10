package com.astrovm.crosstune

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaSessionManager

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [CoverBitmap::class])
class LyricsCoverTest {
    @get:Rule
    val compose = createComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    private val headerCover = hasTestTag(ARTWORK_TAG) and hasAnyAncestor(hasTestTag(LYRICS_SONG_TAG))
    private val song = MusicMetadata("First song", "Band")

    @Test
    fun aSongsOwnCoverWinsButAnotherResultMustMatchBothItsTitleAndArtist() {
        val song = MusicMetadata("River Road", "The Walkers", artworkUrl = "own")
        val matching = song.copy(artworkUrl = "match")
        var state by mutableStateOf(UiState(lyricsFor = song, result = matching, lyrics = "Walking down"))
        val loaded = mutableListOf<String>()
        val actions = ScreenActions(loadArtwork = {
            loaded += it
            ImageBitmap(8, 8)
        })
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }

        fun cover(vararg requested: String) {
            compose.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true)
                .assertCountEquals(if (requested.isEmpty()) 0 else 1)
            compose.runOnIdle {
                assertEquals(requested.toSet(), loaded.toSet())
                loaded.clear()
            }
        }

        cover("own")
        state = state.copy(lyricsFor = song.copy(artworkUrl = null), result = matching.copy(artist = "Another Band"))
        cover()
        state = state.copy(result = matching.copy(title = "Another Song"))
        cover()
        state = state.copy(result = matching)
        cover("match")
    }

    @Test
    fun aResultForTheSameSongProvidesTheLyricsHeaderCover() {
        showLyricsWithResult(song)
        val image = compose.onNode(headerCover, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        val center = image.getPixel(image.width / 2, image.height / 2)
        assertTrue("The lyrics header should show the matching result's blue cover", Color.blue(center) > Color.red(center))
    }

    @Test
    fun aResultWithAnotherTitleDoesNotGiveTheLyricsHeaderItsCover() {
        showLyricsWithResult(song.copy(title = "Another song"))
        compose.onNode(headerCover, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aResultWithAnotherArtistDoesNotGiveTheLyricsHeaderItsCover() {
        showLyricsWithResult(song.copy(artist = "Another band"))
        compose.onNode(headerCover, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun showLyricsWithResult(result: MusicMetadata) {
        val url = "file:///result-cover.jpg"
        val cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.asImageBitmap()
        val state = UiState(lyricsFor = song, result = result.copy(artworkUrl = url), lyrics = "The words")
        val actions = ScreenActions(loadArtwork = { if (it == url) cover else null })
        compose.setContent { CrosstuneTheme { LyricsScreen(state, actions) } }
        compose.waitForIdle()
    }

    @Test
    fun aNotificationSkipUpdatesTheLyricsHeaderWhenTheCoverFinishesSaving() {
        val listener = ComponentName(app, NowPlayingListener::class.java)
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", listener.flattenToString())
        shadowOf(app.getSystemService(AudioManager::class.java)).setIsMusicActive(true)
        val session = MediaSession(app, "Spotify")
        val spotify = MediaController(app, session.sessionToken)
        val controller = shadowOf(spotify)
        controller.setPackageName("com.spotify.music")
        controller.setMetadata(track("First song", Color.RED))
        controller.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f, 1L)
            .setActions(PlaybackState.ACTION_SKIP_TO_NEXT).build())
        shadowOf(sessions).addController(spotify)

        val source = MediaSessionPlayback(app)
        // One reader already has an Android callback before the bar, the player and the words start following.
        val reader = CoroutineScope(Dispatchers.Unconfined).launch { source.nowPlayingUpdates().collect {} }
        val fake = FakeSpotify().apply {
            handler = { request ->
                if (request.url.host == "lrclib.net") {
                    FakeSpotify.html(request, """[{"trackName":"${request.url.queryParameter("track_name")}","artistName":"Band","duration":60,"plainLyrics":"The words"}]""")
                } else FakeSpotify.html(request, "", code = 404)
            }
        }
        val client = fake.client()
        val artwork = ArtworkLoader(client, Dispatchers.Unconfined, File(app.cacheDir, ARTWORK_DIR))
        val store = ViewModelStore()
        val model = ViewModelProvider.create(store, viewModelFactory {
            initializer {
                MainViewModel(
                    LinkResolver(client, Dispatchers.Unconfined), ExactMatcher(client, ioDispatcher = Dispatchers.Unconfined),
                    lyricsFinder = LyricsFinder(client, "test", Dispatchers.Unconfined, busyPauseMs = 0, matching = Dispatchers.Unconfined),
                    playback = source, preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE),
                    interception = LinkInterception(app), artwork = artwork, listener = SongHearing { Heard.Nothing },
                    systemDispatcher = Dispatchers.Unconfined, lookAhead = false,
                    translationLanguage = { "en" }, mayCalibrate = { false }, mayCapture = { false },
                    newLinePlayer = { error("Not used") }, phone = Phone.OTHER
                )
            }
        })[MainViewModel::class]
        val started = CountDownLatch(1)
        val save = CountDownLatch(1)
        val covers = PlaybackCovers.shared(app)
        try {
            model.viewModelScope.launch { model.watchPlayingNow() }
            waitFor { model.uiState.playingNow?.song?.artworkUrl != null }
            val oldCover = model.uiState.playingNow?.song?.artworkUrl
            compose.setContent { CrosstuneTheme { LyricsScreen(model.uiState, ScreenActions(loadArtwork = artwork::load)) } }
            compose.runOnIdle {
                model.peekPlayingNow()
                model.playerLyrics()
            }
            waitFor { model.uiState.following?.clock?.playing == true &&
                compose.onAllNodes(headerCover, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(headerCover, useUnmergedTree = true).assertExists()

            // Android can tell one callback time enough before the others for the cover write to finish.
            // A read deferred to the next main turn can't start that write in the gap.
            val version = covers.updates.value
            CoverBitmap.before = Runnable {
                started.countDown()
                check(save.await(15, TimeUnit.SECONDS)) { "The test did not release the cover write" }
            }
            val next = track("Next song", Color.BLUE)
            controller.setMetadata(next)
            val callbacks = controller.callbacks.toList()
            callbacks.first().onMetadataChanged(next)
            val wroteBeforeFollowing = started.await(1, TimeUnit.SECONDS)
            if (wroteBeforeFollowing) {
                save.countDown()
                runBlocking { withTimeout(5_000) { covers.updates.first { it > version } } }
            }
            callbacks.drop(1).forEach { it.onMetadataChanged(next) }
            waitFor { model.uiState.lyricsFor?.title == "Next song" }
            println("The write started before the other readers: $wroteBeforeFollowing. Cover when the title changed: ${model.uiState.lyricsFor?.artworkUrl != null}")
            save.countDown()

            waitFor {
                val bar = model.uiState.playingNow?.song
                val player = model.uiState.player?.song
                bar?.title == "Next song" && bar.artworkUrl != null && bar.artworkUrl != oldCover &&
                    player?.title == "Next song" && player.artworkUrl == bar.artworkUrl
            }
            compose.waitForIdle()
            val image = compose.onNode(headerCover, useUnmergedTree = true).captureToImage().asAndroidBitmap()
            val center = image.getPixel(image.width / 2, image.height / 2)
            assertTrue("The lyrics header should show the next song's blue cover", Color.blue(center) > Color.red(center))
        } finally {
            save.countDown()
            CoverBitmap.before = Runnable { }
            reader.cancel()
            store.clear()
            session.release()
            shadowOf(Looper.getMainLooper()).idle()
            ShadowMediaSessionManager.reset()
            Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
            NotificationManagerCompat.getEnabledListenerPackages(app)
        }
    }

    private fun waitFor(done: () -> Boolean) = compose.waitUntilRunningMain(10_000, done)

    private fun track(title: String, color: Int): MediaMetadata = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, "Band")
        .putString(MediaMetadata.METADATA_KEY_ALBUM, title)
        .putLong(MediaMetadata.METADATA_KEY_DURATION, 60_000)
        .putBitmap(MediaMetadata.METADATA_KEY_ART, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
        .build()
}

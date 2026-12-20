package com.astrovm.crosstune

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ActivityFactoriesTest {
    @get:Rule
    val files = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val fake = FakeSpotify().apply { handler = { FakeSpotify.html(it, "", code = 503) } }
    private val noNetwork = object : ContextWrapper(app) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
    }

    @Test
    fun aLookupFromTheActivityHasADeadline() {
        assertEquals(20_000, MainActivity.httpClientFactory().callTimeoutMillis)
    }

    @Test
    fun singingNeedsAtLeastThreeGiBOfMemory() {
        memory(3L * 1024 * 1024 * 1024 - 1)
        assertNull(MainActivity.singingFactory(app, fake.inlineClient()))

        memory(3L * 1024 * 1024 * 1024)
        assertNotNull(MainActivity.singingFactory(app, fake.inlineClient()))
    }

    @Test
    fun theSpeechModelWaitsForUnmeteredDataUnlessTheUserAsks() = runBlocking {
        memory(3L * 1024 * 1024 * 1024)
        withSound(samples = 1) {
            fun listener(context: Context) = checkNotNull(MainActivity.singingFactory(context, fake.inlineClient()))
            assertNull(listener(noNetwork).hear(null, null))
            assertFalse(listener(noNetwork).fetchModelIfAllowed())
            val active = listener(app)
            app.useNetwork(NETWORK_MOBILE)
            assertNull(active.hear(null, null))
            assertFalse(active.fetchModelIfAllowed())
            assertEquals(emptyList<String>(), fake.requestedUrls)

            assertFalse(active.fetchModel())
            assertEquals(listOf(WhisperModel.URL), fake.requestedUrls)

            app.useNetwork(NETWORK_WIFI)
            assertFalse(active.fetchModelIfAllowed())
            assertEquals(listOf(WhisperModel.URL, WhisperModel.URL), fake.requestedUrls)

            val saved = savedModel()
            val offline = listener(object : ContextWrapper(noNetwork) {
                override fun getNoBackupFilesDir() = saved
            })
            assertNull(offline.hear(null, null))
            assertFalse(offline.missesModel)
            assertEquals(listOf(WhisperModel.URL, WhisperModel.URL), fake.requestedUrls)
        }
    }

    @Test
    fun theJapaneseDictionaryOnlyDownloadsOnUnmeteredData() = runBlocking {
        fun dictionary(context: Context) = checkNotNull(MainActivity.uniDicFactory(context, fake.inlineClient()))
        assertNull(dictionary(noNetwork).tokenizer(fetch = true))
        val active = dictionary(app)
        app.useNetwork(NETWORK_MOBILE)
        assertNull(active.tokenizer(fetch = true))
        assertEquals(emptyList<String>(), fake.requestedUrls)

        app.useNetwork(NETWORK_WIFI)
        assertNull(active.tokenizer(fetch = true))
        assertEquals(listOf(UniDic.URL), fake.requestedUrls)
    }

    @Test
    fun localAudioIsSavedOnlyWhenTimingDebugLoggingIsOn() = runBlocking {
        memory(3L * 1024 * 1024 * 1024)
        val saved = savedModel()
        withSound(samples = 20 * 16_000) {
            suspend fun heardAt(level: Int): File {
                val cache = files.newFolder()
                val context = object : ContextWrapper(noNetwork) {
                    override fun getNoBackupFilesDir() = saved
                    override fun getCacheDir() = cache
                }
                ShadowLog.setLoggable(TIMING_LOG, level)
                val listener = checkNotNull(MainActivity.singingFactory(context, fake.inlineClient()))
                listener.hear(null, null)
                return cache
            }

            assertEquals(0, checkNotNull(heardAt(Log.INFO).listFiles()).size)
            val audio = checkNotNull(heardAt(Log.DEBUG).listFiles()).single().readBytes()
            assertEquals(20 * 16_000 * 2, audio.size)
            assertArrayEquals(byteArrayOf(0, 1, 0, 1), audio.take(4).toByteArray())
            assertEquals(emptyList<String>(), fake.requestedUrls)
        }
    }

    @Test
    fun theActivityHearsWordsThroughTheInstalledSpeechModel() = runBlocking {
        memory(3L * 1024 * 1024 * 1024)
        val saved = savedModel()
        val returned = listOf(HeardWord("hello", 125))
        val closed = mutableListOf<Long>()
        val actualEngine = NativeWhisper.nativeEngine
        NativeWhisper.nativeEngine = object : NativeWhisper.Engine {
            override fun loadLibrary(name: String) = Unit
            override fun open(path: String): Long = 17

            override fun words(whisper: NativeWhisper, handle: Long, samples: FloatArray, language: String?, threads: Int): ByteArray {
                assertEquals(17L, handle)
                assertEquals("en", language)
                assertEquals(20 * 16_000, samples.size)
                assertEquals(256f / 32768, samples.first(), 0f)
                return "125\thello\n".toByteArray()
            }

            override fun align(whisper: NativeWhisper, handle: Long, language: String?, lines: Array<ByteArray>, durationMs: Int, threads: Int): LongArray? = null

            override fun close(whisper: NativeWhisper, handle: Long) {
                closed += handle
            }
        }
        try {
            withSound(samples = 20 * 16_000) {
                val context = object : ContextWrapper(noNetwork) {
                    override fun getNoBackupFilesDir() = saved
                }
                val listener = checkNotNull(MainActivity.singingFactory(context, fake.inlineClient()))
                assertEquals(returned, listener.hear("en", null)?.words)
            }
            assertEquals(listOf(17L), closed)
            assertEquals(emptyList<String>(), fake.requestedUrls)
        } finally {
            NativeWhisper.nativeEngine = actualEngine
        }
    }

    @Test
    fun playQueueUsesMusicBrainzAlbumFallbackForSpotifyTracks() = runBlocking {
        val ashanti = MusicMetadata(
            "We Wish You A Merry Christmas", "Ashanti", url = "https://www.deezer.com/track/1121639",
            lengthMs = 95_000, album = "Ashanti's Christmas", isrc = "USDJ20301176", explicit = false
        )
        val first = MusicMetadata("Intro", "Ashanti")
        val spotifyAlbum = "2cCgsczHC4dG2TSSPSxzL5"
        val spotifySong = "40Csl9mJYjxBlu4pl2CHTG"
        val recording = "d91c4c18-6c3d-4a43-80bc-f32599db4a9f"
        val mbRecording = JSONObject().put("id", recording).put("isrcs", JSONArray().put("USDJ20301176"))
            .put("title", ashanti.title).put("artist-credit", JSONArray().put(JSONObject().put("name", ashanti.artist)))
            .put("length", 95_827)
        val mbRelease = JSONObject().put("title", "Ashanti's Christmas").put("status", "Official").put(
            "relations", JSONArray().put(JSONObject().put("url", JSONObject().put("resource", "https://open.spotify.com/album/$spotifyAlbum")))
        )
        val albumPage = FakeSpotify.artistPage(ashanti.artist, Triple(ashanti.title, spotifySong, 96))
            .replace("\"duration\"", "\"isExplicit\":false,\"duration\"")
        fake.handler = { request ->
            val body = when (request.url.host) {
                "labs.api.listenbrainz.org" -> """[{"spotify_track_ids":[]}]"""
                "api.deezer.com" -> """{"error":{"code":800}}"""
                "musicbrainz.org" -> when (request.url.pathSegments.last()) {
                    "recording" -> JSONObject().put("recordings", JSONArray().put(mbRecording)).toString()
                    "release" -> JSONObject().put("releases", JSONArray().put(mbRelease)).toString()
                    else -> """{"artists":[]}"""
                }
                "open.spotify.com" -> albumPage
                else -> ""
            }
            FakeSpotify.html(request, body)
        }
        val playback = FakePlayback().apply { access = true }
        val cache = files.newFolder()
        val noBackup = files.newFolder()
        val isolated = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
            override fun getNoBackupFilesDir(): File = noBackup
        }
        val realHttp = MainActivity.httpClientFactory
        val realPlayback = MainActivity.playbackFactory
        val realGap = MainActivity.musicBrainzGapMs
        val realLookup = MainActivity.lookupDispatcher
        val realNetwork = MainActivity.networkDispatcher
        var queue: PlayQueue? = null
        try {
            MainActivity.httpClientFactory = { fake.inlineClient() }
            MainActivity.playbackFactory = { playback }
            MainActivity.musicBrainzGapMs = 0
            MainActivity.lookupDispatcher = Dispatchers.Unconfined
            MainActivity.networkDispatcher = Dispatchers.Unconfined
            val created = MainActivity.playQueue(isolated).also { queue = it }
            created.play(listOf(first, ashanti), MusicService.SPOTIFY, MusicService.SPOTIFY.packageName, to = 1, part = listOf(first))
            created.playFrom(0)
            val started = System.currentTimeMillis()
            while (playback.opened.isEmpty() && System.currentTimeMillis() - started < 5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(listOf(MusicService.SPOTIFY.packageName to "https://open.spotify.com/track/$spotifySong"), playback.opened)
        } finally {
            queue?.stop()
            MainActivity.httpClientFactory = realHttp
            MainActivity.playbackFactory = realPlayback
            MainActivity.musicBrainzGapMs = realGap
            MainActivity.lookupDispatcher = realLookup
            MainActivity.networkDispatcher = realNetwork
        }
    }

    private fun savedModel(): File = files.newFolder().also { saved ->
        File(saved, "whisper/ggml-tiny-q5_1.bin").apply {
            checkNotNull(parentFile).mkdirs()
            writeBytes(byteArrayOf(1))
        }
    }

    private suspend fun withSound(samples: Int, block: suspend () -> Unit) {
        val original = MainActivity.cleanSoundFactory
        MainActivity.cleanSoundFactory = {
            Microphone {
                object : Recording {
                    private var left = samples

                    override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
                        val read = minOf(left, count)
                        buffer.fill(256, offset, offset + read)
                        left -= read
                        return read
                    }

                    override fun close() = Unit
                }
            }
        }
        try {
            block()
        } finally {
            MainActivity.cleanSoundFactory = original
        }
    }

    private fun memory(bytes: Long) {
        val memory = ActivityManager.MemoryInfo().apply { totalMem = bytes }
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(memory)
    }
}

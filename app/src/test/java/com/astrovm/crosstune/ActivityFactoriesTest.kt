package com.astrovm.crosstune

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowLog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ActivityFactoriesTest.NetworkCost::class])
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
            try {
                assertNull(listener(noNetwork).hear(null, null))
                val active = listener(app)
                NetworkCost.metered = true
                assertNull(active.hear(null, null))
                assertEquals(emptyList<String>(), fake.requestedUrls)

                assertFalse(active.fetchModel())
                assertEquals(listOf(WhisperModel.URL), fake.requestedUrls)

                NetworkCost.metered = false
                assertNull(active.hear(null, null))
                assertEquals(listOf(WhisperModel.URL, WhisperModel.URL), fake.requestedUrls)

                val saved = savedModel()
                val offline = listener(object : ContextWrapper(noNetwork) {
                    override fun getNoBackupFilesDir() = saved
                })
                assertNull(offline.hear(null, null))
                assertFalse(offline.missesModel)
                assertEquals(listOf(WhisperModel.URL, WhisperModel.URL), fake.requestedUrls)
            } finally {
                NetworkCost.metered = true
            }
        }
    }

    @Test
    fun theJapaneseDictionaryOnlyDownloadsOnUnmeteredData() = runBlocking {
        try {
            fun dictionary(context: Context) = checkNotNull(MainActivity.uniDicFactory(context, fake.inlineClient()))
            assertNull(dictionary(noNetwork).tokenizer(fetch = true))
            val active = dictionary(app)
            NetworkCost.metered = true
            assertNull(active.tokenizer(fetch = true))
            assertEquals(emptyList<String>(), fake.requestedUrls)

            NetworkCost.metered = false
            assertNull(active.tokenizer(fetch = true))
            assertEquals(listOf(UniDic.URL), fake.requestedUrls)
        } finally {
            NetworkCost.metered = true
        }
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

    @Implements(ConnectivityManager::class)
    class NetworkCost : ShadowConnectivityManager() {
        @Implementation
        override fun isActiveNetworkMetered() = metered

        companion object {
            var metered = true
        }
    }
}

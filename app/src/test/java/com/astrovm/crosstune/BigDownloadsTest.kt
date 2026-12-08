package com.astrovm.crosstune

import android.app.ActivityManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The speech model (32 MB) and UniDic (46 MB) wait for a network that costs no data, as MainActivity builds them,
 * so the check is the one every cover check uses and not a copy that could drift from it.
 */
@RunWith(RobolectricTestRunner::class)
class BigDownloadsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** Answers every request with "not found", so what's asked for shows without a download. */
    private fun asked() = FakeSpotify().apply { handler = { FakeSpotify.image(it, ByteArray(0), 404) } }

    @Test
    fun theSpeechModelIsAskedForOnlyOnANetworkThatCostsNoData() = runBlocking {
        val fake = asked()
        val model = MainActivity.whisperModel(app, fake.client())

        app.useNetwork(NETWORK_MOBILE)
        assertEquals(null, model.file())
        assertEquals(emptyList<String>(), fake.requestedUrls)

        app.useNetwork(NETWORK_WIFI)
        assertEquals(null, model.file())
        assertEquals(listOf(WhisperModel.URL), fake.requestedUrls)
    }

    @Test
    fun uniDicIsAskedForOnlyOnANetworkThatCostsNoData() = runBlocking {
        val fake = asked()
        val uniDic = MainActivity.uniDic(app, fake.client())

        app.useNetwork(NETWORK_MOBILE)
        assertEquals(null, uniDic.tokenizer(fetch = true))
        assertEquals(emptyList<String>(), fake.requestedUrls)

        app.useNetwork(NETWORK_WIFI)
        assertEquals(null, uniDic.tokenizer(fetch = true))
        assertEquals(listOf(UniDic.URL), fake.requestedUrls)
    }

    @Test
    fun theSingingHearingAsksForTheSpeechModelOnlyOnANetworkThatCostsNoData() = runBlocking {
        val fake = asked()
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = 4L * 1024 * 1024 * 1024 })
        // A recording that is never read: with no model there's nothing to hear it with.
        val sound = Microphone { object : Recording {
            override fun read(buffer: ShortArray, offset: Int, count: Int) = 0
            override fun close() = Unit
        } }
        val singing = checkNotNull(MainActivity.singingHearing(app, fake.client(), sound)) { "Expected a hearing on a phone with the memory" }

        app.useNetwork(NETWORK_MOBILE)
        assertNull(singing.hear(null, null))
        assertFalse(singing.fetchModelIfAllowed())
        assertEquals(emptyList<String>(), fake.requestedUrls)

        app.useNetwork(NETWORK_WIFI)
        assertNull(singing.hear(null, null))
        assertEquals(emptyList<String>(), fake.requestedUrls)
        assertFalse(singing.fetchModelIfAllowed())
        assertEquals(listOf(WhisperModel.URL), fake.requestedUrls)
    }
}

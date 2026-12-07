package com.astrovm.crosstune

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
}

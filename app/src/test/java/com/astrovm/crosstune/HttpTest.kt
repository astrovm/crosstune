package com.astrovm.crosstune

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CancellationException

@RunWith(RobolectricTestRunner::class)
class HttpTest {

    @Test
    fun appClientLimitsHowLongACallTakes() {
        assertEquals(20_000, httpClient().callTimeoutMillis)
    }

    @Test
    fun bodiesUpToTheLimitAreRead() {
        assertArrayEquals(byteArrayOf(1, 2, 3), byteArrayOf(1, 2, 3).toResponseBody().bytesAtMost(3))
        assertEquals("héllo", "héllo".toByteArray(Charsets.ISO_8859_1).toResponseBody("text/html; charset=iso-8859-1".toMediaType()).stringAtMost())
        assertEquals("héllo", "héllo".toResponseBody().stringAtMost())
    }

    @Test
    fun biggerBodiesFailInsteadOfFillingMemory() {
        assertThrows(IOException::class.java) { byteArrayOf(1, 2, 3, 4).toResponseBody().bytesAtMost(3) }
    }

    @Test
    fun aCharsetNobodyKnowsReadsAsUtf8() {
        assertEquals("héllo", "héllo".toResponseBody("text/html; charset=nonsense-9".toMediaType()).stringAtMost())
    }

    @Test
    fun anUnavailableAnswerUsesTheFallbackButCancellationAndOtherFailuresEscape() {
        assertEquals("fresh", answeredOr("cached") { "fresh" })
        assertEquals("cached", answeredOr("cached") { throw IOException("offline") })
        assertEquals("cached", answeredOr("cached") { throw JSONException("bad answer") })
        assertThrows(CancellationException::class.java) { answeredOr("cached") { throw CancellationException("stopped") } }
        assertThrows(IllegalStateException::class.java) { answeredOr("cached") { error("invalid state") } }
    }
}

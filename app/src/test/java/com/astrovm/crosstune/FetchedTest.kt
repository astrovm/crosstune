package com.astrovm.crosstune

import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.HexFormat
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FetchedTest {
    @get:Rule
    val files = TemporaryFolder()

    private val http = FakeSpotify()
    private val bytes = ByteArray(66_000) { (it % 251).toByte() }
    private val checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private val url = "https://example.com/model.bin"

    @Test
    fun onlyTheCompleteCheckedDownloadReplacesTheKeptFile() {
        val file = File(files.root, "model/weights")
        val served = serve()
        assertTrue(http.client().fetchChecked(url, checksum, file))
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(served.closed)
        assertFalse(File(file.path + ".part").exists())

        val wrong = serve(payload = byteArrayOf(3, 1, 7))
        assertFalse(http.client().fetchChecked(url, checksum, file))
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(wrong.closed)
        assertFalse(File(file.path + ".part").exists())

        val empty = serve(payload = byteArrayOf())
        assertTrue(http.client().fetchChecked(url, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", file))
        assertEquals(0L, file.length())
        assertTrue(empty.closed)
    }

    @Test
    fun aRejectedOrInterruptedDownloadClosesTheBodyAndLeavesNoPartialFile() {
        val file = File(files.root, "model/weights")
        val denied = serve(status = 503)
        assertFalse(http.client().fetchChecked(url, checksum, file))
        assertTrue(denied.closed)
        assertFalse(file.exists())

        val broken = serve(failAfterChunk = true)
        assertFalse(http.client().fetchChecked(url, checksum, file))
        assertTrue(broken.closed)
        assertFalse(file.exists())
        assertFalse(File(file.path + ".part").exists())
    }

    @Test
    fun anUnwritablePartStillClosesTheBodyBeforeReadingAnyOfIt() {
        val file = File(files.root, "weights")
        val part = File(file.path + ".part").apply { mkdir() }
        File(part, "already-here").writeText("keep")
        val served = serve()
        assertFalse(http.client().fetchChecked(url, checksum, file))
        assertTrue(served.closed)
        assertTrue(served.chunks == 0)
        assertFalse(file.exists())
    }

    @Test
    fun aDownloadWithAnInputOrOutputCloseErrorLeavesThePreviousFileAlone() {
        val file = File(files.root, "weights").apply { writeText("previous") }
        val badInput = serve(failOnClose = true)
        assertFalse(http.client().fetchChecked(url, checksum, file))
        assertTrue(badInput.closed)
        assertEquals("previous", file.readText())

        val healthyInput = serve()
        var attemptedClose = false
        assertFalse(http.client().fetchChecked(url, checksum, file) { part ->
            object : FilterOutputStream(part.outputStream()) {
                override fun close() {
                    attemptedClose = true
                    super.close()
                    throw IOException("could not finish writing the part")
                }
            }
        })
        assertTrue(attemptedClose)
        assertTrue(healthyInput.closed)
        assertEquals("previous", file.readText())
        assertFalse(File(file.path + ".part").exists())
    }

    private fun serve(payload: ByteArray = bytes, status: Int = 200, failAfterChunk: Boolean = false, failOnClose: Boolean = false): ServedFile {
        val served = ServedFile(payload, failAfterChunk, failOnClose)
        http.handler = { request -> FakeSpotify.html(request, "", code = status).newBuilder().body(served.buffer().asResponseBody()).build() }
        return served
    }

    /** An HTTP peer can cut the connection after it has already sent part of a file. */
    private class ServedFile(bytes: ByteArray, private val failAfterChunk: Boolean, private val failOnClose: Boolean) : ForwardingSource(Buffer().write(bytes)) {
        var closed = false
        var chunks = 0

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (chunks++ > 0 && failAfterChunk) throw IOException("stream reset")
            return super.read(sink, byteCount)
        }

        override fun close() {
            closed = true
            super.close()
            if (failOnClose) throw IOException("could not close the response body")
        }
    }
}

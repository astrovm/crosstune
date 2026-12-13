package com.astrovm.crosstune

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.coroutines.runBlocking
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

    private fun partFiles(file: File): List<String> =
        file.parentFile?.list().orEmpty().filter { it.endsWith(".part") }

    @Test
    fun onlyTheCompleteCheckedDownloadReplacesTheKeptFile() = runBlocking {
        val file = File(files.root, "model/weights")
        val served = serve()
        assertTrue(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(served.closed)
        assertEquals(emptyList<String>(), partFiles(file))

        val wrong = serve(payload = byteArrayOf(3, 1, 7))
        assertFalse(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(wrong.closed)
        assertEquals(emptyList<String>(), partFiles(file))

        val empty = serve(payload = byteArrayOf())
        assertTrue(http.client().fetchChecked(url, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", file, maxBytes = 100_000L, keepGoing = { true }))
        assertEquals(0L, file.length())
        assertTrue(empty.closed)
    }

    @Test
    fun anInterruptedDownloadClosesTheBodyAndKeepsOnlyThePrefix() = runBlocking {
        val file = File(files.root, "model/weights")
        val denied = serve(status = 503)
        assertFalse(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertTrue(denied.closed)
        assertFalse(file.exists())

        val broken = serve(failAfterChunk = true)
        assertFalse(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertTrue(broken.closed)
        assertFalse(file.exists())
        val prefix = checkNotNull(file.parentFile?.listFiles()).single().readBytes()
        assertTrue(prefix.size in 1 until bytes.size)
        assertArrayEquals(bytes.copyOf(prefix.size), prefix)
    }

    @Test
    fun anUnwritablePartStillLeavesNoDownloadAndReadsNothing() = runBlocking {
        val root = files.root.toPath().root.toFile()
        assertFalse(http.client().fetchChecked(url, checksum, root, maxBytes = 100_000L, keepGoing = { true }))
        val parent = File(files.root, "not-a-dir").apply { writeText("keep") }
        val file = File(parent, "weights")
        val served = serve()
        assertFalse(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertEquals(0, served.chunks)
        assertFalse(file.exists())
        assertEquals("keep", parent.readText())
    }

    @Test
    fun aDownloadWithAReadOrSyncErrorLeavesThePreviousFileAlone() = runBlocking {
        val file = File(files.root, "weights").apply { writeText("previous") }
        val badInput = serve(failAfterChunk = true)
        assertFalse(http.client().fetchChecked(url, checksum, file, maxBytes = 100_000L, keepGoing = { true }))
        assertTrue(badInput.closed)
        assertEquals("previous", file.readText())
        assertEquals(2, file.parentFile?.listFiles()?.size)

        val healthyInput = serve()
        var attemptedSync = false
        assertFalse(
            http.client().fetchChecked(
                url, checksum, file, maxBytes = 100_000L, keepGoing = { true },
                sync = {
                    attemptedSync = true
                    throw IOException("could not finish writing the part")
                }
            )
        )
        assertTrue(attemptedSync)
        assertTrue(healthyInput.closed)
        assertEquals("previous", file.readText())
        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
    }

    private fun serve(payload: ByteArray = bytes, status: Int = 200, failAfterChunk: Boolean = false): ServedFile {
        val served = ServedFile(payload, failAfterChunk)
        http.handler = { request -> FakeSpotify.html(request, "", code = status).newBuilder().body(served.buffer().asResponseBody()).build() }
        return served
    }

    /** An HTTP peer can cut the connection after it has already sent part of a file. */
    private class ServedFile(bytes: ByteArray, private val failAfterChunk: Boolean) : ForwardingSource(Buffer().write(bytes)) {
        var closed = false
        var chunks = 0

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (chunks++ > 0 && failAfterChunk) throw IOException("stream reset")
            return super.read(sink, byteCount)
        }

        override fun close() {
            closed = true
            super.close()
        }
    }
}

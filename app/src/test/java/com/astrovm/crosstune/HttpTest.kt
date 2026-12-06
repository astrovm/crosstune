package com.astrovm.crosstune

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HttpTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun appClientLimitsHowLongACallTakes() {
        assertEquals(20_000, httpClient().callTimeoutMillis)
    }

    @Test
    fun downloadClientDropsCallTimeoutAndKeepsConnectAndReadTimeouts() {
        val shared = httpClient()
        val download = shared.downloadClient()
        assertEquals(0, download.callTimeoutMillis)
        assertEquals(20_000, download.connectTimeoutMillis)
        assertEquals(30_000, download.readTimeoutMillis)
        assertSame(shared.connectionPool, download.connectionPool)
        assertSame(shared.dispatcher, download.dispatcher)
        assertEquals(20_000, shared.callTimeoutMillis)

        val custom = shared.downloadClient(connectTimeoutMs = 1_500, readTimeoutMs = 2_500)
        assertEquals(0, custom.callTimeoutMillis)
        assertEquals(1_500, custom.connectTimeoutMillis)
        assertEquals(2_500, custom.readTimeoutMillis)
    }

    @Test
    fun aSlowDownloadThatKeepsMovingFinishesPastTheCallTimeout() {
        val chunks = List(6) { "chunk-$it-".toByteArray() }
        val body = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        val file = File(folder.root, "big.bin")
        val client = httpClient().newBuilder().callTimeout(200, TimeUnit.MILLISECONDS).build()
        withSlowServer(
            contentLength = body.size,
            send = { out, done ->
                for ((index, chunk) in chunks.withIndex()) {
                    out.write(chunk)
                    out.flush()
                    if (index < chunks.lastIndex && done.await(90, TimeUnit.MILLISECONDS)) break
                }
            },
        ) { url ->
            assertTrue("Expected a slow-but-moving download to finish past the shared call timeout", client.fetchChecked(url, sha256(body), file))
        }
        assertArrayEquals(body, file.readBytes())
        assertFalse(File(file.path + ".part").exists())

        // Also finishes when total transfer exceeds readTimeoutMs, as long as each gap between chunks stays below it.
        val longChunks = List(12) { "piece-$it-".toByteArray() }
        val longBody = longChunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        val secondFile = File(folder.root, "big-second.bin")
        withSlowServer(
            contentLength = longBody.size,
            send = { out, done ->
                for ((index, chunk) in longChunks.withIndex()) {
                    out.write(chunk)
                    out.flush()
                    if (index < longChunks.lastIndex && done.await(100, TimeUnit.MILLISECONDS)) break
                }
            },
        ) { url ->
            assertTrue(client.fetchChecked(url, sha256(longBody), secondFile, readTimeoutMs = 1_000L))
        }
        assertArrayEquals(longBody, secondFile.readBytes())
        assertFalse(File(secondFile.path + ".part").exists())
    }

    @Test
    fun aStalledDownloadFailsAndLeavesNoPartFile() {
        val body = "stalled-download-bytes".toByteArray()
        val file = File(folder.root, "stalled.bin")
        withSlowServer(
            contentLength = body.size,
            send = { out, done ->
                // Send an initial chunk so fetchChecked creates and writes the .part file before the stall.
                out.write(body, 0, 4)
                out.flush()
                // Wait far past readTimeoutMs; if the timeout did not fire, the rest would arrive and succeed.
                if (!done.await(2_000, TimeUnit.MILLISECONDS)) {
                    out.write(body, 4, body.size - 4)
                    out.flush()
                }
            },
        ) { url ->
            assertFalse(httpClient().fetchChecked(url, sha256(body), file, readTimeoutMs = 200L))
        }
        assertFalse(file.exists())
        assertFalse(File(file.path + ".part").exists())
    }

    @Test
    fun fetchCheckedClosesResponseAndOutputFileOnEveryPath() {
        val bytes = "tracked-body".toByteArray()
        val okBody = TrackingBody(bytes)
        val okClient = FakeSpotify().apply { handler = { trackingResponse(it, okBody, code = 200) } }.client()
        val okFile = File(folder.root, "ok.bin")
        assertTrue(okClient.fetchChecked("https://files.test/ok.bin", sha256(bytes), okFile))
        assertTrue(okBody.closed)
        assertNoOpenFiles(folder.root)

        val errorBody = TrackingBody(bytes)
        val errorClient = FakeSpotify().apply { handler = { trackingResponse(it, errorBody, code = 404) } }.client()
        assertFalse(errorClient.fetchChecked("https://files.test/missing.bin", sha256(bytes), File(folder.root, "missing.bin")))
        assertTrue(errorBody.closed)
        assertNoOpenFiles(folder.root)

        val brokenBody = TrackingBody(bytes, failOnRead = true)
        val brokenClient = FakeSpotify().apply { handler = { trackingResponse(it, brokenBody, code = 200) } }.client()
        assertFalse(brokenClient.fetchChecked("https://files.test/broken.bin", sha256(bytes), File(folder.root, "broken.bin")))
        assertTrue(brokenBody.closed)
        assertNoOpenFiles(folder.root)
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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun trackingResponse(request: Request, body: ResponseBody, code: Int): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Status $code")
        .body(body)
        .build()

    private class TrackingBody(bytes: ByteArray, failOnRead: Boolean = false) : ResponseBody() {
        var closed = false
            private set

        private val bodySource: BufferedSource = if (failOnRead) {
            object : ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("stream reset")
            }.buffer()
        } else {
            Buffer().write(bytes)
        }

        private val length = if (failOnRead) -1L else bytes.size.toLong()

        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = length
        override fun source() = bodySource
        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun assertNoOpenFiles(dir: File) {
        val descriptors = Path.of("/proc/self/fd")
        if (!Files.isDirectory(descriptors)) return
        val root = dir.toPath().toRealPath()
        val open = Files.newDirectoryStream(descriptors).use { entries ->
            entries.mapNotNull { entry ->
                try {
                    Files.readSymbolicLink(entry).takeIf { it.startsWith(root) }
                } catch (_: NoSuchFileException) {
                    null
                }
            }.sorted()
        }
        assertEquals("Open files left in $root", emptyList<Path>(), open)
    }

    /**
     * Serves one HTTP/1.1 response over loopback so OkHttp's real connect, read and call timeouts run.
     * [send] writes the body after the headers; closing the server wakes any stalled [send] and waits
     * for its thread to finish without leaking exceptions.
     */
    private fun withSlowServer(
        contentLength: Int,
        send: (OutputStream, CountDownLatch) -> Unit,
        block: (String) -> Unit,
    ) {
        val done = CountDownLatch(1)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(name = "SlowDownloadTestServer", isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        // Drain the HTTP request headers before replying so the client doesn't see a reset.
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: $contentLength\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        send(out, done)
                    }
                } catch (_: IOException) {
                    // Expected when the client times out and closes the socket, or the test shuts down the server.
                }
            }
            try {
                block("http://127.0.0.1:${server.localPort}/file.bin")
            } finally {
                done.countDown()
                server.close()
                worker.join(5_000)
            }
        }
    }
}

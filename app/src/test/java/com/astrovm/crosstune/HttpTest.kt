package com.astrovm.crosstune

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.SyncFailedException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class HttpTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun appClientLimitsHowLongACallTakes() {
        assertEquals(20_000, httpClient().callTimeoutMillis)
    }

    @Test
    fun downloadClientSetsBoundedCallConnectAndReadTimeouts() {
        assertEquals(DOWNLOAD_PROGRESS_WINDOW_MS, DOWNLOAD_READ_TIMEOUT_MS)
        assertEquals(23_166_510L, downloadCallTimeoutMs(UniDic.SIZE))
        assertEquals(16_096_336L, downloadCallTimeoutMs(WhisperModel.SIZE))
        assertEquals(60_000L, downloadCallTimeoutMs(60L))
        assertEquals(60_000L, downloadCallTimeoutMs(80_000L))
        assertEquals(60_001L, downloadCallTimeoutMs(80_002L))

        val shared = httpClient()
        val download = shared.downloadClient(UniDic.SIZE, { true }, DOWNLOAD_READ_TIMEOUT_MS)
        assertEquals(23_166_510, download.callTimeoutMillis)
        assertEquals(20_000, download.connectTimeoutMillis)
        assertEquals(60_000, download.readTimeoutMillis)
        assertSame(shared.connectionPool, download.connectionPool)
        assertSame(shared.dispatcher, download.dispatcher)
        assertEquals(20_000, shared.callTimeoutMillis)

        val before = downloadClockMs()
        Thread.sleep(5)
        assertTrue(downloadClockMs() > before)
    }

    @Test
    fun productionDownloadPathSetsBoundedCallConnectAndReadTimeouts() = runBlocking {
        val body = "timeout-check".toByteArray()
        var seenConnectMs = -1
        var seenReadMs = -1
        var seenCallNanos = -1L
        val client = httpClient().newBuilder().addInterceptor { chain ->
            seenConnectMs = chain.connectTimeoutMillis()
            seenReadMs = chain.readTimeoutMillis()
            seenCallNanos = chain.call().timeout().timeoutNanos()
            FakeSpotify.image(chain.request(), body)
        }.build()
        val model = WhisperModel(client, File(folder.root, "prod-timeouts"), { true }, Dispatchers.Unconfined, "https://files.test/model.bin", sha256(body)).file()
        assertNotNull(model)
        assertEquals(20_000, seenConnectMs)
        assertEquals(60_000, seenReadMs)
        assertEquals(TimeUnit.MILLISECONDS.toNanos(downloadCallTimeoutMs(WhisperModel.SIZE)), seenCallNanos)

        val uniDicFile = File(folder.root, "unidic.jar")
        assertTrue(client.fetchChecked("https://files.test/unidic.jar", sha256(body), uniDicFile, UniDic.SIZE, { true }))
        assertEquals(20_000, seenConnectMs)
        assertEquals(60_000, seenReadMs)
        assertEquals(TimeUnit.MILLISECONDS.toNanos(downloadCallTimeoutMs(UniDic.SIZE)), seenCallNanos)
    }

    @Test
    fun aSlowDownloadThatKeepsMovingFinishesPastTheCallTimeout() = runBlocking {
        val chunks = List(4) { "chunk-$it-".toByteArray() }
        val body = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
        val targetDir = File(folder.root, "slow").apply { mkdirs() }
        val file = File(targetDir, "big.bin")
        val client = httpClient().newBuilder()
            .callTimeout(150, TimeUnit.MILLISECONDS)
            .dns { listOf(InetAddress.getByName("127.0.0.1")) }
            .build()
        withSlowServer(
            contentLength = body.size,
            send = { out, done ->
                for ((index, chunk) in chunks.withIndex()) {
                    out.write(chunk)
                    out.flush()
                    if (index < chunks.lastIndex && done.await(80, TimeUnit.MILLISECONDS)) break
                }
            },
        ) { url ->
            val hostUrl = url.replace("127.0.0.1", "download.test")
            assertTrue(
                "Expected a slow-but-moving download to finish past the shared call timeout",
                client.fetchChecked(hostUrl, sha256(body), file, body.size.toLong(), { true }),
            )
        }
        assertArrayEquals(body, file.readBytes())
        assertEquals(listOf("big.bin"), targetDir.list()?.toList().orEmpty())
    }

    @Test
    fun aStalledDownloadFailsAndLeavesNoPartFile() = runBlocking {
        val body = "stalled-download-bytes".toByteArray()
        val targetDir = File(folder.root, "stalled").apply { mkdirs() }
        val file = File(targetDir, "stalled.bin")
        val firstChunkSent = AtomicBoolean(false)
        val firstChunkSeen = CountDownLatch(1)
        val sawWrittenPart = AtomicBoolean(false)
        withSlowServer(
            contentLength = body.size,
            send = { out, done ->
                // Send two chunks gated by a latch so TCP cannot coalesce them and the first is on disk before the second arrives.
                // Marked sent before it's written: once the client reads it, keepGoing must see the mark, however late this thread runs.
                firstChunkSent.set(true)
                out.write(body, 0, 2)
                out.flush()
                if (firstChunkSeen.await(5, TimeUnit.SECONDS)) {
                    out.write(body, 2, 2)
                    out.flush()
                }
                // Wait far past readTimeoutMs; if the timeout did not fire, the rest would arrive and succeed.
                if (!done.await(5_000, TimeUnit.MILLISECONDS)) {
                    out.write(body, 4, body.size - 4)
                    out.flush()
                }
            },
        ) { url ->
            val downloaded = httpClient().fetchChecked(
                url = url,
                sha256 = sha256(body),
                file = file,
                maxBytes = body.size.toLong(),
                keepGoing = {
                    if (targetDir.listFiles()?.any { it.name.endsWith(".part") && it.length() >= 2 } == true) {
                        sawWrittenPart.set(true)
                    }
                    if (firstChunkSent.get()) firstChunkSeen.countDown()
                    true
                },
                readTimeoutMs = 400L,
                clockMs = ::downloadClockMs,
                sync = { it.fd.sync() },
            )
            assertFalse(downloaded)
        }
        assertTrue("Expected non-empty .part file to be written before read timeout fired", sawWrittenPart.get())
        assertFalse(file.exists())
        assertEquals(emptyList<String>(), targetDir.list()?.toList().orEmpty())
    }

    @Test
    fun sustainedProgressBoundFailsATrickleAndAllowsASlowRealLink() = runBlocking {
        // 1 byte every 59 s stays under the 60 s read timeout, so the progress floor must stop it after a minute.
        var trickleNow = 100_000L
        val trickleBody = byteArrayOf(1, 2, 3, 4)
        val trickleClient = steppedClient(listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3), byteArrayOf(4))) {
            trickleNow += 59_000L
        }
        val trickleDir = File(folder.root, "trickle").apply { mkdirs() }
        assertFalse(
            trickleClient.fetchChecked(
                "https://files.test/trickle.bin",
                sha256(trickleBody),
                File(trickleDir, "trickle.bin"),
                maxBytes = 100L,
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { trickleNow },
                sync = { it.fd.sync() },
            ),
        )
        assertEquals(emptyList<String>(), trickleDir.list()?.toList().orEmpty())

        // A 35 s cell handoff silence followed by 120 KB before the 60 s window finishes cleanly.
        var handoffNow = 100_000L
        val handoffChunk = ByteArray(60_000) { 7 }
        val handoffBody = handoffChunk + handoffChunk
        var handoffStep = 0
        val handoffClient = steppedClient(listOf(handoffChunk, handoffChunk)) {
            handoffNow += if (handoffStep++ == 0) 35_000L else 25_000L
        }
        val handoffFile = File(folder.root, "handoff.bin")
        assertTrue(
            handoffClient.fetchChecked(
                "https://files.test/handoff.bin",
                sha256(handoffBody),
                handoffFile,
                maxBytes = handoffBody.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { handoffNow },
                sync = { it.fd.sync() },
            ),
        )
        assertArrayEquals(handoffBody, handoffFile.readBytes())

        // One byte shy of the 2 KB/s floor at the exact 60 s window boundary fails.
        var shortNow = 100_000L
        val shortBytes = ByteArray(119_999) { 1 }
        val shortClient = steppedClient(listOf(shortBytes)) { shortNow += 60_000L }
        val shortDir = File(folder.root, "short").apply { mkdirs() }
        assertFalse(
            shortClient.fetchChecked(
                "https://files.test/short.bin",
                sha256(shortBytes),
                File(shortDir, "short.bin"),
                maxBytes = shortBytes.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { shortNow },
                sync = { it.fd.sync() },
            ),
        )
        assertEquals(emptyList<String>(), shortDir.list()?.toList().orEmpty())

        // Meeting the exact 2 KB/s floor across two 60 s windows succeeds.
        var steadyNow = 100_000L
        val half = ByteArray(120_000) { 2 }
        val steadyBody = half + half
        val steadyClient = steppedClient(listOf(half, half)) { steadyNow += 60_000L }
        val steadyFile = File(folder.root, "steady.bin")
        assertTrue(
            steadyClient.fetchChecked(
                "https://files.test/steady.bin",
                sha256(steadyBody),
                steadyFile,
                maxBytes = steadyBody.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { steadyNow },
                sync = { it.fd.sync() },
            ),
        )
        assertArrayEquals(steadyBody, steadyFile.readBytes())

        // Bursting 250 KB in minute 1 cannot carry a 1-byte trickle through minute 2 once the window resets at 60 s.
        var burstNow = 100_000L
        val burst = ByteArray(250_000) { 3 }
        val burstThenTrickle = burst + byteArrayOf(4)
        val burstClient = steppedClient(listOf(burst, byteArrayOf(4))) { burstNow += 60_000L }
        val burstDir = File(folder.root, "burst").apply { mkdirs() }
        assertFalse(
            burstClient.fetchChecked(
                "https://files.test/burst.bin",
                sha256(burstThenTrickle),
                File(burstDir, "burst.bin"),
                maxBytes = burstThenTrickle.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { burstNow },
                sync = { it.fd.sync() },
            ),
        )
        assertEquals(emptyList<String>(), burstDir.list()?.toList().orEmpty())
    }

    @Test
    fun aSteadyEdgeSpeedLinkFinishes() = runBlocking {
        // 12 KB/s (~96 kbit/s, real EDGE goodput) moves 720 KB per 60 s window and must finish.
        var now = 100_000L
        val minuteBytes = ByteArray(720_000) { 5 }
        val body = minuteBytes + minuteBytes
        val client = steppedClient(listOf(minuteBytes, minuteBytes)) { now += 60_000L }
        val file = File(folder.root, "edge.bin")
        assertTrue(
            "Expected a steady 12 KB/s EDGE download to finish",
            client.fetchChecked(
                "https://files.test/edge.bin",
                sha256(body),
                file,
                maxBytes = body.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = { now },
                sync = { it.fd.sync() },
            ),
        )
        assertArrayEquals(body, file.readBytes())
        assertTrue(
            "Total callTimeout must allow a 12 KB/s EDGE download of UniDic",
            downloadCallTimeoutMs(UniDic.SIZE) >= UniDic.SIZE * 1_000L / 12_000L,
        )
    }

    @Test
    fun aFinishedDownloadReturnsAtOnce() = runBlocking {
        // Done, nothing's left waiting on it: the hook that stops the call if it's cancelled goes too.
        val body = "quick-bytes".toByteArray()
        val file = File(folder.root, "quick.bin")
        val client = FakeSpotify().apply { handler = { FakeSpotify.image(it, body) } }.client()
        assertTrue(withTimeout(5_000) { client.fetchChecked("https://files.test/quick.bin", sha256(body), file, body.size.toLong(), { true }) })
        assertArrayEquals(body, file.readBytes())
    }

    @Test
    fun fetchCheckedSyncsThePartFileBeforeRenamingIt() = runBlocking {
        val body = "durable-bytes".toByteArray()
        val dir = File(folder.root, "sync").apply { mkdirs() }
        val file = File(dir, "model.bin")
        val client = FakeSpotify().apply { handler = { FakeSpotify.image(it, body) } }.client()
        var syncs = 0
        var targetExistedDuringSync = true
        var fdValidDuringSync = false
        assertTrue(
            client.fetchChecked(
                "https://files.test/model.bin",
                sha256(body),
                file,
                body.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = ::downloadClockMs,
                sync = { out ->
                    syncs++
                    targetExistedDuringSync = file.exists()
                    fdValidDuringSync = out.fd.valid()
                    out.fd.sync()
                },
            ),
        )
        assertEquals(1, syncs)
        assertFalse("Part file must be synced before renaming to target", targetExistedDuringSync)
        assertTrue("Output file descriptor must be open when synced", fdValidDuringSync)
        assertArrayEquals(body, file.readBytes())

        // A hash mismatch does not waste an fsync and does not publish the file.
        var badSyncs = 0
        val badFile = File(dir, "bad.bin")
        assertFalse(
            client.fetchChecked(
                "https://files.test/bad.bin",
                "0".repeat(64),
                badFile,
                body.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = ::downloadClockMs,
                sync = { badSyncs++ },
            ),
        )
        assertEquals(0, badSyncs)
        assertFalse(badFile.exists())

        // A sync failure prevents rename and deletes the .part file.
        val failDir = File(folder.root, "sync-fail").apply { mkdirs() }
        val failFile = File(failDir, "fail.bin")
        assertFalse(
            client.fetchChecked(
                "https://files.test/fail.bin",
                sha256(body),
                failFile,
                body.size.toLong(),
                keepGoing = { true },
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                clockMs = ::downloadClockMs,
                sync = { throw SyncFailedException("disk full") },
            ),
        )
        assertFalse(failFile.exists())
        assertEquals(emptyList<String>(), failDir.list()?.toList().orEmpty())
    }

    @Test
    fun stalePartFilesAreRemovedBeforeANewDownload() = runBlocking {
        val body = "fresh-download".toByteArray()
        val targetDir = File(folder.root, "stale").apply { mkdirs() }
        val stalePart = File(targetDir, "part-fresh.bin.leftover.part").apply { writeText("old partial") }
        val legacyPart = File(targetDir, "fresh.bin.part").apply { writeText("legacy partial") }
        val keepNonPart = File(targetDir, "part-other.tmp").apply { writeText("keep") }
        val keepOther = File(targetDir, "other.part").apply { writeText("keep") }
        val file = File(targetDir, "fresh.bin")
        val client = FakeSpotify().apply { handler = { FakeSpotify.image(it, body) } }.client()
        assertTrue(client.fetchChecked("https://files.test/fresh.bin", sha256(body), file, body.size.toLong(), { true }))
        assertFalse("Expected stale leftover .part file to be deleted", stalePart.exists())
        assertFalse("Expected legacy main .part file to be deleted", legacyPart.exists())
        assertTrue(keepNonPart.exists())
        assertTrue(keepOther.exists())
        assertEquals(listOf("fresh.bin", "other.part", "part-other.tmp"), targetDir.list()?.sorted().orEmpty())

        // WhisperModel also sweeps stale and legacy .part files on first use without touching an already published model.
        val whisperDir = File(folder.root, "whisper-stale").apply { mkdirs() }
        val publishedModel = File(whisperDir, "ggml-tiny-q5_1.bin").apply { writeBytes(body) }
        val whisperStale = File(whisperDir, "part-ggml-tiny-q5_1.bin.old.part").apply { writeText("old") }
        val whisperLegacy = File(whisperDir, "ggml-tiny-q5_1.bin.part").apply { writeText("legacy") }
        val found = WhisperModel(FakeSpotify().client(), whisperDir, { false }, Dispatchers.Unconfined, "https://files.test/model.bin", sha256(body)).file()
        assertEquals(publishedModel, found)
        assertFalse("Expected WhisperModel to sweep stale .part files on first use", whisperStale.exists())
        assertFalse("Expected WhisperModel to sweep legacy main .part file on first use", whisperLegacy.exists())
        assertArrayEquals(body, publishedModel.readBytes())
    }

    @Test
    fun storageErrorCreatingPartFileReturnsFalseInsteadOfThrowing() = runBlocking {
        val blocker = File(folder.root, "not-a-dir").apply { writeText("x") }
        val client = FakeSpotify()
        assertFalse(client.client().fetchChecked("https://files.test/out.bin", "0".repeat(64), File(blocker, "out.bin"), 100L, { true }))
        assertEquals(emptyList<String>(), client.requestedUrls)
    }

    @Test
    fun fetchCheckedClosesResponseAndOutputFileOnEveryPath() = runBlocking {
        val bytes = "tracked-body".toByteArray()
        val okBody = TrackingBody(bytes)
        val okClient = FakeSpotify().apply { handler = { trackingResponse(it, okBody, code = 200) } }.client()
        val okFile = File(folder.root, "ok.bin")
        assertTrue(okClient.fetchChecked("https://files.test/ok.bin", sha256(bytes), okFile, bytes.size.toLong(), { true }))
        assertTrue(okBody.closed)
        assertNoOpenFiles(folder.root)

        val errorBody = TrackingBody(bytes)
        val errorClient = FakeSpotify().apply { handler = { trackingResponse(it, errorBody, code = 404) } }.client()
        assertFalse(errorClient.fetchChecked("https://files.test/missing.bin", sha256(bytes), File(folder.root, "missing.bin"), bytes.size.toLong(), { true }))
        assertTrue(errorBody.closed)
        assertNoOpenFiles(folder.root)

        val brokenBody = TrackingBody(bytes, failOnRead = true)
        val brokenClient = FakeSpotify().apply { handler = { trackingResponse(it, brokenBody, code = 200) } }.client()
        assertFalse(brokenClient.fetchChecked("https://files.test/broken.bin", sha256(bytes), File(folder.root, "broken.bin"), bytes.size.toLong(), { true }))
        assertTrue(brokenBody.closed)
        assertNoOpenFiles(folder.root)
    }

    @Test
    fun cancellingADownloadStopsTheTransferAndCleansUpItsPartFile() = runBlocking {
        val body = "cancel-me-after-first-chunk".toByteArray()
        val dir = File(folder.root, "cancel").apply { mkdirs() }
        val file = File(dir, "ggml-tiny-q5_1.bin")
        val releaseServer = CountDownLatch(1)
        val cancelledWithException = AtomicBoolean(false)
        withSlowServer(
            contentLength = body.size,
            send = { out, done ->
                out.write(body, 0, 4)
                out.flush()
                done.await(5_000, TimeUnit.MILLISECONDS)
                releaseServer.await(5_000, TimeUnit.MILLISECONDS)
            },
        ) { url ->
            val job = launch(Dispatchers.IO) {
                try {
                    httpClient().fetchChecked(url, sha256(body), file, body.size.toLong(), { true })
                } catch (e: CancellationException) {
                    cancelledWithException.set(true)
                    throw e
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < deadline) {
                if (dir.listFiles()?.any { it.name.endsWith(".part") && it.length() >= 4 } == true) break
                Thread.sleep(10)
            }
            assertTrue("Expected a non-empty .part file before cancelling", dir.listFiles()?.any { it.name.endsWith(".part") && it.length() >= 4 } == true)
            try {
                withTimeout(1_000) { job.cancelAndJoin() }
            } finally {
                releaseServer.countDown()
            }
        }
        assertTrue("Expected cancelled download to propagate CancellationException", cancelledWithException.get())
        assertEquals(emptyList<String>(), dir.list()?.toList().orEmpty())

        // A retry after cancellation succeeds cleanly on the same destination.
        val retryClient = FakeSpotify().apply { handler = { FakeSpotify.image(it, body) } }.client()
        val retried = WhisperModel(retryClient, dir, { true }, Dispatchers.Unconfined, "https://files.test/model.bin", sha256(body)).file()
        assertNotNull(retried)
        assertArrayEquals(body, checkNotNull(retried).readBytes())
    }

    @Test
    fun twoConcurrentDownloadsOfTheSameFileDoNotCorruptEachOther() = runBlocking {
        val body = "0123456789abcdef-the-rest-of-the-valid-download".toByteArray()
        val targetDir = File(folder.root, "concurrent").apply { mkdirs() }
        val file = File(targetDir, "same.bin")
        val aWrotePrefix = CountDownLatch(1)
        val bDone = CountDownLatch(1)
        val calls = AtomicInteger(0)
        val fake = FakeSpotify().apply {
            handler = { request ->
                val attempt = calls.incrementAndGet()
                val source = if (attempt == 1) {
                    var step = 0
                    object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = when (step++) {
                            0 -> {
                                sink.write(body, 0, 16)
                                16L
                            }
                            1 -> {
                                aWrotePrefix.countDown()
                                assertTrue(bDone.await(5, TimeUnit.SECONDS))
                                val rest = body.size - 16
                                sink.write(body, 16, rest)
                                rest.toLong()
                            }
                            else -> -1L
                        }
                        override fun timeout() = Timeout.NONE
                        override fun close() = Unit
                    }
                } else {
                    var step = 0
                    object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = when (step++) {
                            0 -> {
                                sink.write(ByteArray(4))
                                4L
                            }
                            else -> throw IOException("stalled second attempt")
                        }
                        override fun timeout() = Timeout.NONE
                        override fun close() = Unit
                    }
                }
                trackingResponse(request, source.buffer().asResponseBody("application/octet-stream".toMediaType(), -1L), 200)
            }
        }
        val client = fake.client()
        val firstResult = AtomicBoolean(false)
        val first = launch(Dispatchers.IO) {
            firstResult.set(client.fetchChecked("https://files.test/same.bin", sha256(body), file, body.size.toLong(), { true }))
        }
        assertTrue(aWrotePrefix.await(5, TimeUnit.SECONDS))
        // A stale leftover in the same folder is swept by the second try, while the first try's live .part survives.
        val stalePart = File(targetDir, "part-same.bin.crashed.part").apply { writeText("stale") }
        assertFalse(client.fetchChecked("https://files.test/same.bin", sha256(body), file, body.size.toLong(), { true }))
        assertFalse("Expected second try to sweep stale .part file", stalePart.exists())
        bDone.countDown()
        first.join()
        assertTrue("First download should succeed cleanly despite overlapping failed try", firstResult.get())
        assertTrue(file.isFile)
        assertArrayEquals(body, file.readBytes())
        assertEquals(listOf("same.bin"), targetDir.list()?.toList().orEmpty())
    }

    @Test
    fun anOversizedDownloadStopsWithoutReadingPastTheLimit() = runBlocking {
        // Declared Content-Length past the limit fails before reading a single byte of the body.
        val declaredTooBig = TrackingBody("too-big".toByteArray(), declaredLength = 100L)
        val headerClient = FakeSpotify().apply { handler = { trackingResponse(it, declaredTooBig, code = 200) } }.client()
        val headerDir = File(folder.root, "oversized-header").apply { mkdirs() }
        assertFalse(headerClient.fetchChecked("https://files.test/too-big.bin", "0".repeat(64), File(headerDir, "out.bin"), maxBytes = 99L, { true }))
        assertFalse("Expected response rejected by Content-Length not to read its body", declaredTooBig.readCalled)
        assertTrue(declaredTooBig.closed)
        assertEquals(emptyList<String>(), headerDir.list()?.toList().orEmpty())

        // Chunked response without Content-Length stops as soon as bytes read cross the cap.
        val bytesRead = AtomicLong(0)
        val limit = WhisperModel.SIZE
        val fake = FakeSpotify().apply {
            handler = { request ->
                val chunk = ByteArray(64 * 1024)
                val source = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val soFar = bytesRead.get()
                        if (soFar >= limit + 2_000_000L) return -1L
                        val n = minOf(chunk.size.toLong(), byteCount).toInt()
                        sink.write(chunk, 0, n)
                        bytesRead.addAndGet(n.toLong())
                        return n.toLong()
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }
                trackingResponse(request, source.buffer().asResponseBody("application/octet-stream".toMediaType(), -1L), 200)
            }
        }
        val dir = File(folder.root, "oversized")
        assertNull(WhisperModel(fake.client(), dir, { true }, Dispatchers.Unconfined, "https://files.test/huge.bin", "0".repeat(64)).file())
        assertTrue("Read ${bytesRead.get()} bytes, well past the model size cap $limit", bytesRead.get() <= limit + 64 * 1024)
        assertEquals(emptyList<String>(), dir.list()?.toList().orEmpty())
    }

    @Test
    fun anAutomaticDownloadStopsIfTheNetworkBecomesMetered() = runBlocking {
        // Already metered before starting: no request is sent at all.
        val unused = FakeSpotify()
        assertFalse(unused.client().fetchChecked("https://files.test/never.bin", "0".repeat(64), File(folder.root, "never.bin"), 100L, { false }))
        assertEquals(emptyList<String>(), unused.requestedUrls)

        // Wi-Fi drops to mobile data right before an HTTP 302 redirect to another host: DNS is blocked before any socket opens.
        val body = "metered-handoff-model-bytes".toByteArray()
        val loopbackDns = httpClient().newBuilder().dns { listOf(InetAddress.getByName("127.0.0.1")) }.build()
        for (redirectHost in listOf("cdn.test", "127.0.0.1")) {
            val unmetered = AtomicBoolean(true)
            val cdnConnected = AtomicBoolean(false)
            val cdnRequested = AtomicBoolean(false)
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker = thread(name = "MeteredRedirectServer", isDaemon = true) {
                    try {
                        repeat(2) { attempt ->
                            server.accept().use { socket ->
                                if (attempt > 0) cdnConnected.set(true)
                                val reader = socket.getInputStream().bufferedReader()
                                val requestLine = reader.readLine().orEmpty()
                                while (true) {
                                    val line = reader.readLine()
                                    if (line.isNullOrEmpty()) break
                                }
                                val out = socket.getOutputStream()
                                if (requestLine.startsWith("GET /start ")) {
                                    unmetered.set(false)
                                    val location = "http://$redirectHost:${server.localPort}/cdn/model.bin"
                                    out.write("HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.flush()
                                } else if (requestLine.startsWith("GET /cdn/")) {
                                    cdnRequested.set(true)
                                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    out.write(body)
                                    out.flush()
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // Expected when the test closes the server because the redirect was blocked.
                    }
                }
                try {
                    val dir = File(folder.root, "metered-redirect-$redirectHost")
                    val result = WhisperModel(
                        loopbackDns,
                        dir,
                        mayFetch = { unmetered.get() },
                        ioDispatcher = Dispatchers.IO,
                        url = "http://127.0.0.1:${server.localPort}/start",
                        sha256 = sha256(body),
                    ).file()
                    assertNull("Expected automatic download to stop when Wi-Fi dropped before redirect to $redirectHost", result)
                    assertFalse("Redirect HTTP request to $redirectHost should not have been sent on a metered network", cdnRequested.get())
                    if (redirectHost != "127.0.0.1") {
                        assertFalse("Redirect to hostname $redirectHost should stop before opening a TCP socket", cdnConnected.get())
                    }
                    assertEquals(emptyList<String>(), dir.list()?.toList().orEmpty())
                } finally {
                    server.close()
                    worker.join(5_000)
                }
            }
        }

        // Network flips to metered mid-body: copy stops without reading further chunks.
        val bodyAllowed = AtomicBoolean(true)
        val thirdChunkRead = AtomicBoolean(false)
        val midBodyClient = FakeSpotify().apply {
            handler = { request ->
                var step = 0
                val source = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long = when (step++) {
                        0 -> {
                            sink.write(body, 0, 8)
                            bodyAllowed.set(false)
                            8L
                        }
                        1 -> {
                            sink.write(body, 8, 8)
                            8L
                        }
                        else -> {
                            thirdChunkRead.set(true)
                            -1L
                        }
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }
                trackingResponse(request, source.buffer().asResponseBody("application/octet-stream".toMediaType(), -1L), 200)
            }
        }.client()
        val midDir = File(folder.root, "metered-mid")
        assertNull(WhisperModel(midBodyClient, midDir, { bodyAllowed.get() }, Dispatchers.Unconfined, "https://files.test/mid.bin", sha256(body)).file())
        assertFalse(thirdChunkRead.get())
        assertEquals(emptyList<String>(), midDir.list()?.toList().orEmpty())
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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Fake client that streams [chunks] and calls [onChunk] as each chunk finishes being delivered. */
    private fun steppedClient(chunks: List<ByteArray>, onChunk: () -> Unit) = FakeSpotify().apply {
        handler = { request ->
            var index = 0
            var offset = 0
            val source = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (index >= chunks.size) return -1L
                    val chunk = chunks[index]
                    val n = minOf(chunk.size - offset, byteCount.toInt())
                    sink.write(chunk, offset, n)
                    offset += n
                    if (offset == chunk.size) {
                        index++
                        offset = 0
                        onChunk()
                    }
                    return n.toLong()
                }
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }
            trackingResponse(request, source.buffer().asResponseBody("application/octet-stream".toMediaType(), -1L), 200)
        }
    }.client()

    private fun trackingResponse(request: Request, body: ResponseBody, code: Int): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Status $code")
        .body(body)
        .build()

    private class TrackingBody(
        bytes: ByteArray,
        failOnRead: Boolean = false,
        declaredLength: Long = if (failOnRead) -1L else bytes.size.toLong(),
    ) : ResponseBody() {
        var closed = false
            private set
        var readCalled = false
            private set

        private val bodySource: BufferedSource = object : ForwardingSource(Buffer().write(bytes)) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                readCalled = true
                if (failOnRead) throw IOException("stream reset")
                return super.read(sink, byteCount)
            }
        }.buffer()

        private val length = declaredLength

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
    private inline fun withSlowServer(
        contentLength: Int,
        crossinline send: (OutputStream, CountDownLatch) -> Unit,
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

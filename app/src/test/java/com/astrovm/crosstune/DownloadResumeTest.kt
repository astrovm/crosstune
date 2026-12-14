package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat

@RunWith(RobolectricTestRunner::class)
class DownloadResumeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bytes = ByteArray(66_000) { (it % 251).toByte() }
    private val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private val url = "https://files.test/model.bin"
    private val dir get() = folder.root
    private val fake = FakeSpotify()
    private val ranges = mutableListOf<String?>()
    private var sent = 0L

    private fun model() = WhisperModel(fake.client(), dir, { true }, Dispatchers.Unconfined, url, hash)

    /** Count what the client actually reads, including the bytes before a connection drops. */
    private fun serve(
        from: Int,
        until: Int = bytes.size,
        broken: Boolean = false,
        payload: ByteArray = bytes,
        length: Long = (payload.size - from).toLong(),
        range: String? = if (from == 0) null else "bytes $from-${payload.lastIndex}/${payload.size}",
        code: Int = if (from == 0) 200 else 206,
        encoding: String? = null,
    ) {
        fake.handler = { request ->
            assertEquals("identity", request.header("Accept-Encoding"))
            ranges += request.header("Range")
            val source = object : ForwardingSource(Buffer().write(payload, from, until - from)) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val count = super.read(sink, byteCount)
                    if (count > 0) sent += count
                    if (count == -1L && broken) throw IOException("stream reset")
                    return count
                }
            }
            FakeSpotify.image(request, byteArrayOf(), code).newBuilder()
                .apply {
                    if (range != null) header("Content-Range", range)
                    if (encoding != null) header("Content-Encoding", encoding)
                }
                .body(source.buffer().asResponseBody(contentLength = length)).build()
        }
    }

    @Test
    fun aNewModelInstanceResumesAfterEachDropAndReadsEveryByteOnlyOnce() = runBlocking {
        serve(0, 40_000, broken = true)
        assertNull(model().file())
        assertNull(model().ready())
        serve(40_000, 55_000, broken = true)
        assertNull(model().file())
        assertEquals(listOf(null, "bytes=40000-"), ranges)
        serve(55_000)
        val model = checkNotNull(model().file())
        assertArrayEquals(bytes, model.readBytes())
        assertEquals(listOf(null, "bytes=40000-", "bytes=55000-"), ranges)
        assertEquals(66_000L, sent)
        assertEquals(listOf(model), dir.listFiles()?.toList())
    }

    @Test
    fun uniDicResumesThroughStartupCleanupAndANewTemporaryJarName() = runBlocking {
        val jar = TestUniDic.jar.readBytes()
        val room = 250L * 1024 * 1024
        var free = room
        fun dictionary() = UniDic(fake.client(), dir, { true }, Dispatchers.Unconfined, availableSpace = { free })
        serve(0, 30_000_000, broken = true, payload = jar)
        assertNull(dictionary().tokenizer(fetch = true))
        UniDic.sweepStale(dir)
        assertNull(dictionary().tokenizer(fetch = false))
        free -= 30_000_001
        assertNull(dictionary().tokenizer(fetch = true))
        assertEquals(1, ranges.size)
        free++ // The remaining space plus the saved part now exactly covers the storage budget.
        serve(30_000_000, jar.size, payload = jar)
        val tokenizer = checkNotNull(dictionary().tokenizer(fetch = true))
        assertEquals("コボシ", tokenizer.tokenize("溢した").first().pronunciation)
        assertEquals(listOf(null, "bytes=30000000-"), ranges)
        assertEquals(UniDic.SIZE, sent)
        assertEquals(listOf("files"), dir.list()?.toList())
    }

    private suspend fun interrupt(): File {
        serve(0, 40_000, broken = true)
        assertNull(model().file())
        return checkNotNull(dir.listFiles()).single().also { assertEquals(40_000L, it.length()) }
    }

    @Test
    fun anIgnoredRangeUsesTheFullAnswerWithoutAnExtraRequest() = runBlocking {
        interrupt()
        serve(0)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals(listOf(null, "bytes=40000-"), ranges)
        assertEquals(106_000L, sent)
    }

    @Test
    fun aFailedRequestKeepsThePrefixAndAMeteredNetworkWaitsForAnExplicitRequest() = runBlocking {
        val part = interrupt()
        serve(0, code = 503)
        assertNull(model().file())
        assertEquals(40_000L, part.length())
        val metered = WhisperModel(fake.client(), dir, { false }, Dispatchers.Unconfined, url, hash)
        assertNull(metered.file())
        assertEquals(2, ranges.size)
        serve(40_000)
        assertArrayEquals(bytes, checkNotNull(metered.fetchAnyway()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", "bytes=40000-"), ranges)
        assertEquals(66_000L, sent)
    }

    @Test
    fun theNextAttemptStartsCleanIfTheSavedBytesWereCorrupt() = runBlocking {
        val part = interrupt()
        part.writeBytes(ByteArray(40_000))
        serve(40_000)
        assertNull(model().file())
        assertFalse(part.exists())
        serve(0)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", null), ranges)
    }

    @Test
    fun aDifferentUrlOrHashEvenOnTheSameHostDropsTheOldBytes() = runBlocking {
        for ((newUrl, newHash) in listOf("$url?v=2" to hash, url to "0".repeat(64))) {
            val part = interrupt()
            serve(0, code = 503)
            assertNull(WhisperModel(fake.client(), dir, { true }, Dispatchers.Unconfined, newUrl, newHash).file())
            assertNull(ranges.last())
            assertFalse(part.exists())
        }
    }

    @Test
    fun invalidRangesAreRejectedBeforeTheBodyAndCannotPoisonAnotherTry() = runBlocking {
        val invalid = listOf(
            null, "not a byte range", "bytes 39999-65999/66000", "bytes 40001-65999/66000",
            "bytes 40000-65998/66000", "bytes 40000-65999/*", "bytes 40000-65999/66001",
            "bytes 40000-66000/66001", "bytes 40000-65999/999999999999999999999",
            "bytes 40000-32152673/32152674", "bytes 40000-39999/40000"
        )
        for (range in invalid) {
            val part = interrupt()
            val before = sent
            serve(40_000, range = range, length = -1)
            assertNull(range, model().file())
            assertFalse(range, part.exists())
            assertEquals(range, before, sent)
        }
        for (status in listOf(416, 206)) {
            val part = interrupt()
            val before = sent
            serve(40_000, code = status, length = 25_999)
            assertNull(model().file())
            assertFalse(part.exists())
            assertEquals(before, sent)
        }
        serve(0, code = 206, range = "bytes 0-65999/66000")
        assertNull(model().file())
        assertNull(ranges.last())
    }

    @Test
    fun theFirstReportedTotalMustLeaveRoomForAtLeastOneMoreByte() = runBlocking {
        serve(0, 40_000, broken = true, length = -1)
        assertNull(model().file())
        serve(40_000, range = "bytes 40000-39999/40000", length = -1)
        assertNull(model().file())
        assertEquals(40_000L, sent)
        assertEquals(emptyList<String>(), dir.list()?.toList())
    }

    @Test
    fun onlyOneRecentPrefixSmallerThanTheExpectedFileSurvivesARestart() = runBlocking {
        for (size in listOf(0L, 66_000L, 66_001L, WhisperModel.SIZE + 1)) {
            val part = interrupt()
            java.io.RandomAccessFile(part, "rw").use { it.setLength(size) }
            serve(0, code = 404)
            assertNull(model().file())
            assertNull(ranges.last())
            assertFalse(part.exists())
        }
        val expired = interrupt()
        assertTrue(expired.setLastModified(1L))
        serve(0, code = 404)
        assertNull(model().file())
        assertNull(ranges.last())
        assertFalse(expired.exists())

        val best = interrupt()
        val other = File(dir, best.name.replace(".66000.part", "1.66000.part"))
        other.writeBytes(ByteArray(123))
        serve(40_000)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals("bytes=40000-", ranges.last())
        assertFalse(other.exists())
    }

    @Test
    fun aShortBodyCanResumeEvenWithoutALengthHeader() = runBlocking {
        serve(0, 20_000, broken = true, length = -1)
        assertNull(model().file())
        serve(20_000, 40_000, length = -1)
        assertNull(model().file())
        serve(40_000, length = -1)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals(listOf(null, "bytes=20000-", "bytes=40000-"), ranges)
        assertEquals(66_000L, sent)
    }

    @Test
    fun aResumedTransferStillHasToMeetTheSpeedFloorWithNewBytesAlone() = runBlocking {
        val payload = ByteArray(180_000)
        serve(0, 120_000, broken = true, payload = payload)
        assertNull(model().file())
        serve(120_000, payload.size, payload = payload)
        var now = 0L
        val file = File(dir, "weights")
        assertFalse(fake.client().fetchChecked(url, hash, file, payload.size.toLong(), { true }, clockMs = { now.also { now += 60_000 } }))
        assertFalse(file.exists())
        assertEquals("bytes=120000-", ranges.last())
        assertTrue(sent <= 120_000L + 8192)
        assertEquals(120_000L, checkNotNull(dir.listFiles()).single().length())
    }

    @Test
    fun aCompleteFileInterruptedDuringSyncIsCheckedAndSyncedAgainWithoutDownloading() = runBlocking {
        val file = File(dir, "weights")
        for (length in listOf(-1L, 66_000L)) {
            serve(0, length = length)
            val transfer = launch {
                fake.client().fetchChecked(url, hash, file, 70_000L, { true }, sync = { cancel() }, resumeOnCancel = true)
            }
            transfer.join()
            assertTrue(transfer.isCancelled)
            assertFalse(file.exists())
            val requests = ranges.size
            val part = checkNotNull(dir.listFiles()).single()
            assertArrayEquals(bytes, part.readBytes())
            var synced = false
            assertTrue(fake.client().fetchChecked(url, hash, file, 70_000L, { true }, sync = { synced = true }, resumeOnCancel = true))
            assertTrue(synced)
            assertEquals(requests, ranges.size)
            assertArrayEquals(bytes, file.readBytes())
            assertFalse(part.exists())
            assertTrue(file.delete())
        }
    }

    @Test
    fun aMeteredSwitchDuringSyncWaitsForPermissionToUseTheCompleteFile() = runBlocking {
        val file = File(dir, "weights")
        var allowed = true
        serve(0)
        assertFalse(fake.client().fetchChecked(url, hash, file, 66_000L, { allowed }, sync = { allowed = false }, resumeOnCancel = true))
        assertFalse(file.exists())
        assertFalse(fake.client().fetchChecked(url, hash, file, 66_000L, { allowed }, resumeOnCancel = true))
        assertFalse(file.exists())
        allowed = true
        assertTrue(fake.client().fetchChecked(url, hash, file, 66_000L, { allowed }, resumeOnCancel = true))
        assertEquals(66_000L, sent)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun aCompletedPartThatChangedOnDiskIsReplacedWithAFreshDownload() = runBlocking {
        val part = interrupt()
        part.writeBytes(ByteArray(bytes.size))
        serve(0)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertFalse(part.exists())
        assertEquals(listOf(null, null), ranges)
    }

    @Test
    fun neitherCompressedNorAmbiguousBytesAreUsedAsAPrefix() = runBlocking {
        serve(0, encoding = "gzip")
        assertNull(model().file())
        serve(0, range = "bytes 0-65999/66000")
        assertNull(model().file())
        assertEquals(0L, sent)
        serve(0, encoding = "identity")
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
    }

    @Test
    fun anUnusableAnswerToARangeLetsTheNextTryRequestTheWholeFile() = runBlocking {
        for (code in listOf(206, 200)) {
            interrupt()
            if (code == 206) serve(40_000, encoding = "gzip") else serve(40_000, code = 200)
            assertNull(model().file())
            assertEquals("bytes=40000-", ranges.last())
            serve(0)
            val file = checkNotNull(model().file())
            assertNull(ranges.last())
            assertArrayEquals(bytes, file.readBytes())
            assertTrue(file.delete())
        }
    }

    @Test
    fun aCleanEmptyRangeDoesNotTrapTheDownloadAtTheSameOffset() = runBlocking {
        val part = interrupt()
        serve(40_000, 40_000, length = -1)
        assertNull(model().file())
        assertFalse(part.exists())
        serve(0)
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", null), ranges)
    }

    @Test
    fun anExtraIdentityHeaderCannotMakeGzipSafeToAppend() = runBlocking {
        interrupt()
        serve(40_000, 45_000, broken = true, encoding = "gzip")
        val compressed = fake.handler
        fake.handler = { request -> compressed(request).newBuilder().addHeader("Content-Encoding", "identity").build() }
        assertNull(model().file())
        assertEquals(40_000L, sent)
        assertTrue(dir.list().orEmpty().isEmpty())
        serve(0, encoding = "IDENTITY")
        assertArrayEquals(bytes, checkNotNull(model().file()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", null), ranges)
    }

    @Test
    fun askingForTheModelTakesOverTheBytesOfAnAutomaticDownload() = runBlocking {
        val part = interrupt()
        val model = model()
        val automatic = launch {
            val transfer = this
            fake.handler = { request ->
                ranges += request.header("Range")
                transfer.cancel()
                throw IOException("Replaced by a download by hand")
            }
            model.file()
        }
        automatic.join()
        assertTrue(automatic.isCancelled)
        assertEquals(40_000L, part.length())
        serve(40_000)
        assertArrayEquals(bytes, checkNotNull(model.fetchAnyway()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", "bytes=40000-"), ranges)
        assertEquals(66_000L, sent)
    }

    @Test
    fun closingTheAppDuringAManualDownloadKeepsItsBytes() = runBlocking {
        val part = interrupt()
        val manual = launch {
            val transfer = this
            fake.handler = { request ->
                ranges += request.header("Range")
                transfer.cancel()
                throw IOException("App closed")
            }
            model().fetchAnyway()
        }
        manual.join()
        assertTrue(manual.isCancelled)
        assertEquals(40_000L, part.length())
        serve(40_000)
        assertArrayEquals(bytes, checkNotNull(model().fetchAnyway()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", "bytes=40000-"), ranges)
    }

    @Test
    fun closingTheAppDuringADictionaryDownloadKeepsItsBytes() = runBlocking {
        fun dictionary() = UniDic(fake.client(), dir, { true }, Dispatchers.Unconfined, url, hash, room = 0)
        serve(0, 40_000, broken = true)
        assertNull(dictionary().tokenizer(fetch = true))
        val part = checkNotNull(dir.listFiles()).single()
        val retry = launch {
            val transfer = this
            fake.handler = { request ->
                ranges += request.header("Range")
                transfer.cancel()
                throw IOException("App closed")
            }
            dictionary().tokenizer(fetch = true)
        }
        retry.join()
        assertTrue(retry.isCancelled)
        assertEquals(40_000L, part.length())
        serve(40_000, 50_000, broken = true)
        assertNull(dictionary().tokenizer(fetch = true))
        assertEquals(50_000L, part.length())
        assertEquals(listOf(null, "bytes=40000-", "bytes=40000-"), ranges)
    }

    @Test
    fun dismissingWhileTheAutomaticDownloadStillOwnsThePrefixDiscardsIt() = runBlocking {
        val part = interrupt()
        val model = model()
        val owner = this
        lateinit var manual: Job
        val automatic = launch {
            val transfer = this
            fake.handler = { request ->
                ranges += request.header("Range")
                // Start the manual request while this one still holds the model's mutex.
                manual = owner.launch(start = CoroutineStart.UNDISPATCHED) { model.fetchAnyway() }
                assertTrue(manual.isActive)
                transfer.cancel()
                manual.cancel(ModelDownloadDismissed())
                throw IOException("Replaced, then dismissed")
            }
            model.file()
        }
        automatic.join()
        manual.join()
        assertTrue(automatic.isCancelled)
        assertTrue(manual.isCancelled)
        assertFalse(part.exists())
        serve(0)
        assertArrayEquals(bytes, checkNotNull(model.fetchAnyway()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", null), ranges)
    }

    @Test
    fun dismissingAManualDownloadRemovesItsPrefix() = runBlocking {
        val part = interrupt()
        val manual = launch {
            val transfer = this
            fake.handler = { request ->
                ranges += request.header("Range")
                transfer.cancel(ModelDownloadDismissed())
                throw IOException("Not now")
            }
            model().fetchAnyway()
        }
        manual.join()
        assertTrue(manual.isCancelled)
        assertEquals("bytes=40000-", ranges.last())
        assertFalse(part.exists())
    }

    @Test
    fun aLateFailureDoesNotLeaveAPartBesideAnInstalledModel() = runBlocking {
        val part = interrupt()
        serve(40_000, until = 41_000, broken = true)
        val interrupted = fake.handler
        fake.handler = { request ->
            serve(0)
            runBlocking { assertArrayEquals(bytes, checkNotNull(model().file()).readBytes()) }
            assertEquals(40_000L, part.length())
            interrupted(request)
        }
        assertNull(model().file())
        val installed = checkNotNull(model().ready())
        assertArrayEquals(bytes, installed.readBytes())
        assertEquals(listOf(installed), dir.listFiles()?.toList())
    }

    @Test
    fun aNetworkChangeDuringPrefixVerificationOrBeforePublicationStopsTheDownload() = runBlocking {
        val part = interrupt()
        serve(40_000)
        var allowed = true
        val handler = fake.handler
        fake.handler = { request -> handler(request).also { allowed = false } }
        val file = File(dir, "weights")
        assertFalse(fake.client().fetchChecked(url, hash, file, 66_000L, { allowed }))
        assertEquals(40_000L, sent)
        assertEquals(40_000L, part.length())
        allowed = true
        serve(40_000)
        assertFalse(fake.client().fetchChecked(url, hash, file, 66_000L, { allowed }, sync = { allowed = false }))
        assertFalse(file.exists())
        assertEquals(66_000L, part.length())
        assertEquals(66_000L, sent)
    }

    @Test
    fun aChunkedRangeMustStillEndAtTheDeclaredTotal() = runBlocking {
        val part = interrupt()
        val longer = bytes + byteArrayOf(1)
        serve(40_000, longer.size, payload = longer, range = "bytes 40000-65999/66000", length = -1)
        assertNull(model().file())
        assertFalse(part.exists())
    }

    @Test
    fun startupRemovesBadMetadataFutureDatesLinksAndAlreadyInstalledDownloads() = runBlocking {
        val part = interrupt()
        fun sibling(total: String) = File(dir, part.name.replace(".66000.part", ".$total.part"))
        val broken = listOf("broken", "-2", "0", "32152674").map { sibling(it).apply { writeText("bad") } }
        val future = sibling("50000").apply {
            writeText("clock changed")
            assertTrue(setLastModified(System.currentTimeMillis() + 60_000))
        }
        val link = sibling("45678")
        Files.createSymbolicLink(link.toPath(), part.toPath())
        val emptyDir = sibling("55555").apply { mkdir() }
        val other = File(dir, "resume-keep.tmp").apply { writeText("keep") }
        WhisperModel.sweepStale(dir, url, hash)
        for (bad in broken + listOf(future, link, emptyDir)) assertFalse(bad.name, bad.exists())
        assertTrue(part.isFile)
        val installed = File(dir, "ggml-tiny-q5_1.bin").apply { writeText("installed") }
        WhisperModel.sweepStale(dir, url, hash)
        assertFalse(part.exists())
        assertEquals("installed", installed.readText())
        assertEquals("keep", other.readText())
    }

    @Test
    fun startupKeepsAOneBytePrefixThroughExactlySevenDays() = runBlocking {
        serve(0, 1, broken = true, length = WhisperModel.SIZE)
        val whisper = WhisperModel(fake.client(), dir, { true }, Dispatchers.Unconfined)
        assertNull(whisper.file())
        val part = checkNotNull(dir.listFiles()).single()
        WhisperModel.sweepStale(dir)
        assertEquals(1L, part.length())
        val parts = DownloadParts(dir, WhisperModel.URL, WhisperModel.SHA256, WhisperModel.SIZE)
        val expires = part.lastModified() + 604_800_000L
        assertEquals(part, parts.sweep(false, part.lastModified()))
        assertEquals(part, parts.sweep(false, expires))
        assertNull(parts.sweep(false, expires + 1))
        assertFalse(part.exists())
    }

    @Test
    fun aSecondTryCannotTakeOrSweepThePrefixWhileTheFirstIsWaiting() = runBlocking {
        val part = interrupt()
        serve(40_000)
        val answer = fake.handler
        fake.handler = { request ->
            serve(0, 15_000, broken = true)
            runBlocking { assertNull(model().file()) }
            assertEquals(40_000L, part.length())
            assertEquals(2, dir.listFiles()?.size)
            answer(request)
        }
        val installed = checkNotNull(model().file())
        assertArrayEquals(bytes, installed.readBytes())
        assertEquals(listOf(null, null, "bytes=40000-"), ranges)
        assertEquals(listOf(installed), dir.listFiles()?.toList())
    }

    @Test
    fun cancellingDuringSyncNeverPublishesAResumedFile() = runBlocking {
        interrupt()
        serve(40_000)
        val file = File(dir, "weights")
        val transfer = launch {
            fake.client().fetchChecked(url, hash, file, 66_000L, { true }, sync = { cancel() })
        }
        transfer.join()
        assertTrue(transfer.isCancelled)
        assertEquals(66_000L, sent)
        assertEquals(emptyList<String>(), dir.list()?.toList())
    }

    @Test
    fun resumeAtAnySplitIncludingTheLastByteHonorsTheExactLimit() = runBlocking {
        val random = kotlin.random.Random(1513)
        val file = File(dir, "weights")
        for (offset in listOf(1, bytes.lastIndex) + List(8) { random.nextInt(1, bytes.size) }) {
            serve(0, offset, broken = true)
            assertNull(model().file())
            serve(offset)
            val before = sent
            assertTrue(fake.client().fetchChecked(url, hash, file, 66_000L, { true }))
            assertEquals("bytes=$offset-", ranges.last())
            assertEquals(66_000L - offset, sent - before)
            assertArrayEquals(bytes, file.readBytes())
            assertTrue(file.delete())
        }
    }

    @Test
    fun aMeteredHandoffDuringAppendSavesOnlyBytesFromTheAllowedNetwork() = runBlocking {
        val part = interrupt()
        serve(40_000)
        val model = WhisperModel(fake.client(), dir, { sent == 40_000L }, Dispatchers.Unconfined, url, hash)
        assertNull(model.file())
        assertTrue(sent in 40_001L until 66_000L)
        assertArrayEquals(bytes.copyOf(40_000), part.readBytes())
        assertArrayEquals(bytes, checkNotNull(model.fetchAnyway()).readBytes())
        assertEquals(listOf(null, "bytes=40000-", "bytes=40000-"), ranges)
    }

    @Test
    fun cancellingMidReadStopsImmediatelyAndKeepsTheSavedPrefix() = runBlocking {
        val part = interrupt()
        serve(40_000)
        val file = File(dir, "weights")
        var reads = 0
        val transfer = launch {
            fake.client().fetchChecked(
                url, hash, file, 66_000L, { true },
                clockMs = {
                    if (reads++ > 0) cancel()
                    0L
                },
                resumeOnCancel = true,
            )
        }
        transfer.join()
        assertTrue(transfer.isCancelled)
        assertFalse(file.exists())
        assertArrayEquals(bytes.copyOf(40_000), part.readBytes())
    }
}

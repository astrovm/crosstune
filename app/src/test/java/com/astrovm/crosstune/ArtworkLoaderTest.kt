package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import java.io.IOException
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Native graphics so undecodable bytes fail the way they do on a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkLoaderTest {

    private val fake = FakeSpotify()
    private val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined)

    @Test
    fun decodesAndCachesAnImage() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }

        val image = loader.load(COVER)
        assertNotNull(image)
        assertEquals(4, checkNotNull(image) { "Expected image to be non-null" }.width)
        assertEquals(image, loader.load(COVER))
        assertEquals(listOf(COVER), fake.requestedUrls)
    }

    @Test
    fun largeCoversAreSampledDown() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(size = 1000)) }
        // Deezer's 1000px covers only ever show at ~100dp, so half size is plenty.
        assertEquals(500, checkNotNull(loader.load(COVER)) { "Expected loader.load(COVER) to be non-null" }.width)
    }

    @Test
    fun failuresMeanNoImage() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(), code = 404) }
        assertNull(loader.load(COVER))

        fake.handler = { request -> FakeSpotify.image(request, "not an image".toByteArray()) }
        assertNull(loader.load(COVER))

        fake.handler = { request -> FakeSpotify.brokenBody(request) }
        assertNull(loader.load(COVER))

        // Nothing is requested for URLs OkHttp can't fetch.
        fake.requestedUrls.clear()
        assertNull(loader.load("data:image/png;base64,AAAA"))
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun aCoverKeptAsAFileLoadsOnlyFromWhereCoversAreKept() = runBlocking {
        val dir = createTempDirectory().toFile()
        val covers = File(dir, ARTWORK_DIR).apply { mkdirs() }
        val kept = File(covers, "playing-1.jpg").apply { writeBytes(FakeSpotify.png()) }
        val elsewhere = File(dir, "other.jpg").apply { writeBytes(FakeSpotify.png()) }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, covers)
        assertEquals(4, checkNotNull(loader.load(kept.toURI().toString())) { "Expected loader.load(kept.toURI().toString()) to be non-null" }.width)
        // Not even through a way around.
        assertNull(loader.load(elsewhere.toURI().toString()))
        assertNull(loader.load("file:${covers.path}/../other.jpg"))
        assertNull(loader.load(File(covers, "gone.jpg").toURI().toString()))
        assertEquals(emptyList<String>(), fake.requestedUrls)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun coversKeptOnDiskLoadWithoutTheNetworkAfterARestart() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        assertNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir).load(COVER))

        // A new loader, like after the app restarts, finds it on disk.
        fake.requestedUrls.clear()
        assertNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir).load(COVER))
        assertEquals(emptyList<String>(), fake.requestedUrls)

        // Only the newest are kept.
        val many = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir)
        repeat(610) { many.load("https://img.example/$it.jpg") }
        assertTrue(checkNotNull(dir.listFiles()) { "Expected dir.listFiles() to be non-null" }.size <= 600)

        // A cover that can't be saved still shows.
        val notADirectory = File(dir, "file").apply { writeText("x") }
        assertNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = File(notADirectory, "artwork")).load(COVER))
    }

    @Test
    fun aCoverFileIsOnlyReadWhereCoversAreKeptAndByAnAddressThatIsOne() = runBlocking {
        // With nowhere to keep covers, no file is one.
        assertNull(loader.load("file:/tmp/playing-1.jpg"))
        val dir = createTempDirectory().toFile()
        val withDir = ArtworkLoader(fake.client(), Dispatchers.Unconfined, dir)
        // Not a way to a file: it has spaces, or isn't a path from the root.
        assertNull(withDir.load("file:/tmp/a b.jpg"))
        assertNull(withDir.load("file:playing-1.jpg"))
        assertEquals(emptyList<String>(), fake.requestedUrls)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun aSongKeptOfflineKeepsItsCoverApartUntilLetGo() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        val cached = createTempDirectory("artwork").toFile()
        val kept = createTempDirectory("kept").toFile()
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = cached, keptDir = kept)
        // Already seen, it's copied, not downloaded again.
        loader.load(COVER)
        assertTrue(loader.keep(COVER))
        assertEquals(listOf(COVER), fake.requestedUrls)
        // Not seen yet, it's downloaded, and never pruned with the rest.
        assertTrue(loader.keep("https://img.example/other.jpg"))
        assertTrue(loader.keep("https://img.example/other.jpg"))
        assertEquals(2, fake.requestedUrls.size)
        assertEquals(checkNotNull(kept.listFiles()) { "Expected kept.listFiles() to be non-null" }.sumOf { it.length() }, loader.keptSize())
        // Android clearing the app's cache leaves it showing.
        cached.deleteRecursively()
        assertNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = cached, keptDir = kept).load(COVER))
        assertEquals(2, fake.requestedUrls.size)
        loader.letGo(COVER)
        loader.letGo("https://img.example/other.jpg")
        assertEquals(0L, loader.keptSize())
        // With nowhere to keep it, it isn't, and one that can't be had isn't either.
        assertFalse(this@ArtworkLoaderTest.loader.keep(COVER))
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(), code = 404) }
        assertFalse(loader.keep("https://img.example/gone.jpg"))
        assertEquals(0L, ArtworkLoader(fake.client(), Dispatchers.Unconfined).keptSize())
        kept.deleteRecursively()
        Unit
    }

    @Test
    fun aSeenCoverThatCantBeCopiedIsDownloadedForKeeping() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        val cached = createTempDirectory("artwork").toFile()
        val kept = createTempDirectory("kept").toFile()
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = cached, keptDir = kept)
        loader.load(COVER)
        // Where the copy would go there's a folder with something in it, which can't be written over.
        val name = java.security.MessageDigest.getInstance("SHA-256").digest(COVER.toByteArray()).joinToString("") { "%02x".format(it) }
        File(kept, name).apply { mkdirs() }.resolve("in-the-way").writeText("x")
        loader.keep(COVER)
        assertEquals(listOf(COVER, COVER), fake.requestedUrls)
        cached.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    /** A cover that's been on disk for [ageMs] by [clock], with the loader that asks about old ones in the background. */
    private inner class Aged(val dir: File = createTempDirectory("artwork").toFile(), val kept: File? = null) {
        var clock = System.currentTimeMillis()
        var unmetered = true
        val checks = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val refreshed = java.util.concurrent.CopyOnWriteArrayList<String>()
        var widgetsTold = 0

        /** A new loader, as after the app restarts, over the same files. */
        fun loader() = ArtworkLoader(
            fake.client(), Dispatchers.Unconfined, cacheDir = dir, keptDir = kept, checks = checks,
            mayCheck = { unmetered }, onRefreshed = { widgetsTold++ }, clock = { clock }
        ).also { it.refreshed.onEach(refreshed::add).launchIn(CoroutineScope(Dispatchers.Unconfined)) }

        /** Waits for what the loader asked about in the background. */
        fun settle() = runBlocking { checks.coroutineContext.job.children.toList().joinAll() }

        fun file(url: String = COVER, in_: File = dir) = File(in_, name(url))

        fun age(ms: Long, file: File = file()) = assertTrue(file.setLastModified(clock - ms))
    }

    private fun name(url: String) =
        java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun answer(request: okhttp3.Request, bytes: ByteArray, etag: String? = null, modified: String? = null, code: Int = 200): Response =
        FakeSpotify.image(request, bytes, code).newBuilder().apply {
            etag?.let { header("ETag", it) }
            modified?.let { header("Last-Modified", it) }
        }.build()

    private fun conditions(): MutableList<Pair<String?, String?>> = mutableListOf()

    @Test
    fun anOldCoverIsAskedAboutOnceWithWhatTheServerSaidOfIt() = runBlocking {
        val old = Aged()
        val sent = conditions()
        fake.handler = { request ->
            sent += request.header("If-None-Match") to request.header("If-Modified-Since")
            answer(request, FakeSpotify.png(), etag = "\"v1\"", modified = "Mon, 01 Jan 2024 00:00:00 GMT", code = if (sent.size == 1) 200 else 304)
        }
        assertNotNull(old.loader().load(COVER))
        old.age(MAX_AGE_MS)
        // Like after a restart: the cover on disk comes first, whatever the network does.
        val loader = old.loader()
        assertEquals(4, checkNotNull(loader.load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()
        assertEquals(listOf(null to null, "\"v1\"" to "Mon, 01 Jan 2024 00:00:00 GMT"), sent)

        // Drawn again and again, it isn't asked about again.
        repeat(5) { loader.load(COVER) }
        old.settle()
        assertEquals(2, sent.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverThatIsNotModifiedStaysAndStartsAgain() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v1\"", code = if (fake.requestedUrls.size == 1) 200 else 304) }
        old.loader().load(COVER)
        val before = old.file().readBytes()
        old.age(MAX_AGE_MS + 1)
        val loader = old.loader()
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        // Same file, a new age, and nothing to redraw.
        assertTrue(before.contentEquals(old.file().readBytes()))
        assertEquals(old.clock, old.file().lastModified())
        assertEquals(emptyList<String>(), old.refreshed)
        assertEquals(0, old.widgetsTold)
        // A week later it's due again, and not before.
        old.clock += MAX_AGE_MS - 1
        old.loader().load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        old.clock += 1
        old.loader().load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverThatChangedReplacesTheOneOnDiskAndOnScreen() = runBlocking {
        val old = Aged()
        val sent = conditions()
        fake.handler = { request ->
            sent += request.header("If-None-Match") to request.header("If-Modified-Since")
            if (sent.size == 1) answer(request, FakeSpotify.png(), etag = "\"v1\"") else answer(request, FakeSpotify.png(size = 8), etag = "\"v2\"")
        }
        old.loader().load(COVER)
        old.age(MAX_AGE_MS)
        val loader = old.loader()
        // Listening before the cover's asked for, and waited for: the news reaches a listener on the thread
        // the answer came on, which the check may leave before it's read, so a list read after isn't sure.
        val told = async(start = CoroutineStart.UNDISPATCHED) { loader.refreshed.first() }
        loader.keepColor(COVER, androidx.compose.ui.graphics.Color.Red)
        // What's on disk shows first.
        assertEquals(4, checkNotNull(loader.load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()

        assertEquals(8, checkNotNull(loader.cover(COVER)) { "Expected the new cover in memory" }.width)
        assertNull(loader.color(COVER))
        assertEquals(COVER, told.await())
        assertEquals(1, old.widgetsTold)
        assertEquals(old.clock, old.file().lastModified())
        // After a restart it's the new one, from disk, with no request, and the next ask says "v2".
        assertEquals(8, checkNotNull(old.loader().load(COVER)) { "Expected the new cover on disk" }.width)
        assertEquals(2, sent.size)
        old.age(MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        assertEquals("\"v2\"", sent.last().first)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverSentAgainUnchangedOnlyStartsAgain() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = if (fake.requestedUrls.size == 1) "\"v1\"" else "\"v2\"") }
        old.loader().load(COVER)
        old.age(MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        // The server doesn't do 304s, so it sent it all again; nothing is told, as nothing changed.
        assertEquals(2, fake.requestedUrls.size)
        assertEquals(emptyList<String>(), old.refreshed)
        assertEquals(0, old.widgetsTold)
        assertEquals(old.clock, old.file().lastModified())
        assertEquals("\"v2\"\n", File(old.file().path + ".validators").readText())
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverOnDiskStaysWhenItCantBeAskedAbout() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v1\"") }
        old.loader().load(COVER)
        val before = old.file().readBytes()
        val aged = old.clock - MAX_AGE_MS
        old.age(MAX_AGE_MS)
        fun untouched() {
            assertTrue(before.contentEquals(old.file().readBytes()))
            assertEquals(aged, old.file().lastModified())
            assertEquals(emptyList<String>(), old.refreshed)
            assertEquals(0, old.widgetsTold)
        }

        // On mobile data, there's no request at all.
        old.unmetered = false
        assertNotNull(old.loader().load(COVER))
        old.settle()
        assertEquals(1, fake.requestedUrls.size)
        untouched()

        // Offline, an error, a page that isn't a picture, a picture that doesn't end: the old one stays.
        old.unmetered = true
        val failures = listOf<(okhttp3.Request) -> Response>(
            { throw IOException("offline") },
            { request -> answer(request, FakeSpotify.png(), code = 500) },
            { request -> answer(request, "not an image".toByteArray(), etag = "\"v9\"") },
            { request -> FakeSpotify.brokenBody(request) }
        )
        failures.forEach { failure ->
            fake.handler = failure
            old.clock += LOOK_EVERY_MS
            val shown = old.loader().load(COVER)
            old.settle()
            assertEquals(4, checkNotNull(shown) { "Expected the old cover" }.width)
            untouched()
        }
        assertEquals(1 + failures.size, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverThatIsntOldEnoughIsNotAskedAbout() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v1\"") }
        old.loader().load(COVER)
        old.age(MAX_AGE_MS - 1)
        old.loader().load(COVER)
        old.settle()
        assertEquals(1, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun anAddressIsLookedAtOnceAnHourHoweverOftenItIsDrawn() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v1\"", code = if (fake.requestedUrls.size == 1) 200 else 500) }
        val loader = old.loader()
        loader.load(COVER)
        old.age(MAX_AGE_MS)
        // In memory it's still looked at: an app open for weeks asks too. A failure waits the hour.
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        repeat(3) { loader.load(COVER) }
        old.clock += LOOK_EVERY_MS - 1
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        old.clock += 1
        loader.load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun withNoPlaceToAskInTheBackgroundACoverOnDiskIsNeverAskedAbout() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v1\"") }
        ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir).load(COVER)
        File(dir, name(COVER)).setLastModified(0)
        // Like a widget's, which only draws what's saved.
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir, mayCheck = { true })
        loader.load(COVER)
        loader.load(COVER)
        assertEquals(1, fake.requestedUrls.size)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverKeptAsAFileIsNotAskedAbout() = runBlocking {
        val old = Aged()
        val kept = File(old.dir, "playing-1.jpg").apply { writeBytes(FakeSpotify.png()) }
        kept.setLastModified(0)
        val loader = old.loader()
        repeat(2) { assertNotNull(loader.load(kept.toURI().toString())) }
        old.settle()
        assertEquals(emptyList<String>(), fake.requestedUrls)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun withoutWhatTheServerSaidOfACoverTheAskIsPlainAndTheAnswerIsKept() = runBlocking {
        val old = Aged()
        val sent = conditions()
        fake.handler = { request ->
            sent += request.header("If-None-Match") to request.header("If-Modified-Since")
            when (sent.size) {
                1 -> answer(request, FakeSpotify.png(), etag = "\"v1\"")
                2 -> answer(request, FakeSpotify.png(size = 8))
                else -> answer(request, FakeSpotify.png(size = 8), modified = "Tue, 02 Jan 2024 00:00:00 GMT")
            }
        }
        old.loader().load(COVER)
        old.age(MAX_AGE_MS)
        // Saved before the app kept what servers say: no sidecar, so a plain request.
        File(old.file().path + ".validators").delete()
        old.loader().load(COVER)
        old.settle()
        // The server says nothing of the new one, so there's nothing stale left on disk about the old.
        assertFalse(File(old.file().path + ".validators").exists())
        old.age(MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        old.age(MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        assertEquals(listOf(null to null, null to null, null to null, null to "Tue, 02 Jan 2024 00:00:00 GMT"), sent)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverKeptOfflineAndItsCopyInTheCacheAreBothReplacedAndAgedTogether() = runBlocking {
        val kept = createTempDirectory("kept").toFile()
        val old = Aged(kept = kept)
        fake.handler = { request -> if (fake.requestedUrls.size == 1) answer(request, FakeSpotify.png(), etag = "\"v1\"") else answer(request, FakeSpotify.png(size = 8), etag = "\"v2\"") }
        val first = old.loader()
        first.load(COVER)
        // Copied from the cache, with its age and what the server said; letting go takes all of it.
        assertTrue(first.keep(COVER))
        assertEquals(old.file().lastModified(), old.file(in_ = kept).lastModified())
        assertEquals("\"v1\"\n", File(old.file(in_ = kept).path + ".validators").readText())
        old.age(MAX_AGE_MS)
        old.age(MAX_AGE_MS, old.file(in_ = kept))
        assertEquals(4, checkNotNull(old.loader().load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        listOf(old.dir, kept).forEach { place ->
            assertEquals(8, checkNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = place).load(COVER)) { "Expected the new cover" }.width)
            assertEquals(old.clock, old.file(in_ = place).lastModified())
        }
        // Android cleared the cache: the kept cover is asked about by itself.
        old.file().delete()
        old.age(MAX_AGE_MS, old.file(in_ = kept))
        fake.handler = { request -> answer(request, FakeSpotify.png(size = 16)) }
        old.loader().load(COVER)
        old.settle()
        assertEquals(16, checkNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = kept).load(COVER)) { "Expected the newest cover" }.width)
        assertFalse(old.file().exists())
        first.letGo(COVER)
        assertFalse(old.file(in_ = kept).exists())
        assertFalse(File(old.file(in_ = kept).path + ".validators").exists())
        old.dir.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    @Test
    fun pruningCountsCoversNotTheFilesAboutThemAndTakesThemAlong() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> answer(request, FakeSpotify.png(), etag = "\"v${fake.requestedUrls.size}\"") }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir)
        repeat(601) { loader.load("https://img.example/$it.jpg") }
        val files = checkNotNull(dir.listFiles()) { "Expected dir.listFiles() to be non-null" }
        assertEquals(600, files.count { !it.name.endsWith(".validators") })
        // None left about a cover that's gone.
        assertEquals(600, files.count { it.name.endsWith(".validators") })
        assertTrue(files.filter { it.name.endsWith(".validators") }.all { File(it.path.removeSuffix(".validators")).isFile })
        dir.deleteRecursively()
        Unit
    }

    private companion object {
        const val COVER = "https://img.example/cover.jpg"
    }
}

package com.astrovm.crosstune

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import android.net.Network
import kotlinx.coroutines.CoroutineExceptionHandler
import okhttp3.OkHttpClient
import okhttp3.Response
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.io.IOException
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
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
    fun aCoverIsSampledWhenItCanStillBeAtLeast400PixelsWide() = runBlocking {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(size = 799)) }
        assertEquals(799, checkNotNull(loader.load(COVER)).width)
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(size = 800)) }
        assertEquals(400, checkNotNull(loader.load("https://img.example/square.png")).width)
    }

    @Test
    fun theMemoryCacheMakesRoomForAnotherCoverByDroppingTheLeastRecentOne() = runBlocking {
        val pixels = FakeSpotify.png(size = 1000)
        fake.handler = { request -> FakeSpotify.image(request, pixels) }
        val covers = List(26) { "https://img.example/cover-$it.png" }
        // Each cover decodes to 500 × 500 pixels. All 25 fit, but adding the 26th does not.
        covers.take(25).forEach { assertNotNull(loader.load(it)) }
        assertNotNull(loader.cover(covers[0]))

        assertNotNull(loader.load(covers.last()))
        assertNull(loader.cover(covers[1]))
        assertNotNull(loader.cover(covers[0]))
        assertNotNull(loader.cover(covers.last()))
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
        // The write that failed left nothing of itself behind.
        assertEquals(listOf(name), kept.list().orEmpty().toList())
        cached.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    /** Covers on disk, and a loader like each start of the app has, that asks about the old ones in the background. */
    private inner class Aged(val dir: File = createTempDirectory("artwork").toFile(), val kept: File? = null) {
        /** What the wall clock says, which a person can set to anything. */
        var clock = System.currentTimeMillis()

        /** Time that only goes forward, which an address's hour is counted in. */
        var elapsed = 0L
        var unmetered = true
        private val wifi: Network = ShadowNetwork.newInstance(1)

        /** What escaped a check: nothing may, or it ends the app. */
        val escaped = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val checks = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> escaped += error })
        val refreshed = java.util.concurrent.CopyOnWriteArrayList<String>()

        /** The covers the widgets were told changed. */
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        val widgetsTold: Int get() = told.size

        /** A new loader, as after the app restarts, over the same files. */
        fun loader(client: OkHttpClient = fake.client()) = ArtworkLoader(
            client, Dispatchers.Unconfined, cacheDir = dir, keptDir = kept,
            checks = CoverChecks(checks, { wifi.takeIf { unmetered } }) { told += it }, clock = { clock }, elapsed = { elapsed }
        ).also { it.refreshed.onEach(refreshed::add).launchIn(CoroutineScope(Dispatchers.Unconfined)) }

        /** Waits for what the loader asked about in the background. */
        fun settle() = runBlocking { checks.coroutineContext.job.children.toList().joinAll() }

        fun file(url: String = COVER, in_: File = dir) = File(in_, name(url))

        /** The date the server gave a cover, kept beside it. */
        fun date(file: File = file()) = File(file.path + ".modified")

        fun age(ms: Long, file: File = file()) = assertTrue(file.setLastModified(clock - ms))
    }

    private fun name(url: String) =
        java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun answer(request: okhttp3.Request, bytes: ByteArray, modified: String? = null, etag: String? = null, code: Int = 200): Response =
        FakeSpotify.image(request, bytes, code).newBuilder().apply {
            modified?.let { header("Last-Modified", it) }
            etag?.let { header("ETag", it) }
        }.build()

    /** What a request said it had: its If-Modified-Since, and its If-None-Match, which none may carry. */
    private fun asked(request: okhttp3.Request) = request.header("If-Modified-Since") to request.header("If-None-Match")

    @Test
    fun anOldCoverIsAskedAboutOnceWithTheDateTheServerGaveAndNeverAnEtag() = runBlocking {
        val old = Aged()
        val sent = mutableListOf<Pair<String?, String?>>()
        fake.handler = { request ->
            sent += asked(request)
            answer(request, FakeSpotify.png(), modified = FIRST_DATE, etag = "\"v1\"", code = if (sent.size == 1) 200 else 304)
        }
        assertNotNull(old.loader().load(COVER))
        old.age(COVER_MAX_AGE_MS)
        // Like after a restart: the cover on disk comes first, whatever the network does.
        val loader = old.loader()
        assertEquals(4, checkNotNull(loader.load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()
        assertEquals(listOf(null to null, FIRST_DATE to null), sent)
        // The date is kept; the ETag the server chose is kept nowhere.
        assertEquals(FIRST_DATE, old.date().readText())
        assertEquals(setOf(name(COVER), name(COVER) + ".modified"), old.dir.list().orEmpty().toSet())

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
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = FIRST_DATE, code = if (fake.requestedUrls.size == 1) 200 else 304) }
        old.loader().load(COVER)
        val before = old.file().readBytes()
        old.age(COVER_MAX_AGE_MS + 1)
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
        old.clock += COVER_MAX_AGE_MS - 1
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
        val sent = mutableListOf<Pair<String?, String?>>()
        fake.handler = { request ->
            sent += asked(request)
            if (sent.size == 1) answer(request, FakeSpotify.png(), modified = FIRST_DATE) else answer(request, FakeSpotify.png(size = 8), modified = SECOND_DATE)
        }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS)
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
        // The widgets are told which cover it was, once.
        assertEquals(listOf(COVER), old.told)
        assertEquals(old.clock, old.file().lastModified())
        // Whole, with nothing left of how it got there.
        assertEquals(setOf(name(COVER), name(COVER) + ".modified"), old.dir.list().orEmpty().toSet())
        // After a restart it's the new one, from disk, with no request, and the next ask says what the server gave.
        assertEquals(8, checkNotNull(old.loader().load(COVER)) { "Expected the new cover on disk" }.width)
        assertEquals(2, sent.size)
        old.age(COVER_MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        assertEquals(SECOND_DATE, sent.last().first)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverSentAgainUnchangedOnlyStartsAgain() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = if (fake.requestedUrls.size == 1) FIRST_DATE else SECOND_DATE) }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        // The server doesn't do 304s, so it sent it all again; nothing is told, as nothing changed.
        assertEquals(2, fake.requestedUrls.size)
        assertEquals(emptyList<String>(), old.refreshed)
        assertEquals(0, old.widgetsTold)
        assertEquals(old.clock, old.file().lastModified())
        assertEquals(SECOND_DATE, old.date().readText())
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverOnDiskStaysWhenItCantBeAskedAbout() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = FIRST_DATE) }
        old.loader().load(COVER)
        val before = old.file().readBytes()
        val aged = old.clock - COVER_MAX_AGE_MS
        old.age(COVER_MAX_AGE_MS)
        fun untouched() {
            assertTrue(before.contentEquals(old.file().readBytes()))
            assertEquals(aged, old.file().lastModified())
            assertEquals(emptyList<String>(), old.refreshed)
            assertEquals(0, old.widgetsTold)
        }

        // On mobile data, or with no network, there's no request at all.
        old.unmetered = false
        assertNotNull(old.loader().load(COVER))
        old.settle()
        assertEquals(1, fake.requestedUrls.size)
        untouched()

        // Offline, a server in trouble, a picture that doesn't end: the old one stays, and is tried again.
        old.unmetered = true
        val failures = listOf<(okhttp3.Request) -> Response>(
            { throw IOException("offline") },
            { request -> answer(request, FakeSpotify.png(), code = 500) },
            { request -> FakeSpotify.brokenBody(request) }
        )
        failures.forEach { failure ->
            fake.handler = failure
            old.elapsed += COVER_LOOK_EVERY_MS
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
    fun aCoverTheServerSaysIsGoneOrAnswersWithNoPictureIsAskedAboutAgainInAWeekNotAtEveryStart() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png()) }
        old.loader().load(COVER)
        // Client errors are for good; 399 and 500 are not. A page that isn't a picture is for good as well.
        val answers = listOf<Pair<Boolean, (okhttp3.Request) -> Response>>(
            false to { request -> answer(request, FakeSpotify.png(), code = 399) },
            true to { request -> answer(request, FakeSpotify.png(), code = 400) },
            true to { request -> answer(request, FakeSpotify.png(), code = 404) },
            true to { request -> answer(request, FakeSpotify.png(), code = 499) },
            false to { request -> answer(request, FakeSpotify.png(), code = 500) },
            true to { request -> answer(request, "not an image".toByteArray()) }
        )
        answers.forEach { (forGood, answerWith) ->
            fake.handler = answerWith
            old.age(COVER_MAX_AGE_MS)
            fake.requestedUrls.clear()
            old.loader().load(COVER)
            old.settle()
            assertEquals(1, fake.requestedUrls.size)
            assertEquals(if (forGood) old.clock else old.clock - COVER_MAX_AGE_MS, old.file().lastModified())
            // The next start asks again only when it wasn't for good.
            fake.requestedUrls.clear()
            old.loader().load(COVER)
            old.settle()
            assertEquals(if (forGood) 0 else 1, fake.requestedUrls.size)
        }
        assertEquals(4, checkNotNull(old.loader().load(COVER)) { "Expected the old cover" }.width)
        assertEquals(0, old.widgetsTold)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverThatIsntOldEnoughIsNotAskedAbout() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = FIRST_DATE) }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS - 1)
        old.loader().load(COVER)
        old.settle()
        assertEquals(1, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun anAddressIsLookedAtOnceAnHourHoweverOftenItIsDrawn() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), code = if (fake.requestedUrls.size == 1) 200 else 500) }
        val loader = old.loader()
        loader.load(COVER)
        old.age(COVER_MAX_AGE_MS)
        // In memory it's still looked at: an app open for weeks asks too. A failure waits the hour.
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        repeat(3) { loader.load(COVER) }
        old.elapsed += COVER_LOOK_EVERY_MS - 1
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        old.elapsed += 1
        loader.load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun withNoPlaceToAskInTheBackgroundACoverOnDiskIsNeverAskedAbout() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = FIRST_DATE) }
        ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir).load(COVER)
        File(dir, name(COVER)).setLastModified(0)
        // Like a widget's, which only draws what's saved.
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir)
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
    fun withoutADateFromTheServerTheAskIsPlainAndTheDateOfTheNextAnswerIsKept() = runBlocking {
        val old = Aged()
        val sent = mutableListOf<String?>()
        fake.handler = { request ->
            sent += request.header("If-Modified-Since")
            when (sent.size) {
                1 -> answer(request, FakeSpotify.png(), modified = FIRST_DATE)
                2 -> answer(request, FakeSpotify.png(size = 8))
                else -> answer(request, FakeSpotify.png(size = 8), modified = SECOND_DATE)
            }
        }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS)
        // Saved before the app kept the date: nothing beside it, so a plain request.
        old.date().delete()
        old.loader().load(COVER)
        old.settle()
        // The server gave none for the new one, so the old one's date doesn't stay to be sent for it.
        assertFalse(old.date().exists())
        old.age(COVER_MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        old.age(COVER_MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        assertEquals(listOf(null, null, null, SECOND_DATE), sent)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverKeptOfflineAndItsCopyInTheCacheAreBothReplacedAndAgedTogether() = runBlocking {
        val kept = createTempDirectory("kept").toFile()
        val old = Aged(kept = kept)
        fake.handler = { request -> if (fake.requestedUrls.size == 1) answer(request, FakeSpotify.png(), modified = FIRST_DATE) else answer(request, FakeSpotify.png(size = 8), modified = SECOND_DATE) }
        val first = old.loader()
        first.load(COVER)
        // Copied from the cache, with its age and the date the server gave it; letting go takes all of it.
        assertTrue(first.keep(COVER))
        assertEquals(old.file().lastModified(), old.file(in_ = kept).lastModified())
        assertEquals(FIRST_DATE, old.date(old.file(in_ = kept)).readText())
        assertEquals(setOf(name(COVER), name(COVER) + ".modified"), kept.list().orEmpty().toSet())
        old.age(COVER_MAX_AGE_MS)
        old.age(COVER_MAX_AGE_MS, old.file(in_ = kept))
        assertEquals(4, checkNotNull(old.loader().load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        listOf(old.dir, kept).forEach { place ->
            assertEquals(8, checkNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = place).load(COVER)) { "Expected the new cover" }.width)
            assertEquals(old.clock, old.file(in_ = place).lastModified())
            assertEquals(SECOND_DATE, old.date(old.file(in_ = place)).readText())
        }
        // Android cleared the cache: the kept cover is asked about by itself.
        old.file().delete()
        old.age(COVER_MAX_AGE_MS, old.file(in_ = kept))
        fake.handler = { request -> answer(request, FakeSpotify.png(size = 16)) }
        old.loader().load(COVER)
        old.settle()
        assertEquals(16, checkNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = kept).load(COVER)) { "Expected the newest cover" }.width)
        assertFalse(old.file().exists())
        first.letGo(COVER)
        assertFalse(old.file(in_ = kept).exists())
        assertFalse(old.date(old.file(in_ = kept)).exists())
        old.dir.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    @Test
    fun aKeptCopyAndACacheCopyThatDifferEndTheSameSoARestartDoesNotBringTheOldPictureBack() = runBlocking {
        val kept = createTempDirectory("kept").toFile()
        val old = Aged(kept = kept)
        fake.handler = { request -> answer(request, FakeSpotify.png()) }
        val first = old.loader()
        first.load(COVER)
        first.keep(COVER)
        // The cache's copy is already the new picture, the kept one the old: the one that's shown is the kept one.
        old.file().writeBytes(FakeSpotify.png(size = 8))
        old.age(COVER_MAX_AGE_MS, old.file(in_ = kept))
        fake.handler = { request -> answer(request, FakeSpotify.png(size = 8)) }
        val loader = old.loader()
        val told = async(start = CoroutineStart.UNDISPATCHED) { loader.refreshed.first() }
        assertEquals(4, checkNotNull(loader.load(COVER)) { "Expected the kept cover" }.width)
        old.settle()
        // Said before it's waited for, so a cover that wasn't taken in fails here rather than hanging there.
        assertEquals(8, checkNotNull(loader.cover(COVER)) { "Expected the new cover in memory" }.width)
        assertEquals(COVER, told.await())
        assertEquals(1, old.widgetsTold)
        listOf(old.dir, kept).forEach { place ->
            assertEquals(8, checkNotNull(ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = place).load(COVER)) { "Expected the new cover" }.width)
        }
        old.dir.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    @Test
    fun aCopyLetGoOfOrPrunedWhileTheServerIsAskedStaysGone() = runBlocking {
        val kept = createTempDirectory("kept").toFile()
        val old = Aged(kept = kept)
        val asking = CountDownLatch(1)
        val answering = CountDownLatch(1)
        fake.handler = { request ->
            if (fake.requestedUrls.size == 1) {
                answer(request, FakeSpotify.png(), modified = FIRST_DATE)
            } else {
                asking.countDown()
                assertTrue(answering.await(10, TimeUnit.SECONDS))
                answer(request, FakeSpotify.png(size = 8), modified = SECOND_DATE)
            }
        }
        val first = old.loader()
        first.load(COVER)
        first.keep(COVER)
        old.age(COVER_MAX_AGE_MS)
        old.age(COVER_MAX_AGE_MS, old.file(in_ = kept))
        val loader = old.loader()
        loader.load(COVER)
        assertTrue("Expected the server to be asked", asking.await(10, TimeUnit.SECONDS))
        // The song's no longer kept offline, and the cache's copy was pruned, while the answer was on its way.
        loader.letGo(COVER)
        old.file().delete()
        old.date().delete()
        answering.countDown()
        old.settle()
        assertEquals(emptyList<String>(), kept.list().orEmpty().toList())
        assertEquals(emptyList<String>(), old.dir.list().orEmpty().toList())
        assertEquals(0L, loader.keptSize())
        assertEquals(0, old.widgetsTold)
        old.dir.deleteRecursively()
        kept.deleteRecursively()
        Unit
    }

    @Test
    fun aDateTheServerWritesItsOwnWayIsNeverSentBackAndEndsNothing() = runBlocking {
        // Written as a server really writes it, a letter no request may carry in it; a fake client can't say that.
        LocalServer { _, _ -> LocalServer.reply(FakeSpotify.png(), "Last-Modified: Mon, 01 Jän 2024 00:00:00 GMT") }.use { server ->
            val url = "${server.origin}/cover.jpg"
            val old = Aged()
            old.loader(OkHttpClient()).load(url)
            old.age(COVER_MAX_AGE_MS, old.file(url))
            old.loader(OkHttpClient()).load(url)
            old.settle()
            // It was asked again, without the date it can't send, and nothing ended the app, or will at the next start.
            assertEquals(2, server.requests.size)
            assertNull(server.requests[1]["if-modified-since"])
            assertEquals(emptyList<Throwable>(), old.escaped)
            assertEquals(old.clock, old.file(url).lastModified())
            old.dir.deleteRecursively()
        }
        Unit
    }

    @Test
    fun aDateTheServerWritesAnotherWayIsSentBackTheWayEveryoneWritesIt() = runBlocking {
        LocalServer { _, _ -> LocalServer.reply(FakeSpotify.png(), "Last-Modified: Monday, 01-Jan-24 00:00:00 GMT") }.use { server ->
            val url = "${server.origin}/cover.jpg"
            val old = Aged()
            old.loader(OkHttpClient()).load(url)
            assertEquals(FIRST_DATE, old.date(old.file(url)).readText())
            old.age(COVER_MAX_AGE_MS, old.file(url))
            old.loader(OkHttpClient()).load(url)
            old.settle()
            assertEquals(FIRST_DATE, server.requests[1]["if-modified-since"])
            old.dir.deleteRecursively()
        }
        Unit
    }

    @Test
    fun aDateKeptThatARequestWouldRefuseIsLeftOutAndTheCoverIsAskedForAsItIs() = runBlocking {
        val old = Aged()
        val sent = mutableListOf<Pair<String?, String?>>()
        fake.handler = { request -> sent += asked(request); answer(request, FakeSpotify.png()) }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS)
        for (kept in listOf("Mon, 01 Jän 2024 00:00:00 GMT", "Mon, 01 Jan 2024\r\nX: y", "", "a\u007f", "a\u001f")) {
            old.date().writeText(kept)
            old.age(COVER_MAX_AGE_MS)
            old.elapsed += COVER_LOOK_EVERY_MS
            old.loader().load(COVER)
            old.settle()
        }
        assertEquals(List<Pair<String?, String?>>(6) { null to null }, sent)
        assertEquals(emptyList<Throwable>(), old.escaped)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aKeptDateOfNothingButPlainCharactersFromTheSpaceToTheTildeIsSentBackAsItIs() = runBlocking {
        val old = Aged()
        val sent = mutableListOf<String?>()
        fake.handler = { request -> sent += request.header("If-Modified-Since"); answer(request, FakeSpotify.png()) }
        old.loader().load(COVER)
        old.date().writeText("~ ~")
        old.age(COVER_MAX_AGE_MS)
        old.loader().load(COVER)
        old.settle()
        assertEquals(listOf(null, "~ ~"), sent)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun theHourAnAddressWaitsIsCountedOnTheSystemsClockThatOnlyGoesForward() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        val wifi = ShadowNetwork.newInstance(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        fake.handler = { request -> answer(request, FakeSpotify.png(), code = if (fake.requestedUrls.size == 1) 200 else 500) }
        // As the app has it: no clock but the system's.
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir, checks = CoverChecks(scope, { wifi }) { })
        loader.load(COVER)
        assertTrue(File(dir, name(COVER)).setLastModified(0))
        loader.load(COVER)
        scope.coroutineContext.job.children.toList().joinAll()
        assertEquals(2, fake.requestedUrls.size)
        ShadowSystemClock.advanceBy(Duration.ofMillis(COVER_LOOK_EVERY_MS - 1))
        loader.load(COVER)
        scope.coroutineContext.job.children.toList().joinAll()
        assertEquals(2, fake.requestedUrls.size)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        loader.load(COVER)
        scope.coroutineContext.job.children.toList().joinAll()
        assertEquals(3, fake.requestedUrls.size)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCheckThatGoesWrongAnyWayIsNothingTheAppHearsOf() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png()) }
        old.loader().load(COVER)
        old.age(COVER_MAX_AGE_MS)
        val loader = ArtworkLoader(
            fake.client(), Dispatchers.Unconfined, cacheDir = old.dir,
            checks = CoverChecks(old.checks, { error("the phone's network is in a state nobody planned for") }) { }, clock = { old.clock }
        )
        assertEquals(4, checkNotNull(loader.load(COVER)) { "Expected the cover on disk" }.width)
        old.settle()
        assertEquals(emptyList<Throwable>(), old.escaped)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aClockSetBackAndForwardDoesNotStopTheChecksForGood() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), code = if (fake.requestedUrls.size == 1) 200 else 500) }
        val loader = old.loader()
        loader.load(COVER)
        old.age(30 * DAY_MS)
        loader.load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        // A day back, then two hours on: two hours have gone, so the hour is over, whatever the clock says now.
        old.clock += -DAY_MS + 2 * HOUR_MS
        old.elapsed += 2 * HOUR_MS
        loader.load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        // And an hour is still an hour: the clock going on doesn't make another one.
        old.clock += 5 * HOUR_MS
        old.elapsed += COVER_LOOK_EVERY_MS - 1
        loader.load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun aCoverDatedLaterThanNowIsDueAtOnceNotWhenThatDateComes() = runBlocking {
        val old = Aged()
        fake.handler = { request -> answer(request, FakeSpotify.png(), code = if (fake.requestedUrls.size == 1) 200 else 304) }
        old.loader().load(COVER)
        // Written while the clock was wrong, a year ahead: it can't be a week old before then.
        assertTrue(old.file().setLastModified(old.clock + 365 * DAY_MS))
        old.loader().load(COVER)
        old.settle()
        assertEquals(2, fake.requestedUrls.size)
        assertEquals(old.clock, old.file().lastModified())
        // Just ahead, a second, is no less wrong.
        assertTrue(old.file().setLastModified(old.clock + 1000))
        old.elapsed += COVER_LOOK_EVERY_MS
        old.loader().load(COVER)
        old.settle()
        assertEquals(3, fake.requestedUrls.size)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun coversAreAskedAboutAFewAtATimeSoNoneAnyoneIsWaitingForWaitsBehindThem() = runBlocking {
        val old = Aged()
        val covers = (1..8).map { "https://img.example/$it.jpg" }
        fake.handler = { request -> answer(request, FakeSpotify.png()) }
        val first = old.loader()
        covers.forEach { first.load(it) }
        covers.forEach { old.age(COVER_MAX_AGE_MS, old.file(it)) }
        val answering = CountDownLatch(1)
        val twoAsking = CountDownLatch(2)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val out = java.util.concurrent.atomic.AtomicInteger()
        fake.handler = { request ->
            if (request.url.encodedPath == "/new.jpg") {
                answer(request, FakeSpotify.png(size = 8))
            } else {
                asked.incrementAndGet()
                most.accumulateAndGet(out.incrementAndGet(), ::maxOf)
                twoAsking.countDown()
                assertTrue(answering.await(30, TimeUnit.SECONDS))
                out.decrementAndGet()
                answer(request, FakeSpotify.png(), code = 304)
            }
        }
        val loader = old.loader()
        try {
            covers.forEach { loader.load(it) }
            assertTrue(twoAsking.await(10, TimeUnit.SECONDS))
            // A cover someone's waiting for comes at once, though eight asks are due: the host's slots aren't all theirs.
            val shown = kotlinx.coroutines.withTimeoutOrNull(10_000) { loader.load("https://img.example/new.jpg") }
            assertEquals(8, checkNotNull(shown) { "Expected the new cover, held up by the asks" }.width)
        } finally {
            answering.countDown()
        }
        old.settle()
        // All were asked, in the end, and never more than two at once.
        assertEquals(8, asked.get())
        assertEquals(2, most.get())
        assertEquals(emptyList<Throwable>(), old.escaped)
        old.dir.deleteRecursively()
        Unit
    }

    @Test
    fun theAsksAreMadeByAClientHeldToTheNetworkTheyWereAllowedOnAndThatDoesNotTryAgain() {
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined)
        val network = ShadowNetwork.newInstance(7)
        val own = loader.checkClient(network)
        // The one everything else uses does retry, so it's only the asks that give up on a connection that failed.
        assertTrue(fake.client().retryOnConnectionFailure)
        assertFalse(own.retryOnConnectionFailure)
        // Its sockets are the network's, so a phone that moves on can't take the ask over mobile data,
        // and its connections are its own, not the app's others' to share.
        assertSame(network.socketFactory, own.socketFactory)
        assertNotSame(fake.client().connectionPool, own.connectionPool)
        assertEquals(0, own.connectionPool.connectionCount())
    }

    @Test
    fun aWriteCutShortLeavesNothingButAFileAnHourOldPruningTakesAndNeverCountsAsACover() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        val now = System.currentTimeMillis()
        val stale = File(dir, "a.part").apply { writeText("x"); setLastModified(now - COVER_LOOK_EVERY_MS) }
        val fresh = File(dir, "b.part").apply { writeText("x"); setLastModified(now - COVER_LOOK_EVERY_MS + 1) }
        fake.handler = { request -> answer(request, FakeSpotify.png()) }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir, clock = { now })
        repeat(601) { loader.load("https://img.example/$it.jpg") }
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        // Not counted, so all of the 600 newest covers are there.
        assertEquals(600, checkNotNull(dir.listFiles()) { "Expected dir.listFiles() to be non-null" }.count { it.name.length == 64 })
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun pruningCountsCoversNotTheFilesAboutThemAndTakesThemAlong() = runBlocking {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> answer(request, FakeSpotify.png(), modified = FIRST_DATE) }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir)
        repeat(601) { loader.load("https://img.example/$it.jpg") }
        val files = checkNotNull(dir.listFiles()) { "Expected dir.listFiles() to be non-null" }
        assertEquals(600, files.count { !it.name.endsWith(".modified") })
        // None left about a cover that's gone.
        assertEquals(600, files.count { it.name.endsWith(".modified") })
        assertTrue(files.filter { it.name.endsWith(".modified") }.all { File(it.path.removeSuffix(".modified")).isFile })
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun concurrentLoadsForTheSameCoverDownloadItOnceAndShareTheBitmap() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            started.countDown()
            assertTrue(release.await(10, TimeUnit.SECONDS))
            FakeSpotify.image(request, FakeSpotify.png())
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
        try {
            assertTrue("Expected the first download to start", started.await(5, TimeUnit.SECONDS))
            val second = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
            assertEquals(1, loader.activeLoads())
            assertEquals(listOf(COVER), fake.requestedUrls)
            release.countDown()
            val (firstImage, secondImage) = withTimeout(5_000) { first.await() to second.await() }
            assertNotNull(firstImage)
            assertSame(firstImage, secondImage)
            assertEquals(listOf(COVER), fake.requestedUrls)
            assertEquals(0, loader.activeLoads())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun cancellingTheFirstConcurrentLoadStillLetsTheWaitingCallerSucceed() = runBlocking {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val requests = AtomicInteger()
        fake.handler = { request ->
            if (requests.incrementAndGet() == 1) {
                firstStarted.countDown()
                assertTrue(releaseFirst.await(10, TimeUnit.SECONDS))
                FakeSpotify.image(request, FakeSpotify.png())
            } else {
                FakeSpotify.image(request, FakeSpotify.png(size = 8))
            }
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
        try {
            assertTrue("Expected the first download to start", firstStarted.await(5, TimeUnit.SECONDS))
            val second = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
            assertEquals(1, loader.activeLoads())
            first.cancelAndJoin()
            val image = withTimeout(5_000) { second.await() }
            assertEquals(8, checkNotNull(image) { "Expected the waiting caller to load the cover" }.width)
            assertEquals(listOf(COVER, COVER), fake.requestedUrls)
            assertEquals(0, loader.activeLoads())
        } finally {
            releaseFirst.countDown()
        }
    }

    @Test
    fun cancellingALoneLoadCleansUpItsLockForLaterLoads() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        fake.handler = { request ->
            if (requests.incrementAndGet() == 1) {
                started.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
            }
            FakeSpotify.image(request, FakeSpotify.png())
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
        try {
            assertTrue("Expected the download to start", started.await(5, TimeUnit.SECONDS))
            assertEquals(1, loader.activeLoads())
            first.cancelAndJoin()
            assertEquals(0, loader.activeLoads())
            assertNotNull(withTimeout(5_000) { loader.load(COVER) })
            assertEquals(0, loader.activeLoads())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aCoverLoadedAgainAfterCacheEvictionDownloadsCleanlyWithNoLeftoverLocks() = runBlocking {
        val pixels = FakeSpotify.png(size = 1000)
        fake.handler = { request -> FakeSpotify.image(request, pixels) }

        assertNotNull(loader.load(COVER))
        assertEquals(0, loader.activeLoads())

        // Fill the 24 MB memory cache with 25 other 500x500 covers (1 MB each) to evict COVER.
        repeat(25) { index -> assertNotNull(loader.load("https://img.example/evict-$index.png")) }
        assertNull(loader.cover(COVER))
        assertEquals(0, loader.activeLoads())

        assertNotNull(loader.load(COVER))
        assertEquals(2, fake.requestedUrls.count { it == COVER })
        assertEquals(0, loader.activeLoads())
    }

    @Test
    fun concurrentLoadsForDifferentCoversRunInParallel() = runBlocking {
        val bothStarted = CountDownLatch(2)
        val release = CountDownLatch(1)
        fake.handler = { request ->
            bothStarted.countDown()
            assertTrue(release.await(10, TimeUnit.SECONDS))
            FakeSpotify.image(request, FakeSpotify.png())
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { loader.load(COVER) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { loader.load(OTHER_COVER) }
        try {
            assertTrue("Expected different covers to download in parallel", bothStarted.await(5, TimeUnit.SECONDS))
            assertEquals(2, loader.activeLoads())
        } finally {
            release.countDown()
        }
        val (firstImage, secondImage) = withTimeout(5_000) { first.await() to second.await() }
        assertNotNull(firstImage)
        assertNotNull(secondImage)
        assertEquals(setOf(COVER, OTHER_COVER), fake.requestedUrls.toSet())
        assertEquals(0, loader.activeLoads())
    }

    private companion object {
        const val COVER = "https://img.example/cover.jpg"
        const val OTHER_COVER = "https://img.example/other-cover.jpg"
        const val FIRST_DATE = "Mon, 01 Jan 2024 00:00:00 GMT"
        const val SECOND_DATE = "Tue, 02 Jan 2024 00:00:00 GMT"
        const val HOUR_MS = 60 * 60 * 1000L
        const val DAY_MS = 24 * HOUR_MS
    }
}

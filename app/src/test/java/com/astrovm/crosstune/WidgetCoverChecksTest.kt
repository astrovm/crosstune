package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * A widget that nobody opens the app for still gets a changed cover: its own update asks about a cover a week old,
 * on a network that costs no data, and draws the widgets again once the new picture is saved.
 */
@RunWith(RobolectricTestRunner::class)
class WidgetCoverChecksTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val cover = "https://example.com/cover.png"
    private val file = File(app.cacheDir, "artwork").resolve(MessageDigest.getInstance("SHA-256").digest(cover.toByteArray()).joinToString("") { "%02x".format(it) })
    private val redrawn = AtomicInteger()
    private val redraw = CompletableDeferred<Unit>()
    private val fake = FakeSpotify()

    /** What ships, before a test stands in for it. */
    private val shippedClient = CrosstuneWidget.coverClient
    private val shippedRedraw = CrosstuneWidget.redrawWidgets

    private fun png(color: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Before
    fun aWeekOldCoverAndAnUpstreamThatChangedIt() {
        CheckLimits.process = CheckLimits()
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        file.parentFile?.mkdirs()
        file.writeBytes(png(Color.RED))
        // Eight days old, with the app never having run since.
        assertEquals(true, file.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000))
        HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
            .add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Track", "Band", artworkUrl = cover)))
        val blue = png(Color.BLUE)
        fake.handler = { FakeSpotify.image(it, blue) }
        CrosstuneWidget.coverClient = lazyOf(fake.client())
        CrosstuneWidget.redrawWidgets = { redrawn.incrementAndGet(); redraw.complete(Unit) }
    }

    @After
    fun backToWhatShips() {
        CrosstuneWidget.coverClient = shippedClient
        CrosstuneWidget.redrawWidgets = shippedRedraw
        CheckLimits.process = CheckLimits()
    }

    private fun shown() = checkNotNull(runBlocking { CrosstuneWidget.widgetSongs(app) }.single().cover) { "Expected a cover" }.bitmap.getPixel(0, 0)

    @Test
    fun aCoverThatChangedUpstreamShowsAfterTheWidgetsOwnUpdateWithoutTheAppEverRunning() {
        app.useNetwork(NETWORK_WIFI)

        // The update that finds it a week old still draws the picture it has, and asks in the background.
        val start = System.nanoTime()
        assertEquals(Color.RED, shown())
        runBlocking { withTimeout(10_000) { redraw.await() } }
        // Not at once: a few covers found changed in a row draw the widgets once, a couple of seconds after the last.
        assertTrue("drawn after ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start >= 1_900_000_000L)
        assertEquals(listOf(cover), fake.requestedUrls)

        // The widgets, drawn again, read the new picture, once.
        assertEquals(Color.BLUE, shown())
        assertEquals(1, redrawn.get())
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun aWidgetRefreshAlsoReplacesTheOpenAppsBitmapAndColor() = runBlocking {
        app.useNetwork(NETWORK_WIFI)
        val release = CompletableDeferred<Unit>()
        val answer = fake.handler
        fake.handler = { request -> runBlocking { withTimeout(10_000) { release.await() } }; answer(request) }
        val loader = ArtworkLoader(
            fake.client(), cacheDir = File(app.cacheDir, "artwork"),
            checks = CoverChecks(this, app::unmeteredNetwork, CheckLimits.process) { }
        )
        val refreshed = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { loader.refreshed.first() } }
        assertEquals(Color.RED, shown())
        assertEquals(Color.RED, checkNotNull(loader.load(cover)).asAndroidBitmap().getPixel(0, 0))
        loader.keepColor(cover, androidx.compose.ui.graphics.Color.Red)
        release.complete(Unit)
        withTimeout(10_000) { redraw.await() }
        assertEquals(Color.BLUE, shown())
        assertEquals(Color.BLUE, checkNotNull(loader.load(cover)).asAndroidBitmap().getPixel(0, 0))
        assertNull(loader.color(cover))
        assertEquals(cover, refreshed.await())
        assertEquals(listOf(cover), fake.requestedUrls)
    }

    @Test
    fun onMobileDataTheOldPictureStaysAndNothingIsAsked() {
        app.useNetwork(NETWORK_MOBILE)

        assertEquals(Color.RED, shown())
        assertNull(runBlocking { withTimeoutOrNull(3_000) { redraw.await() } })
        assertEquals(emptyList<String>(), fake.requestedUrls)
        assertEquals(0, redrawn.get())
        assertEquals(Color.RED, shown())
    }

    @Test
    fun theCoversAreAskedForWithTheOneClientTheAppShipsWith() {
        val client: Any? = shippedClient.value
        assertNotNull(client)
        assertSame(client, shippedClient.value)
    }

    @Test
    fun aCoverThatChangedDrawsEveryWidgetAgain() = runBlocking {
        val before = CrosstuneWidget.coverChanges.value
        shippedRedraw(app)
        assertEquals(before + 1, CrosstuneWidget.coverChanges.value)
    }

    /** Gives up after a moment: a server that's down, the case an ask that fails and leaves the cover as old as it was. */
    private fun serverDown() { fake.handler = { FakeSpotify.image(it, ByteArray(0), 503) } }

    private fun waitForAsks(count: Int) = runBlocking { withTimeout(10_000) { while (fake.requestedUrls.size < count) delay(20) } }

    @Test
    fun aWidgetUpdatedOftenAsksAboutAnOldCoverOnceAnHour() {
        app.useNetwork(NETWORK_WIFI)
        serverDown()

        repeat(5) { shown() }
        waitForAsks(1)
        // The ones that failed leave the cover as old as it was; none of the later updates ask again.
        runBlocking { delay(500) }
        assertEquals(1, fake.requestedUrls.size)
    }

    @Test
    fun theAppAndTheWidgetsAskAboutACoverOnceAnHourBetweenThem() {
        app.useNetwork(NETWORK_WIFI)
        serverDown()
        // The app's loader, which asks through the same limits the widgets do.
        val appLoader = ArtworkLoader(
            fake.client(), cacheDir = File(app.cacheDir, "artwork"),
            checks = CoverChecks(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), app::unmeteredNetwork, CheckLimits.process) { }
        )
        runBlocking { appLoader.load(cover); appLoader.checksDone() }
        assertEquals(1, fake.requestedUrls.size)

        repeat(3) { shown() }
        runBlocking { delay(500) }
        assertEquals(1, fake.requestedUrls.size)
    }
}

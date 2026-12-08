package com.astrovm.crosstune

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.shadows.ShadowNetwork
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A cover shown again is there at once, in its color, rather than fading in each time. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoversTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val fake = FakeSpotify()

    private fun coverShown() = composeRule.onAllNodesWithTag(ARTWORK_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aCoverShownAgainIsThereOnTheFirstFrameInItsColor() {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined)
        var shown by mutableStateOf(true)
        var color: Color? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalCovers provides loader) {
                if (shown) {
                    CoverArt(COVER, loader::load, size = 48.dp)
                    color = coverColor(COVER, loader::load)
                }
            }
        }
        composeRule.waitUntilRunningMain { color != null && coverShown() }
        val first = color
        val asked = fake.requestedUrls.size
        shown = false
        composeRule.waitForIdle()
        assertTrue(!coverShown())

        // Back, it's drawn with its color on the very first frame, before anything's loaded.
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            color = null
            shown = true
            // Told now, rather than whenever Compose gets round to it, so the next frame is the first.
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertNotNull(first)
        assertEquals(first, color)
        assertTrue(coverShown())
        assertEquals(asked, fake.requestedUrls.size)
    }

    @Test
    fun aCoversColorLeansToItsOwnHueBrightenedSoADarkOneStillTints() {
        fun solid(argb: Int) = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }.asImageBitmap()
        val covers = mapOf("red" to solid(android.graphics.Color.RED), "night" to solid(0xFF101040.toInt()))
        var url by mutableStateOf("red")
        var color: Color? = null
        composeRule.setContent { color = coverColor(url) { covers[it] } }
        fun hsv(): FloatArray = FloatArray(3).also { android.graphics.Color.colorToHSV(checkNotNull(color) { "Expected a color" }.toArgb(), it) }
        composeRule.waitUntilRunningMain(5_000) { color != null }
        // Pure red, toned down a little.
        hsv().let { assertEquals(0f, it[0], 1f); assertEquals(0.9f, it[1], 0.01f); assertEquals(0.95f, it[2], 0.01f) }
        url = "night"
        composeRule.waitForIdle()
        composeRule.waitUntilRunningMain(5_000) { hsv()[0] > 200f }
        // A dark blue keeps its hue, lit up enough to show.
        hsv().let { assertEquals(240f, it[0], 1f); assertEquals(0.75f, it[1], 0.01f); assertEquals(0.55f, it[2], 0.01f) }
    }

    /** A cover a week old on disk, and a loader that asks about it as the screen draws it; the server has another by then. */
    private fun staleCover(): Pair<File, ArtworkLoader> {
        val dir = createTempDirectory("artwork").toFile()
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png(size = if (fake.requestedUrls.size == 1) 4 else 8)) }
        runBlocking { ArtworkLoader(fake.client(), Dispatchers.Unconfined, cacheDir = dir).load(COVER) }
        val name = java.security.MessageDigest.getInstance("SHA-256").digest(COVER.toByteArray()).joinToString("") { "%02x".format(it) }
        File(dir, name).setLastModified(0)
        return dir to ArtworkLoader(
            fake.client(), Dispatchers.Unconfined, cacheDir = dir,
            checks = CoverChecks(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), { ShadowNetwork.newInstance(1) }) {}
        )
    }

    @Test
    fun aCoverFetchedAgainBecauseItChangedShowsInPlaceOfTheOneItHad() {
        val (dir, loader) = staleCover()
        val shown = CopyOnWriteArrayList<Int?>()
        composeRule.setContent {
            CompositionLocalProvider(LocalCovers provides loader) {
                CoverArt(COVER, { url -> loader.load(url).also { shown += it?.width } }, size = 48.dp)
            }
        }
        // What's on disk first, then the picture that came.
        composeRule.waitUntilRunningMain(5_000) { shown.lastOrNull() == 8 }
        assertEquals(4, shown.first())
        assertEquals(2, fake.requestedUrls.size)
        dir.deleteRecursively()
    }

    @Test
    fun theColorOfACoverFetchedAgainIsWorkedOutAgain() {
        val (dir, loader) = staleCover()
        val colored = CopyOnWriteArrayList<Int?>()
        composeRule.setContent {
            CompositionLocalProvider(LocalCovers provides loader) {
                coverColor(COVER) { url -> loader.load(url).also { colored += it?.width } }
            }
        }
        composeRule.waitUntilRunningMain(5_000) { colored.lastOrNull() == 8 }
        assertEquals(4, colored.first())
        dir.deleteRecursively()
    }

    @Test
    fun aCoverLeansToItsOwnColorBrightenedAndNotTooPale() {
        val red = java.io.ByteArrayOutputStream().also { out ->
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(android.graphics.Color.RED) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        fake.handler = { request -> FakeSpotify.image(request, red) }
        val loader = ArtworkLoader(fake.client(), Dispatchers.Unconfined)
        var color: Color? = null
        composeRule.setContent { CompositionLocalProvider(LocalCovers provides loader) { color = coverColor(COVER, loader::load) } }
        composeRule.waitUntilRunningMain(5_000) { color != null }
        // Pure red, kept to the saturation and the brightness the glow wears.
        assertEquals(Color.hsv(0f, 0.9f, 0.95f), color)
    }

    private companion object {
        const val COVER = "https://img.example/cover.jpg"
    }
}

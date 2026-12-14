package com.astrovm.crosstune

import android.content.Context
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowSystemProperties

/** What a screen asks of the visuals reaches what draws them, each time it asks. */
@RunWith(RobolectricTestRunner::class)
class MilkdropVisualsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeMilkdrop : Milkdrop {
        var shows = 0
        /** The text of each preset shown. */
        val texts = mutableListOf<String>()
        val darkened = mutableListOf<Pair<Float, Float>>()
        /** How long the phone takes to draw a frame, on Android's clock. */
        var drawMs = 0L

        override fun open(width: Int, height: Int) = true
        override fun size(width: Int, height: Int) = Unit
        override fun show(preset: String, smooth: Boolean): Boolean {
            shows++
            texts += preset
            return true
        }
        override fun hear(samples: ByteArray, count: Int) = Unit
        override fun draw() = SystemClock.sleep(drawMs)
        override fun darken(shade: Float, ceiling: Float) {
            darkened += shade to ceiling
        }
        override fun finish() = Unit
        override fun close() = Unit
    }

    private val milkdrop = FakeMilkdrop()
    private var play by mutableStateOf(VisualsPlay())
    private var shown by mutableStateOf(true)
    /** Where the screen puts them. */
    private var place by mutableStateOf<Modifier>(Modifier)
    private lateinit var root: View
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val store = VisualsStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
    /** A visual that comes with the app. */
    private val name = milkdropPresets(app.assets).first()

    @Before
    fun fakeTheVisuals() {
        MainActivity.milkdropFactory = { milkdrop }
        MainActivity.soundTapFactory = { null }
    }

    @After
    fun putTheVisualsBack() {
        MainActivity.milkdropFactory = ::NativeMilkdrop
        MainActivity.soundTapFactory = MainActivity.phoneSound::open
        ShadowSystemProperties.reset()
    }

    private fun View.visuals(): MilkdropView? =
        this as? MilkdropView ?: (this as? ViewGroup)?.children?.firstNotNullOfOrNull { it.visuals() }

    /** The renderer behind the visuals on screen, by default MilkDrop's, started and past its first frame, as the GL thread would have it. */
    private fun drawing(): MilkdropRenderer {
        composeRule.setContent {
            root = LocalView.current
            if (shown) LocalVisuals.current(play, place)
        }
        return started()
    }

    /** The renderer on screen now, started as [drawing] has it. */
    private fun started(): MilkdropRenderer {
        composeRule.waitForIdle()
        val renderer = checkNotNull(root.visuals()).renderer
        renderer.created()
        renderer.frame()
        return renderer
    }

    /** [frames] frames, each drawn in [ms] of Android's clock. */
    private fun MilkdropRenderer.draw(frames: Int, ms: Long) {
        milkdrop.drawMs = ms
        repeat(frames) { frame() }
    }

    @Test
    fun theVisualsAreWhereTheScreenPutsThemAndMoveWhenOnlyThatChanges() {
        place = Modifier.testTag("behind the words")
        drawing()
        composeRule.onNodeWithTag("behind the words").assertExists()
        // Asked for the same visuals somewhere else, as when the words make room, they're drawn there.
        place = Modifier.testTag("over the card")
        composeRule.onNodeWithTag("over the card").assertExists()
        composeRule.onNodeWithTag("behind the words").assertDoesNotExist()
    }

    @Test
    fun askingForTheNextVisualMovesOn() {
        val renderer = drawing()
        assertEquals(1, milkdrop.shows)
        play = play.copy(skips = 1)
        composeRule.waitForIdle()
        renderer.frame()
        assertEquals(2, milkdrop.shows)
    }

    @Test
    fun aVisualPickedAloneIsTheOneDrawnFromItsMilkFile() {
        play = VisualsPlay(only = name)
        val renderer = drawing()
        play = play.copy(skips = 1)
        composeRule.waitForIdle()
        renderer.frame()
        assertEquals(List(2) { milkdropPreset(app.assets, name) }, milkdrop.texts)
    }

    @Test
    fun droppingAVisualMovesOn() {
        val renderer = drawing()
        assertEquals(1, milkdrop.shows)
        play = play.copy(drops = 1)
        composeRule.waitForIdle()
        renderer.frame()
        assertEquals(2, milkdrop.shows)
    }

    @Test
    fun aVisualDroppedIsKeptOffInSettings() {
        play = VisualsPlay(only = name)
        val renderer = drawing()
        play = play.copy(drops = 1)
        composeRule.waitForIdle()
        renderer.frame()
        assertEquals(setOf(name), store.load().off)
    }

    @Test
    fun aVisualTooSlowIsDrawnSmallerThenFoundSlowAndKeptSoInSettings() {
        // As the app has, its settings read once as it starts.
        store.load()
        play = VisualsPlay(only = name)
        // A frame each 40 ms, under 30 a second, for 20 seconds.
        drawing().draw(500, 40)
        val settings = store.load()
        assertEquals(mapOf(name to VISUALS_SIZES.lastIndex), settings.sizes)
        assertEquals(setOf(name), settings.slowOnce)
    }

    @Test
    fun framesDrawnWhileTheAppWorksThePhoneHardArentTimed() {
        play = VisualsPlay(only = name)
        val renderer = drawing()
        Busy.during { renderer.draw(500, 40) }
        assertEquals(VisualsSettings(), store.load())
    }

    @Test
    fun onAHotPhoneAVisualTooSlowIsDrawnSmallerButNotFoundSlowTillTheVisualsGo() {
        store.load()
        play = VisualsPlay(only = name)
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        val renderer = drawing()
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_MODERATE)
        renderer.draw(500, 40)
        val settings = store.load()
        assertEquals(mapOf(name to VISUALS_SIZES.lastIndex), settings.sizes)
        assertEquals(emptySet<String>(), settings.slowOnce)
        // Gone from the screen, they stop following the heat.
        shown = false
        composeRule.waitForIdle()
        assertEquals(0, power.thermalStatusListeners.size)
    }

    @Test
    fun eachSecondTheScreenIsToldHowFastTheVisualsDraw() {
        val told = mutableListOf<Int>()
        play = VisualsPlay(only = name, onFps = { told += it })
        val renderer = drawing()
        // 25 frames a second, each drawn in 40 ms.
        renderer.draw(60, 40)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(25, told.last())
        // Told what to tell now, it tells that from the next second on.
        val toldNow = mutableListOf<Int>()
        play = play.copy(onFps = { toldNow += it })
        composeRule.waitForIdle()
        val before = told.size
        renderer.draw(60, 40)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, told.size)
        assertEquals(25, toldNow.last())
    }

    @Test
    fun framesAreDrawnNoFasterThan30ASecond() {
        val renderer = drawing()
        // Android's clock here moves only when a test moves it, so each frame's wait is known: the rest of its time
        // since the last. Interrupted, a wait on this thread ends at once and says so. How long it waits is MilkdropTest's,
        // on a clock of its own; this is that the renderer on screen reads Android's clock and waits on this thread.
        ShadowSystemClock.advanceBy(Duration.ofMillis(MilkdropRenderer.FRAME_MS - 1))
        val waited = interrupted { assertThrows(InterruptedException::class.java) { renderer.frame() } }
        val from = waited.stackTrace.dropWhile { it.className == Thread::class.java.name }
        val renderers = MilkdropRenderer::class.java.name
        assertEquals("frame", from.first { it.className == renderers }.methodName)
        assertEquals(listOf<String>(), from.takeWhile { it.className != renderers }.map { it.className }.filterNot { it.startsWith("$renderers$") })
        // A frame's time later, there's none left to wait.
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        assertTrue("still interrupted", interrupted { renderer.frame(); Thread.currentThread().isInterrupted })
    }

    /** [block] run on this thread interrupted, which is no longer once it's done. */
    private fun <T> interrupted(block: () -> T): T {
        Thread.currentThread().interrupt()
        try {
            return block()
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun aDebugSizeSetOnThePhoneDrawsEveryVisualAtItAlone() {
        ShadowSystemProperties.override("debug.crosstune.visuals_size", "0")
        assertEquals(0, drawing().size)
        // Each time they start over, it's read again; a size there's no such one of is no size.
        listOf("3" to 3, "4" to MilkdropRenderer.START_SIZE, "-1" to MilkdropRenderer.START_SIZE, "x" to MilkdropRenderer.START_SIZE).forEach { (set, size) ->
            ShadowSystemProperties.override("debug.crosstune.visuals_size", set)
            play = play.copy(hears = !play.hears)
            assertEquals(set, size, started().size)
        }
    }

    @Test
    fun theDebugModeSetOnThePhoneLogsHowFastEachVisualDraws() {
        ShadowSystemProperties.override("debug.crosstune.visuals_bench", "1")
        play = VisualsPlay(only = name)
        milkdrop.drawMs = 20
        drawing().draw(80, 20)
        assertEquals(listOf("$name: 50", "slowest first: $name: 50"), ShadowLog.getLogsForTag("CrosstuneVisuals").map { it.msg })
    }

    @Test
    fun aNewShadeAndCeilingDarkenTheNextFrame() {
        val renderer = drawing()
        play = play.copy(shade = 0.6f, ceiling = 0.3f)
        composeRule.waitForIdle()
        renderer.frame()
        assertEquals(0.6f to 0.3f, milkdrop.darkened.last())
    }

    @Test
    fun newSettingsReachWhatDraws() {
        val renderer = drawing()
        val settings = VisualsSettings(changeMs = 12_345)
        play = play.copy(settings = settings)
        composeRule.waitForIdle()
        assertEquals(settings, renderer.settings)
    }
}

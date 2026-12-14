package com.astrovm.crosstune

import android.app.Activity
import android.app.Application
import android.media.audiofx.AudioEffect
import android.media.audiofx.Visualizer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowVisualizer
import kotlin.random.Random

/** MilkDrop visuals: the presets that come with the app, what they hear, and when each is drawn. */
@RunWith(RobolectricTestRunner::class)
class MilkdropTest {

    /** Records what it's told to do, as projectM would do it. */
    private class FakeMilkdrop(private val opens: Boolean = true, private val fails: String? = null) : Milkdrop {
        val calls = mutableListOf<String>()
        val heard = mutableListOf<List<Byte>>()
        val opened = CountDownLatch(1)

        override fun open(width: Int, height: Int) = opens.also {
            calls += "open"
            opened.countDown()
        }
        override fun size(width: Int, height: Int) {
            calls += "size ${width}x$height"
        }
        /** Presets this phone can't load. */
        var broken = emptySet<String>()
        /** How many presets it may be asked to show: a renderer that keeps asking fails here, rather than once the memory's gone. */
        var showsLeft = Int.MAX_VALUE
        var mayDraw = true

        override fun show(preset: String, smooth: Boolean): Boolean {
            check(showsLeft-- > 0) { "Asked to show more presets than the test allows" }
            calls += "show $preset${if (smooth) " smoothly" else ""}"
            return preset !in broken
        }
        override fun hear(samples: ByteArray, count: Int) {
            heard += samples.take(count)
        }
        override fun draw() {
            assertTrue("Drew a frame without a size", mayDraw)
            calls += "draw"
            if (fails == "draw") throw IllegalStateException("projectM failed to draw")
        }
        override fun darken(shade: Float, ceiling: Float) {
            calls += "darken $shade $ceiling"
        }
        override fun finish() = Unit
        override fun close() {
            calls += "close"
            if (fails == "close") throw IllegalStateException("projectM failed to close")
        }
    }

    /**
     * [milkdrop] drawn on a GL thread of its own, sized when [sized], until it ends by itself or, when [finish], is told to
     * once it's started; what went wrong on it, if anything.
     */
    private fun drawn(milkdrop: FakeMilkdrop, sized: Boolean, finish: Boolean, released: () -> Unit): Throwable? {
        var thrown: Throwable? = null
        val renderer = renderer(milkdrop)
        val thread = GlThread(Any(), renderer, release = released)
        thread.setUncaughtExceptionHandler { _, e -> thrown = e }
        if (sized) thread.resize(360, 772) else milkdrop.mayDraw = false
        thread.start()
        if (finish) {
            assertTrue(milkdrop.opened.await(10, TimeUnit.SECONDS))
            onScreen { thread.finish() }
        }
        thread.join(10_000)
        assertFalse("the GL thread didn't end", thread.isAlive)
        assertFalse("the next surface cannot use the renderer", renderer.threads.isLocked)
        return thrown
    }

    @Test(timeout = 25_000)
    fun drawingDoneTheVisualsAreStoppedAndTheSurfaceLetGo() {
        val milkdrop = FakeMilkdrop()
        var released = false
        assertNull(drawn(milkdrop, sized = false, finish = true) { released = true })
        assertEquals("open", milkdrop.calls.first())
        assertEquals("close", milkdrop.calls.last())
        assertTrue(released)
    }

    @Test(timeout = 15_000)
    fun visualsThatFailPartwayAreStoppedAndTheSurfaceLetGo() {
        val milkdrop = FakeMilkdrop(fails = "draw")
        var released = false
        // Never told to finish: the failed frame ends it.
        assertNull(drawn(milkdrop, sized = true, finish = false) { released = true })
        assertEquals(listOf("draw", "close"), milkdrop.calls.filter { it == "draw" || it == "close" })
        assertTrue(released)
    }

    @Test
    fun visualsThatFailToStopStillLetTheSurfaceGo() {
        val milkdrop = FakeMilkdrop(fails = "close")
        var released = false
        assertNull(drawn(milkdrop, sized = false, finish = true) { released = true })
        assertEquals("close", milkdrop.calls.last())
        assertTrue(released)
    }

    /** Hears [sound] each time, until closed. */
    private class FakeTap(var sound: ByteArray = byteArrayOf()) : SoundTap {
        var closed = false
        override val rateHz = 48_000

        override fun read(into: ByteArray): Int {
            sound.copyInto(into)
            return sound.size
        }

        override fun close() {
            closed = true
        }
    }

    private var clock = 1_000L
    private val sleeps = mutableListOf<Long>()

    private fun renderer(milkdrop: Milkdrop, tap: SoundTap? = FakeTap(), presets: List<String> = listOf("a", "b", "c")) =
        MilkdropRenderer(milkdrop, { presets }, { tap }, Random(1), now = { clock }, sleep = { sleeps += it; clock += it }, settings = VisualsSettings(changeMs = 10_000))

    @Test
    fun itStartsOnAPresetAtOnceAndMovesOnToEachInTurnBlendingIn() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        val first = milkdrop.calls.last()
        assertTrue(first.startsWith("show ") && !first.endsWith("smoothly"))
        val order = listOf("a", "b", "c").shuffled(Random(1))
        assertEquals("show ${order[0]}", first)

        // Not yet time for the next one.
        clock += 9_000
        renderer.frame()
        assertEquals(1, milkdrop.calls.count { it.startsWith("show") })
        clock += 1_000
        renderer.frame()
        assertEquals("show ${order[1]} smoothly", milkdrop.calls.dropLast(1).last())
        // After the last, the first again.
        clock += 10_000
        renderer.frame()
        clock += 10_000
        renderer.frame()
        assertEquals("show ${order[0]} smoothly", milkdrop.calls.dropLast(1).last())
    }

    @Test
    fun wordsOverThemDarkenEachFrameAsItsDrawnAndOnlyThen() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        renderer.frame()
        assertEquals("draw", milkdrop.calls.last())
        renderer.follow(VisualsPlay(shade = 0.6f))
        clock += 40
        renderer.frame()
        assertEquals(listOf("draw", "darken 0.6 1.0"), milkdrop.calls.takeLast(2))
        renderer.follow(VisualsPlay(shade = 0.6f, ceiling = 0.2f))
        clock += 40
        renderer.frame()
        assertEquals(listOf("draw", "darken 0.6 0.2"), milkdrop.calls.takeLast(2))
    }

    @Test
    fun whatTheScreenAsksOfTheVisualsIsWhatTheyDraw() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        renderer.follow(VisualsPlay(shade = 0.5f, ceiling = 0.3f))
        renderer.frame()
        assertEquals(listOf("draw", "darken 0.5 0.3"), milkdrop.calls.takeLast(2))
    }

    @Test
    fun aCeilingAloneStillHoldsTheBrightestDown() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        renderer.follow(VisualsPlay(ceiling = 0.2f))
        renderer.frame()
        assertEquals(listOf("draw", "darken 0.0 0.2"), milkdrop.calls.takeLast(2))
    }

    @Test
    fun eachFrameDrawsWhatItHearsNoFasterThan30ASecond() {
        val milkdrop = FakeMilkdrop()
        val tap = FakeTap(byteArrayOf(1, 2, 3))
        val renderer = renderer(milkdrop, tap)
        renderer.created()
        renderer.frame()
        assertEquals(listOf<Byte>(1, 2, 3), milkdrop.heard.single())
        assertEquals("draw", milkdrop.calls.last())
        // Asked again straight away, it waits out the rest of the frame.
        clock += 10
        renderer.frame()
        assertEquals(listOf(MilkdropRenderer.FRAME_MS - 10), sleeps)
        // Asked late, it draws at once; asked right on time, too.
        clock += 100
        renderer.frame()
        clock += MilkdropRenderer.FRAME_MS
        renderer.frame()
        assertEquals(1, sleeps.size)

        // Nothing heard, a soft wave instead, so presets that fade in silence still show.
        tap.sound = byteArrayOf()
        renderer.frame()
        assertEquals(5, milkdrop.heard.size)
        assertEquals(OutputMixTap.SAMPLES, milkdrop.heard.last().size)
        assertTrue(milkdrop.heard.last().any { it != 128.toByte() })

        // Flat silence, as Android gives when nothing plays, is the same.
        tap.sound = ByteArray(8) { 128.toByte() }
        clock += 100
        renderer.frame()
        assertEquals(OutputMixTap.SAMPLES, milkdrop.heard.last().size)
        assertTrue(milkdrop.heard.last().any { it != 128.toByte() })
        // So is a hair either side of the centre, but no more than a hair.
        tap.sound = byteArrayOf(126.toByte(), 130.toByte())
        clock += 100
        renderer.frame()
        assertEquals(OutputMixTap.SAMPLES, milkdrop.heard.last().size)
        listOf(125, 131).forEach { sample ->
            tap.sound = byteArrayOf(128.toByte(), sample.toByte())
            clock += 100
            renderer.frame()
            assertEquals(listOf(128.toByte(), sample.toByte()), milkdrop.heard.last())
        }
    }

    @Test
    fun itsSizeIsOnlySetWhenItChanges() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        renderer.sized(360, 772)
        renderer.sized(360, 772)
        renderer.sized(360, 800)
        renderer.sized(400, 800)
        assertEquals(listOf("size 360x772", "size 360x800", "size 400x800"), milkdrop.calls.filter { it.startsWith("size") })
    }

    @Test
    fun comingBackItsGivenItsSizeAgainThoughItsTheSame() {
        // Back from another app, a new projectM starts at no size, so the same size is set again.
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop)
        renderer.created()
        renderer.sized(360, 772)
        renderer.stop()
        renderer.created()
        renderer.sized(360, 772)
        assertEquals(listOf("size 360x772", "size 360x772"), milkdrop.calls.filter { it.startsWith("size") })
    }

    @Test
    fun stoppedItLetsGoOfTheSoundAndOfProjectM() {
        val milkdrop = FakeMilkdrop()
        val tap = FakeTap()
        val renderer = renderer(milkdrop, tap)
        renderer.created()
        renderer.stop()
        assertTrue(tap.closed)
        assertEquals("close", milkdrop.calls.last())
        // Stopped twice, it closes once; and draws nothing more.
        renderer.stop()
        renderer.frame()
        renderer.sized(10, 10)
        assertEquals("close", milkdrop.calls.last())
    }

    @Test
    fun withoutProjectMNothingIsDrawnOrHeard() {
        val milkdrop = FakeMilkdrop(opens = false)
        var tapped = false
        val renderer = MilkdropRenderer(milkdrop, { listOf("a") }, { tapped = true; FakeTap() })
        renderer.created()
        renderer.sized(10, 10)
        renderer.frame()
        renderer.stop()
        assertEquals(listOf("open"), milkdrop.calls)
        assertFalse(tapped)
    }

    @Test
    fun onAPhoneProjectMWasntBuiltForThereAreNoVisuals() {
        // The tests' computer has no projectM built for it, as such a phone has none.
        var tapped = false
        val renderer = MilkdropRenderer(NativeMilkdrop(ApplicationProvider.getApplicationContext()), { listOf("a") }, { tapped = true; FakeTap() })
        renderer.created()
        renderer.frame()
        renderer.stop()
        assertFalse(tapped)
    }

    @Test
    fun withNothingToHearOrNoPresetsItStillDraws() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop, tap = null, presets = emptyList())
        renderer.created()
        clock += 20_000
        renderer.frame()
        renderer.stop()
        assertEquals(listOf("open", "draw", "close"), milkdrop.calls)
        assertTrue(milkdrop.heard.all { it.size == OutputMixTap.SAMPLES })
    }

    @Test
    fun theIdleWaveSentToPresetsStaysSoftAndChangesOverTime() {
        val milkdrop = FakeMilkdrop()
        val renderer = renderer(milkdrop, tap = null)
        renderer.created()
        repeat(99) { renderer.frame() }
        val positions = listOf(0, 7, 43, 173, 501, 1023)
        // Samples from the original idle sound, at several places in the buffer and several frames.
        val expected = mapOf(
            1 to listOf(135, 139, 133, 120, 101, 146),
            5 to listOf(145, 164, 152, 119, 87, 167),
            23 to listOf(150, 153, 171, 81, 110, 127),
            99 to listOf(131, 132, 144, 117, 121, 138)
        )
        assertEquals(99, milkdrop.heard.size)
        expected.forEach { (frame, samples) ->
            val heard = milkdrop.heard[frame - 1]
            assertEquals(1024, heard.size)
            assertEquals("Frame $frame", samples, positions.map { heard[it].toUByte().toInt() })
        }
    }

    @Test
    fun eachAssetReadForTheVisualsIsClosedOnceRead() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val name = milkdropPresets(app.assets).first()
        // Android counts the assets open on the app's AssetManager: each one left open holds a file of the app's open.
        val count = android.content.res.AssetManager::class.java.getDeclaredField("mNumRefs").apply { isAccessible = true }
        fun open() = (count.get(app.assets) as java.util.concurrent.atomic.AtomicInteger).get()
        val before = open()
        val read = app.assets.open("milkdrop-kinds.txt")
        assertEquals(before + 1, open())
        read.close()
        assertEquals(before, open())
        milkdropPreset(app.assets, name)
        assertEquals("preset", before, open())
        assertNotNull(milkdropThumb(app.assets, name))
        assertEquals("still", before, open())
        // Copied again, as on a first start: with this install's copies there already, none is read.
        val textures = File(app.noBackupFilesDir, "milkdrop-textures")
        textures.deleteRecursively()
        val copies = Copies()
        assertEquals(textures, milkdropTextures(app, write = copies::write))
        assertEquals("textures", before, open())
        val names = app.assets.list("milkdrop-textures").orEmpty().toList()
        assertEquals(names.toSet(), textures.list().orEmpty().toSet() - ".installed")
        // And each file they're copied to, which holds a file of the process's own till it's closed.
        assertEquals("copies", names.sorted(), copies.closed.sorted())
    }

    @Test
    fun aTextureCopyCutShortLeavesNoFileOpen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        File(app.noBackupFilesDir, "milkdrop-textures").deleteRecursively()
        val read = mutableListOf<String>()
        // An asset that breaks after its first bytes, as a damaged install's does: its copy stops partway, with the file it went to open.
        fun breaking(path: String) = object : java.io.FilterInputStream(app.assets.open(path)) {
            var got = 0

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (got > 0) throw java.io.IOException("cut short")
                return super.read(b, off, len).also { got += it }
            }

            override fun close() {
                read += path.substringAfter('/')
                super.close()
            }
        }
        val copies = Copies()
        assertNull(milkdropTextures(app, ::breaking, copies::write))
        assertEquals("the copy", copies.opened, copies.closed)
        assertEquals("the asset", copies.opened, read)
        assertEquals(1, copies.opened.size)
    }

    /** The texture files copied to, by name, as each is opened and closed. */
    private class Copies {
        val opened = mutableListOf<String>()
        val closed = mutableListOf<String>()

        fun write(file: File): java.io.OutputStream {
            opened += file.name
            return object : java.io.FilterOutputStream(file.outputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

                override fun close() {
                    closed += file.name
                    super.close()
                }
            }
        }
    }

    @Test
    fun texturesThatCantBeCopiedOutLeaveNoAssetOpen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // A file where their folder goes: the first copy can't be made, even for a user who may write anywhere.
        val folder = app.noBackupFilesDir
        folder.deleteRecursively()
        folder.writeText("in the way")
        val count = android.content.res.AssetManager::class.java.getDeclaredField("mNumRefs").apply { isAccessible = true }
        fun open() = (count.get(app.assets) as java.util.concurrent.atomic.AtomicInteger).get()
        val before = open()
        assertNull(milkdropTextures(app))
        assertEquals(before, open())
    }

    @Test
    fun thePresetsThatComeWithTheAppAreAllMilkdropOnes() {
        val assets = ApplicationProvider.getApplicationContext<Application>().assets
        val presets = milkdropPresets(assets)
        assertTrue(presets.size >= 20)
        // By name, without .milk, each read as a .milk file.
        assertTrue(presets.none { it.endsWith(".milk") })
        assertTrue(presets.all { "[preset00]" in milkdropPreset(assets, it) })
    }

    /** README says how many visuals come with the app, which has to stay true as presets come and go. */
    @Test
    fun readmeCountsTheVisualsThatComeWithTheApp() {
        val presets = milkdropPresets(ApplicationProvider.getApplicationContext<Application>().assets)
        val readme = File("../README.md").readText()
        assertTrue(readme, "**MilkDrop visuals.** ${presets.size} [projectM]" in readme)
    }

    @Test
    fun theImagesPresetsDrawWithAreCopiedOutOnceForEachInstall() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shipped = app.assets.list("milkdrop-textures").orEmpty().sorted()
        assertTrue(shipped.isNotEmpty())
        fun bytes(name: String) = app.assets.open("milkdrop-textures/$name").use { it.readBytes() }
        val dir = checkNotNull(milkdropTextures(app)) { "Expected milkdropTextures(app) to be non-null" }
        assertEquals(shipped, checkNotNull(dir.list()) { "Expected dir.list() to be non-null" }.filterNot { it.startsWith(".") }.sorted())
        shipped.forEach { assertArrayEquals(bytes(it), File(dir, it).readBytes()) }
        // Already copied, they're left as they are.
        File(dir, shipped[0]).writeText("changed")
        File(dir, "gone.jpg").writeText("gone")
        assertEquals(dir, milkdropTextures(app))
        assertEquals("changed", File(dir, shipped[0]).readText())
        // Once the app is updated, they're copied again, and those it no longer has go.
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).lastUpdateTime += 1000
        assertEquals(dir, milkdropTextures(app))
        assertArrayEquals(bytes(shipped[0]), File(dir, shipped[0]).readBytes())
        assertFalse(File(dir, "gone.jpg").exists())
    }

    @Test
    fun theTapHearsWhatThePhonePlays() {
        val tap = OutputMixTap.open()
        assertNotNull(tap)
        val visualizer = Shadow.extract<ShadowVisualizer>(visualizerOf(checkNotNull(tap) { "Expected tap to be non-null" }))
        visualizer.setSource(object : ShadowVisualizer.VisualizerSource {
            override fun getWaveForm(waveform: ByteArray): Int {
                waveform.fill(7)
                return Visualizer.SUCCESS
            }
        })
        val samples = ByteArray(OutputMixTap.SAMPLES)
        assertEquals(OutputMixTap.SAMPLES, tap.read(samples))
        assertArrayEquals(ByteArray(OutputMixTap.SAMPLES) { 7 }, samples)
        // Too little room, or Android failing to say, is nothing heard.
        assertEquals(0, tap.read(ByteArray(16)))
        visualizer.setSource(object : ShadowVisualizer.VisualizerSource {
            override fun getWaveForm(waveform: ByteArray) = AudioEffect.ERROR
        })
        assertEquals(0, tap.read(samples))
        // Taken away meanwhile, it hears nothing rather than crashing.
        visualizer.setSource(object : ShadowVisualizer.VisualizerSource {
            override fun getWaveForm(waveform: ByteArray): Int = throw IllegalStateException("Visualizer not enabled")
        })
        assertEquals(0, tap.read(samples))
        tap.close()
    }

    @Test
    @Config(shadows = [AudibleMixVisualizer::class])
    fun theActivitySharesThePhonesOutputMixThroughItsRealTap() {
        val first = checkNotNull(MainActivity.soundTapFactory())
        try {
            val second = checkNotNull(MainActivity.soundTapFactory())
            try {
                val samples = ByteArray(OutputMixTap.SAMPLES)
                assertEquals(OutputMixTap.SAMPLES, first.read(samples))
                assertArrayEquals(ByteArray(OutputMixTap.SAMPLES) { 7 }, samples)

                first.close()

                assertEquals(0, first.read(samples))
                assertEquals(OutputMixTap.SAMPLES, second.read(samples))
            } finally {
                second.close()
            }
        } finally {
            first.close()
        }
    }

    @Implements(Visualizer::class)
    class AudibleMixVisualizer : ShadowVisualizer() {
        @Implementation
        override fun native_getWaveForm(waveform: ByteArray): Int {
            waveform.fill(7)
            return Visualizer.SUCCESS
        }
    }

    @Test
    @Config(shadows = [SamplingRateVisualizer::class])
    fun theTapReportsHertzAndClosesTheVisualizerWhenDone() {
        for ((millihertz, hertz) in listOf(44_100_000 to 44_100, 1_000 to 1, 999 to 48_000, -1_000 to 48_000)) {
            val visualizer = Visualizer(0)
            Shadow.extract<SamplingRateVisualizer>(visualizer).millihertz = millihertz
            val tap = checkNotNull(OutputMixTap.open { visualizer })
            assertEquals(hertz, tap.rateHz)
            tap.close()
            assertThrows(IllegalStateException::class.java) { visualizer.enabled }
        }
    }

    @Implements(Visualizer::class)
    class SamplingRateVisualizer : ShadowVisualizer() {
        var millihertz = 0

        @Implementation
        override fun native_getSamplingRate() = millihertz
    }

    @Test
    fun theTapSharesTheSoundTheVisualsAlreadyHear() {
        // The visuals already hear the phone's sound: another made on it shares theirs, running, as it is.
        val tap = OutputMixTap.open {
            Visualizer(0).also {
                // Sized and started by the visuals' own tap.
                it.captureSize = OutputMixTap.SAMPLES
                it.enabled = true
                val shadow = Shadow.extract<ShadowVisualizer>(it)
                shadow.setSource(object : ShadowVisualizer.VisualizerSource {
                    override fun getWaveForm(waveform: ByteArray): Int {
                        waveform.fill(7)
                        return Visualizer.SUCCESS
                    }
                })
            }
        }
        assertNotNull(tap)
        val samples = ByteArray(OutputMixTap.SAMPLES)
        assertEquals(OutputMixTap.SAMPLES, checkNotNull(tap) { "Expected tap to be non-null" }.read(samples))
        assertArrayEquals(ByteArray(OutputMixTap.SAMPLES) { 7 }, samples)
        tap.close()
    }

    @Test
    fun whateverHearsThePhonesSoundSharesOneTap() {
        // Android hands the sound to the newest of an app's visualizers only, so a second would leave the first hearing nothing.
        var made = 0
        var released = 0
        val sound = SharedSoundTap {
            made++
            object : SoundTap {
                override fun read(into: ByteArray): Int = into.size.also { into.fill(7) }
                override fun close() { released++ }
                override val rateHz = 44_100
            }
        }
        val visuals = checkNotNull(sound.open()) { "Expected sound.open() to be non-null" }
        val shazam = checkNotNull(sound.open()) { "Expected sound.open() to be non-null" }
        assertEquals(1, made)
        assertEquals(44_100, shazam.rateHz)
        val heard = ByteArray(4)
        assertEquals(4, shazam.read(heard))
        assertArrayEquals(ByteArray(4) { 7 }, heard)
        // Shazam done with it, it hears no more, and the visuals still do; closing twice changes nothing.
        shazam.close()
        shazam.close()
        assertEquals(0, released)
        assertEquals(0, shazam.read(heard))
        assertEquals(4, visuals.read(heard))
        // Let go once nothing needs it, and opened again when something does.
        visuals.close()
        assertEquals(1, released)
        checkNotNull(sound.open()) { "Expected sound.open() to be non-null" }.close()
        assertEquals(2, made)
        assertEquals(2, released)
        // A phone that won't share its sound gives none, and is asked again next time.
        var asked = 0
        val refused = SharedSoundTap { asked++; null }
        assertNull(refused.open())
        assertNull(refused.open())
        assertEquals(2, asked)
    }

    @Test
    fun aPhoneThatWontShareItsSoundHasNoTap() {
        // Made, but not ready to use, as without the permission; it's let go of all the same.
        var released = false
        assertNull(
            OutputMixTap.open {
                Visualizer(0).also {
                    val shadow = Shadow.extract<ShadowVisualizer>(it)
                    shadow.setSource(object : ShadowVisualizer.VisualizerSource {
                        override fun release() {
                            released = true
                        }
                    })
                    shadow.setState(Visualizer.STATE_UNINITIALIZED)
                }
            }
        )
        assertTrue(released)
        // One that can't even be made is no tap either.
        assertNull(OutputMixTap.open { throw UnsupportedOperationException("No visualizer here") })
    }

    // A drawing thread that keeps its lock must fail the callback, even when it has already exited.
    private fun <T> onScreen(action: () -> T): T {
        val screen = Executors.newSingleThreadExecutor { Thread(it, "Test screen").apply { isDaemon = true } }
        return try {
            screen.submit<T> { action() }.get(2, TimeUnit.SECONDS)
        } finally {
            screen.shutdownNow()
        }
    }

    @Test
    fun theSurfaceIsLetGoByTheThreadDrawingOnItOnceItsDone() {
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), MilkdropRenderer(FakeMilkdrop(), { emptyList() }, { null }))
        // With nothing drawing, Android lets it go.
        assertTrue(view.onSurfaceTextureDestroyed(android.graphics.SurfaceTexture(0)))
        val released = java.util.concurrent.CountDownLatch(1)
        val surface = object : android.graphics.SurfaceTexture(0) {
            override fun release() = released.countDown()
        }
        view.onSurfaceTextureAvailable(surface, 100, 100)
        // The drawing thread releases the surface. The screen can return before that happens.
        assertFalse(onScreen { view.onSurfaceTextureDestroyed(surface) })
        assertTrue(released.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun thePreviewsFramesFollowTheSizeThePresetIsDrawnAt() {
        // Keeping up at half the size and at two thirds, it's tried sharper; too slow at full size, back.
        val milkdrop = SizedMilkdrop(listOf(60L, 20L, 20L, 20L))
        val (renderer) = sized(milkdrop)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = MilkdropView(activity, renderer)
        // Android tells the view itself when its surface comes and goes.
        assertSame(view, view.surfaceTextureListener)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(view.width > 0 && view.height > 0)
        val buffers = mutableListOf<Pair<Int, Int>>()
        val surface = object : android.graphics.SurfaceTexture(0) {
            override fun setDefaultBufferSize(width: Int, height: Int) {
                buffers += width to height
            }
        }
        renderer.created()
        // A size changed before there's a surface waits for one.
        renderer.drawFor(9_000)
        assertEquals(1, renderer.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<Pair<Int, Int>>(), buffers)
        view.setSurfaceTexture(surface)
        renderer.drawFor(5_500)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(drawn(view.width, 0) to drawn(view.height, 0), buffers.last())
        renderer.drawFor(2_000)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(drawn(view.width, 1) to drawn(view.height, 1), buffers.last())
        surface.release()
    }

    private fun visualizerOf(tap: OutputMixTap): Visualizer =
        OutputMixTap::class.java.getDeclaredField("visualizer").apply { isAccessible = true }.get(tap) as Visualizer

    @Test
    fun aPresetThatWontLoadIsPassedOverForTheNext() {
        val milkdrop = FakeMilkdrop()
        val order = listOf("a", "b", "c").shuffled(Random(1))
        milkdrop.broken = setOf(order[0])
        val renderer = renderer(milkdrop)
        renderer.created()
        assertEquals(listOf("show ${order[0]}", "show ${order[1]}"), milkdrop.calls.filter { it.startsWith("show") })
        // None loading at all, each is tried once, and it still draws.
        val none = FakeMilkdrop().apply {
            broken = setOf("a", "b", "c")
            showsLeft = 3
        }
        renderer(none).apply { created(); frame() }
        assertEquals(3, none.calls.count { it.startsWith("show") })
        assertEquals("draw", none.calls.last())
    }

    @Test
    fun nextMovesOnAtTheNextFrameOncePerAsk() {
        val milkdrop = FakeMilkdrop()
        val renderer = MilkdropRenderer(milkdrop, { listOf("a", "b", "c") }, { null }, Random(1), now = { clock }, sleep = {}, settings = VisualsSettings(changeMs = 10_000), skips = 2)
        renderer.created()
        // Asks from before it started aren't made.
        renderer.frame()
        assertEquals(1, milkdrop.calls.count { it.startsWith("show") })
        renderer.skipTo(3)
        renderer.frame()
        renderer.frame()
        assertEquals(2, milkdrop.calls.count { it.startsWith("show") })
        assertTrue(milkdrop.calls.last { it.startsWith("show") }.endsWith("smoothly"))
    }

    /**
     * projectM asking for each preset's frame in [drawMs] of the clock, and the phone drawing it in
     * [finishMs] more; the same as [FakeMilkdrop] otherwise.
     */
    private inner class TimedMilkdrop(private val drawMs: Map<String, Long>, private val finishMs: Map<String, Long> = emptyMap()) : Milkdrop {
        val shows = mutableListOf<String>()
        private var showing = ""

        override fun open(width: Int, height: Int) = true
        override fun size(width: Int, height: Int) = Unit
        override fun show(preset: String, smooth: Boolean): Boolean {
            shows += preset
            showing = preset
            return true
        }
        var hears = 0
        override fun hear(samples: ByteArray, count: Int) {
            hears++
        }
        override fun draw() {
            clock += drawMs.getValue(showing)
        }
        override fun darken(shade: Float, ceiling: Float) = Unit
        override fun finish() {
            clock += finishMs[showing] ?: 0
        }
        override fun close() = Unit
    }

    @Test
    fun evenTheShortestIntervalTimesHeavyVisualsBeforeChangingThem() {
        val slow = mutableListOf<String>()
        val renderer = timed(
            TimedMilkdrop(mapOf("a" to 60L, "b" to 60L, "c" to 60L)),
            VisualsSettings(changeMs = VisualsSettings.CHANGE_EVERY.first()), onTooSlow = { slow += it }
        )
        renderer.created()
        repeat(400) { renderer.frame() }
        assertEquals(setOf("a", "b", "c"), slow.toSet())
    }

    /**
     * Told of each preset found [onTooSlow], and of each [onFastEnough]. Each is drawn at the smallest
     * size already, as one found too slow at a bigger one is drawn smaller first.
     */
    private fun timed(milkdrop: Milkdrop, settings: VisualsSettings = VisualsSettings(), onTooSlow: (String) -> Unit = {}, onDrop: (String) -> Unit = {}, onFastEnough: (String) -> Unit = {}) =
        MilkdropRenderer(
            milkdrop, { listOf("a", "b", "c") }, { null }, Random(1), now = { clock }, sleep = { clock += it },
            settings = settings.copy(sizes = listOf("a", "b", "c").associateWith { VISUALS_SIZES.lastIndex }),
            onTimed = { name, slow -> if (slow) onTooSlow(name) else onFastEnough(name) }, onDrop = onDrop
        )

    /** Drawn by [milkdrop], each preset at the size [sizes] start it at, told of each size it's drawn at, sharper than [tooSharp] untried. */
    private fun sized(milkdrop: SizedMilkdrop, sizes: Map<String, Int> = emptyMap(), busy: () -> Boolean = { false }, hot: () -> Boolean = { false }, fixedSize: Int? = null, onTooSlow: (String) -> Unit = {}, tooSharp: MutableMap<String, Int> = mutableMapOf()): Pair<MilkdropRenderer, MutableList<Pair<String, Int>>> {
        val told = mutableListOf<Pair<String, Int>>()
        val renderer = MilkdropRenderer(
            milkdrop, { listOf("a") }, { null }, Random(1), now = { clock }, sleep = { clock += it },
            settings = VisualsSettings(changeMs = VisualsSettings.NEVER, sizes = sizes),
            onTimed = { name, slow -> if (slow) onTooSlow(name) }, onSized = { name, size -> told += name to size }, busy = busy, hot = hot, fixedSize = fixedSize, tooSharp = tooSharp
        )
        milkdrop.renderer = renderer
        return renderer to told
    }

    /** projectM drawing a frame in [ms] for each size, an index into [VISUALS_SIZES]: the smaller, the faster. */
    private inner class SizedMilkdrop(private val ms: List<Long>) : Milkdrop {
        lateinit var renderer: MilkdropRenderer
        val shows = mutableListOf<String>()
        override fun open(width: Int, height: Int) = true
        override fun size(width: Int, height: Int) = Unit
        override fun show(preset: String, smooth: Boolean) = true.also { shows += preset }
        override fun hear(samples: ByteArray, count: Int) = Unit
        override fun draw() {
            clock += ms[renderer.size]
        }
        override fun darken(shade: Float, ceiling: Float) = Unit
        override fun finish() = Unit
        override fun close() = Unit
    }

    /** Frames drawn for [ms] of the clock. */
    private fun MilkdropRenderer.drawFor(ms: Long) {
        val until = clock + ms
        while (clock < until) frame()
    }

    @Test
    fun aPresetTooSlowIsDrawnASizeSmallerTillItKeepsUpAndStartsThereNextTime() {
        // 60 ms a frame at half the size, 20 at a third.
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, told) = sized(milkdrop)
        var resized = 0
        renderer.onSize = { resized++ }
        renderer.created()
        assertEquals(MilkdropRenderer.START_SIZE, renderer.size)
        // Blending in, then too slow for two seconds: not yet.
        renderer.drawFor(5_400)
        assertEquals(2, renderer.size)
        renderer.drawFor(200)
        assertEquals(3, renderer.size)
        assertEquals(listOf("a" to 3), told)
        assertEquals(1, resized)
        // Keeping up now, it stays; nor is there room to draw it sharper.
        renderer.drawFor(20_000)
        assertEquals(listOf("a" to 3), told)
        // Next time, it starts there.
        val again = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (next, _) = sized(again, sizes = mapOf("a" to 3))
        next.created()
        assertEquals(3, next.size)
    }

    @Test
    fun aPresetKeepingUpIsTriedASizeSharperAndStaysThereWhileItStillKeepsUp() {
        // 15 ms a frame at half, 20 at two thirds, 24 at full: all over 40 a second, if only just.
        val milkdrop = SizedMilkdrop(listOf(24L, 20L, 15L, 10L))
        val (renderer, told) = sized(milkdrop)
        renderer.created()
        // Blended in, then five seconds keeping up: two thirds is tried.
        renderer.drawFor(8_400)
        assertEquals(2, renderer.size)
        renderer.drawFor(200)
        assertEquals(1, renderer.size)
        // Five seconds keeping up there, once the new size has settled in: full is tried.
        renderer.drawFor(5_600)
        assertEquals(0, renderer.size)
        renderer.drawFor(60_000)
        assertEquals(listOf("a" to 1, "a" to 0), told)
    }

    @Test
    fun aPresetDrawnAtExactlyFortyFramesASecondKeepsUpAndIsTriedSharper() {
        // 25 ms a frame at every size: 40 a second, as fast as it has to be, and no slower.
        val milkdrop = SizedMilkdrop(listOf(25L, 25L, 25L, 10L))
        val (renderer, told) = sized(milkdrop)
        renderer.created()
        renderer.drawFor(20_000)
        assertEquals(listOf("a" to 1, "a" to 0), told)
    }

    @Test
    fun aSharperSizeTooSlowIsLeftWithinTwoSecondsAndNotTriedAgainTillTheAppStartsOver() {
        // 30 ms a frame at full, under 40 a second; two thirds keeps up.
        val ms = listOf(30L, 20L, 15L, 10L)
        val milkdrop = SizedMilkdrop(ms)
        val tooSharp = mutableMapOf<String, Int>()
        val (renderer, told) = sized(milkdrop, tooSharp = tooSharp)
        val changes = mutableListOf<Pair<Long, Int>>()
        renderer.onSize = { changes += clock to renderer.size }
        renderer.created()
        renderer.drawFor(20_000)
        assertEquals(listOf(1, 0, 1), changes.map { it.second })
        // Back within two seconds of trying full, the frame that tells and all.
        assertTrue(changes[2].first - changes[1].first <= 2_000)
        // And full's not tried again, however long it keeps up.
        renderer.drawFor(120_000)
        assertEquals(listOf("a" to 1, "a" to 0, "a" to 1), told)
        // Opened again while the app's still running, it starts where it kept up and stays.
        val again = SizedMilkdrop(ms)
        val (next, nextTold) = sized(again, sizes = mapOf("a" to 1), tooSharp = tooSharp)
        next.created()
        next.drawFor(60_000)
        assertEquals(1, next.size)
        assertEquals(emptyList<Pair<String, Int>>(), nextTold)
        // Once the app starts over, full is tried once more.
        val restarted = SizedMilkdrop(ms)
        val (fresh, freshTold) = sized(restarted, sizes = mapOf("a" to 1))
        fresh.created()
        fresh.drawFor(60_000)
        assertEquals(listOf("a" to 0, "a" to 1), freshTold)
    }

    @Test
    fun aSharperSizeTriedWhileThePhoneGetsBusyIsLeftAtOnceAndTriedAgainOnceItsNot() {
        // Full is too slow, but the phone gets busy for 4 seconds, as the speech model hears the song, just as it's tried.
        val milkdrop = SizedMilkdrop(listOf(30L, 20L, 15L, 10L))
        val tooSharp = mutableMapOf<String, Int>()
        var busyFrom: Long? = null
        val (renderer, told) = sized(milkdrop, sizes = mapOf("a" to 1), busy = { busyFrom?.let { clock - it < 4_000 } ?: false }, tooSharp = tooSharp)
        val changes = mutableListOf<Pair<Long, Int>>()
        renderer.onSize = {
            changes += clock to renderer.size
            if (busyFrom == null && renderer.size == 0) busyFrom = clock
        }
        renderer.created()
        renderer.drawFor(30_000)
        // Busy, the size tried can't be told, and too slow it would stutter all that while: it's left at once.
        assertEquals(listOf("a" to 0, "a" to 1, "a" to 0, "a" to 1), told)
        // Starting at its own size, two thirds, is a change too.
        assertEquals(listOf(1, 0, 1, 0, 1), changes.map { it.second })
        // Left on the next frame or so, not two seconds later.
        assertTrue(changes[2].first - changes[1].first <= 100)
        // Tried again once the phone's not busy, it's left within two seconds as too slow, and that's remembered.
        assertTrue(changes[3].first >= checkNotNull(busyFrom) { "Expected busyFrom to be non-null" } + 4_000)
        assertTrue(changes[4].first - changes[3].first <= 2_000)
        assertEquals(mapOf("a" to 0), tooSharp)
    }

    @Test
    fun onAHotPhoneAPresetTooSlowIsDrawnSmallerButNeitherStruckNorRememberedAsTooSharp() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 40L))
        val struck = mutableListOf<String>()
        val tooSharp = mutableMapOf<String, Int>()
        val (renderer, _) = sized(milkdrop, hot = { true }, onTooSlow = { struck += it }, tooSharp = tooSharp)
        renderer.created()
        renderer.drawFor(30_000)
        // Smaller, so the words over it don't stutter, but it's the heat that's slow, not the preset.
        assertEquals(3, renderer.size)
        assertEquals(emptyList<String>(), struck)
        assertEquals(emptyMap<String, Int>(), tooSharp)
    }

    @Test
    fun onAHotPhoneNoSharperSizeIsTriedTillItCools() {
        var hot = true
        val milkdrop = SizedMilkdrop(listOf(24L, 20L, 15L, 10L))
        val (renderer, _) = sized(milkdrop, hot = { hot })
        renderer.created()
        renderer.drawFor(30_000)
        assertEquals(2, renderer.size)
        hot = false
        renderer.drawFor(5_200)
        assertEquals(1, renderer.size)
    }

    @Test
    fun aPresetTooSlowEvenAtTheSmallestIsStruckOnceAShowing() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 40L))
        val struck = mutableListOf<String>()
        val (renderer, told) = sized(milkdrop, onTooSlow = { struck += it })
        renderer.created()
        renderer.drawFor(30_000)
        assertEquals(listOf("a" to 3), told)
        assertEquals(listOf("a"), struck)
    }

    @Test
    fun framesDrawnWhileThePhoneIsBusyOrHotArentTimed() {
        var busy = true
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, told) = sized(milkdrop, busy = { busy })
        renderer.created()
        renderer.drawFor(30_000)
        assertEquals(2, renderer.size)
        assertEquals(emptyList<Pair<String, Int>>(), told)
        // Not busy any more, it's timed again.
        busy = false
        renderer.drawFor(2_100)
        assertEquals(3, renderer.size)
    }

    @Test
    fun theDebugSizeDrawsEveryPresetAtItAlone() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 5L))
        val struck = mutableListOf<String>()
        val (renderer, told) = sized(milkdrop, sizes = mapOf("a" to 3), fixedSize = 0, onTooSlow = { struck += it })
        renderer.created()
        assertEquals(0, renderer.size)
        renderer.drawFor(30_000)
        assertEquals(0, renderer.size)
        assertEquals(emptyList<Pair<String, Int>>() to emptyList<String>(), told to struck)
    }

    @Test
    fun aSizeIsThatFractionOfTheViewsWidthOrHeightRoundedAndNeverNothing() {
        assertEquals(listOf(1080, 720, 540, 360), VISUALS_SIZES.indices.map { drawn(1080, it) })
        assertEquals(listOf(1, 1), listOf(drawn(1, 3), drawn(0, 0)))
    }

    @Test
    fun theFramesBehindTheWordsAreDrawnAtTheSizeThePresetIsDrawnAtNow() {
        // Behind the words, the thread drawing sizes its own frames by this, so a new size comes
        // with the first frame drawn at it, not a frame before or after (Issue #1147).
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, _) = sized(milkdrop)
        renderer.created()
        assertEquals(540 to 1158, renderer.drawnSize(1080, 2316))
        renderer.drawFor(5_600)
        assertEquals(3, renderer.size)
        assertEquals(360 to 772, renderer.drawnSize(1080, 2316))
    }

    @Test
    fun theFramesBehindTheWordsAreSizedOnlyWhenTheirSizeChanges() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, _) = sized(milkdrop)
        renderer.created()
        val set = mutableListOf<Pair<Int, Int>>()
        val frames = FrameSizes(renderer) { width, height -> set.add(width to height) }

        repeat(3) { assertEquals(540 to 1158, frames.next(1080, 2316)) }
        assertEquals(listOf(540 to 1158), set)

        // Turned sideways, the view's size changes while the preset's doesn't.
        assertEquals(1158 to 540, frames.next(2316, 1080))
        frames.next(2316, 1080)
        assertEquals(listOf(540 to 1158, 1158 to 540), set)

        // Drawn smaller, the next frame is set to it.
        renderer.drawFor(5_600)
        assertEquals(3, renderer.size)
        frames.next(2316, 1080)
        frames.next(2316, 1080)
        assertEquals(listOf(540 to 1158, 1158 to 540, 772 to 360), set)
    }

    @Test
    fun aSizeTheFramesBehindTheWordsFailedToTakeIsTriedAgainWithTheNextFrame() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, _) = sized(milkdrop)
        renderer.created()
        var fails = 2
        var tries = 0
        val frames = FrameSizes(renderer) { _, _ -> tries++; fails-- <= 0 }

        repeat(5) { frames.next(1080, 2316) }

        assertEquals(3, tries)
    }

    @Test
    fun aNewSurfaceBehindTheWordsHasItsFramesSizedAgain() {
        val milkdrop = SizedMilkdrop(listOf(200L, 100L, 60L, 20L))
        val (renderer, _) = sized(milkdrop)
        renderer.created()
        val set = mutableListOf<Pair<Int, Int>>()
        FrameSizes(renderer) { width, height -> set.add(width to height) }.next(1080, 2316)

        FrameSizes(renderer) { width, height -> set.add(width to height) }.next(1080, 2316)

        assertEquals(listOf(540 to 1158, 540 to 1158), set)
    }

    @Test
    fun eachSecondItTellsHowManyFramesASecondThePhoneCouldDraw() {
        val told = mutableListOf<Int>()
        val renderer = MilkdropRenderer(
            TimedMilkdrop(mapOf("a" to 8L), finishMs = mapOf("a" to 2L)), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onFps = { told += it }
        )
        renderer.created()
        // A frame drawn in 10 ms waits out the rest of its 33: 100 a second could be drawn, not the 30 that are.
        repeat(100) { renderer.frame() }
        assertEquals(listOf(100, 100), told.drop(1).take(2))
    }

    @Test
    fun theFrameRateSkipsAnExactSecondOffScreenAndReportsOnTheNextSecond() {
        val rates = mutableListOf<Int>()
        val renderer = MilkdropRenderer(
            FakeMilkdrop(), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onFps = { rates += it }
        )
        renderer.created()
        // Nothing has drawn since time zero. Do not report a frame for the second out of sight.
        renderer.frame()
        assertTrue(rates.isEmpty())
        clock = 1_999
        renderer.frame()
        assertTrue(rates.isEmpty())
        clock = 2_000
        renderer.frame()
        assertEquals(listOf(2), rates)
    }

    @Test
    fun slowVisualsStepDownOnTheTwentiethFrameAtTheEndOfTheFirstTimingWindow() {
        val sizes = mutableListOf<Int>()
        val renderer = MilkdropRenderer(
            FakeMilkdrop(), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onSized = { _, size -> sizes += size }
        )
        renderer.created()
        fun drawAt(ms: Long) {
            clock = ms
            renderer.frame()
        }

        drawAt(4_400)
        // The first timed frame is at 4.5 s, the moment the preset has blended in.
        for (at in 4_500L..6_400L step 100) if (at != 5_000L) drawAt(at)
        assertEquals(MilkdropRenderer.START_SIZE, renderer.size)
        assertTrue(sizes.isEmpty())
        // Exactly twenty timed frames, including the one at the start of this two-second window.
        drawAt(6_500)
        assertEquals(listOf(MilkdropRenderer.START_SIZE + 1), sizes)
    }

    @Test
    fun oneSecondOffScreenDoesNotCountAsATimedFrame() {
        val sizes = mutableListOf<Int>()
        val renderer = MilkdropRenderer(
            FakeMilkdrop(), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onSized = { _, size -> sizes += size }
        )
        renderer.created()
        fun drawAt(ms: Long) {
            clock = ms
            renderer.frame()
        }

        drawAt(3_500)
        drawAt(4_500)
        for (at in 4_600L..6_500L step 100) if (at != 5_000L) drawAt(at)
        // Nineteen frames count. The one-second pause does not make twenty.
        assertTrue(sizes.isEmpty())
        drawAt(6_600)
        assertEquals(listOf(MilkdropRenderer.START_SIZE + 1), sizes)
    }

    @Test
    fun fastVisualsTryASharperFrameAtFiveSecondsOfTiming() {
        val sizes = mutableListOf<Int>()
        val renderer = MilkdropRenderer(
            TimedMilkdrop(mapOf("a" to 0L)), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onSized = { _, size -> sizes += size }
        )
        renderer.created()
        clock = 4_480
        renderer.frame()
        // Each completed frame takes 20 ms, then waits out the cap before the next one starts.
        while (clock + 20 <= 9_483) {
            clock += 20
            renderer.frame()
        }
        assertTrue(sizes.isEmpty())
        clock = 9_500
        renderer.frame()
        assertEquals(listOf(MilkdropRenderer.START_SIZE - 1), sizes)
    }

    @Test
    fun theFiveSecondWindowKeepsItsOldestFrameUntilItAgesOut() {
        val sizes = mutableListOf<Int>()
        var busy = false
        val renderer = MilkdropRenderer(
            FakeMilkdrop(), { listOf("a") }, { null }, Random(1),
            now = { clock }, sleep = { clock += it }, onSized = { _, size -> sizes += size }, busy = { busy }
        )
        renderer.created()
        fun drawAt(at: Long, took: Long) {
            busy = true
            clock = at - took
            renderer.frame()
            busy = false
            clock = at
            renderer.frame()
        }

        // Ten slow frames and ten fast frames, with no twenty frames close enough to step down.
        repeat(19) { index -> drawAt(4_500L + index * 250, if (index < 10) 40 else 20) }
        drawAt(9_500, 20)
        // Exactly five seconds old, the first slow frame still counts. Without it, the preset steps up too early.
        assertTrue(sizes.isEmpty())
        drawAt(9_750, 20)
        assertEquals(listOf(MilkdropRenderer.START_SIZE - 1), sizes)
    }

    @Test
    fun aPresetTooSlowToDrawTwiceIsPassedOverAndKeptSo() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val kept = mutableListOf<String>()
        // Drawn at a frame each 60 ms, it's known slow once it's blended in; once could be the phone
        // busy with something else, so it stays on.
        val first = TimedMilkdrop(mapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L))
        timed(first, onTooSlow = { kept += it }).apply { created(); repeat(100) { frame() } }
        assertEquals(listOf(order[0]), kept)
        assertEquals(listOf(order[0]), first.shows)
        // Slow again, it's cut straight from.
        val milkdrop = TimedMilkdrop(mapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L))
        val second = timed(milkdrop, VisualsSettings(slowOnce = kept.toSet()), onTooSlow = { kept += it }).apply { created(); repeat(100) { frame() } }
        assertEquals(listOf(order[0], order[0]), kept)
        assertEquals(listOf(order[0], order[1]), milkdrop.shows)
        // One fast enough stays on.
        assertEquals(order[1], milkdrop.shows.last())
        // Its turn come again before settings have caught up, it's passed over still; turned on
        // anyway meanwhile, or with heavy ones kept, it shows.
        var skips = 0
        fun next(): String {
            second.skipTo(++skips)
            second.frame()
            return milkdrop.shows.last()
        }
        assertEquals(listOf(order[2], order[1]), listOf(next(), next()))
        second.settings = VisualsSettings(keep = setOf(order[0]))
        assertEquals(listOf(order[2], order[0]), listOf(next(), next()))
        second.settings = VisualsSettings(skipHeavy = false)
        assertEquals(listOf(order[1], order[2], order[0]), listOf(next(), next(), next()))

        // Next time, it's passed over from the start, and again when its turn comes.
        val again = TimedMilkdrop(mapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L))
        val next = timed(again, VisualsSettings(heavy = kept.toSet()))
        next.created()
        next.skipTo(1)
        next.frame()
        next.skipTo(2)
        next.frame()
        assertEquals(listOf(order[1], order[2], order[1]), again.shows)
    }

    @Test
    fun aPresetIsTimedTillThePhoneHasDrawnItAndSlowerThan40ASecondIsTooSlow() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        // Asked for in 5 ms, but drawn in 21 more: 26 ms a frame, too slow, though it fits in 30 a second.
        val slow = TimedMilkdrop(mapOf("a" to 5L, "b" to 5L, "c" to 5L), mapOf(order[0] to 21L))
        val kept = mutableListOf<String>()
        timed(slow, onTooSlow = { kept += it }).apply { created(); repeat(200) { frame() } }
        assertEquals(listOf(order[0]), kept)
        // 25 ms a frame is fast enough.
        val fast = TimedMilkdrop(mapOf("a" to 5L, "b" to 5L, "c" to 5L), mapOf(order[0] to 20L))
        timed(fast, onTooSlow = { kept += it }).apply { created(); repeat(200) { frame() } }
        assertEquals(1, kept.size)
        assertEquals(listOf(order[0]), fast.shows)
    }

    @Test
    fun withEveryPresetTooSlowItStillShowsThemAndAPauseIsntSlowness() {
        val slow = setOf("a", "b", "c")
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val kept = mutableListOf<String>()
        val renderer = timed(milkdrop, VisualsSettings(heavy = slow))
        renderer.created()
        assertEquals(1, milkdrop.shows.size)
        // Out of sight a while, the frame after isn't timed as slow.
        val paused = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val fast = timed(paused, onTooSlow = { kept += it })
        fast.created()
        // Once it's blended in, while it's timed.
        repeat(109) { fast.frame() }
        clock += 1_200
        repeat(40) { fast.frame() }
        assertEquals(emptyList<String>(), kept)
        assertEquals(1, paused.shows.size)
    }

    @Test
    fun withEveryPresetTooSlowOrOffItShowsTheSlowOnesAndWithEveryOneOffAnyOfThem() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val renderer = timed(milkdrop, VisualsSettings(heavy = setOf(order[0], order[1]), off = setOf(order[2])))
        renderer.created()
        (1..5).forEach {
            renderer.skipTo(it)
            renderer.frame()
        }
        assertEquals(listOf(order[0], order[1], order[0], order[1], order[0], order[1]), milkdrop.shows)
        // Every one turned off, they still show, rather than nothing.
        val off = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        timed(off, VisualsSettings(off = setOf("a", "b", "c"))).created()
        assertEquals(listOf(order[0]), off.shows)
    }

    @Test
    fun theDebugModeTimesEachPresetAsFastAsItDrawsThenGoesOnAsUsual() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        // a draws in 20 ms, b in 50, c in 10, each waited for till it's on the screen: half of a's
        // and of b's time is the phone putting it there after it's asked for.
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 25L, "c" to 10L), mapOf("a" to 10L, "b" to 25L))
        val reports = mutableListOf<String>()
        val renderer = MilkdropRenderer(
            milkdrop, { listOf("a", "b", "c") }, { null }, Random(1), now = { clock }, sleep = { clock += it },
            settings = VisualsSettings(heavy = setOf("b")), bench = true, report = { reports += it }
        )
        renderer.created()
        repeat(400) { renderer.frame() }
        // No wait between frames: as many as each draws in its second timed, even one kept as too slow.
        val fps = mapOf("a" to 50, "b" to 20, "c" to 100)
        assertEquals(order.map { "$it: ${fps.getValue(it)}" }, reports.take(3))
        assertEquals("slowest first: " + listOf("b", "a", "c").joinToString { "$it: ${fps.getValue(it)}" }, reports[3])
        assertEquals(4, reports.size)
        // Moving to what it hears all the while.
        assertEquals(400, milkdrop.hears)
        // Then as usual: the one too slow is passed over.
        assertEquals(order + order.first { it != "b" }, milkdrop.shows.take(4))
    }

    @Test
    fun visualsTurnedOffNeverShowAndSettingsChangeAsItDraws() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val renderer = timed(milkdrop, VisualsSettings(off = setOf(order[0]), changeMs = 15_000))
        renderer.created()
        assertEquals(listOf(order[1]), milkdrop.shows)
        // Turned off meanwhile, the next is passed over too.
        renderer.settings = VisualsSettings(off = setOf(order[0], order[2]), changeMs = 15_000)
        repeat(1_000) { renderer.frame() }
        assertEquals(setOf(order[1]), milkdrop.shows.toSet())
    }

    @Test
    fun aVisualDroppedIsPassedOverAtOnceAndSaidSo() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val dropped = mutableListOf<String>()
        val renderer = timed(milkdrop, VisualsSettings(changeMs = 15_000), onDrop = { dropped += it })
        renderer.created()
        renderer.frame()
        renderer.dropTo(1)
        renderer.frame()
        assertEquals(listOf(order[0]), dropped)
        assertEquals(listOf(order[0], order[1]), milkdrop.shows)
        // It doesn't come back, though settings haven't caught up yet; nor is it dropped twice.
        repeat(2_000) { renderer.frame() }
        assertEquals(listOf(order[0]), dropped)
        assertEquals(setOf(order[1], order[2]), milkdrop.shows.drop(1).toSet())
    }

    @Test
    fun aHeavyVisualTurnedOnAnywayOrWithHeavyOnesKeptStaysOn() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val kept = mutableListOf<String>()
        // Too slow, and known so, but turned on anyway: shown first, and left on.
        val anyway = TimedMilkdrop(mapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L))
        timed(anyway, VisualsSettings(heavy = setOf(order[0]), keep = setOf(order[0])), onTooSlow = { kept += it }).apply { created(); repeat(100) { frame() } }
        assertEquals(listOf(order[0]), anyway.shows)
        // Heavy ones not skipped, the same.
        val all = TimedMilkdrop(mapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L))
        timed(all, VisualsSettings(heavy = setOf(order[0]), skipHeavy = false), onTooSlow = { kept += it }).apply { created(); repeat(100) { frame() } }
        assertEquals(listOf(order[0]), all.shows)
        // Still timed, and still too slow.
        assertEquals(listOf(order[0], order[0]), kept)
        // Drawn fast enough now, as when seen alone in Settings, it's said so, to be heavy no more.
        val fastNow = mutableListOf<String>()
        val faster = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        timed(faster, VisualsSettings(heavy = setOf(order[0]), skipHeavy = false), onFastEnough = { fastNow += it }).apply { created(); repeat(200) { frame() } }
        assertEquals(listOf(order[0]), fastNow)
    }

    @Test
    fun aPresetSlowOnceThenFastIsntSlowOnceAnyMore() {
        val order = listOf("a", "b", "c").shuffled(Random(1))
        val drawn = mutableMapOf(order[0] to 60L, order[1] to 10L, order[2] to 10L)
        val milkdrop = TimedMilkdrop(drawn)
        val kept = mutableListOf<String>()
        val fast = mutableListOf<String>()
        val renderer = timed(milkdrop, VisualsSettings(changeMs = 6_000), onTooSlow = { kept += it }, onFastEnough = { fast += it })
        renderer.created()
        // Each round, all three, till the first comes back.
        val round = { val from = milkdrop.shows.size; while (milkdrop.shows.size < from + 3) renderer.frame() }
        round()
        assertEquals(listOf(order[0]), kept)
        // Fast enough the next time, then slow again: that's once again, so it isn't passed over.
        drawn[order[0]] = 10L
        round()
        drawn[order[0]] = 60L
        round()
        assertEquals(listOf(order[0], order[0]), kept)
        assertTrue(order[0] in fast)
        assertEquals(order[0], milkdrop.shows.last())
    }

    @Test
    fun setToNeverAVisualStaysTillTheNextIsAskedFor() {
        val milkdrop = TimedMilkdrop(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        val renderer = timed(milkdrop, VisualsSettings(changeMs = VisualsSettings.NEVER))
        renderer.created()
        repeat(5_000) { renderer.frame() }
        assertEquals(1, milkdrop.shows.size)
        renderer.skipTo(1)
        renderer.frame()
        assertEquals(2, milkdrop.shows.size)
    }

    @Test
    fun visualsSettingsAreKept() {
        val preferences = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("visuals-test", 0)
        val store = VisualsStore(preferences)
        assertEquals(VisualsSettings(), store.load())
        store.turn("a", on = false)
        // Slow once could be the phone busy; twice, it's heavy.
        store.timed("b", slow = true)
        assertEquals(VisualsSettings(off = setOf("a"), slowOnce = setOf("b")), store.load())
        assertTrue(store.load().shows("b"))
        store.timed("b", slow = true)
        store.timed("b", slow = true)
        assertEquals(VisualsSettings(off = setOf("a"), heavy = setOf("b")), store.load())
        assertTrue(!store.load().shows("a") && !store.load().shows("b") && store.load().shows("c"))
        // A heavy one turned on is kept on; turned off again, it isn't.
        store.turn("b", on = true)
        assertEquals(setOf("b"), store.load().keep)
        assertTrue(store.load().shows("b"))
        store.turn("b", on = false)
        assertEquals(emptySet<String>(), store.load().keep)
        assertEquals(setOf("a", "b"), store.load().off)
        store.turn("a", on = true)
        assertEquals(setOf("b"), store.load().off)
        // Drawn fast enough, it's heavy no more, nor kept on for being so.
        store.turn("b", on = true)
        store.timed("b", slow = false)
        assertEquals(VisualsSettings(), store.load())
        store.timed("c", slow = true)
        store.timed("c", slow = false)
        assertEquals(VisualsSettings(), store.load())
        // Heavy ones shown, and how long each shows; a length Settings doesn't offer is the usual.
        store.skipHeavy(false)
        store.changeEvery(60_000)
        assertEquals(false to 60_000L, store.load().let { it.skipHeavy to it.changeMs })
        store.changeEvery(1)
        assertEquals(MilkdropRenderer.PRESET_MS, store.load().changeMs)
        // The size each was last drawn at, the last one kept; a size there's no such one of is no size.
        store.sized("a", 3)
        store.sized("b:c", 1)
        store.sized("a", 0)
        assertEquals(mapOf("a" to 0, "b:c" to 1), store.load().sizes)
        preferences.edit().putStringSet("visuals_sizes", setOf("9:d", "x:e", "1:f", "0:g", "3:h", "4:i", "-1:j")).apply()
        // The sharpest and the smallest are sizes; one past either isn't.
        assertEquals(mapOf("f" to 1, "g" to 0, "h" to 3), store.load().sizes)
    }

    @Test
    fun visualsFoundHeavyBeforeTheyCouldBeDrawnSmallerGetAnotherGoOnce() {
        val preferences = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("visuals-heavy-test", 0)
        preferences.edit().putStringSet("visuals_heavy", setOf("a")).putStringSet("visuals_slow_once", setOf("b")).putStringSet("visuals_keep", setOf("a")).apply()
        val store = VisualsStore(preferences)
        assertEquals(VisualsSettings(keep = setOf("a")), store.load())
        // Found heavy since, it stays so.
        store.timed("c", slow = true)
        store.timed("c", slow = true)
        assertEquals(setOf("c"), store.load().heavy)
    }
}

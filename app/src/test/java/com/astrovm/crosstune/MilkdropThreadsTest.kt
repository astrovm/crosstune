package com.astrovm.crosstune

import android.graphics.SurfaceTexture
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The threads that draw the visuals, one surface after another, each done with the visuals before the next starts them. */
@RunWith(RobolectricTestRunner::class)
class MilkdropThreadsTest {

    /** projectM, telling which thread asked for what; the first frame drawn holds on till [letTheFirstFrameEnd]. */
    private class Sessions : Milkdrop {
        val calls = LinkedBlockingQueue<String>()
        val inTheFirstFrame = CountDownLatch(1)
        val letTheFirstFrameEnd = CountDownLatch(1)
        @Volatile var first: Thread? = null

        override fun open(width: Int, height: Int) = true.also { calls += "open" }
        override fun size(width: Int, height: Int) = Unit
        override fun show(preset: String, smooth: Boolean) = true
        override fun hear(samples: ByteArray, count: Int) = Unit
        override fun draw() {
            if (first == null) {
                first = Thread.currentThread()
                inTheFirstFrame.countDown()
                check(letTheFirstFrameEnd.await(10, TimeUnit.SECONDS))
            }
            calls += if (Thread.currentThread() === first) "draw" else "draw again"
        }
        override fun darken(shade: Float, ceiling: Float) = Unit
        override fun finish() = Unit
        override fun close() {
            calls += "close"
        }
    }

    // A thread that keeps hold of the drawing's lock must fail a callback's deadline, not hold up the tests for good.
    private val callbacks = Executors.newSingleThreadExecutor { task -> Thread(task, "Test surface callbacks").apply { isDaemon = true } }

    /** What Android tells the view, on a thread of its own, as from the screen. */
    private fun <T> changeWindow(change: () -> T): T = callbacks.submit<T> { change() }.get(5, TimeUnit.SECONDS)

    @After
    fun stopCallbacks() {
        callbacks.shutdownNow()
    }

    /** The threads drawing visuals now, in this test or left by another. */
    private fun drawingThreads() = Thread.getAllStackTraces().keys.filter { it.name == "Milkdrop" }.toSet()

    /** Waits till the new surface's thread, the one not in [before], starts the visuals or waits for the first thread to be done. */
    private fun startsOrWaits(milkdrop: Sessions, before: Set<Thread>) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (true) {
            if (milkdrop.calls.count { it == "open" } == 2) return
            val next = (drawingThreads() - before).singleOrNull()
            if (next != null && waitsBeforeDrawing(next)) return
            check(System.nanoTime() < until) { "The new surface's thread neither started the visuals nor waited: ${next?.state}" }
            Thread.yield()
        }
    }

    /** Whether [thread] waits, on a lock or for another thread, in GlThread itself before it draws, rather than in anything it calls. */
    private fun waitsBeforeDrawing(thread: Thread): Boolean {
        if (thread.state != Thread.State.BLOCKED && thread.state != Thread.State.WAITING) return false
        val own = thread.stackTrace.firstOrNull { frame -> listOf("java.", "jdk.", "kotlin.", "sun.").none(frame.className::startsWith) }
        return own?.className == GlThread::class.java.name && own.methodName != "draw"
    }

    /** Waits till the thread not in [before] waits for the first one to be done. */
    private fun waits(before: Set<Thread>) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while ((drawingThreads() - before).singleOrNull()?.let(::waitsBeforeDrawing) != true) {
            check(System.nanoTime() < until) { "The new surface's thread didn't wait for the first one" }
            Thread.yield()
        }
    }

    /** A surface that counts each time it's let go. */
    private class CountedSurface : SurfaceTexture(0) {
        val releases = AtomicInteger()
        val released = CountDownLatch(1)

        override fun release() {
            super.release()
            releases.incrementAndGet()
            released.countDown()
        }
    }

    /** What projectM was told, from the first call till the first close and the next draw after it. */
    private fun untilTheNextDraw(milkdrop: Sessions): List<String> {
        val calls = mutableListOf<String>()
        while (calls.lastOrNull() != "draw again") calls += milkdrop.calls.poll(5, TimeUnit.SECONDS) ?: break
        return calls
    }

    /**
     * Android takes the first surface away mid-frame, then gives and takes away [gone] more while that frame's still
     * drawn, as when the view's moved about quickly, then gives it one to keep.
     */
    private fun surfacesComeAndGoMidFrame(gone: Int) {
        val milkdrop = Sessions()
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), MilkdropRenderer(milkdrop, { listOf("a") }, { null }))
        val first = CountedSurface()
        val passing = List(gone) { CountedSurface() }
        val kept = CountedSurface()
        changeWindow {
            view.onSurfaceTextureAvailable(first, 200, 120)
            view.onVisibilityAggregated(true)
        }
        assertTrue(milkdrop.inTheFirstFrame.await(5, TimeUnit.SECONDS))
        try {
            assertFalse(changeWindow { view.onSurfaceTextureDestroyed(first) })
            for (surface in passing) {
                val before = drawingThreads()
                changeWindow {
                    view.onSurfaceTextureAvailable(surface, 200, 120)
                    view.onVisibilityAggregated(true)
                }
                waits(before)
                assertFalse(changeWindow { view.onSurfaceTextureDestroyed(surface) })
                // Gone before its turn came, its thread lets it go at once, not once the first frame's done.
                assertTrue("A surface taken away while waiting was kept", surface.released.await(5, TimeUnit.SECONDS))
            }
            val before = drawingThreads()
            changeWindow {
                view.onSurfaceTextureAvailable(kept, 200, 120)
                view.onVisibilityAggregated(true)
            }
            startsOrWaits(milkdrop, before)
        } finally {
            milkdrop.letTheFirstFrameEnd.countDown()
        }
        // Only the surface kept starts the visuals again; none of those that went first opened them for nothing.
        assertEquals(listOf("open", "draw", "close", "open", "draw again"), untilTheNextDraw(milkdrop))
        assertFalse(changeWindow { view.onSurfaceTextureDestroyed(kept) })
        assertTrue(generateSequence { milkdrop.calls.poll(5, TimeUnit.SECONDS) }.any { it == "close" })
        assertTrue(kept.released.await(5, TimeUnit.SECONDS))
        assertTrue(first.released.await(5, TimeUnit.SECONDS))
        // Each surface let go once, and nothing started after the last was.
        assertEquals(List(gone + 2) { 1 }, (listOf(first) + passing + kept).map { it.releases.get() })
        assertTrue(milkdrop.calls.isEmpty())
    }

    @Test(timeout = 20_000)
    fun aSurfaceTakenAwayBeforeItsTurnIsLetGoWithoutStartingTheVisuals() = surfacesComeAndGoMidFrame(gone = 1)

    @Test(timeout = 30_000)
    fun surfacesThatComeAndGoMidFrameLeaveOnlyTheLastToDraw() = surfacesComeAndGoMidFrame(gone = 3)

    @Test(timeout = 20_000)
    fun aThreadInterruptedWhileWaitingItsTurnLetsItsSurfaceGoAndTheNextOneDraws() {
        val milkdrop = Sessions()
        val renderer = MilkdropRenderer(milkdrop, { listOf("a") }, { null })
        var uncaught: Throwable? = null
        fun thread(released: CountDownLatch) = GlThread(Any(), renderer, release = released::countDown).apply {
            setUncaughtExceptionHandler { _, error -> uncaught = error }
            changeWindow { resize(200, 120) }
        }
        val firstReleased = CountDownLatch(1)
        val first = thread(firstReleased).also { it.start() }
        assertTrue(milkdrop.inTheFirstFrame.await(5, TimeUnit.SECONDS))
        val interruptedReleased = CountDownLatch(1)
        val nextReleased = CountDownLatch(1)
        val next = thread(nextReleased)
        try {
            val before = drawingThreads()
            val interrupted = thread(interruptedReleased).also { it.start() }
            waits(before)
            interrupted.interrupt()
            // Stopped before its turn, it never had the visuals to stop, and its surface goes at once.
            assertTrue("An interrupted thread kept its surface", interruptedReleased.await(5, TimeUnit.SECONDS))
            interrupted.join(5_000)
            assertFalse(interrupted.isAlive)
            assertNull(uncaught)
            assertTrue(interrupted.isInterrupted)
            next.start()
        } finally {
            try {
                changeWindow { first.finish() }
            } finally {
                milkdrop.letTheFirstFrameEnd.countDown()
            }
        }
        assertEquals(listOf("open", "draw", "close", "open", "draw again"), untilTheNextDraw(milkdrop))
        changeWindow { next.finish() }
        assertTrue(nextReleased.await(5, TimeUnit.SECONDS))
        assertTrue(firstReleased.await(5, TimeUnit.SECONDS))
    }

    @Test(timeout = 20_000)
    fun aThreadThatStopsDrawingAbruptlyStillHandsTheVisualsOn() {
        val milkdrop = Sessions()
        milkdrop.letTheFirstFrameEnd.countDown()
        val renderer = MilkdropRenderer(milkdrop, { listOf("a") }, { null })
        val firstReleased = CountDownLatch(1)
        val nextReleased = CountDownLatch(1)
        // Out of sight, the first waits between frames. An interrupt here must still hand over the renderer.
        var uncaught: Throwable? = null
        val first = GlThread(Any(), renderer, release = firstReleased::countDown).apply {
            setUncaughtExceptionHandler { _, error -> uncaught = error }
            resize(200, 120)
            pause(true)
        }
        val next = GlThread(Any(), renderer, release = nextReleased::countDown).apply { resize(200, 120) }
        first.start()
        assertEquals("open", milkdrop.calls.poll(5, TimeUnit.SECONDS))
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (first.state != Thread.State.WAITING) {
            check(System.nanoTime() < until) { "The first thread didn't wait between frames: ${first.state}" }
            Thread.yield()
        }
        val before = drawingThreads()
        next.start()
        waits(before)
        first.interrupt()
        assertTrue(firstReleased.await(5, TimeUnit.SECONDS))
        // Its visuals stopped, it's done with them, so the next one starts its own.
        assertEquals(listOf("close", "open", "draw"), List(3) { milkdrop.calls.poll(5, TimeUnit.SECONDS) })
        changeWindow { next.finish() }
        assertTrue(nextReleased.await(5, TimeUnit.SECONDS))
        first.join(5_000)
        assertFalse(first.isAlive)
        assertNull(uncaught)
        assertTrue(first.isInterrupted)
    }

    @Test(timeout = 20_000)
    fun aThreadToldToFinishBeforeItStartsNeverStartsTheVisuals() {
        val milkdrop = Sessions()
        val released = AtomicInteger()
        val renderer = MilkdropRenderer(milkdrop, { listOf("a") }, { null })
        val thread = GlThread(Any(), renderer, release = { released.incrementAndGet() })
        thread.resize(200, 120)
        thread.finish()
        thread.start()
        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertEquals(1, released.get())
        assertTrue(milkdrop.calls.isEmpty())
        assertFalse(renderer.threads.isLocked)
    }

    @Test(timeout = 20_000)
    fun aNewSurfaceGivenMidFrameKeepsDrawingOnceTheLastOnesThreadHasStopped() {
        val milkdrop = Sessions()
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), MilkdropRenderer(milkdrop, { listOf("a") }, { null }))
        val released = CountDownLatch(2)
        fun surface() = object : SurfaceTexture(0) {
            override fun release() {
                super.release()
                released.countDown()
            }
        }
        val first = surface()
        val second = surface()
        changeWindow {
            view.onSurfaceTextureAvailable(first, 200, 120)
            view.onVisibilityAggregated(true)
        }
        assertTrue(milkdrop.inTheFirstFrame.await(5, TimeUnit.SECONDS))
        try {
            // Android takes the surface away and gives the view a new one at once, as when it's moved on the screen,
            // while the first thread is still drawing a frame.
            assertFalse(changeWindow { view.onSurfaceTextureDestroyed(first) })
            val before = drawingThreads()
            changeWindow {
                view.onSurfaceTextureAvailable(second, 200, 120)
                view.onVisibilityAggregated(true)
            }
            startsOrWaits(milkdrop, before)
        } finally {
            milkdrop.letTheFirstFrameEnd.countDown()
        }
        val calls = mutableListOf<String>()
        while (calls.lastOrNull() != "draw again") calls += milkdrop.calls.poll(5, TimeUnit.SECONDS) ?: break
        // The first thread stops its visuals before the second starts its own, which it then draws.
        assertEquals(listOf("open", "draw", "close", "open", "draw again"), calls)
        assertFalse(changeWindow { view.onSurfaceTextureDestroyed(second) })
        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertTrue(generateSequence { milkdrop.calls.poll(5, TimeUnit.SECONDS) }.any { it == "close" })
    }
}

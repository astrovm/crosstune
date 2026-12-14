package com.astrovm.crosstune

import android.graphics.SurfaceTexture
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** Whether [thread] waits, on a lock or for another thread, in GlThread's own run rather than in anything it calls. */
    private fun waitsBeforeDrawing(thread: Thread): Boolean {
        if (thread.state != Thread.State.BLOCKED && thread.state != Thread.State.WAITING) return false
        val own = thread.stackTrace.firstOrNull { frame -> listOf("java.", "jdk.", "kotlin.", "sun.").none(frame.className::startsWith) }
        return own?.className == GlThread::class.java.name && own.methodName == "run"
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

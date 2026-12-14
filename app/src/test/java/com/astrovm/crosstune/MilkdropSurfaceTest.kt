package com.astrovm.crosstune

import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.view.Surface
import android.view.SurfaceHolder
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [MilkdropSurfaceTest.Windows::class])
class MilkdropSurfaceTest {
    private val calls = LinkedBlockingQueue<String>()
    private val bufferSizes = LinkedBlockingQueue<Pair<Int, Int>>()
    private val released = CountDownLatch(1)
    private val surface = object : SurfaceTexture(0) {
        override fun setDefaultBufferSize(width: Int, height: Int) {
            super.setDefaultBufferSize(width, height)
            bufferSizes.add(width to height)
        }

        override fun release() {
            super.release()
            released.countDown()
        }
    }
    private val renderer = MilkdropRenderer(object : Milkdrop {
        override fun open(width: Int, height: Int) = calls.add("open")
        override fun size(width: Int, height: Int) { calls.add("size ${width}×$height") }
        override fun show(preset: String, smooth: Boolean) = true
        override fun hear(samples: ByteArray, count: Int) = Unit
        override fun draw() { calls.add("frame") }
        override fun darken(shade: Float, ceiling: Float) = Unit
        override fun finish() = Unit
        override fun close() { calls.add("close") }
    }, { emptyList() }, { null }, fixedSize = 2)

    @Before
    fun setUp() {
        Windows.configCount = 1
        Windows.physicalSize = 160 to 100
        Windows.canDraw = true
        Windows.frameWaitMs = 5_000
        Windows.waitForVisibility = false
        Windows.visible.drainPermits()
        Windows.finished.drainPermits()
        Windows.swaps.drainPermits()
        Windows.closed.clear()
        Windows.opened.clear()
    }

    private fun nextCall() = calls.poll(5, TimeUnit.SECONDS)

    // A broken renderer lock must fail a callback deadline, not keep the test process alive.
    private val callbacks = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Test surface callbacks").apply { isDaemon = true }
    }

    /** What Android tells the view, on a thread of its own, as from the screen. */
    private fun <T> changeWindow(change: () -> T): T = callbacks.submit<T> { change() }.get(2, TimeUnit.SECONDS)

    @After
    fun stopCallbacks() {
        callbacks.shutdownNow()
    }

    @Test(timeout = 20_000)
    fun interruptingAThreadBetweenFramesFreesItsWindowBeforeReleasingTheSurface() {
        var closedAtRelease: List<String>? = null
        val thread = GlThread(surface, renderer, release = {
            closedAtRelease = Windows.closed.toList()
            surface.release()
        })
        thread.pause(true)
        thread.start()
        assertEquals("open", nextCall())
        thread.interrupt()
        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertFalse(renderer.threads.isLocked)
        assertEquals("close", nextCall())
        assertEquals(listOf("unbind", "surface", "context", "display"), closedAtRelease)
        assertEquals(0L, released.count)
        assertTrue(thread.isInterrupted)
    }

    @Test(timeout = 20_000)
    fun itDrawsAtTheSurfaceSizeOrTheRequestedSizeWhenAndroidDoesNotKnowIt() {
        Windows.waitForVisibility = true
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), renderer)
        view.onSurfaceTextureAvailable(surface, 200, 120)
        fun frameAt(width: Int, height: Int) {
            assertEquals("size ${width}×$height", nextCall())
            assertEquals("frame", nextCall())
            assertTrue(Windows.swaps.tryAcquire(5, TimeUnit.SECONDS))
        }
        fun nextFrame(width: Int?, height: Int?, viewWidth: Int, viewHeight: Int) {
            Windows.physicalSize = width to height
            changeWindow { view.onSurfaceTextureSizeChanged(surface, viewWidth, viewHeight) }
            Windows.finished.release()
        }
        try {
            changeWindow { view.onVisibilityAggregated(true) }
            Windows.visible.release()
            assertEquals("open", nextCall())
            frameAt(160, 100)

            // Both dimensions must be available and positive. Otherwise, use the requested size.
            nextFrame(0, 100, 200, 120)
            frameAt(100, 60)
            nextFrame(160, 0, 220, 140)
            frameAt(110, 70)
            nextFrame(null, 100, 240, 160)
            frameAt(120, 80)
            nextFrame(160, null, 260, 180)
            frameAt(130, 90)

            // On the next frame Android knows both again.
            nextFrame(160, 100, 260, 180)
            frameAt(160, 100)
        } finally {
            Windows.visible.release()
            val androidWillRelease = changeWindow { view.onSurfaceTextureDestroyed(surface) }
            Windows.finished.release()
            assertFalse(androidWillRelease)
            assertTrue(released.await(5, TimeUnit.SECONDS))
        }
        assertEquals("close", nextCall())
        assertEquals(listOf("unbind", "surface", "context", "display"), Windows.closed.toList())
    }

    @Test(timeout = 20_000)
    fun thePreviewPausesOutOfSightAndRestoresItsBufferOnReturn() {
        Windows.waitForVisibility = true
        Windows.physicalSize = null to null
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), renderer)
        view.onVisibilityAggregated(true)
        view.layout(0, 0, 220, 140)
        view.setSurfaceTexture(surface)
        view.onSurfaceTextureAvailable(surface, 200, 120)
        try {
            assertEquals(100 to 60, bufferSizes.last())
            val before = bufferSizes.size
            changeWindow { view.onVisibilityAggregated(true) }
            assertEquals(before + 1, bufferSizes.size)
            assertEquals(110 to 70, bufferSizes.last())
            Windows.visible.release()
            assertEquals("open", nextCall())
            assertEquals("size 110×70", nextCall())
            assertEquals("frame", nextCall())
            assertTrue(Windows.swaps.tryAcquire(5, TimeUnit.SECONDS))

            changeWindow { view.onVisibilityAggregated(false) }
            Windows.finished.release()
            assertNull(calls.poll(500, TimeUnit.MILLISECONDS))
            assertEquals(before + 1, bufferSizes.size)

            changeWindow { view.onVisibilityAggregated(true) }
            assertEquals(before + 2, bufferSizes.size)
            assertEquals("frame", nextCall())
            assertTrue(Windows.swaps.tryAcquire(5, TimeUnit.SECONDS))
        } finally {
            Windows.visible.release()
            changeWindow { view.onSurfaceTextureDestroyed(surface) }
            Windows.finished.release()
            assertTrue(released.await(5, TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 15_000)
    fun aPreviewOutOfSightDrawsNothingAndGoneMeanwhileStillLetsItsSurfaceGo() {
        // Not on the screen at all, it's out of sight.
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), renderer)
        changeWindow { view.onSurfaceTextureAvailable(surface, 200, 120) }
        assertEquals("open", nextCall())
        assertNull(calls.poll(500, TimeUnit.MILLISECONDS))
        assertFalse(changeWindow { view.onSurfaceTextureDestroyed(surface) })
        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertEquals("close", nextCall())
    }

    @Test(timeout = 15_000)
    fun noEs3ConfigLeavesTheSurfaceAloneAndReleasesTheDisplay() {
        Windows.configCount = 0
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), renderer)
        view.onSurfaceTextureAvailable(surface, 200, 120)
        try {
            assertTrue(released.await(5, TimeUnit.SECONDS))
            assertTrue(calls.isEmpty())
            assertTrue(Windows.opened.isEmpty())
            assertEquals(listOf("display"), Windows.closed.toList())
        } finally {
            changeWindow { view.onSurfaceTextureDestroyed(surface) }
            Windows.finished.release()
        }
    }

    @Test(timeout = 15_000)
    fun aWindowThatCannotBeMadeCurrentIsReleasedWithoutDrawing() {
        Windows.canDraw = false
        val view = MilkdropView(ApplicationProvider.getApplicationContext(), renderer)
        view.onSurfaceTextureAvailable(surface, 200, 120)
        try {
            assertTrue(released.await(5, TimeUnit.SECONDS))
            assertTrue(calls.isEmpty())
            assertEquals(listOf("context", "surface"), Windows.opened.toList())
            assertEquals(listOf("surface", "context", "display"), Windows.closed.toList())
        } finally {
            changeWindow { view.onSurfaceTextureDestroyed(surface) }
            Windows.finished.release()
        }
    }

    @Test(timeout = 15_000)
    fun theBehindWindowDrawsAtItsRequestedSizeAndWaitsForTheActiveFrameBeforeClosing() {
        Windows.waitForVisibility = true
        Windows.physicalSize = null to null
        Windows.frameWaitMs = 1_000
        val view = MilkdropBehind(ApplicationProvider.getApplicationContext(), renderer)
        val window = Surface(surface)
        val holder = object : SurfaceHolder by view.holder {
            override fun getSurface() = window
        }
        // Opaque, so nothing under the window shows through.
        assertEquals(PixelFormat.RGBX_8888, shadowOf(view).fakeSurfaceHolder.requestedFormat)
        var closing: Future<Unit>? = null
        try {
            changeWindow {
                view.onVisibilityAggregated(false)
                view.surfaceCreated(holder)
                view.onVisibilityAggregated(true)
            }
            Windows.visible.release()
            assertEquals("open", nextCall())
            assertNull(calls.poll(500, TimeUnit.MILLISECONDS))
            // Android tells the view through the callback it added to its holder.
            changeWindow { shadowOf(view).fakeSurfaceHolder.emitSurfaceChanged(0, 220, 140) }
            assertEquals("size 110×70", nextCall())
            assertEquals("frame", nextCall())
            assertTrue(Windows.swaps.tryAcquire(5, TimeUnit.SECONDS))

            changeWindow { view.onVisibilityAggregated(false) }
            Windows.finished.release()
            assertNull(calls.poll(500, TimeUnit.MILLISECONDS))
            changeWindow { view.onVisibilityAggregated(true) }
            assertEquals("frame", nextCall())
            assertTrue(Windows.swaps.tryAcquire(5, TimeUnit.SECONDS))

            val closeRequested = CountDownLatch(1)
            val stopped = callbacks.submit<Unit> {
                closeRequested.countDown()
                view.surfaceDestroyed(holder)
            }.also { closing = it }
            assertTrue(closeRequested.await(1, TimeUnit.SECONDS))
            // Android can drop the surface as soon as the callback returns. It must wait for this frame.
            assertThrows(TimeoutException::class.java) { stopped.get(100, TimeUnit.MILLISECONDS) }
            Windows.finished.release()
            stopped.get(2, TimeUnit.SECONDS)
            assertEquals("close", nextCall())
            assertEquals(listOf("unbind", "surface", "context", "display"), Windows.closed.toList())
            changeWindow { view.surfaceDestroyed(holder) }
        } finally {
            Windows.visible.release()
            Windows.finished.release()
            try {
                (closing ?: callbacks.submit<Unit> { view.surfaceDestroyed(holder) }).get(3, TimeUnit.SECONDS)
            } finally {
                window.release()
                surface.release()
            }
        }
    }

    @Test(timeout = 15_000)
    fun theBehindWindowOutOfSightDrawsNothing() {
        val view = MilkdropBehind(ApplicationProvider.getApplicationContext(), renderer)
        val window = Surface(surface)
        val holder = object : SurfaceHolder by view.holder {
            override fun getSurface() = window
        }
        try {
            // Not on the screen at all, it's out of sight, though it's been given its size.
            changeWindow { view.surfaceCreated(holder) }
            assertEquals("open", nextCall())
            changeWindow { view.surfaceChanged(holder, 0, 220, 140) }
            assertNull(calls.poll(500, TimeUnit.MILLISECONDS))
            changeWindow { view.surfaceDestroyed(holder) }
            assertEquals("close", nextCall())
        } finally {
            window.release()
            surface.release()
        }
    }

    /** The Android GL boundary, with a window size that can change between swaps. */
    @Implements(EGL14::class)
    class Windows {
        companion object {
            @Volatile var configCount = 1
            @Volatile var physicalSize: Pair<Int?, Int?> = 160 to 100
            @Volatile var canDraw = true
            @Volatile var frameWaitMs = 5_000L
            @Volatile var waitForVisibility = false
            val visible = Semaphore(0)
            val swaps = Semaphore(0)
            val finished = Semaphore(0)
            val closed = LinkedBlockingQueue<String>()
            val opened = LinkedBlockingQueue<String>()

            private fun <T> objectWithHandle(type: Class<T>, handle: Long) = ReflectionHelpers.callConstructor(
                type, ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, handle)
            )

            @JvmStatic @Implementation fun eglGetDisplay(id: Int): EGLDisplay {
                if (waitForVisibility) check(visible.tryAcquire(5, TimeUnit.SECONDS))
                return objectWithHandle(EGLDisplay::class.java, 1L)
            }
            @JvmStatic @Implementation fun eglInitialize(display: EGLDisplay, major: IntArray?, a: Int, minor: IntArray?, b: Int) = true
            @JvmStatic @Implementation fun eglChooseConfig(
                display: EGLDisplay, needs: IntArray, from: Int, configs: Array<EGLConfig?>, at: Int, size: Int, found: IntArray, countAt: Int
            ): Boolean {
                found[countAt] = configCount
                if (configCount != 0) configs[at] = objectWithHandle(EGLConfig::class.java, 2L)
                return true
            }
            @JvmStatic @Implementation fun eglCreateContext(display: EGLDisplay, config: EGLConfig?, share: EGLContext?, attrs: IntArray, at: Int): EGLContext? {
                opened.add("context")
                return if (config == null) EGL14.EGL_NO_CONTEXT else objectWithHandle(EGLContext::class.java, 3L)
            }
            @JvmStatic @Implementation fun eglCreateWindowSurface(display: EGLDisplay, config: EGLConfig, window: Any, attrs: IntArray, at: Int): EGLSurface {
                opened.add("surface")
                return objectWithHandle(EGLSurface::class.java, 4L)
            }
            @JvmStatic @Implementation fun eglMakeCurrent(display: EGLDisplay, draw: EGLSurface?, read: EGLSurface?, context: EGLContext?): Boolean {
                if (context == EGL14.EGL_NO_CONTEXT) closed.add("unbind")
                return canDraw
            }
            @JvmStatic @Implementation fun eglQuerySurface(display: EGLDisplay, surface: EGLSurface, key: Int, values: IntArray, at: Int): Boolean {
                val dimension = if (key == EGL14.EGL_WIDTH) physicalSize.first else physicalSize.second
                values[at] = dimension ?: return false
                return true
            }
            @JvmStatic @Implementation fun eglSwapBuffers(display: EGLDisplay, surface: EGLSurface): Boolean {
                swaps.release()
                check(finished.tryAcquire(frameWaitMs, TimeUnit.MILLISECONDS))
                return true
            }
            @JvmStatic @Implementation fun eglDestroySurface(display: EGLDisplay, surface: EGLSurface?) = closed.add("surface")
            @JvmStatic @Implementation fun eglDestroyContext(display: EGLDisplay, context: EGLContext?) = closed.add("context")
            @JvmStatic @Implementation fun eglTerminate(display: EGLDisplay) = closed.add("display")
        }
    }
}

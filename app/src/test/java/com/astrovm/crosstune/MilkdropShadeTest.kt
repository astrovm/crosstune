package com.astrovm.crosstune

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** The shade over MilkDrop changes the frame the reader sees, without changing how the next one is drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [MilkdropShadeTest.FrameGl::class, MilkdropShadeTest.VertexArrays::class])
class MilkdropShadeTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun newContext() = FrameGl.reset()

    @Test
    fun finishingAFrameWaitsForTheGpuToDrawIt() {
        val milkdrop = NativeMilkdrop(app)
        milkdrop.darken(shade = 0.25f, ceiling = 1f)
        assertTrue(FrameGl.draws > 0)
        assertEquals(0, FrameGl.finished)
        milkdrop.finish()
        assertEquals(FrameGl.draws, FrameGl.finished)
    }

    @Test
    fun theShadeDarkensAllColorsBeforeTheCeilingLimitsTheBrightest() {
        val milkdrop = MainActivity.milkdropFactory(app)
        FrameGl.frame = listOf(0.875f, 0.25f, 0.625f)
        milkdrop.darken(shade = 0.25f, ceiling = 0.5f)
        assertEquals(listOf(0.5f, 0.1875f, 0.46875f), FrameGl.frame)
        assertFalse(FrameGl.blended)
        assertEquals(0, FrameGl.program)

        // The next frame has no ceiling. It must blend normally and use the shader already linked.
        FrameGl.frame = listOf(0.75f, 0.25f, 0.5f)
        milkdrop.darken(shade = 0.5f, ceiling = 1f)
        assertEquals(listOf(0.375f, 0.125f, 0.25f), FrameGl.frame)
        assertEquals(1, FrameGl.linkedPrograms)

        milkdrop.darken(shade = 0f, ceiling = 1f)
        assertEquals(listOf(0.375f, 0.125f, 0.25f), FrameGl.frame)
        // The neutral shade and ceiling don't use a draw. The two passes for the first
        // frame and one for the next are all the GPU gets.
        assertEquals(3, FrameGl.draws)
    }

    @Test
    fun aShaderThatCouldNotLinkLeavesTheFrameAloneButCanBeRetried() {
        val milkdrop = NativeMilkdrop(app)
        FrameGl.rejectShader = true
        FrameGl.frame = listOf(0.75f, 0.25f, 0.5f)
        milkdrop.darken(shade = 0f, ceiling = 0.5f)
        assertEquals(listOf(0.75f, 0.25f, 0.5f), FrameGl.frame)
        assertFalse(FrameGl.blended)
        assertEquals(0, FrameGl.draws)

        FrameGl.rejectShader = false
        milkdrop.darken(shade = 0f, ceiling = 0.5f)
        assertEquals(listOf(0.5f, 0.25f, 0.5f), FrameGl.frame)
    }

    /** One pixel of the framebuffer. The GL fake blends its three channels and keeps state between draws. */
    @Implements(GLES20::class)
    class FrameGl {
        companion object {
            var frame = listOf(0f, 0f, 0f)
            var blended = false
            var program = 0
            var linkedPrograms = 0
            var rejectShader = false
            var draws = 0
            var finished = 0
            var vertexArray = 9
            private var equation = GLES30.GL_FUNC_ADD
            private var blend = 0 to 0
            private var ink = listOf(0f, 0f, 0f)
            private var alpha = 0f
            private var framebuffer = 1
            private var frameViewport = false
            private val sources = mutableSetOf<Int>()
            private val compiled = mutableSetOf<Int>()
            private val attached = mutableSetOf<Int>()
            private var linked = false

            fun reset() {
                frame = listOf(0f, 0f, 0f)
                blended = false
                program = 0
                linkedPrograms = 0
                rejectShader = false
                draws = 0
                finished = 0
                vertexArray = 9
                equation = GLES30.GL_FUNC_ADD
                blend = GLES30.GL_ONE to GLES30.GL_ZERO
                ink = listOf(0f, 0f, 0f)
                alpha = 0f
                framebuffer = 1
                frameViewport = false
                sources.clear()
                compiled.clear()
                attached.clear()
                linked = false
            }

            @JvmStatic @Implementation fun glFinish() { finished = draws }
            @JvmStatic @Implementation fun glCreateProgram() = 1
            @JvmStatic @Implementation fun glCreateShader(type: Int) = type
            @JvmStatic @Implementation fun glShaderSource(shader: Int, text: String) { if (text.isNotEmpty()) sources += shader }
            @JvmStatic @Implementation fun glCompileShader(shader: Int) { if (shader in sources) compiled += shader }
            @JvmStatic @Implementation fun glAttachShader(program: Int, shader: Int) { if (program == 1 && shader in compiled) attached += shader }
            @JvmStatic @Implementation fun glLinkProgram(program: Int) {
                linked = program == 1 && !rejectShader && attached.containsAll(listOf(GLES30.GL_VERTEX_SHADER, GLES30.GL_FRAGMENT_SHADER))
                if (linked) linkedPrograms++
            }
            @JvmStatic @Implementation fun glGetProgramiv(program: Int, name: Int, value: IntArray, at: Int) {
                if (program == 1 && name == GLES30.GL_LINK_STATUS) value[at] = if (linked) 1 else 0
            }
            @JvmStatic @Implementation fun glGetUniformLocation(program: Int, name: String) = if (program == 1 && linked && name == "shadeColor") 2 else -1
            @JvmStatic @Implementation fun glBindFramebuffer(target: Int, value: Int) { if (target == GLES30.GL_FRAMEBUFFER) framebuffer = value }
            @JvmStatic @Implementation fun glViewport(x: Int, y: Int, width: Int, height: Int) {
                frameViewport = x == 0 && y == 0 && width >= 0 && height >= 0
            }
            @JvmStatic @Implementation fun glUseProgram(value: Int) { program = value }
            @JvmStatic @Implementation fun glEnable(what: Int) { if (what == GLES30.GL_BLEND) blended = true }
            @JvmStatic @Implementation fun glDisable(what: Int) { if (what == GLES30.GL_BLEND) blended = false }
            @JvmStatic @Implementation fun glBlendFunc(source: Int, target: Int) { blend = source to target }
            @JvmStatic @Implementation fun glBlendEquation(mode: Int) { equation = mode }
            @JvmStatic @Implementation fun glUniform4f(location: Int, red: Float, green: Float, blue: Float, a: Float) {
                if (location == 2) {
                    ink = listOf(red, green, blue)
                    alpha = a
                }
            }
            @JvmStatic @Implementation fun glDrawArrays(mode: Int, start: Int, count: Int) {
                draws++
                if (!linked || program != 1 || framebuffer != 0 || !frameViewport || vertexArray != 0 || mode != GLES30.GL_TRIANGLES || start != 0 || count != 3) return
                frame = frame.zip(ink) { current, next ->
                    when {
                        !blended -> next
                        equation == GLES30.GL_MIN -> minOf(current, next)
                        blend == (GLES30.GL_SRC_ALPHA to GLES30.GL_ONE_MINUS_SRC_ALPHA) -> next * alpha + current * (1f - alpha)
                        else -> next
                    }
                }
            }
        }
    }

    /** OpenGL ES 3 keeps its vertex-array binding separately from the older drawing API. */
    @Implements(GLES30::class)
    class VertexArrays {
        companion object {
            @JvmStatic @Implementation fun glBindVertexArray(array: Int) { FrameGl.vertexArray = array }
        }
    }
}

package com.astrovm.crosstune

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NativeWhisperTest {
    private val model = File("fixtures/words model.bin")

    @Test
    fun unavailableOrInvalidModelsDoNotOpen() {
        val noLibrary = FakeEngine().apply { loadError = UnsatisfiedLinkError() }
        assertNull(NativeWhisper.open(model, noLibrary))
        assertEquals(listOf("sungwords"), noLibrary.libraries)
        assertTrue(noLibrary.paths.isEmpty())

        val noNativeMethod = FakeEngine().apply { openError = UnsatisfiedLinkError() }
        assertNull(NativeWhisper.open(model, noNativeMethod))
        assertEquals(listOf(model.path), noNativeMethod.paths)
        assertNull(NativeWhisper.open(model, FakeEngine(handle = 0)))

        val unexpected = FakeEngine().apply { openError = IllegalStateException() }
        assertThrows(IllegalStateException::class.java) { NativeWhisper.open(model, unexpected) }
    }

    @Test
    fun nativeWordsAreReadAndTheModelClosesOnlyOnce() {
        val engine = FakeEngine(handle = -7)
        val whisper = checkNotNull(NativeWhisper.open(model, engine))
        assertEquals(listOf("sungwords"), engine.libraries)
        assertEquals(listOf(model.path), engine.paths)

        val samples = floatArrayOf(0.5f, -0.25f)
        engine.answer = "125\tSoñé\nbad row\n740\t歌\n".toByteArray()
        assertEquals(listOf(HeardWord("Soñé", 125), HeardWord("歌", 740)), whisper.words(samples, "es"))
        engine.answer = byteArrayOf()
        assertEquals(emptyList<HeardWord>(), whisper.words(samples, null))
        engine.answer = null
        assertNull(whisper.words(samples, null))
        assertEquals(listOf("es", null, null), engine.reads.map { it.language })
        assertTrue(engine.reads.all { it.handle == -7L && it.sound == samples.toList() && it.threads in 1..4 })

        whisper.close()
        whisper.close()
        assertEquals(listOf(-7L), engine.closed)
    }

    @Test
    fun nativeAlignmentEncodesUtf8LinesAndGuardsInvalidInputs() {
        val engine = FakeEngine(handle = 19)
        val whisper = checkNotNull(NativeWhisper.open(model, engine))
        engine.aligned = longArrayOf(1_200L, 4_500L, 5_000L, 9_100L)
        assertEquals(listOf(1_200L..4_500L, 5_000L..9_100L), whisper.align("ja", listOf("桜", "青空"), 20_000L))
        assertEquals(1, engine.alignments.size)
        val call = engine.alignments.single()
        assertEquals(19L, call.handle)
        assertEquals("ja", call.language)
        assertEquals(listOf("桜", "青空"), call.lines)
        assertEquals(20_000, call.durationMs)
        assertTrue(call.threads in 1..4)

        // Durations exceeding Int.MAX_VALUE clamp instead of wrapping to negative or tiny ints.
        engine.aligned = longArrayOf(1_000L, 2_000L)
        assertEquals(listOf(1_000L..2_000L), whisper.align("ja", listOf("桜"), Int.MAX_VALUE.toLong() + 5_000L))
        assertEquals(Int.MAX_VALUE, engine.alignments.last().durationMs)

        // Empty lines, non-positive duration, null answer, wrong length, or closed handle return null.
        engine.aligned = longArrayOf(1_000L, 2_000L)
        assertNull(whisper.align("ja", emptyList(), 20_000L))
        assertNull(whisper.align("ja", listOf("桜"), 0L))
        assertEquals(2, engine.alignments.size)
        engine.aligned = null
        assertNull(whisper.align(null, listOf("桜"), 20_000L))
        engine.aligned = longArrayOf(1_000L)
        assertNull(whisper.align("ja", listOf("桜"), 20_000L))

        whisper.close()
        engine.aligned = longArrayOf(1_000L, 2_000L)
        assertNull(whisper.align("ja", listOf("桜"), 20_000L))
    }

    @Test
    fun theDefaultEngineCannotOpenAMissingFile() {
        assertNull(NativeWhisper.open(File("missing-native-model/does-not-exist.bin")))
    }

    private data class Read(val handle: Long, val sound: List<Float>, val language: String?, val threads: Int)
    private data class AlignCall(val handle: Long, val language: String?, val lines: List<String>, val durationMs: Int, val threads: Int)

    private class FakeEngine(private val handle: Long = 17) : NativeWhisper.Engine {
        val libraries = mutableListOf<String>()
        val paths = mutableListOf<String>()
        val reads = mutableListOf<Read>()
        val alignments = mutableListOf<AlignCall>()
        val closed = mutableListOf<Long>()
        var loadError: Throwable? = null
        var openError: Throwable? = null
        var answer: ByteArray? = null
        var aligned: LongArray? = null

        override fun loadLibrary(name: String) {
            libraries += name
            loadError?.let { throw it }
        }

        override fun open(path: String): Long {
            paths += path
            openError?.let { throw it }
            return handle
        }

        override fun words(whisper: NativeWhisper, handle: Long, samples: FloatArray, language: String?, threads: Int): ByteArray? {
            reads += Read(handle, samples.toList(), language, threads)
            return answer
        }

        override fun align(whisper: NativeWhisper, handle: Long, language: String?, lines: Array<ByteArray>, durationMs: Int, threads: Int): LongArray? {
            alignments += AlignCall(handle, language, lines.map { String(it, Charsets.UTF_8) }, durationMs, threads)
            return aligned
        }

        override fun close(whisper: NativeWhisper, handle: Long) {
            closed += handle
        }
    }
}

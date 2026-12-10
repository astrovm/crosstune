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
    fun theDefaultEngineCannotOpenAMissingFile() {
        assertNull(NativeWhisper.open(File("missing-native-model/does-not-exist.bin")))
    }

    private data class Read(val handle: Long, val sound: List<Float>, val language: String?, val threads: Int)

    private class FakeEngine(private val handle: Long = 17) : NativeWhisper.Engine {
        val libraries = mutableListOf<String>()
        val paths = mutableListOf<String>()
        val reads = mutableListOf<Read>()
        val closed = mutableListOf<Long>()
        var loadError: Throwable? = null
        var openError: Throwable? = null
        var answer: ByteArray? = null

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

        override fun close(whisper: NativeWhisper, handle: Long) {
            closed += handle
        }
    }
}

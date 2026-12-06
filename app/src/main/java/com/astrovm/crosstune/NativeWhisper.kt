package com.astrovm.crosstune

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File

/** whisper.cpp on the phone, through `libsungwords`: hears the words sung, with [model]. */
internal class NativeWhisper private constructor(private var handle: Long) : WordHearing, ReadingScorer, Closeable {
    override fun words(samples: FloatArray, language: String?): List<HeardWord>? =
        nativeWords(handle, samples, language, THREADS)?.let(HeardWords::parse)

    override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean {
        val start = SystemClock.elapsedRealtime()
        for ((index, line) in lines.withIndex()) {
            currentCoroutineContext().ensureActive()
            val score = nativeScores(handle, arrayOf(line.encodeToByteArray()), silence && index == 0, THREADS)?.single() ?: return false
            received(line, score)
        }
        if (Log.isLoggable(READING_LOG, Log.DEBUG)) {
            Log.d(READING_LOG, "${lines.size} candidates, silence $silence, ${SystemClock.elapsedRealtime() - start} ms, $THREADS threads")
        }
        return true
    }

    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0L
    }

    private external fun nativeWords(instance: Long, samples: FloatArray, language: String?, threads: Int): ByteArray?
    private external fun nativeScores(instance: Long, lines: Array<ByteArray>, silence: Boolean, threads: Int): FloatArray?
    private external fun nativeClose(instance: Long)

    companion object {
        /** Half the phone's cores, up to four: the rest keep the music and the words going. */
        private val THREADS = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        private const val READING_LOG = "CrosstuneReadings"

        /** The model in [model] loaded, or null when it won't load, or the library isn't in this build. */
        fun open(model: File): NativeWhisper? = try {
            System.loadLibrary("sungwords")
            nativeOpen(model.path).takeIf { it != 0L }?.let(::NativeWhisper)
        } catch (_: UnsatisfiedLinkError) {
            null
        }

        @JvmStatic
        private external fun nativeOpen(model: String): Long
    }
}

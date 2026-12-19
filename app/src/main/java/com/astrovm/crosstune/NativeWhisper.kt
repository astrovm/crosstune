package com.astrovm.crosstune

import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.io.Closeable
import java.io.File

/** whisper.cpp on the phone, through `libsungwords`: hears the words sung, with [model]. */
internal class NativeWhisper private constructor(private var handle: Long, private val engine: Engine) :
    WordHearing, ReadingEncoder, LineAligner, Closeable {
    override fun words(samples: FloatArray, language: String?): List<HeardWord>? =
        engine.words(this, handle, samples, language, THREADS)?.let(HeardWords::parse)

    override fun align(language: String?, lines: List<String>, durationMs: Long): List<LongRange>? {
        if (handle == 0L || lines.isEmpty() || durationMs <= 0L) return null
        val encoded = Array(lines.size) { lines[it].encodeToByteArray() }
        val raw = engine.align(this, handle, language, encoded, durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), THREADS) ?: return null
        if (raw.size != lines.size * 2) return null
        return List(lines.size) { i -> raw[i * 2]..raw[i * 2 + 1] }
    }

    override fun encode(samples: FloatArray): Boolean = nativeEncode(handle, samples, THREADS)

    private val scorer = TimedReadingScorer(
        clock = SystemClock::elapsedRealtime,
        logging = { Log.isLoggable(READING_LOG, Log.DEBUG) },
        report = { count, silence, ms -> Log.d(READING_LOG, "$count candidates, silence $silence, $ms ms, $THREADS threads") },
    ) { prompt, encodeSilence -> nativeScores(handle, arrayOf(prompt), encodeSilence, THREADS) }

    override suspend fun score(lines: List<String>, silence: Boolean, received: (String, Float) -> Unit): Boolean =
        scorer.score(lines, silence, received)

    override fun close() {
        if (handle != 0L) engine.close(this, handle)
        handle = 0L
    }

    private external fun nativeWords(instance: Long, samples: FloatArray, language: String?, threads: Int): ByteArray?
    private external fun nativeEncode(instance: Long, samples: FloatArray, threads: Int): Boolean
    private external fun nativeScores(instance: Long, lines: Array<ByteArray>, silence: Boolean, threads: Int): FloatArray?
    private external fun nativeAlign(instance: Long, language: String?, lines: Array<ByteArray>, durationMs: Int, threads: Int): LongArray?
    private external fun nativeClose(instance: Long)

    /** The native calls are kept together so the model's lifetime can be tested without its binary. */
    interface Engine {
        fun loadLibrary(name: String)
        fun open(path: String): Long
        fun words(whisper: NativeWhisper, handle: Long, samples: FloatArray, language: String?, threads: Int): ByteArray?
        fun align(whisper: NativeWhisper, handle: Long, language: String?, lines: Array<ByteArray>, durationMs: Int, threads: Int): LongArray?
        fun close(whisper: NativeWhisper, handle: Long)
    }

    private object Jni : Engine {
        override fun loadLibrary(name: String) = System.loadLibrary(name)
        override fun open(path: String) = nativeOpen(path)
        override fun words(whisper: NativeWhisper, handle: Long, samples: FloatArray, language: String?, threads: Int) =
            whisper.nativeWords(handle, samples, language, threads)
        override fun align(whisper: NativeWhisper, handle: Long, language: String?, lines: Array<ByteArray>, durationMs: Int, threads: Int) =
            whisper.nativeAlign(handle, language, lines, durationMs, threads)
        override fun close(whisper: NativeWhisper, handle: Long) = whisper.nativeClose(handle)
    }

    companion object {
        /** Half the phone's cores, up to four: the rest keep the music and the words going. */
        private val THREADS = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        private const val READING_LOG = "CrosstuneReadings"

        @VisibleForTesting
        internal var nativeEngine: Engine = Jni

        /** The model in [model] loaded, or null when it won't load, or the library isn't in this build. */
        fun open(model: File): NativeWhisper? = open(model, nativeEngine)

        fun open(model: File, engine: Engine): NativeWhisper? = try {
            engine.loadLibrary("sungwords")
            val handle = engine.open(model.path)
            if (handle == 0L) null else NativeWhisper(handle, engine)
        } catch (_: UnsatisfiedLinkError) {
            null
        }

        @JvmStatic
        private external fun nativeOpen(model: String): Long
    }
}

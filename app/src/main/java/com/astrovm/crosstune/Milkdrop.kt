package com.astrovm.crosstune

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.media.audiofx.Visualizer
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.SystemClock
import android.util.Log
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import android.graphics.PixelFormat
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Draws MilkDrop presets, moving to the sound it hears. Every call is on the GL thread, with its context current. */
internal interface Milkdrop {
    /** Starts drawing at [width] by [height]; false when it can't. */
    fun open(width: Int, height: Int): Boolean
    fun size(width: Int, height: Int)
    /**
     * Moves on to [preset], the text of a .milk file, blending into it when [smooth]; whether it
     * loaded, as a phone may not manage some presets' shaders.
     */
    fun show(preset: String, smooth: Boolean): Boolean
    /** The first [count] of [samples], 8-bit mono, centred on 128. */
    fun hear(samples: ByteArray, count: Int)
    fun draw()
    /**
     * Darkens what was just drawn by [shade], from 0, as it is, to 1, black, then holds every color
     * at or under [ceiling], so the brightest of it stays under words; 1 lets it be as bright as it got.
     */
    fun darken(shade: Float, ceiling: Float)
    /** Waits till what's drawn is on the screen, to time it. */
    fun finish()
    fun close()
}

/** projectM, the MilkDrop that runs on phones, built from source into the app. */
internal class NativeMilkdrop(private val context: Context) : Milkdrop {
    private var instance = 0L

    override fun open(width: Int, height: Int) = if (loaded) start(width, height) else false

    /** projectM made for this GL context, drawing at [width] by [height] with the presets' images; false when it can't be. */
    private fun start(width: Int, height: Int): Boolean {
        // A new GL context, which has none of the last one's programs.
        shadeProgram = 0
        this.width = width
        this.height = height
        instance = nativeCreate(width, height, milkdropTextures(context)?.path)
        return instance != 0L
    }

    override fun size(width: Int, height: Int) {
        this.width = width
        this.height = height
        nativeResize(instance, width, height)
    }

    override fun show(preset: String, smooth: Boolean) = nativeLoad(instance, preset, smooth)
    override fun hear(samples: ByteArray, count: Int) = nativeHear(instance, samples, count)
    override fun draw() = nativeDraw(instance)
    override fun finish() = GLES20.glFinish()

    private var width = 0
    private var height = 0
    /** The shade's program and where its color goes, made once per GL context; 0 till then. */
    private var shadeProgram = 0
    private var shadeColor = 0

    /**
     * A black triangle over the whole frame, its darkness blended over what's there, then one of the
     * ceiling's gray that only takes over where what's there is brighter. Both by blending, which
     * costs a phone or a TV next to nothing, rather than by reading the frame back to curve it.
     */
    override fun darken(shade: Float, ceiling: Float) {
        if (shadeProgram == 0) shadeProgram = shadeProgram()
        if (shadeProgram == 0) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(shadeProgram)
        GLES30.glBindVertexArray(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        if (shade > 0f) {
            GLES30.glUniform4f(shadeColor, 0f, 0f, 0f, shade)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        if (ceiling < 1f) {
            GLES30.glBlendEquation(GLES30.GL_MIN)
            GLES30.glUniform4f(shadeColor, ceiling, ceiling, ceiling, 1f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
        }
        // As projectM found it, so its next frame draws as it expects.
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(0)
    }

    private fun shadeProgram(): Int {
        fun shader(type: Int, source: String) = GLES30.glCreateShader(type).also {
            GLES30.glShaderSource(it, source)
            GLES30.glCompileShader(it)
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, shader(GLES30.GL_VERTEX_SHADER, SHADE_VERTICES))
        GLES30.glAttachShader(program, shader(GLES30.GL_FRAGMENT_SHADER, SHADE_COLOR))
        GLES30.glLinkProgram(program)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) return 0
        shadeColor = GLES30.glGetUniformLocation(program, "shadeColor")
        return program
    }

    override fun close() {
        nativeDestroy(instance)
        instance = 0L
    }

    private external fun nativeCreate(width: Int, height: Int, textures: String?): Long
    private external fun nativeResize(instance: Long, width: Int, height: Int)
    private external fun nativeLoad(instance: Long, preset: String, smooth: Boolean): Boolean
    private external fun nativeHear(instance: Long, samples: ByteArray, count: Int)
    private external fun nativeDraw(instance: Long)
    private external fun nativeDestroy(instance: Long)

    companion object {
        /** One triangle bigger than the frame, from nothing but which corner it is, so it needs no buffer. */
        private const val SHADE_VERTICES = """#version 300 es
void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }"""
        private const val SHADE_COLOR = """#version 300 es
precision mediump float;
uniform vec4 shadeColor;
out vec4 color;
void main() { color = shadeColor; }"""

        /** Missing, e.g. on a phone whose processor it wasn't built for, there are just no visuals. */
        private val loaded = runCatching { System.loadLibrary("milkdrop") }.isSuccess

        /**
         * Draws into [surface] at [width] by [height] from its next frame on, stretched by Android to
         * fill it; false when it can't. Only the thread drawing into it calls this.
         */
        fun buffers(surface: Surface, width: Int, height: Int) = if (loaded) nativeBuffers(surface, width, height) else false

        @JvmStatic
        private external fun nativeBuffers(surface: Surface, width: Int, height: Int): Boolean
    }
}

/** The sound the phone plays, as a waveform. */
internal interface SoundTap {
    /** Fills [into] with what's playing now, 8-bit mono; how much, or 0 when there's nothing to hear. */
    fun read(into: ByteArray): Int
    fun close()

    /** How many samples a second it hears. */
    val rateHz: Int
}

/**
 * What every app on the phone plays, mixed, through Android's [Visualizer]: no recording, and it
 * hears the music through headphones too. Android only allows it with the microphone permission.
 */
internal class OutputMixTap private constructor(private val visualizer: Visualizer) : SoundTap {
    override fun read(into: ByteArray): Int = try {
        if (into.size < visualizer.captureSize) 0
        else if (visualizer.getWaveForm(into) == Visualizer.SUCCESS) visualizer.captureSize else 0
    } catch (_: IllegalStateException) {
        // Taken away meanwhile, e.g. by another app's, it hears nothing.
        0
    }

    override fun close() = visualizer.release()

    // Android gives it in thousandths of a hertz.
    override val rateHz = (visualizer.samplingRate / 1000).takeIf { it > 0 } ?: DEFAULT_RATE_HZ

    companion object {
        /** [create] makes one on the output mix, audio session 0; null without the permission, or on a phone that won't share its sound. */
        fun open(create: () -> Visualizer = { Visualizer(0) }): OutputMixTap? {
            var visualizer: Visualizer? = null
            return try {
                create().also { visualizer = it }.apply {
                    // Already heard by the visuals, it's theirs, shared and running, which can't be sized again.
                    if (!enabled) {
                        // Android's largest; a phone that allows less keeps its own, which reads take.
                        captureSize = SAMPLES
                        enabled = true
                    }
                }.let(::OutputMixTap)
            } catch (_: RuntimeException) {
                visualizer?.release()
                null
            }
        }

        /** As much as projectM takes in at once. */
        const val SAMPLES = 1024

        /** What phones mix their sound at, when one doesn't say. */
        private const val DEFAULT_RATE_HZ = 48_000
    }
}

/**
 * The phone's sound through one tap that whatever hears it shares: the visuals, Shazam and the
 * singing. Android hands the sound to the newest of an app's [Visualizer]s only, so a second one
 * made would leave the first hearing nothing. Let go once nothing needs it.
 */
internal class SharedSoundTap(private val make: () -> SoundTap?) {
    private var tap: SoundTap? = null
    private var users = 0

    /** A share of the sound, closed on its own; null when the phone won't share it. */
    @Synchronized
    fun open(): SoundTap? {
        val shared = tap ?: make()?.also { tap = it } ?: return null
        users++
        return object : SoundTap {
            @Volatile
            private var closed = false

            override fun read(into: ByteArray) = if (closed) 0 else shared.read(into)

            override fun close() = synchronized(this@SharedSoundTap) {
                if (closed) return@synchronized
                closed = true
                if (--users == 0) {
                    shared.close()
                    tap = null
                }
            }

            override val rateHz = shared.rateHz
        }
    }
}

/** The presets that come with the app, in assets/milkdrop, by name: their file's, without .milk. */
internal fun milkdropPresets(assets: AssetManager): List<String> =
    assets.list(PRESETS).orEmpty().filter { it.endsWith(".milk") }.sorted().map { it.removeSuffix(".milk") }

/** The text of preset [name]'s .milk file. */
internal fun milkdropPreset(assets: AssetManager, name: String): String =
    assets.open("$PRESETS/$name.milk").bufferedReader().use { it.readText() }

/** A still of preset [name], for picking it in Settings; null when it has none. */
internal fun milkdropThumb(assets: AssetManager, name: String): ImageBitmap? =
    runCatching { assets.open("$THUMBS/$name.webp").use { BitmapFactory.decodeStream(it).asImageBitmap() } }.getOrNull()

/**
 * The kinds of visual, in order, each with its presets, from assets/milkdrop-kinds.txt: the folders of
 * projectM's Cream of the Crop pack, which most come from, then the classics.
 */
internal fun milkdropKinds(assets: AssetManager): List<Pair<String, List<String>>> {
    val kinds = mutableListOf<Pair<String, MutableList<String>>>()
    assets.open(KINDS).bufferedReader().useLines { lines ->
        lines.filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            if (line.startsWith("[")) kinds += line.trim('[', ']') to mutableListOf() else kinds.last().second += line
        }
    }
    return kinds
}

/**
 * The images presets draw with, from assets/milkdrop-textures, copied out where projectM can read
 * them, again each time the app is installed or updated; null when they can't be. Each is read with [open] and copied with [write].
 */
@Synchronized
internal fun milkdropTextures(context: Context, open: (String) -> java.io.InputStream = context.assets::open, write: (File) -> java.io.OutputStream = File::outputStream): File? = runCatching {
    val dir = File(context.noBackupFilesDir, TEXTURES)
    val stamp = File(dir, ".installed")
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
    if (!stamp.exists() || stamp.readText() != installed) {
        dir.deleteRecursively()
        dir.mkdirs()
        context.assets.list(TEXTURES).orEmpty().forEach { name ->
            open("$TEXTURES/$name").use { input -> write(File(dir, name)).use { input.copyTo(it) } }
        }
        // Last, so a copy cut short is made again.
        stamp.writeText(installed)
    }
    dir
}.getOrNull()

private const val PRESETS = "milkdrop"
private const val KINDS = "milkdrop-kinds.txt"
/** Drawn by scripts/milkdrop-render/thumbs.py. */
private const val THUMBS = "milkdrop-thumbs"
/** Picked by scripts/milkdrop-render/textures.py. */
private const val TEXTURES = "milkdrop-textures"

/**
 * How the visuals are picked, by preset name: those turned [off]; those this phone drew too
 * slowly twice even at the smallest of [VISUALS_SIZES], [heavy], passed over while [skipHeavy], but
 * for those turned on anyway, [keep], and those it drew too slowly so once, [slowOnce]; the size
 * each was last drawn at, [sizes], as an index into [VISUALS_SIZES]; and how long each shows,
 * [changeMs], the next never coming on its own at [NEVER].
 */
internal data class VisualsSettings(
    val off: Set<String> = emptySet(),
    val heavy: Set<String> = emptySet(),
    val slowOnce: Set<String> = emptySet(),
    val keep: Set<String> = emptySet(),
    val skipHeavy: Boolean = true,
    val changeMs: Long = MilkdropRenderer.PRESET_MS,
    val sizes: Map<String, Int> = emptyMap()
) {
    /** Whether preset [name] is passed over as too slow. */
    fun skips(name: String) = skipHeavy && name in heavy && name !in keep

    /** Whether preset [name] shows: not turned off, nor too slow. */
    fun shows(name: String) = name !in off && !skips(name)

    companion object {
        const val NEVER = Long.MAX_VALUE
        /** How long each can show, as the slider in Settings offers, from swapping fast to staying on one. */
        val CHANGE_EVERY = listOf(5_000L, 10_000L, 15_000L, 30_000L, 45_000L, 60_000L, 120_000L, 300_000L, NEVER)
    }
}

/** [VisualsSettings], kept with the app's settings. */
internal class VisualsStore(private val preferences: SharedPreferences) {
    fun load(): VisualsSettings {
        // Found heavy before a preset could be drawn smaller, most would fit now, so each gets another go once.
        if (!preferences.getBoolean(KEY_SIZED, false)) preferences.edit { remove(KEY_HEAVY).remove(KEY_SLOW_ONCE).putBoolean(KEY_SIZED, true) }
        return VisualsSettings(
            off = set(KEY_OFF),
            heavy = set(KEY_HEAVY),
            slowOnce = set(KEY_SLOW_ONCE),
            keep = set(KEY_KEEP),
            skipHeavy = preferences.getBoolean(KEY_SKIP_HEAVY, true),
            changeMs = preferences.getLong(KEY_CHANGE_MS, MilkdropRenderer.PRESET_MS).takeIf { it in VisualsSettings.CHANGE_EVERY } ?: MilkdropRenderer.PRESET_MS,
            sizes = set(KEY_SIZES).mapNotNull { kept ->
                val size = kept.substringBefore(':').toIntOrNull()?.takeIf { it in VISUALS_SIZES.indices }
                size?.let { kept.substringAfter(':') to it }
            }.toMap()
        )
    }

    /** Preset [name] drawn at [size] now, an index into [VISUALS_SIZES], to start at next time. */
    fun sized(name: String, size: Int) = synchronized(this) {
        preferences.edit { putStringSet(KEY_SIZES, set(KEY_SIZES).filterNot { it.substringAfter(':') == name }.toSet() + "$size:$name") }
    }

    /** Preset [name] on or off; a heavy one turned on is kept on, rather than passed over again. */
    fun turn(name: String, on: Boolean) = synchronized(this) {
        preferences.edit {
            putStringSet(KEY_OFF, if (on) set(KEY_OFF) - name else set(KEY_OFF) + name)
            if (name in set(KEY_HEAVY)) putStringSet(KEY_KEEP, if (on) set(KEY_KEEP) + name else set(KEY_KEEP) - name)
        }
    }

    /**
     * Preset [name] drew too [slow]ly on this phone even at its smallest, or fast enough at some size.
     * Once could be the phone busy with something else, so it's heavy the second time; drawn fast
     * enough, it isn't any more.
     */
    fun timed(name: String, slow: Boolean) = synchronized(this) {
        val heavy = set(KEY_HEAVY)
        val once = set(KEY_SLOW_ONCE)
        preferences.edit {
            when {
                !slow -> {
                    putStringSet(KEY_HEAVY, heavy - name)
                    putStringSet(KEY_SLOW_ONCE, once - name)
                    putStringSet(KEY_KEEP, set(KEY_KEEP) - name)
                }
                name in heavy -> Unit
                name in once -> {
                    putStringSet(KEY_HEAVY, heavy + name)
                    putStringSet(KEY_SLOW_ONCE, once - name)
                }
                else -> putStringSet(KEY_SLOW_ONCE, once + name)
            }
        }
    }

    fun skipHeavy(on: Boolean) = preferences.edit { putBoolean(KEY_SKIP_HEAVY, on) }

    fun changeEvery(ms: Long) = preferences.edit { putLong(KEY_CHANGE_MS, ms) }

    private fun set(key: String): Set<String> = preferences.getStringSet(key, null).orEmpty().toSet()

    companion object {
        private const val KEY_OFF = "visuals_off"
        private const val KEY_HEAVY = "visuals_heavy"
        private const val KEY_SLOW_ONCE = "visuals_slow_once"
        private const val KEY_KEEP = "visuals_keep"
        private const val KEY_SKIP_HEAVY = "visuals_skip_heavy"
        private const val KEY_CHANGE_MS = "visuals_change_ms"
        private const val KEY_SIZES = "visuals_sizes"
        /** Set once heavy ones found before presets were drawn smaller have been forgotten. */
        private const val KEY_SIZED = "visuals_sized"
        val KEYS = setOf(KEY_OFF, KEY_HEAVY, KEY_SLOW_ONCE, KEY_KEEP, KEY_SKIP_HEAVY, KEY_CHANGE_MS, KEY_SIZES)
    }
}

/**
 * Draws [milkdrop] in a GL view: a preset at random, then another as often as [settings] say,
 * blending in, all moving to what [tap] hears, at no more than [FRAME_MS] a frame to spare the
 * battery. Each preset is drawn at the sharpest of [VISUALS_SIZES] this phone keeps up with: a size
 * smaller when it draws too slowly, which makes the words over it stutter too, and tried a size
 * sharper while it keeps up, kept there if it still does. One too slow twice even at the smallest is passed over from then on,
 * while settings say so, till it's drawn fast enough again.
 */
internal class MilkdropRenderer(
    private val milkdrop: Milkdrop,
    /** The presets' names. */
    private val presets: () -> List<String>,
    private val tap: () -> SoundTap?,
    private val random: Random = Random.Default,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val sleep: (Long) -> Unit = Thread::sleep,
    settings: VisualsSettings = VisualsSettings(),
    /** Skips asked for before it started, which it doesn't make. */
    skips: Int = 0,
    /** The same for drops. */
    drops: Int = 0,
    /** The text of the preset with a name. */
    private val text: (String) -> String = { it },
    /** Told of each preset timed, whether this phone drew it too slowly, to pass it over next time too, or fast enough. */
    private val onTimed: (String, Boolean) -> Unit = { _, _ -> },
    /** Told of the preset shown when it's asked not to be shown again. */
    private val onDrop: (String) -> Unit = {},
    /**
     * A debug mode: each preset for [BENCH_MS], as fast as it draws, [report]ing its frames a second
     * as "name: fps", then all of them, slowest first, before it goes on as usual.
     */
    bench: Boolean = false,
    private val report: (String) -> Unit = {},
    /** Told each second how many frames a second the phone could draw the one showing at, from the GL thread. */
    private val onFps: (Int) -> Unit = {},
    /** Told of each preset drawn at another size, to start it there next time. */
    private val onSized: (String, Int) -> Unit = { _, _ -> },
    /** Whether the app's working the phone hard: frames drawn then say more about that than about the preset. */
    private val busy: () -> Boolean = { false },
    /** Whether the phone's hot, and slowed down for it. */
    private val hot: () -> Boolean = { false },
    /** A debug mode: every preset drawn at this size, and only this one. */
    private val fixedSize: Int? = null,
    /** The sharpest size each preset was tried at and drew too slowly, not tried again till the app starts over. */
    private val tooSharp: MutableMap<String, Int> = mutableMapOf()
) {
    /**
     * The size drawn at, an index into [VISUALS_SIZES], read to size the frames: by [MilkdropView]
     * for its surface, and by [FrameSizes] behind the words.
     */
    @Volatile
    var size = fixedSize ?: START_SIZE
        private set

    /**
     * Told when [size] changes, from the GL thread, for [MilkdropView] to size its surface again.
     * Behind the words, [FrameSizes] reads [size] before each frame instead.
     */
    var onSize: () -> Unit = {}

    /** How many pixels across and down it draws at now, in a view [width] by [height]. */
    fun drawnSize(width: Int, height: Int) = drawn(width, size) to drawn(height, size)

    /** Held by each [GlThread] given it, which waits here both for its turn to draw and to be told to finish. */
    internal val threads = ReentrantLock()
    internal val threadsChanged = threads.newCondition()
    /** Whether a [GlThread] draws it now, which only one does at a time. */
    internal var drawing = false

    private var benching = bench
    private var benchFrames = 0
    private val benched = mutableListOf<Pair<String, Int>>()

    private var open = false
    private var sound: SoundTap? = null
    private var shown: List<String> = emptyList()
    private var next = 0
    private var shownAt = 0L
    private var drawnAt = 0L
    private var drawnWidth = 0
    private var drawnHeight = 0
    private val samples = ByteArray(OutputMixTap.SAMPLES)

    /** As changed in Settings, from the main thread. */
    @Volatile
    var settings = settings

    /** How dark they're drawn, from the main thread. */
    @Volatile
    private var shade = 0f

    /** How bright the brightest of them can be, from the main thread; 1 as bright as they get. */
    @Volatile
    private var ceiling = 1f

    /** Found too slow, once or twice, dropped, or sized, till [settings] have caught up. */
    private val slowOnce = mutableSetOf<String>()
    private val slow = mutableSetOf<String>()
    private val dropped = mutableSetOf<String>()
    private val sizes = mutableMapOf<String, Int>()
    private var current: String? = null
    /** The frames timed at this size, when each was drawn and how long it took, from [timingFrom] on. */
    private val timedAt = ArrayDeque<Long>()
    private val timedMs = ArrayDeque<Long>()
    private var timingFrom = 0L
    /** Told this showing: too slow at the smallest, or fast enough. */
    private var struck = false
    private var toldFast = false
    private var trying = false
    private var fpsFrom = 0L
    private var fpsMs = 0L
    private var fpsFrames = 0

    /** Its GL context is ready. */
    fun created() {
        // A new one, as when the screen comes back, starts at no size, so the size is given again.
        drawnWidth = 0
        drawnHeight = 0
        open = milkdrop.open(1, 1)
        if (!open) return
        shown = presets().shuffled(random)
        next = 0
        sound = tap()
        showNext(smooth = false)
    }

    /** Drawing at [width] by [height], before each frame, so a change is caught. */
    fun sized(width: Int, height: Int) {
        if (!open || (width == drawnWidth && height == drawnHeight)) return
        drawnWidth = width
        drawnHeight = height
        milkdrop.size(width, height)
    }

    fun frame() {
        if (!open) return
        if (benching) return benchFrame()
        timeLastFrame()
        countFps()
        val wait = drawnAt + FRAME_MS - now()
        if (wait > 0) sleep(wait)
        drawnAt = now()
        if (dropsDone != dropsAsked) {
            dropsDone = dropsAsked
            current?.let {
                dropped += it
                onDrop(it)
            }
            showNext(smooth = false)
        }
        val changeMs = settings.changeMs
        if (skipsDone != skipsAsked || (changeMs != VisualsSettings.NEVER && drawnAt - shownAt >= changeMs)) {
            skipsDone = skipsAsked
            showNext(smooth = true)
        }
        listen()
        milkdrop.draw()
        if (shade > 0f || ceiling < 1f) milkdrop.darken(shade, ceiling)
        // Waited for, so a frame's time is how long the phone took to draw it, not just to be asked to.
        milkdrop.finish()
    }

    private fun listen() {
        val heard = sound?.read(samples) ?: 0
        if (!silent(samples, heard)) {
            milkdrop.hear(samples, heard)
        } else {
            // Many presets fade to black in silence, so with nothing playing a soft wave keeps them alive.
            idle(samples, ++idleFrame)
            milkdrop.hear(samples, samples.size)
        }
    }

    private var idleFrame = 0

    /** A frame timed: drawn as soon as the last is on the screen, counted once the preset's shaders are made. */
    private fun benchFrame() {
        val at = now()
        if (at - shownAt >= BENCH_MS) {
            val fps = (benchFrames * 1000 / (BENCH_MS - BENCH_FROM_MS)).toInt()
            current?.let { benched += it to fps }
            report("$current: $fps")
            if (benched.size >= shown.size) {
                report("slowest first: " + benched.sortedBy { it.second }.joinToString { "${it.first}: ${it.second}" })
                benching = false
            }
            showNext(smooth = false)
            benchFrames = 0
        }
        if (now() - shownAt >= BENCH_FROM_MS) benchFrames++
        listen()
        milkdrop.draw()
        milkdrop.finish()
    }

    /**
     * How long the last frame took to draw, from the end of its wait to now, timed once the preset
     * has blended in, as two draw at once till then. Too slow a second time, the preset's passed over at once.
     */
    /** The last frame's time without its wait, so what's told is what the phone could draw, not the cap. */
    private fun countFps() {
        val at = now()
        val took = at - drawnAt
        if (took < PAUSED_MS) {
            fpsMs += took
            fpsFrames++
        }
        if (at - fpsFrom < FPS_EVERY_MS) return
        if (fpsFrames > 0) onFps((fpsFrames * 1000 / fpsMs.coerceAtLeast(1)).toInt())
        fpsFrom = at
        fpsMs = 0
        fpsFrames = 0
    }

    /**
     * The frame just drawn, timed: from the end of its wait to now. Too slow for a while, the preset's
     * drawn a size smaller, or at the smallest it's struck, and passed over if it was before; keeping up
     * for longer, it's tried a size sharper, unless that was too slow before.
     */
    private fun timeLastFrame() {
        val at = now()
        val took = at - drawnAt
        val preset = current ?: return
        // Held at one size for a bench, or slowed by other work, it's not the preset's speed.
        if (fixedSize != null) return
        if (busy()) return leaveTry(preset)
        // A frame that took this long was paused, out of sight, rather than slow.
        if (at < timingFrom || took >= PAUSED_MS) return
        timedAt.addLast(at)
        timedMs.addLast(took)
        while (at - timedAt.first() > ROOM_MS) {
            timedAt.removeFirst()
            timedMs.removeFirst()
        }
        val timedFor = at - timingFrom
        // Even the shortest interval is judged before it changes the preset.
        // A sharper size being tried is left sooner, so a stutter's short.
        val slowFor = minOf(if (trying) TRY_MS else SLOW_MS, settings.changeMs - TIME_FROM_MS)
        val recent = timedMs.filterIndexed { index, _ -> at - timedAt[index] <= slowFor }
        if (timedFor >= slowFor && recent.size >= TIMED_FRAMES) {
            if (typical(recent) > SLOW_FRAME_MS) return slower(preset)
            keptUp(preset)
        }
        if (timedFor >= ROOM_MS && sharperToTry(preset) && typical(timedMs) <= SLOW_FRAME_MS) {
            trying = true
            resize(preset, size - 1)
        }
    }

    /**
     * A sharper size being tried, with the phone busy, so it can't be told whether [preset] keeps up
     * there: back to the size it kept up at, rather than maybe stuttering till the work's done, and
     * tried again after, as it wasn't too slow.
     */
    private fun leaveTry(preset: String) {
        if (!trying) return
        trying = false
        resize(preset, size + 1)
    }

    /** [preset] keeping up: a sharper size tried is kept, and it's told it's fast enough once a showing. */
    private fun keptUp(preset: String) {
        trying = false
        if (toldFast) return
        toldFast = true
        onTimed(preset, false)
        slowOnce -= preset
        slow -= preset
    }

    /**
     * Whether there's a sharper size [preset] wasn't too slow at. How much slower one draws can't be
     * told from its pixels: on a Galaxy S22 Ultra, full size drew only about a fifth slower than two thirds.
     */
    private fun sharperToTry(preset: String) = !hot() && size - 1 > (tooSharp[preset] ?: -1)

    /** How long a frame of [frames] takes, by the one in the middle, so a hitch or two doesn't count. */
    private fun typical(frames: Collection<Long>) = frames.sorted()[frames.size / 2]

    /** [preset] too slow: drawn a size smaller, or at the smallest, struck once a showing; twice, it's heavy. */
    private fun slower(preset: String) {
        trying = false
        // Hot, it's the heat that's slow, not the preset: smaller till it cools, then tried sharper again.
        val hot = hot()
        if (size < VISUALS_SIZES.lastIndex) {
            if (!hot) tooSharp[preset] = maxOf(size, tooSharp[preset] ?: size)
            return resize(preset, size + 1)
        }
        if (struck || hot) return
        struck = true
        onTimed(preset, true)
        val settings = settings
        // Slow once, it stays; twice, it's heavy, unless turned on anyway, or with heavy ones kept.
        val heavy = preset in settings.heavy || preset in settings.slowOnce || preset in slowOnce
        slowOnce += preset
        if (!heavy || !settings.skipHeavy || preset in settings.keep) return
        slow += preset
        // Cut straight to the next, rather than blending in, which would draw this one a while longer.
        showNext(smooth = false)
    }

    /** [preset] drawn at [to] from now, timed afresh once the new size has settled in. */
    private fun resize(preset: String, to: Int) {
        report("$preset: size $size to $to")
        sizes[preset] = to
        onSized(preset, to)
        sizeTo(to)
        timeFrom(now() + SETTLE_MS)
    }

    private fun sizeTo(to: Int) {
        if (to == size) return
        size = to
        onSize()
    }

    private fun timeFrom(at: Long) {
        timingFrom = at
        timedAt.clear()
        timedMs.clear()
    }

    /**
     * The next preset that loads, trying each at most once: of those that show, or, when none does,
     * of those not turned off, or else any. In the debug mode, every one.
     */
    private fun showNext(smooth: Boolean) {
        shownAt = now()
        // Two draw at once while one blends in.
        timeFrom(shownAt + TIME_FROM_MS)
        struck = false
        toldFast = false
        trying = false
        val settings = settings
        val on = shown.filter { it !in settings.off && it !in dropped }
        val showing = on.filter { settings.shows(it) && (it !in slow || !settings.skipHeavy || it in settings.keep) }
        val picks = (if (benching) shown else showing.ifEmpty { on.ifEmpty { shown } }).toSet()
        repeat(shown.size) {
            val preset = shown[next]
            next = (next + 1) % shown.size
            if (preset !in picks) return@repeat
            if (milkdrop.show(text(preset), smooth)) {
                current = preset
                sizeTo(fixedSize ?: sizes[preset] ?: settings.sizes[preset] ?: START_SIZE)
                return
            }
        }
    }

    @Volatile
    private var skipsAsked = skips
    private var skipsDone = skips

    /** Takes up what the screen asks of the visuals now, from the main thread. */
    fun follow(play: VisualsPlay) {
        shade = play.shade
        ceiling = play.ceiling
        settings = play.settings
        skipTo(play.skips)
        dropTo(play.drops)
    }

    /** Moves on to the next preset at the next frame, once for each time [skips] has gone up. */
    fun skipTo(skips: Int) {
        skipsAsked = skips
    }

    @Volatile
    private var dropsAsked = drops
    private var dropsDone = drops

    /** Passes over the preset shown from now on, at the next frame, once for each time [drops] has gone up. */
    fun dropTo(drops: Int) {
        dropsAsked = drops
    }

    /** Stops drawing and listening; on the GL thread, while its context is still there. */
    fun stop() {
        sound?.close()
        sound = null
        if (open) milkdrop.close()
        open = false
    }

    companion object {
        /** Whether the first [count] of [samples] are all within a hair of the centre, 128; none at all is silence too. */
        fun silent(samples: ByteArray, count: Int): Boolean =
            (0 until count).all { (samples[it].toInt() and 0xFF) in 126..130 }

        /** Fills [into] with a slow, gentle wave for frame [frame]: quiet, but enough for presets to move to. */
        fun idle(into: ByteArray, frame: Int) {
            val phase = frame * 0.07
            val level = 0.35 + 0.25 * sin(frame * 0.045) + 0.15 * sin(frame * 0.13)
            for (i in into.indices) {
                val wave = 0.6 * sin(i * 0.02 + phase) + 0.3 * sin(i * 0.11 + phase * 2.3) + 0.1 * sin(i * 0.5 + frame)
                into[i] = (128 + 110 * level * wave).toInt().toByte()
            }
        }

        const val PRESET_MS = 30_000L
        /** 30 frames a second. */
        const val FRAME_MS = 33L

        /** When a preset's frames are timed from, from when it's shown: once it's blended in. */
        private const val TIME_FROM_MS = 3_500L
        /** How long it's too slow for before it's drawn smaller, and has room to spare for before it's drawn sharper. */
        private const val SLOW_MS = 2_000L
        private const val ROOM_MS = 5_000L
        /**
         * How long a sharper size being tried is timed before it's left as too slow, after it settles in:
         * with the frame that tells, it's left within 2 seconds of trying it.
         */
        private const val TRY_MS = 1_400L
        /** How long a new size takes to settle in, its first frames making its textures. */
        private const val SETTLE_MS = 500L
        /** Fewer frames than this timed, and it's not known how fast it draws. */
        private const val TIMED_FRAMES = 20
        /** The size a preset's drawn at till it's known how fast it draws: half the screen's width and height. */
        const val START_SIZE = 2

        /** How long each preset's timed for in the debug mode, from when it's had time to make its shaders. */
        const val BENCH_MS = 1_500L
        private const val BENCH_FROM_MS = 500L

        /**
         * Slower than this a frame, on average, under 40 a second, and it keeps the phone so busy
         * that it and the words over it stutter, even drawn at 30 a second.
         */
        const val SLOW_FRAME_MS = 25L

        /** Under this, a preset is drawn too slowly to keep, as [SLOW_FRAME_MS] a frame is. */
        const val SLOW_FPS = (1000 / SLOW_FRAME_MS).toInt()
        private const val FPS_EVERY_MS = 1_000L
        private const val PAUSED_MS = 1_000L
    }
}

/**
 * Shows what [renderer] draws in among the views, clipped and moved like any other, as in Settings
 * and behind the floating words. Drawing stops while it's out of sight.
 */
internal class MilkdropView(context: Context, @get:VisibleForTesting val renderer: MilkdropRenderer) : TextureView(context), TextureView.SurfaceTextureListener {
    private var thread: GlThread? = null

    init {
        surfaceTextureListener = this
        renderer.onSize = { post { surfaceTexture?.let { resize(it, width, height) } } }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        // Its surface is the thread's to let go, once nothing draws into it.
        val drawing = GlThread(surface, renderer, release = surface::release)
        thread = drawing
        resize(surface, width, height)
        drawing.pause(!isShown)
        drawing.start()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = resize(surface, width, height)

    private fun resize(surface: SurfaceTexture, width: Int, height: Int) {
        val drawnWidth = drawn(width, renderer.size)
        val drawnHeight = drawn(height, renderer.size)
        surface.setDefaultBufferSize(drawnWidth, drawnHeight)
        thread?.resize(drawnWidth, drawnHeight)
    }

    /** Drawing on, the thread lets the surface go once it's done, so the screen doesn't wait for it. */
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val drawing = thread ?: return true
        drawing.finish()
        thread = null
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // Back in sight, the smaller size is asked for again, as Android may have put it back to the view's.
        if (isVisible) surfaceTexture?.let { resize(it, width, height) }
        thread?.pause(!isVisible)
    }
}

/**
 * Shows what [renderer] draws behind the window, the words over it, where Android puts each frame
 * on the screen by itself: the words are only drawn again when they change, not with every frame
 * of the visuals, which a TV is too slow for. Drawing stops while it's out of sight.
 *
 * Its surface stays the view's size. Drawn smaller, the thread drawing sets the size of the frames
 * it draws, which Android stretches to fill it. Sized from here instead, with setFixedSize, Android
 * scales the surface for the new size with the window's next frame, not with the first frame drawn
 * at that size: for a frame, the last one drawn showed at the wrong scale, in a corner (Issue #1147).
 */
internal class MilkdropBehind(context: Context, private val renderer: MilkdropRenderer) : SurfaceView(context), SurfaceHolder.Callback {
    private var thread: GlThread? = null

    init {
        holder.addCallback(this)
        // Opaque, so nothing under the window, as a TV's video, shows through, even before the first frame.
        holder.setFormat(PixelFormat.RGBX_8888)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val surface = holder.surface
        val drawing = GlThread(surface, renderer, frames = FrameSizes(renderer) { width, height -> NativeMilkdrop.buffers(surface, width, height) })
        thread = drawing
        drawing.pause(!isShown)
        drawing.start()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        thread?.resize(width, height)
    }

    /** The surface goes once this returns, so the thread lets go of it first. */
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val drawing = thread ?: return
        thread = null
        drawing.finish()
        drawing.join()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        thread?.pause(!isVisible)
    }
}

/**
 * The sizes visuals are drawn at, as a fraction of the view's width and height, sharpest first:
 * full, two thirds, half and a third. Drawn smaller and stretched, the detail is barely missed behind
 * the words, and it's far lighter.
 */
internal val VISUALS_SIZES = listOf(1f, 2f / 3, 1f / 2, 1f / 3)

/**
 * Each preset's sharpest size it was too slow at since the app started, shared by every time the
 * visuals open: one stutter's enough. Starting over, the phone may be cooler or busy with less.
 */
private val tooSharpThisRun = ConcurrentHashMap<String, Int>()

/** [length] in pixels drawn at [size] of [VISUALS_SIZES]. */
internal fun drawn(length: Int, size: Int) = (length * VISUALS_SIZES[size]).roundToInt().coerceAtLeast(1)

/**
 * The size of the frames drawn into one surface, set with [set] from the thread drawing, before each
 * frame, to what [renderer] draws at now in a view of the size given. One for each surface: a new
 * surface starts with nothing set.
 */
internal class FrameSizes(private val renderer: MilkdropRenderer, private val set: (Int, Int) -> Boolean) {
    /** The size last set, so it's only set again when it changes. */
    private var last: Pair<Int, Int>? = null

    /** The size to draw the next frame at, in a view [width] by [height], set first if it changed. */
    fun next(width: Int, height: Int): Pair<Int, Int> {
        val size = renderer.drawnSize(width, height)
        // Failing, it's tried again with the next frame on purpose: the frames stay the size they were,
        // and setting it costs next to nothing.
        if (size != last && set(size.first, size.second)) last = size
        return size
    }
}

/**
 * The thread [renderer] draws on, into [target], with an OpenGL ES 3 context of its own, then [release]s it.
 * With [frames], it sets the size of the frames it draws itself, from the size it's given.
 */
internal class GlThread(
    private val target: Any,
    private val renderer: MilkdropRenderer,
    private val release: () -> Unit = {},
    private val frames: FrameSizes? = null
) : Thread("Milkdrop") {
    /** Shared with the other threads given [renderer], so waiting for its turn, one hears of being told to finish. */
    private val lock = renderer.threads
    /** Told whenever a size, a pause, finishing or whose turn it is changes, which the threads wait on. */
    private val changed = renderer.threadsChanged
    private var width = 0
    private var height = 0
    private var sized = false
    private var paused = false
    private var done = false

    fun resize(width: Int, height: Int) = lock.withLock {
        this.width = width
        this.height = height
        sized = true
        changed.signalAll()
    }

    fun pause(paused: Boolean) = lock.withLock {
        this.paused = paused
        changed.signalAll()
    }

    /** Stops after the frame it's on, then lets the surface go, so nothing draws into it once it's gone. */
    fun finish() = lock.withLock {
        done = true
        changed.signalAll()
    }

    override fun run() {
        try {
            // The previous surface must stop its visuals before this one starts using the same renderer.
            if (takeTurn()) drawInTurn()
        } catch (_: InterruptedException) {
            // An interrupt can end either wait. Preserve it when we release the surface.
            interrupt()
        } finally {
            release()
        }
    }

    /** A surface removed before its turn can go away without opening the visuals. */
    private fun takeTurn() = lock.withLock {
        while (!done && renderer.drawing) changed.await()
        if (!done) renderer.drawing = true
        !done
    }

    /** Draws, then gives the next thread its turn, however drawing ends. */
    private fun drawInTurn() = try {
        draw()
    } finally {
        passTurn()
    }

    private fun passTurn() = lock.withLock {
        renderer.drawing = false
        changed.signalAll()
    }

    private fun draw() {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, null, 0, null, 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val found = IntArray(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_NONE
            ),
            0, configs, 0, 1, found, 0
        )
        val config = configs[0]
        val context = if (found[0] > 0) {
            EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        } else {
            EGL14.EGL_NO_CONTEXT
        }
        val window = if (context != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
        } else {
            EGL14.EGL_NO_SURFACE
        }
        try {
            // Without OpenGL ES 3, or with visuals that fail to start, there are just no visuals.
            if (window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, context)) {
                drawFrames(display, window)
            }
        } finally {
            // A wait between frames may be interrupted. Tear down EGL before handing the renderer on.
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }

    private fun awaitFrameSize(): Pair<Int, Int>? = lock.withLock {
        while (!done && (paused || !sized)) changed.await()
        if (done) null else Pair(width, height)
    }

    private fun drawFrames(display: EGLDisplay, window: EGLSurface) {
        try {
            renderer.created()
            while (true) {
                val size = awaitFrameSize() ?: break
                val asked = frames?.next(size.first, size.second) ?: size
                // The surface's own size, which Android may change back behind the view's back, as when
                // the app comes back from another one; what was asked for is only the fallback.
                val drawn = IntArray(2)
                val known = EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, drawn, 0) &&
                    EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, drawn, 1) && drawn[0] > 0 && drawn[1] > 0
                if (known) renderer.sized(drawn[0], drawn[1]) else renderer.sized(asked.first, asked.second)
                renderer.frame()
                EGL14.eglSwapBuffers(display, window)
            }
        } catch (_: RuntimeException) {
            // Failed partway, the visuals just stop.
        } finally {
            try {
                renderer.stop()
            } catch (_: RuntimeException) {
                // Failed to stop, the context still goes.
            }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }
    }
}

/**
 * What the visuals are asked to do: move on each time [skips] goes up, pass over the one showing
 * from then on each time [drops] does, and pick as [settings] say. With [only], just that one shows.
 * [onFps] is told each second, on the main thread, how many frames a second the phone could draw it at.
 * [hears] is whether Android lets them hear what plays, which needs the microphone. [shade] darkens
 * them and [ceiling] holds their brightest down, so words read over them. [behind] puts them behind the window, filling it, as behind the
 * words; otherwise they're in among the views, clipped and moved like any other.
 */
internal data class VisualsPlay(
    val skips: Int = 0,
    val drops: Int = 0,
    val settings: VisualsSettings = VisualsSettings(),
    val only: String? = null,
    val onFps: (Int) -> Unit = {},
    val hears: Boolean = true,
    val shade: Float = 0f,
    val ceiling: Float = 1f,
    val behind: Boolean = false
)

/** What draws the visuals behind the words: MilkDrop, or frames drawn ahead, as the screenshots have them. */
internal val LocalVisuals = staticCompositionLocalOf<@Composable (play: VisualsPlay, modifier: Modifier) -> Unit> {
    { play, modifier -> MilkdropVisuals(play, modifier) }
}

/**
 * MilkDrop visuals, moving to what the phone plays, as [play] asks. Those too slow, and those
 * dropped, are kept with the app's settings, which [play] then has.
 */
@Composable
internal fun MilkdropVisuals(play: VisualsPlay, modifier: Modifier = Modifier) {
    val onFps by rememberUpdatedState(play.onFps)
    val main = remember { Handler(Looper.getMainLooper()) }
    // They listen from when they start, so once Android lets them hear, they start over.
    key(play.hears) {
    val context = LocalContext.current
    val heat = remember { Heat() }
    DisposableEffect(heat) {
        val stop = heat.follow(context)
        onDispose { stop() }
    }
    val renderer = remember {
        val store = VisualsStore(context.appPreferences())
        MilkdropRenderer(
            MainActivity.milkdropFactory(context), { play.only?.let(::listOf) ?: milkdropPresets(context.assets) }, MainActivity.soundTapFactory,
            settings = play.settings, skips = play.skips, drops = play.drops,
            text = { milkdropPreset(context.assets, it) },
            onTimed = store::timed,
            onDrop = { store.turn(it, on = false) },
            // adb shell setprop debug.crosstune.visuals_bench 1, then open the visuals: logcat -s CrosstuneVisuals.
            bench = systemProperty("debug.crosstune.visuals_bench") == "1",
            report = { Log.i("CrosstuneVisuals", it) },
            onFps = { fps -> main.post { onFps(fps) } },
            onSized = store::sized,
            busy = { Busy.now },
            hot = { heat.hot },
            // adb shell setprop debug.crosstune.visuals_size 0 to 3, sharpest first, to bench each size.
            fixedSize = systemProperty("debug.crosstune.visuals_size")?.toIntOrNull()?.takeIf { it in VISUALS_SIZES.indices },
            tooSharp = tooSharpThisRun
        )
    }
    AndroidView(
        factory = { if (play.behind) MilkdropBehind(it, renderer) else MilkdropView(it, renderer) },
        update = { renderer.follow(play) },
        modifier = modifier
    )
    }
}

/** A system property, set with adb shell setprop; null when it can't be read. */
internal fun systemProperty(name: String): String? = runCatching {
    Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
}.getOrNull()

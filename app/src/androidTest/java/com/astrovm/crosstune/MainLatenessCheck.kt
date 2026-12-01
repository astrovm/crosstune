package com.astrovm.crosstune

import android.app.Instrumentation
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * How late a timer on the dev app's main thread fires while another app plays and the app's followers of what plays
 * watch it (Issue #1370). Spotify says where it is four times a second, and each follower used to read every session
 * again for each, on the main thread, so a 1 s timer there fired seconds late.
 *
 * It plays nothing and sends nothing: start a song in a music app first, and allow Crosstune Dev's notification access.
 * With the followers the app has with a song's player open, the screen's, the play queue's and the sleep timer's, each
 * collecting on the main thread as the app does, it waits 1 s there again and again for `seconds` (30 by default) and
 * gives back how late each wait ended. `-e flows off` waits without the followers, for the phone's own lateness. It
 * fails when it measured nothing: no update of the playing app's session seen, or a follower of where the song is that
 * said nothing during the waits.
 *
 * `scripts/device-check-build.sh --dirty MainLatenessCheck latenesscheck` builds it, then
 * `adb shell am instrument -w -e seconds 30 com.astrovm.crosstune.dev.test/com.astrovm.crosstune.MainLatenessCheck`
 * runs it; scripts/latenesscheck/README.md has the rest. `am instrument` restarts the dev app's process, so an open
 * Crosstune Dev starts over.
 */
class MainLatenessCheck : Instrumentation() {
    private var seconds = 30
    private var flows = true

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        seconds = arguments?.getString("seconds")?.toInt() ?: seconds
        flows = arguments?.getString("flows") != "off"
        start()
    }

    override fun onStart() {
        try {
            val result = runBlocking { measure() }
            finish(if (result.containsKey("error")) 1 else 0, result)
        } catch (error: Throwable) {
            finish(1, Bundle().apply { putString("error", error.toString()) })
        }
    }

    private suspend fun measure(): Bundle {
        val screen = MediaSessionPlayback(targetContext)
        check(screen.hasAccess()) { "Allow Crosstune Dev's notification access first" }
        val playing = checkNotNull(screen.nowPlaying()) { "Play a song in a music app first" }
        val app = checkNotNull(playing.app) { "${playing.metadata} plays with no app named" }
        val song = playing.metadata
        // Each update the playing app says, counted away from the main thread, so counting costs it nothing.
        val counting = HandlerThread("updates").apply { start() }
        val updates = AtomicInteger()
        val told = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) { updates.incrementAndGet() }
            override fun onMetadataChanged(metadata: MediaMetadata?) { updates.incrementAndGet() }
        }
        val sessions = targetContext.getSystemService(android.media.session.MediaSessionManager::class.java)
        val controller = sessions.getActiveSessions(android.content.ComponentName(targetContext, NowPlayingListener::class.java))
            .firstOrNull { it.packageName == app }
        controller?.registerCallback(told, Handler(counting.looper))
        val followers = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // How many times each follower said what plays, by name, and how many of those before the waits counted.
        val said = LinkedHashMap<String, AtomicInteger>()
        var started = emptyMap<String, Int>()
        try {
            if (flows) {
                val queue = MediaSessionPlayback(targetContext)
                val timer = MediaSessionPlayback(targetContext)
                listOf<Pair<String, Flow<*>>>(
                    "screen now playing" to screen.nowPlayingUpdates(), "screen unnamed" to screen.unnamedUpdates(),
                    "screen unnamed again" to screen.unnamedUpdates(), "screen follow" to screen.follow(song), "screen plays" to screen.plays(app),
                    "queue plays" to queue.plays(app), "timer follow" to timer.follow(song),
                ).forEach { (name, flow) ->
                    val count = AtomicInteger().also { said[name] = it }
                    followers.launch { flow.collect { count.incrementAndGet() } }
                }
            }
            val late = withContext(Dispatchers.Main) {
                // A first wait for the followers to start, not counted: each says what plays once as it starts.
                delay(WAIT_MS)
                updates.set(0)
                started = said.mapValues { it.value.get() }
                List(seconds) {
                    val asked = SystemClock.elapsedRealtime()
                    delay(WAIT_MS)
                    SystemClock.elapsedRealtime() - asked - WAIT_MS
                }
            }
            val lateness = Lateness(late, updates.get(), said.mapValues { it.value.get() }, started, MOVING)
            return Bundle().apply {
                putString("app", app)
                putString("flows", if (flows) "on" else "off")
                putInt("updates", lateness.updates)
                putLong("median_late_ms", lateness.median)
                putLong("max_late_ms", lateness.max)
                putString("late_ms", late.joinToString(","))
                putString("said", lateness.said.entries.joinToString(", ") { "${it.key} ${it.value}" })
                putString("summary", lateness.summary)
                putBoolean("within_100_ms", lateness.within(PASS_MS))
                lateness.unmeasured?.let { putString("error", it) }
            }
        } finally {
            followers.cancel()
            controller?.unregisterCallback(told)
            counting.quitSafely()
        }
    }

    private companion object {
        const val WAIT_MS = 1_000L
        const val PASS_MS = 100L

        /**
         * The followers whose value holds where the song is, so they say each update of the playing app's session. The
         * others say only that what plays changed, which one song playing on never does.
         */
        val MOVING = setOf("screen now playing", "screen follow", "timer follow")
    }
}

/**
 * What [MainLatenessCheck] measured: how late each wait ended, in ms, with how many times the playing app updated its
 * session meanwhile, and how many times each follower of what plays said anything [saidInAll] and [before] the waits counted.
 * The [moving] followers, those of where the song is, have to say something during the waits.
 * Kept apart from Android, so it can be checked off a phone, and in the runner's own file, as
 * scripts/device-check-build.sh --at takes only that file.
 */
internal class Lateness(late: List<Long>, val updates: Int, saidInAll: Map<String, Int>, before: Map<String, Int>, moving: Set<String>) {
    /** How many times each follower said anything during the waits counted. */
    val said = saidInAll.mapValues { (name, times) -> times - before.getOrDefault(name, 0) }

    private val sorted = late.sorted()
    val median = sorted[sorted.size / 2]
    val max = sorted.last()

    /** Why nothing was measured, or null when something was: a lateness with no update to read is the phone's own. */
    val unmeasured: String? = when {
        updates == 0 -> "Measured nothing: the playing app's session said no update during the waits"
        moving.any { said[it] == 0 } ->
            "Measured nothing: followers of where the song is that said nothing during the waits: " + moving.filter { said[it] == 0 }.joinToString(", ")
        else -> null
    }

    val summary = "$max ms late at most, $median ms in the middle, over ${sorted.size} waits with $updates session updates"

    /** Whether every wait ended at most [limit] ms late, with something measured. */
    fun within(limit: Long) = unmeasured == null && max <= limit
}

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
 * gives back how late each wait ended. `-e flows off` waits without the followers, for the phone's own lateness.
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
            finish(0, runBlocking { measure() })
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
        try {
            if (flows) {
                val queue = MediaSessionPlayback(targetContext)
                val timer = MediaSessionPlayback(targetContext)
                listOf<Flow<*>>(
                    screen.nowPlayingUpdates(), screen.unnamedUpdates(), screen.unnamedUpdates(), screen.follow(song), screen.plays(app),
                    queue.plays(app), timer.follow(song),
                ).forEach { flow -> followers.launch { flow.collect {} } }
            }
            val late = withContext(Dispatchers.Main) {
                // A first wait for the followers to start, not counted.
                delay(WAIT_MS)
                updates.set(0)
                List(seconds) {
                    val asked = SystemClock.elapsedRealtime()
                    delay(WAIT_MS)
                    SystemClock.elapsedRealtime() - asked - WAIT_MS
                }
            }
            val sorted = late.sorted()
            return Bundle().apply {
                putString("app", app)
                putString("flows", if (flows) "on" else "off")
                putInt("updates", updates.get())
                putLong("median_late_ms", sorted[sorted.size / 2])
                putLong("max_late_ms", sorted.last())
                putString("late_ms", late.joinToString(","))
                putBoolean("within_100_ms", sorted.last() <= PASS_MS)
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
    }
}

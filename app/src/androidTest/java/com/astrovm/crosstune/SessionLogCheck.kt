package com.astrovm.crosstune

import android.app.Instrumentation
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Logs every key of what one app's media session says, each time it changes: its metadata, its state and actions, its
 * own buttons and extras. It only reads, so it makes no sound and presses nothing. It shows what an app publishes that
 * Crosstune's tests can't know, such as what Spotify's free plan says while an ad plays.
 *
 *     adb shell am instrument -w -e app com.spotify.music -e seconds 600 com.astrovm.crosstune.dev.test/com.astrovm.crosstune.SessionLogCheck
 *     adb logcat -s SessionLog
 *
 * The dev app needs notification access, as Crosstune does to see what plays.
 */
class SessionLogCheck : Instrumentation() {
    private var app = ""
    private var seconds = DEFAULT_SECONDS

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        app = arguments?.getString("app").orEmpty()
        seconds = arguments?.getString("seconds")?.toLongOrNull() ?: DEFAULT_SECONDS
        start()
    }

    override fun onStart() {
        val result = Bundle()
        var code = 0
        try {
            check(targetContext.packageName == "com.astrovm.crosstune.dev") { "Use the dev app only" }
            check(app.isNotBlank()) { "Name the app to log with -e app PACKAGE" }
            val manager = targetContext.getSystemService(MediaSessionManager::class.java)
            val listener = ComponentName(targetContext, NowPlayingListener::class.java)
            val end = SystemClock.elapsedRealtime() + seconds * MS_PER_SECOND
            var last = ""
            var changes = 0
            while (SystemClock.elapsedRealtime() < end) {
                val said = JSONArray()
                manager.getActiveSessions(listener).filter { it.packageName == app }.forEach { said.put(read(it)) }
                // Android moves a playing session's position on each time it's read, so only what the app says anew is logged again.
                val now = said.toString().replace(MOVES_ON, "")
                if (now != last) {
                    log(JSONObject().put("at", System.currentTimeMillis()).put("sessions", said).toString())
                    last = now
                    changes++
                }
                SystemClock.sleep(POLL_MS)
            }
            result.putInt("changes", changes)
        } catch (error: Throwable) {
            code = 1
            result.putString("error", error.toString())
        }
        finish(code, result)
    }

    private fun read(controller: MediaController): JSONObject {
        val metadata = JSONObject()
        controller.metadata?.let { said -> said.keySet().sorted().forEach { metadata.put(it, valueOf(said, it)) } }
        val session = JSONObject().put("tag", controller.tag).put("metadata", metadata)
        controller.playbackState?.let { state ->
            session.put("state", JSONObject()
                .put("state", state.state)
                // Where it was when it last said, which is when it changed something too.
                .put("position", state.position)
                .put("updated", state.lastPositionUpdateTime)
                .put("speed", state.playbackSpeed.toDouble())
                .put("actions", state.actions)
                .put("activeQueueItemId", state.activeQueueItemId)
                .put("error", state.errorMessage?.toString())
                .put("custom", JSONArray(state.customActions.map { JSONObject().put("action", it.action).put("name", it.name.toString()) }))
                .put("extras", bundled(state.extras)))
        }
        session.put("extras", bundled(controller.extras))
        session.put("queue", controller.queue?.size ?: -1)
        return session
    }

    /** Logcat cuts a line at about 4 KB, so a longer one goes in parts, each numbered, to be joined again. */
    private fun log(line: String) {
        val parts = line.chunked(LOG_PART)
        parts.forEachIndexed { i, part -> Log.i(TAG, if (parts.size == 1) part else "${i + 1}/${parts.size} $part") }
    }

    /** A key's value, whichever kind it is: [MediaMetadata] has no way to ask, so each is tried. */
    private fun valueOf(metadata: MediaMetadata, key: String): Any {
        metadata.getText(key)?.let { return it.toString() }
        metadata.getBitmap(key)?.let { return "bitmap ${it.width}x${it.height}" }
        metadata.getRating(key)?.let { return "rating $it" }
        return metadata.getLong(key)
    }

    /** What a bundle holds: reading its keys unpacks it, and then it shows them with their values. */
    private fun bundled(bundle: Bundle?): String? = bundle?.let { it.keySet(); it.toString() }

    private companion object {
        const val TAG = "SessionLog"
        const val DEFAULT_SECONDS = 300L
        const val MS_PER_SECOND = 1000L
        const val POLL_MS = 250L
        const val LOG_PART = 3_000
        val MOVES_ON = Regex(""""(position|updated)":-?\d+""")
    }
}

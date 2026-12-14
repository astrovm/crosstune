package com.astrovm.crosstune

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * What the phone's media sessions say, asked of Android once for each burst of updates, however many of the app's
 * followers of what plays read it. Each read is a call into Android's session service, and the metadata comes with the
 * cover picture. Spotify says little while a song plays on, about 6 updates in 30 s, but dozens at once as it skips,
 * and seven followers each read every session again for each update, a dozen times over, on the main thread, so a timer
 * there fired seconds late (Issue #1370). Now they read a burst once, all together, on the main thread's next turn.
 *
 * Reads are kept only [together], on the thread that asked, and only till it's done, so nothing kept is older than what
 * asked for it: the followers read what an update says once it and the others told with it are all told, on the main
 * thread's next turn ([SharedSessions.soon]), and never keep it past that.
 */
internal object SessionReads {
    private class Kept {
        var active: List<MediaController>? = null
        val metadata = HashMap<MediaSession.Token, Said>()
        val states = HashMap<MediaSession.Token, PlaybackState?>()
        val routes = HashMap<MediaSession.Token, Int?>()
        val queues = HashMap<Pair<MediaSession.Token, Any>, List<MediaSession.QueueItem>?>()
        val labels = HashMap<String, String?>()
        val covers = java.util.IdentityHashMap<MediaMetadata, String?>()
        var sounding: Boolean? = null
    }

    private val kept = ThreadLocal<Kept?>()
    private val news = AtomicLong()
    private val numbers = ConcurrentHashMap<MediaSession.Token, Long>()

    /** A session's metadata, with which it was as the session numbers it: see [said]. */
    class Said(val metadata: MediaMetadata?, val number: Long?)

    /** Runs [read], with each session read at most once in it, and in what it calls. */
    fun <T> together(read: () -> T): T {
        if (kept.get() != null) return read()
        kept.set(Kept())
        try {
            return read()
        } finally {
            kept.remove()
        }
    }

    // Not inline: Kotlin would copy it into each read, where no test could tell it changed (PIT's "no coverage").
    private fun <K, V> MutableMap<K, V>.once(key: K, read: () -> V): V {
        if (key in this) return getValue(key)
        return read().also { put(key, it) }
    }

    fun active(read: () -> List<MediaController>): List<MediaController> {
        val now = kept.get() ?: return read()
        return now.active ?: read().also { now.active = it }
    }

    fun metadata(controller: MediaController): MediaMetadata? = said(controller).metadata

    /**
     * [controller]'s metadata, with a number that changes each time its session says another, so what's read from it,
     * like its cover picture, can be kept till then. The number is read first: metadata read as the session says new
     * metadata is the old one, and a number read after it would be the new one's. Null while the app isn't told of the
     * session, as it can say another unheard.
     */
    fun said(controller: MediaController): Said {
        fun read(): Said {
            val number = numbers[controller.sessionToken]
            return Said(controller.metadata, number)
        }
        val now = kept.get() ?: return read()
        return now.metadata.once(controller.sessionToken, ::read)
    }

    /** [session] says new metadata, or the app is told of it from now on: what it says from now on has a new number. */
    fun saysAnew(session: MediaSession.Token) {
        numbers[session] = news.incrementAndGet()
    }

    /** The app isn't told of [session] any more, so what it says has no number. */
    fun unheard(session: MediaSession.Token) {
        numbers.remove(session)
    }

    fun state(controller: MediaController): PlaybackState? {
        val now = kept.get() ?: return controller.playbackState
        return now.states.once(controller.sessionToken) { controller.playbackState }
    }

    /** Where it plays, as [MediaController.PlaybackInfo.getPlaybackType] says; null for a session gone meanwhile. */
    fun route(controller: MediaController): Int? {
        fun read(): Int? {
            // Up to Android 14, a session gone meanwhile answers null, though the newest SDK says it never does.
            val info: MediaController.PlaybackInfo? = controller.playbackInfo
            return info?.playbackType
        }
        val now = kept.get() ?: return read()
        return now.routes.once(controller.sessionToken, ::read)
    }

    /** [controller]'s queue, as [read] reads it. */
    fun queue(controller: MediaController, read: (MediaController) -> List<MediaSession.QueueItem>?): List<MediaSession.QueueItem>? {
        // A queue item can carry a parcelable from the music app that Android cannot unpack here.
        // The queue then gives no evidence of a seek. All followers must see the same answer.
        fun items() = try {
            read(controller)
        } catch (_: android.os.BadParcelableException) {
            null
        }
        val now = kept.get() ?: return items()
        return now.queues.once(controller.sessionToken to read) { items() }
    }

    /**
     * The cover in [metadata], as [read] finds it. A song's metadata changing has each follower read its picture again,
     * but one read is enough for all: it's the same metadata [together].
     */
    fun cover(metadata: MediaMetadata, read: () -> String?): String? {
        val now = kept.get() ?: return read()
        return now.covers.once(metadata, read)
    }

    /** Whether the phone plays music now, as [read] asks Android: [android.media.AudioManager.isMusicActive]. */
    fun sounding(read: () -> Boolean): Boolean {
        val now = kept.get() ?: return read()
        return now.sounding ?: read().also { now.sounding = it }
    }

    /** What an app is called, as [read] gives it for [app], by package. */
    fun label(app: String, read: () -> String?): String? {
        val now = kept.get() ?: return read()
        return now.labels.once(app, read)
    }
}

/** [MediaController.getMetadata], asked of Android once [SessionReads.together]. */
internal val MediaController.metadataNow: MediaMetadata? get() = SessionReads.metadata(this)

/** [MediaController.getPlaybackState], asked of Android once [SessionReads.together]. */
internal val MediaController.playbackStateNow: PlaybackState? get() = SessionReads.state(this)

/**
 * The app's one watch of the phone's media sessions: one callback on each session, and one listener for which there
 * are, for all its followers of what plays. Each update is told to every follower that listens to it, and they read what
 * it says [soon], together, so they share one read of it. Each follower used to register its own, so each update was read
 * once for each.
 *
 * Followers [listen] and [listenForSessions] as they would register with Android, on the main thread, and stop the
 * same way. Each is told in the order it started listening, as Android tells callbacks.
 */
internal class SharedSessions(private val sessions: MediaSessionManager) {
    val lengths = SessionLengths()
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()

    /** One session's callback with Android, and the followers' callbacks it tells. */
    private inner class Shared(var controller: MediaController) {
        val heard = mutableListOf<MediaController.Callback>()
        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                SessionReads.saysAnew(controller.sessionToken)
                tell { it.onMetadataChanged(metadata) }
            }
            override fun onPlaybackStateChanged(state: PlaybackState?) = tell { it.onPlaybackStateChanged(state) }
            override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = tell { it.onAudioInfoChanged(info) }
            override fun onSessionDestroyed() = tell { it.onSessionDestroyed() }
            override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) = tell { it.onQueueChanged(queue) }
        }

        /** Tells each follower still listening, even one that started or stopped while another was told. */
        private fun tell(news: (MediaController.Callback) -> Unit) = SessionReads.together {
            synchronized(lock) { heard.toList() }.forEach { follower ->
                if (synchronized(lock) { follower in heard }) news(follower)
            }
        }
    }

    /** What followers asked to run once the callbacks told by then are all told, in the order last asked; see [soon]. */
    private val asked = LinkedHashSet<Runnable>()

    private val runAsked = Runnable {
        val now = synchronized(lock) { asked.toList().also { asked.clear() } }
        SessionReads.together { now.forEach(Runnable::run) }
    }

    /**
     * Runs [then] on the main thread's next turn, once however many times it's asked till then, [SessionReads.together]
     * with all the followers asked for meanwhile. Asked again, it moves after what was asked since. As Spotify skips a
     * song it says dozens of things at once, and each follower read every session again for each as it was told, a few
     * hundred calls into Android in a row on the main thread: a timer there fired a second late. Told meanwhile, the
     * callbacks waiting on the main thread are all told first, so what's read is what the last of them said, or newer.
     */
    fun soon(then: Runnable): Unit = synchronized(lock) {
        val first = asked.isEmpty()
        asked -= then
        asked += then
        if (first) handler.post(runAsked)
    }

    private val shared = HashMap<MediaSession.Token, Shared>()
    private val listeners = mutableListOf<MediaSessionManager.OnActiveSessionsChangedListener>()

    /** The one listener with Android, which tells the followers' own listeners. */
    private var told: MediaSessionManager.OnActiveSessionsChangedListener? = null

    private fun tellFollowers(controllers: List<MediaController>?) = SessionReads.together {
        synchronized(lock) { listeners.toList() }.forEach { listener ->
            if (synchronized(lock) { listener in listeners }) listener.onActiveSessionsChanged(controllers)
        }
    }

    /** As [MediaController.registerCallback] on the main thread, for [controller]'s session; none for no controller. */
    fun listen(controller: MediaController?, callback: MediaController.Callback): Unit = synchronized(lock) {
        if (controller == null) return
        val current = shared[controller.sessionToken]
        if (current == null) {
            val added = Shared(controller)
            shared[controller.sessionToken] = added
            controller.registerCallback(added.callback, handler)
            // Numbered only once it's heard: metadata read before, and changed before its callback was there, would
            // have the number of what came after, and its picture would be kept for it.
            SessionReads.saysAnew(controller.sessionToken)
        } else if (current.controller !== controller) {
            // Android tells all the controllers of a session the same. Move the callback to the controller this
            // listener was given, as a made-up session, as in a test, tells only the controller it's run on.
            controller.registerCallback(current.callback, handler)
            current.controller.unregisterCallback(current.callback)
            current.controller = controller
        }
        // Android tells a callback registered twice once.
        val heard = shared.getValue(controller.sessionToken).heard
        if (callback !in heard) heard += callback
    }

    /** The followers' own callbacks for [controller]'s session, in the order they're told. */
    @VisibleForTesting
    fun listening(controller: MediaController): List<MediaController.Callback> =
        synchronized(lock) { shared[controller.sessionToken]?.heard?.toList().orEmpty() }

    /** As [MediaController.unregisterCallback], for [controller]'s session; none for no controller. */
    fun stopListening(controller: MediaController?, callback: MediaController.Callback): Unit = synchronized(lock) {
        val current = controller?.let { shared[it.sessionToken] } ?: return
        current.heard -= callback
        if (current.heard.isEmpty()) {
            shared.remove(controller.sessionToken)
            SessionReads.unheard(controller.sessionToken)
            current.controller.unregisterCallback(current.callback)
        }
    }

    /**
     * As [MediaSessionManager.addOnActiveSessionsChangedListener]: throws as it does when Android doesn't let Crosstune
     * see sessions, e.g. taken back meanwhile.
     *
     * Each follower starting gives Android a new listener for all of them. Android drops a listener once notification
     * access is taken away, and ignores the same one added again once it's back, so the followers that were listening
     * would never be told again. The new one is added before the old is taken away, so no change is missed between.
     * A follower that starts while Android throws still listens, so it's told once access is back: see [allowedAgain].
     */
    fun listenForSessions(listener: MediaSessionManager.OnActiveSessionsChangedListener, component: ComponentName) {
        synchronized(lock) {
            listeners += listener
            asking = component
            tellAndroid(component)
        }
    }

    /** The notification listener Android lets see sessions, as the followers asked with it. */
    private var asking: ComponentName? = null

    private fun tellAndroid(component: ComponentName) {
        val added = MediaSessionManager.OnActiveSessionsChangedListener(::tellFollowers)
        sessions.addOnActiveSessionsChangedListener(added, component, handler)
        told?.let(sessions::removeOnActiveSessionsChangedListener)
        told = added
    }

    /**
     * Notification access is back, as Android connects the app's notification listener again: the followers listening
     * get a new listener with Android, and are told which sessions there are now. Android dropped the old one as access
     * went, and the followers heard of no app since, unless one more started, as the screen's do as Crosstune comes back
     * to the front. Access given back while it stays in front, as with lyrics floating over another app, or with
     * Shizuku's one tap, left them deaf (Issue #1382). On the main thread, as followers listen.
     */
    fun allowedAgain() {
        handler.post {
            val component = synchronized(lock) {
                val component = asking?.takeIf { listeners.isNotEmpty() } ?: return@post
                // Taken away again meanwhile, it's asked again as access comes back next.
                if (runCatching { tellAndroid(component) }.isFailure) return@post
                component
            }
            runCatching { sessions.getActiveSessions(component) }.onSuccess(::tellFollowers)
        }
    }

    /** As [MediaSessionManager.removeOnActiveSessionsChangedListener]. */
    fun stopListeningForSessions(listener: MediaSessionManager.OnActiveSessionsChangedListener) = synchronized(lock) {
        if (listeners.remove(listener) && listeners.isEmpty()) {
            told?.let(sessions::removeOnActiveSessionsChangedListener)
            told = null
        }
    }

    companion object {
        private val apps = WeakHashMap<Context, SharedSessions>()

        /** The one for all of [context]'s app, as each of its followers has a [MediaSessionPlayback] of its own. */
        fun of(context: Context): SharedSessions = synchronized(apps) {
            val app = context.applicationContext
            apps.getOrPut(app) { SharedSessions(app.getSystemService(MediaSessionManager::class.java)) }
        }
    }
}

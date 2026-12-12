package com.astrovm.crosstune

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import androidx.media3.session.MediaController as Media3Controller

/** How a music app repeats: not at all, its whole list, or the one song. */
internal enum class Repeat { OFF, ALL, ONE }

/**
 * The apps that answered being told to repeat the one song with an error, as Spotify's free plan does (Issue #1453), by
 * package, so none is told to again while Crosstune runs. One for every playback source, so what one learns all know.
 * Kept in memory only: an app that erred for another reason, or whose plan changed, is asked again after a restart.
 */
internal class RepeatOneRefusals {
    private val refusing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether [app] refused it. */
    fun refuses(app: String) = app in refusing

    /** [app] refused it. */
    fun refused(app: String) {
        refusing += app
    }
}

/** A music app's shuffle and repeat, which Android's media sessions have no word for. */
internal interface AppModes {
    /** Whether [app] shuffles; null when it doesn't say, or can't be told to. */
    fun shuffles(app: MediaController): Boolean?

    /** Has [app] shuffle, or play in order. */
    fun shuffle(app: MediaController, on: Boolean)

    /** How [app] repeats; null when it doesn't say, or can't be told to. */
    fun repeats(app: MediaController): Repeat?

    /** Has [app] repeat [how]. */
    fun repeat(app: MediaController, how: Repeat)

    /**
     * Calls [changed], on [handler], whenever [app] shuffles or repeats otherwise, with how its session last said it
     * repeats: said even while it says it can't be told to, as Spotify's free plan, whose error offers nothing
     * (Issue #1453). Media3 says a way it was told at once, before the app took it. What it gives back stops that.
     */
    fun watch(app: MediaController, handler: Handler, changed: (Repeat?) -> Unit): () -> Unit

    /** Lets go of sessions not in [active] once no follower watches them. */
    fun retain(active: Set<MediaSession.Token>)

    /** Does [act] once what the apps were told before has gone to them, so what it asks of one comes after. */
    fun afterTold(act: () -> Unit)
}

/**
 * Most music apps' sessions are the support library's, which has words for shuffle and repeat,
 * asked and told its own way through the app's session, which Media3 speaks. The connection needs a
 * real app on a phone. The incoming state, outgoing commands and a failed connection are tested.
 */
internal class SessionModes(
    context: Context,
    /** Connects to an app's session, and gives its player on the main thread once connected; never, for one that won't let Crosstune in. */
    private val connect: (MediaSession.Token, (Player) -> Unit) -> Unit = throughMedia3(context),
) : AppModes, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())

    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val shared = SharedSessions.of(context)
    private val notificationListener = ComponentName(context, NowPlayingListener::class.java)

    // A follower can stop before Android unlists a session. While a connection stays, hear the list even then.
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { listed ->
        retain(listed.orEmpty().mapTo(HashSet()) { it.sessionToken })
    }

    /**
     * One for each app's session, as each first connects to the app, which takes a moment. An app that stops and starts
     * again has a new session, so each is let go of as its session goes, or the connections to every session ever asked
     * about would stay till Crosstune itself stops (Issue #1387).
     */
    private val apps = HashMap<MediaSession.Token, Session>()
    private var closed = false

    // One follower's list can be older than another follower's watch on the same token.
    private val watchers = CopyOnWriteArrayList<Pair<MediaSession.Token, (Session) -> Unit>>()

    private fun of(app: MediaController, watcher: Pair<MediaSession.Token, (Session) -> Unit>? = null) = synchronized(apps) {
        if (closed) return@synchronized null
        val token = app.sessionToken
        val first = apps.isEmpty()
        val already = apps[token]
        val session = already ?: Session(app).also { apps[token] = it }
        if (watcher != null) watchers += watcher
        if (already == null) {
            runCatching {
                if (first) shared.listenForSessions(sessionsChanged, notificationListener)
                // Android can unlist the session between the caller's read and our watch. Ask again, not from that read's cache.
                sessions.getActiveSessions(notificationListener)
            }.onSuccess { listed ->
                session.listed = listed.any { it.sessionToken == token }
                forgetIfUnwatched(session)
            }
            // If access was taken back, SharedSessions tries again once it's given back and tells us the list then.
        }
        apps[token]
    }

    /** How many apps' sessions it's connected to, or connecting to. */
    @VisibleForTesting
    fun sessions(): Int = synchronized(apps) { apps.size }

    override fun retain(active: Set<MediaSession.Token>) = synchronized(apps) {
        apps.values.toList().forEach { session ->
            session.listed = session.token in active
            forgetIfUnwatched(session)
        }
    }

    private fun forgetIfUnwatched(session: Session) {
        if (!session.listed && watchers.none { it.first == session.token }) forget(session.token)
    }

    private fun forget(token: MediaSession.Token): Unit = synchronized(apps) {
        val session = apps.remove(token) ?: return
        session.release()
        if (apps.isEmpty()) shared.stopListeningForSessions(sessionsChanged)
    }

    override fun close() = synchronized(apps) {
        closed = true
        watchers.clear()
        retain(emptySet())
    }

    /** Whether [app] says it can be told to [action]: one that can't says so. */
    private fun lets(app: MediaController, action: Long) = ((app.playbackStateNow?.actions ?: 0L) and action) != 0L

    override fun shuffles(app: MediaController): Boolean? = if (lets(app, ACTION_SET_SHUFFLE_MODE)) of(app)?.shuffles else null

    override fun shuffle(app: MediaController, on: Boolean) {
        of(app)?.tell { it.shuffleModeEnabled = on }
    }

    override fun repeats(app: MediaController): Repeat? = if (lets(app, ACTION_SET_REPEAT_MODE)) of(app)?.repeats else null

    override fun repeat(app: MediaController, how: Repeat) {
        of(app)?.tell {
            it.repeatMode = when (how) {
                Repeat.OFF -> Player.REPEAT_MODE_OFF
                Repeat.ALL -> Player.REPEAT_MODE_ALL
                Repeat.ONE -> Player.REPEAT_MODE_ONE
            }
        }
    }

    override fun watch(app: MediaController, handler: Handler, changed: (Repeat?) -> Unit): () -> Unit {
        // How the session repeats is read as the post runs, so a burst of changes tells the last.
        val watcher = app.sessionToken to { session: Session -> handler.post { changed(session.repeats) }; Unit }
        of(app, watcher) ?: return {}
        return {
            synchronized(apps) {
                watchers -= watcher
                apps[watcher.first]?.let(::forgetIfUnwatched)
            }
        }
    }

    // What apps are told goes out on the main thread, in turn.
    override fun afterTold(act: () -> Unit) {
        main.post(act)
    }

    /**
     * An app's session, through Media3, which only answers on the thread it was made on, so what the
     * app last said is kept here for any thread to read.
     */
    private inner class Session(private val app: MediaController) : Player.Listener {
        val token = app.sessionToken
        // Only read and written with the apps lock. If Android won't give us the list yet, keep it until it does.
        var listed = true
        private var controller: Player? = null

        /** Let go of: a connection that comes after is let go of at once. */
        @Volatile
        private var gone = false

        /** Told as the app's session goes away, as when the app stops, though Android may still list it a moment. */
        private val ended = object : MediaController.Callback() {
            override fun onSessionDestroyed() = forget(token)
        }

        /** Null until connected, or when it doesn't say. */
        @Volatile
        var shuffles: Boolean? = null

        @Volatile
        var repeats: Repeat? = null

        init {
            // On the main thread, as the app's followers listen.
            main.post { if (!gone) shared.listen(app, ended) }
            connect(token) {
                if (gone) it.release() else {
                    controller = it
                    it.addListener(this)
                    read(it)
                }
            }
        }

        /** Lets go of the app's session: Media3 is told on the thread it was made on, the main one. */
        fun release() {
            gone = true
            main.post {
                shared.stopListening(app, ended)
                controller?.let { it.removeListener(this); it.release() }
                controller = null
            }
        }

        /** Has the app do [what], once connected. */
        fun tell(what: (Player) -> Unit) {
            main.post { controller?.let(what) }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) read(player)
        }

        private fun read(player: Player) {
            shuffles = player.shuffleModeEnabled
            repeats = when (player.repeatMode) {
                Player.REPEAT_MODE_OFF -> Repeat.OFF
                Player.REPEAT_MODE_ALL -> Repeat.ALL
                Player.REPEAT_MODE_ONE -> Repeat.ONE
                else -> null
            }
            watchers.forEach { (watched, changed) -> if (watched == token) changed(this) }
        }
    }
}

/** Connects to a session's app through Media3, and gives its player on the main thread once connected. */
internal fun throughMedia3(
    context: Context,
    tokenFor: (MediaSession.Token) -> ListenableFuture<SessionToken> = { SessionToken.createSessionToken(context, it) },
    connectTo: (SessionToken) -> ListenableFuture<out Player> = {
        Media3Controller.Builder(context, it).setApplicationLooper(Looper.getMainLooper()).buildAsync()
    }
): (MediaSession.Token, (Player) -> Unit) -> Unit = { token, connected ->
    val main = Handler(Looper.getMainLooper())
    val onMain = Executor { main.post(it) }
    val made = tokenFor(token)
    made.addListener({
        // An app that won't let Crosstune in, or is gone meanwhile, says nothing.
        val connecting = runCatching { connectTo(made.get()) }.getOrNull()
        connecting?.addListener({ runCatching { connecting.get() }.getOrNull()?.let(connected) }, onMain)
    }, onMain)
}

// The support library's words, in what an app says it can be told, which Android's own have none for.
private const val ACTION_SET_REPEAT_MODE = 1L shl 18
private const val ACTION_SET_SHUFFLE_MODE = 1L shl 21

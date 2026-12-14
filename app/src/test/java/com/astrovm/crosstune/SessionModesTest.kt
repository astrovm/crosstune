package com.astrovm.crosstune

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.FlagSet
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.media3.session.legacy.PlaybackStateCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaSessionManager
import androidx.media3.session.MediaSession as Media3Session

@RunWith(RobolectricTestRunner::class)
class SessionModesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val sessions = app.getSystemService(MediaSessionManager::class.java)
    private val session = MediaSession(app, "Test music")
    private val media = MediaController(app, session.sessionToken)
    private val looper = Looper.getMainLooper()
    private val shuffle = PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE
    private val repeat = PlaybackStateCompat.ACTION_SET_REPEAT_MODE

    @Before
    fun setUp() {
        val listener = ComponentName(app, NowPlayingListener::class.java)
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", listener.flattenToString())
        NotificationManagerCompat.getEnabledListenerPackages(app)
        shadowOf(sessions).addController(media)
    }

    @After
    fun release() {
        session.release()
        shadowOf(looper).idle()
        ShadowMediaSessionManager.reset()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        NotificationManagerCompat.getEnabledListenerPackages(app)
    }

    private fun advertise(actions: Long) {
        shadowOf(media).setPlaybackState(PlaybackState.Builder().setActions(actions).build())
    }

    /** A service declared to Android, so Media3 can describe it without binding to it. */
    private fun media3Token(): SessionToken {
        val service = ComponentName(app.packageName, "${app.packageName}.TestMusicSession")
        val packages = shadowOf(app.packageManager)
        packages.addServiceIfNotPresent(service)
        packages.addIntentFilterForService(service, IntentFilter(MediaSessionService.SERVICE_INTERFACE))
        return SessionToken(app, service)
    }

    @Test
    fun aPlayerReportsOnlyTheModesItOffersAndOnlyAfterConnecting() {
        val tokens = mutableListOf<MediaSession.Token>()
        val made = SettableFuture.create<SessionToken>()
        val connected = SettableFuture.create<Player>()
        val player = ModesPlayer()
        val modes = SessionModes(app, throughMedia3(app, tokenFor = {
            tokens += it
            made
        }, connectTo = { connected }))

        assertNull(modes.shuffles(media))
        assertNull(modes.repeats(media))
        advertise(PlaybackState.ACTION_PLAY)
        assertNull(modes.shuffles(media))
        assertNull(modes.repeats(media))
        assertTrue(tokens.isEmpty())

        advertise(shuffle)
        assertNull(modes.shuffles(media))
        modes.shuffle(media, on = true)
        made.set(media3Token())
        shadowOf(looper).idle()
        assertNull(modes.shuffles(media))
        connected.set(player.player)
        shadowOf(looper).idle()
        assertEquals(listOf(session.sessionToken), tokens)
        assertTrue(player.commands.isEmpty())
        assertEquals(false, modes.shuffles(media))
        assertNull(modes.repeats(media))

        advertise(repeat)
        assertNull(modes.shuffles(media))
        assertEquals(Repeat.OFF, modes.repeats(media))
    }

    @Test
    fun changingModesSendsThePlayersCommandsAndOnlyModeEventsUpdateWatchers() {
        advertise(shuffle or repeat)
        val player = ModesPlayer()
        val token = media3Token()
        val modes = SessionModes(app, throughMedia3(app, tokenFor = { Futures.immediateFuture(token) }, connectTo = { Futures.immediateFuture(player.player) }))
        val changes = mutableListOf<Pair<Boolean?, Repeat?>>()
        val stop = modes.watch(media, Handler(looper)) { changes += modes.shuffles(media) to it }
        shadowOf(looper).idle()
        assertEquals(listOf(false to Repeat.OFF), changes)

        modes.shuffle(media, on = true)
        modes.repeat(media, Repeat.ALL)
        assertTrue(player.commands.isEmpty())
        shadowOf(looper).idle()
        assertEquals(listOf(true, Player.REPEAT_MODE_ALL), player.commands)
        player.signal(Player.EVENT_PLAYBACK_STATE_CHANGED)
        shadowOf(looper).idle()
        assertEquals(listOf(false to Repeat.OFF), changes)

        player.signal(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
        shadowOf(looper).idle()
        assertEquals(listOf(false to Repeat.OFF, true to Repeat.ALL), changes)
        modes.repeat(media, Repeat.ONE)
        shadowOf(looper).idle()
        assertEquals(Player.REPEAT_MODE_ONE, player.commands.last())
        player.signal(Player.EVENT_REPEAT_MODE_CHANGED)
        shadowOf(looper).idle()
        assertEquals(true to Repeat.ONE, changes.last())

        stop()
        modes.shuffle(media, on = false)
        modes.repeat(media, Repeat.OFF)
        shadowOf(looper).idle()
        assertEquals(listOf(false, Player.REPEAT_MODE_OFF), player.commands.takeLast(2))
        player.signal(Player.EVENT_REPEAT_MODE_CHANGED)
        shadowOf(looper).idle()
        assertEquals(3, changes.size)
        assertFalse(checkNotNull(modes.shuffles(media)))
        assertEquals(Repeat.OFF, modes.repeats(media))
    }

    @Test
    fun aRefusedOrLostConnectionDoesNotInventModesOrNotifyTheWatcher() {
        advertise(shuffle or repeat)
        val token = media3Token()
        val cannotRead = IllegalStateException("The player's session is gone")
        val refused = SessionModes(app, throughMedia3(app, tokenFor = { Futures.immediateFailedFuture(cannotRead) }, connectTo = { error("A refused token cannot be used") }))
        val lost = SessionModes(app, throughMedia3(app, tokenFor = { Futures.immediateFuture(token) }, connectTo = { Futures.immediateFailedFuture<Player>(cannotRead) }))
        val cannotStart = SessionModes(app, throughMedia3(app, tokenFor = { Futures.immediateFuture(token) }, connectTo = { throw cannotRead }))
        for (modes in listOf(refused, lost, cannotStart)) {
            val unwatch = modes.watch(media, Handler(looper)) { error("No modes were reported") }
            modes.repeat(media, Repeat.ONE)
            shadowOf(looper).idle()
            assertNull(modes.shuffles(media))
            assertNull(modes.repeats(media))
            unwatch()
        }
    }

    @Test
    fun aLateConnectionIsReleasedWithoutChangingThePlayerNowWatched() {
        advertise(shuffle or repeat)
        val token = media3Token()
        val first = SettableFuture.create<Player>()
        val current = ModesPlayer()
        val connections = ArrayDeque(listOf(first, Futures.immediateFuture(current.player)))
        val connect = throughMedia3(app, tokenFor = { Futures.immediateFuture(token) }, connectTo = { connections.removeFirst() })
        val changes = mutableListOf<Repeat?>()
        SessionModes(app, connect).use { modes ->
            assertNull(modes.shuffles(media))
            shadowOf(looper).idle()
            // Android unlists the session and lists it again before Media3 answers.
            modes.retain(emptySet())
            modes.watch(media, Handler(looper)) { changes += it }
            shadowOf(looper).idle()
            assertEquals(listOf(Repeat.OFF), changes)

            val late = ModesPlayer()
            first.set(late.player)
            shadowOf(looper).idle()
            assertTrue(late.released)
            assertFalse(current.released)
            assertEquals(listOf(Repeat.OFF), changes)
            modes.shuffle(media, on = true)
            shadowOf(looper).idle()
            assertEquals(listOf(true), current.commands)
            assertTrue(late.commands.isEmpty())
        }
        shadowOf(looper).idle()
        assertTrue(current.released)
    }

    @Test
    fun connectsToAMedia3SessionToReadItsModes() {
        advertise(shuffle or repeat)
        val player = object : SimpleBasePlayer(looper) {
            override fun getState() = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setShuffleModeEnabled(true)
                .setRepeatMode(Player.REPEAT_MODE_ONE)
                .build()

            override fun handleRelease() = Futures.immediateVoidFuture()
        }
        val other = Media3Session.Builder(app, player).build()
        try {
            val modes = SessionModes(app, throughMedia3(app, tokenFor = { Futures.immediateFuture(other.token) }))
            assertNull(modes.shuffles(media))
            shadowOf(looper).idle()

            assertEquals(true, modes.shuffles(media))
            assertEquals(Repeat.ONE, modes.repeats(media))
        } finally {
            other.release()
            player.release()
            shadowOf(looper).idle()
        }
    }

    /** The music app behind Media3. It can report changes after receiving commands. */
    private class ModesPlayer {
        private var shuffles = false
        private var repeats = Player.REPEAT_MODE_OFF
        private val listeners = mutableListOf<Player.Listener>()
        val commands = mutableListOf<Any>()
        var released = false
            private set

        val player: Player = Player::class.java.let { type ->
            val proxy = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                when (method.name) {
                    "addListener" -> {
                        listeners += Player.Listener::class.java.cast(args[0])
                        null
                    }
                    "removeListener" -> {
                        listeners -= Player.Listener::class.java.cast(args[0])
                        null
                    }
                    "release" -> {
                        released = true
                        null
                    }
                    "getShuffleModeEnabled" -> shuffles
                    "getRepeatMode" -> repeats
                    "setShuffleModeEnabled" -> {
                        shuffles = args[0] as Boolean
                        commands += shuffles
                        null
                    }
                    "setRepeatMode" -> {
                        repeats = args[0] as Int
                        commands += repeats
                        null
                    }
                    else -> error("Unexpected player call ${method.name}")
                }
            }
            checkNotNull(type.cast(proxy))
        }

        fun signal(event: Int) {
            val events = Player.Events(FlagSet.Builder().add(event).build())
            listeners.forEach { it.onEvents(player, events) }
        }
    }
}

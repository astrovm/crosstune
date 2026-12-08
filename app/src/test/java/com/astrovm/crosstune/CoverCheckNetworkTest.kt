package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.io.path.createTempDirectory

/** Robolectric can't look a host up on a network, so a network here says where each host is. */
@Implements(android.net.Network::class)
class ShadowNetworkNames : ShadowNetwork() {
    @Implementation
    fun getAllByName(host: String): Array<InetAddress> = arrayOf(InetAddress.getByAddress(host, byteArrayOf(10, 0, 0, 7)))
}

/** An ask about an old cover is held to the network it was allowed on: its sockets and the lookup of the host. */
@RunWith(RobolectricTestRunner::class)
class CoverCheckNetworkTest {
    private val cover = FakeSpotify.png()

    @Test
    @Config(shadows = [ShadowNetworkNames::class])
    fun theHostIsLookedUpOnTheNetworkTheAskIsHeldTo() {
        val network = ShadowNetwork.newInstance(7)
        val own = ArtworkLoader(OkHttpClient(), Dispatchers.Unconfined).checkClient(network)

        assertEquals(listOf(InetAddress.getByAddress("covers.example", byteArrayOf(10, 0, 0, 7))), own.dns.lookup("covers.example"))
    }

    @Test
    fun theAskIsMadeOverTheNetworksOwnSockets() = runBlocking {
        val sockets = AtomicInteger()
        val wifi = ShadowNetwork.newInstance(1)
        Shadow.extract<ShadowNetwork>(wifi).setSocketFactory(object : SocketFactory() {
            private val system = getDefault()
            private fun counted(socket: Socket) = socket.also { sockets.incrementAndGet() }
            override fun createSocket(): Socket = counted(system.createSocket())
            override fun createSocket(host: String?, port: Int): Socket = counted(system.createSocket(host, port))
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = counted(system.createSocket(host, port, local, localPort))
            override fun createSocket(host: InetAddress?, port: Int): Socket = counted(system.createSocket(host, port))
            override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket = counted(system.createSocket(host, port, local, localPort))
        })
        LocalServer { _, _ -> LocalServer.reply(cover) }.use { server ->
            val url = "${server.origin}/cover.jpg"
            val dir = createTempDirectory("artwork").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            fun loader() = ArtworkLoader(OkHttpClient(), Dispatchers.Unconfined, cacheDir = dir, checks = CoverChecks(scope, { wifi }) { })
            // Downloaded for the first time with the app's own client: not an ask.
            loader().load(url)
            assertEquals(0, sockets.get())
            File(dir, File(dir.list().orEmpty().first { it.length == 64 }).name).setLastModified(System.currentTimeMillis() - COVER_MAX_AGE_MS)
            val asking = loader()
            asking.load(url)
            asking.checksDone()
            // The ask went out on the network's sockets, and no others.
            assertEquals(2, server.requests.size)
            assertEquals(1, sockets.get())
            dir.deleteRecursively()
        }
        Unit
    }
}

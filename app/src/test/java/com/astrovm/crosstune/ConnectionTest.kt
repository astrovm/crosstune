package com.astrovm.crosstune

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class ConnectionTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    private fun capabilities(vararg capabilities: Int): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { made -> capabilities.forEach { shadowOf(made).addCapability(it) } }

    @Test
    fun onlineWhileTheNetworkUsedIsMeantToReachTheInternet() {
        val network = checkNotNull(connectivity.activeNetwork)
        val seen = mutableListOf<Boolean>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).online().collect { seen += it } }
        fun changed(to: NetworkCapabilities) = shadowOf(connectivity).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(network, to) }

        // With a network, nothing's said until Android says what it is. One that only reaches nearby
        // devices, e.g. a camera's own Wi-Fi, isn't the internet.
        assertEquals(emptyList<Boolean>(), seen)
        changed(capabilities())
        // Online once it is, though Android hasn't checked it yet, and saying it again changes nothing.
        changed(capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        changed(capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        val next = ReflectionHelpers.callConstructor(Network::class.java, ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 987))
        shadowOf(connectivity).networkCallbacks.single().onCapabilitiesChanged(next, capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        // Gone, e.g. in airplane mode, it's offline.
        shadowOf(connectivity).networkCallbacks.toList().forEach { it.onLost(next) }
        assertEquals(listOf(false, true, false), seen)

        // No longer watched, Android isn't asked to say.
        watching.cancel()
        assertTrue(shadowOf(connectivity).networkCallbacks.isEmpty())
    }

    @Test
    fun theNetworkInUseCostsNoDataOnlyWhenThereIsOneAndAndroidSaysItIsNotMetered() {
        // Wi-Fi costs none.
        app.useNetwork(NETWORK_WIFI)
        assertNotNull(app.unmeteredNetwork())
        // Mobile data does.
        app.useNetwork(NETWORK_MOBILE)
        assertNull(app.unmeteredNetwork())
        // With none in use, Android says it's metered, though Robolectric's own answer is not.
        app.useNetwork(null)
        assertNull(app.unmeteredNetwork())
    }

    @Test
    fun theNetworkIsAskedWhatItselfCostsAndNotWhatTheOneInUseNowDoes() {
        // Wi-Fi in use, as Android's own word on "the active network" has it, but this network says it's metered:
        // the phone moved from one to the other between the two questions, and it's the network that's bound.
        app.useNetwork(NETWORK_WIFI)
        val network = checkNotNull(connectivity.activeNetwork) { "Expected an active network" }
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities())
        assertNull(app.unmeteredNetwork())
        // And the other way round: the one in use costs data, but this network doesn't.
        app.useNetwork(NETWORK_MOBILE)
        val mobile = checkNotNull(connectivity.activeNetwork) { "Expected an active network" }
        shadowOf(connectivity).setNetworkCapabilities(mobile, capabilities(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertEquals(mobile, app.unmeteredNetwork())
        // With no word from the network at all, it's taken to cost data.
        shadowOf(connectivity).setNetworkCapabilities(mobile, null)
        assertNull(app.unmeteredNetwork())
    }

    @Test
    fun theBigDownloadsMayStartOnlyOnANetworkThatCostsNoData() {
        app.useNetwork(NETWORK_WIFI)
        assertTrue(app.onUnmeteredNetwork())
        app.useNetwork(NETWORK_MOBILE)
        assertFalse(app.onUnmeteredNetwork())
        app.useNetwork(null)
        assertFalse(app.onUnmeteredNetwork())
    }

    @Test
    fun unmeteredWhileTheInternetCostsNoData() {
        val network = checkNotNull(connectivity.activeNetwork)
        val seen = mutableListOf<Boolean>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).unmetered().collect { seen += it } }
        fun changed(to: NetworkCapabilities) = shadowOf(connectivity).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(network, to) }
        // Mobile data costs; Wi-Fi doesn't, but only once it reaches the internet.
        changed(capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        changed(capabilities(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        changed(capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertEquals(listOf(false, true), seen)
        watching.cancel()
    }

    @Test
    fun eachNewUnmeteredDefaultNetworkIsReportedOnce() {
        val first = checkNotNull(connectivity.activeNetwork)
        val second = ReflectionHelpers.callConstructor(Network::class.java, ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 987))
        val free = capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val seen = mutableListOf<Boolean>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).unmetered().collect { seen += it } }
        val callback = shadowOf(connectivity).networkCallbacks.single()
        callback.onCapabilitiesChanged(first, free)
        callback.onCapabilitiesChanged(first, free)
        callback.onCapabilitiesChanged(second, free)
        callback.onCapabilitiesChanged(second, free)
        assertEquals(listOf(true, true), seen)
        // A late loss of the old default cannot take the new one away.
        callback.onLost(first)
        assertEquals(listOf(true, true), seen)
        callback.onCapabilitiesChanged(second, capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        callback.onCapabilitiesChanged(second, capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        callback.onCapabilitiesChanged(first, capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        callback.onCapabilitiesChanged(first, free)
        callback.onLost(first)
        callback.onLost(first)
        assertEquals(listOf(true, true, false, true, false), seen)
        watching.cancel()
    }

    @Test
    fun withNoNetworkAtAllItsOfflineFromTheStart() {
        shadowOf(connectivity).setDefaultNetworkActive(false)
        shadowOf(connectivity).setActiveNetworkInfo(null)
        val seen = mutableListOf<Boolean>()
        CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).online().collect { seen += it } }.cancel()
        assertEquals(listOf(false), seen)
        val free = mutableListOf<Boolean>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { AndroidConnection(app).unmetered().collect { free += it } }
        val network = ReflectionHelpers.callConstructor(Network::class.java, ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 987))
        shadowOf(connectivity).networkCallbacks.single().onLost(network)
        assertEquals(listOf(false), free)
        watching.cancel()
    }
}

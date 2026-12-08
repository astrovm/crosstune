package com.astrovm.crosstune

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** What Robolectric says the phone is on: `ConnectivityManager.TYPE_MOBILE` costs data, `TYPE_WIFI` doesn't. */
internal const val NETWORK_MOBILE = 0
internal const val NETWORK_WIFI = 1

/**
 * Puts the phone on a network of [type], or on none with null. Robolectric takes the network as a `NetworkInfo`,
 * which Android has deprecated, so it's reached by its name rather than named in code the build holds to no warnings.
 */
internal fun Context.useNetwork(type: Int?) {
    val infoClass = Class.forName("android.net.NetworkInfo")
    val info = type?.let {
        fun <T> constant(inner: String, name: String): Pair<Class<*>, Any> {
            val enum = Class.forName("android.net.NetworkInfo$$inner")
            return enum to checkNotNull(enum.enumConstants) { "Expected an enum" }.first { value -> (value as Enum<*>).name == name }
        }
        val (detailedClass, connected) = constant<Any>("DetailedState", "CONNECTED")
        val (stateClass, state) = constant<Any>("State", "CONNECTED")
        ReflectionHelpers.callStaticMethod<Any>(
            ShadowNetworkInfo::class.java, "newInstance",
            ClassParameter.from(detailedClass, connected),
            ClassParameter.from(Int::class.javaPrimitiveType, it),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(stateClass, state)
        )
    }
    val connectivity = getSystemService(ConnectivityManager::class.java)
    ReflectionHelpers.callInstanceMethod<Any>(shadowOf(connectivity), "setActiveNetworkInfo", ClassParameter.from(infoClass, info))
    // What Android says of the network itself: Wi-Fi costs no data, mobile data does, and with none there's nothing to say.
    connectivity.activeNetwork?.let { network ->
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (type == NETWORK_WIFI) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(connectivity).setNetworkCapabilities(network, capabilities)
    }
}

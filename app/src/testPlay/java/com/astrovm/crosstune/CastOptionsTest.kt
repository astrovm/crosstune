package com.astrovm.crosstune

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CastOptionsTest {
    @Test
    fun thePlaceholderStartsNeitherDiscoveryNorAReceiver() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertSame(NoCast, platformCastSender(context, "00000000"))
        assertSame(NoCast, platformCastReceiver(context, "00000000"))
        assertTrue(platformCastSender(context, "A1B2C3D4") is GoogleCastSender)
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        assertSame(NoCast, platformCastSender(context, "A1B2C3D4"))
        assertTrue(platformCastReceiver(context, "A1B2C3D4") is GoogleCastReceiver)
        assertEquals(BuildConfig.CAST_APP_ID == "00000000", platformCastReceiver(context) === NoCast)
    }

    @Test
    fun theAppOwnsThePlayerAndDisconnectingLeavesTheTvPlaying() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = GoogleCastOptions()
        // Google accepts null and an empty list equally: neither adds a session provider.
        assertTrue(provider.getAdditionalSessionProviders(context).orEmpty().isEmpty())
        val options = provider.getCastOptions(context)
        assertEquals(BuildConfig.CAST_APP_ID, options.receiverApplicationId)
        assertFalse(options.stopReceiverApplicationWhenEndingSession)
        val media = requireNotNull(options.castMediaOptions)
        assertFalse(media.mediaSessionEnabled)
        assertNull(media.notificationOptions)
        assertEquals(listOf(CAST_NAMESPACE), GoogleCastReceiverOptions().getOptions(context).customNamespaces)
    }
}

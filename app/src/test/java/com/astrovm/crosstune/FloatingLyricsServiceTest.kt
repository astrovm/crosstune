package com.astrovm.crosstune

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAppOpsManager
import org.robolectric.shadows.ShadowSettings
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class FloatingLyricsServiceTest {
    private fun checkStartup(microphone: Boolean, type: Int) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Before Android 13, a receiver kept to the app is guarded by the app's own permission, which AndroidX declares in
        // the manifest and a phone gives the app as it's installed. Robolectric doesn't, so it's given here as on a phone.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        if (microphone) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        else shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val running = Robolectric.buildService(FloatingLyricsService::class.java).create()
        val service = running.get()
        // It watches whether it may still show over other apps, and lets go of that once it's gone.
        assertEquals(1, overlayWatchers().size)
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertEquals(type, service.foregroundServiceType)
            val notification = checkNotNull(shadowOf(service).lastForegroundNotification)
            val channel = service.getSystemService(NotificationManager::class.java).getNotificationChannel(notification.channelId)
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            assertTrue(service.savedStateRegistry.isRestored)
            val close = checkNotNull(notification.actions.single().actionIntent)
            assertEquals(FloatingLyricsService.ACTION_CLOSE, shadowOf(close).savedIntent.action)
        } finally {
            running.destroy()
        }
        assertEquals(Lifecycle.State.DESTROYED, service.lifecycle.currentState)
        assertTrue(overlayWatchers().isEmpty())
    }

    /** What watches app ops, as Robolectric keeps them: only this service does. */
    private fun overlayWatchers(): Map<*, *> = ReflectionHelpers.getStaticField(ShadowAppOpsManager::class.java, "appOpListeners")

    @Test
    @Config(sdk = [29])
    fun android10StartsTheFloatingServiceWithoutAMicrophoneType() = checkStartup(microphone = true, type = 0)

    @Test
    @Config(sdk = [30])
    fun android11LetsAnAllowedMicrophoneKeepListening() = checkStartup(microphone = true, type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

    @Test
    @Config(sdk = [34])
    fun android14WithoutMicrophoneAccessStillLetsTheWordsFloat() = checkStartup(microphone = false, type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

    @Test
    @Config(sdk = [34])
    fun android14AllowsBothFloatingAndListeningWhenTheMicrophoneIsAllowed() =
        checkStartup(microphone = true, type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

    @Test
    fun theFloatingWordsSettleOnceMeasured() {
        ShadowSettings.setCanDrawOverlays(true)
        FloatingLyricsService.host = object : FloatingHost {
            override val state = UiState()
            override val dark = false
            override val actions = ScreenActions()
            override fun toggleListening() = Unit
            override fun playPause() = Unit
            override fun update(options: FloatingOptions, save: Boolean) = Unit
            override fun closed() = Unit
        }
        val running = Robolectric.buildService(FloatingLyricsService::class.java).create()
        try {
            running.startSettled()
        } finally {
            running.destroy()
            FloatingLyricsService.host = null
        }
    }
}

/**
 * Starts the floating words as Android does, then lets the main thread finish what that posted, in a bounded number of steps.
 * Not through the controller, which waits for the main thread to have nothing left to do: a window moved again from every measure
 * would be laid out for ever, and the test would wait until it timed out. It settles in far fewer steps.
 */
internal fun ServiceController<FloatingLyricsService>.startSettled(started: Intent? = intent, startId: Int = 1): ServiceController<FloatingLyricsService> {
    get().onStartCommand(started, 0, startId)
    mainThreadSettles()
    return this
}

/** Runs what the main thread has left to do now, failing fast rather than waiting for ever on work that keeps posting more. */
internal fun mainThreadSettles() {
    val looper = shadowOf(Looper.getMainLooper())
    var steps = 0
    while (!looper.isIdle && steps < 100) {
        looper.runOneTask()
        steps++
    }
    assertTrue("The main thread still had work after $steps steps", looper.isIdle)
}

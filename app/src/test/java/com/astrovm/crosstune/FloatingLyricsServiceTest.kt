package com.astrovm.crosstune

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.Service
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAppOpsManager
import org.robolectric.shadows.ShadowSettings
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class FloatingLyricsServiceTest {
    private fun checkStartup(microphone: Boolean, type: Int) {
        val app = ApplicationProvider.getApplicationContext<Application>()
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
            // Not through the controller, which waits for the main thread to have nothing left to do.
            running.get().onStartCommand(null, 0, 1)
            val looper = shadowOf(Looper.getMainLooper())
            // Moved again from every measure, the window would be laid out for ever: it settles in far fewer steps.
            var steps = 0
            while (!looper.isIdle && steps < 100) {
                looper.runOneTask()
                steps++
            }
            assertTrue(looper.isIdle)
        } finally {
            running.destroy()
            FloatingLyricsService.host = null
        }
    }
}

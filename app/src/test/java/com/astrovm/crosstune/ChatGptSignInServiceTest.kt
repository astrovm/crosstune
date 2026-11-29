package com.astrovm.crosstune

import android.app.NotificationManager
import android.app.Service
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ChatGptSignInServiceTest {

    private fun signingIn(expectedType: Int) {
        val controller = Robolectric.buildService(ChatGptSignInService::class.java).create()
        val service = controller.get()
        try {
            // A service that Android stops is not started again without a new sign-in.
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
            assertEquals(expectedType, service.foregroundServiceType)
            // Kept running in the foreground, saying why, quietly.
            val notification = shadowOf(service).lastForegroundNotification
            val context = ApplicationProvider.getApplicationContext<android.app.Application>()
            assertEquals(context.getString(R.string.chatgpt_signing_in_notification), shadowOf(notification).contentTitle)
            val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(notification.channelId)
            assertEquals(context.getString(R.string.chatgpt_channel), channel.name)
            assertEquals(null, service.onBind(null))

            // Out of time, it goes.
            service.onTimeout(1)
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(sdk = [34])
    fun itKeepsCrosstuneRunningWhileSigningInForAsLongAsAndroidAllows() =
        signingIn(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)

    @Test
    @Config(sdk = [33])
    fun beforeAndroid14ItsAnyForegroundService() = signingIn(0)
}

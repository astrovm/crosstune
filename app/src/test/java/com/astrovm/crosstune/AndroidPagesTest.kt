package com.astrovm.crosstune

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.provider.Settings
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Where Crosstune sends the user in Android's settings, on phones that lack some of the pages. */
@RunWith(RobolectricTestRunner::class)
class AndroidPagesTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val controller = Robolectric.buildActivity(Activity::class.java).create()
    private val activity = controller.get()

    @After
    fun closeActivity() = controller.close()

    private fun opens(action: String) {
        val page = ComponentName("com.android.settings", action)
        shadowOf(app.packageManager).addActivityIfNotPresent(page)
        shadowOf(app.packageManager).addIntentFilterForActivity(page, IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT) })
    }

    @Test
    fun aTvWithoutAListOfAppsLetsTheUserAllowItInAndroidsNotificationAccess() {
        shadowOf(app).checkActivities(true)
        opens(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        activity.openNotificationAccess(tv = true)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aSecondStartThePhoneRefusesLeavesTheFirst() {
        val starts = mutableListOf<Intent>()
        val refusing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) = throw SecurityException("Background activity start not allowed")
        }
        val screen = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                starts += intent
            }
            override fun getApplicationContext(): Context = refusing
        }
        val search = Intent(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        screen.startTwice(search)
        // The second start, from behind, is refused, which leaves the first as what there is.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SECOND_START_MS))
        assertEquals(listOf(search), starts)
    }

    @Test
    fun aPageNoAppOpensIsNotOpened() {
        shadowOf(app).checkActivities(true)
        activity.openNotificationAccess(tv = true)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    @Config(sdk = [30])
    fun android11OpensCrosstunesOwnNotificationAccess() {
        activity.openNotificationAccess(tv = false)

        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, intent.action)
        assertEquals(
            ComponentName(activity, NowPlayingListener::class.java).flattenToString(),
            intent.getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME)
        )
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    @Config(sdk = [31])
    fun android12OpensTheChosenAppsLinkSettingsDirectly() {
        activity.openLinkSettingsOf("example.music")

        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, intent.action)
        assertEquals("package:example.music".toUri(), intent.data)
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}

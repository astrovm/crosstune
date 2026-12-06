package com.astrovm.crosstune

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAppWidgetManager

/**
 * The Recent widget on a home screen, drawn as Glance draws one, through WorkManager. Its own class, as Compose's test
 * rule holds back what Glance draws.
 */
@RunWith(RobolectricTestRunner::class)
class RecentWidgetTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private val widgets = AppWidgetManager.getInstance(app)
    private var controller: ActivityController<MainActivity>? = null

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        MainActivity.httpClientFactory = { fake.client() }
        prefs().edit().clear().putBoolean("setup_complete", true).commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        // Glance learns once which widgets there are and keeps it for the tests after, as an earlier one may have, with
        // none placed: here as it would be then, whichever runs first.
        runBlocking { CrosstuneWidget.updateAllWidgets(app) }
        val provider = ComponentName(app, CrosstuneWidgetReceiver::class.java)
        shadowOf(widgets).addInstalledProvider(AppWidgetProviderInfo().apply { this.provider = provider })
        shadowOf(widgets).bindAppWidgetId(WIDGET_ID, provider)
        // Placed as a launcher places one, with the broadcast that tells Glance whose widget it is, which it draws.
        app.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(WIDGET_ID)))
        val until = System.currentTimeMillis() + TIMEOUT_MS
        while (sessions().isEmpty() && System.currentTimeMillis() < until) {
            passes(STEP_MS)
        }
        assertTrue("Glance knows the widget once placed", sessions().isNotEmpty())
    }

    /**
     * Lets [ms] go by on the main thread's clock too, with the real time that Glance's own threads take: the main
     * thread runs only what's due by its clock, which stands still unless a test moves it.
     */
    private fun passes(ms: Long) {
        Thread.sleep(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    }

    private fun sessions() = WorkManager.getInstance(app).getWorkInfosByTag("androidx.glance.session.SessionWorker").get()

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        WorkManager.getInstance(app).cancelAllWork()
        MainActivity.httpClientFactory = ::httpClient
    }

    /**
     * What the widget was last drawn with. Robolectric keeps it but doesn't say, and Glance's list of songs is drawn by
     * an adapter a test can't read, so each drawing is told by the views it hands the launcher.
     */
    private fun drawing(): RemoteViews? {
        val infos = ShadowAppWidgetManager::class.java.getDeclaredField("widgetInfos").apply { isAccessible = true }.get(shadowOf(widgets))
        val info = (infos as Map<*, *>)[WIDGET_ID] ?: return null
        return info.javaClass.getDeclaredField("lastRemoteViews").apply { isAccessible = true }.get(info) as RemoteViews?
    }

    /** What the widget is drawn with once it's been the same for a while: Glance draws on threads of its own. */
    private fun drawnUntil(done: (RemoteViews?) -> Boolean): RemoteViews? {
        val until = System.currentTimeMillis() + TIMEOUT_MS
        var last = drawing()
        var since = System.currentTimeMillis()
        while (System.currentTimeMillis() < until) {
            passes(STEP_MS)
            val now = drawing()
            if (now !== last) since = System.currentTimeMillis()
            last = now
            if (done(now) && System.currentTimeMillis() - since >= STILL_MS) break
        }
        return last
    }

    @Test
    fun itsDrawnAgainOnceSpotifysWordsComeOff() {
        val name = MusicMetadata("Technologic", "Daft Punk • Recommended for you")
        val song = MusicLinks.recognizedSong(name).url
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(null, ItemType.TRACK, song, song), name.copy(playedBy = MusicService.SPOTIFY.packageName)))
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        // Drawn once placed, and as the app opens, then left as it is.
        val first = drawnUntil { it != null }
        assertNotNull("drawn", first)
        RecommendedWords(prefs()).run {
            seen("Recommended for you", "Justice")
            seen("Recommended for you", "Kavinsky")
        }
        assertNotSame("drawn again once the words come off", first, drawnUntil { it !== first })
    }

    private companion object {
        const val WIDGET_ID = 7
        const val TIMEOUT_MS = 10_000L
        const val STILL_MS = 1_000L
        const val STEP_MS = 50L
    }
}

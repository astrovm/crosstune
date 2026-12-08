package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/** What draws the widgets when the app finds a cover changed: as MainActivity sets it up, not the pieces alone. */
@RunWith(RobolectricTestRunner::class)
class AppWidgetRedrawsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val shipped = MainActivity.widgetsUpdater

    @After
    fun backToWhatShips() {
        MainActivity.widgetsUpdater = shipped
        scope.cancel()
    }

    @Test
    fun onlyACoverRecentShowsDrawsTheWidgetsAndNotBeforeTheWaitAfterTheLastOneIsOver() = runBlocking {
        val shown = "https://img.example/recent.jpg"
        HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
            .add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Track", "Band", artworkUrl = shown)))
        val drawn = AtomicInteger()
        MainActivity.widgetsUpdater = { drawn.incrementAndGet() }
        val redraws = MainActivity.widgetRedraws(app, scope)

        // A cover of a playlist, which no widget shows, draws nothing, however long it's waited.
        redraws.changed("https://img.example/playlist.jpg")
        delay(2_500)
        assertEquals(0, drawn.get())

        // One of Recent's draws them, a couple of seconds on, so a few found changed in a row draw them once.
        val start = System.nanoTime()
        redraws.changed(shown)
        redraws.changed(shown)
        withTimeout(10_000) { while (drawn.get() == 0) delay(20) }
        assertTrue("drawn after ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start >= 1_900_000_000L)
        delay(500)
        assertEquals(1, drawn.get())
    }
}

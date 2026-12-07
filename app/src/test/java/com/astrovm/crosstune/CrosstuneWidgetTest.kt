package com.astrovm.crosstune

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import kotlin.time.Duration.Companion.seconds
import androidx.glance.testing.unit.hasAnyDescendant
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.text.Text
import androidx.glance.unit.ResourceColorProvider
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.LightColorScheme
import com.astrovm.crosstune.ui.theme.Palette
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class CrosstuneWidgetTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val song = WidgetSong("Song", "Artist, Spotify", "https://open.spotify.com/track/1", null)
    private val paste = Intent(MainActivity.ACTION_PASTE_FROM_CLIPBOARD).setClassName(app, MainActivity.PASTE_ALIAS)
    private val withCover = song.copy(title = "Covered", subtitle = "Band, Deezer", url = "https://open.spotify.com/track/2", cover = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))

    @Before
    fun clearHistory() {
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun widget(size: DpSize, songs: List<WidgetSong>, block: GlanceAppWidgetUnitTest.() -> Unit) =
        runGlanceAppWidgetUnitTest(timeout = WIDGET_TIMEOUT) {
            setContext(app)
            setAppWidgetSize(size)
            provideComposable { WidgetContent(songs) }
            block()
        }

    @Test
    fun recognizedSongWidgetUsesArtistWithoutASourceService() {
        val url = "https://www.google.com/search?q=A%20Song%20by%20Example%20Band"
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        HistoryStore(preferences).add(HistoryEntry(MusicLink(null, ItemType.TRACK, url, url), MusicMetadata("A Song", "Example Band")))
        val loaded = runBlocking { CrosstuneWidget.widgetSongs(app).first() }
        assertEquals("A Song", loaded.title)
        assertEquals("Example Band", loaded.subtitle)
        assertEquals(url, loaded.url)
    }

    @Test
    fun oneRowTallItsJustTheButtonForTheCopiedLink() = widget(CrosstuneWidget.PILL, listOf(song)) {
        onNode(hasText("Song")).assertDoesNotExist()
        onAllNodes(hasAnyDescendant(hasText(app.getString(R.string.shortcut_paste_short)))).assertAny(hasStartActivityClickAction(paste))
    }

    @Test
    fun wideItShowsRecentWithEachSongsActions() = widget(CrosstuneWidget.LIST, listOf(song, withCover)) {
        onNode(hasText(app.getString(R.string.app_name))).assertExists()
        onAllNodes(hasAnyDescendant(hasContentDescription(app.getString(R.string.shortcut_paste_long)))).assertAny(hasStartActivityClickAction(paste))
        onNode(hasText("Artist, Spotify")).assertExists()
        onNode(hasText("Covered")).assertExists()
        // ▶ opens the song in the user's app; tapping the rest of the row shows it in Crosstune.
        onAllNodes(hasAnyDescendant(hasContentDescription(app.getString(R.string.history_open, "Song"))))
            .assertAny(hasStartActivityClickAction(Intent(MainActivity.ACTION_OPEN_RECENT, song.url.toUri()).setClass(app, MainActivity::class.java)))
        onAllNodes(hasAnyDescendant(hasText("Song")))
            .assertAny(hasStartActivityClickAction(Intent(Intent.ACTION_VIEW, song.url.toUri()).setClass(app, MainActivity::class.java)))
    }

    @Test
    fun wideItNamesASongNearbyAndItsNameOpensTheApp() = widget(CrosstuneWidget.LIST, listOf(song)) {
        onAllNodes(hasAnyDescendant(hasContentDescription(app.getString(R.string.recognize_button)))).assertAny(hasStartActivityClickAction(Intent(app, RecognizeSongActivity::class.java)))
        // And names it and shows its words.
        onAllNodes(hasAnyDescendant(hasContentDescription(app.getString(R.string.widget_lyrics_label)))).assertAny(hasStartActivityClickAction(MainActivity.lyricsIntent(app)))
        onAllNodes(hasAnyDescendant(hasText(app.getString(R.string.app_name))))
            .assertAny(hasStartActivityClickAction(Intent(app, MainActivity::class.java)))
    }

    @Test
    fun wideItsButtonsComeInTheOrderTheAppHasThem() = widget(CrosstuneWidget.LIST, listOf(song)) {
        // Words, listen, paste, as beside the app's link field.
        val buttons = listOf(R.string.widget_lyrics_label, R.string.recognize_button, R.string.shortcut_paste_long).map { app.getString(it) }
        val shown = onAllNodes(buttons.map(::hasContentDescription).reduce { one, other -> one or other })
        buttons.forEachIndexed { index, button -> shown[index].assert(hasContentDescription(button)) }
        shown.assertCountEquals(buttons.size)
    }

    @Test
    fun twoColumnsWideTheSongsTakeTheWholeRow() = widget(CrosstuneWidget.NARROW_LIST, listOf(song)) {
        // Only the copied link's button fits beside the logo.
        onNode(hasContentDescription(app.getString(R.string.recognize_button))).assertDoesNotExist()
        onNode(hasText("Song")).assertExists()
        onNode(hasText(app.getString(R.string.app_name))).assertDoesNotExist()
        onNode(hasContentDescription(app.getString(R.string.history_open, "Song"))).assertDoesNotExist()
        onNode(hasContentDescription(app.getString(R.string.shortcut_paste_long))).assertExists()
    }

    @Test
    fun withoutRecentItSaysHowToStart() = widget(CrosstuneWidget.LIST, emptyList()) {
        onNode(hasText(app.getString(R.string.empty_hint))).assertExists()
    }

    @Test
    fun itFollowsTheWallpaperColorsByDefault() = runGlanceAppWidgetUnitTest(timeout = WIDGET_TIMEOUT) {
        setContext(app)
        provideComposable {
            CrosstuneWidget.WidgetTheme(CrosstuneWidget.widgetPalette(app)) {
                Text(if (GlanceTheme.colors.primary is ResourceColorProvider) "dynamic" else "own")
            }
        }
        onNode(hasText("dynamic")).assertExists()
    }

    @Test
    fun itWearsTheColorPickedInTheApp() = runGlanceAppWidgetUnitTest(timeout = WIDGET_TIMEOUT) {
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().putString(MainViewModel.KEY_PALETTE, "OCEAN").commit()
        setContext(app)
        provideComposable {
            CrosstuneWidget.WidgetTheme(CrosstuneWidget.widgetPalette(app)) {
                Text("${GlanceTheme.colors.primary.getColor(LocalContext.current).toArgb()}")
            }
        }
        onNode(hasText("${Palette.OCEAN.light.primary.toArgb()}")).assertExists()
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12ItUsesTheAppsOwnColors() = runGlanceAppWidgetUnitTest(timeout = WIDGET_TIMEOUT) {
        setContext(app)
        provideComposable {
            CrosstuneWidget.WidgetTheme(CrosstuneWidget.widgetPalette(app)) {
                Text("${GlanceTheme.colors.primary.getColor(LocalContext.current).toArgb()}")
            }
        }
        onNode(hasText("${LightColorScheme.primary.toArgb()}")).assertExists()
    }

    @Test
    fun recentComesFromTheAppsHistoryWithItsSavedCovers() = runBlocking {
        val cover = "https://example.com/cover.png"
        File(app.cacheDir, "artwork").apply { mkdirs() }.resolve(sha256(cover)).outputStream().use {
            Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val store = HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        store.add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.ALBUM, "2", "https://www.deezer.com/album/2"), MusicMetadata("Album", "", ItemType.ALBUM, artworkUrl = "not a link")))
        store.add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Track", "Band", artworkUrl = cover)))

        val songs = CrosstuneWidget.widgetSongs(app)

        assertEquals(listOf("Track", "Album"), songs.map { it.title })
        assertEquals("Band, Spotify", songs[0].subtitle)
        assertEquals("${app.getString(R.string.type_album)}, Deezer", songs[1].subtitle)
        assertEquals(CrosstuneWidget.COVER_PIXELS, checkNotNull(songs[0].cover) { "Expected songs[0].cover to be non-null" }.width)
        assertNull(songs[1].cover)
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetAlreadyDrawingShowsASongAddedToRecentSince() = runBlocking {
        val store = HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        store.add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("First", "Band")))
        val widget = DrawingWidget(this, CrosstuneWidget(), app, CrosstuneWidget.LIST)
        widget.next().let { assertTrue(it.toString(), "First" in it && "Second" !in it) }
        store.add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "2", "https://www.deezer.com/track/2"), MusicMetadata("Second", "Band")))
        CrosstuneWidget.updateRecent(app)
        widget.next().let { assertTrue(it.toString(), "Second" in it && "First" in it) }
        widget.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetAlreadyDrawingWearsAColorPickedSince() = runBlocking {
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "OCEAN").commit()
        val widget = DrawingWidget(this, Shows({ "" }), app, CrosstuneWidget.LIST)
        widget.next().let { assertTrue(it.toString(), "${Palette.OCEAN.light.primary.toArgb()}" in it) }
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "FOREST").commit()
        CrosstuneWidget.updateAllWidgets(app)
        widget.next().let { assertTrue(it.toString(), "${Palette.FOREST.light.primary.toArgb()}" in it) }
        widget.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetAlreadyDrawingReadsItsWordsAgain() = runBlocking {
        // As a label in a language picked since: read as it's drawn, not by what the widget loads.
        var words = "Before"
        val widget = DrawingWidget(this, Shows({ "Loaded" }) { words }, app, CrosstuneWidget.LIST)
        widget.next().let { assertTrue(it.toString(), "Before" in it && "Loaded" in it) }
        words = "After"
        CrosstuneWidget.updateAllWidgets(app)
        widget.next().let { assertTrue(it.toString(), "After" in it && "Loaded" in it) }
        widget.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aOneTapWidgetShowsItsButtonAndDrawsAgainAtAnUpdate() = runBlocking {
        for ((widget, label) in listOf(RecognizeWidget() to R.string.widget_recognize_label, LyricsWidget() to R.string.widget_lyrics_label)) {
            val drawing = DrawingWidget(this, widget, app, DpSize(80.dp, 90.dp))
            drawing.next().let { assertTrue(it.toString(), app.getString(label) in it) }
            CrosstuneWidget.updateAllWidgets(app)
            drawing.next().let { assertTrue(it.toString(), app.getString(label) in it) }
            drawing.stop()
        }
    }

    @Test
    @Config(sdk = [34])
    fun aOneTapWidgetAlreadyDrawingWearsAColorPickedSince() = runBlocking {
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "OCEAN").commit()
        val drawing = DrawingWidget(this, LyricsWidget(), app, DpSize(80.dp, 90.dp))
        // The button's round ground is the color's container.
        drawing.nextDrawn().let { assertTrue(it.toString(), Palette.OCEAN.light.container.toArgb() in it && Palette.FOREST.light.container.toArgb() !in it) }
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "FOREST").commit()
        CrosstuneWidget.updateAllWidgets(app)
        drawing.nextDrawn().let { assertTrue(it.toString(), Palette.FOREST.light.container.toArgb() in it) }
        drawing.stop()
    }

    @Test
    @Config(sdk = [34])
    fun whatAWidgetShowsIsReadOffTheThreadItDrawsOn() = runBlocking {
        // On a phone that's the main thread: Recent's covers read there would hold up Crosstune itself.
        val onItsThread = CopyOnWriteArrayList<Boolean>()
        val drawing = DrawingWidget(this, Shows({ onItsThread += DrawingWidget.onItsThread; "Loaded" }), app, CrosstuneWidget.LIST)
        drawing.next()
        CrosstuneWidget.updateRecent(app)
        drawing.next()
        drawing.stop()
        assertEquals(listOf(false, false), onItsThread)
    }

    @Test
    @Config(sdk = [34])
    fun anUpdateReadsBeforeItAsksGlanceToDraw() = runBlocking {
        // Glance ends a drawing 45 seconds in, whatever it's doing, and an update asked of a widget drawing adds no time,
        // so one read in the drawing, such as a cover's download, could be cut off and the song never show.
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        val finished = AtomicBoolean()
        val drawing = DrawingWidget(this, Shows({
            if (reads.incrementAndGet() == 2) {
                slow.await()
                finished.set(true)
            }
            "Loaded"
        }), app, CrosstuneWidget.LIST)
        drawing.next()
        val updating = launch(Dispatchers.Default) { CrosstuneWidget.updateRecent(app) }
        try {
            withTimeout(20.seconds) { while (reads.get() < 2) delay(10) }
            // Glance ends the drawing meanwhile; the update is still to come, and draws the widget again from the start.
            drawing.stop()
            assertFalse(updating.isCompleted)
        } finally {
            slow.countDown()
        }
        updating.join()
        assertTrue(finished.get())
    }

    @Test
    @Config(sdk = [34])
    fun aSlowUpdateNeverDrawsOverOneAfterIt() = runBlocking {
        // A song added, then its cover found: the first update may still be downloading what the second already has.
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        val drawing = DrawingWidget(this, Shows({
            when (reads.incrementAndGet()) {
                1 -> "Start"
                2 -> "Slow".also { slow.await() }
                else -> "Later"
            }
        }), app, CrosstuneWidget.LIST)
        drawing.next()
        val first = launch(Dispatchers.Default) { CrosstuneWidget.updateRecent(app) }
        try {
            withTimeout(20.seconds) { while (reads.get() < 2) delay(10) }
            // The second doesn't wait in line behind the slow one: it's drawn while the first is still reading.
            withTimeout(20.seconds) { CrosstuneWidget.updateRecent(app) }
        } finally {
            slow.countDown()
        }
        first.join()
        // Then something else to draw, so the last drawing shows what each update left.
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().putString(MainViewModel.KEY_PALETTE, "FOREST").commit()
        CrosstuneWidget.updateAllWidgets(app)
        val forest = "${Palette.FOREST.light.primary.toArgb()}"
        val drawn = mutableListOf(drawing.next())
        while (forest !in drawn.last()) drawn += drawing.next()
        assertTrue(drawn.toString(), "Later" in drawn.last() && drawn.none { "Slow" in it })
        drawing.stop()
    }

    @Test
    @Config(sdk = [34])
    fun anUpdateWhileAWidgetFirstReadsStays() = runBlocking {
        // The first reading began before the song was added; the update read after it, so it's the one that shows.
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        val drawing = DrawingWidget(this, Shows({ if (reads.incrementAndGet() == 1) "Before".also { slow.await() } else "Added" }), app, CrosstuneWidget.LIST)
        try {
            withTimeout(20.seconds) { while (reads.get() < 1) delay(10) }
            CrosstuneWidget.updateRecent(app)
            assertEquals(2, reads.get())
        } finally {
            slow.countDown()
        }
        drawing.next().let { assertTrue(it.toString(), "Added" in it && "Before" !in it) }
        drawing.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aColorPickedWhileAWidgetFirstReadsIsWornOnceItShows() = runBlocking {
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "OCEAN").commit()
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        val drawing = DrawingWidget(this, Shows({ reads.incrementAndGet(); slow.await(); "Loaded" }), app, CrosstuneWidget.LIST)
        try {
            withTimeout(20.seconds) { while (reads.get() < 1) delay(10) }
            preferences.edit().putString(MainViewModel.KEY_PALETTE, "FOREST").commit()
            CrosstuneWidget.updateAllWidgets(app)
        } finally {
            slow.countDown()
        }
        drawing.next().let { assertTrue(it.toString(), "Loaded" in it && "${Palette.FOREST.light.primary.toArgb()}" in it) }
        drawing.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aColorPickedWhileRecentIsReadAgainIsKept() = runBlocking {
        // Recent read with the old color, and shown after the new one was picked, still wears the new one.
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences.edit().putString(MainViewModel.KEY_PALETTE, "OCEAN").commit()
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        val drawing = DrawingWidget(this, Shows({ if (reads.incrementAndGet() == 1) "Start" else "Added".also { slow.await() } }), app, CrosstuneWidget.LIST)
        drawing.next()
        val rereading = launch(Dispatchers.Default) { CrosstuneWidget.updateRecent(app) }
        try {
            withTimeout(20.seconds) { while (reads.get() < 2) delay(10) }
            preferences.edit().putString(MainViewModel.KEY_PALETTE, "FOREST").commit()
            // The color doesn't wait for Recent: it's worn at once, on what the widget shows now.
            withTimeout(20.seconds) { CrosstuneWidget.updateAllWidgets(app) }
            drawing.until { "${Palette.FOREST.light.primary.toArgb()}" in it }.let { assertTrue(it.toString(), "Start" in it) }
        } finally {
            slow.countDown()
        }
        rereading.join()
        drawing.until { "Added" in it }.let { assertTrue(it.toString(), "${Palette.FOREST.light.primary.toArgb()}" in it) }
        drawing.stop()
    }

    @Test
    @Config(sdk = [34])
    fun anUpdateThatCantReadEndsThatDrawingNotTheOthersNorCrosstune() = runBlocking {
        // As when it can't read in the drawing itself: Glance then shows it couldn't draw the widget, and draws it again at the next update.
        val ended = CompletableDeferred<Throwable>()
        val reads = AtomicInteger()
        val broken = DrawingWidget(CoroutineScope(Job() + CoroutineExceptionHandler { _, wrong -> ended.complete(wrong) }), Shows({
            if (reads.getAndIncrement() == 1) error("Can't read") else "Start"
        }), app, CrosstuneWidget.LIST)
        val other = DrawingWidget(this, Shows({ "Other" }), app, CrosstuneWidget.LIST)
        broken.next()
        other.next()
        CrosstuneWidget.updateRecent(app)
        assertEquals("Can't read", withTimeout(20.seconds) { ended.await() }.message)
        other.next().let { assertTrue(it.toString(), "Other" in it) }
        other.stop()
        broken.stop()
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetPlacedButNotDrawingIsDrawnAgainAtAnUpdate() = runBlocking {
        // Glance draws one that isn't drawing in work it queues, from the start, so it reads all it shows afresh.
        // That work stays queued here: the main thread, which it draws on, waits on this test.
        val manager = shadowOf(AppWidgetManager.getInstance(app))
        val placed = listOf(CrosstuneWidgetReceiver::class.java, RecognizeWidgetReceiver::class.java, LyricsWidgetReceiver::class.java).mapIndexed { index, receiver ->
            val provider = ComponentName(app, receiver)
            manager.addInstalledProvider(AppWidgetProviderInfo().apply { this.provider = provider })
            manager.bindAppWidgetId(index + 1, provider)
            // As the launcher tells a widget placed, so Glance learns of it.
            app.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(index + 1)))
            index + 1
        }
        val work = try {
            WorkManager.getInstance(app)
        } catch (_: IllegalStateException) {
            WorkManager.initialize(app, Configuration.Builder().build())
            WorkManager.getInstance(app)
        }
        fun queued() = placed.filter { id -> work.getWorkInfosForUniqueWork("appWidget-$id").get().any { !it.state.isFinished } }
        suspend fun waitFor(ids: List<Int>) = withTimeout(20.seconds) {
            while (queued() != ids) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        try {
            waitFor(placed)
            work.cancelAllWork().result.get()
            waitFor(emptyList())
            CrosstuneWidget.updateAllWidgets(app)
            assertEquals(placed, queued())
            work.cancelAllWork().result.get()
            CrosstuneWidget.updateRecent(app)
            // Just the Recent widget: the one-tap ones don't show it.
            assertEquals(placed.take(1), queued())
        } finally {
            work.cancelAllWork().result.get()
            placed.forEach { manager.removeInstalledProvider(AppWidgetManager.getInstance(app).getAppWidgetInfo(it)) }
        }
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetNoLongerDrawingIsntReadAgain() = runBlocking {
        val reads = AtomicInteger()
        val shows = Shows({ "${reads.incrementAndGet()}" })
        val drawing = DrawingWidget(this, shows, app, CrosstuneWidget.LIST)
        drawing.next()
        drawing.stop()
        withTimeout(20.seconds) { shows.ended.await() }
        CrosstuneWidget.updateRecent(app)
        assertEquals(1, reads.get())
    }

    @Test
    @Config(sdk = [34])
    fun aWidgetThatDoesntShowRecentIsntReadAgainForIt() = runBlocking {
        val reads = AtomicInteger()
        val drawing = DrawingWidget(this, Shows({ "${reads.incrementAndGet()}" }, followsRecent = false), app, CrosstuneWidget.LIST)
        drawing.next()
        CrosstuneWidget.updateRecent(app)
        assertEquals(1, reads.get())
        drawing.stop()
    }

    @Test
    fun theWidgetDrawsForTheLauncher() = runBlocking {
        HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
            .add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Track", "Band")))
        assertNotNull(CrosstuneWidgetReceiver().glanceAppWidget.compose(app, size = CrosstuneWidget.LIST))
        assertTrue(CrosstuneWidgetReceiver().glanceAppWidget is CrosstuneWidget)
    }

    @Test
    fun theOneTapWidgetsAreJustAButtonThatRecognizesOrShowsTheLyrics() {
        for ((widget, label, intent) in listOf(
            Triple(RecognizeWidget(), R.string.widget_recognize_label, Intent(app, RecognizeSongActivity::class.java)),
            Triple(LyricsWidget(), R.string.widget_lyrics_label, MainActivity.lyricsIntent(app))
        )) {
            runGlanceAppWidgetUnitTest(timeout = WIDGET_TIMEOUT) {
                setContext(app)
                setAppWidgetSize(DpSize(80.dp, 90.dp))
                provideComposable { ActionContent(widget.icon, widget.label, widget.intent(app)) }
                onNode(hasContentDescription(app.getString(label))).assert(hasStartActivityClickAction(intent))
                // Even with room, no name under it: just the button.
                onNode(hasText(app.getString(label))).assertDoesNotExist()
            }
        }
    }

    @Test
    fun theOneTapWidgetsDrawForTheLauncherAndAllRedraw() = runBlocking {
        assertNotNull(RecognizeWidgetReceiver().glanceAppWidget.compose(app, size = DpSize(40.dp, 40.dp)))
        assertNotNull(LyricsWidgetReceiver().glanceAppWidget.compose(app, size = DpSize(40.dp, 40.dp)))
        // With none placed, there's nothing to redraw, and nothing goes wrong.
        CrosstuneWidget.updateAllWidgets(app)
    }

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** Glance gives up after 2 seconds, which a busy CI machine can take just to start. */
        val WIDGET_TIMEOUT = 10.seconds
    }

    @Test
    fun aSongWithNoCoverIsShownWithout() = runBlocking {
        val store = HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        store.add(HistoryEntry(MusicLink(MusicService.SPOTIFY, ItemType.TRACK, "1", "https://open.spotify.com/track/1"), MusicMetadata("Track", "Band")))

        val songs = CrosstuneWidget.widgetSongs(app)

        assertEquals(listOf("Track"), songs.map { it.title })
        assertNull(songs[0].cover)
    }
}

package com.astrovm.crosstune

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.runComposition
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class CrosstuneWidgetTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val song = WidgetSong("Song", "Artist, Spotify", "https://open.spotify.com/track/1", null)
    private val paste = Intent(MainActivity.ACTION_PASTE_FROM_CLIPBOARD).setClassName(app, MainActivity.PASTE_ALIAS)
    private val withCover = song.copy(title = "Covered", subtitle = "Band, Deezer", url = "https://open.spotify.com/track/2", cover = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))

    @get:Rule
    val composeRule = createComposeRule()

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
    fun aWidgetSessionThatReadItsSongsBeforeACoverChangedReadsThemAgain() = runBlocking {
        val first = HistoryEntry(MusicLink(null, ItemType.TRACK, "https://example.com/a", "https://example.com/a"), MusicMetadata("First", "Band"))
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        HistoryStore(preferences).add(first)
        // A session that read the songs when 3 covers had changed, as Glance doesn't start another while it runs.
        val changes = MutableStateFlow(3)
        val read = async(start = CoroutineStart.UNDISPATCHED) { CrosstuneWidget.songsFollowingCovers(app, 3, changes).first() }
        // Nothing's changed since, so nothing's read: the song added now is what the next read finds.
        HistoryStore(preferences).add(HistoryEntry(MusicLink(null, ItemType.TRACK, "https://example.com/b", "https://example.com/b"), MusicMetadata("Second", "Band")))
        changes.value = 4
        assertEquals(listOf("Second", "First"), withTimeout(WIDGET_TIMEOUT) { read.await() }.map { it.title })
    }

    @Test
    fun aCoverChangingCountsForTheSessionsRunningAndRedrawsTheRest() = runBlocking {
        val before = CrosstuneWidget.coverChanges.value
        CrosstuneWidget.updateAllWidgets(app)
        assertEquals(before + 1, CrosstuneWidget.coverChanges.value)
    }

    @Test
    fun theWidgetIsDrawnFromTheSongsItFinds() {
        fun drawn() = texts(runBlocking { CrosstuneWidget().compose(app, size = CrosstuneWidget.LIST) }.apply(app, android.widget.FrameLayout(app)))
        // Its name is in what's drawn: with the theme or the content missing, nothing would be.
        assertTrue(drawn().toString(), app.getString(R.string.app_name) in drawn())
        // With no songs it says so, and with one, in a list that isn't drawn here, it doesn't.
        assertTrue(drawn().toString(), app.getString(R.string.empty_hint) in drawn())
        val link = MusicLink(null, ItemType.TRACK, "https://example.com/a", "https://example.com/a")
        HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)).add(HistoryEntry(link, MusicMetadata("Drawn Song", "Band")))
        assertTrue(drawn().toString(), app.getString(R.string.empty_hint) !in drawn())
    }

    @OptIn(ExperimentalGlanceApi::class)
    @Test
    @Config(sdk = [34])
    fun aWidgetRunningDrawsTheSongsItReadsAgainOnceACoverChanged() = runBlocking {
        val preferences = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
        fun entry(title: String) = HistoryEntry(MusicLink(null, ItemType.TRACK, "https://example.com/$title", "https://example.com/$title"), MusicMetadata(title, "Band"))
        HistoryStore(preferences).add(entry("First"))
        val drawings = mutableListOf<List<String>>()
        // A session, as a launcher keeps one running: it draws, and draws again only for what it's told of.
        withTimeout(WIDGET_TIMEOUT) {
            CrosstuneWidget().runComposition(app, sizes = listOf(CrosstuneWidget.LIST)).take(2).collect { views ->
                drawings += texts(views.apply(app, android.widget.FrameLayout(app))) + rows(views)
                if (drawings.size == 1) {
                    // A cover changed, and the song that's newest now has the new one.
                    HistoryStore(preferences).add(entry("Second"))
                    CrosstuneWidget.updateAllWidgets(app)
                }
            }
        }
        assertTrue(drawings[0].toString(), "First" in drawings[0])
        assertFalse(drawings[0].toString(), "Second" in drawings[0])
        assertTrue(drawings[1].toString(), "Second" in drawings[1])
    }

    /**
     * What the rows of a list in [views] say. Robolectric doesn't hand them to the list view when it applies the views, so
     * they're read from what Glance set for it (from Android 12 a list's rows are in the views, not asked for).
     */
    private fun rows(views: android.widget.RemoteViews): List<String> =
        ReflectionHelpers.getField<List<Any>>(views, "mActions").filter { it.javaClass.simpleName == "SetRemoteCollectionItemListAdapterAction" }.flatMap { action ->
            val items = ReflectionHelpers.getField<android.widget.RemoteViews.RemoteCollectionItems>(action, "mItems")
            (0 until items.itemCount).flatMap { texts(items.getItemView(it).apply(app, android.widget.FrameLayout(app))) }
        }

    private fun texts(view: android.view.View): List<String> = when (view) {
        // A list's rows are made as it asks for them.
        is android.widget.AdapterView<*> -> (0 until (view.adapter?.count ?: 0)).flatMap { texts(view.adapter.getView(it, null, view)) }
        is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        is android.widget.TextView -> listOf(view.text.toString())
        else -> emptyList()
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

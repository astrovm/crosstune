package com.astrovm.crosstune

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.children
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest
import androidx.glance.appwidget.testing.unit.hasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import kotlin.time.Duration.Companion.seconds
import androidx.glance.testing.GlanceNodeMatcher
import androidx.glance.testing.unit.MappedNode
import androidx.glance.testing.unit.hasAnyDescendant
import androidx.glance.testing.unit.hasContentDescription
import androidx.glance.testing.unit.hasText
import androidx.glance.text.Text
import androidx.glance.unit.ResourceColorProvider
import androidx.test.core.app.ApplicationProvider
import com.astrovm.crosstune.ui.theme.LightColorScheme
import com.astrovm.crosstune.ui.theme.Palette
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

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

    /** A picture drawn in the widget, from [what], e.g. a drawable or a cover's bitmap, as Glance names it. */
    private fun drawn(what: String) = GlanceNodeMatcher<MappedNode>("draws $what") { node ->
        node.value.emittable.toString().let { it.startsWith("EmittableImage(") && what in it }
    }

    private fun drawn(@DrawableRes id: Int) = drawn("resId=$id")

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
        // The logo, in the app's two colors, marks it as Crosstune's.
        onAllNodes(hasStartActivityClickAction(paste) and hasAnyDescendant(drawn(R.drawable.ic_logo_note)) and hasAnyDescendant(drawn(R.drawable.ic_logo_arrow))).assertCountEquals(1)
    }

    @Test
    fun justTallAndWideEnoughItShowsRecentAndTheAppsName() = widget(DpSize(CrosstuneWidget.FULL_ROW_MIN_WIDTH, CrosstuneWidget.LIST_MIN_HEIGHT), listOf(song)) {
        onNode(hasText("Song")).assertExists()
        onNode(hasText(app.getString(R.string.app_name))).assertExists()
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
        // ▶ itself says what it opens, as what TalkBack reads for the button.
        onAllNodes(hasContentDescription(app.getString(R.string.history_open, "Song")) and
            hasStartActivityClickAction(Intent(MainActivity.ACTION_OPEN_RECENT, song.url.toUri()).setClass(app, MainActivity::class.java))).assertCountEquals(1)
        // Each song with its cover, or a note where it has none.
        onAllNodes(drawn("BitmapImageProvider")).assertCountEquals(1)
        onAllNodes(drawn(R.drawable.ic_music_note)).assertCountEquals(1)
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
    fun twoColumnsWideTheLogoIsWhatOpensTheApp() = widget(CrosstuneWidget.NARROW_LIST, listOf(song)) {
        onAllNodes(hasStartActivityClickAction(Intent(app, MainActivity::class.java)) and
            hasAnyDescendant(drawn(R.drawable.ic_logo_note)) and hasAnyDescendant(drawn(R.drawable.ic_logo_arrow))).assertCountEquals(1)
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
        val views = checkNotNull(CrosstuneWidgetReceiver().glanceAppWidget.compose(app, size = CrosstuneWidget.LIST))
        // In the app's colors, with its name over Recent.
        val launcher = views.apply(app, FrameLayout(app))
        assertTrue(launcher.descendants().filterIsInstance<TextView>().any { it.text.toString() == app.getString(R.string.app_name) })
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
        for ((receiver, label) in listOf(
            RecognizeWidgetReceiver() to R.string.widget_recognize_label,
            LyricsWidgetReceiver() to R.string.widget_lyrics_label
        )) {
            val views = receiver.glanceAppWidget.compose(app, size = DpSize(40.dp, 40.dp))
            val launcher = views.apply(app, FrameLayout(app))
            val described = launcher.descendants().single { it.contentDescription == app.getString(label) }
            assertTrue("The button has a visible icon", described.descendants().filterIsInstance<ImageView>().any { it.drawable != null })
        }
        // With none placed, there's nothing to redraw, and nothing goes wrong.
        CrosstuneWidget.updateAllWidgets(app)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) children.forEach { yieldAll(it.descendants()) }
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

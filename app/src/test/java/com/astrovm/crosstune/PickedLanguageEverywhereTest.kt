package com.astrovm.crosstune

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ShortcutManager
import android.service.quicksettings.Tile
import android.widget.RemoteViews
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.runComposition
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowSettings
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.compose
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import java.util.IdentityHashMap
import java.util.Collections
import java.lang.reflect.Modifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Below Android 13, Android knows nothing of the language picked in Crosstune, so each part that
 * shows words applies it itself: not just the main screen, but the floating guide, the services'
 * notices and floating words, and the widgets. On Android 8, with German picked on an English phone,
 * the guide floated over Android's settings in English.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class PickedLanguageEverywhereTest {

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val Context.language get() = resources.configuration.locales[0].language

    @Before
    fun pickGerman() {
        AppLanguage.set(Robolectric.buildActivity(Activity::class.java).setup().get(), "de")
        assertEquals("en", app.language)
    }

    @After
    fun forgetLanguage() {
        ShownTiles.reset()
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun theFloatingGuideIsInThePickedLanguage() {
        val guide = Robolectric.buildActivity(GuideActivity::class.java).create().get()
        assertEquals("de", guide.language)
    }

    @Test
    fun theServicesAreInThePickedLanguage() {
        // Attached, before it's started: what it draws and says from then on is in that language.
        assertEquals("de", Robolectric.buildService(FloatingLyricsService::class.java).get().language)
        assertEquals("de", Robolectric.buildService(CaptureService::class.java).get().language)
        Robolectric.buildService(ChatGptSignInService::class.java).create().startCommand(0, 1)
        val notice = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("Anmeldung mit ChatGPT läuft", shadowOf(notice).contentTitle)
    }

    @Test
    @Config(sdk = [36])
    fun fromAndroid13TheServicesAndTilesFollowALanguageChangedInAndroidsSettings() {
        val made = listOf(
            Robolectric.buildService(FloatingLyricsService::class.java).get(),
            Robolectric.buildService(CaptureService::class.java).get(),
            Robolectric.buildService(ChatGptSignInService::class.java).get(),
            Robolectric.buildService(ClipboardTileService::class.java).get(),
            Robolectric.buildService(LyricsTileService::class.java).get()
        )
        // Picked again in Android's settings, which Android applies to the app's own context.
        RuntimeEnvironment.setQualifiers("fr")
        made.forEach { assertEquals(it.javaClass.simpleName, "fr", it.language) }
    }

    @Test
    fun theWidgetsAreInThePickedLanguage() = runBlocking {
        val big = texts(CrosstuneWidgetReceiver().glanceAppWidget.compose(app, size = CrosstuneWidget.LIST).apply(app, FrameLayout(app)))
        assertTrue(big.toString(), "Tippe in einer beliebigen App auf einen Musiklink oder teile ihn mit Crosstune." in big)
        val button = texts(LyricsWidgetReceiver().glanceAppWidget.compose(app, size = DpSize(40.dp, 40.dp)).apply(app, FrameLayout(app)))
        assertTrue(button.toString(), "Songtext" in button)
    }

    @Test
    fun onlyTheLanguageIsPickedSoTheFloatingWordsStillFollowAScreenTurned() {
        val words = AppLanguage.words(app)
        assertEquals(Configuration.ORIENTATION_PORTRAIT, words.resources.configuration.orientation)
        RuntimeEnvironment.setQualifiers("+land")
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, words.resources.configuration.orientation)
        assertEquals("de", words.language)
    }

    @Test
    @Config(shadows = [ShownTiles::class])
    fun theQuickSettingsTilesAreInThePickedLanguage() {
        Robolectric.buildService(ClipboardTileService::class.java).create().get().onStartListening()
        Robolectric.buildService(LyricsTileService::class.java).create().get().onStartListening()
        // What Android was told to show, not just what the tile holds.
        assertEquals(listOf("Kopierten Musik-Link öffnen", "Text zum laufenden Song"), ShownTiles.shown)
    }

    @Test
    @Config(shadows = [ShownTiles::class])
    fun reusedQuickSettingsTilesFollowLanguageChangesAndSystemDefault() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clipboard = Robolectric.buildService(ClipboardTileService::class.java).create().get()
        val lyrics = Robolectric.buildService(LyricsTileService::class.java).create().get()

        // Bound while German is picked.
        clipboard.onStartListening()
        lyrics.onStartListening()
        assertEquals(listOf("Kopierten Musik-Link öffnen", "Text zum laufenden Song"), ShownTiles.shown)

        // SystemUI keeps the same tile service instances bound across a language pick.
        ShownTiles.shown.clear()
        AppLanguage.set(activity, "fr")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.isDestroyed)
        clipboard.onStartListening()
        lyrics.onStartListening()
        assertEquals(listOf("Ouvrir le lien musical copié", "Paroles de ce qui joue"), ShownTiles.shown)

        // Back to system default: the reused instances must not stay wrapped in German.
        ShownTiles.shown.clear()
        AppLanguage.set(activity, null)
        clipboard.onStartListening()
        lyrics.onStartListening()
        assertEquals(listOf("Open copied music link", "Lyrics of what's playing"), ShownTiles.shown)
    }

    @Test
    fun theNoticeBackToTheCardIsInThePickedLanguageAndRenamesItsChannel() {
        ShadowSettings.setCanDrawOverlays(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val notices = app.getSystemService(NotificationManager::class.java)
        AppLanguage.set(activity, null)
        MediaSessionPlayback(app).comesBack()
        assertEquals("Coming back", notices.getNotificationChannel("return").name)
        // Picked since, the channel, made again under the same ID, takes its name too.
        AppLanguage.set(activity, "de")
        MediaSessionPlayback(app).comesBack()
        assertEquals("Zurück zur Karte", shadowOf(shadowOf(notices).allNotifications.last()).contentTitle)
        assertEquals("Zurückkommen", notices.getNotificationChannel("return").name)
    }

    @OptIn(ExperimentalGlanceApi::class)
    @Test
    @Config(sdk = [26, 34])
    fun aWidgetAlreadyDrawingTakesALanguagePickedSince() = runBlocking {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppLanguage.set(activity, null)
        for ((widget, english, german) in listOf(
            Triple(CrosstuneWidget(), "Tap a music link in any app, or share one to Crosstune.", "Tippe in einer beliebigen App auf einen Musiklink oder teile ihn mit Crosstune."),
            Triple(RecognizeWidget(), "Recognize", "Erkennen"),
            Triple(LyricsWidget(), "Lyrics", "Songtext")
        )) {
            AppLanguage.set(activity, null)
            val drawn = Channel<RemoteViews>(Channel.UNLIMITED)
            // Like Glance's launcher worker on Main, keep composing and copying the tree on one
            // thread. Otherwise a copy can land between removing the placeholder and adding the button.
            val size = if (widget is ActionWidget) DpSize(80.dp, 90.dp) else CrosstuneWidget.LIST
            val session = launch { widget.runComposition(app, sizes = listOf(size)).collect { drawn.send(it) } }
            suspend fun next() = texts(withTimeout(20.seconds) { drawn.receive() }.apply(app, FrameLayout(app)))
            next().let { assertTrue("Expected $english in $it", english in it) }
            AppLanguage.set(activity, "de")
            CrosstuneWidget.updateAllWidgets(app)
            next().let { assertTrue("Expected $german in $it", german in it) }
            session.cancelAndJoin()
        }
    }

    @OptIn(ExperimentalGlanceApi::class)
    @Test
    @Config(sdk = [34])
    fun aRecentWidgetAlreadyDrawingNamesWhatEachSongIsInALanguagePickedSince() = runBlocking {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppLanguage.set(activity, null)
        HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
            .add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.ARTIST, "1", "https://www.deezer.com/artist/1"), MusicMetadata("Band", "", ItemType.ARTIST)))
        val drawn = Channel<RemoteViews>(Channel.UNLIMITED)
        val session = launch { CrosstuneWidget().runComposition(app, sizes = listOf(CrosstuneWidget.LIST)).collect { drawn.send(it) } }
        suspend fun next() = said(withTimeout(20.seconds) { drawn.receive() })
        next().let { assertTrue(it.toString(), "Artist, Deezer" in it) }
        AppLanguage.set(activity, "de")
        CrosstuneWidget.updateAllWidgets(app)
        next().let { assertTrue(it.toString(), "Künstler, Deezer" in it) }
        session.cancelAndJoin()
    }

    @OptIn(ExperimentalGlanceApi::class)
    @Test
    @Config(sdk = [34])
    fun aRecentWidgetAlreadyDrawingShowsASongAddedSince() = runBlocking {
        val store = HistoryStore(app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE))
        store.add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "1", "https://www.deezer.com/track/1"), MusicMetadata("First Song", "Band")))
        val drawn = Channel<RemoteViews>(Channel.UNLIMITED)
        val session = launch { CrosstuneWidget().runComposition(app, sizes = listOf(CrosstuneWidget.LIST)).collect { drawn.send(it) } }
        suspend fun next() = said(withTimeout(20.seconds) { drawn.receive() })
        next().let { assertTrue(it.toString(), "First Song" in it) }
        store.add(HistoryEntry(MusicLink(MusicService.DEEZER, ItemType.TRACK, "2", "https://www.deezer.com/track/2"), MusicMetadata("Second Song", "Band")))
        CrosstuneWidget.updateAllWidgets(app)
        // Drawn again once for the update itself, then with Recent read again.
        do {
            val shown = next()
        } while ("Second Song" !in shown)
        session.cancelAndJoin()
    }

    @Test
    fun theShareSheetsShortcutsAreInThePickedLanguage() = runBlocking {
        AppShortcuts(app) { null }.update(emptyList(), shareSheet = true, app = MusicService.DEEZER)
        val labels = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.sortedBy { it.rank }.map { it.shortLabel.toString() }
        assertEquals(listOf("Deezer", "Link teilen", "Song zeigen"), labels)
    }

    /** What Android is told to show of each tile: it sees a label only once the tile's updated. */
    @Implements(Tile::class)
    class ShownTiles {
        @RealObject
        private lateinit var tile: Tile

        @Implementation
        fun updateTile() {
            shown += tile.label.toString()
        }

        companion object {
            val shown = mutableListOf<String>()

            @Resetter
            @JvmStatic
            fun reset() = shown.clear()
        }
    }

    /**
     * Every word a drawn widget holds, its list's rows too, which RemoteViews.apply leaves out. From Android 12 on
     * Glance keeps the rows in the views themselves, as RemoteCollectionItems.
     */
    private fun said(views: Any, seen: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())): List<String> = when {
        !seen.add(views) -> emptyList()
        views is CharSequence -> listOf(views.toString())
        views is Collection<*> -> views.filterNotNull().flatMap { said(it, seen) }
        views is Array<*> -> views.filterNotNull().flatMap { said(it, seen) }
        !views.javaClass.name.startsWith("android.widget.RemoteViews") -> emptyList()
        else -> generateSequence<Class<*>>(views.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
            .flatMap { field -> field.isAccessible = true; field.get(views)?.let { said(it, seen) }.orEmpty() }
            .toList()
    }

    /** Every word a drawn widget shows or says. */
    private fun texts(view: View): List<String> =
        listOfNotNull((view as? TextView)?.text?.toString(), view.contentDescription?.toString()) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { texts(group.getChildAt(it)) } }.orEmpty())
}

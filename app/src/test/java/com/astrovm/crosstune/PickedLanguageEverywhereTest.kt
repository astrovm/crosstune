package com.astrovm.crosstune

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ShortcutManager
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
    fun theQuickSettingsTilesAreInThePickedLanguage() {
        val clipboard = Robolectric.buildService(ClipboardTileService::class.java).create().get().apply { onStartListening() }
        assertEquals("Kopierten Musik-Link öffnen", clipboard.qsTile.label)
        val lyrics = Robolectric.buildService(LyricsTileService::class.java).create().get().apply { onStartListening() }
        assertEquals("Text zum laufenden Song", lyrics.qsTile.label)
    }

    @Test
    fun theShareSheetsShortcutsAreInThePickedLanguage() = runBlocking {
        AppShortcuts(app) { null }.update(emptyList(), shareSheet = true, app = MusicService.DEEZER)
        val labels = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.sortedBy { it.rank }.map { it.shortLabel.toString() }
        assertEquals(listOf("Deezer", "Link teilen", "Song zeigen"), labels)
    }

    /** Every word a drawn widget shows or says. */
    private fun texts(view: View): List<String> =
        listOfNotNull((view as? TextView)?.text?.toString(), view.contentDescription?.toString()) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { texts(group.getChildAt(it)) } }.orEmpty())
}

package com.astrovm.crosstune

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import androidx.glance.appwidget.updateAll
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAppWidgetManager
import androidx.compose.ui.graphics.toArgb
import com.astrovm.crosstune.ui.theme.Palette

/**
 * The Recent widget on a home screen, drawn as Glance draws one, through WorkManager. Its own class, as Compose's test
 * rule holds back what Glance draws.
 */
@RunWith(RobolectricTestRunner::class)
class RecentWidgetTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private val widgets = AppWidgetManager.getInstance(app)
    private val coverClientBefore = CrosstuneWidget.coverClient
    private val followedPreferencesBefore = CrosstuneWidget.followedPreferences
    private val listened = Listened(prefs())

    /** The app's preferences, keeping who listens to them, as Android keeps them only weakly. */
    private class Listened(private val preferences: SharedPreferences) : SharedPreferences by preferences {
        val listening: MutableSet<SharedPreferences.OnSharedPreferenceChangeListener> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listening += listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listening -= listener
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    private var controller: ActivityController<MainActivity>? = null

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        MainActivity.httpClientFactory = { fake.client() }
        CrosstuneWidget.coverClient = lazyOf(fake.client())
        CrosstuneWidget.followedPreferences = { listened }
        prefs().edit().clear().putBoolean("setup_complete", true).commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        // Glance learns once which widgets there are and keeps it for the tests after, as an earlier one may have, with
        // none placed: here as it would be then, whichever runs first.
        runBlocking { CrosstuneWidget().updateAll(app) }
        // Placed with Recent still empty: no drawing from then can show the song the test then saves.
        placed(CrosstuneWidgetReceiver(), WIDGET_ID)
        shows("placed with Recent empty") { app.getString(R.string.empty_hint) in it }
    }

    /**
     * Places [receiver]'s widget as a launcher does, with the update it sends that receiver, which tells Glance whose
     * widget it is and draws it. Robolectric would hand a broadcast to every widget's receiver, and each would draw its
     * own widget here, so it goes to [receiver] alone, as Android sends it, with the pending result it finishes once done.
     */
    private fun placed(receiver: android.content.BroadcastReceiver, id: Int) {
        val provider = ComponentName(app, receiver.javaClass)
        shadowOf(widgets).addInstalledProvider(AppWidgetProviderInfo().apply { this.provider = provider })
        shadowOf(widgets).bindAppWidgetId(id, provider)
        val update = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id))
        val pending = org.robolectric.shadows.ShadowBroadcastPendingResult::class.java
            .getDeclaredMethod("create", Int::class.java, String::class.java, android.os.Bundle::class.java, Boolean::class.java)
            .apply { isAccessible = true }.invoke(null, 0, null, null, false)
        android.content.BroadcastReceiver::class.java.getMethod("setPendingResult", android.content.BroadcastReceiver.PendingResult::class.java)
            .invoke(receiver, pending)
        receiver.onReceive(app, update)
    }

    /**
     * Lets [ms] go by on the main thread's clock too, with the real time that Glance's own threads take: the main
     * thread runs only what's due by its clock, which stands still unless a test moves it.
     */
    private fun passes(ms: Long) {
        Thread.sleep(ms)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    }

    @After
    fun tearDown() {
        controller?.destroyAndSettle()
        WorkManager.getInstance(app).cancelAllWork()
        MainActivity.httpClientFactory = ::httpClient
        CrosstuneWidget.coverClient = coverClientBefore
        CrosstuneWidget.followedPreferences = followedPreferencesBefore
        File(app.cacheDir, "artwork").delete()
    }

    /** What widget [id] was last drawn with: Robolectric keeps it but doesn't say. */
    private fun drawing(id: Int = WIDGET_ID): RemoteViews? {
        val infos = ShadowAppWidgetManager::class.java.getDeclaredField("widgetInfos").apply { isAccessible = true }.get(shadowOf(widgets))
        val info = (infos as Map<*, *>)[id] ?: return null
        return info.javaClass.getDeclaredField("lastRemoteViews").apply { isAccessible = true }.get(info) as RemoteViews?
    }

    /**
     * What [views] puts on the launcher's screen, at each size Glance drew and in each song of its list: its words, and
     * its colors as numbers. A list is drawn by an adapter a test can't lay out, so they're read from what the views set,
     * as the launcher would apply it.
     */
    private fun shown(views: RemoteViews?): List<String> {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val words = mutableListOf<String>()
        fun read(value: Any?) {
            if (value == null || !seen.add(value)) return
            when (value) {
                is CharSequence -> words += value.toString()
                // A color is a number, as a day and a night one.
                is Int -> words += "$value"
                is Iterable<*> -> value.forEach(::read)
                is Map<*, *> -> value.values.forEach(::read)
                is Array<*> -> value.forEach(::read)
                else -> if (value.javaClass.name.startsWith("android.widget.")) {
                    generateSequence<Class<*>>(value.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
                        .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                        .forEach { read(it.apply { isAccessible = true }.get(value)) }
                }
            }
        }
        read(views)
        return words
    }

    /** Waits until widget [id] shows what [wanted] looks for: Glance draws on threads of its own. */
    private fun shows(what: String, id: Int = WIDGET_ID, wanted: (List<String>) -> Boolean) {
        until { wanted(shown(drawing(id))) }
        assertTrue("$what: ${shown(drawing(id))}", wanted(shown(drawing(id))))
    }

    /** Waits until [done], with the main thread's clock moving along. */
    private fun until(done: () -> Boolean) {
        val until = System.currentTimeMillis() + TIMEOUT_MS
        while (!done() && System.currentTimeMillis() < until) passes(STEP_MS)
    }

    /** Saves [title] by [artist] to Recent, with a cover from [cover] if there's one. */
    private fun saved(title: String, artist: String, cover: String? = null) {
        val name = MusicMetadata(title, artist, artworkUrl = cover)
        val song = MusicLinks.recognizedSong(name).url
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(null, ItemType.TRACK, song, song), name))
    }

    /** How often a cover was asked for. */
    private fun coversAsked() = fake.requestedUrls.count { it == COVER }

    /** Learns Spotify's words, as Crosstune does once two artists' songs end with them, even with the app closed. */
    private fun learnedSpotifysWords() = RecommendedWords(prefs()).run {
        seen("Recommended for you", "Justice")
        seen("Recommended for you", "Kavinsky")
    }

    /** Picks [palette] in the app, as Settings saves it. */
    private fun picked(palette: Palette) = prefs().edit().putString(MainViewModel.KEY_PALETTE, palette.name).commit()

    /** Whether [shown] wears [palette]'s own colors, the main one or its container's, by day or by night. */
    private fun wears(shown: List<String>, palette: Palette) =
        listOf(palette.light, palette.dark).flatMap { listOf(it.primary, it.container) }.any { "${it.toArgb()}" in shown }

    /** Saves to Recent a song Spotify picked, as it was saved before Crosstune knew its words. */
    private fun savedWithSpotifysWords() {
        val name = MusicMetadata("Technologic", "Daft Punk • Recommended for you")
        val song = MusicLinks.recognizedSong(name).url
        HistoryStore(prefs()).add(HistoryEntry(MusicLink(null, ItemType.TRACK, song, song), name.copy(playedBy = MusicService.SPOTIFY.packageName)))
    }

    @Test
    fun whileItsDrawnItFollowsRecent() {
        // Glance keeps a widget's session a while once it's drawn, and the app's redraw then only composes it again.
        savedWithSpotifysWords()
        shows("Recent changed while drawn") { "Daft Punk • Recommended for you" in it }
    }

    @Test
    fun whileItsDrawnItFollowsSpotifysWords() {
        // Crosstune learns them as songs play, with the app closed, and only the widget's own session draws it then.
        savedWithSpotifysWords()
        shows("Recent changed while drawn") { "Daft Punk • Recommended for you" in it }
        learnedSpotifysWords()
        shows("drawn again once the words come off") { "Daft Punk" in it && it.none { word -> "Recommended for you" in word } }
    }

    @Test
    fun whatChangesDuringItsFirstReadIsntLost() {
        // A widget drawn anew reads Recent, then downloads its covers, before it draws: what changes meanwhile shows.
        WorkManager.getInstance(app).cancelAllWork().result.get()
        passes(STEP_MS)
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        fake.handler = { request ->
            asked.countDown()
            answer.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            FakeSpotify.image(request, FakeSpotify.png())
        }
        saved("Technologic", "Daft Punk", COVER)
        MainActivity.redrawWidget(app)
        until { asked.count == 0L }
        saved("Robot Rock", "Daft Punk")
        picked(Palette.OCEAN)
        answer.countDown()
        // Each drawing on the way, as the launcher would show it: none from before what changed.
        val drawn = mutableListOf<List<String>>()
        until { shown(drawing()).also { drawn += it }.let { "Robot Rock" in it && "Technologic" in it && wears(it, Palette.OCEAN) } }
        shows("drawn with what changed as it first read") { "Robot Rock" in it && "Technologic" in it && wears(it, Palette.OCEAN) }
        assertTrue("drawn from its first read, before what changed", drawn.none { "Technologic" in it && "Robot Rock" !in it })
    }

    @Test
    fun anotherSettingChangedReadsNoCoverAgain() {
        // Each read of Recent reads its covers, from disk, or here from the network, as none can be kept.
        File(app.cacheDir, "artwork").run { deleteRecursively(); createNewFile() }
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        saved("Technologic", "Daft Punk", COVER)
        shows("drawn with its cover") { "Technologic" in it }
        val before = coversAsked()
        prefs().edit().putBoolean("unrelated", true).commit()
        // Android tells the widget's listener within the commit, and the widget reads on the main thread: once that's
        // run all it has, any read the commit asked for has read Recent as it was, before the next song, and the next
        // song's change can't be taken with it.
        shadowOf(Looper.getMainLooper()).idle()
        saved("Robot Rock", "Daft Punk")
        shows("drawn with the next song") { "Robot Rock" in it }
        assertEquals("covers read once, for the next song", before + 1, coversAsked())
    }

    @Test
    fun aWidgetLetsGoOfWhatItListensToOnceItsSessionEnds() {
        listOf(RecognizeWidgetReceiver(), LyricsWidgetReceiver()).forEachIndexed { index, receiver -> placed(receiver, BUTTON_ID + index) }
        until { listened.listening.size == 3 }
        assertEquals("Recent and both buttons listen while drawn", 3, listened.listening.size)
        WorkManager.getInstance(app).cancelAllWork().result.get()
        until { listened.listening.isEmpty() }
        assertEquals("none listens once their sessions end", 0, listened.listening.size)
    }

    @Test
    fun whileItsDrawnItFollowsTheColor() {
        shows("drawn in another color first") { !wears(it, Palette.OCEAN) }
        picked(Palette.OCEAN)
        shows("drawn again in the color picked") { wears(it, Palette.OCEAN) }
    }

    @Test
    fun whileTheyreDrawnTheButtonsFollowTheColor() {
        listOf(RecognizeWidgetReceiver(), LyricsWidgetReceiver()).forEachIndexed { index, receiver ->
            placed(receiver, BUTTON_ID + index)
            shows("drawn in another color first", BUTTON_ID + index) { !wears(it, Palette.FOREST) && it.isNotEmpty() }
        }
        picked(Palette.FOREST)
        for (id in BUTTON_ID..BUTTON_ID + 1) shows("drawn again in the color picked", id) { wears(it, Palette.FOREST) }
    }

    @Test
    fun itsDrawnAgainOnceSpotifysWordsComeOff() {
        // Long after it was drawn, as when the app opens hours later: only the app draws it.
        WorkManager.getInstance(app).cancelAllWork().result.get()
        passes(STEP_MS)
        savedWithSpotifysWords()
        controller = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).setup()
        shows("drawn as the app opens") { "Daft Punk • Recommended for you" in it }
        learnedSpotifysWords()
        shows("drawn again once the words come off") { "Daft Punk" in it && it.none { word -> "Recommended for you" in word } }
    }

    private companion object {
        const val WIDGET_ID = 7
        /** The buttons' widgets, one after the other. */
        const val BUTTON_ID = 8
        const val COVER = "https://covers.example/technologic.png"
        const val TIMEOUT_MS = 10_000L
        const val STEP_MS = 50L
    }
}

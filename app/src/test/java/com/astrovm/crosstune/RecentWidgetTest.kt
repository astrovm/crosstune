package com.astrovm.crosstune

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher
import androidx.compose.ui.graphics.toArgb
import com.astrovm.crosstune.ui.theme.Palette

/** Every update a widget sends the launcher, in order, as Robolectric keeps only the last. */
@Implements(AppWidgetManager::class)
class RecordedWidgets : ShadowAppWidgetManager() {
    val updates: MutableList<Pair<Int, RemoteViews>> = CopyOnWriteArrayList()

    @Implementation
    override fun updateAppWidget(appWidgetId: Int, views: RemoteViews) {
        updates += appWidgetId to views
        super.updateAppWidget(appWidgetId, views)
    }
}

/**
 * The Recent widget on a home screen, drawn as Glance draws one, through WorkManager. Its own class, as Compose's test
 * rule holds back what Glance draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [RecordedWidgets::class])
class RecentWidgetTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val fake = FakeSpotify()
    private val widgets = AppWidgetManager.getInstance(app)
    private val coverClientBefore = CrosstuneWidget.coverClient
    private val widgetPreferencesBefore = CrosstuneWidget.widgetPreferences
    private val widgetReadsBefore = CrosstuneWidget.widgetReads
    private val listened = Listened(prefs())
    private val reads = Reads()

    /**
     * The app's preferences as the widget has them: keeping who listens, as Android keeps them only weakly, how often
     * Recent is read, and what's read on the main thread.
     */
    private class Listened(private val preferences: SharedPreferences) : SharedPreferences by preferences {
        val listening: MutableSet<SharedPreferences.OnSharedPreferenceChangeListener> = ConcurrentHashMap.newKeySet()
        val recentReads = AtomicInteger()
        val readOnMain: MutableSet<String> = ConcurrentHashMap.newKeySet()

        override fun getString(key: String?, defValue: String?): String? {
            if (key == HistoryStore.KEY_HISTORY) recentReads.incrementAndGet()
            if (Looper.myLooper() == Looper.getMainLooper()) readOnMain += key.orEmpty()
            return preferences.getString(key, defValue)
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listening += listener
            preferences.registerOnSharedPreferenceChangeListener(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listening -= listener
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    /**
     * Where the widget reads, one thing at a time, knowing whether one is still going. [going] counts only what runs here:
     * a cover is read and downloaded on `Dispatchers.IO` and OkHttp's own threads (`ArtworkLoader`), so it's 0 while a
     * cover loads. A test with covers waits for the download itself, in the fake's handler.
     */
    private class Reads : Executor {
        private val thread = Executors.newSingleThreadExecutor()
        val going = AtomicInteger()
        val ran = AtomicInteger()

        override fun execute(command: Runnable) {
            ran.incrementAndGet()
            going.incrementAndGet()
            thread.execute {
                try {
                    command.run()
                } finally {
                    going.decrementAndGet()
                }
            }
        }

        fun stop() = thread.shutdownNow()
    }

    private var controller: ActivityController<MainActivity>? = null

    private fun prefs() = app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        MainActivity.httpClientFactory = { fake.client() }
        CrosstuneWidget.coverClient = lazyOf(fake.client())
        CrosstuneWidget.widgetPreferences = { listened }
        CrosstuneWidget.widgetReads = reads.asCoroutineDispatcher()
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
        CrosstuneWidget.widgetPreferences = widgetPreferencesBefore
        CrosstuneWidget.widgetReads = widgetReadsBefore
        reads.stop()
        File(app.cacheDir, "artwork").delete()
    }

    /** Each drawing of widget [id] the launcher got, in order. */
    private fun drawings(id: Int = WIDGET_ID): List<RemoteViews> =
        Shadow.extract<RecordedWidgets>(widgets).updates.filter { it.first == id }.map { it.second }

    /** What widget [id] was last drawn with. */
    private fun drawing(id: Int = WIDGET_ID): RemoteViews? = drawings(id).lastOrNull()

    /**
     * What [views] puts on the launcher's screen, at each size Glance drew and in each song of its list: its words, its
     * colors as numbers, and its pictures by size. A list is drawn by an adapter a test can't lay out, so they're read from what the views set,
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
                is Bitmap -> words += "picture ${value.width}x${value.height}"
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
        val from = drawings().size
        MainActivity.redrawWidget(app)
        until { asked.count == 0L }
        saved("Robot Rock", "Daft Punk")
        picked(Palette.OCEAN)
        answer.countDown()
        shows("drawn with what changed as it first read") { "Robot Rock" in it && "Technologic" in it && wears(it, Palette.OCEAN) }
        // Every drawing the launcher got on the way: none from before what changed.
        val drawn = drawings().drop(from).map(::shown)
        assertTrue("drawn from its first read, before what changed: $drawn", drawn.none { "Technologic" in it && "Robot Rock" !in it })
    }

    @Test
    fun aDrawingNeverMixesAnOlderRecentWithANewerColor() {
        // Each read downloads the cover again, as none can be kept. A drawn widget reads again when its color changes, and
        // while it downloads, Recent and the color both change: it draws them both changed, or both as they were.
        File(app.cacheDir, "artwork").run { deleteRecursively(); createNewFile() }
        val holding = AtomicBoolean(false)
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        fake.handler = { request ->
            if (holding.get()) {
                asked.countDown()
                answer.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            FakeSpotify.image(request, FakeSpotify.png())
        }
        saved("Technologic", "Daft Punk", COVER)
        shows("drawn with Recent") { "Technologic" in it }
        val from = drawings().size
        holding.set(true)
        picked(Palette.OCEAN)
        until { asked.count == 0L }
        saved("Robot Rock", "Daft Punk")
        picked(Palette.FOREST)
        answer.countDown()
        shows("drawn with both changes") { "Robot Rock" in it && wears(it, Palette.FOREST) }
        val drawn = drawings().drop(from).map(::shown)
        assertTrue("drawn with the newer color and the older Recent: $drawn", drawn.none { wears(it, Palette.FOREST) && "Robot Rock" !in it })
    }

    @Test
    fun changesThatKeepComingStillLetItDraw() {
        // Each read downloads the cover again, as none can be kept, and each download is held while a change comes.
        File(app.cacheDir, "artwork").run { deleteRecursively(); createNewFile() }
        WorkManager.getInstance(app).cancelAllWork().result.get()
        passes(STEP_MS)
        val held = LinkedBlockingQueue<CountDownLatch>()
        fake.handler = { request ->
            CountDownLatch(1).also(held::put).await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            FakeSpotify.image(request, FakeSpotify.png())
        }
        saved("Technologic", "Daft Punk", COVER)
        val from = drawings().size
        MainActivity.redrawWidget(app)
        try {
            repeat(CHANGES) { change ->
                var download: CountDownLatch? = null
                until { held.poll()?.also { download = it } != null }
                picked(if (change % 2 == 0) Palette.OCEAN else Palette.FOREST)
                download?.countDown()
            }
            // Drawn while the changes kept coming: the download the last change asks for is still held.
            until { drawings().drop(from).any { "Technologic" in shown(it) } }
            assertTrue("drawn while changes kept coming", drawings().drop(from).any { "Technologic" in shown(it) })
            // The last change picked the forest: drawn at last, whatever was drawn on the way, with what it then downloads.
            fun last(shown: List<String>) = "Technologic" in shown && wears(shown, Palette.FOREST)
            until { held.poll()?.countDown(); last(shown(drawing())) }
            assertTrue("drawn with the last change: ${shown(drawing())}", last(shown(drawing())))
        } finally {
            generateSequence { held.poll() }.forEach(CountDownLatch::countDown)
        }
    }

    @Test
    fun aSongsCoverIsDrawnInItsRow() {
        fake.handler = { request -> FakeSpotify.image(request, FakeSpotify.png()) }
        saved("Technologic", "Daft Punk", COVER)
        val cover = "picture ${CrosstuneWidget.COVER_PIXELS}x${CrosstuneWidget.COVER_PIXELS}"
        shows("drawn with the song's cover") { "Technologic" in it && cover in it }
    }

    @Test
    fun itReadsRecentAndItsColorOffTheMainThread() {
        listOf(RecognizeWidgetReceiver(), LyricsWidgetReceiver()).forEachIndexed { index, receiver -> placed(receiver, BUTTON_ID + index) }
        saved("Technologic", "Daft Punk")
        picked(Palette.OCEAN)
        shows("drawn with the song in the color picked") { "Technologic" in it && wears(it, Palette.OCEAN) }
        for (id in BUTTON_ID..BUTTON_ID + 1) shows("a button drawn in the color picked", id) { wears(it, Palette.OCEAN) }
        assertEquals("read on the main thread", emptySet<String>(), listened.readOnMain.toSet())
    }

    @Test
    fun anotherSettingChangedReadsRecentNoMore() {
        // Each read parses all of Recent and reads its covers.
        saved("Technologic", "Daft Punk")
        shows("drawn with the song") { "Technologic" in it }
        until { reads.going.get() == 0 }
        assertTrue("the widget reads where the test can see them", reads.ran.get() > 0)
        val before = listened.recentReads.get()
        prefs().edit().putBoolean("unrelated", true).commit()
        // Android tells the widget's listener within the commit, and the widget takes each change off its queue on the
        // main thread, where its session runs, then reads elsewhere. Once the main thread has run all it has, a read the
        // commit asked for has gone to the widget's reads; once those are done, it has read Recent as it was, so the
        // next song's change can't be taken with it.
        shadowOf(Looper.getMainLooper()).idle()
        until { reads.going.get() == 0 }
        saved("Robot Rock", "Daft Punk")
        shows("drawn with the next song") { "Robot Rock" in it }
        until { reads.going.get() == 0 }
        assertEquals("Recent read once, for the next song", before + 1, listened.recentReads.get())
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
        /** More changes, one in each read, than a widget may read before it first draws. */
        const val CHANGES = 4
    }
}

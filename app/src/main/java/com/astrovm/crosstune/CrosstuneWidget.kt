package com.astrovm.crosstune

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import com.astrovm.crosstune.ui.theme.withAccent
import com.astrovm.crosstune.ui.theme.wallpaperColors
import com.astrovm.crosstune.ui.theme.Palette
import androidx.glance.appwidget.updateAll
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.astrovm.crosstune.ui.theme.DarkColorScheme
import com.astrovm.crosstune.ui.theme.LightColorScheme
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/** One song in the widget, as Recent shows it, with its cover made small enough for a widget. */
internal data class WidgetSong(val title: String, val subtitle: String, val url: String, val cover: Bitmap?)

/** Places [CrosstuneWidget] on the home screen. */
class CrosstuneWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CrosstuneWidget()
}

/**
 * Crosstune in miniature: its logo, which opens the app, buttons to name a song playing nearby and
 * to open the copied link, then Recent, each song
 * with its cover, opening in the user's app with ▶ or shown in Crosstune with a tap. One row tall,
 * it's just the button; two columns wide, the name and ▶ make way for the songs. Colors follow the app's: the wallpaper's from Android 12, its own before.
 */
class CrosstuneWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(PILL, NARROW_LIST, LIST))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideRedrawn(context, { widgetSongs(context) }) { WidgetContent(it) }
    }

    internal companion object {
        val PILL = DpSize(110.dp, 40.dp)
        val NARROW_LIST = DpSize(110.dp, 110.dp)
        val LIST = DpSize(260.dp, 110.dp)

        /** Below this height there's only room for the button. */
        val LIST_MIN_HEIGHT = 100.dp

        /** Below this width the songs need the whole row. */
        val FULL_ROW_MIN_WIDTH = 250.dp

        /** Covers are drawn at most this big, so a full Recent stays within a widget's memory. */
        const val COVER_PIXELS = 96

        /** How many covers download at once. */
        private const val COVERS_AT_ONCE = 6

        /** The color picked in the app, so the widgets wear it too. */
        fun widgetPalette(context: Context): Palette =
            savedPalette(context.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).getString(MainViewModel.KEY_PALETTE, null))

        /** The app's colors on the home screen: the wallpaper's where it's picked and Android shares it, or else [palette]'s. */
        @Composable
        fun WidgetTheme(palette: Palette, content: @Composable () -> Unit) =
            GlanceTheme(
                colors = if (palette == Palette.WALLPAPER && wallpaperColors) {
                    GlanceTheme.colors
                } else {
                    ColorProviders(light = LightColorScheme.withAccent(palette.light), dark = DarkColorScheme.withAccent(palette.dark))
                },
                content = content
            )

        /** Every Crosstune widget, drawn again, e.g. with a song added to Recent or in another color. */
        suspend fun updateAllWidgets(context: Context) = updating.withLock {
            // Read here, not in the widgets' own drawing, which Glance ends 45 seconds in whatever it's doing, such as a
            // cover's download. One that stopped drawing meanwhile starts again just below, and reads for itself.
            drawings.forEach { it.update() }
            CrosstuneWidget().updateAll(context)
            RecognizeWidget().updateAll(context)
            LyricsWidget().updateAll(context)
        }

        /** One update at a time, so a slow one, such as one downloading a cover, never draws over one that came after it. */
        private val updating = Mutex()

        /** One client for every update's covers, rather than a new one, with its own pool, each time. */
        private val client by lazy { httpClient() }

        /** Recent, newest first, with the covers the app already saved, or downloads them, a few at once. */
        suspend fun widgetSongs(context: Context): List<WidgetSong> = coroutineScope {
            val preferences = context.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
            val artwork = ArtworkLoader(client, cacheDir = File(context.cacheDir, ARTWORK_DIR), keptDir = File(context.noBackupFilesDir, "$KEPT_OFFLINE_DIR/$ARTWORK_DIR"))
            val downloads = Semaphore(COVERS_AT_ONCE)
            HistoryStore(preferences).load().map { entry -> async {
                val details = listOf(
                    if (entry.link.type == ItemType.TRACK) "" else context.getString(entry.link.type.labelRes),
                    entry.metadata.artist,
                    entry.link.service?.let { context.getString(it.labelRes) }.orEmpty()
                ).filter { it.isNotBlank() }.joinToString(", ")
                val cover = entry.metadata.artworkUrl?.let { url -> downloads.withPermit { artwork.load(url) } }?.asAndroidBitmap()?.scale(COVER_PIXELS, COVER_PIXELS)
                WidgetSong(entry.metadata.title, details, entry.link.url, cover)
            } }.awaitAll()
        }
    }
}

/** The widgets drawing now, which each [CrosstuneWidget.updateAllWidgets] reads for. */
private val drawings = CopyOnWriteArraySet<Drawing<*>>()

/** A widget drawing on the home screen: how it reads what it shows, and what it read last, which it draws. */
private class Drawing<T>(private val context: Context, private val read: suspend () -> T) {
    val readings = MutableStateFlow<Reading<T>?>(null)

    /** What it shows now, in the color picked in Crosstune. Off the main thread, which Glance draws widgets on. */
    suspend fun reading(): Reading<T> = withContext(Dispatchers.IO) { Reading(CrosstuneWidget.widgetPalette(context), read()) }

    suspend fun update() {
        readings.value = reading()
    }
}

/** What a widget draws after one reading. A new one each time, so it's drawn over from the start. */
private class Reading<T>(val palette: Palette, val value: T)

/**
 * [content], in the color picked in Crosstune, with what [read] gives, read again and drawn over from the start each time
 * [CrosstuneWidget.updateAllWidgets] runs. Glance keeps a widget's content running for a while, and an update doesn't
 * ask [GlanceAppWidget.provideGlance] again, so what it read at first would stay: a song added to Recent wouldn't show.
 */
internal suspend fun <T> GlanceAppWidget.provideRedrawn(context: Context, read: suspend () -> T, content: @Composable (T) -> Unit): Nothing = coroutineScope {
    val drawing = Drawing(context, read)
    // Counted before it reads, so an update meanwhile reads for it too. That reading came after the change, so it stays.
    drawings += drawing
    try {
        // The first drawing waits for the first reading, so it never shows a Recent that's empty for a moment.
        drawing.readings.compareAndSet(null, drawing.reading())
        val readings = drawing.readings.filterNotNull().stateIn(this)
        provideContent {
            val reading = readings.collectAsState().value
            // Made over, so it reads its words again too, e.g. in a language picked since.
            key(reading) { CrosstuneWidget.WidgetTheme(reading.palette) { content(reading.value) } }
        }
    } finally {
        drawings -= drawing
    }
}

/** When it's wide, a button names a song playing nearby, see RecognizeSongActivity. */
@Composable
internal fun WidgetContent(songs: List<WidgetSong>) {
    val context = LocalContext.current
    val openApp = actionStartActivity(Intent(context, MainActivity::class.java))
    val paste = actionStartActivity(
        Intent(MainActivity.ACTION_PASTE_FROM_CLIPBOARD).setClassName(context, MainActivity.PASTE_ALIAS)
    )
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
    ) {
        val size = LocalSize.current
        val wide = size.width >= CrosstuneWidget.FULL_ROW_MIN_WIDTH
        if (size.height < CrosstuneWidget.LIST_MIN_HEIGHT) {
            // One row tall: the whole widget opens the copied link.
            Row(
                modifier = GlanceModifier.fillMaxSize().padding(horizontal = 14.dp).clickable(paste),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Logo()
                Spacer(GlanceModifier.width(10.dp))
                Text(
                    context.getString(R.string.shortcut_paste_short),
                    maxLines = 2,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                )
            }
        } else {
            Column(modifier = GlanceModifier.fillMaxSize().padding(start = 14.dp, end = 6.dp, top = 6.dp)) {
                Row(modifier = GlanceModifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The logo and name open Crosstune.
                    Row(modifier = GlanceModifier.defaultWeight().fillMaxHeight().clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
                        Logo()
                        Spacer(GlanceModifier.width(10.dp))
                        Text(
                            if (wide) context.getString(R.string.app_name) else "",
                            maxLines = 1,
                            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        )
                    }
                    if (wide) {
                        // In the order the app has them: words, listen, paste.
                        // Names the song and shows its words, in time with it.
                        CircleIconButton(
                            imageProvider = ImageProvider(R.drawable.ic_lyrics),
                            contentDescription = context.getString(R.string.widget_lyrics_label),
                            onClick = actionStartActivity(MainActivity.lyricsIntent(context)),
                            backgroundColor = GlanceTheme.colors.secondaryContainer,
                            contentColor = GlanceTheme.colors.onSecondaryContainer
                        )
                        Spacer(GlanceModifier.width(6.dp))
                        CircleIconButton(
                            imageProvider = ImageProvider(R.drawable.ic_recognize),
                            contentDescription = context.getString(R.string.recognize_button),
                            onClick = actionStartActivity(Intent(context, RecognizeSongActivity::class.java)),
                            backgroundColor = GlanceTheme.colors.secondaryContainer,
                            contentColor = GlanceTheme.colors.onSecondaryContainer
                        )
                        Spacer(GlanceModifier.width(6.dp))
                    }
                    CircleIconButton(
                        imageProvider = ImageProvider(R.drawable.ic_content_paste),
                        contentDescription = context.getString(R.string.shortcut_paste_long),
                        onClick = paste,
                        backgroundColor = GlanceTheme.colors.secondaryContainer,
                        contentColor = GlanceTheme.colors.onSecondaryContainer
                    )
                }
                if (songs.isEmpty()) {
                    Text(
                        context.getString(R.string.empty_hint),
                        modifier = GlanceModifier.padding(top = 8.dp, end = 8.dp),
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp)
                    )
                } else {
                    LazyColumn {
                        items(songs, itemId = { it.url.hashCode().toLong() }) { song -> SongRow(song, wide) }
                    }
                }
            }
        }
    }
}

/** The app's note and arrow, each in its own color like in the app. */
@Composable
private fun Logo() {
    Box(modifier = GlanceModifier.size(28.dp)) {
        Image(ImageProvider(R.drawable.ic_logo_note), contentDescription = null, colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurface), modifier = GlanceModifier.fillMaxSize())
        Image(ImageProvider(R.drawable.ic_logo_arrow), contentDescription = null, colorFilter = ColorFilter.tint(GlanceTheme.colors.primary), modifier = GlanceModifier.fillMaxSize())
    }
}

/** A Recent song: a tap shows it in Crosstune, ▶ opens it in the user's app when [withOpen]. */
@Composable
private fun SongRow(song: WidgetSong, withOpen: Boolean) {
    val context = LocalContext.current
    val show = Intent(Intent.ACTION_VIEW, song.url.toUri()).setClass(context, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_SHOW_SONG, true)
    val open = Intent(MainActivity.ACTION_OPEN_RECENT, song.url.toUri()).setClass(context, MainActivity::class.java)
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).clickable(actionStartActivity(show)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val coverModifier = GlanceModifier.size(44.dp).cornerRadius(10.dp)
        if (song.cover != null) {
            Image(ImageProvider(song.cover), contentDescription = null, modifier = coverModifier)
        } else {
            Box(modifier = coverModifier.background(GlanceTheme.colors.surfaceVariant), contentAlignment = Alignment.Center) {
                Image(
                    ImageProvider(R.drawable.ic_music_note),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                    modifier = GlanceModifier.size(20.dp)
                )
            }
        }
        Column(modifier = GlanceModifier.defaultWeight().padding(start = 12.dp, end = 8.dp)) {
            Text(song.title, maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium))
            Text(song.subtitle, maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp))
        }
        if (withOpen) CircleIconButton(
            imageProvider = ImageProvider(R.drawable.ic_play),
            contentDescription = context.getString(R.string.history_open, song.title),
            onClick = actionStartActivity(open),
            backgroundColor = null,
            contentColor = GlanceTheme.colors.onSurface,
            modifier = GlanceModifier.semantics { contentDescription = context.getString(R.string.history_open, song.title) }
        )
    }
}

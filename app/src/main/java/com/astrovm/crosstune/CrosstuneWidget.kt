package com.astrovm.crosstune

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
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
import androidx.compose.runtime.getValue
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
import okhttp3.OkHttpClient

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
        val changes = coverChanges.value
        val songs = widgetSongs(context)
        val palette = widgetPalette(context)
        provideContent {
            val shown by songsFollowingCovers(context, changes).collectAsState(songs)
            WidgetTheme(palette) { WidgetContent(shown) }
        }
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

        /** How long after the last cover that changed the widgets draw again, so covers found changed in a row draw them once. */
        private const val COVER_REDRAW_WAIT_MS = 2_000L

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

        /**
         * How many times a cover the widget may show changed on disk. Glance doesn't start [provideGlance] again while
         * a session runs (about 45 s after each update), so a session that read the songs before a change follows this.
         */
        val coverChanges = MutableStateFlow(0)

        /**
         * The songs, read again each time the covers have changed since [seen] covers had: what a session that read them
         * before a change follows, as without it the session keeps the old cover until it ends.
         */
        fun songsFollowingCovers(context: Context, seen: Int, changes: StateFlow<Int> = coverChanges): Flow<List<WidgetSong>> =
            changes.filter { it != seen }.map { widgetSongs(context) }

        /** Every Crosstune widget, drawn again, e.g. in another color or for a cover that changed, the ones with a session running as well. */
        suspend fun updateAllWidgets(context: Context) {
            coverChanges.update { it + 1 }
            CrosstuneWidget().updateAll(context)
            RecognizeWidget().updateAll(context)
            LyricsWidget().updateAll(context)
        }

        /** One client for every update's covers, rather than a new one, with its own pool, each time. */
        @VisibleForTesting
        internal val shippedClient by lazy { httpClient() }

        /** The client the covers are asked for with, which a test may stand in for. */
        @VisibleForTesting
        internal var clientFactory: () -> OkHttpClient = { shippedClient }

        /** Where the covers a week old are asked about again, out of the update that found them: it ends sooner than they do. */
        private val checkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Has every widget draw again once a cover changed, a test may stand in for. */
        @VisibleForTesting
        internal var redrawWidgets: suspend (Context) -> Unit = { updateAllWidgets(it) }

        /** The application, as the latest update saw it: what the drawing for a cover that changed reaches the widgets with. */
        @Volatile
        private lateinit var application: Context

        /** The widgets show Recent's covers, so any that changes draws them, once for changes in a row. */
        private val coverRedraws by lazy {
            WidgetRedraws(checkScope, { true }, COVER_REDRAW_WAIT_MS) { redrawWidgets(application) }
        }

        /** Recent, newest first, with the covers the app already saved, or downloads them, a few at once. */
        suspend fun widgetSongs(context: Context): List<WidgetSong> = coroutineScope {
            val preferences = context.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
            // A cover a week old is asked about again too, as the app does, so someone who only uses the widget gets the new picture.
            application = context.applicationContext
            val checks = CoverChecks(checkScope, context::unmeteredNetwork, CheckLimits.process) { coverRedraws.changed(it) }
            val artwork = ArtworkLoader(
                clientFactory(),
                cacheDir = File(context.cacheDir, ARTWORK_DIR),
                keptDir = File(context.noBackupFilesDir, "$KEPT_OFFLINE_DIR/$ARTWORK_DIR"),
                checks = checks
            )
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

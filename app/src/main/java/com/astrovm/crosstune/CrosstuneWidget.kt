package com.astrovm.crosstune

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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

/** One song in the widget, as Recent shows it, with its cover made small enough for a widget. */
internal data class WidgetSong(
    val title: String,
    private val artist: String,
    private val type: ItemType?,
    private val service: MusicService?,
    val url: String,
    val cover: Bitmap?
) {
    /**
     * What it is, by whom and where, as "Album, Band, Deezer", a song just by whom, in [words]. Named as it's drawn rather
     * than as Recent is read, so a widget already drawing names them in a language picked since, see [CrosstuneWidget.AsPicked].
     */
    fun subtitle(words: Context): String =
        listOfNotNull(type?.let { words.getString(it.labelRes) }, artist, service?.let { words.getString(it.labelRes) }).filter { it.isNotBlank() }.joinToString(", ")
}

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
        val seen = redraws.value
        val songs = widgetSongs(context)
        provideContent {
            // Made once: a flow made again on each drawing would read Recent again each time.
            val shown by remember { songsFollowingCovers(context, seen) }.collectAsState(songs)
            AsPicked(context) { WidgetContent(shown) }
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

        /** The color picked in the app, so the widgets wear it too. */
        fun widgetPalette(context: Context): Palette =
            savedPalette(context.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).getString(MainViewModel.KEY_PALETTE, null))

        /**
         * [content] in the language and color picked in Crosstune, where a widget would get the phone's language.
         * Read again each time [updateAllWidgets] runs: Glance keeps a widget's content running for a while,
         * and an update doesn't start it over, so what it read at first would stay.
         */
        @Composable
        fun AsPicked(context: Context, content: @Composable () -> Unit) {
            val drawn by redraws.collectAsState()
            // Read again for each update, not for each drawing: a drawing only for new songs keeps them.
            val words = remember(drawn) { AppLanguage.words(context) }
            val palette = remember(drawn) { widgetPalette(context) }
            CompositionLocalProvider(LocalContext provides words) { WidgetTheme(palette, content) }
        }

        /**
         * A new mark each time [updateAllWidgets] runs. Glance doesn't start [provideGlance] again while a widget's content
         * runs (about 45 s after each update), so what that content reads again, it reads when this changes.
         */
        val redraws = MutableStateFlow(Any())

        /**
         * Recent, read again, off the main thread, each time [updateAllWidgets] runs after [seen]: a song added since shows,
         * or a cover that changed. Each song's words are put in the picked language as it's drawn, see [WidgetSong.subtitle].
         */
        fun songsFollowingCovers(context: Context, seen: Any, changes: StateFlow<Any> = redraws): Flow<List<WidgetSong>> =
            changes.filter { it != seen }.map { widgetSongs(context) }.flowOn(Dispatchers.IO)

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

        /** Every Crosstune widget, drawn again, e.g. in another color or language, or with a song added to Recent. */
        suspend fun updateAllWidgets(context: Context) {
            // One drawing already reads them again; one that isn't starts with them.
            redraws.value = Any()
            CrosstuneWidget().updateAll(context)
            RecognizeWidget().updateAll(context)
            LyricsWidget().updateAll(context)
        }

        /** One client for every update's covers, rather than a new one, with its own pool, each time. */
        private val client by lazy { httpClient() }

        /** Recent, newest first, with the covers the app already saved, or downloads them, a few at once. */
        suspend fun widgetSongs(context: Context): List<WidgetSong> = coroutineScope {
            val preferences = context.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE)
            val artwork = ArtworkLoader(client, cacheDir = File(context.cacheDir, ARTWORK_DIR), keptDir = File(context.noBackupFilesDir, "$KEPT_OFFLINE_DIR/$ARTWORK_DIR"))
            val downloads = Semaphore(COVERS_AT_ONCE)
            HistoryStore(preferences).load().map { entry -> async {
                val cover = entry.metadata.artworkUrl?.let { url -> downloads.withPermit { artwork.load(url) } }?.asAndroidBitmap()?.scale(COVER_PIXELS, COVER_PIXELS)
                WidgetSong(entry.metadata.title, entry.metadata.artist, entry.link.type.takeIf { it != ItemType.TRACK }, entry.link.service, entry.link.url, cover)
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
            Text(song.subtitle(context), maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp))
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

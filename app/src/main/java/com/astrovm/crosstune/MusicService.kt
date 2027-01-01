package com.astrovm.crosstune

import android.app.SearchManager
import android.content.Context
import android.content.Intent

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class ItemType(@StringRes val labelRes: Int) {
    TRACK(R.string.type_track),
    ALBUM(R.string.type_album),
    ARTIST(R.string.type_artist),
    PLAYLIST(R.string.type_playlist)
}

/**
 * A music service Crosstune can open things in and, when [canBeSource], read links from.
 * Amazon Music and Qobuz links render with JavaScript and expose no metadata, so they are destination-only.
 */
internal enum class MusicService(
    @StringRes val labelRes: Int,
    @StringRes val openLabelRes: Int,
    @DrawableRes val iconRes: Int,
    val packageName: String,
    val canBeSource: Boolean,
    private val searchUrlBuilder: (String) -> String
) {
    SPOTIFY(
        R.string.service_spotify, R.string.open_in_spotify, R.drawable.ic_service_spotify, "com.spotify.music", true,
        pathSearchUrl("https://open.spotify.com/search")
    ),
    YOUTUBE_MUSIC(
        R.string.target_youtube_music, R.string.open_in_youtube_music, R.drawable.ic_service_youtubemusic, "com.google.android.apps.youtube.music", true,
        querySearchUrl("https://music.youtube.com/search", "q")
    ),
    YOUTUBE(
        R.string.target_youtube, R.string.open_in_youtube, R.drawable.ic_service_youtube, "com.google.android.youtube", true,
        querySearchUrl("https://www.youtube.com/results", "search_query")
    ),
    APPLE_MUSIC(
        R.string.target_apple_music, R.string.open_in_apple_music, R.drawable.ic_service_applemusic, "com.apple.android.music", true,
        querySearchUrl("https://music.apple.com/search", "term")
    ),
    DEEZER(
        R.string.target_deezer, R.string.open_in_deezer, R.drawable.ic_service_deezer, "deezer.android.app", true,
        pathSearchUrl("https://www.deezer.com/search")
    ),
    TIDAL(
        R.string.target_tidal, R.string.open_in_tidal, R.drawable.ic_service_tidal, "com.aspiro.tidal", true,
        querySearchUrl("https://listen.tidal.com/search", "q")
    ),
    SOUNDCLOUD(
        R.string.target_soundcloud, R.string.open_in_soundcloud, R.drawable.ic_service_soundcloud, "com.soundcloud.android", true,
        querySearchUrl("https://soundcloud.com/search", "q")
    ),
    BANDCAMP(
        R.string.service_bandcamp, R.string.open_in_bandcamp, R.drawable.ic_service_bandcamp, "com.bandcamp.android", true,
        querySearchUrl("https://bandcamp.com/search", "q")
    ),
    AUDIOMACK(
        R.string.service_audiomack, R.string.open_in_audiomack, R.drawable.ic_service_audiomack, "com.audiomack", true,
        querySearchUrl("https://audiomack.com/search", "q")
    ),
    AMAZON_MUSIC(
        R.string.service_amazon_music, R.string.open_in_amazon_music, R.drawable.ic_service_amazonmusic, "com.amazon.mp3", false,
        pathSearchUrl("https://music.amazon.com/search")
    ),
    QOBUZ(
        R.string.service_qobuz, R.string.open_in_qobuz, R.drawable.ic_service_qobuz, "com.qobuz.music", false,
        querySearchUrl("https://play.qobuz.com/search", "q")
    ),
    /** Classical and jazz. Its search finds albums only, by what's on them too, so a song's title and artist find the albums it's on. */
    PRESTO_MUSIC(
        R.string.service_presto_music, R.string.open_in_presto_music, R.drawable.ic_service_prestomusic, "com.prestomusic.app", true,
        querySearchUrl("https://streaming.prestomusic.com/explore/results/albums", "search")
    );

    fun searchUrl(query: String): String = searchUrlBuilder(query)

    /**
     * Whether Crosstune can open its links when they're tapped, not just shared or pasted. SoundCloud,
     * Bandcamp and Audiomack can't: much of what's on them is on no other service (#372). Presto Music
     * can't either: its links are mostly its shop's, and every host claimed is one more to tick in
     * Android's "Open by default".
     */
    val opensTappedLinks: Boolean get() = this in LinkInterception.HOSTS

    /**
     * Whether its app can start a requested song through a media session. Spotify ignores apps it
     * doesn't know, Amazon Music's free plan plays the artist's radio, and Bandcamp, Audiomack and Presto Music open a search.
     */
    val playsAskedSongs: Boolean get() = this != SPOTIFY && this != AMAZON_MUSIC && this != BANDCAMP && this != AUDIOMACK && this != PRESTO_MUSIC

    /**
     * Whether its app plays the song it's opened on by the song's own link, as Spotify does, which plays none asked for.
     * Amazon Music, Bandcamp and Presto Music have only a search.
     */
    val playsLinkedSongs: Boolean get() = this != AMAZON_MUSIC && this != BANDCAMP && this != PRESTO_MUSIC

    /**
     * Whether its app takes no list of songs, so a playlist plays there one song after another, see
     * [PlayQueue]: TIDAL, asked for each by ID or name in the background, and Spotify, which plays none
     * asked for ([playsAskedSongs]), opened on each song's own link, coming to the front for it.
     */
    val playsSongBySong: Boolean get() = this == TIDAL || this == SPOTIFY

    /**
     * The app's own package, then those of builds patched from it, e.g. ReVanced's, which open its
     * links and play as it does: YouTube and YouTube Music by ReVanced, ReVanced Extended, Morphe and
     * Vanced, under names of their own. Patched Spotify keeps Spotify's. YouTube's also has its TV app.
     * Keep in sync with the manifest's queries.
     */
    val packageNames: List<String> get() = listOf(packageName) + when (this) {
        YOUTUBE -> listOf("app.revanced.android.youtube", "app.rvx.android.youtube", "app.morphe.android.youtube", "com.vanced.android.youtube", YOUTUBE_TV)
        YOUTUBE_MUSIC -> listOf(
            "app.revanced.android.apps.youtube.music", "app.rvx.android.apps.youtube.music", "app.morphe.android.apps.youtube.music",
            "com.vanced.android.apps.youtube.music"
        )
        else -> emptyList()
    }

    /** The builds patched from the app, and YouTube's TV app, each of which can be chosen on its own. */
    val builds: List<String> get() = packageNames.drop(1)

    /**
     * Every app that plays this service's songs: its [packageNames], then, for YouTube Music, YouTube's
     * TV app, where on a TV its songs play; see [appLinks].
     */
    val appPackages: List<String> get() = packageNames + listOfNotNull(YOUTUBE_TV.takeIf { this == YOUTUBE_MUSIC })

    /**
     * Each app [link] may open in, with the link it takes there: this service's own apps, with the
     * link and then the same in a form only the app opens ([appOnlyLink]), then, for YouTube Music,
     * YouTube's TV app, as a YouTube link. YouTube Music's TV app opens its home for one, so on a TV a
     * song plays there or nowhere.
     */
    fun appLinks(link: String): List<Pair<String, String>> {
        val links = listOfNotNull(link, appOnlyLink(link))
        val own = packageNames.flatMap { app -> links.map { app to it } }
        val onYouTube = link.toHttpUrlOrNull()?.takeIf { this == YOUTUBE_MUSIC && it.host == "music.youtube.com" } ?: return own
        return own + (YOUTUBE_TV to onYouTube.newBuilder().host("www.youtube.com").build().toString())
    }

    /**
     * What [link] asks of this service's app by search, for an app that opens no page of its website's: Bandcamp's
     * takes only its own search, so a song's page is looked for by the name [asking], or a search link by the
     * words it holds. Null when the app opens [link] as it is, or when there's nothing to ask for.
     */
    fun appSearch(link: String, asking: String?): String? {
        if (this != BANDCAMP) return null
        val url = link.toHttpUrlOrNull() ?: return null
        val search = url.pathSegments == listOf("search")
        return (if (search) url.queryParameter("q") else asking)?.takeIf { it.isNotBlank() }
    }

    /**
     * The same page as [link], for an app that doesn't open its own website's: Qobuz's opens only
     * open.qobuz.com, never the web player's play.qobuz.com, and there a search can't say what for, so it
     * opens empty. Deezer's and TIDAL's open no search on the web, only their own links to one. Null when
     * the app opens [link].
     */
    private fun appOnlyLink(link: String): String? {
        val url = link.toHttpUrlOrNull() ?: return null
        return when (this) {
            QOBUZ -> qobuzAppLink(url)
            DEEZER -> deezerAppLink(url)
            TIDAL -> tidalAppLink(url)
            else -> null
        }
    }

    companion object {
        /** Where Bandcamp's app takes a search; it opens no page of its website's, and a song it doesn't own never loads by its id. */
        const val BANDCAMP_SEARCH_ACTIVITY = "com.bandcamp.android.root.RootActivity"

        /** YouTube's app on Android TV and Google TV. */
        const val YOUTUBE_TV = "com.google.android.youtube.tv"

        fun fromName(name: String?): MusicService? = entries.firstOrNull { it.name == name }

        /**
         * The search [app] is asked for [link], and the intent that asks it, if [app] is one that takes only a search; see
         * [appSearch]. Bandcamp's drops the first one it's sent while it starts, so it is sent twice, see [tryStartActivityTwice].
         */
        fun searchIn(app: String, link: String, asking: String?): Intent? {
            val service = ofOwnApp(app)?.takeIf { it == BANDCAMP } ?: return null
            val query = service.appSearch(link, asking) ?: return null
            return Intent(Intent.ACTION_SEARCH).setClassName(app, BANDCAMP_SEARCH_ACTIVITY).putExtra(SearchManager.QUERY, query)
        }

        /**
         * A word telling the build [packageName] from its service's own app when both go by one name:
         * "TV" for YouTube's TV app, or the patcher's name, e.g. "ReVanced" for app.revanced.android.youtube.
         */
        fun buildName(packageName: String): String =
            if (packageName == YOUTUBE_TV) "TV"
            else packageName.substringBefore(".android").substringAfterLast('.').let { BUILD_NAMES[it] ?: (it.take(1).uppercase() + it.drop(1)) }

        private val BUILD_NAMES = mapOf("revanced" to "ReVanced", "rvx" to "RVX")

        /** The service whose own app, not a build patched from it, has [packageName]. */
        fun ofOwnApp(packageName: String?): MusicService? = entries.firstOrNull { it.packageName == packageName }

        /**
         * The packages an app chosen as [app] may be woken as. A service's own app stands for it and its
         * patched builds, whichever is installed; a build chosen by name is only itself.
         */
        fun appsFor(app: String): List<String> = ofOwnApp(app)?.packageNames ?: listOf(app)

        /** Each app a [link] may open in when [app] is chosen, with the link it takes there; see [appsFor]. */
        fun appLinksIn(app: String, link: String): List<Pair<String, String>> = ofOwnApp(app)?.appLinks(link) ?: listOf(app to link)

        /**
         * The service whose app, or a build patched from it, has [packageName]: one named in [packageNames], or one
         * named as patchers name them, a prefix of its own and then the app's package without its "com.google", as
         * every fork of YouTube and YouTube Music by ReVanced, Morphe and the like does, so a new one is seen as it is.
         */
        fun ofPackage(packageName: String?): MusicService? =
            entries.firstOrNull { packageName in it.packageNames } ?: packageName?.let(::patchedBuildOf)

        private fun patchedBuildOf(packageName: String): MusicService? = when {
            packageName.endsWith(PATCHED_YOUTUBE_MUSIC) -> YOUTUBE_MUSIC
            packageName.endsWith(PATCHED_YOUTUBE) -> YOUTUBE
            else -> null
        }

        /** How a patched YouTube Music's package ends, whatever the patcher's own name before it. */
        private const val PATCHED_YOUTUBE_MUSIC = ".android.apps.youtube.music"

        /** How a patched YouTube's package ends. */
        private const val PATCHED_YOUTUBE = ".android.youtube"
    }
}

/**
 * Whether [one] and [other] are the same app, or [one] is a service's own app, not [installed], and
 * [other] stands in for it: a build patched from it, or one that plays its songs, as YouTube's TV app
 * does YouTube Music's. Installed, it's only itself, as each build is an app of its own, and so is a
 * build chosen by name.
 */
internal fun sameApp(one: String?, other: String?, installed: (String) -> Boolean): Boolean =
    one == other || (one != null && !installed(one) && MusicService.ofOwnApp(one)?.appPackages?.contains(other) == true)

private fun qobuzAppLink(url: HttpUrl): String? = url.takeIf { it.host == "play.qobuz.com" }?.newBuilder()?.host("open.qobuz.com")?.query(null)?.build()?.toString()

private fun deezerAppLink(url: HttpUrl): String? = url.pathSegments.takeIf { url.host == "www.deezer.com" && it.size == 2 && it[0] == "search" }
    ?.let { "deezer-query://www.deezer.com/search?" + query("query", it[1]) }

private fun tidalAppLink(url: HttpUrl): String? = url.queryParameter("q")?.takeIf { url.host == "listen.tidal.com" && url.pathSegments == listOf("search") }
    ?.let { "tidal://search?" + query("q", it) }

/** [name]=[value], as a link's query, for links that aren't the web's. */
private fun query(name: String, value: String): String = "https://query".toHttpUrl().newBuilder().addQueryParameter(name, value).build().encodedQuery.orEmpty()

private fun querySearchUrl(baseUrl: String, parameter: String): (String) -> String = { query ->
    baseUrl.toHttpUrl().newBuilder().addQueryParameter(parameter, query).build().toString()
}

private fun pathSearchUrl(baseUrl: String): (String) -> String = { query ->
    baseUrl.toHttpUrl().newBuilder().addPathSegment(inOnePathSegment(query)).build().toString()
}

/**
 * [query] for a search whose address is a path, e.g. Qobuz's, Deezer's and Amazon Music's: a "/" can't be in it, as they read
 * even its %2F as a separator and answer 404 (measured, with "AC/DC"), so it's a space, which finds the same songs. Every other
 * character was measured to go through (?, #, %, \, ;, &, +, :, quotes, accents, kana).
 */
internal fun inOnePathSegment(query: String): String = query.replace(slashes, " ").trim()

private val slashes = phoneRegex("""$SPACES_START\s*+/\s*+""")

/** Without a tag that names no other recording, which some services' names leave out, and then find nothing. */
internal fun searchQuery(metadata: MusicMetadata): String {
    val title = if (metadata.type == ItemType.ALBUM) SongNames.albumWithItsEdition(metadata.title) else metadata.title
    return listOf(SongNames.withoutEditionTag(title), metadata.artist).filter { it.isNotBlank() }.joinToString(" ")
}

/** Whether the app with [packageName] is installed, as Android lets Crosstune see it. */
internal fun Context.hasApp(packageName: String): Boolean = runCatching { packageManager.getPackageInfo(packageName, 0) }.isSuccess

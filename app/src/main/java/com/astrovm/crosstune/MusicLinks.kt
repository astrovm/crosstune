package com.astrovm.crosstune

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A link to one item on one service. [url] is canonical; [region] is the storefront for Apple Music. */
internal data class MusicLink(
    /** Null for recognized songs shared as search links rather than a music service link. */
    val service: MusicService?,
    val type: ItemType,
    val id: String,
    val url: String,
    val region: String? = null,
    /** Came from a frontend such as Invidious or Piped; [url] is still the service's own. */
    val viaFrontend: Boolean = false,
    /** Which one, when it came from one of its popular sites, so its own rule can apply. */
    val frontend: Frontend? = null,
    /** The frontend's own link, to open as is when the video isn't music. */
    val frontendUrl: String? = null
)

/** What a pasted or shared piece of text points at. */
internal sealed interface LinkInput {
    /** What the link field shows for it. */
    val text: String

    data class Link(val link: MusicLink) : LinkInput {
        override val text get() = link.url
    }
    data class ShortLink(val url: String) : LinkInput {
        override val text get() = url
    }
    /** An older Shazam link, whose song is looked up by Shazam's own [key]. */
    data class ShazamTrack(val key: String) : LinkInput {
        override val text get() = "https://www.shazam.com/track/$key"
    }
    /**
     * A song known by name rather than by a music service link: shared by Pixel Now Playing, the
     * song in words then a Google search for it, or Google's own song result, by its title only.
     * [saved] is the Recent entry it's opened again from, whose marks it keeps, and none for a song named anew.
     */
    data class RecognizedSong(val url: String, val metadata: MusicMetadata, val saved: HistoryEntry? = null) : LinkInput {
        /** The song's name, or its link when it has no artist. */
        override val text get() = if (metadata.artist.isBlank()) url else "${metadata.title} by ${metadata.artist}"
    }
}

/** Parses links, URIs and IDs from every supported source service. Pure Kotlin, no Android APIs. */
internal object MusicLinks {
    private const val NOW_PLAYING_SEARCH = "https://www.google.com/search?q="
    private val frontendSites = Frontend.SOURCES.flatMap { it.sites }.toSet()

    /**
     * Stops at quotes, angle brackets and CJK brackets, which share text often wraps links in. An apostrophe with more of the
     * address after it is no quote: ".../don't-stop-me-now/1440806041", ".../rock-'n'-roll/1". A letter of another script is no
     * more of it, as Korean says "'https://…'를".
     */
    private val urlRegex = phoneRegex(
        """https?://[^\s"'<>“”„‘’«»「」『』（）【】]++(?:(?<=[\p{L}\p{N}-])['’](?=[a-zÀ-ɏ0-9/-])[^\s"'<>“”„‘’«»「」『』（）【】]++)*+""",
        RegexOption.IGNORE_CASE
    )
    private val spotifyIdRegex = phoneRegex("""^[A-Za-z0-9]{22}$""")
    private val youtubeIdRegex = phoneRegex("""^[A-Za-z0-9_-]{11}$""")
    /** Playlist IDs, e.g. PL… for user playlists or OLAK5uy_… for albums on YouTube Music. */
    private val youtubeListRegex = phoneRegex("""^[A-Za-z0-9_-]{12,}$""")
    private val numericIdRegex = phoneRegex("""^\d+$""")
    private val googleHostRegex = phoneRegex("""(www\.)?google\.[a-z]{2,3}(\.[a-z]{2})?""")
    private val tidalIdRegex = phoneRegex("""^[A-Za-z0-9-]+$""")
    private val spotifyUrlInPageRegex =
        phoneRegex("""https://open\.spotify\.com/(?:intl-[A-Za-z-]+/)?(track|album|artist|playlist)/([A-Za-z0-9]{22})""")

    private val shortLinkHosts = setOf(
        "spotify.link", "link.deezer.com", "deezer.page.link", "dzr.page.link", "on.soundcloud.com",
        // Google's shared results, such as a song its song search found.
        "share.google"
    )
    private val itemPaths = mapOf(
        "track" to ItemType.TRACK, "album" to ItemType.ALBUM, "artist" to ItemType.ARTIST, "playlist" to ItemType.PLAYLIST
    )
    private val soundCloudReservedPaths = setOf(
        "discover", "search", "stream", "you", "upload", "charts", "pages", "settings", "messages",
        "notifications", "terms-of-use", "mobile", "people", "tags", "stations", "feed", "signin", "logout"
    )
    private val soundCloudArtistTabs = setOf(
        "tracks", "albums", "sets", "reposts", "likes", "followers", "following", "popular-tracks", "comments"
    )

    fun parse(text: String): LinkInput? {
        // A bare ID is taken for a Spotify track's, the most commonly shared item, but only as the whole text: a line of a
        // post can be a word as long.
        spotify(ItemType.TRACK, text.trim())?.let { return LinkInput.Link(it) }
        // Text with more than one link, e.g. a post sharing a song, is about the first that's music.
        return text.lineSequence().firstNotNullOfOrNull(::parseLine) ?: nowPlayingSong(text)
    }

    /**
     * What a line of a text links to, by the first of its addresses that's music. One of Spotify's own, or one without its
     * scheme, is a word of the line, or all of it.
     */
    private fun parseLine(line: String): LinkInput? {
        val urls = urlRegex.matchesIn(line).toList()
        // With a blank in it, it's no address alone: what's written beside one is no part of it. Nor is it in quotes or brackets.
        if (urls.isEmpty()) {
            val alone = line.trim().takeIf { it.none(Char::isWhitespace) && PUT_BEFORE.none(it::startsWith) }
            return alone?.let { parseOne(it.trimEnd(*URL_END)) } ?: parseWords(line)
        }
        var from = 0
        for (url in urls) {
            val words = line.substring(from, url.range.first)
            (parseWords(words) ?: parseOne(url.value.trimEnd(*URL_END)))?.let { return it }
            from = url.range.last + 1
        }
        return parseWords(line.substring(from))
    }

    /** What the first of some [words] that's a link is to. Each is without what a sentence puts around it. */
    private fun parseWords(words: String): LinkInput? {
        val apart = words.map { if (it.isWhitespace() || it in QUOTES) ' ' else it }.joinToString("").split(' ')
        return apart.firstNotNullOfOrNull { word -> parseOne(word.trim(*WORD_ENDS)) }
    }

    private fun parseOne(value: String): LinkInput? {
        spotifyUri(value)?.let { return LinkInput.Link(it) }

        // People sometimes copy a link without its scheme, e.g. "open.spotify.com/track/...".
        val url = value.toHttpUrlOrNull()
            ?: "https://$value".toHttpUrlOrNull()?.takeIf { serviceForHost(it.host) != null || it.host.isOn("shazam.com") || fromUrl(it) != null }
            ?: return null
        shazamTrack(url)?.let { return it }
        googleSong(url)?.let { return it }
        fromUrl(url)?.let { return LinkInput.Link(it) }
        // g.co also shortens Google's other links; its shared results are under /kgs.
        if (!url.host.isShortLinkHost() && !(url.host == "g.co" && url.pathSegments.firstOrNull() == "kgs")) return null
        // Short links are always served over HTTPS; upgrading avoids a blocked cleartext request.
        return LinkInput.ShortLink(url.newBuilder().scheme("https").build().toString())
    }

    /**
     * A song as Now Playing shares it: the song in the phone's language, then a Google search
     * for it. The search isn't encoded, only its spaces become "+", so it's compared as text.
     * Any other search, like one that happens to contain " by ", isn't a song. What an app shares beside it, as the search
     * alone, comes on the lines before, where a link to music is the first of the text.
     */
    private fun nowPlayingSong(text: String): LinkInput.RecognizedSong? {
        val start = text.lastIndexOf(NOW_PLAYING_SEARCH)
        if (start < 0) return null
        val song = text.substring(0, start).trim().takeLastWhile { !isLineBreak(it) }.trim()
        val search = text.substring(start).trim()
        return nowPlayingPatterns.firstNotNullOfOrNull { (shared, searched) ->
            val (first, second) = shared.split(song) ?: return@firstNotNullOfOrNull null
            val title = (if (shared.titleFirst) first else second).takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
            val artist = (if (shared.titleFirst) second else first).takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
            if (search != nowPlayingSearch(searched.fill(title, artist))) return@firstNotNullOfOrNull null
            recognizedSong(MusicMetadata(title, artist))
        }
    }

    /** One of Now Playing's wordings, "%1$s" being the title and "%2$s" the artist. */
    internal class SongPattern(text: String) {
        val titleFirst = "%1\$s" in text.substringBefore("%2\$s")
        private val words = text.split("%1\$s", "%2\$s")

        /**
         * The two names in [song], first and second, as the pattern `Before(.+)Between(.+)After` matched whole reads
         * them: the first runs to the last "Between" that leaves the second a letter.
         * In code, as that pattern tried each "Between" to the end of the text, and took time squared on a long one.
         */
        fun split(song: String): Pair<String, String>? {
            val (before, between, after) = words
            val secondEnd = song.length - after.length
            if (!song.startsWith(before) || !song.endsWith(after)) return null
            val at = song.lastIndexOf(between, secondEnd - between.length - 1).takeIf { it > before.length } ?: return null
            return song.substring(before.length, at) to song.substring(at + between.length, secondEnd)
        }

        /** The pattern with these names in it, whatever they are: "%2\$s" can be a title. */
        fun fill(title: String, artist: String): String {
            val (before, between, after) = words
            return if (titleFirst) "$before$title$between$artist$after" else "$before$artist$between$title$after"
        }
    }

    private val nowPlayingPatterns by lazy {
        NowPlayingShares.patterns.map { (shared, searched) -> SongPattern(shared) to SongPattern(searched) }
    }

    private fun nowPlayingSearch(query: String) = NOW_PLAYING_SEARCH + query.replace(' ', '+')

    /** The service a URL belongs to, even when it isn't a song, album, artist or playlist. */
    fun serviceFor(text: String): MusicService? = text.trim().toHttpUrlOrNull()?.host?.let(::serviceForHost)

    /** What [text] is a link to, without fetching anything about it. */
    fun linkFor(text: String): MusicLink? = text.trim().toHttpUrlOrNull()?.let(::fromUrl)

    /**
     * A scheme with its "//", or one of the few that go without, e.g. "spotify:" or "mailto:". A colon
     * alone is no scheme: "Re:make" and "Re:Zero" are songs.
     */
    private val schemeRegex = phoneRegex(
        """^(?:[a-z][a-z0-9+.-]*://|(?:spotify|mailto|tel|sms|geo|data|intent|market|javascript|about|file):)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * An id pasted with its address left off, e.g. one copied from a Spotify url. Twenty characters
     * is well past any title anyone types, and short enough to catch an id with a character added
     * or lost. An id mixes letters and digits, while a long one-word title, e.g.
     * "Supercalifragilisticexpialidocious", is letters only.
     */
    private val bareIdRegex = phoneRegex("""(?<![A-Za-z0-9])(?=[A-Za-z0-9]*[0-9])(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{20,}""")

    /**
     * Whether [text] was meant as a link rather than as a song's name: it carries a scheme, or a
     * host with a dot in it, e.g. "spotify:track:x" or "open.spotify.com/track/x", or it is an ID
     * pasted on its own. A link Crosstune can't open is still a link, so it is reported as one
     * instead of being looked up as a song that happens to be named "open.spotify.com/track/x".
     *
     * The dot on its own proves nothing, since names carry them too: "Mr.Big" and "S.O.S" are songs.
     * So a dotted name counts only as an address Crosstune already knows, or one with something
     * past its host, which is what makes the rest of it a link.
     *
     * Several links together are links as well, and a message with a web address in it names no song: nothing of either is looked up.
     */
    fun looksLikeALink(text: String): Boolean {
        if (urlRegex.containsMatchIn(text)) return true
        val words = text.map { if (it.isWhitespace()) ' ' else it }.joinToString("").split(' ').filter(String::isNotEmpty)
        // "www.memory" is a song, and an address goes on past its host. It can be in brackets or quotes, "(www.example.com/news)".
        val bare = words.map { word -> word.trimStart { !it.isLetterOrDigit() } }
        if (bare.any { it.startsWith("www.", ignoreCase = true) && isALink(it) }) return true
        return words.isNotEmpty() && words.all(::isALink)
    }

    private fun isALink(value: String): Boolean {
        if (schemeRegex.containsMatchIn(value)) return true
        // A bare path, e.g. "/track/11dFg", is a link with its address left off.
        if (value.startsWith('/')) return true
        // A bare id, e.g. one copied from a Spotify url, is a link with its address left off.
        if (bareIdRegex.matches(value)) return true
        val host = value.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        // A host can end in a dot, "example.com./news".
        val name = host.removeSuffix(".")
        if (!name.contains('.') || name.substringAfterLast('.').length < 2) return false
        return value.length > host.length || serviceForHost(name) != null
    }

    private val exactServiceHosts = mapOf(
        "music.youtube.com" to MusicService.YOUTUBE_MUSIC,
        "youtu.be" to MusicService.YOUTUBE,
        "dzr.page.link" to MusicService.DEEZER
    )
    private val domainServices = listOf(
        "spotify.com" to MusicService.SPOTIFY,
        "spotify.link" to MusicService.SPOTIFY,
        "youtube.com" to MusicService.YOUTUBE,
        "music.apple.com" to MusicService.APPLE_MUSIC,
        "deezer.com" to MusicService.DEEZER,
        "deezer.page.link" to MusicService.DEEZER,
        "tidal.com" to MusicService.TIDAL,
        "soundcloud.com" to MusicService.SOUNDCLOUD,
        "audiomack.com" to MusicService.AUDIOMACK,
        "prestomusic.com" to MusicService.PRESTO_MUSIC,
        "prestoclassical.co.uk" to MusicService.PRESTO_MUSIC
    )
    private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com")
    private val appleMusicHosts = setOf("music.apple.com", "geo.music.apple.com", "itunes.apple.com")
    private val segmentParsers: Map<String, (List<String>) -> MusicLink?> by lazy {
        buildMap {
            fun add(hosts: Set<String>, parser: (List<String>) -> MusicLink?) = hosts.forEach { put(it, parser) }
            add(setOf("deezer.com", "www.deezer.com"), ::deezer)
            add(setOf("tidal.com", "www.tidal.com", "listen.tidal.com"), ::tidal)
            add(setOf("soundcloud.com", "www.soundcloud.com", "m.soundcloud.com"), ::soundCloud)
            add(setOf("audiomack.com", "www.audiomack.com"), ::audiomack)
            add(prestoHosts, ::presto)
            add(setOf("shazam.com", "www.shazam.com"), ::shazamSong)
        }
    }

    private fun serviceForHost(host: String): MusicService? =
        exactServiceHosts[host]
            ?: domainServices.firstOrNull { (domain, _) -> host.isOn(domain) }?.second
            ?: MusicService.BANDCAMP.takeIf { host.endsWith(".bandcamp.com") }

    /** True for [domain] itself and its subdomains, but not look-alikes such as "notdeezer.com". */
    private fun String.isOn(domain: String) = this == domain || endsWith(".$domain")

    fun extractFirstUrl(text: String): String? = urlRegex.find(text)?.value?.trimEnd(*URL_END)

    /** What ends a sentence around a link rather than the link. */
    private val URL_END = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '。', '、')

    /** The same around a word, which can have its own start too. */
    private val WORD_ENDS = URL_END + charArrayOf('(', '[', '{', '\'', '‘', '’')

    /** What a sentence puts before a link that's no part of it. */
    private val PUT_BEFORE = QUOTES + "([{'‘’"

    /** What share text wraps a link in, an apostrophe aside. */
    private const val QUOTES = "\"<>“”„«»「」『』（）【】"

    /** Short-link landing pages sometimes redirect with JavaScript; the target URL is still in the HTML. */
    fun fromPage(html: String): MusicLink? {
        val match = spotifyUrlInPageRegex.find(html) ?: return null
        return spotify(itemPaths.getValue(match.groupValues[1]), match.groupValues[2])
    }

    fun fromUrl(url: HttpUrl): MusicLink? {
        val host = url.host
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        segmentParsers[host]?.let { return it(segments) }
        return when {
            host.isOn("spotify.com") -> spotifyUrl(url, segments)
            host == "youtu.be" -> segments.firstOrNull()?.let { youtube(MusicService.YOUTUBE, it) }
            host == "music.youtube.com" -> youtubeWatch(MusicService.YOUTUBE_MUSIC, url, segments)
            host in youtubeHosts -> youtubeWatch(MusicService.YOUTUBE, url, segments)
            host in appleMusicHosts -> appleMusic(url, segments)
            host.endsWith(".bandcamp.com") && host != "daily.bandcamp.com" -> bandcamp(host, segments)
            // Invidious and Piped, on any of their many sites, use YouTube's own watch links; the
            // popular sites' other video paths are recognised too.
            segments == listOf("watch") || host in frontendSites -> frontendVideo(url, segments)
            else -> null
        }
    }

    private fun spotifyUri(value: String): MusicLink? {
        if (!value.startsWith("spotify:", ignoreCase = true)) return null
        val parts = value.split(':')
        if (parts.size != 3) return null
        return itemPaths[parts[1].lowercase()]?.let { spotify(it, parts[2]) }
    }

    private fun spotifyUrl(url: HttpUrl, segments: List<String>): MusicLink? {
        url.queryParameter("uri")?.let { spotifyUri(it) ?: spotify(ItemType.TRACK, it) }?.let { return it }
        return typedItem(segments) { type, id -> spotify(type, id) }
    }

    private fun spotify(type: ItemType, id: String): MusicLink? {
        if (!spotifyIdRegex.matches(id)) return null
        return MusicLink(MusicService.SPOTIFY, type, id, "https://open.spotify.com/${type.name.lowercase()}/$id")
    }

    private fun youtubeWatch(service: MusicService, url: HttpUrl, segments: List<String>): MusicLink? = when {
        segments == listOf("watch") -> url.queryParameter("v")?.let { youtube(service, it) }
        segments.size == 2 && segments[0] in setOf("shorts", "live") -> youtube(service, segments[1])
        segments == listOf("playlist") -> url.queryParameter("list")?.takeIf { youtubeListRegex.matches(it) }?.let { list ->
            MusicLink(service, ItemType.PLAYLIST, list, "${youtubeBase(service)}/playlist?list=$list")
        }
        service == MusicService.YOUTUBE_MUSIC -> youtubeMusicBrowse(segments)
        else -> null
    }

    /** YouTube Music's own pages for an album and an artist. */
    private fun youtubeMusicBrowse(segments: List<String>): MusicLink? {
        if (segments.size != 2) return null
        val (kind, id) = segments
        return when {
            kind == "browse" && id.startsWith("MPREb_") -> MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.ALBUM, id, "https://music.youtube.com/browse/$id")
            kind == "channel" && id.startsWith("UC") -> MusicLink(MusicService.YOUTUBE_MUSIC, ItemType.ARTIST, id, "https://music.youtube.com/channel/$id")
            else -> null
        }
    }

    private fun frontendVideo(url: HttpUrl, segments: List<String>): MusicLink? {
        val id = when {
            segments == listOf("watch") -> url.queryParameter("v")
            segments.size == 2 && segments[0] in setOf("shorts", "live", "embed") -> segments[1]
            else -> null
        }
        val frontend = Frontend.SOURCES.firstOrNull { url.host in it.sites }
        return id?.let { youtube(MusicService.YOUTUBE, it) }?.copy(viaFrontend = true, frontend = frontend, frontendUrl = url.toString())
    }

    private fun youtube(service: MusicService, id: String): MusicLink? {
        if (!youtubeIdRegex.matches(id)) return null
        return MusicLink(service, ItemType.TRACK, id, "${youtubeBase(service)}/watch?v=$id")
    }

    /** audiomack.com/{artist}/{song|album|playlist}/{slug}; the id keeps the artist and slug. */
    private fun audiomack(segments: List<String>): MusicLink? {
        if (segments.size != 3) return null
        val type = mapOf("song" to ItemType.TRACK, "album" to ItemType.ALBUM, "playlist" to ItemType.PLAYLIST)[segments[1]] ?: return null
        return MusicLink(MusicService.AUDIOMACK, type, "${segments[0]}/${segments[2]}", "https://audiomack.com/${segments.joinToString("/")}")
    }

    /** Presto's app and shop, and the shop's old name, which still sends its links there. */
    private val prestoHosts = setOf(
        "streaming.prestomusic.com", "prestomusic.com", "www.prestomusic.com",
        "prestoclassical.co.uk", "www.prestoclassical.co.uk", "secure.prestoclassical.co.uk"
    )

    /**
     * A Presto Music album, as its app shares it, streaming.prestomusic.com/album/{code}, or as its shop links it,
     * www.prestomusic.com/{genre}/products/{code}--{name}, whatever the shop puts before that. Either opens as the
     * app's, which the app opens.
     */
    private fun presto(segments: List<String>): MusicLink? {
        val products = segments.indexOf("products")
        val code = when {
            segments.size == 2 && segments[0] == "album" -> segments[1]
            products > 0 && products == segments.size - 2 -> segments.last().substringBefore("--")
            else -> null
        }?.takeIf { numericIdRegex.matches(it) } ?: return null
        return MusicLink(MusicService.PRESTO_MUSIC, ItemType.ALBUM, code, Presto.albumUrl(code))
    }

    /** music.apple.com/{region}/{song|album|artist|playlist}/{slug}/{id}, where album?i= is a song. */
    private fun appleMusic(url: HttpUrl, segments: List<String>): MusicLink? {
        val region = segments.firstOrNull()?.takeIf { it.length == 2 }?.lowercase() ?: "us"
        val typeIndex = segments.indexOfFirst { it in setOf("song", "album", "artist", "playlist") }
        if (typeIndex == -1 || typeIndex == segments.lastIndex) return null
        val id = segments.last().removePrefix("id")
        // An empty or broken "i" still leaves a valid album link.
        val trackId = url.queryParameter("i")?.takeIf { numericIdRegex.matches(it) }
        val (type, itemId) = when (segments[typeIndex]) {
            "song" -> ItemType.TRACK to id
            "album" -> if (trackId != null) ItemType.TRACK to trackId else ItemType.ALBUM to id
            "artist" -> ItemType.ARTIST to id
            else -> return MusicLink(MusicService.APPLE_MUSIC, ItemType.PLAYLIST, id, canonical(url), region)
                .takeIf { id.startsWith("pl.") }
        }
        if (!numericIdRegex.matches(itemId)) return null
        return MusicLink(MusicService.APPLE_MUSIC, type, itemId, canonical(url), region)
    }

    /**
     * Shazam's song pages, shazam.com/song/{id}/{name}, go by the song's Apple Music ID, so it
     * opens as that song. Its own pages are blank without JavaScript, but Apple's lookup isn't.
     */
    private fun shazamSong(segments: List<String>): MusicLink? {
        if (segments.firstOrNull() != "song") return null
        val id = segments.getOrNull(1)?.takeIf { numericIdRegex.matches(it) } ?: return null
        return MusicLink(MusicService.APPLE_MUSIC, ItemType.TRACK, id, "https://music.apple.com/us/song/$id", "us")
    }

    /** Older Shazam links, shazam.com/track/{key}/{name}, use Shazam's own key for the song. */
    private fun shazamTrack(url: HttpUrl): LinkInput.ShazamTrack? {
        if (!url.host.isOn("shazam.com")) return null
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        if (segments.firstOrNull() != "track") return null
        return segments.getOrNull(1)?.takeIf { numericIdRegex.matches(it) }?.let { LinkInput.ShazamTrack(it) }
    }

    /**
     * A Google result for one thing, such as a song its song search found: a search with the
     * thing's Knowledge Graph ID, "kgmid". It only says the song's title, so it's searched by that.
     */
    fun googleSong(url: HttpUrl): LinkInput.RecognizedSong? {
        if (!url.host.isGoogle() || url.pathSegments != listOf("search")) return null
        val id = url.queryParameter("kgmid")?.takeIf { it.isNotBlank() } ?: return null
        val title = url.queryParameter("q")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val canonical = "https://www.google.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", title).addQueryParameter("kgmid", id).build().toString()
        return LinkInput.RecognizedSong(canonical, MusicMetadata(title, ""))
    }

    /** Google's own sites, e.g. google.com or google.com.ar, but not "notgoogle.com". */
    private fun String.isGoogle() = googleHostRegex.matches(this)

    /**
     * A song known only by name, kept as a Google search for it, as Now Playing shares it. Its length,
     * when the app playing it says, comes after, as a single and an album take can share a name.
     */
    fun recognizedSong(metadata: MusicMetadata): LinkInput.RecognizedSong {
        val search = "https://www.google.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", if (metadata.artist.isBlank()) metadata.title else "${metadata.title} by ${metadata.artist}")
        metadata.lengthMs?.let { search.fragment("length=$it") }
        return LinkInput.RecognizedSong(search.build().toString(), metadata)
    }

    private fun deezer(segments: List<String>): MusicLink? = typedItem(segments) { type, id ->
        MusicLink(MusicService.DEEZER, type, id, "https://www.deezer.com/${type.name.lowercase()}/$id").takeIf { numericIdRegex.matches(id) }
    }

    /** A song's link may be under its album's, "album/123/track/456": the song is what's meant. */
    private fun tidal(segments: List<String>): MusicLink? = typedItem(segments.subList(segments.indexOfLast { it.lowercase() in itemPaths }.coerceAtLeast(0), segments.size)) { type, id ->
        MusicLink(MusicService.TIDAL, type, id, "https://tidal.com/${type.name.lowercase()}/$id").takeIf { tidalIdRegex.matches(id) }
    }

    /** soundcloud.com/{artist}, /{artist}/{track} and /{artist}/sets/{playlist}. */
    private fun soundCloud(segments: List<String>): MusicLink? {
        val artist = segments.firstOrNull()?.takeIf { it !in soundCloudReservedPaths } ?: return null
        val type = when {
            segments.size == 1 -> ItemType.ARTIST
            segments.size == 2 && segments[1] in soundCloudArtistTabs -> ItemType.ARTIST
            segments.size == 2 -> ItemType.TRACK
            segments.size == 3 && segments[1] == "sets" -> ItemType.PLAYLIST
            else -> return null
        }
        val path = if (type == ItemType.ARTIST) listOf(artist) else segments
        val id = path.joinToString("/")
        return MusicLink(MusicService.SOUNDCLOUD, type, id, "https://soundcloud.com/$id")
    }

    private fun bandcamp(host: String, segments: List<String>): MusicLink? {
        if (segments.size != 2) return null
        val type = when (segments[0]) {
            "track" -> ItemType.TRACK
            "album" -> ItemType.ALBUM
            else -> return null
        }
        val id = "$host/${segments[0]}/${segments[1]}"
        return MusicLink(MusicService.BANDCAMP, type, id, "https://$id")
    }

    /** Finds "{track|album|artist|playlist}/{id}" anywhere in the path, e.g. after a locale prefix. */
    private fun typedItem(segments: List<String>, build: (ItemType, String) -> MusicLink?): MusicLink? =
        segments.indices.firstNotNullOfOrNull { index ->
            val type = itemPaths[segments[index].lowercase()] ?: return@firstNotNullOfOrNull null
            segments.getOrNull(index + 1)?.let { build(type, it) }
        }

    private fun canonical(url: HttpUrl): String {
        val trackId = url.queryParameter("i")?.takeIf { numericIdRegex.matches(it) }
        return url.newBuilder().scheme("https").query(null)
            .apply { if (trackId != null) addQueryParameter("i", trackId) }
            .build().toString()
    }

    private fun String.isShortLinkHost() = this in shortLinkHosts || endsWith(".spotify.link")
}

private val youtubeServices = setOf(MusicService.YOUTUBE, MusicService.YOUTUBE_MUSIC)

private fun youtubeBase(service: MusicService?) =
    if (service == MusicService.YOUTUBE_MUSIC) "https://music.youtube.com" else "https://www.youtube.com"

private fun MusicLink.youtubePageOn(service: MusicService?, expected: ItemType, path: String): String? {
    if (type != expected || this.service !in youtubeServices || service !in youtubeServices) return null
    return "${youtubeBase(service)}/$path$id"
}

/** This YouTube or YouTube Music playlist's own page on [service], if that's one of the two. */
internal fun MusicLink.youtubePlaylistOn(service: MusicService?): String? =
    youtubePageOn(service, ItemType.PLAYLIST, "playlist?list=")

/**
 * This YouTube or YouTube Music video's own page on [service], if that's one of the two. The two
 * apps play the same videos, so one opens as itself in the other: a search for the title finds
 * another recording, or none, and never the video the user picked.
 */
internal fun MusicLink.youtubeVideoOn(service: MusicService?): String? =
    youtubePageOn(service, ItemType.TRACK, "watch?v=")

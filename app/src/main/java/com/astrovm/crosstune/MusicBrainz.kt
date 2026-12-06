package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** The year a song first came out and the album it first came out on, when MusicBrainz is sure of them. */
internal data class ReleaseFacts(val year: Int, val album: String?)

/**
 * When a song first came out and on what album, from MusicBrainz, which people keep in order. Asked
 * rather than left to ChatGPT's web search, which gave another year or album each time it was asked.
 * Anything it isn't sure of is left out: a wrong year or album is worse than none. What it found is
 * kept in [cache], so a song is asked about once.
 */
internal class MusicBrainz(
    private val client: OkHttpClient,
    /** The app's own version, which MusicBrainz asks a caller to give so a problem can be traced back. */
    private val versionName: String,
    private val cache: LookupCache,
    /** Whose turn it is to ask, shared by every user of MusicBrainz in the app; see [MainActivity.musicBrainzTurn]. */
    private val turn: Turn,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** How long to leave between two requests, which MusicBrainz limits to one a second; tests pass 0. */
    private val gapMs: Long = ASK_GAP_MS
) {
    /** The same artist-name lookup for single songs and queues. */
    val matcherArtistAliases: suspend (String) -> Set<String>? = ::artistAliases

    /** Names MusicBrainz gives one exact artist; ambiguous names do not establish an identity. */
    suspend fun artistAliases(name: String): Set<String>? {
        val wanted = SongNames.normalize(name)
        if (wanted.isEmpty()) return emptySet()
        val key = "artist-aliases|$name"
        cache.get(key)?.let { return JSONArray(it).strings().toSet() }
        val aliases = try {
            val url = "$API/artist".toHttpUrl().newBuilder().addQueryParameter("query", "artist:${quoted(name)}")
                .addQueryParameter("limit", "10").build()
            val artists = get(url).optJSONArray("artists").objects().filter { it.optString("id").isNotBlank() }.map { artist ->
                (listOf(artist.optString("name")) + artist.optJSONArray("aliases").objects()
                    .filter { it.optString("type") == "Artist name" }.map { it.optString("name") }).filter(String::isNotBlank).toSet()
            }.filter { names -> names.any { SongNames.normalize(it) == wanted } }
            artists.singleOrNull().orEmpty()
        } catch (_: IOException) {
            return null
        } catch (_: JSONException) {
            return null
        }
        cache.keep(key, JSONArray(aliases.toList()).toString())
        return aliases
    }

    /** [song]'s facts; null when MusicBrainz isn't sure which song it is, or couldn't be asked. */
    suspend fun release(song: MusicMetadata): ReleaseFacts? {
        val artist = SongNames.artistNames(song.artist).firstOrNull() ?: return null
        val title = SongNames.withoutEditionTag(song.title).trim().ifEmpty { return null }
        val key = "release|${song.title}|${song.artist}"
        cache.get(key)?.let { return read(it) }
        val facts = try {
            find(song, title, artist)
        } catch (_: IOException) {
            // Not kept, it's just asked again.
            return null
        } catch (_: JSONException) {
            return null
        }
        // An answer of none is kept too, so the song gets the same facts, or none, every time.
        cache.keep(key, facts?.let { JSONObject().put("year", it.year).put("album", it.album).toString() }.orEmpty())
        return facts
    }

    /**
     * The Spotify id of the artist called [name], from the links MusicBrainz keeps of them; null when it
     * has none, knows no artist of that name, or couldn't be asked. Kept in [cache] like the facts.
     */
    suspend fun spotifyArtist(name: String): String? {
        val key = "spotify-artist|$name"
        cache.get(key)?.let { return it.ifEmpty { null } }
        val id = try {
            findSpotifyArtist(name)
        } catch (_: IOException) {
            return null
        } catch (_: JSONException) {
            return null
        }
        cache.keep(key, id.orEmpty())
        return id
    }

    private suspend fun findSpotifyArtist(name: String): String? {
        val search = "$API/artist".toHttpUrl().newBuilder().addQueryParameter("query", "artist:${quoted(name)}").addQueryParameter("limit", "5").build()
        // The first called just that, not one with more to their name, as a tribute act has. Should it be another artist
        // who goes by it, the song isn't among their songs, so none is found.
        val artist = get(search).optJSONArray("artists").objects().firstOrNull { SongNames.normalize(it.optString("name")) == SongNames.normalize(name) } ?: return null
        val links = get("$API/artist/${artist.getString("id")}".toHttpUrl().newBuilder().addQueryParameter("inc", "url-rels").build())
        return links.optJSONArray("relations").objects()
            .firstNotNullOfOrNull { SPOTIFY_ARTIST.matchEntire(it.optJSONObject("url")?.optString("resource").orEmpty())?.groupValues?.get(1) }
    }

    /**
     * ISRCs of the one artist MusicBrainz links to the artist page [link] is, as it links an artist to their pages on
     * other services; empty when it links that page to no one, or to more than one, or [link] is no page it keeps; null
     * when it couldn't be asked. Kept in [cache] like the facts.
     */
    suspend fun linkedArtistIsrcs(link: MusicLink): List<String>? {
        val pages = artistPages(link).ifEmpty { return emptyList() }
        val key = "linked-artist-isrcs|${pages.first()}"
        cache.get(key)?.let { return JSONArray(it).strings() }
        val isrcs = try {
            findLinkedArtistIsrcs(pages)
        } catch (_: IOException) {
            return null
        } catch (_: JSONException) {
            return null
        }
        cache.keep(key, JSONArray(isrcs).toString())
        return isrcs
    }

    private suspend fun findLinkedArtistIsrcs(pages: List<String>): List<String> {
        val lookup = "$API/url".toHttpUrl().newBuilder().apply { pages.forEach { addQueryParameter("resource", it) } }
            .addQueryParameter("inc", "artist-rels").build()
        // Asked for one page, MusicBrainz answers that one, or 404; asked for more, a list of those it has.
        val answer = get(lookup, notFound = JSONObject())
        val urls = answer.optJSONArray("urls")?.objects() ?: listOf(answer)
        val artist = urls.flatMap { it.optJSONArray("relations").objects() }.mapNotNull { it.optJSONObject("artist")?.nonBlankString("id") }
            .distinct().singleOrNull() ?: return emptyList()
        val search = "$API/recording".toHttpUrl().newBuilder().addQueryParameter("query", "arid:$artist AND isrc:*")
            .addQueryParameter("limit", ISRC_RECORDINGS.toString()).build()
        return get(search).optJSONArray("recordings").objects().flatMap { it.optJSONArray("isrcs").strings() }.map(String::trim)
            .filter(String::isNotEmpty).distinct()
    }

    private fun read(kept: String): ReleaseFacts? =
        kept.takeIf { it.isNotEmpty() }?.let { JSONObject(it) }?.let { ReleaseFacts(it.getInt("year"), it.optString("album").ifEmpty { null }) }

    private suspend fun find(song: MusicMetadata, title: String, artist: String): ReleaseFacts? {
        val wanted = SongNames.artists(song.artist)
        // The same recordings of the song by the same artist, the earliest out first. The first of them is
        // where the song first came out: its live takes, remixes and covers come after it.
        val found = search(title, artist).filter { isTheSong(it, song.title, wanted) }.sortedBy { it.getString("first-release-date") }
        val recordings = found.filter { it.optString("disambiguation").isEmpty() }
        val year = recordings.firstOrNull()?.let { yearOf(it.getString("first-release-date")) } ?: return null
        // A recording with a note, "live, 1997" or "radio edit", isn't the song's first. But one from before that
        // year might be, as the original of "Creep" is noted "explicit": it isn't sure when the song came out.
        if (found.any { (yearOf(it.getString("first-release-date")) ?: year) < year }) return null
        // The album is looked for on the recordings from that year, as the one asked about may be on none that
        // MusicBrainz lists with it: a plain album is its song's own, a compilation's or a live one is another's.
        val album = recordings.filter { yearOf(it.getString("first-release-date")) == year }.take(RECORDINGS_TRIED)
            .firstNotNullOfOrNull { albumOf(it.getString("id"), year) }
        return ReleaseFacts(year, album)
    }

    /** The recordings MusicBrainz has of [title] by [artist] on official albums, singles and EPs, 100 at most. */
    private suspend fun search(title: String, artist: String): List<JSONObject> {
        val url = "$API/recording".toHttpUrl().newBuilder()
            .addQueryParameter("query", "recording:${quoted(title)} AND artist:${quoted(artist)} AND status:official AND primarytype:(album OR single OR ep)")
            .addQueryParameter("limit", "100")
            .build()
        return get(url).optJSONArray("recordings").objects()
    }

    /**
     * Whether [recording] is the song [title] by [wanted] and not another take of it: one only on live albums is
     * one. Nor does one without a date say when.
     */
    private fun isTheSong(recording: JSONObject, title: String, wanted: Set<String>): Boolean {
        val releases = recording.optJSONArray("releases").objects()
        val live = releases.isNotEmpty() && releases.all { release -> "Live" in release.optJSONObject("release-group")?.optJSONArray("secondary-types").strings() }
        return !live && yearOf(recording.optString("first-release-date")) != null &&
            SongNames.same(recording.optString("title"), title) && credited(recording).any(wanted::contains)
    }

    /** Who [recording] is credited to, as the names [SongNames.artists] gives, and the other names its artists go by. */
    private fun credited(recording: JSONObject): Set<String> {
        val credit = recording.optJSONArray("artist-credit").objects()
        val names = credit.flatMap { part ->
            val artist = part.optJSONObject("artist")
            listOf(artist?.optString("name").orEmpty()) + artist?.optJSONArray("aliases").objects().map { it.optString("name") }
        }
        return SongNames.artists(credit.joinToString("") { it.optString("name") + it.optString("joinphrase") }) + names.map(SongNames::normalize)
    }

    /**
     * The plain album, not a compilation, a live one or a soundtrack, that the recording [id] first came out on in
     * [year] or the year after; null when there's none, or two of them came out the same day.
     */
    private suspend fun albumOf(id: String, year: Int): String? {
        val url = "$API/release".toHttpUrl().newBuilder()
            .addQueryParameter("recording", id)
            .addQueryParameter("status", "official")
            .addQueryParameter("type", "album")
            .addQueryParameter("inc", "release-groups")
            .addQueryParameter("limit", "100")
            .build()
        val albums = get(url).optJSONArray("releases").objects().mapNotNull { it.optJSONObject("release-group") }
            .filter { it.optString("primary-type") == "Album" && it.optJSONArray("secondary-types").strings().isEmpty() }
            .distinctBy { it.optString("id") }
            .filter { group -> yearOf(group.optString("first-release-date"))?.let { it in year..year + 1 } == true }
        val first = albums.minOfOrNull { it.getString("first-release-date") } ?: return null
        return albums.filter { it.getString("first-release-date") == first }.map { it.optString("title") }.distinct().singleOrNull()
    }

    /** [text] as a phrase in a search; quotes and backslashes are all that mean anything inside one. */
    private fun quoted(text: String) = "\"${text.replace("\"", "").replace("\\", "")}\""

    private fun yearOf(date: String): Int? = date.take(YEAR_DIGITS).takeIf { it.length == YEAR_DIGITS }?.toIntOrNull()

    /** What MusicBrainz answers at [url], or [notFound], when given, for a 404. */
    private suspend fun get(url: HttpUrl, notFound: JSONObject? = null): JSONObject = turn.asking.withLock {
        delay(maxOf(0, turn.askedAt + gapMs - System.currentTimeMillis()))
        // MusicBrainz turns away a request that doesn't say who it is.
        val request = Request.Builder().url(url).header("User-Agent", "Crosstune/$versionName (https://github.com/astrovm/crosstune)").header("Accept", "application/json").get().build()
        try {
            client.newCall(request).answer(ioDispatcher) { response ->
                when {
                    notFound != null && response.code == HTTP_NOT_FOUND -> notFound
                    !response.isSuccessful -> throw IOException("MusicBrainz returned ${response.code}")
                    else -> JSONObject(response.body.stringAtMost())
                }
            }
        } finally {
            turn.askedAt = System.currentTimeMillis()
        }
    }

    /** Whose turn it is to ask, and when it last was, for one app: its own lookups, and its queue's, which looks songs up on its own. */
    class Turn {
        internal val asking = Mutex()
        internal var askedAt = 0L
    }

    companion object {
        /** How long to leave between two requests, as MusicBrainz takes one a second. */
        const val ASK_GAP_MS = 1100L

        private const val API = "https://musicbrainz.org/ws/2"
        private val SPOTIFY_ARTIST = phoneRegex("""https://open\.spotify\.com/artist/([A-Za-z0-9]{22})""")
        private const val YEAR_DIGITS = 4

        /** A song's recordings from its first year whose albums are looked at, to stay inside MusicBrainz's one request a second. */
        private const val RECORDINGS_TRIED = 3

        /** How many of an artist's recordings with an ISRC are asked for; TIDAL is asked by the first few codes. */
        private const val ISRC_RECORDINGS = 5

        private const val HTTP_NOT_FOUND = 404

        /**
         * The addresses MusicBrainz may keep for the artist page [link] is: Spotify's, YouTube Music's under both of
         * YouTube's hosts, and Apple Music's under the link's storefront, the US's or the UK's, as editors add them from
         * theirs, and in its older form. None for another service's.
         */
        fun artistPages(link: MusicLink): List<String> = when (link.service) {
            MusicService.SPOTIFY -> listOf("https://open.spotify.com/artist/${link.id}")
            MusicService.YOUTUBE_MUSIC -> listOf("https://music.youtube.com/channel/${link.id}", "https://www.youtube.com/channel/${link.id}")
            MusicService.APPLE_MUSIC -> listOfNotNull(link.region, "us", "gb").distinct().flatMap { store ->
                listOf("https://music.apple.com/$store/artist/${link.id}", "https://itunes.apple.com/$store/artist/id${link.id}")
            }
            else -> emptyList()
        }
    }
}

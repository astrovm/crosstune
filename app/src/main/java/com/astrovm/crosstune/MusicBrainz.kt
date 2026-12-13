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
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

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
    private val gapMs: Long = ASK_GAP_MS,
    /** How long to leave MusicBrainz alone after it says it's busy without saying for how long; tests pass 0. */
    private val busyWaitMs: Long = BUSY_WAIT_MS,
    /** The time of day in milliseconds, which a busy MusicBrainz may name as when to come back. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** How long, at least, before each time a busy MusicBrainz is asked again, and so how many times it is; tests pass 0s. */
    private val againAfterMs: List<Long> = AGAIN_AFTER_MS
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
        val artist = SongNames.firstArtist(song.artist) ?: return null
        val title = SongNames.withoutEditionTag(song.title).trim().ifEmpty { return null }
        val key = "release|${song.title}|${song.artist}" + if (SongNames.bandName(artist) != null) "|band" else ""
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
     * has none or knows no such artist. Let a failed request reach the matcher so it won't cache a miss.
     */
    suspend fun spotifyArtist(name: String): String? {
        val key = "spotify-artist|$name"
        cache.get(key)?.let { return it.ifEmpty { null } }
        val id = findSpotifyArtist(name)
        cache.keep(key, id.orEmpty())
        return id
    }

    /**
     * Find the recording by title and artist, then compare the source ISRC here on the phone. A release on
     * Spotify must be both that recording's and the same album. Don't pick between conflicting album links.
     */
    suspend fun spotifyAlbum(song: MusicMetadata): String? {
        val code = song.isrc?.takeIf { it.isNotBlank() } ?: return null
        val title = song.album?.let(SongNames::normalize)?.takeIf { it.isNotBlank() } ?: return null
        if ((song.lengthMs ?: 0) <= 0 || song.artist.isBlank()) return null
        val recording = recordingIdFor(song, code) ?: return null
        return spotifyAlbumOnReleases(recording, title)
    }

    private suspend fun recordingIdFor(song: MusicMetadata, code: String): String? {
        val wanted = SongNames.artists(song.artist)
        return recordings("recording:${quoted(song.title)} AND artist:${quoted(song.artist)}", ISRC_RECORDINGS)
            .filter {
                code in it.optJSONArray("isrcs").strings() && SongNames.sameVersion(song.title, it.optString("title")) &&
                    credited(it).any(wanted::contains)
            }
            .mapNotNull { it.nonBlankString("id") }.distinct().singleOrNull()
    }

    private suspend fun spotifyAlbumOnReleases(recording: String, title: String): String? {
        val url = "$API/release".toHttpUrl().newBuilder()
            .addQueryParameter("recording", recording).addQueryParameter("inc", "url-rels")
            .addQueryParameter("limit", "100").build()
        return get(url).getJSONArray("releases").objects()
            .filter { it.optString("status") == "Official" && SongNames.normalize(it.optString("title")) == title }
            .flatMap { it.optJSONArray("relations").objects() }
            .mapNotNull(::spotifyAlbumId)
            .distinct().singleOrNull()
    }

    private fun spotifyAlbumId(relation: JSONObject): String? =
        MusicLinks.linkFor(relation.optJSONObject("url")?.optString("resource").orEmpty())
            ?.takeIf { it.service == MusicService.SPOTIFY && it.type == ItemType.ALBUM }?.id

    private suspend fun findSpotifyArtist(name: String): String? {
        val search = "$API/artist".toHttpUrl().newBuilder().addQueryParameter("query", "artist:${quoted(name)}").addQueryParameter("limit", "5").build()
        // The first called just that, not one with more to their name, as a tribute act has. Should it be another artist
        // who goes by it, the song isn't among their songs, so none is found.
        val artist = get(search).getJSONArray("artists").objects().firstOrNull { SongNames.normalize(it.optString("name")) == SongNames.normalize(name) } ?: return null
        val links = get("$API/artist/${artist.getString("id")}".toHttpUrl().newBuilder().addQueryParameter("inc", "url-rels").build())
        return links.getJSONArray("relations").objects()
            .firstNotNullOfOrNull { SPOTIFY_ARTIST.matchEntire(it.optJSONObject("url")?.optString("resource").orEmpty())?.groupValues?.get(1) }
    }

    /**
     * ISRCs of the recordings MusicBrainz credits to the one artist it keeps the artist page [link] as the own page of,
     * when [named] takes that artist's name; empty when it keeps that page as no one's, or as more than one's, or the
     * artist is named otherwise, or [link] is no page it keeps; null when it couldn't be asked. What it found is kept in
     * [cache] like the facts. Finding none isn't: the matcher keeps its own miss for a while, and MusicBrainz's editors
     * may link the page after that.
     */
    suspend fun linkedArtistIsrcs(link: MusicLink, named: (String) -> Boolean): List<String>? {
        val pages = artistPages(link).ifEmpty { return emptyList() }
        val key = "linked-artist|${pages.first()}"
        val artist = cache.get(key)?.let(::JSONObject) ?: try {
            findLinkedArtist(pages)?.also { cache.keep(key, it.toString()) }
        } catch (_: IOException) {
            return null
        } catch (_: JSONException) {
            return null
        }
        return artist?.takeIf { named(it.optString("name")) }?.optJSONArray("isrcs").strings()
    }

    /** The artist whose own page MusicBrainz keeps any of [pages] as, their name and their recordings' ISRCs; null for none. */
    private suspend fun findLinkedArtist(pages: List<String>): JSONObject? {
        val lookup = "$API/url".toHttpUrl().newBuilder().apply { pages.forEach { addQueryParameter("resource", it) } }
            .addQueryParameter("inc", "artist-rels").build()
        // Asked for one page, MusicBrainz answers that one, or 404; asked for more, a list of those it has.
        val answer = get(lookup, notFound = JSONObject())
        val urls = answer.optJSONArray("urls")?.objects() ?: listOf(answer)
        // Only a page MusicBrainz keeps as the artist's own, as their Spotify page or YouTube channel, and still theirs.
        val artist = urls.flatMap { it.optJSONArray("relations").objects() }
            .filter { it.optString("type") in ARTIST_PAGE_TYPES && !it.optBoolean("ended") }
            .mapNotNull { it.optJSONObject("artist")?.takeIf { artist -> artist.nonBlankString("id") != null } }
            .distinctBy { it.optString("id") }.singleOrNull() ?: return null
        val id = artist.optString("id")
        val search = "$API/recording".toHttpUrl().newBuilder().addQueryParameter("query", "arid:$id AND isrc:*")
            .addQueryParameter("limit", ISRC_RECORDINGS.toString()).build()
        // Only those credited to the artist alone: a song with another is often under the other's name on TIDAL.
        val isrcs = get(search).optJSONArray("recordings").objects()
            .filter { recording -> recording.optJSONArray("artist-credit").objects().map { it.optJSONObject("artist")?.optString("id") } == listOf(id) }
            .flatMap { it.optJSONArray("isrcs").strings() }.map(String::trim).filter(String::isNotEmpty).distinct()
        return if (isrcs.isEmpty()) null else JSONObject().put("name", artist.optString("name")).put("isrcs", JSONArray(isrcs))
    }

    private fun read(kept: String): ReleaseFacts? =
        kept.takeIf { it.isNotEmpty() }?.let { JSONObject(it) }?.let { ReleaseFacts(it.getInt("year"), it.optString("album").ifEmpty { null }) }

    private suspend fun find(song: MusicMetadata, title: String, artist: String): ReleaseFacts? {
        val wanted = SongNames.artists(song.artist, SongNames.bandName(song.artist))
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
    private suspend fun search(title: String, artist: String): List<JSONObject> =
        recordings("recording:${quoted(title)} AND artist:${quoted(artist)} AND status:official AND primarytype:(album OR single OR ep)", 100)

    private suspend fun recordings(query: String, limit: Int): List<JSONObject> {
        val url = "$API/recording".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("limit", limit.toString())
            .build()
        return get(url).getJSONArray("recordings").objects()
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
        return SongNames.artists(credit.joinToString("") { it.optString("name") + it.optString("joinphrase") }) + names.map { SongNames.normalize(SongNames.narrowName(it)) }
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

    /**
     * What MusicBrainz answers at [url], or [notFound], when given, for a 404. A busy MusicBrainz is asked again after each
     * of [againAfterMs], or longer when it asks for longer: it turns an address away for a few seconds at a time, and
     * asking again at once, or after only the second it asks for, was turned away again for one link in three. The turn
     * is held all along, so the app's other lookups wait their turn behind it.
     */
    private suspend fun get(url: HttpUrl, notFound: JSONObject? = null): JSONObject = turn.asking.withLock {
        // MusicBrainz turns away a request that doesn't say who it is.
        val request = Request.Builder().url(url).header("User-Agent", "Crosstune/$versionName (https://github.com/astrovm/crosstune)").header("Accept", "application/json").get().build()
        for (again in againAfterMs) ask(request, notFound, again.milliseconds)?.let { return@withLock it }
        // The last time, only as long as MusicBrainz asks.
        ask(request, notFound, Duration.ZERO) ?: throw IOException("MusicBrainz is busy")
    }

    /** What MusicBrainz answers to [request], as [get] says, or null when it's busy, and then it's left alone at least [again]. */
    private suspend fun ask(request: Request, notFound: JSONObject?, again: Duration): JSONObject? {
        turn.next?.let { delay(-it.elapsedNow()) }
        try {
            return client.newCall(request).answer(ioDispatcher) { response ->
                when {
                    notFound != null && response.code == HTTP_NOT_FOUND -> notFound
                    response.code == HTTP_BUSY -> {
                        turn.waitFor(maxOf(busyFor(response), again))
                        null
                    }
                    !response.isSuccessful -> throw ServiceApis.ServiceException(response.code)
                    else -> JSONObject(response.body.stringAtMost())
                }
            }
        } finally {
            turn.waitFor(gapMs.milliseconds)
        }
    }

    /**
     * How long a busy MusicBrainz asks to be left alone in its [response]'s Retry-After, or [busyWaitMs] when it doesn't say.
     * Retry-After is seconds, only digits, or a date: one gone by is no wait. Seconds are taken as said, up to an hour,
     * however many digits; a date is held to a minute, as a phone clock that's behind would turn a date half a minute off
     * into hours with no MusicBrainz. A date is one of HTTP's three forms only, see httpDateMillis, as in the extension.
     */
    private fun busyFor(response: Response): Duration {
        val said = response.header("Retry-After")?.trim()
        val asked = said?.takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
            ?.let { minOf(it.toLongOrNull()?.seconds ?: Duration.INFINITE, MAX_SECONDS_WAIT_MS.milliseconds) }
            ?: said?.let { value ->
                val now = wallClock()
                httpDateMillis(value, now)?.let { minOf(maxOf(0L, it - now), MAX_DATE_WAIT_MS).milliseconds }
            }
        return asked ?: busyWaitMs.milliseconds
    }

    /**
     * Whose turn it is to ask, and when the next may, for one app: its own lookups, and its queue's, which looks songs up
     * on its own. This keeps one app to MusicBrainz's one request a second; MusicBrainz counts by address, so the browser
     * extension, or another phone, on the same network, asks on top of it, and when MusicBrainz says it's busy, this app
     * waits as long as it asks. Timed by [clock], a monotonic one, so setting the phone's clock back holds nothing up.
     */
    class Turn(private val clock: TimeSource.WithComparableMarks = TimeSource.Monotonic) {
        internal val asking = Mutex()

        /** When the next request may go; none before the first. */
        internal var next: ComparableTimeMark? = null

        /** Leaves MusicBrainz alone for [wait] from now, or longer when it's already left alone for longer. */
        internal fun waitFor(wait: Duration) {
            val until = clock.markNow() + wait
            next = next?.let { maxOf(it, until) } ?: until
        }
    }

    companion object {
        /** How long to leave between two requests, as MusicBrainz takes one a second. */
        const val ASK_GAP_MS = 1100L

        /** How long to leave MusicBrainz alone when it's busy and doesn't say for how long: it turns an address away until it slows down. */
        const val BUSY_WAIT_MS = 2000L

        /**
         * How long, at least, before each time a busy MusicBrainz is asked again: asked for an artist's page, it was busy for one
         * lookup in three, still three times in a row when asked again after the one second it asks for, and never with
         * these, the slowest in 8.3 s.
         */
        val AGAIN_AFTER_MS = listOf(1100L, 2200L, 4400L)

        /** The longest a busy MusicBrainz is left alone for a date it names, as the date is taken against the phone's clock. */
        const val MAX_DATE_WAIT_MS = 60_000L

        /**
         * The longest a busy MusicBrainz is left alone for a number of seconds it names. Seconds don't hang on the phone's
         * clock, so they're taken as said, up to an hour: a day or more is no wait a server means for one client, and an
         * hour is already longer than anyone waits on a link.
         */
        const val MAX_SECONDS_WAIT_MS = 3_600_000L

        private const val API = "https://musicbrainz.org/ws/2"
        private val SPOTIFY_ARTIST = phoneRegex("""https://open\.spotify\.com/artist/([A-Za-z0-9]{22})""")
        private const val YEAR_DIGITS = 4

        /** A song's recordings from its first year whose albums are looked at, to stay inside MusicBrainz's one request a second. */
        private const val RECORDINGS_TRIED = 3

        /**
         * How many of an artist's recordings with an ISRC are asked for; TIDAL is asked by the first few codes of those
         * credited to them alone.
         */
        private const val ISRC_RECORDINGS = 10

        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_BUSY = 503

        /**
         * The kinds of link MusicBrainz keeps an artist's own page on Spotify, Apple Music, iTunes, YouTube and YouTube Music
         * under, as on 2026-12-06; other kinds, such as a fan's page, are someone else's.
         */
        private val ARTIST_PAGE_TYPES = setOf("free streaming", "streaming", "purchase for download", "youtube", "youtube music")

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

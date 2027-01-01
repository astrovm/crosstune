package com.astrovm.crosstune

import android.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The APIs behind TIDAL's, SoundCloud's, Audiomack's and Presto Music's own sites, which need no account: what
 * each website itself asks with, for songs, albums, artists and playlists' songs. None is a public
 * API, so any of them may stop answering; everything that uses them falls back to what it did before.
 */
internal class ServiceApis(
    private val client: OkHttpClient,
    private val country: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** The clock and the one-off strings Audiomack's signatures are made with; tests fix them. */
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val nonce: () -> String = { UUID.randomUUID().toString().replace("-", "") }
) {
    private suspend fun get(url: HttpUrl, headers: Map<String, String> = emptyMap()): Any {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.get().build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw ServiceException(response.code)
            JSONTokener(response.body.stringAtMost()).nextValue()
        }
    }

    /** [get]'s answer as the object it should be; anything else, e.g. an error page, is no answer. */
    private suspend fun getObject(url: HttpUrl, headers: Map<String, String> = emptyMap()): JSONObject = onlyObject(get(url, headers))

    private fun onlyObject(answer: Any): JSONObject = answer as? JSONObject ?: throw JSONException("Not an object")

    /** The items of a search's own list. An answer without one, as an error can be, doesn't say that nothing was found. */
    private fun JSONObject.listed(key: String): List<JSONObject> = getJSONArray(key).objects()

    /** A service turned a request down, e.g. with a key it no longer takes. */
    class ServiceException(val code: Int) : IOException("Service answered $code")

    // TIDAL

    private val tidalCountry get() = country.takeIf { it.length == 2 } ?: "US"

    private suspend fun tidal(path: String, params: Map<String, String>): JSONObject {
        val url = "$TIDAL_API/$path".toHttpUrl().newBuilder()
            .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
            .addQueryParameter("countryCode", tidalCountry)
            .build()
        return getObject(url, mapOf("x-tidal-token" to TIDAL_TOKEN))
    }

    /**
     * TIDAL's copies of the recording [isrc], one on each release it's on, the first 100 of them: TIDAL gives
     * 10 unless asked. Its search answers only a signed-in user; its lookups by code answer anyone.
     */
    suspend fun tidalTracksByIsrc(isrc: String): List<JSONObject> =
        tidal("tracks", mapOf("isrc" to isrc, "limit" to "100")).optJSONArray("items").objects()

    /** TIDAL's albums with the barcode [upc]. */
    suspend fun tidalAlbumsByUpc(upc: String): List<JSONObject> = tidal("albums", mapOf("upc" to upc)).optJSONArray("items").objects()

    /** An album's or playlist's songs, a page at a time, as far as [MAX_TRACKS]. */
    suspend fun tidalTracks(type: ItemType, id: String): List<MusicMetadata> {
        val path = if (type == ItemType.ALBUM) "albums/$id/tracks" else "playlists/$id/tracks"
        val tracks = mutableListOf<MusicMetadata>()
        // Each page starts after the last one's songs, those with no name too, so none is asked for twice.
        repeat(MAX_TRACKS / PAGE) { index ->
            val offset = index * PAGE
            val page = tidal(path, mapOf("limit" to PAGE.toString(), "offset" to offset.toString()))
            // No more than were asked for, whatever it sends.
            val items = page.optJSONArray("items").objects().take(PAGE)
            tracks += items.mapNotNull(::tidalTrack)
            if (items.size < PAGE || offset + items.size >= page.optInt("totalNumberOfItems")) return tracks
        }
        return tracks
    }

    // SoundCloud

    private val soundCloudKey = Mutex()
    private var clientId: String? = null

    /**
     * The key SoundCloud's website asks its API with, read from the website's own code the first time
     * it's needed, and read again if SoundCloud stops taking it.
     */
    private suspend fun soundCloudId(fresh: Boolean): String = soundCloudKey.withLock {
        if (!fresh) clientId?.let { return it }
        val page = client.newCall(Request.Builder().url(SOUNDCLOUD_URL).header("User-Agent", BROWSER).get().build())
            .answer(ioDispatcher) { it.body.stringAtMost() }
        // The key sits in one of the last scripts the page loads.
        for (script in soundCloudScriptRegex.matchesIn(page).map { it.groupValues[1] }.toList().asReversed()) {
            val code = client.newCall(Request.Builder().url(script).get().build())
                .answer(ioDispatcher) { it.body.stringAtMost(MAX_SCRIPT_BYTES) }
            soundCloudIdRegex.find(code)?.let { found -> return found.groupValues[1].also { clientId = it } }
        }
        throw IOException("SoundCloud's key wasn't found")
    }

    private suspend fun soundCloud(path: String, params: Map<String, String>): Any {
        suspend fun ask(fresh: Boolean): Any {
            val url = "$SOUNDCLOUD_API/$path".toHttpUrl().newBuilder()
                .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
                .addQueryParameter("client_id", soundCloudId(fresh))
                .build()
            return get(url)
        }
        return try {
            ask(fresh = false)
        } catch (refused: ServiceException) {
            // An old key is turned away; the website's code has the new one.
            if (refused.code != 401 && refused.code != 403) throw refused
            ask(fresh = true)
        }
    }

    /** What SoundCloud finds for [query] among its "tracks", "albums" or "users". A page instead isn't an answer that it finds none. */
    suspend fun soundCloudSearch(kind: String, query: String): List<JSONObject> =
        onlyObject(soundCloud("search/$kind", mapOf("q" to query, "limit" to "10"))).listed("collection")

    /** What the SoundCloud link [url] is, a track, a set or an account, as SoundCloud's API answers. */
    suspend fun soundCloudItem(url: String): JSONObject? = soundCloud("resolve", mapOf("url" to url)) as? JSONObject

    /**
     * A set's songs. Its own answer has the first few in full and only the others' numbers, which
     * are asked for [SOUNDCLOUD_BATCH] at a time; they come back in any order, so they're put back in the set's.
     */
    suspend fun soundCloudTracks(url: String): List<MusicMetadata> {
        val set = soundCloudItem(url) ?: return emptyList()
        val listed = set.optJSONArray("tracks").objects().take(MAX_TRACKS)
        val known = listed.filter { it.has("title") }.associateBy { it.optLong("id") }.toMutableMap()
        listed.map { it.optLong("id") }.filterNot(known::containsKey).chunked(SOUNDCLOUD_BATCH).forEach { ids ->
            (soundCloud("tracks", mapOf("ids" to ids.joinToString(","))) as? JSONArray).objects().forEach { known[it.optLong("id")] = it }
        }
        return listed.mapNotNull { known[it.optLong("id")]?.let(::soundCloudTrack) }
    }

    // Spotify, whose own search needs an account

    /**
     * The Spotify songs ListenBrainz knows by [title] and [artist], the likeliest first: a song's
     * releases, remasters and compilations, each its own song on Spotify.
     */
    suspend fun spotifyIds(title: String, artist: String): List<String> {
        val asked = JSONArray().put(JSONObject().put("artist_name", artist).put("release_name", "").put("track_name", title))
        val request = Request.Builder().url(LISTENBRAINZ_SPOTIFY_IDS).post(asked.toString().toRequestBody("application/json".toMediaType())).build()
        val answer = client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw ServiceException(response.code)
            JSONTokener(response.body.stringAtMost()).nextValue()
        } as? JSONArray ?: throw JSONException("Not a list")
        val ids = answer.getJSONObject(0).getJSONArray("spotify_track_ids")
        return ids.strings().filter { it.isNotBlank() }
    }

    /** A missing page is final. A rate limit or an unreadable response must not hide a song for half an hour. */
    private suspend fun <T : Any> spotifyPage(url: String, read: (String) -> T?): T? {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            when (response.code) {
                404, 410 -> null
                200 -> read(response.body.stringAtMost()) ?: throw IOException("Unreadable Spotify page")
                else -> throw ServiceException(response.code)
            }
        }
    }

    /** A Spotify song's name, artist, length and kind, from its public page. */
    suspend fun spotifySong(id: String): MetadataParsers.SpotifyTrack? {
        val url = "https://open.spotify.com/track/$id"
        return spotifyPage(url) { MetadataParsers.spotifyTrack(it, id, url) }
    }

    /** An artist's most played songs on Spotify, from the embed page anyone can read for them. */
    suspend fun spotifyArtistSongs(id: String): List<MusicMetadata> =
        spotifyPage("https://open.spotify.com/embed/artist/$id", MetadataParsers::spotifyTrackList).orEmpty()

    /** An album that MusicBrainz lists for the recording, when its song has left the artist's most played. */
    suspend fun spotifyAlbumSongs(id: String): List<MusicMetadata> =
        spotifyPage("https://open.spotify.com/embed/album/$id", MetadataParsers::spotifyTrackList).orEmpty()

    // Audiomack

    /**
     * Audiomack's API wants each request signed, OAuth 1.0 style, with the key its website signs
     * with; no account, so no token.
     */
    private suspend fun audiomack(path: String, params: Map<String, String> = emptyMap()): JSONObject {
        val url = "$AUDIOMACK_API/$path"
        return getObject(url.toHttpUrl().newBuilder().apply { signed("GET", url, params).forEach { (name, value) -> addQueryParameter(name, value) } }.build())
    }

    /** [params] with the OAuth fields and their signature, as Audiomack checks them. */
    fun signed(method: String, url: String, params: Map<String, String>): List<Pair<String, String>> {
        val all = params + mapOf(
            "oauth_consumer_key" to AUDIOMACK_KEY,
            "oauth_nonce" to nonce(),
            "oauth_signature_method" to "HMAC-SHA1",
            "oauth_timestamp" to nowSeconds().toString(),
            "oauth_version" to "1.0"
        )
        // By name alone: a map's names are each there once.
        val normalized = all.entries.map { encode(it.key) to encode(it.value) }.sortedBy { it.first }
            .joinToString("&") { "${it.first}=${it.second}" }
        val base = listOf(method, encode(url), encode(normalized)).joinToString("&")
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec("${encode(AUDIOMACK_SECRET)}&".toByteArray(), "HmacSHA1")) }
        val signature = Base64.encodeToString(mac.doFinal(base.toByteArray()), Base64.NO_WRAP)
        return all.toList() + ("oauth_signature" to signature)
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    /** What Audiomack finds for [query] among its "songs", "albums" or "artists". */
    suspend fun audiomackSearch(kind: String, query: String): List<JSONObject> =
        audiomack("search", mapOf("q" to query, "show" to kind, "limit" to "10")).listed("results")

    /** An album's or playlist's songs; [id] is "artist/name", as its link has it. */
    suspend fun audiomackTracks(type: ItemType, id: String): List<MusicMetadata> {
        val list = audiomack(if (type == ItemType.ALBUM) "music/album/$id" else "playlist/$id").optJSONObject("results") ?: return emptyList()
        // An album's songs share its cover and uploader.
        val cover = list.unlessNull("image")
        val uploader = list.optJSONObject("uploader")?.filled("url_slug").orEmpty()
        return list.optJSONArray("tracks").objects().take(MAX_TRACKS).mapNotNull { audiomackTrack(it, uploader, cover) }
    }

    // Presto Music

    /** Presto's album results, or null when the page does not show every result. */
    suspend fun prestoAlbums(query: String): List<JSONObject>? {
        val url = "${Presto.API}/explore/search".toHttpUrl().newBuilder()
            .addQueryParameter("search", query)
            .addQueryParameter("limit", "50")
            .addQueryParameter("offset", "0")
            .addQueryParameter("sort", "recommended")
            .addQueryParameter("type", "album")
            .build()
        val answer = getObject(url)
        if (answer.optString("status") != "ok") throw IOException("Presto Music answered ${answer.optInt("code")}")
        val payload = answer.getJSONObject("payload")
        val results = payload.getJSONArray("results")
        if (payload.optString("totalCount").toIntOrNull() != results.length()) return null
        return (0 until results.length()).map(results::getJSONObject)
    }

    /** The songs of the Presto Music [album] with this [code], by its leader where they play, with its cover. */
    suspend fun prestoTracks(code: String, album: MusicMetadata): List<MusicMetadata> =
        Presto.tracks(getObject("${Presto.API}/tracks/$code".toHttpUrl()), album).take(MAX_TRACKS)

    companion object {
        const val TIDAL_API = "https://api.tidal.com/v1"
        const val LISTENBRAINZ_SPOTIFY_IDS = "https://labs.api.listenbrainz.org/spotify-id-from-metadata/json"
        /** The token TIDAL's own web player asks its API with. */
        const val TIDAL_TOKEN = "CzET4vdadNUFQ5JU"
        const val SOUNDCLOUD_URL = "https://soundcloud.com/"
        const val SOUNDCLOUD_API = "https://api-v2.soundcloud.com"
        const val AUDIOMACK_API = "https://api.audiomack.com/v1"
        /** The key and secret Audiomack's own website signs its requests with. */
        const val AUDIOMACK_KEY = "audiomack-web"
        const val AUDIOMACK_SECRET = "bd8a07e9f23fbe9d808646b730f89b8e"

        /** As many of a list's songs as are worth listing; a queue plays 50 at a time. */
        const val MAX_TRACKS = 500
        private const val PAGE = 100
        const val SOUNDCLOUD_BATCH = 50
        private const val MAX_SCRIPT_BYTES = 8L * 1024 * 1024
        private const val BROWSER = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

        private val soundCloudScriptRegex = phoneRegex("""<script crossorigin src="(https://a-v2\.sndcdn\.com/assets/[^"]+\.js)${'"'}""")
        private val soundCloudIdRegex = phoneRegex("""client_id:"([A-Za-z0-9]{32})${'"'}""")

        /** What's at [key] as text, or none when it's blank or isn't there. */
        private fun JSONObject.filled(key: String): String? = textAt(key).ifBlank { null }

        /** A version or a cover at [key], which some answers leave out by the word "null". */
        private fun JSONObject.unlessNull(key: String): String? = filled(key)?.takeIf { it != "null" }

        /** A TIDAL song, with its version, e.g. "Remix", as TIDAL shows it, its album and that one's cover. */
        fun tidalTrack(json: JSONObject): MusicMetadata? {
            val title = json.filled("title") ?: return null
            val version = json.unlessNull("version")
            val artists = json.optJSONArray("artists").objects().mapNotNull { it.filled("name") }
            val album = json.optJSONObject("album")
            return MusicMetadata(
                version?.let { "$title ($it)" } ?: title,
                artists.joinToString(", ").ifEmpty { json.optJSONObject("artist")?.filled("name").orEmpty() },
                artworkUrl = album?.unlessNull("cover")?.let(::tidalCover),
                url = "https://tidal.com/browse/track/${json.optLong("id")}",
                lengthMs = json.positiveLong("duration")?.times(1000), album = album?.filled("title"),
                explicit = json.opt("explicit") as? Boolean, isrc = json.unlessNull("isrc")?.trim()
            )
        }

        /** TIDAL names a cover by an id, whose dashes are folders on its image server. */
        fun tidalCover(id: String): String = "https://resources.tidal.com/images/${id.replace('-', '/')}/320x320.jpg"

        /** A SoundCloud upload, by the artist it credits, or else by whoever uploaded it. */
        fun soundCloudTrack(json: JSONObject): MusicMetadata? {
            val title = json.filled("title") ?: return null
            val credited = json.optJSONObject("publisher_metadata")?.filled("artist")
            return MusicMetadata(
                title,
                credited ?: json.optJSONObject("user")?.filled("username").orEmpty(),
                // SoundCloud's covers come small; the same picture is there bigger.
                artworkUrl = json.unlessNull("artwork_url")?.replace("-large.", "-t500x500."),
                url = json.filled("permalink_url")
            )
        }

        fun audiomackTrack(json: JSONObject, uploader: String, cover: String?): MusicMetadata? {
            val title = json.filled("title") ?: return null
            val own = json.optJSONObject("uploader")
            val owner = if (own != null) own.filled("url_slug").orEmpty() else json.filled("uploader_url_slug") ?: uploader
            val slug = json.filled("url_slug").orEmpty()
            return MusicMetadata(
                title,
                json.filled("artist").orEmpty(),
                artworkUrl = json.unlessNull("image") ?: cover,
                url = if (owner.isNotEmpty() && slug.isNotEmpty()) "https://audiomack.com/$owner/song/$slug" else null
            )
        }
    }
}

/** A YouTube text, as it comes in pieces, "runs", put back together. */
internal fun JSONObject?.runsText(): String = this?.optJSONArray("runs").objects().joinToString("") { it.textAt("text") }

/** What kind of video YouTube Music says [answer] is about: ATV, a song; OMV, an official video; UGC, someone's upload. */
internal fun musicVideoTypeIn(answer: Any): String? = musicVideoType.find(answer.toString())?.groupValues?.get(1)

private val musicVideoType = phoneRegex(""""musicVideoType":"MUSIC_VIDEO_TYPE_([A-Z_]+)${'"'}""")

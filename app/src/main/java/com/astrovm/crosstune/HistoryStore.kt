package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * A prepared destination URL, with the retry it still needs if a store was down. [olderMatcher] is the matcher's version
 * that found it, when that's older than the one finding it now: it's looked up again, and opens until that's answered.
 */
internal data class PreparedLink(
    val url: String, val exact: Boolean, val matchingEnabled: Boolean, val retry: ExactMatcher.Retry? = null,
    val olderMatcher: Int? = null
) {
    val lasting: Boolean get() = retry == null && olderMatcher == null

    /**
     * A search because the matcher looked and found nothing: not one an older matcher kept, which is looked up again and
     * opens only when that lookup can't answer, as a search.
     */
    val missed: Boolean get() = !exact && matchingEnabled && olderMatcher == null

    fun canUseFor(exactMatch: Boolean): Boolean = if (lasting) matchingEnabled == exactMatch else exactMatch
}

internal data class HistoryEntry(
    val link: MusicLink,
    val metadata: MusicMetadata,
    val destinationLinks: Map<String, PreparedLink> = emptyMap(),
    /** Whether the catalogue has already been asked for this item's or its tracks' albums, and the link its edition. */
    val albumChecked: Boolean = true,
    /** Whether Spotify's words were taken off its artist: they're taken off once, whatever words are known later. */
    val spotifyWordsOff: Boolean = false,
    /** Whether it's a song saved by its name before Crosstune kept which app played it, so any may have, Spotify too. */
    val playedByUnknown: Boolean = false
) {
    /**
     * The app that played a song saved by its name, by package, as the song says; null when none did, as for one
     * Shazam heard or one typed, and [PLAYED_BY_UNKNOWN] when [playedByUnknown]. The song carries only an app it knows,
     * so a song opened again from Recent is saved again with it, and one read back is the one that was kept.
     */
    val playedBy: String? get() = if (playedByUnknown) PLAYED_BY_UNKNOWN else metadata.playedBy

    /** With what the catalogue answered: an edition its service failed to give is asked again. */
    fun afterAlbumLookup(latest: MusicMetadata): HistoryEntry {
        val filled = metadata.withMissingCatalogueDetails(latest)
        // The album can rule out a saved recording. A name hold is only a search while waiting to match it.
        val links = if (filled.album == metadata.album) destinationLinks else destinationLinks.filterValues {
            !it.exact && it.retry?.heldAtMs != null
        }
        return copy(metadata = filled, destinationLinks = links, albumChecked = !filled.editionUnread)
    }
}

/** Keeps the most recent resolved items, newest first, in SharedPreferences. */
internal class HistoryStore(private val preferences: SharedPreferences) {

    /** Spotify's words for a song it picked, which songs saved before Crosstune cut them still have after the artist. */
    private val recommended = RecommendedWords(preferences)

    /**
     * The entries last read or saved, with the text they're kept as and Spotify's words they were read with, so the
     * same text isn't read again.
     */
    private var known: Pair<Pair<String, Set<String>>, List<HistoryEntry>>? = null

    fun load(): List<HistoryEntry> {
        val stored = preferences.getString(KEY_HISTORY, null) ?: return emptyList()
        val words = recommended.known()
        known?.takeIf { it.first == stored to words }?.let { return it.second }
        val array = runCatching { JSONArray(stored) }.getOrNull() ?: return emptyList()
        val entries = array.objects().mapNotNull { it.toEntry()?.withoutRecommended(words) }
        // Kept by a version that listed a song once per app it came from: only its latest stays.
        return entries.filterIndexed { index, entry -> entries.take(index).none { it.isSameAs(entry) } }.also { known = (stored to words) to it }
    }

    fun add(entry: HistoryEntry): List<HistoryEntry> {
        // Only songs Spotify played may have its words taken off, as only its player says them: the song says which app
        // played it, whichever way it got here. Opened again from Recent, its entry's marks come with it.
        val added = entry.copy(metadata = entry.metadata.copy(playedBy = entry.metadata.playedBy.takeIf { entry.link.isPlayedSong }))
        return save((listOf(added) + load().filterNot { it.isSameAs(added) }).take(MAX_ENTRIES))
    }

    /**
     * Saves Recent as it reads now, once Spotify's words for a song it picked are known: saved so, it reads so with
     * any words later, and the widget and the launcher show it so too.
     */
    fun tidy() {
        val stored = preferences.getString(KEY_HISTORY, null) ?: return
        // What this version can't read all of, e.g. kept by a newer one, is left as it is: only words come off.
        val array = runCatching { JSONArray(stored) }.getOrNull() ?: return
        val objects = (0 until array.length()).map { array.opt(it) as? JSONObject ?: return }
        val read = objects.map { it.toEntry() ?: return }
        val words = recommended.known()
        val tidied = read.map { it.withoutRecommended(words) }
        if (tidied == read) return
        // Only the artist and the mark change, and the links found by the name with the words go: whatever else a
        // newer version keeps with a song stays as it kept it.
        objects.forEachIndexed { index, json ->
            if (tidied[index] == read[index]) return@forEachIndexed
            json.put("artist", tidied[index].metadata.artist).put("spotifyWordsOff", true).remove("destinations")
        }
        preferences.edit { putString(KEY_HISTORY, array.toString()) }
    }

    /** Updates cached links without changing recency or resurrecting cleared history. */
    fun remember(sourceUrl: String, destinationKey: String, prepared: PreparedLink): List<HistoryEntry> {
        val updated = load().map { entry ->
            if (entry.link.url != sourceUrl) return@map entry
            entry.copy(destinationLinks = entry.destinationLinks + (destinationKey to prepared))
        }
        return save(updated)
    }

    /** Updates what's known about an item, e.g. covers found for its songs, without changing recency. */
    fun update(sourceUrl: String, metadata: MusicMetadata, albumChecked: Boolean = false): List<HistoryEntry> {
        val updated = load().map { entry ->
            when {
                entry.link.url != sourceUrl -> entry
                albumChecked -> entry.afterAlbumLookup(metadata)
                else -> {
                    // A cover lookup may finish with a snapshot taken before the album lookup, or before Spotify's words came
                    // off the artist: the artist stays as it was cut, as the words may be forgotten by then.
                    val latest = metadata.withMissingCatalogueDetails(entry.metadata)
                    val artist = if (entry.spotifyWordsOff) entry.metadata.artist else latest.artist
                    // The catalogue's answer doesn't say which app played it; the song kept says.
                    entry.copy(metadata = latest.copy(artist = artist, playedBy = entry.metadata.playedBy))
                }
            }
        }
        return save(updated)
    }

    /** Drops the links saved for [destinationKey], e.g. once they point at a site that's no longer used. */
    fun forget(destinationKey: String): List<HistoryEntry> {
        val updated = load().map { entry -> entry.copy(destinationLinks = entry.destinationLinks - destinationKey) }
        return save(updated)
    }

    fun clear() {
        preferences.edit { remove(KEY_HISTORY) }
    }

    /** Saves [entries] in place of whatever is stored, e.g. to undo clearing. */
    fun replace(entries: List<HistoryEntry>): List<HistoryEntry> = save(entries.take(MAX_ENTRIES))

    /** Saves [entries], without Spotify's words where they're known, and gives what was saved. */
    private fun save(entries: List<HistoryEntry>): List<HistoryEntry> {
        val words = recommended.known()
        val saved = entries.map { it.withoutRecommended(words) }
        val stored = JSONArray(saved.map(::jsonOf)).toString()
        known = (stored to words) to saved
        preferences.edit { putString(KEY_HISTORY, stored) }
        return saved
    }

    private fun jsonOf(entry: HistoryEntry): JSONObject =
        JSONObject()
            .put("service", entry.link.service.let { if (it == null) "RECOGNIZED_SONG" else it.name })
            .put("type", entry.link.type.name)
            .put("id", entry.link.id)
            .put("url", entry.link.url)
            .putOpt("region", entry.link.region)
            .put("title", entry.metadata.title)
            .put("artist", entry.metadata.artist)
            .putOpt("artwork", entry.metadata.artworkUrl)
            // An explicit null means the catalogue was checked and gave no album.
            .putOpt("album", entry.metadata.album ?: JSONObject.NULL.takeIf { entry.albumChecked && entry.link.hasCatalogAlbum })
            // A collection's songs as [title, artist, cover, link] followed by any recording details.
            .put("tracks", JSONArray().apply {
                entry.metadata.tracks.forEach { track ->
                    val row = JSONArray().put(track.title).put(track.artist).put(track.artworkUrl.orEmpty()).put(track.url.orEmpty())
                    put(row.withRecording(track))
                }
            })
            .putOpt("trackCount", entry.metadata.trackCount)
            .putOpt("length", entry.metadata.lengthMs)
            // The link's edition, so Recent opens the same one again.
            .putOpt("explicit", entry.savedEdition)
            .putOpt("isrc", entry.metadata.isrc)
            .putOpt("upc", entry.metadata.upc)
            .putOpt("releaseType", entry.metadata.releaseType)
            .put("destinations", JSONObject().apply {
                entry.destinationLinks.forEach { (key, prepared) ->
                    put(key, JSONObject().put("url", prepared.url).put("exact", prepared.exact)
                        .put("matchingEnabled", prepared.matchingEnabled)
                        .put("matcher", prepared.olderMatcher ?: destinationMatchVersion(entry.link, destinationService(key)))
                        .putOpt("retry", prepared.retry?.toJson()))
                }
            })
            .withSpotifysWordsOf(entry)

    private fun JSONObject.toEntry(): HistoryEntry? {
        val type = ItemType.entries.firstOrNull { it.name == optString("type") } ?: return null
        val id = optString("id").ifEmpty { return null }
        val title = optString("title").ifEmpty { return null }
        // Entries saved before multi-service support only stored Spotify items.
        val source = optString("service", MusicService.SPOTIFY.name)
        val service = if (source == "RECOGNIZED_SONG") null else MusicService.fromName(source) ?: return null
        val url = optString("url").ifEmpty { "https://open.spotify.com/${type.name.lowercase()}/$id" }
        val link = MusicLink(service, type, id, url, optString("region").ifEmpty { null })
        val prepared = optJSONObject("destinations")?.toDestinations(link).orEmpty()
        val tracks = optJSONArray("tracks")?.let { list ->
            (0 until list.length()).mapNotNull { index ->
                val song = list.optJSONArray(index) ?: return@mapNotNull null
                val name = song.optString(0).ifEmpty { return@mapNotNull null }
                song.listedSong(name, song.optString(1), song.optString(2), song.optString(3))
            }
        }.orEmpty()
        val count = optInt("trackCount").takeIf { it > 0 }
        val length = positiveLong("length")
        val album = (if (isNull("album")) optString("instrumentalAlbum") else optString("album")).ifBlank { null }
        val metadata = MusicMetadata(
            title, optString("artist"), type, optString("artwork").ifEmpty { null }, tracks, trackCount = count, lengthMs = length,
            album = album, explicit = opt("explicit") as? Boolean, upc = optString("upc").ifEmpty { null },
            isrc = nonBlankString("isrc"), releaseType = optString("releaseType").ifEmpty { null },
            // Kept before editions counted, or when its service failed to say: asked once more, as a missing album name is.
            editionUnread = link.tellsEdition && !has("explicit"),
            playedBy = playedByOf(link)
        )
        val missingAlbum = if (type == ItemType.TRACK) album == null else tracks.any { it.album == null }
        val checked = (!link.hasCatalogAlbum || has("album") || !missingAlbum) && !metadata.editionUnread
        return HistoryEntry(
            link, metadata.asKept(checked), prepared, albumChecked = checked,
            spotifyWordsOff = optBoolean("spotifyWordsOff"),
            playedByUnknown = playedByUnknownOf(link)
        )
    }

    private fun JSONObject.toDestinations(link: MusicLink): Map<String, PreparedLink> = keys().asSequence().mapNotNull { key ->
        val type = link.type
        val value = optJSONObject(key) ?: return@mapNotNull null
        val url = value.optString("url").ifBlank { return@mapNotNull null }
        val exact = value.optBoolean("exact")
        // An old miss may be found now, as the take only the link's album says it is.
        val service = destinationService(key)
        val matchingEnabled = value.optBoolean("matchingEnabled")
        val songMiss = service != null && type == ItemType.TRACK && matchingEnabled
        val checkVersion = exact || foundAsAlbum(type) || isTidalArtist(service, type) || songMiss
        val older = value.optInt("matcher", 1).takeIf { checkVersion && it != destinationMatchVersion(link, service) }
        // Even offline, never reuse a Deezer song's TIDAL link from before its own edition counted. It may open the opposite one.
        val beforeSongEditions = older != null && older < FIRST_TIDAL_SONG_EDITION_MATCH_VERSION
        if (beforeSongEditions && isTidalSong(service, type) && link.service == MusicService.DEEZER) return@mapNotNull null
        val retry = value.optJSONObject("retry")?.let { ExactMatcher.Retry.fromJson(it) }
        key to PreparedLink(url, exact, matchingEnabled, retry, older)
    }.toMap()

    /**
     * The matcher's version what's found for [link] on [service] is kept at, so what was found before
     * a fix for it is found again. A playlist's exact destination comes from the album lookup for a set
     * without tracks. Historical floors ([FIRST_LINK_ALBUM_MATCH_VERSION], [FIRST_TIDAL_EDITION_MATCH_VERSION])
     * are below [BASE_MATCH_VERSION], which [matchVersion] already enforces.
     */
    private fun destinationMatchVersion(link: MusicLink, service: MusicService?): Int {
        // An exact destination for a playlist comes from the album lookup for a set without tracks.
        val type = if (link.type == ItemType.PLAYLIST) ItemType.ALBUM else link.type
        return matchVersion(service, type, link)
    }

    private fun destinationService(key: String): MusicService? {
        if (!key.startsWith(Destination.FRONTEND_PREFIX)) return MusicService.fromName(key.substringBefore(Destination.BUILD_SEPARATOR))
        val frontend = key.removePrefix(Destination.FRONTEND_PREFIX)
        return Frontend.entries.firstOrNull { it.name == frontend }?.via
    }

    /** An album, or a playlist, which is looked up as an album when its songs aren't known. */
    private fun foundAsAlbum(type: ItemType): Boolean = type == ItemType.ALBUM || type == ItemType.PLAYLIST

    companion object {
        const val KEY_HISTORY = "history"
        private const val MAX_ENTRIES = 20
        /**
         * Albums from 20, when answers were kept by the link they came from: before, one was kept by the album's name and
         * artist alone, so a deluxe album Apple names like its standard one could have kept the standard one's (Issue #1457).
         * It's past Presto's 12, when it could match albums.
         */
        internal const val FIRST_LINK_ALBUM_MATCH_VERSION = 20
        /**
         * TIDAL's albums from 21, when it opened an album's own edition, explicit or clean: before, a clean album's link
         * could have kept the explicit one (Issue #1368).
         */
        internal const val FIRST_TIDAL_EDITION_MATCH_VERSION = 21
        /** TIDAL's songs from 32, when a Deezer song's own recording and edition opened there. */
        internal const val FIRST_TIDAL_SONG_EDITION_MATCH_VERSION = 32
    }
}

/**
 * The same thing, however it was linked: one link, or the same item on the same service, e.g. a song
 * shared once from its album's page and once on its own, or one song from two apps, or searched for.
 * Two of a name on one service are two versions of it, as an upload and a release can be, and so are
 * two of a name as long as two versions are.
 */
private fun HistoryEntry.isSameAs(other: HistoryEntry): Boolean =
    link.url == other.link.url ||
        (link.service != null && link.service == other.link.service && link.type == other.link.type && link.id == other.link.id) ||
        (link.type == ItemType.TRACK && other.link.type == ItemType.TRACK && (link.service == null || link.service != other.link.service) &&
            metadata.isNamedAs(other.metadata) && metadata.mayBeOnSameAlbum(other.metadata) && metadata.mayBeAsLongAs(other.metadata))

/**
 * A song Spotify picked by itself, saved before Crosstune named it by its artist alone, with Spotify's words after the
 * artist (Issue #1415): by its artist alone, as it's saved now, once. Its links were found by the name with the words,
 * so they're found again. The words are those believed from Spotify's own mark, [words], so only a song Spotify played
 * loses them, or one saved before Crosstune kept what played it: never one Shazam heard, one typed, or another app's.
 */
private fun HistoryEntry.withoutRecommended(words: Set<String>): HistoryEntry {
    // Spotify's builds too, as its mark is read from any of them.
    if (spotifyWordsOff || playedBy != PLAYED_BY_UNKNOWN && MusicService.ofPackage(playedBy) != MusicService.SPOTIFY) return this
    val alone = withoutRecommended(metadata.artist, words)
    if (alone == metadata.artist) return this
    return copy(metadata = metadata.copy(artist = alone), destinationLinks = emptyMap(), spotifyWordsOff = true)
}

/** Whether Spotify's words came off [entry], and what played a song saved by its name, "" for no app. */
private fun JSONObject.withSpotifysWordsOf(entry: HistoryEntry): JSONObject = apply {
    if (entry.spotifyWordsOff) put("spotifyWordsOff", true)
    if (entry.link.isPlayedSong) put("playedBy", entry.playedBy.orEmpty())
}

/** The app that played a song saved by its name, as kept with it: none when no app did, or when it's not known. */
private fun JSONObject.playedByOf(link: MusicLink): String? =
    optString("playedBy").takeIf { link.isPlayedSong && it.isNotEmpty() && it != PLAYED_BY_UNKNOWN }

/** Whether a song saved by its name was saved before Crosstune kept what played it. */
private fun JSONObject.playedByUnknownOf(link: MusicLink): Boolean =
    link.isPlayedSong && optString("playedBy", PLAYED_BY_UNKNOWN) == PLAYED_BY_UNKNOWN

/** What played a song saved before Crosstune kept it: it may have been Spotify. */
internal const val PLAYED_BY_UNKNOWN = "?"

/** A song saved by its name, as one an app played is: only an app's player says Spotify's words. */
private val MusicLink.isPlayedSong: Boolean
    get() = service == null && type == ItemType.TRACK

/** What Recent keeps of the link's edition: null when its service was asked and didn't say, none when that's still unread. */
private val HistoryEntry.savedEdition: Any?
    get() = metadata.explicit ?: JSONObject.NULL.takeIf { link.tellsEdition && !metadata.editionUnread }

/** A link whose service says which edition it is, explicit or clean. */
private val MusicLink.tellsEdition: Boolean
    get() = type == ItemType.TRACK && service == MusicService.DEEZER ||
        type == ItemType.ALBUM && service in setOf(MusicService.DEEZER, MusicService.APPLE_MUSIC, MusicService.SPOTIFY)

private val MusicLink.hasCatalogAlbum: Boolean
    get() = isSpotifySong(service, type) ||
        type != ItemType.ARTIST && (service == MusicService.APPLE_MUSIC || service == MusicService.DEEZER)

/** Kept before an album's songs said they're on it, it isn't asked for them again, unless its catalogue still has to be [checked]. */
private fun MusicMetadata.asKept(checked: Boolean): MusicMetadata = if (checked && type == ItemType.ALBUM) withItsNameOnSongs() else this

/** Fill missing catalogue details while keeping the saved tracks in order. */
private fun MusicMetadata.withMissingCatalogueDetails(latest: MusicMetadata): MusicMetadata =
    copy(
        artist = artist.ifBlank { latest.artist },
        artworkUrl = artworkUrl ?: latest.artworkUrl,
        tracks = tracks.withMissingTrackDetails(latest.tracks),
        url = url ?: latest.url,
        trackCount = trackCount ?: latest.trackCount,
        lengthMs = lengthMs ?: latest.lengthMs,
        album = album ?: latest.album,
        explicit = explicit ?: latest.explicit,
        isrc = isrc ?: latest.isrc,
        upc = upc ?: latest.upc,
        releaseType = releaseType ?: latest.releaseType,
        editionUnread = editionUnread && latest.editionUnread
    )

/** Use a name unique in both lists with a compatible length only when the saved track has no ID. */
private fun List<MusicMetadata>.withMissingTrackDetails(latest: List<MusicMetadata>): List<MusicMetadata> {
    if (isEmpty()) return latest
    if (latest.isEmpty()) return this
    val ids = latest.mapNotNull { track -> RecordingKey.trackIdentity(track.url)?.let { it to track } }.toMap()
    val names = latest.groupByTo(sortedMapOf(catalogueNameOrder)) { it }
    val savedNames = groupByTo(sortedMapOf(catalogueNameOrder)) { it }
    return map { saved ->
        val id = RecordingKey.trackIdentity(saved.url)
        val match = if (id != null) {
            ids[id]
        } else {
            names[saved]?.singleOrNull()?.takeIf {
                savedNames[saved]?.size == 1 && saved.mayBeAsLongAs(it, toleranceMs = 2_000L)
            }
        }
        match?.let(saved::withMissingCatalogueDetails) ?: saved
    }
}

/** Keep the version text and punctuation when comparing names. */
private val catalogueNameOrder = compareBy<MusicMetadata, String>(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artist.trim() }

private fun MusicMetadata.mayBeOnSameAlbum(other: MusicMetadata): Boolean {
    if ((instrumentalAlbum == null) != (other.instrumentalAlbum == null)) return false
    return album == null || other.album == null || RecordingKey.sameAlbum(album, other.album)
}

/** The same name, by the same artist, as Recent tells a song's versions apart by. */
internal fun MusicMetadata.isNamedAs(other: MusicMetadata) =
    SongNames.normalize(title).let { it.isNotEmpty() && it == SongNames.normalize(other.title) } &&
        SongNames.normalize(artist) == SongNames.normalize(other.artist)

/** A small difference is allowed because apps don't always agree on the length. */
private fun MusicMetadata.mayBeAsLongAs(other: MusicMetadata, toleranceMs: Long = SAME_RECORDING_LENGTH_MS): Boolean {
    val length = lengthMs ?: return true
    val otherLength = other.lengthMs ?: return true
    return abs(length - otherLength) <= toleranceMs
}

/** Recent and the playing queue store the link and cover in opposite orders. Recording details follow both. */
internal fun JSONArray.withRecording(song: MusicMetadata): JSONArray = apply {
    song.album?.let { put(4, it) }
    song.lengthMs?.let { put(5, it) }
    song.isrc?.let { put(6, it) }
    song.explicit?.let { put(7, it) }
}

internal fun JSONArray.listedSong(title: String, artist: String, cover: String, link: String) = MusicMetadata(
    title, artist, artworkUrl = cover.ifEmpty { null }, url = link.ifEmpty { null },
    album = (opt(4) as? String)?.takeIf(String::isNotBlank), lengthMs = optLong(5).takeIf { it > 0 },
    isrc = opt(6) as? String, explicit = opt(7) as? Boolean
)

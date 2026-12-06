package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** A prepared destination URL, with the retry it still needs if a store was down. */
internal data class PreparedLink(
    val url: String, val exact: Boolean, val matchingEnabled: Boolean, val retry: ExactMatcher.Retry? = null
) {
    val lasting: Boolean get() = retry == null

    fun canUseFor(exactMatch: Boolean): Boolean = if (lasting) matchingEnabled == exactMatch else exactMatch
}

internal data class HistoryEntry(
    val link: MusicLink,
    val metadata: MusicMetadata,
    val destinationLinks: Map<String, PreparedLink> = emptyMap(),
    /** Whether the catalogue has already been asked for this item's or its tracks' albums, and an album link its edition. */
    val albumChecked: Boolean = true
) {
    /** With what the catalogue answered: an edition its service failed to give is asked again. */
    fun afterAlbumLookup(latest: MusicMetadata) = metadata.withMissingCatalogueDetails(latest).let { copy(metadata = it, albumChecked = !it.editionUnread) }
}

/** Keeps the most recent resolved items, newest first, in SharedPreferences. */
internal class HistoryStore(private val preferences: SharedPreferences) {

    /** The entries last read or saved, with the text they're kept as, so the same text isn't read again. */
    private var known: Pair<String, List<HistoryEntry>>? = null

    fun load(): List<HistoryEntry> {
        val stored = preferences.getString(KEY_HISTORY, null) ?: return emptyList()
        known?.takeIf { it.first == stored }?.let { return it.second }
        val array = runCatching { JSONArray(stored) }.getOrNull() ?: return emptyList()
        val entries = array.objects().mapNotNull { it.toEntry() }
        // Kept by a version that listed a song once per app it came from: only its latest stays.
        return entries.filterIndexed { index, entry -> entries.take(index).none { it.isSameAs(entry) } }.also { known = stored to it }
    }

    fun add(entry: HistoryEntry): List<HistoryEntry> {
        val updated = (listOf(entry) + load().filterNot { it.isSameAs(entry) }).take(MAX_ENTRIES)
        save(updated)
        return updated
    }

    /** Updates cached links without changing recency or resurrecting cleared history. */
    fun remember(sourceUrl: String, destinationKey: String, prepared: PreparedLink): List<HistoryEntry> {
        val updated = load().map { entry ->
            if (entry.link.url != sourceUrl) return@map entry
            entry.copy(destinationLinks = entry.destinationLinks + (destinationKey to prepared))
        }
        save(updated)
        return updated
    }

    /** Updates what's known about an item, e.g. covers found for its songs, without changing recency. */
    fun update(sourceUrl: String, metadata: MusicMetadata, albumChecked: Boolean = false): List<HistoryEntry> {
        val updated = load().map { entry ->
            if (entry.link.url == sourceUrl) {
                // A cover lookup may finish with a snapshot taken before the album lookup.
                entry.copy(metadata = metadata.withMissingCatalogueDetails(entry.metadata), albumChecked = entry.albumChecked || albumChecked)
            } else {
                entry
            }
        }
        save(updated)
        return updated
    }

    /** Drops the links saved for [destinationKey], e.g. once they point at a site that's no longer used. */
    fun forget(destinationKey: String): List<HistoryEntry> {
        val updated = load().map { entry -> entry.copy(destinationLinks = entry.destinationLinks - destinationKey) }
        save(updated)
        return updated
    }

    fun clear() {
        preferences.edit { remove(KEY_HISTORY) }
    }

    /** Saves [entries] in place of whatever is stored, e.g. to undo clearing. */
    fun replace(entries: List<HistoryEntry>): List<HistoryEntry> =
        entries.take(MAX_ENTRIES).also(::save)

    private fun save(entries: List<HistoryEntry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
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
                    // A collection's songs as [title, artist, cover, link, album, length] lists, kept short.
                    .put("tracks", JSONArray().apply {
                        entry.metadata.tracks.forEach { track ->
                            val row = JSONArray().put(track.title).put(track.artist).put(track.artworkUrl.orEmpty()).put(track.url.orEmpty())
                            if (track.album != null || track.lengthMs != null) row.put(track.album ?: JSONObject.NULL)
                            track.lengthMs?.let(row::put)
                            put(row)
                        }
                    })
                    .putOpt("trackCount", entry.metadata.trackCount)
                    .putOpt("length", entry.metadata.lengthMs)
                    // An album's edition, so Recent opens the same one again.
                    .putOpt("explicit", entry.savedEdition)
                    .putOpt("upc", entry.metadata.upc)
                    .putOpt("releaseType", entry.metadata.releaseType)
                    .putOpt("statedSongs", entry.metadata.statedSongs)
                    .put("destinations", JSONObject().apply {
                        entry.destinationLinks.forEach { (key, prepared) ->
                            put(key, JSONObject().put("url", prepared.url).put("exact", prepared.exact)
                                .put("matchingEnabled", prepared.matchingEnabled).put("matcher", destinationMatchVersion(entry.link.type, key))
                                .putOpt("retry", prepared.retry?.toJson()))
                        }
                    })
            )
        }
        val stored = array.toString()
        known = stored to entries
        preferences.edit { putString(KEY_HISTORY, stored) }
    }

    private fun JSONObject.toEntry(): HistoryEntry? {
        val type = ItemType.entries.firstOrNull { it.name == optString("type") } ?: return null
        val id = optString("id").ifEmpty { return null }
        val title = optString("title").ifEmpty { return null }
        // Entries saved before multi-service support only stored Spotify items.
        val source = optString("service", MusicService.SPOTIFY.name)
        val service = if (source == "RECOGNIZED_SONG") null else MusicService.fromName(source) ?: return null
        val url = optString("url").ifEmpty { "https://open.spotify.com/${type.name.lowercase()}/$id" }
        val link = MusicLink(service, type, id, url, optString("region").ifEmpty { null })
        val prepared = optJSONObject("destinations")?.toDestinations(type).orEmpty()
        val tracks = optJSONArray("tracks")?.let { list ->
            (0 until list.length()).mapNotNull { index ->
                val song = list.optJSONArray(index) ?: return@mapNotNull null
                MusicMetadata(
                    song.optString(0).ifEmpty { return@mapNotNull null }, song.optString(1),
                    artworkUrl = song.optString(2).ifEmpty { null }, url = song.optString(3).ifEmpty { null },
                    album = (song.opt(4) as? String)?.takeIf(String::isNotBlank),
                    lengthMs = song.optLong(5).takeIf { it > 0 }
                )
            }
        }.orEmpty()
        val count = optInt("trackCount").takeIf { it > 0 }
        val length = optLong("length").takeIf { it > 0 }
        val album = (if (isNull("album")) optString("instrumentalAlbum") else optString("album")).ifBlank { null }
        val metadata = MusicMetadata(
            title, optString("artist"), type, optString("artwork").ifEmpty { null }, tracks, trackCount = count, lengthMs = length,
            album = album, explicit = opt("explicit") as? Boolean, upc = optString("upc").ifEmpty { null },
            releaseType = optString("releaseType").ifEmpty { null }, statedSongs = optInt("statedSongs").takeIf { it > 0 },
            // Kept before editions counted, or when its service failed to say: asked once more, as a missing album name is.
            editionUnread = link.tellsEdition && !has("explicit")
        )
        val missingAlbum = if (type == ItemType.TRACK) album == null else tracks.any { it.album == null }
        return HistoryEntry(link, metadata, prepared, albumChecked = (!link.hasCatalogAlbum || has("album") || !missingAlbum) && !metadata.editionUnread)
    }

    private fun JSONObject.toDestinations(type: ItemType): Map<String, PreparedLink> = keys().asSequence().mapNotNull { key ->
        val value = optJSONObject(key) ?: return@mapNotNull null
        val url = value.optString("url").ifBlank { return@mapNotNull null }
        val exact = value.optBoolean("exact")
        // Look up old exact links again. Presto album searches from before it could match albums also need a lookup.
        val checkVersion = exact || isPrestoAlbumDestination(type, key)
        if (checkVersion && value.optInt("matcher", 1) != destinationMatchVersion(type, key)) return@mapNotNull null
        val retry = value.optJSONObject("retry")?.let { ExactMatcher.Retry.fromJson(it) }
        key to PreparedLink(url, exact, value.optBoolean("matchingEnabled"), retry)
    }.toMap()

    /** An album found on a service before a version that found albums there otherwise is looked up again. */
    private fun destinationMatchVersion(type: ItemType, key: String): Int =
        maxOf(MATCH_VERSION, FIRST_ALBUM_MATCH_VERSION[key.substringBefore(Destination.BUILD_SEPARATOR)].takeIf { type == ItemType.ALBUM } ?: 0)

    private fun isPrestoAlbumDestination(type: ItemType, key: String): Boolean =
        type == ItemType.ALBUM && key.substringBefore(Destination.BUILD_SEPARATOR) == MusicService.PRESTO_MUSIC.name

    companion object {
        const val KEY_HISTORY = "history"
        private const val MAX_ENTRIES = 20
        /**
         * Presto from 12, when it could match albums, and TIDAL from 19, when it opened an album's own edition, explicit or
         * clean: before, a clean album's link could have kept the explicit one (Issue #1368).
         */
        private val FIRST_ALBUM_MATCH_VERSION = mapOf(MusicService.PRESTO_MUSIC.name to 12, MusicService.TIDAL.name to 19)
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

/** What Recent keeps of an album's edition: null when its service was asked and didn't say, none when that's still unread. */
private val HistoryEntry.savedEdition: Any?
    get() = metadata.explicit ?: JSONObject.NULL.takeIf { link.tellsEdition && !metadata.editionUnread }

/** An album whose service says which edition it is, explicit or clean. */
private val MusicLink.tellsEdition: Boolean
    get() = type == ItemType.ALBUM && service in setOf(MusicService.DEEZER, MusicService.APPLE_MUSIC, MusicService.SPOTIFY)

private val MusicLink.hasCatalogAlbum: Boolean
    get() = type != ItemType.ARTIST && (service == MusicService.APPLE_MUSIC || service == MusicService.DEEZER)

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
        upc = upc ?: latest.upc,
        releaseType = releaseType ?: latest.releaseType,
        statedSongs = statedSongs ?: latest.statedSongs,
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

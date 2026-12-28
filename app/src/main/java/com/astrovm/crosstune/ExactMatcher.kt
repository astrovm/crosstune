package com.astrovm.crosstune

import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** A queue in YouTube or YouTube Music: its [url], and the [songs] it plays, as asked for, those found there. */
internal data class YouTubeQueue(val url: String, val songs: List<MusicMetadata>)

/**
 * Raised when songs are matched otherwise, so what was found the old way is looked for again, in the lookups kept and in
 * Recent: 2, as every edition's length counts, which finds a single's official song where an upload was found before;
 * 3, as a name written both ways apart by a wide space goes by each, which finds Anri's song where a fan's upload was;
 * 4, as Qobuz's songs are found in the phone's own store; 5, as another channel's video needs a known matching length.
 * Version 6 uses the link's length and an explicit recording label to choose an edition.
 * Version 7 requires an accented Latin row to name the song.
 * Version 8 doesn't take a row in another script that says it's a live, karaoke or other take for the studio song, and
 * can use an artist's video and a matching store album to name a song in another script.
 * Version 9 learns the US store's name for a song another store found, so YouTube Music's row by Kenshi Yonezu is Lemon
 * by 米津玄師, where a fan's lyrics video was found.
 * Version 10 doesn't take a re-recording, From THE FIRST TAKE or 重生版, for the song unless it's asked for, so First Love
 * opens 宇多田ヒカル's own, and takes a credit of two known names together, G.E.M. 鄧紫棋, as the artist's.
 * Version 11 gives a missing store one retry before playing a fan upload and checks the upload again later.
 * Version 12 can confirm an untranslated search result by its own song ID in another YouTube Music language.
 * Version 13 matches two whole names in a bilingual store title when the artist's video repeats its credit.
 * Version 14 needs evidence from the link before opening a row that names a disco version.
 * Version 15 keeps disco requests separate from plain requests in the cache.
 * Version 16 can prove a parenthesized catalog alias from both credited video titles.
 * Version 17 checks the recording and artist across Apple Music, Deezer and MusicBrainz.
 * Version 18 opens an explicit or a clean edition by Apple's badge, or the first, and a radio edit's album take.
 * Version 24 reads a credit as one name where a service credits all of it, so an AC/DC song or album isn't a DC one
 * (Issue #1474). It skips 19 to 22 because albums are kept at 20 already, TIDAL's at 21 and TIDAL's artists at 22:
 * below 23, an AC/DC album or TIDAL artist kept at one of those would stay. It skips 23 too, another fix's number, so
 * the two never merge into one version and leave what the first kept at it unlooked-up by the second.
 * Version 25 takes no guest's name, nor a later name joined by "with", "vs." or "con", as proof of an artist whose name
 * holds it, in Deezer's and Apple's names too (Issues #1388 and #1390).
 * Version 26 reads an album named for an unplugged concert, "(MTV Unplugged)" or "MTV Unplugged in New York", as the live
 * take's, so a studio link no longer keeps that concert's row, nor a live link the studio's (Issue #1582, Issue #1609).
 * Version 27 reads a credit's guests and separators written in wide or styled letters, "ｆｅａｔ．" or "＆", and an "x" or
 * a sign that starts a credit as part of its first name, "X JAPAN" or "&TEAM".
 * Version 28 looks up songs found by the YouTube Music search again, so a live album cannot keep an old karaoke answer:
 * YouTube Music's, and YouTube's, which the same search finds and alternative apps such as Metrolist and NewPipe open.
 * It also replaces TIDAL album answers kept at an older version.
 * Version 29 reads a version tag in full-width brackets, 【】, 〔〕 or after an em dash, as in plain ones (Issue #1575), so
 * "Song（Live）" is searched as "Song" and its version checked: what was kept for such a title, found or not, is looked up again.
 * Version 30 lets in only the take an album or a title says, on YouTube Music and YouTube songs: a remix isn't the song
 * Apple has on a karaoke album (Issue #1552).
 * Version 31 takes a Deezer song's own recording and edition on TIDAL, and keeps the first rank of a repeated album barcode.
 * Version 32 keeps bands together, reads wide guest markers and checks partial artist names only against the lead.
 * Version 33 prefers the audio recording to a video on Spotify.
 * Version 34 checks Apple's romanized credit and rules out an added part or a much longer namesake on YouTube.
 * Version 35 checks tied Deezer and TIDAL releases against the Apple album link (Issue #1509).
 * Version 36 checks the ordered tracks when Apple returns several editions for every barcode; 37 recognizes TVバージョン/TVヴァージョン and fullwidth tags on YouTube; 38 rejects foreign-kanji rows beside a named song row and yields competing another-script titles to the artist's own matching video; 39 rejects disjoint-kanji rows against known store kanji titles and unrelated pure-kana rows against unambiguous Japanese romaji titles (Issue #983); 40 opens the take the link's album says it is, "Song" on "Hits (Live)", on every service, not the studio song of the same name, and an album a store says is remastered or says more of, "Hits (Deluxe) [Live]" for "Hits (Deluxe)".
 */
// A fix that changes what a lookup finds must go past every kind's own version, as FIRST_LINK_ALBUM_MATCH_VERSION and
// FIRST_TIDAL_EDITION_MATCH_VERSION in HistoryStore and FIRST_TIDAL_ARTIST_MATCH_VERSION here, or the answers Recent kept
// at those stay: it keeps each kind's at the higher of this and its own.
/** The latest rule for a song, on any service. */
internal const val SONG_MATCH_VERSION = 40
/** The latest version that applies to every kind of answer. */
internal const val BASE_MATCH_VERSION = 32

/** A song on [service] is found by the YouTube Music search, as ExactMatcher looks for both: YouTube Music's and YouTube's. */
internal fun isYouTubeSearchSong(service: MusicService?, type: ItemType): Boolean =
    (service == MusicService.YOUTUBE_MUSIC || service == MusicService.YOUTUBE) && type == ItemType.TRACK

internal fun isSpotifySong(service: MusicService?, type: ItemType): Boolean =
    service == MusicService.SPOTIFY && type == ItemType.TRACK

internal fun isTidalSong(service: MusicService?, type: ItemType): Boolean =
    service == MusicService.TIDAL && type == ItemType.TRACK

internal fun isTidalAlbum(service: MusicService?, type: ItemType): Boolean =
    service == MusicService.TIDAL && type == ItemType.ALBUM

internal fun isTidalArtist(service: MusicService?, type: ItemType): Boolean =
    service == MusicService.TIDAL && type == ItemType.ARTIST

/**
 * TIDAL's artists from 22, when the fans rule ran on Deezer's song search too: before, a less known artist's song first
 * there could open them for a famous one of the name, as another Low for the band (Issue #1381). It is independent of
 * the version for a TIDAL album or for a song the YouTube Music search finds.
 */
internal const val FIRST_TIDAL_ARTIST_MATCH_VERSION = 22

/** The latest rule for an album, on any service. */
internal const val ALBUM_MATCH_VERSION = 40

private fun MusicLink?.checksAppleAlbum(target: MusicService?): Boolean =
    this?.service == MusicService.APPLE_MUSIC && type == ItemType.ALBUM && (target == MusicService.DEEZER || target == MusicService.TIDAL)

/** The latest rule that applies to what was found for an item of [type] on [service]. */
internal fun matchVersion(service: MusicService?, type: ItemType): Int {
    val scoped = when {
        service != null && type == ItemType.ALBUM -> ALBUM_MATCH_VERSION
        service != null && type == ItemType.TRACK -> SONG_MATCH_VERSION
        isTidalArtist(service, type) -> FIRST_TIDAL_ARTIST_MATCH_VERSION
        else -> BASE_MATCH_VERSION
    }
    return maxOf(BASE_MATCH_VERSION, scoped)
}

/**
 * TIDAL needs the link's edition, as does Deezer for an Apple album. While the source is down, an old
 * match may open the wrong edition, and a new one would save that mistake after the source recovers.
 */
internal fun waitsForEdition(target: MusicService?, metadata: MusicMetadata, link: MusicLink?): Boolean =
    metadata.editionUnread && (target == MusicService.TIDAL || link.checksAppleAlbum(target))

/**
 * Finds a direct link to the same item using services' key-less search APIs: Apple's iTunes
 * Search API and Deezer's public API, plus the search behind Bandcamp's, YouTube Music's, TIDAL's,
 * SoundCloud's, Audiomack's and Presto Music's own sites, and Qobuz's store pages, which have no documented API.
 * Any failure or uncertain match returns null so the caller falls back to a search.
 */
internal class ExactMatcher(
    private val client: OkHttpClient,
    private val country: String = Locale.getDefault().country,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Where what's found is remembered, so the same song isn't looked up again. */
    private val cache: LookupCache? = null,
    private val apis: ServiceApis = ServiceApis(client, country, ioDispatcher),
    /**
     * The one of [rows], a service's search results as "title | details", that is the song, by its
     * index; null for none. The last Boolean says the rows are videos anyone put up. Asked last, when
     * nothing matches by name: ChatGPT, when signed in.
     */
    private val pick: suspend (MusicMetadata, List<String>, Boolean) -> Int? = { _, _, _ -> null },
    /**
     * How long a song looked for and not found stays not found, so it isn't looked for again, and
     * ChatGPT asked again, each time it's opened; none by default.
     */
    private val missingForMs: Long = 0,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    /** How long a search has, and then ChatGPT to pick from what it found. */
    private val timeoutMs: Long = TIMEOUT_MS,
    private val pickTimeoutMs: Long = PICK_TIMEOUT_MS,
    /** A Spotify artist's id by their name, see [MusicBrainz.spotifyArtist]; none by default. */
    private val spotifyArtist: suspend (String) -> String? = { null },
    /** Independent names of an artist, or none when they cannot be established. */
    private val artistAliases: suspend (String) -> Set<String>? = { null },
    /**
     * ISRCs of the artist whose page elsewhere a link is, when their name is one the given check takes, see
     * [MusicBrainz.linkedArtistIsrcs]; none by default.
     */
    private val linkedArtistIsrcs: suspend (MusicLink, (String) -> Boolean) -> List<String>? = { _, _ -> emptyList() },
    private val wallNow: () -> Long = { System.currentTimeMillis() },
    private val lookupTime: TimeSource = TimeSource.Monotonic,
    private val artistAliasTimeoutMs: Long = ARTIST_ALIAS_WAIT_MS,
    private val appleProofWaitMs: Long = APPLE_PROOF_WAIT_MS,
    private val explicitWaitMs: Long = EXPLICIT_WAIT_MS,
    /** A Spotify album known to contain the source recording, see [MusicBrainz.spotifyAlbum]. */
    private val spotifyAlbum: suspend (MusicMetadata) -> String? = { null }
) {

    /** What looking for something came to: found, not there, or no answer, e.g. offline, which says neither. */
    sealed interface Match {
        /** An upload found during a store outage can open now and still need another lookup later. */
        data class Found(val url: String, val lasting: Boolean = true) : Match
        data object WaitingForNames : Match
        data object Missing : Match
        data object Failed : Match
    }

    /** A lookup to try again because a store that could name the song was down. */
    data class Retry(val heldAtMs: Long? = null) {
        fun toJson(): JSONObject = JSONObject().putOpt("heldAtMs", heldAtMs)

        companion object {
            fun fromJson(json: JSONObject): Retry = Retry(json.optLong("heldAtMs", -1).takeIf { it >= 0 })
        }
    }

    data class Lookup(val match: Match, val retry: Retry? = null)

    private data class SavedAnswer(val url: String?, val retry: Retry? = null) {
        val confirmedUrl: String? get() = url.takeIf { retry == null }
        val provisionalUrl: String? get() = url.takeIf { retry != null }

        fun forCache(): String = retry?.toJson()?.putOpt("url", url)?.toString() ?: url.orEmpty()
    }

    private suspend fun savedAnswer(key: String): SavedAnswer? = cache?.get(key)?.let { value ->
        if (value.startsWith("{")) {
            answeredOr(null) {
                val json = JSONObject(value)
                SavedAnswer(json.optString("url").ifEmpty { null }, Retry.fromJson(json))
            }
        } else {
            SavedAnswer(value)
        }
    }

    /** When each thing looked for and not found was, by its [cacheKey]. */
    private val missing = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** When each thing was looked for while a store that could have named it failed, and what that came to, by its [cacheKey]. */
    private val unsure = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Lookup>>()

    /** When the wait started, by the clock used during it and the clock that survives a restart. */
    private class NameHold(private val startedAt: Long, val wallTime: Long) {
        fun waiting(at: Long): Boolean = at - startedAt < UNSURE_FOR_MS
        fun pending(): Lookup = Lookup(Match.WaitingForNames, Retry(wallTime))
    }

    private val waitingForNames = java.util.concurrent.ConcurrentHashMap<String, NameHold>()

    /** Keeps checking saved answers and writing them together while lookups run independently. */
    private val savingAnswers = Mutex()

    /** What an artist's own Bandcamp page name may add to their name. */
    private val pageSuffixes = listOf("", "music", "band", "official", "officialmusic")

    /**
     * Whether a YouTube video is music: a song or an official music video, as YouTube Music counts
     * them, or someone's own upload they put under Music, like a concert they filmed; not a tutorial
     * or a vlog. Null when it can't be told, e.g. offline.
     */
    suspend fun isMusicVideo(videoId: String): Boolean? = withTimeoutOrNull(TIMEOUT_MS) {
        answeredOr(null) {
            val body = YouTubeMusicApi.body(language = null).put("videoId", videoId)
            musicVideoTypeIn(fetchJson(YouTubeMusicApi.NEXT_URL, body))?.let { it in MUSIC_VIDEO_TYPES || uploadedAsMusic(videoId) }
        }
    }

    /** Whether whoever put the video up filed it under Music, as YouTube tells whoever plays it. */
    private suspend fun uploadedAsMusic(videoId: String): Boolean {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", YOUTUBE_CLIENT_VERSION)
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("videoId", videoId)
        val video = fetchJson(YOUTUBE_PLAYER_URL, body).optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
        return video?.optString("category") == "Music"
    }

    suspend fun find(target: MusicService, metadata: MusicMetadata): String? = (lookFor(target, metadata) as? Match.Found)?.url

    suspend fun findForList(target: MusicService, metadata: MusicMetadata): String? =
        (lookForList(target, metadata) as? Match.Found)?.url

    /** A short outage needn't cost the queue a song. Both attempts share the same playback deadline. */
    suspend fun lookForList(target: MusicService, metadata: MusicMetadata): Match {
        if (target != MusicService.SPOTIFY) return lookFor(target, metadata)
        val match = withTimeoutOrNull(timeoutMs) { match(target, metadata, retrying = true).match }
        cache?.save()
        return match ?: Match.Failed
    }

    /** What [target] has for [metadata], telling a song that isn't there from one that couldn't be looked for. */
    suspend fun lookFor(target: MusicService, metadata: MusicMetadata): Match = lookup(target, metadata).match

    /** Recent can supply the retry and its provisional URL if the cache was cleared. [link] is what was opened, when it was a link. */
    suspend fun lookup(
        target: MusicService, metadata: MusicMetadata, retry: Retry? = null, provisionalUrl: String? = null, link: MusicLink? = null
    ): Lookup = match(target, withArtistLink(target, metadata, link), retry?.let { SavedAnswer(provisionalUrl, it) }, link).also { cache?.save() }

    /**
     * An artist's link kept with the artist on its way to TIDAL, which finds a Deezer artist by the link's own songs, and
     * another service's artist through MusicBrainz when Deezer doesn't settle who: Deezer has other artists of most names,
     * as the band Low's. Only there: a song or an album has its own code, and other apps look for the name. Its answer is
     * remembered by the link, as every link's is, see [cacheKey].
     */
    private fun withArtistLink(target: MusicService, metadata: MusicMetadata, link: MusicLink?): MusicMetadata =
        if (target == MusicService.TIDAL && link?.type == ItemType.ARTIST) metadata.copy(url = link.url) else metadata

    private fun isDeezerArtist(link: MusicLink) = link.service == MusicService.DEEZER && link.type == ItemType.ARTIST

    /** [link] is what was opened, when it was a link, which the answer is remembered by. */
    private suspend fun match(
        target: MusicService, metadata: MusicMetadata, previous: SavedAnswer? = null, link: MusicLink? = null, retrying: Boolean = false
    ): Lookup {
        // A playlist whose songs aren't known may be an album put up as one, e.g. a SoundCloud set,
        // so it's found as that album, by the same artist, or not at all. Presto only looks up album links.
        val maybeAlbum = target != MusicService.PRESTO_MUSIC && metadata.type == ItemType.PLAYLIST && metadata.tracks.isEmpty()
        val item = if (maybeAlbum) metadata.copy(type = ItemType.ALBUM) else metadata
        // Other apps need an account to search, so there's nothing to look up or remember.
        if (!canMatchExactly(target, item.type)) return Lookup(Match.Missing)
        if (waitsForEdition(target, item, link)) return Lookup(Match.Failed)
        // A set found as an album goes through the same barcode checks and expires with other albums.
        val key = cacheKey("find", target, item, link)
        val apple = link.takeIf { it.checksAppleAlbum(target) }
        return remembered(key, previous) {
            if (apple == null) lookUp(target, item, retrying = retrying)
            else withContext(CancelBodyReads()) { lookUp(target, item, retrying = retrying, apple = apple) }
        }
    }

    /**
     * For a queue, where a song that plays beats one that is left out: the song's exact match, or else
     * the first song by the same artist whose title has all the words of the other's, e.g. a title
     * written in another script or a classical work's long name. Kept apart from [match]'s answers,
     * which a single song is opened with.
     */
    private suspend fun matchForQueue(target: MusicService, metadata: MusicMetadata): String? {
        if (!isYouTubeSearchSong(target, metadata.type)) {
            return (match(target, metadata).match as? Match.Found)?.url
        }
        metadata.url?.let(MusicLinks::linkFor)?.youtubeVideoOn(target)?.let { return it }
        val single = savedAnswer(cacheKey("find", target, metadata))
        single?.confirmedUrl?.let { return it }
        val queued = remembered(cacheKey("queue", target, metadata), single) { lookUp(target, metadata, loosely = true, retrying = true) }
        return (queued.match as? Match.Found)?.url
    }

    /**
     * A search's answer: what it found, or else, on YouTube, the songs and videos it turned up for
     * ChatGPT to pick from, given its own while, as it takes a few seconds.
     */
    private class Answer(
        val url: String?, val toPick: ToPick? = null, val final: Boolean = true, val lasting: Boolean = true,
        val waitForNames: Boolean = false, val artistVideo: String? = null, val matchedAudio: Boolean = false,
        val localizedUrl: (suspend () -> String?)? = null
    )

    private class ToPick(
        val metadata: MusicMetadata, val songs: List<Row>, val videos: List<Row>, val watchUrl: String,
        val names: Names, val songIds: Set<String>, val conflictingLengths: List<Long>, val requiresNamedVideo: Boolean
    )

    /**
     * What [lookUp] came to, and whether it's only for now, as a store that could have named the song failed: [unsure].
     * Then a miss is no answer, and what's found still needs a retry.
     */
    private class Looked(
        val match: Match, val unsure: Boolean = false, val waitForNames: Boolean = false,
        private val artistVideo: String? = null, val matchedAudio: Boolean = false
    ) {
        fun matchAfterOutage(afterOutage: Boolean): Match =
            if (afterOutage && artistVideo != null) Match.Found(artistVideo) else match
    }

    /**
     * What [target] has for [metadata]. A search that failed or timed out is asked once more when
     * [retrying], e.g. for a queue, where one song in fifty must not be lost to a slow moment; an
     * answer of "none" is final, unless what would have proved the song failed: then it's no answer,
     * and not asked again at once, as the store that failed is likely still down.
     */
    private suspend fun lookUp(
        target: MusicService, metadata: MusicMetadata, loosely: Boolean = false, retrying: Boolean = false, apple: MusicLink? = null
    ): Looked {
        val tryMs = tryMs(target, metadata)
        // For a Spotify list the second attempt has the same deadline as the first.
        val lastCall = lookupTime.markNow() + (tryMs - tryMs / LAST_CALL_PARTS).milliseconds
        val search = suspend { findOn(target, metadata, loosely, lastCall, retrying, apple) }
        return lookUpOnce(tryMs, search)
            ?: (if (retrying) lookUpOnce(tryMs, search) else null)
            ?: Looked(Match.Failed)
    }

    /** One search of [lookUp], given [tryMs]: null when it failed or timed out, which is no answer. */
    private suspend fun lookUpOnce(tryMs: Long, search: suspend () -> Answer): Looked? {
        val start = lookupTime.markNow()
        val answer = try {
            withTimeoutOrNull(tryMs) { search() } ?: return null
        } catch (failure: IOException) {
            // A queue must leave a rate-limited service alone, even when there's time to try again.
            return if (rateLimited(failure)) Looked(Match.Failed) else null
        } catch (_: JSONException) {
            return null
        }
        // A stalled localized search spends only what's left of the search time and doesn't lose the picker.
        val url = answer.url ?: answer.localizedUrl?.let { localize ->
            withTimeoutOrNull(tryMs - start.elapsedNow().inWholeMilliseconds) { localize() }
        }
        val match = url?.let { Match.Found(it, answer.lasting) } ?: answer.toPick?.let { picked(it, answer.lasting) } ?: Match.Missing
        return if (match == Match.Missing && !answer.final) Looked(Match.Failed, unsure = true)
        else Looked(match, unsure = !answer.lasting, waitForNames = answer.waitForNames, artistVideo = answer.artistVideo, matchedAudio = answer.matchedAudio)
    }

    /**
     * How long a try of [lookUp] has: [timeoutMs], or [LINKED_ARTIST_PARTS] fifths of it for an artist on TIDAL whose link
     * MusicBrainz may be asked about, as a busy MusicBrainz is asked again after up to 7.7 s of waits. Its link still
     * says first only within [LINK_FIRST_PARTS] fifths, see [findArtistOnTidal].
     */
    private fun tryMs(target: MusicService, metadata: MusicMetadata): Long {
        val linked = target == MusicService.TIDAL && metadata.type == ItemType.ARTIST &&
            metadata.url?.let(MusicLinks::linkFor)?.let { MusicBrainz.artistPages(it) }.orEmpty().isNotEmpty()
        return if (linked) timeoutMs * LINKED_ARTIST_PARTS / LOOKUP_PARTS else timeoutMs
    }

    private fun rateLimited(failure: Throwable): Boolean = when (failure) {
        is ServiceApis.ServiceException -> failure.code == HTTP_TOO_MANY_REQUESTS
        is DeezerError -> failure.code == DEEZER_QUOTA
        else -> false
    }

    private suspend fun findOn(
        target: MusicService, metadata: MusicMetadata, loosely: Boolean, lastCall: TimeMark, queued: Boolean, apple: MusicLink?
    ): Answer = when (target) {
        MusicService.APPLE_MUSIC -> Answer(findOnAppleMusic(metadata)?.url)
        MusicService.DEEZER -> Answer(findOnDeezer(metadata, apple))
        MusicService.BANDCAMP -> Answer(findOnBandcamp(metadata))
        MusicService.TIDAL -> Answer(findOnTidal(metadata, apple))
        MusicService.SPOTIFY -> withContext(CancelBodyReads()) { findOnSpotify(metadata, lastCall, queued) }
        MusicService.SOUNDCLOUD -> Answer(findOnSoundCloud(metadata))
        MusicService.AUDIOMACK -> Answer(findOnAudiomack(metadata))
        MusicService.PRESTO_MUSIC -> Answer(findOnPresto(metadata))
        MusicService.QOBUZ -> Answer(findOnQobuz(metadata))
        MusicService.YOUTUBE_MUSIC -> findOnYouTubeMusic(metadata, YOUTUBE_MUSIC_WATCH_URL, loosely)
        // YouTube.
        else -> findOnYouTubeMusic(metadata, YOUTUBE_WATCH_URL, loosely)
    }

    /** The song ChatGPT picks among the songs, then the videos; no answer in time is no answer. */
    private suspend fun picked(toPick: ToPick, lasting: Boolean): Match {
        val url = withTimeoutOrNull(pickTimeoutMs) {
            Answer(pickedFrom(toPick, videos = false) ?: pickedFrom(toPick, videos = true))
        } ?: return Match.Failed
        return url.url?.let { Match.Found(it, lasting) } ?: Match.Missing
    }

    /**
     * The [link] separates items named alike. The length and the album separate recordings as they're learned: a concert's
     * album that only the store calls live is told by its name.
     * TIDAL's [tidalAlbumEdition] separates albums whose editions and barcodes differ.
     */
    private fun cacheKey(kind: String, target: MusicService?, metadata: MusicMetadata, link: MusicLink? = null): String {
        val edition = if (metadata.requestsDisco()) "/disco" else ""
        val version = matchVersion(target, metadata.type)
        val store = link?.takeIf { it.checksAppleAlbum(target) }?.let { "store=${it.region ?: "us"}/${metadata.explicit}" }
        val album = metadata.album?.takeIf { target != null }?.let { albumKeyPart(it, metadata, edition.isNotEmpty()) }
        return (listOf("$kind@$version$edition", target?.name.orEmpty(), metadata.type.name, keyPart(metadata.title), keyPart(metadata.artist), metadata.url.orEmpty()) +
            listOfNotNull(metadata.linkLengthMs, link?.let(::linkKey), album, store) + editionKey(target, metadata)).joinToString("|")
    }

    /**
     * A disco request already says so in the key, so each way of writing the [album]'s disco note shares one answer.
     * "A (Live)" and "Alive" are one name without their signs, and only one of them is live.
     */
    private fun albumKeyPart(album: String, metadata: MusicMetadata, disco: Boolean): String =
        (listOf("album=${albumKey(album, disco)}") + takesByItsAlbum(metadata).sorted().map { take -> "take=$take" }).joinToString("|")

    /** A [name] as a part of a cache key, any bar in it told from those between the parts. */
    private fun keyPart(name: String) = name.replace("\\", "\\\\").replace("|", "\\|")

    /**
     * A link's own item, by its service, kind and ID: what's read from a link doesn't always tell two of its items apart, as
     * a standard and a deluxe album Apple names alike, whose lookup gives no address for either, so each is remembered by
     * its link. Answers kept before, by the name alone, aren't a link's, so the link is looked up again once. None for a
     * song known by name rather than by a service's link: it's remembered by the name.
     */
    private fun linkKey(link: MusicLink): String? = link.service?.let { "from=${it.name}/${link.type.name}/${link.id}" }

    /**
     * Clean and explicit releases share a name. Remember them apart for TIDAL songs and for both TIDAL and Deezer albums.
     * Always said for a TIDAL album, even when the link doesn't say, so what was found before editions counted is looked for again.
     * So is its kind of release, when it says, as an album and its single of one name are found apart, see [tidalCandidates].
     * Spotify can use an album and the source recording code to find a song that's missing by name.
     */
    private fun editionKey(target: MusicService?, metadata: MusicMetadata): List<String> = when {
        target == MusicService.SPOTIFY -> listOf("edition", metadata.explicit.toString(), metadata.isrc.orEmpty(), metadata.album.orEmpty())
        isTidalSong(target, metadata.type) -> listOf("edition", metadata.explicit.toString(), metadata.isrc.orEmpty())
        target == MusicService.DEEZER && metadata.type == ItemType.ALBUM ->
            listOf("edition", metadata.explicit.toString(), metadata.releaseType.orEmpty())
        isTidalAlbum(target, metadata.type) -> listOfNotNull("edition", metadata.explicit.toString(), metadata.upc.orEmpty(), metadata.releaseType?.let { "kind=$it" })
        else -> emptyList()
    }

    /**
     * What was found under [key] before, or [lookUp]'s answer, which is kept when it found
     * something; when it found nothing, that's kept for [missingForMs]. One reached while a store that
     * could have named the song failed is held for a while, at most as long, and then asked again: what
     * it found may be a fan's video where that store's name finds the song. Held, asking again at once,
     * as a card does, doesn't ask every service again for the store that's down.
     * Give the store one 30-second hold if it could name a competing result and there is no provisional URL.
     * After that, open the saved provisional URL if the next lookup still fails. Each open asks again after the
     * short in-memory pause, so the artist's video can replace the upload once the store answers.
     */
    private suspend fun remembered(key: String, previous: SavedAnswer? = null, lookUp: suspend () -> Looked): Lookup {
        val changes = CacheChanges()
        try {
            return changes.findAnswer(key, previous, lookUp).also(changes::keepRetry)
        } finally {
            changes.flush()
        }
    }

    private suspend fun CacheChanges.findAnswer(key: String, previous: SavedAnswer?, lookUp: suspend () -> Looked): Lookup {
        val (outage, hold, earlier) = savingAnswers.withLock {
            val saved = savedAnswer(key)
            // Recent can still have an upload after another open found the artist's video.
            saved?.confirmedUrl?.let { return Lookup(Match.Found(it)) }
            val outage = previousOutage(saved, previous)
            if (outage == null) {
                missing[key]?.takeIf { now() - it < missingForMs }?.let { return Lookup(Match.Missing) }
            }

            val hold = nameHold(key, saved, outage)
            hold?.takeIf { it.waiting(now()) }?.let { return it.pending() }
            val earlier = unsure[key]
            earlier?.takeIf { now() - it.first < minOf(missingForMs, UNSURE_FOR_MS) }?.let { return it.second }
            Triple(outage, hold, earlier?.second)
        }
        val looked = lookUp()
        return answerLookup(key, outage, hold, earlier, looked)
    }

    private fun previousOutage(saved: SavedAnswer?, previous: SavedAnswer?): SavedAnswer? {
        // The cache can have corrected a hold timestamp that Recent still has from before a clock change.
        val retry = saved?.retry?.takeIf { it.heldAtMs != null } ?: previous?.retry ?: saved?.retry ?: return null
        return SavedAnswer(saved?.provisionalUrl ?: previous?.provisionalUrl, retry)
    }

    private suspend fun CacheChanges.answerLookup(
        key: String, outage: SavedAnswer?, hold: NameHold?, earlier: Lookup?, looked: Looked
    ): Lookup = savingAnswers.withLock {
        val saved = savedAnswer(key)
        // Another lookup may have saved the artist's video while this one was waiting for the store.
        saved?.confirmedUrl?.let { return@withLock Lookup(Match.Found(it)) }
        val retry = saved?.retry ?: hold?.let { Retry(it.wallTime) } ?: outage?.retry
        val provisional = provisionalUrl(saved, outage, earlier, looked.waitForNames)
        if (provisional == null && (looked.waitForNames || looked.match == Match.Failed)) {
            waitingAnswer(key, saved, retry, canStart = looked.waitForNames)?.let { return@withLock it }
        }
        // A recovered audio track beats a provisional video even if the video page is now down.
        val match = resolvedMatch(looked, provisional, retry != null || earlier != null)
        rememberAnswer(key, saved, looked, match, retry, provisional)
    }

    private fun provisionalUrl(saved: SavedAnswer?, outage: SavedAnswer?, earlier: Lookup?, keepEarlier: Boolean): String? {
        val earlierUrl = (earlier?.match as? Match.Found)?.url
        return saved?.provisionalUrl ?: outage?.url ?: earlierUrl.takeIf { keepEarlier }
    }

    private fun resolvedMatch(looked: Looked, provisional: String?, hadOutage: Boolean): Match =
        if (looked.unsure && provisional != null && !looked.matchedAudio) Match.Found(provisional, lasting = false)
        else looked.matchAfterOutage(hadOutage)

    private suspend fun CacheChanges.nameHold(key: String, saved: SavedAnswer?, outage: SavedAnswer?): NameHold? {
        if (outage?.url != null) return null
        val heldAt = outage?.retry?.heldAtMs ?: return waitingForNames[key]
        val at = now()
        val wall = wallNow()
        val start = minOf(heldAt, wall)
        val hold = waitingForNames.computeIfAbsent(key) { NameHold(at - (wall - start), start) }
        if (hold.wallTime < heldAt) {
            // Keep the corrected start so the next restart counts time spent waiting here.
            saveAnswer(key, saved, SavedAnswer(null, Retry(hold.wallTime)))
        }
        return hold
    }

    private suspend fun CacheChanges.waitingAnswer(key: String, saved: SavedAnswer?, retry: Retry?, canStart: Boolean): Lookup? {
        val existing = waitingForNames[key]
        if (existing != null) return existing.takeIf { it.waiting(now()) }?.pending()
        if (!canStart || retry?.heldAtMs != null) return null
        val hold = NameHold(now(), wallNow())
        waitingForNames[key] = hold
        val pending = hold.pending()
        saveAnswer(key, saved, SavedAnswer(null, pending.retry))
        return pending
    }

    private suspend fun CacheChanges.rememberAnswer(
        key: String, saved: SavedAnswer?, looked: Looked, match: Match, previous: Retry?, provisional: String?
    ): Lookup {
        if (looked.unsure) {
            val retry = if (match is Match.Found) {
                (previous ?: Retry()).also { saveAnswer(key, saved, SavedAnswer(match.url, it)) }
            } else {
                previous
            }
            return Lookup(match, retry).also { unsure[key] = now() to it }
        }
        if (match == Match.Failed) return Lookup(provisional?.let { Match.Found(it, lasting = false) } ?: match, previous)

        waitingForNames.remove(key)
        unsure.remove(key)
        if (match is Match.Found) saveAnswer(key, saved, SavedAnswer(match.url))
        if (match == Match.Missing) {
            saved?.let { discardAnswer(key, it) }
            missing[key] = now()
        }
        return Lookup(match)
    }

    private inner class CacheChanges {
        private var needsFlush = false

        suspend fun saveAnswer(key: String, saved: SavedAnswer?, answer: SavedAnswer) {
            if (cache == null || saved == answer) return
            cache.put(key, answer.forCache())
            if (answer.retry != null || saved?.retry != null) needsFlush = true
        }

        suspend fun discardAnswer(key: String, saved: SavedAnswer) {
            cache?.discard(key, saved.forCache())
            needsFlush = true
        }

        fun keepRetry(answer: Lookup) {
            // Another lookup may have saved this retry and still be writing it to disk.
            if (answer.retry != null) needsFlush = true
        }

        suspend fun flush() {
            if (needsFlush) cache?.flush()
        }
    }

    /**
     * One queue for [tracks] in YouTube Music or YouTube ([target]): each song is matched to its
     * video, then YouTube makes a temporary playlist of those videos, opened at the first. No
     * account needed. [onProgress] hears how many have been looked up. Null when none match.
     */
    suspend fun youtubeQueue(target: MusicService, tracks: List<MusicMetadata>, onProgress: (Int) -> Unit): YouTubeQueue? {
        val looked = AtomicInteger()
        val lookups = Semaphore(QUEUE_LOOKUPS_AT_ONCE)
        val found = coroutineScope {
            tracks.map { track ->
                async {
                    lookups.withPermit { matchForQueue(target, track) }.also { onProgress(looked.incrementAndGet()) }
                }
            }.awaitAll()
        }.zip(tracks).mapNotNull { (url, track) -> url?.toHttpUrl()?.queryParameter("v")?.let { it to track } }.distinctBy { it.first }
        cache?.save()
        if (found.isEmpty()) return null
        val ids = found.map { it.first }
        val watch = if (target == MusicService.YOUTUBE_MUSIC) YOUTUBE_MUSIC_WATCH_URL else YOUTUBE_WATCH_URL
        val list = try {
            temporaryPlaylist(ids)
        } catch (_: IOException) {
            null
        }
        // Without the playlist, the first song still plays, on its own.
        val songs = if (list != null) found.map { it.second } else listOf(found.first().second)
        return YouTubeQueue(watch + ids.first() + (list?.let { "&list=$it" } ?: ""), songs)
    }

    /** YouTube answers a list of videos with a redirect to a temporary playlist of them. */
    private suspend fun temporaryPlaylist(ids: List<String>): String? {
        val url = YOUTUBE_WATCH_VIDEOS_URL.toHttpUrl().newBuilder().addQueryParameter("video_ids", ids.joinToString(",")).build()
        val noRedirects = client.newBuilder().followRedirects(false).build()
        return noRedirects.newCall(Request.Builder().url(url).get().build()).answer(ioDispatcher) { response ->
            response.header("Location")?.toHttpUrlOrNull()?.queryParameter("list")
        }
    }

    data class AppleMusicMatch(val url: String, val lengthMs: Long?)

    /** Radio queue text needs its own title check, without using a cached general match. */
    suspend fun findRadioSong(metadata: MusicMetadata): AppleMusicMatch? =
        withTimeoutOrNull(timeoutMs) { answeredOr(null) { findOnAppleMusic(metadata, radio = true) } }

    private suspend fun findOnAppleMusic(metadata: MusicMetadata, radio: Boolean = false): AppleMusicMatch? {
        val (entity, nameKey, urlKey) = when (metadata.type) {
            ItemType.TRACK -> Triple("song", "trackName", "trackViewUrl")
            ItemType.ALBUM -> Triple("album", "collectionName", "collectionViewUrl")
            else -> Triple("musicArtist", "artistName", "artistLinkUrl")
        }
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", searchQuery(metadata))
            .addQueryParameter("entity", entity)
            .addQueryParameter("limit", "10")
            .apply { if (country.length == 2) addQueryParameter("country", country) }
            .build()
        val results = fetchJson(url.toString()).optJSONArray("results")?.objects() ?: return null
        // Apple marks some albums in their name, e.g. "Name - Single", which the source doesn't.
        fun read(result: JSONObject) = MusicMetadata(
            result.optString(nameKey).removeSuffix(" - Single").removeSuffix(" - EP"), result.optString("artistName"),
            album = result.nonBlankString("collectionName"), lengthMs = result.positiveLong("trackTimeMillis")
        )
        val (song, there) = asTheStoreHasIt(metadata, results, ::read)
        val named = byWholeCredit(metadata, there.filter { result ->
            val found = read(result)
            if (radio) RadioGarden.sameTitle(metadata.title, found.title) && byTheArtist(metadata, found.artist, found.lengthMs)
            else matchesSong(song, found)
        }, opens = { asLong(metadata, it) { song -> song.optLong("trackTimeMillis") } && it.optString(urlKey).linkTo(MusicService.APPLE_MUSIC) != null }) {
            it.optString("artistName")
        }
        return asLongFirst(metadata, named) { it.optLong("trackTimeMillis") }.firstNotNullOfOrNull { result ->
            val length = result.optLong("trackTimeMillis").takeIf { it in 1L..Int.MAX_VALUE.toLong() }
            result.optString(urlKey).linkTo(MusicService.APPLE_MUSIC)?.let { AppleMusicMatch(it, length) }
        }
    }

    private suspend fun findOnDeezer(metadata: MusicMetadata, apple: MusicLink?): String? {
        val search = searchDeezerByName(metadata)
        val (song, there) = asDeezerHasIt(metadata, search)
        val named = byWholeCredit(metadata, thoseOnDeezer(song, there) { matchesSong(song, it) }, opens = {
            asLong(metadata, it, ::durationMs) && it.optString("link").linkTo(MusicService.DEEZER) != null
        }) { readOnDeezer(it).artist }
        // Rank only the releases we can check. A later row can still open if all three have been removed.
        val ranked = if (metadata.type != ItemType.ALBUM) asLongFirst(metadata, named, ::durationMs)
            else rankedReleases(named.take(TIDAL_CODES), metadata) + named.drop(TIDAL_CODES)
        val codes = mutableMapOf<Long, String?>()
        val preferred = apple?.let { source ->
            val playable = ranked.take(TIDAL_CODES).filter { it.optString("link").linkTo(MusicService.DEEZER) != null }
            appleEdition(source, metadata, playable, search, codes)?.album
        }
        // Only a confirmed removal rules out a search hit. Deezer can still open an album without a barcode.
        val found = listOfNotNull(preferred) + ranked.filter { codes.getOrDefault(it.optLong("id"), "") != null }
        return found.firstNotNullOfOrNull { it.optString("link").linkTo(MusicService.DEEZER) }
    }

    /**
     * What [isIt] says is the song, of what Deezer [found]. When none is as long, also the song on the link's live album that
     * Deezer doesn't say is live.
     */
    private fun thoseOnDeezer(
        metadata: MusicMetadata, found: List<JSONObject>, isIt: (MusicMetadata) -> Boolean
    ): List<JSONObject> {
        val those = found.filter { isIt(readOnDeezer(it)) }
        if (those.any { asLong(metadata, it, ::durationMs) }) return those
        return those + found.filter { onItsUnmarkedAlbum(metadata, readOnDeezer(it)) }
    }

    /** What's asked for by the name Deezer has for its album, and which of what it found may be that, see [asTheStoreHasIt]. */
    private fun asDeezerHasIt(metadata: MusicMetadata, found: List<JSONObject>): Pair<MusicMetadata, List<JSONObject>> =
        asTheStoreHasIt(metadata, found, ::readOnDeezer)

    /** What Deezer says of a song, an album or an artist its search found. */
    private fun readOnDeezer(result: JSONObject): MusicMetadata {
        val name = MetadataParsers.deezerTitle(result).ifEmpty { result.textAt("name") }
        return MusicMetadata(name, result.optJSONObject("artist")?.optString("name") ?: name,
            album = result.optJSONObject("album")?.nonBlankString("title"), lengthMs = durationMs(result))
    }

    /** An album link must name the same edition and lead artist, and one release must fit those credits. */
    private suspend fun findOnPresto(metadata: MusicMetadata): String? {
        val title = SongNames.normalize(metadata.title)
        val artists = Presto.albumArtists(metadata.artist) ?: return null
        if (title.isEmpty()) return null
        val results = apis.prestoAlbums(searchQuery(metadata)) ?: return null
        // A row without its title or credits can't be ruled out as another release of the same album.
        if (results.any { it.nonBlankString("title") == null || it.nonBlankString("artists") == null }) return null
        val matches = results.filter { result ->
            SongNames.normalize(result.nonBlankString("title").orEmpty()) == title &&
                Presto.matchesAlbumArtists(artists, result.nonBlankString("artists").orEmpty())
        }
        // Keep a missing code in the list. The row can still be a different release from a row with a code.
        val codes = matches.map { result ->
            result.optString("prestoCode").toLongOrNull()?.takeIf { it > 0 }
        }
        return codes.distinct().singleOrNull()?.let { Presto.albumUrl(it.toString()) }
    }

    /**
     * The first of [named], what a search found under the song's name, that's as long as the song,
     * when its length is known, as the same name is often on an edit or another mix of it; or else
     * the first.
     */
    private fun <T> asLongAs(metadata: MusicMetadata, named: List<T>, lengthMs: (T) -> Long?): T? = asLongFirst(metadata, named, lengthMs).firstOrNull()

    /** [named] with those as long as the song first, when its length is known, each in the order found. */
    private fun <T> asLongFirst(metadata: MusicMetadata, named: List<T>, lengthMs: (T) -> Long?): List<T> {
        val (asLong, others) = named.partition { asLong(metadata, it, lengthMs) }
        return asLong + others
    }

    /** Whether [found] is as long as the song, when its length is known; any is, when it isn't. */
    private fun <T> asLong(metadata: MusicMetadata, found: T, lengthMs: (T) -> Long?): Boolean {
        val wanted = metadata.linkLengthMs ?: return true
        return lengthMs(found)?.let { kotlin.math.abs(it - wanted) <= SAME_LENGTH_MS } == true
    }

    /**
     * What Deezer finds for a song or an album. With all of a duet's artists it can list only covers of it, as for "Die With
     * A Smile" by Lady Gaga and Bruno Mars, so when it's none of those, a song is searched for by the first artist. That finds an
     * orchestra's recordings with another conductor too, so only one as long as the link, and by nobody it doesn't name, counts.
     * Only what [canBe] it does.
     */
    private suspend fun searchDeezerByName(metadata: MusicMetadata, canBe: (JSONObject) -> Boolean = { true }): List<JSONObject> {
        fun there(found: List<JSONObject>): Boolean {
            val (song, offered) = asDeezerHasIt(metadata, found.filter(canBe))
            return thoseOnDeezer(song, offered) { matchesSong(song, it) }.isNotEmpty()
        }
        val found = searchDeezer(metadata)
        val length = metadata.linkLengthMs?.takeIf { metadata.type == ItemType.TRACK } ?: return found
        val lead = SongNames.leadArtist(metadata.artist).takeIf { !there(found) } ?: return found
        val own = SongNames.artists(metadata.artist)
        val byLead = searchDeezer(metadata.copy(artist = lead)).filter {
            sameRecordingLength(durationMs(it), length) && own.containsAll(SongNames.artists(readOnDeezer(it).artist))
        }
        return byLead.takeIf(::there) ?: found
    }

    private suspend fun searchDeezer(metadata: MusicMetadata): List<JSONObject> {
        val path = when (metadata.type) {
            ItemType.TRACK -> "search/track"
            ItemType.ALBUM -> "search/album"
            else -> "search/artist"
        }
        return searchDeezer(path, searchQuery(metadata))
    }

    private suspend fun searchDeezer(path: String, query: String): List<JSONObject> =
        deezer(path, mapOf("q" to query, "limit" to "10")).optJSONArray("data")?.objects().orEmpty()

    /** What Deezer's API answers at [path]. */
    private suspend fun deezer(path: String, params: Map<String, String> = emptyMap()): JSONObject {
        val url = "https://api.deezer.com/$path".toHttpUrl().newBuilder()
            .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
            .build()
        val answer = fetchJson(url.toString())
        // Deezer answers trouble with an error, not with no results. A search's error fails the lookup. For one of a few
        // albums or songs, see [firstFound]: over its quota or busy (4, 700) fails the lookup, no such thing (800), as an
        // album taken down, is none for that one, and any other, as a bad request (500), passes that one over.
        if (answer.has("error")) throw DeezerError(answer.optJSONObject("error")?.optInt("code"))
        return answer
    }

    /** Deezer answered its error [code] instead: busy, as over its quota (4, 700), no such thing (800), as an album taken down, or another. */
    private class DeezerError(val code: Int?) : IOException("Deezer answered $code") {
        val busy get() = code in DEEZER_BUSY
    }

    /**
     * A song's album cover found by its name, for songs that come without one (Now Playing) or with
     * a video frame instead (YouTube). A cover doesn't need the exact recording, so "Song (2003
     * Remaster)" by "The Band" is close enough to "Song" by "Band". Null when no song is close,
     * offline, or slower than [timeoutMs].
     */
    suspend fun cover(metadata: MusicMetadata, timeoutMs: Long = TIMEOUT_MS): String? = coverOf(metadata, timeoutMs).also { cache?.save() }

    /**
     * Covers for a playlist's [tracks] that came without one, a few at a time; [onFound] hears each
     * one's index and cover as it's found.
     */
    suspend fun covers(tracks: List<MusicMetadata>, onFound: (Int, String) -> Unit) {
        val lookups = Semaphore(QUEUE_LOOKUPS_AT_ONCE)
        try {
            coroutineScope {
                tracks.forEachIndexed { index, track ->
                    async { lookups.withPermit { coverOf(track, TIMEOUT_MS) }?.let { onFound(index, it) } }
                }
            }
        } finally {
            // Stopped partway, e.g. for another playlist, what was found is still kept.
            cache?.save()
        }
    }

    private suspend fun coverOf(metadata: MusicMetadata, timeoutMs: Long): String? = (remembered(cacheKey("cover", null, metadata)) {
        withTimeoutOrNull(timeoutMs) {
            answeredOr(null) {
                // A Spotify song's own cover is known by its link, with no guessing by name. When Spotify
                // doesn't answer, e.g. it's busy with the rest of the playlist, the name still finds it.
                val own = if (metadata.url?.startsWith(SPOTIFY_TRACK_URL) == true) {
                    answeredOr(null) { spotifyCover(metadata.url) }
                } else {
                    null
                }
                // Apple has some Deezer doesn't, e.g. The Blue Hearts'.
                own ?: deezerCover(metadata) ?: itunesCover(metadata)
            }
        }?.let { Looked(Match.Found(it)) } ?: Looked(Match.Failed)
    }.match as? Match.Found)?.url

    private suspend fun spotifyCover(url: String): String? {
        val oEmbed = "https://open.spotify.com/oembed".toHttpUrl().newBuilder().addQueryParameter("url", url).build()
        return fetchJson(oEmbed.toString()).textAt("thumbnail_url").ifBlank { null }
    }

    /** Deezer's cover for the song, under any of its names. */
    private suspend fun deezerCover(metadata: MusicMetadata): String? =
        SongNames.titleNames(metadata.title).firstNotNullOfOrNull { title -> deezerCoverNamed(metadata.copy(title = title)) }

    /** Apple's cover for the song, under any of its names, as large as it makes them. */
    private suspend fun itunesCover(metadata: MusicMetadata): String? =
        SongNames.titleNames(metadata.title).firstNotNullOfOrNull { title -> itunesCoverNamed(metadata.copy(title = title)) }

    private suspend fun itunesCoverNamed(metadata: MusicMetadata): String? {
        val title = SongNames.normalize(SongNames.withoutEditionTag(metadata.title))
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", searchQuery(metadata.copy(title = SongNames.withoutEditionTag(metadata.title), type = ItemType.TRACK)))
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "10")
            .apply { if (country.length == 2) addQueryParameter("country", country) }
            .build()
        return fetchJson(url.toString()).optJSONArray("results")?.objects()?.firstOrNull { result ->
            val name = SongNames.normalize(SongNames.withoutEditionTag(result.optString("trackName")))
            title.isNotEmpty() && name.startsWith(title) && sameArtist(metadata, result.optString("artistName"))
        }?.let { it.textAt("artworkUrl100").ifBlank { null }?.replace("100x100bb", "600x600bb") }
    }

    private suspend fun deezerCoverNamed(metadata: MusicMetadata): String? {
        val title = SongNames.normalize(SongNames.withoutEditionTag(metadata.title))
        // Searched for without its edition tag too: Deezer finds nothing for "Song (2018 Remix) (2024
        // Remaster)", though it has "Song (2018 Remix)", whose cover is the same.
        val searched = metadata.copy(title = SongNames.withoutEditionTag(metadata.title), type = ItemType.TRACK)
        return searchDeezer(searched).firstOrNull { result ->
            val name = SongNames.normalize(SongNames.withoutEditionTag(MetadataParsers.deezerTitle(result)))
            // "Song" by "A, B" is credited to just "A" on Deezer, so any one of the names will do. Being
            // inside a longer name won't: Adele Harley isn't Adele, and has a Hello of their own.
            title.isNotEmpty() && name.startsWith(title) && sameArtist(metadata, result.optJSONObject("artist")?.optString("name").orEmpty())
        }?.optJSONObject("album")?.let { it.textAt("cover_big").ifBlank { null } }
    }

    /**
     * TIDAL's search answers only a signed-in user, but anyone can look up a recording there by its ISRC
     * and an album by its barcode, which Deezer's search gives. TIDAL's catalogue is the labels' own, so
     * what it has under them is the item itself. Not on Deezer, or under another code, it may still be on
     * TIDAL, so none found is searched for there, see [partlyKnown].
     */
    private suspend fun findOnTidal(metadata: MusicMetadata, apple: MusicLink?): String? = when (metadata.type) {
        ItemType.TRACK -> findSongOnTidal(metadata)
        ItemType.ALBUM -> findAlbumOnTidal(metadata, apple)
        else -> findArtistOnTidal(metadata)
    }

    /** A Deezer track names its own recording and artist. Only a missing copy needs a search for other releases. */
    private suspend fun findSongOnTidal(metadata: MusicMetadata): String? {
        val lastCall = lookupTime.markNow() + (timeoutMs - timeoutMs / LAST_CALL_PARTS).milliseconds
        val lead = metadata.isrc?.let { SongNames.withoutGuests(metadata.artist) }
        val own = metadata.isrc?.let { isrc ->
            tried {
                val direct = byWholeCredit(copiesOnTidal(metadata, isrc), lead, ::tidalSongArtist)
                mostPlayed(direct).firstOrNull { asLong(metadata, it, ::durationMs) }
            }
        }
        val found = own?.getOrNull() ?: tidalSongByName(metadata, lead, lastCall, own?.exceptionOrNull())
        return found?.let { "https://tidal.com/browse/track/${it.optLong("id")}" }
    }

    private fun tidalSongArtist(copy: JSONObject) = ServiceApis.tidalTrack(copy)?.artist.orEmpty()

    private fun readOnTidal(copy: JSONObject) = MusicMetadata(ServiceApis.tidalTrack(copy)?.title.orEmpty(), tidalSongArtist(copy), lengthMs = durationMs(copy))

    /**
     * The most played copy of the song's edition as long as the link. A song is on its own album and on compilations,
     * each perhaps under a code of its own. Deezer may list a compilation first, as it does for some songs asked from
     * Argentina, so the codes from the search are asked at once. See [copiesUnder] for how long each is waited for.
     */
    private suspend fun tidalSongByName(metadata: MusicMetadata, lead: String?, lastCall: TimeMark, failed: Throwable?): JSONObject? {
        fun asLong(copy: JSONObject) = asLong(metadata, copy, ::durationMs)
        val deezer = deezerByName(metadata, lead) { asLong(it) && it.code("isrc") != null }
        fun codes(found: List<JSONObject>) = asLongFirst(metadata, found, ::durationMs).mapNotNull { it.code("isrc") }
            .filterNot { it == metadata.isrc }.distinct().take(TIDAL_CODES)
        // Deezer's evidence that the credit is one name holds on TIDAL too. Else a copy by all of it under one code rules out
        // one by a part of it under another.
        fun kept(answers: List<Result<List<JSONObject>?>>) = answers.flatMap { it.getOrNull().orEmpty() }.let { copies ->
            byWholeCredit(copies, deezer.whole ?: wholeCredit(metadata, copies.filter(::asLong).map(::tidalSongArtist)), ::tidalSongArtist)
        }
        val codes = codes(deezer.named)
        val first = copiesUnder(codes, lastCall) { isrc -> copiesOnTidal(deezer.song, isrc) }
        // TIDAL may have no copy as long as the link under the codes of those by all of the credit, and the song under
        // another's, as Deezer credits a copy to a part of it: those are asked then, and the pick is from both.
        val answers = if (kept(first).any(::asLong)) first
        else first + copiesUnder(codes(deezer.others) - codes.toSet(), lastCall) { isrc -> copiesOnTidal(deezer.song, isrc) }
        val copies = kept(answers).filter { metadata.isrc == null || asLong(it) }
        // None found after one failed is no answer, not "not there", as the one that failed may have been it.
        if (copies.isEmpty()) (failed ?: answers.firstNotNullOfOrNull { it.exceptionOrNull() })?.let { throw it }
        // Another concert's copy can be more played: the code of the one on the link's album tells them apart.
        val far = farFromItsAlbum<JSONObject>(metadata) { readOnDeezer(it).album }
        val onDeezer = deezer.named.groupBy({ it.code("isrc")?.lowercase() }, far)
        // The code says which take it is, so any album has it.
        val ordered = nearestConcertFirst(deezer.song, mostPlayed(copies)) { readOnTidal(it) }
        val nearest = nearestFirst(ordered) { onDeezer[it.code("isrc")?.lowercase()]?.min() ?: ELSEWHERE }
        return asLongAs(metadata, nearest, ::durationMs)
    }

    /**
     * Wait for the first match, then allow other copies until [lastCall] to improve on it. TIDAL also
     * limits that wait to half the lookup time. Preserve service order even if the pages arrive out of order.
     */
    private suspend fun <T> copiesUnder(
        codes: List<String>, lastCall: TimeMark, waitMs: Long = timeoutMs / 2, find: suspend (String) -> List<T>
    ): List<Result<List<T>?>> =
        coroutineScope {
            val firstFound = CompletableDeferred<Unit>()
            val asks = codes.associateWith { code ->
                async { tried { find(code) }.also { if (!it.getOrNull().isNullOrEmpty()) firstFound.complete(Unit) } }
            }
            val cutOff = launch {
                firstFound.await()
                delay(minOf(waitMs.milliseconds, -lastCall.elapsedNow()))
                asks.values.forEach { it.cancel() }
            }
            asks.map { (code, ask) ->
                // Joining doesn't throw for an ask that was cut off, only when the whole lookup is.
                ask.join()
                if (ask.isCancelled) Result.failure(InterruptedIOException("Late answer for $code")) else ask.await()
            }.also { cutOff.cancel() }
        }

    private fun hasTidalId(item: JSONObject) = (item.optString("id").toLongOrNull() ?: 0L) > 0

    /** TIDAL's copies of the recording [isrc] that are the song by its name and artist. The code says which take it is, so any album has it. */
    private suspend fun copiesOnTidal(metadata: MusicMetadata, isrc: String): List<JSONObject> =
        apis.tidalTracksByIsrc(isrc).filter { item ->
            // Only the requested recording can inherit the edition Deezer gave for that code.
            val checkCode = metadata.isrc != null || metadata.explicit != null
            val sameCode = !checkCode || (item.code("isrc") ?: isrc).equals(isrc, ignoreCase = true)
            hasTidalId(item) && sameCode && editionRank(metadata, item) < RANK_IF_NONE_FAILED && ServiceApis.tidalTrack(item)?.let { copy ->
                val length = durationMs(item)
                matchesOn(metadata, copy.title, "", copy.artist, length) || matchesAcoustic(metadata, copy.title, "", copy.artist, length) ||
                    matchesLive(metadata, copy.title, "", copy.artist, length, oneConcert = true)
            } == true
        }

    /**
     * Deezer's songs or albums by the link's name and artist: [named], as [byWholeCredit] has them, with the evidence of
     * those that open; [others], those it ruled out; and [whole], the credit as one name, where Deezer says it is. [song] is
     * what's asked for, see [asDeezerHasIt].
     */
    private class DeezerFound(val song: MusicMetadata, val search: List<JSONObject>, val named: List<JSONObject>, val others: List<JSONObject>, val whole: String?)

    private suspend fun deezerByName(metadata: MusicMetadata, lead: String?, opens: (JSONObject) -> Boolean): DeezerFound {
        fun artist(result: JSONObject) = result.optJSONObject("artist")?.optString("name").orEmpty()
        // A solo listing can still supply the band's code. Only TIDAL can confirm it belongs to the band.
        val parts = SongNames.bandName(metadata.artist)?.let { SongNames.narrowName(it).split('/', '&').map { part -> SongNames.wholeArtist(part.trim()) } }.orEmpty()
        fun ofTheEdition(result: JSONObject): Boolean {
            val explicit = result.opt("explicit_lyrics") as? Boolean
            return metadata.type != ItemType.TRACK || explicit == null || metadata.explicit == null || explicit == metadata.explicit
        }
        val search = searchDeezerByName(metadata, ::ofTheEdition)
        val (song, there) = asDeezerHasIt(metadata, search.filter(::ofTheEdition))
        val found = thoseOnDeezer(song, there) { found ->
            matchesSong(song, found) ||
                SongNames.wholeArtist(found.artist) in parts && titledOn(song, found.title, found.album.orEmpty(), found.artist)
        }
        val whole = lead ?: wholeCredit(metadata, found.filter(opens).map(::artist))
        val named = byWholeCredit(found, whole, opens, ::artist)
        return DeezerFound(song, search, named, found.filterNot(named::contains), whole)
    }

    /**
     * The album by the link's own barcode, as a Deezer album's, which is the edition itself, with no search. Else, or when
     * TIDAL has nothing, fails or has only the other edition under it, by the name, see [tidalAlbumByName]: a reissue
     * may still be there. The other edition under the link's own barcode opens over the name's; the link's barcode
     * failing counts as one more lookup that failed, so the name's other edition doesn't open after it.
     */
    private suspend fun findAlbumOnTidal(metadata: MusicMetadata, apple: MusicLink?): String? {
        val own = metadata.upc?.let { upc ->
            tried { ofEdition(metadata, byWholeCredit(albumsOnTidal(metadata, upc), SongNames.withoutGuests(metadata.artist), ::tidalArtists)) }
        }
        val ownFound = own?.getOrNull()
        val found = ownFound?.takeIf { editionRank(metadata, it) < RANK_IF_NONE_FAILED }
            ?: tidalAlbumByName(metadata, own?.exceptionOrNull(), apple)?.takeIf { ownFound == null || editionRank(metadata, it) < RANK_IF_NONE_FAILED }
            ?: ownFound
        return found?.let { "https://tidal.com/browse/album/${it.optLong("id")}" }
    }

    /**
     * The album by the barcode of the first of Deezer's albums by the name that TIDAL has, see [tidalCandidates]: an
     * explicit and a clean edition go by one name, and Deezer lists DAMN.'s explicit one first, which opened for its
     * clean link. TIDAL says which edition it has too, see [editionRank], but only among albums of one shape next to each
     * other: a single of the album's name, or its deluxe edition, is another release, even of the link's edition.
     * [failed] is a lookup that failed before, as of the link's own barcode.
     *
     * Deezer's albums by all of the credit come first, when Deezer credits all of it as one name, and that evidence holds
     * for TIDAL's albums too; else TIDAL's own do, see [byWholeCredit]. TIDAL may have nothing under the barcodes of those,
     * and the album under another's, as Deezer credits an album to a part of it: those are asked then. Two of Deezer's
     * albums may have one barcode: TIDAL is asked for it once.
     */
    private suspend fun tidalAlbumByName(metadata: MusicMetadata, failed: Throwable?, apple: MusicLink?): JSONObject? {
        val deezer = deezerByName(metadata, metadata.upc?.let { SongNames.withoutGuests(metadata.artist) }) { true }
        // The last album can answer first. Share its lookup, so the first album still competes at its own rank.
        val asked = ConcurrentHashMap<String, Deferred<JSONObject?>>()
        suspend fun edition(upc: String, wanted: MusicMetadata): JSONObject? {
            val found = albumsOnTidal(wanted, upc)
            val whole = deezer.whole ?: wholeCredit(metadata, found.map(::tidalArtists))
            return ofEdition(metadata, byWholeCredit(found, whole, ::tidalArtists))
        }
        // firstFound handles each failure. Start the request outside the map's lock, with its candidate's lifetime.
        suspend fun under(upc: String, wanted: MusicMetadata = metadata) = supervisorScope {
            asked.computeIfAbsent(upc) { async(start = CoroutineStart.LAZY) { edition(upc, wanted) } }.await()
        }
        suspend fun onTidal(albums: List<JSONObject>): JSONObject? {
            val candidates = tidalCandidates(albums, metadata)
            val codes = mutableMapOf<Long, String?>()
            val preferred = appleEdition(apple, metadata, candidates, deezer.search, codes)
            if (preferred != null) {
                val wanted = if (preferred.album in candidates) metadata else metadata.copy(title = preferred.album.getString("title"))
                val release = under(preferred.upc, wanted)
                if (release != null && editionRank(metadata, release) == 0) return release
            }
            return firstFound(candidates, ::albumShape, { editionRank(metadata, it) }, failed) { album ->
                val id = album.optLong("id")
                val upc = if (id in codes) codes[id] else barcode(id)
                upc?.takeIf(String::isNotEmpty)?.let { under(it) }
            }
        }
        return onTidal(deezer.named) ?: onTidal(deezer.others)
    }

    // An album without a code gives "". A null in the codes map means Deezer says the album itself is gone.
    private suspend fun barcode(id: Long): String = deezer("album/$id").code("upc").orEmpty()

    private class AppleRelease(val album: JSONObject, val upc: String)

    private fun deluxeAlbums(metadata: MusicMetadata, search: List<JSONObject>): List<JSONObject> {
        if (metadata.tracks.isEmpty()) return emptyList()
        val titles = setOf("${metadata.title} (Deluxe)", "${metadata.title} (Deluxe Edition)")
        return search.filter {
            it.optString("title") in titles && it.optJSONObject("artist")?.optString("name") == metadata.artist &&
                it.optString("link").linkTo(MusicService.DEEZER) != null
        }
    }

    private fun tiedReleases(metadata: MusicMetadata, rows: List<JSONObject>, search: List<JSONObject>): List<JSONObject> {
        val first = rows.firstOrNull() ?: return emptyList()
        val kind = first.nonBlankString("record_type") ?: return emptyList()
        val tied = (rows + deluxeAlbums(metadata, search)).take(TIDAL_CODES).filter {
            it.opt("record_type") == kind && it.opt("explicit_lyrics") == metadata.explicit && it.optLong("id") > 0
        }
        return if (tied.firstOrNull() == first) tied else emptyList()
    }

    /**
     * A deluxe title outside the normal matches can win with proof, but never enters the fallback ranking.
     * Keep the same limit on how many releases to check and reuse their details for TIDAL.
     */
    private suspend fun appleEdition(
        apple: MusicLink?, metadata: MusicMetadata, rows: List<JSONObject>, search: List<JSONObject>, codes: MutableMap<Long, String?>
    ): AppleRelease? {
        if (apple == null || metadata.explicit == null) return null
        val tied = tiedReleases(metadata, rows, search)
        val ids = tied.map { it.optLong("id") }.distinct()
        if (ids.size < 2) return null
        val details = coroutineScope {
            ids.map { id -> async { id to tried { deezer("album/$id") }.getOrThrow() } }.awaitAll().toMap()
        }
        details.mapValuesTo(codes) { (_, album) -> album?.let { it.code("upc").orEmpty() } }
        val barcodes = codes.values.filterNotNull().distinct().filter(BARCODE::matches)
        if (barcodes.size < 2) return null
        val answers = coroutineScope {
            barcodes.map { upc -> async { upc to appleCollection(apple, upc) } }.awaitAll()
        }
        val tracks = metadata.tracks.map { it.title }
        if (tracks.isNotEmpty() && answers.all { sharedCollection(it.second, apple.id, tracks.size) }) {
            val (id, code) = details.mapNotNull { (id, album) ->
                if (album == null || !sameTracks(album, tracks)) return@mapNotNull null
                barcodes.firstOrNull { it == codes[id] }?.let { id to it }
            }.singleOrNull() ?: return null
            return AppleRelease(tied.first { it.optLong("id") == id }, code)
        }
        val collections = answers.map { (upc, results) -> upc to (singleCollection(results) ?: return null) }
        val (code) = collections.singleOrNull { it.second == apple.id } ?: return null
        return AppleRelease(tied.first { codes[it.optLong("id")] == code }, code)
    }

    private suspend fun appleCollection(apple: MusicLink, upc: String): JSONArray {
        val url = "https://itunes.apple.com/lookup".toHttpUrl().newBuilder()
            .addQueryParameter("upc", upc)
            .addQueryParameter("country", apple.region ?: "us")
            .build()
        return fetchJson(url.toString()).optJSONArray("results") ?: JSONArray()
    }

    // Each Misfits barcode returns the whole family, including the remaster. A partial list
    // could make the deluxe edition look like the standard one, so check both services' totals.
    private fun sharedCollection(results: JSONArray, id: String, count: Int): Boolean =
        results.length() > 1 && results.objects().any {
            it.opt("wrapperType") == "collection" && it.optString("collectionId") == id && it.opt("trackCount") == count
        }

    private fun sameTracks(album: JSONObject, tracks: List<String>): Boolean =
        album.opt("nb_tracks") == tracks.size && album.optJSONObject("tracks")?.optJSONArray("data").objects().map { it.opt("title") } == tracks

    private fun singleCollection(results: JSONArray): String? {
        if (results.length() != 1) return null
        val only = results.optJSONObject(0) ?: return null
        if (only.optString("wrapperType") != "collection") return null
        return only.optString("collectionId").takeIf(APPLE_COLLECTION_ID::matches)
    }

    /**
     * Which of Deezer's [albums] by the name are looked up on TIDAL, the likeliest first: Deezer's order, but those of the
     * link's kind first when it says it's a single or an EP; then the link's edition first among albums of one shape, when
     * it says which, see [editionFirst]. Services count and name one release apart, as Apple says DAMN. has 15 songs where
     * Deezer's has 14, and calls an EP without " - EP" in its name an album, so neither moves an album ahead.
     */
    private fun tidalCandidates(albums: List<JSONObject>, metadata: MusicMetadata) = rankedReleases(albums, metadata).take(TIDAL_CODES)

    private fun rankedReleases(albums: List<JSONObject>, metadata: MusicMetadata) =
        editionFirst(releaseKindFirst(albums, metadata), metadata.explicit)

    /** Apple names a single or an EP even when Deezer lists a full album of that name first. */
    private fun releaseKindFirst(albums: List<JSONObject>, metadata: MusicMetadata): List<JSONObject> {
        val kind = metadata.releaseType?.takeUnless(::albumLike)
        if (kind == null) return albums
        val (same, others) = albums.partition { it.optString("record_type") == kind }
        // Two singles can have different B-sides. An explicit one still cannot outrank a clean link's clean single.
        val explicit = metadata.explicit ?: return same + others
        return same.sortedBy { it.opt("explicit_lyrics") != explicit } + others
    }

    /**
     * Whether a kind of release, as Deezer names them, is an album's: an album, a compilation, or one it doesn't name. Apple
     * calls its compilations albums, so only a single and an EP stand apart.
     */
    private fun albumLike(type: String): Boolean = type != "single" && type != "ep"

    /** TIDAL's albums under the barcode [upc] that are the album by its name and artist, the most played first. */
    private suspend fun albumsOnTidal(metadata: MusicMetadata, upc: String): List<JSONObject> =
        mostPlayed(apis.tidalAlbumsByUpc(upc)).filter {
            hasTidalId(it) && sameBarcode(it, upc) && matches(metadata, it.optString("title"), tidalArtists(it))
        }

    /** TIDAL sometimes pads a UPC with a zero. If it gives a different code, popularity cannot make that the same release. */
    private fun sameBarcode(album: JSONObject, upc: String): Boolean {
        val code = album.opt("upc")
        // An integer also names an edition. Only a missing barcode leaves the other evidence to decide.
        val listed = if (code is Number) code.toString() else album.code("upc")
        if (listed == null) return true
        return listed.trimStart('0') == upc.trimStart('0')
    }

    /** Of TIDAL's [albums], the one of the link's edition first, then the most played. */
    private fun ofEdition(metadata: MusicMetadata, albums: List<JSONObject>): JSONObject? = albums.minByOrNull { editionRank(metadata, it) }

    /** Whom TIDAL credits [item] to, its artists in one credit. */
    private fun tidalArtists(item: JSONObject): String = item.optJSONArray("artists").objects().joinToString(", ") { it.optString("name") }

    /**
     * How sure TIDAL's [album] is the link's edition: 0 when TIDAL says it is, or the link doesn't say; 1 when TIDAL doesn't
     * say; 2 when TIDAL says it's the other one, which opens only when nothing better is found.
     */
    private fun editionRank(metadata: MusicMetadata, album: JSONObject): Int {
        val explicit = album.opt("explicit") as? Boolean
        return when {
            metadata.explicit == null || explicit == metadata.explicit -> 0
            explicit == null -> 1
            else -> RANK_IF_NONE_FAILED
        }
    }

    /**
     * Deezer's [albums] of the link's edition first, when it says which, explicit or clean, else as they are. Only among
     * albums of one shape, see [albumShape], listed next to each other, as an album's two editions are, so no other
     * release moves: a two-song single of the name that says it's the link's edition isn't the album, nor is a deluxe
     * edition listed after the album.
     */
    private fun editionFirst(albums: List<JSONObject>, explicit: Boolean?): List<JSONObject> {
        if (explicit == null) return albums
        val runs = mutableListOf<MutableList<JSONObject>>()
        for (album in albums) {
            val run = runs.lastOrNull()
            if (run != null && albumShape(run.last()) == albumShape(album)) run += album else runs += mutableListOf(album)
        }
        return runs.flatMap { run -> run.sortedBy { (it.opt("explicit_lyrics") as? Boolean) != explicit } }
    }

    /** A Deezer album's shape: the kind of release, as album or single, and how many songs, which two editions of one album share. */
    private fun albumShape(album: JSONObject): Pair<String, Int> = album.optString("record_type") to album.optInt("nb_tracks")

    /** How long Deezer or TIDAL says a song or album is: both give it in seconds. */
    private fun durationMs(item: JSONObject): Long = item.optLong("duration") * 1000

    /** The ISRC or barcode Deezer gives at [key], without the spaces around it, as TIDAL finds none with them. */
    private fun JSONObject.code(key: String): String? = nonBlankString(key)?.trim()

    /**
     * An artist by their songs on TIDAL. Deezer's searches say who first, see [deezerArtistIsrcs], and the first artist of
     * the name TIDAL credits on its most played copy of their song is them. With none found that way, as for an artist
     * Deezer doesn't list or one whose songs TIDAL credits to no one of the name, the link may still say who, see
     * [linkedArtistOnTidal]. When Deezer's artist search can't back its song search, failing or finding no one, the link
     * and the songs are asked at once, and the link says first when it names someone within [LINK_FIRST_PARTS] fifths
     * of the lookup's time; else the songs say, with TIDAL already asked, and the link only when they name no one. Deezer
     * failing is no answer only when the link doesn't settle it either. This is the first thing a try of [lookUp] does
     * for an artist on TIDAL, so the link's fifths count from the try's start, not from Deezer's answer: a slow Deezer
     * leaves the songs the rest of the lookup's time to say, not a window that outlasts it.
     */
    private suspend fun findArtistOnTidal(metadata: MusicMetadata): String? = coroutineScope {
        val linkFirstUntil = lookupTime.markNow() + (timeoutMs * LINK_FIRST_PARTS / LOOKUP_PARTS).milliseconds
        val link = metadata.url?.let(MusicLinks::linkFor)
        val deezer = tried { deezerArtistIsrcs(metadata, link) }
        val linked = async(start = CoroutineStart.LAZY) { tried { linkedArtistOnTidal(metadata, link) } }
        // One artist's songs: all of one shape and ranked alike, so the likeliest named on TIDAL wins.
        val sung = async(start = CoroutineStart.LAZY) {
            tried {
                firstFound(deezer.getOrThrow()?.isrcs.orEmpty().take(TIDAL_CODES), { Unit }, { 0 }, null) { isrc -> namedOnTidal(metadata, isrc).firstOrNull() }
            }
        }
        if (deezer.getOrNull()?.backed == false) {
            sung.start()
            withTimeoutOrNull(-linkFirstUntil.elapsedNow()) { linked.await() }?.getOrNull()?.let {
                sung.cancel()
                return@coroutineScope "https://tidal.com/browse/artist/$it"
            }
        }
        val onDeezer = sung.await()
        onDeezer.getOrNull()?.let { linked.cancel() }
        val found = onDeezer.getOrNull() ?: linked.await().getOrThrow() ?: onDeezer.exceptionOrNull()?.let { throw it }
        found?.let { "https://tidal.com/browse/artist/$it" }
    }

    /** Codes of an artist's songs, [backed] when more than Deezer's song search alone says whose they are. */
    private class ArtistCodes(val isrcs: List<String>, val backed: Boolean)

    /**
     * Some of the artist's songs' ISRCs, by Deezer. A Deezer artist's link gives one by the link's own artist, with no
     * search by the name. Else Deezer's artist of the name is the one [likeliestArtist] takes, of those its artist search
     * lists, and the code is that artist's first song among those Deezer finds by the name, or else, as a name like "Can"
     * finds others' songs, their most played. The first song found of the name may be a far less known artist's, so it
     * alone doesn't say who. A song by one of the name the artist search doesn't list leaves that one's fans untold, so
     * neither search says who, and the link may, see [linkedArtistOnTidal]. With the artist search failing or finding no
     * one, the songs say who, as long as they're all by the same one, but not [ArtistCodes.backed]; with it failing and
     * them not all by one, it's no answer. None when Deezer names no one: whether it was backed then doesn't matter, as
     * there are no songs to race the link.
     */
    private suspend fun deezerArtistIsrcs(metadata: MusicMetadata, link: MusicLink?): ArtistCodes? {
        var backed = true
        val artistId = link?.takeIf(::isDeezerArtist)?.id ?: run {
            val (songs, listed) = coroutineScope {
                val listed = async { tried { searchDeezer(metadata).filter { matches(metadata, it.optString("name"), "") } } }
                searchDeezer("search/track", searchQuery(metadata)) to listed.await()
            }
            val sungBy = songArtists(metadata, songs)
            val artists = listed.getOrNull()
            backed = !artists.isNullOrEmpty()
            val candidates = when {
                artists.isNullOrEmpty() -> sungBy
                sungBy.all { sung -> artists.any { it.optLong("id") == sung.optLong("id") } } -> artists
                else -> emptyList()
            }
            val id = likeliestArtist(candidates, sungBy.firstOrNull()?.optLong("id"))?.optLong("id") ?: run {
                listed.exceptionOrNull()?.let { throw it }
                return null
            }
            songs.firstNotNullOfOrNull { song -> song.code("isrc")?.takeIf { song.optJSONObject("artist")?.optLong("id") == id } }
                ?.let { return ArtistCodes(listOf(it), backed) }
            id.toString()
        }
        val top = deezer("artist/$artistId/top", mapOf("limit" to "1")).optJSONArray("data")?.optJSONObject(0)
        return ArtistCodes(listOfNotNull(if (top == null) albumSongIsrc(artistId) else deezer("track/${top.optLong("id")}").code("isrc")), backed)
    }

    /**
     * The TIDAL artist whose page elsewhere [link] is, as MusicBrainz knows them, for one Deezer doesn't settle, as Love,
     * Arthur Lee's band, whom Deezer's search never lists: the one artist of the name TIDAL credits on each of the first
     * recordings MusicBrainz credits to them alone that TIDAL has. Two of the name on them all, as on a song by two
     * Loves, is none, so TIDAL's search opens. None without a link; MusicBrainz or TIDAL not answering is no answer, so
     * the artist is looked for again next time.
     */
    private suspend fun linkedArtistOnTidal(metadata: MusicMetadata, link: MusicLink?): Long? {
        link ?: return null
        val isrcs = linkedArtistIsrcs(link) { matches(metadata, it, "") } ?: throw IOException("MusicBrainz didn't answer")
        val answers = coroutineScope { isrcs.take(TIDAL_CODES).map { isrc -> async { tried { namedOnTidal(metadata, isrc) } } }.awaitAll() }
        val named = answers.mapNotNull { answer -> answer.getOrNull()?.takeIf { it.isNotEmpty() }?.toSet() }
        if (named.isEmpty()) answers.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        return named.reduceOrNull { both, next -> both intersect next }?.singleOrNull()
    }

    /** The ids of the artists of [metadata]'s name TIDAL credits on its copies of the recording [isrc], the most played copy's first. */
    private suspend fun namedOnTidal(metadata: MusicMetadata, isrc: String): List<Long> =
        mostPlayed(apis.tidalTracksByIsrc(isrc)).flatMap { item -> item.optJSONArray("artists").objects() }
            .filter { matches(metadata, it.optString("name"), "") }.map { it.optLong("id") }.distinct()

    /**
     * The first song of the first album Deezer lists for the artist, for one it lists no most played songs of, as the band Low
     * asked from Argentina (2026-11-30), though their albums were all there. An album's songs come with their ISRC.
     */
    private suspend fun albumSongIsrc(artistId: String): String? {
        val album = deezer("artist/$artistId/albums", mapOf("limit" to "1")).optJSONArray("data")?.optJSONObject(0) ?: return null
        return deezer("album/${album.optLong("id")}/tracks", mapOf("limit" to "1")).optJSONArray("data")?.optJSONObject(0)?.code("isrc")
    }

    /**
     * The artists of [metadata]'s name credited on Deezer's [songs], each once, in the order found. Their fans are untold
     * there, so [likeliestArtist] takes one of them only when they're all the same artist.
     */
    private fun songArtists(metadata: MusicMetadata, songs: List<JSONObject>): List<JSONObject> =
        songs.mapNotNull { it.optJSONObject("artist") }.filter { matches(metadata, it.optString("name"), "") }.distinctBy { it.optLong("id") }

    /**
     * The one of Deezer's [artists] of a name to take: the only one, or the one with at least [FANS_AHEAD] times the fans
     * of each other, as Deezer doesn't list the likeliest first, as two Lows. A link to the far less known one is far
     * rarer, though it then opens the famous one. Closer, it's the one with the most fans only when the first song of the
     * name Deezer finds is theirs too, by the artist [sung]: two signs agreeing, as for Live, who had 52 times the fans
     * of Liv.E, whose name reads the same, on 2026-12-06. Else, or with anyone's fans untold, it's none. The fans are
     * read as a Double, as the extension reads them, so a count Deezer might send as 1.5 isn't cut to 1 here.
     */
    private fun likeliestArtist(artists: List<JSONObject>, sung: Long?): JSONObject? {
        if (artists.size < 2) return artists.firstOrNull()
        val ranked = artists.map { artist -> artist to ((artist.opt("nb_fan") as? Number)?.toDouble() ?: return null) }.sortedByDescending { it.second }
        val (most, next) = ranked
        val ahead = most.second >= FANS_AHEAD * next.second || most.first.optLong("id") == sung
        return most.first.takeIf { most.second > next.second && ahead }
    }

    /**
     * What [find] finds for the first of [candidates] it finds anything for, the likeliest first. They're all asked
     * at once, so the lookup takes as long as the slowest, not as all of them, but the likeliest found still wins
     * over one that answered sooner. One that fails, as TIDAL failing for one code, is passed over for the next;
     * but then none found is no answer, as the one that failed may have been it. Deezer without the thing asked,
     * as an album taken down, is none for that one; Deezer busy fails the rest, as it would fail them too.
     * The first one found sets the [shape] looked at: a later one of that shape, wherever it's listed, wins over it when
     * [rank] puts it lower, as the link's edition over the other one; of those it puts alike, the likeliest. One of another
     * shape after it isn't waited for. One at [RANK_IF_NONE_FAILED] is taken only when none waited for failed, nor
     * [failed] before them all, as that may have been the better one.
     */
    private suspend fun <T, R : Any> firstFound(
        candidates: List<T>, shape: (T) -> Any, rank: (R) -> Int, failed: Throwable?, find: suspend (T) -> R?
    ): R? = coroutineScope {
        val tries = candidates.map { candidate -> async { tried { find(candidate) } } }
        val finds = Finds(candidates.map(shape), rank).apply { failure = failed }
        try {
            for ((index, tried) in tries.withIndex()) {
                if (finds.passesOver(index)) continue
                val answer = tried.await()
                val error = answer.exceptionOrNull()
                if (error is DeezerError && error.busy) throw error
                finds.add(index, answer)
                finds.settled(index + 1)?.let { return@coroutineScope it }
            }
            finds.failure?.let { throw it }
            null
        } finally {
            // What's still asked is no longer needed.
            tries.forEach { it.cancel() }
        }
    }

    /** What [firstFound] has so far: the first failure, and the best found, of the [shapes] of the first found, by its [rank]. */
    private class Finds<R : Any>(private val shapes: List<Any>, private val rank: (R) -> Int) {
        var failure: Throwable? = null
        private var best: IndexedValue<R>? = null

        /** Whether the one at [index] is of another shape than the one found, so it isn't waited for. */
        fun passesOver(index: Int): Boolean = best?.let { shapes[it.index] != shapes[index] } == true

        fun add(index: Int, answer: Result<R?>) {
            failure = failure ?: answer.exceptionOrNull()
            val found = answer.getOrNull()?.let { IndexedValue(index, it) } ?: return
            if (best?.let { rank(found.value) < rank(it.value) } != false) best = found
        }

        /** The best, once it's what [rank] puts first or none of its shape is left from [next] on; else none yet. It fails when one that failed may have been better. */
        fun settled(next: Int): R? {
            val chosen = best ?: return null
            if (rank(chosen.value) > 0 && shapes[chosen.index] in shapes.drop(next)) return null
            failure?.takeIf { rank(chosen.value) >= RANK_IF_NONE_FAILED }?.let { throw it }
            return chosen.value
        }
    }

    /** What [find] found, or none when Deezer hasn't got what it asked, or what failed it. */
    private suspend fun <R> tried(find: suspend () -> R?): Result<R?> = try {
        Result.success(find())
    } catch (e: IOException) {
        if (e is DeezerError && e.code == DEEZER_NO_DATA) Result.success(null) else Result.failure(e)
    } catch (e: JSONException) {
        Result.failure(e)
    }

    /** [items] with TIDAL's most played first: a song is on its own album and on compilations, and its album's is played most. */
    private fun mostPlayed(items: List<JSONObject>): List<JSONObject> = items.sortedByDescending { it.optInt("popularity") }

    /**
     * Spotify's search needs an account, but ListenBrainz knows which Spotify songs go by a name, and
     * each song's own page says its name, artist and length, so the one that's this song is picked
     * from the first few. Only songs: ListenBrainz knows no albums or artists, see [canMatchExactly].
     */
    private suspend fun findOnSpotify(metadata: MusicMetadata, lastCall: TimeMark, queued: Boolean): Answer = supervisorScope {
        val pages = async { spotifyPages(metadata, lastCall) }
        // On a slow list the album lookup can run out of time. Ask MusicBrainz for the artist while
        // ListenBrainz is still busy. Only ask Spotify for the artist's songs if we need them.
        val artist = async(start = CoroutineStart.LAZY) { tried { spotifyArtistId(metadata.artist) } }
        try {
            if (queued && withTimeoutOrNull(SPOTIFY_HEAD_START_MS) { pages.join() } == null) artist.start()
            // A failed list must not hide an earlier rate limit. A direct song still wins,
            // and we never wait for an unfinished artist request just to check for a limit.
            pages.join()
            if (pages.isCancelled && artist.isCompleted) {
                artist.await().exceptionOrNull()?.takeIf(::rateLimited)?.let { throw it }
            }
            spotifyAnswer(metadata, lastCall, pages.await(), artist)
        } finally {
            artist.cancel()
        }
    }

    private suspend fun spotifyAnswer(
        metadata: MusicMetadata, lastCall: TimeMark, pages: SpotifyPages, artist: Deferred<Result<String?>>
    ): Answer {
        fun named(found: List<MusicMetadata>): List<MusicMetadata> {
            val (song, there) = asTheStoreHasIt(metadata, found) { it }
            return byWholeCredit(metadata, there.filter { matchesSong(song, it) }, opens = { asLong(metadata, it) { one -> one.lengthMs } && it.url != null }) { it.artist }
        }
        // ListenBrainz learns of a song a while after it's out; a new one is among its artist's most played.
        val found = named(pages.songs).ifEmpty {
            pages.failure?.takeIf(::rateLimited)?.let { throw it }
            named(artistsSongs(artist.await().getOrThrow()))
        }
        val close = found.filter { asLong(metadata, it) { song -> song.lengthMs } }
        val url = pages.preferred(close.ifEmpty { found })
        if (url != null) return pages.answer(url)
        pages.failure?.let { throw it }
        val collaboration = spotifyCollaboration(metadata, lastCall)
        if (collaboration?.url != null) return collaboration
        return Answer(spotifyAlbumTrack(metadata))
    }

    /** An album can have the same song twice, as a live take, a clean edit or a bonus track. Require one playable copy. */
    private suspend fun spotifyAlbumTrack(song: MusicMetadata): String? {
        val id = spotifyAlbum(song) ?: return null
        return apis.spotifyAlbumSongs(id).filter { track ->
            track.explicit == song.explicit && track.artist == song.artist &&
                titledOn(song, track.title, "", track.artist) && asLong(song, track) { it.lengthMs }
        }.mapNotNull { it.url?.let(MusicLinks::linkFor)?.url }.distinct().singleOrNull()
    }

    private class SpotifyPages(tracks: List<MetadataParsers.SpotifyTrack>, val failure: Throwable?, private val matchedAudio: List<String?>) {
        val songs = tracks.map { it.song }
        private val video = tracks.associate { it.song.url to it.video }

        /** Keep the first eligible result unless Spotify confirms both a video and its audio alternative. */
        fun preferred(eligible: List<MusicMetadata>): String? {
            val first = eligible.firstOrNull()?.url
            if (video[first] != true) return first
            return eligible.mapNotNull { it.url }.firstOrNull { video[it] == false } ?: first
        }

        fun answer(url: String?) = Answer(url, lasting = failure == null, matchedAudio = url in matchedAudio)
    }

    private suspend fun spotifyPages(
        song: MusicMetadata, lastCall: TimeMark, accepts: (MusicMetadata) -> Boolean = { matchesSong(song, it) || onItsLiveAlbum(song, it) != null }
    ): SpotifyPages {
        val ids = apis.spotifyIds(song.title, song.artist).distinct().take(SPOTIFY_PAGES)
        val pages = copiesUnder(ids, lastCall, timeoutMs) { id ->
            listOfNotNull(apis.spotifySong(id)).filter { accepts(it.song) }
        }
        // Keep duration and whole-credit checks ahead of the preference for audio, and service order within each group.
        val tracks = pages.flatMap { it.getOrNull().orEmpty() }
        // An unknown kind can open in service order. Only confirmed audio can replace a saved link during an outage.
        val audio = tracks.filter { it.video == false && asLong(song, it.song) { track -> track.lengthMs } }.map { it.song.url }
        val failures = pages.mapNotNull { it.exceptionOrNull() }
        return SpotifyPages(tracks, failures.firstOrNull(::rateLimited) ?: failures.firstOrNull(), audio)
    }

    /** Deezer lists one artist on a playlist, even when two made the recording. Check the track before asking again. */
    private suspend fun spotifyCollaboration(song: MusicMetadata, lastCall: TimeMark): Answer? {
        val data = deezerTrackData(song) ?: return null
        val (other, role) = deezerSecondCredit(data, song.artist) ?: return null
        val full = "${song.artist}, $other"
        // A solo page cannot open this collaboration, so it must not start the cutoff for other pages.
        val pages = spotifyPages(song.copy(artist = full), lastCall) { matchesCollaboration(song, other, it) }
        // Only a second lead has the song on their artist page. Don't search every contributor's catalogue.
        val url = if (pages.songs.isNotEmpty()) pages.preferred(pages.songs) else if (role == "Main") {
            pages.failure?.takeIf(::rateLimited)?.let { throw it }
            artistsSongs(spotifyArtistId(other)).firstOrNull { matchesCollaboration(song, other, it) }?.url
        } else null
        if (url == null) pages.failure?.let { throw it }
        return pages.answer(url)
    }

    private suspend fun deezerTrackData(song: MusicMetadata): JSONObject? {
        val code = song.isrc ?: return null
        val length = song.linkLengthMs ?: return null
        val link = song.url?.let(MusicLinks::linkFor) ?: return null
        if (link.service != MusicService.DEEZER || link.type != ItemType.TRACK) return null
        val data = tried { deezer("track/${link.id}") }.getOrThrow() ?: return null
        if (data.optString("id") != link.id) return null
        val track = MetadataParsers.deezer(data, ItemType.TRACK) ?: return null
        if (!sameDeezerTrack(song, track, code, length)) return null
        return data
    }

    private fun sameDeezerTrack(song: MusicMetadata, track: MusicMetadata, code: String, length: Long): Boolean {
        if (track.isrc != code || track.lengthMs != length || track.explicit != song.explicit) return false
        return track.title == song.title && track.artist == song.artist
    }

    private fun deezerSecondCredit(data: JSONObject, artist: String): Pair<String, String>? {
        val credits = data.optJSONArray("contributors").objects()
            .filter { it.optString("role") in setOf("Main", "Featured") }
            .mapNotNull { person -> person.nonBlankString("name")?.let { it to person.optString("role") } }
            .distinctBy { it.first }
        if (credits.size != 2 || credits.first().first != artist) return null
        return credits.last()
    }

    private fun matchesCollaboration(song: MusicMetadata, other: String, track: MusicMetadata): Boolean =
        track.url != null && track.artist.split(',').map { it.trim() } == listOf(song.artist, other) &&
            titledOn(song, track.title, track.album.orEmpty(), track.artist) && asLong(song, track) { it.lengthMs }

    private suspend fun spotifyArtistId(credit: String): String? =
        SongNames.firstArtist(credit)?.let { spotifyArtist(it) }

    private suspend fun artistsSongs(id: String?): List<MusicMetadata> = id?.let { apis.spotifyArtistSongs(it) }.orEmpty()

    /**
     * Anyone can upload to SoundCloud under any name, so a song or album counts only when it's the
     * artist's own, or a verified account's, and an artist only when verified.
     */
    private suspend fun findOnSoundCloud(metadata: MusicMetadata): String? {
        val query = searchQuery(metadata)
        val tracks = metadata.type == ItemType.TRACK
        if (!tracks && metadata.type != ItemType.ALBUM) {
            return apis.soundCloudSearch("users", query).firstOrNull { result ->
                result.optBoolean("verified") && matches(metadata, result.optString("username"), "")
            }?.let(::soundCloudLink)
        }
        val rows = apis.soundCloudSearch(if (tracks) "tracks" else "albums", query).mapNotNull { soundCloudRow(metadata, it, tracks) }
        val (song, there) = asTheStoreHasIt(metadata, rows) { it }
        return byWholeCredit(metadata, there.filter { matchesSong(song, it) }, { true }) { it.artist }.firstOrNull()?.url
    }

    private fun soundCloudLink(result: JSONObject) = result.optString("permalink_url").linkTo(MusicService.SOUNDCLOUD)

    private fun soundCloudRow(metadata: MusicMetadata, result: JSONObject, tracks: Boolean): MusicMetadata? {
        // SoundCloud gives milliseconds. Older uploads can omit the duration.
        val duration = result.positiveLong("duration")
        if (tracks && duration != null && !asLong(metadata, result) { duration }) return null
        val user = result.optJSONObject("user") ?: return null
        val uploader = user.optString("username")
        if (!user.optBoolean("verified") && !sameArtist(metadata, uploader)) return null
        val song = if (tracks) ServiceApis.soundCloudTrack(result) ?: return null
        else MusicMetadata(result.optString("title"), uploader, ItemType.ALBUM)
        val url = soundCloudLink(result) ?: return null
        return song.copy(url = url, album = result.optJSONObject("publisher_metadata")?.nonBlankString("album_title"), lengthMs = duration)
    }

    /** Like SoundCloud, anyone can upload to Audiomack, so only the artist's own or a verified account's upload counts. */
    private suspend fun findOnAudiomack(metadata: MusicMetadata): String? {
        fun owned(uploader: JSONObject?) = uploader != null && (uploader.optString("verified") == "yes" || sameArtist(metadata, uploader.optString("name")))
        val kind = when (metadata.type) {
            ItemType.TRACK -> "songs"
            ItemType.ALBUM -> "albums"
            else -> "artists"
        }
        val rows = apis.audiomackSearch(kind, searchQuery(metadata)).filter { result ->
            if (metadata.type == ItemType.ARTIST) {
                result.optString("verified") == "yes" && matches(metadata, result.optString("name"), "")
            } else {
                // One that can't be played here is no use, e.g. kept from this country by its rights holder.
                matchesOn(metadata, result.optString("title"), result.nonBlankString("album").orEmpty(), result.optString("artist")) && owned(result.optJSONObject("uploader")) &&
                    !result.optBoolean("geo_restricted")
            }
        }
        val ordered = itsTakeFirst(metadata, closestFirst(metadata, rows) { it.optString("title") }) { it.nonBlankString("album") }
        val found = byWholeCredit(metadata, ordered, {
            it.nonBlankString("url_slug") != null && it.optJSONObject("uploader")?.nonBlankString("url_slug") != null
        }) { it.optString("artist") }.firstOrNull() ?: return null
        val slug = found.textAt("url_slug").ifBlank { return null }
        if (metadata.type == ItemType.ARTIST) return "https://audiomack.com/$slug"
        val owner = found.optJSONObject("uploader")?.textAt("url_slug").orEmpty().ifBlank { return null }
        return "https://audiomack.com/$owner/${if (metadata.type == ItemType.TRACK) "song" else "album"}/$slug"
    }

    /**
     * Qobuz's API needs an account, but its store's search page lists each song with its album:
     * enough for songs and albums. Its artists aren't told apart there, so they're left to the search.
     * It answers only a phone's browser: anything else, a desktop browser too, gets a 403.
     * A song's number can differ between its stores, and Qobuz's app shows only a loading page for one
     * the account can't play, so [QobuzNumbers] tries another. The US has its own; the rest share the
     * UK's, but Japan's store names songs in Japanese, so they'd never match, and Latin America's stores
     * and Portugal's list none.
     */
    private suspend fun findOnQobuz(metadata: MusicMetadata): String? =
        if (metadata.type != ItemType.TRACK && metadata.type != ItemType.ALBUM) null else findOnQobuzStore(qobuzStore, metadata)

    /** The store [findOnQobuz] asks. */
    private val qobuzStore = if (country == "US") "us-en" else "gb-en"

    /**
     * The number of [song] in the store [findOnQobuz] doesn't ask, when it isn't [link]'s: stores differ on about one song
     * in four, and which one an account follows can't be told. Null with no other, or no answer.
     *
     * Android lets Crosstune open an app again only 9.5 s after the first launch, see [QobuzNumbers], which gives up on this
     * then, so this gives the store all of that time. One try that failed isn't evidence that the store has no song, so a second
     * goes out at once; one that is only slow goes on, with a second beside it after [timeoutMs] in case it's stuck. Cutting it
     * off at [timeoutMs] and starting over, as it did, lost a store that takes 7 s to answer, and cost its data twice.
     */
    suspend fun otherQobuzLink(song: MusicMetadata, link: String): String? {
        val other = if (qobuzStore == "us-en") "gb-en" else "us-en"
        // Apart from this coroutine's job, as a try waiting on the store can't be interrupted, and mustn't hold back the answer.
        val tries = CoroutineScope(currentCoroutineContext().minusKey(Job) + Job())
        try {
            val first = tries.async { qobuzTry(other, song) }
            val wait = tries.async { delay(timeoutMs) }
            // Null for a try that failed too: then the second goes out at once.
            val answer = select<Answer?> {
                first.onAwait { it }
                wait.onAwait { null }
            } ?: run {
                val second = tries.async { qobuzTry(other, song) }
                select<Answer?> {
                    first.onAwait { it ?: second.await() }
                    second.onAwait { it ?: first.await() }
                }
            }
            return answer?.url?.takeIf { it != link }
        } finally {
            tries.cancel()
        }
    }

    /** What the store said, or null when it couldn't be asked. */
    private suspend fun qobuzTry(store: String, song: MusicMetadata): Answer? =
        try {
            Answer(findOnQobuzStore(store, song))
        } catch (_: IOException) {
            null
        }

    private suspend fun findOnQobuzStore(store: String, metadata: MusicMetadata): String? {
        val url = "https://www.qobuz.com/$store/search/tracks".toHttpUrl().newBuilder().addPathSegment(inOnePathSegment(searchQuery(metadata))).build()
        val page = client.newCall(Request.Builder().url(url).asPhoneBrowser().get().build()).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw IOException("Qobuz answered ${response.code}")
            response.body.stringAtMost()
        }
        val songs = qobuzItems.allIn(page).mapNotNull { item ->
            val html = page.substring(item.whole)
            val (title, credit) = qobuzTitle(html)?.toList()?.map(::htmlText) ?: return@mapNotNull null
            val (artist, album) = credit.split("•").map(String::trim).let { it.first() to it.getOrElse(1) { "" } }
            QobuzSong(title, artist, album, qobuzTrackRegex.find(html)?.groupValues?.get(1), qobuzAlbumRegex.find(html)?.groupValues?.get(1))
        }
        val track = metadata.type == ItemType.TRACK
        fun id(song: QobuzSong) = if (track) song.track else song.album
        val named = songs.filter { id(it) != null && matchesOn(metadata, if (track) it.title else it.albumTitle, it.albumTitle, it.artist) }
        val ordered = itsTakeFirst(metadata, closestFirst(metadata, named.toList(), QobuzSong::albumTitle), QobuzSong::albumTitle)
        val found = byWholeCredit(metadata, ordered, { true }, QobuzSong::artist).firstOrNull() ?: return null
        val kind = if (track) "track" else "album"
        return "https://play.qobuz.com/$kind/${id(found)}"
    }

    /** This, when it's a link to [service]: an answer that has something else where its link goes, e.g. cut short, has none. */
    private fun String.linkTo(service: MusicService): String? = takeIf { MusicLinks.serviceFor(it) == service }

    private class QobuzSong(val title: String, val artist: String, val albumTitle: String, val track: String?, val album: String?)

    private fun htmlText(html: String) = android.text.Html.fromHtml(withoutTags(html, with = " "), android.text.Html.FROM_HTML_MODE_LEGACY)
        .toString().replace(spacesRegex, " ").trim()

    private val spacesRegex = phoneRegex("\\s+")

    /** Whether [name] is one of [metadata]'s artists, e.g. the account an upload is on. */
    private fun sameArtist(metadata: MusicMetadata, name: String): Boolean {
        val band = SongNames.bandName(metadata.artist)
        val wanted = SongNames.artists(metadata.artist, band)
        return SongNames.artists(name, band).any(wanted::contains)
    }

    /**
     * Songs and albums only. An artist match would rest on the name alone, and anyone can register a page
     * named after a famous artist (or share their name), so artists are left to the search.
     */
    private suspend fun findOnBandcamp(metadata: MusicMetadata): String? {
        val filter = when (metadata.type) {
            ItemType.TRACK -> "t"
            ItemType.ALBUM -> "a"
            else -> return null
        }
        val body = JSONObject()
            .put("search_text", searchQuery(metadata))
            .put("search_filter", filter)
            .put("fan_id", JSONObject.NULL)
            .put("full_page", false)
        val results = fetchJson(BANDCAMP_SEARCH_URL, body).optJSONObject("auto")?.optJSONArray("results") ?: return null
        fun credit(result: JSONObject) = result.textAt("band_name").ifEmpty { result.textAt("name") }
        fun link(result: JSONObject) = result.optString("item_url_path").linkTo(MusicService.BANDCAMP)
        val named = results.objects().filter { result ->
            matchesOn(metadata, result.optString("name"), result.nonBlankString("album_name").orEmpty(), credit(result)) && isOnArtistsOwnPage(metadata, credit(result), result.optString("item_url_root"))
        }
        val ordered = itsTakeFirst(metadata, closestFirst(metadata, named) { it.optString("name") }) { it.nonBlankString("album_name") }
        return byWholeCredit(metadata, ordered, { link(it) != null }, ::credit).firstOrNull()?.let(::link)
    }

    /**
     * Anyone can upload to Bandcamp under any artist name, so a fan's cover credited to "Rick Astley"
     * would match. Real artists sit on a page named after them, like catpower.bandcamp.com, or with a
     * usual suffix, like catpowermusic. A whole name is required: "sia" must not pass on asia.bandcamp.com.
     * Anything else, e.g. a label's page, is left to the search fallback.
     */
    private fun isOnArtistsOwnPage(metadata: MusicMetadata, credit: String, pageUrl: String): Boolean {
        val host = SongNames.normalize(pageUrl.toHttpUrlOrNull()?.host?.removeSuffix(".bandcamp.com").orEmpty())
        if (host.isEmpty()) return false
        // Without an artist there is nothing to check the page against, so leave it to the search. The whole credit counts
        // too, as [SongNames.artists] has it: "Lena&Linus" and "AC/DC" are on pages named for all of it. The name must be the
        // song's own [credit]'s too: a "DC"'s song is on no "AC/DC" page.
        val theirs = SongNames.artists(credit, SongNames.bandName(metadata.artist))
        return (SongNames.lookupArtists(metadata.artist) + metadata.artist).filter { SongNames.wholeArtist(it) in theirs }.any { name ->
            // "The" only counts as an article when it is a word of its own: not in "Thelonious".
            listOf(name, SongNames.withoutArticle(name)).map(SongNames::normalize).any { candidate ->
                candidate.isNotEmpty() && pageSuffixes.any { suffix -> host == candidate + suffix }
            }
        }
    }

    /**
     * YouTube Music's search, filtered to songs, albums or artists. Songs are also watchable on
     * YouTube itself, which has no such filter, so [watchUrl] picks the app the video id opens in.
     */
    private suspend fun findOnYouTubeMusic(metadata: MusicMetadata, watchUrl: String, loosely: Boolean): Answer {
        val (params, isSong) = when (metadata.type) {
            ItemType.TRACK -> YOUTUBE_MUSIC_SONGS to true
            ItemType.ALBUM -> YOUTUBE_MUSIC_ALBUMS to false
            else -> YOUTUBE_MUSIC_ARTISTS to false
        }
        val body = YouTubeMusicApi.body().put("query", searchQuery(metadata)).put("params", params)
        val (wanted, items) = asTheStoreHasIt(metadata, fetchJson(YouTubeMusicApi.SEARCH_URL, body).listItems()) { item ->
            row(item).let { MusicMetadata(it.name, it.details.first(), album = it.album, lengthMs = it.lengthMs) }
        }
        val disco = DiscoRequest(wanted)
        val recording = if (isSong) requestedRecording(wanted) else requestedRecording("")
        fun found(item: JSONObject, loose: Boolean, otherLabel: Boolean): String? {
            val columns = item.optJSONArray("flexColumns")?.objects()
                ?.map { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.text().orEmpty() }
                ?: return null
            val name = columns.firstOrNull().orEmpty()
            // The second line is "Artist • Album • 4:46" for songs and "Album • Artist • 2012" for albums.
            val details = columns.getOrNull(1).orEmpty().split(" • ")
            val artist = if (isSong) details.firstOrNull().orEmpty() else details.getOrNull(1).orEmpty()
            // A song's album may say what version it is, "Song" on "… Remix".
            val album = if (isSong) details.getOrNull(1).orEmpty() else ""
            if (isSong && !keepsRequestedRecording(recording, name, album, artist)) return null
            if (isSong && addsVersionToLiveLink(name, wanted)) return null
            val lengthMs = rowLength(isSong, details)
            val (song, said) = withGuestsSaid(wanted, name, artist, lengthMs)
            val named = if (isSong && wanted.linkLengthMs != null) keepNotesAfterGuests(said) else said
            val title = if (otherLabel && disco.sameTitle(named)) song.title else named
            val read = MusicMetadata(title, artist, album = album, lengthMs = lengthMs)
            val asItsAlbumSays = titledAsTheAlbum(recording, song, title) || namedLive(song, read)
            val same = if (loose) looselyMatches(song, title, artist, lengthMs)
            else matches(song, if (asItsAlbumSays) song.title else title, artist.ifEmpty { named }, albumInSongsWords(title, album, artist),
                lengthMs = lengthMs)
            if (!same) return null
            return when (wanted.type) {
                ItemType.TRACK -> item.optJSONObject("playlistItemData")?.nonBlankString("videoId")
                    ?.let { watchUrl + it }
                else -> item.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.nonBlankString("browseId")
                    ?.let { (if (wanted.type == ItemType.ALBUM) YOUTUBE_MUSIC_ALBUM_URL else YOUTUBE_MUSIC_ARTIST_URL) + it }
            }
        }
        // An exact match anywhere in the results beats a close one at the top.
        fun creditOf(row: Row) = if (isSong) row.details.first() else row.details.getOrNull(1).orEmpty()
        fun matching(loose: Boolean, otherLabel: Boolean) =
            items.mapNotNull { item -> found(item, loose, otherLabel)?.let { it to row(item) } }
        val spelled = matching(false, false)
        // A different disco label can supply the requested length. If neither edit fits, keep the link's own label first.
        val matched = if (disco.title != null && spelled.none { fitsReleaseLength(it.second, wanted.linkLengthMs) }) {
            val other = matching(false, true)
            if (spelled.isEmpty()) other else spelled + other.filter { fitsReleaseLength(it.second, wanted.linkLengthMs) }
        } else spelled
        // A row that could open, credited to all of the link's artist, says it's one name: then a row by a part of it is another's.
        fun wholeIn(rows: List<Pair<String, Row>>) =
            wholeCredit(wanted, rows.filter { fitsReleaseLength(it.second, wanted.linkLengthMs) && disco.allows(it.second) }.map { creditOf(it.second) })
        val whole = wholeIn(matched)
        fun named(loose: Boolean) =
            (if (loose) matching(true, false) else matched).let { rows ->
                byWholeCredit(rows, whole ?: wholeIn(rows)) { creditOf(it.second) }
            }
        val exact = named(false)
        // Only a song is looked for loosely, for a queue.
        if (!isSong) return Answer(asLongAs(wanted, exact) { it.second.lengthMs }?.first)
        val direct = chooseDirectSong(exact, wanted, disco)
        // Unsure of the row, the link's length is held to the one main opened: the first as long as the link.
        val nearest = direct ?: asLongAs(wanted, exact.filter { disco.allows(it.second) }) { it.second.lengthMs }
        val edition = namedLinkedEdition(wanted, items, nearest?.second?.lengthMs)
        if (edition != null && disco.allows(edition)) return Answer(watchUrl + edition.id)
        if (direct != null) return Answer(direct.first)
        if (loosely) chooseDirectSong(named(true), wanted, disco)?.let { return Answer(it.first) }
        // Not there by its name, it may be by another, e.g. in Japanese, or only as a video, e.g. one
        // never released, or only put up by others, as The Blue Hearts' are.
        val (videos, names) = coroutineScope {
            val videos = async { searchVideosOnYouTubeMusic(wanted) }
            val names = async { namesOf(wanted, whole) }
            videos.await() to names.await()
        }
        val rows = items.map(::row)
        val sourceLength = wanted.linkLengthMs
        val ambiguous = indistinguishableCandidates(rows, sourceLength)
        val plausible = rows.filter { row -> knownArtist(row, names) &&
            (names.lengthsMs.isEmpty() || row.lengthMs == null || names.lengthsMs.any { sameRecordingLength(row.lengthMs, it) }) }
        val videoAmbiguous = indistinguishableCandidates(plausible, sourceLength)
        val conflictingLengths = conflictingLengths(rows, names, sourceLength)
        val listedVideos = videos.map(::row)
        val rejectedFrontVideo = listedVideos.firstOrNull()?.let { namesVideoSource(it, names) && videoNamesDifferentRecording(it, names) } == true
        val linkedVideoLength = sourceLength ?: names.primaryEdition?.lengthMs ?: names.lengthsMs.firstOrNull()
        val videoRows = listedVideos.filter { video ->
            val fitsLength = conflictingLengths.isEmpty() || knownVideoFitsSource(video, names, sourceLength, conflictingLengths)
            val fitsAmbiguity = videoAmbiguous.isEmpty() || safeVideoBesideAmbiguousSongs(video, wanted, names)
            val fitsRecording = !tooShortToBeTheSong(video, names) && (!rejectedFrontVideo || fitsReleaseLength(video, linkedVideoLength))
            fitsLength && fitsAmbiguity && fitsRecording && !isOfAShorterConcert(video, wanted)
        }
        val appleSong = appleSongRow(rows, names, wanted, recording, disco)
        val initialSong = songRow(wanted, rows, videoRows, names, recording, appleSong, disco)
        if (names.appleFound) {
            appleSong?.let { return Answer(watchUrl + it.id, lasting = names.everyStore) }
            if (initialSong == null) {
                fun eligibleVideo(row: Row) = isTheSongsVideo(row, names) && (names.complete || isOwnVideo(row, names)) &&
                    keepsRequestedRecording(recording, row, video = true) && disco.allows(row, video = true)
                val first = videoRows.firstOrNull(::eligibleVideo)
                videoRows.firstOrNull {
                    (!names.everyStore || !appleNamedArtist(wanted, names)) && eligibleVideo(it) && isOwnVideo(it, names) &&
                        (it === first || first != null && sameVideoRecording(first, it, wanted, names))
                }?.let { return Answer(watchUrl + it.id, lasting = names.everyStore) }
            }
        }
        val resolved = resolveNamesAndCandidate(wanted, rows, videoRows, names, recording, watchUrl, disco)
        resolved.first?.let { return it }
        val available = resolved.second
        val song = if (available.lengthsMs == names.lengthsMs && available.deezerNames.isEmpty() && available.rejectedCandidates.isEmpty()) {
            initialSong
        } else {
            songRow(wanted, rows, videoRows, available, recording, appleSong, disco)
        }
        song?.let {
            val chosen = if (appleSong == null && available.deezerNames.isEmpty()) {
                closerTakeByArtistId(it, rows, available, recording, disco, sourceLength)
            } else it
            return Answer(watchUrl + chosen.id, lasting = available.everyStore)
        }
        // A song row nothing told apart from its like still comes before a video.
        plainRecording(wanted, exact.map { it.second }, rows, available, recording, disco)
            ?.let { return Answer(watchUrl + it.id, lasting = available.everyStore) }
        matchingVideo(wanted, rows, videoRows, available, recording, watchUrl, disco)?.let { return it }
        namedFallback(exact, rows, listedVideos, available, wanted, disco)?.let { return Answer(it.first, lasting = available.everyStore) }
        val localize = if (available.complete && disco.album == null) null else suspend {
            localizedSong(metadata, items, available, recording, disco)?.let { watchUrl + it }
        }
        // Last, the songs, then the videos, are picked from, each asked about apart.
        // A video of another take or part of the song says how it's named here, so a song named nothing like it isn't the one.
        val videoNamesAnotherRecording = listedVideos.any {
            namesVideoSource(it, available) && (videoNamesDifferentRecording(it, available) || unexpectedPart(it.titles, available))
        }
        val otherTakes = rows.filter { pickerNamesDifferentSongTake(it, available) }.toSet()
        val pickableSongs = rows.mapNotNull { row ->
            row.id?.takeIf { id -> id !in available.rejectedCandidates && fitsReleaseLength(row, sourceLength) &&
                pickerMayKnowSong(row, rows, wanted, available, candidateName(row) in ambiguous) &&
                row !in otherTakes &&
                (!videoNamesAnotherRecording || namedPickerSong(row, available)) &&
                (conflictingLengths.isEmpty() || namesTitleInRow(row, available)) }
        }.toSet()
        val namedVideos = listedVideos.filter { ambiguous.isNotEmpty() && videoTitleMatches(it.name, available) }
        return Answer(null, ToPick(metadata, rows.filter { it.id != null }.take(PICK_FROM),
            namedVideos.ifEmpty { listedVideos }.filter { it.id != null }.take(PICK_FROM), watchUrl, available, pickableSongs, conflictingLengths,
            videoNamesAnotherRecording),
            final = available.complete, lasting = available.everyStore, localizedUrl = localize)
    }

    /**
     * The song's rows that nothing told apart, e.g. the album's and a collection's: one still opens, as the first did
     * before. A take the link doesn't say is left out, by its title or its album. Then the row on the link's album, or
     * on a store's, that's as long as the link picks, then the link's album alone, then the link's length, then the order.
     */
    private fun plainRecording(
        metadata: MusicMetadata, exact: List<Row>, rows: List<Row>, names: Names, recording: RequestedRecording, disco: DiscoRequest
    ): Row? {
        val sourceLength = metadata.linkLengthMs
        // A row known only by a store's name for the song has no title of the link's to go by, so its length is held closer.
        val known = rows.filter { isTheSong(it, names) && keepsRequestedRecording(recording, it) && !isAnotherTake(it, names) && fitsSource(it, sourceLength) }
        val named = exact.ifEmpty { known }
        val fitting = named.filter { it.id != null && it.id !in names.rejectedCandidates && fitsReleaseLength(it, sourceLength) && disco.allows(it) }
        val group = fitting.groupBy(::candidateName).values.firstOrNull() ?: return null
        val plain = withoutOtherTakes(group, metadata, names)
        // Names a store didn't finish prove no row by its place in the list: there, only an album picks.
        val listed = plain.takeIf { exact.isNotEmpty() || names.complete }.orEmpty()
        val first = pickedByAlbum(plain, metadata, names) ?: nearest(listed, sourceLength, saysLive(metadata.title)) ?: return null
        return sourceEdition(plain.filter { it.name == first.name && it.details == first.details }, names.sourceExplicit)
    }

    /** [group] without the takes the link doesn't say: the live rows of a studio link, the studio rows of a live one. */
    private fun withoutOtherTakes(group: List<Row>, metadata: MusicMetadata, names: Names): List<Row> {
        val live = saysLive(metadata.title) || names.linkedEdition?.live == true || liveRelease(metadata.album.orEmpty(), metadata.title, metadata.artist)
        fun another(row: Row) = if (live) anotherVersionThanLiveLink(row.name, metadata) else pickerNamesDifferentSongTake(row, names)
        return group.filter { rowIsLive(it) == live && !another(it) }
    }

    /**
     * A live link's rows are live: only a version the link doesn't say itself, "Song (Live Remix)", is another. A guest's name
     * says none, as "(feat. Little Mix)", but a note right after it does, "feat. Guest（Club Mix）", which wide brackets hide.
     * One that says a version itself can be given another still, "Song (Live) (Acoustic) [Instrumental]". One sped up or slowed
     * is another too, whichever of the two says it.
     */
    private fun anotherVersionThanLiveLink(name: String, metadata: MusicMetadata): Boolean {
        fun another(title: String) = Takes.saysAnotherVersionThanLive(SongNames.withoutFeaturing(SongNames.narrow(title)))
        fun unsaid(take: Takes.Take) = !namesTake(metadata.title, take) && take !in Takes.looseTakes(metadata.title)
        val adds = another(name) && (!another(metadata.title) || Takes.takesInTags(name).any { it != Takes.Take.LIVE && unsaid(it) })
        return adds || Takes.sounds(name, SongNames.bareTitle(metadata.title)) != Takes.sounds(metadata.title)
    }

    /** [name] is another version than the live take a live link names, so no row of the link's live take. */
    private fun addsVersionToLiveLink(name: String, metadata: MusicMetadata): Boolean =
        saysLive(metadata.title) && anotherVersionThanLiveLink(name, metadata)

    private fun asLongAsLink(row: Row, sourceLength: Long?) = sourceLength == null || sameRecordingLength(row.lengthMs, sourceLength)

    private fun nearest(rows: List<Row>, sourceLength: Long?, live: Boolean): Row? {
        val fitting = rows.filter { asLongAsLink(it, sourceLength) }.ifEmpty { rows }
        // A live title identifies a take, not which of two equally plausible live releases has it.
        if (live && fitting.map(Row::id).distinct().size > 1 &&
            fitting.map { albumKey(it.album) }.distinct().size > 1
        ) return null
        return fitting.firstOrNull()
    }

    /**
     * The row on the link's album, or on a store's, as it's named and then without its "(2019 Remaster)". A store's album
     * only picks a row as long as the link; the link's own picks one a few seconds off too.
     */
    private fun pickedByAlbum(plain: List<Row>, metadata: MusicMetadata, names: Names): Row? {
        val linkAlbums = listOfNotNull(metadata.album).filter(String::isNotBlank)
        fun onAlbum(albums: List<String>, anyLength: Boolean) = albumNames.firstNotNullOfOrNull { named ->
            albums.firstNotNullOfOrNull { album -> plain.firstOrNull { row ->
                (anyLength || asLongAsLink(row, metadata.linkLengthMs)) &&
                    sameAlbum(named(row.album), named(album))
            } }
        }
        return onAlbum(linkAlbums + listOfNotNull(names.corroboratingAlbum, names.editionAlbum), false) ?: onAlbum(linkAlbums, true)
    }

    /**
     * The first row of the song's exact name when none is as long as the link, as main opened: a radio edit's link
     * finds only the album's take. A duration is no edition name, but a live recording is another: not when the link
     * or the catalog's edition as long as it says live and the row doesn't, or the other way round; nor when the
     * artist's live take of the song is as long as the link, and so is the link's take. Nor a row whose own video, the
     * same ID, says it's a disco take, as YouTube Music can leave the note off the song's row.
     */
    private fun namedFallback(
        exact: List<Pair<String, Row>>, rows: List<Row>, videos: List<Row>, names: Names, metadata: MusicMetadata, disco: DiscoRequest
    ): Pair<String, Row>? {
        val sourceLength = metadata.linkLengthMs ?: return null
        // A radio edit may find only the album track. Over twice as long, the name alone cannot identify it.
        val alternatives = exact.filter { (_, row) ->
            val length = row.lengthMs ?: return null
            if (fitsReleaseLength(row, sourceLength)) return null
            compatibleEdit(length, sourceLength)
        }
        val catalog = names.linkedEdition ?: names.primaryEdition?.takeIf { sameRecordingLength(sourceLength, it.lengthMs) }
        val live = saysLive(metadata.title) || catalog?.live == true
        val artists = exact.map { it.second.details.first() }.toSet()
        if (rows.any { row -> row.details.first() in artists && otherTakeFits(row, live, sourceLength, metadata.title) }) return null
        return alternatives.firstOrNull { (_, row) ->
            disco.allows(row) && !disco.markedAsVideo(row, videos) && rowIsLive(row) == live && !isAnotherTake(row, names)
        }
    }

    private fun compatibleEdit(length: Long, source: Long?) = source == null || length - source <= maxOf(source, SAME_LENGTH_MS)

    /** The song's other take, live where the link's isn't or the other way round, as long as the link. */
    private fun otherTakeFits(row: Row, live: Boolean, sourceLength: Long, title: String) =
        rowIsLive(row) != live && fitsReleaseLength(row, sourceLength) && onlyLiveTakeOf(row, title)

    /** The song's name with a live note and nothing else: no remix, no re-recording, as "Song - Live" is. */
    private fun onlyLiveTakeOf(row: Row, title: String): Boolean {
        val album = row.album
        val bare = SongNames.bareTitle(row.name)
        val notes = SongNames.normalize(row.name + album)
        // A live remaster on an unmarked album does not rule out the named fallback. Its length also belongs to another edition.
        val remasteredLiveEdition = rowIsLive(row) && !liveAlbum(album, row.name, row.details.first()) && SongNames.words(row.name.removePrefix(bare)).any { it in remasterLabels }
        return SongNames.same(bare, title) && !remasteredLiveEdition && !Takes.saysAnotherVersionBesidesLive(row.name) &&
            rerecordingLabels.none { it in notes }
    }

    private fun pickerMayKnowSong(row: Row, rows: List<Row>, metadata: MusicMetadata, names: Names, ambiguous: Boolean): Boolean {
        val artist = row.details.first()
        val mightNameArtist = knownArtist(row, names) || namedInAnotherScript(artist) || namedInAnotherScript(metadata.artist)
        if (!mightNameArtist && !(saysLive(metadata.title) && rowIsLive(row))) return false
        if (requestedRecording(metadata.title).part == null && numberedPartBeforeNotes(row.name) != null) return false
        if (names.linkedEdition?.let { it.live != rowIsLive(row) } == true) return false
        if (unprovedSingle(row, metadata, names) || ruledOutInAnotherScript(row, rows, names)) return false
        return !ambiguous || namesTitleInRow(row, names) && !rowIsLive(row)
    }

    /** Without a length to compare, a single named for the song cannot prove a different album's recording. */
    private fun unprovedSingle(row: Row, metadata: MusicMetadata, names: Names): Boolean {
        val album = metadata.album?.takeIf(String::isNotBlank) ?: return false
        if (metadata.linkLengthMs != null || names.lengthsMs.isNotEmpty() || !sameAlbum(row.album, row.name)) return false
        return !titleTrack(album, metadata.title) && !titleTrack(album, row.name)
    }

    /** The store may add an edition to the album alone. A different take such as "(Live)" still matters. */
    private fun titleTrack(album: String, song: String): Boolean {
        if (albumNames.any { named -> sameAlbum(named(album), named(song)) }) return true
        val bare = SongNames.bareTitle(album)
        if (!sameAlbum(bare, song)) return false
        val note = SongNames.normalize(album.trim().removePrefix(bare))
        return note == "deluxe" || note == "deluxeedition"
    }

    private fun pickerNamesDifferentSongTake(row: Row, names: Names): Boolean {
        val album = row.album
        if (videoNamesDifferentEdition(row.name, names) || unexpectedPart(row.titles, names)) return true
        if (karaokeAlbum(album) && Takes.Take.KARAOKE !in names.takesOnAlbum && names.titles.none { karaokeAlbum(it) }) return true
        if (Takes.albumVersions(album).any { it !in names.takesOnAlbum && names.titles.none { title -> excusesTake(title, it) } }) return true
        val takes = pickedVideoTakes(row.name, names) + setOfNotNull(Takes.Take.LIVE.takeIf { liveAlbum(album, row.name, row.details.first()) })
        return takes.any { take ->
            // "Quiet Rooms (Unplugged)" names a live take too: Takes reads "Unplugged" as another take, and as how a live one was played.
            val catalogNamesThisTake = Takes.Take.LIVE in names.takesOnAlbum &&
                names.corroboratingAlbum?.let { sameAlbum(it, album) } == true
            names.titles.none { namesTake(it, take) } && (take != Takes.Take.LIVE || names.linkedEdition?.live != true && !catalogNamesThisTake)
        }
    }

    private fun namedPickerSong(row: Row, names: Names): Boolean {
        if (namesTitleInRow(row, names) || isTheSong(row, names)) return true
        if (!knownArtist(row, names)) return false
        val title = SongNames.bareTitle(row.name).inHiragana(true)
        return names.titles.any { SongNames.same(it.inHiragana(true), title) }
    }

    /** One that only has the karaoke too, "Song (Original & Karaoke)", isn't. */
    private fun karaokeAlbum(title: String): Boolean = "karaoke" in SongNames.words(Takes.withoutAddedSongs(title))

    private fun unexpectedPart(titles: List<String>, names: Names): Boolean =
        titles.any(::saysAPart) && names.titles.none(::saysAPart)

    /**
     * Whether [title] says it's one part of the song, after its name or in any of its tags: "Song, Pt. II", "Song (Part II)
     * (Official Video)". One with all, "Song (Pt. 1 & 2)", is the whole song.
     */
    private fun saysAPart(title: String): Boolean = !numbersEveryPart(title) && (numberedPartBeforeNotes(title) != null ||
        Takes.inBrackets(title).any(::isOnePart) ||
        Takes.afterDashes(outsideBrackets(title)).any { numberedPart(it) != null || isOnePart(it) } || endsAsOnePart(SongNames.bareTitle(title)))

    /** [title]'s words in ASCII letters and digits, in small, with each sign between them, as wide as they may be written. */
    private fun pieces(title: String): List<String> {
        val pieces = mutableListOf<StringBuilder>()
        var inWord = false
        for (letter in Normalizer.normalize(title, Normalizer.Form.NFKC)) {
            val goesOn = letter in WORD_LETTERS
            when {
                goesOn && inWord -> pieces.last().append(letter.lowercase())
                !letter.isWhitespace() -> pieces += StringBuilder(letter.lowercase())
            }
            inWord = goesOn
        }
        return pieces.map(StringBuilder::toString)
    }

    /** The words [before] the first part a title names, its [number], and what comes [after] it. */
    private class PartInPieces(val before: List<String>, val number: Int, val after: List<String>)

    /** The part a label at the start of [pieces] numbers, "Pt. 2", and what follows it. */
    private fun afterAPart(pieces: List<String>): Pair<Int, List<String>>? {
        if (pieces.firstOrNull() !in PART_LABELS) return null
        return afterANumber(pieces.drop(if (pieces.getOrNull(1) == ".") 2 else 1))
    }

    /** The number of a part that [pieces] start with, and what follows it. */
    private fun afterANumber(pieces: List<String>): Pair<Int, List<String>>? {
        val word = pieces.firstOrNull() ?: return null
        val number = PART_NUMBERS[word] ?: word.takeIf { it[0] in WORD_LETTERS }?.toIntOrNull() ?: return null
        return number to pieces.drop(1)
    }

    /** The first part a title names. */
    private fun aroundAPart(pieces: List<String>): PartInPieces? = pieces.indices.firstNotNullOfOrNull { at ->
        afterAPart(pieces.subList(at, pieces.size))?.let { (number, after) -> PartInPieces(pieces.take(at), number, after) }
    }

    /** The [number] of a part joined to the one before it, whether [all] between the two are meant too, and what comes [after] it. */
    private class JoinedPart(val number: Int, val all: Boolean, val after: List<String>)

    /** The part that [pieces] join to the one before them: "& 2", "and Part Two", "-5". */
    private fun joinedPart(pieces: List<String>): JoinedPart? {
        // "1, 2, and 3" is "1, 2 and 3".
        val joins = pieces.drop(1).takeIf { pieces.firstOrNull() == "," && it.firstOrNull() in PARTS_TOGETHER } ?: pieces
        val with = joins.firstOrNull() ?: return null
        val (number, after) = joins.drop(1).let { afterAPart(it) ?: afterANumber(it) } ?: return null
        val part = JoinedPart(number, all = with in UP_TO, after)
        if (with in PARTS_TOGETHER) return part
        // A dash or a comma also comes before what's said of one part: "(Part 1, 2024)", "Part 1 - Two Hearts".
        val next = after.firstOrNull()
        val goesOn = next != null && next[0] in WORD_LETTERS && next !in PARTS_TOGETHER + UP_TO + OF_ALL_PARTS
        return part.takeIf { (it.all || with == ",") && number < FEWEST_NO_PARTS && !goesOn }
    }

    /**
     * Whether [title] names the parts of a song from the first on, and leaves none out: "(Pt. 1 & 2)", "(Part One and Part Two)",
     * "(Pt. 1-5)", not "(Part 1 & 2 of 3)", nor "(Part 1 & 3)".
     */
    private fun numbersEveryPart(title: String): Boolean {
        val first = aroundAPart(pieces(title)) ?: return false
        var last = first.number
        var after = first.after
        while (true) {
            val next = joinedPart(after) ?: break
            if (next.number <= last || !next.all && next.number - 1 != last) return false
            last = next.number
            after = next.after
        }
        val all = if (after.firstOrNull() in OF_ALL_PARTS) afterANumber(after.drop(1))?.first else null
        return first.number == 1 && last > 1 && (all == null || all == last)
    }

    /**
     * Whether a [tag] names one part of the song: with nothing before it but what a video is, "(Official Video Part 2 of 3)", or in
     * a concert, "(Live at Home, Part 2)". The part of anything else is a film's or a show's: "(Film: The End Part 2)".
     */
    private fun isOnePart(tag: String): Boolean = listOfNotNull(aroundAPart(pieces(tag))?.before, numberedPart(tag)?.title?.let(::pieces))
        .any { before -> before.all { it in VIDEO_TAGS || it[0] !in WORD_LETTERS && !it[0].isLetter() } || before.any(SongNames.liveWords::contains) }

    /** Whether [name] ends with a part's: "Song, Pt. II", "Song Part 2 of 3". A song's own can start with the word: "Part of Me". */
    private fun endsAsOnePart(name: String): Boolean {
        val after = aroundAPart(pieces(name))?.after ?: return false
        return after.isEmpty() || after.size == 2 && after[0] in OF_ALL_PARTS
    }

    private fun conflictingLengths(rows: List<Row>, names: Names, sourceLength: Long?): List<Long> =
        rows.filter { row -> disprovesSongLength(row, names, sourceLength) ||
            anotherScriptSong(row, names) && !fitsSource(row, sourceLength) }.mapNotNull(Row::lengthMs)

    private fun disprovesSongLength(row: Row, names: Names, sourceLength: Long?): Boolean =
        row.id != null && !fitsReleaseLength(row, sourceLength) && knownArtist(row, names) &&
            names.titles.any { SongNames.same(it, row.name) || SongNames.same(it, SongNames.bareTitle(row.name)) }

    private fun knownVideoFitsSource(row: Row, names: Names, sourceLength: Long?, rejectedLengths: List<Long>): Boolean {
        val length = row.lengthMs ?: return false
        if (videoNamesDifferentEdition(row.name, names)) return false
        // Without a matching catalog length, only the artist's own video can be the shorter edit.
        if (names.lengthsMs.isNotEmpty() && !sameLength(row, names)) {
            return videoFitsEdit(row, names, sourceLength, rejectedLengths.min() - length)
        }
        val own = isOwnVideo(row, names)
        if (own && names.appleFound && videoRecordingTitle(row.name, names) == SongNames.normalize(names.requestedTitle)) return true
        if (sourceLength == null || kotlin.math.abs(length - sourceLength) > SAME_LENGTH_MS) return false
        val named = videoTitleMatches(row.name, names, allowAlias = true) || own && explicitlyNamedVideo(row, names)
        return named && (own || rejectedLengths.none { sameRecordingLength(length, it) })
    }

    private fun videoFitsEdit(row: Row, names: Names, sourceLength: Long?, shorterByMs: Long): Boolean =
        shorterByMs > SAME_LENGTH_MS && fitsSource(row, sourceLength) && isTheSongsVideo(row, names)

    /**
     * The first title and credit that fits decides, as main's first row did. A later credit, as a collaboration's
     * version, is another recording: an unclear first one goes on to the catalogs, never to it.
     */
    private suspend fun chooseDirectSong(named: List<Pair<String, Row>>, metadata: MusicMetadata, disco: DiscoRequest): Pair<String, Row>? {
        val sourceLength = metadata.linkLengthMs
        val fitting = named.filter { (_, row) -> fitsReleaseLength(row, sourceLength) && disco.allows(row) }
        val group = fitting.groupBy { candidateName(it.second) }.values.firstOrNull() ?: return null
        val rows = group.map { it.second }
        fun chosen(explicit: Boolean?) = chooseNamedRecording(rows, metadata.album, metadata, disco, explicit)
        // Leave different albums for the catalog to tell apart, unless a live link has one live row to pick.
        if (metadata.album.isNullOrBlank() && !saysLive(metadata.title) && rows.map { it.details.getOrNull(1) }.distinct().size > 1) return null
        val first = chosen(null) ?: return null
        val album = first.album
        if (Takes.albumVersions(album).any { !excusesTake(metadata.title, it) && it !in takesOfOwnAlbum(metadata) }) return null
        // Apple is asked only when the badge alone tells the explicit and the clean edition apart.
        val row = if (chosen(true) === chosen(false)) first else chosen(sourceExplicitness(metadata))
        return group.first { it.second === row }
    }

    /**
     * Whether the link's edition is explicit, by Apple's editions of the song as long as the link: null when Apple has
     * both, can't say or doesn't answer in time, and then YouTube Music's first row opens, as on main.
     */
    private suspend fun sourceExplicitness(metadata: MusicMetadata): Boolean? {
        val found = withTimeoutOrNull(explicitWaitMs) { appleSong(metadata, AppleSearch(), wholeCredit = null) } ?: return null
        return explicitness(metadata, found.editions)
    }

    private fun explicitness(metadata: MusicMetadata, editions: List<JSONObject>): Boolean? {
        val length = metadata.linkLengthMs
        return editions.filter { edition ->
            matches(metadata, edition.optString("trackName"), edition.optString("artistName"), lengthMs = edition.positiveLong("trackTimeMillis")) &&
                (length == null || sameRecordingLength(edition.optLong("trackTimeMillis"), length))
        }.mapNotNull { EXPLICITNESS[it.optString("trackExplicitness")] }.distinct().singleOrNull()
    }

    /** A displayed second is rounded, unlike the source duration. An untimed row remains possible. */
    private fun fitsSource(row: Row, sourceLength: Long?): Boolean =
        sourceLength == null || row.lengthMs == null || sameRecordingLength(row.lengthMs, ((sourceLength + 500) / 1000) * 1000)

    private fun fitsReleaseLength(row: Row, sourceLength: Long?): Boolean =
        sourceLength == null || row.lengthMs == null || kotlin.math.abs(row.lengthMs - sourceLength) <= SAME_LENGTH_MS

    /**
     * When a store couldn't name the artist, ask YouTube Music how it credits its own song. The same song ID
     * and one linked artist ID must agree in both replies. A second artist is not another spelling of the first.
     */
    private suspend fun localizedSong(metadata: MusicMetadata, rows: List<JSONObject>, names: Names, recording: RequestedRecording, disco: DiscoRequest): String? {
        val languages = when (SongNames.homeStore(metadata.artist)) {
            "JP" -> listOf("ja")
            "KR" -> listOf("ko")
            // Han alone does not say whether an artist is Japanese or Chinese.
            "TW" -> listOf("ja", "zh-TW")
            else -> return null
        }
        val candidates = rows.mapNotNull(::localizableRow).filter { fitsLocalizedSong(it.row, metadata, names, recording, disco) }.associateBy { it.id }
        if (candidates.isEmpty()) return null
        for (language in languages) {
            val body = YouTubeMusicApi.body(language = language).put("query", searchQuery(metadata)).put("params", YOUTUBE_MUSIC_SONGS)
            val items = answeredOr(emptyList()) { fetchJson(YouTubeMusicApi.SEARCH_URL, body).listItems() }
            val proved = items.mapNotNull(::localizableRow).filter { local ->
                val original = candidates[local.id] ?: return@filter false
                fitsLocalizedSong(local.row, metadata, names, recording, disco) && localizedCredit(metadata.artist, original, local)
            }
            if (proved.isNotEmpty()) return disco.localizedId(candidates, proved)
        }
        return null
    }

    private fun fitsLocalizedSong(row: Row, metadata: MusicMetadata, names: Names, recording: RequestedRecording, disco: DiscoRequest): Boolean {
        val length = metadata.linkLengthMs
        val fitsLength = length?.let { sameRecordingLength(row.lengthMs, it) } ?: sameLength(row, names)
        if (!fitsLength) return false
        val album = row.album
        val version = SongNames.saysAnotherVersion(album, metadata.title, metadata.artist) || disco.album != null && Takes.namesDisco(album)
        if (version && !disco.namesAlbum(album)) return false
        // One side of a dash could be a recording label, as in "First Love - 2022 Mix".
        return albumKey(metadata.title) == albumKey(row.name) &&
            keepsRequestedRecording(recording, row) && !isAnotherTake(row, names)
    }

    private class LocalizableRow(val id: String, val row: Row, val artistId: String)

    /** A song's credit is before the first bullet. Collaborators have separate runs, even in Japanese. */
    private fun localizableRow(item: JSONObject): LocalizableRow? {
        val song = row(item)
        val id = song.id ?: return null
        val credit = item.optJSONArray("flexColumns")?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")?.optJSONArray("runs").objects().takeWhile { it.optString("text") != " • " }.singleOrNull()
        val browse = credit?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: return null
        val artist = browse.nonBlankString("browseId") ?: return null
        return LocalizableRow(id, song, artist)
    }

    private fun localizedCredit(wanted: String, original: LocalizableRow, local: LocalizableRow): Boolean {
        if (original.artistId != local.artistId) return false
        val localName = local.row.details.first()
        if (SongNames.normalize(localName) == SongNames.normalize(wanted)) return true
        val english = SongNames.unaccented(original.row.details.first())
        val native = SongNames.unaccented(wanted)
        val credit = SongNames.unaccented(localName)
        // One linked credit can keep both names, as in "BTS (방탄소년단)". Do not erase the separator of a collaboration.
        return credit in listOf("$english ($native)", "$native ($english)", "$english $native", "$native $english")
    }

    private fun safeVideoBesideAmbiguousSongs(video: Row, metadata: MusicMetadata, names: Names): Boolean {
        val lengths = listOfNotNull(metadata.linkLengthMs).ifEmpty { names.lengthsMs }
        val length = video.lengthMs ?: return false
        val title = videoRecordingTitle(video.name, names)
        return names.titles.any { SongNames.normalize(it) == title } && !isAnotherVideoVersion(video.name, names) &&
            lengths.any { sameRecordingLength(length, it) }
    }

    private suspend fun resolveNamesAndCandidate(
        metadata: MusicMetadata, rows: List<Row>, videos: List<Row>, names: Names, recording: RequestedRecording, watchUrl: String, disco: DiscoRequest
    ): Pair<Answer?, Names> = coroutineScope {
        val deezerNames = names.copyForDeezer()
        val apple = async { appleProvedCandidate(metadata, rows, names, recording, disco) }
        val deezer = async { deezerNames.also {
            val ambiguous = indistinguishableCandidates(rows, metadata.linkLengthMs).isNotEmpty()
            addDeezerNames(metadata, it, rows.any { row -> row.id != null && row.lengthMs != null }, ambiguous)
        } }
        select {
            apple.onAwait { proved ->
                if (proved != null) {
                    deezer.cancel()
                    Answer(watchUrl + proved.id, lasting = names.everyStore) to names
                } else {
                    val available = deezer.await()
                    mergeAppleEvidence(names, available)
                    null to available
                }
            }
            deezer.onAwait { available ->
                val named = deezerSongRow(metadata, rows, available, recording, disco)
                val fallback = named?.let { Answer(watchUrl + it.id) } ?: matchingVideo(metadata, rows, videos, available, recording, watchUrl, disco)
                if (fallback?.url != null && !apple.isCompleted) {
                    waitForAppleOrFallback(apple, fallback, names, available, watchUrl)
                } else {
                    val proved = apple.await()
                    mergeAppleEvidence(names, available)
                    proved?.let { Answer(watchUrl + it.id, lasting = names.everyStore) } to available
                }
            }
        }
    }

    private suspend fun waitForAppleOrFallback(
        apple: Deferred<Row?>, fallback: Answer, names: Names, available: Names, watchUrl: String
    ): Pair<Answer?, Names> {
        // Give an in-flight Apple proof a short chance to outrank this provisional answer.
        val proved = withTimeoutOrNull(appleProofWaitMs) { apple.await() }
        if (proved != null) return Answer(watchUrl + proved.id, lasting = names.everyStore) to names
        if (apple.isCompleted) {
            mergeAppleEvidence(names, available)
            return null to available
        }
        apple.cancel()
        return Answer(fallback.url, lasting = false, waitForNames = fallback.waitForNames, artistVideo = fallback.artistVideo) to available
    }

    private fun mergeAppleEvidence(names: Names, available: Names) {
        if (!names.complete) available.complete = false
        available.rejectedCandidates.addAll(names.rejectedCandidates)
    }

    private fun sameVideoRecording(first: Row, candidate: Row, metadata: MusicMetadata, names: Names): Boolean {
        val firstTitle = videoRecordingTitle(first.name, names)
        val candidateTitle = videoRecordingTitle(candidate.name, names)
        val knownTitles = names.titles.map(SongNames::normalize).toSet()
        val wanted = metadata.linkLengthMs?.let(::listOf) ?: names.lengthsMs
        return sameVideoEvidence(firstTitle, candidateTitle, knownTitles, first.lengthMs, candidate.lengthMs, wanted)
    }

    /** Strip only a whole known artist's prefix; keep recording and language labels in the title. */
    private fun videoRecordingTitle(title: String, names: Names): String {
        val known = names.artists.map(SongNames::normalize).filter(String::isNotEmpty).toSet()
        fun artistBefore(at: Int) = SongNames.normalize(title.substring(0, at)) in known
        title.indexOfFirst { it == '「' || it == '『' }.takeIf { it != -1 }?.takeIf(::artistBefore)?.let { open ->
            val close = title.indexOf(if (title[open] == '「') '」' else '』', open + 1)
            if (close != -1) {
                val after = title.substring(close + 1)
                val suffix = after.takeUnless { presentationVideoSuffix(it) }.orEmpty()
                return SongNames.normalize(title.substring(open + 1, close) + suffix)
            }
        }
        val dash = title.indices.firstOrNull { title[it] in "-–—" && artistBefore(it) }
        if (dash != null) return SongNames.normalize(title.substring(dash + 1))
        title.indexOf(" MV ", ignoreCase = true).takeIf { it != -1 }?.takeIf(::artistBefore)?.let { mv ->
            return SongNames.normalize(title.substring(mv + 4))
        }
        return SongNames.normalize(title)
    }

    private fun presentationVideoSuffix(after: String): Boolean {
        val normalized = SongNames.normalize(after)
        return normalized in PRESENTATION_VIDEO_SUFFIXES
    }

    private fun appleSongRow(rows: List<Row>, names: Names, metadata: MusicMetadata, recording: RequestedRecording, disco: DiscoRequest): Row? {
        val matching = rows.filter { appleSongCandidate(it, names, metadata, recording) }
        val first = matching.firstOrNull() ?: return null
        val sourceLength = metadata.linkLengthMs
        val sameName = matching.filter { candidateName(it) == candidateName(first) && disco.allows(it) &&
            fitsNamedSong(it, metadata, names, sourceLength) }
        val abroad = rows.filter { isTheSongInAnotherScript(it, names) && mayBe(recording, it) }
        val base = sameName.firstOrNull() ?: first
        val edition = linkedEditionInAnotherScript(base, abroad, names.linkedEdition)?.takeIf { disco.allows(it) }
        val named = chooseNamedRecording(sameName, metadata.album ?: names.corroboratingAlbum, metadata, disco, names.sourceExplicit)
            .takeUnless { anotherIsAsLong(it, sameName, metadata) }
        return edition ?: named
            ?: equivalentAlbumReleases(sameName, names, recording.live).singleOrNull()
    }

    /** A row of the song Apple names, of the recording the link asks for, and no other take or version of it. */
    private fun appleSongCandidate(row: Row, names: Names, metadata: MusicMetadata, recording: RequestedRecording): Boolean =
        isTheSong(row, names) && keepsRequestedRecording(recording, row) && !isAnotherTake(row, names) && !addsVersionToLiveLink(row.name, metadata)

    /** A store's album, not the link's own, picks no row seconds off the link while another row is as long as it. */
    private fun anotherIsAsLong(row: Row?, rows: List<Row>, metadata: MusicMetadata): Boolean {
        val sourceLength = metadata.linkLengthMs?.takeIf { metadata.album == null } ?: return false
        return !sameRecordingLength(row?.lengthMs, sourceLength) && rows.any { sameRecordingLength(it.lengthMs, sourceLength) }
    }

    private fun fitsNamedSong(row: Row, metadata: MusicMetadata, names: Names, sourceLength: Long?): Boolean {
        names.linkedEdition?.let { return fitsLinkedEdition(row, it) }
        val source = sourceLength ?: return true
        val length = row.lengthMs ?: return true
        if (!compatibleEdit(length, source)) return false
        return fitsReleaseLength(row, source) || appleNamedArtist(metadata, names) && SongNames.same(metadata.title, row.name)
    }

    private fun fitsLinkedEdition(row: Row, edition: LinkedEdition): Boolean {
        val length = row.lengthMs ?: return !rowIsLive(row) || edition.live
        return rowIsLive(row) == edition.live && sameRecordingLength(length, edition.lengthMs)
    }

    private fun chooseNamedRecording(rows: List<Row>, album: String?, requested: MusicMetadata, disco: DiscoRequest, explicit: Boolean?): Row? {
        val first = rows.firstOrNull() ?: return null
        if (rows.any { disco.marked(it) }) {
            return if (disco.named) rows.first { disco.marked(it) } else disco.unmarkedAsLong(rows) ?: first
        }
        val edition = sourceEdition(rows, explicit)
        if (sameDisplayedRows(rows)) return edition
        val namedAlbum = album?.takeIf(String::isNotBlank)?.let { name ->
            albumNames.firstNotNullOfOrNull { named ->
                rows.singleOrNull { sameAlbum(named(it.album), named(name)) }
            }
        }
        if (namedAlbum != null) return namedAlbum
        if (saysLive(requested.title)) return concertsRow(rows.filter(::rowIsLive), requested.linkLengthMs)
        val length = first.lengthMs ?: return null
        // A different release may carry the same studio recording. A version or time disagreement is evidence against that.
        return edition.takeIf {
            SongNames.same(requested.title, first.name) && rows.all { row ->
                sameRecordingLength(row.lengthMs, length) && !rowIsLive(row) && !saysTake(row.name) && !saysTake(row.album)
            }
        }
    }

    /** The one of [live] a link is to. One recording can be on two albums, and another concert's song has the same name. */
    private fun concertsRow(live: List<Row>, linkLength: Long?): Row? =
        live.singleOrNull() ?: linkLength?.let { wanted -> live.firstOrNull { sameRecordingLength(it.lengthMs, wanted) } }

    /** A store can connect a row's own name to the song by the same recording ID. */
    private suspend fun appleProvedCandidate(metadata: MusicMetadata, rows: List<Row>, names: Names, recording: RequestedRecording, disco: DiscoRequest): Row? {
        if (names.appleIds.isEmpty()) return null
        val candidates = rows.filter { offersAppleProof(it, metadata, names, recording) }.groupBy(::candidateName).values
            .mapNotNull { group -> sourceEdition(group, names.sourceExplicit).takeIf { sameDisplayedRows(group) } }.take(2)
        return coroutineScope {
            val answers = Channel<Pair<Row?, Boolean>>(Channel.UNLIMITED)
            val searches = candidates.map { candidate -> launch { answers.send(safeAppleCandidateProof(candidate, names)) } }
            repeat(searches.size) {
                val (proved, failed) = answers.receive()
                if (failed) names.complete = false
                if (proved != null && disco.allows(proved)) {
                    searches.forEach { it.cancel() }
                    return@coroutineScope proved
                }
            }
            null
        }
    }

    private fun offersAppleProof(row: Row, metadata: MusicMetadata, names: Names, recording: RequestedRecording): Boolean {
        if (row.id == null || row.lengthMs == null || names.lengthsMs.none { sameRecordingLength(row.lengthMs, it) }) return false
        if (!fitsSource(row, metadata.linkLengthMs) || !namedInAnotherScript(row.name) || isAnotherTake(row, names)) return false
        return keepsRequestedRecording(recording, row) &&
            !SongNames.saysAnotherVersion(row.name, metadata.title, metadata.artist) &&
            !SongNames.saysAnotherVersion(row.album, metadata.title, metadata.artist)
    }

    private suspend fun safeAppleCandidateProof(candidate: Row, names: Names): Pair<Row?, Boolean> = try {
        appleCandidateProof(candidate, names)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A broken candidate response must not cancel evidence from another store.
        null to true
    }

    private suspend fun appleCandidateProof(candidate: Row, names: Names): Pair<Row?, Boolean> {
        val artist = candidate.details.first()
        val wanted = MusicMetadata(candidate.name, artist, lengthMs = candidate.lengthMs)
        val store = SongNames.homeStore(candidate.name + artist) ?: return null to false
        val search = AppleSearch()
        val answer = appleSong(wanted, store, search)
        val matching = answer?.editions.orEmpty().filter { edition ->
            matches(wanted, edition.optString("trackName"), edition.optString("artistName"), lengthMs = edition.positiveLong("trackTimeMillis")) &&
                sameRecordingLength(candidate.lengthMs, edition.optLong("trackTimeMillis"))
        }
        val source = matching.any { it.optLong("trackId") in names.appleIds }
        val conflictingTake = matching.any { edition ->
            edition.optLong("trackId") !in names.appleIds &&
                SongNames.saysAnotherVersion(edition.optString("collectionName"), wanted.title, wanted.artist)
        }
        if (conflictingTake) candidate.id?.let(names.rejectedCandidates::add)
        val proved = candidate.takeIf { source && !conflictingTake }
        return proved to search.asked.failed
    }

    private fun songRow(metadata: MusicMetadata, rows: List<Row>, videos: List<Row>, names: Names, recording: RequestedRecording, appleSong: Row?, disco: DiscoRequest): Row? {
        // An Apple-proved row wins even when a Deezer-only row comes first.
        appleSong?.let { return it }
        val abroad = rowsBesideAnArtistVideo(rows, videos, names, recording, metadata)
        val named = deezerSongRow(metadata, rows, names, recording, disco)
        if (named != null) return named
        abroad.singleOrNull { disco.allows(it) && catalogParenthesizedName(it, names) }?.let { return it }
        abroad.singleOrNull { disco.allows(it) && repeatsSourceTitle(it.name, metadata.title) }?.let { return it }
        val shorterList = filteredLengthOnly(abroad.takeUnless { hasNamedTake(rows, names, recording) }.orEmpty(), rows, videos, names, recording, metadata, disco)
        return (videoNamesSong(metadata, abroad, videos, names) ?: anotherScriptRecording(shorterList, recording, names, metadata.linkLengthMs))?.takeIf { disco.allows(it) }
    }

    /**
     * [candidates], rows known only by their artist and length, less any the results name otherwise (Issue #983). Once one
     * is, the song goes by a name such a row doesn't have, so the rest open only by a name they share with it: 花火 isn't
     * "Yozora no Earring" for coming after ジェラス.
     */
    private fun lengthOnly(candidates: List<Row>, rows: List<Row>, videos: List<Row>, names: Names): List<Row> {
        val named = NamedOtherwise(rows, videos, names)
        return if (candidates.none(named::rulesOut)) candidates else candidates.filter(named::shares)
    }

    /**
     * What the results say of a row known only by its artist and length: it's another song when they also carry the song
     * by a name the row doesn't share, a store's name in kanji or, where only a Latin name is known, its reading. A row a
     * store that failed could have named may have the name that store has, so it's neither ruled out nor left out.
     */
    private inner class NamedOtherwise(private val rows: List<Row>, private val videos: List<Row>, private val names: Names) {
        /**
         * The kanji of each of the song's names, simplified, as 恋 is 戀, and as Japan writes them, as 桜 is 櫻. Before
         * Android 10 they can't be, so none are known: 恋爱 would read as another name than 戀愛.
         */
        private val kanjiNames by lazy {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) emptyList() else names.titles.map(::kanjiOf).filter(Set<Char>::isNotEmpty)
        }

        /**
         * With only Latin names known, their words a reading can say something by: not "no", "wa" or "ga". A name in
         * another script may not be read as the row is.
         */
        private val words = if (names.titles.any(::namedInAnotherScript)) emptySet() else {
            names.titles.flatMap(SongNames::words).filter { it.length >= READ_WORD }.toSet()
        }

        /** Each of the song's names word by word, all of them, "no" too: a reading's word may be some of them run together. */
        private val titleWords by lazy { names.titles.map(SongNames::wordList) }

        private val readings = HashMap<String, String>()

        private val namedBeside by lazy {
            rows.any { namesTitleInRow(it, names) && knownArtist(it, names) } || videos.any { isTheSongsVideo(it, names) }
        }

        /**
         * Whether a row in kana by the artist, as long, has a word of the song's name in its reading as it's typed: "Kyo"
         * isn't read in "kyou". Its own Latin letters are no reading of it: "偽の歌 (with Live Crew)" doesn't read as "Fake
         * Song Live", and its "Live" may be a guest's.
         */
        private val readBeside by lazy {
            rows.any { other ->
                other.name.any(Readings::isKana) && knownArtist(other, names) && other.lengthMs != null && sameLength(other, names) &&
                    (SongNames.words(reading(other.name)) - SongNames.words(other.name)).any(words::contains)
            }
        }

        fun rulesOut(row: Row): Boolean = !names.lookupCouldName(row.name) && (otherKanji(row) || readsOtherwise(row))

        /** Whether the row shares a kanji with one of the song's names, or reads as one does, or may. */
        fun shares(row: Row): Boolean =
            names.lookupCouldName(row.name) || row.titles.any { sharesKanji(kanjiOf(it)) } || words.isNotEmpty() && readsLike(row)

        /**
         * Each of the row's names in kanji none of which a store's kanji name has, beside a row or video by the artist
         * with one of the song's names: 共同渡過 isn't 今生今世, beside the artist's video 今生今世. A part in kana or Latin
         * letters may be a reading, so it decides nothing.
         */
        private fun otherKanji(row: Row): Boolean =
            kanjiNames.isNotEmpty() && row.titles.map(::kanjiOf).none { part -> part.isEmpty() || sharesKanji(part) } && namedBeside

        private fun sharesKanji(part: Set<Char>): Boolean = part.any { kanji -> kanjiNames.any { kanji in it } }

        /** A row in kana that reads as none of the song's words, beside one that reads with one: ジェラス beside 夜空のイヤリング. */
        private fun readsOtherwise(row: Row): Boolean = words.isNotEmpty() && row.name.any(Readings::isKana) && readBeside && !readsLike(row)

        private fun readsLike(row: Row): Boolean = readsLikeTitle(row.name, words, titleWords, ::reading)

        private fun reading(name: String): String = readings.getOrPut(name) { Readings.of(listOf(name), Script.JAPANESE).single().typed }
    }

    /**
     * A possible match can join whole words ("yozora no" for "yozorano") or shorten vowels ("toukyou" for
     * "Tokyo"). Only a word read as typed in another row can rule this row out. The dictionary sometimes joins
     * words, so try reading the parts on either side of a break between two kanji or two katakana, as in
     * ナツ and マツリ in ナツマツリ. This keeps "ame" inside "kamera" and "nomi" across "yoru no michi" from
     * counting as whole words. Hiragana isn't cut, so a word the dictionary reads that is the title's words run
     * together, なつのひ's "natsuno" for "Natsu no Hi", reads like it too.
     */
    private fun readsLikeTitle(name: String, words: Set<String>, titleWords: List<List<String>>, reading: (String) -> String): Boolean {
        val read = SongNames.wordList(reading(name))
        val joined = read.joinToString("")
        return words.any { word ->
            spells(word, read) || (word in joined || shortVowels(word) in shortVowels(joined)) && readInCuts(word, name, reading)
        } || read.any { part -> part.length >= READ_WORD && titleWords.any { runsTogether(part, it) } }
    }

    /**
     * Whether [name], cut in two where two kanji or two katakana meet, reads as [word] on either side. Each cut reads
     * the whole name again, so only the first cuts that [MOST_CUT_LETTERS] letters pay for are read. A word past them
     * is no word found: a name too long to cut says nothing of the title.
     */
    private fun readInCuts(word: String, name: String, reading: (String) -> String): Boolean =
        (1 until name.length).asSequence().filter { sameRun(name[it - 1], name[it]) }.take(MOST_CUT_LETTERS / name.length)
            .any { cut -> listOf(name.take(cut), name.drop(cut)).any { spells(word, SongNames.wordList(reading(it))) } }

    /** The kanji of [name], simplified, each as Japan writes it where Japan's form is another: [JAPANS_FORMS]. */
    private fun kanjiOf(name: String): Set<Char> = Readings.simplified(name).filter(Readings::isHan).map { JAPANS_FORMS[it] ?: it }.toSet()

    /** Romanized Japanese with each long vowel written short: "toukyou" as "tokyo", "tawaa" as "tawa". */
    private fun shortVowels(read: String): String = read.replace("ou", "o").replace(LONG_VOWEL, "$1")

    /** Whether [word] is some of [read]'s words whole, one after another, or is once each is written with its long vowels short. */
    private fun spells(word: String, read: List<String>): Boolean = joins(word, read) || joins(shortVowels(word), read.map(::shortVowels))

    /**
     * Whether [part], a word of a reading, is some of [title]'s words whole, one after another, as typed or with their long
     * vowels short, and one of them a word a reading can say something by: なつのひ's "natsuno" is "Natsu no" of "Natsu no
     * Hi", but 縄's "nawa" is only "Na wa" of "Kimi no Na wa", no more the title than "no" is.
     */
    private fun runsTogether(part: String, title: List<String>): Boolean {
        val short = shortVowels(part)
        return title.indices.any { from ->
            var typed = ""
            var shortened = ""
            var word = false
            title.subList(from, title.size).asSequence().takeWhile { shortened.length <= part.length }.any { next ->
                typed += next
                shortened += shortVowels(next)
                word = word || next.length >= READ_WORD
                word && (typed == part || shortened == short)
            }
        }
    }

    /** Whether [word] is some of [read]'s words whole, one after another: "yozorano" in "yozora no", not "nomi" in "yoru no michi". */
    private fun joins(word: String, read: List<String>): Boolean = read.indices.any { from ->
        var end = 0
        read.subList(from, read.size).asSequence().takeWhile { end < word.length && word.startsWith(it, end) }.forEach { end += it.length }
        end == word.length
    }

    /**
     * Whether a name may be cut between [one] and [next]: where two kanji or two katakana meet, 夏 and 祭りの夜, ナツ and
     * マツリ. Kana written in hiragana isn't cut, as はなし for "hana" or ため for "ame", nor where kana meets kanji, as のみち
     * after 夜.
     */
    private fun sameRun(one: Char, next: Char): Boolean =
        Readings.isHan(one) && Readings.isHan(next) || isKatakana(one) && isKatakana(next)

    private fun isKatakana(char: Char): Boolean = Character.UnicodeBlock.of(char) == Character.UnicodeBlock.KATAKANA

    private fun rowsBesideAnArtistVideo(
        rows: List<Row>, videos: List<Row>, names: Names, recording: RequestedRecording, metadata: MusicMetadata
    ): List<Row> {
        val ownVideo = videos.any { isOwnVideo(it, names) && safeVideoBesideAmbiguousSongs(it, metadata, names) &&
            keepsRequestedRecording(recording, it, video = true) }
        val ambiguous = indistinguishableCandidates(rows, metadata.linkLengthMs)
        return anotherScriptRows(rows, names, recording, metadata).filter { row ->
            !ownVideo || namesTitleInRow(row, names) || candidateName(row) !in ambiguous
        }
    }

    private fun hasNamedTake(rows: List<Row>, names: Names, recording: RequestedRecording): Boolean =
        // A row the song's name names, but that says it's a take, is the song's, not its studio recording: no row only known by its
        // artist and length takes its place, as the song may be written otherwise, and this one is the song by name.
        rows.any { (isTheSong(it, names) || isDeezerSong(it, names)) && keepsRequestedRecording(recording, it) && !unexpectedPart(it.titles, names) }

    private fun candidateName(row: Row) = row.candidateName

    private fun deezerSongRow(metadata: MusicMetadata, rows: List<Row>, names: Names, recording: RequestedRecording, disco: DiscoRequest): Row? {
        val ambiguous = indistinguishableCandidates(rows, metadata.linkLengthMs)
        val eligible = rows.filter { isDeezerSong(it, names) && keepsRequestedRecording(recording, it) && !isAnotherTake(it, names) &&
            !SongNames.saysAnotherVersion(it.name, metadata.title, metadata.artist) &&
            !SongNames.saysAnotherVersion(it.album, metadata.title, metadata.artist) }
        val byAlbum = eligible.filter { row -> names.deezerNames.any { name ->
            name.album.isNotBlank() && SongNames.same(name.album, row.album)
        } }.groupBy(::candidateName).mapNotNull { (name, group) -> group.singleOrNull()?.let { name to it.id } }.toMap()
        // A row that credits someone more than the link does, "Artist, Rapper", is their version when another row doesn't.
        val credited = maxOf(eligible.minOfOrNull { SongNames.artists(it.details.first()).size } ?: 0, SongNames.artists(metadata.artist).size)
        return eligible.firstOrNull { disco.allows(it) && SongNames.artists(it.details.first()).size <= credited &&
            (candidateName(it) !in ambiguous || byAlbum[candidateName(it)] == it.id) }
    }

    /** An explicit and a clean edition are one recording: the link's badge picks, or else the first. */
    private fun sourceEdition(rows: List<Row>, explicit: Boolean?) = rows.firstOrNull { it.explicit == explicit } ?: rows.first()

    /** The same name and second line. An explicit and a clean edition of one recording differ only by the badge. */
    private fun sameDisplayedRows(rows: List<Row>) = rows.map { it.name to it.details }.distinct().size == 1

    private fun anotherScriptRows(rows: List<Row>, names: Names, recording: RequestedRecording, metadata: MusicMetadata): List<Row> {
        val sourceLength = metadata.linkLengthMs
        val sameArtist = rows.filter { knownArtist(it, names) }
        val plausible = sameArtist.filter { plausibleInAnotherScript(it, names, recording) }
        val wantsLive = saysLive(metadata.title)
        val ambiguityRows = if (!wantsLive && names.takesOnAlbum.isEmpty() && names.corroboratingAlbum != null) {
            sameArtist.filterNot { isAnotherTake(it, names) }
        } else sameArtist
        val ambiguous = indistinguishableCandidates(ambiguityRows, sourceLength)
        val eligible = eligibleUntranslatedRows(plausible, rows, names, sourceLength)
        val byRelease = equivalentAlbumReleases(eligible, names, wantsLive)
        val byRequestedLive = if (wantsLive) uniqueLiveRows(eligible) else emptySet()
        return eligible.filter { row ->
            val name = candidateName(row)
            name !in ambiguous || row in byRelease || row in byRequestedLive
        }
    }

    private fun eligibleUntranslatedRows(plausible: List<Row>, rows: List<Row>, names: Names, sourceLength: Long?): List<Row> {
        val markedAliases = rows.filter { isAnotherTake(it, names) && Takes.saysAnotherTake(it.name, names.artists) != null }
            .map(::candidateName).toSet()
        return plausible.filter {
            fitsUntranslatedSong(it, names, sourceLength) && candidateName(it) !in markedAliases &&
                !unprovedSubstitution(it, plausible, rows, names, sourceLength)
        }
    }

    private fun plausibleInAnotherScript(row: Row, names: Names, recording: RequestedRecording): Boolean =
        row.id != null && row.id !in names.rejectedCandidates && isTheSongInAnotherScript(row, names) &&
            mayBe(recording, row)

    private fun fitsUntranslatedSong(row: Row, names: Names, sourceLength: Long?): Boolean {
        if (unprovedParenthesizedName(row, names)) return false
        if (names.ambiguousSourceEdition && !namesTitleInRow(row, names)) return false
        val edition = names.linkedEdition
        if (edition == null) return fitsSource(row, sourceLength)
        return fitsLinkedEdition(row, edition)
    }

    private fun unprovedParenthesizedName(row: Row, names: Names): Boolean {
        val alias = parenthesizedAlias(row.name) ?: return false
        if (!namedInAnotherScript(alias.first) || !SongNames.same(names.requestedTitle, alias.second)) return false
        return !catalogParenthesizedName(row, names)
    }

    private fun catalogParenthesizedName(row: Row, names: Names): Boolean {
        val (base, alias) = parenthesizedAlias(row.name) ?: return false
        if (!namedInAnotherScript(base) || !SongNames.same(names.requestedTitle, alias)) return false
        return names.titles.any { SongNames.same(it, base) } ||
            names.appleFound && SongNames.same(row.album, names.requestedTitle)
    }

    private fun uniqueLiveRows(eligible: List<Row>): Set<Row> =
        eligible.filter(::rowIsLive).groupBy(::candidateName).values.mapNotNull { it.singleOrNull() }.toSet()

    /** Keep the usual release beside a compilation when both carry the same unmarked studio take. */
    private fun equivalentAlbumReleases(rows: List<Row>, names: Names, live: Boolean): Set<Row> {
        if (live || !names.appleFound) return emptySet()
        return rows.groupBy(::candidateName).values.mapNotNull { group ->
            val primary = names.primaryEdition
            if (primary != null && group.size > 1) {
                val atPrimary = group.filter { fitsLinkedEdition(it, primary) }
                if (atPrimary.size == 1 && group.any { rowIsLive(it) != primary.live }) return@mapNotNull atPrimary.first()
            }
            val first = group.first()
            val length = first.lengthMs ?: return@mapNotNull null
            if (group.none { "best" in SongNames.words(it.album) }) return@mapNotNull null
            first.takeIf { group.size > 1 && group.all { !rowIsLive(it) && it.lengthMs == length } }
        }.toSet()
    }

    private fun unprovedSubstitution(row: Row, plausible: List<Row>, rows: List<Row>, names: Names, sourceLength: Long?): Boolean {
        if (sourceLength == null) return false
        val first = plausible.takeWhile { it !== row }.firstOrNull { !fitsSource(it, sourceLength) }
        // A live take's length says nothing of the studio recording's, nor the other way round.
        val conflict = rows.any { disprovesSongLength(it, names, sourceLength) && rowIsLive(it) == rowIsLive(row) } ||
            first != null && candidateName(first) != candidateName(row)
        if (!conflict) return false
        if (namesTitleInRow(row, names) || catalogParenthesizedName(row, names) || repeatsSourceTitle(row.name, names.requestedTitle)) return false
        val edition = names.linkedEdition
        return edition == null || rowIsLive(row) != edition.live ||
            first == null || !SongNames.same(SongNames.bareTitle(first.name), SongNames.bareTitle(row.name))
    }

    private fun namesTitleInRow(row: Row, names: Names): Boolean = row.titles.any { part ->
        names.titles.any { SongNames.same(it, part) || SongNames.same(it, SongNames.bareTitle(part)) }
    }

    /** The same Latin name twice, once with the other script and once with its reading. */
    private fun repeatsSourceTitle(row: String, title: String): Boolean {
        val parts = row.split(" - ", limit = 3)
        if (parts.size != 2) return false
        val native = parenthesizedAlias(parts.first()) ?: return false
        val reading = parenthesizedAlias(parts.last()) ?: return false
        if (!SongNames.same(native.first, title) || !SongNames.same(reading.first, title)) return false
        if (!namedInAnotherScript(native.second) || !reading.second.hasLatin()) return false
        return SongNames.same(Readings.of(listOf(native.second), Script.JAPANESE).single().typed, reading.second)
    }


    private fun indistinguishableCandidates(rows: List<Row>, sourceLength: Long?): Set<Pair<String, String>> = rows.filter { row ->
        row.id != null && fitsSource(row, sourceLength)
    }.groupBy(::candidateName).filterValues { group -> group.map(Row::id).distinct().size > 1 && !sameDisplayedRows(group) }.keys

    private fun matchingVideo(metadata: MusicMetadata, songs: List<Row>, videos: List<Row>, names: Names, recording: RequestedRecording, watchUrl: String, disco: DiscoRequest): Answer? {
        val known = videos.filter { isTheSongsVideo(it, names) && keepsRequestedRecording(recording, it, video = true) }
        val matching = if (known.any { disco.allows(it, video = true) }) known else {
            videos.filter { isTheSongsVideo(it, names, allowAlias = true) && keepsRequestedRecording(recording, it, video = true) }
        }
        val first = matching.firstOrNull { disco.allows(it, video = true) } ?: return null
        val artist = matching.firstOrNull { isOwnVideo(it, names) && disco.allows(it, video = true) && (it === first || sameVideoRecording(first, it, metadata, names)) }
            ?.id?.let { watchUrl + it }
        // A later lookup can use the artist's video to replace what an outage left it with.
        if (names.everyStore) return Answer(watchUrl + first.id, artistVideo = artist)
        if (artist != null) return Answer(artist, lasting = false)
        return fanVideoDuringOutage(songs, videos, matching, names, recording, watchUrl, disco)
    }

    private fun fanVideoDuringOutage(
        songs: List<Row>, videos: List<Row>, matching: List<Row>, names: Names, recording: RequestedRecording, watchUrl: String, disco: DiscoRequest
    ): Answer? {
        // A failed search may have lost a length, even if there is no song row.
        if (names.searchFailed) return null
        // A title can hide an unconfirmed name in brackets, as on a piano upload.
        val fans = matching.filterNot { names.lookupCouldName(unconfirmedVideoText(it.name, names)) }
        val fan = fans.firstOrNull { disco.allows(it, video = true) } ?: return Answer(null, final = false, lasting = false)
        // A lookup can prove a playable song in its length window, or a video that could be the artist's.
        val competingSong = !names.complete && songs.any { it.id != null && sameLength(it, names) }
        val competingVideo = videos.any { it.id != fan.id && it !in fans && couldBeOwnVideo(it, names, recording) }
        return Answer(watchUrl + fan.id, lasting = false, waitForNames = competingSong || competingVideo)
    }

    private fun couldBeOwnVideo(row: Row, names: Names, recording: RequestedRecording): Boolean {
        if (row.id == null || !keepsRequestedRecording(recording, row, video = true)) return false
        val channel = row.details.first().removeSuffix(" - Topic")
        val knownChannel = isOwnVideo(row, names)
        if (!knownChannel && !names.lookupCouldName(channel)) return false
        if (videoTitleMatches(row.name, names)) return true
        if (isAnotherVideoVersion(row.name, names) || !names.lookupCouldName(unconfirmedVideoText(row.name, names))) return false
        // Close videos can need both names. An artist's video may run long when one name is already known.
        val closeLength = row.lengthMs != null && sameLength(row, names)
        return knownChannel || closeLength || sameJapaneseVideoTitle(row.name, names)
    }

    private fun sameJapaneseVideoTitle(title: String, names: Names): Boolean {
        if (title.none(Readings::isKana)) return false
        val latin = names.titles.filter(String::hasLatin)
        if (latin.isEmpty()) return false
        val reading = Readings.of(listOf(title), Script.JAPANESE).single().typed
        return latin.any { SongNames.same(it, reading) }
    }

    /** What remains of the video's title, including brackets, after removing known names and tags. */
    private fun unconfirmedVideoText(title: String, names: Names): String {
        val known = names.titles.map(SongNames::withoutEditionTag) + names.artists.flatMap(SongNames::artistNames)
        val words = SongNames.words(title) - known.flatMap(SongNames::words).toSet() - VIDEO_TAGS
        val withoutNames = removeVideoNames(title, known.map(SongNames::normalize) + VIDEO_TAG_MARKS)
        return withoutNames.filter { it.code > 0x7f } + words.joinToString(" ")
    }

    /** Keep a recording note separate when an unbracketed guest credit runs up to it. */
    private fun keepNotesAfterGuests(name: String): String {
        val title = name.trim()
        val base = SongNames.bareTitle(title)
        if (base == title || !title.startsWith(base)) return name
        return SongNames.withoutFeaturing(base).trimEnd() + title.substring(base.length)
    }

    /** The songs or videos among [items] that play. */
    private fun playable(items: List<JSONObject>): List<Row> = items.map(::row).filter { it.id != null }

    /** The link's length can tell which recording it plays when a plain title left its recording off. */
    private fun namedLinkedEdition(metadata: MusicMetadata, items: List<JSONObject>, firstLength: Long?): Row? {
        val link = metadata.linkLengthMs ?: return null
        if (firstLength == null || kotlin.math.abs(firstLength - link) <= SAME_LENGTH_MS || !plainLinkedTitle(metadata)) return null
        val recording = requestedRecording(metadata)
        // An album of another take than a live one has none of its live rows.
        if (recording.onAlbum.any { it != Takes.Take.LIVE }) return null
        return playable(items).singleOrNull {
            keepsRerecording(recording, it.name, it.album) && sameRecordingLength(it.lengthMs, link) &&
                byTheArtist(metadata, it.details.first(), it.lengthMs) && SongNames.same(metadata.title, SongNames.bareTitle(it.name)) &&
                takeSaysLive(it.name) == true && liveAlbum(it.album, it.name, it.details.first()) &&
                !ofKaraoke(it.album, it.name, it.details.first())
        }
    }

    private fun saysLive(text: String): Boolean = Takes.saysLive(text)

    /**
     * [text], an album of [title] by [artist], says it's a live one: by a live note, "Live at ...", "Ao Vivo Em ...", an unplugged
     * concert's name, or a live word and nothing else, as "Live" and "En Vivo" are, which is almost always a live album. Not when
     * that's [title]'s own name too: "Live" on "Live" is a single named after its song, in wide letters, "ＬＩＶＥ",
     * or with a sign, "Live™", too, as "Live in Harmony" on "Live in Harmony - Single" is.
     */
    private fun liveAlbum(text: String, title: String, artist: String): Boolean {
        val album = Takes.withoutAddedSongs(text.trim()).lowercase(Locale.ROOT)
        if (Takes.albumVersions(album).isNotEmpty()) return false
        return saysLive(album) || Takes.hasUnpluggedTag(album) || Takes.namesUnpluggedShow(album, artist) ||
            (Takes.namesOnlyLive(album) || Takes.saysInConcert(album) || liveAlbumStarts.any(album::startsWith)) && !namedAfter(title, album)
    }

    /**
     * Whether [album] is the release of the song [title], by its name, with what Apple Music adds to it, " - Single", or without.
     * Either may name the song's guests.
     */
    private fun namedAfter(title: String, album: String): Boolean {
        fun letters(name: String) = SongNames.normalize(SongNames.narrowName(SongNames.bareTitle(SongNames.withoutFeaturing(name))))
        return letters(album.removeSuffix(" - single").removeSuffix(" - ep")) == letters(title)
    }

    /** A live album as a link names it, with its edition: "Hits (Live) (2019 Remaster)". */
    private fun liveRelease(album: String, title: String, artist: String): Boolean =
        liveAlbum(album, title, artist) || liveAlbum(SongNames.withoutEditionTag(album), title, artist)

    private val liveAlbumStarts = listOf("live at ", "live in ", "live from ")

    private fun MusicMetadata.requestsDisco(): Boolean = Takes.requestsDisco(title) || Takes.requestsDisco(album.orEmpty())

    /** A disco note can rule out opening its row, not using it as evidence. */
    private inner class DiscoRequest(metadata: MusicMetadata) {
        val named = metadata.requestsDisco()
        val title = metadata.title.takeIf { metadata.type == ItemType.TRACK && Takes.requestsDisco(it) }
            ?.let { albumKey(it, disco = true).takeIf(String::isNotEmpty) }
        val album = metadata.album?.takeIf(Takes::requestsDisco)?.let { albumKey(it, disco = true) }
        private val length = metadata.linkLengthMs

        fun sameTitle(name: String) = Takes.requestsDisco(name) && albumKey(name, disco = true) == title

        fun namesAlbum(name: String) = Takes.requestsDisco(name) && albumKey(name, disco = true) == album

        /** A native reply can list the single too. Only IDs on the requested mix count towards ambiguity. */
        fun localizedId(originals: Map<String, LocalizableRow>, proved: List<LocalizableRow>): String? {
            if (album != null) {
                val mixes = proved.filter { local ->
                    val time = originals.getValue(local.id).row.lengthMs ?: return@filter false
                    namesAlbum(local.row.album) && sameRecordingLength(local.row.lengthMs, time)
                }
                return mixes.map { it.id }.distinct().singleOrNull()
            }
            val id = proved.map { it.id }.distinct().singleOrNull() ?: return null
            return id.takeIf { allows(originals.getValue(id).row) && proved.any { allows(it.row) } }
        }

        fun marked(row: Row, video: Boolean = false): Boolean =
            Takes.namesDisco(row.name) || !video && Takes.namesDisco(row.album)

        fun allows(row: Row, video: Boolean = false): Boolean {
            if (title != null) return marked(row, video) || Takes.requestsDisco(row.name)
            if (named) return true
            if (!marked(row, video)) return true
            val wanted = length ?: return false
            return sameRecordingLength(row.lengthMs?.takeIf { it > 0 }, wanted)
        }

        /**
         * For a link that names no disco take, the row without the note that's nearest the link, within 3 seconds of it,
         * over a marked one listed first; not when a marked row is nearer. Only [allows]ed rows come here, and a marked
         * row is allowed only by the link's length, so there's always one.
         */
        fun unmarkedAsLong(rows: List<Row>): Row? {
            val unmarked = rows.filterNot(::marked)
            val wanted = length ?: return null
            fun away(row: Row) = row.lengthMs?.let { kotlin.math.abs(it - wanted) } ?: Long.MAX_VALUE
            val nearest = unmarked.filter { sameRecordingLength(it.lengthMs, wanted) }.minByOrNull(::away) ?: return null
            return nearest.takeIf { rows.filter(::marked).none { away(it) < away(nearest) } }
        }

        /** A song row whose own video, the same ID on the Videos tab, says it's a disco take the link isn't. */
        fun markedAsVideo(row: Row, videos: List<Row>): Boolean = !named && videos.any { it.id == row.id && !allows(it, video = true) }
    }

    /**
     * [onAlbum] is the takes only the link's album says it is: "Song" on "Hits (Live)". The studio recording has the same name,
     * and often lasts as long, so a row has to say one of them, by its name or its album.
     */
    private class RequestedRecording(
        val live: Boolean, val part: NumberedPart?, val title: String, val arrangement: Set<Takes.Take>?,
        val onAlbum: Set<Takes.Take> = emptySet(),
        /** That album's name, with how a song's own name says those takes. */
        val album: String = "",
        /** The link's album is known, and neither it nor the title says a take. */
        val studioAlbum: Boolean = false,
        /** The title says it's from a concert in a way that names no take, as "Song (MTV Unplugged)" does. */
        val notesAConcert: Boolean = false,
        /** The link's album says it's live in its own words, and not only by being unplugged. */
        val atAConcert: Boolean = false,
        /** The takes that any word of the title, or its album, can name. */
        val mayBeOn: Set<Takes.Take> = emptySet(),
        /** What the title says was done to its sound. Labels sell "Song (Sped Up)" next to the song. */
        val sounds: Set<String> = emptySet(),
        /** The song's own name, without the title's notes. */
        val name: String = ""
    )

    /** These labels name a new performance, even when it runs as long as the original. */
    private val rerecordingLabels = listOf("fromthefirsttake", "重生版")

    private class NumberedPart(val title: String, val number: String)

    private fun numberedPart(title: String): NumberedPart? {
        val text = title.trimEnd { it.isWhitespace() || it in TitleDelimiters.CLOSES || it == '»' }
        val number = text.takeLastWhile { it in '0'..'9' }
        val part = if (number.isEmpty()) romanPart(text) else partWithLabel(text.dropLast(number.length), number.trimStart('0').ifEmpty { "0" })
        return part?.takeUnless { inAFilmsTag(it.title) }
    }

    /**
     * Whether [text] ends within a tag that says what film or show the song is from, "Song (From Film", "Song [Show OST": its
     * parts aren't the song's.
     */
    private fun inAFilmsTag(text: String): Boolean {
        val opened = mutableListOf<Int>()
        text.forEachIndexed { at, letter ->
            if (letter in TitleDelimiters.OPENS) opened += at + 1 else if (letter in TitleDelimiters.CLOSES) opened.removeLastOrNull()
        }
        val tag = pieces(text.substring(opened.firstOrNull() ?: return false))
        return tag.firstOrNull() == "from" || tag.any { it in SOUNDTRACKS }
    }

    private fun partWithLabel(beforeNumber: String, number: String): NumberedPart? {
        val before = beforeNumber.trimEnd().removeSuffix(".")
        val label = before.takeLastWhile(Char::isLetter)
        if (!label.equals("part", ignoreCase = true) && !label.equals("pt", ignoreCase = true)) return null
        val name = before.dropLast(label.length).trimEnd { it.isWhitespace() || it in TitleDelimiters.OPENS || it in ",:«" }
        return NumberedPart(name, number)
    }

    // A localized title may spell the same part with a Unicode Roman numeral after its name.
    private fun romanPart(title: String): NumberedPart? {
        val numeral = title.lastOrNull() ?: return null
        if (numeral !in '\u2160'..'\u216B' && numeral !in '\u2170'..'\u217B') return null
        val before = title.dropLast(1)
        val number = Character.getNumericValue(numeral).toString()
        partWithLabel(before, number)?.let { return it }
        val separator = before.lastOrNull() ?: return null
        if (!separator.isWhitespace() && separator !in TitleDelimiters.OPENS) return null
        return NumberedPart(before.trimEnd { it.isWhitespace() || it in TitleDelimiters.OPENS }, number)
    }

    private fun requestedRecording(title: String, onAlbumOf: Set<Takes.Take> = emptySet()): RequestedRecording {
        val text = title.trim()
        return RequestedRecording(Takes.liveAtEnd(text), numberedPart(text), SongNames.normalize(text), liveArrangement(text),
            notesAConcert = Takes.notesAConcert(text), mayBeOn = Takes.looseTakes(text) + Takes.takesInTags(text) + onAlbumOf,
            sounds = Takes.sounds(text), name = SongNames.bareTitle(text))
    }

    /**
     * The same, with what the link's album says when its title says nothing. A word of the title that can be in a song's
     * own name, as in "Piano Man", only says the take it names.
     */
    private fun requestedRecording(link: MusicMetadata): RequestedRecording {
        val takes = link.album?.let { allTakesOf(it, link.title, link.artist) }.orEmpty()
        val named = requestedRecording(link.title, takes)
        val album = link.album?.takeIf { !saysATake(link.title) } ?: return named
        val onAlbum = takes - Takes.looseTakes(link.title)
        return RequestedRecording(named.live, named.part, named.title, named.arrangement, onAlbum, album + inSongsWords(onAlbum),
            studioAlbum = onAlbum.isEmpty() && album.isNotBlank(), notesAConcert = named.notesAConcert,
            atAConcert = Takes.Take.LIVE in onAlbum && !Takes.hasUnpluggedTag(album) && !Takes.namesUnpluggedShow(album.trim(), link.artist),
            sounds = named.sounds, name = named.name)
    }

    /** The [takes] an album says, as a song's own name would say them. */
    private fun inSongsWords(takes: Set<Takes.Take>): String = takes.mapNotNull(SAID_OF_A_SONG::get).joinToString("")

    /** [album]'s name with how its song's own would say its takes, so "Song" on "Hits (アンプラグド)" is "Song (Live)". */
    private fun albumInSongsWords(name: String, album: String, artist: String): String = album + inSongsWords(takesOf(album, name, artist))

    /**
     * Whether [title] says what only the link's album does: "Song (Live)" for "Song" on "Hits (Live)", but no take that's only a
     * word of the album's own name, as "Song (Live) (Instrumental)" does for "Song" on "Live Forever (Instrumental)".
     */
    private fun titledAsTheAlbum(wanted: RequestedRecording, link: MusicMetadata, title: String): Boolean =
        wanted.onAlbum.isNotEmpty() && SongNames.sameVersion(title, link.title, wanted.album) && saysOnlyTheAlbumsTakes(wanted, link, title)

    private fun saysOnlyTheAlbumsTakes(wanted: RequestedRecording, link: MusicMetadata, title: String): Boolean {
        val said = Takes.takesInTags(title) + if (saysLive(title)) setOf(Takes.Take.LIVE) else emptySet()
        val karaoke = if (karaokeAlbum(wanted.album)) setOf(Takes.Take.KARAOKE) else emptySet()
        return (said - wanted.onAlbum - Takes.looseTakes(link.title) - karaoke).isEmpty()
    }

    /** Whether a title says it's a take, and not only its album. */
    private fun saysATake(title: String): Boolean = saysLive(title) || Takes.saysAnotherTake(title) != null

    /**
     * Whether a name or its album says the takes the link's album does, when only that says some, and its album no more: not
     * "Hits (Acoustic) (Instrumental)" for "Hits (Acoustic)", nor the other way, though an album that's either is live and
     * acoustic alike when it's a concert unplugged, and only then: a studio session is no "Hits (Live at Wembley) (Acoustic)". A
     * name that says one itself may be on an album of remixes or covers, as "Song (Live)" on "Song (Remix)" is. When the link's
     * says none, "Hits", theirs says no other recording, as "Hits (Live)" does: remixes come with their original, and covers are
     * the artist's own. When it isn't known, the length tells most of them apart, but no "Hits (Instrumental)".
     */
    private fun isTheAlbumsTake(wanted: RequestedRecording, name: String, album: String, artist: String): Boolean {
        // A concert that both names say, as "(MTV Unplugged)", needs no album to say it too.
        val saidByBoth = if (wanted.notesAConcert && Takes.notesAConcert(name)) OF_A_CONCERT else emptySet()
        val theirs = allTakesOf(album, name, artist) - saidByBoth
        if (wanted.onAlbum.isEmpty()) return (theirs - WITH_ORIGINALS - Takes.looseTakes(name))
            .none { wanted.studioAlbum || it in AS_LONG_AS_THE_SONG && it !in wanted.mayBeOn }
        fun isSaid(take: Takes.Take) = namesTake(name, take) || take in theirs
        val (concert, others) = (wanted.onAlbum - saidByBoth).partition { it in OF_A_CONCERT }
        val more = theirs - wanted.onAlbum - if (concert.any { it in theirs }) OF_A_CONCERT else emptySet()
        val theirsToSay = if (wanted.atAConcert) concert - Takes.Take.ACOUSTIC else concert
        return (theirsToSay.isEmpty() || theirsToSay.any(::isSaid)) && others.all(::isSaid) &&
            Takes.looseTakes(name).containsAll(if (saysATake(name)) more - WITH_ORIGINALS else more)
    }

    /** The takes only [link]'s album says its song is, so a store may name another recording by the same name. */
    private fun takesByItsAlbum(link: MusicMetadata): Set<Takes.Take> =
        if (link.type == ItemType.TRACK) requestedRecording(link).onAlbum else emptySet()

    /**
     * Whether a row whose name can't be read against the link's says it's no other recording. An album such as "Karaoke Hits" can
     * be any collection, so only a link that names its own album is held to it.
     */
    private fun mayBe(wanted: RequestedRecording, row: Row): Boolean = keepsRerecording(wanted, row.name, row.album) &&
        (wanted.onAlbum.isEmpty() && !wanted.studioAlbum || isTheAlbumsTake(wanted, row.name, row.album, row.details.first()))

    /** A live remix asks for both labels. Neither the concert alone nor a different live arrangement will do. */
    private fun liveArrangement(title: String) = Takes.takesInTags(title).takeIf { Takes.Take.LIVE in it && it.size > 1 }

    private fun keepsRequestedRecording(wanted: RequestedRecording, name: String, album: String, artist: String, fullName: String = name): Boolean {
        val part = wanted.part?.number
        val keepsPart = part == null || part == (numberedPartBeforeNotes(name) ?: partOnAlbum(name, album))?.number
        if (wanted.arrangement != null && wanted.arrangement != rowTakes(fullName, album, artist, listOf(artist))) return false
        if (!keepsRerecording(wanted, fullName, album) || !wanted.sounds.containsAll(Takes.sounds(fullName, wanted.name))) return false
        return keepsPart && (!wanted.live || saysLive(name) || liveAlbum(album, name, artist)) && isTheAlbumsTake(wanted, name, album, artist)
    }

    private fun keepsRerecording(wanted: RequestedRecording, name: String, album: String): Boolean {
        val labels = SongNames.normalize("$name $album")
        return rerecordingLabels.none { it in labels && it !in wanted.title }
    }

    private fun partOnAlbum(name: String, album: String): NumberedPart? =
        numberedPartBeforeNotes(album)?.takeIf { SongNames.same(it.title, SongNames.bareTitle(name)) }

    private fun keepsRequestedRecording(wanted: RequestedRecording, row: Row, video: Boolean = false): Boolean =
        if (video) row.titles.any { keepsRequestedRecording(wanted, it, "", row.details.first(), fullName = row.name) }
        else keepsRequestedRecording(wanted, row.name, row.album, row.details.first())

    private fun anotherScriptRecording(rows: List<Row>, recording: RequestedRecording, names: Names, sourceLength: Long?): Row? {
        // A numbered song needs a known name with that part. A candidate can add a recording note after its number.
        if (recording.part != null) return rows.firstOrNull { row ->
            val part = numberedPartBeforeNotes(row.name)
            part != null && part.number == recording.part.number && names.titles.any { samePart(numberedPartBeforeNotes(it), part) }
        }
        val first = rows.firstOrNull() ?: return null
        if (recording.live && !keepsRequestedRecording(recording, first)) {
            val base = SongNames.bareTitle(first.name)
            return rows.singleOrNull { keepsRequestedRecording(recording, it) && SongNames.bareTitle(it.name) == base }
        }
        val chosen = takeAsLongAsLink(first, rows, sourceLength) ?: first
        return sourceEdition(rows.filter { sameDisplayedRows(listOf(chosen, it)) }, names.sourceExplicit)
    }

    /**
     * Rows known only by their artist and length that share a name in another script are takes of one song, as "소녀의 기도"
     * and "A girl's prayer (소녀의 기도)" are (Issue #983). A row shows its length to the second, so a take within a second
     * of the link is its recording, and the first, further off, another one: not the first for coming first.
     */
    private fun takeAsLongAsLink(first: Row, rows: List<Row>, sourceLength: Long?): Row? {
        val source = sourceLength ?: return null
        if (withinMs(first.lengthMs, source, SHOWN_LENGTH_MS)) return null
        val names = otherScriptNames(first)
        return rows.firstOrNull { row -> withinMs(row.lengthMs, source, SHOWN_LENGTH_MS) && otherScriptNames(row).any(names::contains) }
    }

    /**
     * When [song] is off the link's length by more than a second, a later take within a second that shares a name in
     * another script may credit the same artist in that script, which Apple's regional artist page can confirm by ID.
     */
    private suspend fun closerTakeByArtistId(
        song: Row, rows: List<Row>, names: Names, recording: RequestedRecording, disco: DiscoRequest, sourceLength: Long?
    ): Row {
        val source = sourceLength ?: return song
        val artistId = names.appleArtistId ?: return song
        if (withinMs(song.lengthMs, source, SHOWN_LENGTH_MS)) return song
        val shared = otherScriptNames(song)
        val candidates = rows.filter { closerTakeCandidate(it, shared, names, recording, disco, source) }
        val asked = Asked()
        val match = candidates.firstOrNull { artistAtHome(it.details.first(), artistId, asked) }
        if (match == null && asked.failed) names.complete = false
        return if (match == null) song
        else sourceEdition(candidates.filter { sameDisplayedRows(listOf(match, it)) }, names.sourceExplicit)
    }

    private fun closerTakeCandidate(
        row: Row, shared: Set<String>, names: Names, recording: RequestedRecording, disco: DiscoRequest, source: Long
    ): Boolean = row.id != null && row.id !in names.rejectedCandidates &&
        withinMs(row.lengthMs, source, SHOWN_LENGTH_MS) &&
        !knownArtist(row, names) &&
        otherScriptNames(row).any(shared::contains) &&
        !isAnotherTake(row, names) &&
        keepsRequestedRecording(recording, row) && disco.allows(row)

    /** The row's names in another script, as a whole and each half: "소녀의 기도" of "A girl's prayer (소녀의 기도)". */
    private fun otherScriptNames(row: Row): Set<String> =
        (row.titles + parenthesizedAlias(row.name)?.toList().orEmpty()).filter(::namedInAnotherScript).map(SongNames::normalize).toSet()

    /** An artist's video can name a store recording both ways, when its album and length also match. */
    private fun videoNamesSong(metadata: MusicMetadata, rows: List<Row>, videos: List<Row>, names: Names): Row? {
        if (rows.size < 2) return null
        val album = names.corroboratingAlbum ?: return null
        if (!plainLinkedTitle(metadata)) return null
        val title = SongNames.normalize(metadata.title)
        val aliases = videos.filter { isTheSongsVideo(it, names) && isOwnVideo(it, names) && it.lengthMs != null && sameLength(it, names) }
            .mapNotNull { video ->
                val halves = video.name.split(" - ").takeIf { it.size == 2 } ?: return@mapNotNull null
                val own = halves.indexOfFirst { SongNames.normalize(it) == title }
                halves.getOrNull(1 - own)?.let(SongNames::normalize)
            }.toSet()
        return rows.singleOrNull { SongNames.normalize(it.name) in aliases && sameAlbum(it.album, album) }
    }

    /** Keep an explicit title ahead of any inference from the length. */
    private fun plainLinkedTitle(metadata: MusicMetadata): Boolean {
        val title = SongNames.withoutEditionTag(metadata.title)
        return SongNames.bareTitle(title) == title.trim() && !SongNames.saysAnotherVersion(title, "", metadata.artist) &&
            numberedPart(title) == null
    }

    /** Compare the matched row with one alternate take of its own title, at the other known recording's time. */
    private fun linkedEditionInAnotherScript(first: Row, rows: List<Row>, edition: LinkedEdition?): Row? {
        if (edition == null || first !in rows || sameRecordingLength(first.lengthMs, edition.lengthMs)) return null
        val base = SongNames.bareTitle(first.name)
        val other = rows.singleOrNull { it !== first && SongNames.same(SongNames.bareTitle(it.name), base) } ?: return null
        if (!sameRecordingLength(other.lengthMs, edition.lengthMs)) return null
        val titleSaysLive = takeSaysLive(other.name) ?: return null
        if ((titleSaysLive || liveAlbum(other.album, other.name, other.details.first())) != edition.live) return null
        val firstMarked = rowIsLive(first) || SongNames.saysAnotherVersion(SongNames.withoutFeaturing(first.name), base, "")
        return other.takeIf { firstMarked != edition.live }
    }

    /** Read each note on its own so a guest credit cannot hide a later recording label. */
    private fun takeSaysLive(name: String): Boolean? {
        // A line break at the end that trimming leaves, U+0085, would stay after the bare title and hide its notes.
        val title = name.trim { it.isWhitespace() || it.isISOControl() }
        val base = SongNames.bareTitle(title)
        if (!title.startsWith(base)) return null
        var at = base.length
        var live = false
        while (at < title.length) {
            if (title[at].isWhitespace()) {
                at++
                continue
            }
            val bracket = TitleDelimiters.OPENS.indexOf(title[at])
            val end = takeNoteEnd(title, at, bracket) ?: return null
            val note = title.substring(at, end)
            val label = note.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)
            when {
                Takes.isLiveTag(label) && Takes.saysAnotherTake("($label)") == Takes.Take.LIVE -> live = true
                bracket >= 0 && SongNames.withGuests("", note).isNotBlank() && (at until end).none { takeDash(title, it) } -> Unit
                neutralTakeNote(label) -> Unit
                else -> return null
            }
            at = end
        }
        return live
    }

    private fun takeNoteEnd(title: String, at: Int, bracket: Int): Int? {
        if (bracket >= 0) return title.indexOf(TitleDelimiters.CLOSES[bracket], at + 1).takeIf { it != -1 }?.plus(1)
        if (!takeDash(title, at)) return null
        return (at + 1 until title.length).firstOrNull { takeDash(title, it) || title[it] in TitleDelimiters.OPENS } ?: title.length
    }

    private fun takeDash(title: String, at: Int): Boolean = title[at] in TitleDelimiters.DASHES &&
        title.getOrNull(at - 1)?.isWhitespace() == true && title.getOrNull(at + 1)?.isWhitespace() == true

    private fun neutralTakeNote(label: String): Boolean {
        if (label in neutralTakeLabels) return true
        val words = SongNames.words(label)
        return words.any { it in remasterLabels } && words.all { it in remasterLabels || it.length == 4 && it.all(Char::isDigit) }
    }

    private val neutralTakeLabels = setOf("mono", "stereo", "original", "album version")
    private val remasterLabels = setOf("remaster", "remastered", "remasterizado", "remasterizada")

    private fun rowIsLive(row: Row): Boolean = saysLive(row.name) || liveAlbum(row.album, row.name, row.details.first())

    /**
     * The one among [rows] that [pick] says the song is, each shown as "title | details". Their titles
     * are anyone's, and may say anything, so one far from all of the song's [lengthsMs] isn't taken: a few
     * seconds for a song, more for a video, which may open with more.
     */
    private suspend fun pickedFrom(search: ToPick, videos: Boolean): String? {
        val metadata = search.metadata
        val rows = if (videos) search.videos else search.songs
        val recording = requestedRecording(metadata)
        val disco = DiscoRequest(metadata)
        val part = recording.part
        // Keep the row numbers while omitting any names that local evidence already rules out.
        val offered = rows.map { it.takeIf { row -> disco.allows(row, video = videos) && keepsRequestedRecording(recording, row, video = videos) &&
            (if (videos) pickerMayKnowVideo(row, search) else row.id in search.songIds) &&
            (part == null || namesThePickedPart(part, row, videos)) } }
        if (offered.none { it != null }) return null
        val shown = offered.map { it?.let { row -> "${row.name} | ${row.details.joinToString(" • ")}" }.orEmpty() }
        val index = pick(metadata, shown, videos) ?: return null
        val row = offered.getOrNull(index) ?: return null
        val off = row.lengthMs?.let { length -> search.names.lengthsMs.minOfOrNull { kotlin.math.abs(it - length) } } ?: 0L
        return (search.watchUrl + row.id).takeIf { off <= if (videos) PICKED_VIDEO_LENGTH_MS else SAME_LENGTH_MS }
    }

    private fun pickerMayKnowVideo(row: Row, search: ToPick): Boolean {
        if (videoNamesDifferentRecording(row, search.names) || unexpectedPart(row.titles, search.names) || isOfAShorterConcert(row, search.metadata)) return false
        if (pickedVideoTakes(row.name, search.names).any { take -> search.names.titles.none { namesTake(it, take) } }) return false
        if (search.conflictingLengths.isNotEmpty()) {
            return knownVideoFitsSource(row, search.names, search.metadata.linkLengthMs, search.conflictingLengths)
        }
        if (requestedRerecordingVideo(row, search.metadata)) return true
        return videoTitleMatches(row.name, search.names, allowAlias = true) || explicitlyNamedVideo(row, search.names) ||
            !search.requiresNamedVideo && namedInAnotherScript(SongNames.bareTitle(row.name)) &&
            search.names.titles.none { namedInAnotherScript(SongNames.bareTitle(it)) }
    }

    private fun videoNamesDifferentRecording(row: Row, names: Names): Boolean =
        videoNamesDifferentEdition(row.name, names) || tooShortToBeTheSong(row, names)

    /** A video can give the artist, title and recording label in three different dash-delimited fields. */
    private fun namesVideoSource(row: Row, names: Names): Boolean = namesTitleInRow(row, names) ||
        row.name.split(" - ").any { field -> names.titles.any { SongNames.same(it, field) } }

    /** With a catalog recording to compare to, a video less than half as long cannot be the whole song. */
    private fun tooShortToBeTheSong(row: Row, names: Names): Boolean {
        val length = row.lengthMs ?: return false
        val recorded = names.lengthsMs.minOrNull() ?: return false
        return length < recorded / 2 && names.titles.none(::saysTake)
    }

    /**
     * Whether a video is too short for a link to a concert's song: a song has as many lengths as concerts, and one of
     * another is titled alike. A longer one can hold the applause.
     */
    private fun isOfAShorterConcert(video: Row, wanted: MusicMetadata): Boolean {
        val length = video.lengthMs ?: return false
        val linked = wanted.linkLengthMs ?: return false
        return isAConcerts(wanted) && linked - length > SAME_LENGTH_MS
    }

    /** A dash can introduce the title, not a take. "Artist - Short Hair" is not a short version. */
    private fun pickedVideoTakes(name: String, names: Names): Set<Takes.Take> {
        val parts = name.split(" - ", limit = 3)
        val title = parts.getOrNull(1)?.takeIf { right ->
            parts.size == 2 && names.titles.any { SongNames.same(SongNames.bareTitle(it), SongNames.bareTitle(right)) }
        }
        return Takes.takesInTags(title ?: name, names.artists, includeUnclearLive = false)
    }

    private fun requestedRerecordingVideo(row: Row, metadata: MusicMetadata): Boolean {
        val requested = SongNames.normalize(metadata.title)
        val candidate = SongNames.normalize(row.name)
        return rerecordingLabels.any { it in requested && it in candidate }
    }

    private fun namesTake(title: String, take: Takes.Take): Boolean = take in Takes.takesInTags(title) || take == Takes.Take.LIVE && saysLive(title)

    private fun explicitlyNamedVideo(row: Row, names: Names): Boolean = SongNames.titleNames(withoutShowCredit(row.name)).any { title ->
        val beforeCaption = withoutLyricsCaption(SongNames.bareTitle(title))
        val base = SongNames.bareTitle(beforeCaption).substringBefore('～')
        names.titles.any { known ->
            SongNames.sameVersion(known, title) || SongNames.same(known, base) ||
                samePart(numberedPartBeforeNotes(known), numberedPartBeforeNotes(title))
        }.let { it || sameLatinSpelling(base, names) || videoReadingMatches(base, names) } && !videoNamesDifferentEdition(title, names)
    }

    /** Read from the end so a long run of spaces before the caption is only read once. */
    private fun withoutLyricsCaption(title: String): String {
        val beforeVideo = title.beforeTrailingWord("video") ?: title
        return beforeVideo.beforeTrailingWord("lyrics") ?: title
    }

    private fun String.beforeTrailingWord(word: String): String? {
        val start = length - word.length
        if (start < 1 || !isPatternSpace(this[start - 1]) || !endsWith(word, ignoreCase = true)) return null
        return substring(0, start).trimEnd(::isPatternSpace)
    }

    private fun videoReadingMatches(title: String, names: Names): Boolean =
        title.isNotEmpty() && title.all { Character.UnicodeBlock.of(it) in KANA } &&
            names.romanizedJapanese?.let { SongNames.same(it, Readings.of(listOf(title), Script.JAPANESE).single().typed) } == true

    private fun namesThePickedPart(part: NumberedPart, row: Row, video: Boolean): Boolean {
        val names = if (video) row.titles else listOf(row.name)
        return names.any { samePart(part, numberedPartBeforeNotes(it)) } ||
            !video && samePart(part, partOnAlbum(row.name, row.album))
    }

    /**
     * The song as a video on YouTube, which YouTube Music plays too: e.g. one its artist put up but
     * never released. A video's title names more, "Artist - Song (Official Video)", so it counts when
     * it's the song's words, its artist's and nothing else but such tags; a remix or a live take has
     * words of its own and stays out.
     */
    private suspend fun searchVideosOnYouTubeMusic(metadata: MusicMetadata): List<JSONObject> {
        val body = YouTubeMusicApi.body().put("query", searchQuery(metadata)).put("params", YOUTUBE_MUSIC_VIDEOS)
        return fetchJson(YouTubeMusicApi.SEARCH_URL, body).listItems()
    }

    /** A YouTube Music search result: its video, its name, its second line split up, and its length when it says. */
    private class Row(val id: String?, val name: String, val details: List<String>, val lengthMs: Long?, val explicit: Boolean) {
        val album get() = details.getOrNull(1).orEmpty()
        val titles by lazy { SongNames.titleNames(name) }
        val candidateName by lazy { SongNames.normalize(name) to SongNames.normalize(details.first()) }
    }

    private fun row(item: JSONObject): Row {
        val columns = item.optJSONArray("flexColumns")?.objects()
            ?.map { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.text().orEmpty() }.orEmpty()
        val details = columns.getOrNull(1).orEmpty().split(" • ")
        val explicit = item.optJSONArray("badges")?.objects().orEmpty().any {
            it.optJSONObject("musicInlineBadgeRenderer")?.optJSONObject("icon")?.optString("iconType") == "MUSIC_EXPLICIT_BADGE"
        }
        return Row(
            item.optJSONObject("playlistItemData")?.nonBlankString("videoId"),
            columns.firstOrNull().orEmpty(), details, lengthMs(details.last()), explicit
        )
    }

    /** "4:46" or "1:02:03" as milliseconds, or null for anything else. */
    private fun lengthMs(text: String): Long? {
        val parts = text.trim().split(":").takeIf { it.size in 2..3 } ?: return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        return numbers.fold(0L) { total, part -> total * 60 + part } * 1000
    }

    /**
     * What a song goes by and how long it is. Apple Music names it in each store as it's written
     * there, so its Japanese, Korean and Chinese stores give 終わらない歌 for Owaranai Uta, 봄날 for
     * Spring Day and 松原みき for Miki Matsubara. Deezer can name a song row when its title and length match.
     */
    private class Names(
        val titles: Set<String>, val artists: Set<String>, var lengthsMs: List<Long>, private val japaneseTitle: String?,
        val requestedTitle: String, val requestedArtist: String,
        val linkedEdition: LinkedEdition?, val corroboratingAlbum: String?, var deezerNames: List<DeezerName>, val appleFound: Boolean,
        val appleIds: Set<Long>, val ambiguousSourceEdition: Boolean, val primaryEdition: LinkedEdition?,
        /** Whether Apple's editions as long as the link are all explicit, or all clean; null when not one or the other. */
        val sourceExplicit: Boolean?,
        /**
         * The takes an album Apple has the song on, or the link's own album, says it is: live, karaoke, a remix...
         * Each album says only its own take (Issue #1447, Issue #1552).
         */
        val takesOnAlbum: Set<Takes.Take>,
        /** A failed Apple search could have supplied a length. */
        val searchFailed: Boolean,
        /**
         * No store that could prove a row failed to answer: when one did, a name or a length that would have proved
         * the artist's own row may be missing. See [namesOf].
         */
        var complete: Boolean,
        private val failedLookups: Set<String>,
        /** The one album Apple has the song on, among its editions as long as the link, whoever it credits. */
        val editionAlbum: String?,
        /** The link's credit before its guests, when a row is credited to all of it, as one name: see [wholeCredit]. */
        val wholeCredit: String?,
        /** Apple Music's ID for the song's artist, used to confirm the artist's name in another store's script. */
        val appleArtistId: Long? = null, val requestedLengthMs: Long? = null
    ) {
        val rejectedCandidates: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        fun copyForDeezer() = withTitles(titles)

        fun withTitles(titles: Set<String>) = Names(titles, artists, lengthsMs, japaneseTitle, requestedTitle, requestedArtist, linkedEdition, corroboratingAlbum, deezerNames,
            appleFound, appleIds, ambiguousSourceEdition, primaryEdition, sourceExplicit, takesOnAlbum, searchFailed, complete, failedLookups, editionAlbum,
            wholeCredit, appleArtistId, requestedLengthMs)

        // A failed lookup can leave a name missing even where the names are complete, as for Lemon (Music Box).
        val everyStore get() = complete && failedLookups.isEmpty()

        fun lookupCouldName(text: String): Boolean =
            SongNames.storesWriting(text).any(failedLookups::contains) ||
                ("US" in failedLookups && SongNames.words(text).any { word -> word.any(Char::isLetter) })

        /** Apple, or Deezer, knows recordings of the song that differ in length: a live take may be one. */
        val severalRecordings get() = hasSeveralRecordings(lengthsMs)

        val wantedArtists by lazy { WantedArtists.of(artists, wholeCredit) }

        val artistKeys get() = wantedArtists.all

        val romanizedJapanese by lazy {
            japaneseTitle?.let { Readings.of(listOf(it), Script.JAPANESE).single().typed }
        }
    }

    private class LinkedEdition(val lengthMs: Long, val live: Boolean)

    private class DeezerName(val title: String, val artist: String, val lengthMs: Long, val album: String)

    /**
     * The song's [Names]. They're [Names.complete] unless a store that could still name it failed: a search, when no
     * store found the song; a lookup in the US store, which writes names in Latin letters, or in the store of the
     * country the song's names are written in, as YouTube Music writes its rows either way; or Deezer, when the length
     * isn't known elsewhere. Japan's lookup of a Korean song failing loses no name a row would have.
     */
    private suspend fun namesOf(metadata: MusicMetadata, wholeCredit: String?): Names {
        val titles = mutableSetOf(metadata.title)
        val artists = mutableSetOf(metadata.artist)
        var japaneseTitle: String? = null
        val search = AppleSearch()
        val found = appleSong(metadata, search, wholeCredit)
        val song = found?.song
        var linkedArtist = false
        // Every edition it has, as the album's take of a song is often a minute longer than the single's, and a
        // music app may have only the single's.
        val lengthsMs = found?.editions.orEmpty().mapNotNull { it.optLong("trackTimeMillis").takeIf { length -> length > 0 } }.toMutableList()
        var unanswered = emptySet<String>()
        song?.positiveLong("trackId")?.let { id ->
            // And by the US store's name, in Latin letters as YouTube Music writes it, when another store found it under a
            // name in another script: Japan's finds Lemon by 米津玄師, which only the US store names Kenshi Yonezu, as YouTube
            // Music does. One found in Latin letters, as Argentina's Owaranai Uta, has that name already. A store whose
            // search already turned the song up isn't asked again.
            // Found by the US store, its search has that name, so it isn't looked up either.
            val stores = namingStores(song)
            val elsewhere = found.translations ?: namesIn(stores, id, search.results)
            linkedArtist = namedByLinksArtist(elsewhere.mapNotNull { it.first }, metadata.artist)
            japaneseTitle = elsewhere[NAMING_STORES.indexOf("JP")].first?.optString("trackName")?.takeIf(String::isNotBlank)
            (listOf(song) + elsewhere.mapNotNull { it.first }).forEach {
                titles += it.optString("trackName").ifBlank { null } ?: return@forEach
                artists += it.optString("artistName").ifBlank { null } ?: return@forEach
            }
            unanswered = stores.zip(elsewhere).filter { it.second.second }.map { it.first }.toSet()
        }
        val homes = SongNames.storesWriting((titles + artists).joinToString(""))
        val album = found?.editions?.singleOrNull()?.takeIf {
            (matches(metadata, it.optString("trackName"), it.optString("artistName"), lengthMs = it.positiveLong("trackTimeMillis")) ||
                linkedArtist && SongNames.sameVersion(metadata.title, it.optString("trackName"), "")) &&
                fitsAppleLength(metadata, it)
        }?.nonBlankString("collectionName")
        // A later search can find the native credit without supplying the missing spelling YouTube uses.
        val searchFailed = search.asked.failed && (found == null || !artists.map(SongNames::normalize).containsAll(search.unconfirmed))
        val complete = !searchFailed && unanswered.none { it == "US" || it in homes }
        val ids = appleRecordingIds(metadata, found)
        return Names(
            titles, artists, lengthsMs, japaneseTitle, metadata.title, metadata.artist, linkedAppleEdition(metadata, found?.editions.orEmpty()), album,
            emptyList(), found != null, ids, hasAmbiguousSourceEdition(metadata, found), primaryEdition(metadata, found),
            explicitness(metadata, found?.editions.orEmpty()), albumTakes(metadata, found), searchFailed, complete, unanswered, editionAlbum(metadata, found), wholeCredit,
            song?.positiveLong("artistId"), metadata.linkLengthMs
        )
    }

    /**
     * The takes [album] says its songs are: live, by its name or a tag, or karaoke, a remix or another, by a tag. An
     * unplugged concert is both live and acoustic, as its rows may be tagged "(Live)", "(Unplugged)" or "(アンプラグド)".
     */
    private fun takesOf(album: String, title: String, artist: String): Set<Takes.Take> = Takes.albumVersions(album) + setOfNotNull(
        Takes.Take.LIVE.takeIf { liveAlbum(album, title, artist) || Takes.saysLiveOnAlbum(album) },
        Takes.Take.ACOUSTIC.takeIf { Takes.namesUnpluggedShow(album.trim(), artist) ||
            Takes.saysLiveOnAlbum(album) && Takes.Take.ACOUSTIC in Takes.takesInTags(Takes.withoutAddedSongs(album)) }
    )

    /**
     * [takesOf], and live too when a tag or the name before it says so beside another take, as "Hits (Live) (Instrumental)" and
     * "Live at Wembley (Instrumental)" do. Elsewhere a live remix is a remix, so a store's album of them excuses no live row.
     * Karaoke too when it only says it in its name.
     */
    private fun allTakesOf(album: String, title: String, artist: String): Set<Takes.Take> {
        val live = Takes.Take.LIVE in Takes.takesInTags(Takes.withoutAddedSongs(album), includeUnclearLive = false) ||
            liveAlbum(SongNames.bareTitle(album), title, artist)
        return takesOf(album, title, artist) +
            setOfNotNull(Takes.Take.LIVE.takeIf { live }, Takes.Take.KARAOKE.takeIf { ofKaraoke(album, title, artist) })
    }

    /** The takes the album of a link says. */
    private fun takesOfOwnAlbum(link: MusicMetadata): Set<Takes.Take> {
        val album = link.album.orEmpty()
        return takesOf(album, link.title, link.artist) + setOfNotNull(Takes.Take.KARAOKE.takeIf { ofKaraoke(album, link.title, link.artist) })
    }

    /** Whether [album] says its songs are karaoke in its name, "Karaoke Hits", and neither the song nor the artist is only named so. */
    private fun ofKaraoke(album: String, title: String, artist: String): Boolean =
        karaokeAlbum(album) && !karaokeAlbum(title) && !karaokeAlbum(artist)

    private fun primaryEdition(metadata: MusicMetadata, found: AppleSong?): LinkedEdition? {
        val song = found?.song ?: return null
        val title = song.optString("trackName")
        if (!matches(metadata, title, song.optString("artistName"), lengthMs = song.positiveLong("trackTimeMillis"))) return null
        val length = song.positiveLong("trackTimeMillis") ?: return null
        return LinkedEdition(length, saysLive(title) || liveAlbum(song.optString("collectionName"), title, song.optString("artistName")))
    }

    private fun hasAmbiguousSourceEdition(metadata: MusicMetadata, found: AppleSong?): Boolean {
        val length = metadata.linkLengthMs ?: return false
        return found?.editions.orEmpty().filter { sameRecordingLength(it.optLong("trackTimeMillis"), length) }
            .map { it.optLong("trackId") }.distinct().size > 1
    }

    private fun appleRecordingIds(metadata: MusicMetadata, found: AppleSong?): Set<Long> {
        val proved = found?.song?.takeIf { matches(metadata, it.optString("trackName"), it.optString("artistName"), lengthMs = it.positiveLong("trackTimeMillis")) }
        val provedLength = metadata.linkLengthMs ?: proved?.optLong("trackTimeMillis")
        val sourceId = proved?.positiveLong("trackId")
        return setOfNotNull(sourceId) + found?.editions.orEmpty().filter { edition ->
            proved != null && provedLength != null && sameRecordingLength(edition.optLong("trackTimeMillis"), provedLength) &&
                !SongNames.saysAnotherVersion(edition.optString("trackName"), metadata.title, metadata.artist) &&
                !SongNames.saysAnotherVersion(edition.optString("collectionName"), metadata.title, metadata.artist)
        }.mapNotNull { it.optLong("trackId").takeIf { id -> id > 0 } }.toSet()
    }

    /**
     * Song [id]'s row in each of [stores]: the one its search turned up, in [searched], or else its lookup there; and
     * whether that lookup failed.
     */
    private suspend fun namesIn(stores: List<String>, id: Long, searched: Map<String, List<JSONObject>>): List<Pair<JSONObject?, Boolean>> =
        coroutineScope {
            stores.map { store ->
                async {
                    val looking = Asked()
                    looking.answer { trackIn(id, store, searched) } to looking.failed
                }
            }.awaitAll()
        }

    private suspend fun trackIn(id: Long, store: String, searched: Map<String, List<JSONObject>>): JSONObject? =
        searched[store]?.firstOrNull { it.optLong("trackId") == id } ?: appleLookup(id, store)?.takeIf { it.optLong("trackId") == id }

    private fun fitsAppleLength(metadata: MusicMetadata, edition: JSONObject) =
        metadata.linkLengthMs?.let { sameRecordingLength(edition.optLong("trackTimeMillis"), it) } != false

    /** Only a matching edition can tell us the take. The link's own album counts too. */
    private fun albumTakes(metadata: MusicMetadata, found: AppleSong?): Set<Takes.Take> {
        val album = metadata.album.orEmpty()
        val takes = found?.editions.orEmpty().filter { fitsAppleLength(metadata, it) }.flatMap {
            takesOf(it.optString("collectionName"), it.optString("trackName"), it.optString("artistName"))
        }.toSet()
        return takes + takesOfOwnAlbum(metadata) +
            setOfNotNull(Takes.Take.LIVE.takeIf { liveRelease(album, metadata.title, metadata.artist) })
    }

    private fun editionAlbum(metadata: MusicMetadata, found: AppleSong?): String? = found?.editions.orEmpty()
        .filter { fitsAppleLength(metadata, it) }
        .map { it.nonBlankString("collectionName").orEmpty() }.distinctBy { albumKey(it) }.singleOrNull()?.takeIf(String::isNotBlank)

    /** How long Deezer says [metadata]'s song is, when its search has it. */
    private fun deezerLength(metadata: MusicMetadata, results: List<JSONObject>): Long? {
        fun artist(row: JSONObject) = row.optJSONObject("artist")?.optString("name").orEmpty()
        val source = metadata.linkLengthMs
        fun length(row: JSONObject) = row.positiveLong("duration")?.times(1000)?.takeIf { compatibleEdit(it, source) }
        val songs = results.filter { matches(metadata, MetadataParsers.deezerTitle(it), artist(it), lengthMs = durationMs(it)) }
        return byWholeCredit(metadata, songs, { length(it) != null }, ::artist).firstNotNullOfOrNull(::length)
    }

    private fun addDeezerLength(metadata: MusicMetadata, results: List<JSONObject>, lengths: MutableList<Long>) {
        if (lengths.isEmpty()) deezerLength(metadata, results)?.let(lengths::add)
    }

    private fun appleNamedArtist(metadata: MusicMetadata, names: Names): Boolean {
        val wanted = SongNames.artists(metadata.artist)
        return names.artists.any { artist -> SongNames.artists(artist).none(wanted::contains) }
    }

    /** Ask Deezer only after the names already known can't prove a row or the artist's own video. */
    private suspend fun addDeezerNames(metadata: MusicMetadata, names: Names, hasSongs: Boolean, ambiguous: Boolean) {
        val lengths = listOfNotNull(metadata.linkLengthMs) + names.lengthsMs
        val needArtist = hasSongs && (!appleNamedArtist(metadata, names) || !names.complete || ambiguous) && metadata.artist.isNotBlank()
        val needsLength = names.lengthsMs.isEmpty()
        if (!needArtist && !needsLength) return
        val trackSearch = Asked()
        val artistSearch = Asked()
        val (tracks, artists) = coroutineScope {
            val tracks = async { trackSearch.answer { searchDeezer(metadata) }.orEmpty() }
            val artists = async { if (needArtist) artistSearch.answer { searchDeezer("search/artist", metadata.artist) }.orEmpty() else emptyList() }
            tracks.await() to artists.await()
        }
        val foundLengths = names.lengthsMs.toMutableList()
        addDeezerLength(metadata, tracks, foundLengths)
        // Without another length, deezerNames keeps only lengths belonging to the identified artist and title.
        val knownLengths = (lengths + foundLengths).ifEmpty {
            tracks.map { it.optLong("duration").coerceAtLeast(0) * 1000 }
        }
        val first = artists.firstOrNull()
        val candidates = deezerNames(metadata, tracks, knownLengths, first)
        val sameArtist = if (candidates.isNotEmpty()) deezerArtistMatches(metadata.artist, first?.optString("name").orEmpty()) {
            withTimeoutOrNull(artistAliasTimeoutMs) { artistAliases(metadata.artist) }
        } else false
        if (sameArtist == null) names.complete = false
        names.deezerNames = if (sameArtist == true) candidates else emptyList()
        if (foundLengths.isEmpty()) foundLengths.addAll(names.deezerNames.map { it.lengthMs })
        names.lengthsMs = foundLengths
        if (trackSearch.failed || artistSearch.failed) names.complete = false
    }

    private fun deezerCollaboration(name: String): Boolean =
        name.any { it in ",+&" } || SongNames.artistNames(name).let { it.size != 1 || it.first() != name.trim() }

    private fun variousArtists(name: String) = "variousartists" in SongNames.artists(name)

    /** Only the asked title and artist were searched, so an empty name cannot identify an alternate artist. */
    private fun deezerNames(metadata: MusicMetadata, results: List<JSONObject>, lengths: List<Long>, first: JSONObject?): List<DeezerName> {
        val artistId = deezerArtistId(first) ?: return emptyList()
        return results.mapNotNull { result -> deezerName(metadata, result, lengths, artistId) }
    }

    private fun deezerArtistId(first: JSONObject?): Long? {
        val name = first?.optString("name").orEmpty()
        val artistId = first?.optLong("id") ?: 0
        if (artistId <= 0 || name.isBlank()) return null
        if (variousArtists(name) || deezerCollaboration(name)) return null
        return artistId
    }

    private fun deezerName(metadata: MusicMetadata, result: JSONObject, lengths: List<Long>, artistId: Long): DeezerName? {
        if (metadata.title.isBlank()) return null
        val title = MetadataParsers.deezerTitle(result)
        val credit = result.optJSONObject("artist")
        val artist = credit?.optString("name").orEmpty()
        val album = result.optJSONObject("album")?.optString("title").orEmpty()
        val length = durationMs(result)
        if (credit?.optLong("id") != artistId || variousArtists(artist)) return null
        if (length <= 0 || !compatibleEdit(length, metadata.linkLengthMs)) return null
        if (SongNames.saysAnotherVersion(title, metadata.title, metadata.artist) || SongNames.saysAnotherVersion(album, metadata.title, metadata.artist)) return null
        if (!SongNames.same(metadata.title, title) || lengths.none { sameRecordingLength(length, it) }) return null
        return DeezerName(title, artist, length, album)
    }

    private class AppleSearch {
        val asked = Asked()
        val results = java.util.concurrent.ConcurrentHashMap<String, List<JSONObject>>()
        val unconfirmed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    }

    /**
     * The song on Apple Music, by its name, or one of the same name and artist with a tag, as "(with
     * Delon)". A store may only have it in another script, as Argentina's has 夜に駆ける, so the US
     * store, which names it in Latin letters too, is asked when this one has no match or its search fails; and last,
     * at once, for a song named in Chinese, Japanese or Korean, the stores that name it as its own
     * country does, as only Taiwan's credits 光年之外 to 鄧紫棋, where the rest say G.E.M.
     */
    private suspend fun appleSong(metadata: MusicMetadata, search: AppleSearch, wholeCredit: String?): AppleSong? {
        val stores = listOf(country.takeIf { it.length == 2 }, "US").distinct()
        stores.firstNotNullOfOrNull { appleSong(metadata, it, search, wholeCredit) }?.let { return it }
        if ((metadata.title + metadata.artist).none { Character.UnicodeScript.of(it.code) in EAST_ASIAN }) return null
        return coroutineScope {
            (NAMING_STORES - stores.toSet()).map { store -> async { appleSong(metadata, store, search, wholeCredit) } }.awaitAll()
        }.firstNotNullOfOrNull { it }
    }

    /** The [song] Apple has, and all its [editions] in the same store: its album's take, its single's, its remasters. */
    private class AppleSong(val song: JSONObject, val editions: List<JSONObject>, val translations: List<Pair<JSONObject?, Boolean>>? = null)

    private fun namingStores(song: JSONObject): List<String> {
        val written = song.optString("trackName") + song.optString("artistName")
        return NAMING_STORES + listOfNotNull("US".takeIf { SongNames.storesWriting(written).isNotEmpty() })
    }

    private fun linkedAppleEdition(metadata: MusicMetadata, editions: List<JSONObject>): LinkedEdition? {
        val length = metadata.linkLengthMs ?: return null
        if (!plainLinkedTitle(metadata)) return null
        val named = editions.filter { matches(metadata, it.optString("trackName"), it.optString("artistName"), lengthMs = it.positiveLong("trackTimeMillis")) }
        if (named.size < 2) return null
        // An edition Apple lists without a length, as a live album's may be, is still another edition: the link's length
        // names the one that has it.
        val chosen = named.singleOrNull { sameRecordingLength(it.optLong("trackTimeMillis"), length) } ?: return null
        val title = chosen.optString("trackName")
        val album = chosen.optString("collectionName")
        if (!keepsRerecording(requestedRecording(metadata.title), title, album)) return null
        return LinkedEdition(chosen.optLong("trackTimeMillis"), saysLive(title) || liveAlbum(album, title, chosen.optString("artistName")))
    }

    /**
     * The song in [store]'s search, whose results are kept in [search], so its names there aren't looked up again. Of
     * those by its name, one by all of its credit, when a row or Apple has one, see [wholeCredit].
     */
    private suspend fun appleSong(
        metadata: MusicMetadata, store: String?, search: AppleSearch, wholeCredit: String? = null
    ): AppleSong? = search.asked.answer {
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", searchQuery(metadata))
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "10")
            .apply { store?.let { addQueryParameter("country", it) } }
            .build()
        val results = appleJson(url.toString()).optJSONArray("results")?.objects().orEmpty()
        search.results[store ?: "US"] = results
        val matched = results.filter { matches(metadata, it.optString("trackName"), it.optString("artistName"), lengthMs = it.positiveLong("trackTimeMillis")) }
        val whole = wholeCredit ?: wholeCredit(metadata, matched.filter { asLong(metadata, it) { song -> song.optLong("trackTimeMillis") } }.map { it.optString("artistName") })
        val named = byWholeCredit(matched, whole) { it.optString("artistName") }
        // With none named, any found by name were ruled out by all of the credit, and aren't taken back as loosely named:
        // "DC" is no name of an "AC/DC" song's. Nor, with all of it known as one name, is any credited to a part of it.
        val left = results.filterNot { it in matched || creditedToPartOf(metadata, it.optString("artistName"), whole) }
        val song = named.firstOrNull()
            ?: left.firstOrNull {
                looselyMatches(metadata, it.optString("trackName"), it.optString("artistName"), it.positiveLong("trackTimeMillis")) &&
                    !SongNames.saysAnotherVersion(it.optString("trackName"), metadata.title, metadata.artist)
            }
        if (song != null) return@answer AppleSong(song, listOf(song) + named.filter { it !== song })
        romanizedSong(metadata, left, search) ?: left.firstOrNull {
            fitsAppleLength(metadata, it)
        }?.takeUnless { inLatinLetters(metadata, it) } // Already checked every store for this recording.
            ?.takeIf { namedAtHome(metadata, it, search.results) }?.let { AppleSong(it, listOf(it)) }
    }

    /** Title and duration narrow the search. Only the same track or artist in another store can confirm the credit. */
    private suspend fun romanizedSong(metadata: MusicMetadata, left: List<JSONObject>, search: AppleSearch): AppleSong? {
        for (candidate in left) {
            if (!inLatinLetters(metadata, candidate)) continue
            val id = candidate.positiveLong("trackId") ?: continue
            val names = namesIn(namingStores(candidate), id, search.results)
            val profile = Asked()
            if (namedByLinksArtist(names.mapNotNull { it.first }, metadata.artist) || artistAtHome(metadata.artist, candidate, profile)) {
                return AppleSong(candidate, listOf(candidate), names)
            }
            // A store that didn't answer may have the only credit in the link's script. Try again later.
            if (profile.failed || names.any { it.second }) {
                search.asked.failed = true
                search.unconfirmed.add(SongNames.normalize(candidate.optString("artistName")))
            }
        }
        return null
    }

    /**
     * Whether [song], under other names, is [metadata]'s: what the store of the country that writes
     * those names calls it, as Korea's calls ILLIT's You're Under Arrest 체포하겠어, by 아일릿.
     */
    private suspend fun namedAtHome(metadata: MusicMetadata, song: JSONObject, searched: Map<String, List<JSONObject>>): Boolean {
        val store = SongNames.homeStore(metadata.title + metadata.artist) ?: return false
        val id = song.optLong("trackId")
        val home = trackIn(id, store, searched) ?: return false
        // As the rows go by, so "コルボランタン" is no lead of "偽バンド feat. コルボラン" (Issue #1388).
        return SongNames.same(home.optString("trackName"), metadata.title) && SongNames.sameArtist(home.optString("artistName"), metadata.artist)
    }

    /**
     * Whether [song] is [metadata]'s, named in Latin letters where it's given in another script, as
     * Korea's store names ILLIT 아일릿: the same title, by an artist the store writes otherwise, and as long.
     */
    private fun inLatinLetters(metadata: MusicMetadata, song: JSONObject): Boolean {
        val lengthMs = metadata.linkLengthMs ?: return false
        return SongNames.artists(metadata.artist).isNotEmpty() && !metadata.artist.hasLatin() && SongNames.sameVersion(metadata.title, song.optString("trackName"), "") &&
            kotlin.math.abs(song.optLong("trackTimeMillis") - lengthMs) <= SAME_RECORDING_LENGTH_MS
    }

    /** A store can lack the song but still name the same artist. Its page can say 高橋洋子 where its credit says Yoko Takahashi. */
    private suspend fun artistAtHome(artist: String, song: JSONObject, asked: Asked): Boolean =
        song.positiveLong("artistId")?.let { artistAtHome(artist, it, asked) } == true

    private suspend fun artistAtHome(artist: String, id: Long, asked: Asked): Boolean {
        val profiles = coroutineScope { SongNames.storesWriting(artist).map { store -> async { asked.answer { appleLookup(id, store) } } }.awaitAll() }
        return profiles.filterNotNull().any { namesArtist(it, id, artist) }
    }

    private fun namesArtist(profile: JSONObject, id: Long, artist: String): Boolean {
        if (profile.optLong("artistId") != id) return false
        val leads = leadArtists(artist)
        if (SongNames.normalize(profile.optString("artistName")) in leads) return true
        val url = profile.optString("artistLinkUrl").toHttpUrlOrNull() ?: return false
        val path = url.pathSegments
        return url.host == "music.apple.com" && path.size == 4 && path[1] == "artist" && path.last() == id.toString() &&
            SongNames.normalize(path[2]) in leads
    }

    private suspend fun appleLookup(id: Long, store: String): JSONObject? {
        val url = "https://itunes.apple.com/lookup".toHttpUrl().newBuilder()
            .addQueryParameter("id", id.toString())
            .addQueryParameter("country", store)
            .build()
        return appleJson(url.toString()).optJSONArray("results")?.optJSONObject(0)
    }

    /**
     * Apple's answer at [url]. A store that doesn't exist, as Iran's or Cuba's, is answered 400: a store with
     * nothing, as that is no failure that asking again would mend.
     */
    private suspend fun appleJson(url: String): JSONObject = try {
        fetchJson(url)
    } catch (e: ServiceApis.ServiceException) {
        if (e.code != HTTP_BAD_REQUEST) throw e
        JSONObject()
    }

    /** The stores asked for a song's names, and whether one of them failed to answer. */
    private class Asked {
        @Volatile
        var failed = false

        /** [lookUp]'s answer, or null when it failed, so one of many asked at once doesn't sink the rest; which is kept in [failed]. */
        suspend fun <T> answer(lookUp: suspend () -> T?): T? = try {
            lookUp()
        } catch (_: IOException) {
            failed = true
            null
        } catch (_: JSONException) {
            failed = true
            null
        }
    }

    /** As long as the song, or one of its editions, give or take what another release of it adds; true when either isn't known. */
    private fun sameLength(row: Row, names: Names): Boolean {
        val length = row.lengthMs ?: return true
        return names.lengthsMs.isEmpty() || names.lengthsMs.any { kotlin.math.abs(length - it) <= SAME_LENGTH_MS }
    }

    /** A song result, "Name | Artist • Album • 4:46", under any of the song's names, by any of its artist's. */
    private fun isTheSong(row: Row, names: Names): Boolean {
        if (row.id == null) return false
        val named = row.titles.any { name ->
            val album = albumInSongsWords(name, row.album, row.details.first())
            names.titles.any { SongNames.sameVersion(it, name, album) }
        }
        val by = knownArtist(row, names)
        return named && by && sameLength(row, names)
    }

    /** Deezer's searched name proves only a song row of the same title, artist and recording length. */
    private fun isDeezerSong(row: Row, names: Names): Boolean = row.id != null && names.deezerNames.any {
        (SongNames.same(it.title, row.name) || it.album.isNotBlank() && SongNames.same(it.album, row.album) &&
            row.titles.any { name -> SongNames.same(it.title, name) }) &&
            SongNames.artists(row.details.first(), names.wholeCredit).any(SongNames.artists(it.artist, names.wholeCredit)::contains) &&
            sameRecordingLength(row.lengthMs, it.lengthMs)
    }

    /** A credit can put two known names together, as "G.E.M. 鄧紫棋"; both whole names must be known, and a longer one is no two names. */
    private fun knownArtist(row: Row, names: Names, credit: String = row.details.first()): Boolean {
        fun known(name: String) = sharesLead(name, names.wholeCredit, names.wantedArtists, allowScriptExcuse(names.requestedLengthMs, row.lengthMs))
        if (known(credit)) return true
        return credit.length <= MOST_LETTERS_IN_TWO_NAMES && credit.indices.filter { credit[it].isWhitespace() }.any { at ->
            known(credit.substring(0, at)) && known(credit.substring(at + 1))
        }
    }

    private fun numberedPartBeforeNotes(title: String): NumberedPart? = numberedPart(title) ?: numberedPart(SongNames.bareTitle(title))

    /** The same title can spell its number with Part or Pt. */
    private fun samePart(wanted: NumberedPart?, other: NumberedPart?): Boolean =
        wanted != null && other != null && wanted.title.isNotEmpty() && wanted.number == other.number && SongNames.same(wanted.title, other.title)

    /**
     * A song result named in non-Latin letters ("残酷な天使のテーゼ - Zankoku na Tenshi no
     * Thesis" for "A Cruel Angel's Thesis"), or a Latin spelling of a known title. Its artist is the song's
     * and it is within three seconds of a known recording.
     */
    private fun isTheSongInAnotherScript(row: Row, names: Names): Boolean =
        anotherScriptSong(row, names) && !isAnotherTake(row, names)

    /** [isTheSongInAnotherScript] before ruling out another take, so an off-length take still flags a conflicting length. */
    private fun anotherScriptSong(row: Row, names: Names): Boolean {
        val length = row.lengthMs ?: return false
        if (row.id == null || names.lengthsMs.none { kotlin.math.abs(length - it) <= SAME_RECORDING_LENGTH_MS }) return false
        if (row.name.none { it.isLetter() && it.code > 0x7f }) return false
        // A guest says nothing of how it's written: "Other (feat. 강승원)" is named in Latin.
        val anotherScript = namedInAnotherScript(SongNames.withoutFeaturing(row.name))
        if (!anotherScript && !sameLatinSpelling(row.name, names)) return false
        return knownArtist(row, names)
    }

    /**
     * [row] says it's a live, karaoke or other take, by a tag or by the live album it's on, and nothing says the song is that
     * take: not its names, nor the albums Apple has it on. An album or a name says only its own take: one of the karaoke
     * lets no remix in, and a live album lets no karaoke in (Issue #1447, Issue #1552). A live take may be as long as the
     * studio's, a karaoke one always is, so its length shows nothing; but where Apple knows recordings of different lengths,
     * a live row may be one of them.
     */
    private fun isAnotherTake(row: Row, names: Names): Boolean {
        // One half can name the song while the other says it is part two.
        if (unexpectedPart(row.titles, names)) return true
        val album = row.album
        val artist = row.details.first()
        val takes = rowTakes(row.name, album, artist, names.artists + artist)
        liveArrangement(names.requestedTitle)?.let { return it != takes }
        return takes.any { take ->
            take !in names.takesOnAlbum && names.titles.none { excusesTake(it, take) } && (take != Takes.Take.LIVE || !names.severalRecordings)
        }
    }

    private fun rowTakes(name: String, album: String, artist: String, artists: Collection<String>): Set<Takes.Take> {
        val albumLive = liveAlbum(album, name, artist)
        val tags = Takes.takesInTags(name, artists)
        val karaoke = (albumLive || Takes.Take.LIVE in tags) && karaokeAlbum(album)
        return tags + Takes.albumVersions(album) + setOfNotNull(Takes.Take.LIVE.takeIf { albumLive }, Takes.Take.KARAOKE.takeIf { karaoke })
    }

    /** A loose "Remix" excuses only a remix. A word such as "mix" alone still leaves the kind open. */
    private fun excusesTake(title: String, take: Takes.Take): Boolean {
        val tags = Takes.takesInTags(title)
        if (take == Takes.Take.LIVE) return saysLive(title) && (tags - Takes.Take.LIVE).isEmpty()
        if ((tags - Takes.Take.LIVE).isNotEmpty()) return take in tags
        val loose = Takes.looseTakes(title)
        return take in loose || loose.isEmpty() && Takes.saysAnotherVersionBesidesLive(title)
    }

    /** A title with a tag, or a word, that says it's a take of the song and not the song itself, in any script. */
    private fun saysTake(title: String): Boolean =
        saysLive(title) || Takes.saysAnotherTake(title) != null || Takes.saysAnotherVersionBesidesLive(title)

    private fun namedInAnotherScript(name: String): Boolean =
        name.codePoints().filter(Character::isLetter).anyMatch { Character.UnicodeScript.of(it) !in NO_OTHER_SCRIPT }

    /** A Latin title can use another spelling of the same whole title, including a title the Japanese store names. */
    private fun sameLatinSpelling(title: String, names: Names): Boolean {
        val latin = title.lowercase(Locale.ROOT)
        val withO = latin.replace('ø', 'o')
        val writtenOut = latin.replace("ø", "oe").replace("ō", "ou").replace("ū", "uu").replace("ü", "ue")
        // A row named only by its credit leaves a blank spelling, which is no title: it would match a blank one.
        val spellings = listOf(withO, writtenOut).filter { it != latin }.flatMap { listOf(it, withoutLatinCredit(it)) }.filter(String::isNotBlank).distinct()
        if (names.titles.any { known -> spellings.any { SongNames.same(known, it) } }) return true
        val macron = 'ō' in latin || 'ū' in latin
        return macron && names.romanizedJapanese?.let { known -> spellings.any { SongNames.same(known, it) } } == true
    }

    /** A guest or a TV anime theme credit can follow the written-out Latin name. */
    private fun withoutLatinCredit(title: String): String {
        val open = title.lastIndexOf('(')
        if (open < 1 || !title.endsWith(')')) return title
        if (!title[open - 1].isWhitespace()) return title
        val credit = title.substring(open + 1, title.lastIndex)
        if (')' in credit) return title
        val guest = credit.startsWith("with ") && credit.drop("with ".length).isNotBlank()
        val theme = credit.startsWith("tv anime \"") && credit.endsWith("\" opening theme")
        return if (guest || theme) title.substring(0, open) else title
    }

    /**
     * A video result, "Title | Channel • 1.2M views • 3:45", that plays the song: one of its names in
     * the title, nothing in it saying it's another version, e.g. a cover or karaoke, and its artist
     * the one who put it up, or named in the title of one as long as the song, e.g. with its lyrics.
     * Its title says nothing else but such tags outside brackets, so "Perfect Day" isn't "Perfect";
     * what's in them, "(終わらない歌 An Endless Song)", is what it's called elsewhere or said of it.
     */
    private fun isTheSongsVideo(row: Row, names: Names, allowAlias: Boolean = false): Boolean {
        if (row.id == null || !videoTitleMatches(row.name, names, allowAlias)) return false
        // A channel is the artist's own by its whole name, maybe with what YouTube adds to one:
        // "Band - Topic", "BandVEVO".
        return isOwnVideo(row, names) || names.artists.any { artistIn(it, row.name) } && row.lengthMs != null && names.lengthsMs.isNotEmpty() && sameLength(row, names)
    }

    private fun videoTitleMatches(title: String, names: Names, allowAlias: Boolean = false): Boolean {
        if (names.titles.none { titleIn(it, title) && videoAsLiveAs(it, title, names) }) return false
        if (isAnotherVideoVersion(title, names) || unexpectedPart(listOf(title), names)) return false
        val said = names.titles.flatMap { SongNames.words(SongNames.withoutEditionTag(it)) } + names.artists.flatMap(SongNames::words)
        val outside = outsideBrackets(title)
        val rest = SongNames.words(outside) - said.toSet() - VIDEO_TAGS
        if (rest.any { !YEAR.matches(it) }) return false
        // Nor anything in another script, which has no words to tell apart: "桜の雨" isn't "桜". Named
        // both ways, "プラスティック・ラブ - Plastic Love", the other way is the song's name too.
        val known = names.titles.map { SongNames.normalize(SongNames.withoutEditionTag(it)) }
        val bothWays = SongNames.titleNames(outside.trim()).drop(1).takeIf { halves -> halves.any { SongNames.normalize(it) in known } }.orEmpty()
        val written = (known + bothWays.map(SongNames::normalize) +
            names.artists.flatMap(SongNames::artistNames).map { SongNames.normalize(SongNames.withoutArticle(it)) } + VIDEO_TAG_MARKS)
        return removeVideoNames(outside, written).none { it.code > 0x7f } || repeatsBilingualTitle(title, names) ||
            allowAlias && repeatsParenthesizedTitle(title, names)
    }

    /**
     * The video [title] is live when [name], one of the song's, is. A live word in the song's own name or its band's says
     * nothing of a concert: "Live Forever" isn't "Live Forever (Live)", nor is Live's "Live - Song" their "Song (Live)".
     */
    private fun videoAsLiveAs(name: String, title: String, names: Names): Boolean {
        fun liveWords(text: String) = SongNames.wordList(text).count(SongNames.liveWords::contains)
        val credits = names.artists.map(SongNames::normalize)
        val named = liveWords(SongNames.bareTitle(name)) + title.split(" - ").filter { SongNames.normalize(it) in credits }.sumOf(::liveWords)
        return named == 0 || !saysLive(name) || saysLive(title) || liveWords(title) > named
    }

    /** A store's bracketed alias proves a video only when both whole names and both credits agree. */
    private fun repeatsParenthesizedTitle(title: String, names: Names): Boolean {
        val parts = title.split(',', '，', limit = 3)
        if (parts.size != 2) return false
        val artist = aliasText(names.requestedArtist)
        val credited = parts.map { part ->
            val pair = part.split(" - ", limit = 2)
            if (pair.size != 2 || !aliasText(pair[0]).equals(artist, ignoreCase = true)) return false
            aliasText(pair[1])
        }.toSet()
        val requested = aliasText(names.requestedTitle)
        return names.titles.any { name ->
            val pair = parenthesizedAlias(name) ?: return@any false
            val native = aliasText(pair.first)
            val alias = aliasText(pair.second)
            native != alias && alias == requested && setOf(native, alias) == credited &&
                plainVideoNameMatches(native, names) && plainVideoNameMatches(alias, names)
        }
    }

    /** Ask the ordinary video check about each name alone, with the requested title still known. */
    private fun plainVideoNameMatches(name: String, names: Names): Boolean {
        val plain = names.withTitles(setOf(names.requestedTitle, name))
        return videoTitleMatches("${names.requestedArtist} - $name", plain)
    }

    private fun aliasText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()

    private fun parenthesizedAlias(name: String): Pair<String, String>? {
        val text = name.trim()
        val open = text.indexOfFirst { it == '(' || it == '（' }
        if (open <= 0) return null
        val close = if (text[open] == '(') ')' else '）'
        if (!text.endsWith(close)) return null
        val native = text.substring(0, open).trim()
        if (aliasText(native).any { it in ALIAS_BRACKETS }) return null
        val alias = text.substring(open + 1, text.lastIndex).trim()
        val nested = alias.indexOfFirst { it == '(' || it == '（' }
        val plain = if (nested < 0) alias else {
            val end = if (alias[nested] == '(') ')' else '）'
            if (!alias.endsWith(end)) return null
            val note = aliasText(alias.substring(nested + 1, alias.lastIndex)).lowercase(Locale.ROOT)
            if (note !in NEUTRAL_ALIAS_WORDS) return null
            alias.substring(0, nested).trim()
        }
        if (plain.isEmpty() || aliasText(plain).any { it in ALIAS_BRACKETS }) return null
        return native to plain
    }

    /** The video repeats the artist before each store name. Compare whole names, so 愛 can't explain 愛愛. */
    private fun repeatsBilingualTitle(title: String, names: Names): Boolean {
        val parts = title.split(',', '，', limit = 3)
        if (parts.size != 2) return false
        val artists = names.artists.map(SongNames::normalize).toSet()
        val first = creditedVideoTitle(parts[0], artists) ?: return false
        val second = creditedVideoTitle(parts[1], artists) ?: return false
        val inAnotherScript = listOf(first, second).partition(::namedInAnotherScript)
        val latin = inAnotherScript.second.singleOrNull()?.takeIf(String::hasLatin) ?: return false
        val other = inAnotherScript.first.single()
        val titles = setOf(SongNames.normalize(latin), SongNames.normalize(other))
        return names.titles.any { name ->
            val pair = name.split(" - ", limit = 3).map(String::trim)
            pair.size == 2 && pair.map(SongNames::normalize).toSet() == titles && pair.none(::isVideoTitleTag)
        }
    }

    private fun creditedVideoTitle(part: String, artists: Set<String>): String? {
        val (credit, title) = part.split(" - ", limit = 2).takeIf { it.size == 2 } ?: return null
        return title.trim().takeIf { SongNames.normalize(credit) in artists }
    }

    private fun isVideoTitleTag(name: String): Boolean {
        // Read a dash half as a note before treating it as a name, even when the store put it first.
        val asTag = "Song ($name)"
        return SongNames.withoutEditionTag(asTag) != asTag || Takes.saysAnotherTake(asTag) != null
    }

    private fun isAnotherVideoVersion(name: String, names: Names): Boolean {
        val artists = names.artists.joinToString(" ")
        val unfeatured = SongNames.withoutFeaturing(name)
        return videoNamesDifferentEdition(name, names) || names.titles.all { title ->
            SongNames.saysAnotherVersion(name, title, artists) ||
                SongNames.saysAnotherVersion(unfeatured, withoutGuestsUnsaid(title, unfeatured), artists)
        }
    }

    /** A song's [title] without the guests a [video] doesn't name: "(feat. Little Mix)" makes no "(Club Mix)" the song's. */
    private fun withoutGuestsUnsaid(title: String, video: String): String {
        val guests = SongNames.words(SongNames.withGuests("", title)) - "feat"
        return if (SongNames.words(video).containsAll(guests)) title else SongNames.withoutFeaturing(title)
    }

    private fun videoNamesDifferentEdition(name: String, names: Names): Boolean {
        val notes = Takes.videoRecordingNotes(name)
        if (notes.isEmpty()) return false
        val namedRerecording = "thefirsttake" in notes && "fromthefirsttake" in SongNames.normalize(names.requestedTitle)
        val unproved = if (namedRerecording) notes - "thefirsttake" else notes
        return unproved.isNotEmpty() && names.titles.none { Takes.videoRecordingNotes(it).containsAll(unproved) }
    }

    /** A show called ライブ does not make its theme a live recording. Keep separate recording notes. */
    private fun withoutShowCredit(title: String): String = SHOW_CREDIT.replace(title, " ").trim()

    private fun removeVideoNames(title: String, names: List<String>): String =
        names.filter(String::isNotEmpty).sortedByDescending(String::length)
            .fold(SongNames.normalize(title)) { left, name -> left.replace(name, "") }

    private fun isOwnVideo(row: Row, names: Names): Boolean {
        val uploader = SongNames.normalize(SongNames.withoutArticle(row.details.first()))
        return names.artistKeys.any { it == uploader || uploader.startsWith(it) && uploader.removePrefix(it) in CHANNEL_SUFFIXES }
    }

    /**
     * [title] is in [name]: all its words, or, written in another script, the whole of it. A title
     * that's only a tag, or one Latin letter, says too little to go on; "桜" says enough, as what
     * else a video's title says in that script is looked at too.
     */
    private fun titleIn(title: String, name: String): Boolean {
        val bare = SongNames.withoutEditionTag(title)
        val words = SongNames.words(bare)
        val letters = SongNames.normalize(bare)
        return when {
            letters.isEmpty() -> false
            letters.any { it.code > 0x7f } -> letters in SongNames.normalize(name)
            else -> words.isNotEmpty() && SongNames.words(name).containsAll(words)
        }
    }

    /** One of the artist's names in [name], as [titleIn] tells. */
    private fun artistIn(artist: String, name: String): Boolean =
        SongNames.lookupArtists(artist).any { titleIn(SongNames.withoutArticle(it), name) }

    private fun sameAlbum(one: String, other: String) = albumKey(one) == albumKey(other)

    private fun JSONObject.text(): String = optJSONObject("text").runsText()

    private fun Any?.listItems(): List<JSONObject> = YouTubeMusicApi.rows(this)

    private suspend fun fetchJson(url: String, body: JSONObject? = null): JSONObject {
        val request = Request.Builder().url(url)
            .apply { if (body == null) get() else post(body.toString().toRequestBody("application/json".toMediaType())) }
            .build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            // Busy, or down, it's no answer, and says nothing about whether it has the song.
            if (!response.isSuccessful) throw ServiceApis.ServiceException(response.code)
            JSONObject(response.body.stringAtMost())
        }
    }

    /**
     * Whether [name] is [metadata]'s, or its [album] says what it leaves out: "Song" on "Hits (Live)" for "Song (Live)". Not when it
     * says one take more, as "Song (Remix) [Instrumental]" for "Song (Remix)", or "Song (Instrumental)" there.
     */
    private fun matchesTitle(metadata: MusicMetadata, name: String, album: String = ""): Boolean {
        val titled = SongNames.same(metadata.title, name) ||
            SongNames.sameVersion(metadata.title, name, album) && !saysAnotherTake(name, metadata)
        if (metadata.type != ItemType.ALBUM) return titled
        return (titled || theSameAlbum(metadata.title, name)) && signsAlone(metadata.title) == signsAlone(name)
    }

    /** Whether two albums' names are the same but for a remaster's note. */
    private fun theSameAlbum(one: String, other: String): Boolean =
        SongNames.same(SongNames.albumWithItsEdition(one), SongNames.albumWithItsEdition(other))

    /**
     * What a store [found] for an album's link, those that say the least more than the link first, each in the order found: "(Super
     * Deluxe Edition)" says all that "(Deluxe Edition)" does, and so does "(20th Anniversary Deluxe Edition)".
     */
    private fun <T> closestFirst(link: MusicMetadata, found: List<T>, name: (T) -> String): List<T> {
        if (link.type != ItemType.ALBUM) return found
        val own = SongNames.words(link.title)
        return found.sortedBy { one -> name(one).let { if (theSameAlbum(link.title, it)) 0 else (SongNames.words(it) - own).size } }
    }

    /**
     * What's asked for and the [name] a store gives, each with the guests it names by "with" said by "feat.", as other
     * services do. That's when both credit them, or one does and both last as long: "Song (with Guest)" can be sung anew,
     * years after "Song".
     */
    private fun withGuestsSaid(metadata: MusicMetadata, name: String, artist: String, lengthMs: Long?): Pair<MusicMetadata, String> {
        fun credited(guests: String): Boolean {
            val names = individualLeads(guests)
            val (ours, theirs) = listOf(metadata.artist, artist).map { names.isNotEmpty() && SongNames.artists(it).containsAll(names) }
            val asLong = metadata.linkLengthMs?.let { sameRecordingLength(lengthMs, it) } == true
            return ours && theirs || asLong && (ours || theirs)
        }
        val title = SongNames.sayingGuests(metadata.title, ::credited)
        return (if (title == metadata.title) metadata else metadata.copy(title = title)) to SongNames.sayingGuests(name, ::credited)
    }

    /**
     * Whether [name] says a take the link's title doesn't. A store can say more of an album than another does, as "[Live]" or "[2019
     * Remix & Remaster]" after "(Deluxe Edition)", so only one without its singer or its band is another, or one recorded anew.
     */
    private fun saysAnotherTake(name: String, metadata: MusicMetadata): Boolean {
        val own = Takes.takesInTags(metadata.title) + setOfNotNull(Takes.Take.LIVE.takeIf { Takes.hasUnpluggedTag(metadata.title) })
        val more = Takes.takesInTags(name) - own
        return when {
            metadata.type == ItemType.ALBUM ->
                OWN_VERSION.containsMatchIn(name) && !OWN_VERSION.containsMatchIn(metadata.title) || more.any { it in AS_LONG_AS_THE_SONG }
            saysLive(metadata.title) -> anotherVersionThanLiveLink(name, metadata)
            else -> more.isNotEmpty()
        }
    }

    private fun rowLength(isSong: Boolean, details: List<String>): Long? = if (isSong) details.lastOrNull()?.let(::lengthMs) else null

    /**
     * Requires the same name and at least one artist in common, so remixes, covers and deluxe
     * editions don't win by rank. Whole names are compared: "Sia" must not match "Asia".
     */
    private fun matches(metadata: MusicMetadata, name: String, artist: String, album: String = "", lengthMs: Long? = null): Boolean {
        val (song, named) = withGuestsSaid(metadata, name, artist, lengthMs)
        return matchesTitle(song, named, album) && byTheArtist(song, artist, lengthMs)
    }

    /**
     * Whether a store's song, album or artist is named as [metadata]. A song whose link's album alone says it's a take,
     * "Song" on "Hits (Live)", may say it in its name too, and has to say it there or by its own [album]. A blank one is an
     * album the store doesn't say.
     */
    private fun titledOn(metadata: MusicMetadata, name: String, album: String, artist: String): Boolean {
        if (metadata.type != ItemType.TRACK) return matchesTitle(metadata, name)
        val recording = requestedRecording(metadata)
        val titled = matchesTitle(metadata, name, inSongsWords(takesOf(album, name, artist))) ||
            titledAsTheAlbum(recording, metadata, name)
        return titled && (album.isBlank() || isTheAlbumsTake(recording, name, album, artist))
    }

    /** The same, by one of its artists. */
    private fun matchesOn(metadata: MusicMetadata, name: String, album: String, artist: String, lengthMs: Long? = null): Boolean {
        val (song, named) = withGuestsSaid(metadata, name, artist, lengthMs)
        return titledOn(song, named, album, artist) && byTheArtist(song, artist, lengthMs)
    }

    /** The same, with all a store says of what it [found]. */
    private fun matchesSong(song: MusicMetadata, found: MusicMetadata): Boolean = namedAsTold(song, found) || namedByItsOwnWord(song, found)

    private fun namedAsTold(song: MusicMetadata, found: MusicMetadata): Boolean =
        namedAlike(song, found) || namedAcoustic(song, found) || namedLive(song, found)

    /**
     * Whether a store doesn't say that the [song] is live, which its name alone can seem to say: "Live Is Life" for "Live Is Life
     * (Live)". The studio's goes by that name too, so it has to be about as long.
     */
    private fun namedByItsOwnWord(song: MusicMetadata, found: MusicMetadata): Boolean {
        val name = SongNames.bareTitle(song.title)
        val leftOut = saysLive(song.title) && "live" in SongNames.words(name) && SongNames.same(name, found.title)
        return leftOut && song.linkLengthMs != null && asLong(song, found) { it.lengthMs } &&
            matchesOn(song, "${found.title} (Live)", found.album.orEmpty(), found.artist, found.lengthMs)
    }

    private fun namedAlike(song: MusicMetadata, found: MusicMetadata): Boolean =
        matchesOn(song, found.title, found.album.orEmpty(), found.artist, found.lengthMs)

    /**
     * Whether it's named as [matchesAcoustic] says. Only its length tells it's not another take, as a link may name no album, or
     * one of hits.
     */
    private fun namedAcoustic(song: MusicMetadata, found: MusicMetadata): Boolean =
        recordingsGap(song, found) != null && matchesAcoustic(song, found.title, found.album.orEmpty(), found.artist, found.lengthMs)

    /**
     * Whether a store's name is the live [song]'s once both say it was acoustic too, where one says it and the other only that it's
     * live: "Song (Live Acoustic)" for "Song (Live)" on "Unplugged", or the other way. All else they say has to match.
     */
    private fun matchesAcoustic(song: MusicMetadata, name: String, album: String, artist: String, lengthMs: Long?): Boolean {
        fun onlyLive(title: String) = Takes.takesInTags(title) == setOf(Takes.Take.LIVE)
        return when {
            onlyLive(song.title) -> matchesOn(song.copy(title = "${song.title} (Acoustic)"), name, album, artist, lengthMs)
            onlyLive(name) -> matchesOn(song, "$name (Acoustic)", album, artist, lengthMs)
            else -> false
        }
    }

    /** Whether it's named as [matchesLive] says. One concert's song can be told by its place only where both are on its album. */
    private fun namedLive(song: MusicMetadata, found: MusicMetadata): Boolean = recordingsGap(song, found) != null &&
        matchesLive(song, found.title, found.album.orEmpty(), found.artist, found.lengthMs, oneConcerts(song.album.orEmpty(), found.album.orEmpty()))

    /**
     * Whether a store's [name] is the [song]'s once each that only says it's from a concert says so as "(Live)": "Luna (En Vivo)" for
     * "Luna" on "MTV Unplugged", or the other way. All else they say has to match.
     */
    private fun matchesLive(song: MusicMetadata, name: String, album: String, artist: String, lengthMs: Long?, oneConcert: Boolean): Boolean {
        val ours = readAsLive(song.title, oneConcert)
        val theirs = readAsLive(name, oneConcert)
        return (ours != null || theirs != null) && matchesOn(song.copy(title = ours ?: song.title), theirs ?: name, album, artist, lengthMs)
    }

    /**
     * A [title] that only says it's from a concert, with that said as "(Live)": "Song (En Vivo)" and, when it's known to be the
     * [oneConcert], "Song (Live from MTV Unplugged, Brooklyn)" and "Song MTV Unplugged".
     */
    private fun readAsLive(title: String, oneConcert: Boolean): String? {
        val text = title.trim()
        val note = Takes.tagsOf(text).lastOrNull { Takes.bareLiveLabel(it) || oneConcert && Takes.notesAConcert("($it)") }?.let(text::lastIndexOf)
        val at = if (oneConcert && text.endsWith(LOOSE_SHOW, ignoreCase = true)) text.length - LOOSE_SHOW.length else note ?: return null
        val name = text.take(at).trimEnd { it in TitleDelimiters.OPENS }.trim()
        // A part said after the note is lost with it: "Song (En Vivo) (Part 2)".
        val losesAPart = saysAPart(text) && !saysAPart(name)
        val saysMore = Takes.saysAnotherVersionThanLive(text) || losesAPart || Takes.sounds(text).isNotEmpty()
        return "$name (Live)".takeUnless { name.isEmpty() || saysMore }
    }

    /**
     * Whether two albums are one concert's, by a name that holds all the words of the other: "Comfort y Música Para Volar" and
     * "MTV Unplugged: Comfort y Música para Volar". One word alone, "Live", can be any's.
     */
    private fun oneConcerts(own: String, album: String): Boolean {
        val ours = SongNames.writtenWords(SongNames.withoutEditionTag(own)).toSet()
        val theirs = SongNames.writtenWords(SongNames.withoutEditionTag(album)).toSet()
        val holdsAll = ours.containsAll(theirs) || theirs.containsAll(ours)
        return if (ours == theirs) ours.isNotEmpty() else holdsAll && minOf(ours.size, theirs.size) > 1
    }

    /** How far a store's length is from the link's, when it may be the same recording by it. */
    private fun recordingsGap(link: MusicMetadata, found: MusicMetadata): Long? {
        val wanted = link.linkLengthMs ?: return null
        val length = found.lengthMs ?: return null
        return kotlin.math.abs(length - wanted).takeIf { it <= SAME_RECORDING_LENGTH_MS }
    }

    /** Whether [link] is to a concert's song, by its title or its album. */
    private fun isAConcerts(link: MusicMetadata): Boolean = saysLive(link.title) || Takes.Take.LIVE in takesByItsAlbum(link)

    /**
     * What a store [found] for a concert's song, with those named so that may be the same recording first, the nearest one first:
     * another concert's goes by the same name, and can last about as long. Of two as near, the one of the link's own name comes
     * first. One that doesn't say it's live comes last.
     */
    private fun <T> nearestConcertFirst(link: MusicMetadata, found: List<T>, read: (T) -> MusicMetadata): List<T> {
        if (!isAConcerts(link)) return found
        val (near, others) = found.map { it to read(it) }.partition { (_, song) -> recordingsGap(link, song) != null && namedAsTold(link, song) }
        val nearest = near.sortedWith(compareBy({ (_, song) -> recordingsGap(link, song) }, { (_, song) -> !namedAlike(link, song) }))
        return (nearest + others.sortedBy { (_, song) -> namedByItsOwnWord(link, song) }).map { it.first }
    }

    /**
     * Whether a store's song is the one on [link]'s live album, by an album the store doesn't say is live: "Song" on "Hits" for
     * "Song" on "Hits (Live)". Only as long as the link's, to the second it's shown to, as the studio's may have those names too.
     */
    private fun onItsUnmarkedAlbum(link: MusicMetadata, found: MusicMetadata): Boolean {
        val album = found.album.orEmpty()
        return takesByItsAlbum(link) == setOf(Takes.Take.LIVE) && matches(link, found.title, found.artist, lengthMs = found.lengthMs) &&
            asLongAsShown(link, found) && onAnAlbumNamedSo(link, album) && saysNoMore(album, link.album.orEmpty()) &&
            takesOf(album, found.title, found.artist).isEmpty()
    }

    /**
     * [link]'s song on its album as a store calls it, when only the store says that album is live: "Hits (Live)" for "Hits". By a
     * song of that album as long as the link's, to the second it's shown to, as the studio's may have those names too.
     */
    private fun onItsLiveAlbum(link: MusicMetadata, found: MusicMetadata): MusicMetadata? {
        val own = link.album ?: return null
        val album = found.album ?: return null
        return link.copy(album = album).takeIf {
            takesByItsAlbum(it) == setOf(Takes.Take.LIVE) && onAnAlbumNamedSo(link, album) && saysNoMore(own, album) &&
                asLongAsShown(link, found) && matchesSong(it, found)
        }
    }

    /**
     * What a store is asked for, [song], and which of what it [found] may be that. When it finds the song only on the link's album
     * and says that one is live, it's asked for by its own name for the album, and is one of those, as another concert's may be as
     * long. One the link's album allows comes first, when it may be the same recording by its length, or is on that album. So does
     * the album closest to the link's.
     */
    private fun <T> asTheStoreHasIt(song: MusicMetadata, found: List<T>, read: (T) -> MusicMetadata): Pair<MusicMetadata, List<T>> {
        val closest = closestFirst(song, found) { read(it).title }
        val ordered = itsTakeFirst(song, nearestConcertFirst(song, closest, read)) { read(it).album }
        val length = song.linkLengthMs ?: return song to ordered
        fun isTheLinks(one: MusicMetadata) = matchesSong(song, one) &&
            (sameRecordingLength(one.lengthMs, length) || asLong(song, one) { it.lengthMs } && onAnAlbumNamedSo(song, one.album))
        val all = ordered.map(read)
        val live = if (all.any(::isTheLinks)) null else all.firstNotNullOfOrNull { onItsLiveAlbum(song, it) }
        return if (live == null) song to ordered else live to ordered.filterIndexed { at, _ -> onItsLiveAlbum(song, all[at]) != null }
    }

    /**
     * How far what a store found is from the link's own album, by its name, when [link] is to a take, as a concert's. Another
     * concert's song goes by the same name and can last about as long, so only its album tells the two apart, or only a note
     * after that: "Hits (Live at Paris)" lacks the one of "Hits (Live at Wembley)".
     */
    private fun <T> farFromItsAlbum(link: MusicMetadata, album: (T) -> String?): (T) -> Int {
        val own = link.album?.takeIf { saysATake(link.title) || takesByItsAlbum(link).isNotEmpty() }
        return { found ->
            val its = album(found)
            if (own != null && its != null && onAnAlbumNamedSo(link, its)) tagsLacked(own, its) else ELSEWHERE
        }
    }

    /** What a store [found] with the nearest to the link's album first, each in the order found. */
    private fun <T> itsTakeFirst(link: MusicMetadata, found: List<T>, album: (T) -> String?): List<T> =
        nearestFirst(found, farFromItsAlbum(link, album))

    private fun <T> nearestFirst(found: List<T>, far: (T) -> Int): List<T> = found.map { it to far(it) }.sortedBy { it.second }.map { it.first }

    /** Whether two songs' albums go by one name but for their notes. */
    private fun onAnAlbumNamedSo(song: MusicMetadata, album: String?): Boolean =
        song.album != null && album != null && sameAlbum(SongNames.bareTitle(song.album), SongNames.bareTitle(album))

    /** Whether a store's song is as long as the link's, to the second it's shown to. */
    private fun asLongAsShown(link: MusicMetadata, found: MusicMetadata): Boolean =
        link.linkLengthMs?.let { withinMs(found.lengthMs, it, SHOWN_LENGTH_MS) } == true

    /**
     * Whether an album's tags, but for its edition, are all the [other]'s too: not "Hits (Studio Version)" for "Hits (Live)", nor
     * "Hits (Studio)" for "Hits (Live at Studio 54)".
     */
    private fun saysNoMore(album: String, other: String): Boolean = tagsLacked(album, other) == 0

    /** How many of an album's tags, but for its edition, the [other] doesn't have. */
    private fun tagsLacked(album: String, other: String): Int {
        fun tags(name: String) = Takes.notesApart(name.trim().removePrefix(SongNames.bareTitle(name)))
        return (tags(SongNames.withoutEditionTag(album)) - tags(other)).size
    }

    private fun byTheArtist(metadata: MusicMetadata, artist: String, lengthMs: Long?): Boolean {
        if (metadata.type == ItemType.ARTIST) return true
        // With no artist to check, e.g. a Google link that only names the song, any song of that name
        // would do, so none is taken for it: it's searched for instead.
        return sharesLead(artist, null, WantedArtists.of(listOf(metadata.artist)), allowScriptExcuse(metadata.linkLengthMs, lengthMs))
    }

    /**
     * [metadata]'s credit before its guests as one name, when one of [credits], of candidates found to be the song, is
     * credited to all of it: a service crediting "AC/DC" whole says it's one band, not an "AC" and a "DC" (Issue #1474).
     * A known band needs no such evidence. Otherwise "X/Y" may credit two artists, and a row by either is theirs. No
     * artist, as an artist's own link has, says nothing. A credit of one name is all of it already: nothing
     * changes. Guests aren't part of it: a guest's song is often credited to its lead alone, "Band" for "Band feat. Guest",
     * and that's the lead's, not a part's.
     */
    private fun wholeCredit(metadata: MusicMetadata, credits: List<String>): String? {
        SongNames.bandName(metadata.artist)?.let { return it }
        val lead = SongNames.withoutGuests(metadata.artist)
        val whole = SongNames.wholeArtist(lead)
        return lead.takeIf { whole.isNotEmpty() && credits.any { credit -> SongNames.wholeArtist(SongNames.withoutGuests(credit)) == whole } }
    }

    /**
     * Of [found], candidates found to be the song, those whose [artist] holds all of its credit, when [wholeCredit] reads
     * it as one name from those the service's pick [opens]: as long as the song, with what opens it. A song of another
     * length isn't the link's, and one with no link can't open: neither can rule out the one that can. Those that open come
     * first then, so the pick is one that does.
     */
    private fun <T> byWholeCredit(metadata: MusicMetadata, found: List<T>, opens: (T) -> Boolean, artist: (T) -> String): List<T> =
        byWholeCredit(found, wholeCredit(metadata, found.filter(opens).map(artist)), opens, artist)

    /** As above, with the credit as one name, [whole], known. */
    private fun <T> byWholeCredit(found: List<T>, whole: String?, opens: (T) -> Boolean, artist: (T) -> String): List<T> {
        whole ?: return found
        // Those that open first: one by all of it with no link may come before the one that said so, which opens.
        return byWholeCredit(found, whole, artist).sortedBy { !opens(it) }
    }

    /**
     * Whether [credit] is to a part of [metadata]'s credit, with all of it known as one name, [whole]: it shares a name
     * with it, without holding all of it, as "Bea" for "Ann/Bea". One in another script shares none.
     */
    private fun creditedToPartOf(metadata: MusicMetadata, credit: String, whole: String?): Boolean =
        whole != null && SongNames.artists(credit).any(SongNames.artists(metadata.artist)::contains) &&
            SongNames.wholeArtist(whole) !in SongNames.artists(credit, whole)

    /**
     * Of [found], those whose [artist] holds all of [whole], when it's one name. Then a "DC"'s song of the same name is no
     * "AC/DC" song. One whose leads are in another script, "リード feat. Guest" for "Lead", may be all of it written another
     * way, so it can't be told to be a part: it stays, as on main.
     */
    private fun <T> byWholeCredit(found: List<T>, whole: String?, artist: (T) -> String): List<T> {
        // Signs alone, as "!!!", are a name too.
        val name = SongNames.wholeArtist(whole ?: return found).ifEmpty { signsAlone(whole) }
        return found.filter { name in namesOrSigns(artist(it), whole) || !leadsInOneScript(leadArtists(artist(it)), setOf(name)) }
    }

    /**
     * The same words, and an artist of the song's, or a lead's name written inside a lead's: "Randy" for "Randy Nota
     * Loca". A guest that is not a solo credit still leads neither, unless the leads are in different scripts and the length fits.
     * A live link's is live too: "Live Forever" has the words of "Live Forever (Live)", and is another recording.
     */
    private fun looselyMatches(metadata: MusicMetadata, name: String, artist: String, lengthMs: Long?): Boolean {
        if (saysLive(metadata.title) && !saysLive(name)) return false
        val (song, named) = withGuestsSaid(metadata, name, artist, lengthMs)
        if (SongNames.artists(metadata.artist).isEmpty() || !SongNames.wordsMatch(named, song.title)) return false
        if (!SongNames.leadInside(artist, metadata.artist)) return false
        val solo = SongNames.artists(artist).size == 1 || SongNames.artists(metadata.artist).size == 1
        if (solo || SongNames.leadInside(SongNames.withoutGuests(artist), SongNames.withoutGuests(metadata.artist))) return true
        val shared = SongNames.artists(artist).filter(SongNames.artists(metadata.artist)::contains).toSet()
        return allowScriptExcuse(metadata.linkLengthMs, lengthMs) &&
            !leadsInOneScript(individualLeads(artist) - shared, individualLeads(metadata.artist) - shared)
    }

    /**
     * [candidates] known only by artist and length, narrowed by [lengthOnly], without rows whose kanji conflict with a
     * known store title already seen in [rows], and without uncorroborated rows when competing another-script titles sit
     * beside the artist's own matching video (Issue #983).
     */
    private fun filteredLengthOnly(
        candidates: List<Row>, rows: List<Row>, videos: List<Row>, names: Names,
        recording: RequestedRecording, metadata: MusicMetadata, disco: DiscoRequest
    ): List<Row> {
        val narrowed = lengthOnly(candidates, rows, videos, names)
            .filterNot { ruledOutInAnotherScript(it, rows, names) }
        if (!hasSafeOwnVideo(videos, names, recording, metadata, disco) || !competingOtherScriptTitles(rows, names, metadata.linkLengthMs)) {
            return narrowed
        }
        return narrowed.filter { sameLatinSpelling(it.name, names) }
    }

    /**
     * When another row by the artist already carries one of the song's known titles, e.g. a live take "偽の歌 (ライブ)",
     * a candidate whose kanji are not all in a known store title (such as "別の歌") is another song, not a variant spelling.
     */
    private fun foreignKanjiBesideNamedRow(row: Row, rows: List<Row>, names: Names): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || names.lookupCouldName(row.name)) return false
        if (namesTitleInRow(row, names) || rows.none { knownArtist(it, names) && namesTitleInRow(it, names) }) return false
        val kanjiNames = names.titles.map(::kanjiOf).filter(Set<Char>::isNotEmpty)
        if (kanjiNames.isEmpty()) return false
        val beforeSubtitle = row.titles.any { part ->
            names.titles.any { SongNames.same(it, part.substringBefore('～').substringBefore('〜').substringBefore('~')) }
        }
        if (beforeSubtitle) return false
        return row.titles.map(::kanjiOf).none { part -> kanjiNames.any { it.containsAll(part) } }
    }

    /** Whether the first playable matching video is the artist's own exact-title upload at the recording's length. */
    private fun hasSafeOwnVideo(
        videos: List<Row>, names: Names, recording: RequestedRecording, metadata: MusicMetadata, disco: DiscoRequest
    ): Boolean {
        val first = videos.firstOrNull { isTheSongsVideo(it, names) && keepsRequestedRecording(recording, it, video = true) && disco.allows(it, video = true) }
            ?: return false
        val wantsLive = (names.linkedEdition ?: names.primaryEdition)?.live == true ||
            liveRelease(metadata.album.orEmpty(), metadata.title, metadata.artist)
        if (wantsLive && !saysLive(first.name)) return false
        return isOwnVideo(first, names) && safeVideoBesideAmbiguousSongs(first, metadata, names)
    }

    /** Two or more distinct another-script titles by the artist at the recording length leave no length-only row sure. */
    private fun competingOtherScriptTitles(rows: List<Row>, names: Names, sourceLength: Long?): Boolean =
        rows.filter { anotherScriptSong(it, names) && fitsSource(it, sourceLength) }
            .map { SongNames.normalize(SongNames.bareTitle(it.name)) }
            .distinct().size > 1

    private fun ruledOutInAnotherScript(row: Row, rows: List<Row>, names: Names): Boolean =
        foreignKanjiBesideNamedRow(row, rows, names) || disjointKanjiFromStore(row, names) || unrelatedKanaForRomajiTitle(row, names)

    /**
     * A row whose bare title parts all carry kanji and share none with any known store bare kanji title (after simplifying
     * and folding Japan's forms) is another song, such as "飴" for "雨" or "魂のルフラン" for "残酷な天使のテーゼ" (Issue #983).
     * Kana spellings, bilingual rows with a non-kanji part, shared-kanji variants, Android <10, and failed regional
     * lookups stay allowed.
     */
    private fun disjointKanjiFromStore(row: Row, names: Names): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || names.lookupCouldName(row.name)) return false
        val kanjiNames = names.titles.map { kanjiOf(SongNames.bareTitle(it)) }.filter(Set<Char>::isNotEmpty)
        if (kanjiNames.isEmpty()) return false
        return row.titles.map { kanjiOf(SongNames.bareTitle(it)) }.none { part ->
            part.isEmpty() || part.any { kanji -> kanjiNames.any { kanji in it } }
        }
    }

    /**
     * When every known title is Latin and at least one is unambiguously multi-word strict Hepburn Japanese romaji
     * (carrying a Japanese-only mora like "kyu"/"tsu" or at least two Japanese particles), a pure-kana row whose
     * reading shares no word with the title is another song, such as "さよなら" for "Kimini Mune Kyun" (Issue #983).
     */
    private fun unrelatedKanaForRomajiTitle(row: Row, names: Names): Boolean {
        if (names.lookupCouldName(row.name) || names.titles.any(::namedInAnotherScript)) return false
        val bare = SongNames.bareTitle(row.name)
        if (!bare.any(Readings::isKana) || bare.any { it.isLetter() && !Readings.isKana(it) }) return false
        val titleWords = names.titles.map { SongNames.wordList(SongNames.bareTitle(it)) }.filter(::isUnambiguousRomajiTitle)
        if (titleWords.isEmpty()) return false
        val words = titleWords.flatten().filter { it.length >= READ_WORD }.toSet()
        return !readsLikeTitle(bare, words, titleWords) { Readings.of(listOf(it), Script.JAPANESE).single().typed }
    }

    private fun isUnambiguousRomajiTitle(words: List<String>): Boolean =
        words.size >= MIN_ROMAJI_WORDS &&
            words.any { it.length >= READ_WORD } &&
            words.all(::isStrictHepburnWord) &&
            (words.any(::hasJapaneseOnlyMora) || words.count { it in JAPANESE_TITLE_PARTICLES } >= MIN_ROMAJI_WORDS)

    private fun hasJapaneseOnlyMora(word: String): Boolean = JAPANESE_ONLY_MORAE.any { it in word }

    private fun isStrictHepburnWord(word: String): Boolean {
        var i = 0
        while (i < word.length) {
            val step = hepburnStep(word, i)
            if (step == 0) return false
            i += step
        }
        return true
    }

    private fun hepburnStep(word: String, at: Int): Int {
        val left = word.length - at
        return when {
            left >= 3 && word.substring(at, at + 3) in HEPBURN_MORAE -> 3
            left >= 2 && word.substring(at, at + 2) in HEPBURN_MORAE -> 2
            word.substring(at, at + 1) in HEPBURN_MORAE -> 1
            isHepburnCoda(word, at) -> 1
            else -> 0
        }
    }

    private fun isHepburnCoda(word: String, at: Int): Boolean {
        val next = word.getOrNull(at + 1)
        val c = word[at]
        return (c == 'n' && (next == null || next !in "aiueoy")) ||
            (c == 'm' && next != null && next in "bpm") ||
            (c in "kstpgdb" && next == c) ||
            (c == 't' && word.startsWith("ch", at + 1))
    }

    internal companion object {
        private val albumNames = listOf<(String) -> String>({ it }, SongNames::withoutEditionTag)

        private const val APPLE_PROOF_WAIT_MS = 500L
        private const val EXPLICIT_WAIT_MS = 1_000L

        /**
         * How long MusicBrainz's own answer may take once it's the matcher's turn. Its turn can wait out the gap MusicBrainz
         * asks between two requests, [MusicBrainz.ASK_GAP_MS], after another lookup of the app, so that's added.
         */
        private const val ARTIST_ALIAS_WAIT_MS = 1_000L + MusicBrainz.ASK_GAP_MS

        /** Apple's trackExplicitness: an explicit edition, or a clean one, edited or never explicit. */
        private val EXPLICITNESS = MetadataParsers.appleExplicitness
        const val TIMEOUT_MS = 5_000L

        /** How many of the Spotify songs ListenBrainz knows by a name are read to find the one. */
        const val SPOTIFY_PAGES = 6
        const val SPOTIFY_HEAD_START_MS = 1_500L
        const val HTTP_TOO_MANY_REQUESTS = 429

        /** How many of the recordings or albums Deezer finds by a name are looked up on TIDAL by their code, the likeliest first. */
        const val TIDAL_CODES = 3
        private val APPLE_COLLECTION_ID = phoneRegex("""[1-9][0-9]*""")
        private val BARCODE = phoneRegex("""(?:[0-9]{8}|[0-9]{12,14})""")

        /** What [firstFound] takes only when none failed: TIDAL's album of the other edition, see [editionRank]. */
        private const val RANK_IF_NONE_FAILED = 2

        /** A lookup of TIDAL's codes makes its last call one of this many parts of the lookup's time before its limit. */
        const val LAST_CALL_PARTS = 10

        /**
         * The lookup's time in fifths, of which MusicBrainz's answer for an artist link has [LINK_FIRST_PARTS] to come in
         * first, over a song Deezer's artist search can't back: two requests a second apart, with the rest left for TIDAL.
         */
        private const val LOOKUP_PARTS = 5
        private const val LINK_FIRST_PARTS = 3

        /**
         * The fifths of the lookup's time a try has for an artist on TIDAL whose link MusicBrainz may be asked about, 12 s of
         * the 5: a busy MusicBrainz, asked again after up to 7.7 s of waits, answered a link in 8.3 s at the slowest, measured
         * from a computer, and TIDAL is asked after it.
         */
        private const val LINKED_ARTIST_PARTS = 12

        /**
         * How many times the fans of each other artist of a name on Deezer the one taken for it must have. Measured live on
         * 2026-11-30, the right one had at least 500 times each other's in Can, Yello, Ride and Lamb, and the band Low 345
         * times the Low a reviewer saw listed first.
         */
        private const val FANS_AHEAD = 100L

        /** Deezer's errors for over its quota and for busy: any other question fails too, so they fail the lookup. */
        private const val DEEZER_QUOTA = 4
        private val DEEZER_BUSY = setOf(DEEZER_QUOTA, 700)

        /** Deezer's error for no such thing, as an album taken down that its search still lists. */
        private const val DEEZER_NO_DATA = 800

        /** How long ChatGPT has to pick a song, after the searches it picks from; it takes a few seconds. */
        const val PICK_TIMEOUT_MS = 8_000L

        /** How long a song missed while a store that could have proved it was down stays no answer, see [remembered]. */
        const val UNSURE_FOR_MS = 30_000L

        private const val HTTP_BAD_REQUEST = 400
        const val QUEUE_LOOKUPS_AT_ONCE = 6
        const val SPOTIFY_TRACK_URL = "https://open.spotify.com/track/"
        const val YOUTUBE_WATCH_VIDEOS_URL = "https://www.youtube.com/watch_videos"
        /** One song in Qobuz's search: its title and "artist • album", and the numbers of the song and its album. */
        internal val qobuzItems = PageParts(phoneRegex("""<div class="ListItem">"""), phoneRegex("</li>"), tagEnd = null)
        internal val qobuzTitles = PageParts(phoneRegex("""class="ListItem__title${'"'}"""), phoneRegex("""</a>\s*+<p class="ListItem__artists">"""))

        /**
         * A Qobuz song's title and credit, as main's `class="ListItem__title"[^>]*>(.*?)</a>\s*<p class="ListItem__artists">(.*?)</p>`
         * read them: the title up to the first `</a>` that the credit follows, then the credit up to the first `</p>`.
         */
        fun qobuzTitle(html: String): Pair<String, String>? {
            val title = qobuzTitles.firstIn(html) ?: return null
            val credit = title.whole.last + 1
            val end = html.indexOf("</p>", credit).orNone() ?: return null
            return html.substring(title.between) to html.substring(credit, end)
        }
        private val qobuzTrackRegex = phoneRegex("""track&#x2F;(\d+)""")
        private val qobuzAlbumRegex = phoneRegex("""href="/[a-z]{2}-[a-z]{2}/album/[^"/]+/([A-Za-z0-9]+)${'"'}""")

        const val BANDCAMP_SEARCH_URL = "https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic"

        /** Songs (ATV), official music videos (OMV) and label uploads; UGC and podcasts aren't music. */
        val MUSIC_VIDEO_TYPES = setOf("ATV", "OMV", "OFFICIAL_SOURCE_MUSIC")
        const val YOUTUBE_MUSIC_WATCH_URL = "https://music.youtube.com/watch?v="
        const val YOUTUBE_MUSIC_ALBUM_URL = "https://music.youtube.com/browse/"
        const val YOUTUBE_MUSIC_ARTIST_URL = "https://music.youtube.com/channel/"
        const val YOUTUBE_WATCH_URL = "https://www.youtube.com/watch?v="
        /** How many search results the song is picked from. */
        const val PICK_FROM = 6
        const val YOUTUBE_PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        const val YOUTUBE_CLIENT_VERSION = "2.20240101.00.00"

        // Search filters as YouTube Music itself encodes them: the song, album and artist tabs.
        const val YOUTUBE_MUSIC_SONGS = YouTubeMusicApi.SONGS
        const val YOUTUBE_MUSIC_ALBUMS = "EgWKAQIYAWoKEAoQAxAEEAkQBQ=="
        const val YOUTUBE_MUSIC_ARTISTS = "EgWKAQIgAWoKEAoQAxAEEAkQBQ=="
        const val YOUTUBE_MUSIC_VIDEOS = "EgWKAQIQAWoKEAoQAxAEEAkQBQ=="

        /** What YouTube adds to an artist's own channel name. */
        private val CHANNEL_SUFFIXES = setOf("topic", "vevo", "official", "music", "tv")

        /** What a video's title says of it besides the song's name, not another recording: "Official Video", "Lyrics", "Sub Español". */
        private val VIDEO_TAGS = setOf(
            "official", "video", "audio", "music", "lyric", "lyrics", "visualizer", "visualiser", "hd", "hq", "4k", "mv", "pv",
            "clip", "videoclip", "full", "version", "feat", "ft", "the", "with", "on", "screen", "high", "quality", "remastered",
            "remaster", "sub", "subs", "subtitles", "subtitulado", "subtitulada", "legendado", "letra", "traduccion",
            "traducida", "translation", "espanol", "english", "eng", "romaji", "kanji"
        )

        /** The same, as other scripts write them: "歌詞付き", "公式". */
        private val VIDEO_TAG_MARKS = listOf("歌詞付き", "歌詞付", "歌詞", "公式", "字幕", "高音質", "日本語", "中日羅", "가사").map(SongNames::normalize)

        private const val ALIAS_BRACKETS = "()（）[]［］{}｛｝【】〔〕「」『』〈〉《》〘〙〚〛"
        private val NEUTRAL_ALIAS_WORDS = setOf("original", "remaster", "remastered", "mono", "stereo")
        private val PRESENTATION_VIDEO_SUFFIXES = setOf("mv", "musicvideo", "officialmusicvideo", "musicvideo4kupgrade")
        private val SHOW_CREDIT = phoneRegex(
            """[-–—(（]?\s{0,3}+(?:(?:TV ?アニメ|アニメ|映画|ドラマ)[「『][^「」『』]*+[」』](?:オープニング(?:テーマ)?|エンディング(?:テーマ)?|主題歌|OP|ED)|(?:TV Anime "[^"]*+" (?:Opening|Ending) Theme|From "[^"]*+"))[)）]?""",
            RegexOption.IGNORE_CASE
        )

        /** A year, as a video's title may give the song's: "1984". */
        private val YEAR = phoneRegex("""(?:19|20)\d\d""")


        /** Apple Music stores that write names as they are in Japanese, Korean and Chinese. */
        private val NAMING_STORES = listOf("JP", "KR", "TW", "HK", "CN")

        /** The scripts the stores in [NAMING_STORES] write names in. */
        private val EAST_ASIAN = SongNames.EAST_ASIAN
        private val NO_OTHER_SCRIPT = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED, Character.UnicodeScript.UNKNOWN)

        /** Kana, the long vowel mark ー too, which a title written as it reads is all of. */
        private val KANA = setOf(Character.UnicodeBlock.HIRAGANA, Character.UnicodeBlock.KATAKANA)

        /** How far another release of a song, e.g. a remaster or a video's, may be from its length. */
        const val SAME_LENGTH_MS = 8_000L

        /** More letters than two names together have. */
        private const val MOST_LETTERS_IN_TWO_NAMES = 200

        /** How far a row's length, shown to the second, may be from the recording's, rounded either way. */
        private const val SHOWN_LENGTH_MS = 1_000L

        /** What Deezer has at the end of the name of each song of a concert, in no brackets. */
        private const val LOOSE_SHOW = " MTV Unplugged"

        /** How far from the link's own album is what's on none of its name. */
        private const val ELSEWHERE = Int.MAX_VALUE

        /** What the words that name a part of a song are written with. */
        private val WORD_LETTERS = (('a'..'z') + ('A'..'Z') + ('0'..'9')).toSet()

        /** What a tag that names a part of a song starts with: "(Pt. 2)", "(Part II)". */
        private val PART_LABELS = setOf("part", "pt", "parts", "pts")

        /** What names a film's or a show's music: "(Show OST Part 2)". */
        private val SOUNDTRACKS = setOf("ost", "soundtrack")

        /** How a part's number is written, but for its digits. */
        private val PART_NUMBERS = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x",
            "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten").withIndex().associate { (at, word) -> word to at % 10 + 1 }

        /** What comes between two parts named together: "Pt. 1 & 2". */
        private val PARTS_TOGETHER = setOf("&", "+", "and")
        /** What comes before the last of a run of parts, with all between them: "Pt. 1-5". */
        private val UP_TO = setOf("-", "–", "~", "〜", "to", "through")
        /** No song has as many parts: the number after a comma or a dash is a year, or part of a name. */
        private const val FEWEST_NO_PARTS = 100
        /** What comes before how many parts there are: "Part 2 of 3", "Pt. 2/3". */
        private val OF_ALL_PARTS = setOf("of", "/")

        /** An album recorded anew, as "1989 (Taylor's Version)". */
        private val OWN_VERSION = phoneRegex("['’]s version\\b", RegexOption.IGNORE_CASE)

        /** The takes with no singer, or nobody else. They last as long as the song, so its length says nothing of which it is. */
        private val AS_LONG_AS_THE_SONG = setOf(Takes.Take.INSTRUMENTAL, Takes.Take.KARAOKE, Takes.Take.A_CAPPELLA)

        /** The takes an unplugged concert is, whichever of them it says. */
        private val OF_A_CONCERT = setOf(Takes.Take.LIVE, Takes.Take.ACOUSTIC)

        /** The takes whose albums also have songs as they first came out: the original beside its remixes, or an artist's own cover. */
        private val WITH_ORIGINALS = setOf(Takes.Take.REMIX, Takes.Take.COVER)

        /**
         * How a song's name says a take that its album can say in other words: an unplugged concert is a live one, whichever it
         * says, and "(Instrumentals)" are each an "(Instrumental)".
         */
        private val SAID_OF_A_SONG = mapOf(
            Takes.Take.LIVE to " Live Unplugged", Takes.Take.INSTRUMENTAL to " Instrumental", Takes.Take.DEMO to " Demo",
            Takes.Take.A_CAPPELLA to " Acapella Acappella"
        )

        /** The fewest letters of a word a reading shares with a title to say something: not "no", "wa" or "ga". */
        private const val READ_WORD = 3

        /** Multi-word romaji titles (and at least two particles without a Japanese-only mora) avoid single-word false positives. */
        private const val MIN_ROMAJI_WORDS = 2

        private val HEPBURN_MORAE = setOf(
            "a", "i", "u", "e", "o", "fu", "wa", "wo", "ya", "yu", "yo", "tsu",
            "ka", "ki", "ku", "ke", "ko", "kya", "kyu", "kyo",
            "ga", "gi", "gu", "ge", "go", "gya", "gyu", "gyo",
            "sa", "su", "se", "so", "sha", "shi", "shu", "sho",
            "za", "zu", "ze", "zo", "ja", "ji", "ju", "jo",
            "ta", "te", "to", "cha", "chi", "chu", "cho",
            "da", "de", "do",
            "na", "ni", "nu", "ne", "no", "nya", "nyu", "nyo",
            "ha", "hi", "he", "ho", "hya", "hyu", "hyo",
            "ba", "bi", "bu", "be", "bo", "bya", "byu", "byo",
            "pa", "pi", "pu", "pe", "po", "pya", "pyu", "pyo",
            "ma", "mi", "mu", "me", "mo", "mya", "myu", "myo",
            "ra", "ri", "ru", "re", "ro", "rya", "ryu", "ryo"
        )

        private val JAPANESE_ONLY_MORAE = setOf(
            "tsu", "kya", "kyu", "kyo", "gya", "gyu", "gyo", "nya", "nyu", "nyo",
            "hya", "hyu", "hyo", "bya", "byu", "byo", "pya", "pyu", "pyo", "rya", "ryu", "ryo"
        )

        private val JAPANESE_TITLE_PARTICLES = setOf("wa", "ga", "wo", "kara", "dake", "kimi", "boku", "watashi", "anata")

        /**
         * The most letters a row's name is read again, cut by cut from its start, to find a word in it. Every name of up
         * to 40 letters the search results kept reads less: a long one, as the same kanji 500 times, took seconds.
         */
        private const val MOST_CUT_LETTERS = 2_000

        private val LONG_VOWEL = Regex("([aiueo])\\1")

        /**
         * Kanji China and Japan simplified apart, China's form, and an old form as China simplifies it, each before Japan's:
         * 樱, as China simplifies 櫻, is 桜, 气 is 気 and 龙 竜. Only these tables say a kanji is another's form: two
         * said alike, as 季 and 記, or 注 and 駐, are other kanji.
         */
        private val JAPANS_FORMS: Map<Char, Char> by lazy {
            Readings.NEW_FORMS.mapKeys { (old, _) -> Readings.simplified("$old").first() } + Readings.JAPANS_KANJI
        }

        /** How far a video ChatGPT picks may be from the song's length, as a video may open or end with more. */
        const val PICKED_VIDEO_LENGTH_MS = 45_000L

    }
}

/** How long the link says its song is, if it says: a length of 0 is a link that didn't. */
private val MusicMetadata.linkLengthMs: Long? get() = lengthMs?.takeIf { it > 0 }

internal fun hasSeveralRecordings(lengthsMs: List<Long>): Boolean {
    if (lengthsMs.isEmpty()) return false
    return lengthsMs.max() - lengthsMs.min() > SAME_RECORDING_LENGTH_MS
}

private fun sameRecordingLength(time: Long?, wanted: Long): Boolean = withinMs(time, wanted, SAME_RECORDING_LENGTH_MS)

/** [time] is known and no more than [ms] from [wanted]. */
private fun withinMs(time: Long?, wanted: Long, ms: Long): Boolean = time != null && kotlin.math.abs(time - wanted) <= ms

/** The artists of [credit] before its guests: "Band" of "Band feat. Guest", "112" of "112 feat. Guest". */
private fun leadArtists(credit: String, whole: String? = null): Set<String> = SongNames.artists(SongNames.withoutGuests(credit), whole)

/** Each individual lead artist of [credit] before guests, without the joined whole-credit string when several are listed. */
private fun individualLeads(credit: String): Set<String> {
    val lead = SongNames.withoutGuests(credit)
    val names = SongNames.artists(lead)
    return if (names.size > 1) names - SongNames.wholeArtist(lead) else names
}

/** A cross-script lead excuse only holds when no store duration contradicts the link by more than 3 seconds. */
private fun allowScriptExcuse(wantedMs: Long?, foundMs: Long?): Boolean =
    wantedMs == null || foundMs == null || foundMs <= 0 || sameRecordingLength(foundMs, wantedMs)

/** The artists of [credit], or its signs when it has nothing else, as "!!!" does. */
private fun namesOrSigns(credit: String, whole: String?): Collection<String> =
    SongNames.artists(credit, whole).ifEmpty { listOf(signsAlone(credit)).filterNot { credit.isBlank() } }

private class WantedArtists(val all: Set<String>, val leads: Set<String>, val solo: Set<String>, val scriptLeads: Set<String>) {
    companion object {
        fun of(credits: Collection<String>, whole: String? = null) = WantedArtists(
            all = credits.flatMap { namesOrSigns(it, whole) }.toSet(),
            leads = credits.flatMap { leadArtists(it, whole) }.toSet(),
            solo = credits.mapNotNull { namesOrSigns(it, whole).singleOrNull() }.toSet(),
            scriptLeads = credits.flatMap(::individualLeads).toSet()
        )
    }
}

/**
 * [credit] shares an artist with [wanted] that leads both credits, unless one side credits a solo artist: a guest both
 * credits share, "Other Band feat. Guest" for "Band feat. Guest" or "Band, Guest", is another band's song. Unless the
 * unshared leads share no script, as "米津玄師" and "Kenshi Yonezu", and no known duration contradicts the link by more
 * than 3 seconds. [credit] holds [whole], where known, as one name.
 */
private fun sharesLead(credit: String, whole: String?, wanted: WantedArtists, allowScriptExcuse: Boolean): Boolean {
    val found = namesOrSigns(credit, whole)
    val shared = found.filter(wanted.all::contains)
    if (shared.isEmpty()) return false
    if (found.size == 1 || shared.any(wanted.solo::contains)) return true
    val leads = leadArtists(credit, whole)
    if (shared.any { it in leads && it in wanted.leads }) return true
    val sharedSet = shared.toSet()
    return allowScriptExcuse && !leadsInOneScript(individualLeads(credit) - sharedSet, wanted.scriptLeads - sharedSet)
}

/**
 * Some name of [one] and of [other] is in the same script, so the two can be told apart. A name with no letters of a
 * script of its own, "112", is written as Latin credits write it: it isn't "Band" or "702", but it may be a name written
 * in Han elsewhere. Leads that are all signs, "!!!", are told apart from any: another writing of them is rare.
 */
private fun leadsInOneScript(one: Set<String>, other: Set<String>): Boolean {
    fun scripts(names: Set<String>) = names.flatMap { name ->
        (name.filter(Char::isLetter).map { Character.UnicodeScript.of(it.code) }.toSet() - SHARED_SCRIPTS).ifEmpty { setOf(Character.UnicodeScript.LATIN) }
    }.toSet()
    val ours = scripts(one)
    val theirs = scripts(other)
    return ours.isEmpty() || theirs.isEmpty() || ours.any(theirs::contains)
}

/** The same of the artists two credits lead with. */
internal fun creditsInOneScript(one: String, other: String): Boolean = leadsInOneScript(individualLeads(one), individualLeads(other))

/**
 * The scripts Unicode gives a sign more than one script writes with, as the long vowel mark "ー" both kana write: the
 * sign says nothing of which script a name is in.
 */
private val SHARED_SCRIPTS = setOf(Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED)

/** Compare already-normalized video titles and all known recording durations. */
internal fun sameVideoEvidence(
    firstTitle: String, candidateTitle: String, knownTitles: Set<String>, firstLength: Long?, candidateLength: Long?, wanted: List<Long>
): Boolean {
    if (firstTitle != candidateTitle && (firstTitle !in knownTitles || candidateTitle !in knownTitles)) return false
    if (candidateLength == null) return firstLength == null && firstTitle == candidateTitle
    if (firstLength?.let { !sameRecordingLength(candidateLength, it) } == true) return false
    return wanted.isEmpty() || wanted.any { sameRecordingLength(candidateLength, it) }
}

/**
 * Deezer's first artist for [artist] is theirs, by the rule the rows go by, [SongNames.sameArtist]: "Corvo Lantern" is no
 * lead of "Fake Band feat. Corvo" (Issue #1388). A missing alias answer is uncertain; an empty answer rules out the alias.
 */
internal suspend fun deezerArtistMatches(artist: String, deezerArtist: String, aliases: suspend () -> Set<String>?): Boolean? {
    if (artist.isBlank() || deezerArtist.isBlank()) return false
    if (SongNames.sameArtist(artist, deezerArtist)) return true
    return aliases()?.any { SongNames.sameArtist(it, deezerArtist) }
}

/**
 * Whether one of [names], Apple's lookups of a song in other stores, credits it to [artist], the link's own, by the rule the
 * rows go by: "コルボランタン" holds a later name of "偽バンド＆コルボラン", which proves nothing (Issue #1388).
 */
internal fun namedByLinksArtist(names: List<JSONObject>, artist: String) = names.any { SongNames.sameArtist(it.optString("artistName"), artist) }

/** The apps whose search needs no account and can look up songs, albums and artists. */
private val matchable = setOf(
    MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.BANDCAMP, MusicService.YOUTUBE_MUSIC, MusicService.YOUTUBE,
    MusicService.TIDAL, MusicService.SOUNDCLOUD, MusicService.AUDIOMACK
)

/**
 * Whether Crosstune can look [type] up in [target] itself. A playlist is someone's own, and is never anywhere else.
 * Spotify songs are found through ListenBrainz, YouTube only opens the songs found on YouTube Music, Qobuz's artists aren't told
 * apart, and Presto Music only lists albums.
 */
internal fun canMatchExactly(target: MusicService, type: ItemType): Boolean = when (target) {
    MusicService.PRESTO_MUSIC -> type == ItemType.ALBUM
    MusicService.QOBUZ -> type == ItemType.ALBUM || type == ItemType.TRACK
    MusicService.SPOTIFY, MusicService.YOUTUBE -> type == ItemType.TRACK
    else -> type != ItemType.PLAYLIST && target in matchable
}

/**
 * Whether [item] not being on [target] is worth saying, rather than searching for it: a song or album
 * that could have been matched, or a playlist whose songs aren't known, which is someone's own and
 * so on no other service. Where only the artist's own page or account counts, a release on a
 * label's page isn't found, though it's there, so it's searched for.
 */
internal fun canBeMissing(target: MusicService, item: MusicMetadata): Boolean =
    (canMatchExactly(target, item.type) && target !in partlyKnown) || (item.type == ItemType.PLAYLIST && item.tracks.isEmpty())

/**
 * The apps where a song not found may still be there: on Bandcamp, SoundCloud and Audiomack only its
 * artist's own page or a verified account counts, ListenBrainz doesn't know every Spotify song, TIDAL is
 * looked up by the codes Deezer gives, and Presto Music may find more than one edition of the same album.
 */
private val partlyKnown = setOf(
    MusicService.BANDCAMP, MusicService.SOUNDCLOUD, MusicService.AUDIOMACK, MusicService.SPOTIFY, MusicService.TIDAL, MusicService.PRESTO_MUSIC
)

/** [name] with what's in brackets put as a space, of any kind a title uses: "Song (An Endless Song (1987))" is "Song  ". */
internal fun outsideBrackets(name: String) = replacingBracketTags(name, "([（【「『［", ")]）】」』］", " ")

/** Keep the signs in a name like "÷ (Deluxe)". The edition alone would put it on "+ (Deluxe)" too. */
internal fun albumKey(name: String, disco: Boolean = false): String {
    val letters = if (disco) Takes.withoutDiscoNote(name) else SongNames.normalize(name)
    return signsAlone(name) + letters
}

/** The signs of a [name] that has nothing else, and nothing for any other. */
internal fun signsAlone(name: String): String {
    val title = SongNames.bareTitle(SongNames.narrow(name))
    if (SongNames.normalize(title).isNotEmpty()) return ""
    // Stores can print a minus as a dash, and a heart as either text or emoji.
    val signs = title.filterNot(Char::isWhitespace).replace('−', '-').replace('–', '-')
        .replace("\uFE0E", "").replace("\uFE0F", "")
    return "$signs:"
}

package com.astrovm.crosstune

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.Locale

/**
 * Finds songs by what's typed rather than by a link. Deezer answers first, since its metadata and
 * covers are the best of the two; Apple's search is asked when Deezer has nothing, which covers
 * the songs Deezer doesn't carry. Neither wants an account.
 *
 * Only songs come back. An album or an artist typed as text is a search the destination apps do
 * better, and Crosstune has no way to say which one was meant.
 */
internal class SongSearcher(
    private val client: OkHttpClient,
    private val country: String = Locale.getDefault().country,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /**
     * Songs named like [query], best first, or an empty list when neither service has any. Null when neither answered, as then no
     * one knows whether there are any.
     */
    suspend fun search(query: String, timeoutMs: Long = TIMEOUT_MS): List<MusicMetadata>? {
        val words = query.trim()
        if (words.isEmpty()) return emptyList()
        return coroutineScope {
            // Deezer first, so its answers lead; a service that won't answer costs only its own
            // part, and the other is still asked.
            val deezer = async { withTimeoutOrNull(timeoutMs) { answering { deezer(words) } } }
            val itunes = async { withTimeoutOrNull(timeoutMs) { answering { itunes(words) } } }
            // A Chinese song typed as it's said, "qing tian jay chou", which only Hong Kong's store
            // looks up by; its songs whose name says that come first.
            val pinyin = async {
                if (words.any { it.code > 0x7f }) return@async emptyList()
                val typed = SongNames.normalize(words)
                val found = withTimeoutOrNull(timeoutMs) { answering { itunes(words, PINYIN_STORE) } }.orEmpty()
                found.filter { song -> Readings.pinyinLetters(SongNames.bareTitle(song.title))?.let { it in typed } == true }
            }
            val spoken = pinyin.await()
            val stores = listOfNotNull(deezer.await(), itunes.await())
            if (stores.isEmpty() && spoken.isEmpty()) return@coroutineScope null
            val songs = spoken + stores.flatten()
            // Each service's own repeated name is one song. A karaoke, a cover, a music box
            // or a piano version goes after the artist's own song. Deezer lists those first
            // when the artist is written in their own script, and Apple already has the song.
            // Then the songs found by how their name is said, and those by the artist typed:
            // Deezer can't tell "Yoru ni Kakeru YOASOBI" is YOASOBI's 夜に駆ける, and puts
            // covers that spell the name out ahead of it.
            val typed = SongNames.words(words)
            val distinct = songs.distinctBy { albumKey(it.title) + "|" + albumKey(it.artist) }
            // A song whose name is what was typed, word for word, "Heart of Glass", is what was
            // meant, not a song by Heart. A cover that adds the artist to its name, "Idol Yoasobi
            // Instrumental", isn't.
            val said = SongNames.wordList(words)
            val named = distinct.any { !anotherRecording(it) && SongNames.wordList(SongNames.bareTitle(it.title)) == said }
            distinct.sortedWith(compareBy<MusicMetadata> { anotherRecording(it) }.thenBy { it !in spoken && (named || !byArtistTyped(it, typed)) })
        }
    }

    /**
     * A row that is not the singer's own recording. Deezer matches the artist inside these
     * titles, and some music-box rows put that only in the artist credit.
     */
    private fun anotherRecording(song: MusicMetadata): Boolean {
        if (creditsTheOriginal(song.title)) return true
        if (taggedAsAnotherVersion(song.title)) return true
        if (markedRecording(song.title) || markedRecording(song.artist)) return true
        if (changedKey(song.title)) return true
        return remakeOfAnotherSong(song.title)
    }

    /**
     * Whether [song] is by an artist named in full among the [typed] words, "The" or not, and its
     * name is the rest of them: it has them all, or no words in Latin letters to have them. With
     * nothing else typed, "YOASOBI", it's any of theirs, in the order Deezer has them.
     */
    private fun byArtistTyped(song: MusicMetadata, typed: Set<String>): Boolean {
        val artist = SongNames.words(SongNames.withoutArticle(song.artist))
        if (artist.isEmpty() || !typed.containsAll(artist)) return false
        val rest = typed - artist
        val title = SongNames.words(song.title)
        return title.isEmpty() || title.containsAll(rest)
    }

    /** "Originally Performed by" names the singer and not the people on the row. */
    private fun creditsTheOriginal(title: String): Boolean =
        SongNames.coverOf(title) != null || originalCredit.containsMatchIn(title)

    /** A tag the title adds, "(Piano Version)" or "[カラオケ]". The song's own name does not count. */
    private fun taggedAsAnotherVersion(title: String): Boolean =
        SongNames.saysAnotherVersion(title, SongNames.bareTitle(title), "")

    /**
     * The same marks when they sit in the artist credit, or in fullwidth brackets.
     * Those stay part of the bare title, so the tag check does not see them.
     * A song whose whole name is one mark, "Karaoke", stays.
     */
    private fun markedRecording(text: String): Boolean {
        val named = SongNames.normalize(text)
        if (recordingMarks.any { named == it }) return false
        return recordingMarks.any { it in named }
    }

    /** A karaoke key change, "+3Key" or "Key-1", which those catalogues add to the title. */
    private fun changedKey(title: String): Boolean = keyChange.containsMatchIn(title)

    /** "Cherry REMAKE" is another recording. A song whose name is "Remake" is not. */
    private fun remakeOfAnotherSong(title: String): Boolean {
        if ("remake" !in SongNames.words(title)) return false
        return SongNames.normalize(SongNames.bareTitle(title)) != "remake"
    }

    /** What [find] found, or null when the service is unreachable or sends back rubbish. */
    private suspend fun answering(find: suspend () -> List<MusicMetadata>?): List<MusicMetadata>? =
        answeredOr(null) {
            find()
        }

    /** What Deezer holds for [query], or null when it sends no list, as when it was asked too much. */
    private suspend fun deezer(query: String): List<MusicMetadata>? {
        val url = "https://api.deezer.com/search/track".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "$LIMIT")
            .build()
        val results = fetchJson(url.toString()).optJSONArray("data") ?: return null
        // A blank word is in every name alike, so it changes no order.
        val typed = query.split(phoneRegex("\\s+")).map(SongNames::normalize)
        return results.objects().mapNotNull { song ->
            val title = MetadataParsers.deezerTitle(song).trim()
            val artist = song.optJSONObject("artist")?.text("name").orEmpty()
            // Without both a name and an artist there's no song to look up anywhere else.
            if (title.isEmpty() || artist.isEmpty()) return@mapNotNull null
            val named = SongNames.normalize("$title $artist")
            val album = song.optJSONObject("album")
            val found = MusicMetadata(
                title = title,
                artist = artist,
                // Deezer's own link, so a song picked from here opens as itself in its app, and as the same recording in another.
                url = song.text("link").ifBlank { null },
                artworkUrl = album?.text("cover_big")?.ifBlank { null },
                lengthMs = song.positiveLong("duration")?.times(1000),
                album = album?.text("title")?.ifBlank { null }
            )
            Triple(found, typed.count { it in named }, song.optLong("rank"))
        }
            // Deezer puts the name said word for word first, so a cover named just like the song,
            // "Quevedo BZRP Music Sessions, Vol. 52", came before it. Of those with as much of
            // what was typed, the one more people play is first.
            .sortedWith(compareByDescending<Triple<MusicMetadata, Int, Long>> { it.second }.thenByDescending { it.third })
            .map { it.first }
    }

    /** What Apple's search holds for [query], or null when it sends no list. */
    private suspend fun itunes(query: String, store: String = country): List<MusicMetadata>? {
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", query)
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "$LIMIT")
            .apply { if (store.length == 2) addQueryParameter("country", store) }
            .build()
        val results = fetchJson(url.toString()).optJSONArray("results") ?: return null
        return results.objects().mapNotNull { song ->
            val title = song.text("trackName")
            val artist = song.text("artistName")
            if (title.isEmpty() || artist.isEmpty()) return@mapNotNull null
            MusicMetadata(
                title = title,
                artist = artist,
                url = song.text("trackViewUrl").ifBlank { null },
                artworkUrl = song.text("artworkUrl100").ifBlank { null },
                lengthMs = song.positiveLong("trackTimeMillis"),
                album = song.text("collectionName").ifBlank { null }
            )
        }
    }

    /** The object at [url], or an empty one when what came back isn't an object, e.g. an error page. */
    private suspend fun fetchJson(url: String): JSONObject {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).answer(ioDispatcher) { response ->
            if (!response.isSuccessful) throw IOException("Song service returned ${response.code}")
            JSONTokener(response.body.stringAtMost()).nextValue() as? JSONObject ?: JSONObject()
        }
    }

    private fun JSONObject.text(key: String): String = (opt(key) as? String)?.trim().orEmpty()

    private companion object {
        const val TIMEOUT_MS = 6_000L

        /** Apple's store that finds Chinese songs by their pinyin. */
        const val PINYIN_STORE = "HK"

        /** Enough to fill the list, few enough that neither service is asked for a page nobody reads. */
        const val LIMIT = 20

        /** The singer named in the title, with no brackets around the phrase. */
        private val originalCredit = phoneRegex("""originally\s+(?:performed\s+)?by|原曲歌手""", RegexOption.IGNORE_CASE)

        /** A karaoke key change, "+3Key" or "Key-1". */
        private val keyChange = phoneRegex("""[+-]\d+\s*key\b|\bkey\s*[+-]\d+""", RegexOption.IGNORE_CASE)

        /**
         * What a row says when it is not that singer's recording, in the scripts those
         * catalogues use. Matched on the letters left after [SongNames.normalize].
         */
        private val recordingMarks = listOf(
            "オルゴール", "orgel", "musicbox", "karaoke", "караоке", "노래방", "커버"
        ).map(SongNames::normalize)
    }
}

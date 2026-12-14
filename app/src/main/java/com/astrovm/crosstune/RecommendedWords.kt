package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * The words Spotify writes after the artist of a song it picked by itself, "Recommended for you" in the phone's
 * language, as Crosstune cut them off. A song saved to Recent before Crosstune cut them still has them, with nothing
 * else saved to tell them from the artist (Issue #1415). Taken from Spotify itself, they need no word list.
 *
 * Words are believed once they followed two different artists: a mark Spotify left on from the song before
 * (Issue #1410) would cut the second half of a name like "Kira • Lumen", and a name follows one artist only. Every
 * language's words are kept, so a song saved before the phone's language changed is still known by them.
 */
internal class RecommendedWords(private val preferences: SharedPreferences) {

    /** What was read last, with what it says, so the same text isn't read again. */
    private var read: Pair<String?, Kept>? = null

    /** The words believed, and those seen after one artist only, with that artist. */
    private class Kept(val believed: List<String>, val heard: Map<String, String>)

    @Synchronized
    private fun kept(): Kept {
        val stored = preferences.getString(KEY, null)
        read?.takeIf { it.first == stored }?.let { return it.second }
        val json = stored?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val believed = json.optJSONArray(BELIEVED)?.let { list -> (0 until list.length()).map(list::optString) }.orEmpty()
        val heard = json.optJSONObject(HEARD)?.let { map -> map.keys().asSequence().associateWith(map::optString) }.orEmpty()
        return Kept(believed.filter(String::isNotBlank), heard).also { read = stored to it }
    }

    /** Spotify wrote [words] after [artist] on a song it marked as one it picked. */
    @Synchronized
    fun seen(words: String, artist: String) {
        // Asked on every change of a recommended song: written only when something is learned.
        val kept = kept()
        if (words.isBlank() || words in kept.believed) return
        val before = kept.heard[words]
        if (before != null && before.equals(artist, ignoreCase = true)) return
        val believed = if (before == null) kept.believed else (kept.believed + words).takeLast(MAX_WORDS)
        val heard = if (before == null) (kept.heard + (words to artist)).entries.toList().takeLast(MAX_WORDS) else (kept.heard - words).entries
        val json = JSONObject().put(BELIEVED, JSONArray(believed))
            .put(HEARD, JSONObject().apply { heard.forEach { (said, by) -> put(said, by) } })
        preferences.edit { putString(KEY, json.toString()) }
    }

    /**
     * The credit before Spotify's [words]. A new label must follow the album artist or a credit they
     * lead. After two independent artists confirm the label, it also works on compilations and on
     * guest appearances where the album artist comes second (Issue #1405).
     */
    fun credit(artist: String, album: String?, words: String): String {
        if (artist == album) return artist
        val cut = artist.substringBeforeLast(SPOTIFY_WORDS_AFTER)
        if (cut.isBlank()) return artist
        if (words in known()) return cut
        if (album.isNullOrBlank()) return artist
        if (cut != album && !cut.startsWith(album + SPOTIFY_WORDS_AFTER) && SongNames.leadArtist(cut) != album) return artist
        seen(words, album)
        return cut
    }

    /** Every set of words believed to be Spotify's. */
    fun known(): Set<String> = kept().believed.toSet()

    companion object {
        const val KEY = "spotify_recommended_words"
        private const val BELIEVED = "believed"
        private const val HEARD = "heard"

        /** A few languages', and a few heard once: names that would never be believed aren't kept forever. */
        private const val MAX_WORDS = 8
    }
}

/** What separates the extra words in a recommendation or the credits in a sponsored title. */
internal const val SPOTIFY_WORDS_AFTER = " • "

/** [artist] without any of Spotify's [words] after it, or as it is when it doesn't end with them. */
internal fun withoutRecommended(artist: String, words: Set<String>): String =
    words.firstNotNullOfOrNull { said -> artist.removeSuffix(SPOTIFY_WORDS_AFTER + said).takeIf { it != artist && it.isNotBlank() } } ?: artist

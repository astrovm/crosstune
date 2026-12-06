package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The words Spotify writes after the artist of a song it picked by itself, "Recommended for you" in the phone's
 * language, as Crosstune last cut them off. A song saved to Recent before Crosstune cut them still has them, with
 * nothing else saved to tell them from the artist (Issue #1415). Taken from Spotify itself, they need no word list.
 */
internal class RecommendedWords(private val preferences: SharedPreferences) {

    /** What Spotify wrote after [RECOMMENDED_AFTER] on a song it marked as one it picked. */
    fun seen(words: String) {
        // Read on every change of a recommended song: written only when they change, as when the phone's language does.
        if (words.isBlank() || preferences.getString(KEY, null) == words) return
        preferences.edit { putString(KEY, words) }
    }

    /** The words last seen, or null before Spotify picked a song while Crosstune followed it. */
    fun last(): String? = preferences.getString(KEY, null)

    private companion object {
        const val KEY = "spotify_recommended_words"
    }
}

/** [artist] without Spotify's [words] after it, or as it is when it doesn't end with them. */
internal fun withoutRecommended(artist: String, words: String?): String {
    if (words == null) return artist
    return artist.removeSuffix(RECOMMENDED_AFTER + words).takeIf { it.isNotBlank() } ?: artist
}

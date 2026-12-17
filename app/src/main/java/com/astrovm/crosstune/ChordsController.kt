package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** Looks up chord sheets for the lyrics shown, reusing kept sheets and managing the chords toggle. */
internal class ChordsController(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val chordFinder: ChordFinder?,
    private val wordLines: () -> List<String>,
    private val keptSheet: (MusicMetadata, List<String>) -> ChordSheet?,
    private val onNoChords: () -> Unit
) {
    private var uiState by screen
    private var chordsJob: Job? = null

    val activeJob: Job? get() = chordsJob?.takeIf { it.isActive }

    fun cancel() {
        chordsJob?.cancel()
    }

    /** Looks up the song's chords, while they're switched on and haven't been. */
    fun load() {
        val finder = chordFinder ?: return
        val song = uiState.lyricsFor ?: return
        val chords = uiState.chords
        val lines = wordLines()
        if (!chords.on || uiState.lyrics.isEmpty()) return
        if (chords.loading || chords.tried) return
        keptSheet(song, lines)?.let { sheet ->
            uiState = uiState.copy(chords = chords.copy(tried = true, sheet = sheet))
            return
        }
        scope.launchKept({ chordsJob = it }) {
            uiState = uiState.copy(chords = uiState.chords.copy(loading = true))
            val answer = finder.chordsOf(song, lines)
            val failure = when (answer) {
                ChordFinder.Chords.WikiTimedOut -> ChordFailure.WIKI_TIMEOUT
                ChordFinder.Chords.WikiCheck -> ChordFailure.WIKI_CHECK
                else -> null
            }
            uiState = uiState.copy(
                chords = uiState.chords.copy(
                    loading = false,
                    tried = true,
                    sheet = (answer as? ChordFinder.Chords.Found)?.sheet,
                    failed = failure != null || answer == ChordFinder.Chords.Unavailable,
                    failure = failure
                )
            )
            // Many songs in one have no one sheet to miss.
            if (answer == ChordFinder.Chords.None && !SongNames.manySongs(song)) onNoChords()
        }
    }

    /** Looks the chords up again, after a site wouldn't answer. */
    fun retry() {
        uiState = uiState.copy(chords = uiState.chords.copy(tried = false, failed = false, failure = null))
        load()
    }

    /**
     * Shows the song's chords over its words, from now on, or stops, and stops looking them up.
     * Switched on again, a song with no sheet, none found or a site that wouldn't answer, is looked up again.
     * A sheet is only ever there once looked up, so it alone says there's nothing to ask again.
     */
    fun setEnabled(on: Boolean) {
        preferences.edit { putBoolean(MainViewModel.KEY_CHORDS, on) }
        if (!on) chordsJob?.cancel()
        val chords = uiState.chords
        uiState = uiState.copy(chords = chords.copy(on = on, loading = on && chords.loading, tried = chords.sheet != null, failed = false, failure = null))
        load()
    }
}

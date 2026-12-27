package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Songs kept for offline, on [screen]: which are kept, and all their words screen may need fetched ahead, on a
 * network that costs no data, while there's room.
 */
internal class OfflineKeeping(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    /** Where they're kept; nullable so tests need none. */
    private val songs: OfflineSongs?,
    private val preferences: SharedPreferences,
    private val playback: PlaybackSource?,
    private val lyricsFinder: LyricsFinder?,
    private val artwork: ArtworkLoader,
    private val translator: Translator?,
    private val chordFinder: ChordFinder?,
    /** Where a song's words are read: the dictionary loads the first time, and the screen would freeze meanwhile. */
    private val readDispatcher: CoroutineDispatcher,
    /** The language a song's lines are translated into, or null when the reader needs no translation of them. */
    private val into: suspend (List<String>) -> String?,
    private val sameSong: (MusicMetadata, MusicMetadata) -> Boolean,
    /** The song a music app plays now, and how it's followed. */
    private val playing: () -> Pair<MusicMetadata, Following>?,
    /** Whether how a Japanese song's kanji are sung can be asked at all. */
    private val sings: Boolean,
    /** How a song's kanji are sung in its lines, read as the dictionary reads them; null when it couldn't be asked. */
    private val sungReadings: suspend (MusicMetadata, List<String>, List<LineReading>) -> List<ReadingFix>?,
    private val heardReadings: HeardReadingStore?,
) {
    private var uiState by screen

    /** Whether the phone's on a network that costs no data, the only one songs kept offline are fetched on. */
    private var unmetered = false

    fun unmeteredChanged(unmetered: Boolean) {
        this.unmetered = unmetered
        if (unmetered) fetchKept()
    }

    /** Keeps the song, album or playlist shown for offline, or lets it go when it's kept already. */
    fun keep() {
        val offline = songs ?: return
        val item = uiState.result ?: return
        scope.launch {
            val kept = offline.has(item)
            if (kept != null) offline.letGo(kept.id)
            else offline.keep(item).let { entry -> entry.songs.forEach { heardReadings?.pin(it, entry.id) } }
            showKept()
            // Kept while it plays, it's liked there now, not the next time it plays.
            playing()?.let { (song, following) -> likeKept(song, following) }
        }
    }

    /** Whether songs kept for offline are liked in the music app that plays them, so it downloads them too. */
    fun setLikes(on: Boolean) {
        uiState = uiState.copy(offlineLikes = on)
        preferences.edit { putBoolean(KEY_OFFLINE_LIKES, on) }
    }

    /**
     * Likes [song] in the app [following] it, when it's kept for offline and not liked there yet, so the
     * app downloads it too, as it does what's liked once that's switched on there. Only where the app shows
     * whether it's liked: its like goes on and off, so pressed blind it could unlike it. Once per song.
     */
    suspend fun likeKept(song: MusicMetadata, following: Following?) {
        if (!uiState.offlineLikes) return
        val offline = songs ?: return
        val liked = following?.like?.liked ?: return
        if (offline.likeOnce { sameSong(it, song) } && !liked) playback?.like(song)
    }

    /** How many megabytes what's kept for offline may take: none more is fetched past it. */
    fun setSpace(megabytes: Int) {
        uiState = uiState.copy(offlineSpaceMb = megabytes)
        preferences.edit { putInt(KEY_OFFLINE_SPACE, megabytes) }
        fetchKept()
    }

    suspend fun showKept() {
        val offline = songs ?: return
        showKept(offline)
        fetchKept()
    }

    /** Read first, as reading waits on storage and the state may change meanwhile, e.g. going offline. */
    private suspend fun showKept(offline: OfflineSongs) {
        val kept = offline.all()
        val used = offline.size()
        uiState = uiState.copy(keptOffline = kept, offlineUsedBytes = used)
    }

    /** The fetching going on, which a test waits to be over. */
    @VisibleForTesting
    internal var keeping: Job? = null
        private set

    /** Asked to fetch while fetching, as when a network comes back while the last one fails, it goes round again. */
    private var fetchAgain = false

    /**
     * How many times what's kept for offline was gone round, so a test can tell a request of one time
     * round from one of the next: their requests are the same, and the song's card asks its own too.
     */
    @VisibleForTesting
    @Volatile
    internal var rounds = 0
        private set

    /**
     * Fetches what each song kept for offline needs and isn't saved yet, one at a time, on a network
     * that costs no data, while there's room.
     */
    private fun fetchKept() {
        val offline = songs ?: return
        if (!unmetered) return
        if (keeping?.isActive == true) {
            fetchAgain = true
            return
        }
        scope.launchKept({ keeping = it }) {
            do {
                fetchAgain = false
                rounds++
                fetchEachKept(offline)
            } while (fetchAgain)
        }
    }

    private suspend fun fetchEachKept(offline: OfflineSongs) {
        for (kept in offline.all()) {
            for (song in kept.songs.filter { OfflineSongs.keyOf(it).let { key -> key !in kept.saved || key in kept.unread } }) {
                if (!unmetered || uiState.offlineUsedBytes >= uiState.offlineSpaceMb * MainViewModel.BYTES_PER_MB) return
                // Its words or chords unreachable for a moment, it's tried again on the next network. Only its sung
                // readings, it's kept without them for now and the next songs are fetched, and they're asked for on the next.
                when (withContext(Pinning(kept.id)) { fetchForOffline(song) }) {
                    Fetched.NOT -> return
                    Fetched.UNREAD -> offline.saved(kept.id, song, unread = true)
                    Fetched.ALL -> offline.saved(kept.id, song)
                }
                showKept(offline)
            }
        }
    }

    /** What a song kept for offline could fetch: all it needs, all but its sung readings, or not its words or chords. */
    private enum class Fetched { ALL, UNREAD, NOT }

    /**
     * Looks up all the song's words screen may need, as it's set to show them: the words and their
     * timing, their translation, chords, how Japanese ones are sung, and its cover. How much it could.
     */
    private suspend fun fetchForOffline(song: MusicMetadata): Fetched {
        val lyrics = lyricsFinder?.lyricsOf(song) ?: return Fetched.ALL
        song.artworkUrl?.let { artwork.keep(it) }
        if (lyrics == LyricsFinder.Lyrics.Unavailable) return Fetched.NOT
        val found = lyrics as? LyricsFinder.Lyrics.Found ?: return Fetched.ALL
        val lines = found.lines.map { it.text }.ifEmpty { found.words.lines() }
        if (uiState.learning.translation) into(lines)?.let { translator?.translate(lines, it) }
        if (uiState.chords.on && !fetchChords(song, lines)) return Fetched.NOT
        val script = Readings.scriptOf(lines)
        // Asked as when the words show: romaji and kana are made from the readings too.
        val sung = if (uiState.learning.reads && script == Script.JAPANESE) sungReadings(song, lines, withContext(readDispatcher) { Readings.of(lines, script) }) else emptyList()
        // Readings turned off while UtaTen was asked: none are wanted any more, so the song has all it needs.
        return if (sung != null || !sings || !uiState.learning.reads) Fetched.ALL else Fetched.UNREAD
    }

    /** Looks up the song's chords, and says whether it could: there may be none. */
    private suspend fun fetchChords(song: MusicMetadata, lines: List<String>): Boolean = when (chordFinder?.chordsOf(song, lines)) {
        ChordFinder.Chords.Unavailable, ChordFinder.Chords.WikiTimedOut, ChordFinder.Chords.WikiCheck -> false
        else -> true
    }

    companion object {
        const val KEY_OFFLINE_SPACE = "offline_space_mb"
        const val KEY_OFFLINE_LIKES = "offline_likes"
    }
}

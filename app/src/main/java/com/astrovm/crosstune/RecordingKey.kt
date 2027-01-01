package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Keeps different performances and video edits from sharing lyrics or corrections. */
internal object RecordingKey {
    /**
     * Name, then the recording the player or link names, the length and the instrumental album, each only when known.
     * When none of those tells two takes apart (the same title, artist and length, and a player that names neither an
     * album nor its own recording), they share one key and one cache entry: nothing better can be known about them.
     */
    fun of(song: MusicMetadata): String {
        val name = "${SongNames.normalize(song.title)}\u0000${SongNames.normalize(song.artist)}"
        val recording = song.recordingId ?: track(song.url)?.let { "${it.service}:${it.id}" }
        return name + recording?.let { "\u0000$it" }.orEmpty() + song.lengthMs?.takeIf { it > 0 }?.let { "\u0000$it" }.orEmpty() +
            instrumentalAlbumKey(song)?.let { "\u0000$it" }.orEmpty()
    }

    /** What [song]'s words are kept under. The signs of a name that's nothing else come first: "♪" isn't "★". */
    fun ofWords(song: MusicMetadata): String = signsAlone(song.title) + signsAlone(song.artist) + of(song)

    /**
     * Every key [song]'s words may be kept under, [ofWords] first. Before the signs were in it, "♪" and "★" shared one, which is
     * this song's only when it says which recording it is.
     */
    fun everyOfWords(song: MusicMetadata): List<String> =
        listOfNotNull(ofWords(song), withLinkWhenIdBlank(song).takeIf { identifiesRecording(song) }).distinct()

    /** The start of [ofWords] for any recording of [song]. */
    fun nameOfWords(song: MusicMetadata): String = ofWords(MusicMetadata(song.title, song.artist))

    /** A blank player ID cannot distinguish tracks, so use the link when it names one. */
    fun withLinkWhenIdBlank(song: MusicMetadata): String = of(song.copy(recordingId = song.recordingId?.takeIf { it.isNotBlank() }))

    /** Whether the player or link identifies a recording, rather than only naming the song. */
    fun identifiesRecording(song: MusicMetadata): Boolean = song.recordingId?.takeIf { it.isNotBlank() }?.let {
        !it.substringAfter(':').startsWith("duration:")
    } ?: (track(song.url) != null)

    /** A file URL, or the media session of a local-library player that may supply only an opaque ID. */
    fun localFile(song: MusicMetadata): Boolean {
        fun file(value: String) = (value.startsWith('/') && !value.startsWith("//")) ||
            value.startsWith("file://", ignoreCase = true) || value.startsWith("content://", ignoreCase = true)
        song.url?.takeIf(String::isNotBlank)?.let { return file(it) }
        val id = song.recordingId
        val app = if (id != null) id.substringBefore(':') else song.playedBy
        return app in LOCAL_PLAYERS || (id != null && file(id.substringAfter(':', "")))
    }

    /** Local-library players whose media sessions may supply only an opaque ID rather than a file or content URI. */
    private val LOCAL_PLAYERS = setOf(
        "ch.blinkenlights.android.vanilla", // Vanilla Music
        "chr_56.phonograph_plus", // Phonograph Plus
        "code.name.monkey.retromusic", // Retro Music
        "com.Project100Pi.themusicplayer", // Pi Music Player
        "com.aimp.player", // AIMP
        "com.android.music", // AOSP Music
        "com.foobar2000.foobar2000", // foobar2000
        "com.frolo.muse", // Frolomuse
        "com.jetappfactory.jetaudio", // jetAudio
        "com.jetappfactory.jetaudioplus", // jetAudio+
        "com.jrtstudio.AnotherMusicPlayer", // Rocket Player
        "com.kabouzeid.gramophone", // Phonograph
        "com.kodarkooperativet.blackplayerex", // BlackPlayer EX
        "com.kodarkooperativet.blackplayerfree", // BlackPlayer
        "com.mardous.booming", // Booming Music
        "com.maxmpz.audioplayer", // Poweramp
        "com.neutroncode.mp", // Neutron Music Player
        "com.neutroncode.mpeval", // Neutron Music Player (Eval)
        "com.piyush.music", // Oto Music
        "com.rhmsoft.pulsar", // Pulsar
        "com.rhmsoft.pulsar.pro", // Pulsar Pro
        "com.sec.android.app.music", // Samsung Music
        "com.shaiban.audioplayer.mplayer", // Muzio Player
        "com.simplemobiletools.musicplayer", // Simple Music Player
        "com.sonyericsson.music", // Sony Music
        "com.tbig.playerpro", // PlayerPro
        "com.tbig.playerprotrial", // PlayerPro Trial
        "gonemad.gmmp", // GoneMAD Music Player
        "in.krosbits.musicolet", // Musicolet
        "io.github.muntashirakon.Music", // Metro
        "org.akanework.gramophone", // Gramophone
        "org.fossify.musicplayer", // Fossify Music Player
        "org.lineageos.eleven", // LineageOS Eleven
        "org.lineageos.twelve", // LineageOS Twelve
        "org.oxycblt.auxio", // Auxio
        "player.phonograph.plus" // Phonograph Plus (Play)
    )

    /** Words from another take can only be borrowed offline within the same instrumental album, or with none known for either. */
    fun sameInstrumentalAlbum(key: String, song: MusicMetadata): Boolean =
        key.substringAfterLast('\u0000').takeIf { it.startsWith(INSTRUMENTAL_ALBUM_PREFIX) } == instrumentalAlbumKey(song)

    private const val INSTRUMENTAL_ALBUM_PREFIX = "album:"

    private val pluralInstrumental = Regex("(?<=instrumental)s\\b", RegexOption.IGNORE_CASE)

    /** Whether [a] and [b] name one album, as "Album (Instrumental)" and "Album (Instrumentals)" do. */
    fun sameAlbum(a: String, b: String) = albumName(a) == albumName(b)

    private fun albumName(album: String) = SongNames.normalize(album.replace(pluralInstrumental, ""))

    private fun instrumentalAlbumKey(song: MusicMetadata): String? =
        song.instrumentalAlbum?.let { INSTRUMENTAL_ALBUM_PREFIX + albumName(it) }

    /** The length a cache [key] holds, ahead of the album it may end with. */
    fun lengthIn(key: String): Long? =
        key.split('\u0000').dropLastWhile { it.startsWith(INSTRUMENTAL_ALBUM_PREFIX) }.drop(3).lastOrNull()?.toLongOrNull()

    /** YouTube's exact video, when the link is known. A search match isn't the playing video. */
    fun youTubeId(song: MusicMetadata): String? {
        return track(song.url)?.takeIf { it.service in setOf(MusicService.YOUTUBE, MusicService.YOUTUBE_MUSIC) }?.id
    }

    /**
     * [song] as the app [playing] it has it: its recording and its length, and its link, or the one it
     * was opened by when the app gives none, as YouTube Music doesn't.
     */
    fun asPlayed(song: MusicMetadata, playing: MusicMetadata, sourceUrl: String? = song.url): MusicMetadata =
        song.copy(
            recordingId = playing.recordingId, lengthMs = playing.lengthMs, heardLengthMs = song.heardLengthMs ?: song.lengthMs,
            url = playing.url ?: song.url,
            album = playing.album ?: song.album?.takeIf { sameRecording(song, playing, sourceUrl) }
        )

    private fun track(url: String?): MusicLink? =
        (url?.let(MusicLinks::parse) as? LinkInput.Link)?.link?.takeIf { it.type == ItemType.TRACK }

    /** A track on its own service, whether it was linked from an album or on its own. */
    fun trackIdentity(url: String?): Pair<MusicService, String>? {
        val track = track(url) ?: return null
        return (track.service ?: return null) to track.id
    }

    private const val TIDAL_TRACK = "TRACK::"

    /** TIDAL reports the same media ID it takes to play a recording. */
    fun tidalMediaId(url: String?): String? {
        val number = track(url)?.takeIf { it.service == MusicService.TIDAL }?.id?.toLongOrNull() ?: return null
        return if (number > 0) "$TIDAL_TRACK$number" else null
    }

    /** A duration alone can't distinguish a clean recording from the explicit edition. */
    fun tidalRecording(recording: String?): String? =
        recording?.takeIf { it.startsWith("${MusicService.TIDAL.packageName}:$TIDAL_TRACK") }

    fun anotherTidalTrack(recording: String?, url: String?): Boolean {
        val current = tidalRecording(recording) ?: return false
        val requested = tidalMediaId(url) ?: return false
        return current != "${MusicService.TIDAL.packageName}:$requested"
    }

    /** A player can omit the album. Keep the link's evidence only for an identified recording. */
    private fun sameRecording(song: MusicMetadata, playing: MusicMetadata, sourceUrl: String?): Boolean {
        val asked = trackIdentity(sourceUrl)
        val played = trackIdentity(playing.url)
        if (asked != null && played != null) return asked == played
        val id = playing.recordingId ?: return false
        return id == song.recordingId && !id.substringAfter(':').startsWith("duration:")
    }

    /** Android players can omit the ID, as YouTube Music does; their duration still separates edits. */
    fun playing(app: String, id: String?, durationMs: Long?): String? {
        if (!id.isNullOrBlank()) return "$app:$id"
        return durationMs?.takeIf { it > 0 }?.let { "$app:duration:$it" }
    }
}

/**
 * How long apps say a song is, kept steady: YouTube Music says the same song is 220 seconds long one
 * moment and 221 the next, which would make it another recording, with its own words and timing
 * kept apart, and no longer the song followed. A length within [SAME_MS] of one said before for the
 * song, by any app, is that one. Kept in [preferences], so it stays the same from day to day.
 */
internal class SteadyLengths(private val preferences: SharedPreferences) {
    private val seen: JSONObject by lazy { runCatching { JSONObject(preferences.getString(KEY, null) ?: "{}") }.getOrElse { JSONObject() } }
    /** Lengths removed as possible ads still identify recordings that were keyed before the removal. */
    private val identities: JSONObject by lazy { runCatching { JSONObject(preferences.getString(IDENTITIES_KEY, null) ?: "{}") }.getOrElse { JSONObject() } }
    /** The apps that said each new length in this run; a length said by another app is not an ad's alone. */
    private val fresh = mutableMapOf<Pair<String, Long>, MutableSet<String>>()

    @Synchronized
    fun of(title: String, artist: String, lengthMs: Long, app: String = ""): Long {
        val key = keyOf(title, artist)
        val known = seen.optJSONArray(key) ?: JSONArray()
        val identity = identities.optJSONArray(key) ?: known
        val matching = identity.matching(lengthMs)
        val chosen = matching ?: lengthMs
        if ((0 until known.length()).any { known.getLong(it) == chosen }) {
            fresh[key to chosen]?.add(app)
            return chosen
        }
        seen.remove(key)
        seen.put(key, known.put(chosen))
        if (identity !== known && matching == null) identities.put(key, identity.put(chosen))
        fresh[key to chosen] = mutableSetOf(app)
        // The songs heard longest ago go first once there are many.
        while (seen.length() > MAX_SONGS) {
            val oldest = seen.keys().next()
            seen.remove(oldest)
            identities.remove(oldest)
            fresh.keys.removeAll { it.first == oldest }
        }
        preferences.edit { putString(KEY, seen.toString()); putString(IDENTITIES_KEY, identities.toString()) }
        return chosen
    }

    private fun JSONArray.matching(lengthMs: Long): Long? =
        (0 until length()).map(::getLong).firstOrNull { abs(it - lengthMs) <= SAME_MS }

    /** A replay can give a rounded duration for a length already keyed on an earlier play.
     * Resolve it just as [of] would, without inserting a length or claiming another app's. */
    @Synchronized
    fun forgetAd(title: String?, artist: String?, reported: Long, app: String) {
        val name = title.orEmpty()
        val credit = artist.orEmpty()
        val key = keyOf(name, credit)
        val identity = identities.optJSONArray(key) ?: seen.optJSONArray(key) ?: return
        val saved = identity.matching(reported) ?: return
        forget(name, credit, saved, app)
    }

    /** The lengths said before for the song, by any app. */
    @Synchronized
    fun known(title: String, artist: String): List<Long> = seen.optJSONArray(keyOf(title, artist))?.let { known -> (0 until known.length()).map(known::getLong) }.orEmpty()

    /**
     * [lengthMs] turned out not to be the song's, as an ad's that played under its name: it's no longer one said for
     * it. Only when this app alone said it since Crosstune started: a length kept from before or said by another app
     * is a take of the song, however near an ad's length.
     */
    @Synchronized
    fun forget(title: String, artist: String, lengthMs: Long, app: String = "") {
        val key = keyOf(title, artist)
        if (fresh[key to lengthMs] != setOf(app)) return
        fresh.remove(key to lengthMs)
        if (!identities.has(key)) identities.put(key, JSONArray(known(title, artist)))
        while (identities.length() > MAX_SONGS) identities.remove(identities.keys().next())
        val kept = known(title, artist).filter { it != lengthMs }
        if (kept.isEmpty()) seen.remove(key) else seen.put(key, JSONArray(kept))
        preferences.edit { putString(KEY, seen.toString()); putString(IDENTITIES_KEY, identities.toString()) }
    }

    private fun keyOf(title: String, artist: String) = "${SongNames.normalize(title)}\u0000${SongNames.normalize(artist)}"

    companion object {
        const val SAME_MS = 1_500L
        private const val MAX_SONGS = 500
        private const val KEY = "song_lengths"
        private const val IDENTITIES_KEY = "song_length_identities"
    }
}

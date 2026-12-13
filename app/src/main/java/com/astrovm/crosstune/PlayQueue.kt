package com.astrovm.crosstune

import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * A playlist longer than YouTube takes in one queue, played through by Crosstune: YouTube or YouTube
 * Music is asked for [MainViewModel.MAX_QUEUE] songs at a time, and for the next ones as the last of
 * those ends. An app that takes no list, [MusicService.playsSongBySong], is asked for one song at a
 * time instead, or opened on it, by its own link, where it plays none asked for. Kept on disk, so it carries on after Android stops Crosstune, which it starts again
 * to show it what plays. A list as short as one part is followed too, for the player to show it.
 */
internal class PlayQueue(
    private val playback: PlaybackSource,
    /** [tracks] as one queue in a [MusicService], see [ExactMatcher.youtubeQueue]. */
    private val queueOf: suspend (MusicService, List<MusicMetadata>) -> YouTubeQueue?,
    /** A song's own link in a [MusicService], see [ExactMatcher.find]; null where it isn't found. */
    private val linkOf: suspend (MusicService, MusicMetadata) -> String?,
    private val file: File,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Whether an app is installed; see [sameApp]. */
    private val installed: (String) -> Boolean = { false },
    /** Whether the screen's turned on for Spotify to play the next song, as set in Settings. */
    private val wakes: () -> Boolean = { false },
    /** The time, for how long a song's played across the waits for it, see [HeldPlay]. */
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private var playing: Playing? = null
        set(value) {
            field = value
            shown.value = value
        }

    /** [playing], for the player to show what plays from it. */
    private val shown = MutableStateFlow<Playing?>(null)
    private var job: Job? = null
    private var next: Deferred<YouTubeQueue?>? = null

    /** Where in the part the app is, once it plays one of its songs. */
    private var at = -1

    /** What the app played as the part was asked of it, still from before the part until it plays something else. */
    private var before: AppPlays? = null

    /** The app's number for [before]: all it numbered no higher it queued before the part. */
    private var floor: Long? = null

    /** The song that ends the part, as the app names it, while it plays and more of the list comes after it. */
    private val onLast = MutableStateFlow<MusicMetadata?>(null)

    /** A skip during a save must let the listener finish marking the old song before changing parts. */
    private val hearing = Mutex()

    /** Going on to the next part, which skipping and the app moving on may both ask for at once. */
    private var moving: Job? = null

    /** Active while a single-song lookup waits, so stale updates for the previous song don't mark the next copy heard. */
    private var looking: Job? = null

    /**
     * Plays on through [tracks], the list called [name], in [app], after the [part] of them it was
     * just asked for, which ends at [to]; any playlist played through before stops.
     */
    suspend fun play(tracks: List<MusicMetadata>, service: MusicService, app: String, to: Int, part: List<MusicMetadata>, name: String? = null) {
        stop()
        // TIDAL can already be playing the requested song by the time its command returns.
        before = playback.plays(app).first()?.takeUnless { now ->
            service == MusicService.TIDAL && now.playing && part.any { sameEntry(it, now.song) }
        }
        // An app numbering songs by what they are, as TIDAL does, numbers nothing in order.
        floor = before?.queueId?.takeUnless { service.playsSongBySong }
        start(Playing(tracks, service, app, minOf(to, tracks.size), part, name = name))
    }

    /**
     * [playback], where skipping on from the song that ends the part plays the next part at once,
     * even where the app can't skip on by itself, as YouTube can't from a list's last song. Back
     * stays the app's, as it can't be asked to start a part at its last song. A song of the list
     * shows it's from it, with the list's songs still to come up next.
     */
    fun skipping(playback: PlaybackSource): PlaybackSource = object : PlaybackSource by playback {
        override fun follow(song: MusicMetadata, app: String?, session: Int?): Flow<Following?> = combine(playback.follow(song, app, session), onLast, shown) { following, last, list ->
            if (following == null) return@combine null
            val canAdvance = if (list?.service == MusicService.SPOTIFY) {
                list.app == following.appPackage && list.moreAfter(song)
            } else last != null && sameEntry(last, song)
            val skips = if (canAdvance) following.copy(canSkipNext = true) else following
            // In the app it's played through, not another that happens to play one of its songs.
            list?.takeIf { sameApp(it.app, following.appPackage, installed) && it.tracks.any { track -> sameEntry(track, song) } }?.let { skips.playedFrom(it) } ?: skips
        }

        private fun PlaybackSource.holding(song: MusicMetadata, app: String?, session: Int?) =
            matching(song)
                .filter { session == null || it.session == session }
                .filter { app == null || it.app == app }
                .maxByOrNull { if (it.playing) 1 else 0 }

        override fun skip(song: MusicMetadata, next: Boolean, app: String?, session: Int?) {
            val list = playing
            if (next && !song.unnamed && list?.service == MusicService.SPOTIFY) {
                return skipSpotify(list, song, app, session)
            }
            val last = onLast.value
            if (!next || last == null || !sameEntry(last, song)) return playback.skip(song, next, app, session)
            if (session != null && playback.holding(song, app, session) == null) return
            onLast.value = null
            startNext()
        }

        // The player or lyrics can skip before the queue hears Spotify or finishes saving its song number.
        // The live session already tells us whether it's on the one song we opened.
        private fun skipSpotify(list: Playing, song: MusicMetadata, app: String?, session: Int?) {
            val current = playback.holding(song, app, session) ?: return
            if (current.app != list.app) return playback.skip(song, true, app, session)
            if (moving?.isActive == true) return
            if (!list.moreAfter(song)) return playback.skip(song, true, app, session)
            scope.launch {
                hearing.withLock {
                    if (playing?.part !== list.part) return@withLock
                    startNext()
                }
            }
        }
    }

    private fun Playing.moreAfter(song: MusicMetadata) = to < tracks.size && part.any { sameEntry(it, song) }

    /** Stops playing through the playlist; the app plays on as it would. */
    fun stop() {
        onLast.value = null
        back?.cancel()
        job?.cancel()
        job = null
        moving?.cancel()
        moving = null
        forgetNext()
        playing = null
        file.delete()
    }

    /** Moves the list's song still to ask for at [from], among those, to [to], so it plays then. */
    suspend fun move(from: Int, to: Int) {
        val queue = playing ?: return
        val later = queue.tracks.drop(queue.to).toMutableList()
        if (from !in later.indices || to !in later.indices) return
        later.add(to, later.removeAt(from))
        // The next part was looked up in the order before.
        forgetNext()
        save(queue.copy(tracks = queue.tracks.take(queue.to) + later))
    }

    /** Plays the list on from its song still to ask for at [index], among those, past the ones before it. */
    suspend fun playFrom(index: Int) {
        val queue = playing ?: return
        if (index !in 0 until queue.tracks.size - queue.to) return
        forgetNext()
        val selected = queue.copy(to = queue.to + index)
        if (queue.service == MusicService.TIDAL) return startNext(selected)
        save(selected)
        startNext()
    }

    private fun forgetNext() {
        next?.cancel()
        next = null
    }

    /** Carries on with the playlist being played through when Crosstune was stopped, if there was one. */
    fun resume() {
        if (playing != null) return
        scope.launch {
            val kept = withContext(ioDispatcher) { read() } ?: return@launch
            if (playing == null) start(kept)
        }
    }

    private suspend fun start(queue: Playing) {
        at = -1
        save(queue)
        scope.launchKept({ job = it }) {
            playback.plays(queue.app).collect { now -> if (now != null) hearing.withLock { heard(now) } }
        }
    }

    private suspend fun heard(now: AppPlays) {
        if (looking?.isActive == true) return
        val queue = playing ?: return
        onLast.value = null
        if (now == before) return
        before = null
        if (isBeforeFloor(now)) return
        val part = queue.part
        val named = part.indexOfFirst { sameEntry(it, now.song) }
        // Once one of the part's songs is seen with the app's number for it, the app's numbers say
        // where it is, whatever it calls the songs.
        // The song it was on, by another number, was numbered anew, as YouTube Music may as it fills a
        // list it had stopped on with another, first saying the song by its old one, and Spotify does
        // as it loads a song opened, first saying it by the number of the one before: they count from there.
        val first = firstQueueId(queue, now, named)
        val numbered = first != null && now.queueId != null
        val byNumber = numbered && !queue.bySong
        val index = if (byNumber) (now.queueId - first).toInt() else named
        // Named as another of the part's songs than its number says, the numbers are another queue's: the app
        // started over, as YouTube Music numbers from 1 again once it was stopped, and plays something else.
        if (byNumber && wrongNumberedSong(part, index, named, now.song)) return stop()
        when {
            // The part's last song played to its end, and the app stopped there, as YouTube does.
            index == part.lastIndex && now.ended -> startNext()
            index in part.indices -> markHeardInPart(queue, index, now.song)
            // Still what played before the part when at < 0.
            at >= 0 -> movedPastPart(queue, now, first, index, numbered)
        }
    }

    private fun wrongNumberedSong(part: List<MusicMetadata>, index: Int, named: Int, song: MusicMetadata) =
        named >= 0 && part.getOrNull(index)?.let { !sameEntry(it, song) } == true

    private fun isBeforeFloor(now: AppPlays): Boolean =
        floor.let { it != null && now.queueId != null && now.queueId <= it }

    private suspend fun firstQueueId(queue: Playing, now: AppPlays, named: Int): Long? {
        val id = now.queueId ?: return queue.first
        val kept = queue.first?.takeUnless { named >= 0 && named == at && id - named != it }
        return kept ?: (id - named).takeIf { named >= 0 }?.also { save(queue.copy(first = it)) }
    }

    private suspend fun markHeardInPart(queue: Playing, index: Int, song: MusicMetadata) {
        at = index
        val was = checkNotNull(playing)
        if (index !in was.heard) save(was.copy(heard = was.heard + index))
        // The last of the part played in order, or, shuffled, the last of its songs to play.
        val ends = checkNotNull(playing).heard.size == queue.part.size && (index == queue.part.lastIndex || index !in was.heard)
        if (ends && was.to < was.tracks.size) onLast.value = song
        if (next == null && !queue.bySong) lookAhead()
    }

    /**
     * On from the part's last song, or shuffled, from all of them, to what the app plays after it;
     * one by one, what comes right after the song in the app's queue, as its radio does, or, as
     * Spotify keeps nothing before the song in its queue, what it numbers next, as its album.
     */
    private fun movedPastPart(queue: Playing, now: AppPlays, first: Long?, index: Int, numbered: Boolean) {
        val reachedEnd = at == queue.part.lastIndex || queue.heard.size == queue.part.size
        when {
            reachedEnd && nextAfterPart(queue, now, first, index) -> startNext()
            // Nothing before it in the app's queue yet: TIDAL goes on to its radio a moment before it
            // puts it there, after the song.
            numbered && queue.bySong && now.previousId == null -> Unit
            // Something else was picked to play; without numbers, it may only be the app's own name for one of the part's songs.
            numbered -> stop()
        }
    }

    private fun nextAfterPart(queue: Playing, now: AppPlays, first: Long?, index: Int): Boolean = when {
        // Without a number, any song found by name already went through the in-part branch above.
        first == null || now.queueId == null -> true
        queue.bySong -> now.previousId == first || now.queueId == first + 1
        else -> index == queue.part.size
    }

    /**
     * [following], a song of [list], played from it: next, what the app has of the part, before
     * anything it plays on with after it, e.g. its radio, then the list's songs still to ask for.
     * An app that takes no list has only its radio after the song.
     */
    private fun Following.playedFrom(list: Playing): Following {
        val queued = if (list.bySong) emptyList() else upNext.takeWhile { next -> list.part.any { sameEntry(it, MusicMetadata(next.title, next.artist)) } }
        return copy(from = list.name, upNext = queued + list.tracks.drop(list.to).map { Queued(it.title, it.artist, art = it.artworkUrl) })
    }

    /** The same song of the list, in whatever version the app found it: live, remastered, its video. */
    private fun sameEntry(song: MusicMetadata, plays: MusicMetadata) = SongNames.sameArtist(song.artist, plays.artist) &&
        SongNames.titleNames(song.title).any { name -> SongNames.titleNames(plays.title).any { SongNames.same(SongNames.bareTitle(name), SongNames.bareTitle(it)) } }

    /** The next part as one queue, looked up while this one plays, so it's there as this one ends. */
    private fun lookAhead(): Deferred<YouTubeQueue?> {
        val queue = checkNotNull(playing)
        val rest = queue.tracks.subList(queue.to, minOf(queue.to + MainViewModel.MAX_QUEUE, queue.tracks.size))
        return scope.async { if (rest.isEmpty()) null else queueOf(queue.service, rest) }.also { next = it }
    }

    private fun startNext(selected: Playing? = null) {
        // An explicit selection supersedes a skip, even when its command is waiting for delivery.
        if (moving?.isActive == true && selected == null) return
        val queue = selected ?: checkNotNull(playing)
        moving?.cancel()
        scope.launchKept({ moving = it }) {
            if (queue.bySong) return@launchKept playSong(queue)
            val list = (next ?: lookAhead()).await() ?: return@launchKept stop()
            next = null
            at = -1
            save(queue.copy(to = minOf(queue.to + MainViewModel.MAX_QUEUE, queue.tracks.size), part = list.songs, first = null, heard = emptySet()))
            if (!playback.playList(queue.app, list.url)) stop()
        }
    }

    /**
     * Ask for the next recording by its link, falling back to a name search in TIDAL. Open Spotify on
     * its own link, skipping songs that aren't found there.
     */
    private suspend fun playSong(queue: Playing) {
        back?.cancel()
        val from = playback.plays(queue.app).first()
        looking = moving
        var current = queue
        while (true) {
            val song = current.tracks.getOrNull(current.to) ?: return stop()
            at = -1
            val part = listOf(song)
            save(current.copy(to = current.to + 1, part = part, first = null, heard = emptySet()))
            val link = linkOf(current.service, song)
            // Keep any reordering, but leave a replacement list or a different session alone.
            val latest = playing ?: return
            if (latest.part !== part) return
            if (overridden(latest, from)) return stop()
            if (current.service.playsAskedSongs) {
                looking = null
                if (!playback.playSong(song, current.app, link)) stop()
                return
            }
            if (link != null) return openSong(latest, song, link)
            current = latest
        }
    }

    private suspend fun overridden(queue: Playing, from: AppPlays?): Boolean {
        if (from == null) return false
        val now = playback.plays(queue.app).first()
        if (now == null && playback.adUpdates(queue.app).first()) return false
        return from.overriddenBy(now)
    }

    /** Don't restart a paused player or displace a choice made in the music app during the lookup. */
    private fun AppPlays.overriddenBy(now: AppPlays?): Boolean {
        if (now == null || now.session != session) return true
        if (!paused && now.paused) return true
        // TIDAL and Spotify can reach their own next song while we are still looking up ours.
        val fromId = queueId
        val nowId = now.queueId
        if (fromId != null && nowId != null && nowId != fromId) {
            return now.previousId != fromId && nowId != fromId + 1
        }
        return song.title != now.song.title || song.artist != now.song.artist || song.changedEdition(now.song)
    }

    private fun MusicMetadata.changedEdition(now: MusicMetadata): Boolean {
        val before = RecordingKey.tidalRecording(recordingId) ?: return false
        val after = RecordingKey.tidalRecording(now.recordingId) ?: return false
        return before != after
    }

    /**
     * Opens [song] of [queue] by its [link]. Spotify plays one opened with the screen off or locked only
     * once it's in front, as the phone's unlocked, and plays its album on meanwhile. With nothing to
     * unlock, the screen turned on does, when set to; otherwise what it went on to is
     * paused, so the list waits.
     */
    private suspend fun openSong(queue: Playing, song: MusicMetadata, link: String) {
        val mayComeBack = playback.unlockGuard()
        val inUse = mayComeBack()
        val woken = !inUse && wakes() && playback.lockless()
        if (woken) playback.wakeScreen()
        if (!inUse && !woken) playback.plays(queue.app).first()?.let { playback.playPause(it.song, play = false) }
        looking = null
        if (!playback.openSong(queue.app, link)) return stop()
        // Nobody's looking, so Crosstune doesn't come back over it.
        if (!inUse) return
        // Back over the app once it plays the song, as the words are Crosstune's, after any ads it plays first, as Spotify's
        // free plan does. Waited for apart, so the list still goes on meanwhile, as to a song picked from it.
        // Played, not only named: Spotify names the song as it loads it, before the ads it plays first. Then on it for a moment,
        // paused or not: Spotify says an ad's playing state under the song's name a moment before it marks the ad.
        scope.launchKept({ back = it }) {
            val play = HeldPlay<AppPlays?>(now)
            val plays = seenAfterAnyAds(playback.adUpdates(queue.app), play) { withinMs ->
                withTimeoutOrNull(withinMs) {
                    playback.plays(queue.app).firstHeld(
                        SONG_HELD_MS, keeps = { it != null && sameEntry(song, it.song) }, starts = { it?.playing == true },
                        playBeforePauseMs = queue.service.playBeforePauseMs(), play = play
                    )
                }
            }
            // Locked meanwhile, nobody's looking any more.
            if (plays != null && mayComeBack()) playback.comesBack()
        }
    }

    /**
     * Waiting for the song last opened to play, to come back over its app then: none once another's opened, the list
     * stops, or the player's closed, see [leaveBe].
     */
    private var back: Job? = null

    /** Doesn't come back over the app for the song last opened, as the user's left the player: the list plays on. */
    fun leaveBe() {
        back?.cancel()
    }

    private suspend fun save(queue: Playing) {
        playing = queue
        val json = queue.json()
        withContext(ioDispatcher) {
            try {
                file.writeWhole(json)
            } catch (_: IOException) {
                // Not kept, it only won't carry on after Crosstune is stopped.
            }
        }
    }

    // Unreadable, or from another version, there's nothing to carry on.
    private fun read(): Playing? = runCatching { if (file.isFile) Playing.from(JSONObject(file.readText())) else null }.getOrNull()

    /**
     * The playlist's [tracks], played through in [app], of [service]: the part playing ends at [to],
     * holding the songs found of those, its [part]; [first] is the app's number for the first of
     * them in its queue, once seen, and [heard] where in the part each song it played is, as
     * shuffled there, it plays them out of order. [name] is the list's, when it has one.
     */
    private data class Playing(
        val tracks: List<MusicMetadata>,
        val service: MusicService,
        val app: String,
        val to: Int,
        val part: List<MusicMetadata>,
        val first: Long? = null,
        val heard: Set<Int> = emptySet(),
        val name: String? = null
    ) {
        val bySong: Boolean get() = service.playsSongBySong

        fun json(): String = JSONObject()
            .put("tracks", songs(tracks))
            .put("service", service.name)
            .put("app", app)
            .put("to", to)
            .put("part", songs(part))
            .putOpt("first", first)
            .put("heard", JSONArray(heard.sorted()))
            .putOpt("name", name)
            .toString()

        companion object {
            fun from(json: JSONObject): Playing? = Playing(
                songs(json.getJSONArray("tracks")),
                MusicService.fromName(json.getString("service")) ?: return null,
                json.getString("app"),
                json.getInt("to"),
                songs(json.getJSONArray("part")),
                if (json.has("first")) json.getLong("first") else null,
                json.optJSONArray("heard")?.let { heard -> (0 until heard.length()).mapTo(mutableSetOf(), heard::getInt) }.orEmpty(),
                json.optString("name").ifEmpty { null }
            )

            /** Each song as its name, its artist's, its link, as Recent keeps a playlist's, and its cover's, to show up next. */
            private fun songs(songs: List<MusicMetadata>) = JSONArray().apply {
                songs.forEach { put(JSONArray().put(it.title).put(it.artist).put(it.url.orEmpty()).put(it.artworkUrl.orEmpty()).withRecording(it)) }
            }

            private fun songs(json: JSONArray) = (0 until json.length()).map { index ->
                val song = json.getJSONArray(index)
                // Kept before covers were, a song has none.
                song.listedSong(song.getString(0), song.getString(1), song.optString(3), song.getString(2))
            }
        }
    }
}

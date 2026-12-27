package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CheckedPlayerSong(val song: Heard.Song, val destination: Destination, val lookup: ExactMatcher.Lookup)

/** Saved links keep what the service returned, so turning the setting off brings it back. */
internal fun String.forSharing(): String = TrackingLinks.clean(this)

/** Resolves links and searches, prepares destinations, loads playlist covers, and manages Recent history. */
internal class SearchAndRecent(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val resolver: LinkResolver,
    private val matcher: ExactMatcher,
    private val songSearcher: SongSearcher?,
    private val tutor: ChatGptTutor?,
    private val historyStore: HistoryStore,
    private val playback: PlaybackSource?,
    private val qobuzNumbers: QobuzNumbers?,
    private val effectChannel: Channel<Effect>,
    private val usesChatGpt: () -> Boolean,
    private val forgetHeld: () -> Unit,
    private val cancelContentWork: (closesPlayer: Boolean, keepsWords: Boolean) -> Unit,
    private val cancelTrackWork: () -> Unit,
    private val adoptDefault: (Destination) -> Unit,
    private val selectNotFoundAction: (NotFoundAction) -> Unit,
    private val showError: (AppError) -> Unit,
    private val lookAhead: () -> Unit,
    private val isInstalled: (String) -> Boolean,
    private val playResult: (tapped: Boolean) -> Unit,
    private val playOn: suspend (List<MusicMetadata>, MusicService, Destination, YouTubeQueue, String?) -> Unit
) {
    private var uiState by screen

    private var job: Job? = null
    // Opening or playing the card can replace job, but it doesn't stop filling in the saved song.
    private var recentDetailsJob: Job? = null
    // The job that's opening or playing the result, past matching it. A search stops it, as it opens something else.
    private var handingOver: Job? = null
    private var lastRequest: Request? = null
    private var pendingOpen = false
    /** A link opened in Crosstune plays as soon as it's found, once. */
    private var pendingPlay = false
    /** Whether the link last looked up couldn't be for being offline, so it's looked up once back online. */
    private var linkWaits = false
    private var searchJob: Job? = null
    private var coverJob: Job? = null

    /** What was last looked up, and how, for Try again. */
    private class Request(val input: LinkInput, val openWhenReady: Boolean, val destination: Destination?, val here: Boolean)

    val lookingUp: Boolean get() = job?.isActive == true

    /** Whether a link just copied may be filled in: nothing else is shown or under way. */
    val readyForCopy: Boolean get() = uiState.let { it.linkText.isBlank() && it.result == null && !it.isLoading && !it.listening && it.lyricsFor == null }

    fun cancelJob() {
        job?.cancel()
    }

    fun launchJob(block: suspend CoroutineScope.() -> Unit) {
        scope.launchKept({ job = it }, block = block)
    }

    fun replaceHandingOver(block: suspend CoroutineScope.() -> Unit) {
        job?.cancel()
        scope.launchKept({ job = it; handingOver = it }, block = block)
    }

    fun clearPendingPlay() {
        pendingPlay = false
    }

    fun markLinkWaiting() {
        linkWaits = true
    }

    fun retryIfWaiting() {
        if (linkWaits) {
            linkWaits = false
            retry()
        }
    }

    fun cancelWork() {
        job?.cancel()
        job = null
        recentDetailsJob?.cancel()
        recentDetailsJob = null
        lastRequest = null
        pendingOpen = false
        pendingPlay = false
        dismissSongSearch()
        coverJob?.cancel()
        coverJob = null
    }

    fun onUrlChange(text: String) {
        // Typed over, the link or song waiting for the internet is no longer wanted.
        linkWaits = false
        forgetHeld()
        uiState = uiState.copy(linkText = text, error = null)
    }

    /** Resolves what the user typed, leaving the text field as typed. */
    fun resolveTypedInput() {
        uiState = uiState.copy(handlingIncomingLink = false, handingOff = false)
        val input = parse(uiState.linkText)
        if (input == null) {
            // Not a link, so it may be a song's name. One with a catalogue behind it gets a list to
            // pick from; anything else is still not something Crosstune can open.
            searchSongs(uiState.linkText)
            return
        }
        resolve(input, openWhenReady = false)
    }

    /**
     * Looks [query] up as a song's name and offers what was found to pick from, so a song can be
     * converted without its link. Nothing is searched for a link, which is already all it needs.
     */
    fun searchSongs(query: String) {
        val searcher = songSearcher
        val words = query.trim()
        // A link Crosstune can't open is reported as one, not looked up as a song named after it.
        if (searcher == null || words.isEmpty() || MusicLinks.looksLikeALink(words)) return rejectInput()
        cancelContentWork(true, false)
        scope.launchKept({ searchJob = it }) {
            // Whatever was shown before is gone, so the songs found are what the screen is about.
            uiState = uiState.copy(
                isSearchingSongs = true,
                // The sheet says what it's looking for while it looks.
                songSearchQuery = words,
                songSearch = emptyList(),
                songSearchFailed = false,
                result = null,
                destinationUrls = emptyMap(),
                link = null
            )
            val found = searcher.search(words)
            val songs = found.orEmpty()
            // The sheet says what was found, an empty list included, so it is the one place that
            // does. NOT_FOUND reads as a link that went missing, and would sit over the songs of
            // the next search, so any error from before is cleared with it.
            // Signed in, a description, more than a name, is asked of ChatGPT too.
            val describes = usesChatGpt() && words.split(phoneRegex("\\s+")).size >= MainViewModel.DESCRIPTION_WORDS
            uiState = uiState.copy(
                isSearchingSongs = false,
                isAskingForSongs = describes,
                songSearch = songs,
                songSearchFailed = found == null,
                songsFromChatGpt = 0,
                songSearchQuery = words,
                error = null
            )
            if (!describes) return@launchKept
            val named = try {
                found(searcher, tutor?.songsFor(words).orEmpty())
            } finally {
                if (isActive) uiState = uiState.copy(isAskingForSongs = false)
            }
            val rest = songs.filterNot { song -> named.any { SongNames.same(it.title, song.title) && SongNames.sameArtist(it.artist, song.artist) } }
            uiState = uiState.copy(songSearch = named + rest, songsFromChatGpt = named.size)
        }
    }

    /**
     * The songs [named], as title to artist, each looked up all at once, so they're real songs with
     * their links, in the order named; those not found are left out.
     */
    private suspend fun found(searcher: SongSearcher, named: List<Pair<String, String>>): List<MusicMetadata> = coroutineScope {
        named.map { (title, artist) ->
            async {
                // Titles and artists swapped happen.
                searcher.search("$title $artist").orEmpty().firstOrNull { found ->
                    (SongNames.same(found.title, title) && SongNames.sameArtist(found.artist, artist)) ||
                        (SongNames.same(found.title, artist) && SongNames.sameArtist(found.artist, title))
                }
            }
        }.awaitAll().filterNotNull().distinctBy { SongNames.normalize(it.title) + "|" + SongNames.normalize(it.artist) }
    }

    /** The songs ChatGPT named for the description searched, as a playlist to play or share. */
    fun playlistFromSearch() {
        val songs = uiState.songSearch.take(uiState.songsFromChatGpt).takeIf { it.size >= MainViewModel.MIN_PLAYLIST } ?: return
        val title = uiState.songSearchQuery
        cancelContentWork(true, false)
        showSongList(title, songs)
    }

    /** Songs like [song], from ChatGPT, each found in the catalogue, as a playlist. */
    fun songsLike(song: MusicMetadata) {
        val searcher = songSearcher ?: return
        val tutor = tutor ?: return
        cancelContentWork(true, false)
        uiState = uiState.copy(isLoading = true, result = null, link = null, error = null, linkText = "")
        scope.launchKept({ job = it }) {
            val songs = tutor.songsLike(song)?.let { found(searcher, it) }.orEmpty()
            uiState = uiState.copy(isLoading = false)
            if (songs.isEmpty()) return@launchKept showError(AppError.NO_SONGS_LIKE)
            showSongList(song.title, songs, like = true)
        }
    }

    /**
     * [songs] shown as a list named [title], to play all at once, open one by one, copy or share,
     * like a playlist; [like] when they're songs like the one [title] names. Not kept in Recent:
     * there's no link to open it again by.
     */
    private fun showSongList(title: String, songs: List<MusicMetadata>, like: Boolean = false) {
        uiState = uiState.copy(
            result = MusicMetadata(title, "", ItemType.PLAYLIST, songs.firstNotNullOfOrNull { it.artworkUrl }, songs),
            link = null,
            songsLike = like,
            linkText = "",
            destinationUrls = emptyMap(),
            error = null
        )
    }

    /** Closes the songs offered, leaving the typed text as it was. */
    fun dismissSongSearch() {
        searchJob?.cancel()
        uiState = uiState.copy(isSearchingSongs = false, isAskingForSongs = false, songSearch = emptyList(), songSearchFailed = false, songsFromChatGpt = 0, songSearchQuery = "")
    }

    /**
     * Opens the chosen song where the result goes, matched like a song of its own. Its own link,
     * where it has one, is what gets resolved, so it opens in the default app exactly as if that
     * link had been pasted.
     */
    fun chooseSong(song: MusicMetadata) {
        // Resolving it closes the search.
        // The field shows the link about to be resolved, so a chosen song reads like a pasted one.
        song.url?.let { MusicLinks.parse(it) }?.let { parsed ->
            uiState = uiState.copy(linkText = (parsed as? LinkInput.Link)?.link?.url ?: song.url)
            resolve(parsed, openWhenReady = false)
            return
        }
        val input = MusicLinks.recognizedSong(song)
        uiState = uiState.copy(linkText = input.text)
        resolve(input, openWhenReady = false)
    }

    /** Opens a song ChatGPT named, by [title] and [artist], like one picked from a search. */
    fun openNamedSong(title: String, artist: String) = chooseSong(MusicMetadata(title, artist))

    /** A link stays in the box; a song found by its name leaves it empty, as the song shows right under it. */
    private fun fieldText(link: MusicLink) = if (link.service == null) "" else link.url

    /**
     * A recognized song shows only its name in the field, so the name reads back as the song just
     * looked up, or one in Recent. Recent and the widget also reopen it from its link alone.
     */
    private fun parse(text: String): LinkInput? {
        MusicLinks.parse(text)?.let { return it }
        val typed = text.trim()
        (lastRequest?.input as? LinkInput.RecognizedSong)?.takeIf { it.text == typed }?.let { asked ->
            val saved = asked.saved ?: return asked
            // Opened again from Recent, it's its entry as Recent has it now, all of it, as if opened from there again.
            // Once gone from there, it's the name typed and nothing more.
            return uiState.history.firstOrNull { it.link.url == saved.link.url }
                ?.let { LinkInput.RecognizedSong(it.link.url, it.metadata, saved = it) }
                ?: LinkInput.RecognizedSong(asked.url, MusicMetadata(asked.metadata.title, asked.metadata.artist))
        }
        return uiState.history.asSequence().filter { it.link.service == null }
            .map { LinkInput.RecognizedSong(it.link.url, it.metadata, saved = it) }
            .firstOrNull { it.url == typed || it.text == typed }
    }

    /**
     * Resolves a link from another app and opens it (or offers destinations) as soon as it is
     * ready; in [destination] when the user already chose one, e.g. with a share sheet target.
     * With [show], it only shows the result, for the user to pick what to do. Otherwise it goes
     * where links go: straight to the app, or to the song's card here. With [keepWords], the words
     * floating as it came stay, and the player under them, for a link only handed on.
     */
    fun resolveIncoming(text: String?, destination: Destination?, show: Boolean, after: AfterLookup, keepWords: Boolean) {
        lookUpIncoming(text, destination, show, after, keepWords)
        // Once the lookup's begun, as beginning it forgets where the last song came from.
        uiState = uiState.copy(fromAnotherApp = true)
    }

    private fun lookUpIncoming(text: String?, destination: Destination?, show: Boolean, after: AfterLookup, keepWords: Boolean) {
        val incoming = text?.let { MusicLinks.extractFirstUrl(it) ?: it }?.trim().orEmpty()
        val here = showsHere(destination, show, after)
        // The words stay only for a link handed on: one shown here is what's shown.
        val keepsWords = keepWords && !show && !here
        cancelContentWork(true, keepsWords)
        uiState = uiState.copy(
            linkText = incoming,
            handlingIncomingLink = true,
            handingOff = !show && !here,
            afterLookup = after,
            leaveSettings = true
        )
        val input = parse(text.orEmpty())
        if (input == null) {
            // Intercepted services' links include pages Crosstune can't convert, such as a
            // SoundCloud feed; hand those straight to the service's app.
            val service = MusicLinks.serviceFor(incoming) ?: return rejectInput()
            effectChannel.trySend(Effect.Open(incoming, service.packageName, finishAfterOpen = true))
            return
        }
        if (input is LinkInput.Link) uiState = uiState.copy(linkText = input.link.url)
        if (input is LinkInput.RecognizedSong) uiState = uiState.copy(linkText = input.text)
        resolve(input, openWhenReady = !show && !here, destination, here = here, keepsWords = keepsWords)
    }

    /** Whether a link that came in shows here: set to, or without an app songs play in yet, where one's picked. */
    private fun showsHere(destination: Destination?, show: Boolean, after: AfterLookup) =
        !show && destination == null && after == AfterLookup.OPEN && (uiState.linksInCrosstune || !uiState.hasDefault)

    /**
     * Text that isn't a music link replaces the previous result. Otherwise the error would sit above an
     * old song and offer to open it, as if that were the link that failed.
     */
    private fun rejectInput() {
        cancelContentWork(true, false)
        uiState = uiState.copy(
            result = null, destinationUrls = emptyMap(), selectedDestination = null,
            link = null, showDestinationPicker = false
        )
        showError(AppError.INVALID_URL)
    }

    /** A music link copied a moment ago, filled in as if pasted; a YouTube video only once it's known to be music. */
    fun pasteCopy(text: String) {
        val input = MusicLinks.parse(text)
        if (input !is LinkInput.Link || !input.link.mayNotBeMusic) return pasteLink(text)
        resolve(input, openWhenReady = false, copied = true)
    }

    /** A YouTube video, which Crosstune only takes once YouTube Music says it's music, unless any video may be. */
    private val MusicLink.mayNotBeMusic get() = uiState.onlyMusicVideos && service == MusicService.YOUTUBE && type == ItemType.TRACK

    /** Clipboard text pasted with the field's Paste button: looked up, but only opened on request. */
    fun pasteLink(text: String?) {
        if (text.isNullOrBlank()) return showError(AppError.CLIPBOARD_EMPTY)
        val input = MusicLinks.parse(text)
        val shown = when (input) {
            is LinkInput.RecognizedSong -> input.text
            is LinkInput.Link -> input.link.url
            is LinkInput.ShortLink -> input.url
            else -> MusicLinks.extractFirstUrl(text) ?: text.trim()
        }
        uiState = uiState.copy(linkText = shown, error = null)
        if (input == null) return resolveTypedInput()
        // What the text is about is looked up, not what the box shows: a song's name alone, or the first of many links.
        uiState = uiState.copy(handlingIncomingLink = false, handingOff = false)
        resolve(input, openWhenReady = false)
    }

    /** Clipboard text from the Quick Settings tile or a launcher shortcut, which may name the app to open it in. */
    fun resolveClipboard(text: String?, destination: Destination?, show: Boolean, after: AfterLookup) {
        if (text.isNullOrBlank()) return showError(AppError.CLIPBOARD_EMPTY)
        resolveIncoming(text, destination, show, after, keepWords = false)
    }

    fun retry() {
        val request = lastRequest ?: return
        val fromAnotherApp = uiState.fromAnotherApp
        resolve(request.input, request.openWhenReady, request.destination, here = request.here)
        // Tried again, a link from another app still goes back there with Back.
        uiState = uiState.copy(fromAnotherApp = fromAnotherApp)
    }

    /**
     * Looks [input] up, and opens it when [openWhenReady]. A video [copied] a moment ago shows
     * nothing until YouTube Music says it's music, and then only if nothing else has been shown since.
     * A link that came [here], as links do, plays as soon as it's found when set to.
     */
    fun resolve(
        input: LinkInput, openWhenReady: Boolean, destination: Destination? = null, copied: Boolean = false,
        here: Boolean = false, underPlayer: Boolean = false, keepsWords: Boolean = false, checked: CheckedPlayerSong? = null
    ) {
        cancelContentWork(!underPlayer, keepsWords)
        lastRequest = Request(input, openWhenReady, destination, here)
        pendingOpen = openWhenReady
        pendingPlay = here && uiState.playsRightAway
        // A newer request always wins; the older call is cancelled rather than left to overwrite it.
        fun showLoading() {
            uiState = uiState.copy(
                isLoading = true,
                isMatching = false,
                error = null,
                result = null,
                destinationUrls = emptyMap(),
                selectedDestination = destination,
                link = null,
                showDestinationPicker = false
            )
        }
        if (!copied) showLoading()
        // A link already in Recent uses what was saved, after checking for a missing album on older entries.
        // A short link's target isn't known until it's followed, so it's always looked up.
        val link = (input as? LinkInput.Link)?.link
        val saved = link?.let(::savedAs)
        scope.launchKept({ job = it }) {
            // A video from another app that isn't music, like a tutorial, opens as it would without
            // Crosstune; one copied, or that YouTube Music can't tell about, e.g. offline, is let be.
            val video = link?.takeIf { (copied || here || openWhenReady && destination == null) && it.mayNotBeMusic }
            // Looked up while asking whether it's music, so a music video costs one wait, not two.
            val lookup = async {
                val entry = saved?.let { refreshSavedAlbum(it) }
                val resolution = entry?.let { Resolution.Resolved(it.link, it.metadata) } ?: withCover(resolver.resolve(input))
                // A song opened again from Recent by its name is that entry still, as it was saved.
                resolution to (entry ?: (input as? LinkInput.RecognizedSong)?.saved)
            }
            if (!lookupGoesOn(video, copied, lookup, ::showLoading)) return@launchKept
            val (resolution, entry) = lookup.await()
            lookedUp(resolution, entry, checked)
        }
    }

    /**
     * Whether [lookup] goes on once YouTube Music says if [video] is music: one [copied] is only filled
     * in if it is, and one that isn't opens as it is. Otherwise [lookup] is cancelled.
     */
    private suspend fun lookupGoesOn(video: MusicLink?, copied: Boolean, lookup: Job, showLoading: () -> Unit): Boolean {
        val music = video?.let { matcher.isMusicVideo(it.id) }
        if (copied) {
            if (video == null || music != true || !readyForCopy) {
                lookup.cancel()
                return false
            }
            uiState = uiState.copy(linkText = video.frontendUrl ?: video.url, handlingIncomingLink = false, handingOff = false)
            showLoading()
        } else if (video != null && music == false) {
            lookup.cancel()
            openAsIs(video)
            return false
        }
        return true
    }

    /** [wanted] as Recent has it, as parsed, since Recent doesn't save which frontend's site it came from. */
    private fun savedAs(wanted: MusicLink): HistoryEntry? = uiState.history.firstOrNull { it.link.url == wanted.url }?.copy(link = wanted)
        // An album or playlist kept without its songs, e.g. by a version that couldn't read them, is looked up again for them.
        ?.takeUnless { (it.link.type == ItemType.ALBUM || it.link.type == ItemType.PLAYLIST) && it.metadata.tracks.isEmpty() }

    /** Checks the catalogue once after an upgrade. If it can't answer, keep the old entry for another try. */
    private suspend fun refreshSavedAlbum(entry: HistoryEntry): HistoryEntry {
        if (!needsSavedAlbum(entry)) return entry
        val refreshed = resolver.resolve(LinkInput.Link(entry.link)) as? Resolution.Resolved ?: return entry
        return entry.afterAlbumLookup(refreshed.metadata)
    }

    private fun needsSavedAlbum(entry: HistoryEntry) = !entry.albumChecked && !uiState.offline

    /** What a link's lookup found, or why it failed; [saved] is how Recent had it. */
    private suspend fun lookedUp(resolution: Resolution, saved: HistoryEntry?, checked: CheckedPlayerSong?) {
        when (resolution) {
            is Resolution.Failed -> {
                // Offline, the link waits for the internet, as the field's icon says, and is looked up once it's back.
                linkWaits = resolution.error == AppError.NETWORK && uiState.offline
                uiState = uiState.copy(
                    isLoading = false,
                    error = resolution.error.takeUnless { linkWaits },
                    canRetry = resolution.error.canRetry,
                    link = resolution.link,
                    handingOff = false
                )
            }
            is Resolution.Resolved -> onResolved(resolution, saved, checked)
        }
    }

    /**
     * The album cover, for songs that don't come with one: none from Now Playing, and a video frame
     * from YouTube. A YouTube video keeps its frame when no song matches, e.g. a tutorial, and only
     * waits briefly for the cover, since it has a picture either way.
     */
    private suspend fun withCover(resolution: Resolution): Resolution {
        if (resolution !is Resolution.Resolved || resolution.link.type != ItemType.TRACK) return resolution
        val timeoutMs = when (resolution.link.service) {
            null -> if (resolution.metadata.artworkUrl == null) MainViewModel.COVER_TIMEOUT_MS else return resolution
            MusicService.YOUTUBE, MusicService.YOUTUBE_MUSIC -> VIDEO_COVER_TIMEOUT_MS
            else -> return resolution
        }
        val cover = matcher.cover(resolution.metadata, timeoutMs) ?: return resolution
        return resolution.copy(metadata = resolution.metadata.copy(artworkUrl = cover))
    }

    /** [saved] is how Recent has it, including the links already found for it. */
    private suspend fun onResolved(resolution: Resolution.Resolved, saved: HistoryEntry?, checked: CheckedPlayerSong?) {
        // Keep saved retries. A search saved after exact matching failed needs a fresh lookup.
        val prepared = saved?.destinationLinks.orEmpty().filterValues { !it.lasting || it.exact || !it.matchingEnabled }
        val namedLink = checked?.takeIf { uiState.exactMatch }?.let {
            it.destination to preparedLink(it.destination, resolution.metadata, it.lookup)
        }
        val links = if (namedLink == null) prepared else prepared + (namedLink.first.key to namedLink.second)
        val entry = HistoryEntry(
            resolution.link, resolution.metadata, links, albumChecked = (saved?.albumChecked ?: true) && !resolution.metadata.editionUnread,
            spotifyWordsOff = saved?.spotifyWordsOff == true, playedByUnknown = saved?.playedByUnknown == true
        )
        val history = historyStore.add(entry)
        // The box shows the clean link Crosstune works with, e.g. without "?si=" or a short link's redirect.
        uiState = uiState.copy(
            isLoading = false,
            result = resolution.metadata,
            songsLike = false,
            link = resolution.link,
            linkText = fieldText(resolution.link),
            destinationUrls = savedDestinations(entry) + listOfNotNull(namedLink),
            history = history
        )
        lookAhead()
        loadTrackCovers()
        prepareResult()
    }

    /**
     * Covers for a playlist's songs that came without one, shown as they're found and kept with
     * it in Recent, so it shows them all straight away next time.
     */
    private fun loadTrackCovers() {
        // No covers are being looked for here: what shows a link stopped the ones before first, in cancelContentWork.
        val link = uiState.link ?: return
        val result = uiState.result?.takeIf { it.type == ItemType.PLAYLIST } ?: return
        val missing = result.tracks.indices.filter { result.tracks[it].artworkUrl == null }.take(MAX_COVER_LOOKUPS)
        if (missing.isEmpty()) return
        scope.launchKept({ coverJob = it }) {
            val tracks = result.tracks.toMutableList()
            try {
                matcher.covers(missing.map(tracks::get)) { found, cover ->
                    tracks[missing[found]] = tracks[missing[found]].copy(artworkUrl = cover)
                    // Only while it's still the one on screen.
                    if (uiState.link?.url == link.url) uiState = uiState.copy(result = uiState.result?.copy(tracks = tracks.toList()))
                }
            } finally {
                // Stopped for another link, what was found is still kept with this one.
                withContext(NonCancellable) {
                    uiState = uiState.copy(history = historyStore.update(link.url, result.copy(tracks = tracks.toList())))
                }
            }
        }
    }

    /** The links saved with [entry] that are still good: found with exact matching as it's set now. */
    private fun savedDestinations(entry: HistoryEntry): Map<Destination, PreparedLink> =
        uiState.destinations.mapNotNull { destination ->
            val saved = entry.destinationLinks[destination.key] ?: return@mapNotNull null
            if (saved.canUseFor(uiState.exactMatch)) destination to saved else null
        }.toMap()

    /** A destination or exact-match preference change prepares the current result again. */
    fun prepareResultDestination() {
        // Stopping the track work also says nothing is being matched any more.
        cancelTrackWork()
        if (uiState.result == null || uiState.showDestinationPicker) return
        job?.cancel()
        scope.launchKept({ job = it }) { prepareResult() }
    }

    private suspend fun prepareResult() {
        recentDetailsJob?.join()
        // Where a link goes on its own may be a build only found by the links it opens, which Android says once asked.
        if (pendingOpen) snapshotFlow { uiState.systemStateKnown }.first { it }
        // A link shared from the app the user listens in would only open back in that app, so ask
        // where else it should go instead.
        // A frontend's link, e.g. Invidious's, is worth opening in the service's own app.
        val ownService = uiState.link?.takeUnless { it.viaFrontend }?.service?.takeIf {
            uiState.hasDefault && (uiState.resultDestination as? Destination.Service)?.service == it
        }
        // A share sheet action asked to share the converted link rather than open it.
        if (pendingOpen && uiState.afterLookup != AfterLookup.OPEN) {
            pendingOpen = false
            val url = prepareDestination(uiState.resultDestination) ?: return
            effectChannel.send(Effect.Share(url))
            return
        }
        // A playlist can't open as one in another app, so its songs show here to pick from,
        // unless the user already picked where it goes.
        if (stopsForPlaylistCard()) {
            pendingOpen = false
            uiState = uiState.copy(handingOff = false)
        }
        // Incoming links without an app to go to must not search one before asking.
        val ask = uiState.selectedDestination == null && (!uiState.hasDefault || ownService != null)
        if (pendingOpen && ask) {
            pendingOpen = false
            uiState = uiState.copy(showDestinationPicker = true, pickerHides = ownService, handingOff = false)
            return
        }
        // Opened in Crosstune, it plays from here, when its app can be asked to; otherwise the card has the choices.
        if (handlePendingPlay()) return
        val destination = uiState.resultDestination
        val preparedUrl = prepareDestination(destination)
        if (!pendingOpen) return
        pendingOpen = false
        val target = uiState.resultDestination
        open(target, finishAfterOpen = true, preparedUrl = preparedUrl.takeIf { target == destination })
    }

    private fun stopsForPlaylistCard(): Boolean {
        val opensWhole = uiState.link?.youtubePlaylistOn(uiState.resultDestination.matchService) != null
        if (!pendingOpen || uiState.selectedDestination != null || opensWhole) return false
        val result = uiState.result
        return result?.type == ItemType.PLAYLIST && result.tracks.isNotEmpty()
    }

    private suspend fun handlePendingPlay(): Boolean {
        if (!pendingPlay) return false
        pendingPlay = false
        // Whether its app is on the phone is only known once Android says, which a song from Recent can beat.
        // Meanwhile it's a Play on its way, which a search stops.
        handingOver = currentCoroutineContext()[Job]
        snapshotFlow { uiState.systemStateKnown }.first { it }
        if (uiState.canPlayResult) {
            playResult(false)
            return true
        }
        handingOver = null
        return false
    }

    /** Opens the result from a button tap; the picker passes the destination chosen for this link. */
    fun openResult(destination: Destination?, finishAfterOpen: Boolean) {
        qobuzNumbers?.off()
        val chosen = destination ?: uiState.resultDestination
        adoptDefault(chosen)
        // Opened, as asked, rather than played right away.
        pendingOpen = false
        pendingPlay = false
        uiState = uiState.copy(
            showDestinationPicker = false, isMatching = false,
            selectedDestination = destination ?: uiState.selectedDestination
        )
        job?.cancel()
        scope.launchKept({ job = it }) { open(chosen, finishAfterOpen, tapped = true) }
    }

    fun opening(url: String, packageName: String?, finishAfterOpen: Boolean, song: MusicMetadata? = uiState.result): Effect.Open {
        qobuzNumbers?.off()
        val pending = if (song?.type == ItemType.TRACK && packageName == MusicService.QOBUZ.packageName && url.toHttpUrlOrNull()?.pathSegments?.firstOrNull() == "track") {
            qobuzNumbers?.prepare(song, packageName, url)
        } else null
        return Effect.Open(url, packageName, finishAfterOpen, asking = song?.let(::searchQuery), qobuz = pending)
    }

    /** [tapped] is a tap on its button or in the picker, rather than a link that came in opening on its own. */
    suspend fun open(destination: Destination, finishAfterOpen: Boolean, tapped: Boolean = false, preparedUrl: String? = null) {
        handingOver = currentCoroutineContext()[Job]
        val url = preparedUrl ?: prepareDestination(destination) ?: return
        val original = uiState.link?.takeIf { it.service != null }
        if (uiState.resultMissing) {
            when (uiState.notFoundAction) {
                // It stays here, saying it isn't there, with both ways on. With nowhere else to open,
                // e.g. a song typed in, a tap on "Search in" searches.
                NotFoundAction.ASK -> if (!tapped || original != null) {
                    pendingOpen = false
                    // Still the link that came in, so it shows over first-run setup.
                    uiState = uiState.copy(handingOff = false, selectedDestination = destination)
                    return
                }
                NotFoundAction.ORIGINAL -> if (original != null) {
                    effectChannel.send(opening(original.url, original.service?.packageName, finishAfterOpen))
                    return
                }
                NotFoundAction.SEARCH -> Unit
            }
        }
        // Already in that app, playing or paused, it's brought forward, not asked for again, which would restart it.
        // Only a song plays: an album or a playlist named as the song playing opens as itself.
        val there = uiState.result?.takeIf { tapped && it.type == ItemType.TRACK }?.let { song ->
            playback?.takeIf { it.hasAccess() }?.follow(song)?.first()?.takeIf { it.canContinueIn(destination.packageName, url, isInstalled) }
        }
        if (there?.appPackage != null) return effectChannel.send(Effect.Show(there.appPackage, finishAfterOpen))
        effectChannel.send(opening(url, destination.packageName, finishAfterOpen))
    }

    /**
     * Searches for the result by its name where it goes, whether or not it was found there: for another version of it,
     * under another name, or to pick it there without it starting.
     */
    fun searchResult() {
        val destination = uiState.resultDestination
        val result = uiState.result ?: return
        // Whatever was on its way to open or play, the search is what was asked for now.
        pendingOpen = false
        pendingPlay = false
        // An Open or Play on its way would follow the search into the app.
        handingOver?.cancel()
        // A match still running, as while a Recent song's album is asked, ends with the details that come back. With none,
        // any match the Open was making is over too, a link already made stays, and only a missing one is made now.
        if (!lookingUp) {
            uiState = uiState.copy(isMatching = false)
            if (destination !in uiState.destinationUrls) prepareResultDestination()
        }
        effectChannel.trySend(opening(destination.searchUrl(searchQuery(result)).forSharing(), destination.packageName, finishAfterOpen = false))
    }

    /**
     * A song from Recent or a playlist that [destination] doesn't have: searched, opened where it's
     * from, or offered both, as set.
     */
    suspend fun openMissing(song: MusicMetadata, original: MusicLink?, destination: Destination, searchUrl: String, finishAfterOpen: Boolean) {
        val opensWhere = original?.takeIf { it.service != null }
        val action = uiState.notFoundAction
        when {
            action == NotFoundAction.ORIGINAL && opensWhere != null ->
                effectChannel.send(opening(opensWhere.url, opensWhere.service?.packageName, finishAfterOpen, song))
            // Searched, also when it's set to open where it's from and that's unknown.
            action == NotFoundAction.SEARCH || action == NotFoundAction.ORIGINAL ->
                effectChannel.send(opening(searchUrl.forSharing(), destination.packageName, finishAfterOpen, song))
            else -> uiState = uiState.copy(
                notFoundOffer = NotFoundOffer(song, destination, opensWhere, searchUrl), handingOff = false
            )
        }
    }

    /** The offer's way: where the song is, or a search where it was going; with [remember], the way taken from then on. */
    fun takeNotFoundOffer(original: Boolean, remember: Boolean) {
        val offer = uiState.notFoundOffer ?: return
        uiState = uiState.copy(notFoundOffer = null)
        val link = offer.original
        if (remember) selectNotFoundAction(if (original && link != null) NotFoundAction.ORIGINAL else NotFoundAction.SEARCH)
        effectChannel.trySend(
            if (original && link != null) opening(link.url, link.service?.packageName, finishAfterOpen = false, song = offer.song)
            else opening(offer.searchUrl.forSharing(), offer.destination.packageName, finishAfterOpen = false, song = offer.song)
        )
    }

    fun dismissNotFoundOffer() {
        uiState = uiState.copy(notFoundOffer = null)
    }

    suspend fun prepareDestination(destination: Destination): String? {
        recentDetailsJob?.join()
        val metadata = uiState.result ?: return null
        uiState.link?.directUrl(metadata.type, destination)?.let { return it }
        val service = destination.matchService
        val saved = uiState.destinationUrls[destination]
        saved?.takeIf(PreparedLink::lasting)?.let { return it.url.forSharing() }
        val lookup = if (uiState.exactMatch && service != null) {
            uiState = uiState.copy(isMatching = true)
            lookupDestination(service, metadata, saved, uiState.link).also { uiState = uiState.copy(isMatching = false) }
        } else {
            null
        }
        val prepared = preparedOrOlder(destination, metadata, lookup, saved, uiState.link)
        rememberDestination(destination, prepared)
        return prepared.url.forSharing()
    }

    private suspend fun lookupDestination(service: MusicService, metadata: MusicMetadata, saved: PreparedLink?, link: MusicLink?): ExactMatcher.Lookup {
        val provisional = saved?.takeIf { it.exact && !it.lasting }?.url?.let(MusicLinks::linkFor)?.youtubeVideoOn(service)
        return matcher.lookup(service, metadata, saved?.retry, provisional, link)
    }

    /**
     * What [lookup] prepared, or [saved] when an older matcher found it and this lookup got no answer, e.g. offline: what
     * was found before stays to be looked up again. Wait for the source edition when it can rule out the older match.
     */
    private fun preparedOrOlder(
        destination: Destination, metadata: MusicMetadata, lookup: ExactMatcher.Lookup?, saved: PreparedLink?, link: MusicLink?
    ): PreparedLink =
        saved?.takeIf { it.olderMatcher != null && lookup != null && !matched(lookup.match) && !waitsForEdition(destination.matchService, metadata, link) }
            ?: preparedLink(destination, metadata, lookup)

    private fun preparedLink(destination: Destination, metadata: MusicMetadata, lookup: ExactMatcher.Lookup?): PreparedLink {
        val found = lookup?.match as? ExactMatcher.Match.Found
        val url = found?.url?.let(destination::adapt) ?: destination.searchUrl(searchQuery(metadata))
        return PreparedLink(url, found != null, matched(lookup?.match), lookup?.retry)
    }

    /**
     * Whether a link was prepared with exact matching: not when the lookup got no answer, e.g.
     * offline, so it isn't taken as not being there, and is looked for again next time.
     */
    private fun matched(match: ExactMatcher.Match?) =
        uiState.exactMatch && match != ExactMatcher.Match.Failed && match != ExactMatcher.Match.WaitingForNames

    /** Opens the link in the app it came from, e.g. when it can't be resolved or the user prefers it. */
    fun openOriginal() {
        val link = uiState.link ?: return
        // An exact match may still be running; it must not open a second app when it finishes.
        job?.cancel()
        cancelTrackWork()
        pendingOpen = false
        pendingPlay = false
        uiState = uiState.copy(showDestinationPicker = false, isMatching = false)
        val finishAfterOpen = lastRequest?.openWhenReady == true
        effectChannel.trySend(opening(link.url, link.service?.packageName, finishAfterOpen))
    }

    fun dismissDestinationPicker() {
        uiState = uiState.copy(showDestinationPicker = false)
        // The result is now available for manual actions using its displayed destination.
        prepareResultDestination()
    }

    private fun selectHistoryEntry(entry: HistoryEntry, checkingAlbum: Boolean) {
        cancelContentWork(true, false)
        // The entry replaces whatever was being looked up, including a link from another app.
        lastRequest = null
        pendingOpen = false
        uiState = uiState.copy(
            linkText = fieldText(entry.link),
            isLoading = false,
            isMatching = false,
            result = entry.metadata,
            // An album still being checked can rule out a saved match. The original link is already known.
            destinationUrls = if (checkingAlbum) emptyMap() else savedDestinations(entry),
            selectedDestination = null,
            link = entry.link,
            error = null,
            canRetry = false,
            showDestinationPicker = false,
            handlingIncomingLink = false,
            handingOff = false
        )
    }

    /** Shows [entry]'s card; [play], it plays from there, as a link shown here first does. */
    fun showHistoryEntry(entry: HistoryEntry, play: Boolean) {
        val checkingAlbum = needsSavedAlbum(entry)
        selectHistoryEntry(entry, checkingAlbum)
        pendingPlay = play
        scope.launchKept({ recentDetailsJob = it }) {
            if (checkingAlbum) {
                val updated = refreshSavedAlbum(entry)
                val history = if (updated === entry) uiState.history else historyStore.update(entry.link.url, updated.metadata, albumChecked = true)
                val saved = history.firstOrNull { it.link.url == entry.link.url } ?: updated
                uiState = uiState.copy(result = updated.metadata, history = history, destinationUrls = savedDestinations(saved))
            }
            lookAhead()
            loadTrackCovers()
        }
        scope.launchKept({ job = it }) { prepareResult() }
    }

    /**
     * Recent's ▶ goes where a tapped link does: to the song's card here first, playing from there
     * when it plays right away, or else straight to the user's app, from what was saved.
     */
    fun openHistoryEntry(entry: HistoryEntry) =
        if (uiState.linksInCrosstune) showHistoryEntry(entry, play = uiState.playsRightAway) else openSaved(entry, finishAfterOpen = false)

    /**
     * A Recent song from the widget's ▶: as Recent's own ▶, with Crosstune going away after when it
     * goes straight to the user's app. Gone from Recent meanwhile, it's looked up again.
     */
    fun openRecent(url: String?) {
        val entry = uiState.history.firstOrNull { it.link.url == url }
            ?: return resolveIncoming(url, destination = null, show = false, after = AfterLookup.OPEN, keepWords = false)
        uiState = uiState.copy(leaveSettings = true)
        if (uiState.linksInCrosstune) {
            openHistoryEntry(entry)
            // Shown from the home screen, Back goes back there, as for a link from another app.
            uiState = uiState.copy(fromAnotherApp = true)
            return
        }
        uiState = uiState.copy(handlingIncomingLink = true, handingOff = true)
        openSaved(entry, finishAfterOpen = true)
    }

    private fun openSaved(saved: HistoryEntry, finishAfterOpen: Boolean) {
        cancelContentWork(true, false)
        scope.launchKept({ job = it }) {
            // An album kept by an older version is asked its edition first, as the card and an opened link do.
            val entry = refreshSavedAlbum(saved)
            if (!saved.albumChecked && entry.albumChecked) {
                uiState = uiState.copy(history = historyStore.update(saved.link.url, entry.metadata, albumChecked = true))
            }
            val destination = destinationFor(entry)
            val url = urlForHistory(entry, destination) ?: return@launchKept
            val prepared = uiState.history.firstOrNull { it.link.url == entry.link.url }?.destinationLinks?.get(destination.key)
            // What opens is the search kept because the matcher found nothing there.
            val missed = prepared?.takeIf { it.missed }?.url?.forSharing() == url
            val service = destination.matchService
            if (missed && service != null && canBeMissing(service, entry.metadata)) {
                return@launchKept openMissing(entry.metadata, entry.link, destination, url, finishAfterOpen)
            }
            effectChannel.send(opening(url, destination.packageName, finishAfterOpen, entry.metadata))
        }
    }

    /** Recent's Open uses the saved default, not whatever result is on screen. */
    private fun destinationFor(entry: HistoryEntry): Destination =
        uiState.ruleFor(entry.link) ?: uiState.defaultDestination

    private suspend fun urlForHistory(entry: HistoryEntry, destination: Destination): String? {
        entry.link.directUrl(entry.metadata.type, destination, includePlaylist = false)?.let { return it }
        historyYouTubeQueueUrl(entry, destination)?.let { return it }
        val service = destination.matchService
        val saved = entry.destinationLinks[destination.key]
        saved?.takeIf { it.lasting && it.canUseFor(uiState.exactMatch) }?.let { return it.url.forSharing() }
        val lookup = if (uiState.exactMatch && service != null) lookupDestination(service, entry.metadata, saved, entry.link) else null
        val prepared = preparedOrOlder(destination, entry.metadata, lookup, saved, entry.link)
        val history = historyStore.remember(entry.link.url, destination.key, prepared)
        uiState = uiState.copy(history = history)
        return prepared.url.forSharing()
    }

    /**
     * A playlist plays as a queue of its first songs, as the Play button in the app does, not as a search.
     * An album has its own page there, which the exact match finds.
     */
    private suspend fun historyYouTubeQueueUrl(entry: HistoryEntry, destination: Destination): String? {
        val service = destination.matchService
        if (service != MusicService.YOUTUBE_MUSIC && service != MusicService.YOUTUBE) return null
        if (entry.metadata.type != ItemType.PLAYLIST || entry.metadata.tracks.isEmpty()) return null
        entry.link.youtubePlaylistOn(service)?.let { return destination.adapt(it) }
        val queue = matcher.youtubeQueue(service, entry.metadata.tracks.take(MainViewModel.MAX_QUEUE)) {} ?: return null
        playOn(entry.metadata.tracks, service, destination, queue, entry.metadata.title)
        return queue.url
    }

    fun clearHistory() {
        val undo = HistoryUndo(uiState.history, removedOne = false)
        historyStore.clear()
        uiState = uiState.copy(history = emptyList(), historyUndo = undo)
    }

    /** Drops one item, e.g. swiped away. Undo puts it back where it was. */
    fun removeHistoryEntry(entry: HistoryEntry) {
        val undo = HistoryUndo(uiState.history, removedOne = true)
        val remaining = undo.previous.filterNot { it.link.url == entry.link.url }
        uiState = uiState.copy(history = historyStore.replace(remaining), historyUndo = undo)
    }

    fun undoClearHistory() {
        val previous = uiState.historyUndo?.previous ?: return
        // Anything looked up since stays on top, and the rest goes back in its old order.
        val kept = previous.map { it.link.url }.toSet()
        val restored = uiState.history.filterNot { it.link.url in kept } + previous
        uiState = uiState.copy(history = historyStore.replace(restored), historyUndo = null)
    }

    fun forgetClearedHistory() {
        uiState = uiState.copy(historyUndo = null)
    }

    /** Stops a link from another app on its way out and shows Crosstune instead. */
    fun cancelHandoff() {
        job?.cancel()
        pendingOpen = false
        uiState = uiState.copy(handingOff = false, isLoading = false, isMatching = false)
    }

    private fun rememberDestination(destination: Destination, prepared: PreparedLink) {
        val history = uiState.link?.let { historyStore.remember(it.url, destination.key, prepared) } ?: uiState.history
        uiState = uiState.copy(destinationUrls = uiState.destinationUrls + (destination to prepared), history = history)
    }

    fun selectResultDestination(destination: Destination) {
        adoptDefault(destination)
        uiState = uiState.copy(selectedDestination = destination)
        prepareResultDestination()
    }

    /** A frontend's video goes back to its site, in a browser; any other to the YouTube app. */
    private suspend fun openAsIs(video: MusicLink) {
        pendingOpen = false
        val packageName = if (video.frontendUrl == null) MusicService.YOUTUBE.packageName else null
        effectChannel.send(Effect.Open(video.frontendUrl ?: video.url, packageName, finishAfterOpen = true))
    }

    /** Takes [state], and prepares the song shown again when that changes whether it opens itself or a search. */
    fun lookUpAsNow(state: UiState) {
        val exact = uiState.exactMatch
        uiState = state
        if (state.exactMatch != exact) {
            uiState = uiState.copy(destinationUrls = emptyMap())
            prepareResultDestination()
        }
    }

    private companion object {
        const val VIDEO_COVER_TIMEOUT_MS = 2_000L
        /** Songs whose covers are looked up when a playlist shows: Spotify lists 100, the first 30 with covers. */
        const val MAX_COVER_LOOKUPS = 100
    }
}

private const val RESUME_END_MARGIN_MS = 1_000L

/** A song paused in its final second can be opened again from its link. */
internal fun Following.canContinueIn(app: String?, link: String, installed: (String) -> Boolean): Boolean =
    sameApp(app, appPackage, installed) &&
        !RecordingKey.anotherTidalTrack(recording, link) &&
        (clock.playing || durationMs?.let { it <= 0 || clock.positionMs < it - RESUME_END_MARGIN_MS } != false)

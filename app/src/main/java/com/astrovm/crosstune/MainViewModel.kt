package com.astrovm.crosstune

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.astrovm.crosstune.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import java.text.Normalizer

internal sealed interface Effect {
    /**
     * [packageName] is null for custom destinations, which open in whatever app handles the URL.
     * [atMs] is when it was asked, so one that waited while Crosstune was away isn't opened long after.
     * [asking] is the song's name as a search, for an app that opens no page of its website's, only a search ([MusicService.appSearch]).
     */
    data class Open(
        val url: String,
        val packageName: String?,
        val finishAfterOpen: Boolean,
        val atMs: Long = SystemClock.elapsedRealtime(),
        val asking: String? = null,
        val qobuz: QobuzNumbers.Opening? = null
    ) : Effect
    data class Share(val url: String) : Effect

    /**
     * Brings [packageName] forward as it is, for a song it already plays, which opening it on the song would restart.
     * The player covers where an error would show, so it's left unsaid there.
     */
    data class Show(val packageName: String, val finishAfterOpen: Boolean, val saysWhenItFails: Boolean = true) : Effect

    /** Shazam can't be reached, so another app that names songs, when there's one, listens instead. */
    data object RecognizeElsewhere : Effect
}

/** Holds screen state across configuration changes and owns in-flight network work. */
internal class MainViewModel(
    resolver: LinkResolver,
    private val matcher: ExactMatcher,
    /** Where a song's words come from; nullable so tests need no lyrics service. */
    private val lyricsFinder: LyricsFinder? = null,
    /** Where a song typed by name is looked up; nullable so tests need no catalogue. */
    songSearcher: SongSearcher? = null,
    /** What music apps are playing, which a song's timed words follow; nullable so tests need none. */
    playback: PlaybackSource?,
    private val preferences: SharedPreferences,
    private val interception: LinkInterception,
    /** Lives here so loaded covers survive configuration changes. */
    val artwork: ArtworkLoader,
    /** Names a song playing nearby. */
    private val listener: SongHearing,
    /** Where Android is asked about apps and links: many slow calls that mustn't hold up the screen. */
    private val systemDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** How long listening along waits after naming a song before it listens again. */
    private val listenAlongPauseMs: Long = LISTEN_ALONG_PAUSE_MS,
    /**
     * How long listening along rests after hearing nothing, doubled each time it hears nothing again,
     * up to [QUIET_PAUSE_DOUBLINGS] times, so a paused song doesn't keep the microphone on.
     */
    private val quietPauseMs: Long = LISTEN_ALONG_PAUSE_MS,
    /** The clock a song's place is kept on, the one that counts since the phone started. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
    /** Where a song's words are translated; nullable so tests need no translation service. */
    translator: Translator? = null,
    /** The language words are translated into: the app's. */
    translationLanguage: () -> String,
    /** The ChatGPT account the AI features use; nullable so tests need none. */
    chatGpt: ChatGpt? = null,
    /** What the AI features ask ChatGPT, with that account. */
    private val tutor: ChatGptTutor? = null,
    /** The time of day, for when saved lines are next practised. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** Asks cards due back once a day; nullable so tests need none. */
    private val reminders: PracticeReminders? = null,
    /** Where a song's chords come from; nullable so tests need no chord sites. */
    private val chordFinder: ChordFinder? = null,
    /** Which language a song's words are in; nullable so tests need none. */
    private val lyricsLanguage: LyricsLanguage? = null,
    /** Setup in one tap, for people who run Shizuku; nullable so tests need none. */
    oneTap: OneTapSetup? = null,
    /** How a Japanese song's kanji are sung, which a dictionary can't say; nullable so tests need none. */
    sungReadings: SungReadings? = null,
    /** UniDic, the Japanese dictionary fetched once to read kanji better; nullable so tests need none. */
    uniDic: UniDic? = null,
    /** Where a newer Crosstune is looked for; null for a copy an app store updates. */
    updates: UpdateChecker? = null,
    /** Calibration may use the microphone only when its permission has already been granted. */
    private val mayCalibrate: () -> Boolean,
    /** Whether Shizuku or root let Crosstune hear the phone's own sound cleanly, as playback capture. */
    private val mayCapture: () -> Boolean,
    /** Keeps the phone's own sound to hear under a cover, see [hearUnderCover]; nullable so tests need none. */
    private val coverSound: CoverSound? = null,
    /** Hears the words sung in what the phone plays, to line the timed words up to them; nullable so tests need none. */
    private val singing: SingingHearing? = null,
    /** Where reports on the words go, kept private; nullable so tests need none. */
    reports: ReportSender? = null,
    /** How long between reports owed, sent one after another. */
    reportPaceMs: Long = REPORT_PACE_MS,
    /** Whether the microphone may be used, which Android says; asked again whenever Crosstune comes back. */
    private val microphoneAccess: () -> MicAccess = { MicAccess.ALLOWED },
    /** The kind of phone, whose settings pages the steps to fix things show. */
    phone: Phone,
    /** Where the words of the songs shown lately are kept for after the app's closed; nullable so tests need none. */
    private val keptOnDisk: LookupCache? = null,
    /** Where what was heard sung of songs whose words have no timing is kept, so they're timed from the start next time; nullable so tests need none. */
    private val heardUntimed: LookupCache? = null,
    /** Where Japanese readings heard in this recording stay for the next time. */
    heardReadings: HeardReadingStore? = null,
    /** Whether a song's lyrics are looked up as its card shows, see [lookAhead]. */
    private val lookAhead: Boolean = true,
    /** Plays a playlist longer than one queue through, see [playAll]. */
    playQueue: PlayQueue? = null,
    queueOrder: QueueOrder? = null,
    /** Pauses the music after a while, see [playerSleep]. */
    sleepTimer: SleepTimer? = null,
    /** Tries Qobuz's other number for a song it doesn't play, see [QobuzNumbers]. */
    private val qobuzNumbers: QobuzNumbers? = null,
    /** The songs, albums and playlists kept for offline; nullable so tests need none. */
    private val offline: OfflineSongs? = null,
    /** Makes the small YouTube player a card's line plays in when its music app can't move to it; null when a test needs none. */
    newLinePlayer: (() -> LinePlayer)?,
    practiceClockLog: PracticeClockLog = PracticeClockLog(false),
    /** Deletes leftover download temp files at app start, off the main thread; nullable so tests need none. */
    sweepStaleDownloads: (() -> Unit)? = null
) : ViewModel() {
    /**
     * An app opened on a song is covered rather than left, once Android lets Crosstune show over other
     * apps: on a TV, where brought in front of it, YouTube stops playing, and on a phone, when the app
     * only plays in front, as YouTube Music without Premium, which stops as soon as it's left.
     */
    private val playback: PlaybackSource? = playback?.let { source ->
        object : PlaybackSource by source {
            // Covered as it's opened, while Crosstune's still in sight, which Android wants for the cover to listen along.
            override fun openSong(app: String, link: String): Boolean {
                if (uiState.canFloatOverApps && (phone == Phone.TV || source.playsOnlyInFront(app))) uiState = uiState.copy(coveringApp = true)
                return source.openSong(app, link).also { if (!it) uncover() }
            }

            override suspend fun playSong(song: MusicMetadata, app: String?, link: String?, mustStart: Boolean, orLastPlayed: Boolean): Boolean {
                qobuzNumbers?.off()
                return source.playSong(song, app, link, mustStart, orLastPlayed)
            }

            // Played on from behind where it can be; one that only plays in front is brought there for it, covered the same way.
            override fun playPause(song: MusicMetadata, play: Boolean, app: String?, session: Int?) {
                qobuzNumbers?.off()
                playerSession.cancelLeftWatch()
                if (!play) return source.playPause(song, false, app, session)
                viewModelScope.launch { playerSession.playOn(source, song, app, session) { true } }
            }

            // Already in front of it, the words of the song just played show there.
            override fun comesBack() = if (!uiState.coveringApp) source.comesBack() else if (uiState.lyricsFor == null) playerLyrics() else Unit
        }
    }

    private val historyStore = HistoryStore(preferences)
    private val savedLinesStore = SavedLinesStore(preferences)
    private val syncStore = LyricsSyncStore(preferences)
    private val leadStore = LeadStore(preferences)
    private val gapStore = ShazamGapStore(preferences)
    private val sungStore = SungStore(preferences)
    private val autoReports = AutoReports(preferences, now = wallClock)

    /** The timed words as found, before the lines put in time by hand, [syncPoints], move them. */
    private var foundLines: List<LyricLine> = emptyList()
    private var found: LyricsFinder.Lyrics.Found? = null

    /** Whether [foundLines] are timed as the words' place has them, so timing set by hand holds for other spellings at those times. */
    private val ownTimes get() = found?.timesItsOwn == true

    /** The words found in Latin letters, written in Japanese or Korean by ChatGPT, line by line, once they are. */
    private var restored: List<String>? = null

    /** [lines] as they show: in the song's script when found in Latin letters and written so, timed as found. */
    private fun shown(lines: List<LyricLine>): List<LyricLine> =
        // Written otherwise, the line's words are no longer the ones timed.
        restored?.let { written -> lines.mapIndexed { index, line -> written.getOrNull(index)?.let { line.copy(text = it, words = emptyList()) } ?: line } } ?: lines
    private var syncPoints: List<SyncPoint> = emptyList()

    /**
     * How much of the song plays per ms of its words past the lines put in time: a recording sped up
     * or slowed, as uploads can be, plays its words that much sooner or later as it goes on.
     */
    private var wordsPace = 1.0

    /**
     * How the words go on past the lines put in time: at [wordsPace], unless the video's own speed is
     * already taken off its clock ([leadSpeed]), which would count that speed twice.
     */
    private val pace get() = if (leadSpeedTaken) 1.0 else wordsPace

    /** The words of the songs shown lately, by recording, the last one shown last. */
    private val kept = RecentMap<String, KeptWords>(KEPT_SONGS)

    init {
        AppSettings.migrate(preferences, interception)
    }

    /** The screen's state, which the parts work is handed to change too. */
    private val screen = mutableStateOf(
        AppSettings.loadPreferences(
            UiState(
                offlineSpaceMb = preferences.getInt(OfflineKeeping.KEY_OFFLINE_SPACE, OFFLINE_SPACE_MB),
                offlineLikes = preferences.getBoolean(OfflineKeeping.KEY_OFFLINE_LIKES, true),
                canFollowApps = playback?.hasAccess() == true,
                followRestricted = playback?.restricted() == true,
                chords = ChordsState(on = preferences.getBoolean(KEY_CHORDS, false)),
                autoReports = autoReports.allowed,
                cardTypes = loadCardTypes(preferences),
                learning = LyricsLearning.load(preferences),
                history = historyStore.load(),
                savedLines = savedLinesStore.load(),
                reminder = reminders?.state ?: Reminder(),
                systemStateKnown = false,
                phone = phone,
                microphone = microphoneAccess()
            ).withOneTap(oneTap),
            preferences
        )
    )

    init {
        // The timer is the app's, so one set from another screen, or before Crosstune was closed, shows too.
        sleepTimer?.let { timer -> viewModelScope.launch { timer.set.collect { uiState = uiState.copy(sleep = it) } } }
        // A force stop takes the alarm with it, until now.
        reminders?.arm()
        // Drop temp files left by a killed download or unpack, even if the user never opens that feature again.
        sweepStaleDownloads?.let { sweep -> viewModelScope.launch(systemDispatcher) { sweep() } }
    }

    var uiState by screen
        private set

    /** Kept lines practised as cards. */
    private val cards = PracticeCards(screen, viewModelScope, playback, matcher, savedLinesStore, AppTraitsStore(preferences, wallClock), wallClock, now, reminders, newPlayer = newLinePlayer, readDispatcher = systemDispatcher, clockLog = practiceClockLog)

    /** Kept lines toggled, timed, read, translated, and migrated with the song's lyrics. */
    private val savedLineSync = SavedLineSync(
        screen, viewModelScope, savedLinesStore, systemDispatcher,
        { appFollowing }, { appLeadMs }, { timedHearing }, ::wordsLength, cards::timingChanged, ::practiseSong
    )

    /** Readings, ChatGPT/sung reading fixes, translations, and UniDic loading for the words shown. */
    private val lyricsLearning = LyricsLearning(
        screen, viewModelScope, preferences, systemDispatcher, translator, translationLanguage, tutor, lyricsLanguage,
        sungReadings, uniDic, heardReadings, offline, savedLineSync, ::usesChatGpt, ::sameSong, ::shown,
        ::hearSinging, { readingScoreJob?.cancel() }, { readingOnlyJob?.cancel() }
    )

    /** Songs kept for offline, and what's fetched ahead for them. */
    val offlineKeeping = OfflineKeeping(
        screen, viewModelScope, offline, preferences, playback, lyricsFinder, artwork, translator, chordFinder, systemDispatcher,
        lyricsLearning::translateInto, ::sameSong, { playingNow.followedNow }, sings = sungReadings != null, lyricsLearning::sungReadingsOf, heardReadings
    )

    /** What's asked about the words, of ChatGPT or the translator. */
    val tutoring = Tutoring(screen, viewModelScope, tutor, translator, savedLinesStore, lyricsLearning::translateInto, ::shown, savedLineSync::timedAt)

    private val reporting = Reporting(
        screen, viewModelScope, reports, autoReports, reportPaceMs, this.playback, systemDispatcher,
        { found }, { sungStore.heard(it, foundLines) }, { playedIn }, ::currentPlayerTiming, ::handTiming, { timedByHand }
    )

    private val oneTapFixes = OneTapFixes(
        screen, viewModelScope, oneTap, { this.playback?.hasAccess() == true }
    ) {
        refreshSystemState()
        refreshFollowing()
        // Allowed, the alarm is set again for the exact minute at once, and the problem goes.
        refreshReminder()
    }

    /**
     * Spotify's words for a song it picked, learned as one plays, come off the songs Recent saved with them at once,
     * there and in the widget and the launcher (Issue #1415).
     */
    private val recommendedWordsLearned = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != RecommendedWords.KEY) return@OnSharedPreferenceChangeListener
        historyStore.tidy()
        uiState = uiState.copy(history = historyStore.load())
    }.also(preferences::registerOnSharedPreferenceChangeListener)

    override fun onCleared() {
        cards.release()
        playback?.close()
        coverSound?.letGo()
        oneTapFixes.close()
        appSettings.close()
        preferences.unregisterOnSharedPreferenceChangeListener(recommendedWordsLearned)
        // Gone, Crosstune no longer undoes what it asked of an app.
        playback?.forgetAsks()
    }

    /**
     * Does all there is to fix, through Shizuku or root: stops the apps in the way, allows the
     * links, the microphone, lyrics following music apps, and a late reminder's exact minute. What it couldn't do is still there to fix by hand.
     */
    fun setUpInOneTap() = oneTapFixes.setUp()

    /**
     * Fixes [fix] in one tap, through Shizuku or root, after setup as during it, rather than by hand,
     * and [then] does what it was for; what it couldn't is left to the steps. Whether there's one tap to try.
     */
    fun fixInOneTap(fix: OneTapFix, then: () -> Unit = {}): Boolean = oneTapFixes.fix(fix, then)

    private val effectChannel = Channel<Effect>(Channel.BUFFERED)
    val effects: Flow<Effect> = effectChannel.receiveAsFlow()

    /** App preferences, link interception, destinations, system state, and connection recovery. */
    private val appSettings: AppSettings = AppSettings(
        screen, viewModelScope, preferences, interception, historyStore, this.playback, systemDispatcher, effectChannel,
        microphoneAccess, oneTapFixes::withOneTap, { playingNow.refreshConfirmedRadioQueue() },
        { searchAndRecent.prepareResultDestination() }, { searchAndRecent.lookUpAsNow(it) },
        { playingNow.retryListens }, { playingNow.clearRetryListens() }, { playingNow.hasHeld },
        { searchAndRecent.markLinkWaiting() }, { searchAndRecent.retryIfWaiting() }, { playingNow.nameHeld() },
        ::showLyrics, lyricsLearning::retryTranslation, { chordsController.retry() }, { searchAndRecent.searchSongs(it) }
    )

    /** Link resolution, search, Recent history, playlist covers, and destination handoff. */
    private val searchAndRecent: SearchAndRecent = SearchAndRecent(
        screen, viewModelScope, resolver, matcher, songSearcher, tutor, historyStore, this.playback, qobuzNumbers,
        effectChannel, ::usesChatGpt, { playingNow.forgetHeld() }, ::cancelContentWork, { playerSession.cancelTrackWork() },
        appSettings::adoptDefault, appSettings::selectNotFoundAction, appSettings::showError, ::lookAhead,
        interception::isInstalled, { playerSession.playResult(it) }
    ) { tracks, service, destination, queue, name -> playerSession.playOn(tracks, service, destination, queue, name) }

    private val chatGptAccount = ChatGptAccount(
        screen, viewModelScope, preferences, chatGpt,
        openUrl = { url -> effectChannel.send(Effect.Open(url, packageName = null, finishAfterOpen = false)) },
        onModelPicked = {
            tutoring.stopExplaining()
            lyricsLearning.translateAgain(uiState.learning.copy(explanation = null, songExplanation = null, artist = null))
        },
        onSignOut = { if (lyricsLearning.readingWithChatGpt) dismissLyrics() }
    )

    /** Song recognition, held offline listens, the playing-now bar, radio queue checks, and by-ear naming. */
    private val playingNow: PlayingNow = PlayingNow(
        screen, viewModelScope, matcher, lyricsFinder, this.playback, interception, listener, now, mayCalibrate,
        mayCapture, effectChannel, offlineKeeping, searchAndRecent, ::sameSong, { followingRadioLyrics },
        { listOfNotNull(alongJob, singingJob, voiceJob) }, { cancelContentWork() },
        { heardSong = null; hear(null) },
        { heard ->
            heardSong = heard.metadata
            // Its words aren't found yet, so the gap for them moves it once they are.
            hear(heard.clock, heard.matchId, lengths = setOfNotNull(heardLengthOf(heard)))
            heardAtMs = now()
        },
        { showLyricsFor(it) }, ::showQueueLyrics
    ) { song, app, unnamed ->
        playerSession.openPlayer(
            song, app, link = null, played = true, unnamed = unnamed, session = unnamed?.session,
            wordsBackUntilMs = null, beforeAd = null
        )
    }

    private data class StreamLead(val song: MusicMetadata, val play: LeadPlay, val leadMs: Long)
    private val streamLead = MutableStateFlow<StreamLead?>(null)

    /** Play queues, starting playback in music apps, ad/left watches, and the player overlay and controls. */
    private val playerSession: PlayerSession = PlayerSession(
        screen, viewModelScope, matcher, lyricsFinder, this.playback, interception, now, lookAhead, playQueue,
        queueOrder, sleepTimer, qobuzNumbers, effectChannel, oneTapFixes, appSettings, searchAndRecent, playingNow,
        streamLead, ::sameSong, ::asPlayed, { key, asked -> kept[key]?.takeIf { it.madeWith == madeWith(asked) } },
        { finder, key, asked -> lookingAhead[key] ?: lookUpAhead(finder, key, asked) },
        { nextPaused }, ::playerFollowing, ::streamLeadFor, ::wordsGoOnTo, ::showLyricsFor, ::uncover, ::hearUnderCover
    )

    init {
        appSettings.start()
        // What's kept for offline, and what's still to fetch for it.
        viewModelScope.launch { offlineKeeping.showKept() }
        // Read as the app starts, before anyone can open them, so they show at once as they were left.
        keptOnDisk?.let { disk ->
            viewModelScope.launch {
                val read = withContext(systemDispatcher) { disk.entries().mapNotNull { (key, json) -> KeptWords.from(json)?.let { key to it } } }
                // Any shown since are newer.
                read.forEach { (key, words) -> if (key !in kept) kept[key] = words }
            }
        }
        val readingCache = if (lyricsFinder != null && sungReadings != null) CachedSavedReadings(lyricsFinder, sungReadings, tutor) else null
        // Read older lines again without opening their songs. Before dictionary versions were saved, only the caches can tell how they were sung.
        if (uiState.savedLines.any { it.readByOlder || (readingCache != null && it.needsCachedReading) }) {
            viewModelScope.launch {
                // As they were read: with UniDic, when it's on the phone; never fetched for this.
                uniDic?.let { if (Readings.uniDic == null) Readings.uniDic = it.tokenizer(fetch = false) }
                savedLinesStore.change(systemDispatcher) { kept ->
                    val versioned = readAgain(kept) ?: kept
                    readingCache?.refresh(versioned) ?: versioned.takeIf { it != kept }
                }?.let { fresh ->
                    // A session started while this ran copied the old lines. It shows these, and keeps its order and schedule.
                    uiState = uiState.copy(savedLines = fresh, practice = uiState.practice?.withReadings(fresh))
                }
            }
        }
        updates?.let { checker ->
            viewModelScope.launch {
                // Asked first, so what changed on screen meanwhile is kept.
                val update = checker.newer()
                uiState = uiState.copy(update = update)
            }
        }
        chatGptAccount.start()
    }

    /** Opens the browser to sign in with ChatGPT, and waits for it to come back; [done] once it's over. */
    fun signInWithChatGpt(done: () -> Unit) = chatGptAccount.signIn(done)

    /** Stops waiting for the browser, which won't be listened to anymore. */
    fun cancelChatGptSignIn() = chatGptAccount.cancelSignIn()

    fun dismissChatGptWelcome() = chatGptAccount.dismissWelcome()

    /** Asks [slug] from now on: the words are translated again, and lines, the song and its artist explained again, by it. */
    fun pickChatGptModel(slug: String) = chatGptAccount.pickModel(slug)

    fun signOutOfChatGpt() = chatGptAccount.signOut()

    /**
     * Re-reads what can change outside this screen. A share can be handled by another Crosstune
     * instance that saves the item and finishes, leaving this one with a stale Recent list.
     */
    fun refreshSystemState() = appSettings.refreshSystemState()

    fun onUrlChange(text: String) = searchAndRecent.onUrlChange(text)

    /** Resolves what the user typed, leaving the text field as typed. */
    fun resolveTypedInput() = searchAndRecent.resolveTypedInput()

    /**
     * Looks [query] up as a song's name and offers what was found to pick from, so a song can be
     * converted without its link. Nothing is searched for a link, which is already all it needs.
     */
    fun searchSongs(query: String) = searchAndRecent.searchSongs(query)

    /** The songs ChatGPT named for the description searched, as a playlist to play or share. */
    fun playlistFromSearch() = searchAndRecent.playlistFromSearch()

    /** Songs like [song], from ChatGPT, each found in the catalogue, as a playlist. */
    fun songsLike(song: MusicMetadata) = searchAndRecent.songsLike(song)

    /** Closes the songs offered, leaving the typed text as it was. */
    fun dismissSongSearch() = searchAndRecent.dismissSongSearch()

    /**
     * Opens the chosen song where the result goes, matched like a song of its own. Its own link,
     * where it has one, is what gets resolved, so it opens in the default app exactly as if that
     * link had been pasted.
     */
    fun chooseSong(song: MusicMetadata) = searchAndRecent.chooseSong(song)

    /** Opens a song ChatGPT named, by [title] and [artist], like one picked from a search. */
    fun openNamedSong(title: String, artist: String) = searchAndRecent.openNamedSong(title, artist)

    fun settingsLeft() = appSettings.settingsLeft()

    /** A link only handed on, the words floating again: done with it, so the words show when Crosstune's opened, not the hand-off. */
    fun handedOn() = appSettings.handedOn()

    /** A song opened in an app, which loads it: an error as it does is no answer to what Crosstune asked of an app before. */
    fun songOpenedInApp() = appSettings.songOpenedInApp()

    /**
     * Resolves a link from another app and opens it (or offers destinations) as soon as it is
     * ready; in [destination] when the user already chose one, e.g. with a share sheet target.
     * With [show], it only shows the result, for the user to pick what to do. Otherwise it goes
     * where links go: straight to the app, or to the song's card here. With [keepWords], the words
     * floating as it came stay, and the player under them, for a link only handed on.
     */
    fun resolveIncoming(text: String?, destination: Destination? = null, show: Boolean = false, after: AfterLookup = AfterLookup.OPEN, keepWords: Boolean = false) =
        searchAndRecent.resolveIncoming(text, destination, show, after, keepWords)

    /** Whether a link just copied may be filled in: nothing else is shown or under way. */
    val readyForCopy get() = searchAndRecent.readyForCopy

    /** A music link copied a moment ago, filled in as if pasted; a YouTube video only once it's known to be music. */
    fun pasteCopy(text: String) = searchAndRecent.pasteCopy(text)

    @VisibleForTesting
    internal val lookingUp get() = searchAndRecent.lookingUp

    /** Clipboard text pasted with the field's Paste button: looked up, but only opened on request. */
    fun pasteLink(text: String?) = searchAndRecent.pasteLink(text)

    /** Clipboard text from the Quick Settings tile or a launcher shortcut, which may name the app to open it in. */
    fun resolveClipboard(text: String?, destination: Destination?, show: Boolean, after: AfterLookup) =
        searchAndRecent.resolveClipboard(text, destination, show, after)

    fun retry() = searchAndRecent.retry()

    /**
     * The phone reaching the internet, or not. Back online, what couldn't be done without it is done
     * now: the link looked up, the song heard named, the words, their translation, their chords and the songs of a
     * name. The song heard is named from the sound heard then, not listened for again, as what plays
     * now may be another one.
     */
    fun connectionChanged(online: Boolean) = appSettings.connectionChanged(online)

    /** Whether Try again listens again, since listening failed before a song was found. */
    val retryListens get() = playingNow.retryListens

    /**
     * Listens for a song playing nearby, then shows it as a pasted link would: by its Apple Music
     * link when Shazam knows it, like a Shazam link, or else by its name, like a Now Playing song.
     * With [lyrics], its words open as soon as it's named. The microphone permission is already granted.
     */
    fun listen(lyrics: Boolean = false) = playingNow.listen(lyrics)

    /**
     * Offers what music apps play while Crosstune is in sight, fetching each song's words ahead. A
     * song an app paused stays offered, with its app's buttons, as long as the app has it.
     */
    suspend fun watchPlayingNow() {
        val start = playingNow.prepareWatch() ?: return
        val source = start.source
        val previousUnnamed = start.previousUnnamed
        // Registration, callbacks and cancellation share the main thread, so none can reattach
        // a controller while the lifecycle is releasing its listeners.
        coroutineScope {
            launch { playingNow.watchNowPlaying(source) }
            launch { playingNow.followNowPlaying(source, start.previous) }
            launch { playingNow.nameUnnamed(source) }
            launch { followUnnamed(source, previousUnnamed) }
        }
    }

    private suspend fun followUnnamed(source: PlaybackSource, previous: Unnamed?) =
        playingNow.followUnnamed(source, previous)

    /** Tells whether the bar with what's playing is on screen, as it comes and goes. */
    fun playingBarInSight(shown: Boolean) = playingNow.playingBarInSight(shown)

    /**
     * Shows the song heard in what an app plays, as a pasted link would, when it's safe to. With none heard
     * when it can't be named by ear, what Crosstune once took it for, a song by its title alone, opens as
     * that did, card and player, as the user asks for it, never by itself. Else, the player on what the app
     * plays, as it names it.
     */
    fun openPlayingUnnamed() = playingNow.openPlayingUnnamed()

    /** The player on what an app plays with no song named, as the app names it, with its buttons, as a swipe up from the bar opens it. */
    fun peekPlayingUnnamed() = playingNow.peekPlayingUnnamed()

    /**
     * Opens the player on the song playing now, which then stays in sight. Its card is shown under
     * the player, so its link, Copy and Share are a swipe down away.
     */
    fun openPlayingNow() = playingNow.openPlayingNow()

    /** The player on the song playing now, alone, as a swipe up from the bar opens it before it's let go. */
    fun peekPlayingNow() = playingNow.peekPlayingNow()

    /** Pauses the song playing now, or plays it again: as its button shows, playing when its app doesn't say where it is. */
    fun playingNowPlayPause() = playingNow.playingNowPlayPause()

    fun playingNowSkip() = playingNow.playingNowSkip()

    fun stopListening() = playingNow.stopListening()

    /**
     * Plays the result's songs in YouTube Music or YouTube, as one queue of the first [MAX_QUEUE],
     * which is all YouTube takes; [playQueue] plays a longer list on from there. In an app that takes
     * no list, they play song by song. [shuffled], the whole list is shuffled first, as the app would
     * only shuffle the part it was given.
     */
    fun playAll(shuffled: Boolean = false) = playerSession.playAll(shuffled)

    /** Opens one of a playlist's songs where the result goes, matched like a song of its own. */
    fun openTrack(track: MusicMetadata) = playerSession.openTrack(track)

    /** Opens the result from a button tap; the picker passes the destination chosen for this link. */
    fun openResult(destination: Destination? = null, finishAfterOpen: Boolean = false) = searchAndRecent.openResult(destination, finishAfterOpen)

    /**
     * Has the song's app play it in the background, in Crosstune's player; opened on the song and left again
     * when it can't be asked, as Spotify. A tap can open a search if that's the only link. Autoplay stays on the card
     * when the app wouldn't play anything from the search.
     */
    fun playResult() = playerSession.playResult(tapped = true)

    fun closePlayer() = playerSession.closePlayer()

    /** Brings the app the player's song plays in forward as it is, which opening the song there would restart. */
    fun openPlayerApp() = playerSession.openPlayerApp()

    /**
     * The player's song's card under it, for its menu: looked up once that's opened on a song the
     * card isn't of, e.g. the next one its app went on to, rather than each song as it plays.
     */
    fun playerMenu() = playerSession.playerMenu()

    /** Closes the player on the song's card, with the apps to open it in over it. */
    fun playerOpenWith() = playerSession.playerOpenWith()

    /**
     * Plays or pauses the player's song; asked of its app again when it isn't playing it. What names no song has no
     * name to be asked for by, so once its app is on to another, the app plays whatever it has.
     */
    fun playerPlayPause() = playerSession.playerPlayPause()

    /** Has the app go on to its [next] song, or back to the one before, which the player then shows. */
    fun playerSkip(next: Boolean) = playerSession.playerSkip(next)

    /** Has the app shuffle, or play in order again. */
    fun playerShuffle() = playerSession.playerShuffle()

    /** Has the app repeat the next way, as music apps go round them: not at all, all of its list, then the song. */
    fun playerRepeat() = playerSession.playerRepeat()

    /** Presses the app's own like for the player's song. */
    fun playerLike() = playerSession.playerLike()

    /** Plays the song up next from the session that supplied the row. */
    fun playerPlayQueued(id: Long, session: Int) = playerSession.playerPlayQueued(id, session)

    /** Plays the list on from the song up next at [index], one it still has to ask the app for. */
    fun playerPlayLater(index: Int) = playerSession.playerPlayLater(index)

    /**
     * Moves the song up next at [from] to [to]: the app's songs among themselves, by the order
     * Crosstune keeps over the app's, and a list's still to ask for among theirs.
     */
    fun playerMoveQueued(from: Int, to: Int) = playerSession.playerMoveQueued(from, to)

    /** The player's song's card, under it, with its links. */
    fun playerCard() = playerSession.playerCard()

    /** Pauses the music in [minutes], or once the player's song ends, without them. */
    fun playerSleep(minutes: Int?) = playerSession.playerSleep(minutes)

    fun playerSleepOff() = playerSession.playerSleepOff()

    /** [songMs] is where in the song: a stream's clock is that far on from where the song started in it. */
    fun playerSeek(songMs: Long) = playerSession.playerSeek(songMs)

    /** The player's song's words, over it. */
    fun playerLyrics() = playerSession.playerLyrics()

    /**
     * Searches for the result by its name where it goes, whether or not it was found there: for another version of it,
     * under another name, or to pick it there without it starting.
     */
    fun searchResult() = searchAndRecent.searchResult()

    /** The offer's way: where the song is, or a search where it was going; with [remember], the way taken from then on. */
    fun takeNotFoundOffer(original: Boolean, remember: Boolean = false) = searchAndRecent.takeNotFoundOffer(original, remember)

    fun dismissNotFoundOffer() = searchAndRecent.dismissNotFoundOffer()

    fun selectNotFoundAction(action: NotFoundAction) = appSettings.selectNotFoundAction(action)

    private var lyricsJob: Job? = null

    @VisibleForTesting
    internal val findingWords get() = lyricsJob?.isActive == true

    private var followJob: Job? = null

    /** The last song Crosstune heard, so its words can follow on from where it was heard. */
    private var heardSong: MusicMetadata? = null

    /** Where [heardSong] is, as far as hearing it can tell, kept steady against what one hearing gets wrong. */
    private var heardClock: PlaybackClock? = null

    /** The recording Shazam matched [heardClock] to, and the gap moved it by, so a gap learnt later moves it too. */
    private var heardMatch: String? = null
    private var heardGapMs = 0L

    /** One recording length heard from Shazam, paired with the recording it matched so a later hearing past it can drop it. */
    private data class HeardLength(val matchId: String?, val lengthMs: Long)

    /**
     * How long the recording [heardClock] follows may be, as each hearing of the song since it was first heard said: Shazam
     * may name a short edit and then the album take, and either may be what plays.
     */
    private var heardLengths: Set<HeardLength> = emptySet()

    /**
     * How many listens in a row named nothing, since the song shown was last heard, or listening along started. One, as a
     * quiet bridge or talk over the song gives, stops [heardClock], but the song may still be playing; two say it stopped.
     */
    private var emptyListens = 0

    /** What put [heardClock] where it is, which says how far to trust it. */
    private var heardBy = HeardBy.HEARING

    /** A place heard far from where the words are, held until a second hearing agrees with it. */
    private var unconfirmed: PlaybackClock? = null

    /** When the song was last heard, so a hearing long ago isn't held against an app's say. */
    private var heardAtMs = 0L

    /** Where the app playing the song says it is, before taking off how far its video is ahead. */
    private var appFollowing: Following? = null

    /** The name of the app last seen playing the song shown, kept once it stops or goes on, which is often when a report goes. */
    private var playedIn: String? = null

    /** The package and the speed of the app [playedIn] names, kept the same way: a report about timing says which player and how fast. */
    private var playedPackage: String? = null
    private var playedSpeed: Float? = null

    /** How far the video an app plays is ahead of its song, as last heard; null until it's been heard. */
    private var appLeadMs: Long? = null
    /**
     * How far the video is ahead by the last hearing alone, while hearings don't agree on it yet: the
     * words follow from there meanwhile, rather than stand still, but it's never kept.
     */
    private var guessedLeadMs: Long? = null

    /** Where in what the app plays how far it's ahead was taken: a video may go a little slower or faster than the song, as an old transfer does, so it's only that far ahead there. */
    private var leadFromMs = 0L

    /** How fast each hearing of the video said it goes, wherever it said it is: a part played again is heard elsewhere, but at this speed. */
    private val leadSpeeds = mutableListOf<Float>()
    /** The recording Shazam matched the hearings [appLeadMs] was learnt from to, this time. */
    private var leadMatch: String? = null
    /**
     * How long the recording Shazam placed the song in to learn [appLeadMs] was: as long as the one the words are timed
     * for, the song was placed in them. Kept with the lead, so a lead kept from an earlier play says it too.
     */
    private var leadLengthMs: Long? = null
    /**
     * The app the words follow, by its package, and the recording it last named: when it goes on to another of the
     * song, another video of it or another app, how far the last one was ahead says nothing of this one (Issue #1392).
     */
    private data class LeadPlay(val app: String?, val recording: String?, val session: Int)
    private var leadPlay: LeadPlay? = null

    /**
     * Shazam's gap for the recording it [match]ed, as it was before the words were put in time by hand
     * by moving it, and the music apps' [leads] then, so Reset puts them all back; and the line that moved it.
     */
    private data class HandGap(val match: String, val gapMs: Long?, val leads: List<HandLead>, val lineMs: Long)

    /** How far [app] was ahead, [ms], before the words were moved by hand in it; [here] till it goes on to another play of the song. */
    private data class HandLead(val app: Following, val ms: Long, val here: Boolean = true)
    private var handGap: HandGap? = null
    private var leadTiming = LeadTiming()
    private var gapTiming = LeadTiming()
    /** The recording Shazam matched the hearings [gapTiming] holds to, as each has a gap of its own. */
    private var gapMatch: String? = null
    /** Shazam gap in the player-lag range waiting for singing alignment to arbitrate. */
    private var pendingGap: PendingGap? = null
    /** Most recent singing shift measured against the raw player clock in this play. */
    private var singingShiftMs: Long? = null
    private var autoCalibrating = false
    private var calibrationAttempted = false
    /**
     * The song whose lining up by itself was stopped as the app played it no more, as for an ad. That isn't giving up: while the
     * song stays open, its words aren't taken as off, and it starts again once the song plays.
     */
    private var liningCutShort: MusicMetadata? = null

    private var nextJob: Job? = null

    /**
     * A song with no words shown, still to be heard for a voice: whether it's taken for an instrumental, and the whiles heard
     * so far. Words found for it that LRCLIB's marks or its title say no one sings are [held], [final] or still to be timed better.
     */
    private data class Unsung(
        val song: MusicMetadata,
        val likelyInstrumental: Boolean,
        val tries: Int = 0,
        val held: LyricsFinder.Lyrics.Found? = null,
        val final: Boolean = true,
        val heldUntilMs: Long? = null
    )

    private var unsung: Unsung? = null
    private var voiceJob: Job? = null

    /** Shows held words if no listen settles them in the time one takes: see [HELD_MS]. */
    private var heldJob: Job? = null

    /** Hearing the words sung, to line them up, or to time them; [singingTries] since the app's clock last started or jumped. */
    private var singingJob: Job? = null
    /** A replay heard only to choose readings. Turning them off must leave a timing pass running. */
    private var readingOnlyJob: Job? = null
    private var readingScoreJob: Job? = null
    private val readingDecoder = Mutex()

    /** What was heard sung of the song shown, its words found with no timing, to time them by: this time, and the times before. */
    private var heardStretches: List<HeardStretch> = emptyList()

    /** The [heardStretches] the lines shown were timed by: the timing of the last while heard is stopped when Crosstune goes out of sight. */
    private var timedBy: List<HeardStretch> = emptyList()
    private var timingJob: Job? = null
    /** The hearing that supplied the lines on screen, including a sheet restored before we follow its player. */
    private var timedHearing: String? = null
    private var timedWithPlayerLength: Long? = null
    private var singingTries = 0

    /**
     * Whether the app's clock is known to be where the song is: Crosstune saw it say so as the song
     * started. Picked up partway, or after a pause or a move, it may be most of a second behind, as
     * YouTube Music's often is, so the singing heard then puts this time right, and only this time,
     * unless the words are heard far further off than that.
     */
    private var clockSure = false
    /** The app's clock as last said, to tell when it jumps rather than plays on. */
    private var lastAppClock: PlaybackClock? = null
    /** Where lines were heard sung by the app's clock, unsure, so for this time only; and whether they were. */
    private var heardPoints: List<SyncPoint> = emptyList()
    /** Whether no singing was heard where the words are timed, and none found yet: no line is shown sung till it is. */
    private var unheard = false
    /** Whether singing was heard this time in a video as long as the recording the words are timed for, so they're in time where they are: see [showWhereTimed]. */
    private var sungWhereTimed = false
    private var heardThisTime = false
    /** How far off the words as found a whole while heard last said they are, far enough off to say they're off themselves, with the app's clock unsure: they're kept so once another while agrees. */
    private var farOffMs: Long? = null
    /** A hearing kept before this listening session, not another hearing in this session. */
    private var pendingBeforePlay: PendingShift? = null
    /** Whether the lines shown were moved this time by a while found further off than near lines are looked at, and nothing agreed yet. */
    private var movedFar = false
    /** Whether the words are being lined up to the singing, through the song, with the app's clock sure; lines heard so far stay till it's done. */
    private var liningUp = false
    private val singingModel = SingingModelFetcher(screen, viewModelScope, singing) {
        // The misses were for want of the speech model, which is here now.
        singingTries = 0
        hearSinging()
    }

    /** Set once the song shown was playing while its words were open, so the next song an app plays takes over. */
    private var shownPlayed = false

    /** Set while Crosstune is out of sight with no words floating, when the words don't go on to the next song. */
    private var nextPaused = false

    /**
     * Fetches the shown song's words and shows them. A song with no words of its own says so
     * rather than showing nothing, so it isn't read as a lookup that hasn't answered. Timed words
     * follow the song while something says where it is.
     */
    fun showLyrics() {
        // Retry asks again for the words shown, which after listening along may be another song than the result's.
        showLyricsFor(uiState.lyricsFor ?: uiState.result ?: return, playing = followingRadioLyrics)
    }

    /** [requested] as its words are looked up: as the app playing it has it, when one does. */
    private fun asPlayed(requested: MusicMetadata): MusicMetadata {
        val current = playback?.recording(requested)?.takeIf { sameSong(it, requested) && it.recordingId != null } ?: return requested
        val sourceUrl = requested.url ?: uiState.link?.url?.takeIf { uiState.result?.copy(artworkUrl = requested.artworkUrl) == requested }
        return RecordingKey.asPlayed(requested, current, sourceUrl)
    }

    /** The words of songs shown, by recording, while they're being looked up ahead. */
    private val lookingAhead = HashMap<String, Deferred<LyricsFinder.FirstLook>>()

    /**
     * Looks up the words of the song shown as it shows, so they're there, or on their way, when
     * opened; once found they're kept by the finder, so only one still on its way is held here.
     */
    private fun lookAhead() {
        // A link going straight to the user's app shows nothing here to open the words of.
        val finder = lyricsFinder?.takeIf { lookAhead && !uiState.handingOff } ?: return
        val song = uiState.result?.takeIf { it.type == ItemType.TRACK }?.let(::asPlayed) ?: return
        val key = RecordingKey.of(song)
        if (key in lookingAhead || key in kept) return
        lookUpAhead(finder, key, song)
    }

    /**
     * Looks up [song]'s words, held under [key] till they're found. Held before the lookup runs: answered at once from
     * what's kept, it'd be dropped before it was held, then held for good, and the song never looked up ahead again.
     */
    private fun lookUpAhead(finder: LyricsFinder, key: String, song: MusicMetadata): Deferred<LyricsFinder.FirstLook> =
        viewModelScope.asyncKept({ look -> lookingAhead[key] = look; look.invokeOnCompletion { lookingAhead.remove(key) } }) { finder.firstLook(song) }

    /** Whether the open lyrics follow the songs Radio Garden puts in its queue. */
    var followingRadioLyrics by mutableStateOf(false)
        private set

    /** A radio queue has a song name but no song clock. Listen to the phone to find the position. */
    private fun showQueueLyrics(song: MusicMetadata) {
        val firstSong = !followingRadioLyrics
        followingRadioLyrics = true
        playingNow.alongByPhone = true
        showLyricsFor(song, playing = true)
        if (firstSong) listenAlong()
    }

    private var lyricsFromFallback = false
    private var lyricsCanPreview: Boolean? = null

    private fun showLyricsFor(requested: MusicMetadata, playing: Boolean = false) {
        val song = asPlayed(requested)
        // Only a song has words, and one whose artist is unknown can't be looked up safely.
        val finder = lyricsFinder ?: return
        if (song.type != ItemType.TRACK || song.artist.isBlank()) return
        // Already showing these words, or on the way, so a second tap doesn't fetch them again. A lookup
        // that failed is worth asking again, so Retry is the one case that does fetch.
        if (uiState.lyricsFor == song && (uiState.lyrics.isNotEmpty() || uiState.isLoadingLyrics)) return
        // A song just heard, or playing as it's shown, is followed on to the next one; one picked to read stays.
        shownPlayed = playing || isHeard(song)
        val sendAfterLeaving = leaveWords()
        keepShown()
        resetLyricsSession()
        if (showKept(song)) {
            follow(song)
        } else {
            loadFreshLyrics(finder, song)
        }
        reporting.offerOwed(song)
        watchNext(song)
        if (sendAfterLeaving) reporting.sendOwed()
        // A song Crosstune just heard is still playing nearby, so it keeps listening, to stay in time with it.
        if (isHeard(song)) listenAlong()
    }

    private fun isHeard(song: MusicMetadata) = heardSong?.let { sameSong(it, song) } == true

    private fun resetLyricsSession() {
        lyricsJob?.cancel()
        stopLearning()
        stopFollowing()
        foundLines = emptyList()
        found = null
        lyricsFromFallback = false
        lyricsCanPreview = null
        heardStretches = emptyList()
        timedBy = emptyList()
        timedHearing = null
        timedWithPlayerLength = null
        unsung = null
        voiceJob?.cancel()
        heldJob?.cancel()
        restored = null
        syncPoints = emptyList()
        wordsPace = 1.0
        keptByHand = false
        handGap = null
    }

    private fun loadFreshLyrics(finder: LyricsFinder, song: MusicMetadata) {
        viewModelScope.launchKept({ lyricsJob = it }) {
            var first: LyricsFinder.FirstLook? = null
            // No words found, and whether it's taken for an instrumental: worked out once that shows, as it may wait on the app.
            var noWords: Boolean? = null
            uiState = uiState.copy(
                lyricsFor = song, lyricsPlaybackCover = null, lyrics = "", lyricLines = emptyList(), lyricsSynced = false, lyricsTimedByEar = false, lyricsOffTake = false, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = true, learning = uiState.learning.fresh(), chords = uiState.chords.fresh(),
                canFollowApps = playback?.hasAccess() == true
            )
            try {
                // A lookup that failed says so, rather than claiming the song has no words. The words
                // show as soon as they're found, and their timing may get better after.
                val look = lookingAhead.remove(RecordingKey.of(song))?.await() ?: finder.firstLook(song)
                first = look
                noWords = applyFirstLook(song, look)
            } finally {
                if (isActive) uiState = uiState.copy(isLoadingLyrics = false)
            }
            noWords?.let { noWordsFound(song, likelyInstrumental = it) }
            follow(song)
            first.takeIf { !it.final }?.let { retime(song, it.lyrics) }
            reporting.reportUntimed()
        }
    }

    private suspend fun applyFirstLook(song: MusicMetadata, look: LyricsFinder.FirstLook): Boolean? {
        lyricsFromFallback = look.fallback
        return when (val answer = look.lyrics) {
            is LyricsFinder.Lyrics.Found -> {
                if (!look.fallback) lyricsFinder?.let { syncStore.recoverHandTiming(song, answer, it) }
                if (answer.markedInstrumental) held(song, answer, look.final) else showWords(song, answer)
                null
            }
            // No words were shown while looking, so there's none to clear.
            LyricsFinder.Lyrics.None -> false
            // Having no words is what an instrumental is, not a problem.
            LyricsFinder.Lyrics.Instrumental -> {
                uiState = uiState.copy(lyricsInstrumental = true)
                null
            }
            // Taken for an instrumental by its genre, which can be wrong: heard for a voice first.
            LyricsFinder.Lyrics.LikelyInstrumental -> {
                uiState = uiState.copy(lyricsInstrumental = true)
                true
            }
            LyricsFinder.Lyrics.Unavailable -> {
                uiState = uiState.copy(lyrics = "", lyricsFailed = true)
                null
            }
        }
    }

    /** [answer], the words found for [song], shown. */
    private suspend fun showWords(song: MusicMetadata, answer: LyricsFinder.Lyrics.Found, heardSinging: Boolean = false) {
        lyricsCanPreview = !answer.markedInstrumental || heardSinging
        useFoundTiming(song, answer)
        val lines = adjustedLines(song, syncPoints)
        uiState = uiState.copy(
            lyrics = answer.words, lyricLines = lines, lyricsSynced = syncPoints.isNotEmpty(), lyricsFailed = false,
            lyricsInstrumental = false, lyricsOffTake = timedForAnother(song),
            learning = uiState.learning.fresh(Readings.displayScriptOf(linesShown(lines, answer.words)))
        )
        // Words with no timing, heard sung before, are timed as they were heard.
        if (answer.lines.isEmpty()) {
            heardStretches = heardUntimed?.let { HeardSongs(it).load(song, answer.words) }.orEmpty()
            timeByEar(song, answer)
        }
        savedLineSync.follow(song)
        savedLineSync.time(song, heardFor = HeardSongs.keyOf(song, answer.words).takeIf { answer.lines.isNotEmpty() })
        lyricsLearning.learn()
        chordsController.load()
        restoreIfNeeded(song)
    }

    /** Restore saved points for these timestamps, including when retiming returns the sheet they were set on. */
    private fun useFoundTiming(song: MusicMetadata, answer: LyricsFinder.Lyrics.Found) {
        foundLines = answer.lines
        found = answer
        syncStore.pending(song, foundLines)
        syncPoints = syncStore.load(song, foundLines, ownTimes)
        wordsPace = syncStore.pace(song, foundLines, ownTimes)
        keptByHand = syncStore.byHand(song, foundLines, ownTimes)
    }

    /**
     * Keeps the words shown as the app's left, for when they're opened again: once all that's on for
     * them is worked out, as it still is while Android lets the app run, e.g. timing them better.
     */
    fun keep() {
        // One at a time, as one that ends can start another, e.g. the translation once the words are found.
        val busy = listOfNotNull(lyricsJob, lyricsLearning.activeReadingsJob, restoreJob, lyricsLearning.activeTranslationJob, chordsController.activeJob).firstOrNull { it.isActive }
        if (busy == null) keepShown() else viewModelScope.launch { busy.join(); keep() }
    }

    /**
     * Keeps the words shown for when they're opened again, once all that's on for them is worked out;
     * left before that, they're looked up again.
     */
    private fun keepShown() {
        val song = uiState.lyricsFor ?: return
        if (!wordsReadyToKeep()) return
        val learning = uiState.learning
        val key = RecordingKey.of(song)
        val hearing = lyricsLearning.sheetFor(song)
        // Where lines were heard this time only isn't kept: next time the app's clock may be sure.
        val points = withGuess(syncPoints)
        val lines = if (heardPoints.isEmpty() && points == syncPoints) uiState.lyricLines else linesFrom(song, points)
        val words = KeptWords(
            uiState.lyrics, lines, uiState.lyricsSynced, found, foundLines, restored, points,
            // A translation that failed is asked for again.
            learning.copy(lines = hearing?.base ?: learning.lines, translations = if (learning.translationFailed) emptyList() else learning.translations),
            // Chords none were found for are looked for again.
            madeWith(song), uiState.chords.takeIf { it.sheet != null } ?: uiState.chords.fresh(), wordsPace, canPreview = lyricsCanPreview,
            humanReadings = hearing?.human.orEmpty(),
            withoutChatGpt = keptReadingsWithoutChatGpt(song, learning),
        )
        kept[key] = words
        keptOnDisk?.let { disk ->
            viewModelScope.launch { disk.keep(key, words.json()) }
        }
    }

    /** Words borrowed offline still need a lookup, and work in progress can be kept when it finishes. */
    @VisibleForTesting
    internal fun wordsReadyToKeep(): Boolean =
        !lyricsFromFallback && found?.retryTiming != true && uiState.lyrics.isNotEmpty() && !uiState.isLoadingLyrics && lyricsJob?.isActive != true &&
            lyricsLearning.activeReadingsJob == null && restoreJob?.isActive != true && !uiState.learning.translating && !uiState.chords.loading

    /**
     * Shows [song]'s words as they were left, when they're kept and were worked out as they would
     * be now, and says whether they were. Words with more in them than would be shown now, e.g. a
     * credit since left out, are worked out again.
     */
    private fun showKept(song: MusicMetadata): Boolean {
        val kept = kept[RecordingKey.of(song)]?.takeIf {
            (it.madeWith == madeWith(song) || !usesChatGpt() && it.withoutChatGpt != null && it.withoutChatGpt == keptReadingsWithoutChatGpt(song, it.learning)) &&
                it.canPreview != false && it.found?.let { found -> LyricsFinder.cleaned(found, song) == found } != false
        } ?: return false
        timedHearing = if (kept.timedByEar) HeardSongs.keyOf(song, kept.sourceWords) else null
        found = kept.found
        foundLines = kept.foundLines
        syncStore.pending(song, foundLines)
        lyricsCanPreview = kept.canPreview
        restored = kept.japanese
        syncPoints = kept.syncPoints
        wordsPace = kept.pace
        keptByHand = syncStore.byHand(song, foundLines, ownTimes)
        val sameTranslation = kept.madeWith == madeWith(song)
        uiState = uiState.copy(
            lyricsFor = song, lyricsPlaybackCover = null, lyrics = kept.lyrics, lyricLines = kept.lines, lyricsSynced = kept.synced, lyricsTimedByEar = kept.timedByEar, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = false,
            learning = uiState.learning.fresh(kept.learning.script).copy(
                lines = kept.learning.lines, names = kept.learning.names, readingsUnfinished = kept.learning.readingsUnfinished,
                translations = kept.learning.translations.takeIf { sameTranslation }.orEmpty(),
                titleMeaning = kept.learning.titleMeaning.takeIf { sameTranslation }, fromRomaji = kept.learning.fromRomaji
            ),
            chords = kept.chords.copy(on = uiState.chords.on), canFollowApps = playback?.hasAccess() == true
        )
        uiState = uiState.copy(lyricsOffTake = timedForAnother(song))
        savedLineSync.follow(song)
        savedLineSync.time(song)
        // Whatever's switched on since, and wasn't worked out then.
        lyricsLearning.resumeKept(song, kept.learning, kept.humanReadings)
        lyricsLearning.learn()
        chordsController.load()
        restoreIfNeeded(song)
        return true
    }

    /**
     * What a song's words are worked out with: how they're looked up and read, as words looked up or read
     * before a fix are looked up again, the language they're translated into, those left untranslated, and,
     * signed in, ChatGPT, how it's asked to translate and its model, which translate them, put their
     * readings right and write romaji in Japanese.
     */
    private fun madeWith(song: MusicMetadata) =
        listOf(LyricsFinder.cacheVersion(song), Readings.VERSION, lyricsLearning.translateInto(), uiState.learning.untranslated.sorted(), usesChatGpt(), uiState.learning.chatGptTranslation, TRANSLATION_VERSION, uiState.chatGpt.model).toString()

    /**
     * [found], [song]'s words as shown, timed better once that's worked out, e.g. from another copy
     * of the song; kept as they are when they're put in time by hand meanwhile.
     */
    private suspend fun retime(song: MusicMetadata, found: LyricsFinder.Lyrics) {
        // Words held while a voice is listened for aren't shown yet: they're timed once they are.
        if (found !is LyricsFinder.Lyrics.Found || (found.markedInstrumental && found !== this.found)) return
        val finder = lyricsFinder ?: return
        // Put in time by hand, they stay as they are, next time too: that timing is kept for these lines (Issue #1164).
        // No copy is looked for then, and they're kept for good, so none is next time either.
        if (byHand(song)) return finder.keep(song, found)
        val better = finder.retimed(song, found) as? LyricsFinder.Lyrics.Found ?: return
        if (better.lines == found.lines) {
            if (better.retryTiming != found.retryTiming && shown(song)) this.found = better
            return
        }
        // Or put in time by hand while the copies were looked for, which kept the better times meanwhile.
        if (byHand(song)) return finder.keep(song, found)
        if (!mayRetime(song)) return
        val was = wordLines()
        // Words found in Latin letters that ChatGPT wrote in their own script stay so, each line with the line it was
        // written for, wherever the copy has it (Issue #1578).
        restored = carryRestored(found, better)
        useFoundTiming(song, better)
        uiState = uiState.copy(lyricLines = shown(adjustedLines(song, syncPoints)), lyricsSynced = syncPoints.isNotEmpty(), lyricsTimedByEar = false, lyricsOffTake = timedForAnother(song))
        val moved = MovedLines(was, wordLines())
        if (wordLines() != was) linesMoved(moved)
        // A line repeated is played from where the copy times it now.
        uiState.repeating?.let { line ->
            stopRepeating()
            moved.of(line)?.let(::repeatLine)
        }
        savedLineSync.follow(song)
        // A synchronized copy also replaces provisional times from the singing heard for these words.
        savedLineSync.time(song, heardFor = HeardSongs.keyOf(song, found.words))
        // They may end elsewhere now, so a place heard past the end of what plays may be in them, or no longer.
        keepInTime()
    }

    private fun carryRestored(found: LyricsFinder.Lyrics.Found, better: LyricsFinder.Lyrics.Found): List<String>? =
        restored?.let { written ->
            val now = better.lines.map { it.text }
            MovedLines(found.lines.map { it.text }.ifEmpty { found.words.lines() }, now).from.mapIndexed { line, at -> at?.let(written::getOrNull) ?: now[line] }
        }

    /**
     * The words shown are in other lines now, as [moved] says, e.g. timed by another copy that leaves out their blank lines:
     * what was worked out line by line moves with its line (Issue #1578). What's still being worked out goes on, as asking
     * again costs data, and moves with its line once it's done, see [forShown].
     */
    private fun linesMoved(moved: MovedLines) {
        lyricsLearning.linesMoved(moved)
        tutoring.linesMoved(moved::of)
        // What a line now never had, or failed to get, as a translation asked offline, is asked for again.
        lyricsLearning.learn()
    }

    /**
     * [done], worked out line by line for [lines], for the lines shown now, which another copy of the song may have timed
     * meanwhile, leaving some out; null when a line shown now isn't one of those.
     */
    private fun <T> forShown(lines: List<String>, done: List<T>): List<T>? = MovedLines(lines, wordLines()).carried(done)

    /** Whether [song]'s words may still be timed anew: they're still shown, and no one has put them in time, by hand or by the singing. */
    private fun mayRetime(song: MusicMetadata) = shown(song) && syncPoints.isEmpty() && handGap == null

    /** Whether [song]'s words are the ones shown, and put in time by hand. */
    private fun byHand(song: MusicMetadata) = shown(song) && keptByHand

    /** Whether [song]'s words are the ones shown. */
    private fun shown(song: MusicMetadata) = uiState.lyricsFor?.let { sameSong(it, song) } == true

    private fun sameSong(one: MusicMetadata, other: MusicMetadata) =
        SongNames.titleNames(one.title).any { title -> SongNames.titleNames(other.title).any { SongNames.same(title, it) } } && SongNames.sameArtist(one.artist, other.artist) &&
            (one.recordingId == null || other.recordingId == null || one.recordingId == other.recordingId)

    /**
     * Where [song] is, as Crosstune last heard it, when that's the song it heard. Not past the end of what the phone
     * plays and of the words too: that place is in a longer recording of the song than both, and the words followed
     * there would light a line minutes off till it's heard again (report 162). Past the end of a radio edit only, it's
     * in the longer recording the words are timed for, where they are.
     */
    private fun heardFollowing(song: MusicMetadata): Following? =
        heardClock?.takeIf { heardSong?.let { sameSong(it, song) } == true && !pastWhatPlays(it) }?.let { Following(it, app = null, canSeek = false) }

    private var alongJob: Job? = null


    /** Told when the app playing the song shown starts playing it, e.g. after a pause, so listening along wakes. */
    private val appPlaysAgain = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Keeps the microphone listening along with the words: every little while it asks what's
     * playing nearby and how far into it, so a pause, a skip or the next song is followed. Only
     * while the words are on screen and Crosstune is in sight.
     */
    fun listenAlong() {
        if (alongJob?.isActive == true) return
        uiState = uiState.copy(listeningAlong = true)
        listeningAlong()
        // Being lined up by ear, the words aren't offered to put in time by hand meanwhile.
        uiState.lyricsFor?.let { uiState = uiState.copy(lyricsOffTake = timedForAnother(it)) }
    }

    /**
     * Whether Shazam hears what a music app plays, though it says where it is: to tell how far off the
     * words are ([leading]), or, timed for it, to learn Shazam's own gap to them.
     */
    private val lining get() = leading || appFollowing?.let { !it.video && it.clock.playing && learnsGap(it) } == true

    /**
     * Whether Shazam hears how far off the words are now, which the singing waits for; while it only
     * learns its own gap, which says nothing of where they're sung, both hear the same sound at once.
     */
    private val shazamLeads get() = leading && alongJob?.isActive == true

    /** Whether a music app plays a release the words aren't timed for, and how far off they are isn't known yet. */
    private val leading get() = appFollowing?.let { !it.video && it.clock.playing && needsLead(it) && appLeadMs == null } == true

    private val playerSpeed get() = appFollowing?.clock?.speed ?: 1f

    /**
     * Hears what plays, to keep the words in time: what a music app plays through its own sound first, as
     * does what an app with no song named plays, else the microphone; [quietly], never the microphone.
     */
    private suspend fun hearAlong(quietly: Boolean) =
        if (lining || playingNow.alongByPhone) listener.listenToPlaying(byMicrophone = !quietly) else listener.listen()

    private fun listeningAlong() = viewModelScope.launchKept({ alongJob = it }) {
        playingNow.byEarLetsGo()
        // One listen that named nothing before it rested, out of sight, isn't in a row with the ones now. Two said the
        // music stopped, and still do.
        if (emptyListens < 2) emptyListens = 0
        var quiet = 0
        var calibrationTries = 0
        var version: HeardVersion? = null
        while (isActive) {
            // A video's long intro isn't the song: what's heard there, before the song may have started, is no try.
            if (autoCalibrating && !songMayNotHaveStarted() && calibrationTries++ >= 5) {
                stopListeningAlong()
                return@launchKept
            }
            // Only to learn Shazam's gap, nobody asked to listen, so never with the microphone.
            val quietly = autoCalibrating && appFollowing?.let(::learnsGap) == true
            // Shazam measures against wall time, so its speed already includes the player's rate.
            // Keep that rate and stream clock before capture: the player can change or pause while Shazam answers.
            val capturedSpeed = playerSpeed
            val capturedClock = appFollowing?.clock
            // Radio lyrics already listen. Use that answer if it is still for the current queue claim.
            val radio = playingNow.confirmedRadioQueue()?.takeIf { followingRadioLyrics && playingNow.mayUseMicrophone() }
            val started = now()
            val heard = hearAlong(quietly)
            checkRadioQueueFromLyrics(radio, heard)
            val previous = version
            version = null
            when (heard) {
                is Heard.Song -> {
                    quiet = 0
                    version = heardAlong(heard, capturedSpeed, capturedClock, previous)
                    delay(heardSongPauseMs(started))
                }
                // Nothing heard, the music has most likely stopped, so the words stop where they are,
                // and the microphone rests, longer each time, until the app playing it plays again.
                Heard.Nothing -> {
                    heardNothingAlong()
                    val rest = quietPauseMs * (1L shl minOf(quiet, QUIET_PAUSE_DOUBLINGS))
                    quiet++
                    withTimeoutOrNull(rest) { appPlaysAgain.first() }
                }
                // What played a while ago is no use to keep in time with now, so it isn't sent later.
                is Heard.Unsent -> {
                    missedAlong()
                    delay(listenAlongPauseMs * 2)
                }
                is Heard.Failed -> {
                    // Without the microphone there's nothing to listen with; anything else, e.g. the
                    // network or Shazam being busy, is tried again in a while.
                    if (heard.error == AppError.MICROPHONE) {
                        stopListeningAlong()
                        if (!quietly) uiState = uiState.copy(error = AppError.MICROPHONE, canRetry = false)
                        return@launchKept
                    }
                    missedAlong()
                    delay(listenAlongPauseMs * 2)
                }
            }
        }
    }

    /** Pause after a song is heard while listening along: paced tightly while auto-calibrating. */
    private fun heardSongPauseMs(startedAtMs: Long): Long = if (autoCalibrating) {
        minOf(listenAlongPauseMs, (CALIBRATION_STEP_MS - (now() - startedAtMs)).coerceAtLeast(0L))
    } else {
        listenAlongPauseMs
    }

    /**
     * Nothing heard: the words stop where they are. Only a second listen in a row that names nothing says the song
     * stopped, as far as another version of it heard next goes ([emptyListens]).
     */
    private fun heardNothingAlong() {
        emptyListens = if (heardClock?.playing == true) 1 else emptyListens + 1
        heardClock?.takeIf { it.playing }?.let { clock ->
            putHeard(clock.copy(positionMs = clock.positionAt(now()), atMs = now(), playing = false), HeardBy.EMPTY_LISTEN)
            keepInTime()
        }
    }

    /**
     * A listen that heard nothing of the song, as it failed or couldn't be sent: what played meanwhile isn't known, so
     * after one that named nothing, it's as good as a second.
     */
    private fun missedAlong() {
        emptyListens++
    }

    private fun checkRadioQueueFromLyrics(radio: PlayingNow.QueueCheck?, heard: Heard) {
        if (radio?.isDueAt(now()) == true) playingNow.checkQueueHearing(radio, heard)
    }

    // A player can give the same song two titles separated by a dash. A hearing that uses
    // the second half for a take instead ("Song - Night Remix") needs the same check as "Song (Night Remix)".
    private fun sameHeardTake(song: MusicMetadata, shown: MusicMetadata): Boolean =
        sameSong(song, shown) && (song.title == shown.title || Takes.takesInTags(song.title) == Takes.takesInTags(shown.title))

    /**
     * The song heard: the one shown keeps in time with it; another one takes over the words, once
     * the one shown was heard playing, as the next song. A song picked to read stays.
     */
    private fun heardAlong(hearing: Heard.Song, playerSpeed: Float, capturedClock: PlaybackClock?, previous: HeardVersion?): HeardVersion? {
        TimingLog.note("fingerprint ${hearing.offsetMs} at ${hearing.startedAtMs} match ${hearing.matchId} received ${now()} speed ${hearing.speed} length ${hearing.metadata.lengthMs} app ${appFollowing?.clock} video ${appFollowing?.video} duration ${appFollowing?.durationMs} lead $appLeadMs guessed $guessedLeadMs")
        val song = hearing.metadata
        val shown = uiState.lyricsFor ?: return null
        dropContradictedLength(hearing, shown)
        // A longer take can add just a guest and still pass sameSong. Don't learn its place as a seek in the original.
        val same = sameHeardTake(song, shown)
        val guest = same && anotherGuestTake(song, shown)
        if (same && !guest) {
            emptyListens = 0
        } else {
            if (!mayChangeSong(shown)) return null
            heldFor(hearing, shown, guest)?.let { held ->
                return listenForVersion(held, hearing, previous, guest)
            }
        }
        followHearing(hearing, shown, playerSpeed, capturedClock, guest)
        return null
    }

    private fun listenForVersion(held: PlaybackClock, hearing: Heard.Song, previous: HeardVersion?, guest: Boolean): HeardVersion? {
        val at = now()
        val version = hearing.clock?.takeIf { abs(it.positionAt(at) - held.positionAt(at)) > SAME_RECORDING_MS }
            ?.let { HeardVersion(hearing, it, previous) }
        if (version != null && version.confirmed(guest)) {
            changeHeardSong(hearing)
            return null
        }
        // Stopped by a listen that named nothing, the old recording went on by a guess.
        putHeard(held, if (held !== heardClock) HeardBy.GUESS else heardBy)
        keepInTime()
        return version
    }

    private fun followHearing(hearing: Heard.Song, shown: MusicMetadata, playerSpeed: Float, capturedClock: PlaybackClock?, guest: Boolean) {
        val song = hearing.metadata
        noteHeardSpeed(shown, hearing, playerSpeed)
        appFollowing?.takeIf(::learnsGap)?.let { learnGap(it, shown, hearing, playerSpeed) }
        appFollowing?.let { learnPace(it, shown, hearing, playerSpeed) }
        val gap = if (sameHeardTake(song, shown)) gapOf(hearing) else 0L
        val heard = hearing.copy(offsetMs = hearing.offsetMs?.plus(gap))
        val kept = keepsHeardRecording(heard, hearing, shown, guest)
        if (!kept && followHeardSong(heard, hearing, song, shown, gap)) return
        learnLead(shown, hearing, heard, capturedClock)
        if (!kept) guessHeardLead(song, shown, heard)
        keepInTime()
    }

    /** Another name can take over only after this song was heard and its app no longer says it plays. */
    private fun mayChangeSong(shown: MusicMetadata): Boolean {
        if (followingRadioLyrics && uiState.playingUnnamed?.confirmedQueueSong != null) return false
        return heardSong?.let { sameSong(it, shown) } == true && appFollowing?.clock?.playing != true
    }

    /**
     * Where [shown] still plays, when [hearing] names another version of it, a remix or a live take, while [shown] should
     * still be playing. Wait for agreement before changing the words (Issues #1525 and #1574). A recording
     * that shares the singing can match well into the song. Taken as the next song, the words would load again and an
     * open menu close. [shown] should still be playing unless the version started once it was over ([stillPlays]), or two
     * listens in a row named nothing ([playingOn]). Without its length, nothing says it still plays, so the version takes
     * over, as before. One heard right where [shown] is is the same recording, which [keepsHeardRecording] keeps in time
     * with.
     */
    private fun heldFor(hearing: Heard.Song, shown: MusicMetadata, guest: Boolean): PlaybackClock? {
        val song = hearing.metadata
        val clock = playingOn() ?: return null
        if (!guest && !versionOf(song, shown)) return null
        if (!stillPlays(clock, startOf(hearing))) return null
        return clock.takeUnless { hearing.clock?.let { at -> sameRecordingThere(song, shown, at, clock) } == true }
    }

    /**
     * Where the song last heard is now, playing: where it was heard to be. Stopped by one listen that named nothing, it may
     * have played on through it, so it's put on from there by one listen at most. Paused after it, it didn't play on, and
     * putting it on by all that time would light lines before they're sung. Two such listens in a row say it stopped, as
     * does the music app stopping it.
     */
    private fun playingOn(): PlaybackClock? {
        val heard = heardClock ?: return null
        if (heard.playing) return heard
        if (heardBy != HeardBy.EMPTY_LISTEN || emptyListens > 1) return null
        val ranOn = heard.copy(playing = true).positionAt(heard.atMs + minOf(now() - heard.atMs, ONE_LISTEN_MS))
        return PlaybackClock(ranOn, now(), heard.speed)
    }

    /** When what [hearing] heard started playing, by where in it it was heard, or now, with no place heard. */
    private fun startOf(hearing: Heard.Song): Long = hearing.clock?.let { it.atMs - (it.positionMs / it.speed).toLong() } ?: now()

    /**
     * Whether the song shown still plays, for a version of it that [started] then. [clock], where it is, and a far hearing
     * not yet believed ([unconfirmed]), as after a seek, which may be right, are each a place it may be. One of them has to
     * be inside the longest length it was heard to have, and neither may say it was over, by any of those lengths, when
     * the version started. A place and a length are each a moment off, so a version that started a few seconds before an
     * end started once it was over.
     */
    private fun stillPlays(clock: PlaybackClock, started: Long): Boolean {
        val length = heardLengths.maxOfOrNull(HeardLength::lengthMs) ?: return false
        val places = listOfNotNull(clock, unconfirmed)
        return places.any { it.positionAt(now()) < length } && places.none { at -> heardLengths.any { at.positionAt(started) >= it.lengthMs - END_SLACK_MS } }
    }

    /**
     * Whether [song] is a version of [shown]: one name once what each adds after it goes, "Song (Night Remix)" for
     * "Song", by one of its artists. One of the same name by someone else may be another song, as one playing in the
     * room. A remix, though, can credit just the remixer. Two parts are two songs. Two recordings the music app tells
     * apart, as a single and its album take, aren't: the app says it went on to the other.
     */
    private fun versionOf(song: MusicMetadata, shown: MusicMetadata): Boolean {
        if (song.recordingId != null && shown.recordingId != null) return false
        if (partsOf(song.title) != partsOf(shown.title)) return false
        if (SongNames.releasesOfOneSong(song, shown)) return true
        val remix = Takes.Take.REMIX in Takes.takesInTags(song.title) || mixedBy(song)
        return remix && SongNames.same(SongNames.bareTitle(song.title), SongNames.bareTitle(shown.title))
    }

    /**
     * Whether [song]'s tag is a mix it names as its own artist's, "Song (DJ Moth Extended Mix)" by DJ Moth, which says it's
     * a remix without the word. "Song (Extended Mix)" by someone else says nothing of whose song it is.
     */
    private fun mixedBy(song: MusicMetadata): Boolean {
        val tags = SongNames.wordList(song.title).drop(SongNames.wordList(SongNames.bareTitle(song.title)).size)
        if (tags.lastOrNull() != MIX) return false
        val label = tags.dropLast(1)
        return SongNames.artistNames(song.artist).map(SongNames::wordList).any { name -> name.isNotEmpty() && name in label.windowed(name.size) }
    }

    private fun anotherGuestTake(song: MusicMetadata, shown: MusicMetadata): Boolean {
        if (song.title == shown.title) return false
        val length = song.lengthMs ?: return false
        if (heardLengths.isEmpty() || heardLengths.any { abs(length - it.lengthMs) <= ExactMatcher.SAME_LENGTH_MS }) return false
        return SongNames.withoutFeaturing(song.title) != song.title || SongNames.withoutFeaturing(shown.title) != shown.title
    }

    /**
     * The parts of a song that [title]'s tags name, by number, in any language: "2" in "Song (Part 2)", "Song (Parte 2)" or
     * "Song (パート２)". A year, as in "Song (2019 Remaster)", is no part. After "part" or "pt", any word names one, "two" in
     * "Song (Part Two)" or "ii" in "Song (Pt. II)". Only tags are read, so "Spare Part (Night Remix)" names none.
     */
    private fun partsOf(title: String): Set<String> {
        // Full-width digits, as Japanese titles write them, are the digits.
        val name = Normalizer.normalize(title, Normalizer.Form.NFKC)
        val tags = SongNames.wordList(name).drop(SongNames.wordList(SongNames.bareTitle(name)).size)
        // The size of a record names a version, as in "12 Inch Remix", never a part of the song.
        val numbers = tags.filterIndexed { index, word ->
            word.length < YEAR_DIGITS && word.all(Char::isDigit) && tags.getOrNull(index + 1) !in RECORD_UNITS
        }
        val named = tags.zipWithNext().filter { (word, _) -> word in PART_WORDS }.map { it.second }
        return (numbers + named).toSet()
    }

    private fun noteHeardSpeed(shown: MusicMetadata, hearing: Heard.Song, playerSpeed: Float) {
        if (hearing.clock != null) {
            heardAtMs = now()
            val pacedBefore = pace
            leadSpeeds += hearing.speed / playerSpeed
            if (pace != pacedBefore) showPoints(shown)
        }
    }

    private fun learnLead(shown: MusicMetadata, hearing: Heard.Song, heard: Heard.Song, capturedClock: PlaybackClock?) {
        appFollowing?.takeIf { needsLead(it, shownPoints) }?.let { app ->
            // A chorus heard as its repeat must pass the same check as the hearing it would replace.
            if (app.streamClock && unconfirmed != null) return
            heard.clock?.let { clock -> heardLead(app, clock, capturedClock) }?.let { lead ->
                appLeadMs = lead
                leadFromMs = app.clock.positionAt(now())
                leadMatch = hearing.matchId
                leadLengthMs = validLengthMs(hearing)
                rememberStreamLead(shown, app, lead)
                TimingLog.note("lead $lead from hearing at ${hearing.offsetMs}")
                keepLead(shown, app, lead)
                if (autoCalibrating) stopListeningAlong()
                // Where the song is now known, a doubt from music alone heard where the words are timed may go.
                doubtTiming(unheard)
            }
        }
    }

    /**
     * A stream can have been playing for hours when a song starts. Use its clock only to follow
     * movement from where the song was heard. That offset belongs to this play alone.
     */
    private fun heardLead(app: Following, clock: PlaybackClock, captured: PlaybackClock?): Long? =
        if (app.streamClock) streamOffset(app, clock, captured) else leadTiming.heard(app.clock, clock, extraIn(app))

    /** How far on [app]'s stream was when the song was where [clock] heard it. */
    private fun streamOffset(app: Following, clock: PlaybackClock, captured: PlaybackClock?): Long {
        // The stream's clock as the hearing began keeps a pause and resume while Shazam answered exact.
        val stream = captured?.takeIf { it.playing } ?: app.clock
        val at = if (stream.playing) clock.atMs else stream.atMs
        return stream.positionAt(at) - clock.positionAt(at)
    }

    /**
     * Heard by another name of the song right where the song shown is, well into it, it's the same
     * recording on another release, as Shazam sometimes names it, not the next song, which starts over.
     * Another song heard there is still another song, e.g. one the phone plays, the room's named first.
     */
    private fun keepsHeardRecording(heard: Heard.Song, hearing: Heard.Song, shown: MusicMetadata, guest: Boolean): Boolean {
        val clock = playingOn()
        val at = heard.clock
        if (at == null || clock == null || !sameRecordingThere(heard.metadata, shown, at, clock)) return false
        // Stopped by a listen that named nothing, it's put where it's heard.
        putHeard(steadied(heardClock, at))
        // The clock may follow this release now, so the song may be over once this release is. A take that adds a guest at
        // another length only starts the same: its length would let it pass as the song shown, and two hearings of it
        // further on move the words there.
        if (!guest) heardLengths = heardLengths + listOfNotNull(heardLengthOf(hearing))
        return true
    }

    private fun sameRecordingThere(song: MusicMetadata, shown: MusicMetadata, at: PlaybackClock, clock: PlaybackClock): Boolean {
        if (!clock.playing || heardSong?.let { sameSong(it, shown) } != true || !SongNames.releasesOfOneSong(song, shown)) return false
        return sameRecordingPlace(clock.positionAt(now()), at.positionAt(now()))
    }

    /** Whether this hearing needs no further clock update. */
    private fun followHeardSong(heard: Heard.Song, hearing: Heard.Song, song: MusicMetadata, shown: MusicMetadata, gap: Long): Boolean {
        if (!sameHeardTake(song, shown)) {
            changeHeardSong(heard)
            return true
        }
        if (heardSong?.let { sameSong(it, song) } != true) {
            heardSong = song
            hear(heard.clock, hearing.matchId, gap, setOfNotNull(heardLengthOf(hearing)))
            unconfirmed = null
        } else {
            // Heard with no place in it, it stays where it was, and goes on as a first hearing with no place does.
            heard.clock?.let { hear(steadied(heardClock, it), hearing.matchId, gap, heardLengths + listOfNotNull(heardLengthOf(hearing))) }
        }
        return false
    }

    private fun changeHeardSong(heard: Heard.Song) {
        heardSong = heard.metadata
        hear(heard.clock, heard.matchId, lengths = setOfNotNull(heardLengthOf(heard)))
        unconfirmed = null
        remember(heard)
        showLyricsFor(heard.metadata)
    }

    private fun guessHeardLead(song: MusicMetadata, shown: MusicMetadata, heard: Heard.Song) {
        // A part played again is heard as its other time, again and again, so where the song is steadies on
        // that: with nothing to go by yet, the first answer the video could have is taken as soon as it's heard.
        appFollowing?.takeIf { mayGuessLead(it) && guessedLeadMs == null && sameSong(song, shown) }?.let { guessLead(it, heard.clock) }
    }

    /** Whether the video playing may still be before its song: it isn't yet as far in as it's longer than the song. */
    private fun songMayNotHaveStarted(): Boolean {
        val app = appFollowing?.takeIf { it.video } ?: return false
        val extra = extraIn(app) ?: return false
        return app.clock.positionAt(now()) < extra
    }

    /** How much longer what [app] plays is than what the words are timed for, when both are known. */
    private fun extraIn(app: Following) = app.durationMs?.let { playing -> found?.lengthMs?.let { playing - it } }

    /**
     * Whether [app] plays the very release the words are timed for, as long, so where it is is where
     * they are: what's heard then tells how far Shazam's place is from theirs, once for the song.
     */
    private fun learnsGap(app: Following): Boolean {
        if (app.streamClock || appLeadMs != null || pendingGap != null) return false
        val words = wordsMs ?: return false
        return !app.video && app.durationMs != null && found?.timedFor(app.durationMs) == true && syncPoints.isEmpty() &&
            uiState.lyricsFor?.let { !gapStore.knows(it, words) } == true
    }

    /** How long the recording the words are timed for is, when they're timed and say. */
    private val wordsMs get() = wordsLength()?.takeIf { foundLines.isNotEmpty() }

    private fun wordsLength(): Long? = found?.lengthMs

    private fun learnGap(app: Following, shown: MusicMetadata, heard: Heard.Song, playerSpeed: Float) {
        if (abs(heard.speed / playerSpeed - 1f) >= MIN_SKEW) return
        val match = heard.matchId ?: return
        val words = wordsMs ?: return
        if (match != gapMatch) {
            gapMatch = match
            gapTiming = LeadTiming()
        }
        val gap = heard.clock?.let { gapTiming.heard(app.clock, it, -MAX_GAP_MS..MAX_GAP_MS) } ?: return
        when (val decision = GapArbitrator.decide(gap, singingShiftMs)) {
            is GapArbitration.Save -> {
                gapStore.save(shown, words, match, decision.gapMs)
                TimingLog.note("gap ${decision.gapMs} to match $match")
            }
            GapArbitration.Hold -> {
                pendingGap = PendingGap(words, match, gap)
                TimingLog.note("gap $gap to match $match held for singing")
            }
            is GapArbitration.PlayerLag -> TimingLog.note("gap $gap matches singing $singingShiftMs, player lag")
            GapArbitration.Discard -> TimingLog.note("gap $gap discarded against singing $singingShiftMs")
        }
        if (autoCalibrating) stopListeningAlong()
    }

    /** Adjusts the current play's clock via [leadTaken] for transient player lag without persisting to [LeadStore]. */
    private fun applyPlayerLag(app: Following, lagMs: Long): Following {
        appLeadMs = lagMs
        leadFromMs = app.clock.positionAt(now())
        val placed = inSong(app)
        uiState = uiState.copy(following = placed)
        return placed
    }

    /**
     * Records [shift] measured by singing against the raw player clock and arbitrates any held [pendingGap].
     * Returns the transient player lag and updated [Following] when [appLeadMs] changed, else null.
     */
    private fun arbitrateSingingShift(song: MusicMetadata, shift: Long): Pair<Long, Following>? {
        if (appLeadMs != null) return null
        singingShiftMs = shift
        val pending = pendingGap ?: return null
        pendingGap = null
        return when (val decision = GapArbitrator.decide(pending.gapMs, shift)) {
            is GapArbitration.Save -> {
                gapStore.save(song, pending.wordsMs, pending.match, decision.gapMs)
                TimingLog.note("gap ${decision.gapMs} to match ${pending.match} confirmed by singing $shift")
                null
            }
            is GapArbitration.PlayerLag -> {
                TimingLog.note("player lag ${decision.lagMs} confirmed by singing $shift")
                appFollowing?.let { decision.lagMs to applyPlayerLag(it, decision.lagMs) }
            }
            else -> {
                TimingLog.note("gap ${pending.gapMs} discarded by singing $shift")
                null
            }
        }
    }

    /**
     * How fast [app] plays [shown] against how its words are timed, by how much faster or slower than
     * the recording it matched Shazam [heard] it: words timed for a release play that much sooner or
     * later as it goes on. Words that say they're timed for one as long as this keep its pace.
     */
    private fun learnPace(app: Following, shown: MusicMetadata, heard: Heard.Song, playerSpeed: Float) {
        // Words found with no timing are timed by ear, by the clock of what plays: there's no release they're timed for to pace.
        if (heard.clock == null || !sameSong(heard.metadata, shown) || foundLines.isEmpty()) return
        if (found?.asLongAs(app.recordingDuration(shown)) == true) return
        val speed = heard.speed / playerSpeed
        val heardPace = if (abs(speed - 1) >= MIN_SKEW) 1.0 / speed else 1.0
        if (heardPace == wordsPace) return
        wordsPace = heardPace
        TimingLog.note("pace $heardPace from speed ${heard.speed} player speed $playerSpeed")
        syncStore.save(shown, foundLines, withGuess(syncPoints), heardPace, keptByHand, ownTimes)
        showPoints(shown)
    }

    /** How far the words are from Shazam's place in [heard], as learnt for the recording it matched. */
    private fun gapOf(heard: Heard.Song): Long = heard.matchId?.let { match -> wordsMs?.let { gapStore.load(it, match) } } ?: 0L

    /** The length [hearing] reports, when its own place in the matched recording isn't already past it. */
    private fun validLengthMs(hearing: Heard.Song): Long? =
        hearing.metadata.lengthMs?.takeIf { hearing.offsetMs == null || hearing.offsetMs < it }

    private fun heardLengthOf(hearing: Heard.Song): HeardLength? =
        validLengthMs(hearing)?.let { HeardLength(hearing.matchId, it) }

    /**
     * Drops any earlier length kept for [hearing]'s matched recording once [hearing] itself is heard at or past it:
     * Shazam's Apple Music link can name a shorter edit than the recording [Heard.Song.matchId] matched (Issue #722).
     */
    private fun dropContradictedLength(hearing: Heard.Song, shown: MusicMetadata) {
        val match = hearing.matchId ?: return
        val offset = hearing.offsetMs ?: return
        heardLengths = heardLengths.filterNotTo(mutableSetOf()) { it.matchId == match && it.lengthMs <= offset }
        val leadLength = leadLengthMs ?: return
        if (leadMatch != match || leadLength > offset) return
        leadLengthMs = null
        appFollowing?.let { app -> appLeadMs?.let { keepLead(shown, app, it) } }
    }

    /** Where the song is heard to be, by Shazam's place in the recording it matched, [match], moved by [gapMs]. */
    private fun hear(clock: PlaybackClock?, match: String? = null, gapMs: Long = 0L, lengths: Set<HeardLength> = emptySet()) {
        putHeard(clock)
        heardMatch = match
        heardGapMs = gapMs
        heardLengths = lengths
    }

    /** [heardClock] put at [clock], by what [by] says. */
    private fun putHeard(clock: PlaybackClock?, by: HeardBy = HeardBy.HEARING) {
        heardClock = clock
        heardBy = by
    }

    /**
     * Whether [clock], a place heard in what an app with no song named plays on the phone, is past the end of it, as the
     * app has it, and past the end of the words, or with none found yet to say it isn't. When the words don't say how
     * long their recording is, leave room for the last line to be sung and for an outro after its start as shown.
     */
    private fun pastWhatPlays(clock: PlaybackClock): Boolean {
        // A live stream says it's 0 long: that's no length to be past.
        val length = uiState.playingUnnamed.followingForHearing?.durationMs?.takeIf { playingNow.alongByPhone && it > 0 } ?: return false
        val wordsEnd = wordsMs ?: uiState.lyricLines.lastOrNull()?.takeIf { it.heard }?.let { it.timeMs + WORDS_OUTRO_MS }
        return clock.positionAt(now()) > maxOf(length, wordsEnd ?: length)
    }

    /**
     * Where the song was heard, moved by the gap now known for the recording Shazam matched, e.g.
     * once the words are found, or after they're put in time by hand.
     */
    private fun placeHeard() {
        val match = heardMatch ?: return
        val words = wordsMs ?: return
        val gap = gapStore.load(words, match) ?: 0L
        if (gap == heardGapMs) return
        // Moved, it's still what put it there, a guess too.
        putHeard(heardClock?.let { it.copy(positionMs = it.positionMs + gap - heardGapMs) }, heardBy)
        heardGapMs = gap
        unconfirmed = null
    }

    /**
     * A song heard along the way joins Recent, as one Crosstune listened for does: by its Apple Music
     * link when Shazam knows it, or else by its name, its cover found by its name when it came with none,
     * or only with the one its app shows, which is kept for a while only.
     */
    private fun remember(heard: Heard.Song) {
        val link = heard.appleMusicId?.let { (MusicLinks.parse("https://www.shazam.com/song/$it") as? LinkInput.Link)?.link }
            ?: MusicLinks.recognizedSong(heard.metadata).let { MusicLink(null, ItemType.TRACK, it.url, it.url) }
        uiState = uiState.copy(history = historyStore.add(HistoryEntry(link, heard.metadata)))
        // Named by an app that gave no cover on the web, it's found by its name, so Recent and its words show one.
        if (heard.metadata.artworkUrl?.startsWith("https://") == true) return
        viewModelScope.launch {
            val cover = withContext(systemDispatcher) { matcher.cover(heard.metadata, COVER_TIMEOUT_MS) } ?: return@launch
            val shown = uiState.lyricsFor?.takeIf { it == heard.metadata }
            uiState = uiState.copy(
                history = historyStore.update(link.url, heard.metadata.copy(artworkUrl = cover)),
                lyricsFor = shown?.copy(artworkUrl = cover) ?: uiState.lyricsFor
            )
        }
    }

    /**
     * Where the song is, from a new hearing of it. Each hearing is off by a moment, so one close to
     * where the words already are changes nothing; one far off, e.g. the chorus heard as its other
     * time, is only believed once a second hearing agrees, as a skip would. A song that had stopped
     * starts again from where it's heard, as does one last heard past the end of what plays, which
     * isn't followed there, so there's nothing to hold a hearing to (report 162).
     */
    private fun steadied(current: PlaybackClock?, heard: PlaybackClock): PlaybackClock {
        if (current == null || !holdsAgainst(current)) return heard.also { unconfirmed = null }
        val at = now()
        if (abs(heard.positionAt(at) - current.positionAt(at)) <= STEADY_MS) return current.also { unconfirmed = null }
        val earlier = unconfirmed
        if (earlier != null && abs(heard.positionAt(at) - earlier.positionAt(at)) <= STEADY_MS) return heard.also { unconfirmed = null }
        unconfirmed = heard
        return current
    }

    /** Whether [current] is a place to hold a far hearing against: it plays, as heard, not by guess, and not past what plays. */
    private fun holdsAgainst(current: PlaybackClock) = current.playing && heardBy != HeardBy.GUESS && !pastWhatPlays(current)

    /**
     * The words shown keep to where the song was heard, unless a music app playing it says, more
     * exactly. A video the app plays may open with more than the song, so how far it's ahead is
     * taken from where the song was just heard, and taken off.
     */
    private fun keepInTime() {
        val shown = uiState.lyricsFor ?: return
        uiState = uiState.copy(following = appFollowing.let { if (it != null) inSong(it) else heardFollowing(shown) }, lyricsOffTake = timedForAnother(shown))
        hearSinging()
    }

    /**
     * Lines the timed words up to the singing, once for the song and its words: what the phone plays
     * is heard a while at a time, through the song, and each line heard moves to where it's sung, as
     * putting it in time by hand would, which Reset undoes. Only while a music app on the phone plays
     * it, lined up otherwise, with nothing put in time by hand, and Crosstune in sight with the words.
     */
    private fun hearSinging() {
        hearVoice()
        if (waitingForStream) return
        val song = uiState.lyricsFor ?: return
        val lines = foundLines
        if (lines.isEmpty()) return hearUntimed(song)
        val hearing = singing ?: return
        if (!canHearSinging()) return
        // With the app's clock sure, the words are heard once for the song; unsure, once each time it's picked up.
        val putInTime = shouldPutInTime(song, lines)
        if (!putInTime && !needsReadingHearing(song, lines)) return
        viewModelScope.launchKept({
            singingJob = it
            readingOnlyJob = it.takeUnless { putInTime }
        }) {
            playingNow.byEarLetsGo()
            try {
                hearOn(hearing, song, lines, putInTime)
            } finally {
                // Given up on, or stopped, nothing says the words are wrong, so they're shown as timed.
                if (putInTime) doubtTiming(false)
            }
        }
    }

    private fun canHearSinging(): Boolean {
        if (singingJob?.isActive == true || singingTries >= SINGING_TRIES) return false
        if (shazamLeads || nextPaused) return false
        return playingLinedUp() && mayCalibrate()
    }

    private fun shouldPutInTime(song: MusicMetadata, lines: List<LyricLine>): Boolean {
        if (!clockSure) return !heardThisTime
        if ((uiState.lyricsSynced && !liningUp) || timedByHand) return false
        return handGap == null && !sungStore.heard(song, lines)
    }

    private fun needsReadingHearing(song: MusicMetadata, lines: List<LyricLine>): Boolean =
        lyricsLearning.hearingReadings(song, lines)?.plan?.hasUnheard() == true && !sungStore.scored(song, lines)

    /**
     * Hears [song], its words found with no timing, a while at a time as a music app on the phone plays
     * it, and times each line heard sung where it's sung; lines not heard stay untimed, never lit. What's
     * heard is kept, so the words are timed from the start next time, and heard on till the song's been
     * heard through [UNTIMED_HEARINGS] times. Only while Crosstune is in sight with the words.
     */
    private fun hearUntimed(song: MusicMetadata) {
        val sheet = found ?: return
        val words = sheet.words
        if (nextPaused || appFollowing == null) return
        // The player can tell us its length while the microphone is busy, or when we can't use it at all.
        val timing = timeSavedSinging(song, sheet)
        val hearing = singing ?: return
        if (!mayHearUntimed()) return
        val store = heardUntimed?.let(::HeardSongs)
        viewModelScope.launchKept({ singingJob = it }) {
            playingNow.byEarLetsGo()
            timing.join()
            // A few whiles in a row with nothing sung heard, it's let be till the app's clock starts or jumps.
            while (!heardEnough(song, sheet) && singingTries < SINGING_TRIES) {
                val heard = hearStretch(hearing, song, words) ?: return@launchKept
                // A calculation still running for the earlier stretches can no longer tell us where the lines go.
                stopTimingSinging()
                heardStretches = heardStretches + heard
                launchKept({ timingJob = it }) {
                    store?.save(song, words, heardStretches)
                    timeByEar(song, sheet)
                }.join()
                // Where the lines in this while were put, by their number, so the phone check and a report can tell; never the words.
                val timed = uiState.lyricLines.withIndex().filter { it.value.heard }
                val here = timed.filter { it.value.timeMs in heard.fromMs..heard.toMs }.joinToString(" ") { "${it.index}>${it.value.timeMs}" }
                TimingLog.note("by ear ${heard.fromMs} heard ${heard.words.size} words, ${timed.size} lines timed, here $here")
            }
        }
    }

    /** Whether the words found with no timing may be heard now: nothing else hears, and a music app on the phone plays them. */
    private fun mayHearUntimed(): Boolean {
        // A few whiles in a row with nothing sung heard, the hearing itself lets be.
        if (singingJob?.isActive == true || shazamLeads) return false
        return mayCalibrate() && appFollowing?.let { it.app != null && it.clock.playing } == true
    }

    /** The next while of [song] heard, in song time by the app's clock; null when nothing could be heard, or it can't be placed. */
    private suspend fun hearStretch(hearing: SingingHearing, song: MusicMetadata, words: String): HeardStretch? {
        val clock = untimedClock() ?: return null
        singingTries++
        val sung = hearOnce(hearing, uiState.lyrics.lines(), null) ?: return null
        // Moved, paused or gone on meanwhile, what was heard can't be placed; timed words found meanwhile go by their own timing.
        val playing = untimedClock() ?: return null
        val same = uiState.lyricsFor == song && found?.words == words && foundLines.isEmpty()
        if (!same || abs(playing.positionAt(now()) - clock.positionAt(now())) > STEADY_CLOCK_MS) return null
        if (sung.words.isNotEmpty()) singingTries = 0
        val from = clock.positionAt(sung.startedAtMs)
        val to = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val heard = sung.words.filter { it.atMs >= 0 }.map { it.text to clock.positionAt(sung.startedAtMs + it.atMs) }
        return HeardStretch(from, to, heard)
    }

    /** Untimed words are placed on the player's clock, except on a stream, where only the hearing locates the song. */
    private fun byEar(app: Following) = if (app.streamClock) leadTaken(app) else app

    private fun untimedClock(): PlaybackClock? {
        val app = appFollowing ?: return null
        return byEar(app).clock.takeIf { it.playing }
    }

    /**
     * Whether [song] has been heard through [UNTIMED_HEARINGS] times, about: hearing more would hardly
     * time more lines. A song too long for that to be kept, or with no length said anywhere, once as
     * much is heard as is kept: what's heard past it would be gone next time, and heard again.
     */
    private fun heardEnough(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found): Boolean {
        val kept = HeardSongs.MAX_STRETCHES * SingingListener.SECONDS * 1000L
        val wanted = untimedLengthMs(song, sheet)?.let { it * UNTIMED_HEARINGS } ?: kept
        return heardStretches.sumOf { it.toMs - it.fromMs } >= minOf(wanted, kept)
    }

    // Players can omit the length briefly when buffering. Keep their last positive answer for this play.
    private var playerLengthMs: Long? = null

    /** How long [song] is, where the app plays it, as the singing heard is timed by its clock: as the app says, or else the song or its words. */
    private fun untimedLengthMs(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found) = playerLengthMs ?: song.songDurationMs ?: sheet.lengthMs

    private fun stopTimingSinging() {
        timingJob?.cancel()
        timingJob = null
    }

    /** [song]'s words, found with no timing, timed by the singing heard in [heardStretches], once any line's been heard. */
    private fun timeSavedSinging(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found): Job {
        timingJob?.takeIf { it.isActive }?.let { return it }
        return viewModelScope.launchKept({ timingJob = it }) {
            // Shown from what was kept, what was heard before isn't loaded yet.
            if (heardStretches.isEmpty()) heardStretches = heardUntimed?.let { HeardSongs(it).load(song, sheet.words) }.orEmpty()
            timeByEar(song, sheet)
        }
    }

    private suspend fun timeByEar(song: MusicMetadata, sheet: LyricsFinder.Lyrics.Found) {
        val heard = heardStretches
        if (heard.isEmpty()) return
        val words = uiState.lyrics
        while (heard !== timedBy || timedWithPlayerLength != playerLengthMs) {
            // A lyric source or another recording can give the wrong length. Only the player says this one ended.
            val playerLength = playerLengthMs
            val length = untimedLengthMs(song, sheet) ?: heard.fold(0L) { end, stretch -> maxOf(end, stretch.toMs) }
            val lines = withContext(systemDispatcher) { SungTiming.timed(words.lines(), heard, length, playerLength != null) }
            // Timed words found meanwhile, or these written otherwise, as in their own script: this is out of date.
            if (uiState.lyrics.takeIf { foundLines.isEmpty() } != words) return
            // A duration reported during the calculation supersedes it before it reaches the screen or practice.
            if (playerLength != playerLengthMs) continue
            timedBy = heard
            timedHearing = HeardSongs.keyOf(song, sheet.words)
            timedWithPlayerLength = playerLength
            val before = uiState.lyricLines
            uiState = uiState.copy(lyricLines = lines, lyricsTimedByEar = lines.isNotEmpty())
            followAgain()
            uiState.repeating?.let { index ->
                if (repeatWindow(before, index) != repeatWindow(lines, index)) {
                    stopRepeating()
                    repeatLine(index)
                }
            }
            savedLineSync.time(song, before = before, heardFor = timedHearing)
        }
    }

    /**
     * No words found for [song]. Many songs in one, a medley or a whole concert, have no one song's words
     * to miss. Only a song someone sings has words to miss, so one the phone plays is heard first, while
     * Crosstune can hear it: rain, or a piece no store lists, has none. Taken for an instrumental
     * [likelyInstrumental] by its genre alone, a voice heard says it's sung after all. Not heard, as when
     * it plays elsewhere, it's reported as it always was.
     */
    private suspend fun noWordsFound(song: MusicMetadata, likelyInstrumental: Boolean) {
        if (SongNames.manySongs(song)) return
        // With reports turned off, a voice heard changes nothing, but for a song taken for an instrumental.
        if (!likelyInstrumental && autoReports.allowed == false) return
        // The app is asked, as no words may come back before following it has said it plays the song.
        val canHear = singing != null && mayCalibrate() && (shownPlayed || appPlays(song))
        // Noted, as a report of no words then says how it came to be one.
        TimingLog.note("no words, likely instrumental $likelyInstrumental, a voice ${if (canHear) "is listened for" else "can't be heard"}")
        if (canHear) {
            unsung = Unsung(song, likelyInstrumental)
            hearVoice()
        } else if (!likelyInstrumental) {
            reporting.problemFound(SongProblem.NO_LYRICS)
        }
    }

    /**
     * Whether a listen for a voice in [song] can start: the microphone's allowed, Crosstune is in sight and not naming a
     * song, and a music app on this phone plays it now. Asked of the apps, as the words come before the song's followed,
     * while what's followed is still the song before. A song heard from another device, or in an app Crosstune can't
     * see, can't be listened to.
     */
    private suspend fun listenCanStart(song: MusicMetadata): Boolean {
        if (singing == null || !mayCalibrate()) return false
        // Naming a song has the microphone, and out of sight, nothing's heard.
        if (shazamLeads || nextPaused) return false
        return appPlays(song)
    }

    /**
     * Whether a music app on this phone plays [song] now, as the apps say when asked: one that doesn't say in
     * [APP_ASKED_MS], or a song heard from another device, isn't.
     */
    private suspend fun appPlays(song: MusicMetadata): Boolean {
        val source = playback?.takeIf { it.hasAccess() } ?: return false
        val following = withTimeoutOrNull(APP_ASKED_MS) { source.follow(song).first() }
        return following?.let { it.app != null && it.clock.playing } == true
    }

    /**
     * [words] found for [song], [final] or still to be timed better, that LRCLIB's marks or its title say no one sings
     * (Issue #861): hidden while a voice is listened for, and kept hidden only as [hidesHeldWords] says. Where no listen can
     * start they show at once, and with nothing settled in the time a listen takes, they show then.
     */
    private suspend fun held(song: MusicMetadata, words: LyricsFinder.Lyrics.Found, final: Boolean) {
        val waiting = Unsung(song, likelyInstrumental = true, held = words, final = final)
        if (!listenCanStart(song)) {
            settle(waiting, Listen.NOT_STARTED)
            return
        }
        TimingLog.note("LRCLIB or the title says no one sings in it: a voice is listened for before its words show")
        uiState = uiState.copy(lyricsInstrumental = true)
        val listening = waiting.copy(heldUntilMs = SystemClock.elapsedRealtime() + HELD_MS)
        unsung = listening
        holdUntil(listening)
        hearVoice()
    }

    private fun holdUntil(waiting: Unsung) {
        val deadline = waiting.heldUntilMs ?: return
        heldJob?.cancel()
        viewModelScope.launchKept({ heldJob = it }) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            unsung?.takeIf { it.held === waiting.held }?.let {
                voiceJob?.cancel()
                settleLate(it, Listen.TIMED_OUT)
            }
        }
    }

    /** [heard]'s held words, by what the listen came to, [listen]: shown unless [hidesHeldWords] says. Whether they show. */
    private suspend fun settle(heard: Unsung, listen: Listen): Boolean {
        val words = heard.held ?: return false
        TimingLog.note("held words, the listen: $listen")
        if (hidesHeldWords(listen)) {
            unsung = heard
            uiState = uiState.copy(lyricsInstrumental = true)
            return false
        }
        unsung = null
        showWords(heard.song, words, heardSinging = listen == Listen.VOICE)
        return true
    }

    /** [settle], once the lookup's done: the words shown are timed better too, or said to be untimed. */
    private suspend fun settleLate(heard: Unsung, listen: Listen) {
        val words = heard.held ?: return
        if (!settle(heard, listen)) return
        if (!heard.final) retime(heard.song, words)
        reporting.reportUntimed()
    }

    /**
     * Hears the song with no words found for a voice, a while at a time, [VOICE_TRIES] whiles apart
     * through it, as the speech model misses one in four. Heard sung, it has words no one has, which is
     * a problem found; heard nothing sung all along, it has none to find. Only while the music app on the
     * phone plays it and Crosstune is in sight; a while heard as it stops is heard again once it plays.
     */
    private fun hearVoice() {
        val hearing = singing ?: return
        val waiting = unsung ?: return
        if (!mayHearVoice(waiting.song)) {
            // An active recheck for hidden words stops as soon as it cannot hear their song.
            if (waiting.tries == VOICE_TRIES) voiceJob?.cancel()
            return
        }
        if (voiceJob?.isActive == true) return
        viewModelScope.launchKept({ voiceJob = it }) { listenForVoice(hearing, waiting) }
    }

    /** [hearVoice]'s listen: [waiting] heard a while at a time till it's settled, or it can't be heard for now. */
    private suspend fun listenForVoice(hearing: SingingHearing, waiting: Unsung) {
        playingNow.byEarLetsGo()
        var heard = waiting
        while (heard.tries < VOICE_TRIES) {
            if (heard.tries > 0) delay(VOICE_PAUSE_MS)
            val (started, sung) = hearForVoice(hearing, heard) ?: return
            TimingLog.note("voice while ${heard.tries + 1}: ${if (sung == null) "nothing heard, model missing ${hearing.missesModel}, no sound ${hearing.heardNoSound}" else "sings ${sung.sings}"}")
            // Stopped: heard again once it plays, or, for held words, shown if it isn't in time.
            if (unsung !== heard || uiState.following?.clock?.playing != true) return
            voiceIn(hearing, sung, held = heard.held != null)?.let { return heardOut(heard, it) }
            heard = voiceWindowFinished(heard, started)
        }
        if (waiting.tries < VOICE_TRIES) heardOut(heard, Listen.NO_VOICE)
        if (heard.held != null) hearLater(hearing, heard)
    }

    /**
     * A while heard for a voice in [heard], and when it started. Without the speech model it can't tell an instrumental,
     * so it waits while the model downloads, the mic let go, then hears again; null when the song can't be heard by then,
     * as once it's paused, and it's heard again once it may be. Held words aren't kept hidden that long: they show, as for
     * any while not heard, and the model still comes for the next song.
     */
    private suspend fun hearForVoice(hearing: SingingHearing, heard: Unsung): Pair<Long, Sung?>? {
        val started = SystemClock.elapsedRealtime()
        val sung = hearing.hear(null, null)
        if (sung != null || !hearing.missesModel) return started to sung
        if (heard.held != null) {
            singingModel.fetchIfAllowed(hearing, offer = false)
            return started to null
        }
        if (!singingModel.fetched(singingModel.fetchIfAllowed(hearing, offer = false))) return started to null
        if (!mayHearVoice(heard.song)) return null
        return SystemClock.elapsedRealtime() to hearing.hear(null, null)
    }

    /** Count a completed window and give the next window the time the phone spent decoding this one. */
    private fun voiceWindowFinished(heard: Unsung, startedAtMs: Long): Unsung {
        val extra = (SystemClock.elapsedRealtime() - startedAtMs - VOICE_CAPTURE_MS).coerceAtLeast(0)
        val next = heard.copy(tries = heard.tries + 1, heldUntilMs = heard.heldUntilMs?.plus(extra))
        unsung = next
        if (next.heldUntilMs != heard.heldUntilMs && next.tries < VOICE_TRIES) holdUntil(next)
        return next
    }

    /** Hidden words can still belong to a song that starts singing later, e.g. after a long intro. */
    private suspend fun hearLater(hearing: SingingHearing, heard: Unsung) {
        while (true) {
            delay(VOICE_PAUSE_MS)
            if (unsung !== heard || !mayHearVoice(heard.song)) return
            val sung = withTimeoutOrNull(HELD_MS) { hearing.hear(null, null) }
            if (unsung !== heard || !mayHearVoice(heard.song)) return
            if (sung?.sings == true) return heardOut(heard, Listen.VOICE)
        }
    }

    /**
     * What a while heard, [sung], says of a voice in the song: null while it may still be music alone. Without the speech
     * model, or with no sound to hear, as from a phone turned all the way down, nothing can be heard, so it's as if it
     * couldn't be; for [held] words, so is any while heard with nothing in it, as only sound heard can say no one sings.
     */
    private fun voiceIn(hearing: SingingHearing, sung: Sung?, held: Boolean): Listen? = when {
        sung?.sings == true -> Listen.VOICE
        sung != null -> null
        held || hearing.missesModel || hearing.heardNoSound -> Listen.FAILED
        else -> null
    }

    /** The listen for a voice in [heard] came to [listen]: its held words settled, or its missing words a problem, as they always were. */
    private suspend fun heardOut(heard: Unsung, listen: Listen) {
        if (heard.held != null) {
            heldJob?.cancel()
            return settleLate(heard, listen)
        }
        unsung = null
        if (listen != Listen.NO_VOICE) voiceHeard(heard, sung = listen == Listen.VOICE)
    }

    /** Whether [song], with no words found, may be heard for a voice now: shown, played by a music app on the phone, Crosstune in sight. */
    private fun mayHearVoice(song: MusicMetadata): Boolean {
        if (shazamLeads || nextPaused) return false
        // An artwork lookup can finish while the same song's words stay open.
        if (!mayCalibrate() || uiState.lyricsFor?.copy(artworkUrl = song.artworkUrl) != song) return false
        return uiState.following?.let { it.app != null && it.clock.playing } == true
    }

    /** [heard] was heard sung, or [sung] false, couldn't be heard at all: its missing words are a problem, as they always were. */
    private fun voiceHeard(heard: Unsung, sung: Boolean) {
        if (sung && heard.likelyInstrumental) uiState = uiState.copy(lyricsInstrumental = false)
        if (sung || !heard.likelyInstrumental) reporting.problemFound(SongProblem.NO_LYRICS)
    }

    /** Hears the singing a while at a time, through the song, and puts the words where it's heard. */
    private suspend fun hearOn(hearing: SingingHearing, song: MusicMetadata, lines: List<LyricLine>, putInTime: Boolean) = coroutineScope {
        if (putInTime) pendingBeforePlay = syncStore.pending(song, lines)
        val pass = SingingPass(this, hearing, song, lines, putInTime)
        if (pass.run()) pass.finish()
    }

    /** Stateful loop for [hearOn], keeping pre-captured audio overlapped with the previous decode. */
    private inner class SingingPass(
        private val scope: CoroutineScope,
        private val hearing: SingingHearing,
        private val song: MusicMetadata,
        private val lines: List<LyricLine>,
        private val putInTime: Boolean,
    ) {
        private val readings = ReadingPass(scope, song, lines, putInTime)
        private val overlapping = hearing as? OverlappingSingingHearing
        private val lineTexts = lines.map { it.text }
        private var heardTo: Long? = null
        private var straightOn = false
        private var found = false
        private var earlier: Pair<Sung, PlaybackClock>? = null
        private var nextCapture: PreCapture? = null
        private var done = false

        suspend fun run(): Boolean {
            try {
                while (!done) {
                    val outcome = step() ?: return false
                    if (outcome) break
                }
            } finally {
                nextCapture?.job?.cancel()
            }
            return true
        }

        suspend fun finish() = readings.finished()

        /** Returns `true` when no more lines remain, `false` to continue, or `null` to abort without finishing readings. */
        private suspend fun step(): Boolean? {
            val shown = LyricsSync.adjust(lines, shownPoints, pace)
            val before = uiState.following ?: return null
            val pre = takeUsablePreCapture(nextCapture, shown, before.clock.speed, heardTo, straightOn, putInTime)
            if (pre == null) nextCapture = null
            val current = overlapping
            return if (current == null) stepSequential(before, shown) else stepOverlapping(current, pre, before, shown)
        }

        private suspend fun stepSequential(before: Following, shown: List<LyricLine>): Boolean? {
            delay(untilSung(shown, before.clock, heardTo, straightOn, putInTime) ?: return true)
            var activePlaying = uiState.following?.takeIf { playingLinedUp() } ?: return null
            var voiced = false
            singingTries++
            val early = if (putInTime) heardFirst(song, lines, activePlaying, shown, heardTo == null, { voiced = true }) { activePlaying = it } else null
            hearOnce(hearing, lineTexts, early) { sung -> recordSung(activePlaying, shown, voiced, sung)?.also { activePlaying = it.first }?.second } ?: return null
            return if (stillPlays(song, lines, activePlaying)) false else null
        }

        private suspend fun stepOverlapping(
            current: OverlappingSingingHearing,
            pre: Deferred<RecordedSinging?>?,
            before: Following,
            shown: List<LyricLine>,
        ): Boolean? {
            if (pre == null) delay(untilSung(shown, before.clock, heardTo, straightOn, putInTime) ?: return true)
            var voiced = false
            val (playing, recorded) = nextRecordedWindow(current, pre, song, lines, lineTexts, before, shown, heardTo, putInTime, { voiced = true }) {
                nextCapture = null
            } ?: return null
            var activePlaying = playing
            if (stillPlays(song, lines, activePlaying)) {
                val endPos = activePlaying.clock.positionAt(recorded.startedAtMs + SingingListener.SECONDS * 1_000L)
                nextCapture = scope.startPreCapture(current, song, lines, lineTexts, activePlaying, endPos, straightOn, found)
            }
            recorded.decode(singingLanguage(lineTexts)) { sung ->
                recordSung(activePlaying, shown, voiced, sung)?.also { activePlaying = it.first }?.second
            } ?: return null
            return if (stillPlays(song, lines, activePlaying)) false else null
        }

        private suspend fun recordSung(playing: Following, shown: List<LyricLine>, voiced: Boolean, sung: Sung): Pair<Following, ReadingWindow?>? =
            applyHeardWindow(song, lines, playing, shown, putInTime, earlier, found, voiced, heardTo == null, sung, readings)?.let {
                earlier = it.earlier
                straightOn = it.straightOn
                found = it.found
                heardTo = it.heardTo
                done = it.done
                it.playing to it.window
            }
    }

    private suspend fun nextRecordedWindow(
        hearing: OverlappingSingingHearing,
        pre: Deferred<RecordedSinging?>?,
        song: MusicMetadata,
        lines: List<LyricLine>,
        lineTexts: List<String>,
        before: Following,
        shown: List<LyricLine>,
        heardTo: Long?,
        putInTime: Boolean,
        voiced: () -> Unit,
        consumedPre: () -> Unit,
    ): Pair<Following, RecordedSinging>? {
        if (pre != null) {
            val playing = before.takeIf { playingLinedUp() } ?: return null
            val recorded = pre.await()
            consumedPre()
            if (recorded == null || !stillPlays(song, lines, playing)) return null
            singingTries++
            return playing to recorded
        }
        var playing = uiState.following?.takeIf { playingLinedUp() } ?: return null
        singingTries++
        val early = if (putInTime) heardFirst(song, lines, playing, shown, heardTo == null, voiced) { playing = it } else null
        val recorded = captureOnce(hearing, lineTexts, early) ?: return null
        return playing to recorded
    }

    private fun takeUsablePreCapture(
        pre: PreCapture?,
        shown: List<LyricLine>,
        speed: Float,
        heardTo: Long?,
        straightOn: Boolean,
        putInTime: Boolean,
    ): Deferred<RecordedSinging?>? {
        if (pre == null) return null
        val pos = pre.startedPosMs()
        if (pos != null && preCaptureCovers(shown, pos, speed, heardTo, straightOn, putInTime && clockSure)) return pre.job
        pre.job.cancel()
        return null
    }

    private fun CoroutineScope.startPreCapture(
        hearing: OverlappingSingingHearing,
        song: MusicMetadata,
        lines: List<LyricLine>,
        lineTexts: List<String>,
        playing: Following,
        endPosMs: Long,
        straightOn: Boolean,
        aligned: Boolean,
    ): PreCapture? {
        val latest = LyricsSync.adjust(lines, shownPoints, pace)
        val delayMs = preCaptureDelayMs(latest, endPosMs, playing.clock.speed, straightOn, aligned) ?: return null
        var startedAtPos: Long? = null
        val job = asyncKept({}) {
            delay(delayMs)
            val current = uiState.following?.takeIf { stillPlays(song, lines, playing) } ?: return@asyncKept null
            startedAtPos = current.clock.positionAt(now())
            captureOnce(hearing, lineTexts, first = null)
        }
        return PreCapture({ startedAtPos }, job)
    }

    private suspend fun applyHeardWindow(
        song: MusicMetadata,
        lines: List<LyricLine>,
        playing: Following,
        shown: List<LyricLine>,
        putInTime: Boolean,
        earlier: Pair<Sung, PlaybackClock>?,
        found: Boolean,
        voiced: Boolean,
        first: Boolean,
        sung: Sung,
        readings: ReadingPass,
    ): HeardWindowResult? {
        if (!stillPlays(song, lines, playing)) return null
        var current = playing
        var clock = current.clock
        // Nothing where the words are timed may mean they're far off. Hear the next while straight on.
        var (shift, corroborated) = heardShiftOf(earlier, sung, clock, shown, putInTime)
        // Worked out off the main thread: a seek or a change of speed meanwhile leaves what was heard behind.
        if (!stillPlays(song, lines, current)) return null
        if (putInTime && shift != null) {
            arbitrateSingingShift(song, shift)?.let { (lag, adjusted) ->
                current = adjusted
                clock = adjusted.clock
                shift -= lag
            }
        }
        val nowFound = if (putInTime) foundSinging(found, sung, clock, shown, shift, voiced) else found
        val end = sung.startedAtMs + SingingListener.SECONDS * 1000L
        val heardTo = clock.positionAt(end)
        val done = if (putInTime) placeHearing(song, lines, sung, clock, shown, shift, first, corroborated) else stopReadingPass(shift)
        return HeardWindowResult(current, sung to clock, shift == null, nowFound, heardTo, done, readings.window(sung, current, shown, shift, end))
    }

    private class PreCapture(
        val startedPosMs: () -> Long?,
        val job: Deferred<RecordedSinging?>,
    )

    private data class HeardWindowResult(
        val playing: Following,
        val earlier: Pair<Sung, PlaybackClock>,
        val straightOn: Boolean,
        val found: Boolean,
        val heardTo: Long,
        val done: Boolean,
        val window: ReadingWindow?,
    )

    private data class PendingGap(val wordsMs: Long, val match: String, val gapMs: Long)

    private suspend fun heardShiftOf(
        earlier: Pair<Sung, PlaybackClock>?, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, putInTime: Boolean
    ): Pair<Long?, Boolean> {
        SungAlignment.shiftMs(sung, clock::positionAt, shown)?.let { return it to false }
        if (!putInTime) return null to false
        val agreed = corroborated(earlier, sung, clock, shown)
        return agreed to (agreed != null)
    }

    /**
     * How far off the [shown] lines are by [sung] and the while heard [earlier], when it alone can't tell: only words
     * timed far off, as for another take, and only while nothing's kept for them yet. Never over timing kept from
     * before, nor lines put in time by hand, as two whiles that each heard little can't undo what's kept, and what
     * they agree on is kept for good. Worked out off the main thread, so asked again once it's back.
     */
    private suspend fun corroborated(earlier: Pair<Sung, PlaybackClock>?, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>): Long? {
        if (earlier == null || !mayKeepPending()) return null
        val (before, itsClock) = earlier
        return withContext(systemDispatcher) { SungAlignment.corroboratedMs(before, itsClock::positionAt, sung, clock::positionAt, shown) }
            ?.takeIf { abs(it) >= WORDS_OFF_MS && mayKeepPending() }
    }

    private fun stopReadingPass(shift: Long?): Boolean {
        if (shift != null) singingTries = 0
        return singingTries >= SINGING_TRIES
    }

    /** A slow decoder must not stop the next capture or lose the words heard in it. */
    private inner class ReadingPass(
        private val scope: CoroutineScope,
        private val song: MusicMetadata,
        private val lines: List<LyricLine>,
        private val putInTime: Boolean,
    ) {
        private var lastScored: LyricsLearning.HeardReadingSheet? = null
        private var scoring: Job? = null
        private var pending: ReadingBacklog? = null

        fun window(sung: Sung, playing: Following, shown: List<LyricLine>, shift: Long?, end: Long): ReadingWindow? {
            // Score the lines that fit after this window moves them. A far match may be a different chorus.
            val readingShift = shift?.takeIf { abs(it) < WORDS_OFF_MS } ?: return null
            val sheet = lyricsLearning.hearingReadings(song, lines) ?: return null
            val clock = playing.clock
            val points = if (putInTime) shownPoints else heardAt(sung, clock, shown, readingShift, shownPoints).second
            val window = sheet.plan.inWindow(adjustedLines(song, points), clock.positionAt(sung.startedAtMs), clock.positionAt(end)) ?: return null
            if (!bindReadingPlayback(sheet.song, playing)) return null
            return window.copy(delivery = ReadingDelivery { decode, release, later ->
                deliver(sheet, playing, window, decode, release, later)
            })
        }

        private fun deliver(
            sheet: LyricsLearning.HeardReadingSheet,
            playing: Following,
            window: ReadingWindow,
            decode: suspend (ReadingWindow) -> ReadingScores?,
            release: () -> Unit,
            later: suspend (ReadingWindow) -> ReadingScores?,
        ): ReadingOffer {
            // The recognizer hands the window back later. A new sheet can arrive before it offers the context.
            if (sheet !== lyricsLearning.currentSheet || !stillPlays(song, lines, playing) || !uiState.learning.reads) return ReadingOffer.DROPPED
            if (scoring?.isActive == true) {
                checkNotNull(pending).add(ReadingWork(window) { score(sheet, playing, it, later) })
                return ReadingOffer.QUEUED
            }
            // A canceled native call may still be coming out. Wait for it without holding another context.
            val reuse = readingScoreJob?.isCompleted != false
            val backlog = ReadingBacklog()
            val first = if (reuse) decode else later
            val lease = if (reuse) ReadingLease(release) else null
            val job = scope.launch(start = CoroutineStart.LAZY) {
                drain(ReadingWork(window) { score(sheet, playing, it, first) }, backlog, lease)
            }
            pending = backlog
            scoring = job
            readingScoreJob = job
            lease?.releaseWhenDone(job)
            job.start()
            return if (reuse) ReadingOffer.STARTED else ReadingOffer.QUEUED
        }

        private suspend fun drain(first: ReadingWork, backlog: ReadingBacklog, lease: ReadingLease?) {
            readingDecoder.withLock {
                try {
                    first.score(first.window)
                } finally {
                    lease?.close()
                }
                while (true) {
                    val work = backlog.next() ?: break
                    work.score(work.window)
                }
            }
        }

        private suspend fun score(
            sheet: LyricsLearning.HeardReadingSheet,
            playing: Following,
            window: ReadingWindow,
            decode: suspend (ReadingWindow) -> ReadingScores?,
        ) {
            if (sheet !== lyricsLearning.currentSheet || !stillPlays(song, lines, playing)) return
            val wanted = sheet.plan.stillNeeded(window) ?: return
            val scores = decode(wanted) ?: return
            if (!stillPlays(song, lines, playing) || !mayCalibrate() || sheet !== lyricsLearning.hearingReadings(song, lines)) return
            if (wordLines() != sheet.lines) return
            val heard = sheet.plan.heardCount
            lyricsLearning.keepHeardReadings(sheet, scores)
            if (sheet.plan.heardCount != heard) lastScored = sheet
        }

        suspend fun finished() {
            // A finished timing pass doesn't say the readings are done. The last batch can still be stopped.
            scoring?.join()
            val atEnd = clockSure && singingTries == 0
            val sheet = lastScored ?: return
            if (atEnd && !sheet.plan.hasUnheard() && sheet === lyricsLearning.hearingReadings(song, lines)) {
                sungStore.saveScores(song, lines)
            }
        }
    }

    private fun placeHearing(song: MusicMetadata, lines: List<LyricLine>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long?, first: Boolean, corroborated: Boolean): Boolean {
        if (shift == null) {
            TimingLog.note("sung nothing to place, clock sure $clockSure")
            return singingTries >= SINGING_TRIES
        }
        singingTries = 0
        TimingLog.note("sung $shift off, clock sure $clockSure, first $first")
        if (clockSure) placeForGood(song, lines, sung, clock, shown, shift, first)
        else placeThisTime(song, sung, clock, shown, shift, whole = true, corroborated)
        return false
    }

    /**
     * The first few seconds of a while, told as soon as they're heard: lines sung in them are put where
     * they're heard at once, not once the whole while is, as words timed far off are wrong all the while.
     * On the song's [first] while, no voice where the [shown] lines are timed doubts them instead: lines
     * timed into an intro aren't shown sung all the while it's heard. But the speech model sometimes
     * hears singing as music alone, depending on just where what it hears starts, so it's only doubted
     * when the seconds heard again a little later, as asked for, have none either. On any while, a voice
     * there lifts that doubt, as soon as it's heard, and is told [voiced].
     */
    private fun heardFirst(
        song: MusicMetadata,
        lines: List<LyricLine>,
        playing: Following,
        shown: List<LyricLine>,
        first: Boolean,
        voiced: () -> Unit,
        onLagApplied: (Following) -> Unit,
    ): suspend (Sung) -> Boolean {
        var quiet = 0
        val clock = playing.clock
        return heard@{ heard ->
            if (!stillPlays(song, lines, playing)) return@heard false
            val shift = SungAlignment.shiftMs(heard, clock::positionAt, shown)
            when {
                shift != null -> {
                    voiced()
                    val adjusted = arbitrateSingingShift(song, shift)
                    if (adjusted != null) {
                        onLagApplied(adjusted.second)
                        placeHeard(song, heard, adjusted.second.clock, shown, shift - adjusted.first)
                    } else {
                        placeHeard(song, heard, clock, shown, shift)
                    }
                    false
                }
                !noVoice(heard, clock, shown) -> {
                    voiced()
                    doubtTiming(false)
                    false
                }
                !first -> false
                // Music alone, heard once: heard again a little later before it's believed.
                ++quiet < QUIET_HEARINGS -> true
                else -> {
                    doubtTiming(true)
                    false
                }
            }
        }
    }

    /** The lines heard in [sung] put where they're sung, [shift] off as a whole, before the rest of the while is in. */
    private fun placeHeard(song: MusicMetadata, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long) {
        doubtTiming(false)
        if (!clockSure) placeThisTime(song, sung, clock, shown, shift, whole = false)
        else placeSung(song, SungAlignment.linesMs(sung, clock::positionAt, shown, shift.takeIf { abs(it) >= SINGING_NUDGE_MS } ?: 0L))
    }

    private suspend fun singingLanguage(lines: List<String>): String? = lyricsLanguage?.of(lines)?.substringBefore('-')

    /** What's heard sung, in the words' language, its [first] seconds told as they're heard; null when it can't be heard, as for want of the speech model, which is fetched in the background if allowed or offered by hand. */
    private suspend fun hearOnce(
        hearing: SingingHearing,
        lines: List<String>,
        first: (suspend (Sung) -> Boolean)?,
        readings: (suspend (Sung) -> ReadingWindow?)? = null,
    ): Sung? {
        val sung = hearing.hear(singingLanguage(lines), readings, first)
        if (sung == null && hearing.missesModel) singingModel.fetchIfAllowed(hearing, offer = true)
        return sung
    }

    private suspend fun captureOnce(
        hearing: OverlappingSingingHearing,
        lines: List<String>,
        first: (suspend (Sung) -> Boolean)?,
    ): RecordedSinging? {
        val captured = hearing.capture(singingLanguage(lines), first)
        if (captured == null && hearing.missesModel) singingModel.fetchIfAllowed(hearing, offer = true)
        return captured
    }

    /** Whether [song] still plays as it did by [before], with the same words. */
    private fun stillPlays(song: MusicMetadata, lines: List<LyricLine>, before: Following): Boolean {
        return uiState.lyricsFor == song && foundLines == lines && samePlayback(before, uiState.following)
    }

    /** A sheet can follow another app's clock, but doesn't take readings from a new session until reopened. */
    private fun bindReadingPlayback(song: MusicMetadata, playing: Following): Boolean {
        // A title match can still follow another take for timing. Its sound does not belong to this sheet.
        if (song.recordingId != null && song.recordingId != playing.recording) return false
        val source = playing.appPackage to playing.session
        val previous = readingPlayback
        if (previous != null) return previous == source
        readingPlayback = source
        return true
    }

    /**
     * Whether singing's been found where the words are, [found] before or now, [shift] off. Till it is,
     * no voice heard where they're timed doubts them, so no line's shown sung; a voice heard there, even
     * with too few of its words made out to place them, says they're not timed into an intro after all,
     * as the speech model sometimes hears a while of singing as music alone. So does one [voiced] in
     * the while's first seconds, though the whole while is heard as music alone. A while it made out
     * nothing in at all, not even music, says nothing either way, so it leaves them as they are.
     */
    private fun foundSinging(found: Boolean, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long?, voiced: Boolean): Boolean {
        if (found) return true
        if (sung.words.isNotEmpty()) doubtTiming(shift == null && !voiced && noVoice(sung, clock, shown))
        return shift != null
    }

    /** Whether no voice was heard in [sung] by when the first lines [shown] in it should have been sung. */
    private fun noVoice(sung: Sung, clock: PlaybackClock, shown: List<LyricLine>): Boolean {
        val voiceAt = sung.voiceAtMs?.let { clock.positionAt(sung.startedAtMs + it) } ?: return true
        val sungBy = shown.filter { it.text.isNotBlank() && it.timeMs >= clock.positionAt(sung.startedAtMs) }.getOrNull(SINGING_LINES - 1)?.timeMs
        return sungBy != null && voiceAt > sungBy
    }

    /**
     * The lines heard in [sung] put where they're sung for this time only, the app's [clock] unsure:
     * it may be off as much as the words. Words timed for another take drift further off as it goes,
     * so it's heard on through the song. Lines heard but none told where, the first is [shift] off.
     * Heard [WORDS_OFF_MS] off or more, it's the words that are off, not the clock, so what's heard
     * this time is kept, and they start where they're sung next time; still unsure, it isn't done.
     * That's a problem found too: a song is mostly picked up playing, the words opened after it started.
     * But in a music app, one while alone can be matched to the wrong lines, as a chorus heard seconds
     * from where it's sung, or a line the speech model hears over and over: words timed for another take
     * are off all through the song, so they're kept that far off only once a later while, [whole] or its
     * first seconds, is heard about as far off: the further off, the more they drift, as the take's pace
     * differs too. Till then they stay where they are, even after lines heard near. One found further off
     * than near lines are looked at moves them this time only: that's found only where by far the most
     * words heard agree, across the whole song, so it's likely right, but a chorus sung again may still be
     * timed differently there. A whole while found that far off is a problem only if the words stay
     * moved till they're left or Crosstune goes out of sight. Till another agrees, each is heard where
     * they're kept first: heard there, it puts them back, even if it fits where they're shown now too, as the next chorus may.
     */
    private fun placeThisTime(song: MusicMetadata, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long, whole: Boolean, corroborated: Boolean = false) {
        heardThisTime = true
        val kept = LyricsSync.adjust(foundLines, syncPoints, pace)
        // Moved far this time: heard where the words are kept, that move was wrong. The whole while's undone
        // again, as it's placed against the lines shown before its first seconds put them back.
        val keptShift = if (movedFar) SungAlignment.shiftMs(sung, clock::positionAt, kept) else null
        if (keptShift != null && abs(keptShift) < WORDS_OFF_MS) {
            if (whole) {
                movedFar = false
                clearPending(song)
            }
            reporting.clearFarReport()
            farOffMs = null
            heardPoints = heardAt(sung, clock, kept, keptShift, syncPoints).second
            showPoints(song)
            return
        }
        val (line, heard) = heardAt(sung, clock, shown, shift, shownPoints)
        // How far off the words as found are, by this while: the lines shown may be moved already.
        val offMs = shift + shown[line].timeMs - foundLines[line].timeMs
        val fromMs = clock.positionAt(sung.startedAtMs)
        val toMs = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val current = PendingShift(offMs, minOf(fromMs, toMs), maxOf(fromMs, toMs))
        // Found by two whiles together, a second while already agrees.
        val agrees = corroborated || farOffMs?.let { abs(it - offMs) < agreeingMs(offMs) } == true ||
            pendingAgrees(current, whole)
        when {
            keeps(shift, agrees) -> return keepFarOff(song, heard)
            abs(shift) >= WORDS_OFF_MS -> {
                // Remembered for the next while to agree with. Found by the far matcher alone, where by far the
                // most words heard agree, they're shown there this time; otherwise they stay where they are.
                if (whole) {
                    farOffMs = offMs
                    rememberPending(song, current)
                }
                if (abs(shift) <= SungAlignment.MAX_SHIFT_MS) return showWhereTimed()
                movedFar = true
                if (whole) reporting.reportFarIfLeftMoved(syncPoints)
            }
            // Near where they're shown, moved there this time by a while found far off: this one says so too,
            // even after its first seconds put them back for now, so the problem waits to be found again.
            whole -> heardNear(song, offMs)
        }
        heardPoints = heard
        showPoints(song)
    }

    /**
     * In a video as long as the recording the words are timed for, with nothing yet saying where they are, where they
     * stay is where they're timed: singing was heard, so they're shown sung there, not left dark till a second while
     * agrees with one heard far off (report 161).
     */
    private fun showWhereTimed() {
        if (shownPoints.isNotEmpty() || appFollowing?.video != true || mayHaveIntro()) return
        // Said so, not by a point where they're timed: one would stay in the points a second while far off adds to.
        sungWhereTimed = true
        followAgain()
    }

    /** What the app plays followed again as [inSong] has it now, as whether the lines are known to be in time changed. */
    private fun followAgain() {
        uiState = uiState.copy(following = appFollowing.let { if (it != null) inSong(it) else uiState.following })
    }

    private fun mayKeepPending() = syncPoints.isEmpty() && !keptByHand && !timedByHand

    private fun heardNear(song: MusicMetadata, offMs: Long) {
        if (!movedFar) clearPending(song)
        farOffMs = offMs.takeIf { movedFar }
        if (movedFar) reporting.reportFarIfLeftMoved(syncPoints)
    }

    private fun pendingAgrees(current: PendingShift, whole: Boolean): Boolean {
        if (!whole || !mayKeepPending()) return false
        val previous = pendingBeforePlay ?: return false
        return current.toMs > current.fromMs && previous.separateFrom(current) &&
            abs(previous.offsetMs - current.offsetMs) < agreeingMs(current.offsetMs)
    }

    private fun rememberPending(song: MusicMetadata, pending: PendingShift) {
        if (mayKeepPending()) {
            pendingBeforePlay = null
            syncStore.rememberPending(song, foundLines, pending)
        }
    }

    private fun clearPending(song: MusicMetadata) {
        pendingBeforePlay = null
        syncStore.clearPending(song)
    }

    /** The first line heard in [sung], [shift] off from the [lines] shown, and the points it puts them at, over [points]. Lines heard but none told where, the first is [shift] off. */
    private fun heardAt(sung: Sung, clock: PlaybackClock, lines: List<LyricLine>, shift: Long, points: List<SyncPoint>): Pair<Int, List<SyncPoint>> {
        val placed = SungAlignment.linesMs(sung, clock::positionAt, lines, shift).ifEmpty { mapOf(SungAlignment.firstSungFrom(lines, shift, clock.positionAt(sung.startedAtMs)) to null) }
        return placed.keys.first() to placed.entries.fold(points) { kept, (at, ms) -> LyricsSync.with(kept, SyncPoint(foundLines[at].timeMs, ms ?: (lines[at].timeMs + shift))) }
    }

    /**
     * Whether a while heard [shift] from the lines shown, and [agrees] with the last one heard far off, keeps
     * them there for good. Near them, only once they were moved there this time by a while found far off.
     * Far from them, in a video, whose words are often seconds off, timed for the release without its intro,
     * one while says so, unless they were put in time by hand, which one while alone never undoes, or the
     * video is as long as the recording they're timed for: it has no intro they lack, so one while far off is
     * more likely a chorus heard as another (reports 161 and 162), and it takes a second to agree.
     */
    private fun keeps(shift: Long, agrees: Boolean) =
        if (abs(shift) < WORDS_OFF_MS) movedFar && agrees else (mayHaveIntro() && !keptByHand) || agrees

    /**
     * Whether a video plays that isn't as long as the recording the words are timed for, or with no telling: a longer
     * one may have more before the song than it, a shorter one may cut some of it, so where the words are isn't sure.
     */
    private fun mayHaveIntro(): Boolean {
        val app = appFollowing?.takeIf { it.video } ?: return false
        return found?.asLongAs(app.durationMs) != true
    }

    /** The lines [heard] far off kept so, as two whiles agree they are: the words are off, not the clock. The first time, that's a problem found, as those heard off with the clock sure are. */
    private fun keepFarOff(song: MusicMetadata, heard: List<SyncPoint>) {
        val first = syncPoints.isEmpty()
        farOffMs = null
        setSync(song, heard)
        if (first) reporting.problemFound(SongProblem.SUNG_OFF)
    }

    /**
     * How far apart two whiles may say words [offMs] off are and still agree: words timed for another take
     * drift further off through the song, the further off they are, as its pace differs too.
     */
    private fun agreeingMs(offMs: Long) = maxOf(SUNG_OFF_MS, abs(offMs) / WORDS_OFF_DRIFT)

    /**
     * The lines heard in [sung] put where they're sung for good, the app's [clock] sure; the [first]
     * heard far off is a problem found. Keep the timing once there's no more singing to hear.
     */
    private fun placeForGood(song: MusicMetadata, lines: List<LyricLine>, sung: Sung, clock: PlaybackClock, shown: List<LyricLine>, shift: Long, first: Boolean) {
        val wholeMs = shift.takeIf { abs(it) >= SINGING_NUDGE_MS } ?: 0L
        placeSung(song, SungAlignment.linesMs(sung, clock::positionAt, shown, wholeMs))
        if (first && abs(shift) >= SUNG_OFF_MS) reporting.problemFound(SongProblem.SUNG_OFF)
        val end = clock.positionAt(sung.startedAtMs + SingingListener.SECONDS * 1000L)
        val done = untilSung(LyricsSync.adjust(lines, shownPoints, pace), clock, end) == null
        liningUp = !done
        if (done) sungStore.save(song, lines)
    }

    /**
     * Each line of the words [placed] where it was heard sung, by its index, as putting it in time by
     * hand would: the lines between stretch to fit, and those past the last go on at the pace they set.
     */
    private fun placeSung(song: MusicMetadata, placed: Map<Int, Long>) {
        val shown = LyricsSync.adjust(foundLines, syncPoints, pace)
        if (placed.none { (line, ms) -> ms != shown[line].timeMs }) return
        setSync(song, placed.entries.fold(syncPoints) { kept, (line, ms) -> LyricsSync.with(kept, SyncPoint(foundLines[line].timeMs, ms)) })
    }

    /** The lines put in time: where they were heard this time, with the app's clock unsure, or else as kept. */
    private val shownPoints get() = heardPoints.ifEmpty { syncPoints }

    private fun showPoints(song: MusicMetadata) {
        uiState = uiState.copy(lyricLines = linesFrom(song, shownPoints))
    }

    /**
     * The lines found, put in time by [points] and at the words' pace, as they show. Words found with no
     * timing have no lines found: those shown were timed by ear, by the clock of what plays at the speed
     * it plays, so no point or pace moves them, and they stay as they are.
     */
    private fun linesFrom(song: MusicMetadata, points: List<SyncPoint>) = if (foundLines.isEmpty()) uiState.lyricLines else shown(adjustedLines(song, points))

    /** Only lines heard, or put in time by hand, can bring a longer take's ending into this recording. */
    private fun adjustedLines(song: MusicMetadata, points: List<SyncPoint>): List<LyricLine> {
        val duration = if (keptByHand) null else appFollowing?.recordingDuration(song) ?: song.songDurationMs
        return LyricsSync.adjust(foundLines, points, pace, duration, found?.lengthMs)
    }

    /**
     * Forgets where lines were heard this time, as the app's clock is sure now, or it stopped. Not that singing was
     * heard where they're timed in a video as long as their recording: that's so wherever it's played from.
     */
    private fun forgetHeard() {
        val song = uiState.lyricsFor ?: return
        if (heardPoints.isEmpty()) return
        heardPoints = emptyList()
        movedFar = false
        reporting.clearFarReport()
        showPoints(song)
    }

    /**
     * Whether the app's [clock] plays on from where it was, or jumped: picked up, moved, or played
     * again after a pause from somewhere else. Said fresh as the song starts, it's sure; jumped
     * otherwise, it may be behind, so the singing is heard again.
     */
    private fun noteClock(clock: PlaybackClock) {
        val at = now()
        val last = lastAppClock
        lastAppClock = clock
        val starts = clock.playing && clock.positionMs <= SURE_START_MS && at - clock.atMs <= SURE_START_MS
        if (starts) {
            // Each time it's played again, the singing may be heard a few more times.
            if (!clockSure || heardPoints.isNotEmpty()) {
                heardThisTime = false
                farOffMs = null
                singingTries = 0
            }
            clockSure = true
            // The play that ended may have left the words moved far by a while alone.
            reporting.reportFarIfStillMoved(movedFar, syncPoints)
            forgetHeard()
        } else if (last == null || abs(clock.positionAt(at) - last.positionAt(at)) > SAME_CLOCK_MS) {
            clockSure = false
            heardThisTime = false
            farOffMs = null
            singingTries = 0
            pendingGap = null
            singingShiftMs = null
        }
    }

    /**
     * Whether a music app on the phone plays the song, lined up with its words, or a video well into
     * its song with no hearing it could have, as every answer may be a part played again: the singing
     * is what's left to line it up by.
     */
    private fun playingLinedUp() = uiState.following?.let { it.app != null && it.clock.playing && (it.timingKnown || unheard || !songMayNotHaveStarted()) } == true

    /**
     * Whether to [doubt] where the words are timed, with no singing heard there, so no line's shown sung till it's found.
     * Not once Shazam has placed the song in what the app plays, in a recording as long as the one the words are timed
     * for: then they're in time, and the speech model sometimes hears singing as music alone (Issue #689).
     */
    private fun doubtTiming(doubt: Boolean) {
        val doubted = doubt && !placedByShazam()
        if (unheard == doubted) return
        unheard = doubted
        followAgain()
    }

    /** Whether Shazam put where the song is in what the app plays this time, in a recording as long as the one the words are timed for. */
    private fun placedByShazam() = wordsMs != null && found?.asLongAs(leadLengthMs) == true

    /** [untilSung] from where [clock] has the song now. */
    private fun untilSung(lines: List<LyricLine>, clock: PlaybackClock, after: Long?, straightOn: Boolean = false, putInTime: Boolean = true): Long? =
        untilSung(lines, clock.positionAt(now()), clock.speed, after, straightOn, putInTime && clockSure)

    /**
     * Whether what [app] plays may be ahead of, or behind, where the words are timed: a video, which
     * may open with more than the song, or a release not as long as the one they're timed for.
     */
    private fun needsLead(app: Following) = app.streamClock || app.video || found?.timedFor(app.durationMs) == false

    /** Corrections are in song time. Even corrected words need a hearing to place them in a stream. */
    private fun needsLead(app: Following, points: List<SyncPoint>) = app.streamClock || points.isEmpty() && needsLead(app)

    private val waitingStream get() = appFollowing?.takeIf { it.streamClock && appLeadMs == null }

    private val waitingForStream get() = waitingStream != null

    /**
     * Whether [song]'s lines are timed for a recording not as long as the one playing (the app's own, for a video), so likely off, and
     * not put right yet. Not while Shazam lines them up, a music app's release or a video by itself: once it's done without a lead
     * it trusts, as a video lined up by a guess from one hearing is, they are, and putting them in time by hand is offered then.
     */
    private fun timedForAnother(song: MusicMetadata) =
        foundLines.isNotEmpty() && syncPoints.isEmpty() && handGap == null && appLeadMs == null && found?.timedFor(song.songDurationMs ?: appFollowing?.recordingDuration(song)) == false &&
            !((lining || autoCalibrating) && alongJob?.isActive == true) && liningCutShort != song.identity

    /** Whether how far [app]'s video is ahead may still be guessed: not lined up yet, by hearings or the singing, and well into its song. */
    private fun mayGuessLead(app: Following) = app.video && appLeadMs == null && shownPoints.isEmpty() && !songMayNotHaveStarted()

    /** Takes how far [app]'s video is ahead of [song] from its last hearing, when that's a lead a video could have. */
    private fun guessLead(app: Following, song: MusicMetadata) = guessLead(app, recentHearing(song))

    private fun recentHearing(song: MusicMetadata) = heardClock?.takeIf { isHeard(song) && now() - heardAtMs <= HEARD_LATELY_MS }

    private fun guessLead(app: Following, heard: PlaybackClock?) {
        val at = heard?.takeIf { it.playing && app.clock.playing } ?: return
        val from = app.clock.positionAt(at.atMs)
        (from - at.positionMs).takeIf { it in LeadTiming.possible(extraIn(app)) }?.let { lead ->
            guessedLeadMs = lead
            leadFromMs = from
            TimingLog.note("lead guessed $lead")
        }
    }

    /**
     * Where the song is in what [app] plays: its place less how far it was heard to be ahead of the
     * words. A video not yet heard, so not lined up, gives way to where the song was heard, if it was;
     * while it's being lined up, it goes by the last hearing. With no singing heard where the words
     * are timed, and none found yet, no line's shown sung.
     */
    private fun inSong(app: Following): Following {
        if (!app.timingKnown) return app
        if (uiState.lyricsTimedByEar) return byEar(app)
        val placed = leadTaken(app)
        // A stream or video can have a real player position before we know the song's place in it.
        return if (unheard || !placed.timingKnown) placed.copy(timingKnown = false, reportedPositionMs = app.clock.positionMs) else placed
    }

    /** [app]'s place less how far it was heard to be ahead of the words, as [inSong] has it. */
    private fun leadTaken(app: Following): Following {
        if (appLeadMs == null) {
            if (app.streamClock) return app.copy(timingKnown = false)
            if (!app.video) return app
        }
        val known = shownPoints.isNotEmpty() || sungWhereTimed
        val lead = leadNow ?: return if (calibrationAttempted || known) app.copy(timingKnown = known)
            else uiState.lyricsFor?.let(::heardFollowing) ?: app.copy(timingKnown = false)
        val speed = leadSpeed
        val position = leadFromMs - lead + ((app.clock.positionMs - leadFromMs) * speed).toLong()
        return app.copy(clock = app.clock.copy(positionMs = position, speed = app.clock.speed * speed), reportedPositionMs = app.clock.positionMs)
    }

    /** [positionMs] in the song, where the app playing it has it: later, in a video ahead of it. */
    private fun inApp(positionMs: Long): Long {
        val lead = leadNow?.takeIf { appFollowing != null } ?: return positionMs
        return leadFromMs + ((positionMs - leadFromMs + lead) / leadSpeed).toLong()
    }

    /** How fast the video goes by the song, as most hearings of it say, once enough have: one's speed is well off at times, so it's their middle one. */
    private val leadSpeed: Float
        get() {
            if (leadSpeeds.size < LEAD_SPEED_HEARINGS) return 1f
            return leadSpeeds.sorted()[leadSpeeds.size / 2].takeIf { it in LEAD_SPEEDS } ?: 1f
        }

    /** Whether [leadTaken] takes the speed off [appFollowing]'s clock, which it does once it has a lead and enough hearings to tell the speed. */
    private val leadSpeedTaken: Boolean
        get() = leadNow != null && leadSpeed != 1f && appFollowing?.let { it.video || appLeadMs != null } == true

    /** How far the video is ahead: as lined up, or else as last heard. */
    private val leadNow get() = appLeadMs ?: guessedLeadMs

    fun stopListeningAlong() {
        autoCalibrating = false
        pauseListeningAlong()
        // Not lined up by ear after all, the words may be put in time by hand.
        uiState = uiState.copy(listeningAlong = false, lyricsOffTake = uiState.lyricsFor?.let(::timedForAnother) == true)
        // Shazam done with the phone's sound, the singing in it is heard.
        hearSinging()
    }

    /** Crosstune went out of sight: the microphone stops, and starts again when it's back. */
    fun pauseListeningAlong() {
        alongJob?.cancel()
        alongJob = null
    }

    fun resumeListeningAlong() {
        if (uiState.listeningAlong) listenAlong()
    }

    /**
     * Follows [song] as it plays, for its timed words: in the music app playing it, or else from
     * where Crosstune heard it, which can't tell a pause or a skip but is close while it plays on.
     * Words that aren't timed still follow the app, to play and pause it from them.
     */
    private fun follow(song: MusicMetadata) {
        stopFollowing()
        gapTiming = LeadTiming()
        gapMatch = null
        placeHeard()
        uiState = uiState.copy(following = heardFollowing(song))
        val source = playback?.takeIf { it.hasAccess() } ?: return
        viewModelScope.launchKept({ followJob = it }) {
            source.follow(song).collect { playing -> handleFollowing(song, playing) }
        }
    }

    /** Where the song stopped, once the player has left it. */
    private fun stoppedClock(): PlaybackClock? {
        if (waitingForStream) return null
        val last = appFollowing ?: return null
        // While waiting for a title, a jump to zero holds the song's last position. Leaving
        // the song confirms that stop. A zero with unknown timing is still waiting for a position.
        if (!last.timingKnown && last.clock.positionMs == 0L) return null
        val placed = inSong(last.copy(timingKnown = true))
        if (!placed.canSyncLine) return null
        val at = now()
        return PlaybackClock(placed.clock.positionAt(at), at, playing = false)
    }

    private fun handleFollowing(song: MusicMetadata, playing: Following?) {
        if (playing?.clock?.playing == true && appFollowing?.clock?.playing != true) appPlaysAgain.tryEmit(Unit)
        // The app stopped it, was closed or went on to another song: the words stop where it left
        // them, rather than run on from where the song was heard before, until it's heard again.
        val left = if (playing == null) stoppedClock() else null
        if (left != null && heardSong?.let { sameSong(it, song) } == true) hear(left)
        stopInterruptedReadings(appFollowing, playing)
        recordFollowing(song, playing)
        loadSavedLead(song, playing)
        // Heard before the app said where it is, or before the song could have started, the answer goes by now.
        if (playing?.let(::mayGuessLead) == true && guessedLeadMs == null) guessLead(playing, song)
        calibrateIfNeeded(playing)
        // What the app plays tells whether the words are timed for it.
        uiState = uiState.copy(following = if (playing != null) inSong(playing) else heardFollowing(song) ?: left?.let { Following(it, app = null, canSeek = false) }, lyricsOffTake = timedForAnother(song), lyricLines = if (shownPoints.isEmpty()) uiState.lyricLines else linesFrom(song, shownPoints))
        hearSinging()
    }

    private fun recordFollowing(song: MusicMetadata, playing: Following?) {
        appFollowing = playing
        playing?.app?.let { playedIn = it }
        playing?.let {
            playedPackage = it.appPackage
            playedSpeed = it.clock.speed
        }
        // Gone on to another video of the song, or to another app, it's heard and lined up again, as a new play
        // would be: how far the last one was ahead, where the song was heard in it and where its lines were heard
        // sung, by its clock, say nothing of this one.
        val wasUnnamed = leadPlay?.recording == null
        if (playing?.let(::playsAnother) == true) switchedPlay()
        playing?.recordingDuration(song)?.takeIf { it > 0 }?.let { playerLengthMs = it }
        // A video can first name itself after we finished listening or correcting by hand. A switch above clears the previous lead.
        if (wasUnnamed && playing?.recording != null && needsLead(playing)) {
            handGap = handGap?.let { hand -> hand.copy(leads = hand.leads.map { if (it.here) it.copy(app = playing) else it }) }
            appLeadMs?.let { keepLead(song, playing, it) }
        }
        playing?.clock?.let(::noteClock)
        // Listening by itself only lines up what the app plays: once it plays this no more, there's
        // nothing for it, and the microphone would hear the room, as between two songs.
        if (playing == null && autoCalibrating) {
            liningCutShort = song.identity
            calibrationAttempted = false
            stopListeningAlong()
        }
    }

    private fun loadSavedLead(song: MusicMetadata, playing: Following?) {
        if (playing == null || appLeadMs != null) return
        // Recognition may already have placed this song before its words opened.
        if (playing.streamClock) {
            val lead = recentHearing(song)?.let { streamOffset(playing, it, null) } ?: streamLeadFor(song, playing) ?: return
            appLeadMs = lead
            leadFromMs = playing.clock.positionAt(now())
            leadMatch = heardMatch
            rememberStreamLead(song, playing, lead)
            return
        }
        if (!needsLead(playing) || !keptFor(song, playing)) return
        // Kept for words timed otherwise, or kept wrongly, as a false answer once was, it can't be how far this one's ahead.
        leadStore.load(song)?.takeIf { it in LeadTiming.possible(extraIn(playing)) }?.let { lead ->
            appLeadMs = lead
            leadLengthMs = leadStore.placedInMs(song)
            leadFromMs = playing.clock.positionAt(now())
            if (playing.video) savedLineSync.videoLead(song, playing.appPackage, lead)
        }
    }

    private fun calibrateIfNeeded(playing: Following?) {
        if (playing == null || !playing.clock.playing || calibrationAttempted) return
        // Playing the release the words are timed for, it's heard too, once, to put them right on any other.
        val lines = appLeadMs == null && needsLead(playing, syncPoints)
        if ((lines || learnsGap(playing)) && mayCalibrate()) {
            calibrationAttempted = true
            liningCutShort = null
            if (!uiState.listeningAlong) autoCalibrating = true
            listenAlong()
        }
    }

    /** Stop a window waiting to hear or score an old position. Its silence scores belong to the sheet, not the clock. */
    private fun stopInterruptedReadings(previous: Following?, current: Following?) {
        if (lyricsLearning.currentSheet == null || foundLines.isEmpty()) return
        val before = previous?.takeIf { it.clock.playing } ?: return
        if (samePlayback(before, current)) return
        singingJob?.cancel()
        singingJob = null
    }

    private fun samePlayback(before: Following, current: Following?): Boolean {
        if (current == null) return false
        val at = now()
        return before.session == current.session && before.appPackage == current.appPackage && before.recording == current.recording &&
            current.clock.playing && current.clock.speed == before.clock.speed &&
            abs(current.clock.positionAt(at) - before.clock.positionAt(at)) <= STEADY_CLOCK_MS
    }

    /**
     * Once the song shown was playing, the next song a music app plays takes over its words: when the
     * app goes on to it, or it's skipped to, or another app plays it instead. When the app goes on to
     * what names no song, e.g. an ad or a video by its title alone, and stays there [NAMELESS_NEXT_MS],
     * the words close to the player on it, see [leaveWordsFor]. Until one of these, e.g. for a song
     * picked to read while another plays, the words stay. Not while Crosstune is out of sight, with no
     * words floating; back in sight, it catches up.
     */
    private fun watchNext(song: MusicMetadata) {
        nextJob?.cancel()
        nextJob = null
        val source = playback?.takeIf { it.hasAccess() && !nextPaused } ?: return
        val queue = if (followingRadioLyrics) snapshotFlow { uiState.playingUnnamed?.confirmedQueueSong } else flowOf(null)
        viewModelScope.launchKept({ nextJob = it }) {
            // The app the song shown plays in, as seen here: following it for its words may not have started yet, as it
            // waits for them to be found.
            var playedIn = playedPackage
            combine(source.follow(song), source.nowPlayingUpdates(), source.unnamedUpdates(), queue, ::Next).collectLatest { next ->
                val app = next.app
                app?.appPackage?.let { playedIn = it }
                if (app?.clock?.playing == true) shownPlayed = true
                // Practice moves the music app from song to song, which the words stay out of.
                if (uiState.practice != null) return@collectLatest
                val skips = (app?.canSkipNext == true) to (app?.canSkipPrevious == true)
                if (skips != (uiState.canSkipNext to uiState.canSkipPrevious)) uiState = uiState.copy(canSkipNext = skips.first, canSkipPrevious = skips.second)
                // An app still on the song shown, by another name, e.g. "Song - Remastered", or paused there, plays no other.
                if (app != null) {
                    showLyricsPlaybackCover(song, app, next.playing)
                    return@collectLatest
                }
                if (!shownPlayed) return@collectLatest
                // Gone on to what names no song, e.g. a video by its title alone, the app plays the song shown no more. Both
                // packages are of sessions seen playing, so the app is installed and is the same one only by its package. A
                // station whose queue the words follow is no app's song, so there's none to go on from; nor is there while
                // what names no song plays, as a named one would play first. What says nothing at all is a gap, not a thing played.
                // Floating over the app, the words are all there is to see of Crosstune: they stay until the next song.
                val nameless = next.unnamed?.takeIf { !wordsFloat && it.app == playedIn && !it.name.isNullOrBlank() }
                    ?: return@collectLatest showNextLyrics(song, next.playing, next.queued)
                waitToLeaveWordsFor(nameless, song)
            }
        }
    }

    /** The picture can finish saving after the title takes over. It isn't a change to which words are open. */
    private fun showLyricsPlaybackCover(song: MusicMetadata, app: Following, playing: Heard.Song?) {
        val shown = uiState.lyricsFor ?: return
        val cover = playing?.metadata?.artworkUrl ?: return
        if (shown.artworkUrl != null || uiState.lyricsPlaybackCover == cover) return
        if (!sameSong(shown, song) || !sameSong(playing.metadata, song) || !sameApp(app.appPackage, playing.app, interception::isInstalled)) return
        uiState = uiState.copy(lyricsPlaybackCover = cover)
    }

    /** An app may say the next song's title alone for a moment. Anything new it says cancels this wait. */
    private suspend fun waitToLeaveWordsFor(next: Unnamed, song: MusicMetadata) {
        // Like the player, the words stay when YouTube reports the same video by its title alone.
        if (playerSession.namesByTitleAlone(next, song)) return
        delay(NAMELESS_NEXT_MS)
        // The user can float the words or start practice during the wait.
        if (!wordsFloat && uiState.practice == null) leaveWordsFor(next, song)
    }

    /** What [watchNext] watches: where the song shown is in its [app], the song [playing] first, or what names none, and a station's [queued] song. */
    private class Next(val app: Following?, val playing: Heard.Song?, val unnamed: Unnamed?, val queued: MusicMetadata?)

    /**
     * The app the words followed went on to [next], which names no song: the words are the song before's, so they go,
     * down to the player on what the app plays now, as it names it, with no words to show. A player under the words
     * that took it up already is opened on it again all the same, to know the words left from it.
     * Within [ADS_MS] the words return when the app names a song or YouTube gives the same video's title.
     */
    private fun leaveWordsFor(next: Unnamed, song: MusicMetadata) {
        val previous = PlayerSession.BeforeAd(song)
        playerSession.openPlayer(
            next.played, next.app, link = null, played = true, unnamed = next, session = next.session,
            wordsBackUntilMs = previous.untilMs, beforeAd = previous
        )
        dismissLyrics()
    }

    private fun showNextLyrics(song: MusicMetadata, playing: Heard.Song?, queued: MusicMetadata?) {
        if (playing != null) {
            if (sameSong(playing.metadata, song)) return
            wordsGoOnTo(playing)
        } else if (queued != null) {
            if (RadioGarden.sameSong(queued, song)) return
            heardSong = null
            hear(null)
            remember(Heard.Song(queued, appleMusicId = null))
            showQueueLyrics(queued)
        }
    }

    /** The words go on to [playing], the song their app went on to, which joins Recent. */
    private fun wordsGoOnTo(playing: Heard.Song) {
        remember(playing)
        showLyricsFor(playing.metadata, playing = true)
    }

    /** Set while the words float over other apps, where they're all there is of Crosstune to see. */
    private var wordsFloat = false

    /** The words start or stop [floating] over other apps; stopped, what the app went on to meanwhile catches up. */
    fun floatWords(floating: Boolean) {
        val stopped = wordsFloat && !floating
        wordsFloat = floating
        if (stopped) uiState.lyricsFor?.let(::watchNext)
    }

    /** Crosstune went out of sight with no words floating: the words stay on the song they show until it's back. */
    fun pauseFollowingNext() {
        reporting.reportFarIfStillMoved(movedFar, syncPoints)
        nextPaused = true
        nextJob?.cancel()
        nextJob = null
        // Out of sight, the singing isn't heard either, until it's back.
        singingJob?.cancel()
        stopTimingSinging()
        voiceJob?.cancel()
    }

    fun resumeFollowingNext() {
        if (!nextPaused) return
        nextPaused = false
        uiState.lyricsFor?.let(::watchNext) ?: playerSession.wordsBackInSight()
        hearSinging()
    }

    /** Has the music app the words follow go on to its [next] song, or back to the one before, whose words then show. */
    fun skipSong(next: Boolean) {
        val song = uiState.lyricsFor ?: return
        if (!(if (next) uiState.canSkipNext else uiState.canSkipPrevious)) return
        shownPlayed = true
        playback?.skip(song, next)
        playingNow.movedOn(uiState.following?.appPackage)
    }

    private fun stopFollowing() {
        followJob?.cancel()
        followJob = null
        voiceJob?.cancel()
        newPlay()
        appFollowing = null
        leadPlay = null
        playedIn = null
        playedPackage = null
        playedSpeed = null
        uiState = uiState.copy(following = null)
    }

    /**
     * Whether [app] plays another recording of the song than it did till now: another app's, or another the same app
     * names, as another video of it. One that names none for a moment, or names one only now, plays the one it did.
     */
    private fun playsAnother(app: Following): Boolean {
        val before = leadPlay
        // Even the same station playing the same song starts a new clock in a new session or on reconnect.
        leadPlay = LeadPlay(app.appPackage, app.recording, app.session)
        if (before == null) return false
        if (before.app != app.appPackage) return true
        if (app.streamClock && (before.session != app.session || restartedStream(lastAppClock, app.clock))) return true
        if (app.recording == null) {
            leadPlay = before
            return false
        }
        return before.recording != null && before.recording != app.recording
    }

    /** A stream clock resets to its start on reconnect, even in the same session. */
    private fun restartedStream(last: PlaybackClock?, clock: PlaybackClock): Boolean =
        last != null && clock.positionMs <= SURE_START_MS && last.positionAt(now()) - clock.positionAt(now()) > STALE_CLOCK_MS

    private fun rememberStreamLead(song: MusicMetadata, app: Following, lead: Long) {
        if (app.streamClock) streamLead.value = StreamLead(song, LeadPlay(app.appPackage, app.recording, app.session), lead)
    }

    private fun streamLeadFor(song: MusicMetadata, app: Following): Long? =
        streamLead.value?.takeIf { sameSong(it.song, song) && it.play == LeadPlay(app.appPackage, app.recording, app.session) }?.leadMs

    private fun playerFollowing(song: MusicMetadata, app: Following, previous: PlaybackClock?): Following {
        if (app.streamClock && restartedStream(previous, app.clock)) streamLead.value = null
        val lead = streamLeadFor(song, app) ?: return app
        return app.copy(clock = app.clock.copy(positionMs = app.clock.positionMs - lead))
    }

    /**
     * Another video of the song, or another app, plays it now: forgets what was learnt of the last one and drops any
     * hearing begun in it. Auto-calibration starts again below only if this play needs it; manual listening goes on afresh.
     */
    private fun switchedPlay() {
        newPlay()
        streamLead.value = null
        hear(null)
        handGap = handGap?.let { hand -> hand.copy(leads = hand.leads.map { it.copy(here = false) }) }
        if (alongJob?.isActive != true) return
        pauseListeningAlong()
        if (autoCalibrating) {
            autoCalibrating = false
            uiState = uiState.copy(listeningAlong = false)
        } else {
            listenAlong()
        }
    }

    /**
     * Forgets what was learnt of what played: where its clock was, the singing heard by it, and how far it's ahead of the
     * words, with the hearings that was learnt by, so the next play is heard and lined up again, or its lead loaded.
     */
    private fun newPlay() {
        playerLengthMs = null
        // A while of singing heard in what played would be placed in what plays now.
        singingJob?.cancel()
        singingJob = null
        stopTimingSinging()
        singingTries = 0
        clockSure = false
        lastAppClock = null
        forgetHeard()
        unheard = false
        sungWhereTimed = false
        heardThisTime = false
        farOffMs = null
        liningUp = false
        appLeadMs = null
        guessedLeadMs = null
        leadMatch = null
        leadLengthMs = null
        leadTiming = LeadTiming()
        leadSpeeds.clear()
        pendingGap = null
        singingShiftMs = null
        calibrationAttempted = false
        liningCutShort = null
    }

    /** Whether a lead kept for [song], which is kept for the recording it names, is how far what [app] plays is ahead: another video of it, or another app's, is another recording. */
    private fun keptFor(song: MusicMetadata, app: Following) = !app.streamClock && app.recording == song.recordingId

    /**
     * [lead], how far what [app] plays is ahead of [song]'s words, kept for it and the lines saved from it, when it's the
     * recording the words were opened for, with how long the recording Shazam placed the song in to learn it was, [lengthMs].
     */
    private fun keepLead(song: MusicMetadata, app: Following, lead: Long, lengthMs: Long? = leadLengthMs) {
        if (!keptFor(song, app)) {
            // A link or an unnamed song can open the words before the player identifies its own video.
            lateVideo(song, app)?.let { leadStore.save(it, lead, lengthMs) }
            return
        }
        leadStore.save(song, lead, lengthMs)
        if (app.video) savedLineSync.videoLead(song, app.appPackage, lead)
    }

    private fun lateVideo(song: MusicMetadata, app: Following): MusicMetadata? =
        if (app.video && app.recording != null) MusicMetadata(song.title, song.artist, recordingId = app.recording, lengthMs = app.durationMs) else null

    /** Back from Android's settings, where following music apps may have just been allowed. */
    fun refreshFollowing() {
        val access = playback?.hasAccess() == true
        if (access == uiState.canFollowApps) return
        uiState = uiState.copy(canFollowApps = access)
        uiState.lyricsFor?.takeIf { !uiState.isLoadingLyrics }?.let(::follow)
        playerSession.followPlayer(null)
    }

    /** Whether the microphone may be used now, just asked about. */
    fun refreshMicrophone() {
        uiState = uiState.copy(microphone = microphoneAccess())
    }

    /** The list of things to fix, from the bar; one tap starts afresh there. */
    fun openFixes() = oneTapFixes.openFixes()

    /** The steps of [needs], one at a time, from the list or wherever they're needed. */
    fun fixSteps(needs: List<Need>) = oneTapFixes.fixSteps(needs)

    /** On to the next thing to fix, done or skipped; after the last, back to the list, or out. */
    fun nextFix() = oneTapFixes.nextFix()

    /** Out of the steps, back to the list they came from, if they did. */
    fun fixBack() = oneTapFixes.fixBack()

    fun closeFixes() = oneTapFixes.closeFixes()

    /**
     * Before Android 12, which can't tell, a test link to [host] reached Crosstune: its links open
     * here, so the app of the service the link is of doesn't take them.
     */
    fun linkTested(host: String?) = oneTapFixes.linkTested(host)

    fun selectPalette(palette: Palette) = appSettings.selectPalette(palette)

    fun setPureBlack(on: Boolean) = appSettings.setPureBlack(on)

    fun setPlayingBar(on: Boolean) = appSettings.setPlayingBar(on)

    fun setLinesEarly(ms: Long) = appSettings.setLinesEarly(ms)

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setVisualsShade(shade: Float, save: Boolean) = appSettings.setVisualsShade(shade, save)

    fun nextVisual() = appSettings.nextVisual()

    /** Never shows the visual showing again, and moves on. */
    fun dropVisual() = appSettings.dropVisual()

    /** Visual [name] on or off, as Settings lists them. */
    fun setVisualOn(name: String, on: Boolean) = appSettings.setVisualOn(name, on)

    fun setSkipHeavyVisuals(on: Boolean) = appSettings.setSkipHeavyVisuals(on)

    fun setVisualsChangeEvery(ms: Long) = appSettings.setVisualsChangeEvery(ms)

    fun setVisuals(on: Boolean) = appSettings.setVisuals(on)

    /**
     * How the floating words look and where they are, as changed on them; kept once a change is done,
     * e.g. at the end of a drag, rather than at every step of it.
     */
    fun setFloating(options: FloatingOptions, save: Boolean) = appSettings.setFloating(options, save)

    fun setCanFloatOverApps(can: Boolean) = appSettings.setCanFloatOverApps(can)

    fun selectTheme(theme: ThemeMode) = appSettings.selectTheme(theme)

    /** The words can follow a song heard through the microphone even with no player to ask. */
    private fun withLyricsPlayback(action: (PlaybackSource, MusicMetadata, Following) -> Unit) {
        val song = uiState.lyricsFor ?: return
        val following = uiState.following ?: return
        val source = playback ?: return
        action(source, song, following)
    }

    /** Moves the music app playing the song to a line of its words. */
    fun seekLyrics(positionMs: Long) = withLyricsPlayback { source, song, app ->
        if (app.canSeek && app.timingKnown) {
            source.seekTo(song, inApp(positionMs))
            playingNow.movedOn(app.appPackage)
        }
    }

    /**
     * Line [index] is being sung right now, the user says: it's put there, and the lines around it
     * move with it. Only while something says where the song is.
     */
    fun syncLine(index: Int) {
        val song = uiState.lyricsFor ?: return
        val line = foundLines.getOrNull(index)?.takeIf { it.heard } ?: return
        val following = uiState.following ?: return
        if (!following.canSyncLine) return
        val position = following.clock.positionAt(now())
        val stream = waitingStream
        if (stream != null) {
            // The first tap places the song in this stream. Keep any corrections to the words themselves.
            val lead = position - uiState.lyricLines[index].timeMs
            leadFromMs = position
            appLeadMs = lead
            rememberStreamLead(song, stream, lead)
            if (autoCalibrating) stopListeningAlong()
            return keepInTime()
        }
        handTimed(song)
        val point = SyncPoint(line.timeMs, position.coerceAtLeast(0L))
        val hand = handGap
        val sameGap = hand == null || hand.lineMs == line.timeMs
        if (syncPoints.isEmpty() && sameGap && moveGap(song, point.songMs - point.lineMs, line.timeMs)) return
        // Another line put in time after the gap moved stretches the words from the one that moved it, now in place.
        setSync(song, LyricsSync.with(if (syncPoints.isEmpty() && hand != null) listOf(SyncPoint(hand.lineMs, hand.lineMs)) else syncPoints, point))
    }

    /**
     * Plays or pauses the song in the music app the words follow: that app's session, as the player and the bar ask it, rather than
     * any app with the song, which may be another, or a session of the same app that isn't the one playing (Issue #1522).
     */
    fun playPause() = withLyricsPlayback { source, song, app ->
        if (app.app != null) source.playPause(song, !app.clock.playing, app.appPackage, app.session)
    }

    /** All the words [deltaMs] later in the song (earlier, when it's negative), for a song heard a little off. */
    fun nudgeSync(deltaMs: Long) {
        uiState.lyricsFor?.takeIf { foundLines.isNotEmpty() }?.let(::handTimed)
        nudge(deltaMs)
    }

    /** The words being put in time by hand: offered to be reported by itself now, while they're seen, but sent once they're left. */
    private fun handTimed(song: MusicMetadata) {
        timedByHand = true
        // Kept so with the words, as the points or Shazam's gap moved are, past leaving them.
        keptByHand = true
        syncStore.save(song, foundLines, withGuess(syncPoints), wordsPace, byHand = true, ownTimes = ownTimes)
        // Put in time by hand, the singing isn't heard to put them in time too.
        liningUp = false
        singingJob?.cancel()
        reporting.offerHandTiming()
    }

    private fun nudge(deltaMs: Long) {
        val song = uiState.lyricsFor ?: return
        val first = foundLines.firstOrNull { it.heard } ?: return
        if (syncPoints.isEmpty() && moveGap(song, deltaMs, handGap?.lineMs ?: first.timeMs)) return
        setSync(song, if (syncPoints.isEmpty()) listOf(SyncPoint(first.timeMs, first.timeMs + deltaMs)) else syncPoints.map { it.copy(songMs = it.songMs + deltaMs) })
    }

    fun sendReport(comment: String) = reporting.sendReport(comment)

    fun reportReading(word: Word, index: Int, right: String) = reporting.reportReading(word, index, right)

    fun closeReport() = reporting.closeReport()

    fun allowAutoReports(allowed: Boolean) = reporting.allowAutoReports(allowed)

    fun closeAutoReportOffer() = reporting.closeAutoReportOffer()

    /**
     * The player's timing now, with the lead [leadTaken] goes by: none (zero) for an app followed on its
     * own clock, as an audio player is until a lead is heard. With no lead to say, the log starts by
     * saying why, so a report never leaves it to be guessed.
     */
    private fun currentPlayerTiming(): PlayerTiming {
        val app = appFollowing
        val lead = if (app != null && !app.video && appLeadMs == null) 0L else leadNow.takeIf { app != null }
        val reason = when {
            app == null -> "no player followed"
            lead == null -> "video not calibrated"
            else -> null
        }
        val log = TimingLog.lastMinute()
        return PlayerTiming(playedPackage, playedSpeed, lead, uiState.linesEarlyMs, if (reason == null) log else "lead unavailable: $reason\n$log")
    }

    /** Whether the words shown were put in time by hand, rather than moved to the singing heard. */
    private var timedByHand = false

    /** Whether the timing kept for the words shown was put in time by hand, this time or before; one while alone never undoes it. */
    private var keptByHand = false

    private fun leaveWords(): Boolean {
        val sendAfterLeaving = reporting.leaveWords(movedFar, syncPoints, handGap != null)
        timedByHand = false
        singingModel.clearOffers()
        uiState = uiState.copy(reportOfferFor = emptySet(), singingModel = null)
        return sendAfterLeaving
    }

    /** Fetches the speech model offered, on any network, then hears the singing again with it. */
    fun fetchSingingModel() = singingModel.fetch()

    /** The speech model isn't wanted for now. */
    fun closeSingingModel() = singingModel.close()

    /**
     * Each line put in time by hand, and where it's heard: those the words moved from, and the one
     * that moved Shazam's gap, by as much as it moved.
     */
    private fun handTiming(): List<HandTiming> {
        fun line(ms: Long) = foundLines.firstOrNull { it.timeMs == ms }?.text.orEmpty()
        val gap = handGap?.let { hand ->
            val now = wordsMs?.let { gapStore.load(it, hand.match) } ?: return@let null
            HandTiming(line(hand.lineMs), hand.lineMs, hand.lineMs + (hand.gapMs ?: 0L) - now)
        }
        return syncPoints.map { HandTiming(line(it.lineMs), it.lineMs, it.songMs) } + listOfNotNull(gap)
    }

    /** The words back in time as they were found, and Shazam's gap as it was before they were moved by hand. */
    fun resetSync() {
        val song = uiState.lyricsFor ?: return
        timedByHand = false
        reporting.resetSync(song)
        // Undone while the singing was being heard through the song, it isn't heard on.
        if (liningUp) {
            liningUp = false
            singingJob?.cancel()
            sungStore.save(song, foundLines)
        }
        handGap?.let { hand ->
            handGap = null
            wordsMs?.let { words -> hand.gapMs?.let { gapStore.save(song, words, hand.match, it) } ?: gapStore.forget(words, hand.match) }
            hand.leads.forEach { putLeadBack(song, it) }
            placeHeard()
        }
        setSync(song, emptyList())
    }

    /**
     * The words heard by Shazam put [shiftMs] later, by hand: it's how far Shazam's place in the
     * recording it matched is from them, so it's learnt as that recording's gap, for every release
     * Shazam matches to it, rather than kept for this one alone. False when they're not lined up by
     * Shazam, or the gap would be too far to believe.
     */
    private fun moveGap(song: MusicMetadata, shiftMs: Long, lineMs: Long): Boolean {
        val words = wordsMs ?: return false
        val app = appFollowing
        // Words following a music app playing the release they're timed for are off themselves, not Shazam.
        val match = (if (app == null) heardMatch?.takeIf { heardClock != null } else leadMatch?.takeIf { needsLead(app) && appLeadMs != null }) ?: return false
        val before = gapStore.load(words, match)
        val gap = (before ?: 0L) - shiftMs
        if (abs(gap) > MAX_GAP_MS) return false
        val hand = handGap ?: HandGap(match, before, emptyList(), lineMs)
        // Moved by hand in another play of the song since, its lead is put back by Reset too.
        val lead = app?.let { played -> appLeadMs?.let { HandLead(played, it) } }?.takeIf { hand.leads.none(HandLead::here) }
        handGap = hand.copy(leads = hand.leads + listOfNotNull(lead))
        gapStore.save(song, words, match, gap)
        TimingLog.note("gap moved by hand to $gap")
        reporting.noteCorrection()
        app?.let { played -> appLeadMs?.let { moveLead(song, played, it + shiftMs) } }
        placeHeard()
        uiState = uiState.copy(lyricsSynced = true, lyricsOffTake = false)
        keepInTime()
        reporting.keepOwed()
        return true
    }

    /** The music app's video put [leadMs] ahead of the words, and kept so, for it and the lines saved from it. */
    private fun moveLead(song: MusicMetadata, app: Following, leadMs: Long) {
        // Moved by as much as the words were, from where the video's speed is already taken from.
        appLeadMs = leadMs
        keepLead(song, app, leadMs)
        // Hearings from before were taken with the gap as it was.
        leadTiming = LeadTiming()
    }

    /**
     * How far an app was ahead before the words were moved by hand in it, [lead], put back: kept again for the recording
     * it's kept for, even once the app stopped, and followed again while that play goes on; not once another plays.
     */
    private fun putLeadBack(song: MusicMetadata, lead: HandLead) {
        val stored = if (keptFor(song, lead.app)) song else lateVideo(song, lead.app)
        keepLead(song, lead.app, lead.ms, stored?.let(leadStore::placedInMs))
        if (!lead.here) return
        appLeadMs = lead.ms
        leadTiming = LeadTiming()
    }

    private fun setSync(song: MusicMetadata, points: List<SyncPoint>) {
        clearPending(song)
        syncPoints = points
        TimingLog.note("lines in time ${points.takeLast(MAX_NOTED_POINTS).joinToString(" ") { "${it.lineMs}>${it.songMs}" }}")
        if (timedByHand) reporting.noteCorrection()
        // Put in time by hand or for good, what was heard this time only gives way.
        heardPoints = emptyList()
        sungWhereTimed = false
        movedFar = false
        reporting.clearFarReport()
        // Kept for the words as found, which is how they're found next time. Put in time by the singing, they no longer are by hand.
        keptByHand = timedByHand
        syncStore.save(song, foundLines, withGuess(points), wordsPace, keptByHand, ownTimes)
        val before = uiState.lyricLines
        uiState = uiState.copy(lyricLines = linesFrom(song, points), lyricsSynced = points.isNotEmpty(), lyricsOffTake = false)
        keepInTime()
        // Lines kept to practise play from where they're heard now.
        savedLineSync.time(song, again = true, before = before)
        reporting.keepOwed()
    }

    /** [points] put in time from a video's guessed lead, as they are without it: where they're kept, as next time nothing's heard yet. */
    private fun withGuess(points: List<SyncPoint>): List<SyncPoint> {
        if (guessedLeadMs == null || appLeadMs != null) return points
        return points.map { it.copy(songMs = inApp(it.songMs)) }
    }

    private var restoreJob: Job? = null

    // Show the Latin spelling while waiting. Even if the whole sheet was saved, an
    // unsuccessful answer last time must not prevent a new try when the words reopen.
    private fun restoreIfNeeded(song: MusicMetadata) {
        if (restored == null && usesChatGpt()) romanizedScript(uiState.lyrics)?.let { writeInOwnScript(song, it) }
    }

    /**
     * Has ChatGPT write [song]'s words, found in Latin letters, in [script], Japanese or Korean, each
     * line timed as found; then they're worked out again in it, with readings of their own.
     */
    private fun writeInOwnScript(song: MusicMetadata, script: Script) {
        val lines = wordLines()
        viewModelScope.launchKept({ restoreJob = it }) {
            val written = tutor?.fromRomaji(song, lines, script) ?: return@launchKept
            if (uiState.lyricsFor != song) return@launchKept
            val forNow = forShown(lines, written) ?: return@launchKept
            val keys = lineKeys(wordLines())
            restored = forNow
            stopLearning()
            uiState = uiState.copy(
                lyrics = forNow.joinToString("\n"),
                lyricLines = shown(uiState.lyricLines),
                learning = uiState.learning.fresh(Readings.displayScriptOf(forNow)).copy(fromRomaji = true, originalLineKeys = keys),
                chords = uiState.chords.fresh()
            )
            savedLineSync.follow(song)
            lyricsLearning.learn()
            chordsController.load()
        }
    }

    /** Crosstune no longer covers the app playing, closed or back in sight itself. */
    fun uncover() {
        uiState = uiState.copy(coveringApp = false)
        // Not while it's being taken for a cover about to come up: this is then the end of one before, or of none.
        if (takingSound == 0) coverSound?.letGo()
    }

    /** How many plays are taking the sound for their covers now. */
    private var takingSound = 0

    /**
     * The phone's own sound is taken before an app is covered, while Crosstune's still in front, and kept until
     * the cover goes: under it Android can't be asked, as the ask opens a screen over the app, and one that only
     * plays in front then stops. Already covering, it's kept as it is.
     */
    private suspend fun hearUnderCover() {
        val sound = coverSound?.takeIf { !uiState.coveringApp } ?: return
        takingSound++
        try {
            withContext(systemDispatcher) { sound.keep() }
        } catch (canceled: CancellationException) {
            // The play given up meanwhile, no cover comes to let go of it.
            sound.letGo()
            throw canceled
        } finally {
            takingSound--
        }
    }

    /**
     * From the words down to their song's player: the one under them, or one opened on their song when
     * they were opened on their own, over that song's card, as the words may have gone on to another.
     */
    fun lyricsToPlayer() {
        val song = uiState.lyricsFor ?: return
        if (uiState.player == null) {
            playerSession.openPlayer(
                song, uiState.following?.appPackage, link = null, played = shownPlayed,
                unnamed = null, session = null, wordsBackUntilMs = null, beforeAd = null
            )
            if (uiState.result?.let { sameSong(it, song) } != true) playingNow.showSong(song)
        }
        dismissLyrics()
    }

    /**
     * Closes the words. The next song starts without them, rather than showing the last one's, and
     * what was heard is forgotten, so words opened later don't listen along to what plays by then.
     */
    fun dismissLyrics() {
        followingRadioLyrics = false
        heardSong = null
        // Words held for a listen are closed with the rest: nothing shows them, or looks them up, once they're gone.
        heldJob?.cancel()
        unsung = null
        val sendAfterLeaving = leaveWords()
        keepShown()
        previewHeardLyrics()
        lyricsJob?.cancel()
        lyricsJob = null
        nextJob?.cancel()
        nextJob = null
        shownPlayed = false
        uiState = uiState.copy(canSkipNext = false, canSkipPrevious = false)
        stopLearning()
        stopFollowing()
        stopListeningAlong()
        uiState = uiState.copy(
            lyricsFor = null, lyricsPlaybackCover = null, lyrics = "", lyricLines = emptyList(), lyricsSynced = false, lyricsTimedByEar = false, lyricsOffTake = false, lyricsFailed = false, lyricsInstrumental = false, isLoadingLyrics = false,
            learning = uiState.learning.fresh(), chords = uiState.chords.fresh()
        )
        if (sendAfterLeaving) reporting.sendOwed()
    }

    /** Refresh the player's preview from the lyrics shown when the user returns to it. */
    private fun previewHeardLyrics() {
        val shown = uiState.lyricsFor ?: return
        if (lyricsCanPreview != true) return
        val song = uiState.player?.song ?: return
        if (RecordingKey.of(asPlayed(song)) == RecordingKey.of(shown)) {
            playerSession.showPeekAfterLyrics(song, uiState.lyricLines, uiState.lyrics, uiState.lyricsTimedByEar)
        }
    }

    private var readingPlayback: Pair<String?, Int>? = null

    /** What was being worked out is for words no longer shown. */
    private fun stopLearning() {
        lyricsLearning.stop()
        readingPlayback = null
        chordsController.cancel()
        restoreJob?.cancel()
        tutoring.stop()
        stopRepeating()
        uiState = uiState.copy(word = null)
    }

    /** Keeps line [index] of the words shown, with what helps read it, or lets it go when it's kept. */
    fun toggleSavedLine(index: Int) = savedLineSync.toggle(index)

    /** A card kept before repeats were recorded. The chosen line must still be on this song's sheet. */
    fun useLineTime(saved: SavedLine, index: Int, cue: LyricLine) = savedLineSync.useLineTime(saved, index, cue)

    /**
     * The lines of a song chosen to learn: lines [add] of the words shown kept, each with what helps
     * read it, and [remove] let go; then, when asked to [practise], the song's practised on its own.
     */
    fun chooseLines(add: List<Int>, remove: List<SavedLine>, practise: Boolean) = savedLineSync.choose(add, remove, practise)

    /** Keeps [lines] let go again, as they were, practised as far as they had been. */
    fun keepAgain(lines: List<SavedLine>) = savedLineSync.keepAgain(lines)

    /** Practises the lines of the song whose words show, and no other's. */
    fun practiseSong() {
        startPractice(uiState.lyricsFor ?: return)
    }

    /**
     * Practises the lines due, as cards, each song's together; or only [song]'s, all of them when none
     * is due, to learn it. What the music app plays now is kept, to go back to once done.
     */
    fun startPractice(song: MusicMetadata? = null) {
        stopRepeating()
        // The song the words follow, in its app; or else whatever plays, which the last app played has.
        val playing = uiState.following?.takeIf { it.clock.playing && it.appPackage != null }
        val before = uiState.lyricsFor?.let { shown -> playing?.let { Before(shown, inApp(it.clock.positionAt(now())), it.appPackage) } }
            ?: when (val first = playback?.whatPlays()) {
                is WhatPlays.Named -> first.song.clock?.let { Before(first.song.metadata, it.positionAt(now()), app = first.song.app) }
                is WhatPlays.Nameless -> first.playing.takeIf { it.reportsState }?.let { Before(it.played, 0, it.app, songless = true) }
                // An ad is nothing to go back to: the song after it is the app's to play.
                is WhatPlays.Ad, null -> null
            }
        cards.start(song, before)
    }

    fun replayLine() = cards.replay()

    fun turnPractice() = cards.turn()

    fun readCardAs(readings: List<String>) = cards.readAs(readings)

    fun gradePractice(grade: Grade) = cards.grade(grade)

    fun stopPractice() = cards.stop()

    /** The small player's picture, shown on the card its line plays in. */
    fun linePlayerView() = cards.playerView()

    /** Crosstune is out of sight: a line playing in the small player stops. */
    fun pausePracticeSound() = cards.background()

    /** Due cards asked back once a day, or not. */
    fun setReminder(on: Boolean) {
        reminders?.turn(on)
        refreshReminder()
    }

    /** The time of day they're asked back, from now on, in minutes from midnight. */
    fun setReminderTime(minute: Int) {
        reminders?.at(minute)
        refreshReminder()
    }

    /** What may have changed in Android's settings: whether it lets them show, and whether the exact minute is still allowed. */
    fun refreshReminder() {
        // Opened after a revoke, or after the exact minute was allowed again, the alarm is set the best way still allowed.
        reminders?.arm()
        uiState = uiState.copy(reminder = reminders?.state ?: uiState.reminder)
    }

    /** With no card left due, a reminder showing is out of date. */
    fun clearReminderIfNoneDue() {
        if (uiState.savedLines.cardsDueCount(wallClock(), uiState.cardTypes) == 0) reminders?.clear()
    }

    /** A reminder tapped: what's due, unless a session's going, over whatever's open, settings too. */
    fun practiseDue() {
        reminders?.practised()
        uiState = uiState.copy(leaveSettings = true)
        if (uiState.practice?.line == null) startPractice()
    }

    fun backToBefore() = cards.backToBefore()

    /** Signed in with ChatGPT, which the AI features ask. */
    private fun usesChatGpt() = tutor != null && uiState.chatGpt.email != null


    private var repeatJob: Job? = null

    internal fun repeatWindow(lines: List<LyricLine>, index: Int): LineWindow? {
        val line = lines.getOrNull(index)?.takeIf { it.heard } ?: return null
        val next = SavedLineSync.nextStart(lines, index)
        return LineWindow(line.timeMs, LineWindow.playedUntil(line.timeMs, SavedLineSync.endOf(line, next), next))
    }

    /**
     * Has the music app play line [index] over and over: back to its start each time it reaches the
     * next line, until stopped. Only while the words follow an app that can be moved.
     */
    fun repeatLine(index: Int) {
        val song = uiState.lyricsFor ?: return
        val (start, end) = repeatWindow(uiState.lyricLines, index) ?: return
        if (uiState.following?.let { it.canSeek && it.timingKnown } != true) return
        repeatJob?.cancel()
        uiState = uiState.copy(repeating = index)
        playback?.seekTo(song, inApp(start))
        playingNow.movedOn(uiState.following?.appPackage)
        var sought = now()
        viewModelScope.launchKept({ repeatJob = it }) {
            while (isActive) {
                delay(REPEAT_CHECK_MS)
                val position = uiState.following?.clock?.positionAt(now()) ?: continue
                // The app takes a moment to say where it went, so it isn't sent back again meanwhile.
                if (position >= end && now() - sought >= SEEK_SETTLE_MS) {
                    playback?.seekTo(song, inApp(start))
                    sought = now()
                }
            }
        }
    }

    fun stopRepeating() {
        repeatJob?.cancel()
        repeatJob = null
        uiState = uiState.copy(repeating = null)
    }

    private fun wordLines(): List<String> = uiState.wordLines

    private val chordsController = ChordsController(
        screen, viewModelScope, preferences, chordFinder, ::wordLines, ::keptSheet
    ) { reporting.problemFound(SongProblem.NO_CHORDS) }

    /**
     * The sheet kept with [song]'s words, when they were kept with these very [lines] but worked out otherwise, as
     * translated into another language since, even before the app was closed: it shows with the words, on the same
     * frame, as it would if they'd been kept as they are.
     */
    private fun keptSheet(song: MusicMetadata, lines: List<String>): ChordSheet? {
        val words = kept[RecordingKey.of(song)] ?: return null
        return words.chords.sheet.takeIf { words.wordLines == lines }
    }

    /** Looks the chords up again, after a site wouldn't answer. */
    fun retryChords() = chordsController.retry()

    /**
     * Shows the song's chords over its words, from now on, or stops, and stops looking them up.
     * Switched on again, a song with no sheet, none found or a site that wouldn't answer, is looked up again.
     * A sheet is only ever there once looked up, so it alone says there's nothing to ask again.
     */
    fun setChords(on: Boolean) = chordsController.setEnabled(on)

    fun setReadings(on: Boolean) = lyricsLearning.setReadings(on)

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setReadingScale(scale: Float, save: Boolean) = lyricsLearning.setReadingScale(scale, save)

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setWordsScale(scale: Float, save: Boolean) = lyricsLearning.setWordsScale(scale, save)

    fun setWordsCentered(centered: Boolean) = lyricsLearning.setWordsCentered(centered)

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setTranslationScale(scale: Float, save: Boolean) = lyricsLearning.setTranslationScale(scale, save)

    fun setRomanized(on: Boolean) = lyricsLearning.setRomanized(on)

    fun setTranslation(on: Boolean) = lyricsLearning.setTranslation(on)

    /** Spells romaji as typed, sensei, or as said, sensee, from now on. */
    fun setRomajiTyped(on: Boolean) = lyricsLearning.setRomajiTyped(on)

    /** Writes katakana in hiragana too where the words show in kana, どあ for ドア, from now on. */
    fun setKatakanaAsHiragana(on: Boolean) = lyricsLearning.setKatakanaAsHiragana(on)

    /** The kinds of practice card, from now on; one is always on. */
    fun setCardTypes(types: List<CardType>, save: Boolean) {
        val kinds = if (types.none { it.on }) types.mapIndexed { index, type -> type.copy(on = type.on || index == 0) } else types
        if (save) saveCardTypes(preferences, kinds)
        uiState = uiState.copy(cardTypes = kinds)
    }

    /** Shows the words as written, or only in kana or Latin letters, from now on. */
    fun setWordsAs(wordsAs: WordsAs) = lyricsLearning.setWordsAs(wordsAs)

    /** Asks for the translation again, after it couldn't be done. */
    fun retryTranslation() = lyricsLearning.retryTranslation()

    /** Translates with ChatGPT, signed in, or with MyMemory, from now on. */
    fun setChatGptTranslation(on: Boolean) = lyricsLearning.setChatGptTranslation(on)

    /** Leaves songs in [languages], of [AppLanguage.untranslatedTags], untranslated from now on. */
    fun setUntranslated(languages: Set<String>) = lyricsLearning.setUntranslated(languages)

    /** Translates into [tag], one of [AppLanguage.translationTags], from now on, or into the app's own with null. */
    fun setTranslateInto(tag: String?) = lyricsLearning.setTranslateInto(tag)

    /** Opens the link in the app it came from, e.g. when it can't be resolved or the user prefers it. */
    fun openOriginal() = searchAndRecent.openOriginal()

    fun dismissDestinationPicker() = searchAndRecent.dismissDestinationPicker()

    /** Shows [entry]'s card; [play], it plays from there, as a link shown here first does. */
    fun showHistoryEntry(entry: HistoryEntry, play: Boolean = false) = searchAndRecent.showHistoryEntry(entry, play)

    /**
     * Recent's ▶ goes where a tapped link does: to the song's card here first, playing from there
     * when it plays right away, or else straight to the user's app, from what was saved.
     */
    fun openHistoryEntry(entry: HistoryEntry) = searchAndRecent.openHistoryEntry(entry)

    /**
     * A Recent song from the widget's ▶: as Recent's own ▶, with Crosstune going away after when it
     * goes straight to the user's app. Gone from Recent meanwhile, it's looked up again.
     */
    fun openRecent(url: String?) = searchAndRecent.openRecent(url)

    fun clearHistory() = searchAndRecent.clearHistory()

    /** Drops one item, e.g. swiped away. Undo puts it back where it was. */
    fun removeHistoryEntry(entry: HistoryEntry) = searchAndRecent.removeHistoryEntry(entry)

    fun undoClearHistory() = searchAndRecent.undoClearHistory()

    fun forgetClearedHistory() = searchAndRecent.forgetClearedHistory()

    /** Stops a link from another app on its way out and shows Crosstune instead. */
    fun cancelHandoff() = searchAndRecent.cancelHandoff()

    fun searchQuery(): String? = uiState.result?.let(::searchQuery)

    /** The result's songs as "Artist - Title" lines, which song list transfer sites read. */
    fun songList(): String? = uiState.result?.tracks?.takeIf { it.isNotEmpty() }?.joinToString("\n") { track ->
        if (track.artist.isBlank()) track.title else "${track.artist} - ${track.title}"
    }

    fun destinationUrl(): String? = uiState.destinationUrl()

    fun clear() {
        cancelContentWork()
        uiState = uiState.copy(
            linkText = "",
            isLoading = false,
            isMatching = false,
            result = null,
            destinationUrls = emptyMap(),
            selectedDestination = null,
            link = null,
            error = null,
            showDestinationPicker = false,
            handlingIncomingLink = false,
            handingOff = false
        )
    }

    /** A new song or an empty screen replaces every operation owned by the previous content. */
    private fun cancelContentWork(closesPlayer: Boolean = true, keepsWords: Boolean = false) {
        searchAndRecent.cancelWork()
        playingNow.forgetHeld()
        playingNow.clearRetryListens()
        if (!keepsWords) dismissLyrics()
        if (!keepsWords) playingNow.alongByPhone = false
        if (closesPlayer && !keepsWords) closePlayer()
        playerSession.cancelTrackWork()
        uiState = uiState.copy(isLoading = false, isMatching = false, listening = false, canRetry = false, fromAnotherApp = false)
    }

    fun selectResultDestination(destination: Destination) = searchAndRecent.selectResultDestination(destination)

    fun selectDefault(destination: Destination) = appSettings.selectDefault(destination)

    fun setRule(source: MusicService, destination: Destination?) = appSettings.setRule(source, destination)

    fun setFrontendRule(frontend: Frontend, destination: Destination?) = appSettings.setFrontendRule(frontend, destination)

    fun setIntercepted(source: MusicService, enabled: Boolean) = appSettings.setIntercepted(source, enabled)

    fun addCustomDestination(name: String, template: String): Boolean = appSettings.addCustomDestination(name, template)

    /** Moves a web frontend to another site; false if [address] isn't a web address. */
    fun setFrontendInstance(frontend: Frontend, address: String): Boolean = appSettings.setFrontendInstance(frontend, address)

    fun removeCustomDestination(custom: Destination.Custom) = appSettings.removeCustomDestination(custom)

    fun setOnlyMusicVideos(enabled: Boolean) = appSettings.setOnlyMusicVideos(enabled)

    /** Whether tapped and shared links show in Crosstune first, or go straight to the music app. */
    fun setShowInCrosstuneFirst(enabled: Boolean) = appSettings.setShowInCrosstuneFirst(enabled)

    fun setPlayRightAway(enabled: Boolean) = appSettings.setPlayRightAway(enabled)

    fun setWakesForNextSong(enabled: Boolean) = appSettings.setWakesForNextSong(enabled)

    fun dismissLinkSettingsHelper() = appSettings.dismissLinkSettingsHelper()

    /** Downloads the newer Crosstune, which Android then offers to install over this one. */
    fun openUpdate() = appSettings.openUpdate()

    /** Closes the main screen's notices about [keys]; one about anything else still shows. */
    fun dismissNotices(keys: Set<String>) = appSettings.dismissNotices(keys)

    fun showError(error: AppError) = appSettings.showError(error)

    init {
        // Last, once everything it reads is there: a report owed from before the app was ended goes at each start the user lets reports go.
        reporting.start()
    }

    companion object {
        const val PREFERENCES_NAME = "crosstune_preferences"

        /** The box for reports takes 5 a minute from one address; owed ones go 4 a minute. */
        const val REPORT_PACE_MS = 15_000L
        /** A song without any picture can wait a little longer for its cover than a video with a frame. */
        internal const val COVER_TIMEOUT_MS = 5_000L

        /** What's kept for offline may take this much by default, a few hundred songs' worth. */
        const val OFFLINE_SPACE_MB = 200
        /** As Android counts them when it shows a size. */
        const val BYTES_PER_MB = 1000L * 1000
        /** Read by the play queue too, which plays on with no screen open. */
        const val KEY_WAKES_FOR_NEXT_SONG = "wakes_for_next_song"
        const val KEY_PALETTE = "palette"
        internal const val KEY_CHORDS = "lyrics_chords"

        internal fun QueueCheck(station: String?, session: Int?, song: MusicMetadata, firstSeen: Long) =
            PlayingNow.QueueCheck(station, session, song, firstSeen)

        /** Typed text of this many words or more may describe a song rather than name it. */
        const val DESCRIPTION_WORDS = 3

        /** The fewest songs ChatGPT names for a description that make a playlist. */
        const val MIN_PLAYLIST = 3

        /** Where a song's explanation, which is no line's, says it's from. */
        const val SONG = -1

        /** How many songs' words are kept to show again at once. */
        const val KEPT_SONGS = 20

        /** How far apart two hearings of a song can be and still be the same place in it. */
        const val STEADY_MS = 2_000L

        /** The last timestamp starts the line, so leave room for singing and a short outro. In the replay cache, 4 of 5 durationless sheets ended within 30 s of it. */
        private const val WORDS_OUTRO_MS = 30_000L

        /** Words a title names a part of a song by, before its number: "Part Two", "Pt. II". */
        private val PART_WORDS = setOf("part", "pt")
        private val RECORD_UNITS = setOf("inch", "inches")
        /** The last word of a tag that names a mix, as "(DJ Moth Extended Mix)" does. */
        private const val MIX = "mix"
        /** A number this long in a title's tag is a year, not a part. */
        private const val YEAR_DIGITS = 4
        /** How long one listen is, at most as long as a song plays on through one that names nothing. */
        private const val ONE_LISTEN_MS = ShazamSignature.SAMPLES * 1000L / ShazamSignature.SAMPLE_RATE
        /** How far before the song shown is over a version can start and still be the next song: a place and a length are each a moment off. */
        private const val END_SLACK_MS = 5_000L

        /** How close a song heard by another name must be to where the one shown is to be the same recording. */
        const val SAME_RECORDING_MS = 10_000L

        /** How far into the song shown that's believed: earlier, it may just as well be the next song. */
        const val SAME_RECORDING_AFTER_MS = 30_000L

        /** Whether another name heard [heardMs] into its song is where the song shown is, [shownMs] into it: well into it, and close. */
        internal fun sameRecordingPlace(shownMs: Long, heardMs: Long): Boolean =
            shownMs >= SAME_RECORDING_AFTER_MS && abs(heardMs - shownMs) <= SAME_RECORDING_MS

        /**
         * How long until what's heard from [here] in the song on, going by at [speed], has lines sung in it;
         * null when no stretch of the song left has enough. Only from [after] on, when the song was heard
         * up to there, and [straightOn] from there, wherever the lines are timed. Only [timing] the
         * song from its start can use the intro to leave room to decode the first recording.
         */
        internal fun untilSung(lines: List<LyricLine>, here: Long, speed: Float, after: Long?, straightOn: Boolean = false, timing: Boolean = true): Long? {
            val at = maxOf(here, after ?: here)
            val opening = timing && after == null
            val heardMs = SingingListener.SECONDS * 1000L - SINGING_TAIL_MS
            val starts = lines.filter { it.text.isNotBlank() && it.timeMs + SINGING_LEAD_MS >= at }
            // Heard from just before a line starts, or now, as one just has: a while opening on music alone, the model may hear only that.
            // Less just before, when that's what lets enough lines after it be heard too, so the line isn't left to the next while.
            // A line alone only when it's heard from its start: its words are all that tell it apart, so one already begun may not be placed.
            val from = if (straightOn) at else starts.withIndex().firstNotNullOfOrNull { (index, line) ->
                val alone = line.timeMs >= at && SungAlignment.canPlaceAlone(line, lines)
                val last = if (alone) line.timeMs else starts.getOrNull(index + SINGING_LINES - 1)?.timeMs
                val lead = if (opening && index == 0 && alone) openingLead(starts, here, speed) else SINGING_LEAD_MS
                last?.let { maxOf(at, line.timeMs - lead, it - heardMs + 1).takeIf { from -> from <= maxOf(at, line.timeMs) } }
            } ?: return null
            return ((from - here) / speed).toLong()
        }

        /**
         * A line timed near the end of the first decode may already be sung by then. When there is
         * singing after it too, use the intro to make room for that pause between recordings.
         * Keep the usual start if the first voice check could hear two lines. Giving those seconds
         * to the intro instead can make the model hear only music and hide the words.
         */
        private fun openingLead(starts: List<LyricLine>, here: Long, speed: Float): Long {
            val from = starts.first().timeMs - SINGING_LEAD_MS
            if (speed != 1f || here > SURE_START_MS || from - here < OPENING_DECODE_MS) return SINGING_LEAD_MS
            val second = starts.getOrNull(1) ?: return SINGING_LEAD_MS
            val next = from + SingingListener.SECONDS * 1_000L + OPENING_DECODE_MS
            val oneLine = second.timeMs >= from + SingingListener.FIRST_SECONDS * 1_000L
            val atRisk = oneLine && starts.last().timeMs > next && starts.any { it.timeMs in next - SINGING_LEAD_MS..next }
            return if (atRisk) SINGING_LEAD_MS + OPENING_DECODE_MS else SINGING_LEAD_MS
        }

        /**
         * How long after a window finishes recording at [endMs] (at playback [speed]) to start
         * recording the next window while this one decodes; null when no line could fall inside
         * the decode pause. Before the first full window places the song ([aligned] is false),
         * leave [OPENING_DECODE_MS] of extra lead so late-timed cues still record before a line starts.
         */
        internal fun preCaptureDelayMs(
            lines: List<LyricLine>,
            endMs: Long,
            speed: Float,
            straightOn: Boolean = false,
            aligned: Boolean = false,
        ): Long? {
            val waitMs = untilSung(lines, endMs, speed, after = endMs, straightOn = straightOn, timing = false) ?: return null
            val leadMs = if (aligned) 0L else OPENING_DECODE_MS
            return (waitMs - leadMs).coerceAtLeast(0L).takeIf { it < OPENING_DECODE_MS }
        }

        /** Whether a pre-capture that began recording at [startPosMs] still reaches the next wanted line before the tail. */
        internal fun preCaptureCovers(
            lines: List<LyricLine>,
            startPosMs: Long,
            speed: Float,
            after: Long?,
            straightOn: Boolean = false,
            timing: Boolean = false,
        ): Boolean {
            val waitMs = untilSung(lines, startPosMs, speed, after, straightOn, timing) ?: return false
            return (waitMs * speed).toLong() < SingingListener.SECONDS * 1_000L - SINGING_TAIL_MS
        }

        /** How long ago the song can have been heard and still line up a video with it. */
        const val HEARD_LATELY_MS = 60_000L
        /** How far Shazam's place in a song may be from where its words are timed. */
        const val MAX_GAP_MS = 60_000L
        /**
         * How long the app the words follow has to stay on what names no song before the words go: an app may say the next
         * song's title alone for a moment between two songs. A guess, not measured: about twice the moment [MediaSessionPlayback] gives
         * a session to name what it said the clock of, itself a guess. Too short only costs words that come back with the
         * next song, see [openNext].
         */
        const val NAMELESS_NEXT_MS = 3_000L

        /** The lines put in time a note of them names: the latest, as a song has many. */
        const val MAX_NOTED_POINTS = 6

        /** How much faster or slower than the recording it matched Shazam must hear one for it to go on at its own pace: less is as near as Shazam tells. */
        const val MIN_SKEW = 1f / 256

        /** Whiles a song with no words found is heard for a voice, at most: one in four is heard as music alone, and four rarely all are. */
        const val VOICE_TRIES = 4

        /** The pause between them, so they're heard across the song, a verse apart, rather than all in its intro. */
        const val VOICE_PAUSE_MS = 20_000L
        private const val VOICE_CAPTURE_MS = SingingListener.SECONDS * 1_000L

        /**
         * How long words held for a listen wait for it to settle them before they show: the time one listen takes,
         * [VOICE_TRIES] whiles heard [VOICE_PAUSE_MS] apart, and a while more for the speech model to hear the last.
         * A finished window adds any time the model took beyond its recording.
         */
        const val HELD_MS = (VOICE_TRIES + 1) * VOICE_CAPTURE_MS + (VOICE_TRIES - 1) * VOICE_PAUSE_MS

        /** How long the music apps are asked whether one plays a song before a listen for a voice in it starts: they say at once. */
        const val APP_ASKED_MS = 1_000L

        /** Times the singing is heard for a song, at most, while too few words heard match its words to tell. */
        const val SINGING_TRIES = 3

        /** How many times through a song with untimed words is heard, all told, to time them: more would hardly time more lines. */
        const val UNTIMED_HEARINGS = 2

        /** Hearings of a video it takes to say how fast it goes, and the speeds it could go at. */
        const val LEAD_SPEED_HEARINGS = 3
        private val LEAD_SPEEDS = 0.9f..1.1f
        /** Lines sung in what's heard, at least, so enough words to match are heard. */
        const val SINGING_LINES = 3
        /** How many of a while's first seconds heard as music alone doubt the words' timing: the speech model often misses a voice once. */
        const val QUIET_HEARINGS = 2
        /** The last moment of what's heard, where a line starting hasn't been sung yet. */
        const val SINGING_TAIL_MS = 3_000L
        /** How long before a line's timed to start it's heard from, as the words may be timed a little late. */
        const val SINGING_LEAD_MS = 1_500L
        /** A phone took 5.8 seconds to decode the first recording. Leave room for that while the intro plays. */
        private const val OPENING_DECODE_MS = 6_000L
        /** Words heard sung less off than this stay as they are: hearing them is about as exact. */
        const val SINGING_NUDGE_MS = 150L
        /** An app saying it plays from no further than this into the song, as it says it, starts it: where it says is sure. */
        const val SURE_START_MS = 1_500L
        /** An app's clock as far as this from where it was playing on to has jumped. */
        const val SAME_CLOCK_MS = 250L

        /** How far off the singing heard has to be from the words for them to be reported as off. */
        const val SUNG_OFF_MS = 1_000L
        /** Heard this far off, twice what an app's clock picked up partway can be behind, the words are off themselves. */
        const val WORDS_OFF_MS = 2_000L
        /** Words heard off by more than this many times a while's drift from another are off by another amount: Bizarre Love Triangle, 22.8 s then 20.8 s. */
        const val WORDS_OFF_DRIFT = 8
        /** Where the song is may drift this much while it's heard, and still be where it was. */
        const val STEADY_CLOCK_MS = 300L

        /** Long enough not to keep Shazam busy, short enough to catch a skip or the next song soon. */
        const val LISTEN_ALONG_PAUSE_MS = 8_000L
        /** Start-to-start spacing between auto-calibration listens so three fingerprints span 8 s without an 8 s wait between each. */
        private const val CALIBRATION_STEP_MS = 4_500L

        /** How many times the rest after hearing nothing doubles: 8 s, then 16, 32 and at most 64. */
        const val QUIET_PAUSE_DOUBLINGS = 3

        /**
         * How long naming by ear waits after a failure, or after hearing nothing, doubled as for
         * [QUIET_PAUSE_DOUBLINGS]: talk between songs often runs a minute or two.
         */
        const val BY_EAR_RETRY_MS = 30_000L

        /** How long after a song heard should be over it's listened to again: past a fade and a cross-fade into the next. */
        const val BY_EAR_AFTER_MS = 10_000L

        /** How long naming by ear waits after a song whose length isn't known: about half a song. */
        const val BY_EAR_UNKNOWN_MS = 90_000L

        /** The soonest and the latest naming by ear listens again after a song: the end of a song may be misheard, and a long one may be skipped. */
        const val BY_EAR_SOONEST_MS = 20_000L
        const val BY_EAR_LATEST_MS = 360_000L

        /** How often, while naming by ear rests after hearing no song, it checks for a new way to hear. */
        const val EARS_CHECK_MS = 1_000L

        /**
         * How far off from where it should be by now an app may say it is, and still play on from where it was:
         * an app saying where it is now and then is a moment off, at most; further, it was moved, or plays another.
         */
        const val BY_EAR_JUMP_MS = 2_000L

        /** How long a listen by ear waits for the app to say how it plays, before it goes on without. */
        const val FOLLOW_SAID_MS = 1_000L

        /** How long the last line repeats for, with no next line to end at. */
        const val LAST_LINE_MS = 6_000L
        /**
         * How long a line plays on past where the words say it ends. Words are timed to show a little
         * before they're sung, half a second in songs heard, so the next line's time is about when
         * this one's last sound starts fading, not when it's gone; cut there, its last word is lost.
         */
        const val LINE_TAIL_MS = 1_000L
        private const val REPEAT_CHECK_MS = 100L
        private const val SEEK_SETTLE_MS = 1_000L
        /** How long the music app has to find a song asked for by name, and start it. */
        const val LOAD_SONG_MS = 12_000L

        /** How long an app opened on a song may play something else first: YouTube Music was seen to play two ads in a row. */
        const val ADS_MS = 2 * LONGEST_AD_MS
        /** YouTube makes temporary playlists of up to 50 videos. */
        const val MAX_QUEUE = 50
    }
}

/** What put where the song is heard to be where it is. */
private enum class HeardBy {
    /** Shazam heard it there, or the music app stopped it there. */
    HEARING,

    /** A listen that named nothing stopped it there: the song may still be playing. */
    EMPTY_LISTEN,

    /** It went on from such a stop by a guess, which the next place heard puts right. */
    GUESS
}

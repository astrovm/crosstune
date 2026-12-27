package com.astrovm.crosstune

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.astrovm.crosstune.ui.theme.Palette
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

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

/** Holds screen state across configuration changes and coordinates feature controllers. */
internal class MainViewModel(
    resolver: LinkResolver,
    matcher: ExactMatcher,
    /** Where a song's words come from; nullable so tests need no lyrics service. */
    lyricsFinder: LyricsFinder? = null,
    /** Where a song typed by name is looked up; nullable so tests need no catalogue. */
    songSearcher: SongSearcher? = null,
    /** What music apps are playing, which a song's timed words follow; nullable so tests need none. */
    playback: PlaybackSource?,
    private val preferences: SharedPreferences,
    interception: LinkInterception,
    /** Lives here so loaded covers survive configuration changes. */
    val artwork: ArtworkLoader,
    /** Names a song playing nearby. */
    listener: SongHearing,
    /** Where Android is asked about apps and links: many slow calls that mustn't hold up the screen. */
    systemDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** How long listening along waits after naming a song before it listens again. */
    listenAlongPauseMs: Long = LISTEN_ALONG_PAUSE_MS,
    /**
     * How long listening along rests after hearing nothing, doubled each time it hears nothing again,
     * up to [QUIET_PAUSE_DOUBLINGS] times, so a paused song doesn't keep the microphone on.
     */
    quietPauseMs: Long = LISTEN_ALONG_PAUSE_MS,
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
    lyricsLanguage: LyricsLanguage? = null,
    /** Setup in one tap, for people who run Shizuku; nullable so tests need none. */
    oneTap: OneTapSetup? = null,
    /** How a Japanese song's kanji are sung, which a dictionary can't say; nullable so tests need none. */
    sungReadings: SungReadings? = null,
    /** UniDic, the Japanese dictionary fetched once to read kanji better; nullable so tests need none. */
    uniDic: UniDic? = null,
    /** Where a newer Crosstune is looked for; null for a copy an app store updates. */
    updates: UpdateChecker? = null,
    /** Calibration may use the microphone only when its permission has already been granted. */
    mayCalibrate: () -> Boolean,
    /** Whether Shizuku or root let Crosstune hear the phone's own sound cleanly, as playback capture. */
    mayCapture: () -> Boolean,
    /** Keeps the phone's own sound to hear under a cover; nullable so tests need none. */
    private val coverSound: CoverSound? = null,
    /** Hears the words sung in what the phone plays, to line the timed words up to them; nullable so tests need none. */
    singing: SingingHearing? = null,
    /** Where reports on the words go, kept private; nullable so tests need none. */
    reports: ReportSender? = null,
    /** How long between reports owed, sent one after another. */
    reportPaceMs: Long = REPORT_PACE_MS,
    /** Whether the microphone may be used, which Android says; asked again whenever Crosstune comes back. */
    private val microphoneAccess: () -> MicAccess = { MicAccess.ALLOWED },
    /** The kind of phone, whose settings pages the steps to fix things show. */
    phone: Phone,
    /** Where the words of the songs shown lately are kept for after the app's closed; nullable so tests need none. */
    keptOnDisk: LookupCache? = null,
    /** Where what was heard sung of songs whose words have no timing is kept, so they're timed from the start next time; nullable so tests need none. */
    heardUntimed: LookupCache? = null,
    /** Where Japanese readings heard in this recording stay for the next time. */
    heardReadings: HeardReadingStore? = null,
    /** Whether a song's lyrics are looked up as its card shows, see [LyricsSession.lookAhead]. */
    lookAhead: Boolean = true,
    /** Plays a playlist longer than one queue through, see [playAll]. */
    playQueue: PlayQueue? = null,
    queueOrder: QueueOrder? = null,
    /** Pauses the music after a while, see [playerSleep]. */
    sleepTimer: SleepTimer? = null,
    /** Tries Qobuz's other number for a song it doesn't play, see [QobuzNumbers]. */
    qobuzNumbers: QobuzNumbers? = null,
    /** The songs, albums and playlists kept for offline; nullable so tests need none. */
    offline: OfflineSongs? = null,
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
        { lyricsTiming.appFollowing }, { lyricsTiming.appLeadMs }, { singingSync.timedHearing }, { lyricsSession.wordsLength() }, cards::timingChanged, ::practiseSong
    )

    /** Readings, ChatGPT/sung reading fixes, translations, and UniDic loading for the words shown. */
    private val lyricsLearning = LyricsLearning(
        screen, viewModelScope, preferences, systemDispatcher, translator, translationLanguage, tutor, lyricsLanguage,
        sungReadings, uniDic, heardReadings, offline, savedLineSync, ::usesChatGpt, ::sameSong, { lyricsSession.shown(it) },
        { singingSync.hearSinging() }, { singingSync.cancelReadingScore() }, { singingSync.cancelReadingOnly() }
    )

    /** Songs kept for offline, and what's fetched ahead for them. */
    val offlineKeeping = OfflineKeeping(
        screen, viewModelScope, offline, preferences, playback, lyricsFinder, artwork, translator, chordFinder, systemDispatcher,
        lyricsLearning::translationFor, ::sameSong, { playingNow.followedNow }, sings = sungReadings != null, lyricsLearning::sungReadingsOf, heardReadings
    )

    /** What's asked about the words, of ChatGPT or the translator. */
    val tutoring = Tutoring(screen, viewModelScope, tutor, translator, savedLinesStore, lyricsLearning::translateInto, { lyricsSession.shown(it) }, savedLineSync::timedAt)

    private val reporting = Reporting(
        screen, viewModelScope, reports, autoReports, reportPaceMs, this.playback, systemDispatcher,
        { lyricsSession.found }, { sungStore.heard(it, lyricsSession.foundLines) }, { lyricsTiming.playedIn },
        { lyricsTiming.currentPlayerTiming() }, { lyricsTiming.handTiming() }, { lyricsTiming.timedByHand }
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
        appSettings::adoptDefault, appSettings::selectNotFoundAction, appSettings::showError, { lyricsSession.lookAhead() },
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
        mayCapture, effectChannel, offlineKeeping, searchAndRecent, ::sameSong, { lyricsSession.followingRadioLyrics },
        { listOfNotNull(lyricsTiming.activeAlongJob, singingSync.activeSingingJob, unsungVoice.activeVoiceJob) },
        { cancelContentWork() }, { lyricsTiming.clearHeard() }, { lyricsTiming.onSongHeard(it) },
        { lyricsSession.showLyricsFor(it) }, { lyricsSession.showQueueLyrics(it) }
    ) { song, app, unnamed ->
        playerSession.openPlayer(
            song, app, link = null, played = true, unnamed = unnamed, session = unnamed?.session,
            wordsBackUntilMs = null, beforeAd = null
        )
    }

    private val chordsController = ChordsController(
        screen, viewModelScope, preferences, chordFinder, { lyricsSession.wordLines() }, { song, lines -> lyricsSession.keptSheet(song, lines) }
    ) { reporting.problemFound(SongProblem.NO_CHORDS) }

    /** Aligns timed lyrics to heard singing, times untimed lyrics by ear, and scores heard Japanese readings. */
    private val singingSync: SingingSync = SingingSync(
        screen, viewModelScope, systemDispatcher, now, singing, lyricsLanguage, heardUntimed, mayCalibrate,
        syncStore, sungStore, savedLineSync, lyricsLearning, reporting, playingNow, { unsungVoice.hearVoice() },
        { lyricsSession.foundLines }, { lyricsSession.found }, { lyricsSession.wordsMs }, { lyricsTiming.syncPoints },
        { lyricsTiming.pace }, { lyricsTiming.keptByHand }, { lyricsTiming.timedByHand }, { lyricsTiming.hasHandGap },
        { lyricsTiming.appFollowing }, { lyricsTiming.playerLengthMs }, { lyricsTiming.leadLengthMs },
        { lyricsTiming.shazamLeads }, { lyricsSession.nextPaused }, { lyricsTiming.waitingForStream },
        { lyricsTiming.songMayNotHaveStarted() }, { lyricsTiming.byEar(it) },
        { song, points -> lyricsTiming.adjustedLines(song, points) }, { song, points -> lyricsTiming.setSync(song, points) },
        { lyricsTiming.showPoints(it) }, { lyricsTiming.followAgain() },
        { lines, index -> lyricsSession.repeatWindow(lines, index) }, { lyricsSession.stopRepeating() }, { lyricsSession.repeatLine(it) }, { song, shift, playing -> lyricsTiming.arbitrateSingingShift(song, shift, playing) }, { playing, clearGapTiming -> lyricsTiming.clearPlayGap(playing, clearGapTiming) }
    )

    /** Detects singing in songs with no found lyrics or held instrumental-marked lyrics. */
    private val unsungVoice: UnsungVoice = UnsungVoice(
        screen, viewModelScope, this.playback, singing, singingSync.singingModel, mayCalibrate, autoReports,
        reporting, playingNow, { lyricsTiming.shazamLeads }, { lyricsSession.nextPaused }, { lyricsSession.shownPlayed },
        { song, words, heardSinging -> lyricsSession.showWords(song, words, heardSinging) },
        { song, words -> lyricsSession.retime(song, words) }
    )

    /** Playback following for lyrics, Shazam listen-along, lead/gap/pace calibration, and hand sync. */
    private val lyricsTiming: LyricsTiming = LyricsTiming(
        screen, viewModelScope, this.playback, listener, now, listenAlongPauseMs, quietPauseMs, mayCalibrate,
        syncStore, leadStore, gapStore, savedLineSync, reporting, playingNow, unsungVoice, singingSync, ::sameSong,
        { lyricsSession.foundLines }, { lyricsSession.found }, { lyricsSession.ownTimes }, { lyricsSession.wordsMs },
        { lyricsSession.shown(it) }, { lyricsSession.followingRadioLyrics }, { lyricsSession.showLyricsFor(it) },
        { lyricsSession.remember(it) }
    )

    /** Open lyrics lifecycle: fetching, look-ahead, caching, retiming, script restoration, line repeat, and transitions. */
    private val lyricsSession: LyricsSession = LyricsSession(
        screen, viewModelScope, matcher, lyricsFinder, this.playback, interception, systemDispatcher, now, tutor,
        keptOnDisk, lookAhead, historyStore, syncStore, savedLineSync, lyricsLearning, tutoring, reporting, playingNow,
        chordsController, unsungVoice, singingSync, lyricsTiming, ::usesChatGpt, ::sameSong,
        { next, song -> playerSession.namesByTitleAlone(next, song) },
        { song, app, link, played, unnamed, session, wordsBackUntilMs, beforeAd ->
            playerSession.openPlayer(song, app, link, played, unnamed, session, wordsBackUntilMs, beforeAd)
        },
        { playerSession.wordsBackInSight() },
        { song, lines, words, timedByEar -> playerSession.showPeekAfterLyrics(song, lines, words, timedByEar) }
    )

    /** Play queues, starting playback in music apps, ad/left watches, and the player overlay and controls. */
    private val playerSession: PlayerSession = PlayerSession(
        screen, viewModelScope, matcher, lyricsFinder, this.playback, interception, now, lookAhead, playQueue,
        queueOrder, sleepTimer, qobuzNumbers, effectChannel, oneTapFixes, appSettings, searchAndRecent, playingNow,
        lyricsTiming.streamLead, ::sameSong, lyricsSession::asPlayed, lyricsSession::keptForPeek,
        lyricsSession::lookingAheadOrStart, { lyricsSession.nextPaused }, lyricsTiming::playerFollowing,
        lyricsTiming::streamLeadFor, lyricsSession::wordsGoOnTo, lyricsSession::showLyricsFor, systemDispatcher, coverSound
    )

    init {
        appSettings.start()
        // What's kept for offline, and what's still to fetch for it.
        viewModelScope.launch { offlineKeeping.showKept() }
        lyricsSession.loadKeptFromDisk()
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
        // Last, once everything it reads is there: a report owed from before the app was ended goes at each start the user lets reports go.
        reporting.start()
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
     * which is all YouTube takes; [PlayQueue] plays a longer list on from there. In an app that takes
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

    @VisibleForTesting
    internal val findingWords get() = lyricsSession.findingWords

    /** Whether the open lyrics follow the songs Radio Garden puts in its queue. */
    val followingRadioLyrics get() = lyricsSession.followingRadioLyrics

    /**
     * Fetches the shown song's words and shows them. A song with no words of its own says so
     * rather than showing nothing, so it isn't read as a lookup that hasn't answered. Timed words
     * follow the song while something says where it is.
     */
    fun showLyrics() = lyricsSession.showLyrics()

    /**
     * Keeps the words shown as the app's left, for when they're opened again: once all that's on for
     * them is worked out, as it still is while Android lets the app run, e.g. timing them better.
     */
    fun keep() = lyricsSession.keep()

    /** Words borrowed offline still need a lookup, and work in progress can be kept when it finishes. */
    @VisibleForTesting
    internal fun wordsReadyToKeep(): Boolean = lyricsSession.wordsReadyToKeep()

    private fun sameSong(one: MusicMetadata, other: MusicMetadata) =
        SongNames.titleNames(one.title).any { title -> SongNames.titleNames(other.title).any { SongNames.same(title, it) } } && SongNames.sameArtist(one.artist, other.artist) &&
            (one.recordingId == null || other.recordingId == null || one.recordingId == other.recordingId)

    /**
     * Keeps the microphone listening along with the words: every little while it asks what's
     * playing nearby and how far into it, so a pause, a skip or the next song is followed. Only
     * while the words are on screen and Crosstune is in sight.
     */
    fun listenAlong() = lyricsTiming.listenAlong()

    fun stopListeningAlong() = lyricsTiming.stopListeningAlong()

    /** Crosstune went out of sight: the microphone stops, and starts again when it's back. */
    fun pauseListeningAlong() = lyricsTiming.pauseListeningAlong()

    fun resumeListeningAlong() = lyricsTiming.resumeListeningAlong()

    /** The words start or stop [floating] over other apps; stopped, what the app went on to meanwhile catches up. */
    fun floatWords(floating: Boolean) = lyricsSession.floatWords(floating)

    /** Crosstune went out of sight with no words floating: the words stay on the song they show until it's back. */
    fun pauseFollowingNext() = lyricsSession.pauseFollowingNext()

    fun resumeFollowingNext() = lyricsSession.resumeFollowingNext()

    /** Has the music app the words follow go on to its [next] song, or back to the one before, whose words then show. */
    fun skipSong(next: Boolean) = lyricsSession.skipSong(next)

    /** Back from Android's settings, where following music apps may have just been allowed. */
    fun refreshFollowing() {
        val access = playback?.hasAccess() == true
        if (access == uiState.canFollowApps) return
        uiState = uiState.copy(canFollowApps = access)
        uiState.lyricsFor?.takeIf { !uiState.isLoadingLyrics }?.let(lyricsTiming::follow)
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

    /** Moves the music app playing the song to a line of its words. */
    fun seekLyrics(positionMs: Long) = lyricsTiming.seekLyrics(positionMs)

    /**
     * Line [index] is being sung right now, the user says: it's put there, and the lines around it
     * move with it. Only while something says where the song is.
     */
    fun syncLine(index: Int) = lyricsTiming.syncLine(index)

    /**
     * Plays or pauses the song in the music app the words follow: that app's session, as the player and the bar ask it, rather than
     * any app with the song, which may be another, or a session of the same app that isn't the one playing (Issue #1522).
     */
    fun playPause() = lyricsTiming.playPause()

    /** All the words [deltaMs] later in the song (earlier, when it's negative), for a song heard a little off. */
    fun nudgeSync(deltaMs: Long) = lyricsTiming.nudgeSync(deltaMs)

    fun sendReport(comment: String) = reporting.sendReport(comment)

    fun reportReading(word: Word, index: Int, right: String) = reporting.reportReading(word, index, right)

    fun closeReport() = reporting.closeReport()

    fun allowAutoReports(allowed: Boolean) = reporting.allowAutoReports(allowed)

    fun closeAutoReportOffer() = reporting.closeAutoReportOffer()

    /** Fetches the speech model offered, on any network, then hears the singing again with it. */
    fun fetchSingingModel() = singingSync.fetchSingingModel()

    /** The speech model isn't wanted for now. */
    fun closeSingingModel() = singingSync.closeSingingModel()

    /** The words back in time as they were found, and Shazam's gap as it was before they were moved by hand. */
    fun resetSync() = lyricsTiming.resetSync()

    /** Crosstune no longer covers the app playing, closed or back in sight itself. */
    fun uncover() = playerSession.uncover()

    /**
     * From the words down to their song's player: the one under them, or one opened on their song when
     * they were opened on their own, over that song's card, as the words may have gone on to another.
     */
    fun lyricsToPlayer() = lyricsSession.lyricsToPlayer()

    /**
     * Closes the words. The next song starts without them, rather than showing the last one's, and
     * what was heard is forgotten, so words opened later don't listen along to what plays by then.
     */
    fun dismissLyrics() = lyricsSession.dismissLyrics()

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
        val before = uiState.lyricsFor?.let { shown -> playing?.let { Before(shown, lyricsTiming.inApp(it.clock.positionAt(now())), it.appPackage) } }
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

    internal fun repeatWindow(lines: List<LyricLine>, index: Int): LineWindow? = lyricsSession.repeatWindow(lines, index)

    /**
     * Has the music app play line [index] over and over: back to its start each time it reaches the
     * next line, until stopped. Only while the words follow an app that can be moved.
     */
    fun repeatLine(index: Int) = lyricsSession.repeatLine(index)

    fun stopRepeating() = lyricsSession.stopRepeating()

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
            val from = if (straightOn) at else nextHearingStart(starts, lines, here, speed, at, heardMs, opening, after != null) ?: return null
            return ((from - here) / speed).toLong()
        }

        private fun nextHearingStart(
            starts: List<LyricLine>, lines: List<LyricLine>, here: Long, speed: Float, at: Long, heardMs: Long, opening: Boolean, hasEarlier: Boolean
        ): Long? {
            val three = starts.withIndex().firstNotNullOfOrNull { (index, line) ->
                starts.getOrNull(index + SINGING_LINES - 1)?.timeMs?.let { last ->
                    maxOf(at, line.timeMs - SINGING_LEAD_MS, last - heardMs + 1).takeIf { it <= maxOf(at, line.timeMs) }
                }
            }
            val solo = starts.withIndex().firstNotNullOfOrNull { (index, line) ->
                if (line.timeMs < at || !SungAlignment.canPlaceAlone(line, lines)) return@firstNotNullOfOrNull null
                val lead = if (opening && index == 0) openingLead(starts, here, speed) else SINGING_LEAD_MS
                maxOf(at, line.timeMs - lead)
            }
            return when {
                solo == null -> three
                three == null -> solo
                // Once a while has already been heard, don't start a solo recording that ends before a 3-line stretch
                // begins yet stays busy decoding across its start.
                hasEarlier && three in (solo + heardMs + 1) until (solo + SingingListener.SECONDS * 1_000L + OPENING_DECODE_MS) -> three
                else -> minOf(solo, three)
            }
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
         * How long after a window finishes recording at [hereMs] (at playback [speed]) to start
         * recording the next window while this one decodes; null when no line could fall inside
         * the decode pause. Before the first full window places the song ([aligned] is false),
         * leave [OPENING_DECODE_MS] of extra lead so late-timed cues still record before a line starts.
         */
        internal fun preCaptureDelayMs(
            lines: List<LyricLine>,
            hereMs: Long,
            speed: Float,
            aligned: Boolean = false,
        ): Long? {
            val waitMs = untilSung(lines, hereMs, speed, after = hereMs, straightOn = false, timing = false) ?: return null
            val leadMs = if (aligned) 0L else OPENING_DECODE_MS
            return (waitMs - leadMs).coerceAtLeast(0L).takeIf { it < OPENING_DECODE_MS }
        }

        /** Whether a pre-capture that began recording at [startPosMs] still reaches the next wanted line(s) before the tail. */
        internal fun preCaptureCovers(
            lines: List<LyricLine>,
            startPosMs: Long,
            speed: Float,
            after: Long?,
            straightOn: Boolean = false,
        ): Boolean {
            if (straightOn) return true
            val at = maxOf(startPosMs, after ?: startPosMs)
            val usableEndMs = startPosMs + ((SingingListener.SECONDS * 1_000L - SINGING_TAIL_MS) * speed).toLong()
            val starts = lines.filter { it.text.isNotBlank() && it.timeMs >= at }
            val soloEnd = starts.firstOrNull { SungAlignment.canPlaceAlone(it, lines) }?.timeMs
            val threeEnd = starts.getOrNull(SINGING_LINES - 1)?.timeMs
            val targetEnd = listOfNotNull(soloEnd, threeEnd).minOrNull() ?: return false
            return targetEnd < usableEndMs
        }

        /** How long ago the song can have been heard and still line up a video with it. */
        const val HEARD_LATELY_MS = 60_000L

        /** How far Shazam's place in a song may be from where its words are timed. */
        const val MAX_GAP_MS = 60_000L

        /**
         * How long the app the words follow has to stay on what names no song before the words go: an app may say the next
         * song's title alone for a moment between two songs. A guess, not measured: about twice the moment [MediaSessionPlayback] gives
         * a session to name what it said the clock of, itself a guess. Too short only costs words that come back with the
         * next song.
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

        /**
         * How long words held for a listen wait for it to settle them before they show: the time one listen takes,
         * [VOICE_TRIES] whiles heard [VOICE_PAUSE_MS] apart, and a while more for the speech model to hear the last.
         * A finished window adds any time the model took beyond its recording.
         */
        const val HELD_MS = (VOICE_TRIES + 1) * (SingingListener.SECONDS * 1_000L) + (VOICE_TRIES - 1) * VOICE_PAUSE_MS

        /** How long the music apps are asked whether one plays a song before a listen for a voice in it starts: they say at once. */
        const val APP_ASKED_MS = 1_000L

        /** Times the singing is heard for a song, at most, while too few words heard match its words to tell. */
        const val SINGING_TRIES = 3

        /** How many times through a song with untimed words is heard, all told, to time them: more would hardly time more lines. */
        const val UNTIMED_HEARINGS = 2

        /** Hearings of a video it takes to say how fast it goes, and the speeds it could go at. */
        const val LEAD_SPEED_HEARINGS = 3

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

        /** How long the music app has to find a song asked for by name, and start it. */
        const val LOAD_SONG_MS = 12_000L

        /** How long an app opened on a song may play something else first: YouTube Music was seen to play two ads in a row. */
        const val ADS_MS = 2 * LONGEST_AD_MS

        /** YouTube makes temporary playlists of up to 50 videos. */
        const val MAX_QUEUE = 50
    }
}

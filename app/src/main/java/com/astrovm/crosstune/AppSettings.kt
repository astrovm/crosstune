package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.astrovm.crosstune.ui.theme.Palette
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages app preferences, link interception, destinations, system state, and connection recovery. */
internal class AppSettings(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val interception: LinkInterception,
    private val historyStore: HistoryStore,
    private val playback: PlaybackSource?,
    private val systemDispatcher: CoroutineDispatcher,
    private val effectChannel: Channel<Effect>,
    private val microphoneAccess: () -> MicAccess,
    private val withOneTap: (UiState) -> UiState,
    private val refreshConfirmedRadioQueue: () -> Unit,
    private val prepareResultDestination: () -> Unit,
    private val lookUpAsNow: (UiState) -> Unit,
    private val isRetryListens: () -> Boolean,
    private val clearRetryListens: () -> Unit,
    private val hasHeldListen: () -> Boolean,
    private val markLinkWaiting: () -> Unit,
    private val retryLinkIfWaiting: () -> Unit,
    private val nameHeld: () -> Unit,
    private val showLyrics: () -> Unit,
    private val retryTranslation: () -> Unit,
    private val retryChords: () -> Unit,
    private val searchSongs: (String) -> Unit
) {
    private var uiState by screen

    private val visualsStore = VisualsStore(preferences)
    private val destinationStore = DestinationStore(preferences, { linkState?.apps.orEmpty() }, interception::isInstalled)

    /** The last look at what Android says about apps and links, null until the first one finishes. */
    private var linkState: LinkState? = null
    private var systemJob: Job? = null

    init {
        uiState = uiState.copy(visualsSettings = visualsStore.load()).withDestinations()
    }

    /** Visuals settings changed, here or by the visuals themselves, e.g. one found too slow, show at once. */
    private val visualsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in VisualsStore.KEYS) uiState = uiState.copy(visualsSettings = visualsStore.load())
    }.also(preferences::registerOnSharedPreferenceChangeListener)

    fun start() {
        // A fresh install opens every source's links from the start, rather than in a setup first.
        if (!preferences.getBoolean(KEY_SETUP_COMPLETE, false)) {
            preferences.edit { putBoolean(KEY_SETUP_COMPLETE, true) }
            preselectSources()
        }
        rememberLinksOffBefore()
    }

    fun close() {
        preferences.unregisterOnSharedPreferenceChangeListener(visualsChanged)
    }

    /**
     * The user's choices and which sources Crosstune opens, which are quick to read, so anything
     * reading them right after a change sees it. What Android says about other apps and links comes
     * from the last look at it, see [loadSystemState].
     */
    private fun UiState.withDestinations(): UiState {
        val destinations = destinationStore.allDestinations()
        val picked = destinationStore.hasDefault(destinations)
        val offered = if (picked) null else destinationStore.offered(destinations)
        return copy(
            defaultDestination = offered ?: destinationStore.defaultDestination(destinations),
            destinations = destinations,
            selectedDestination = selectedDestination?.takeIf { it in destinations },
            rules = MusicService.entries.mapNotNull { source -> destinationStore.rule(source, destinations)?.let { source to it } }.toMap(),
            frontendRules = Frontend.SOURCES.mapNotNull { frontend -> destinationStore.rule(frontend, destinations)?.let { frontend to it } }.toMap(),
            intercepted = MusicService.entries.filter { it.canBeSource && interception.isEnabled(it) }.toSet(),
            hasDefault = picked
        ).withLinkState()
    }

    /** What Android last said about apps and links, as it concerns the sources Crosstune opens now. */
    private fun UiState.withLinkState(): UiState {
        val state = linkState ?: return this
        val claiming = state.claimingApps(intercepted)
        return copy(
            systemStateKnown = true,
            installed = state.serviceApps.keys,
            musicApps = state.apps,
            unapprovedHosts = state.unapprovedHosts,
            ownLinksOff = state.ownLinksOff,
            blockingApps = claiming?.filterValues { it }?.keys,
            claimingApps = claiming?.keys,
            claimingAppsBySource = state.claimingAppsBySource,
            installedSourceApps = state.installedSourceApps(intercepted)
        )
    }

    /**
     * Re-reads what can change outside this screen. A share can be handled by another Crosstune
     * instance that saves the item and finishes, leaving this one with a stale Recent list.
     */
    fun refreshSystemState() {
        refreshConfirmedRadioQueue()
        val previousDestination = uiState.resultDestination
        uiState = withOneTap(uiState.withDestinations()).copy(microphone = microphoneAccess(), lockless = playback?.lockless() == true)
        if (previousDestination != uiState.resultDestination) prepareResultDestination()
        loadSystemState()
    }

    /**
     * Asks Android about installed apps and links, and reloads Recent, away from the main thread:
     * it takes long enough to hold up the screen every time the app comes back. Until it's done
     * the screen keeps what it had. A newer look replaces one still running, so an older answer
     * never overwrites it.
     */
    private fun loadSystemState() {
        systemJob?.cancel()
        val history = uiState.history
        scope.launchKept({ systemJob = it }) {
            val (stored, state) = withContext(systemDispatcher) { historyStore.load() to interception.linkState() }
            linkState = state
            // Anything looked up or cleared meanwhile is newer than what was read.
            val unchanged = uiState.history === history
            val previousDestination = uiState.resultDestination
            // The choices again too, as a build found by the links it opens is one of them: the song on screen, found
            // for the app it would have opened in before, is found again for that build.
            uiState = uiState.withDestinations().let { if (unchanged) it.copy(history = stored) else it }
            if (previousDestination != uiState.resultDestination) prepareResultDestination()
            pickTheOnlyMusicApp()
        }
    }

    /**
     * With one music app on the phone, but YouTube, which comes with most and is mostly videos,
     * that's where songs play, without asking; it can be changed in settings.
     */
    private fun pickTheOnlyMusicApp() {
        if (uiState.hasDefault) return
        // Saved as the service, which a build patched from it stands for while its own app isn't there.
        selectDefault(Destination.Service((uiState.installed - MusicService.YOUTUBE).singleOrNull() ?: return))
    }

    /** Without an app songs play in yet, the first one picked on a song becomes it. */
    fun adoptDefault(destination: Destination) {
        if (!uiState.hasDefault) selectDefault(destination)
    }

    fun settingsLeft() {
        uiState = uiState.copy(leaveSettings = false)
    }

    /** A link only handed on, the words floating again: done with it, so the words show when Crosstune's opened, not the hand-off. */
    fun handedOn() {
        uiState = uiState.copy(handlingIncomingLink = false, handingOff = false)
    }

    /** A song opened in an app, which loads it: an error as it does is no answer to what Crosstune asked of an app before. */
    fun songOpenedInApp() {
        playback?.forgetAsks()
    }

    /**
     * The phone reaching the internet, or not. Back online, what couldn't be done without it is done
     * now: the link looked up, the song heard named, the words, their translation, their chords and the songs of a
     * name. The song heard is named from the sound heard then, not listened for again, as what plays
     * now may be another one.
     */
    fun connectionChanged(online: Boolean) {
        val wasOffline = uiState.offline
        // Said to have failed a moment before Android said it's offline, a link or song waits all the same.
        if (!online && uiState.error == AppError.NETWORK) {
            if (isRetryListens()) uiState = uiState.copy(heardWaits = hasHeldListen()) else markLinkWaiting()
            uiState = uiState.copy(error = null)
        }
        uiState = uiState.copy(offline = !online)
        if (!online || !wasOffline) return
        retryLinkIfWaiting()
        if (uiState.heardWaits) nameHeld()
        if (uiState.lyricsFailed) showLyrics()
        if (uiState.learning.translationFailed) retryTranslation()
        if (uiState.chords.failed) retryChords()
        uiState.songSearchQuery.takeIf { it.isNotEmpty() && uiState.songSearch.isEmpty() && !uiState.isSearchingSongs }?.let(searchSongs)
    }

    private inline fun putPref(write: SharedPreferences.Editor.() -> Unit, change: UiState.() -> UiState) {
        preferences.edit(action = write)
        uiState = uiState.change()
    }

    fun selectNotFoundAction(action: NotFoundAction) = putPref({ putString(KEY_NOT_FOUND, action.name) }) { copy(notFoundAction = action) }

    fun selectPalette(palette: Palette) = putPref({ putString(MainViewModel.KEY_PALETTE, palette.name) }) { copy(palette = palette) }

    fun setPureBlack(on: Boolean) = putPref({ putBoolean(KEY_PURE_BLACK, on) }) { copy(pureBlack = on) }

    fun setPlayingBar(on: Boolean) = putPref({ putBoolean(KEY_PLAYING_BAR, on) }) { copy(playingBar = on) }

    fun setLinesEarly(ms: Long) = putPref({ putLong(KEY_LINES_EARLY, ms) }) { copy(linesEarlyMs = ms) }

    /** Kept only once let go, [save], rather than at every step of the slider. */
    fun setVisualsShade(shade: Float, save: Boolean) {
        if (save) preferences.edit { putFloat(KEY_VISUALS_SHADE, shade) }
        uiState = uiState.copy(visualsShade = shade)
    }

    fun nextVisual() {
        uiState = uiState.copy(visualsSkips = uiState.visualsSkips + 1)
    }

    /** Never shows the visual showing again, and moves on. */
    fun dropVisual() {
        uiState = uiState.copy(visualsDrops = uiState.visualsDrops + 1)
    }

    /** Visual [name] on or off, as Settings lists them. */
    fun setVisualOn(name: String, on: Boolean) = visualsStore.turn(name, on)

    fun setSkipHeavyVisuals(on: Boolean) = visualsStore.skipHeavy(on)

    fun setVisualsChangeEvery(ms: Long) = visualsStore.changeEvery(ms)

    fun setVisuals(on: Boolean) = putPref({ putBoolean(KEY_VISUALS, on) }) { copy(visuals = on) }

    /**
     * How the floating words look and where they are, as changed on them; kept once a change is done,
     * e.g. at the end of a drag, rather than at every step of it.
     */
    fun setFloating(options: FloatingOptions, save: Boolean) {
        uiState = uiState.copy(floating = options)
        if (save) preferences.saveFloatingOptions(options)
    }

    fun setCanFloatOverApps(can: Boolean) {
        uiState = uiState.copy(canFloatOverApps = can)
    }

    fun selectTheme(theme: ThemeMode) = putPref({ putString(KEY_THEME, theme.name) }) { copy(theme = theme) }

    fun selectDefault(destination: Destination) {
        destinationStore.setDefault(destination)
        // Opening links in the app, Crosstune would only hand it its own links back, unless a rule sends them elsewhere.
        (destination as? Destination.Service)?.service
            ?.takeIf { !uiState.linksInCrosstune && interception.isEnabled(it) && destinationStore.rule(it) == null }
            ?.let(::turnOffForTheApp)
        bringBackLinks()
        refreshSystemState()
    }

    fun setRule(source: MusicService, destination: Destination?) {
        destinationStore.setRule(source, destination)
        // Without its rule, the app the user listens in would only get its own links back.
        if (destination == null && interception.isEnabled(source) && source == uiState.listeningService()) {
            turnOffForTheApp(source)
        }
        bringBackLinks()
        refreshSystemState()
    }

    /** Stops opening [service]'s links, as they'd only go back to its app, and remembers why, to open them again once not. */
    private fun turnOffForTheApp(service: MusicService) {
        interception.setEnabled(service, false)
        keepTurnedOffForTheApp(turnedOffForTheApp() + service)
    }

    /**
     * Opens again the links Crosstune stopped opening only because they'd go back to their own app, once songs play
     * elsewhere or a rule sends them elsewhere. Ones the user turned off stay off: [setIntercepted] forgets these.
     */
    private fun bringBackLinks() {
        val app = (destinationStore.defaultDestination() as? Destination.Service)?.service
        val back = turnedOffForTheApp().filter { it != app || destinationStore.rule(it) != null }.toSet()
        if (back.isEmpty()) return
        back.forEach { interception.setEnabled(it, true) }
        keepTurnedOffForTheApp(turnedOffForTheApp() - back)
        // Android 12 and newer keep the sites allowed while they're off; older ones may ask which app opens them again,
        // whatever a link tested earlier showed.
        uiState = uiState.copy(showLinkSettingsHelper = true, linksTested = uiState.linksTested - Need.Links.key)
    }

    /**
     * Once, for an install from before Crosstune kept which links it turned off: the music app's own links, off with
     * no rule, were most likely turned off by Crosstune as it was picked, so leaving it brings them back. Any other
     * app's links that are off can't be told from ones the user turned off, so they stay as they are. Read at start,
     * as [selectDefault] changes the app before it looks at what it turned off.
     */
    private fun rememberLinksOffBefore() {
        if (preferences.contains(KEY_OFF_FOR_THE_APP)) return
        val app = (destinationStore.defaultDestination() as? Destination.Service)?.service?.takeIf {
            uiState.phone != Phone.TV && !uiState.linksInCrosstune && destinationStore.hasDefault() && it.opensTappedLinks &&
                !interception.isEnabled(it) && destinationStore.rule(it) == null
        }
        keepTurnedOffForTheApp(setOfNotNull(app))
    }

    private fun turnedOffForTheApp(): Set<MusicService> {
        val names = preferences.getStringSet(KEY_OFF_FOR_THE_APP, null).orEmpty()
        return MusicService.entries.filter { it.name in names }.toSet()
    }

    private fun keepTurnedOffForTheApp(services: Set<MusicService>) =
        preferences.edit { putStringSet(KEY_OFF_FOR_THE_APP, services.map { it.name }.toSet()) }

    /**
     * Opens the big services' links on a fresh install, but the one the user listens in, whose
     * links already open there. Each site is a box to tick in Android's settings, so the rest wait
     * in settings: YouTube's links are mostly videos, SoundCloud's, Bandcamp's and Audiomack's songs
     * are rarely anywhere else, and Invidious and Piped are a dozen sites of their own.
     */
    private fun preselectSources() {
        // A TV has nowhere to allow links in, and links rarely reach one anyway.
        if (preferences.getBoolean(KEY_SOURCES_PRESELECTED, false) || uiState.phone == Phone.TV) return
        preferences.edit { putBoolean(KEY_SOURCES_PRESELECTED, true) }
        if (uiState.interceptsAnything) return
        val listening = uiState.listeningService()
        STARTING_SOURCES.filter { it != listening }.forEach { interception.setEnabled(it, true) }
        uiState = uiState.withDestinations().copy(showLinkSettingsHelper = true)
        loadSystemState()
    }

    fun setFrontendRule(frontend: Frontend, destination: Destination?) {
        destinationStore.setRule(frontend, destination)
        refreshSystemState()
    }

    fun setIntercepted(source: MusicService, enabled: Boolean) {
        interception.setEnabled(source, enabled)
        // The user's choice now, so leaving the app doesn't undo it.
        keepTurnedOffForTheApp(turnedOffForTheApp() - source)
        // Android still has to be told to let Crosstune open the newly added domains, whatever a link tested earlier showed.
        uiState = uiState.withDestinations().copy(
            showLinkSettingsHelper = enabled || uiState.showLinkSettingsHelper,
            linksTested = if (enabled) uiState.linksTested - Need.Links.key else uiState.linksTested
        )
        loadSystemState()
    }

    fun addCustomDestination(name: String, template: String): Boolean {
        if (name.isBlank() || !Destination.isValidTemplate(template)) return false
        destinationStore.addCustom(name, template)
        uiState = uiState.withDestinations()
        return true
    }

    /** Moves a web frontend to another site; false if [address] isn't a web address. */
    fun setFrontendInstance(frontend: Frontend, address: String): Boolean {
        if (!destinationStore.setInstance(frontend, address)) return false
        // Links saved for it point at the old site, which the user may have left because it's down.
        uiState = uiState.copy(history = historyStore.forget(Destination.Alternative(frontend).key))
        refreshSystemState()
        return true
    }

    fun removeCustomDestination(custom: Destination.Custom) {
        destinationStore.removeCustom(custom)
        refreshSystemState()
    }

    fun setOnlyMusicVideos(enabled: Boolean) = putPref({ putBoolean(KEY_ONLY_MUSIC_VIDEOS, enabled) }) { copy(onlyMusicVideos = enabled) }

    /** Whether tapped and shared links show in Crosstune first, or go straight to the music app. */
    fun setShowInCrosstuneFirst(enabled: Boolean) {
        lookUpAsNow(uiState.copy(linksInCrosstune = enabled))
        preferences.edit { putBoolean(KEY_LINKS_IN_CROSSTUNE, enabled) }
        // Straight to the app, Crosstune would only hand it its own links back; shown here first, they come here too.
        val app = (uiState.defaultDestination as? Destination.Service)?.service
        if (!enabled) selectDefault(uiState.defaultDestination)
        else if (app?.opensTappedLinks == true) setIntercepted(app, true)
    }

    fun setPlayRightAway(enabled: Boolean) {
        lookUpAsNow(uiState.copy(playRightAway = enabled))
        preferences.edit { putBoolean(KEY_PLAY_RIGHT_AWAY, enabled) }
    }

    fun setWakesForNextSong(enabled: Boolean) = putPref({ putBoolean(MainViewModel.KEY_WAKES_FOR_NEXT_SONG, enabled) }) { copy(wakesForNextSong = enabled) }

    fun dismissLinkSettingsHelper() = putPref({ putBoolean(KEY_LINK_SETTINGS_HELPER_DISMISSED, true) }) { copy(showLinkSettingsHelper = false) }

    /** Downloads the newer Crosstune, which Android then offers to install over this one. */
    fun openUpdate() {
        val update = uiState.update ?: return
        scope.launch { effectChannel.send(Effect.Open(update.apkUrl, packageName = null, finishAfterOpen = false)) }
    }

    /** Closes the main screen's notices about [keys]; one about anything else still shows. */
    fun dismissNotices(keys: Set<String>) {
        val dismissed = uiState.dismissedNotices + keys
        putPref({ putStringSet(KEY_DISMISSED_NOTICES, dismissed) }) { copy(dismissedNotices = dismissed) }
    }

    fun showError(error: AppError) {
        clearRetryListens()
        uiState = uiState.copy(isLoading = false, isMatching = false, error = error, canRetry = false, handingOff = false)
    }

    companion object {
        private const val KEY_LINK_SETTINGS_HELPER_DISMISSED = "link_settings_helper_dismissed"
        private const val KEY_DISMISSED_NOTICES = "dismissed_notices"
        private const val KEY_ASK_EACH_TIME = "ask_each_time"
        private const val KEY_EXACT_MATCH = "exact_match"
        private const val KEY_SHOW_SONG_FIRST = "show_song_first"
        private const val KEY_LINKS_IN_CROSSTUNE = "links_in_crosstune"
        private const val KEY_PLAY_RIGHT_AWAY = "play_right_away"
        private const val KEY_THEME = "theme"
        private const val KEY_NOT_FOUND = "not_found"
        private const val KEY_PURE_BLACK = "pure_black"
        private const val KEY_PLAYING_BAR = "playing_bar"
        private const val KEY_LINES_EARLY = "lines_early_ms"
        private const val KEY_VISUALS = "visuals"
        private const val KEY_VISUALS_SHADE = "visuals_shade"
        private const val KEY_ONLY_MUSIC_VIDEOS = "only_music_videos"
        private const val KEY_SOURCES_PRESELECTED = "sources_preselected"
        /** The services whose links Crosstune stopped opening only because they'd go back to the app songs play in. */
        private const val KEY_OFF_FOR_THE_APP = "links_off_for_the_app"

        /** The sources whose links open in Crosstune from the start. */
        private val STARTING_SOURCES = listOf(MusicService.SPOTIFY, MusicService.YOUTUBE_MUSIC, MusicService.APPLE_MUSIC, MusicService.DEEZER, MusicService.TIDAL)

        private const val KEY_SETUP_COMPLETE = "setup_complete"

        /** Preferences only an install from before first-run setup can have. */
        private val LEGACY_KEYS = listOf(
            KEY_LINK_SETTINGS_HELPER_DISMISSED, "default_target", "history", KEY_ASK_EACH_TIME, KEY_EXACT_MATCH
        )

        internal fun migrate(preferences: SharedPreferences, interception: LinkInterception) {
            migrateExistingInstall(preferences, interception)
            migrateLinkMode(preferences)
            migrateExactMatch(preferences)
        }

        internal fun loadPreferences(state: UiState, preferences: SharedPreferences): UiState = state.copy(
            linksInCrosstune = preferences.getBoolean(KEY_LINKS_IN_CROSSTUNE, false),
            playRightAway = preferences.getBoolean(KEY_PLAY_RIGHT_AWAY, true),
            wakesForNextSong = preferences.getBoolean(MainViewModel.KEY_WAKES_FOR_NEXT_SONG, false),
            onlyMusicVideos = preferences.getBoolean(KEY_ONLY_MUSIC_VIDEOS, true),
            theme = preferences.choice(KEY_THEME, ThemeMode.entries, ThemeMode.SYSTEM),
            palette = savedPalette(preferences.getString(MainViewModel.KEY_PALETTE, null)),
            pureBlack = preferences.getBoolean(KEY_PURE_BLACK, false),
            playingBar = preferences.getBoolean(KEY_PLAYING_BAR, true),
            linesEarlyMs = preferences.getLong(KEY_LINES_EARLY, LINES_EARLY_MS),
            visuals = preferences.getBoolean(KEY_VISUALS, true),
            visualsShade = preferences.getFloat(KEY_VISUALS_SHADE, DEFAULT_VISUALS_SHADE),
            notFoundAction = preferences.choice(KEY_NOT_FOUND, NotFoundAction.entries, NotFoundAction.ASK),
            floating = preferences.floatingOptions(),
            showLinkSettingsHelper = !preferences.getBoolean(KEY_LINK_SETTINGS_HELPER_DISMISSED, false),
            dismissedNotices = preferences.getStringSet(KEY_DISMISSED_NOTICES, null).orEmpty().toSet()
        )

        /**
         * Versions before first-run setup always intercepted Spotify links. People updating from one
         * keep that, so their links don't silently stop opening in Crosstune.
         */
        private fun migrateExistingInstall(preferences: SharedPreferences, interception: LinkInterception) {
            if (preferences.contains(KEY_SETUP_COMPLETE)) return
            // Recorded on a fresh install's first launch too, so data created after it (e.g. history
            // from a link opened right away) is never mistaken for an old install.
            val isExistingInstall = LEGACY_KEYS.any(preferences::contains)
            if (isExistingInstall) interception.setEnabled(MusicService.SPOTIFY, true)
            preferences.edit { putBoolean(KEY_SETUP_COMPLETE, isExistingInstall) }
        }

        /**
         * Links show in Crosstune first for whoever had them ask or show the song first, both of which
         * the song's card does now, and they wait for Play there. Everyone else's go straight to the app.
         */
        private fun migrateLinkMode(preferences: SharedPreferences) {
            if (preferences.contains(KEY_LINKS_IN_CROSSTUNE)) return
            val shownFirst = preferences.getBoolean(KEY_ASK_EACH_TIME, false) || preferences.getBoolean(KEY_SHOW_SONG_FIRST, false)
            preferences.edit {
                putBoolean(KEY_LINKS_IN_CROSSTUNE, shownFirst)
                putBoolean(KEY_PLAY_RIGHT_AWAY, !shownFirst)
            }
        }

        /**
         * Open the exact match was a setting of its own. Turned off, links opening straight in an app
         * opened a search there, which is what not playing right away does now; songs opening in
         * Crosstune are always looked up.
         */
        private fun migrateExactMatch(preferences: SharedPreferences) {
            if (!preferences.contains(KEY_EXACT_MATCH)) return
            val searched = !preferences.getBoolean(KEY_EXACT_MATCH, true) && !preferences.getBoolean(KEY_LINKS_IN_CROSSTUNE, false)
            preferences.edit {
                if (searched) putBoolean(KEY_PLAY_RIGHT_AWAY, false)
                remove(KEY_EXACT_MATCH)
            }
        }
    }
}
